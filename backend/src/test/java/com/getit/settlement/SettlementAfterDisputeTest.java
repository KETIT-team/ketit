package com.getit.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.SellerSanctionService;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.order.OrderStatus;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import com.getit.refund.RefundRepository;
import com.getit.refund.RefundStatus;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 조기 구매확정으로 만들어진 정산과 그 뒤의 분쟁 판정({@code ESCROW-STATE-006}·{@code -007}).
 *
 * <p>공연 전에 구매확정을 하면 {@code settlement REQUESTED}가 먼저 생기고, 실제 이체는
 * 공연 +24시간 뒤에야 나간다. 그 사이에 분쟁이 접수되고 {@code BUYER_WON}이 내려질 수 있다.
 *
 * <p>여기서 지켜야 할 불변식은 하나다 — <b>같은 거래에 환불과 정산이 둘 다 나가면 안 된다.</b>
 * 분쟁이 {@code OPEN}인 동안만 이체 스캔이 비켜 주는 것으로는 부족하다. 판정하는 순간
 * 그 분쟁은 더 이상 {@code OPEN}이 아니기 때문이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = {
        "getit.scheduling.enabled=false",
        "getit.evidence.root=${java.io.tmpdir}/getit-review-evidence"
})
class SettlementAfterDisputeTest {

    private static final long BUYER = 96501L;
    private static final long SELLER = 96502L;
    private static final long ADMIN = 96503L;
    private static final long PERFORMANCE = 96601L;
    private static final long SESSION = 96701L;
    private static final int TOTAL = 213_000;

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcClient jdbcClient;
    @Autowired private JwtTokenService tokenService;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private RefundRepository refundRepository;
    @Autowired private SettlementRepository settlementRepository;
    @Autowired private TransactionTemplate transactions;
    @Autowired private SettlementTransactions settlementTransactions;

    @MockitoBean private SellerSanctionService sellerSanctionService;
    @MockitoBean private com.getit.account.SmsSender smsSender;

    private String buyerToken;
    private String adminToken;
    private long listingId;
    private long orderId;
    private Instant sessionStartsAt;

    @BeforeEach
    void setUp() {
        jdbcClient.sql("DELETE FROM dispute_evidence").update();
        jdbcClient.sql("DELETE FROM dispute").update();
        jdbcClient.sql("DELETE FROM cancellation_penalty").update();
        jdbcClient.sql("DELETE FROM refund").update();
        jdbcClient.sql("UPDATE financial_operation SET parent_operation_id = NULL").update();
        jdbcClient.sql("DELETE FROM financial_operation").update();
        jdbcClient.sql("DELETE FROM settlement").update();
        jdbcClient.sql("DELETE FROM `order`").update();
        jdbcClient.sql("DELETE FROM payment").update();
        jdbcClient.sql("DELETE FROM listing").update();
        jdbcClient.sql("DELETE FROM linked_account").update();
        jdbcClient.sql("DELETE FROM performance_session").update();
        jdbcClient.sql("DELETE FROM performance").update();
        jdbcClient.sql("DELETE FROM idempotency_record").update();
        jdbcClient.sql("DELETE FROM notification_delivery").update();
        jdbcClient.sql("DELETE FROM notification_channel_setting").update();
        jdbcClient.sql("DELETE FROM notification").update();
        jdbcClient.sql("DELETE FROM `user`").update();

        insertUser(BUYER, "buyer@review3.test", "구매자");
        insertUser(SELLER, "seller@review3.test", "판매자");
        insertUser(ADMIN, "admin@review3.test", "관리자");
        jdbcClient.sql("""
                INSERT INTO linked_account
                    (user_id, bank_code, account_no, holder_name, verified_at, created_at, updated_at)
                VALUES (:id, '088', '1234567890123456', '판매자', NOW(6), NOW(6), NOW(6))
                """).param("id", SELLER).update();

        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-REVIEW-3', '검증 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 3 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();
        sessionStartsAt = Instant.now().plus(3, ChronoUnit.DAYS);

        listingId = insertListing();
        Payment payment = paymentRepository.saveAndFlush(Payment.forHuman(
                listingId, BUYER, null, 105_000, 2, 3_000, "SHIPPING", 0, "review-dispute", null, null));
        orderId = orderRepository.saveAndFlush(Order.paid(
                payment.getId(), listingId, BUYER, null,
                105_000, 2, 3_000, TOTAL, "SHIPPING")).getId();

        buyerToken = tokenService.issueAccessToken(BUYER, Role.USER);
        adminToken = tokenService.issueAccessToken(ADMIN, Role.ADMIN);
    }

    @Test
    @DisplayName("BUYER_WON 판정은 조기 확정 정산을 끝내고 이체 대상에서 빼낸다")
    void buyerWonTerminatesTheEarlySettlement() throws Exception {
        // 1. 공연 전에 구매확정 — settlement REQUESTED가 만들어진다.
        markTicketSent();
        mockMvc.perform(post("/api/orders/" + orderId + "/confirm")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "review-confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement.state").value("REQUESTED"));
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();

