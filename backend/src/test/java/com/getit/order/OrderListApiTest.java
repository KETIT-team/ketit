package com.getit.order;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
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
 * 주문 목록 두 개의 계약. 정본은 docs/api/order-api.md §3이다.
 *
 * <p>가장 중요한 것은 <b>남의 주문이 섞이지 않는 것</b>이다. 목록은 소유 조건이 조회 자체에
 * 들어 있어서, 잘못되면 403이 아니라 조용히 남의 데이터가 보인다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class OrderListApiTest {

    private static final long BUYER = 4001L;
    private static final long OTHER_BUYER = 4002L;
    private static final long SELLER = 4003L;
    private static final long OTHER_SELLER = 4004L;
    private static final long PERFORMANCE = 4101L;
    private static final long SESSION = 4201L;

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

    private String buyerToken;
    private String sellerToken;
    private long mineId;
    private long othersId;

    @BeforeEach
    void setUp() {
        jdbcClient.sql("DELETE FROM dispute").update();
        jdbcClient.sql("DELETE FROM settlement").update();
        jdbcClient.sql("DELETE FROM refund").update();
        jdbcClient.sql("DELETE FROM `order`").update();
        jdbcClient.sql("DELETE FROM payment").update();
        jdbcClient.sql("DELETE FROM listing").update();
        jdbcClient.sql("DELETE FROM linked_account").update();
        jdbcClient.sql("DELETE FROM performance_session").update();
        jdbcClient.sql("DELETE FROM performance").update();
        jdbcClient.sql("DELETE FROM notification").update();
        jdbcClient.sql("DELETE FROM `user`").update();

        insertUser(BUYER, "buyer@getit.test", "구매자");
        insertUser(OTHER_BUYER, "buyer2@getit.test", "다른구매자");
        insertUser(SELLER, "seller@getit.test", "판매자");
        insertUser(OTHER_SELLER, "seller2@getit.test", "다른판매자");

        jdbcClient.sql("""
                INSERT INTO performance
                    (id, kopis_id, title, venue_name, poster_url, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-LIST', '2026 서울 재즈 페스티벌', '올림픽공원 88잔디마당',
                        'https://cdn.example.org/poster/101.jpg',
                        '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 3 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();

        mineId = insertOrder(SELLER, BUYER);
        othersId = insertOrder(OTHER_SELLER, OTHER_BUYER);

        buyerToken = tokenService.issueAccessToken(BUYER, Role.USER);
        sellerToken = tokenService.issueAccessToken(SELLER, Role.USER);
    }

    // ---- 소유 격리 --------------------------------------------------------

    @Test
    @DisplayName("구매자 목록에는 본인 주문만 나온다")
    void buyerSeesOnlyOwnOrders() throws Exception {
        mockMvc.perform(get("/api/orders").header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(mineId))
                .andExpect(jsonPath("$.items[0].sellerId").value(SELLER))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("판매자 목록에는 자기 매물의 주문만 나온다 — listing.seller_id 조인이다")
    void sellerSeesOnlyOwnListingOrders() throws Exception {
        mockMvc.perform(get("/api/seller/orders").header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(mineId))
                .andExpect(jsonPath("$.items[0].buyerId").value(BUYER));
    }

    @Test
    @DisplayName("인증 없이는 401이다")
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/seller/orders")).andExpect(status().isUnauthorized());
    }

    // ---- 노출 필드 --------------------------------------------------------

    @Test
    @DisplayName("구매자 항목은 공연 정보를 담고 정산 상태는 담지 않는다")
    void buyerItemShape() throws Exception {
        mockMvc.perform(get("/api/orders").header("Authorization", "Bearer " + buyerToken))
                .andExpect(jsonPath("$.items[0].listing.performanceTitle")
                        .value("2026 서울 재즈 페스티벌"))
                .andExpect(jsonPath("$.items[0].listing.posterUrl").exists())
                .andExpect(jsonPath("$.items[0].listing.venueName").value("올림픽공원 88잔디마당"))
                .andExpect(jsonPath("$.items[0].unitPrice").value(105_000))
                .andExpect(jsonPath("$.items[0].totalAmount").value(213_000))
                .andExpect(jsonPath("$.items[0].paymentState").value("PAID"))
                // 정산은 판매자의 것이다.
                .andExpect(jsonPath("$.items[0].settlementState").doesNotExist())
                // 자동확정 시각과 분쟁 기한은 같은 값이다.
                .andExpect(jsonPath("$.items[0].disputableUntil")
                        .value(org.hamcrest.Matchers.notNullValue()));
    }

    @Test
    @DisplayName("판매자 항목에는 환불 상태가 없다")
    void sellerItemHidesRefund() throws Exception {
        mockMvc.perform(get("/api/seller/orders").header("Authorization", "Bearer " + sellerToken))
                .andExpect(jsonPath("$.items[0].settlementState").doesNotExist())
                .andExpect(jsonPath("$.items[0].refundState").doesNotExist())
                .andExpect(jsonPath("$.items[0].listing.status").value("SOLD"));
    }

    @Test
    @DisplayName("허용 다음 행동이 역할로 갈리고 구매자에게 CANCEL이 없다")
    void allowedActionsAreRoleFiltered() throws Exception {
        mockMvc.perform(get("/api/orders").header("Authorization", "Bearer " + buyerToken))
                .andExpect(jsonPath("$.items[0].allowedActions",
                        org.hamcrest.Matchers.containsInAnyOrder("MARK_TICKET_RECEIVED", "OPEN_DISPUTE")));

        mockMvc.perform(get("/api/seller/orders").header("Authorization", "Bearer " + sellerToken))
                .andExpect(jsonPath("$.items[0].allowedActions",
                        org.hamcrest.Matchers.containsInAnyOrder("MARK_TICKET_SENT", "CANCEL")));
    }

    @Test
    @DisplayName("확정된 주문도 기한 전이고 이체가 안 나갔으면 분쟁을 열 수 있다")
    void confirmedStillDisputable() throws Exception {
        jdbcClient.sql("UPDATE `order` SET status = 'CONFIRMED' WHERE id = :id")
                .param("id", mineId).update();

        mockMvc.perform(get("/api/orders").header("Authorization", "Bearer " + buyerToken))
                .andExpect(jsonPath("$.items[0].allowedActions[0]").value("OPEN_DISPUTE"))
                .andExpect(jsonPath("$.items[0].allowedActions.length()").value(1));

        // 판매자에게는 CONFIRMED에서 할 수 있는 것이 없다.
        mockMvc.perform(get("/api/seller/orders").header("Authorization", "Bearer " + sellerToken))
                .andExpect(jsonPath("$.items[0].allowedActions").isEmpty());
    }

    @Test
    @DisplayName("열린 분쟁이 있으면 구매확정 버튼이 사라진다")
    void openDisputeRemovesConfirm() throws Exception {
        jdbcClient.sql("""
                        INSERT INTO dispute (order_id, reason, description, status, created_at, updated_at)
                        VALUES (:id, 'FALSE_ADJACENCY', '설명', 'OPEN', NOW(6), NOW(6))
                        """)
                .param("id", mineId).update();

        mockMvc.perform(get("/api/orders").header("Authorization", "Bearer " + buyerToken))
                .andExpect(jsonPath("$.items[0].disputeStatus").value("OPEN"))
                .andExpect(jsonPath("$.items[0].allowedActions").isEmpty());
    }

    // ---- 필터와 페이지네이션 -------------------------------------------------

    @Test
    @DisplayName("상태 필터는 콤마로 여러 개를 받는다")
    void statusFilter() throws Exception {
        long second = insertOrder(SELLER, BUYER);
        jdbcClient.sql("UPDATE `order` SET status = 'CONFIRMED' WHERE id = :id")
                .param("id", second).update();

        mockMvc.perform(get("/api/orders?status=PAID").header("Authorization", "Bearer " + buyerToken))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(mineId));

        mockMvc.perform(get("/api/orders?status=PAID,CONFIRMED")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    @DisplayName("알 수 없는 상태는 400이 아니라 422다")
    void unknownStatusIs422() throws Exception {
        mockMvc.perform(get("/api/orders?status=SHIPPED").header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("스키마에 없는 쿼리 파라미터는 400이다 — 조용히 무시하지 않는다")
    void unknownQueryParameterIs400() throws Exception {
        mockMvc.perform(get("/api/orders?sellerId=9999").header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    @DisplayName("limit 초과는 422, 해석 불가한 커서는 400이다")
    void pagingValidation() throws Exception {
        mockMvc.perform(get("/api/orders?limit=101").header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isUnprocessableEntity());

        mockMvc.perform(get("/api/orders?cursor=not-a-cursor")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    @DisplayName("커서로 다음 페이지를 이어 읽고 항목이 겹치지 않는다")
    void cursorPaging() throws Exception {
        long second = insertOrder(SELLER, BUYER);

        String first = mockMvc.perform(get("/api/orders?limit=1")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.items.length()").value(1))
                // 최신순이므로 나중에 만든 주문이 먼저다.
                .andExpect(jsonPath("$.items[0].id").value(second))
                .andReturn().getResponse().getContentAsString();

        String cursor = first.replaceAll(".*\"nextCursor\"\\s*:\\s*\"([^\"]+)\".*", "$1");

        mockMvc.perform(get("/api/orders?limit=1&cursor=" + cursor)
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(jsonPath("$.items[0].id").value(mineId))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    // ---- 도우미 -----------------------------------------------------------

    private long insertOrder(long sellerId, long buyerId) {
        long listingId = insertListing(sellerId);
        Payment payment = paymentRepository.saveAndFlush(Payment.forHuman(
                listingId, buyerId, null, 105_000, 2, 3_000, "SHIPPING", 0,
                "order-list-" + listingId, null, null));
        // saveAndFlush가 자기 트랜잭션을 닫고 돌아오므로 엔티티는 detached다.
        // 여기서 succeed()를 불러도 반영되지 않아 SQL로 직접 옮긴다.
        jdbcClient.sql("UPDATE payment SET status = 'SUCCEEDED' WHERE id = :id")
                .param("id", payment.getId()).update();

        return orderRepository.saveAndFlush(Order.paid(
                payment.getId(), listingId, buyerId, null,
                105_000, 2, 3_000, 213_000, "SHIPPING")).getId();
    }

    private long insertListing(long sellerId) {
        jdbcClient.sql("""
                        INSERT INTO listing
                            (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                             seat_numbers, seller_attested_adjacent, delivery, price, face_value,
                             status, created_at, updated_at)
                        VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                                '[5,7]', TRUE, '["SHIPPING"]', 105000, 105000, 'SOLD', NOW(6), NOW(6))
                        """)
                .param("seller", sellerId).param("session", SESSION).update();
        return jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                        INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                        VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                        """)
                .param("id", id).param("email", email).param("nickname", nickname).update();
    }
}
