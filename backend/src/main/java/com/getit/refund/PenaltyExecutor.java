package com.getit.refund;

import com.getit.agent.PaymentMethodReader;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.NotificationService;
import com.getit.contract.PointService;
import com.getit.contract.ProviderOutcome;
import com.getit.payment.PaymentStatus;
import com.getit.payment.ProviderOrderIds;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 판매자 취소 페널티의 청구와 포인트 적립. 정본은 {@code ESCROW-PT-001~003}이다.
 *
 * <h2>환불과 완전히 독립이다</h2>
 * <b>이 청구의 성패가 구매자 환불을 절대 막지 않는다</b>({@code ESCROW-PT-001}). 그래서 행도
 * 스케줄도 따로다 — 한 흐름에 묶으면 페널티가 실패했을 때 환불이 함께 멈추는 코드가 언젠가
 * 생긴다.
 *
 * <p>복구 사다리는 자동구매 카드 승인과 같다({@code ESCROW-PT-002}). 같은
 * {@code provider_idempotency_key}로 재시도하고, 판별이 안 되면 {@code REVIEW_REQUIRED}다.
 * 하나만 다르다 — 청구할 카드를 그때그때 고르므로, 응답을 잃은 청구는 다시 보내기 전에 주문 조회부터 한다.
 *
 * <h2>적립은 확정된 뒤에만</h2>
 * 청구가 {@code SUCCEEDED}로 확정되는 순간 그 전액을 구매자에게 포인트로 적립한다
 * ({@code ESCROW-PT-003}). <b>청구가 끝내 성공하지 못하면 아무것도 적립하지 않는다</b> —
 * 받지 못한 돈을 주는 셈이 되기 때문이다.
 */
@Service
public class PenaltyExecutor {

    private static final Logger log = LoggerFactory.getLogger(PenaltyExecutor.class);

    private final CancellationPenaltyRepository penaltyRepository;
    private final PenaltyTransactions transactions;
    private final PaymentMethodReader paymentMethodReader;
    private final CardPaymentGateway cardPaymentGateway;
    private final JdbcClient jdbcClient;

    public PenaltyExecutor(
            CancellationPenaltyRepository penaltyRepository,
            PenaltyTransactions transactions,
            PaymentMethodReader paymentMethodReader,
            CardPaymentGateway cardPaymentGateway,
            JdbcClient jdbcClient) {

        this.penaltyRepository = penaltyRepository;
        this.transactions = transactions;
        this.paymentMethodReader = paymentMethodReader;
        this.cardPaymentGateway = cardPaymentGateway;
        this.jdbcClient = jdbcClient;
    }

    /** 페널티 하나를 판매자 카드로 청구한다. */
    public void execute(Long penaltyId) {
        CancellationPenalty penalty = penaltyRepository.findById(penaltyId).orElse(null);
        if (penalty == null || penalty.getStatus().isTerminal()) {
            return;
        }
        if (penalty.getStatus() == PaymentStatus.UNKNOWN) {
            // 앞서 보낸 청구가 승인됐는지부터 본다. 그사이 판매자가 카드를 바꿨으면 같은 키라도 다른 카드로 나가,
            // 승인된 청구를 거절로 덮거나 두 번 청구할 수 있다.
            ProviderOutcome earlier = resolveByLookup(penalty);
            if (earlier != ProviderOutcome.FAILED) {
                return;
            }
        }
        String billingKey = findSellerBillingKey(penalty.getSellerId()).orElse(null);
        if (billingKey == null) {
            // 마지막 카드는 해지할 수 없으므로(ESCROW-PT-001) 정상 경로에서는 없다. 앞서 보낸 청구가 있으면 그
            // 결과부터 찾고, 없으면 사람이 푼다.
            log.warn("판매자 결제수단이 없어 페널티를 청구할 수 없다. penalty={}", penaltyId);
            escalate(penaltyId);
            return;
        }
        String idempotencyKey = transactions.commitIdempotencyKey(penaltyId);

        CardPaymentGateway.CardApproval approval;
        try {
            // ---- 외부 호출 구간. 트랜잭션 밖이며 재시도는 같은 키로 온다 ----
            approval = cardPaymentGateway.approve(
                    // 주문번호도 같은 값을 쓴다. 시도마다 새로 만들면 제공자에게는 같은 키의 다른 주문이고, 키 보관
                    // 기간(15일)이 지난 뒤의 재시도는 새 주문으로 한 번 더 청구된다. 키는 이미 커밋돼 있고
                    // 토스 주문번호 형식(6~64자, 영문·숫자·-·_)에도 맞는다.
                    idempotencyKey, idempotencyKey, billingKey,
                    // 페널티는 판매자 카드로 청구한다. 그 사람의 빌링키에 대응하는 값이다.
                    com.getit.contract.CustomerKeys.of(penalty.getSellerId()),
                    penalty.getAmount());
        } catch (UnsupportedOperationException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("페널티 청구가 응답을 남기지 않았다. 같은 키로 재시도해 대사한다. penalty={}",
                    penaltyId, e);
            transactions.markUnknown(penaltyId);
            return;
        }

        if (approval.outcome() == ProviderOutcome.SUCCEEDED) {
            transactions.finalizeSuccessAndAward(penaltyId, approval.providerPaymentKey());
        } else if (approval.outcome() == ProviderOutcome.FAILED) {
            // 한도 초과 등 명확한 거절. 적립하지 않는다(ESCROW-PT-003).
            transactions.finalizeFailure(penaltyId);
        } else {
            transactions.markUnknown(penaltyId);
        }
    }

