package com.getit.dispute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.common.time.Utc;
import com.getit.matching.MatchingRepository;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.payment.Payment;
import com.getit.payment.PaymentFinalizer;
import com.getit.payment.PaymentRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 허위 연석 판정이 판매자에게 실제로 미치는 효과({@code AP-ORDER-006}).
 *
 * <p>관리자 판정 API에서 시작해 DB에 남은 것까지 본다. {@link DisputeApiTest}는 제재 접점을 목으로
 * 바꿔 "불렀다"까지만 확인하므로, 구현이 없어도 통과했다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class SellerSanctionFlowTest {

    private static final long BUYER = 97501L;
    private static final long SELLER = 97502L;
    private static final long OTHER_SELLER = 97503L;
    private static final long ADMIN = 97504L;
    private static final long PERFORMANCE = 97601L;
    private static final long SESSION = 97701L;

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcClient jdbc;
    @Autowired private JwtTokenService tokens;
    @Autowired private PaymentRepository payments;
    @Autowired private OrderRepository orders;
    @Autowired private PaymentFinalizer finalizer;
    @Autowired private MatchingRepository matching;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private com.getit.contract.ListingStateService listingStates;

    @BeforeEach
    void setUp() {
        cleanUp();
        insertUser(BUYER, "sanction-buyer@getit.test", "제재구매자");
        insertUser(SELLER, "sanction-seller@getit.test", "제재판매자");
        insertUser(OTHER_SELLER, "sanction-other@getit.test", "다른판매자");
        insertUser(ADMIN, "sanction-admin@getit.test", "제재관리자");
        jdbc.sql("UPDATE `user` SET review_score = 4.50 WHERE id = :id").param("id", SELLER).update();
        jdbc.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-SANCTION', '제재 공연', '2026-09-01', '2099-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbc.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 30 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();
    }

    @AfterEach
    void cleanUp() {
        for (String table : List.of("seller_violation", "dispute_evidence", "dispute", "refund", "settlement",
                "chat_message", "chat_room", "`order`", "payment", "price_offer", "listing",
                "performance_session", "performance", "idempotency_record", "notification_delivery",
                "notification", "`user`")) {
            jdbc.sql("DELETE FROM " + table).update();
        }
    }

    @Test
    @DisplayName("첫 위반은 7일 정지이고 판매 중인 매물만 내려간다")
    void firstViolationSuspendsForSevenDays() throws Exception {
        long available = insertListing(SELLER, "AVAILABLE");
        long reserved = insertListing(SELLER, "RESERVED");
        long paying = insertListing(SELLER, "PAYMENT_PENDING");
        long othersListing = insertListing(OTHER_SELLER, "AVAILABLE");
        long dispute = openDispute(SELLER);

        assertThat(resolve(dispute)).isEqualTo(200);

        assertThat(sellerStatus(SELLER)).isEqualTo("TEMPORARILY_SUSPENDED");
        assertThat(suspendedUntil(SELLER)).isCloseTo(Instant.now().plus(7, ChronoUnit.DAYS), within(1, ChronoUnit.MINUTES));
        assertThat(violations(SELLER)).containsExactly("1 FALSE_ADJACENCY");

        assertThat(listingStatus(available)).isEqualTo("SUSPENDED_BY_POLICY");
        // 진행 중 거래와 이미 잡힌 예약은 취소하지 않는다.
        assertThat(listingStatus(reserved)).isEqualTo("RESERVED");
        assertThat(listingStatus(paying)).isEqualTo("PAYMENT_PENDING");
        assertThat(listingStatus(othersListing)).isEqualTo("AVAILABLE");
        assertThat(sellerStatus(OTHER_SELLER)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("제재는 평점과 회원 version을 건드리지 않는다")
    void suspensionLeavesScoreAndVersion() throws Exception {
        assertThat(resolve(openDispute(SELLER))).isEqualTo(200);

        assertThat(jdbc.sql("SELECT CONCAT(review_score, ' ', version) FROM `user` WHERE id = :id")
                .param("id", SELLER).query(String.class).single()).isEqualTo("4.50 0");
    }

    @Test
    @DisplayName("내려간 매물에 걸린 가격제안은 같은 트랜잭션에서 거절된다")
    void pendingOffersOnSuspendedListingAreRejected() throws Exception {
        long listing = insertListing(SELLER, "AVAILABLE");
        jdbc.sql("""
                INSERT INTO price_offer (listing_id, buyer_id, offered_price, status, created_at, updated_at)
                VALUES (:listing, :buyer, 90000, 'PENDING', NOW(6), NOW(6))
                """).param("listing", listing).param("buyer", BUYER).update();

        assertThat(resolve(openDispute(SELLER))).isEqualTo(200);

        assertThat(jdbc.sql("SELECT status FROM price_offer").query(String.class).single()).isEqualTo("REJECTED");
    }

    @Test
    @DisplayName("두 번째는 30일, 세 번째는 영구 정지다")
    void violationsEscalate() throws Exception {
        assertThat(resolve(openDispute(SELLER))).isEqualTo(200);
        assertThat(resolve(openDispute(SELLER))).isEqualTo(200);

        assertThat(sellerStatus(SELLER)).isEqualTo("TEMPORARILY_SUSPENDED");
        assertThat(suspendedUntil(SELLER)).isCloseTo(Instant.now().plus(30, ChronoUnit.DAYS), within(1, ChronoUnit.MINUTES));

        assertThat(resolve(openDispute(SELLER))).isEqualTo(200);

        assertThat(sellerStatus(SELLER)).isEqualTo("PERMANENTLY_SUSPENDED");
        // 영구 정지에는 종료 시각이 없다. 값이 남으면 만료 스케줄러가 풀어 줄 수 있다.
        assertThat(suspendedUntil(SELLER)).isNull();
        assertThat(violations(SELLER))
                .containsExactly("1 FALSE_ADJACENCY", "2 FALSE_ADJACENCY", "3 FALSE_ADJACENCY");
    }

    /**
     * 두 관리자가 같은 판매자의 분쟁 두 건을 동시에 판정한다. 판매자 행을 먼저 잡아 두 판정이 모두
     * 그 행에서 멈춘 것을 확인하고 놓는다 — 둘 다 "이전 위반 0건"을 읽기 쉬운 순서다.
     */
    @Test
    @DisplayName("같은 판매자의 분쟁 두 건을 동시에 판정해도 1회·2회로 쌓인다")
    void concurrentResolutionsCountBoth() throws Exception {
        long first = openDispute(SELLER);
        long second = openDispute(SELLER);

        assertThat(resolveTogether(List.of(SELLER), List.of(first, second))).containsExactly(200, 200);

        assertThat(violations(SELLER)).containsExactly("1 FALSE_ADJACENCY", "2 FALSE_ADJACENCY");
        assertThat(suspendedUntil(SELLER)).isCloseTo(Instant.now().plus(30, ChronoUnit.DAYS), within(1, ChronoUnit.MINUTES));
    }

    @Test
    @DisplayName("서로 다른 판매자의 첫 위반을 동시에 판정해도 서로를 막지 않는다")
    void concurrentResolutionsOfDifferentSellers() throws Exception {
        long first = openDispute(SELLER);
        long second = openDispute(OTHER_SELLER);

        assertThat(resolveTogether(List.of(SELLER, OTHER_SELLER), List.of(first, second)))
                .containsExactly(200, 200);

        assertThat(violations(SELLER)).containsExactly("1 FALSE_ADJACENCY");
        assertThat(violations(OTHER_SELLER)).containsExactly("1 FALSE_ADJACENCY");
    }

    /**
     * 정지는 판매자 → 매물 순으로 잠근다. 매칭·구매의 매물 잠금이 조인한 판매자 행까지 잡으면 순서가 거꾸로라
     * 둘이 교착하고, 이미 시작한 구매나 판정이 실패한다.
     */
    @Test
    @DisplayName("판매자 행이 잠겨 있어도 구매의 매물 잠금은 기다리지 않는다")
    void listingLockDoesNotTouchSellerRow() {
        long listing = insertListing(SELLER, "AVAILABLE");

        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            jdbc.sql("SELECT id FROM `user` WHERE id = :id FOR UPDATE").param("id", SELLER).query(Long.class).single();

            CompletableFuture<Boolean> purchase = CompletableFuture.supplyAsync(() ->
                    new TransactionTemplate(transactionManager).execute(inner ->
                            matching.lockListing(listing).isPresent()));

            assertThat(purchase).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(true);
        });
    }

    /**
     * 전이 메서드 하나만 놓고 본 순서다. 실제 진입점(만료 스케줄러·재활성화 API)은 이 메서드를 부르기 전에 매물을
     * 먼저 잠그고, 매물 status UPDATE는 FK 검사로 판매자 행에 공유 잠금을 걸어 시스템의 실제 순서는 매물 → 판매자다.
     * 판매 정지와의 교착은 남는다 — 이유는 {@code ListingStateTransitions#lock} 설명에 있다.
     */
    @Test
    @DisplayName("예약 해제 전이는 안에서 판매자 행을 매물보다 먼저 잠근다")
    void reservationReleaseLocksSellerBeforeListing() {
        long listing = insertListing(SELLER, "RESERVED");

        CompletableFuture<Void> release = new TransactionTemplate(transactionManager).execute(tx -> {
            jdbc.sql("SELECT id FROM `user` WHERE id = :id FOR UPDATE").param("id", SELLER).query(Long.class).single();
            CompletableFuture<Void> started = CompletableFuture.runAsync(() ->
                    new TransactionTemplate(transactionManager).executeWithoutResult(inner ->
                            listingStates.releaseReservation(listing)));
            await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnUserRow() == 1);

            // 판매 정지가 같은 트랜잭션에서 이어서 매물을 잠그는 자리. 해제가 매물을 쥐고 있으면 여기서
            // 교착한다. NOWAIT라 기다리지 않고 바로 실패해 교착 탐지에 기대지 않는다.
            assertThat(jdbc.sql("SELECT id FROM listing WHERE id = :id FOR UPDATE NOWAIT")
                    .param("id", listing).query(Long.class).single()).isEqualTo(listing);
            return started;
        });

        assertThat(release).succeedsWithin(Duration.ofSeconds(10));
        assertThat(listingStatus(listing)).isEqualTo("AVAILABLE");
    }

    // ---- 정지 중에 판매로 돌아오는 경로(LIST-STATE-007) -------------------------

    @Test
    @DisplayName("정지된 판매자의 결제 대기 매물은 카드가 거절돼도 판매 중으로 돌아오지 않는다")
    void declinedPaymentDoesNotReopenSuspendedListing() throws Exception {
        long listing = insertListing(SELLER, "PAYMENT_PENDING");
        long payment = payments.saveAndFlush(Payment.forHuman(
                listing, BUYER, null, 100_000, 1, 0, "PIN", 0, "sanction-declined", null, null)).getId();
        assertThat(resolve(openDispute(SELLER))).isEqualTo(200);

        Long toRematch = finalizer.finalizeFailure(payment);

        assertThat(listingStatus(listing)).isEqualTo("SUSPENDED_BY_POLICY");
        // 되팔 매물이 아니므로 다음 에이전트를 찾지도 않는다.
        assertThat(toRematch).isNull();
    }

    @Test
    @DisplayName("정지된 판매자의 멈춘 결제를 정리해도 매물은 판매 중으로 돌아오지 않는다")
    void releasedPaymentDoesNotReopenSuspendedListing() throws Exception {
        long listing = insertListing(SELLER, "PAYMENT_PENDING");
        long payment = payments.saveAndFlush(Payment.forHuman(
                listing, BUYER, null, 100_000, 1, 0, "PIN", 0, "sanction-stalled", null, null)).getId();
        assertThat(resolve(openDispute(SELLER))).isEqualTo(200);

        finalizer.releaseStalledHumanPayment(payment);

        assertThat(listingStatus(listing)).isEqualTo("SUSPENDED_BY_POLICY");
    }

    // ---- 도우미 -----------------------------------------------------------

    private int resolve(long disputeId) throws Exception {
        return mockMvc.perform(post("/api/admin/disputes/" + disputeId + "/resolve")
                        .header("Authorization", "Bearer " + tokens.issueAccessToken(ADMIN, Role.ADMIN))
                        .header("Idempotency-Key", "sanction-" + disputeId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"orderVersion\":0,\"resolution\":\"BUYER_WON\",\"note\":\"확인\"}"))
                .andReturn().getResponse().getStatus();
    }

    private List<Integer> resolveTogether(List<Long> sellers, List<Long> disputes) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(disputes.size())) {
            List<Future<Integer>> racers = new TransactionTemplate(transactionManager).execute(tx -> {
                jdbc.sql("SELECT id FROM `user` WHERE id IN (:ids) FOR UPDATE")
                        .param("ids", sellers).query(Long.class).list();
                List<Future<Integer>> started = new ArrayList<>();
                disputes.forEach(id -> started.add(pool.submit(() -> resolve(id))));
                await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnUserRow() == disputes.size());
                return started;
            });
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> racer : racers) {
                statuses.add(racer.get(30, TimeUnit.SECONDS));
            }
            return statuses;
        }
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

    /** 팔린 매물 하나와, 그 주문에 걸린 허위 연석 분쟁. */
    private long openDispute(long seller) {
        long listing = insertListing(seller, "SOLD");
        Payment payment = payments.saveAndFlush(Payment.forHuman(
                listing, BUYER, null, 100_000, 1, 0, "PIN", 0, "sanction-" + listing, null, null));
        Order order = orders.saveAndFlush(Order.paid(
                payment.getId(), listing, BUYER, null, 100_000, 1, 0, 100_000, "PIN"));
        jdbc.sql("UPDATE `order` SET status = 'DISPUTED' WHERE id = :id").param("id", order.getId()).update();
        jdbc.sql("""
                INSERT INTO dispute (order_id, reason, description, status, version, created_at, updated_at)
                VALUES (:order, 'FALSE_ADJACENCY', '좌석이 떨어져 있었습니다.', 'OPEN', 0, NOW(6), NOW(6))
                """).param("order", order.getId()).update();
        return jdbc.sql("SELECT id FROM dispute WHERE order_id = :id")
                .param("id", order.getId()).query(Long.class).single();
    }

    private long insertListing(long seller, String status) {
        jdbc.sql("""
                INSERT INTO listing
                    (seller_id, session_id, type, quantity, seat_type, seat_grade, floor, seat_numbers,
                     seller_attested_adjacent, delivery, price, face_value, status, created_at, updated_at)
                VALUES (:seller, :session, 'NORMAL', 1, 'RESERVED', 'VIP', 1, '[5]', FALSE, '["PIN"]',
                        100000, 100000, :status, NOW(6), NOW(6))
                """).param("seller", seller).param("session", SESSION).param("status", status).update();
        return jdbc.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    private String listingStatus(long id) {
        return jdbc.sql("SELECT status FROM listing WHERE id = :id").param("id", id).query(String.class).single();
    }

    private String sellerStatus(long id) {
        return jdbc.sql("SELECT seller_status FROM `user` WHERE id = :id").param("id", id).query(String.class).single();
    }

    private Instant suspendedUntil(long id) {
        return jdbc.sql("SELECT sell_suspended_until FROM `user` WHERE id = :id").param("id", id)
                .query((rs, n) -> Optional.ofNullable(Utc.fromDb(rs, "sell_suspended_until")))
                .single().orElse(null);
    }

    private List<String> violations(long seller) {
        return jdbc.sql("""
                        SELECT CONCAT(sequence_no, ' ', type) FROM seller_violation
                        WHERE seller_id = :id ORDER BY sequence_no
                        """).param("id", seller).query(String.class).list();
    }

    private void insertUser(long id, String email, String nickname) {
        jdbc.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", email).param("nickname", nickname).update();
    }
}
