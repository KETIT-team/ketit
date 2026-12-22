import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter, MemoryRouter, RouterProvider } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../api/client'
import { catalogApi } from '../api/catalog'
import { tradeApi, type AutomaticPurchase } from '../api/commerce'
import ApiAgentListPage from './ApiAgentListPage'

vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ token: 'access-token' }) }))

// 진행 중인 자동구매의 만료는 언제나 앞으로 올 시각이다. 날짜를 박아 두면 그날이 지난 뒤로
// 카드가 `만료됨`을 그려 탭 구분 테스트가 깨진다.
const agent: AutomaticPurchase = {
  id: 41, performanceId: 214, sessionId: null, maxUnitPrice: 90000, quantity: 1, paymentMethodId: 9,
  expiresAt: new Date(Date.now() + 2 * 60 * 60_000).toISOString(), status: 'ACTIVE', version: 0, seatType: null, seatGrades: [],
  minFloor: null, maxFloor: null, zones: [], minRowNo: null, maxRowNo: null, minFrontNumber: null, maxFrontNumber: null, adjacentOnly: false, deliveryMethods: [], minSellerReviewScore: null,
  createdAt: '2026-09-20T10:00:00+09:00', orderId: null, sourceAgentId: null,
}

async function renderWith(status: AutomaticPurchase['status'], payment?: AutomaticPurchase['payment']) {
  vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status, payment }], nextCursor: null, hasNext: false })
  vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as Awaited<ReturnType<typeof catalogApi.performance>>)
  render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)
  // 종결 상태는 '이전 기록' 탭에 있다 — 탭 바가 뜰 때까지 기다린다.
  return screen.findByRole('button', { name: /이전 기록/ })
}

beforeEach(() => { vi.spyOn(catalogApi, 'sessions').mockResolvedValue({ items: [], nextCursor: null, hasNext: false }) })

afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks() })

// 종결 상태별 안내 문구(결제가 승인되지 않아 / 카드 탓 아님 / 결제수단 관리)는
// AgentEndedCard로 옮겨 갔다 — src/features/agents/AgentEndedCard.test.tsx에 있다.
// 여기 남은 것은 재등록이 서버에서 거절될 때 페이지의 ErrorState가 보여 주는
// 안내다(카드가 아니라 페이지의 에러 상태에 속한다).
describe('ApiAgentListPage 회차 표시', () => {
  it('지난 회차까지 커서 끝까지 찾아 카드에 일시를 적는다', async () => {
    const sessions = vi.spyOn(catalogApi, 'sessions')
      .mockResolvedValueOnce({ items: [{ id: 1, startsAt: '2026-09-01T10:00:00Z' }], nextCursor: 'c1', hasNext: true } as never)
      .mockResolvedValueOnce({ items: [{ id: 733, startsAt: '2026-10-11T09:42:00Z' }], nextCursor: null, hasNext: false } as never)
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, sessionId: 733 }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연', venueName: '블루스퀘어' } as Awaited<ReturnType<typeof catalogApi.performance>>)
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)

    expect(await screen.findByText('10월 11일 (일) 오후 6:42 · 블루스퀘어')).toBeInTheDocument()
    expect(screen.getByText('10. 11. (일) 오후 6:42')).toBeInTheDocument()
    expect(screen.queryByText(/회차 #/)).not.toBeInTheDocument()
    // 끝난 자동구매의 회차도 찾아야 하므로 지난 회차를 포함해 받는다.
    expect(sessions).toHaveBeenNthCalledWith(1, 214, undefined, { upcomingOnly: false })
    expect(sessions).toHaveBeenNthCalledWith(2, 214, 'c1', { upcomingOnly: false })
  })
})

