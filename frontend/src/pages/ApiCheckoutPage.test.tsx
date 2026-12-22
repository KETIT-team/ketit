import { StrictMode } from 'react'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes, useLocation, useNavigate, useParams } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ApiCheckoutPage from './ApiCheckoutPage'
import { sessionAt } from '../features/common/datetime'

const requestPayment = vi.fn(async () => undefined)
vi.mock('../payments/tossWidget', () => ({
  mountTossWidget: vi.fn(async () => ({ requestPayment, setAmount: async () => undefined, renderPaymentMethods: async () => undefined })),
}))
vi.mock('../auth/AuthProvider', () => ({
  useAuth: () => ({ token: 'test-token', user: { id: 9, email: 'buyer@example.com', nickname: '구매자', phoneNumber: '01012345678', pointBalance }, loading: false, refreshUser: async () => undefined }),
}))
const { mountTossWidget } = await import('../payments/tossWidget')

let pointBalance = 0

const performance = { id: 214, title: '레미제라블 내한공연', genre: '뮤지컬', venueName: '블루스퀘어', posterUrl: null, startsOn: '2026-09-01', endsOn: '2026-09-30', seatScale: 1766, seatGradeParsed: true, seatGradePrices: { R: 132000 }, sessionCount: 1 }
const listing = {
  listingId: 5121, sellerId: 880, sellerNickname: '티켓요정', sellerReviewScore: 4.6,
  performanceId: 214, sessionId: 4487, sessionStartsAt: '2026-09-20T18:00:00+09:00',
  type: 'NORMAL', quantity: 1, seatType: 'RESERVED', seatGrade: 'R석', floor: 1, zone: 'F14',
  rowNo: '8', seatNumbers: [11], entryNo: null, sellerAttestedAdjacent: true,
  delivery: ['PIN'], price: 100000, faceValue: 132000, currentUnitPrice: 100000,
  discountRate: 24, negotiable: false, offerAvailable: false, minOfferedPrice: null,
  remainingOfferCount: null, dutch: null, description: '', status: 'AVAILABLE',
  version: 0, createdAt: '2026-09-01T10:00:00+09:00', pricedAt: '2026-09-03T10:00:00+09:00',
}
const card = { id: 7, issuerCode: '41', cardType: '신용', maskedNumber: '100576******8098', alias: '신한 자동결제', status: 'ACTIVE', version: 0, revocation: 'NONE' }

type Call = { url: string; init?: RequestInit }
function mockApi(options: { methods?: unknown[]; methodsFail?: boolean; purchase?: () => Response | Promise<Response>; listing?: Record<string, unknown>; payment?: Record<string, unknown> } = {}) {
  const calls: Call[] = []
  vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input); calls.push({ url, init })
    if (url.endsWith('/api/payment-methods')) {
      if (options.methodsFail) return new Response(JSON.stringify({ code: 'INTERNAL_ERROR', message: 'nope' }), { status: 500 })
      return new Response(JSON.stringify({ items: options.methods ?? [], nextCursor: null, hasNext: false }))
    }
    if (url.includes('/api/payments/') && options.payment) return new Response(JSON.stringify(options.payment))
    if (url.includes('/purchase')) return options.purchase?.() ?? new Response(JSON.stringify({ paymentId: 1, orderId: 33, orderStatus: 'PAID' }))
    if (url.includes('/api/listings/')) return new Response(JSON.stringify(options.listing ?? listing))
    if (url.includes('/api/performances/')) return new Response(JSON.stringify(performance))
    return new Response(null, { status: 404 })
  }))
  return calls
}

/** 주문 화면 자리. 결제 화면이 넘긴 완료 안내와, 뒤로 갔을 때 어디로 가는지를 본다. */
function TradeProbe() {
  const { orderId } = useParams()
  const location = useLocation()
  const navigate = useNavigate()
  return <div><p>주문 화면 {orderId}</p><p>{(location.state as { notice?: string } | null)?.notice}</p><button type="button" onClick={() => navigate(-1)}>뒤로</button></div>
}

