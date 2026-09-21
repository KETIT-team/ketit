import { NavLink } from 'react-router'
import { BellIcon, SearchIcon } from './icons'
import Brand from './Brand'

const iconButton =
  'grid size-11 place-items-center rounded-full text-ink active:bg-soft'

export default function MobileHeader() {
  return (
    <header
      aria-label="모바일 헤더"
      className="sticky top-0 z-20 flex h-14 items-center justify-between border-b border-line-subtle bg-surface/95 px-5 backdrop-blur-md md:hidden"
    >
      <Brand />
      <div className="flex items-center gap-1">
        <NavLink
          to="/search/chat"
          className="flex min-h-11 shrink-0 items-center gap-1.5 rounded-pill px-2 text-xs font-extrabold text-green-deep"
        >
          <span aria-hidden="true" className="text-lg font-black">K</span>
          AI 챗봇
        </NavLink>
        <NavLink to="/search" aria-label="검색" className={iconButton}>
          <SearchIcon />
        </NavLink>
        <NavLink to="/notifications" aria-label="알림" className={iconButton}>
          <BellIcon />
        </NavLink>
      </div>
    </header>
  )
}
