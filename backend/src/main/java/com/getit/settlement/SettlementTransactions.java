package com.getit.settlement;

import com.getit.contract.NotificationService;
import com.getit.finance.FinancialOperation;
import com.getit.finance.FinancialOperationRepository;
import com.getit.finance.OperationType;
import com.getit.finance.OwnerType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정산 실행의 트랜잭션 경계만 모은다. 조율은 {@link SettlementExecutor}가 한다.
 *
 * <p><b>왜 클래스를 나눴는가.</b> 같은 빈 안에서 자기 {@code @Transactional} 메서드를 부르면
 * 프록시를 거치지 않아 경계가 <b>조용히 사라진다.</b> 그러면 마커 커밋과 이체 발행이 한
 * 트랜잭션에 묶이고, 외부 호출이 트랜잭션 안으로 들어간다 — 이 티켓이 막으려는 바로 그 일이다.
 * 경계를 빈 경계로 만들어 그 실수를 불가능하게 둔다.
 */
@Service
public class SettlementTransactions {

    private static final Logger log = LoggerFactory.getLogger(SettlementTransactions.class);

    private final SettlementRepository settlementRepository;
    private final FinancialOperationRepository operationRepository;
    private final NotificationService notificationService;
    private final JdbcClient jdbcClient;

    public SettlementTransactions(
            SettlementRepository settlementRepository,
            FinancialOperationRepository operationRepository,
            NotificationService notificationService,
            JdbcClient jdbcClient) {

        this.settlementRepository = settlementRepository;
        this.operationRepository = operationRepository;
        this.notificationService = notificationService;
        this.jdbcClient = jdbcClient;
    }

