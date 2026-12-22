import { catalogApi, type SearchChip, type SearchFilters, type SearchRefinement } from '../../api/catalog'
import { GENRE_PRIORITY } from '../../api/usePerformanceGenres'
import type { ListingSearchItem } from '../../api/useListingSearch'
import { floorLabel } from '../common/floorLabel'

/** 화면에 쌓이는 한 턴. 사람이 말한 것과 봇이 답한 것을 같은 배열에 둔다. */
export type Turn =
  | { role: 'user'; text: string }
  | {
      role: 'bot'
      total: number
      items: ListingSearchItem[]
      chips: SearchChip[]
      refinements: SearchRefinement[]
      /** 봇이 하는 말. 건수와 안내가 한 문단으로 이어져 있다. */
      message: string
      /**
       * 문장을 조건으로 바꾸지 못하고 원문 전체를 검색어로만 조회한 턴인가(SRCH-BOT-018).
       *
       * <p>0건의 뜻이 여기서 갈린다. 조건이 있는데 매물이 없는 것과, 애초에 조건을 만들지
       * 못한 것은 사용자가 할 다음 행동이 다르다 — 앞은 자동구매, 뒤는 다시 말하기다.
       */
      fallback: boolean
      /**
       * 0건 턴에서 검색어가 가리키는 공연이 하나로 정해지면 그 공연. 자동구매 등록으로 넘길 때
       * 쓴다(`agentLink`). 챗봇 조건에는 공연 id가 없으므로(`SRCH-FLT-001`) 검색어를 공연명으로
       * 한 번 더 찾아 정확히 한 건일 때만 채운다. 옛 저장본에는 없을 수 있다.
       */
      performanceId?: number | null
      /** 이 턴을 만든 조건. 지난 0건 턴의 자동구매 링크가 지금 조건이 아니라 그때 조건을 넘기게 한다. */
      filters?: SearchFilters
    }

/** 한 번에 보여줄 개수. 이보다 많으면 좁히기를 권한다(SRCH-BOT-020). */
export const PAGE = 20

/**
 * 매물에 공연 정보를 붙인다. 매물 카드가 공연 제목·포스터를 쓰기 때문이다.
 * 공연을 못 찾은 매물은 버린다 — 제목 없는 카드를 그리는 것보다 낫다.
 */
async function withPerformances(items: { performanceId: number }[], signal?: AbortSignal) {
  const ids = [...new Set(items.map((item) => item.performanceId))]
  const performances = await Promise.all(ids.map((id) => catalogApi.performance(id, signal)))
  const byId = new Map(performances.map((performance) => [performance.id, performance]))
  return items.flatMap((item) => {
    const performance = byId.get(item.performanceId)
    return performance ? [{ ...item, performance } as ListingSearchItem] : []
  })
}

/**
 * 받침에 따라 은/는을 고른다. `'10만원'는`처럼 나오면 사람이 쓴 말로 읽히지 않는다.
 * 한글 음절은 (코드 - 0xAC00) % 28 이 0이 아니면 받침이 있다.
 */
function topic(word: string) {
  const last = word.trim().at(-1) ?? ''
  const code = last.charCodeAt(0)
  const hangul = code >= 0xac00 && code <= 0xd7a3
  // 숫자로 끝나면 읽는 소리로 가른다. 0·1·3·6·7·8은 받침이 있다(영·일·삼·육·칠·팔).
  const digitHasFinal = '01368'.includes(last) || last === '7'
  const hasFinal = hangul ? (code - 0xac00) % 28 !== 0 : /[0-9]/.test(last) ? digitHasFinal : false
  return hasFinal ? '은' : '는'
}

/**
 * 받침에 따라 로/으로를 고른다. 은/는과 규칙이 하나 다르다 — ㄹ 받침은 `으로`가 아니라
 * `로`다(`서울로`). 종성 ㄹ의 인덱스가 8이다.
 */
