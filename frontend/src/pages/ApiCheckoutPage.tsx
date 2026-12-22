import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Link, Navigate, useNavigate, useParams, useSearchParams } from 'react-router'
import { ApiError, createIdempotencyKey, priceOffersApi, tradeApi, type PaymentMethod, type PaymentStatus, type PriceOffer } from '../api'
import { useListingDetail } from '../api/useListingDetail'
import { useAuth } from '../auth/AuthProvider'
import { won } from '../data/mockData'
import { ErrorState, LoadingState } from '../features/common/AsyncState'
import { issuer, shortNumber } from '../features/my/paymentMethod'
import { mountTossWidget } from '../payments/tossWidget'
import { calculateCheckout, isMatchingCallback, type CheckoutAttempt } from '../payments/checkout'
import Modal from '../features/common/Modal'
import { CardFace, cardClass } from '../features/my/ui'
import { deliveryLabel } from '../features/common/deliveryLabels'
import { sessionAt } from '../features/common/datetime'
import { seatLabel } from '../features/ticket/seatLabel'
import { listingStatusLabel } from '../features/ticket/listingStatus'
import PaymentStatusPanel from '../features/trade/PaymentStatusPanel'

const ATTEMPT_KEY = 'ketit.checkout.attempt'
/** 주문 화면이 토스트로 띄우는 완료 안내. */
const COMPLETED_NOTICE = '안전결제가 완료됐어요.'
/** 토스 성공 콜백 쿼리. 결과를 확정하면 주소에서 걷어 낸다. */
const SUCCESS_CALLBACK_KEYS = ['paymentKey', 'orderId', 'amount']

/** 포인트 칸 표시 — 천 단위 쉼표. 비운 칸은 비운 채로 둔다. */
function pointsText(value: number | null): string {
  return value === null ? '' : value.toLocaleString('ko-KR')
}
/** 등록 카드가 아니라 결제위젯으로 내겠다는 선택. */
const WIDGET = 'widget'

function readAttempt(): CheckoutAttempt | null {
  try { return JSON.parse(sessionStorage.getItem(ATTEMPT_KEY) ?? 'null') as CheckoutAttempt | null }
  catch { return null }
}

function writeAttempt(attempt: CheckoutAttempt | null) {
  // 저장소가 막힌 브라우저에서도 결제는 진행돼야 한다 — 못 적으면 매번 새 키가 될 뿐이다.
  try {
    if (attempt) sessionStorage.setItem(ATTEMPT_KEY, JSON.stringify(attempt))
    else sessionStorage.removeItem(ATTEMPT_KEY)
  }
  catch { /* 저장 실패는 무시한다 */ }
}

/**
 * 같은 내용으로 다시 결제하면 같은 `orderId`(= Idempotency-Key)를 쓴다.
 * 결과를 모르는 시도를 새 키로 다시 보내면 같은 주문이 두 번 들어간다.
 *
 * 결제 경로(`source`)도 지문에 들어간다. 서버는 같은 키에 대해 본문 해시까지 비교하므로,
 * 거절된 카드를 빼고 다음 경로로 옮겨 간 뒤 같은 키를 보내면 409 `IDEMPOTENCY_KEY_REUSED`로 막힌다.
 */
function reuseAttempt(next: Omit<CheckoutAttempt, 'orderId'>): CheckoutAttempt {
  const stored = readAttempt()
  const same = stored && (Object.keys(next) as (keyof typeof next)[]).every((key) => stored[key] === next[key])
  const attempt = same ? stored : { ...next, orderId: createIdempotencyKey() }
  writeAttempt(attempt)
  return attempt
}

/**
 * 결제수단 자체가 거절된 응답 — `PaymentMethodReader.requireUsable`가 내는 셋이다.
 * `FORBIDDEN`은 제안가 결제에서 "남의 가격제안"이라는 뜻이기도 해서(trade-api.md §4.5)
 * 그 경로에서는 카드 탓으로 보지 않는다.
 */
function isRefusedMethod(code: string, offerId: number | null): boolean {
  return code === 'PAYMENT_METHOD_NOT_FOUND' || code === 'PAYMENT_METHOD_INVALID' || (code === 'FORBIDDEN' && !offerId)
}

