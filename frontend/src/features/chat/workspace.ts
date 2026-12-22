import { chatApi, type ChatMessage, type ChatRoom, type ChatRoomItem } from '../../api/chat'
import { ApiError } from '../../api/client'
import { USE_MOCK_API } from '../../config/runtime'
import { connectChat, previewTransport } from './transport'
import { attachmentPolicies, validateAttachments } from '../common/attachmentPolicy'

export function createChatPreview(): typeof chatApi {
  const rooms: ChatRoom[] = [7781, 7782, 7783].map((roomId, i) => ({ roomId, orderId: 9107 + i, listingId: 7101 + i, listingType: 'NORMAL', listingStatus: 'SOLD', unitPrice: 50000, faceValue: 100000, quantity: 1, buyerId: 4021, sellerId: 733, counterpartNickname: ['티켓요정', '골든아워', '제이엠'][i], counterpartImageUrl: null, myRole: i === 1 ? 'SELLER' : 'BUYER', unreadCount: 0, myLastReadMessageId: null, createdAt: '2026-09-01T10:00:00+09:00' }))
  let sequence = 100
  const conversation = ['안녕하세요. 티켓 전달 방법을 확인하고 싶어요.', '네, 모바일 PIN으로 전달드릴게요.', '공연 전날까지 받을 수 있을까요?', '네. 전달이 끝나면 이 채팅으로 알려드리겠습니다.', '양도받을 연락처는 주문 정보와 동일합니다.', '확인했습니다. 오늘 오후에 전달할게요.', '감사합니다. 전달 후 알려주세요.', '티켓 전달을 완료했습니다. 확인 부탁드려요.']
  const rows: ChatMessage[] = conversation.map((text, i) => ({ messageId: i + 1, roomId: 7781, senderId: i % 2 ? 4021 : 733, type: 'TEXT', text, images: [], createdAt: new Date(Date.UTC(2026, 8, 1, 1, i)).toISOString() }))
  const images = new Map<number, Blob>()
  const hiddenRoomIds = new Set<number>()
  const room = (id: number) => { const result = rooms.find(r => r.roomId === id); if (!result) throw new ApiError(404, 'CHAT_ROOM_NOT_FOUND', '채팅방을 찾을 수 없습니다.'); return result }
  const append = (id: number, type: 'TEXT' | 'IMAGE', text: string | null, files: readonly File[] = []) => {
    const r = room(id)
    hiddenRoomIds.delete(id)
    const message: ChatMessage = { messageId: ++sequence, roomId: id, senderId: r.myRole === 'BUYER' ? r.buyerId : r.sellerId, type, text, images: files.map(file => { const imageId = ++sequence; images.set(imageId, file); return { imageId, imageUrl: `/api/chat-images/${imageId}`, originalName: file.name, mimeType: file.type, size: file.size } }), createdAt: new Date().toISOString() }
    rows.push(message); return structuredClone(message)
  }
  return {
    rooms: async (_token, cursor, hidden = false) => {
      const start = Number(cursor ?? 0)
      if (!Number.isInteger(start) || start < 0) throw new ApiError(400, 'MALFORMED_REQUEST', '페이지를 다시 조회해주세요.')
      const scoped = rooms.filter(r => hiddenRoomIds.has(r.roomId) === hidden)
      const items: ChatRoomItem[] = scoped.slice(start, start + 20).map((r, i) => { const last = rows.filter(m => m.roomId === r.roomId).at(-1); return { roomId: r.roomId, orderId: r.orderId, listingId: r.listingId, myRole: r.myRole, counterpartNickname: r.counterpartNickname, counterpartImageUrl: r.counterpartImageUrl, counterpartReviewScore: [4.6, 4.9, 4.2][i] ?? null, performanceTitle: ['IU HEREH WORLD TOUR', '뮤지컬 지킬앤하이드', 'DAY6 THE PRESENT'][i] ?? '공연 티켓 거래', listingTitleSummary: ['IU HEREH WORLD TOUR 2매 · 지정석 A석', '뮤지컬 지킬앤하이드 1매 · VIP석', 'DAY6 THE PRESENT 2매 · 스탠딩'][i] ?? `주문 ${r.orderId}`, unreadCount: r.unreadCount, canHide: i !== 1, lastMessage: last ? { messageId: last.messageId, type: last.type, preview: last.text ?? `사진 ${last.images.length}장`, createdAt: last.createdAt } : null } })
      return { items, nextCursor: null, hasNext: false }
    },
    hideRoom: async (_token, id) => {
      const index = rooms.findIndex(candidate => candidate.roomId === id)
      if (index < 0) throw new ApiError(404, 'CHAT_ROOM_NOT_FOUND', '채팅방을 찾을 수 없습니다.')
      hiddenRoomIds.add(id)
    },
    restoreRoom: async (_token, id) => { room(id); hiddenRoomIds.delete(id) },
    room: async (_token, id) => structuredClone(room(id)),
    messages: async (_token, id, query = {}) => {
      room(id)
      const start = Number(query.cursor ?? 0)
      if (!Number.isInteger(start) || start < 0) throw new ApiError(400, 'MALFORMED_REQUEST', '페이지를 다시 조회해주세요.')
      const data = rows.filter(m => m.roomId === id && (!query.afterMessageId || m.messageId > query.afterMessageId)).sort((a, b) => query.afterMessageId ? a.messageId - b.messageId : b.messageId - a.messageId)
      const end = start + (query.limit ?? 20)
      return { items: structuredClone(data.slice(start, end)), hasNext: end < data.length, nextCursor: end < data.length ? String(end) : null }
    },
    sendText: async (_token, id, text) => { if (!text.trim() || text.length > 2000) throw new ApiError(422, 'VALIDATION_FAILED', '메시지는 1~2000자로 입력해주세요.'); return append(id, 'TEXT', text) },
    sendImages: async (_token, id, files) => { const errors = validateAttachments(files, attachmentPolicies.chat); if (!files.length || errors.length) throw new ApiError(422, 'VALIDATION_FAILED', errors.join(' ') || '사진을 선택해주세요.'); return append(id, 'IMAGE', null, files) },
    markRead: async (_token, id, messageId) => { const r = room(id); if (!rows.some(m => m.roomId === id && m.messageId === messageId)) throw new ApiError(422, 'MESSAGE_NOT_IN_ROOM', '메시지를 확인해주세요.'); r.myLastReadMessageId = Math.max(r.myLastReadMessageId ?? 0, messageId); return { roomId: id, lastReadMessageId: r.myLastReadMessageId, unreadCount: 0 } },
    image: async (_token, id) => { const blob = images.get(id); if (!blob) throw new ApiError(404, 'IMAGE_NOT_FOUND', '사진을 찾을 수 없습니다.'); return blob },
  }
}
export const chatWorkspace = USE_MOCK_API ? createChatPreview() : chatApi
export const chatTransport = USE_MOCK_API ? previewTransport : connectChat