    /**
     * 마커를 만들고 발행 표시까지 한 트랜잭션에 적는다. <b>이 커밋 뒤에만</b> 이체를 보낸다.
     *
     * <p>{@code settlement.provider_request_started_at}을 함께 적는 이유는 <b>분쟁 접수가 그
     * 컬럼으로 판정</b>되기 때문이다({@code SETTLEMENT_ALREADY_TRANSFERRED}). 마커만 적고 정산
     * 행을 안 건드리면, 돈이 나간 뒤에도 분쟁이 접수되는 창이 생긴다.
     *
     * <p>앞의 상태 검사는 헛일을 줄이는 빠른 탈출일 뿐이고, 발행 여부는
     * {@link SettlementRepository#claimForTransfer}가 정한다. 작업 행보다 <b>먼저</b> 선점해야
     * 진 쪽이 보내지도 않은 이체의 마커를 남기지 않는다.
     *
     * @return 발행해도 되면 필요한 값들, 아니면 {@code null}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Marker prepareAndStart(Long settlementId) {
        Settlement settlement = settlementRepository.findById(settlementId).orElse(null);
        if (settlement == null
                || settlement.getStatus() != SettlementStatus.REQUESTED
                || settlement.getProviderRequestStartedAt() != null) {
            return null;
        }
        Account account = findAccount(settlement.getLinkedAccountId()).orElse(null);
        if (account == null) {
            // 매물 등록이 인증 계좌를 전제하므로(LIST-REG-007) 정상 경로에서는 없다.
            log.warn("정산 계좌를 찾을 수 없다. 관리자 확인으로 넘긴다. settlement={}", settlementId);
            settlement.requireReview();
            return null;
        }

        Instant now = Instant.now();
        if (settlementRepository.claimForTransfer(settlementId, now) == 0) {
            return null;
        }
        FinancialOperation operation = operationRepository.save(FinancialOperation.prepared(
                OwnerType.SETTLEMENT, settlementId, OperationType.ACCOUNT_TRANSFER, null));
        operation.start(now);
        operationRepository.flush();

        return new Marker(
                operation.getId(),
                operation.getInstitutionTxId(),
                account.bankCode(),
                account.accountNo(),
                settlement.getAmount(),
                // 요약 텍스트가 유실 응답의 유일한 상관 키다(AP-ORDER-004).
                settlement.getProviderRequestId());
    }

    /**
     * 조회 자식 작업을 만든다.
     *
     * <p>원 작업을 재사용하지 않는 이유는, 재사용하면 감사 기록에서 "이체를 다시 보냈다"와
     * 구별되지 않기 때문이다. 조회는 상태를 바꾸지 않지만 흔적은 남아야 한다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Lookup prepareLookup(Long settlementId) {
        Settlement settlement = settlementRepository.findById(settlementId).orElse(null);
        if (settlement == null || settlement.getStatus() != SettlementStatus.UNKNOWN) {
            return null;
        }
        Account account = findAccount(settlement.getLinkedAccountId()).orElse(null);
        if (account == null) {
            settlement.requireReview();
            return null;
        }
        FinancialOperation lookup = operationRepository.save(FinancialOperation.prepared(
                OwnerType.SETTLEMENT, settlementId, OperationType.HISTORY_LOOKUP,
                findTransferOperationId(settlementId)));
        lookup.start(Instant.now());
        operationRepository.flush();

        return new Lookup(
                lookup.getId(), account.bankCode(), account.accountNo(),
                settlement.getProviderRequestId());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finalizeSuccess(Long settlementId, Long operationId, String providerTransactionId) {
        Settlement settlement = settlementRepository.findById(settlementId).orElseThrow();
        if (settlement.getStatus() == SettlementStatus.SUCCEEDED) {
            return;
        }
        settlement.succeed(providerTransactionId);
        // operationId가 null일 수 있다 — 수취 계좌를 못 찾아 이체를 아예 발행하지 못한 채
        // REVIEW_REQUIRED로 올라간 정산에는 원 작업이 없다(prepareLookup·escalate 참고).
        if (operationId != null) {
            operationRepository.findById(operationId)
                    .ifPresent(operation -> operation.succeed(providerTransactionId));
        }

        notificationService.notify(settlement.getSellerId(), "SETTLEMENT_PAID", settlement.getOrderId(),
                "정산이 입금되었습니다",
                settlement.getAmount() + "원이 등록하신 계좌로 입금되었습니다.",
                "/trade/" + settlement.getOrderId());
    }

    /**
     * 명확한 실패.
     *
     * <p><b>주문 상태는 바꾸지 않는다.</b> 이체가 실패했다고 확정된 거래가 되돌아가지는 않는다 —
     * 판매자에게 줄 돈이 남아 있을 뿐이고, 그건 재시도로 푼다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finalizeFailure(Long settlementId, Long operationId) {
        settlementRepository.findById(settlementId).ifPresent(Settlement::fail);
        if (operationId != null) {
            operationRepository.findById(operationId).ifPresent(FinancialOperation::fail);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finalizeUnknown(Long settlementId, Long operationId) {
        settlementRepository.findById(settlementId).ifPresent(Settlement::markUnknown);
        operationRepository.findById(operationId).ifPresent(FinancialOperation::markUnknown);
    }

    /** 조회로도 판별하지 못했다. 폴링을 이어 붙이지 않고 사람에게 넘긴다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void escalate(Long settlementId, Long operationId) {
        settlementRepository.findById(settlementId).ifPresent(Settlement::requireReview);
        if (operationId != null) {
            operationRepository.findById(operationId).ifPresent(FinancialOperation::requireReview);
        }
    }

    /**
     * 플랫폼측 원인 실패의 자동 재시도({@code AP-ORDER-008}).
     *
     * <p><b>원 작업을 재전송하지 않는다.</b> 실패한 작업을 부모로 하는 새 {@code PREPARED}
     * 작업을 만들고 새 기관거래고유번호를 쓴다. 정산 행은 다시 {@code REQUESTED}로 돌아가
     * 다음 스캔에 잡힌다.
     *
     * <p>연속 {@value SettlementPolicy#MAX_RETRIES}회로 한도에 닿으면 {@code REVIEW_REQUIRED}로
     * 올린다. 무한 재시도를 두지 않기 위한 상한이다.
     *
     * @return 재시도를 예약했으면 {@code true}, 한도에 닿아 에스컬레이션했으면 {@code false}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean scheduleRetry(Long settlementId) {
        Settlement settlement = settlementRepository.findById(settlementId).orElse(null);
        if (settlement == null || settlement.getStatus() != SettlementStatus.FAILED) {
            return false;
        }
        long attempts = operationRepository
                .findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType.SETTLEMENT, settlementId).stream()
                .filter(o -> o.getOperationType() == OperationType.ACCOUNT_TRANSFER)
                .count();
        if (attempts >= SettlementPolicy.MAX_RETRIES) {
            settlement.requireReview();
            return false;
        }
        // 다음 스캔이 집어 가도록 되돌린다. 발행 표시도 지워야 새 이체가 나간다.
        settlement.reopenForRetry();
        return true;
    }

    // ---- 읽기 -----------------------------------------------------------

    /** {@code linked_account}는 BE-1 소유라 읽기만 한다. 엔티티를 만들면 그쪽과 충돌한다. */
    private Optional<Account> findAccount(Long linkedAccountId) {
        return jdbcClient.sql("""
                        SELECT bank_code, account_no FROM linked_account
                        WHERE id = :id AND verified_at IS NOT NULL
                        """)
                .param("id", linkedAccountId)
                .query((rs, n) -> new Account(rs.getString("bank_code"), rs.getString("account_no")))
                .optional();
    }

    private Long findTransferOperationId(Long settlementId) {
        List<FinancialOperation> operations = operationRepository
                .findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType.SETTLEMENT, settlementId);
        return operations.stream()
                .filter(o -> o.getOperationType() == OperationType.ACCOUNT_TRANSFER)
                .map(FinancialOperation::getId)
                .reduce((first, second) -> second)
                .orElse(null);
    }

    /** 발행에 필요한 값. 트랜잭션 밖으로 들고 나가는 것이라 엔티티를 넘기지 않는다. */
    public record Marker(
            Long operationId, String institutionTxId, String bankCode, String accountNo,
            int amount, String summary) {
    }

    public record Lookup(
            Long operationId, String bankCode, String accountNo, String summaryMarker) {
    }

    private record Account(String bankCode, String accountNo) {
    }
}