    /**
     * 재시도로도 판별되지 않은 건을 관리자에게 넘긴다({@code ESCROW-PT-002}).
     *
     * <p>응답을 잃은 청구({@code UNKNOWN})는 넘기기 전에 주문 조회로 한 번 더 본다. 실제로는 승인된 청구를 그냥
     * 넘기면 판매자에게서는 걷었는데 구매자는 보상을 받지 못한다. 조회는 결제를 만들지 않아 안전하다.
     */
    public void escalate(Long penaltyId) {
        CancellationPenalty penalty = penaltyRepository.findById(penaltyId).orElseThrow();
        if (penalty.getStatus() != PaymentStatus.UNKNOWN) {
            transactions.escalate(penaltyId);
            return;
        }
        switch (resolveByLookup(penalty)) {
            case SUCCEEDED -> { }
            case FAILED -> transactions.finalizeFailure(penaltyId);
            case UNKNOWN -> transactions.escalate(penaltyId);
        }
    }

    /**
     * 응답을 잃은 청구를 주문 조회로 판별한다. 승인됐으면 여기서 확정하고, 나머지는 호출자가 정한다. 조회는 결제를
     * 만들지 않는다.
     */
    private ProviderOutcome resolveByLookup(CancellationPenalty penalty) {
        CardPaymentGateway.CardApproval looked;
        try {
            // ---- 외부 호출 구간. 트랜잭션 밖이다. 청구할 때 주문번호로도 멱등키를 썼다 ----
            looked = cardPaymentGateway.lookupByOrderId(
                    penalty.getProviderIdempotencyKey(), CardPaymentGateway.Merchant.BILLING);
        } catch (UnsupportedOperationException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("페널티 주문 조회가 실패했다. penalty={}", penalty.getId(), e);
            return ProviderOutcome.UNKNOWN;
        }
        if (looked.outcome() == ProviderOutcome.SUCCEEDED) {
            transactions.finalizeSuccessAndAward(penalty.getId(), looked.providerPaymentKey());
        }
        return looked.outcome();
    }

    /**
     * 판매자의 활성 자동결제 카드.
     *
     * <p>{@code payment_method}는 BE-1 소유라 읽기만 한다. 여러 장이면 가장 최근 것을 쓴다 —
     * 페널티는 사용자가 카드를 고르는 조작이 아니므로 서버가 정해야 한다.
     */
    private Optional<String> findSellerBillingKey(Long sellerId) {
        return jdbcClient.sql("""
                        SELECT id FROM payment_method
                        WHERE user_id = :id AND status = 'ACTIVE'
                          AND billing_key IS NOT NULL AND revocation_requested_at IS NULL
                        ORDER BY id DESC LIMIT 1
                        """)
                .param("id", sellerId)
                .query(Long.class)
                .optional()
                .flatMap(paymentMethodReader::findBillingKey);
    }

    /**
     * 페널티 실행의 트랜잭션 경계. 별도 빈인 이유는 정산·환불과 같다 — 같은 빈 안의 자기
     * {@code @Transactional} 호출은 프록시를 거치지 않아 경계가 조용히 사라진다.
     */
    @Service
    public static class PenaltyTransactions {

        private final CancellationPenaltyRepository penaltyRepository;
        private final NotificationService notificationService;
        private final PointService pointService;
        private final JdbcClient jdbcClient;

        public PenaltyTransactions(
                CancellationPenaltyRepository penaltyRepository,
                NotificationService notificationService,
                PointService pointService,
                JdbcClient jdbcClient) {

            this.penaltyRepository = penaltyRepository;
            this.notificationService = notificationService;
            this.pointService = pointService;
            this.jdbcClient = jdbcClient;
        }

