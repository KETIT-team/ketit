package com.getit.payment;

import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ProviderOutcome;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 미확정 결제의 대사. 정본은 SEQ-06·07과 {@code AP-PAY-006}·{@code AP-PAY-007}·{@code AP-REC-002}다.
 *
 * <h2>이건 폴링이 아니다</h2>
 * 자동구매 복구의 <b>1차 수단은 같은 {@code Idempotency-Key}로 승인을 재전송하는 것</b>이다. 토스페이먼츠가
 * 저장된 원 응답을 그대로 재생해 주므로 두 번째 청구가 일어나지 않는다. 이 스케줄러는 "언제
 * 재전송할지"를 정하는 타이머일 뿐, 상태를 알아내는 수단 자체가 아니다.
 *
 * <p>그래도 판별이 안 되면 2차 수단으로 주문 조회를 한 번 한다. 수동·제안 결제는 주문 조회만 한다
 * ({@code ESCROW-BUY-005}). 조회로도 판별하지 못하면 <b>즉시</b>
 * {@code REVIEW_REQUIRED}로 넘긴다 — 고정 폴링 일정을 두고 계속 두드리지 않는다
 * ({@code AP-PAY-007}). 사람이 봐야 하는 건은 빨리 사람에게 가야 한다.
 *
 * <p>새 멱등키를 채번하는 경로가 이 클래스에 <b>하나도 없다</b>는 점이 중요하다. 재시도가 새
 * 키를 쓰는 순간 제공자의 멱등 보장이 끊기고 두 번째 승인이 실제로 일어난다.
 */