// No order->room endpoint exists: resolve the identifiers returned by the authorized list.
// 목록에 없으면 내가 삭제한 방에서도 찾는다 — 삭제는 거래가 끝난 방을 내 목록에서만 빼는 것이라(OFFER-CHAT-011)
// 주문 화면의 채팅 버튼은 그 방에도 가야 한다.
export async function findOrderRoom(token: string, orderId: number) {
  const visible = await scanRooms(token, orderId, false)
  if (visible !== null) return visible
  const deleted = await scanRooms(token, orderId, true)
  if (deleted !== null) return deleted
  throw new ApiError(404, 'CHAT_ROOM_NOT_FOUND', '이 주문의 채팅방을 찾을 수 없습니다.')
}

async function scanRooms(token: string, orderId: number, hidden: boolean): Promise<number | null> {
  const cursors = new Set<string>()
  let cursor: string | undefined
  for (;;) {
    const page = hidden ? await chatWorkspace.rooms(token, cursor, true) : await chatWorkspace.rooms(token, cursor)
    const room = page.items.find(item => item.orderId === orderId)
    if (room) return room.roomId
    if (!page.hasNext) return null
    if (!page.nextCursor || cursors.has(page.nextCursor)) throw new Error('채팅방 페이지 정보를 확인할 수 없습니다.')
    cursor = page.nextCursor; cursors.add(cursor)
  }
}
