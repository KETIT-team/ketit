import { expect, it } from 'vitest'
import { floorLabel } from './floorLabel'

it('지하는 음수로 저장하지만 티켓에 적힌 대로 읽어 준다', () => {
  expect(floorLabel(-1)).toBe('지하 1층')
  expect(floorLabel('-2')).toBe('지하 2층')
  expect(floorLabel(1)).toBe('1층')
  expect(floorLabel('')).toBe('')
})
