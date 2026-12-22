package com.getit.refund;

import java.util.UUID;
import java.time.Instant;
import com.getit.contract.NotificationService;
import com.getit.contract.PointService;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.contract.CardPaymentGateway;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import com.getit.payment.ProviderOrderIds;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 환불 실행의 트랜잭션 경계만 모은다. 조율은 {@link RefundExecutor}가 한다.
 *
 * <p>클래스를 나눈 이유는 정산 쪽과 같다 — 같은 빈 안에서 자기 {@code @Transactional} 메서드를
 * 부르면 프록시를 거치지 않아 경계가 <b>조용히 사라지고</b>, 외부 호출이 트랜잭션 안으로
 * 들어간다.
 */
@Service
public class RefundTransactions {

    private static final Logger log = LoggerFactory.getLogger(RefundTransactions.class);

    private final RefundRepository refundRepository;
    private final PaymentRepository paymentRepository;
    private final OrderRepository orderRepository;
    private final NotificationService notificationService;
    private final PointService pointService;

    public RefundTransactions(
            RefundRepository refundRepository,
            PaymentRepository paymentRepository,
            OrderRepository orderRepository,
            NotificationService notificationService,
            PointService pointService) {

        this.refundRepository = refundRepository;
        this.paymentRepository = paymentRepository;
        this.orderRepository = orderRepository;
        this.notificationService = notificationService;
        this.pointService = pointService;
    }

    /**
     * 취소 호출에 필요한 값을 읽는다.
     *
     * <p>멱등키는 <b>이미 커밋되어 있다</b> — 환불 행을 만들 때 함께 적었다({@code -46}·
     * {@code -48}). 정산처럼 발행 직전에 마커를 커밋하는 단계가 없는 이유는 토스가
     * {@code Idempotency-Key}로 진짜 멱등성을 보장하기 때문이다.
     *
     * @return 발행해도 되면 필요한 값들, 아니면 {@code null}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Cancellation prepare(Long refundId) {
        Refund refund = refundRepository.findById(refundId).orElse(null);
        if (refund == null || refund.getStatus().isTerminal()) {
            return null;
        }
        Payment payment = paymentRepository.findById(refund.getPaymentId()).orElse(null);
        if (payment != null && payment.approvalAmount() == 0) {
            // 전액 포인트 결제다. 취소할 카드가 없을 뿐 정상 환불이라 사람에게 넘기지 않는다(ESCROW-PT-005).
            return Cancellation.pointsOnly(refund.getCause());
        }
        if (payment == null
                || (payment.getProviderPaymentKey() == null && payment.getProviderOrderId() == null)) {
            // 취소할 결제를 가리킬 키도, 키를 찾을 주문 식별자도 없다. 사람이 봐야 한다.
            log.warn("취소할 결제 키가 없다. 관리자 확인으로 넘긴다. refund={}", refundId);
            refund.requireReview();
            return null;
        }
        if (refund.getProviderIdempotencyKey() == null) {
            // -46·-48 경로는 행을 만들 때 함께 커밋하지만, 보상 환불처럼 다른 경로가 생기면
            // 여기서 채운다. 이미 있으면 절대 덮어쓰지 않는다.
            refund.markIdempotencyKey(ProviderOrderIds.nextIdempotencyKey());
            refundRepository.flush();
        }
        // 키가 비었으면(관리자 대사로 성공을 확정한 결제) 실행기가 트랜잭션 밖에서 주문 조회로 찾는다.
        return new Cancellation(
                refund.getProviderIdempotencyKey(), payment.getProviderPaymentKey(),
                CardPaymentGateway.Merchant.of(payment.getPaymentMethodId()), refund.getCause(),
                payment.getId(), payment.getProviderOrderId());
    }

    /** 주문 조회로 찾은 결제 키를 적는다. 이미 있으면 그대로 둔다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPaymentKey(Long paymentId, String providerPaymentKey) {
        paymentRepository.findById(paymentId)
                .ifPresent(p -> p.recordProviderPaymentKey(providerPaymentKey));
    }

    /**
     * 취소 확정({@code AP-ORDER-007}).
     *
     * <p>세 상태를 원자적으로 적는다 — {@code refund SUCCEEDED}, {@code payment CANCELLED}
     * (환불로 결제가 상쇄됐다는 뜻이다), 그리고 주문 종결. <b>주문 종결 상태가 사유에 따라
     * 다르다</b>: 판매자 취소는 {@code CANCELLED}, 분쟁 승소는 {@code REFUNDED}다
     * ({@code ESCROW-FLOW-002}).
     *
     * <p>보상 환불({@code APPROVAL_COMPENSATION})은 주문이 애초에 없으므로 주문을 건드리지 않는다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finalizeSuccess(Long refundId, String providerCancelKey) {
        Refund refund = refundRepository.findById(refundId).orElseThrow();
        if (refund.getStatus() == RefundStatus.SUCCEEDED) {
            return;
        }
        refund.succeed(providerCancelKey);
        // 결제 행은 확정·대사도 쓴다. 잠그고 읽어 그쪽이 막 커밋한 값을 낡은 사본으로 덮지 않는다.
        Payment payment = paymentRepository.findByIdForUpdate(refund.getPaymentId()).orElseThrow();
        payment.cancelByRefund();

        Optional<Order> order = refund.getOrderId() == null
                ? Optional.empty()
                : orderRepository.findById(refund.getOrderId());

        order.ifPresent(o -> {
            if (refund.getCause() == RefundCause.SELLER_CANCEL) {
                o.markCancelled();
            } else {
                o.markRefunded();
            }
            // 결제에 쓴 포인트를 그대로 복원한다(ESCROW-PT-005). 카드로 낸 부분은 취소로
            // 돌아갔으므로 서로 겹치지 않는다.
            if (payment.getPointsUsed() > 0) {
                pointService.reverseRedemption(payment.getBuyerId(), payment.getPointsUsed(), o.getId());
            }

            notificationService.notify(o.getBuyerId(), "REFUND_COMPLETED", o.getId(),
                    "환불이 완료되었습니다",
                    describeRefund(payment),
                    "/trade/" + o.getId());
        });
        orderRepository.flush();
    }

    /** 카드로 돌아간 돈과 포인트로 돌아간 돈을 나눠 적는다. 합쳐 적으면 카드 명세서의 금액과 다르다. */
    private static String describeRefund(Payment payment) {
        int card = payment.approvalAmount();
        int points = payment.getPointsUsed();
        if (points == 0) {
            return String.format(Locale.ROOT, "%,d원이 결제하신 카드로 취소되었습니다.", card);
        }
        if (card == 0) {
            return String.format(Locale.ROOT, "사용한 %,dP가 복원되었습니다.", points);
        }
        return String.format(Locale.ROOT, "%,d원이 결제하신 카드로 취소되고, 사용한 %,dP가 복원되었습니다.", card, points);
    }

