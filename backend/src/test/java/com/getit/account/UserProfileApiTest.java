package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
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

/**
 * 프로필 계약. 정본은 docs/api/account-api.md §4와 {@code ACC-PROF-001~005}다.
 *
 * <p>핵심은 <b>공개 응답에 본인 전용 필드가 없는 것</b>({@code ACC-PROF-004})과
 * <b>평점·제재 상태를 쓰는 경로가 없는 것</b>({@code ACC-PROF-003}, {@code ACC-SANCT-001})이다.
 * 둘 다 성공 케이스로는 드러나지 않으므로 필드의 부재를 직접 확인한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class UserProfileApiTest {

    private static final String DOMAIN = "@profile.test";
    private static final long SELLER = 8001L;
    private static final long BUYER = 8002L;
    private static final long ADMIN = 8003L;
    private static final long PERFORMANCE = 8101L;
    private static final long SESSION = 8201L;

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
    @AfterEach
    void clean() {
        jdbcClient.sql("DELETE FROM `order` WHERE buyer_id IN (:ids)")
                .param("ids", java.util.List.of(SELLER, BUYER, ADMIN)).update();
        jdbcClient.sql("DELETE FROM payment WHERE buyer_id IN (:ids)")
                .param("ids", java.util.List.of(SELLER, BUYER, ADMIN)).update();
        jdbcClient.sql("DELETE FROM listing WHERE seller_id IN (:ids)")
                .param("ids", java.util.List.of(SELLER, BUYER, ADMIN)).update();
        jdbcClient.sql("DELETE FROM performance_session WHERE id = :id").param("id", SESSION).update();
        jdbcClient.sql("DELETE FROM performance WHERE id = :id").param("id", PERFORMANCE).update();
        jdbcClient.sql("DELETE FROM `user` WHERE email LIKE :domain")
                .param("domain", "%" + DOMAIN).update();
    }

    @BeforeEach
    void setUp() {
        insertUser(SELLER, "seller" + DOMAIN, "박판매");
        insertUser(BUYER, "buyer" + DOMAIN, "김구매");
        insertUser(ADMIN, "admin" + DOMAIN, "관리자");
        sellerToken = tokenService.issueAccessToken(SELLER, Role.USER);
        buyerToken = tokenService.issueAccessToken(BUYER, Role.USER);
        adminToken = tokenService.issueAccessToken(ADMIN, Role.ADMIN);
    }

    // ---- 본인 조회 -------------------------------------------------------

    @Test
    @DisplayName("본인 조회는 기본값을 그대로 보여준다 — review_score는 NULL이다 (AC-ACC-PROF-001)")
    void myProfileShowsDefaults() throws Exception {
        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(SELLER))
                .andExpect(jsonPath("$.nickname").value("박판매"))
                .andExpect(jsonPath("$.email").value("seller" + DOMAIN))
                .andExpect(jsonPath("$.reviewScore").value((Object) null))
                .andExpect(jsonPath("$.encoreVibeScore").value(50))
                .andExpect(jsonPath("$.sellerStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.sellSuspendedUntil").value((Object) null))
                .andExpect(jsonPath("$.pointBalance").value(0))
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    @DisplayName("본인 조회는 어떤 상태도 바꾸지 않는다 — 매물도 자동 재활성화되지 않는다 (ACC-SANCT-004)")
    void readingProfileChangesNothing() throws Exception {
        suspendSeller();
        long listingId = insertListing("SUSPENDED_BY_POLICY");

        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerStatus").value("TEMPORARILY_SUSPENDED"))
                .andExpect(jsonPath("$.sellSuspendedUntil").exists())
                .andExpect(jsonPath("$.reactivationPendingListingCount").value(1));

        assertThat(statusOfListing(listingId)).isEqualTo("SUSPENDED_BY_POLICY");
        assertThat(sellerStatusOf(SELLER)).isEqualTo("TEMPORARILY_SUSPENDED");
    }

    @Test
    @DisplayName("두 집계는 컬럼이 아니라 매번 세는 값이다 (ACC-PROF-005·ACC-SANCT-004)")
    void aggregatesAreCounted() throws Exception {
        long soldListing = insertListing("SOLD");
        insertListing("SUSPENDED_BY_POLICY");
        insertListing("SUSPENDED_BY_POLICY");
        insertCancelledOrder(soldListing);

        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerCancelledOrderCount").value(1))
                .andExpect(jsonPath("$.reactivationPendingListingCount").value(2));

        // 취소 주문 집계는 판매자 축이다 — 구매자에게는 잡히지 않는다.
        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerCancelledOrderCount").value(0));
    }

    // ---- 공개 조회 -------------------------------------------------------

    @Test
    @DisplayName("공개 응답에는 본인 전용 필드가 하나도 없다 (AC-ACC-PROF-004)")
    void publicProfileHidesOwnerOnlyFields() throws Exception {
        suspendSeller();

        String body = mockMvc.perform(get("/api/users/" + SELLER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(SELLER))
                .andExpect(jsonPath("$.nickname").value("박판매"))
                .andExpect(jsonPath("$.reviewScore").value((Object) null))
                .andExpect(jsonPath("$.encoreVibeScore").value(50))
                .andExpect(jsonPath("$.sellerStatus").value("TEMPORARILY_SUSPENDED"))
                .andExpect(jsonPath("$.sellerCancelledOrderCount").value(0))
                // 본인 전용 여섯 항목이 응답에 존재하지 않는다.
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.phoneNumber").doesNotExist())
                .andExpect(jsonPath("$.phoneVerified").doesNotExist())
                .andExpect(jsonPath("$.sellSuspendedUntil").doesNotExist())
                .andExpect(jsonPath("$.reactivationPendingListingCount").doesNotExist())
                .andExpect(jsonPath("$.pointBalance").doesNotExist())
                .andExpect(jsonPath("$.version").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(DOMAIN);
    }

    @Test
    @DisplayName("타인이 조회해도 403이 아니고 토큰이 있어도 필드가 늘지 않는다 (AC-ACC-PROF-004)")
    void publicProfileIsTheSameForEveryone() throws Exception {
        String anonymous = mockMvc.perform(get("/api/users/" + SELLER))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String asOther = mockMvc.perform(get("/api/users/" + SELLER)
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String asOwner = mockMvc.perform(get("/api/users/" + SELLER)
                        .header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(asOther).isEqualTo(anonymous);
        assertThat(asOwner).isEqualTo(anonymous);
    }

    @Test
    @DisplayName("없는 회원은 404이고 401·403은 이 경로에 없다 (account-api.md §4)")
    void publicProfileOfUnknownUser() throws Exception {
        mockMvc.perform(get("/api/users/999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
    }

    // ---- 닉네임 변경 -----------------------------------------------------

    @Test
    @DisplayName("닉네임을 바꾸면 version이 1 증가한다 (AC-ACC-PROF-002)")
    void changeNickname() throws Exception {
        mockMvc.perform(patchProfile(sellerToken, "{\"version\":0,\"nickname\":\"박판매자\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value("박판매자"))
                .andExpect(jsonPath("$.version").value(1));

        assertThat(nicknameOf(SELLER)).isEqualTo("박판매자");
    }

    @Test
    @DisplayName("같은 닉네임으로 저장하면 200이지만 version은 그대로다 (account-api.md §4 부수 효과 2)")
    void sameNicknameIsANoOp() throws Exception {
        mockMvc.perform(patchProfile(sellerToken, "{\"version\":0,\"nickname\":\"박판매\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value("박판매"))
                .andExpect(jsonPath("$.version").value(0));

        assertThat(nicknameOf(SELLER)).isEqualTo("박판매");
    }

    @Test
    @DisplayName("내 닉네임의 대소문자만 바꾸는 것은 중복이 아니다 (ACC-PROF-002)")
    void changingOnlyLetterCaseOfOwnNicknameIsNotDuplicate() throws Exception {
        // 닉네임 콜레이션은 대소문자를 구분하지 않아 자기 행이 "이미 쓰는 닉네임"으로 잡힌다.
        jdbcClient.sql("UPDATE `user` SET nickname = 'EncoreFan' WHERE id = :id").param("id", SELLER).update();

        mockMvc.perform(patchProfile(sellerToken, "{\"nickname\":\"encorefan\",\"version\":0}"))
                .andExpect(status().isOk());

        assertThat(nicknameOf(SELLER)).isEqualTo("encorefan");
    }

    @Test
    @DisplayName("version 불일치는 409이고 닉네임은 그대로다 (AC-ACC-PROF-002)")
    void versionConflictChangesNothing() throws Exception {
        mockMvc.perform(patchProfile(sellerToken, "{\"version\":7,\"nickname\":\"바뀐이름\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        assertThat(nicknameOf(SELLER)).isEqualTo("박판매");
    }

    @Test
    @DisplayName("version 누락은 422가 아니라 400이다 (trade-api.md §1.4)")
    void versionIsRequired() throws Exception {
        mockMvc.perform(patchProfile(sellerToken, "{\"nickname\":\"바뀐이름\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERSION_REQUIRED"));

        assertThat(nicknameOf(SELLER)).isEqualTo("박판매");
    }

    @Test
    @DisplayName("이미 쓰는 닉네임은 409, 길이 위반은 422다 (AC-ACC-PROF-002)")
    void duplicateAndMalformedNickname() throws Exception {
        mockMvc.perform(patchProfile(sellerToken, "{\"version\":0,\"nickname\":\"김구매\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NICKNAME_DUPLICATE"));
        mockMvc.perform(patchProfile(sellerToken,
                        "{\"version\":0,\"nickname\":\"" + "가".repeat(31) + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        assertThat(nicknameOf(SELLER)).isEqualTo("박판매");
    }

    @Test
    @DisplayName("평점·제재 상태를 실으면 400이다 — 그 필드를 쓰는 경로가 없다 (AC-ACC-PROF-001)")
    void ownerCannotWriteScoreOrSanction() throws Exception {
        suspendSeller();

        mockMvc.perform(patchProfile(sellerToken,
                        "{\"version\":0,\"nickname\":\"박판매\",\"reviewScore\":5.00}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mockMvc.perform(patchProfile(sellerToken,
                        "{\"version\":0,\"nickname\":\"박판매\",\"sellerStatus\":\"ACTIVE\"}"))
                .andExpect(status().isBadRequest());

        assertThat(sellerStatusOf(SELLER)).isEqualTo("TEMPORARILY_SUSPENDED");
        assertThat(reviewScoreOf(SELLER)).isNull();
    }

    @Test
    @DisplayName("제재 중에도 닉네임은 바꿀 수 있다 (account-api.md §4)")
    void sanctionDoesNotBlockNicknameChange() throws Exception {
        suspendSeller();

        mockMvc.perform(patchProfile(sellerToken, "{\"version\":0,\"nickname\":\"정지판매자\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerStatus").value("TEMPORARILY_SUSPENDED"));
    }

    // ---- 관리자 조회 -----------------------------------------------------

    @Test
    @DisplayName("ADMIN은 임의 회원의 본인 표현을 받고 USER의 호출은 403이다 (AC-ACC-PROF-004)")
    void adminSeesOwnerRepresentation() throws Exception {
        mockMvc.perform(get("/api/admin/users/" + SELLER)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("seller" + DOMAIN))
                .andExpect(jsonPath("$.sellSuspendedUntil").value((Object) null))
                .andExpect(jsonPath("$.pointBalance").value(0))
                .andExpect(jsonPath("$.version").value(0));

        mockMvc.perform(get("/api/admin/users/" + SELLER)
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/admin/users/999999")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
    }

    // ---- 도우미 ---------------------------------------------------------

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
            patchProfile(String token, String body) {
        return patch("/api/users/me")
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

    /** 임시 정지 상태로 만든다. 이 경로는 분쟁 판정이 소유하며 API로는 쓸 수 없다. */
    private void suspendSeller() {
        jdbcClient.sql("""
                UPDATE `user`
                   SET seller_status = 'TEMPORARILY_SUSPENDED',
                       sell_suspended_until = DATE_ADD(NOW(6), INTERVAL 7 DAY)
                 WHERE id = :id
                """).param("id", SELLER).update();
    }

    private long insertListing(String status) {
        ensurePerformance();
        jdbcClient.sql("""
                INSERT INTO listing
                    (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                     zone, row_no, seat_numbers, seller_attested_adjacent, delivery,
                     price, face_value, status, created_at, updated_at)
                VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                        'A', '12', '[5,7]', TRUE, '["SHIPPING"]',
                        105000, 105000, :status, NOW(6), NOW(6))
                """).param("seller", SELLER).param("session", SESSION).param("status", status).update();
        return jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    /** 취소된 주문 1건. 판매자 축은 {@code listing.seller_id}다. */
    private void insertCancelledOrder(long listingId) {
        jdbcClient.sql("""
                INSERT INTO payment
                    (listing_id, buyer_id, unit_price, quantity, shipping_fee, total_amount,
                     provider_order_id, status, created_at, updated_at)
                VALUES (:listing, :buyer, 105000, 2, 3000, 213000,
                        'profile-test-order', 'CANCELLED', NOW(6), NOW(6))
                """).param("listing", listingId).param("buyer", BUYER).update();
        long paymentId = jdbcClient.sql("SELECT MAX(id) FROM payment").query(Long.class).single();
        jdbcClient.sql("""
                INSERT INTO `order`
                    (payment_id, listing_id, buyer_id, price, quantity, shipping_fee,
                     total_amount, delivery_method, status, created_at, updated_at)
                VALUES (:payment, :listing, :buyer, 105000, 2, 3000, 213000,
                        'SHIPPING', 'CANCELLED', NOW(6), NOW(6))
                """).param("payment", paymentId).param("listing", listingId).param("buyer", BUYER).update();
    }

    private void ensurePerformance() {
        Long existing = jdbcClient.sql("SELECT COUNT(*) FROM performance WHERE id = :id")
                .param("id", PERFORMANCE).query(Long.class).single();
        if (existing > 0) {
            return;
        }
        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-PROFILE', '프로필 테스트 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 3 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();
    }

    private String nicknameOf(long userId) {
        return jdbcClient.sql("SELECT nickname FROM `user` WHERE id = :id")
                .param("id", userId).query(String.class).single();
    }

    private String sellerStatusOf(long userId) {
        return jdbcClient.sql("SELECT seller_status FROM `user` WHERE id = :id")
                .param("id", userId).query(String.class).single();
    }

    private String reviewScoreOf(long userId) {
        return jdbcClient.sql("SELECT review_score FROM `user` WHERE id = :id")
                .param("id", userId).query(String.class).optional().orElse(null);
    }

    private String statusOfListing(long listingId) {
        return jdbcClient.sql("SELECT status FROM listing WHERE id = :id")
                .param("id", listingId).query(String.class).single();
    }
}
