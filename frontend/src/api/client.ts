// 테스트는 환경변수와 무관하게 상대 경로를 쓴다(`config/runtime.ts`와 같은 규칙).
// 실제 API를 확인하려고 .env.local에 VITE_API_BASE_URL을 두면, 그것만으로
// 경로를 단정하는 테스트 스물세 개가 깨졌다 — 검증 수단이 개인 설정에 흔들리면 안 된다.
export const API_BASE_URL =
  import.meta.env.MODE === 'test'
    ? ''
    : (import.meta.env.VITE_API_BASE_URL ?? '').replace(/\/$/, '')

export type ApiErrorBody = {
  code?: string
  message?: string
  fieldErrors?: ApiFieldError[]
}

export type ApiFieldError = { field: string; code: string; message: string }

const errorMessages: Record<string, string> = {
  UNAUTHENTICATED: '로그인이 만료되었습니다. 다시 로그인해주세요.',
  FORBIDDEN: '이 작업을 수행할 권한이 없습니다.',
  VERSION_CONFLICT: '다른 곳에서 정보가 변경되었습니다. 최신 내용을 다시 불러와주세요.',
  PRICE_CHANGED: '결제 중 가격이 변경되었습니다. 최신 가격을 확인해주세요.',
  LISTING_NOT_AVAILABLE: '다른 구매자가 먼저 구매했거나 현재 구매할 수 없는 매물입니다.',
  SELF_PURCHASE_FORBIDDEN: '본인이 등록한 매물은 구매할 수 없습니다.',
  RESERVATION_EXPIRED: '제안가 결제 예약 시간이 만료되었습니다.',
  PRICE_OFFER_NOT_PAYABLE: '현재 결제할 수 없는 가격제안입니다.',
  PAYMENT_DECLINED: '카드 승인이 거절되었습니다. 결제수단을 확인해주세요.',
  POINTS_INSUFFICIENT: '쓸 수 있는 포인트가 모자랍니다. 결과를 확인 중인 결제에 쓴 포인트는 그 결제가 끝날 때까지 쓸 수 없습니다.',
  AMOUNT_MISMATCH: '결제 금액이 변경되었습니다. 결제 정보를 다시 확인해주세요.',
  // 이 503은 정산 계좌 1원 인증과 카드 등록에서만 나온다(구매는 미확정이면 202다). 화면마다 제 문구로 덮는다.
  PROVIDER_RESULT_UNKNOWN: '처리 결과를 확인하고 있습니다. 같은 내용을 바꾸지 말고 잠시 후 다시 확인해주세요.',
  // 수령·전달·구매확정·문제 신고 등 주문 상태를 바꾸는 모든 명령이 낸다. 문제 신고 화면은 제 문구를 쓴다.
  ORDER_NOT_MUTABLE: '지금 주문 상태에서는 할 수 없는 작업입니다. 주문을 다시 불러와 확인해주세요.',
  AUTO_CONFIRM_PASSED: '문제 신고 가능 기한이 지났습니다.',
  SETTLEMENT_ALREADY_TRANSFERRED: '판매자 정산이 완료되어 문제 신고를 접수할 수 없습니다.',
  DISPUTE_ALREADY_OPEN: '이미 검토 중인 문제 신고가 있습니다.',
  DISPUTE_ALREADY_RESOLVED: '이미 처리가 끝난 문제 신고입니다.',
  EVIDENCE_TYPE_NOT_ALLOWED: '증빙은 JPEG·PNG 이미지 또는 MP4 영상만 등록할 수 있습니다.',
  EVIDENCE_TOO_MANY: '증빙 이미지는 최대 3장까지 등록할 수 있습니다.',
  VIDEO_TOO_MANY: '증빙 영상은 최대 1개까지 등록할 수 있습니다.',
  EVIDENCE_TOO_LARGE: '증빙 파일의 용량 제한을 확인해주세요.',
  VIDEO_TOO_LONG: '증빙 영상은 30초 이하만 등록할 수 있습니다.',
  AUTH_REFRESHED_RETRY_REQUIRED: '로그인 상태를 갱신했습니다. 변경 내용을 확인한 뒤 다시 시도해주세요.',
  RATE_LIMITED: '요청이 너무 많습니다. 잠시 후 다시 시도해주세요.',
  NETWORK_ERROR: '서버에 연결할 수 없습니다. 잠시 후 다시 시도해주세요.',
}

