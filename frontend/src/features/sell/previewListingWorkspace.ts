import { ApiError, type Listing, type OwnedListingFilters, type OwnedListingPage, type PerformanceDetail } from '../../api'
import type { ListingWorkspace } from './listingWorkspace'

// Explicit preview data, never sent to the server. Survives route navigation only.
const future = new Date(Date.now() + 30 * 86400000).toISOString()
const performance: PerformanceDetail = { id: 101, title: 'KETIT 미리보기 공연', genre: 'CONCERT', venueName: '미리보기 공연장', posterUrl: null,
  startsOn: new Date().toISOString().slice(0, 10), endsOn: new Date(Date.now() + 365 * 86400000).toISOString().slice(0, 10), seatScale: null, seatGradeParsed: true, seatGradePrices: { VIP: 132000, R: 99000 }, sessionCount: 1 }
const base: Listing = { listingId: 7101, sellerId: 1, performanceId: 101, sessionId: 4410, sessionStartsAt: future,
  type: 'NORMAL', quantity: 2, seatType: 'RESERVED', seatGrade: 'VIP', floor: 1, zone: 'A', rowNo: '12', seatNumbers: [5, 7], entryNo: null,
  sellerAttestedAdjacent: true, delivery: ['PIN'], price: 100000, currentUnitPrice: 100000, faceValue: 132000, negotiable: true,
  description: '미리보기용 매물입니다.', status: 'AVAILABLE', version: 0, createdAt: new Date().toISOString(), dutch: null }
