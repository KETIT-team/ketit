import { expect, it } from 'vitest'
import titleWithoutVenue from './performanceTitle'

it('공연장 이름을 되풀이하는 꼬리 대괄호를 뗀다', () => {
  expect(titleWithoutVenue('한뼘사이 [라온아트홀]', '라온아트홀')).toBe('한뼘사이')
})

it('백필 전 행처럼 공연장이 `시설명 (홀명)`이어도 시설명과 맞으면 뗀다', () => {
  expect(titleWithoutVenue('한뼘사이 [라온아트홀]', '라온아트홀 (라온아트홀)')).toBe('한뼘사이')
})

it('괄호 안이 공연장과 다르면 정보이므로 그대로 둔다', () => {
  expect(titleWithoutVenue('한뼘사이 [앵콜]', '라온아트홀')).toBe('한뼘사이 [앵콜]')
  expect(titleWithoutVenue('오페라의 유령 [서울]', '샤롯데씨어터')).toBe('오페라의 유령 [서울]')
  expect(titleWithoutVenue('연극 [라온아트홀 소극장]', '라온아트홀')).toBe('연극 [라온아트홀 소극장]')
})

it('소괄호는 떼지 않는다 — 공연장을 적는 관행은 대괄호 쪽이다', () => {
  expect(titleWithoutVenue('한뼘사이 (라온아트홀)', '라온아트홀')).toBe('한뼘사이 (라온아트홀)')
  expect(titleWithoutVenue('한뼘사이 (2차)', '라온아트홀')).toBe('한뼘사이 (2차)')
})

it('공백 차이만으로 다르다고 보지 않는다', () => {
  expect(titleWithoutVenue('한뼘사이 [라온  아트홀]', '라온 아트홀')).toBe('한뼘사이')
})

it('꼬리가 아닌 괄호는 건드리지 않는다', () => {
  expect(titleWithoutVenue('[라온아트홀] 한뼘사이', '라온아트홀')).toBe('[라온아트홀] 한뼘사이')
})

it('제목이 공연장 이름뿐이면 빈 제목을 만들지 않는다', () => {
  expect(titleWithoutVenue('[라온아트홀]', '라온아트홀')).toBe('[라온아트홀]')
})

it('공연장을 모르면 아무것도 떼지 않는다 — 비교할 대상이 없다', () => {
  expect(titleWithoutVenue('한뼘사이 [라온아트홀]', null)).toBe('한뼘사이 [라온아트홀]')
  expect(titleWithoutVenue('한뼘사이 [라온아트홀]', '')).toBe('한뼘사이 [라온아트홀]')
})
