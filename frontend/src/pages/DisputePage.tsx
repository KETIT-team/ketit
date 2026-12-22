import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, Navigate, useLocation, useNavigate, useParams } from 'react-router'
import { ApiError, type DisputeReason, type Order } from '../api'
import { useAuth } from '../auth/AuthProvider'
import { USE_MOCK_API } from '../config/runtime'
import { useStore } from '../data/store'
import Button from '../features/common/Button'
import { buttonClass } from '../features/common/buttonStyles'
import { ErrorState, LoadingState } from '../features/common/AsyncState'
import CharCounter from '../features/common/CharCounter'
import { limitText } from '../features/common/textLength'
import UnsavedChangesGuard from '../features/common/UnsavedChangesGuard'
import { createDispute, disputeToken, findOrderDispute, loadDisputeOrder } from '../features/disputes/workspace'
import EvidencePicker from '../features/trade/EvidencePicker'

/** 주문 상태 충돌(ORDER_NOT_MUTABLE)의 이 화면 문구. 공통 문구는 모든 주문 명령에 맞춘 말이라 여기서 덮는다. */
const NOT_OPENABLE = '현재 주문 상태에서는 문제 신고를 접수할 수 없습니다.'

const reasons: { id: DisputeReason; label: string }[] = [
  { id: 'TICKET_NOT_DELIVERED', label: '기한 내 티켓 미전달' },
  { id: 'TICKET_INFO_MISMATCH', label: '티켓 정보 불일치' },
  { id: 'FALSE_ADJACENCY', label: '허위 연석 (지정석 연석 보증 불일치)' },
  { id: 'UNUSABLE_OR_DUPLICATE_TICKET', label: '현장 입장 불가·중복 또는 무효 티켓' },
  { id: 'FALSE_FACE_VALUE', label: '표시된 정가가 실제 티켓과 다름' },
  { id: 'OTHER', label: '기타 분쟁 사유' },
]

/**
 * 허위 연석은 판매자가 연석을 보증한 지정석 2매 이상에만 성립한다(trade-api의 동결된 연석 규칙). 그 밖의 주문에서
 * 고르면 설명·증빙을 다 적고 낸 뒤에야 422로 거절되므로 사유째 내놓지 않는다. 주문 응답에 매물 요약이 없으면
 * 판단하지 않고 서버에 맡긴다.
 */
function adjacencyClaimable(order: Order | null): boolean {
  const seat = order?.listing
  if (!seat) return true
  return seat.seatType === 'RESERVED' && seat.sellerAttestedAdjacent && (seat.seatNumbers?.length ?? 0) >= 2
}

/** 첨부 칸 아래에 둘 오류. 그 밖의 422(연석 규칙·값 검증)는 첨부와 무관해 접수 오류 자리에 둔다. */
const EVIDENCE_ERRORS = new Set(['EVIDENCE_TOO_MANY', 'EVIDENCE_TOO_LARGE', 'EVIDENCE_TYPE_NOT_ALLOWED', 'VIDEO_TOO_MANY', 'VIDEO_TOO_LONG'])
const isEvidenceError = (error: unknown): error is ApiError => error instanceof ApiError && EVIDENCE_ERRORS.has(error.code)

