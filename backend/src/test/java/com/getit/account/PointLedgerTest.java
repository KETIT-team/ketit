package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.getit.TestcontainersConfiguration;
import com.getit.common.error.ApiException;
import com.getit.contract.PointService;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 포인트 원장과 잔액 캐시. 정본은 ERD §3.27과 {@code ESCROW-PT-003}·{@code ESCROW-PT-005}다.
 *
 * <p>모든 검증이 <b>잔액 = 원장 합계</b>로 끝난다. 둘이 어긋나는 순간 어느 쪽이 맞는지 알 방법이
 * 없어지기 때문이다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class PointLedgerTest {

    private static final long USER = 97101L;

    @Autowired private PointService points;
    @Autowired private PointTransactionRepository ledger;
    @Autowired private JdbcClient jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        cleanUp();
        jdbc.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, 'points@getit.test', 'x', '포인트회원', NOW(6), NOW(6))
                """).param("id", USER).update();
    }

    /** 원장 행이 남으면 같은 데이터베이스를 쓰는 다른 클래스가 회원을 지우지 못한다. */
    @AfterEach
    void cleanUp() {
        jdbc.sql("DELETE FROM point_transaction WHERE user_id = :id").param("id", USER).update();
        jdbc.sql("DELETE FROM `user` WHERE id = :id").param("id", USER).update();
    }

    @Test
    @DisplayName("적립·사용·복원이 원장과 잔액을 함께 움직인다")
    void everyMoveUpdatesLedgerAndBalance() {
        inTransaction(() -> points.award(USER, 10_000, 1L));
        inTransaction(() -> points.redeem(USER, 4_000, 2L));
        inTransaction(() -> points.reverseRedemption(USER, 4_000, 2L));

        assertThat(rows()).containsExactly(
                "PENALTY_COMPENSATION 10000 1",
                "PURCHASE_REDEMPTION -4000 2",
                "REDEMPTION_REVERSED 4000 2");
        assertThat(balance()).isEqualTo(10_000).isEqualTo((int) ledger.sumAmountOf(USER));
    }

    @Test
    @DisplayName("포인트가 움직여도 회원 version은 그대로다 — 열어 둔 프로필 저장이 409가 되지 않는다")
    void movesDoNotTouchUserVersion() {
        inTransaction(() -> points.award(USER, 10_000, 1L));

        assertThat(jdbc.sql("SELECT version FROM `user` WHERE id = :id").param("id", USER)
                .query(Integer.class).single()).isZero();
    }

    @Test
    @DisplayName("잔액보다 많이 쓰면 422이고 아무것도 움직이지 않는다")
    void cannotSpendMoreThanBalance() {
        inTransaction(() -> points.award(USER, 3_000, 1L));

        assertThatThrownBy(() -> inTransaction(() -> points.redeem(USER, 3_001, 2L)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("POINTS_INSUFFICIENT");
                    assertThat(e.status().value()).isEqualTo(422);
                });

        assertThat(balance()).isEqualTo(3_000).isEqualTo((int) ledger.sumAmountOf(USER));
    }

    @Test
    @DisplayName("같은 근거로 두 번 적립하지 않는다 — 두 번째는 통째로 되돌아간다")
    void sameReasonAndReferenceIsRecordedOnce() {
        inTransaction(() -> points.award(USER, 10_000, 1L));

        assertThatThrownBy(() -> inTransaction(() -> points.award(USER, 10_000, 1L)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(balance()).isEqualTo(10_000).isEqualTo((int) ledger.sumAmountOf(USER));
    }

    @Test
    @DisplayName("0원은 원장에 적지 않는다")
    void zeroLeavesNoRow() {
        // 총액이 10원 미만이면 페널티가 floor로 0원이 된다. 그래도 취소 처리는 끝나야 한다.
        inTransaction(() -> points.award(USER, 0, 1L));

        assertThat(rows()).isEmpty();
    }

    @Test
    @DisplayName("호출자의 트랜잭션 없이는 움직이지 않는다")
    void requiresCallersTransaction() {
        assertThatThrownBy(() -> points.award(USER, 1_000, 1L))
                .isInstanceOf(IllegalTransactionStateException.class);

        assertThat(balance()).isZero();
    }

    /**
     * 두 주문이 같은 잔액을 노린다. 회원 행을 먼저 잡아 둘 다 차감 문장에서 멈춘 것을 확인하고
     * 놓으므로, 스레드 타이밍과 무관하게 매번 같은 경합이 생긴다.
     */
    @Test
    @DisplayName("동시에 쓰면 잔액이 되는 쪽까지만 성공하고 음수가 되지 않는다")
    void concurrentRedemptionsNeverOverdraw() throws Exception {
        inTransaction(() -> points.award(USER, 10_000, 1L));

        List<Boolean> results;
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<Boolean>> racers = new TransactionTemplate(transactionManager).execute(tx -> {
                jdbc.sql("SELECT id FROM `user` WHERE id = :id FOR UPDATE")
                        .param("id", USER).query(Long.class).single();
                List<Future<Boolean>> started = List.of(
                        pool.submit(redeemed(7_000, 2L)), pool.submit(redeemed(7_000, 3L)));
                await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnUserRow() == 2);
                return started;
            });
            results = List.of(racers.get(0).get(30, TimeUnit.SECONDS), racers.get(1).get(30, TimeUnit.SECONDS));
        }

        assertThat(results).containsExactlyInAnyOrder(true, false);
        assertThat(balance()).isEqualTo(3_000).isEqualTo((int) ledger.sumAmountOf(USER));
    }

    private Callable<Boolean> redeemed(int amount, long orderId) {
        return () -> {
            try {
                inTransaction(() -> points.redeem(USER, amount, orderId));
                return true;
            } catch (ApiException e) {
                return false;
            }
        };
    }

    private int waitingOnUserRow() {
        return jdbc.sql("""
                        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'user'
                        """)
                .query(Integer.class).single();
    }

    private void inTransaction(Runnable work) {
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> work.run());
    }

    private int balance() {
        return jdbc.sql("SELECT point_balance FROM `user` WHERE id = :id").param("id", USER)
                .query(Integer.class).single();
    }

    private List<String> rows() {
        return jdbc.sql("""
                        SELECT CONCAT(reason, ' ', amount, ' ', ref_id) FROM point_transaction
                        WHERE user_id = :id ORDER BY id
                        """).param("id", USER).query(String.class).list();
    }
}
