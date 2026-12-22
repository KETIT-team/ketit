package com.getit.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import com.getit.contract.BankTransferGateway;
import com.getit.contract.ProviderOutcome;
import com.getit.finance.FinancialOperation;
import com.getit.finance.FinancialOperationRepository;
import com.getit.finance.FinancialOperationStatus;
import com.getit.finance.OperationType;
import com.getit.finance.OwnerType;
import com.getit.order.AutoConfirmService;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.order.OrderStatus;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 자동확정과 정산 이체 실행. 정본은 trade-api.md §6.2·order-api.md §6.2와
 * {@code ESCROW-STATE-003}·{@code ESCROW-STATE-009}·{@code AP-ORDER-003~008}이다.
 *
 * <p>실제 MySQL(Testcontainers)에서 돈다. 자동확정과 정산 대상 조회가 모두
 * {@code listing → performance_session} 조인 위의 네이티브 질의라 H2로는 검증되지 않는다.
 *
 * <p><b>이 영역에는 엔드포인트가 없다</b>(order-api.md §6.2). 그래서 MockMvc가 아니라 서비스를
 * 직접 부른다 — 관리자용 강제 실행 경로를 만들지 않기로 한 결정이 테스트 모양에도 나타난다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class SettlementExecutionTest {

    private static final long BUYER = 2001L;
    private static final long SELLER = 2002L;
    private static final long PERFORMANCE = 2101L;
    private static final int TOTAL = 213_000;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private SettlementRepository settlementRepository;

    @Autowired
    private FinancialOperationRepository operationRepository;

    @Autowired
    private AutoConfirmService autoConfirmService;

    @Autowired
    private SettlementExecutor executor;

    @Autowired
    private SettlementTransactions transactions;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private BankTransferGateway bankTransferGateway;

    private long accountId;

    @BeforeEach
    void setUp() {
        insertUser(BUYER, "buyer@getit.test", "구매자");
        insertUser(SELLER, "seller@getit.test", "판매자");
        accountId = insertVerifiedAccount(SELLER);
        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-SETTLE', '정산 테스트 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
    }

    // ---- 자동확정 ---------------------------------------------------------

    @Test
    @DisplayName("시한이 지난 PAID·TICKET_SENT는 확정되고 정산이 생긴다")
    void autoConfirmsDueOrders() {
        long paid = newOrder(sessionStartingDaysFromNow(-3), OrderStatus.PAID);
        long sent = newOrder(sessionStartingDaysFromNow(-3), OrderStatus.TICKET_SENT);

        List<Long> due = orderRepository.findAutoConfirmable(Instant.now(), 100);
        assertThat(due).containsExactlyInAnyOrder(paid, sent);

        due.forEach(autoConfirmService::confirm);

        assertThat(orderRepository.findById(paid).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CONFIRMED);
        assertThat(orderRepository.findById(sent).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CONFIRMED);
        assertThat(settlementRepository.findAll()).hasSize(2)
                .allSatisfy(s -> {
                    assertThat(s.getAmount()).isEqualTo(TOTAL);
                    assertThat(s.getStatus()).isEqualTo(SettlementStatus.REQUESTED);
                    // 행만 만들고 이체는 아직 나가지 않았다.
                    assertThat(s.getProviderRequestStartedAt()).isNull();
                });
    }

    @Test
    @DisplayName("시한 전 주문과 분쟁 중 주문은 스캔에 잡히지 않는다")
    void skipsNotDueAndDisputed() {
        long tooEarly = newOrder(sessionStartingDaysFromNow(3), OrderStatus.PAID);
        long disputed = newOrder(sessionStartingDaysFromNow(-3), OrderStatus.PAID);
        openDispute(disputed);

        assertThat(orderRepository.findAutoConfirmable(Instant.now(), 100))
                .doesNotContain(tooEarly, disputed);
    }

    @Test
    @DisplayName("스캔 이후 분쟁이 들어오면 확정하지 않는다")
    void disputeAfterScanBlocksConfirm() {
        long orderId = newOrder(sessionStartingDaysFromNow(-3), OrderStatus.PAID);
        // 스캔과 확정 트랜잭션 사이에 분쟁이 접수된 상황.
        openDispute(orderId);

        assertThat(autoConfirmService.confirm(orderId)).isFalse();
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.PAID);
        assertThat(settlementRepository.findAll()).isEmpty();
    }

    // ---- 이체 시점 --------------------------------------------------------

    @Test
    @DisplayName("공연 시작 +24시간 전에는 확정됐어도 이체하지 않는다")
    void doesNotTransferBeforeWindow() {
        long orderId = newOrder(sessionStartingDaysFromNow(3), OrderStatus.PAID);
        autoConfirmService.confirm(orderId);
        // 시한 전이라 확정 자체가 안 됐다. 정산을 손으로 만들어 이체 조건만 본다.
        Settlement settlement = settlementRepository.save(Settlement.requested(
                orderId, SELLER, accountId, TOTAL, "req-early", "00000000000000000001"));

        assertThat(settlementRepository.findTransferable(Instant.now(), 100))
                .doesNotContain(settlement);
        verify(bankTransferGateway, never())
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());
    }

    @Test
    @DisplayName("분쟁이 열려 있으면 시한이 지나도 이체하지 않는다")
    void doesNotTransferWhileDisputed() {
        long orderId = confirmedOrderPastWindow();
        openDispute(orderId);

        assertThat(settlementRepository.findTransferable(Instant.now(), 100)).isEmpty();
    }

    // ---- 이체 실행 --------------------------------------------------------

    @Test
    @DisplayName("마커를 커밋한 뒤에 이체하고, 성공하면 정산과 작업이 함께 확정된다")
    void transfersAfterMarker() {
        long orderId = confirmedOrderPastWindow();
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-1"));

        executor.execute(settlement.getId());

        Settlement after = settlementRepository.findById(settlement.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(SettlementStatus.SUCCEEDED);
        assertThat(after.getProviderTransactionId()).isEqualTo("tx-1");
        assertThat(after.getProviderRequestStartedAt()).isNotNull();

        List<FinancialOperation> operations = operationRepository
                .findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType.SETTLEMENT, settlement.getId());
        assertThat(operations).hasSize(1);
        assertThat(operations.getFirst().getStatus()).isEqualTo(FinancialOperationStatus.SUCCEEDED);
        assertThat(operations.getFirst().getOperationType()).isEqualTo(OperationType.ACCOUNT_TRANSFER);
        // 이체 요약에 상관 키를 실어야 유실 응답을 거래 내역에서 찾을 수 있다.
        verify(bankTransferGateway).transfer(
                eq(operations.getFirst().getInstitutionTxId()),
                eq("088"), eq("1234567890123456"), eq(TOTAL), eq(after.getProviderRequestId()));
    }

    @Test
    @DisplayName("입금 알림의 금액은 다른 알림처럼 천 단위로 끊는다")
    void paidNotificationFormatsAmount() {
        long orderId = confirmedOrderPastWindow();
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-1"));

        executor.execute(settlement.getId());

        assertThat(jdbcClient.sql("SELECT body FROM notification WHERE user_id = :id AND type = 'SETTLEMENT_PAID'")
                .param("id", SELLER).query(String.class).single())
                .isEqualTo("213,000원이 등록하신 계좌로 입금되었습니다.");
    }

    @Test
    @DisplayName("이미 발행한 정산은 두 번 이체하지 않는다 — 재시작 후에도 마찬가지다")
    void neverSendsTwice() {
        long orderId = confirmedOrderPastWindow();
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willThrow(new IllegalStateException("timeout"));

        executor.execute(settlement.getId());
        // 재시작을 흉내 낸다. 마커가 STARTED이므로 두 번째 발행이 없어야 한다.
        executor.execute(settlement.getId());

        verify(bankTransferGateway, times(1))
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());
        assertThat(settlementRepository.findById(settlement.getId()).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.UNKNOWN);
    }

    /**
     * 두 실행이 <b>둘 다 "아직 안 보냈다"를 읽은 뒤에</b> 쓰도록 순서를 고정한다.
     *
     * <p>정산 행을 먼저 잠가 두면 두 실행은 잠그지 않는 읽기는 통과하고 UPDATE에서 멈춘다. 둘 다
     * 멈춘 것을 확인하고 놓아 주므로, 스레드 타이밍에 기대지 않고 매번 같은 경합이 생긴다.
     */
    @Test
    @DisplayName("같은 정산을 두 곳에서 동시에 실행해도 이체는 한 번만 나간다")
    void concurrentExecutionsTransferOnce() throws Exception {
        long orderId = confirmedOrderPastWindow();
        long settlementId = settlementRepository.findByOrderId(orderId).orElseThrow().getId();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-1"));

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            // 두 실행을 같은 출발선에 세운다. 선점은 주문 행을 먼저 잠그므로(분쟁 접수와 직렬화) 그 행을 쥐고
            // 둘 다 기다리게 한다. 둘 다 "아직 안 보냈다"를 읽은 뒤라, 진 쪽은 선점 문장의 조건이 막아야 한다.
            List<Future<?>> racers = new TransactionTemplate(transactionManager).execute(tx -> {
                jdbcClient.sql("SELECT id FROM `order` WHERE id = :id FOR UPDATE")
                        .param("id", orderId).query(Long.class).single();
                List<Future<?>> started = List.of(
                        pool.submit(() -> executor.execute(settlementId)),
                        pool.submit(() -> executor.execute(settlementId)));
                await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnRow("order") == 2);
                return started;
            });
            for (Future<?> racer : racers) {
                racer.get(30, TimeUnit.SECONDS);
            }
        }

        verify(bankTransferGateway, times(1))
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());
        // 진 쪽은 마커도 남기지 않는다. 남으면 감사 기록이 "두 번 보냈다"로 읽힌다.
        assertThat(operationRepository
                .findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType.SETTLEMENT, settlementId)).hasSize(1);
        assertThat(settlementRepository.findById(settlementId).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.SUCCEEDED);
    }

    @Test
    @DisplayName("응답이 유실되면 재이체하지 않고 거래 내역 조회로 대사한다")
    void reconcilesByHistoryLookup() {
        long orderId = confirmedOrderPastWindow();
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willThrow(new IllegalStateException("timeout"));
        executor.execute(settlement.getId());

        given(bankTransferGateway.lookupHistory(anyString(), anyString(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-found"));

        executor.reconcile(settlement.getId());

        assertThat(settlementRepository.findById(settlement.getId()).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.SUCCEEDED);
        // 이체는 여전히 1회다. 조회는 자식 작업으로 남는다.
        verify(bankTransferGateway, times(1))
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());
        List<FinancialOperation> operations = operationRepository
                .findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType.SETTLEMENT, settlement.getId());
        assertThat(operations).hasSize(2);
        assertThat(operations.get(1).getOperationType()).isEqualTo(OperationType.HISTORY_LOOKUP);
        assertThat(operations.get(1).getParentOperationId()).isEqualTo(operations.get(0).getId());
    }

    @Test
    @DisplayName("조회로도 판별하지 못하면 관리자 확인으로 넘긴다")
    void undeterminedGoesToReview() {
        long orderId = confirmedOrderPastWindow();
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willThrow(new IllegalStateException("timeout"));
        executor.execute(settlement.getId());

        given(bankTransferGateway.lookupHistory(anyString(), anyString(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.unknown());

        executor.reconcile(settlement.getId());

        assertThat(settlementRepository.findById(settlement.getId()).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.REVIEW_REQUIRED);
    }

    @Test
    @DisplayName("관리자가 보내지 않았다고 확정한 정산은 백오프가 지난 뒤 한 번만 다시 보낸다")
    void adminConfirmedFailureIsSentOnceMore() {
        long orderId = confirmedOrderPastWindow();
        long settlementId = settlementRepository.findByOrderId(orderId).orElseThrow().getId();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.unknown())
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-2"));
        given(bankTransferGateway.lookupHistory(anyString(), anyString(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.unknown());
        executor.execute(settlementId);
        executor.reconcile(settlementId);
        long firstTransfer = operationRepository
                .findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType.SETTLEMENT, settlementId).getFirst().getId();

        assertThat(transactions.decideByAdmin(settlementId, firstTransfer, false)).isTrue();
        // 판정이 이체를 부르지는 않는다. 때가 되기 전에는 스캔도 열지 않는다.
        assertThat(executor.retryIfDue(settlementId, Instant.now())).isFalse();
        executor.execute(settlementId);
        verify(bankTransferGateway, times(1))
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());

        Instant later = Instant.now().plus(Duration.ofHours(3));
        assertThat(executor.retryIfDue(settlementId, later)).isTrue();
        executor.execute(settlementId);
        // 다시 보낸 정산에는 늦은 판정도, 다음 스캔도 손대지 못한다.
        assertThat(transactions.decideByAdmin(settlementId, firstTransfer, false)).isFalse();
        assertThat(executor.retryIfDue(settlementId, later)).isFalse();
        executor.execute(settlementId);

        verify(bankTransferGateway, times(2))
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());
        assertThat(settlementRepository.findById(settlementId).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.SUCCEEDED);
    }

    @Test
    @DisplayName("플랫폼측 실패(잔액 부족)는 백오프가 지난 뒤 새 작업으로 다시 보내고 5회에서 사람에게 넘긴다")
    void retriesPlatformFailuresWithBackoffUpToLimit() {
        long orderId = confirmedOrderPastWindow();
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.failed("A1014"));

        executor.execute(settlement.getId());
        // 같은 주기에 다시 불려도 FAILED는 이체 대상이 아니다 — 바로 다시 보내면 5회가 5분 만에 끝난다.
        executor.execute(settlement.getId());
        verify(bankTransferGateway, times(1))
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());
        Settlement failed = settlementRepository.findById(settlement.getId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(SettlementStatus.FAILED);
        assertThat(failed.getFailureCode()).isEqualTo("A1014");
        assertThat(executor.retryIfDue(settlement.getId(), Instant.now())).isFalse();

        for (int attempt = 2; attempt <= SettlementPolicy.MAX_RETRIES; attempt++) {
            assertThat(executor.retryIfDue(settlement.getId(), Instant.now().plus(Duration.ofHours(3)))).isTrue();
            executor.execute(settlement.getId());
        }

        // 원 요청을 재전송한 것이 아니라 매번 새 작업(새 기관거래고유번호)이고, 앞 작업을 부모로 잇는다.
        List<FinancialOperation> transfers = operationRepository
                .findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType.SETTLEMENT, settlement.getId());
        assertThat(transfers).hasSize(SettlementPolicy.MAX_RETRIES);
        assertThat(transfers.stream().map(FinancialOperation::getInstitutionTxId).distinct())
                .hasSize(SettlementPolicy.MAX_RETRIES);
        assertThat(transfers.get(0).getParentOperationId()).isNull();
        for (int i = 1; i < transfers.size(); i++) {
            assertThat(transfers.get(i).getParentOperationId()).isEqualTo(transfers.get(i - 1).getId());
        }
        assertThat(settlementRepository.findById(settlement.getId()).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.REVIEW_REQUIRED);
        assertThat(executor.retryIfDue(settlement.getId(), Instant.now().plus(Duration.ofDays(1)))).isFalse();
    }

    @Test
    @DisplayName("상대 계좌측 실패는 판매자에게 알리고, 판매자가 계좌를 다시 인증하면 새 계좌로 다시 보낸다")
    void retriesSellerFixableFailureAfterRelink() {
        long orderId = confirmedOrderPastWindow();
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.failed("A1003"));

        executor.execute(settlement.getId());

        assertThat(settlementRepository.findById(settlement.getId()).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.FAILED);
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM notification WHERE user_id = :seller AND type = 'SETTLEMENT_FAILED'")
                .param("seller", SELLER).query(Long.class).single()).isEqualTo(1);
        // 판매자가 고치기 전에는 시간이 아무리 지나도 다시 보내지 않고, 스캔도 이 건을 집지 않는다.
        Instant later = Instant.now().plus(Duration.ofDays(2));
        assertThat(settlementRepository.findRetryable(later, SettlementPolicy.SELLER_FIXABLE_CODES, 50))
                .extracting(Settlement::getId).doesNotContain(settlement.getId());
        assertThat(executor.retryIfDue(settlement.getId(), later)).isFalse();

        replaceAccount("9999000011112222");
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-relinked"));

        assertThat(settlementRepository.findRetryable(Instant.now(), SettlementPolicy.SELLER_FIXABLE_CODES, 50))
                .extracting(Settlement::getId).contains(settlement.getId());
        assertThat(executor.retryIfDue(settlement.getId(), Instant.now())).isTrue();
        executor.execute(settlement.getId());

        verify(bankTransferGateway).transfer(
                anyString(), eq("088"), eq("9999000011112222"), eq(TOTAL), anyString());
        assertThat(settlementRepository.findById(settlement.getId()).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.SUCCEEDED);
    }

    @Test
    @DisplayName("이체가 나가 있는 사이 바꾼 계좌로도 다시 보낸다 — 옛 계좌의 거절이 계좌 교체보다 늦게 적혀도")
    void retriesWhenAccountWasReplacedDuringTheTransfer() {
        Settlement settlement = settlementRepository.findByOrderId(confirmedOrderPastWindow()).orElseThrow();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willAnswer(call -> {
                    // 은행이 옛 계좌를 거절하기 직전에 판매자가 새 계좌를 인증했다.
                    replaceAccount("9999000011112222");
                    return BankTransferGateway.TransferResult.failed("A1003");
                })
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-new-account"));

        executor.execute(settlement.getId());

        assertThat(settlementRepository.findRetryable(Instant.now(), SettlementPolicy.SELLER_FIXABLE_CODES, 50))
                .extracting(Settlement::getId).contains(settlement.getId());
        assertThat(executor.retryIfDue(settlement.getId(), Instant.now())).isTrue();
        executor.execute(settlement.getId());

        verify(bankTransferGateway).transfer(
                anyString(), eq("088"), eq("9999000011112222"), eq(TOTAL), anyString());
        assertThat(settlementRepository.findById(settlement.getId()).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.SUCCEEDED);
    }

    @Test
    @DisplayName("이체 직후 서버가 꺼지고 계좌까지 바뀌어도, 보냈던 계좌의 내역을 보고 다시 보내지 않는다")
    void interruptedTransferIsLookedUpAtTheOldAccountAfterReplacement() {
        long settlementId = settlementRepository.findByOrderId(confirmedOrderPastWindow()).orElseThrow().getId();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willThrow(new Error("서버가 꺼졌다"));
        assertThatThrownBy(() -> executor.execute(settlementId)).isInstanceOf(Error.class);
        replaceAccount("9999000011112222");
        given(bankTransferGateway.lookupHistory(anyString(), eq("1234567890123456"), anyString()))
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-found"));
        SettlementScheduler scheduler = new SettlementScheduler(settlementRepository, executor);

        anHourPasses();
        scheduler.transferDue();
        scheduler.reconcileStartedUnsettled();
        anHourPasses();
        scheduler.reconcileUnknown();

        assertThat(settlementRepository.findById(settlementId).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.SUCCEEDED);
        verify(bankTransferGateway, times(1))
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());
    }

    @Test
    @DisplayName("내역을 조회하고 적기 전에 서버가 꺼지면 다시 조회할 뿐 다시 보내지 않는다")
    void crashAfterLookupIsLookedUpAgain() {
        long settlementId = settlementRepository.findByOrderId(confirmedOrderPastWindow()).orElseThrow().getId();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willThrow(new IllegalStateException("timeout"));
        executor.execute(settlementId);
        given(bankTransferGateway.lookupHistory(anyString(), anyString(), anyString()))
                .willThrow(new Error("서버가 꺼졌다"))
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-found"));
        assertThatThrownBy(() -> executor.reconcile(settlementId)).isInstanceOf(Error.class);
        SettlementScheduler scheduler = new SettlementScheduler(settlementRepository, executor);

        anHourPasses();
        scheduler.transferDue();
        scheduler.reconcileUnknown();

        assertThat(settlementRepository.findById(settlementId).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.SUCCEEDED);
        verify(bankTransferGateway, times(1))
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());
    }

    private void anHourPasses() {
        jdbcClient.sql("""
                UPDATE settlement SET provider_request_started_at = provider_request_started_at - INTERVAL 1 HOUR,
                                      updated_at = updated_at - INTERVAL 1 HOUR
                """).update();
    }

    @Test
    @DisplayName("환불로 끝난 주문의 정산(FAILED)은 다시 열지 않는다")
    void doesNotReopenTerminatedSettlement() {
        long orderId = confirmedOrderPastWindow();
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();
        jdbcClient.sql("UPDATE settlement SET status = 'FAILED', updated_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 DAY) WHERE id = :id")
                .param("id", settlement.getId()).update();
        jdbcClient.sql("UPDATE `order` SET status = 'REFUND_PENDING' WHERE id = :id").param("id", orderId).update();

        assertThat(settlementRepository.findRetryable(Instant.now(), SettlementPolicy.SELLER_FIXABLE_CODES, 50))
                .extracting(Settlement::getId).doesNotContain(settlement.getId());
        assertThat(executor.retryIfDue(settlement.getId(), Instant.now())).isFalse();
    }

    // ---- 이체 뒤에 끊긴 정산 ------------------------------------------------

    @Test
    @DisplayName("이체를 보낸 직후 서버가 죽은 정산은 다시 보내지 않고 조회로 완성한다")
    void interruptedTransferIsReconciledNotResent() {
        long settlementId = settlementRepository.findByOrderId(confirmedOrderPastWindow())
                .orElseThrow().getId();
        // 발행 표시까지 커밋하고 결과를 적기 전에 죽은 상태다.
        transactions.prepareAndStart(settlementId);
        jdbcClient.sql("""
                        UPDATE settlement
                        SET provider_request_started_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 HOUR),
                            updated_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 HOUR)
                        WHERE id = :id
                        """)
                .param("id", settlementId).update();
        given(bankTransferGateway.lookupHistory(anyString(), anyString(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-found"));
        SettlementScheduler scheduler = new SettlementScheduler(settlementRepository, executor);

        scheduler.transferDue();
        scheduler.reconcileStartedUnsettled();
        assertThat(settlementRepository.findById(settlementId).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.UNKNOWN);
        jdbcClient.sql("UPDATE settlement SET updated_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 HOUR)").update();
        scheduler.reconcileUnknown();

        assertThat(settlementRepository.findById(settlementId).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.SUCCEEDED);
        verify(bankTransferGateway, never())
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());
    }

    @Test
    @DisplayName("방금 이체를 보낸 정산은 끊긴 것으로 보지 않는다 — 응답을 기다리는 중일 수 있다")
    void freshTransferIsLeftAlone() {
        long settlementId = settlementRepository.findByOrderId(confirmedOrderPastWindow())
                .orElseThrow().getId();
        transactions.prepareAndStart(settlementId);

        new SettlementScheduler(settlementRepository, executor).reconcileStartedUnsettled();

        assertThat(settlementRepository.findById(settlementId).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.REQUESTED);
    }

    @Test
    @DisplayName("조회로 판별한 결과는 원래 이체 작업에도 남는다")
    void lookupResultIsWrittenToTheOriginalTransfer() {
        long settlementId = settlementRepository.findByOrderId(confirmedOrderPastWindow())
                .orElseThrow().getId();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willThrow(new IllegalStateException("timeout"));
        executor.execute(settlementId);
        given(bankTransferGateway.lookupHistory(anyString(), anyString(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-found"));

        executor.reconcile(settlementId);

        // 원 작업이 UNKNOWN으로 남으면 감사 기록만 보고는 돈이 나갔는지 알 수 없다.
        assertThat(operationRepository
                .findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType.SETTLEMENT, settlementId))
                .extracting(FinancialOperation::getStatus)
                .containsExactly(FinancialOperationStatus.SUCCEEDED, FinancialOperationStatus.SUCCEEDED);
    }

    // ---- 계좌를 바꾼 판매자 --------------------------------------------------

    @Test
    @DisplayName("정산을 기다리는 동안 판매자가 계좌를 바꾸면 지금 인증된 계좌로 보낸다")
    void transfersToTheCurrentlyVerifiedAccount() {
        long settlementId = settlementRepository.findByOrderId(confirmedOrderPastWindow())
                .orElseThrow().getId();
        long replacement = replaceAccount("9999000011112222");
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-1"));

        executor.execute(settlementId);

        verify(bankTransferGateway).transfer(
                anyString(), eq("088"), eq("9999000011112222"), eq(TOTAL), anyString());
        Settlement after = settlementRepository.findById(settlementId).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(SettlementStatus.SUCCEEDED);
        // 어디로 보냈는지가 행에 남아야 나중에 거래 내역과 맞춰 볼 수 있다.
        assertThat(after.getLinkedAccountId()).isEqualTo(replacement);
    }

    @Test
    @DisplayName("인증된 계좌가 하나도 없으면 이체하지 않고 사람에게 넘긴다")
    void noVerifiedAccountGoesToReview() {
        long settlementId = settlementRepository.findByOrderId(confirmedOrderPastWindow())
                .orElseThrow().getId();
        jdbcClient.sql("UPDATE linked_account SET verified_at = NULL").update();

        executor.execute(settlementId);

        assertThat(settlementRepository.findById(settlementId).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.REVIEW_REQUIRED);
        verify(bankTransferGateway, never())
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());
    }

    @Test
    @DisplayName("이체를 보낸 뒤 계좌를 바꿔도 조회는 보냈던 계좌로 한다")
    void looksUpTheAccountItWasSentTo() {
        long settlementId = settlementRepository.findByOrderId(confirmedOrderPastWindow())
                .orElseThrow().getId();
        given(bankTransferGateway.transfer(anyString(), anyString(), anyString(), anyInt(), anyString()))
                .willThrow(new IllegalStateException("timeout"));
        executor.execute(settlementId);
        replaceAccount("9999000011112222");
        given(bankTransferGateway.lookupHistory(anyString(), eq("1234567890123456"), anyString()))
                .willReturn(BankTransferGateway.TransferResult.succeeded("tx-found"));

        executor.reconcile(settlementId);

        assertThat(settlementRepository.findById(settlementId).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.SUCCEEDED);
    }

    // ---- 도우미 -----------------------------------------------------------

    /** 확정까지 끝나고 이체 조건도 만족하는 주문 하나를 만든다. */
    private long confirmedOrderPastWindow() {
        long orderId = newOrder(sessionStartingDaysFromNow(-3), OrderStatus.PAID);
        autoConfirmService.confirm(orderId);
        return orderId;
    }

    private Instant sessionStartingDaysFromNow(int days) {
        return Instant.now().plus(java.time.Duration.ofDays(days));
    }

    private long newOrder(Instant sessionStartsAt, OrderStatus status) {
        jdbcClient.sql("""
                        INSERT INTO performance_session (performance_id, starts_at, created_at)
                        VALUES (:pid, :startsAt, NOW(6))
                        """)
                .param("pid", PERFORMANCE)
                .param("startsAt", Utc.toDb(sessionStartsAt))
                .update();
        long sessionId = jdbcClient.sql("SELECT MAX(id) FROM performance_session")
                .query(Long.class).single();

        jdbcClient.sql("""
                        INSERT INTO listing
                            (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                             seat_numbers, seller_attested_adjacent, delivery, price, face_value,
                             status, created_at, updated_at)
                        VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                                '[5,7]', TRUE, '["SHIPPING"]', 105000, 105000, 'SOLD', NOW(6), NOW(6))
                        """)
                .param("seller", SELLER).param("session", sessionId).update();
        long listingId = jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();

        Payment payment = paymentRepository.saveAndFlush(Payment.forHuman(
                listingId, BUYER, null, 105_000, 2, 3_000, "SHIPPING", 0,
                "settle-" + listingId, null, null));
        long orderId = orderRepository.saveAndFlush(Order.paid(
                payment.getId(), listingId, BUYER, null,
                105_000, 2, 3_000, TOTAL, "SHIPPING")).getId();

        if (status != OrderStatus.PAID) {
            jdbcClient.sql("UPDATE `order` SET status = :status WHERE id = :id")
                    .param("status", status.name()).param("id", orderId).update();
        }
        return orderId;
    }

    /** 정산 행의 잠금을 기다리며 멈춰 있는 트랜잭션 수. */
    private int waitingOnRow(String table) {
        return jdbcClient.sql("""
                        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = :table
                        """)
                .param("table", table)
                .query(Integer.class).single();
    }

    private void openDispute(long orderId) {
        jdbcClient.sql("""
                        INSERT INTO dispute (order_id, reason, description, status, created_at, updated_at)
                        VALUES (:id, 'TICKET_NOT_DELIVERED', '설명', 'OPEN', NOW(6), NOW(6))
                        """)
                .param("id", orderId).update();
    }

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                        INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                        VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                        """)
                .param("id", id).param("email", email).param("nickname", nickname).update();
    }

    /** 판매자가 새 계좌를 인증했다. 앞 계좌는 지워지지 않고 인증만 풀린다({@code ACC-BANK-004}). */
    private long replaceAccount(String accountNo) {
        jdbcClient.sql("UPDATE linked_account SET verified_at = NULL WHERE user_id = :id")
                .param("id", SELLER).update();
        jdbcClient.sql("""
                        INSERT INTO linked_account
                            (user_id, bank_code, account_no, holder_name, verified_at, created_at, updated_at)
                        VALUES (:id, '088', :no, '판매자', NOW(6), NOW(6), NOW(6))
                        """)
                .param("id", SELLER).param("no", accountNo).update();
        return jdbcClient.sql("SELECT MAX(id) FROM linked_account").query(Long.class).single();
    }

    private long insertVerifiedAccount(long userId) {
        jdbcClient.sql("""
                        INSERT INTO linked_account
                            (user_id, bank_code, account_no, holder_name, verified_at, created_at, updated_at)
                        VALUES (:id, '088', '1234567890123456', '판매자', NOW(6), NOW(6), NOW(6))
                        """)
                .param("id", userId).update();
        return jdbcClient.sql("SELECT MAX(id) FROM linked_account").query(Long.class).single();
    }
}
