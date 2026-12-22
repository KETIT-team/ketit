package com.getit.settlement;

import com.getit.contract.NotificationService;
import com.getit.finance.FinancialOperation;
import com.getit.finance.FinancialOperationRepository;
import com.getit.finance.OperationType;
import com.getit.finance.OwnerType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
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
     * <p>보내는 곳은 <b>지금 인증된 계좌</b>다. 정산은 공연 뒤까지 기다리므로 그 사이 판매자가 계좌를
     * 바꿀 수 있고, 그러면 적어 둔 계좌의 인증이 풀린다({@code ACC-BANK-004}). 보낸 계좌는 선점과
     * 함께 정산 행에 다시 적어 거래 내역과 맞춰 볼 수 있게 한다.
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
        if (!"CONFIRMED".equals(lockOrderStatus(settlement.getOrderId()))) {
            // 스캔이 집은 뒤 분쟁이 접수됐다. 분쟁 접수도 이 주문 행을 먼저 잠그므로 둘 중 하나만 이긴다.
            return null;
        }
        Account account = findVerifiedAccount(settlement.getSellerId()).orElse(null);
        if (account == null) {
            // 매물 등록이 인증 계좌를 전제하므로(LIST-REG-007) 정상 경로에서는 없다.
            log.warn("정산 계좌를 찾을 수 없다. 관리자 확인으로 넘긴다. settlement={}", settlementId);
            settlement.requireReview();
            return null;
        }

        Instant now = Instant.now();
        if (settlementRepository.claimForTransfer(settlementId, account.id(), now) == 0) {
            return null;
        }
        // 재시도면 실패한 앞 작업을 부모로 잇는다. 원 작업을 다시 보내는 것이 아니라는 감사 근거다(ERD §5.5).
        Long previousTransfer = findTransferOperationId(settlementId);
        FinancialOperation operation = operationRepository.save(FinancialOperation.prepared(
                OwnerType.SETTLEMENT, settlementId, OperationType.ACCOUNT_TRANSFER, previousTransfer));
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
     *
     * <p>계좌는 <b>보냈던 계좌</b>를 쓴다. 그 뒤에 인증이 풀렸어도 거래 내역에는 그 계좌로 남아 있다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Lookup prepareLookup(Long settlementId) {
        Settlement settlement = settlementRepository.findById(settlementId).orElse(null);
        if (settlement == null || settlement.getStatus() != SettlementStatus.UNKNOWN) {
            return null;
        }
        Account account = findAccount(settlement.getLinkedAccountId());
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
        resolve(operationId, operation -> operation.succeed(providerTransactionId));

        notificationService.notify(settlement.getSellerId(), "SETTLEMENT_PAID", settlement.getOrderId(),
                "정산이 입금되었습니다",
                String.format(Locale.ROOT, "%,d", settlement.getAmount()) + "원이 등록하신 계좌로 입금되었습니다.",
                "/trade/" + settlement.getOrderId());
    }

    /**
     * 제공자가 이체를 실행하기 전에 거절했다({@code AP-ORDER-004}·{@code AP-ORDER-008}).
     *
     * <p><b>주문 상태는 바꾸지 않는다.</b> 이체가 실패했다고 확정된 거래가 되돌아가지는 않는다 —
     * 판매자에게 줄 돈이 남아 있을 뿐이고, 그건 재시도로 푼다. 재시도는 여기서 하지 않는다. 행을
     * {@code FAILED}로 남기면 복구 스캔({@link #reopenIfDue})이 다시 연다 — 실패를 적는 트랜잭션과
     * 다시 여는 트랜잭션을 나눠 두면 그 사이에 서버가 죽었을 때 행이 {@code FAILED}에 갇혔다.
     *
     * <ul>
     *   <li>받는 계좌 오류는 판매자만 고칠 수 있다. 같은 트랜잭션에서 판매자에게 알린다.</li>
     *   <li>그 밖의 실패가 {@value SettlementPolicy#MAX_RETRIES}회째면 {@code REVIEW_REQUIRED}로 올린다.</li>
     * </ul>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finalizeFailure(Long settlementId, Long operationId, String failureCode) {
        Settlement settlement = settlementRepository.findById(settlementId).orElse(null);
        if (settlement == null) {
            return;
        }
        settlement.fail(failureCode);
        resolve(operationId, FinancialOperation::fail);

        if (SettlementPolicy.isSellerFixable(failureCode)) {
            notificationService.notify(settlement.getSellerId(), "SETTLEMENT_FAILED", settlement.getOrderId(),
                    "정산금을 보내지 못했습니다",
                    "등록하신 계좌로 입금되지 않았습니다. 다른 계좌를 연결해 주시면 다시 보내 드립니다.",
                    "/my/accounts");
            return;
        }
        if (countTransfers(settlementId) >= SettlementPolicy.MAX_RETRIES) {
            log.warn("정산 이체가 {}회 실패했다. 관리자 확인으로 넘긴다. settlement={}, code={}",
                    SettlementPolicy.MAX_RETRIES, settlementId, failureCode);
            settlement.requireReview();
        }
    }

    /**
     * 관리자가 거래 내역으로 확인한 결과를 적는다({@code AP-REC-001}).
     *
     * <p><b>먼저 판정한 쪽만 이긴다.</b> 행을 잠근 뒤 확인 대기인지 다시 본다. 그러지 않으면 두 관리자가 동시에
     * 반대로 판정했을 때 늦은 "보내지 않았다"가 {@code SUCCEEDED}를 덮고, 복구 스캔이 이미 보낸 돈을 또 보낸다.
     *
     * <p>"보내지 않았다"로 확정하면 제공자 코드가 없으므로 플랫폼측 실패처럼 복구 스캔이 백오프 뒤 다시
     * 보낸다 — 그것도 실패하면 그 코드로 다시 갈린다.
     *
     * <p>자기 트랜잭션을 열지 않고 {@code AdminDecisionTransactions}에 얹힌다. 따로 커밋하면 판정 기록과 갈라진다.
     *
     * @return 이 판정을 적었으면 {@code true}, 이미 다른 판정이 끝났으면 {@code false}
     */
    @Transactional
    public boolean decideByAdmin(Long settlementId, Long operationId, boolean transferred) {
        Settlement settlement = settlementRepository.findByIdForUpdate(settlementId).orElseThrow();
        if (settlement.getStatus() != SettlementStatus.REVIEW_REQUIRED) {
            return false;
        }
        if (transferred) {
            // 제공자 거래 식별자는 관리자가 조회로 확인한 것이고 여기로 들어오지 않는다.
            // 같은 트랜잭션에 얹혀야 잠금이 이어진다. 프록시를 거치지 않는 호출이라 새로 열리지 않는다.
            finalizeSuccess(settlementId, operationId, null);
        } else {
            settlement.fail();
            resolve(operationId, FinancialOperation::fail);
        }
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finalizeUnknown(Long settlementId, Long operationId) {
        settlementRepository.findById(settlementId).ifPresent(Settlement::markUnknown);
        resolve(operationId, FinancialOperation::markUnknown);
    }

    /**
     * 이체를 보낸 뒤 결과를 적지 못하고 끊긴 정산을 미확정으로 옮긴다({@code AP-ORDER-008}).
     *
     * <p><b>다시 보내지 않는다.</b> 이체가 나갔는지 모르는 상태라 거래 내역 조회로만 판별한다.
     *
     * @param startedBefore 이 시각 이전에 보낸 건만. 응답을 기다리는 중인 이체를 건드리지 않기 위해서다
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markInterrupted(Long settlementId, Instant startedBefore) {
        if (settlementRepository.markStartedUnknown(settlementId, startedBefore, Instant.now()) == 0) {
            return;
        }
        resolve(findTransferOperationId(settlementId), FinancialOperation::markUnknown);
    }

    /** 조회로도 판별하지 못했다. 폴링을 이어 붙이지 않고 사람에게 넘긴다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void escalate(Long settlementId, Long operationId) {
        settlementRepository.findById(settlementId).ifPresent(Settlement::requireReview);
        resolve(operationId, FinancialOperation::requireReview);
    }

    /**
     * 실패한 정산을 다시 보낼 때가 됐으면 대기 상태로 되돌린다({@code AP-ORDER-008}).
     *
     * <p><b>원 작업을 재전송하지 않는다.</b> 다음 이체 스캔이 새 {@code PREPARED} 작업과 새
     * 기관거래고유번호로 보낸다({@link #prepareAndStart}). 때가 됐는지는 실패 원인이 정한다.
     *
     * <ul>
     *   <li>받는 계좌 오류: 실패 뒤에 판매자가 계좌를 다시 인증했다. 시간은 이 실패를 고치지 못한다.</li>
     *   <li>그 밖: 보낸 횟수에 따른 백오프가 지났다({@link SettlementPolicy#retryBackoff}).</li>
     * </ul>
     *
     * <p>주문이 {@code CONFIRMED}가 아니면 열지 않는다. 분쟁 환불로 닫은 정산도 {@code FAILED}다.
     *
     * @return 다시 열었으면 {@code true}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reopenIfDue(Long settlementId, Instant now) {
        Settlement settlement = settlementRepository.findById(settlementId).orElse(null);
        if (settlement == null || settlement.getStatus() != SettlementStatus.FAILED) {
            return false;
        }
        if (!"CONFIRMED".equals(lockOrderStatus(settlement.getOrderId()))) {
            return false;
        }
        Instant failedAt = settlement.getUpdatedAt();
        boolean due = SettlementPolicy.isSellerFixable(settlement.getFailureCode())
                ? sellerFixedAccount(settlement.getSellerId(), settlement.getLinkedAccountId(), failedAt)
                : !failedAt.plus(SettlementPolicy.retryBackoff(countTransfers(settlementId))).isAfter(now);
        if (!due) {
            return false;
        }
        // 발행 표시도 지워야 새 이체가 나간다.
        settlement.reopenForRetry();
        return true;
    }

    /**
     * 작업의 결과를 적는다. <b>조회 작업이면 그것이 판별한 원 이체에도 같은 결과를 적는다</b>(ERD §5.8).
     *
     * <p>원 이체가 {@code UNKNOWN}으로 남으면 감사 기록만 보고는 돈이 나갔는지 알 수 없다.
     *
     * @param operationId 받는 계좌가 없어 이체를 보내지도 못한 정산이면 {@code null}이다
     */
    private void resolve(Long operationId, Consumer<FinancialOperation> outcome) {
        if (operationId == null) {
            return;
        }
        FinancialOperation operation = operationRepository.findById(operationId).orElseThrow();
        outcome.accept(operation);
        if (operation.getOperationType() == OperationType.HISTORY_LOOKUP
                && operation.getParentOperationId() != null) {
            outcome.accept(operationRepository.findById(operation.getParentOperationId()).orElseThrow());
        }
    }

    // ---- 읽기 -----------------------------------------------------------
    // linked_account는 BE-1 소유라 읽기만 한다. 엔티티를 만들면 그쪽과 충돌한다.

    /**
     * 주문 행을 잠그고 지금 상태를 읽는다. 분쟁 접수({@code DisputeService.open})와 같은 행을 같은 순서(주문 →
     * 정산)로 잠가, 이체 선점과 분쟁 접수가 겹치면 먼저 잠근 쪽의 결과를 다른 쪽이 보고 판단한다.
     * 잠그는 읽기는 스냅숏이 아니라 커밋된 최신 값을 본다.
     */
    private String lockOrderStatus(Long orderId) {
        return jdbcClient.sql("SELECT status FROM `order` WHERE id = :id FOR UPDATE")
                .param("id", orderId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /** 판매자가 지금 인증해 둔 계좌. 한 사람에 하나뿐이다({@code ACC-BANK-004}). */
    private Optional<Account> findVerifiedAccount(Long sellerId) {
        return jdbcClient.sql("""
                        SELECT id, bank_code, account_no FROM linked_account
                        WHERE user_id = :seller AND verified_at IS NOT NULL
                        ORDER BY verified_at DESC, id DESC LIMIT 1
                        """)
                .param("seller", sellerId)
                .query(SettlementTransactions::mapAccount)
                .optional();
    }

    private Account findAccount(Long linkedAccountId) {
        return jdbcClient.sql("SELECT id, bank_code, account_no FROM linked_account WHERE id = :id")
                .param("id", linkedAccountId)
                .query(SettlementTransactions::mapAccount)
                .single();
    }

    private static Account mapAccount(ResultSet rs, int rowNumber) throws SQLException {
        return new Account(rs.getLong("id"), rs.getString("bank_code"), rs.getString("account_no"));
    }

    private long countTransfers(Long settlementId) {
        return operationRepository
                .findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType.SETTLEMENT, settlementId).stream()
                .filter(o -> o.getOperationType() == OperationType.ACCOUNT_TRANSFER)
                .count();
    }

    /** 거절된 계좌가 아닌 다른 계좌가 인증돼 있거나, 실패 뒤에 다시 인증했는가. 조건은 {@code findRetryable}과 같다. */
    private boolean sellerFixedAccount(Long sellerId, Long rejectedAccountId, Instant failedAt) {
        return jdbcClient.sql("""
                        SELECT COUNT(*) FROM linked_account
                        WHERE user_id = :seller AND verified_at IS NOT NULL
                          AND (id <> :rejected OR verified_at > :failedAt)
                        """)
                .param("seller", sellerId)
                .param("rejected", rejectedAccountId)
                .param("failedAt", failedAt)
                .query(Long.class)
                .single() > 0;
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

    private record Account(Long id, String bankCode, String accountNo) {
    }
}
