import { afterEach, beforeEach, expect, it, vi } from 'vitest'

// 공개키 캐시가 모듈 수준에 산다. 테스트마다 모듈을 새로 들여야 앞 테스트의 키가
// 다음 테스트로 새지 않는다.
let push: typeof import('./pushSubscription')
beforeEach(async () => {
  vi.resetModules()
  window.localStorage.clear()
  window.localStorage.setItem('ketit.push-installation-id', 'browser-installation-1')
  push = await import('./pushSubscription')
})
afterEach(() => vi.unstubAllGlobals())

// 패딩이 필요한 base64url 공개키 — 패딩을 빼먹으면 atob가 여기서 터진다.
const PUBLIC_KEY = 'BKd0-_'

function fakeSubscription(endpoint = 'https://push.example/abc') {
  return {
    endpoint,
    toJSON: () => ({ endpoint, keys: { p256dh: 'p256dh-value', auth: 'auth-value' } }),
    unsubscribe: vi.fn(async () => true),
  }
}

/** jsdom에는 serviceWorker도 PushManager도 없다. 둘 다 직접 세운다. */
function stubBrowser(pushManager: Record<string, unknown>) {
  const registration = { pushManager }
  const serviceWorker = {
    register: vi.fn(async () => registration),
    getRegistration: vi.fn(async () => registration),
    ready: Promise.resolve(registration),
  }
  vi.stubGlobal('navigator', { serviceWorker })
  vi.stubGlobal('PushManager', class {})
  return serviceWorker
}

function stubFetch(publicKey = PUBLIC_KEY) {
  const fetcher = vi.fn(async (input: RequestInfo | URL) => {
    if (String(input).includes('/api/push/vapid-public-key')) {
      return new Response(JSON.stringify({ publicKey }))
    }
    return new Response(null, { status: 204 })
  })
  vi.stubGlobal('fetch', fetcher)
  return fetcher
}

function calls(fetcher: ReturnType<typeof stubFetch>, path: string): [string, RequestInit][] {
  return (fetcher.mock.calls as unknown as [string, RequestInit][]).filter(([url]) => url.includes(path))
}

it('serviceWorker가 없으면 UNSUPPORTED다', () => {
  vi.stubGlobal('navigator', {})
  expect(push.pushSupport()).toBe('UNSUPPORTED')
})

it('PushManager만 없으면 NEEDS_INSTALL이다 — iOS 사파리 탭이 이 모양이다', () => {
  vi.stubGlobal('navigator', { serviceWorker: {} })
  expect(push.pushSupport()).toBe('NEEDS_INSTALL')
})

it('둘 다 있으면 SUPPORTED다', () => {
  stubBrowser({})
  expect(push.pushSupport()).toBe('SUPPORTED')
})

it('권한을 거절하면 DENIED이고 구독을 서버에 등록하지 않는다', async () => {
  const subscribe = vi.fn()
  stubBrowser({ getSubscription: async () => null, subscribe })
  vi.stubGlobal('Notification', { requestPermission: async () => 'denied' })
  const fetcher = stubFetch()
  expect(await push.enablePush('token')).toBe('DENIED')
  expect(subscribe).not.toHaveBeenCalled()
  expect(calls(fetcher, '/api/push/subscriptions')).toHaveLength(0)
})

it('공개키가 빈 문자열이면 UNCONFIGURED이고 권한부터 묻지 않는다', async () => {
  const requestPermission = vi.fn()
  const subscribe = vi.fn()
  stubBrowser({ getSubscription: async () => null, subscribe })
  vi.stubGlobal('Notification', { requestPermission })
  stubFetch('')
  expect(await push.enablePush('token')).toBe('UNCONFIGURED')
  expect(requestPermission).not.toHaveBeenCalled()
  expect(subscribe).not.toHaveBeenCalled()
})

