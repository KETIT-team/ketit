import { apiBlobRequest, apiRequest, commandKey, createIdempotencyKey, toQuery, type Page } from './client'
import type { AgentStatus, Listing, ListingDetail, OrderStatus, OwnedListingFilters, OwnedListingPage } from './types'

export type AutomaticPurchase = {
  id: number; performanceId: number; sessionId: number | null; maxUnitPrice: number
  quantity: number; paymentMethodId: number; expiresAt: string; status: AgentStatus; version: number
  seatType: 'RESERVED' | 'STANDING' | null; seatGrades: string[]; zones: string[]
  /** 층 범위. 후보 목록에 매이지 않는다 — 매물 없는 공연에도 걸 수 있다(`AP-REG-009`). */
  minFloor: number | null; maxFloor: number | null
  /** 열 범위. 서버는 `listing.row_no_num`과 비교하므로 숫자로 적힌 열에만 걸린다(`AP-MATCH-005`). */
  minRowNo: number | null; maxRowNo: number | null
  minFrontNumber: number | null; maxFrontNumber: number | null; adjacentOnly: boolean
  deliveryMethods: ('PIN' | 'ONSITE' | 'SHIPPING' | 'OTHER')[]
  minSellerReviewScore: number | null; createdAt: string; orderId: number | null
  sourceAgentId: number | null
  /**
   * 이 자동구매로 이미 재등록했는가(`AP-REG-007`). 재등록본을 목록에서 지웠거나(`AP-REG-011`)
   * 다른 페이지에 있어도 참이다 — 목록의 `sourceAgentId`만으로는 그 경우를 알아볼 수 없다.
   */
  recreated?: boolean
  payment?: { state: string; totalAmount?: number } | null
}

export type PaymentMethod = {
  id: number
  /** 토스가 준 카드 발급사 두 자리 코드(`41`·`11`). 제공자가 알려주기 전에는 `UNKNOWN`이다. */
  issuerCode: string
  /** 토스가 준 카드 종류. `신용`·`체크`·`기프트` 중 하나이며 확정 전에는 null이다. */
  cardType: string | null
  maskedNumber: string
  alias: string
  status: 'ACTIVE' | 'REVOKED'
  version: number
  revocation: 'NONE' | 'DEFERRED' | 'COMPLETED'
}

export type PaymentMethodRegistration = {
  cardNumber: string
  cardExpirationYear: string
  cardExpirationMonth: string
  cardPassword: string
  customerIdentityNumber: string
  alias: string
}

export type PaymentMethodReplacement = Omit<PaymentMethodRegistration, 'alias'> & {
  version: number
}

export type PaymentMethodRevocation = PaymentMethod & {
  terminatedAgentIds: number[]
  deferredAgentIds: number[]
}

export type LinkedAccount = {
  id: number
  bankCode: string
  maskedAccountNo: string
  holderName: string
  verified: boolean
  verifiedAt: string | null
  purpose: ['SETTLEMENT']
}

export type LinkedAccountState = {
  verified: LinkedAccount | null
  pending: LinkedAccount | null
}

export type LinkedAccountRegistration = {
  bankCode: string
  accountNo: string
  holderName: string
}

export type AutomaticPurchaseCreateRequest = Omit<AutomaticPurchase,
  'id' | 'status' | 'version' | 'createdAt' | 'orderId' | 'payment' | 'sourceAgentId' | 'recreated'>

export type Order = {
  id: number; listingId: number; buyerId: number; sellerId: number; status: OrderStatus
  unitPrice: number; quantity: number; shippingFee: number; totalAmount: number
  pointsUsed: number; cardChargedAmount: number; version: number
  allowedActions?: ('CONFIRM' | 'OPEN_DISPUTE' | 'MARK_TICKET_SENT' | 'MARK_TICKET_RECEIVED' | 'CANCEL')[]
  disputableUntil?: string
  disputeStatus?: 'OPEN' | 'RESOLVED' | null
  /**
   * 서버가 처음부터 실어 보내던 값인데 이 타입이 선언하지 않아 화면이 쓰지 못했다.
   * 그래서 주문 상세에 무슨 공연인지·어느 좌석인지가 한 줄도 없었다.
   */
  listing?: {
    id: number; performanceId: number; sessionId: number; sessionStartsAt: string
    seatType: 'RESERVED' | 'STANDING'; seatGrade: string
    floor: number | null; zone: string | null; rowNo: string | null
    seatNumbers?: number[] | null; entryNo?: number[] | null; sellerAttestedAdjacent: boolean; status: string
  }
  deliveryMethod?: 'PIN' | 'ONSITE' | 'SHIPPING' | 'OTHER'
  autoConfirmAt?: string | null
  createdAt?: string
}