function by(word: string) {
  const last = word.trim().at(-1) ?? ''
  const code = last.charCodeAt(0)
  if (code < 0xac00 || code > 0xd7a3) return '로'
  const final = (code - 0xac00) % 28
  return final === 0 || final === 8 ? '로' : '으로'
}

/**
 * 봇이 하는 말 한 덩어리. 건수와 안내를 한 문단으로 잇는다 — 안내도 대화의 일부이고,
 * 작은 회색 글씨로 따로 떼면 사용자가 그걸 읽어야 할 말로 보지 않는다.
 */
function say(response: Awaited<ReturnType<typeof catalogApi.searchChat>>, shown: number, conditions: number) {
  const total = response.totalCount
  const lines: string[] = []

  if (response.fallback) lines.push(response.fallback.notice)

  response.unsupportedExpressions.forEach((issue) => {
    const word = issue.expression ?? issue.value ?? ''
    const 은는 = topic(word)
    lines.push(issue.reason === 'PRICE_CEILING'
      ? `'${word}'${은는} 가격으로 걸 수 없어서 싼 순서로 보여드려요.`
      : issue.reason === 'OUT_OF_SCOPE'
        ? `'${word}'${은는} 검색으로 할 수 있는 일이 아니에요.`
        : `'${word}'${은는} 기준을 정할 수 없어서 빼고 찾았어요.`)
  })
  // 무엇을 볼지가 없으면 그 자체가 답이다. `맞는 값이 없어서 조건을 뺐어요`는 시스템이 자기
  // 사정을 말하는 문장이다 — 사용자는 "값"이나 "조건"을 만든 적이 없다.
  // 날짜는 ISO 그대로 내보내지 않는다. `'2026-10-01'을 찾지 못해서`는 사람이 쓴 말이 아니다.
  const dateMiss = response.unresolvedValues.filter((i) => i.filter === 'dateFrom' || i.filter === 'dateTo')
  if (dateMiss.length > 0) {
    const days = dateMiss.map((issue) => day(String(issue.value)))
    lines.push(days.length > 1 && days[0] !== days[1]
      ? `${days[0]}~${days[1]}에는 공연이 없어요.`
      : `${days[0]}에는 공연이 없어요.`)
  }
  response.unresolvedValues
    .filter((issue) => issue.filter !== 'dateFrom' && issue.filter !== 'dateTo')
    .forEach((issue) => {
      // 주제(SRCH-BOT-024): 맞는 공연이 없는 것과 해석을 못 한 것은 다르다. 앞은 없다는 답이고,
      // 뒤는 주제를 빼고 나머지 조건으로 찾은 결과다.
      if (issue.filter === 'themeQuery') {
        lines.push(issue.reason === 'UNAVAILABLE'
          ? `'${issue.value}'${topic(String(issue.value))} 지금 해석하지 못해서 빼고 찾았어요.`
          : `'${issue.value}'에 맞는 공연 매물이 없어요.`)
        return
      }
      lines.push(issue.filter === 'genres' || issue.filter === 'keyword'
        ? `${issue.value} 매물이 없어요.`
        : `'${issue.value}'${topic(String(issue.value))} 찾지 못해서 빼고 찾았어요.`)
    })
  if (response.search.clearedSelections.length > 0) {
    lines.push(`결과가 없어진 조건 ${response.search.clearedSelections.length}개는 자동으로 풀었어요.`)
  }

  // 없다고 말했으면 건수를 덧붙이지 않는다 — 없다는 말을 두 번 하는 셈이다.
  // 검색 밖 요청도 마찬가지다. `검색으로 할 수 있는 일이 아니에요`에 `조건에 맞는 매물이
  // 없어요`를 붙이면 조건을 잘못 걸어 0건이 된 것처럼 읽힌다.
  const alreadySaidEmpty = response.unresolvedValues.some((issue) =>
    ['genres', 'keyword', 'dateFrom', 'dateTo'].includes(issue.filter ?? '')
    || (issue.filter === 'themeQuery' && issue.reason === 'NOT_FOUND'))
    || response.unsupportedExpressions.some((issue) => issue.reason === 'OUT_OF_SCOPE')
  // 조건을 만들지 못한 0건에 `조건에 맞는 매물이 없어요`라고 하면 앞 문장과 모순이다 —
  // 방금 조건 분석에 실패했다고 말해 놓고 조건에 맞는 것이 없다고 하는 셈이고, 사용자는
  // 자기가 조건을 잘못 걸었다고 읽는다. 무엇으로 찾았는지를 말해야 다시 말할 수 있다.
  const searched = response.interpretation.filters.keyword
  if (!(total === 0 && alreadySaidEmpty)) {
    lines.push(total === 0
      ? response.fallback && searched
        ? `'${searched}'${by(searched)} 찾아봤지만 매물이 없어요.`
        : '조건에 맞는 매물이 없어요.'
      : found(total, shown, conditions))
  }
  return lines.join(' ')
}

