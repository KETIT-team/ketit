package com.getit.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ProviderOutcome;
import com.getit.payment.Payment;
import com.getit.payment.PaymentFinalizer;
import com.getit.payment.PaymentRepository;
import com.getit.refund.CancellationPenaltyRepository;
import com.getit.refund.PenaltyExecutor;
import com.getit.refund.RefundExecutor;
import com.getit.refund.RefundRepository;
import com.getit.refund.RefundStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 포인트로 사고, 취소되고, 돌려받는 전 구간({@code AC-ESCROW-PT-001·003·005}).
 *
 * <p>제공자 호출만 대신하고 포인트는 <b>실제 구현</b>을 쓴다. 다른 결제 테스트는 {@code PointService}를
 * 목으로 바꿔 두고 있어서, 운영 컨텍스트에 구현이 없다는 사실을 아무도 보지 못했다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class PointPurchaseFlowTest {

    private static final long BUYER = 97201L;
    private static final long SELLER = 97202L;
    private static final long PERFORMANCE = 97301L;
    private static final long SESSION = 97401L;
    private static final int TOTAL = 50_000;

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcClient jdbc;
    @Autowired private JwtTokenService tokens;
    @Autowired private PaymentRepository payments;
    @Autowired private RefundRepository refunds;
    @Autowired private CancellationPenaltyRepository penalties;
    @Autowired private PaymentFinalizer finalizer;
    @Autowired private RefundExecutor refundExecutor;
    @Autowired private PenaltyExecutor penaltyExecutor;
    @Autowired private PlatformTransactionManager transactionManager;

    @MockitoBean private CardPaymentGateway gateway;
    @MockitoSpyBean private PurchaseClaimService claims;

    @BeforeEach
    void setUp() {
        cleanUp();
        insertUser(BUYER, "point-buyer@getit.test", "포인트구매자");
        insertUser(SELLER, "point-seller@getit.test", "포인트판매자");
        jdbc.sql("""
                INSERT INTO payment_method
                    (user_id, billing_key, issuer_code, masked_number, alias, status, created_at, updated_at)
                VALUES (:id, 'bk-point-seller', 'SHINHAN', '100576******8098', '신한', 'ACTIVE', NOW(6), NOW(6))
                """).param("id", SELLER).update();
        jdbc.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-POINT', '포인트 공연', '2026-09-01', '2099-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbc.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 30 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();

        given(gateway.confirm(anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-card"));
        given(gateway.cancel(anyString(), anyString(), any()))
                .willReturn(new CardPaymentGateway.CardCancellation(ProviderOutcome.SUCCEEDED, "ck-card"));
        given(gateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-penalty"));
    }

    @AfterEach
    void cleanUp() {
        for (String table : List.of("point_transaction", "cancellation_penalty", "refund", "settlement",
                "chat_message", "chat_room", "`order`", "payment", "price_offer", "listing", "payment_method",
                "performance_session", "performance", "idempotency_record", "notification_delivery",
                "notification", "`user`")) {
            jdbc.sql("DELETE FROM " + table).update();
        }
    }

    @Test
    @DisplayName("일부를 포인트로 내면 카드는 나머지만 청구하고, 환불되면 쓴 포인트가 돌아온다")
    void partialPointsAreRestoredOnRefund() throws Exception {
        givePoints(5_000);
        long listing = insertListing();

        purchase(listing, "point-partial", """
                {"paymentKey":"pk-widget","amount":45000,"deliveryMethod":"PIN","expectedUnitPrice":50000,"pointsUsed":5000}
                """).andExpect(status().isCreated());

        verify(gateway).confirm(anyString(), eq("pk-widget"), anyString(), eq(45_000));
        assertThat(balance()).isZero();

        sellerCancels();
        refundExecutor.execute(refunds.findAll().getFirst().getId());

        assertThat(refunds.findAll().getFirst().getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(balance()).isEqualTo(5_000);
        // 카드로 돌아가는 돈과 포인트로 돌아가는 돈을 섞어 말하면 구매자가 카드 명세서에서 못 찾는다.
        assertThat(notificationBody("REFUND_COMPLETED"))
                .isEqualTo("45,000원이 결제하신 카드로 취소되고, 사용한 5,000P가 복원되었습니다.");
    }

    @Test
    @DisplayName("전액을 포인트로 낸 주문도 환불된다 — 취소할 카드가 없다고 관리자에게 넘기지 않는다")
    void fullPointsAreRestoredWithoutCallingProvider() throws Exception {
        givePoints(60_000);
        long listing = insertListing();

        purchase(listing, "point-full", """
                {"deliveryMethod":"PIN","expectedUnitPrice":50000,"pointsUsed":50000}
                """).andExpect(status().isCreated());
        assertThat(balance()).isEqualTo(10_000);

        sellerCancels();
        refundExecutor.execute(refunds.findAll().getFirst().getId());

        assertThat(refunds.findAll().getFirst().getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(one("SELECT status FROM `order`")).isEqualTo("CANCELLED");
        assertThat(one("SELECT status FROM payment")).isEqualTo("CANCELLED");
        assertThat(balance()).isEqualTo(60_000);
        assertThat(notificationBody("REFUND_COMPLETED")).isEqualTo("사용한 50,000P가 복원되었습니다.");
        verify(gateway, never()).confirm(anyString(), anyString(), anyString(), anyInt());
        verify(gateway, never()).cancel(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("취소 위약금이 청구되면 그 금액이 구매자 포인트로 쌓인다")
    void penaltyIsCreditedToBuyer() throws Exception {
        long listing = insertListing();
        purchase(listing, "point-penalty", """
                {"paymentKey":"pk-widget","amount":50000,"deliveryMethod":"PIN","expectedUnitPrice":50000,"pointsUsed":0}
                """).andExpect(status().isCreated());
        sellerCancels();
        long penaltyId = penalties.findAll().getFirst().getId();

        penaltyExecutor.execute(penaltyId);
        penaltyExecutor.execute(penaltyId);

        verify(gateway).approve(anyString(), anyString(), eq("bk-point-seller"), anyString(), eq(5_000));
        assertThat(one("SELECT status FROM cancellation_penalty")).isEqualTo("SUCCEEDED");
        assertThat(balance()).isEqualTo(5_000);
        assertThat(one("SELECT CONCAT(reason, ' ', amount) FROM point_transaction"))
                .isEqualTo("PENALTY_COMPENSATION 5000");
    }

    @Test
    @DisplayName("확정 직전에 잔액이 사라지면 422이고 매물을 곧바로 다시 판다")
    void listingIsReleasedWhenPointsRunOutBeforeFinalize() throws Exception {
        givePoints(50_000);
        long listing = insertListing();
        // 앱 안에서는 생기지 않는다(선점이 다른 결제의 포인트를 뺀다). 확정이 실패해도 매물이 묶이지 않는지 보려고 만든다.
        willAnswer(invocation -> {
            Object claim = invocation.callRealMethod();
            jdbc.sql("UPDATE `user` SET point_balance = 0 WHERE id = :id").param("id", BUYER).update();
            return claim;
        }).given(claims).claimListing(anyLong(), anyLong(), any(), any());

        purchase(listing, "point-lost", """
                {"deliveryMethod":"PIN","expectedUnitPrice":50000,"pointsUsed":50000}
                """)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("POINTS_INSUFFICIENT"));

        assertThat(one("SELECT status FROM listing")).isEqualTo("AVAILABLE");
        assertThat(one("SELECT status FROM payment")).isEqualTo("FAILED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM `order`").query(Long.class).single()).isZero();
    }

    /**
     * 주문 INSERT는 외래 키 검사로 구매자 행에 공유 잠금을 건다. 두 확정이 모두 그 잠금을 쥔 채
     * 잔액을 차감하려 하면 서로를 기다린다 — 카드는 이미 승인된 뒤라 한쪽이 보상 환불로 밀린다.
     */
    @Test
    @DisplayName("같은 구매자의 포인트 결제 두 건이 동시에 확정돼도 교착하지 않는다")
    void concurrentFinalizationsDoNotDeadlock() throws Exception {
        givePoints(10_000);
        long first = pendingPointPayment("point-race-1", 4_000);
        long second = pendingPointPayment("point-race-2", 5_000);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<Long>> racers = new TransactionTemplate(transactionManager).execute(tx -> {
                jdbc.sql("SELECT id FROM `user` WHERE id = :id FOR UPDATE")
                        .param("id", BUYER).query(Long.class).single();
                List<Future<Long>> started = List.of(
                        pool.submit(() -> finalizer.finalizeSuccess(first, "pk-1", Instant.now())),
                        pool.submit(() -> finalizer.finalizeSuccess(second, "pk-2", Instant.now())));
                await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnUserRow() == 2);
                return started;
            });
            for (Future<Long> racer : racers) {
                assertThat(racer.get(30, TimeUnit.SECONDS)).isNotNull();
            }
        }

        assertThat(balance()).isEqualTo(1_000);
    }

    @Test
    @DisplayName("결과를 확인 중인 결제에 쓴 포인트는 다른 주문에 쓸 수 없고, 나중에 성공으로 확정할 수 있다")
    void pointsOfUnsettledPaymentAreHeld() throws Exception {
        givePoints(5_000);
        given(gateway.confirm(anyString(), eq("pk-lost"), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.UNKNOWN, null));
        purchase(insertListing(), "point-held-1", partialPoints("pk-lost")).andExpect(status().isAccepted());
        long underReview = jdbc.sql("SELECT id FROM payment").query(Long.class).single();

        purchase(insertListing(), "point-held-2", partialPoints("pk-widget"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("POINTS_INSUFFICIENT"));

        verify(gateway, never()).confirm(anyString(), eq("pk-widget"), anyString(), anyInt());
        assertThat(finalizer.decideByAdmin(underReview, true, Instant.now())).isPresent();
        assertThat(balance()).isZero();
    }

    @Test
    @DisplayName("카드가 거절되면 그 결제에 쓰려던 포인트를 곧바로 다시 쓸 수 있다")
    void pointsOfDeclinedPaymentAreReleased() throws Exception {
        givePoints(5_000);
        given(gateway.confirm(anyString(), eq("pk-declined"), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.FAILED, null));
        purchase(insertListing(), "point-declined", partialPoints("pk-declined"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PAYMENT_DECLINED"));

        purchase(insertListing(), "point-retry", partialPoints("pk-widget")).andExpect(status().isCreated());

        assertThat(balance()).isZero();
    }

    /** 회원 행을 쥐고 두 구매가 모두 그 앞에 선 것을 본 뒤 놓는다. 스레드 순서와 무관하게 매번 같은 경합이 생긴다. */
    @Test
    @DisplayName("같은 포인트로 두 매물을 동시에 사면 하나만 되고, 진 쪽은 카드를 부르지 않는다")
    void samePointsCannotPayTwoOrdersAtOnce() throws Exception {
        givePoints(5_000);
        long first = insertListing();
        long second = insertListing();
        List<Integer> statuses = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> racers = new TransactionTemplate(transactionManager).execute(tx -> {
                jdbc.sql("SELECT id FROM `user` WHERE id = :id FOR UPDATE")
                        .param("id", BUYER).query(Long.class).single();
                List<Future<Integer>> started = List.of(
                        pool.submit(() -> purchase(first, "point-twice-1", partialPoints("pk-widget"))
                                .andReturn().getResponse().getStatus()),
                        pool.submit(() -> purchase(second, "point-twice-2", partialPoints("pk-widget"))
                                .andReturn().getResponse().getStatus()));
                await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnUserRow() == 2);
                return started;
            });
            for (Future<Integer> racer : racers) {
                statuses.add(racer.get(30, TimeUnit.SECONDS));
            }
        }

        assertThat(statuses).containsExactlyInAnyOrder(201, 422);
        verify(gateway, times(1)).confirm(anyString(), anyString(), anyString(), anyInt());
        assertThat(balance()).isZero();
        assertThat(jdbc.sql("SELECT status FROM listing ORDER BY status").query(String.class).list())
                .containsExactly("AVAILABLE", "SOLD");
    }

    // ---- 도우미 -----------------------------------------------------------

    /** 50,000원 중 5,000원을 포인트로 내는 구매. */
    private static String partialPoints(String paymentKey) {
        return """
                {"paymentKey":"%s","amount":45000,"deliveryMethod":"PIN","expectedUnitPrice":50000,"pointsUsed":5000}
                """.formatted(paymentKey);
    }

    private ResultActions purchase(long listing, String key, String body) throws Exception {
        return mockMvc.perform(post("/api/listings/" + listing + "/purchase")
                .header("Authorization", "Bearer " + tokens.issueAccessToken(BUYER, Role.USER))
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private void sellerCancels() throws Exception {
        long orderId = jdbc.sql("SELECT id FROM `order`").query(Long.class).single();
        mockMvc.perform(post("/api/orders/" + orderId + "/cancel")
                        .header("Authorization", "Bearer " + tokens.issueAccessToken(SELLER, Role.USER))
                        .header("Idempotency-Key", "cancel-" + orderId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"reason\":\"못 가게 됐습니다\"}"))
                .andExpect(status().isOk());
    }

    private long pendingPointPayment(String orderKey, int pointsUsed) {
        long listing = insertListing();
        jdbc.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id").param("id", listing).update();
        return payments.saveAndFlush(Payment.forHuman(
                listing, BUYER, null, TOTAL, 1, 0, "PIN", pointsUsed, orderKey, null, null)).getId();
    }

    /** 잔액과 원장을 함께 채운다. 한쪽만 채우면 "둘이 같다"는 전제가 시작부터 깨진다. */
    private void givePoints(int amount) {
        jdbc.sql("UPDATE `user` SET point_balance = :amount WHERE id = :id")
                .param("amount", amount).param("id", BUYER).update();
        jdbc.sql("""
                INSERT INTO point_transaction (user_id, amount, reason, ref_id, created_at)
                VALUES (:id, :amount, 'PENALTY_COMPENSATION', 999999, NOW(6))
                """).param("id", BUYER).param("amount", amount).update();
    }

    private int balance() {
        int balance = jdbc.sql("SELECT point_balance FROM `user` WHERE id = :id")
                .param("id", BUYER).query(Integer.class).single();
        assertThat(jdbc.sql("SELECT COALESCE(SUM(amount), 0) FROM point_transaction WHERE user_id = :id")
                .param("id", BUYER).query(Integer.class).single()).as("원장 합계").isEqualTo(balance);
        return balance;
    }

    private String one(String sql) {
        return jdbc.sql(sql).query(String.class).single();
    }

    private String notificationBody(String type) {
        return jdbc.sql("SELECT body FROM notification WHERE user_id = :id AND type = :type")
                .param("id", BUYER).param("type", type).query(String.class).single();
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

    private long insertListing() {
        jdbc.sql("""
                INSERT INTO listing
                    (seller_id, session_id, type, quantity, seat_type, seat_grade, floor, seat_numbers,
                     seller_attested_adjacent, delivery, price, face_value, status, created_at, updated_at)
                VALUES (:seller, :session, 'NORMAL', 1, 'RESERVED', 'VIP', 1, '[5]', FALSE, '["PIN"]',
                        50000, 50000, 'AVAILABLE', NOW(6), NOW(6))
                """).param("seller", SELLER).param("session", SESSION).update();
        return jdbc.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    private void insertUser(long id, String email, String nickname) {
        jdbc.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", email).param("nickname", nickname).update();
    }
}
