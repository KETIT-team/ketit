import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { expect, it, vi } from 'vitest'
import ListingEditor from './ListingEditor'
import { previewListingWorkspace } from './previewListingWorkspace'
import type { SellerEligibility } from './listingWorkspace'

const ready: SellerEligibility = { userId: 1, sellerStatus: 'ACTIVE', sellSuspendedUntil: null, verifiedAccount: true, activeCard: true }

function renderEditor(eligibility: SellerEligibility, onReload = vi.fn()) {
  render(
    <MemoryRouter>
      <ListingEditor
        api={previewListingWorkspace}
        token="token"
        eligibility={eligibility}
        onSaved={vi.fn()}
        onReload={onReload}
      />
    </MemoryRouter>,
  )
  return { onReload }
}

/** 폼이 그려졌는지의 대표 신호. 1단계의 공연 검색창은 조건을 갖춘 사람에게만 보인다. */
const sellForm = () => screen.queryByPlaceholderText(/공연명/)

it('조건을 못 갖추면 판매 폼을 아예 그리지 않는다', () => {
  renderEditor({ ...ready, verifiedAccount: false, activeCard: false })

  expect(sellForm()).not.toBeInTheDocument()
  expect(screen.queryByRole('button', { name: '다음' })).not.toBeInTheDocument()
  // 예전에는 배너·비활성 버튼·하단 문구가 같은 말을 세 번 했다.
  expect(screen.queryByText('판매 조건을 먼저 충족해주세요.')).not.toBeInTheDocument()
})

it('남은 조건 수를 제목에 센다', () => {
  renderEditor({ ...ready, verifiedAccount: false, activeCard: false })

  expect(screen.getByRole('heading', { name: /2가지가 남았어요/ })).toBeInTheDocument()
})

it('끝난 조건도 완료로 함께 보여준다 — 남은 것만 보이면 진행 상황을 알 수 없다', () => {
  renderEditor({ ...ready, activeCard: false })

  expect(screen.getByRole('heading', { name: /1가지가 남았어요/ })).toBeInTheDocument()
  // 완료·필요는 sr-only 조각이라 항목 전체의 텍스트로 확인한다. ✓ 표시가 aria-hidden이라
  // 스크린리더에는 이 글자만 남는다.
  expect(screen.getByText('정산 계좌 인증').closest('li')).toHaveTextContent('완료')
  expect(screen.getByText('결제수단 등록').closest('li')).toHaveTextContent('필요')
})

it('제재 계정이어도 준비가 남았으면 설정 링크를 남긴다 — 제재가 풀린 뒤에도 필요한 일이다', () => {
  renderEditor({ ...ready, activeCard: false, sellerStatus: 'TEMPORARILY_SUSPENDED' })

  expect(screen.getByRole('heading', { name: '지금은 판매할 수 없어요' })).toBeInTheDocument()
  expect(screen.getByRole('link', { name: '결제수단 등록하러 가기' })).toHaveAttribute('href', '/my/payments')
  expect(screen.getByRole('button', { name: '판매 조건 다시 확인' })).toBeInTheDocument()
})

it('판매 조건 다시 확인을 누르면 다시 조회한다', async () => {
  const user = userEvent.setup()
  const { onReload } = renderEditor({ ...ready, activeCard: false })

  await user.click(screen.getByRole('button', { name: '판매 조건 다시 확인' }))

  expect(onReload).toHaveBeenCalledOnce()
})

it('조건을 갖추면 폼이 그려진다', () => {
  renderEditor(ready)

  expect(sellForm()).toBeInTheDocument()
  expect(screen.queryByRole('heading', { name: /남았어요/ })).not.toBeInTheDocument()
})

it('일시 정지면 언제까지인지와 제재 내역으로 가는 길을 준다', () => {
  // 예전 문구는 "제재 상태를 확인해주세요"였지만 확인할 곳으로 가는 링크도, 풀리는 때도 없었다.
  renderEditor({ ...ready, sellerStatus: 'TEMPORARILY_SUSPENDED', sellSuspendedUntil: '2026-12-25T18:00:00+09:00' })

  expect(screen.getByText('12월 25일 오후 06:00까지 판매가 정지됐어요.')).toBeInTheDocument()
  expect(screen.getByRole('link', { name: '제재 내역 보기' })).toHaveAttribute('href', '/my/violations')
})

it('영구 정지면 기한 없이 그렇게 말한다', () => {
  renderEditor({ ...ready, sellerStatus: 'PERMANENTLY_SUSPENDED', sellSuspendedUntil: null })

  expect(screen.getByText('판매가 영구 정지된 계정이에요.')).toBeInTheDocument()
  expect(screen.getByRole('link', { name: '제재 내역 보기' })).toHaveAttribute('href', '/my/violations')
})