/**
 * 건수 한 줄. **조건이 하나도 안 걸렸으면 `전체`라고 말한다** — 그 숫자는 검색해서 찾은
 * 것이 아니라 매물 전부이고, 그렇게 말하지 않으면 사용자는 자기 문장이 조건이 된 줄 안다.
 * 조건이 0개가 되는 경로는 둘이다: 첫 턴에 문장에서 뽑을 조건이 없었을 때(`싸게 볼 수 있는
 * 거 추천해줘`), 그리고 칩을 하나씩 다 뺐을 때.
 *
 * 걸린 조건은 전부 칩이 되므로(검색어까지) 칩 개수가 곧 조건 개수다.
 *
 * 숫자에 천단위 구분을 넣는다 — 이 문장만 `2199건`이고 앱의 나머지는 `50,000원`이다.
 */
export function found(total: number, shown: number, conditions: number) {
  const n = total.toLocaleString('ko-KR')
  if (total <= shown) return `${n}건이에요.`
  return conditions === 0 ? `전체 ${n}건 중 ${shown}건이에요.` : `${n}건 중 ${shown}건이에요.`
}

function toFilters(interpretation: Awaited<ReturnType<typeof catalogApi.searchChat>>['interpretation']) {
  const interpreted = interpretation.filters
  // 주제 칩의 라벨만 서버 칩에서 가져온다. 조건은 `performanceIds`다(SRCH-BOT-023).
  const theme = interpretation.chips.find((chip) => chip.filter === 'performanceIds')?.label.replace(/^주제 · /, '')
  return {
    dateFrom: interpreted.dateFrom ?? undefined,
    dateTo: interpreted.dateTo ?? undefined,
    time: interpreted.time ?? undefined,
    seatTypes: interpreted.seatTypes,
    seatGrades: interpreted.seatGrades,
    floors: interpreted.floors,
    zones: interpreted.zones,
    maxFrontNumber: interpreted.maxFrontNumber ?? undefined,
    quantity: interpreted.quantity ?? undefined,
    adjacentOnly: interpreted.adjacentOnly ?? undefined,
    keyword: interpreted.keyword ?? undefined,
    deliveryMethods: interpreted.deliveryMethods,
    genres: interpreted.genres,
    performanceIds: interpreted.performanceIds?.length ? interpreted.performanceIds : undefined,
    maxUnitPrice: interpreted.maxUnitPrice ?? undefined,
    viewerAge: interpreted.viewerAge ?? undefined,
    theme: interpreted.performanceIds?.length ? theme : undefined,
    sort: interpreted.sort ?? undefined,
  } satisfies SearchFilters
}

/**
 * 0건일 때 검색어가 공연 하나를 가리키는가. 매물이 없으니 결과에서 공연을 알 수 없고, 검색어는
 * 공연명과 매물 설명을 함께 대조하므로(`SRCH-FLT-009`) 그 자체로 공연이 아니다. 공연명 검색이
 * 정확히 한 건일 때만 그 공연으로 본다 — 두 건 이상이면 사용자가 고르게 한다. 실패는 삼킨다:
 * 공연을 못 정해도 자동구매 등록으로 가는 길은 남는다.
 */
