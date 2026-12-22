import { act, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { tradeApi } from '../../api'
import PaymentStatusPanel from './PaymentStatusPanel'

afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks() })

const awaiting = { id: 9, state: 'AWAITING_RESULT' as const, orderId: null, nextAction: '결제 결과를 확인하는 중입니다.' }

describe('PaymentStatusPanel', () => {
  it('결과를 기다리는 결제는 스스로 다시 물어, 확정되면 주문으로 보낸다', async () => {
    vi.useFakeTimers()
    const payment = vi.spyOn(tradeApi, 'payment').mockResolvedValueOnce({ id: 9, state: 'PAID', orderId: 77, nextAction: '주문 상세에서 진행 상황을 확인하세요.' })
    const onPaid = vi.fn()
    render(<PaymentStatusPanel token="t" status={awaiting} onPaid={onPaid} />)
    expect(screen.getByText('결제 결과 확인 중')).toBeInTheDocument()
    await act(async () => { await vi.advanceTimersByTimeAsync(3000) })
    expect(payment).toHaveBeenCalledWith('t', 9)
    expect(onPaid).toHaveBeenCalledWith(77)
  })

  it('관리자 확인으로 넘어가면 그렇게 말하고, 끝난 상태에서는 더 묻지 않는다', async () => {
    vi.useFakeTimers()
    const payment = vi.spyOn(tradeApi, 'payment')
      .mockResolvedValueOnce({ id: 9, state: 'UNDER_REVIEW', orderId: null, nextAction: '관리자 확인 중입니다.' })
      .mockResolvedValueOnce({ id: 9, state: 'FAILED', orderId: null, nextAction: '카드 승인이 거절되었습니다.' })
    const onSettled = vi.fn()
    render(<PaymentStatusPanel token="t" status={awaiting} onPaid={vi.fn()} onSettled={onSettled} />)
    await act(async () => { await vi.advanceTimersByTimeAsync(3000) })
    expect(screen.getByText('관리자가 결제를 확인하고 있어요')).toBeInTheDocument()
    await act(async () => { await vi.advanceTimersByTimeAsync(30_000) })
    expect(screen.getByText('결제가 완료되지 않았어요')).toBeInTheDocument()
    expect(onSettled).toHaveBeenCalledWith(expect.objectContaining({ state: 'FAILED' }))
    await act(async () => { await vi.advanceTimersByTimeAsync(120_000) })
    expect(payment).toHaveBeenCalledTimes(2)
  })
})
