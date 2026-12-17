package com.getit.payment;

import com.getit.contract.NotificationService;
import com.getit.matching.MatchingRepository;
import com.getit.refund.Refund;
import com.getit.refund.RefundCause;
import com.getit.refund.RefundRepository;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 승인은 성공했는데 로컬 확정이 끝내 실패했을 때의 보상. 정본은 SEQ-08과 {@code AP-PAY-008}이다.
 *
 * <h2>재승인은 어떤 경우에도 하지 않는다</h2>
 * 이 경로에 들어온 시점에 <b>돈은 이미 나갔다.</b> 할 수 있는 일은 둘뿐이다 — 주문을 완성하거나,
 * 카드 취소로 상쇄하거나. 다시 승인하는 선택지는 없다.
 *
 * <p>순서도 그래서 정해져 있다. <b>주문 완성을 먼저 재시도하고</b>, 끝내 안 되면 보상 환불로
 * 넘어간다({@code AP-PAY-008}). 반대로 하면 완성할 수 있었던 거래를 취소해 버린다.
 *
 * <h2>보상 환불은 주문이 없다</h2>
 * {@code refund.order_id}가 {@code null}인 유일한 경우다 — 주문이 애초에 만들어지지 않았기
 * 때문이다(ERD §4.5). 실제 카드 취소는 {@code RefundExecutor}가 집어 가고, 그때
 * {@code payment CANCELLED}까지 함께 적힌다. 그 취소가 가능하도록 <b>여기서 승인 키를
 * 다시 적는다</b> — 확정 트랜잭션이 롤백되면 그 값이 사라지기 때문이다.
 *
 * <p>매물 재공개와 에이전트 종결은 여기서 한다. 그 둘을 하지 않으면 매물이 영원히
 * {@code PAYMENT_PENDING}에 갇히고 에이전트도 빠져나오지 못한다(ERD §5.2).
 */
