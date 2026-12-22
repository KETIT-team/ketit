package com.getit.finance.dto;

/**
 * 확인 대기 결제 한 줄. 정본은 docs/api/trade-api.md §5
 * {@code GET /api/admin/payments/review-required}다.
 *
 * <p>{@code path}는 원인 분류가 아니라 표시용 구분이다 — 토스페이먼츠 전환 이후 자동·수동·제안
 * 세 경로가 모두 같은 대사 경로를 쓴다.
 *
 * <p><b>{@code operationRef}가 없다.</b> {@code payment}는 {@code financial_operation}을 쓰지
 * 않는다(§1.7). {@code provider_idempotency_key}·{@code provider_order_id}·
 * {@code provider_payment_key}는 어떤 응답에도 넣지 않는다(§1.8).
 *
 * @param listingVersion 대사 명령에 그대로 넣는 stale-read 가드 값(§1.6)
 */
public record ReviewRequiredPaymentItem(
        Long paymentId,
        String state,
        String path,
        String performanceTitle,
        Long buyerId,
        String buyerNickname,
        Long listingId,
        String listingStatus,
        Integer listingVersion,
        Long agentId,
        String agentStatus,
        int unitPrice,
        int quantity,
        int shippingFee,
        int totalAmount,
        String unknownSince) {
}