export default function DisputePage() {
  const { orderId } = useParams()
  const navigate = useNavigate()
  const { token: authToken, user } = useAuth()
  const location = useLocation()
  const token = disputeToken(authToken)
  const { getOrder, disputeOrder } = useStore()
  // 숫자 주문번호(채팅·주문 상세에서 오는 경로)는 API 계열 주문을 읽고,
  // 슬러그 주문(프로토타입 화면에서 오는 경로)만 스토어에서 읽는다.
  const numericOrder = /^[1-9][0-9]*$/.test(orderId ?? '')
  const previewOrder = USE_MOCK_API && !numericOrder ? getOrder(orderId ?? '') : null
  const [apiOrder, setApiOrder] = useState<Order | null>(null)
  const [existingDisputeId, setExistingDisputeId] = useState<number | null>(null)
  const [loadError, setLoadError] = useState<unknown>(null)
  const [loading, setLoading] = useState(!USE_MOCK_API || /^[1-9][0-9]*$/.test(orderId ?? ''))
  const [reason, setReason] = useState<DisputeReason | ''>('')
  const [description, setDescription] = useState('')
  const [evidence, setEvidence] = useState<File[]>([])
  const [validation, setValidation] = useState('')
  const [submitError, setSubmitError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)
  // 접수가 성공하면 선다. 상세로 가는 이동까지 이탈 경고가 막으면 안 된다.
  const saved = useRef(false)

  useEffect(() => {
    if ((USE_MOCK_API && !numericOrder) || !token || !orderId) return
    let active = true
    loadDisputeOrder(token, orderId)
      .then(async order => {
        // 분쟁 알림(접수·판정)의 푸시 경로가 이 화면이다. 이미 분쟁이 있는 주문이면
        // 신고 불가 오류 대신 그 분쟁 상세로 보내야 해서, 신고할 수 없는 주문일 때만 찾는다.
        // 찾기 실패는 삼킨다 — 아래 "이미 접수된 분쟁" 안내가 받는다.
        const disputeId = order && !order.allowedActions?.includes('OPEN_DISPUTE')
          ? await findOrderDispute(token, order.id).catch(() => null)
          : null
        if (active) { setApiOrder(order); setExistingDisputeId(disputeId) }
      })
      .catch(error => { if (active) setLoadError(error) })
      .finally(() => { if (active) setLoading(false) })
    return () => { active = false }
  }, [orderId, token, numericOrder])

  if (!orderId) return <Navigate to="/my/purchases" replace />
  if (!token) return <Navigate to="/login" replace state={{ from: `${location.pathname}${location.search}` }} />
  const requestToken = token
  if (USE_MOCK_API && !numericOrder && !previewOrder) return <Navigate to="/" replace />
  if (loading) return <LoadingState message="주문의 문제 신고 가능 상태를 확인하는 중이에요." />
  if (loadError) return <ErrorState error={loadError} title="주문을 확인하지 못했어요." />

  const version = apiOrder?.version ?? 0
  const canOpen = USE_MOCK_API && !numericOrder
    ? previewOrder?.status === 'PAID' || previewOrder?.status === 'TICKET_SENT' || previewOrder?.status === 'CONFIRMED'
    : apiOrder?.allowedActions?.includes('OPEN_DISPUTE') === true
  if (existingDisputeId !== null) return <Navigate to={`/disputes/${existingDisputeId}`} replace />
  if (!canOpen && apiOrder?.status === 'DISPUTED') {
    // 판매자에게는 분쟁 목록이 없어(ESCROW-DISPUTE-008) 주문 번호로 분쟁을 찾지 못한다.
    // 분쟁 알림의 refId가 분쟁 번호이므로 판매자는 알림함에서 상세로 들어간다.
    const seller = user != null && apiOrder.sellerId === user.id
    return <div role="status" className="rounded-md border border-line bg-surface p-5 text-sm text-ink">
      <p className="font-bold">이미 접수된 분쟁이 있어요.</p>
      <p className="mt-1 text-ink-secondary">관리자가 검토하는 동안 이 주문은 새로 신고할 수 없어요. 진행 상황은 분쟁 상세에서 확인해주세요.</p>
      <div className="mt-3 flex flex-wrap gap-2">
        {seller
          ? <Link to="/notifications" className={buttonClass('primary')}>알림에서 분쟁 보기</Link>
          : <Link to="/my/disputes" className={buttonClass('primary')}>분쟁 내역 보기</Link>}
        <Button variant="secondary" onClick={() => navigate(`/trade/${orderId}`)}>주문으로 돌아가기</Button>
      </div>
    </div>
  }
  if (!canOpen) return <ErrorState error={new Error(NOT_OPENABLE)} title="문제 신고를 접수할 수 없어요." action={<Button variant="secondary" onClick={() => navigate(`/trade/${orderId}`)}>주문으로 돌아가기</Button>} />

  const offered = adjacencyClaimable(apiOrder) ? reasons : reasons.filter(item => item.id !== 'FALSE_ADJACENCY')

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (busy || !orderId) return
    setValidation(''); setSubmitError(null)
    if (!reason) { setValidation('신고 사유를 선택해주세요.'); return }
    const trimmed = description.trim()
    if (!trimmed) { setValidation('상세 내용을 입력해주세요.'); return }
    if (trimmed.length > 1000) { setValidation('상세 내용은 1000자까지 입력할 수 있습니다.'); return }
    setBusy(true)
    try {
      const result = await createDispute(requestToken, orderId, { version, reason, description: trimmed }, evidence)
      saved.current = true
      if (USE_MOCK_API && !numericOrder) disputeOrder(orderId)
      navigate(`/disputes/${result.id}`, { replace: true })
    } catch (cause) { setSubmitError(cause) }
    finally { setBusy(false) }
  }

  return <form className="flex w-full flex-col gap-5" onSubmit={event => void submit(event)}>
    <h1 className="sr-only">거래 문제 신고 (분쟁)</h1>
    <div className="rounded-md border border-orange bg-orange-soft p-4"><strong className="text-sm font-bold text-ink">접수 즉시 정산이 보류돼요</strong><p className="mt-1 text-xs leading-relaxed text-ink">관리자가 증빙과 거래 채팅을 검토할 때까지 구매확정·판매자 정산·환불이 모두 멈춥니다.</p></div>
    <fieldset disabled={busy} className="flex flex-col gap-2"><legend className="mb-2 text-sm font-bold text-ink">신고 사유를 선택해주세요 (필수)</legend>{offered.map(item => <label key={item.id} className={`flex min-h-[52px] cursor-pointer items-center gap-3 rounded-md border-2 px-4 py-2 text-sm ${reason === item.id ? 'border-green-deep bg-green-soft font-bold text-ink' : 'border-line bg-surface font-semibold text-ink'}`}><input type="radio" name="dispute-reason" value={item.id} checked={reason === item.id} onChange={() => { setReason(item.id); setValidation('') }} className="size-5 shrink-0 accent-green-deep" />{item.label}</label>)}</fieldset>
    <label className="flex flex-col gap-1.5"><span className="text-sm font-bold text-ink">상세 내용 설명 (필수)</span><textarea value={description} disabled={busy} onChange={event => { setDescription(limitText(event.target.value, 1000)); setValidation('') }} rows={5} maxLength={1000} aria-describedby="description-count" className="resize-none rounded-md border border-line bg-surface p-3 text-sm text-ink" /><CharCounter id="description-count" value={description} max={1000} /></label>
    <EvidencePicker value={evidence} onChange={files => { setEvidence(files); setSubmitError(null) }} busy={busy} error={isEvidenceError(submitError) ? submitError.userMessage : undefined} />
    <div className="rounded-md bg-soft p-4"><strong className="text-sm font-bold text-ink">관리자 분쟁 조정 절차</strong><p className="mt-1 text-xs leading-relaxed text-ink-secondary">제출 증빙·주문 정보·거래 채팅이 신고 사유를 명확히 뒷받침하면 전액 환불을 승인하고, 그렇지 않으면 환불을 거절합니다. 부분환불이나 자동 판정은 없습니다.</p></div>
    {validation && <p role="alert" className="rounded-md bg-orange-soft px-4 py-3 text-sm font-bold text-ink">{validation}</p>}
    {!!submitError && !isEvidenceError(submitError) && <ErrorState error={submitError instanceof ApiError && submitError.code === 'ORDER_NOT_MUTABLE' ? new Error(NOT_OPENABLE) : submitError} title="문제 신고를 접수하지 못했어요." />}
    <Button type="submit" busy={busy}>이 사유로 문제 신고 접수하기</Button>
    {(reason !== '' || description !== '' || evidence.length > 0) && <UnsavedChangesGuard saved={saved} />}
  </form>
}
