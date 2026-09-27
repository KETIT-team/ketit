import type { Listing, ListingCreateRequest, PerformanceSummary } from '../../api'

export type ListingDraft = {
  session: string; quantity: string; seatType: 'RESERVED' | 'STANDING'; seatGrade: string
  floor: string; zone: string; rowNo: string; numbers: string; adjacent: boolean
  delivery: ListingCreateRequest['delivery']; type: 'NORMAL' | 'DUTCH'; faceValue: string
  price: string; startPrice: string; floorPrice: string; stepAmount: string; stepIntervalMin: string
  description: string
}
export const newListingDraft: ListingDraft = {
  session: '', quantity: '1', seatType: 'RESERVED', seatGrade: '', floor: '', zone: '', rowNo: '', numbers: '', adjacent: false,
  delivery: [], type: 'NORMAL', faceValue: '', price: '', startPrice: '', floorPrice: '', stepAmount: '1000', stepIntervalMin: '10', description: '',
}
export function seoulInput(value: string): string {
  const date = new Date(value)
  return Number.isFinite(date.getTime()) ? new Date(date.getTime() + 9 * 3600000).toISOString().slice(0, 16) : ''
}
export const seoulTimestamp = (value: string) => `${value}:00+09:00`
export function draftFromListing(item: Listing): ListingDraft {
  return { ...newListingDraft, session: seoulInput(item.sessionStartsAt), quantity: String(item.quantity), seatType: item.seatType,
    seatGrade: item.seatGrade, floor: item.floor === null ? '' : String(item.floor), zone: item.zone ?? '', rowNo: item.rowNo ?? '',
    numbers: (item.seatType === 'RESERVED' ? item.seatNumbers : item.entryNo)?.join(', ') ?? '', adjacent: item.sellerAttestedAdjacent,
    delivery: [...item.delivery], type: item.type, faceValue: String(item.faceValue), price: String(item.price ?? ''),
    startPrice: String(item.dutch?.startPrice ?? ''), floorPrice: String(item.dutch?.floorPrice ?? ''),
    stepAmount: String(item.dutch?.stepAmount ?? 1000), stepIntervalMin: item.dutch?.stepIntervalSec != null ? `${item.dutch.stepIntervalSec}s` : String(item.dutch?.stepIntervalMin ?? 10), description: item.description ?? '',
  }
}
/**
 * 자동인하의 최저가가 시작가보다 높을 때의 문구. 즉시 경고와 제출 검증이 같은 문구를 같은 칸(최저가)에
 * 단다 — 예전에는 즉시 경고는 시작가를, 제출 오류는 최저가를 탓해 같은 문제로 빨간 줄이 두 개 떴다.
 */
export const DUTCH_ORDER_MESSAGE = '최저가는 시작가보다 높을 수 없어요.'

/**
 * 구역 선택지. 공식 구역(`PERF-ZONE-001`)이 있으면 그것, 없으면 그 공연 매물에 이미 쓰인 구역이다.
 * 이미 채워진 값(사진 판독·기존 매물)이 목록에 없으면 그 값을 칩 하나로 덧붙인다 — 숨기면 아무 칩도
 * 선택돼 보이지 않는데 값은 그대로 제출된다. 판매자가 그 칩을 다시 눌러 비울 수 있다.
 */
export function zoneChoices(official: readonly string[], used: readonly { value: string; count: number }[], current: string): (readonly [string, string])[] {
  const base = official.length ? official.map((value) => [value, value] as const) : used.map(({ value, count }) => [value, `${value} (${count}개)`] as const)
  const zone = current.trim()
  if (!base.length || !zone || base.some(([value]) => value === zone)) return base
  return [...base, [zone, `${zone} · 목록에 없음`] as const]
}

/**
 * 직접 적은 구역이 목록의 어떤 값과 표기만 다른지 찾는다 — 공백·대소문자·끝의 `구역`을 무시한다.
 * `a 구역`을 적으면 목록의 `A구역`(또는 `A`)을 돌려준다. 같은 자리가 두 표기로 갈라지면 자동구매
 * 구역 조건이 한쪽만 잡으므로(`AP-REG-009`), 직접 입력을 열어 주되 목록 값으로 되돌릴 길을 둔다.
 */
export function sameZoneInList(typed: string, choices: readonly (readonly [string, string])[]): string | null {
  const key = (value: string) => value.replace(/\s+/g, '').replace(/구역$/, '').toLowerCase()
  const target = key(typed)
  if (!target) return null
  const hit = choices.find(([value]) => value !== typed.trim() && key(value) === target)
  return hit ? hit[0] : null
}

