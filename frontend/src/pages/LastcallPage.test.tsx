import { fireEvent, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, useNavigate } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import App from '../App'
import { StoreProvider } from '../data/store'

// 기본 보기가 달력이므로(2026-09-23) 목업 리스트 보기를 보려면 `?view=list`를 준다.
// 목업 경로의 리스트 보기는 여전히 달 전체를 날짜로 묶어 보여준다 — 실데이터 목록 보기와
// 다른 화면이고, 회차 축이 없어 지어낼 근거가 없으므로 그대로 둔다.
function renderPage(path = '/lastcall') {
  return render(<StoreProvider><MemoryRouter initialEntries={[path]}><App /></MemoryRouter></StoreProvider>)
}

describe('LastcallPage', () => {
  // 목업 임박 공연이 2026년 9월 날짜다. 실제 오늘을 쓰면 달이 넘어가는 순간 달력 기본 달과 남은 공연이
  // 바뀌어 테스트가 깨진다(2026-11에 실제로 깨졌다). Date만 고정하고 타이머는 그대로 둔다.
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(new Date('2026-09-01T09:00:00+09:00'))
  })
  afterEach(() => vi.useRealTimers())

  it('keeps the dated lastcall list on the standalone page', () => {
    render(<StoreProvider><MemoryRouter initialEntries={['/']}><App /></MemoryRouter></StoreProvider>)
    // 이름으로 가르지 않는다. 홈 배너도 `임박 공연`이라 부르게 되면서(S15P21B105-200)
    // 접근성 이름이 두 구획에 겹친다 — 같은 것을 가리키니 겹치는 것이 맞다. 여기서
    // 확인할 것은 "날짜별 목록"이 홈에 없다는 것이므로 그 구획의 id로 가른다.
    expect(document.querySelector('#lastcall')).toBeNull()
    expect(screen.getAllByRole('link', { name: '임박 공연 달력' })[0]).toHaveAttribute('href', '/lastcall?view=calendar')
  })

  it('restores the calendar date on direct entry and browser back from a ticket', async () => {
    function Back() { const navigate = useNavigate(); return <button onClick={() => navigate(-1)}>검증 뒤로</button> }
    const user = userEvent.setup()
    render(<StoreProvider><MemoryRouter initialEntries={['/lastcall?view=calendar&date=2026-09-09']}><Back /><App /></MemoryRouter></StoreProvider>)
    const selected = screen.getByRole('region', { name: /9월 9일 \(/ })
    // 매물 하나뿐인 회차는 `티켓 보기`(데스노트·라면에), 여럿인 회차는 `매물 보기`(DAY6)다.
    expect(within(selected).getAllByRole('link', { name: '티켓 보기' })).toHaveLength(2)
    await user.click(within(selected).getAllByRole('link', { name: '티켓 보기' })[0])
    await user.click(screen.getByRole('button', { name: '검증 뒤로' }))
    expect(screen.getByRole('button', { name: '달력 보기' })).toHaveAttribute('aria-pressed', 'true')
    expect(screen.getByRole('region', { name: /9월 9일 \(/ })).toBeInTheDocument()
  })

  it('falls back safely for an impossible date query', () => {
    render(<StoreProvider><MemoryRouter initialEntries={['/lastcall?view=calendar&date=2026-02-31']}><App /></MemoryRouter></StoreProvider>)
    expect(screen.getByText('2026년 9월')).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: /2월 31일 \(/ })).not.toBeInTheDocument()
  })
  it('opens the standalone list page directly', () => {
    renderPage('/lastcall?view=list')
    expect(screen.getByRole('heading', { name: '공연일로 찾는 임박 공연' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '목록 보기' })).toHaveAttribute('aria-pressed', 'true')
    const lastcall = screen.getByRole('region', { name: '공연일로 찾는 임박 공연' })
    expect(within(lastcall).getByText('뮤지컬 웃는 남자')).toBeInTheDocument()
    expect(within(lastcall).getByText('DAY6 2026 WORLD TOUR')).toBeInTheDocument()
    expect(document.title).toBe('공연일로 찾는 임박 공연 · KETIT')
  })

  it('switches to the calendar and filters cards by the selected date', async () => {
    const user = userEvent.setup()
    renderPage()
    await user.click(screen.getByRole('button', { name: '달력 보기' }))
    expect(screen.getByRole('button', { name: '달력 보기' })).toHaveAttribute('aria-pressed', 'true')
    const day = screen.getByRole('button', { name: /9월 5일, 임박 공연 1개, 20:00 DAY6 2026 WORLD TOUR/ })
    // 칸에는 건수만 싣는다. 시간·제목을 9~11px로 욱여넣던 것을 걷어냈고, 그 내용은
    // 여전히 aria-label로 읽히므로 위 질의가 그대로 성립한다.
    expect(within(day).getByText('1개')).toBeInTheDocument()
    expect(within(day).queryByText('DAY6 2026 WORLD TOUR')).not.toBeInTheDocument()
    await user.click(day)
    const selected = screen.getByRole('region', { name: /9월 5일 \(/ })
    expect(within(selected).getByText('DAY6 2026 WORLD TOUR')).toBeInTheDocument()
    expect(within(selected).queryByText('뮤지컬 웃는 남자')).not.toBeInTheDocument()
  })

  it('summarizes multiple listings on September 9', async () => {
    const user = userEvent.setup()
    renderPage()
    await user.click(screen.getByRole('button', { name: '달력 보기' }))
    // 화면의 숫자는 전부 공연(회차) 수다. 9일은 매물 4건이지만 카드는 셋이라 칸도 `3개`이고,
    // 매물 수는 카드 안의 `매물 2건`이 말한다.
    const day = screen.getByRole('button', { name: /9월 9일, 임박 공연 3개, 19:30 뮤지컬 데스노트, 20:00 DAY6 2026 ENCORE 매물 2건, 20:00 연극 라면에 파송송/ })
    expect(within(day).getByText('3개')).toBeInTheDocument()
    await user.click(day)
    const selected = screen.getByRole('region', { name: /9월 9일 \(/ })
    // 매물이 하나뿐인 회차는 그 티켓으로, 여럿인 회차는 공연 상세로 보낸다.
    expect(within(selected).getAllByRole('link', { name: '티켓 보기' })).toHaveLength(2)
    expect(within(selected).getAllByRole('link', { name: '매물 보기' })).toHaveLength(1)
    for (const action of within(selected).getAllByRole('link', { name: /^(티켓|매물) 보기$/ })) {
      expect(action).toHaveClass('min-h-11', 'w-full')
    }
    expect(within(selected).getByText('매물 2건')).toBeInTheDocument()
    // 20:00에는 공연이 둘이라 캐러셀이 실제로 넘어가고, 한 장뿐인 19:30도 같은 캐러셀에
    // 들어간다 — 구간마다 카드 크기가 달라지지 않게 하려는 것이다.
    expect(within(selected).getAllByRole('list').map((list) => list.getAttribute('aria-label')))
      .toEqual(['19:30 시작 공연 1개', '20:00 시작 공연 2개'])
    expect(within(within(selected).getByRole('list', { name: '20:00 시작 공연 2개' })).getAllByRole('listitem')).toHaveLength(2)
  })

  it('같은 시각 구간을 하나로 묶고 시간순으로 세운다', async () => {
    const user = userEvent.setup()
    renderPage()
    await user.click(screen.getByRole('button', { name: '달력 보기' }))
    await user.click(screen.getByRole('button', { name: /9월 9일, 임박 공연 3개/ }))

    const selected = screen.getByRole('region', { name: /9월 9일 \(/ })
    // 시각은 구간 머리글에 한 번만 적힌다. 카드마다 반복하면 같은 값이 여러 번 찍힌다.
    const groups = within(selected).getAllByRole('region')
    expect(groups.map((group) => group.getAttribute('aria-label'))).toEqual(['19:30 시작', '20:00 시작'])
  })

  it('moves between months and offers a search exit for an empty month', () => {
    renderPage('/lastcall?view=list')
    fireEvent.click(screen.getByRole('button', { name: '다음 달' }))
    expect(screen.getByText('2026년 10월')).toBeInTheDocument()
    expect(screen.getByText('이달에는 임박 공연이 없어요')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: '다음 달' }))
    expect(screen.getByText('2026년 11월')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: '다음 달' }))
    expect(screen.getByText('2026년 12월')).toBeInTheDocument()
    expect(within(screen.getByRole('main')).getByRole('link', { name: '티켓 검색' })).toHaveAttribute('href', '/search')
  })

  it('shares the selected month between calendar and list views', async () => {
    const user = userEvent.setup()
    renderPage()
    await user.click(screen.getByRole('button', { name: '달력 보기' }))
    await user.click(screen.getByRole('button', { name: '다음 달' }))
    expect(screen.getByText('2026년 10월')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '목록 보기' }))
    expect(screen.getByText('2026년 10월')).toBeInTheDocument()
    expect(screen.getByText('이달에는 임박 공연이 없어요')).toBeInTheDocument()
  })

  it('uses brand mint for selection and exposes today independently', async () => {
    const user = userEvent.setup()
    renderPage()
    await user.click(screen.getByRole('button', { name: '달력 보기' }))
    const today = screen.getByRole('button', { current: 'date' })
    expect(today).toHaveAttribute('aria-pressed', 'true')
    expect(today).toHaveClass('border-brand-green', 'bg-brand-green-soft')
  })
})
