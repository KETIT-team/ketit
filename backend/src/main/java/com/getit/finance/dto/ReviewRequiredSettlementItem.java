package com.getit.finance.dto;

/**
 * 확인 대기 정산 한 줄. 정본은 docs/api/trade-api.md §5
 * {@code GET /api/admin/settlements/review-required}다.
 *
 * <p>제공자의 거절 코드와 거래 식별자는 싣지 않는다(§1.8). 관리자가 갈라 봐야 하는 것은 <b>돈이 이미
 * 나갔을 수 있는가</b>이고 그것은 {@link Reason}이 말한다.
 *
 * @param operationRef 마지막 이체 작업의 {@code financial_operation.id}. 보낸 적이 없으면 {@code null}
 * @param orderVersion 대사 명령에 그대로 넣는 stale-read 가드 값(§1.6)
 */
public record ReviewRequiredSettlementItem(
        Long settlementId,
        String state,
        Reason reason,
        Long operationRef,
        Long orderId,
        String orderStatus,
        int orderVersion,
        String performanceTitle,
        Long sellerId,
        String sellerNickname,
        int amount,
        String waitingSince) {

    /** 확인 대기가 된 까닭. 저장된 상태가 아니라 마지막 이체 작업에서 파생한다. */
    public enum Reason {

        /** 보냈지만 결과를 모른다. 이미 나갔을 수 있어 거래 내역 없이 실패로 확정하면 두 번 나간다. */
        RESULT_UNKNOWN,

        /** 은행이 매번 거절했다. 나간 돈이 없다. */
        RETRY_EXHAUSTED,

        /** 보낼 인증 계좌가 없었다. 나간 돈이 없다. */
        ACCOUNT_MISSING;

        /** @param lastTransferStatus 마지막 {@code ACCOUNT_TRANSFER} 작업의 상태. 작업이 없으면 {@code null} */
        public static Reason from(String lastTransferStatus) {
            if (lastTransferStatus == null) {
                return ACCOUNT_MISSING;
            }
            return "FAILED".equals(lastTransferStatus) ? RETRY_EXHAUSTED : RESULT_UNKNOWN;
        }
    }
}
