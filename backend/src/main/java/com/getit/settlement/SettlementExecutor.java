package com.getit.settlement;

import com.getit.contract.BankTransferGateway;
import com.getit.contract.ProviderOutcome;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 판매자 정산 이체의 실행과 복구. 정본은 trade-api.md §6.2와 {@code AP-ORDER-004}·
 * {@code AP-ORDER-008}이다.
 *
 * <h2>순서가 전부다</h2>
 * <ol>
 *   <li>{@code financial_operation}을 {@code PREPARED}로 만들고 같은 트랜잭션에서
 *       {@code STARTED}로 옮긴다({@link SettlementTransactions#prepareAndStart}).</li>
 *   <li>이체를 <b>정확히 한 번</b> 보낸다. DB 트랜잭션 밖이다.</li>
 *   <li>결과를 별도 트랜잭션에 적는다.</li>
 * </ol>
 *
 * <p>1번이 없으면 2번 직후에 서버가 죽었을 때 "보냈는지"를 알 방법이 없다. 토스 경계에서는
 * 멱등키가 그 답을 주지만 <b>SSAFY에는 그 보장이 없어서</b> 마커가 유일한 근거다.
 *
 * <h2>재이체는 어떤 경우에도 하지 않는다</h2>
 * 응답이 유실되면 {@code UNKNOWN}으로 적고 <b>거래 내역 조회로만</b> 대사한다. 조회로도
 * 판별이 안 되면 {@code REVIEW_REQUIRED}로 사람에게 넘긴다. 여기서 다시 보내면 두 번 나간다.
 *
 * <p>실패 재시도조차 원 요청의 재전송이 아니라 <b>새 {@code PREPARED} 자식 작업</b>이다
 * (새 기관거래고유번호 포함). 그래서 이 클래스에 "같은 작업을 다시 보내는" 경로가 없다.
 *
 * <p><b>이 클래스에는 트랜잭션이 없다.</b> 경계는 전부 {@link SettlementTransactions}에 있고,
 * 그래야 외부 호출이 트랜잭션 안으로 들어갈 수 없다.
 */
@Service
public class SettlementExecutor {

    private static final Logger log = LoggerFactory.getLogger(SettlementExecutor.class);

    private final SettlementTransactions transactions;
    private final BankTransferGateway bankTransferGateway;

    public SettlementExecutor(
            SettlementTransactions transactions, BankTransferGateway bankTransferGateway) {
        this.transactions = transactions;
        this.bankTransferGateway = bankTransferGateway;
    }

    /** 정산 하나를 이체한다. 호출 시점 판단(공연 시작 +24시간·분쟁 없음)은 조회가 이미 했다. */
    public void execute(Long settlementId) {
        SettlementTransactions.Marker marker = transactions.prepareAndStart(settlementId);
        if (marker == null) {
            return;
        }
        BankTransferGateway.TransferResult result;
        try {
            // ---- 외부 호출 구간. 트랜잭션 밖이며 정확히 1회다 ----
            result = bankTransferGateway.transfer(
                    marker.institutionTxId(), marker.bankCode(), marker.accountNo(),
                    marker.amount(), marker.summary());
        } catch (UnsupportedOperationException e) {
            // 접점 미구현은 제공자 결과가 아니다. UNKNOWN으로 적으면 사람이 확인할 근거가
            // 없는 건이 대사 큐에 쌓인다.
            throw e;
        } catch (RuntimeException e) {
            log.warn("정산 이체가 응답을 남기지 않았다. 재이체하지 않고 조회로 대사한다. settlement={}",
                    settlementId, e);
            transactions.finalizeUnknown(settlementId, marker.operationId());
            return;
        }

        if (result.outcome() == ProviderOutcome.SUCCEEDED) {
            transactions.finalizeSuccess(
                    settlementId, marker.operationId(), result.providerTransactionId());
        } else if (result.outcome() == ProviderOutcome.FAILED) {
            // 다시 보내는 것은 복구 스캔의 몫이다(retryIfDue). 실패 원인에 따라 백오프 뒤 또는 판매자가
            // 계좌를 다시 인증한 뒤다(AP-ORDER-008).
            transactions.finalizeFailure(settlementId, marker.operationId(), result.failureCode());
        } else {
            transactions.finalizeUnknown(settlementId, marker.operationId());
        }
    }

    /**
     * 실패한 정산을 다시 보낼 때가 됐으면 대기로 되돌린다. 실제 이체는 다음 {@link #execute}가 새 작업으로
     * 보낸다 — 여기서 보내지 않는 것은 공연 시각·분쟁 판단을 이체 스캔 한 곳에만 두기 위해서다.
     */
    public boolean retryIfDue(Long settlementId, Instant now) {
        return transactions.reopenIfDue(settlementId, now);
    }

    /** 이체를 보낸 뒤 결과를 적지 못하고 끊긴 정산을 {@link #reconcile}이 집을 수 있게 옮긴다. */
    public void markInterrupted(Long settlementId, Instant startedBefore) {
        transactions.markInterrupted(settlementId, startedBefore);
    }

    /**
     * 유실 응답을 거래 내역으로 대사한다({@code AP-ORDER-008}).
     *
     * <p>조회는 {@code HISTORY_LOOKUP} 자식 작업으로 남긴다. 원거래를 찾으면 성공이고, 찾지 못하면
     * {@code REVIEW_REQUIRED}다. 폴링을 이어 붙이지 않는다.
     */
    public void reconcile(Long settlementId) {
        SettlementTransactions.Lookup lookup = transactions.prepareLookup(settlementId);
        if (lookup == null) {
            return;
        }
        BankTransferGateway.TransferResult result;
        try {
            result = bankTransferGateway.lookupHistory(
                    lookup.bankCode(), lookup.accountNo(), lookup.summaryMarker());
        } catch (UnsupportedOperationException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("정산 거래 내역 조회에 실패했다. 관리자 확인으로 넘긴다. settlement={}", settlementId, e);
            transactions.escalate(settlementId, lookup.operationId());
            return;
        }

        if (result.outcome() == ProviderOutcome.SUCCEEDED) {
            transactions.finalizeSuccess(
                    settlementId, lookup.operationId(), result.providerTransactionId());
        } else {
            // 내역에서 찾지 못한 것은 이체가 안 나갔다는 증거가 아니다. 실패로 적지 않는다.
            transactions.escalate(settlementId, lookup.operationId());
        }
    }
}
