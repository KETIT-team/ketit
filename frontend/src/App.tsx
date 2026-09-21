import { Route, Routes } from 'react-router'
import RequireAuth from './auth/RequireAuth'
import AdminDisputesRoute, { AdminGate } from './features/admin-disputes/Pages'
import AdminDisputePreview from './features/admin-disputes/PreviewPage'
import CardVariantsPreview from './pages/CardVariantsPreview'
import ChatSearchPage from './pages/ChatSearchPage'
import AppShell from './AppShell/AppShell'
import AgentChatPage from './pages/AgentChatPage'
import AgentCreatePage from './pages/AgentCreatePage'
import ApiAgentCreatePage from './pages/ApiAgentCreatePage'
import ApiAgentListPage from './pages/ApiAgentListPage'
import AgentListPage from './pages/AgentListPage'
import AgentMatchPage from './pages/AgentMatchPage'
import ChatListPage from './pages/ChatListPage'
import ChatRoomPage from './pages/ChatRoomPage'
import CheckoutRoute from './pages/CheckoutRoute'
import OffersPage from './pages/OffersPage'
import DisputePage from './pages/DisputePage'
import DisputeDetailPage from './pages/DisputeDetailPage'
import MarketPage from './pages/MarketPage'
import LastcallPage from './pages/LastcallPage'
import SearchPage from './pages/SearchPage'
import ApiSearchPage from './pages/ApiSearchPage'
import ApiSellCreatePage from './pages/ApiSellCreatePage'
import MyListingsPage from './pages/MyListingsPage'
import { USE_REAL_API } from './config/runtime'
import TicketDetailPage from './pages/TicketDetailPage'
import ApiTicketDetailPage from './pages/ApiTicketDetailPage'
import PerformanceDetailRoute from './pages/PerformanceDetailRoute'
import PerformanceSyncRunsPage from './pages/PerformanceSyncRunsPage'
import TradePage from './pages/TradePage'
import AuthPage from './pages/AuthPage'
import PasswordResetPage from './pages/PasswordResetPage'
import AddressManagePage from './pages/my/AddressManagePage'
import MyHomePage from './pages/my/MyHomePage'
import PointsPage from './pages/my/PointsPage'
import MyViolationsPage from './pages/my/MyViolationsPage'
import PublicProfilePage from './pages/PublicProfilePage'
import NotificationSettingsPage from './pages/my/NotificationSettingsPage'
import NotificationsPage from './pages/NotificationsPage'
import StubPage from './pages/StubPage'
import NotFoundPage from './pages/NotFoundPage'
import PaymentMethodsPage from './pages/my/PaymentMethodsPage'
import ProfileEditPage from './pages/my/ProfileEditPage'
import PurchaseHistoryPage from './pages/my/PurchaseHistoryPage'
import ApiRecentViewedPage from './pages/my/ApiRecentViewedPage'
import RecentViewedPage from './pages/my/RecentViewedPage'
import ReviewsPage from './pages/my/ReviewsPage'
import ReviewWritePage from './pages/ReviewWritePage'
import ReviewOrdersPage from './pages/ReviewOrdersPage'
import SellerReviewsPage from './pages/SellerReviewsPage'
import SalesHistoryPage from './pages/my/SalesHistoryPage'
import SupportCenterPage from './pages/my/SupportCenterPage'
import ApiWishlistPage from './pages/my/ApiWishlistPage'
import WishlistPage from './pages/my/WishlistPage'
import ReverseAgentPage from './pages/reverse/ReverseAgentPage'
import ReverseDetailPage from './pages/reverse/ReverseDetailPage'
import ReverseSetupPage from './pages/reverse/ReverseSetupPage'

