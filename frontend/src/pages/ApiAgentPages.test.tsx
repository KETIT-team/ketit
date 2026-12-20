import { useState, type ReactNode } from 'react'
import { act, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { tradeApi } from '../api/commerce'
import ApiAgentCreatePage from './ApiAgentCreatePage'
import ApiAgentListPage from './ApiAgentListPage'

const performance = { id: 101, title: '뮤지컬 데스노트', genre: '뮤지컬', venueName: '충무아트센터', posterUrl: null, startsOn: '2026-09-10', endsOn: '2026-09-20', seatScale: 1000, seatGradeParsed: true, seatGradePrices: { VIP: 150000 }, sessionCount: 2 }
const method = { id: 7, issuerCode: '41', cardType: '신용', maskedNumber: '100576******8098', alias: '신한 자동결제', status: 'ACTIVE', version: 0, revocation: 'NONE' }
const agent = { id: 4821, performanceId: 101, sessionId: null, maxUnitPrice: 120000, quantity: 2, paymentMethodId: 7, expiresAt: '2026-09-03T15:00:00+09:00', status: 'ACTIVE', version: 0, seatType: 'RESERVED', seatGrades: [], minFloor: null, maxFloor: null, zones: [], minRowNo: null, maxRowNo: null, minFrontNumber: null, maxFrontNumber: null, adjacentOnly: true, deliveryMethods: [], minSellerReviewScore: null, createdAt: '2026-09-03T10:00:00+09:00', orderId: null, payment: null }

/**
 * 등록 폼의 이탈 경고(`UnsavedChangesGuard`)는 `useBlocker`라 데이터 라우터 안에서만 돈다.
 * 실제 앱(main.tsx)과 같게 `createMemoryRouter`로 띄우되, 기존 테스트의 모양은 그대로 둔다.
 */
function MemoryRouter({ initialEntries, children }: { initialEntries?: string[]; children: ReactNode }) {
  const [router] = useState(() => createMemoryRouter([{ path: '*', element: children }], { initialEntries }))
  return <RouterProvider router={router} />
}

/** 공연은 이제 select가 아니라 검색으로 고른다. 목록을 미리 받아 두지 않는다. */
async function pickPerformance(user: ReturnType<typeof userEvent.setup>, title = '뮤지컬 데스노트') {
  await user.type(await screen.findByLabelText('공연 검색'), title)
  await user.click(await screen.findByRole('button', { name: new RegExp(title) }))
}

/** 선택 조건 아홉은 접혀 있다. 건드리려면 먼저 펼친다. */
async function openConditions(user: ReturnType<typeof userEvent.setup>) {
  await user.click(await screen.findByRole('button', { name: /세부 조건/ }))
}

/** 자동결제 카드는 이제 select가 아니라 OptionPicker(바텀시트)로 고른다. */
async function pickCard(user: ReturnType<typeof userEvent.setup>) {
  await user.click(await screen.findByRole('button', { name: /^자동결제 카드/ }))
  await user.click(await screen.findByRole('button', { name: /신한 자동결제/ }))
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks() })

describe('ApiAgentCreatePage', () => {
  it('공연과 활성 카드를 선택해 멱등키가 포함된 자동구매를 등록한다', async () => {
    const requests: { url: string; init?: RequestInit }[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [performance], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/automatic-purchases')) return new Response(JSON.stringify(agent), { status: 201 })
      return new Response(null, { status: 404 })
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await user.clear(screen.getByLabelText('매수')); await user.type(screen.getByLabelText('매수'), '2')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    await waitFor(() => expect(requests.some(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')).toBe(true))
    const request = requests.find(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')!
    expect(new Headers(request.init?.headers).get('Idempotency-Key')).toBeTruthy()
    expect(JSON.parse(String(request.init?.body))).toMatchObject({ performanceId: 101, paymentMethodId: 7, maxUnitPrice: 120000, quantity: 2 })
  })

  // 예전에는 목록 100건을 미리 받아 select에 넣었다. 개발서버 공연이 2,724건이라
  // 101번째부터는 고를 방법이 아예 없었다(실측 2026-09-22).
  it('목록 앞쪽에 없는 공연도 검색해서 고른다', async () => {
    const far = { ...performance, id: 2700, title: '인사이드 미', venueName: 'JTN 아트홀' }
    const requests: string[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input); requests.push(url)
      if (url.includes('/api/performances?')) {
        // 검색어가 실려야만 그 공연이 돌아온다. 전체 목록에는 없는 공연이다.
        const items = url.includes(encodeURIComponent('인사이드')) ? [far] : []
        return new Response(JSON.stringify({ items, nextCursor: null, hasNext: false }))
      }
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/automatic-purchases')) return new Response(JSON.stringify({ ...agent, performanceId: 2700 }), { status: 201 })
      return new Response(null, { status: 404 })
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    // 화면을 열자마자 공연을 통째로 받아 오지 않는다.
    await screen.findByLabelText('공연 검색')
    expect(requests.some((url) => url.includes('/api/performances?'))).toBe(false)

    await pickPerformance(user, '인사이드 미')
    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '5000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    await waitFor(() => expect(requests.some((url) => url.endsWith('/api/automatic-purchases'))).toBe(true))
  })

  // ShowCard는 button이라 select의 required를 대신할 수 없다. 공연을 고르지 않고
  // 제출하면 Number('')가 performanceId: 0을 실어 서버 왕복 422가 됐었다 — 화면에서 막는다.
  it('공연을 고르지 않으면 제출을 막고 안내한다', async () => {
    const requests: string[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input); requests.push(url)
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/automatic-purchases')) return new Response(JSON.stringify(agent), { status: 201 })
      return new Response(null, { status: 404 })
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    // 폼 맨 위가 아니라 공연 칸 안에 그리고, 그 칸으로 포커스를 옮긴다. 버튼은 맨 아래라
    // 위에 그리기만 하면 누른 사람에게는 아무 일도 없던 것처럼 보였다.
    const alert = await screen.findByText('구매할 공연을 선택해주세요.')
    expect(within(screen.getByRole('group', { name: '공연' })).getByRole('alert')).toBe(alert)
    await waitFor(() => expect(screen.getByLabelText('공연 검색')).toHaveFocus())
    expect(requests.some((url) => url.endsWith('/api/automatic-purchases'))).toBe(false)
  })

  it('공연 검색은 공연명으로 안내한다', async () => {
    vi.spyOn(tradeApi, 'paymentMethods').mockResolvedValue({ items: [method], nextCursor: null, hasNext: false } as never)
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)
    expect(await screen.findByLabelText('공연 검색')).toHaveAttribute('placeholder', '공연명')
  })

  it('검색 결과가 없으면 그렇게 말한다', async () => {
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input)
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      return new Response(null, { status: 404 })
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    const input = await screen.findByLabelText('공연 검색')
    await user.type(input, '1'.repeat(101))
    expect(input).toHaveValue('1'.repeat(100))
    expect(await screen.findByText(/검색 결과가 없어요/)).toBeInTheDocument()
    expect(screen.getByTitle('1'.repeat(100))).toHaveClass('truncate')
  })

  it('OS 기본 드롭다운과 달력을 쓰지 않는다', async () => {
    vi.spyOn(tradeApi, 'paymentMethods').mockResolvedValue({ items: [method], nextCursor: null, hasNext: false } as never)
    const { container } = render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)
    await screen.findByLabelText('공연 검색')
    expect(container.querySelector('select')).toBeNull()
    expect(container.querySelector('input[type="datetime-local"]')).toBeNull()
  })

  it('매수 입력을 판매 매물과 동일한 1~20매 범위로 제한한다', async () => {
    vi.spyOn(tradeApi, 'paymentMethods').mockResolvedValue({ items: [method], nextCursor: null, hasNext: false } as never)
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    const quantity = await screen.findByLabelText('매수')
    expect(quantity).toHaveAttribute('min', '1')
    expect(quantity).toHaveAttribute('max', '20')
    expect(screen.getByText('1~20매')).toBeInTheDocument()
    await user.clear(quantity)
    await user.type(quantity, '21')
    expect(quantity).toHaveValue(20)
  })

  // 판매 등록의 돈 칸과 같다 — 쉼표로 적고, 한도를 넘기면 치는 즉시 칸 옆에서 말한다.
  it('장당 최대가격은 쉼표로 적고, 1,000만원을 넘기면 칸 옆에서 막는다', async () => {
    const requests: string[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input); requests.push(url)
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [performance], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      return new Response(null, { status: 404 })
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    const price = await screen.findByLabelText('장당 최대가격')
    expect(price).toHaveAttribute('inputmode', 'numeric')
    expect(price).not.toHaveAttribute('type', 'number')
    expect(screen.getByText('최대 1,000만원')).toBeInTheDocument()

    await user.type(price, '120000')
    expect(price).toHaveValue('120,000')

    await user.clear(price)
    await user.type(price, '10001000')
    expect(price).toHaveValue('10,001,000')
    expect(price).toHaveAttribute('aria-invalid', 'true')
    expect(screen.getByRole('alert')).toHaveTextContent('장당 최대가격은 1,000만원까지 입력할 수 있어요.')

    await pickPerformance(user)
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(price).toHaveFocus())
    expect(requests.some((url) => url.endsWith('/api/automatic-purchases'))).toBe(false)
  })

  it('기다릴 시간을 고르면 그 선택이 화면에 남는다', async () => {
    vi.spyOn(tradeApi, 'paymentMethods').mockResolvedValue({ items: [method], nextCursor: null, hasNext: false } as never)
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)
    await screen.findByLabelText('공연 검색')
    await user.click(screen.getByRole('radio', { name: '3시간' }))
    expect(screen.getByRole('radio', { name: '3시간' })).toHaveAttribute('aria-checked', 'true')
    expect(screen.getByRole('radio', { name: '1시간' })).toHaveAttribute('aria-checked', 'false')
  })
})

