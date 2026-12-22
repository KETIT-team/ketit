package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 리뷰 계약. 정본은 docs/api/account-api.md §5와 {@code ACC-REV-001~006}·{@code ACC-VIBE-001}이다.
 *
 * <p>확인하려는 것이 셋이다. <b>주문당 한 건</b>({@code ACC-REV-001}), <b>{@code review_score}는
 * 전체 평균 재계산이고 {@code encore_vibe_score}는 델타 누적</b>이라는 계산 방식의 차이
 * ({@code ACC-REV-005}·{@code ACC-VIBE-001}), 그리고 <b>공개 목록에 주문·리뷰어 식별자가 없는
 * 것</b>이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class ReviewApiTest {

    private static final String DOMAIN = "@review.test";
    private static final long SELLER = 9001L;
    private static final long BUYER = 9002L;
    private static final long OTHER_BUYER = 9003L;
    private static final long PERFORMANCE = 9101L;
    private static final long SESSION = 9201L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private String buyerToken;
    private String otherBuyerToken;
    private String sellerToken;

    @BeforeEach
    @AfterEach
    void clean() {
        List<Long> users = List.of(SELLER, BUYER, OTHER_BUYER);
        jdbcClient.sql("DELETE FROM review WHERE seller_id IN (:ids)").param("ids", users).update();
        jdbcClient.sql("DELETE FROM `order` WHERE buyer_id IN (:ids)").param("ids", users).update();
        jdbcClient.sql("DELETE FROM payment WHERE buyer_id IN (:ids)").param("ids", users).update();
        jdbcClient.sql("DELETE FROM listing WHERE seller_id IN (:ids)").param("ids", users).update();
        jdbcClient.sql("DELETE FROM performance_session WHERE id = :id").param("id", SESSION).update();
        jdbcClient.sql("DELETE FROM performance WHERE id = :id").param("id", PERFORMANCE).update();
        jdbcClient.sql("DELETE FROM `user` WHERE email LIKE :domain")
                .param("domain", "%" + DOMAIN).update();
    }

    @BeforeEach
    void setUp() {
        insertUser(SELLER, "seller" + DOMAIN, "박판매");
        insertUser(BUYER, "buyer" + DOMAIN, "김구매");
        insertUser(OTHER_BUYER, "other" + DOMAIN, "이관람");
        buyerToken = tokenService.issueAccessToken(BUYER, Role.USER);
        otherBuyerToken = tokenService.issueAccessToken(OTHER_BUYER, Role.USER);
        sellerToken = tokenService.issueAccessToken(SELLER, Role.USER);
        insertPerformance();
    }

    // ---- 작성 -----------------------------------------------------------

    @Test
    @DisplayName("구매확정 주문에 리뷰 1건을 쓰면 평점 캐시와 앙코르 지수가 함께 갱신된다 (AC-ACC-REV-001)")
    void writeReview() throws Exception {
        long orderId = insertOrder(BUYER, "CONFIRMED");

        mockMvc.perform(write(buyerToken, orderId, 5, "좌석 정보가 정확했습니다."))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderId").value(orderId))
                .andExpect(jsonPath("$.sellerId").value(SELLER))
                .andExpect(jsonPath("$.reviewerNickname").value("김구매"))
                .andExpect(jsonPath("$.score").value(5))
                .andExpect(jsonPath("$.sellerReviewScore").value(5.00))
                .andExpect(jsonPath("$.sellerEncoreVibeScore").value(55))
                // 리뷰어 식별자는 응답에 없다 — 닉네임만 노출한다.
                .andExpect(jsonPath("$.reviewerId").doesNotExist());

        assertThat(reviewScoreOf(SELLER)).isEqualTo("5.00");
        assertThat(vibeOf(SELLER)).isEqualTo(55);
        // review_score·encore_vibe_score는 사용자 변경 대상이 아니라 version을 올리지 않는다.
        assertThat(versionOf(SELLER)).isZero();
    }

    @Test
    @DisplayName("리뷰 2건이면 review_score가 평균과 일치한다 — 증분이 아니라 전체 재계산이다 (AC-ACC-REV-005)")
    void reviewScoreIsTheAverage() throws Exception {
        mockMvc.perform(write(buyerToken, insertOrder(BUYER, "CONFIRMED"), 5, null))
                .andExpect(status().isCreated());
        mockMvc.perform(write(otherBuyerToken, insertOrder(OTHER_BUYER, "CONFIRMED"), 4, null))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sellerReviewScore").value(4.50))
                // 앙코르 지수는 평균이 아니다 — 50 +5 +3 = 58이다.
                .andExpect(jsonPath("$.sellerEncoreVibeScore").value(58));

        assertThat(reviewScoreOf(SELLER)).isEqualTo("4.50");
        assertThat(vibeOf(SELLER)).isEqualTo(58);
    }

    @Test
    @DisplayName("앙코르 지수는 0~100으로 클램프된다 (AC-ACC-VIBE-001)")
    void vibeScoreIsClamped() throws Exception {
        setVibe(SELLER, 2);
        mockMvc.perform(write(buyerToken, insertOrder(BUYER, "CONFIRMED"), 1, null))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sellerEncoreVibeScore").value(0));

        setVibe(SELLER, 98);
        mockMvc.perform(write(otherBuyerToken, insertOrder(OTHER_BUYER, "CONFIRMED"), 5, null))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sellerEncoreVibeScore").value(100));
    }

    @Test
    @DisplayName("같은 판매자에게 동시에 리뷰가 달려도 델타가 사라지지 않는다 (ACC-VIBE-001)")
    void concurrentReviewsDoNotLoseVibeDelta() throws Exception {
        long firstOrder = insertOrder(BUYER, "CONFIRMED");
        long secondOrder = insertOrder(OTHER_BUYER, "CONFIRMED");

        // 앙코르 지수는 델타 누적이고 리뷰는 수정·삭제가 없다(ACC-REV-004). 애플리케이션이
        // 현재 값을 읽어 더하면 둘 다 50을 읽고 한쪽 델타가 영구히 사라진다.
        var go = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> {
                go.await();
                return mockMvc.perform(write(buyerToken, firstOrder, 5, null))
                        .andReturn().getResponse().getStatus();
            });
            var second = pool.submit(() -> {
                go.await();
                return mockMvc.perform(write(otherBuyerToken, secondOrder, 5, null))
                        .andReturn().getResponse().getStatus();
            });
            go.countDown();
            assertThat(first.get()).isEqualTo(201);
            assertThat(second.get()).isEqualTo(201);
        } finally {
            pool.shutdownNow();
        }

        // 50 + 5 + 5 = 60. 하나라도 유실되면 55다.
        assertThat(vibeOf(SELLER)).isEqualTo(60);
        assertThat(reviewScoreOf(SELLER)).isEqualTo("5.00");
    }

    @Test
    @DisplayName("동시에 달린 두 리뷰의 점수가 평균에 모두 들어간다 (AC-ACC-REV-005)")
    void concurrentReviewsAreBothCountedInAverage() throws Exception {
        long firstOrder = insertOrder(BUYER, "CONFIRMED");
        long secondOrder = insertOrder(OTHER_BUYER, "CONFIRMED");

        // 판매자 행을 붙잡아 두 요청을 모두 잠금 앞에 세운다. 잠금 전 조회에서 스냅숏이 고정되면
        // 나중에 풀려난 쪽이 앞 리뷰를 보지 못하고 자기 점수만으로 평균을 낸다.
        try (var pool = Executors.newFixedThreadPool(2)) {
            var requests = transactionTemplate.execute(status -> {
                jdbcClient.sql("SELECT id FROM `user` WHERE id = :id FOR UPDATE")
                        .param("id", SELLER).query(Long.class).single();
                var first = pool.submit(() -> mockMvc.perform(write(buyerToken, firstOrder, 5, null))
                        .andReturn().getResponse().getStatus());
                var second = pool.submit(() -> mockMvc.perform(write(otherBuyerToken, secondOrder, 1, null))
                        .andReturn().getResponse().getStatus());
                await().atMost(Duration.ofSeconds(15)).until(() -> waitingOnUser() == 2);
                return List.of(first, second);
            });
            for (var request : requests) {
                assertThat(request.get(20, TimeUnit.SECONDS)).isEqualTo(201);
            }
        }

        // (5 + 1) / 2 = 3.00. 한쪽만 세면 5.00이나 1.00이다.
        assertThat(reviewScoreOf(SELLER)).isEqualTo("3.00");
    }

    @Test
    @DisplayName("같은 주문에 두 번째 리뷰는 409다 (AC-ACC-REV-001)")
    void oneReviewPerOrder() throws Exception {
        long orderId = insertOrder(BUYER, "CONFIRMED");
        mockMvc.perform(write(buyerToken, orderId, 5, null)).andExpect(status().isCreated());

        mockMvc.perform(write(buyerToken, orderId, 3, "다시 씁니다"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REVIEW_ALREADY_EXISTS"));

        assertThat(reviewCountOf(SELLER)).isEqualTo(1);
        assertThat(reviewScoreOf(SELLER)).isEqualTo("5.00");
    }

    @Test
    @DisplayName("CONFIRMED가 아닌 주문은 409이고 리뷰도 평점도 만들지 않는다 (AC-ACC-REV-002)")
    void onlyConfirmedOrdersAreReviewable() throws Exception {
        for (String status : List.of("PAID", "TICKET_SENT", "DISPUTED", "CANCELLED", "REFUNDED")) {
            mockMvc.perform(write(buyerToken, insertOrder(BUYER, status), 5, null))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("ORDER_NOT_REVIEWABLE"));
        }
        assertThat(reviewCountOf(SELLER)).isZero();
        assertThat(reviewScoreOf(SELLER)).isNull();
    }

    @Test
    @DisplayName("판매자와 제3자의 작성은 403, 없는 주문은 404다 (AC-ACC-REV-001)")
    void onlyTheBuyerMayWrite() throws Exception {
        long orderId = insertOrder(BUYER, "CONFIRMED");

        mockMvc.perform(write(sellerToken, orderId, 5, null))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(write(otherBuyerToken, orderId, 5, null))
                .andExpect(status().isForbidden());
        // 관리자도 남의 이름으로 리뷰를 쓸 수 없다 — 쓰면 review_score가 오염된다.
        mockMvc.perform(write(tokenService.issueAccessToken(OTHER_BUYER, Role.ADMIN), orderId, 5, null))
                .andExpect(status().isForbidden());
        mockMvc.perform(write(buyerToken, 999_999L, 5, null))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));

        assertThat(reviewCountOf(SELLER)).isZero();
    }

    @Test
    @DisplayName("점수는 1~5 정수다. 범위를 벗어나면 422이고 코멘트는 생략할 수 있다 (AC-ACC-REV-003)")
    void scoreRangeAndOptionalComment() throws Exception {
        mockMvc.perform(write(buyerToken, insertOrder(BUYER, "CONFIRMED"), 0, null))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(write(buyerToken, insertOrder(BUYER, "CONFIRMED"), 6, null))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(writeRaw(buyerToken, insertOrder(BUYER, "CONFIRMED"),
                        "{\"score\":3,\"comment\":\"" + "가".repeat(1001) + "\"}"))
                .andExpect(status().isUnprocessableEntity());
        assertThat(reviewCountOf(SELLER)).isZero();

        mockMvc.perform(writeRaw(buyerToken, insertOrder(BUYER, "CONFIRMED"), "{\"score\":3}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.comment").value((Object) null));
    }

    @Test
    @DisplayName("수정·삭제 경로는 존재하지 않는다 (ACC-REV-004)")
    void noEditOrDeletePath() throws Exception {
        long orderId = insertOrder(BUYER, "CONFIRMED");
        mockMvc.perform(write(buyerToken, orderId, 5, "원본")).andExpect(status().isCreated());
        long reviewId = jdbcClient.sql("SELECT id FROM review WHERE order_id = :id")
                .param("id", orderId).query(Long.class).single();

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .patch("/api/orders/" + orderId + "/reviews")
                        .header("Authorization", "Bearer " + buyerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"score\":1}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/reviews/" + reviewId)
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isNotFound());

        assertThat(reviewScoreOf(SELLER)).isEqualTo("5.00");
    }

    // ---- 공개 조회 -------------------------------------------------------

    @Test
    @DisplayName("공개 목록은 최신순이고 주문·리뷰어 식별자를 담지 않는다 (AC-ACC-REV-003)")
    void publicListHidesOrderAndReviewer() throws Exception {
        long firstOrder = insertOrder(BUYER, "CONFIRMED");
        mockMvc.perform(write(buyerToken, firstOrder, 3, null)).andExpect(status().isCreated());
        mockMvc.perform(write(otherBuyerToken, insertOrder(OTHER_BUYER, "CONFIRMED"), 5, "최근 리뷰"))
                .andExpect(status().isCreated());

        String body = mockMvc.perform(get("/api/users/" + SELLER + "/reviews"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].score").value(5))
                .andExpect(jsonPath("$.items[0].reviewerNickname").value("이관람"))
                .andExpect(jsonPath("$.items[1].score").value(3))
                .andExpect(jsonPath("$.items[1].comment").value((Object) null))
                .andExpect(jsonPath("$.reviewScore").value(4.00))
                .andExpect(jsonPath("$.reviewCount").value(2))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.items[0].orderId").doesNotExist())
                .andExpect(jsonPath("$.items[0].reviewerId").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(String.valueOf(firstOrder + 1000000));
    }

    @Test
    @DisplayName("리뷰가 없으면 items는 빈 배열, reviewScore는 null이다 (AC-ACC-REV-006)")
    void emptyListKeepsNullScore() throws Exception {
        mockMvc.perform(get("/api/users/" + SELLER + "/reviews"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.reviewScore").value((Object) null))
                .andExpect(jsonPath("$.reviewCount").value(0));
    }

    @Test
    @DisplayName("커서로 다음 페이지를 이어 읽고 항목이 겹치지 않는다 (trade-api.md §1.3)")
    void cursorPaging() throws Exception {
        mockMvc.perform(write(buyerToken, insertOrder(BUYER, "CONFIRMED"), 2, null))
                .andExpect(status().isCreated());
        mockMvc.perform(write(otherBuyerToken, insertOrder(OTHER_BUYER, "CONFIRMED"), 4, null))
                .andExpect(status().isCreated());

        String first = mockMvc.perform(get("/api/users/" + SELLER + "/reviews?limit=1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();
        long firstId = ((Number) JsonPath.read(first, "$.items[0].id")).longValue();
        String cursor = JsonPath.read(first, "$.nextCursor");

        mockMvc.perform(get("/api/users/" + SELLER + "/reviews?limit=1&cursor=" + cursor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(org.hamcrest.Matchers.not((int) firstId)))
                .andExpect(jsonPath("$.hasNext").value(false));

        mockMvc.perform(get("/api/users/" + SELLER + "/reviews?cursor=not-a-cursor"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mockMvc.perform(get("/api/users/" + SELLER + "/reviews?limit=101"))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    @DisplayName("없는 회원의 리뷰 목록은 404다 (account-api.md §5)")
    void unknownSeller() throws Exception {
        mockMvc.perform(get("/api/users/999999/reviews"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
    }

    // ---- 도우미 ---------------------------------------------------------

    private static MockHttpServletRequestBuilder write(
            String token, long orderId, int score, String comment) {
        String body = comment == null
                ? "{\"score\":%d}".formatted(score)
                : "{\"score\":%d,\"comment\":\"%s\"}".formatted(score, comment);
        return writeRaw(token, orderId, body);
    }

    private static MockHttpServletRequestBuilder writeRaw(String token, long orderId, String body) {
        return post("/api/orders/" + orderId + "/reviews")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, '$2a$10$notusedinthistest', :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", email).param("nickname", nickname).update();
    }

    private void insertPerformance() {
        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-REVIEW', '리뷰 테스트 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 3 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();
    }

    /** 매물 1건. {@code ux_order_listing}이 매물당 주문 하나라 주문마다 새 매물이 필요하다. */
    private long insertListing() {
        jdbcClient.sql("""
                INSERT INTO listing
                    (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                     zone, row_no, seat_numbers, seller_attested_adjacent, delivery,
                     price, face_value, status, created_at, updated_at)
                VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                        'A', '12', '[5,7]', TRUE, '["SHIPPING"]',
                        105000, 105000, 'SOLD', NOW(6), NOW(6))
                """).param("seller", SELLER).param("session", SESSION).update();
        return jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    /** 주문 1건. 리뷰는 주문당 하나라 테스트마다 새 주문이 필요하고, 주문마다 새 매물이 필요하다. */
    private long insertOrder(long buyerId, String status) {
        long listingId = insertListing();
        jdbcClient.sql("""
                INSERT INTO payment
                    (listing_id, buyer_id, unit_price, quantity, shipping_fee, total_amount,
                     provider_order_id, status, created_at, updated_at)
                VALUES (:listing, :buyer, 105000, 2, 3000, 213000,
                        CONCAT('review-test-', UUID()), 'CONFIRMED', NOW(6), NOW(6))
                """).param("listing", listingId).param("buyer", buyerId).update();
        long paymentId = jdbcClient.sql("SELECT MAX(id) FROM payment").query(Long.class).single();
        jdbcClient.sql("""
                INSERT INTO `order`
                    (payment_id, listing_id, buyer_id, price, quantity, shipping_fee,
                     total_amount, delivery_method, status, created_at, updated_at)
                VALUES (:payment, :listing, :buyer, 105000, 2, 3000, 213000,
                        'SHIPPING', :status, NOW(6), NOW(6))
                """).param("payment", paymentId).param("listing", listingId)
                .param("buyer", buyerId).param("status", status).update();
        return jdbcClient.sql("SELECT MAX(id) FROM `order`").query(Long.class).single();
    }

    /** `user` 행 잠금을 기다리는 트랜잭션 수. */
    private int waitingOnUser() {
        return jdbcClient.sql("""
                        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_NAME = 'user'
                        """).query(Integer.class).single();
    }

    private void setVibe(long userId, int vibe) {
        jdbcClient.sql("UPDATE `user` SET encore_vibe_score = :vibe WHERE id = :id")
                .param("vibe", vibe).param("id", userId).update();
    }

    private String reviewScoreOf(long userId) {
        return jdbcClient.sql("SELECT review_score FROM `user` WHERE id = :id")
                .param("id", userId).query(String.class).optional().orElse(null);
    }

    private Integer vibeOf(long userId) {
        return jdbcClient.sql("SELECT encore_vibe_score FROM `user` WHERE id = :id")
                .param("id", userId).query(Integer.class).single();
    }

    private Integer versionOf(long userId) {
        return jdbcClient.sql("SELECT version FROM `user` WHERE id = :id")
                .param("id", userId).query(Integer.class).single();
    }

    private long reviewCountOf(long sellerId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM review WHERE seller_id = :id")
                .param("id", sellerId).query(Long.class).single();
    }
}
