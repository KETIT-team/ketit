package com.getit.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import com.getit.refund.CancellationPenaltyRepository;
import com.getit.refund.RefundCause;
import com.getit.refund.RefundRepository;
import com.getit.settlement.SettlementRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.JSONAssert;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 주문 상태 전이의 계약. 정본은 docs/api/trade-api.md §4와 {@code ESCROW-STATE-001~009}다.
 *
 * <p><b>여덟 개의 화살표가 전부라는 것</b>을 확인하는 것이 이 테스트의 목적이다. 문서에 없는
 * 전이는 전부 409여야 한다({@code ESCROW-STATE-008}).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class OrderStateApiTest {

    private static final long BUYER = 5001L;
    private static final long SELLER = 5002L;
    private static final long OUTSIDER = 5003L;
    private static final long PERFORMANCE = 5101L;
    private static final long SESSION = 5201L;
    private static final int TOTAL = 213_000;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private SettlementRepository settlementRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private CancellationPenaltyRepository penaltyRepository;

    private String buyerToken;
    private String sellerToken;
    private String outsiderToken;
    private long listingId;
    private long orderId;

    @BeforeEach
    void setUp() {
        insertUser(BUYER, "buyer@getit.test", "구매자");
        insertUser(SELLER, "seller@getit.test", "판매자");
        insertUser(OUTSIDER, "third@getit.test", "제삼자");
        insertVerifiedAccount(SELLER);

        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-ORDER', '주문 테스트 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 3 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();

        listingId = insertListing();
        orderId = insertPaidOrder();

        buyerToken = tokenService.issueAccessToken(BUYER, Role.USER);
        sellerToken = tokenService.issueAccessToken(SELLER, Role.USER);
        outsiderToken = tokenService.issueAccessToken(OUTSIDER, Role.USER);
    }

    // ---- 조회 -----------------------------------------------------------

    @Test
    @DisplayName("스탠딩 주문은 좌석 번호 대신 입장번호를 싣는다")
    void standingOrderCarriesEntryNumbers() throws Exception {
        jdbcClient.sql("""
                UPDATE listing SET seat_type = 'STANDING', floor = NULL, row_no = NULL, seat_numbers = NULL,
                       seller_attested_adjacent = FALSE, entry_no = '[12,13]'
                WHERE id = :id
                """).param("id", listingId).update();

        // 입장번호가 없으면 구매자는 산 티켓의 자리를 주문 화면에서 확인할 수 없다.
        mockMvc.perform(get("/api/orders/" + orderId).header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listing.seatType").value("STANDING"))
                .andExpect(jsonPath("$.listing.entryNo[0]").value(12))
                .andExpect(jsonPath("$.listing.entryNo[1]").value(13));
    }

    @Test
    @DisplayName("당사자만 볼 수 있고 제삼자는 403이다")
    void onlyPartiesCanRead() throws Exception {
        mockMvc.perform(get("/api/orders/" + orderId).header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unitPrice").value(105_000))
                .andExpect(jsonPath("$.totalAmount").value(TOTAL))
                .andExpect(jsonPath("$.listing.seatNumbers[0]").value(5))
                .andExpect(jsonPath("$.autoConfirmAt").exists());

        mockMvc.perform(get("/api/orders/" + orderId).header("Authorization", "Bearer " + outsiderToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(get("/api/orders/999999").header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
    }

    @Test
    @DisplayName("허용 다음 행동이 역할로 갈리고 구매자에게는 CANCEL이 없다")
    void allowedActionsAreRoleFiltered() throws Exception {
        mockMvc.perform(get("/api/orders/" + orderId).header("Authorization", "Bearer " + buyerToken))
                .andExpect(jsonPath("$.allowedActions", org.hamcrest.Matchers.containsInAnyOrder(
                        "MARK_TICKET_RECEIVED", "OPEN_DISPUTE")));

        mockMvc.perform(get("/api/orders/" + orderId).header("Authorization", "Bearer " + sellerToken))
                .andExpect(jsonPath("$.allowedActions", org.hamcrest.Matchers.containsInAnyOrder(
                        "MARK_TICKET_SENT", "CANCEL")));
    }

    @Test
    @DisplayName("제공자 식별자는 어떤 역할에도 노출되지 않는다")
    void providerIdentifiersAreNeverExposed() throws Exception {
        String body = mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body)
                .doesNotContain("providerOrderId")
                .doesNotContain("providerPaymentKey")
                .doesNotContain("providerIdempotencyKey")
                .doesNotContain("institutionTxId")
                .doesNotContain("billingKey");
    }

    // ---- 발송 표시 --------------------------------------------------------

    @Test
    @DisplayName("판매자만 발송 표시를 할 수 있고 확정 시각은 바뀌지 않는다")
    void ticketSent() throws Exception {
        String before = autoConfirmAt(buyerToken);

        mockMvc.perform(post("/api/orders/" + orderId + "/ticket-sent")
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("TICKET_SENT"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.autoConfirmAt").value(before));

        // 이행 표시일 뿐이라 정산을 만들지 않는다.
        assertThat(settlementRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("구매자는 발송 표시를 할 수 없다")
    void buyerCannotMarkTicketSent() throws Exception {
        mockMvc.perform(post("/api/orders/" + orderId + "/ticket-sent")
                        .header("Authorization", "Bearer " + buyerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("구매자는 실제 수령을 확인해 판매자 전달 버튼 누락을 보완할 수 있다")
    void ticketReceivedByBuyer() throws Exception {
        mockMvc.perform(post("/api/orders/" + orderId + "/ticket-received")
                        .header("Authorization", "Bearer " + buyerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("TICKET_SENT"))
                .andExpect(jsonPath("$.version").value(1));

        mockMvc.perform(get("/api/orders/" + orderId).header("Authorization", "Bearer " + buyerToken))
                .andExpect(jsonPath("$.allowedActions", org.hamcrest.Matchers.containsInAnyOrder(
                        "CONFIRM", "OPEN_DISPUTE")));
    }

    @Test
    @DisplayName("version이 없으면 400, 어긋나면 409다")
    void versionRules() throws Exception {
        mockMvc.perform(post("/api/orders/" + orderId + "/ticket-sent")
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERSION_REQUIRED"));

        mockMvc.perform(post("/api/orders/" + orderId + "/ticket-sent")
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":9}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.PAID);
    }

    // ---- 구매확정 ---------------------------------------------------------

    @Test
    @DisplayName("구매확정은 주문과 정산을 한 트랜잭션에 만든다")
    void confirmCreatesSettlement() throws Exception {
        jdbcClient.sql("UPDATE `order` SET status = 'TICKET_SENT', version = 1 WHERE id = :id")
                .param("id", orderId).update();

        mockMvc.perform(confirm("confirm-1", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.settlement.state").value("REQUESTED"))
                .andExpect(jsonPath("$.settlement.amount").value(TOTAL));
        // 정산 이체 전에는 확정 뒤에도 분쟁을 열 수 있다. 확정 응답에는 allowedActions가 없어 상세로 본다.
        mockMvc.perform(get("/api/orders/" + orderId).header("Authorization", "Bearer " + buyerToken))
                .andExpect(jsonPath("$.allowedActions", org.hamcrest.Matchers.contains("OPEN_DISPUTE")));

        assertThat(settlementRepository.findByOrderId(orderId)).isPresent()
                .get().satisfies(s -> {
                    assertThat(s.getAmount()).isEqualTo(TOTAL);
                    assertThat(s.getSellerId()).isEqualTo(SELLER);
                    // 이체는 아직 나가지 않았다. 실행은 S15P21B105-49다.
                    assertThat(s.getProviderRequestStartedAt()).isNull();
                    assertThat(s.getInstitutionTxId()).hasSize(20);
                });
    }

    @Test
    @DisplayName("TICKET_SENT에서도 확정할 수 있다")
    void confirmFromTicketSent() throws Exception {
        jdbcClient.sql("UPDATE `order` SET status = 'TICKET_SENT', version = 1 WHERE id = :id")
                .param("id", orderId).update();

        mockMvc.perform(confirm("confirm-2", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    @Test
    @DisplayName("판매자는 확정할 수 없고, 티켓 전달 전과 확정된 주문은 확정되지 않는다")
    void confirmOwnershipAndTerminality() throws Exception {
        mockMvc.perform(post("/api/orders/" + orderId + "/confirm")
                        .header("Authorization", "Bearer " + sellerToken)
                        .header("Idempotency-Key", "confirm-seller")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(confirm("confirm-before-ticket-sent", 0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_MUTABLE"));

        jdbcClient.sql("UPDATE `order` SET status = 'TICKET_SENT', version = 1 WHERE id = :id")
                .param("id", orderId).update();
        mockMvc.perform(confirm("confirm-3", 1)).andExpect(status().isOk());
        mockMvc.perform(confirm("confirm-4", 2))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_MUTABLE"));
    }

    @Test
    @DisplayName("열린 분쟁이 있으면 확정이 막힌다")
    void openDisputeBlocksConfirm() throws Exception {
        // dispute에 buyer_id 컬럼이 없다 — 제기자는 order.buyer_id로 결정된다(ERD §3).
        jdbcClient.sql("""
                        INSERT INTO dispute (order_id, reason, description, status, created_at, updated_at)
                        VALUES (:orderId, 'FALSE_ADJACENCY', '설명', 'OPEN', NOW(6), NOW(6))
                        """)
                .param("orderId", orderId).update();

        jdbcClient.sql("UPDATE `order` SET status = 'TICKET_SENT', version = 1 WHERE id = :id")
                .param("id", orderId).update();

        mockMvc.perform(confirm("confirm-disputed", 1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_DISPUTED"));

        assertThat(settlementRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("같은 키의 재요청은 두 번째 정산을 만들지 않는다")
    void confirmIsIdempotent() throws Exception {
        jdbcClient.sql("UPDATE `order` SET status = 'TICKET_SENT', version = 1 WHERE id = :id")
                .param("id", orderId).update();
        mockMvc.perform(confirm("confirm-idem", 1)).andExpect(status().isOk());
        mockMvc.perform(confirm("confirm-idem", 1)).andExpect(status().isOk());

        assertThat(settlementRepository.findAll()).hasSize(1);
    }

    // ---- 판매자 취소 -------------------------------------------------------

    @Test
    @DisplayName("판매자 취소는 환불과 페널티를 함께 만들고 주문을 REFUND_PENDING으로 둔다")
    void sellerCancel() throws Exception {
        mockMvc.perform(cancel("cancel-1", 0, "좌석 중복 판매로 이행이 불가합니다."))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REFUND_PENDING"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.refund.state").value("REQUESTED"))
                .andExpect(jsonPath("$.refund.cause").value("SELLER_CANCEL"))
                .andExpect(jsonPath("$.refund.amount").value(TOTAL))
                // floor(213000 × 0.1)
                .andExpect(jsonPath("$.penalty.amount").value(21_300))
                .andExpect(jsonPath("$.penalty.status").value("REQUESTED"));

        assertThat(refundRepository.findByOrderId(orderId)).isPresent()
                .get().satisfies(r -> {
                    assertThat(r.getCause()).isEqualTo(RefundCause.SELLER_CANCEL);
                    // 취소 호출은 아직 나가지 않았다. 멱등키만 커밋돼 있다.
                    assertThat(r.getProviderIdempotencyKey()).isNotNull();
                    assertThat(r.getProviderCancelKey()).isNull();
                });
        assertThat(penaltyRepository.findByOrderId(orderId)).isPresent();
    }

    @Test
    @DisplayName("구매자에게는 취소 경로가 없다 — 변심 취소는 기능 자체가 없다")
    void buyerCannotCancel() throws Exception {
        mockMvc.perform(post("/api/orders/" + orderId + "/cancel")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "cancel-buyer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"reason\":\"단순 변심\"}"))
                .andExpect(status().isForbidden());

        assertThat(refundRepository.findAll()).isEmpty();
        assertThat(penaltyRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("응답을 못 받고 같은 키로 다시 취소해도 환불과 페널티는 하나다 (ESCROW-PT-001)")
    void cancelIsIdempotent() throws Exception {
        String first = mockMvc.perform(cancel("cancel-idem", 0, "좌석이 겹쳤습니다."))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String again = mockMvc.perform(cancel("cancel-idem", 0, "좌석이 겹쳤습니다."))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // 저장한 답은 MySQL JSON 컬럼을 거쳐 필드 순서가 바뀐다. 내용으로 견준다.
        JSONAssert.assertEquals(first, again, true);
        assertThat(refundRepository.findAll()).hasSize(1);
        assertThat(penaltyRepository.findAll()).hasSize(1);
    }

    @Test
    @DisplayName("보냄·받음을 다시 누르면 409이고 상대에게 알림이 한 번 더 가지 않는다")
    void repeatedTicketMarksChangeNothing() throws Exception {
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(mark("ticket-sent", sellerToken))
                    .andExpect(i == 0 ? status().isOk() : status().isConflict());
        }
        mockMvc.perform(mark("ticket-received", buyerToken)).andExpect(status().isConflict());

        Order order = orderRepository.findById(orderId).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.TICKET_SENT);
        assertThat(order.getVersion()).isEqualTo(1);
        assertThat(jdbcClient.sql("SELECT type FROM notification").query(String.class).list())
                .containsExactly("ORDER_TICKET_SENT");
    }

    @Test
    @DisplayName("거래 당사자가 아니거나 상대편이면 주문을 움직일 수 없다 (ACC-AUTH-004)")
    void onlyTheRightPartyMovesTheOrder() throws Exception {
        mockMvc.perform(mark("ticket-received", sellerToken)).andExpect(status().isForbidden());
        for (String action : java.util.List.of("ticket-sent", "ticket-received", "confirm", "cancel")) {
            mockMvc.perform(post("/api/orders/" + orderId + "/" + action)
                            .header("Authorization", "Bearer " + outsiderToken)
                            .header("Idempotency-Key", "outsider-" + action)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(action.equals("cancel") ? "{\"version\":0,\"reason\":\"x\"}" : "{\"version\":0}"))
                    .andExpect(status().isForbidden());
        }
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus()).isEqualTo(OrderStatus.PAID);
    }

    @Test
    @DisplayName("티켓 전송 이후에는 취소할 수 없다")
    void cannotCancelAfterTicketSent() throws Exception {
        jdbcClient.sql("UPDATE `order` SET status = 'TICKET_SENT', version = 1 WHERE id = :id")
                .param("id", orderId).update();

        mockMvc.perform(cancel("cancel-late", 1, "사정이 생겼습니다."))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_CANCELLABLE"));

        assertThat(refundRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("취소 사유가 없으면 422다")
    void cancelRequiresReason() throws Exception {
        mockMvc.perform(cancel("cancel-noreason", 0, "  "))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='REASON_INVALID')]").exists());
    }

    @Test
    @DisplayName("문서에 없는 전이는 전부 409다")
    void undocumentedTransitionsAreConflicts() throws Exception {
        // CONFIRMED에서 나가는 사람 명령은 없다.
        jdbcClient.sql("UPDATE `order` SET status = 'CONFIRMED', version = 2 WHERE id = :id")
                .param("id", orderId).update();

        mockMvc.perform(post("/api/orders/" + orderId + "/ticket-sent")
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":2}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_MUTABLE"));

        mockMvc.perform(cancel("cancel-confirmed", 2, "이제 와서 취소"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_CANCELLABLE"));

        // REFUNDED도 마찬가지다.
        jdbcClient.sql("UPDATE `order` SET status = 'REFUNDED', version = 3 WHERE id = :id")
                .param("id", orderId).update();
        mockMvc.perform(confirm("confirm-refunded", 3))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_MUTABLE"));
    }

    // ---- 도우미 -----------------------------------------------------------

    private MockHttpServletRequestBuilder mark(String action, String token) {
        return post("/api/orders/" + orderId + "/" + action)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":0}");
    }

    private MockHttpServletRequestBuilder confirm(String key, int version) {
        return post("/api/orders/" + orderId + "/confirm")
                .header("Authorization", "Bearer " + buyerToken)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":" + version + "}");
    }

    private MockHttpServletRequestBuilder cancel(String key, int version, String reason) {
        return post("/api/orders/" + orderId + "/cancel")
                .header("Authorization", "Bearer " + sellerToken)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":%d,\"reason\":\"%s\"}".formatted(version, reason));
    }

    private String autoConfirmAt(String token) throws Exception {
        String body = mockMvc.perform(get("/api/orders/" + orderId).header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getContentAsString();
        return body.replaceAll(".*\"autoConfirmAt\"\\s*:\\s*\"([^\"]+)\".*", "$1");
    }

    private long insertPaidOrder() {
        Payment payment = paymentRepository.saveAndFlush(Payment.forHuman(
                listingId, BUYER, null, 105_000, 2, 3_000, "SHIPPING", 0, "order-state-test", null, null));
        Order order = orderRepository.saveAndFlush(Order.paid(
                payment.getId(), listingId, BUYER, null,
                105_000, 2, 3_000, TOTAL, "SHIPPING"));
        return order.getId();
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

    private void insertVerifiedAccount(long userId) {
        jdbcClient.sql("""
                        INSERT INTO linked_account
                            (user_id, bank_code, account_no, holder_name, verified_at, created_at, updated_at)
                        VALUES (:id, '088', '1234567890123456', '판매자', NOW(6), NOW(6), NOW(6))
                        """)
                .param("id", userId).update();
    }
}