describe('자동결제 카드와 등록 거절', () => {
  const second = { ...method, id: 9, alias: '국민 예비', maskedNumber: '552003******1177' }

  function stub(methods: () => Response, create: () => Response = () => new Response(JSON.stringify(agent), { status: 201 })) {
    const requests: { url: string; init?: RequestInit }[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [performance], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/payment-methods')) return methods()
      if (url.endsWith('/api/automatic-purchases') && init?.method === 'POST') return create()
      return new Response(null, { status: 404 })
    }))
    return requests
  }
  const methodPage = (...items: typeof method[]) => () => new Response(JSON.stringify({ items, nextCursor: null, hasNext: false }))
  const posts = (requests: { url: string; init?: RequestInit }[]) =>
    requests.filter(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')

  // 고르지 않으면 `Number('')`가 `paymentMethodId: 0`을 실어 서버 왕복 뒤에야 막혔다.
  it('카드를 고르지 않으면 카드 칸 옆에서 막는다', async () => {
    const requests = stub(methodPage(method, second))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('자동결제 카드를 선택해주세요.')
    const card = screen.getByRole('button', { name: /^자동결제 카드/ })
    expect(card).toHaveAttribute('aria-invalid', 'true')
    await waitFor(() => expect(card).toHaveFocus())
    expect(posts(requests)).toHaveLength(0)

    await pickCard(user)
    expect(screen.queryByText('자동결제 카드를 선택해주세요.')).toBeNull()
  })

  it('쓸 수 있는 카드가 한 장뿐이면 미리 골라 둔다', async () => {
    const requests = stub(methodPage(method, { ...second, status: 'REVOKED' }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    expect(screen.getByRole('button', { name: /^자동결제 카드/ })).toHaveTextContent('신한 자동결제')
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    await waitFor(() => expect(posts(requests)).toHaveLength(1))
    expect(JSON.parse(String(posts(requests)[0].init?.body))).toMatchObject({ paymentMethodId: 7 })
  })

  // 조회가 실패한 것과 카드가 없는 것은 다르다. 같은 화면이면 카드가 있는 사람을 등록 화면으로 보낸다.
  it('카드 목록을 못 읽으면 등록 안내 대신 다시 불러오기를 준다', async () => {
    let calls = 0
    stub(() => {
      calls += 1
      return calls === 1
        ? new Response(JSON.stringify({ code: 'INTERNAL_ERROR', message: 'nope' }), { status: 500 })
        : methodPage(method)()
    })
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    expect(await screen.findByText('자동결제 카드를 불러오지 못했어요.')).toBeInTheDocument()
    expect(screen.queryByText('사용 가능한 자동결제 카드가 없습니다.')).toBeNull()
    expect(screen.queryByRole('button', { name: '결제수단 등록하기' })).toBeNull()

    await user.click(screen.getByRole('button', { name: '다시 불러오기' }))
    expect(await screen.findByLabelText('공연 검색')).toBeInTheDocument()
    expect(calls).toBe(2)
  })

  it('카드가 정말 없으면 결제수단 등록으로 안내한다', async () => {
    stub(methodPage())
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)
    expect(await screen.findByText('사용 가능한 자동결제 카드가 없습니다.')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '결제수단 등록하기' })).toBeInTheDocument()
  })

  // 422의 `fieldErrors[].field`는 요청 필드 이름이다(trade-api.md §3.2). 그 칸 옆에 그리고,
  // 접힌 세부 조건 안의 칸이면 펼친다. 칸이 없는 필드는 버튼 위에 남긴다.
  it('서버가 거절한 필드는 그 칸 옆에, 칸이 없는 것은 버튼 위에 그린다', async () => {
    stub(methodPage(method), () => new Response(JSON.stringify({
      code: 'VALIDATION_FAILED', message: '입력값을 확인해주세요.', fieldErrors: [
        { field: 'maxUnitPrice', code: 'MAX_UNIT_PRICE_INVALID', message: '장당 최대가격은 1,000원 단위여야 합니다.' },
        { field: 'deliveryMethods', code: 'DELIVERY_METHOD_INVALID', message: '전달 방식이 올바르지 않습니다.' },
        { field: 'somethingElse', code: 'UNKNOWN', message: '알 수 없는 항목입니다.' },
      ],
    }), { status: 422 }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    const price = screen.getByLabelText('장당 최대가격')
    await waitFor(() => expect(price).toHaveAttribute('aria-invalid', 'true'))
    expect(screen.getByText('장당 최대가격은 1,000원 단위여야 합니다.')).toHaveAttribute('role', 'alert')
    await waitFor(() => expect(price).toHaveFocus())
    expect(screen.getByRole('button', { name: /세부 조건/ })).toHaveAttribute('aria-expanded', 'true')
    const delivery = screen.getByText('전달 방식이 올바르지 않습니다.')
    expect(delivery).toHaveAttribute('role', 'alert')
    expect(delivery.closest('fieldset')?.querySelector('legend')).toHaveTextContent('전달 방식')
    const leftovers = screen.getByRole('list', { name: '입력 오류' })
    expect(leftovers).toHaveTextContent('알 수 없는 항목입니다.')
    expect(leftovers).not.toHaveTextContent('1,000원 단위')
  })

  it('결제수단 상태 거절은 카드 칸 옆에 그린다', async () => {
    stub(methodPage(method), () => new Response(JSON.stringify({ code: 'PAYMENT_METHOD_INVALID', message: '사용할 수 없는 결제수단입니다.' }), { status: 409 }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    const card = screen.getByRole('button', { name: /^자동결제 카드/ })
    await waitFor(() => expect(card).toHaveAttribute('aria-invalid', 'true'))
    expect(screen.getAllByText('사용할 수 없는 결제수단입니다.')).toHaveLength(1)
  })
})

describe('한 공연에 자동구매 하나(AP-REG-010)', () => {
  const message = '이 공연엔 이미 자동구매가 걸려 있어요. 목록에서 조건을 바꾸거나 취소한 뒤 다시 등록해 주세요.'

  /** `running`은 공연을 고른 뒤 미리 묻는 진행 중 목록 조회의 답이다. */
  function stub(running: () => Response, create: () => Response = () => new Response(JSON.stringify(agent), { status: 201 })) {
    const requests: { url: string; init?: RequestInit }[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [performance], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      if (url.includes('/api/automatic-purchases?') && (init?.method ?? 'GET') === 'GET') return running()
      if (url.endsWith('/api/automatic-purchases') && init?.method === 'POST') return create()
      return new Response(null, { status: 404 })
    }))
    return requests
  }
  const page = (...items: typeof agent[]) => () => new Response(JSON.stringify({ items, nextCursor: null, hasNext: false }))

  it('409를 받으면 칸이 아니라 등록 버튼 위에 안내와 진행 중 목록 링크를 그린다', async () => {
    stub(page(), () => new Response(JSON.stringify({ code: 'AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE', message: 'server' }), { status: 409 }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    const alert = (await screen.findByText(message)).closest('[role="alert"]')!
    expect(alert).not.toBeNull()
    // 버튼 바로 위다. 공연 칸 안이 아니다.
    expect(alert.nextElementSibling).toBe(screen.getByRole('button', { name: '자동구매 등록하기' }))
    expect(within(alert as HTMLElement).getByRole('link', { name: '진행 중 자동구매 보기' })).toHaveAttribute('href', '/agents')
    // 고칠 칸이 없으니 세부 조건을 펼치지 않는다.
    expect(screen.getByRole('button', { name: /세부 조건/ })).toHaveAttribute('aria-expanded', 'false')
    expect(screen.getAllByText(message)).toHaveLength(1)
  })

  it('공연을 고르면 그 공연에 진행 중인 내 자동구매가 있는지 미리 알린다', async () => {
    const requests = stub(page({ ...agent, status: 'PAYMENT_PENDING' }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    const notice = await screen.findByText(message)
    expect(within(screen.getByRole('group', { name: '공연' })).getByRole('status')).toBe(notice)
    expect(within(notice).getByRole('link', { name: '진행 중 자동구매 보기' })).toHaveAttribute('href', '/agents')
    // 그 공연·진행 중 상태로만 묻는다.
    const query = new URL(requests.find(({ url }) => url.includes('/api/automatic-purchases?'))!.url, 'http://x').searchParams
    expect(query.get('performanceId')).toBe('101')
    expect(query.get('status')).toBe('ACTIVE,PAYMENT_PENDING')
    // 막지는 않는다 — 판정은 서버가 한다.
    expect(screen.getByRole('button', { name: '자동구매 등록하기' })).toBeEnabled()
  })

  it('진행 중인 것이 없거나 조회가 실패하면 아무 말도 하지 않는다', async () => {
    stub(() => new Response(null, { status: 500 }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await screen.findByRole('button', { name: '다른 공연 고르기' })
    expect(screen.queryByText(message)).toBeNull()
  })
})

describe('좌석 조건', () => {
  // 회차는 늘 일주일 뒤 저녁 7시(서울)다. 지난 회차면 만료 상한(AP-REG-003)이 지금보다 앞서 등록이 막힌다.
  const session = { id: 55, performanceId: 101, startsAt: `${new Date(Date.now() + 9 * 3_600_000 + 7 * 86_400_000).toISOString().slice(0, 10)}T19:00:00+09:00` }
  const seatGrades = { performanceId: 101, seatGradeParsed: true, faceValueInputRequired: false, grades: [{ name: 'VIP', faceValue: 150000 }, { name: 'R', faceValue: 120000 }] }
  // 층·구역 후보는 그 공연의 매물에서 온다(AP-REG-009). 구매자는 여기 있는 값만 고른다.
  const seatOptions = { performanceId: 101, floors: [{ value: 1, count: 3 }, { value: 2, count: 1 }], zones: [{ value: 'A구역', count: 3 }] }

  /** 공연을 고르면 회차·등급을 그 공연에서 받아 온다. 그 두 요청까지 답해야 조건 줄이 그려진다. */
  function stubCatalog(requests: { url: string; init?: RequestInit }[] = []) {
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [performance], nextCursor: null, hasNext: false }))
      if (url.includes('/sessions')) return new Response(JSON.stringify({ items: [session], nextCursor: null, hasNext: false }))
      if (url.endsWith('/seat-grades')) return new Response(JSON.stringify(seatGrades))
      if (url.endsWith('/seat-options')) return new Response(JSON.stringify(seatOptions))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/automatic-purchases')) return new Response(JSON.stringify(agent), { status: 201 })
      return new Response(null, { status: 404 })
    }))
    return requests
  }

  const sentBody = (requests: { url: string; init?: RequestInit }[]) =>
    JSON.parse(String(requests.find(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')!.init?.body))

  it('회차·등급·층·구역·열·앞번호·전달 방식·평점을 골라 보낸다', async () => {
    const requests = stubCatalog()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')

    await openConditions(user)
    await user.click(await screen.findByRole('button', { name: /^회차/ }))
    await user.click(await screen.findByRole('button', { name: /7:00/ }))
    await user.click(screen.getByRole('radio', { name: '지정석' }))
    await user.click(await screen.findByRole('button', { name: 'VIP' }))
    await user.type(screen.getByLabelText('층 하한'), '2')
    await user.type(screen.getByLabelText('층 상한'), '2')
    await user.click(screen.getByRole('button', { name: 'A구역' }))
    await user.type(screen.getByLabelText('열 하한'), '3')
    await user.type(screen.getByLabelText('열 상한'), '12')
    await user.type(screen.getByLabelText('앞번호 하한'), '5')
    await user.type(screen.getByLabelText('앞번호 상한'), '15')
    await user.click(screen.getByRole('button', { name: 'PIN' }))
    await user.click(screen.getByRole('radio', { name: '4.0 이상' }))
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    await waitFor(() => expect(requests.some(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')).toBe(true))
    expect(sentBody(requests)).toMatchObject({
      sessionId: 55, seatType: 'RESERVED', seatGrades: ['VIP'], minFloor: 2, maxFloor: 2, zones: ['A구역'],
      minRowNo: 3, maxRowNo: 12,
      minFrontNumber: 5, maxFrontNumber: 15, deliveryMethods: ['PIN'], minSellerReviewScore: 4,
    })
  })

  // 층·열은 지정석에서만, 앞번호는 좌석 형태를 골랐을 때만 보낼 수 있다. 고른 뒤 형태를 풀었는데
  // 값이 남아 있으면 422다 — 화면에서 사라진 조건이 본문에는 남는 것이 제일 알기 어렵다.
  it('좌석 형태를 풀면 층·열·앞번호도 같이 푼다', async () => {
    const requests = stubCatalog()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await openConditions(user)
    await user.click(screen.getByRole('radio', { name: '지정석' }))
    await user.type(screen.getByLabelText('층 하한'), '2')
    await user.type(screen.getByLabelText('층 상한'), '2')
    await user.type(screen.getByLabelText('열 상한'), '12')
    await user.type(screen.getByLabelText('앞번호 상한'), '15')

    await user.click(within(screen.getByRole('radiogroup', { name: '좌석 형태' })).getByRole('radio', { name: '제한 없음' }))
    expect(screen.queryByLabelText('층 하한')).toBeNull()
    expect(screen.queryByLabelText('열 상한')).toBeNull()
    expect(screen.queryByLabelText('앞번호 상한')).toBeNull()

    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(requests.some(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')).toBe(true))
    expect(sentBody(requests)).toMatchObject({ seatType: null, minFloor: null, maxFloor: null, maxRowNo: null, maxFrontNumber: null })
  })

  // 스탠딩에는 열이 없다 — `row_no`가 `RESERVED` 필수·`STANDING` NULL이다(ERD §3.6).
  it('스탠딩에는 열 범위를 그리지 않는다', async () => {
    stubCatalog()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await openConditions(user)
    await user.click(screen.getByRole('radio', { name: '스탠딩' }))

    expect(screen.queryByLabelText('열 하한')).toBeNull()
    // 앞번호는 스탠딩에서도 입력번호 상한으로 쓴다. 같이 사라지면 안 된다.
    expect(screen.getByLabelText('앞번호 하한')).toBeTruthy()
  })

  // 다른 공연의 회차를 보내면 `SESSION_NOT_IN_PERFORMANCE` 422다.
  it('공연을 바꾸면 앞 공연에서 고른 회차·등급을 버린다', async () => {
    const other = { ...performance, id: 202, title: '연극 라이프' }
    const requests: { url: string; init?: RequestInit }[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [url.includes('%EC%97%B0%EA%B7%B9') ? other : performance], nextCursor: null, hasNext: false }))
      if (url.includes('/101/sessions')) return new Response(JSON.stringify({ items: [session], nextCursor: null, hasNext: false }))
      if (url.includes('/sessions')) return new Response(JSON.stringify({ items: [], nextCursor: null, hasNext: false }))
      if (url.includes('/101/seat-grades')) return new Response(JSON.stringify(seatGrades))
      if (url.endsWith('/seat-grades')) return new Response(JSON.stringify({ ...seatGrades, performanceId: 202, grades: [] }))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/automatic-purchases')) return new Response(JSON.stringify(agent), { status: 201 })
      return new Response(null, { status: 404 })
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await openConditions(user)
    await user.click(await screen.findByRole('button', { name: /^회차/ }))
    await user.click(await screen.findByRole('button', { name: /7:00/ }))
    await user.click(await screen.findByRole('button', { name: 'VIP' }))

    await user.click(screen.getByRole('button', { name: '다른 공연 고르기' }))
    await pickPerformance(user, '연극 라이프')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    await waitFor(() => expect(requests.some(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')).toBe(true))
    expect(sentBody(requests)).toMatchObject({ performanceId: 202, sessionId: null, seatGrades: [] })
  })

  // 설계 §7.2 — 필수는 넷뿐이고 "폼이 길면 에이전트를 아무도 만들지 않는다". 선택 조건 아홉은
  // 접어 두되, 접힌 채로도 무엇을 걸었는지 읽혀야 한다.
  it('선택 조건은 접혀 있고, 고른 것은 접힌 줄에 요약으로 남는다', async () => {
    stubCatalog()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    const toggle = await screen.findByRole('button', { name: /세부 조건/ })
    expect(toggle).toHaveAttribute('aria-expanded', 'false')
    expect(toggle).toHaveTextContent('제한 없음')
    expect(screen.queryByRole('radiogroup', { name: '좌석 형태' })).toBeNull()

    await openConditions(user)
    expect(toggle).toHaveAttribute('aria-expanded', 'true')
    await user.click(screen.getByRole('radio', { name: '지정석' }))
    await user.click(await screen.findByRole('button', { name: 'VIP' }))
    await user.click(screen.getByRole('radio', { name: '4.0 이상' }))

    await user.click(toggle)
    expect(screen.queryByRole('radiogroup', { name: '좌석 형태' })).toBeNull()
    expect(toggle).toHaveTextContent('지정석 · VIP · ★4.0 이상')
  })
})

/**
 * 후보가 하나도 없는 공연에서만 구역을 직접 적는다(`AP-REG-009`). 아직 매물이 없는 공연에 미리
 * 걸어 두는 것이 에이전트의 본래 쓰임이라, 후보가 비었다고 줄을 지우면 구역을 영영 못 건다.
 */
describe('구역 직접 입력', () => {
  // 회차는 늘 일주일 뒤 저녁 7시(서울)다. 지난 회차면 만료 상한(AP-REG-003)이 지금보다 앞서 등록이 막힌다.
  const session = { id: 55, performanceId: 101, startsAt: `${new Date(Date.now() + 9 * 3_600_000 + 7 * 86_400_000).toISOString().slice(0, 10)}T19:00:00+09:00` }
  const emptyOptions = { performanceId: 101, floors: [], zones: [] }

  function stubEmptyCatalog(requests: { url: string; init?: RequestInit }[] = []) {
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [performance], nextCursor: null, hasNext: false }))
      if (url.includes('/sessions')) return new Response(JSON.stringify({ items: [session], nextCursor: null, hasNext: false }))
      if (url.endsWith('/seat-grades')) return new Response(JSON.stringify({ performanceId: 101, seatGradeParsed: false, faceValueInputRequired: true, grades: [] }))
      if (url.endsWith('/seat-options')) return new Response(JSON.stringify(emptyOptions))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/automatic-purchases')) return new Response(JSON.stringify(agent), { status: 201 })
      return new Response(null, { status: 404 })
    }))
    return requests
  }

  const sentBody = (requests: { url: string; init?: RequestInit }[]) =>
    JSON.parse(String(requests.find(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')!.init?.body))

  // 앞뒤 공백만 없애고 빈 조각·중복을 버린다. 가운데 공백과 대소문자는 판매자 표기 그대로 둔다.
  it('쉼표로 나눈 값을 칩으로 되비추고 그대로 보낸다', async () => {
    const requests = stubEmptyCatalog()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await openConditions(user)
    await user.type(await screen.findByLabelText('구역 직접 입력'), ' A 구역 , , b구역 ,A 구역')

    const echoed = within(screen.getByLabelText('적은 구역')).getAllByRole('button')
    expect(echoed.map((chip) => chip.textContent)).toEqual(['A 구역×지우기', 'b구역×지우기'])

    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(requests.some(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')).toBe(true))
    expect(sentBody(requests)).toMatchObject({ zones: ['A 구역', 'b구역'] })
  })

  it('칩을 누르면 그 값만 빠지고 입력칸도 같이 다시 쓰인다', async () => {
    stubEmptyCatalog()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await openConditions(user)
    const field = await screen.findByLabelText('구역 직접 입력')
    await user.type(field, 'A구역, B구역')
    await user.click(within(screen.getByLabelText('적은 구역')).getByRole('button', { name: /^A구역/ }))

    expect(field).toHaveValue('B구역')
  })

  // 서버도 `ZONE_INVALID`로 막지만, 접힌 칸 안의 오타 하나로 왕복할 일이 아니다.
  it('열한 개를 적으면 등록을 막는다', async () => {
    const requests = stubEmptyCatalog()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await openConditions(user)
    await user.type(await screen.findByLabelText('구역 직접 입력'), Array.from({ length: 11 }, (_, index) => `구역${index}`).join(','))

    // 누르기 전에 이미 말해 준다. 제출해야 알려 주면 접힌 칸을 다시 여는 왕복이 한 번 더 붙는다.
    expect(screen.getByText('구역은 최대 10개까지예요. 지금 11개 적었어요.')).toBeTruthy()
    expect(screen.getByLabelText('구역 직접 입력')).toHaveAttribute('aria-invalid', 'true')

    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    expect(requests.some(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')).toBe(false)
  })

  // 열 개를 적어 놓고 어느 것이 긴지 세게 하지 않는다. 어긴 값만 짚는다.
  it('30자를 넘긴 값은 그 칩만 경고색이고 문구가 몇 자인지 말한다', async () => {
    const requests = stubEmptyCatalog()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await openConditions(user)
    await user.type(await screen.findByLabelText('구역 직접 입력'), `A,${'구'.repeat(31)}`)

    expect(screen.getByText(`구역 하나는 30자까지예요. '${'구'.repeat(8)}…'가 31자예요.`)).toBeTruthy()
    const [ok, tooLong] = within(screen.getByLabelText('적은 구역')).getAllByRole('button')
    expect(ok.className).not.toContain('border-orange')
    expect(tooLong.className).toContain('border-orange')

    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    expect(requests.some(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')).toBe(false)
  })

  // 안내는 한 줄이다 — 이름만·쉼표. 글자 수·개수 한계는 어길 때만 말한다(위 두 테스트).
  // 예시가 `A구역`이 아니라 `A`인 것은 판매 등록이 저장하는 값이 그 모양이기 때문이다.
  it('이름만 쉼표로 적으라고 한 줄로 안내하고 한계는 평소 적지 않는다', async () => {
    stubEmptyCatalog()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await openConditions(user)
    expect(await screen.findByLabelText('구역 직접 입력')).toHaveAttribute('placeholder', '예: A, B, 플로어…')
    expect(screen.getByText('티켓에 적힌 구역 이름만 적어 주세요. 여러 개는 쉼표로 나눠요.')).toBeTruthy()
    expect(screen.getByText('아직 매물이 없어요. 적어 둔 구역의 매물이 올라오면 바로 잡아요.')).toBeTruthy()
    expect(screen.queryByText(/30자|10개/)).toBeNull()
  })

  // 판매 등록은 `A`로 적게 안내하므로(`withoutUnit`) `A구역`으로 걸면 정확히 일치 대조에서 빗나간다.
  it('구역으로 끝나는 값은 단위를 뗀 값을 권하고, 누를 때만 바꾼다', async () => {
    stubEmptyCatalog()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await openConditions(user)
    const field = await screen.findByLabelText('구역 직접 입력')
    await user.type(field, 'A구역, 플로어')

    expect(screen.getByText(/‘A’로 적을까요\?/)).toBeTruthy()
    expect(screen.getAllByRole('button', { name: '이걸로 바꾸기' })).toHaveLength(1)
    expect(field).toHaveValue('A구역, 플로어')
    await user.click(screen.getByRole('button', { name: '이걸로 바꾸기' }))

    expect(field).toHaveValue('A, 플로어')
    expect(screen.queryByText(/로 적을까요\?/)).toBeNull()
  })

  // 고를 수 있는 값이 있는데 적게 하면 오타가 들어온다.
  it('후보가 있는 공연에는 직접 입력 칸이 없다', async () => {
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input)
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [performance], nextCursor: null, hasNext: false }))
      if (url.includes('/sessions')) return new Response(JSON.stringify({ items: [session], nextCursor: null, hasNext: false }))
      if (url.endsWith('/seat-grades')) return new Response(JSON.stringify({ performanceId: 101, seatGradeParsed: false, faceValueInputRequired: true, grades: [] }))
      if (url.endsWith('/seat-options')) return new Response(JSON.stringify({ performanceId: 101, floors: [], zones: [{ value: 'A구역', count: 3 }] }))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      return new Response(null, { status: 404 })
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)

    await pickPerformance(user)
    await openConditions(user)
    expect(await screen.findByRole('button', { name: 'A구역' })).toBeTruthy()
    expect(screen.queryByLabelText('구역 직접 입력')).toBeNull()
  })
})

describe('티켓 상세에서 들어온 자동구매 등록', () => {
  const source = {
    listingId: 777, sellerId: 9, sellerNickname: 'test', sellerReviewScore: null, performanceId: 101, sessionId: 31,
    sessionStartsAt: '2026-09-28T14:00:00+09:00', type: 'DUTCH', seatType: 'RESERVED', seatGrade: 'VIP석', floor: 1,
    zone: 'A', rowNo: '1', seatNumbers: [1], entryNo: null, quantity: 2, sellerAttestedAdjacent: false, delivery: ['PIN'],
    faceValue: 50000, currentUnitPrice: 12000, discountRate: 76, negotiable: false, offerAvailable: false,
    minOfferedPrice: null, remainingOfferCount: null, description: null, status: 'AVAILABLE', version: 0,
    createdAt: '2026-09-23T10:00:00+09:00', pricedAt: '2026-09-23T10:00:00+09:00',
    dutch: { startPrice: 40000, floorPrice: 1000, stepAmount: 1000, stepIntervalSec: 600, startedAt: '2026-09-23T09:00:00+09:00', nextDropAt: '2026-09-23T10:10:00+09:00', nextUnitPrice: 11000 },
  }

  function stubApi(requests: { url: string; init?: RequestInit }[]) {
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.endsWith('/api/performances/101')) return new Response(JSON.stringify(performance))
      if (url.endsWith('/api/listings/777')) return new Response(JSON.stringify(source))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/automatic-purchases')) return new Response(JSON.stringify(agent), { status: 201 })
      return new Response(null, { status: 404 })
    }))
  }

  const posted = (requests: { url: string; init?: RequestInit }[]) => {
    const request = requests.find(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')
    return request && JSON.parse(String(request.init?.body))
  }

  it('매물의 공연·회차·등급·층·매수를 채워 보낸다. 구역은 보내지 않는다', async () => {
    const requests: { url: string; init?: RequestInit }[] = []
    stubApi(requests)
    const user = userEvent.setup()
    render(<MemoryRouter initialEntries={['/agents?listing=777']}><ApiAgentCreatePage /></MemoryRouter>)

    // 공연은 검색 없이 이미 골라져 있다.
    expect(await screen.findByRole('button', { name: '다른 공연 고르기' })).toBeInTheDocument()
    expect(screen.getByText('뮤지컬 데스노트')).toBeInTheDocument()
    expect(screen.queryByLabelText('공연 검색')).not.toBeInTheDocument()
    expect(screen.getByLabelText('매수')).toHaveValue(2)
    expect(screen.getByRole('checkbox', { name: /이 티켓과 같은 좌석 조건으로 찾기/ })).toBeChecked()
    expect(screen.getByText('지금 가격 12,000원')).toBeInTheDocument()

    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '9000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    await waitFor(() => expect(posted(requests)).toBeTruthy())
    const body = posted(requests)
    expect(body).toMatchObject({ performanceId: 101, sessionId: 31, seatType: 'RESERVED', seatGrades: ['VIP석'], minFloor: 1, maxFloor: 1, quantity: 2, maxUnitPrice: 9000 })
    expect(body).not.toHaveProperty('zone')
  })

  it('지금 가격 이상이면 바로 구매될 수 있다고 말하고, 좌석 조건을 풀면 제한 없이 보낸다', async () => {
    const requests: { url: string; init?: RequestInit }[] = []
    stubApi(requests)
    const user = userEvent.setup()
    render(<MemoryRouter initialEntries={['/agents?listing=777']}><ApiAgentCreatePage /></MemoryRouter>)

    await user.type(await screen.findByLabelText('장당 최대가격'), '12000')
    expect(screen.getByText('지금 가격(12,000원) 이상이라 등록하자마자 구매될 수 있어요.')).toBeInTheDocument()

    await user.click(screen.getByRole('checkbox', { name: /이 티켓과 같은 좌석 조건으로 찾기/ }))
    await pickCard(user)
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    await waitFor(() => expect(posted(requests)).toBeTruthy())
    expect(posted(requests)).toMatchObject({ performanceId: 101, sessionId: null, seatGrades: [], minFloor: null, maxFloor: null })
  })

  it('공연 상세에서 들어오면(?performance=) 공연만 채우고 좌석 조건은 비워 둔다', async () => {
    const requests: { url: string; init?: RequestInit }[] = []
    stubApi(requests)
    const user = userEvent.setup()
    render(<MemoryRouter initialEntries={['/agents/new?performance=101']}><ApiAgentCreatePage /></MemoryRouter>)

    expect(await screen.findByRole('button', { name: '다른 공연 고르기' })).toBeInTheDocument()
    expect(screen.getByText('뮤지컬 데스노트')).toBeInTheDocument()
    expect(screen.queryByRole('checkbox', { name: /같은 좌석 조건/ })).not.toBeInTheDocument()
    expect(requests.some(({ url }) => url.includes('/api/listings/'))).toBe(false)

    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '9000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(posted(requests)).toBeTruthy())
    expect(posted(requests)).toMatchObject({ performanceId: 101, sessionId: null, seatGrades: [] })
  })

  it('매물을 못 읽으면 빈 폼으로 등록을 이어 간다', async () => {
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input)
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      return new Response(JSON.stringify({ code: 'NOT_FOUND' }), { status: 404 })
    }))
    render(<MemoryRouter initialEntries={['/agents?listing=777']}><ApiAgentCreatePage /></MemoryRouter>)
    expect(await screen.findByLabelText('공연 검색')).toBeInTheDocument()
    expect(screen.queryByRole('checkbox', { name: /같은 좌석 조건/ })).not.toBeInTheDocument()
  })

  /** 이탈 경고를 보려면 되돌아갈 앞 화면과 등록 뒤 목록이 있어야 한다. */
  function renderWithHistory(path: string) {
    const router = createMemoryRouter([
      { path: '/agents', element: <p>자동구매 목록</p> },
      { path: '/listings/777', element: <p>티켓 상세</p> },
      { path: '/trade/:orderId', element: <p>주문 상세</p> },
      { path: '*', element: <ApiAgentCreatePage /> },
    ], { initialEntries: ['/listings/777', path] })
    render(<RouterProvider router={router} />)
    return router
  }

  it('미리 채운 값만 있으면 묻지 않고 바로 나간다', async () => {
    for (const path of ['/agents/new?listing=777', '/agents/new?performance=101']) {
      stubApi([])
      const router = renderWithHistory(path)
      expect(await screen.findByRole('button', { name: '다른 공연 고르기' })).toBeInTheDocument()
      await act(async () => { await router.navigate(-1) })
      expect(router.state.location.pathname).toBe('/listings/777')
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
      router.dispose()
    }
  })

  it('직접 바꾼 값이 있으면 나가기 전에 한 번 더 묻는다', async () => {
    stubApi([])
    const user = userEvent.setup()
    const router = renderWithHistory('/agents/new?listing=777')
    await user.type(await screen.findByLabelText('장당 최대가격'), '9000')
    await act(async () => { await router.navigate(-1) })
    expect(await screen.findByRole('dialog', { name: '입력 중인 내용을 삭제할까요?' })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '계속 작성' }))
    expect(router.state.location.pathname).toBe('/agents/new')
    expect(screen.getByLabelText('장당 최대가격')).toHaveValue('9,000')
    await act(async () => { await router.navigate(-1) })
    await user.click(await screen.findByRole('button', { name: '나가기' }))
    await waitFor(() => expect(router.state.location.pathname).toBe('/listings/777'))
  })

  it('등록에 성공하면 목록으로 가는 이동을 막지 않는다', async () => {
    const requests: { url: string; init?: RequestInit }[] = []
    stubApi(requests)
    const user = userEvent.setup()
    const router = renderWithHistory('/agents/new?listing=777')
    await pickCard(user)
    await user.type(await screen.findByLabelText('장당 최대가격'), '9000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    expect(await screen.findByText('자동구매 목록')).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/agents')
    expect(screen.queryByRole('dialog', { name: '입력 중인 내용을 삭제할까요?' })).not.toBeInTheDocument()
  })

  // 응답의 status는 즉시 탐색까지 끝난 값이다. 바로 결제됐는데 "등록했습니다"만 보이면 산 줄 모른다.
  it.each([
    ['DONE', 33, '/trade/33', '조건에 맞는 티켓이 있어 바로 결제했어요.'],
    ['PAYMENT_FAILED', null, '/agents?sub=ended', '조건에 맞는 티켓을 찾았지만 구매하지 못했어요. 아래에서 이유를 확인해 주세요.'],
    ['PAYMENT_PENDING', null, '/agents', '조건에 맞는 티켓을 찾아 결제 결과를 확인하고 있어요.'],
    ['ACTIVE', null, '/agents', '자동구매를 등록했습니다.'],
  ])('등록 응답이 %s면 그 결과를 알린다', async (status, orderId, destination, notice) => {
    stubApi([])
    vi.spyOn(tradeApi, 'createAutomaticPurchase').mockResolvedValue({ ...agent, status, orderId } as never)
    const user = userEvent.setup()
    const router = renderWithHistory('/agents/new?listing=777')
    await pickCard(user)
    await user.type(await screen.findByLabelText('장당 최대가격'), '9000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))

    await waitFor(() => expect(router.state.location.pathname + router.state.location.search).toBe(destination))
    expect(router.state.location.state).toEqual({ notice })
  })
})