export type OrderListingSummary = {
  id: number
  performanceId: number
  performanceTitle: string
  posterUrl?: string | null
  venueName?: string
  sessionId: number
  sessionStartsAt: string
  seatType: 'RESERVED' | 'STANDING'
  seatGrade: string
  status?: string
}

export type BuyerOrderItem = {
  id: number
  status: OrderStatus
  version: number
  sellerId: number
  listing: OrderListingSummary
  unitPrice: number
  quantity: number
  shippingFee: number
  totalAmount: number
  deliveryMethod: string
  agentId: number | null
  paymentState: string
  refundState: string | null
  disputeStatus: 'OPEN' | 'RESOLVED' | null
  autoConfirmAt: string
  disputableUntil: string
  allowedActions: ('CONFIRM' | 'OPEN_DISPUTE' | 'MARK_TICKET_RECEIVED')[]
  createdAt: string
}

export type SellerOrderItem = {
  id: number
  status: OrderStatus
  version: number
  buyerId: number
  listing: OrderListingSummary
  unitPrice: number
  quantity: number
  shippingFee: number
  totalAmount: number
  deliveryMethod: string
  settlementState: string | null
  disputeStatus: 'OPEN' | 'RESOLVED' | null
  autoConfirmAt: string
  allowedActions: ('MARK_TICKET_SENT' | 'CANCEL')[]
  createdAt: string
}

export type DisputeReason = 'TICKET_NOT_DELIVERED' | 'TICKET_INFO_MISMATCH' | 'FALSE_ADJACENCY' | 'UNUSABLE_OR_DUPLICATE_TICKET' | 'FALSE_FACE_VALUE' | 'OTHER'
export type DisputeEvidence = { id: number; originalName: string; mimeType: 'image/jpeg' | 'image/png' | 'video/mp4'; size: number; downloadUrl?: string }
export type Dispute = {
  id: number; orderId: number; reason: DisputeReason; description?: string
  status: 'OPEN' | 'RESOLVED'; resolution: 'BUYER_WON' | 'SELLER_WON' | null
  version: number; resolvedAt?: string | null; createdAt: string
  evidence: DisputeEvidence[]
  order: { id: number; status: OrderStatus; version: number; totalAmount?: number; sessionStartsAt?: string }
}

/** `performanceTitle`·`sessionStartsAt`은 주문의 매물 → 회차 → 공연을 따라간 값이다(order-api.md `GET /api/disputes`). */
export type MyDisputeItem = Pick<Dispute, 'id' | 'orderId' | 'reason' | 'status' | 'resolution' | 'createdAt'> & {
  performanceTitle: string; sessionStartsAt: string
}

export type CheckoutPayment = {
  paymentKey?: string
  paymentMethodId?: number
  amount?: number
  deliveryMethod: string
  expectedUnitPrice: number
  pointsUsed?: number
}

export type OfferCheckoutPayment = Omit<CheckoutPayment, 'expectedUnitPrice'>

export type OcrAutofillResult = {
  performanceId: number | null
  performanceTitle: string | null
  sessionStartsAt: string | null
  seatType: 'RESERVED' | 'STANDING' | null
  seatGrade: string | null
  floor: number | null
  zone: string | null
  rowNo: number | null
  seatNumbers: number[] | null
  entryNo: number[] | null
  faceValue: number | null
}

export type PurchaseResult = {
  orderId: number | null
  orderStatus: OrderStatus | null
  paymentId: number
  paymentState: string
  listingId: number
  unitPrice: number
  quantity: number
  shippingFee: number
  totalAmount: number
  pointsUsed?: number
  deliveryMethod: string
  version?: number
}

export type PaymentStatus = {
  id: number
  state: 'AWAITING_RESULT' | 'PAID' | 'FAILED' | 'UNDER_REVIEW' | 'OFFSET_BY_REFUND'
  orderId: number | null
  nextAction: string
  /** 서버는 늘 싣는다. 결제 화면이 조회에 실패했을 때 만드는 임시 상태에만 없다. */
  listingId?: number
}

type ListingBaseRequest = {
  performanceId: number
  sessionStartsAt: string
  quantity: number
  seatGrade: string
  delivery: ('PIN' | 'ONSITE' | 'SHIPPING' | 'OTHER')[]
  faceValue?: number
  zone?: string | null
  description?: string | null
}

type ReservedSeatRequest = {
  seatType: 'RESERVED'
  floor: number
  rowNo: string
  seatNumbers: number[]
  sellerAttestedAdjacent?: boolean
}

