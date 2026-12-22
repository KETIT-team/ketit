package com.getit.dispute.dto;

import com.getit.common.time.Kst;
import com.getit.dispute.Dispute;
import com.getit.dispute.DisputeResolution;
import com.getit.dispute.DisputeStatus;
import com.getit.order.Order;
import com.getit.order.dto.ExposedState;
import com.getit.refund.CancellationPenalty;
import com.getit.refund.Refund;
import com.getit.settlement.Settlement;
import java.time.OffsetDateTime;

/**
 * 판정 응답. 정본은 docs/api/trade-api.md §5다.
 *
 * <p>{@code refund}와 {@code settlement} 중 <b>정확히 하나만</b> 채워진다. 판정이 둘 중 하나로만
 * 갈리기 때문이며, 둘 다 채워지는 경우가 생겼다면 그건 결함이다.
 *
 * <p>{@code penalty}는 판매자 귀책 사유의 {@code BUYER_WON}에서만 채워진다({@code ESCROW-PT-004}).
 * 모양은 판매자 취소 응답의 {@code penalty}와 같다 — 같은 {@code cancellation_penalty} 행이다.
 *
 * <p>{@code sanction}은 {@code FALSE_ADJACENCY} 사유의 {@code BUYER_WON}에서만 채워진다.
 * 제재 판단과 실행은 BE-1의 제재 서비스가 하고 여기서는 결과만 싣는다 —
 * {@code user.seller_status}에 직접 쓰지 않는다.
 */
public record ResolveDisputeResponse(
        Long disputeId,
        DisputeStatus status,
        DisputeResolution resolution,
        int version,
        OffsetDateTime resolvedAt,
        OrderSummary order,
        RefundSummary refund,
        SettlementSummary settlement,
        PenaltySummary penalty,
        Object sanction) {

    public static ResolveDisputeResponse of(
            Dispute dispute, Order order, Refund refund, Settlement settlement, CancellationPenalty penalty) {

        return new ResolveDisputeResponse(
                dispute.getId(),
                dispute.getStatus(),
                dispute.getResolution(),
                dispute.getVersion(),
                Kst.at(dispute.getResolvedAt()),
                new OrderSummary(order.getId(), order.getStatus().name(), order.getVersion()),
                refund == null ? null : new RefundSummary(
                        refund.getId(),
                        ExposedState.of(refund.getStatus().name()),
                        refund.getCause().name(),
                        refund.getAmount()),
                settlement == null ? null : new SettlementSummary(
                        settlement.getId(),
                        ExposedState.of(settlement.getStatus().name()),
                        settlement.getAmount()),
                penalty == null ? null : new PenaltySummary(
                        penalty.getId(),
                        ExposedState.of(penalty.getStatus().name()),
                        penalty.getAmount()),
                // 제재 요약의 모양은 BE-1의 제재 서비스가 정한다. 여기서 정하면 정본이 둘이 된다.
                null);
    }

    public record OrderSummary(Long id, String status, int version) {
    }

    public record RefundSummary(Long id, String state, String cause, int amount) {
    }

    public record SettlementSummary(Long id, String state, int amount) {
    }

    public record PenaltySummary(Long id, String status, int amount) {
    }
}