describe('챗봇에서 넘어온 자동구매 등록', () => {
  const seatGrades = { performanceId: 101, seatGradeParsed: true, faceValueInputRequired: false, grades: [{ name: 'VIP', faceValue: 150000 }, { name: 'R', faceValue: 120000 }] }

  function stubApi(requests: { url: string; init?: RequestInit }[], zones: string[] = ['A구역']) {
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.endsWith('/api/performances/101')) return new Response(JSON.stringify(performance))
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [performance], nextCursor: null, hasNext: false }))
      if (url.includes('/sessions')) return new Response(JSON.stringify({ items: [], nextCursor: null, hasNext: false }))
      if (url.endsWith('/seat-grades')) return new Response(JSON.stringify(seatGrades))
      if (url.endsWith('/seat-options')) return new Response(JSON.stringify({ performanceId: 101, floors: [], zones: zones.map((value) => ({ value, count: 1 })) }))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/automatic-purchases')) return new Response(JSON.stringify(agent), { status: 201 })
      return new Response(null, { status: 404 })
    }))
  }

  const posted = (requests: { url: string; init?: RequestInit }[]) => {
    const request = requests.find(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')
    return request && JSON.parse(String(request.init?.body))
  }

  // 등급·구역은 서버가 준 후보에서만 고른다. 넘어온 값도 같은 규칙을 받는다 — 후보에 없는 값을
  // 채우면 어느 칩도 켜지지 않은 채 본문에만 실리는 조건이 된다.
  it('공연·매수·좌석 형태·전달 방식을 채우고, 등급·구역은 후보에 있는 것만 남기고 뺀 것을 알린다', async () => {
    const requests: { url: string; init?: RequestInit }[] = []
    stubApi(requests)
    const user = userEvent.setup()
    render(<MemoryRouter initialEntries={['/agents/new?performance=101&quantity=2&seatType=RESERVED&seatGrade=VIP&seatGrade=S&zone=A구역&zone=Z&delivery=PIN&delivery=SHIPPING']}><ApiAgentCreatePage /></MemoryRouter>)

    expect(await screen.findByRole('button', { name: '다른 공연 고르기' })).toBeInTheDocument()
    expect(screen.getByLabelText('매수')).toHaveValue(2)
    expect(await screen.findByText("'S' 등급, 'Z' 구역은 이 공연에서 고를 수 없어서 뺐어요.")).toBeInTheDocument()

    await openConditions(user)
    expect(screen.getByRole('radio', { name: '지정석' })).toBeChecked()
    expect(screen.getByRole('button', { name: 'VIP' })).toHaveAttribute('aria-pressed', 'true')
    expect(screen.getByRole('button', { name: 'A구역' })).toHaveAttribute('aria-pressed', 'true')

    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '100000')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(posted(requests)).toBeTruthy())
    expect(posted(requests)).toMatchObject({ performanceId: 101, quantity: 2, seatType: 'RESERVED', seatGrades: ['VIP'], zones: ['A구역'], deliveryMethods: ['PIN'] })
  })

  it('구역 후보가 하나도 없으면 넘어온 구역을 직접 입력 칸에 적어 둔다', async () => {
    stubApi([], [])
    const user = userEvent.setup()
    render(<MemoryRouter initialEntries={['/agents/new?performance=101&zone=A&zone=B']}><ApiAgentCreatePage /></MemoryRouter>)

    await screen.findByRole('button', { name: '다른 공연 고르기' })
    await openConditions(user)
    expect(await screen.findByLabelText('구역 직접 입력')).toHaveValue('A, B')
    expect(screen.queryByText(/고를 수 없어서 뺐어요/)).not.toBeInTheDocument()
  })

  it('공연이 정해지지 않았으면 검색어를 공연 검색칸에 채워 고르게 한다', async () => {
    const requests: { url: string; init?: RequestInit }[] = []
    stubApi(requests)
    render(<MemoryRouter initialEntries={['/agents/new?q=데스노트&quantity=99']}><ApiAgentCreatePage /></MemoryRouter>)

    expect(await screen.findByLabelText('공연 검색')).toHaveValue('데스노트')
    expect(await screen.findByRole('button', { name: /뮤지컬 데스노트/ })).toBeInTheDocument()
    // 폼 범위를 넘는 매수는 받지 않는다.
    expect(screen.getByLabelText('매수')).toHaveValue(1)
  })

  it('넘어온 값만 있으면 묻지 않고 바로 나간다', async () => {
    stubApi([])
    const router = createMemoryRouter([
      { path: '/search/chat', element: <p>챗봇</p> },
      { path: '*', element: <ApiAgentCreatePage /> },
    ], { initialEntries: ['/search/chat', '/agents/new?performance=101&quantity=2&seatGrade=VIP&zone=A구역'] })
    render(<RouterProvider router={router} />)
    await screen.findByRole('button', { name: '다른 공연 고르기' })
    await waitFor(() => expect(screen.getByText(/VIP · A구역/)).toBeInTheDocument())
    await act(async () => { await router.navigate(-1) })
    expect(router.state.location.pathname).toBe('/search/chat')
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    router.dispose()
  })
})

