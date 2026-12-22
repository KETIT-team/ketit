import { useEffect, useRef, useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router'
import { ApiError, createIdempotencyKey, type Listing, type PerformanceSummary } from '../../api'
import { CameraIcon } from '../../AppShell/icons'
import Button from '../common/Button'
import { buttonClass } from '../common/buttonStyles'
import TextField from '../common/TextField'
import { withoutUnit } from '../common/withoutUnit'
import { zoneLabel } from '../common/zoneLabel'
import Modal from '../common/Modal'
import UnsavedChangesGuard from '../common/UnsavedChangesGuard'
import { formStepOf, nextFormStepState } from '../common/formStepHistory'
import { ErrorState, FieldErrors, LoadingState } from '../common/AsyncState'
import CharCounter from '../common/CharCounter'
import { limitText } from '../common/textLength'
import SearchField from '../market/SearchField'
import { won } from '../../data/mockData'
import { DUTCH_ORDER_MESSAGE, draftFromListing, dutchStepBasis, dutchStepOptions, listingPayload, newListingDraft, payoutPreview, sameZoneInList, seoulInput, validateListing, zoneChoices, type GradeResult, type ListingDraft } from './listingForm'
import type { ListingWorkspace, SellerEligibility } from './listingWorkspace'
import TicketOcr from './TicketOcr'
import { applyOcrSuggestion } from './ocrSuggestions'
import SellPrerequisites from './SellPrerequisites'
import { clearListingDraft, listingDraftKey, loadListingDraft, saveListingDraft, type PendingSubmission } from './draftStorage'
import ChoiceChips from '../common/ChoiceChips'
import { chipClass } from '../common/choiceChipStyles'
import PickerField from '../common/PickerField'
import { DatePicker, DutchPreview, FloorStepper, GradePicker, Label, NumberCells, Question, SaleTypeTiles, ShowCard, StepBar, Stepper, TimePicker, ToggleChip } from './sellControls'
import { floorLabel } from '../common/floorLabel'
import { dateLabel, fieldClass, intervalLabel, sessionLabel } from './sellControlUtils'

/** 배송은 제공하지 않는다(2026-09-18 결정). 전달은 당사자가 PIN·현장·직접 협의로 알아서 한다. 옛 매물이 SHIPPING을 갖고 있으면 그 칩만 읽기용으로 보인다. */
const deliveryOptions = [['PIN', '모바일 PIN'], ['ONSITE', '현장 전달'], ['OTHER', '직접 협의']] as const
const seatTypeOptions = [['RESERVED', '지정석'], ['STANDING', '스탠딩']] as const
/** 한 매물의 매수 상한. 서버 계약은 1 이상만 정하지만, 좌석 번호 칸이 매수만큼 생기는 화면에서 무제한은 화면을 깨뜨린다. */
const MAX_QUANTITY = 20
/** 하락 간격(초). `1초`·`1분`은 발표 시연용이다 — 자동인하가 움직이는 모습을 짧은 시간 안에 보여야 한다(S15P21B105-396). */
const stepIntervalOptions = [['1', '1초'], ['60', '1분'], ['600', '10분'], ['1800', '30분'], ['3600', '1시간'], ['10800', '3시간'], ['86400', '하루']] as const
/**
 * 등록 시점의 판매 조건 409(`LIST-REG-007`). 버전 충돌과 달리 매물 쪽에는 고칠 것이 없고
 * 판매자가 설정 화면에서 조건을 채우면 같은 입력 그대로 다시 보낼 수 있다. 그래서 제출을
 * 막지 않고 고칠 곳으로 보내며, 초안은 보관해 두었다가 돌아오면 되살린다.
 */
/** 판매가·시작가·최저가 칸의 힌트. 규칙은 `listingForm.priceUnit`이다. */
const UNIT_HINT = '1,000원 단위'
const prerequisiteFixes: Record<string, { to: string; label: string }> = {
  LINKED_ACCOUNT_NOT_VERIFIED: { to: '/my/accounts?from=sell', label: '정산 계좌 인증하러 가기' },
  PAYMENT_METHOD_NOT_REGISTERED: { to: '/my/payments', label: '결제수단 등록하러 가기' },
}

/**
 * 회차 일시. 날짜·시간 두 칸이 늘 열려 있고 고른 즉시 초안에 반영된다.
 * 예전엔 '목록에 없어요'로 열고 '확인'을 눌러 확정하는 구조였는데, 확정해도 칩이 생기지
 * 않아 화면이 그대로여서 버튼이 죽은 것처럼 보였다. 애초에 `performance_session`은 누군가
 * 팔아 본 회차만 담으므로(SessionAcquisition 참고) 목록에 없는 쪽이 보통이다 — 직접 고르는
 * 것이 예외가 아니라 기본 흐름이다.
 */
function SessionDateTimeField({ value, error, min, max, onChange }: {
  value: string
  error?: string
  min?: string
  max?: string
  onChange: (value: string) => void
}) {
  const date = value.slice(0, 10)
  const time = value.slice(11, 16)
  const join = (nextDate: string, nextTime: string) => onChange(nextDate || nextTime ? `${nextDate}T${nextTime}` : '')
  return <fieldset className="grid gap-3 rounded-md border border-line bg-surface p-4">
    <legend className="px-1 text-sm font-bold text-ink">공연 회차 일시</legend>
    <p className="text-xs text-ink-secondary">티켓에 적힌 날짜와 시간을 골라주세요.</p>
    {/* 날짜·시간 모두 앱이 그리는 바텀시트다. 네이티브 `date`·`time`은 iOS 휠 · 안드로이드
        다이얼로그 · 데스크톱 `mm/dd/yyyy`로 기기마다 달리 떴고 Firefox는 피커가 없었다. */}
    <div className="grid grid-cols-2 gap-3">
      <div className="grid min-w-0 gap-2 text-sm font-bold text-ink">날짜
        <PickerField label="날짜" title="날짜 고르기" text={date ? dateLabel(date) : ''} placeholder="날짜 선택" invalid={Boolean(error)}>
          {(close) => <DatePicker value={date} min={min} max={max} onPick={(next) => { join(next, time); close() }} />}
        </PickerField>
      </div>
      <div className="grid min-w-0 gap-2 text-sm font-bold text-ink">시간
        <PickerField label="시간" title="시간 고르기" text={time} placeholder="시간 선택" invalid={Boolean(error)}>
          {(close) => <TimePicker value={time} onPick={(next) => join(date, next)} onDone={close} />}
        </PickerField>
      </div>
    </div>
    {error && <p role="alert" className="text-sm text-red-800">{error}</p>}
  </fieldset>
}
/**
 * 단계형 위저드. 한 화면에 질문 하나 — 공연·회차 → 좌석 → 가격·전달 → 확인.
 * 예전 여섯 섹션 한 페이지는 비활성 폼 다섯 개를 미리 펼쳐 놓아 글이 본문을 덮었다
 * (2026-09-17 감사·사용자 결정: 후보 A). 검증·페이로드·OCR 적용 규칙은 `listingForm.ts`·
 * `ocrSuggestions.ts` 그대로고, 이 파일은 순서와 컨트롤만 바꿨다.
 */
const STEPS = ['공연·회차', '좌석', '가격·전달', '확인'] as const
/**
 * 단계별로 보여줄 검증 키. `다음`은 자기 단계의 오류만 막는다. 순서는 화면에 그리는 순서다 —
 * 하단 요약이 첫 오류 칸 이름을 이 순서로 고른다. 좌석은 티켓 표기·확인 요약과 같은 층 → 구역 → 열 → 번호다.
 */
const stepFields: Record<number, string[]> = {
  0: ['performance', 'session'],
  // 구역이 빠져 있으면 좌석 단계가 구역 오류를 막지 않고, 제출 때 오류를 가진 단계를 못 찾아 확인 화면에 머문다.
  1: ['seatGrade', 'faceValue', 'quantity', 'floor', 'zone', 'rowNo', 'numbers'],
  2: ['price', 'startPrice', 'floorPrice', 'stepAmount', 'stepIntervalSec', 'delivery'],
  3: ['description', 'form'],
}
const fieldOrder = Object.values(stepFields).flat()
/** 하단 요약에 넣는 칸 이름. `numbers`는 좌석 형태에 따라 좌석 번호·입장 번호다. */
const fieldNames: Record<string, string> = {
  performance: '공연', session: '공연 회차 일시', seatGrade: '좌석 등급', faceValue: '정가', quantity: '매수',
  floor: '층', zone: '구역', rowNo: '열', price: '판매가', startPrice: '시작가', floorPrice: '최저가',
  stepAmount: '얼마씩', stepIntervalSec: '얼마나 자주', delivery: '전달 방법', description: '설명',
}
/** 을/를. 받침이 있으면 `을`이다(`층을`·`좌석 등급을`, `구역을`… `매수를`). */
const objectParticle = (word: string) => {
  const code = word.charCodeAt(word.length - 1) - 0xac00
  return code >= 0 && code <= 11171 && code % 28 === 0 ? '를' : '을'
}

export default function ListingEditor({ api, token, eligibility, original, onSaved, onReload }: {
  api: ListingWorkspace; token: string; eligibility: SellerEligibility; original?: Listing; onSaved: (saved: Listing) => void; onReload: () => void
}) {
  const onlyDescription = !!original && original.status !== 'AVAILABLE'
  const minStep = onlyDescription ? 3 : original ? 1 : 0
  const draftKey = listingDraftKey(eligibility.userId, original?.listingId)
  // 손대지 않은 초안. 되살린 초안도 '저장하지 않은 입력'이므로 가드는 이것과 비교한다.
  const [pristine] = useState<ListingDraft>(() => original ? draftFromListing(original) : { ...newListingDraft, delivery: ['PIN'] })
  const [restored] = useState(() => loadListingDraft(draftKey, pristine, original?.version ?? null))
  const clampStep = (value: number) => Math.min(Math.max(value, minStep), STEPS.length - 1)
  // 단계는 history 한 칸씩이다(`formStepHistory`). 지금 단계의 정본은 location state이고,
  // `다음`은 같은 주소로 한 칸 쌓고 `이전`·뒤로 제스처는 한 칸 되감는다. 앱의 뒤로 제스처가
  // 시트 전체를 닫아 네 단계 입력을 한 번에 잃게 하던 것을 막는다.
  const location = useLocation()
  const navigate = useNavigate()
  const entry = formStepOf(location.state)
  // 첫 그림에서 history와 초안의 단계를 맞춘다.
  // - 단계 표식 없는 항목(＋로 새로 연 시트)에 되살린 초안이 3단계면, 1·2·3단계 항목을 다시
  //   쌓는다. 안 그러면 뒤로 한 번에 시트가 닫혀 앞 단계로 돌아갈 길이 없다.
  // - 표식은 있는데 초안이 없으면(등록을 마치고 판매 관리에서 뒤로 온 경우) 그 표식은 지난
  //   작성의 것이다 — 빈 폼을 3단계에 세우지 않고 폼의 첫 항목까지 되감는다.
  const [sync] = useState(() => {
    if (!entry) {
      const target = restored ? clampStep(restored.step) : minStep
      return target > minStep ? { target, rewind: 0 } : null
    }
    if (!restored && !original && entry.step > minStep) return { target: minStep, rewind: entry.depth }
    return null
  })
  const [pendingStep, setPendingStep] = useState<number | null>(sync?.target ?? null)
  const entryStep = clampStep(entry?.step ?? minStep)
  if (pendingStep !== null && entryStep === pendingStep) setPendingStep(null)
  const step = pendingStep ?? entryStep
  /** history를 맞추는 동안은 단계 버튼을 잠근다 — 그 사이 쌓으면 라우터가 맞추던 이동을 취소한다. */
  const syncing = pendingStep !== null
  const [draft, setDraft] = useState<ListingDraft>(() => restored?.draft ?? pristine)
  const initialDraft = useRef(JSON.stringify(pristine))
  const saved = useRef(false)
  /** 언마운트 때 초안을 지우지 않을지. 고칠 곳 링크로 나가거나 판매 조건 화면이 떠 있을 때만 참이다. */
  const keepDraft = useRef(false)
  const [negotiable, setNegotiable] = useState(restored ? restored.negotiable : original?.negotiable ?? false)
  const [performance, setPerformance] = useState<PerformanceSummary | null>(null)
  const [performanceId, setPerformanceId] = useState(original?.performanceId ?? restored?.performanceId ?? 0)
  const [performances, setPerformances] = useState<PerformanceSummary[]>([])
  const [query, setQuery] = useState('')
  const [searchInput, setSearchInput] = useState('')
  const [searchedQuery, setSearchedQuery] = useState('')
  const [cursor, setCursor] = useState<string | null>(null)
  const [searching, setSearching] = useState(false)
  const [searchError, setSearchError] = useState<unknown>(null)
  const [sessions, setSessions] = useState<{ id: number; startsAt: string }[]>([])
  const [sessionCursor, setSessionCursor] = useState<string | null>(null)
  const [sessionLoading, setSessionLoading] = useState(false)
  const [grades, setGrades] = useState<GradeResult | null>(null)
  const [seatOptions, setSeatOptions] = useState<{ floors: { value: number; count: number }[]; zones: { value: string; count: number }[] } | null>(null)
  const [managedZones, setManagedZones] = useState<string[]>([])
  const [metadataError, setMetadataError] = useState<unknown>(null)
  const [metadataLoading, setMetadataLoading] = useState(false)
  const [metadataRetry, setMetadataRetry] = useState(0)
  const [ocrOpen, setOcrOpen] = useState(false)
  const [ocrApplied, setOcrApplied] = useState(false)
  const [errors, setErrors] = useState<Record<string, string>>({})
  /** 지금 타이핑 중인 가격 칸. 자동인하 순서 경고를 시작가를 치는 동안에는 미룬다. */
  const [editingPrice, setEditingPrice] = useState<keyof ListingDraft | null>(null)
  /** 구역 목록이 있는데 티켓의 구역이 목록에 없을 때 여는 직접 입력칸(PERF-ZONE-003). */
  const [zoneTyping, setZoneTyping] = useState(false)
  /**
   * 판매자가 "얼마씩"을 직접 눌렀는지. 누르기 전에는 가격이 바뀔 때마다 새 선택지의 첫 값(약 1%)을
   * 기본으로 따라간다 — 예전 기본 1,000원이 30만 원 시작가의 선택지에는 없다. 한 번 누른 값, 수정하는
   * 자동인하의 값, 기본과 다른 값으로 되살린 초안은 가격이 바뀌어도 두고 선택지에 남긴다.
   */
  const stepPicked = useRef(Boolean(original?.dutch) || (restored ? restored.draft.stepAmount !== newListingDraft.stepAmount : false))
  const [submitError, setSubmitError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)
  const submitting = useRef(false)
  /**
   * 결과를 모르는 등록 시도의 본문과 멱등키(`LIST-REG-009`). 입력이 그대로면 다시 눌러도 같은
   * 본문·같은 키를 보낸다 — 본문을 새로 만들면 자동인하의 `startedAt`(누른 시각)이 달라져 서버가
   * 다른 요청으로 보고, 키를 새로 뽑으면 첫 요청이 서버에 닿았을 때 매물이 두 건 생긴다.
   * 초안과 함께 저장소에 두므로 새로고침 뒤 다시 눌러도 같다.
   */
  const submission = useRef<PendingSubmission | null>(restored?.submission ?? null)
  const searchRequest = useRef(0)
  const selectedPerformance = useRef(performanceId)
  const formRef = useRef<HTMLFormElement>(null)
  const sellerBlocked = !original && (!eligibility.verifiedAccount || !eligibility.activeCard || eligibility.sellerStatus !== 'ACTIVE')
  /** 제출 검증이 앞 단계로 데려갈 때의 목적지. 그 단계에서는 오류를 지우지 않고 첫 오류로 포커스한다. */
  const [jumpTarget, setJumpTarget] = useState<number | null>(null)
  const [shownStep, setShownStep] = useState(step)
  if (shownStep !== step) {
    setShownStep(step)
    // 단계를 옮기면 지난 단계의 오류 요약이 남지 않게 비운다(`이전`이 하던 일). 뒤로 제스처도 같다.
    if (jumpTarget === step) setJumpTarget(null)
    else setErrors({})
  }
  const change = <K extends keyof ListingDraft>(key: K, value: ListingDraft[K]) => setDraft((current) => ({ ...current, [key]: value }))
  const dirty = JSON.stringify(draft) !== initialDraft.current || performanceId !== (original?.performanceId ?? 0) || negotiable !== (original?.negotiable ?? false)

  // 판매 조건 화면이 떠 있는 동안에는 그 화면의 설정 링크로 나가도 초안을 남긴다 — 조건을 채우고 돌아올 사람이다.
  useEffect(() => { keepDraft.current = sellerBlocked }, [sellerBlocked])
  const storeDraft = () => saveListingDraft(draftKey, { draft, step, negotiable, performanceId, version: original?.version ?? null, ...(submission.current ? { submission: submission.current } : {}) })
  useEffect(() => {
    if (saved.current) return
    if (dirty) storeDraft()
    else clearListingDraft(draftKey)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [dirty, draft, step, negotiable, performanceId, draftKey, original?.version])
  // 폼이 사라지는 길은 등록 성공·가드의 `나가기`·`최신 상태 다시 불러오기`(재마운트)다. 셋 다
  // 이 초안을 버린다는 뜻이다. 탭이 버려지거나 새로고침될 때는 언마운트가 돌지 않아 초안이 남는다.
  useEffect(() => () => { if (!keepDraft.current) clearListingDraft(draftKey) }, [draftKey])
  const synced = useRef(false)
  useEffect(() => {
    if (!sync || synced.current || sellerBlocked) return
    synced.current = true
    if (sync.rewind) { void navigate(-sync.rewind); return }
    const here = { pathname: location.pathname, search: location.search, hash: location.hash }
    void (async () => {
      let entryLocation = location
      for (let next = minStep + 1; next <= sync.target; next += 1) {
        const state = nextFormStepState(entryLocation, next)
        // 하나씩 기다린다 — 이어서 부르면 라우터가 앞 이동을 취소해 마지막 한 칸만 남는다.
        await navigate(here, { state })
        entryLocation = { ...entryLocation, state }
      }
    })()
  }, [sync, sellerBlocked, navigate, location, minStep])
  const focusAfterJump = useRef(false)

  /** 첫 오류로 화면을 옮긴다. 오류 표시 자체는 TextField가 role="alert"·aria-invalid로 그린다. */
  const focusFirstError = () => {
    requestAnimationFrame(() => {
      const form = formRef.current
      if (!form) return
      const target = form.querySelector<HTMLElement>('[aria-invalid="true"]') ?? form.querySelector<HTMLElement>('[role="alert"]')
      target?.scrollIntoView({ block: 'center', behavior: 'smooth' })
      // 오류 칸이 늘 `input`인 것은 아니다 — 날짜·시간·좌석 등급은 시트를 여는 `button`이다.
      // 태그로 거르면 그 셋에서 포커스가 안 움직여 판매자가 어디가 틀렸는지 손으로 찾아야 한다.
      if (target?.matches('input, textarea, select, button, [tabindex]')) target.focus({ preventScroll: true })
    })
  }
  // 제출 검증이 앞 단계로 되감았으면, 그 단계가 그려진 뒤에 첫 오류로 옮긴다. 되감기는
  // popstate를 기다리므로 되감기를 부른 자리에서 옮기면 아직 확인 단계의 칸을 찾는다.
  useEffect(() => {
    if (!focusAfterJump.current || jumpTarget !== null) return
    focusAfterJump.current = false
    focusFirstError()
  })

  useEffect(() => {
    selectedPerformance.current = performanceId
    if (!performanceId) return
    let active = true
    // Clear stale metadata while synchronizing a different catalog resource.
    // eslint-disable-next-line react/set-state-in-effect
    setMetadataLoading(true); setMetadataError(null); setGrades(null); setSeatOptions(null); setManagedZones([]); setSessions([]); setSessionCursor(null)
    Promise.all([api.performance(performanceId), api.sessions(performanceId), api.seatGrades(performanceId), api.seatOptions(performanceId), api.seatZones(performanceId)])
      .then(([show, sessionPage, gradePage, optionPage, zonePage]) => {
        if (!active) return
        setPerformance(show); setSessions(sessionPage.items); setSessionCursor(sessionPage.nextCursor); setGrades(gradePage)
        setSeatOptions({ floors: optionPage.floors, zones: optionPage.zones })
        setManagedZones(zonePage.zones)
        // 등급이 하나뿐이면 고를 것이 없으니 미리 채운다. 둘 이상이면 비워 둔다 — 등급은 가격
        // 내림차순이라 첫 번째를 기본값으로 두면 손대지 않은 매물이 최고가 등급으로 등록되고
        // (찰리 푸스 내한공연은 785,000원짜리 VIP 패키지가 첫 칸이다) 정가 상한까지 같이 올라간다.
        if (!original) setDraft((current) => ({ ...current, seatGrade: current.seatGrade || (gradePage.grades.length === 1 ? gradePage.grades[0].name : '') }))
      }).catch((error) => { if (active) setMetadataError(error) }).finally(() => { if (active) setMetadataLoading(false) })
    return () => { active = false; selectedPerformance.current = 0 }
  }, [api, performanceId, metadataRetry, original])

  // 입력하면 바로 찾는다. 검색 버튼·결과 드롭다운·더 보기 버튼 세 개를 누르던 흐름을 없앤다.
  useEffect(() => {
    const term = query.trim()
    if (!term || performanceId) return
    const timer = setTimeout(() => void search(false, term), 300)
    return () => clearTimeout(timer)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [query, performanceId])
  useEffect(() => () => { searchRequest.current++ }, [])
  const search = async (more: boolean, term = searchedQuery) => {
    const request = ++searchRequest.current
    setSearching(true); setSearchError(null)
    try {
      const page = await api.performances({ q: term, limit: 20, ...(more && cursor ? { cursor } : {}) })
      if (request !== searchRequest.current) return
      setPerformances((current) => more ? [...current, ...page.items.filter((item) => !current.some((old) => old.id === item.id))] : page.items)
      setCursor(page.nextCursor); setSearchedQuery(term)
    } catch (error) { if (request === searchRequest.current) setSearchError(error) }
    finally { if (request === searchRequest.current) setSearching(false) }
  }
  const pickPerformance = (id: number) => {
    setZoneTyping(false)
    setPerformance(null); setPerformanceId(id); setGrades(null); setSeatOptions(null); setManagedZones([]); setMetadataError(null); setMetadataLoading(false); setSessions([]); setSessionCursor(null)
    if (!id) { setPerformances([]); setSearchedQuery(''); setCursor(null); change('session', '') }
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

  const validate = () => {
    if (!performance || !grades) return { performance: '공연을 먼저 선택해주세요.' }
    return validateListing(draft, performance, grades, original)
  }
  /**
   * 칸 단위 즉시 검증. 오류는 칸을 벗어날 때(blur) 그 칸만 드러내고, 한 번 드러난 칸은 매 렌더의
   * 검증 결과를 따른다 — 고치는 즉시 사라지고 문구도 지금 값에 맞춘다. 드러나지 않은 칸은 치는
   * 동안 오류를 띄우지 않는다. 예전엔 `다음`을 눌러야 무엇이 틀렸는지 알았다. 검증 자체는
   * `validateListing` 하나다 — 칸마다 규칙을 따로 두면 `다음`과 blur가 다른 말을 한다.
   */
  const live = validate()
  const fixed = Object.keys(errors).filter((key) => key !== 'form' && !(key in live))
  if (fixed.length) setErrors((current) => Object.fromEntries(Object.entries(current).filter(([key]) => !fixed.includes(key))))
  const shown: Record<string, string> = Object.fromEntries(Object.entries(errors).filter(([key]) => !fixed.includes(key)).map(([key, message]) => [key, key === 'form' ? message : live[key] ?? message]))
  /** 비어 있는 칸은 들렀다 나간 것만으로 빨갛게 만들지 않는다 — 빈 칸은 `다음`이 알린다. */
  const reveal = (key: string, empty: boolean) => {
    if (empty && !errors[key]) return
    const message = validate()[key]
    if (message) setErrors((current) => ({ ...current, [key]: message }))
  }
  /** 단위를 붙여 적은 칸(`A구역`·`12열`). 칸을 벗어난 뒤에만 제안한다 — 치는 도중 `A구`에서 깜빡이지 않게. */
  const [unitHints, setUnitHints] = useState<string[]>([])
  const hintUnit = (key: string) => setUnitHints((current) => current.includes(key) ? current : [...current, key])
  const next = () => {
    if (syncing) return
    const all = validate()
    const mine = Object.fromEntries(Object.entries(all).filter(([key]) => stepFields[step].includes(key)))
    setErrors(mine); setSubmitError(null)
    if (Object.keys(mine).length) { focusFirstError(); return }
    if (step < STEPS.length - 1) void navigate({ pathname: location.pathname, search: location.search, hash: location.hash }, { state: nextFormStepState(location, step + 1) })
  }
  const back = () => { if (!syncing && entry && entry.depth > 0) void navigate(-1) }
  const submit = async (event: React.FormEvent) => {
    event.preventDefault()
    if (step < STEPS.length - 1) { next(); return }
    if (submitting.current || metadataLoading || syncing) return
    const validation = validate()
    setErrors(validation); setSubmitError(null)
    if (Object.keys(validation).length) {
      // 앞 단계 오류면 그 단계로 데려간다. 확인 화면에서 "안 된다"만 보이면 고칠 곳이 없다.
      const firstStep = Number(Object.keys(stepFields).find((s) => stepFields[Number(s)].some((key) => key in validation)) ?? 3)
      // 단계 항목을 그만큼 되감는다 — 단계만 바꾸면 history와 어긋나 다음 뒤로가 엉뚱한 단계로 간다.
      if (firstStep < step && entry && entry.depth >= step - firstStep) {
        setJumpTarget(firstStep); focusAfterJump.current = true; void navigate(firstStep - step)
      } else focusFirstError()
      return
    }
    if (!grades) return
    // 등록은 입력이 그대로면 앞 시도를 그대로 다시 보낸다(`submission` 참고). 수정은 `version`이 중복 적용을 막는다.
    const fingerprint = JSON.stringify([draft, performanceId, negotiable])
    const attempt = original ? null : submission.current?.fingerprint === fingerprint ? submission.current
      : { fingerprint, payload: listingPayload(draft, performanceId, grades.faceValueInputRequired, negotiable), key: createIdempotencyKey() }
    const payload = attempt?.payload ?? listingPayload(draft, performanceId, grades.faceValueInputRequired, negotiable, original)
    if (original && Object.keys(payload).length === 1) { setErrors({ form: '변경한 내용이 없습니다.' }); return }
    // 요청보다 먼저 저장한다 — 응답을 기다리는 사이 탭이 버려져도 돌아와서 같은 키로 보낸다.
    if (attempt) { submission.current = attempt; storeDraft() }
    submitting.current = true; setBusy(true)
    try {
      const result = original ? await api.update(token, original.listingId, payload) : await api.create(token, payload, attempt!.key)
      saved.current = true
      submission.current = null
      clearListingDraft(draftKey)
      onSaved(result)
    } catch (error) {
      // 4xx는 서버가 결과를 확정한 응답이고 그 응답이 키에 묶여 재생된다. 키를 들고 있으면 조건을
      // 채우고 돌아와 다시 눌러도 같은 거절만 돌아온다. 처리 중 충돌만은 같은 키로 다시 보내야 한다.
      // 네트워크 끊김·5xx는 결과를 모르므로 그대로 둔다.
      if (attempt && error instanceof ApiError && error.status >= 400 && error.status < 500 && error.code !== 'IDEMPOTENCY_REQUEST_IN_PROGRESS') {
        submission.current = null; storeDraft()
      }
      setSubmitError(error)
    }
    finally { submitting.current = false; setBusy(false) }
  }

  const text = (key: keyof ListingDraft, label: string, { onBlur, ...props }: { hint?: string; placeholder?: string; maxLength?: number; disabled?: boolean; onBlur?: () => void } = {}) =>
    <TextField label={label} value={String(draft[key])} error={shown[key]} {...props}
      onBlur={() => { reveal(key, !String(draft[key]).trim()); onBlur?.() }}
      onChange={(event) => change(key, event.target.value as never)} />
  /** `A구역` → `‘A’로 적을까요?`. 자동으로 떼지 않는다 — `가구역`처럼 단위까지가 이름인 표기도 있다. */
  const unitSuggestion = (key: 'zone' | 'rowNo', unit: string) => {
    const suggestion = unitHints.includes(key) ? withoutUnit(draft[key], unit) : null
    return suggestion && <p role="status" className="flex flex-wrap items-center gap-2 text-sm text-ink">
      ‘{suggestion}’로 적을까요?
      <button type="button" className="font-bold text-brand-green underline" onClick={() => change(key, suggestion)}>이걸로 바꾸기</button>
    </p>
  }
  /**
   * 돈 칸. `120000`은 자리수를 세어야 읽히므로 천 단위 쉼표로 적는다 — 바로 아래 읽어주는
   * 줄은 이미 `120,000원`이라 한 화면에 두 표기가 섞여 있었다. 값은 숫자만 남겨 초안에
   * 넣으므로 검증·페이로드는 그대로다. `type="number"`로는 쉼표를 넣을 수 없어 text로 받고
   * `inputMode="numeric"`으로 숫자 키패드를 유지한다.
   *
   * 상한은 `max` 속성이 아니라 즉시 오류로 알린다. `<input type="number">`의 `max`는 더 큰
   * 값을 **타이핑하는 것을 막지 않는다** — 스피너와 폼 검증에만 걸리는데 스피너는 이미
   * 없앴다. 그래서 상한을 걸어 뒀는데도 `다음`을 눌러야 막히는 건 그대로였다.
   *
   * 판매가·시작가·최저가는 1,000원 단위다(`listingForm.priceUnit`, 서버 `PRICE_UNIT_INVALID`).
   * 그 규칙을 `다음`을 누른 뒤에야 알려 주던 것을 칸 아래 힌트로 먼저 적는다(`UNIT_HINT`).
   */
  const money = (key: keyof ListingDraft, label: string, opts: { max?: number; overMessage?: string; disabled?: boolean; liveError?: string; hint?: string } = {}) => {
    const raw = String(draft[key])
    const over = opts.max !== undefined && Number(raw) > opts.max
    return <TextField label={label} inputMode="numeric" className="tabular-nums" disabled={opts.disabled} suffix="원" hint={opts.hint}
      value={raw ? Number(raw).toLocaleString('ko-KR') : ''}
      error={shown[key] ?? (over ? opts.overMessage : opts.liveError)}
      onFocus={() => setEditingPrice(key)} onBlur={() => { setEditingPrice((current) => current === key ? null : current); reveal(key, !raw) }}
      onChange={(event) => change(key, event.target.value.replace(/\D/g, '') as never)} />
  }
  const faceValue = grades?.faceValueInputRequired ? Number(draft.faceValue) : grades?.grades.find((grade) => grade.name === draft.seatGrade)?.faceValue
  const sessionText = draft.session ? sessionLabel(draft.session) : ''
  const errorKeys = Object.keys(shown).filter((key) => key !== 'form').sort((a, b) => fieldOrder.indexOf(a) - fieldOrder.indexOf(b))
  const errorCount = errorKeys.length
  const numbersName = draft.seatType === 'RESERVED' ? '좌석 번호' : '입장 번호'
  const firstErrorName = errorKeys[0] === 'numbers' ? numbersName : fieldNames[errorKeys[0]]
  /** `층을 확인해주세요` · `층 외 1곳을 확인해주세요`. 이름이 없는 칸이면 예전처럼 개수만 말한다. */
  const errorSummary = !firstErrorName ? `입력 ${errorCount}곳을 확인해주세요.`
    : errorCount === 1 ? `${firstErrorName}${objectParticle(firstErrorName)} 확인해주세요.` : `${firstErrorName} 외 ${errorCount - 1}곳을 확인해주세요.`
  const prerequisiteFix = submitError instanceof ApiError && submitError.status === 409 && Object.hasOwn(prerequisiteFixes, submitError.code) ? prerequisiteFixes[submitError.code] : undefined
  /**
   * 버전·상태 충돌. 같은 입력으로 다시 보내도 같은 409라 제출을 막고 최신 상태를 다시 받게 한다.
   * 멱등 409 둘은 뺀다 — 처리 중이면 잠시 뒤 같은 키로, 키 재사용이면 새 키로 다시 보내면 된다.
   */
  const conflict = submitError instanceof ApiError && submitError.status === 409 && !prerequisiteFix
    && submitError.code !== 'IDEMPOTENCY_REQUEST_IN_PROGRESS' && submitError.code !== 'IDEMPOTENCY_KEY_REUSED'
  const lockedDutch = original?.type === 'DUTCH'
  const preview = payoutPreview(draft)
  // 시작가를 한 자리씩 치는 동안에는 순서 경고를 미룬다. 최저가 30,000원이 이미 있을 때 50,000을 치면
  // 첫 `5`에서 경고가 떴다가 사라진다. 최저가는 칠수록 커지기만 하므로 치는 즉시 경고해도 맞다.
  const dutchPriceOrderInvalid = draft.type === 'DUTCH' && Number(draft.startPrice) > 0 && Number(draft.floorPrice) > 0
    && Number(draft.startPrice) < Number(draft.floorPrice) && editingPrice !== 'startPrice'
  // 직접 입력 중에는 친 값을 칩으로 덧붙이지 않는다 — 한 글자마다 칩이 생겼다 사라진다. 값은 입력칸이 보여준다.
  const zoneOptions = zoneChoices(managedZones, seatOptions?.zones ?? [], zoneTyping ? '' : draft.zone)
  const zoneSuggestion = zoneTyping ? sameZoneInList(draft.zone, zoneOptions) : null
  const stepOptions = dutchStepOptions(draft.startPrice, draft.floorPrice, faceValue)
  const stepBasis = dutchStepBasis(draft.startPrice, faceValue)
  const stepChoices = [...new Set([...stepOptions, draft.stepAmount])].filter(Boolean).sort((a, b) => Number(a) - Number(b))
  const defaultStep = stepOptions[0]
  useEffect(() => {
    if (stepPicked.current || lockedDutch || draft.type !== 'DUTCH' || draft.stepAmount === defaultStep) return
    change('stepAmount', defaultStep)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [defaultStep, draft.type, draft.stepAmount, lockedDutch])
  const row = (label: string, value: string, strong = false) =>
    <div className={`flex items-center justify-between gap-3 ${strong ? 'text-base font-bold' : 'text-sm'}`}><span>{label}</span><b className="tabular-nums">{value}</b></div>

  // 조건을 갖추지 못했으면 폼을 아예 그리지 않는다. 쓸 수 없는 단계형 폼을 비활성으로 깔아 두면
  // 같은 말이 배너·비활성 버튼·하단 문구로 세 번 반복된다(SellPrerequisites의 주석 참고).
  if (sellerBlocked) return <SellPrerequisites eligibility={eligibility} onReload={onReload} />

  return <form ref={formRef} onSubmit={submit} noValidate className="flex min-w-0 flex-1 flex-col gap-5">
    {(dirty || searchInput.trim() !== '') && <UnsavedChangesGuard saved={saved} />}
    {restored && dirty && <p role="status" className="rounded-md bg-soft p-3 text-sm text-ink">작성하던 내용을 이어서 불러왔어요.</p>}
    {!onlyDescription && <StepBar steps={[...STEPS]} current={step} />}

    <fieldset disabled={busy} className="grid min-w-0 gap-5">
      {step === 0 && <>
        <Question>공연과 회차</Question>
        {ocrApplied && <p role="status" className="rounded-md bg-green-soft p-3 text-sm text-ink">사진에서 읽은 정보를 채웠어요. 공연을 확인하고, 매수와 판매가는 직접 정해주세요.</p>}
        {performanceId ? (
          performance ? <ShowCard show={performance} selected action={<button type="button" className="text-sm font-bold text-brand-green" onClick={() => pickPerformance(0)}>변경</button>} />
            : metadataLoading ? <LoadingState message="공연 정보를 불러오는 중이에요." /> : null
        ) : <>
          <SearchField value={query} onChange={setQuery} onDraftChange={setSearchInput} placeholder="공연명" label="공연 검색" maxLength={100} />
          {!query.trim() && !performances.length && <p className="text-sm text-ink-secondary">티켓에 적힌 공연명 그대로 찾아보세요.</p>}
          {!!searchError && <ErrorState error={searchError} action={<Button onClick={() => void search(false, query.trim())}>다시 검색</Button>} />}
          {searching && !performances.length && <LoadingState message="공연을 찾고 있어요." />}
          {!searching && searchedQuery && !performances.length && <p role="status" className="min-w-0 break-words text-sm text-ink-secondary [overflow-wrap:anywhere]">‘{searchedQuery}’ 검색 결과가 없어요. 티켓에 적힌 공연명으로 다시 찾아보세요.</p>}
          {/* 긴 공연명이 가로로 넘치는 것은 ShowCard가 스스로 막는다 — 그 주석 참고. */}
          {performances.length > 0 && <ul className="grid gap-2" aria-label="공연 검색 결과">{performances.map((show) => <li key={show.id} className="min-w-0"><ShowCard show={show} onClick={() => pickPerformance(show.id)} /></li>)}</ul>}
          {cursor && <Button variant="secondary" busy={searching} onClick={() => void search(true)}>공연 더 보기</Button>}
        </>}
        {/* 사진은 모드가 아니라 보조 행동이다 — 검색 아래 보조 버튼 하나, 누르면 바텀시트(후보 A, 2026-09-18 결정).
            예전 검정 타일 두 개는 모드 선택처럼 보였고 누르면 사라져 무슨 일이 난 건지 알 수 없었다.
            공연을 고른 뒤에도 남긴다 — 공연부터 찾고 나서 좌석을 사진으로 채우려는 사람이 많은데, 예전엔
            공연을 고르는 순간 버튼이 사라져 `변경`으로 공연을 풀어야 다시 보였다. */}
        {!original && <button type="button" className={`${buttonClass('secondary')} w-full gap-2`} onClick={() => setOcrOpen(true)}><CameraIcon className="size-5" />티켓 사진으로 채우기</button>}
        {!original && <Modal open={ocrOpen} onClose={() => setOcrOpen(false)} title="티켓 사진으로 채우기" placement="bottom">
          <TicketOcr variant="sheet" api={api} token={token} disabled={busy || metadataLoading} onApply={(result) => {
            setDraft((current) => applyOcrSuggestion(current, result)); setErrors({}); setSubmitError(null); setOcrOpen(false); setOcrApplied(true)
            // 사진이 고른 것과 다른 공연을 읽으면 사진 쪽을 따른다 — 티켓이 정본이다. 공연이 바뀌면 `변경`을 누른
            // 것과 같이 앞 공연의 회차를 비운다(사진이 회차를 읽었으면 그 값이 이미 들어 있다). 안내 문구가 공연 확인을 청한다.
            if (result.performanceId !== null && result.performanceId !== performanceId) {
              setZoneTyping(false); setPerformance(null); setPerformanceId(result.performanceId)
              if (result.sessionStartsAt === null) change('session', '')
            }
          }} />
        </Modal>}
        {!performance && <p className="text-sm text-ink-secondary">공연을 검색해 선택하면 다음으로 갈 수 있어요.</p>}
        {shown.performance && <p role="alert" className="text-sm text-red-800">{shown.performance}</p>}
        {!!metadataError && <ErrorState error={metadataError} action={<Button onClick={() => setMetadataRetry((value) => value + 1)}>공연 정보 다시 불러오기</Button>} />}
        {performance && <div className="grid gap-3">
          <Label>회차</Label>
          {/* 칩은 다른 판매자가 이미 올린 회차 — 빠른 선택일 뿐이고, 없는 것이 보통이다. 정본 입력은 아래 날짜·시간이다. */}
          {sessions.length > 0 && <div className="flex flex-wrap gap-2" role="radiogroup" aria-label="회차">
            {sessions.map((item) => { const value = seoulInput(item.startsAt); return <button key={item.id} type="button" role="radio" aria-checked={draft.session === value} className={chipClass(draft.session === value)} onClick={() => change('session', value)}>{sessionLabel(value)}</button> })}
            {sessionCursor && <button type="button" className={chipClass(false)} disabled={sessionLoading} onClick={() => void moreSessions()}>{sessionLoading ? '불러오는 중…' : '회차 더 보기'}</button>}
          </div>}
          {/* 달력의 하한은 공연 시작일이 아니라 '오늘과 공연 시작일 중 늦은 쪽'이다. 공연 기간이
              이미 시작된 장기 공연에서는 지난 날짜가 전부 눌리는데, 고르고 나면 `미래의 공연 회차를
              입력해주세요`로 되돌아온다 — 못 고르게 하는 쪽이 짧다. */}
          <SessionDateTimeField value={draft.session} error={shown.session} max={performance.endsOn}
            min={performance.startsOn > seoulInput(new Date().toISOString()).slice(0, 10) ? performance.startsOn : seoulInput(new Date().toISOString()).slice(0, 10)}
            onChange={(value) => change('session', value)} />
        </div>}
      </>}

      {step === 1 && <>
        <Question sub={original ? `${performance?.title ?? ''} · ${sessionLabel(seoulInput(original.sessionStartsAt))} · 회차 변경 불가` : undefined}>좌석</Question>
        {metadataLoading && <LoadingState message="좌석 등급을 확인하고 있어요." />}
        {!!metadataError && <ErrorState error={metadataError} action={<Button onClick={() => setMetadataRetry((value) => value + 1)}>공연 정보 다시 불러오기</Button>} />}
        {grades && (grades.faceValueInputRequired
          ? <div className="grid grid-cols-2 gap-3">{text('seatGrade', '좌석 등급', { maxLength: 30 })}{money('faceValue', '정가')}</div>
          : <div className="grid gap-2"><Label>좌석 등급</Label><GradePicker grades={grades.grades} value={draft.seatGrade} error={shown.seatGrade} onPick={(name) => change('seatGrade', name)} /></div>)}
        <div className="grid gap-2"><Label>좌석 형태</Label><ChoiceChips label="좌석 형태" options={seatTypeOptions} value={draft.seatType} onToggle={(value) => { change('seatType', value); change('adjacent', false); change('numbers', '') }} /></div>
        <div className="flex items-center justify-between gap-3"><Label>매수</Label><Stepper label="매수" value={draft.quantity} max={MAX_QUANTITY} onChange={(value) => change('quantity', value)} /></div>
        {shown.quantity && <p role="alert" className="text-sm text-red-800">{shown.quantity}</p>}
        {Number(draft.quantity) > MAX_QUANTITY && <p role="alert" className="text-sm text-red-800">한 매물에는 {MAX_QUANTITY}매까지 등록할 수 있어요. 더 많으면 나눠서 등록해주세요.</p>}
        {/* 칸 순서는 티켓 표기·확인 요약과 같은 층 → 구역 → 열 → 번호다(`stepFields`와 같다). */}
        {draft.seatType === 'RESERVED' && <div className="grid gap-2">
          {/* 층은 후보에 매이지 않는다 — -10~99의 정수면 된다(LIST-REG-008). 예전엔 `seat-options`에 층이 하나라도
              있으면 그 층들만 칩으로 고르게 해서, 1층 매물만 있는 공연에 2층 티켓을 올릴 방법이 없었다.
              집계한 층은 버리지 않고 참고 한 줄로 남긴다. 지하는 음수라 `지하 1층`을 라벨 옆에 읽어 준다. */}
          <div className="flex items-center justify-between gap-3">
            <Label hint={Number(draft.floor) < 0 ? floorLabel(draft.floor) : undefined}>층</Label>
            <FloorStepper value={draft.floor} invalid={Boolean(shown.floor)} describedBy={shown.floor ? 'floor-error' : 'floor-hint'}
              onChange={(value) => change('floor', value)} onBlur={() => reveal('floor', !draft.floor.trim())} />
          </div>
          <p id="floor-hint" className="text-xs text-ink-secondary">
            지하는 −로 내려요.{seatOptions?.floors.length ? ` 지금 올라온 매물은 ${seatOptions.floors.map(({ value }) => floorLabel(String(value))).join('·')}이에요.` : ''}
          </p>
          {shown.floor && <p id="floor-error" role="alert" className="text-sm text-red-800">{shown.floor}</p>}
        </div>}
        {/* 구역 후보가 있으면 API가 제공한 표준 값을 선택한다. 같은 자리를 `A`·`A구역`·`A 구역`으로
            적으면 자동구매 조건은 그 문자열과 정확히 일치할 때만 걸리므로 한쪽만 잡힌다. 그래서
            단위 없이 이름만 적도록 안내하고, `구역`을 붙여 적으면 칸을 벗어날 때 뗀 값을 권한다 —
            예시는 `LIST-REG-004`가 든 그대로(`가/나/다`, `A/B/C`, `201·202`) 접미사가 없다. 쉼표만
            막는 이유는 그것이 자동구매 구역 조건의 구분자라서다(`AP-REG-009`). 쉼표·30자 규칙은
            평소엔 적지 않고 어길 때 오류로만 말한다 — 판매자 대부분은 닿지 않는 규칙이다. */}
        {zoneOptions.length ? <div className="grid gap-2">
          <Label>구역</Label>
          {/* 구역은 선택 항목이라 고른 칩을 다시 누르면 비운다. */}
          <ChoiceChips label="구역" options={zoneOptions} value={draft.zone}
            onToggle={(value) => { setZoneTyping(false); change('zone', draft.zone === value && !zoneTyping ? '' : value) }} />
          <p className="text-xs text-ink-secondary">티켓에 적힌 구역을 골라 주세요. 목록에 없으면 직접 적을 수 있어요.</p>
          {/* 목록에 없는 구역을 적을 길. 예전에는 목록이 생기는 순간 직접 입력칸이 사라져, 목록에 없는
              티켓은 구역을 비워 올릴 수밖에 없었다. 서버는 목록 밖 값을 막지 않는다(LIST-REG-004). */}
          {zoneTyping
            ? <div className="grid gap-2">
                <TextField label="구역 직접 입력" value={draft.zone} maxLength={30} placeholder="예: A · 가 · 201 · 플로어…"
                  hint="티켓에 적힌 구역 이름만 적어 주세요. ‘구역’은 빼요(A구역 → A)." error={shown.zone}
                  onBlur={() => { reveal('zone', !draft.zone.trim()); hintUnit('zone') }}
                  onChange={(event) => change('zone', event.target.value)} />
                {zoneSuggestion ? <p role="status" className="flex flex-wrap items-center gap-2 text-sm text-ink">
                  목록의 ‘{zoneSuggestion}’과 같은 구역인가요?
                  <button type="button" className="font-bold text-brand-green underline" onClick={() => { change('zone', zoneSuggestion); setZoneTyping(false) }}>이걸로 고르기</button>
                </p> : unitSuggestion('zone', '구역')}
                <button type="button" className="w-fit text-sm font-bold text-ink-secondary underline" onClick={() => setZoneTyping(false)}>목록에서 고르기</button>
              </div>
            : <button type="button" className="w-fit text-sm font-bold text-ink-secondary underline"
                onClick={() => { if (zoneOptions.some(([value]) => value === draft.zone)) change('zone', ''); setZoneTyping(true) }}>목록에 없어요 · 직접 입력</button>}
          {!zoneTyping && shown.zone && <p role="alert" className="text-sm text-red-800">{shown.zone}</p>}
        </div> : <div className="grid gap-2">
          {text('zone', '구역', {
            maxLength: 30, placeholder: '예: A · 가 · 201 · 플로어…',
            hint: '티켓에 적힌 구역 이름만 적어 주세요(A구역 → A). 없으면 비워 두세요.', onBlur: () => hintUnit('zone'),
          })}
          {unitSuggestion('zone', '구역')}
        </div>}
        {/* 열은 `가`·`A`도 된다(ERD §3.6 `row_no` 문자열). 막지 않되 조합 중에 멈춘 자모만 오류로 돌린다.
            숫자로 적힌 열만 구매자의 열 범위 조건에 걸린다(AP-MATCH-005) — 판매자가 고를 수 있는 일이라 적어 둔다. */}
        {draft.seatType === 'RESERVED' && <div className="grid gap-2">
          {text('rowNo', '열', { maxLength: 20, placeholder: '예: 12 · A · 가…',
            hint: '‘열’은 빼고 적어 주세요(12열 → 12). 숫자로 된 열만 열 범위로 찾는 구매자에게 걸려요.', onBlur: () => hintUnit('rowNo') })}
          {unitSuggestion('rowNo', '열')}
        </div>}
        <div className="grid gap-2">
          <Label>{numbersName}</Label>
          <NumberCells label={numbersName} value={draft.numbers} count={Number(draft.quantity) || 1} invalid={Boolean(shown.numbers)}
            onChange={(value) => change('numbers', value)} onLeave={() => reveal('numbers', !draft.numbers.replace(/[,\s]/g, ''))} />
          {shown.numbers && <p role="alert" className="text-sm text-red-800">{shown.numbers}</p>}
        </div>
        {draft.seatType === 'RESERVED' && Number(draft.quantity) >= 2 && <div className="flex"><ToggleChip label="연석 (붙은 자리)" on={draft.adjacent} onToggle={(next) => change('adjacent', next)} /></div>}
      </>}

      {step === 2 && <>
        <Question sub={faceValue ? `정가 ${won(faceValue)} · 1매 기준` : undefined}>가격과 전달</Question>
        <SaleTypeTiles value={draft.type} disabled={lockedDutch} onPick={(value) => change('type', value)} />
        {draft.type === 'NORMAL' ? <>
          <div className="grid gap-1">
            {/* 정가를 바로 위에 적어 두고 상한을 안 걸면, 넘겨 친 뒤 `다음`에서야 막힌다. */}
            {money('price', '판매가', { max: faceValue, overMessage: '판매가는 정가를 넘을 수 없습니다.', hint: UNIT_HINT })}
            {/* 상한 초과는 필드 오류(`판매가는 정가를 넘을 수 없습니다.`)가 이미 말한다. 여기서
                한 번 더 적으면 같은 말이 빨간 글씨로 두 줄 쌓인다. 이 줄은 정상값일 때만 쓴다. */}
            {faceValue && !shown.price && Number(draft.price) > 0 && Number(draft.price) <= faceValue &&
              <p className="text-xs text-ink-secondary tabular-nums">정가보다 <span className="font-bold text-brand-green">{Math.round((1 - Number(draft.price) / faceValue) * 100)}% 낮음</span></p>}
          </div>
          {/* `flex`로 감싸지 않으면 칩이 그리드 칸 폭을 그대로 먹어 큰 버튼으로 보인다. */}
          <div className="flex"><ToggleChip label="가격제안 허용" on={negotiable} onToggle={setNegotiable} /></div>
        </> : <>
          <fieldset disabled={lockedDutch} className="grid gap-3">
            <div className="grid grid-cols-2 gap-3">{money('startPrice', '시작가', { max: faceValue, overMessage: '시작가는 정가를 넘을 수 없습니다.', hint: UNIT_HINT })}{money('floorPrice', '최저가', { max: faceValue, overMessage: '최저가는 정가를 넘을 수 없습니다.', liveError: dutchPriceOrderInvalid ? DUTCH_ORDER_MESSAGE : undefined, hint: UNIT_HINT })}</div>
            {/* 인하 폭·주기는 앱이 정한 짧은 목록이라 칩이다 — 셀렉트는 `좌석 등급`처럼 개수를
                데이터가 정하는 목록의 것이다. 폭은 가격에 맞춰 넷을 고르고(`dutchStepOptions`), 이미
                고른 값이 목록에서 빠지면(옛 매물·초안·가격을 고친 뒤) 그 칩만 덧붙인다. 직접 입력은 없다. */}
            <div className="grid gap-2"><Label>얼마씩</Label>
              <ChoiceChips label="얼마씩" options={stepChoices.map((value) => [value, Number.isFinite(Number(value)) ? won(Number(value)) : value] as const)}
                value={draft.stepAmount} onToggle={(value) => { stepPicked.current = true; change('stepAmount', value) }} />
              {stepBasis && <p className="text-xs text-ink-secondary">{stepBasis}</p>}</div>
            <div className="grid gap-2"><Label>얼마나 자주</Label>
              <ChoiceChips label="얼마나 자주" options={stepIntervalOptions.some(([value]) => value === draft.stepIntervalSec) ? stepIntervalOptions : [...stepIntervalOptions, [draft.stepIntervalSec, intervalLabel(Number(draft.stepIntervalSec))] as const]}
                value={draft.stepIntervalSec} onToggle={(value) => change('stepIntervalSec', value)} /></div>
            {(shown.stepAmount || shown.stepIntervalSec) && <p role="alert" className="text-sm text-red-800">{shown.stepAmount ?? shown.stepIntervalSec}</p>}
          </fieldset>
          <DutchPreview startPrice={draft.startPrice} floorPrice={draft.floorPrice} stepAmount={draft.stepAmount} stepIntervalSec={draft.stepIntervalSec}
            session={lockedDutch ? undefined : draft.session} />
          <p className="text-xs text-ink-secondary">{lockedDutch ? '진행 중인 자동인하는 가격 조건을 바꿀 수 없어요.' : '등록 후에는 가격 조건을 바꿀 수 없어요.'}</p>
        </>}
        <div className="grid gap-2">
          <Label>전달 방법</Label>
          <ChoiceChips multiple label="전달 방법" options={draft.delivery.includes('SHIPPING') ? [...deliveryOptions, ['SHIPPING', '배송'] as const] : deliveryOptions} value={draft.delivery} onToggle={(method) => change('delivery', draft.delivery.includes(method) ? draft.delivery.filter((item) => item !== method) : [...draft.delivery, method])} />
          {shown.delivery && <p role="alert" className="text-sm text-red-800">{shown.delivery}</p>}
        </div>
      </>}

      {step === 3 && <>
        <Question>{onlyDescription ? '설명만 바꿀 수 있어요' : '확인'}</Question>
        {!onlyDescription && <>
          <div className="flex min-w-0 items-center gap-3 rounded-md bg-surface p-3">
            {performance?.posterUrl ? <img src={performance.posterUrl} alt="" width={56} height={80} decoding="async" className="h-20 w-14 shrink-0 rounded-sm bg-soft object-cover" /> : <span className="h-20 w-14 shrink-0 rounded-sm bg-soft" aria-hidden="true" />}
            <div className="min-w-0 text-sm text-ink-secondary">
              <p className="break-words text-base font-bold text-ink [overflow-wrap:anywhere]">{performance?.title}</p>
              <p className="tabular-nums">{sessionText}</p>
              <p>{draft.seatGrade}{draft.seatType === 'RESERVED' ? ` ${floorLabel(draft.floor)}${draft.zone ? ` · ${zoneLabel(draft.zone)}` : ''} · ${draft.rowNo}열 ${draft.numbers}번` : ` 입장 ${draft.numbers}번`} · {draft.quantity}매</p>
              <p className="mt-1 text-xs font-semibold text-brand-green">{draft.type === 'NORMAL' ? '일반 판매' : '자동인하'}</p>
              <p className="text-lg font-bold text-ink tabular-nums">{draft.type === 'NORMAL' ? won(Number(draft.price) || 0) : `${won(Number(draft.startPrice) || 0)} → ${won(Number(draft.floorPrice) || 0)}`}</p>
            </div>
          </div>
          <div className="grid gap-2 rounded-md bg-soft p-3">
            {row(`티켓 금액 (${preview.quantity || 0}매)`, preview.productAmount ? won(preview.productAmount) : '판매가를 입력해주세요')}
            {row('플랫폼 중개 수수료', '0원')}
            <div className="border-t border-line pt-2">{row('판매자 정산 예정액', preview.payout ? won(preview.payout) : '-', true)}</div>
            {draft.type === 'DUTCH' && <p className="text-xs text-ink-secondary">시작가 기준이에요. 내려간 뒤 팔리면 그만큼 줄어요.</p>}
          </div>
        </>}
        <div className="grid gap-1">
          <label className="grid gap-2 text-sm font-bold text-ink">설명 (선택)<textarea className={`${fieldClass} min-h-24 max-h-64 py-3`} maxLength={1000} placeholder="시야, 수령 방법 등 구매자가 알면 좋은 것" value={draft.description} onChange={(event) => change('description', limitText(event.target.value, 1000))} /></label>
          <CharCounter value={draft.description} max={1000} />
        </div>
        {shown.description && <p role="alert" className="text-sm text-red-800">{shown.description}</p>}
      </>}
    </fieldset>

    {shown.form && <p role="alert">{shown.form}</p>}
    {/* 요약은 role="status"다. 필드 오류가 이미 role="alert"이므로 alert을 하나 더 두면 스크린리더가 같은 사건을 두 번 읽는다. */}
    {errorCount > 0 && <p role="status" className="text-sm text-red-800">{errorSummary}</p>}
    {!!submitError && <><ErrorState error={submitError} action={conflict ? <Button onClick={() => { clearListingDraft(draftKey); onReload() }}>최신 상태 다시 불러오기 (입력 초기화)</Button> : undefined} /><FieldErrors error={submitError} />
      {prerequisiteFix && <div className="grid gap-2">
        {/* 가드를 거치지 않고 나간다 — 초안을 보관해 두니 `나가기`를 물을 까닭이 없다. 돌아오면 폼이 되살린다. */}
        <Link to={prerequisiteFix.to} className={buttonClass('secondary')} onClick={() => { keepDraft.current = true; saved.current = true }}>{prerequisiteFix.label}</Link>
        <p className="text-xs text-ink-secondary">입력한 내용은 보관해 둘게요. 마치고 판매로 돌아오면 이어서 쓸 수 있어요.</p>
      </div>}
    </>}

    {/* `mt-auto`는 바 자신에게 준다. 감싸는 div로 묶으면 sticky의 부모가 바 높이만큼뿐이라
        움직일 자리가 없어 고정이 죽는다(1280px 실측). 부모는 화면을 채우는 form이어야 한다.
        데스크톱에서도 고정이다. 예전엔 `md:static`으로 풀었는데 그때는 이 폼이 페이지여서
        긴 본문 끝에 버튼이 놓이는 게 맞았다. 지금은 시트 안의 스크롤 영역이라 풀어 두면
        버튼이 스크롤 아래로 숨는다(1280px 실측). */}
    <div className="sticky bottom-0 -mx-4 mt-auto grid grid-cols-[auto_1fr] gap-2 border-t border-line bg-surface p-3">
      {step > minStep ? <Button variant="secondary" className="px-5" disabled={syncing} onClick={back}>이전</Button> : <span />}
      {step < STEPS.length - 1
        ? <Button type="submit" disabled={syncing || (step === 0 && (!performance || !grades || metadataLoading))}>다음</Button>
        : <Button type="submit" variant="accent" busy={busy} disabled={syncing || metadataLoading || !!metadataError || !grades || conflict}>{busy ? '저장 중…' : original ? '변경 내용 저장' : '판매 등록하기'}</Button>}
    </div>
  </form>
}
