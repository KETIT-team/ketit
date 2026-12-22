import { afterEach, describe, expect, it, vi } from 'vitest'
import { configureAuthRefresh } from '../../api'
import { adminReviewApi, type Command } from './api'

const respond = (body: unknown, status = 200) => {
  const fetcher = vi.fn().mockImplementation(async () => new Response(JSON.stringify(body), { status }))
  vi.stubGlobal('fetch', fetcher)
  return fetcher
}
const settle: Command = { type: 'reconcile', outcome: 'FAILED', guard: { orderVersion: 2 }, round: '2026-08-30T09:01:12+09:00' }

afterEach(() => { vi.unstubAllGlobals(); configureAuthRefresh(null) })

describe('관리자 확인 목록 HTTP 계약', () => {
  it('종류마다 자기 경로를 서버가 준 커서로 읽는다', async () => {
    const page = { items: [{ penaltyId: 61 }], nextCursor: null, hasNext: false }
    const fetcher = respond(page)
    expect(await adminReviewApi.list('token', 'penalties', 'opaque')).toEqual(page)
    expect(fetcher.mock.calls[0][0]).toBe('/api/admin/penalties/review-required?cursor=opaque&limit=20')
  })

  it.each([{ items: [{ id: 1 }], nextCursor: null, hasNext: false }, { items: [], nextCursor: null, hasNext: true }, []])('계약과 다른 응답을 지어내지 않는다 %j', async payload => {
    respond(payload)
    await expect(adminReviewApi.list('token', 'settlements')).rejects.toMatchObject({ code: 'INVALID_RESPONSE' })
  })

  it('판정은 필요한 version 하나와 근거만 보내고, 401이어도 저절로 다시 보내지 않는다', async () => {
    const refresh = vi.fn().mockResolvedValue('new-token'); configureAuthRefresh(refresh)
    const fetcher = respond({ code: 'UNAUTHENTICATED' }, 401)
    await expect(adminReviewApi.act('token', 'settlements', 771, settle, '거래 내역에 없음')).rejects.toMatchObject({ status: 401 })
    expect(fetcher).toHaveBeenCalledTimes(1); expect(refresh).not.toHaveBeenCalled()
    expect(fetcher.mock.calls[0][0]).toBe('/api/admin/settlements/771/reconcile')
    expect(JSON.parse(fetcher.mock.calls[0][1].body)).toEqual({ orderVersion: 2, outcome: 'FAILED', note: '거래 내역에 없음' })
  })

  it('환불 재시도는 outcome 없이 retry로 간다', async () => {
    const fetcher = respond({ state: 'REQUESTED' })
    await adminReviewApi.act('token', 'refunds', 512, { type: 'retry', guard: { listingVersion: 3 }, round: null }, '매입 마감 해소')
    expect(fetcher.mock.calls[0][0]).toBe('/api/admin/refunds/512/retry')
    expect(JSON.parse(fetcher.mock.calls[0][1].body)).toEqual({ listingVersion: 3, note: '매입 마감 해소' })
  })

  it('응답을 잃고 다시 누르면 같은 키, 다시 보낸 뒤 또 확인 대기로 오면 새 키다', async () => {
    const fetcher = respond({ state: 'FAILED' })
    const act = (round: string) => adminReviewApi.act('token', 'settlements', 771, { ...settle, round }, '거래 내역에 없음')
    await act('2026-08-30T09:01:12+09:00'); await act('2026-08-30T09:01:12+09:00'); await act('2026-08-31T09:05:00+09:00')
    const keys = fetcher.mock.calls.map(call => call[1].headers.get('Idempotency-Key'))
    expect(keys[1]).toBe(keys[0])
    // 정산 판정은 주문 version을 올리지 않는다. 키가 같으면 서버가 지난번 응답을 재생하고 아무 일도 하지 않는다.
    expect(keys[2]).not.toBe(keys[0])
  })
})