async function solePerformance(total: number, keyword: string | undefined, fallback: boolean) {
  if (total !== 0 || !keyword || fallback) return null
  try {
    const page = await catalogApi.performances({ q: keyword, limit: 2 })
    return page.items.length === 1 && !page.nextCursor ? page.items[0].id : null
  } catch {
    return null
  }
}

/** 첫 턴 — 문장을 조건으로 바꾸고 결과까지 받는다. */
export async function ask(token: string, query: string, signal?: AbortSignal) {
  const response = await catalogApi.searchChat(token, query, PAGE, signal)
  const filters = toFilters(response.interpretation)
  const [items, performanceId] = await Promise.all([
    withPerformances(response.search.items, signal),
    solePerformance(response.totalCount, filters.keyword, response.fallback !== null),
  ])
  const turn: Turn = {
    role: 'bot',
    total: response.totalCount,
    items,
    // 서버 칩을 그대로 쓰지 않고 조건에서 다시 만든다. 라벨 규칙이 한 곳에만 있어야
    // 첫 턴과 이후 턴의 칩이 갈라지지 않는다 — 날짜가 `9월 15일부터`·`9월 21일까지`
    // 두 개로 쪼개져 나오고 있었다.
    chips: chipsOf(filters),
    refinements: response.refinements,
    message: say(response, items.length, chipsOf(filters).length),
    fallback: response.fallback !== null,
    performanceId,
    filters,
  }
  return { turn, filters }
}

/**
 * 두 번째 턴부터 — 조건이 정해졌으므로 수동 필터와 같은 요청이다(SRCH-BOT-009).
 * 모델을 다시 부르지 않는다. 사용자가 고른 값은 이미 조건이지 해석할 문장이 아니다.
 */
export async function refine(filters: SearchFilters, signal?: AbortSignal): Promise<Turn> {
  // `filter-options`는 정렬·페이지 파라미터를 받지 않는다. 스키마에 없는 필드는 400이라
  // (escrow-order-requirements §1.2) `sort`를 그대로 실어 보내면 두 번째 턴이 통째로
  // 오류가 되고 제안 칩이 아무 일도 하지 않는 것처럼 보인다.
  const { sort: _sort, cursor: _cursor, limit: _limit, ...conditions } = filters
  const [page, options] = await Promise.all([
    catalogApi.search({ ...filters, limit: PAGE }, signal),
    catalogApi.filterOptions(conditions),
  ])
  const total = Number((options as { totalCount?: number }).totalCount ?? page.items.length)
  const [items, performanceId] = await Promise.all([
    withPerformances(page.items, signal),
    solePerformance(total, filters.keyword, false),
  ])
  const chips = chipsOf(filters)
  return {
    role: 'bot',
    total,
    items,
    chips,
    refinements: refinementsOf(options, filters),
    message: total === 0 ? '조건에 맞는 매물이 없어요.' : found(total, items.length, chips.length),
    // 칩·제안에서 온 턴은 이미 조건이다. 해석할 문장이 없으니 대체 경로도 없다.
    fallback: false,
    performanceId,
    filters,
  }
}

/** 자동구매 등록 폼이 받는 전달 방식. 폼이 `SHIPPING`을 걸지 않는 이유와 같다(`ApiAgentCreatePage`). */
const AGENT_DELIVERY = new Set(['PIN', 'ONSITE', 'OTHER'])
const AGENT_MAX_QUANTITY = 20