function renderCheckout(query = '', options: { from?: string; strict?: boolean } = {}) {
  const entries = options.from ? [options.from, `/checkout/5121${query}`] : [`/checkout/5121${query}`]
  const tree = <MemoryRouter initialEntries={entries} initialIndex={entries.length - 1}><Routes>
    <Route path="/checkout/:ticketId" element={<ApiCheckoutPage />} />
    <Route path="/trade/:orderId" element={<TradeProbe />} />
    <Route path="/tickets/:ticketId" element={<p>매물 상세 화면</p>} />
  </Routes></MemoryRouter>
  return render(options.strict ? <StrictMode>{tree}</StrictMode> : tree)
}
const purchasesOf = (calls: Call[]) => calls.filter(({ url }) => url.includes('/purchase'))
const keyOf = (call: Call | undefined) => new Headers(call?.init?.headers).get('Idempotency-Key')
const payButton = () => screen.getByRole('button', { name: /결제하기/ })

beforeEach(() => vi.stubEnv('VITE_TOSS_CLIENT_KEY', 'test-client-key'))
afterEach(() => { sessionStorage.clear(); vi.unstubAllGlobals(); vi.unstubAllEnvs(); vi.mocked(mountTossWidget).mockClear(); requestPayment.mockClear(); pointBalance = 0 })

/** 선택 목록은 "변경"을 눌러야 열린다 — 결제 화면에는 고른 것 한 줄만 있다. */
const openPicker = async () => {
  await userEvent.click(await screen.findByRole('button', { name: /변경/ }))
  return screen.findByRole('dialog')
}

