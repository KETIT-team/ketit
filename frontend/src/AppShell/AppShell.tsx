import { useEffect, useRef, useState } from 'react'
import { Outlet, matchPath, useLocation } from 'react-router'
import BackBar from './BackBar'
import type { BackBarAction } from './BackBar'
import { BackBarTitleContext } from './backBarTitle'
import DesktopHeader from './DesktopHeader'
import MobileBottomNav from './MobileBottomNav'
import MobileHeader from './MobileHeader'
import Footer from './Footer'
import { BellIcon, MessageIcon } from './icons'
import ScrollRestoration from './ScrollRestoration'
import AiChatbotFab from './AiChatbotFab'
import ErrorBoundary from '../features/common/ErrorBoundary'

export type Chrome = {
  /** 있으면 모바일 상단이 글로벌 헤더 대신 백바가 된다. */
  backBar?: { title: string; action?: BackBarAction; back?: boolean }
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
  { path: '/admin/disputes/*', chrome: { backBar: { title: '관리자 분쟁 심사' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/design/admin-disputes/*', chrome: { backBar: { title: '분쟁 심사 미리보기' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/admin/performance-sync-runs', chrome: { backBar: { title: '공연 적재 이력' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/users/:userId/reviews', chrome: { backBar: { title: '판매자 거래 리뷰' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/trade/:orderId/review', chrome: { backBar: { title: '거래 리뷰 작성' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/my/reviews/write', chrome: { backBar: { title: '확정 주문 · 거래 리뷰' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/users/:userId', chrome: { backBar: { title: '판매자 프로필' }, bottomNav: false, padBottom: 'pb-8' } },

  { path: '/my/violations', chrome: { backBar: { title: '판매 제재 이력' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/my/accounts', chrome: { backBar: { title: '정산 계좌' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/my/points', chrome: { backBar: { title: '포인트' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/notifications', chrome: { backBar: { title: '알림' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/tickets/:ticketId/offers', chrome: { backBar: { title: '가격제안' }, bottomNav: false, padBottom: 'pb-8' } },
  { path: '/my/offers', chrome: { backBar: { title: '내 가격제안' }, bottomNav: true, padBottom: 'pb-24' } },
  // 임박 공연은 하단 탭이 아니다(탭은 홈·자동구매·판매·채팅·마이). 헤더 달력 아이콘과
  // 홈 본문에서만 들어오므로 백바가 없으면 화면 안에 나갈 길이 없다.
  { path: '/lastcall', chrome: { backBar: { title: '임박 공연' }, wide: true, bottomNav: true, padBottom: 'pb-24' } },
  // 순위도 탭이 아니다. 홈의 "인기 순위" 전체보기 링크로만 들어오므로 백바가 없으면
  // 나갈 길이 없다 — 바로 위 /lastcall 줄과 같은 함정이다.
  { path: '/ranking', chrome: { backBar: { title: '인기 순위' }, wide: true, bottomNav: true, padBottom: 'pb-24' } },
  {
    path: '/tickets/:ticketId',
    // 하단 탭 대신 화면 자체의 고정 액션바가 자리를 쓴다.
    chrome: { backBar: { title: '티켓 상세' }, wide: true, bottomNav: false, padBottom: 'pb-28' },
  },
  {
    path: '/performances/:performanceId',
    chrome: { backBar: { title: '공연 상세' }, wide: true, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 agent-home (4100)은 글로벌 헤더가 아니라 `자동구매` 타이틀 바다.
    path: '/agents',
    chrome: {
      backBar: {
        title: '자동구매',
        back: false,
        action: { icon: <BellIcon />, label: '알림', to: '/notifications' },
      },
      wide: true,
      bottomNav: true,
      padBottom: 'pb-24',
    },
  },
  {
    path: '/agents/new',
    chrome: { backBar: { title: '자동구매 조건 설정' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 payment (3944): 백바 `안전결제`, 고정 결제 버튼이 하단을 쓴다.
    path: '/checkout/:ticketId',
    chrome: { backBar: { title: '안전결제' }, bottomNav: false, padBottom: 'pb-28' },
  },
  {
    // 원본 search (4016): 백바 + 하단 탭.
    path: '/search',
    chrome: { backBar: { title: '티켓 검색' }, wide: true, bottomNav: true, padBottom: 'pb-24' },
  },
  {
    // 검색과 별개 화면이다. 검색은 조건을 직접 고르고, 챗봇은 문장으로 묻는다.
    path: '/search/chat',
    chrome: { backBar: { title: '티켓 챗봇' }, bottomNav: true, padBottom: 'pb-36', hideFooter: true },
  },
  {
    // 원본 agent-chat-new (4308)
    path: '/agents/new/chat',
    chrome: { backBar: { title: '자동구매 조건 대화 설정' }, bottomNav: false, padBottom: 'pb-28' },
  },
  {
    // 원본 agent-chat (4280)
    path: '/agents/:agentId/chat',
    chrome: { backBar: { title: '구매 조건 정리' }, bottomNav: false, padBottom: 'pb-28' },
  },
  {
    // 원본 agent-match (4554)
    path: '/agents/:agentId/match',
    chrome: { backBar: { title: '자동구매 매칭 완료' }, wide: true, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 chat-list (4165): 백바가 아니라 `채팅` 타이틀 바 + 하단 탭.
    path: '/chat',
    chrome: {
      backBar: {
        title: '채팅',
        back: false,
        action: { icon: <BellIcon />, label: '알림', to: '/notifications' },
      },
      bottomNav: true,
      padBottom: 'pb-24',
    },
  },
  {
    // 원본 chat-room (4212): 제목이 상대방 이름이라 페이지가 useBackBarTitle로 덮어쓴다.
    path: '/chat/:threadId',
    chrome: { backBar: { title: '채팅' }, bottomNav: false, padBottom: 'pb-0', hideFooter: true },
  },
  {
    path: '/trade/:orderId',
    chrome: {
      backBar: {
        title: '거래 진행',
        action: { icon: <MessageIcon />, label: '판매자와 채팅', to: '/chat' },
      },
      wide: true,
      bottomNav: true,
      padBottom: 'pb-24',
    },
  },
  {
    // 원본 dispute (5146)
    path: '/trade/:orderId/dispute',
    chrome: { backBar: { title: '거래 문제 신고 (분쟁)' }, bottomNav: false, padBottom: 'pb-8' },
  },
  { path: '/disputes/:disputeId', chrome: { backBar: { title: '문제 신고 상세' }, bottomNav: false, padBottom: 'pb-8' } },
  {
    // 원본 sell-create (4653)
    path: '/sell',
    chrome: {
      backBar: {
        title: '판매 등록',
        // 하단 탭 3번(가운데)이다. 탭 루트는 목적지이지 단계가 아니라 뒤로를 두지 않는다
        // — `/agents` `/chat` `/my`와 같다. 판매가 탭이 되기 전(S15P21B105-152)의 설정이
        // 남아 혼자 뒤로 화살표를 달고 있었다.
        back: false,
        action: { text: '판매 관리', label: '판매 관리', to: '/my/listings' },
      },
      bottomNav: true,
      padBottom: 'pb-24',
    },
  },
  {
    path: '/sell/:listingId/edit',
    chrome: {
      backBar: {
        title: '매물 수정',
        action: { text: '판매 관리', label: '판매 관리', to: '/my/listings' },
      },
      bottomNav: false,
      padBottom: 'pb-8',
    },
  },
  { path: '/my/listings', chrome: { backBar: { title: '판매 관리' }, bottomNav: true, padBottom: 'pb-24' } },
  // `/reverse/:id`가 `/reverse/new`도 삼키므로 정적 경로가 먼저 와야 한다.
  {
    // 원본 reverse-setup (4948)
    path: '/reverse/new',
    chrome: { backBar: { title: '자동구매 설정' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 reverse-detail (4864). 우측 공유 버튼은 원본에서 동작이 없어 옮기지 않았다.
    path: '/reverse/listings/:id',
    chrome: { backBar: { title: '자동인하 티켓' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 reverse-agent (5025)
    path: '/reverse/:id',
    chrome: { backBar: { title: '자동구매' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 seller-auction (5195): `MY` 타이틀 바 + 하단 탭.
    path: '/my',
    chrome: {
      backBar: {
        title: 'MY',
        back: false,
        action: { icon: <BellIcon />, label: '알림', to: '/notifications' },
      },
      bottomNav: true,
      padBottom: 'pb-24',
    },
  },
  {
      path: '/my/profile',
    chrome: {
        backBar: { title: '프로필 관리' },
      bottomNav: false,
      padBottom: 'pb-8',
    },
  },
  {
    // 원본 wishlist (5804): 이 화면만 예외적으로 하단 탭이 있다. 우측 `편집`은 원본에서 동작 없음.
    path: '/my/wishlist',
    chrome: { backBar: { title: '찜한 공연' }, bottomNav: true, padBottom: 'pb-24' },
  },
  {
    // 원본 recent-viewed (5354). 우측 `전체 삭제`는 원본에서 동작 없음.
    path: '/my/recent',
    chrome: { backBar: { title: '최근 본 티켓' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 reviews-list (5421)
    path: '/my/reviews',
    chrome: { backBar: { title: '받은 거래 리뷰' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 purchase-history (5691)
    path: '/my/purchases',
    // MY 타일 셋(구매 내역·판매 관리·찜한 공연)은 자주 가는 곳이라 하단 탭을 남긴다 —
    // 보고 나서 홈·채팅으로 이어가는 화면이지, 들어갔다 뒤로 나오는 설정 화면이 아니다.
    // 셋 중 여기만 꺼져 있어서 판매자는 매물에서 채팅으로 바로 가는데 구매자는
    // 뒤로가기밖에 없었다. padBottom도 탭 높이에 맞춘다(pb-8이면 마지막 카드가 가린다).
    chrome: { backBar: { title: '구매 내역' }, bottomNav: true, padBottom: 'pb-24' },
  },
  {
    // 원본 address-manage (5499). 우측 `+ 추가`는 원본에서 동작 없음.
    path: '/my/addresses',
    chrome: { backBar: { title: '주소록 관리' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 payment-methods (5532)
    path: '/my/payments',
    chrome: { backBar: { title: '등록 카드' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 notification-settings (5614)
    path: '/my/notifications',
    chrome: { backBar: { title: '알림 설정' }, bottomNav: false, padBottom: 'pb-8' },
  },
  {
    // 원본 support-center (5654)
    path: '/my/support',
    chrome: { backBar: { title: '고객센터 & 1:1 문의' }, bottomNav: false, padBottom: 'pb-8' },
  },
  { path: '/design/cards', chrome: { backBar: { title: '카드 미리보기' }, wide: true, bottomNav: false, padBottom: 'pb-8' } },
  // **반드시 마지막.** `matchPath('*', …)`는 모든 경로를 잡으므로 앞에 두면 뒤 항목이
  // 전부 죽는다. 없는 주소로 들어온 사람도 직전 화면으로 돌아갈 수 있어야 한다.
  { path: '*', chrome: { backBar: { title: '페이지를 찾을 수 없음' }, bottomNav: true, padBottom: 'pb-24' } },
]

export function chromeFor(pathname: string): Chrome {
  return chromeByRoute.find((r) => matchPath(r.path, pathname))?.chrome ?? defaultChrome
}

const aiFabHiddenRoutes = [
  '/search/chat', '/chat/*', '/trade/*', '/sell', '/sell/*', '/checkout/*',
  '/agents/new', '/agents/new/chat', '/agents/:agentId/chat',
]

function showsAiFab(pathname: string, chrome: Chrome) {
  return chrome.bottomNav && !aiFabHiddenRoutes.some((path) => matchPath(path, pathname))
}

export default function AppShell() {
  const { pathname } = useLocation()
  const chrome = chromeFor(pathname)
  const width = chrome.wide ? 'max-w-[1200px]' : 'max-w-3xl'
  const previousPath = useRef(pathname)
  // 페이지가 단계에 따라 제목을 덮어쓸 수 있다 (`useBackBarTitle`).
  const [override, setOverride] = useState<string | null>(null)
  useEffect(() => {
    const title = document.querySelector('main h1')?.textContent ?? '티켓'
    document.title = `${title} · KETIT`
    if (previousPath.current !== pathname) {
      document.getElementById('main-content')?.focus({ preventScroll: true })
      previousPath.current = pathname
    }
  }, [pathname])

  return (
    // 세로 flex로 두고 main을 늘린다. 이게 없으면 내용이 짧은 화면에서 푸터가 본문 바로
    // 아래에 붙어 화면 중간에 뜬다(찜 목록에서 눈에 띄었지만 모든 짧은 화면의 문제였다).
    <div className="flex flex-col bg-page min-h-dvh">
      <ScrollRestoration />
      <a href="#main-content" className="fixed left-4 top-4 z-50 -translate-y-24 rounded-md bg-ink px-4 py-3 text-white focus:translate-y-0" onClick={() => document.getElementById('main-content')?.focus()}>본문으로 이동</a>
      <DesktopHeader />
      {chrome.backBar ? (
        <BackBar
          title={override ?? chrome.backBar.title}
          action={chrome.backBar.action}
          back={chrome.backBar.back}
          width={width}
        />
      ) : (
        <MobileHeader />
      )}
      <main
        id="main-content"
        tabIndex={-1}
        className={`mx-auto w-full flex-1 ${width} mb-[env(safe-area-inset-bottom)] px-4 pt-4 md:mb-0 md:px-6 md:pb-12 ${chrome.backBar ? 'md:pt-5' : 'md:pt-8'} ${chrome.padBottom}`}
      >
        <BackBarTitleContext.Provider value={setOverride}>
          {/* 화면 하나가 터져도 헤더·탭바는 살려 둔다. 그래야 다른 메뉴로 빠져나갈 수 있다. */}
          <ErrorBoundary resetKey={pathname}>
            <Outlet />
          </ErrorBoundary>
        </BackBarTitleContext.Provider>
      </main>
      {/* 푸터는 데스크톱 전용이다. 모바일에서는 세 링크(검색·채팅·알림)가 헤더와 하단 탭에
          이미 있어 중복이고, 원본 시안에도 푸터가 없다(2026-09-19 결정).
          바깥 div의 여백은 남긴다 — 하단 고정 탭이 마지막 콘텐츠를 덮지 않게 하는 자리다. */}
      {!chrome.hideFooter && <div className={chrome.bottomNav ? 'pb-[calc(5rem+env(safe-area-inset-bottom))] md:pb-0' : 'pb-28 md:pb-0'}><div className="hidden md:block"><Footer width={width} /></div></div>}
      {showsAiFab(pathname, chrome) && <AiChatbotFab />}
      {chrome.bottomNav && <MobileBottomNav />}
    </div>
  )
}
