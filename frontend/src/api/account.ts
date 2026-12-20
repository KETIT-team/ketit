import { apiRequest, toQuery, type Page } from './client'
import type { UserProfile } from './types'

export type LoginResponse = {
  accessToken: string
  refreshToken: string
  tokenType: 'Bearer'
  expiresAt: string
  refreshTokenExpiresAt: string
  userId: number
  role: 'USER' | 'ADMIN'
}

export type LogoutResponse = { loggedOut: true }

export type VerificationPurpose = 'SIGNUP' | 'CHANGE' | 'PASSWORD_RESET'

export type PhoneVerificationIssued = {
  id: number
  /** 사용자가 문자로 보낼 본문 전체. 예: "GETIT 482913" */
  code: string
  /** 문자를 보낼 번호. "1666-3538" */
  sendTo: string
  /** 모바일에서 누르면 본문이 채워진 문자 앱이 열린다 */
  smsUri: string
  /** PC 요청에만 채워진다. data:image/png;base64,... */
  qrCode: string | null
  expiresAt: string
}

export type PhoneCheckResult = {
  verified: boolean
  expiresAt: string
}

export type NotificationItem = {
  id: number
  type: string
  refId: number | null
  title: string
  body: string
  /** 눌렀을 때 열 화면. 서버가 알림을 만들 때 저장한 값이며, 그 전에 저장된 알림은 null이다. */
  path?: string | null
  createdAt: string
  readAt: string | null
}

export type NotificationCategory = 'ALL' | 'TRANSACTION' | 'CHAT'

export type NotificationPage = Page<NotificationItem> & {
  unreadCount: number
  unreadTransactionCount: number
  unreadChatCount: number
}

export const accountApi = {
  /** code는 인증 발급 응답의 코드 원문이다. 티켓 id만으로는 소유를 증명하지 못한다. */
  signup: (body: { email: string; password: string; nickname: string; phoneVerificationId: number; code: string }) =>
    apiRequest<UserProfile>('/api/auth/signup', { method: 'POST', body }),
  /** 비밀번호 재설정. 토큰이 필요 없고 응답 본문도 없다 — 새 비밀번호로 로그인한다. */
  resetPassword: (body: { phoneVerificationId: number; code: string; newPassword: string }) =>
    apiRequest<void>('/api/auth/password-reset', { method: 'POST', body }),
  login: (body: { email: string; password: string }) =>
    apiRequest<LoginResponse>('/api/auth/login', { method: 'POST', body }),
  refresh: (refreshToken: string) =>
    apiRequest<LoginResponse>('/api/auth/refresh', { method: 'POST', body: { refreshToken }, skipAuthRefresh: true }),
  logout: (refreshToken: string) =>
    apiRequest<LogoutResponse>('/api/auth/logout', { method: 'POST', body: { refreshToken }, skipAuthRefresh: true }),
  me: (token: string) => apiRequest<UserProfile>('/api/users/me', { token }),
  updateMe: (token: string, body: { version: number; nickname: string }) =>
    apiRequest<UserProfile>('/api/users/me', { method: 'PATCH', token, body }),
  uploadProfileImage: (token: string, file: File) => {
    const body = new FormData()
    body.append('image', file)
    return apiRequest<{ profileImageUrl: string; version: number }>('/api/users/me/profile-image', { method: 'PUT', token, body })
  },
  deleteProfileImage: (token: string) => apiRequest<void>('/api/users/me/profile-image', { method: 'DELETE', token }),
  /**
   * 인증 발급. purpose가 CHANGE일 때만 토큰과 현재 비밀번호가 필요하다(ACC-PHONE-006) — 가입과
   * 비밀번호 찾기는 로그인 전 경로다. channel은 QR이 필요할 때만 'PC'로 보낸다. QR 발급도 제공자
   * 호출 예산을 쓴다.
   */
  requestPhoneVerification: (
    phoneNumber: string,
    purpose: VerificationPurpose,
    options: { token?: string; channel?: 'MOBILE' | 'PC'; currentPassword?: string } = {},
  ) => apiRequest<PhoneVerificationIssued>('/api/phone-verifications', {
    method: 'POST',
    token: options.token,
    body: {
      phoneNumber,
      purpose,
      ...(options.channel ? { channel: options.channel } : {}),
      ...(purpose === 'CHANGE' && options.currentPassword !== undefined ? { currentPassword: options.currentPassword } : {}),
    },
  }),
  /**
   * 소유 확인. 사용자가 문자를 보낸 뒤 버튼을 누를 때만 호출한다 — 폴링하지 않는다.
   * code는 발급 응답의 코드 원문이며 티켓의 소유 증표다. 틀리면 403이다.
   */
  checkPhoneVerification: (id: number, code: string, options: { token?: string } = {}) =>
    apiRequest<PhoneCheckResult>(`/api/phone-verifications/${id}/check`, {
      method: 'POST', token: options.token, body: { code },
    }),
  notifications: (token: string, options: { unreadOnly?: boolean; category?: NotificationCategory; cursor?: string; limit?: number } = {}) =>
    apiRequest<NotificationPage>(
      `/api/notifications${toQuery(options)}`, { token },
    ),
  readNotification: (token: string, id: number) =>
    apiRequest<{ id: number; readAt: string; unreadCount: number }>(`/api/notifications/${id}/read`, { method: 'POST', token }),
  readAllNotifications: (token: string) =>
    apiRequest<{ unreadCount: number }>('/api/notifications/read-all', { method: 'POST', token }),
  deleteNotification: (token: string, id: number) =>
    apiRequest<{ unreadCount: number }>(`/api/notifications/${id}`, { method: 'DELETE', token }),
  /** 읽은 알림을 모두 알림함에서 숨긴다. 안 읽은 알림은 남는다(ACC-NOTIF-002). */
  deleteReadNotifications: (token: string) =>
    apiRequest<{ deletedCount: number; unreadCount: number }>('/api/notifications/delete-read', { method: 'POST', token }),
  /** VAPID 공개키. 키가 설정되지 않은 환경에서는 빈 문자열이 온다. 토큰이 필요 없다. */
  vapidPublicKey: () => apiRequest<{ publicKey: string }>('/api/push/vapid-public-key'),
  /**
   * 구독 등록. 필드 이름은 브라우저가 주는 그대로다 — 여기서 바꿔 담으면
   * 그 매핑이 또 하나의 계약이 된다.
   */
  registerPushSubscription: (token: string, body: { endpoint: string; p256dh: string; auth: string; installationId: string }) =>
    apiRequest<void>('/api/push/subscriptions', { method: 'POST', token, body }),
  /** 구독 해지. 이미 없는 구독이어도 204다. */
  unregisterPushSubscription: (token: string, endpoint: string) =>
    apiRequest<void>(`/api/push/subscriptions?endpoint=${encodeURIComponent(endpoint)}`, { method: 'DELETE', token }),
  notificationSettings: (token: string) =>
    apiRequest<{ sms: boolean }>('/api/users/me/notification-settings', { token }),
  updateNotificationSettings: (token: string, body: { sms: boolean }) =>
    apiRequest<{ sms: boolean }>('/api/users/me/notification-settings', { method: 'PATCH', token, body }),
}
