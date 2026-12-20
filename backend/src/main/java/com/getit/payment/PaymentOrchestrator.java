package com.getit.payment;

import com.getit.agent.PaymentMethodReader;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ProviderOutcome;
import com.getit.matching.ListingMatchingService;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 카드 승인 한 건을 발행하고 결과를 확정한다. 정본은 SEQ-04·05·06과
 * {@code AP-PAY-002~006}이다.
 *
 * <h2>절대 어기지 않는 순서</h2>
 * <ol>
 *   <li>선점이 <b>이미 커밋되어 있어야</b> 한다. 이 클래스는 선점을 만들지 않는다.</li>
 *   <li>{@code provider_idempotency_key}를 커밋한다. 이 커밋 전에는 승인을 발행하지 않는다.</li>
 *   <li>승인을 <b>정확히 한 번</b> 발행한다. 트랜잭션 밖이다.</li>
 *   <li>결과를 별도 트랜잭션에 원자적으로 적는다.</li>
 * </ol>
 *
 * <p>2번이 없으면 서버가 3번 직후에 죽었을 때 재시작 후 "승인을 발행했는지" 알 방법이 없다.
 * 멱등키가 커밋돼 있으면 같은 키로 재시도하는 것만으로 제공자가 원 응답을 재생해 주고,
 * 두 번째 청구는 일어나지 않는다.
 *
 * <p><b>{@code UNKNOWN}은 실패가 아니다.</b> 타임아웃을 {@code FAILED}로 적으면 이미 승인된
 * 돈을 놓치고 매물을 다시 판다. 그래서 미확정은 미확정으로 적고 대사에 넘긴다.
 */