it('정상 경로에서 applicationServerKey로 구독하고 endpoint·p256dh·auth를 그 이름 그대로 보낸다', async () => {
  const subscription = fakeSubscription()
  const seen: PushSubscriptionOptionsInit[] = []
  const subscribe = vi.fn(async (options: PushSubscriptionOptionsInit) => { seen.push(options); return subscription })
  const serviceWorker = stubBrowser({ getSubscription: async () => null, subscribe })
  vi.stubGlobal('Notification', { requestPermission: async () => 'granted' })
  const fetcher = stubFetch()

  expect(await push.enablePush('token')).toBe('ENABLED')
  expect(serviceWorker.register).toHaveBeenCalledWith('/sw.js')
  expect(seen[0].userVisibleOnly).toBe(true)
  // 바이트까지 본다. 길이만 재면 -_ 치환이나 패딩이 망가져도 초록으로 지나간다.
  expect([...(seen[0].applicationServerKey as Uint8Array)]).toEqual([4, 167, 116, 251])

  const [, init] = calls(fetcher, '/api/push/subscriptions')[0]
  expect(init.method).toBe('POST')
  expect(new Headers(init.headers).get('Authorization')).toBe('Bearer token')
  expect(JSON.parse(String(init.body))).toEqual({
    endpoint: 'https://push.example/abc',
    p256dh: 'p256dh-value',
    auth: 'auth-value',
    installationId: 'browser-installation-1',
  })
})

it('이미 구독이 있으면 새로 만들지 않고 그 구독을 다시 등록한다', async () => {
  const subscribe = vi.fn()
  stubBrowser({ getSubscription: async () => fakeSubscription('https://push.example/old'), subscribe })
  const fetcher = stubFetch()
  expect(await push.enablePush('token')).toBe('ENABLED')
  expect(subscribe).not.toHaveBeenCalled()
  const [, init] = calls(fetcher, '/api/push/subscriptions')[0]
  expect(JSON.parse(String(init.body)).endpoint).toBe('https://push.example/old')
})

it('disablePush는 서버에서 해지하고 브라우저 구독도 unsubscribe한다', async () => {
  const subscription = fakeSubscription()
  stubBrowser({ getSubscription: async () => subscription })
  const fetcher = stubFetch()
  await push.disablePush('token')
  const [url, init] = calls(fetcher, '/api/push/subscriptions')[0]
  expect(String(url)).toBe('/api/push/subscriptions?endpoint=https%3A%2F%2Fpush.example%2Fabc')
  expect(init.method).toBe('DELETE')
  expect(subscription.unsubscribe).toHaveBeenCalled()
})

it('unsubscribe가 실패하면 서버 행을 지우지 않는다 — 브라우저가 정본이다', async () => {
  const subscription = fakeSubscription()
  subscription.unsubscribe = vi.fn(async () => { throw new Error('unsubscribe failed') })
  stubBrowser({ getSubscription: async () => subscription })
  const fetcher = stubFetch()
  await expect(push.disablePush('token')).rejects.toThrow('unsubscribe failed')
  expect(calls(fetcher, '/api/push/subscriptions')).toHaveLength(0)
})

it('구독이 없으면 disablePush는 아무것도 하지 않고 오류도 아니다', async () => {
  stubBrowser({ getSubscription: async () => null })
  const fetcher = stubFetch()
  await expect(push.disablePush('token')).resolves.toBeUndefined()
  expect(await push.currentSubscription()).toBeNull()
  expect(calls(fetcher, '/api/push/subscriptions')).toHaveLength(0)
})

it('키 없는 구독은 UNCONFIGURED다 — 권한은 받았으니 차단됐다고 안내하지 않는다', async () => {
  const subscription = { endpoint: 'https://push.example/abc', toJSON: () => ({ endpoint: 'https://push.example/abc', keys: {} }) }
  stubBrowser({ getSubscription: async () => subscription })
  const fetcher = stubFetch()
  expect(await push.enablePush('token')).toBe('UNCONFIGURED')
  expect(calls(fetcher, '/api/push/subscriptions')).toHaveLength(0)
})

