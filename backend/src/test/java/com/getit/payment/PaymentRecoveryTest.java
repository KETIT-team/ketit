package com.getit.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.getit.TestcontainersConfiguration;
import com.getit.agent.Agent;
import com.getit.agent.AgentRepository;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ChatRoomService;
import com.getit.contract.NotificationService;
import com.getit.contract.ProviderOutcome;
import com.getit.order.OrderRepository;
import com.getit.refund.RefundCause;
import com.getit.refund.RefundRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 카드가 긁힌 <b>뒤에</b> 결과를 잃은 결제의 복구({@code AP-PAY-006~008}·{@code AP-REC-002}).
 *
 * <p>여기서 지키는 것은 하나다 — <b>승인을 이미 보낸 결제는, 승인되지 않았다는 근거 없이 실패로
 * 적지 않는다.</b> 실패로 적으면 매물이 다시 팔리고 구매자의 돈은 아무 기록 없이 남는다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class PaymentRecoveryTest {

    private static final long BUYER = 97001L;
    private static final long SELLER = 97002L;
    private static final long CARD = 97011L;
    private static final long PERFORMANCE = 97021L;
    private static final long SESSION = 97031L;
    private static final int PRICE = 100_000;

    @Autowired private JdbcClient jdbc;
    @Autowired private PaymentRepository payments;
    @Autowired private PaymentFinalizer finalizer;
    @Autowired private PaymentOrchestrator orchestrator;
    @Autowired private ApprovalCompensationService compensation;
    @Autowired private ApprovalCompensationTransactions compensationTransactions;
    @Autowired private AgentRepository agents;
    @Autowired private OrderRepository orders;
    @Autowired private RefundRepository refunds;
    @Autowired private PlatformTransactionManager transactionManager;

    @MockitoBean private CardPaymentGateway gateway;
    @MockitoBean private ChatRoomService chat;
    @MockitoSpyBean private NotificationService notifications;

    @BeforeEach
    void seed() {
        insertUser(BUYER, "buyer");
        insertUser(SELLER, "seller");
        jdbc.sql("""
                INSERT INTO payment_method
                    (id, user_id, billing_key, issuer_code, masked_number, alias, status, created_at, updated_at)
                VALUES (:id, :user, 'bk-recovery', 'SHINHAN', '100576******8098', '카드', 'ACTIVE', NOW(6), NOW(6))
                """).param("id", CARD).param("user", BUYER).update();
        jdbc.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-RECOVERY', '복구 공연', '2026-09-01', '2027-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbc.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :performance, DATE_ADD(NOW(6), INTERVAL 30 DAY), NOW(6))
                """).param("id", SESSION).param("performance", PERFORMANCE).update();
    }

    // ---- 같은 키로 다시 보낼 수 없는 결제 -------------------------------------

    @Test
    @DisplayName("ESCROW-BUY-005: 수동 결제는 등록 카드가 남아 있어도 대사에서 승인을 재전송하지 않는다")
    void humanPaymentWithBillingKeyIsOnlyLookedUp() {
        long listing = listing("PAYMENT_PENDING");
        long payment = payments.saveAndFlush(Payment.forHuman(
                listing, BUYER, CARD, PRICE, 1, 0, "PIN", 0, "order-manual-card", null, null)).getId();
        interruptAfterApproval(payment);
        lookupAnswers(ProviderOutcome.UNKNOWN, null);

        reconcile();

        verify(gateway, never()).approve(anyString(), anyString(), anyString(), anyString(), anyInt());
        assertThat(payments.findById(payment).orElseThrow().getStatus()).isEqualTo(PaymentStatus.REVIEW_REQUIRED);
        assertThat(listingStatus(listing)).isEqualTo("PAYMENT_PENDING");
        assertThat(orders.findByPaymentId(payment)).isEmpty();
    }

    @Test
    @DisplayName("위젯 결제가 승인 직후 끊겨도 실패로 적지 않고 주문 조회로 완성한다")
    void widgetPaymentLostAfterApprovalIsCompletedByLookup() {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-widget");
        interruptAfterApproval(payment);
        lookupAnswers(ProviderOutcome.SUCCEEDED, "pk-real");

        reconcile();

        Payment after = payments.findById(payment).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(after.getProviderPaymentKey()).isEqualTo("pk-real");
        assertThat(orders.findByPaymentId(payment).orElseThrow().getDeliveryMethod()).isEqualTo("PIN");
        assertThat(listingStatus(listing)).isEqualTo("SOLD");
    }

    @Test
    @DisplayName("거래방식을 남기기 전에 시작한 결제도 주문을 만든다")
    void paymentStartedBeforeDeliveryMethodColumnStillCreatesOrder() {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-before-v27");
        jdbc.sql("UPDATE payment SET delivery_method = NULL WHERE id = :id").param("id", payment).update();
        finalizer.commitIdempotencyMarker(payment);

        finalizer.finalizeSuccess(payment, "pk-before-v27", Instant.now());

        assertThat(orders.findByPaymentId(payment).orElseThrow().getDeliveryMethod()).isEqualTo("OTHER");
    }

    @Test
    @DisplayName("위젯 결제를 조회로도 판별하지 못하면 매물을 풀지 않고 사람에게 넘긴다")
    void widgetPaymentUndeterminedGoesToReview() {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-widget-unknown");
        interruptAfterApproval(payment);
        // 문서 상점 테스트 키는 주문 조회를 지원하지 않아 언제나 판별 불가다.
        lookupAnswers(ProviderOutcome.UNKNOWN, null);

        reconcile();

        assertThat(payments.findById(payment).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.REVIEW_REQUIRED);
        assertThat(listingStatus(listing)).isEqualTo("PAYMENT_PENDING");
        // 사람이 산 결제다. 등록한 적 없는 자동구매 이야기를 하지 않는다. 매물 화면은 "결제 진행 중이라
        // 구매할 수 없어요"라 정작 그 결제를 한 사람에게 아무것도 말하지 않으므로, 그 결제의 상태 화면을 연다.
        verify(notifications).notify(eq(BUYER), eq("PURCHASE_REVIEW_REQUIRED"), eq(listing),
                anyString(), anyString(), eq("/payments/" + payment));
    }

    @Test
    @DisplayName("조회 결과 승인된 적이 없으면 매물을 풀고, 자동구매가 아니라 그 구매가 끝났다고 알린다")
    void widgetPaymentNeverApprovedIsReleased() {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-widget-expired");
        interruptAfterApproval(payment);
        lookupAnswers(ProviderOutcome.FAILED, null);

        reconcile();

        assertThat(payments.findById(payment).orElseThrow().getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(listingStatus(listing)).isEqualTo("AVAILABLE");
        verify(notifications).notify(eq(BUYER), eq("PURCHASE_ABANDONED"), eq(listing),
                anyString(), anyString(), eq("/tickets/" + listing));
    }

    @Test
    @DisplayName("승인을 보낸 뒤 카드가 해지돼 빌링키가 사라져도 실패로 적지 않는다")
    void revokedCardAfterApprovalIsLookedUp() {
        long listing = listing("PAYMENT_PENDING");
        long payment = agentPayment(listing);
        interruptAfterApproval(payment);
        revokeCard();
        lookupAnswers(ProviderOutcome.SUCCEEDED, "pk-agent");

        reconcile();

        assertThat(payments.findById(payment).orElseThrow().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(orders.findByPaymentId(payment)).isPresent();
        assertThat(listingStatus(listing)).isEqualTo("SOLD");
        verify(gateway, never()).approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("승인을 보내기 전에 빌링키가 없으면 발행 표시도 남기지 않고 실패로 끝낸다")
    void missingBillingKeyBeforeApprovalFailsWithoutMarker() {
        long listing = listing("PAYMENT_PENDING");
        long payment = agentPayment(listing);
        revokeCard();

        orchestrator.authorize(payment);

        Payment after = payments.findById(payment).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PaymentStatus.FAILED);
        // 멱등키가 있다는 것은 "승인을 보냈다"는 뜻이다. 보내지 않았으면 남기지 않는다.
        assertThat(after.getProviderIdempotencyKey()).isNull();
        assertThat(listingStatus(listing)).isEqualTo("AVAILABLE");
        verify(gateway, never()).approve(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("이미 승인을 보낸 결제는 재개 스캔과 겹쳐도 빌링키가 없다는 이유로 실패시키지 않는다")
    void alreadyIssuedPaymentIsNotFailedByResume() {
        long listing = listing("PAYMENT_PENDING");
        long payment = agentPayment(listing);
        finalizer.commitIdempotencyMarker(payment);
        revokeCard();

        orchestrator.authorize(payment);

        assertThat(payments.findById(payment).orElseThrow().getStatus()).isEqualTo(PaymentStatus.REQUESTED);
        assertThat(listingStatus(listing)).isEqualTo("PAYMENT_PENDING");
    }

    @Test
    @DisplayName("조회로 승인을 확인했는데 주문을 못 만들면 보상 환불로 넘어간다")
    void lookupSuccessThatCannotBeFinalizedIsCompensated() {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-widget-broken");
        interruptAfterApproval(payment);
        lookupAnswers(ProviderOutcome.SUCCEEDED, "pk-charged");
        orderCreationFails();

        reconcile();

        assertThat(refunds.findByPaymentId(payment)).get()
                .satisfies(refund -> assertThat(refund.getCause()).isEqualTo(RefundCause.APPROVAL_COMPENSATION));
        assertThat(payments.findById(payment).orElseThrow().getProviderPaymentKey()).isEqualTo("pk-charged");
        assertThat(listingStatus(listing)).isEqualTo("AVAILABLE");
    }

    // ---- 보상의 원자성 -------------------------------------------------------

    @Test
    @DisplayName("보상 도중 하나라도 실패하면 환불·매물·결제가 함께 되돌아간다")
    void compensationIsAtomic() {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-atomic");
        interruptAfterApproval(payment);
        orderCreationFails();
        willThrow(new IllegalStateException("알림 저장 실패")).given(notifications).notify(
                anyLong(), eq("PURCHASE_COMPENSATED"), any(), anyString(), anyString(), any());

        assertThatThrownBy(() -> compensation.recover(payment, "pk-charged", Instant.now(), null))
                .isInstanceOf(IllegalStateException.class);

        // 절반만 남으면 "환불은 잡혔는데 매물은 잠긴" 결제가 된다. 전부 남거나 전부 없어야
        // 다음 대사가 처음부터 다시 할 수 있다.
        assertThat(refunds.findByPaymentId(payment)).isEmpty();
        assertThat(listingStatus(listing)).isEqualTo("PAYMENT_PENDING");
        assertThat(payments.findById(payment).orElseThrow().getStatus()).isEqualTo(PaymentStatus.REQUESTED);
    }

    /**
     * 확정이 커밋됐는데 DB의 응답만 끊기면 부른 쪽은 실패로 보고 보상으로 넘어온다. 그대로 환불을 만들면 표를 받은
     * 구매자에게 돈까지 돌려준다.
     */
    @Test
    @DisplayName("주문이 이미 만들어진 결제에는 보상 환불을 만들지 않는다")
    void compensationLeavesCompletedOrderAlone() {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-commit-ack-lost");
        finalizer.commitIdempotencyMarker(payment);
        finalizer.finalizeSuccess(payment, "pk-done", Instant.now());

        compensationTransactions.compensate(payment, "pk-done");

        assertThat(refunds.findByPaymentId(payment)).isEmpty();
        assertThat(listingStatus(listing)).isEqualTo("SOLD");
        verify(notifications, never()).notify(
                anyLong(), eq("PURCHASE_COMPENSATED"), any(), anyString(), anyString(), any());
    }

    // ---- 가격제안 결제 -------------------------------------------------------

    @Test
    @DisplayName("제안가 결제를 나중에 성공으로 확정해도 그 제안은 PAID가 된다")
    void lateConfirmationMarksTheOfferPaid() {
        long listing = listing("PAYMENT_PENDING");
        long offer = acceptedOffer(listing, 90_000);
        long payment = humanPayment(listing, 90_000, "order-offer");
        finalizer.commitIdempotencyMarker(payment);
        finalizer.markUnderReview(payment, Instant.now());

        // 관리자 대사가 부르는 것과 같은 호출이다. 제안 번호를 알지 못한다.
        finalizer.finalizeSuccess(payment, null, Instant.now());

        assertThat(orders.findByPaymentId(payment)).isPresent();
        assertThat(offerStatus(offer)).isEqualTo("PAID");
    }

    @Test
    @DisplayName("제안가와 다른 금액으로 낸 결제는 그 제안을 PAID로 만들지 않는다")
    void differentPriceDoesNotTouchTheOffer() {
        long listing = listing("PAYMENT_PENDING");
        long offer = acceptedOffer(listing, 90_000);
        long payment = humanPayment(listing, PRICE, "order-list-price");
        finalizer.commitIdempotencyMarker(payment);

        finalizer.finalizeSuccess(payment, "pk-list-price", Instant.now());

        assertThat(offerStatus(offer)).isEqualTo("ACCEPTED");
    }

    // ---- 미확정 전환과 성공 확정의 경합 ------------------------------------------

    /**
     * 유예는 승인을 <b>발행한 시각</b>부터 잰다. 자동구매 재개(AP-REC-002)는 오래전에 만든 미발행 결제에 마커를
     * 이제 막 커밋하고 승인을 보낸다 — 만든 시각으로 재면 응답을 기다리는 바로 그 결제를 미확정으로 끌어간다.
     */
    @Test
    @DisplayName("오래전에 만들었어도 방금 승인을 보낸 결제는 미확정 스캔이 건드리지 않는다")
    void justIssuedOldPaymentIsLeftToItsRequest() {
        long listing = listing("PAYMENT_PENDING");
        long payment = agentPayment(listing);
        jdbc.sql("UPDATE payment SET created_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 HOUR) WHERE id = :id")
                .param("id", payment).update();
        finalizer.commitIdempotencyMarker(payment);

        new ReconciliationScheduler(payments, finalizer, orchestrator, gateway).reconcileIssuedUnsettled();

        assertThat(payments.findById(payment).orElseThrow().getStatus()).isEqualTo(PaymentStatus.REQUESTED);
    }

    /**
     * 미확정 전환은 읽고-고쳐-쓰기다. 잠그지 않고 읽으면 성공 확정이 커밋되기 직전의 REQUESTED를 보고 통과한 뒤,
     * 커밋된 SUCCEEDED 위에 UNKNOWN을 쓴다 — 엔터티 전체를 쓰므로 승인 키까지 지워진다. 그 결제는 주문이 있는
     * 채로 다시 대사에 오른다.
     */
    @Test
    @DisplayName("성공 확정이 커밋되는 순간 겹친 미확정 전환은 SUCCEEDED와 승인 키를 덮어쓰지 않는다")
    void markUnknownDoesNotOverwriteConcurrentSuccess() throws Exception {
        long listing = listing("PAYMENT_PENDING");
        long payment = agentPayment(listing);
        finalizer.commitIdempotencyMarker(payment);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<?> late = tx.execute(status -> {
                jdbc.sql("UPDATE payment SET status = 'SUCCEEDED', provider_payment_key = 'pk-won' WHERE id = :id")
                        .param("id", payment).update();
                java.util.concurrent.Future<?> started = pool.submit(() -> finalizer.markUnknown(payment, Instant.now()));
                awaitLockWaitOnPayment();
                return started;
            });
            late.get(30, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        Payment after = payments.findById(payment).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(after.getProviderPaymentKey()).isEqualTo("pk-won");
    }

    /**
     * 실패로 끝난 결제에 뒤늦게 성공이 도착해도 주문을 만들지 않는다. 실패 확정이 매물을 이미 다시 팔았으므로, 주문을
     * 만들면 AVAILABLE 매물에 주문이 붙는다(다른 구매자가 사면 이중 판매다). 돈은 나갔으니 보상 환불로 상쇄한다.
     */
    @Test
    @DisplayName("실패로 끝난 결제에 늦게 온 승인은 주문을 만들지 않고 보상 환불로 상쇄한다")
    void lateSuccessOnFailedPaymentIsCompensated() {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-late-success");
        finalizer.commitIdempotencyMarker(payment);
        finalizer.finalizeFailure(payment);

        orchestrator.apply(payment, new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-late"));

        assertThat(orders.findByPaymentId(payment)).isEmpty();
        assertThat(listingStatus(listing)).isEqualTo("AVAILABLE");
        assertThat(refunds.findByPaymentId(payment)).get()
                .satisfies(refund -> assertThat(refund.getCause()).isEqualTo(RefundCause.APPROVAL_COMPENSATION));
    }

    /**
     * 선점 뒤 2분 넘게 멈춘 수동 결제는 정리돼(FAILED) 매물이 다시 팔린다. 멈췄던 요청이 깨어나 그 실패한 결제에 마커를
     * 커밋하면 카드가 실제로 청구되고, 다른 구매자가 이미 잡은 매물을 두고 보상 환불까지 간다(FAILED는 종결, ERD §5.3).
     */
    @Test
    @DisplayName("정리된 결제에는 마커를 커밋하지 않아 승인이 나가지 않는다")
    void noMarkerOnReleasedPayment() {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-released");
        finalizer.releaseStalledHumanPayment(payment);

        assertThat(finalizer.commitIdempotencyMarker(payment)).isNull();
        assertThat(payments.findById(payment)).get()
                .satisfies(p -> assertThat(p.getProviderIdempotencyKey()).isNull());
    }

    /** 다른 결제가 다시 잡은 매물을 앞 결제의 보상·실패 정리가 판매 중으로 되돌리면 같은 표가 두 번 팔릴 수 있다. */
    @Test
    @DisplayName("보상 환불은 다른 결제가 다시 잡은 매물을 판매 중으로 되돌리지 않는다")
    void compensationLeavesListingHeldByAnotherPayment() {
        long listing = listing("PAYMENT_PENDING");
        long first = humanPayment(listing, PRICE, "order-first");
        finalizer.commitIdempotencyMarker(first);
        finalizer.finalizeFailure(first);
        // 매물이 다시 팔려 두 번째 결제가 잡았다.
        jdbc.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id").param("id", listing).update();
        humanPayment(listing, PRICE, "order-second");

        orchestrator.apply(first, new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-late-first"));

        assertThat(listingStatus(listing)).isEqualTo("PAYMENT_PENDING");
        assertThat(refunds.findByPaymentId(first)).get()
                .satisfies(refund -> assertThat(refund.getCause()).isEqualTo(RefundCause.APPROVAL_COMPENSATION));
    }

    /**
     * 마커 커밋이 겹치면 두 실행이 각자 새 키를 채번해 승인을 두 번 보낸다 — 제공자의 멱등 보장은 키가 같을 때만이다.
     * 잠그고 읽으면 늦은 쪽이 먼저 커밋된 키를 보고 그대로 쓴다.
     */
    @Test
    @DisplayName("동시에 마커를 커밋해도 두 실행이 같은 멱등키를 쓴다")
    void concurrentMarkerCommitsShareOneKey() throws Exception {
        long listing = listing("PAYMENT_PENDING");
        long payment = agentPayment(listing);

        String key = whileHoldingPaymentRow(payment,
                "UPDATE payment SET provider_idempotency_key = 'key-first' WHERE id = :id",
                () -> finalizer.commitIdempotencyMarker(payment));

        assertThat(key).isEqualTo("key-first");
        assertThat(payments.findById(payment).orElseThrow().getProviderIdempotencyKey()).isEqualTo("key-first");
    }

    /**
     * 멈춘 수동 결제 정리는 "멱등키가 없다"를 보고 실패로 적는다. 그 판단을 잠그지 않고 하면, 같은 순간 커밋된 마커를
     * 못 보고 FAILED와 키 NULL을 덮어써 승인이 나간 결제를 청구 없는 실패로 만든다.
     */
    @Test
    @DisplayName("멈춘 수동 결제 정리는 그 순간 커밋된 마커를 보고 물러난다")
    void stalledReleaseBacksOffFromConcurrentMarker() throws Exception {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-stalled-race");

        Long released = whileHoldingPaymentRow(payment,
                "UPDATE payment SET provider_idempotency_key = 'key-issued' WHERE id = :id",
                () -> finalizer.releaseStalledHumanPayment(payment));

        assertThat(released).isNull();
        Payment after = payments.findById(payment).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PaymentStatus.REQUESTED);
        assertThat(after.getProviderIdempotencyKey()).isEqualTo("key-issued");
        assertThat(listingStatus(listing)).isEqualTo("PAYMENT_PENDING");
    }

    @Test
    @DisplayName("같은 결제의 보상이 두 번 겹쳐도 환불은 하나다 (AP-PAY-008)")
    void concurrentCompensationsCreateOneRefund() throws Exception {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-compensate-race");
        interruptAfterApproval(payment);

        com.getit.Contention.collide(jdbc, transactionManager, "payment", payment,
                () -> compensateQuietly(payment), () -> compensateQuietly(payment));

        assertThat(jdbc.sql("SELECT COUNT(*) FROM refund").query(Integer.class).single()).isEqualTo(1);
        assertThat(listingStatus(listing)).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("주문 확정과 보상이 겹치면 주문이나 환불 가운데 하나만 생긴다 (AP-PAY-008)")
    void confirmationAndCompensationHaveOneWinner() throws Exception {
        long listing = listing("PAYMENT_PENDING");
        long payment = humanPayment(listing, PRICE, "order-confirm-compensate");
        interruptAfterApproval(payment);

        com.getit.Contention.collide(jdbc, transactionManager, "payment", payment,
                () -> compensateQuietly(payment),
                () -> {
                    try {
                        finalizer.finalizeSuccess(payment, "pk-charged", Instant.now());
                    } catch (RuntimeException e) {
                        // 진 쪽은 물러난다.
                    }
                    return null;
                });

        int orders = jdbc.sql("SELECT COUNT(*) FROM `order`").query(Integer.class).single();
        int refundRows = jdbc.sql("SELECT COUNT(*) FROM refund").query(Integer.class).single();
        assertThat(orders + refundRows).isEqualTo(1);
        assertThat(listingStatus(listing)).isEqualTo(orders == 1 ? "SOLD" : "AVAILABLE");
    }

    private Void compensateQuietly(long payment) {
        try {
            compensationTransactions.compensate(payment, "pk-charged");
        } catch (org.springframework.dao.ConcurrencyFailureException e) {
            // 진 쪽은 되돌아가고 다음 대사가 다시 본다.
        }
        return null;
    }

    /** 결제 행에 쓰기를 쥔 채 {@code contender}를 띄우고, 그것이 행 잠금을 기다리는 것을 본 뒤 커밋한다. */
    private <T> T whileHoldingPaymentRow(long payment, String write, java.util.concurrent.Callable<T> contender)
            throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<T> late = tx.execute(status -> {
                jdbc.sql(write).param("id", payment).update();
                java.util.concurrent.Future<T> started = pool.submit(contender);
                awaitLockWaitOnPayment();
                return started;
            });
            return late.get(30, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private void awaitLockWaitOnPayment() {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.sql("""
                            SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                            JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                            WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'payment'
                            """).query(Integer.class).single();
            if (waiting > 0) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        throw new AssertionError("미확정 전환이 payment 행 잠금을 기다리지 않았다");
    }

    // ---- 도우미 -------------------------------------------------------------

    /** 발행 표시를 커밋하고 승인을 보낸 직후 프로세스가 죽은 상태를 만든다. */
    private void interruptAfterApproval(long payment) {
        finalizer.commitIdempotencyMarker(payment);
        jdbc.sql("""
                UPDATE payment SET created_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 HOUR),
                                   updated_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 HOUR)
                WHERE id = :id
                """).param("id", payment).update();
    }

    /** 재기동 뒤 대사가 도는 순서 그대로다 — 미확정으로 옮기고, 유예가 지나면 판별한다. */
    private void reconcile() {
        ReconciliationScheduler scheduler =
                new ReconciliationScheduler(payments, finalizer, orchestrator, gateway);
        scheduler.reconcileIssuedUnsettled();
        jdbc.sql("UPDATE payment SET unknown_since = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 10 MINUTE)").update();
        scheduler.reconcileUnknown();
    }

    private void lookupAnswers(ProviderOutcome outcome, String paymentKey) {
        given(gateway.lookupByOrderId(anyString(), any()))
                .willReturn(new CardPaymentGateway.CardApproval(outcome, paymentKey));
    }

    private void orderCreationFails() {
        willThrow(new IllegalStateException("채팅방 개설 실패"))
                .given(chat).openForOrder(anyLong(), anyLong(), anyLong());
    }

    private void revokeCard() {
        jdbc.sql("UPDATE payment_method SET status = 'REVOKED', billing_key = NULL WHERE id = :id")
                .param("id", CARD).update();
    }

    private long humanPayment(long listing, int unitPrice, String orderId) {
        return payments.saveAndFlush(Payment.forHuman(
                listing, BUYER, null, unitPrice, 1, 0, "PIN", 0, orderId, null, null)).getId();
    }

    private long agentPayment(long listing) {
        long agent = agents.saveAndFlush(Agent.register(
                BUYER, CARD, PERFORMANCE, null, PRICE, 1, null, List.of(), null, null, List.of(),
                null, null, null, null, false, List.of(), null,
                Instant.now().plus(3, ChronoUnit.HOURS))).getId();
        jdbc.sql("UPDATE agent SET status = 'PAYMENT_PENDING' WHERE id = :id").param("id", agent).update();
        return payments.saveAndFlush(Payment.forAgent(
                listing, agent, BUYER, CARD, PRICE, 1, 0, "PIN", "order-agent-" + agent)).getId();
    }

    private long acceptedOffer(long listing, int price) {
        jdbc.sql("""
                INSERT INTO price_offer (listing_id, buyer_id, offered_price, status, expires_at, created_at, updated_at)
                VALUES (:listing, :buyer, :price, 'ACCEPTED',
                        DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 MINUTE), NOW(6), NOW(6))
                """).param("listing", listing).param("buyer", BUYER).param("price", price).update();
        return jdbc.sql("SELECT MAX(id) FROM price_offer").query(Long.class).single();
    }

    private String offerStatus(long offer) {
        return jdbc.sql("SELECT status FROM price_offer WHERE id = :id").param("id", offer)
                .query(String.class).single();
    }

    private String listingStatus(long listing) {
        return jdbc.sql("SELECT status FROM listing WHERE id = :id").param("id", listing)
                .query(String.class).single();
    }

    private long listing(String status) {
        jdbc.sql("""
                INSERT INTO listing
                    (seller_id, session_id, type, quantity, seat_type, seat_grade, floor, row_no, seat_numbers,
                     seller_attested_adjacent, delivery, price, face_value, status, created_at, updated_at)
                VALUES (:seller, :session, 'FIXED', 1, 'RESERVED', 'VIP', 1, '12', '[5]', TRUE,
                        '["PIN","ONSITE"]', :price, :price, :status, NOW(6), NOW(6))
                """).param("seller", SELLER).param("session", SESSION)
                .param("price", PRICE).param("status", status).update();
        return jdbc.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    private void insertUser(long id, String name) {
        jdbc.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, 'x', :name, NOW(6), NOW(6))
                """).param("id", id).param("email", name + "@recovery.test").param("name", name).update();
    }
}
