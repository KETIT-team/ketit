import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, type OwnedListing, type OwnedListingPage, type SellerOrderItem } from '../api'
import MyListingsPage from './MyListingsPage'
import { listingWorkspace } from '../features/sell/workspace'
import { profileWorkspace } from '../features/profile/workspace'
vi.mock('../features/sell/workspace', () => ({ listingWorkspace: { mine: vi.fn(), hide: vi.fn(), remove: vi.fn(), reactivate: vi.fn(), soldOrders: vi.fn(), pendingOfferCounts: vi.fn() } }))
const row: OwnedListing = { listingId: 71, performanceId: 101, performanceTitle: '테스트 공연', posterUrl: null, sessionStartsAt: '2099-09-20T19:00:00+09:00', type: 'NORMAL', quantity: 2, seatType: 'RESERVED', seatGrade: 'VIP', faceValue: 132000, currentUnitPrice: 100000, delivery: ['PIN'], status: 'AVAILABLE', deletedAt: null, reservedBuyerId: null, reservedUntil: null, version: 9, createdAt: '2026-09-02T12:00:00+09:00' }
const page = (items = [row], nextCursor: string | null = null): OwnedListingPage => ({ items, nextCursor, pricedAt: '2026-09-02T12:00:00+09:00' })
const sold: SellerOrderItem = { id: 9107, status: 'CONFIRMED', version: 0, buyerId: 5000, unitPrice: 100000, quantity: 2, shippingFee: 0, totalAmount: 200000, deliveryMethod: 'PIN', settlementState: 'REQUESTED', disputeStatus: null, autoConfirmAt: '2099-09-21T19:00:00+09:00', allowedActions: [], createdAt: '2026-09-02T12:00:00+09:00', listing: { id: 71, performanceId: 101, performanceTitle: '팔린 공연', posterUrl: null, venueName: '테스트홀', sessionId: 4410, sessionStartsAt: '2099-09-20T19:00:00+09:00', seatType: 'RESERVED', seatGrade: 'VIP' } }
function open(path = '/my/listings') { return render(<MemoryRouter initialEntries={[path]}><MyListingsPage /></MemoryRouter>) }
beforeEach(() => {
  vi.resetAllMocks()
  vi.mocked(listingWorkspace.mine).mockResolvedValue(page())
  vi.mocked(listingWorkspace.soldOrders).mockResolvedValue({ items: [], nextCursor: null, hasNext: false })
  // 받은 제안 건수. 매물마다 `받은 가격제안 N건` 줄을 띄울지 정한다.
  vi.mocked(listingWorkspace.pendingOfferCounts).mockResolvedValue({})
  for (const method of ['showModal', 'close']) Object.defineProperty(HTMLDialogElement.prototype, method, { configurable: true, value: function(this: HTMLDialogElement) { if (method === 'showModal') this.setAttribute('open', ''); else this.removeAttribute('open') } })
})
describe('my listing management', () => {
  it('계정이 판매 정지 중이면 숨긴 매물과 정지된 매물을 다시 판매할 수 없다', async () => {
    const profile = await profileWorkspace.me('mock-token')
    const me = vi.spyOn(profileWorkspace, 'me').mockResolvedValueOnce({ ...profile, sellerStatus: 'TEMPORARILY_SUSPENDED' })
    try {
      vi.mocked(listingWorkspace.mine).mockResolvedValue(page([
        { ...row, status: 'SUSPENDED_BY_POLICY' },
        { ...row, listingId: 72, deletedAt: '2026-09-10T12:00:00+09:00' },
      ]))
      open()
      expect(await screen.findAllByText('판매 정지가 해제되면 다시 판매할 수 있습니다.')).toHaveLength(2)
      expect(screen.queryByRole('button', { name: '다시 판매하기' })).not.toBeInTheDocument()
    } finally { me.mockRestore() }
  })

  it('작업 후 최신 상태를 불러오는 동안 기존 카드가 남는다', async () => {
    let finishReload!: (result: OwnedListingPage) => void
    const pending = new Promise<OwnedListingPage>((resolve) => { finishReload = resolve })
    vi.mocked(listingWorkspace.mine).mockResolvedValueOnce(page()).mockReturnValueOnce(pending)
    open(); await screen.findByText('테스트 공연')
    fireEvent.click(screen.getByRole('button', { name: '숨기기' }))
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '숨기기' }))
    await waitFor(() => expect(listingWorkspace.mine).toHaveBeenCalledTimes(2))
    expect(screen.getByText('테스트 공연')).toBeInTheDocument()
    finishReload(page([]))
    expect(await screen.findByText('판매 중인 매물이 없습니다.')).toBeInTheDocument()
  })

  it('keeps listings, sold orders and hidden listings on one screen', async () => {
    // 예전에는 `/my/sales`가 이 세 탭을, `/my/listings`가 수정·삭제를 따로 갖고 있어
    // 매물을 고치려면 두 화면을 오가야 했다. 한 화면에 다 있어야 한다.
    vi.mocked(listingWorkspace.soldOrders).mockResolvedValue({ items: [sold], nextCursor: null, hasNext: false })
    open(); await screen.findByText('테스트 공연')
    expect(screen.getByRole('link', { name: '수정' })).toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: '판매 내역' }))
    expect(await screen.findByText('팔린 공연')).toBeInTheDocument()
    // 판매 내역은 주문이라 매물 편집 버튼이 붙지 않는다.
    expect(screen.queryByRole('button', { name: '숨기기' })).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: '거래 상세' })).toHaveAttribute('href', '/trade/9107')

    fireEvent.click(screen.getByRole('button', { name: '숨긴 매물' }))
    await waitFor(() => expect(listingWorkspace.mine).toHaveBeenLastCalledWith('mock-token', { status: undefined, deleted: true, limit: 20 }))
  })

  it('retries the sold history itself, not the listing cursor, when it fails', async () => {
    // 판매 내역 조회가 실패했을 때 `다시 불러오기`가 매물 목록의 다음 페이지를 불렀다 —
    // 판매 내역은 그대로 비어 있고 보이지도 않는 매물만 한 페이지 더 받았다.
    vi.mocked(listingWorkspace.mine).mockResolvedValue(page([row], 'listing-next'))
    vi.mocked(listingWorkspace.soldOrders)
      .mockRejectedValueOnce(new ApiError(500, 'INTERNAL_ERROR', '일시 오류'))
      .mockResolvedValueOnce({ items: [sold], nextCursor: null, hasNext: false })
    open('/my/listings?view=sold')
    await waitFor(() => expect(listingWorkspace.mine).toHaveBeenCalledTimes(1))
    fireEvent.click(await screen.findByRole('button', { name: '다시 불러오기' }))
    expect(await screen.findByText('팔린 공연')).toBeInTheDocument()
    expect(listingWorkspace.soldOrders).toHaveBeenCalledTimes(2)
    expect(listingWorkspace.mine).toHaveBeenCalledTimes(1)
    expect(listingWorkspace.mine).not.toHaveBeenCalledWith('mock-token', expect.objectContaining({ cursor: 'listing-next' }))
  })

  it('pages the sold history past the first 20 with its own cursor', async () => {
    const second: SellerOrderItem = { ...sold, id: 9108, listing: { ...sold.listing, performanceTitle: '두 번째 공연' } }
    vi.mocked(listingWorkspace.soldOrders)
      .mockResolvedValueOnce({ items: [sold], nextCursor: 'sold-next', hasNext: true })
      .mockResolvedValueOnce({ items: [sold, second], nextCursor: null, hasNext: false })
    open('/my/listings?view=sold')
    await screen.findByText('팔린 공연')
    // 매물 목록의 더 보기와 헷갈리지 않게 이름이 다르다.
    expect(screen.queryByRole('button', { name: '매물 더 보기' })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: '판매 내역 더 보기' }))
    expect(await screen.findByText('두 번째 공연')).toBeInTheDocument()
    expect(listingWorkspace.soldOrders).toHaveBeenLastCalledWith('mock-token', { limit: 20, cursor: 'sold-next' })
    // 겹쳐 온 주문은 한 번만 그린다.
    expect(screen.getAllByText('팔린 공연')).toHaveLength(1)
    expect(screen.queryByRole('button', { name: '판매 내역 더 보기' })).not.toBeInTheDocument()
  })

  it('drops the listing-status filter when leaving the listing tab', async () => {
    // 상태 필터는 매물에만 있는 축이다. 판매 내역으로 들고 가면 빈 목록이 된다.
    open('/my/listings?status=AVAILABLE')
    await screen.findByText('테스트 공연')
    fireEvent.click(screen.getByRole('button', { name: '판매 내역' }))
    await waitFor(() => expect(screen.queryByLabelText('매물 상태')).not.toBeInTheDocument())
  })

  it('requires confirmation for hide, sends the current version and reloads server state', async () => {
    open(); await screen.findByText('테스트 공연')
    fireEvent.click(screen.getByRole('button', { name: '숨기기' }))
    expect(listingWorkspace.hide).not.toHaveBeenCalled()
    vi.mocked(listingWorkspace.mine).mockResolvedValue(page([{ ...row, deletedAt: '2026-09-02T12:00:00+09:00', version: 10 }]))
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '숨기기' }))
    await waitFor(() => expect(listingWorkspace.hide).toHaveBeenCalledWith('mock-token', 71, 9))
    await screen.findByText('숨김')
    expect(screen.queryByRole('link', { name: '수정' })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '다시 판매하기' })).toBeEnabled()
  })
  it('removes only after explicit permanent delete confirmation', async () => {
    open(); await screen.findByText('테스트 공연')
    fireEvent.click(screen.getByRole('button', { name: '삭제' }))
    expect(screen.getByRole('dialog')).toHaveTextContent('복구할 수 없으며')
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '취소' }))
    expect(listingWorkspace.remove).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: '삭제' }))
    vi.mocked(listingWorkspace.mine).mockResolvedValue(page([]))
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '삭제' }))
    await waitFor(() => expect(listingWorkspace.remove).toHaveBeenCalledWith('mock-token', 71, 9))
    await screen.findByText('판매 중인 매물이 없습니다.')
  })
  it('does not retry an outdated version and retains state on conflict', async () => {
    vi.mocked(listingWorkspace.hide).mockRejectedValue(new ApiError(409, 'VERSION_CONFLICT', '충돌'))
    open(); await screen.findByText('테스트 공연')
    fireEvent.click(screen.getByRole('button', { name: '숨기기' }))
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '숨기기' }))
    await screen.findByRole('alert')
    expect(within(screen.getByRole('dialog')).getByRole('button', { name: '숨기기' })).toBeDisabled()
    expect(listingWorkspace.hide).toHaveBeenCalledTimes(1)
    fireEvent.click(screen.getByRole('button', { name: '최신 목록 다시 불러오기' }))
    await waitFor(() => expect(listingWorkspace.mine).toHaveBeenCalledTimes(2))
  })
  it('uses server filtering and cursor pagination with no fabricated count', async () => {
    vi.mocked(listingWorkspace.mine).mockResolvedValueOnce(page([row], 'cursor-2')).mockResolvedValueOnce(page([{ ...row, listingId: 72, performanceTitle: '다음 공연' }]))
    open()
    await screen.findByText('테스트 공연')
    fireEvent.click(screen.getByRole('button', { name: '매물 더 보기' }))
    await screen.findByText('다음 공연')
    // `판매 중` 탭은 "팔린 것 빼고 전부"를 서버에 묻는다 — 화면이 걸러내지 않는다.
    expect(listingWorkspace.mine).toHaveBeenLastCalledWith('mock-token',
      { status: ['AVAILABLE', 'RESERVED', 'PAYMENT_PENDING', 'SUSPENDED_BY_POLICY'], deleted: false, limit: 20, cursor: 'cursor-2' })
    expect(screen.getByText('테스트 공연')).toBeInTheDocument()
  })
  it('exposes description-only edits for sold listings and reactivation for suspended listings', async () => {
    vi.mocked(listingWorkspace.mine).mockResolvedValue(page([{ ...row, status: 'SOLD' }, { ...row, listingId: 72, status: 'SUSPENDED_BY_POLICY' }]))
    open(); await screen.findAllByText('테스트 공연')
    expect(screen.queryByRole('button', { name: '영구 삭제' })).not.toBeInTheDocument()
    expect(screen.getAllByRole('link', { name: '설명 수정' })).toHaveLength(2)
    fireEvent.click(screen.getByRole('button', { name: '다시 판매하기' }))
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '다시 판매하기' }))
    await waitFor(() => expect(listingWorkspace.reactivate).toHaveBeenCalledWith('mock-token', 72, 9))
  })
})

