package com.getit.finance.dto;

/**
 * 확인 대기 페널티 한 줄. 정본은 docs/api/trade-api.md §5
 * {@code GET /api/admin/penalties/review-required}다.
 *
 * @param buyerId      성공으로 확정하면 포인트를 받는 회원({@code ESCROW-PT-003})
 * @param orderVersion 대사 명령에 그대로 넣는 stale-read 가드 값(§1.6)
 */
public record ReviewRequiredPenaltyItem(
        Long penaltyId,
        String state,
        Long orderId,
        String orderStatus,
        int orderVersion,
        String performanceTitle,
        Long sellerId,
        String sellerNickname,
        Long buyerId,
        String buyerNickname,
        int amount,
        String waitingSince) {
}
