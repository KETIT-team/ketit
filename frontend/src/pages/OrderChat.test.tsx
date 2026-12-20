import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes, useNavigate } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ChatRoomPage from './ChatRoomPage'
import ChatListPage from './ChatListPage'
import OrderChatSummary from '../features/chat/OrderChatSummary'
import { chatWorkspace, findOrderRoom } from '../features/chat/workspace'
import type { ChatTransport } from '../features/chat/transport'
import { ApiError } from '../api/client'
import type { ChatMessage, ChatRoomItem } from '../api/chat'

const socket = vi.hoisted(() => ({ callbacks: [] as Parameters<ChatTransport>[2][], stops: [] as ReturnType<typeof vi.fn>[] }))
vi.mock('../features/chat/workspace', async importOriginal => {
  const original = await importOriginal<typeof import('../features/chat/workspace')>()
  return { ...original, chatTransport: vi.fn((_token, _id, callbacks) => { socket.callbacks.push(callbacks); const stop = vi.fn(); socket.stops.push(stop); callbacks.state('connected'); return stop }) }
})
const m = (id: number, roomId = 7781): ChatMessage => ({ messageId: id, roomId, senderId: 733, type: 'TEXT', text: `대화 ${id}`, images: [], createdAt: `2026-09-01T01:00:${String(id % 60).padStart(2, '0')}Z` })
const roomItem = (canHide: boolean): ChatRoomItem => ({ roomId: 7781, orderId: 9107, listingId: 7101, myRole: 'BUYER', counterpartNickname: '판매자', counterpartImageUrl: null, counterpartReviewScore: 4.6, performanceTitle: '공연 티켓 거래', listingTitleSummary: '공연 티켓 거래 · 주문 9107', unreadCount: 0, canHide, lastMessage: null })
let observer: IntersectionObserverCallback
beforeEach(() => {
  socket.callbacks.length = 0; socket.stops.length = 0
  vi.stubGlobal('IntersectionObserver', class { constructor(callback: IntersectionObserverCallback) { observer = callback } observe() {} disconnect() {} })
  vi.spyOn(chatWorkspace, 'room').mockImplementation(async (_token, id) => ({ roomId: id, orderId: id === 7781 ? 9107 : 9108, listingId: 7101, listingType: 'NORMAL', listingStatus: 'SOLD', unitPrice: 50000, faceValue: 100000, quantity: 1, buyerId: 4021, sellerId: 733, counterpartNickname: '거래 상대', counterpartImageUrl: null, myRole: id === 7781 ? 'BUYER' : 'SELLER', unreadCount: 0, myLastReadMessageId: null, createdAt: '2026-09-01' }))
  vi.spyOn(chatWorkspace, 'messages').mockImplementation(async (_token, id) => ({ items: [m(2, id)], nextCursor: null, hasNext: false }))
  vi.spyOn(chatWorkspace, 'markRead').mockImplementation(async (_token, id, lastReadMessageId) => ({ roomId: id, lastReadMessageId, unreadCount: 0 }))
  vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:preview')
  vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
})
afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals() })
function SwitchRoom() { const nav = useNavigate(); return <button onClick={() => nav('/chat/7782')}>방 변경</button> }
function mount(path = '/chat/7781') {
  return render(<MemoryRouter initialEntries={[path]}><SwitchRoom /><Routes><Route path="/chat" element={<ChatListPage />} /><Route path="/chat/:threadId" element={<ChatRoomPage />} /><Route path="/trade/:orderId" element={<OrderChatSummary orderId={9107} />} /></Routes></MemoryRouter>)
}
/**
 * 입력칸이 보이는 것만으로는 구독이 끝났다고 볼 수 없다. 구독은 room이 채워진 뒤
 * useEffect에서 일어나고(useOrderChat), 효과는 커밋 이후에 실행되므로 입력칸이 DOM에
 * 있어도 socket.callbacks가 아직 비어 있는 순간이 존재한다. 기계가 바쁠 때 그 틈이
 * 벌어져 socket.callbacks[0]이 undefined가 됐다 — 아래 테스트 여덟 곳이 그 값을 쓴다.
 */
