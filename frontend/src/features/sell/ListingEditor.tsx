import { useEffect, useRef, useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { ApiError, type Listing, type PerformanceSummary } from '../../api'
import Button from '../common/Button'
import { buttonClass } from '../common/buttonStyles'
import TextField from '../common/TextField'
import { ErrorState, FieldErrors, LoadingState } from '../common/AsyncState'
import { won } from '../../data/mockData'
import { draftFromListing, listingPayload, newListingDraft, payoutPreview, seoulInput, validateListing, type GradeResult, type ListingDraft } from './listingForm'
import type { ListingWorkspace, SellerEligibility } from './listingWorkspace'
import TicketOcr from './TicketOcr'
import { applyOcrSuggestion } from './ocrSuggestions'
import titleWithoutVenue from '../market/performanceTitle'

const inputStyle = 'min-h-12 w-full min-w-0 rounded-md border border-line bg-surface px-3 text-base text-ink disabled:bg-soft'
const deliveryOptions = [['PIN', '모바일 PIN'], ['ONSITE', '현장 전달'], ['SHIPPING', '배송 (3,000원)'], ['OTHER', '기타']] as const
/** 서버 필드 오류를 화면 라벨로 옮긴다. 없으면 API 필드명이 그대로 사용자에게 보인다. */
const fieldLabels: Record<string, string> = {
  performanceId: '공연', sessionStartsAt: '공연 회차 일시', quantity: '매수', seatType: '좌석 형태',
  seatGrade: '좌석 등급', floor: '층', zone: '구역', rowNo: '열', seatNumbers: '좌석 번호',
  entryNo: '입장 번호', sellerAttestedAdjacent: '연석 보증', delivery: '전달 방법', type: '판매 방식',
  price: '1매당 판매가', faceValue: '1매당 정가', negotiable: '가격제안 허용', description: '설명',
  'dutch.startPrice': '1매당 시작가', 'dutch.floorPrice': '1매당 최저가',
  'dutch.stepAmount': '하락폭', 'dutch.stepIntervalMin': '하락 간격',
}
function Section({ title, children }: { title: string; children: ReactNode }) {
  return <section className="grid min-w-0 gap-4 rounded-lg border border-line bg-surface p-4 sm:p-6"><h2 className="text-base font-extrabold">{title}</h2>{children}</section>
}
export default function ListingEditor({ api, token, eligibility, original, onSaved, onReload }: {
  api: ListingWorkspace; token: string; eligibility: SellerEligibility; original?: Listing; onSaved: (id: number) => void; onReload: () => void
}) {
  const [draft, setDraft] = useState<ListingDraft>(() => original ? draftFromListing(original) : { ...newListingDraft })
  const [negotiable, setNegotiable] = useState(original?.negotiable ?? false)
  const [performance, setPerformance] = useState<PerformanceSummary | null>(null)
  const [performanceId, setPerformanceId] = useState(original?.performanceId ?? 0)
  const [performances, setPerformances] = useState<PerformanceSummary[]>([])
  const [query, setQuery] = useState('')
  const [searchedQuery, setSearchedQuery] = useState('')
  const [cursor, setCursor] = useState<string | null>(null)
  const [searching, setSearching] = useState(false)
  const [searchError, setSearchError] = useState<unknown>(null)
  const [sessions, setSessions] = useState<{ id: number; startsAt: string }[]>([])
  const [sessionCursor, setSessionCursor] = useState<string | null>(null)
  const [sessionLoading, setSessionLoading] = useState(false)
  const [grades, setGrades] = useState<GradeResult | null>(null)
  const [metadataError, setMetadataError] = useState<unknown>(null)
  const [metadataLoading, setMetadataLoading] = useState(false)
  const [metadataRetry, setMetadataRetry] = useState(0)
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [submitError, setSubmitError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)
  const submitting = useRef(false)
  const searchRequest = useRef(0)
  const selectedPerformance = useRef(performanceId)
  const onlyDescription = !!original && original.status !== 'AVAILABLE'
  const sellerBlocked = !original && (!eligibility.verifiedAccount || !eligibility.activeCard || eligibility.sellerStatus !== 'ACTIVE')
  const change = <K extends keyof ListingDraft>(key: K, value: ListingDraft[K]) => setDraft((current) => ({ ...current, [key]: value }))
  const formRef = useRef<HTMLFormElement>(null)

  /**
   * 첫 오류로 화면을 옮긴다. 섹션이 여섯 개인 긴 폼에서 버튼은 맨 아래, 오류는 위쪽에
   * 뜬다 — 데려가지 않으면 사용자에게는 "아무 반응이 없다"로 보인다. 오류 표시 자체는
   * TextField가 role="alert"·aria-invalid로 이미 그린다.
   */
  const focusFirstError = () => {
    // setErrors 직후에는 아직 그려지지 않았다. 페인트 뒤에 찾는다.
    requestAnimationFrame(() => {
      const form = formRef.current
      if (!form) return
      const target = form.querySelector<HTMLElement>('[aria-invalid="true"]') ?? form.querySelector<HTMLElement>('[role="alert"]')
      target?.scrollIntoView({ block: 'center', behavior: 'smooth' })
      if (target instanceof HTMLInputElement || target instanceof HTMLTextAreaElement || target instanceof HTMLSelectElement) target.focus({ preventScroll: true })
    })
  }
  /** 버튼이 비활성인 이유. 화면에 적지 않으면 "등록이 안 되는 앱"으로 읽힌다. */
  const blockedReason = sellerBlocked ? '판매 조건을 먼저 충족해주세요.'
    : metadataLoading ? '공연 정보를 불러오는 중입니다.'
    : metadataError ? '공연 정보를 불러오지 못했습니다. 위에서 다시 불러와주세요.'
    : !grades ? '공연을 검색해 선택하면 등록할 수 있습니다.'
    : submitError instanceof ApiError && submitError.status === 409 ? '매물 상태가 바뀌었습니다. 최신 상태를 다시 불러와주세요.'
    : null

  useEffect(() => {
    selectedPerformance.current = performanceId
    if (!performanceId) return
    let active = true
    // Clear stale metadata while synchronizing a different catalog resource.
    // eslint-disable-next-line react/set-state-in-effect
    setMetadataLoading(true); setMetadataError(null); setGrades(null); setSessions([]); setSessionCursor(null)
    Promise.all([api.performance(performanceId), api.sessions(performanceId), api.seatGrades(performanceId)])
      .then(([show, sessionPage, gradePage]) => {
        if (!active) return
        setPerformance(show); setSessions(sessionPage.items); setSessionCursor(sessionPage.nextCursor); setGrades(gradePage)
        if (!original) setDraft((current) => ({ ...current, seatGrade: current.seatGrade || (gradePage.grades[0]?.name ?? '') }))
      }).catch((error) => { if (active) setMetadataError(error) }).finally(() => { if (active) setMetadataLoading(false) })
    return () => { active = false; selectedPerformance.current = 0 }
  }, [api, performanceId, metadataRetry, original])

  useEffect(() => () => { searchRequest.current++ }, [])
  const search = async (more = false) => {
    const request = ++searchRequest.current
    setSearching(true); setSearchError(null)
    try {
      const term = more ? searchedQuery : query.trim()
      const page = await api.performances({ q: term, limit: 20, ...(more && cursor ? { cursor } : {}) })
      if (request !== searchRequest.current) return
      setPerformances((current) => more ? [...current, ...page.items.filter((item) => !current.some((old) => old.id === item.id))] : page.items)
      setCursor(page.nextCursor); setSearchedQuery(term)
    } catch (error) { if (request === searchRequest.current) setSearchError(error) }
    finally { if (request === searchRequest.current) setSearching(false) }
  }
  const moreSessions = async () => {
    if (!sessionCursor || sessionLoading) return
    const id = performanceId
    setSessionLoading(true)
    try {
      const page = await api.sessions(id, sessionCursor)
      if (selectedPerformance.current !== id) return
      setSessions((current) => [...current, ...page.items.filter((item) => !current.some((old) => old.id === item.id))]); setSessionCursor(page.nextCursor)
    } catch (error) { if (selectedPerformance.current === id) setMetadataError(error) }
    finally { setSessionLoading(false) }
  }
  const submit = async (event: React.FormEvent) => {
    event.preventDefault()
    if (submitting.current || sellerBlocked || metadataLoading) return
    if (!performance || !grades) { setErrors({ performance: '공연과 좌석 정보를 먼저 불러와주세요.' }); focusFirstError(); return }
    const validation = validateListing(draft, performance, grades, original)
    setErrors(validation); setSubmitError(null)
    if (Object.keys(validation).length) { focusFirstError(); return }
    const payload = listingPayload(draft, performanceId, grades.faceValueInputRequired, negotiable, original)
    if (original && Object.keys(payload).length === 1) { setErrors({ form: '변경한 내용이 없습니다.' }); return }
    submitting.current = true; setBusy(true)
    try {
      const result = original ? await api.update(token, original.listingId, payload) : await api.create(token, payload)
      onSaved(result.listingId)
    } catch (error) { setSubmitError(error) }
    finally { submitting.current = false; setBusy(false) }
  }
  const text = (key: keyof ListingDraft, label: string, props: { type?: string; hint?: string; step?: number; min?: number; maxLength?: number } = {}) =>
    <TextField label={label} value={String(draft[key])} error={errors[key]} {...props} onChange={(event) => change(key, event.target.value as never)} />
  const faceValue = grades?.faceValueInputRequired ? Number(draft.faceValue) : grades?.grades.find((grade) => grade.name === draft.seatGrade)?.faceValue

  return <form ref={formRef} onSubmit={submit} noValidate className="grid gap-5">
    {sellerBlocked && <div role="alert" className="grid gap-3 rounded-md border border-orange bg-orange-soft p-4 text-sm text-ink">
      <strong className="text-base font-extrabold">판매 등록 전에 준비할 것이 있어요</strong>
      <ul className="grid list-disc gap-1.5 pl-5">
        {!eligibility.verifiedAccount && <li><strong className="font-bold">정산 계좌 인증</strong> — 판매 대금을 받을 계좌를 연결해주세요.</li>}
        {!eligibility.activeCard && <li><strong className="font-bold">결제수단 등록</strong> — 사용 가능한 결제 카드가 필요합니다.</li>}
        {eligibility.sellerStatus !== 'ACTIVE' && <li><strong className="font-bold">판매가 제한된 계정</strong> — 제재 상태를 확인해주세요.</li>}
      </ul>
      <div className="flex flex-wrap gap-2">
        {(!eligibility.verifiedAccount || !eligibility.activeCard) && <Link to="/my/payments" className={buttonClass()}>결제·정산 설정하러 가기</Link>}
        <Button variant="secondary" onClick={onReload}>판매 조건 다시 확인</Button>
      </div>
    </div>}
    {!original && <TicketOcr api={api} token={token} disabled={busy || sellerBlocked || metadataLoading} onApply={(result) => {
      setDraft((current) => applyOcrSuggestion(current, result)); setErrors({}); setSubmitError(null)
      if (result.performanceId !== null) {
        setPerformanceId(result.performanceId)
        if (result.performanceId !== performanceId) setPerformance(null)
      }
    }} />}
    <fieldset disabled={busy || sellerBlocked} className="grid min-w-0 gap-5">
      <fieldset disabled={onlyDescription} className="grid min-w-0 gap-5">
        <Section title="01 공연과 회차">
          {original ? <p className="text-sm">{performance?.title ?? '공연 정보 확인 중'} · {seoulInput(original.sessionStartsAt).replace('T', ' ')} (한국 시간)<br />공연과 회차는 변경할 수 없습니다.</p> : <>
            <div className="flex min-w-0 items-end gap-2"><div className="min-w-0 flex-1"><TextField label="공연 검색" value={query} onChange={(event) => setQuery(event.target.value)} onKeyDown={(event) => { if (event.key === 'Enter') { event.preventDefault(); void search() } }} /></div><Button aria-label="공연 찾기" busy={searching} onClick={() => void search()}>검색</Button></div>
            {!!searchError && <ErrorState error={searchError} action={<Button onClick={() => void search()}>다시 검색</Button>} />}
            <label className="grid gap-2 text-sm font-bold">공연<select className={inputStyle} value={performanceId} onChange={(event) => { setPerformance(null); setPerformanceId(Number(event.target.value)); setGrades(null); setMetadataError(null); setMetadataLoading(false); setSessions([]); setSessionCursor(null) }}>
              <option value={0}>공연을 검색하고 선택해주세요</option>
              {performance && !performances.some((show) => show.id === performance.id) && <option value={performance.id}>{performance.title}</option>}
              {performances.map((show) => <option key={show.id} value={show.id}>{titleWithoutVenue(show.title, show.venueName)} · {show.venueName}</option>)}
            </select></label>
            {!searching && searchedQuery && !performances.length && <p role="status" className="text-sm">검색 결과가 없습니다.</p>}
            {cursor && <Button variant="secondary" busy={searching} onClick={() => void search(true)}>공연 더 보기</Button>}
            {performance && <p className="text-xs text-ink-secondary">공연 기간 {performance.startsOn} ~ {performance.endsOn}</p>}
            {sessions.length > 0 && <label className="grid gap-2 text-sm font-bold">등록된 회차<select className={inputStyle} value={sessions.some((item) => seoulInput(item.startsAt) === draft.session) ? draft.session : ''} onChange={(event) => change('session', event.target.value)}><option value="">직접 입력</option>{sessions.map((item) => <option key={item.id} value={seoulInput(item.startsAt)}>{seoulInput(item.startsAt).replace('T', ' ')}</option>)}</select></label>}
            {sessionCursor && <Button variant="secondary" busy={sessionLoading} onClick={() => void moreSessions()}>회차 더 보기</Button>}
            {text('session', '공연 회차 일시', { type: 'datetime-local', hint: '한국 시간 기준입니다. 티켓에 적힌 날짜와 시간을 입력해주세요.' })}
          </>}
          {metadataLoading && <LoadingState message="좌석과 회차를 확인하고 있어요." />}
          {!!metadataError && <ErrorState error={metadataError} action={<Button onClick={() => setMetadataRetry((value) => value + 1)}>공연 정보 다시 불러오기</Button>} />}
          {errors.performance && <p role="alert">{errors.performance}</p>}
        </Section>
        <Section title="02 좌석 정보">
          <div className="grid grid-cols-2 gap-3">{text('quantity', '매수', { type: 'number', min: 1, step: 1 })}<label className="grid gap-2 text-sm font-bold">좌석 형태<select className={inputStyle} value={draft.seatType} onChange={(event) => { change('seatType', event.target.value as ListingDraft['seatType']); change('adjacent', false); change('numbers', '') }}><option value="RESERVED">지정석</option><option value="STANDING">스탠딩</option></select></label></div>
          {grades && !grades.faceValueInputRequired ? <label className="grid gap-2 text-sm font-bold">좌석 등급<select className={inputStyle} value={draft.seatGrade} onChange={(event) => change('seatGrade', event.target.value)}><option value="">선택해주세요</option>{draft.seatGrade && !grades.grades.some((grade) => grade.name === draft.seatGrade) && <option value={draft.seatGrade}>{draft.seatGrade} (공연 등급을 다시 선택해주세요)</option>}{grades.grades.map((grade) => <option key={grade.name} value={grade.name}>{grade.name} · 정가 {won(grade.faceValue)}</option>)}</select>{errors.seatGrade && <span role="alert">{errors.seatGrade}</span>}</label> : text('seatGrade', '좌석 등급')}
          {draft.seatType === 'RESERVED' && <div className="grid grid-cols-2 gap-3">{text('floor', '층', { type: 'number', step: 1 })}{text('rowNo', '열')}</div>}
          {text('zone', '구역 (선택)')}
          {text('numbers', draft.seatType === 'RESERVED' ? '좌석 번호' : '입장 번호', { hint: '매수만큼 쉼표로 구분해서 입력해주세요. 예: 5, 7' })}
          {draft.seatType === 'RESERVED' && Number(draft.quantity) >= 2 && <label className="flex min-h-11 items-center gap-2 text-sm"><input type="checkbox" checked={draft.adjacent} onChange={(event) => change('adjacent', event.target.checked)} />실제로 붙어 있는 좌석임을 보증합니다</label>}
          <p className="text-xs text-ink-secondary">매물에 등록한 티켓은 전부 함께 판매됩니다.</p>
        </Section>
        <Section title="03 전달 방법">
          <div className="grid grid-cols-2 gap-2">{deliveryOptions.map(([method, label]) => <label key={method} className="flex min-h-11 items-center gap-2 text-sm"><input type="checkbox" checked={draft.delivery.includes(method)} onChange={() => change('delivery', draft.delivery.includes(method) ? draft.delivery.filter((item) => item !== method) : [...draft.delivery, method])} />{label}</label>)}</div>
          {errors.delivery && <p role="alert" className="text-sm">{errors.delivery}</p>}
          <p className="text-xs text-ink-secondary">배송을 선택한 주문에는 배송비 3,000원이 적용됩니다.</p>
        </Section>
        <Section title="04 판매 가격">
          {grades?.faceValueInputRequired ? text('faceValue', '1매당 정가', { type: 'number', min: 1, step: 1 }) : <p className="rounded-md bg-soft p-3 text-sm">1매당 정가 <strong>{faceValue ? won(faceValue) : '좌석 등급을 선택해주세요'}</strong></p>}
          <label className="grid gap-2 text-sm font-bold">판매 방식<select className={inputStyle} value={draft.type} disabled={original?.type === 'DUTCH'} onChange={(event) => change('type', event.target.value as ListingDraft['type'])}><option value="NORMAL">일반 판매</option><option value="DUTCH">자동인하</option></select></label>
          {draft.type === 'NORMAL' ? <>{text('price', '1매당 판매가', { type: 'number', min: 1000, step: 1000 })}<label className="flex min-h-11 items-center gap-2 text-sm"><input type="checkbox" checked={negotiable} onChange={(event) => setNegotiable(event.target.checked)} />가격제안 허용</label></> : <>
            <fieldset disabled={original?.type === 'DUTCH'} className="grid gap-3 sm:grid-cols-2">{text('startPrice', '1매당 시작가', { type: 'number', step: 1000, min: 1000 })}{text('floorPrice', '1매당 최저가', { type: 'number', step: 1000, min: 1000 })}{text('stepAmount', '하락폭 (원)', { type: 'number', step: 1, min: 1 })}{text('stepIntervalMin', '하락 간격 (분)', { type: 'number', step: 1, min: 1 })}</fieldset>
            <p className="rounded-md bg-green-soft p-3 text-sm">{original?.type === 'DUTCH' ? '기존 더치 가격 조건과 판매 방식은 변경할 수 없습니다. 다른 조건으로 판매하려면 숨긴 뒤 새 매물을 등록해주세요.' : '저장 시 자동인하가 시작됩니다. 이후 가격 조건 수정과 일반 판매로 전환은 불가능합니다.'}</p>
          </>}
          <p className="text-xs text-ink-secondary">판매가와 더치 시작가는 정가를 넘을 수 없습니다. 금액은 모두 1매 기준입니다.</p>
        </Section>
      </fieldset>
      {!onlyDescription && <Section title="05 정산 예정액">
        {(() => {
          const preview = payoutPreview(draft)
          const row = (label: string, value: string, strong = false) =>
            <div className={`flex items-center justify-between gap-3 ${strong ? 'text-base font-bold' : 'text-sm'}`}><span>{label}</span><b className="tabular-nums">{value}</b></div>
          return <div className="grid gap-2">
            {row(`티켓 금액 (${preview.quantity || 0}매)`, preview.productAmount ? won(preview.productAmount) : '판매가를 입력해주세요')}
            {row('배송비', won(preview.shippingFee))}
            {row('플랫폼 중개 수수료', '0원')}
            <div className="border-t border-line pt-2">{row('판매자 정산 예정액', preview.payout ? won(preview.payout) : '-', true)}</div>
            {!preview.shippingCertain && draft.delivery.includes('SHIPPING') &&
              <p className="text-xs text-ink-secondary">배송 외의 방법도 허용했으므로 실제 거래방식은 주문 시점에 정해집니다. 배송으로 정해지면 3,000원이 더해집니다.</p>}
            {draft.type === 'DUTCH' && <p className="text-xs text-ink-secondary">자동인하는 시작가 기준 금액입니다. 가격이 내려간 뒤 팔리면 정산액도 그만큼 줄어듭니다.</p>}
            <p className="text-xs text-ink-secondary">구매확정 후 정산 계좌로 전액 입금됩니다. 중개 수수료는 없습니다.</p>
          </div>
        })()}
      </Section>}
      <Section title="06 판매자 설명">
        {onlyDescription && <p className="rounded-md bg-soft p-3 text-sm">현재 상태에서는 설명만 수정할 수 있습니다.</p>}
        <label className="grid gap-2 text-sm font-bold">설명 (선택)<textarea className={`${inputStyle} min-h-28 py-3`} maxLength={1000} value={draft.description} onChange={(event) => change('description', event.target.value)} /></label>
        {errors.description && <p role="alert">{errors.description}</p>}
      </Section>
    </fieldset>
    {errors.form && <p role="alert">{errors.form}</p>}
    {/* 요약은 role="status"다. 필드 오류가 이미 role="alert"이므로 alert을 하나 더 두면
        스크린리더가 같은 사건을 두 번 읽는다. 요약은 보조 안내다. */}
    {Object.keys(errors).filter((key) => key !== 'form').length > 0 &&
      <p role="status" className="text-sm text-red-800">입력 {Object.keys(errors).filter((key) => key !== 'form').length}곳을 확인해주세요.</p>}
    {!!submitError && <><ErrorState error={submitError} action={submitError instanceof ApiError && submitError.status === 409 ? <Button onClick={onReload}>최신 상태 다시 불러오기 (입력 초기화)</Button> : undefined} /><FieldErrors error={submitError} labels={fieldLabels} />
      {submitError instanceof ApiError && submitError.code === 'PAYMENT_METHOD_NOT_REGISTERED' && <Link to="/my/payments" className="underline">결제수단 관리</Link>}
      {submitError instanceof ApiError && submitError.code === 'LINKED_ACCOUNT_NOT_VERIFIED' && <p>정산 계좌 인증을 완료한 후 판매 조건을 다시 확인해주세요. <Link to="/my/payments" className="underline">정산 계좌 연결</Link></p>}
    </>}
    <Button type="submit" busy={busy} disabled={sellerBlocked || metadataLoading || !!metadataError || !grades || (submitError instanceof ApiError && submitError.status === 409)}>{busy ? '저장 중…' : original ? '변경 내용 저장' : '매물 등록하기'}</Button>
    {blockedReason && <p className="text-sm text-ink-secondary">{blockedReason}</p>}
  </form>
}
