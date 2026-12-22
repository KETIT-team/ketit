package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 인증 계약. 정본은 docs/api/account-api.md §2와 {@code ACC-AUTH-001~007}이다.
 *
 * <p>이 테스트가 지키려는 것은 두 가지다. 하나는 <b>계정 존재 여부가 응답으로 새지 않는 것</b>
 * ({@code ACC-AUTH-003}), 다른 하나는 <b>폐기된 리프레시 토큰이 무엇도 주지 않는 것</b>
 * ({@code ACC-AUTH-006}). 둘 다 통과 케이스만으로는 드러나지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, StubOctomoConfig.class})
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class AuthApiTest {

    /** 이 테스트만 쓰는 이메일 도메인. */
    private static final String DOMAIN = "@auth.test";

    /**
     * 이 테스트만 쓰는 번호 대역. {@code PhoneVerificationApiTest}의 {@code 0101000}과 겹치면
     * 발급 속도 제한(번호 기준)과 {@code ACC-PHONE-003}이 간헐 실패를 만든다.
     */
    private static final String PHONE_PREFIX = "0102000";
    private static final String PHONE = PHONE_PREFIX + "0001";
    private static final String OTHER_PHONE = PHONE_PREFIX + "0002";
    private static final String THIRD_PHONE = PHONE_PREFIX + "0003";

    private static final String EMAIL = "buyer01" + DOMAIN;
    private static final String PASSWORD = "getit-demo-2026";
    private static final String NICKNAME = "김구매";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private OctomoClient octomoClient;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private StubOctomoClient stub() {
        return (StubOctomoClient) octomoClient;
    }

    @BeforeEach
    @AfterEach
    void resetStub() {
        stub().reset();
    }

    // ---- 가입 -----------------------------------------------------------

    @Test
    @DisplayName("가입은 user 1건을 ACTIVE·review_score NULL·인증된 번호로 만든다 (AC-ACC-AUTH-001)")
    void signUpCreatesOneUserWithDefaults() throws Exception {
        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, verifiedSignupTicket(PHONE)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").exists())
                .andExpect(jsonPath("$.nickname").value(NICKNAME))
                .andExpect(jsonPath("$.email").value(EMAIL))
                .andExpect(jsonPath("$.phoneNumber").value(PHONE))
                .andExpect(jsonPath("$.phoneVerified").value(true))
                .andExpect(jsonPath("$.reviewScore").value((Object) null))
                .andExpect(jsonPath("$.encoreVibeScore").value(50))
                .andExpect(jsonPath("$.sellerStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.sellSuspendedUntil").value((Object) null))
                .andExpect(jsonPath("$.sellerCancelledOrderCount").value(0))
                .andExpect(jsonPath("$.reactivationPendingListingCount").value(0))
                .andExpect(jsonPath("$.version").value(0));

        assertThat(countUsers()).isEqualTo(1);
        assertThat(jdbcClient.sql("SELECT role FROM `user` WHERE email = :e")
                .param("e", EMAIL).query(String.class).single()).isEqualTo("USER");
    }

    @Test
    @DisplayName("가입 응답과 DB 어디에도 비밀번호 원문이 없고 해시는 응답에 나가지 않는다 (AC-ACC-AUTH-002)")
    void passwordNeverLeaves() throws Exception {
        String body = mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, verifiedSignupTicket(PHONE)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(PASSWORD).doesNotContain("password");

        String stored = jdbcClient.sql("SELECT password_hash FROM `user` WHERE email = :e")
                .param("e", EMAIL).query(String.class).single();
        assertThat(stored).isNotEqualTo(PASSWORD).startsWith("$2");
        assertThat(body).doesNotContain(stored);
    }

    @Test
    @DisplayName("같은 이메일·닉네임은 409이고 user를 만들지 않는다 (AC-ACC-AUTH-001)")
    void duplicatesConflictAndCreateNothing() throws Exception {
        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, verifiedSignupTicket(PHONE)))
                .andExpect(status().isCreated());

        // 번호는 티켓마다 달라야 한다 — 이미 인증된 번호로는 SIGNUP 발급 자체가 409다.
        mockMvc.perform(signup(EMAIL, PASSWORD, "다른닉네임", verifiedSignupTicket(OTHER_PHONE)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_DUPLICATE"));
        mockMvc.perform(signup("other" + DOMAIN, PASSWORD, NICKNAME, verifiedSignupTicket(THIRD_PHONE)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NICKNAME_DUPLICATE"));

        assertThat(countUsers()).isEqualTo(1);
    }

    @Test
    @DisplayName("형식 위반은 422이고 user를 만들지 않는다 (AC-ACC-AUTH-001)")
    void validationFailsWithoutCreating() throws Exception {
        // 검증은 서비스보다 먼저 돌므로 인증 건은 만들지 않는다 — 없는 id와 아무 코드로 충분하다.
        String anyCode = "GETIT 000000";
        mockMvc.perform(signup("not-an-email", PASSWORD, NICKNAME, 1L, anyCode))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("email"));
        mockMvc.perform(signup(EMAIL, "short", NICKNAME, 1L, anyCode))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("password"));
        mockMvc.perform(signup(EMAIL, PASSWORD, "가".repeat(31), 1L, anyCode))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("nickname"));

        assertThat(countUsers()).isZero();
    }

    @Test
    @DisplayName("스키마에 없는 필드는 400이다 (escrow §1.2 (a))")
    void unknownFieldIsBadRequest() throws Exception {
        mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"a@auth.test","password":"getit-demo-2026",
                                 "nickname":"닉","role":"ADMIN"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));

        assertThat(countUsers()).isZero();
    }

    @Test
    @DisplayName("인증 건이 없으면 가입은 422다")
    void signupRequiresVerification() throws Exception {
        mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","nickname":"%s"}"""
                                .formatted(EMAIL, PASSWORD, NICKNAME)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[*].field")
                        .value(org.hamcrest.Matchers.hasItem("phoneVerificationId")));

        assertThat(countUsers()).isZero();
    }

    @Test
    @DisplayName("소유 확인 전 인증 건으로는 가입할 수 없다")
    void signupRejectsUnverifiedTicket() throws Exception {
        long id = issueSignupTicket(PHONE);

        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, id))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_NOT_VERIFIED"));

        assertThat(countUsers()).isZero();
    }

    @Test
    @DisplayName("가입하면 인증된 번호가 회원에 기록된다")
    void signupRecordsVerifiedPhone() throws Exception {
        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, verifiedSignupTicket(PHONE)))
                .andExpect(status().isCreated());

        assertThat(jdbcClient.sql(
                        "SELECT phone_number FROM `user` WHERE email = :e")
                .param("e", EMAIL).query(String.class).single()).isEqualTo(PHONE);
        assertThat(jdbcClient.sql(
                        "SELECT COUNT(*) FROM `user` WHERE email = :e AND phone_verified_at IS NOT NULL")
                .param("e", EMAIL).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 인증 건으로 두 번 가입할 수 없다")
    void ticketIsSingleUse() throws Exception {
        long ticket = verifiedSignupTicket(PHONE);
        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, ticket))
                .andExpect(status().isCreated());

        mockMvc.perform(signup("other" + DOMAIN, PASSWORD, "다른닉네임", ticket))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_CODE_DISCARDED"));

        assertThat(countUsers()).isEqualTo(1);
    }

    @Test
    @DisplayName("소유 확인 후 10분이 지난 인증 건으로는 가입할 수 없다")
    void staleTicketIsRejected() throws Exception {
        long ticket = verifiedSignupTicket(PHONE);
        // 확인 시각만 과거로 민다 — 시계를 추상화하거나 기다릴 이유가 없다.
        jdbcClient.sql("UPDATE phone_verification SET verified_at = :t WHERE id = :id")
                .param("t", Instant.now().minus(AuthService.TICKET_TTL).minusSeconds(1))
                .param("id", ticket).update();

        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, ticket))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_CODE_EXPIRED"));

        assertThat(countUsers()).isZero();
    }

    @Test
    @DisplayName("PASSWORD_RESET 인증 건으로는 가입할 수 없다")
    void rejectsWrongPurpose() throws Exception {
        String body = mockMvc.perform(post("/api/phone-verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber":"%s","purpose":"PASSWORD_RESET"}""".formatted(PHONE)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(body, "$.id")).longValue();
        stub().deliver(PHONE, JsonPath.read(body, "$.code"));
        mockMvc.perform(check(id, JsonPath.read(body, "$.code")))
                .andExpect(status().isOk());

        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, id))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PHONE_VERIFICATION_NOT_FOUND"));
    }

    @Test
    @DisplayName("남의 티켓 id로는 가입할 수 없다 — 코드가 틀리면 403이고 회원을 만들지 않는다")
    void signupRejectsWrongCode() throws Exception {
        long ticket = verifiedSignupTicket(PHONE);

        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, ticket, "GETIT 000000"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertThat(countUsers()).isZero();
        // 티켓은 소진되지 않았다 — 진짜 주인은 그대로 가입할 수 있어야 한다.
        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, ticket))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("가입의 코드 불일치도 check_count를 태운다 — 롤백되면 무제한 추측이 된다 (AC-ACC-PHONE-002)")
    void signupWrongCodeBurnsACheck() throws Exception {
        long ticket = verifiedSignupTicket(PHONE);
        long before = checkCountOf(ticket);

        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, ticket, "GETIT 000000"))
                .andExpect(status().isForbidden());

        assertThat(checkCountOf(ticket)).isEqualTo(before + 1);
    }

    @Test
    @DisplayName("확인 상한을 다 쓴 티켓은 코드를 대조하기 전에 가입에서 막힌다 (AC-ACC-PHONE-002)")
    void signupRejectsExhaustedTicket() throws Exception {
        long ticket = verifiedSignupTicket(PHONE);
        jdbcClient.sql("UPDATE phone_verification SET check_count = 10 WHERE id = :id")
                .param("id", ticket).update();

        // 코드는 맞다. 그래도 상한이 먼저이므로 429이고 회원은 만들어지지 않는다.
        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, ticket))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));

        assertThat(countUsers()).isZero();
        assertThat(checkCountOf(ticket)).isEqualTo(10);
    }

    @Test
    @DisplayName("가입 경로로는 다른 목적의 티켓 확인 상한을 태울 수 없다 (AC-ACC-PHONE-002)")
    void signupDoesNotBurnOtherPurposeTicket() throws Exception {
        long ticket = verifiedSignupTicket(PHONE);
        jdbcClient.sql("UPDATE phone_verification SET purpose = 'CHANGE' WHERE id = :id")
                .param("id", ticket).update();
        long before = checkCountOf(ticket);

        // 가입은 permitAll이다. 목적이 먼저 걸러지므로 없는 id와 같은 404이고,
        // 남의 티켓 카운터는 한 칸도 줄지 않는다.
        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, ticket, "GETIT 000000"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PHONE_VERIFICATION_NOT_FOUND"));

        assertThat(checkCountOf(ticket)).isEqualTo(before);
    }

    // ---- 로그인 ---------------------------------------------------------

    @Test
    @DisplayName("없는 이메일과 틀린 비밀번호가 같은 401 본문이다 (AC-ACC-AUTH-003)")
    void wrongCredentialsAreIndistinguishable() throws Exception {
        mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, verifiedSignupTicket(PHONE)))
                .andExpect(status().isCreated());

        String wrongPassword = mockMvc.perform(login(EMAIL, "wrong-password-2026"))
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        String unknownEmail = mockMvc.perform(login("nobody" + DOMAIN, PASSWORD))
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();

        assertThat(wrongPassword).isEqualTo(unknownEmail);
        assertThat(JsonPath.<String>read(wrongPassword, "$.code")).isEqualTo("AUTHENTICATION_FAILED");
    }

    @Test
    @DisplayName("로그인은 액세스 토큰 24시간·리프레시 토큰 14일을 발급하고 세션 1건을 남긴다 (AC-ACC-AUTH-005)")
    void loginIssuesBothTokens() throws Exception {
        long userId = signUpAndGetId();

        String body = mockMvc.perform(login(EMAIL, PASSWORD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.userId").value(userId))
                .andExpect(jsonPath("$.role").value("USER"))
                .andReturn().getResponse().getContentAsString();

        assertThat(hoursUntil(JsonPath.read(body, "$.expiresAt"))).isEqualTo(24);
        assertThat(hoursUntil(JsonPath.read(body, "$.refreshTokenExpiresAt"))).isEqualTo(14 * 24);
        assertThat(countLiveSessions(userId)).isEqualTo(1);
        // 원문은 저장하지 않는다 — 해시만 남는다(ACC-AUTH-006).
        assertThat(jdbcClient.sql("SELECT refresh_token_hash FROM user_session WHERE user_id = :id")
                        .param("id", userId).query(String.class).single())
                .isNotEqualTo(JsonPath.<String>read(body, "$.refreshToken"));
    }

    @Test
    @DisplayName("두 번 로그인하면 세션 두 건이 서로를 폐기하지 않고 함께 유효하다 (ACC-AUTH-006)")
    void multipleDevicesKeepSeparateSessions() throws Exception {
        long userId = signUpAndGetId();

        mockMvc.perform(login(EMAIL, PASSWORD)).andExpect(status().isOk());
        mockMvc.perform(login(EMAIL, PASSWORD)).andExpect(status().isOk());

        assertThat(countLiveSessions(userId)).isEqualTo(2);
    }

    // ---- 갱신(회전) -----------------------------------------------------

    @Test
    @DisplayName("갱신은 새 토큰 두 개를 주고 제출한 토큰을 폐기한다. 재사용은 409다 (AC-ACC-AUTH-006)")
    void refreshRotatesAndRejectsReuse() throws Exception {
        long userId = signUpAndGetId();
        String first = refreshTokenOf(mockMvc.perform(login(EMAIL, PASSWORD))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        String rotated = mockMvc.perform(refresh(first))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(userId))
                .andReturn().getResponse().getContentAsString();
        assertThat(refreshTokenOf(rotated)).isNotEqualTo(first);
        assertThat(countLiveSessions(userId)).isEqualTo(1);
        assertThat(countRevokedSessions(userId)).isEqualTo(1);

        // 같은 토큰으로 다시 — 폐기된 토큰은 아무것도 주지 않는다.
        mockMvc.perform(refresh(first))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REFRESH_TOKEN_REVOKED"));
        assertThat(countLiveSessions(userId)).isEqualTo(1);

        // 회전된 새 토큰은 계속 쓸 수 있다.
        mockMvc.perform(refresh(refreshTokenOf(rotated))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("같은 토큰으로 동시에 갱신하면 한 건만 성공한다 (ACC-AUTH-006 회전)")
    void concurrentRefreshHasOneWinner() throws Exception {
        long userId = signUpAndGetId();
        String token = refreshTokenOf(mockMvc.perform(login(EMAIL, PASSWORD))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        // 회전은 탈취된 토큰의 재사용 창을 좁히는 장치다. 동시 요청 둘이 모두 통과하면
        // 그 창이 그대로 열려 있는 것이다.
        int attempts = 2;
        var ready = new java.util.concurrent.CountDownLatch(attempts);
        var go = new java.util.concurrent.CountDownLatch(1);
        var statuses = java.util.Collections.synchronizedList(new java.util.ArrayList<Integer>());
        var pool = java.util.concurrent.Executors.newFixedThreadPool(attempts);
        try {
            for (int i = 0; i < attempts; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    statuses.add(mockMvc.perform(refresh(token)).andReturn().getResponse().getStatus());
                    return null;
                });
            }
            ready.await();
            go.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(statuses).hasSize(attempts);
        assertThat(statuses.stream().filter(status -> status == 200).count()).isEqualTo(1);
        assertThat(statuses.stream().filter(status -> status == 409).count()).isEqualTo(1);
        // 새 세션은 1건만 늘어난다 — 원래 세션 1건이 폐기되고 새 세션 1건이 생긴다.
        assertThat(countLiveSessions(userId)).isEqualTo(1);
        assertThat(countRevokedSessions(userId)).isEqualTo(1);
    }

    @Test
    @DisplayName("존재하지 않는 리프레시 토큰은 404다 (AC-ACC-AUTH-006)")
    void unknownRefreshTokenIsNotFound() throws Exception {
        mockMvc.perform(refresh("rt_" + "0".repeat(32)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REFRESH_TOKEN_NOT_FOUND"));
    }

    @Test
    @DisplayName("만료된 세션의 리프레시 토큰은 409이고 새 토큰을 발급하지 않는다 (ACC-AUTH-006)")
    void expiredRefreshTokenIsConflict() throws Exception {
        long userId = signUpAndGetId();
        String token = refreshTokenOf(mockMvc.perform(login(EMAIL, PASSWORD))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        jdbcClient.sql("""
                UPDATE user_session SET expires_at = DATE_SUB(NOW(6), INTERVAL 1 SECOND)
                WHERE user_id = :id
                """).param("id", userId).update();

        mockMvc.perform(refresh(token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REFRESH_TOKEN_EXPIRED"));
        assertThat(countSessions(userId)).isEqualTo(1);
    }

    // ---- 로그아웃 -------------------------------------------------------

    @Test
    @DisplayName("로그아웃은 세션을 폐기하지만 이미 발급된 액세스 토큰은 그대로 유효하다 (AC-ACC-AUTH-007)")
    void logoutRevokesSessionButNotAccessToken() throws Exception {
        long userId = signUpAndGetId();
        String login = mockMvc.perform(login(EMAIL, PASSWORD))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String accessToken = JsonPath.read(login, "$.accessToken");
        String refreshToken = refreshTokenOf(login);

        mockMvc.perform(logout(refreshToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.loggedOut").value(true));
        assertThat(countRevokedSessions(userId)).isEqualTo(1);

        // 로그아웃은 액세스 토큰을 즉시 무효화하지 않는다(ACC-AUTH-005).
        mockMvc.perform(get("/api/orders").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk());
        // 그러나 그 세션으로 갱신은 더 이상 안 된다.
        mockMvc.perform(refresh(refreshToken)).andExpect(status().isConflict());
    }

    @Test
    @DisplayName("이미 폐기·존재하지 않는 토큰의 로그아웃도 200이고 상태 변경이 없다 (AC-ACC-AUTH-007)")
    void logoutIsNaturallyIdempotent() throws Exception {
        long userId = signUpAndGetId();
        String refreshToken = refreshTokenOf(mockMvc.perform(login(EMAIL, PASSWORD))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        mockMvc.perform(logout(refreshToken)).andExpect(status().isOk());
        String revokedAt = revokedAtOf(userId);

        mockMvc.perform(logout(refreshToken)).andExpect(status().isOk());
        mockMvc.perform(logout("rt_없는토큰")).andExpect(status().isOk());

        assertThat(revokedAtOf(userId)).isEqualTo(revokedAt);
        assertThat(countSessions(userId)).isEqualTo(1);
    }

    // ---- 비밀번호 재설정 ------------------------------------------------

    @Test
    @DisplayName("번호 소유를 증명하면 비밀번호를 바꾸고 새 비밀번호로 로그인된다")
    void resetsPasswordAndLetsUserLogIn() throws Exception {
        String phone = "01020000010";
        signUpWith(EMAIL, PASSWORD, NICKNAME, phone);
        Ticket ticket = verifiedResetTicket(phone);

        mockMvc.perform(resetRequest(ticket, "newpassword1"))
                .andExpect(status().isOk());

        mockMvc.perform(login(EMAIL, PASSWORD)).andExpect(status().isUnauthorized());
        mockMvc.perform(login(EMAIL, "newpassword1")).andExpect(status().isOk());
    }

    /**
     * 세션 둘과 무관한 회원 하나가 필요하다. 세션이 하나뿐이면 "가장 최근 것만 폐기"도
     * 통과하고, 구경꾼이 없으면 {@code userId} 조건을 지운 구현 — 전 회원의 세션을
     * 날리는 구현 — 도 통과한다. 뒤엣것은 편의가 아니라 보안 속성이다.
     */
    @Test
    @DisplayName("재설정은 그 회원의 세션만 전부 죽인다 — 다른 회원 것은 건드리지 않는다")
    void resetRevokesEverySessionOfThatMemberOnly() throws Exception {
        String phone = "01020000011";
        long userId = signUpWith(EMAIL, PASSWORD, NICKNAME, phone);
        String refreshToken = refreshTokenOf(mockMvc.perform(login(EMAIL, PASSWORD))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        mockMvc.perform(login(EMAIL, PASSWORD)).andExpect(status().isOk());

        String bystander = "bystander" + DOMAIN;
        long bystanderId = signUpWith(bystander, PASSWORD, "구경꾼", "01020000018");
        mockMvc.perform(login(bystander, PASSWORD)).andExpect(status().isOk());
        assertThat(countLiveSessions(userId)).isEqualTo(2);
        assertThat(countLiveSessions(bystanderId)).isEqualTo(1);

        mockMvc.perform(resetRequest(verifiedResetTicket(phone), "newpassword1"))
                .andExpect(status().isOk());

        assertThat(countLiveSessions(userId)).isZero();
        assertThat(countRevokedSessions(userId)).isEqualTo(2);
        assertThat(countLiveSessions(bystanderId)).isEqualTo(1);
        mockMvc.perform(refresh(refreshToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REFRESH_TOKEN_REVOKED"));
    }

    /**
     * 웹 푸시 구독은 세션이 없어도 그 기기로 알림을 계속 보낸다. 빼앗긴 계정을 되찾았는데 공격자 브라우저에
     * 채팅·주문 알림이 계속 뜨면 되찾은 것이 아니다 — 세션 일괄 폐기와 같은 이유로 함께 지운다.
     */
    @Test
    @DisplayName("재설정은 그 회원의 웹 푸시 구독도 전부 지운다 — 다른 회원 것은 건드리지 않는다")
    void resetDeletesEveryPushSubscriptionOfThatMemberOnly() throws Exception {
        String phone = "01020000019";
        long userId = signUpWith(EMAIL, PASSWORD, NICKNAME, phone);
        long bystanderId = signUpWith("bystander2" + DOMAIN, PASSWORD, "구경꾼2", "01020000017");
        insertPushSubscription(userId, "https://fcm.googleapis.com/fcm/send/victim-a", "install-a");
        insertPushSubscription(userId, "https://fcm.googleapis.com/fcm/send/attacker", "install-b");
        insertPushSubscription(bystanderId, "https://fcm.googleapis.com/fcm/send/bystander", "install-c");

        mockMvc.perform(resetRequest(verifiedResetTicket(phone), "newpassword1"))
                .andExpect(status().isOk());

        assertThat(countPushSubscriptions(userId)).isZero();
        assertThat(countPushSubscriptions(bystanderId)).isEqualTo(1);
    }

    /**
     * 비밀번호를 아는 사람이 자기 번호로 교체를 시작해 두고 문자는 아직 보내지 않은 때다. 재설정 뒤에 그 확인이 성립하면
     * 비밀번호를 되찾는 수단인 번호가 넘어가, 주인은 다시 재설정할 수도 없다.
     */
    @Test
    @DisplayName("재설정하면 그 전에 시작한 번호 교체는 끝낼 수 없다 (ACC-AUTH-008)")
    void resetDiscardsPendingPhoneChange() throws Exception {
        String phone = "01020000031";
        String attackerPhone = "01020000032";
        long userId = signUpWith(EMAIL, PASSWORD, NICKNAME, phone);
        String stolen = accessTokenOf(login(EMAIL, PASSWORD));
        String change = mockMvc.perform(post("/api/phone-verifications")
                        .header("Authorization", "Bearer " + stolen)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber":"%s","purpose":"CHANGE","currentPassword":"%s"}"""
                                .formatted(attackerPhone, PASSWORD)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();

        mockMvc.perform(resetRequest(verifiedResetTicket(phone), "newpassword1")).andExpect(status().isOk());

        String code = JsonPath.read(change, "$.code");
        stub().deliver(attackerPhone, code);
        mockMvc.perform(check(((Number) JsonPath.read(change, "$.id")).longValue(), code)
                        .header("Authorization", "Bearer " + stolen))
                .andExpect(status().isConflict());
        assertThat(jdbcClient.sql("SELECT phone_number FROM `user` WHERE id = :id").param("id", userId)
                .query(String.class).single()).isEqualTo(phone);
    }

    /**
     * 액세스 토큰은 만료까지 폐기할 수 없다({@code ACC-AUTH-005}). 그 토큰으로 구독을 다시 등록할 수 있으면 토큰이 만료된
     * 뒤에도 주인의 채팅·주문 알림이 계속 간다.
     */
    @Test
    @DisplayName("재설정 전에 받은 토큰으로는 푸시 구독을 다시 등록할 수 없다 (ACC-AUTH-008)")
    void tokenIssuedBeforeResetCannotRegisterPush() throws Exception {
        String phone = "01020000033";
        long userId = signUpWith(EMAIL, PASSWORD, NICKNAME, phone);
        String stolen = accessTokenOf(login(EMAIL, PASSWORD));
        mockMvc.perform(resetRequest(verifiedResetTicket(phone), "newpassword1")).andExpect(status().isOk());

        mockMvc.perform(registerPush(stolen)).andExpect(status().isUnauthorized());
        assertThat(countPushSubscriptions(userId)).isZero();

        // 토큰의 발급 시각은 초 단위라 재설정과 같은 초는 거절한다. 다음 초로 넘어간 것과 같게 만든다.
        jdbcClient.sql("UPDATE `user` SET password_changed_at = password_changed_at - INTERVAL 2 SECOND WHERE id = :id")
                .param("id", userId).update();
        mockMvc.perform(registerPush(accessTokenOf(login(EMAIL, "newpassword1")))).andExpect(status().isNoContent());
        assertThat(countPushSubscriptions(userId)).isEqualTo(1);
    }

    private String accessTokenOf(org.springframework.test.web.servlet.RequestBuilder login) throws Exception {
        return JsonPath.read(mockMvc.perform(login).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.accessToken");
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder registerPush(String token) {
        return post("/api/push/subscriptions")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"endpoint":"https://web.push.apple.com/reset-test","p256dh":"cGs","auth":"YXV0aA",\
                        "installationId":"browser-installation-1"}""");
    }

    private void insertPushSubscription(long userId, String endpoint, String installationId) {
        jdbcClient.sql("""
                INSERT INTO push_subscription (user_id, installation_id, endpoint, p256dh, auth, created_at)
                VALUES (:user, :installation, :endpoint, 'p256dh', 'auth', NOW(6))
                """).param("user", userId).param("installation", installationId).param("endpoint", endpoint).update();
    }

    private int countPushSubscriptions(long userId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM push_subscription WHERE user_id = :id")
                .param("id", userId).query(Integer.class).single();
    }

    @Test
    @DisplayName("다른 계정이 같은 번호를 동시에 인증하면 가입은 409이고 번호는 한 계정에만 남는다 (ACC-PHONE-003)")
    void signupLosesToConcurrentPhoneVerification() throws Exception {
        long ticket = verifiedSignupTicket(PHONE);

        int status = statusWhileRivalVerifies(
                () -> jdbcClient.sql("""
                        INSERT INTO `user` (email, password_hash, nickname, phone_number, phone_verified_at,
                                            created_at, updated_at)
                        VALUES (:email, 'x', '먼저인증', :phone, NOW(6), NOW(6), NOW(6))
                        """).param("email", "rival" + DOMAIN).param("phone", PHONE).update(),
                () -> mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, ticket))
                        .andReturn().getResponse().getStatus());

        assertThat(status).isEqualTo(409);
        assertThat(verifiedAccountsWith(PHONE)).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 인증 건으로 두 가입이 동시에 와도 계정은 하나다 (ACC-PHONE-005)")
    void concurrentSignupsShareOneTicket() throws Exception {
        long ticket = verifiedSignupTicket(PHONE);

        java.util.List<Integer> statuses = com.getit.Contention.collide(jdbcClient,
                transactionTemplate.getTransactionManager(), "phone_verification", ticket,
                () -> mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, ticket)).andReturn().getResponse().getStatus(),
                () -> mockMvc.perform(signup("second" + DOMAIN, PASSWORD, "김둘째", ticket))
                        .andReturn().getResponse().getStatus());

        assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        assertThat(countUsers()).isEqualTo(1);
    }

    @Test
    @DisplayName("다른 가입이 같은 닉네임을 먼저 저장하는 중이면 늦은 가입은 409다 (ACC-AUTH-001)")
    void signupLosesToConcurrentNickname() throws Exception {
        long ticket = verifiedSignupTicket(PHONE);

        int status = statusWhileRivalVerifies(
                () -> jdbcClient.sql("""
                        INSERT INTO `user` (email, password_hash, nickname, created_at, updated_at)
                        VALUES (:email, 'x', :nickname, NOW(6), NOW(6))
                        """).param("email", "rival" + DOMAIN).param("nickname", NICKNAME).update(),
                () -> mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, ticket)).andReturn().getResponse().getStatus());

        assertThat(status).isEqualTo(409);
        assertThat(countUsers()).isEqualTo(1);
    }

    @Test
    @DisplayName("동시에 들어온 틀린 코드의 재설정도 티켓당 10번만 대조된다 — 확인 경로와 같은 상한이다")
    void concurrentWrongResetCodesRespectCheckCap() throws Exception {
        String phone = "01020000016";
        signUpWith(EMAIL, PASSWORD, NICKNAME, phone);
        Ticket ticket = verifiedResetTicket(phone);
        int attempts = 30;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(attempts);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<Integer>> results = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < attempts; i++) {
                Ticket guess = new Ticket(ticket.id(), "GETIT %06d".formatted(i));
                results.add(pool.submit(() -> {
                    start.await();
                    return mockMvc.perform(resetRequest(guess, "newpassword1")).andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            int forbidden = 0;
            for (java.util.concurrent.Future<Integer> result : results) {
                if (result.get(30, java.util.concurrent.TimeUnit.SECONDS) == 403) {
                    forbidden++;
                }
            }
            // 소유 확인(verifiedResetTicket)이 이미 한 칸을 썼다. 남은 9칸만 틀린 코드에 돌아간다.
            assertThat(forbidden).isEqualTo(PhoneVerificationService.MAX_CHECKS - 1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("가입한 적 없는 번호는 404다 — 소유를 증명한 사람에게만 도달하므로 열거가 아니다")
    void unknownNumberIsNotFound() throws Exception {
        mockMvc.perform(resetRequest(verifiedResetTicket("01020000012"), "newpassword1"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    @DisplayName("같은 티켓으로 두 번 재설정할 수 없다")
    void resetTicketIsSingleUse() throws Exception {
        String phone = "01020000013";
        signUpWith(EMAIL, PASSWORD, NICKNAME, phone);
        Ticket ticket = verifiedResetTicket(phone);
        mockMvc.perform(resetRequest(ticket, "newpassword1")).andExpect(status().isOk());

        mockMvc.perform(resetRequest(ticket, "anotherpass1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_CODE_DISCARDED"));
    }

    /** 코드가 맞는 경우는 {@link #resetRejectsSignupTicketWithItsOwnCode}가 본다. */
    @Test
    @DisplayName("다른 목적의 티켓은 코드까지 틀려도 403이 아니라 404다 — 목적을 코드보다 먼저 본다")
    void resetChecksPurposeBeforeCode() throws Exception {
        long id = verifiedSignupTicket("01020000015");

        mockMvc.perform(post("/api/auth/password-reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneVerificationId":%d,"code":"GETIT 000000","newPassword":"newpassword1"}"""
                                .formatted(id)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PHONE_VERIFICATION_NOT_FOUND"));
    }

    @Test
    @DisplayName("SIGNUP 티켓은 자기 코드를 맞게 내밀어도 재설정에 쓸 수 없다 — 없는 id와 같은 404다")
    void resetRejectsSignupTicketWithItsOwnCode() throws Exception {
        long id = verifiedSignupTicket("01020000019");

        mockMvc.perform(resetRequest(new Ticket(id, codeOf(id)), "newpassword1"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PHONE_VERIFICATION_NOT_FOUND"));
    }

    @Test
    @DisplayName("코드가 틀리면 403이고 확인 상한을 1 태운다")
    void wrongCodeBurnsACheck() throws Exception {
        String phone = "01020000016";
        signUpWith(EMAIL, PASSWORD, NICKNAME, phone);
        Ticket ticket = verifiedResetTicket(phone);
        long before = checkCountOf(ticket.id());

        mockMvc.perform(post("/api/auth/password-reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneVerificationId":%d,"code":"GETIT 000000","newPassword":"newpassword1"}"""
                                .formatted(ticket.id())))
                .andExpect(status().isForbidden());

        assertThat(checkCountOf(ticket.id())).isEqualTo(before + 1);
    }

    /**
     * 재설정 경로에도 추측 상한이 있다. 코드가 티켓의 소유 증표이고 이 엔드포인트는
     * 인증 없이 열려 있으므로, 상한이 없으면 추측이 무제한이다 — 상한을 지우면
     * 여기만 깨져야 한다.
     */
    @Test
    @DisplayName("확인 상한을 다 쓴 티켓은 코드가 맞아도 429이고 비밀번호는 그대로다")
    void exhaustedTicketIsRateLimited() throws Exception {
        String phone = "01020000020";
        signUpWith(EMAIL, PASSWORD, NICKNAME, phone);
        Ticket ticket = verifiedResetTicket(phone);
        jdbcClient.sql("UPDATE phone_verification SET check_count = :n WHERE id = :id")
                .param("n", PhoneVerificationService.MAX_CHECKS).param("id", ticket.id()).update();

        mockMvc.perform(resetRequest(ticket, "newpassword1"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));

        mockMvc.perform(login(EMAIL, PASSWORD)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("8자 미만 비밀번호는 422이고 아무것도 바꾸지 않는다")
    void rejectsShortPassword() throws Exception {
        String phone = "01020000017";
        signUpWith(EMAIL, PASSWORD, NICKNAME, phone);

        mockMvc.perform(resetRequest(verifiedResetTicket(phone), "short"))
                .andExpect(status().isUnprocessableEntity());

        mockMvc.perform(login(EMAIL, PASSWORD)).andExpect(status().isOk());
    }

    // ---- 로그인 시도 제한 -------------------------------------------------

    @Test
    @DisplayName("한 주소에서 같은 계정을 10번 틀리면 맞는 비밀번호도 429이고 다른 주소의 주인은 로그인된다 (AC-ACC-AUTH-009)")
    void repeatedFailuresAreBlockedPerAddress() throws Exception {
        long userId = signUpAndGetId();
        String attacker = "198.51.100.1";
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(login(EMAIL, "wrong-" + i).with(from(attacker))).andExpect(status().isUnauthorized());
        }

        mockMvc.perform(login(EMAIL, PASSWORD).with(from(attacker)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        assertThat(countLiveSessions(userId)).isZero();

        mockMvc.perform(login(EMAIL, PASSWORD).with(from("198.51.100.2"))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("없는 이메일도 똑같이 막혀 제한으로 가입 여부를 알 수 없다 (ACC-AUTH-003)")
    void unknownEmailIsBlockedTheSameWay() throws Exception {
        String attacker = "198.51.100.3";
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(login("nobody" + DOMAIN, "wrong-" + i).with(from(attacker)))
                    .andExpect(status().isUnauthorized());
        }

        mockMvc.perform(login("nobody" + DOMAIN, PASSWORD).with(from(attacker)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    /** MySQL은 이메일의 대소문자와 악센트를 구분하지 않는다. 적힌 글자로 세면 표기만 바꿔 계속 시도할 수 있다. */
    @Test
    @DisplayName("이메일 표기를 바꿔도 같은 계정의 시도로 센다 (ACC-AUTH-009)")
    void emailSpellingDoesNotResetTheCount() throws Exception {
        signUpAndGetId();
        String attacker = "198.51.100.4";
        String[] spellings = {EMAIL, EMAIL.toUpperCase(java.util.Locale.ROOT), EMAIL.replace('u', 'ú')};
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(login(spellings[i % 3], "wrong-" + i).with(from(attacker)))
                    .andExpect(status().isUnauthorized());
        }

        for (String spelling : spellings) {
            mockMvc.perform(login(spelling, PASSWORD).with(from(attacker))).andExpect(status().isTooManyRequests());
        }
    }

    @Test
    @DisplayName("로그인에 성공하면 그때까지 틀린 횟수를 지운다 (ACC-AUTH-009)")
    void successClearsFailures() throws Exception {
        signUpAndGetId();
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 9; i++) {
                mockMvc.perform(login(EMAIL, "wrong-" + i).with(from("198.51.100.5")))
                        .andExpect(status().isUnauthorized());
            }
            mockMvc.perform(login(EMAIL, PASSWORD).with(from("198.51.100.5"))).andExpect(status().isOk());
        }
    }

    @Test
    @DisplayName("한꺼번에 30번 시도해도 비밀번호를 대조하는 것은 10번뿐이다 (ACC-AUTH-009)")
    void concurrentAttemptsShareOneLimit() throws Exception {
        signUpAndGetId();
        var statuses = java.util.Collections.synchronizedList(new java.util.ArrayList<Integer>());
        var go = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(30)) {
            for (int i = 0; i < 30; i++) {
                String password = "wrong-" + i;
                pool.submit(() -> {
                    go.await();
                    return statuses.add(mockMvc.perform(login(EMAIL, password).with(from("198.51.100.6")))
                            .andReturn().getResponse().getStatus());
                });
            }
            go.countDown();
        }

        assertThat(statuses).hasSize(30);
        assertThat(statuses.stream().filter(status -> status == 401)).hasSize(10);
        assertThat(statuses.stream().filter(status -> status == 429)).hasSize(20);
    }

    @Test
    @DisplayName("막힌 회원이 비밀번호를 재설정하면 바로 로그인된다 (ACC-AUTH-009)")
    void passwordResetLiftsTheBlock() throws Exception {
        String phone = "01020000019";
        signUpWith(EMAIL, PASSWORD, NICKNAME, phone);
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(login(EMAIL, "wrong-" + i).with(from("198.51.100.7")))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(login(EMAIL, PASSWORD).with(from("198.51.100.7"))).andExpect(status().isTooManyRequests());

        mockMvc.perform(resetRequest(verifiedResetTicket(phone), "newpassword1")).andExpect(status().isOk());

        mockMvc.perform(login(EMAIL, "newpassword1").with(from("198.51.100.7"))).andExpect(status().isOk());
    }

    // ---- 도우미 ---------------------------------------------------------

    private static org.springframework.test.web.servlet.request.RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    /** 코드는 티켓의 소유 증표다 — 정상 요청은 그 티켓의 코드를 함께 싣는다. */
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder signup(
            String email, String password, String nickname, long phoneVerificationId) {
        return signup(email, password, nickname, phoneVerificationId, codeOf(phoneVerificationId));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder signup(
            String email, String password, String nickname, long phoneVerificationId, String code) {
        return post("/api/auth/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"%s","password":"%s","nickname":"%s","phoneVerificationId":%d,\
                        "code":"%s"}"""
                        .formatted(email, password, nickname, phoneVerificationId, code));
    }

    private long checkCountOf(long verificationId) {
        return jdbcClient.sql("SELECT check_count FROM phone_verification WHERE id = :id")
                .param("id", verificationId).query(Long.class).single();
    }

    private String codeOf(long verificationId) {
        return jdbcClient.sql("SELECT code FROM phone_verification WHERE id = :id")
                .param("id", verificationId).query(String.class).single();
    }

    /** SIGNUP 인증 건을 발급하고 코드를 스텁에 넣어 둔다. 소유 확인은 아직 하지 않는다. */
    private long issueSignupTicket(String phone) throws Exception {
        String body = mockMvc.perform(post("/api/phone-verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber":"%s","purpose":"SIGNUP"}""".formatted(phone)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        stub().deliver(phone, JsonPath.read(body, "$.code"));
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder check(
            long id, String code) {
        return post("/api/phone-verifications/" + id + "/check")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"%s\"}".formatted(code));
    }

    /** 가입에 쓸 인증 건을 만들고 소유 확인까지 마친 뒤 그 id를 돌려준다. */
    private long verifiedSignupTicket(String phone) throws Exception {
        long id = issueSignupTicket(phone);
        mockMvc.perform(check(id, codeOf(id)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true));
        return id;
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder login(
            String email, String password) {
        return post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder refresh(
            String refreshToken) {
        return post("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"%s\"}".formatted(refreshToken));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder logout(
            String refreshToken) {
        return post("/api/auth/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"%s\"}".formatted(refreshToken));
    }

    private long signUpAndGetId() throws Exception {
        String body = mockMvc.perform(signup(EMAIL, PASSWORD, NICKNAME, verifiedSignupTicket(PHONE)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private static String refreshTokenOf(String responseBody) {
        return JsonPath.read(responseBody, "$.refreshToken");
    }

    /** 응답의 KST 표현이 지금부터 몇 시간 뒤인지. 분 단위 오차는 버린다. */
    private static long hoursUntil(String isoOffsetDateTime) {
        Duration until = Duration.between(
                OffsetDateTime.now(), OffsetDateTime.parse(isoOffsetDateTime));
        return until.plusMinutes(1).toHours();
    }

    /** 이 테스트가 만든 회원만 센다. */
    private long countUsers() {
        return jdbcClient.sql("SELECT COUNT(*) FROM `user` WHERE email LIKE :domain")
                .param("domain", "%" + DOMAIN).query(Long.class).single();
    }

    private long countSessions(long userId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM user_session WHERE user_id = :id")
                .param("id", userId).query(Long.class).single();
    }

    private long countLiveSessions(long userId) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM user_session WHERE user_id = :id AND revoked_at IS NULL")
                .param("id", userId).query(Long.class).single();
    }

    private long countRevokedSessions(long userId) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM user_session WHERE user_id = :id AND revoked_at IS NOT NULL")
                .param("id", userId).query(Long.class).single();
    }

    /** 가입 한 건. 그 번호로 SIGNUP 인증을 마치고 회원을 만든다. 돌려주는 것은 회원 id다. */
    private long signUpWith(String email, String password, String nickname, String phone)
            throws Exception {
        String body = mockMvc.perform(signup(email, password, nickname, verifiedSignupTicket(phone)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    @Test
    @DisplayName("옛 비밀번호로 들어온 로그인은 재설정과 겹쳐도 세션을 남기지 않는다 (AC-ACC-AUTH-008)")
    void loginRacingPasswordResetLeavesNoSession() throws Exception {
        long userId = signUpAndGetId();

        // 재설정이 회원 행을 바꾸고 세션을 모두 폐기했지만 아직 커밋하지 않았다. 이때 들어온 로그인은 옛
        // 해시와 대조해 통과하므로, 커밋 뒤에 다시 보지 않으면 폐기를 피한 세션이 하나 생긴다.
        int status = statusWhileRivalVerifies(
                () -> {
                    jdbcClient.sql("UPDATE `user` SET password_hash = :hash WHERE id = :id")
                            .param("hash", passwordEncoder.encode("changed-2026")).param("id", userId).update();
                    jdbcClient.sql("UPDATE user_session SET revoked_at = NOW(6) WHERE user_id = :id")
                            .param("id", userId).update();
                },
                () -> mockMvc.perform(login(EMAIL, PASSWORD)).andReturn().getResponse().getStatus());

        assertThat(status).isEqualTo(401);
        assertThat(countLiveSessions(userId)).isZero();
    }

    @Test
    @DisplayName("72자 안이어도 UTF-8로 72바이트를 넘는 비밀번호는 422다 (ACC-AUTH-001)")
    void passwordOverBcryptByteLimitIsRejected() throws Exception {
        // 한글은 3바이트다. BCrypt는 72바이트까지만 받으므로 25자(75바이트)가 500으로 터지면 안 된다.
        String tooLong = "가".repeat(25);
        String longest = "가".repeat(24);

        mockMvc.perform(signup(EMAIL, tooLong, NICKNAME, verifiedSignupTicket(PHONE)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("password"));
        assertThat(countUsers()).isZero();

        signUpWith(EMAIL, longest, NICKNAME, PHONE);
        mockMvc.perform(login(EMAIL, longest)).andExpect(status().isOk());

        mockMvc.perform(resetRequest(verifiedResetTicket(PHONE), tooLong))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"));
    }

    /** 재설정 요청은 id와 코드를 함께 싣는다 — 코드가 티켓의 소유 증표다. */
    private record Ticket(long id, String code) { }

    /** PASSWORD_RESET 목적의 인증 건을 만들고 소유 확인까지 마친다. */
    private Ticket verifiedResetTicket(String phone) throws Exception {
        String body = mockMvc.perform(post("/api/phone-verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber":"%s","purpose":"PASSWORD_RESET"}""".formatted(phone)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(body, "$.id")).longValue();
        String code = JsonPath.read(body, "$.code");
        stub().deliver(phone, code);
        mockMvc.perform(check(id, code))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true));
        return new Ticket(id, code);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder resetRequest(
            Ticket ticket, String newPassword) {
        return post("/api/auth/password-reset")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"phoneVerificationId":%d,"code":"%s","newPassword":"%s"}"""
                        .formatted(ticket.id(), ticket.code(), newPassword));
    }

    private String revokedAtOf(long userId) {
        return jdbcClient.sql("SELECT revoked_at FROM user_session WHERE user_id = :id")
                .param("id", userId).query(String.class).single();
    }

    /**
     * 다른 계정이 같은 번호를 인증하고 <b>아직 커밋하지 않은 동안</b> 요청을 보낸다. 일반 조회로는 그 행이 보이지
     * 않으므로 앞의 중복 검사는 지나가고, 유니크 인덱스에서 기다리다 커밋된 뒤 거절돼야 한다.
     */
    private int statusWhileRivalVerifies(Runnable rivalVerifies, Callable<Integer> request) throws Exception {
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Integer> status = transactionTemplate.execute(tx -> {
                rivalVerifies.run();
                Future<Integer> sent = pool.submit(request);
                await().atMost(Duration.ofSeconds(10)).until(() -> sent.isDone() || waitingOnUser() > 0);
                return sent;
            });
            return status.get(20, TimeUnit.SECONDS);
        }
    }

    private int waitingOnUser() {
        return jdbcClient.sql("""
                        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'user'
                        """)
                .query(Integer.class).single();
    }

    private long verifiedAccountsWith(String phone) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM `user` WHERE phone_number = :p AND phone_verified_at IS NOT NULL")
                .param("p", phone).query(Long.class).single();
    }
}
