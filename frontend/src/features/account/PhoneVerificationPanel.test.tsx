import { fireEvent, render, screen } from '@testing-library/react'
import { act } from 'react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, accountApi, type PhoneVerificationIssued } from '../../api'
import PhoneVerificationPanel from './PhoneVerificationPanel'

/** 대부분의 테스트는 실제 호출 경로를 본다. 목업 경로 테스트만 이 값을 켠다. */
const runtime = { USE_MOCK_API: false }
vi.mock('../../config/runtime', () => ({
  get USE_MOCK_API() { return runtime.USE_MOCK_API },
  get USE_REAL_API() { return !runtime.USE_MOCK_API },
}))

const futureExpiry = () => new Date(Date.now() + 300_000).toISOString()

/** 발급 코드. 확인·가입에 함께 제출해야 하는 티켓의 소유 증표다. */
const CODE = 'GETIT 482913'

const issued = (overrides: Partial<PhoneVerificationIssued> = {}): PhoneVerificationIssued => ({
  id: 88,
  code: CODE,
  sendTo: '1666-3538',
  smsUri: 'sms:1666-3538?body=GETIT%20482913',
  qrCode: null,
  expiresAt: futureExpiry(),
  ...overrides,
})

/** jsdom의 matchMedia는 항상 matches:false다. 모바일을 흉내낼 때만 갈아끼운다. */
function setCoarsePointer(coarse: boolean) {
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: coarse, media: query, onchange: null,
    addListener: vi.fn(), removeListener: vi.fn(),
    addEventListener: vi.fn(), removeEventListener: vi.fn(), dispatchEvent: vi.fn(),
  }))
}

afterEach(() => {
  runtime.USE_MOCK_API = false
  vi.unstubAllGlobals()
  vi.useRealTimers()
  vi.restoreAllMocks()
})

async function requestFor(number = '01012345678', currentPassword?: string) {
  const user = userEvent.setup()
  await user.type(screen.getByLabelText('휴대전화번호'), number)
  if (currentPassword !== undefined) await user.type(screen.getByLabelText('현재 비밀번호'), currentPassword)
  await user.click(screen.getByRole('button', { name: '인증 코드 받기' }))
  return user
}

