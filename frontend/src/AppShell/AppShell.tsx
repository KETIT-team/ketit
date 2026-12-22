import { Suspense, useEffect, useRef, useState } from 'react'
import { Outlet, matchPath, useLocation } from 'react-router'
import type { Params } from 'react-router'
import BackBar from './BackBar'
import type { BackBarAction } from './BackBar'
import { BackBarTitleContext } from './backBarTitle'
import { BackBarParentContext } from './backBarParent'
import DesktopHeader from './DesktopHeader'
import MobileBottomNav from './MobileBottomNav'
import MobileHeader from './MobileHeader'
import Footer from './Footer'
import { SearchIcon } from './icons'
import NotificationBell from './NotificationBell'
import { UnreadNotificationsProvider } from '../features/notifications/UnreadNotifications'
import { UnreadChatsProvider } from '../features/chat/UnreadChats'
import ScrollRestoration from './ScrollRestoration'
import FloatingButtons from './FloatingButtons'
import useLatestViewed from './useLatestViewed'
import ErrorBoundary from '../features/common/ErrorBoundary'
import SheetScreen from './SheetScreen'
import { AdminDesktopNavigation, AdminHeader, AdminMobileNavigation } from './AdminNavigation'

export type Chrome = {
  /** 있으면 모바일 상단이 글로벌 헤더 대신 백바가 된다. */
  backBar?: {
    title: string
    action?: BackBarAction
    back?: boolean
    /**
     * 백바 뒤로가 가는 상위 화면(S15P21B105-386). 히스토리 뒤로가 아니라 "이전 대분류"다 —
     * 바로 앞 항목이 이 화면이면 한 칸 되감고, 아니면 이 화면을 `replace`로 연다(`BackButton`).
     * 주소만으로 모르는 화면(티켓 상세·거래 진행)은 페이지가 `useBackBarParent`로 덮어쓴다.
     * 비우면 히스토리 뒤로다 — 제자리가 없는 `*`(없는 주소)만 그렇다.
     */
    parent?: string | ((params: Params) => string)
  }
  /**
   * 화면이 아니라 아래에서 올라오는 시트로 그린다(`SheetScreen`). 제목은 `backBar.title`을
   * 쓰지만 백바는 그리지 않는다 — 시트 자신이 제목과 닫기를 갖고 있고, 시트 뒤에는 평소의
   * 글로벌 헤더와 하단 탭이 그대로 깔려 있어야 앱이 사라진 것처럼 보이지 않는다.
   */
  sheet?: boolean
  bottomNav: boolean
  /** 모바일에서 `main`이 비워둘 하단 여백 (고정 하단 요소 높이만큼). */
  padBottom: string
  /**
   * 마케팅 푸터를 숨긴다. 대화 화면처럼 본문이 계속 이어지는 곳에서는 대화 중간에
   * 브랜드 문구가 끼어들어 흐름이 끊긴다.
   */
  hideFooter?: boolean
  /**
   * 데스크톱 본문 폭. 기본은 읽기·폼 한 단(`max-w-3xl`, 768px)이고, 목록·2단 화면만
   * `wide`로 1200px을 쓴다. 페이지가 자기 `max-w-*`를 따로 두지 않는다 — 폭이 화면마다
   * 640~896으로 갈라져 푸터·제목 정렬선이 어긋났던 원인이다.
   */
  wide?: boolean
}

/**
 * 닿지 않는 안전망이다. 표 마지막의 `'*'` 항목이 모든 경로를 잡으므로 `chromeFor`가
 * 여기까지 오지 않는다 — `.find`의 반환 타입이 `undefined`를 포함해 남겨 둔 것뿐이다.
 * 새 화면의 기본값을 여기서 바꾸려 하지 말고 표에 줄을 넣는다.
 */
const defaultChrome: Chrome = { bottomNav: true, padBottom: 'pb-24', wide: true }

