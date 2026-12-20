package com.getit.refund;

import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ProviderOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 환불 카드 취소의 실행과 복구. 정본은 trade-api.md §6.2와 {@code AP-ORDER-007}·
 * {@code AP-PAY-011}이다.
 *
 * <h2>정산과 정반대로 복구한다</h2>
 * 정산(SSAFY)은 유실 응답에 <b>재전송을 금지</b>하고 조회로만 대사한다. 환불(토스)은 반대로
 * <b>같은 {@code provider_idempotency_key}로 재전송하는 것이 1차 복구 수단</b>이다 — 제공자가
 * 저장된 원 응답을 그대로 재생해 주므로 두 번째 취소가 발생하지 않는다.
 *
 * <p>그래서 이 클래스에는 {@code financial_operation} 마커가 없다. 그 마커는 SSAFY 경계 전용이다.
 *
 * <h2>환불에는 지연이 없다</h2>
 * 정산 이체는 공연 시작 +24시간을 기다리지만({@code ESCROW-STATE-009}) 환불은 즉시 집어 간다.
 * 기다리는 이유가 "분쟁 창이 아직 열려 있다"인데, 환불은 그 분쟁의 <b>결과</b>이기 때문이다.
 *
 * <p><b>이 클래스에는 트랜잭션이 없다.</b> 경계는 전부 {@link RefundTransactions}에 있다.
 */
@Service
public class RefundExecutor {

    private static final Logger log = LoggerFactory.getLogger(RefundExecutor.class);

    private final RefundTransactions transactions;
    private final CardPaymentGateway cardPaymentGateway;

    public RefundExecutor(RefundTransactions transactions, CardPaymentGateway cardPaymentGateway) {
        this.transactions = transactions;
        this.cardPaymentGateway = cardPaymentGateway;
    }

    /**
     * 환불 하나를 카드 취소한다.
     *
     * <p>재전송해도 안전하므로 {@code UNKNOWN} 건에도 같은 메서드를 그대로 쓴다 — 정산처럼
     * 실행과 대사를 나눌 이유가 없다. 그것이 토스 멱등 보장의 요점이다.
     */
    public void execute(Long refundId) {
        RefundTransactions.Cancellation cancellation = transactions.prepare(refundId);
        if (cancellation == null) {
            return;
        }
        if (!cancellation.chargedCard()) {
            transactions.finalizeSuccess(refundId, null);
            return;
        }
        if (!cancellation.knowsPaymentKey()) {
            cancellation = withLookedUpPaymentKey(refundId, cancellation);
            if (cancellation == null) {
                return;
            }
        }
        CardPaymentGateway.CardCancellation result;
        try {
            // ---- 외부 호출 구간. 트랜잭션 밖이다.
            // 재시도도 같은 키로 오므로 제공자가 원 응답을 재생한다.
            result = cardPaymentGateway.cancel(
                    cancellation.providerIdempotencyKey(), cancellation.providerPaymentKey(),
                    // 승인한 상점에서만 취소된다. 빌링키로 승인했으면 빌링 상점, 위젯이면 위젯 상점이다.
                    cancellation.merchant());
        } catch (UnsupportedOperationException e) {
            // 접점 미구현은 제공자 결과가 아니다. UNKNOWN으로 적으면 사람이 확인할 근거가
            // 없는 건이 대사 큐에 쌓인다.
            throw e;
        } catch (RuntimeException e) {
            log.warn("환불 취소 호출이 응답을 남기지 않았다. 같은 키로 재전송해 대사한다. refund={}",
                    refundId, e);
            transactions.markUnknown(refundId);
            return;
        }

        if (result.outcome() == ProviderOutcome.SUCCEEDED) {
            transactions.finalizeSuccess(refundId, result.providerCancelKey());
        } else if (result.outcome() == ProviderOutcome.FAILED) {
            // 매입 마감 이후 거절 등. 같은 요청을 다시 보내도 답은 같으므로 사람이 푼다.
            // FAILED로 닫지 않는다 — 그러면 관리자 확정 API도 받지 않아 구매자 돈이 그대로 묶인다.
            log.error("카드 취소가 거절됐다. 관리자 확인으로 넘긴다. refund={}", refundId);
            transactions.escalate(refundId);
        } else {
            transactions.markUnknown(refundId);
        }
    }

    /**
     * 결제 키가 빈 결제(관리자 대사로 성공을 확정했다)의 키를 주문 조회로 찾는다.
     *
     * <p>전에는 키가 없으면 그 자리에서 관리자 확인으로 넘겨, 관리자가 성공으로 확정한 결제는 환불할
     * 때마다 사람이 제공자 콘솔에서 직접 취소해야 했다. 조회는 결제를 만들지 않으므로 반복해도
     * 안전하다. 조회가 응답을 남기지 않으면 결과 미확인으로 두어 재전송 주기가 다시 부르고, 오래 남으면
     * 에스컬레이션된다. 제공자가 승인된 적 없다고 하면 관리자 판정과 어긋나므로 취소하지 않고 넘긴다.
     *
     * @return 찾은 키를 실은 취소 값. 이번에는 취소하지 않을 때는 {@code null}
     */
    private RefundTransactions.Cancellation withLookedUpPaymentKey(
            Long refundId, RefundTransactions.Cancellation cancellation) {

        CardPaymentGateway.CardApproval looked;
        try {
            // ---- 외부 호출 구간. 트랜잭션 밖이다.
            looked = cardPaymentGateway.lookupByOrderId(
                    cancellation.providerOrderId(), cancellation.merchant());
        } catch (UnsupportedOperationException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("결제 키 조회가 응답을 남기지 않았다. 다음 주기에 다시 조회한다. refund={}", refundId, e);
            transactions.markUnknown(refundId);
            return null;
        }
        if (looked.outcome() == ProviderOutcome.SUCCEEDED && looked.providerPaymentKey() != null) {
            transactions.recordPaymentKey(cancellation.paymentId(), looked.providerPaymentKey());
            return cancellation.withPaymentKey(looked.providerPaymentKey());
        }
        if (looked.outcome() == ProviderOutcome.FAILED) {
            log.error("제공자가 승인된 적 없는 결제라고 답했다. 관리자 확인으로 넘긴다. refund={}", refundId);
            transactions.escalate(refundId);
            return null;
        }
        transactions.markUnknown(refundId);
        return null;
    }

    /**
     * 재전송으로도 풀리지 않은 건을 관리자에게 넘긴다({@code AP-ORDER-008}).
     *
     * <p>재전송을 몇 번이나 할지는 스케줄러가 정한다. 여기서는 "이제 그만하고 사람에게
     * 넘긴다"만 한다 — 폴링 일정을 코드에 박아 두지 않기 위해서다.
     */
    public void escalate(Long refundId) {
        transactions.escalate(refundId);
    }
}
