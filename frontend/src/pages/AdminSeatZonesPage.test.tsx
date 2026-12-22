import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import AdminSeatZonesPage from './AdminSeatZonesPage'

afterEach(() => vi.unstubAllGlobals())

const performance = {
  id: 7, title: '로이킴 LIVE TOUR', genre: '대중음악', venueName: 'KSPO DOME', posterUrl: 'https://example.test/poster.jpg',
  startsOn: '2026-10-04', endsOn: '2026-10-05', seatScale: 1000, seatGradeParsed: true, seatGradePrices: {}, sessionCount: 2,
  availableListingCount: 0, lowestNormalPrice: null, dutchListingCount: 0, lowestUnitPrice: null,
}

function stubApi(savedZones: string[] = [], options: {
  read?: () => Response | Promise<Response>
  save?: (zones: string[]) => Response
} = {}) {
  const puts: unknown[] = []
  vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input)
    if (url.includes('/api/performances?')) return new Response(JSON.stringify({ items: [performance], nextCursor: null, hasNext: false }))
    if (url.includes('/seat-zones')) {
      if (init?.method === 'PUT') {
        const body = JSON.parse(String(init.body)) as { zones: string[] }
        puts.push(body)
        return options.save?.(body.zones) ?? new Response(JSON.stringify({ performanceId: 7, zones: body.zones }))
      }
      return options.read?.() ?? new Response(JSON.stringify({ performanceId: 7, zones: savedZones }))
    }
    return new Response(null, { status: 404 })
  }))
  return puts
}

async function open(user: ReturnType<typeof userEvent.setup>) {
  render(<AdminSeatZonesPage />)
  await user.type(screen.getByLabelText('관리할 공연 검색'), '로이킴')
  await user.click(screen.getByRole('button', { name: '검색' }))
  await user.click(await screen.findByRole('button', { name: /로이킴 LIVE TOUR/ }))
}

