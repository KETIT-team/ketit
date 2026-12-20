import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { StrictMode } from 'react'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import ApiTicketDetailPage from './ApiTicketDetailPage'
import { BackBarParentContext } from '../AppShell/backBarParent'

// 로그인 여부만 바꿔 끼운다. 기본값은 테스트(목업 모드)의 기본 문맥과 같은 `mock-token`이다.
const auth = vi.hoisted(() => ({ token: 'mock-token' as string | null }))
vi.mock('../auth/AuthProvider', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../auth/AuthProvider')>()
  return { ...actual, useAuth: () => ({ ...actual.useAuth(), token: auth.token }) }
})

const performance = {
  id: 214, title: '레미제라블 내한공연', genre: '뮤지컬', venueName: '블루스퀘어 신한카드홀',
  posterUrl: 'https://example.com/poster.jpg', startsOn: '2026-09-01', endsOn: '2026-09-30',
  seatScale: 1766, seatGradeParsed: true, seatGradePrices: { R: 132000 }, sessionCount: 1,
}

const listing = {
  listingId: 5121, sellerId: 880, sellerNickname: '티켓요정', sellerReviewScore: 4.6,
  performanceId: 214, sessionId: 4487, sessionStartsAt: '2026-09-20T18:00:00+09:00',
  type: 'NORMAL', quantity: 2, seatType: 'RESERVED', seatGrade: 'R석', floor: 1, zone: 'F14',
  rowNo: '8', seatNumbers: [11, 12], entryNo: null, sellerAttestedAdjacent: true,
  delivery: ['PIN', 'SHIPPING'], price: 120000, faceValue: 132000, currentUnitPrice: 120000,
  discountRate: 9, negotiable: true, offerAvailable: true, minOfferedPrice: 14000,
  remainingOfferCount: 2, dutch: null, description: '정식 예매 티켓입니다.', status: 'AVAILABLE',
  version: 0, createdAt: '2026-09-01T10:00:00+09:00', pricedAt: '2026-09-03T10:00:00+09:00',
}

function mockApi(overrides = {}) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const payload = String(input).includes('/api/listings/') ? { ...listing, ...overrides } : performance
    return new Response(JSON.stringify(payload), { status: 200, headers: { 'Content-Type': 'application/json' } })
  })
}

function renderPage() {
  return render(<MemoryRouter initialEntries={['/tickets/5121']}><Routes><Route path="/tickets/:ticketId" element={<ApiTicketDetailPage />} /></Routes></MemoryRouter>)
}

afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
  auth.token = 'mock-token'
})


describe('챗봇에서의 복귀', () => {
  it('챗봇 결과에서 연 티켓만 챗봇을 뒤로가기 대상으로 쓴다', async () => {
    const setParent = vi.fn()
    mockApi()
    render(
      <BackBarParentContext.Provider value={setParent}>
        <MemoryRouter initialEntries={[{ pathname: '/tickets/5121', state: { returnTo: '/search/chat' } }]}>
          <Routes><Route path="/tickets/:ticketId" element={<ApiTicketDetailPage />} /></Routes>
        </MemoryRouter>
      </BackBarParentContext.Provider>,
    )

    await screen.findByRole('heading', { level: 2, name: performance.title })
    expect(setParent).toHaveBeenLastCalledWith('/search/chat')
  })

  it('챗봇 외의 티켓 상세는 기존 공연 상세를 뒤로가기 대상으로 쓴다', async () => {
    const setParent = vi.fn()
    mockApi()
    render(
      <BackBarParentContext.Provider value={setParent}>
        <MemoryRouter initialEntries={['/tickets/5121']}>
          <Routes><Route path="/tickets/:ticketId" element={<ApiTicketDetailPage />} /></Routes>
        </MemoryRouter>
      </BackBarParentContext.Provider>,
    )

    await screen.findByRole('heading', { level: 2, name: performance.title })
    // 뒤로가기 대상은 공연 조회가 끝난 다음 렌더에서 정해진다 — 느린 CI(CPU 2개)에서는 제목보다 늦어 null이 먼저 잡혔다.
    await waitFor(() => expect(setParent).toHaveBeenLastCalledWith('/performances/214'))
  })
})