describe('ApiCheckoutPage 결제수단 선택', () => {
  it('등록 카드가 있으면 목록이 보이고 첫 항목이 선택돼 있다', async () => {
    mockApi({ methods: [card, { ...card, id: 8, alias: '국민 예비', issuerCode: '11' }] })
    renderCheckout()
    // 결제 화면에는 고른 카드 한 줄만 있다.
    expect(await screen.findByText('신한 자동결제')).toBeInTheDocument()
    expect(screen.queryByText('국민 예비')).not.toBeInTheDocument()

    await openPicker()
    expect(screen.getByRole('radio', { name: /신한 자동결제/ })).toBeChecked()
    expect(screen.getByRole('radio', { name: /국민 예비/ })).not.toBeChecked()
    expect(screen.getByRole('radio', { name: '다른 카드로 결제' })).not.toBeChecked()
  })

  it('등록 카드로 결제하면 paymentMethodId만 싣는다', async () => {
    const calls = mockApi({ methods: [card] })
    renderCheckout()
    await screen.findByText('신한 자동결제')
    await userEvent.click(payButton())
    await waitFor(() => expect(calls.some(({ url }) => url.includes('/purchase'))).toBe(true))
    const body = JSON.parse(String(calls.find(({ url }) => url.includes('/purchase'))!.init?.body))
    expect(body).toMatchObject({ paymentMethodId: 7, amount: 100000 })
    expect(body.paymentKey).toBeUndefined()
    expect(mountTossWidget).not.toHaveBeenCalled()
  })

  it('다른 카드로 결제를 고르면 위젯을 마운트하고 결제창을 연다', async () => {
    mockApi({ methods: [card] })
    renderCheckout()
    await screen.findByText('신한 자동결제')
    await openPicker()
    await userEvent.click(screen.getByRole('radio', { name: '다른 카드로 결제' }))
    await waitFor(() => expect(mountTossWidget).toHaveBeenCalled())
    await userEvent.click(payButton())
    await waitFor(() => expect(requestPayment).toHaveBeenCalled())
  })

  it('등록 카드가 없으면 선택 UI 없이 위젯만 보인다', async () => {
    mockApi({ methods: [] })
    renderCheckout()
    await waitFor(() => expect(mountTossWidget).toHaveBeenCalled())
    expect(screen.queryByRole('button', { name: /변경/ })).not.toBeInTheDocument()
  })

  it('목록 조회가 실패해도 위젯으로 결제할 수 있다', async () => {
    mockApi({ methodsFail: true })
    renderCheckout()
    await waitFor(() => expect(mountTossWidget).toHaveBeenCalled())
    expect(screen.getByRole('note')).toHaveTextContent('등록된 카드를 불러오지 못해')
    await userEvent.click(payButton())
    await waitFor(() => expect(requestPayment).toHaveBeenCalled())
  })

  it('거절된 카드는 목록에서 빠지고 남은 카드로 새 멱등키를 써서 결제된다', async () => {
    let attempt = 0
    const calls = mockApi({
      methods: [card, { ...card, id: 8, alias: '국민 예비', issuerCode: '11' }],
      purchase: () => (attempt++ === 0
        ? new Response(JSON.stringify({ code: 'PAYMENT_METHOD_INVALID', message: '사용할 수 없는 카드입니다.' }), { status: 409 })
        : new Response(JSON.stringify({ paymentId: 1, orderId: 33, orderStatus: 'PAID' }))),
    })
    renderCheckout()
    await screen.findByText('신한 자동결제')
    await userEvent.click(payButton())
    // 거절된 카드는 사라지고 남은 카드가 선택된다.
    await waitFor(() => expect(screen.queryByText('신한 자동결제')).not.toBeInTheDocument())
    expect(await screen.findByText('국민 예비')).toBeInTheDocument()

    await userEvent.click(payButton())
    await screen.findByText('주문 화면 33')
    const purchases = calls.filter(({ url }) => url.includes('/purchase'))
    expect(purchases).toHaveLength(2)
    expect(JSON.parse(String(purchases[1].init?.body))).toMatchObject({ paymentMethodId: 8 })
    // 결제 경로가 바뀌면 본문이 바뀐다 — 같은 키로 보내면 서버가 409 IDEMPOTENCY_KEY_REUSED로 막는다.
    const keys = purchases.map(({ init }) => new Headers(init?.headers).get('Idempotency-Key'))
    expect(keys[0]).toBeTruthy()
    expect(keys[1]).not.toBe(keys[0])
  })

  it('마지막 카드가 거절되면 위젯 경로로 떨어진다', async () => {
    mockApi({
      methods: [card],
      purchase: () => new Response(JSON.stringify({ code: 'PAYMENT_METHOD_INVALID', message: '사용할 수 없는 카드입니다.' }), { status: 409 }),
    })
    renderCheckout()
    await screen.findByText('신한 자동결제')
    await userEvent.click(payButton())
    await waitFor(() => expect(mountTossWidget).toHaveBeenCalled())
    expect(screen.queryByText('신한 자동결제')).not.toBeInTheDocument()
    expect(payButton()).toBeEnabled()
  })

  it('결과 미확정(503) 뒤 카드를 바꾸면 새 멱등키를 쓴다', async () => {
    const calls = mockApi({
      methods: [card, { ...card, id: 8, alias: '국민 예비', issuerCode: '11' }],
      purchase: () => new Response(JSON.stringify({ code: 'PROVIDER_RESULT_UNKNOWN', message: '결과 확인 중입니다.' }), { status: 503 }),
    })
    renderCheckout()
    await screen.findByText('신한 자동결제')
    await userEvent.click(payButton())
    await waitFor(() => expect(calls.filter(({ url }) => url.includes('/purchase'))).toHaveLength(1))
    // 503은 시도를 버리지 않는다 — 본문이 바뀌는데 키가 그대로면 409 IDEMPOTENCY_KEY_REUSED다.
    await openPicker()
    await userEvent.click(screen.getByRole('radio', { name: /국민 예비/ }))
    await userEvent.click(payButton())
    await waitFor(() => expect(calls.filter(({ url }) => url.includes('/purchase'))).toHaveLength(2))
    const purchases = calls.filter(({ url }) => url.includes('/purchase'))
    expect(JSON.parse(String(purchases[1].init?.body))).toMatchObject({ paymentMethodId: 8 })
    const keys = purchases.map(({ init }) => new Headers(init?.headers).get('Idempotency-Key'))
    expect(keys[1]).not.toBe(keys[0])
  })

  it('가격이 바뀌어 거절되면 매물을 다시 읽는다', async () => {
    // 더치 단가는 시간의 함수라 사용자가 고칠 수 없다. 화면을 그대로 두면 같은 거절만 반복된다.
    const calls = mockApi({ methods: [card], purchase: () => new Response(JSON.stringify({ code: 'PRICE_CHANGED', message: '가격이 변경되었습니다. 현재 장당 가격은 96000원입니다.' }), { status: 409 }) })
    renderCheckout()
    await userEvent.click(await screen.findByRole('button', { name: /결제하기/ }))

    await screen.findByText(/가격이 변경되었습니다/)
    await waitFor(() => expect(calls.filter((call) => /\/api\/listings\/5121$/.test(call.url))).toHaveLength(2))
  })

  it('확정된 거절(422)은 다음 시도에서 새 멱등키를 쓴다', async () => {
    const calls = mockApi({
      methods: [card],
      purchase: () => new Response(JSON.stringify({ code: 'PAYMENT_DECLINED', message: '카드사가 거절했습니다.' }), { status: 422 }),
    })
    renderCheckout()
    await screen.findByText('신한 자동결제')
    await userEvent.click(payButton())
    await waitFor(() => expect(calls.filter(({ url }) => url.includes('/purchase'))).toHaveLength(1))
    await userEvent.click(payButton())
    await waitFor(() => expect(calls.filter(({ url }) => url.includes('/purchase'))).toHaveLength(2))
    const keys = calls.filter(({ url }) => url.includes('/purchase')).map(({ init }) => new Headers(init?.headers).get('Idempotency-Key'))
    expect(keys[1]).not.toBe(keys[0])
  })

  it('결과를 모르는 시도를 다시 보내도 같은 멱등키를 쓴다', async () => {
    const calls = mockApi({
      methods: [card],
      // 승인 결과 미확정은 503이다(ErrorCode.PROVIDER_RESULT_UNKNOWN). 서버는 5xx를 멱등 레코드에 저장하지 않는다.
      purchase: () => new Response(JSON.stringify({ code: 'PROVIDER_RESULT_UNKNOWN', message: '결과 확인 중입니다.' }), { status: 503 }),
    })
    renderCheckout()
    await screen.findByText('신한 자동결제')
    await userEvent.click(payButton())
    await waitFor(() => expect(calls.filter(({ url }) => url.includes('/purchase'))).toHaveLength(1))
    await userEvent.click(payButton())
    await waitFor(() => expect(calls.filter(({ url }) => url.includes('/purchase'))).toHaveLength(2))
    const keys = calls.filter(({ url }) => url.includes('/purchase')).map(({ init }) => new Headers(init?.headers).get('Idempotency-Key'))
    expect(keys[0]).toBeTruthy()
    expect(keys[1]).toBe(keys[0])
  })

  it('같은 키의 앞 결제가 실패로 끝났다는 답이면 실패를 말하고 다음 결제는 새 멱등키를 쓴다', async () => {
    // 5xx 뒤 같은 키로 다시 사면 서버는 앞 결제의 상태를 202로 돌려준다(trade-api §1.5). 그 상태가 실패면
    // 같은 키를 지켜 봐야 같은 실패만 재생된다.
    const calls = mockApi({
      methods: [card],
      purchase: () => new Response(JSON.stringify({ paymentId: 9, orderId: null, orderStatus: null }), { status: 202 }),
      payment: { id: 9, state: 'FAILED', orderId: null, nextAction: '카드 승인이 거절되었습니다. 카드를 확인하고 다시 시도해 주세요.' },
    })
    renderCheckout()
    await screen.findByText('신한 자동결제')
    await userEvent.click(payButton())
    expect(await screen.findByText('결제가 완료되지 않았어요')).toBeInTheDocument()
    expect(screen.queryByText('결제 결과 확인 중')).not.toBeInTheDocument()
    await userEvent.click(payButton())
    await waitFor(() => expect(calls.filter(({ url }) => url.includes('/purchase'))).toHaveLength(2))
    const keys = calls.filter(({ url }) => url.includes('/purchase')).map(({ init }) => new Headers(init?.headers).get('Idempotency-Key'))
    expect(keys[1]).not.toBe(keys[0])
  })

  it('카드 금액이 0이면 선택 UI도 위젯도 없다', async () => {
    pointBalance = 200000
    mockApi({ methods: [card] })
    renderCheckout('?pointsUsed=200000')
    expect(await screen.findByRole('button', { name: '포인트로 전액 결제하기' })).toBeEnabled()
    expect(screen.queryByRole('button', { name: /변경/ })).not.toBeInTheDocument()
    expect(mountTossWidget).not.toHaveBeenCalled()
  })
})

