import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { MemoryRouter, Route, Routes } from 'react-router'
import { priceOffersApi, type OfferListing } from '../api/priceOffers'
import OffersPage from './OffersPage'

// 실제 API 모드에서만 `내가 받은 제안` 토글이 판매자 본인 여부로 갈린다 — 미리보기는 그 버튼이 예시 인물 전환이다.
vi.mock('../config/runtime', () => ({ USE_MOCK_API: false, USE_REAL_API: true }))
vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ token: 'access-token', user: { id: 40219 } }) }))
vi.mock('../features/offers/useOfferUpdates', () => ({ useOfferUpdates: () => undefined }))

const base: OfferListing = {
  listingId: 7101, sellerId: 1, performanceId: 101, sessionId: 31, sessionStartsAt: '2026-10-11T19:00:00+09:00',
  type: 'NORMAL', seatType: 'RESERVED', seatGrade: 'R석', floor: 1, zone: 'A', rowNo: '3', quantity: 2,
  sellerAttestedAdjacent: false, delivery: ['PIN'], price: 100000, currentUnitPrice: 100000, faceValue: 132000,
  negotiable: true, status: 'AVAILABLE', version: 0, createdAt: '2026-09-23T10:00:00+09:00',
  offerAvailable: true, minOfferedPrice: 14000, remainingOfferCount: 3,
}
function open(listing: OfferListing, url = '/tickets/7101/offers') {
  vi.spyOn(priceOffersApi, 'listing').mockResolvedValue(listing)
  return render(<MemoryRouter initialEntries={[url]}><Routes><Route path="/tickets/:ticketId/offers" element={<OffersPage />} /></Routes></MemoryRouter>)
}
beforeEach(() => {
  vi.spyOn(priceOffersApi, 'list').mockResolvedValue({ items: [], nextCursor: null, hasNext: false })
  vi.spyOn(priceOffersApi, 'performanceTitle').mockResolvedValue('레미제라블')
})
afterEach(() => vi.restoreAllMocks())

describe('price offers page against the real API', () => {
  it('hides the received-offers toggle from a buyer on someone else’s listing', async () => {
    open(base)
    await screen.findByLabelText('1매당 제안가 (원)')
    expect(screen.queryByRole('button', { name: '내가 받은 제안' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '내가 보낸 제안' })).not.toBeInTheDocument()
  })
  it('keeps the toggle for the seller of the listing', async () => {
    open({ ...base, sellerId: 40219, offerAvailable: false, minOfferedPrice: null, remainingOfferCount: null })
    expect(await screen.findByRole('button', { name: '내가 받은 제안' })).toBeInTheDocument()
  })
  it('opens the seller view when the seller visits their own listing without a role', async () => {
    // 판매자는 자기 매물에 제안할 수 없어 구매자 관점은 늘 빈 화면이다. 역할 없이 저장된 옛 알림도 여기로 온다.
    open({ ...base, sellerId: 40219, offerAvailable: false, minOfferedPrice: null, remainingOfferCount: null })
    await waitFor(() => expect(screen.getByRole('button', { name: '내가 받은 제안' })).toHaveAttribute('aria-pressed', 'true'))
    // 조회는 화면이 바뀐 뒤의 effect에서 나간다. 바쁜 기계에서는 버튼이 먼저 바뀌고 조회가 아직이었다.
    await waitFor(() => expect(priceOffersApi.list).toHaveBeenLastCalledWith('access-token', expect.objectContaining({ role: 'SELLER' })))
  })
  it('keeps the buyer view the seller chose explicitly', async () => {
    open({ ...base, sellerId: 40219, offerAvailable: false, minOfferedPrice: null, remainingOfferCount: null }, '/tickets/7101/offers?role=BUYER')
    expect(await screen.findByRole('button', { name: '내가 보낸 제안' })).toHaveAttribute('aria-pressed', 'true')
    expect(screen.getByRole('button', { name: '내가 받은 제안' })).toHaveAttribute('aria-pressed', 'false')
  })
  it('keeps a way back to BUYER when opened as SELLER', async () => {
    open(base, '/tickets/7101/offers?role=SELLER')
    expect(await screen.findByRole('button', { name: '내가 보낸 제안' })).toBeInTheDocument()
  })
  it('validates against the same minimum the hint shows', async () => {
    // 서버 값이 정본이다. 정가 식(14,000원)과 다르게 와도 안내와 검증이 같은 값을 써야 한다.
    const create = vi.spyOn(priceOffersApi, 'create')
    open({ ...base, minOfferedPrice: 15000 })
    const field = await screen.findByLabelText('1매당 제안가 (원)')
    expect(screen.getByText(/최소 15,000원/)).toBeInTheDocument()
    fireEvent.change(field, { target: { value: '14000' } })
    fireEvent.click(screen.getByRole('button', { name: '가격 제안하기' }))
    expect(await screen.findByText('최소 제안가는 15,000원이에요.')).toBeInTheDocument()
    expect(create).not.toHaveBeenCalled()
  })
})
