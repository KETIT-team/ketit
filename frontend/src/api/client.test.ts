import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, apiRequest, configureAuthRefresh, refreshAuthSession } from './client'

afterEach(() => {
  configureAuthRefresh(null)
  vi.unstubAllGlobals()
})

describe('apiRequest error contract', () => {
  it('rejects a successful response that is not valid JSON', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('<html>app</html>', {
      status: 200,
      headers: { 'Content-Type': 'text/html' },
    })))

    await expect(apiRequest('/api/account/login')).rejects.toMatchObject({
      code: 'INVALID_RESPONSE',
    })
  })

  it('preserves backend fieldErrors and exposes a field message', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({
      code: 'VALIDATION_FAILED',
      message: '입력값을 확인해주세요.',
      fieldErrors: [{ field: 'price', code: 'MIN', message: '가격은 1,000원 이상이어야 합니다.' }],
    }), { status: 422, headers: { 'Content-Type': 'application/json' } })))

    const error = await apiRequest('/api/listings').catch((cause: unknown) => cause)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).fieldMessage('price')).toBe('가격은 1,000원 이상이어야 합니다.')
  })

  it('refreshes once for concurrent 401 responses and retries each request once', async () => {
    const fetchMock = vi.fn(async (_url: string, init?: RequestInit) => {
      const authorization = new Headers(init?.headers).get('Authorization')
      return authorization === 'Bearer new-token'
        ? new Response(JSON.stringify({ ok: true }), { status: 200 })
        : new Response(JSON.stringify({ code: 'UNAUTHENTICATED', message: '만료', fieldErrors: [] }), { status: 401 })
    })
    vi.stubGlobal('fetch', fetchMock)
    const refresh = vi.fn().mockResolvedValue('new-token')
    configureAuthRefresh(refresh)

    const [first, second] = await Promise.all([
      apiRequest<{ ok: boolean }>('/api/one', { token: 'old-token' }),
      apiRequest<{ ok: boolean }>('/api/two', { token: 'old-token' }),
    ])

    expect(first.ok).toBe(true)
    expect(second.ok).toBe(true)
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(fetchMock).toHaveBeenCalledTimes(4)
  })

  it('refreshes the session but never automatically replays a mutation after 401', async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify({
      code: 'UNAUTHENTICATED', message: '만료', fieldErrors: [],
    }), { status: 401 }))
    vi.stubGlobal('fetch', fetchMock)
    const refresh = vi.fn().mockResolvedValue('new-token')
    configureAuthRefresh(refresh)

    await expect(apiRequest('/api/orders/9107/confirm', {
      method: 'POST', token: 'old-token', body: { version: 0 },
    })).rejects.toMatchObject({
      status: 401,
      code: 'AUTH_REFRESHED_RETRY_REQUIRED',
    })

    expect(refresh).toHaveBeenCalledTimes(1)
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it.each(['PATCH', 'PUT', 'DELETE'])('does not replay a %s mutation after refreshing', async (method) => {
    const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify({ code: 'UNAUTHENTICATED' }), { status: 401 }))
    vi.stubGlobal('fetch', fetchMock)
    configureAuthRefresh(vi.fn().mockResolvedValue('new-token'))

    await expect(apiRequest('/api/resource/1', { method, token: 'old-token' })).rejects.toMatchObject({
      code: 'AUTH_REFRESHED_RETRY_REQUIRED',
    })
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('shares one refresh between a timer request and a concurrent 401 response', async () => {
    const fetchMock = vi.fn(async (_url: string, init?: RequestInit) => {
      const authorization = new Headers(init?.headers).get('Authorization')
      return authorization === 'Bearer new-token'
        ? new Response(JSON.stringify({ ok: true }), { status: 200 })
        : new Response(JSON.stringify({ code: 'UNAUTHENTICATED', message: '만료', fieldErrors: [] }), { status: 401 })
    })
    vi.stubGlobal('fetch', fetchMock)
    let release!: (token: string) => void
    const refresh = vi.fn(() => new Promise<string>((resolve) => { release = resolve }))
    configureAuthRefresh(refresh)

    const timerRefresh = refreshAuthSession()
    const request = apiRequest<{ ok: boolean }>('/api/orders', { token: 'old-token' })
    await vi.waitFor(() => expect(refresh).toHaveBeenCalledTimes(1))
    release('new-token')

    await expect(timerRefresh).resolves.toBe('new-token')
    await expect(request).resolves.toEqual({ ok: true })
    expect(refresh).toHaveBeenCalledTimes(1)
  })

  it('releases the shared promise after a transient refresh failure', async () => {
    const refresh = vi.fn()
      .mockRejectedValueOnce(new ApiError(0, 'NETWORK_ERROR', '네트워크 오류'))
      .mockResolvedValueOnce('recovered-token')
    configureAuthRefresh(refresh)

    await expect(refreshAuthSession()).rejects.toMatchObject({ code: 'NETWORK_ERROR' })
    await expect(refreshAuthSession()).resolves.toBe('recovered-token')
    expect(refresh).toHaveBeenCalledTimes(2)
  })
})

describe('공통 오류 문구', () => {
  // 서버 메시지를 덮는 문구는 그 코드가 나오는 모든 화면에 맞아야 한다.
  it('주문 상태 충돌은 문제 신고 화면만의 말이 아니다', () => {
    // ORDER_NOT_MUTABLE은 수령·전달·구매확정 등 주문 상태를 바꾸는 모든 명령이 낸다.
    expect(new ApiError(409, 'ORDER_NOT_MUTABLE', '지금은 이 주문의 상태를 바꿀 수 없습니다.').userMessage).not.toMatch(/문제 신고/)
  })

  it('제공자 결과 미확정은 결제 문구가 아니다', () => {
    // 이 503은 정산 계좌 1원 인증과 카드 등록에서만 나온다. 구매는 미확정이면 202다.
    expect(new ApiError(503, 'PROVIDER_RESULT_UNKNOWN', '인증 결과를 확인하지 못했습니다.').userMessage).not.toMatch(/결제/)
  })
})