export default function ApiCheckoutPage() {
  const { ticketId } = useParams()
  const listingId = ticketId && /^\d+$/.test(ticketId) ? Number(ticketId) : null
  const detail = useListingDetail(listingId)
  const { token, user, refreshUser } = useAuth()
  const [params, setParams] = useSearchParams()
  // 진입 계약은 `?priceOfferId=`다(features/offers/README). 옛 `?offerId=`도 제안가 결제로 받는다 —
  // 제안 쿼리가 붙은 진입은 값이 잘못됐더라도 공개가 구매로 떨어뜨리지 않는다.
  const offerParam = params.get('priceOfferId') ?? params.get('offerId')
  const offerRequested = offerParam !== null
  const offerId = /^\d+$/.test(offerParam ?? '') ? Number(offerParam) : null
  // 제안 단가는 URL이 아니라 서버의 BUYER 제안 목록에서 읽는다.
  // 위젯에서 돌아온 뒤 제안이 목록에서 빠졌으면(예: 이미 PAID) 표시 단가만 시도 기록으로 채운다.
  const [offerLookup, setOfferLookup] = useState<{ offer: PriceOffer | null; unitPrice: number | null; loading: boolean }>({ offer: null, unitPrice: null, loading: offerId !== null })
  const [now, setNow] = useState(Date.now)
  const [deliveryMethod, setDeliveryMethod] = useState(params.get('deliveryMethod') ?? '')
  // 비운 칸(null)은 0포인트로 계산한다. 0을 강제로 채우면 지우고 다시 칠 수가 없다.
  const [pointsUsed, setPointsUsed] = useState<number | null>(Number(params.get('pointsUsed')) || null)
  const [submitting, setSubmitting] = useState(false)
  const [widget, setWidget] = useState<Awaited<ReturnType<typeof mountTossWidget>> | null>(null)
  const [widgetError, setWidgetError] = useState<Error | null>(null)
  const [error, setError] = useState<Error | null>(null)
  const [methods, setMethods] = useState<PaymentMethod[]>([])
  const [methodsFailed, setMethodsFailed] = useState(false)
  const [source, setSource] = useState<number | typeof WIDGET | null>(null)
  const [picking, setPicking] = useState(false)
  const [paymentStatus, setPaymentStatus] = useState<PaymentStatus | null>(null)
  const mountedAmount = useRef<number | null>(null)
  /** 자동 확인을 이미 보낸 콜백(`orderId:paymentKey`). StrictMode 이중 effect·재렌더에서 한 번만 보낸다. */
  const autoConfirmed = useRef<string | null>(null)
  const navigate = useNavigate()

  const listing = detail.data?.listing
  const selectedDelivery = deliveryMethod || listing?.delivery[0] || ''
  const { offer, loading: offerLoading } = offerLookup
  // 제안 진입에서는 공개가로 대신 계산하지 않는다 — 제안을 못 읽었으면 결제 버튼이 없다.
  const unitPrice = offerRequested ? offerLookup.unitPrice ?? 0 : listing?.currentUnitPrice ?? 0
  const offerPayable = Boolean(offer && offer.status === 'ACCEPTED' && offer.expiresAt && Date.parse(offer.expiresAt) > now)
  // 결제 버튼을 그리지 않는 매물 상태. 공개가 구매는 AVAILABLE만 받는다(trade-api.md §4).
  // 제안가 결제는 수락으로 예약된 RESERVED가 정상이고(OFFER-RESV-001), 그 밖의 경우는 제안 안내가 맡는다.
  const blockedStatus = listing && listing.status !== 'AVAILABLE' && !(offerRequested && listing.status === 'RESERVED') ? listing.status : null
  const amounts = useMemo(() => calculateCheckout(unitPrice, listing?.quantity ?? 0, selectedDelivery, pointsUsed ?? 0, user?.pointBalance ?? 0), [listing?.quantity, pointsUsed, selectedDelivery, unitPrice, user?.pointBalance])
  const { shippingFee, maxPoints, pointsUsed: safePoints, cardAmount } = amounts
  const callbackPaymentKey = params.get('paymentKey')
  const callbackOrderId = params.get('orderId')
  const callbackAmount = Number(params.get('amount'))
  const callbackCode = params.get('code')
  const callbackMessage = params.get('message')
  const clientKey = import.meta.env.VITE_TOSS_CLIENT_KEY as string | undefined
  // 돌아온 순간의 시도 기록으로 콜백을 대조한다. 확정된 거절(4xx)이 저장소의 시도를 지워도
  // 이 콜백이 "남의 것"으로 바뀌지는 않는다 — 매 렌더 다시 읽으면 거절 뒤에 불일치 경고가 떴다.
  const [callbackAttempt] = useState(readAttempt)
  const validCallback = Boolean(callbackPaymentKey && isMatchingCallback(callbackAttempt, { orderId: callbackOrderId, amount: callbackAmount, listingId }))
  // 시도 기록이 아직 남아 있으면 결과를 모르는 것이다(5xx·네트워크) — 같은 키로 다시 확인할 수 있다.
  const callbackRetryable = Boolean(callbackAttempt && readAttempt()?.orderId === callbackAttempt.orderId)

  useEffect(() => {
    if (!token || offerId === null || listingId === null) return
    let active = true
    const settle = (found: PriceOffer | null) => {
      if (!active) return
      const stored = readAttempt()
      setOfferLookup({ offer: found, unitPrice: found?.offeredPrice ?? (stored?.offerId === offerId ? stored.unitPrice : null), loading: false })
    }
    priceOffersApi.list(token, { role: 'BUYER', listingId })
      .then(({ items }) => settle(items.find((item) => item.priceOfferId === offerId) ?? null))
      .catch(() => settle(null))
    const timer = window.setInterval(() => setNow(Date.now()), 1000)
    return () => { active = false; window.clearInterval(timer) }
  }, [listingId, offerId, token])

  // 목록 조회가 실패해도 결제를 막지 않는다 — 위젯 경로로 떨어뜨린다.
  useEffect(() => {
    if (!token) return
    let active = true
    tradeApi.paymentMethods(token)
      .then(({ items }) => {
        if (!active) return
        const usable = items.filter((item) => item.status === 'ACTIVE' && item.revocation === 'NONE')
        setMethods(usable); setSource(usable[0]?.id ?? WIDGET)
      })
      .catch(() => { if (active) { setMethodsFailed(true); setSource(WIDGET) } })
    return () => { active = false }
  }, [token])

  useEffect(() => {
    // 등록 카드로 내는 사람에게 결제창을 준비시킬 이유가 없다.
    // 살 수 없는 매물이면 결제창을 그릴 자리가 없다.
    if (source !== WIDGET || blockedStatus) return
    if (!clientKey || !user || cardAmount <= 0 || callbackPaymentKey || mountedAmount.current === cardAmount) return
    let active = true
    setWidget(null); setWidgetError(null)
    mountTossWidget({ clientKey, customerKey: `ketit-${user.id}`, amount: cardAmount, selector: '#toss-payment-methods' })
      .then((next) => { if (active) { mountedAmount.current = cardAmount; setWidget(next) } })
      .catch((cause: unknown) => { if (active) setWidgetError(cause instanceof Error ? cause : new Error('결제창을 불러오지 못했습니다.')) })
    return () => { active = false }
  }, [blockedStatus, callbackPaymentKey, cardAmount, clientKey, source, user])

  /**
   * 주문이 생기면 주문 화면으로 `replace` 이동한다. 완료 화면을 이 페이지의 state로만 그리면
   * 새로고침·뒤로가기에 콜백 쿼리만 남아(시도 기록은 지웠으니) 불일치 경고가 떴다.
   * 콜백 주소가 히스토리에서 빠지므로 다시 들어올 길도 없다.
   */
  const complete = async (orderId: number) => {
    writeAttempt(null)
    await refreshUser().catch(() => undefined)
    navigate(`/trade/${orderId}`, { replace: true, state: { notice: COMPLETED_NOTICE } })
  }
  const completeRef = useRef(complete)
  useEffect(() => { completeRef.current = complete })

  // 결과를 기다리던 결제가 확정되면 주문으로 간다. 청구 없이 끝났으면 시도 기록(멱등키)을 버린다 — 5xx 뒤
  // 같은 키로 다시 산 요청은 앞 결제의 상태를 돌려주므로(trade-api §1.5) 키를 지키면 같은 실패만 재생된다.
  const paid = useCallback((orderId: number) => { void completeRef.current(orderId) }, [])
  const settled = useCallback(() => writeAttempt(null), [])

  const confirmPurchase = async (attempt: CheckoutAttempt, paymentKey?: string, paymentMethodId?: number) => {
    if (!token || submitting) return
    setSubmitting(true); setError(null)
    try {
      const body = { ...(attempt.amount > 0 ? { ...(paymentMethodId ? { paymentMethodId } : { paymentKey: paymentKey! }), amount: attempt.amount } : {}), deliveryMethod: attempt.deliveryMethod, pointsUsed: attempt.pointsUsed }
      const result = attempt.offerId
        ? await tradeApi.purchaseOffer(token, attempt.offerId, body, attempt.orderId)
        : await tradeApi.purchaseListing(token, attempt.listingId, { ...body, expectedUnitPrice: attempt.unitPrice }, attempt.orderId)
      if (result.orderId && result.orderStatus === 'PAID') await complete(result.orderId)
      else {
        const current = await tradeApi.payment(token, result.paymentId).catch(() => null)
        if (current?.state === 'PAID' && current.orderId) await complete(current.orderId)
        else setPaymentStatus(current ?? { id: result.paymentId, state: 'UNDER_REVIEW', orderId: null, nextAction: '관리자 확인 중입니다.' })
      }
    } catch (cause) {
      setError(cause instanceof Error ? cause : new Error('결제 승인에 실패했습니다.'))
      if (cause instanceof ApiError) {
        // 서버가 "네 화면이 낡았다"고 알려준 경우다. 그대로 두면 사용자가 같은 값으로 다시
        // 눌러 같은 거절을 반복한다 — 사용자가 고칠 수 없는 값이라 우리가 다시 읽어야 한다.
        // 더치 매물의 단가는 시간의 함수라 특히 잘 어긋난다.
        if (cause.code === 'PRICE_CHANGED' || cause.code === 'LISTING_NOT_AVAILABLE') detail.reload()
        // 포인트 잔액은 다른 탭·주문이 먼저 썼을 수 있다(payments/README §2).
        if (cause.code === 'POINTS_INSUFFICIENT') await refreshUser().catch(() => undefined)
        // 4xx는 결과가 확정된 응답이고 서버가 그 응답을 키에 저장한다 — 같은 키로 또 보내면
        // 그 거절이 그대로 재생된다. 결과를 모르는 것은 전부 같은 키를 지킨다: 5xx, 진행 중 요청,
        // 그리고 status가 0인 ApiError(NETWORK_ERROR·INVALID_RESPONSE — 응답을 못 읽었을 뿐
        // 서버는 성공했을 수 있다. 새 키로 다시 보내면 이미 자기가 산 티켓에 대고
        // 409 LISTING_NOT_AVAILABLE을 보게 된다).
        if (cause.status >= 400 && cause.status < 500 && cause.code !== 'IDEMPOTENCY_REQUEST_IN_PROGRESS') {
          writeAttempt(null)
          // 콜백으로 돌아와 확정적으로 거절됐으면 그 콜백은 끝난 것이다. 매물이 보이는 화면이면
          // 콜백 쿼리를 걷어 결제 화면으로 되돌린다 — 오류는 남기고, 다시 결제하면 새 키다.
          // 상세를 못 읽은 화면은 그대로 둔다(쿼리를 걷으면 상세 404가 홈으로 보내 오류가 사라진다).
          if (paymentKey && listing) {
            const rest = new URLSearchParams(params)
            for (const key of SUCCESS_CALLBACK_KEYS) rest.delete(key)
            setParams(rest, { replace: true })
          }
        }
        // 거절된 카드를 그대로 두면 다음 클릭이 같은 요청을 반복한다.
        if (paymentMethodId && isRefusedMethod(cause.code, attempt.offerId)) {
          const rest = methods.filter((method) => method.id !== paymentMethodId)
          setMethods(rest); setSource(rest[0]?.id ?? WIDGET)
        }
      }
    }
    finally { setSubmitting(false) }
  }

  // 토스 성공 콜백이 시도 기록과 맞으면 곧바로 승인을 확인한다. 카드 인증까지 마친 사람에게
  // 버튼을 한 번 더 누르게 하면, 누르지 않고 떠난 결제는 주문 없이 인증만 남는다.
  // 키는 시도 기록의 orderId 그대로다 — 수동 재시도와 같은 키라 두 번 보내도 주문은 하나다.
  // 상세 조회가 끝난 뒤에 보낸다 — 확정된 거절 뒤 결제 화면으로 되돌릴지(위 catch)가 매물을 읽었는지에 달렸다.
  useEffect(() => {
    if (!token || !validCallback || !callbackAttempt || !callbackPaymentKey || detail.loading) return
    const key = `${callbackAttempt.orderId}:${callbackPaymentKey}`
    if (autoConfirmed.current === key) return
    autoConfirmed.current = key
    void confirmPurchase(callbackAttempt, callbackPaymentKey)
    // confirmPurchase는 매 렌더 새로 만들어진다. 한 번만 보내는 것은 ref가 맡는다.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [token, validCallback, callbackAttempt, callbackPaymentKey, detail.loading])

  const methodLabel = (method: PaymentMethod) =>
    `${method.alias} · ${issuer(method.issuerCode).name}카드${method.cardType ? ` ${method.cardType}` : ''} ${shortNumber(method.maskedNumber)}`
  const sourceOptions: { value: number | typeof WIDGET; label: string; method: PaymentMethod | null }[] = [
    ...methods.map((method) => ({ value: method.id, label: methodLabel(method), method })),
    { value: WIDGET, label: '다른 카드로 결제', method: null },
  ]
  const selectedMethod = methods.find((method) => method.id === source) ?? null
  const selectSource = (value: number | typeof WIDGET) => {
    setSource(value); mountedAmount.current = null; setWidget(null); setPicking(false)
  }

  const startPayment = async () => {
    // 이 버튼은 상세가 있는 화면에서만 그려진다. 콜백 전용 경로에는 없다.
    if (submitting || !selectedDelivery || !listing) return
    if (offerRequested && (offerId === null || !offerPayable)) return
    const performanceTitle = detail.data?.performance.title ?? '티켓'
    if (callbackCode) {
      // 실패·취소 콜백은 청구가 없다는 확정 결과이고 이 키로는 구매 API를 부른 적도 없다.
      // 같은 키를 다시 결제창에 넣으면 토스가 쓴 주문번호로 볼 수 있으니 새 키로 시작한다.
      if (readAttempt()?.orderId === callbackOrderId) writeAttempt(null)
      // 실패 안내는 지난 시도의 것이다 — 새 시도의 결과와 섞이지 않게 콜백 값을 걷어 낸다.
      const rest = new URLSearchParams(params)
      for (const key of ['code', 'message', 'orderId']) rest.delete(key)
      setParams(rest, { replace: true })
    }
    const attempt = reuseAttempt({ listingId: listing.listingId, offerId, deliveryMethod: selectedDelivery, pointsUsed: safePoints, amount: cardAmount, unitPrice, source: cardAmount > 0 && typeof source === 'number' ? source : WIDGET })
    if (cardAmount === 0) { await confirmPurchase(attempt); return }
    if (source !== WIDGET && source !== null) { await confirmPurchase(attempt, undefined, source); return }
    if (!widget) return
    setSubmitting(true); setError(null)
    const query = new URLSearchParams({ deliveryMethod: selectedDelivery, pointsUsed: String(safePoints) })
    if (offerId) query.set('priceOfferId', String(offerId))
    const returnUrl = `${window.location.origin}/checkout/${listing.listingId}?${query}`
    try {
      await widget.requestPayment({ orderId: attempt.orderId, orderName: `${performanceTitle} ${listing.quantity}매`, successUrl: returnUrl, failUrl: returnUrl, customerEmail: user?.email, customerName: user?.nickname, customerMobilePhone: user?.phoneNumber?.replace(/\D/g, '') })
    } catch (cause) { setError(cause instanceof Error ? cause : new Error('결제창을 열지 못했습니다.')); setSubmitting(false) }
  }

  if (listingId === null) return <Navigate to="/" replace />

  // 콜백 승인 확인 자리. 자동 확인이 도는 동안은 진행 한 줄이고, 버튼은 결과를 모르는 실패
  // (시도 기록이 남은 5xx·네트워크) 뒤에만 나온다. 확정된 거절 뒤에 같은 키로 누르면 같은 거절이 재생될 뿐이다.
  // 서버가 UNDER_REVIEW라고 답한 뒤에도 버튼을 두지 않는다 — 결과는 결제 조회가 말한다.
  const callbackConfirm = validCallback && callbackAttempt && !paymentStatus
    ? (error && !submitting
      ? (callbackRetryable && <button type="button" onClick={() => confirmPurchase(callbackAttempt, callbackPaymentKey!)} className="min-h-[52px] rounded-md bg-ink text-base font-bold text-surface">결제 결과 확인하기</button>)
      : <p role="status" className="rounded-md bg-surface p-4 text-center text-sm font-semibold">서버에서 승인 결과를 확인하고 있어요…</p>)
    : null
  /** 이 결제가 토스 결제창을 여는가. 등록 카드·포인트 전액은 여기서 바로 승인까지 간다. */
  const opensWidget = cardAmount > 0 && source === WIDGET
  const waitingReason = submitting ? null
    : cardAmount > 0 && source === null ? '결제수단을 불러오고 있어요'
    : opensWidget && clientKey && !widget && !widgetError ? '결제창을 준비하고 있어요'
    : null

  // 위젯에서 돌아온 순간엔 카드가 이미 긁혔다. 매물 상세를 못 읽는다고 승인 확인까지 막으면
  // 청구만 남고 주문이 안 생긴다 — 회차 경과·판매자 숨김으로 그 매물이 404가 되는 것은 정상 경로다.
  // 결제에 필요한 값은 전부 시도 기록에 있으므로 상세 없이도 확정할 수 있다.
  if (validCallback && callbackAttempt && (detail.loading || !listing || !detail.data)) {
    return <div className="flex w-full flex-col gap-5">
      <div><p className="text-xs font-bold text-brand-green">KETIT SAFE PAY</p><h1 className="sr-only">결제 승인 확인</h1></div>
      {!detail.loading && <p role="note" className="rounded-md bg-orange-soft p-4 text-sm font-semibold">매물 정보를 불러오지 못했지만 결제는 이미 진행됐어요.</p>}
      {paymentStatus && token && <PaymentStatusPanel token={token} status={paymentStatus} onPaid={paid} onSettled={settled} />}
      {error && <ErrorState error={error instanceof ApiError ? new Error(error.userMessage) : error} title="결제를 처리하지 못했어요." />}
      {callbackConfirm}
    </div>
  }

  if (detail.notFound) return <Navigate to="/" replace />
  if (detail.loading) return <LoadingState message="결제 정보를 불러오는 중이에요." />
  if (!listing || !detail.data) return <ErrorState error={detail.error} title="결제 정보를 불러오지 못했어요." />

  return <div className="flex w-full flex-col gap-5"><div><p className="text-xs font-bold text-brand-green">KETIT SAFE PAY</p><h1 className="sr-only">{offerId ? '제안가 안전결제' : '안전결제'}</h1></div>
    <section className={`${cardClass} flex gap-4`}>{detail.data.performance.posterUrl && <img src={detail.data.performance.posterUrl} alt="" className="aspect-[2/3] w-20 shrink-0 self-start rounded-sm object-cover" />}<div className="min-w-0 flex-1">
      {/* 회차가 여럿인 공연은 제목만으로 무엇을 사는지 알 수 없다 — 상세와 같은 일시·좌석 줄을 싣는다. */}
      <h2 className="line-clamp-2 break-words font-bold">{detail.data.performance.title}</h2>
      <dl className="mt-1 text-sm text-ink-secondary">
        <div className="flex gap-2"><dt className="shrink-0">일시</dt><dd className="min-w-0 break-words font-semibold text-ink">{sessionAt(listing.sessionStartsAt)}</dd></div>
        <div className="mt-0.5 flex gap-2"><dt className="shrink-0">좌석</dt><dd className="min-w-0 break-words font-semibold text-ink">{seatLabel(listing)}</dd></div>
        <div className="mt-0.5 flex gap-2"><dt className="shrink-0">매수</dt><dd className="min-w-0 font-semibold text-ink">전량 {listing.quantity}매</dd></div>
      </dl>
      {offerId && <p className="mt-1 text-xs font-bold text-green-deep">수락된 제안 #{offerId}</p>}</div></section>
    <section><h2 className="font-bold">전달 방법</h2><div className="mt-2 flex flex-wrap gap-2">{listing.delivery.map((method) => <button key={method} type="button" aria-pressed={selectedDelivery === method} disabled={Boolean(callbackPaymentKey)} onClick={() => { setDeliveryMethod(method); mountedAmount.current = null }} className={`min-h-11 rounded-md border px-4 text-sm font-semibold ${selectedDelivery === method ? 'border-green-deep bg-green-soft' : 'border-line bg-surface'}`}>{deliveryLabel(method)}</button>)}</div></section>
    <section className="rounded-md bg-surface p-4"><div className="flex items-end justify-between"><h2 className="font-bold">포인트</h2><button type="button" disabled={Boolean(callbackPaymentKey)} onClick={() => { setPointsUsed(maxPoints); mountedAmount.current = null }} className="min-h-11 text-sm font-bold text-green-deep">전액 사용</button></div><p className="text-xs text-ink-secondary">사용 가능 {won(maxPoints)}</p>{/* type="number"는 쉼표를 못 그리고 비운 칸을 0으로 되돌려 지울 수가 없었다. 숫자 키패드는 inputMode로 둔다. */}
      <input aria-label="사용할 포인트" type="text" inputMode="numeric" autoComplete="off" placeholder="0" disabled={Boolean(callbackPaymentKey)} value={pointsUsed === null ? '' : pointsText(safePoints)} onChange={(event) => { const digits = event.target.value.replace(/\D/g, ''); setPointsUsed(digits === '' ? null : Math.min(maxPoints, Number(digits))); mountedAmount.current = null }} className="mt-2 min-h-11 w-full rounded-md border border-line px-3 tabular-nums" /></section>
    <dl className="rounded-md bg-surface p-4 text-sm"><div className="flex justify-between"><dt>티켓 금액</dt><dd>{won(unitPrice * listing.quantity)}</dd></div>{shippingFee > 0 && <div className="mt-2 flex justify-between"><dt>배송비</dt><dd>{won(shippingFee)}</dd></div>}<div className="mt-2 flex justify-between"><dt>플랫폼 수수료</dt><dd>0원</dd></div><div className="mt-2 flex justify-between"><dt>포인트 사용</dt><dd>-{won(safePoints)}</dd></div><div className="mt-3 flex justify-between border-t border-line pt-3 font-bold"><dt>카드 결제금액</dt><dd>{won(cardAmount)}</dd></div></dl>
    {cardAmount > 0 && !callbackPaymentKey && !blockedStatus && <section className="rounded-md bg-surface p-4"><h2 className="font-bold">결제수단</h2>
      {methodsFailed && <p role="note" className="mt-2 text-xs text-ink-secondary">등록된 카드를 불러오지 못해 새 카드로 결제합니다.</p>}
      {/* 고른 것 한 줄만 보여준다. 카드가 몇 장이든 결제 화면 높이가 변하지 않는다. */}
      {methods.length > 0 && <button type="button" onClick={() => setPicking(true)} className="mt-2 flex w-full items-center gap-3 rounded-md border border-line bg-surface p-3 text-left transition-colors duration-200 ease-out hover:bg-soft active:scale-[0.99]">
        {selectedMethod ? <CardFace issuerCode={selectedMethod.issuerCode} /> : <span aria-hidden="true" className="flex h-12 w-[76px] shrink-0 items-center justify-center rounded-sm border border-line bg-soft text-xs font-bold text-ink-secondary">새 카드</span>}
        <span className="min-w-0 flex-1">
          <span className="block truncate text-sm font-bold text-ink">{selectedMethod ? selectedMethod.alias : '다른 카드로 결제'}</span>
          <span className="mt-0.5 block truncate text-xs text-ink-secondary">{selectedMethod ? `${issuer(selectedMethod.issuerCode).name}카드${selectedMethod.cardType ? ` ${selectedMethod.cardType}` : ''} · ${shortNumber(selectedMethod.maskedNumber)}` : '결제창에서 카드를 입력합니다'}</span>
        </span>
        <span className="shrink-0 text-sm font-bold text-brand-green">변경 ›</span>
      </button>}
      {picking && <Modal open onClose={() => setPicking(false)} title="결제수단 선택">
        <fieldset className="flex flex-col gap-2"><legend className="sr-only">결제할 카드</legend>{sourceOptions.map((option) => <label key={option.value} className={`flex min-h-[52px] cursor-pointer items-center gap-3 rounded-md border-2 px-4 py-2 text-sm ${source === option.value ? 'border-green-deep bg-green-soft font-bold text-ink' : 'border-line bg-surface font-semibold text-ink'}`}><input type="radio" name="checkout-payment-source" checked={source === option.value} onChange={() => selectSource(option.value)} className="size-5 shrink-0 accent-green-deep" />{option.method ? <CardFace issuerCode={option.method.issuerCode} /> : <span aria-hidden="true" className="flex h-12 w-[76px] shrink-0 items-center justify-center rounded-sm border border-line bg-soft text-xs font-bold text-ink-secondary">새 카드</span>}<span className="min-w-0 flex-1">{option.label}</span></label>)}</fieldset>
      </Modal>}
      {source === WIDGET && (clientKey ? <div key={cardAmount} id="toss-payment-methods" className="mt-2 min-h-24" /> : <p role="note" className="mt-2 rounded-md bg-orange-soft p-3 text-sm">토스 클라이언트 키가 설정되지 않아 실제 결제창 연동을 확인할 수 없습니다.</p>)}
      {widgetError && <ErrorState error={widgetError} title="결제창을 불러오지 못했어요." />}</section>}
    {callbackCode && <p role="alert" className="rounded-md bg-orange-soft p-4 text-sm font-semibold">{callbackMessage || '결제가 취소됐거나 실패했어요.'} 청구되지 않았으니 다시 결제할 수 있어요.</p>}
    {callbackPaymentKey && !validCallback && <p role="alert" className="rounded-md bg-orange-soft p-4 text-sm font-semibold">결제 정보가 현재 주문과 일치하지 않습니다. URL 정보만으로 주문을 확정하지 않았습니다.</p>}
    {paymentStatus && token && <PaymentStatusPanel token={token} status={paymentStatus} onPaid={paid} onSettled={settled} />}
    {error && <ErrorState error={error instanceof ApiError ? new Error(error.userMessage) : error} title="결제를 처리하지 못했어요." />}
    {validCallback && callbackAttempt ? callbackConfirm : !callbackPaymentKey && (blockedStatus
      // 상세와 같은 안내다. 팔린 매물에 결제 버튼을 두면 누를 때마다 409 LISTING_NOT_AVAILABLE이다.
      ? <div className="grid gap-2"><p role="status" className="rounded-md bg-soft p-4 text-center text-sm font-bold text-ink-secondary">현재 {listingStatusLabel[blockedStatus]} 상태라 구매할 수 없어요.</p><Link to={`/tickets/${listing.listingId}`} className="flex min-h-11 items-center justify-center text-sm font-bold text-ink underline underline-offset-4">매물 상세로 가기</Link></div>
      : offerRequested && !offerPayable ? (offerLoading ? <LoadingState message="수락된 제안을 확인하는 중이에요." /> : <p role="alert" className="rounded-md bg-orange-soft p-4 text-sm font-semibold">이 제안으로는 결제할 수 없어요. 수락된 제안인지, 예약 시간이 남았는지 가격제안 목록에서 확인해 주세요.</p>)
      : <div className="grid gap-2">
        <button type="button" disabled={submitting || (opensWidget && (!clientKey || !widget)) || (cardAmount > 0 && source === null)} onClick={startPayment} className="min-h-[52px] rounded-md bg-ink text-base font-bold text-surface disabled:cursor-not-allowed disabled:opacity-45">{submitting ? (opensWidget ? '결제창 여는 중…' : '결제하는 중…') : cardAmount === 0 ? '포인트로 전액 결제하기' : `${won(cardAmount)} 결제하기`}</button>
        {/* 눌리지 않는 버튼에는 이유 한 줄. 결제창 준비 실패는 위 ErrorState가 말한다. */}
        {waitingReason && <p className="text-center text-xs text-ink-secondary">{waitingReason}</p>}
      </div>)}
  </div>
}
