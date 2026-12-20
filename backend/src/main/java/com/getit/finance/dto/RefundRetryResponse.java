package com.getit.finance.dto;

/**
 * 환불 재시도 결과. 카드 취소는 이 응답 뒤 환불 스케줄러가 새 멱등키로 보낸다.
 *
 * @param state 다시 연 뒤의 상태. 언제나 {@code REQUESTED}다
 * @param requestedAt 다시 연 시각(KST)
 */
public record RefundRetryResponse(
        Long refundId,
        String state,
        String cause,
        int amount,
        AggregateRef order,
        AggregateRef listing,
        String requestedAt) {
}
