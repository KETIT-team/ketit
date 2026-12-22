package com.getit.finance;

import com.getit.common.time.Utc;
import com.getit.finance.dto.ReconcileRequest;
import com.getit.payment.PaymentFinalizer;
import com.getit.refund.PenaltyExecutor.PenaltyTransactions;
import com.getit.refund.RefundTransactions;
import com.getit.settlement.SettlementTransactions;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 관리자 판정과 그 기록을 한 트랜잭션으로 묶는다({@code AP-REC-001}).
 *
 * <p>판정을 커밋한 뒤 로그로 남기면 그 사이 서버가 죽었을 때 돈의 결말만 바뀌고 누가 정했는지는 사라진다.
 * 그래서 네 영역의 판정은 여기서 연 트랜잭션에 얹히고, 기록을 쓰지 못하면 판정도 함께 되돌아간다.
 *
 * <p>{@link AdminReconciliationService}와 나눈 이유는 같은 빈 안의 호출에는 {@code @Transactional}이 걸리지 않아서다.
 */
@Component
public class AdminDecisionTransactions {

    private enum Target { PAYMENT, SETTLEMENT, REFUND, PENALTY }

    private final PaymentFinalizer paymentFinalizer;
    private final SettlementTransactions settlementTransactions;
    private final RefundTransactions refundTransactions;
    private final PenaltyTransactions penaltyTransactions;
    private final JdbcClient jdbcClient;

    public AdminDecisionTransactions(
            PaymentFinalizer paymentFinalizer,
            SettlementTransactions settlementTransactions,
            RefundTransactions refundTransactions,
            PenaltyTransactions penaltyTransactions,
            JdbcClient jdbcClient) {
        this.paymentFinalizer = paymentFinalizer;
        this.settlementTransactions = settlementTransactions;
        this.refundTransactions = refundTransactions;
        this.penaltyTransactions = penaltyTransactions;
        this.jdbcClient = jdbcClient;
    }

    /** @return 적용된 판정. 다른 관리자가 먼저 확정했으면 빈 값이고 기록도 없다 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<PaymentFinalizer.AdminDecision> decidePayment(
            Long paymentId, long adminId, ReconcileRequest request) {
        Optional<PaymentFinalizer.AdminDecision> decision =
                paymentFinalizer.decideByAdmin(paymentId, request.succeeded(), Instant.now());
        decision.ifPresent(d -> record(adminId, Target.PAYMENT, paymentId, request.outcome(), request.note()));
        return decision;
    }

    /** @return 이 판정을 적었으면 {@code true}, 다른 관리자가 먼저 확정했으면 {@code false} */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean decideSettlement(Long settlementId, Long operationId, long adminId, ReconcileRequest request) {
        return settlementTransactions.decideByAdmin(settlementId, operationId, request.succeeded())
                && record(adminId, Target.SETTLEMENT, settlementId, request.outcome(), request.note());
    }

    /** @return 이 판정을 적었으면 {@code true}, 다른 관리자가 먼저 확정했으면 {@code false} */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean decideRefund(Long refundId, long adminId, ReconcileRequest request) {
        return refundTransactions.decideByAdmin(refundId, request.succeeded())
                && record(adminId, Target.REFUND, refundId, request.outcome(), request.note());
    }

    /** @return 이 판정을 적었으면 {@code true}, 다른 관리자가 먼저 확정했으면 {@code false} */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean decidePenalty(Long penaltyId, long adminId, ReconcileRequest request) {
        return penaltyTransactions.decideByAdmin(penaltyId, request.succeeded())
                && record(adminId, Target.PENALTY, penaltyId, request.outcome(), request.note());
    }

    /** @return 환불을 다시 열었으면 {@code true}, 다른 관리자가 먼저 열었으면 {@code false} */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean retryRefund(Long refundId, long adminId, String note) {
        return refundTransactions.reopenForRetry(refundId)
                && record(adminId, Target.REFUND, refundId, "RETRY", note);
    }

    /** @return 언제나 {@code true}. 쓰지 못하면 예외가 나가 판정까지 롤백된다 */
    private boolean record(long adminId, Target target, Long targetId, String decision, String note) {
        jdbcClient.sql("""
                        INSERT INTO admin_reconciliation_audit
                            (admin_id, target_type, target_id, decision, note, decided_at)
                        VALUES (:adminId, :targetType, :targetId, :decision, :note, :decidedAt)
                        """)
                .param("adminId", adminId)
                .param("targetType", target.name())
                .param("targetId", targetId)
                .param("decision", decision)
                .param("note", note)
                .param("decidedAt", Utc.toDb(Instant.now()))
                .update();
        return true;
    }
}
