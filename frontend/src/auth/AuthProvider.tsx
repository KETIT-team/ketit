import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { ApiError, accountApi, configureAuthRefresh, refreshAuthSession, type LoginResponse, type UserProfile } from '../api'
import { USE_MOCK_API } from '../config/runtime'
import { detachPushDevice, reattachPushDevice } from '../features/notifications/pushSubscription'

const STORAGE_KEY = 'ketit.auth'
const terminalRefreshCodes = new Set([
  'REFRESH_TOKEN_NOT_FOUND',
  'REFRESH_TOKEN_EXPIRED',
  'REFRESH_TOKEN_REVOKED',
])

type StoredAuth = LoginResponse
type AuthState = {
  role?: 'USER' | 'ADMIN' | null
  token: string | null
  user: UserProfile | null
  loading: boolean
  /**
   * 사용자가 직접 로그아웃해 세션이 끝났는지. 보호 화면은 이때 로그인 화면이 아니라 홈으로 보낸다 —
   * 보던 주소를 들고 로그인 화면으로 가면 다음에 로그인한 다른 계정이 앞 사람의 화면으로 간다.
   * 서버가 세션을 끝낸 경우(만료·401)는 `false`라 보던 화면으로 돌아오는 길을 남긴다.
   */
  signedOut?: boolean
  login(email: string, password: string): Promise<void>
  signup(email: string, password: string, nickname: string, phoneVerificationId: number, code: string): Promise<void>
  logout(): Promise<void>
  refreshUser(): Promise<void>
}

const missingProvider = async () => { throw new Error('AuthProvider is required') }
const AuthContext = createContext<AuthState>({
  token: USE_MOCK_API ? 'mock-token' : null,
  user: null,
  loading: false,
  login: missingProvider,
  signup: missingProvider,
  logout: async () => undefined,
  refreshUser: missingProvider,
})

function readStoredAuth(): StoredAuth | null {
  try {
    const value = localStorage.getItem(STORAGE_KEY)
    if (!value) return null
    const parsed = JSON.parse(value) as StoredAuth
    const accessExpiry = new Date(parsed.expiresAt).getTime()
    const refreshExpiry = new Date(parsed.refreshTokenExpiresAt).getTime()
    if (
      !parsed.accessToken ||
      !parsed.refreshToken ||
      parsed.tokenType !== 'Bearer' ||
      !Number.isFinite(accessExpiry) ||
      !Number.isFinite(refreshExpiry) ||
      refreshExpiry <= Date.now()
    ) {
      localStorage.removeItem(STORAGE_KEY)
      return null
    }
    return parsed
  } catch {
    localStorage.removeItem(STORAGE_KEY)
    return null
  }
}

/**
 * 탭끼리 한 번에 하나만 갱신한다. 리프레시 토큰은 한 번 쓰면 폐기되므로 두 탭이 같은 토큰을 보내면 늦은 쪽이
 * 거절된다. 잠금이 없는 브라우저에서는 그냥 부르고, 진 쪽은 아래에서 이긴 쪽의 세션을 이어받는다.
 */
function oneTabAtATime<T>(run: () => Promise<T>): Promise<T> {
  return 'locks' in navigator ? navigator.locks.request(STORAGE_KEY, run) : run()
}

export function AuthProvider({ children }: { children: ReactNode }) {
  if (USE_MOCK_API) return <AuthContext.Provider value={previewAuth}>{children}</AuthContext.Provider>
  return <SessionAuthProvider>{children}</SessionAuthProvider>
}

// Preview does not read persisted real credentials or start refresh/API effects.
const previewAuth: AuthState = {
  token: 'mock-token', user: null, loading: false,
  login: async () => undefined,
  signup: async () => undefined,
  logout: async () => undefined,
  refreshUser: async () => undefined,
}

