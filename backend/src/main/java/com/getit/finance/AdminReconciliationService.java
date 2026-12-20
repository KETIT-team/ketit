package com.getit.finance;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.page.Cursor;
import com.getit.common.page.CursorCodec;
import com.getit.common.page.CursorPage;
import com.getit.common.page.CursorPageRequest;
import com.getit.common.time.Kst;
import com.getit.common.time.Utc;
import com.getit.finance.dto.AggregateRef;
import com.getit.finance.dto.PaymentRef;
import com.getit.finance.dto.PaymentReconcileResponse;
import com.getit.finance.dto.ReconcileRequest;
import com.getit.finance.dto.RefundReconcileResponse;
import com.getit.finance.dto.RefundRetryRequest;
import com.getit.finance.dto.RefundRetryResponse;
import com.getit.finance.dto.ReviewRequiredPaymentItem;
import com.getit.finance.dto.SettlementReconcileResponse;
import com.getit.matching.ListingMatchingService;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.order.OrderStatus;
import com.getit.payment.Payment;
import com.getit.payment.PaymentFinalizer;
import com.getit.payment.PaymentRepository;
import com.getit.payment.PaymentStatus;
import com.getit.refund.Refund;
import com.getit.refund.RefundCause;
import com.getit.refund.RefundRepository;
import com.getit.refund.RefundStatus;
import com.getit.refund.RefundTransactions;
import com.getit.settlement.Settlement;
import com.getit.settlement.SettlementRepository;
import com.getit.settlement.SettlementStatus;
import com.getit.settlement.SettlementTransactions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 관리자 금융 대사. 계약의 정본은 docs/api/trade-api.md §5이고 규범 문장은
 * {@code AP-REC-001}·{@code AP-ORDER-008}이다.
 *
 * <h2>대사는 아무것도 새로 발행하지 않는다</h2>
 * 새 승인도 새 이체도 새 카드 취소도 없다. 관리자가 제공자 조회나 콘솔에서 확보한 근거로
 * <b>이미 벌어진 일을 기록</b>할 뿐이다. 그래서 확정 자체는 각 영역이 이미 가진 확정 서비스
 * ({@link PaymentFinalizer}·{@link SettlementTransactions}·{@link RefundTransactions})를
 * 그대로 부른다 — 정상 경로와 같은 결과를 남겨야 하고({@code AP-REC-001}: 관리자 전용 상태
 * 신설 금지), 같은 전이를 두 번 구현하면 반드시 갈라진다.
 *
 * <h2>{@code version}은 잠금이 아니다</h2>
 * stale-read 가드다(§1.6). 관리자가 낡은 목록을 보고 판정하는 것을 막으며, 불일치면
 * <b>아무것도 바뀌지 않은 채</b> 409다. 대상마다 요구 필드가 다르다 — 결제는
 * {@code listingVersion}(이 대사로 매물이 전이한다), 정산·환불은 {@code orderVersion}이다.
 */
