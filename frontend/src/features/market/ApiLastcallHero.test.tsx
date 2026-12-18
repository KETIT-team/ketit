import { act, render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import * as lastcall from '../../api/lastcall'
import ApiLastcallHero from './ApiLastcallHero'

const item = (sessionId: number, performanceId: number, startsAt: string, title: string) => ({
  performanceId, sessionId, sessionStartsAt: startsAt, title, genre: '연극',
  venueName: '소극장', posterUrl: null, listingCount: 1, dutchListingCount: 0, lowestNormalPrice: 30000,
  lowestUnitPrice: 30000, maxDiscountRate: 0, viewerCount: 0,
})

// `PopularHero`는 무한 순환을 위해 `items`를 세 벌 복제해 슬라이드를 그린다. 그래서 공연
// 하나의 제목이 화면에 세 번 찍히고 `findByText`·`getByText`는 "여러 개를 찾았다"로 터진다.
// 배너에 몇 공연이 들어갔는지는 복제되지 않는 점 표시(공연 하나당 버튼 하나)로 읽고,
// 순서는 첫 복제본의 제목 순서로 읽는다.
const dots = () => screen.getAllByRole('button', { name: /번째 임박 공연 보기$/ })
const titles = () => screen.getAllByRole('heading', { level: 3 }).map((node) => node.textContent)

afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks() })