/**
 * 라우트 → 크롬 매핑. 화면별 규칙은 여기 한 곳에만 둔다.
 * 페이지 컴포넌트는 자기 크롬을 알지 못한다.
 */
const chromeByRoute: { path: string; chrome: Chrome }[] = [
  // 홈은 탭 루트라 뒤로가 없다. 푸터는 하단 탭과 겹쳐 숨긴다.
  { path: '/', chrome: { ...defaultChrome, hideFooter: true } },
  { path: '/admin/disputes/*', chrome: { backBar: { title: '관리자 분쟁 심사', parent: (p) => (p['*'] ? '/admin/disputes' : '/') }, wide: true, bottomNav: false, hideFooter: true, padBottom: 'pb-24' } },
  { path: '/admin/reviews', chrome: { backBar: { title: '대금 확인', parent: '/' }, wide: true, bottomNav: false, hideFooter: true, padBottom: 'pb-24' } },
  { path: '/design/admin-disputes/*', chrome: { backBar: { title: '분쟁 심사 미리보기', parent: (p) => (p['*'] ? '/design/admin-disputes' : '/') }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/admin/performance-sync-runs', chrome: { backBar: { title: '공연 적재 이력', parent: '/' }, wide: true, bottomNav: false, hideFooter: true, padBottom: 'pb-24' } },
  { path: '/admin/performance-seat-zones', chrome: { backBar: { title: '공연 구역 관리', parent: '/' }, wide: true, bottomNav: false, hideFooter: true, padBottom: 'pb-24' } },
  { path: '/users/:userId/reviews', chrome: { backBar: { title: '판매자 거래 리뷰', parent: (p) => `/users/${p.userId}` }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/trade/:orderId/review', chrome: { backBar: { title: '거래 리뷰 작성', parent: (p) => `/trade/${p.orderId}` }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/my/reviews/write', chrome: { backBar: { title: '확정 주문 · 거래 리뷰', parent: '/my/reviews' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/users/:userId', chrome: { backBar: { title: '판매자 프로필', parent: '/' }, bottomNav: false, padBottom: 'pb-8' } },

  { path: '/my/violations', chrome: { backBar: { title: '판매 제재 이력', parent: '/my' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/my/accounts', chrome: { backBar: { title: '정산 계좌', parent: '/my' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/my/points', chrome: { backBar: { title: '포인트', parent: '/my' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/notifications', chrome: { backBar: { title: '알림', parent: '/' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/tickets/:ticketId/offers', chrome: { backBar: { title: '가격제안', parent: (p) => `/tickets/${p.ticketId}` }, bottomNav: false, padBottom: 'pb-8' } },
  // 홈은 탭 루트라 뒤로가 없다. 예전엔 표에 없어 defaultChrome으로 떨어졌는데,
  // 표에 없는 것과 "뒤로가 없어야 한다"는 결정은 구분돼야 한다.
  { path: '/', chrome: { wide: true, bottomNav: true, padBottom: 'pb-24' } },
  // 임박 공연은 하단 탭이 아니다(탭은 홈·자동구매·판매·채팅·마이). 헤더 달력 아이콘과
  // 홈 본문에서만 들어오므로 백바가 없으면 화면 안에 나갈 길이 없다.
  // 뒤로는 홈이다. 홈에서 들어왔으면(바로 앞 항목이 `/`) 홈을 새로 열지 않고 한 칸 되감는다
  // (S15P21B105-331) — 예전엔 `backTo: '/'`로 홈을 언제나 replace로 새로 열어, 홈이 맨 위에서
  // 다시 그려져 `전체보기`를 눌렀던 아래 구획 자리를 잃고 히스토리에 홈이 두 칸 남았다.
  // 날짜·보기 전환은 `replace`라 히스토리를 쌓지 않으므로(`LastcallPage`) 앞 항목은 그대로 홈이다.
  // 다른 곳에서 왔거나 직접 진입했으면 홈을 replace로 연다(`BackButton`).
  { path: '/lastcall', chrome: { backBar: { title: '임박 공연', parent: '/' }, wide: true, bottomNav: true, padBottom: 'pb-24' } },
  // 순위도 탭이 아니다. 홈의 "인기 순위" 전체보기 링크로만 들어오므로 백바가 없으면
  // 나갈 길이 없다 — 바로 위 /lastcall 줄과 같은 함정이다.
  { path: '/ranking', chrome: { backBar: { title: '인기 순위', parent: '/' }, wide: true, bottomNav: true, padBottom: 'pb-24' } },
  // 홈 두 구획의 전체보기도 탭이 아니다. 뒤로는 `/lastcall`과 같이 홈이고, 홈에서 왔으면
  // 한 칸 되감아 그 구획 자리(스크롤)로 돌아간다.
  { path: '/dutch', chrome: { backBar: { title: '자동인하 티켓', parent: '/' }, wide: true, bottomNav: true, padBottom: 'pb-24' } },
  { path: '/recent', chrome: { backBar: { title: '신규 티켓', parent: '/' }, wide: true, bottomNav: true, padBottom: 'pb-24' } },
  {
    path: '/tickets/:ticketId',
    // 하단 탭 대신 화면 자체의 고정 액션바가 자리를 쓴다.
    chrome: {
      backBar: { title: '티켓 상세', parent: '/', action: { icon: <SearchIcon className="size-5" />, label: '티켓 검색', to: '/search' } },
      wide: true,
      bottomNav: false,
      padBottom: 'pb-28',
    },
  },
  {
    path: '/performances/:performanceId',
    // 결정 화면이 아니라 그 공연의 매물을 둘러보는 목록이라 `/lastcall`·`/ranking`처럼 하단 탭을 둔다.
    // 바닥을 대신 쓰는 고정 액션바가 없다 — 그게 생기면 `/tickets/:ticketId`처럼 탭을 걷는다.
    chrome: {
      backBar: { title: '공연 상세', parent: '/', action: { icon: <SearchIcon className="size-5" />, label: '티켓 검색', to: '/search' } },
      wide: true,
      bottomNav: true,
      padBottom: 'pb-24',
    },
  },
  {
    path: '/agents',
    chrome: { backBar: { title: '자동구매', parent: '/', action: { icon: <NotificationBell />, label: '알림', to: '/notifications' } }, bottomNav: true, padBottom: 'pb-24' },
  },
  {
    // 상세·검색의 `이 공연 자동구매 걸기`로 들어와도 백바 뒤로는 자동구매 탭이다. 들어온
    // 화면으로 돌아가는 것은 시스템 뒤로가기다.
    path: '/agents/new',
    chrome: {
      // 등록 폼이다 — 읽고 채우는 화면은 max-w-3xl(768px)로 좁힌다. wide면 1200px까지
      // 늘어나 공연 검색 칸이 화면을 가로지른다.
      backBar: {
        title: '자동구매 등록',
        parent: '/agents',
        action: { icon: <NotificationBell />, label: '알림', to: '/notifications' },
      },
      bottomNav: true,
      padBottom: 'pb-24',
    },
  },
  {
    // 원본 payment (3944): 백바 `안전결제`, 고정 결제 버튼이 하단을 쓴다.
    path: '/checkout/:ticketId',
    chrome: { backBar: { title: '안전결제', parent: (p) => `/tickets/${p.ticketId}` }, bottomNav: false, padBottom: 'pb-28' },
  },
  {
    // 결제 확인 중 알림이 여는 화면. 주문이 아직 없어 상위는 구매 관리다.
    path: '/payments/:paymentId',
    chrome: { backBar: { title: '결제 확인', parent: '/my/purchases' }, bottomNav: true, padBottom: 'pb-24' },
  },
  {
    // 원본 search (4016): 백바 + 하단 탭.
    path: '/search',
    chrome: { backBar: { title: '티켓 검색', parent: '/' }, wide: true, bottomNav: true, padBottom: 'pb-24' },
  },
  {
    // 검색과 별개 화면이다. 검색은 조건을 직접 고르고, 챗봇은 문장으로 묻는다.
    path: '/search/chat',
    chrome: { backBar: { title: '티켓 챗봇', parent: '/' }, bottomNav: true, padBottom: 'pb-36', hideFooter: true },
  },
  {
    // 원본 agent-chat-new (4308)
    path: '/agents/new/chat',
    chrome: { backBar: { title: '자동구매 조건 대화 설정', parent: '/agents' }, bottomNav: false, padBottom: 'pb-28' },
  },
  {
    // 원본 agent-chat (4280)
    path: '/agents/:agentId/chat',
    chrome: { backBar: { title: '구매 조건 정리', parent: '/agents' }, bottomNav: false, padBottom: 'pb-28' },
  },
  {
    // 원본 agent-match (4554)
    path: '/agents/:agentId/match',
    chrome: { backBar: { title: '자동구매 매칭 완료', parent: '/agents' }, wide: true, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 chat-list (4165): 백바가 아니라 `채팅` 타이틀 바 + 하단 탭.
    path: '/chat',
    chrome: {
      backBar: {
        title: '채팅',
        back: false,
        action: { icon: <NotificationBell />, label: '알림', to: '/notifications' },
      },
      bottomNav: true,
      padBottom: 'pb-24',
    },
  },
  {
    // 원본 chat-room (4212): 제목이 상대방 이름이라 페이지가 useBackBarTitle로 덮어쓴다.
    path: '/chat/:threadId',
    chrome: { backBar: { title: '채팅', parent: '/chat' }, bottomNav: false, padBottom: 'pb-0', hideFooter: true },
  },
  {
    path: '/trade/:orderId',
    chrome: {
      // 우측 채팅 버튼을 두지 않는다. 크롬은 보는 사람이 판매자인지 모르고 방 id도 몰라
      // `판매자와 채팅`이 판매자에게도 떠서 채팅 목록으로만 갔다. 방은 본문의 `주문 채팅으로`가 찾는다.
      backBar: { title: '거래 진행', parent: '/my/purchases' },
      wide: true,
      bottomNav: true,
      padBottom: 'pb-24',
    },
  },
  {
    // 원본 dispute (5146)
    path: '/trade/:orderId/dispute',
    chrome: { backBar: { title: '거래 문제 신고 (분쟁)', parent: (p) => `/trade/${p.orderId}` }, bottomNav: false, padBottom: 'pb-8' },
  },
  { path: '/disputes/:disputeId', chrome: { backBar: { title: '문제 신고 상세', parent: '/my/disputes' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/my/disputes', chrome: { backBar: { title: '분쟁 심사 내역', parent: '/my' }, bottomNav: false, padBottom: 'pb-8' } },
  {
    // 원본 sell-create (4653)
    // 하단 탭 3번(가운데 ＋)을 누르면 보던 화면 위로 올라오는 시트다. 백바의 `판매 관리`
    // 바로가기는 시트에 오지 않는다 — 시트 머리에 있는 것은 제목과 닫기 둘뿐이고,
    // 닫으면 어차피 들어온 화면(대개 판매 관리)으로 돌아간다.
    path: '/sell',
    chrome: { backBar: { title: '판매 등록' }, sheet: true, bottomNav: true, padBottom: 'pb-0' },
  },
  {
    path: '/sell/:listingId/edit',
    chrome: { backBar: { title: '매물 수정' }, sheet: true, bottomNav: true, padBottom: 'pb-0' },
  },
  // `판매 등록`은 백바의 오른쪽 액션이다. 본문 맨 위에 두면 혼자 한 줄(44px)을 먹으면서
  // 정작 보러 온 매물을 그만큼 아래로 민다. 시안의 `.mini-link` 자리가 원래 이런 용도다.
  { path: '/my/listings', chrome: { backBar: { title: '판매 관리', parent: '/my', action: { text: '판매 등록', label: '판매 등록', to: '/sell' } }, bottomNav: true, padBottom: 'pb-24' } },
  // `/reverse/:id`가 `/reverse/new`도 삼키므로 정적 경로가 먼저 와야 한다.
  {
    // 원본 reverse-setup (4948)
    path: '/reverse/new',
    chrome: { backBar: { title: '자동구매 설정', parent: '/agents' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 reverse-detail (4864). 우측 공유 버튼은 원본에서 동작이 없어 옮기지 않았다.
    path: '/reverse/listings/:id',
    chrome: { backBar: { title: '자동인하 티켓', parent: '/' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 reverse-agent (5025)
    path: '/reverse/:id',
    chrome: { backBar: { title: '자동구매', parent: '/agents' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 seller-auction (5195): `MY` 타이틀 바 + 하단 탭.
    path: '/my',
    chrome: {
      backBar: {
        title: 'MY',
        back: false,
        action: { icon: <NotificationBell />, label: '알림', to: '/notifications' },
      },
      bottomNav: true,
      padBottom: 'pb-24',
    },
  },
  {
      path: '/my/profile',
    chrome: {
        backBar: { title: '프로필 관리', parent: '/my' },
      bottomNav: false,
      padBottom: 'pb-8',
    },
  },
  {
    // 원본 wishlist (5804): 이 화면만 예외적으로 하단 탭이 있다. 우측 `편집`은 원본에서 동작 없음.
    path: '/my/wishlist',
    chrome: { backBar: { title: '찜한 공연', parent: '/my' }, bottomNav: true, padBottom: 'pb-24' },
  },
  {
    // 원본 recent-viewed (5354). 우측 `전체 삭제`는 원본에서 동작 없음.
    path: '/my/recent',
    chrome: { backBar: { title: '최근 본 티켓', parent: '/my' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 reviews-list (5421)
    path: '/my/reviews',
    chrome: { backBar: { title: '받은 거래 리뷰', parent: '/my' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 purchase-history (5691)
    path: '/my/purchases',
    // MY 타일 셋(구매 내역·판매 관리·찜한 공연)은 자주 가는 곳이라 하단 탭을 남긴다 —
    // 보고 나서 홈·채팅으로 이어가는 화면이지, 들어갔다 뒤로 나오는 설정 화면이 아니다.
    // 셋 중 여기만 꺼져 있어서 판매자는 매물에서 채팅으로 바로 가는데 구매자는
    // 뒤로가기밖에 없었다. padBottom도 탭 높이에 맞춘다(pb-8이면 마지막 카드가 가린다).
    chrome: { backBar: { title: '구매 관리', parent: '/my' }, bottomNav: true, padBottom: 'pb-24' },
  },
  {
    // 원본 payment-methods (5532)
    path: '/my/payments',
    chrome: { backBar: { title: '등록 카드', parent: '/my' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 notification-settings (5614)
    path: '/my/notifications',
    chrome: { backBar: { title: '알림 설정', parent: '/my' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 support-center (5654)
    path: '/my/support',
    chrome: { backBar: { title: '고객센터', parent: '/my' }, bottomNav: false, padBottom: 'pb-8' },
  },
  { path: '/design/cards', chrome: { backBar: { title: '카드 미리보기', parent: '/' }, wide: true, bottomNav: false, padBottom: 'pb-8' } },
  // **반드시 마지막.** `matchPath('*', …)`는 모든 경로를 잡으므로 앞에 두면 뒤 항목이
  // 전부 죽는다. 없는 주소로 들어온 사람도 직전 화면으로 돌아갈 수 있어야 한다. 그래서
  // `parent`를 두지 않는다 — 표에서 이 줄만 백바 뒤로가 히스토리 뒤로다.
  { path: '*', chrome: { backBar: { title: '페이지를 찾을 수 없음' }, bottomNav: true, padBottom: 'pb-24' } },
]

export function chromeFor(pathname: string): Chrome {
  return chromeByRoute.find((r) => matchPath(r.path, pathname))?.chrome ?? defaultChrome
}

/** 백바 뒤로가 가는 상위 화면. 표의 `parent`에 이 주소의 경로 변수를 채운 것이다. */
export function parentFor(pathname: string): string | undefined {
  for (const route of chromeByRoute) {
    const match = matchPath(route.path, pathname)
    if (!match) continue
    const parent = route.chrome.backBar?.parent
    return typeof parent === 'function' ? parent(match.params) : parent
  }
  return undefined
}

// `/agents/new`는 폼 끝의 `등록` 버튼이 FAB 자리와 겹친다 — 조건을 적는 중인 화면에서
// 다른 곳으로 새는 입구를 둘 이유도 없다.
const fabHiddenRoutes = [
  '/search/chat', '/chat/*', '/trade/*', '/sell', '/sell/*', '/checkout/*',
  '/agents/new', '/agents/new/chat', '/agents/:agentId/chat',
]

function showsFab(pathname: string, chrome: Chrome) {
  return chrome.bottomNav && !fabHiddenRoutes.some((path) => matchPath(path, pathname))
}

export default function AppShell() {
  const { pathname } = useLocation()
  const chrome = chromeFor(pathname)
  const fab = showsFab(pathname, chrome)
  // 셸이 한 번 불러 두면 화면을 옮길 때마다 다시 받지 않는다(FAB는 라우트마다 붙었다 떨어진다).
  const latestViewed = useLatestViewed()
  const isAdmin = Boolean(matchPath('/admin/*', pathname))
  const width = chrome.wide ? 'max-w-[1200px]' : 'max-w-3xl'
  const previousPath = useRef(pathname)
  // 페이지가 단계에 따라 제목을 덮어쓸 수 있다 (`useBackBarTitle`).
  const [override, setOverride] = useState<string | null>(null)
  // 주소만으로 모르는 상위 화면은 페이지가 덮어쓴다 (`useBackBarParent`).
  const [parentOverride, setParentOverride] = useState<string | null>(null)
  // 탭 제목의 대비책. 본문의 `h1`이 먼저다 — 백바는 좁아서 짧게 쓰지만 탭 제목은 길어도
  // 되므로 페이지가 더 서술적이다(`/lastcall`의 `공연일로 찾는 임박 공연` 대 `임박 공연`).
  // 다만 본문이 아직 문서에 없을 때가 있어 예전에는 `티켓`으로 떨어졌다 — 시트는 본문이
  // 포털로 나가 있고, 일반 화면도 새로고침 첫 렌더에서 비어 있었다(`/my/listings` 실측).
  // 그럴 때 크롬 표의 제목으로 받는다.
  const screenTitle = override ?? chrome.backBar?.title ?? ''
  const sheetTitle = chrome.sheet ? screenTitle : ''
  const wrap = (body: React.ReactNode) =>
    chrome.sheet ? <SheetScreen title={sheetTitle}>{body}</SheetScreen> : body
  useEffect(() => {
    const title = document.querySelector('main h1')?.textContent || screenTitle || '티켓'
    document.title = `${title} · KETIT`
    if (previousPath.current !== pathname) {
      document.getElementById('main-content')?.focus({ preventScroll: true })
      previousPath.current = pathname
    }
  }, [pathname, screenTitle])

  return (
    <UnreadNotificationsProvider>
    <UnreadChatsProvider>
    {/* 세로 flex로 두고 main을 늘린다. 이게 없으면 내용이 짧은 화면에서 푸터가 본문 바로
        아래에 붙어 화면 중간에 뜬다(찜 목록에서 눈에 띄었지만 모든 짧은 화면의 문제였다). */}
    <div className="flex flex-col bg-page min-h-dvh">
      <ScrollRestoration />
      <a href="#main-content" className="fixed left-4 top-4 z-50 -translate-y-24 rounded-md bg-ink px-4 py-3 text-white focus:translate-y-0" onClick={() => document.getElementById('main-content')?.focus()}>본문으로 이동</a>
      {isAdmin ? <AdminHeader /> : <DesktopHeader />}
      {chrome.backBar && !chrome.sheet ? (
        <BackBar
          title={override ?? chrome.backBar.title}
          action={chrome.backBar.action}
          back={chrome.backBar.back}
          parent={parentOverride ?? parentFor(pathname)}
          width={width}
        />
      ) : (
        <MobileHeader />
      )}
      {/* 시트 안에서는 바깥 여백을 시트가 준다(`Modal`의 `tall`). 여기서 또 주면 두 겹이 된다. */}
      {wrap(
        <main
          id="main-content"
          tabIndex={-1}
          className={chrome.sheet
            ? 'flex w-full min-w-0 flex-1 flex-col'
            : `mx-auto w-full flex-1 ${width} mb-[env(safe-area-inset-bottom)] px-4 pt-4 md:mb-0 md:px-6 md:pb-12 ${chrome.backBar ? 'md:pt-5' : 'md:pt-8'} ${chrome.padBottom}`}
        >
          <BackBarTitleContext.Provider value={setOverride}>
          <BackBarParentContext.Provider value={setParentOverride}>
            {/* 화면 하나가 터져도 헤더·탭바는 살려 둔다. 그래야 다른 메뉴로 빠져나갈 수 있다. */}
            <ErrorBoundary resetKey={pathname}>
              {/* 지연 로딩 중에도 앱 셸은 유지한다. 전체 화면을 fallback으로 바꾸면 헤더와
                  하단 탭이 잠깐 사라져 페이지 이동이 화면 깜빡임처럼 보인다. */}
              <Suspense fallback={<div role="status" className="grid min-h-[40vh] place-items-center text-sm font-semibold text-ink-secondary">화면을 불러오는 중이에요.</div>}>
                {isAdmin ? <div className="grid gap-5 md:grid-cols-[220px_minmax(0,1fr)]"><AdminDesktopNavigation /><div className="min-w-0"><Outlet /></div></div> : <Outlet />}
              </Suspense>
            </ErrorBoundary>
          </BackBarParentContext.Provider>
          </BackBarTitleContext.Provider>
        </main>,
      )}
      {/* 푸터는 데스크톱 전용이다. 모바일에서는 세 링크(검색·채팅·알림)가 헤더와 하단 탭에
          이미 있어 중복이고, 원본 시안에도 푸터가 없다(2026-09-19 결정).
          바깥 div의 여백은 남긴다 — 하단 고정 탭이 마지막 콘텐츠를 덮지 않게 하는 자리다. */}
      {/* 우하단 버튼이 둘로 쌓이면서 한 개일 때보다 52px 높아졌다. 그만큼 끝까지 내렸을 때 마지막
          콘텐츠를 버튼 위로 올릴 자리를 둔다 — 한 개일 때보다 더 가리지 않게. */}
      {fab && <div aria-hidden="true" className="h-14 shrink-0 md:hidden" />}
      {!chrome.hideFooter && <div className={chrome.bottomNav ? 'pb-[calc(5rem+env(safe-area-inset-bottom))] md:pb-0' : 'pb-28 md:pb-0'}><div className="hidden md:block"><Footer width={width} /></div></div>}
      {fab && <FloatingButtons latestViewed={latestViewed} />}
      {isAdmin && <AdminMobileNavigation />}
      {chrome.bottomNav && <MobileBottomNav />}
    </div>
    </UnreadChatsProvider>
    </UnreadNotificationsProvider>
  )
}