describe('위젯에서 돌아왔는데 매물 상세를 못 읽을 때', () => {
  const attempt = {
    orderId: 'attempt-key-1', listingId: 5121, offerId: null, deliveryMethod: 'PIN',
    pointsUsed: 0, amount: 100000, unitPrice: 100000, source: 'widget',
  }
  const callback = '?paymentKey=tviva20260919&orderId=attempt-key-1&amount=100000'

  /** 매물 상세만 끊고 나머지는 정상으로 둔다. 회차 경과·판매자 숨김이면 404가 정상 경로다. */
  function mockDetailBroken(status: number, purchase?: () => Response) {
    const calls: Call[] = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); calls.push({ url, init })
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [], nextCursor: null, hasNext: false }))
      if (url.includes('/purchase')) return purchase?.() ?? new Response(JSON.stringify({ paymentId: 1, orderId: 33, orderStatus: 'PAID' }))
      if (url.includes('/api/listings/')) return new Response(JSON.stringify({ code: 'LISTING_NOT_FOUND', message: '없음' }), { status })
      if (url.includes('/api/performances/')) return new Response(JSON.stringify(performance))
      return new Response(null, { status: 404 })
    }))
    return calls
  }

  beforeEach(() => sessionStorage.setItem('ketit.checkout.attempt', JSON.stringify(attempt)))

  // 예전에는 콜백으로 돌아와도 `결제 결과 확인하기`를 한 번 더 눌러야 주문이 생겼다(S15P21B105-359).
  // 카드 인증을 마친 사람이 그 버튼을 누르지 않고 떠나면 주문 없이 인증만 남는다 — 이제 자동으로 확인한다.
  it.each([[404], [500]])('상세가 %i여도 누르지 않고 시도 기록의 매물로 주문을 만든다', async (status) => {
    const calls = mockDetailBroken(status)
    renderCheckout(callback)
    expect(await screen.findByText('주문 화면 33')).toBeInTheDocument()
    const purchases = purchasesOf(calls)
    expect(purchases).toHaveLength(1)
    expect(purchases[0].url).toContain('/api/listings/5121/purchase')
    expect(JSON.parse(String(purchases[0].init?.body))).toMatchObject({ paymentKey: 'tviva20260919', amount: 100000 })
    // 멱등키는 시도 기록의 orderId 그대로여야 재시도가 주문을 두 번 만들지 않는다.
    expect(keyOf(purchases[0])).toBe('attempt-key-1')
    expect(sessionStorage.getItem('ketit.checkout.attempt')).toBeNull()
  })

  it('자동 확인 중에는 확인 버튼 대신 진행 중이라고 말한다', async () => {
    let answer!: (response: Response) => void
    mockDetailBroken(404, () => new Promise<Response>((resolve) => { answer = resolve }) as unknown as Response)
    renderCheckout(callback)
    expect(await screen.findByText('서버에서 승인 결과를 확인하고 있어요…')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '결제 결과 확인하기' })).not.toBeInTheDocument()
    await waitFor(() => expect(typeof answer).toBe('function'))
    expect(screen.getByText('서버에서 승인 결과를 확인하고 있어요…')).toBeInTheDocument()
    answer(new Response(JSON.stringify({ paymentId: 1, orderId: 33, orderStatus: 'PAID' })))
    expect(await screen.findByText('주문 화면 33')).toBeInTheDocument()
  })

  it('StrictMode의 이중 effect에서도 확인 요청은 한 번이다', async () => {
    const calls = mockDetailBroken(404)
    renderCheckout(callback, { strict: true })
    await screen.findByText('주문 화면 33')
    expect(purchasesOf(calls)).toHaveLength(1)
  })

  it('결과를 모르는 실패(5xx) 뒤에만 버튼이 나오고 같은 키로 다시 확인한다', async () => {
    let attempt = 0
    const calls = mockDetailBroken(404, () => (attempt++ === 0
      ? new Response(JSON.stringify({ code: 'INTERNAL_ERROR', message: 'nope' }), { status: 500 })
      : new Response(JSON.stringify({ paymentId: 1, orderId: 33, orderStatus: 'PAID' }))))
    renderCheckout(callback)
    await userEvent.click(await screen.findByRole('button', { name: '결제 결과 확인하기' }))
    await screen.findByText('주문 화면 33')
    const purchases = purchasesOf(calls)
    expect(purchases).toHaveLength(2)
    expect(keyOf(purchases[1])).toBe(keyOf(purchases[0]))
  })

  it('확정된 거절(4xx) 뒤에는 같은 거절이 재생될 뿐이라 버튼을 두지 않는다', async () => {
    const calls = mockDetailBroken(404, () => new Response(JSON.stringify({ code: 'LISTING_NOT_AVAILABLE', message: '이미 판매된 매물입니다.' }), { status: 409 }))
    renderCheckout(callback)
    expect(await screen.findByText('결제를 처리하지 못했어요.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '결제 결과 확인하기' })).not.toBeInTheDocument()
    // 콜백은 돌아온 순간의 시도로 대조한다 — 거절이 시도를 지웠다고 "일치하지 않습니다"로 바뀌지 않는다.
    expect(screen.queryByText(/결제 정보가 현재 주문과 일치하지 않습니다/)).not.toBeInTheDocument()
    expect(purchasesOf(calls)).toHaveLength(1)
  })

  it('콜백이 시도 기록과 안 맞으면 승인 확인 버튼도 결제 요청도 없다', async () => {
    const calls = mockDetailBroken(404)
    renderCheckout('?paymentKey=fake&orderId=남의키&amount=100000')
    await waitFor(() => expect(calls.some((call) => call.url.includes('/api/listings/'))).toBe(true))
    expect(screen.queryByRole('button', { name: '결제 결과 확인하기' })).not.toBeInTheDocument()
    expect(calls.some((call) => call.url.includes('/purchase'))).toBe(false)
    // 지금은 홈으로 튕긴다. 안내 없는 이 이동은 별건이다(실제 API 모드 감사 FE #10).
  })
})