describe('ApiAgentListPage', () => {
  it('version 충돌이 나면 목록을 새로 받아 다음 시도가 최신 version을 쓴다', async () => {
    // 목록을 받은 뒤 다른 탭이나 자동 매칭이 version을 올린다.
    let serverVersion = 0
    const patched: (number | undefined)[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input)
      if (url.includes('/api/automatic-purchases/4821/extend')) {
        const sent = JSON.parse(String(init?.body)) as { version?: number }
        patched.push(sent.version)
        if (sent.version !== serverVersion) {
          return new Response(
            JSON.stringify({ code: 'VERSION_CONFLICT', message: '다른 곳에서 먼저 변경됐습니다.', fieldErrors: [] }),
            { status: 409, headers: { 'content-type': 'application/json' } })
        }
        return new Response(JSON.stringify({ ...agent, version: serverVersion + 1 }))
      }
      if (url.split('?')[0].endsWith('/api/automatic-purchases')) {
        return new Response(JSON.stringify({ items: [{ ...agent, version: serverVersion }], nextCursor: null, hasNext: false }))
      }
      if (url.endsWith('/api/performances/101')) return new Response(JSON.stringify(performance))
      if (url.includes('/api/performances/101/sessions')) return new Response(JSON.stringify({ items: [], nextCursor: null, hasNext: false }))
      return new Response(null, { status: 404 })
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)

    // 화면이 version 0을 들고 있는 동안 서버 쪽이 3으로 올라간다.
    await screen.findByRole('heading', { name: '뮤지컬 데스노트' })
    serverVersion = 3
    await user.click(await screen.findByRole('button', { name: '뮤지컬 데스노트 1시간 연장' }))

    // 409를 사용자에게 보여 주되, 목록은 새로 받아 둬야 한다.
    await screen.findByRole('alert')
    await waitFor(() => expect(patched).toHaveLength(1))

    // 같은 버튼을 다시 누르면 낡은 version이 아니라 방금 받아 온 version이 나가야 한다.
    await user.click(screen.getByRole('button', { name: '뮤지컬 데스노트 1시간 연장' }))
    await waitFor(() => expect(patched).toHaveLength(2))
    expect(patched[1]).toBe(3)
    expect(patched[1]).not.toBe(patched[0])
    expect(await screen.findByText(/까지 연장했습니다\.$/)).toBeInTheDocument()
  })

  it('ACTIVE 자동구매를 version과 함께 취소하고 목록을 갱신한다', async () => {
    let cancelled = false
    const requests: { url: string; init?: RequestInit }[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.includes('/api/automatic-purchases') && init?.method === 'DELETE') { cancelled = true; return new Response(JSON.stringify({ id: 4821, status: 'CANCELLED', version: 1 })) }
      if (url.split('?')[0].endsWith('/api/automatic-purchases')) return new Response(JSON.stringify({ items: cancelled ? [] : [agent], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/performances/101')) return new Response(JSON.stringify(performance))
      if (url.includes('/api/performances/101/sessions')) return new Response(JSON.stringify({ items: [], nextCursor: null, hasNext: false }))
      return new Response(null, { status: 404 })
    }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentListPage /></MemoryRouter>)

    await screen.findByRole('heading', { name: '뮤지컬 데스노트' })
    // 취소는 카드 버튼 → 확인 모달을 거친다(스와이프는 이제 없다).
    await user.click(screen.getByRole('button', { name: '뮤지컬 데스노트 자동구매 취소' }))
    await user.click(await screen.findByRole('button', { name: '취소할게요' }))
    await waitFor(() => expect(requests.some(({ url, init }) => url.includes('/api/automatic-purchases/4821?version=0') && init?.method === 'DELETE')).toBe(true))
    expect(await screen.findByText('자동구매를 취소했습니다.')).toBeInTheDocument()
    expect(screen.getByText('지금 기다리는 자동구매가 없어요')).toBeInTheDocument()
  })
})