describe('AdminSeatZonesPage', () => {
  it('구역을 읽는 중이거나 읽지 못했을 때 빈 목록을 저장할 수 없다', async () => {
    let finishRead!: (response: Response) => void
    const pending = new Promise<Response>((resolve) => { finishRead = resolve })
    const read = vi.fn().mockReturnValueOnce(pending)
      .mockResolvedValueOnce(new Response(JSON.stringify({ performanceId: 7, zones: ['A'] })))
    const puts = stubApi([], { read })
    const user = userEvent.setup()
    await open(user)
    expect(screen.getByRole('button', { name: '구역 목록 저장' })).toBeDisabled()

    finishRead(new Response(JSON.stringify({ message: '구역 조회 실패' }), { status: 500 }))
    const retry = await screen.findByRole('button', { name: '다시 시도' })
    expect(screen.getByRole('button', { name: '구역 목록 저장' })).toBeDisabled()
    expect(puts).toEqual([])

    await user.click(retry)
    await waitFor(() => expect(screen.getByLabelText(/구역 목록/)).toHaveValue('A'))
    expect(screen.getByRole('button', { name: '구역 목록 저장' })).toBeEnabled()
  })

  it('422 필드 오류를 보여 주고 고친 초안으로 다시 저장한다', async () => {
    const save = vi.fn().mockReturnValueOnce(new Response(JSON.stringify({
      code: 'VALIDATION_FAILED', message: '입력값 오류',
      fieldErrors: [{ field: 'zones', code: 'SIZE', message: '구역 이름은 30자 이하여야 합니다.' }],
    }), { status: 422 })).mockImplementation((zones: string[]) => new Response(JSON.stringify({ performanceId: 7, zones })))
    const puts = stubApi(['A'], { save })
    const user = userEvent.setup()
    await open(user)
    const textarea = screen.getByLabelText(/구역 목록/)
    await user.clear(textarea)
    await user.type(textarea, 'B')
    await user.click(screen.getByRole('button', { name: '구역 목록 저장' }))
    expect(await screen.findByRole('list', { name: '입력 오류' })).toHaveTextContent('구역 이름은 30자 이하여야 합니다.')
    expect(textarea).toHaveValue('B')

    await user.type(textarea, '구역')
    await user.click(screen.getByRole('button', { name: '구역 목록 저장' }))
    expect(puts).toEqual([{ zones: ['B'] }, { zones: ['B구역'] }])
  })

  it('저장 실패의 다시 시도는 읽어 오기 대신 입력해 둔 값으로 저장한다', async () => {
    const save = vi.fn().mockReturnValueOnce(new Response(null, { status: 500 }))
      .mockImplementation((zones: string[]) => new Response(JSON.stringify({ performanceId: 7, zones })))
    const puts = stubApi(['A'], { save })
    const user = userEvent.setup()
    await open(user)
    const textarea = screen.getByLabelText(/구역 목록/)
    await user.clear(textarea)
    await user.type(textarea, 'B')
    await user.click(screen.getByRole('button', { name: '구역 목록 저장' }))
    await user.click(await screen.findByRole('button', { name: '다시 시도' }))
    expect(puts).toEqual([{ zones: ['B'] }, { zones: ['B'] }])
    expect(textarea).toHaveValue('B')
  })

  it('앱 셸의 main을 쓰고 페이지 제목은 스크린 리더에 제공한다', () => {
    render(<main><AdminSeatZonesPage /></main>)
    expect(screen.getAllByRole('main')).toHaveLength(1)
    expect(screen.getByRole('heading', { level: 1, name: '공연 구역 관리' })).toHaveClass('sr-only')
  })

  it('검색 결과와 고른 공연에 포스터·공연장·기간을 같이 보인다', async () => {
    stubApi()
    const user = userEvent.setup()
    render(<AdminSeatZonesPage />)
    await user.type(screen.getByLabelText('관리할 공연 검색'), '로이킴')
    await user.click(screen.getByRole('button', { name: '검색' }))
    expect(await screen.findByRole('img', { name: '로이킴 LIVE TOUR 포스터' })).toBeInTheDocument()
    expect(screen.getByText('2026-10-04 ~ 2026-10-05')).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: /로이킴 LIVE TOUR/ }))
    expect(await screen.findByRole('heading', { name: '로이킴 LIVE TOUR' })).toBeInTheDocument()
    expect(screen.getByRole('img', { name: '로이킴 LIVE TOUR 포스터' })).toBeInTheDocument()
  })

  it('예시는 단위 없이 적고, ‘구역’을 붙인 줄은 떼기를 권한다', async () => {
    const puts = stubApi(['A구역', 'B', '가구역'])
    const user = userEvent.setup()
    await open(user)
    const textarea = await screen.findByLabelText(/구역 목록/)
    expect(textarea).toHaveAttribute('placeholder', 'A\nB\n플로어')
    await waitFor(() => expect(textarea).toHaveValue('A구역\nB\n가구역'))

    expect(screen.getByText(/‘구역’을 붙인 줄이 2개 있어요/)).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '‘구역’ 떼기' }))
    expect(textarea).toHaveValue('A\nB\n가')
    expect(screen.queryByRole('button', { name: '‘구역’ 떼기' })).not.toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: '구역 목록 저장' }))
    await waitFor(() => expect(puts).toEqual([{ zones: ['A', 'B', '가'] }]))
  })

  it('떼기를 누르지 않으면 적은 그대로 저장한다', async () => {
    const puts = stubApi(['가구역'])
    const user = userEvent.setup()
    await open(user)
    await waitFor(() => expect(screen.getByLabelText(/구역 목록/)).toHaveValue('가구역'))
    await user.click(screen.getByRole('button', { name: '구역 목록 저장' }))
    await waitFor(() => expect(puts).toEqual([{ zones: ['가구역'] }]))
  })
})
