import { Suspense } from 'react'
import { Navigate, Route, Routes, useLocation } from 'react-router'
import RequireAuth from './auth/RequireAuth'
import AppShell from './AppShell/AppShell'
import { useHistoryTrail } from './AppShell/historyTrail'
import { USE_REAL_API } from './config/runtime'
import { useServiceWorkerNavigation } from './features/notifications/deviceNotifications'
import {
  AdminDisputesRoute, AdminGate, AdminDisputePreview, ChatSearchPage,
  AgentHomePage, AgentChatPage, AgentCreatePage, ApiAgentCreatePage, AgentMatchPage,
  ChatListPage, ChatRoomPage, CheckoutRoute, PaymentStatusPage, OffersPage, DisputePage,
  DisputeDetailPage, MarketPage, LastcallPage, RankingPage, DutchListingsPage,
  RecentListingsPage, SearchPage, ApiSearchPage, ApiSellCreatePage,
  MyListingsPage, TicketDetailPage, ApiTicketDetailPage, PerformanceDetailRoute,
  PerformanceSyncRunsPage, TradePage, AuthPage, PasswordResetPage, MyHomePage,
  AdminSeatZonesPage, AdminReviewsRoute,
  PointsPage, MyViolationsPage, PublicProfilePage, NotificationSettingsPage,
  NotificationsPage, SettlementAccountPage, NotFoundPage, PaymentMethodsPage,
  ProfileEditPage, PurchaseHistoryPage, ApiRecentViewedPage, RecentViewedPage,
  ReviewsPage, ReviewWritePage, ReviewOrdersPage, SellerReviewsPage,
  SupportCenterPage, DisputeListPage, ApiWishlistPage, WishlistPage,
  ReverseAgentPage, ReverseDetailPage, ReverseSetupPage,
} from '@route-components'

function RouteLoading() {
  return <div role="status" className="grid min-h-[40vh] place-items-center px-4 text-sm font-semibold text-ink-secondary">화면을 불러오는 중이에요.</div>
}

function MarketEntry() {
  const location = useLocation()
  const params = new URLSearchParams(location.search)
  if (params.get('lastcall') === '1' && params.get('view') === 'calendar') {
    const date = params.get('date')
    return <Navigate to={`/lastcall?view=calendar${date ? `&date=${encodeURIComponent(date)}` : ''}`} replace />
  }
  return <MarketPage />
}