describe('PhoneVerificationPanel', () => {
  it('rejects a non-010 number before calling the server', async () => {
    const request = vi.spyOn(accountApi, 'requestPhoneVerification')
    render(<PhoneVerificationPanel purpose="SIGNUP" onVerified={vi.fn()} />)

    await requestFor('0212345678')

    expect(screen.getByRole('alert')).toHaveTextContent('010으로 시작하는 숫자 11자리')
    expect(request).not.toHaveBeenCalled()
  })

  /**
   * `autocomplete="tel"`이 채우는 국제 형식. 예전에는 13자에서 잘려 `+82 10-1234-5`만 남았고,
   * 숫자만 남기면 `8210…`이라 "010으로 시작" 오류로 끝났다.
   */
  it('accepts the +82 number autofill writes and sends it as 010', async () => {
    const request = vi.spyOn(accountApi, 'requestPhoneVerification').mockResolvedValue(issued())
    render(<PhoneVerificationPanel purpose="SIGNUP" onVerified={vi.fn()} />)

    fireEvent.change(screen.getByLabelText('휴대전화번호'), { target: { value: '+82 10-1234-5678' } })
    expect(screen.getByLabelText('휴대전화번호')).toHaveValue('+82 10-1234-5678')
    await userEvent.setup().click(screen.getByRole('button', { name: '인증 코드 받기' }))

    expect(request).toHaveBeenCalledWith('01012345678', 'SIGNUP', expect.anything())
    expect(screen.queryByText(/010으로 시작/)).not.toBeInTheDocument()
  })

  it('shows the code, the shortcode and the sms link after issuing', async () => {
    setCoarsePointer(true)
    const request = vi.spyOn(accountApi, 'requestPhoneVerification').mockResolvedValue(issued())
    render(<PhoneVerificationPanel purpose="SIGNUP" onVerified={vi.fn()} />)

    await requestFor()

    expect(request).toHaveBeenCalledWith('01012345678', 'SIGNUP', { token: undefined, channel: 'MOBILE' })
    expect(screen.getByText('GETIT 482913')).toBeInTheDocument()
    expect(screen.getByText('1666-3538로 아래 내용을 그대로 보내주세요.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '문자 앱으로 보내기' })).toHaveAttribute('href', 'sms:1666-3538?body=GETIT%20482913')
    expect(screen.getByText('문자 요금은 발신자 부담입니다.')).toBeInTheDocument()
    expect(screen.queryByRole('img', { name: '문자 보내기 QR 코드' })).not.toBeInTheDocument()
  })

  it('asks for a QR only on PC and renders it', async () => {
    setCoarsePointer(false)
    const request = vi.spyOn(accountApi, 'requestPhoneVerification')
      .mockResolvedValue(issued({ qrCode: 'data:image/png;base64,AAA' }))
    render(<PhoneVerificationPanel purpose="SIGNUP" onVerified={vi.fn()} />)

    await requestFor()

    expect(request).toHaveBeenCalledWith('01012345678', 'SIGNUP', { token: undefined, channel: 'PC' })
    expect(screen.getByRole('img', { name: '문자 보내기 QR 코드' })).toHaveAttribute('src', 'data:image/png;base64,AAA')
  })

  it('treats verified:false as a status notice, not an error', async () => {
    vi.spyOn(accountApi, 'requestPhoneVerification').mockResolvedValue(issued())
    vi.spyOn(accountApi, 'checkPhoneVerification').mockResolvedValue({ verified: false, expiresAt: futureExpiry() })
    const onVerified = vi.fn()
    render(<PhoneVerificationPanel purpose="SIGNUP" onVerified={onVerified} />)

    const user = await requestFor()
    await user.click(screen.getByRole('button', { name: '인증 확인' }))

    expect(screen.getByRole('status')).toHaveTextContent('아직 문자가 도착하지 않았습니다')
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '인증 확인' })).toBeInTheDocument()
    expect(onVerified).not.toHaveBeenCalled()
  })

  it('hands the verification id to the caller when the check succeeds', async () => {
    vi.spyOn(accountApi, 'requestPhoneVerification').mockResolvedValue(issued({ id: 91 }))
    const check = vi.spyOn(accountApi, 'checkPhoneVerification').mockResolvedValue({ verified: true, expiresAt: futureExpiry() })
    const onVerified = vi.fn()
    render(<PhoneVerificationPanel purpose="CHANGE" token="access-token" onVerified={onVerified} />)

    const user = await requestFor('01012345678', 'my-password1')
    await user.click(screen.getByRole('button', { name: '인증 확인' }))

    expect(check).toHaveBeenCalledWith(91, CODE, { token: 'access-token' })
    expect(onVerified).toHaveBeenCalledWith(91, CODE)
    expect(screen.getByText('휴대전화 인증이 완료되었습니다.')).toBeInTheDocument()
  })

  // 번호는 비밀번호를 되찾는 유일한 수단이라 바꿀 때 현재 비밀번호를 다시 받는다(ACC-PHONE-006).
  it('asks the current password only when changing the number, and sends it with the request', async () => {
    const request = vi.spyOn(accountApi, 'requestPhoneVerification').mockResolvedValue(issued())
    const { unmount } = render(<PhoneVerificationPanel purpose="SIGNUP" onVerified={vi.fn()} />)
    expect(screen.queryByLabelText('현재 비밀번호')).not.toBeInTheDocument()
    unmount()

    render(<PhoneVerificationPanel purpose="CHANGE" token="access-token" onVerified={vi.fn()} />)
    await requestFor('01012345678', 'my-password1')

    expect(request).toHaveBeenCalledWith('01012345678', 'CHANGE', {
      token: 'access-token', channel: 'PC', currentPassword: 'my-password1',
    })
  })

  it('does not call the server without the current password', async () => {
    const request = vi.spyOn(accountApi, 'requestPhoneVerification')
    render(<PhoneVerificationPanel purpose="CHANGE" token="access-token" onVerified={vi.fn()} />)

    await requestFor()

    expect(request).not.toHaveBeenCalled()
    expect(screen.getByLabelText('현재 비밀번호')).toHaveAccessibleDescription('현재 비밀번호를 입력해주세요.')
  })

  it('shows a wrong current password under that field', async () => {
    vi.spyOn(accountApi, 'requestPhoneVerification').mockRejectedValue(new ApiError(422, 'VALIDATION_FAILED', 'invalid', [
      { field: 'currentPassword', code: 'CURRENT_PASSWORD_MISMATCH', message: '현재 비밀번호가 맞지 않습니다.' },
    ]))
    render(<PhoneVerificationPanel purpose="CHANGE" token="access-token" onVerified={vi.fn()} />)

    await requestFor('01012345678', 'wrong-one')

    expect(screen.getByLabelText('현재 비밀번호')).toHaveAccessibleDescription('현재 비밀번호가 맞지 않습니다.')
    expect(screen.getByLabelText('휴대전화번호')).not.toHaveAccessibleDescription(/비밀번호/)
  })

  it('explains a provider outage', async () => {
    vi.spyOn(accountApi, 'requestPhoneVerification').mockResolvedValue(issued())
    vi.spyOn(accountApi, 'checkPhoneVerification').mockRejectedValue(new ApiError(503, 'PROVIDER_UNAVAILABLE', 'down'))
    render(<PhoneVerificationPanel purpose="SIGNUP" onVerified={vi.fn()} />)

    const user = await requestFor()
    await user.click(screen.getByRole('button', { name: '인증 확인' }))

    expect(screen.getByRole('alert')).toHaveTextContent('인증 서비스와 연결하지 못했습니다')
  })

  it('runs entirely on preview data when USE_MOCK_API is on', async () => {
    // spy 없이 돌린다. 목업 모드가 서버를 부르면 여기서 잡힌다.
    runtime.USE_MOCK_API = true
    const fetchSpy = vi.spyOn(globalThis, 'fetch')
    const onVerified = vi.fn()
    render(<PhoneVerificationPanel purpose="CHANGE" token="token" onVerified={onVerified} />)

    const user = await requestFor('01012345678', 'preview-pw')
    expect(screen.getByText('GETIT 482913')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '인증 확인' }))

    expect(screen.getByText('휴대전화 인증이 완료되었습니다.')).toBeInTheDocument()
    expect(onVerified).toHaveBeenLastCalledWith(88, CODE)
    expect(fetchSpy).not.toHaveBeenCalled()
  })

  it('tells the caller only the first issuance is not an invalidation', async () => {
    vi.spyOn(accountApi, 'requestPhoneVerification').mockResolvedValue(issued())
    const onInvalidated = vi.fn()
    render(<PhoneVerificationPanel purpose="SIGNUP" onVerified={vi.fn()} onInvalidated={onInvalidated} />)

    await requestFor()

    expect(onInvalidated).not.toHaveBeenCalled()
  })

  it('invalidates a verified ticket when a new code supersedes it', async () => {
    vi.spyOn(accountApi, 'requestPhoneVerification').mockResolvedValue(issued())
    vi.spyOn(accountApi, 'checkPhoneVerification').mockResolvedValue({ verified: true, expiresAt: futureExpiry() })
    const onVerified = vi.fn()
    const onInvalidated = vi.fn()
    render(<PhoneVerificationPanel purpose="SIGNUP" onVerified={onVerified} onInvalidated={onInvalidated} />)

    const user = await requestFor()
    await user.click(screen.getByRole('button', { name: '인증 확인' }))
    expect(onVerified).toHaveBeenCalledExactlyOnceWith(88, CODE)

    await user.click(screen.getByRole('button', { name: '인증 코드 받기' }))

    expect(onInvalidated).toHaveBeenCalledOnce()
    expect(screen.queryByText('휴대전화 인증이 완료되었습니다.')).not.toBeInTheDocument()
  })

  it('never checks on its own — no polling burns the provider budget', async () => {
    vi.spyOn(accountApi, 'requestPhoneVerification').mockResolvedValue(issued())
    const check = vi.spyOn(accountApi, 'checkPhoneVerification')
    vi.useFakeTimers()
    render(<PhoneVerificationPanel purpose="SIGNUP" onVerified={vi.fn()} />)

    // 가짜 타이머 아래서는 userEvent가 자체 대기로 멈춘다. 여기서 필요한 것은
    // 발급 이후 "저절로" 호출이 생기는지뿐이라 fireEvent로 충분하다.
    fireEvent.change(screen.getByLabelText('휴대전화번호'), { target: { value: '01012345678' } })
    fireEvent.click(screen.getByRole('button', { name: '인증 코드 받기' }))
    await act(async () => { await vi.advanceTimersByTimeAsync(30_000) })

    expect(screen.getByText('GETIT 482913')).toBeInTheDocument()
    expect(check).not.toHaveBeenCalled()
  })
})