describe('판매자가 읽을 수 있는 말로 쓴다', () => {
  it('정산 상태를 서버 enum 대신 한국어로 보인다', async () => {
    // `정산 REQUESTED`가 그대로 나오고 있었다. 판매자가 가장 먼저 보는 것이
    // "내 돈이 어디까지 왔나"인데 그 자리가 영어였다.
    vi.mocked(listingWorkspace.soldOrders).mockResolvedValue({ items: [sold], nextCursor: null, hasNext: false })
    open('/my/listings?view=sold')
    expect(await screen.findByText('정산 요청됨')).toBeInTheDocument()
    expect(screen.queryByText(/REQUESTED/)).not.toBeInTheDocument()
  })

  // 한 줄 truncate는 `[부산]`·`앵콜` 같은 공연명 꼬리를 지워 같은 공연의 회차를 구분할 수 없게 했다.
  it('판매 내역 제목을 한 줄로 자르지 않고 두 줄까지 보인다', async () => {
    vi.mocked(listingWorkspace.soldOrders).mockResolvedValue({ items: [sold], nextCursor: null, hasNext: false })
    open('/my/listings?view=sold')
    const title = await screen.findByRole('heading', { level: 2, name: '팔린 공연' })
    expect(title).toHaveClass('line-clamp-2')
    expect(title).not.toHaveClass('truncate')
  })

  it('숨긴 매물에 `판매 가능`을 같이 달지 않는다', async () => {
    // 숨김과 판매 가능이 한 카드에 나란히 붙어 있었다 — 읽으면 모순이다.
    vi.mocked(listingWorkspace.mine).mockResolvedValue(page([{ ...row, deletedAt: '2026-09-10T12:00:00+09:00' }]))
    open('/my/listings?view=hidden')
    await screen.findByText('테스트 공연')
    expect(screen.getByText('숨김')).toBeInTheDocument()
    expect(screen.queryByText('판매 가능')).not.toBeInTheDocument()
  })

  it('예약 중이면 언제까지인지 적는다', async () => {
    // `reservedUntil`을 이미 받아오면서 쓰지 않아, 판매자는 언제 풀리는지 몰랐다.
    vi.mocked(listingWorkspace.mine).mockResolvedValue(page([{ ...row, status: 'RESERVED', reservedBuyerId: 5000, reservedUntil: '2099-09-19T18:30:00+09:00' }]))
    open()
    expect(await screen.findByText(/까지 예약/)).toBeInTheDocument()
  })
})

