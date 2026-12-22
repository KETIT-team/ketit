import { cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { MemoryRouter, Route, Routes } from 'react-router'
import { ApiError } from '../../api'
import AdminReviewsRoute, { AdminReviewsView } from './Page'
import { adminReviewApi, type AdminReviewApi, type PaymentReview, type PenaltyReview, type RefundReview, type ReviewKind, type SettlementReview } from './api'

const auth = vi.hoisted(() => ({ token: 'admin-token' as string | null, role: 'ADMIN' as string | null, loading: false }))
vi.mock('../../auth/AuthProvider', () => ({ useAuth: () => auth }))

const since = '2026-08-30T09:01:12+09:00'
const payment: PaymentReview = { paymentId: 33012, state: 'UNDER_REVIEW', path: 'AUTOMATIC', performanceTitle: '결제 공연', buyerId: 4021, buyerNickname: '앞열헌터', listingId: 5120, listingStatus: 'PAYMENT_PENDING', listingVersion: 4, agentId: 9, agentStatus: 'PAYMENT_PENDING', unitPrice: 100000, quantity: 2, shippingFee: 3000, totalAmount: 203000, unknownSince: since }
const settlement: SettlementReview = { settlementId: 771, state: 'UNDER_REVIEW', reason: 'RESULT_UNKNOWN', operationRef: 90112, orderId: 9107, orderStatus: 'CONFIRMED', orderVersion: 2, performanceTitle: '정산 공연', sellerId: 3307, sellerNickname: '막공지기', amount: 213000, waitingSince: since }
const refund: RefundReview = { refundId: 512, state: 'UNDER_REVIEW', cause: 'SELLER_CANCEL', orderId: 9107, orderStatus: 'REFUND_PENDING', orderVersion: 1, listingId: 5120, listingVersion: null, settlementState: null, performanceTitle: '환불 공연', buyerId: 4021, buyerNickname: '앞열헌터', amount: 213000, waitingSince: since }
const penalty: PenaltyReview = { penaltyId: 61, state: 'UNDER_REVIEW', orderId: 9107, orderStatus: 'CANCELLED', orderVersion: 2, performanceTitle: '페널티 공연', sellerId: 3307, sellerNickname: '막공지기', buyerId: 4021, buyerNickname: '앞열헌터', amount: 21300, waitingSince: since }

function fakeApi(items: Partial<Record<ReviewKind, unknown[]>>) {
  const list = vi.fn(async (_token: string, kind: ReviewKind, cursor?: string) => cursor
    ? { items: [], nextCursor: null, hasNext: false }
    : { items: items[kind] ?? [], nextCursor: null as string | null, hasNext: false })
  const act = vi.fn(async () => ({ state: 'SUCCEEDED' }))
  return { list, act, api: { list, act } as unknown as AdminReviewApi }
}
function open(kind: string | null, api: AdminReviewApi) {
  return render(<MemoryRouter initialEntries={[`/admin/reviews${kind ? `?kind=${kind}` : ''}`]}><Routes>
    <Route path="/admin/reviews" element={<AdminReviewsView api={api} token="admin-token" />} />
  </Routes></MemoryRouter>)
}
async function choose(name: string, note = '콘솔에서 확인했습니다') {
  fireEvent.click(await screen.findByRole('button', { name }))
  const dialog = screen.getByRole('dialog')
  if (note) fireEvent.change(within(dialog).getByLabelText('확인한 근거'), { target: { value: note } })
  return dialog
}
const submit = (dialog: HTMLElement) => fireEvent.click(within(dialog).getByRole('button', { name: '확정' }))

beforeEach(() => Object.assign(auth, { token: 'admin-token', role: 'ADMIN', loading: false }))
afterEach(() => { cleanup(); vi.restoreAllMocks() })

describe('관리자 대금 확인', () => {
  it('처음에는 결제 목록을 열고, 종류를 바꾸면 그 목록을 읽는다', async () => {
    const { api, list } = fakeApi({ payments: [payment], penalties: [penalty] })
    open(null, api)
    await screen.findByRole('heading', { name: '결제 공연' })
    expect(screen.getByText('결제 번호 33012 · 매물 번호 5120')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('link', { name: '페널티' }))
    await screen.findByRole('heading', { name: '페널티 공연' })
    expect(list).toHaveBeenLastCalledWith('admin-token', 'penalties', undefined)
    expect(screen.getByRole('link', { name: '페널티' })).toHaveAttribute('aria-current', 'page')
  })

  it('근거를 적어야 확정되고, 목록이 준 version과 대기 시각을 그대로 보낸 뒤 다시 조회한다', async () => {
    const { api, act, list } = fakeApi({ penalties: [penalty] })
    open('penalties', api)
    const dialog = await choose('페널티 공연 청구됨으로 확정', '   ')
    expect(dialog).toHaveTextContent('구매자 앞열헌터에게 21,300P를 적립합니다. 판매자 카드를 새로 청구하지 않습니다.')
    expect(within(dialog).getByRole('button', { name: '확정' })).toBeDisabled()
    fireEvent.change(within(dialog).getByLabelText('확인한 근거'), { target: { value: ' 콘솔 승인 확인 ' } })
    submit(dialog)
    expect(await screen.findByRole('status')).toHaveTextContent('페널티 공연 건을 처리했습니다')
    expect(act).toHaveBeenCalledExactlyOnceWith('admin-token', 'penalties', 61,
      { type: 'reconcile', outcome: 'SUCCEEDED', guard: { orderVersion: 2 }, round: since }, '콘솔 승인 확인')
    expect(list).toHaveBeenCalledTimes(2)
  })

  it('이미 나갔을 수 있는 정산을 실패로 확정하려 하면 두 번 나간다고 말한다', async () => {
    const { api } = fakeApi({ settlements: [settlement] })
    open('settlements', api)
    await screen.findByText('이체를 보냈지만 결과를 모릅니다. 이미 나갔을 수 있습니다.')
    const dialog = await choose('정산 공연 이체 안 됨으로 확정')
    expect(dialog).toHaveTextContent('잠시 뒤 판매자 계좌로 다시 보냅니다')
    expect(dialog).toHaveTextContent('이미 나간 돈이라면 두 번 나갑니다')
  })

  it('나간 돈이 없는 정산에는 두 번 나간다는 경고를 붙이지 않는다', async () => {
    const { api } = fakeApi({ settlements: [{ ...settlement, reason: 'RETRY_EXHAUSTED' }] })
    open('settlements', api)
    expect(await choose('정산 공연 이체 안 됨으로 확정')).not.toHaveTextContent('두 번 나갑니다')
  })

  it('분쟁 환불로 끝난 주문의 정산은 실패로 확정해도 다시 보내지 않는다고 말한다', async () => {
    const { api } = fakeApi({ settlements: [{ ...settlement, orderStatus: 'REFUND_PENDING' }] })
    open('settlements', api)
    const dialog = await choose('정산 공연 이체 안 됨으로 확정')
    expect(dialog).toHaveTextContent('다시 보내지 않습니다')
    expect(dialog).not.toHaveTextContent('두 번 나갑니다')
  })

  it('실패로 확정한 환불은 재시도만 할 수 있고, 주문이 없으면 매물 version을 보낸다', async () => {
    const { api, act } = fakeApi({ refunds: [{ ...refund, state: 'FAILED', cause: 'APPROVAL_COMPENSATION', orderId: null, orderStatus: null, orderVersion: null, listingVersion: 7 }] })
    open('refunds', api)
    await screen.findByText('환불 번호 512 · 매물 번호 5120')
    expect(screen.queryByRole('button', { name: /취소됨으로 확정/ })).not.toBeInTheDocument()
    submit(await choose('환불 공연 카드 취소 다시 시도'))
    await screen.findByRole('status')
    expect(act).toHaveBeenCalledWith('admin-token', 'refunds', 512, { type: 'retry', guard: { listingVersion: 7 }, round: since }, '콘솔에서 확인했습니다')
  })

  it.each([['SUCCEEDED', true], ['UNDER_REVIEW', true], ['FAILED', false], [null, false]])('정산 상태 %s인 주문의 환불에 이중 지급 경고가 %s', async (settlementState, warns) => {
    const { api } = fakeApi({ refunds: [{ ...refund, settlementState }] })
    open('refunds', api)
    await screen.findByRole('heading', { name: '환불 공연' })
    expect(screen.queryAllByText(/판매자 정산을 이미 보냈을 수 있습니다/)).toHaveLength(warns ? 1 : 0)
  })

  it.each([[409, '그 사이 상태가 바뀌었습니다'], [0, '처리 결과를 확인하지 못했습니다']])('%s 실패는 저절로 다시 보내지 않고 목록을 다시 읽는다', async (status, message) => {
    const { api, act, list } = fakeApi({ payments: [payment] })
    act.mockRejectedValueOnce(new ApiError(status, 'PAYMENT_NOT_REVIEWABLE', '확인 대기 상태인 결제만 판정할 수 있습니다.'))
    open('payments', api)
    submit(await choose('결제 공연 승인 안 됨으로 확정'))
    expect(await screen.findByRole('status')).toHaveTextContent(message)
    expect(screen.getByRole('alert')).toBeInTheDocument()
    expect(act).toHaveBeenCalledTimes(1); expect(list).toHaveBeenCalledTimes(2)
  })

  it('다음 페이지는 서버가 준 커서로 읽고, 빈 목록에서 첫 페이지로 돌아온다', async () => {
    const { api, list } = fakeApi({})
    list.mockResolvedValueOnce({ items: [payment], nextCursor: 'opaque', hasNext: true })
    open('payments', api)
    fireEvent.click(await screen.findByRole('button', { name: '다음 페이지' }))
    await screen.findByText('확인할 건이 없습니다.')
    expect(list).toHaveBeenLastCalledWith('admin-token', 'payments', 'opaque')
    fireEvent.click(screen.getByRole('button', { name: '첫 페이지' }))
    await screen.findByText('확인할 건이 없습니다.')
    expect(list).toHaveBeenLastCalledWith('admin-token', 'payments', undefined)
  })

  it('모르는 종류는 다른 목록으로 바꾸지 않고 알린다', () => {
    const { api, list } = fakeApi({})
    open('coupons', api)
    expect(screen.getByRole('alert')).toBeInTheDocument(); expect(list).not.toHaveBeenCalled()
  })

  it('관리자가 아니면 목록을 요청하지 않는다', () => {
    auth.role = 'USER'
    const list = vi.spyOn(adminReviewApi, 'list')
    render(<MemoryRouter><AdminReviewsRoute /></MemoryRouter>)
    expect(screen.getByRole('alert')).toBeInTheDocument(); expect(list).not.toHaveBeenCalled()
  })
})
