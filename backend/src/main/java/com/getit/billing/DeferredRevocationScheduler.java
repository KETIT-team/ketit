package com.getit.billing;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 미뤄 둔 카드 해지의 마무리({@code AP-REG-008}, trade-api.md §6.2).
 *
 * <p>결제가 진행 중인 자동구매가 있으면 해지는 요청 시각만 남기고 멈춘다. 그 결제가 끝난 카드를 찾아 해지를 끝낸다.
 * 결제 확정 쪽에서 부르지 않고 따로 훑는 이유는 재시작이다 — 확정 직후 서버가 죽어도 요청 시각이 DB에 남아 다음
 * 주기가 이어받는다.
 */
@Component
@ConditionalOnProperty(name = "getit.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class DeferredRevocationScheduler {

    private static final Logger log = LoggerFactory.getLogger(DeferredRevocationScheduler.class);

    private static final int BATCH = 50;

    private final PaymentMethodRepository paymentMethodRepository;
    private final PaymentMethodService paymentMethodService;

    public DeferredRevocationScheduler(
            PaymentMethodRepository paymentMethodRepository, PaymentMethodService paymentMethodService) {
        this.paymentMethodRepository = paymentMethodRepository;
        this.paymentMethodService = paymentMethodService;
    }

    @Scheduled(fixedDelayString = "${getit.scheduling.deferred-revocation-interval:PT30S}")
    public void finishDeferred() {
        List<Long> ready = paymentMethodRepository.findDeferredRevocationsReadyToFinish(BATCH);
        for (Long paymentMethodId : ready) {
            try {
                paymentMethodService.finishDeferredRevocation(paymentMethodId);
            } catch (RuntimeException e) {
                // 한 건이 터져도 나머지를 계속한다. 다음 주기에 다시 집힌다.
                log.warn("미뤄 둔 카드 해지를 마무리하지 못했다. paymentMethod={}", paymentMethodId, e);
            }
        }
    }
}
