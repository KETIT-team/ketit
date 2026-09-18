import { render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { expect, it } from 'vitest'
import PerformanceCard, { type PerformanceCardData } from './PerformanceCard'

const base: PerformanceCardData = {
  id: 1,
  title: '한뼘사이 [라온아트홀]',
  genre: '연극',
  venueName: '라온아트홀',
  posterUrl: null,
  periodLabel: '3. 19. ~ 9. 30.',
  availableListingCount: 2,
  lowestNormalPrice: 52000,
  dutchListingCount: 0,
}

function renderCard(item: PerformanceCardData) {
  render(<MemoryRouter><PerformanceCard item={item} to="/performances/1" /></MemoryRouter>)
}

it('제목이 공연장을 되풀이하면 제목에서 뗀다 — 공연장은 아래 줄에 이미 있다', () => {
  renderCard(base)

  expect(screen.getByRole('heading', { level: 3 })).toHaveTextContent('한뼘사이')
  expect(screen.getByRole('heading', { level: 3 })).not.toHaveTextContent('라온아트홀')
  expect(screen.getByText('라온아트홀 · 3. 19. ~ 9. 30.')).toBeInTheDocument()
})

it('괄호 안이 공연장과 다르면 제목을 그대로 그린다', () => {
  renderCard({ ...base, title: '한뼘사이 [앵콜]' })

  expect(screen.getByRole('heading', { level: 3 })).toHaveTextContent('한뼘사이 [앵콜]')
})