export default function App() {
  // 알림 클릭이 보낸 이동을 라우터로 받는다. 로그인 화면까지 포함해 모든 라우트가 받아야 해서 여기 둔다.
  useServiceWorkerNavigation()
  // 백바 뒤로가 "바로 앞 항목이 상위 화면인가"를 알도록 라우터 이동을 받아 적는다(`historyTrail`).
  useHistoryTrail()
  return (
    <Suspense fallback={<RouteLoading />}>
      <Routes>
        <Route path="/login" element={<AuthPage mode="login" />} />
        <Route path="/signup" element={<AuthPage mode="signup" />} />
        <Route path="/password-reset" element={<PasswordResetPage />} />
        <Route element={<AppShell />}>
        <Route path="/admin/disputes" element={<AdminDisputesRoute />} />
        <Route path="/admin/disputes/:disputeId" element={<AdminDisputesRoute />} />
        <Route path="/admin/reviews" element={<AdminReviewsRoute />} />
        {!USE_REAL_API && <Route path="/design/admin-disputes" element={<AdminDisputePreview />} />}
        {!USE_REAL_API && <Route path="/design/admin-disputes/:disputeId" element={<AdminDisputePreview />} />}
        <Route path="/" element={<MarketEntry />} />
        <Route path="/lastcall" element={<LastcallPage />} />
        {/* 인기 순위 선반과 같은 근거로 실제 API에서만 연다 — 목업에는 조회수 순위를 지어낼 근거가 없다. */}
        {USE_REAL_API && <Route path="/ranking" element={<RankingPage />} />}
        {/* 홈 두 구획의 전체보기. 인기 순위와 같은 근거로 실제 API에서만 연다 — 목업에는
            조회수·최신 등록 피드를 지어낼 근거가 없고, 홈에서도 그 두 구획은 목업에 없다. */}
        {USE_REAL_API && <Route path="/dutch" element={<DutchListingsPage />} />}
        {USE_REAL_API && <Route path="/recent" element={<RecentListingsPage />} />}
        <Route path="/users/:userId/reviews" element={<SellerReviewsPage />} />
        <Route path="/users/:userId" element={<PublicProfilePage />} />

        <Route path="/tickets/:ticketId" element={USE_REAL_API ? <ApiTicketDetailPage /> : <TicketDetailPage />} />
        <Route path="/performances/:performanceId" element={<PerformanceDetailRoute />} />
        <Route path="/search" element={USE_REAL_API ? <ApiSearchPage /> : <SearchPage />} />
        {/* 챗봇은 실제 API에서만 있다. 목업에는 대화 응답을 만들 근거가 없다. */}
        {USE_REAL_API && <Route path="/search/chat" element={<ChatSearchPage />} />}
        <Route element={<RequireAuth />}>
          <Route path="/checkout/:ticketId" element={<CheckoutRoute />} />
          {/* 결제 확인 중 알림이 여는 결제 상태. 목업에는 결제가 없다. */}
          {USE_REAL_API && <Route path="/payments/:paymentId" element={<PaymentStatusPage />} />}
          <Route path="/tickets/:ticketId/offers" element={<OffersPage />} />
          {/* 가격제안은 구매 관리 안으로 들어갔다. 옛 링크는 그 탭으로 보낸다. */}
          <Route path="/my/offers" element={<Navigate to="/my/purchases?tab=offers" replace />} />
          <Route path="/agents" element={<AgentHomePage />} />
          <Route path="/agents/new" element={USE_REAL_API ? <ApiAgentCreatePage /> : <AgentCreatePage />} />
          {/* 목업 데이터만 있는 화면. 실제 API 모드에서는 라우트를 열지 않는다 — 배포본에 예시 데이터가 보이면 안 된다(2026-09-18). */}
          {!USE_REAL_API && <Route path="/agents/new/chat" element={<AgentChatPage />} />}
          {!USE_REAL_API && <Route path="/agents/:agentId/chat" element={<AgentChatPage />} />}
          {!USE_REAL_API && <Route path="/agents/:agentId/match" element={<AgentMatchPage />} />}
          <Route path="/chat" element={<ChatListPage />} />
          <Route path="/chat/:threadId" element={<ChatRoomPage />} />
          <Route path="/trade/:orderId" element={<TradePage />} />
          <Route path="/trade/:orderId/review" element={<ReviewWritePage />} />
          <Route path="/my/reviews/write" element={<ReviewOrdersPage />} />
          <Route path="/trade/:orderId/dispute" element={<DisputePage />} />
          <Route path="/disputes/:disputeId" element={<DisputeDetailPage />} />
          <Route path="/sell" element={<ApiSellCreatePage />} />
          <Route path="/sell/:listingId/edit" element={<ApiSellCreatePage />} />
          <Route path="/my/listings" element={<MyListingsPage />} />
          {!USE_REAL_API && <Route path="/reverse/new" element={<ReverseSetupPage />} />}
          {!USE_REAL_API && <Route path="/reverse/:id" element={<ReverseAgentPage />} />}
          {!USE_REAL_API && <Route path="/reverse/listings/:id" element={<ReverseDetailPage />} />}
          <Route path="/my" element={<MyHomePage />} />
          <Route path="/my/profile" element={<ProfileEditPage />} />
          <Route path="/my/violations" element={<MyViolationsPage />} />
          <Route path="/my/accounts" element={<SettlementAccountPage />} />
          <Route path="/my/points" element={<PointsPage />} />
          <Route path="/my/wishlist" element={USE_REAL_API ? <ApiWishlistPage /> : <WishlistPage />} />
          <Route path="/my/recent" element={USE_REAL_API ? <ApiRecentViewedPage /> : <RecentViewedPage />} />
          <Route path="/my/reviews" element={<ReviewsPage />} />
          <Route path="/my/purchases" element={<PurchaseHistoryPage />} />
          {/* 판매 화면은 /my/listings 하나다. 예전 경로는 링크·북마크가 남아 있어 보낸다. */}
          <Route path="/my/sales" element={<Navigate to="/my/listings" replace />} />
          <Route path="/my/payments" element={<PaymentMethodsPage />} />
          <Route path="/my/notifications" element={<NotificationSettingsPage />} />
          <Route path="/my/support" element={<SupportCenterPage />} />
          <Route path="/my/disputes" element={<DisputeListPage />} />
          <Route path="/notifications" element={<NotificationsPage />} />
          <Route path="/admin/performance-sync-runs" element={<AdminGate><PerformanceSyncRunsPage /></AdminGate>} />
          <Route path="/admin/performance-seat-zones" element={<AdminGate><AdminSeatZonesPage /></AdminGate>} />
        </Route>
        <Route path="*" element={<NotFoundPage />} />
        </Route>
      </Routes>
    </Suspense>
  )
}
