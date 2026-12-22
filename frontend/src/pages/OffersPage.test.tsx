import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { MemoryRouter, Route, Routes } from 'react-router'
import { AuthProvider } from '../auth/AuthProvider'
import { ApiError } from '../api'
import { offerWorkspace } from '../features/offers/workspace'
import { createPreviewOffers } from '../features/offers/previewOffers'
import OffersPage from './OffersPage'
import CheckoutRoute from './CheckoutRoute'

function open(url = '/tickets/7101/offers') {
  return render(<AuthProvider><MemoryRouter initialEntries={[url]}><Routes><Route path="/tickets/:ticketId/offers" element={<OffersPage />} /><Route path="/my/offers" element={<OffersPage />} /><Route path="/checkout/:ticketId" element={<CheckoutRoute />} /></Routes></MemoryRouter></AuthProvider>)
}
beforeEach(() => {
  localStorage.clear()
  Object.assign(offerWorkspace, createPreviewOffers())
  for (const method of ['showModal', 'close']) Object.defineProperty(HTMLDialogElement.prototype, method, { configurable: true, value: function(this: HTMLDialogElement) { if (method === 'showModal') this.setAttribute('open', ''); else this.removeAttribute('open') } })
})
afterEach(() => { vi.restoreAllMocks(); vi.useRealTimers() })
async function createOffer() {
  await screen.findByLabelText('1매당 제안가 (원)')
  fireEvent.change(screen.getByLabelText('1매당 제안가 (원)'), { target: { value: '50000' } })
  fireEvent.click(screen.getByRole('button', { name: '가격 제안하기' }))
  await screen.findByText('수락 대기')
}
describe('price offer pages', () => {
  it('works without login in preview, accepts as seller and hands the correct offer to checkout', async () => {
    open(); await createOffer()
    expect(screen.getByText('남은 제안 2회')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '가격 제안하기' })).toBeDisabled()
    fireEvent.click(screen.getByRole('button', { name: '내가 받은 제안' }))
    fireEvent.click(await screen.findByRole('button', { name: '수락' }))
    expect(screen.getByRole('dialog')).toHaveTextContent('10분간 예약')
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '확인' }))
    await screen.findByText('수락 · 결제 대기')
    expect(screen.queryByRole('button', { name: '수락' })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: '내가 보낸 제안' }))
    const checkout = await screen.findByRole('link', { name: '제안가 결제 확인' })
    expect(checkout).toHaveAttribute('href', '/checkout/7101?priceOfferId=10000')
    expect(screen.queryByRole('button', { name: '철회' })).not.toBeInTheDocument()
    fireEvent.click(checkout)
    await screen.findByText(/현재 이 화면에서는 결제가 진행되지 않습니다/)
    expect(screen.queryByRole('button', { name: /결제하기/ })).not.toBeInTheDocument()
  })
  it('withdraws only after confirmation and retains used attempt', async () => {
    open(); await createOffer()
    fireEvent.click(screen.getByRole('button', { name: '철회' }))
    expect(screen.getByRole('dialog')).toHaveTextContent('복원되지 않아요')
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '확인' }))
    await waitFor(() => expect(screen.queryByRole('button', { name: '철회' })).not.toBeInTheDocument())
    expect(screen.getByText('남은 제안 2회')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '가격 제안하기' })).toBeEnabled()
  })
  it('shows a conflict, never retries a write automatically and refetches', async () => {
    await offerWorkspace.create('preview-buyer', 7101, 50000)
    const accept = vi.spyOn(offerWorkspace, 'accept').mockRejectedValue(new ApiError(409, 'VERSION_CONFLICT', '매물 버전 충돌'))
    const list = vi.spyOn(offerWorkspace, 'list')
    open('/tickets/7101/offers?role=SELLER')
    fireEvent.click(await screen.findByRole('button', { name: '수락' }))
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '확인' }))
    const error = await screen.findByText('다른 곳에서 정보가 변경되었습니다. 최신 내용을 다시 불러와주세요.')
    expect(screen.getByRole('button', { name: '수락' }).closest('li')).toContainElement(error)
    await waitFor(() => expect(list.mock.calls.length).toBeGreaterThan(1))
    expect(accept).toHaveBeenCalledTimes(1)
    expect(accept).toHaveBeenCalledWith('preview-seller', 10000, 0)
    expect(screen.queryByText('수락 · 결제 대기')).not.toBeInTheDocument()
  })
  it('disables writes after a failed refresh and restores them only after successful reload', async () => {
    open(); await screen.findByLabelText('1매당 제안가 (원)')
    const list = vi.spyOn(offerWorkspace, 'list').mockRejectedValueOnce(new Error('연결 실패'))
    fireEvent.click(screen.getByRole('button', { name: '최신 상태 확인' }))
    await screen.findByText('연결 실패')
    expect(screen.getByRole('button', { name: '가격 제안하기' })).toBeDisabled()
    fireEvent.click(screen.getByRole('button', { name: '다시 불러오기' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '가격 제안하기' })).toBeEnabled())
    expect(list).toHaveBeenCalledTimes(2)
  })
  it('does not expose a create action on a Dutch listing', async () => {
    open('/tickets/7102/offers')
    await screen.findByText(/현재 제안할 수 없는 매물/)
    expect(screen.queryByRole('button', { name: '가격 제안하기' })).not.toBeInTheDocument()
  })
  it('does not invent expiration or payment completion when the deadline passes', async () => {
    vi.useFakeTimers()
    const api = createPreviewOffers()
    const pending = await api.create('preview-buyer', 7101, 50000)
    const accepted = { ...pending, status: 'ACCEPTED' as const, expiresAt: new Date(Date.now() + 1500).toISOString() }
    const listing = { ...await api.listing('preview-buyer', 7101), status: 'RESERVED' as const, offerAvailable: false }
    const list = vi.spyOn(offerWorkspace, 'list').mockResolvedValue({ items: [accepted], hasNext: false, nextCursor: null })
    vi.spyOn(offerWorkspace, 'listing').mockResolvedValue(listing)
    await act(async () => { open() })
    expect(screen.getByRole('link', { name: '제안가 결제 확인' })).toBeInTheDocument()
    await act(async () => { await vi.advanceTimersByTimeAsync(2000) })
    expect(screen.getByText('수락 · 결제 대기')).toBeInTheDocument()
    expect(screen.getByText(/서버에서 최종 상태를 확인/)).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: '제안가 결제 확인' })).not.toBeInTheDocument()
    expect(list.mock.calls.length).toBeGreaterThan(1)
  })
  it('shows UNKNOWN payment suspension even past the deadline without enabling payment', async () => {
    const api = createPreviewOffers()
    const pending = await api.create('preview-buyer', 7101, 50000)
    vi.spyOn(offerWorkspace, 'list').mockResolvedValue({ items: [{ ...pending, status: 'ACCEPTED', expiresAt: new Date(Date.now() - 1000).toISOString() }], nextCursor: null, hasNext: false })
    vi.spyOn(offerWorkspace, 'listing').mockResolvedValue({ ...await api.listing('preview-buyer', 7101), status: 'PAYMENT_PENDING', offerAvailable: false })
    open(); await screen.findByText('결제 결과를 확인하고 있어요. 그동안 예약 만료 처리는 보류돼요.')
    expect(screen.queryByRole('link', { name: '제안가 결제 확인' })).not.toBeInTheDocument()
    expect(screen.queryByText('예약 만료', { exact: true })).not.toBeInTheDocument()
  })
  it('never sends a foreign offer id to regular checkout', async () => {
    open('/checkout/7101?priceOfferId=99999')
    await screen.findByText('결제할 수 있는 본인 제안을 찾지 못했습니다.')
    expect(screen.queryByRole('button', { name: /결제/ })).not.toBeInTheDocument()
  })
  it('ignores a late response from the previous role', async () => {
    let resolve!: (value: { items: never[]; nextCursor: null; hasNext: false }) => void
    const original = offerWorkspace.list
    vi.spyOn(offerWorkspace, 'list').mockImplementationOnce(() => new Promise((done) => { resolve = done })).mockImplementation(original)
    open()
    await waitFor(() => expect(offerWorkspace.list).toHaveBeenCalledTimes(1))
    fireEvent.click(screen.getByRole('button', { name: '내가 받은 제안' }))
    await screen.findByText('아직 가격제안이 없어요.')
    await act(async () => resolve({ items: [], nextCursor: null, hasNext: false }))
    expect(screen.getByRole('button', { name: '내가 받은 제안' })).toHaveAttribute('aria-pressed', 'true')
    expect(screen.queryByLabelText('1매당 제안가 (원)')).not.toBeInTheDocument()
  })
})
