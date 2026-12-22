import { useEffect, useRef, useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { catalogApi } from '../api/catalog'
import { ApiError, mutationKey, type MutationKey } from '../api/client'
import { listingApi, tradeApi, type PaymentMethod } from '../api/commerce'
import type { ListingDetail, PerformanceSession, PerformanceSummary } from '../api/types'
import { won } from '../data/mockData'
import { useAuth } from '../auth/AuthProvider'
import { ChevronLeftIcon } from '../AppShell/icons'
import { DELIVERY_LABELS, parseZones, ZONE_MAX_COUNT, ZONE_MAX_LENGTH } from '../features/agents/agentConditions'
import { withoutUnit } from '../features/common/withoutUnit'
import { expiryCap, expiryProblem } from '../features/agents/agentExtension'
import { afterRegistration } from '../features/agents/agentRegistered'
import { IN_PROGRESS_STATUSES, ONE_PER_PERFORMANCE_CODE, ONE_PER_PERFORMANCE_MESSAGE } from '../features/agents/agentLimit'
import Button from '../features/common/Button'
import { buttonClass } from '../features/common/buttonStyles'
import { ErrorState, FieldErrors, LoadingState } from '../features/common/AsyncState'
import ChoiceChips from '../features/common/ChoiceChips'
import { chipClass } from '../features/common/choiceChipStyles'
import { formatSeoul, recordAt } from '../features/common/datetime'
import { floorLabel } from '../features/common/floorLabel'
import OptionPicker from '../features/common/OptionPicker'
import PickerField from '../features/common/PickerField'
import TextField from '../features/common/TextField'
import UnsavedChangesGuard from '../features/common/UnsavedChangesGuard'
import SearchField from '../features/market/SearchField'
import { seoulInput, seoulTimestamp } from '../features/sell/listingForm'
import { dateLabel } from '../features/sell/sellControlUtils'
import { DatePicker, ShowCard, TimePicker } from '../features/sell/sellControls'

const inputClass = 'min-h-[44px] w-full min-w-0 rounded-md border border-line bg-surface px-3 text-base text-ink'
const MAX_UNIT_PRICE = 10_000_000
const MAX_QUANTITY = 20
const PRICE_OVER_MESSAGE = '장당 최대가격은 1,000만원까지 입력할 수 있어요.'
/** 분 단위로 내린 지금. 빠른 선택의 만료 기준과 범위 검사가 같은 시계를 본다. */
const nowMinute = () => Math.floor(Date.now() / 60_000) * 60_000

const seatTypeOptions = [['', '제한 없음'], ['RESERVED', '지정석'], ['STANDING', '스탠딩']] as const
type SeatType = typeof seatTypeOptions[number][0]

/**
 * 빠른 선택 넷과 `직접 선택`. 설계 §7(자동구매 등록)이 둘을 함께 약속한다 — 빠른 선택만으로는
 * 허용 범위 24시간(AP-REG-003) 중 3시간까지만 걸 수 있었다.
 */
const CUSTOM = 'custom'
const waitOptions = [['10', '10분'], ['30', '30분'], ['60', '1시간'], ['180', '3시간'], [CUSTOM, '직접 선택']] as const

/** 직접 고른 만료의 첫 값. 지금 고른 빠른 선택의 만료를 시각 격자(5분)에 맞게 올린다. */
function customStart(minutes: number) {
  const step = 5 * 60_000
  return seoulInput(new Date(Math.ceil((nowMinute() + minutes * 60_000) / step) * step).toISOString())
}

/**
 * 전달 방식. `SHIPPING`을 빼고 판매 등록이 내주는 세 가지만 건다 — 판매자가 고를 수 없는 값을
 * 구매 조건으로 걸면 그 조건을 켠 순간 영원히 매칭되지 않는다(`ListingEditor`의 `deliveryOptions`).
 * 라벨은 자동구매 카드·시트와 같은 표를 쓴다(`agentConditions`).
 */
const deliveryOptions = [['PIN', DELIVERY_LABELS.PIN], ['ONSITE', DELIVERY_LABELS.ONSITE], ['OTHER', DELIVERY_LABELS.OTHER]] as const
type Delivery = typeof deliveryOptions[number][0]

// 평점은 0.00–5.00 실수지만(ERD §3.8) 숫자를 직접 적게 하지 않는다. 판매자 평점 분포상
// 의미 있는 칸은 넷뿐이고, 자유 입력은 4.37 같은 값을 만들어 매칭만 좁힌다.
const scoreOptions = [['', '제한 없음'], ['3.5', '3.5 이상'], ['4', '4.0 이상'], ['4.5', '4.5 이상']] as const

/**
 * 서버 오류를 칸 옆에 그릴 수 있는 필드. `fieldErrors[].field`가 요청 필드 이름 그대로다
 * (trade-api.md §3.2). 여기 없는 필드는 등록 버튼 위 목록으로 남긴다 — 고칠 칸을 못 찾은
 * 오류를 버리면 무엇이 틀렸는지 알 방법이 없다.
 */
const PLACED_FIELDS = new Set([
  'performanceId', 'maxUnitPrice', 'quantity', 'paymentMethodId', 'expiresAt',
  'sessionId', 'seatType', 'seatGrades', 'minFloor', 'maxFloor', 'zones', 'minRowNo', 'maxRowNo',
  'minFrontNumber', 'maxFrontNumber', 'adjacentOnly', 'deliveryMethods', 'minSellerReviewScore',
])
/** 결제수단 상태 오류는 422가 아니라 403·404·409다(trade-api.md §3.2). 값은 카드 칸 하나를 가리킨다. */
const PAYMENT_METHOD_CODES = new Set(['FORBIDDEN', 'PAYMENT_METHOD_NOT_FOUND', 'PAYMENT_METHOD_INVALID'])

function serverFieldErrors(cause: unknown): Record<string, string> {
  if (!(cause instanceof ApiError)) return {}
  if (PAYMENT_METHOD_CODES.has(cause.code)) return { paymentMethodId: cause.userMessage }
  const found: Record<string, string> = {}
  for (const item of cause.fieldErrors) if (PLACED_FIELDS.has(item.field)) found[item.field] ??= item.message
  return found
}

/** 복수 선택 조건의 켬·끔. 빈 배열이 곧 제한 없음이라 지우는 쪽도 같은 함수다. */
const toggle = <T,>(list: T[], item: T) => list.includes(item) ? list.filter((value) => value !== item) : [...list, item]

/** 접힌 줄의 앞번호 요약. 한쪽만 거는 경우가 흔해서 세 모양을 다 만든다. */
function frontNumberSummary(min: string, max: string) {
  if (min && max) return `앞번호 ${min}~${max}`
  if (min) return `앞번호 ${min} 이상`
  if (max) return `앞번호 ${max} 이하`
  return ''
}

/** 같은 요약의 층 판. 하한·상한이 같으면 `2~2층`이 아니라 `2층`으로 적는다. */
function floorRangeSummary(min: string, max: string) {
  if (min && max) {
    if (min === max) return floorLabel(min)
    return Number(min) < 0 ? `${floorLabel(min)}~${floorLabel(max)}` : `${min}~${max}층`
  }
  if (min) return `${floorLabel(min)} 이상`
  if (max) return `${floorLabel(max)} 이하`
  return ''
}

/** 같은 요약의 열 판. 접미사 꼴인 이유는 `agentConditions`의 `rowRange`와 같다. */
function rowRangeSummary(min: string, max: string) {
  if (min && max) return `${min}~${max}열`
  if (min) return `${min}열 이상`
  if (max) return `${max}열 이하`
  return ''
}

const sessionTime = (value: string) => formatSeoul(value, {
  month: 'long', day: 'numeric', weekday: 'short', hour: 'numeric', minute: '2-digit',
})

function seatSummary(listing: ListingDetail) {
  return [
    sessionTime(listing.sessionStartsAt),
    listing.seatGrade,
    listing.seatType === 'RESERVED' && listing.floor !== null ? floorLabel(listing.floor) : '',
    `${listing.quantity}매`,
  ].filter(Boolean).join(' · ')
}

/**
 * 챗봇에서 넘어온 조건(`agentLink`)을 읽는다. 모양이 틀린 값은 칸마다 버린다 — 손으로 고친
 * 주소 하나로 폼이 422를 받을 조건을 품고 시작하지 않게 한다. 등급·구역은 여기서 후보를 모르므로
 * 그대로 두고 `applyCarried`가 거른다.
 */
function readCarried(params: URLSearchParams, enabled: boolean) {
  const empty = { q: '', quantity: null as string | null, seatType: '' as SeatType, seatGrades: [] as string[], zones: [] as string[], deliveryMethods: [] as Delivery[] }
  if (!enabled) return empty
  const unique = (values: string[], max: number, limit: number) =>
    [...new Set(values.map((value) => value.trim()).filter((value) => value && value.length <= max))].slice(0, limit)
  const quantity = /^\d+$/.test(params.get('quantity') ?? '') ? Number(params.get('quantity')) : 0
  const seatType = params.get('seatType')
  return {
    q: (params.get('q') ?? '').trim().slice(0, 100),
    quantity: quantity >= 1 && quantity <= MAX_QUANTITY ? String(quantity) : null,
    seatType: seatType === 'RESERVED' || seatType === 'STANDING' ? seatType as SeatType : '',
    seatGrades: unique(params.getAll('seatGrade'), 50, 20),
    zones: unique(params.getAll('zone'), ZONE_MAX_LENGTH, ZONE_MAX_COUNT),
    deliveryMethods: [...new Set(params.getAll('delivery'))].filter((value): value is Delivery => deliveryOptions.some(([option]) => option === value)),
  }
}

export default function ApiAgentCreatePage() {
  const { token } = useAuth()
  const navigate = useNavigate()
  const [params] = useSearchParams()
  // 티켓 상세의 `원하는 가격이 되면 자동구매`에서 들어온 경우(`/agents?listing=`). 그 매물의 조건을
  const sourceId = /^\d+$/.test(params.get('listing') ?? '') ? Number(params.get('listing')) : null
  // 공연 상세·팔린 매물에서 들어온 경우(`/agents/new?performance=`). 매물이 없으니 공연만 채운다.
  const performanceParam = /^\d+$/.test(params.get('performance') ?? '') ? Number(params.get('performance')) : null
  // 챗봇 0건 답의 `자동구매`에서 들어온 경우(`features/search/chat.ts`의 `agentLink`). 폼이 받을 수
  // 있는 조건만 온다. 매물에서 들어왔으면 그 매물의 조건이 이기므로 읽지 않는다.
  const [carried] = useState(() => readCarried(params, sourceId === null))
  const [source, setSource] = useState<ListingDetail | null>(null)
  const [sameSeat, setSameSeat] = useState(true)
  const [performances, setPerformances] = useState<PerformanceSummary[]>([])
  const [picked, setPicked] = useState<PerformanceSummary | null>(null)
  // 공연이 정해지지 않은 채 넘어온 검색어는 공연 검색칸에 채워 둔다. 고르는 것은 사람이다.
  const [query, setQuery] = useState(performanceParam === null ? carried.q : '')
  const [searchedQuery, setSearchedQuery] = useState('')
  const [cursor, setCursor] = useState<string | null>(null)
  const [searching, setSearching] = useState(false)
  const [methods, setMethods] = useState<PaymentMethod[]>([])
  const [loading, setLoading] = useState(true)
  // 제출 거절. 칸 옆에 그리는 것은 `errors`이고, 이건 등록 버튼 위에 남는 요약이다.
  const [error, setError] = useState<unknown>(null)
  // 카드 목록 조회 실패. 비어 있는 것과 갈라야 한다 — 같은 화면이면 카드가 있는 사람에게
  // `사용 가능한 자동결제 카드가 없습니다`와 `결제수단 등록하기`를 띄우게 된다.
  const [methodsError, setMethodsError] = useState<unknown>(null)
  const [methodsReload, setMethodsReload] = useState(0)
  const [searchError, setSearchError] = useState<unknown>(null)
  // 칸 옆에 그리는 오류. 키는 요청 필드 이름이다(화면 검증과 서버 `fieldErrors`가 같은 키를 쓴다).
  const [errors, setErrors] = useState<Record<string, string>>({})
  const formRef = useRef<HTMLFormElement>(null)
  const [saving, setSaving] = useState(false)
  const [performanceId, setPerformanceId] = useState('')
  const [paymentMethodId, setPaymentMethodId] = useState('')
  const [maxUnitPrice, setMaxUnitPrice] = useState('')
  const [quantity, setQuantity] = useState(carried.quantity ?? '1')
  const [waitMinutes, setWaitMinutes] = useState<string>('60')
  // `직접 선택`의 값. 서울 시각 'YYYY-MM-DDTHH:mm' — 판매 등록의 회차 일시와 같은 모양이다.
  const [customExpiry, setCustomExpiry] = useState('')
  const [seatType, setSeatType] = useState<SeatType>(carried.seatType)
  const [adjacentOnly, setAdjacentOnly] = useState(false)
  // 공연을 고르면 따라오는 선택지. 회차와 좌석 등급은 공연마다 다르므로 공연이 정해진 뒤에 받는다.
  const [sessions, setSessions] = useState<PerformanceSession[]>([])
  // 회차를 끝까지 받았는지. 첫 페이지만으로 최댓값을 잡으면 실제 마지막 회차보다 이른 값이 상한이
  // 되어, 서버가 받는 만료까지 화면이 막는다. 다 받지 못했으면 24시간만 보고 나머지는 서버에 맡긴다.
  const [sessionsComplete, setSessionsComplete] = useState(false)
  const [grades, setGrades] = useState<string[]>([])
  const [sessionId, setSessionId] = useState('')
  const [seatGrades, setSeatGrades] = useState<string[]>([])
  const [minFloor, setMinFloor] = useState('')
  const [maxFloor, setMaxFloor] = useState('')
  // 목록에서 고른 구역. 직접 적은 쪽은 `zoneText`이고, 실제로 보내는 값은 아래 `zones`가 고른다.
  const [pickedZones, setPickedZones] = useState<string[]>([])
  const [zoneText, setZoneText] = useState('')
  const [floorOptions, setFloorOptions] = useState<number[]>([])
  const [zoneOptions, setZoneOptions] = useState<string[]>([])
  // 후보를 아직 못 받았는지, 받았는데 비었는지를 갈라야 한다. 이걸 두지 않으면 조회가 끝나기
  // 전까지 `zoneOptions`가 `[]`라서 직접 입력 칸이 한 번 번쩍였다가 목록으로 바뀐다.
  const [seatOptionsLoaded, setSeatOptionsLoaded] = useState(false)
  const [minRowNo, setMinRowNo] = useState('')
  const [maxRowNo, setMaxRowNo] = useState('')
  const [minFrontNumber, setMinFrontNumber] = useState('')
  const [maxFrontNumber, setMaxFrontNumber] = useState('')
  const [deliveryMethods, setDeliveryMethods] = useState<Delivery[]>(carried.deliveryMethods)
  const [minScore, setMinScore] = useState('')
  const [conditionsOpen, setConditionsOpen] = useState(false)
  // 넘어온 등급·구역 중 그 공연 후보에 없어 버린 것. 말없이 버리면 넘긴 조건이 걸린 줄 안다.
  const [carriedDropped, setCarriedDropped] = useState<string | null>(null)
  // 넘어온 등급·구역은 후보를 받은 뒤 **한 번만** 옮긴다. 공연을 바꾸면 이미 쓴 것이다.
  const carriedPending = useRef(carried.seatGrades.length > 0 || carried.zones.length > 0)

  useEffect(() => {
    let active = true
    if (!token) return
    // 공연을 미리 받아 두지 않는다. 2,700건이 넘어 select에 다 넣을 수 없고, 앞의 100건만
    // 넣으면 나머지는 고를 방법이 아예 없다. 판매 등록과 같은 q 검색으로 찾는다.
    // 매물을 못 읽어도 빈 폼으로 등록은 할 수 있어야 한다 — 미리 채우기는 편의라 실패를 삼킨다.
    const loadSource = async () => {
      try {
        if (sourceId !== null) {
          const listing = await listingApi.detail(sourceId, token)
          return { listing, performance: await catalogApi.performance(listing.performanceId) }
        }
        if (performanceParam !== null) return { listing: null, performance: await catalogApi.performance(performanceParam) }
        return null
      } catch {
        return null
      }
    }
    Promise.all([tradeApi.paymentMethods(token).catch((cause: unknown) => { if (active) setMethodsError(cause); return null }), loadSource()])
      .then(([methodPage, prefill]) => {
        if (!active) return
        if (methodPage) {
          const usable = methodPage.items.filter((method) => method.status === 'ACTIVE' && method.revocation === 'NONE')
          setMethods(usable)
          // 한 장뿐이면 고를 것이 없다. 비워 두면 그 한 장을 여는 시트를 한 번 더 거쳐야 한다.
          if (usable.length === 1) setPaymentMethodId((current) => current || String(usable[0].id))
        }
        if (prefill) {
          setPicked(prefill.performance); setPerformanceId(String(prefill.performance.id))
          if (prefill.listing) {
            setSource(prefill.listing)
            setQuantity(String(prefill.listing.quantity))
            setSeatType(prefill.listing.seatType)
            applySeatConditions(prefill.listing)
          }
        }
      })
      .finally(() => { if (active) setLoading(false) })
    return () => { active = false }
  }, [token, sourceId, performanceParam, methodsReload])
  const retryMethods = () => { setMethodsError(null); setLoading(true); setMethodsReload((count) => count + 1) }

  const searchRequest = useRef(0)
  useEffect(() => () => { searchRequest.current++ }, [])

  const search = async (more: boolean, term = searchedQuery) => {
    const request = ++searchRequest.current
    setSearching(true); setSearchError(null)
    try {
      const page = await catalogApi.performances({ q: term, limit: 20, ...(more && cursor ? { cursor } : {}) })
      if (request !== searchRequest.current) return
      setPerformances((current) => more
        ? [...current, ...page.items.filter((item) => !current.some((old) => old.id === item.id))]
        : page.items)
      setCursor(page.nextCursor); setSearchedQuery(term)
    } catch (cause) {
      if (request === searchRequest.current) setSearchError(cause)
    } finally {
      if (request === searchRequest.current) setSearching(false)
    }
  }

  // 판매 등록과 같은 300ms 지연. 고른 뒤에는 다시 검색하지 않는다.
  useEffect(() => {
    const term = query.trim()
    if (!term || picked) return
    const timer = setTimeout(() => void search(false, term), 300)
    return () => clearTimeout(timer)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [query, picked])

  const clearError = (key: string) => setErrors((current) => {
    if (!(key in current)) return current
    const rest = { ...current }
    delete rest[key]
    return rest
  })
  const pick = (performance: PerformanceSummary) => {
    setPicked(performance); setPerformanceId(String(performance.id)); clearError('performanceId')
    setPerformances([]); setCursor(null)
  }
  const unpick = () => {
    setPicked(null); setPerformanceId('')
    setQuery(''); setSearchedQuery(''); setPerformances([]); setCursor(null)
  }

  /**
   * 매물의 좌석 조건을 폼에 옮긴다. **구역은 옮기지 않는다** — 이제 에이전트 조건이지만
   * (`AP-REG-001`) 여기서 채우면 `seat-options`가 오기 전에 값이 들어와, 그 매물이 이미 팔려
   * 후보에서 빠진 경우 어느 칩도 켜지지 않은 채 본문에만 남는 보이지 않는 조건이 된다.
   */
  function applySeatConditions(listing: ListingDetail) {
    setSessionId(String(listing.sessionId))
    setSeatGrades([listing.seatGrade])
    const sameFloor = listing.seatType === 'RESERVED' && listing.floor !== null ? String(listing.floor) : ''
    setMinFloor(sameFloor); setMaxFloor(sameFloor)
  }
  const clearSeatConditions = () => {
    setSessionId(''); setSeatGrades([]); setMinFloor(''); setMaxFloor(''); setPickedZones([]); setZoneText('')
    setMinRowNo(''); setMaxRowNo('')
  }

  // 공연이 정해져야 회차와 좌석 등급을 알 수 있다. 둘 다 없어도 등록은 되어야 하므로
  // 실패는 삼키고 그 줄만 그리지 않는다 — 등급을 못 읽었다고 자동구매를 막을 이유가 없다.
  const loadedFor = useRef('')
  useEffect(() => {
    if (!performanceId) { setSessions([]); setSessionsComplete(false); setGrades([]); setSeatOptionsLoaded(false); return }
    // 공연을 바꾸면 앞 공연에 속한 조건은 버린다. 다른 공연의 회차를 보내면 422다.
    if (loadedFor.current && loadedFor.current !== performanceId) clearSeatConditions()
    loadedFor.current = performanceId
    setSeatOptionsLoaded(false)
    let active = true
    const id = Number(performanceId)
    void Promise.all([
      catalogApi.sessions(id).then((page) => ({ items: page.items, complete: !page.nextCursor }))
        .catch(() => ({ items: [] as PerformanceSession[], complete: false })),
      catalogApi.seatGrades(id).then((page) => page.grades.map((grade) => grade.name)).catch(() => [] as string[]),
      catalogApi.seatOptions(id).catch(() => ({ floors: [], zones: [] })),
    ]).then(([nextSessions, nextGrades, seatOptions]) => {
      if (!active) return
      setSessions(nextSessions.items); setSessionsComplete(nextSessions.complete); setGrades(nextGrades)
      const nextZones = seatOptions.zones.map((zone) => zone.value)
      setFloorOptions(seatOptions.floors.map((floor) => floor.value))
      setZoneOptions(nextZones)
      setSeatOptionsLoaded(true)
      if (carriedPending.current) { carriedPending.current = false; applyCarried(nextGrades, nextZones) }
    })
    return () => { active = false }
    // `applyCarried`는 넘어온 값(`carried`, 첫 렌더에 고정)과 ref만 읽는다. 공연이 바뀔 때만 다시 받는다.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [performanceId])

  /**
   * 이 공연에 이미 진행 중인 내 자동구매가 있는지(`AP-REG-010`). 있으면 등록은 409로 끝나므로
   * 공연을 고른 순간 미리 말한다. 조회가 실패하면 모르는 것으로 두고 막지 않는다 — 판정은
   * 서버가 하고, 여기서 틀리게 막으면 걸 수 있는 사람이 못 건다.
   */
  const [alreadyRunning, setAlreadyRunning] = useState(false)
  useEffect(() => {
    setAlreadyRunning(false)
    if (!token || !performanceId) return
    let active = true
    const id = Number(performanceId)
    tradeApi.automaticPurchases(token, undefined, { performanceId: id, status: IN_PROGRESS_STATUSES })
      .then((page) => {
        if (active) setAlreadyRunning(page.items.some((item) => item.performanceId === id && IN_PROGRESS_STATUSES.includes(item.status)))
      })
      .catch(() => undefined)
    return () => { active = false }
  }, [token, performanceId])

  /**
   * 넘어온 등급·구역을 그 공연의 후보에 맞춘다. **후보에서만 고르는 규칙은 넘어온 값에도 같다** —
   * 후보에 없는 값을 채우면 어느 칩도 켜지지 않은 채 본문에만 실리는 보이지 않는 조건이 된다.
   * 버린 값은 한 줄로 알린다.
   *
   * 구역 후보가 하나도 없으면 폼이 직접 입력을 여는 경우라(`AP-REG-009`) 그 칸에 적어 둔다 —
   * 사용자가 적었을 것을 대신 적은 것이고, 양식 검사도 그대로 받는다.
   *
   * 미리 채운 값은 사용자가 쓴 것이 아니므로 이탈 경고의 기준도 같이 옮긴다. 단 그사이 사용자가
   * 이미 무언가를 바꿨으면 기준을 그대로 둔다 — 옮기면 그 변경이 경고에서 빠진다.
   */
  function applyCarried(nextGrades: string[], nextZones: string[]) {
    const keptGrades = carried.seatGrades.filter((grade) => nextGrades.includes(grade))
    const droppedGrades = carried.seatGrades.filter((grade) => !nextGrades.includes(grade))
    const freeInput = nextZones.length === 0
    const keptZones = freeInput ? [] : carried.zones.filter((zone) => nextZones.includes(zone))
    const droppedZones = freeInput ? [] : carried.zones.filter((zone) => !nextZones.includes(zone))
    if (pristine.current === latestSnapshot.current) pristine.current = null
    setSeatGrades(keptGrades)
    if (freeInput) setZoneText(carried.zones.join(', ')); else setPickedZones(keptZones)
    const parts = [
      droppedGrades.length ? `${droppedGrades.map((grade) => `'${grade}'`).join(', ')} 등급` : '',
      droppedZones.length ? `${droppedZones.map((zone) => `'${zone}'`).join(', ')} 구역` : '',
    ].filter(Boolean)
    setCarriedDropped(parts.length ? `${parts.join(', ')}은 이 공연에서 고를 수 없어서 뺐어요.` : null)
  }

  // 좌석 형태를 풀면 그것에 매인 조건도 같이 푼다. 남겨 두면 422다 —
  // 층은 `RESERVED`에서만, 앞번호는 좌석 형태를 골랐을 때만 보낼 수 있다(trade-api.md §자동구매).
  const changeSeatType = (next: SeatType) => {
    setSeatType(next)
    // 열은 지정석에만 있다 — `row_no`가 `RESERVED` 필수·`STANDING` NULL이다(ERD §3.6).
    if (next !== 'RESERVED') { setAdjacentOnly(false); setMinFloor(''); setMaxFloor(''); setMinRowNo(''); setMaxRowNo('') }
    if (next === '') { setMinFrontNumber(''); setMaxFrontNumber('') }
  }

  /**
   * 구역을 직접 적게 하는 자리. 후보가 **하나도 없을 때만** 연다(`AP-REG-009`).
   *
   * 아직 매물이 없는 공연에 미리 걸어 두는 것이 에이전트의 본래 쓰임인데, 후보가 비었다고 줄을
   * 지우면 그 사람은 구역을 영영 걸 수 없다. 후보가 생기는 순간부터는 다시 목록에서만 고른다 —
   * 고를 수 있는 값이 있는데 적게 하면 오타가 들어온다.
   */
  const zoneFreeInput = seatOptionsLoaded && zoneOptions.length === 0
  const typedZones = parseZones(zoneText)
  const zones = zoneFreeInput ? typedZones : pickedZones
  /**
   * 양식 위반. **한계는 `listing.zone`이 담을 수 있는 것과 같게만 둔다** — 글자 종류를 더
   * 좁히면(한글·영숫자만 같은 규칙) 판매자가 `A-1`이나 `A 구역`으로 저장한 자리를 구매자가
   * 표현할 방법이 사라져, 양식이 매칭을 돕는 게 아니라 못 잡는 조건만 늘린다.
   */
  const tooLongZone = typedZones.find((zone) => zone.length > ZONE_MAX_LENGTH)
  const zoneTooMany = typedZones.length > ZONE_MAX_COUNT
  const zoneTooLong = tooLongZone !== undefined
  const zoneMessage = zoneTooMany ? `구역은 최대 ${ZONE_MAX_COUNT}개까지예요. 지금 ${typedZones.length}개 적었어요.`
    : tooLongZone ? `구역 하나는 ${ZONE_MAX_LENGTH}자까지예요. '${tooLongZone.slice(0, 8)}…'가 ${tooLongZone.length}자예요.`
    : '아직 매물이 없어요. 적어 둔 구역의 매물이 올라오면 바로 잡아요.'
  /**
   * `A구역` → `‘A’로 적을까요?`. 판매 등록과 같은 제안이다(`withoutUnit`) — 판매 등록은 `A`로
   * 적게 안내하므로 구매자가 `A구역`으로 걸면 정확히 일치 대조(`AP-MATCH-005`)에서 빗나간다.
   * 자동으로 떼지 않는다 — `가구역`처럼 단위까지가 이름인 표기도 있다.
   */
  const zoneUnitHints = typedZones.flatMap((zone) => {
    const suggestion = withoutUnit(zone, '구역')
    return suggestion ? [[zone, suggestion] as const] : []
  })


  /**
   * 작성 중 이탈 경고의 기준. 사용자가 바꿀 수 있는 값만 모은다. 기준은 **불러오기가 끝난
   * 뒤의 폼**이다 — `?listing=`·`?performance=`로 미리 채운 값은 사용자가 쓴 것이 아니므로
   * 그대로 나가도 묻지 않는다. 제출이 성공하면 `saved`가 서서 목록으로 가는 이동은 막지 않는다.
   */
  const formSnapshot = JSON.stringify([performanceId, paymentMethodId, maxUnitPrice, quantity, waitMinutes, customExpiry, seatType,
    adjacentOnly, sessionId, seatGrades, minFloor, maxFloor, pickedZones, zoneText, minRowNo, maxRowNo,
    minFrontNumber, maxFrontNumber, deliveryMethods, minScore, sameSeat, picked ? '' : query.trim()])
  const pristine = useRef<string | null>(null)
  const saved = useRef(false)
  // 비동기로 채우는 값(`applyCarried`)이 "아직 아무도 손대지 않았나"를 묻는 데 쓴다.
  const latestSnapshot = useRef('')
  useEffect(() => { latestSnapshot.current = formSnapshot; if (!loading) pristine.current ??= formSnapshot })

  const createKey = useRef<MutationKey>(null)
  // 만료 기준 시각을 createKey와 같은 수명으로 고정한다. 제출할 때마다 `Date.now()`를 읽으면
  // 재시도가 분 경계를 넘는 순간 `expiresAt`이 달라지고, 본문 지문이 달라지니 mutationKey가
  // 새 멱등키를 뽑는다 — 첫 POST가 서버엔 닿고 응답만 유실됐다면 자동구매가 두 건 생긴다.
  const expiryBase = useRef<number | null>(null)

  /**
   * 공연 마지막 회차 시작시각 — 만료 상한의 한쪽(AP-REG-003). 연장 버튼(`planExtension`)과 같은
   * 식을 쓴다. 회차를 끝까지 받은 공연만 안다.
   */
  const finalSessionStartsAt = sessionsComplete && sessions.length
    ? sessions.reduce((last, session) => Date.parse(session.startsAt) > Date.parse(last) ? session.startsAt : last, sessions[0].startsAt)
    : null
  // 날짜와 시각을 둘 다 골랐는지. 한쪽만 고르면 'T13:00'이나 '2026-09-26T'가 된다.
  const customComplete = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(customExpiry)
  /** 지금 고른 만료. 빠른 선택은 기준 시각(`expiryBase`)에서 세고, 직접 선택은 고른 서울 시각 그대로다. */
  const expiresAtMs = (base: number) => waitMinutes === CUSTOM
    ? (customComplete ? Date.parse(seoulTimestamp(customExpiry)) : Number.NaN)
    : base + Number(waitMinutes) * 60_000
  /** 만료 범위 오류 문구. 서버 422 `EXPIRES_AT_OUT_OF_RANGE`와 같은 기준이라 여기서 먼저 말한다. */
  const expiryMessage = (now: number, base: number) => {
    if (waitMinutes === CUSTOM && !customComplete) return '만료 날짜와 시각을 모두 골라주세요.'
    const problem = expiryProblem(expiresAtMs(base), now, finalSessionStartsAt)
    if (problem === 'PAST') return '지금 이후의 시각을 골라주세요.'
    if (problem === 'MAX_WINDOW') return '만료는 지금부터 24시간 안으로만 고를 수 있어요.'
    if (problem === 'FINAL_SESSION') return `공연 마지막 회차가 시작하는 ${recordAt(finalSessionStartsAt!)}까지만 기다릴 수 있어요.`
    return undefined
  }
  const pickWait = (next: string) => {
    if (next === CUSTOM && waitMinutes !== CUSTOM && !customExpiry) setCustomExpiry(customStart(Number(waitMinutes)))
    setWaitMinutes(next); clearError('expiresAt')
  }
  const changeCustomExpiry = (next: string) => { setCustomExpiry(next); clearError('expiresAt') }

  /**
   * 첫 오류로 화면을 옮긴다. 판매 등록의 `focusFirstError`와 같은 일을 한다 — 등록 버튼은 맨
   * 아래인데 틀린 칸은 대개 위라, 옮기지 않으면 버튼을 눌러도 아무 일 없는 것처럼 보인다.
   *
   * 판매 쪽과 달리 `aria-invalid`와 `role="alert"`을 한 선택자로 묻는다. 공연 칸은 검색창이라
   * 오류를 `alert` 문장으로만 그리는데, `aria-invalid`를 먼저 찾으면 그 아래 가격 칸으로 건너뛴다.
   * 문장이 잡히면 같은 묶음의 첫 컨트롤로 포커스를 옮긴다.
   */
  const focusFirstError = () => {
    requestAnimationFrame(() => {
      const target = formRef.current?.querySelector<HTMLElement>('[aria-invalid="true"], [role="alert"]')
      if (!target) return
      target.scrollIntoView({ block: 'center', behavior: 'smooth' })
      const control = target.matches('input, button') ? target
        : target.closest('fieldset')?.querySelector<HTMLElement>('input, button')
      control?.focus({ preventScroll: true })
    })
  }

  /** 필수 넷의 화면 검증. 폼이 `noValidate`라 `required`·`min`·`step`은 이제 아무것도 막지 않는다. */
  const validate = () => {
    const found: Record<string, string> = {}
    if (!performanceId) found.performanceId = '구매할 공연을 선택해주세요.'
    const price = Number(maxUnitPrice)
    if (!maxUnitPrice) found.maxUnitPrice = '장당 최대가격을 입력해주세요.'
    else if (price > MAX_UNIT_PRICE) found.maxUnitPrice = PRICE_OVER_MESSAGE
    // 1,000원 이상·1,000원 단위(`MAX_UNIT_PRICE_INVALID`). 서버 왕복 없이 여기서 말한다.
    else if (price < 1000 || price % 1000 !== 0) found.maxUnitPrice = '1,000원 단위로 입력해주세요.'
    const count = Number(quantity)
    if (!quantity || !Number.isInteger(count) || count < 1 || count > MAX_QUANTITY) found.quantity = `매수는 1~${MAX_QUANTITY}매로 입력해주세요.`
    // 고르지 않으면 `Number('')`가 `paymentMethodId: 0`을 실어 보냈다.
    if (!methods.some((method) => String(method.id) === paymentMethodId)) found.paymentMethodId = '자동결제 카드를 선택해주세요.'
    // 누른 시각으로 다시 잰다. 빠른 선택은 재시도에도 같은 만료를 보내도록 고정한 기준을 쓴다.
    const now = Date.now()
    const expiry = expiryMessage(now, expiryBase.current ?? Math.floor(now / 60_000) * 60_000)
    if (expiry) found.expiresAt = expiry
    return found
  }

  async function submit(event: React.FormEvent) {
    event.preventDefault()
    if (!token) return
    const found = validate()
    setErrors(found); setError(null)
    // 서버도 같은 것을 막지만(`ZONE_INVALID`) 여기서 끊는다 — 접힌 칸 안의 오타 하나로 왕복할 일이 아니다.
    // 문구는 칸 아래 `zone-hint`가 이미 말하고 있어 다시 적지 않는다.
    const zoneInvalid = zoneTooMany || zoneTooLong
    if (zoneInvalid) setConditionsOpen(true)
    if (Object.keys(found).length || zoneInvalid) { focusFirstError(); return }
    setSaving(true)
    try {
      expiryBase.current ??= Math.floor(Date.now() / 60_000) * 60_000
      const body = {
        performanceId: Number(performanceId), sessionId: sessionId ? Number(sessionId) : null,
        maxUnitPrice: Number(maxUnitPrice), quantity: Number(quantity),
        paymentMethodId: Number(paymentMethodId), seatType: seatType ? seatType as 'RESERVED' | 'STANDING' : null,
        // 복수 선택 조건은 절대 `null`이 아니다 — `[]`가 제한 없음이다(trade-api.md §자동구매).
        seatGrades, zones,
        // 층·열은 지정석에만 있다(`FLOOR_REQUIRES_RESERVED_SEAT_TYPE`).
        minFloor: seatType === 'RESERVED' && minFloor ? Number(minFloor) : null,
        maxFloor: seatType === 'RESERVED' && maxFloor ? Number(maxFloor) : null,
        // 열은 지정석에만 있다(`ROW_REQUIRES_RESERVED_SEAT_TYPE`).
        minRowNo: seatType === 'RESERVED' && minRowNo ? Number(minRowNo) : null,
        maxRowNo: seatType === 'RESERVED' && maxRowNo ? Number(maxRowNo) : null,
        minFrontNumber: seatType && minFrontNumber ? Number(minFrontNumber) : null,
        maxFrontNumber: seatType && maxFrontNumber ? Number(maxFrontNumber) : null,
        adjacentOnly: seatType === 'RESERVED' && Number(quantity) >= 2 && adjacentOnly,
        deliveryMethods, minSellerReviewScore: minScore ? Number(minScore) : null,
        expiresAt: new Date(expiresAtMs(expiryBase.current)).toISOString(),
      }
      // 결과를 모르는 재시도가 자동구매를 두 건 만들지 않도록 같은 본문엔 같은 키를 쓴다.
      // 대기 시간을 바꾸면 본문이 달라져 새 키가 나온다 — 다른 요청이니 그게 맞다.
      const created = await tradeApi.createAutomaticPurchase(token, body, mutationKey(createKey, body))
      saved.current = true
      const { to, notice } = afterRegistration(created, '자동구매를 등록했습니다.')
      navigate(to, { replace: true, state: { notice } })
    } catch (cause) {
      // 거절당했으면 접힌 칸을 연다. 422가 가리키는 필드가 접혀 있으면 무엇을 고치라는 건지
      // 알 방법이 없다 — 오류만 뜨고 고칠 칸은 안 보이는 화면이 된다.
      // 4xx는 서버가 결과를 확정한 응답이고 그 응답이 키에 묶여 재생된다(trade-api §1.5). 키와 만료 기준 시각을
      // 들고 있으면 다른 탭에서 진행 중 자동구매를 취소하거나 카드를 고치고 돌아와도 같은 거절만 돌아오고, 기준 시각이
      // 낡아 빠른 선택이 과거가 된다. 처리 중 충돌만 같은 키로 다시 보낸다. 네트워크 끊김·5xx는 결과를 모르니 그대로 둔다.
      if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500 && cause.code !== 'IDEMPOTENCY_REQUEST_IN_PROGRESS') {
        createKey.current = null; expiryBase.current = null
      }
      setError(cause); setErrors(serverFieldErrors(cause)); focusFirstError()
      // 공연당 하나(`AP-REG-010`)에 걸린 것은 조건 칸의 문제가 아니라 펼칠 이유가 없다.
      if (cause instanceof ApiError && cause.code === ONE_PER_PERFORMANCE_CODE) setAlreadyRunning(true)
      else setConditionsOpen(true)
    } finally { setSaving(false) }
  }

  // 접힌 세부 조건의 한 줄 요약. 카드·시트의 `conditionChips`와 같은 차례다(가격·매수는 본문에
  // 이미 보이므로 뺀다). 아무것도 안 골랐으면 비어 있고, 그때는 버튼이 '제한 없음'이라고 말한다.
  const pickedSession = sessions.find((session) => String(session.id) === sessionId)
  const conditionSummary = [
    pickedSession ? sessionTime(pickedSession.startsAt) : '',
    seatType ? seatTypeOptions.find(([value]) => value === seatType)?.[1] ?? '' : '',
    seatGrades.join('·'),
    seatType === 'RESERVED' ? floorRangeSummary(minFloor, maxFloor) : '',
    zones.join('·'),
    seatType === 'RESERVED' ? rowRangeSummary(minRowNo, maxRowNo) : '',
    frontNumberSummary(minFrontNumber, maxFrontNumber),
    seatType === 'RESERVED' && Number(quantity) >= 2 && adjacentOnly ? '연석만' : '',
    deliveryMethods.map((method) => DELIVERY_LABELS[method]).join('·'),
    minScore ? `★${Number(minScore).toFixed(1)} 이상` : '',
  ].filter(Boolean)

  const usingSource = !!source && Number(performanceId) === source.performanceId
  // 지금 가격 이상이면 등록 직후 즉시 탐색(AP-MATCH-001)이 바로 산다. 모르고 누르면 기다리려던 사람이 바로 결제된다.
  const buysNow = usingSource && Number(maxUnitPrice) >= source.currentUnitPrice

  /** 칸 옆 오류 한 줄. 범위처럼 필드 둘이 한 칸이면 먼저 온 것을 쓴다. `TextField`의 오류와 같은 모양이다. */
  const inlineError = (...fields: string[]) => {
    const message = fields.map((field) => errors[field]).find(Boolean)
    return message ? <p role="alert" className="text-sm text-red-800">{message}</p> : null
  }
  // 칸 옆에 그리지 못한 오류만 버튼 위에 남긴다. 결제수단 상태 오류는 카드 칸이 이미 말한다.
  const cardError = error instanceof ApiError && PAYMENT_METHOD_CODES.has(error.code)
  const limitError = error instanceof ApiError && error.code === ONE_PER_PERFORMANCE_CODE
  const unplaced = error instanceof ApiError
    ? new ApiError(error.status, error.code, error.message, error.fieldErrors.filter((item) => !PLACED_FIELDS.has(item.field)))
    : error
  // 한도를 넘긴 값은 치는 즉시 말한다. `max` 속성은 더 큰 값을 치는 것을 막지 않는다(판매 등록의 `money`).
  const priceError = errors.maxUnitPrice ?? (Number(maxUnitPrice) > MAX_UNIT_PRICE ? PRICE_OVER_MESSAGE : undefined)
  // 만료도 범위를 넘은 순간 말한다 — 제출해야 알면 날짜·시각을 다시 여는 왕복이 한 번 더 든다.
  // 직접 선택은 날짜·시각을 다 고른 뒤에만, 빠른 선택은 마지막 회차가 더 이를 때만 걸린다.
  const renderNow = nowMinute()
  const expiryBaseNow = expiryBase.current ?? renderNow
  const liveExpiryError = waitMinutes === CUSTOM && !customExpiry ? undefined : expiryMessage(renderNow, expiryBaseNow)
  const expiryError = errors.expiresAt ?? liveExpiryError
  const expiryPreview = expiresAtMs(expiryBaseNow)
  const { cap: expiryLimit, reason: expiryLimitReason } = expiryCap(renderNow, finalSessionStartsAt)
  const customDate = customExpiry.slice(0, 10)
  const customTime = customExpiry.slice(11, 16)
  const joinCustom = (date: string, time: string) => changeCustomExpiry(date || time ? `${date}T${time}` : '')

  if (loading) return <LoadingState message="등록 정보를 불러오는 중이에요." />
  return <div className="grid w-full min-w-0 gap-5">
    <h1 className="sr-only">자동구매 등록</h1>
    {methodsError !== null
      ? <ErrorState error={methodsError} title="자동결제 카드를 불러오지 못했어요." action={<Button onClick={retryMethods}>다시 불러오기</Button>} />
      : methods.length === 0 ? <div className="rounded-md bg-surface p-5"><p className="font-bold">사용 가능한 자동결제 카드가 없습니다.</p><Button className="mt-3" onClick={() => navigate('/my/payments')}>결제수단 등록하기</Button></div> :
    <form ref={formRef} onSubmit={submit} noValidate className="grid min-w-0 gap-4 rounded-md bg-surface p-5 shadow-sm">
      <fieldset className="grid min-w-0 gap-2">
        <legend className="mb-1.5 text-sm font-semibold">공연</legend>
        {picked
          ? <>
              <ShowCard show={picked} selected action={<span className="sr-only">선택됨</span>} />
              {/* 자동구매는 매물 하나를 지정하지 않는다(POST /api/automatic-purchases에 listingId가 없다).
                  그래서 "이 티켓"이 아니라 "이 티켓과 같은 조건"이라고 말한다 — 같은 조건의 다른 매물이
                  먼저 오면 그것을 산다. */}
              {usingSource && <label className="flex min-h-[44px] items-start gap-2.5 rounded-md bg-soft p-3">
                <input type="checkbox" className="mt-1" checked={sameSeat} onChange={(event) => {
                  setSameSeat(event.target.checked)
                  if (event.target.checked) applySeatConditions(source); else clearSeatConditions()
                }} />
                <span className="min-w-0"><span className="block text-sm font-semibold text-ink">이 티켓과 같은 좌석 조건으로 찾기</span><span className="block text-xs text-ink-secondary">{seatSummary(source)}</span></span>
              </label>}
              {/* 제출 전에 미리 말한다. 버튼을 막지는 않는다 — 다른 탭에서 방금 취소했을 수 있고 판정은 서버가 한다. */}
              {alreadyRunning && !limitError && <p role="status" className="text-sm font-bold text-ink">{ONE_PER_PERFORMANCE_MESSAGE}{' '}
                <Link to="/agents" className="font-bold text-brand-green underline">진행 중 자동구매 보기</Link></p>}
              <Button variant="secondary" type="button" onClick={unpick}>다른 공연 고르기</Button>
            </>
          : <>
              {/* `q`는 공연명 부분 일치다(performance-catalog-api.md). 아티스트로 찾게 안내하면 결과가 없는 검색을 부른다. */}
              <SearchField value={query} onChange={setQuery} placeholder="공연명" label="공연 검색" maxLength={100} />
              {inlineError('performanceId')}
              {!query.trim() && <p className="text-sm text-ink-secondary">사고 싶은 공연을 검색해 선택하세요.</p>}
              {searchError !== null && <ErrorState error={searchError} action={<Button type="button" onClick={() => void search(false, query.trim())}>다시 검색</Button>} />}
              {searching && performances.length === 0 && <LoadingState message="공연을 찾고 있어요." />}
              {!searching && searchedQuery && performances.length === 0
                && <p role="status" className="min-w-0 text-sm text-ink-secondary"><span className="block max-w-full truncate" title={searchedQuery}>'{searchedQuery}'</span><span>검색 결과가 없어요. 공연명으로 다시 찾아보세요.</span></p>}
              {performances.length > 0 && <ul className="grid gap-2" aria-label="공연 검색 결과">
                {performances.map((show) => <li key={show.id}><ShowCard show={show} onClick={() => pick(show)} /></li>)}
              </ul>}
              {cursor && <Button variant="secondary" type="button" busy={searching} onClick={() => void search(true)}>공연 더 보기</Button>}
            </>}
      </fieldset>
      {/* 돈 칸은 판매 등록의 `money`와 같다 — 천 단위 쉼표로 적고 숫자만 남겨 상태에 넣는다.
          `type="number"`로는 쉼표를 넣을 수 없어 text로 받고 `inputMode`로 숫자 키패드를 유지한다. */}
      <div className="grid min-w-0 grid-cols-2 gap-3">
        <TextField id="agent-max-price" label="장당 최대가격" inputMode="numeric" className="tabular-nums" hint="최대 1,000만원"
          value={maxUnitPrice ? Number(maxUnitPrice).toLocaleString('ko-KR') : ''} error={priceError}
          aria-describedby={usingSource ? 'max-price-hint' : undefined}
          onChange={(event) => { setMaxUnitPrice(event.target.value.replace(/\D/g, '').replace(/^0+/, '').slice(0, 9)); clearError('maxUnitPrice') }} />
        <TextField id="agent-quantity" label="매수" type="number" min={1} max={MAX_QUANTITY} inputMode="numeric" hint="1~20매"
          value={quantity} error={errors.quantity}
          onChange={(event) => { setQuantity(event.target.value === '' ? '' : String(Math.min(Number(event.target.value), MAX_QUANTITY))); clearError('quantity') }} />
      </div>
      {usingSource && <p id="max-price-hint" className={`-mt-2 text-xs ${buysNow ? 'font-bold text-ink' : 'text-ink-secondary'}`}>{buysNow ? `지금 가격(${won(source.currentUnitPrice)}) 이상이라 등록하자마자 구매될 수 있어요.` : `지금 가격 ${won(source.currentUnitPrice)}`}</p>}
      <OptionPicker
        label="자동결제 카드" placeholder="카드를 선택하세요" sheetTitle="자동결제 카드 선택"
        value={paymentMethodId} onPick={(next) => { setPaymentMethodId(next); clearError('paymentMethodId') }} error={errors.paymentMethodId}
        options={methods.map((method) => ({ value: String(method.id), label: method.alias, sub: method.maskedNumber }))}
      />
      {/* 선택 조건 10가지는 접어 둔다. 설계 §7.2가 "폼이 길면 에이전트를 아무도 만들지 않는다"고
          적어 둔 그대로, 필수 넷만 보이는 화면을 지키기 위해서다. 판매 등록처럼 단계로 쪼개지
          않는 이유도 같다 — 필수만 채우고 끝낼 사람에게 `다음`을 두 번 더 누르게 만든다. */}
      <div className="grid min-w-0 gap-2 rounded-md border border-line p-3">
        <button type="button" aria-expanded={conditionsOpen} aria-controls="agent-conditions"
          className="flex min-h-11 w-full min-w-0 items-center justify-between gap-2 text-left"
          onClick={() => setConditionsOpen((open) => !open)}>
          <span className="min-w-0">
            <span className="block text-sm font-semibold text-ink">세부 조건</span>
            {/* 접힌 채로도 무엇을 걸었는지 보여야 한다. 안 그러면 접힌 상자가 빈 상자로 읽힌다. */}
            <span className="line-clamp-2 break-words text-xs text-ink-secondary [overflow-wrap:anywhere]">{conditionSummary.length ? conditionSummary.join(' · ') : '제한 없음 — 이 공연의 모든 매물'}</span>
          </span>
          <ChevronLeftIcon className={`size-5 shrink-0 text-ink-secondary ${conditionsOpen ? 'rotate-90' : '-rotate-90'}`} aria-hidden="true" />
        </button>
        {carriedDropped && <p role="status" className="text-xs font-bold text-ink">{carriedDropped}</p>}
        {conditionsOpen && <div id="agent-conditions" className="grid min-w-0 gap-4 border-t border-line pt-3">
          {/* 회차는 공연을 고른 뒤에만 고를 수 있다. 목록이 스무 회차를 넘기도 해서 칩이 아니라 시트다. */}
          {sessions.length > 0 && <OptionPicker
            label="회차" placeholder="전 회차" sheetTitle="회차 선택"
            value={sessionId} onPick={setSessionId} error={errors.sessionId}
            options={[{ value: '', label: '전 회차' }, ...sessions.map((session) => ({ value: String(session.id), label: sessionTime(session.startsAt) }))]}
          />}
          <fieldset className="grid min-w-0 gap-2">
            <legend className="mb-1.5 text-sm font-semibold">좌석 형태</legend>
            <ChoiceChips label="좌석 형태" options={seatTypeOptions} value={seatType} onToggle={changeSeatType} />
            {inlineError('seatType')}
          </fieldset>
          {seatType === 'RESERVED' && Number(quantity) >= 2 && <label className="flex min-h-[44px] items-center gap-2 text-sm font-semibold"><input type="checkbox" checked={adjacentOnly} onChange={(event) => setAdjacentOnly(event.target.checked)} /> 연석만 매칭</label>}
          {inlineError('adjacentOnly')}
          {/* 등급은 공연마다 다르므로 KOPIS가 파싱한 그 공연의 등급만 건다. 못 읽은 공연은 줄이 없다 —
              `VIP석`처럼 직접 적게 하면 판매자 표기와 한 글자만 달라도 영원히 안 잡힌다(`AP-MATCH-006`). */}
          {grades.length > 0 && <fieldset className="grid min-w-0 gap-2">
            <legend className="mb-1.5 text-sm font-semibold">좌석 등급</legend>
            <ChoiceChips multiple label="좌석 등급" options={grades.map((grade) => [grade, grade] as const)} value={seatGrades}
              onToggle={(next) => setSeatGrades((current) => toggle(current, next))} />
            {inlineError('seatGrades')}
          </fieldset>}
          {/* 층은 **후보에 매이지 않는다**(`AP-REG-009`). 예전에는 그 공연에 지금 올라온 매물에서
              집계한 후보 중에서만 고르게 했는데, 그러면 매물이 하나도 없는 공연에서 층을 걸 방법이
              사라진다 — 아직 오지 않은 매물을 기다리는 것이 에이전트의 본래 쓰임인데 그 경우에만
              축 하나가 빠지는 셈이었다. `listing.floor`가 INT라 구역과 달리 표기가 갈라질 여지도
              없어서, 열·앞번호와 같은 범위로 통일했다. 없는 층을 적으면 안 잡힐 뿐이다.
              집계는 버리지 않고 "지금 올라온 층" 한 줄로 남긴다 — 강제가 아니라 참고다. */}
          {seatType === 'RESERVED' && <fieldset className="grid min-w-0 gap-2">
            <legend className="mb-1.5 text-sm font-semibold">층 범위</legend>
            <div className="grid min-w-0 grid-cols-2 gap-3">
              <input type="number" min={-10} max={99} inputMode="numeric" aria-label="층 하한" placeholder="하한" className={inputClass}
                aria-describedby="floor-hint" value={minFloor} onChange={(event) => setMinFloor(event.target.value)} />
              <input type="number" min={-10} max={99} inputMode="numeric" aria-label="층 상한" placeholder="상한" className={inputClass}
                aria-describedby="floor-hint" value={maxFloor} onChange={(event) => setMaxFloor(event.target.value)} />
            </div>
            <p id="floor-hint" className="text-xs text-ink-secondary">
              한쪽만 적어도 되고, 비우면 가리지 않아요.
              {seatOptionsLoaded && (floorOptions.length > 0
                ? ` 지금 올라온 매물은 ${floorOptions.join('·')}층이에요.`
                : ' 아직 올라온 매물이 없어요 — 원하는 층을 적어 두면 그 층 매물이 올라올 때 잡습니다.')}
            </p>
            {inlineError('minFloor', 'maxFloor')}
          </fieldset>}
          {zoneOptions.length > 0 && <fieldset className="grid min-w-0 gap-2">
            <legend className="mb-1.5 text-sm font-semibold">구역</legend>
            <ChoiceChips multiple label="구역" options={zoneOptions.map((zone) => [zone, zone] as const)}
              value={pickedZones} onToggle={(next) => setPickedZones((current) => toggle(current, next))} />
            <p className="text-xs text-ink-secondary">지금 올라온 매물에 있는 구역이에요. 티켓에 다르게 적힌 자리는 잡히지 않아요.</p>
            {inlineError('zones')}
          </fieldset>}
          {zoneFreeInput && <fieldset className="grid min-w-0 gap-2">
            <legend className="mb-1.5 text-sm font-semibold">구역</legend>
            {/* 기준을 **티켓**으로 잡는다. 이 칸은 매물이 하나도 없을 때만 열리므로 "판매자가 적은
                그대로"라고 하면 구매자에게 **아직 존재하지도 않는 사람**을 기준으로 적으라는 말이
                된다. 티켓은 양쪽이 지금 손에 들고 있는 유일한 공통 기준이고, 판매 등록도 같은 말로
                안내한다(`티켓에 적힌 구역 이름만`) — 두 화면이 같은 것을 가리켜야 표기가 수렴한다.
                예시가 `A구역`이 아니라 `A`인 이유도 같다. 티켓에 그렇게 적혀 있다.
                글자 수·개수 한계는 평소 적지 않고 어길 때만 아래 문구와 칩 경고로 말한다 — 대부분은
                닿지 않는 규칙이 안내를 길게 만들어 정작 할 말이 묻혔다(판매 등록과 같다). */}
            <p className="text-xs text-ink-secondary">티켓에 적힌 구역 이름만 적어 주세요. 여러 개는 쉼표로 나눠요.</p>
            <input type="text" className={`${inputClass} ${zoneTooMany || zoneTooLong ? 'border-orange' : ''}`}
              aria-label="구역 직접 입력" aria-describedby="zone-hint" aria-invalid={zoneTooMany || zoneTooLong || undefined}
              maxLength={ZONE_MAX_COUNT * (ZONE_MAX_LENGTH + 2)}
              placeholder="예: A, B, 플로어…" value={zoneText} onChange={(event) => setZoneText(event.target.value)} />
            {/* 적은 그대로가 아니라 **파싱한 값**이 조건이 된다. 무엇이 나가는지 보이지 않으면
                `A,,B`를 적은 사람이 빈 조각까지 갔다고 생각한다. 칩을 누르면 그 값만 빠지고
                입력칸도 같이 다시 쓰인다 — 파싱이 멱등이라 왕복해도 값이 흔들리지 않는다.
                양식을 어긴 값은 그 칩만 경고색이다 — 열 개를 적어 놓고 어느 것이 긴지 세게 하지 않는다. */}
            {typedZones.length > 0 && <div className="flex flex-wrap gap-2" aria-label="적은 구역">
              {typedZones.map((zone) => <button key={zone} type="button"
                className={zone.length > ZONE_MAX_LENGTH
                  ? 'inline-flex min-h-11 items-center gap-1 rounded-pill border border-orange bg-orange-soft px-4 text-sm font-bold text-ink'
                  : chipClass(true)}
                onClick={() => setZoneText(typedZones.filter((kept) => kept !== zone).join(', '))}>
                <span className="max-w-[12rem] truncate">{zone}</span>
                <span aria-hidden="true">×</span><span className="sr-only">지우기</span>
              </button>)}
            </div>}
            {zoneUnitHints.map(([zone, suggestion]) => <p key={zone} role="status" className="flex flex-wrap items-center gap-2 text-sm text-ink">
              ‘{suggestion}’로 적을까요?
              <button type="button" className="font-bold text-brand-green underline"
                onClick={() => setZoneText(parseZones(typedZones.map((kept) => kept === zone ? suggestion : kept).join(', ')).join(', '))}>이걸로 바꾸기</button>
            </p>)}
            <p id="zone-hint" className={`text-xs ${zoneTooMany || zoneTooLong ? 'font-bold text-orange' : 'text-ink-secondary'}`}>{zoneMessage}</p>
            {inlineError('zones')}
          </fieldset>}
          {/* 열은 지정석에만 있다(ERD §3.6). 범위가 `row_no_num`과 비교되므로 숫자로 적힌 열만
              걸린다 — 조건을 켜면 `가열`·`A열` 매물은 후보에서 빠지고, 그건 사용자가 모르면
              사고로 읽히는 동작이라 값을 적은 순간 강조한다(`AP-MATCH-005`). */}
          {seatType === 'RESERVED' && <fieldset className="grid min-w-0 gap-2">
            <legend className="mb-1.5 text-sm font-semibold">열 범위</legend>
            <div className="grid min-w-0 grid-cols-2 gap-3">
              <input type="number" min={1} inputMode="numeric" aria-label="열 하한" placeholder="하한" className={inputClass}
                aria-describedby="row-hint" value={minRowNo} onChange={(event) => setMinRowNo(event.target.value)} />
              <input type="number" min={1} inputMode="numeric" aria-label="열 상한" placeholder="상한" className={inputClass}
                aria-describedby="row-hint" value={maxRowNo} onChange={(event) => setMaxRowNo(event.target.value)} />
            </div>
            <p id="row-hint" className={`text-xs ${minRowNo || maxRowNo ? 'text-ink' : 'text-ink-secondary'}`}>
              한쪽만 적어도 되고, 비우면 가리지 않아요.
              {(minRowNo || maxRowNo) && <> <b>숫자로 적힌 열만 잡혀요 — '가열'·'A열'처럼 적은 매물은 빠집니다.</b></>}
            </p>
            {inlineError('minRowNo', 'maxRowNo')}
          </fieldset>}
          {/* 앞번호는 좌석 형태를 골랐을 때만 보낼 수 있다(`FRONT_NUMBER_REQUIRES_SEAT_TYPE`). */}
          {seatType !== '' && <fieldset className="grid min-w-0 gap-2">
            <legend className="mb-1.5 text-sm font-semibold">앞번호 범위</legend>
            <div className="grid min-w-0 grid-cols-2 gap-3">
              <input type="number" min={1} inputMode="numeric" aria-label="앞번호 하한" placeholder="하한" className={inputClass}
                value={minFrontNumber} onChange={(event) => setMinFrontNumber(event.target.value)} />
              <input type="number" min={1} inputMode="numeric" aria-label="앞번호 상한" placeholder="상한" className={inputClass}
                value={maxFrontNumber} onChange={(event) => setMaxFrontNumber(event.target.value)} />
            </div>
            <p className="text-xs text-ink-secondary">{seatType === 'RESERVED' ? '좌석번호' : '입장번호'}가 모두 이 범위 안인 매물만 봐요. 한쪽만 적어도 되고, 비우면 가리지 않아요.</p>
            {inlineError('minFrontNumber', 'maxFrontNumber')}
          </fieldset>}
          <fieldset className="grid min-w-0 gap-2">
            <legend className="mb-1.5 text-sm font-semibold">전달 방식</legend>
            <ChoiceChips multiple label="전달 방식" options={deliveryOptions} value={deliveryMethods}
              onToggle={(next) => setDeliveryMethods((current) => toggle(current, next))} />
            {inlineError('deliveryMethods')}
          </fieldset>
          <fieldset className="grid min-w-0 gap-2">
            <legend className="mb-1.5 text-sm font-semibold">판매자 최소 평점</legend>
            <ChoiceChips label="판매자 최소 평점" options={scoreOptions} value={minScore} onToggle={setMinScore} />
            {inlineError('minSellerReviewScore')}
          </fieldset>
        </div>}
      </div>
      <fieldset className="grid min-w-0 gap-2">
        <legend className="mb-2 text-sm font-semibold">만료 시각</legend>
        <ChoiceChips label="만료 시각" options={waitOptions} value={waitMinutes} onToggle={pickWait} />
        {/* 날짜·시각은 판매 등록의 회차 일시와 같은 바텀시트다(`PickerField` + `DatePicker`·`TimePicker`).
            달력은 오늘부터 상한 날짜까지만 누를 수 있고, 시각의 상한은 아래 한 줄과 인라인 오류가 말한다. */}
        {waitMinutes === CUSTOM && <div className="grid min-w-0 grid-cols-2 gap-3">
          <div className="grid min-w-0 gap-2 text-sm font-bold text-ink">날짜
            <PickerField label="만료 날짜" title="만료 날짜 고르기" text={customDate ? dateLabel(customDate) : ''} placeholder="날짜 선택" invalid={Boolean(expiryError)}>
              {(close) => <DatePicker value={customDate} min={seoulInput(new Date(renderNow).toISOString()).slice(0, 10)}
                max={seoulInput(new Date(expiryLimit).toISOString()).slice(0, 10)} onPick={(next) => { joinCustom(next, customTime); close() }} />}
            </PickerField>
          </div>
          <div className="grid min-w-0 gap-2 text-sm font-bold text-ink">시각
            <PickerField label="만료 시각 선택" title="만료 시각 고르기" text={customTime} placeholder="시각 선택" invalid={Boolean(expiryError)}>
              {(close) => <TimePicker value={customTime} onPick={(next) => joinCustom(customDate, next)} onDone={close} />}
            </PickerField>
          </div>
        </div>}
        {waitMinutes === CUSTOM && <p className="text-xs text-ink-secondary">
          {expiryLimitReason === 'FINAL_SESSION'
            ? `공연 마지막 회차가 시작하는 ${recordAt(expiryLimit)}까지 고를 수 있어요.`
            : `지금부터 24시간 안, ${recordAt(expiryLimit)}까지 고를 수 있어요.`}
        </p>}
        {Number.isFinite(expiryPreview) && !expiryError && <p className="text-sm text-ink-secondary">{recordAt(expiryPreview)}에 만료</p>}
        {expiryError && <p role="alert" className="text-sm text-red-800">{expiryError}</p>}
      </fieldset>
      {/* 칸 옆에 그리지 못한 거절은 버튼 바로 위에 둔다. 폼 맨 위에 그리면 버튼을 누른 사람 눈에 닿지 않는다. */}
      {/* 공연당 하나(`AP-REG-010`)는 고칠 칸이 없다. 고칠 곳은 목록의 진행 중 탭이라 그리로 보낸다. */}
      {limitError
        ? <div role="alert" className="rounded-md border border-orange-soft bg-surface p-5 text-sm text-ink">
            <p className="font-bold">{ONE_PER_PERFORMANCE_MESSAGE}</p>
            <Link to="/agents" className={`${buttonClass('secondary')} mt-3`}>진행 중 자동구매 보기</Link>
          </div>
        : error !== null && !cardError && <><ErrorState error={error} /><FieldErrors error={unplaced} /></>}
      <Button type="submit" disabled={saving} className="w-full">{saving ? '등록 중…' : '자동구매 등록하기'}</Button>
    </form>}
    {pristine.current !== null && formSnapshot !== pristine.current && <UnsavedChangesGuard saved={saved} />}
  </div>
}
