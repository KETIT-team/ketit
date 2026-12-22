import { useEffect } from 'react'
import { Client } from '@stomp/stompjs'
import { USE_MOCK_API } from '../../config/runtime'
import { isHeartbeatTimeout } from '../chat/transport'

/** Notifications only invalidate REST data; they never grant payment or mutation rights. */
export function useOfferUpdates(token: string | null, destinations: string, refresh: () => void) {
  useEffect(() => {
    const timer = window.setInterval(refresh, 15000)
    window.addEventListener('focus', refresh)
    window.addEventListener('online', refresh)
    return () => { window.clearInterval(timer); window.removeEventListener('focus', refresh); window.removeEventListener('online', refresh) }
  }, [refresh])
  useEffect(() => {
    if (USE_MOCK_API || !token || !destinations) return
    const base = new URL(import.meta.env.VITE_API_BASE_URL || window.location.origin, window.location.origin)
    base.pathname = '/ws-chat'; base.search = ''; base.hash = ''
    base.protocol = base.protocol === 'https:' ? 'wss:' : 'ws:'
    const client = new Client({ brokerURL: base.toString(), connectHeaders: { Authorization: `Bearer ${token}` }, reconnectDelay: 5000, connectionTimeout: 10000 })
    let failures = 0
    let stopped = false
    /**
     * 더 두드리지 않는다. 이 화면은 소켓이 유일한 통로가 아니라 위 effect의 15초 폴링이
     * 갱신을 계속 맡으므로, 끊는다고 화면이 멈추지는 않는다.
     */
    const stop = () => {
      if (stopped) return
      stopped = true
      client.reconnectDelay = 0
      void client.deactivate()
    }
    client.onConnect = () => {
      failures = 0
      for (const destination of destinations.split('|')) client.subscribe(destination, refresh)
      refresh()
    }
    // 끊김은 일시적일 수 있으니 세 번까지 다시 붙어 본다(transport.ts와 같은 상한).
    client.onWebSocketClose = () => { if (!stopped && ++failures >= 3) stop() }
    // STOMP ERROR 프레임은 서버가 거절한 것이다(토큰 만료·구독 권한 없음). 다시 붙어도 같은
    // 거절이 오므로 즉시 끊는다. 여기에 refresh를 걸어 두면 5초마다 REST 재조회와 소켓
    // 재연결이 화면을 열어 둔 내내 무한히 반복된다. 확인 신호가 늦어 끊긴 것만은 거절이 아니라 다시 붙는다.
    client.onStompError = frame => { if (!isHeartbeatTimeout(frame)) stop() }
    void client.activate()
    return () => { stopped = true; void client.deactivate() }
  }, [token, destinations, refresh])
}
