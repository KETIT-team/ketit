package com.getit.finance.dto;

/**
 * 관리자가 손대야 끝나는 환불 한 줄. 정본은 docs/api/trade-api.md §5
 * {@code GET /api/admin/refunds/review-required}다.
 *
 * <p>{@code state}가 {@code UNDER_REVIEW}면 판정, {@code FAILED}면 재시도가 다음 행동이다.
 *
 * <p>{@code orderVersion}과 {@code listingVersion}은 <b>하나만</b> 채운다. 승인 보상 환불은 주문이 없어
 * 매물이 소유 애그리게이트이고, 나머지는 주문이다(§1.6). 둘 다 주면 어느 쪽을 보내야 하는지 화면이 추측하게 된다.
 *
 * @param settlementState 그 주문의 정산 상태. 이미 보낸 정산이 있으면 환불은 판매자 회수와 함께 정해야 한다
 */
public record ReviewRequiredRefundItem(
        Long refundId,
        String state,
        String cause,
        Long orderId,
        String orderStatus,
        Integer orderVersion,
        Long listingId,
        Integer listingVersion,
        String settlementState,
        String performanceTitle,
        Long buyerId,
        String buyerNickname,
        int amount,
        String waitingSince) {
}
