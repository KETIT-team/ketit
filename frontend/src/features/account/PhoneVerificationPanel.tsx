import { useEffect, useState, type FormEvent } from 'react'
import { ApiError, accountApi, type PhoneVerificationIssued, type VerificationPurpose } from '../../api'
import { USE_MOCK_API } from '../../config/runtime'
import Button from '../common/Button'
import { buttonClass } from '../common/buttonStyles'
import TextField from '../common/TextField'
import { normalizePhoneNumber } from './phoneNumber'

const phonePattern = /^010\d{8}$/

const errorMessages: Record<string, string> = {
  PHONE_NUMBER_TAKEN: '다른 계정에서 이미 인증한 번호입니다.',
  PHONE_CODE_EXPIRED: '인증 시간이 만료되었습니다. 새 코드를 요청해주세요.',
  PHONE_CODE_DISCARDED: '이 인증 요청은 더 이상 사용할 수 없습니다. 새 코드를 요청해주세요.',
  PHONE_VERIFICATION_NOT_FOUND: '인증 요청을 찾을 수 없습니다. 새 코드를 요청해주세요.',
  FORBIDDEN: '이 인증 요청을 확인할 권한이 없습니다.',
  RATE_LIMITED: '요청이 너무 잦습니다. 잠시 후 다시 시도해주세요.',
  VALIDATION_FAILED: '입력 형식을 다시 확인해주세요.',
  PROVIDER_UNAVAILABLE: '인증 서비스와 연결하지 못했습니다. 잠시 후 다시 시도해주세요.',
}

const headings: Record<VerificationPurpose, string> = {
  SIGNUP: '가입에 필요한 휴대전화 인증',
  CHANGE: 'SMS 알림 받을 번호 인증',
  PASSWORD_RESET: '가입할 때 인증한 번호 확인',
}

function secondsUntil(value: string): number {
  return Math.max(0, Math.ceil((new Date(value).getTime() - Date.now()) / 1000))
}

