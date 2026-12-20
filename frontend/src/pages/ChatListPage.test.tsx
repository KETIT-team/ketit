import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { ApiError } from '../api/client'
import type { ChatRoomItem } from '../api/chat'
import { chatWorkspace } from '../features/chat/workspace'
import ChatListPage from './ChatListPage'

vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ token: 'access-token' }) }))

const room = {
  roomId: 41, orderId: 9107, myRole: 'BUYER', counterpartNickname: '판매자', counterpartImageUrl: null,
  performanceTitle: '겨울 콘서트', listingTitleSummary: '겨울 콘서트 R석', unreadCount: 0, canHide: true,
  lastMessage: { preview: '안녕하세요', createdAt: '2026-12-20T10:00:00+09:00' },
} as unknown as ChatRoomItem

beforeEach(() => {
  vi.spyOn(chatWorkspace, 'rooms').mockResolvedValue({ items: [room], nextCursor: null, hasNext: false })
})
afterEach(() => vi.restoreAllMocks())

async function openDeleteSheet(user: ReturnType<typeof userEvent.setup>) {
  render(<MemoryRouter><ChatListPage /></MemoryRouter>)
  await user.click(await screen.findByRole('button', { name: '겨울 콘서트 R석 채팅방 삭제' }))
  return screen.getByRole('dialog', { name: '채팅방을 삭제할까요?' })
}

it('진행 중 거래라 숨길 수 없으면 시트를 닫고 화면에 이유를 보인다', async () => {
  // 전에는 시트가 열린 채 이유가 시트 뒤에 그려져 삭제 버튼이 아무 반응이 없는 것처럼 보였다.
  vi.spyOn(chatWorkspace, 'hideRoom').mockRejectedValue(new ApiError(409, 'ORDER_IN_PROGRESS', 'in progress'))
  const user = userEvent.setup()
  const dialog = await openDeleteSheet(user)
  await user.click(within(dialog).getByRole('button', { name: '삭제' }))

  expect(await screen.findByRole('alert')).toHaveTextContent('진행 중인 거래의 채팅방은 숨길 수 없습니다')
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
})

it('숨기기가 일시적으로 실패하면 시트 안에 이유를 보이고 다시 누르게 한다', async () => {
  const hide = vi.spyOn(chatWorkspace, 'hideRoom').mockRejectedValueOnce(new ApiError(503, 'SERVICE_UNAVAILABLE', 'down'))
  const user = userEvent.setup()
  const dialog = await openDeleteSheet(user)
  await user.click(within(dialog).getByRole('button', { name: '삭제' }))

  expect(await within(dialog).findByRole('alert')).toHaveTextContent('채팅방을 숨기지 못했습니다')
  await user.click(within(dialog).getByRole('button', { name: '삭제' }))
  expect(hide).toHaveBeenCalledTimes(2)
})