type DemoListing = Listing & { deletedAt: string | null }
let items: DemoListing[] = [
  { ...base, deletedAt: null },
  { ...base, listingId: 7102, type: 'DUTCH', price: null, negotiable: false, deletedAt: null,
    dutch: { startPrice: 100000, floorPrice: 60000, stepAmount: 1000, stepIntervalSec: 600, startedAt: new Date().toISOString() } },
  { ...base, listingId: 7103, status: 'SOLD', deletedAt: null },
  { ...base, listingId: 7104, deletedAt: new Date().toISOString() },
]
let nextId = 7200
const clone = <T,>(data: T): T => structuredClone(data)
function itemFor(id: number, version?: number) {
  const item = items.find((row) => row.listingId === id)
  if (!item) throw new ApiError(404, 'LISTING_NOT_FOUND', '매물이 없습니다.')
  if (version !== undefined && item.version !== version) throw new ApiError(409, 'VERSION_CONFLICT', '매물이 변경되었습니다.')
  return item
}
function available(item: DemoListing) {
  if (item.status !== 'AVAILABLE') throw new ApiError(409, 'LISTING_NOT_AVAILABLE', '판매 가능한 매물만 변경할 수 있습니다.')
}
export const previewListingWorkspace: ListingWorkspace = {
  ocrAutofill: async () => ({ performanceId: 101, performanceTitle: performance.title, sessionStartsAt: future,
    seatType: 'RESERVED', seatGrade: 'VIP', floor: 1, zone: 'A', rowNo: 12, seatNumbers: [5], entryNo: null, faceValue: 132000 }),
  // 목록 응답에만 있는 집계 세 필드(PERF-BROWSE-001). 등록 폼은 쓰지 않지만 타입은 같다.
  performances: async ({ q } = {}) => ({
    items: !q || performance.title.includes(q)
      ? [{ ...performance, availableListingCount: 0, lowestNormalPrice: null, dutchListingCount: 0, lowestUnitPrice: null }]
      : [],
    nextCursor: null,
    hasNext: false,
  }),
  performance: async () => clone(performance),
  sessions: async () => ({ items: [{ id: 4410, performanceId: 101, startsAt: future }], nextCursor: null, hasNext: false }),
  seatGrades: async () => ({ performanceId: 101, seatGradeParsed: true, faceValueInputRequired: false, grades: [{ name: 'VIP', faceValue: 132000 }, { name: 'R', faceValue: 99000 }] }),
  seatOptions: async () => ({ performanceId: 101, floors: [{ value: 1, count: 2 }], zones: [{ value: 'A', count: 2 }, { value: 'B', count: 1 }] }),
  seatZones: async () => ({ performanceId: 101, zones: ['A', 'B'] }),
  eligibility: async () => ({ userId: 1, sellerStatus: 'ACTIVE', sellSuspendedUntil: null, verifiedAccount: true, activeCard: true }),
  get: async (id) => {
    const item = itemFor(id)
    if (item.deletedAt) throw new ApiError(404, 'LISTING_NOT_FOUND', '숨긴 매물은 재활성화 후 확인해주세요.')
    return clone(item)
  },
  mine: async (_token: string, filters: OwnedListingFilters = {}): Promise<OwnedListingPage> => ({
    items: clone(items.filter((item) => {
      const wanted = filters.status === undefined ? null : ([] as string[]).concat(filters.status)
      return (!wanted || wanted.includes(item.status)) && (filters.deleted === undefined || !!item.deletedAt === filters.deleted)
    })
      .map((item) => ({ ...item, performanceTitle: performance.title, posterUrl: performance.posterUrl ?? null, reservedBuyerId: null, reservedUntil: null }))), nextCursor: null, pricedAt: new Date().toISOString(),
  }),
  // 첫 매물에만 제안이 와 있는 상태. 0건 매물은 버튼이 아예 뜨지 않는 것을 보려는 값이다.
  pendingOfferCounts: async (): Promise<Record<number, number>> => ({ 7101: 3 }),
  soldOrders: async () => ({
    items: [{
      id: 9107, status: 'CONFIRMED', version: 0, buyerId: 5000, unitPrice: 100000, quantity: 2,
      shippingFee: 0, totalAmount: 200000, deliveryMethod: 'PIN', settlementState: 'REQUESTED',
      disputeStatus: null, autoConfirmAt: future, allowedActions: [], createdAt: new Date().toISOString(),
      listing: {
        id: 7103, performanceId: 101, performanceTitle: performance.title, posterUrl: null,
        venueName: performance.venueName, sessionId: 4410, sessionStartsAt: future,
        seatType: 'RESERVED', seatGrade: 'VIP',
      },
    }], nextCursor: null, hasNext: false,
  }),
  create: async (_token, data) => {
    const item = { ...base, ...data, listingId: nextId++, sellerId: 1, version: 0, deletedAt: null, createdAt: new Date().toISOString() } as DemoListing
    item.faceValue = performance.seatGradePrices[item.seatGrade]
    if (item.seatType === 'STANDING') Object.assign(item, { floor: null, rowNo: null, seatNumbers: null })
    if (item.type === 'DUTCH') Object.assign(item, { price: null, negotiable: false })
    item.currentUnitPrice = item.type === 'DUTCH' ? item.dutch!.startPrice : item.price!
    items = [item, ...items]
    return clone(item)
  },
  update: async (_token, id, data) => {
    const item = itemFor(id, Number(data.version))
    if (Object.keys(data).some((key) => !['description', 'version'].includes(key))) available(item)
    if (item.type === 'DUTCH' && ('dutch' in data || data.type === 'NORMAL')) throw new ApiError(409, 'DUTCH_AUCTION_STARTED', '더치 조건은 변경할 수 없습니다.')
    Object.assign(item, data, { version: item.version + 1 })
    item.faceValue = performance.seatGradePrices[item.seatGrade]
    if (data.seatType === 'STANDING') Object.assign(item, { floor: null, rowNo: null, seatNumbers: null })
    if (data.seatType === 'RESERVED') item.entryNo = null
    if (item.type === 'DUTCH') Object.assign(item, { price: null, negotiable: false })
    item.currentUnitPrice = item.type === 'DUTCH' ? item.dutch!.startPrice : item.price!
    return clone(item)
  },
  hide: async (_token, id, version) => { const item = itemFor(id, version); available(item); item.deletedAt = new Date().toISOString(); item.version++ },
  remove: async (_token, id, version) => { available(itemFor(id, version)); items = items.filter((row) => row.listingId !== id) },
  reactivate: async (_token, id, version) => { const item = itemFor(id, version); item.deletedAt = null; item.status = 'AVAILABLE'; item.version++ },
}
