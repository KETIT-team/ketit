import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router'
import { ApiError, mutationKey, type MutationKey, tradeApi, type LinkedAccount, type LinkedAccountRegistration, type LinkedAccountState } from '../../api'
import { USE_MOCK_API } from '../../config/runtime'
import Button from '../common/Button'
import { buttonClass } from '../common/buttonStyles'
import TextField from '../common/TextField'
import { cardClass, EmptyNote, StatusPill } from '../my/ui'

/**
 * 정산 계좌 은행 목록. **가나다순이고, 영문 머리글(`KEB`·`SC`)은 떼고 읽은 이름으로 줄 세운다** —
 * 사람들은 하나은행을 ㅎ에서, SC제일은행을 ㅈ에서 찾는다. 로캘 정렬을 그대로 쓰면 둘이 맨 끝으로
 * 밀려 목록 어디에도 없는 것처럼 보인다.
 *
 * 코드는 SSAFY 금융망 은행 코드다(`inquireBankCodes`). 계약 문서에 목록 자체는 없고, 1원 송금
 * (`openAccountAuth`)은 은행 코드를 받지 않으며 저장되는 `bank_code`는 예금주 조회 응답값이다
 * (`ACC-BANK-002`). 그래서 여기서 고른 값은 사용자의 확인용이고 인증 성패를 바꾸지 않는다.
 *
 * `한국은행`(001)을 남겨 두는 이유: 실제 은행과 달리 교육용 금융망에서는 개인 계좌가 001에 열린다.
 * 가입 시 서버가 여는 데모 계좌의 상품이 `001-…`이다(`GETIT_SSAFY_DEMAND_DEPOSIT_PRODUCT`).
 * 지우면 그 계좌를 가진 사람이 자기 은행을 찾지 못한다.
 */
const BANKS: ReadonlyArray<readonly [code: string, name: string]> = [
  ['039', '경남은행'], ['034', '광주은행'], ['004', '국민은행'], ['003', '기업은행'], ['011', '농협은행'],
  ['032', '대구은행'], ['002', '산업은행'], ['045', '새마을금고'], ['027', '시티은행'], ['088', '신한은행'],
  ['999', '싸피은행'], ['020', '우리은행'], ['037', '전북은행'], ['023', 'SC제일은행'], ['035', '제주은행'],
  ['090', '카카오뱅크'], ['081', 'KEB하나은행'], ['001', '한국은행'],
]
const bankName = (code: string) => BANKS.find(([value]) => value === code)?.[1]

const emptyDraft = (): LinkedAccountRegistration => ({ bankCode: '', accountNo: '', holderName: '' })
const previewVerified: LinkedAccount = { id: 12, bankCode: '004', maskedAccountNo: '•••••••• 4821', holderName: '김싸피', verified: true, verifiedAt: '2026-08-26T18:03:11+09:00', purpose: ['SETTLEMENT'] }
const errors: Record<string, string> = {
  LINKED_ACCOUNT_DUPLICATE: '이미 정산 계좌로 인증된 계좌입니다.',
  ACCOUNT_NUMBER_INVALID: '계좌번호를 확인해주세요.',
  ACCOUNT_NOT_VERIFIABLE: '금융기관에서 확인할 수 없는 계좌입니다.',
  LINKED_ACCOUNT_ALREADY_VERIFIED: '이미 인증이 완료된 계좌입니다.',
  ACCOUNT_AUTH_NOT_ISSUED: '1원이 보내지지 않았어요. 1원을 다시 보내 주세요.',
  ACCOUNT_AUTH_EXPIRED: '인증 시간 10분이 지났어요. 1원을 다시 보내 주세요.',
  AUTH_CODE_MISMATCH: '입금 내역의 인증 코드와 일치하지 않습니다.',
  IDEMPOTENCY_KEY_REUSED: '요청 내용이 변경되었습니다. 다시 시도해주세요.',
  IDEMPOTENCY_REQUEST_IN_PROGRESS: '이전 요청을 처리하고 있습니다. 잠시 후 같은 내용으로 다시 시도해주세요.',
  PROVIDER_UNAVAILABLE: '금융기관에 연결할 수 없습니다. 같은 내용으로 다시 시도해주세요.',
  PROVIDER_RESULT_UNKNOWN: '금융기관 처리 결과를 확인 중입니다. 같은 내용을 변경하지 말고 다시 시도해주세요.',
  RATE_LIMITED: '요청이 너무 많습니다. 잠시 후 다시 시도해주세요.',
}
/**
 * 그 코드로는 더 인증할 수 없다는 검증 오류. 서버는 같은 계좌를 다시 연결하면 그 계좌로 1원을 다시
 * 보내고 시도 횟수도 새로 센다(`ACC-BANK-003`). 그래서 입력칸을 걷고 다시 보낼 길을 연다 — 전에는
 * 죽은 코드의 입력칸이 남고 연결 버튼이 숨어 새로고침해도 같은 화면이었다.
 */