describe('위젯에서 돌아와 결제가 끝났을 때', () => {
  const attempt = {
    orderId: 'attempt-key-2', listingId: 5121, offerId: null, deliveryMethod: 'PIN',
    pointsUsed: 0, amount: 100000, unitPrice: 100000, source: 'widget',
  }
  const callback = '?deliveryMethod=PIN&pointsUsed=0&paymentKey=tviva20260920&orderId=attempt-key-2&amount=100000'

  beforeEach(() => sessionStorage.setItem('ketit.checkout.attempt', JSON.stringify(attempt)))

  it('주문 화면으로 바꿔 가며 완료 안내를 넘기고, 뒤로 가면 콜백 주소가 아니라 그 전 화면이다', async () => {
    // 완료 화면을 이 페이지 state로만 그리면 새로고침·뒤로에 콜백 쿼리만 남아 불일치 경고가 떴다.
    const calls = mockApi({ methods: [] })
    renderCheckout(callback, { from: '/tickets/5121' })
    expect(await screen.findByText('주문 화면 33')).toBeInTheDocument()
    expect(screen.getByText('안전결제가 완료됐어요.')).toBeInTheDocument()
    expect(purchasesOf(calls)).toHaveLength(1)
    await userEvent.click(screen.getByRole('button', { name: '뒤로' }))
    expect(await screen.findByText('매물 상세 화면')).toBeInTheDocument()
  })

  it('확정된 거절이면 콜백 쿼리를 걷고 새 키로 다시 결제할 수 있게 한다', async () => {
    const calls = mockApi({ methods: [], purchase: () => new Response(JSON.stringify({ code: 'PAYMENT_DECLINED', message: '카드사가 거절했습니다.' }), { status: 422 }) })
    renderCheckout(callback)
    expect(await screen.findByText('결제를 처리하지 못했어요.')).toBeInTheDocument()
    expect(screen.queryByText(/결제 정보가 현재 주문과 일치하지 않습니다/)).not.toBeInTheDocument()
    await waitFor(() => expect(payButton()).toBeEnabled())
    await userEvent.click(payButton())
    await waitFor(() => expect(requestPayment).toHaveBeenCalled())
    const [{ orderId }] = requestPayment.mock.calls[0] as unknown as [{ orderId: string }]
    expect(orderId).not.toBe('attempt-key-2')
    expect(purchasesOf(calls)).toHaveLength(1)
  })
})

