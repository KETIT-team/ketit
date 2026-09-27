export type SellerStatus = 'ACTIVE' | 'TEMPORARILY_SUSPENDED' | 'PERMANENTLY_SUSPENDED'
export type ListingStatus = 'AVAILABLE' | 'RESERVED' | 'PAYMENT_PENDING' | 'SUSPENDED_BY_POLICY' | 'SOLD'
export type OrderStatus = 'PAID' | 'TICKET_SENT' | 'CONFIRMED' | 'REFUND_PENDING' | 'CANCELLED' | 'DISPUTED' | 'REFUNDED'
export type AgentStatus = 'ACTIVE' | 'PAYMENT_PENDING' | 'DONE' | 'PAYMENT_FAILED' | 'PAYMENT_METHOD_INVALID' | 'CANCELLED' | 'EXPIRED'

export type UserProfile = {
  id: number
  nickname: string
  email: string
  phoneNumber: string | null
  phoneVerified: boolean
  reviewScore: number | null
  encoreVibeScore: number
  pointBalance: number
  sellerStatus: SellerStatus
  sellSuspendedUntil: string | null
  sellerCancelledOrderCount: number
  reactivationPendingListingCount: number
  version: number
  profileImageUrl: string | null
}

export type PerformanceSummary = {
  id: number
  title: string
  genre: string
  venueName: string
  posterUrl: string | null
  startsOn: string
  endsOn: string
}

/**
 * PERF-BROWSE-001. 집계 세 필드는 목록에만 있고 상세에는 없다 — 그래서 PerformanceDetail이
 * 아니라 이 타입에 붙인다. lowestNormalPrice는 NORMAL 매물이 없으면 null이다. 카드가 적는
 * 값은 lowestUnitPrice — 더치 현재가(SRCH-FLT-003과 같은 식)를 포함한 조회 시각의 최저가이며
 * 매물이 0건일 때만 null이다.
 */
export type PerformanceListItem = PerformanceSummary & {
  availableListingCount: number
  lowestNormalPrice: number | null
  dutchListingCount: number
  lowestUnitPrice: number | null
}

export type Listing = {
  listingId: number
  sellerId?: number
  performanceId: number
  sessionId: number
  sessionStartsAt: string
  type: 'NORMAL' | 'DUTCH'
  seatType: 'RESERVED' | 'STANDING'
  seatGrade: string
  floor: number | null
  zone: string | null
  rowNo: string | null
  quantity: number
  sellerAttestedAdjacent: boolean
  delivery: ('PIN' | 'ONSITE' | 'SHIPPING' | 'OTHER')[]
  seatNumbers?: number[] | null
  entryNo?: number[] | null
  price?: number | null
  currentUnitPrice: number
  faceValue: number
  discountRate?: number
  negotiable: boolean
  description?: string | null
  status: ListingStatus
  version: number
  createdAt: string
  dutch?: { startPrice: number; floorPrice: number; stepAmount: number; stepIntervalMin: number; stepIntervalSec?: number | null; startedAt: string; nextDropAt?: string | null; nextUnitPrice?: number | null } | null
  pricedAt?: string
}

export type ListingDetail = Listing & {
  sellerId: number
  sellerNickname: string
  sellerReviewScore: number | null
  offerAvailable: boolean
  minOfferedPrice: number | null
  remainingOfferCount: number | null
}

export type OwnedListing = Pick<Listing, 'listingId' | 'performanceId' | 'sessionStartsAt' | 'type' | 'quantity' | 'seatType' | 'seatGrade' | 'faceValue' | 'currentUnitPrice' | 'delivery' | 'status' | 'version' | 'createdAt' | 'dutch'> & {
  performanceTitle: string
  /** 공연에서 온다 — 매물 자체의 값이 아니라 조인 결과다. `performanceTitle`과 같은 자리. */
  posterUrl: string | null
  deletedAt: string | null
  reservedBuyerId: number | null
  reservedUntil: string | null
}
/** `status`는 여러 개를 넘길 수 있다 — `판매 중` 탭이 "팔린 것 빼고 전부"를 묻는다. */
export type OwnedListingFilters = { status?: ListingStatus | readonly ListingStatus[]; deleted?: boolean; cursor?: string; limit?: number }
export type OwnedListingPage = { items: OwnedListing[]; nextCursor: string | null; pricedAt: string }

export type ListingSummary = Omit<
  Listing,
  'sellerId' | 'seatNumbers' | 'entryNo' | 'price' | 'currentUnitPrice' | 'discountRate' | 'description'
> & {
  performanceTitle: string
  venueName: string
  unitPrice: number
}

export type PerformanceDetail = PerformanceSummary & {
  seatScale: number | null
  seatGradeParsed: boolean
  seatGradePrices: Record<string, number>
  sessionCount: number
}

export type PerformanceSession = {
  id: number
  performanceId: number
  startsAt: string
}