        /** 승인 발행 전에 멱등키를 커밋한다. 이미 있으면 그대로 쓴다 — 재시도가 같은 키를 써야 한다. */
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public String commitIdempotencyKey(Long penaltyId) {
            CancellationPenalty penalty = penaltyRepository.findById(penaltyId).orElseThrow();
            penalty.markIdempotencyKey(ProviderOrderIds.nextIdempotencyKey());
            penaltyRepository.flush();
            return penalty.getProviderIdempotencyKey();
        }

        /**
         * 청구 성공과 포인트 적립을 한 트랜잭션에 적는다({@code ESCROW-PT-003}).
         *
         * <p>나뉘면 "판매자에게서는 걷었는데 구매자에게는 안 준" 상태가 실재하게 된다.
         */
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void finalizeSuccessAndAward(Long penaltyId, String providerPaymentKey) {
            CancellationPenalty penalty = penaltyRepository.findById(penaltyId).orElseThrow();
            if (penalty.getStatus() == PaymentStatus.SUCCEEDED) {
                return;
            }
            penalty.succeed(providerPaymentKey);

            Long buyerId = findBuyerId(penalty.getOrderId());
            if (buyerId != null) {
                pointService.award(buyerId, penalty.getAmount(), penalty.getId());
                notificationService.notify(buyerId, "PENALTY_COMPENSATION", penalty.getOrderId(),
                        compensationTitle(penalty.getOrderId()),
                        String.format(Locale.ROOT, "%,d", penalty.getAmount()) + "P가 적립되었습니다.",
                        "/trade/" + penalty.getOrderId());
            }
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void finalizeFailure(Long penaltyId) {
            penaltyRepository.findById(penaltyId).ifPresent(CancellationPenalty::fail);
        }

        /**
         * 관리자가 제공자 콘솔로 확인한 결과를 적는다({@code ESCROW-PT-002}, {@code AP-REC-001}).
         *
         * <p>행을 잠근 뒤 확인 대기인지 다시 본다. 두 관리자가 동시에 반대로 판정하면 늦은 "청구 안 됨"이
         * {@code SUCCEEDED}를 덮어, 구매자는 포인트를 받았는데 장부에는 걷지 못한 페널티로 남는다.
         *
         * <p>자기 트랜잭션을 열지 않고 {@code AdminDecisionTransactions}에 얹힌다. 따로 커밋하면 판정 기록과 갈라진다.
         *
         * @return 이 판정을 적었으면 {@code true}, 이미 다른 판정이 끝났으면 {@code false}
         */
        @Transactional
        public boolean decideByAdmin(Long penaltyId, boolean charged) {
            CancellationPenalty penalty = penaltyRepository.findByIdForUpdate(penaltyId).orElseThrow();
            if (penalty.getStatus() != PaymentStatus.REVIEW_REQUIRED) {
                return false;
            }
            if (charged) {
                // 결제 키는 관리자가 콘솔에서 확인한 것이고 여기로 들어오지 않는다. 프록시를 거치지 않는 호출이라
                // 이 트랜잭션과 잠금이 그대로 이어진다.
                finalizeSuccessAndAward(penaltyId, null);
            } else {
                penalty.fail();
            }
            return true;
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void markUnknown(Long penaltyId) {
            penaltyRepository.findById(penaltyId)
                    .filter(p -> !p.getStatus().isTerminal())
                    .ifPresent(CancellationPenalty::markUnknown);
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void escalate(Long penaltyId) {
            penaltyRepository.findById(penaltyId).ifPresent(CancellationPenalty::requireReview);
        }

        /**
         * 페널티가 생긴 사유를 제목에 쓴다. 판매자 귀책 분쟁 환불({@code ESCROW-PT-004})을 "취소"라고 부르면
         * 구매자는 취소한 적 없는 거래의 알림으로 읽는다. 사유는 같은 트랜잭션에서 만든 환불 행의 {@code cause}다.
         */
        private String compensationTitle(Long orderId) {
            boolean dispute = jdbcClient.sql("SELECT cause FROM refund WHERE order_id = :id")
                    .param("id", orderId)
                    .query(String.class)
                    .optional()
                    .filter(RefundCause.DISPUTE_BUYER_WON.name()::equals)
                    .isPresent();
            return dispute ? "분쟁 보상 포인트가 적립되었습니다" : "취소 보상 포인트가 적립되었습니다";
        }

        private Long findBuyerId(Long orderId) {
            return jdbcClient.sql("SELECT buyer_id FROM `order` WHERE id = :id")
                    .param("id", orderId)
                    .query(Long.class)
                    .optional()
                    .orElse(null);
        }
    }
}