/**
 * 0건 턴의 `자동구매` 링크. 챗봇 조건 중 등록 폼이 받는 것만 쿼리로 옮긴다 — 매수·좌석 형태·등급·
 * 구역·전달 방식. 공연이 정해지면 `performance=`, 아니면 검색어를 폼의 공연 검색칸에 `q=`로 채운다.
 *
 * 등급·구역은 여기서 거르지 않는다. 그 공연에 무엇이 있는지는 폼이 공연을 정한 뒤에 받는
 * 후보(`seat-grades`·`seat-options`)로만 알 수 있어, 후보에 없는 값을 버리고 알리는 일은 폼이 한다.
 * 날짜·시간대·장르·층·앞번호·연석은 옮기지 않는다 — 폼에 같은 칸이 없거나(날짜·장르), 모양이
 * 다르다(층은 목록이 아니라 범위, 앞번호·연석은 좌석 형태에 매인다).
 *
 * `specified`가 거짓이면 `이 조건으로`라고 말할 수 없다. 공연 없는 조건은 자동구매가 될 수 없다
 * (공연이 필수다) — 화면은 문구를 바꾼다.
 */
export function agentLink(filters: SearchFilters, performanceId?: number | null) {
  const query = new URLSearchParams()
  if (performanceId) query.set('performance', String(performanceId))
  else if (filters.keyword) query.set('q', filters.keyword)
  if (filters.quantity && Number.isInteger(filters.quantity) && filters.quantity >= 1 && filters.quantity <= AGENT_MAX_QUANTITY) {
    query.set('quantity', String(filters.quantity))
  }
  if (filters.seatTypes?.length === 1) query.set('seatType', filters.seatTypes[0])
  filters.seatGrades?.forEach((grade) => query.append('seatGrade', grade))
  filters.zones?.forEach((zone) => query.append('zone', zone))
  filters.deliveryMethods?.filter((method) => AGENT_DELIVERY.has(method)).forEach((method) => query.append('delivery', method))
  const search = query.toString()
  return { to: `/agents/new${search ? `?${search}` : ''}`, specified: Boolean(performanceId) }
}

/** `2026-09-19`를 `9월 19일`로. 칩은 사용자가 읽는 것이므로 ISO를 그대로 쓰지 않는다. */
function day(iso: string) {
  const [, month, date] = iso.split('-')
  return `${Number(month)}월 ${Number(date)}일`
}

/** 조건을 칩으로 되돌린다. 화면에 보이지 않는 조건이 걸리지 않게 하려는 것이다(SRCH-BOT-011). */
export function chipsOf(filters: SearchFilters): SearchChip[] {
  const chips: SearchChip[] = []
  const add = (filter: SearchChip['filter'], value: SearchChip['value'], label: string) =>
    chips.push({ filter, value, label, source: 'slot' })
  if (filters.keyword) add('keyword', filters.keyword, `검색어 · ${filters.keyword}`)
  if (filters.performanceIds?.length) add('performanceIds', filters.performanceIds, `주제 · ${filters.theme ?? '고른 공연'}`)
  filters.genres?.forEach((genre) => add('genres', genre, `장르 ${genre}`))
  // 날짜는 범위 하나이므로 칩도 하나다. `9월 19일부터`·`9월 20일까지`로 쪼개면 "이번 주말"
  // 한 덩어리가 조건 두 개로 보이고, 빼기도 어느 쪽을 눌러야 하는지 알 수 없다.
  if (filters.dateFrom && filters.dateTo) {
    add('dateFrom', filters.dateFrom, filters.dateFrom === filters.dateTo
      ? day(filters.dateFrom)
      : `${day(filters.dateFrom)}~${day(filters.dateTo)}`)
  } else if (filters.dateFrom) {
    add('dateFrom', filters.dateFrom, `${day(filters.dateFrom)}부터`)
  } else if (filters.dateTo) {
    add('dateTo', filters.dateTo, `${day(filters.dateTo)}까지`)
  }
  if (filters.time) add('time', filters.time, { MORNING: '오전', AFTERNOON: '오후', EVENING: '저녁' }[filters.time])
  filters.seatGrades?.forEach((grade) => add('seatGrades', grade, `등급 ${grade}`))
  filters.floors?.forEach((floor) => add('floors', floor, floorLabel(floor)))
  filters.zones?.forEach((zone) => add('zones', zone, `${zone} 구역`))
  if (filters.quantity) add('quantity', filters.quantity, `${filters.quantity}매`)
  if (filters.adjacentOnly) add('adjacentOnly', true, '연석만 보기')
  if (filters.maxUnitPrice) add('maxUnitPrice', filters.maxUnitPrice, `장당 ${filters.maxUnitPrice.toLocaleString('ko-KR')}원 이하`)
  if (filters.viewerAge) add('viewerAge', filters.viewerAge, `만 ${filters.viewerAge}세 관람 가능`)
  return chips
}

