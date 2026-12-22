import { render, screen } from '@testing-library/react'
import { MemoryRouter, Route, Routes, useParams } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, tradeApi } from '../api'
import PaymentStatusPage from './PaymentStatusPage'

vi.mock('../auth/AuthProvider', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../auth/AuthProvider')>()
  return { ...actual, useAuth: () => ({ ...actual.useAuth(), token: 'token' }) }
})

afterEach(() => vi.restoreAllMocks())

function TradeProbe() { return <p>주문 화면 {useParams().orderId}</p> }
function mount() {
  return render(<MemoryRouter initialEntries={['/payments/9']}><Routes>
    <Route path="/payments/:paymentId" element={<PaymentStatusPage />} />
    <Route path="/trade/:orderId" element={<TradeProbe />} />
  </Routes></MemoryRouter>)
}

describe('PaymentStatusPage', () => {
  // 결제 확인 중 알림(PURCHASE_REVIEW_REQUIRED)이 여는 화면이다.
  it('관리자 확인 중인 결제를 그 상태로 보이고 그 매물로 가는 길을 둔다', async () => {
    vi.spyOn(tradeApi, 'payment').mockResolvedValue({ id: 9, state: 'UNDER_REVIEW', orderId: null, nextAction: '관리자 확인 중입니다.', listingId: 5121 })
    mount()
    expect(await screen.findByText('관리자가 결제를 확인하고 있어요')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '매물 보기' })).toHaveAttribute('href', '/tickets/5121')
  })

  it('이미 확정된 결제면 그 주문으로 바로 간다', async () => {
    vi.spyOn(tradeApi, 'payment').mockResolvedValue({ id: 9, state: 'PAID', orderId: 77, nextAction: '주문 상세에서 진행 상황을 확인하세요.', listingId: 5121 })
    mount()
    expect(await screen.findByText('주문 화면 77')).toBeInTheDocument()
  })

  it('남의 결제나 없는 결제는 오류로 말한다', async () => {
    vi.spyOn(tradeApi, 'payment').mockRejectedValue(new ApiError(404, 'PAYMENT_NOT_FOUND', '결제를 찾을 수 없습니다.'))
    mount()
    expect(await screen.findByText('결제를 불러오지 못했어요.')).toBeInTheDocument()
  })
})
