import { useCallback, useEffect, useRef, useState } from 'react'
import { Link, useParams, useSearchParams } from 'react-router'
import { useAuth } from '../auth/AuthProvider'
import { ApiError } from '../api/client'
import type { OfferRole, PriceOffer } from '../api/priceOffers'
import { USE_MOCK_API } from '../config/runtime'
import { won } from '../data/mockData'
import Button from '../features/common/Button'
import TextField from '../features/common/TextField'
import Modal from '../features/common/Modal'
import { buttonClass } from '../features/common/buttonStyles'
import { ErrorState, LoadingState } from '../features/common/AsyncState'
import { EmptyNote } from '../features/my/ui'
import { offerWorkspace } from '../features/offers/workspace'
import { loadOffers } from '../features/offers/loadOffers'
import { canPayOffer, minimumOfferPrice, offerLabels, validateOffer } from '../features/offers/offerRules'
import { useOfferUpdates } from '../features/offers/useOfferUpdates'
import { recordAt, sessionAt } from '../features/common/datetime'

type Confirmation = { action: 'accept' | 'reject' | 'withdraw'; offer: PriceOffer; version: number }
const actionLabels = { accept: '수락', reject: '거절', withdraw: '철회' }

export default function OffersPage({ checkout = false }: { checkout?: boolean }) {
  const { ticketId } = useParams()
  const [params] = useSearchParams()
  const { token } = useAuth()
  // A different account, listing or role owns an entirely separate request lifecycle.
  return <OffersContent key={`${ticketId}:${checkout}:${params.get('role')}:${params.get('priceOfferId')}:${USE_MOCK_API ? 'preview' : token}`} checkout={checkout} />
}