describe('ApiAgentListPage 1시간 연장', () => {
  const minute = (ms: number) => Math.floor(ms / 60_000) * 60_000

  // 버그: `지금 + 1시간`을 보내 2시간 50분 남은 자동구매가 1시간으로 줄었다.
  it('현재 만료에 1시간을 더해 보낸다', async () => {
    const expiresAt = new Date(Date.now() + 170 * 60_000).toISOString()
    const extend = vi.spyOn(tradeApi, 'extendAutomaticPurchase').mockResolvedValue({ ...agent, version: 1 } as never)
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, expiresAt }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)

    await userEvent.click(await screen.findByRole('button', { name: '레미제라블 내한공연 1시간 연장' }))
    await waitFor(() => expect(extend).toHaveBeenCalledOnce())
    const body = extend.mock.calls[0][2] as { version: number; expiresAt: string }
    expect(body.version).toBe(0)
    expect(Date.parse(body.expiresAt)).toBe(minute(Date.parse(expiresAt) + 60 * 60_000))
    expect(await screen.findByText(/까지 연장했습니다\.$/)).toBeInTheDocument()
  })

  it('공연 마지막 회차 시작 시각을 넘기지 않는다', async () => {
    const expiresAt = new Date(Date.now() + 30 * 60_000).toISOString()
    const final = new Date(minute(Date.now()) + 50 * 60_000).toISOString()
    vi.spyOn(catalogApi, 'sessions').mockResolvedValue({ items: [{ id: 733, startsAt: final }], nextCursor: null, hasNext: false } as never)
    const extend = vi.spyOn(tradeApi, 'extendAutomaticPurchase').mockResolvedValue({ ...agent, version: 1 } as never)
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, sessionId: 733, expiresAt }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)

    await userEvent.click(await screen.findByRole('button', { name: '레미제라블 내한공연 1시간 연장' }))
    await waitFor(() => expect(extend).toHaveBeenCalledOnce())
    expect((extend.mock.calls[0][2] as { expiresAt: string }).expiresAt).toBe(final)
  })
})

describe('ApiAgentListPage 재등록 실패 안내', () => {
  it('재등록이 결제수단 때문에 거절되면 이유와 갈 곳을 보여준다', async () => {
    const scrollIntoView = vi.fn()
    const original = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'scrollIntoView')
    Object.defineProperty(HTMLElement.prototype, 'scrollIntoView', { configurable: true, value: scrollIntoView })
    try {
      vi.spyOn(tradeApi, 'recreateAutomaticPurchase')
        .mockRejectedValue(new ApiError(409, 'PAYMENT_METHOD_INVALID', 'nope'))
      await renderWith('PAYMENT_FAILED')
      await userEvent.click(screen.getByRole('button', { name: /이전 기록/ }))
      await userEvent.click(screen.getByRole('button', { name: '같은 조건으로 다시 등록' }))

      expect(await screen.findByText(/결제수단을 등록하거나 교체한 뒤/)).toBeInTheDocument()
      expect(screen.getByRole('link', { name: '결제수단 관리로 가기' })).toHaveAttribute('href', '/my/payments')
      expect(scrollIntoView.mock.contexts[0]).toContainElement(screen.getByRole('alert'))
    } finally {
      if (original) Object.defineProperty(HTMLElement.prototype, 'scrollIntoView', original)
      else Reflect.deleteProperty(HTMLElement.prototype, 'scrollIntoView')
    }
  })

  // 원본이 끝났어도 같은 공연에 진행 중인 다른 자동구매가 있으면 409다(AP-REG-010).
  it('같은 공연에 진행 중인 자동구매가 있어 거절되면 그렇게 말하고 진행 중 탭으로 보낸다', async () => {
    vi.spyOn(tradeApi, 'recreateAutomaticPurchase')
      .mockRejectedValue(new ApiError(409, 'AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE', 'nope'))
    await renderWith('PAYMENT_FAILED')
    await userEvent.click(screen.getByRole('button', { name: /이전 기록/ }))
    await userEvent.click(screen.getByRole('button', { name: '같은 조건으로 다시 등록' }))

    expect(await screen.findByText('이 공연엔 이미 자동구매가 걸려 있어요. 목록에서 조건을 바꾸거나 취소한 뒤 다시 등록해 주세요.')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: '진행 중 자동구매 보기' }))
    await waitFor(() => expect(screen.getByRole('button', { name: /진행 중/ })).toHaveAttribute('aria-pressed', 'true'))
    expect(screen.queryByText(/이미 자동구매가 걸려 있어요/)).not.toBeInTheDocument()
  })
})

