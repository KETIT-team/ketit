package com.getit.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.error.ApiException;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.ProviderOutcome;
import com.getit.listing.SellerEligibilityReader;
import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 결제수단 계약. 정본은 docs/api/trade-api.md §2와 {@code AP-REG-008}이다.
 *
 * <p>확인하려는 것 셋. <b>같은 멱등키 재전송이 두 번째 빌링키를 발급하지 않는 것</b>,
 * <b>등록 실패가 행을 지우지 않고 REVOKED로 남기는 것</b>, 그리고 <b>PAYMENT_PENDING
 * 에이전트가 있으면 해지가 미뤄지는 것</b>이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, PaymentMethodApiTest.FakeGatewayConfig.class})
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class PaymentMethodApiTest {

    private static final String DOMAIN = "@billing.test";
    private static final long OWNER = 4001L;
    private static final long OTHER = 4002L;
    private static final long PERFORMANCE = 4101L;
    private static final long SESSION = 4201L;
    private static final String CARD = """
            "cardNumber":"1005760000008096","cardExpirationYear":"99",
            "cardExpirationMonth":"07","cardPassword":"12","customerIdentityNumber":"960101"
            """.replace("\n", "");

    /** 제공자를 가로챈다. 호출 횟수와 결과를 테스트가 정한다. */
    @TestConfiguration
    static class FakeGatewayConfig {

        static final AtomicInteger ISSUE_CALLS = new AtomicInteger();
        static final AtomicInteger DELETE_CALLS = new AtomicInteger();
        static final AtomicReference<ProviderOutcome> OUTCOME =
                new AtomicReference<>(ProviderOutcome.SUCCEEDED);
        static final AtomicReference<String> LAST_IDEMPOTENCY_KEY = new AtomicReference<>();
        /** 발급 호출이 나가 있는 동안 한 번 일어날 일. */
        static final AtomicReference<Runnable> DURING_ISSUE = new AtomicReference<>(() -> { });
        /** 제공자가 돌려주는 발급사 코드. 해외 카드사를 흉내 내려면 테스트가 바꾼다. */
        static final AtomicReference<String> ISSUER_CODE = new AtomicReference<>("41");

        @Bean
        @Primary
        BillingKeyGateway fakeBillingKeyGateway() {
            return new BillingKeyGateway() {
                @Override

                public IssuedBillingKey issue(String key, String customerKey, CardCredentials card) {
                    ISSUE_CALLS.incrementAndGet();
                    DURING_ISSUE.getAndSet(() -> { }).run();
                    LAST_IDEMPOTENCY_KEY.set(key);
                    ProviderOutcome outcome = OUTCOME.get();
                    if (outcome != ProviderOutcome.SUCCEEDED) {
                        return IssuedBillingKey.of(outcome);
                    }
                    // 발급사와 카드 종류도 제공자가 준다. 요청 본문에는 없는 값이다.
                    return new IssuedBillingKey(outcome,
                            "billing-" + ISSUE_CALLS.get(), "100576******8096",
                            ISSUER_CODE.get(), "신용");
                }

                @Override
                public ProviderOutcome delete(String key, String billingKey) {
                    DELETE_CALLS.incrementAndGet();
                    return ProviderOutcome.SUCCEEDED;
                }
            };
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    @Autowired
    private PaymentMethodRepository paymentMethodRepository;

    @Autowired
    private PaymentMethodService paymentMethodService;

    @Autowired
    private SellerEligibilityReader sellerEligibility;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private String ownerToken;
    private String otherToken;

    @BeforeEach
    @AfterEach
    void clean() {
        FakeGatewayConfig.ISSUE_CALLS.set(0);
        FakeGatewayConfig.DELETE_CALLS.set(0);
        FakeGatewayConfig.OUTCOME.set(ProviderOutcome.SUCCEEDED);
        FakeGatewayConfig.ISSUER_CODE.set("41");
        FakeGatewayConfig.DURING_ISSUE.set(() -> { });
    }

    @BeforeEach
    void setUp() {
        insertUser(OWNER, "owner" + DOMAIN, "카드주인");
        insertUser(OTHER, "other" + DOMAIN, "제삼자");
        ownerToken = tokenService.issueAccessToken(OWNER, Role.USER);
        otherToken = tokenService.issueAccessToken(OTHER, Role.USER);
        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-BILLING', '결제수단 테스트 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 3 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();
    }

    // ---- 등록 -----------------------------------------------------------

    @Test
    @DisplayName("등록은 빌링키를 발급받아 쓸 수 있는 상태로 만든다 (AC-AP-REG-008)")
    void register() throws Exception {
        String body = mockMvc.perform(register("key-1"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.issuerCode").value("41"))
                .andExpect(jsonPath("$.cardType").value("신용"))
                .andExpect(jsonPath("$.maskedNumber").value("100576******8096"))
                .andExpect(jsonPath("$.alias").value("신한 자동결제"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.revocation").value("NONE"))
                .andExpect(jsonPath("$.version").value(0))
                // 비노출 필드가 응답에 없다.
                .andExpect(jsonPath("$.billingKey").doesNotExist())
                .andExpect(jsonPath("$.providerIdempotencyKey").doesNotExist())
                .andExpect(jsonPath("$.revocationRequestedAt").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("1005760000008096");
        long id = idOf(body);
        assertThat(billingKeyOf(id)).isNotNull();
        assertThat(providerKeyOf(id)).isEqualTo(FakeGatewayConfig.LAST_IDEMPOTENCY_KEY.get());
        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(1);
    }

    @Test
    @DisplayName("같은 멱등키 재전송은 두 번째 빌링키를 발급하지 않는다 (§1.5)")
    void resendWithSameKeyIssuesOnce() throws Exception {
        String first = mockMvc.perform(register("key-same"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String second = mockMvc.perform(register("key-same"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();

        // 재생된 본문은 저장된 응답을 다시 직렬화한 것이라 공백이 다를 수 있다. 값으로 비교한다.
        assertThat(idOf(second)).isEqualTo(idOf(first));
        assertThat(JsonPath.<String>read(second, "$.status")).isEqualTo("ACTIVE");
        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(1);
        assertThat(countMethods(OWNER)).isEqualTo(1);
    }

    @Test
    @DisplayName("카드사는 요청으로 받지 않는다 — 보내면 400이고 결제수단을 만들지 않는다")
    void issuerCodeIsNotAccepted() throws Exception {
        mockMvc.perform(post("/api/payment-methods/automatic")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "key-issuer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{" + CARD + ",\"issuerCode\":\"KB\",\"alias\":\"신한 자동결제\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));

        assertThat(countMethods(OWNER)).isZero();
        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(0);
    }

    @Test
    @DisplayName("멱등키가 없으면 400이고 결제수단을 만들지 않는다 (§1.5)")
    void idempotencyKeyIsRequired() throws Exception {
        mockMvc.perform(post("/api/payment-methods/automatic")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));

        assertThat(countMethods(OWNER)).isZero();
        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(0);
    }

    @Test
    @DisplayName("제공자가 거절하면 422이고 행은 REVOKED로 남는다 — 지우지 않는다 (ERD §3.5)")
    void providerRejectionKeepsAuditTrail() throws Exception {
        FakeGatewayConfig.OUTCOME.set(ProviderOutcome.FAILED);

        mockMvc.perform(register("key-fail"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CARD_NOT_REGISTRABLE"));

        assertThat(countMethods(OWNER)).isEqualTo(1);
        assertThat(statusOf(onlyMethodId(OWNER))).isEqualTo("REVOKED");
        assertThat(billingKeyOf(onlyMethodId(OWNER))).isNull();
    }

    @Test
    @DisplayName("결과 판별 불가는 503이고 행은 ACTIVE·billing_key NULL로 남아 선택할 수 없다 (§1.7)")
    void unknownOutcomeLeavesUnusableRow() throws Exception {
        FakeGatewayConfig.OUTCOME.set(ProviderOutcome.UNKNOWN);

        mockMvc.perform(register("key-unknown"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PROVIDER_RESULT_UNKNOWN"));

        long id = onlyMethodId(OWNER);
        assertThat(statusOf(id)).isEqualTo("ACTIVE");
        assertThat(billingKeyOf(id)).isNull();
    }

    @Test
    @DisplayName("카드번호 형식 위반은 CARD_NUMBER_INVALID이고 제공자를 부르지 않는다 (§2)")
    void malformedCardNumber() throws Exception {
        mockMvc.perform(post("/api/payment-methods/automatic")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "key-bad-card")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cardNumber":"1234","cardExpirationYear":"99",
                                 "cardExpirationMonth":"07","cardPassword":"12",
                                 "customerIdentityNumber":"960101","alias":"신한"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CARD_NUMBER_INVALID"));

        assertThat(countMethods(OWNER)).isZero();
        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(0);
    }

    @Test
    @DisplayName("체크섬이 맞지 않는 16자리도 CARD_NUMBER_INVALID다 (§2)")
    void cardNumberFailingChecksum() throws Exception {
        // 형식만 보면 통과하는 번호다. 토스 테스트 상점은 이런 번호로도 빌링키를 내주고
        // 사용자는 결제 시점에 처음 실패를 만난다 — 그래서 등록에서 막는다.
        mockMvc.perform(post("/api/payment-methods/automatic")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "key-checksum")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cardNumber":"1005760000008098","cardExpirationYear":"99",
                                 "cardExpirationMonth":"07","cardPassword":"12",
                                 "customerIdentityNumber":"960101","alias":"신한"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CARD_NUMBER_INVALID"));

        assertThat(countMethods(OWNER)).isZero();
        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(0);
    }

    @Test
    @DisplayName("13월 같은 유효기간은 VALIDATION_FAILED이고 제공자를 부르지 않는다 (§2)")
    void malformedExpirationMonth() throws Exception {
        mockMvc.perform(post("/api/payment-methods/automatic")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "key-bad-month")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cardNumber":"1005760000008096","cardExpirationYear":"99",
                                 "cardExpirationMonth":"13","cardPassword":"12",
                                 "customerIdentityNumber":"960101","alias":"신한"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        assertThat(countMethods(OWNER)).isZero();
        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(0);
    }

    @Test
    @DisplayName("카드 교체도 등록과 같은 형식 제약을 받는다 (§2 PATCH)")
    void replacementRejectsMalformedCard() throws Exception {
        long id = idOf(mockMvc.perform(register("key-replace-bad"))
                .andReturn().getResponse().getContentAsString());
        int issued = FakeGatewayConfig.ISSUE_CALLS.get();

        mockMvc.perform(patchMethod(id, "key-replace-bad-patch", """
                        {"version":0,"cardNumber":"1005760000008096",\
                        "cardExpirationYear":"99","cardExpirationMonth":"13",\
                        "cardPassword":"12","customerIdentityNumber":"960101"}"""))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(issued);
    }

    @Test
    @DisplayName("지난 유효기간은 CARD_EXPIRED이고 제공자를 부르지 않는다 (§2)")
    void expiredCard() throws Exception {
        mockMvc.perform(post("/api/payment-methods/automatic")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "key-expired")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cardNumber":"1005760000008096","cardExpirationYear":"20",
                                 "cardExpirationMonth":"01","cardPassword":"12",
                                 "customerIdentityNumber":"960101","alias":"신한"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CARD_EXPIRED"));

        assertThat(countMethods(OWNER)).isZero();
        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(0);
    }

    @Test
    @DisplayName("국내 승인이 안 되는 해외 카드는 빌링키가 나와도 등록을 거절한다 (§2)")
    void foreignIssuerIsRejected() throws Exception {
        // 토스는 해외 카드에도 빌링키를 내주지만 승인은 NOT_SUPPORTED_CARD_TYPE으로 거절된다.
        FakeGatewayConfig.ISSUER_CODE.set("4V");

        mockMvc.perform(register("key-foreign"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CARD_NOT_REGISTRABLE"));

        // 흔적은 REVOKED로 남고, 쓸 수 없는 빌링키는 제공자에서 지운다.
        assertThat(statusOf(onlyMethodId(OWNER))).isEqualTo("REVOKED");
        assertThat(FakeGatewayConfig.DELETE_CALLS).hasValue(1);
    }

    @Test
    @DisplayName("해외 카드로의 교체는 쓰던 카드를 그대로 두고 거절한다 (§2 PATCH)")
    void foreignIssuerReplacementKeepsCurrentCard() throws Exception {
        long id = idOf(mockMvc.perform(register("key-keep"))
                .andReturn().getResponse().getContentAsString());
        FakeGatewayConfig.ISSUER_CODE.set("4M");

        mockMvc.perform(patchMethod(id, "key-keep-swap", "{\"version\":0," + CARD + "}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CARD_NOT_REGISTRABLE"));

        assertThat(statusOf(id)).isEqualTo("ACTIVE");
        assertThat(billingKeyOf(id)).isEqualTo("billing-1");
    }

    // ---- 목록 -----------------------------------------------------------

    @Test
    @DisplayName("목록은 본인 것만, 최신순으로, status로 걸러 돌려준다 (§2)")
    void listIsOwnerScopedAndFilterable() throws Exception {
        long first = idOf(mockMvc.perform(register("key-a")).andReturn().getResponse().getContentAsString());
        long second = idOf(mockMvc.perform(register("key-b")).andReturn().getResponse().getContentAsString());
        jdbcClient.sql("UPDATE payment_method SET status = 'REVOKED' WHERE id = :id")
                .param("id", first).update();
        mockMvc.perform(post("/api/payment-methods/automatic")
                        .header("Authorization", "Bearer " + otherToken)
                        .header("Idempotency-Key", "key-c")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody()))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/payment-methods").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(second));
        mockMvc.perform(get("/api/payment-methods?status=ACTIVE")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(second));
        mockMvc.perform(get("/api/payment-methods?status=NOPE")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isUnprocessableEntity());
    }

    // ---- 수정 -----------------------------------------------------------

    @Test
    @DisplayName("별칭만 바꾸면 제공자 호출 없이 version이 오른다 (§2 PATCH)")
    void aliasOnlyUpdate() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());

        mockMvc.perform(patchMethod(id, "key-patch", "{\"version\":0,\"alias\":\"신한 자동구매용\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alias").value("신한 자동구매용"))
                .andExpect(jsonPath("$.version").value(1));

        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(1);
    }

    @Test
    @DisplayName("version 불일치는 409, 바꿀 것이 없으면 422다 (§1.4·§2)")
    void updatePreconditions() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());

        mockMvc.perform(patchMethod(id, "key-p1", "{\"version\":9,\"alias\":\"바뀐이름\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        mockMvc.perform(patchMethod(id, "key-p2", "{\"version\":0}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(patchMethod(id, "key-p3", "{\"alias\":\"바뀐이름\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERSION_REQUIRED"));
    }

    @Test
    @DisplayName("진행 중인 결제가 있으면 카드 교체가 409다 (AP-PAY-002)")
    void cardReplacementBlockedByInProgressPayment() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        insertRequestedPayment(id);

        mockMvc.perform(patchMethod(id, "key-swap",
                        "{\"version\":0," + CARD + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_IN_PROGRESS"));

        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(1);
    }

    @Test
    @DisplayName("카드 교체는 새 빌링키를 발급받고 id는 그대로다 (§2 PATCH)")
    void cardReplacementIssuesNewBillingKey() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        String before = billingKeyOf(id);

        mockMvc.perform(patchMethod(id, "key-swap", "{\"version\":0," + CARD + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.version").value(1));

        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(2);
        assertThat(billingKeyOf(id)).isNotNull().isNotEqualTo(before);
    }

    @Test
    @DisplayName("카드 교체가 거절돼도 쓰던 결제수단은 그대로 남는다 (ERD §5.7)")
    void declinedReplacementLeavesTheWorkingCardAlone() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        String before = billingKeyOf(id);
        String maskedBefore = maskedOf(id);

        // 새 카드번호 오타 등으로 발급이 거절된다.
        FakeGatewayConfig.OUTCOME.set(ProviderOutcome.FAILED);
        mockMvc.perform(patchMethod(id, "key-swap-declined", "{\"version\":0," + CARD + "}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("CARD_NOT_REGISTRABLE"));

        // 교체만 일어나지 않아야 한다. REVOKED는 나가는 전이가 없어 되돌릴 수 없다.
        assertThat(statusOf(id)).isEqualTo("ACTIVE");
        assertThat(billingKeyOf(id)).isEqualTo(before);
        assertThat(maskedOf(id)).isEqualTo(maskedBefore);

        // 실제로 계속 쓸 수 있어야 한다 — 상태만 ACTIVE인 껍데기가 아니다.
        FakeGatewayConfig.OUTCOME.set(ProviderOutcome.SUCCEEDED);
        mockMvc.perform(patchMethod(id, "key-swap-retry", "{\"version\":1," + CARD + "}"))
                .andExpect(status().isOk());
        assertThat(billingKeyOf(id)).isNotNull().isNotEqualTo(before);
    }

    @Test
    @DisplayName("카드 교체 결과를 모를 때도 쓰던 빌링키를 지우지 않는다")
    void unknownReplacementKeepsTheBillingKey() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        String before = billingKeyOf(id);

        FakeGatewayConfig.OUTCOME.set(ProviderOutcome.UNKNOWN);
        mockMvc.perform(patchMethod(id, "key-swap-unknown", "{\"version\":0," + CARD + "}"))
                .andExpect(status().isServiceUnavailable());

        // 결과를 모르는 동안 쓰던 카드가 죽어 있으면 그 사이 자동구매가 전부 멈춘다.
        assertThat(statusOf(id)).isEqualTo("ACTIVE");
        assertThat(billingKeyOf(id)).isEqualTo(before);
    }

    // ---- 해지 -----------------------------------------------------------

    @Test
    @DisplayName("해지는 ACTIVE 에이전트를 즉시 종료하고 REVOKED를 먼저 커밋한다 (AC-AP-REG-008)")
    void revokeTerminatesActiveAgents() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        long agentId = insertAgent(id, "ACTIVE");

        mockMvc.perform(delete("/api/payment-methods/" + id + "?version=0")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "key-revoke"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"))
                .andExpect(jsonPath("$.revocation").value("COMPLETED"))
                .andExpect(jsonPath("$.terminatedAgentIds[0]").value(agentId))
                .andExpect(jsonPath("$.deferredAgentIds").isEmpty());

        assertThat(statusOf(id)).isEqualTo("REVOKED");
        assertThat(agentStatusOf(agentId)).isEqualTo("PAYMENT_METHOD_INVALID");
        assertThat(FakeGatewayConfig.DELETE_CALLS).hasValue(1);
    }

    @Test
    @DisplayName("PAYMENT_PENDING 에이전트가 있으면 해지를 미루고 빌링키를 지우지 않는다 (AC-AP-REG-008)")
    void revokeIsDeferredByPendingAgent() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        long active = insertAgent(id, "ACTIVE");
        long pending = insertAgent(id, "PAYMENT_PENDING");

        mockMvc.perform(delete("/api/payment-methods/" + id + "?version=0")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "key-revoke"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.revocation").value("DEFERRED"))
                .andExpect(jsonPath("$.terminatedAgentIds[0]").value(active))
                .andExpect(jsonPath("$.deferredAgentIds[0]").value(pending));

        assertThat(statusOf(id)).isEqualTo("ACTIVE");
        assertThat(agentStatusOf(pending)).isEqualTo("PAYMENT_PENDING");
        assertThat(billingKeyOf(id)).isNotNull();
        // 지연 해지에서는 제공자 삭제를 부르지 않는다.
        assertThat(FakeGatewayConfig.DELETE_CALLS).hasValue(0);
    }

    @Test
    @DisplayName("미뤄 둔 해지는 진행 중이던 결제가 끝나면 마무리된다 (AC-AP-REG-008)")
    void deferredRevocationIsFinishedAfterPaymentSettles() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        long pending = insertAgent(id, "PAYMENT_PENDING");
        mockMvc.perform(revoke(id, 0, "key-revoke")).andExpect(jsonPath("$.revocation").value("DEFERRED"));
        // 테스트에서는 스케줄러 빈이 뜨지 않는다. 주기만 빼고 같은 것을 직접 부른다.
        var revocationFinisher = new DeferredRevocationScheduler(paymentMethodRepository, paymentMethodService);

        // 결제가 아직 진행 중이면 그대로 둔다.
        revocationFinisher.finishDeferred();
        assertThat(statusOf(id)).isEqualTo("ACTIVE");
        assertThat(FakeGatewayConfig.DELETE_CALLS).hasValue(0);

        jdbcClient.sql("UPDATE agent SET status = 'DONE' WHERE id = :id").param("id", pending).update();
        revocationFinisher.finishDeferred();
        revocationFinisher.finishDeferred();

        assertThat(statusOf(id)).isEqualTo("REVOKED");
        assertThat(FakeGatewayConfig.DELETE_CALLS).hasValue(1);
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM notification WHERE user_id = :id AND type = 'PAYMENT_METHOD_REVOKED'")
                .param("id", OWNER).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("교체하는 사이 해지된 카드에는 새 빌링키를 적지 않고 제공자에서 지운다")
    void replacementOfACardRevokedMeanwhileIsRejected() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        FakeGatewayConfig.DURING_ISSUE.set(() -> jdbcClient
                .sql("UPDATE payment_method SET status = 'REVOKED' WHERE id = :id").param("id", id).update());

        mockMvc.perform(patchMethod(id, "key-replace", """
                        {"version":0,"cardNumber":"1005760000008096","cardExpirationYear":"99","cardExpirationMonth":"12",
                         "cardPassword":"12","customerIdentityNumber":"900101"}
                        """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_REVOKED"));

        assertThat(jdbcClient.sql("SELECT billing_key FROM payment_method WHERE id = :id").param("id", id)
                .query(String.class).single()).isEqualTo("billing-1");
        assertThat(FakeGatewayConfig.DELETE_CALLS).hasValue(1);
    }

    @Test
    @DisplayName("남의 카드는 바꿀 수 없다 — 403이고 발급도 부르지 않는다 (ACC-AUTH-004)")
    void cannotReplaceOthersCard() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());

        for (String body : List.of("{\"version\":0," + CARD + "}", "{\"version\":0,\"alias\":\"내 것\"}")) {
            mockMvc.perform(patch("/api/payment-methods/" + id)
                            .header("Authorization", "Bearer " + otherToken)
                            .header("Idempotency-Key", "key-other-" + body.length())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isForbidden());
        }
        assertThat(FakeGatewayConfig.ISSUE_CALLS).hasValue(1);
        assertThat(billingKeyOf(id)).isEqualTo("billing-1");
    }

    @Test
    @DisplayName("교체하다 서버가 꺼지면 쓰던 카드가 그대로 남는다")
    void crashDuringReplacementKeepsTheOldCard() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        FakeGatewayConfig.DURING_ISSUE.set(() -> { throw new Error("서버가 꺼졌다"); });

        mockMvc.perform(patchMethod(id, "key-crash", "{\"version\":0," + CARD + "}"))
                .andExpect(status().isInternalServerError());

        assertThat(billingKeyOf(id)).isEqualTo("billing-1");
        assertThat(statusOf(id)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("교체 카드를 발급받는 사이 결제가 시작되면 쓰던 카드를 그대로 둔다 (AP-PAY-002)")
    void replacementDoesNotSwapTheKeyUnderAStartedPayment() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        // 자동구매가 옛 빌링키로 승인을 보냈다. 키가 바뀌면 응답을 잃은 승인을 다른 카드로 다시 보내게 된다.
        FakeGatewayConfig.DURING_ISSUE.set(() -> insertRequestedPayment(id));

        mockMvc.perform(patchMethod(id, "key-swap", "{\"version\":0," + CARD + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_IN_PROGRESS"));

        assertThat(billingKeyOf(id)).isEqualTo("billing-1");
        assertThat(FakeGatewayConfig.DELETE_CALLS).as("쓰지 않을 새 빌링키는 제공자에서 지운다").hasValue(1);
    }

    @Test
    @DisplayName("카드 두 장을 동시에 해지해도 판매 중이면 한 장은 남는다 (ESCROW-PT-001)")
    void concurrentRevocationsLeaveOneCardWhileSelling() throws Exception {
        long first = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        long second = idOf(mockMvc.perform(register("key-2")).andReturn().getResponse().getContentAsString());
        insertListing("AVAILABLE");

        List<CompletableFuture<Integer>> racers = new TransactionTemplate(transactionManager).execute(tx -> {
            // 둘 다 카드 앞에서 기다리게 한 뒤 함께 푼다.
            jdbcClient.sql("SELECT id FROM payment_method WHERE id IN (:ids) FOR UPDATE")
                    .param("ids", List.of(first, second)).query(Long.class).list();
            var started = List.of(send(revoke(first, 0, "key-r1")), send(revoke(second, 0, "key-r2")));
            await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnCard() == 2);
            return started;
        });

        assertThat(List.of(racers.get(0).get(20, TimeUnit.SECONDS), racers.get(1).get(20, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(200, 409);
    }

    @Test
    @DisplayName("카드를 해지하는 사이 매물을 올리면 둘 중 하나만 된다 (ESCROW-PT-001)")
    void listingEligibilityWaitsForRevocation() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());

        CompletableFuture<Boolean> eligible = new TransactionTemplate(transactionManager).execute(tx -> {
            jdbcClient.sql("SELECT id FROM payment_method WHERE id = :id FOR UPDATE")
                    .param("id", id).query(Long.class).single();
            jdbcClient.sql("UPDATE payment_method SET status = 'REVOKED' WHERE id = :id").param("id", id).update();
            var started = CompletableFuture.supplyAsync(() -> {
                try {
                    sellerEligibility.requireActivePaymentMethod(OWNER);
                    return true;
                } catch (ApiException e) {
                    return false;
                }
            });
            await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnCard() == 1);
            return started;
        });

        assertThat(eligible.get(20, TimeUnit.SECONDS)).isFalse();
    }

    private CompletableFuture<Integer> send(MockHttpServletRequestBuilder request) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return mockMvc.perform(request).andReturn().getResponse().getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private int waitingOnCard() {
        return jdbcClient.sql("""
                        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'payment_method'
                        """).query(Integer.class).single();
    }

    @ParameterizedTest
    @ValueSource(strings = {"AVAILABLE", "RESERVED", "PAYMENT_PENDING"})
    @DisplayName("팔고 있는 매물이 있으면 마지막 카드를 해지할 수 없다 — 취소 페널티를 청구할 카드다 (ESCROW-PT-001)")
    void lastCardIsKeptWhileSelling(String listingStatus) throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        insertListing(listingStatus);

        mockMvc.perform(revoke(id, 0, "key-revoke"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_REQUIRED_FOR_SALE"));
        assertThat(statusOf(id)).isEqualTo("ACTIVE");

        // 다른 카드가 있으면 그 카드로 청구할 수 있다.
        mockMvc.perform(register("key-2")).andExpect(status().isCreated());
        mockMvc.perform(revoke(id, 0, "key-revoke-2")).andExpect(status().isOk());
    }

    @ParameterizedTest
    @CsvSource({"PAID,409", "TICKET_SENT,409", "DISPUTED,409", "CONFIRMED,200", "REFUNDED,200"})
    @DisplayName("끝나지 않은 판매 주문이 있으면 마지막 카드를 해지할 수 없고, 끝났으면 할 수 있다 (ESCROW-PT-001)")
    void lastCardIsKeptUntilSoldOrdersEnd(String orderStatus, int expected) throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        insertOrder(insertListing("SOLD"), orderStatus);

        mockMvc.perform(revoke(id, 0, "key-revoke")).andExpect(status().is(expected));
    }

    @ParameterizedTest
    @CsvSource({"REQUESTED,409", "UNKNOWN,409", "SUCCEEDED,200", "FAILED,200"})
    @DisplayName("아직 청구하지 못한 페널티가 있으면 마지막 카드를 해지할 수 없다 (ESCROW-PT-002)")
    void lastCardIsKeptUntilPenaltyIsCharged(String penaltyStatus, int expected) throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        long orderId = insertOrder(insertListing("SOLD"), "CANCELLED");
        jdbcClient.sql("""
                INSERT INTO cancellation_penalty (order_id, seller_id, amount, status, created_at, updated_at)
                VALUES (:order, :seller, 10000, :status, NOW(6), NOW(6))
                """).param("order", orderId).param("seller", OWNER).param("status", penaltyStatus).update();

        mockMvc.perform(revoke(id, 0, "key-revoke")).andExpect(status().is(expected));
    }

    @Test
    @DisplayName("지연 중에는 수정도 재해지도 409다 (§2)")
    void deferredMethodIsFrozen() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());
        insertAgent(id, "PAYMENT_PENDING");
        mockMvc.perform(delete("/api/payment-methods/" + id + "?version=0")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "key-revoke"))
                .andExpect(status().isOk());

        mockMvc.perform(patchMethod(id, "key-after", "{\"version\":1,\"alias\":\"바뀐이름\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_REVOCATION_PENDING"));
        mockMvc.perform(delete("/api/payment-methods/" + id + "?version=1")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "key-revoke-2"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_REVOCATION_PENDING"));
    }

    @Test
    @DisplayName("version 누락은 400, 타인 소유는 403, 없는 결제수단은 404다 (§1.4·§1.11)")
    void revokePreconditions() throws Exception {
        long id = idOf(mockMvc.perform(register("key-1")).andReturn().getResponse().getContentAsString());

        mockMvc.perform(delete("/api/payment-methods/" + id)
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "key-r1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERSION_REQUIRED"));
        mockMvc.perform(delete("/api/payment-methods/" + id + "?version=0")
                        .header("Authorization", "Bearer " + otherToken)
                        .header("Idempotency-Key", "key-r2"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/payment-methods/999999?version=0")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("Idempotency-Key", "key-r3"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_NOT_FOUND"));

        assertThat(statusOf(id)).isEqualTo("ACTIVE");
    }

    // ---- 도우미 ---------------------------------------------------------

    private static String registerBody() {
        return "{" + CARD + ",\"alias\":\"신한 자동결제\"}";
    }

    private MockHttpServletRequestBuilder register(String idempotencyKey) {
        return post("/api/payment-methods/automatic")
                .header("Authorization", "Bearer " + ownerToken)
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(registerBody());
    }

    private MockHttpServletRequestBuilder revoke(long id, int version, String key) {
        return delete("/api/payment-methods/" + id + "?version=" + version)
                .header("Authorization", "Bearer " + ownerToken)
                .header("Idempotency-Key", key);
    }

    /** 카드 주인이 판매자인 매물. */
    private long insertListing(String status) {
        jdbcClient.sql("""
                INSERT INTO listing
                    (seller_id, session_id, type, quantity, seat_type, seat_grade, floor, zone, row_no, seat_numbers,
                     seller_attested_adjacent, delivery, price, face_value, status, created_at, updated_at)
                VALUES (:seller, :session, 'FIXED', 1, 'RESERVED', 'VIP', 1, 'A', '12', '[5]',
                        TRUE, '["PIN"]', 100000, 100000, :status, NOW(6), NOW(6))
                """).param("seller", OWNER).param("session", SESSION).param("status", status).update();
        return jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    private long insertOrder(long listingId, String status) {
        jdbcClient.sql("""
                INSERT INTO payment
                    (listing_id, buyer_id, unit_price, quantity, shipping_fee, total_amount,
                     provider_order_id, status, created_at, updated_at)
                VALUES (:listing, :buyer, 100000, 1, 0, 100000, CONCAT('billing-test-', UUID()), 'SUCCEEDED', NOW(6), NOW(6))
                """).param("listing", listingId).param("buyer", OTHER).update();
        jdbcClient.sql("""
                INSERT INTO `order`
                    (payment_id, listing_id, buyer_id, price, quantity, shipping_fee,
                     total_amount, delivery_method, status, created_at, updated_at)
                VALUES ((SELECT MAX(id) FROM payment), :listing, :buyer, 100000, 1, 0, 100000,
                        'PIN', :status, NOW(6), NOW(6))
                """).param("listing", listingId).param("buyer", OTHER).param("status", status).update();
        return jdbcClient.sql("SELECT MAX(id) FROM `order`").query(Long.class).single();
    }

    private MockHttpServletRequestBuilder patchMethod(long id, String key, String body) {
        return patch("/api/payment-methods/" + id)
                .header("Authorization", "Bearer " + ownerToken)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private static long idOf(String body) {
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, '$2a$10$notusedinthistest', :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", email).param("nickname", nickname).update();
    }

    private long insertAgent(long paymentMethodId, String status) {
        jdbcClient.sql("""
                INSERT INTO agent (user_id, payment_method_id, performance_id, max_unit_price,
                                   quantity, expires_at, status, created_at, updated_at)
                VALUES (:user, :method, :performance, 120000, 2,
                        DATE_ADD(NOW(6), INTERVAL 3 DAY), :status, NOW(6), NOW(6))
                """)
                .param("user", OWNER).param("method", paymentMethodId)
                .param("performance", PERFORMANCE).param("status", status).update();
        return jdbcClient.sql("SELECT MAX(id) FROM agent").query(Long.class).single();
    }

    /** 진행 중인 결제 1건. {@code payment}는 매물을 FK로 참조하므로 매물부터 만든다. */
    private void insertRequestedPayment(long paymentMethodId) {
        jdbcClient.sql("""
                INSERT INTO listing
                    (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                     zone, row_no, seat_numbers, seller_attested_adjacent, delivery,
                     price, face_value, status, created_at, updated_at)
                VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                        'A', '12', '[5,7]', TRUE, '["SHIPPING"]',
                        105000, 105000, 'PAYMENT_PENDING', NOW(6), NOW(6))
                """).param("seller", OTHER).param("session", SESSION).update();
        long listingId = jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
        jdbcClient.sql("""
                INSERT INTO payment (listing_id, buyer_id, payment_method_id, unit_price, quantity,
                                     shipping_fee, total_amount, provider_order_id, status,
                                     created_at, updated_at)
                VALUES (:listing, :buyer, :method, 105000, 2, 3000, 213000,
                        CONCAT('billing-', UUID()), 'REQUESTED', NOW(6), NOW(6))
                """).param("listing", listingId).param("buyer", OWNER)
                .param("method", paymentMethodId).update();
    }

    private long countMethods(long userId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM payment_method WHERE user_id = :id")
                .param("id", userId).query(Long.class).single();
    }

    private long onlyMethodId(long userId) {
        return jdbcClient.sql("SELECT MAX(id) FROM payment_method WHERE user_id = :id")
                .param("id", userId).query(Long.class).single();
    }

    private String statusOf(long id) {
        return jdbcClient.sql("SELECT status FROM payment_method WHERE id = :id")
                .param("id", id).query(String.class).single();
    }

    private String maskedOf(long id) {
        return jdbcClient.sql("SELECT masked_number FROM payment_method WHERE id = :id")
                .param("id", id).query(String.class).single();
    }

    private String billingKeyOf(long id) {
        return jdbcClient.sql("SELECT billing_key FROM payment_method WHERE id = :id")
                .param("id", id).query(String.class).optional().orElse(null);
    }

    private String providerKeyOf(long id) {
        return jdbcClient.sql("SELECT provider_idempotency_key FROM payment_method WHERE id = :id")
                .param("id", id).query(String.class).optional().orElse(null);
    }

    private String agentStatusOf(long id) {
        return jdbcClient.sql("SELECT status FROM agent WHERE id = :id")
                .param("id", id).query(String.class).single();
    }
}