export class ApiError extends Error {
  readonly status: number
  readonly code: string
  readonly fieldErrors: ApiFieldError[]

  constructor(
    status: number,
    code: string,
    message: string,
    fieldErrors: ApiFieldError[] = [],
  ) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.fieldErrors = fieldErrors
  }

  get userMessage(): string {
    return errorMessages[this.code] ?? this.message
  }

  fieldMessage(field: string): string | undefined {
    return this.fieldErrors.find((item) => item.field === field)?.message
  }
}

export type Page<T> = { items: T[]; nextCursor: string | null; hasNext: boolean }
export type QueryValue = string | number | boolean | null | undefined | readonly (string | number)[]

export function toQuery(params: Record<string, QueryValue>): string {
  const query = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value === undefined || value === null || value === '') continue
    if (Array.isArray(value)) {
      if (value.length) query.set(key, value.join(','))
    } else {
      query.set(key, String(value))
    }
  }
  const serialized = query.toString()
  return serialized ? `?${serialized}` : ''
}

export function createIdempotencyKey(): string {
  return globalThis.crypto?.randomUUID?.() ?? `${Date.now()}-${Math.random().toString(36).slice(2)}`
}

export type MutationKey = { fingerprint: string; key: string } | null

/**
 * 같은 내용으로 다시 보내면 같은 멱등키를 쓴다.
 *
 * 결과를 모르는 요청(네트워크 끊김·5xx)을 새 키로 재전송하면 서버에는 그것이 별개 요청이라
 * 생성 API의 경우 같은 것이 두 번 만들어진다. 본문 지문이 바뀌었을 때만 키를 새로 뽑는다.
 */
export function mutationKey(ref: { current: MutationKey }, value: object): string {
  const fingerprint = JSON.stringify(value)
  if (!ref.current || ref.current.fingerprint !== fingerprint) ref.current = { fingerprint, key: createIdempotencyKey() }
  return ref.current.key
}

/**
 * 기존 리소스에 보내는 명령의 멱등키를 내용에서 만든다.
 *
 * 같은 리소스에 같은 명령을 같은 본문(버전 포함)으로 다시 보내면 같은 키다. 응답을 잃고 다시 누른 요청이
 * 원 응답을 재생받는다 — 새 키면 서버에는 별개 요청이라, 첫 요청이 이미 버전을 올렸을 때 409
 * VERSION_CONFLICT를 받는다. 성공한 변경은 버전을 올리므로 다음 명령은 저절로 새 키가 되고, 본문이 바뀌면
 * (다른 사유) 키도 바뀌어 409 IDEMPOTENCY_KEY_REUSED가 나지 않는다. 컴포넌트가 키를 들고 있지 않아도 되고
 * 새로고침해도 같은 키다. 서버 범위에 회원·경로·리소스가 들어가므로(trade-api §1.5) 그 셋은 키에 넣지 않아도 된다.
 */
export function commandKey(command: string, body: object): string {
  const text = JSON.stringify(body)
  let hash = 0x811c9dc5
  for (let i = 0; i < text.length; i += 1) {
    hash ^= text.charCodeAt(i)
    hash = Math.imul(hash, 0x01000193) >>> 0
  }
  return `${command}-${hash.toString(16).padStart(8, '0')}-${text.length}`
}

type RequestOptions = Omit<RequestInit, 'body'> & {
  body?: unknown
  token?: string | null
  idempotencyKey?: string
  skipAuthRefresh?: boolean
}

type RefreshAccessToken = () => Promise<string | null>
let refreshAccessToken: RefreshAccessToken | null = null
let refreshInFlight: Promise<string | null> | null = null

export function configureAuthRefresh(handler: RefreshAccessToken | null): void {
  refreshAccessToken = handler
  if (!handler) refreshInFlight = null
}

/** 401 응답과 만료 타이머가 공유하는 유일한 토큰 갱신 진입점이다. */
export function refreshAuthSession(): Promise<string | null> {
  if (!refreshAccessToken) return Promise.resolve(null)
  refreshInFlight ??= Promise.resolve()
    .then(() => refreshAccessToken?.() ?? null)
    .finally(() => { refreshInFlight = null })
  return refreshInFlight
}

