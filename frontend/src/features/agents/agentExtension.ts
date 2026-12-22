/** 한 번 누를 때 늘리는 길이. */
export const EXTEND_STEP_MS = 60 * 60_000
/** 만료 상한 — 연장 요청 시각부터 24시간(AP-REG-003, trade-api.md `extend`). */
export const MAX_WINDOW_MS = 24 * 60 * 60_000
/** 이보다 적게 늘어나면 연장할 게 없다고 본다. 몇 초 늘리자고 순서를 뒤로 미룰 이유가 없다. */
const MIN_GAIN_MS = 60_000

/**
 * 만료 시각 상한 `min(now + 24h, 공연 마지막 회차 시작시각)`(AP-REG-003)과, 둘 중 무엇이 상한을
 * 정했는지. 등록·연장·재등록이 같은 식을 쓴다 — 서버가 422 `EXPIRES_AT_OUT_OF_RANGE`로 막는 기준이다.
 * 마지막 회차를 모르면(`null`) 24시간만 본다. 그 경우의 초과는 서버가 막는다.
 */
export function expiryCap(now: number, finalSessionStartsAt?: string | null): { cap: number; reason: 'MAX_WINDOW' | 'FINAL_SESSION' } {
  const windowCap = now + MAX_WINDOW_MS
  const finalStart = finalSessionStartsAt ? new Date(finalSessionStartsAt).getTime() : Number.POSITIVE_INFINITY
  return { cap: Math.min(windowCap, finalStart), reason: finalStart < windowCap ? 'FINAL_SESSION' : 'MAX_WINDOW' }
}

/**
 * 등록 폼이 고른 만료 시각이 허용 범위 안인지. 서버와 같은 경계다 — `now`보다 뒤이고 상한 이하
 * (trade-api.md `EXPIRES_AT_OUT_OF_RANGE`). 범위 안이면 `null`, 밖이면 어느 쪽을 넘었는지.
 */
export function expiryProblem(expiresAt: number, now: number, finalSessionStartsAt?: string | null): 'PAST' | 'MAX_WINDOW' | 'FINAL_SESSION' | null {
  if (!Number.isFinite(expiresAt) || expiresAt <= now) return 'PAST'
  const { cap, reason } = expiryCap(now, finalSessionStartsAt)
  return expiresAt > cap ? reason : null
}

export type ExtensionPlan =
  | { ok: true; expiresAt: Date; capped: boolean }
  | { ok: false; reason: 'MAX_WINDOW' | 'FINAL_SESSION' }

/**
 * `1시간 연장`이 보낼 새 만료 시각.
 *
 * <p><b>지금이 아니라 현재 만료에 더한다.</b> `지금 + 1시간`을 보내면 2시간 50분 남은 자동구매가
 * 1시간으로 줄어든다. 이미 지난 만료라면(목록이 1분마다만 갱신된다) 지금부터 센다.
 *
 * <p>상한은 서버와 같은 식 `min(now + 24h, 공연 마지막 회차 시작시각)`이다(AP-REG-003). 넘으면
 * 상한으로 자르고, 더 늘어날 게 없으면 거절 이유를 돌려준다. 마지막 회차를 모르면 24시간만
 * 본다 — 그 경우의 초과는 서버가 422로 막는다.
 */
export function planExtension(
  expiresAt: string | number | Date,
  now: number,
  finalSessionStartsAt?: string | null,
): ExtensionPlan {
  const current = new Date(expiresAt).getTime()
  const { cap, reason } = expiryCap(now, finalSessionStartsAt)

  const base = Math.max(current, now)
  // 분 단위로 내린다. 올리면 상한을 넘을 수 있다.
  const target = Math.floor(Math.min(base + EXTEND_STEP_MS, cap) / 60_000) * 60_000
  if (target - base < MIN_GAIN_MS) return { ok: false, reason }
  return { ok: true, expiresAt: new Date(target), capped: cap < base + EXTEND_STEP_MS }
}

export const extensionBlockedMessages: Record<Extract<ExtensionPlan, { ok: false }>['reason'], string> = {
  MAX_WINDOW: '이미 최대로 연장했어요. 만료는 지금부터 24시간까지만 늘릴 수 있어요.',
  FINAL_SESSION: '공연 마지막 회차가 시작하기 전까지만 기다릴 수 있어요.',
}

export type RecreatePlan =
  | { ok: true; expiresAt: Date }
  | { ok: false; reason: 'SESSION_STARTED' | 'FINAL_SESSION_STARTED' }

/**
 * `같은 조건으로 다시 등록`이 보낼 만료 시각.
 *
 * <p>서버는 재등록 만료도 등록과 같은 `min(now + 24h, 마지막 회차 시작)`으로 요청 시각에 검증하고, 고른 회차가
 * 이미 시작했으면 거절한다(trade-api.md recreate, AP-REG-003). 지금부터 1시간을 걸되 상한을 넘으면 상한까지만
 * 건다. 고른 회차나 공연 마지막 회차가 이미 시작했으면(1분도 남지 않았으면) 누를 때마다 422라 이유를 돌려준다.
 * 회차를 모르면(`null`) 24시간만 본다 — 그 경우의 초과는 서버가 막는다.
 */
export function planRecreate(now: number, finalSessionStartsAt?: string | null, pinnedSessionStartsAt?: string | null): RecreatePlan {
  if (pinnedSessionStartsAt && new Date(pinnedSessionStartsAt).getTime() <= now) return { ok: false, reason: 'SESSION_STARTED' }
  const { cap } = expiryCap(now, finalSessionStartsAt)
  if (cap - now < MIN_GAIN_MS) return { ok: false, reason: 'FINAL_SESSION_STARTED' }
  return { ok: true, expiresAt: new Date(Math.min(now + EXTEND_STEP_MS, cap)) }
}

export const recreateBlockedMessages: Record<Extract<RecreatePlan, { ok: false }>['reason'], string> = {
  SESSION_STARTED: '고른 회차가 시작해 다시 등록할 수 없어요',
  FINAL_SESSION_STARTED: '마지막 회차가 시작해 다시 등록할 수 없어요',
}
