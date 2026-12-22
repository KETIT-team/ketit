package com.getit.finance.dto;

/**
 * 페널티 대사 결과. 정본은 docs/api/trade-api.md §5
 * {@code POST /api/admin/penalties/{penaltyId}/reconcile}다.
 *
 * <p>{@code order}는 상태도 {@code version}도 그대로다 — 페널티는 환불·주문과 독립이고
 * ({@code ESCROW-PT-001}) {@code orderVersion}은 확인에만 쓰는 값이다.
 */
public record PenaltyReconcileResponse(
        Long penaltyId,
        String state,
        int amount,
        AggregateRef order,
        String completedAt) {
}