it('warmPushKey로 미리 받아 두면 enablePush가 공개키를 다시 부르지 않는다', async () => {
  stubBrowser({ getSubscription: async () => fakeSubscription() })
  const fetcher = stubFetch()
  push.warmPushKey()
  expect(await push.enablePush('token')).toBe('ENABLED')
  expect(calls(fetcher, '/api/push/vapid-public-key')).toHaveLength(1)
})

it('미리 받기가 실패해도 그 실패를 기억하지 않는다 — 클릭 때 다시 부른다', async () => {
  stubBrowser({ getSubscription: async () => fakeSubscription() })
  vi.stubGlobal('fetch', vi.fn(async () => { throw new Error('offline') }))
  push.warmPushKey()
  await new Promise((resolve) => setTimeout(resolve, 0))
  const fetcher = stubFetch()
  expect(await push.enablePush('token')).toBe('ENABLED')
  expect(calls(fetcher, '/api/push/vapid-public-key')).toHaveLength(1)
})

// ---- 로그인·로그아웃과 기기 구독 -------------------------------------------------
// 구독은 브라우저(기기)의 것이고 서버 행은 "이 기기로 누구에게 보낼지"다. 로그아웃은 서버 행만 지워
// 다음 사람이 이 브라우저에서 앞 사람의 채팅·주문 알림을 받지 않게 하고, 로그인은 남은 브라우저
// 구독을 그 회원에게 다시 붙인다 — 권한을 다시 묻거나 새로 구독하지 않는다.

it('detachPushDevice는 서버 행만 지우고 브라우저 구독은 남긴다', async () => {
  const subscription = fakeSubscription()
  stubBrowser({ getSubscription: async () => subscription })
  const fetcher = stubFetch()
  await push.detachPushDevice('token')
  const [url, init] = calls(fetcher, '/api/push/subscriptions')[0]
  expect(String(url)).toBe('/api/push/subscriptions?endpoint=https%3A%2F%2Fpush.example%2Fabc')
  expect(init.method).toBe('DELETE')
  expect(subscription.unsubscribe).not.toHaveBeenCalled()
})

it('서버에서 떼지 못하면 브라우저 구독을 끊는다 — 다음 사람이 앞 사람 알림을 받지 않게', async () => {
  const subscription = fakeSubscription()
  stubBrowser({ getSubscription: async () => subscription })
  vi.stubGlobal('fetch', vi.fn(async () => { throw new TypeError('offline') }))
  await push.detachPushDevice('token')
  expect(subscription.unsubscribe).toHaveBeenCalled()
})

it('이미 다른 회원의 구독이면(403) 끊지 않는다 — 그 회원의 알림이다', async () => {
  const subscription = fakeSubscription()
  stubBrowser({ getSubscription: async () => subscription })
  vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ code: 'FORBIDDEN', message: '권한 없음' }), { status: 403 })))
  await push.detachPushDevice('token')
  expect(subscription.unsubscribe).not.toHaveBeenCalled()
})

it('reattachPushDevice는 남은 구독을 새 회원에게 다시 등록하고 새로 구독하지 않는다', async () => {
  const subscribe = vi.fn()
  stubBrowser({ getSubscription: async () => fakeSubscription('https://push.example/kept'), subscribe })
  const fetcher = stubFetch()
  await push.reattachPushDevice('new-token')
  expect(subscribe).not.toHaveBeenCalled()
  expect(calls(fetcher, '/api/push/vapid-public-key')).toHaveLength(0)
  const [, init] = calls(fetcher, '/api/push/subscriptions')[0]
  expect(init.method).toBe('POST')
  expect(JSON.parse(String(init.body))).toEqual({
    endpoint: 'https://push.example/kept', p256dh: 'p256dh-value', auth: 'auth-value',
    installationId: 'browser-installation-1',
  })
})

it('구독이 없으면 둘 다 아무것도 부르지 않는다', async () => {
  stubBrowser({ getSubscription: async () => null })
  const fetcher = stubFetch()
  await push.detachPushDevice('token')
  await push.reattachPushDevice('token')
  expect(fetcher).not.toHaveBeenCalled()
})
