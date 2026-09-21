import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import App from '../../App'
import { StoreProvider } from '../../data/store'
import {
  addresses,
  initialAgents,
  initialOrders,
  recentlyViewed,
  sellerListings,
  settlementAccount,
  wishlist,
} from '../../data/mockData'

function renderAt(path: string) {
  return render(
    <StoreProvider>
      <MemoryRouter initialEntries={[path]}>
        <App />
      </MemoryRouter>
    </StoreProvider>,
  )
}

describe('MY 홈', () => {
  it('shows the profile contract and account entry points', async () => {
    renderAt('/my')
    expect(await screen.findByText('제이엠')).toBeInTheDocument()
    expect(screen.getByRole('img', { name: '기본 프로필 이미지' })).toBeInTheDocument()
    expect(screen.queryByText('관람객1')).not.toBeInTheDocument() // 받은 리뷰 목록은 /my/reviews 몫이다
    expect(screen.queryByRole('meter', { name: 'Encore Vibe' })).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: '프로필 관리' })).toHaveAttribute('href', '/my/profile')
    for (const to of ['/my/profile', '/my/wishlist', '/my/recent', '/my/reviews', '/my/purchases', '/my/sales', '/my/addresses', '/my/payments', '/my/notifications', '/my/support', '/my/accounts', '/my/points', '/notifications', '/agents']) {
      expect(document.querySelector(`a[href="${to}"]`)).not.toBeNull()
    }
  })

  it('does not invent review or order summary counts', async () => {
    renderAt('/my')
    await screen.findByText('제이엠')
    expect(screen.queryByText(/12개 보기|14개|전체 \d+건/)).not.toBeInTheDocument()
    expect(screen.getByText('보유 포인트: 70,000P')).toBeInTheDocument() // /my/points 잔액과 같은 값
  })
})
describe('관심 티켓 · 최근 본 티켓', () => {
  it('lists every wishlist row with the price its source provides', () => {
    renderAt('/my/wishlist')
    expect(screen.getByRole('heading', { level: 1, name: '관심 티켓' })).toBeInTheDocument()
    expect(screen.getAllByRole('article')).toHaveLength(wishlist.length)
    // 자동인하 줄은 자동인하 현재가, 일반 줄은 티켓가
    expect(screen.getByText('178,000원')).toBeInTheDocument()
    expect(screen.getByText('↓ 다음 174,000원')).toBeInTheDocument()
    expect(screen.getByText('121,000원')).toBeInTheDocument()
  })

  it('removes a row when its heart is toggled off', async () => {
    const user = userEvent.setup()
    renderAt('/my/wishlist')
    await user.click(screen.getByRole('button', { name: 'DAY6 2026 WORLD TOUR 찜 해제' }))
    expect(screen.getAllByRole('article')).toHaveLength(wishlist.length - 1)
    expect(screen.queryByText('DAY6 2026 WORLD TOUR')).not.toBeInTheDocument()
  })

  it('removes and re-adds a ticket from 최근 본 티켓 (하트는 관심목록 소속에서 파생)', async () => {
    const user = userEvent.setup()
    renderAt('/my/recent')
    // `iu`는 찜 목록에 없다 — 최근 본 목록이 찜/미찜 두 상태를 모두 보인다.
    const heart = () => screen.getByRole('button', { name: /^IU THE GOLDEN HOUR 찜/ })
    expect(heart()).toHaveAttribute('aria-pressed', 'false')
    await user.click(heart())
    expect(heart()).toHaveAttribute('aria-pressed', 'true')
    await user.click(heart())
    expect(heart()).toHaveAttribute('aria-pressed', 'false')
  })

  it('shows both heart states on 최근 본 티켓', () => {
    renderAt('/my/recent')
    const hearts = screen.getAllByRole('button', { name: /찜/ })
    const on = hearts.filter((h) => h.getAttribute('aria-pressed') === 'true')
    expect(on.length).toBeGreaterThan(0)
    expect(on.length).toBeLessThan(hearts.length)
  })

  it('empties 최근 본 티켓 when 전체 삭제 is pressed', async () => {
    const user = userEvent.setup()
    renderAt('/my/recent')
    expect(screen.getAllByRole('article')).toHaveLength(recentlyViewed.length)
    await user.click(screen.getByRole('button', { name: '전체 삭제' }))
    expect(screen.queryAllByRole('article')).toHaveLength(0)
    expect(screen.getByText('최근 본 티켓이 없어요')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '매물 둘러보기' })).toHaveAttribute('href', '/')
  })
})