describe('ApiAgentListPage 재등록 성공', () => {
  // 재등록된 자동구매는 ACTIVE라 진행 중 탭에 있다 — 지난 탭에 머물면 방금 만든 걸 볼 수 없다.
  it('재등록에 성공하면 진행 중 탭으로 옮긴다', async () => {
    vi.spyOn(tradeApi, 'recreateAutomaticPurchase').mockResolvedValue({ ...agent, id: 99, status: 'ACTIVE' } as never)
    await renderWith('PAYMENT_FAILED')
    await userEvent.click(screen.getByRole('button', { name: /이전 기록/ }))
    await userEvent.click(screen.getByRole('button', { name: '같은 조건으로 다시 등록' }))

    expect(await screen.findByText('같은 조건으로 자동구매를 다시 등록했습니다.')).toBeInTheDocument()
    // 안내 문구는 컴포넌트 상태고 탭은 `setParams`가 옮기는 URL 쿼리다. 두 갱신이 같은 렌더에
    // 실린다는 보장이 없어서, 문구가 떴다고 탭도 이미 바뀌었다고 단언하면 느린 장비에서 깨진다.
    await waitFor(() => {
      expect(screen.getByRole('button', { name: /진행 중/ })).toHaveAttribute('aria-pressed', 'true')
      expect(screen.getByRole('button', { name: /이전 기록/ })).toHaveAttribute('aria-pressed', 'false')
    })
  })

  it('다시 등록하자마자 결제됐으면 그 주문으로 옮긴다', async () => {
    vi.spyOn(tradeApi, 'recreateAutomaticPurchase').mockResolvedValue({ ...agent, id: 99, status: 'DONE', orderId: 33 } as never)
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'EXPIRED' }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as Awaited<ReturnType<typeof catalogApi.performance>>)
    const router = createMemoryRouter([
      { path: '/agents', element: <ApiAgentListPage /> },
      { path: '/trade/:orderId', element: <p>주문 상세</p> },
    ], { initialEntries: ['/agents?sub=ended'] })
    render(<RouterProvider router={router} />)
    await userEvent.click(await screen.findByRole('button', { name: '같은 조건으로 다시 등록' }))

    expect(await screen.findByText('주문 상세')).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/trade/33')
    expect(router.state.location.state).toEqual({ notice: '조건에 맞는 티켓이 있어 바로 결제했어요.' })
  })

  it('다시 등록하자마자 결제가 실패했으면 이유가 있는 이전 기록에 남는다', async () => {
    vi.spyOn(tradeApi, 'recreateAutomaticPurchase').mockResolvedValue({ ...agent, id: 99, status: 'PAYMENT_FAILED' } as never)
    await renderWith('PAYMENT_FAILED')
    await userEvent.click(screen.getByRole('button', { name: /이전 기록/ }))
    await userEvent.click(screen.getByRole('button', { name: '같은 조건으로 다시 등록' }))

    expect(await screen.findByText(/티켓을 찾았지만 구매하지 못했어요/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: /이전 기록/ })).toHaveAttribute('aria-pressed', 'true')
  })
})

// 재등록도 만료를 `min(now + 24h, 마지막 회차 시작)` 안에서 요청 시각 기준으로 검증한다(trade-api.md recreate,
// AP-REG-003). 지난 공연에서 `지금 + 1시간`을 보내면 몇 번을 눌러도 422라, 누르면 반드시 실패하는 버튼이 된다.
describe('ApiAgentListPage 재등록 만료 상한', () => {
  function renderEnded(item: Partial<AutomaticPurchase>, sessions: { id: number; startsAt: string }[]) {
    vi.spyOn(catalogApi, 'sessions').mockResolvedValue({ items: sessions, nextCursor: null, hasNext: false } as never)
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'EXPIRED', ...item }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter initialEntries={['/agents?sub=ended']}><ApiAgentListPage /></MemoryRouter>)
  }

  it('마지막 회차가 시작한 공연은 재등록 버튼 대신 이유를 적는다', async () => {
    renderEnded({}, [{ id: 1, startsAt: new Date(Date.now() - 60 * 60_000).toISOString() }])
    expect(await screen.findByText('마지막 회차가 시작해 다시 등록할 수 없어요')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '같은 조건으로 다시 등록' })).not.toBeInTheDocument()
  })

  it('고른 회차가 시작했으면 뒤 회차가 남아도 재등록 버튼을 그리지 않는다', async () => {
    renderEnded({ sessionId: 1 }, [
      { id: 1, startsAt: new Date(Date.now() - 10 * 60_000).toISOString() },
      { id: 2, startsAt: new Date(Date.now() + 26 * 60 * 60_000).toISOString() },
    ])
    expect(await screen.findByText('고른 회차가 시작해 다시 등록할 수 없어요')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '같은 조건으로 다시 등록' })).not.toBeInTheDocument()
  })

  it('마지막 회차가 한 시간 안이면 그 시각까지만 걸어 보낸다', async () => {
    const final = new Date(Math.floor(Date.now() / 60_000) * 60_000 + 30 * 60_000).toISOString()
    const recreate = vi.spyOn(tradeApi, 'recreateAutomaticPurchase').mockResolvedValue({ ...agent, id: 99, status: 'ACTIVE' } as never)
    renderEnded({}, [{ id: 1, startsAt: final }])
    await userEvent.click(await screen.findByRole('button', { name: '같은 조건으로 다시 등록' }))
    await waitFor(() => expect(recreate).toHaveBeenCalledOnce())
    expect((recreate.mock.calls[0][2] as { expiresAt: string }).expiresAt).toBe(final)
  })
})

