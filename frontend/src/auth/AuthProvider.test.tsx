import { act, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, accountApi, refreshAuthSession, type LoginResponse, type UserProfile } from '../api'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { AuthProvider, useAuth } from './AuthProvider'
import RequireAuth from './RequireAuth'

function LogoutButton() {
  const { logout } = useAuth()
  return <button type="button" onClick={() => void logout()}>로그아웃</button>
}

vi.mock('../config/runtime', () => ({ USE_MOCK_API: false, USE_REAL_API: true }))

const pushDevice = vi.hoisted(() => ({
  detachPushDevice: vi.fn(async (_token: string) => undefined),
  reattachPushDevice: vi.fn(async (_token: string) => undefined),
}))
vi.mock('../features/notifications/pushSubscription', () => pushDevice)

const session: LoginResponse = {
  accessToken: 'old-access',
  refreshToken: 'old-refresh',
  tokenType: 'Bearer',
  expiresAt: new Date(Date.now() + 3_600_000).toISOString(),
  refreshTokenExpiresAt: new Date(Date.now() + 86_400_000).toISOString(),
  userId: 1,
  role: 'USER',
}

const profile: UserProfile = {
  id: 1,
  nickname: '테스터',
  email: 'test@example.com',
  phoneNumber: null,
  phoneVerified: false,
  reviewScore: null,
  encoreVibeScore: 50,
  pointBalance: 0,
  sellerStatus: 'ACTIVE',
  sellSuspendedUntil: null,
  sellerCancelledOrderCount: 0,
  reactivationPendingListingCount: 0,
  version: 0,
  profileImageUrl: null,
}

beforeEach(() => {
  localStorage.setItem('ketit.auth', JSON.stringify(session))
  vi.spyOn(accountApi, 'me').mockResolvedValue(profile)
})

afterEach(() => {
  vi.restoreAllMocks()
  localStorage.clear()
})

describe('AuthProvider refresh policy', () => {
  it('exposes the login session ADMIN role without adding role to profile responses', async () => {
    localStorage.setItem('ketit.auth', JSON.stringify({ ...session, role: 'ADMIN' }))
    function Role() { return <p>{useAuth().role}</p> }
    render(<AuthProvider><Role /></AuthProvider>)
    expect(await screen.findByText('ADMIN')).toBeInTheDocument()
  })
  it('clears the local session and revokes the refresh token on logout', async () => {
    const logout = vi.spyOn(accountApi, 'logout').mockResolvedValue({ loggedOut: true })
    render(<AuthProvider><LogoutButton /></AuthProvider>)

    await userEvent.click(screen.getByRole('button', { name: '로그아웃' }))

    expect(localStorage.getItem('ketit.auth')).toBeNull()
    expect(logout).toHaveBeenCalledWith('old-refresh')
  })

  it('detaches this browser from the member on logout so the next person does not get their pushes', async () => {
    vi.spyOn(accountApi, 'logout').mockResolvedValue({ loggedOut: true })
    pushDevice.detachPushDevice.mockClear()
    render(<AuthProvider><LogoutButton /></AuthProvider>)

    await userEvent.click(screen.getByRole('button', { name: '로그아웃' }))

    expect(pushDevice.detachPushDevice).toHaveBeenCalledWith('old-access')
  })

  it('reattaches the browser push subscription to whoever logs in', async () => {
    localStorage.clear()
    vi.spyOn(accountApi, 'login').mockResolvedValue({ ...session, accessToken: 'fresh-access' })
    pushDevice.reattachPushDevice.mockClear()
    function LoginButton() {
      const { login } = useAuth()
      return <button type="button" onClick={() => void login('a@example.com', 'pw')}>로그인</button>
    }
    render(<AuthProvider><LoginButton /></AuthProvider>)

    await userEvent.click(screen.getByRole('button', { name: '로그인' }))

    expect(pushDevice.reattachPushDevice).toHaveBeenCalledWith('fresh-access')
  })

  it('discards a stored session whose refresh token has expired', async () => {
    localStorage.setItem('ketit.auth', JSON.stringify({
      ...session,
      refreshTokenExpiresAt: new Date(Date.now() - 1_000).toISOString(),
    }))

    render(<AuthProvider><span>app</span></AuthProvider>)

    expect(localStorage.getItem('ketit.auth')).toBeNull()
    expect(accountApi.me).not.toHaveBeenCalled()
  })

  it('keeps the session on a transient network failure', async () => {
    vi.spyOn(accountApi, 'refresh').mockRejectedValue(new ApiError(0, 'NETWORK_ERROR', '연결 실패'))
    render(<AuthProvider><span>app</span></AuthProvider>)

    await act(async () => {
      await expect(refreshAuthSession()).rejects.toMatchObject({ code: 'NETWORK_ERROR' })
    })
    expect(localStorage.getItem('ketit.auth')).not.toBeNull()
  })

  it.each(['REFRESH_TOKEN_NOT_FOUND', 'REFRESH_TOKEN_EXPIRED', 'REFRESH_TOKEN_REVOKED'])(
    'clears the session for %s',
    async (code) => {
      vi.spyOn(accountApi, 'refresh').mockRejectedValue(new ApiError(409, code, '세션 종료'))
      render(<AuthProvider><span>app</span></AuthProvider>)

      await act(async () => {
        await expect(refreshAuthSession()).resolves.toBeNull()
      })
      expect(localStorage.getItem('ketit.auth')).toBeNull()
    },
  )
})

describe('where a protected screen goes when the session ends', () => {
  function LoginPage() {
    const from = (useLocation().state as { from?: string } | null)?.from
    return <p>로그인 화면 {from ?? '(돌아갈 곳 없음)'}</p>
  }
  function TradeScreen() {
    const { logout } = useAuth()
    return <button type="button" onClick={() => void logout()}>로그아웃</button>
  }
  function renderAt(path: string) {
    return render(<AuthProvider><MemoryRouter initialEntries={[path]}><Routes>
      <Route path="/" element={<p>홈</p>} />
      <Route path="/login" element={<LoginPage />} />
      <Route element={<RequireAuth />}><Route path="/trade/:id" element={<TradeScreen />} /></Route>
    </Routes></MemoryRouter></AuthProvider>)
  }

  it('goes home after the user logs out, without keeping their page as a return path', async () => {
    // 그 주소를 들고 로그인 화면으로 가면, 다음에 로그인한 다른 계정이 앞 사람의 주문 화면으로 간다.
    vi.spyOn(accountApi, 'logout').mockResolvedValue({ loggedOut: true })
    renderAt('/trade/1')
    await userEvent.click(await screen.findByRole('button', { name: '로그아웃' }))
    expect(await screen.findByText('홈')).toBeInTheDocument()
    expect(screen.queryByText(/로그인 화면/)).not.toBeInTheDocument()
  })

  it('still returns to login with the page when the server ends the session', async () => {
    // 만료는 보통 같은 사람이 다시 로그인한다 — 보던 화면으로 돌려보낸다.
    vi.mocked(accountApi.me).mockRejectedValue(new ApiError(401, 'UNAUTHORIZED', '인증 만료'))
    vi.spyOn(accountApi, 'logout').mockResolvedValue({ loggedOut: true })
    renderAt('/trade/1')
    expect(await screen.findByText('로그인 화면 /trade/1')).toBeInTheDocument()
  })
})