export async function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const headers = new Headers(options.headers)
  headers.set('Accept', 'application/json')
  if (options.body !== undefined && !(options.body instanceof FormData)) {
    headers.set('Content-Type', 'application/json')
  }
  if (options.token) headers.set('Authorization', `Bearer ${options.token}`)
  if (options.idempotencyKey) headers.set('Idempotency-Key', options.idempotencyKey)

  let response: Response
  try {
    response = await fetch(`${API_BASE_URL}${path}`, {
      ...options,
      headers,
      body:
        options.body === undefined || options.body instanceof FormData
          ? options.body
          : JSON.stringify(options.body),
    })
  } catch {
    throw new ApiError(0, 'NETWORK_ERROR', '서버에 연결할 수 없습니다. 잠시 후 다시 시도해주세요.')
  }

  // null은 본문을 읽지 못한 것이고 ''는 애초에 없는 것이다. 둘을 합치면
  // 전송 중 끊긴 응답이 "성공, 값 없음"으로 둔갑한다.
  const body = await response.text().catch(() => null)
  if (response.ok) {
    if (body === null) {
      throw new ApiError(0, 'INVALID_RESPONSE', '서버 응답을 확인할 수 없습니다. 잠시 후 다시 시도해주세요.')
    }
    // 본문 없는 성공 응답은 성공이다. 대개 204지만 password-reset은 200-empty로 온다.
    if (body.trim() === '') return undefined as T
  }
  let payload: (ApiErrorBody & T) | null = null
  try {
    payload = JSON.parse(body ?? '') as ApiErrorBody & T
  } catch {
    payload = null
  }
  if (!response.ok) {
    if (response.status === 401 && options.token && !options.skipAuthRefresh && refreshAccessToken) {
      const nextToken = await refreshAuthSession()
      if (nextToken) {
        const method = (options.method ?? 'GET').toUpperCase()
        // 조회는 안전하게 한 번 복구한다. 변경 요청은 서버 도달 여부를 확정할 수
        // 없으므로 토큰만 갱신하고 자동 재전송하지 않는다.
        if (method === 'GET' || method === 'HEAD' || method === 'OPTIONS') {
          return apiRequest<T>(path, { ...options, token: nextToken, skipAuthRefresh: true })
        }
        throw new ApiError(
          401,
          'AUTH_REFRESHED_RETRY_REQUIRED',
          '로그인 상태를 갱신했습니다. 변경 내용을 확인한 뒤 다시 시도해주세요.',
        )
      }
    }
    throw new ApiError(
      response.status,
      payload?.code ?? 'UNKNOWN_ERROR',
      payload?.message ?? `요청 처리에 실패했습니다. (${response.status})`,
      payload?.fieldErrors ?? [],
    )
  }
  if (payload === null) {
    throw new ApiError(0, 'INVALID_RESPONSE', '서버 응답을 확인할 수 없습니다. 잠시 후 다시 시도해주세요.')
  }
  return payload as T
}

/** 인증이 필요한 증빙처럼 JSON이 아닌 응답을 내려받는다. */
export async function apiBlobRequest(path: string, token: string, skipAuthRefresh = false): Promise<Blob> {
  let response: Response
  try {
    response = await fetch(`${API_BASE_URL}${path}`, {
      headers: { Authorization: `Bearer ${token}`, Accept: '*/*' },
    })
  } catch {
    throw new ApiError(0, 'NETWORK_ERROR', '서버에 연결할 수 없습니다. 잠시 후 다시 시도해주세요.')
  }
  if (response.status === 401 && !skipAuthRefresh && refreshAccessToken) {
    const nextToken = await refreshAuthSession()
    if (nextToken) return apiBlobRequest(path, nextToken, true)
  }
  if (!response.ok) {
    const payload = await response.json().catch(() => null) as ApiErrorBody | null
    throw new ApiError(response.status, payload?.code ?? 'UNKNOWN_ERROR', payload?.message ?? `파일을 불러오지 못했습니다. (${response.status})`)
  }
  return response.blob()
}