describe('구매·판매 내역', () => {
  it('derives the purchase list from orders plus ACTIVE agents', () => {
    renderAt('/my/purchases')
    const active = initialAgents.filter((a) => a.status === 'ACTIVE')
    expect(screen.getAllByRole('article')).toHaveLength(initialOrders.length + active.length)
    // 원시 enum은 화면 글자로 새어나가지 않는다 — 매핑된 한국어 문구만 그린다.
    expect(screen.getByText('양도 대기')).toBeInTheDocument()
    expect(screen.getByText('매칭 대기')).toBeInTheDocument()
    expect(screen.queryByText('PAID')).not.toBeInTheDocument()
    expect(screen.queryByText('ACTIVE')).not.toBeInTheDocument()
    expect(screen.queryByText('거래완료')).not.toBeInTheDocument()
  })

  it('never shows the same performance on two purchase rows', () => {
    renderAt('/my/purchases')
    const posters = screen
      .getAllByRole('article')
      .map((el) => el.querySelector('img')?.getAttribute('src'))
    expect(new Set(posters).size).toBe(posters.length)
  })

  it('filters the purchase list by tab', async () => {
    const user = userEvent.setup()
    renderAt('/my/purchases')
    await user.click(screen.getByRole('button', { name: /종료/ }))
    expect(screen.getByText('이 조건의 구매 내역이 없어요')).toBeInTheDocument()
  })

  it('derives 판매 내역 from sellerListings and shows 완료 0', () => {
    renderAt('/my/sales')
    expect(screen.getAllByRole('article')).toHaveLength(sellerListings.length)
    const sold = screen.getByRole('button', { name: /완료/ })
    expect(within(sold).getByText('0')).toBeInTheDocument()
  })

  it('shows what a normal listing was listed for, and its seat detail', () => {
    renderAt('/my/sales')
    expect(screen.getByText('149,000원')).toBeInTheDocument()
    expect(screen.getByText('R석 1층 12열 21번, 22번 · 연석 보증')).toBeInTheDocument()
  })
})

