package com.getit.payment;

import com.getit.common.jpa.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 결제. 스키마 정본은 docs/erd/getit-erd.md, 전이 정본은 §5.3이다.
 *
 * <p>이 행은 <b>체결 시각의 스냅샷</b>이다. 더치 매물의 단가가 그 뒤 더 내려가도 여기 적힌
 * {@code unitPrice}는 바뀌지 않는다({@code AP-MATCH-009}). 스냅샷이 아니면 승인 금액과
 * 주문 금액이 갈라진다.
 *
 * <p>낙관적 잠금 컬럼이 없다. 결제 행의 경합은 {@code version}이 아니라 세 유니크 제약
 * ({@code ux_payment_agent}·{@code ux_payment_provider_idem}·{@code ux_payment_provider_order})과
 * 상태 조건부 갱신이 막는다(ERD §4.2). 결제는 "고쳐 쓰는" 행이 아니라 상태 기계다.
 */
@Entity
@Table(name = "payment")
public class Payment extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "listing_id", nullable = false)
    private Long listingId;

    /** 자동구매만 non-null이며 값은 유일하다({@code ux_payment_agent}). */
    @Column(name = "agent_id")
    private Long agentId;

    @Column(name = "buyer_id", nullable = false)
    private Long buyerId;

    /** 자동구매의 정기결제 카드. 수동·가격제안 결제는 NULL이다. */
    @Column(name = "payment_method_id")
    private Long paymentMethodId;

    @Column(name = "unit_price", nullable = false)
    private int unitPrice;

    @Column(nullable = false)
    private int quantity;

    @Column(name = "shipping_fee", nullable = false)
    private int shippingFee;

    /** 선점할 때 정해진 거래방식({@code ESCROW-AMT-001}). V27 전에 만든 결제만 {@code null}이다. */
    @Column(name = "delivery_method", length = 20)
    private String deliveryMethod;

    @Column(name = "total_amount", nullable = false)
    private int totalAmount;

    @Column(name = "points_used", nullable = false)
    private int pointsUsed;

    /**
     * 토스페이먼츠 호출의 {@code Idempotency-Key}.
     *
     * <p>이 값이 커밋되기 <b>전에는 승인을 발행하지 않는다</b>({@code AP-PAY-002}). 그리고
     * 재시도·재시작은 언제나 같은 값을 재사용한다 — 새로 채번하면 제공자의 멱등 보장이 끊기고
     * 두 번째 승인이 실제로 일어난다.
     *
     * <p>선행 결제가 있어 승인을 미룬 건은 이 값이 {@code null}인 채로 남는다. 지연 승인 재개
     * 스케줄러가 그 집합을 찾는 표지가 바로 이 {@code null}이다.
     */
    @Column(name = "provider_idempotency_key", length = 80)
    private String providerIdempotencyKey;

    /**
     * 제공자에게 넘기는 주문 식별자. 유실 복구의 2차 수단인 주문 조회 키이기도 하다.
     *
     * <p>ERD가 {@code NOT NULL}로 동결해 두었으므로 <b>INSERT 시점에</b> 채번한다. 시퀀스
     * 산문(SEQ-04)은 이 값을 멱등키와 함께 마커 트랜잭션에서 적는 것으로 그렸지만, 컬럼의 정본은
     * ERD이고 두 표현 모두 "승인 발행 전에 커밋된다"는 불변식은 똑같이 만족한다.
     */
    @Column(name = "provider_order_id", nullable = false, length = 64)
    private String providerOrderId;

    /** 승인 성공 시 받는 영구 식별자. 환불(카드 취소)의 대상 키다. */
    @Column(name = "provider_payment_key", length = 200)
    private String providerPaymentKey;

    /** GETIT 자신의 API 계층 멱등성. 매칭이 시작한 자동구매는 HTTP 요청이 없어 NULL이다. */
    @Column(name = "idempotency_key", length = 36)
    private String idempotencyKey;

    @Column(name = "request_fingerprint", length = 64)
    private String requestFingerprint;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private PaymentStatus status;

    /** {@code UNKNOWN}으로 넘어간 시각. 대사 스케줄러가 오래된 것부터 집는 축이다. */
    @Column(name = "unknown_since")
    private Instant unknownSince;

    protected Payment() {
    }

    /** 선점 트랜잭션이 만드는 자동구매 결제. 금액 4종이 여기서 확정된다({@code AP-PAY-001}). */
    public static Payment forAgent(
            Long listingId,
            Long agentId,
            Long buyerId,
            Long paymentMethodId,
            int unitPrice,
            int quantity,
            int shippingFee,
            String deliveryMethod,
            String providerOrderId) {

        Payment payment = new Payment();
        payment.listingId = listingId;
        payment.agentId = agentId;
        payment.buyerId = buyerId;
        payment.paymentMethodId = paymentMethodId;
        payment.unitPrice = unitPrice;
        payment.quantity = quantity;
        payment.shippingFee = shippingFee;
        payment.deliveryMethod = deliveryMethod;
        payment.totalAmount = unitPrice * quantity + shippingFee;
        payment.pointsUsed = 0;
        payment.providerOrderId = providerOrderId;
        payment.status = PaymentStatus.REQUESTED;
        return payment;
    }

    /**
     * 사람이 직접 사는 두 경로(수동구매·제안가 결제)의 결제.
     *
     * <p><b>{@code agentId}가 {@code null}인 것이 자동구매와의 유일한 구조적 차이다.</b>
     * {@code paymentMethodId}는 등록해 둔 카드로 결제하면 사람이 사는 경로에서도 채워진다 —
     * 어느 카드로 청구했는지를 남기는 필드이고({@code TRACE-AP-PAY-010}), 그 값이 있어야
     * 승인 중인 카드의 교체를 막을 수 있다({@code AP-PAY-002},
     * {@code PaymentInProgressReader}). 위젯으로 결제하면 서버가 카드를 모르므로
     * {@code null}이다.
     *
     * <p>그래서 <b>"자동구매인가"를 {@code paymentMethodId}로 판별하면 안 된다.</b> 재개
     * 스케줄러({@code PaymentRepository#findUnissuedBefore})와
     * {@code PaymentOrchestrator#isReadyToAuthorize}는 {@code agentId}로 거른다. 사람이 기다리는
     * 결제를 배경 작업이 나중에 대신 승인해 버리면 구매자가 보지 못한 청구가 생긴다.
     *
     * @param paymentMethodId     등록 카드로 결제할 때의 그 카드. 위젯 경로·포인트 전액이면
     *                            {@code null}
     * @param idempotencyKey      GETIT API 계층의 멱등키. HTTP 요청이 있는 경로라 non-null이다
     * @param requestFingerprint  멱등 레코드가 정리된 뒤에도 같은 요청을 판별하려고 보존한다
     */
    public static Payment forHuman(
            Long listingId,
            Long buyerId,
            Long paymentMethodId,
            int unitPrice,
            int quantity,
            int shippingFee,
            String deliveryMethod,
            int pointsUsed,
            String providerOrderId,
            String idempotencyKey,
            String requestFingerprint) {

        Payment payment = new Payment();
        payment.listingId = listingId;
        payment.buyerId = buyerId;
        payment.paymentMethodId = paymentMethodId;
        payment.unitPrice = unitPrice;
        payment.quantity = quantity;
        payment.shippingFee = shippingFee;
        payment.deliveryMethod = deliveryMethod;
        payment.totalAmount = unitPrice * quantity + shippingFee;
        payment.pointsUsed = pointsUsed;
        payment.providerOrderId = providerOrderId;
        payment.idempotencyKey = idempotencyKey;
        payment.requestFingerprint = requestFingerprint;
        payment.status = PaymentStatus.REQUESTED;
        return payment;
    }

    /** 승인에 실제로 청구할 금액. 포인트는 총액에서 먼저 차감한다(ERD §4.5). */
    public int approvalAmount() {
        return totalAmount - pointsUsed;
    }

    /** 승인 발행 직전에 커밋하는 멱등키. 이미 있으면 <b>절대 덮어쓰지 않는다.</b> */
    public void markProviderIdempotencyKey(String key) {
        if (providerIdempotencyKey == null) {
            providerIdempotencyKey = key;
        }
    }

    /**
     * 성공으로 확정된 결제에 나중에 찾은 {@code paymentKey}를 적는다. 이미 있으면 덮어쓰지 않는다 —
     * 다른 키로 바꾸면 취소가 엉뚱한 결제를 가리킨다.
     *
     * <p>관리자 대사로 성공을 확정하면 키 없이 남는다(제공자 키는 그 명령으로 들어오지 않는다).
     * 환불이 그 결제를 취소하려 할 때 주문 조회로 찾아 여기 적는다.
     */
    public void recordProviderPaymentKey(String providerPaymentKey) {
        if (this.providerPaymentKey == null) {
            this.providerPaymentKey = providerPaymentKey;
        }
    }

    public void succeed(String providerPaymentKey) {
        this.providerPaymentKey = providerPaymentKey;
        this.status = PaymentStatus.SUCCEEDED;
        this.unknownSince = null;
    }

    public void fail() {
        this.status = PaymentStatus.FAILED;
        this.unknownSince = null;
    }

    /** 승인 응답 유실. 실패가 아니라 미확정이며 매물·에이전트는 그대로 둔다. */
    public void markUnknown(Instant now) {
        this.status = PaymentStatus.UNKNOWN;
        if (this.unknownSince == null) {
            this.unknownSince = now;
        }
    }

    public void requireReview() {
        this.status = PaymentStatus.REVIEW_REQUIRED;
    }

    /**
     * 환불로 결제가 상쇄됐다({@code AP-ORDER-007}).
     *
     * <p>사용자가 취소한 것이 아니라 <b>돌려줘서 없어진 것</b>이다. 그래서 노출 상태도
     * "취소됨"이 아니라 {@code OFFSET_BY_REFUND}다.
     */
    public void cancelByRefund() {
        this.status = PaymentStatus.CANCELLED;
    }

    public Long getId() {
        return id;
    }

    public Long getListingId() {
        return listingId;
    }

    public Long getAgentId() {
        return agentId;
    }

    public Long getBuyerId() {
        return buyerId;
    }

    public Long getPaymentMethodId() {
        return paymentMethodId;
    }

    public int getUnitPrice() {
        return unitPrice;
    }

    public int getQuantity() {
        return quantity;
    }

    public int getShippingFee() {
        return shippingFee;
    }

    public String getDeliveryMethod() {
        return deliveryMethod;
    }

    public int getTotalAmount() {
        return totalAmount;
    }

    public int getPointsUsed() {
        return pointsUsed;
    }

    public String getProviderIdempotencyKey() {
        return providerIdempotencyKey;
    }

    public String getProviderOrderId() {
        return providerOrderId;
    }

    public String getProviderPaymentKey() {
        return providerPaymentKey;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRequestFingerprint() {
        return requestFingerprint;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public Instant getUnknownSince() {
        return unknownSince;
    }
}