        // 2. 이체 전(공연+24h 전)에 분쟁 접수.
        int orderVersion = orderRepository.findById(orderId).orElseThrow().getVersion();
        MockMultipartHttpServletRequestBuilder open = multipart("/api/orders/" + orderId + "/disputes");
        open.file(new MockMultipartFile("payload", "payload.json", MediaType.APPLICATION_JSON_VALUE,
                ("{\"version\":" + orderVersion
                        + ",\"reason\":\"TICKET_NOT_DELIVERED\",\"description\":\"티켓을 못 받았습니다.\"}")
                        .getBytes(StandardCharsets.UTF_8)));
        open.file(new MockMultipartFile("evidence", "seat.jpg", "image/jpeg", jpeg()));
        open.header("Authorization", "Bearer " + buyerToken);
        mockMvc.perform(open).andExpect(status().isCreated());

        long disputeId = jdbcClient.sql("SELECT id FROM dispute WHERE order_id = :id")
                .param("id", orderId).query(Long.class).single();

        // 3. BUYER_WON 판정 — 환불이 생긴다.
        int disputeVersion = jdbcClient.sql("SELECT version FROM dispute WHERE id = :id")
                .param("id", disputeId).query(Integer.class).single();
        int orderVersionAfterOpen = orderRepository.findById(orderId).orElseThrow().getVersion();
        mockMvc.perform(post("/api/admin/disputes/" + disputeId + "/resolve")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", "review-resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":%d,"orderVersion":%d,"resolution":"BUYER_WON","note":"확인"}
                                """.formatted(disputeVersion, orderVersionAfterOpen)))
                .andExpect(status().isOk());

        assertThat(refundRepository.findByOrderId(orderId)).isPresent();
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.REFUND_PENDING);

        // 4. 정산 행 자체가 끝나 있어야 한다. REQUESTED로 남으면 다음에 질의를 고칠 때
        //    또 살아난다.
        Settlement after = settlementRepository.findById(settlement.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(SettlementStatus.FAILED);
        // 이체를 발행하지 않았다는 표시. 이 값이 있으면 돈이 이미 나갔다는 뜻이다.
        assertThat(after.getProviderRequestStartedAt()).isNull();

        // 5. 공연 +25시간 시점의 이체 스캔이 집으면 환불과 정산이 둘 다 나간다.
        List<Settlement> transferable =
                settlementRepository.findTransferable(sessionStartsAt.plus(25, ChronoUnit.HOURS), 50);
        assertThat(transferable).extracting(Settlement::getId).doesNotContain(settlement.getId());
    }

    @Test
    @DisplayName("SELLER_WON은 정산을 그대로 두고 이체 대상으로 남긴다")
    void sellerWonKeepsTheSettlement() throws Exception {
        markTicketSent();
        mockMvc.perform(post("/api/orders/" + orderId + "/confirm")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "seller-won-confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1}"))
                .andExpect(status().isOk());
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();

        long disputeId = openDispute();
        resolve(disputeId, "SELLER_WON");

        assertThat(refundRepository.findByOrderId(orderId)).isEmpty();
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CONFIRMED);
        assertThat(settlementRepository.findById(settlement.getId()).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.REQUESTED);
        assertThat(settlementRepository.findTransferable(
                        sessionStartsAt.plus(25, ChronoUnit.HOURS), 50))
                .extracting(Settlement::getId).contains(settlement.getId());
    }

    @Test
    @DisplayName("분쟁이 열린 주문의 정산은 이체 선점이 0이다 — 스캔이 분쟁 전에 집었어도 이체가 나가지 않는다 (ESCROW-STATE-006)")
    void transferClaimRefusesDisputedOrder() throws Exception {
        confirmEarly();
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();
        openDispute();

        // 스캔이 분쟁 전에 이 정산을 집었다고 치고 바로 선점·발행 준비로 들어간다.
        assertThat(settlementTransactions.prepareAndStart(settlement.getId())).isNull();
        // 호출자의 잠금 없이 선점 문장만 불려도 분쟁 중인 주문은 가져가지 않는다.
        Integer claimed = transactions.execute(tx -> settlementRepository.claimForTransfer(
                settlement.getId(), settlement.getLinkedAccountId(), Instant.now()));

        assertThat(claimed).isZero();
        assertThat(settlementRepository.findById(settlement.getId()).orElseThrow().getProviderRequestStartedAt())
                .isNull();
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM financial_operation WHERE owner_type = 'SETTLEMENT'")
                .query(Long.class).single()).isZero();
    }

    @Test
    @DisplayName("이체 선점이 커밋되기를 기다렸다가 판단한다 — 선점과 겹친 분쟁 접수는 409 SETTLEMENT_ALREADY_TRANSFERRED")
    void disputeWaitsForInFlightTransferClaim() throws Exception {
        confirmEarly();
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();
        CountDownLatch claimed = new CountDownLatch(1);
        CompletableFuture<Void> transfer = CompletableFuture.runAsync(() -> transactions.executeWithoutResult(tx -> {
            jdbcClient.sql("UPDATE settlement SET provider_request_started_at = UTC_TIMESTAMP(6) WHERE id = :id")
                    .param("id", settlement.getId()).update();
            claimed.countDown();
            sleep(Duration.ofMillis(800));
        }));
        assertThat(claimed.await(10, TimeUnit.SECONDS)).isTrue();

        int orderVersion = orderRepository.findById(orderId).orElseThrow().getVersion();
        mockMvc.perform(disputeRequest(orderVersion))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SETTLEMENT_ALREADY_TRANSFERRED"));
        transfer.get(10, TimeUnit.SECONDS);

        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM dispute").query(Long.class).single()).isZero();
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    }

    @Test
    @DisplayName("이체가 이미 나간 정산에 BUYER_WON이 내려지면 환불을 자동으로 보내지 않고 관리자 확인으로 넘긴다")
    void buyerWonAfterTransferHoldsRefundForReview() throws Exception {
        confirmEarly();
        Settlement settlement = settlementRepository.findByOrderId(orderId).orElseThrow();
        long disputeId = openDispute();
        // 예전 경합으로 이미 남은 조합 — 분쟁이 열린 채 이체가 나갔다.
        jdbcClient.sql("UPDATE settlement SET provider_request_started_at = UTC_TIMESTAMP(6) WHERE id = :id")
                .param("id", settlement.getId()).update();

        resolve(disputeId, "BUYER_WON");

        assertThat(refundRepository.findByOrderId(orderId).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.REVIEW_REQUIRED);
        assertThat(settlementRepository.findById(settlement.getId()).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.REVIEW_REQUIRED);
    }

    private void confirmEarly() throws Exception {
        markTicketSent();
        mockMvc.perform(post("/api/orders/" + orderId + "/confirm")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "early-confirm-" + orderId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1}"))
                .andExpect(status().isOk());
    }

    private MockMultipartHttpServletRequestBuilder disputeRequest(int orderVersion) {
        MockMultipartHttpServletRequestBuilder open = multipart("/api/orders/" + orderId + "/disputes");
        open.file(new MockMultipartFile("payload", "payload.json", MediaType.APPLICATION_JSON_VALUE,
                ("{\"version\":" + orderVersion
                        + ",\"reason\":\"TICKET_NOT_DELIVERED\",\"description\":\"티켓을 못 받았습니다.\"}")
                        .getBytes(StandardCharsets.UTF_8)));
        open.file(new MockMultipartFile("evidence", "seat.jpg", "image/jpeg", jpeg()));
        open.header("Authorization", "Bearer " + buyerToken);
        return open;
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private long openDispute() throws Exception {
        int orderVersion = orderRepository.findById(orderId).orElseThrow().getVersion();
        MockMultipartHttpServletRequestBuilder open = multipart("/api/orders/" + orderId + "/disputes");
        open.file(new MockMultipartFile("payload", "payload.json", MediaType.APPLICATION_JSON_VALUE,
                ("{\"version\":" + orderVersion
                        + ",\"reason\":\"TICKET_NOT_DELIVERED\",\"description\":\"티켓을 못 받았습니다.\"}")
                        .getBytes(StandardCharsets.UTF_8)));
        open.file(new MockMultipartFile("evidence", "seat.jpg", "image/jpeg", jpeg()));
        open.header("Authorization", "Bearer " + buyerToken);
        mockMvc.perform(open).andExpect(status().isCreated());
        return jdbcClient.sql("SELECT id FROM dispute WHERE order_id = :id")
                .param("id", orderId).query(Long.class).single();
    }

    private void resolve(long disputeId, String resolution) throws Exception {
        int disputeVersion = jdbcClient.sql("SELECT version FROM dispute WHERE id = :id")
                .param("id", disputeId).query(Integer.class).single();
        int orderVersion = orderRepository.findById(orderId).orElseThrow().getVersion();
        mockMvc.perform(post("/api/admin/disputes/" + disputeId + "/resolve")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", "resolve-" + resolution)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":%d,"orderVersion":%d,"resolution":"%s","note":"확인"}
                                """.formatted(disputeVersion, orderVersion, resolution)))
                .andExpect(status().isOk());
    }

    private static byte[] jpeg() {
        byte[] bytes = new byte[64];
        bytes[0] = (byte) 0xFF;
        bytes[1] = (byte) 0xD8;
        bytes[2] = (byte) 0xFF;
        return bytes;
    }

    private long insertListing() {
        jdbcClient.sql("""
                        INSERT INTO listing
                            (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                             zone, row_no, seat_numbers, seller_attested_adjacent, delivery,
                             price, face_value, status, created_at, updated_at)
                        VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                                'A', '12', '[5,7]', TRUE, '["SHIPPING"]',
                                105000, 105000, 'SOLD', NOW(6), NOW(6))
                        """)
                .param("seller", SELLER).param("session", SESSION).update();
        return jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                        INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                        VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                        """)
                .param("id", id).param("email", email).param("nickname", nickname).update();
    }

    /** 구매확정은 티켓 전달 기록 뒤에만 열린다. */
    private void markTicketSent() {
        jdbcClient.sql("UPDATE `order` SET status = 'TICKET_SENT', version = 1 WHERE id = :id")
                .param("id", orderId).update();
    }
}