/** 조합 중에 멈춘 한글 자모(`ㄹㄷ`). 삼성 키보드는 숫자 칸에도 자음이 들어간다. */
const hangulJamo = /[\u1100-\u11ff\u3131-\u318e]/

export type GradeResult = { faceValueInputRequired: boolean; grades: { name: string; faceValue: number }[] }
const integer = (value: string) => /^-?\d+$/.test(value.trim()) && Number.isSafeInteger(Number(value))
const positive = (value: string) => integer(value) && Number(value) > 0
const priceUnit = (value: string) => positive(value) && Number(value) % 1000 === 0
/**
 * 판매가·시작가·최저가의 눈금 오류(`LIST-PRICE-006`). 칸 이름은 라벨이 이미 말하고, 힌트(`1,000원 단위`)는
 * 오류가 있으면 숨으므로 문장은 고칠 방법만 짧게 적는다. 1,000원이 안 되면(빈 칸 포함) 하한을, 넘으면 눈금을 말한다.
 */
const priceUnitMessage = (value: string) => positive(value) && Number(value) >= 1000 ? '1,000원 단위로 적어 주세요.' : '1,000원 이상으로 적어 주세요.'

export function validateListing(draft: ListingDraft, performance: PerformanceSummary, grades: GradeResult, original?: Listing, now = Date.now()): Record<string, string> {
  const errors: Record<string, string> = {}
  if (draft.description.length > 1000) errors.description = '설명은 1,000자 이하로 입력해주세요.'
  if (original && original.status !== 'AVAILABLE') return errors
  if (!original) {
    const timestamp = Date.parse(seoulTimestamp(draft.session))
    if (!Number.isFinite(timestamp) || seoulInput(seoulTimestamp(draft.session)) !== draft.session || timestamp <= now) errors.session = '미래의 공연 회차를 입력해주세요.'
    else if (draft.session.slice(0, 10) < performance.startsOn || draft.session.slice(0, 10) > performance.endsOn) errors.session = '공연 기간 안의 회차를 입력해주세요.'
  }
  if (!positive(draft.quantity)) errors.quantity = '매수는 1 이상의 정수로 입력해주세요.'
  else if (Number(draft.quantity) > 20) errors.quantity = '한 매물에는 20매까지 등록할 수 있어요.'
  const numbers = draft.numbers.split(',').map((part) => part.trim())
  if (numbers.length !== Number(draft.quantity) || numbers.some((part) => !positive(part))) errors.numbers = '번호 칸을 모두 채워주세요. 각 칸은 양의 정수예요.'
  else if (draft.seatType === 'RESERVED' && new Set(numbers.map(Number)).size !== numbers.length) errors.numbers = '좌석 번호가 중복되었습니다.'
  if (draft.seatType === 'RESERVED') {
    if (!integer(draft.floor)) errors.floor = '층은 정수로 입력해주세요.'
    else if (Number(draft.floor) < -10 || Number(draft.floor) > 99) errors.floor = '층은 -10~99 사이로 입력해주세요.'
    if (!draft.rowNo.trim()) errors.rowNo = '열을 입력해주세요.'
    else if (hangulJamo.test(draft.rowNo)) errors.rowNo = '완성된 글자로 적어 주세요.'
  }
  // 구역명의 쉼표는 자동구매 구역 조건의 구분자다(AP-REG-009). 쉼표가 든 구역으로 올리면
  // 그 자리는 어떤 구매자도 조건으로 적을 수 없어 자동구매에 영영 안 잡힌다(LIST-REG-004).
  if (draft.zone.includes(',')) errors.zone = '구역명에는 쉼표를 쓸 수 없어요. 티켓에 적힌 표기 하나만 적어주세요.'
  else if (draft.zone.trim().length > 30) errors.zone = '구역은 30자까지 입력할 수 있어요.'
  if (!draft.seatGrade.trim() || (!grades.faceValueInputRequired && !grades.grades.some((grade) => grade.name === draft.seatGrade))) errors.seatGrade = '좌석 등급을 선택하거나 입력해주세요.'
  if (!draft.delivery.length) errors.delivery = '전달 방법을 1개 이상 선택해주세요.'
  const faceValue = grades.faceValueInputRequired ? Number(draft.faceValue) : grades.grades.find((grade) => grade.name === draft.seatGrade)?.faceValue ?? 0
  if (grades.faceValueInputRequired && (!positive(draft.faceValue) || Number(draft.faceValue) > 100_000_000)) errors.faceValue = '정가는 1원 이상 1억 원 이하의 정수로 입력해주세요.'
  if (draft.type === 'NORMAL') {
    if (!priceUnit(draft.price)) errors.price = priceUnitMessage(draft.price)
    else if (Number(draft.price) > faceValue) errors.price = '판매가는 정가를 넘을 수 없습니다.'
  } else if (original?.type !== 'DUTCH') {
    if (!priceUnit(draft.startPrice)) errors.startPrice = priceUnitMessage(draft.startPrice)
    else if (Number(draft.startPrice) > faceValue) errors.startPrice = '시작가는 정가를 넘을 수 없습니다.'
    // 시작가가 아직 틀려 있으면 순서는 따지지 않는다. 빈 시작가는 0이라 어떤 최저가든 "시작가보다 높다"가 된다.
    if (!priceUnit(draft.floorPrice)) errors.floorPrice = priceUnitMessage(draft.floorPrice)
    else if (priceUnit(draft.startPrice) && Number(draft.floorPrice) > Number(draft.startPrice)) errors.floorPrice = DUTCH_ORDER_MESSAGE
    if (!positive(draft.stepAmount)) errors.stepAmount = '하락폭은 1원 이상의 정수입니다.'
    if (!positive(draft.stepIntervalMin.replace(/s$/, ''))) errors.stepIntervalMin = '하락 간격은 1 이상의 정수입니다.'
  } else if (original.dutch && original.dutch.startPrice > faceValue) errors.faceValue = '정가를 기존 더치 시작가보다 낮출 수 없습니다.'
  return errors
}