@Component
@ConditionalOnProperty(name = "getit.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class ReconciliationScheduler {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationScheduler.class);

    /** 미확정으로 적힌 뒤 이만큼 지난 건부터 손댄다. 응답이 늦게 도착하는 경우를 먼저 기다린다. */
    private static final Duration UNKNOWN_GRACE = Duration.ofSeconds(30);

    /** 승인을 발행하지 못한 채 이만큼 지난 건을 재개한다({@code AP-REC-002}). */
    private static final Duration UNISSUED_GRACE = Duration.ofSeconds(30);

    /**
     * 승인을 발행하지 못한 <b>수동·제안</b> 결제를 이만큼 지난 뒤 정리한다({@code ESCROW-BUY-006}).
     *
     * <p>선점 커밋과 마커 커밋 사이는 한 요청 안의 짧은 구간이므로 이 유예는 그 구간보다
     * 압도적으로 길다. 넉넉히 두는 이유는 진행 중인 정상 요청을 절대 건드리지 않기 위해서다 —
     * 짧게 잡아 얻는 것(매물이 몇 분 빨리 풀린다)보다 잘못 집었을 때 잃는 것이 크다.
     */
    private static final Duration STALLED_HUMAN_GRACE = Duration.ofMinutes(2);

    /**
     * 승인을 발행해 놓고 결과를 적지 못한 건을 이만큼 지난 뒤 미확정으로 옮긴다.
     *
     * <p>진행 중인 정상 요청도 같은 모양이다 — 마커를 커밋하고 제공자 응답을 기다리는 동안은
     * {@code REQUESTED} + 멱등키다. 그래서 유예가 제공자 호출 타임아웃보다 압도적으로 길어야
     * 한다. 잘못 집어도 이중 청구는 없지만(재전송은 같은 키다) 굳이 끼어들 이유가 없다.
     */
    private static final Duration ISSUED_UNSETTLED_GRACE = Duration.ofMinutes(5);

    private static final Limit BATCH = Limit.of(50);

    private final PaymentRepository paymentRepository;
    private final PaymentFinalizer finalizer;
    private final PaymentOrchestrator orchestrator;
    private final CardPaymentGateway cardPaymentGateway;

    public ReconciliationScheduler(
            PaymentRepository paymentRepository,
            PaymentFinalizer finalizer,
            PaymentOrchestrator orchestrator,
            CardPaymentGateway cardPaymentGateway) {

        this.paymentRepository = paymentRepository;
        this.finalizer = finalizer;
        this.orchestrator = orchestrator;
        this.cardPaymentGateway = cardPaymentGateway;
    }

    @Scheduled(fixedDelayString = "${getit.scheduling.reconciliation-interval:PT30S}")
    public void reconcileUnknown() {
        Instant now = Instant.now();
        List<Payment> targets = paymentRepository.findUnknownBefore(now.minus(UNKNOWN_GRACE), BATCH);
        for (Payment payment : targets) {
            try {
                reconcileOne(payment);
            } catch (RuntimeException e) {
                // 한 건이 터져도 나머지를 계속한다. 다음 주기에 다시 집힌다.
                log.warn("대사에 실패했다. payment={}", payment.getId(), e);
            }
        }
    }

    /**
     * 재시작 후 재개({@code AP-REC-002}).
     *
     * <p>대상은 {@code REQUESTED}이면서 멱등키가 아직 없는 결제다. 그 {@code null}이 곧 "승인을
     * 한 번도 발행하지 않았다"는 증거다 — 키가 커밋된 뒤에만 외부 호출이 나가기 때문이다.
     * 그러므로 여기서 승인을 새로 발행해도 <b>이중 청구가 아니다.</b>
     *
     * <p>{@code AP-PAY-002} 때문에 승인을 미룬 건도 같은 모양이라, 이 경로가 지연 승인 재개를
     * 겸한다. 선행 결제가 아직 열려 있으면 {@code authorize}가 다시 미룬다.
     */
    @Scheduled(fixedDelayString = "${getit.scheduling.resume-interval:PT30S}")
    public void resumeUnissued() {
        Instant now = Instant.now();
        List<Payment> targets = paymentRepository.findUnissuedBefore(now.minus(UNISSUED_GRACE), BATCH);
        for (Payment payment : targets) {
            try {
                orchestrator.authorize(payment.getId());
            } catch (RuntimeException e) {
                log.warn("승인 재개에 실패했다. payment={}", payment.getId(), e);
            }
        }
    }

    /**
     * 멈춘 수동·제안 결제 정리({@code ESCROW-BUY-006}).
     *
     * <p>{@link #resumeUnissued}의 짝이다. 저쪽은 자동구매의 미발행 건을 이어서 승인하고,
     * 이쪽은 사람이 기다리다 끊긴 건을 취소해 매물과 카드를 풀어 준다. 같은 모양의 행을
     * 두 경로가 {@code agent_id}로 나눠 가진다.
     *
     * <p>재매칭을 여기서 부르지 않는다. 매물이 {@code AVAILABLE}로 돌아오면
     * {@code AvailableRecoveryScanner}가 다음 주기에 집는다({@code AP-MATCH-003}).
     */
    @Scheduled(fixedDelayString = "${getit.scheduling.stalled-human-interval:PT1M}")
    public void releaseStalledHuman() {
        Instant now = Instant.now();
        List<Payment> targets =
                paymentRepository.findStalledHumanBefore(now.minus(STALLED_HUMAN_GRACE), BATCH);
        for (Payment payment : targets) {
            try {
                finalizer.releaseStalledHumanPayment(payment.getId());
            } catch (RuntimeException e) {
                log.warn("멈춘 수동 결제 정리에 실패했다. payment={}", payment.getId(), e);
            }
        }
    }

    /**
     * 승인을 발행해 놓고 결과를 적지 못한 건을 대사 큐에 올린다({@code AP-PAY-008}).
     *
     * <p>{@link #releaseStalledHuman}의 반대편이다. 저쪽은 <b>승인 전에</b> 멈춘 건이라
     * 청구가 없어 취소하면 되지만, 이쪽은 <b>승인 후</b>라 카드가 이미 긁혔을 수 있다.
     * 그래서 실패로 끊지 않고 {@code UNKNOWN}으로만 적는다 — 판별은
     * {@link #reconcileUnknown}이 자동구매는 같은 키 재전송 후 필요하면 조회로, 수동·제안은 조회로 판별한다.
     *
     * <p>요청 안에서 확정이 터진 경우는 {@code ApprovalCompensationService}가 이미 그 자리에서
     * 처리한다. 이 스캔이 남기는 몫은 <b>그 처리조차 못 하고 프로세스가 죽은 경우</b>다.
     */
    @Scheduled(fixedDelayString = "${getit.scheduling.issued-unsettled-interval:PT1M}")
    public void reconcileIssuedUnsettled() {
        Instant now = Instant.now();
        List<Payment> targets =
                paymentRepository.findIssuedUnsettledBefore(now.minus(ISSUED_UNSETTLED_GRACE), BATCH);
        for (Payment payment : targets) {
            try {
                log.warn("승인을 발행하고 결과를 적지 못한 결제를 대사로 넘긴다. payment={}", payment.getId());
                finalizer.markUnknown(payment.getId(), now);
            } catch (RuntimeException e) {
                log.warn("미확정 전환에 실패했다. payment={}", payment.getId(), e);
            }
        }
    }

    private void reconcileOne(Payment payment) {
        String idempotencyKey = payment.getProviderIdempotencyKey();
        if (idempotencyKey == null) {
            // UNKNOWN인데 멱등키가 없다 — 승인을 발행하기 전에 미확정으로 적혔다는 뜻이므로
            // 청구가 일어났을 리 없다. 실패로 확정하고 매물을 재공개한다.
            log.warn("멱등키 없는 UNKNOWN을 실패로 확정한다. payment={}", payment.getId());
            finalizer.finalizeFailure(payment.getId());
            return;
        }

        // 수동·제안 결제는 등록 카드가 있더라도 기존 주문의 결과만 조회한다(ESCROW-BUY-005).
        if (payment.getAgentId() != null) {
            orchestrator.issueAndFinalize(payment.getId(), idempotencyKey);
        }

        Payment after = paymentRepository.findById(payment.getId()).orElseThrow();
        if (after.getStatus() != PaymentStatus.UNKNOWN) {
            return;
        }

        // 2차 수단 — 주문 조회. 조회 전용이라 반복해도 결제를 만들지 않는다.
        CardPaymentGateway.CardApproval looked;
        try {
            looked = cardPaymentGateway.lookupByOrderId(
                    after.getProviderOrderId(),
                    CardPaymentGateway.Merchant.of(after.getPaymentMethodId()));
        } catch (UnsupportedOperationException e) {
            // 조회 접점이 아직 없다. 이걸 REVIEW_REQUIRED로 적으면 관리자가 확인할 근거가
            // 없는 건이 큐에 쌓인다 — 미구현은 관리자가 아니라 우리가 풀 문제다.
            throw e;
        } catch (RuntimeException e) {
            log.warn("주문 조회도 실패했다. 관리자 확인으로 넘긴다. payment={}", after.getId(), e);
            finalizer.markReviewRequired(after.getId());
            return;
        }

        if (looked.outcome() == ProviderOutcome.UNKNOWN) {
            // 두 수단이 다 판별하지 못했다. 폴링을 이어 붙이지 않고 즉시 사람에게 넘긴다.
            finalizer.markReviewRequired(after.getId());
            return;
        }
        orchestrator.apply(after.getId(), looked);
    }
}
