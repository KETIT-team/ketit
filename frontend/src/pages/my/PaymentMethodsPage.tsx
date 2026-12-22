import { useCallback, useEffect, useRef, useState, type ChangeEvent, type FormEvent } from 'react'
import { ApiError, createIdempotencyKey, mutationKey, type MutationKey, tradeApi, type PaymentMethod, type PaymentMethodRegistration, type PaymentMethodRevocation } from '../../api'
import { useAuth } from '../../auth/AuthProvider'
import { issuer, shortNumber } from '../../features/my/paymentMethod'
import { USE_MOCK_API } from '../../config/runtime'
import Button from '../../features/common/Button'
import Modal from '../../features/common/Modal'
import TextField from '../../features/common/TextField'
import { CardFace, cardClass, EmptyNote, StatusPill } from '../../features/my/ui'

const emptyDraft = (): PaymentMethodRegistration => ({ cardNumber: '', cardExpirationYear: '', cardExpirationMonth: '', cardPassword: '', customerIdentityNumber: '', alias: '' })
const previewMethods: PaymentMethod[] = [
  { id: 7, issuerCode: '41', cardType: '신용', maskedNumber: '100576******8098', alias: '신한 자동결제', status: 'ACTIVE', version: 0, revocation: 'NONE' },
  { id: 4, issuerCode: '11', cardType: '체크', maskedNumber: '552003******1177', alias: '국민 예비', status: 'ACTIVE', version: 2, revocation: 'DEFERRED' },
]
const errorMessages: Record<string, string> = {
  VERSION_CONFLICT: '다른 곳에서 카드 정보가 변경되었습니다. 최신 목록을 다시 불러왔습니다.',
  PAYMENT_METHOD_REVOKED: '이미 해지된 카드입니다.',
  PAYMENT_METHOD_REVOCATION_PENDING: '결제 완료를 기다리며 해지가 보류 중인 카드입니다.',
  PAYMENT_METHOD_REQUIRED_FOR_SALE: '판매 중인 티켓이나 끝나지 않은 판매가 있어 마지막 카드는 삭제할 수 없습니다. 카드 교체를 이용해주세요.',
  PAYMENT_IN_PROGRESS: '이 카드로 진행 중인 결제가 있어 지금은 교체할 수 없습니다.',
  CARD_NUMBER_INVALID: '카드번호가 올바르지 않습니다. 카드에 적힌 16자리를 한 자리씩 다시 확인해주세요.',
  CARD_EXPIRED: '유효기간이 지난 카드입니다. 다른 카드를 등록해주세요.',
  CARD_NOT_REGISTRABLE: '카드사에서 등록을 거절했습니다. 카드번호·유효기간·비밀번호·생년월일을 다시 확인하시고, 국내에서 발급된 카드인지 확인해주세요.',
  IDEMPOTENCY_KEY_REUSED: '요청 내용이 변경되었습니다. 다시 시도해주세요.',
  IDEMPOTENCY_REQUEST_IN_PROGRESS: '이전 요청을 처리하고 있습니다. 잠시 후 다시 시도해주세요.',
  PROVIDER_UNAVAILABLE: '카드사에 연결할 수 없습니다. 같은 내용으로 다시 시도해주세요.',
  PROVIDER_RESULT_UNKNOWN: '카드사 처리 결과를 확인 중입니다. 같은 내용을 변경하지 말고 다시 시도해주세요.',
}
// ISO/IEC 7812 체크섬. 형식만 맞는 가짜 번호가 등록을 통과해 결제 시점에 처음 실패하는 것을 막는다.
function luhnValid(digits: string) {
  const sum = [...digits].reverse().reduce((acc, char, position) => {
    const digit = Number(char)
    if (position % 2 === 0) return acc + digit
    return acc + (digit * 2 > 9 ? digit * 2 - 9 : digit * 2)
  }, 0)
  return sum % 10 === 0
}
// 카드는 표기된 달의 말일까지 유효하다. YY는 2000년대로 읽는다 — 카드 유효기간에 1900년대는 없다.
function expired(year: string, month: string) {
  const now = new Date()
  const nowYm = (now.getFullYear() % 100) * 100 + now.getMonth() + 1
  return Number(year) * 100 + Number(month) < nowYm
}
function validate(draft: PaymentMethodRegistration) {
  const errors: Record<string, string> = {}
  if (!/^\d{16}$/.test(draft.cardNumber)) errors.cardNumber = '카드번호 숫자 16자리를 입력해주세요.'
  else if (!luhnValid(draft.cardNumber)) errors.cardNumber = '카드번호가 올바르지 않아요. 한 자리씩 다시 확인해주세요.'
  if (!/^\d{2}$/.test(draft.cardExpirationYear)) errors.cardExpirationYear = '연도 2자리를 입력해주세요.'
  else if (/^(0[1-9]|1[0-2])$/.test(draft.cardExpirationMonth) && expired(draft.cardExpirationYear, draft.cardExpirationMonth)) errors.cardExpirationYear = '유효기간이 지난 카드입니다.'
  if (!/^(0[1-9]|1[0-2])$/.test(draft.cardExpirationMonth)) errors.cardExpirationMonth = '01부터 12 사이의 월을 입력해주세요.'
  if (!/^\d{2}$/.test(draft.cardPassword)) errors.cardPassword = '카드 비밀번호 앞 2자리를 입력해주세요.'
  if (!/^(\d{6}|\d{10})$/.test(draft.customerIdentityNumber)) errors.customerIdentityNumber = '생년월일 6자리 또는 사업자등록번호 10자리를 입력해주세요.'
  if (!draft.alias.trim() || draft.alias.trim().length > 30) errors.alias = '별칭을 1~30자로 입력해주세요.'
  return errors
}
export default function PaymentMethodsPage() {
  const { token } = useAuth()
  const [methods, setMethods] = useState<PaymentMethod[]>(USE_MOCK_API ? previewMethods : [])
  const [loading, setLoading] = useState(!USE_MOCK_API)
  const [pageError, setPageError] = useState('')
  /**
   * 폼 제출이 거절된 이유. `pageError`와 나눠 둔다 — 그건 화면 맨 위에 뜨고 "다시 불러오기"를
   * 달고 있어서, 카드 등록 거절에 쓰면 모바일에서 제출 버튼 근처에 아무 반응이 없어 보이고
   * 권하는 행동(목록 재조회)도 틀린다.
   */
  const [formError, setFormError] = useState('')
  const [showRegistration, setShowRegistration] = useState(false)
  const [registration, setRegistration] = useState(emptyDraft)
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})
  const [editingAlias, setEditingAlias] = useState<number | null>(null)
  const [alias, setAlias] = useState('')
  /** 별칭 검증 오류는 칸 밑에 붙인다. `pageError`는 화면 맨 위에 `다시 불러오기`를 달고 뜨므로 이 경우엔 권하는 행동이 틀린다. */
  const [aliasError, setAliasError] = useState('')
  const [replacing, setReplacing] = useState<number | null>(null)
  const [replacement, setReplacement] = useState(emptyDraft)
  const [busy, setBusy] = useState<string | null>(null)
  const [result, setResult] = useState<PaymentMethodRevocation | null>(null)
  const [revoking, setRevoking] = useState<PaymentMethod | null>(null)
  const registerKey = useRef<MutationKey>(null)
  const replaceKey = useRef<MutationKey>(null)
  const revokeKeys = useRef(new Map<string, string>())

  const loadMethods = useCallback(async () => {
    if (!token || USE_MOCK_API) return
    setLoading(true); setPageError('')
    try { setMethods((await tradeApi.paymentMethods(token)).items) }
    catch (cause) { setPageError(cause instanceof ApiError ? cause.userMessage : '결제 카드를 불러오지 못했습니다.') }
    finally { setLoading(false) }
  }, [token])
  useEffect(() => { void Promise.resolve().then(loadMethods) }, [loadMethods])
  function apply(next: PaymentMethod) { setMethods((list) => list.some((item) => item.id === next.id) ? list.map((item) => item.id === next.id ? next : item) : [next, ...list]) }
  async function fail(cause: unknown, setFields?: (value: Record<string, string>) => void,
      show: (message: string) => void = setPageError) {
    if (cause instanceof ApiError) {
      setFields?.(Object.fromEntries(cause.fieldErrors.map((item) => [item.field, item.message])))
      show(errorMessages[cause.code] ?? cause.userMessage)
      if (cause.code === 'VERSION_CONFLICT') await loadMethods()
    } else show('요청을 처리하지 못했습니다.')
  }

  async function register(event: FormEvent) {
    event.preventDefault(); if (!token) return
    const draft = { ...registration, alias: registration.alias.trim() }
    const errors = validate(draft); setFieldErrors(errors); setPageError(''); setFormError('')
    if (Object.keys(errors).length) return
    setBusy('register')
    try {
      const next = USE_MOCK_API ? { id: Date.now(), issuerCode: '41', cardType: '신용', maskedNumber: `${draft.cardNumber.slice(0, 6)}******${draft.cardNumber.slice(-4)}`, alias: draft.alias, status: 'ACTIVE' as const, version: 0, revocation: 'NONE' as const } : await tradeApi.registerPaymentMethod(token, draft, mutationKey(registerKey, draft))
      apply(next); registerKey.current = null; setRegistration(emptyDraft()); setShowRegistration(false)
    } catch (cause) { await fail(cause, setFieldErrors, setFormError) } finally { setBusy(null) }
  }
  async function saveAlias(method: PaymentMethod) {
    if (!token) return
    const value = alias.trim(); if (!value || value.length > 30) { setAliasError('별칭을 1~30자로 입력해주세요.'); return }
    setBusy(`alias-${method.id}`); setPageError(''); setAliasError('')
    try { apply(USE_MOCK_API ? { ...method, alias: value, version: method.version + 1 } : await tradeApi.updatePaymentMethod(token, method.id, { version: method.version, alias: value })); setEditingAlias(null) }
    catch (cause) { await fail(cause) } finally { setBusy(null) }
  }
  async function replace(event: FormEvent, method: PaymentMethod) {
    event.preventDefault(); if (!token) return
    const draft = { ...replacement, alias: method.alias }
    const errors = validate(draft); setFieldErrors(errors); setPageError(''); setFormError('')
    if (Object.keys(errors).length) return
    const body = { version: method.version, cardNumber: draft.cardNumber, cardExpirationYear: draft.cardExpirationYear, cardExpirationMonth: draft.cardExpirationMonth, cardPassword: draft.cardPassword, customerIdentityNumber: draft.customerIdentityNumber }
    setBusy(`replace-${method.id}`)
    try {
      apply(USE_MOCK_API ? { ...method, maskedNumber: `${draft.cardNumber.slice(0, 6)}******${draft.cardNumber.slice(-4)}`, version: method.version + 1 } : await tradeApi.updatePaymentMethod(token, method.id, body, mutationKey(replaceKey, body)))
      replaceKey.current = null; setReplacement(emptyDraft()); setReplacing(null)
    } catch (cause) { await fail(cause, setFieldErrors, setFormError) } finally { setBusy(null) }
  }
  async function revoke(method: PaymentMethod) {
    if (!token) return
    const scope = `${method.id}:${method.version}`; const key = revokeKeys.current.get(scope) ?? createIdempotencyKey(); revokeKeys.current.set(scope, key)
    setBusy(`revoke-${method.id}`); setPageError('')
    try {
      const response = USE_MOCK_API ? { ...method, status: 'REVOKED' as const, revocation: 'COMPLETED' as const, version: method.version + 1, terminatedAgentIds: [], deferredAgentIds: [] } : await tradeApi.removePaymentMethod(token, method.id, method.version, key)
      apply(response); setResult(response); if (!USE_MOCK_API) await tradeApi.automaticPurchases(token); revokeKeys.current.delete(scope)
    } catch (cause) { await fail(cause) } finally { setBusy(null); setRevoking(null) }
  }

  return <div className="flex flex-col gap-5">
    <div><h1 className="sr-only">등록 카드</h1><p className="mt-1 text-xs leading-5 text-ink-secondary">구매 결제와 판매 취소 페널티에 사용하는 카드를 관리합니다.</p></div>
    {USE_MOCK_API && <p className="rounded-md border border-green-line bg-green-soft p-3 text-xs leading-5 text-brand-green">현재 화면은 계약 기반 API 미리보기입니다. 실제 카드 등록과 해지 확인에는 결제 서버 연결이 필요합니다.</p>}
    {pageError && <div role="alert" className="rounded-md bg-orange-soft p-3 text-sm font-semibold text-ink">{pageError}<button type="button" className="ml-2 underline" onClick={() => void loadMethods()}>다시 불러오기</button></div>}
    {result && <div role="status" className="rounded-md border border-green-line bg-green-soft p-3 text-sm text-brand-green">{result.revocation === 'DEFERRED' ? `결제 진행 중인 자동구매 ${result.deferredAgentIds.length}건 때문에 해지가 보류됐습니다.` : '카드 해지가 완료되었습니다.'} 연결 자동구매 종료 {result.terminatedAgentIds.length}건을 다시 조회했습니다.</div>}
    <section aria-labelledby="cards-title">
      <div className="mb-3 flex items-center justify-between gap-3"><h2 id="cards-title" className="text-base font-bold text-ink">등록된 결제 카드 ({methods.length})</h2><Button variant="secondary" onClick={() => { setShowRegistration((value) => !value); setPageError(''); setFormError(''); setFieldErrors({}) }}>카드 등록</Button></div>
      {showRegistration && <SecureCardForm title="새 카드 등록" draft={registration} setDraft={setRegistration} errors={fieldErrors} error={formError} busy={busy === 'register'} onSubmit={register} onCancel={() => { setShowRegistration(false); setRegistration(emptyDraft()); setFormError(''); setFieldErrors({}); registerKey.current = null }} includeIssuer />}
      {loading ? <div role="status" className={`${cardClass} animate-pulse text-sm text-ink-secondary`}>결제 카드를 불러오는 중입니다.</div> : methods.length === 0 ? (showRegistration ? null : <EmptyNote hint="자동구매나 판매 등록 전에 사용할 카드를 추가해주세요.">등록된 결제 카드가 없습니다</EmptyNote>) : <ul className="grid gap-3">{methods.map((method) => {
        const selectable = method.status === 'ACTIVE' && method.revocation === 'NONE'
        return <li key={method.id} className={cardClass}>
          <div className="flex items-start gap-3"><CardFace issuerCode={method.issuerCode} dimmed={method.status === 'REVOKED'} /><div className="min-w-0 flex-1"><div className="flex flex-wrap items-center justify-between gap-2"><strong className="truncate text-base text-ink">{method.alias}</strong><StatusPill on={selectable}>{method.revocation === 'DEFERRED' ? '해지 보류' : method.status === 'REVOKED' ? (method.revocation === 'COMPLETED' ? '해지 완료' : '등록 실패') : '사용 가능'}</StatusPill></div><p className="mt-1 text-sm text-ink-secondary">{issuer(method.issuerCode).name}카드{method.cardType ? ` ${method.cardType}` : ''} · {shortNumber(method.maskedNumber)}</p>{method.revocation === 'DEFERRED' && <p className="mt-2 text-xs leading-5 text-ink-secondary">결제가 끝날 때까지 해지가 보류되며 새 자동구매에는 선택할 수 없습니다.</p>}{method.status === 'REVOKED' && method.revocation === 'NONE' && <p className="mt-2 text-xs leading-5 text-ink-secondary">카드사가 등록을 거절해 남은 기록입니다. 카드 정보를 확인해 다시 등록해 주세요.</p>}</div></div>
          {editingAlias === method.id && <div className="mt-4 grid gap-3 border-t border-line pt-4"><TextField label="카드 별칭" value={alias} maxLength={30} onChange={(event) => { setAlias(event.target.value); setAliasError('') }} error={aliasError} /><div className="flex gap-2"><Button busy={busy === `alias-${method.id}`} onClick={() => void saveAlias(method)}>별칭 저장</Button><Button variant="secondary" onClick={() => { setEditingAlias(null); setAliasError('') }}>취소</Button></div></div>}
          {replacing === method.id && <SecureCardForm title="카드 교체" draft={replacement} setDraft={setReplacement} errors={fieldErrors} error={formError} busy={busy === `replace-${method.id}`} onSubmit={(event) => void replace(event, method)} onCancel={() => { setReplacing(null); setReplacement(emptyDraft()); setFormError(''); setFieldErrors({}); replaceKey.current = null }} />}
          {selectable && editingAlias !== method.id && replacing !== method.id && <div className="mt-4 flex flex-wrap gap-2 border-t border-line pt-3"><Button variant="secondary" onClick={() => { setEditingAlias(method.id); setAlias(method.alias); setAliasError(''); setPageError('') }}>별칭 수정</Button><Button variant="secondary" onClick={() => { setReplacing(method.id); setReplacement(emptyDraft()); setFieldErrors({}); setPageError('') }}>카드 교체</Button><Button variant="danger" disabled={busy === `revoke-${method.id}`} onClick={() => { setRevoking(method); setPageError('') }}>카드 해지</Button></div>}
        </li>})}</ul>}
    </section>
    {revoking && <Modal open onClose={() => { if (!busy) setRevoking(null) }} title="카드 해지 확인"><p className="mb-4 text-sm leading-6">‘{revoking.alias}’ 카드를 해지할까요? 이 카드에 연결된 자동구매가 종료될 수 있고, 해지한 카드는 되돌릴 수 없습니다.</p><div className="flex gap-2"><Button variant="secondary" disabled={busy === `revoke-${revoking.id}`} onClick={() => setRevoking(null)}>취소</Button><Button variant="danger" busy={busy === `revoke-${revoking.id}`} onClick={() => void revoke(revoking)}>카드 해지</Button></div></Modal>}
    <p className="text-xs leading-5 text-ink-secondary">카드번호 원문·비밀번호·생년월일은 등록 또는 교체 요청 동안만 사용하며 앱 상태나 브라우저 저장소에 보관하지 않습니다.</p>
  </div>
}