/** 가격을 모를 때의 하락폭 선택지. 가격을 알면 `dutchStepOptions`가 가격에 맞춘다. */
export const DUTCH_STEP_FALLBACK = ['1000', '2000', '5000', '10000']
const DUTCH_STEP_RATES = [0.01, 0.02, 0.05, 0.1]

/**
 * 자동인하 "얼마씩" 선택지. 시작가(없으면 정가)의 약 1%·2%·5%·10%를 1,000원 단위로 반올림한다(최소
 * 1,000원). 고정 네 개(1,000~10,000원)는 30만 원 티켓에는 너무 잘고 2만 원 티켓에는 10,000원이 한 번에
 * 절반이었다. 직접 입력은 두지 않는다(2026-09-26 결정) — 1원씩 내리는 매물이 생긴다.
 *
 * 시작가−최저가보다 큰 폭은 뺀다 — 한 번에 최저가로 떨어져 단계라는 뜻이 없다. 모두 빠지면 가장 작은
 * 것 하나를 남긴다. 서버는 `stepAmount >= 1`만 본다(`LIST-REG-006`, 하락폭에는 1,000원 눈금이 없다).
 */
export function dutchStepOptions(startPrice: string, floorPrice: string, faceValue?: number): string[] {
  const hasStart = positive(startPrice)
  const base = hasStart ? Number(startPrice) : faceValue && faceValue > 0 ? faceValue : 0
  if (!base) return DUTCH_STEP_FALLBACK
  const steps = [...new Set(DUTCH_STEP_RATES.map((rate) => Math.max(1000, Math.round((base * rate) / 1000) * 1000)))]
  const gap = hasStart && positive(floorPrice) ? Number(startPrice) - Number(floorPrice) : 0
  const fit = gap > 0 ? steps.filter((step) => step <= gap) : steps
  return (fit.length ? fit : steps.slice(0, 1)).map(String)
}

export type DutchSchedule = {
  start: number; floor: number; step: number; every: number
  /** 최저가까지 내려가는 횟수. 0이면 시작가와 최저가가 같다. */
  drops: number
  /** 최저가에 닿기까지 걸리는 분. */
  minutes: number
  /** 공연 시작 전에 최저가에 못 닿을 때 시작 시각의 가격. 닿거나 시각을 모르면 null. */
  priceAtSession: number | null
}

/**
 * 자동인하 미리보기의 수치. 수식은 `LIST-DUTCH-001`과 같다 — 가격은 ⌊경과 / 간격⌋ 단계만큼
 * 내려가고 최저가 아래로 가지 않는다. 그래서 최저가에 닿는 것은 ⌈(시작가−최저가) / 하락폭⌉번째
 * 단계이고, 그 시각은 그 단계 수 × 간격 뒤다. 시작 시각은 등록을 누른 때라 `now`로 어림한다.
 */
