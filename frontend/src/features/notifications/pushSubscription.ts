import { accountApi } from '../../api/account'
import { ApiError } from '../../api/client'

export type PushSupport = 'SUPPORTED' | 'NEEDS_INSTALL' | 'UNSUPPORTED'
export type PushEnableResult = 'ENABLED' | 'DENIED' | 'UNCONFIGURED'

/**
 * 서비스워커 지원과 PushManager 지원을 따로 본다. 둘을 합쳐 판정하면
 * iOS 사파리 탭(서비스워커는 있고 PushManager만 없다)을 '미지원'으로
 * 뭉뚱그려 '홈 화면에 추가하면 된다'고 안내할 말을 잃는다.
 */
export function pushSupport(): PushSupport {
  if (!('serviceWorker' in navigator)) return 'UNSUPPORTED'
  if (!('PushManager' in window)) return 'NEEDS_INSTALL'
  return 'SUPPORTED'
}

/**
 * 알림 권한의 현재 값. 권유 카드는 'default'일 때만 뜬다 — 이미 허용했거나 거절한 사용자에게
 * 다시 켜라고 권하면, 누를 수 있는데 아무 일도 일어나지 않는 버튼이 된다.
 */
export function pushPermission(): NotificationPermission {
  if (pushSupport() !== 'SUPPORTED' || !('Notification' in window)) return 'denied'
  return Notification.permission
}

/** base64url 공개키를 applicationServerKey가 요구하는 바이트열로 바꾼다. 빼먹으면 subscribe가 조용히 실패한다. */
function toApplicationServerKey(base64url: string): Uint8Array<ArrayBuffer> {
  const padded = base64url + '='.repeat((4 - (base64url.length % 4)) % 4)
  const raw = atob(padded.replace(/-/g, '+').replace(/_/g, '/'))
  const bytes = new Uint8Array(raw.length)
  for (let i = 0; i < raw.length; i += 1) bytes[i] = raw.charCodeAt(i)
  return bytes
}

/**
 * 공개키 요청을 한 번만 하고 기억한다. Notification.requestPermission()은 사용자
 * 클릭의 활성화 창 안에서 불러야 하는데, 앞에 네트워크 왕복이 끼면 그 창이 먼저
 * 닫힌다 — WebKit은 NotAllowedError로 거절하고 사용자는 영문 모를 안내만 본다.
 */
let keyPromise: Promise<string> | null = null
const installationKey = 'ketit.push-installation-id'

function installationId(): string {
  const existing = window.localStorage.getItem(installationKey)
  if (existing) return existing
  const created = crypto.randomUUID()
  window.localStorage.setItem(installationKey, created)
  return created
}

function vapidKey(): Promise<string> {
  if (!keyPromise) {
    const pending = accountApi.vapidPublicKey().then(({ publicKey }) => publicKey)
    // 실패까지 기억하면 정작 사용자가 눌렀을 때 같은 실패를 재생한다. 실패는 잊는다.
    pending.catch(() => { if (keyPromise === pending) keyPromise = null })
    keyPromise = pending
  }
  return keyPromise
}

/** 화면이 뜰 때 미리 받아 둔다. 클릭 시점에는 캐시에서 즉시 풀리게 하는 것이 목적이다. */
export function warmPushKey(): void {
  if (pushSupport() !== 'SUPPORTED') return
  void vapidKey().catch(() => {})
}

export async function currentSubscription(): Promise<PushSubscription | null> {
  if (pushSupport() !== 'SUPPORTED') return null
  const registration = await navigator.serviceWorker.getRegistration()
  return (await registration?.pushManager.getSubscription()) ?? null
}

