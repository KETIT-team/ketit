import { useState, type ReactNode } from 'react'
import { Link, useNavigate } from 'react-router'
import { useAuth } from '../../auth/AuthProvider'
import { USE_MOCK_API } from '../../config/runtime'
import Button from '../../features/common/Button'
import LogoutConfirmModal from '../../features/common/LogoutConfirmModal'
import { LoadingState } from '../../features/common/AsyncState'
import { cardClass, MenuGroup, MenuItem } from '../../features/my/ui'
import { useMyProfile } from '../../features/profile/useProfileResource'
import { ProfileError } from '../../features/profile/ProfileFeedback'
import Avatar from '../../features/profile/Avatar'
import { recordAt } from '../../features/common/datetime'

const quickLinks = [
  ['구매 관리', '/my/purchases', 'purchase'],
  ['판매 관리', '/my/listings', 'sale'],
  ['찜한 공연', '/my/wishlist', 'wishlist'],
] as const

const menuGroups = [
  {
    title: '결제 · 정산',
    entries: [
      ['등록 카드', '/my/payments'],
      ['정산 계좌', '/my/accounts'],
      ['포인트', '/my/points'],
    ],
  },
  {
    title: '프로필 · 계정',
    entries: [
      // `프로필 관리`를 여기 두지 않는다. 바로 위 프로필 카드의 알약 버튼이 같은 화면이다.
      ['비밀번호 변경', '/password-reset?mode=change'],
      ['알림 설정', '/my/notifications'],
      ['판매 제재 이력', '/my/violations'],
    ],
  },
  {
    title: '리뷰 · 고객지원',
    entries: [
      ['받은 거래 리뷰', '/my/reviews'],
      ['고객센터', '/my/support'],
    ],
  },
] as const

