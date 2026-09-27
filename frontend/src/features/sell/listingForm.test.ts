import { describe, expect, it } from 'vitest'
import type { Listing, PerformanceSummary } from '../../api'
import { DUTCH_STEP_FALLBACK, SHIPPING_FEE, draftFromListing, dutchSchedule, dutchStepOptions, listingPayload, newListingDraft, payoutPreview, seoulInput, validateListing, sameZoneInList, zoneChoices } from './listingForm'

const show: PerformanceSummary = { id: 1, title: '공연', genre: 'CONCERT', venueName: '공연장', posterUrl: null, startsOn: '2026-09-01', endsOn: '2026-10-01' }
const grades = { faceValueInputRequired: false, grades: [{ name: 'VIP', faceValue: 132000 }] }
const now = Date.parse('2026-09-02T12:00:00+09:00')
const valid = { ...newListingDraft, session: '2026-09-20T19:30', quantity: '2', floor: '1', rowNo: '12', numbers: '5, 7', seatGrade: 'VIP', price: '100000', delivery: ['PIN'] as ['PIN'], adjacent: true }
export const original: Listing = { listingId: 42, sellerId: 1, performanceId: 1, sessionId: 2, sessionStartsAt: '2026-09-20T19:30:00+09:00', type: 'NORMAL', seatType: 'RESERVED', seatGrade: 'VIP', floor: 1, zone: null, rowNo: '12', seatNumbers: [5, 7], entryNo: null, quantity: 2, sellerAttestedAdjacent: true, delivery: ['PIN'], price: 100000, faceValue: 132000, currentUnitPrice: 100000, negotiable: false, description: null, status: 'AVAILABLE', version: 7, createdAt: '2026-09-01T12:00:00+09:00', dutch: null }

