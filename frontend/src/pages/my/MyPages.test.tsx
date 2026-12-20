import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import App from '../../App'
import { StoreProvider } from '../../data/store'
import {
  initialOrders,
  recentlyViewed,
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
    expect(screen.getByRole('region', { name: '내 프로필 요약' })).toBeInTheDocument()
    expect(screen.queryByText('관람객1')).not.toBeInTheDocument() // 받은 리뷰 목록은 /my/reviews 몫이다
    expect(screen.queryByRole('meter', { name: 'Encore Vibe' })).not.toBeInTheDocument()
    expect(screen.getByText('보유 포인트')).toHaveTextContent('70,000P')
    expect(screen.getByRole('link', { name: '프로필 관리' })).toHaveAttribute('href', '/my/profile')
    // `/my/recent`는 빠져 있다 — 최근 본 공연은 찜 화면의 탭으로 옮겼다. 둘 다 "아직 사지
    // 않고 눈여겨본 공연"이라 카드가 같고, 예전에는 찜이 타일·최근 본이 메뉴로 갈려 있었다.
    for (const to of ['/my/profile', '/my/wishlist', '/my/reviews', '/my/purchases', '/my/listings', '/my/payments', '/my/notifications', '/my/support', '/my/accounts', '/my/points', '/notifications']) {
      expect(document.querySelector(`a[href="${to}"]`)).not.toBeNull()
    }
  })

  it('does not invent review or order summary counts', async () => {
    renderAt('/my')
    await screen.findByText('제이엠')
    expect(screen.queryByText(/12개 보기|14개|전체 \d+건/)).not.toBeInTheDocument()
    expect(screen.queryByText('preview@example.com')).not.toBeInTheDocument()
    expect(screen.queryByText(/휴대전화:/)).not.toBeInTheDocument()
    expect(document.body.innerHTML).not.toContain('preview@example.com')
    expect(document.querySelector('a[href="/my/points"]')).not.toBeNull()
  })

  it('shows three transaction shortcuts once and groups the remaining menu', async () => {
    renderAt('/my')
    await screen.findByText('제이엠')

    expect(screen.getByRole('heading', { name: '거래 현황' })).toBeInTheDocument()
    for (const [name, href] of [
      ['구매 관리', '/my/purchases'],
      ['판매 관리', '/my/listings'],
      ['찜한 공연', '/my/wishlist'],
    ]) {
      const links = screen.getAllByRole('link', { name })
      expect(links).toHaveLength(1)
      expect(links[0]).toHaveAttribute('href', href)
    }
    for (const heading of ['결제 · 정산', '프로필 · 계정', '리뷰 · 고객지원']) {
      expect(screen.getByRole('heading', { name: heading })).toBeInTheDocument()
    }
    // `판매 관리`는 타일 이름이므로 그룹 제목으로 다시 쓰지 않는다. 같은 이름이 두 층위에
    // 있으면 나란히 있는 형제가 부모-자식처럼 읽힌다.
    for (const tile of ['구매 관리', '판매 관리', '찜한 공연']) {
      expect(screen.queryByRole('heading', { name: tile })).not.toBeInTheDocument()
    }
    expect(screen.queryByRole('link', { name: '주문 채팅' })).not.toBeInTheDocument()
    expect(screen.queryByRole('link', { name: '알림함' })).not.toBeInTheDocument()
  })

})
describe('찜한 공연 · 최근 본', () => {
  it('lists every wishlist row with the price its source provides', () => {
    renderAt('/my/wishlist')
    expect(screen.getByRole('heading', { level: 1, name: '찜한 공연' })).toBeInTheDocument()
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

  it('removes one 최근 본 티켓 with its × button', async () => {
    const user = userEvent.setup()
    renderAt('/my/recent')
    const removes = screen.getAllByRole('button', { name: /최근 본 목록에서 삭제$/ })
    await user.click(removes[0])
    expect(screen.getAllByRole('article')).toHaveLength(recentlyViewed.length - 1)
  })

  it('empties 최근 본 티켓 when 전체 삭제 is pressed', async () => {
    const user = userEvent.setup()
    renderAt('/my/recent')
    expect(screen.getAllByRole('article')).toHaveLength(recentlyViewed.length)
    await user.click(screen.getByRole('button', { name: '전체 삭제' }))
    // 한 번 더 묻는다(PERF-VIEW-008). 확인 전에는 그대로다.
    const dialog = await screen.findByRole('dialog')
    // 모달이 뒤를 가리므로(aria-hidden) 숨은 요소까지 센다.
    expect(screen.getAllByRole('article', { hidden: true })).toHaveLength(recentlyViewed.length)
    await user.click(within(dialog).getByRole('button', { name: '전체 삭제' }))
    expect(screen.queryAllByRole('article')).toHaveLength(0)
    expect(screen.getByText('최근 본 티켓이 없어요')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '매물 둘러보기' })).toHaveAttribute('href', '/')
  })
})