describe('내 정보 & 설정', () => {
  it('shows editable nickname and read-only contact information', async () => {
    renderAt('/my/profile')
    expect(await screen.findByLabelText('닉네임')).toHaveValue('제이엠')
    expect(screen.getByLabelText('이메일')).toHaveAttribute('readonly')
    expect(screen.getByLabelText('휴대전화')).toHaveValue('등록되지 않음')
  })

  it('lists both addresses with the default badge', () => {
    renderAt('/my/addresses')
    expect(screen.getByText('우리집 (기본 배송지)')).toBeInTheDocument()
    expect(screen.getByText('회사 (실물 티켓 수령)')).toBeInTheDocument()
    expect(screen.getByText('기본')).toBeInTheDocument()
  })

  it('actually edits an address from the 주소록 관리 screen', async () => {
    const user = userEvent.setup()
    renderAt('/my/addresses')
    await user.click(screen.getByRole('button', { name: '회사 (실물 티켓 수령) 수정' }))
    const label = screen.getByDisplayValue('회사 (실물 티켓 수령)')
    await user.clear(label)
    await user.type(label, '사무실')
    await user.click(screen.getByRole('button', { name: '저장' }))
    expect(screen.getByText('사무실')).toBeInTheDocument()
    expect(screen.queryByText('회사 (실물 티켓 수령)')).not.toBeInTheDocument()
  })

  it('refuses to save an address with an empty field', async () => {
    const user = userEvent.setup()
    renderAt('/my/addresses')
    await user.click(screen.getByRole('button', { name: '+ 배송지 추가' }))
    await user.click(screen.getByRole('button', { name: '저장' }))
    expect(screen.getByRole('alert')).toHaveTextContent('모두 입력해주세요')
    expect(screen.getAllByRole('button', { name: /수정$/ })).toHaveLength(addresses.length)
  })

  it('keeps exactly one 기본 배송지 after adding a new default', async () => {
    const user = userEvent.setup()
    renderAt('/my/addresses')
    await user.click(screen.getByRole('button', { name: '+ 배송지 추가' }))
    await user.type(screen.getByPlaceholderText('예: 우리집'), '본가')
    await user.type(screen.getByPlaceholderText(/서울특별시/), '부산광역시 해운대구 1')
    await user.type(screen.getByPlaceholderText(/제이엠/), '제이엠 · 010-1111-2222')
    await user.click(screen.getByRole('checkbox'))
    await user.click(screen.getByRole('button', { name: '저장' }))
    expect(screen.getByText('본가')).toBeInTheDocument()
    expect(screen.getAllByText('기본')).toHaveLength(1)
  })

  it('registers a card and keeps only the masked response fields', async () => {
    const user = userEvent.setup()
    renderAt('/my/payments')
    const before = screen.getAllByRole('listitem').length
    await user.click(screen.getByRole('button', { name: '카드 등록' }))
    await user.type(screen.getByLabelText('카드 별칭'), '자동구매 카드')
    await user.type(screen.getByLabelText('카드번호'), '1234567890124921')
    await user.type(screen.getByLabelText('유효기간 연도'), '29')
    await user.type(screen.getByLabelText('유효기간 월'), '08')
    await user.type(screen.getByLabelText('카드 비밀번호 앞 2자리'), '12')
    await user.type(screen.getByLabelText('생년월일 또는 사업자등록번호'), '960101')
    await user.click(screen.getByRole('button', { name: '새 카드 등록' }))
    expect(screen.getAllByRole('listitem')).toHaveLength(before + 1)
    expect(screen.getByText(/•••• 4921/)).toBeInTheDocument()
    // 카드사는 입력칸이 없다. 제공자가 준 값으로만 표시된다.
    expect(screen.queryByLabelText('카드사 코드')).not.toBeInTheDocument()
    expect(document.body).not.toHaveTextContent('1234567890124921')
    expect(localStorage.getItem('paymentMethods')).toBeNull()
  })

  it('refuses incomplete raw card information before an API request', async () => {
    const user = userEvent.setup()
    renderAt('/my/payments')
    const before = screen.getAllByRole('listitem').length
    await user.click(screen.getByRole('button', { name: '카드 등록' }))
    await user.click(screen.getByRole('button', { name: '새 카드 등록' }))
    expect(screen.getAllByRole('alert').length).toBeGreaterThan(0)
    expect(screen.getAllByRole('listitem')).toHaveLength(before)
  })

  it('edits an alias with the current version and blocks actions for deferred cards', async () => {
    const user = userEvent.setup()
    renderAt('/my/payments')
    const first = screen.getByText('신한 자동결제').closest('li') as HTMLElement
    await user.click(within(first).getByRole('button', { name: '별칭 수정' }))
    const input = within(first).getByLabelText('카드 별칭')
    await user.clear(input)
    await user.type(input, '공연 전용')
    await user.click(within(first).getByRole('button', { name: '별칭 저장' }))
    expect(screen.getByText('공연 전용')).toBeInTheDocument()

    const deferred = screen.getByText('국민 예비').closest('li') as HTMLElement
    expect(within(deferred).getByText('해지 보류')).toBeInTheDocument()
    expect(within(deferred).queryByRole('button', { name: '카드 교체' })).not.toBeInTheDocument()
    expect(within(deferred).getByText(/새 자동구매에는 선택할 수 없습니다/)).toBeInTheDocument()
  })

  it('revokes a card after confirmation and reports the refreshed agent result', async () => {
    const user = userEvent.setup()
    renderAt('/my/payments')
    const first = screen.getByText('신한 자동결제').closest('li') as HTMLElement
    await user.click(within(first).getByRole('button', { name: '카드 해지' }))
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: '카드 해지' }))
    expect(within(first).getByText('해지 완료')).toBeInTheDocument()
    expect(screen.getByRole('status')).toHaveTextContent('연결 자동구매 종료 0건을 다시 조회했습니다')
  })

  it('says why 로그아웃 cannot happen instead of doing nothing', async () => {
    const user = userEvent.setup()
    renderAt('/my')
    await screen.findByText('제이엠')
    await user.click(within(screen.getByRole('main')).getByRole('button', { name: '로그아웃' }))
    expect(screen.getByRole('status')).toHaveTextContent('로그인 세션')
  })

  it('never exposes more than a masked card tail', () => {
    renderAt('/my/payments')
    expect(screen.getByText(/•••• 8098/)).toBeInTheDocument()
    expect(screen.getByText(/•••• 1177/)).toBeInTheDocument()
    expect(screen.getByText(settlementAccount.maskedNumber, { exact: false })).toBeInTheDocument()
    // 7자리 이상 연속 숫자(카드 원문)나 CVC 라벨이 화면 어디에도 없어야 한다.
    const text = document.body.textContent ?? ''
    expect(text).not.toMatch(/\d{7,}/)
    expect(text).not.toMatch(/CVC|CVV/i)
  })

  it('shows the push and SMS notification sections', () => {
    renderAt('/my/notifications')
    expect(screen.getByRole('heading', { name: '푸시 알림' })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'SMS 알림' })).toBeInTheDocument()
  })

  it('shows the support CTA and opens an FAQ answer', async () => {
    const user = userEvent.setup()
    renderAt('/my/support')
    expect(screen.getByRole('link', { name: '1:1 고객센터 상담 시작' })).toBeInTheDocument()
    await user.click(screen.getByText(/자동인하 최저가 도달 후 유지/))
    expect(screen.getByText(/최저가에 도달하면/)).toBeVisible()
  })

  it('shows own public reviews without invented levels or purchase history', async () => {
    renderAt('/my/reviews')
    expect(await screen.findByText('아직 받은 리뷰가 없습니다.')).toBeInTheDocument()
    expect(screen.queryByText('KETIT Lv.42')).not.toBeInTheDocument()
    expect(screen.queryByText(/관람 공연:/)).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: '확정 주문 · 거래 리뷰' })).toBeInTheDocument()
  })
})
