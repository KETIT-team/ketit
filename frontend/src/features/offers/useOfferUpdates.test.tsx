import { act, renderHook } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { Client } from '@stomp/stompjs'
import { useOfferUpdates } from './useOfferUpdates'

vi.mock('../../config/runtime', () => ({ USE_MOCK_API: false }))
vi.mock('@stomp/stompjs', () => ({ Client: vi.fn(function(this: Record<string, unknown>, config: unknown) { Object.assign(this, { config, subscribe: vi.fn(), activate: vi.fn(), deactivate: vi.fn() }) }) }))
afterEach(() => { vi.clearAllMocks(); vi.useRealTimers() })
describe('offer notifications', () => {
  it('authenticates STOMP, refetches on events and reconnects, disposes old subscriptions on token change', () => {
    const refresh = vi.fn()
    const { rerender, unmount } = renderHook(({ token }) => useOfferUpdates(token, '/sub/price-offers/1|/sub/price-offers/2', refresh), { initialProps: { token: 'first' } })
    const first = vi.mocked(Client).mock.instances[0]
    expect(Client).toHaveBeenCalledWith(expect.objectContaining({ connectHeaders: { Authorization: 'Bearer first' } }))
    act(() => first.onConnect({} as never))
    expect(first.subscribe).toHaveBeenCalledWith('/sub/price-offers/1', refresh)
    act(() => vi.mocked(first.subscribe).mock.calls[0][1]({} as never))
    act(() => first.onConnect({} as never))
    expect(refresh).toHaveBeenCalledTimes(3)
    rerender({ token: 'second' })
    expect(first.deactivate).toHaveBeenCalledTimes(1)
    expect(Client).toHaveBeenLastCalledWith(expect.objectContaining({ connectHeaders: { Authorization: 'Bearer second' } }))
    unmount()
    expect(vi.mocked(Client).mock.instances[1].deactivate).toHaveBeenCalledTimes(1)
  })
  it('서버가 구독을 거절하면 다시 붙지 않는다 — 5초마다 무한 재연결하지 않는다', () => {
    const refresh = vi.fn()
    renderHook(() => useOfferUpdates('expired', '/sub/price-offers/1', refresh))
    const client = vi.mocked(Client).mock.instances[0]

    // 토큰 만료·구독 권한 없음으로 STOMP ERROR 프레임이 온다. 다시 붙어도 같은 거절이다.
    act(() => client.onStompError({} as never))

    expect(client.deactivate).toHaveBeenCalledTimes(1)
    // reconnectDelay가 남아 있으면 stompjs가 5초 뒤 알아서 다시 붙는다.
    expect(client.reconnectDelay).toBe(0)
    // 거절을 refresh로 받던 것이 원인이었다 — 그게 남아 있으면 재조회도 무한이 된다.
    expect(refresh).not.toHaveBeenCalled()
  })

  it('확인 신호가 늦어 서버가 끊은 것은 거절이 아니므로 다시 붙는다', () => {
    renderHook(() => useOfferUpdates('token', '/sub/price-offers/1', vi.fn()))
    const client = vi.mocked(Client).mock.instances[0]

    act(() => client.onStompError({ headers: { message: 'Session closed.' } } as never))
    act(() => client.onWebSocketClose({} as never))

    // 멈추지 않으면 stompjs가 reconnectDelay 뒤에 알아서 다시 붙는다.
    expect(client.deactivate).not.toHaveBeenCalled()
    expect(client.reconnectDelay).not.toBe(0)
  })

  it('끊김은 세 번까지 다시 붙어 보고 그 다음에 포기한다', () => {
    const refresh = vi.fn()
    renderHook(() => useOfferUpdates('token', '/sub/price-offers/1', refresh))
    const client = vi.mocked(Client).mock.instances[0]

    act(() => client.onWebSocketClose({} as never))
    act(() => client.onWebSocketClose({} as never))
    // 두 번까지는 stompjs의 자동 재연결에 맡긴다.
    expect(client.deactivate).not.toHaveBeenCalled()

    act(() => client.onWebSocketClose({} as never))
    expect(client.deactivate).toHaveBeenCalledTimes(1)
    expect(client.reconnectDelay).toBe(0)
  })

  it('한 번 붙고 나면 실패 횟수가 초기화된다 — 오래 열어 둔 화면이 끊기지 않는다', () => {
    const refresh = vi.fn()
    renderHook(() => useOfferUpdates('token', '/sub/price-offers/1', refresh))
    const client = vi.mocked(Client).mock.instances[0]

    act(() => client.onWebSocketClose({} as never))
    act(() => client.onWebSocketClose({} as never))
    act(() => client.onConnect({} as never))

    // 재연결에 성공했으므로 다음 끊김은 1회째다.
    act(() => client.onWebSocketClose({} as never))
    act(() => client.onWebSocketClose({} as never))
    expect(client.deactivate).not.toHaveBeenCalled()
  })

  it('recovers with polling and focus while no socket can be used', () => {
    vi.useFakeTimers()
    const refresh = vi.fn()
    const { unmount } = renderHook(() => useOfferUpdates(null, '', refresh))
    act(() => { vi.advanceTimersByTime(15000); window.dispatchEvent(new Event('focus')); window.dispatchEvent(new Event('online')) })
    expect(refresh).toHaveBeenCalledTimes(3)
    expect(Client).not.toHaveBeenCalled()
    unmount()
    act(() => { vi.advanceTimersByTime(15000); window.dispatchEvent(new Event('focus')) })
    expect(refresh).toHaveBeenCalledTimes(3)
  })
})