function formatTimer(seconds: number): string {
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`
}

function maskPhoneNumber(phoneNumber: string): string {
  if (phoneNumber.length === 11) return `${phoneNumber.slice(0, 3)}-${phoneNumber.slice(3, 7).replace(/./g, '•')}-${phoneNumber.slice(7)}`
  return phoneNumber.replace(/.(?=.{4})/g, '•')
}

/** 1x1 투명 PNG. 미리보기에서 QR 자리를 보여주기 위한 것이고 스캔되지는 않는다. */
const previewQr = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=='

/** 미리보기 발급. 다른 패널(SettlementAccountPanel)과 같이 목업에서는 서버를 부르지 않는다. */
function previewIssued(channel: 'MOBILE' | 'PC'): PhoneVerificationIssued {
  const code = 'GETIT 482913'
  return {
    id: 88,
    code,
    sendTo: '1666-3538',
    smsUri: `sms:1666-3538?body=${encodeURIComponent(code)}`,
    qrCode: channel === 'PC' ? previewQr : null,
    expiresAt: new Date(Date.now() + 300_000).toISOString(),
  }
}

/** QR은 PC에서만 쓴다. jsdom·구형 브라우저에는 matchMedia가 없어 그 경우 PC로 본다. */
function currentChannel(): 'MOBILE' | 'PC' {
  return window.matchMedia?.('(pointer: coarse)').matches ? 'MOBILE' : 'PC'
}

export default function PhoneVerificationPanel({
  purpose,
  token,
  verifiedPhoneNumber = null,
  onVerified,
  onInvalidated,
}: {
  purpose: VerificationPurpose
  token?: string
  verifiedPhoneNumber?: string | null
  /** 소유 확인이 성립했을 때만 부른다. code는 그 티켓을 쓸 때 함께 제출해야 하는 증표다. */
  onVerified: (verificationId: number, code: string) => void | Promise<void>
  /**
   * 이미 넘긴 인증 건이 새 발급으로 무효가 됐다. 그 id를 들고 있는 화면만 넘기면 된다
   * — 가입 화면은 필요하고, 즉시 소진되는 CHANGE 화면은 필요 없다.
   */
  onInvalidated?: () => void
}) {
  const [phoneNumber, setPhoneNumber] = useState('')
  // 번호는 비밀번호를 되찾는 유일한 수단이라 바꿀 때만 현재 비밀번호를 다시 받는다(ACC-PHONE-006).
  const asksPassword = purpose === 'CHANGE'
  const [currentPassword, setCurrentPassword] = useState('')
  const [passwordError, setPasswordError] = useState('')
  const [issued, setIssued] = useState<PhoneVerificationIssued | null>(null)
  const [verifiedNumber, setVerifiedNumber] = useState<string | null>(null)
  const [settledId, setSettledId] = useState<number | null>(null)
  const [remainingSeconds, setRemainingSeconds] = useState(0)
  const [phoneError, setPhoneError] = useState('')
  const [checkError, setCheckError] = useState('')
  const [message, setMessage] = useState('')
  const [pendingNotice, setPendingNotice] = useState('')
  const [syncWarning, setSyncWarning] = useState('')
  const [requesting, setRequesting] = useState(false)
  const [checking, setChecking] = useState(false)

  // 남은 시간 표시 전용 타이머다. 여기서 check를 부르지 않는다 — 폴링은 제공자
  // 호출 예산(월 10,000건)을 인증 한 건에 100호출씩 태운다.
  useEffect(() => {
    if (!issued) return
    const update = () => setRemainingSeconds(secondsUntil(issued.expiresAt))
    update()
    const timer = window.setInterval(update, 1_000)
    return () => window.clearInterval(timer)
  }, [issued])

  const expired = Boolean(issued) && remainingSeconds === 0

  async function requestCode(event: FormEvent) {
    event.preventDefault()
    const normalized = normalizePhoneNumber(phoneNumber)
    setPhoneError('')
    setPasswordError('')
    setCheckError('')
    setMessage('')
    setPendingNotice('')
    setSyncWarning('')
    const badPhone = !phonePattern.test(normalized)
    const missingPassword = asksPassword && currentPassword === ''
    if (badPhone) setPhoneError('휴대전화번호는 010으로 시작하는 숫자 11자리입니다.')
    if (missingPassword) setPasswordError('현재 비밀번호를 입력해주세요.')
    if (badPhone || missingPassword) return
    setRequesting(true)
    const channel = currentChannel()
    try {
      const next = USE_MOCK_API
        ? previewIssued(channel)
        : await accountApi.requestPhoneVerification(normalized, purpose, {
          token, channel, ...(asksPassword ? { currentPassword } : {}),
        })
      setPhoneNumber(normalized)
      // 발급이 끝나면 비밀번호를 들고 있을 까닭이 없다. 새 코드를 다시 받을 때 한 번 더 묻는다.
      setCurrentPassword('')
      setIssued(next)
      setRemainingSeconds(secondsUntil(next.expiresAt))
      // 발급은 같은 번호·목적의 이전 행을 폐기한다. 이미 넘긴 id가 있으면 그것도 버린다.
      setVerifiedNumber(null)
      if (settledId !== null) {
        setSettledId(null)
        onInvalidated?.()
      }
    } catch (cause) {
      if (cause instanceof ApiError) {
        const wrongPassword = cause.fieldMessage('currentPassword')
        if (wrongPassword) setPasswordError(wrongPassword)
        else setPhoneError(cause.fieldMessage('phoneNumber') ?? errorMessages[cause.code] ?? cause.userMessage)
      } else setPhoneError('인증 코드를 요청하지 못했습니다.')
    } finally {
      setRequesting(false)
    }
  }

  async function check(event: FormEvent) {
    event.preventDefault()
    if (!issued) return
    setCheckError('')
    setPendingNotice('')
    setSyncWarning('')
    setChecking(true)
    try {
      const result = USE_MOCK_API
        ? { verified: true, expiresAt: issued.expiresAt }
        : await accountApi.checkPhoneVerification(issued.id, issued.code, { token })
      if (!result.verified) {
        setPendingNotice('아직 문자가 도착하지 않았습니다. 문자를 보낸 뒤 다시 눌러주세요.')
        return
      }
      const verificationId = issued.id
      const verificationCode = issued.code
      setSettledId(verificationId)
      setVerifiedNumber(phoneNumber)
      setIssued(null)
      setMessage('휴대전화 인증이 완료되었습니다.')
      try {
        await onVerified(verificationId, verificationCode)
      } catch {
        setSyncWarning('인증은 완료됐지만 프로필을 새로 불러오지 못했습니다. 화면을 다시 열어 확인해주세요.')
      }
    } catch (cause) {
      if (cause instanceof ApiError) {
        setCheckError(errorMessages[cause.code] ?? cause.userMessage)
      } else setCheckError('인증을 확인하지 못했습니다.')
    } finally {
      setChecking(false)
    }
  }

  const currentVerifiedNumber = verifiedNumber ?? verifiedPhoneNumber

  return (
    <section className="grid gap-5" aria-labelledby="phone-verification-title">
      <div>
        <p className="text-xs font-bold text-ink-secondary">휴대전화 인증</p>
        <h2 id="phone-verification-title" className="mt-1 text-lg font-black text-ink">
          {currentVerifiedNumber ? '인증된 번호 관리' : headings[purpose]}
        </h2>
        {currentVerifiedNumber && (
          <p className="mt-2 rounded-md border border-green-line bg-green-soft px-3 py-2.5 text-sm font-bold text-brand-green">
            인증 완료 {maskPhoneNumber(currentVerifiedNumber)}
          </p>
        )}
        <p className="mt-2 text-xs leading-5 text-ink-secondary">
          코드는 발급 후 5분 동안 유효합니다. 문자를 보낸 뒤 인증 확인을 눌러주세요.
        </p>
      </div>

      <form className="grid gap-3" onSubmit={requestCode} noValidate>
        <TextField
          label={currentVerifiedNumber ? '새 휴대전화번호' : '휴대전화번호'}
          type="tel"
          inputMode="numeric"
          autoComplete="tel"
          placeholder="01012345678"
          // 13은 `010-1234-5678`에 딱 맞는 길이라 자동완성이 채우는 `+82 10-1234-5678`(16자)이
          // 잘려 뒷자리가 사라졌다. `+82 (0)10-1234-5678`(19자)까지 받을 만큼 둔다.
          maxLength={20}
          value={phoneNumber}
          onChange={(event) => setPhoneNumber(event.target.value)}
          error={phoneError}
          disabled={requesting || checking}
        />
        {asksPassword && (
          <TextField
            label="현재 비밀번호"
            type="password"
            autoComplete="current-password"
            value={currentPassword}
            onChange={(event) => setCurrentPassword(event.target.value)}
            error={passwordError}
            disabled={requesting || checking}
          />
        )}
        <Button type="submit" variant="secondary" busy={requesting} className="w-full">
          {requesting ? '요청 중…' : issued ? '새 코드 다시 받기' : '인증 코드 받기'}
        </Button>
      </form>

      {issued && (
        <form className="grid gap-3 border-t border-line pt-5" onSubmit={check} noValidate>
          <p className="text-sm text-ink-secondary">{`${issued.sendTo}로 아래 내용을 그대로 보내주세요.`}</p>
          <p className="rounded-md border border-line bg-page px-3 py-4 text-center text-2xl font-black tracking-[0.08em] text-ink">
            {issued.code}
          </p>
          <a href={issued.smsUri} className={buttonClass('secondary')}>문자 앱으로 보내기</a>
          {issued.qrCode && (
            <div className="grid justify-items-center gap-2">
              <img src={issued.qrCode} alt="문자 보내기 QR 코드" className="h-40 w-40" />
              <p className="text-xs text-ink-secondary">휴대폰으로 QR을 스캔하면 문자 앱이 열립니다.</p>
            </div>
          )}
          <p className="text-xs text-ink-secondary">
            남은 시간 <strong className={expired ? 'text-red-800' : 'text-ink'}>{formatTimer(remainingSeconds)}</strong>
          </p>
          <p className="text-xs text-ink-secondary">문자 요금은 발신자 부담입니다.</p>
          {pendingNotice && <p role="status" className="text-sm text-ink-secondary">{pendingNotice}</p>}
          {checkError && <p role="alert" className="text-sm text-red-800">{checkError}</p>}
          <Button type="submit" busy={checking} disabled={expired} className="w-full">
            {checking ? '확인 중…' : '인증 확인'}
          </Button>
          {expired && <p role="alert" className="text-sm text-red-800">인증 시간이 만료되었습니다. 새 코드를 요청해주세요.</p>}
        </form>
      )}

      {message && <p role="status" className="text-sm font-bold text-brand-green">{message}</p>}
      {syncWarning && <p role="alert" className="text-sm text-red-800">{syncWarning}</p>}
    </section>
  )
}