describe('결제창에서 실패·취소로 돌아왔을 때', () => {
  const attempt = {
    orderId: 'failed-key-1', listingId: 5121, offerId: null, deliveryMethod: 'PIN',
    pointsUsed: 0, amount: 100000, unitPrice: 100000, source: 'widget',
  }
  const failCallback = `?deliveryMethod=PIN&pointsUsed=0&code=PAY_PROCESS_CANCELED&message=${encodeURIComponent('사용자에 의해 결제가 취소되었습니다.')}&orderId=failed-key-1`

  beforeEach(() => sessionStorage.setItem('ketit.checkout.attempt', JSON.stringify(attempt)))

  it('토스가 준 사유를 보여 주고 결제 버튼을 다시 띄운다', async () => {
    mockApi({ methods: [] })
    renderCheckout(failCallback)
    expect(await screen.findByRole('alert')).toHaveTextContent('사용자에 의해 결제가 취소되었습니다. 청구되지 않았으니 다시 결제할 수 있어요.')
    await waitFor(() => expect(payButton()).toBeEnabled())
  })

  it('사유가 없으면 일반 문구를 보여 준다', async () => {
    mockApi({ methods: [] })
    renderCheckout('?code=UNKNOWN&orderId=failed-key-1')
    expect(await screen.findByRole('alert')).toHaveTextContent('결제가 취소됐거나 실패했어요.')
  })

  it('다시 결제하면 새 주문번호로 결제창을 열고 지난 실패 안내를 걷는다', async () => {
    mockApi({ methods: [] })
    renderCheckout(failCallback)
    await waitFor(() => expect(payButton()).toBeEnabled())
    await userEvent.click(payButton())
    await waitFor(() => expect(requestPayment).toHaveBeenCalled())
    const [{ orderId, failUrl }] = requestPayment.mock.calls[0] as unknown as [{ orderId: string; failUrl: string }]
    expect(orderId).not.toBe('failed-key-1')
    expect(failUrl).not.toContain('code=')
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('등록 카드로 다시 결제해도 실패한 시도의 키를 쓰지 않는다', async () => {
    const calls = mockApi({ methods: [card] })
    sessionStorage.setItem('ketit.checkout.attempt', JSON.stringify({ ...attempt, source: 7 }))
    renderCheckout(failCallback)
    await screen.findByText('신한 자동결제')
    await userEvent.click(payButton())
    await screen.findByText('주문 화면 33')
    const purchase = calls.find((call) => call.url.includes('/purchase'))
    expect(new Headers(purchase?.init?.headers).get('Idempotency-Key')).not.toBe('failed-key-1')
  })
})

describe('결제 화면 요약', () => {
  it('상세와 같은 표기로 회차 일시와 좌석을 보여 준다', async () => {
    mockApi()
    renderCheckout()
    const summary = (await screen.findByRole('heading', { name: '레미제라블 내한공연' })).closest('section')!
    // 회차가 여럿인 공연에서 제목·등급만으로는 어느 회차·자리를 사는지 알 수 없었다.
    expect(within(summary).getByText(sessionAt(listing.sessionStartsAt))).toBeInTheDocument()
    expect(within(summary).getByText('R석 1층 F14구역 8열 11번')).toBeInTheDocument()
    expect(within(summary).getByText('전량 1매')).toBeInTheDocument()
  })

  it('스탠딩은 입장번호를 보여 준다', async () => {
    const standing = { ...listing, seatType: 'STANDING', seatGrade: '스탠딩', floor: null, zone: null, rowNo: null, seatNumbers: null, entryNo: [120, 121], quantity: 2 }
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input)
      if (url.endsWith('/api/payment-methods')) return new Response(JSON.stringify({ items: [], nextCursor: null, hasNext: false }))
      if (url.includes('/api/listings/')) return new Response(JSON.stringify(standing))
      if (url.includes('/api/performances/')) return new Response(JSON.stringify(performance))
      return new Response(null, { status: 404 })
    }))
    renderCheckout()
    expect(await screen.findByText('스탠딩 · 입장번호 120, 121')).toBeInTheDocument()
    expect(screen.getByText('전량 2매')).toBeInTheDocument()
  })
})

