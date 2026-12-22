package com.getit.payment;

import com.getit.contract.NotificationService;
import com.getit.matching.MatchingRepository;
import com.getit.order.OrderRepository;
import com.getit.refund.Refund;
import com.getit.refund.RefundCause;
import com.getit.refund.RefundRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 승인 보상의 트랜잭션 경계. 언제 보상할지는 {@link ApprovalCompensationService}가 정한다.
 *
 * <p>클래스를 나눈 이유는 {@code RefundTransactions}·{@code SettlementTransactions}와 같다. 같은 빈
 * 안에서 자기 {@code @Transactional} 메서드를 부르면 프록시를 거치지 않아 경계가 <b>조용히 사라진다.</b>
 * 예전에는 {@code recover()}가 그렇게 불러서, 아래 네 가지가 따로따로 커밋됐다. 중간에 하나가 터지면
 * 환불은 잡혔는데 매물은 잠긴 결제가 남았다.
 */
@Service
public class ApprovalCompensationTransactions {

    private static final Logger log = LoggerFactory.getLogger(ApprovalCompensationTransactions.class);

    private final PaymentRepository paymentRepository;
    private final OrderRepository orderRepository;
    private final RefundRepository refundRepository;
    private final MatchingRepository matchingRepository;
    private final NotificationService notificationService;

    public ApprovalCompensationTransactions(
            PaymentRepository paymentRepository,
            OrderRepository orderRepository,
            RefundRepository refundRepository,
            MatchingRepository matchingRepository,
            NotificationService notificationService) {

        this.paymentRepository = paymentRepository;
        this.orderRepository = orderRepository;
        this.refundRepository = refundRepository;
        this.matchingRepository = matchingRepository;
        this.notificationService = notificationService;
    }

    /**
     * 보상 환불을 만들고 매물·에이전트를 풀어 준다.
     *
     * <p>카드 취소 자체는 여기서 하지 않는다 — {@code RefundExecutor}가 집어 간다. 이 트랜잭션
     * 안에서 외부 호출을 하지 않기 위해서다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void compensate(Long paymentId, String providerPaymentKey) {
        Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElseThrow();
        if (orderRepository.findByPaymentId(paymentId).isPresent()) {
            // 확정이 사실은 커밋됐다 — DB의 커밋 응답만 끊기면 부른 쪽은 실패로 보고 여기까지 온다. 환불을 만들면
            // 표를 받은 구매자에게 돈까지 돌려준다.
            log.info("주문이 이미 있어 보상하지 않는다. payment={}", paymentId);
            return;
        }

        // 승인은 실제로 성공했다. 그런데 그 사실을 적은 트랜잭션이 롤백되면서 상태와 승인 키가
        // 함께 사라졌으므로 여기서 다시 적는다. 이 키가 없으면 RefundExecutor가 취소할 대상을
        // 찾지 못해 보상 환불이 그 자리에서 REVIEW_REQUIRED로 죽고, 결제는 UNKNOWN에 남아
        // 대사 스케줄러가 30초마다 같은 실패를 영원히 반복한다(실측: 개발서버 payment=12).
        // AC-AP-PAY-008의 "승인은 성공 상태로 유지되고 카드 취소로 상쇄"가 이 뜻이다.
        if (payment.getProviderPaymentKey() == null && providerPaymentKey != null) {
            payment.succeed(providerPaymentKey);
        }

        refundRepository.findByPaymentId(paymentId).orElseGet(() -> refundRepository.save(
                Refund.requested(
                        // 주문이 없다. 보상 환불만 order_id가 NULL이다(ERD §4.5).
                        null,
                        paymentId,
                        payment.getTotalAmount(),
                        RefundCause.APPROVAL_COMPENSATION,
                        ProviderOrderIds.nextIdempotencyKey())));

        // 실패로 정리된 뒤 다른 결제가 다시 잡은 매물이면 손대지 않는다(returnToSale 설명).
        matchingRepository.returnToSale(payment.getListingId(), payment.getId());
        if (payment.getAgentId() != null) {
            // 이 전이가 없으면 에이전트가 영원히 PAYMENT_PENDING에 갇히고 지연 해지도
            // 끝나지 않는다(ERD §5.2).
            matchingRepository.finishAgent(payment.getAgentId(), "PAYMENT_FAILED");
        }

        // AC-AP-PAY-008이 요구하는 보상 환불 알림. 문구가 카드 거절과 달라야 한다 —
        // 카드는 정상 승인됐고 사용자가 카드에 대해 할 일이 없다(AP-NOTIFY-003).
        if (payment.getAgentId() == null) {
            // 사람이 산 결제다. 자동구매 종류로 보내면 refId(에이전트)가 없어 알림이 갈 곳을 잃는다 —
            // 청구 없이 끝난 수동 결제(PURCHASE_ABANDONED)처럼 그 매물을 가리킨다.
            notificationService.notify(
                    payment.getBuyerId(), "PURCHASE_COMPENSATED", payment.getListingId(),
                    "결제가 취소되어 환불 처리 중입니다",
                    "승인은 됐지만 주문을 만들지 못해 결제를 취소했습니다. 결제하신 카드로 환불됩니다.",
                    "/tickets/" + payment.getListingId());
            return;
        }
        notificationService.notify(
                payment.getBuyerId(), "AUTO_PURCHASE_COMPENSATED", payment.getAgentId(),
                "결제가 취소되어 환불 처리 중입니다",
                "승인은 됐지만 주문을 만들지 못해 결제를 취소했습니다. 결제하신 카드로 환불됩니다.",
                // finishAgent가 위에서 이미 에이전트를 종결시켰다 — 지난 자동구매 탭이다.
                "/my/purchases?tab=agents&sub=ended");
    }
}