describe('결과를 모르는 재시도가 자동구매를 두 건 만들지 않는다', () => {
  /** 첫 등록만 끊고(서버는 성공했을 수 있다) 두 번째는 통과시킨다. */
  function mockCreate(firstAttempt: () => Response | Promise<never>) {
    const requests: { url: string; init?: RequestInit }[] = []
    let posts = 0
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [performance], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/automatic-purchases') && init?.method === 'POST') {
        posts += 1
        if (posts === 1) return firstAttempt()
        return new Response(JSON.stringify(agent), { status: 201 })
      }
      return new Response(null, { status: 404 })
    }))
    return requests
  }

  async function fillAndSubmit(user: ReturnType<typeof userEvent.setup>) {
    await pickPerformance(user)
    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
    await user.clear(screen.getByLabelText('매수')); await user.type(screen.getByLabelText('매수'), '2')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
  }

  const postKeys = (requests: { url: string; init?: RequestInit }[]) => requests
    .filter(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')
    .map(({ init }) => new Headers(init?.headers).get('Idempotency-Key'))

  it.each([
    ['네트워크가 끊겼을 때', () => Promise.reject(new TypeError('Failed to fetch'))],
    ['서버가 5xx를 줬을 때', () => new Response(JSON.stringify({ code: 'INTERNAL_ERROR', message: 'nope' }), { status: 500 })],
  ])('%s 같은 멱등키로 재전송한다', async (_label, firstAttempt) => {
    const requests = mockCreate(firstAttempt as () => Response)
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)
    await fillAndSubmit(user)
    await waitFor(() => expect(postKeys(requests)).toHaveLength(1))

    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(postKeys(requests)).toHaveLength(2))
    const [first, second] = postKeys(requests)
    expect(first).toBeTruthy()
    expect(second).toBe(first)
  })

  // 만료 기준 시각을 제출 때마다 다시 읽으면 분이 넘어가는 순간 본문이 달라지고, 달라진
  // 지문이 새 멱등키를 뽑는다 — 첫 POST가 서버엔 닿았다면 자동구매가 두 건 생긴다.
  it('재시도가 분 경계를 넘어도 같은 멱등키와 같은 만료 시각을 보낸다', async () => {
    const requests = mockCreate(() => new Response(JSON.stringify({ code: 'INTERNAL_ERROR', message: 'nope' }), { status: 500 }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)
    await fillAndSubmit(user)
    await waitFor(() => expect(postKeys(requests)).toHaveLength(1))

    const realNow = Date.now.bind(Date)
    vi.spyOn(Date, 'now').mockImplementation(() => realNow() + 90_000)
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(postKeys(requests)).toHaveLength(2))

    const [first, second] = postKeys(requests)
    expect(first).toBeTruthy()
    expect(second).toBe(first)
    const expiries = requests
      .filter(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')
      .map(({ init }) => JSON.parse(String(init?.body)).expiresAt)
    expect(expiries[1]).toBe(expiries[0])
  })

  // 서버는 4xx도 키에 묶어 재생한다(trade-api §1.5). 다른 탭에서 진행 중 자동구매를 취소하고 돌아와 다시
  // 눌러도 같은 키면 저장된 409만 돌아온다.
  it('거절(4xx)된 뒤 다시 누르면 새 멱등키와 지금 기준 만료 시각을 보낸다', async () => {
    const requests = mockCreate(() => new Response(JSON.stringify({ code: 'AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE', message: 'server' }), { status: 409 }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)
    await fillAndSubmit(user)
    await waitFor(() => expect(postKeys(requests)).toHaveLength(1))

    const realNow = Date.now.bind(Date)
    vi.spyOn(Date, 'now').mockImplementation(() => realNow() + 90_000)
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(postKeys(requests)).toHaveLength(2))

    const [first, second] = postKeys(requests)
    expect(second).not.toBe(first)
    const expiries = requests
      .filter(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')
      .map(({ init }) => Date.parse(JSON.parse(String(init?.body)).expiresAt))
    expect(expiries[1]).toBeGreaterThan(expiries[0])
  })

  it('조건을 바꿔 다시 등록하면 새 멱등키를 쓴다', async () => {
    const requests = mockCreate(() => new Response(JSON.stringify({ code: 'INTERNAL_ERROR', message: 'nope' }), { status: 500 }))
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)
    await fillAndSubmit(user)
    await waitFor(() => expect(postKeys(requests)).toHaveLength(1))

    // 매수를 바꾸면 다른 자동구매다 — 같은 키를 쓰면 서버가 본문 불일치로 막는다.
    await user.clear(screen.getByLabelText('매수')); await user.type(screen.getByLabelText('매수'), '1')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(postKeys(requests)).toHaveLength(2))
    const [first, second] = postKeys(requests)
    expect(second).not.toBe(first)
  })
})