/** 실물 카드처럼 네 자리씩 끊어 보여준다. 상태에는 숫자만 남으므로 요청 본문은 그대로다. */
function groupDigits(digits: string) {
  return digits.replace(/(.{4})(?=.)/g, '$1 ')
}

function SecureCardForm({ title, draft, setDraft, errors, error, busy, onSubmit, onCancel, includeIssuer = false }: { title: string; draft: PaymentMethodRegistration; setDraft: (value: PaymentMethodRegistration) => void; errors: Record<string, string>; error?: string; busy: boolean; onSubmit: (event: FormEvent) => void; onCancel: () => void; includeIssuer?: boolean }) {
  const set = (field: keyof PaymentMethodRegistration) => (event: ChangeEvent<HTMLInputElement>) => setDraft({ ...draft, [field]: field === 'alias' ? event.target.value : event.target.value.replace(/\D/g, '') })
  /** 자동완성(`cc-exp-year`)은 `2029`처럼 네 자리로 채울 수 있다. 앞 두 자리로 자르면 `20`이 되므로 뒤 두 자리를 쓴다. */
  const setExpirationYear = (event: ChangeEvent<HTMLInputElement>) => {
    const digits = event.target.value.replace(/\D/g, '')
    setDraft({ ...draft, cardExpirationYear: digits.length === 4 ? digits.slice(2) : digits.slice(0, 2) })
  }

  /**
   * 카드번호만 따로 받는다. 표시는 네 자리씩 끊고 상태에는 숫자만 넣는다.
   *
   * <p>다시 그린 뒤 커서를 원래 자리로 돌려놓는다 — 안 하면 가운데 한 자리를 고칠 때마다
   * 커서가 끝으로 튀어, 오타를 줄이려고 넣은 장치가 오타를 만든다.
   */
  const setCardNumber = (event: ChangeEvent<HTMLInputElement>) => {
    const input = event.target
    const caret = input.selectionStart ?? input.value.length
    const digitsBeforeCaret = input.value.slice(0, caret).replace(/\D/g, '').length
    const digits = input.value.replace(/\D/g, '').slice(0, 16)
    setDraft({ ...draft, cardNumber: digits })
    requestAnimationFrame(() => {
      const shown = groupDigits(digits)
      let position = 0
      for (let seen = 0; position < shown.length && seen < digitsBeforeCaret; position++) {
        if (shown[position] !== ' ') seen++
      }
      input.setSelectionRange(position, position)
    })
  }
  /* 폼 전체를 `autoComplete="off"`로 두지 않는다 — 그러면 브라우저·Samsung Pass의 카드 자동완성과
     카메라 스캔이 통째로 막힌다. 카드번호·유효기간만 `cc-*`로 열고, 카드사 인증에만 쓰는
     비밀번호 앞자리·생년월일은 칸마다 끈다. 유효기간은 카드에 적힌 순서대로 월 → 연이다.
     자동완성이 채운 값도 상태에만 머물고 저장소에는 남기지 않는다(`payments/README.md`). */
  return <form className={`${cardClass} mb-3 grid gap-4 border-green-line!`} onSubmit={onSubmit} noValidate><div><h3 className="font-bold text-ink">{title}</h3><p className="mt-1 text-xs leading-5 text-ink-secondary">민감 정보는 이 요청에만 사용하고 화면을 닫으면 비웁니다.</p></div>{includeIssuer && <TextField label="카드 별칭" name="alias" autoComplete="off" placeholder="예: 자동구매 카드" maxLength={30} value={draft.alias} onChange={set('alias')} error={errors.alias} />}<TextField label="카드번호" name="cc-number" autoComplete="cc-number" inputMode="numeric" placeholder="1234 5678 9012 3456" maxLength={19} value={groupDigits(draft.cardNumber)} onChange={setCardNumber} error={errors.cardNumber} /><div className="grid grid-cols-2 items-start gap-3"><TextField label="유효기간 월" name="cc-exp-month" autoComplete="cc-exp-month" inputMode="numeric" placeholder="MM" maxLength={2} value={draft.cardExpirationMonth} onChange={set('cardExpirationMonth')} error={errors.cardExpirationMonth} /><TextField label="유효기간 연도" name="cc-exp-year" autoComplete="cc-exp-year" inputMode="numeric" placeholder="YY" maxLength={4} value={draft.cardExpirationYear} onChange={setExpirationYear} error={errors.cardExpirationYear} /></div><TextField label="카드 비밀번호 앞 2자리" name="cardPassword" autoComplete="off" type="password" inputMode="numeric" maxLength={2} value={draft.cardPassword} onChange={set('cardPassword')} error={errors.cardPassword} /><TextField label="생년월일 또는 사업자등록번호" name="customerIdentityNumber" autoComplete="off" inputMode="numeric" placeholder="숫자 6자리 또는 10자리" maxLength={10} value={draft.customerIdentityNumber} onChange={set('customerIdentityNumber')} error={errors.customerIdentityNumber} />{error && <p role="alert" className="rounded-md bg-orange-soft p-3 text-sm font-semibold text-ink">{error}</p>}<div className="flex gap-2"><Button type="submit" busy={busy}>{busy ? '처리 중…' : title}</Button><Button variant="secondary" onClick={onCancel}>취소</Button></div></form>
}