describe('listing contract', () => {
  it('submits a one-second interval and previews the floor after four seconds', () => {
    const draft = { ...valid, type: 'DUTCH' as const, startPrice: '100000', floorPrice: '60000', stepAmount: '10000', stepIntervalMin: '1s' }
    expect(validateListing(draft, show, grades, undefined, now)).toEqual({})
    const payload = listingPayload(draft, 1, false, false, undefined, now)
    expect(payload.dutch).toMatchObject({ stepIntervalSec: 1 })
    expect(payload.dutch).not.toHaveProperty('stepIntervalMin')
    expect(dutchSchedule('100000', '60000', '10000', '1s', undefined, now)).toMatchObject({ drops: 4, minutes: 4 / 60 })
    const saved = { ...original, type: 'DUTCH' as const, dutch: { startPrice: 100000, floorPrice: 60000, stepAmount: 10000, stepIntervalMin: 1, stepIntervalSec: 1, startedAt: new Date(now).toISOString() } }
    expect(draftFromListing(saved).stepIntervalMin).toBe('1s')
  })
  it('accepts attested non-consecutive seats and omits catalog face value', () => {
    expect(validateListing(valid, show, grades, undefined, now)).toEqual({})
    const payload = listingPayload(valid, 1, false, true, undefined, now)
    expect(payload).toMatchObject({ seatNumbers: [5, 7], sellerAttestedAdjacent: true, sessionStartsAt: '2026-09-20T19:30:00+09:00' })
    for (const key of ['faceValue', 'entryNo', 'dutch', 'version', 'shippingFee']) expect(payload).not.toHaveProperty(key)
  })
  it.each(['5a,7', '5,,7', '-5,7', '5.5,7', '5,5', '5,'])('rejects corrupt or duplicate seat numbers: %s', (numbers) => {
    expect(validateListing({ ...valid, numbers }, show, grades, undefined, now)).toHaveProperty('numbers')
  })
  /**
   * 구역명의 쉼표는 자동구매 구역 조건의 구분자다(`AP-REG-009`). 쉼표가 든 구역으로 올리면
   * 그 자리는 어떤 구매자도 조건으로 적을 수 없다(`LIST-REG-004`).
   */
  it('rejects a comma in the zone but leaves other notations alone', () => {
    expect(validateListing({ ...valid, zone: 'A,B' }, show, grades, undefined, now).zone).toMatch(/쉼표/)
    expect(validateListing({ ...valid, zone: '가'.repeat(31) }, show, grades, undefined, now).zone).toMatch(/30자/)
    // 표기 체계는 공연장 것이라 좁히지 않는다 — 좁히는 만큼 지목할 수 없는 자리가 늘어난다.
    for (const zone of ['A', '가', '201', '플로어', 'A 구역', 'A-1', '']) {
      expect(validateListing({ ...valid, zone }, show, grades, undefined, now)).not.toHaveProperty('zone')
    }
  })
  it('validates quantities, future dates, period and price units', () => {
    expect(validateListing({ ...valid, quantity: '1.5', session: '2026-08-01T19:30', price: '132001' }, show, grades, undefined, now)).toMatchObject({ quantity: expect.any(String), session: expect.any(String), price: expect.any(String) })
    expect(validateListing({ ...valid, quantity: '21', numbers: Array.from({ length: 21 }, (_, i) => String(i + 1)).join(', ') }, show, grades, undefined, now).quantity).toMatch(/20매/)
    expect(validateListing({ ...valid, session: '2026-10-02T19:30' }, show, grades, undefined, now)).toHaveProperty('session')
    expect(validateListing({ ...valid, price: '133000' }, show, grades, undefined, now)).toHaveProperty('price')
    expect(validateListing({ ...valid, delivery: [] }, show, grades, undefined, now)).toHaveProperty('delivery')
  })
  it('requires manual face value only when catalog parsing failed', () => {
    const manual = { faceValueInputRequired: true, grades: [] }
    expect(validateListing(valid, show, manual, undefined, now)).toHaveProperty('faceValue')
    const draft = { ...valid, faceValue: '132000' }
    expect(validateListing(draft, show, manual, undefined, now)).toEqual({})
    expect(listingPayload(draft, 1, true, false)).toHaveProperty('faceValue', 132000)
  })
  it('converts normal to dutch and standing without forbidden fields', () => {
    const draft = { ...valid, type: 'DUTCH' as const, seatType: 'STANDING' as const, startPrice: '100000', floorPrice: '60000', stepAmount: '501', stepIntervalMin: '1' }
    expect(validateListing(draft, show, grades, original, now)).toEqual({})
    const payload = listingPayload(draft, 1, false, true, original, now)
    expect(payload).toMatchObject({ version: 7, type: 'DUTCH', seatType: 'STANDING', entryNo: [5, 7], sellerAttestedAdjacent: false, dutch: { stepAmount: 501 } })
    for (const key of ['price', 'negotiable', 'floor', 'rowNo', 'seatNumbers', 'performanceId', 'sessionStartsAt']) expect(payload).not.toHaveProperty(key)
  })
  it('sends only changed description for available and non-available listings', () => {
    for (const status of ['AVAILABLE', 'SOLD', 'RESERVED', 'PAYMENT_PENDING', 'SUSPENDED_BY_POLICY'] as const) {
      const item = { ...original, status }
      const draft = { ...draftFromListing(item), description: '변경' }
      expect(listingPayload(draft, 1, false, false, item)).toEqual({ version: 7, description: '변경' })
    }
  })
  it('never includes existing dutch parameters on edit', () => {
    const item = { ...original, type: 'DUTCH' as const, price: null, dutch: { startPrice: 100000, floorPrice: 60000, stepAmount: 1000, stepIntervalMin: 10, startedAt: '2026-09-01T00:00:00+09:00' } }
    const payload = listingPayload({ ...draftFromListing(item), zone: 'B' }, 1, false, false, item)
    expect(payload).toEqual({ version: 7, zone: 'B' })
  })
  it('clears nullable fields explicitly and converts UTC to Korea time', () => {
    const item = { ...original, description: 'old', zone: 'A' }
    expect(listingPayload({ ...draftFromListing(item), description: '', zone: '' }, 1, false, false, item)).toEqual({ version: 7, description: null, zone: null })
    expect(seoulInput('2026-09-20T10:30:00Z')).toBe('2026-09-20T19:30')
  })
})