@Service
public class AdminReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(AdminReconciliationService.class);

    private final PaymentRepository paymentRepository;
    private final SettlementRepository settlementRepository;
    private final RefundRepository refundRepository;
    private final OrderRepository orderRepository;
    private final FinancialOperationRepository operationRepository;
    private final PaymentFinalizer paymentFinalizer;
    private final SettlementTransactions settlementTransactions;
    private final RefundTransactions refundTransactions;
    private final ObjectProvider<ListingMatchingService> matchingServiceProvider;
    private final JdbcClient jdbcClient;
    private final CursorCodec cursorCodec;

    public AdminReconciliationService(
            PaymentRepository paymentRepository,
            SettlementRepository settlementRepository,
            RefundRepository refundRepository,
            OrderRepository orderRepository,
            FinancialOperationRepository operationRepository,
            PaymentFinalizer paymentFinalizer,
            SettlementTransactions settlementTransactions,
            RefundTransactions refundTransactions,
            ObjectProvider<ListingMatchingService> matchingServiceProvider,
            JdbcClient jdbcClient,
            CursorCodec cursorCodec) {
        this.paymentRepository = paymentRepository;
        this.settlementRepository = settlementRepository;
        this.refundRepository = refundRepository;
        this.orderRepository = orderRepository;
        this.operationRepository = operationRepository;
        this.paymentFinalizer = paymentFinalizer;
        this.settlementTransactions = settlementTransactions;
        this.refundTransactions = refundTransactions;
        this.matchingServiceProvider = matchingServiceProvider;
        this.jdbcClient = jdbcClient;
        this.cursorCodec = cursorCodec;
    }

    /**
     * 확인 대기 결제 목록. 오래 기다린 건이 먼저다({@code updated_at ASC, id ASC}).
     *
     * <p>커서는 {@link Cursor}를 재사용하지만 담는 값이 {@code created_at}이 아니라
     * <b>{@code updated_at}</b>이다 — 이 목록만 정렬 축이 다르다. 커서는 클라이언트에게
     * 불투명한 문자열이라 형식은 그대로 두고 의미만 바꿔 쓴다.
     */
    @Transactional(readOnly = true)
    public CursorPage<ReviewRequiredPaymentItem> reviewRequiredPayments(CursorPageRequest page) {
        Cursor cursor = page.cursor();
        List<ReviewRequiredPaymentItem> rows = new ArrayList<>(jdbcClient.sql("""
                        SELECT p.id, p.status, p.agent_id, p.buyer_id,
                               p.listing_id, p.unit_price, p.quantity, p.shipping_fee,
                               p.total_amount, p.unknown_since, p.updated_at,
                               l.status AS listing_status, l.version AS listing_version,
                               a.status AS agent_status
                          FROM payment p
                          JOIN listing l ON l.id = p.listing_id
                          LEFT JOIN agent a ON a.id = p.agent_id
                         WHERE p.status = 'REVIEW_REQUIRED'
                           AND (:cursorUpdatedAt IS NULL
                                OR p.updated_at > :cursorUpdatedAt
                                OR (p.updated_at = :cursorUpdatedAt AND p.id > :cursorId))
                         ORDER BY p.updated_at ASC, p.id ASC
                         LIMIT :limit
                        """)
                .param("cursorUpdatedAt", cursor == null ? null
                        : Utc.toDb(cursor.createdAt()))
                .param("cursorId", cursor == null ? null : cursor.id())
                .param("limit", page.fetchSize())
                .query((rs, rowNum) -> new ReviewRequiredPaymentItem(
                        rs.getLong("id"),
                        PaymentStatus.valueOf(rs.getString("status")).userState(),
                        rs.getObject("agent_id") == null ? "MANUAL" : "AUTOMATIC",
                        rs.getLong("buyer_id"),
                        rs.getLong("listing_id"),
                        rs.getString("listing_status"),
                        rs.getInt("listing_version"),
                        rs.getObject("agent_id") == null ? null : rs.getLong("agent_id"),
                        rs.getString("agent_status"),
                        rs.getInt("unit_price"),
                        rs.getInt("quantity"),
                        rs.getInt("shipping_fee"),
                        rs.getInt("total_amount"),
                        Kst.format(Utc.fromDb(rs, "unknown_since"))))
                .list());

        boolean hasNext = rows.size() > page.limit();
        if (hasNext) {
            rows = rows.subList(0, page.limit());
        }
        if (!hasNext || rows.isEmpty()) {
            return CursorPage.last(rows);
        }
        ReviewRequiredPaymentItem last = rows.get(rows.size() - 1);
        Instant lastUpdatedAt = updatedAtOfPayment(last.paymentId());
        return CursorPage.of(rows, cursorCodec.encode(new Cursor(lastUpdatedAt, last.paymentId())));
    }

    /**
     * 결제를 성공 또는 실패로 확정한다({@code AC-AP-REC-001}).
     *
     * <p>결과는 정상 경로와 <b>같다</b> — 성공은 {@code AP-PAY-003}, 실패는
     * {@code AP-PAY-004}와 동일하다. 실패 확정 뒤에는 커밋 이후 다음 후보 매칭이 돌아간다.
     */
    public PaymentReconcileResponse reconcilePayment(Long paymentId, ReconcileRequest request) {
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(ReconcileErrors::paymentNotFound);
        if (payment.getStatus() != PaymentStatus.REVIEW_REQUIRED) {
            throw ReconcileErrors.paymentNotReviewable();
        }
        requireListingVersion(payment.getListingId(), request.listingVersion());
        audit("payment", paymentId, request);

        Long orderId = null;
        if (request.succeeded()) {
            // 관리자가 조회로 승인을 확인했으므로 제공자 결제 키는 없다. 정상 경로의 확정과
            // 같은 메서드를 쓰는 것이 요점이다 — 관리자 전용 전이를 만들지 않는다.
            orderId = paymentFinalizer.finalizeSuccess(paymentId, null, Instant.now());
        } else {
            Long listingId = paymentFinalizer.finalizeFailure(paymentId);
            rematchAfter(listingId);
        }

        Payment after = paymentRepository.findById(paymentId).orElseThrow();
        return new PaymentReconcileResponse(
                paymentId,
                after.getStatus().userState(),
                orderId,
                listingRef(payment.getListingId()),
                agentRef(payment.getAgentId()));
    }

    /**
     * 정산을 성공 또는 실패로 확정한다.
     *
     * <p><b>주문은 건드리지 않는다.</b> {@code CONFIRMED}에 머물고 {@code version}도 그대로다 —
     * 이체가 실패했다고 확정된 거래가 되돌아가지는 않는다({@code AP-ORDER-004}).
     */
    public SettlementReconcileResponse reconcileSettlement(
            Long settlementId, ReconcileRequest request) {

        Settlement settlement = settlementRepository.findById(settlementId)
                .orElseThrow(ReconcileErrors::settlementNotFound);
        if (settlement.getStatus() != SettlementStatus.REVIEW_REQUIRED) {
            throw ReconcileErrors.settlementNotReviewable();
        }
        Order order = requireOrderVersion(settlement.getOrderId(), request.orderVersion());
        audit("settlement", settlementId, request);

        Long operationId = transferOperationId(settlementId);
        if (request.succeeded()) {
            // 제공자 거래 식별자는 관리자가 조회로 확인한 것이고 여기로 들어오지 않는다.
            settlementTransactions.finalizeSuccess(settlementId, operationId, null);
        } else {
            settlementTransactions.recordAdminFailure(settlementId, operationId);
        }

        Settlement after = settlementRepository.findById(settlementId).orElseThrow();
        return new SettlementReconcileResponse(
                settlementId,
                after.getStatus().name(),
                after.getAmount(),
                new AggregateRef(order.getId(), order.getStatus().name(), order.getVersion()),
                Kst.format(Instant.now()));
    }

    /**
     * 환불을 성공 또는 실패로 확정한다.
     *
     * <p>성공은 사유에 따라 주문 종결 상태가 갈리고({@code SELLER_CANCEL}은 {@code CANCELLED},
     * 분쟁 승소는 {@code REFUNDED}) 승인 보상 환불은 주문이 없어 매물이 소유 애그리게이트다.
     * 그 분기는 {@link RefundTransactions}가 이미 갖고 있으므로 여기서 다시 쓰지 않는다.
     */
    public RefundReconcileResponse reconcileRefund(Long refundId, ReconcileRequest request) {
        Refund refund = refundRepository.findById(refundId)
                .orElseThrow(ReconcileErrors::refundNotFound);
        if (refund.getStatus() != RefundStatus.REVIEW_REQUIRED) {
            throw ReconcileErrors.refundNotReviewable();
        }

        Order order = null;
        Long listingId = null;
        if (refund.getOrderId() != null) {
            order = requireOrderVersion(refund.getOrderId(), request.orderVersion());
            listingId = order.getListingId();
        } else {
            // 승인 보상 환불은 주문이 없다. 소유 애그리게이트 루트가 매물이므로 그 version을
            // 요구한다(§1.6). 매물 id는 원 결제에서 읽는다.
            listingId = paymentRepository.findById(refund.getPaymentId())
                    .map(Payment::getListingId)
                    .orElseThrow(ReconcileErrors::refundNotFound);
            requireListingVersion(listingId, request.listingVersion());
        }
        audit("refund", refundId, request);

        if (request.succeeded()) {
            refundTransactions.finalizeSuccess(refundId, null);
        } else {
            refundTransactions.finalizeFailure(refundId);
        }

        Refund after = refundRepository.findById(refundId).orElseThrow();
        Payment payment = paymentRepository.findById(after.getPaymentId()).orElseThrow();
        Order afterOrder = order == null ? null
                : orderRepository.findById(order.getId()).orElseThrow();
        return new RefundReconcileResponse(
                refundId,
                after.getStatus().name(),
                after.getCause().name(),
                after.getAmount(),
                new PaymentRef(payment.getId(), payment.getStatus().userState()),
                afterOrder == null ? null : new AggregateRef(
                        afterOrder.getId(), afterOrder.getStatus().name(), afterOrder.getVersion()),
                after.getCause() == RefundCause.APPROVAL_COMPENSATION
                        ? listingRef(listingId) : null,
                Kst.format(Instant.now()));
    }

    /**
     * 실패로 확정된 환불을 새 멱등키로 다시 연다(ERD §5.6 {@code FAILED → REQUESTED}, 관리자).
     *
     * <p>제공자의 취소 거절은 자동으로 실패가 되지 않고 확인 대기로 오며, 관리자가 실패로 확정한 뒤
     * 거절 사유(매입 마감 등)가 풀리면 여기서 다시 보낸다. 전에는 이 전이를 일으킬 경로가 없어 주문이
     * {@code REFUND_PENDING}에 영영 머물고 구매자 돈이 묶였다. 이 명령은 카드 취소를 직접 부르지
     * 않는다 — 환불 스케줄러가 {@code REQUESTED}를 집어 가 같은 실행기로 보낸다.
     */
    public RefundRetryResponse retryRefund(Long refundId, RefundRetryRequest request) {
        Refund refund = refundRepository.findById(refundId)
                .orElseThrow(ReconcileErrors::refundNotFound);
        if (refund.getStatus() != RefundStatus.FAILED) {
            throw ReconcileErrors.refundNotRetryable();
        }
        Long listingId;
        if (refund.getOrderId() != null) {
            Order order = requireOrderVersion(refund.getOrderId(), request.orderVersion());
            if (order.getStatus() != OrderStatus.REFUND_PENDING) {
                throw ReconcileErrors.refundNotRetryable();
            }
            listingId = order.getListingId();
        } else {
            listingId = paymentRepository.findById(refund.getPaymentId())
                    .map(Payment::getListingId)
                    .orElseThrow(ReconcileErrors::refundNotFound);
            requireListingVersion(listingId, request.listingVersion());
        }
        log.info("관리자 환불 재시도. refundId={}, note={}", refundId, request.note());

        if (!refundTransactions.reopenForRetry(refundId)) {
            // 확인과 UPDATE 사이에 다른 관리자가 먼저 열었다.
            throw ReconcileErrors.refundNotRetryable();
        }

        Refund after = refundRepository.findById(refundId).orElseThrow();
        Order afterOrder = after.getOrderId() == null ? null
                : orderRepository.findById(after.getOrderId()).orElseThrow();
        return new RefundRetryResponse(
                refundId,
                after.getStatus().name(),
                after.getCause().name(),
                after.getAmount(),
                afterOrder == null ? null : new AggregateRef(
                        afterOrder.getId(), afterOrder.getStatus().name(), afterOrder.getVersion()),
                after.getCause() == RefundCause.APPROVAL_COMPENSATION ? listingRef(listingId) : null,
                Kst.format(Instant.now()));
    }

    // ---- 가드와 조회 ----------------------------------------------------

    /** {@code listing}은 BE-3 소유라 읽기만 한다. */
    private void requireListingVersion(Long listingId, Integer expected) {
        if (expected == null) {
            throw ApiException.of(ErrorCode.VERSION_REQUIRED);
        }
        Integer actual = jdbcClient.sql("SELECT version FROM listing WHERE id = :id")
                .param("id", listingId).query(Integer.class).optional().orElse(null);
        if (actual == null || !actual.equals(expected)) {
            throw ApiException.of(ErrorCode.VERSION_CONFLICT);
        }
    }

    private Order requireOrderVersion(Long orderId, Integer expected) {
        if (expected == null) {
            throw ApiException.of(ErrorCode.VERSION_REQUIRED);
        }
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> ApiException.of(ErrorCode.VERSION_CONFLICT));
        if (order.getVersion() != expected) {
            throw ApiException.of(ErrorCode.VERSION_CONFLICT);
        }
        return order;
    }

    /** 이 정산의 원 이체 작업. 대사는 그 행에 결과를 적고 새 작업을 만들지 않는다. */
    private Long transferOperationId(Long settlementId) {
        return operationRepository
                .findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType.SETTLEMENT, settlementId)
                .stream()
                .filter(o -> o.getOperationType() == OperationType.ACCOUNT_TRANSFER)
                .reduce((first, second) -> second)
                .map(FinancialOperation::getId)
                .orElse(null);
    }

    private AggregateRef listingRef(Long listingId) {
        if (listingId == null) {
            return null;
        }
        return jdbcClient.sql("SELECT id, status, version FROM listing WHERE id = :id")
                .param("id", listingId)
                .query((rs, rowNum) -> new AggregateRef(
                        rs.getLong("id"), rs.getString("status"), rs.getInt("version")))
                .optional().orElse(null);
    }

    private AggregateRef agentRef(Long agentId) {
        if (agentId == null) {
            return null;
        }
        return jdbcClient.sql("SELECT id, status, version FROM agent WHERE id = :id")
                .param("id", agentId)
                .query((rs, rowNum) -> new AggregateRef(
                        rs.getLong("id"), rs.getString("status"), rs.getInt("version")))
                .optional().orElse(null);
    }

    private Instant updatedAtOfPayment(Long paymentId) {
        return jdbcClient.sql("SELECT updated_at FROM payment WHERE id = :id")
                .param("id", paymentId).query((rs, rowNum) -> Utc.fromDb(rs, "updated_at")).single();
    }

    /** 실패 확정이 커밋된 <b>뒤에</b> 다음 후보를 찾는다(SEQ-05). */
    private void rematchAfter(Long listingId) {
        if (listingId == null) {
            return;
        }
        ListingMatchingService matching = matchingServiceProvider.getIfAvailable();
        if (matching != null) {
            matching.rematchAfterFailure(listingId);
        }
    }

    /**
     * 판정 메모는 <b>컬럼이 없다.</b> 분쟁 판정 메모와 같은 취급이며(ERD §3.16) 요청은 받되
     * 저장하지 않는다. 그래도 누가 무엇을 근거로 판정했는지는 남아야 하므로 로그로 남긴다.
     */
    private void audit(String target, Long id, ReconcileRequest request) {
        log.info("관리자 대사. target={}, id={}, outcome={}, note={}",
                target, id, request.outcome(), request.note());
    }
}