export function dutchSchedule(startPrice: string, floorPrice: string, stepAmount: string, stepIntervalMin: string, session?: string, now = Date.now()): DutchSchedule | null {
  const start = Number(startPrice), floor = Number(floorPrice), step = Number(stepAmount)
  const every = stepIntervalMin.endsWith('s') ? Number(stepIntervalMin.slice(0, -1)) / 60 : Number(stepIntervalMin)
  if (![start, floor, step, every].every((n) => Number.isFinite(n) && n > 0) || floor > start) return null
  const drops = Math.ceil((start - floor) / step)
  const minutes = drops * every
  const sessionAt = session ? Date.parse(seoulTimestamp(session)) : NaN
  const untilSession = sessionAt - now
  const priceAtSession = Number.isFinite(untilSession) && untilSession > 0 && untilSession < minutes * 60000
    ? Math.max(floor, start - step * Math.floor(untilSession / (every * 60000)))
    : null
  return { start, floor, step, every, drops, minutes, priceAtSession }
}

/** 배송비. ESCROW-AMT-002가 고정한 플랫폼 상수다. */
export const SHIPPING_FEE = 3000

/**
 * 판매자 정산 예정액. 근거는 ESCROW-AMT-001(정산액 = 상품금액 + 배송비, 수수료 0원)이다.
 *
 * 배송비가 조건부인 이유는 실제 거래방식이 주문 시점에 하나로 정해지기 때문이다. 여러
 * 방식을 허용한 매물에서는 AP-MATCH-005의 우선순위(PIN → ONSITE → SHIPPING → OTHER)로
 * 서버가 고르므로, SHIPPING만 허용한 경우에만 3,000원이 확정된다.
 */
export function payoutPreview(draft: ListingDraft): {
  unitPrice: number; quantity: number; productAmount: number
  shippingFee: number; shippingCertain: boolean; payout: number
} {
  const unitPrice = Number(draft.type === 'NORMAL' ? draft.price : draft.startPrice)
  const quantity = Number(draft.quantity)
  const valid = Number.isFinite(unitPrice) && unitPrice > 0 && Number.isSafeInteger(quantity) && quantity > 0
  const productAmount = valid ? unitPrice * quantity : 0
  const shippingCertain = draft.delivery.length === 1 && draft.delivery[0] === 'SHIPPING'
  const shippingFee = shippingCertain ? SHIPPING_FEE : 0
  return { unitPrice: valid ? unitPrice : 0, quantity: valid ? quantity : 0, productAmount, shippingFee, shippingCertain, payout: productAmount + shippingFee }
}

export function listingPayload(d: ListingDraft, performanceId: number, manualFaceValue: boolean, negotiable: boolean, original?: Listing, now = Date.now()): Record<string, unknown> {
  if (original && original.status !== 'AVAILABLE') return { version: original.version, description: d.description.trim() || null }
  const data: Record<string, unknown> = {
    quantity: Number(d.quantity), seatType: d.seatType, seatGrade: d.seatGrade.trim(), zone: d.zone.trim() || null,
    delivery: d.delivery, description: d.description.trim() || null,
    sellerAttestedAdjacent: d.seatType === 'RESERVED' && Number(d.quantity) >= 2 && d.adjacent,
    ...(manualFaceValue ? { faceValue: Number(d.faceValue) } : {}),
    ...(d.seatType === 'RESERVED' ? { floor: Number(d.floor), rowNo: d.rowNo.trim(), seatNumbers: d.numbers.split(',').map(Number) } : { entryNo: d.numbers.split(',').map(Number) }),
  }
  if (d.type === 'NORMAL') Object.assign(data, { price: Number(d.price), negotiable })
  else if (original?.type !== 'DUTCH') data.dutch = {
    startPrice: Number(d.startPrice), floorPrice: Number(d.floorPrice), stepAmount: Number(d.stepAmount),
    ...(d.stepIntervalMin.endsWith('s') ? { stepIntervalSec: Number(d.stepIntervalMin.slice(0, -1)) } : { stepIntervalMin: Number(d.stepIntervalMin) }),
    startedAt: new Date(now + 9 * 3600000).toISOString().replace('Z', '+09:00'),
  }
  if (!original) Object.assign(data, { performanceId, sessionStartsAt: seoulTimestamp(d.session), type: d.type })
  else {
    data.version = original.version
    if (original.type !== d.type) data.type = d.type
    // Preserve PATCH semantics: unchanged fields must not trigger state checks/matching.
    for (const key of Object.keys(data)) {
      if (key !== 'version' && JSON.stringify(data[key]) === JSON.stringify(original[key as keyof Listing])) delete data[key]
    }
    // Seat transitions require the entire new seat-specific field set.
    if (original.seatType !== d.seatType) Object.assign(data, d.seatType === 'RESERVED'
      ? { floor: Number(d.floor), rowNo: d.rowNo.trim(), seatNumbers: d.numbers.split(',').map(Number), sellerAttestedAdjacent: Number(d.quantity) >= 2 && d.adjacent }
      : { entryNo: d.numbers.split(',').map(Number), sellerAttestedAdjacent: false })
  }
  return data
}
