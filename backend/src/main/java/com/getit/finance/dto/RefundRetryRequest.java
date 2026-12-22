package com.getit.finance.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 실패로 확정된 환불의 재시도 명령. 정본은 docs/api/trade-api.md §5다.
 *
 * <p>{@code version} 규칙은 {@link ReconcileRequest}와 같다 — 주문이 있으면 {@code orderVersion},
 * 승인 보상 환불이면 {@code listingVersion}이고, 누락은 400 {@code VERSION_REQUIRED}다.
 *
 * @param note 재시도를 승인한 근거(취소 거절 사유가 해소된 확인). {@code admin_reconciliation_audit}에 남는다
 */
public record RefundRetryRequest(

        Integer listingVersion,

        Integer orderVersion,

        @NotBlank(message = "재시도 근거를 입력해 주세요.")
        @Size(min = 1, max = 500, message = "재시도 근거는 500자 이하로 입력해 주세요.")
        String note) {
}