function QuickLinkIcon({ type }: { type: (typeof quickLinks)[number][2] }) {
  const common = { width: 24, height: 24, viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor', strokeWidth: 1.8, strokeLinecap: 'round' as const, strokeLinejoin: 'round' as const, 'aria-hidden': true }
  if (type === 'purchase') return <svg {...common}><path d="M5 4h14v16H5zM8 8h8M8 12h8M8 16h5" /></svg>
  if (type === 'sale') return <svg {...common}><path d="M4 7h16l-1 13H5L4 7ZM8 7a4 4 0 0 1 8 0" /></svg>
  return <svg {...common}><path d="M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1.1-1.1a5.5 5.5 0 0 0-7.8 7.8L12 21l8.9-8.6a5.5 5.5 0 0 0-.1-7.8z" /></svg>
}

function QuickLink({ label, to, icon }: { label: string; to: string; icon: ReactNode }) {
  return <Link to={to} className="flex min-h-[104px] min-w-0 flex-col items-center justify-center gap-2 px-2 py-4 text-center transition-colors hover:bg-soft">
    <span className="grid h-9 w-9 place-items-center text-brand-green">{icon}</span>
    <span className="text-sm font-bold text-ink">{label}</span>
  </Link>
}

function MyProfileOverview({ nickname, pointBalance, profileImageUrl }: { nickname: string; pointBalance: number; profileImageUrl?: string | null }) {
  return <section className={`${cardClass} grid gap-4`} aria-label="내 프로필 요약">
    <div className="flex items-center gap-3">
      <Avatar nickname={nickname} imageUrl={profileImageUrl} />
      <div className="min-w-0 flex-1">
        <h2 className="break-all text-xl font-extrabold">{nickname}</h2>
        <p className="mt-1 text-sm text-ink-secondary">보유 포인트 <strong className="text-ink">{pointBalance.toLocaleString('ko-KR')}P</strong></p>
      </div>
      <Link to="/my/profile" className="inline-flex min-h-11 shrink-0 items-center rounded-pill border border-line px-3 text-sm font-bold text-brand-green transition-colors hover:bg-soft">프로필 관리</Link>
    </div>
  </section>
}

export default function MyHomePage() {
  const { data: profile, loading, error, reload } = useMyProfile()
  const { role, logout } = useAuth()
  const navigate = useNavigate()
  const [notice, setNotice] = useState('')
  const [busy, setBusy] = useState(false)
  /** 로그아웃은 한 번 더 묻는다. 메뉴 목록 바로 밑이라 스크롤하다 잘못 눌리기 쉽다. */
  const [confirmingLogout, setConfirmingLogout] = useState(false)
  async function signOut() {
    if (USE_MOCK_API) { setNotice('미리보기에는 실제 로그인 세션이 없습니다.'); return }
    setBusy(true)
    try {
      const request = logout()
      navigate('/', { replace: true })
      await request
    }
    finally { setBusy(false) }
  }
  return <div className="grid w-full gap-4">
    <h1 className="sr-only">MY</h1>
    {/* 로딩·오류는 프로필 카드 자리만 대신한다. 아래 거래 현황·메뉴·로그아웃은 `/me` 값을
        하나도 쓰지 않으므로 조회가 실패해도 그대로 둔다 — 예전엔 전부 `profile &&` 안에 있어
        실패하면 모바일에서 카드·정산·고객센터·로그아웃 어디로도 갈 수 없었다. */}
    {loading && <LoadingState />}
    {!!error && <ProfileError error={error} retry={() => void reload()} />}
    {profile && <>
      <MyProfileOverview nickname={profile.nickname} pointBalance={profile.pointBalance} profileImageUrl={profile.profileImageUrl} />
      {(profile.sellSuspendedUntil || profile.reactivationPendingListingCount > 0) && (
        <section className={`${cardClass} grid gap-2 text-sm`} aria-label="판매 계정 상태">
          {profile.sellSuspendedUntil && <p><strong>일시 판매 정지</strong> · 종료 예정 {recordAt(profile.sellSuspendedUntil)}</p>}
          {profile.reactivationPendingListingCount > 0 && <p>다시 활성화할 매물이 {profile.reactivationPendingListingCount}개 있습니다. <Link className="font-bold text-brand-green underline" to="/my/listings">내 매물 관리</Link>에서 확인해주세요.</p>}
        </section>
      )}
    </>}
    {/* 모바일에서 관리자 화면으로 가는 유일한 길이다. 헤더는 좁고 하단 탭 다섯은 모든 사용자의
        것이라, 마이 탭을 누르면 바로 보이는 프로필 카드 밑에 둔다. 메뉴 목록 끝에 두면 스크롤해야 보인다. */}
    {role === 'ADMIN' && (
      <nav aria-label="운영 관리" className="overflow-hidden rounded-md bg-surface shadow-sm">
        <MenuItem icon={null} label="운영 관리" value="분쟁 심사 · 공연 관리" to="/admin/disputes" />
      </nav>
    )}
    <section aria-labelledby="my-quick-links-title">
      <h2 id="my-quick-links-title" className="mb-2 px-1 text-base font-extrabold">거래 현황</h2>
      <div className="grid grid-cols-3 divide-x divide-line overflow-hidden rounded-md bg-surface shadow-sm">
        {quickLinks.map(([label, to, type]) => <QuickLink key={to} label={label} to={to} icon={<QuickLinkIcon type={type} />} />)}
      </div>
    </section>
    {/* 데스크톱에서도 한 단이다. 768px 옆의 여백은 남는 자리가 아니라 `chromeByRoute`가
        정한 읽기 단 폭이고(src/AppShell/README.md), 메뉴는 위에서 아래로 훑는 목록이라
        두 단으로 쪼개면 눈이 내려갔다 다시 올라와야 한다. `DealCard`가 2열인 것은
        그쪽이 카드 목록이기 때문이지 폭이 남아서가 아니다. */}
    <nav aria-label="마이페이지 메뉴">
      {/* `MenuItem`의 value를 비워 둔다. 여기서 채울 수 있는 값은 포인트 잔액뿐인데
          그건 바로 위 프로필 카드가 이미 말한다 — 한 화면에 같은 숫자를 두 번 두지
          않는다. 카드 수·배송지처럼 다른 값은 메뉴 화면에서 따로 조회해야 하고,
          값 하나 때문에 MY 진입을 느리게 만들지 않는다. */}
      {menuGroups.map((group) => <MenuGroup key={group.title} title={group.title}>
        {group.entries.map(([label, to]) => <MenuItem key={to} icon={null} label={label} value="" to={to} />)}
      </MenuGroup>)}
    </nav>
    <Button variant="secondary" busy={busy} onClick={() => setConfirmingLogout(true)} className="md:hidden">로그아웃</Button>
    <LogoutConfirmModal open={confirmingLogout} busy={busy} onCancel={() => setConfirmingLogout(false)} onConfirm={() => { setConfirmingLogout(false); void signOut() }} />
    {notice && <p role="status">{notice}</p>}
  </div>
}
