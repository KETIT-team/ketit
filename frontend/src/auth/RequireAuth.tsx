import { Navigate, Outlet, useLocation } from 'react-router'
import { useAuth } from './AuthProvider'

export default function RequireAuth() {
  const { token, loading, signedOut } = useAuth()
  const location = useLocation()
  if (loading) return <main className="auth-status" aria-live="polite">사용자 정보를 불러오는 중입니다.</main>
  // 직접 로그아웃했으면 홈으로 — 보던 주소를 들고 가면 다음에 로그인한 다른 계정이 그 화면으로 간다.
  if (!token && signedOut) return <Navigate to="/" replace />
  if (!token) return <Navigate to="/login" replace state={{ from: `${location.pathname}${location.search}` }} />
  return <Outlet />
}
