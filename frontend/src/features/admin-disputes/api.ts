import { ApiError, apiBlobRequest, apiRequest, toQuery, tradeApi, type Dispute, type Order, type Page, type UserProfile } from '../../api'

export type Resolution = 'BUYER_WON' | 'SELLER_WON'
export type Status = 'OPEN' | 'RESOLVED'
export type AdminDispute = Dispute & { orderVersion: number; resolvedBy: number | null; resolutionNote: string | null }
export type AdminChatImage = { imageId: number; imageUrl: string; originalName: string; mimeType: string; size: number }
export type AdminChatMessage = { messageId: number; senderId: number; senderRole: 'BUYER' | 'SELLER'; senderNickname: string; type: 'TEXT' | 'IMAGE'; text: string | null; images: AdminChatImage[]; createdAt: string }
export type AdminChat = { disputeId: number; roomId: number; orderId: number; buyer: { userId: number; nickname: string }; seller: { userId: number; nickname: string }; items: AdminChatMessage[]; nextCursor: string | null; hasNext: boolean }
export type QueueItem = {
  disputeId: number; orderId: number; reason: Dispute['reason']; status: Status
  resolution: Resolution | null; version: number; orderStatus: Order['status']; orderVersion: number
  buyerId: number; buyerNickname: string; sellerId: number; sellerNickname: string; totalAmount: number; deliveryMethod: string
  performanceTitle: string; sessionStartsAt: string; evidenceCount: { image: number; video: number }
  settlementState: string | null; refundState: string | null; createdAt: string
}
export type Decision = { version: number; orderVersion: number; resolution: Resolution; note: string }
export type DecisionResult = { disputeId: number; status: 'RESOLVED'; resolution: Resolution; version: number }
export interface AdminDisputeApi {
  list(token: string, status: Status, cursor?: string): Promise<Page<QueueItem>>
  detail(token: string, id: number): Promise<AdminDispute>
  order(token: string, id: number): Promise<Order>
  user(token: string, id: number): Promise<UserProfile>
  evidence(token: string, id: number, evidenceId: number): Promise<Blob>
  chat(token: string, id: number, cursor?: string): Promise<AdminChat>
  chatImage(token: string, id: number, imageId: number): Promise<Blob>
  resolve(token: string, id: number, body: Decision, key: string): Promise<DecisionResult>
}
const invalid = () => new ApiError(0, 'INVALID_RESPONSE', '서버 응답이 관리자 분쟁 계약과 다릅니다. 담당자에게 확인해주세요.')
export const adminDisputeApi: AdminDisputeApi = {
  async list(token, status, cursor) {
    const page = await apiRequest<Page<QueueItem>>(`/api/admin/disputes${toQuery({ status, cursor, limit: 20 })}`, { token })
    // Do not invent a cursor or map the current backend's incomplete array response.
    if (!Array.isArray(page.items) || typeof page.hasNext !== 'boolean' ||
      !(page.nextCursor === null || typeof page.nextCursor === 'string') ||
      (page.hasNext && !page.nextCursor) || page.items.some(i => !Number.isSafeInteger(i.disputeId) || !Number.isSafeInteger(i.buyerId) || !Number.isSafeInteger(i.sellerId))) throw invalid()
    return page
  },
  async detail(token, id) {
    const data = await apiRequest<AdminDispute>(`/api/disputes/${id}`, { token })
    if (data.id !== id || !Number.isSafeInteger(data.orderVersion) || !Number.isSafeInteger(data.version)) throw invalid()
    return data
  },
  order: tradeApi.order,
  user: (token, id) => apiRequest<UserProfile>(`/api/admin/users/${id}`, { token }),
  evidence: tradeApi.disputeEvidence,
  async chat(token, id, cursor) {
    const data = await apiRequest<AdminChat>(`/api/admin/disputes/${id}/chat${toQuery({ cursor, limit: 50 })}`, { token })
    if (data.disputeId !== id || !Number.isSafeInteger(data.roomId) || !Number.isSafeInteger(data.orderId) ||
      !Array.isArray(data.items) || typeof data.hasNext !== 'boolean' ||
      !(data.nextCursor === null || typeof data.nextCursor === 'string') || (data.hasNext && !data.nextCursor)) throw invalid()
    return data
  },
  chatImage: (token, id, imageId) => apiBlobRequest(`/api/admin/disputes/${id}/chat-images/${imageId}`, token),
  resolve: (token, id, body, key) => apiRequest<DecisionResult>(`/api/admin/disputes/${id}/resolve`, {
    method: 'POST', token, body, idempotencyKey: key, skipAuthRefresh: true,
  }),
}

export const reasonLabels: Record<Dispute['reason'], string> = {
  TICKET_NOT_DELIVERED: '기한 내 티켓 미전달', TICKET_INFO_MISMATCH: '티켓 정보 불일치',
  FALSE_ADJACENCY: '허위 연석', UNUSABLE_OR_DUPLICATE_TICKET: '입장 불가·중복 티켓',
  FALSE_FACE_VALUE: '정가 허위', OTHER: '기타',
}

/**
 * 환불 승인이 판매자에게 남기는 결과. 판정은 되돌릴 수 없어 확인창에서 미리 말한다.
 *
 * <p>판매자 귀책 사유는 판매자 취소와 같은 페널티(총액의 10%, 원 미만 버림, `ESCROW-PT-004`), 허위 연석은
 * 판매 정지(`AP-ORDER-006`), 기타는 아무것도 없다. 정본은 서버의 `DisputeReason`이다.
 */
export function sellerOutcomeOfRefund(reason: Dispute['reason'], totalAmount: number): string | null {
  if (reason === 'FALSE_ADJACENCY') return '판매자에게 판매 정지가 걸립니다.'
  if (reason === 'OTHER') return null
  return `판매자 카드에 페널티 ${Math.floor(totalAmount * 0.1).toLocaleString('ko-KR')}원(결제 총액의 10%)을 청구합니다.`
}
