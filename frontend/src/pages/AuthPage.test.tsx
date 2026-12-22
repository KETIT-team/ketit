import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, accountApi, type LoginResponse, type PhoneVerificationIssued, type UserProfile } from '../api'
import { AuthProvider } from '../auth/AuthProvider'
import RequireAuth from '../auth/RequireAuth'
import AuthPage from './AuthPage'

vi.mock('../config/runtime', () => ({ USE_MOCK_API: false, USE_REAL_API: true }))

const session: LoginResponse = {
  accessToken: 'access-token',
  refreshToken: 'refresh-token',
  tokenType: 'Bearer',
  expiresAt: new Date(Date.now() + 3_600_000).toISOString(),
  refreshTokenExpiresAt: new Date(Date.now() + 86_400_000).toISOString(),
  userId: 1,
  role: 'USER',
}

const profile: UserProfile = {
  id: 1,
  nickname: '케티',
  email: 'ketit@example.com',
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

const issued: PhoneVerificationIssued = {
  id: 88,
  code: 'GETIT 482913',
  sendTo: '1666-3538',
  smsUri: 'sms:1666-3538?body=GETIT%20482913',
  qrCode: null,
  expiresAt: new Date(Date.now() + 300_000).toISOString(),
}

/** 가입 폼 위의 인증 패널을 통과시킨다. 티켓 id를 돌려준다. */
async function passPhoneVerification(user: ReturnType<typeof userEvent.setup>) {
  vi.spyOn(accountApi, 'requestPhoneVerification').mockResolvedValue(issued)
  vi.spyOn(accountApi, 'checkPhoneVerification').mockResolvedValue({ verified: true, expiresAt: issued.expiresAt })
  await user.type(screen.getByLabelText('휴대전화번호'), '01012345678')
  await user.click(screen.getByRole('button', { name: '인증 코드 받기' }))
  await user.click(screen.getByRole('button', { name: '인증 확인' }))
  return issued.id
}

function renderAuth(path: string, state?: { from: string }) {
  return render(
    <AuthProvider>
      <MemoryRouter initialEntries={[{ pathname: path, state }]}>
        <Routes>
          <Route path="/login" element={<AuthPage mode="login" />} />
          <Route path="/signup" element={<AuthPage mode="signup" />} />
          <Route path="/agents" element={<h1>자동구매 도착</h1>} />
          <Route path="/" element={<h1>마켓 도착</h1>} />
        </Routes>
      </MemoryRouter>
    </AuthProvider>,
  )
}

function renderProtected(path: string) {
  return render(
    <AuthProvider>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/login" element={<AuthPage mode="login" />} />
          <Route element={<RequireAuth />}>
            <Route path="/agents" element={<h1>자동구매 도착</h1>} />
          </Route>
        </Routes>
      </MemoryRouter>
    </AuthProvider>,
  )
}

afterEach(() => {
  vi.restoreAllMocks()
  localStorage.clear()
})

describe('AuthPage', () => {
  it('sends a signed-out visitor from a protected screen to login', async () => {
    renderProtected('/agents?status=active')

    expect(await screen.findByRole('heading', { name: '다시 만나서 반가워요' })).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: '자동구매 도착' })).not.toBeInTheDocument()
  })

  it('logs in and returns to the protected destination', async () => {
    vi.spyOn(accountApi, 'login').mockResolvedValue(session)
    vi.spyOn(accountApi, 'me').mockResolvedValue(profile)
    const user = userEvent.setup()
    renderAuth('/login', { from: '/agents' })

    await user.type(screen.getByLabelText('이메일'), 'ketit@example.com')
    await user.type(screen.getByLabelText('비밀번호'), 'password123')
    await user.click(screen.getByRole('button', { name: '로그인' }))

    expect(await screen.findByRole('heading', { name: '자동구매 도착' })).toBeInTheDocument()
    expect(accountApi.login).toHaveBeenCalledWith({ email: 'ketit@example.com', password: 'password123' })
    expect(JSON.parse(localStorage.getItem('ketit.auth') ?? '{}')).toMatchObject({ accessToken: 'access-token' })
  })

  it('blocks signup until the phone is verified, then sends the ticket', async () => {
    vi.spyOn(accountApi, 'signup').mockResolvedValue(profile)
    vi.spyOn(accountApi, 'login').mockResolvedValue(session)
    vi.spyOn(accountApi, 'me').mockResolvedValue(profile)
    const user = userEvent.setup()
    renderAuth('/signup')

    await user.type(screen.getByLabelText('닉네임'), '케티')
    await user.type(screen.getByLabelText('이메일'), 'ketit@example.com')
    await user.type(screen.getByLabelText('비밀번호'), 'password123')
    await user.type(screen.getByLabelText('비밀번호 확인'), 'password123')
    expect(screen.getByRole('button', { name: '가입하고 로그인' })).toBeDisabled()
    expect(screen.getByText('휴대전화 인증을 먼저 완료해주세요.')).toBeInTheDocument()

    const phoneVerificationId = await passPhoneVerification(user)
    await user.click(screen.getByRole('button', { name: '가입하고 로그인' }))

    expect(await screen.findByRole('heading', { name: '마켓 도착' })).toBeInTheDocument()
    expect(accountApi.signup).toHaveBeenCalledWith({
      email: 'ketit@example.com', password: 'password123', nickname: '케티', phoneVerificationId,
      code: issued.code,
    })
    expect(accountApi.signup).toHaveBeenCalledBefore(vi.mocked(accountApi.login))
  })

  it('drops a ticket the server rejected and asks for verification again', async () => {
    vi.spyOn(accountApi, 'signup').mockRejectedValue(new ApiError(409, 'PHONE_CODE_EXPIRED', 'expired'))
    const user = userEvent.setup()
    renderAuth('/signup')

    await user.type(screen.getByLabelText('닉네임'), '케티')
    await user.type(screen.getByLabelText('이메일'), 'ketit@example.com')
    await user.type(screen.getByLabelText('비밀번호'), 'password123')
    await user.type(screen.getByLabelText('비밀번호 확인'), 'password123')
    await passPhoneVerification(user)
    expect(screen.getByRole('button', { name: '가입하고 로그인' })).toBeEnabled()

    await user.click(screen.getByRole('button', { name: '가입하고 로그인' }))

    expect(await screen.findByText('휴대전화 인증이 만료되었습니다. 새 코드를 요청해주세요.')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '가입하고 로그인' })).toBeDisabled()
    expect(screen.getByText('휴대전화 인증을 먼저 완료해주세요.')).toBeInTheDocument()
    expect(screen.queryByText('휴대전화 인증이 완료되었습니다.')).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '인증 코드 받기' })).toBeInTheDocument()
  })

  it('does not show the phone panel or the confirmation field in login mode', () => {
    renderAuth('/login')

    expect(screen.queryByLabelText('휴대전화번호')).not.toBeInTheDocument()
    expect(screen.queryByLabelText('비밀번호 확인')).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '로그인' })).toBeEnabled()
  })

  it('links to the password reset screen from login', () => {
    renderAuth('/login')

    expect(screen.getByRole('link', { name: '비밀번호를 잊으셨나요?' })).toHaveAttribute('href', '/password-reset')
  })

  it('does not sign up when the password confirmation differs', async () => {
    vi.spyOn(accountApi, 'signup').mockResolvedValue(profile)
    const user = userEvent.setup()
    renderAuth('/signup')

    await user.type(screen.getByLabelText('닉네임'), '케티')
    await user.type(screen.getByLabelText('이메일'), 'ketit@example.com')
    await user.type(screen.getByLabelText('비밀번호'), 'password123')
    await user.type(screen.getByLabelText('비밀번호 확인'), 'password124')
    await passPhoneVerification(user)
    await user.click(screen.getByRole('button', { name: '가입하고 로그인' }))

    expect(await screen.findByText('비밀번호가 일치하지 않습니다.')).toBeInTheDocument()
    expect(accountApi.signup).not.toHaveBeenCalled()
  })

  it('shows duplicate and field validation errors without losing entered values', async () => {
    vi.spyOn(accountApi, 'signup').mockRejectedValue(new ApiError(
      409,
      'EMAIL_DUPLICATE',
      '이미 사용 중인 이메일입니다.',
      [{ field: 'email', code: 'EMAIL_DUPLICATE', message: '다른 이메일을 입력해주세요.' }],
    ))
    const user = userEvent.setup()
    renderAuth('/signup')

    await user.type(screen.getByLabelText('닉네임'), '케티')
    await user.type(screen.getByLabelText('이메일'), 'used@example.com')
    await user.type(screen.getByLabelText('비밀번호'), 'password123')
    await user.type(screen.getByLabelText('비밀번호 확인'), 'password123')
    await passPhoneVerification(user)
    await user.click(screen.getByRole('button', { name: '가입하고 로그인' }))

    // 폼 아래 일반 오류가 아니라 이메일 칸의 오류다. 서버의 `다른 이메일을 입력해주세요.`는
    // 바로 아래의 로그인 권유와 어긋나 덮는다.
    expect(await screen.findByText('이미 사용 중인 이메일입니다.')).toBeInTheDocument()
    expect(screen.getByLabelText('이메일')).toHaveAccessibleDescription('이미 사용 중인 이메일입니다.')
    expect(screen.getByLabelText('이메일')).toHaveValue('used@example.com')
    expect(screen.getAllByRole('alert')).toHaveLength(1)
    expect(screen.getByRole('link', { name: '비밀번호 찾기' })).toHaveAttribute('href', '/password-reset')
    expect(screen.getAllByRole('link', { name: '로그인' })).toHaveLength(2)
  })

  it('withdraws the login shortcut once the duplicate email is edited', async () => {
    vi.spyOn(accountApi, 'signup').mockRejectedValue(new ApiError(409, 'EMAIL_DUPLICATE', '이미 사용 중인 이메일입니다.', []))
    const user = userEvent.setup()
    renderAuth('/signup')

    await user.type(screen.getByLabelText('닉네임'), '케티')
    await user.type(screen.getByLabelText('이메일'), 'used@example.com')
    await user.type(screen.getByLabelText('비밀번호'), 'password123')
    await user.type(screen.getByLabelText('비밀번호 확인'), 'password123')
    await passPhoneVerification(user)
    await user.click(screen.getByRole('button', { name: '가입하고 로그인' }))
    expect(await screen.findByRole('link', { name: '비밀번호 찾기' })).toBeInTheDocument()
    expect(screen.getByLabelText('이메일')).toHaveFocus()

    await user.type(screen.getByLabelText('이메일'), 'x')

    expect(screen.queryByRole('link', { name: '비밀번호 찾기' })).not.toBeInTheDocument()
    expect(screen.queryByText('이미 사용 중인 이메일입니다.')).not.toBeInTheDocument()
  })

  it('marks the email as the account name for password managers on both screens', () => {
    const { unmount } = renderAuth('/login')
    expect(screen.getByLabelText('이메일')).toHaveAttribute('autocomplete', 'username')
    expect(screen.getByLabelText('이메일')).toHaveAttribute('type', 'email')
    expect(screen.getByLabelText('비밀번호')).toHaveAttribute('autocomplete', 'current-password')
    unmount()

    renderAuth('/signup')
    expect(screen.getByLabelText('이메일')).toHaveAttribute('autocomplete', 'username')
    expect(screen.getByLabelText('비밀번호')).toHaveAttribute('autocomplete', 'new-password')
  })

  it('lets the password be checked before submitting', async () => {
    const user = userEvent.setup()
    renderAuth('/signup')

    await user.type(screen.getByLabelText('비밀번호'), 'password123')
    await user.click(screen.getByRole('button', { name: '비밀번호 보기' }))

    expect(screen.getByLabelText('비밀번호')).toHaveAttribute('type', 'text')
    expect(screen.getByLabelText('비밀번호')).toHaveValue('password123')
    // 두 칸은 따로 연다 — 하나를 열었다고 확인 칸까지 드러내지 않는다.
    expect(screen.getByLabelText('비밀번호 확인')).toHaveAttribute('type', 'password')
    expect(screen.getByRole('button', { name: '비밀번호 확인 보기' })).toHaveAttribute('aria-pressed', 'false')
  })

  it('keeps the original destination when moving between login and signup', async () => {
    const user = userEvent.setup()
    renderAuth('/login', { from: '/agents' })
    await user.click(screen.getByRole('link', { name: '회원가입' }))
    expect(screen.getByRole('heading', { name: 'KETIT 계정 만들기' })).toBeInTheDocument()
    await user.click(screen.getByRole('link', { name: '로그인' }))
    await waitFor(() => expect(screen.getByRole('heading', { name: '다시 만나서 반가워요' })).toBeInTheDocument())
  })

  it.each([
    ['/login', '다시 만나서 반가워요'],
    ['/signup', 'KETIT 계정 만들기'],
  ])('offers a back button on %s', async (path, heading) => {
    renderAuth(path)
    expect(screen.getByRole('heading', { name: heading })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '뒤로' })).toBeInTheDocument()
  })

  it('goes back to the previous screen from login', async () => {
    const user = userEvent.setup()
    // 직전 화면을 홈이 아닌 것으로 둔다 — 홈이면 "뒤로 갔다"와 "홈으로 갔다"가
    // 같은 화면이라 폴백이 잘못 타도 통과한다.
    render(
      <AuthProvider>
        <MemoryRouter initialEntries={['/agents', '/login']} initialIndex={1}>
          <Routes>
            <Route path="/login" element={<AuthPage mode="login" />} />
            <Route path="/agents" element={<h1>자동구매 도착</h1>} />
            <Route path="/" element={<h1>마켓 도착</h1>} />
          </Routes>
        </MemoryRouter>
      </AuthProvider>,
    )

    await user.click(screen.getByRole('button', { name: '뒤로' }))
    expect(await screen.findByRole('heading', { name: '자동구매 도착' })).toBeInTheDocument()
  })

  it('goes home when login is the first entry in history', async () => {
    const user = userEvent.setup()
    // 주소를 직접 치고 들어온 경우다. navigate(-1)은 앱 밖으로 나가므로 홈으로 보낸다.
    renderAuth('/login')

    await user.click(screen.getByRole('button', { name: '뒤로' }))
    expect(await screen.findByRole('heading', { name: '마켓 도착' })).toBeInTheDocument()
  })

  it('names the empty field instead of sending an empty login', async () => {
    vi.spyOn(accountApi, 'login').mockResolvedValue(session)
    const user = userEvent.setup()
    renderAuth('/login')

    await user.click(screen.getByRole('button', { name: '로그인' }))

    expect(await screen.findByText('이메일을 입력해주세요.')).toBeInTheDocument()
    expect(screen.getByText('비밀번호를 입력해주세요.')).toBeInTheDocument()
    expect(screen.getByLabelText('이메일')).toHaveFocus()
    expect(accountApi.login).not.toHaveBeenCalled()
  })

  it('rejects a malformed email in the form instead of asking the server', async () => {
    vi.spyOn(accountApi, 'login').mockResolvedValue(session)
    const user = userEvent.setup()
    renderAuth('/login')

    await user.type(screen.getByLabelText('이메일'), 'buyer')
    await user.type(screen.getByLabelText('비밀번호'), 'password123')
    await user.click(screen.getByRole('button', { name: '로그인' }))

    expect(await screen.findByText('이메일 형식이 올바르지 않습니다.')).toBeInTheDocument()
    expect(accountApi.login).not.toHaveBeenCalled()
  })

  it('clears a field error as soon as that field is corrected', async () => {
    const user = userEvent.setup()
    renderAuth('/login')

    await user.type(screen.getByLabelText('이메일'), 'buyer')
    await user.click(screen.getByRole('button', { name: '로그인' }))
    expect(await screen.findByText('이메일 형식이 올바르지 않습니다.')).toBeInTheDocument()

    await user.type(screen.getByLabelText('이메일'), '@example.test')

    expect(screen.queryByText('이메일 형식이 올바르지 않습니다.')).not.toBeInTheDocument()
    // 비밀번호 쪽 오류는 그 칸을 고치기 전까지 남는다.
    expect(screen.getByText('비밀번호를 입력해주세요.')).toBeInTheDocument()
  })

  it('tells a failed login that the credentials are wrong', async () => {
    vi.spyOn(accountApi, 'login').mockRejectedValue(
      new ApiError(401, 'AUTHENTICATION_FAILED', '이메일 또는 비밀번호가 올바르지 않습니다.'),
    )
    const user = userEvent.setup()
    renderAuth('/login')

    await user.type(screen.getByLabelText('이메일'), 'buyer@example.test')
    await user.type(screen.getByLabelText('비밀번호'), 'wrongpassword')
    await user.click(screen.getByRole('button', { name: '로그인' }))

    expect(await screen.findByText('이메일 또는 비밀번호를 확인해주세요.')).toBeInTheDocument()
  })

  it('does not read a bare status code back to the user', async () => {
    // 구조화된 본문이 없는 실패다 — CORS 거부가 이 모양으로 온다(403 + Invalid CORS request 평문).
    // 예전에는 "요청 처리에 실패했습니다. (403)"이 그대로 폼에 떴다.
    vi.spyOn(accountApi, 'login').mockRejectedValue(
      new ApiError(403, 'UNKNOWN_ERROR', '요청 처리에 실패했습니다. (403)'),
    )
    const user = userEvent.setup()
    renderAuth('/login')

    await user.type(screen.getByLabelText('이메일'), 'buyer@example.test')
    await user.type(screen.getByLabelText('비밀번호'), 'password123')
    await user.click(screen.getByRole('button', { name: '로그인' }))

    expect(await screen.findByText('지금은 요청을 처리할 수 없습니다. 잠시 후 다시 시도해주세요.')).toBeInTheDocument()
    expect(screen.queryByText(/\(403\)/)).not.toBeInTheDocument()
  })

  it('treats a 401 with no error code as a credential failure on login', async () => {
    vi.spyOn(accountApi, 'login').mockRejectedValue(new ApiError(401, 'UNKNOWN_ERROR', '요청 처리에 실패했습니다. (401)'))
    const user = userEvent.setup()
    renderAuth('/login')

    await user.type(screen.getByLabelText('이메일'), 'buyer@example.test')
    await user.type(screen.getByLabelText('비밀번호'), 'password123')
    await user.click(screen.getByRole('button', { name: '로그인' }))

    expect(await screen.findByText('이메일 또는 비밀번호를 확인해주세요.')).toBeInTheDocument()
  })

  it('blocks a too-short signup password in the form', async () => {
    vi.spyOn(accountApi, 'signup').mockResolvedValue(profile)
    const user = userEvent.setup()
    renderAuth('/signup')

    await user.type(screen.getByLabelText('닉네임'), '케티')
    await user.type(screen.getByLabelText('이메일'), 'ketit@example.com')
    await user.type(screen.getByLabelText('비밀번호'), 'short')
    await user.type(screen.getByLabelText('비밀번호 확인'), 'short')
    await passPhoneVerification(user)
    await user.click(screen.getByRole('button', { name: '가입하고 로그인' }))

    expect(await screen.findByText('비밀번호는 8자 이상이어야 합니다.')).toBeInTheDocument()
    expect(accountApi.signup).not.toHaveBeenCalled()
  })
})