// 목록은 최신 등록순 20건씩이다(trade-api.md). 첫 페이지만 받으면 오래전에 걸어 둔 진행 중 자동구매가 탭에서
// 사라져 취소·연장할 길이 없다.
describe('ApiAgentListPage 여러 페이지', () => {
  it('다음 페이지에 있는 진행 중 자동구매도 진행 중 탭에 보인다', async () => {
    const list = vi.spyOn(tradeApi, 'automaticPurchases')
      .mockResolvedValueOnce({ items: [{ ...agent, id: 50, status: 'EXPIRED' }], nextCursor: 'c1', hasNext: true })
      .mockResolvedValueOnce({ items: [{ ...agent, id: 41, status: 'ACTIVE' }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)

    expect(await screen.findByRole('button', { name: '레미제라블 내한공연 1시간 연장' })).toBeInTheDocument()
    expect(list).toHaveBeenNthCalledWith(2, 'access-token', 'c1', { limit: 100 })
  })
})

describe('ApiAgentListPage 탭·등록·취소', () => {
  it('진행 중과 지난 것을 탭으로 가른다', async () => {
    // 목업 에이전트의 만료가 2026-09-30이라, 실제 오늘이 그 뒤면 ACTIVE도 지난 것으로 간다.
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(new Date('2026-09-25T12:00:00+09:00'))
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({
      items: [{ ...agent, id: 1, status: 'ACTIVE' }, { ...agent, id: 2, status: 'EXPIRED' }],
      nextCursor: null, hasNext: false,
    })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)

    expect(await screen.findByRole('button', { name: /진행 중/ })).toBeInTheDocument()
    expect(screen.getByText('매칭 대기')).toBeInTheDocument()
    expect(screen.queryByText('만료됨')).not.toBeInTheDocument()

    await userEvent.click(screen.getByRole('button', { name: /이전 기록/ }))
    expect(screen.getByText('만료됨')).toBeInTheDocument()
    expect(screen.queryByText('매칭 대기')).not.toBeInTheDocument()
  })

  it('탭을 URL에 남긴다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'EXPIRED' }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter initialEntries={['/agents?sub=ended']}><ApiAgentListPage /></MemoryRouter>)
    expect(await screen.findByText('만료됨')).toBeInTheDocument()
  })

  // 구매 관리가 이미 `?tab=`을 쓴다 — 안쪽 진행 중/이전 기록 탭은 `?sub=`로 갈라서
  // 겹치지 않는다.
  it('안쪽 탭은 sub 쿼리를 쓴다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'EXPIRED' }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter initialEntries={['/my/purchases?tab=agents&sub=ended']}><ApiAgentListPage /></MemoryRouter>)
    expect(await screen.findByText('만료됨')).toBeInTheDocument()
  })

  it('취소는 확인을 거친다', async () => {
    const cancel = vi.spyOn(tradeApi, 'cancelAutomaticPurchase').mockResolvedValue(undefined as never)
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'ACTIVE' }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)

    // 카드 버튼과 모달 버튼의 이름이 달라야 getByRole이 중복으로 던지지 않는다.
    await userEvent.click(await screen.findByRole('button', { name: '레미제라블 내한공연 자동구매 취소' }))
    // 진행 중인 자동구매가 여럿이면 확인 모달도 어느 공연을 취소하는지 말해야 한다.
    expect(await screen.findByRole('dialog', { name: /레미제라블 내한공연/ })).toBeInTheDocument()
    expect(cancel).not.toHaveBeenCalled()
    await userEvent.click(await screen.findByRole('button', { name: '취소할게요' }))
    await waitFor(() => expect(cancel).toHaveBeenCalledOnce())
  })

  // 구매 관리 안에 박히는 조각이 되면서 자기 백바 제목·우상단 등록 버튼은 지웠다 — 등록은
  // 하단 탭(`/agents`)의 몫이고, 구매 관리가 이미 제목을 그린다. 옛 '등록 버튼이 화면 안에
  // 있다' 테스트는 이 자리로 옮긴다(지우지 않는다).
  it('구매 관리 안에서는 자기 제목과 등록 버튼을 그리지 않는다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'ACTIVE' }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)
    await screen.findByText('매칭 대기')
    expect(screen.queryByRole('link', { name: /등록/ })).not.toBeInTheDocument()
    expect(screen.queryByRole('heading', { level: 1 })).not.toBeInTheDocument()
  })

  it('빈 목록에도 등록할 길을 준다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [], nextCursor: null, hasNext: false })
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)
    expect(await screen.findByRole('link', { name: '자동구매 등록하기' })).toHaveAttribute('href', '/agents/new')
  })

  // 등록 동선은 목록 흐름 안에 있다 — 탭 위에 `+ 자동구매` 버튼 하나만 뜬 줄을 두지 않는다.
  it('이전 기록만 있고 진행 중이 비면 빈 상태가 등록으로 보낸다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'EXPIRED' }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter><ApiAgentListPage showCreateAction /></MemoryRouter>)

    expect(await screen.findByText('지금 기다리는 자동구매가 없어요')).toBeInTheDocument()
    expect(screen.getByText(/맞는 매물이 나오는 즉시 결제해요/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '자동구매 등록하기' })).toHaveAttribute('href', '/agents/new')
    expect(screen.queryByRole('link', { name: '+ 자동구매' })).not.toBeInTheDocument()
    // 등록 동선은 하나뿐이다 — 빈 상태에 목록 끝 타일까지 겹쳐 그리지 않는다.
    expect(screen.getAllByRole('link', { name: /등록/ })).toHaveLength(1)
  })

  it('진행 중 목록이 있으면 목록 끝에 등록 타일을 둔다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'ACTIVE' }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter><ApiAgentListPage showCreateAction /></MemoryRouter>)

    const tile = await screen.findByRole('link', { name: '새 자동구매 등록' })
    expect(tile).toHaveAttribute('href', '/agents/new')
    // 카드 그리드의 마지막 칸이다 — 탭 위가 아니라 목록 흐름 끝에 온다.
    expect(tile.parentElement?.lastElementChild).toBe(tile)
    expect(tile.parentElement).toContainElement(screen.getByText('매칭 대기'))
    expect(screen.queryByRole('link', { name: '+ 자동구매' })).not.toBeInTheDocument()
    expect(screen.queryByRole('link', { name: '자동구매 등록하기' })).not.toBeInTheDocument()
  })

  it('이전 기록 탭에는 등록 동선을 두지 않는다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'ACTIVE' }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter initialEntries={['/agents?sub=ended']}><ApiAgentListPage showCreateAction /></MemoryRouter>)

    expect(await screen.findByText('끝난 자동구매가 없어요')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /등록/ })).not.toBeInTheDocument()
  })

  it('자동구매가 하나도 없으면 이전 기록 탭에도 등록 안내를 준다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [], nextCursor: null, hasNext: false })
    render(<MemoryRouter initialEntries={['/agents?sub=ended']}><ApiAgentListPage showCreateAction /></MemoryRouter>)

    expect(await screen.findByText('끝난 자동구매가 없어요')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '자동구매 등록하기' })).toHaveAttribute('href', '/agents/new')
  })

  // 목록이 원본을 알아본다 — 다시 눌러도 409만 나는 버튼은 미리 지운다(AP-REG-007).
  it('재생성된 원본의 버튼을 내린다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({
      items: [
        { ...agent, id: 10, status: 'PAYMENT_FAILED', sourceAgentId: null },
        { ...agent, id: 11, status: 'ACTIVE', sourceAgentId: 10 },
      ], nextCursor: null, hasNext: false,
    })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter initialEntries={['/my/purchases?tab=agents&sub=ended']}><ApiAgentListPage /></MemoryRouter>)
    expect(await screen.findByText('이미 다시 등록했어요')).toBeInTheDocument()
  })
})