// 빠른 선택은 3시간까지뿐이었다. 설계와 AP-REG-003은 `min(now + 24h, 마지막 회차 시작)` 안에서
// 직접 고르게 한다 — 서버 422 `EXPIRES_AT_OUT_OF_RANGE`와 같은 기준으로 화면이 먼저 막는다.
describe('만료 시각 직접 선택', () => {
  const NOW = Date.parse('2026-09-25T12:00:00+09:00')

  function stub(sessions: { id: number; performanceId: number; startsAt: string }[] = []) {
    const requests: { url: string; init?: RequestInit }[] = []
    vi.spyOn(Date, 'now').mockReturnValue(NOW)
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); requests.push({ url, init })
      if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [performance], nextCursor: null, hasNext: false }))
      if (url.includes('/sessions')) return new Response(JSON.stringify({ items: sessions, nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [method], nextCursor: null, hasNext: false }))
      if (url.endsWith('/api/automatic-purchases')) return new Response(JSON.stringify(agent), { status: 201 })
      return new Response(null, { status: 404 })
    }))
    return requests
  }
  const posts = (requests: { url: string; init?: RequestInit }[]) =>
    requests.filter(({ url, init }) => url.endsWith('/api/automatic-purchases') && init?.method === 'POST')

  async function fill(user: ReturnType<typeof userEvent.setup>) {
    await pickPerformance(user)
    await pickCard(user)
    await user.type(screen.getByLabelText('장당 최대가격'), '120000')
  }
  async function pickDate(user: ReturnType<typeof userEvent.setup>, date: string) {
    await user.click(screen.getByRole('button', { name: /^만료 날짜/ }))
    await user.click(await screen.findByRole('gridcell', { name: date }))
  }
  async function pickTime(user: ReturnType<typeof userEvent.setup>, hour: string, minute: string) {
    await user.click(screen.getByRole('button', { name: /^만료 시각 선택/ }))
    const sheet = await screen.findByRole('dialog')
    await user.click(within(within(sheet).getByRole('radiogroup', { name: '시' })).getByRole('radio', { name: hour }))
    await user.click(within(within(sheet).getByRole('radiogroup', { name: '분' })).getByRole('radio', { name: minute }))
    await user.click(within(sheet).getByRole('button', { name: '확인' }))
  }

  it('날짜·시각을 골라 그 시각을 만료로 보낸다', async () => {
    const requests = stub()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)
    await fill(user)

    // 빠른 선택은 그대로 남는다. 직접 선택은 고르던 1시간 뒤(5분 격자)에서 시작한다.
    expect(screen.getByRole('radio', { name: '3시간' })).toBeInTheDocument()
    await user.click(screen.getByRole('radio', { name: '직접 선택' }))
    expect(screen.getByRole('button', { name: /^만료 날짜/ })).toHaveTextContent('9/25(금)')
    expect(screen.getByRole('button', { name: /^만료 시각 선택/ })).toHaveTextContent('13:00')
    expect(screen.getByText('지금부터 24시간 안, 2026. 9. 26. 오후 12:00까지 고를 수 있어요.')).toBeInTheDocument()

    // 달력은 오늘 앞과 상한 날짜 뒤를 누를 수 없다.
    await user.click(screen.getByRole('button', { name: /^만료 날짜/ }))
    expect(await screen.findByRole('gridcell', { name: '2026-09-27' })).toBeDisabled()
    expect(screen.getByRole('gridcell', { name: '2026-09-24' })).toBeDisabled()
    await user.click(screen.getByRole('gridcell', { name: '2026-09-26' }))
    await pickTime(user, '11', '30')
    expect(screen.getByText('2026. 9. 26. 오전 11:30에 만료')).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(posts(requests)).toHaveLength(1))
    expect(JSON.parse(String(posts(requests)[0].init?.body)).expiresAt).toBe('2026-09-26T02:30:00.000Z')
  })

  it('지금부터 24시간을 넘으면 칸 옆에 말하고 등록을 막는다', async () => {
    const requests = stub()
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)
    await fill(user)
    await user.click(screen.getByRole('radio', { name: '직접 선택' }))
    await pickDate(user, '2026-09-26')
    await pickTime(user, '12', '05')

    const group = screen.getByRole('group', { name: '만료 시각' })
    expect(within(group).getByRole('alert')).toHaveTextContent('만료는 지금부터 24시간 안으로만 고를 수 있어요.')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(within(group).getByRole('button', { name: /^만료 날짜/ })).toHaveFocus())
    expect(posts(requests)).toHaveLength(0)

    // 정확히 24시간은 받는다 — 서버 경계가 `<=`다.
    await pickTime(user, '12', '00')
    expect(within(group).queryByRole('alert')).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(posts(requests)).toHaveLength(1))
    expect(JSON.parse(String(posts(requests)[0].init?.body)).expiresAt).toBe('2026-09-26T03:00:00.000Z')
  })

  it('공연 마지막 회차가 더 이르면 그 시작이 상한이다', async () => {
    const requests = stub([
      { id: 1, performanceId: 101, startsAt: '2026-09-25T14:00:00+09:00' },
      { id: 2, performanceId: 101, startsAt: '2026-09-25T13:00:00+09:00' },
    ])
    const user = userEvent.setup()
    render(<MemoryRouter><ApiAgentCreatePage /></MemoryRouter>)
    await fill(user)

    // 빠른 선택도 같은 기준이다. 3시간 뒤는 마지막 회차(오후 2시)를 넘는다.
    await user.click(screen.getByRole('radio', { name: '3시간' }))
    const group = screen.getByRole('group', { name: '만료 시각' })
    expect(await within(group).findByRole('alert')).toHaveTextContent('공연 마지막 회차가 시작하는 2026. 9. 25. 오후 2:00까지만 기다릴 수 있어요.')
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    expect(posts(requests)).toHaveLength(0)

    await user.click(screen.getByRole('radio', { name: '직접 선택' }))
    expect(screen.getByText('공연 마지막 회차가 시작하는 2026. 9. 25. 오후 2:00까지 고를 수 있어요.')).toBeInTheDocument()
    // 3시간에서 넘어왔으니 15:00에서 시작한다 — 상한 밖이라 그대로 오류다.
    expect(within(group).getByRole('alert')).toBeInTheDocument()
    await pickTime(user, '14', '00')
    expect(within(group).queryByRole('alert')).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '자동구매 등록하기' }))
    await waitFor(() => expect(posts(requests)).toHaveLength(1))
    expect(JSON.parse(String(posts(requests)[0].init?.body)).expiresAt).toBe('2026-09-25T05:00:00.000Z')
  })
})
