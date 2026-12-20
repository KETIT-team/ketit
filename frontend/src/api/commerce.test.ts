import { afterEach, expect, it, vi } from 'vitest'
import { listingApi, tradeApi } from './commerce'

afterEach(() => vi.unstubAllGlobals())

it('구매 내역을 인증 사용자 기준으로 최대 100건 조회한다', async () => {
  const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify({ items: [], nextCursor: null, hasNext: false })))
  vi.stubGlobal('fetch', fetchMock)

  await tradeApi.orders('buyer-token', { limit: 100 })

  const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit]
  expect(url).toBe('/api/orders?limit=100')
  expect(new Headers(init.headers).get('Authorization')).toBe('Bearer buyer-token')
})

it('판매 관리에서 공개 매물과 숨긴 매물을 서버 필터로 구분한다', async () => {
  const fetchMock = vi.fn().mockImplementation(() => Promise.resolve(new Response(JSON.stringify({ items: [], nextCursor: null, pricedAt: '2026-09-18T12:00:00+09:00' }))))
  vi.stubGlobal('fetch', fetchMock)

  await listingApi.mine('seller-token', { deleted: false, limit: 100 })
  await listingApi.mine('seller-token', { deleted: true, limit: 100 })

  expect(fetchMock.mock.calls[0][0]).toBe('/api/listings/mine?deleted=false&limit=100')
  expect(fetchMock.mock.calls[1][0]).toBe('/api/listings/mine?deleted=true&limit=100')
})

it('판매 내역은 판매자 주문 전용 API에서 조회한다', async () => {
  const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify({ items: [], nextCursor: null, hasNext: false })))
  vi.stubGlobal('fetch', fetchMock)

  await tradeApi.sellerOrders('seller-token', { limit: 100 })

  const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit]
  expect(url).toBe('/api/seller/orders?limit=100')
  expect(new Headers(init.headers).get('Authorization')).toBe('Bearer seller-token')
})

it('응답을 잃은 구매확정·판매자 취소를 다시 누르면 같은 멱등키를 보내 원 응답을 재생받는다', async () => {
  // 새 키로 보내면 서버에는 별개 요청이라, 첫 요청이 이미 버전을 올렸을 때 409 VERSION_CONFLICT를 받는다.
  const fetchMock = vi.fn().mockImplementation(() => Promise.resolve(new Response(JSON.stringify({ id: 9107 }))))
  vi.stubGlobal('fetch', fetchMock)
  const keyOf = (call: number) => new Headers((fetchMock.mock.calls[call] as [string, RequestInit])[1].headers).get('Idempotency-Key')

  await tradeApi.confirmOrder('t', 9107, 3)
  await tradeApi.confirmOrder('t', 9107, 3)
  await tradeApi.confirmOrder('t', 9107, 4)
  await tradeApi.cancelOrder('t', 9107, 3, '좌석 착오')
  await tradeApi.cancelOrder('t', 9107, 3, '좌석 착오')
  await tradeApi.cancelOrder('t', 9107, 3, '다른 사유')

  expect(keyOf(0)).toBe(keyOf(1))
  // 버전이 바뀌면 다른 명령이다 — 같은 키면 앞 버전의 응답을 재생받는다.
  expect(keyOf(2)).not.toBe(keyOf(0))
  expect(keyOf(3)).toBe(keyOf(4))
  expect(keyOf(3)).not.toBe(keyOf(0))
  // 사유를 고치면 본문이 달라진다. 같은 키로 보내면 409 IDEMPOTENCY_KEY_REUSED다.
  expect(keyOf(5)).not.toBe(keyOf(3))
})
