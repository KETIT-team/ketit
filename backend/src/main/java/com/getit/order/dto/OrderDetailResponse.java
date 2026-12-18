package com.getit.order.dto;

import com.getit.order.Order;
import com.getit.order.OrderContextReader;
import com.getit.order.OrderStatus;
import com.getit.payment.Payment;
import com.getit.refund.Refund;
import com.getit.settlement.Settlement;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 주문 상세. 정본은 docs/api/trade-api.md §4다. 세 결제 경로가 같은 표현을 쓴다.
 *
 * <h2>역할에 따라 다르게 보인다</h2>
 * <ul>
 *   <li>{@code settlement}는 <b>판매자와 관리자</b>에게만 보인다. 구매자가 판매자의 정산
 *       진행 상황을 알 이유가 없다.</li>
 *   <li>{@code refund}는 <b>구매자와 관리자</b>에게만 보인다.</li>
 *   <li>{@code allowedActions}는 요청자 역할로 필터한다 — 판매자에게 {@code CONFIRM}을
 *       보여주면 누를 수 없는 버튼이 생긴다.</li>
 * </ul>
 *
 * <p>비노출: 빌링키·제공자 멱등키·주문 식별자·결제 키·취소 키, SSAFY 경계의 기관거래고유번호·
 * 내부 요청 ID·제공자 거래 식별자. <b>어떤 역할에도</b> 내보내지 않는다.
 *
 * @param unitPrice {@code order.price} 컬럼의 API 표기. §1.9의 유일한 예외다
 */
public record OrderDetailResponse(
        Long id,
        OrderStatus status,
        int version,
        Long buyerId,
        Long sellerId,
        ListingSummary listing,
        int unitPrice,
        int quantity,
        int shippingFee,
        int totalAmount,
        String deliveryMethod,
        Long agentId,
        PaymentSummary payment,
        SettlementSummary settlement,
        RefundSummary refund,
        Object dispute,
        OffsetDateTime autoConfirmAt,
        List<String> allowedActions,
        OffsetDateTime createdAt) {

    /** 요청자의 역할. 같은 주문이라도 보이는 것이 달라진다. */
    public enum Viewer {
        BUYER, SELLER, ADMIN;

        public boolean seesSettlement() {
            return this != BUYER;
        }

        public boolean seesRefund() {
            return this != SELLER;
        }
    }

    public static OrderDetailResponse of(
            Order order,
            OrderContextReader.OrderContext context,
            Payment payment,
            Settlement settlement,
            Refund refund,
            Viewer viewer,
            OffsetDateTime autoConfirmAt,
            OffsetDateTime createdAt) {

        return new OrderDetailResponse(
                order.getId(),
                order.getStatus(),
                order.getVersion(),
                order.getBuyerId(),
                context.sellerId(),
                new ListingSummary(
                        context.listingId(),
                        context.performanceId(),
                        context.sessionId(),
                        com.getit.common.time.Kst.at(context.sessionStartsAt()),
                        context.seatType(),
                        context.seatGrade(),
                        context.floor(),
                        context.zone(),
                        context.rowNo(),
                        context.seatNumbers(),
                        context.entryNo(),
                        context.sellerAttestedAdjacent(),
                        context.listingStatus()),
                order.getPrice(),
                order.getQuantity(),
                order.getShippingFee(),
                order.getTotalAmount(),
                order.getDeliveryMethod(),
                order.getAgentId(),
                payment == null ? null : new PaymentSummary(
                        payment.getId(), ExposedState.ofPayment(payment.getStatus().name())),
                settlement == null || !viewer.seesSettlement() ? null : new SettlementSummary(
                        settlement.getId(),
                        ExposedState.of(settlement.getStatus().name()),
                        settlement.getAmount()),
                refund == null || !viewer.seesRefund() ? null : new RefundSummary(
                        refund.getId(),
                        ExposedState.of(refund.getStatus().name()),
                        refund.getCause().name(),
                        refund.getAmount()),
                // 분쟁 요약은 분쟁 티켓(S15P21B105-48)이 채운다. 여기서 모양을 정해 버리면
                // 그쪽이 자기 표현을 만들 때 두 정본이 생긴다.
                null,
                autoConfirmAt,
                allowedActionsFor(order.getStatus(), viewer, settlement, autoConfirmAt),
                createdAt);
    }

    /**
     * §1.13의 허용 다음 행동을 역할로 필터한다.
     *
     * <p>여기 없는 조작은 이 주문에 존재하지 않는다. <b>구매자에게 {@code CANCEL}이 어떤
     * 상태에서도 나오지 않는 것</b>이 중요하다 — 결제 후 변심 취소는 기능 자체가 없다
     * ({@code ESCROW-STATE-004}).
     */
    private static List<String> allowedActionsFor(
            OrderStatus status,
            Viewer viewer,
            Settlement settlement,
            OffsetDateTime disputableUntil) {
        List<String> actions = new ArrayList<>();
        if (viewer == Viewer.SELLER) {
            if (status == OrderStatus.PAID) {
                actions.add("MARK_TICKET_SENT");
                actions.add("CANCEL");
            }
            return List.copyOf(actions);
        }
        if (viewer == Viewer.BUYER) {
            if (status == OrderStatus.PAID) {
                actions.add("MARK_TICKET_RECEIVED");
                actions.add("OPEN_DISPUTE");
            }
            if (status == OrderStatus.TICKET_SENT) {
                actions.add("CONFIRM");
                actions.add("OPEN_DISPUTE");
            }
            if (status == OrderStatus.CONFIRMED
                    && disputableUntil != null
                    && OffsetDateTime.now().isBefore(disputableUntil)
                    && (settlement == null || settlement.getProviderRequestStartedAt() == null)) {
                actions.add("OPEN_DISPUTE");
            }
            return List.copyOf(actions);
        }
        return List.of();
    }

    public record ListingSummary(
            Long id,
            Long performanceId,
            Long sessionId,
            OffsetDateTime sessionStartsAt,
            String seatType,
            String seatGrade,
            Integer floor,
            String zone,
            String rowNo,
            List<Integer> seatNumbers,
            List<Integer> entryNo,
            boolean sellerAttestedAdjacent,
            String status) {
    }

    public record PaymentSummary(Long id, String state) {
    }

    public record SettlementSummary(Long id, String state, int amount) {
    }

    public record RefundSummary(Long id, String state, String cause, int amount) {
    }
}
