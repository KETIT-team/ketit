package com.getit.billing;

import java.util.Set;

/**
 * "돈이 움직이지 않았다"고 단정해도 되는 토스 오류 코드. 분류 규칙은 trade-api.md §4.3이다.
 *
 * <p><b>여기 없는 코드는 전부 판별 불가({@code UNKNOWN})다.</b> 상태코드가 4xx라는 것만으로는
 * 거절인지 알 수 없다. 토스는 {@code ALREADY_PROCESSED_PAYMENT}(이미 승인됨)와
 * {@code IDEMPOTENT_REQUEST_PROCESSING}(같은 요청이 아직 처리 중)도 4xx로 준다. 이걸 거절로 읽으면
 * 돈이 빠진 결제의 매물이 다시 팔린다.
 *
 * <p>그래서 막을 코드가 아니라 <b>믿을 코드를 적는다.</b> 토스가 코드를 새로 만들어도 사람이 한 번 더
 * 확인할 뿐이고, 되돌릴 수 없는 쪽으로는 넘어가지 않는다. 코드를 더할 때는 그 응답이 왔을 때 카드가
 * 긁히지 않았다는 것을 문서에서 확인한다.
 *
 * <p>출처: {@code https://docs.tosspayments.com/reference/error-codes}의 결제 승인·카드 자동결제 승인·
 * 결제 취소·결제 조회 목록(2026-12-17 확인).
 */
final class TossDeclineCodes {

    /** 승인·확정의 거절. 카드사·은행·토스가 결제하지 않기로 한 경우다. */
    static final Set<String> APPROVAL = Set.of(
            // 카드 자체의 문제
            "INVALID_REJECT_CARD", "INVALID_CARD_EXPIRATION", "INVALID_STOPPED_CARD",
            "INVALID_CARD_LOST_OR_STOLEN", "INVALID_CARD_NUMBER", "NOT_SUPPORTED_CARD_TYPE",
            "NOT_REGISTERED_CARD_COMPANY",
            // 카드사·은행의 거절
            "REJECT_CARD_PAYMENT", "REJECT_CARD_COMPANY", "REJECT_ACCOUNT_PAYMENT",
            "REJECT_TOSSPAY_INVALID_ACCOUNT", "RESTRICTED_TRANSFER_ACCOUNT",
            "INVALID_ACCOUNT_INFO_RE_REGISTER", "INVALID_PASSWORD", "KYC_BLOCKED", "FDS_ERROR",
            "NOT_AVAILABLE_PAYMENT", "NOT_AVAILABLE_BANK",
            // 한도
            "EXCEED_MAX_DAILY_PAYMENT_COUNT", "EXCEED_MAX_PAYMENT_AMOUNT",
            "EXCEED_MAX_MONTHLY_PAYMENT_AMOUNT", "EXCEED_MAX_ONE_DAY_AMOUNT",
            "EXCEED_MAX_ONE_DAY_WITHDRAW_AMOUNT", "EXCEED_MAX_ONE_TIME_WITHDRAW_AMOUNT",
            "EXCEED_MAX_AMOUNT", "EXCEED_MAX_AUTH_COUNT", "BELOW_MINIMUM_AMOUNT",
            // 할부·포인트 조건
            "EXCEED_MAX_CARD_INSTALLMENT_PLAN", "INVALID_CARD_INSTALLMENT_PLAN",
            "NOT_SUPPORTED_INSTALLMENT_PLAN_CARD_OR_MERCHANT",
            "NOT_SUPPORTED_MONTHLY_INSTALLMENT_PLAN", "NOT_ALLOWED_POINT_USE",
            // 결제 인증이 없거나 시간이 지났다
            "NOT_FOUND_PAYMENT_SESSION", "INVALID_BILL_KEY_REQUEST", "NOT_MATCHES_CUSTOMER_KEY");

    /**
     * 취소의 거절. 카드 결제가 그대로 살아 있는 경우만이다.
     *
     * <p>{@code ALREADY_CANCELED_PAYMENT}·{@code ALREADY_REFUND_PAYMENT}를 넣지 않는다. 돈이 이미
     * 돌아갔다는 뜻이라 "환불 실패"와 정반대다.
     */
    static final Set<String> CANCEL = Set.of(
            "NOT_CANCELABLE_PAYMENT", "NOT_CANCELABLE_AMOUNT", "NOT_CANCELABLE_PAYMENT_FOR_DORMANT_USER",
            "EXCEED_MAX_REFUND_DUE", "EXCEED_CANCEL_LIMIT", "REFUND_REJECTED");

    /** 조회의 "없음". 승인이 있었다면 토스가 그 주문을 갖고 있으므로 승인된 적이 없다는 뜻이다. */
    static final Set<String> LOOKUP = Set.of("NOT_FOUND_PAYMENT");

    private TossDeclineCodes() {
    }
}