/**
 * 자동인하 매물은 "지금 얼마"만으로 부족하다 — 어디까지 내려가고 다음에 언제 얼마가 되는지
 * 판매자가 알아야 한다. 홈 자동인하 구획과 같은 함수·같은 문장을 쓴다(`S15P21B105-225`).
 */
describe('자동인하 매물', () => {
  const dutchRow: OwnedListing = { ...row, listingId: 72, type: 'DUTCH', currentUnitPrice: 143000, faceValue: 170000,
    dutch: { startPrice: 150000, floorPrice: 100000, stepAmount: 1000, stepIntervalSec: 600,
      startedAt: '2026-09-02T11:00:00+09:00', nextDropAt: '2026-09-02T12:05:00+09:00', nextUnitPrice: 142000 } }

  it('최저가와 다음 인하를 카운트다운으로 보인다', async () => {
    vi.mocked(listingWorkspace.mine).mockResolvedValue({ items: [dutchRow], nextCursor: null, pricedAt: '2026-09-02T12:00:00+09:00' })
    open()
    await screen.findByText('테스트 공연')
    expect(screen.getByText(/최저 100,000원/)).toBeInTheDocument()
    // pricedAt과 nextDropAt 사이가 5분이다
    expect(screen.getByText('다음 142,000원 · 00:05:00')).toBeInTheDocument()
  })

  it('최저가에 닿으면 카운트다운 대신 도달을 알리고 최저가를 두 번 적지 않는다', async () => {
    vi.mocked(listingWorkspace.mine).mockResolvedValue({ items: [{ ...dutchRow, currentUnitPrice: 100000,
      dutch: { ...dutchRow.dutch!, nextDropAt: null, nextUnitPrice: null } }], nextCursor: null, pricedAt: '2026-09-02T12:00:00+09:00' })
    open()
    await screen.findByText('테스트 공연')
    expect(screen.getByText('최저가 도달')).toBeInTheDocument()
    expect(screen.queryByText(/최저 100,000원/)).not.toBeInTheDocument()
  })

  it('일반 판매 매물에는 아무 줄도 더하지 않는다', async () => {
    open()
    await screen.findByText('테스트 공연')
    expect(screen.queryByText(/최저/)).not.toBeInTheDocument()
    expect(screen.queryByText(/다음/)).not.toBeInTheDocument()
  })
})

