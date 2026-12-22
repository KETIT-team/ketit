package com.getit.finance;

import com.getit.common.idempotency.Idempotent;
import com.getit.common.page.CursorPage;
import com.getit.common.page.CursorPageRequest;
import com.getit.common.web.QueryParameters;
import com.getit.finance.dto.PaymentReconcileResponse;
import com.getit.finance.dto.PenaltyReconcileResponse;
import com.getit.finance.dto.RefundRetryRequest;
import com.getit.finance.dto.RefundRetryResponse;
import com.getit.finance.dto.ReconcileRequest;
import com.getit.finance.dto.RefundReconcileResponse;
import com.getit.finance.dto.ReviewRequiredPaymentItem;
import com.getit.finance.dto.ReviewRequiredPenaltyItem;
import com.getit.finance.dto.ReviewRequiredRefundItem;
import com.getit.finance.dto.ReviewRequiredSettlementItem;
import com.getit.finance.dto.SettlementReconcileResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관리자 금융 대사 API. 계약의 정본은 docs/api/trade-api.md §5다.
 *
 * <p>{@code /api/admin/**}는 {@code SecurityConfig}가 이미 {@code ADMIN} 역할로 잠갔다.
 * {@code USER} 토큰의 호출은 403이며 여기서 다시 검사하지 않는다.
 *
 * <p>네 대사 경로 모두 {@code Idempotency-Key}가 필수다 — 금전 기록을 확정하는 명령이기
 * 때문이다(§1.6). 목록은 조회라 요구하지 않는다.
 *
 * <p><b>대사는 어떤 경우에도 새 승인·새 이체·새 카드 취소를 발행하지 않는다</b>
 * ({@code AP-REC-001}, {@code AP-ORDER-008}). 네 도메인에 걸쳐 있어 한 클래스에 모았고,
 * 상태 전이 자체는 각 영역의 확정 서비스가 수행한다.
 */
@RestController
@Tag(name = "관리자 대사", description = "확인 대기 결제·정산·환불·페널티의 목록과 판정")
public class AdminReconciliationController {

    private final AdminReconciliationService reconciliationService;
    private final AdminReviewQueueService reviewQueueService;

    public AdminReconciliationController(
            AdminReconciliationService reconciliationService, AdminReviewQueueService reviewQueueService) {
        this.reconciliationService = reconciliationService;
        this.reviewQueueService = reviewQueueService;
    }

    @GetMapping("/api/admin/payments/review-required")
    @Operation(summary = "확인 대기 결제 목록",
            description = "오래 기다린 건이 먼저입니다. 제공자 식별자는 포함되지 않습니다.")
    public CursorPage<ReviewRequiredPaymentItem> reviewRequiredPayments(
            CursorPageRequest page, HttpServletRequest request) {
        QueryParameters.requireOnly(request, "cursor", "limit");
        return reviewQueueService.payments(page);
    }

    @GetMapping("/api/admin/settlements/review-required")
    @Operation(summary = "확인 대기 정산 목록",
            description = "이미 나갔을 수 있는 이체와 나가지 않은 이체를 reason으로 가릅니다.")
    public CursorPage<ReviewRequiredSettlementItem> reviewRequiredSettlements(
            CursorPageRequest page, HttpServletRequest request) {
        QueryParameters.requireOnly(request, "cursor", "limit");
        return reviewQueueService.settlements(page);
    }

    @GetMapping("/api/admin/refunds/review-required")
    @Operation(summary = "확인 대기 환불 목록",
            description = "실패로 확정돼 재시도를 기다리는 환불도 함께 나옵니다.")
    public CursorPage<ReviewRequiredRefundItem> reviewRequiredRefunds(
            CursorPageRequest page, HttpServletRequest request) {
        QueryParameters.requireOnly(request, "cursor", "limit");
        return reviewQueueService.refunds(page);
    }

    @GetMapping("/api/admin/penalties/review-required")
    @Operation(summary = "확인 대기 페널티 목록",
            description = "판매자 카드 청구 결과를 끝내 알 수 없던 건입니다.")
    public CursorPage<ReviewRequiredPenaltyItem> reviewRequiredPenalties(
            CursorPageRequest page, HttpServletRequest request) {
        QueryParameters.requireOnly(request, "cursor", "limit");
        return reviewQueueService.penalties(page);
    }

    @PostMapping("/api/admin/payments/{paymentId}/reconcile")
    @Idempotent(operation = "RECONCILE_PAYMENT", resourceType = "PAYMENT",
            idPathVariable = "paymentId")
    @Operation(summary = "결제 판정",
            description = "정상 성공 또는 정상 실패 전이로만 해소합니다. 새 승인은 발행하지 않습니다.")
    public PaymentReconcileResponse reconcilePayment(
            @PathVariable Long paymentId, @Valid @RequestBody ReconcileRequest request) {
        return reconciliationService.reconcilePayment(paymentId, request);
    }

    @PostMapping("/api/admin/settlements/{settlementId}/reconcile")
    @Idempotent(operation = "RECONCILE_SETTLEMENT", resourceType = "SETTLEMENT",
            idPathVariable = "settlementId")
    @Operation(summary = "정산 판정",
            description = "주문은 CONFIRMED에 머물고 version도 증가하지 않습니다.")
    public SettlementReconcileResponse reconcileSettlement(
            @PathVariable Long settlementId, @Valid @RequestBody ReconcileRequest request) {
        return reconciliationService.reconcileSettlement(settlementId, request);
    }

    @PostMapping("/api/admin/refunds/{refundId}/retry")
    @Idempotent(operation = "RETRY_REFUND", resourceType = "REFUND",
            idPathVariable = "refundId")
    @Operation(summary = "실패 환불 재시도",
            description = "실패로 확정된 환불을 새 멱등키로 다시 엽니다. 카드 취소는 환불 스케줄러가 보냅니다.")
    public RefundRetryResponse retryRefund(
            @PathVariable Long refundId, @Valid @RequestBody RefundRetryRequest request) {
        return reconciliationService.retryRefund(refundId, request);
    }

    @PostMapping("/api/admin/refunds/{refundId}/reconcile")
    @Idempotent(operation = "RECONCILE_REFUND", resourceType = "REFUND",
            idPathVariable = "refundId")
    @Operation(summary = "환불 판정",
            description = "새 카드 취소는 발행하지 않습니다. 성공은 결제를 상쇄로 표시합니다.")
    public RefundReconcileResponse reconcileRefund(
            @PathVariable Long refundId, @Valid @RequestBody ReconcileRequest request) {
        return reconciliationService.reconcileRefund(refundId, request);
    }

    @PostMapping("/api/admin/penalties/{penaltyId}/reconcile")
    @Idempotent(operation = "RECONCILE_PENALTY", resourceType = "PENALTY",
            idPathVariable = "penaltyId")
    @Operation(summary = "페널티 판정",
            description = "판매자 카드를 새로 청구하지 않습니다. 성공이면 구매자에게 포인트를 적립합니다.")
    public PenaltyReconcileResponse reconcilePenalty(
            @PathVariable Long penaltyId, @Valid @RequestBody ReconcileRequest request) {
        return reconciliationService.reconcilePenalty(penaltyId, request);
    }
}
