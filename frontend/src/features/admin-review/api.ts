import { ApiError, apiRequest, commandKey, toQuery, type Page } from '../../api'

export type ReviewKind = 'payments' | 'settlements' | 'refunds' | 'penalties'

/** 네 목록의 정본은 trade-api.md §5다. 제공자 식별자와 거절 코드는 어느 목록에도 오지 않는다(§1.8). */
export type PaymentReview = {
  paymentId: number; state: string; path: 'AUTOMATIC' | 'MANUAL'; performanceTitle: string
  buyerId: number; buyerNickname: string; listingId: number; listingStatus: string; listingVersion: number
  agentId: number | null; agentStatus: string | null
  unitPrice: number; quantity: number; shippingFee: number; totalAmount: number; unknownSince: string | null
}
export type SettlementReview = {
  settlementId: number; state: string; reason: 'RESULT_UNKNOWN' | 'RETRY_EXHAUSTED' | 'ACCOUNT_MISSING'
  operationRef: number | null; orderId: number; orderStatus: string; orderVersion: number
  performanceTitle: string; sellerId: number; sellerNickname: string; amount: number; waitingSince: string
}
export type RefundReview = {
  refundId: number; state: 'UNDER_REVIEW' | 'FAILED'; cause: 'SELLER_CANCEL' | 'DISPUTE_BUYER_WON' | 'APPROVAL_COMPENSATION'
  orderId: number | null; orderStatus: string | null; orderVersion: number | null
  listingId: number; listingVersion: number | null; settlementState: string | null
  performanceTitle: string; buyerId: number; buyerNickname: string; amount: number; waitingSince: string
}
export type PenaltyReview = {
  penaltyId: number; state: string; orderId: number; orderStatus: string; orderVersion: number
  performanceTitle: string; sellerId: number; sellerNickname: string; buyerId: number; buyerNickname: string
  amount: number; waitingSince: string
}
export type ReviewItems = {
  payments: PaymentReview; settlements: SettlementReview; refunds: RefundReview; penalties: PenaltyReview
}

/** 판정에 넣는 stale-read 가드. 대상마다 하나만 쓴다(§1.6). */
export type VersionGuard = { orderVersion: number } | { listingVersion: number }
export type Command = {
  /** `reconcile`은 이미 벌어진 일을 적고, `retry`는 실패로 확정한 환불을 다시 보낸다. */
  type: 'reconcile' | 'retry'
  outcome?: 'SUCCEEDED' | 'FAILED'
  guard: VersionGuard
  /** 이 건이 확인 대기가 된 시각. 본문에는 넣지 않고 멱등키에만 쓴다. */
  round: string | null
}

export interface AdminReviewApi {
  list<K extends ReviewKind>(token: string, kind: K, cursor?: string): Promise<Page<ReviewItems[K]>>
  act(token: string, kind: ReviewKind, id: number, command: Command, note: string): Promise<{ state: string }>
}

const idFields = { payments: 'paymentId', settlements: 'settlementId', refunds: 'refundId', penalties: 'penaltyId' } as const
const invalid = () => new ApiError(0, 'INVALID_RESPONSE', '서버 응답이 관리자 확인 목록 계약과 다릅니다. 담당자에게 확인해주세요.')

export const adminReviewApi: AdminReviewApi = {
  async list<K extends ReviewKind>(token: string, kind: K, cursor?: string) {
    const page = await apiRequest<Page<ReviewItems[K]>>(`/api/admin/${kind}/review-required${toQuery({ cursor, limit: 20 })}`, { token })
    if (!Array.isArray(page.items) || typeof page.hasNext !== 'boolean' || (page.hasNext && !page.nextCursor) ||
      page.items.some(item => !Number.isSafeInteger((item as Record<string, unknown>)[idFields[kind]]))) throw invalid()
    return page
  },
  act(token, kind, id, { type, outcome, guard, round }, note) {
    const body = { ...guard, ...(outcome && { outcome }), note }
    return apiRequest<{ state: string }>(`/api/admin/${kind}/${id}/${type}`, {
      method: 'POST', token, body, skipAuthRefresh: true,
      // 정산·환불·페널티 판정은 주문 version을 올리지 않는다. 본문만으로 키를 만들면, 실패로 확정해 다시 보낸
      // 정산이 또 확인 대기로 왔을 때 같은 메모의 두 번째 판정이 첫 응답을 재생받고 아무 일도 하지 않는다.
      idempotencyKey: commandKey(type, { ...body, round }),
    })
  },
}