describe('최근 본 공연 기록', () => {
  /** 조회 기록 요청(`POST /api/performances/{id}/views`)만 골라 낸다. */
  function viewCalls() {
    return vi.mocked(globalThis.fetch).mock.calls
      .filter(([input, init]) => String(input).includes('/views') && init?.method === 'POST')
      .map(([input]) => String(input))
  }

  it('티켓을 열면 그 매물의 공연을 한 번 기록한다 — StrictMode에서도 한 번이다', async () => {
    mockApi()
    render(<StrictMode><MemoryRouter initialEntries={['/tickets/5121']}><Routes><Route path="/tickets/:ticketId" element={<ApiTicketDetailPage />} /></Routes></MemoryRouter></StrictMode>)
    await screen.findByRole('heading', { level: 2, name: performance.title })
    await vi.waitFor(() => expect(viewCalls()).toHaveLength(1))
    expect(viewCalls()[0]).toMatch(/\/api\/performances\/214\/views$/)
  })

  it('비로그인은 기록을 보내지 않는다', async () => {
    auth.token = null
    mockApi()
    renderPage()
    await screen.findByRole('heading', { level: 2, name: performance.title })
    expect(viewCalls()).toHaveLength(0)
  })

  it('기록이 실패해도 티켓 상세는 그대로 보인다', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      if (init?.method === 'POST') return new Response(JSON.stringify({ code: 'INTERNAL_ERROR', message: 'x' }), { status: 500, headers: { 'Content-Type': 'application/json' } })
      const payload = String(input).includes('/api/listings/') ? listing : performance
      return new Response(JSON.stringify(payload), { status: 200, headers: { 'Content-Type': 'application/json' } })
    })
    renderPage()
    await vi.waitFor(() => expect(viewCalls()).toHaveLength(1))
    expect(screen.getByRole('link', { name: '240,000원 안전결제' })).toBeInTheDocument()
  })
})

describe('자동구매로 잇기', () => {
  it('일반 매물에서도 같은 매물 조건을 채운 자동구매로 잇는다', async () => {
    mockApi()
    renderPage()
    expect(await screen.findByRole('link', { name: '더 싸게 나오면 자동구매' })).toHaveAttribute('href', '/agents/new?listing=5121')
  })
  it('팔린 매물은 공연만 채운 자동구매로 잇는다', async () => {
    mockApi({ status: 'SOLD' })
    renderPage()
    expect(await screen.findByRole('link', { name: '이 공연 자동구매 걸기' })).toHaveAttribute('href', '/agents/new?performance=214')
  })
})

const dutchBase = { startPrice: 130000, floorPrice: 60000, stepAmount: 10000, stepIntervalSec: 600, startedAt: '2026-09-03T09:00:00+09:00' }

/**
 * 가짜 시계에서 조회 응답(마이크로태스크)을 흘려보낸다. `shouldAdvanceTime`을 쓰지 않는 이유는
 * 전체 스위트 부하에서 실제 1초가 흘러 countdown이 한 칸 밀렸기 때문이다(8회 중 3회 실패).
 */
async function flush(ms = 0) {
  await act(async () => { await vi.advanceTimersByTimeAsync(ms) })
  await act(async () => { await vi.advanceTimersByTimeAsync(0) })
}

/** 상세 조회가 부를 때마다 다음 응답을 준다. 마지막 것은 계속 되풀이한다. */
function mockListingSequence(...listings: object[]) {
  let calls = 0
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const payload = String(input).includes('/api/listings/')
      ? { ...listing, ...listings[Math.min(calls++, listings.length - 1)] }
      : performance
    return new Response(JSON.stringify(payload), { status: 200, headers: { 'Content-Type': 'application/json' } })
  })
}

