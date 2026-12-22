package com.getit.finance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.Contention;
import com.getit.TestAdmins;
import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.BankTransferGateway;
import com.getit.contract.CardPaymentGateway;
import com.getit.finance.dto.ReconcileRequest;
import java.time.Duration;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.skyscreamer.jsonassert.JSONAssert;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 관리자 금융 대사. 계약의 정본은 docs/api/trade-api.md §5이고 규범 문장은
 * {@code AP-REC-001}·{@code AP-ORDER-008}이다.
 *
 * <p>두 가지가 요점이다. <b>대사는 새 승인·새 이체를 절대 발행하지 않는다</b> — 관리자는
 * 조회로 확보한 근거를 기록할 뿐이다. 그리고 <b>{@code version}은 잠금이 아니라 stale-read
 * 가드다</b>(§1.6) — 관리자가 낡은 화면을 보고 판정하는 것을 막는다. 불일치면 아무것도 바뀌지
 * 않아야 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class AdminReconciliationApiTest {

    private static final long BUYER = 8101L;
    private static final long SELLER = 8102L;
    private static final long ADMIN = 8103L;
    private static final long OTHER_ADMIN = 8104L;
    private static final int UNIT_PRICE = 105_000;
    private static final int SHIPPING = 3_000;
    private static final int TOTAL = UNIT_PRICE * 2 + SHIPPING;
    private static final int PENALTY = TOTAL / 10;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private AdminDecisionTransactions decisions;

    /** 대사는 카드를 다시 긁지 않는다. 이 목이 한 번이라도 불리면 계약 위반이다. */
    @MockitoBean
    private CardPaymentGateway cardPaymentGateway;

    /** 대사는 새 이체를 내지 않는다. */
    @MockitoBean
    private BankTransferGateway bankTransferGateway;

    private String adminToken;
    private String userToken;
    private long performanceId;

    @BeforeEach
    void setUp() {
        insertUser(BUYER, "buyer@recon.test", "구매자");
        insertUser(SELLER, "seller@recon.test", "판매자");
        insertUser(ADMIN, "admin@recon.test", "관리자");
        insertUser(OTHER_ADMIN, "other-admin@recon.test", "다른관리자");
        TestAdmins.grant(jdbcClient, ADMIN);
        adminToken = tokenService.issueAccessToken(ADMIN, Role.ADMIN);
        userToken = tokenService.issueAccessToken(BUYER, Role.USER);
        jdbcClient.sql("""
                INSERT INTO performance (kopis_id, title, genre, starts_on, ends_on,
                                         created_at, updated_at)
                VALUES ('PF-RECON', '대사 테스트 공연', 'CONCERT',
                        CURRENT_DATE, DATE_ADD(CURRENT_DATE, INTERVAL 30 DAY), NOW(6), NOW(6))
                """).update();
        performanceId = jdbcClient.sql("SELECT MAX(id) FROM performance").query(Long.class).single();
    }

    @Test
    @DisplayName("성공 판정은 승인 없이 payment SUCCEEDED·order PAID·listing SOLD·agent DONE이다 (AC-AP-REC-001)")
    void reconcilePaymentSucceeded() throws Exception {
        Fixture f = reviewRequiredAutomaticPayment();

        reconcilePayment(f.paymentId, listingVersion(f.listingId), "SUCCEEDED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(f.paymentId))
                .andExpect(jsonPath("$.state").value("PAID"))
                .andExpect(jsonPath("$.orderId").isNumber())
                .andExpect(jsonPath("$.listing.status").value("SOLD"))
                .andExpect(jsonPath("$.agent.status").value("DONE"));

        assertThat(paymentStatus(f.paymentId)).isEqualTo("SUCCEEDED");
        assertThat(listingStatus(f.listingId)).isEqualTo("SOLD");
        assertThat(agentStatus(f.agentId)).isEqualTo("DONE");
        verifyNoInteractions(cardPaymentGateway);
    }

    @Test
    @DisplayName("실패 판정은 payment FAILED·listing AVAILABLE·agent PAYMENT_FAILED다 (AC-AP-REC-001)")
    void reconcilePaymentFailed() throws Exception {
        Fixture f = reviewRequiredAutomaticPayment();

        reconcilePayment(f.paymentId, listingVersion(f.listingId), "FAILED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("FAILED"))
                .andExpect(jsonPath("$.orderId").doesNotExist())
                .andExpect(jsonPath("$.listing.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.agent.status").value("PAYMENT_FAILED"));

        assertThat(paymentStatus(f.paymentId)).isEqualTo("FAILED");
        assertThat(listingStatus(f.listingId)).isEqualTo("AVAILABLE");
        verifyNoInteractions(cardPaymentGateway);
    }

    @Test
    @DisplayName("version이 어긋나면 409이고 어떤 상태도 바뀌지 않는다 (§1.6 stale-read 가드)")
    void versionConflictChangesNothing() throws Exception {
        Fixture f = reviewRequiredAutomaticPayment();
        int stale = listingVersion(f.listingId) + 7;

        reconcilePayment(f.paymentId, stale, "SUCCEEDED")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        assertThat(paymentStatus(f.paymentId)).isEqualTo("REVIEW_REQUIRED");
        assertThat(listingStatus(f.listingId)).isEqualTo("PAYMENT_PENDING");
        assertThat(agentStatus(f.agentId)).isEqualTo("PAYMENT_PENDING");
    }

    @Test
    @DisplayName("REVIEW_REQUIRED가 아니면 409, 없는 결제는 404, USER 토큰은 403이다")
    void guards() throws Exception {
        Fixture f = reviewRequiredAutomaticPayment();
        int version = listingVersion(f.listingId);
        reconcilePayment(f.paymentId, version, "SUCCEEDED").andExpect(status().isOk());

        reconcilePayment(f.paymentId, listingVersion(f.listingId), "SUCCEEDED")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_REVIEWABLE"));

        reconcilePayment(999999L, 0, "SUCCEEDED")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));

        mockMvc.perform(post("/api/admin/payments/" + f.paymentId + "/reconcile")
                        .header("Authorization", "Bearer " + userToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reconcileBody("listingVersion", 0, "SUCCEEDED")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("outcome 이상값은 422, 멱등키 누락은 400, version 누락은 400이다")
    void validation() throws Exception {
        Fixture f = reviewRequiredAutomaticPayment();
        int version = listingVersion(f.listingId);

        reconcilePayment(f.paymentId, version, "PARTIALLY_OK")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mockMvc.perform(post("/api/admin/payments/" + f.paymentId + "/reconcile")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reconcileBody("listingVersion", version, "SUCCEEDED")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));

        mockMvc.perform(post("/api/admin/payments/" + f.paymentId + "/reconcile")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"SUCCEEDED\",\"note\":\"근거를 확인했습니다.\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERSION_REQUIRED"));

        assertThat(paymentStatus(f.paymentId)).isEqualTo("REVIEW_REQUIRED");
    }

    @Test
    @DisplayName("확인 대기 목록은 오래 기다린 건이 먼저이고 USER 토큰은 403이다")
    void reviewRequiredList() throws Exception {
        Fixture older = reviewRequiredAutomaticPayment();
        jdbcClient.sql("UPDATE payment SET updated_at = DATE_SUB(NOW(6), INTERVAL 2 HOUR) WHERE id = :id")
                .param("id", older.paymentId).update();
        Fixture newer = reviewRequiredAutomaticPayment();

        mockMvc.perform(get("/api/admin/payments/review-required")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].paymentId").value(older.paymentId))
                .andExpect(jsonPath("$.items[1].paymentId").value(newer.paymentId))
                .andExpect(jsonPath("$.items[0].listingVersion").isNumber())
                .andExpect(jsonPath("$.items[0].state").value("UNDER_REVIEW"))
                .andExpect(jsonPath("$.items[0].path").value("AUTOMATIC"))
                .andExpect(jsonPath("$.items[0].performanceTitle").value("대사 테스트 공연"))
                .andExpect(jsonPath("$.items[0].buyerNickname").value("구매자"));

        mockMvc.perform(get("/api/admin/payments/review-required")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("목록에 제공자 식별자가 없다 (§1.8)")
    void listHidesProviderSecrets() throws Exception {
        reviewRequiredAutomaticPayment();

        String body = mockMvc.perform(get("/api/admin/payments/review-required")
                        .header("Authorization", "Bearer " + adminToken))
                .andReturn().getResponse().getContentAsString();

        assertThat(body)
                .doesNotContain("providerOrderId")
                .doesNotContain("providerPaymentKey")
                .doesNotContain("providerIdempotencyKey");
    }

    @Test
    @DisplayName("정산 대사는 order를 CONFIRMED에 두고 version을 올리지 않는다 (trade-api.md §5)")
    void reconcileSettlementKeepsOrderVersion() throws Exception {
        Fixture f = reviewRequiredSettlement();
        int before = orderVersion(f.orderId);

        mockMvc.perform(post("/api/admin/settlements/" + f.settlementId + "/reconcile")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reconcileBody("orderVersion", before, "SUCCEEDED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlementId").value(f.settlementId))
                .andExpect(jsonPath("$.state").value("SUCCEEDED"))
                .andExpect(jsonPath("$.order.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.order.version").value(before));

        assertThat(settlementStatus(f.settlementId)).isEqualTo("SUCCEEDED");
        assertThat(orderVersion(f.orderId)).isEqualTo(before);
        assertThat(operationStatus("SETTLEMENT", f.settlementId)).isEqualTo("SUCCEEDED");
        // 대사는 새 이체를 내지 않는다(AP-ORDER-008).
        org.mockito.Mockito.verify(bankTransferGateway, never())
                .transfer(anyString(), anyString(), anyString(), anyInt(), anyString());
    }

    @Test
    @DisplayName("이체 작업이 없는 정산도 대사된다 — 수취 계좌를 못 찾아 올라온 건이 그렇다")
    void reconcileSettlementWithoutTransferOperation() throws Exception {
        Fixture f = reviewRequiredSettlement();
        // prepareAndStart는 수취 계좌를 못 찾으면 작업을 만들지 않고 REVIEW_REQUIRED로 올린다.
        jdbcClient.sql("DELETE FROM financial_operation WHERE owner_type = 'SETTLEMENT' AND owner_id = :id")
                .param("id", f.settlementId).update();

        mockMvc.perform(post("/api/admin/settlements/" + f.settlementId + "/reconcile")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reconcileBody("orderVersion", orderVersion(f.orderId), "FAILED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("FAILED"));

        assertThat(settlementStatus(f.settlementId)).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("두 관리자가 결제를 동시에 반대로 확정하면 하나만 되고 늦은 쪽은 409다")
    void opposingPaymentDecisions() throws Exception {
        Fixture f = reviewRequiredAutomaticPayment();

        // 늦은 쪽이 200을 받으면 자기 판정이 적용된 줄 안다. 실제로는 반대로 끝나 있다.
        List<Integer> statuses = decideAtOnce("payment", f.paymentId, "payments", listingVersion(f.listingId));

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        boolean succeeded = statuses.get(0) == 200;
        assertThat(paymentStatus(f.paymentId)).isEqualTo(succeeded ? "SUCCEEDED" : "FAILED");
        assertThat(listingStatus(f.listingId)).isEqualTo(succeeded ? "SOLD" : "AVAILABLE");
        assertThat(agentStatus(f.agentId)).isEqualTo(succeeded ? "DONE" : "PAYMENT_FAILED");
    }

    @Test
    @DisplayName("두 관리자가 정산을 동시에 반대로 확정하면 하나만 되고 늦은 쪽은 409다")
    void opposingSettlementDecisions() throws Exception {
        Fixture f = reviewRequiredSettlement();
        int version = orderVersion(f.orderId);

        // 늦은 쪽이 이기면 보낸 정산이 FAILED가 되어 복구 스캔이 한 번 더 이체한다.
        List<Integer> statuses = decideAtOnce("settlement", f.settlementId, "settlements", version);

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        String winner = statuses.get(0) == 200 ? "SUCCEEDED" : "FAILED";
        assertThat(settlementStatus(f.settlementId)).isEqualTo(winner);
        assertThat(operationStatus("SETTLEMENT", f.settlementId)).isEqualTo(winner);
    }

    @Test
    @DisplayName("두 관리자가 환불을 동시에 반대로 확정하면 하나만 되고 늦은 쪽은 409다")
    void opposingRefundDecisions() throws Exception {
        Fixture f = reviewRequiredRefund();
        int version = orderVersion(f.orderId);

        List<Integer> statuses = decideAtOnce("refund", f.refundId, "refunds", version);

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        boolean succeeded = statuses.get(0) == 200;
        assertThat(refundStatus(f.refundId)).isEqualTo(succeeded ? "SUCCEEDED" : "FAILED");
        // 주문도 이긴 판정과 같은 쪽이어야 한다. 갈리면 환불은 실패인데 주문은 취소로 끝난다.
        assertThat(orderStatus(f.orderId)).isEqualTo(succeeded ? "CANCELLED" : "REFUND_PENDING");
    }

    @Test
    @DisplayName("환불 대사 성공은 payment CANCELLED와 order CANCELLED를 함께 기록한다 (SELLER_CANCEL)")
    void reconcileRefundSellerCancel() throws Exception {
        Fixture f = reviewRequiredRefund();

        mockMvc.perform(post("/api/admin/refunds/" + f.refundId + "/reconcile")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reconcileBody("orderVersion", orderVersion(f.orderId), "SUCCEEDED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refundId").value(f.refundId))
                .andExpect(jsonPath("$.state").value("SUCCEEDED"))
                .andExpect(jsonPath("$.cause").value("SELLER_CANCEL"))
                .andExpect(jsonPath("$.payment.state").value("OFFSET_BY_REFUND"))
                .andExpect(jsonPath("$.order.status").value("CANCELLED"));

        assertThat(refundStatus(f.refundId)).isEqualTo("SUCCEEDED");
        assertThat(paymentStatus(f.paymentId)).isEqualTo("CANCELLED");
        assertThat(orderStatus(f.orderId)).isEqualTo("CANCELLED");
        org.mockito.Mockito.verify(cardPaymentGateway, never()).cancel(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("관리자가 실패로 확정한 환불은 새 멱등키로 다시 연다 — 주문이 REFUND_PENDING에 갇히지 않는다 (ERD §5.6)")
    void retryFailedRefund() throws Exception {
        Fixture f = reviewRequiredRefund();
        String oldKey = refundIdempotencyKey(f.refundId);
        jdbcClient.sql("UPDATE refund SET status = 'FAILED' WHERE id = :id").param("id", f.refundId).update();

        retryRefund(f.refundId, orderVersion(f.orderId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refundId").value(f.refundId))
                .andExpect(jsonPath("$.state").value("REQUESTED"))
                .andExpect(jsonPath("$.order.status").value("REFUND_PENDING"));

        assertThat(refundStatus(f.refundId)).isEqualTo("REQUESTED");
        // 원 실패 시도를 재전송하지 않는다 — 같은 키면 토스가 실패 응답을 재생할 뿐이다.
        assertThat(refundIdempotencyKey(f.refundId)).isNotBlank().isNotEqualTo(oldKey);
        // 이 명령은 카드 취소를 직접 부르지 않는다. 환불 스케줄러가 REQUESTED를 집어 간다.
        org.mockito.Mockito.verify(cardPaymentGateway, never()).cancel(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("실패로 확정되지 않은 환불은 다시 열 수 없다 (409 REFUND_NOT_RETRYABLE)")
    void retryRequiresFailedRefund() throws Exception {
        Fixture f = reviewRequiredRefund();

        retryRefund(f.refundId, orderVersion(f.orderId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REFUND_NOT_RETRYABLE"));
        assertThat(refundStatus(f.refundId)).isEqualTo("REVIEW_REQUIRED");
    }

    @Test
    @DisplayName("낡은 화면의 orderVersion으로는 다시 열지 않는다 (409 VERSION_CONFLICT)")
    void retryChecksOrderVersion() throws Exception {
        Fixture f = reviewRequiredRefund();
        jdbcClient.sql("UPDATE refund SET status = 'FAILED' WHERE id = :id").param("id", f.refundId).update();

        retryRefund(f.refundId, orderVersion(f.orderId) + 1)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        assertThat(refundStatus(f.refundId)).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("정산 확인 대기 목록은 오래된 순이고, 이미 나갔을 수 있는 건과 나가지 않은 건을 가른다 (AP-REC-001)")
    void settlementQueue() throws Exception {
        Fixture unknown = reviewRequiredSettlement();
        Fixture exhausted = reviewRequiredSettlement();
        Fixture missing = reviewRequiredSettlement();
        Fixture done = reviewRequiredSettlement();
        // 거절이 되풀이된 건은 앞선 작업도 여럿이다. 마지막 작업으로 판정해야 한다.
        newOperation("SETTLEMENT", exhausted.settlementId, "ACCOUNT_TRANSFER", "FAILED");
        jdbcClient.sql("DELETE FROM financial_operation WHERE owner_type = 'SETTLEMENT' AND owner_id = :id")
                .param("id", missing.settlementId).update();
        // 조회 작업은 이체가 아니다. 더 나중에 만들어졌어도 원인 판정에 쓰지 않는다.
        newOperation("SETTLEMENT", unknown.settlementId, "HISTORY_LOOKUP", "FAILED");
        jdbcClient.sql("UPDATE settlement SET status = 'SUCCEEDED' WHERE id = :id")
                .param("id", done.settlementId).update();
        waitingFor("settlement", unknown.settlementId, 3);
        waitingFor("settlement", exhausted.settlementId, 2);
        waitingFor("settlement", missing.settlementId, 1);

        String body = queue("settlements", null, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].settlementId").value(unknown.settlementId))
                .andExpect(jsonPath("$.items[0].state").value("UNDER_REVIEW"))
                .andExpect(jsonPath("$.items[0].reason").value("RESULT_UNKNOWN"))
                .andExpect(jsonPath("$.items[0].operationRef").isNumber())
                .andExpect(jsonPath("$.items[0].orderId").value(unknown.orderId))
                .andExpect(jsonPath("$.items[0].orderStatus").value("CONFIRMED"))
                .andExpect(jsonPath("$.items[0].orderVersion").value(orderVersion(unknown.orderId)))
                .andExpect(jsonPath("$.items[0].performanceTitle").value("대사 테스트 공연"))
                .andExpect(jsonPath("$.items[0].sellerNickname").value("판매자"))
                .andExpect(jsonPath("$.items[0].amount").value(TOTAL))
                .andExpect(jsonPath("$.items[1].settlementId").value(exhausted.settlementId))
                .andExpect(jsonPath("$.items[1].reason").value("RETRY_EXHAUSTED"))
                .andExpect(jsonPath("$.items[2].settlementId").value(missing.settlementId))
                .andExpect(jsonPath("$.items[2].reason").value("ACCOUNT_MISSING"))
                .andExpect(jsonPath("$.items[2].operationRef").value(org.hamcrest.Matchers.nullValue()))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("institutionTxId", "providerRequestId", "failureCode");
    }

    @Test
    @DisplayName("환불 확인 대기 목록에는 실패로 확정돼 재시도를 기다리는 건도 나오고, 판정에 쓸 version이 실린다")
    void refundQueue() throws Exception {
        Fixture waiting = reviewRequiredRefund();
        Fixture failed = reviewRequiredRefund();
        Fixture compensation = reviewRequiredRefund();
        Fixture done = reviewRequiredRefund();
        jdbcClient.sql("UPDATE refund SET status = 'FAILED' WHERE id = :id").param("id", failed.refundId).update();
        jdbcClient.sql("UPDATE refund SET status = 'SUCCEEDED' WHERE id = :id").param("id", done.refundId).update();
        // 승인 보상 환불은 주문이 없다. 매물 version으로 판정한다.
        jdbcClient.sql("UPDATE refund SET order_id = NULL, cause = 'APPROVAL_COMPENSATION' WHERE id = :id")
                .param("id", compensation.refundId).update();
        newSettlement(waiting.orderId, "SUCCEEDED");
        waitingFor("refund", waiting.refundId, 3);
        waitingFor("refund", failed.refundId, 2);
        waitingFor("refund", compensation.refundId, 1);

        queue("refunds", null, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].refundId").value(waiting.refundId))
                .andExpect(jsonPath("$.items[0].state").value("UNDER_REVIEW"))
                .andExpect(jsonPath("$.items[0].cause").value("SELLER_CANCEL"))
                .andExpect(jsonPath("$.items[0].orderVersion").value(orderVersion(waiting.orderId)))
                .andExpect(jsonPath("$.items[0].listingVersion").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.items[0].settlementState").value("SUCCEEDED"))
                .andExpect(jsonPath("$.items[0].buyerNickname").value("구매자"))
                .andExpect(jsonPath("$.items[1].refundId").value(failed.refundId))
                .andExpect(jsonPath("$.items[1].state").value("FAILED"))
                .andExpect(jsonPath("$.items[1].settlementState").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.items[2].refundId").value(compensation.refundId))
                .andExpect(jsonPath("$.items[2].orderId").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.items[2].orderVersion").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.items[2].listingVersion").value(listingVersion(compensation.listingId)));
    }

    @Test
    @DisplayName("목록이 준 version으로 바로 판정된다 — 정산·환불을 번호를 몰라도 처리할 수 있다")
    void queueVersionsAreUsable() throws Exception {
        reviewRequiredSettlement();
        reviewRequiredRefund();

        decideFirstOf("settlements", "settlementId").andExpect(status().isOk());
        decideFirstOf("refunds", "refundId").andExpect(status().isOk());

        queue("settlements", null, null).andExpect(jsonPath("$.items.length()").value(0));
        queue("refunds", null, null).andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    @DisplayName("페널티 확인 대기 목록은 커서로 이어 읽어도 빠지거나 겹치지 않는다")
    void penaltyQueuePages() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ids.add(reviewRequiredPenalty().penaltyId);
        }
        // 같은 시각이면 id가 순서를 정한다. 시각만으로 끊으면 페이지 경계에서 사라진다.
        jdbcClient.sql("UPDATE cancellation_penalty SET updated_at = '2026-12-01 00:00:00'").update();

        String first = queue("penalties", null, 2)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].penaltyId").value(ids.get(0)))
                .andExpect(jsonPath("$.items[0].state").value("UNDER_REVIEW"))
                .andExpect(jsonPath("$.items[0].amount").value(PENALTY))
                .andExpect(jsonPath("$.items[0].sellerNickname").value("판매자"))
                .andExpect(jsonPath("$.items[0].buyerNickname").value("구매자"))
                .andExpect(jsonPath("$.items[0].orderVersion").isNumber())
                .andExpect(jsonPath("$.items[1].penaltyId").value(ids.get(1)))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();
        String cursor = com.jayway.jsonpath.JsonPath.read(first, "$.nextCursor");

        queue("penalties", cursor, 2)
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].penaltyId").value(ids.get(2)))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("확인 대기 목록과 페널티 판정은 관리자만 쓴다")
    void queuesAreAdminOnly() throws Exception {
        Fixture f = reviewRequiredPenalty();

        for (String path : List.of("settlements", "refunds", "penalties")) {
            mockMvc.perform(get("/api/admin/" + path + "/review-required")
                            .header("Authorization", "Bearer " + userToken))
                    .andExpect(status().isForbidden());
        }
        assertThat(decide("penalties", f.penaltyId, userToken, orderVersion(f.orderId), "SUCCEEDED")).isEqualTo(403);
        assertThat(penaltyStatus(f.penaltyId)).isEqualTo("REVIEW_REQUIRED");
    }

    @Test
    @DisplayName("페널티 성공 판정은 새 청구 없이 구매자에게 전액을 한 번 적립한다 (AC-ESCROW-PT-002)")
    void reconcilePenaltySucceeded() throws Exception {
        Fixture f = reviewRequiredPenalty();
        int version = orderVersion(f.orderId);

        reconcilePenalty(f.penaltyId, version, "SUCCEEDED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.penaltyId").value(f.penaltyId))
                .andExpect(jsonPath("$.state").value("SUCCEEDED"))
                .andExpect(jsonPath("$.amount").value(PENALTY))
                .andExpect(jsonPath("$.order.status").value("CANCELLED"))
                .andExpect(jsonPath("$.order.version").value(version));

        assertThat(penaltyStatus(f.penaltyId)).isEqualTo("SUCCEEDED");
        assertThat(pointBalance(BUYER)).isEqualTo(PENALTY);
        assertThat(count("SELECT COUNT(*) FROM point_transaction WHERE reason = 'PENALTY_COMPENSATION'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM notification WHERE type = 'PENALTY_COMPENSATION'")).isEqualTo(1);
        assertThat(orderVersion(f.orderId)).isEqualTo(version);
        verifyNoInteractions(cardPaymentGateway);

        reconcilePenalty(f.penaltyId, version, "FAILED")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PENALTY_NOT_REVIEWABLE"));
        assertThat(penaltyStatus(f.penaltyId)).isEqualTo("SUCCEEDED");
    }

    @Test
    @DisplayName("페널티 실패 판정은 적립도 알림도 없이 끝낸다 (AC-ESCROW-PT-002)")
    void reconcilePenaltyFailed() throws Exception {
        Fixture f = reviewRequiredPenalty();

        reconcilePenalty(f.penaltyId, orderVersion(f.orderId), "FAILED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("FAILED"));

        assertThat(penaltyStatus(f.penaltyId)).isEqualTo("FAILED");
        assertThat(pointBalance(BUYER)).isZero();
        assertThat(count("SELECT COUNT(*) FROM notification")).isZero();
        verifyNoInteractions(cardPaymentGateway);
    }

    @Test
    @DisplayName("판정과 재시도는 관리자·대상·결과·근거를 남긴다 (AC-AP-REC-001)")
    void decisionsAreRecorded() throws Exception {
        Fixture payment = reviewRequiredAutomaticPayment();
        Fixture settlement = reviewRequiredSettlement();
        Fixture refund = reviewRequiredRefund();
        Fixture penalty = reviewRequiredPenalty();

        reconcilePayment(payment.paymentId, listingVersion(payment.listingId), "SUCCEEDED").andExpect(status().isOk());
        decide("settlements", settlement.settlementId, adminToken, orderVersion(settlement.orderId), "SUCCEEDED");
        decide("refunds", refund.refundId, adminToken, orderVersion(refund.orderId), "FAILED");
        reconcilePenalty(penalty.penaltyId, orderVersion(penalty.orderId), "FAILED").andExpect(status().isOk());
        retryRefund(refund.refundId, orderVersion(refund.orderId)).andExpect(status().isOk());

        String checked = "제공자 조회에서 결과를 확인했습니다.";
        assertThat(records()).containsExactly(
                new Record(ADMIN, "PAYMENT", payment.paymentId, "SUCCEEDED", checked),
                new Record(ADMIN, "SETTLEMENT", settlement.settlementId, "SUCCEEDED", checked),
                new Record(ADMIN, "REFUND", refund.refundId, "FAILED", checked),
                new Record(ADMIN, "PENALTY", penalty.penaltyId, "FAILED", checked),
                new Record(ADMIN, "REFUND", refund.refundId, "RETRY", "카드사에 매입 취소 가능 여부를 확인했습니다."));
    }

    @Test
    @DisplayName("기록을 남기지 못하면 판정도 되돌린다 — 누가 정했는지 모르는 판정은 없다 (AC-AP-REC-001)")
    void decisionRollsBackWithoutRecord() {
        Fixture f = reviewRequiredPenalty();
        long unknownAdmin = 999_999L;

        assertThatThrownBy(() -> decisions.decidePenalty(f.penaltyId, unknownAdmin,
                new ReconcileRequest(null, null, "SUCCEEDED", "기록할 수 없는 판정")))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(penaltyStatus(f.penaltyId)).isEqualTo("REVIEW_REQUIRED");
        assertThat(pointBalance(BUYER)).isZero();
        assertThat(records()).isEmpty();
    }

    @Test
    @DisplayName("없는 페널티는 404, 낡은 orderVersion은 409이고 아무것도 바뀌지 않는다")
    void reconcilePenaltyGuards() throws Exception {
        Fixture f = reviewRequiredPenalty();

        reconcilePenalty(999999L, 0, "SUCCEEDED")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PENALTY_NOT_FOUND"));
        reconcilePenalty(f.penaltyId, orderVersion(f.orderId) + 1, "SUCCEEDED")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        assertThat(penaltyStatus(f.penaltyId)).isEqualTo("REVIEW_REQUIRED");
        assertThat(pointBalance(BUYER)).isZero();
    }

    @Test
    @DisplayName("두 관리자가 페널티를 동시에 반대로 확정하면 하나만 되고 포인트도 그 판정을 따른다")
    void opposingPenaltyDecisions() throws Exception {
        Fixture f = reviewRequiredPenalty();

        // 늦은 "청구 안 됨"이 이기면 구매자는 포인트를 받았는데 페널티는 실패로 남는다.
        List<Integer> statuses =
                decideAtOnce("cancellation_penalty", f.penaltyId, "penalties", orderVersion(f.orderId));

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        boolean succeeded = statuses.get(0) == 200;
        assertThat(penaltyStatus(f.penaltyId)).isEqualTo(succeeded ? "SUCCEEDED" : "FAILED");
        assertThat(pointBalance(BUYER)).isEqualTo(succeeded ? PENALTY : 0);
    }

    // ---- 도우미 ---------------------------------------------------------

    /** 응답을 못 받은 관리자가 다시 누른 때다. 멱등키가 같으면 첫 답이 돌아오고 판정은 한 번뿐이다. */
    @ParameterizedTest
    @ValueSource(strings = {"payments", "settlements", "refunds", "penalties", "refunds/retry"})
    @DisplayName("같은 키로 다시 보낸 판정은 첫 답을 돌려주고 한 번만 적용된다")
    void repeatedDecisionIsAppliedOnce(String target) throws Exception {
        String url;
        String body;
        switch (target) {
            case "payments" -> {
                Fixture f = reviewRequiredAutomaticPayment();
                url = "/api/admin/payments/" + f.paymentId + "/reconcile";
                body = reconcileBody("listingVersion", listingVersion(f.listingId), "SUCCEEDED");
            }
            case "settlements" -> {
                Fixture f = reviewRequiredSettlement();
                url = "/api/admin/settlements/" + f.settlementId + "/reconcile";
                body = reconcileBody("orderVersion", orderVersion(f.orderId), "SUCCEEDED");
            }
            case "refunds" -> {
                Fixture f = reviewRequiredRefund();
                url = "/api/admin/refunds/" + f.refundId + "/reconcile";
                body = reconcileBody("orderVersion", orderVersion(f.orderId), "SUCCEEDED");
            }
            case "penalties" -> {
                Fixture f = reviewRequiredPenalty();
                url = "/api/admin/penalties/" + f.penaltyId + "/reconcile";
                body = reconcileBody("orderVersion", orderVersion(f.orderId), "SUCCEEDED");
            }
            default -> {
                Fixture f = reviewRequiredRefund();
                jdbcClient.sql("UPDATE refund SET status = 'FAILED' WHERE id = :id").param("id", f.refundId).update();
                url = "/api/admin/refunds/" + f.refundId + "/retry";
                body = "{\"orderVersion\":%d,\"note\":\"취소할 수 있음을 확인했습니다.\"}".formatted(orderVersion(f.orderId));
            }
        }
        List<String> answers = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            answers.add(mockMvc.perform(post(url).header("Authorization", "Bearer " + adminToken)
                            .header("Idempotency-Key", "same-key").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        }

        // 저장한 답은 MySQL JSON 컬럼을 거쳐 필드 순서가 바뀐다. 내용으로 견준다.
        JSONAssert.assertEquals(answers.get(0), answers.get(1), true);
        assertThat(records()).hasSize(1);
    }

    @Test
    @DisplayName("두 관리자가 같은 환불을 동시에 다시 열어도 한 번만 열린다")
    void concurrentRefundRetriesOpenOnce() throws Exception {
        Fixture f = reviewRequiredRefund();
        jdbcClient.sql("UPDATE refund SET status = 'FAILED' WHERE id = :id").param("id", f.refundId).update();
        int version = orderVersion(f.orderId);

        List<Integer> statuses = Contention.collide(jdbcClient, transactionManager, "refund", f.refundId,
                () -> retryRefund(f.refundId, version).andReturn().getResponse().getStatus(),
                () -> retryRefund(f.refundId, version).andReturn().getResponse().getStatus());

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        assertThat(records()).hasSize(1);
    }

    @Test
    @DisplayName("관리자 권한을 거두면 이미 받은 토큰으로도 바로 막힌다 (ACC-AUTH-004)")
    void revokedAdminLosesAccessImmediately() throws Exception {
        Fixture f = reviewRequiredPenalty();
        jdbcClient.sql("UPDATE `user` SET role = 'USER' WHERE id = :id").param("id", ADMIN).update();

        queue("penalties", null, null).andExpect(status().isForbidden());
        reconcilePenalty(f.penaltyId, orderVersion(f.orderId), "SUCCEEDED").andExpect(status().isForbidden());
        assertThat(penaltyStatus(f.penaltyId)).isEqualTo("REVIEW_REQUIRED");
    }

    private record Fixture(Long paymentId, Long listingId, Long agentId, Long orderId,
                           Long settlementId, Long refundId, Long penaltyId) {

        Fixture(Long paymentId, Long listingId, Long agentId, Long orderId, Long settlementId, Long refundId) {
            this(paymentId, listingId, agentId, orderId, settlementId, refundId, null);
        }
    }

    private ResultActions queue(String path, String cursor, Integer limit) throws Exception {
        var request = get("/api/admin/" + path + "/review-required").header("Authorization", "Bearer " + adminToken);
        if (cursor != null) {
            request.param("cursor", cursor);
        }
        if (limit != null) {
            request.param("limit", limit.toString());
        }
        return mockMvc.perform(request);
    }

    /** 목록의 첫 건을 목록이 준 값만으로 성공 판정한다. */
    private ResultActions decideFirstOf(String path, String idField) throws Exception {
        String body = queue(path, null, null).andReturn().getResponse().getContentAsString();
        Number id = com.jayway.jsonpath.JsonPath.read(body, "$.items[0]." + idField);
        Integer version = com.jayway.jsonpath.JsonPath.read(body, "$.items[0].orderVersion");
        return mockMvc.perform(post("/api/admin/" + path + "/" + id + "/reconcile")
                .header("Authorization", "Bearer " + adminToken)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(reconcileBody("orderVersion", version, "SUCCEEDED")));
    }

    private ResultActions reconcilePenalty(long penaltyId, int orderVersion, String outcome) throws Exception {
        return mockMvc.perform(post("/api/admin/penalties/" + penaltyId + "/reconcile")
                .header("Authorization", "Bearer " + adminToken)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(reconcileBody("orderVersion", orderVersion, outcome)));
    }

    private void waitingFor(String table, long id, int hours) {
        jdbcClient.sql("UPDATE " + table + " SET updated_at = DATE_SUB(NOW(6), INTERVAL :hours HOUR) WHERE id = :id")
                .param("hours", hours).param("id", id).update();
    }

    private ResultActions reconcilePayment(long paymentId, int listingVersion, String outcome)
            throws Exception {
        return mockMvc.perform(post("/api/admin/payments/" + paymentId + "/reconcile")
                .header("Authorization", "Bearer " + adminToken)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(reconcileBody("listingVersion", listingVersion, outcome)));
    }

    private ResultActions retryRefund(long refundId, int orderVersion) throws Exception {
        return mockMvc.perform(post("/api/admin/refunds/" + refundId + "/retry")
                .header("Authorization", "Bearer " + adminToken)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"orderVersion":%d,"note":"카드사에 매입 취소 가능 여부를 확인했습니다."}
                        """.formatted(orderVersion)));
    }

    private String refundIdempotencyKey(long refundId) {
        return jdbcClient.sql("SELECT provider_idempotency_key FROM refund WHERE id = :id")
                .param("id", refundId).query(String.class).single();
    }

    /**
     * 한 관리자는 성공, 다른 관리자는 실패를 보낸다. 대상 행을 잠가 둬 두 요청이 모두 상태 검사를 지난 뒤
     * 쓰기 앞에서 기다리게 하고, 둘 다 기다리는 것을 확인한 다음 풀어 준다. 스레드 순서의 운에 기대지 않는다.
     *
     * @return 성공을 보낸 쪽, 실패를 보낸 쪽 순서의 HTTP 상태
     */
    private List<Integer> decideAtOnce(String table, long id, String path, int version) throws Exception {
        TestAdmins.grant(jdbcClient, OTHER_ADMIN);
        String otherToken = tokenService.issueAccessToken(OTHER_ADMIN, Role.ADMIN);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<Integer>> requests = new ArrayList<>();
        try {
            transactionTemplate.executeWithoutResult(tx -> {
                jdbcClient.sql("SELECT id FROM " + table + " WHERE id = :id FOR UPDATE")
                        .param("id", id).query(Long.class).single();
                requests.add(pool.submit(() -> decide(path, id, adminToken, version, "SUCCEEDED")));
                requests.add(pool.submit(() -> decide(path, id, otherToken, version, "FAILED")));
                await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnRow(table) == 2);
            });
            List<Integer> statuses = List.of(
                    requests.get(0).get(10, TimeUnit.SECONDS), requests.get(1).get(10, TimeUnit.SECONDS));
            // 409를 받은 판정은 적용되지 않았으므로 기록에도 없어야 한다.
            assertThat(records()).extracting(Record::adminId, Record::decision).containsExactly(
                    statuses.get(0) == 200 ? tuple(ADMIN, "SUCCEEDED") : tuple(OTHER_ADMIN, "FAILED"));
            return statuses;
        } finally {
            pool.shutdownNow();
        }
    }

    private int decide(String path, long id, String token, int version, String outcome) throws Exception {
        // 결제만 매물 버전을 요구한다. 판정으로 매물이 바뀌기 때문이다.
        String versionField = path.equals("payments") ? "listingVersion" : "orderVersion";
        return mockMvc.perform(post("/api/admin/" + path + "/" + id + "/reconcile")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reconcileBody(versionField, version, outcome)))
                .andReturn().getResponse().getStatus();
    }

    /** 그 테이블의 행 잠금을 기다리는 트랜잭션 수. 테스트 DB 계정이 root라 볼 수 있다. */
    private int waitingOnRow(String table) {
        return jdbcClient.sql("""
                        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = :table
                        """)
                .param("table", table)
                .query(Integer.class).single();
    }

    private record Record(long adminId, String targetType, long targetId, String decision, String note) {
    }

    private List<Record> records() {
        return jdbcClient.sql("SELECT admin_id, target_type, target_id, decision, note"
                        + " FROM admin_reconciliation_audit ORDER BY id")
                .query(Record.class).list();
    }

    private String reconcileBody(String versionField, int version, String outcome) {
        return """
                {"%s":%d,"outcome":"%s","note":"제공자 조회에서 결과를 확인했습니다."}
                """.formatted(versionField, version, outcome);
    }

    /** {@code REVIEW_REQUIRED} 자동구매 결제 하나와 그 매물·에이전트. */
    private Fixture reviewRequiredAutomaticPayment() {
        long sessionId = newSession();
        long listingId = newListing(sessionId, "PAYMENT_PENDING");
        long methodId = newPaymentMethod();
        long agentId = newAgent(methodId, "PAYMENT_PENDING");
        jdbcClient.sql("""
                INSERT INTO payment (listing_id, agent_id, buyer_id, payment_method_id, unit_price,
                                     quantity, shipping_fee, points_used, total_amount, status,
                                     provider_order_id, unknown_since, created_at, updated_at)
                VALUES (:listing, :agent, :buyer, :method, :unit, 2, :ship, 0, :total,
                        'REVIEW_REQUIRED', :orderId, NOW(6), NOW(6), NOW(6))
                """)
                .param("listing", listingId).param("agent", agentId).param("buyer", BUYER)
                .param("method", methodId).param("unit", UNIT_PRICE).param("ship", SHIPPING)
                .param("total", TOTAL).param("orderId", "ord-" + UUID.randomUUID())
                .update();
        long paymentId = jdbcClient.sql("SELECT MAX(id) FROM payment").query(Long.class).single();
        return new Fixture(paymentId, listingId, agentId, null, null, null);
    }

    /** {@code REVIEW_REQUIRED} 정산 하나와 그 확정 주문. */
    private Fixture reviewRequiredSettlement() {
        Fixture base = paidOrder("CONFIRMED", "SOLD");
        long settlementId = newSettlement(base.orderId, "REVIEW_REQUIRED");
        newOperation("SETTLEMENT", settlementId, "ACCOUNT_TRANSFER", "UNKNOWN");
        return new Fixture(base.paymentId, base.listingId, null, base.orderId, settlementId, null);
    }

    private long newSettlement(long orderId, String status) {
        long accountId = newLinkedAccount();
        jdbcClient.sql("""
                INSERT INTO settlement (order_id, seller_id, linked_account_id, amount, status,
                                        provider_request_id, institution_tx_id,
                                        provider_request_started_at, created_at, updated_at)
                VALUES (:order, :seller, :account, :amount, :status, :req, :tx,
                        NOW(6), NOW(6), NOW(6))
                """)
                .param("status", status)
                .param("order", orderId).param("seller", SELLER).param("account", accountId)
                .param("amount", TOTAL).param("req", UUID.randomUUID().toString())
                .param("tx", digits(18))
                .update();
        return jdbcClient.sql("SELECT MAX(id) FROM settlement").query(Long.class).single();
    }

    /** {@code REVIEW_REQUIRED} 환불 하나와 그 환불 대기 주문. */
    private Fixture reviewRequiredRefund() {
        Fixture base = paidOrder("REFUND_PENDING", "SOLD");
        jdbcClient.sql("""
                INSERT INTO refund (payment_id, order_id, cause, amount, status,
                                    provider_idempotency_key, created_at, updated_at)
                VALUES (:payment, :order, 'SELLER_CANCEL', :amount, 'REVIEW_REQUIRED',
                        :idem, NOW(6), NOW(6))
                """)
                .param("payment", base.paymentId).param("order", base.orderId)
                .param("amount", TOTAL).param("idem", UUID.randomUUID().toString())
                .update();
        long refundId = jdbcClient.sql("SELECT MAX(id) FROM refund").query(Long.class).single();
        return new Fixture(base.paymentId, base.listingId, null, base.orderId, null, refundId);
    }

    /** 환불은 이미 끝났고 판매자 카드 청구 결과만 모르는 페널티. */
    private Fixture reviewRequiredPenalty() {
        Fixture base = paidOrder("CANCELLED", "SOLD");
        jdbcClient.sql("""
                INSERT INTO cancellation_penalty (order_id, seller_id, amount, status,
                                                  provider_idempotency_key, created_at, updated_at)
                VALUES (:order, :seller, :amount, 'REVIEW_REQUIRED', :idem, NOW(6), NOW(6))
                """)
                .param("order", base.orderId).param("seller", SELLER)
                .param("amount", PENALTY).param("idem", UUID.randomUUID().toString()).update();
        long penaltyId = jdbcClient.sql("SELECT MAX(id) FROM cancellation_penalty").query(Long.class).single();
        return new Fixture(base.paymentId, base.listingId, null, base.orderId, null, null, penaltyId);
    }

    private Fixture paidOrder(String orderStatus, String listingStatus) {
        long sessionId = newSession();
        long listingId = newListing(sessionId, listingStatus);
        jdbcClient.sql("""
                INSERT INTO payment (listing_id, buyer_id, unit_price, quantity, shipping_fee,
                                     points_used, total_amount, status, provider_order_id,
                                     created_at, updated_at)
                VALUES (:listing, :buyer, :unit, 2, :ship, 0, :total, 'SUCCEEDED', :orderId,
                        NOW(6), NOW(6))
                """)
                .param("listing", listingId).param("buyer", BUYER).param("unit", UNIT_PRICE)
                .param("ship", SHIPPING).param("total", TOTAL)
                .param("orderId", "ord-" + UUID.randomUUID()).update();
        long paymentId = jdbcClient.sql("SELECT MAX(id) FROM payment").query(Long.class).single();

        jdbcClient.sql("""
                INSERT INTO `order` (payment_id, listing_id, buyer_id, price, quantity,
                                     shipping_fee, total_amount, delivery_method, status,
                                     version, created_at, updated_at)
                VALUES (:payment, :listing, :buyer, :unit, 2, :ship, :total, 'SHIPPING',
                        :status, 2, NOW(6), NOW(6))
                """)
                .param("payment", paymentId).param("listing", listingId).param("buyer", BUYER)
                .param("unit", UNIT_PRICE).param("ship", SHIPPING).param("total", TOTAL)
                .param("status", orderStatus).update();
        long orderId = jdbcClient.sql("SELECT MAX(id) FROM `order`").query(Long.class).single();
        return new Fixture(paymentId, listingId, null, orderId, null, null);
    }

    private long newSession() {
        jdbcClient.sql("""
                INSERT INTO performance_session (performance_id, starts_at, created_at)
                VALUES (:pid, DATE_ADD(NOW(6), INTERVAL 10 DAY), NOW(6))
                """).param("pid", performanceId).update();
        return jdbcClient.sql("SELECT MAX(id) FROM performance_session").query(Long.class).single();
    }

    private long newListing(long sessionId, String status) {
        jdbcClient.sql("""
                INSERT INTO listing (seller_id, session_id, type, quantity, seat_type, seat_grade,
                                     floor, seat_numbers, seller_attested_adjacent, delivery,
                                     price, face_value, status, version, created_at, updated_at)
                VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1, '[5,6]', TRUE,
                        '["SHIPPING"]', :price, :price, :status, 3, NOW(6), NOW(6))
                """)
                .param("seller", SELLER).param("session", sessionId)
                .param("price", UNIT_PRICE).param("status", status).update();
        return jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    private long newPaymentMethod() {
        jdbcClient.sql("""
                INSERT INTO payment_method (user_id, billing_key, issuer_code, masked_number,
                                            alias, status, created_at, updated_at)
                VALUES (:buyer, :key, '361', '100576******8098', '내 카드', 'ACTIVE', NOW(6), NOW(6))
                """).param("buyer", BUYER).param("key", "bk-" + UUID.randomUUID()).update();
        return jdbcClient.sql("SELECT MAX(id) FROM payment_method").query(Long.class).single();
    }

    private long newAgent(long methodId, String status) {
        jdbcClient.sql("""
                INSERT INTO agent (user_id, payment_method_id, performance_id, max_unit_price,
                                   quantity, expires_at, status, version, created_at, updated_at)
                VALUES (:buyer, :method, :perf, :price, 2,
                        DATE_ADD(NOW(6), INTERVAL 5 DAY), :status, 1, NOW(6), NOW(6))
                """)
                .param("buyer", BUYER).param("method", methodId).param("perf", performanceId)
                .param("price", UNIT_PRICE).param("status", status).update();
        return jdbcClient.sql("SELECT MAX(id) FROM agent").query(Long.class).single();
    }

    private long newLinkedAccount() {
        jdbcClient.sql("""
                INSERT INTO linked_account (user_id, bank_code, account_no, holder_name,
                                            verified_at, created_at, updated_at)
                VALUES (:seller, '088', :no, '판매자', NOW(6), NOW(6), NOW(6))
                """).param("seller", SELLER)
                .param("no", digits(16)).update();
        return jdbcClient.sql("SELECT MAX(id) FROM linked_account").query(Long.class).single();
    }

    private void newOperation(String ownerType, long ownerId, String type, String status) {
        jdbcClient.sql("""
                INSERT INTO financial_operation (owner_type, owner_id, operation_type,
                                                 provider_request_id, institution_tx_id,
                                                 request_started_at, status, created_at, updated_at)
                VALUES (:owner, :id, :type, :req, :tx, NOW(6), :status, NOW(6), NOW(6))
                """)
                .param("owner", ownerType).param("id", ownerId).param("type", type)
                .param("req", UUID.randomUUID().toString())
                .param("tx", digits(18))
                .param("status", status).update();
    }

    /** 유니크 제약을 피하는 자리수 맞춘 숫자열. */
    private static String digits(int length) {
        StringBuilder sb = new StringBuilder(length);
        while (sb.length() < length) {
            sb.append(java.util.concurrent.ThreadLocalRandom.current().nextInt(10));
        }
        return sb.toString();
    }

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", email).param("nickname", nickname).update();
    }

    private String paymentStatus(long id) {
        return single("SELECT status FROM payment WHERE id = :id", id);
    }

    private String listingStatus(long id) {
        return single("SELECT status FROM listing WHERE id = :id", id);
    }

    private String agentStatus(long id) {
        return single("SELECT status FROM agent WHERE id = :id", id);
    }

    private String orderStatus(long id) {
        return single("SELECT status FROM `order` WHERE id = :id", id);
    }

    private String settlementStatus(long id) {
        return single("SELECT status FROM settlement WHERE id = :id", id);
    }

    private String refundStatus(long id) {
        return single("SELECT status FROM refund WHERE id = :id", id);
    }

    private String penaltyStatus(long id) {
        return single("SELECT status FROM cancellation_penalty WHERE id = :id", id);
    }

    private int pointBalance(long userId) {
        return jdbcClient.sql("SELECT point_balance FROM `user` WHERE id = :id")
                .param("id", userId).query(Integer.class).single();
    }

    private int count(String sql) {
        return jdbcClient.sql(sql).query(Integer.class).single();
    }

    private String operationStatus(String ownerType, long ownerId) {
        return jdbcClient.sql("""
                        SELECT status FROM financial_operation
                        WHERE owner_type = :owner AND owner_id = :id
                        ORDER BY id DESC LIMIT 1
                        """)
                .param("owner", ownerType).param("id", ownerId).query(String.class).single();
    }

    private int listingVersion(long id) {
        return jdbcClient.sql("SELECT version FROM listing WHERE id = :id")
                .param("id", id).query(Integer.class).single();
    }

    private int orderVersion(long id) {
        return jdbcClient.sql("SELECT version FROM `order` WHERE id = :id")
                .param("id", id).query(Integer.class).single();
    }

    private String single(String sql, long id) {
        return jdbcClient.sql(sql).param("id", id).query(String.class).single();
    }
}
