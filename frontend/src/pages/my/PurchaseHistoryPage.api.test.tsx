import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { tradeApi, type BuyerOrderItem } from '../../api'
import PurchaseHistoryPage from './PurchaseHistoryPage'

vi.mock('../../config/runtime', () => ({ USE_MOCK_API: false }))
vi.mock('../../auth/AuthProvider', () => ({ useAuth: () => ({ token: 'access-token' }) }))

function order(id: number, status: BuyerOrderItem['status'], title: string, sessionStartsAt: string) {
  return {
    id, status, totalAmount: 110000, quantity: 1,
    listing: { performanceTitle: title, sessionStartsAt, venueName: '테스트홀', seatGrade: 'R석' },
  } as BuyerOrderItem
}

const future = '2099-01-01T19:30:00+09:00'
const past = '2020-01-01T19:30:00+09:00'
const orders = [
  order(1, 'CANCELLED', '공연 전 취소', future),
  order(2, 'REFUNDED', '공연 전 환불', future),
  order(3, 'DISPUTED', '공연 후 분쟁', past),
  order(4, 'PAID', '공연 후 양도 대기', past),
  order(5, 'CONFIRMED', '공연 후 구매확정', past),
]

afterEach(() => vi.restoreAllMocks())

describe('PurchaseHistoryPage 탭 기준', () => {
  // 공연 시각으로 가르면 공연 전 취소가 `진행 중`에, 공연 후 분쟁이 `지난 거래`에 들어갔다.
  it('공연 시각이 아니라 주문 상태로 진행 중과 지난 거래를 가른다', async () => {
    vi.spyOn(tradeApi, 'orders').mockResolvedValue({ items: orders, nextCursor: null, hasNext: false })
    const user = userEvent.setup()
    render(<MemoryRouter initialEntries={['/my/purchases']}><PurchaseHistoryPage /></MemoryRouter>)

    expect(await screen.findByText('공연 후 분쟁')).toBeInTheDocument()
    expect(screen.getByText('공연 후 양도 대기')).toBeInTheDocument()
    expect(screen.queryByText('공연 전 취소')).not.toBeInTheDocument()
    expect(screen.queryByText('공연 전 환불')).not.toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: '지난 거래' }))
    expect(screen.getByText('공연 전 취소')).toBeInTheDocument()
    expect(screen.getByText('공연 전 환불')).toBeInTheDocument()
    expect(screen.getByText('공연 후 구매확정')).toBeInTheDocument()
    expect(screen.queryByText('공연 후 분쟁')).not.toBeInTheDocument()
  })

  // 같은 주문을 구매 내역은 `양도 대기`·`분쟁 접수됨`·`취소됨`, 주문 채팅 요약은 `티켓 전달`·`문제 확인 중`·
  // `판매자 취소`로 불렀다. 상태 문구는 한 표(orderStatusLabel)에서 온다.
  it('주문 상태를 채팅 요약과 같은 말로 부른다', async () => {
    vi.spyOn(tradeApi, 'orders').mockResolvedValue({ items: orders, nextCursor: null, hasNext: false })
    const user = userEvent.setup()
    render(<MemoryRouter initialEntries={['/my/purchases']}><PurchaseHistoryPage /></MemoryRouter>)

    expect((await screen.findByText('공연 후 양도 대기')).closest('article')).toHaveTextContent('전달 대기')
    expect(screen.getByText('공연 후 분쟁').closest('article')).toHaveTextContent('분쟁 처리 중')
    await user.click(screen.getByRole('button', { name: '지난 거래' }))
    expect(screen.getByText('공연 전 취소').closest('article')).toHaveTextContent('판매자 취소')
  })
})
