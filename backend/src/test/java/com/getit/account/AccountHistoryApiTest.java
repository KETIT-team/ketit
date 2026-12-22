package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestAdmins;
import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 위반 기록과 포인트 원장 계약. 정본은 docs/api/account-api.md §6·§8이고 규범 문장은
 * {@code ACC-SANCT-005}·{@code ESCROW-PT-003}·{@code ESCROW-PT-005}다.
 *
 * <p>확인하려는 것 셋. <b>위반 기록은 본인과 ADMIN만 읽는다</b>, <b>같은 기록이 공개 프로필에는
 * 나가지 않는다</b>, 그리고 <b>{@code point_balance} 캐시가 원장 합계와 일치한다</b>.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class AccountHistoryApiTest {

    private static final String DOMAIN = "@history.test";
    private static final long SELLER = 5501L;
    private static final long BUYER = 5502L;
    private static final long ADMIN = 5503L;
    private static final long PERFORMANCE = 5601L;
    private static final long SESSION = 5701L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    private String sellerToken;
    private String buyerToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        insertUser(SELLER, "seller" + DOMAIN, "박판매");
        insertUser(BUYER, "buyer" + DOMAIN, "김구매");
        insertUser(ADMIN, "admin" + DOMAIN, "관리자");
        sellerToken = tokenService.issueAccessToken(SELLER, Role.USER);
        buyerToken = tokenService.issueAccessToken(BUYER, Role.USER);
        TestAdmins.grant(jdbcClient, ADMIN);
        adminToken = tokenService.issueAccessToken(ADMIN, Role.ADMIN);
        insertPerformance();
    }

    // ---- 위반 기록 -------------------------------------------------------

    @Test
    @DisplayName("본인은 근거 분쟁과 판정 관리자를 함께 받는다 (AC-ACC-SANCT-005)")
    void ownerSeesViolationsWithDispute() throws Exception {
        long firstDispute = insertResolvedDispute();
        long secondDispute = insertResolvedDispute();
        insertViolation(firstDispute, 1, 7, 10);
        insertViolation(secondDispute, 2, 30, 1);
        suspendSeller();

        mockMvc.perform(get("/api/users/" + SELLER + "/violations")
                        .header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].sequenceNo").value(2))
                .andExpect(jsonPath("$.items[0].type").value("FALSE_ADJACENCY"))
                .andExpect(jsonPath("$.items[0].disputeId").value(secondDispute))
                .andExpect(jsonPath("$.items[0].resolvedBy").value(ADMIN))
                .andExpect(jsonPath("$.items[0].suspendedUntil").exists())
                .andExpect(jsonPath("$.items[1].sequenceNo").value(1))
                .andExpect(jsonPath("$.sellerStatus").value("TEMPORARILY_SUSPENDED"))
                .andExpect(jsonPath("$.sellSuspendedUntil").exists());
    }

    @Test
    @DisplayName("ADMIN은 읽고 제3자는 403이다. 없는 회원은 404다 (AC-ACC-SANCT-005)")
    void onlyOwnerAndAdminMayRead() throws Exception {
        insertViolation(insertResolvedDispute(), 1, 7, 1);

        mockMvc.perform(get("/api/users/" + SELLER + "/violations")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1));
        mockMvc.perform(get("/api/users/" + SELLER + "/violations")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/users/" + SELLER + "/violations"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/users/999999/violations")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
    }

    @Test
    @DisplayName("같은 기록이 공개 프로필 응답에는 없다 (ACC-PROF-004·ACC-SANCT-005)")
    void violationsNeverLeakIntoPublicProfile() throws Exception {
        insertViolation(insertResolvedDispute(), 1, 7, 1);
        suspendSeller();

        String body = mockMvc.perform(get("/api/users/" + SELLER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerStatus").value("TEMPORARILY_SUSPENDED"))
                .andExpect(jsonPath("$.sellSuspendedUntil").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("FALSE_ADJACENCY").doesNotContain("disputeId");
    }

    @Test
    @DisplayName("영구 정지를 만든 기록의 suspendedUntil은 null이다 (account-api.md §6)")
    void permanentViolationHasNoReleaseTime() throws Exception {
        long disputeId = insertResolvedDispute();
        jdbcClient.sql("""
                INSERT INTO seller_violation
                    (seller_id, dispute_id, type, sequence_no, suspended_until, created_at)
                VALUES (:seller, :dispute, 'FALSE_ADJACENCY', 3, NULL, NOW(6))
                """).param("seller", SELLER).param("dispute", disputeId).update();

        mockMvc.perform(get("/api/users/" + SELLER + "/violations")
                        .header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].suspendedUntil").value((Object) null));
    }

    // ---- 포인트 원장 -----------------------------------------------------

    @Test
    @DisplayName("원장은 최신순이고 잔액 캐시가 합계와 일치한다 (ESCROW-PT-003·ESCROW-PT-005)")
    void pointLedgerMatchesCachedBalance() throws Exception {
        insertPoint(BUYER, 21_300, "PENALTY_COMPENSATION", 88, 3);
        insertPoint(BUYER, -5_000, "PURCHASE_REDEMPTION", 9101, 2);
        insertPoint(BUYER, 5_000, "REDEMPTION_REVERSED", 9101, 1);
        // 잔액 캐시는 원장 쓰기 경로가 함께 갱신한다. 여기서는 그 결과를 확인만 한다.
        jdbcClient.sql("UPDATE `user` SET point_balance = 21300 WHERE id = :id")
                .param("id", BUYER).update();

        mockMvc.perform(get("/api/users/me/points")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].reason").value("REDEMPTION_REVERSED"))
                .andExpect(jsonPath("$.items[0].amount").value(5000))
                .andExpect(jsonPath("$.items[1].amount").value(-5000))
                .andExpect(jsonPath("$.items[2].reason").value("PENALTY_COMPENSATION"))
                .andExpect(jsonPath("$.hasNext").value(false));

        long ledgerSum = jdbcClient.sql(
                        "SELECT COALESCE(SUM(amount),0) FROM point_transaction WHERE user_id = :id")
                .param("id", BUYER).query(Long.class).single();
        long cached = jdbcClient.sql("SELECT point_balance FROM `user` WHERE id = :id")
                .param("id", BUYER).query(Long.class).single();
        assertThat(cached).isEqualTo(ledgerSum);

        // 잔액은 이 목록이 아니라 본인 프로필이 준다 — 두 곳에 두면 갈라진다.
        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pointBalance").value(21300));
    }

    @Test
    @DisplayName("원장은 본인 것만 보이고 커서로 이어 읽는다 (account-api.md §8)")
    void ledgerIsOwnerScopedAndPaged() throws Exception {
        insertPoint(BUYER, 1_000, "PENALTY_COMPENSATION", 1, 2);
        insertPoint(BUYER, 2_000, "PENALTY_COMPENSATION", 2, 1);
        insertPoint(SELLER, 9_999, "PENALTY_COMPENSATION", 3, 1);

        String first = mockMvc.perform(get("/api/users/me/points?limit=1")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].amount").value(2000))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();

        mockMvc.perform(get("/api/users/me/points?limit=1&cursor="
                        + JsonPath.read(first, "$.nextCursor"))
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].amount").value(1000))
                .andExpect(jsonPath("$.hasNext").value(false));

        // 남의 원장은 이 경로로 볼 수 없다 — 경로에 사용자 축이 없다.
        mockMvc.perform(get("/api/users/me/points")
                        .header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].amount").value(9999));
    }

    @Test
    @DisplayName("원장이 비어 있으면 빈 배열이고 토큰이 없으면 401이다 (account-api.md §8)")
    void emptyLedgerAndUnauthenticated() throws Exception {
        mockMvc.perform(get("/api/users/me/points")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.hasNext").value(false));
        mockMvc.perform(get("/api/users/me/points")).andExpect(status().isUnauthorized());
    }

    // ---- 도우미 ---------------------------------------------------------

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, '$2a$10$notusedinthistest', :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", email).param("nickname", nickname).update();
    }

    private void insertPerformance() {
        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-HISTORY', '이력 테스트 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 3 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();
    }

    /** 판정이 끝난 분쟁 1건. 위반 기록은 분쟁을 FK로 참조한다. */
    private long insertResolvedDispute() {
        jdbcClient.sql("""
                INSERT INTO listing
                    (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                     zone, row_no, seat_numbers, seller_attested_adjacent, delivery,
                     price, face_value, status, created_at, updated_at)
                VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                        'A', '12', '[5,7]', TRUE, '["SHIPPING"]',
                        105000, 105000, 'SOLD', NOW(6), NOW(6))
                """).param("seller", SELLER).param("session", SESSION).update();
        long listingId = jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
        jdbcClient.sql("""
                INSERT INTO payment
                    (listing_id, buyer_id, unit_price, quantity, shipping_fee, total_amount,
                     provider_order_id, status, created_at, updated_at)
                VALUES (:listing, :buyer, 105000, 2, 3000, 213000,
                        CONCAT('history-', UUID()), 'CONFIRMED', NOW(6), NOW(6))
                """).param("listing", listingId).param("buyer", BUYER).update();
        long paymentId = jdbcClient.sql("SELECT MAX(id) FROM payment").query(Long.class).single();
        jdbcClient.sql("""
                INSERT INTO `order`
                    (payment_id, listing_id, buyer_id, price, quantity, shipping_fee,
                     total_amount, delivery_method, status, created_at, updated_at)
                VALUES (:payment, :listing, :buyer, 105000, 2, 3000, 213000,
                        'SHIPPING', 'CONFIRMED', NOW(6), NOW(6))
                """).param("payment", paymentId).param("listing", listingId)
                .param("buyer", BUYER).update();
        long orderId = jdbcClient.sql("SELECT MAX(id) FROM `order`").query(Long.class).single();
        jdbcClient.sql("""
                INSERT INTO dispute
                    (order_id, reason, description, status, resolution, resolved_by, resolved_at,
                     created_at, updated_at)
                VALUES (:order, 'FALSE_ADJACENCY', '연석이 아니었습니다', 'RESOLVED', 'BUYER_WON',
                        :admin, NOW(6), NOW(6), NOW(6))
                """).param("order", orderId).param("admin", ADMIN).update();
        return jdbcClient.sql("SELECT MAX(id) FROM dispute").query(Long.class).single();
    }

    private void insertViolation(long disputeId, int sequenceNo, int suspendDays, int daysAgo) {
        jdbcClient.sql("""
                INSERT INTO seller_violation
                    (seller_id, dispute_id, type, sequence_no, suspended_until, created_at)
                VALUES (:seller, :dispute, 'FALSE_ADJACENCY', :seq,
                        DATE_ADD(NOW(6), INTERVAL :days DAY),
                        DATE_SUB(NOW(6), INTERVAL :ago DAY))
                """)
                .param("seller", SELLER).param("dispute", disputeId).param("seq", sequenceNo)
                .param("days", suspendDays).param("ago", daysAgo).update();
    }

    private void suspendSeller() {
        jdbcClient.sql("""
                UPDATE `user`
                   SET seller_status = 'TEMPORARILY_SUSPENDED',
                       sell_suspended_until = DATE_ADD(NOW(6), INTERVAL 30 DAY)
                 WHERE id = :id
                """).param("id", SELLER).update();
    }

    private void insertPoint(long userId, int amount, String reason, long refId, int minutesAgo) {
        jdbcClient.sql("""
                INSERT INTO point_transaction (user_id, amount, reason, ref_id, created_at)
                VALUES (:user, :amount, :reason, :ref, DATE_SUB(NOW(6), INTERVAL :ago MINUTE))
                """)
                .param("user", userId).param("amount", amount).param("reason", reason)
                .param("ref", refId).param("ago", minutesAgo).update();
    }
}