async function ready() {
  await screen.findByLabelText('메시지')
  await waitFor(() => expect(socket.callbacks.length).toBeGreaterThan(0))
}
function scrollUpToHistory() {
  Object.defineProperty(window, 'scrollY', { configurable: true, value: 120 })
  fireEvent.scroll(window)
  Object.defineProperty(window, 'scrollY', { configurable: true, value: 0 })
  fireEvent.scroll(window)
}
describe('order chat', () => {
  it('uses one send button and preserves text after cancelling an image', async () => {
    const { container } = mount(); await ready()
    fireEvent.change(screen.getByLabelText('메시지'), { target: { value: '보관할 글' } })
    fireEvent.change(container.querySelector('input[type=file]')!, { target: { files: [new File(['x'], 'ticket.png', { type: 'image/png' })] } })
    expect(screen.getByLabelText('메시지')).toBeDisabled()
    expect(screen.getByLabelText('메시지')).toHaveValue('보관할 글')
    expect(screen.getAllByRole('button', { name: '전송' })).toHaveLength(1)
    expect(screen.getByRole('button', { name: '사진 첨부' })).toBeEnabled()
    await userEvent.click(screen.getByRole('button', { name: 'ticket.png 빼기' }))
    expect(screen.getByLabelText('메시지')).toBeEnabled()
    expect(screen.getByLabelText('메시지')).toHaveValue('보관할 글')
  })
  it('loads direct room URL and links the actual different order identifier', async () => {
    mount(); await ready()
    expect(screen.getByText('대화 2')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '주문 상세' })).toHaveAttribute('href', '/trade/9107')
    expect(chatWorkspace.room).toHaveBeenCalledWith('mock-token', 7781)
    expect(screen.queryByRole('button', { name: '가격제안' })).not.toBeInTheDocument()
  })
  it('거래 정보 바의 링크는 글자가 작아도 44px 높이로 누를 수 있다', async () => {
    mount(); await ready()
    // MOBILE_UI.md — `상세 ›`는 36px, `프로필 ›`·`거래 문제 신고`는 24px 높이였다.
    expect(screen.getByRole('link', { name: '주문 상세' })).toHaveClass('min-h-11')
    expect(screen.getByRole('link', { name: /프로필 ›/ })).toHaveClass('min-h-11')
  })
  it('shows an empty room', async () => {
    vi.mocked(chatWorkspace.messages).mockResolvedValue({ items: [], hasNext: false, nextCursor: null })
    mount(); await ready(); expect(screen.getByText(/첫 메시지를 보내 티켓 전달 방법을 확인해보세요/)).toBeInTheDocument()
  })
  it('adds older cursor pages without duplication or wrong order', async () => {
    vi.mocked(chatWorkspace.messages).mockResolvedValueOnce({ items: [m(3), m(2)], hasNext: true, nextCursor: 'older' }).mockResolvedValueOnce({ items: [m(2), m(1)], hasNext: false, nextCursor: null })
    mount(); await ready(); scrollUpToHistory()
    await waitFor(() => expect(chatWorkspace.messages).toHaveBeenLastCalledWith('mock-token', 7781, { cursor: 'older' }))
    expect(screen.getAllByText('대화 2')).toHaveLength(1)
    expect(screen.getByRole('list', { name: '주문 메시지' }).textContent).toMatch(/대화 1.*대화 2.*대화 3/)
    expect(chatWorkspace.messages).toHaveBeenLastCalledWith('mock-token', 7781, { cursor: 'older' })
  })
  it('preserves messages on cursor failure and retries the same cursor', async () => {
    vi.mocked(chatWorkspace.messages).mockResolvedValueOnce({ items: [m(2)], hasNext: true, nextCursor: 'older' }).mockRejectedValueOnce(new Error('추가 조회 실패')).mockResolvedValueOnce({ items: [m(1)], nextCursor: null, hasNext: false })
    mount(); await ready(); scrollUpToHistory()
    await screen.findByRole('alert')
    expect(screen.getByText('대화 2')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: '다시 불러오기' }))
    expect(await screen.findByText('대화 1')).toBeInTheDocument()
  })
  it('sends text once while pending and confirms only the server response', async () => {
    let resolve!: (value: ChatMessage) => void
    const send = vi.spyOn(chatWorkspace, 'sendText').mockReturnValue(new Promise(r => { resolve = r }))
    mount(); await ready(); fireEvent.change(screen.getByLabelText('메시지'), { target: { value: '전달 부탁드려요' } })
    fireEvent.submit(screen.getByRole('button', { name: '전송' }).closest('form')!)
    fireEvent.submit(screen.getByRole('button', { name: /전송/ }).closest('form')!)
    expect(send).toHaveBeenCalledTimes(1); expect(screen.queryByText('전달 부탁드려요', { selector: 'p' })).not.toBeInTheDocument()
    await act(async () => resolve({ ...m(3), text: '전달 부탁드려요', senderId: 4021 }))
    expect(screen.getByLabelText('메시지')).toHaveValue('')
    expect(screen.getAllByText('전달 부탁드려요')).toHaveLength(1)
  })
  it('keeps the textarea focused and editable while a message is sending so the soft keyboard stays open', async () => {
    let resolve!: (value: ChatMessage) => void
    vi.spyOn(chatWorkspace, 'sendText').mockReturnValue(new Promise(r => { resolve = r }))
    mount(); await ready()
    const box = screen.getByLabelText('메시지')
    expect(box).toHaveAttribute('enterkeyhint', 'send')
    await userEvent.type(box, '키보드 유지')
    await userEvent.click(screen.getByRole('button', { name: '전송' }))
    expect(screen.getByRole('button', { name: '전송 중' })).toBeDisabled()
    expect(box).toBeEnabled(); expect(box).not.toHaveAttribute('readonly'); expect(box).toHaveFocus()
    // 전송 중 입력은 반영하지 않는다 — 응답 뒤 비우는 글과 섞이지 않게.
    fireEvent.change(box, { target: { value: '키보드 유지 더' } }); expect(box).toHaveValue('키보드 유지')
    await act(async () => resolve({ ...m(3), text: '키보드 유지', senderId: 4021 }))
    expect(box).toHaveValue(''); expect(box).toHaveFocus()
  })
  it('rejects whitespace and preserves draft on failure', async () => {
    const send = vi.spyOn(chatWorkspace, 'sendText').mockRejectedValue(new ApiError(0, 'NETWORK_ERROR', '연결 실패'))
    mount(); await ready(); fireEvent.change(screen.getByLabelText('메시지'), { target: { value: '   ' } })
    fireEvent.keyDown(screen.getByLabelText('메시지'), { key: 'Enter' }); expect(send).not.toHaveBeenCalled()
    fireEvent.change(screen.getByLabelText('메시지'), { target: { value: '남겨둘 내용' } })
    fireEvent.keyDown(screen.getByLabelText('메시지'), { key: 'Enter', shiftKey: true }); expect(send).not.toHaveBeenCalled()
    fireEvent.keyDown(screen.getByLabelText('메시지'), { key: 'Enter' })
    await screen.findByRole('alert'); expect(screen.getByLabelText('메시지')).toHaveValue('남겨둘 내용'); expect(send).toHaveBeenCalledTimes(1)
  })
  it('전송이 401이어도 대화가 사라지지 않고 입력도 남는다', async () => {
    // 토큰 만료. client.ts가 갱신을 마치고 "다시 보내 주세요"를 던지는 모양이다.
    const send = vi.spyOn(chatWorkspace, 'sendText')
      .mockRejectedValue(new ApiError(401, 'AUTH_REFRESHED_RETRY_REQUIRED', '로그인 상태를 갱신했습니다. 변경 내용을 확인한 뒤 다시 시도해주세요.'))
    mount(); await ready()
    fireEvent.change(screen.getByLabelText('메시지'), { target: { value: '다시 보낼 내용' } })
    fireEvent.keyDown(screen.getByLabelText('메시지'), { key: 'Enter' })

    await screen.findByText(/다시 시도해주세요/)
    expect(send).toHaveBeenCalledTimes(1)
    // 401을 방 접근 실패로 다루면 여기서 대화가 통째로 사라졌다.
    expect(screen.getByText('대화 2')).toBeInTheDocument()
    expect(screen.getByLabelText('메시지')).toHaveValue('다시 보낼 내용')
    expect(screen.queryByText('채팅방 접근 권한이 없습니다.')).not.toBeInTheDocument()
  })
  it('전송이 403이면 그 방에 있을 수 없으므로 대화를 비운다', async () => {
    vi.spyOn(chatWorkspace, 'sendText')
      .mockRejectedValue(new ApiError(403, 'ROOM_ACCESS_FORBIDDEN', '채팅방 참여자만 접근할 수 있습니다.'))
    mount(); await ready()
    fireEvent.change(screen.getByLabelText('메시지'), { target: { value: '보낼 내용' } })
    fireEvent.keyDown(screen.getByLabelText('메시지'), { key: 'Enter' })

    // 401과 달리 여기서는 비우는 것이 맞다 — 참여자가 아니면 그 대화를 볼 권한도 없다.
    await waitFor(() => expect(screen.queryByText('대화 2')).not.toBeInTheDocument())
  })
  it('deduplicates own REST response and repeated socket events', async () => {
    const message = { ...m(3), senderId: 4021 }
    vi.spyOn(chatWorkspace, 'sendText').mockResolvedValue(message)
    mount(); await ready()
    act(() => { socket.callbacks[0].message(message); socket.callbacks[0].message(message) })
    fireEvent.change(screen.getByLabelText('메시지'), { target: { value: '대화 3' } })
    await userEvent.click(screen.getByRole('button', { name: '전송' }))
    expect(screen.getAllByText('대화 3')).toHaveLength(1)
  })
  it('uploads selected images and shows the acknowledged image', async () => {
    vi.spyOn(chatWorkspace, 'sendImages').mockResolvedValue({ ...m(3), type: 'IMAGE', text: null, images: [{ imageId: 1, imageUrl: '/api/chat-images/1', originalName: 'ticket.png', mimeType: 'image/png', size: 1 }] })
    vi.spyOn(chatWorkspace, 'image').mockResolvedValue(new Blob(['x']))
    const { container } = mount(); await ready()
    fireEvent.change(container.querySelector('input[type=file]')!, { target: { files: [new File(['x'], 'ticket.png', { type: 'image/png' })] } })
    await userEvent.click(screen.getByRole('button', { name: '전송' }))
    expect(chatWorkspace.sendImages).toHaveBeenCalledTimes(1)
    await waitFor(() => expect(screen.getByAltText('ticket.png')).toHaveAttribute('src', 'blob:preview'))
  })
  it('keeps images on upload failure while allowing text sends', async () => {
    vi.spyOn(chatWorkspace, 'sendImages').mockRejectedValue(new ApiError(422, 'IMAGE_TYPE_NOT_ALLOWED', '형식 오류'))
    vi.spyOn(chatWorkspace, 'sendText').mockResolvedValue(m(3))
    const { container } = mount(); await ready()
    fireEvent.change(container.querySelector('input[type=file]')!, { target: { files: [new File(['x'], 'ticket.png', { type: 'image/png' })] } })
    await userEvent.click(screen.getByRole('button', { name: '전송' }))
    expect(screen.getByAltText('ticket.png')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'ticket.png 빼기' }))
    fireEvent.change(screen.getByLabelText('메시지'), { target: { value: '텍스트' } })
    await userEvent.click(screen.getByRole('button', { name: '전송' }))
    expect(chatWorkspace.sendText).toHaveBeenCalledTimes(1)
  })
  describe('scroll position', () => {
    let scrollIntoView: ReturnType<typeof vi.fn>
    beforeEach(() => {
      scrollIntoView = vi.fn()
      Object.defineProperty(Element.prototype, 'scrollIntoView', { configurable: true, writable: true, value: scrollIntoView })
      Object.defineProperty(document.documentElement, 'scrollHeight', { configurable: true, value: 5000 })
    })
    afterEach(() => {
      Object.defineProperty(Element.prototype, 'scrollIntoView', { configurable: true, writable: true, value: () => {} })
      Reflect.deleteProperty(document.documentElement, 'scrollHeight')
      Object.defineProperty(window, 'scrollY', { configurable: true, value: 0 })
    })
    const scrollTo = (y: number) => { Object.defineProperty(window, 'scrollY', { configurable: true, value: y }); fireEvent.scroll(window) }
    const bottomY = () => 5000 - window.innerHeight
    it('opens at the latest message without animation', async () => {
      mount(); await ready()
      await waitFor(() => expect(scrollIntoView).toHaveBeenCalledWith({ block: 'end', behavior: 'auto' }))
      expect(scrollIntoView).toHaveBeenCalledTimes(1)
      // 대화 목록 뒤, 입력창까지 지난 문서 끝 지점으로 내린다.
      const target = scrollIntoView.mock.contexts[0] as Element
      expect(screen.getByLabelText('메시지').compareDocumentPosition(target) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    })
    it('always follows my own sent message even while reading history', async () => {
      vi.spyOn(chatWorkspace, 'sendText').mockResolvedValue({ ...m(3), senderId: 4021, text: '보냈어요' })
      mount(); await ready(); await waitFor(() => expect(scrollIntoView).toHaveBeenCalledTimes(1))
      scrollTo(300)
      fireEvent.change(screen.getByLabelText('메시지'), { target: { value: '보냈어요' } })
      await userEvent.click(screen.getByRole('button', { name: '전송' }))
      await screen.findByText('보냈어요', { selector: 'p' })
      expect(scrollIntoView).toHaveBeenCalledTimes(2)
    })
    it('follows a counterpart message only when near the bottom', async () => {
      mount(); await ready(); await waitFor(() => expect(scrollIntoView).toHaveBeenCalledTimes(1))
      scrollTo(bottomY() - 80)
      act(() => socket.callbacks[0].message(m(3)))
      expect(scrollIntoView).toHaveBeenCalledTimes(2)
      scrollTo(300)
      act(() => socket.callbacks[0].message(m(4)))
      expect(screen.getByText('대화 4')).toBeInTheDocument()
      expect(scrollIntoView).toHaveBeenCalledTimes(2)
    })
    it('shows a new-message pill while reading history and returns to the latest when pressed', async () => {
      mount(); await ready(); await waitFor(() => expect(scrollIntoView).toHaveBeenCalledTimes(1))
      expect(screen.queryByRole('button', { name: /새 메시지/ })).not.toBeInTheDocument()
      scrollTo(300)
      act(() => socket.callbacks[0].message(m(3)))
      expect(scrollIntoView).toHaveBeenCalledTimes(1)
      expect(screen.getByText('거래 상대님의 새 메시지: 대화 3')).toHaveAttribute('aria-live', 'polite')
      // 입력창 위에 붙는다 — 입력창 상자 안에 그린다.
      const pill = screen.getByRole('button', { name: /새 메시지/ })
      expect(screen.getByRole('region', { name: '메시지 작성' })).toContainElement(pill)
      await userEvent.click(pill)
      expect(scrollIntoView).toHaveBeenCalledTimes(2)
      expect(screen.queryByRole('button', { name: /새 메시지/ })).not.toBeInTheDocument()
    })
    it('hides the pill once the reader scrolls back to the bottom', async () => {
      mount(); await ready(); await waitFor(() => expect(scrollIntoView).toHaveBeenCalledTimes(1))
      scrollTo(300)
      act(() => socket.callbacks[0].message(m(3)))
      expect(screen.getByRole('button', { name: /새 메시지/ })).toBeInTheDocument()
      scrollTo(bottomY() - 40)
      expect(screen.queryByRole('button', { name: /새 메시지/ })).not.toBeInTheDocument()
    })
    it('announces a counterpart message but shows no pill when already at the bottom', async () => {
      mount(); await ready(); await waitFor(() => expect(scrollIntoView).toHaveBeenCalledTimes(1))
      scrollTo(bottomY())
      act(() => socket.callbacks[0].message({ ...m(3), type: 'IMAGE', text: null, images: [{ imageId: 1, imageUrl: '/api/chat-images/1', originalName: 'a.png', mimeType: 'image/png', size: 1 }, { imageId: 2, imageUrl: '/api/chat-images/2', originalName: 'b.png', mimeType: 'image/png', size: 1 }] }))
      expect(screen.getByText('거래 상대님의 새 메시지: 사진 2장')).toBeInTheDocument()
      expect(screen.queryByRole('button', { name: /새 메시지/ })).not.toBeInTheDocument()
    })
    it('keeps the history position when older pages load', async () => {
      vi.mocked(chatWorkspace.messages).mockResolvedValueOnce({ items: [m(3), m(2)], hasNext: true, nextCursor: 'older' }).mockResolvedValueOnce({ items: [m(1)], hasNext: false, nextCursor: null })
      mount(); await ready(); await waitFor(() => expect(scrollIntoView).toHaveBeenCalledTimes(1))
      scrollUpToHistory()
      expect(await screen.findByText('대화 1')).toBeInTheDocument()
      expect(scrollIntoView).toHaveBeenCalledTimes(1)
    })
  })
  it('marks only visible latest messages read and suppresses duplicate requests', async () => {
    mount(); await ready()
    expect(chatWorkspace.markRead).not.toHaveBeenCalled()
    await act(async () => observer([{ isIntersecting: true }] as never, {} as never))
    await act(async () => observer([{ isIntersecting: true }] as never, {} as never))
    expect(chatWorkspace.markRead).toHaveBeenCalledTimes(1)
    expect(chatWorkspace.markRead).toHaveBeenCalledWith('mock-token', 7781, 2)
  })
  it('read failure is nonfatal and explicitly retryable', async () => {
    vi.mocked(chatWorkspace.markRead).mockRejectedValueOnce(new Error('읽음 오류'))
    mount(); await ready(); await act(async () => observer([{ isIntersecting: true }] as never, {} as never))
    expect(screen.getByLabelText('메시지')).toBeEnabled()
    await userEvent.click(screen.getByRole('button', { name: '재시도' }))
    expect(chatWorkspace.markRead).toHaveBeenCalledTimes(2)
  })
  it('advances read position when a newer visible message arrives during a pending read', async () => {
    let resolve!: (value: { roomId: number; lastReadMessageId: number; unreadCount: number }) => void
    vi.mocked(chatWorkspace.markRead).mockReturnValueOnce(new Promise(r => { resolve = r }))
    mount(); await ready()
    act(() => observer([{ isIntersecting: true }] as never, {} as never))
    act(() => socket.callbacks[0].message(m(3)))
    act(() => observer([{ isIntersecting: true }] as never, {} as never))
    await act(async () => resolve({ roomId: 7781, lastReadMessageId: 2, unreadCount: 1 }))
    expect(chatWorkspace.markRead).toHaveBeenLastCalledWith('mock-token', 7781, 3)
  })
  it('shows a polite notice while the realtime connection is down', async () => {
    mount(); await ready()
    act(() => socket.callbacks[0].state('disconnected'))
    expect(screen.getByText('연결이 끊겼어요 · 다시 연결하는 중…')).toHaveAttribute('role', 'status')
    expect(screen.getByText('연결이 끊겼어요 · 다시 연결하는 중…')).toHaveAttribute('aria-live', 'polite')
    expect(screen.queryByRole('button', { name: '다시 시도' })).not.toBeInTheDocument()
    act(() => socket.callbacks[0].state('connected'))
    expect(screen.queryByText(/연결이 끊겼어요/)).not.toBeInTheDocument()
  })
  it('allows explicit transport retry after retry exhaustion', async () => {
    mount(); await ready()
    act(() => socket.callbacks[0].state('failed'))
    await userEvent.click(screen.getByRole('button', { name: '다시 시도' }))
    expect(socket.stops[0]).toHaveBeenCalledTimes(1)
    expect(socket.callbacks).toHaveLength(2)
  })
  it('blocks duplicate image sends while upload is pending', async () => {
    let resolve!: (value: ChatMessage) => void
    const send = vi.spyOn(chatWorkspace, 'sendImages').mockReturnValue(new Promise(r => { resolve = r }))
    const { container } = mount(); await ready()
    fireEvent.change(container.querySelector('input[type=file]')!, { target: { files: [new File(['x'], 'ticket.png', { type: 'image/png' })] } })
    fireEvent.click(screen.getByRole('button', { name: '전송' }))
    fireEvent.click(screen.getByRole('button', { name: /전송/ }))
    expect(send).toHaveBeenCalledTimes(1)
    await act(async () => resolve(m(3)))
  })
  it('shows how many photos are being sent until the upload finishes', async () => {
    let resolve!: (value: ChatMessage) => void
    vi.spyOn(chatWorkspace, 'sendImages').mockReturnValue(new Promise(r => { resolve = r }))
    const { container } = mount(); await ready()
    fireEvent.change(container.querySelector('input[type=file]')!, { target: { files: [new File(['x'], 'a.png', { type: 'image/png' }), new File(['y'], 'b.png', { type: 'image/png' })] } })
    await screen.findByAltText('b.png')
    fireEvent.click(screen.getByRole('button', { name: '전송' }))
    expect(await screen.findByText('사진 2장 보내는 중…')).toHaveAttribute('role', 'status')
    await act(async () => resolve({ ...m(3), senderId: 4021, type: 'IMAGE', text: null, images: [] }))
    expect(screen.queryByText(/보내는 중…/)).not.toBeInTheDocument()
  })
  it('restores every missing page after reconnect without losing concurrent events', async () => {
    mount(); await ready()
    vi.mocked(chatWorkspace.messages).mockResolvedValueOnce({ items: [m(3)], hasNext: true, nextCursor: 'gap' }).mockResolvedValueOnce({ items: [m(4)], hasNext: false, nextCursor: null })
    await act(async () => { socket.callbacks[0].state('disconnected'); socket.callbacks[0].connected(); socket.callbacks[0].message(m(4)) })
    await waitFor(() => expect(chatWorkspace.messages).toHaveBeenLastCalledWith('mock-token', 7781, { afterMessageId: 2, cursor: 'gap' }))
    expect(screen.getAllByText('대화 4')).toHaveLength(1); expect(screen.getByText('대화 3')).toBeInTheDocument()
  })
  it('recovery failure retains history and permits manual REST retry', async () => {
    mount(); await ready()
    vi.mocked(chatWorkspace.messages).mockRejectedValueOnce(new Error('복구 실패'))
    await act(async () => socket.callbacks[0].connected())
    expect(screen.getByText('대화 2')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: '다시 불러오기' }))
    await waitFor(() => expect(screen.queryByText('복구 실패')).not.toBeInTheDocument())
  })
  it('disposes old subscription and ignores late old-room events on navigation', async () => {
    mount(); await ready(); const old = socket.callbacks[0]
    await userEvent.click(screen.getByRole('button', { name: '방 변경' })); await waitFor(() => expect(screen.getByRole('link', { name: '주문 상세' })).toHaveAttribute('href', '/trade/9108'))
    expect(socket.stops[0]).toHaveBeenCalledTimes(1)
    act(() => old.message({ ...m(9), text: '이전 방 메시지' }))
    expect(screen.queryByText('이전 방 메시지')).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: '주문 상세' })).toHaveAttribute('href', '/trade/9108')
  })
  it.each([401, 403, 404])('handles room error %i without exposing conversation', async status => {
    vi.mocked(chatWorkspace.room).mockRejectedValue(new ApiError(status, status === 401 ? 'UNAUTHENTICATED' : 'ERROR', '접근 오류'))
    mount(); await screen.findByRole('alert')
    expect(screen.queryByLabelText('메시지')).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: status === 401 ? '다시 로그인' : '채팅 목록으로' })).toBeInTheDocument()
  })
  it('retries initial list network failure', async () => {
    vi.mocked(chatWorkspace.messages).mockRejectedValueOnce(new Error('목록 실패'))
    mount(); await screen.findByRole('alert'); await userEvent.click(screen.getByRole('button', { name: '다시 불러오기' })); await ready()
  })
  it('resolves orderId across room pages, never treats it as roomId', async () => {
    vi.spyOn(chatWorkspace, 'rooms').mockResolvedValueOnce({ items: [], hasNext: true, nextCursor: 'next' }).mockResolvedValueOnce({ items: [{ roomId: 7781, orderId: 9107 } as never], hasNext: false, nextCursor: null })
    expect(await findOrderRoom('token', 9107)).toBe(7781)
    expect(chatWorkspace.rooms).toHaveBeenLastCalledWith('token', 'next')
  })
  it('finds the order room among rooms the user deleted from the list', async () => {
    // 삭제는 거래가 끝난 방을 내 목록에서만 빼는 것이다(OFFER-CHAT-011). 주문 화면의 채팅 버튼은 그 방에도 가야 한다.
    vi.spyOn(chatWorkspace, 'rooms')
      .mockResolvedValueOnce({ items: [], hasNext: false, nextCursor: null })
      .mockResolvedValueOnce({ items: [{ roomId: 7790, orderId: 9200 } as never], hasNext: false, nextCursor: null })
    expect(await findOrderRoom('token', 9200)).toBe(7790)
    expect(chatWorkspace.rooms).toHaveBeenLastCalledWith('token', undefined, true)
  })
  it('reports missing order room without creating one', async () => {
    vi.spyOn(chatWorkspace, 'rooms').mockResolvedValue({ items: [], hasNext: false, nextCursor: null })
    await expect(findOrderRoom('token', 123)).rejects.toMatchObject({ status: 404 })
  })
  it('shows authorized room list and uses room identifiers in links', async () => {
    mount('/chat')
    const link = await screen.findByRole('link', { name: /티켓요정/ })
    expect(link).toHaveAttribute('href', '/chat/7781')
  })
  it('filters rooms by seller, buyer, and unread state', async () => {
    vi.spyOn(chatWorkspace, 'rooms').mockResolvedValue({
      items: [
        { ...roomItem(true), roomId: 7781, myRole: 'BUYER', unreadCount: 0, performanceTitle: '구매 채팅' },
        { ...roomItem(true), roomId: 7782, myRole: 'SELLER', unreadCount: 3, performanceTitle: '판매 채팅' },
      ],
      hasNext: false,
      nextCursor: null,
    })
    mount('/chat')
    await screen.findByRole('link', { name: /구매 채팅/ })

    await userEvent.click(screen.getByRole('tab', { name: '판매' }))
    expect(screen.getByRole('link', { name: /판매 채팅/ })).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /구매 채팅/ })).not.toBeInTheDocument()

    await userEvent.click(screen.getByRole('tab', { name: '구매' }))
    expect(screen.getByRole('link', { name: /구매 채팅/ })).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /판매 채팅/ })).not.toBeInTheDocument()

    await userEvent.click(screen.getByRole('tab', { name: '안읽음' }))
    expect(screen.getByRole('link', { name: /판매 채팅/ })).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /구매 채팅/ })).not.toBeInTheDocument()
  })
  it('안읽음 필터는 걸러서 빈 페이지를 건너 다음 페이지의 안 읽은 방을 보여 준다', async () => {
    const rooms = vi.spyOn(chatWorkspace, 'rooms').mockImplementation(async (_token, cursor) => cursor === 'p2'
      ? { items: [{ ...roomItem(true), roomId: 7782, unreadCount: 2, performanceTitle: '뒤 페이지 채팅' }], hasNext: false, nextCursor: null }
      : { items: [{ ...roomItem(true), roomId: 7781, unreadCount: 0, performanceTitle: '읽은 채팅' }], hasNext: true, nextCursor: 'p2' })
    mount('/chat')
    await screen.findByRole('link', { name: /읽은 채팅/ })
    await userEvent.click(screen.getByRole('tab', { name: '안읽음' }))
    expect(await screen.findByRole('link', { name: /뒤 페이지 채팅/ })).toBeInTheDocument()
    expect(rooms).toHaveBeenLastCalledWith(expect.any(String), 'p2')
    expect(screen.queryByText('선택한 채팅방이 없어요.')).not.toBeInTheDocument()
    // 건너뛴 첫 페이지로는 돌아가지 않는다 — 돌아가면 또 건너뛰어 제자리다.
    expect(screen.queryByRole('navigation', { name: '채팅방 페이지' })).not.toBeInTheDocument()
  })
  it('안읽음 필터에서 남은 페이지 어디에도 안 읽은 방이 없으면 그때 빈 안내를 띄운다', async () => {
    vi.spyOn(chatWorkspace, 'rooms').mockImplementation(async (_token, cursor) => cursor === 'p2'
      ? { items: [{ ...roomItem(true), roomId: 7782, performanceTitle: '둘째 채팅' }], hasNext: false, nextCursor: null }
      : { items: [{ ...roomItem(true), performanceTitle: '첫째 채팅' }], hasNext: true, nextCursor: 'p2' })
    mount('/chat')
    await screen.findByRole('link', { name: /첫째 채팅/ })
    await userEvent.click(screen.getByRole('tab', { name: '안읽음' }))
    expect(await screen.findByText('선택한 채팅방이 없어요.')).toBeInTheDocument()
  })
  it('다음 페이지로 넘긴 뒤 안읽음 필터가 빈 페이지를 건너도 이전 페이지는 보이던 페이지로 돌아간다', async () => {
    const pagesByCursor: Record<string, { items: ChatRoomItem[]; hasNext: boolean; nextCursor: string | null }> = {
      '': { items: [{ ...roomItem(true), roomId: 1, unreadCount: 1, performanceTitle: '첫 페이지 안읽음' }], hasNext: true, nextCursor: 'p2' },
      p2: { items: [{ ...roomItem(true), roomId: 2, performanceTitle: '읽음' }], hasNext: true, nextCursor: 'p3' },
      p3: { items: [{ ...roomItem(true), roomId: 3, unreadCount: 4, performanceTitle: '셋째 페이지 안읽음' }], hasNext: false, nextCursor: null },
    }
    vi.spyOn(chatWorkspace, 'rooms').mockImplementation(async (_token, cursor) => pagesByCursor[cursor ?? ''])
    mount('/chat')
    await userEvent.click(await screen.findByRole('tab', { name: '안읽음' }))
    await screen.findByRole('link', { name: /첫 페이지 안읽음/ })
    await userEvent.click(screen.getByRole('button', { name: '다음 페이지' }))
    expect(await screen.findByRole('link', { name: /셋째 페이지 안읽음/ })).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: '이전 페이지' }))
    expect(await screen.findByRole('link', { name: /첫 페이지 안읽음/ })).toBeInTheDocument()
  })
  it('centers the empty room guidance without inactive pagination', async () => {
    vi.spyOn(chatWorkspace, 'rooms').mockResolvedValue({ items: [], hasNext: false, nextCursor: null })
    mount('/chat')
    expect(await screen.findByText(/결제가 완료되면 거래 채팅이 여기에 표시돼요/)).toBeInTheDocument()
    expect(screen.queryByRole('navigation', { name: '채팅방 페이지' })).not.toBeInTheDocument()
  })
  it('deletes a closed room from the list after confirming', async () => {
    vi.spyOn(chatWorkspace, 'rooms')
      .mockResolvedValueOnce({ items: [roomItem(true)], hasNext: false, nextCursor: null })
      .mockResolvedValueOnce({ items: [], hasNext: false, nextCursor: null })
    const hide = vi.spyOn(chatWorkspace, 'hideRoom').mockResolvedValue()
    mount('/chat')
    await userEvent.click(await screen.findByRole('button', { name: /채팅방 삭제/ }))
    expect(screen.getByText(/거래 기록은 분쟁 대응을 위해 30일 동안 안전하게 보관됩니다/)).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: '삭제' }))
    expect(hide).toHaveBeenCalledWith('mock-token', 7781)
    expect(await screen.findByText('채팅방을 목록에서 숨겼습니다.')).toBeInTheDocument()
    expect(screen.queryByRole('tab', { name: '숨김' })).not.toBeInTheDocument()
  })
  it('does not expose deletion for a room that is still in progress', async () => {
    vi.spyOn(chatWorkspace, 'rooms').mockResolvedValue({ items: [roomItem(false)], hasNext: false, nextCursor: null })
    mount('/chat')
    await screen.findByRole('link', { name: /판매자/ })
    expect(screen.queryByRole('button', { name: /채팅방 삭제/ })).not.toBeInTheDocument()
  })
  it('links an order detail to its resolved chat room', async () => {
    mount('/trade/9107')
    await userEvent.click(await screen.findByRole('button', { name: '주문 채팅으로' }))
    await ready(); expect(chatWorkspace.room).toHaveBeenLastCalledWith('mock-token', 7781)
  })
  it('방에 들어오면 이 방의 기기 알림만 닫고 푸시 켜기를 한 번 권한다', async () => {
    window.localStorage.removeItem('ketit.push-prompt-dismissed')
    const mine = { data: { path: '/chat/7781' }, close: vi.fn() }
    const other = { data: { path: '/chat/7782' }, close: vi.fn() }
    const getNotifications = vi.fn().mockResolvedValue([mine, other])
    Object.defineProperty(navigator, 'serviceWorker', { configurable: true, value: Object.assign(new EventTarget(), { getRegistration: vi.fn().mockResolvedValue({ getNotifications }) }) })
    try {
      mount(); await ready()
      await waitFor(() => expect(mine.close).toHaveBeenCalled())
      expect(other.close).not.toHaveBeenCalled()
      expect(await screen.findByRole('region', { name: '이 기기로 알림 받기' })).toBeInTheDocument()
    } finally {
      delete (navigator as { serviceWorker?: unknown }).serviceWorker
    }
  })
})
