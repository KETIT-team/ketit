package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.account.dto.IssueChannel;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 휴대전화 인증 두 엔드포인트의 계약. 정본은 docs/api/account-api.md §3이다.
 *
 * <p>제공자는 스텁이다 — 무료 플랜의 호출 예산이 유한하고 테스트가 외부 가용성에 묶이면
 * 안 된다. {@code getit.octomo.api-key}가 비어 있어 {@code OctomoConfig}는 꺼져 있고,
 * 컨텍스트에 남는 {@link OctomoClient}는 이 스텁 하나뿐이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, StubOctomoConfig.class})
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class PhoneVerificationApiTest {

    /**
     * 이 테스트만 쓰는 번호 대역.
     *
     * <p>발급 속도 제한이 <b>번호</b> 기준 3분 3건이고 {@code ACC-PHONE-003}이 인증된 번호를
     * 계정 하나에 묶으므로, 다른 클래스가 남긴 행이 있으면 429나 409로 간헐 실패한다.
     * {@code AuthApiTest}가 이메일 도메인으로 하는 것을 여기서는 번호 접두사로 한다 —
     * {@code DELETE FROM phone_verification}으로 통째로 지우지 않는다.
     */
    private static final String PHONE_PREFIX = "0101000";
    private static final String PHONE = PHONE_PREFIX + "0001";
    private static final String OTHER_PHONE = PHONE_PREFIX + "0002";

    /** 회원도 이 클래스만 쓰는 도메인으로 골라 넣고 골라 지운다({@code AuthApiTest}와 같은 방식). */
    private static final String DOMAIN = "@phonemo.test";
    private static final long OWNER = 7101L;
    private static final long OTHER = 7102L;
    private static final String PASSWORD = "phone-owner-pw1";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private OctomoClient octomoClient;
    @Autowired
    private PhoneVerificationRepository verificationRepository;
    @Autowired
    private JdbcClient jdbcClient;
    @Autowired
    private JwtTokenService tokenService;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private TransactionTemplate transactionTemplate;

    private String ownerToken;
    private String otherToken;

    private StubOctomoClient stub() {
        return (StubOctomoClient) octomoClient;
    }

    /**
     * 자기 대역·자기 도메인만 지운다. 테스트마다 지우는 이유는 발급 속도 제한이 3분 창의
     * 행 수를 세기 때문이다 — 남겨 두면 네 번째 테스트부터 429가 된다.
     */
    @AfterEach
    void clean() {
        jdbcClient.sql("DELETE FROM phone_verification WHERE phone_number LIKE :prefix")
                .param("prefix", PHONE_PREFIX + "%").update();
        jdbcClient.sql("DELETE FROM `user` WHERE email LIKE :domain")
                .param("domain", "%" + DOMAIN).update();
    }

    /** {@code @BeforeEach} 여럿의 실행 순서는 보장되지 않으므로 정리·시드·스텁을 한 곳에 둔다. */
    @BeforeEach
    void setUp() {
        clean();
        stub().reset();
        insertUser(OWNER, "owner" + DOMAIN);
        insertUser(OTHER, "other" + DOMAIN);
        ownerToken = tokenService.issueAccessToken(OWNER, Role.USER);
        otherToken = tokenService.issueAccessToken(OTHER, Role.USER);
    }

    private void insertUser(long id, String email) {
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, :hash, :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", email).param("hash", passwordEncoder.encode(PASSWORD))
                .param("nickname", "인증" + id).update();
    }

    /** 그 회원이 그 번호를 인증한 상태로 만든다. */
    private void markVerified(long userId, String phoneNumber) {
        jdbcClient.sql("""
                UPDATE `user` SET phone_number = :p, phone_verified_at = NOW(6) WHERE id = :id
                """).param("p", phoneNumber).param("id", userId).update();
    }

    private String phoneNumberOf(long userId) {
        return jdbcClient.sql("SELECT phone_number FROM `user` WHERE id = :id")
                .param("id", userId).query(String.class).optional().orElse(null);
    }

    private LocalDateTime phoneVerifiedAtOf(long userId) {
        return jdbcClient.sql("SELECT phone_verified_at FROM `user` WHERE id = :id")
                .param("id", userId).query(LocalDateTime.class).optional().orElse(null);
    }

    private String issue(String phone, VerificationPurpose purpose, IssueChannel channel)
            throws Exception {
        return issue(null, phone, purpose, channel);
    }

    private String issue(String token, String phone, VerificationPurpose purpose,
            IssueChannel channel) throws Exception {
        return mockMvc.perform(issueRequest(token, phone, purpose, channel))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
    }

    /** CHANGE는 현재 비밀번호를 함께 보낸다(ACC-PHONE-006). 다른 목적에는 싣지 않는다. */
    private MockHttpServletRequestBuilder issueRequest(String token, String phone,
            VerificationPurpose purpose, IssueChannel channel) {
        return issueRequest(token, phone, purpose, channel,
                purpose == VerificationPurpose.CHANGE ? PASSWORD : null);
    }

    private MockHttpServletRequestBuilder issueRequest(String token, String phone,
            VerificationPurpose purpose, IssueChannel channel, String currentPassword) {
        String channelField = channel == null ? "" : ",\"channel\":\"%s\"".formatted(channel.name());
        String passwordField = currentPassword == null ? "" : ",\"currentPassword\":\"%s\"".formatted(currentPassword);
        MockHttpServletRequestBuilder builder = post("/api/phone-verifications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"phoneNumber":"%s","purpose":"%s"%s%s}"""
                        .formatted(phone, purpose.name(), channelField, passwordField));
        return token == null ? builder : builder.header("Authorization", "Bearer " + token);
    }

    /** 확인 요청. 코드가 티켓의 소유 증표이므로 본문에 실어 보낸다(account-api.md §3). */
    private MockHttpServletRequestBuilder checkRequest(String token, long id, String code) {
        MockHttpServletRequestBuilder builder =
                post("/api/phone-verifications/" + id + "/check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"%s\"}".formatted(code));
        return token == null ? builder : builder.header("Authorization", "Bearer " + token);
    }

    private static String codeOf(String body) {
        return JsonPath.read(body, "$.code");
    }

    private static long idOf(String body) {
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    @Test
    @DisplayName("발급은 토큰 없이도 되고 응답에 코드와 sms: URI가 들어 있다")
    void issuesWithoutToken() throws Exception {
        String body = issue(PHONE, VerificationPurpose.SIGNUP, IssueChannel.MOBILE);

        assertThat(body).contains("\"sendTo\":\"1666-3538\"");
        String code = JsonPath.read(body, "$.code");
        assertThat(code).startsWith("GETIT ").hasSize(12);

        // 공백은 %20이어야 한다. +로 나가면 사용자가 "GETIT+482913"을 보내고 OCTOMO는
        // 완전 일치로 대조하므로 기본 경로가 영원히 성립하지 않는다(설계 §2.2·§5.1).
        assertThat((String) JsonPath.read(body, "$.smsUri"))
                .isEqualTo("sms:1666-3538?body=" + code.replace(" ", "%20"));
        assertThat(body).contains("\"qrCode\":null");
    }

    @Test
    @DisplayName("PC 채널에만 QR을 발급한다 — QR도 호출 예산을 쓴다")
    void issuesQrOnlyForPc() throws Exception {
        String body = issue(PHONE, VerificationPurpose.SIGNUP, IssueChannel.PC);

        assertThat((String) JsonPath.read(body, "$.qrCode"))
                .startsWith("data:image/png;base64,");
    }

    @Test
    @DisplayName("문자가 도착하기 전 확인은 오류가 아니라 verified=false다")
    void checkBeforeDeliveryIsNotAnError() throws Exception {
        String body = issue(PHONE, VerificationPurpose.SIGNUP, null);
        long id = ((Number) JsonPath.read(body, "$.id")).longValue();

        mockMvc.perform(checkRequest(null, id, codeOf(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(false));
    }

    @Test
    @DisplayName("문자가 도착하면 확인이 성립한다")
    void checkSucceedsAfterDelivery() throws Exception {
        String body = issue(PHONE, VerificationPurpose.SIGNUP, null);
        long id = ((Number) JsonPath.read(body, "$.id")).longValue();
        stub().deliver(PHONE, codeOf(body));

        mockMvc.perform(checkRequest(null, id, codeOf(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true));

        assertThat(verificationRepository.findById(id).orElseThrow().isVerified()).isTrue();
    }

    @Test
    @DisplayName("이미 성립한 건을 다시 확인해도 제공자를 부르지 않는다")
    void reCheckDoesNotCallProvider() throws Exception {
        String body = issue(PHONE, VerificationPurpose.SIGNUP, null);
        long id = ((Number) JsonPath.read(body, "$.id")).longValue();
        stub().deliver(PHONE, codeOf(body));

        mockMvc.perform(checkRequest(null, id, codeOf(body)))
                .andExpect(status().isOk());
        int callsAfterFirst = stub().existsCalls();

        mockMvc.perform(checkRequest(null, id, codeOf(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true));

        assertThat(stub().existsCalls()).isEqualTo(callsAfterFirst);
    }

    @Test
    @DisplayName("확인 상한을 넘기면 429다 — 제공자 호출 예산을 서버가 지킨다")
    void checkIsCapped() throws Exception {
        String body = issue(PHONE, VerificationPurpose.SIGNUP, null);
        long id = ((Number) JsonPath.read(body, "$.id")).longValue();

        for (int i = 0; i < PhoneVerificationService.MAX_CHECKS; i++) {
            mockMvc.perform(checkRequest(null, id, codeOf(body)))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(checkRequest(null, id, codeOf(body)))
                .andExpect(status().isTooManyRequests());

        assertThat(stub().existsCalls()).isEqualTo(PhoneVerificationService.MAX_CHECKS);
    }

    @Test
    @DisplayName("같은 번호로 3분에 4번째 발급은 429다")
    void issueIsRateLimitedPerPhoneNumber() throws Exception {
        issue(PHONE, VerificationPurpose.SIGNUP, null);
        issue(PHONE, VerificationPurpose.SIGNUP, null);
        issue(PHONE, VerificationPurpose.SIGNUP, null);

        mockMvc.perform(post("/api/phone-verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber":"%s","purpose":"SIGNUP"}""".formatted(PHONE)))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    @DisplayName("발급을 한꺼번에 보내도 3분에 3건까지만 나간다 (ACC-PHONE-002)")
    void simultaneousIssuesAreRateLimited() throws Exception {
        int requests = 10;
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(requests)) {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Integer>> sent = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                sent.add(pool.submit(() -> {
                    go.await();
                    return mockMvc.perform(issueRequest(null, PHONE, VerificationPurpose.SIGNUP, null))
                            .andReturn().getResponse().getStatus();
                }));
            }
            go.countDown();
            for (Future<Integer> request : sent) {
                statuses.add(request.get(20, TimeUnit.SECONDS));
            }
        }

        assertThat(statuses.stream().filter(status -> status == 201)).hasSize(3);
        assertThat(statuses.stream().filter(status -> status == 429)).hasSize(requests - 3);
    }

    @Test
    @DisplayName("새 발급은 같은 번호·같은 목적의 이전 건을 밀어낸다")
    void newIssueSupersedesPrevious() throws Exception {
        String first = issue(PHONE, VerificationPurpose.SIGNUP, null);
        long firstId = ((Number) JsonPath.read(first, "$.id")).longValue();
        String second = issue(PHONE, VerificationPurpose.SIGNUP, null);
        stub().deliver(PHONE, codeOf(first));

        mockMvc.perform(checkRequest(null, firstId, codeOf(first)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_CODE_DISCARDED"));

        assertThat(((Number) JsonPath.read(second, "$.id")).longValue()).isNotEqualTo(firstId);
    }

    @Test
    @DisplayName("010으로 시작하지 않는 번호는 422다 — 제공자가 그 형식만 받는다")
    void rejectsNonMobileNumber() throws Exception {
        mockMvc.perform(post("/api/phone-verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber":"0212345678","purpose":"SIGNUP"}"""))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("purpose가 없으면 422다")
    void rejectsMissingPurpose() throws Exception {
        mockMvc.perform(post("/api/phone-verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber":"%s"}""".formatted(PHONE)))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    @DisplayName("PASSWORD_RESET 발급은 계정 존재 여부를 흘리지 않는다")
    void passwordResetIssueDoesNotLeakAccountExistence() throws Exception {
        // 그 번호로 인증을 마친 계정이 실제로 있다. SIGNUP이면 409지만 PASSWORD_RESET은 아니다.
        markVerified(OTHER, PHONE);

        String taken = issue(PHONE, VerificationPurpose.PASSWORD_RESET, null);
        String free = issue(OTHER_PHONE, VerificationPurpose.PASSWORD_RESET, null);

        // 두 응답의 모양이 같아야 한다 — 다르면 그 차이가 곧 계정 존재 신호다.
        assertThat((String) JsonPath.read(taken, "$.code")).startsWith("GETIT ").hasSize(12);
        assertThat((String) JsonPath.read(taken, "$.sendTo"))
                .isEqualTo(JsonPath.read(free, "$.sendTo"));
        assertThat(taken).contains("\"qrCode\":null");
        assertThat(JsonPath.<Object>read(taken, "$.qrCode"))
                .isEqualTo(JsonPath.<Object>read(free, "$.qrCode"));
    }

    /**
     * 상한은 티켓당 추측 10회다(ACC-PHONE-002). 읽고-더해-쓰기를 잠금 없이 하면 동시에 들어온 시도들이 같은
     * check_count를 읽어 증가가 사라지고, 상한이 세는 수보다 더 많은 코드가 대조된다.
     */
    @Test
    @DisplayName("동시에 들어온 틀린 코드도 티켓당 10번만 대조되고 check_count가 그 수와 같다")
    void concurrentWrongCodesRespectCheckCap() throws Exception {
        long id = idOf(issue(PHONE, VerificationPurpose.SIGNUP, null));
        int attempts = 30;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(attempts);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<Integer>> results = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < attempts; i++) {
                String guess = "GETIT %06d".formatted(i);
                results.add(pool.submit(() -> {
                    start.await();
                    return mockMvc.perform(checkRequest(null, id, guess)).andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            int forbidden = 0;
            for (java.util.concurrent.Future<Integer> result : results) {
                int status = result.get(30, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(status).isIn(403, 429);
                if (status == 403) {
                    forbidden++;
                }
            }
            assertThat(forbidden).isEqualTo(PhoneVerificationService.MAX_CHECKS);
            assertThat(verificationRepository.findById(id).orElseThrow().getCheckCount())
                    .isEqualTo(PhoneVerificationService.MAX_CHECKS);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("CHANGE 발급은 토큰이 없으면 401이다")
    void changeRequiresToken() throws Exception {
        mockMvc.perform(post("/api/phone-verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber":"%s","purpose":"CHANGE"}""".formatted(PHONE)))
                .andExpect(status().isUnauthorized());
    }
    // ---- CHANGE — 회원 행을 쓰는 유일한 경로 ---------------------------------

    /**
     * 번호는 비밀번호를 되찾는 유일한 수단이다(ACC-AUTH-008). 액세스 토큰만으로 번호를 바꿀 수 있으면
     * 훔친 토큰(만료까지 24시간, ACC-AUTH-005)이 번호 교체 → 재설정을 거쳐 영구 탈취가 된다.
     */
    @Test
    @DisplayName("CHANGE 발급은 현재 비밀번호가 없거나 틀리면 422이고 인증 건을 만들지 않는다")
    void changeRequiresCurrentPassword() throws Exception {
        mockMvc.perform(issueRequest(ownerToken, PHONE, VerificationPurpose.CHANGE, null, null))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='currentPassword' && @.code=='CURRENT_PASSWORD_REQUIRED')]").exists());
        mockMvc.perform(issueRequest(ownerToken, PHONE, VerificationPurpose.CHANGE, null, "not-my-password"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='currentPassword' && @.code=='CURRENT_PASSWORD_MISMATCH')]").exists());

        assertThat(verificationRepository.findAll().stream()
                .filter(v -> v.getPhoneNumber().equals(PHONE))).isEmpty();
    }

    @Test
    @DisplayName("CHANGE의 비밀번호 대조는 로그인과 같은 시도 상한을 쓴다 — 토큰으로 비밀번호를 무한정 맞혀 보지 못한다")
    void changePasswordGuessesShareLoginLimit() throws Exception {
        RequestPostProcessor attacker = request -> {
            request.setRemoteAddr("203.0.113.77");
            return request;
        };
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(issueRequest(ownerToken, PHONE, VerificationPurpose.CHANGE, null, "guess-" + i).with(attacker))
                    .andExpect(status().isUnprocessableEntity());
        }
        mockMvc.perform(issueRequest(ownerToken, PHONE, VerificationPurpose.CHANGE, null, PASSWORD).with(attacker))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    @DisplayName("CHANGE 확인은 본인만 할 수 있다 — 남의 건이면 403이다")
    void changeCheckRejectsAnotherUser() throws Exception {
        String body = issue(otherToken, OTHER_PHONE, VerificationPurpose.CHANGE, null);
        stub().deliver(OTHER_PHONE, JsonPath.read(body, "$.code"));

        mockMvc.perform(checkRequest(ownerToken, idOf(body), codeOf(body)))
                .andExpect(status().isForbidden());

        // 남의 예산도 태우지 못한다.
        assertThat(stub().existsCalls()).isZero();
        assertThat(phoneNumberOf(OTHER)).isNull();
    }

    @Test
    @DisplayName("CHANGE가 성립하면 회원의 번호와 인증 시각이 바뀌고 건이 소진된다")
    void changeWritesUserOnSuccess() throws Exception {
        String body = issue(ownerToken, PHONE, VerificationPurpose.CHANGE, null);
        long id = idOf(body);
        stub().deliver(PHONE, JsonPath.read(body, "$.code"));

        mockMvc.perform(checkRequest(ownerToken, id, codeOf(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true));

        assertThat(phoneNumberOf(OWNER)).isEqualTo(PHONE);
        assertThat(phoneVerifiedAtOf(OWNER)).isNotNull();
        assertThat(verificationRepository.findById(id).orElseThrow().isConsumed()).isTrue();
    }

    @Test
    @DisplayName("발급과 확인 사이에 다른 계정이 그 번호를 인증했으면 409이고 회원을 쓰지 않는다")
    void changeConflictsWhenNumberTakenMeanwhile() throws Exception {
        String body = issue(ownerToken, PHONE, VerificationPurpose.CHANGE, null);
        long id = idOf(body);
        stub().deliver(PHONE, JsonPath.read(body, "$.code"));
        markVerified(OTHER, PHONE);

        mockMvc.perform(checkRequest(ownerToken, id, codeOf(body)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_NUMBER_TAKEN"));

        assertThat(phoneNumberOf(OWNER)).isNull();
        assertThat(phoneVerifiedAtOf(OWNER)).isNull();
        assertThat(verificationRepository.findById(id).orElseThrow().isVerified()).isFalse();
    }

    @Test
    @DisplayName("다른 계정이 같은 번호를 동시에 인증하면 교체는 409이고 번호는 한 계정에만 남는다 (ACC-PHONE-003)")
    void changeLosesToConcurrentPhoneVerification() throws Exception {
        String body = issue(ownerToken, PHONE, VerificationPurpose.CHANGE, null);
        long id = idOf(body);
        stub().deliver(PHONE, JsonPath.read(body, "$.code"));

        int status = statusWhileRivalVerifies(
                () -> markVerified(OTHER, PHONE),
                () -> mockMvc.perform(checkRequest(ownerToken, id, codeOf(body)))
                        .andReturn().getResponse().getStatus());

        assertThat(status).isEqualTo(409);
        assertThat(verifiedAccountsWith(PHONE)).isEqualTo(1);
        assertThat(phoneNumberOf(OWNER)).isNull();
        assertThat(verificationRepository.findById(id).orElseThrow().isVerified()).isFalse();
    }

    // ---- 나머지 오류 경로 ------------------------------------------------

    @Test
    @DisplayName("이미 인증된 번호로 SIGNUP 발급은 409다 (ACC-PHONE-003)")
    void signupRejectsAlreadyVerifiedNumber() throws Exception {
        markVerified(OTHER, PHONE);

        mockMvc.perform(issueRequest(null, PHONE, VerificationPurpose.SIGNUP, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_NUMBER_TAKEN"));
    }

    @Test
    @DisplayName("만료된 건의 확인은 409다")
    void checkOnExpiredIsConflict() throws Exception {
        String body = issue(PHONE, VerificationPurpose.SIGNUP, null);
        long id = idOf(body);
        jdbcClient.sql("UPDATE phone_verification SET expires_at = :t WHERE id = :id")
                .param("t", Instant.now().minusSeconds(60)).param("id", id).update();

        mockMvc.perform(checkRequest(null, id, codeOf(body)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_CODE_EXPIRED"));

        assertThat(stub().existsCalls()).isZero();
    }

    @Test
    @DisplayName("없는 인증 건의 확인은 404다")
    void checkOnUnknownIdIsNotFound() throws Exception {
        mockMvc.perform(checkRequest(null, 99_999_999L, "GETIT 000000"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PHONE_VERIFICATION_NOT_FOUND"));
    }

    @Test
    @DisplayName("코드가 틀리면 403이고 조회 1회를 태운다 — id만으로는 남의 티켓을 못 쓴다")
    void wrongCodeIsForbiddenAndBurnsACheck() throws Exception {
        String body = issue(PHONE, VerificationPurpose.SIGNUP, null);
        long id = idOf(body);
        stub().deliver(PHONE, codeOf(body));

        mockMvc.perform(checkRequest(null, id, "GETIT 000000"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 익은 티켓이어도 코드를 모르면 성립 여부조차 알 수 없고, 시도는 예산을 쓴다.
        assertThat(verificationRepository.findById(id).orElseThrow().getCheckCount()).isEqualTo(1);
        assertThat(stub().existsCalls()).isZero();
    }

    @Test
    @DisplayName("틀린 코드 10회면 상한이 소진돼 맞는 코드도 429다 — 추측은 100만분의 10이다")
    void wrongCodesExhaustTheCap() throws Exception {
        String body = issue(PHONE, VerificationPurpose.SIGNUP, null);
        long id = idOf(body);
        stub().deliver(PHONE, codeOf(body));

        for (int i = 0; i < PhoneVerificationService.MAX_CHECKS; i++) {
            mockMvc.perform(checkRequest(null, id, "GETIT %06d".formatted(i)))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(checkRequest(null, id, codeOf(body)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));

        assertThat(stub().existsCalls()).isZero();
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
