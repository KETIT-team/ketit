import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { tradeApi, type Order } from '../../api/commerce'
import { ApiError } from '../../api/client'
import { catalogApi } from '../../api/catalog'
import OrderChatSummary from './OrderChatSummary'
import { BackBarParentContext } from '../../AppShell/backBarParent'

vi.mock('../../config/runtime', () => ({ USE_MOCK_API: false }))
const auth = vi.hoisted(() => ({ token: 'access-token', user: null as { id: number } | null }))
vi.mock('../../auth/AuthProvider', () => ({ useAuth: () => auth }))

const order = {
  id: 9107,
  status: 'TICKET_SENT',
  version: 3,
  quantity: 1,
  totalAmount: 34000,
  allowedActions: ['CONFIRM'],
  listing: {
    performanceId: 781,
    sessionStartsAt: '2026-11-26T20:30:00+09:00',
    seatGrade: '전석',
    rowNo: '나 8',
  },
} as unknown as Order

afterEach(() => vi.restoreAllMocks())

beforeEach(() => {
  auth.user = null
  vi.spyOn(tradeApi, 'order').mockResolvedValue(order)
  vi.spyOn(tradeApi, 'confirmOrder').mockResolvedValue({ ...order, status: 'CONFIRMED', allowedActions: [] } as Order)
  vi.spyOn(tradeApi, 'markTicketReceived').mockResolvedValue({ ...order, status: 'TICKET_SENT', allowedActions: ['CONFIRM'] } as Order)
  vi.spyOn(catalogApi, 'performance').mockRejectedValue(new Error('제목 조회 생략'))
})

it('결제 후 전달 전 상태를 사용자의 다음 상황으로 안내한다', async () => {
  vi.mocked(tradeApi.order).mockResolvedValue({ ...order, status: 'PAID', allowedActions: ['MARK_TICKET_RECEIVED'] } as Order)
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  expect(await screen.findByText('티켓 전달을 기다리고 있어요')).toBeInTheDocument()
  expect(screen.queryByText('KETIT 안전거래')).not.toBeInTheDocument()
  expect(screen.queryByText(/현재 단계에 필요한 작업/)).not.toBeInTheDocument()
})

it('구매자가 수령 확인으로 판매자의 전달 완료 누락을 보완한다', async () => {
  const user = userEvent.setup()
  vi.mocked(tradeApi.order).mockResolvedValue({ ...order, status: 'PAID', allowedActions: ['MARK_TICKET_RECEIVED'] } as Order)
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  await user.click(await screen.findByRole('button', { name: '티켓 수령 확인' }))
  const dialog = screen.getByRole('dialog', { name: '티켓을 수령했나요?' })
  await user.click(within(dialog).getByRole('button', { name: '수령 확인' }))
  expect(tradeApi.markTicketReceived).toHaveBeenCalledWith('access-token', 9107, 3)
})

it('수령을 기록하면 구매확정이 아니라는 것과 다음에 누를 버튼을 같은 자리에서 말한다', async () => {
  const user = userEvent.setup()
  vi.mocked(tradeApi.order)
    .mockResolvedValueOnce({ ...order, status: 'PAID', allowedActions: ['MARK_TICKET_RECEIVED'] } as Order)
    .mockResolvedValue({ ...order, status: 'TICKET_SENT', version: 4, allowedActions: ['CONFIRM', 'OPEN_DISPUTE'] } as Order)
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  await user.click(await screen.findByRole('button', { name: '티켓 수령 확인' }))
  await user.click(within(screen.getByRole('dialog', { name: '티켓을 수령했나요?' })).getByRole('button', { name: '수령 확인' }))

  expect(await screen.findByRole('status')).toHaveTextContent('아직 구매확정은 아니에요')
  // 확정은 새로 받은 version으로 보낸다.
  await user.click(screen.getByRole('button', { name: '구매확정' }))
  await user.click(within(screen.getByRole('dialog', { name: '구매를 확정할까요?' })).getByRole('button', { name: '구매확정' }))
  expect(tradeApi.confirmOrder).toHaveBeenCalledWith('access-token', 9107, 4)
})

it('구매확정한 주문의 구매자에게만 리뷰 작성으로 가는 길을 준다', async () => {
  const confirmed = { ...order, status: 'CONFIRMED', buyerId: 7, sellerId: 8, allowedActions: ['OPEN_DISPUTE'] } as unknown as Order
  vi.mocked(tradeApi.order).mockResolvedValue(confirmed)
  auth.user = { id: 7 }
  const { unmount } = render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)
  expect(await screen.findByRole('link', { name: '리뷰 작성' })).toHaveAttribute('href', '/trade/9107/review')
  unmount()

  auth.user = { id: 8 }
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)
  await screen.findByText('주문번호 9107')
  expect(screen.queryByRole('link', { name: '리뷰 작성' })).not.toBeInTheDocument()
})

