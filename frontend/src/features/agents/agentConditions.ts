import type { AutomaticPurchase } from '../../api/commerce'
import { sessionAt, sessionShort } from '../common/datetime'
import { floorLabel } from '../common/floorLabel'

const won = (value: number) => `${value.toLocaleString('ko-KR')}원`

/** 앞번호 범위. 한쪽만 건 경우가 흔해서 세 모양을 다 만든다. 안 걸었으면 빈 문자열이다. */
function frontNumber(agent: AutomaticPurchase): string {
  const { minFrontNumber: min, maxFrontNumber: max } = agent
  if (min !== null && max !== null) return `앞번호 ${min}~${max}`
  if (min !== null) return `앞번호 ${min} 이상`
  if (max !== null) return `앞번호 ${max} 이하`
  return ''
}

/** 층 범위. 열과 같은 접미사 꼴이다(`1~3층`). */
export function floorRange(agent: AutomaticPurchase): string {
  const { minFloor: min, maxFloor: max } = agent
  if (min !== null && max !== null) {
    if (min === max) return floorLabel(min)
    return min < 0 ? `${floorLabel(min)}~${floorLabel(max)}` : `${min}~${max}층`
  }
  if (min !== null) return `${floorLabel(min)} 이상`
  if (max !== null) return `${floorLabel(max)} 이하`
  return ''
}

/**
 * 열 범위. 앞번호와 달리 **접미사 꼴**(`3~12열`)이다 — 층을 `1~3층`으로 적는 것과 맞추고,
 * `열 3 이상`처럼 앞에 붙이면 우리말로 읽히지 않는다.
 */
export function rowRange(agent: AutomaticPurchase): string {
  const { minRowNo: min, maxRowNo: max } = agent
  if (min !== null && max !== null) return `${min}~${max}열`
  if (min !== null) return `${min}열 이상`
  if (max !== null) return `${max}열 이하`
  return ''
}

/**
 * 후보가 하나도 없는 공연에서 직접 적은 구역을 조건 배열로 만든다(`AP-REG-009`).
 *
 * 쉼표로 나누고 **앞뒤 공백만** 없앤 뒤 빈 조각과 완전히 같은 중복을 버린다. 가운데 공백·
 * 대소문자·기호는 손대지 않는다 — 판매 등록도 `zone`을 `trim()`만 해서 저장하고 매칭은 정확히
 * 일치라, 여기서 더 다듬으면 판매자가 실제로 저장한 문자열과 어긋나 오히려 안 잡힌다.
 *
 * 쉼표가 들어간 구역명은 이 규칙으로 표현할 수 없다. 그런 표기는 후보가 생긴 뒤 목록에서 고른다.
 */
export function parseZones(text: string): string[] {
  return [...new Set(text.split(',').map((part) => part.trim()).filter(Boolean))]
}

/** 서버가 `ZONE_INVALID`로 막는 것과 같은 한계다. 화면이 먼저 말하면 422를 한 번 덜 받는다. */
export const ZONE_MAX_COUNT = 10
export const ZONE_MAX_LENGTH = 30

const SEAT_TYPE: Record<string, string> = { RESERVED: '지정석', STANDING: '스탠딩' }
/** 등록 화면도 같은 표를 쓴다 — 걸 때와 볼 때의 이름이 다르면 같은 조건으로 읽히지 않는다. */
export const DELIVERY_LABELS: Record<string, string> = {
  PIN: 'PIN', ONSITE: '현장 전달', SHIPPING: '배송', OTHER: '직접 협의',
}
const DELIVERY = DELIVERY_LABELS

/**
 * 회차 조건의 표기. 자동구매 응답은 `sessionId`만 싣기 때문에 일시는 부르는 쪽이 공연 회차 목록에서
 * 찾아 넘긴다. **DB id를 화면에 내지 않는다** — 예전 `회차 #733`은 구매자에게 아무 뜻이 없었다.
 * 일시를 못 찾으면(회차 조회 실패) `지정 회차`로만 적는다.
 */
function sessionText(agent: AutomaticPurchase, startsAt: string | null | undefined, format: (value: string) => string): string {
  if (agent.sessionId === null) return '전체 회차'
  return startsAt ? format(startsAt) : '지정 회차'
}

/**
 * 카드에 싣는 조건 칩. **가격과 매수가 앞의 둘이다** — 색을 쓰지 않고 순서와 굵기로만
 * 강조하므로 이 순서가 곧 우선순위다(설계 §3.3).
 *
 * 고르지 않은 조건은 칩을 만들지 않는다. 카드에서는 "제한 없음"을 아홉 번 적는 것보다
 * 없는 편이 읽힌다 — 전체 목록은 시트가 맡는다.
 */
export function conditionChips(agent: AutomaticPurchase, sessionStartsAt?: string | null): string[] {
  const chips = [`${won(agent.maxUnitPrice)} 이하`, `${agent.quantity}매`]
  chips.push(sessionText(agent, sessionStartsAt, sessionShort))
  if (agent.seatType) chips.push(SEAT_TYPE[agent.seatType] ?? agent.seatType)
  if (agent.seatGrades.length) chips.push(agent.seatGrades.join('·'))
  if (floorRange(agent)) chips.push(floorRange(agent))
  if (agent.zones.length) chips.push(agent.zones.join('·'))
  if (rowRange(agent)) chips.push(rowRange(agent))
  if (frontNumber(agent)) chips.push(frontNumber(agent))
  if (agent.adjacentOnly) chips.push('연석만')
  if (agent.deliveryMethods.length) chips.push(agent.deliveryMethods.map((m) => DELIVERY[m] ?? m).join('·'))
  if (agent.minSellerReviewScore !== null) chips.push(`★${agent.minSellerReviewScore.toFixed(1)} 이상`)
  return chips
}

/**
 * 시트에 싣는 라벨–값. 가격·매수·회차는 항상 보이고, 나머지는 실제로 건 조건만 남긴다.
 * 선택하지 않은 값을 `제한 없음`으로 반복하면 공연·핵심 조건을 확인하기 어려워진다.
 */
export function conditionRows(agent: AutomaticPurchase, sessionStartsAt?: string | null): { label: string; value: string }[] {
  const rows = [
    { label: '장당 상한', value: won(agent.maxUnitPrice) },
    { label: '매수', value: agent.adjacentOnly ? `${agent.quantity}매 · 연석만` : `${agent.quantity}매` },
    { label: '회차', value: sessionText(agent, sessionStartsAt, sessionAt) },
  ]
  if (agent.seatType) rows.push({ label: '좌석 형태', value: SEAT_TYPE[agent.seatType] ?? agent.seatType })
  if (agent.seatGrades.length) rows.push({ label: '좌석 등급', value: agent.seatGrades.join(' · ') })
  if (floorRange(agent)) rows.push({ label: '층', value: floorRange(agent) })
  if (agent.zones.length) rows.push({ label: '구역', value: agent.zones.join(' · ') })
  if (rowRange(agent)) rows.push({ label: '열', value: rowRange(agent) })
  if (frontNumber(agent)) rows.push({ label: '앞번호', value: frontNumber(agent) })
  if (agent.deliveryMethods.length) rows.push({ label: '거래방식', value: agent.deliveryMethods.map((m) => DELIVERY[m] ?? m).join(' · ') })
  if (agent.minSellerReviewScore !== null) rows.push({ label: '판매자 평점', value: `★ ${agent.minSellerReviewScore.toFixed(1)} 이상` })
  return rows
}