describe('ApiTicketDetailPage', () => {
  it('renders listing, seller, offer and purchase data from the API contract', async () => {
    mockApi()
    renderPage()
    expect(await screen.findByRole('heading', { level: 2, name: performance.title })).toBeInTheDocument()
    expect(screen.getByText('R석 1층 F14구역 8열 11, 12번')).toBeInTheDocument()
    expect(screen.getByText('2매 · 연석 보증')).toBeInTheDocument()
    expect(screen.getByText('티켓요정')).toBeInTheDocument()
    expect(screen.getByText('★ 4.6')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '가격제안 · 2회 남음' })).toHaveAttribute('href', '/tickets/5121/offers')
    expect(screen.getByRole('link', { name: '240,000원 안전결제' })).toHaveAttribute('href', '/checkout/5121')
  })

  // 배포본에서 `A석 2층 2 2열 34번`으로 나왔다 — 숫자 구역이 단위 없이 층·열 사이에 끼면
  // 무엇인지 알 수 없다. 이미 `구역`으로 끝나는 값에는 두 번 붙이지 않는다.
  it('구역 값에 단위를 붙이고 이미 붙어 있으면 그대로 둔다', async () => {
    mockApi({ seatGrade: 'A석', floor: 2, zone: '2', rowNo: '2', seatNumbers: [34] })
    const { unmount } = renderPage()
    expect(await screen.findByText('A석 2층 2구역 2열 34번')).toBeInTheDocument()
    unmount()
    vi.restoreAllMocks()
    mockApi({ seatGrade: 'A석', floor: 2, zone: 'B 구역', rowNo: '2', seatNumbers: [34] })
    renderPage()
    expect(await screen.findByText('A석 2층 B 구역 2열 34번')).toBeInTheDocument()
  })

  it('shows delivery methods as read-only facts — checkout picks one', async () => {
    mockApi()
    renderPage()
    await screen.findByText('티켓요정')
    expect(screen.queryByRole('button', { name: /배송/ })).not.toBeInTheDocument()
    expect(screen.getByText('전달').nextElementSibling).toHaveTextContent('배송')
  })

  describe('예약 중인 매물', () => {
    // 가격제안이 수락되면 매물은 그 구매자에게 10분 예약된다(OFFER-RESV-001). 알림을 놓치고 매물 화면으로 온
    // 그 구매자에게 "구매할 수 없어요"만 보이면, 결제할 수 있는 시간에 결제할 길을 잃는다.
    function mockReserved(offers: unknown[]) {
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
        const url = String(input)
        const payload = url.includes('/api/price-offers') ? { items: offers, hasNext: false, nextCursor: null }
          : url.includes('/api/listings/') ? { ...listing, status: 'RESERVED', offerAvailable: false, remainingOfferCount: null } : performance
        return new Response(JSON.stringify(payload), { status: 200, headers: { 'Content-Type': 'application/json' } })
      })
    }
    const accepted = {
      priceOfferId: 31, listingId: 5121, buyerId: 7, buyerNickname: '나', buyerReviewScore: null, offeredPrice: 100000,
      status: 'ACCEPTED', expiresAt: new Date(Date.now() + 6 * 60_000).toISOString(), createdAt: '2026-09-03T10:00:00+09:00', updatedAt: '2026-09-03T10:00:00+09:00',
    }

    it('수락된 제안의 구매자에게는 제안가 결제로 가는 길을 준다', async () => {
      mockReserved([accepted])
      renderPage()
      const pay = await screen.findByRole('link', { name: /제안가 결제하기/ })
      expect(pay).toHaveAttribute('href', '/checkout/5121?priceOfferId=31')
      expect(screen.getByText(/내 가격제안이 수락됐어요/)).toBeInTheDocument()
      expect(screen.queryByText(/구매할 수 없어요/)).not.toBeInTheDocument()
    })

    it('결제 시한이 지난 제안이나 다른 사람의 예약이면 그대로 막는다', async () => {
      mockReserved([{ ...accepted, expiresAt: new Date(Date.now() - 60_000).toISOString() }])
      renderPage()
      expect(await screen.findByText('현재 예약 중 상태라 구매할 수 없어요.')).toBeInTheDocument()
      expect(screen.queryByRole('link', { name: /제안가 결제하기/ })).not.toBeInTheDocument()
    })
  })

  it('does not expose purchase or offer actions for a sold listing', async () => {
    mockApi({ status: 'SOLD', offerAvailable: false, remainingOfferCount: null })
    renderPage()
    expect(await screen.findByText('현재 판매 완료 상태라 구매할 수 없어요.')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /안전결제/ })).not.toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /가격제안/ })).not.toBeInTheDocument()
  })

  describe('자동인하 매물', () => {
    const dropping = {
      type: 'DUTCH', negotiable: false, offerAvailable: false, remainingOfferCount: null,
      currentUnitPrice: 120000, discountRate: 9, pricedAt: '2026-09-03T10:00:00+09:00',
      dutch: { ...dutchBase, nextDropAt: '2026-09-03T10:09:58+09:00', nextUnitPrice: 110000 },
    }

    it('shows the badge, a live countdown to the next price and a wait-or-buy CTA', async () => {
      vi.useFakeTimers()
      vi.setSystemTime(new Date('2026-09-03T10:00:00+09:00'))
      mockListingSequence(dropping)
      renderPage()
      await flush()
      const section = screen.getByRole('region', { name: '다음 인하까지' })
      expect(screen.getByText('자동인하', { selector: 'span' })).toBeInTheDocument()
      expect(section).toHaveTextContent('00:09:58')
      expect(section).toHaveTextContent('다음 가격 110,000원')
      // 바닥 금액은 어디에도 적지 않는다.
      expect(document.body).not.toHaveTextContent('60,000원')
      expect(screen.getByText('기다리면 더 내려가지만, 그 전에 다른 사람이 살 수 있어요.')).toBeInTheDocument()
      expect(screen.getByRole('link', { name: '지금 240,000원에 안전결제' })).toBeInTheDocument()
      expect(screen.getByRole('link', { name: '원하는 가격이 되면 자동구매' })).toHaveAttribute('href', '/agents/new?listing=5121')

      await flush(3000)
      expect(section).toHaveTextContent('00:09:55')
    })

    it('reads the listing again at zero and announces the drop without a loading screen', async () => {
      vi.useFakeTimers()
      vi.setSystemTime(new Date('2026-09-03T10:09:56+09:00'))
      mockListingSequence(
        { ...dropping, pricedAt: '2026-09-03T10:09:56+09:00' },
        { ...dropping, currentUnitPrice: 110000, pricedAt: '2026-09-03T10:10:00+09:00', dutch: { ...dutchBase, nextDropAt: '2026-09-03T10:20:00+09:00', nextUnitPrice: 100000 } },
      )
      renderPage()
      await flush()
      expect(screen.getByText('120,000원', { selector: 'strong' })).toBeInTheDocument()
      expect(screen.getByRole('status')).toHaveTextContent('')

      await flush(5000)

      expect(screen.getByText('110,000원', { selector: 'strong' })).toHaveClass('price-drop')
      expect(screen.getByRole('status')).toHaveTextContent('가격이 110,000원으로 내려갔어요.')
      expect(screen.getByRole('region', { name: '다음 인하까지' })).toHaveTextContent('다음 가격 100,000원')
      expect(screen.queryByText('티켓 정보를 불러오는 중이에요.')).not.toBeInTheDocument()
    })

    it('says the drops are over at the floor instead of "자동인하 중"', async () => {
      mockListingSequence({ ...dropping, dutch: { ...dutchBase, nextDropAt: null, nextUnitPrice: null } })
      renderPage()
      const section = await screen.findByRole('region', { name: '자동인하 종료' })
      expect(section).toHaveTextContent('최저가')
      expect(screen.queryByText('자동인하 중')).not.toBeInTheDocument()
      expect(screen.queryByText(/기다리면 더 내려가지만/)).not.toBeInTheDocument()
      expect(screen.getByRole('link', { name: '240,000원 안전결제' })).toBeInTheDocument()
      // 더 내려가지 않으니 기다릴 이유도 없다.
      expect(screen.queryByRole('link', { name: '원하는 가격이 되면 자동구매' })).not.toBeInTheDocument()
    })
  })
})

