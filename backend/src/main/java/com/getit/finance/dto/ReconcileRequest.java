package com.getit.finance.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 관리자 대사 명령. 정본은 docs/api/trade-api.md §5다. 네 대사 경로가 같은 본문을 쓴다.
 *
 * <p><b>{@code version}은 잠금이 아니라 stale-read 가드다</b>(§1.6). 관리자가 낡은 화면을 보고
 * 판정하는 것을 막는 값이며, 대상마다 요구 필드가 다르다 — 결제는 {@code listingVersion},
 * 정산은 {@code orderVersion}, 환불은 주문이 있으면 {@code orderVersion}이고 승인 보상
 * 환불이면 {@code listingVersion}이다.
 *
 * <p>두 필드를 {@code @NotNull}로 걸지 않는 이유는 <b>누락이 422가 아니라 400
 * {@code VERSION_REQUIRED}</b>이기 때문이다(§1.4). 어느 쪽이 필요한지는 대상을 읽어야 알 수
 * 있으므로 서비스가 검사한다.
 *
 * @param note 판정 근거. 판정한 관리자와 함께 {@code admin_reconciliation_audit}에 남는다
 */
public record ReconcileRequest(

        Integer listingVersion,

        Integer orderVersion,

        @NotBlank(message = "판정 결과를 선택해 주세요.")
        @Pattern(regexp = "SUCCEEDED|FAILED",
                message = "판정은 SUCCEEDED 또는 FAILED뿐입니다.")
        String outcome,

        @NotBlank(message = "판정 메모를 입력해 주세요.")
        @Size(min = 1, max = 500, message = "판정 메모는 500자 이하로 입력해 주세요.")
        String note) {

    public boolean succeeded() {
        return "SUCCEEDED".equals(outcome);
    }
}