describe('판매자 정산 예정액', () => {
  it('상품금액 = 단가 x 매수이고 수수료는 없다 (ESCROW-AMT-001)', () => {
    const preview = payoutPreview({ ...valid, price: '100000', quantity: '2' })
    expect(preview).toMatchObject({ unitPrice: 100000, quantity: 2, productAmount: 200000, shippingFee: 0, payout: 200000 })
  })
  it('배송만 허용했을 때만 배송비를 확정한다 (ESCROW-AMT-002)', () => {
    expect(payoutPreview({ ...valid, delivery: ['SHIPPING'] })).toMatchObject({ shippingCertain: true, shippingFee: SHIPPING_FEE })
  })
  it('다른 방법도 허용하면 실제 거래방식이 주문 시점에 정해지므로 배송비를 더하지 않는다 (AP-MATCH-005)', () => {
    const preview = payoutPreview({ ...valid, delivery: ['PIN', 'SHIPPING'], price: '100000', quantity: '1' })
    expect(preview).toMatchObject({ shippingCertain: false, shippingFee: 0, payout: 100000 })
  })
  it('더치는 시작가를 기준으로 계산한다', () => {
    expect(payoutPreview({ ...valid, type: 'DUTCH', price: '', startPrice: '90000', quantity: '2' }).payout).toBe(180000)
  })
  it.each(['', '0', '-1000', 'abc'])('판매가가 아직 유효하지 않으면 0으로 둔다: %s', (price) => {
    expect(payoutPreview({ ...valid, price }).payout).toBe(0)
  })
})

describe('구역 선택지', () => {
  const used = [{ value: 'A', count: 2 }, { value: 'B', count: 1 }]
  it('공식 구역이 있으면 그것만, 없으면 매물에 쓰인 구역을 건수와 함께 준다', () => {
    expect(zoneChoices(['가', '나'], used, '')).toEqual([['가', '가'], ['나', '나']])
    expect(zoneChoices([], used, '')).toEqual([['A', 'A (2개)'], ['B', 'B (1개)']])
    expect(zoneChoices([], [], 'A')).toEqual([])
  })
  it('채워진 값이 목록에 없으면 그 값을 칩으로 덧붙인다 — 숨기면 보이지 않는 값이 제출된다', () => {
    expect(zoneChoices(['가', '나'], used, '다')).toEqual([['가', '가'], ['나', '나'], ['다', '다 · 목록에 없음']])
    expect(zoneChoices(['가', '나'], used, '가')).toHaveLength(2)
  })
})

describe('목록과 표기만 다른 구역', () => {
  const choices = [['A구역', 'A구역'], ['VIP', 'VIP']] as const
  it('공백·대소문자·끝의 구역을 무시하고 목록 값을 돌려준다', () => {
    expect(sameZoneInList('a 구역', choices)).toBe('A구역')
    expect(sameZoneInList('A', choices)).toBe('A구역')
    expect(sameZoneInList('vip', choices)).toBe('VIP')
  })
  it('목록과 똑같거나 목록에 없는 값이면 권하지 않는다', () => {
    expect(sameZoneInList('A구역', choices)).toBeNull()
    expect(sameZoneInList('B', choices)).toBeNull()
    expect(sameZoneInList('', choices)).toBeNull()
  })
})

describe('열 표기', () => {
  it('숫자·영문·완성된 한글 열은 받고, 조합 중에 멈춘 자모는 막는다', () => {
    for (const rowNo of ['12', 'A', '가', 'VIP1']) expect(validateListing({ ...valid, rowNo }, show, grades, undefined, now)).not.toHaveProperty('rowNo')
    for (const rowNo of ['ㄹㄷ', '1ㄱ', 'ㅏ']) expect(validateListing({ ...valid, rowNo }, show, grades, undefined, now).rowNo).toBe('완성된 글자로 적어 주세요.')
  })
})