describe('결제 버튼 고정', () => {
  it('모바일에서는 가격제안·결제를 바닥 고정 바에 두고 md부터 본문으로 돌린다', async () => {
    mockApi()
    renderPage()
    const pay = await screen.findByRole('link', { name: '240,000원 안전결제' })
    const bar = screen.getByTestId('detail-action-bar')
    expect(bar).toContainElement(pay)
    expect(bar).toContainElement(screen.getByRole('link', { name: '가격제안 · 2회 남음' }))
    // 고정·safe-area는 md 미만에서만, 데스크톱은 종전처럼 본문 안의 버튼이다.
    expect(bar).toHaveClass('fixed', 'bottom-0', 'md:static', 'pb-[max(0.75rem,env(safe-area-inset-bottom))]')
    // 보조 행동은 바에 싣지 않는다 — 바가 커지면 본문을 더 가린다.
    expect(bar).not.toContainElement(screen.getByRole('link', { name: '더 싸게 나오면 자동구매' }))
  })

  it('살 수 없는 매물에는 고정 바가 없다', async () => {
    mockApi({ status: 'SOLD', offerAvailable: false, remainingOfferCount: null })
    renderPage()
    await screen.findByText('현재 판매 완료 상태라 구매할 수 없어요.')
    expect(screen.queryByTestId('detail-action-bar')).not.toBeInTheDocument()
  })
})

describe('불러오지 못한 매물', () => {
  function mockStatus(status: number, code: string) {
    return vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response(JSON.stringify({ code, message: 'x' }), { status, headers: { 'Content-Type': 'application/json' } }))
  }

  it('없는 매물은 홈으로 튕기지 않고 안내와 나가는 길을 보여 준다', async () => {
    mockStatus(404, 'LISTING_NOT_FOUND')
    renderPage()
    expect(await screen.findByText('판매가 끝났거나 내려간 티켓이에요')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '다른 티켓 찾기' })).toHaveAttribute('href', '/search')
    expect(screen.getByRole('link', { name: '홈으로' })).toHaveAttribute('href', '/')
  })

  it('조회 오류는 다시 시도할 수 있다', async () => {
    const fetchMock = mockStatus(500, 'INTERNAL_ERROR')
    renderPage()
    const retry = await screen.findByRole('button', { name: '다시 시도' })
    expect(screen.getByRole('link', { name: '마켓으로 돌아가기' })).toHaveAttribute('href', '/')
    fetchMock.mockImplementation(async (input) => new Response(JSON.stringify(String(input).includes('/api/listings/') ? listing : performance), { status: 200, headers: { 'Content-Type': 'application/json' } }))
    await userEvent.click(retry)
    expect(await screen.findByRole('link', { name: '240,000원 안전결제' })).toBeInTheDocument()
  })
})
