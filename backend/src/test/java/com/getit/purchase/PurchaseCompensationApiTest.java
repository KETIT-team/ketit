package com.getit.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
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
import com.getit.refund.Refund;
import com.getit.refund.RefundCause;
import com.getit.refund.RefundRepository;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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

/**
 * 수동구매에서 <b>승인은 성공했는데 확정이 실패한</b> 경우({@code AP-PAY-008}, SEQ-08).
 *
 * <p>이 지점의 불변식은 하나다 — 카드가 긁힌 뒤에는 어떤 실패도 결제를 흔적 없이 두면 안 된다.
 * 주문이 완성되거나, 보상 환불이 만들어지거나, 최소한 대사가 집을 수 있는 상태로 남아야 한다.
 *
 * <p>확정 실패는 {@code chatRoomService.openForOrder}를 터뜨려 만든다. 주문 생성과 같은
 * 트랜잭션에 있어서({@code OFFER-CHAT-001}) 그 예외가 확정 전체를 롤백시키기 때문이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class PurchaseCompensationApiTest {

    private static final long BUYER = 96001L;
    private static final long SELLER = 96002L;
    private static final long PERFORMANCE = 96101L;
    private static final long SESSION = 96201L;
    private static final int UNIT_PRICE = 100_000;

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcClient jdbcClient;
    @Autowired private JwtTokenService tokenService;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private RefundRepository refundRepository;

    @MockitoBean private CardPaymentGateway cardPaymentGateway;
    @MockitoBean private ChatRoomService chatRoomService;
    @MockitoBean private PointService pointService;
    @MockitoBean private PriceOfferService priceOfferService;

    private String buyerToken;
    private long listingId;

    @BeforeEach
    void setUp() {
        insertUser(BUYER, "buyer@compensation.test", "구매자");
        insertUser(SELLER, "seller@compensation.test", "판매자");
        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-COMP-1', '보상 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 30 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();

        listingId = insertListing();
        buyerToken = tokenService.issueAccessToken(BUYER, Role.USER);

        given(cardPaymentGateway.confirm(anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-charged"));
    }

    @Test
    @DisplayName("확정이 한 번 터져도 재시도가 주문을 완성한다 — 구매자는 실패를 보지 않는다")
    void retryCompletesTheOrder() throws Exception {
        // 첫 호출만 터지고 두 번째부터 성공한다. 일시적인 장애가 대부분이라 이게 흔한 모양이다.
        willThrow(new IllegalStateException("채팅방 개설 실패"))
                .willReturn(7L)
                .given(chatRoomService).openForOrder(anyLong(), anyLong(), anyLong());

        // 주문이 만들어졌으므로 201이다.
        purchase("comp-retry").andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderId").isNumber())
                .andExpect(jsonPath("$.paymentState").value("PAID"));

        Payment payment = paymentRepository.findAll().getFirst();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        // 승인 키가 유실되면 나중에 취소할 대상을 식별할 수 없다.
        assertThat(payment.getProviderPaymentKey()).isEqualTo("pk-charged");
        assertThat(orderRepository.findAll()).hasSize(1);
        assertThat(listingStatus(listingId)).isEqualTo("SOLD");
        assertThat(refundRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("확정이 끝내 안 되면 보상 환불을 만들고 매물을 풀어 준다 — 500으로 끝내지 않는다")
    void compensatesWhenFinalizeNeverSucceeds() throws Exception {
        willThrow(new IllegalStateException("채팅방 개설 실패"))
                .given(chatRoomService).openForOrder(anyLong(), anyLong(), anyLong());

        // 카드는 긁혔다. 구매자에게 500을 주고 끝내면 그 돈을 되돌릴 근거가 아무 데도 없다.
        // 202 — "접수했고 결과는 아직"이다. 500으로 끊으면 그 돈을 되돌릴 근거가 남지 않는다.
        purchase("comp-give-up").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.orderId").doesNotExist());

        Payment payment = paymentRepository.findAll().getFirst();
        Refund refund = refundRepository.findByPaymentId(payment.getId()).orElseThrow();
        assertThat(refund.getCause()).isEqualTo(RefundCause.APPROVAL_COMPENSATION);
        // 보상 환불만 order_id가 NULL이다 — 주문이 애초에 만들어지지 않았다(ERD §4.5).
        assertThat(refund.getOrderId()).isNull();
        assertThat(refund.getAmount()).isEqualTo(payment.getTotalAmount());

        assertThat(orderRepository.findAll()).isEmpty();
        // 매물이 PAYMENT_PENDING에 갇히면 판매자는 영원히 팔 수 없다.
        assertThat(listingStatus(listingId)).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("보상조차 못 하고 죽은 건은 복구 스캔이 집는다")
    void issuedButUnsettledIsScannable() throws Exception {
        // 보상 경로 자체가 돌지 못한 상태를 만든다 — 승인 키는 커밋됐고 결과는 못 적었다.
        willThrow(new IllegalStateException("채팅방 개설 실패"))
                .given(chatRoomService).openForOrder(anyLong(), anyLong(), anyLong());
        willThrow(new IllegalStateException("프로세스가 여기서 죽었다"))
                .given(pointService).redeem(anyLong(), anyInt(), anyLong());
        purchase("comp-stranded");

        jdbcClient.sql("UPDATE payment SET status = 'REQUESTED', provider_payment_key = NULL").update();

        Payment payment = paymentRepository.findAll().getFirst();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REQUESTED);
        assertThat(payment.getProviderIdempotencyKey()).isNotNull();

        Instant later = Instant.now().plusSeconds(86_400);
        // 기존 두 스캔은 멱등키가 null인 행만 본다 — 이 행은 둘 다 놓친다.
        assertThat(paymentRepository.findUnissuedBefore(later, Limit.of(50))).isEmpty();
        assertThat(paymentRepository.findStalledHumanBefore(later, Limit.of(50))).isEmpty();
        // 승인을 발행하고 결과를 못 적은 행을 보는 스캔이 집는다.
        assertThat(paymentRepository.findIssuedUnsettledBefore(later, Limit.of(50)))
                .extracting(Payment::getId)
                .containsExactly(payment.getId());
    }

    private org.springframework.test.web.servlet.ResultActions purchase(String key) throws Exception {
        return mockMvc.perform(post("/api/listings/" + listingId + "/purchase")
                .header("Authorization", "Bearer " + buyerToken)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"paymentKey":"pk-widget","amount":200000,"deliveryMethod":"PIN",
                         "expectedUnitPrice":100000,"pointsUsed":0}
                        """));
    }

    private String listingStatus(long id) {
        return jdbcClient.sql("SELECT status FROM listing WHERE id = :id")
                .param("id", id).query(String.class).single();
    }

    private long insertListing() {
        jdbcClient.sql("""
                        INSERT INTO listing
                            (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                             seat_numbers, seller_attested_adjacent, delivery, price, face_value,
                             status, created_at, updated_at)
                        VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                                '[5,6]', TRUE, '["PIN","SHIPPING"]', :price, :price,
                                'AVAILABLE', NOW(6), NOW(6))
                        """)
                .param("seller", SELLER).param("session", SESSION).param("price", UNIT_PRICE).update();
        return jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                        INSERT INTO `user` (id, email, password_hash, nickname, point_balance,
                                            created_at, updated_at)
                        VALUES (:id, :email, 'x', :nickname, 0, NOW(6), NOW(6))
                        """)
                .param("id", id).param("email", email).param("nickname", nickname).update();
    }
}
