package com.getit.settlement;

import com.getit.common.jpa.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 판매자 정산. 스키마 정본은 docs/erd/getit-erd.md, 전이 정본은 §5.5다.
 *
 * <p><b>이 경계만 SSAFY 금융망이다.</b> 카드 결제·환불은 토스페이먼츠지만 판매자에게 나가는
 * 이체는 여전히 SSAFY다. 그래서 여기에는 {@code institution_tx_id}와
 * {@code provider_request_started_at} 같은 SSAFY 전용 컬럼이 있다 — 그쪽에는 토스 같은
 * 멱등 보장이 없어서 마커를 커밋하고 조회로 복구해야 한다.
 *
 * <p><b>행이 생기는 것과 이체가 나가는 것은 별개다.</b> 구매확정은 공연 전에도 할 수 있지만
 * 이체는 공연 시작 +24시간 전에 실행하지 않는다({@code ESCROW-STATE-009}). 이 행은
 * {@code S15P21B105-46}이 만들고, 이체 실행은 {@code S15P21B105-49}가 한다.
 */
@Entity
@Table(name = "settlement")
public class Settlement extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Column(name = "seller_id", nullable = false)
    private Long sellerId;

    /**
     * 판매자의 인증 계좌. {@code NOT NULL}이다.
     *
     * <p>매물 등록 자체가 인증 계좌를 전제하므로({@code LIST-REG-007}) 확정 시점에 바로 채워지고,
     * 계좌를 기다리며 보류되는 경우가 없다(2026-09-01 개정).
     */
    @Column(name = "linked_account_id", nullable = false)
    private Long linkedAccountId;

    /** {@code order.total_amount} 전액. 상품금액 + 배송비이고 플랫폼 수수료는 0원이다. */
    @Column(nullable = false)
    private int amount;

    /**
     * 이체 요약 텍스트에 실어 보내는 상관 키.
     *
     * <p>SSAFY 응답이 유실됐을 때 계좌 거래 내역에서 원거래를 찾는 유일한 단서다
     * ({@code AP-ORDER-004}·{@code AP-ORDER-008}).
     */
    @Column(name = "provider_request_id", nullable = false, length = 36)
    private String providerRequestId;

    /** SSAFY 기관거래고유번호. 요청마다 새로 채번하는 20자리다. */
    @Column(name = "institution_tx_id", nullable = false, length = 20)
    private String institutionTxId;

    @Column(name = "provider_transaction_id", length = 32)
    private String providerTransactionId;

    /**
     * 이체를 실제로 발행한 시각.
     *
     * <p><b>non-null이면 두 번째 이체를 발행하지 않는다.</b> SSAFY 경계에는 토스 같은 멱등
     * 보장이 없으므로, 이 마커가 이중 이체를 막는 유일한 장치다. 그래서 세터를 두지 않고
     * {@link SettlementRepository#claimForTransfer}의 조건부 UPDATE로만 적는다.
     *
     * <p>이 값이 non-null이면 분쟁 접수도 막힌다({@code SETTLEMENT_ALREADY_TRANSFERRED}) —
     * 판매자에게 나간 돈을 되찾을 수단이 없기 때문이다.
     */
    @Column(name = "provider_request_started_at")
    private java.time.Instant providerRequestStartedAt;

    /**
     * 마지막 이체 실패의 제공자 거절 코드. 재시도 주체를 가른다({@link SettlementPolicy#isSellerFixable}).
     * 다시 보낼 때 지우지 않는다 — 다음 실패가 덮어쓸 때까지 직전 실패의 근거로 남긴다.
     */
    @Column(name = "failure_code", length = 10)
    private String failureCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private SettlementStatus status;

    protected Settlement() {
    }

    /** 구매확정 트랜잭션이 만드는 정산 요청. 이체는 아직 나가지 않는다. */
    public static Settlement requested(
            Long orderId, Long sellerId, Long linkedAccountId, int amount,
            String providerRequestId, String institutionTxId) {

        Settlement settlement = new Settlement();
        settlement.orderId = orderId;
        settlement.sellerId = sellerId;
        settlement.linkedAccountId = linkedAccountId;
        settlement.amount = amount;
        settlement.providerRequestId = providerRequestId;
        settlement.institutionTxId = institutionTxId;
        settlement.status = SettlementStatus.REQUESTED;
        return settlement;
    }

    public void succeed(String providerTransactionId) {
        this.providerTransactionId = providerTransactionId;
        this.status = SettlementStatus.SUCCEEDED;
    }

    /** 이체 없이 끝났다 — 분쟁 환불로 닫거나 관리자가 실패로 확정했다. 제공자 코드가 없다. */
    public void fail() {
        fail(null);
    }

    public void fail(String failureCode) {
        this.failureCode = failureCode;
        this.status = SettlementStatus.FAILED;
    }

    /** 응답을 잃었다. <b>재이체하지 않는다</b> — 조회로만 대사한다. */
    public void markUnknown() {
        this.status = SettlementStatus.UNKNOWN;
    }

    public void requireReview() {
        this.status = SettlementStatus.REVIEW_REQUIRED;
    }

    /**
     * 자동 재시도를 위해 다시 대기 상태로 돌린다({@code AP-ORDER-008}).
     *
     * <p>발행 표시도 함께 지운다 — 그래야 다음 스캔이 집어 가고 <b>새 마커·새
     * 기관거래고유번호</b>로 이체가 나간다. 원 요청을 재전송하는 것이 아니다.
     */
    public void reopenForRetry() {
        this.status = SettlementStatus.REQUESTED;
        this.providerRequestStartedAt = null;
    }

    public Long getId() {
        return id;
    }

    public Long getOrderId() {
        return orderId;
    }

    public String getFailureCode() {
        return failureCode;
    }

    public Long getSellerId() {
        return sellerId;
    }

    public Long getLinkedAccountId() {
        return linkedAccountId;
    }

    public int getAmount() {
        return amount;
    }

    public String getProviderRequestId() {
        return providerRequestId;
    }

    public String getInstitutionTxId() {
        return institutionTxId;
    }

    public String getProviderTransactionId() {
        return providerTransactionId;
    }

    public java.time.Instant getProviderRequestStartedAt() {
        return providerRequestStartedAt;
    }

    public SettlementStatus getStatus() {
        return status;
    }
}
