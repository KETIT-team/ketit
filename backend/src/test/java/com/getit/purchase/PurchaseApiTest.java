package com.getit.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.billing.PaymentInProgressReader;
import com.getit.common.error.ApiException;
import com.getit.common.time.Utc;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ChatRoomService;
import com.getit.contract.PointService;
import com.getit.contract.PriceOfferService;
import com.getit.contract.ProviderOutcome;
import com.getit.order.OrderRepository;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import com.getit.payment.PaymentStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 수동구매·제안가 결제의 계약. 정본은 docs/api/trade-api.md §4다.
 *
 * <p>실제 MySQL(Testcontainers)에서 돈다 — 매물 행 잠금과 {@code ux_order_listing}이 이 경로의
 * 마지막 방어선이라 H2로는 검증되지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class PurchaseApiTest {

    private static final long BUYER = 6001L;
    private static final long SELLER = 6002L;
    private static final long PERFORMANCE = 6101L;
    private static final long SESSION = 6201L;
    private static final int UNIT_PRICE = 100_000;
    private static final int DUTCH_START_PRICE = 150_000;
    private static final int DUTCH_STEP = 10_000;
    /** 60분 간격으로 두 틱 내려간 값. {@code insertDutchListing}의 기산시각과 짝이다. */
    private static final int DUTCH_TICK_PRICE = DUTCH_START_PRICE - 2 * DUTCH_STEP;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private PurchaseClaimService purchaseClaimService;

    @Autowired
    private OrderRepository orderRepository;

    /** {@code AP-PAY-002}가 카드 교체를 막을 때 보는 바로 그 판정이다. */
    @Autowired
    private PaymentInProgressReader paymentInProgressReader;

    @MockitoBean
    private CardPaymentGateway cardPaymentGateway;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    private com.getit.matching.ListingMatchingService listingMatchingService;

    @MockitoBean
    private ChatRoomService chatRoomService;

    @MockitoBean
    private PointService pointService;

    @MockitoBean
    private PriceOfferService priceOfferService;

    private String buyerToken;
    private String sellerToken;
    private long listingId;

    @BeforeEach
    void setUp() {
        insertUser(BUYER, "buyer@getit.test", "구매자", 0);
        insertUser(SELLER, "seller@getit.test", "판매자", 0);
        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-BUY', '구매 테스트 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 30 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();

        listingId = insertListing("AVAILABLE", null);
        buyerToken = tokenService.issueAccessToken(BUYER, Role.USER);
        sellerToken = tokenService.issueAccessToken(SELLER, Role.USER);
    }

    // ---- 성공 -----------------------------------------------------------

    @Test
    @DisplayName("승인이 성공하면 201이고 주문·채팅방이 함께 생긴다")
    void successCreatesOrderAndChatRoom() throws Exception {
        confirmSucceeds();

        mockMvc.perform(purchase(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderStatus").value("PAID"))
                .andExpect(jsonPath("$.paymentState").value("PAID"))
                .andExpect(jsonPath("$.unitPrice").value(UNIT_PRICE))
                .andExpect(jsonPath("$.quantity").value(2))
                .andExpect(jsonPath("$.shippingFee").value(0))
                .andExpect(jsonPath("$.totalAmount").value(UNIT_PRICE * 2))
                .andExpect(jsonPath("$.autoConfirmAt").exists())
                .andExpect(jsonPath("$.version").value(0));

        assertThat(listingStatus(listingId)).isEqualTo("SOLD");
        assertThat(paymentRepository.findAll().getFirst().getProviderPaymentKey()).isEqualTo("pk-ok");
        // 자동구매가 아니므로 두 참조가 모두 NULL이다(ESCROW-BUY-004).
        assertThat(paymentRepository.findAll().getFirst().getAgentId()).isNull();
        assertThat(orderRepository.findAll().getFirst().getAgentId()).isNull();

        Long orderId = orderRepository.findAll().getFirst().getId();
        verify(chatRoomService).openForOrder(orderId, listingId, BUYER);
    }

    @Test
    @DisplayName("배송을 고르면 3000원이 붙고 그 금액으로 승인한다")
    void shippingAddsFee() throws Exception {
        confirmSucceeds();
        int total = UNIT_PRICE * 2 + 3_000;

        mockMvc.perform(purchase(body("SHIPPING", UNIT_PRICE, total, null)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.shippingFee").value(3_000))
                .andExpect(jsonPath("$.totalAmount").value(total))
                .andExpect(jsonPath("$.deliveryMethod").value("SHIPPING"));

        verify(cardPaymentGateway).confirm(anyString(), eq("pk-widget"), anyString(), eq(total));
    }

    @Test
    @DisplayName("주문의 거래방식은 구매자가 고른 값이다")
    void orderKeepsChosenDeliveryMethod() throws Exception {
        confirmSucceeds();
        jdbcClient.sql("UPDATE listing SET delivery = '[\"PIN\",\"ONSITE\"]' WHERE id = :id")
                .param("id", listingId).update();

        mockMvc.perform(purchase(body("ONSITE", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isCreated());

        // 응답은 요청 값을 그대로 돌려주므로 주문을 다시 읽어 확인한다.
        Long orderId = orderRepository.findAll().getFirst().getId();
        mockMvc.perform(get("/api/orders/" + orderId).header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryMethod").value("ONSITE"));
    }

    @Test
    @DisplayName("포인트로 전액을 내면 제공자 호출이 아예 없다")
    void fullPointPaymentSkipsProvider() throws Exception {
        jdbcClient.sql("UPDATE `user` SET point_balance = 500000 WHERE id = :id")
                .param("id", BUYER).update();

        mockMvc.perform(purchase("""
                        {"deliveryMethod":"PIN","expectedUnitPrice":%d,"pointsUsed":%d}
                        """.formatted(UNIT_PRICE, UNIT_PRICE * 2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentState").value("PAID"))
                .andExpect(jsonPath("$.pointsUsed").value(UNIT_PRICE * 2));

        verifyNoProviderCall();
        verify(pointService).redeem(eq(BUYER), eq(UNIT_PRICE * 2), anyLong());
    }

    // ---- 판매 알림(AP-NOTIFY-004) ------------------------------------------

    @Test
    @DisplayName("일반 매물이 팔리면 판매자에게도 판매 알림이 간다")
    void saleNotifiesSeller() throws Exception {
        confirmSucceeds();

        mockMvc.perform(purchase(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isCreated());

        long orderId = orderRepository.findAll().getFirst().getId();
        // UNIT_PRICE * 2 = 200,000. 금액을 계산식으로 적으면 구분자가 빠져도 통과하므로
        // 판매자가 실제로 읽는 문자열을 그대로 적는다.
        assertThat(notificationBody(SELLER, "SALE_DONE"))
                .startsWith("매물이 200,000원에 판매되었습니다");
        assertThat(notificationRefId(SELLER, "SALE_DONE")).isEqualTo(orderId);
        // 구매자 쪽은 종전 그대로 한 건이고, 판매 알림은 받지 않는다.
        assertThat(notificationCount(BUYER, "PURCHASE_DONE")).isEqualTo(1);
        assertThat(notificationCount(BUYER, "SALE_DONE")).isZero();
    }

    /**
     * 더치는 체결가가 시각의 함수라 판매자도 얼마에 팔렸는지 모른다. 그래서 금액이 본문에
     * 있어야 하고, 그 값은 다시 계산한 값이 아니라 결제 스냅샷이어야 한다.
     */
    @Test
    @DisplayName("더치 매물이 팔리면 판매 알림이 하락한 체결가를 싣는다")
    void dutchSaleNotifiesSellerWithTickPrice() throws Exception {
        long dutchListing = insertDutchListing();
        confirmSucceeds();

        mockMvc.perform(post("/api/listings/" + dutchListing + "/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "dutch-sale-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("PIN", DUTCH_TICK_PRICE, DUTCH_TICK_PRICE * 2, null)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.unitPrice").value(DUTCH_TICK_PRICE));

        // DUTCH_TICK_PRICE * 2 = 260,000. 두 틱 내려간 값이 그대로 실려야 한다.
        assertThat(notificationBody(SELLER, "SALE_DONE"))
                .startsWith("더치옥션 매물이 260,000원에 판매되었습니다");
    }

    // ---- 잠금 경쟁과 소유 ---------------------------------------------------

    @Test
    @DisplayName("판매자는 자기 매물을 살 수 없고 결제도 만들어지지 않는다")
    void sellerCannotBuyOwnListing() throws Exception {
        mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                        .header("Authorization", "Bearer " + sellerToken)
                        .header("Idempotency-Key", "self-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SELF_PURCHASE_FORBIDDEN"));

        assertThat(paymentRepository.findAll()).isEmpty();
        verify(cardPaymentGateway, never()).confirm(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("이미 팔린 매물은 409이고 제공자를 부르지 않는다")
    void soldListingIsConflict() throws Exception {
        jdbcClient.sql("UPDATE listing SET status = 'SOLD' WHERE id = :id")
                .param("id", listingId).update();

        mockMvc.perform(purchase(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LISTING_NOT_AVAILABLE"));

        verify(cardPaymentGateway, never()).confirm(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("다섯 명이 같은 매물을 동시에 사도 한 명만 사고 승인도 한 번만 나간다")
    void concurrentBuyersGetOneOrder() throws Exception {
        confirmSucceeds();
        int buyers = 5;
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            long buyer = 6010L + i;
            insertUser(buyer, "rival" + i + "@getit.test", "경쟁자" + i, 0);
            tokens.add(tokenService.issueAccessToken(buyer, Role.USER));
        }

        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(buyers)) {
            // 매물 행을 쥐고 다섯 명이 모두 판매 중임을 본 뒤 잠금 앞에 서게 한다. 스레드 순서의 운에 기대지 않는다.
            List<Future<Integer>> racers = transactionTemplate.execute(tx -> {
                jdbcClient.sql("SELECT id FROM listing WHERE id = :id FOR UPDATE")
                        .param("id", listingId).query(Long.class).single();
                List<Future<Integer>> started = tokens.stream()
                        .map(token -> pool.submit(() -> mockMvc
                                .perform(post("/api/listings/" + listingId + "/purchase")
                                        .header("Authorization", "Bearer " + token)
                                        .header("Idempotency-Key", UUID.randomUUID().toString())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                                .andReturn().getResponse().getStatus()))
                        .toList();
                await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnListing() == buyers);
                return started;
            });
            for (Future<Integer> racer : racers) {
                statuses.add(racer.get(30, TimeUnit.SECONDS));
            }
        }

        assertThat(statuses).containsExactlyInAnyOrder(201, 409, 409, 409, 409);
        verify(cardPaymentGateway, times(1)).confirm(anyString(), anyString(), anyString(), anyInt());
        // 진 사람에게는 결제 기록도 남지 않는다.
        assertThat(paymentRepository.findAll()).hasSize(1);
        assertThat(orderRepository.findAll()).hasSize(1);
        assertThat(listingStatus(listingId)).isEqualTo("SOLD");
    }

    @Test
    @DisplayName("회차가 이미 시작한 매물은 비활성 스케줄러가 돌기 전이어도 409이고 제공자를 부르지 않는다 (ESCROW-BUY-001)")
    void startedSessionIsNotPurchasable() throws Exception {
        startSession();

        mockMvc.perform(purchase(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LISTING_NOT_AVAILABLE"));

        assertThat(listingStatus(listingId)).isEqualTo("AVAILABLE");
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM payment").query(Long.class).single()).isZero();
        verify(cardPaymentGateway, never()).confirm(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("없는 매물은 404다")
    void missingListingIsNotFound() throws Exception {
        mockMvc.perform(post("/api/listings/999999/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "missing-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("LISTING_NOT_FOUND"));
    }

    // ---- 값 검증 ---------------------------------------------------------

    @Test
    @DisplayName("기대 단가가 다르면 409 PRICE_CHANGED다")
    void priceChanged() throws Exception {
        mockMvc.perform(purchase(body("PIN", 90_000, UNIT_PRICE * 2, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PRICE_CHANGED"));
    }

    @Test
    @DisplayName("매물이 제공하지 않는 거래방식은 422다")
    void deliveryNotAllowed() throws Exception {
        mockMvc.perform(purchase(body("ONSITE", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("DELIVERY_METHOD_NOT_ALLOWED"));
    }

    @Test
    @DisplayName("위젯 금액이 서버 계산과 다르면 422 AMOUNT_MISMATCH다")
    void amountMismatch() throws Exception {
        mockMvc.perform(purchase(body("PIN", UNIT_PRICE, 12_345, null)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("AMOUNT_MISMATCH"));
    }

    @Test
    @DisplayName("잔액을 넘는 포인트는 422다")
    void pointsInsufficient() throws Exception {
        mockMvc.perform(purchase("""
                        {"paymentKey":"pk-widget","amount":1000,"deliveryMethod":"PIN",
                         "expectedUnitPrice":%d,"pointsUsed":199000}
                        """.formatted(UNIT_PRICE)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("POINTS_INSUFFICIENT"));
    }

    @Test
    @DisplayName("스키마에 없는 quantity는 400이다 — 부분 구매는 존재하지 않는다")
    void quantityIsNotAField() throws Exception {
        mockMvc.perform(purchase("""
                        {"paymentKey":"pk-widget","amount":100000,"quantity":1,
                         "deliveryMethod":"PIN","expectedUnitPrice":%d}
                        """.formatted(UNIT_PRICE)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    @DisplayName("부분 구매 경로는 존재하지 않는다")
    void partialPurchasePathDoesNotExist() throws Exception {
        mockMvc.perform(post("/api/listings/" + listingId + "/purchase/partial")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isNotFound());
    }

    // ---- 제공자 결과 세 갈래 ------------------------------------------------

    @Test
    @DisplayName("명확한 거절은 422이고 매물이 다시 판매 중으로 돌아간다")
    void declineReleasesListing() throws Exception {
        given(cardPaymentGateway.confirm(anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.FAILED, null));

        mockMvc.perform(purchase(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PAYMENT_DECLINED"));

        assertThat(listingStatus(listingId)).isEqualTo("AVAILABLE");
        assertThat(paymentRepository.findAll().getFirst().getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(orderRepository.findAll()).isEmpty();
        // 주문이 없으면 판매도 없다. 판매자에게 알릴 것이 생기지 않는다(AP-NOTIFY-004).
        assertThat(notificationCount(SELLER, "SALE_DONE")).isZero();
        // 다시 판매 중이 된 매물의 다음 후보를 곧바로 찾는다(SEQ-05). 복구 스캔(1분)을 기다리지 않는다.
        org.mockito.Mockito.verify(listingMatchingService).rematchAfterFailure(listingId);
    }

    @Test
    @DisplayName("응답이 불명확하면 202이고 주문 없이 매물을 잡아 둔다")
    void ambiguousKeepsListingHeld() throws Exception {
        given(cardPaymentGateway.confirm(anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"));

        mockMvc.perform(purchase(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.orderId").doesNotExist())
                .andExpect(jsonPath("$.orderStatus").doesNotExist())
                // 응답과 DB가 어긋나지 않게 UNKNOWN에서 REVIEW_REQUIRED까지 같은 트랜잭션에서 옮긴다.
                .andExpect(jsonPath("$.paymentState").value("UNDER_REVIEW"));

        Payment payment = paymentRepository.findAll().getFirst();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REVIEW_REQUIRED);
        assertThat(payment.getUnknownSince()).isNotNull();
        assertThat(listingStatus(listingId)).isEqualTo("PAYMENT_PENDING");
        assertThat(orderRepository.findAll()).isEmpty();
        // 미확정에서는 포인트를 차감하지 않는다.
        verify(pointService, never()).redeem(anyLong(), anyInt(), anyLong());
    }

    @Test
    @DisplayName("접점 미구현은 UNDER_REVIEW로 삼키지 않는다 — 관리자가 풀 수 없는 건이다")
    void unimplementedGatewayIsNotSwallowed() throws Exception {
        given(cardPaymentGateway.confirm(anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new UnsupportedOperationException(
                        "CardPaymentGateway.confirm 은 아직 구현되지 않았습니다."));

        // 응답은 202가 아니라 500이다. 조용히 "확인 중"이라고 답하지 않는다.
        mockMvc.perform(purchase(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.paymentState").doesNotExist());

        assertThat(paymentRepository.findAll().getFirst().getStatus())
                .isEqualTo(PaymentStatus.REQUESTED);
        assertThat(orderRepository.findAll()).isEmpty();
    }

    // ---- 멱등 -----------------------------------------------------------

    @Test
    @DisplayName("멱등키가 그대로 토스 orderId가 된다")
    void idempotencyKeyBecomesProviderOrderId() throws Exception {
        confirmSucceeds();
        String key = "0b6f2e10-4c5a-4d3b-9f11-2a7c8e5d1234";

        mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isCreated());

        // 위젯이 쓴 값과 서버가 confirm에 실은 값이 같아야 토스가 승인한다.
        assertThat(paymentRepository.findAll().getFirst().getProviderOrderId()).isEqualTo(key);
        verify(cardPaymentGateway).confirm(anyString(), eq("pk-widget"), eq(key), anyInt());
    }

    @Test
    @DisplayName("orderId로 쓸 수 없는 멱등키는 422다 — 승인까지 가지 않는다")
    void unusableIdempotencyKeyIsRejected() throws Exception {
        // 토스 orderId 제약은 6~64자, 영문·숫자·하이픈·밑줄이다.
        mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "짧음")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='ORDER_ID_FORMAT_INVALID')]").exists());

        // 매물을 잡지도 않았고 제공자를 부르지도 않았다.
        assertThat(listingStatus(listingId)).isEqualTo("AVAILABLE");
        verify(cardPaymentGateway, never()).confirm(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("멱등키가 없으면 400이다")
    void idempotencyKeyRequired() throws Exception {
        mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
    }

    @Test
    @DisplayName("같은 키·같은 지문의 재요청은 새 결제를 만들지 않는다")
    void idempotentReplay() throws Exception {
        confirmSucceeds();
        String payload = body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null);

        mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "replay-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated());

        // 재생은 상태 검사보다 앞선다 — 매물이 이미 SOLD여도 409가 아니라 원 응답이 돌아온다.
        mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "replay-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated());

        assertThat(paymentRepository.findAll()).hasSize(1);
        assertThat(orderRepository.findAll()).hasSize(1);
    }

    /**
     * 5xx는 저장하지 않으므로(trade-api §1.5) 같은 키의 재요청이 핸들러를 다시 탄다. 그때 다시 선점하면 이미
     * 결제 대기인 매물이라 409 LISTING_NOT_AVAILABLE이 나간다 — 첫 요청이 만든 결제의 결과가 아니다.
     */
    @Test
    @DisplayName("5xx 뒤 같은 키로 다시 보내면 다시 선점하지 않고 첫 요청이 만든 결제의 상태를 돌려준다")
    void retryAfterServerErrorReturnsTheEarlierPayment() throws Exception {
        given(cardPaymentGateway.confirm(anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new UnsupportedOperationException("접점 결함"));
        String key = java.util.UUID.randomUUID().toString();
        String payload = body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null);

        mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isInternalServerError());
        long paymentId = paymentRepository.findAll().getFirst().getId();

        mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.paymentId").value(paymentId))
                .andExpect(jsonPath("$.paymentState").value("AWAITING_RESULT"))
                .andExpect(jsonPath("$.listingId").value(listingId));

        assertThat(paymentRepository.findAll()).hasSize(1);
        // 조회 전용이다. 승인을 다시 보내지 않는다 — 판별은 대사가 같은 주문번호 조회로 한다.
        org.mockito.Mockito.verify(cardPaymentGateway, org.mockito.Mockito.times(1))
                .confirm(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("같은 키를 다른 매물 구매에 쓰면 앞 결제를 보여 주지 않고 키 오용 409다")
    void keyOfEarlierPaymentCannotBuyAnotherListing() throws Exception {
        given(cardPaymentGateway.confirm(anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new UnsupportedOperationException("접점 결함"));
        String key = java.util.UUID.randomUUID().toString();
        mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isInternalServerError());
        long other = insertListing("AVAILABLE", null);

        mockMvc.perform(post("/api/listings/" + other + "/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertThat(listingStatus(other)).isEqualTo("AVAILABLE");
    }

    /** 요청 식별자는 클라이언트가 만든 값이라 남의 것과 겹칠 수 있다. 겹쳐도 남의 결제 상태를 보여 주지 않는다. */
    @Test
    @DisplayName("다른 회원이 쓴 키로 구매하면 그 결제를 보여 주지 않고 409다")
    void keyOfAnotherBuyerIsNotReplayed() throws Exception {
        confirmSucceeds();
        String key = UUID.randomUUID().toString();
        String payload = body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null);
        mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated());
        insertUser(6020L, "stranger@getit.test", "남", 0);

        mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(6020L, Role.USER))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"))
                .andExpect(jsonPath("$.paymentId").doesNotExist());
    }

    // ---- 제안가 결제 -------------------------------------------------------

    @Test
    @DisplayName("제안가 결제는 제안 단가로 체결하고 그 제안을 PAID로 옮긴다")
    void priceOfferPurchase() throws Exception {
        long reserved = insertListing("RESERVED", BUYER);
        given(priceOfferService.requirePayable(2044L, BUYER))
                .willReturn(new PriceOfferService.PayableOffer(2044L, reserved, BUYER, 88_000));
        confirmSucceeds();

        mockMvc.perform(post("/api/price-offers/2044/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "offer-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"paymentKey":"pk-widget","amount":176000,"deliveryMethod":"PIN"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.priceOfferId").value(2044))
                .andExpect(jsonPath("$.unitPrice").value(88_000))
                .andExpect(jsonPath("$.totalAmount").value(176_000));

        assertThat(listingStatus(reserved)).isEqualTo("SOLD");
        assertThat(orderRepository.findAll().getFirst().getDeliveryMethod()).isEqualTo("PIN");
        verify(priceOfferService).markPaid(2044L);
    }

    @Test
    @DisplayName("예약 창이 남아 있어도 회차가 시작했으면 제안가 결제는 409이고 제공자를 부르지 않는다 (ESCROW-BUY-002)")
    void startedSessionBlocksPriceOfferPurchase() throws Exception {
        long reserved = insertListing("RESERVED", BUYER);
        startSession();
        given(priceOfferService.requirePayable(2047L, BUYER))
                .willReturn(new PriceOfferService.PayableOffer(2047L, reserved, BUYER, 88_000));

        mockMvc.perform(post("/api/price-offers/2047/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "offer-started")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"paymentKey":"pk-widget","amount":176000,"deliveryMethod":"PIN"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LISTING_NOT_AVAILABLE"));

        assertThat(listingStatus(reserved)).isEqualTo("RESERVED");
        verify(cardPaymentGateway, never()).confirm(anyString(), anyString(), anyString(), anyInt());
        verify(priceOfferService, never()).markPaid(anyLong());
    }

    @Test
    @DisplayName("예약 창이 지났으면 409 RESERVATION_EXPIRED다")
    void reservationExpired() throws Exception {
        long reserved = insertListing("RESERVED", BUYER);
        jdbcClient.sql("UPDATE listing SET reserved_until = DATE_SUB(NOW(6), INTERVAL 1 MINUTE) WHERE id = :id")
                .param("id", reserved).update();
        given(priceOfferService.requirePayable(2045L, BUYER))
                .willReturn(new PriceOfferService.PayableOffer(2045L, reserved, BUYER, 88_000));

        mockMvc.perform(post("/api/price-offers/2045/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "offer-expired")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"paymentKey":"pk-widget","amount":176000,"deliveryMethod":"PIN"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RESERVATION_EXPIRED"));

        assertThat(listingStatus(reserved)).isEqualTo("RESERVED");
        verify(cardPaymentGateway, never()).confirm(anyString(), anyString(), anyString(), anyInt());
    }

    // ---- 등록 카드 결제 ----------------------------------------------------

    @Test
    @DisplayName("등록한 카드를 지목하면 빌링 승인이 그 카드로 정확히 1회 불린다")
    void savedCardUsesApprove() throws Exception {
        long pm = insertPaymentMethod(BUYER, "ACTIVE", "bk-buyer");
        approveSucceeds();

        mockMvc.perform(purchase(savedCardBody(pm, UNIT_PRICE * 2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentState").value("PAID"));

        // 자동구매와 같은 인자 모양이다. customerKey가 빌링키 발급 때와 같아야 토스가 승인한다.
        verify(cardPaymentGateway, times(1)).approve(
                anyString(), anyString(), eq("bk-buyer"), eq("getit-user-" + BUYER),
                eq(UNIT_PRICE * 2));
        verify(cardPaymentGateway, never()).confirm(anyString(), anyString(), anyString(), anyInt());
        assertThat(listingStatus(listingId)).isEqualTo("SOLD");
        // 어느 카드로 청구했는지가 남아야 대사하는 사람이 알 수 있다(TRACE-AP-PAY-010).
        assertThat(paymentRepository.findAll().getFirst().getPaymentMethodId()).isEqualTo(pm);
    }

    @Test
    @DisplayName("결제 키로 내면 위젯 확정만 불리고 빌링 승인은 불리지 않는다")
    void paymentKeyUsesConfirm() throws Exception {
        confirmSucceeds();

        mockMvc.perform(purchase(body("PIN", UNIT_PRICE, UNIT_PRICE * 2, null)))
                .andExpect(status().isCreated());

        verify(cardPaymentGateway, times(1))
                .confirm(anyString(), eq("pk-widget"), anyString(), eq(UNIT_PRICE * 2));
        verify(cardPaymentGateway, never())
                .approve(anyString(), anyString(), anyString(), anyString(), anyInt());
        // 위젯 경로는 서버가 카드를 모른다. 그 null이 자동구매와의 차이가 아니라는 점이 중요하다.
        assertThat(paymentRepository.findAll().getFirst().getPaymentMethodId()).isNull();
    }

    @Test
    @DisplayName("포인트를 일부 쓰면 빌링 승인은 총액이 아니라 차감 후 청구액으로 불린다")
    void savedCardChargesTotalMinusPoints() throws Exception {
        jdbcClient.sql("UPDATE `user` SET point_balance = 50000 WHERE id = :id")
                .param("id", BUYER).update();
        long pm = insertPaymentMethod(BUYER, "ACTIVE", "bk-buyer");
        approveSucceeds();
        int charge = UNIT_PRICE * 2 - 30_000;

        mockMvc.perform(purchase("""
                        {"paymentMethodId":%d,"amount":%d,"deliveryMethod":"PIN",
                         "expectedUnitPrice":%d,"pointsUsed":30000}
                        """.formatted(pm, charge, UNIT_PRICE)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.pointsUsed").value(30_000))
                .andExpect(jsonPath("$.totalAmount").value(UNIT_PRICE * 2));

        verify(cardPaymentGateway, times(1)).approve(
                anyString(), anyString(), eq("bk-buyer"), anyString(), eq(charge));
        verify(cardPaymentGateway, never()).confirm(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("카드 확인과 선점 사이에 해지된 카드로는 선점하지 않는다")
    void cardRevokedBeforeClaimIsRejected() {
        long pm = insertPaymentMethod(BUYER, "REVOKED", "bk-buyer");

        // 요청은 선점 앞에서 카드를 한 번 확인한다. 그 뒤에 해지된 상황이라 선점부터 부른다.
        assertThatThrownBy(() -> purchaseClaimService.claimListing(listingId, BUYER,
                new PurchaseClaimService.PurchaseInput(null, pm, UNIT_PRICE * 2, "PIN", UNIT_PRICE, null, "order-revoked"),
                Instant.now()))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.code()).isEqualTo("PAYMENT_METHOD_INVALID"));
        assertThat(listingStatus(listingId)).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("승인이 열려 있는 동안에는 그 카드의 교체가 막힌다 (AP-PAY-002)")
    void openSavedCardApprovalBlocksCardReplacement() throws Exception {
        long pm = insertPaymentMethod(BUYER, "ACTIVE", "bk-buyer");
        // 접점 미구현은 결제를 REQUESTED에 남긴다 — 승인이 열려 있는 그 상태다.
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new UnsupportedOperationException("미구현"));

        mockMvc.perform(purchase(savedCardBody(pm, UNIT_PRICE * 2)))
                .andExpect(status().isInternalServerError());

        assertThat(paymentRepository.findAll().getFirst().getStatus())
                .isEqualTo(PaymentStatus.REQUESTED);
        // payment_method_id가 null이면 이 판정이 수동구매를 보지 못하고, 구매자는 자기 승인이
        // 떠 있는 동안 카드를 갈아 끼울 수 있게 된다.
        assertThat(paymentInProgressReader.hasInProgressPayment(pm)).isTrue();
    }

    @Test
    @DisplayName("청구액이 남는데 결제수단도 결제 키도 없으면 422다")
    void neitherPaymentSourceIsRejected() throws Exception {
        mockMvc.perform(purchase("""
                        {"amount":%d,"deliveryMethod":"PIN","expectedUnitPrice":%d,"pointsUsed":0}
                        """.formatted(UNIT_PRICE * 2, UNIT_PRICE)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='PAYMENT_SOURCE_INVALID')]").exists());

        verifyNoProviderCall();
        assertThat(paymentRepository.findAll()).isEmpty();
        assertThat(listingStatus(listingId)).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("결제수단과 결제 키가 동시에 오면 422다 — 어느 쪽으로 청구할지 정해지지 않는다")
    void bothPaymentSourcesIsRejected() throws Exception {
        long pm = insertPaymentMethod(BUYER, "ACTIVE", "bk-buyer");

        mockMvc.perform(purchase("""
                        {"paymentKey":"pk-widget","paymentMethodId":%d,"amount":%d,
                         "deliveryMethod":"PIN","expectedUnitPrice":%d,"pointsUsed":0}
                        """.formatted(pm, UNIT_PRICE * 2, UNIT_PRICE)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='PAYMENT_SOURCE_INVALID')]").exists());

        verifyNoProviderCall();
        assertThat(paymentRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("남의 결제수단은 403이다 — 존재를 숨기는 404로 바꾸지 않는다")
    void othersPaymentMethodIsForbidden() throws Exception {
        long pm = insertPaymentMethod(SELLER, "ACTIVE", "bk-seller");

        mockMvc.perform(purchase(savedCardBody(pm, UNIT_PRICE * 2)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        verifyNoProviderCall();
        // 검증이 선점보다 앞서므로 결제 행도 매물 선점도 생기지 않는다.
        assertThat(paymentRepository.findAll()).isEmpty();
        assertThat(listingStatus(listingId)).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("해지된 결제수단은 409다 — 값이 아니라 상태가 안 되는 것이다")
    void revokedPaymentMethodIsConflict() throws Exception {
        long pm = insertPaymentMethod(BUYER, "REVOKED", "bk-buyer");

        mockMvc.perform(purchase(savedCardBody(pm, UNIT_PRICE * 2)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_INVALID"));

        verifyNoProviderCall();
        assertThat(paymentRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("없는 결제수단은 404다")
    void missingPaymentMethodIsNotFound() throws Exception {
        mockMvc.perform(purchase(savedCardBody(999_999L, UNIT_PRICE * 2)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_NOT_FOUND"));

        verifyNoProviderCall();
    }

    @Test
    @DisplayName("포인트 전액이면 결제수단을 보냈어도 그 카드를 기록하지 않는다")
    void fullPointPaymentDoesNotRecordCard() throws Exception {
        jdbcClient.sql("UPDATE `user` SET point_balance = 500000 WHERE id = :id")
                .param("id", BUYER).update();
        long pm = insertPaymentMethod(BUYER, "ACTIVE", "bk-buyer");

        mockMvc.perform(purchase("""
                        {"paymentMethodId":%d,"deliveryMethod":"PIN",
                         "expectedUnitPrice":%d,"pointsUsed":%d}
                        """.formatted(pm, UNIT_PRICE, UNIT_PRICE * 2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentState").value("PAID"));

        verifyNoProviderCall();
        // 긁지 않은 카드를 적으면 TRACE-AP-PAY-010이 거짓말을 하고, 그 카드의 다른 승인이
        // AP-PAY-002 직렬화에 걸려 이유 없이 막힌다.
        assertThat(paymentRepository.findAll().getFirst().getPaymentMethodId()).isNull();
        assertThat(paymentInProgressReader.hasInProgressPayment(pm)).isFalse();
    }

    @Test
    @DisplayName("제안가 결제도 등록 카드로 바로 승인한다")
    void priceOfferWithSavedCard() throws Exception {
        long reserved = insertListing("RESERVED", BUYER);
        long pm = insertPaymentMethod(BUYER, "ACTIVE", "bk-buyer");
        given(priceOfferService.requirePayable(2046L, BUYER))
                .willReturn(new PriceOfferService.PayableOffer(2046L, reserved, BUYER, 88_000));
        approveSucceeds();

        mockMvc.perform(post("/api/price-offers/2046/purchase")
                        .header("Authorization", "Bearer " + buyerToken)
                        .header("Idempotency-Key", "offer-saved-card")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"paymentMethodId":%d,"amount":176000,"deliveryMethod":"PIN"}
                                """.formatted(pm)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalAmount").value(176_000));

        verify(cardPaymentGateway, times(1)).approve(
                anyString(), anyString(), eq("bk-buyer"), eq("getit-user-" + BUYER), eq(176_000));
        verify(cardPaymentGateway, never()).confirm(anyString(), anyString(), anyString(), anyInt());
        assertThat(listingStatus(reserved)).isEqualTo("SOLD");
    }

    // ---- 도우미 -----------------------------------------------------------

    /** 등록 카드 경로의 성공 응답. {@code confirm}은 스텁하지 않는다 — 불리면 NPE로 드러난다. */
    private void approveSucceeds() {
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-ok"));
    }

    /** 제공자를 한 번도 부르지 않았다. 상태 코드만 보면 분기가 뒤집혀도 통과한다. */
    private void verifyNoProviderCall() {
        verify(cardPaymentGateway, never()).confirm(anyString(), anyString(), anyString(), anyInt());
        verify(cardPaymentGateway, never())
                .approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    /** {@code payment_method} 한 행. {@code billing_key}가 있어야 선택 가능하다(ERD §3.5). */
    private long insertPaymentMethod(long userId, String status, String billingKey) {
        jdbcClient.sql("""
                        INSERT INTO payment_method
                            (user_id, billing_key, issuer_code, masked_number, alias,
                             provider_idempotency_key, status, version, created_at, updated_at)
                        VALUES (:userId, :billingKey, 'KB', '****-5678', '내 카드',
                                :pik, :status, 0, NOW(6), NOW(6))
                        """)
                .param("userId", userId).param("billingKey", billingKey)
                .param("pik", "pm-" + System.nanoTime()).param("status", status)
                .update();
        return jdbcClient.sql("SELECT MAX(id) FROM payment_method").query(Long.class).single();
    }

    private static String savedCardBody(long paymentMethodId, int amount) {
        return """
                {"paymentMethodId":%d,"amount":%d,"deliveryMethod":"PIN",
                 "expectedUnitPrice":%d,"pointsUsed":0}
                """.formatted(paymentMethodId, amount, UNIT_PRICE);
    }

    private void confirmSucceeds() {
        given(cardPaymentGateway.confirm(anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-ok"));
    }

    private MockHttpServletRequestBuilder purchase(String body) {
        return post("/api/listings/" + listingId + "/purchase")
                .header("Authorization", "Bearer " + buyerToken)
                .header("Idempotency-Key", "buy-" + System.nanoTime())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private static String body(String delivery, int expectedUnitPrice, int amount, Integer points) {
        return """
                {"paymentKey":"pk-widget","amount":%d,"deliveryMethod":"%s",
                 "expectedUnitPrice":%d,"pointsUsed":%d}
                """.formatted(amount, delivery, expectedUnitPrice, points == null ? 0 : points);
    }

    /** 회차를 1분 전에 시작한 것으로 옮긴다. 비활성 스케줄러는 테스트에서 돌지 않으므로 매물 상태는 그대로다. */
    private void startSession() {
        jdbcClient.sql("UPDATE performance_session SET starts_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 MINUTE) WHERE id = :id")
                .param("id", SESSION).update();
    }

    /** 매물 행 잠금을 기다리는 트랜잭션 수. 테스트 DB 계정이 root라 볼 수 있다. */
    private int waitingOnListing() {
        return jdbcClient.sql("""
                        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'listing'
                        """)
                .query(Integer.class).single();
    }

    private String listingStatus(long id) {
        return jdbcClient.sql("SELECT status FROM listing WHERE id = :id")
                .param("id", id).query(String.class).single();
    }

    /** 2매·PIN·SHIPPING만 제공하는 매물. {@code ONSITE}는 일부러 빼 뒀다. */
    private long insertListing(String status, Long reservedBuyerId) {
        jdbcClient.sql("""
                        INSERT INTO listing
                            (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                             seat_numbers, seller_attested_adjacent, delivery, price, face_value,
                             status, reserved_buyer_id, reserved_until, created_at, updated_at)
                        VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                                '[5,6]', TRUE, '["PIN","SHIPPING"]', :price, :price,
                                :status, :reservedBuyer, :reservedUntil, NOW(6), NOW(6))
                        """)
                .param("seller", SELLER).param("session", SESSION).param("price", UNIT_PRICE)
                .param("status", status).param("reservedBuyer", reservedBuyerId)
                .param("reservedUntil", reservedBuyerId == null ? null
                        : Utc.toDb(java.time.Instant.now().plusSeconds(600)))
                .update();
        return jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    /**
     * 2매 더치 매물. 60분 간격 하락이 130분 지났으므로 두 틱 내려간 {@link #DUTCH_TICK_PRICE}가
     * 체결가다 — 틱 경계에서 49분 떨어져 있어 테스트 실행 중에 값이 바뀌지 않는다.
     */
    private long insertDutchListing() {
        jdbcClient.sql("""
                        INSERT INTO listing
                            (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                             seat_numbers, seller_attested_adjacent, delivery, price, face_value,
                             status, created_at, updated_at)
                        VALUES (:seller, :session, 'DUTCH', 2, 'RESERVED', 'VIP', 1,
                                '[7,8]', TRUE, '["PIN","SHIPPING"]', NULL, :faceValue,
                                'AVAILABLE', NOW(6), NOW(6))
                        """)
                .param("seller", SELLER).param("session", SESSION)
                .param("faceValue", DUTCH_START_PRICE)
                .update();
        long id = jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
        jdbcClient.sql("""
                        INSERT INTO listing_dutch
                            (listing_id, start_price, floor_price, step_amount, step_interval_sec,
                             started_at)
                        VALUES (:id, :start, 60000, :step, 3600,
                                DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 130 MINUTE))
                        """)
                .param("id", id).param("start", DUTCH_START_PRICE).param("step", DUTCH_STEP)
                .update();
        return id;
    }

    private long notificationCount(long userId, String type) {
        return jdbcClient.sql("SELECT COUNT(*) FROM notification WHERE user_id = :uid AND type = :type")
                .param("uid", userId).param("type", type).query(Long.class).single();
    }

    private String notificationBody(long userId, String type) {
        return jdbcClient.sql("SELECT body FROM notification WHERE user_id = :uid AND type = :type")
                .param("uid", userId).param("type", type).query(String.class).single();
    }

    private long notificationRefId(long userId, String type) {
        return jdbcClient.sql("SELECT ref_id FROM notification WHERE user_id = :uid AND type = :type")
                .param("uid", userId).param("type", type).query(Long.class).single();
    }

    private void insertUser(long id, String email, String nickname, int pointBalance) {
        jdbcClient.sql("""
                        INSERT INTO `user` (id, email, password_hash, nickname, point_balance,
                                            created_at, updated_at)
                        VALUES (:id, :email, 'x', :nickname, :points, NOW(6), NOW(6))
                        """)
                .param("id", id).param("email", email).param("nickname", nickname)
                .param("points", pointBalance).update();
    }
}