@Service
public class PaymentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(PaymentOrchestrator.class);

    private final PaymentRepository paymentRepository;
    private final PaymentFinalizer finalizer;
    private final PaymentMethodReader paymentMethodReader;
    private final CardPaymentGateway cardPaymentGateway;

    /**
     * 순환 참조를 끊기 위한 지연 조회.
     *
     * <p>매칭이 승인을 부르고(SEQ-01), 승인 실패가 다시 매칭을 부른다(SEQ-05). 도메인상 실재하는
     * 순환이라 한쪽을 지연시키는 것 말고는 방법이 없다. 생성자에서 바로 받으면 부팅이 실패한다.
     */
    private final ObjectProvider<ListingMatchingService> matchingServiceProvider;

    /** 승인 후 확정 실패의 복구(SEQ-08). 돈이 나간 뒤의 유일한 출구다. */
    private final ApprovalCompensationService compensationService;

    public PaymentOrchestrator(
            PaymentRepository paymentRepository,
            PaymentFinalizer finalizer,
            PaymentMethodReader paymentMethodReader,
            CardPaymentGateway cardPaymentGateway,
            ObjectProvider<ListingMatchingService> matchingServiceProvider,
            ApprovalCompensationService compensationService) {

        this.paymentRepository = paymentRepository;
        this.finalizer = finalizer;
        this.paymentMethodReader = paymentMethodReader;
        this.cardPaymentGateway = cardPaymentGateway;
        this.matchingServiceProvider = matchingServiceProvider;
        this.compensationService = compensationService;
    }

    /**
     * 선점이 커밋된 결제 하나를 승인한다.
     *
     * <p><b>트랜잭션 안에서 부르면 안 된다.</b> 외부 호출이 그 트랜잭션에 들어가고, 매칭 경로에서는
     * 매물 잠금을 쥔 채 카드사를 기다리게 된다.
     */
    public void authorize(Long paymentId) {
        if (!isReadyToAuthorize(paymentId)) {
            return;
        }
        Payment payment = paymentRepository.findById(paymentId).orElseThrow();
        if (payment.getProviderIdempotencyKey() == null && findBillingKey(payment).isEmpty()) {
            // 멱등키가 없으면 아직 아무것도 보내지 않은 것이라 청구가 있을 수 없다. 명확한 실패로
            // 끝낸다. 키가 이미 있으면 다른 실행이 보낸 결제이므로 여기서 판정하지 않는다.
            log.warn("빌링키가 없어 승인할 수 없다. payment={}", paymentId);
            rematchAfter(finalizer.finalizeFailure(paymentId));
            return;
        }
        String idempotencyKey = finalizer.commitIdempotencyMarker(paymentId);
        if (idempotencyKey == null) {
            return; // 확인과 마커 사이에 다른 실행이 결제를 끝냈다. 보낼 것이 없다.
        }
        issueAndFinalize(paymentId, idempotencyKey);
    }

    /**
     * 같은 결제수단의 승인을 직렬화한다({@code AP-PAY-002}).
     *
     * <p>한 카드에 두 승인이 동시에 떠 있으면 한도 판정이 도착 순서에 따라 달라져, 재현되지 않는
     * 실패가 생긴다. 선행 결제가 있으면 <b>멱등키를 커밋하지 않은 채</b> 둔다 — 그 {@code null}이
     * 곧 "아직 발행하지 않았다"는 표지이고, 재개 스케줄러가 그 집합을 찾는 방법이다.
     */
    private boolean isReadyToAuthorize(Long paymentId) {
        Payment payment = paymentRepository.findById(paymentId).orElse(null);
        if (payment == null || payment.getStatus() != PaymentStatus.REQUESTED) {
            return false;
        }
        // 자동구매만 이 경로를 탄다. 사람이 등록 카드로 사는 결제도 payment_method_id를
        // 채우므로 그 컬럼으로는 갈라지지 않는다 — agent_id가 진짜 판별자다.
        if (payment.getAgentId() == null || payment.getPaymentMethodId() == null) {
            return false;
        }
        long open = paymentRepository.countOpenOnPaymentMethod(payment.getPaymentMethodId(), paymentId);
        if (open > 0) {
            log.debug("선행 결제가 있어 승인을 미룬다. payment={}, open={}", paymentId, open);
            return false;
        }
        return true;
    }

    /**
     * 마커가 이미 커밋된 결제의 승인을 발행하고 결과를 확정한다.
     *
     * <p>대사 스케줄러가 같은 멱등키로 재시도할 때도 이 경로를 쓴다. 키를 넘겨받는 형태인 것이
     * 중요하다 — 여기서 채번하면 재시도가 새 키를 쓰게 되고 두 번째 청구가 일어난다.
     *
     * <p><b>빌링키가 없으면 아무것도 바꾸지 않고 돌아간다.</b> 위젯으로 낸 결제와 승인 뒤에 카드가
     * 해지된 결제가 그렇다. 다시 보낼 수 없을 뿐이지 처음 보낸 승인이 실패한 것은 아니다. 여기서
     * 실패로 적으면 돈이 빠진 결제의 매물이 다시 팔린다. 호출자가 주문 조회로 판별한다.
     */
    public void issueAndFinalize(Long paymentId, String idempotencyKey) {
        Payment payment = paymentRepository.findById(paymentId).orElseThrow();
        String billingKey = findBillingKey(payment).orElse(null);
        if (billingKey == null) {
            log.info("같은 키로 다시 보낼 수 없는 결제다. 주문 조회로 판별한다. payment={}", paymentId);
            return;
        }

        CardPaymentGateway.CardApproval approval;
        try {
            // ---- 외부 호출 구간. 트랜잭션 밖이며 정확히 1회다 ----
            approval = cardPaymentGateway.approve(
                    idempotencyKey,
                    payment.getProviderOrderId(),
                    billingKey,
                    // 빌링키를 발급할 때 쓴 값과 같아야 토스가 승인한다.
                    com.getit.contract.CustomerKeys.of(payment.getBuyerId()),
                    payment.approvalAmount());
        } catch (UnsupportedOperationException e) {
            // 접점이 아직 구현되지 않았다는 뜻이다. 이건 제공자 결과가 아니라 우리 쪽 결함이므로
            // UNKNOWN으로 적지 않고 그대로 올린다 — 적어 버리면 미구현이 타임아웃과 구별되지
            // 않고, 결제가 조용히 미확정으로 쌓이면서 매물이 PAYMENT_PENDING에 갇힌다.
            throw e;
        } catch (RuntimeException e) {
            // 그 밖의 예외는 "실패"가 아니라 "모른다"다. 성공했는데 응답만 잃었을 수 있다.
            log.warn("승인 호출이 응답을 남기지 않았다. 미확정으로 적는다. payment={}", paymentId, e);
            finalizer.markUnknown(paymentId, Instant.now());
            return;
        }
        apply(paymentId, approval);
    }

    private Optional<String> findBillingKey(Payment payment) {
        return Optional.ofNullable(payment.getPaymentMethodId()).flatMap(paymentMethodReader::findBillingKey);
    }

    /**
     * 제공자 결과 세 갈래를 각자의 확정 경로로 보낸다.
     *
     * <p>대사의 주문 조회 결과도 여기로 온다. 조회로 확인한 승인도 똑같이 돈이 나간 상태라, 확정에
     * 실패하면 보상까지 가야 한다.
     */
    void apply(Long paymentId, CardPaymentGateway.CardApproval approval) {
        ProviderOutcome outcome = approval.outcome();
        if (outcome == ProviderOutcome.SUCCEEDED) {
            try {
                finalizer.finalizeSuccess(paymentId, approval.providerPaymentKey(), Instant.now());
            } catch (UnsupportedOperationException e) {
                throw e;
            } catch (RuntimeException e) {
                // 승인은 이미 성공했다. 돈이 나간 상태이므로 여기서 포기하면 안 된다 —
                // 주문 완성을 다시 시도하고, 끝내 안 되면 카드 취소로 상쇄한다(SEQ-08).
                log.warn("승인 후 확정에 실패했다. 복구로 넘긴다. payment={}", paymentId, e);
                compensationService.recover(paymentId, approval.providerPaymentKey(), Instant.now(), null);
            }
        } else if (outcome == ProviderOutcome.FAILED) {
            rematchAfter(finalizer.finalizeFailure(paymentId));
        } else {
            finalizer.markUnknown(paymentId, Instant.now());
        }
    }

    /** 실패 확정이 커밋된 <b>뒤에</b> 다음 후보를 찾는다(SEQ-05). */
    private void rematchAfter(Long listingId) {
        if (listingId == null) {
            return;
        }
        ListingMatchingService matching = matchingServiceProvider.getIfAvailable();
        if (matching != null) {
            matching.rematchAfterFailure(listingId);
        }
    }
}
