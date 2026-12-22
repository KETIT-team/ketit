package com.getit.refund;

import com.getit.common.jpa.BaseTimeEntity;
import com.getit.payment.PaymentStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 판매자 페널티. 정본은 {@code ESCROW-PT-001~004}이다.
 *
 * <p>판매자가 티켓 전송 전에 취소하면 <b>항상</b> 총액의 10%를 판매자 카드로 청구하고, 그 청구가
 * {@code SUCCEEDED}로 확정되는 순간 전액을 구매자에게 포인트로 적립한다. 판매자 귀책 사유의 분쟁에서
 * 환불이 승인될 때도 같은 행을 만든다({@code ESCROW-PT-004}) — 테이블 이름에 "취소"가 남은 것은 그
 * 규칙이 나중에 붙어서다.
 *
 * <p><b>이 청구의 성패가 구매자 환불을 막지 않는다</b>({@code ESCROW-PT-001}). 환불이 먼저
 * 확정된 뒤 별도로 진행되며, 실패해도 응답의 HTTP 상태에 영향을 주지 않고
 * {@code penalty.status}로만 드러난다.
 *
 * <p>상태 어휘를 {@link PaymentStatus}와 공유한다(ERD의 명시). 이것도 카드 승인이므로 유실
 * 복구 사다리가 똑같다 — 같은 멱등키 재시도, 그래도 판별 불가면 {@code REVIEW_REQUIRED}
 * ({@code ESCROW-PT-002}). 새 메커니즘을 만들지 않는다.
 */
@Entity
@Table(name = "cancellation_penalty")
public class CancellationPenalty extends BaseTimeEntity {

    /** 총액 대비 페널티 비율. 원 단위 내림이다. */
    private static final double RATE = 0.1;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Column(name = "seller_id", nullable = false)
    private Long sellerId;

    @Column(nullable = false)
    private int amount;

    @Column(name = "provider_idempotency_key", length = 80)
    private String providerIdempotencyKey;

    @Column(name = "provider_payment_key", length = 64)
    private String providerPaymentKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private PaymentStatus status;

    protected CancellationPenalty() {
    }

    /** {@code floor(total_amount × 0.1)}. 총액이 아무리 작아도 청구 자체를 건너뛰지 않는다. */
    public static int amountFor(int totalAmount) {
        return (int) Math.floor(totalAmount * RATE);
    }

    public static CancellationPenalty requested(
            Long orderId, Long sellerId, int totalAmount, String providerIdempotencyKey) {

        CancellationPenalty penalty = new CancellationPenalty();
        penalty.orderId = orderId;
        penalty.sellerId = sellerId;
        penalty.amount = amountFor(totalAmount);
        penalty.providerIdempotencyKey = providerIdempotencyKey;
        penalty.status = PaymentStatus.REQUESTED;
        return penalty;
    }

    public void succeed(String providerPaymentKey) {
        this.providerPaymentKey = providerPaymentKey;
        this.status = PaymentStatus.SUCCEEDED;
    }

    public void fail() {
        this.status = PaymentStatus.FAILED;
    }

    public void markUnknown() {
        this.status = PaymentStatus.UNKNOWN;
    }

    public void requireReview() {
        this.status = PaymentStatus.REVIEW_REQUIRED;
    }

    /**
     * 승인 발행 전에 커밋하는 멱등키. 이미 있으면 <b>절대 덮어쓰지 않는다.</b>
     *
     * <p>재시도가 새 키를 쓰면 제공자의 멱등 보장이 끊겨 판매자에게 두 번 청구된다 —
     * 자동구매 승인과 같은 사다리다({@code ESCROW-PT-002}).
     */
    public void markIdempotencyKey(String key) {
        if (providerIdempotencyKey == null) {
            providerIdempotencyKey = key;
        }
    }

    public Long getId() {
        return id;
    }

    public Long getOrderId() {
        return orderId;
    }

    public Long getSellerId() {
        return sellerId;
    }

    public int getAmount() {
        return amount;
    }

    public String getProviderIdempotencyKey() {
        return providerIdempotencyKey;
    }

    public String getProviderPaymentKey() {
        return providerPaymentKey;
    }

    public PaymentStatus getStatus() {
        return status;
    }
}