/**
 * 필터 옵션 응답에서 좁히기 제안을 뽑는다. **`SearchChatService`가 첫 턴에 쓰는 규칙과 같아야
 * 한다** — 첫 턴은 서버가, 두 번째 턴부터는 여기가 계산하므로 규칙이 갈라지면 같은 화면에서
 * 제안이 달라진다. 실제로 갈라져서, 이미 걸린 `9월 18일`이 제안에 다시 나오고 칩이 다섯 개씩
 * 쌓였다.
 *
 * 규칙 셋. 순서가 곧 우선순위이고(사람이 먼저 정하는 것부터), 이미 조건이 걸린 축은 건너뛰며
 * (집계가 축마다 자기 조건을 제외하고 세므로 그 건수는 현재 결과의 건수가 아니다), 최대 세 개다.
 */
const AXES: { key: string; filter: SearchChip['filter']; constrained: (f: SearchFilters) => boolean }[] = [
  // 날짜와 시간대는 한 축이고 좌석유형과 등급도 한 축이다. 한쪽만 걸려도 다른 쪽 건수를 믿을 수 없다.
  { key: 'dates', filter: 'dateFrom', constrained: (f) => Boolean(f.dateFrom || f.dateTo || f.time) },
  { key: 'timeSlots', filter: 'time', constrained: (f) => Boolean(f.dateFrom || f.dateTo || f.time) },
  // 장르는 날짜·시간대보다 뒤다. 무엇을 볼지는 대개 사용자가 문장에 이미 적고 온다.
  { key: 'genres', filter: 'genres', constrained: (f) => (f.genres ?? []).length > 0 },
  { key: 'seatGrades', filter: 'seatGrades', constrained: (f) => (f.seatGrades ?? []).length > 0 || (f.seatTypes ?? []).length > 0 },
  { key: 'quantities', filter: 'quantity', constrained: (f) => f.quantity != null },
  { key: 'floors', filter: 'floors', constrained: (f) => (f.floors ?? []).length > 0 },
  { key: 'zones', filter: 'zones', constrained: (f) => (f.zones ?? []).length > 0 },
  { key: 'deliveryMethods', filter: 'deliveryMethods', constrained: (f) => (f.deliveryMethods ?? []).length > 0 },
]

const MAX_REFINEMENTS = 3

/**
 * 한 축 안에서 무엇을 대표로 권할지. 백엔드 `SearchChatService.bestFirst`와 같은 규칙이어야
 * 한다 — 첫 턴은 서버가, 두 번째 턴부터는 여기가 계산한다.
 *
 * 장르만 건수로 고르지 않는다 — KOPIS 적재는 `서양음악(클래식)`이 압도적이라, 건수 최대를
 * 뽑으면 어떤 검색이든 장르 제안이 늘 그것이 된다. 마켓 홈의 장르 탭이 같은 이유로 같은
 * 순서를 쓴다(`usePerformanceGenres`).
 *
 * 단 순서만으로 고르면 이번엔 곁가지가 1위가 된다 — `콘서트` 378건의 장르 집계에서 `뮤지컬`은
 * 3건뿐인데(로컬 실측) 순서로는 1위다. 결과의 `GENRE_MIN_SHARE`에 못 미치는 장르는 뒤로 민다.
 */
const GENRE_MIN_SHARE = 0.1

