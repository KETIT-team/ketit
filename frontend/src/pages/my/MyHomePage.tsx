import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { useAuth } from '../../auth/AuthProvider'
import { USE_MOCK_API } from '../../config/runtime'
import Button from '../../features/common/Button'
import { LoadingState } from '../../features/common/AsyncState'
import { cardClass, MenuGroup, MenuItem } from '../../features/my/ui'
import { useMyProfile } from '../../features/profile/useProfileResource'
import { ProfileError } from '../../features/profile/ProfileFeedback'

const entries = [
  ['주문 채팅', '/chat'],
  ['내 가격제안', '/my/offers'],
  ['정산 계좌', '/my/accounts'], ['등록 카드', '/my/payments'], ['알림함', '/notifications'],
  ['자동구매', '/agents'], ['구매 내역', '/my/purchases'], ['판매 내역', '/my/sales'],
  ['포인트', '/my/points'], ['받은 거래 리뷰', '/my/reviews'], ['내 매물 관리', '/my/listings'], ['내 판매 제재 이력', '/my/violations'],
  ['찜한 티켓', '/my/wishlist'], ['최근 본 티켓', '/my/recent'], ['배송지 관리', '/my/addresses'],
  ['알림 설정', '/my/notifications'], ['고객센터', '/my/support'],
] as const

export default function MyHomePage() {
  const { data: profile, loading, error, reload } = useMyProfile()
  const { logout } = useAuth()
  const navigate = useNavigate()
  const [notice, setNotice] = useState('')
  const [busy, setBusy] = useState(false)
  async function signOut() {
    if (USE_MOCK_API) { setNotice('미리보기에는 실제 로그인 세션이 없습니다.'); return }
    setBusy(true)
    try { await logout(); navigate('/login', { replace: true }) }
    finally { setBusy(false) }
  }
  return <div className="grid w-full gap-4">
    <h1 className="sr-only">MY</h1>
    {loading && <LoadingState />}
    {!!error && <ProfileError error={error} retry={() => void reload()} />}
    {profile && <>
      <section className={`${cardClass} flex flex-wrap items-center gap-3`} aria-label="내 프로필">
        <svg role="img" aria-label="기본 프로필 이미지" viewBox="0 0 24 24" className="size-14 shrink-0 rounded-full bg-green-soft p-3 text-green-deep" fill="currentColor"><circle cx="12" cy="8" r="4" /><path d="M4 22v-2a8 8 0 0 1 16 0v2Z" /></svg>
        <h2 className="min-w-0 flex-1 break-all text-xl font-extrabold">{profile.nickname}</h2>
        <Link className="inline-flex min-h-11 items-center font-bold text-green-deep" to="/my/profile">프로필 관리</Link>
      </section>
      <section className={`${cardClass} grid gap-3`} aria-label="내 계정 정보">
        <Link className="inline-flex min-h-11 items-center font-bold" to={`/users/${profile.id}`}>내 공개 프로필 보기</Link>
        {profile.sellerStatus !== 'ACTIVE' && <p className="text-sm">{profile.sellerStatus === 'TEMPORARILY_SUSPENDED' ? '일시 판매 정지' : '영구 판매 정지'}</p>}
        {profile.sellSuspendedUntil && <p className="text-sm">판매 정지 종료 예정: {new Date(profile.sellSuspendedUntil).toLocaleString('ko-KR', { timeZone: 'Asia/Seoul' })}</p>}
        {profile.reactivationPendingListingCount > 0 && <p className="text-sm">다시 활성화할 매물이 {profile.reactivationPendingListingCount}개 있습니다. <Link className="underline" to="/my/listings">내 매물 관리</Link>에서 확인해주세요.</p>}
        <p className="font-bold">보유 포인트: {typeof profile.pointBalance === 'number' ? `${profile.pointBalance.toLocaleString('ko-KR')}P` : '확인 필요'}</p>
      </section>
      <nav aria-label="마이페이지 메뉴"><MenuGroup title="내 활동 · 계정 관리">{entries.map(([label, to]) => <MenuItem key={to} icon={null} label={label} value="" to={to} />)}</MenuGroup></nav>
      <Button variant="secondary" busy={busy} onClick={() => void signOut()}>로그아웃</Button>
      {notice && <p role="status">{notice}</p>}
    </>}
  </div>
}
