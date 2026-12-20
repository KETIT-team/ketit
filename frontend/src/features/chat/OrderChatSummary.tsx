import { useCallback, useEffect, useState } from 'react'
import { Link } from 'react-router'
import { useAuth } from '../../auth/AuthProvider'
import { useBackBarParent } from '../../AppShell/backBarParent'
import { catalogApi } from '../../api/catalog'
import { tradeApi, type Order } from '../../api/commerce'
import type { OrderStatus } from '../../api/types'
import { orderStatusLabel, won } from '../../data/mockData'
import { recordAt, sessionAt } from '../common/datetime'
import { seatLabel } from '../ticket/seatLabel'
import { ApiError } from '../../api/client'
import { USE_MOCK_API } from '../../config/runtime'
import { reviewWorkspace } from '../reviews/workspace'
import { useProfileResource } from '../profile/useProfileResource'
import { ErrorState, LoadingState } from '../common/AsyncState'
import { ChatError } from './ChatFeedback'
import OrderChatLink from './OrderChatLink'
import Button from '../common/Button'
import { buttonClass } from '../common/buttonStyles'
import { limitText } from '../common/textLength'
import Modal from '../common/Modal'
import { deliveryLabel } from '../common/deliveryLabels'


/** 판매자 취소 페널티 — 주문 총액의 10%, 원 미만 버림(ESCROW-PT-001). */
function cancellationPenalty(totalAmount: number): number {
  return Math.floor(totalAmount * 0.1)
}

/**
 * `다음 할 일`에 붙는 기한 한 줄. 서버의 `autoConfirmAt`(공연 시작 +24시간, AP-ORDER-003)은
 * 자동확정 시각이자 분쟁 접수 기한이다(ESCROW-STATE-006) — 같은 시각이라 한 줄로 말한다.
 */
function deadlineLine(order: Order, isBuyer: boolean): string | null {
  if (!order.autoConfirmAt) return null
  const at = recordAt(order.autoConfirmAt)
  if (order.status === 'PAID' || order.status === 'TICKET_SENT') {
    return isBuyer
      ? `${at}에 자동으로 구매확정돼요. 문제 신고도 그때까지 할 수 있어요.`
      : `구매자가 확정하지 않아도 ${at}에 자동으로 구매확정돼요.`
  }
  if (order.status === 'CONFIRMED' && isBuyer && order.allowedActions?.includes('OPEN_DISPUTE')) {
    return `구매확정 뒤에도 ${at}까지는 문제 신고를 할 수 있어요.`
  }
  return null
}

// 상태 문구는 구매 내역과 같은 표다. 결제 직후(`PAID`)만 이 화면에서 기다리는 사람의 처지를 한 문장으로 말한다.
const statusLabels: Record<OrderStatus, string> = { ...orderStatusLabel, PAID: '티켓 전달을 기다리고 있어요' }