function OffersContent({ checkout }: { checkout: boolean }) {
  const { ticketId } = useParams()
  const [params, setParams] = useSearchParams()
  const role: OfferRole = !checkout && params.get('role') === 'SELLER' ? 'SELLER' : 'BUYER'
  const listingId = ticketId ? Number(ticketId) : undefined
  const invalidId = ticketId !== undefined && (!/^\d+$/.test(ticketId) || !Number.isSafeInteger(listingId) || !listingId)
  const { token: authToken, user } = useAuth()
  const token = USE_MOCK_API ? (role === 'SELLER' ? 'preview-seller' : 'preview-buyer') : authToken
  const [data, setData] = useState<Awaited<ReturnType<typeof loadOffers>> | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [actionError, setActionError] = useState<{ cause: unknown; offerId: number | null } | null>(null)
  const [loading, setLoading] = useState(true)
  const [busy, setBusy] = useState(false)
  const [amount, setAmount] = useState('')
  const [fieldError, setFieldError] = useState('')
  const [notice, setNotice] = useState('')
  const [confirmation, setConfirmation] = useState<Confirmation | null>(null)
  const [now, setNow] = useState(Date.now)
  const sequence = useRef(0)
  const mutating = useRef(false)
  const loadingRef = useRef(false)
  const identity = `${token}:${role}:${ticketId ?? ''}`
  const refresh = useCallback(async () => {
    if (mutating.current || loadingRef.current) return
    if (!token || invalidId) { setError(new Error(invalidId ? '올바른 매물 번호가 아니에요.' : '로그인이 필요해요.')); setLoading(false); return }
    const generation = ++sequence.current
    loadingRef.current = true; setLoading(true)
    try {
      const next = await loadOffers(offerWorkspace, token, role, listingId)
      if (sequence.current === generation) { setData(next); setError(null) }
    } catch (cause) { if (sequence.current === generation) setError(cause) }
    finally { if (sequence.current === generation) { setLoading(false); loadingRef.current = false } }
  }, [invalidId, listingId, role, token])
  useEffect(() => {
    let active = true
    queueMicrotask(() => { if (active) void refresh() })
    const invalidateRequests = () => { active = false; sequence.current++; loadingRef.current = false }
    return invalidateRequests
  }, [refresh])
  const invalidate = useCallback(() => { void refresh() }, [refresh])
  const valid = !!data && !error && !loading && !busy
  const visible = data
  const destinations = role === 'SELLER'
    ? [...new Set([...(visible?.offers.map((row) => row.listingId) ?? []), ...(visible && listingId ? [listingId] : [])])].sort((a, b) => a - b).map((id) => `/sub/listings/${id}/price-offers`).join('|')
    : (visible?.offers ?? []).map((row) => row.priceOfferId).sort((a, b) => a - b).map((id) => `/sub/price-offers/${id}`).join('|')
  useOfferUpdates(token, destinations, invalidate)
  useEffect(() => { const timer = window.setInterval(() => setNow(Date.now()), 1000); return () => window.clearInterval(timer) }, [])
  const expired = useRef(new Set<string>())
  useEffect(() => {
    for (const offer of visible?.offers ?? []) {
      const key = `${identity}:${offer.priceOfferId}:${offer.expiresAt}`
      if (offer.status === 'ACCEPTED' && offer.expiresAt && Date.parse(offer.expiresAt) <= now && visible?.listings[offer.listingId]?.status === 'RESERVED' && !expired.current.has(key)) {
        expired.current.add(key); invalidate()
      }
    }
  }, [identity, invalidate, now, visible])

  async function mutate(action: () => Promise<unknown>, success: string, offerId: number | null = null) {
    if (!valid || mutating.current) return
    mutating.current = true; setBusy(true); setActionError(null); setNotice('')
    // Discard a refresh that started just before this write.
    const generation = ++sequence.current; loadingRef.current = false
    try {
      await action()
      if (sequence.current === generation) { setNotice(success); setAmount('') }
    } catch (cause) {
      if (sequence.current === generation) {
        setActionError({ cause, offerId })
        if (cause instanceof ApiError) setFieldError(cause.fieldMessage('offeredPrice') ?? '')
      }
    } finally {
      if (sequence.current === generation) {
        mutating.current = false; setBusy(false); setConfirmation(null)
        await refresh()
      }
    }
  }
  const listing = listingId ? visible?.listings[listingId] : undefined
  // 판매자는 자기 매물에 제안할 수 없어 구매자 관점은 늘 빈 화면이다. 역할 없이 들어오면(옛 가격제안 알림·
  // 공유 링크) 받은 제안을 연다. 역할을 직접 고른 주소는 건드리지 않는다. 미리보기의 역할은 예시 인물 전환이라 제외한다.
  // 바꾸는 동안에는 빈 구매자 화면을 비추지 않는다 — 역할이 바뀌면 이 컴포넌트가 새로 그려진다(`key`).
  const toSellerView = !checkout && !USE_MOCK_API && !!user && listing?.sellerId === user.id && !params.has('role')
  useEffect(() => {
    if (toSellerView) setParams((prev) => { prev.set('role', 'SELLER'); return prev }, { replace: true })
  }, [toSellerView, setParams])
  // 매물별 화면에서 `내가 받은 제안`은 그 매물의 판매자에게만 뜻이 있다 — 남의 매물에 제안하러 온
  // 구매자가 누르면 늘 빈 목록이다. 전체 목록(`listingId` 없음)은 누구나 두 관점을 오갈 수 있고,
  // 이미 SELLER로 들어왔으면 BUYER로 돌아갈 길은 남긴다. 미리보기는 이 버튼이 예시 구매자·판매자 전환이다.
  const showRoleToggle = !checkout && (USE_MOCK_API || !listingId || role === 'SELLER' || (!!user && listing?.sellerId === user.id))
  const offers = checkout ? visible?.offers.filter((row) => String(row.priceOfferId) === params.get('priceOfferId')) : visible?.offers
  const actionFeedback = actionError && <ErrorState error={actionError.cause} title="처리 결과를 확인해주세요." action={<p className="text-sm">자동으로 다시 보내지 않아요. 최신 목록에서 반영 여부를 확인한 뒤 다시 시도해주세요.</p>} />
  const showCreateForm = listing && role === 'BUYER' && !checkout
  const submit = () => {
    if (!listing || !token || !valid) return
    const message = validateOffer(amount, listing, visible?.offers ?? [])
    setFieldError(message)
    if (!message) void mutate(() => offerWorkspace.create(token, listing.listingId, Number(amount)), '가격을 제안했어요. 판매자의 응답을 기다려주세요.')
  }
  if (toSellerView) return <LoadingState />
  return <div className="grid gap-5">
    <div className="flex flex-wrap items-center justify-end gap-3"><h1 className="sr-only">{checkout ? '제안가 결제' : '가격제안'}</h1><Link to="/my/purchases?tab=offers" className="text-sm font-bold text-brand-green">내 제안 전체 보기</Link></div>
    {USE_MOCK_API && <div className="text-sm">{!listingId && <Link className="mt-2 inline-block font-bold underline" to="/tickets/7101/offers">예시 매물에 가격 제안하기</Link>}</div>}
    {showRoleToggle && <div className="flex flex-wrap gap-2" aria-label="제안 조회 관점">{(['BUYER', 'SELLER'] as const).map((value) => <Button key={value} variant={role === value ? 'primary' : 'secondary'} disabled={busy} aria-pressed={role === value} onClick={() => setParams((prev) => { prev.set('role', value); return prev }, { replace: true })}>{value === 'BUYER' ? '내가 보낸 제안' : '내가 받은 제안'}</Button>)}</div>}
    {USE_MOCK_API && !checkout && <p className="text-xs text-ink-secondary">미리보기에서는 위 버튼으로 예시 구매자와 판매자를 전환할 수 있어요.</p>}
    {notice && <p role="status" className="rounded-md bg-green-soft p-4 text-sm">{notice}</p>}
    {!!error && <ErrorState error={error} action={<Button onClick={invalidate}>다시 불러오기</Button>} />}
    {loading && !visible && <LoadingState />}
    {!!listingId && !!visible?.listingErrors?.[listingId] && <ErrorState error={visible.listingErrors[listingId]} title="매물 상세를 확인할 수 없어요." />}
    {visible && <Button variant="secondary" busy={loading} disabled={busy} onClick={invalidate}>최신 상태 확인</Button>}
    {listing && <section className="grid gap-2 rounded-lg border border-line bg-surface p-5"><h2 className="text-base font-extrabold">{visible?.performances?.[listing.performanceId] ?? '공연 정보를 불러오는 중이에요'}</h2><p className="text-sm text-ink-secondary">{sessionAt(listing.sessionStartsAt)} · {listing.seatGrade} · {listing.quantity}매</p><p className="text-lg font-bold">공개 가격 {won(listing.price ?? listing.currentUnitPrice)} <span className="text-xs font-normal">/ 1매</span></p></section>}
    {showCreateForm && <section className="grid gap-4 rounded-lg border border-line bg-surface p-5">
      <h2 className="text-base font-extrabold">원하는 가격을 제안해보세요</h2>
      <p className="text-sm text-ink-secondary">수락되면 10분 동안 예약돼요. 결제를 마쳐야 구매가 끝나요. 철회·거절·예약 만료도 최대 3회 한도에 들어가요.</p>
      <p className="text-sm font-bold">{listing.remainingOfferCount === null ? '현재 제안 가능 횟수를 확인할 수 없어요.' : `남은 제안 ${listing.remainingOfferCount}회`}</p>
      {!listing.offerAvailable && <p className="text-sm">현재 제안할 수 없는 매물이에요. 일반 판매·가격제안 허용·판매 중인 다른 사람의 매물에만 제안할 수 있어요.</p>}
      {listing.offerAvailable && <form className="grid gap-3" onSubmit={(event) => { event.preventDefault(); submit() }}>
        <TextField label="1매당 제안가 (원)" inputMode="numeric" value={amount} onChange={(event) => { setAmount(event.target.value); setFieldError('') }} error={fieldError} disabled={!valid || !listing.offerAvailable || listing.remainingOfferCount === null || listing.remainingOfferCount <= 0} hint={`1,000원 단위 · 최소 ${won(minimumOfferPrice(listing))} · 공개 가격 미만`} />
        {/^\d+$/.test(amount) && Number.isSafeInteger(Number(amount) * listing.quantity) && <p className="text-sm">{listing.quantity}매 제안 금액 합계 {won(Number(amount) * listing.quantity)}</p>}
        <Button type="submit" busy={busy} disabled={!valid || !listing.offerAvailable || listing.remainingOfferCount === null || listing.remainingOfferCount <= 0 || visible?.offers.some((row) => row.status === 'PENDING')}>가격 제안하기</Button>
      </form>}
      {visible?.offers.some((row) => row.status === 'PENDING') && <p className="text-sm">이미 대기 중인 제안이 있어요. 새로 제안하려면 기존 제안을 먼저 철회해주세요.</p>}
      {actionError?.offerId === null && actionFeedback}
    </section>}
    {actionError && (actionError.offerId === null ? !showCreateForm : !offers?.some((offer) => offer.priceOfferId === actionError.offerId)) && actionFeedback}
    {visible && offers?.length === 0 && <EmptyNote>{checkout ? '결제할 수 있는 본인 제안을 찾지 못했습니다.' : '아직 가격제안이 없어요.'}</EmptyNote>}
    <ul className="grid gap-4">{offers?.map((offer) => {
      const item = visible!.listings[offer.listingId]
      const seconds = Math.max(0, Math.ceil((Date.parse(offer.expiresAt ?? '') - now) / 1000))
      return <li key={offer.priceOfferId} className="grid gap-3 rounded-lg border border-line bg-surface p-5">
        <div className="flex flex-wrap items-start justify-between gap-2">
          <div className="min-w-0">
            <h2 className="text-base font-bold">{item ? (visible?.performances?.[item.performanceId] ?? '공연 정보 없음') : '삭제된 매물'}</h2>
            {item && <p className="mt-0.5 text-xs text-ink-secondary">{sessionAt(item.sessionStartsAt)} · {item.seatGrade} · {item.quantity}매</p>}
          </div>
          <span className="shrink-0 rounded-sm bg-green-soft px-2 py-1 text-xs font-bold text-brand-green">{offerLabels[offer.status]}</span>
        </div>
        {role === 'SELLER' && <p className="text-sm">{offer.buyerNickname} · {offer.buyerReviewScore === null ? '거래 후기 없음' : `거래 평점 ${offer.buyerReviewScore}`}</p>}
        <p className="text-lg font-bold">{won(offer.offeredPrice)} <span className="text-xs font-normal text-ink-secondary">/ 1매{item && ` · ${item.quantity}매 합계 ${won(offer.offeredPrice * item.quantity)}`}</span></p>
        {!item && <p className="text-sm text-ink-secondary">티켓 정보를 확인할 수 없어 더 진행할 수 없어요.</p>}
        <p className="text-xs text-ink-secondary">{recordAt(offer.createdAt)} 제안</p>
        {offer.status === 'ACCEPTED' && item && <div className="rounded-md bg-soft p-3 text-sm">{item.status === 'PAYMENT_PENDING' ? '결제 결과를 확인하고 있어요. 그동안 예약 만료 처리는 보류돼요.' : seconds > 0 ? `예약 남은 시간 ${Math.floor(seconds / 60)}분 ${seconds % 60}초 · 아직 결제 전이에요.` : '예약 시간이 지났어요. 서버에서 최종 상태를 확인하고 있어요.'}</div>}
        {!checkout && item && offer.status === 'PENDING' && <div className="flex flex-wrap gap-2">{(role === 'SELLER' ? ['accept', 'reject'] as const : ['withdraw'] as const).map((action) => <Button key={action} variant={action === 'accept' ? 'accent' : 'secondary'} disabled={!valid || (action === 'accept' && item.status !== 'AVAILABLE')} onClick={() => setConfirmation({ offer, action, version: item.version })}>{actionLabels[action]}</Button>)}</div>}
        {!checkout && role === 'BUYER' && valid && item && canPayOffer(offer, item, now) && <Link className={buttonClass('accent')} to={`/checkout/${offer.listingId}?priceOfferId=${offer.priceOfferId}`}>제안가 결제 확인</Link>}
        {checkout && <p className="rounded-md bg-soft p-4 text-sm">{valid && item && canPayOffer(offer, item, now) ? '제안가 결제 기능은 준비 중입니다. 현재 이 화면에서는 결제가 진행되지 않습니다.' : '현재 이 제안으로 결제를 진행할 수 없습니다. 최신 제안 상태를 확인해주세요.'}</p>}
        {actionError?.offerId === offer.priceOfferId && actionFeedback}
      </li>
    })}</ul>
    {confirmation && <Modal open onClose={() => { if (!busy) setConfirmation(null) }} title={`가격제안 ${actionLabels[confirmation.action]}`}><p className="mb-4 text-sm">{confirmation.action === 'accept' ? `${won(confirmation.offer.offeredPrice)} / 1매로 수락하면 해당 구매자에게 10분간 예약되며 다른 대기 제안은 모두 거절돼요. 수락만으로 결제가 끝나지는 않아요.` : confirmation.action === 'withdraw' ? '철회해도 사용한 제안 횟수는 복원되지 않아요.' : '이 제안을 거절할까요? 거절한 제안은 다시 수락할 수 없어요.'}</p><div className="flex gap-2"><Button variant="secondary" disabled={busy} onClick={() => setConfirmation(null)}>취소</Button><Button busy={busy} disabled={!valid} onClick={() => { if (!token) return; const { action, offer, version } = confirmation; void mutate(() => action === 'accept' ? offerWorkspace.accept(token, offer.priceOfferId, version) : offerWorkspace[action](token, offer.priceOfferId), `${actionLabels[action]} 요청을 처리했어요. 최신 상태를 확인해주세요.`, offer.priceOfferId) }}>확인</Button></div></Modal>}
  </div>
}