describe('ApiAgentListPage 재조회', () => {
  // 연장·취소·재등록 뒤 목록 전체를 LoadingState로 바꾸면 스크롤이 맨 위로 튄다.
  it('취소 뒤 다시 불러오는 동안 보이던 카드를 지우지 않는다', async () => {
    vi.spyOn(tradeApi, 'cancelAutomaticPurchase').mockResolvedValue(undefined as never)
    const list = vi.spyOn(tradeApi, 'automaticPurchases')
      .mockResolvedValueOnce({ items: [{ ...agent, status: 'ACTIVE' }], nextCursor: null, hasNext: false })
      .mockReturnValueOnce(new Promise(() => {}))
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)

    await userEvent.click(await screen.findByRole('button', { name: '레미제라블 내한공연 자동구매 취소' }))
    await userEvent.click(await screen.findByRole('button', { name: '취소할게요' }))
    await waitFor(() => expect(list).toHaveBeenCalledTimes(2))
    expect(screen.getByText('매칭 대기')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: /진행 중/ })).toBeInTheDocument()
    expect(screen.queryByText('자동구매 목록을 불러오는 중이에요.')).not.toBeInTheDocument()
  })

  it('재조회가 실패해도 목록은 두고 오류만 위에 띄운다', async () => {
    vi.spyOn(tradeApi, 'cancelAutomaticPurchase').mockResolvedValue(undefined as never)
    vi.spyOn(tradeApi, 'automaticPurchases')
      .mockResolvedValueOnce({ items: [{ ...agent, status: 'ACTIVE' }], nextCursor: null, hasNext: false })
      .mockRejectedValueOnce(new Error('목록 조회 실패'))
    vi.spyOn(catalogApi, 'performance').mockResolvedValue({ id: 214, title: '레미제라블 내한공연' } as never)
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)

    await userEvent.click(await screen.findByRole('button', { name: '레미제라블 내한공연 자동구매 취소' }))
    await userEvent.click(await screen.findByRole('button', { name: '취소할게요' }))
    expect(await screen.findByText('목록 조회 실패')).toBeInTheDocument()
    expect(screen.getByText('매칭 대기')).toBeInTheDocument()
  })
})

