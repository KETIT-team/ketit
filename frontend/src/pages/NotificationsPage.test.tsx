import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { accountApi } from '../api/account'
import { createNotificationInboxPreview, notificationInboxWorkspace } from '../features/notifications/workspace'
import NotificationsPage from './NotificationsPage'

const unread = { id: 9021, type: 'PURCHASE_DONE', refId: 9107, title: '결제가 완료되었습니다', body: '주문 상세에서 확인해 주세요.', readAt: null, createdAt: '2026-09-03T18:10:31+09:00' }
const read = { id: 8804, type: 'SETTLEMENT_PAID', refId: 9088, title: '정산이 완료되었습니다', body: '정산 이체가 완료되었습니다.', readAt: '2026-09-03T09:14:02+09:00', createdAt: '2026-09-03T08:41:18+09:00' }
const chat = { id: 9040, type: 'CHAT_MESSAGE_RECEIVED', refId: 7783, title: '판매자님의 새 메시지', body: '티켓 전달 장소를 확인해 주세요.', readAt: null, createdAt: '2026-09-03T18:11:31+09:00' }

// 테스트는 목업 모드라 알림함이 미리보기를 본다. 여기서는 요청 모양을 확인하려고 실제 클라이언트로 되돌린다.
beforeEach(() => {
  const { notifications, readNotification, readAllNotifications, deleteNotification, deleteReadNotifications } = accountApi
  Object.assign(notificationInboxWorkspace, { notifications, readNotification, readAllNotifications, deleteNotification, deleteReadNotifications })
})
afterEach(() => vi.unstubAllGlobals())

function Where() {
  const location = useLocation()
  return <p data-testid="where">{location.pathname + location.search}</p>
}

function renderWithRoutes() {
  render(<MemoryRouter initialEntries={['/notifications']}><Routes><Route path="/notifications" element={<NotificationsPage />} /><Route path="*" element={<Where />} /></Routes></MemoryRouter>)
}