type StandingSeatRequest = {
  seatType: 'STANDING'
  entryNo: number[]
  sellerAttestedAdjacent?: false
}

type NormalPriceRequest = { type: 'NORMAL'; price: number; negotiable?: boolean }
type DutchPriceRequest = {
  type: 'DUTCH'
  dutch: {
    startPrice: number
    floorPrice: number
    stepAmount: number
    stepIntervalSec: number
    startedAt: string
  }
}

export type ListingCreateRequest = ListingBaseRequest &
  (ReservedSeatRequest | StandingSeatRequest) &
  (NormalPriceRequest | DutchPriceRequest)

export const listingApi = {
  /** `idempotencyKey`는 초안 단위로 유지한다 — 결과를 모르는 재시도가 매물을 두 건 만들지 않게(`LIST-REG-009`). */
  create: (token: string, body: ListingCreateRequest, idempotencyKey: string) => apiRequest<Listing>('/api/listings', { method: 'POST', token, body, idempotencyKey }),
  get: (id: number) => apiRequest<Listing>(`/api/listings/${id}`),
  detail: (id: number, token?: string | null) => apiRequest<ListingDetail>(`/api/listings/${id}`, { token }),
  update: (token: string, id: number, body: Record<string, unknown>) => apiRequest<Listing>(`/api/listings/${id}`, { method: 'PATCH', token, body }),
  hide: (token: string, id: number, version: number) => apiRequest<{ listingId: number; status: string; deletedAt: string; version: number }>(`/api/listings/${id}/hide`, { method: 'POST', token, body: { version } }),
  remove: (token: string, id: number, version: number) => apiRequest<void>(`/api/listings/${id}${toQuery({ version })}`, { method: 'DELETE', token }),
  mine: (token: string, filters: OwnedListingFilters = {}) => apiRequest<OwnedListingPage>(`/api/listings/mine${toQuery(filters)}`, { token }),
  reactivate: (token: string, id: number, version: number) => apiRequest<Listing>(`/api/listings/${id}/reactivate`, { method: 'POST', token, body: { version } }),
  ocrAutofill: (token: string, image: File) => {
    const body = new FormData()
    body.set('image', image)
    return apiRequest<OcrAutofillResult>('/api/listings/ocr-autofill', { method: 'POST', token, body })
  },
}