function bestOf(axisKey: string, values: { value: unknown; label: string; count: number }[]) {
  const byCount = (best: typeof values[number], item: typeof values[number]) => (item.count > best.count ? item : best)
  if (axisKey !== 'genres') return values.reduce(byCount)

  const floor = Math.ceil(values.reduce((sum, item) => sum + item.count, 0) * GENRE_MIN_SHARE)
  // 곁가지는 목록 전체 뒤로 — 순서 값의 최대가 GENRE_PRIORITY.length이므로 겹치지 않는다.
  const rank = (item: typeof values[number]) => {
    const index = GENRE_PRIORITY.indexOf(String(item.value))
    const order = index === -1 ? GENRE_PRIORITY.length : index
    return item.count < floor ? GENRE_PRIORITY.length + 1 + order : order
  }
  return values.reduce((best, item) => {
    const d = rank(item) - rank(best)
    return d < 0 || (d === 0 && item.count > best.count) ? item : best
  })
}

export function refinementsOf(options: Record<string, unknown>, applied: SearchFilters): SearchRefinement[] {
  const buckets = (options.options ?? {}) as Record<string, { value: unknown; label: string; count: number }[]>
  const result: SearchRefinement[] = []
  for (const axis of AXES) {
    if (result.length === MAX_REFINEMENTS) break
    const values = buckets[axis.key]
    if (!Array.isArray(values) || values.length < 2 || axis.constrained(applied)) continue
    const top = bestOf(axis.key, values)
    result.push({ filter: axis.filter, value: top.value as SearchRefinement['value'], label: top.label, count: top.count })
  }
  return result
}

/** 고른 값을 조건에 더한다. 같은 항목이면 갈아끼운다. */
export function apply(filters: SearchFilters, refinement: SearchRefinement): SearchFilters {
  const next: Record<string, unknown> = { ...filters }
  // 날짜 제안은 하루를 가리킨다. 범위 양끝을 같이 맞춰야 그 하루만 남는다.
  if (refinement.filter === 'dateFrom') next.dateTo = refinement.value
  const isArrayFilter = Array.isArray(filters[refinement.filter])
    || ['seatTypes', 'seatGrades', 'floors', 'zones', 'deliveryMethods', 'genres'].includes(refinement.filter)
  next[refinement.filter] = isArrayFilter
    ? (Array.isArray(refinement.value) ? refinement.value : [refinement.value])
    : refinement.value
  return next as SearchFilters
}

/**
 * 칩 하나를 뺀다. 배열 조건은 그 칩이 가리키는 값만 뺀다.
 *
 * **칩의 값은 배열일 수 있다.** 서버는 배열 조건의 칩을 `{filter:'seatGrades', value:['VIP']}`
 * 형태로 보낸다(search-api.md §5.7). 스칼라로 가정하고 비교하면 아무것도 빠지지 않아
 * 사용자가 조건을 지운 줄 알고도 그 조건이 계속 걸린다.
 */
export function remove(filters: SearchFilters, chip: SearchChip): SearchFilters {
  const next: Record<string, unknown> = { ...filters }
  // 주제는 공연 몇 개로 굳힌 하나의 조건이다. 칩을 빼면 공연 집합과 라벨을 함께 비운다.
  if (chip.filter === 'performanceIds') return { ...filters, performanceIds: undefined, theme: undefined }
  if (chip.filter === 'dateFrom' || chip.filter === 'dateTo') {
    // 날짜는 범위 하나다. 한쪽만 빼면 "언제부터인지 모르는 조건"이 남는다.
    return { ...filters, dateFrom: undefined, dateTo: undefined }
  }
  const current = next[chip.filter]
  if (Array.isArray(current)) {
    const dropped = new Set((Array.isArray(chip.value) ? chip.value : [chip.value]).map(String))
    const rest = current.filter((value) => !dropped.has(String(value)))
    next[chip.filter] = rest.length > 0 ? rest : undefined
  } else {
    next[chip.filter] = undefined
  }
  return next as SearchFilters
}
