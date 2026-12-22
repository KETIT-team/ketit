import { Link, useLocation } from 'react-router'
import Brand from './Brand'
import { isNavActive } from './navActive'

const adminItems = [
  { to: '/admin/disputes', label: '분쟁 심사', description: '신고 거래 확인과 판정' },
  { to: '/admin/reviews', label: '대금 확인', description: '결제·정산·환불·페널티 확정' },
  { to: '/admin/performance-seat-zones', label: '공연 관리', description: '공연 구역과 좌석 정보' },
  { to: '/admin/performance-sync-runs', label: '적재 이력', description: '공연 데이터 적재 결과' },
]

function activeClass(to: string, pathname: string) {
  return isNavActive(to, pathname) ? 'border-brand-green bg-green-soft text-brand-green' : 'border-transparent text-ink-secondary hover:bg-soft hover:text-ink'
}

/** 일반 사용자 메뉴와 분리된 운영자 전용 이동 수단이다. */
export function AdminHeader() {
  return <header aria-label="관리자 헤더" className="hidden border-b border-line bg-surface md:block">
    <div className="mx-auto flex h-[76px] max-w-[1200px] items-center gap-4 px-6">
      <Brand />
      <span className="border-l border-line pl-4 text-sm font-extrabold text-brand-green">운영 관리</span>
      <Link to="/" className="ml-auto text-sm font-bold text-ink-secondary hover:text-ink">사용자 서비스 보기</Link>
    </div>
  </header>
}

export function AdminDesktopNavigation() {
  const { pathname } = useLocation()
  return <aside aria-label="관리자 메뉴" className="hidden h-fit rounded-lg border border-line bg-surface p-3 md:block">
    <p className="px-3 pb-2 pt-1 text-xs font-extrabold text-ink-secondary">운영 메뉴</p>
    <nav className="grid gap-1">{adminItems.map((item) => <Link key={item.to} to={item.to} aria-current={isNavActive(item.to, pathname) ? 'page' : undefined} className={`rounded-md border px-3 py-3 transition-colors ${activeClass(item.to, pathname)}`}>
      <span className="block text-sm font-extrabold">{item.label}</span><span className="mt-1 block text-xs">{item.description}</span>
    </Link>)}</nav>
  </aside>
}

export function AdminMobileNavigation() {
  const { pathname } = useLocation()
  return <nav aria-label="관리자 메뉴" className="fixed inset-x-0 bottom-0 z-50 grid h-[calc(4.5rem+env(safe-area-inset-bottom))] grid-cols-4 border-t border-line bg-surface/95 px-2 pt-2 pb-[env(safe-area-inset-bottom)] backdrop-blur-lg md:hidden">
    {adminItems.map((item) => {
      const active = isNavActive(item.to, pathname)
      return <Link key={item.to} to={item.to} aria-current={active ? 'page' : undefined} className={`flex min-w-0 flex-col items-center justify-center rounded-md text-xs font-extrabold ${active ? 'text-brand-green' : 'text-ink-secondary'}`}>
        <span className={`mb-1 h-1 w-7 rounded-full ${active ? 'bg-brand-green' : 'bg-transparent'}`} />{item.label}
      </Link>
    })}
  </nav>
}