const deadCode: Record<string, string> = {
  ACCOUNT_AUTH_EXPIRED: errors.ACCOUNT_AUTH_EXPIRED,
  ACCOUNT_AUTH_NOT_ISSUED: errors.ACCOUNT_AUTH_NOT_ISSUED,
  // 검증의 429는 요청이 많아서가 아니라 그 코드를 5번 틀려 폐기된 것이다.
  RATE_LIMITED: '5번 틀려 이 코드는 더 쓸 수 없어요. 1원을 다시 보내 주세요.',
}

export default function SettlementAccountPanel({ token }: { token: string }) {
  const [state, setState] = useState<LinkedAccountState>(USE_MOCK_API ? { verified: previewVerified, pending: null } : { verified: null, pending: null })
  const [loading, setLoading] = useState(!USE_MOCK_API)
  const [connecting, setConnecting] = useState(false)
  const [verifying, setVerifying] = useState(false)
  const [showForm, setShowForm] = useState(false)
  const [draft, setDraft] = useState(emptyDraft)
  const [authCode, setAuthCode] = useState('')
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})
  const [message, setMessage] = useState('')
  const [error, setError] = useState('')
  const [resultUnknown, setResultUnknown] = useState(false)
  // 이 화면에서 마지막으로 1원을 보낸 계좌. 응답은 마스킹뿐이라 새로고침하면 다시 적어야 한다.
  const [lastRequest, setLastRequest] = useState<LinkedAccountRegistration | null>(null)
  const [canResend, setCanResend] = useState(false)
  const connectKey = useRef<MutationKey>(null)
  const errorBanner = useRef<HTMLDivElement>(null)
  const verifyKey = useRef<MutationKey>(null)
  // 판매 등록 전제 화면(`SellPrerequisites`)은 `?from=sell`을 붙여 여기로 보낸다. 인증을 마친 사람이
  // 하던 일로 돌아갈 길이 문구 한 줄뿐이었다 — 판매 초안은 `/sell`이 스스로 복원한다.
  const [searchParams] = useSearchParams()
  const fromSell = searchParams.get('from') === 'sell'
  const [justVerified, setJustVerified] = useState(false)

  const load = useCallback(async () => {
    if (USE_MOCK_API) return
    setLoading(true)
    try { setState(await tradeApi.linkedAccounts(token)); setError('') }
    catch (cause) { setError(cause instanceof ApiError ? cause.userMessage : '정산 계좌 상태를 불러오지 못했습니다.') }
    finally { setLoading(false) }
  }, [token])
  useEffect(() => { void Promise.resolve().then(load) }, [load])
  useEffect(() => { if (error) errorBanner.current?.focus() }, [error])

  function validateDraft(value: LinkedAccountRegistration) {
    const next: Record<string, string> = {}
    if (!bankName(value.bankCode)) next.bankCode = '은행을 선택해주세요.'
    if (!/^\d{1,16}$/.test(value.accountNo)) next.accountNo = '계좌번호 숫자 1~16자를 입력해주세요.'
    if (!value.holderName.trim() || value.holderName.trim().length > 60) next.holderName = '예금주명을 1~60자로 입력해주세요.'
    return next
  }
  function handleError(cause: unknown) {
    if (cause instanceof ApiError) {
      setFieldErrors(Object.fromEntries(cause.fieldErrors.map((item) => [item.field, item.message])))
      setError(errors[cause.code] ?? cause.userMessage)
      setResultUnknown(cause.code === 'PROVIDER_RESULT_UNKNOWN')
    } else setError('요청을 처리하지 못했습니다.')
  }
  function clearNotices() { setError(''); setMessage(''); setResultUnknown(false); setCanResend(false) }
  async function send(value: LinkedAccountRegistration) {
    setConnecting(true)
    try {
      const pending = USE_MOCK_API ? { id: 15, bankCode: value.bankCode, maskedAccountNo: `•••••••• ${value.accountNo.slice(-4)}`, holderName: value.holderName, verified: false, verifiedAt: null, purpose: ['SETTLEMENT'] as ['SETTLEMENT'] } : await tradeApi.createLinkedAccount(token, value, mutationKey(connectKey, value))
      setState((current) => ({ ...current, pending })); setLastRequest(value); setDraft(emptyDraft()); setShowForm(false); setMessage('1원을 보냈습니다. 입금 내역의 4자리 코드를 확인해주세요.'); connectKey.current = null
    } catch (cause) { handleError(cause) } finally { setConnecting(false) }
  }
  async function connect(event?: FormEvent) {
    event?.preventDefault()
    const value = { bankCode: draft.bankCode.trim(), accountNo: draft.accountNo.replace(/\D/g, ''), holderName: draft.holderName.trim() }
    const invalid = validateDraft(value); setFieldErrors(invalid); clearNotices()
    if (Object.keys(invalid).length) return
    await send(value)
  }
  function resend() {
    if (!lastRequest) return
    clearNotices(); void send(lastRequest)
  }
  async function verify(event?: FormEvent) {
    event?.preventDefault(); if (!state.pending) return
    setFieldErrors({}); clearNotices()
    if (!/^\d{4}$/.test(authCode)) { setFieldErrors({ authCode: '인증 코드 숫자 4자리를 입력해주세요.' }); return }
    const request = { linkedAccountId: state.pending.id, authCode }
    setVerifying(true)
    try {
      const verified = USE_MOCK_API ? { ...state.pending, verified: true, verifiedAt: new Date().toISOString() } : await tradeApi.verifyLinkedAccount(token, state.pending.id, authCode, mutationKey(verifyKey, request))
      setState({ verified, pending: null }); setAuthCode(''); setLastRequest(null); setJustVerified(true); setMessage('정산 계좌 인증이 완료되었습니다. 이제 매물을 등록할 수 있습니다.'); verifyKey.current = null
    } catch (cause) {
      handleError(cause)
      if (cause instanceof ApiError && deadCode[cause.code]) {
        setError(deadCode[cause.code]); setState((current) => ({ ...current, pending: null })); setAuthCode(''); verifyKey.current = null
        if (lastRequest) setCanResend(true)
        else setShowForm(true)
      }
    } finally { setVerifying(false) }
  }

  return <section className="grid gap-4" aria-labelledby="settlement-title">
    <div><h2 id="settlement-title" className="text-base font-bold text-ink">판매 대금 정산 계좌</h2><p className="mt-1 text-xs leading-5 text-ink-secondary">판매 정산만 받는 계좌입니다. 구매와 카드 환불에는 필요하지 않습니다.</p></div>
    {USE_MOCK_API && <p className="rounded-md border border-green-line bg-green-soft p-3 text-xs leading-5 text-brand-green">현재 화면은 계약 기반 API 미리보기입니다. 실제 1원 송금과 인증 확인에는 금융 서버 연결이 필요합니다.</p>}
    {loading ? <div role="status" className="rounded-md bg-surface p-4 text-sm text-ink-secondary shadow-sm">정산 계좌 상태를 불러오는 중입니다.</div> : <>
      {state.verified ? <AccountCard account={state.verified} label="인증 완료 · 정산 수령 계좌" /> : <EmptyNote hint="판매 매물을 등록하려면 먼저 1원 인증을 완료해주세요.">인증된 정산 계좌가 없습니다</EmptyNote>}
      {state.pending && <div className="grid gap-3 rounded-md border border-green-line bg-surface p-4 shadow-sm"><AccountCard account={state.pending} label={state.verified ? '새 계좌 인증 진행 중 · 기존 계좌 유지' : '인증 진행 중 · 아직 정산 불가'} plain /><p className="text-xs leading-5 text-ink-secondary">입금 적요의 4자리 코드는 10분 동안 쓸 수 있고, 5번 틀리면 1원을 다시 받아야 해요.</p><form className="grid gap-3" onSubmit={(event) => void verify(event)} noValidate><TextField label="1원 인증 코드" inputMode="numeric" autoComplete="one-time-code" maxLength={4} value={authCode} onChange={(event) => setAuthCode(event.target.value.replace(/\D/g, ''))} error={fieldErrors.authCode} /><Button type="submit" busy={verifying}>{verifying ? '확인 중…' : '계좌 인증 완료'}</Button></form></div>}
    </>}
    {error && <div ref={errorBanner} tabIndex={-1} role="alert" className="rounded-md bg-orange-soft p-3 text-sm font-semibold text-ink">{error}{resultUnknown && <button type="button" className="ml-2 underline" onClick={() => state.pending ? void verify() : void connect()}>같은 요청 다시 확인</button>}</div>}
    {canResend && lastRequest && <Button busy={connecting} onClick={resend}>{connecting ? '보내는 중…' : '1원 다시 보내기'}</Button>}
    {message && <p role="status" className="rounded-md border border-green-line bg-green-soft p-3 text-sm font-bold text-brand-green">{message}</p>}
    {justVerified && state.verified && !state.pending && <Link to="/sell" className={buttonClass()}>{fromSell ? '판매 등록 계속하기' : '판매 등록하기'}</Link>}
    {/* 코드를 기다리는 동안에도 연다 — 번호를 잘못 적어 남의 예금주가 떠도 10분을 기다려야 했다. */}
    <Button variant="secondary" onClick={() => { setShowForm((value) => !value); clearNotices(); setFieldErrors({}); setJustVerified(false) }}>{state.pending ? '다른 계좌로 연결' : state.verified ? '정산 계좌 교체' : '정산 계좌 연결'}</Button>
    {showForm && <form className="grid gap-4 rounded-md border border-line bg-surface p-4 shadow-sm" onSubmit={connect} noValidate autoComplete="off"><div><h3 className="font-bold text-ink">{state.verified ? '새 정산 계좌 연결' : '정산 계좌 연결'}</h3><p className="mt-1 text-xs leading-5 text-ink-secondary">인증에 성공하기 전까지 기존 정산 계좌는 그대로 유지됩니다.</p></div><div className="grid gap-2"><label htmlFor="linked-account-bank" className="text-sm font-bold text-ink">은행</label><select id="linked-account-bank" aria-describedby="linked-account-bank-hint" autoFocus value={draft.bankCode} onChange={(event) => setDraft({ ...draft, bankCode: event.target.value })} aria-invalid={fieldErrors.bankCode ? true : undefined} className="min-h-12 w-full min-w-0 rounded-md border border-line bg-surface px-3 text-base text-ink"><option value="">은행을 선택해주세요</option>{BANKS.map(([code, name]) => <option key={code} value={code}>{name}</option>)}</select><p id="linked-account-bank-hint" className="text-xs text-ink-secondary">목록에 없는 은행은 아직 지원하지 않아요</p>{fieldErrors.bankCode && <p role="alert" className="text-sm text-red-800">{fieldErrors.bankCode}</p>}</div><TextField label="계좌번호" inputMode="numeric" placeholder="하이픈 없이 숫자만" maxLength={16} value={draft.accountNo} onChange={(event) => setDraft({ ...draft, accountNo: event.target.value.replace(/\D/g, '') })} error={fieldErrors.accountNo} /><TextField label="예금주명" maxLength={60} value={draft.holderName} onChange={(event) => setDraft({ ...draft, holderName: event.target.value })} error={fieldErrors.holderName} hint="최종 예금주명은 금융기관 조회 결과로 표시됩니다." /><div className="flex gap-2"><Button type="submit" busy={connecting}>{connecting ? '연결 중…' : '1원 보내기'}</Button><Button variant="secondary" onClick={() => { setShowForm(false); setDraft(emptyDraft()); connectKey.current = null }}>취소</Button></div></form>}
  </section>
}

function AccountCard({ account, label, plain = false }: { account: LinkedAccount; label: string; plain?: boolean }) {
  return <div className={plain ? '' : cardClass}><div className="flex items-start justify-between gap-3"><div><strong className="text-sm text-ink">{account.holderName}</strong><p className="mt-1 text-sm text-ink-secondary">{bankName(account.bankCode) ?? `은행 ${account.bankCode}`}</p><p className="text-sm tabular-nums text-ink-secondary">{account.maskedAccountNo}</p></div><StatusPill on={account.verified}>{label}</StatusPill></div></div>
}