describe('가격 오류 문구', () => {
  const errorsFor = (patch: Partial<typeof valid>) => validateListing({ ...valid, ...patch }, show, grades, undefined, now)
  it('판매가·시작가·최저가 모두 1,000원 미만은 하한을, 눈금 밖은 단위를 짧게 말한다', () => {
    expect(errorsFor({ price: '1500' }).price).toBe('1,000원 단위로 적어 주세요.')
    expect(errorsFor({ price: '500' }).price).toBe('1,000원 이상으로 적어 주세요.')
    expect(errorsFor({ price: '' }).price).toBe('1,000원 이상으로 적어 주세요.')
    const dutch = errorsFor({ type: 'DUTCH', startPrice: '100500', floorPrice: '900' })
    expect(dutch.startPrice).toBe('1,000원 단위로 적어 주세요.')
    expect(dutch.floorPrice).toBe('1,000원 이상으로 적어 주세요.')
  })
})

describe('dutchStepOptions', () => {
  it('가격을 모르면 고정 넷이다', () => {
    expect(dutchStepOptions('', '', undefined)).toEqual(DUTCH_STEP_FALLBACK)
  })
  it('시작가의 약 1·2·5·10%를 1,000원 단위로 반올림하고 1,000원 아래로 내리지 않는다', () => {
    expect(dutchStepOptions('300000', '', 330000)).toEqual(['3000', '6000', '15000', '30000'])
    expect(dutchStepOptions('120000', '', undefined)).toEqual(['1000', '2000', '6000', '12000'])
    // 2만 원: 200·400·1,000·2,000원 → 1,000원이 겹쳐 둘만 남는다.
    expect(dutchStepOptions('20000', '', undefined)).toEqual(['1000', '2000'])
  })
  it('시작가가 없으면 정가로 계산한다', () => {
    expect(dutchStepOptions('', '', 150000)).toEqual(['2000', '3000', '8000', '15000'])
  })
  it('시작가−최저가보다 큰 폭은 빼고, 다 빠지면 가장 작은 것 하나를 남긴다', () => {
    expect(dutchStepOptions('300000', '290000', undefined)).toEqual(['3000', '6000'])
    expect(dutchStepOptions('300000', '299000', undefined)).toEqual(['3000'])
    // 순서가 틀렸거나 같으면 거르지 않는다 — 그 오류는 최저가 칸이 말한다.
    expect(dutchStepOptions('100000', '120000', undefined)).toEqual(['1000', '2000', '5000', '10000'])
  })
})

describe('dutchSchedule', () => {
  const at = Date.parse('2026-09-20T10:00:00+09:00')
  it('LIST-DUTCH-001처럼 ⌈(시작가−최저가)/하락폭⌉ 단계 × 간격 뒤 최저가에 닿는다', () => {
    expect(dutchSchedule('100000', '60000', '10000', '10', undefined, at)).toMatchObject({ drops: 4, minutes: 40, priceAtSession: null })
    expect(dutchSchedule('120000', '100000', '6000', '60', undefined, at)).toMatchObject({ drops: 4, minutes: 240 })
  })
  it('공연 시작 전에 최저가에 못 닿으면 시작할 때의 가격을 준다', () => {
    // 3시간 25분 뒤 공연: ⌊205/60⌋ = 3단계 → 120,000 − 3×6,000 = 102,000원.
    expect(dutchSchedule('120000', '100000', '6000', '60', '2026-09-20T13:25', at)?.priceAtSession).toBe(102000)
    // 4시간 뒤면 닿는다.
    expect(dutchSchedule('120000', '100000', '6000', '60', '2026-09-20T14:00', at)?.priceAtSession).toBeNull()
  })
  it('값이 모자라거나 최저가가 시작가보다 높으면 그리지 않는다', () => {
    expect(dutchSchedule('', '60000', '10000', '10', undefined, at)).toBeNull()
    expect(dutchSchedule('100000', '120000', '10000', '10', undefined, at)).toBeNull()
  })
})