// 끝난 자동구매가 이전 기록에 끝없이 쌓였다(AP-REG-011). 행은 서버에 남고 목록에서만 빠진다.
describe('ApiAgentListPage 이전 기록 지우기', () => {
  const performance = { id: 214, title: '레미제라블 내한공연' } as never

  it('카드의 휴지통은 확인을 받고 그 한 건만 지운 뒤 목록을 다시 받는다', async () => {
    const list = vi.spyOn(tradeApi, 'automaticPurchases')
      .mockResolvedValueOnce({ items: [{ ...agent, status: 'EXPIRED' }], nextCursor: null, hasNext: false })
      .mockResolvedValue({ items: [], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue(performance)
    const hide = vi.spyOn(tradeApi, 'hideAutomaticPurchase').mockResolvedValue(undefined)
    render(<MemoryRouter initialEntries={['/agents?sub=ended']}><ApiAgentListPage /></MemoryRouter>)

    // 그대로 두기는 아무것도 부르지 않는다.
    await userEvent.click(await screen.findByRole('button', { name: '이 기록 삭제' }))
    await userEvent.click(await screen.findByRole('button', { name: '그대로 두기' }))
    expect(hide).not.toHaveBeenCalled()

    await userEvent.click(screen.getByRole('button', { name: '이 기록 삭제' }))
    expect(await screen.findByRole('dialog', { name: '이 기록을 지울까요?' })).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: '지울게요' }))

    await waitFor(() => expect(hide).toHaveBeenCalledWith('access-token', 41))
    expect(await screen.findByText('이전 기록을 지웠어요.')).toBeInTheDocument()
    expect(await screen.findByText('끝난 자동구매가 없어요')).toBeInTheDocument()
    expect(list).toHaveBeenCalledTimes(2)
  })

  it('기록 비우기는 개수를 묻고 끝난 것을 한 번에 지운다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases')
      .mockResolvedValueOnce({ items: [
        { ...agent, id: 41, status: 'EXPIRED' }, { ...agent, id: 42, status: 'CANCELLED' }, { ...agent, id: 43, status: 'ACTIVE' },
      ], nextCursor: null, hasNext: false })
      .mockResolvedValue({ items: [{ ...agent, id: 43, status: 'ACTIVE' }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue(performance)
    const hideEnded = vi.spyOn(tradeApi, 'hideEndedAutomaticPurchases').mockResolvedValue({ hiddenCount: 2 })
    render(<MemoryRouter initialEntries={['/agents?sub=ended']}><ApiAgentListPage /></MemoryRouter>)

    await userEvent.click(await screen.findByRole('button', { name: '기록 비우기' }))
    expect(await screen.findByRole('dialog', { name: '끝난 자동구매 2개를 목록에서 지울까요?' })).toBeInTheDocument()
    expect(screen.getByText('결제·주문 기록은 그대로 남아요. 진행 중인 자동구매는 지우지 않아요.')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: '비울게요' }))

    await waitFor(() => expect(hideEnded).toHaveBeenCalledWith('access-token'))
    expect(await screen.findByText('끝난 자동구매 2개를 목록에서 지웠어요.')).toBeInTheDocument()
    expect(await screen.findByText('끝난 자동구매가 없어요')).toBeInTheDocument()
    // 기록이 없으면 비우기 버튼도 없다.
    expect(screen.queryByRole('button', { name: '기록 비우기' })).not.toBeInTheDocument()
  })

  it('첫 페이지 뒤에 더 있으면 개수 대신 모두라고 묻는다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'EXPIRED' }], nextCursor: 'next', hasNext: true })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue(performance)
    render(<MemoryRouter initialEntries={['/agents?sub=ended']}><ApiAgentListPage /></MemoryRouter>)

    await userEvent.click(await screen.findByRole('button', { name: '기록 비우기' }))
    expect(await screen.findByRole('dialog', { name: '끝난 자동구매를 모두 목록에서 지울까요?' })).toBeInTheDocument()
  })

  it('진행 중 탭에는 지우기 버튼이 없다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [
      { ...agent, id: 41, status: 'ACTIVE' }, { ...agent, id: 42, status: 'EXPIRED' },
    ], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue(performance)
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)

    expect(await screen.findByRole('button', { name: '레미제라블 내한공연 1시간 연장' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '이 기록 삭제' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '기록 비우기' })).not.toBeInTheDocument()
  })

  it('지우기가 거절되면 이유를 말하고 목록을 다시 받는다', async () => {
    const list = vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'EXPIRED' }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue(performance)
    vi.spyOn(tradeApi, 'hideAutomaticPurchase').mockRejectedValue(new ApiError(409, 'AGENT_NOT_HIDEABLE', 'nope'))
    render(<MemoryRouter initialEntries={['/agents?sub=ended']}><ApiAgentListPage /></MemoryRouter>)

    await userEvent.click(await screen.findByRole('button', { name: '이 기록 삭제' }))
    await userEvent.click(await screen.findByRole('button', { name: '지울게요' }))

    expect(await screen.findByText('진행 중인 자동구매는 지울 수 없어요. 먼저 취소해 주세요.')).toBeInTheDocument()
    expect(list).toHaveBeenCalledTimes(2)
  })

  // 재등록본을 지우면 목록의 sourceAgentId로는 원본이 재등록됐는지 모른다 — 서버의 recreated를 본다.
  it('재등록본이 목록에 없어도 서버가 recreated라 하면 재등록 버튼을 그리지 않는다', async () => {
    vi.spyOn(tradeApi, 'automaticPurchases').mockResolvedValue({ items: [{ ...agent, status: 'EXPIRED', recreated: true }], nextCursor: null, hasNext: false })
    vi.spyOn(catalogApi, 'performance').mockResolvedValue(performance)
    render(<MemoryRouter initialEntries={['/agents?sub=ended']}><ApiAgentListPage /></MemoryRouter>)

    expect(await screen.findByText('이미 다시 등록했어요')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '같은 조건으로 다시 등록' })).not.toBeInTheDocument()
  })
})
