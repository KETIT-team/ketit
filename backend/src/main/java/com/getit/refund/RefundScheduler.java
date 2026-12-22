package com.getit.refund;

import com.getit.payment.PaymentStatus;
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
 * 환불 카드 취소와 페널티 청구를 집어 가는 스케줄러. 정본은 trade-api.md §6.2다.
 *
 * <p><b>HTTP로 촉발할 수 있는 경로가 없다</b>(order-api.md §6.2).
 *
 * <p>환불과 페널티를 <b>서로 다른 메서드</b>로 둔 것이 의도다. 한 루프에 넣으면 페널티가
 * 터졌을 때 그 뒤의 환불이 밀린다 — {@code ESCROW-PT-001}이 금지하는 바로 그 결합이다.
 *
 * <p>재전송 횟수를 세지 않는다. 대신 {@code UNKNOWN}으로 오래 남은 건을 관리자에게 넘긴다 —
 * 고정 폴링 일정을 코드에 박지 않기 위해서다({@code AP-PAY-006}).
 */
@Component
@ConditionalOnProperty(name = "getit.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class RefundScheduler {

    private static final Logger log = LoggerFactory.getLogger(RefundScheduler.class);

    private static final Limit BATCH = Limit.of(50);

    /** 만들어진 뒤 이만큼 지난 건부터 집어 간다. 같은 트랜잭션의 커밋이 끝나기를 기다린다. */
    private static final Duration START_GRACE = Duration.ofSeconds(5);

    /** 미확정으로 이만큼 남으면 재전송을 멈추고 사람에게 넘긴다. */
    private static final Duration ESCALATE_AFTER = Duration.ofMinutes(10);

    private final RefundRepository refundRepository;
    private final CancellationPenaltyRepository penaltyRepository;
    private final RefundExecutor refundExecutor;
    private final PenaltyExecutor penaltyExecutor;

    public RefundScheduler(
            RefundRepository refundRepository,
            CancellationPenaltyRepository penaltyRepository,
            RefundExecutor refundExecutor,
            PenaltyExecutor penaltyExecutor) {

        this.refundRepository = refundRepository;
        this.penaltyRepository = penaltyRepository;
        this.refundExecutor = refundExecutor;
        this.penaltyExecutor = penaltyExecutor;
    }

    /** 새 환불을 취소 호출한다. 정산과 달리 공연 시작 +24시간을 기다리지 않는다. */
    @Scheduled(fixedDelayString = "${getit.scheduling.refund-interval:PT30S}")
    public void executeRequested() {
        Instant now = Instant.now();
        forEach(refundRepository.findExecutable(now.minus(START_GRACE), BATCH),
                r -> refundExecutor.execute(r.getId()), "환불 취소");
    }

    /**
     * 유실된 취소를 <b>같은 멱등키로 재전송</b>해 대사한다.
     *
     * <p>정산과 정반대다 — 저쪽은 재전송이 금지라 조회로만 대사한다. 토스는 원 응답을
     * 재생해 주므로 재전송이 곧 대사다.
     */
    @Scheduled(fixedDelayString = "${getit.scheduling.refund-reconcile-interval:PT1M}")
    public void reconcileUnknown() {
        Instant now = Instant.now();
        // 재전송이 먼저다. 넘기는 것부터 하면 서버가 오래 꺼져 있던 건은 한 번도 다시 보내지 못한 채 사람에게 간다.
        forEach(refundRepository.findUnknownBefore(now.minus(START_GRACE), BATCH),
                r -> refundExecutor.execute(r.getId()), "환불 재전송");

        List<Refund> stale = refundRepository.findUnknownBefore(now.minus(ESCALATE_AFTER), BATCH);
        forEach(stale, r -> refundExecutor.escalate(r.getId()), "환불 에스컬레이션");
    }

    /** 페널티는 환불과 독립적으로 돈다. 실패해도 환불에 영향을 주지 않는다(ESCROW-PT-001). */
    @Scheduled(fixedDelayString = "${getit.scheduling.penalty-interval:PT1M}")
    public void chargePenalties() {
        Instant now = Instant.now();
        // 환불과 같은 이유로 청구가 먼저다. 토스에 닿지 못한 청구를 조회부터 하면 "없는 결제"라 실패로 끝난다.
        forEach(penaltyRepository.findByStatusIn(
                        List.of(PaymentStatus.REQUESTED, PaymentStatus.UNKNOWN),
                        now.minus(START_GRACE), BATCH),
                p -> penaltyExecutor.execute(p.getId()), "페널티 청구");

        List<CancellationPenalty> stale = penaltyRepository.findUnknownBefore(now.minus(ESCALATE_AFTER), BATCH);
        forEach(stale, p -> penaltyExecutor.escalate(p.getId()), "페널티 에스컬레이션");
    }

    /** 한 건이 터져도 나머지를 계속한다. 다음 주기에 다시 집힌다. */
    private <T> void forEach(List<T> items, java.util.function.Consumer<T> action, String what) {
        for (T item : items) {
            try {
                action.accept(item);
            } catch (RuntimeException e) {
                log.warn("{}에 실패했다. item={}", what, item, e);
            }
        }
    }
}