describe('살 수 없는 매물', () => {
  it.each([['SOLD', '판매 완료'], ['RESERVED', '예약 중'], ['PAYMENT_PENDING', '결제 진행 중'], ['SUSPENDED_BY_POLICY', '판매 중지']])('%s이면 결제 버튼 대신 상세와 같은 안내와 상세 링크를 둔다', async (status, label) => {
    const calls = mockApi({ methods: [card], listing: { ...listing, status } })
    renderCheckout()
    expect(await screen.findByText(`현재 ${label} 상태라 구매할 수 없어요.`)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '매물 상세로 가기' })).toHaveAttribute('href', '/tickets/5121')
    expect(screen.queryByRole('button', { name: /결제하기/ })).not.toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: '결제수단' })).not.toBeInTheDocument()
    expect(mountTossWidget).not.toHaveBeenCalled()
    expect(purchasesOf(calls)).toHaveLength(0)
  })
})

describe('포인트 칸', () => {
  it('비울 수 있고 비우면 0포인트로 계산한다', async () => {
    pointBalance = 50000
    mockApi({ methods: [card] })
    renderCheckout('?pointsUsed=3000')
    const input = await screen.findByRole('textbox', { name: '사용할 포인트' })
    expect(input).toHaveValue('3,000')
    await userEvent.clear(input)
    expect(input).toHaveValue('')
    expect(payButton()).toHaveTextContent('100,000원 결제하기')
  })

  it('천 단위로 끊어 보여 주고 사용 가능한 만큼만 받는다', async () => {
    pointBalance = 20000
    mockApi({ methods: [card] })
    renderCheckout()
    const input = await screen.findByRole('textbox', { name: '사용할 포인트' })
    expect(input).toHaveAttribute('inputmode', 'numeric')
    await userEvent.type(input, '12345')
    expect(input).toHaveValue('12,345')
    expect(payButton()).toHaveTextContent('87,655원 결제하기')
    await userEvent.type(input, '9')
    expect(input).toHaveValue('20,000')
  })
})

