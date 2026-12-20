import { priceOffersApi } from '../../api/priceOffers'
import { accountApi, apiRequest, catalogApi, listingApi, toQuery, tradeApi, type Listing, type ListingCreateRequest, type OwnedListingFilters, type OwnedListingPage, type Page, type SellerStatus } from '../../api'

export type SellerEligibility = { userId: number; sellerStatus: SellerStatus; sellSuspendedUntil: string | null; verifiedAccount: boolean; activeCard: boolean }
export const realListingWorkspace = {
  ocrAutofill: listingApi.ocrAutofill,
  performances: catalogApi.performances,
  performance: catalogApi.performance,
  sessions: catalogApi.sessions,
  seatGrades: catalogApi.seatGrades,
  seatOptions: catalogApi.seatOptions,
  seatZones: catalogApi.seatZones,
  get: listingApi.get,
  mine: listingApi.mine,
  // 판매 관리의 `판매 내역` 탭. 매물이 아니라 주문이라 출처가 다르지만, 판매자가 보는
  // 화면은 하나이므로 같은 작업공간에 둔다 — 화면이 모드 분기를 알지 않게 한다.
  soldOrders: tradeApi.sellerOrders,
  /**
   * 매물별 대기 중인 받은 제안 건수.
   *
   * <p>매물 응답에는 이 값이 없다. 대신 받은 제안 목록이 `listingId`를 주므로 한 번 읽어
   * 매물별로 센다 — 매물마다 따로 묻지 않는다(그러면 매물 수만큼 요청이 나간다).
   *
   * <p>세는 것은 {@code PENDING}뿐이다. 수락·거절·만료된 제안은 판매자가 더 할 일이 없어
   * 건수로 부르면 누를 이유가 없는 버튼이 된다.
   */
  pendingOfferCounts: async (token: string): Promise<Record<number, number>> => {
    const page = await priceOffersApi.list(token, { role: 'SELLER', status: 'PENDING', limit: 100 })
    const counts: Record<number, number> = {}
    for (const offer of page.items) counts[offer.listingId] = (counts[offer.listingId] ?? 0) + 1
    return counts
  },
  create: (token: string, data: Record<string, unknown>, idempotencyKey: string) => listingApi.create(token, data as ListingCreateRequest, idempotencyKey),
  update: listingApi.update,
  hide: async (token: string, id: number, version: number) => { await listingApi.hide(token, id, version) },
  remove: listingApi.remove,
  reactivate: async (token: string, id: number, version: number) => { await listingApi.reactivate(token, id, version) },
  eligibility: async (token: string): Promise<SellerEligibility> => {
    const [user, accounts] = await Promise.all([
      accountApi.me(token),
      apiRequest<{ verified: { verified: boolean } | null }>('/api/linked-accounts', { token }),
    ])
    let cursor: string | undefined
    let activeCard = false
    const seen = new Set<string>()
    do {
      const page = await apiRequest<Page<{ status: string; revocation: string }>>(`/api/payment-methods${toQuery({ status: 'ACTIVE', limit: 100, cursor })}`, { token })
      activeCard = page.items.some((card) => card.status === 'ACTIVE' && card.revocation === 'NONE')
      if (activeCard || !page.nextCursor || seen.has(page.nextCursor)) break
      cursor = page.nextCursor
      seen.add(cursor)
    } while (cursor)
    return { userId: user.id, sellerStatus: user.sellerStatus, sellSuspendedUntil: user.sellSuspendedUntil ?? null, verifiedAccount: accounts.verified?.verified === true, activeCard }
  },
}
export type ListingWorkspace = typeof realListingWorkspace
export type { Listing, OwnedListingFilters, OwnedListingPage }
