package com.getit.refund;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.Contention;
import com.getit.TestAdmins;
import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.PointService;
import com.getit.contract.ProviderOutcome;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.order.OrderStatus;
import com.getit.payment.ApprovalCompensationTransactions;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import com.getit.payment.PaymentStatus;
import com.getit.payment.ProviderOrderIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 환불 카드 취소·페널티 청구·승인 보상. 정본은 trade-api.md §6.2와 {@code AP-ORDER-007}·
 * {@code AP-PAY-008}·{@code AP-PAY-011}·{@code ESCROW-PT-001~003}이다.
 *
 * <p>정산(SSAFY)과 <b>정반대의 복구 규칙</b>을 확인하는 것이 이 테스트의 목적이다 — 여기서는
 * 유실 응답에 같은 멱등키로 <b>재전송하는 것이 정상</b>이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class RefundExecutionTest {

    private static final long BUYER = 1501L;
    private static final long SELLER = 1502L;
    private static final long PERFORMANCE = 1601L;
    private static final long SESSION = 1701L;
    private static final long SELLER_CARD = 1801L;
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
    private RefundRepository refundRepository;

    @Autowired
    private CancellationPenaltyRepository penaltyRepository;

    @Autowired
    private RefundExecutor refundExecutor;

    @Autowired
    private PenaltyExecutor penaltyExecutor;

    @Autowired
    private ApprovalCompensationTransactions compensationTransactions;

    @MockitoBean
    private CardPaymentGateway cardPaymentGateway;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private PointService pointService;

    private long listingId;
    private long orderId;
    private long paymentId;

    @BeforeEach
    void setUp() {
        insertUser(BUYER, "buyer@getit.test", "구매자");
        insertUser(SELLER, "seller@getit.test", "판매자");
        insertSellerCard();
        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-REFUND', '환불 테스트 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 30 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();

        listingId = insertListing();
        paymentId = insertSucceededPayment();
        orderId = insertOrder();
    }

    // ---- 환불 실행 --------------------------------------------------------

    @Test
    @DisplayName("판매자 취소분은 취소 성공 시 CANCELLED로 종결된다")
    void sellerCancelBecomesCancelled() {
        long refundId = newRefund(RefundCause.SELLER_CANCEL);
        markOrderRefundPending();
        cancelSucceeds();

        refundExecutor.execute(refundId);

        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.SUCCEEDED);
        // 환불로 결제가 상쇄됐다는 뜻이다. 사용자가 취소한 것이 아니다.
        assertThat(paymentRepository.findById(paymentId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CANCELLED);
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    @DisplayName("분쟁 승소분은 REFUNDED로 종결된다 — 종결 상태가 사유에 따라 다르다")
    void disputeWonBecomesRefunded() {
        long refundId = newRefund(RefundCause.DISPUTE_BUYER_WON);
        markOrderRefundPending();
        cancelSucceeds();

        refundExecutor.execute(refundId);

        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.REFUNDED);
    }

    @Test
    @DisplayName("취소가 거절되면 주문을 종결로 표시하지 않고 관리자 확인으로 넘긴다")
    void declineDoesNotCloseOrder() {
        long refundId = newRefund(RefundCause.SELLER_CANCEL);
        markOrderRefundPending();
        given(cardPaymentGateway.cancel(anyString(), anyString(), any()))
                .willReturn(new CardPaymentGateway.CardCancellation(ProviderOutcome.FAILED, null));

        refundExecutor.execute(refundId);

        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.REVIEW_REQUIRED);
        // 환불했다고 표시됐는데 돈은 그대로인 상태를 만들지 않는다.
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.REFUND_PENDING);
        assertThat(paymentRepository.findById(paymentId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    @DisplayName("관리자 확정으로 결제 키가 비었으면 주문 조회로 키를 찾아 취소한다 — 사람에게 넘기지 않는다")
    void looksUpMissingPaymentKey() {
        clearPaymentKey();
        long refundId = newRefund(RefundCause.SELLER_CANCEL);
        markOrderRefundPending();
        given(cardPaymentGateway.lookupByOrderId(eq("refund-test-order"), any()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-looked-up"));
        cancelSucceeds();

        refundExecutor.execute(refundId);

        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.SUCCEEDED);
        verify(cardPaymentGateway).cancel(anyString(), eq("pk-looked-up"), any());
        // 찾은 키를 남겨 재전송·다음 환불이 같은 결제를 가리키게 한다.
        assertThat(paymentRepository.findById(paymentId).orElseThrow().getProviderPaymentKey())
                .isEqualTo("pk-looked-up");
    }

    @Test
    @DisplayName("조회가 응답을 남기지 않으면 결과 미확인으로 두고 재전송 주기에 맡긴다")
    void keyLookupOutageLeavesUnknown() {
        clearPaymentKey();
        long refundId = newRefund(RefundCause.SELLER_CANCEL);
        markOrderRefundPending();
        given(cardPaymentGateway.lookupByOrderId(anyString(), any()))
                .willThrow(new IllegalStateException("timeout"));

        refundExecutor.execute(refundId);

        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.UNKNOWN);
        verify(cardPaymentGateway, never()).cancel(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("제공자가 승인된 적 없다고 답하면 취소하지 않고 관리자 확인으로 넘긴다")
    void keyLookupDeniedEscalates() {
        clearPaymentKey();
        long refundId = newRefund(RefundCause.SELLER_CANCEL);
        markOrderRefundPending();
        given(cardPaymentGateway.lookupByOrderId(anyString(), any()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.FAILED, null));

        refundExecutor.execute(refundId);

        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.REVIEW_REQUIRED);
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.REFUND_PENDING);
        verify(cardPaymentGateway, never()).cancel(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("유실 응답은 같은 멱등키로 재전송해 대사한다 — 정산과 정반대다")
    void retriesWithSameKey() {
        long refundId = newRefund(RefundCause.SELLER_CANCEL);
        markOrderRefundPending();
        String key = refundRepository.findById(refundId).orElseThrow().getProviderIdempotencyKey();
        given(cardPaymentGateway.cancel(anyString(), anyString(), any()))
                .willThrow(new IllegalStateException("timeout"));

        refundExecutor.execute(refundId);
        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.UNKNOWN);

        // 제공자가 원 응답을 재생한다.
        org.mockito.BDDMockito
                .willReturn(new CardPaymentGateway.CardCancellation(ProviderOutcome.SUCCEEDED, "ck-1"))
                .given(cardPaymentGateway).cancel(anyString(), anyString(), any());
        refundExecutor.execute(refundId);

        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.SUCCEEDED);
        // 두 번 다 같은 키였다. 새로 채번하면 두 번째 취소가 실제로 나간다.
        verify(cardPaymentGateway, times(2)).cancel(eq(key), anyString(), any());
    }

    @Test
    @DisplayName("포인트로 낸 부분은 환불 확정 시 그대로 복원된다")
    void restoresPointsOnRefund() {
        jdbcClient.sql("UPDATE payment SET points_used = 5000 WHERE id = :id")
                .param("id", paymentId).update();
        long refundId = newRefund(RefundCause.SELLER_CANCEL);
        markOrderRefundPending();
        cancelSucceeds();

        refundExecutor.execute(refundId);

        verify(pointService).reverseRedemption(eq(BUYER), eq(5_000), eq(orderId));
    }

    // ---- 페널티 -----------------------------------------------------------

    @Test
    @DisplayName("페널티가 확정되면 그 전액이 구매자 포인트로 적립된다")
    void penaltySuccessAwardsPoints() {
        long penaltyId = newPenalty();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-pen"));

        penaltyExecutor.execute(penaltyId);

        assertThat(penaltyRepository.findById(penaltyId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
        verify(pointService).award(eq(BUYER), eq(21_300), eq(penaltyId));
    }

    @Test
    @DisplayName("취소 보상 알림의 포인트는 다른 알림처럼 천 단위로 끊는다")
    void penaltyNotificationFormatsAmount() {
        long penaltyId = newPenalty();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-pen"));

        penaltyExecutor.execute(penaltyId);

        assertThat(jdbcClient.sql("SELECT body FROM notification WHERE user_id = :id AND type = 'PENALTY_COMPENSATION'")
                .param("id", BUYER).query(String.class).single())
                .isEqualTo("21,300P가 적립되었습니다.");
    }

    @ParameterizedTest
    @CsvSource({
            "SELLER_CANCEL, 취소 보상 포인트가 적립되었습니다",
            "DISPUTE_BUYER_WON, 분쟁 보상 포인트가 적립되었습니다"})
    @DisplayName("보상 알림 제목은 페널티가 생긴 사유를 말한다 — 분쟁 환불을 취소라고 부르지 않는다(ESCROW-PT-004)")
    void penaltyNotificationNamesItsCause(RefundCause cause, String title) {
        newRefund(cause);
        long penaltyId = newPenalty();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-pen"));

        penaltyExecutor.execute(penaltyId);

        assertThat(jdbcClient.sql("SELECT title FROM notification WHERE user_id = :id AND type = 'PENALTY_COMPENSATION'")
                .param("id", BUYER).query(String.class).single())
                .isEqualTo(title);
    }

    @Test
    @DisplayName("페널티 청구가 실패하면 아무것도 적립하지 않는다")
    void penaltyFailureAwardsNothing() {
        long penaltyId = newPenalty();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.FAILED, null));

        penaltyExecutor.execute(penaltyId);

        assertThat(penaltyRepository.findById(penaltyId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.FAILED);
        verify(pointService, never()).award(anyLong(), anyInt(), anyLong());
    }

    /**
     * 응답을 잃은 청구는 다음 주기에 다시 나간다. 멱등키만 같고 주문번호가 바뀌면 제공자에게는
     * "같은 키의 다른 요청"이고, 키 보관 기간(15일)이 지나면 새 주문으로 한 번 더 청구된다.
     */
    @Test
    @DisplayName("응답을 잃은 페널티는 같은 키와 같은 주문번호로 다시 청구한다")
    void penaltyRetriesWithSameOrderId() {
        long penaltyId = newPenalty();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"));

        // 앞의 청구는 토스에 남아 있지 않다. 조회로 그것을 확인한 뒤에만 다시 청구한다.
        noSuchChargeAtProvider();

        penaltyExecutor.execute(penaltyId);
        penaltyExecutor.execute(penaltyId);

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> orderIds = ArgumentCaptor.forClass(String.class);
        verify(cardPaymentGateway, times(2))
                .approve(keys.capture(), orderIds.capture(), anyString(), anyString(), anyInt());
        assertThat(keys.getAllValues().get(1)).isEqualTo(keys.getAllValues().get(0));
        assertThat(orderIds.getAllValues().get(1)).isEqualTo(orderIds.getAllValues().get(0));
        // 토스 orderId 제약: 6~64자, 영문·숫자·하이픈·밑줄.
        assertThat(orderIds.getAllValues().get(0)).matches("[A-Za-z0-9_-]{6,64}");
    }

    @Test
    @DisplayName("응답을 잃은 페널티는 사람에게 넘기기 전에 주문 조회로 결과를 찾는다 (ESCROW-PT-002)")
    void unknownPenaltyIsLookedUpBeforeEscalation() {
        long penaltyId = newPenalty();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"));
        penaltyExecutor.execute(penaltyId);
        given(cardPaymentGateway.lookupByOrderId(anyString(), eq(CardPaymentGateway.Merchant.BILLING)))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-penalty"));

        penaltyExecutor.escalate(penaltyId);

        // 판매자에게서 이미 걷은 돈이다. 확인 대기로 넘기면 구매자가 보상을 받지 못한다.
        assertThat(penaltyRepository.findById(penaltyId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
        verify(pointService).award(eq(BUYER), eq(21_300), eq(penaltyId));
    }

    @Test
    @DisplayName("응답을 잃은 뒤 카드가 없어져도 조회로 결과를 찾는다 (ESCROW-PT-002)")
    void unknownPenaltyWithoutCardIsLookedUp() {
        long penaltyId = newPenalty();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"));
        penaltyExecutor.execute(penaltyId);
        jdbcClient.sql("UPDATE payment_method SET status = 'REVOKED'").update();
        given(cardPaymentGateway.lookupByOrderId(anyString(), eq(CardPaymentGateway.Merchant.BILLING)))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-penalty"));

        penaltyExecutor.execute(penaltyId);

        verify(pointService).award(eq(BUYER), eq(21_300), eq(penaltyId));
    }

    @Test
    @DisplayName("조회로도 모르면 관리자 확인으로 넘긴다 (ESCROW-PT-002)")
    void undeterminedPenaltyIsEscalated() {
        long penaltyId = newPenalty();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"));
        penaltyExecutor.execute(penaltyId);
        given(cardPaymentGateway.lookupByOrderId(anyString(), any()))
                .willThrow(new IllegalStateException("timeout"));

        penaltyExecutor.escalate(penaltyId);

        assertThat(penaltyRepository.findById(penaltyId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.REVIEW_REQUIRED);
    }

    @Test
    @DisplayName("오래된 페널티라도 방금 미확정이 됐으면 재시도부터 한다 — 시계는 미확정이 된 때부터다")
    void escalationClockStartsWhenThePenaltyBecameUnknown() {
        long penaltyId = newPenalty();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-penalty"));
        noSuchChargeAtProvider();
        penaltyExecutor.execute(penaltyId);
        // 서버가 오래 멈췄다 켜진 상황. 만든 지는 한 시간이지만 청구는 이제 처음 시도했다.
        jdbcClient.sql("UPDATE cancellation_penalty SET created_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 HOUR)").update();

        new RefundScheduler(refundRepository, penaltyRepository, refundExecutor, penaltyExecutor).chargePenalties();

        assertThat(penaltyRepository.findById(penaltyId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    @DisplayName("페널티 실패가 환불을 막지 않는다 — 둘은 독립이다")
    void penaltyFailureDoesNotBlockRefund() {
        long refundId = newRefund(RefundCause.SELLER_CANCEL);
        long penaltyId = newPenalty();
        markOrderRefundPending();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.FAILED, null));
        cancelSucceeds();

        penaltyExecutor.execute(penaltyId);
        refundExecutor.execute(refundId);

        assertThat(penaltyRepository.findById(penaltyId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.FAILED);
        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus())
                .isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CANCELLED);
    }

    // ---- 승인 보상 (SEQ-08) -------------------------------------------------

    @Test
    @DisplayName("승인 후 확정 실패는 보상 환불을 만들고 매물을 재공개한다")
    void approvalCompensation() {
        jdbcClient.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id")
                .param("id", listingId).update();
        // 이 결제에는 주문이 없다 — 확정이 끝내 실패한 상황이다.
        jdbcClient.sql("DELETE FROM `order` WHERE id = :id").param("id", orderId).update();

        compensationTransactions.compensate(paymentId, "pk-original");

        Refund refund = refundRepository.findByPaymentId(paymentId).orElseThrow();
        assertThat(refund.getCause()).isEqualTo(RefundCause.APPROVAL_COMPENSATION);
        // 보상 환불만 order_id가 NULL이다 — 주문이 애초에 만들어지지 않았다.
        assertThat(refund.getOrderId()).isNull();
        assertThat(refund.getAmount()).isEqualTo(TOTAL);
        assertThat(listingStatus()).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("판매자가 정지 중이면 보상으로 풀린 매물은 판매 중이 아니라 정지로 간다")
    void compensationRespectsSellerSuspension() {
        jdbcClient.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id")
                .param("id", listingId).update();
        jdbcClient.sql("DELETE FROM `order` WHERE id = :id").param("id", orderId).update();
        jdbcClient.sql("UPDATE `user` SET seller_status = 'PERMANENTLY_SUSPENDED' WHERE id = :id")
                .param("id", SELLER).update();

        compensationTransactions.compensate(paymentId, "pk-original");

        assertThat(listingStatus()).isEqualTo("SUSPENDED_BY_POLICY");
    }

    @Test
    @DisplayName("보상 환불의 카드 취소가 확정되면 결제가 상쇄된다")
    void compensationCancelsPayment() {
        jdbcClient.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id")
                .param("id", listingId).update();
        jdbcClient.sql("DELETE FROM `order` WHERE id = :id").param("id", orderId).update();
        compensationTransactions.compensate(paymentId, "pk-original");
        cancelSucceeds();

        refundExecutor.execute(refundRepository.findByPaymentId(paymentId).orElseThrow().getId());

        assertThat(paymentRepository.findById(paymentId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.CANCELLED);
    }

    // ---- 결제 조회 --------------------------------------------------------

    @Test
    @DisplayName("결제 조회는 제공자 식별자를 하나도 노출하지 않는다")
    void paymentDetailHidesProviderIdentifiers() throws Exception {
        String body = mockMvc.perform(get("/api/payments/" + paymentId)
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(BUYER, Role.USER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("PAID"))
                .andExpect(jsonPath("$.totalAmount").value(TOTAL))
                .andExpect(jsonPath("$.nextAction").exists())
                // listingVersion은 ADMIN에게만 준다.
                .andExpect(jsonPath("$.listingVersion").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        assertThat(body)
                .doesNotContain("providerIdempotencyKey")
                .doesNotContain("providerOrderId")
                .doesNotContain("providerPaymentKey")
                .doesNotContain("unknownSince")
                .doesNotContain("requestFingerprint");
    }

    @Test
    @DisplayName("타인의 결제는 403이고, 관리자에게만 listingVersion이 붙는다")
    void paymentDetailOwnership() throws Exception {
        mockMvc.perform(get("/api/payments/" + paymentId)
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(SELLER, Role.USER)))
                .andExpect(status().isForbidden());

        TestAdmins.grant(jdbcClient, 9999L);
        mockMvc.perform(get("/api/payments/" + paymentId)
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(9999L, Role.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listingVersion").isNumber());

        mockMvc.perform(get("/api/payments/999999")
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(BUYER, Role.USER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));
    }

    // ---- 겹침과 중간 꺼짐 ---------------------------------------------------

    @Test
    @DisplayName("같은 환불을 두 번 실행해도 같은 키로만 취소하고 한 번만 확정한다 (AP-ORDER-008)")
    void concurrentExecutionsCancelWithOneKeyAndFinalizeOnce() throws Exception {
        long refundId = newRefund(RefundCause.SELLER_CANCEL);
        markOrderRefundPending();
        cancelSucceeds();

        // 둘 다 토스에 취소를 보낸 뒤 결제 행 앞에 선다.
        Contention.collide(jdbcClient, transactionManager, "payment", paymentId,
                () -> executeQuietly(refundId), () -> executeQuietly(refundId));

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(cardPaymentGateway, times(2)).cancel(keys.capture(), anyString(), any());
        // 같은 키라 토스가 두 번째 요청에는 첫 결과를 돌려준다. 돈은 한 번 돌아간다.
        assertThat(keys.getAllValues().get(1)).isEqualTo(keys.getAllValues().get(0));
        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM notification WHERE type = 'REFUND_COMPLETED'")
                .query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("토스가 취소한 직후 서버가 꺼져도 같은 키로 다시 보내 끝낸다 (AP-ORDER-008)")
    void crashAfterProviderCancelIsFinishedWithTheSameKey() {
        long refundId = newRefund(RefundCause.SELLER_CANCEL);
        markOrderRefundPending();
        // 취소는 됐지만 결과를 적기 전에 죽었다. Error는 실행기가 잡지 않아 프로세스가 죽은 것과 같은 상태가 남는다.
        given(cardPaymentGateway.cancel(anyString(), anyString(), any()))
                .willThrow(new Error("서버가 꺼졌다"))
                .willReturn(new CardPaymentGateway.CardCancellation(ProviderOutcome.SUCCEEDED, "ck-1"));
        assertThatThrownBy(() -> refundExecutor.execute(refundId)).isInstanceOf(Error.class);
        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus()).isEqualTo(RefundStatus.REQUESTED);
        jdbcClient.sql("UPDATE refund SET created_at = created_at - INTERVAL 1 HOUR, updated_at = updated_at - INTERVAL 1 HOUR")
                .update();

        scheduler().executeRequested();

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(cardPaymentGateway, times(2)).cancel(keys.capture(), anyString(), any());
        assertThat(keys.getAllValues().get(1)).isEqualTo(keys.getAllValues().get(0));
        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
    }

    /** 진 쪽은 주문의 낙관적 잠금에서 밀려난다. 스케줄러도 이 예외를 적고 다음 주기로 넘어간다. */
    private Void executeQuietly(long refundId) {
        try {
            refundExecutor.execute(refundId);
        } catch (ConcurrencyFailureException e) {
            // 이미 확정된 뒤다.
        }
        return null;
    }

    // ---- 스케줄러의 순서 ----------------------------------------------------

    @Test
    @DisplayName("서버가 오래 꺼져 있었어도 미확정 페널티는 끝내기 전에 한 번 더 청구한다 (ESCROW-PT-002)")
    void longUnknownPenaltyIsRetriedBeforeGivingUp() {
        long penaltyId = newPenalty();
        leaveUnknownSinceLongAgo("cancellation_penalty", penaltyId);
        noSuchChargeAtProvider();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-penalty"));

        scheduler().chargePenalties();

        assertThat(penaltyRepository.findById(penaltyId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
        verify(pointService).award(eq(BUYER), eq(21_300), eq(penaltyId));
    }

    @Test
    @DisplayName("서버가 오래 꺼져 있었어도 미확정 환불은 사람에게 넘기기 전에 한 번 더 보낸다 (AP-ORDER-008)")
    void longUnknownRefundIsResentBeforeEscalation() {
        long refundId = newRefund(RefundCause.SELLER_CANCEL);
        markOrderRefundPending();
        leaveUnknownSinceLongAgo("refund", refundId);
        cancelSucceeds();

        scheduler().reconcileUnknown();

        assertThat(refundRepository.findById(refundId).orElseThrow().getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
    }

    @Test
    @DisplayName("응답을 잃은 페널티는 카드가 바뀌었어도 조회부터 해 두 번 청구하지 않는다 (ESCROW-PT-002)")
    void unknownPenaltyIsLookedUpBeforeChargingAnotherCard() {
        long penaltyId = newPenalty();
        given(cardPaymentGateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("timeout"));
        penaltyExecutor.execute(penaltyId);
        jdbcClient.sql("""
                INSERT INTO payment_method
                    (id, user_id, billing_key, issuer_code, masked_number, alias, status, created_at, updated_at)
                VALUES (:id, :userId, 'bk-new-card', 'KB', '100576******1111', '새 카드', 'ACTIVE', NOW(6), NOW(6))
                """).param("id", SELLER_CARD + 1).param("userId", SELLER).update();
        given(cardPaymentGateway.lookupByOrderId(anyString(), eq(CardPaymentGateway.Merchant.BILLING)))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-penalty"));

        penaltyExecutor.execute(penaltyId);

        assertThat(penaltyRepository.findById(penaltyId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
        verify(cardPaymentGateway, times(1)).approve(anyString(), anyString(), anyString(), anyString(), anyInt());
        verify(cardPaymentGateway, never()).approve(anyString(), anyString(), eq("bk-new-card"), anyString(), anyInt());
    }

    // ---- 도우미 -----------------------------------------------------------

    /** 앞서 보낸 페널티 청구가 토스에 닿지 못했다. */
    private void noSuchChargeAtProvider() {
        given(cardPaymentGateway.lookupByOrderId(anyString(), eq(CardPaymentGateway.Merchant.BILLING)))
                .willReturn(new CardPaymentGateway.CardApproval(ProviderOutcome.FAILED, null));
    }

    /** 테스트에서는 스케줄러 빈이 뜨지 않아 직접 만든다. */
    private RefundScheduler scheduler() {
        return new RefundScheduler(refundRepository, penaltyRepository, refundExecutor, penaltyExecutor);
    }

    /** 미확정으로 적힌 직후 서버가 꺼졌다가 한참 뒤에 켜진 모양이다. */
    private void leaveUnknownSinceLongAgo(String table, long id) {
        jdbcClient.sql("""
                        UPDATE %s SET status = 'UNKNOWN', created_at = UTC_TIMESTAMP(6) - INTERVAL 1 HOUR,
                                      updated_at = UTC_TIMESTAMP(6) - INTERVAL 1 HOUR
                        WHERE id = :id
                        """.formatted(table)).param("id", id).update();
    }

    private void cancelSucceeds() {
        given(cardPaymentGateway.cancel(anyString(), anyString(), any()))
                .willReturn(new CardPaymentGateway.CardCancellation(ProviderOutcome.SUCCEEDED, "ck-1"));
    }

    private long newRefund(RefundCause cause) {
        return refundRepository.saveAndFlush(Refund.requested(
                orderId, paymentId, TOTAL, cause, ProviderOrderIds.nextIdempotencyKey())).getId();
    }

    private long newPenalty() {
        return penaltyRepository.saveAndFlush(CancellationPenalty.requested(
                orderId, SELLER, TOTAL, ProviderOrderIds.nextIdempotencyKey())).getId();
    }

    /** 관리자 대사로 성공 확정된 결제처럼 결제 키 없이 둔다. */
    private void clearPaymentKey() {
        jdbcClient.sql("UPDATE payment SET provider_payment_key = NULL WHERE id = :id")
                .param("id", paymentId).update();
    }

    private void markOrderRefundPending() {
        jdbcClient.sql("UPDATE `order` SET status = 'REFUND_PENDING' WHERE id = :id")
                .param("id", orderId).update();
    }

    private String listingStatus() {
        return jdbcClient.sql("SELECT status FROM listing WHERE id = :id")
                .param("id", listingId).query(String.class).single();
    }

    private long insertSucceededPayment() {
        Payment payment = paymentRepository.saveAndFlush(Payment.forHuman(
                listingId, BUYER, null, 105_000, 2, 3_000, "SHIPPING", 0, "refund-test-order", null, null));
        jdbcClient.sql("""
                        UPDATE payment SET status = 'SUCCEEDED', provider_payment_key = 'pk-original'
                        WHERE id = :id
                        """)
                .param("id", payment.getId()).update();
        return payment.getId();
    }

    private long insertOrder() {
        return orderRepository.saveAndFlush(Order.paid(
                paymentId, listingId, BUYER, null,
                105_000, 2, 3_000, TOTAL, "SHIPPING")).getId();
    }

    private long insertListing() {
        jdbcClient.sql("""
                        INSERT INTO listing
                            (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                             seat_numbers, seller_attested_adjacent, delivery, price, face_value,
                             status, created_at, updated_at)
                        VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                                '[5,7]', TRUE, '["SHIPPING"]', 105000, 105000, 'SOLD', NOW(6), NOW(6))
                        """)
                .param("seller", SELLER).param("session", SESSION).update();
        return jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    private void insertSellerCard() {
        jdbcClient.sql("""
                        INSERT INTO payment_method
                            (id, user_id, billing_key, issuer_code, masked_number, alias, status,
                             created_at, updated_at)
                        VALUES (:id, :userId, 'bk-seller', 'SHINHAN', '100576******8098', '신한',
                                'ACTIVE', NOW(6), NOW(6))
                        """)
                .param("id", SELLER_CARD).param("userId", SELLER).update();
    }

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                        INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                        VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                        """)
                .param("id", id).param("email", email).param("nickname", nickname).update();
    }
}
