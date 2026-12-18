import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { beforeEach, expect, it, vi } from 'vitest'
import { ApiError } from '../../api/client'
import { createPointsPreview, pointsWorkspace } from '../../features/points/workspace'
import PointsPage from './PointsPage'

const auth = vi.hoisted(() => ({ token: 'owner' as string | null }))
vi.mock('../../auth/AuthProvider', () => ({ useAuth: () => auth }))
beforeEach(() => { vi.restoreAllMocks(); auth.token = 'owner'; Object.assign(pointsWorkspace, createPointsPreview()) })
const view = () => <MemoryRouter><PointsPage /></MemoryRouter>
it('shows the server balance, signed types, cursor pages and keyboard navigation', async () => {
  vi.spyOn(pointsWorkspace, 'balance').mockResolvedValue(1234)
  const list = vi.spyOn(pointsWorkspace, 'list')
  render(view())
  expect(await screen.findByText('1,234 P')).toBeInTheDocument()
  expect(screen.getAllByText('구매 사용').length).toBeGreaterThan(0)
  expect(screen.getAllByText('-5,000 P').length).toBeGreaterThan(0)
  expect(screen.getAllByText('환불 사용분 복원').length).toBeGreaterThan(0)
  const next = screen.getByRole('button', { name: '다음 페이지' })
  next.focus(); await userEvent.keyboard('{Enter}')
  await waitFor(() => expect(list).toHaveBeenLastCalledWith('owner', 'preview-next'))
  await waitFor(() => expect(screen.getByRole('button', { name: '이전 페이지' })).toBeEnabled())
  expect(screen.getByRole('button', { name: '다음 페이지' })).toBeDisabled()
  await userEvent.click(screen.getByRole('button', { name: '이전 페이지' }))
  await waitFor(() => expect(list).toHaveBeenLastCalledWith('owner', undefined))
  expect(screen.queryByRole('button', { name: /충전|출금/ })).not.toBeInTheDocument()
})
it('keeps zero balance distinct from loading and empty history', async () => {
  vi.spyOn(pointsWorkspace, 'balance').mockResolvedValue(0)
  vi.spyOn(pointsWorkspace, 'list').mockResolvedValue({ items: [], hasNext: false, nextCursor: null })
  render(view()); expect(await screen.findByText('0 P')).toBeInTheDocument()
  expect(screen.getByText('포인트 내역이 없습니다.')).toBeInTheDocument()
})
it.each([401, 403, 500])('hides existing private data on refresh error %s', async status => {
  const balance = vi.spyOn(pointsWorkspace, 'balance')
  render(view()); await screen.findByText('70,000 P')
  balance.mockRejectedValue(new ApiError(status, status === 401 ? 'UNAUTHENTICATED' : 'FORBIDDEN', '실패'))
  await userEvent.click(screen.getByRole('button', { name: '새로고침' }))
  await screen.findByRole('alert')
  expect(screen.queryByText('70,000 P')).not.toBeInTheDocument()
  expect(screen.queryByText('구매 사용')).not.toBeInTheDocument()
  if (status === 401) expect(screen.getByRole('link', { name: '다시 로그인' })).toHaveAttribute('href', '/login')
})
it('does not call private endpoints without authentication', async () => {
  auth.token = null
  const list = vi.spyOn(pointsWorkspace, 'list')
  render(view()); await screen.findByRole('link', { name: '다시 로그인' })
  expect(list).not.toHaveBeenCalled()
})
const returnToTab = () => fireEvent(document, new Event('visibilitychange'))
it('keeps the page the user is on and refreshes only the balance when returning to the tab', async () => {
  const balance = vi.spyOn(pointsWorkspace, 'balance')
  const list = vi.spyOn(pointsWorkspace, 'list')
  render(view()); await screen.findByText('70,000 P')
  await userEvent.click(screen.getByRole('button', { name: '다음 페이지' }))
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('2페이지'))
  await waitFor(() => expect(screen.getByRole('button', { name: '이전 페이지' })).toBeEnabled())
  const listCalls = list.mock.calls.length
  balance.mockResolvedValue(90000)
  returnToTab()
  expect(await screen.findByText('90,000 P')).toBeInTheDocument()
  expect(list).toHaveBeenCalledTimes(listCalls)
  expect(screen.getByRole('status')).toHaveTextContent('2페이지')
  // 2페이지(예시 21건 중 마지막 1건)를 그대로 보고 있다.
  expect(within(screen.getByRole('region', { name: '포인트 거래 내역' })).getAllByRole('listitem')).toHaveLength(1)
})
it('refetches the first page on return without blanking what is already shown', async () => {
  const balance = vi.spyOn(pointsWorkspace, 'balance')
  const list = vi.spyOn(pointsWorkspace, 'list')
  render(view()); await screen.findByText('70,000 P')
  let finish!: (value: number) => void
  balance.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  returnToTab()
  await waitFor(() => expect(finish).toBeDefined())
  expect(screen.getByText('70,000 P')).toBeInTheDocument()
  expect(screen.queryByText('포인트를 불러오는 중이에요.')).not.toBeInTheDocument()
  await act(async () => finish(90000))
  expect(await screen.findByText('90,000 P')).toBeInTheDocument()
  expect(list).toHaveBeenLastCalledWith('owner', undefined)
})
it('counts one return even when pageshow, visibilitychange and focus arrive together', async () => {
  const balance = vi.spyOn(pointsWorkspace, 'balance')
  render(view()); await screen.findByText('70,000 P')
  const calls = balance.mock.calls.length
  await act(async () => { fireEvent(window, new Event('focus')); await new Promise(resolve => setTimeout(resolve, 20)) })
  expect(balance).toHaveBeenCalledTimes(calls)
  const restored = new Event('pageshow') as PageTransitionEvent
  Object.defineProperty(restored, 'persisted', { value: true })
  await act(async () => { fireEvent(window, restored); await Promise.resolve(); returnToTab(); await new Promise(resolve => setTimeout(resolve, 20)) })
  await screen.findByText('70,000 P')
  expect(balance).toHaveBeenCalledTimes(calls + 1)
})
it('starts again at the first page from the refresh button', async () => {
  const list = vi.spyOn(pointsWorkspace, 'list')
  render(view()); await screen.findByText('70,000 P')
  await userEvent.click(screen.getByRole('button', { name: '다음 페이지' }))
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('2페이지'))
  await waitFor(() => expect(screen.getByRole('button', { name: '새로고침' })).toBeEnabled())
  await userEvent.click(screen.getByRole('button', { name: '새로고침' }))
  await waitFor(() => expect(list).toHaveBeenLastCalledWith('owner', undefined))
  await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('1페이지'))
})
it('discards the old account response after the token changes', async () => {
  let finish!: (value: number) => void
  vi.spyOn(pointsWorkspace, 'balance').mockImplementationOnce(() => new Promise(resolve => { finish = resolve })).mockResolvedValue(22)
  const { rerender } = render(view())
  await waitFor(() => expect(finish).toBeDefined())
  auth.token = 'other-owner'; rerender(view())
  expect(await screen.findByText('22 P')).toBeInTheDocument()
  await act(async () => finish(88888))
  expect(screen.queryByText('88,888 P')).not.toBeInTheDocument()
})
it('recovers a rejected cursor by starting again at the first page', async () => {
  const list = vi.spyOn(pointsWorkspace, 'list')
  render(view()); await screen.findByText('70,000 P')
  list.mockRejectedValueOnce(new ApiError(400, 'MALFORMED_REQUEST', '잘못된 커서'))
  await userEvent.click(screen.getByRole('button', { name: '다음 페이지' }))
  await userEvent.click(await screen.findByRole('button', { name: '첫 페이지부터 다시 조회' }))
  await screen.findByText('70,000 P')
  expect(list).toHaveBeenLastCalledWith('owner', undefined)
})
it('names penalty compensation so it also fits a dispute refund, not only a seller cancellation', async () => {
  // 원장 줄은 사유 코드와 페널티 ID만 갖는다. 판매자 취소와 판매자 귀책 분쟁 환불(ESCROW-PT-004)을 가를 수 없으니
  // 둘 다에 맞는 말을 쓴다 — "판매 취소"라고 쓰면 분쟁으로 받은 보상이 취소 보상으로 읽힌다.
  vi.spyOn(pointsWorkspace, 'balance').mockResolvedValue(5000)
  vi.spyOn(pointsWorkspace, 'list').mockResolvedValue({ items: [{ id: 1, amount: 5000, reason: 'PENALTY_COMPENSATION', refId: 2, createdAt: '2026-12-18T18:37:00+09:00' }], hasNext: false, nextCursor: null })
  render(view())
  expect(await screen.findByText('판매자 페널티 보상 적립')).toBeInTheDocument()
  expect(screen.queryByText(/판매 취소/)).not.toBeInTheDocument()
})
