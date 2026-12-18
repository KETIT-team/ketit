import type { SellerStatus } from '../../api/types'

/** 판매 상태를 화면에 쓰는 말. 공개 프로필과 관리자 분쟁 화면이 같은 말을 쓴다(값 정의는 ERD §3 `user.seller_status`). */
export const sellerStatusLabels: Record<SellerStatus, string> = { ACTIVE: '판매 가능', TEMPORARILY_SUSPENDED: '일시 판매 정지', PERMANENTLY_SUSPENDED: '영구 판매 정지' }