it('구매확정 전에 되돌릴 수 없는 정산 동작을 확인한다', async () => {
  const user = userEvent.setup()
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  await user.click(await screen.findByRole('button', { name: '구매확정' }))
  expect(tradeApi.confirmOrder).not.toHaveBeenCalled()

  const dialog = screen.getByRole('dialog', { name: '구매를 확정할까요?' })
  expect(within(dialog).getByText(/판매자에게 정산이 진행되며 되돌릴 수 없습니다/)).toBeInTheDocument()
  await user.click(within(dialog).getByRole('button', { name: '구매확정' }))

  expect(tradeApi.confirmOrder).toHaveBeenCalledWith('access-token', 9107, 3)
})

it('처리에 실패하면 오류를 열린 시트 안에 보이고 그 자리에서 다시 누르게 한다', async () => {
  // 전에는 시트가 열린 채 오류가 시트 뒤 화면에 그려져, 누른 사람에게는 아무 반응이 없었다.
  vi.mocked(tradeApi.confirmOrder).mockRejectedValueOnce(new ApiError(503, 'SERVICE_UNAVAILABLE', '잠시 후 다시 시도해주세요.'))
  const user = userEvent.setup()
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  await user.click(await screen.findByRole('button', { name: '구매확정' }))
  const dialog = screen.getByRole('dialog', { name: '구매를 확정할까요?' })
  await user.click(within(dialog).getByRole('button', { name: '구매확정' }))

  expect(await within(dialog).findByRole('alert')).toHaveTextContent('잠시 후 다시 시도해주세요.')
  await user.click(within(dialog).getByRole('button', { name: '구매확정' }))
  expect(tradeApi.confirmOrder).toHaveBeenCalledTimes(2)
})

it('주문 상태가 그새 바뀌어 409면 시트를 닫고 다시 불러온 화면에 오류를 보인다', async () => {
  vi.mocked(tradeApi.confirmOrder).mockRejectedValueOnce(new ApiError(409, 'VERSION_CONFLICT', '다른 곳에서 주문이 바뀌었어요.'))
  const user = userEvent.setup()
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  await user.click(await screen.findByRole('button', { name: '구매확정' }))
  await user.click(within(screen.getByRole('dialog', { name: '구매를 확정할까요?' })).getByRole('button', { name: '구매확정' }))

  expect(await screen.findByRole('alert')).toHaveTextContent('다른 곳에서 정보가 변경되었습니다')
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  expect(tradeApi.order).toHaveBeenCalledTimes(2)
})

const sellerPaid = { ...order, status: 'PAID', buyerId: 7, sellerId: 8, totalAmount: 213000, allowedActions: ['MARK_TICKET_SENT', 'CANCEL'], autoConfirmAt: '2026-11-27T20:30:00+09:00' } as unknown as Order

it('판매 취소는 사유를 적은 뒤 페널티와 되돌릴 수 없음을 한 번 더 묻는다', async () => {
  const user = userEvent.setup()
  vi.mocked(tradeApi.order).mockResolvedValue(sellerPaid)
  vi.spyOn(tradeApi, 'cancelOrder').mockResolvedValue({ ...sellerPaid, status: 'REFUND_PENDING', allowedActions: [] } as never)
  auth.user = { id: 8 }
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  await user.click(await screen.findByRole('button', { name: '판매 취소' }))
  await user.type(screen.getByLabelText('취소 사유'), '공연 일정이 겹쳤어요')
  await user.click(screen.getByRole('button', { name: '취소 확정' }))
  expect(tradeApi.cancelOrder).not.toHaveBeenCalled()

  const dialog = screen.getByRole('dialog', { name: '판매를 취소할까요?' })
  // floor(213,000 × 0.1) = 21,300 (ESCROW-PT-001)
  expect(dialog).toHaveTextContent('21,300원')
  expect(dialog).toHaveTextContent('되돌릴 수 없어요')
  await user.click(within(dialog).getByRole('button', { name: '판매 취소' }))
  expect(tradeApi.cancelOrder).toHaveBeenCalledWith('access-token', 9107, 3, '공연 일정이 겹쳤어요')
})

it('판매자의 티켓 전달 완료도 바텀시트로 한 번 더 묻는다', async () => {
  const user = userEvent.setup()
  vi.mocked(tradeApi.order).mockResolvedValue(sellerPaid)
  vi.spyOn(tradeApi, 'markTicketSent').mockResolvedValue({ ...sellerPaid, status: 'TICKET_SENT', allowedActions: [] } as never)
  auth.user = { id: 8 }
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  await user.click(await screen.findByRole('button', { name: '티켓 전달 완료' }))
  expect(tradeApi.markTicketSent).not.toHaveBeenCalled()
  const dialog = screen.getByRole('dialog', { name: '티켓을 전달했나요?' })
  await user.click(within(dialog).getByRole('button', { name: '아직 보내지 않았어요' }))
  expect(tradeApi.markTicketSent).not.toHaveBeenCalled()

  await user.click(screen.getByRole('button', { name: '티켓 전달 완료' }))
  await user.click(within(screen.getByRole('dialog', { name: '티켓을 전달했나요?' })).getByRole('button', { name: '전달 완료' }))
  expect(tradeApi.markTicketSent).toHaveBeenCalledWith('access-token', 9107, 3)
})