describe('구매·판매 내역', () => {
  // 자동구매는 하단 탭 `/agents`로 옮겨갔다 — 구매 관리는 주문만 그린다.
  it('derives the purchase list from orders only', () => {
    renderAt('/my/purchases')
    expect(screen.getAllByRole('article')).toHaveLength(initialOrders.length)
    // 원시 enum은 화면 글자로 새어나가지 않는다 — 매핑된 한국어 문구만 그린다.
    expect(screen.getByText('전달 대기')).toBeInTheDocument()
    expect(screen.queryByText('매칭 대기')).not.toBeInTheDocument()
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
    await user.click(screen.getByRole('button', { name: /지난 거래/ }))
    expect(screen.getByText('이 조건의 구매 내역이 없어요')).toBeInTheDocument()
  })

  it('sends the old 판매 내역 path to the merged screen', async () => {
    // `/my/sales`와 `/my/listings`가 같은 목록을 따로 보여주던 것을 하나로 합쳤다.
    // 옛 경로는 링크·북마크가 남아 있어 리다이렉트로 받는다.
    renderAt('/my/sales')
    expect(await screen.findByRole('button', { name: '판매 내역' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '숨긴 매물' })).toBeInTheDocument()
  })
})

describe('내 정보 & 설정', () => {
  it('shows editable nickname and read-only contact information', async () => {
    renderAt('/my/profile')
    expect(await screen.findByLabelText('닉네임')).toHaveValue('제이엠')
    expect(screen.getByLabelText('이메일')).toHaveAttribute('readonly')
    expect(screen.getByLabelText('휴대전화')).toHaveValue('등록되지 않음')
  })

  it('구매 관리가 가격제안 탭을 품는다', async () => {
    const user = userEvent.setup()
    renderAt('/my/purchases')
    await user.click(screen.getByRole('button', { name: '가격제안' }))
    expect(screen.getByRole('link', { name: '내 제안 전체 보기' })).toBeInTheDocument()
  })

  it('옛 /my/offers 링크는 구매 관리의 가격제안 탭으로 간다', () => {
    renderAt('/my/offers')
    expect(screen.getByRole('link', { name: '내 제안 전체 보기' })).toBeInTheDocument()
  })

  it('배송지 관리 화면은 없다 — 배송을 제공하지 않는다', () => {
    renderAt('/my/addresses')
    expect(screen.queryByText(/배송지/)).not.toBeInTheDocument()
  })

  it('registers a card and keeps only the masked response fields', async () => {
    const user = userEvent.setup()
    renderAt('/my/payments')
    const before = screen.getAllByRole('listitem').length
    await user.click(screen.getByRole('button', { name: '카드 등록' }))
    await user.type(screen.getByLabelText('카드 별칭'), '자동구매 카드')
    await user.type(screen.getByLabelText('카드번호'), '1234567890624921')
    // 지난 유효기간은 폼이 거절한다. 이 테스트는 연도를 보지 않으므로 지나지 않을 값을 쓴다.
    await user.type(screen.getByLabelText('유효기간 연도'), '99')
    await user.type(screen.getByLabelText('유효기간 월'), '08')
    await user.type(screen.getByLabelText('카드 비밀번호 앞 2자리'), '12')
    await user.type(screen.getByLabelText('생년월일 또는 사업자등록번호'), '960101')
    await user.click(screen.getByRole('button', { name: '새 카드 등록' }))
    expect(screen.getAllByRole('listitem')).toHaveLength(before + 1)
    expect(screen.getByText(/•••• 4921/)).toBeInTheDocument()
    // 카드사는 입력칸이 없다. 제공자가 준 값으로만 표시된다.
    expect(screen.queryByLabelText('카드사 코드')).not.toBeInTheDocument()
    expect(document.body).not.toHaveTextContent('1234567890624921')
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
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: '로그아웃' }))
    expect(screen.getByRole('status')).toHaveTextContent('로그인 세션')
  })

  it('로그아웃은 확인을 한 번 더 받고, 취소하면 아무것도 하지 않는다', async () => {
    const user = userEvent.setup()
    renderAt('/my')
    await screen.findByText('제이엠')
    await user.click(within(screen.getByRole('main')).getByRole('button', { name: '로그아웃' }))
    expect(screen.getByRole('dialog')).toHaveTextContent('로그아웃할까요?')
    expect(screen.queryByText(/로그인 세션/)).not.toBeInTheDocument()
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: '취소' }))
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(screen.queryByText(/로그인 세션/)).not.toBeInTheDocument()
  })

  it('never exposes more than a masked card tail', () => {
    renderAt('/my/payments')
    expect(screen.getByText(/•••• 8098/)).toBeInTheDocument()
    expect(screen.getByText(/•••• 1177/)).toBeInTheDocument()
    // 7자리 이상 연속 숫자(카드 원문)나 CVC 라벨이 화면 어디에도 없어야 한다.
    const text = document.body.textContent ?? ''
    expect(text).not.toMatch(/\d{7,}/)
    expect(text).not.toMatch(/CVC|CVV/i)
  })

  it('manages the settlement account on its own route, not under the card list', () => {
    renderAt('/my/accounts')
    expect(screen.getByRole('heading', { name: '판매 대금 정산 계좌' })).toBeInTheDocument()
    expect(screen.getByText(settlementAccount.maskedNumber, { exact: false })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '정산 계좌 교체' })).toBeInTheDocument()
  })

  it('keeps the settlement account out of the card list', () => {
    renderAt('/my/payments')
    expect(screen.queryByRole('heading', { name: '판매 대금 정산 계좌' })).not.toBeInTheDocument()
    expect(screen.queryByText(settlementAccount.maskedNumber, { exact: false })).not.toBeInTheDocument()
  })

  it('shows the push and SMS notification sections', () => {
    renderAt('/my/notifications')
    expect(screen.getByRole('heading', { name: '푸시 알림' })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'SMS 알림' })).toBeInTheDocument()
  })

  it('shows the support CTA and opens an FAQ answer', async () => {
    const user = userEvent.setup()
    renderAt('/my/support')
    expect(screen.getByRole('link', { name: '분쟁 심사 내역 보기' })).toHaveAttribute('href', '/my/disputes')
    await user.click(screen.getByText(/자동인하 최저가 도달 후 유지/))
    expect(screen.getByText(/최저가에 도달하면/)).toBeVisible()
  })

  it('shows an empty dispute history with a route back to order chat', async () => {
    renderAt('/my/disputes')
    expect(await screen.findByText('접수한 문제 신고가 없어요')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '주문 채팅 보기' })).toHaveAttribute('href', '/chat')
  })

  it('shows own public reviews without invented levels or purchase history', async () => {
    renderAt('/my/reviews')
    expect(await screen.findByText('첫 거래 리뷰를 기다리고 있어요.')).toBeInTheDocument()
    expect(screen.queryByText('KETIT Lv.42')).not.toBeInTheDocument()
    expect(screen.queryByText(/관람 공연:/)).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: '확정 주문 · 거래 리뷰' })).toBeInTheDocument()
  })
})
