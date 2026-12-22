package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.AccountAuthGateway;
import com.getit.contract.AccountAuthGateway.AccountHolder;
import com.getit.contract.AccountAuthGateway.AuthFailure;
import com.getit.contract.AccountAuthGateway.CheckResult;
import com.getit.contract.ProviderOutcome;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 연결계좌 1원 인증 계약. 정본은 docs/api/trade-api.md §2(두 POST)와 account-api.md §8(GET),
 * 규범 문장은 {@code ACC-BANK-001~004}다.
 *
 * <p>요점은 <b>교체의 원자성</b>이다({@code ACC-BANK-004}). 새 계좌가 검증을 통과하는 순간에만
 * 기존 인증이 대체되고, 그 전에는 어떤 실패에도 기존 계좌가 그대로 유효하다 — 인증 계좌가
 * 0건이 되는 순간이 생기면 그때 진행 중인 정산이 이체할 곳을 잃는다.
 *
 * <p>제공자는 {@link AccountAuthGateway} 하나로 막는다. SSAFY 금융망 실호출은
 * {@code S15P21B105-22}가 소유하며 이 테스트는 그 경계 안쪽만 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class LinkedAccountApiTest {

    private static final String DOMAIN = "@bank.test";
    private static final long SELLER = 7101L;
    private static final long OTHER = 7102L;
    private static final String ACCOUNT_A = "0016174648358792";
    private static final String ACCOUNT_B = "0882014413000001";
    private static final String USER_KEY = "b1f0c0de-0000-4000-8000-000000000001";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    @MockitoBean
    private AccountAuthGateway gateway;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private String sellerToken;
    private String otherToken;

    @BeforeEach
    @AfterEach
    void clean() {
        // parent_operation_id가 자기 테이블을 참조하므로 자식(ACCOUNT_AUTH_CHECK)부터 지운다.
        for (boolean children : new boolean[] {true, false}) {
            jdbcClient.sql("""
                    DELETE FROM financial_operation
                    WHERE owner_type = 'LINKED_ACCOUNT'
                      AND (parent_operation_id IS NOT NULL) = :children
                      AND owner_id IN (
                        SELECT id FROM linked_account WHERE user_id IN (
                            SELECT id FROM `user` WHERE email LIKE :domain))
                    """).param("children", children).param("domain", "%" + DOMAIN).update();
        }
        jdbcClient.sql("""
                DELETE FROM linked_account
                WHERE user_id IN (SELECT id FROM `user` WHERE email LIKE :domain)
                """).param("domain", "%" + DOMAIN).update();
        jdbcClient.sql("""
                DELETE FROM notification
                WHERE user_id IN (SELECT id FROM `user` WHERE email LIKE :domain)
                """).param("domain", "%" + DOMAIN).update();
        jdbcClient.sql("""
                DELETE FROM idempotency_record
                WHERE owner_user_id IN (SELECT id FROM `user` WHERE email LIKE :domain)
                """).param("domain", "%" + DOMAIN).update();
        jdbcClient.sql("DELETE FROM `user` WHERE email LIKE :domain")
                .param("domain", "%" + DOMAIN).update();
    }

    @BeforeEach
    void setUp() {
        insertUser(SELLER, "seller" + DOMAIN);
        insertUser(OTHER, "other" + DOMAIN);
        sellerToken = tokenService.issueAccessToken(SELLER, Role.USER);
        otherToken = tokenService.issueAccessToken(OTHER, Role.USER);

        when(gateway.ensureUserKey(anyString())).thenReturn(USER_KEY);
        when(gateway.lookupHolder(anyString(), anyString()))
                .thenReturn(Optional.of(new AccountHolder("001", "배용호")));
        when(gateway.openAuth(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(ProviderOutcome.SUCCEEDED);
    }

    @Test
    @DisplayName("연결은 verified_at NULL로 커밋하고 예금주는 금융망 응답값을 쓴다 (AC-ACC-BANK-002)")
    void linkStoresProviderHolderName() throws Exception {
        String body = link(ACCOUNT_A, "내가적은이름")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.verified").value(false))
                .andExpect(jsonPath("$.verifiedAt").doesNotExist())
                .andExpect(jsonPath("$.holderName").value("배용호"))
                .andExpect(jsonPath("$.maskedAccountNo").value("001617******8792"))
                .andExpect(jsonPath("$.purpose[0]").value("SETTLEMENT"))
                .andReturn().getResponse().getContentAsString();

        long id = ((Number) JsonPath.read(body, "$.id")).longValue();
        assertThat(verifiedAtOf(id)).isNull();
        // 사용자 키는 최초 연결 시점에 발급받아 보관한다(ACC-BANK-002).
        assertThat(ssafyUserKeyOf(SELLER)).isEqualTo(USER_KEY);
        // 호출이 끝난 뒤 마커는 결과를 담는다. 순서 자체는 markerStateSeenByProvider가 증언한다.
        assertThat(operationStatus(id, "ACCOUNT_AUTH_OPEN")).isEqualTo("SUCCEEDED");
        verify(gateway, times(1)).openAuth(eq(USER_KEY), anyString(), eq(ACCOUNT_A), anyString());
    }

    @Test
    @DisplayName("1원 송금이 나가는 순간 마커는 이미 STARTED로 커밋돼 있다 (§1.7 (2))")
    void markerStateSeenByProvider() throws Exception {
        // 응답을 잃어도 "보냈다"를 증언할 행이 먼저 있어야 한다. 이 순서가 뒤집히면
        // 재시작 후 재송금을 막을 근거가 사라진다. 제공자가 보는 시점의 DB를 그대로 읽는다.
        java.util.concurrent.atomic.AtomicReference<String> seen = new java.util.concurrent.atomic.AtomicReference<>();
        when(gateway.openAuth(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    seen.set(jdbcClient.sql("""
                                    SELECT status FROM financial_operation
                                    WHERE operation_type = 'ACCOUNT_AUTH_OPEN'
                                      AND institution_tx_id = :txId
                                    """)
                            .param("txId", invocation.getArgument(1, String.class))
                            .query(String.class).single());
                    return ProviderOutcome.SUCCEEDED;
                });

        link(ACCOUNT_A, "배용호").andExpect(status().isCreated());

        assertThat(seen.get()).isEqualTo("STARTED");
    }

    @Test
    @DisplayName("계좌번호 원문·authText·authCode는 어떤 응답에도 없다 (§1.8)")
    void secretsNeverLeave() throws Exception {
        String created = link(ACCOUNT_A, "배용호").andReturn().getResponse().getContentAsString();
        String listed = mockMvc.perform(get("/api/linked-accounts")
                        .header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(created).doesNotContain(ACCOUNT_A).doesNotContain("authText").doesNotContain("authCode");
        assertThat(listed).doesNotContain(ACCOUNT_A).doesNotContain(USER_KEY);
    }

    @Test
    @DisplayName("검증에 성공해야만 verified_at이 기록된다 (AC-ACC-BANK-002)")
    void verifyRecordsVerifiedAt() throws Exception {
        long id = linkedId(ACCOUNT_A);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), eq("7412")))
                .thenReturn(CheckResult.succeeded());

        submitCode(id, "7412")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true))
                .andExpect(jsonPath("$.verifiedAt").exists());

        assertThat(verifiedAtOf(id)).isNotNull();
        assertThat(operationStatus(id, "ACCOUNT_AUTH_CHECK")).isEqualTo("SUCCEEDED");
        // 알림은 확정 트랜잭션 안에서 저장한다(trade-api.md §2 부수효과 3).
        assertThat(notificationCountOf(SELLER, "LINKED_ACCOUNT_VERIFIED")).isEqualTo(1);
    }

    @Test
    @DisplayName("코드 불일치는 422이고 계좌는 인증되지 않는다 (A1088)")
    void mismatchLeavesAccountUnverified() throws Exception {
        long id = linkedId(ACCOUNT_A);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.failed(AuthFailure.MISMATCH));

        submitCode(id, "0000")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("AUTH_CODE_MISMATCH"));

        assertThat(verifiedAtOf(id)).isNull();
    }

    @Test
    @DisplayName("만료는 409, 발급 기록 없음은 409다 (A1087·A1086)")
    void expiredAndNotIssued() throws Exception {
        long expired = linkedId(ACCOUNT_A);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.failed(AuthFailure.EXPIRED));
        submitCode(expired, "7412")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACCOUNT_AUTH_EXPIRED"));

        long notIssued = linkedId(ACCOUNT_B);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.failed(AuthFailure.NOT_ISSUED));
        submitCode(notIssued, "7412")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACCOUNT_AUTH_NOT_ISSUED"));

        assertThat(verifiedAtOf(expired)).isNull();
        assertThat(verifiedAtOf(notIssued)).isNull();
    }

    @Test
    @DisplayName("교체는 새 계좌가 통과하는 순간에만 일어난다 — 실패 동안 A가 유효하다 (AC-ACC-BANK-004)")
    void replacementIsAtomic() throws Exception {
        long accountA = linkedId(ACCOUNT_A);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.succeeded());
        submitCode(accountA, "7412").andExpect(status().isOk());

        long accountB = linkedId(ACCOUNT_B);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.failed(AuthFailure.MISMATCH));
        submitCode(accountB, "0000").andExpect(status().isUnprocessableEntity());

        // 실패 시점 — 인증 계좌는 여전히 A다.
        assertThat(verifiedAtOf(accountA)).isNotNull();
        assertThat(verifiedAtOf(accountB)).isNull();
        mockMvc.perform(get("/api/linked-accounts").header("Authorization", "Bearer " + sellerToken))
                .andExpect(jsonPath("$.verified.id").value(accountA))
                .andExpect(jsonPath("$.pending.id").value(accountB));

        // 성공 시점에만 B로 대체된다. 어느 시점에도 인증 계좌는 1건이다.
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.succeeded());
        submitCode(accountB, "7412").andExpect(status().isOk());

        assertThat(verifiedCountOf(SELLER)).isEqualTo(1);
        assertThat(verifiedAtOf(accountB)).isNotNull();
        assertThat(verifiedAtOf(accountA)).isNull();
        // 교체된 행을 지우지 않는다. settlement.linked_account_id가 FK로 참조하므로 그 계좌로
        // 이미 나간 정산이 있으면 삭제가 막힌다(AC-ACC-BANK-004).
        assertThat(rowExists(accountA)).isTrue();
    }

    @Test
    @DisplayName("5회 실패하면 폐기되어 정답도 통과하지 않는다 (AC-ACC-BANK-003)")
    void discardedAfterFiveFailures() throws Exception {
        long id = linkedId(ACCOUNT_A);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.failed(AuthFailure.MISMATCH));
        for (int i = 0; i < 5; i++) {
            submitCode(id, "0000").andExpect(status().isUnprocessableEntity());
        }

        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.succeeded());
        submitCode(id, "7412")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));

        assertThat(verifiedAtOf(id)).isNull();
    }

    @Test
    @DisplayName("코드를 한꺼번에 여러 개 보내도 제공자 검증은 5번까지만 나간다 (ACC-BANK-003)")
    void concurrentGuessesAreCappedAtFive() throws Exception {
        long id = linkedId(ACCOUNT_A);
        int guesses = 12;
        AtomicInteger checking = new AtomicInteger();
        AtomicInteger answered = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(call -> {
                    checking.incrementAndGet();
                    release.await(20, TimeUnit.SECONDS);
                    return CheckResult.failed(AuthFailure.MISMATCH);
                });

        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(guesses)) {
            List<Future<Integer>> requests = new ArrayList<>();
            for (int i = 0; i < guesses; i++) {
                String code = String.format("%04d", i);
                requests.add(pool.submit(() -> {
                    int status = submitCode(id, code).andReturn().getResponse().getStatus();
                    answered.incrementAndGet();
                    return status;
                }));
            }
            // 제공자가 아직 아무 답도 주지 않은 동안 모든 요청이 횟수 검사를 지났거나 거절됐다.
            await().atMost(Duration.ofSeconds(15)).until(() -> checking.get() + answered.get() == guesses);
            release.countDown();
            for (Future<Integer> request : requests) {
                statuses.add(request.get(20, TimeUnit.SECONDS));
            }
        } finally {
            release.countDown();
        }

        assertThat(checking.get()).isEqualTo(5);
        assertThat(statuses).filteredOn(status -> status == 422).hasSize(5);
        assertThat(statuses).filteredOn(status -> status == 429).hasSize(7);
    }

    @Test
    @DisplayName("제공자가 계좌를 거절하면 422이고 1원 송금은 나가지 않는다")
    void providerRejectsAccount() throws Exception {
        when(gateway.lookupHolder(anyString(), anyString())).thenReturn(Optional.empty());

        link(ACCOUNT_A, "배용호")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_VERIFIABLE"));

        // 명세 §2는 예금주 조회 **전에** 행을 커밋한다. 거절돼도 그 행은 남고 미인증으로 있다.
        assertThat(linkedCountOf(SELLER)).isEqualTo(1);
        verify(gateway, never()).openAuth(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("이미 인증된 계좌 재검증은 409, 타인 계좌는 403, 없는 계좌는 404다")
    void ownershipAndState() throws Exception {
        long id = linkedId(ACCOUNT_A);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.succeeded());
        submitCode(id, "7412").andExpect(status().isOk());

        submitCode(id, "7412")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LINKED_ACCOUNT_ALREADY_VERIFIED"));

        mockMvc.perform(post("/api/linked-accounts/" + id + "/verify")
                        .header("Authorization", "Bearer " + otherToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"authCode\":\"7412\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(post("/api/linked-accounts/999999/verify")
                        .header("Authorization", "Bearer " + sellerToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"authCode\":\"7412\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("LINKED_ACCOUNT_NOT_FOUND"));
    }

    @Test
    @DisplayName("이미 인증된 계좌를 또 연결하면 409, 멱등키 누락은 400이다")
    void duplicateAndMissingIdempotencyKey() throws Exception {
        long id = linkedId(ACCOUNT_A);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.succeeded());
        submitCode(id, "7412").andExpect(status().isOk());

        link(ACCOUNT_A, "배용호")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LINKED_ACCOUNT_DUPLICATE"));

        mockMvc.perform(post("/api/linked-accounts")
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(linkBody(ACCOUNT_B, "배용호")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
    }

    @Test
    @DisplayName("계좌가 없어도 404가 아니라 verified·pending 둘 다 null인 200이다 (ACC-BANK-005)")
    void emptyStateIsTwoNulls() throws Exception {
        mockMvc.perform(get("/api/linked-accounts")
                        .header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").doesNotExist())
                .andExpect(jsonPath("$.pending").doesNotExist());

        mockMvc.perform(get("/api/linked-accounts")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("만료된 계좌를 다시 연결하면 같은 행으로 1원을 다시 보내고 새 코드로 인증된다 (ACCOUNT_AUTH_EXPIRED)")
    void relinkAfterExpiryRestartsAuth() throws Exception {
        long id = linkedId(ACCOUNT_A);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.failed(AuthFailure.EXPIRED));
        submitCode(id, "7412").andExpect(status().isConflict());

        // 만료 오류가 안내하는 복구가 "계좌를 다시 연결"이다. 전에는 같은 번호라 409로 막혀
        // 그 계좌를 영영 인증할 수 없었다.
        link(ACCOUNT_A, "배용호")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.verified").value(false));
        verify(gateway, times(2)).openAuth(anyString(), anyString(), eq(ACCOUNT_A), anyString());
        assertThat(linkedCountOf(SELLER)).isEqualTo(1);

        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.succeeded());
        submitCode(id, "7412").andExpect(status().isOk());
        assertThat(verifiedAtOf(id)).isNotNull();
    }

    @Test
    @DisplayName("5회 틀려 폐기된 뒤 다시 연결하면 새 코드에는 시도 횟수가 새로 주어진다 (ACC-BANK-003)")
    void relinkAfterDiscardGivesFreshAttempts() throws Exception {
        long id = linkedId(ACCOUNT_A);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.failed(AuthFailure.MISMATCH));
        for (int i = 0; i < 5; i++) {
            submitCode(id, "0000").andExpect(status().isUnprocessableEntity());
        }
        submitCode(id, "0000").andExpect(status().isTooManyRequests());

        link(ACCOUNT_A, "배용호").andExpect(status().isCreated());

        // 폐기는 그 코드에 걸린다. 새 코드의 첫 오답은 429가 아니라 422다.
        submitCode(id, "0000").andExpect(status().isUnprocessableEntity());
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.succeeded());
        submitCode(id, "7412").andExpect(status().isOk());
        assertThat(verifiedAtOf(id)).isNotNull();
    }

    @Test
    @DisplayName("교체로 인증이 풀린 계좌는 pending으로 보이지 않고, 다시 연결해 되돌릴 수 있다 (ACC-BANK-004)")
    void replacedAccountCanBeRelinked() throws Exception {
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.succeeded());
        long accountA = linkedId(ACCOUNT_A);
        submitCode(accountA, "7412").andExpect(status().isOk());
        long accountB = linkedId(ACCOUNT_B);
        submitCode(accountB, "7412").andExpect(status().isOk());

        // A는 인증만 풀렸을 뿐 받을 코드가 없다. pending으로 내면 아무도 모르는 코드를 묻는다.
        mockMvc.perform(get("/api/linked-accounts").header("Authorization", "Bearer " + sellerToken))
                .andExpect(jsonPath("$.verified.id").value(accountB))
                .andExpect(jsonPath("$.pending").doesNotExist());

        link(ACCOUNT_A, "배용호")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(accountA));
        mockMvc.perform(get("/api/linked-accounts").header("Authorization", "Bearer " + sellerToken))
                .andExpect(jsonPath("$.verified.id").value(accountB))
                .andExpect(jsonPath("$.pending.id").value(accountA));

        submitCode(accountA, "7412").andExpect(status().isOk());
        assertThat(verifiedCountOf(SELLER)).isEqualTo(1);
        assertThat(verifiedAtOf(accountA)).isNotNull();
        assertThat(verifiedAtOf(accountB)).isNull();
    }

    @Test
    @DisplayName("코드를 더 쓸 수 없는 계좌는 pending으로 내지 않는다 — 10분 경과·5회 실패·송금 거절")
    void statusHidesUnusablePending() throws Exception {
        long id = linkedId(ACCOUNT_A);
        pendingIs(id);

        jdbcClient.sql("""
                UPDATE financial_operation
                SET request_started_at = DATE_SUB(request_started_at, INTERVAL 11 MINUTE)
                WHERE owner_type = 'LINKED_ACCOUNT' AND owner_id = :id
                """).param("id", id).update();
        pendingIs(null);

        link(ACCOUNT_A, "배용호").andExpect(status().isCreated());
        pendingIs(id);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.failed(AuthFailure.MISMATCH));
        for (int i = 0; i < 5; i++) {
            submitCode(id, "0000").andExpect(status().isUnprocessableEntity());
        }
        pendingIs(null);

        // 1원 송금을 제공자가 거절하면 받을 코드가 없다.
        when(gateway.openAuth(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(ProviderOutcome.FAILED);
        link(ACCOUNT_B, "배용호").andExpect(status().isUnprocessableEntity());
        pendingIs(null);
    }

    @Test
    @DisplayName("두 계좌의 인증이 동시에 끝나도 인증 계좌는 하나다 (AC-ACC-BANK-004)")
    void concurrentVerificationsLeaveOneVerifiedAccount() throws Exception {
        long first = linkedId(ACCOUNT_A);
        long second = linkedId(ACCOUNT_B);
        when(gateway.checkAuth(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CheckResult.succeeded());

        // 두 확정이 서로의 커밋을 보지 못한 채 "기존 인증 계좌 없음"을 읽으면 둘 다 인증된 채 남는다.
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> requests = transactionTemplate.execute(tx -> {
                jdbcClient.sql("SELECT id FROM `user` WHERE id = :id FOR UPDATE")
                        .param("id", SELLER).query(Long.class).single();
                List<Future<Integer>> sent = List.of(
                        pool.submit(() -> submitCode(first, "1234").andReturn().getResponse().getStatus()),
                        pool.submit(() -> submitCode(second, "1234").andReturn().getResponse().getStatus()));
                await().atMost(Duration.ofSeconds(15)).until(() -> waitingOnUser() == 2);
                return sent;
            });
            for (Future<Integer> request : requests) {
                assertThat(request.get(20, TimeUnit.SECONDS)).isEqualTo(200);
            }
        }

        assertThat(verifiedCountOf(SELLER)).isEqualTo(1);
    }

    // ---- 도우미 ---------------------------------------------------------

    /** `user` 행 잠금을 기다리는 트랜잭션 수. */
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

    private org.springframework.test.web.servlet.ResultActions link(String accountNo, String holder)
            throws Exception {
        return mockMvc.perform(post("/api/linked-accounts")
                .header("Authorization", "Bearer " + sellerToken)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(linkBody(accountNo, holder)));
    }

    private org.springframework.test.web.servlet.ResultActions submitCode(long id, String authCode)
            throws Exception {
        return mockMvc.perform(post("/api/linked-accounts/" + id + "/verify")
                .header("Authorization", "Bearer " + sellerToken)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"authCode\":\"" + authCode + "\"}"));
    }

    private String linkBody(String accountNo, String holder) {
        return """
                {"bankCode":"001","accountNo":"%s","holderName":"%s"}
                """.formatted(accountNo, holder);
    }

    private long linkedId(String accountNo) throws Exception {
        String body = link(accountNo, "배용호").andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private void pendingIs(Long id) throws Exception {
        var result = mockMvc.perform(get("/api/linked-accounts")
                .header("Authorization", "Bearer " + sellerToken));
        if (id == null) {
            result.andExpect(jsonPath("$.pending").doesNotExist());
        } else {
            result.andExpect(jsonPath("$.pending.id").value(id));
        }
    }

    private void insertUser(long id, String email) {
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, '$2a$10$notusedinthistest', :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", email).param("nickname", "판매자" + id).update();
    }

    private Instant verifiedAtOf(long id) {
        return jdbcClient.sql("SELECT verified_at FROM linked_account WHERE id = :id")
                .param("id", id).query((rs, n) -> Utc.fromDb(rs, "verified_at")).optional().orElse(null);
    }

    private String ssafyUserKeyOf(long userId) {
        return jdbcClient.sql("SELECT ssafy_user_key FROM `user` WHERE id = :id")
                .param("id", userId).query(String.class).single();
    }

    private long verifiedCountOf(long userId) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM linked_account WHERE user_id = :id AND verified_at IS NOT NULL")
                .param("id", userId).query(Long.class).single();
    }

    private long notificationCountOf(long userId, String type) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM notification WHERE user_id = :id AND type = :type")
                .param("id", userId).param("type", type).query(Long.class).single();
    }

    private boolean rowExists(long id) {
        return jdbcClient.sql("SELECT COUNT(*) FROM linked_account WHERE id = :id")
                .param("id", id).query(Long.class).single() == 1;
    }

    private long linkedCountOf(long userId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM linked_account WHERE user_id = :id")
                .param("id", userId).query(Long.class).single();
    }

    private String operationStatus(long linkedAccountId, String operationType) {
        return jdbcClient.sql("""
                        SELECT status FROM financial_operation
                        WHERE owner_type = 'LINKED_ACCOUNT' AND owner_id = :id
                          AND operation_type = :type
                        ORDER BY id DESC LIMIT 1
                        """)
                .param("id", linkedAccountId).param("type", operationType)
                .query(String.class).single();
    }
}
