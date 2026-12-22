package com.getit.notify;

import java.util.Map;
import java.util.Optional;

/**
 * 문자 제목 앞에 붙는 사건 식별자(설계 §6.4). 같은 문자가 두 번 와도 "같은 일"임을 알아볼 수 있게
 * {@code ref_id}가 가리키는 대상의 이름표와 번호를 붙인다.
 *
 * <p>{@code ref_id}는 종류마다 가리키는 것이 다르다. 아래 표는 {@code notify(...)} 호출 지점마다
 * 인자를 읽어 확인한 값이다. 표에 없는 종류(주문·분쟁·자동구매·매물을 가리키지 않는 것)는 붙이지 않는다.
 */
final class SmsSubjectLabel {

    private static final Map<String, String> LABELS = Map.ofEntries(
            // 주문 — OrderService: refId = orderId
            Map.entry("ORDER_TICKET_SENT", "주문"),
            Map.entry("ORDER_TICKET_RECEIVED", "주문"),
            Map.entry("ORDER_SELLER_CANCELLED", "주문"),
            // 주문 — OrderConfirmationService: refId = order.getId()
            Map.entry("ORDER_CONFIRMED", "주문"),
            // 주문 — PaymentFinalizer: refId = order.getId()
            Map.entry("PURCHASE_DONE", "주문"),
            Map.entry("SALE_DONE", "주문"),
            // 주문 — SettlementTransactions: refId = settlement.getOrderId()
            Map.entry("SETTLEMENT_PAID", "주문"),
            // 주문 — RefundTransactions: refId = 환불된 주문 id
            Map.entry("REFUND_COMPLETED", "주문"),
            // 주문 — PenaltyExecutor: refId = penalty.getOrderId()
            Map.entry("PENALTY_COMPENSATION", "주문"),
            // 분쟁 — DisputeService: refId = dispute.getId()
            Map.entry("DISPUTE_OPENED", "분쟁"),
            Map.entry("DISPUTE_RESOLVED", "분쟁"),
            // 자동구매 — PaymentFinalizer·ApprovalCompensationService: refId = payment.getAgentId()
            Map.entry("AUTO_PURCHASE_PAYMENT_FAILED", "자동구매"),
            Map.entry("AUTO_PURCHASE_REVIEW_REQUIRED", "자동구매"),
            Map.entry("AUTO_PURCHASE_COMPENSATED", "자동구매"),
            // 자동구매 — AgentExpiryService: refId = agentId
            Map.entry("AUTO_PURCHASE_EXPIRED", "자동구매"),
            // 매물 — PaymentFinalizer·ApprovalCompensationTransactions(수동·제안가): refId = payment.getListingId()
            Map.entry("PURCHASE_ABANDONED", "매물"),
            Map.entry("PURCHASE_COMPENSATED", "매물"),
            Map.entry("PURCHASE_REVIEW_REQUIRED", "매물"));
    // LINKED_ACCOUNT_VERIFIED(LinkedAccountTransactions)는 refId가 연결 계좌 id, PAYMENT_METHOD_REVOKED
    // (PaymentMethodService)는 결제수단 id라 이름표가 없다.

    private SmsSubjectLabel() {
    }

    /** 예: {@code Optional.of("[주문 #123] ")}. 표에 없는 종류이거나 {@code refId}가 없으면 비어 있다. */
    static Optional<String> prefix(String type, Long refId) {
        String label = type == null ? null : LABELS.get(type);
        if (label == null || refId == null) {
            return Optional.empty();
        }
        return Optional.of("[" + label + " #" + refId + "] ");
    }
}