it('자동확정·문제 신고 기한을 서울 시각으로 보여 준다', async () => {
  vi.mocked(tradeApi.order).mockResolvedValue({ ...sellerPaid, allowedActions: ['MARK_TICKET_RECEIVED', 'OPEN_DISPUTE'] } as Order)
  auth.user = { id: 7 }
  const { unmount } = render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)
  expect(await screen.findByText('2026. 11. 27. 오후 8:30에 자동으로 구매확정돼요. 문제 신고도 그때까지 할 수 있어요.')).toBeInTheDocument()
  unmount()

  vi.mocked(tradeApi.order).mockResolvedValue({ ...sellerPaid, status: 'CONFIRMED', allowedActions: ['OPEN_DISPUTE'] } as Order)
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)
  expect(await screen.findByText('구매확정 뒤에도 2026. 11. 27. 오후 8:30까지는 문제 신고를 할 수 있어요.')).toBeInTheDocument()
})

it('분쟁 중인 주문의 구매자를 그 신고 상세로 보낸다', async () => {
  vi.mocked(tradeApi.order).mockResolvedValue({ ...sellerPaid, status: 'DISPUTED', allowedActions: [] } as Order)
  vi.spyOn(tradeApi, 'disputes').mockResolvedValue({ items: [{ id: 41, orderId: 9000 }, { id: 88, orderId: 9107 }], nextCursor: null, hasNext: false } as never)
  auth.user = { id: 7 }
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  expect(await screen.findByText(/자동 구매확정이 멈췄어요/)).toBeInTheDocument()
  expect(await screen.findByRole('link', { name: '신고 내용 보기' })).toHaveAttribute('href', '/disputes/88')
  expect(screen.queryByText(/자동으로 구매확정돼요/)).not.toBeInTheDocument()
})

it('분쟁을 목록에서 못 찾으면 분쟁 심사 내역으로 보낸다', async () => {
  vi.mocked(tradeApi.order).mockResolvedValue({ ...sellerPaid, status: 'DISPUTED', allowedActions: [] } as Order)
  vi.spyOn(tradeApi, 'disputes').mockRejectedValue(new Error('down'))
  auth.user = { id: 7 }
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)
  expect(await screen.findByRole('link', { name: '분쟁 심사 내역 보기' })).toHaveAttribute('href', '/my/disputes')
})

it.each([
  ['구매자', 11, '/my/purchases'],
  ['판매자', 22, '/my/listings'],
])('백바 뒤로를 보는 사람의 거래 목록으로 돌린다 — %s', async (_role, userId, parent) => {
  auth.user = { id: userId }
  vi.mocked(tradeApi.order).mockResolvedValue({ ...order, buyerId: 11 } as Order)
  const setParent = vi.fn()
  render(
    <BackBarParentContext.Provider value={setParent}>
      <MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>
    </BackBarParentContext.Provider>,
  )
  await vi.waitFor(() => expect(setParent).toHaveBeenLastCalledWith(parent))
})

it('결제 화면과 같은 좌석 줄을 보인다 — 좌석 번호까지', async () => {
  // 결제 화면은 `4열 9, 10번`인데 주문 화면은 `4열`에서 끊겨, 산 자리가 맞는지 대조할 수 없었다.
  vi.mocked(tradeApi.order).mockResolvedValue({
    ...order,
    quantity: 2,
    listing: { ...order.listing, seatType: 'RESERVED', seatGrade: 'R석', floor: 1, zone: 'A', rowNo: '4', seatNumbers: [9, 10] },
  } as Order)
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  expect(await screen.findByText('R석 1층 A구역 4열 9, 10번')).toBeInTheDocument()
})

it('스탠딩 주문은 좌석 대신 입장번호를 보인다', async () => {
  vi.mocked(tradeApi.order).mockResolvedValue({
    ...order,
    quantity: 2,
    listing: { ...order.listing, seatType: 'STANDING', seatGrade: '스탠딩', floor: null, zone: null, rowNo: null, seatNumbers: [], entryNo: [12, 13] },
  } as unknown as Order)
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  expect(await screen.findByText('스탠딩 · 입장번호 12, 13')).toBeInTheDocument()
})

it('주문을 불러오지 못하면 채팅이 아니라 주문 정보를 말한다', async () => {
  vi.mocked(tradeApi.order).mockRejectedValue(new ApiError(500, 'INTERNAL_ERROR', '서버 오류'))
  render(<MemoryRouter><OrderChatSummary orderId={9107} /></MemoryRouter>)

  expect(await screen.findByText('주문 정보를 불러오지 못했어요.')).toBeInTheDocument()
  expect(screen.queryByText('채팅 요청을 처리하지 못했어요.')).not.toBeInTheDocument()
})