export default function App() {
  return (
    <Routes>
      <Route path="/login" element={<AuthPage mode="login" />} />
      <Route path="/signup" element={<AuthPage mode="signup" />} />
      <Route path="/password-reset" element={<PasswordResetPage />} />
      <Route element={<AppShell />}>
        <Route path="/admin/disputes" element={<AdminDisputesRoute />} />
        <Route path="/admin/disputes/:disputeId" element={<AdminDisputesRoute />} />
        {!USE_REAL_API && <Route path="/design/cards" element={<CardVariantsPreview />} />}
        {!USE_REAL_API && <Route path="/design/admin-disputes" element={<AdminDisputePreview />} />}
        {!USE_REAL_API && <Route path="/design/admin-disputes/:disputeId" element={<AdminDisputePreview />} />}
        <Route path="/" element={<MarketPage />} />
        <Route path="/lastcall" element={<LastcallPage />} />
        <Route path="/users/:userId/reviews" element={<SellerReviewsPage />} />
        <Route path="/users/:userId" element={<PublicProfilePage />} />

        <Route path="/tickets/:ticketId" element={USE_REAL_API ? <ApiTicketDetailPage /> : <TicketDetailPage />} />
        <Route path="/performances/:performanceId" element={<PerformanceDetailRoute />} />
        <Route path="/search" element={USE_REAL_API ? <ApiSearchPage /> : <SearchPage />} />
        {/* 목업에서도 상단 진입점은 유효하다. 응답을 꾸미지 않고 사용 환경을 안내한다. */}
        <Route path="/search/chat" element={USE_REAL_API ? <ChatSearchPage /> : <div className="grid gap-3"><h1 className="sr-only">AI 챗봇</h1><p className="text-sm text-ink-secondary">AI 티켓 검색은 실제 서비스 연결 환경에서 사용할 수 있어요. 거래 상대방과의 대화는 하단 채팅 메뉴를 이용해주세요.</p></div>} />
        <Route element={<RequireAuth />}>
          <Route path="/checkout/:ticketId" element={<CheckoutRoute />} />
          <Route path="/tickets/:ticketId/offers" element={<OffersPage />} />
          <Route path="/my/offers" element={<OffersPage />} />
          <Route path="/agents" element={USE_REAL_API ? <ApiAgentListPage /> : <AgentListPage />} />
          <Route path="/agents/new" element={USE_REAL_API ? <ApiAgentCreatePage /> : <AgentCreatePage />} />
          <Route path="/agents/new/chat" element={<AgentChatPage />} />
          <Route path="/agents/:agentId/chat" element={<AgentChatPage />} />
          <Route path="/agents/:agentId/match" element={<AgentMatchPage />} />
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
          <Route path="/reverse/new" element={<ReverseSetupPage />} />
          <Route path="/reverse/:id" element={<ReverseAgentPage />} />
          <Route path="/reverse/listings/:id" element={<ReverseDetailPage />} />
          <Route path="/my" element={<MyHomePage />} />
          <Route path="/my/profile" element={<ProfileEditPage />} />
          <Route path="/my/violations" element={<MyViolationsPage />} />
          <Route path="/my/accounts" element={<StubPage title="정산 계좌" note="계좌 관리 화면은 준비 중입니다." />} />
          <Route path="/my/points" element={<PointsPage />} />
          <Route path="/my/wishlist" element={USE_REAL_API ? <ApiWishlistPage /> : <WishlistPage />} />
          <Route path="/my/recent" element={USE_REAL_API ? <ApiRecentViewedPage /> : <RecentViewedPage />} />
          <Route path="/my/reviews" element={<ReviewsPage />} />
          <Route path="/my/purchases" element={<PurchaseHistoryPage />} />
          <Route path="/my/sales" element={<SalesHistoryPage />} />
          <Route path="/my/addresses" element={<AddressManagePage />} />
          <Route path="/my/payments" element={<PaymentMethodsPage />} />
          <Route path="/my/notifications" element={<NotificationSettingsPage />} />
          <Route path="/my/support" element={<SupportCenterPage />} />
          <Route path="/notifications" element={<NotificationsPage />} />
          <Route path="/admin/performance-sync-runs" element={<AdminGate><PerformanceSyncRunsPage /></AdminGate>} />
        </Route>
        <Route path="*" element={<NotFoundPage />} />
      </Route>
    </Routes>
  )
}
