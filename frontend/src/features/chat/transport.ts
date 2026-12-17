import { Client, type StompSubscription } from '@stomp/stompjs'
import type { ChatMessage } from '../../api/chat'
import { parseMessageEvent } from './messages'
export type ConnectionState = 'connecting' | 'connected' | 'disconnected' | 'failed' | 'preview'
export type ChatTransport = (token: string, roomId: number, callbacks: { message: (message: ChatMessage) => void; connected: () => void; state: (state: ConnectionState) => void }) => () => void
/** 서버가 30초 동안 확인 신호를 받지 못해 끊었다. 권한 거절과 달리 다시 붙으면 된다(offer-chat-api.md §5.1). */
export const isHeartbeatTimeout = (frame: { headers?: Record<string, string> }) => frame.headers?.message === 'Session closed.'
const hidden = () => document.visibilityState === 'hidden'
// Notifications only. Three unsuccessful connection attempts, then pause until the tab is visible again,
// the network comes back online, or the user retries. A STOMP ERROR (e.g. authorization) never resumes on its own,
// except a heartbeat timeout. A hidden page does not reconnect until it is shown.
export const connectChat: ChatTransport = (token, roomId, callbacks) => {
  const url = new URL(import.meta.env.VITE_API_BASE_URL || window.location.origin, window.location.origin)
  url.pathname = '/ws-chat'; url.search = ''; url.hash = ''; url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
  let disposed = false
  let failures = 0
  let paused = false
  let connected = false
  let subscription: StompSubscription | undefined
  const client = new Client({ brokerURL: url.toString(), connectHeaders: { Authorization: `Bearer ${token}` }, reconnectDelay: 3000, connectionTimeout: 10000 })
  const fail = (resumable: boolean) => { if (disposed) return; paused = resumable; callbacks.state('failed'); client.reconnectDelay = 0; void client.deactivate() }
  // Only a paused client restarts; one that is connecting, retrying, or connected is left alone.
  const resume = () => {
    if (disposed || !paused || hidden()) return
    paused = false; failures = 0; client.reconnectDelay = 3000
    callbacks.state('disconnected'); client.activate()
  }
  const join = () => {
    subscription?.unsubscribe()
    subscription = client.subscribe(`/sub/chat-rooms/${roomId}`, frame => { const message = parseMessageEvent(frame.body, roomId); if (!disposed && message) callbacks.message(message) })
    callbacks.connected()
  }
  // 서버는 방을 구독 중인 사람에게 푸시를 보내지 않는다(OFFER-CHAT-012). 화면을 가린 동안에는 구독을 풀어 푸시를
  // 받고, 다시 보이면 구독한 뒤 그사이 메시지를 REST로 채운다.
  const onVisibility = () => {
    if (disposed) return
    if (hidden()) { if (connected) subscription?.unsubscribe(); subscription = undefined }
    else if (paused) resume()
    else if (connected && !subscription) join()
  }
  window.addEventListener('online', resume)
  document.addEventListener('visibilitychange', onVisibility)
  client.onConnect = () => {
    if (disposed) return
    failures = 0; connected = true
    callbacks.state('connected')
    if (!hidden()) join()
  }
  client.onWebSocketClose = () => { subscription = undefined; connected = false; if (disposed || client.reconnectDelay === 0) return; if (++failures >= 3 || hidden()) fail(true); else callbacks.state('disconnected') }
  client.onStompError = frame => { if (!isHeartbeatTimeout(frame)) fail(false) }
  callbacks.state('connecting')
  client.activate()
  return () => { disposed = true; window.removeEventListener('online', resume); document.removeEventListener('visibilitychange', onVisibility); if (client.connected) subscription?.unsubscribe(); void client.deactivate() }
}
export const previewTransport: ChatTransport = (_token, _room, callbacks) => {
  callbacks.state('preview')
  return () => undefined
}