    /**
     * 관리자가 제공자 조회로 확인한 결과를 적는다({@code AP-REC-001}).
     *
     * <p><b>먼저 판정한 쪽만 이긴다.</b> 행을 잠근 뒤 확인 대기인지 다시 본다. 그러지 않으면 두 관리자가 동시에
     * 반대로 판정했을 때 주문은 취소로 끝났는데 환불은 {@code FAILED}로 남는다.
     *
     * <p><b>실패로 확정해도 주문을 종결로 표시하지 않는다</b>({@code ESCROW-FLOW-002}). 주문을
     * {@code CANCELLED}로 적으면 "환불했다고 표시됐는데 돈은 그대로"가 된다. 제공자의 취소 거절은 여기로
     * 오지 않는다 — {@link #escalate}로 먼저 사람에게 간다.
     *
     * <p>자기 트랜잭션을 열지 않고 {@code AdminDecisionTransactions}에 얹힌다. 따로 커밋하면 판정 기록과 갈라진다.
     *
     * @return 이 판정을 적었으면 {@code true}, 이미 다른 판정이 끝났으면 {@code false}
     */
    @Transactional
    public boolean decideByAdmin(Long refundId, boolean refunded) {
        Refund refund = refundRepository.findByIdForUpdate(refundId).orElseThrow();
        if (refund.getStatus() != RefundStatus.REVIEW_REQUIRED) {
            return false;
        }
        if (refunded) {
            // 같은 트랜잭션에 얹혀야 잠금이 이어진다. 프록시를 거치지 않는 호출이라 새로 열리지 않는다.
            finalizeSuccess(refundId, null);
        } else {
            refund.fail();
        }
        return true;
    }

    /** 실패로 확정된 환불을 새 멱등키로 다시 연다. 이미 다른 상태면 false다. {@link #decideByAdmin}처럼 기록과 함께 커밋된다. */
    @Transactional
    public boolean reopenForRetry(Long refundId) {
        return refundRepository.reopenFailed(refundId, UUID.randomUUID().toString(), Instant.now()) == 1;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markUnknown(Long refundId) {
        refundRepository.findById(refundId)
                .filter(r -> !r.getStatus().isTerminal())
                .ifPresent(Refund::markUnknown);
    }

    /**
     * 취소가 거절됐거나 재전송으로도 판별하지 못했다. 폴링을 이어 붙이지 않고 사람에게 넘긴다.
     *
     * <p>주문은 {@code REFUND_PENDING}에 둔다. 돈이 돌아가지 않았는데 종결로 적으면 안 된다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void escalate(Long refundId) {
        refundRepository.findById(refundId)
                .filter(r -> !r.getStatus().isTerminal())
                .ifPresent(Refund::requireReview);
    }

    /**
     * 취소 호출에 필요한 값. 트랜잭션 밖으로 들고 나가는 것이라 엔티티를 넘기지 않는다.
     *
     * <p>{@code merchant}가 여기 실리는 이유는 판별 근거인 {@code payment.agent_id}가
     * 트랜잭션 안에서만 읽히기 때문이다. 밖에서 다시 조회하면 호출이 하나 늘 뿐이다.
     */
    public record Cancellation(
            String providerIdempotencyKey, String providerPaymentKey,
            CardPaymentGateway.Merchant merchant, RefundCause cause,
            Long paymentId, String providerOrderId) {

        /** 카드로 낸 돈이 없는 환불. 제공자를 부르지 않는다. */
        static Cancellation pointsOnly(RefundCause cause) {
            return new Cancellation(null, null, null, cause, null, null);
        }

        boolean chargedCard() {
            return providerPaymentKey != null || providerOrderId != null;
        }

        boolean knowsPaymentKey() {
            return providerPaymentKey != null;
        }

        Cancellation withPaymentKey(String key) {
            return new Cancellation(providerIdempotencyKey, key, merchant, cause, paymentId, providerOrderId);
        }
    }
}