export const tradeApi = {
  paymentMethods: (token: string) => apiRequest<Page<PaymentMethod>>('/api/payment-methods', { token }),
  registerPaymentMethod: (token: string, body: PaymentMethodRegistration, idempotencyKey: string) =>
    apiRequest<PaymentMethod>('/api/payment-methods/automatic', { method: 'POST', token, body, idempotencyKey }),
  updatePaymentMethod: (token: string, id: number, body: { version: number; alias: string } | PaymentMethodReplacement, idempotencyKey?: string) =>
    apiRequest<PaymentMethod>(`/api/payment-methods/${id}`, { method: 'PATCH', token, body, idempotencyKey }),
  removePaymentMethod: (token: string, id: number, version: number, idempotencyKey: string) =>
    apiRequest<PaymentMethodRevocation>(`/api/payment-methods/${id}${toQuery({ version })}`, { method: 'DELETE', token, idempotencyKey }),
  linkedAccounts: (token: string) => apiRequest<LinkedAccountState>('/api/linked-accounts', { token }),
  createLinkedAccount: (token: string, body: LinkedAccountRegistration, idempotencyKey: string) =>
    apiRequest<LinkedAccount>('/api/linked-accounts', { method: 'POST', token, body, idempotencyKey }),
  verifyLinkedAccount: (token: string, id: number, authCode: string, idempotencyKey: string) =>
    apiRequest<LinkedAccount>(`/api/linked-accounts/${id}/verify`, { method: 'POST', token, body: { authCode }, idempotencyKey }),
  /** `status`는 반복 가능하고(쉼표로 이어 보낸다) `performanceId`와 함께 서버가 거른다(trade-api.md `GET /api/automatic-purchases`). */
  automaticPurchases: (token: string, cursor?: string, filter: { performanceId?: number; status?: AutomaticPurchase['status'][]; limit?: number } = {}) =>
    apiRequest<Page<AutomaticPurchase>>(`/api/automatic-purchases${toQuery({ cursor, performanceId: filter.performanceId, status: filter.status, limit: filter.limit })}`, { token }),
  automaticPurchase: (token: string, id: number) => apiRequest<AutomaticPurchase>(`/api/automatic-purchases/${id}`, { token }),
  createAutomaticPurchase: (token: string, body: AutomaticPurchaseCreateRequest, idempotencyKey = createIdempotencyKey()) => apiRequest<AutomaticPurchase>('/api/automatic-purchases', { method: 'POST', token, body, idempotencyKey }),
  updateAutomaticPurchase: (token: string, id: number, body: Record<string, unknown>) => apiRequest<AutomaticPurchase>(`/api/automatic-purchases/${id}`, { method: 'PATCH', token, body }),
  extendAutomaticPurchase: (token: string, id: number, body: Record<string, unknown>) => apiRequest<AutomaticPurchase>(`/api/automatic-purchases/${id}/extend`, { method: 'POST', token, body }),
  cancelAutomaticPurchase: (token: string, id: number, version: number) => apiRequest<void>(`/api/automatic-purchases/${id}${toQuery({ version })}`, { method: 'DELETE', token }),
  /** 끝난 자동구매 하나를 목록에서 지운다(`AP-REG-011`). 행·상태는 남고 되돌리는 API는 없다. */
  hideAutomaticPurchase: (token: string, id: number) => apiRequest<void>(`/api/automatic-purchases/${id}/hide`, { method: 'POST', token }),
  /** 끝난 자동구매를 전부 목록에서 지운다. 진행 중인 것은 남는다. */
  hideEndedAutomaticPurchases: (token: string) => apiRequest<{ hiddenCount: number }>('/api/automatic-purchases/hide-ended', { method: 'POST', token }),
  recreateAutomaticPurchase: (token: string, id: number, body: { expiresAt: string; paymentMethodId?: number }, idempotencyKey = createIdempotencyKey()) => apiRequest<AutomaticPurchase>(`/api/automatic-purchases/${id}/recreate`, { method: 'POST', token, body, idempotencyKey }),
  purchaseListing: (token: string, listingId: number, body: CheckoutPayment, idempotencyKey = createIdempotencyKey()) => apiRequest<PurchaseResult>(`/api/listings/${listingId}/purchase`, { method: 'POST', token, body, idempotencyKey }),
  purchaseOffer: (token: string, offerId: number, body: OfferCheckoutPayment, idempotencyKey = createIdempotencyKey()) => apiRequest<PurchaseResult & { priceOfferId?: number }>(`/api/price-offers/${offerId}/purchase`, { method: 'POST', token, body, idempotencyKey }),
  payment: (token: string, paymentId: number) => apiRequest<PaymentStatus>(`/api/payments/${paymentId}`, { token }),
  order: (token: string, id: number) => apiRequest<Order>(`/api/orders/${id}`, { token }),
  orders: (token: string, filters: { status?: string; cursor?: string; limit?: number } = {}) => apiRequest<Page<BuyerOrderItem>>(`/api/orders${toQuery(filters)}`, { token }),
  sellerOrders: (token: string, filters: { status?: string; cursor?: string; limit?: number } = {}) => apiRequest<Page<SellerOrderItem>>(`/api/seller/orders${toQuery(filters)}`, { token }),
  markTicketSent: (token: string, id: number, version: number) => apiRequest<Order>(`/api/orders/${id}/ticket-sent`, { method: 'POST', token, body: { version } }),
  markTicketReceived: (token: string, id: number, version: number) => apiRequest<Order>(`/api/orders/${id}/ticket-received`, { method: 'POST', token, body: { version } }),
  // 키는 본문(버전 포함)에서 만든다 — 응답을 잃고 다시 누르면 원 응답을 재생받는다(client.ts commandKey).
  confirmOrder: (token: string, id: number, version: number) => apiRequest<Order>(`/api/orders/${id}/confirm`, { method: 'POST', token, body: { version }, idempotencyKey: commandKey('confirm', { version }) }),
  cancelOrder: (token: string, id: number, version: number, reason: string) => apiRequest<Order>(`/api/orders/${id}/cancel`, { method: 'POST', token, body: { version, reason }, idempotencyKey: commandKey('cancel', { version, reason }) }),
  createDispute: (token: string, id: number, body: FormData) => apiRequest<Dispute>(`/api/orders/${id}/disputes`, { method: 'POST', token, body }),
  /** 최신 접수순 커서 페이지(ESCROW-DISPUTE-008, trade-api.md §1.3). */
  disputes: (token: string, cursor?: string) => apiRequest<Page<MyDisputeItem>>(`/api/disputes${toQuery({ cursor })}`, { token }),
  dispute: (token: string, id: number) => apiRequest<Dispute>(`/api/disputes/${id}`, { token }),
  disputeEvidence: (token: string, disputeId: number, evidenceId: number) => apiBlobRequest(`/api/disputes/${disputeId}/evidence/${evidenceId}`, token),
}