describe('결제 버튼 문구', () => {
  it('등록 카드로 내는 중에는 결제창이 아니라 결제하는 중이라고 말한다', async () => {
    let answer!: (response: Response) => void
    mockApi({ methods: [card], purchase: () => new Promise<Response>((resolve) => { answer = resolve }) })
    renderCheckout()
    await screen.findByText('신한 자동결제')
    await userEvent.click(payButton())
    expect(await screen.findByRole('button', { name: '결제하는 중…' })).toBeDisabled()
    answer(new Response(JSON.stringify({ paymentId: 1, orderId: 33, orderStatus: 'PAID' })))
    expect(await screen.findByText('주문 화면 33')).toBeInTheDocument()
  })

  it('결제창이 준비되기 전에는 누를 수 없는 이유를 한 줄 적는다', async () => {
    let ready!: () => void
    vi.mocked(mountTossWidget).mockImplementationOnce(() => new Promise((resolve) => {
      ready = () => resolve({ requestPayment, setAmount: async () => undefined, renderPaymentMethods: async () => undefined } as unknown as Awaited<ReturnType<typeof mountTossWidget>>)
    }))
    mockApi({ methods: [] })
    renderCheckout()
    expect(await screen.findByText('결제창을 준비하고 있어요')).toBeInTheDocument()
    expect(payButton()).toBeDisabled()
    // 준비 문구는 주문을 읽는 동안에도 뜬다. 결제창 요청이 나간 뒤에야 ready가 생긴다.
    await waitFor(() => expect(mountTossWidget).toHaveBeenCalled())
    ready()
    await waitFor(() => expect(payButton()).toBeEnabled())
    expect(screen.queryByText('결제창을 준비하고 있어요')).not.toBeInTheDocument()
  })
})
