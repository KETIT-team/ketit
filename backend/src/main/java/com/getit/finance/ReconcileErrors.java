package com.getit.finance;

import com.getit.common.error.ApiException;
import org.springframework.http.HttpStatus;

/**
 * 관리자 대사의 도메인 오류. 정본은 docs/api/trade-api.md §5다.
 *
 * <p>{@code VERSION_REQUIRED}·{@code VERSION_CONFLICT}는 {@code ErrorCode}에 이미 있으므로
 * 여기서 다시 만들지 않는다. 대상별 "없다"와 "대사 대상이 아니다"만 둔다.
 */
public final class ReconcileErrors {

    private ReconcileErrors() {
    }

    public static ApiException paymentNotFound() {
        return ApiException.of(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND", "결제를 찾을 수 없습니다.");
    }

    /** {@code REVIEW_REQUIRED}가 아닌 결제. 관리자도 다른 상태를 임의로 바꾸지 않는다. */
    public static ApiException paymentNotReviewable() {
        return ApiException.of(HttpStatus.CONFLICT, "PAYMENT_NOT_REVIEWABLE",
                "확인 대기 상태인 결제만 판정할 수 있습니다.");
    }

    public static ApiException settlementNotFound() {
        return ApiException.of(HttpStatus.NOT_FOUND, "SETTLEMENT_NOT_FOUND", "정산을 찾을 수 없습니다.");
    }

    public static ApiException settlementNotReviewable() {
        return ApiException.of(HttpStatus.CONFLICT, "SETTLEMENT_NOT_REVIEWABLE",
                "확인 대기 상태인 정산만 판정할 수 있습니다.");
    }

    public static ApiException refundNotFound() {
        return ApiException.of(HttpStatus.NOT_FOUND, "REFUND_NOT_FOUND", "환불을 찾을 수 없습니다.");
    }

    public static ApiException refundNotRetryable() {
        return ApiException.of(HttpStatus.CONFLICT, "REFUND_NOT_RETRYABLE",
                "실패로 확정된 환불만 다시 시도할 수 있습니다.");
    }

    public static ApiException refundNotReviewable() {
        return ApiException.of(HttpStatus.CONFLICT, "REFUND_NOT_REVIEWABLE",
                "확인 대기 상태인 환불만 판정할 수 있습니다.");
    }

    public static ApiException penaltyNotFound() {
        return ApiException.of(HttpStatus.NOT_FOUND, "PENALTY_NOT_FOUND", "페널티를 찾을 수 없습니다.");
    }

    public static ApiException penaltyNotReviewable() {
        return ApiException.of(HttpStatus.CONFLICT, "PENALTY_NOT_REVIEWABLE",
                "확인 대기 상태인 페널티만 판정할 수 있습니다.");
    }
}
