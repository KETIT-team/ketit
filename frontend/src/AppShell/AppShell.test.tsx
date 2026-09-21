import { render, screen, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import App from '../App'
import { StoreProvider } from '../data/store'

function renderAt(path: string) {
  return render(
    <StoreProvider>
      <MemoryRouter initialEntries={[path]}>
        <App />
      </MemoryRouter>
    </StoreProvider>,
  )
}

describe('mobile bottom nav', () => {
  it('renders the five tabs with their hrefs', () => {
    renderAt('/')
    const nav = screen.getByRole('navigation', { name: '주요 화면' })
    const expected = [
      ['티켓', '/'], ['라스트콜', '/lastcall'], ['챗봇', '/search/chat'],
      ['자동구매', '/agents'], ['마이', '/my'],
    ]
    for (const [label, href] of expected) {
      expect(within(nav).getByRole('link', { name: label })).toHaveAttribute('href', href)
    }
  })
})

describe('desktop header', () => {
  it('exposes every destination the mobile chrome has, with the right hrefs', () => {
    renderAt('/')
    const header = screen.getByRole('banner', { name: '데스크톱 헤더' })
    const expected = [
      ['KETIT', '/'],
      ['마켓', '/'],
      ['검색', '/search'],
      ['자동구매', '/agents'],
      ['채팅', '/chat'],
      ['판매', '/sell'],
      ['알림', '/notifications'],
      ['MY', '/my'],
    ]
    for (const [name, href] of expected) {
      expect(within(header).getByRole('link', { name })).toHaveAttribute('href', href)
    }
  })

  it('marks MY — not 마켓 — as current on /trade/order-1', () => {
    renderAt('/trade/order-1')
    const header = screen.getByRole('banner', { name: '데스크톱 헤더' })
    expect(within(header).getByRole('link', { name: 'MY' })).toHaveAttribute('aria-current', 'page')
    expect(within(header).getByRole('link', { name: '마켓' })).not.toHaveAttribute('aria-current')
  })
})

describe('mobile header', () => {
  it('supports direct AI chatbot URLs in preview without a missing page', () => {
    renderAt('/search/chat')
    expect(screen.getByRole('heading', { level: 1, name: 'AI 챗봇' })).toBeInTheDocument()
    expect(screen.getByText(/AI 티켓 검색은 실제 서비스 연결 환경/)).toBeInTheDocument()
  })
  it('exposes AI search separately from transaction chat', () => {
    renderAt('/')
    const header = screen.getByRole('banner', { name: '모바일 헤더' })
    expect(within(header).getByRole('link', { name: 'AI 챗봇' })).toHaveAttribute('href', '/search/chat')
    expect(within(header).queryByRole('link', { name: '판매' })).not.toBeInTheDocument()
    expect(within(header).getByRole('link', { name: '검색' })).toHaveAttribute('href', '/search')
    expect(within(header).getByRole('link', { name: '알림' })).toHaveAttribute(
      'href',
      '/notifications',
    )
  })
})

// 2차 이관 23화면의 라우트 골격. 웨이브가 각 페이지 본문을 채운다.
describe('2차 이관 라우트', () => {
  it.each([
    ['/checkout/jekyll', '안전결제'],
    ['/chat', '주문 채팅'],
    ['/chat/thread-1', '주문 채팅'],
    ['/agents/new/chat', '자동구매 조건 대화'],
    ['/agents/agent-1/chat', '자동구매 조건 대화'],
    ['/agents/agent-1/match', '자동구매 매칭 완료'],
    ['/trade/order-1/dispute', '거래 문제 신고 (분쟁)'],
    ['/sell', '판매 등록'],
    ['/reverse/new', '자동구매 설정'],
    ['/reverse/rev-1', '자동구매'],
    ['/reverse/listings/rev-1', '자동인하 티켓'],
    ['/my', 'MY'],
    ['/my/profile', '프로필 관리'],
    ['/my/wishlist', '관심 티켓'],
    ['/my/recent', '최근 본 티켓'],
    ['/my/reviews', '받은 거래 리뷰'],
    ['/my/purchases', '구매 내역'],
    ['/my/sales', '판매 내역'],
    ['/my/addresses', '주소록 관리'],
    ['/my/payments', '결제 수단 & 정산 계좌'],
    ['/my/notifications', '알림 설정'],
    ['/my/support', '고객센터 & 1:1 문의'],
  ])('renders %s with heading %s', async (path, heading) => {
    renderAt(path)
    if (path === '/chat') await screen.findByRole('link', { name: /주문 9107/ })
    if (path === '/chat/thread-1') await screen.findByRole('alert')
    if (path === '/sell') await screen.findByLabelText('공연 검색')
    if (path === '/my/reviews') await screen.findByText('아직 받은 리뷰가 없습니다.')
    if (path === '/my') await screen.findByText('제이엠')
    if (path === '/my/profile') await screen.findByLabelText('닉네임')
    expect(screen.getByRole('heading', { level: 1, name: heading })).toBeInTheDocument()
  })

  // 원본 각 화면의 `.backbar` / `.header` / `class="nav"` 유무 그대로.
  it.each([
    ['/chat', false, true],
    ['/my', false, true],
    ['/my/wishlist', true, true],
    ['/chat/thread-1', true, false],
    ['/checkout/jekyll', true, false],
    ['/sell', true, false],
    ['/reverse/new', true, false],
    ['/agents/agent-1/match', true, false],
    ['/my/support', true, false],
  ])('gives %s back=%s bottomNav=%s', async (path, back, nav) => {
    renderAt(path)
    if (path === '/chat') await screen.findByRole('link', { name: /주문 9107/ })
    if (path === '/chat/thread-1') await screen.findByRole('alert')
    if (path === '/sell') await screen.findByLabelText('공연 검색')
    if (path === '/my/reviews') await screen.findByText('아직 받은 리뷰가 없습니다.')
    if (path === '/my') await screen.findByText('제이엠')
    if (path === '/my/profile') await screen.findByLabelText('닉네임')
    expect(screen.queryByRole('banner', { name: '모바일 헤더' })).not.toBeInTheDocument()
    const bar = within(screen.getByRole('banner', { name: '화면 헤더' }))
    expect(!!bar.queryByRole('button', { name: '뒤로' })).toBe(back)
    expect(!!screen.queryByRole('navigation', { name: '주요 화면' })).toBe(nav)
  })

  it('carries the original right-hand actions', async () => {
    renderAt('/sell')
    await screen.findByLabelText('공연 검색')
    expect(screen.getAllByRole('link', { name: '내 매물 관리' })[0]).toHaveAttribute('href', '/my/listings')
    renderAt('/my/sales')
    expect(screen.getByRole('link', { name: '판매 등록' })).toHaveAttribute('href', '/sell')
  })
})

describe('/search', () => {
  it('renders the dedicated search screen, not the market home', () => {
    renderAt('/search')
    expect(
      screen.getByRole('heading', { level: 1, name: '티켓 검색' }),
    ).toBeInTheDocument()
    // 칩은 검색 후에만 그린다. 검색 전 화면임을 안내 문구로 확인한다.
    expect(screen.getByText('무엇을 찾으세요?')).toBeInTheDocument()
    // 섹션 이름이 `공연 임박 매물`에서 바뀌어 기존 단언은 늘 통과했다.
    expect(
      screen.queryByRole('heading', { name: '지금 거래 가능한 매물' }),
    ).not.toBeInTheDocument()
  })
})

describe('route chrome', () => {
  it('keeps the global header and bottom nav on /', () => {
    renderAt('/')
    expect(screen.getByRole('banner', { name: '모바일 헤더' })).toBeInTheDocument()
    expect(screen.getByRole('navigation', { name: '주요 화면' })).toBeInTheDocument()
  })

  // 원본 search (4016)은 글로벌 헤더가 아니라 백바 + 하단 탭이다.
  it('gives /search a 티켓 검색 back bar and keeps the bottom nav', () => {
    renderAt('/search')
    expect(screen.queryByRole('banner', { name: '모바일 헤더' })).not.toBeInTheDocument()
    const backBar = screen.getByRole('banner', { name: '화면 헤더' })
    expect(within(backBar).getByText('티켓 검색')).toBeInTheDocument()
    expect(within(backBar).getByRole('button', { name: '뒤로' })).toBeInTheDocument()
    expect(screen.getByRole('navigation', { name: '주요 화면' })).toBeInTheDocument()
  })

  it('gives /agents a 자동구매 title bar with a bell, no back button, and the bottom nav', () => {
    renderAt('/agents')
    expect(screen.queryByRole('banner', { name: '모바일 헤더' })).not.toBeInTheDocument()
    const titleBar = screen.getByRole('banner', { name: '화면 헤더' })
    expect(within(titleBar).getByText('자동구매')).toBeInTheDocument()
    expect(within(titleBar).queryByRole('button', { name: '뒤로' })).not.toBeInTheDocument()
    expect(within(titleBar).getByRole('link', { name: '알림' })).toHaveAttribute(
      'href',
      '/notifications',
    )
    expect(screen.getByRole('navigation', { name: '주요 화면' })).toBeInTheDocument()
  })

  it.each([
    ['/tickets/jekyll', '티켓 상세'],
    ['/agents/new', '자동구매 조건 설정'],
  ])('shows a back bar and no bottom nav on %s', (path, title) => {
    renderAt(path)
    expect(screen.queryByRole('banner', { name: '모바일 헤더' })).not.toBeInTheDocument()
    expect(screen.queryByRole('navigation', { name: '주요 화면' })).not.toBeInTheDocument()
    const backBar = screen.getByRole('banner', { name: '화면 헤더' })
    expect(within(backBar).getByText(title)).toBeInTheDocument()
    expect(within(backBar).getByRole('button', { name: '뒤로' })).toBeInTheDocument()
  })

  it('shows both a back bar and the bottom nav on /trade/:orderId', () => {
    renderAt('/trade/order-1')
    expect(screen.queryByRole('banner', { name: '모바일 헤더' })).not.toBeInTheDocument()
    expect(screen.getByRole('navigation', { name: '주요 화면' })).toBeInTheDocument()
    const backBar = screen.getByRole('banner', { name: '화면 헤더' })
    expect(within(backBar).getByText('거래 진행')).toBeInTheDocument()
    expect(within(backBar).getByRole('button', { name: '뒤로' })).toBeInTheDocument()
    expect(within(backBar).getByRole('link', { name: '판매자와 채팅' })).toHaveAttribute(
      'href',
      '/chat',
    )
  })
})

describe('bottom nav active tab', () => {
  function expectActiveTab(label: string) {
    const nav = screen.getByRole('navigation', { name: '주요 화면' })
    const active = within(nav)
      .getAllByRole('link')
      .filter((el) => el.getAttribute('aria-current') === 'page')
    expect(active).toHaveLength(1)
    expect(active[0]).toHaveAccessibleName(label)
  }

  // 원본 updateNavActive는 trade를 계정 화면 묶음(MY)으로 본다.
  it('lights MY on /trade/:orderId', () => {
    renderAt('/trade/order-1')
    expectActiveTab('마이')
  })

  it.each([
    ['/', '티켓'],
    ['/lastcall', '라스트콜'],
    ['/agents', '자동구매'],
    ['/my', '마이'],
    ['/my/wishlist', '마이'],
  ])('lights %s for %s', async (path, label) => {
    renderAt(path)
    if (path === '/my') await screen.findByText('제이엠')
    expectActiveTab(label)
  })
})
