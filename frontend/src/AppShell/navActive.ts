/**
 * 활성 탭 판정. 원본 `updateNavActive` (getit-before.html 5943) 매핑 그대로다.
 * 홈/마켓(`/`)은 **정확히 일치**할 때만 — 접두사로 보면 모든 경로가 홈이 된다.
 * `/trade/*`는 계정 화면 묶음이라 MY다.
 * 데스크톱 헤더와 모바일 하단 탭이 같은 판정을 쓰도록 여기 한 곳에만 둔다.
 */
const extraPrefixes: Record<string, string[]> = {
  '/my': ['/my', '/trade'],
  // 자동인하 예약도 자동구매 탭이다.
  '/agents': ['/agents', '/reverse'],
}

export function isNavActive(to: string, pathname: string) {
  const destination = to.split(/[?#]/, 1)[0]
  if (destination === '/') return pathname === '/'
  return (extraPrefixes[destination] ?? [destination]).some(
    (prefix) => pathname === prefix || pathname.startsWith(`${prefix}/`),
  )
}

/**
 * 모바일 하단 탭에는 홈 구획의 `전체보기` 목적지가 따로 없으므로 그 화면들도 홈 묶음으로 표시한다
 * (`src/AppShell/README.md` 진입점 표). 데스크톱 헤더에는 `임박 공연 달력` 링크가 따로 있어
 * 공통 판정(`isNavActive`)에 넣지 않고 하단 탭만 이 판정을 쓴다.
 */
const mobileHomeChildren = ['/lastcall', '/ranking', '/dutch', '/recent']

export function isMobileTabActive(to: string, pathname: string) {
  return isNavActive(to, pathname) || (to === '/' && mobileHomeChildren.includes(pathname))
}
