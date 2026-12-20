import { useCallback, useState } from 'react'
import { Link } from 'react-router'
import { useAuth } from '../auth/AuthProvider'
import { ApiError } from '../api/client'
import { chatWorkspace } from '../features/chat/workspace'
import { ChatError } from '../features/chat/ChatFeedback'
import { useProfileResource } from '../features/profile/useProfileResource'
import Avatar from '../features/profile/Avatar'
import { LoadingState } from '../features/common/AsyncState'
import Button from '../features/common/Button'
import Modal from '../features/common/Modal'
import SwipeActionRow from '../features/common/SwipeActionRow'
import { chatListAt } from '../features/common/datetime'
import { useCursorPages, useSkipEmptyPage } from '../features/common/useCursorPages'
import type { ChatRoomItem } from '../api/chat'

type RoomFilter = 'all' | 'seller' | 'buyer' | 'unread'

const roomFilters: { value: RoomFilter; label: string }[] = [
  { value: 'all', label: '전체' },
  { value: 'seller', label: '판매' },
  { value: 'buyer', label: '구매' },
  { value: 'unread', label: '안읽음' },
]

export default function ChatListPage() {
  const { token } = useAuth()
  return <Rooms key={token} token={token} />
}
function Rooms({ token }: { token: string | null }) {
  const pages = useCursorPages()
  const [pendingRoom, setPendingRoom] = useState<ChatRoomItem | null>(null)
  const [busyId, setBusyId] = useState<number | null>(null)
  const [mutationError, setMutationError] = useState('')
  /** 시트 안에 보이는 오류. 다시 눌러 볼 수 있는 실패만 여기 둔다. */
  const [sheetError, setSheetError] = useState('')
  const [notice, setNotice] = useState('')
  const [filter, setFilter] = useState<RoomFilter>('all')
  const { cursor, seen } = pages
  // 필터는 요청에 실리지 않는다(아래에서 화면이 거른다). 탭을 바꾸면 key가 바뀌어 다시 조회된다.
  const request = useCallback(async () => {
    if (!token) throw new ApiError(401, 'UNAUTHENTICATED', '로그인이 필요합니다.')
    const page = await chatWorkspace.rooms(token, cursor)
    if (page.hasNext && (!page.nextCursor || seen(page.nextCursor))) throw new Error('채팅방 페이지 정보를 확인할 수 없습니다.')
    return page
  }, [token, cursor, seen])
  const { data, loading, error, reload } = useProfileResource(`${token}:${filter}:${cursor}`, request)
  const filteredRooms = data?.items.filter((room) => {
    if (filter === 'seller') return room.myRole === 'SELLER'
    if (filter === 'buyer') return room.myRole === 'BUYER'
    if (filter === 'unread') return room.unreadCount > 0
    return true
  }) ?? []
  // `GET /api/chat-rooms`에는 안읽음 필터가 없다. 걸러서 빈 페이지 뒤에 다음 페이지가 있으면 이어서 본다.
  const skipping = useSkipEmptyPage(data, filteredRooms.length, pages.skip)

  function closeSheet() {
    if (busyId !== null) return
    setPendingRoom(null)
    setSheetError('')
  }

  async function hideRoom() {
    if (!token || !pendingRoom) return
    const roomId = pendingRoom.roomId
    setBusyId(roomId); setMutationError(''); setSheetError('')
    try {
      await chatWorkspace.hideRoom(token, roomId)
      setPendingRoom(null)
      setNotice('채팅방을 목록에서 숨겼습니다.')
      await reload()
    } catch (cause) {
      // 진행 중 거래는 다시 눌러도 같은 답이다 — 시트를 닫고 화면에 이유를 둔다. 그 밖은 시트 안에
      // 남겨 그 자리에서 다시 누르게 한다. 전에는 시트가 열린 채 이유가 시트 뒤에 그려졌다.
      if (cause instanceof ApiError && cause.code === 'ORDER_IN_PROGRESS') {
        setPendingRoom(null)
        setMutationError('현재 진행 중인 거래의 채팅방은 숨길 수 없습니다.')
      } else setSheetError('채팅방을 숨기지 못했습니다. 잠시 후 다시 시도해주세요.')
    } finally { setBusyId(null) }
  }

  return <div className="grid w-full gap-4"><h1 className="sr-only">주문 채팅</h1>
    <div role="tablist" aria-label="채팅방 분류" className="grid grid-cols-5 border-b border-line">
      {roomFilters.map((option) => {
        const selected = filter === option.value
        return <button key={option.value} type="button" role="tab" aria-selected={selected} onClick={() => { pages.reset(); setNotice(''); setFilter(option.value) }} className={`min-h-11 border-b-2 px-1 text-sm font-bold transition-colors ${selected ? 'border-green-deep text-brand-green' : 'border-transparent text-ink-secondary hover:text-ink'}`}>{option.label}</button>
      })}
    </div>
    {(loading || skipping) && <LoadingState />}{!!error && <ChatError error={error} retry={() => { pages.reset(); void reload() }} />}
    {notice && <p role="status" className="rounded-md bg-green-soft px-3 py-2 text-sm font-semibold text-brand-green">{notice}</p>}
    {mutationError && <p role="alert" className="rounded-md bg-red-50 px-3 py-2 text-sm font-semibold text-red-800">{mutationError}</p>}
    {data && !skipping && !filteredRooms.length && <div className="grid min-h-[calc(100dvh-17rem)] place-items-center px-6 text-center md:min-h-[45dvh]">
      <p className="inline-flex items-center gap-1.5 text-sm font-normal text-ink-secondary">{filter === 'all' ? '결제가 완료되면 거래 채팅이 여기에 표시돼요.' : '선택한 채팅방이 없어요.'}<svg aria-hidden="true" viewBox="0 0 24 24" className="size-4 shrink-0 text-brand-green" fill="currentColor"><path d="M12 1.5c.9 6.1 4.4 9.6 10.5 10.5-6.1.9-9.6 4.4-10.5 10.5C11.1 16.4 7.6 12.9 1.5 12 7.6 11.1 11.1 7.6 12 1.5Z" /></svg></p>
    </div>}
    {!!filteredRooms.length && <ul className="-mx-4 divide-y divide-line-subtle border-y border-line bg-surface md:mx-0 md:overflow-hidden md:rounded-md md:border">{filteredRooms.map(room => {
      const card = <Link to={`/chat/${room.roomId}`} className="grid min-h-[4.75rem] grid-cols-[2.875rem_minmax(0,1fr)_auto] items-center gap-x-3 bg-surface px-4 py-3.5 transition-colors hover:bg-soft md:px-5">
      <span className="row-span-2 self-start"><Avatar nickname={room.counterpartNickname} imageUrl={room.counterpartImageUrl} size="sm" /></span>
      <span className="flex min-w-0 items-baseline gap-1.5"><strong className="shrink-0 text-[13px] font-extrabold text-ink">{room.counterpartNickname}</strong><span className="truncate text-[13px] text-ink-secondary">· {room.performanceTitle}</span></span>
      <span className="self-start pt-0.5 text-[11px] text-ink-secondary">{room.lastMessage ? chatListAt(room.lastMessage.createdAt) : ''}</span>
      <span className="col-start-2 mt-1 flex min-w-0 items-center gap-2"><span className="min-w-0 truncate text-xs text-ink-secondary">{room.lastMessage?.preview ?? '대화를 시작해 전달 방법을 확인하세요.'}</span></span>
      {room.unreadCount > 0 && <span aria-label={`읽지 않은 메시지 ${room.unreadCount}건`} className="col-start-3 row-start-2 mt-1 grid min-w-5 place-items-center justify-self-end rounded-pill bg-green-deep px-1.5 text-[11px] font-bold text-white">{room.unreadCount > 99 ? '99+' : room.unreadCount}</span>}
      </Link>
      return <li key={room.roomId}>{room.canHide ? <SwipeActionRow rounded="rounded-none" actionLabel="삭제" accessibleLabel={`${room.listingTitleSummary} 채팅방 삭제`} disabled={busyId === room.roomId} onAction={() => { setMutationError(''); setPendingRoom(room) }}>{card}</SwipeActionRow> : card}</li>
    })}</ul>}
    {data && !skipping && (pages.canGoBack || data.hasNext) && <nav aria-label="채팅방 페이지" className="flex flex-wrap gap-3"><Button variant="secondary" disabled={loading || !pages.canGoBack} onClick={pages.previous}>이전 페이지</Button><Button variant="secondary" disabled={loading || !data.hasNext} onClick={() => { if (data.nextCursor) pages.next(data.nextCursor) }}>다음 페이지</Button></nav>}
    <Modal open={pendingRoom !== null} onClose={closeSheet} title="채팅방을 삭제할까요?" placement="bottom">
      <p className="text-sm leading-6 text-ink-secondary">내 채팅 목록에서 삭제됩니다. 거래 기록은 분쟁 대응을 위해 30일 동안 안전하게 보관됩니다.</p>
      {sheetError && <p role="alert" className="mt-4 rounded-md bg-red-50 px-3 py-2 text-sm font-semibold text-red-800">{sheetError}</p>}
      <div className="mt-5 grid grid-cols-2 gap-2">
        <Button variant="secondary" disabled={busyId !== null} onClick={closeSheet}>취소</Button>
        <Button variant="danger" busy={busyId !== null} onClick={() => void hideRoom()}>삭제</Button>
      </div>
    </Modal>
  </div>
}