describe('NotificationsPage', () => {
  it('조회 실패를 빈 목록으로 표시하지 않고 재시도 성공 후에만 표시한다', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(new Response('{}', { status: 500 })).mockResolvedValue(new Response(JSON.stringify({ items: [], nextCursor: null, hasNext: false, unreadCount: 0 }))))
    const user = userEvent.setup()
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)
    await screen.findByRole('alert')
    expect(screen.queryByText('받은 알림이 없습니다')).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '다시 불러오기' }))
    expect(await screen.findByText('받은 알림이 없습니다')).toBeInTheDocument()
  })
  it('최신 알림과 전체 안 읽은 수를 표시하고 카드가 그 주문으로 이어진다', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ items: [unread, read], nextCursor: null, hasNext: false, unreadCount: 1 }))))
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)

    expect(await screen.findByText('안 읽은 알림 1개')).toBeInTheDocument()
    const first = screen.getAllByRole('listitem')[0]
    expect(within(first).getByText('결제가 완료되었습니다')).toBeInTheDocument()
    expect(within(first).getByLabelText('안 읽음')).toBeInTheDocument()
    expect(within(first).getByRole('link', { name: /결제가 완료되었습니다/ })).toHaveAttribute('href', '/trade/9107')
    expect(within(first).queryByRole('button', { name: '읽음 처리' })).not.toBeInTheDocument()
  })

  it('링크가 있는 알림은 카드 전체가 링크이고 누르면 읽음 처리 후 이동한다', async () => {
    const requests: { url: string; init?: RequestInit }[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.includes('/api/notifications/9021/read')) return new Response(JSON.stringify({ id: 9021, readAt: '2026-09-03T18:12:00+09:00', unreadCount: 0 }))
      return new Response(JSON.stringify({ items: [unread, read], nextCursor: null, hasNext: false, unreadCount: 1 }))
    }))
    const user = userEvent.setup()
    renderWithRoutes()

    const first = (await screen.findAllByRole('listitem'))[0]
    const link = within(first).getByRole('link')
    // 삭제 버튼은 링크 안이 아니라 옆에 있다 — <a> 안 <button>은 잘못된 HTML이다.
    expect(within(link).queryByRole('button')).not.toBeInTheDocument()
    expect(within(first).getByRole('button', { name: '알림 삭제' })).toBeInTheDocument()

    await user.click(within(first).getByText('주문 상세에서 확인해 주세요.'))
    expect(await screen.findByTestId('where')).toHaveTextContent('/trade/9107')
    await waitFor(() => expect(requests.some(({ url, init }) => url.includes('/api/notifications/9021/read') && init?.method === 'POST')).toBe(true))
  })

  it('서버가 준 경로가 있으면 그리로 보낸다 — 가격제안 도착은 그 매물의 제안 화면이다', async () => {
    const at = '2026-09-03T18:10:31+09:00'
    const items = [
      { id: 1, type: 'OFFER_RECEIVED', refId: 512, path: '/tickets/77/offers', title: '새 가격제안이 도착했습니다', body: 'b', readAt: null, createdAt: at },
      // 추측 매핑과 다른 경로를 주면 서버 값을 따른다.
      { id: 2, type: 'PURCHASE_DONE', refId: 9107, path: '/trade/9999', title: '결제 완료', body: 'b', readAt: null, createdAt: at },
      // 경로가 없는 옛 알림은 기존 매핑으로 물러난다.
      { id: 3, type: 'SALE_DONE', refId: 9108, path: null, title: '판매 완료', body: 'b', readAt: null, createdAt: at },
      // 앱 밖 주소는 받지 않고 기존 매핑으로 물러난다.
      { id: 4, type: 'ORDER_CONFIRMED', refId: 9109, path: '//evil.example/x', title: '구매 확정', body: 'b', readAt: null, createdAt: at },
    ]
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ items, nextCursor: null, hasNext: false, unreadCount: 4 }))))
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)

    const hrefs = (await screen.findAllByRole('listitem')).map((item) => within(item).getByRole('link').getAttribute('href'))
    expect(hrefs).toEqual(['/tickets/77/offers', '/trade/9999', '/trade/9108', '/trade/9109'])
  })

  it('갈 곳이 없는 알림은 카드를 누르면 읽음 처리만 한다', async () => {
    const offer = { id: 9060, type: 'OFFER_RECEIVED', refId: 512, title: '새 가격제안이 도착했습니다', body: '150,000원 제안이 들어왔습니다.', readAt: null, createdAt: '2026-09-03T18:10:31+09:00' }
    const requests: { url: string; init?: RequestInit }[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.includes('/api/notifications/9060/read')) return new Response(JSON.stringify({ id: 9060, readAt: '2026-09-03T18:12:00+09:00', unreadCount: 0 }))
      return new Response(JSON.stringify({ items: [offer], nextCursor: null, hasNext: false, unreadCount: 1 }))
    }))
    const user = userEvent.setup()
    renderWithRoutes()

    const item = (await screen.findAllByRole('listitem'))[0]
    expect(within(item).queryByRole('link')).not.toBeInTheDocument()
    await user.click(within(item).getByRole('button', { name: /새 가격제안이 도착했습니다/ }))
    await waitFor(() => expect(requests.some(({ url, init }) => url.includes('/api/notifications/9060/read') && init?.method === 'POST')).toBe(true))
    expect(await screen.findByText('안 읽은 알림 0개')).toBeInTheDocument()
    expect(within(item).queryByLabelText('안 읽음')).not.toBeInTheDocument()
    // 읽은 뒤에는 누를 것이 없다 — 남는 버튼은 삭제뿐이다.
    expect(within(item).getAllByRole('button').map((button) => button.getAttribute('aria-label'))).toEqual(['알림 삭제'])
    expect(screen.queryByTestId('where')).not.toBeInTheDocument()
  })

  it('백엔드가 푸시에 싣는 경로와 같은 곳으로 보낸다', async () => {
    const at = '2026-09-03T18:10:31+09:00'
    const items = [
      { id: 1, type: 'ORDER_TICKET_RECEIVED', refId: 9107, title: '수령 확인', body: 'b', readAt: null, createdAt: at },
      { id: 2, type: 'PURCHASE_ABANDONED', refId: 301, title: '결제 중단', body: 'b', readAt: null, createdAt: at },
      { id: 3, type: 'PURCHASE_REVIEW_REQUIRED', refId: 302, title: '결제 확인 중', body: 'b', readAt: null, createdAt: at },
      { id: 4, type: 'OFFER_ACCEPTED', refId: 77, title: '제안 수락', body: 'b', readAt: null, createdAt: at },
      { id: 5, type: 'OFFER_REJECTED', refId: 78, title: '제안 거절', body: 'b', readAt: null, createdAt: at },
      { id: 6, type: 'LINKED_ACCOUNT_VERIFIED', refId: 12, title: '계좌 인증', body: 'b', readAt: null, createdAt: at },
      // refId는 주문이지만 할 일은 주문이 아니라 정산 계좌를 다시 연결하는 것이다.
      { id: 7, type: 'SETTLEMENT_FAILED', refId: 9107, title: '정산금을 보내지 못했습니다', body: 'b', readAt: null, createdAt: at },
      // 수동 결제의 보상 취소. 에이전트가 없어 refId는 매물이다.
      { id: 8, type: 'PURCHASE_COMPENSATED', refId: 303, title: '결제가 취소되어 환불 처리 중입니다', body: 'b', readAt: null, createdAt: at },
    ]
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ items, nextCursor: null, hasNext: false, unreadCount: 8 }))))
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)

    const hrefs = (await screen.findAllByRole('listitem')).map((item) => within(item).getByRole('link').getAttribute('href'))
    expect(hrefs).toEqual(['/trade/9107', '/tickets/301', '/tickets/302', '/my/purchases?tab=offers', '/my/purchases?tab=offers', '/my', '/my/accounts', '/tickets/303'])
  })

  it('판매 알림도 그 주문 상세로 이어진다', async () => {
    const sale = { id: 9030, type: 'SALE_DONE', refId: 9107, title: '티켓이 판매되었습니다', body: '매물이 200000원에 판매되었습니다.', readAt: null, createdAt: '2026-09-03T18:10:31+09:00' }
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ items: [sale], nextCursor: null, hasNext: false, unreadCount: 1 }))))
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)

    const item = (await screen.findAllByRole('listitem'))[0]
    expect(within(item).getByRole('link', { name: /티켓이 판매되었습니다/ })).toHaveAttribute('href', '/trade/9107')
  })

  it('분쟁 알림은 refId(분쟁 번호)로 분쟁 상세에 이어진다', async () => {
    // 전에는 분쟁 알림에 링크가 없었고, 푸시 경로(/trade/{주문}/dispute)는 이미 분쟁 중인
    // 주문이라 "문제 신고를 접수할 수 없어요"를 보여 줬다. 판매자에게는 분쟁 목록도 없다.
    const opened = { id: 9050, type: 'DISPUTE_OPENED', refId: 88, title: '분쟁이 접수되었습니다', body: '관리자가 검토합니다.', readAt: null, createdAt: '2026-09-03T18:10:31+09:00' }
    const resolved = { id: 9051, type: 'DISPUTE_RESOLVED', refId: 88, title: '분쟁 판정이 나왔습니다', body: '판정 결과를 확인해 주세요.', readAt: null, createdAt: '2026-09-03T18:12:31+09:00' }
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ items: [resolved, opened], nextCursor: null, hasNext: false, unreadCount: 2 }))))
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)

    const items = await screen.findAllByRole('listitem')
    expect(items).toHaveLength(2)
    for (const item of items) expect(within(item).getByRole('link')).toHaveAttribute('href', '/disputes/88')
  })

  it('거래와 채팅 알림을 구분하고 채팅 알림은 해당 대화방으로 이어진다', async () => {
    const urls: string[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input); urls.push(url)
      const items = url.includes('category=CHAT') ? [chat] : [unread, chat]
      return new Response(JSON.stringify({ items, nextCursor: null, hasNext: false, unreadCount: 2, unreadTransactionCount: 1, unreadChatCount: 1 }))
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)

    expect(await screen.findByRole('button', { name: '거래 1' })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '채팅 1' }))
    await waitFor(() => expect(urls.some((url) => url.includes('category=CHAT'))).toBe(true))
    const item = screen.getByText('판매자님의 새 메시지').closest('li')!
    expect(within(item).getByRole('link', { name: /판매자님의 새 메시지/ })).toHaveAttribute('href', '/chat/7783')
  })

  it('안 읽음 필터와 커서를 조회 요청에 반영한다', async () => {
    const urls: string[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input); urls.push(url)
      if (url.includes('cursor=next')) return new Response(JSON.stringify({ items: [read], nextCursor: null, hasNext: false, unreadCount: 1 }))
      return new Response(JSON.stringify({ items: [unread], nextCursor: 'next', hasNext: true, unreadCount: 1 }))
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)
    await screen.findByText('결제가 완료되었습니다')

    await user.click(screen.getByRole('button', { name: '안 읽음만' }))
    await waitFor(() => expect(urls.some((url) => url.includes('unreadOnly=true'))).toBe(true))
    await user.click(screen.getByRole('button', { name: '알림 더 보기' }))
    await waitFor(() => expect(urls.some((url) => url.includes('cursor=next'))).toBe(true))
    expect(screen.getByText('정산이 완료되었습니다')).toBeInTheDocument()
  })

  it('모든 알림을 읽음 처리하고 선택한 알림을 확인 후 삭제한다', async () => {
    const requests: { url: string; method?: string }[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, method: init?.method })
      if (url.endsWith('/api/notifications/read-all')) return new Response(JSON.stringify({ unreadCount: 0 }))
      if (url.endsWith('/api/notifications/8804') && init?.method === 'DELETE') return new Response(JSON.stringify({ unreadCount: 0 }))
      return new Response(JSON.stringify({ items: [unread, read], nextCursor: null, hasNext: false, unreadCount: 1 }))
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)

    await screen.findByText('안 읽은 알림 1개')
    await user.click(screen.getByRole('button', { name: '모두 읽음' }))
    expect(await screen.findByText('안 읽은 알림 0개')).toBeInTheDocument()
    expect(requests).toContainEqual(expect.objectContaining({ url: expect.stringContaining('/api/notifications/read-all'), method: 'POST' }))

    const settlement = screen.getByText('정산이 완료되었습니다').closest('li')!
    await user.click(within(settlement).getByRole('button', { name: '알림 삭제' }))
    expect(screen.getByRole('heading', { name: '알림을 삭제할까요?' })).toBeInTheDocument()
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: '삭제' }))
    await waitFor(() => expect(screen.queryByText('정산이 완료되었습니다')).not.toBeInTheDocument())
    expect(requests).toContainEqual(expect.objectContaining({ url: expect.stringContaining('/api/notifications/8804'), method: 'DELETE' }))
  })

  it('읽은 알림 삭제는 읽은 알림이 있을 때만 보이고, 확인하면 요청한 뒤 목록을 다시 불러온다', async () => {
    const requests: { url: string; method?: string }[] = []
    let deleted = false
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, method: init?.method })
      if (url.endsWith('/api/notifications/delete-read')) { deleted = true; return new Response(JSON.stringify({ deletedCount: 1, unreadCount: 1 })) }
      if (url.includes('unreadOnly=true')) return new Response(JSON.stringify({ items: [unread], nextCursor: null, hasNext: false, unreadCount: 1 }))
      return new Response(JSON.stringify({ items: deleted ? [unread] : [unread, read], nextCursor: null, hasNext: false, unreadCount: 1 }))
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)

    await screen.findByText('정산이 완료되었습니다')
    // 안 읽음만 보기에는 읽은 알림이 없으니 버튼도 없다.
    await user.click(screen.getByRole('button', { name: '안 읽음만' }))
    await waitFor(() => expect(screen.queryByText('정산이 완료되었습니다')).not.toBeInTheDocument())
    expect(screen.queryByRole('button', { name: '읽은 알림 삭제' })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '안 읽음만' }))

    await user.click(await screen.findByRole('button', { name: '읽은 알림 삭제' }))
    const dialog = screen.getByRole('dialog')
    expect(within(dialog).getByRole('heading', { name: '읽은 알림을 모두 삭제할까요?' })).toBeInTheDocument()
    expect(within(dialog).getByText(/안 읽은 알림은 남아요/)).toBeInTheDocument()
    const listsBefore = requests.filter(({ url }) => url.includes('/api/notifications?')).length
    await user.click(within(dialog).getByRole('button', { name: '삭제' }))

    await waitFor(() => expect(screen.queryByText('정산이 완료되었습니다')).not.toBeInTheDocument())
    expect(requests).toContainEqual(expect.objectContaining({ url: expect.stringContaining('/api/notifications/delete-read'), method: 'POST' }))
    expect(requests.filter(({ url }) => url.includes('/api/notifications?')).length).toBeGreaterThan(listsBefore)
    expect(screen.getByText('결제가 완료되었습니다')).toBeInTheDocument()
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    // 남은 알림이 모두 안 읽은 것이면 버튼이 사라진다.
    expect(screen.queryByRole('button', { name: '읽은 알림 삭제' })).not.toBeInTheDocument()
  })

  it('읽은 알림이 하나도 없으면 읽은 알림 삭제를 보여 주지 않는다', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ items: [unread], nextCursor: null, hasNext: false, unreadCount: 1 }))))
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)
    await screen.findByText('결제가 완료되었습니다')
    expect(screen.queryByRole('button', { name: '읽은 알림 삭제' })).not.toBeInTheDocument()
  })

  it('알림 하나 삭제가 실패하면 확인 창 안에 이유를 보여 주고 목록을 그대로 둔다', async () => {
    // 전에는 확인 창이 열린 채 오류가 창 뒤 목록 위에 그려졌다.
    vi.stubGlobal('fetch', vi.fn(async (_input: RequestInfo | URL, init?: RequestInit) => {
      if (init?.method === 'DELETE') return new Response(JSON.stringify({ code: 'INTERNAL_ERROR', message: '서버 오류' }), { status: 500 })
      return new Response(JSON.stringify({ items: [unread, read], nextCursor: null, hasNext: false, unreadCount: 1 }))
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)

    await user.click((await screen.findAllByRole('button', { name: '알림 삭제' }))[0])
    const dialog = screen.getByRole('dialog', { name: '알림을 삭제할까요?' })
    await user.click(within(dialog).getByRole('button', { name: '삭제' }))
    expect(await within(dialog).findByText('알림을 삭제하지 못했어요.')).toBeInTheDocument()
    expect(screen.getByText('결제가 완료되었습니다')).toBeInTheDocument()
  })

  it('읽은 알림 삭제가 실패하면 확인 창에 이유를 보여 주고 목록을 그대로 둔다', async () => {
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      if (String(input).endsWith('/api/notifications/delete-read')) return new Response(JSON.stringify({ code: 'INTERNAL_ERROR', message: '서버 오류' }), { status: 500 })
      return new Response(JSON.stringify({ items: [unread, read], nextCursor: null, hasNext: false, unreadCount: 1 }))
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><NotificationsPage /></MemoryRouter>)

    await user.click(await screen.findByRole('button', { name: '읽은 알림 삭제' }))
    const dialog = screen.getByRole('dialog')
    await user.click(within(dialog).getByRole('button', { name: '삭제' }))
    expect(await within(dialog).findByText('읽은 알림을 삭제하지 못했어요.')).toBeInTheDocument()
    expect(screen.getByText('정산이 완료되었습니다')).toBeInTheDocument()
  })
})

describe('알림함 미리보기', () => {
  it('읽은 알림만 숨기고 안 읽은 알림과 안 읽은 수는 그대로 둔다', async () => {
    const preview = createNotificationInboxPreview([
      { ...unread },
      { ...read },
      { ...chat, readAt: '2026-09-03T18:20:00+09:00' },
    ])
    expect(await preview.deleteReadNotifications('t')).toEqual({ deletedCount: 2, unreadCount: 1 })
    const page = await preview.notifications('t')
    expect(page.items.map((item) => item.id)).toEqual([unread.id])
    expect(page.unreadCount).toBe(1)
    expect(await preview.deleteReadNotifications('t')).toEqual({ deletedCount: 0, unreadCount: 1 })
  })
})