function SessionAuthProvider({ children }: { children: ReactNode }) {
  const [session, setSession] = useState<StoredAuth | null>(() => readStoredAuth())
  const [user, setUser] = useState<UserProfile | null>(null)
  const [loading, setLoading] = useState(Boolean(session))
  const [signedOut, setSignedOut] = useState(false)
  const sessionRef = useRef(session)

  useEffect(() => {
    sessionRef.current = session
  }, [session])

  /**
   * 이 탭의 세션만 끝낸다. 저장소는 다른 탭과 함께 쓰므로 여기서 지우지 않는다. `sessionRef`를 바로 비워야
   * 나가 있던 갱신이 돌아왔을 때 이미 끝난 세션인 줄 안다 — 상태가 다시 그려지기를 기다리면 늦는다.
   */
  const dropSession = useCallback(() => {
    sessionRef.current = null
    setSession(null)
    setUser(null)
    setLoading(false)
  }, [])

  const endSession = useCallback(async (byUser: boolean) => {
    const current = sessionRef.current
    if (!current) return
    // 다른 탭이 이미 갱신했으면 서버에 살아 있는 것은 저장된 쪽이다. 이 탭이 쥔 옛 토큰으로는 그것을 끝낼 수 없다.
    // 저장된 것이 다른 회원의 로그인이면 건드리지 않는다.
    const stored = readStoredAuth()
    const { accessToken, refreshToken } = stored?.userId === current.userId ? stored : current
    if (!stored || stored.userId === current.userId) localStorage.removeItem(STORAGE_KEY)
    setSignedOut(byUser)
    dropSession()
    await Promise.all([
      // 사용자가 나간 것이면 이 브라우저를 그 회원에게서 뗀다 — 다음 사람이 앞 사람 알림을 받지 않게.
      // 서버가 끝낸 세션(401)은 토큰이 이미 죽어 부를 수 없고, 다음 로그인의 재등록이 소유자를 바꾼다.
      byUser ? detachPushDevice(accessToken).catch(() => undefined) : undefined,
      accountApi.logout(refreshToken).catch(() => undefined),
    ])
  }, [dropSession])
  const logout = useCallback(() => endSession(true), [endSession])
  /** 서버가 401로 세션을 끝냈다. 사용자의 로그아웃이 아니다. */
  const expire = useCallback(() => endSession(false), [endSession])

  const saveSession = useCallback((next: StoredAuth) => {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(next))
    sessionRef.current = next
    setSession(next)
    setSignedOut(false)
    setLoading(true)
  }, [])

  useEffect(() => {
    /**
     * 다른 탭이 저장소를 바꿨으면 그 결과를 따른다. 바뀌지 않았으면 `undefined`다.
     * 같은 회원의 새 세션이면 이어받고, 로그아웃했거나 다른 회원이 로그인했으면 이 탭의 세션을 끝낸다 —
     * 그 세션을 이어받으면 이 화면의 요청이 다른 회원 이름으로 나간다.
     */
    const followOtherTab = (current: StoredAuth): string | null | undefined => {
      const stored = readStoredAuth()
      if (stored?.refreshToken === current.refreshToken) return undefined
      if (stored?.userId === current.userId) {
        saveSession(stored)
        return stored.accessToken
      }
      setSignedOut(true)
      dropSession()
      return null
    }
    configureAuthRefresh(() => oneTabAtATime(async () => {
      const current = sessionRef.current
      if (!current) return null
      const changed = followOtherTab(current)
      if (changed !== undefined) return changed
      try {
        const next = await accountApi.refresh(current.refreshToken)
        const stillMine = sessionRef.current === current && readStoredAuth()?.refreshToken === current.refreshToken
        if (!stillMine) {
          // 갱신이 나가 있는 동안 로그아웃했다. 저장하면 끝낸 로그인이 되살아나고, 버리기만 하면 서버에 세션이 남는다.
          void accountApi.logout(next.refreshToken).catch(() => undefined)
          return sessionRef.current === current ? followOtherTab(current) ?? null : null
        }
        saveSession(next)
        return next.accessToken
      } catch (error) {
        if (error instanceof ApiError && terminalRefreshCodes.has(error.code)) {
          // 다른 탭이 같은 토큰으로 먼저 갱신해 이쪽이 거절됐을 수 있다. 그 로그인을 지우지 않는다.
          const winner = sessionRef.current === current ? followOtherTab(current) : null
          if (winner !== undefined) return winner
          localStorage.removeItem(STORAGE_KEY)
          dropSession()
          return null
        }
        throw error
      }
    }))
    return () => configureAuthRefresh(null)
  }, [dropSession, saveSession])

  const refreshUser = useCallback(async () => {
    if (!session) return
    try {
      setUser(await accountApi.me(session.accessToken))
    } catch (error) {
      if (error instanceof Error && 'status' in error && error.status === 401) await expire()
      throw error
    }
  }, [expire, session])

  useEffect(() => {
    if (!session) return
    let active = true
    accountApi.me(session.accessToken)
      .then((profile) => { if (active) setUser(profile) })
      .catch((error: unknown) => {
        if (active && error instanceof Error && 'status' in error && error.status === 401) void expire()
      })
      .finally(() => { if (active) setLoading(false) })
    return () => { active = false }
  }, [expire, session])

  useEffect(() => {
    if (!session) return
    const expiresAt = new Date(session.expiresAt).getTime()
    const refreshIn = Math.max(0, expiresAt - Date.now() - 60_000)
    const timer = window.setTimeout(() => {
      void refreshAuthSession().catch(() => undefined)
    }, refreshIn)
    return () => window.clearTimeout(timer)
  }, [session])

  const value = useMemo<AuthState>(() => ({
    role: session?.role ?? null,
    token: session?.accessToken ?? null,
    user,
    loading,
    signedOut,
    async login(email, password) {
      const next = await accountApi.login({ email, password })
      saveSession(next)
      // 이 브라우저에 남은 구독을 이 회원에게 붙인다. 실패해도 로그인은 끝난 것이다.
      void reattachPushDevice(next.accessToken).catch(() => undefined)
    },
    async signup(email, password, nickname, phoneVerificationId, code) {
      await accountApi.signup({ email, password, nickname, phoneVerificationId, code })
      const next = await accountApi.login({ email, password })
      saveSession(next)
      void reattachPushDevice(next.accessToken).catch(() => undefined)
    },
    logout,
    refreshUser,
  }), [loading, logout, refreshUser, saveSession, session?.accessToken, session?.role, signedOut, user])

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

export function useAuth(): AuthState {
  return useContext(AuthContext)
}
