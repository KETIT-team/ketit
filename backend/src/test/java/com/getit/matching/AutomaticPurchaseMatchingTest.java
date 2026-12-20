package com.getit.matching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import com.getit.agent.Agent;
import com.getit.agent.AgentExpiryService;
import com.getit.agent.AgentRepository;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ChatRoomService;
import com.getit.contract.ProviderOutcome;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.order.OrderStatus;
import com.getit.payment.Payment;
import com.getit.payment.PaymentFinalizer;
import com.getit.payment.PaymentOrchestrator;
import com.getit.payment.PaymentRepository;
import com.getit.payment.PaymentStatus;
import com.getit.payment.ReconciliationScheduler;
import com.getit.refund.RefundCause;
import com.getit.refund.RefundRepository;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CompletableFuture;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 매칭 엔진과 자동구매 카드 승인의 통합 테스트. 정본은
 * docs/sequences/automatic-purchase-sequences.md SEQ-01~11과 {@code AP-MATCH-*}·{@code AP-PAY-*}·
 * {@code AP-REC-*}이다.
 *
 * <p>실제 MySQL(Testcontainers)에서 돈다. {@code SELECT ... FOR UPDATE}, JSON 컬럼, 그리고
 * 이 티켓의 <b>마지막 방어선인 세 유니크 제약</b>({@code ux_payment_agent}·{@code ux_order_listing}·
 * {@code ux_order_payment})은 H2로는 검증되지 않는다.
 *
 * <p>스케줄러는 꺼 둔다. 테스트가 만든 행을 배경 작업이 동시에 건드리면 실패했을 때 원인이
 * 테스트인지 스케줄러인지 구분되지 않는다. 스케줄러 자체를 보는 테스트는 빈을 직접 부른다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class AutomaticPurchaseMatchingTest {

    private static final long BUYER = 7001L;
    private static final long BUYER_2 = 7002L;
    private static final long SELLER = 7003L;
    private static final long CARD = 7101L;
    private static final long CARD_2 = 7102L;
    private static final long PERFORMANCE = 7201L;
    private static final long SESSION = 7301L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    @Autowired
    private AgentRepository agentRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private ListingMatchingService matchingService;

    @Autowired
    private MatchClaimService claimService;

    @Autowired
    private MatchingRepository matchingRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private PaymentOrchestrator orchestrator;

    @Autowired
    private PaymentFinalizer finalizer;

    @Autowired
    private AgentExpiryService expiryService;

    @Autowired
    private RefundRepository refundRepository;

    /**
     * 카드 승인 게이트웨이는 BE-1 소유의 접점이라 여기서는 대역으로 바꾼다. 이 테스트가 보는
     * 것은 "제공자가 이렇게 답했을 때 우리 상태가 어떻게 되는가"이지 토스페이먼츠 자체가 아니다.
     */
    @MockitoBean
    private CardPaymentGateway cardPaymentGateway;

    /**
     * 주문 생성 트랜잭션이 채팅방을 함께 연다(OFFER-CHAT-001). chat_room의 소유자는 BE-3이라
     * 접점만 대역으로 둔다.
     */
    @MockitoBean
    private ChatRoomService chatRoomService;

    @BeforeEach
    void setUp() {
        jdbcClient.sql("DELETE FROM refund").update();
        jdbcClient.sql("DELETE FROM `order`").update();
        jdbcClient.sql("DELETE FROM payment").update();
        jdbcClient.sql("DELETE FROM agent").update();
        jdbcClient.sql("DELETE FROM listing_dutch").update();
        jdbcClient.sql("DELETE FROM listing").update();
        jdbcClient.sql("DELETE FROM payment_method").update();
        jdbcClient.sql("DELETE FROM performance_session").update();
        jdbcClient.sql("DELETE FROM performance").update();
        jdbcClient.sql("DELETE FROM idempotency_record").update();
        jdbcClient.sql("DELETE FROM notification").update();
        jdbcClient.sql("DELETE FROM `user`").update();

        insertUser(BUYER, "buyer@getit.test", "구매자", null);
        insertUser(BUYER_2, "buyer2@getit.test", "구매자2", null);
        insertUser(SELLER, "seller@getit.test", "판매자", new BigDecimal("4.50"));
        insertCard(CARD, BUYER);
        insertCard(CARD_2, BUYER_2);

        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-MATCH', '매칭 테스트 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 30 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();
    }

    // ---- SEQ-04 성공 확정 -------------------------------------------------

    @Test
    @DisplayName("등록 즉시 체결되면 응답이 ACTIVE가 아니라 DONE이고 orderId가 실린다")
    void registrationSettlesImmediately() throws Exception {
        long listingId = insertListing(l -> l.price(100_000).quantity(1));
        approvalSucceeds();

        mockMvc.perform(post("/api/automatic-purchases")
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(BUYER, Role.USER))
                        .header("Idempotency-Key", "settle-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"performanceId":%d,"maxUnitPrice":100000,"quantity":1,
                                 "paymentMethodId":%d,"expiresAt":"%s"}
                                """.formatted(PERFORMANCE, CARD, plusHours(3))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.orderId").isNumber());

        assertThat(listingStatus(listingId)).isEqualTo("SOLD");

        Payment payment = paymentRepository.findAll().getFirst();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(payment.getProviderPaymentKey()).isEqualTo("pk-ok");
        assertThat(payment.getUnitPrice()).isEqualTo(100_000);
        assertThat(payment.getTotalAmount()).isEqualTo(100_000);

        Order order = orderRepository.findAll().getFirst();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(order.getBuyerId()).isEqualTo(BUYER);
        assertThat(order.getPrice()).isEqualTo(100_000);

        // 판매자는 이 체결에 아무 동작도 하지 않았다. 알림이 아니면 팔린 것을 알 길이 없다
        // (AP-NOTIFY-004).
        assertThat(notificationCount(SELLER, "SALE_DONE")).isEqualTo(1);
        assertThat(notificationCount(BUYER, "PURCHASE_DONE")).isEqualTo(1);
    }

    @Test
    @DisplayName("열 범위 조건은 숫자 열 매물만 체결하고 `가`열 매물은 남겨 둔다")
    void rowRangeMatchesNumericRowsOnly() throws Exception {
        // row_no_num은 생성 컬럼이라 저장 시 자동으로 채워진다(V65, ERD §3.6).
        long hangul = insertListing(l -> l.price(100_000).quantity(1).rowNo("가"));
        long numeric = insertListing(l -> l.price(100_000).quantity(1).rowNo("7"));
        approvalSucceeds();

        mockMvc.perform(post("/api/automatic-purchases")
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(BUYER, Role.USER))
                        .header("Idempotency-Key", "row-range-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"performanceId":%d,"maxUnitPrice":100000,"quantity":1,
                                 "paymentMethodId":%d,"seatType":"RESERVED","minRowNo":5,"maxRowNo":10,
                                 "expiresAt":"%s"}
                                """.formatted(PERFORMANCE, CARD, plusHours(3))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DONE"));

        assertThat(listingStatus(numeric)).isEqualTo("SOLD");
        // `가`열은 대소를 매길 수 없어 판정 불가 = 불일치다(AP-MATCH-005).
        assertThat(listingStatus(hangul)).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("배송 거래는 배송비 3000원이 총액에 들어간다")
    void shippingAddsFee() {
        long listingId = insertListing(l -> l.price(50_000).quantity(1).delivery("[\"SHIPPING\"]"));
        approvalSucceeds();
        long agentId = insertAgent(a -> a.maxUnitPrice(50_000).quantity(1));

        matchingService.matchForListing(listingId);

        Payment payment = paymentRepository.findByAgentId(agentId).orElseThrow();
        assertThat(payment.getShippingFee()).isEqualTo(3_000);
        assertThat(payment.getTotalAmount()).isEqualTo(53_000);
        assertThat(orderRepository.findByAgentId(agentId).orElseThrow().getDeliveryMethod())
                .isEqualTo("SHIPPING");
    }

    // ---- SEQ-05 명확한 거절 -----------------------------------------------

    @Test
    @DisplayName("명확한 거절은 매물을 재공개하고 다음 후보로 넘어간다")
    void declineReleasesListingAndMovesOn() {
        long listingId = insertListing(l -> l.price(100_000).quantity(1));
        long first = insertAgent(a -> a.maxUnitPrice(100_000).userId(BUYER).paymentMethodId(CARD));
        long second = insertAgent(a -> a.maxUnitPrice(100_000).userId(BUYER_2).paymentMethodId(CARD_2));

        // 첫 승인은 거절, 두 번째는 성공.
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.FAILED, null))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-ok"));

        matchingService.matchForListing(listingId);

        assertThat(agentStatus(first)).isEqualTo("PAYMENT_FAILED");
        assertThat(paymentRepository.findByAgentId(first).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.FAILED);

        // 실패 확정 뒤 같은 매물이 다음 후보에게 넘어가 체결됐다.
        assertThat(agentStatus(second)).isEqualTo("DONE");
        assertThat(listingStatus(listingId)).isEqualTo("SOLD");
        assertThat(orderRepository.findAll()).hasSize(1);

        // 거절은 FAILED로 나간다. 승인 후 보상(PAID·OFFSET_BY_REFUND)과 갈려야 한다.
        assertPaymentState(first, "FAILED");
    }

    // ---- SEQ-06·07 미확정과 대사 -------------------------------------------

    @Test
    @DisplayName("응답이 유실되면 payment만 UNKNOWN이고 매물·에이전트는 PAYMENT_PENDING을 유지한다")
    void unknownKeepsListingHeld() {
        long listingId = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"));

        matchingService.matchForListing(listingId);

        Payment payment = paymentRepository.findByAgentId(agentId).orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(payment.getUnknownSince()).isNotNull();
        // 매물을 다시 팔지 않는다 — 승인이 실제로 성공했을 수 있다.
        assertThat(listingStatus(listingId)).isEqualTo("PAYMENT_PENDING");
        assertThat(agentStatus(agentId)).isEqualTo("PAYMENT_PENDING");
        assertThat(orderRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("접점 미구현은 UNKNOWN으로 삼키지 않고 그대로 터진다")
    void unimplementedGatewayIsNotSwallowed() {
        long listingId = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));
        // 접점 스텁이 던지는 것과 같은 예외다.
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new UnsupportedOperationException(
                        "CardPaymentGateway.approve 는 아직 구현되지 않았습니다."));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> matchingService.matchForListing(listingId))
                .isInstanceOf(UnsupportedOperationException.class);

        // 미확정으로 적히지 않는다. 적히면 타임아웃과 구별되지 않고 조용히 쌓인다.
        assertThat(paymentRepository.findByAgentId(agentId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.REQUESTED);
        assertThat(listingStatus(listingId)).isEqualTo("PAYMENT_PENDING");
    }

    @Test
    @DisplayName("대사는 같은 멱등키로 재전송해 성공을 확정한다 — 새 키를 채번하지 않는다")
    void reconciliationReplaysSameKey() {
        long listingId = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"));
        matchingService.matchForListing(listingId);

        Payment unknown = paymentRepository.findByAgentId(agentId).orElseThrow();
        String originalKey = unknown.getProviderIdempotencyKey();
        assertThat(originalKey).isNotNull();
        backdateUnknown(unknown.getId());

        // 재전송에서는 제공자가 원 응답을 재생한다.
        // given(mock.approve(...)) 형태로 다시 스텁하면 그 호출 자체가 앞선 예외 스텁을 발동시킨다.
        willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-replayed"))
                .given(cardPaymentGateway).approve(anyString(), anyString(), anyString(), anyString(), anyInt());

        scheduler().reconcileUnknown();

        Payment after = paymentRepository.findById(unknown.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(after.getProviderPaymentKey()).isEqualTo("pk-replayed");
        // 같은 키를 그대로 다시 실었다. 이게 이중 청구를 막는 전부다.
        assertThat(after.getProviderIdempotencyKey()).isEqualTo(originalKey);
        verify(cardPaymentGateway, times(2))
                .approve(eq(originalKey), anyString(), anyString(), anyString(), anyInt());

        assertThat(listingStatus(listingId)).isEqualTo("SOLD");
        assertThat(agentStatus(agentId)).isEqualTo("DONE");
        assertThat(orderRepository.findAll()).hasSize(1);
    }

    @Test
    @DisplayName("재전송·조회로도 판별 못 하면 즉시 REVIEW_REQUIRED이고 재승인은 없다")
    void undeterminedGoesToReview() {
        long listingId = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"));
        matchingService.matchForListing(listingId);

        Payment unknown = paymentRepository.findByAgentId(agentId).orElseThrow();
        backdateUnknown(unknown.getId());
        given(cardPaymentGateway.lookupByOrderId(anyString(), any()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.UNKNOWN, null));

        scheduler().reconcileUnknown();

        Payment after = paymentRepository.findById(unknown.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PaymentStatus.REVIEW_REQUIRED);
        // 상태가 바뀌는 것은 payment 하나뿐이다.
        assertThat(listingStatus(listingId)).isEqualTo("PAYMENT_PENDING");
        assertThat(agentStatus(agentId)).isEqualTo("PAYMENT_PENDING");
        verify(cardPaymentGateway, times(1)).lookupByOrderId(anyString(), any());
    }

    // ---- SEQ-09·10 동시성과 유니크 제약 --------------------------------------

    @Test
    @DisplayName("두 매물이 한 에이전트를 노려도 결제는 하나뿐이다")
    void twoListingsOneAgent() {
        long l1 = insertListing(l -> l.price(100_000));
        long l2 = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));
        approvalSucceeds();

        matchingService.matchForListing(l1);
        matchingService.matchForListing(l2);

        // 조건부 선점이 두 번째를 막는다. ux_payment_agent가 마지막 방어선이다.
        assertThat(paymentRepository.findAll()).hasSize(1);
        assertThat(orderRepository.findAll()).hasSize(1);
        assertThat(agentStatus(agentId)).isEqualTo("DONE");

        // 진 매물은 아무 상태도 바뀌지 않는다.
        List<String> statuses = List.of(listingStatus(l1), listingStatus(l2));
        assertThat(statuses).containsExactlyInAnyOrder("SOLD", "AVAILABLE");
    }

    @Test
    @DisplayName("이미 PAYMENT_PENDING인 매물에는 아무도 새로 선점하지 못한다")
    void heldListingIsNotRematched() {
        long listingId = insertListing(l -> l.price(100_000));
        insertAgent(a -> a.maxUnitPrice(100_000));
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"));
        matchingService.matchForListing(listingId);

        long latecomer = insertAgent(a -> a.maxUnitPrice(100_000).userId(BUYER_2).paymentMethodId(CARD_2));
        matchingService.matchForListing(listingId);

        assertThat(agentStatus(latecomer)).isEqualTo("ACTIVE");
        assertThat(paymentRepository.findAll()).hasSize(1);
    }

    // ---- AP-MATCH-002 우선순위 ---------------------------------------------

    @Test
    @DisplayName("매물 트리거는 먼저 등록한 에이전트를 먼저 준다")
    void olderAgentWins() {
        long older = insertAgent(a -> a.maxUnitPrice(100_000).createdAt(Instant.now().minusSeconds(600)));
        long newer = insertAgent(a -> a.maxUnitPrice(100_000).userId(BUYER_2).paymentMethodId(CARD_2)
                .createdAt(Instant.now().minusSeconds(60)));
        long listingId = insertListing(l -> l.price(100_000));
        approvalSucceeds();

        matchingService.matchForListing(listingId);

        assertThat(agentStatus(older)).isEqualTo("DONE");
        assertThat(agentStatus(newer)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("새로 등록한 사람이 남아 있던 매물을 찾아도 먼저 기다린 사람이 산다 (AP-MATCH-003)")
    void registrationGivesListingToOlderAgent() throws Exception {
        long l1 = insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(600)));
        long l2 = insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(60)));
        long older = insertAgent(a -> a.createdAt(Instant.now().minusSeconds(300)));
        approvalSucceeds();

        mockMvc.perform(post("/api/automatic-purchases")
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(BUYER_2, Role.USER))
                        .header("Idempotency-Key", "older-first-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"performanceId":%d,"maxUnitPrice":100000,"quantity":1,
                                 "paymentMethodId":%d,"expiresAt":"%s"}
                                """.formatted(PERFORMANCE, CARD_2, plusHours(3))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.orderId").isEmpty());

        assertThat(agentStatus(older)).isEqualTo("DONE");
        assertThat(paymentRepository.findByAgentId(older).orElseThrow().getListingId()).isEqualTo(l1);
        assertThat(listingStatus(l2)).isEqualTo("AVAILABLE");
        verify(cardPaymentGateway, times(1)).approve(anyString(), anyString(), anyString(), anyString(), anyInt());
        assertThat(notificationCount(BUYER, "PURCHASE_DONE")).isEqualTo(1);
        assertThat(notificationCount(BUYER_2, "PURCHASE_DONE")).isZero();
    }

    @Test
    @DisplayName("먼저 기다린 사람에게 매물을 내준 새 에이전트는 다음 복구 스캔이 다음 매물을 찾아 준다")
    void recoveryScanServesAgentThatYielded() {
        insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(600)));
        long l2 = insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(60)));
        insertAgent(a -> a.createdAt(Instant.now().minusSeconds(300)));
        long newer = insertAgent(a -> a.userId(BUYER_2).paymentMethodId(CARD_2));
        approvalSucceeds();
        matchingService.matchForAgent(newer);
        assertThat(agentStatus(newer)).isEqualTo("ACTIVE");

        recoveryScanner().scan();

        assertThat(paymentRepository.findByAgentId(newer).orElseThrow().getListingId()).isEqualTo(l2);
        assertThat(agentStatus(newer)).isEqualTo("DONE");
    }

    @Test
    @DisplayName("먼저 기다린 사람의 카드가 거절되면 새로 등록한 사람이 이어서 산다")
    void registrationFallsBackWhenOlderAgentIsDeclined() {
        long listingId = insertListing(l -> l.price(100_000));
        long older = insertAgent(a -> a.createdAt(Instant.now().minusSeconds(300)));
        long newer = insertAgent(a -> a.userId(BUYER_2).paymentMethodId(CARD_2));
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.FAILED, null))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-ok"));

        matchingService.matchForAgent(newer);

        assertThat(agentStatus(older)).isEqualTo("PAYMENT_FAILED");
        assertThat(agentStatus(newer)).isEqualTo("DONE");
        assertThat(listingStatus(listingId)).isEqualTo("SOLD");
    }

    @Test
    @DisplayName("이미 시작한 회차의 매물은 매물 쪽 매칭(복구 스캔)에서도 체결되지 않는다")
    void startedSessionIsNotMatchedFromListingSide() {
        long listingId = insertListing(l -> l.price(100_000).quantity(1));
        approvalSucceeds();
        insertAgent(a -> a.maxUnitPrice(100_000).quantity(1));
        // 에이전트 만료는 마지막 회차 기준이라, 앞 회차가 시작해도 에이전트는 살아 있을 수 있다.
        jdbcClient.sql("UPDATE performance_session SET starts_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 HOUR) WHERE id = :id")
                .param("id", SESSION).update();

        matchingService.matchForListing(listingId);

        assertThat(paymentRepository.findAll()).isEmpty();
        assertThat(listingStatus(listingId)).isEqualTo("AVAILABLE");
        verify(cardPaymentGateway, never()).approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("매수가 다르거나 상한을 넘으면 체결되지 않는다")
    void prefilterExcludes() {
        long listingId = insertListing(l -> l.price(100_000).quantity(2));
        insertAgent(a -> a.maxUnitPrice(100_000).quantity(1));   // 매수 불일치
        insertAgent(a -> a.maxUnitPrice(90_000).quantity(2)
                .userId(BUYER_2).paymentMethodId(CARD_2));       // 상한 초과

        matchingService.matchForListing(listingId);

        assertThat(paymentRepository.findAll()).isEmpty();
        assertThat(listingStatus(listingId)).isEqualTo("AVAILABLE");
        verify(cardPaymentGateway, never()).approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("본인이 등록한 매물은 자기 에이전트가 잡지 않는다")
    void ownListingIsNotMatched() {
        // 구매자가 스스로 올린 매물. 수동구매는 SELF_PURCHASE_FORBIDDEN으로 막히는 경로다.
        long listingId = insertListing(l -> l.sellerId(BUYER).price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000).userId(BUYER).paymentMethodId(CARD));

        // 두 방향 모두 잡히면 안 된다.
        matchingService.matchForListing(listingId);
        matchingService.matchForAgent(agentId);

        assertThat(paymentRepository.findAll()).isEmpty();
        assertThat(listingStatus(listingId)).isEqualTo("AVAILABLE");
        assertThat(agentStatus(agentId)).isEqualTo("ACTIVE");
        verify(cardPaymentGateway, never()).approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    // ---- 후보 수에 상한이 없다 (AP-MATCH-004) -------------------------------

    @Test
    @DisplayName("먼저 등록한 450명이 조건에 안 맞아도 그 뒤의 맞는 사람까지 우선순위대로 찾는다")
    void reachesAgentsBehindManyUnmatchedOnes() {
        insertUnmatchedAgents(450);
        long older = insertAgent(a -> a.createdAt(Instant.now().minusSeconds(600)));
        long newer = insertAgent(a -> a.userId(BUYER_2).paymentMethodId(CARD_2)
                .createdAt(Instant.now().minusSeconds(60)));
        long listingId = insertListing(l -> l.price(100_000));
        approvalSucceeds();

        matchingService.matchForListing(listingId);

        assertThat(listingStatus(listingId)).isEqualTo("SOLD");
        assertThat(agentStatus(older)).isEqualTo("DONE");
        assertThat(agentStatus(newer)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("오래된 매물 450개가 조건에 안 맞아도 그 뒤의 맞는 매물까지 찾는다")
    void reachesListingsBehindManyUnmatchedOnes() {
        insertUnmatchedListings(450);
        long first = insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(600)));
        long second = insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(60)));
        long agentId = insertAgent(a -> a.seatGrades(List.of("VIP")));
        approvalSucceeds();

        matchingService.matchForAgent(agentId);

        assertThat(agentStatus(agentId)).isEqualTo("DONE");
        assertThat(listingStatus(first)).isEqualTo("SOLD");
        assertThat(listingStatus(second)).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("에이전트 트리거는 맞지 않는 매물을 잠그지 않는다 — 남이 사고 있는 매물을 기다리지 않는다")
    void agentTriggerDoesNotWaitForUnmatchedListing() {
        insertUnmatchedListings(1);
        long unmatched = jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
        long listingId = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.seatGrades(List.of("VIP")));
        approvalSucceeds();

        whileLocked(unmatched, () -> matchingService.matchForAgent(agentId));

        assertThat(listingStatus(listingId)).isEqualTo("SOLD");
    }

    // ---- SEQ-03 복구 스캔 --------------------------------------------------

    @Test
    @DisplayName("복구 스캔은 오래된 매물이 150개 쌓여 있어도 그 뒤의 놓친 매물을 찾아 체결한다")
    void recoveryScanReachesEveryListing() {
        insertUnmatchedListings(150);
        long missed = insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(60)));
        long agentId = insertAgent(a -> a.seatGrades(List.of("VIP")));
        approvalSucceeds();

        recoveryScanner().scan();

        assertThat(listingStatus(missed)).isEqualTo("SOLD");
        assertThat(agentStatus(agentId)).isEqualTo("DONE");
    }

    @Test
    @DisplayName("복구 스캔은 회차를 정한 에이전트에게 그 회차 매물만 준다")
    void recoveryScanRespectsSession() {
        long otherSession = SESSION + 1;
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 31 DAY), NOW(6))
                """).param("id", otherSession).param("pid", PERFORMANCE).update();
        long other = insertListing(l -> l.sessionId(otherSession).createdAt(Instant.now().minusSeconds(600)));
        long wanted = insertListing(l -> l.createdAt(Instant.now().minusSeconds(60)));
        insertAgent(a -> a.sessionId(SESSION));
        approvalSucceeds();

        recoveryScanner().scan();

        assertThat(listingStatus(wanted)).isEqualTo("SOLD");
        assertThat(listingStatus(other)).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("복구 스캔은 놓친 더치 하락을 지금 계산가로 체결한다 (LIST-DUTCH-006)")
    void recoveryScanUsesCurrentDutchPrice() {
        long listingId = insertListing(l -> l.createdAt(Instant.now().minusSeconds(3600)));
        jdbcClient.sql("UPDATE listing SET type = 'DUTCH', price = NULL WHERE id = :id")
                .param("id", listingId).update();
        jdbcClient.sql("""
                        INSERT INTO listing_dutch
                            (listing_id, start_price, floor_price, step_amount, step_interval_sec, started_at)
                        VALUES (:id, 100000, 50000, 10000, 600, :startedAt)
                        """)
                .param("id", listingId)
                .param("startedAt", Utc.toDb(Instant.now().minusSeconds(1_900))).update();
        long tooLow = insertAgent(a -> a.maxUnitPrice(69_999));
        long enough = insertAgent(a -> a.maxUnitPrice(70_000).userId(BUYER_2).paymentMethodId(CARD_2));
        approvalSucceeds();

        recoveryScanner().scan();

        // 600초마다 1만원씩 세 번 내려가 7만원이다.
        assertThat(agentStatus(enough)).isEqualTo("DONE");
        assertThat(paymentRepository.findByAgentId(enough).orElseThrow().getUnitPrice()).isEqualTo(70_000);
        assertThat(agentStatus(tooLow)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("복구 스캔도 오래된 매물과 먼저 등록한 에이전트부터 짝짓는다")
    void recoveryScanKeepsPriorityOrder() {
        long newerListing = insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(60)));
        long olderListing = insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(600)));
        long newerAgent = insertAgent(a -> a.userId(BUYER_2).paymentMethodId(CARD_2)
                .createdAt(Instant.now().minusSeconds(60)));
        long olderAgent = insertAgent(a -> a.createdAt(Instant.now().minusSeconds(600)));
        approvalSucceeds();

        recoveryScanner().scan();

        assertThat(paymentRepository.findByAgentId(olderAgent).orElseThrow().getListingId())
                .isEqualTo(olderListing);
        assertThat(paymentRepository.findByAgentId(newerAgent).orElseThrow().getListingId())
                .isEqualTo(newerListing);
    }

    @Test
    @DisplayName("복구 스캔은 방금 등록된 매물을 건너뛴다 — 등록 트리거가 같은 일을 하는 중이다")
    void recoveryScanSkipsJustRegisteredListing() {
        long fresh = insertListing(l -> l.price(100_000));
        insertAgent(a -> a.maxUnitPrice(100_000));

        recoveryScanner().scan();

        assertThat(listingStatus(fresh)).isEqualTo("AVAILABLE");
        assertThat(paymentRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("복구 스캔은 한 매물이 터져도 나머지를 계속한다")
    void recoveryScanContinuesAfterFailure() {
        long broken = insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(600)));
        long next = insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(60)));
        insertAgent(a -> a.createdAt(Instant.now().minusSeconds(600)));
        insertAgent(a -> a.userId(BUYER_2).paymentMethodId(CARD_2).createdAt(Instant.now().minusSeconds(60)));
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new UnsupportedOperationException("한 건만 터진다"))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-ok"));

        recoveryScanner().scan();

        assertThat(listingStatus(broken)).isEqualTo("PAYMENT_PENDING");
        assertThat(listingStatus(next)).isEqualTo("SOLD");
    }

    @Test
    @DisplayName("복구 스캔은 맞는 사람이 없는 매물을 잠그지 않는다")
    void recoveryScanDoesNotWaitForUnmatchedListing() {
        insertUnmatchedListings(1);
        long unmatched = jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
        long missed = insertListing(l -> l.price(100_000).createdAt(Instant.now().minusSeconds(60)));
        insertAgent(a -> a.seatGrades(List.of("VIP")));
        approvalSucceeds();

        whileLocked(unmatched, () -> recoveryScanner().scan());

        assertThat(listingStatus(missed)).isEqualTo("SOLD");
    }

    // ---- SEQ-08 승인 후 확정 실패 -------------------------------------------

    @Test
    @DisplayName("확정이 끝내 실패해도 승인 키가 남아 보상 환불이 취소할 대상을 찾는다")
    void compensationKeepsApprovalKey() {
        long listingId = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));
        approvalSucceeds();
        // 주문 트랜잭션이 매번 터진다. 실제로 개발서버에서 난 모양이다 — 채팅방이
        // 판매자와 구매자가 같은 주문을 거부했다.
        willThrow(new IllegalArgumentException("주문과 채팅방 참여자가 일치하지 않습니다."))
                .given(chatRoomService).openForOrder(any(), any(), any());

        matchingService.matchForListing(listingId);

        Payment payment = paymentRepository.findByAgentId(agentId).orElseThrow();
        // 승인은 실제로 성공했다. 확정 트랜잭션이 롤백돼도 그 사실이 사라지면 안 된다 —
        // 이 키가 없으면 RefundExecutor가 취소 대상을 못 찾아 돈이 묶인다(AC-AP-PAY-008).
        assertThat(payment.getProviderPaymentKey()).isEqualTo("pk-ok");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        // UNKNOWN으로 남으면 대사 스케줄러가 30초마다 영원히 다시 집는다.
        assertThat(payment.getStatus().isTerminal()).isTrue();

        assertThat(refundRepository.findByPaymentId(payment.getId()).orElseThrow().getCause())
                .isEqualTo(RefundCause.APPROVAL_COMPENSATION);
        assertThat(listingStatus(listingId)).isEqualTo("AVAILABLE");
        assertThat(agentStatus(agentId)).isEqualTo("PAYMENT_FAILED");
        assertThat(orderRepository.findAll()).isEmpty();

        // 화면이 카드 거절과 이 경우를 가르는 유일한 단서다(trade-api.md §3.1의 목록 예시).
        // 카드 거절이면 FAILED이고, 여기서는 승인이 남아 있어 PAID다.
        assertPaymentState(agentId, "PAID");
    }

    // ---- AP-PAY-002 승인 직렬화 --------------------------------------------

    @Test
    @DisplayName("같은 카드에 열린 결제가 있으면 승인을 미루고 멱등키를 커밋하지 않는다")
    void serializesByPaymentMethod() {
        long l1 = insertListing(l -> l.price(100_000));
        long l2 = insertListing(l -> l.price(100_000));
        insertAgent(a -> a.maxUnitPrice(100_000));
        // 두 에이전트가 같은 카드를 쓴다.
        insertAgent(a -> a.maxUnitPrice(100_000));

        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"));
        matchingService.matchForListing(l1);
        matchingService.matchForListing(l2);

        List<Payment> payments = paymentRepository.findAll();
        assertThat(payments).hasSize(2);
        // 하나는 발행됐고(UNKNOWN, 키 있음), 하나는 미뤄졌다(REQUESTED, 키 없음).
        assertThat(payments).anySatisfy(p -> {
            assertThat(p.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
            assertThat(p.getProviderIdempotencyKey()).isNotNull();
        });
        assertThat(payments).anySatisfy(p -> {
            assertThat(p.getStatus()).isEqualTo(PaymentStatus.REQUESTED);
            assertThat(p.getProviderIdempotencyKey()).isNull();
        });
        verify(cardPaymentGateway, times(1)).approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    /**
     * 복구 스캔·자동인하 틱·실패 후 재매칭은 잠그지 않고 AVAILABLE을 읽은 뒤 매칭을 부른다. 그 사이 수동구매나
     * 가격제안 예약이 매물을 가져가면, 잠근 뒤 상태를 보지 않던 매칭이 맞는 후보마다 선점→매물 전이 0행→해제를
     * 되풀이해 에이전트 version을 둘씩 올렸다 — 그 version을 들고 있던 회원의 취소·수정이 409가 된다.
     */
    @Test
    @DisplayName("잠근 매물이 더 이상 판매 중이 아니면 후보 에이전트를 선점하지 않는다")
    void doesNotTouchAgentsWhenLockedListingIsNoLongerAvailable() {
        long listingId = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));
        jdbcClient.sql("UPDATE listing SET status = 'RESERVED' WHERE id = :id").param("id", listingId).update();
        int before = jdbcClient.sql("SELECT version FROM agent WHERE id = :id").param("id", agentId).query(Integer.class).single();

        assertThat(claimService.claimBestAgentInNewTransaction(listingId, Instant.now())).isEmpty();

        assertThat(agentStatus(agentId)).isEqualTo("ACTIVE");
        assertThat(jdbcClient.sql("SELECT version FROM agent WHERE id = :id").param("id", agentId).query(Integer.class).single())
                .isEqualTo(before);
        assertThat(listingStatus(listingId)).isEqualTo("RESERVED");
    }

    @Test
    @DisplayName("같은 카드의 두 결제가 승인 전에 함께 멈춰도 서로를 기다리지 않고 먼저 만든 것부터 승인한다")
    void unissuedPaymentsOnOneCardDoNotWaitForEachOther() {
        long l1 = insertListing(l -> l.price(100_000));
        long l2 = insertListing(l -> l.price(100_000));
        long first = insertAgent(a -> a.createdAt(Instant.now().minusSeconds(600)));
        long second = insertAgent(a -> a.createdAt(Instant.now().minusSeconds(60)));
        // 두 매물의 선점이 모두 커밋된 뒤에야 승인을 시도한 모양이다. 동시에 체결되거나 그 사이에
        // 서버가 죽으면 이렇게 남는다.
        claimService.claimBestAgentInNewTransaction(l1, Instant.now());
        claimService.claimBestAgentInNewTransaction(l2, Instant.now());
        paymentRepository.findAll().forEach(p -> backdateCreatedAt(p.getId()));
        approvalSucceeds();

        scheduler().resumeUnissued();

        assertThat(agentStatus(first)).isEqualTo("DONE");
        assertThat(agentStatus(second)).isEqualTo("DONE");
        assertThat(listingStatus(l1)).isEqualTo("SOLD");
        assertThat(listingStatus(l2)).isEqualTo("SOLD");
    }

    @Test
    @DisplayName("멱등키가 커밋되기 전에는 승인이 나가지 않는다")
    void markerPrecedesAuthorization() {
        long listingId = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));
        approvalSucceeds();

        matchingService.matchForListing(listingId);

        Payment payment = paymentRepository.findByAgentId(agentId).orElseThrow();
        verify(cardPaymentGateway).approve(
                eq(payment.getProviderIdempotencyKey()),
                eq(payment.getProviderOrderId()),
                eq("bk-" + CARD),
                // 빌링키를 발급할 때 쓴 값과 같아야 토스가 승인한다.
                eq("getit-user-" + BUYER),
                eq(100_000));
    }

    // ---- SEQ-11 만료 -------------------------------------------------------

    @Test
    @DisplayName("만료는 ACTIVE만 종결하고 PAYMENT_PENDING은 건드리지 않는다")
    void expiryLeavesHeldAgentsAlone() {
        long idle = insertAgent(a -> a.maxUnitPrice(100_000));
        long held = insertAgent(a -> a.maxUnitPrice(100_000).userId(BUYER_2).paymentMethodId(CARD_2));
        jdbcClient.sql("UPDATE agent SET status = 'PAYMENT_PENDING' WHERE id = :id")
                .param("id", held).update();
        jdbcClient.sql("UPDATE agent SET expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 MINUTE)").update();

        assertThat(expiryService.expire(idle)).isTrue();
        assertThat(expiryService.expire(held)).isFalse();

        assertThat(agentStatus(idle)).isEqualTo("EXPIRED");
        assertThat(agentStatus(held)).isEqualTo("PAYMENT_PENDING");
    }

    // ---- AP-REC-002 재시작 재개 --------------------------------------------

    @Test
    @DisplayName("승인을 발행하지 않은 채 남은 결제는 재개된다 — 멱등키 null이 그 표지다")
    void resumesUnissuedPayments() {
        long listingId = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));
        // 선점만 커밋된 상태를 손으로 만든다(재시작 직후와 같은 모양).
        Payment claimed = paymentRepository.save(Payment.forAgent(
                listingId, agentId, BUYER, CARD, 100_000, 1, 0, "PIN", "order-resume-1"));
        jdbcClient.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id")
                .param("id", listingId).update();
        jdbcClient.sql("UPDATE agent SET status = 'PAYMENT_PENDING' WHERE id = :id")
                .param("id", agentId).update();
        backdateCreatedAt(claimed.getId());
        approvalSucceeds();

        scheduler().resumeUnissued();

        Payment after = paymentRepository.findById(claimed.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(after.getProviderIdempotencyKey()).isNotNull();
        assertThat(listingStatus(listingId)).isEqualTo("SOLD");
    }

    @Test
    @DisplayName("사람이 등록 카드로 산 결제는 재개 대상이 아니다 — 판별자는 agent_id다")
    void resumeSkipsHumanSavedCardPayments() {
        long agentListing = insertListing(l -> l.price(100_000));
        long humanListing = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));

        Payment automatic = paymentRepository.save(Payment.forAgent(
                agentListing, agentId, BUYER, CARD, 100_000, 1, 0, "PIN", "order-scope-auto"));
        // 수동구매도 이제 payment_method_id를 채운다. 그 컬럼으로 갈랐다면 여기서 배경 작업이
        // 구매자가 보지 못한 청구를 일으킨다. 카드는 일부러 다른 것을 쓴다 — 같은 카드면
        // AP-PAY-002 직렬화가 자동구매 쪽 승인까지 미뤄 버려서 무엇이 걸렀는지 흐려진다.
        Payment human = paymentRepository.save(Payment.forHuman(
                humanListing, BUYER_2, CARD_2, 100_000, 1, 0, "PIN", 0,
                "order-scope-human", "idem-scope-human", "fp"));
        for (long id : new long[] {agentListing, humanListing}) {
            jdbcClient.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id")
                    .param("id", id).update();
        }
        jdbcClient.sql("UPDATE agent SET status = 'PAYMENT_PENDING' WHERE id = :id")
                .param("id", agentId).update();
        backdateCreatedAt(automatic.getId());
        backdateCreatedAt(human.getId());
        approvalSucceeds();

        assertThat(paymentRepository.findUnissuedBefore(Instant.now(), org.springframework.data.domain.Limit.of(50)))
                .extracting(Payment::getId)
                .containsExactly(automatic.getId());

        scheduler().resumeUnissued();

        // 자동구매는 그대로 재개된다.
        assertThat(paymentRepository.findById(automatic.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
        // 수동구매는 손대지 않는다 — 멱등키가 없다는 것이 승인을 발행한 적 없다는 증거다.
        Payment afterHuman = paymentRepository.findById(human.getId()).orElseThrow();
        assertThat(afterHuman.getStatus()).isEqualTo(PaymentStatus.REQUESTED);
        assertThat(afterHuman.getProviderIdempotencyKey()).isNull();
        assertThat(listingStatus(humanListing)).isEqualTo("PAYMENT_PENDING");
        verify(cardPaymentGateway, times(1))
                .approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("orchestrator도 agent_id 없는 결제는 승인하지 않는다")
    void orchestratorSkipsHumanSavedCardPayments() {
        long humanListing = insertListing(l -> l.price(100_000));
        Payment human = paymentRepository.save(Payment.forHuman(
                humanListing, BUYER_2, CARD_2, 100_000, 1, 0, "PIN", 0,
                "order-orch-human", "idem-orch-human", "fp"));
        approvalSucceeds();

        orchestrator.authorize(human.getId());

        assertThat(paymentRepository.findById(human.getId()).orElseThrow().getProviderIdempotencyKey())
                .isNull();
        verify(cardPaymentGateway, never())
                .approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("같은 카드에 수동구매 승인이 열려 있으면 자동구매 승인이 미뤄진다 (AP-PAY-002)")
    void openHumanSavedCardPaymentDefersAgentApproval() {
        long agentListing = insertListing(l -> l.price(100_000));
        long humanListing = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));

        // 같은 구매자·같은 카드다. 이 조합은 이 티켓이 새로 만들어 낸 것이다 — 예전에는
        // 수동구매가 payment_method_id를 비워 두어 애초에 세어지지 않았다.
        Payment human = paymentRepository.save(Payment.forHuman(
                humanListing, BUYER, CARD, 100_000, 1, 0, "PIN", 0,
                "order-samecard-human", "idem-samecard-human", "fp"));
        Payment automatic = paymentRepository.save(Payment.forAgent(
                agentListing, agentId, BUYER, CARD, 100_000, 1, 0, "PIN", "order-samecard-auto"));
        approvalSucceeds();

        orchestrator.authorize(automatic.getId());

        // 한 카드에 두 승인이 동시에 떠 있으면 한도 판정이 도착 순서에 좌우된다.
        assertThat(paymentRepository.findById(automatic.getId()).orElseThrow()
                .getProviderIdempotencyKey()).isNull();
        verify(cardPaymentGateway, never())
                .approve(anyString(), anyString(), anyString(), anyString(), anyInt());

        // 수동 결제가 끝나면 막을 이유가 사라진다.
        finalizer.finalizeFailure(human.getId());
        orchestrator.authorize(automatic.getId());

        assertThat(paymentRepository.findById(automatic.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
        verify(cardPaymentGateway, times(1))
                .approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    // ---- ESCROW-BUY-006 멈춘 수동 결제 정리 -------------------------------

    @Test
    @DisplayName("승인 전에 멈춘 수동 결제는 정리되고 매물과 카드가 함께 풀린다 (ESCROW-BUY-006)")
    void releasesStalledHumanPaymentAndUnlocksTheCard() {
        long humanListing = insertListing(l -> l.price(100_000));
        long agentListing = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));

        // 같은 구매자·같은 카드다. 이 조합이 두 자물쇠를 만든다 — 매물이 PAYMENT_PENDING에
        // 갇히고, 같은 카드를 쓰는 에이전트 승인이 AP-PAY-002로 미뤄진다.
        Payment stalled = paymentRepository.save(Payment.forHuman(
                humanListing, BUYER, CARD, 100_000, 1, 0, "PIN", 0,
                "order-stalled-human", "idem-stalled-human", "fp"));
        Payment automatic = paymentRepository.save(Payment.forAgent(
                agentListing, agentId, BUYER, CARD, 100_000, 1, 0, "PIN", "order-stalled-auto"));
        jdbcClient.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id")
                .param("id", humanListing).update();
        backdateCreatedAt(stalled.getId());
        approvalSucceeds();

        // 정리 전에는 그 카드 때문에 자동구매 승인이 나가지 않는다.
        orchestrator.authorize(automatic.getId());
        assertThat(paymentRepository.findById(automatic.getId()).orElseThrow()
                .getProviderIdempotencyKey()).isNull();

        scheduler().releaseStalledHuman();

        Payment after = paymentRepository.findById(stalled.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(listingStatus(humanListing)).isEqualTo("AVAILABLE");
        // 제공자 호출이 한 번도 나가지 않았음을 확정으로 보고 취소한 것이다. 조회도 하지 않는다.
        verify(cardPaymentGateway, never()).lookupByOrderId(anyString(), any());
        assertThat(notificationCount(BUYER, "PURCHASE_ABANDONED")).isEqualTo(1);
        // 자동구매가 아니므로 자동구매 문구를 보내지 않는다.
        assertThat(notificationCount(BUYER, "AUTO_PURCHASE_PAYMENT_FAILED")).isZero();

        // 카드가 풀렸으니 미뤄 뒀던 승인이 이제 나간다.
        orchestrator.authorize(automatic.getId());
        assertThat(paymentRepository.findById(automatic.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    @DisplayName("유예 안의 결제·자동구매 결제·이미 승인을 발행한 결제는 정리 대상이 아니다")
    void releaseLeavesEveryOtherPaymentAlone() {
        long freshListing = insertListing(l -> l.price(100_000));
        long issuedListing = insertListing(l -> l.price(100_000));
        long agentListing = insertListing(l -> l.price(100_000));
        long agentId = insertAgent(a -> a.maxUnitPrice(100_000));

        // 방금 선점한 정상 요청. 지금 승인을 발행하러 가는 중일 수 있다.
        Payment fresh = paymentRepository.save(Payment.forHuman(
                freshListing, BUYER, CARD, 100_000, 1, 0, "PIN", 0,
                "order-fresh-human", "idem-fresh-human", "fp"));
        // 오래됐지만 이미 마커를 커밋했다 — 청구가 일어났을 수 있으므로 손대면 안 된다.
        Payment issued = paymentRepository.save(Payment.forHuman(
                issuedListing, BUYER_2, CARD_2, 100_000, 1, 0, "PIN", 0,
                "order-issued-human", "idem-issued-human", "fp"));
        Payment automatic = paymentRepository.save(Payment.forAgent(
                agentListing, agentId, BUYER_2, CARD_2, 100_000, 1, 0, "PIN", "order-untouched-auto"));
        for (long id : new long[] {freshListing, issuedListing, agentListing}) {
            jdbcClient.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id")
                    .param("id", id).update();
        }
        finalizer.commitIdempotencyMarker(issued.getId());
        backdateCreatedAt(issued.getId());
        backdateCreatedAt(automatic.getId());

        scheduler().releaseStalledHuman();

        for (Payment untouched : new Payment[] {fresh, issued, automatic}) {
            assertThat(paymentRepository.findById(untouched.getId()).orElseThrow().getStatus())
                    .isEqualTo(PaymentStatus.REQUESTED);
        }
        assertThat(listingStatus(freshListing)).isEqualTo("PAYMENT_PENDING");
        assertThat(listingStatus(issuedListing)).isEqualTo("PAYMENT_PENDING");
        assertThat(listingStatus(agentListing)).isEqualTo("PAYMENT_PENDING");
        assertThat(notificationCount(BUYER, "PURCHASE_ABANDONED")).isZero();
        assertThat(notificationCount(BUYER_2, "PURCHASE_ABANDONED")).isZero();
    }

    // ---- 도우미 -----------------------------------------------------------

    private AvailableRecoveryScanner recoveryScanner() {
        return new AvailableRecoveryScanner(agentRepository, matchingRepository, matchingService);
    }

    /** 다른 거래가 매물 하나를 잠근 동안 실행한다. 그 매물을 잠그려 들면 5초 안에 끝나지 않는다. */
    private void whileLocked(long listingId, Runnable action) {
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            jdbcClient.sql("SELECT id FROM listing WHERE id = :id FOR UPDATE")
                    .param("id", listingId).query(Long.class).single();
            assertThat(CompletableFuture.runAsync(action)).succeedsWithin(Duration.ofSeconds(5));
        });
    }

    private ReconciliationScheduler scheduler() {
        // 스케줄러 빈은 이 테스트에서 꺼져 있다. 검증 대상일 때만 직접 만들어 부른다.
        return new ReconciliationScheduler(paymentRepository, finalizer, orchestrator, cardPaymentGateway);
    }

    /** 에이전트 목록 응답이 싣는 결제의 사용자 노출 상태를 확인한다. */
    private void assertPaymentState(long agentId, String expected) {
        try {
            mockMvc.perform(get("/api/automatic-purchases")
                            .header("Authorization", "Bearer " + tokenService.issueAccessToken(BUYER, Role.USER)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[?(@.id == %d)].payment.state".formatted(agentId))
                            .value(expected));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void approvalSucceeds() {
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-ok"));
    }

    private String listingStatus(long listingId) {
        return jdbcClient.sql("SELECT status FROM listing WHERE id = :id")
                .param("id", listingId).query(String.class).single();
    }

    private long notificationCount(long userId, String type) {
        return jdbcClient.sql("SELECT COUNT(*) FROM notification WHERE user_id = :uid AND type = :type")
                .param("uid", userId).param("type", type).query(Long.class).single();
    }

    private String agentStatus(long agentId) {
        return jdbcClient.sql("SELECT status FROM agent WHERE id = :id")
                .param("id", agentId).query(String.class).single();
    }

    /** 대사 스케줄러의 유예 시간을 넘기려고 {@code unknown_since}를 과거로 민다. */
    private void backdateUnknown(Long paymentId) {
        jdbcClient.sql("UPDATE payment SET unknown_since = DATE_SUB(NOW(6), INTERVAL 5 MINUTE) WHERE id = :id")
                .param("id", paymentId).update();
    }

    private void backdateCreatedAt(Long paymentId) {
        jdbcClient.sql("UPDATE payment SET created_at = DATE_SUB(NOW(6), INTERVAL 5 MINUTE) WHERE id = :id")
                .param("id", paymentId).update();
    }

    private void insertUser(long id, String email, String nickname, BigDecimal reviewScore) {
        jdbcClient.sql("""
                        INSERT INTO `user` (id, email, password_hash, nickname, review_score, created_at, updated_at)
                        VALUES (:id, :email, 'x', :nickname, :score, NOW(6), NOW(6))
                        """)
                .param("id", id).param("email", email).param("nickname", nickname)
                .param("score", reviewScore).update();
    }

    private void insertCard(long id, long userId) {
        jdbcClient.sql("""
                        INSERT INTO payment_method
                            (id, user_id, billing_key, issuer_code, masked_number, alias, status,
                             created_at, updated_at)
                        VALUES (:id, :userId, :billingKey, 'SHINHAN', '100576******8098', '신한',
                                'ACTIVE', NOW(6), NOW(6))
                        """)
                .param("id", id).param("userId", userId).param("billingKey", "bk-" + id).update();
    }

    /**
     * 매물을 직접 넣는다. {@code listing}의 쓰기 소유자는 BE-3이고 그쪽 등록 API가 아직 없으므로
     * 매칭이 보는 모양만 만든다.
     */
    private long insertListing(java.util.function.UnaryOperator<ListingSpec> spec) {
        ListingSpec s = spec.apply(new ListingSpec());
        jdbcClient.sql("""
                        INSERT INTO listing
                            (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                             row_no, seat_numbers, seller_attested_adjacent, delivery, price, face_value,
                             status, created_at, updated_at)
                        VALUES (:seller, :session, 'FIXED', :quantity, 'RESERVED', 'VIP', 1,
                                :rowNo, '[5]', TRUE, :delivery, :price, :price, 'AVAILABLE',
                                COALESCE(:createdAt, NOW(6)), NOW(6))
                        """)
                .param("createdAt", s.createdAt == null ? null : Utc.toDb(s.createdAt))
                .param("seller", s.sellerId).param("session", s.sessionId)
                .param("quantity", s.quantity).param("delivery", s.delivery).param("price", s.price)
                .param("rowNo", s.rowNo)
                .update();
        return jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    /** 하루 전부터 차례로 등록된, 스탠딩만 원하는 에이전트. SQL 후보에는 들지만 지정석 매물과는 맞지 않는다. */
    private void insertUnmatchedAgents(int count) {
        jdbcClient.sql("""
                        INSERT INTO agent
                            (user_id, payment_method_id, performance_id, max_unit_price, quantity, seat_type,
                             expires_at, status, created_at, updated_at)
                        WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < :count)
                        SELECT :user, :card, :performance, 100000, 1, 'STANDING',
                               DATE_ADD(NOW(6), INTERVAL 3 HOUR), 'ACTIVE',
                               DATE_ADD(DATE_SUB(NOW(6), INTERVAL 1 DAY), INTERVAL n SECOND), NOW(6)
                        FROM seq
                        """)
                .param("count", count).param("user", BUYER).param("card", CARD)
                .param("performance", PERFORMANCE).update();
    }

    /** 하루 전부터 차례로 등록된 R석 매물. SQL 후보에는 들지만 VIP만 원하는 에이전트와는 맞지 않는다. */
    private void insertUnmatchedListings(int count) {
        jdbcClient.sql("""
                        INSERT INTO listing
                            (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                             row_no, seat_numbers, seller_attested_adjacent, delivery, price, face_value,
                             status, created_at, updated_at)
                        WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < :count)
                        SELECT :seller, :session, 'FIXED', 1, 'RESERVED', 'R', 1, '12', '[5]', TRUE, '["PIN"]',
                               100000, 100000, 'AVAILABLE',
                               DATE_ADD(DATE_SUB(NOW(6), INTERVAL 1 DAY), INTERVAL n SECOND), NOW(6)
                        FROM seq
                        """)
                .param("count", count).param("seller", SELLER).param("session", SESSION).update();
    }

    private long insertAgent(java.util.function.UnaryOperator<AgentSpec> spec) {
        AgentSpec s = spec.apply(new AgentSpec());
        Agent agent = agentRepository.saveAndFlush(Agent.register(
                s.userId, s.paymentMethodId, PERFORMANCE, s.sessionId, s.maxUnitPrice, s.quantity,
                null, s.seatGrades, null, null, List.of(), null, null, null, null, false, List.of(), null,
                Instant.now().plus(3, ChronoUnit.HOURS)));
        if (s.createdAt != null) {
            jdbcClient.sql("UPDATE agent SET created_at = :createdAt WHERE id = :id")
                    .param("createdAt", Utc.toDb(s.createdAt))
                    .param("id", agent.getId()).update();
        }
        return agent.getId();
    }

    private static String plusHours(int hours) {
        return com.getit.common.time.Kst.format(Instant.now().plus(hours, ChronoUnit.HOURS));
    }

    private static final class ListingSpec {
        private long sellerId = SELLER;
        private int quantity = 1;
        private int price = 100_000;
        private String delivery = "[\"PIN\",\"ONSITE\",\"SHIPPING\",\"OTHER\"]";
        private String rowNo = "12";
        private long sessionId = SESSION;
        private Instant createdAt;

        ListingSpec sessionId(long value) {
            this.sessionId = value;
            return this;
        }

        ListingSpec createdAt(Instant value) {
            this.createdAt = value;
            return this;
        }

        ListingSpec rowNo(String value) {
            this.rowNo = value;
            return this;
        }

        ListingSpec sellerId(long value) {
            this.sellerId = value;
            return this;
        }

        ListingSpec quantity(int value) {
            this.quantity = value;
            return this;
        }

        ListingSpec price(int value) {
            this.price = value;
            return this;
        }

        ListingSpec delivery(String json) {
            this.delivery = json;
            return this;
        }
    }

    private static final class AgentSpec {
        private long userId = BUYER;
        private long paymentMethodId = CARD;
        private int maxUnitPrice = 100_000;
        private int quantity = 1;
        private List<String> seatGrades = List.of();
        private Long sessionId;
        private Instant createdAt;

        AgentSpec sessionId(long value) {
            this.sessionId = value;
            return this;
        }

        AgentSpec seatGrades(List<String> value) {
            this.seatGrades = value;
            return this;
        }

        AgentSpec userId(long value) {
            this.userId = value;
            return this;
        }

        AgentSpec paymentMethodId(long value) {
            this.paymentMethodId = value;
            return this;
        }

        AgentSpec maxUnitPrice(int value) {
            this.maxUnitPrice = value;
            return this;
        }

        AgentSpec quantity(int value) {
            this.quantity = value;
            return this;
        }

        AgentSpec createdAt(Instant value) {
            this.createdAt = value;
            return this;
        }
    }
}