describe('임박 공연 배너', () => {
  it('상한 없이 오늘부터 조회한다 — to를 보내면 오늘 공연이 없는 날 배너가 빈다', async () => {
    const spy = vi.spyOn(lastcall, 'loadLastcall')
      .mockResolvedValue({ items: [], nextCursor: null, hasNext: false })
    render(<MemoryRouter><ApiLastcallHero /></MemoryRouter>)
    await waitFor(() => expect(spy).toHaveBeenCalled())
    const params = spy.mock.calls[0]![0]
    expect(params.to).toBeUndefined()
    expect(params.from).toMatch(/^\d{4}-\d{2}-\d{2}$/)
  })

  it('오늘 회차가 있으면 배너 첫 장이 오늘이다', async () => {
    // 당일 회차의 임박 표시는 `오늘`이 아니라 `HH:MM:SS` 카운트다운이다(`ddayLabel`).
    // 남은 시간이 값이므로 실행 시각에 따라 달라지고, 오늘 날짜를 그대로 쓰면 이미 지난
    // 회차가 되어(지난 회차는 표시가 없다) 밤에 돌릴 때만 깨진다. 시계를 고정한다.
    vi.useFakeTimers({ shouldAdvanceTime: true })
    vi.setSystemTime(new Date('2026-10-05T02:00:00+09:00'))
    vi.spyOn(lastcall, 'loadLastcall').mockResolvedValue({
      items: [
        item(1, 101, '2026-10-05T14:00:00+09:00', '오늘 공연'),
        item(2, 102, '2026-12-31T19:00:00+09:00', '먼 공연'),
      ],
      nextCursor: null,
      hasNext: false,
    })
    render(<MemoryRouter><ApiLastcallHero /></MemoryRouter>)
    await waitFor(() => expect(dots()).toHaveLength(2))
    expect(titles().slice(0, 2)).toEqual(['오늘 공연', '먼 공연'])
    expect(screen.getAllByText(/^\d{2}:\d{2}:\d{2}$/).length).toBeGreaterThan(0)
  })

  it('같은 공연의 다른 회차는 한 장으로 접는다', async () => {
    // 회차가 2026-10-05·06이다. 실제 오늘이 그 뒤면 지난 회차로 걸러져 배너가 빈다.
    vi.useFakeTimers({ shouldAdvanceTime: true })
    vi.setSystemTime(new Date('2026-10-05T09:00:00+09:00'))
    vi.spyOn(lastcall, 'loadLastcall').mockResolvedValue({
      items: [
        item(1, 101, '2026-10-05T14:00:00+09:00', '공연 A'),
        item(2, 101, '2026-10-05T19:00:00+09:00', '공연 A'),
        item(3, 102, '2026-10-06T14:00:00+09:00', '공연 B'),
      ],
      nextCursor: null,
      hasNext: false,
    })
    render(<MemoryRouter><ApiLastcallHero /></MemoryRouter>)
    // 회차 3행이 공연 2장이다. 접히지 않으면 점이 셋이 된다.
    await waitFor(() => expect(dots()).toHaveLength(2))
    expect([...new Set(titles())]).toEqual(['공연 A', '공연 B'])
  })

  it('공연이 열하나여도 열 장까지만 그린다', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    vi.setSystemTime(new Date('2026-10-01T09:00:00+09:00'))
    vi.spyOn(lastcall, 'loadLastcall').mockResolvedValue({
      items: Array.from({ length: 11 }, (_, index) =>
        item(index + 1, 200 + index, `2026-10-${String(index + 2).padStart(2, '0')}T19:00:00+09:00`, `공연 ${index}`)),
      nextCursor: null,
      hasNext: false,
    })
    render(<MemoryRouter><ApiLastcallHero /></MemoryRouter>)
    await waitFor(() => expect(dots()).toHaveLength(10))
    expect([...new Set(titles())]).not.toContain('공연 10')
  })

  it('공연 열 장을 채우려고 여유를 두고 받는다', async () => {
    const spy = vi.spyOn(lastcall, 'loadLastcall')
      .mockResolvedValue({ items: [], nextCursor: null, hasNext: false })
    render(<MemoryRouter><ApiLastcallHero /></MemoryRouter>)
    await waitFor(() => expect(spy).toHaveBeenCalled())
    expect(spy.mock.calls[0]![0].limit).toBe(16)
    // 못 채우면 적게 그린다 — 장수를 채우려고 2차 요청을 보내면 결함이다.
    expect(spy).toHaveBeenCalledTimes(1)
  })

  describe('다시 그리는 간격', () => {
    // 카운트다운이 없는데 1초마다 배너 전체(카드 30장)를 다시 그리던 결함의 회귀 방지다.
    const intervalDelays = (spy: { mock: { calls: unknown[][] } }) => spy.mock.calls.map((call) => call[1])

    it('오늘 회차가 없으면 1초 타이머를 두지 않고 1분 간격으로만 깬다', async () => {
      vi.useFakeTimers({ shouldAdvanceTime: true })
      vi.setSystemTime(new Date('2026-10-05T02:00:00+09:00'))
      const setIntervalSpy = vi.spyOn(window, 'setInterval')
      vi.spyOn(lastcall, 'loadLastcall').mockResolvedValue({
        items: [
          item(1, 101, '2026-10-06T19:00:00+09:00', '내일 공연'),
          item(2, 102, '2026-10-08T19:00:00+09:00', '모레 이후 공연'),
        ],
        nextCursor: null,
        hasNext: false,
      })
      render(<MemoryRouter><ApiLastcallHero /></MemoryRouter>)
      await waitFor(() => expect(dots()).toHaveLength(2))
      expect(screen.getAllByText('내일').length).toBeGreaterThan(0)
      expect(intervalDelays(setIntervalSpy)).not.toContain(1000)
      expect(intervalDelays(setIntervalSpy)).toContain(60_000)
    })

    it('오늘 회차가 있으면 카드가 몇 장이든 1초 타이머는 하나이고 카운트다운이 초마다 준다', async () => {
      vi.useFakeTimers()
      vi.setSystemTime(new Date('2026-10-05T15:00:00+09:00'))
      const setIntervalSpy = vi.spyOn(window, 'setInterval')
      vi.spyOn(lastcall, 'loadLastcall').mockResolvedValue({
        items: [
          item(1, 101, '2026-10-05T19:00:00+09:00', '저녁 공연'),
          item(2, 102, '2026-10-05T20:00:00+09:00', '밤 공연'),
          item(3, 103, '2026-10-06T19:00:00+09:00', '내일 공연'),
        ],
        nextCursor: null,
        hasNext: false,
      })
      render(<MemoryRouter><ApiLastcallHero /></MemoryRouter>)
      await act(async () => { await vi.advanceTimersByTimeAsync(0) })
      expect(dots()).toHaveLength(3)
      // 세 벌 복제라 카운트다운은 여섯 개가 뜨지만 초 시계는 하나를 나눠 쓴다.
      expect(screen.getAllByText('04:00:00')).toHaveLength(3)
      expect(screen.getAllByText('05:00:00')).toHaveLength(3)
      expect(intervalDelays(setIntervalSpy).filter((delay) => delay === 1000)).toHaveLength(1)

      await act(async () => { await vi.advanceTimersByTimeAsync(1000) })
      expect(screen.getAllByText('03:59:59')).toHaveLength(3)
      expect(screen.getAllByText('04:59:59')).toHaveLength(3)
    })
  })

  describe('회차 시작 시각이 지나면', () => {
    const page = (...items: ReturnType<typeof item>[]) => ({ items, nextCursor: null, hasNext: false })

    it('이미 시작한 회차는 응답에 있어도 그리지 않고, 같은 공연의 다음 회차가 대신한다', async () => {
      // 서버는 지난 회차의 매물을 1분 틱에 내린다. 그 사이의 응답에는 시작한 회차가 섞인다.
      vi.useFakeTimers({ shouldAdvanceTime: true })
      vi.setSystemTime(new Date('2026-10-05T15:00:00+09:00'))
      vi.spyOn(lastcall, 'loadLastcall').mockResolvedValue(page(
        item(1, 101, '2026-10-05T14:59:30+09:00', '공연 A'),
        item(2, 102, '2026-10-05T14:30:00+09:00', '끝난 공연'),
        item(3, 101, '2026-10-05T19:00:00+09:00', '공연 A'),
      ))
      render(<MemoryRouter><ApiLastcallHero /></MemoryRouter>)
      await waitFor(() => expect(dots()).toHaveLength(1))
      expect([...new Set(titles())]).toEqual(['공연 A'])
      // 공연 A의 카드는 19시 회차다 — 14:59:30 회차였다면 카운트다운이 없다.
      expect(screen.getAllByText('04:00:00').length).toBeGreaterThan(0)
    })

    it('보는 중에 시작한 카드는 바로 빠지고, 서버 틱을 기다린 뒤 다시 받아 빈자리를 채운다', async () => {
      vi.useFakeTimers()
      vi.setSystemTime(new Date('2026-10-05T13:59:55+09:00'))
      const spy = vi.spyOn(lastcall, 'loadLastcall')
        .mockResolvedValueOnce(page(
          item(1, 101, '2026-10-05T14:00:00+09:00', '곧 시작'),
          item(2, 102, '2026-10-05T19:00:00+09:00', '저녁 공연'),
        ))
        .mockResolvedValueOnce(page(
          item(2, 102, '2026-10-05T19:00:00+09:00', '저녁 공연'),
          item(3, 103, '2026-10-06T19:00:00+09:00', '새로 채운 공연'),
        ))
      render(<MemoryRouter><ApiLastcallHero /></MemoryRouter>)
      await act(async () => { await vi.advanceTimersByTimeAsync(0) })
      expect(dots()).toHaveLength(2)

      // 14:00:00을 넘기면 다시 받기 전에 먼저 빠진다.
      await act(async () => { await vi.advanceTimersByTimeAsync(6_000) }) // 14:00:01
      expect(dots()).toHaveLength(1)
      expect([...new Set(titles())]).toEqual(['저녁 공연'])
      expect(spy).toHaveBeenCalledTimes(1)

      // 시작 90초 뒤에 한 번 다시 받는다 — 틱(1분)보다 먼저 부르면 같은 회차가 또 온다.
      await act(async () => { await vi.advanceTimersByTimeAsync(88_000) }) // 14:01:29
      expect(spy).toHaveBeenCalledTimes(1)
      await act(async () => { await vi.advanceTimersByTimeAsync(2_000) }) // 14:01:31
      expect(spy).toHaveBeenCalledTimes(2)
      expect(dots()).toHaveLength(2)
      expect([...new Set(titles())]).toEqual(['저녁 공연', '새로 채운 공연'])
    })

    it('다시 받기가 실패해도 그려 둔 배너를 오류로 덮지 않는다', async () => {
      vi.useFakeTimers()
      vi.setSystemTime(new Date('2026-10-05T13:59:55+09:00'))
      vi.spyOn(lastcall, 'loadLastcall')
        .mockResolvedValueOnce(page(
          item(1, 101, '2026-10-05T14:00:00+09:00', '곧 시작'),
          item(2, 102, '2026-10-05T19:00:00+09:00', '저녁 공연'),
        ))
        .mockRejectedValueOnce(new Error('network'))
      render(<MemoryRouter><ApiLastcallHero /></MemoryRouter>)
      await act(async () => { await vi.advanceTimersByTimeAsync(100_000) })
      expect(screen.queryByText('임박 공연을 불러오지 못했어요.')).toBeNull()
      expect([...new Set(titles())]).toEqual(['저녁 공연'])
    })
  })
})
