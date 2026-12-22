package com.getit.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.common.time.Kst;
import com.getit.contract.AgentTerminationService;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ChatRoomService;
import com.getit.contract.ProviderOutcome;
import com.getit.matching.ListingMatchingService;
import com.getit.matching.MatchClaimService;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Limit;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 사용자가 자동구매를 취소·수정·연장하는 순간 매칭·만료·카드 해지가 끼어드는 경우({@code AP-REG-005}·
 * {@code AP-MATCH-008}·{@code AP-REC-003}). 어느 쪽이든 <b>먼저 커밋한 쪽만</b> 성립해야 한다.
 *
 * <p>순서를 우연에 맡기지 않는다. 바깥 트랜잭션이 먼저 읽어 두고, 다른 스레드가 커밋한 뒤, 같은
 * 트랜잭션에서 실제 요청을 이어 보낸다. 요청이 읽기와 쓰기 사이에 추월당한 상황 그대로다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class AgentMatchRaceTest {

    private static final long BUYER = 57801L;
    private static final long SELLER = 57802L;
    private static final long CARD = 57811L;
    private static final long PERFORMANCE = 57821L;
    private static final long SESSION = 57831L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JwtTokenService tokenService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private AgentRepository agents;

    @Autowired
    private AgentExpiryService expiryService;

    @Autowired
    private AgentTerminationService terminationService;

    @Autowired
    private ListingMatchingService matching;

    @Autowired
    private MatchClaimService claims;

    @MockitoBean
    private CardPaymentGateway cardPaymentGateway;

    @MockitoBean
    private ChatRoomService chatRoomService;

    @BeforeEach
    void setUp() {
        for (String table : List.of("refund", "`order`", "payment", "agent", "listing_dutch", "listing",
                "payment_method", "performance_session", "performance", "idempotency_record", "notification",
                "`user`")) {
            jdbc.sql("DELETE FROM " + table).update();
        }
        insertUser(BUYER, "race-buyer");
        insertUser(SELLER, "race-seller");
        jdbc.sql("""
                INSERT INTO payment_method
                    (id, user_id, billing_key, issuer_code, masked_number, alias, status, created_at, updated_at)
                VALUES (:id, :user, 'bk-race', 'SHINHAN', '100576******8098', '신한', 'ACTIVE', NOW(6), NOW(6))
                """).param("id", CARD).param("user", BUYER).update();
        jdbc.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-AGENT-RACE', '경합 테스트 공연', '2026-09-01', '2027-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbc.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :performance, DATE_ADD(NOW(6), INTERVAL 30 DAY), NOW(6))
                """).param("id", SESSION).param("performance", PERFORMANCE).update();

        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-race"));
    }

    // ---- 매칭이 먼저 커밋했다 -------------------------------------------------

    private enum UserRequest { CANCEL, EDIT, EXTEND }

    @ParameterizedTest
    @EnumSource
    @DisplayName("매칭이 먼저 선점했으면 취소·수정·연장은 409이고 결제 결과를 덮지 않는다 (AP-REG-005)")
    void claimWinsOverLateUserRequest(UserRequest late) {
        long listing = insertListing();
        long agent = insertAgent();

        int status = overtakenRequest(agent, () -> matching.matchForListing(listing), late);

        assertThat(status).isEqualTo(409);
        assertThat(agentStatus(agent)).isEqualTo("DONE");
        assertThat(paymentCount(agent)).isEqualTo(1);
        // 선점과 체결도 성공한 변경이다. 올리지 않으면 위 요청이 낡은 값을 들고도 통과한다.
        assertThat(agentVersion(agent)).isEqualTo(2);
    }

    // ---- 사용자가 먼저 커밋했다 ------------------------------------------------

    @Test
    @DisplayName("매칭이 조건을 읽은 뒤 상한가를 낮추면 옛 상한가로 사지 않는다 (AP-MATCH-008)")
    void editWinsOverStaleClaim() {
        long listing = insertListing();
        long agent = insertAgent();

        Optional<Long> payment = new TransactionTemplate(transactionManager).execute(tx -> {
            // 매물 등록 트랜잭션처럼 이미 스냅샷을 뜬 상태다. 매칭은 이 시점의 조건을 본다.
            agents.findById(agent);
            assertThat(inOtherThread(() -> send(editMaxPrice(agent, 50_000)))).isEqualTo(200);
            return claims.claimBestAgent(listing, Instant.now());
        });

        assertThat(payment).isEmpty();
        assertThat(paymentCount(agent)).isZero();
        assertThat(agentStatus(agent)).isEqualTo("ACTIVE");
        assertThat(listingStatus(listing)).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("상한가를 올리면 수정 직후 탐색이 새 조건으로 산다 (AP-MATCH-001)")
    void editedAgentIsMatchedWithNewConditions() {
        long listing = insertListing();
        long agent = insertAgent();
        jdbc.sql("UPDATE agent SET max_unit_price = 50000 WHERE id = :id").param("id", agent).update();

        assertThat(send(editMaxPrice(agent, 120_000))).isEqualTo(200);

        assertThat(agentStatus(agent)).isEqualTo("DONE");
        assertThat(listingStatus(listing)).isEqualTo("SOLD");
        assertThat(paymentCount(agent)).isEqualTo(1);
    }

    @Test
    @DisplayName("취소와 매칭이 동시에 와도 취소됐는데 결제되는 일은 없다")
    void cancelAndMatchNeverBothWin() throws Exception {
        for (int round = 0; round < 15; round++) {
            long listing = insertListing();
            long agent = insertAgent();
            CyclicBarrier start = new CyclicBarrier(2);

            CompletableFuture<Integer> cancel = CompletableFuture.supplyAsync(() -> {
                meet(start);
                return send(request(UserRequest.CANCEL, agent));
            });
            CompletableFuture<Void> match = CompletableFuture.runAsync(() -> {
                meet(start);
                matching.matchForListing(listing);
            });

            int status = cancel.get(30, TimeUnit.SECONDS);
            match.get(30, TimeUnit.SECONDS);
            boolean cancelled = status == 200;
            assertThat(status).isIn(200, 409);
            assertThat(agentStatus(agent)).isEqualTo(cancelled ? "CANCELLED" : "DONE");
            assertThat(paymentCount(agent)).isEqualTo(cancelled ? 0 : 1);
            assertThat(listingStatus(listing)).isEqualTo(cancelled ? "AVAILABLE" : "SOLD");
        }
    }

    // ---- 만료 ----------------------------------------------------------------

    @Test
    @DisplayName("만료 대상으로 뽑힌 뒤 연장하면 만료시키지 않는다 (AP-REC-003)")
    void extensionWinsOverStaleExpiry() {
        long agent = insertAgent();
        expireNow(agent);
        assertThat(agents.findExpiredIds(Instant.now(), Limit.of(10))).containsExactly(agent);

        assertThat(send(request(UserRequest.EXTEND, agent))).isEqualTo(200);

        assertThat(expiryService.expire(agent)).isFalse();
        assertThat(agentStatus(agent)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("이미 만료된 자동구매를 늦게 온 연장이 되살리지 않는다 (AP-REG-005)")
    void expiryWinsOverLateExtension() {
        long agent = insertAgent();
        expireNow(agent);

        int status = overtakenRequest(agent,
                () -> assertThat(expiryService.expire(agent)).isTrue(), UserRequest.EXTEND);

        assertThat(status).isEqualTo(409);
        assertThat(agentStatus(agent)).isEqualTo("EXPIRED");
    }

    // ---- 카드 해지 -------------------------------------------------------------

    @Test
    @DisplayName("카드 해지가 진행 중이면 매칭은 카드에서 기다리고 해지된 카드로 사지 않는다 (AP-REG-008)")
    void revocationAndClaimDoNotDeadlock() {
        long listing = insertListing();
        long agent = insertAgent();

        CompletableFuture<Void> match = new TransactionTemplate(transactionManager).execute(tx -> {
            // 해지 트랜잭션의 순서 그대로다(SEQ-12). 카드를 잠그고, 그 카드를 쓰는 자동구매를 끝낸다.
            jdbc.sql("SELECT id FROM payment_method WHERE id = :id FOR UPDATE")
                    .param("id", CARD).query(Long.class).single();
            CompletableFuture<Void> started =
                    CompletableFuture.runAsync(() -> matching.matchForListing(listing));
            await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnCard() == 1);
            assertThat(terminationService.terminateFor(CARD).terminatedAgentIds()).containsExactly(agent);
            return started;
        });

        assertThat(match).succeedsWithin(Duration.ofSeconds(10));
        assertThat(agentStatus(agent)).isEqualTo("PAYMENT_METHOD_INVALID");
        assertThat(paymentCount(agent)).isZero();
        assertThat(listingStatus(listing)).isEqualTo("AVAILABLE");
        verify(cardPaymentGateway, never())
                .approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("쓸 수 없게 된 카드를 물고 있는 자동구매는 선점하지 않는다 (AP-REG-008)")
    void claimSkipsAgentWhoseCardIsRevoked() {
        long listing = insertListing();
        long agent = insertAgent();
        jdbc.sql("UPDATE payment_method SET status = 'REVOKED', revocation_requested_at = UTC_TIMESTAMP(6) WHERE id = :id")
                .param("id", CARD).update();

        matching.matchForListing(listing);

        assertThat(paymentCount(agent)).isZero();
        assertThat(listingStatus(listing)).isEqualTo("AVAILABLE");
        verify(cardPaymentGateway, never())
                .approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("해지 중인 카드로 바꾸려는 수정은 해지를 기다렸다가 409다 (AP-REG-008)")
    void editWaitsForRevocationOfTheNewCard() throws Exception {
        long agent = insertAgent();
        long other = CARD + 1;
        jdbc.sql("""
                INSERT INTO payment_method
                    (id, user_id, billing_key, issuer_code, masked_number, alias, status, created_at, updated_at)
                VALUES (:id, :user, 'bk-race-2', 'SHINHAN', '100576******8099', '둘째', 'ACTIVE', NOW(6), NOW(6))
                """).param("id", other).param("user", BUYER).update();

        CompletableFuture<Integer> edit = new TransactionTemplate(transactionManager).execute(tx -> {
            // 해지가 카드를 잠그고 이 카드를 쓰는 자동구매가 없음을 확인한 뒤, 아직 커밋하지 않았다.
            jdbc.sql("SELECT id FROM payment_method WHERE id = :id FOR UPDATE").param("id", other).query(Long.class).single();
            assertThat(terminationService.terminateFor(other).terminatedAgentIds()).isEmpty();
            jdbc.sql("UPDATE payment_method SET status = 'REVOKED', revocation_requested_at = UTC_TIMESTAMP(6) WHERE id = :id")
                    .param("id", other).update();
            CompletableFuture<Integer> started = CompletableFuture.supplyAsync(() -> send(
                    patch("/api/automatic-purchases/{id}", agent)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"version\": 0, \"paymentMethodId\": %d}".formatted(other))));
            await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnCard() == 1);
            return started;
        });

        assertThat(edit.get(20, TimeUnit.SECONDS)).isEqualTo(409);
        assertThat(jdbc.sql("SELECT payment_method_id FROM agent WHERE id = :id").param("id", agent)
                .query(Long.class).single()).isEqualTo(CARD);
    }

    // ---- 도우미 ----------------------------------------------------------------

    /** 요청이 자동구매를 읽은 뒤 {@code winner}가 먼저 커밋했을 때 그 요청이 받는 상태 코드. */
    private int overtakenRequest(long agent, Runnable winner, UserRequest late) {
        return new TransactionTemplate(transactionManager).execute(tx -> {
            agents.findById(agent);
            inOtherThread(() -> {
                winner.run();
                return null;
            });
            int status = send(request(late, agent));
            if (status >= 400) {
                tx.setRollbackOnly();
            }
            return status;
        });
    }

    private MockHttpServletRequestBuilder request(UserRequest kind, long agent) {
        return switch (kind) {
            case CANCEL -> delete("/api/automatic-purchases/{id}", agent).param("version", "0");
            case EDIT -> editMaxPrice(agent, 50_000);
            case EXTEND -> post("/api/automatic-purchases/{id}/extend", agent)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"version\": 0, \"expiresAt\": \"%s\"}"
                            .formatted(Kst.format(Instant.now().plus(6, ChronoUnit.HOURS))));
        };
    }

    private MockHttpServletRequestBuilder editMaxPrice(long agent, int maxUnitPrice) {
        return patch("/api/automatic-purchases/{id}", agent)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\": 0, \"maxUnitPrice\": %d}".formatted(maxUnitPrice));
    }

    private int send(MockHttpServletRequestBuilder request) {
        try {
            return mockMvc.perform(request.header("Authorization",
                            "Bearer " + tokenService.issueAccessToken(BUYER, Role.USER)))
                    .andReturn().getResponse().getStatus();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T> T inOtherThread(java.util.function.Supplier<T> work) {
        return CompletableFuture.supplyAsync(work).orTimeout(30, TimeUnit.SECONDS).join();
    }

    private static void meet(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private int waitingOnCard() {
        return jdbc.sql("""
                        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'payment_method'
                        """)
                .query(Integer.class).single();
    }

    private void expireNow(long agent) {
        jdbc.sql("UPDATE agent SET expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 MINUTE) WHERE id = :id")
                .param("id", agent).update();
    }

    private String agentStatus(long agent) {
        return jdbc.sql("SELECT status FROM agent WHERE id = :id").param("id", agent).query(String.class).single();
    }

    private int agentVersion(long agent) {
        return jdbc.sql("SELECT version FROM agent WHERE id = :id").param("id", agent).query(Integer.class).single();
    }

    private String listingStatus(long listing) {
        return jdbc.sql("SELECT status FROM listing WHERE id = :id").param("id", listing).query(String.class).single();
    }

    private int paymentCount(long agent) {
        return jdbc.sql("SELECT COUNT(*) FROM payment WHERE agent_id = :id")
                .param("id", agent).query(Integer.class).single();
    }

    private void insertUser(long id, String nickname) {
        jdbc.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", nickname + "@getit.test").param("nickname", nickname).update();
    }

    private long insertListing() {
        jdbc.sql("""
                INSERT INTO listing
                    (seller_id, session_id, type, quantity, seat_type, seat_grade, floor, row_no, seat_numbers,
                     seller_attested_adjacent, delivery, price, face_value, status, created_at, updated_at)
                VALUES (:seller, :session, 'FIXED', 1, 'RESERVED', 'VIP', 1, '12', '[5]',
                        TRUE, '["PIN","ONSITE"]', 100000, 100000, 'AVAILABLE', NOW(6), NOW(6))
                """).param("seller", SELLER).param("session", SESSION).update();
        return jdbc.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    private long insertAgent() {
        return agents.saveAndFlush(Agent.register(
                BUYER, CARD, PERFORMANCE, null, 100_000, 1,
                null, List.of(), null, null, List.of(), null, null, null, null, false, List.of(), null,
                Instant.now().plus(3, ChronoUnit.HOURS))).getId();
    }
}