// Existing prototype order ids are not server ids. Numeric orders use the existing REST client.
export default function OrderChatSummary({ orderId }: { orderId: number }) {
  const { token, user } = useAuth()
  const request = useCallback(async (): Promise<Order> => {
    if (!token) throw new ApiError(401, 'UNAUTHENTICATED', '로그인이 필요합니다.')
    if (!Number.isSafeInteger(orderId) || orderId <= 0) throw new ApiError(404, 'ORDER_NOT_FOUND', '주문을 찾을 수 없습니다.')
    if (!USE_MOCK_API) return tradeApi.order(token, orderId)
    const preview = await reviewWorkspace.order(token, orderId)
    // 리뷰 미리보기의 listing은 공연 id·회차만 있는 요약이라 주문 상세 좌석 카드에 쓰지 않는다.
    return { ...preview, listing: undefined, listingId: 0, unitPrice: 0, quantity: 1, shippingFee: 0, totalAmount: 0, pointsUsed: 0, cardChargedAmount: 0, version: 0, allowedActions: [] }
  }, [token, orderId])
  const { data, loading, error, reload } = useProfileResource(`${token}:${orderId}`, request)
  // 주문 응답이 공연 id만 주므로 제목은 따로 읽는다. 실패해도 나머지는 그대로 그린다 —
  // 제목이 없다고 금액·좌석·다음 할 일을 못 보여줄 이유가 없다.
  const [title, setTitle] = useState('')
  const performanceId = data?.listing?.performanceId
  useEffect(() => {
    if (!performanceId) return
    let active = true
    catalogApi.performance(performanceId)
      .then((performance) => { if (active) setTitle(performance.title) })
      .catch(() => { if (active) setTitle('') })
    return () => { active = false }
  }, [performanceId])
  const [busy, setBusy] = useState(false)
  const [actionError, setActionError] = useState<unknown>(null)
  const [confirmOpen, setConfirmOpen] = useState(false)
  const [receiptOpen, setReceiptOpen] = useState(false)
  const [cancelOpen, setCancelOpen] = useState(false)
  /** 사유를 적은 뒤 한 번 더 묻는 시트. 판매 취소는 카드 페널티가 붙고 되돌릴 수 없다(ESCROW-PT-001). */
  const [cancelConfirmOpen, setCancelConfirmOpen] = useState(false)
  const [sentOpen, setSentOpen] = useState(false)
  /** 방금 수령을 기록했는가. 기록 뒤에는 `구매확정` 버튼이 하나 더 생길 뿐이라 다음에 할 일이 이어진다는 것이 보이지 않았다(ESCROW-STATE-010). */
  const [justReceived, setJustReceived] = useState(false)
  const [reason, setReason] = useState('')
  const closeSheets = () => { setConfirmOpen(false); setReceiptOpen(false); setCancelOpen(false); setCancelConfirmOpen(false); setSentOpen(false) }
  /** 사람이 시트를 닫으면 그 시트에 보이던 오류도 거둔다. */
  const dismiss = (close: () => void) => { if (busy) return; close(); setActionError(null) }
  const mutate = async (action: () => Promise<unknown>, onDone?: () => void) => {
    if (busy) return
    setBusy(true); setActionError(null); setJustReceived(false)
    try { await action(); closeSheets(); setReason(''); onDone?.(); await reload() }
    catch (cause) {
      setActionError(cause)
      // 409는 그새 주문 상태가 바뀐 것이다 — 이 행동이 더는 없을 수 있으니 시트를 닫고 다시 불러온다.
      // 그 밖(네트워크·5xx)은 시트에 남겨 그 자리에서 다시 누르게 한다. 전에는 어느 쪽이든 시트가
      // 열린 채 오류가 시트 뒤 화면에 그려져, 누른 사람에게는 아무 반응이 없었다.
      if (cause instanceof ApiError && cause.status === 409) { closeSheets(); void reload() }
    }
    finally { setBusy(false) }
  }
  const sheetOpen = confirmOpen || receiptOpen || sentOpen || cancelConfirmOpen
  const sheetError = !!actionError && <div className="mt-4"><ErrorState error={actionError} title="처리하지 못했어요." /></div>
  const isBuyer = !!data && user?.id === data.buyerId
  // 백바 뒤로는 보는 사람의 거래 목록이다 — 구매자는 구매 관리, 판매자는 판매 관리.
  useBackBarParent(data ? (isBuyer ? '/my/purchases' : '/my/listings') : null)
  // 주문 상세의 `dispute`는 아직 비어 온다(OrderDetailResponse). 구매자는 자기 분쟁 목록에서
  // 이 주문의 분쟁을 찾아 상세로 보낸다. 못 찾으면 목록으로 보낸다. 판매자에게는 목록이 없다.
  const [disputeId, setDisputeId] = useState<number | null>(null)
  const disputed = data?.status === 'DISPUTED' && isBuyer
  const disputedOrderId = disputed ? data.id : null
  useEffect(() => {
    if (!disputedOrderId || !token || USE_MOCK_API) return
    let active = true
    tradeApi.disputes(token)
      .then((page) => { if (active) setDisputeId(page.items.find(item => item.orderId === disputedOrderId)?.id ?? null) })
      .catch(() => { if (active) setDisputeId(null) })
    return () => { active = false }
  }, [disputedOrderId, token])
  const deadline = data ? deadlineLine(data, isBuyer) : null
  const penalty = data ? cancellationPenalty(data.totalAmount) : 0
  return <div className="grid w-full gap-4"><h1 className="sr-only">주문 상세</h1>
    {loading && <LoadingState />}{!!error && <ChatError error={error} title="주문 정보를 불러오지 못했어요." retry={() => void reload()} />}
    {data && <>
      {/* 무슨 티켓인지가 이 화면에 한 줄도 없었다. 구매 내역에서 들어오면 공연·좌석·금액이
          모두 사라져, 주문번호와 버튼만 남은 화면이 된다. */}
      {data.listing && <section className="grid gap-3 rounded-lg border border-line bg-surface p-4">
        <p className="w-fit rounded-pill bg-orange-soft px-2 py-0.5 text-xs font-semibold text-ink">{statusLabels[data.status]}</p>
        <div>
          <h2 className="text-base font-extrabold text-ink">{title || '공연 정보를 불러오는 중이에요'}</h2>
          <p className="mt-1 text-sm text-ink-secondary">{sessionAt(data.listing.sessionStartsAt)}</p>
        </div>
        <dl className="grid grid-cols-2 gap-2 text-sm">
          <div><dt className="text-xs text-ink-secondary">좌석</dt><dd className="font-bold">{seatLabel(data.listing)}</dd></div>
          <div><dt className="text-xs text-ink-secondary">매수</dt><dd className="font-bold">{data.quantity}매</dd></div>
          {data.deliveryMethod && <div><dt className="text-xs text-ink-secondary">전달 방법</dt><dd className="font-bold">{deliveryLabel(data.deliveryMethod)}</dd></div>}
          <div><dt className="text-xs text-ink-secondary">결제 금액</dt><dd className="font-bold">{won(data.totalAmount)}</dd></div>
        </dl>
        <p className="text-xs text-ink-secondary">주문번호 {data.id}</p>
      </section>}
      <section className="grid gap-3 rounded-lg border border-line bg-surface p-4"><h2 className="font-bold text-ink">다음 할 일</h2>
        <div className="grid gap-2 sm:grid-cols-2"><OrderChatLink orderId={data.id} />
          {data.allowedActions?.includes('MARK_TICKET_SENT') && <Button busy={busy} onClick={() => setSentOpen(true)}>티켓 전달 완료</Button>}
          {data.allowedActions?.includes('MARK_TICKET_RECEIVED') && <Button busy={busy} onClick={() => setReceiptOpen(true)}>티켓 수령 확인</Button>}
          {data.allowedActions?.includes('CONFIRM') && <Button busy={busy} onClick={() => setConfirmOpen(true)}>구매확정</Button>}
          {data.allowedActions?.includes('OPEN_DISPUTE') && <Link className={buttonClass('secondary')} to={`/trade/${data.id}/dispute`}>문제 신고</Link>}
          {data.allowedActions?.includes('CANCEL') && <Button variant="danger" disabled={busy} onClick={() => setCancelOpen(value => !value)}>판매 취소</Button>}
        </div>
        {cancelOpen && <form className="grid gap-2 rounded-md bg-soft p-3" onSubmit={event => { event.preventDefault(); if (reason.trim()) setCancelConfirmOpen(true) }}><label className="text-sm font-bold" htmlFor="cancel-reason">취소 사유</label><textarea id="cancel-reason" value={reason} maxLength={500} onChange={event => setReason(limitText(event.target.value, 500))} className="min-h-24 rounded-md border border-line bg-surface p-3" placeholder="구매자에게 전달할 취소 사유를 입력하세요." /><Button type="submit" variant="danger" busy={busy} disabled={!reason.trim()}>취소 확정</Button></form>}
        {deadline && <p className="text-sm text-ink-secondary">{deadline}</p>}
        {data.status === 'DISPUTED' && <p className="text-sm text-ink-secondary">{isBuyer ? '문제 신고가 접수돼 자동 구매확정이 멈췄어요. 심사 결과는 알림으로 알려 드려요.' : '구매자가 문제를 신고해 자동 구매확정과 정산이 멈췄어요. 심사 결과는 알림으로 알려 드려요.'}</p>}
        {disputed && <Link className={buttonClass('secondary')} to={disputeId ? `/disputes/${disputeId}` : '/my/disputes'}>{disputeId ? '신고 내용 보기' : '분쟁 심사 내역 보기'}</Link>}
        {/* 수령 확인은 구매확정이 아니다(ESCROW-STATE-010). 구매확정은 TICKET_SENT에서만 받으므로(ESCROW-STATE-002)
            같은 자리에서 이어서 누를 수 있게 말해 준다 — 자동으로 확정하지는 않는다. */}
        {justReceived && data.allowedActions?.includes('CONFIRM') && <p role="status" className="rounded-md bg-green-soft p-3 text-sm text-ink">티켓 수령을 기록했어요. 아직 구매확정은 아니에요 — 이상이 없으면 <b>구매확정</b>을 눌러 주세요.</p>}
        {/* 구매확정 뒤 리뷰로 가는 길은 구매 목록 카드에만 있었다(S15P21B105-274). 구매자에게만 보인다. */}
        {data.status === 'CONFIRMED' && user?.id === data.buyerId && <Link className={buttonClass('secondary')} to={`/trade/${data.id}/review`}>리뷰 작성</Link>}
        {data.allowedActions?.includes('MARK_TICKET_SENT') && <p className="text-xs text-ink-secondary">티켓을 보냈다면 전달 완료를 눌러 구매자가 수령 확인과 구매확정을 진행할 수 있게 해주세요.</p>}
      </section>
      {!!actionError && !sheetOpen && <ErrorState error={actionError} title="처리하지 못했어요." action={<Button variant="secondary" onClick={() => void reload()}>다시 불러오기</Button>} />}
      <Link className="inline-flex min-h-11 items-center justify-center text-sm font-bold text-ink-secondary underline" to="/chat">전체 주문 채팅 보기</Link>
      <Modal open={confirmOpen} onClose={() => dismiss(() => setConfirmOpen(false))} title="구매를 확정할까요?" placement="bottom">
        <p className="text-sm leading-6 text-ink-secondary">티켓을 정상적으로 전달받고 사용할 수 있는지 확인해주세요. 구매확정 후에는 판매자에게 정산이 진행되며 되돌릴 수 없습니다.</p>
        {sheetError}
        <div className="mt-4 flex gap-2">
          <Button variant="secondary" disabled={busy} onClick={() => dismiss(() => setConfirmOpen(false))}>취소</Button>
          <Button busy={busy} onClick={() => token && void mutate(() => tradeApi.confirmOrder(token, data.id, data.version))}>구매확정</Button>
        </div>
      </Modal>
      <Modal open={receiptOpen} onClose={() => dismiss(() => setReceiptOpen(false))} title="티켓을 수령했나요?" placement="bottom">
        <p className="text-sm leading-6 text-ink-secondary">실제로 티켓을 전달받은 경우에만 확인해주세요. 수령 확인 뒤에는 구매확정 버튼이 열리며, 문제가 있으면 문제 신고를 선택할 수 있어요.</p>
        {sheetError}
        <div className="mt-4 flex gap-2">
          <Button variant="secondary" disabled={busy} onClick={() => dismiss(() => setReceiptOpen(false))}>아직 받지 못했어요</Button>
          <Button busy={busy} onClick={() => token && void mutate(() => tradeApi.markTicketReceived(token, data.id, data.version), () => setJustReceived(true))}>수령 확인</Button>
        </div>
      </Modal>
      <Modal open={sentOpen} onClose={() => dismiss(() => setSentOpen(false))} title="티켓을 전달했나요?" placement="bottom">
        <p className="text-sm leading-6 text-ink-secondary">구매자에게 티켓을 실제로 보낸 뒤에만 눌러 주세요. 전달 완료를 누르면 구매자가 구매확정을 할 수 있게 되고, 판매 취소는 더 이상 할 수 없어요.</p>
        {sheetError}
        <div className="mt-4 flex gap-2">
          <Button variant="secondary" disabled={busy} onClick={() => dismiss(() => setSentOpen(false))}>아직 보내지 않았어요</Button>
          <Button busy={busy} onClick={() => token && void mutate(() => tradeApi.markTicketSent(token, data.id, data.version))}>전달 완료</Button>
        </div>
      </Modal>
      <Modal open={cancelConfirmOpen} onClose={() => dismiss(() => setCancelConfirmOpen(false))} title="판매를 취소할까요?" placement="bottom">
        <p className="text-sm leading-6 text-ink-secondary">판매를 취소하면 구매자에게 결제 금액 전액이 환불되고, 등록한 카드로 <b className="text-ink">취소 페널티 {won(penalty)}</b>(주문 금액의 10%)이 결제돼요. 페널티는 구매자에게 포인트로 보상돼요.</p>
        <p className="mt-2 text-sm font-semibold leading-6 text-ink">취소한 주문은 되돌릴 수 없어요.</p>
        {sheetError}
        <div className="mt-4 flex gap-2">
          <Button variant="secondary" disabled={busy} onClick={() => dismiss(() => setCancelConfirmOpen(false))}>돌아가기</Button>
          <Button variant="danger" busy={busy} onClick={() => token && reason.trim() && void mutate(() => tradeApi.cancelOrder(token, data.id, data.version, reason.trim()))}>판매 취소</Button>
        </div>
      </Modal>
    </>}
  </div>
}