@Service
public class ApprovalCompensationService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalCompensationService.class);

    /**
     * 보상으로 넘어가기 전 확정 재시도 횟수.
     *
     * <p>일시적인 DB 오류가 대부분이라 몇 번만 다시 해 보면 대개 성공한다. 무한히 돌지 않는
     * 이유는, 그 사이 매물이 {@code PAYMENT_PENDING}에 잡혀 있고 구매자는 돈이 빠진 채
     * 기다리기 때문이다.
     */
    private static final int FINALIZE_ATTEMPTS = 3;

    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;
    private final PaymentFinalizer finalizer;
    private final MatchingRepository matchingRepository;
    private final NotificationService notificationService;

    public ApprovalCompensationService(
            PaymentRepository paymentRepository,
            RefundRepository refundRepository,
            PaymentFinalizer finalizer,
            MatchingRepository matchingRepository,
            NotificationService notificationService) {

        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
        this.finalizer = finalizer;
        this.matchingRepository = matchingRepository;
        this.notificationService = notificationService;
    }

    /**
     * 확정을 다시 시도하고, 끝내 안 되면 보상 환불을 만든다.
     *
     * <p><b>트랜잭션 밖에서 부른다.</b> 재시도마다 새 트랜잭션이어야 앞선 실패의 롤백에
     * 휘말리지 않는다.
     *
     * @param providerPaymentKey 이미 받아 둔 승인 키. 취소 대상 식별자라 유실되면 안 된다
     * @param priceOfferId 제안가 결제면 그 제안 id. 확정이 이어서 {@code PAID}로 옮겨야 한다 —
     *        여기서 빠뜨리면 완성된 주문 옆에 제안이 수락 상태로 남는다. 그 밖에는 {@code null}
     */
    public void recover(Long paymentId, String providerPaymentKey, Instant now, Long priceOfferId) {
        for (int attempt = 1; attempt <= FINALIZE_ATTEMPTS; attempt++) {
            try {
                finalizer.finalizeSuccess(paymentId, providerPaymentKey, now, priceOfferId);
                return;
            } catch (UnsupportedOperationException e) {
                // 접점 미구현은 재시도로 풀리지 않는다. 보상으로도 넘기지 않는다 —
                // 우리 쪽 결함이므로 시끄럽게 실패해야 한다.
                throw e;
            } catch (RuntimeException e) {
                log.warn("승인 후 확정 재시도 {}/{} 실패. payment={}",
                        attempt, FINALIZE_ATTEMPTS, paymentId, e);
            }
        }
        log.error("확정을 완성하지 못해 보상 환불로 넘어간다. payment={}", paymentId);
        compensate(paymentId, providerPaymentKey);
    }

    /**
     * 보상 환불을 만들고 매물·에이전트를 풀어 준다.
     *
     * <p>카드 취소 자체는 여기서 하지 않는다 — {@code RefundExecutor}가 집어 간다. 이 트랜잭션
     * 안에서 외부 호출을 하지 않기 위해서다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void compensate(Long paymentId, String providerPaymentKey) {
        Payment payment = paymentRepository.findById(paymentId).orElseThrow();

        // 승인은 실제로 성공했다. 그런데 그 사실을 적은 트랜잭션이 롤백되면서 상태와 승인 키가
        // 함께 사라졌으므로 여기서 다시 적는다. 이 키가 없으면 RefundExecutor가 취소할 대상을
        // 찾지 못해 보상 환불이 그 자리에서 REVIEW_REQUIRED로 죽고, 결제는 UNKNOWN에 남아
        // 대사 스케줄러가 30초마다 같은 실패를 영원히 반복한다(실측: 개발서버 payment=12).
        // AC-AP-PAY-008의 "승인은 성공 상태로 유지되고 카드 취소로 상쇄"가 이 뜻이다.
        //
        // 저장을 명시적으로 부른다. recover()가 같은 빈 안에서 이 메서드를 부르면 프록시를
        // 거치지 않아 아래 REQUIRES_NEW가 걸리지 않고, 그러면 이 엔티티가 detached라
        // 더티 체킹만으로는 값이 남지 않는다.
        if (payment.getProviderPaymentKey() == null && providerPaymentKey != null) {
            payment.succeed(providerPaymentKey);
            paymentRepository.save(payment);
        }

        refundRepository.findByPaymentId(paymentId).orElseGet(() -> refundRepository.save(
                Refund.requested(
                        // 주문이 없다. 보상 환불만 order_id가 NULL이다(ERD §4.5).
                        null,
                        paymentId,
                        payment.getTotalAmount(),
                        RefundCause.APPROVAL_COMPENSATION,
                        ProviderOrderIds.nextIdempotencyKey())));

        matchingRepository.returnToSale(payment.getListingId());
        if (payment.getAgentId() != null) {
            // 이 전이가 없으면 에이전트가 영원히 PAYMENT_PENDING에 갇히고 지연 해지도
            // 끝나지 않는다(ERD §5.2).
            matchingRepository.finishAgent(payment.getAgentId(), "PAYMENT_FAILED");
        }

        // AC-AP-PAY-008이 요구하는 보상 환불 알림. 문구가 카드 거절과 달라야 한다 —
        // 카드는 정상 승인됐고 사용자가 카드에 대해 할 일이 없다(AP-NOTIFY-003).
        notificationService.notify(
                payment.getBuyerId(), "AUTO_PURCHASE_COMPENSATED", payment.getAgentId(),
                "결제가 취소되어 환불 처리 중입니다",
                "승인은 됐지만 주문을 만들지 못해 결제를 취소했습니다. 결제하신 카드로 환불됩니다.",
                // finishAgent가 위에서 이미 에이전트를 종결시켰다 — 지난 자동구매 탭이다.
                payment.getAgentId() == null ? null : "/my/purchases?tab=agents&sub=ended");
    }
}