export async function enablePush(token: string): Promise<PushEnableResult> {
  // 미지원 브라우저는 오류가 아니라 그냥 켜지지 않은 상태다. 판정은 pushSupport()가 따로 준다.
  if (pushSupport() !== 'SUPPORTED') return 'DENIED'
  // 공개키가 먼저다. 키 없는 환경에서 사용자에게 알림 권한부터 요구하지 않는다.
  const publicKey = await vapidKey()
  if (!publicKey) return 'UNCONFIGURED'

  const registration = await navigator.serviceWorker.register('/sw.js')
  // register()는 등록이 생기면 바로 끝난다. 첫 방문에서는 워커가 아직 installing이라
  // 여기서 기다리지 않으면 subscribe()가 'no active Service Worker'로 거절된다.
  await navigator.serviceWorker.ready
  // 같은 키로 다시 subscribe해도 브라우저는 같은 구독을 주지만, 한 번 더 묻지 않는 편이
  // 빠르고 권한 대화가 뜨지 않는다.
  // 기존 구독의 applicationServerKey가 지금 공개키와 같은지 보지 않는다. 개발↔운영
  // 전환이나 키 교체 뒤에는 옛 키로 만든 구독을 그대로 재등록해 푸시가 조용히 실패한다.
  // 그때는 subscription.options.applicationServerKey 바이트를 비교해 다르면
  // unsubscribe() 후 다시 subscribe하도록 올린다.
  let subscription = await registration.pushManager.getSubscription()
  if (!subscription) {
    if ((await Notification.requestPermission()) !== 'granted') return 'DENIED'
    subscription = await registration.pushManager.subscribe({
      userVisibleOnly: true,
      applicationServerKey: toApplicationServerKey(publicKey),
    })
  }

  // toJSON()은 {endpoint, keys:{p256dh, auth}}를 준다. 서버 DTO는 평평한 세 필드다.
  const { endpoint, keys } = subscription.toJSON()
  // 키가 없으면 서버에 넣어도 절대 전송되지 않는 죽은 행이 된다. 켜졌다고 답하지 않는다.
  // 권한은 실제로 받았으므로 '차단됨'이 아니다 — 브라우저 설정을 열라고 안내해봐야 소용없다.
  if (!keys?.p256dh || !keys.auth) return 'UNCONFIGURED'
  await accountApi.registerPushSubscription(token, {
    endpoint: endpoint ?? subscription.endpoint,
    p256dh: keys.p256dh,
    auth: keys.auth,
    installationId: installationId(),
  })
  return 'ENABLED'
}

export async function disablePush(token: string): Promise<void> {
  const subscription = await currentSubscription()
  if (!subscription) return
  // 브라우저가 정본이다. 서버를 먼저 지우면 unsubscribe()가 실패했을 때 토글이 영영 ON으로
  // 남아 사용자가 끌 수 없다. 반대로 남은 서버 행은 푸시 서비스가 410을 주면 정리된다.
  await subscription.unsubscribe()
  await accountApi.unregisterPushSubscription(token, subscription.endpoint)
}

/**
 * 로그아웃 때 이 브라우저를 그 회원에게서 뗀다. 서버 행만 지우고 브라우저 구독은 남긴다.
 * 서버에서 떼지 못했으면(오프라인·토큰 만료) 브라우저 구독을 끊는다. 알림을 다시 켜는 번거로움보다 다음 사람이
 * 앞 사람의 알림을 받는 쪽이 나쁘다. 남은 서버 행은 푸시 서비스가 410을 주면 정리된다.
 *
 * <p>남기는 이유: 구독은 기기의 것이고, 지우면 다시 켤 때 권한 대화와 사용자 클릭이 필요하다
 * (사파리는 클릭 없이 구독을 만들지 못한다). 떼지 않으면 같은 브라우저로 다음에 로그인한 사람이
 * 앞 사람의 채팅·주문 알림을 받는다 — 서버 행이 아직 앞 사람 것이기 때문이다.
 */
export async function detachPushDevice(token: string): Promise<void> {
  const subscription = await currentSubscription()
  if (!subscription) return
  try {
    await accountApi.unregisterPushSubscription(token, subscription.endpoint)
  } catch (error) {
    // 403은 이미 다른 회원의 구독이라는 뜻이다(다른 탭에서 로그인). 끊으면 그 회원의 알림이 멈춘다.
    if (error instanceof ApiError && error.status === 403) return
    await subscription.unsubscribe()
  }
}

/**
 * 로그인 때 남아 있는 브라우저 구독을 그 회원에게 다시 붙인다. 구독이 없으면 아무것도 하지 않는다 —
 * 새 구독은 사용자가 켤 때만 만든다(`PushToggle`·`PushPrompt`). 같은 endpoint 재등록은 소유자를
 * 바꾸는 멱등 호출이다(`ACC-PUSH-001`). 비밀번호 재설정으로 지워진 자기 기기도 여기서 돌아온다.
 */
export async function reattachPushDevice(token: string): Promise<void> {
  const subscription = await currentSubscription()
  if (!subscription) return
  const { endpoint, keys } = subscription.toJSON()
  if (!keys?.p256dh || !keys.auth) return
  await accountApi.registerPushSubscription(token, {
    endpoint: endpoint ?? subscription.endpoint,
    p256dh: keys.p256dh,
    auth: keys.auth,
    installationId: installationId(),
  })
}
