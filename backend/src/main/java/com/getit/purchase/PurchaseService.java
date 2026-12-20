package com.getit.purchase;

import com.getit.matching.ListingMatchingService;
import org.springframework.beans.factory.ObjectProvider;
import com.getit.agent.PaymentMethodReader;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.security.CurrentUserProvider;
import com.getit.common.time.Kst;
import com.getit.common.time.Utc;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.CustomerKeys;
import com.getit.contract.ProviderOutcome;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.payment.Payment;
import com.getit.payment.ApprovalCompensationService;
import com.getit.payment.PaymentFinalizer;
import com.getit.payment.PaymentRepository;
import com.getit.purchase.dto.PurchaseListingRequest;
import com.getit.purchase.dto.PurchaseOfferRequest;
import com.getit.purchase.dto.PurchaseResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * 수동구매·제안가 결제의 <b>트랜잭션 밖</b> 절차. 정본은 docs/api/trade-api.md §4다.
 *
 * <p>순서는 자동구매와 같다 — 선점 커밋 → 멱등키 커밋 → 확정 호출 1회 → 결과 트랜잭션.
 * 다른 점은 <b>사람이 응답을 기다린다</b>는 것뿐이다.
 *
 * <p>제공자 호출만 두 갈래다. 구매자가 등록해 둔 결제수단을 지목하면 자동구매와 같은
 * {@code approve}(빌링 승인)로, 위젯이 발급한 {@code paymentKey}를 보내면 {@code confirm}으로
 * 간다. <b>승인 이후는 한 줄도 갈리지 않는다</b>({@code ESCROW-FLOW-001}).
 *
 * <p>사람이 기다린다는 그 차이가 미확정 처리를 갈라 놓는다. 자동구매는 {@code UNKNOWN}으로 두고
 * 대사 스케줄러가 나중에 집지만, 여기서는 같은 결과 트랜잭션에서 곧바로 {@code REVIEW_REQUIRED}까지
 * 옮긴다. 그래야 202 응답이 실제 DB 상태와 같은 것을 말한다(§4.3).
 *
 * <p><b>이 클래스에 트랜잭션이 없다.</b> 경계는 {@link PurchaseClaimService}와
 * {@link PaymentFinalizer}에 있고, 그래야 외부 호출이 트랜잭션 안으로 들어갈 수 없다.
 */
@Service
public class PurchaseService {

    private static final Logger log = LoggerFactory.getLogger(PurchaseService.class);

    /** 자동확정은 공연 회차 시작 24시간 뒤다({@code AP-ORDER-003}). 컬럼이 아니라 파생값이다. */
    private static final Duration AUTO_CONFIRM_AFTER_SESSION_START = Duration.ofHours(24);

    private final PurchaseClaimService claimService;
    private final PaymentFinalizer finalizer;
    private final ApprovalCompensationService compensationService;
    private final PaymentRepository paymentRepository;
    private final OrderRepository orderRepository;
    private final CardPaymentGateway cardPaymentGateway;
    private final PaymentMethodReader paymentMethodReader;
    private final CurrentUserProvider currentUserProvider;
    private final JdbcClient jdbcClient;
    private final ObjectProvider<ListingMatchingService> matchingServiceProvider;

    public PurchaseService(
            PurchaseClaimService claimService,
            PaymentFinalizer finalizer,
            ApprovalCompensationService compensationService,
            PaymentRepository paymentRepository,
            OrderRepository orderRepository,
            CardPaymentGateway cardPaymentGateway,
            PaymentMethodReader paymentMethodReader,
            CurrentUserProvider currentUserProvider,
            JdbcClient jdbcClient,
            ObjectProvider<ListingMatchingService> matchingServiceProvider) {

        this.claimService = claimService;
        this.finalizer = finalizer;
        this.compensationService = compensationService;
        this.paymentRepository = paymentRepository;
        this.orderRepository = orderRepository;
        this.cardPaymentGateway = cardPaymentGateway;
        this.paymentMethodReader = paymentMethodReader;
        this.currentUserProvider = currentUserProvider;
        this.jdbcClient = jdbcClient;
        this.matchingServiceProvider = matchingServiceProvider;
    }

    public PurchaseResponse purchaseListing(
            Long listingId, PurchaseListingRequest request, String idempotencyKey) {
        Long buyerId = currentUserProvider.requireUserId();
        Instant now = Instant.now();

        Optional<PurchaseResponse> earlier =
                earlierAttempt(idempotencyKey, buyerId, () -> listingId, null, request.deliveryMethod());
        if (earlier.isPresent()) {
            return earlier.get();
        }

        String billingKey = resolveBillingKey(request.paymentMethodId());
        rejectIfAlreadyTaken(listingId, buyerId);

        PurchaseClaimService.Claim claim = claimService.claimListing(listingId, buyerId,
                new PurchaseClaimService.PurchaseInput(
                        request.paymentKey(), request.paymentMethodId(), request.amount(),
                        request.deliveryMethod(), request.expectedUnitPrice(), request.pointsUsed(),
                        idempotencyKey),
                now);

        return confirmAndBuild(claim, buyerId, request.paymentKey(), billingKey,
                request.deliveryMethod(), now);
    }

    public PurchaseResponse purchasePriceOffer(
            Long priceOfferId, PurchaseOfferRequest request, String idempotencyKey) {
        Long buyerId = currentUserProvider.requireUserId();
        Instant now = Instant.now();

        Optional<PurchaseResponse> earlier = earlierAttempt(
                idempotencyKey, buyerId, () -> offerListingId(priceOfferId), priceOfferId, request.deliveryMethod());
        if (earlier.isPresent()) {
            return earlier.get();
        }

        String billingKey = resolveBillingKey(request.paymentMethodId());

        PurchaseClaimService.Claim claim = claimService.claimPriceOffer(priceOfferId, buyerId,
                new PurchaseClaimService.PurchaseInput(
                        request.paymentKey(), request.paymentMethodId(), request.amount(),
                        request.deliveryMethod(), null, request.pointsUsed(), idempotencyKey),
                now);

        return confirmAndBuild(claim, buyerId, request.paymentKey(), billingKey,
                request.deliveryMethod(), now);
    }

    /**
     * 같은 {@code Idempotency-Key}로 이미 만든 결제가 있으면 그 결제의 지금 상태를 응답으로 만든다.
     *
     * <p>2xx·4xx 응답은 멱등 계층이 재생하므로 여기까지 오는 재요청은 첫 요청이 5xx였거나 처리 도중 죽은 경우다.
     * 다시 선점하면 매물이 이미 결제 대기라 409 {@code LISTING_NOT_AVAILABLE}이 나가는데, 그건 첫 요청이 만든
     * 결제의 결과가 아니다. 그래서 <b>선점도 승인도 다시 하지 않고</b> 읽기만 한다(trade-api §1.5의 조회 전용
     * 복구 경로). 승인이 나갔는지 모르는 결제의 판별은 대사가 같은 주문번호 조회로 한다.
     *
     * <p>{@code provider_order_id}는 전역 유일이라 다른 매물이나 다른 회원의 결제가 걸릴 수 있다. 그건 앞 요청의
     * 재시도가 아니므로 남의 결제를 보여 주지 않고 키 오용으로 끊는다.
     */
    private Optional<PurchaseResponse> earlierAttempt(
            String idempotencyKey, Long buyerId, java.util.function.Supplier<Long> expectedListingId,
            Long priceOfferId, String deliveryMethod) {

        return paymentRepository.findByProviderOrderId(idempotencyKey).map(payment -> {
            if (!payment.getBuyerId().equals(buyerId) || !payment.getListingId().equals(expectedListingId.get())) {
                throw ApiException.of(ErrorCode.IDEMPOTENCY_KEY_REUSED);
            }
            log.info("같은 멱등키의 재요청이다. 앞 결제의 상태를 돌려준다. payment={}", payment.getId());
            PurchaseClaimService.Claim claim = new PurchaseClaimService.Claim(
                    payment.getId(), payment.getProviderOrderId(),
                    payment.getTotalAmount() - payment.getPointsUsed(), priceOfferId);
            Long orderId = orderRepository.findByPaymentId(payment.getId()).map(Order::getId).orElse(null);
            return snapshot(claim, orderId,
                    payment.getDeliveryMethod() != null ? payment.getDeliveryMethod() : deliveryMethod);
        });
    }

    private Long offerListingId(Long priceOfferId) {
        return jdbcClient.sql("SELECT listing_id FROM price_offer WHERE id = :id")
                .param("id", priceOfferId).query(Long.class).optional().orElse(null);
    }

    // ---- 확정 -----------------------------------------------------------

    /**
     * 선점이 커밋된 뒤의 공통 절차.
     *
     * <p>포인트로 총액을 다 낸 경우에는 <b>제공자 호출 자체가 없다</b>(§4 부수 효과 1). 0원을
     * 승인해 달라고 카드사에 물을 이유가 없고, 물으면 거절이 정상 응답으로 돌아온다.
     */
    private PurchaseResponse confirmAndBuild(
            PurchaseClaimService.Claim claim, Long buyerId, String paymentKey, String billingKey,
            String deliveryMethod, Instant now) {

        if (claim.isFullyPaidByPoints()) {
            return snapshot(claim, payWithPoints(claim, now), deliveryMethod);
        }

        // 이건 클라이언트 멱등키가 아니라 서버가 채번한 제공자 호출용 키다. 둘은 다른 값이다.
        String providerIdempotencyKey = finalizer.commitIdempotencyMarker(claim.paymentId());
        if (providerIdempotencyKey == null) {
            // 선점 뒤 너무 오래 멈춰 정리됐다(청구 없음, PURCHASE_ABANDONED 알림이 이미 나갔다). 카드를 부르지 않는다.
            throw PurchaseErrors.listingNotAvailable();
        }

        CardPaymentGateway.CardApproval approval;
        try {
            // ---- 외부 호출 구간. 트랜잭션 밖이며 정확히 1회다 ----
            approval = billingKey != null
                    ? cardPaymentGateway.approve(
                            providerIdempotencyKey, claim.providerOrderId(), billingKey,
                            // 빌링키를 발급할 때 쓴 값과 같아야 토스가 승인한다.
                            CustomerKeys.of(buyerId), claim.chargeAmount())
                    : cardPaymentGateway.confirm(
                            providerIdempotencyKey, paymentKey, claim.providerOrderId(),
                            claim.chargeAmount());
        } catch (UnsupportedOperationException e) {
            // 접점 미구현은 제공자 결과가 아니라 우리 쪽 결함이다. UNDER_REVIEW로 적으면
            // 관리자가 확인할 수 없는 건이 큐에 쌓이고, 미구현이라는 사실은 로그에만 남는다.
            throw e;
        } catch (RuntimeException e) {
            // 그 밖의 예외는 "실패"가 아니라 "모른다"다(§4.3 분류표의 기본값).
            log.warn("결제 확정 호출이 응답을 남기지 않았다. 관리자 대사로 넘긴다. payment={}",
                    claim.paymentId(), e);
            finalizer.markUnderReview(claim.paymentId(), now);
            return snapshot(claim, null, deliveryMethod);
        }

        ProviderOutcome outcome = approval.outcome();
        if (outcome == ProviderOutcome.SUCCEEDED) {
            Long orderId = finalizeOrRecover(claim, approval.providerPaymentKey(), now);
            return snapshot(claim, orderId, deliveryMethod);
        }
        if (outcome == ProviderOutcome.FAILED) {
            // 명확한 거절만 여기 온다. 매물을 풀고 422로 끝낸다.
            rematchAfter(finalizer.finalizeFailure(claim.paymentId()));
            throw PurchaseErrors.paymentDeclined();
        }
        finalizer.markUnderReview(claim.paymentId(), now);
        return snapshot(claim, null, deliveryMethod);
    }

    /**
     * 다시 판매 중이 된 매물의 다음 후보를 찾는다(SEQ-05). 실패 확정이 커밋된 <b>뒤에</b> 부른다 — 그 안에서는
     * 매물이 아직 {@code PAYMENT_PENDING}이라 후보가 없다. 자동구매 거절({@code PaymentOrchestrator})과 같은
     * 경로이며, 빠지면 그 매물을 기다리던 자동구매가 복구 스캔 주기만큼 늦게 잡혔다.
     */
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
     * 포인트만으로 낸 결제의 확정.
     *
     * <p>선점과 확정 사이에 다른 주문이 같은 포인트를 쓰면 여기서 잔액이 모자란다. 카드가 긁히지 않았으니
     * 보상할 것은 없지만, 그대로 두면 매물이 멈춘 결제 정리({@code releaseStalledHuman})가 올 때까지 아무에게도
     * 팔리지 않는다. 곧바로 풀고 예외는 그대로 돌려준다.
     */
    private Long payWithPoints(PurchaseClaimService.Claim claim, Instant now) {
        try {
            return finalizer.finalizeSuccess(claim.paymentId(), null, now, claim.priceOfferId());
        } catch (RuntimeException e) {
            finalizer.releaseStalledHumanPayment(claim.paymentId());
            throw e;
        }
    }

    /**
     * 승인이 성공한 뒤의 확정. <b>예외를 그대로 올리지 않는다.</b>
     *
     * <p>여기까지 왔다는 것은 카드가 이미 긁혔다는 뜻이다. 확정이 터지면 그 트랜잭션이
     * 통째로 롤백되면서 {@code payment}는 {@code REQUESTED}, 승인 키는 유실된 채 남는데,
     * 그 모양을 집는 복구 스캔이 없다 — {@code findUnissuedBefore}와
     * {@code findStalledHumanBefore}는 둘 다 멱등키가 {@code null}인 행만 본다. 그래서
     * 청구된 돈이 아무 흔적 없이 고착된다({@code AP-PAY-008} 위반).
     *
     * <p>자동구매는 {@code PaymentOrchestrator.apply}가 이미 같은 자리에서
     * {@link ApprovalCompensationService#recover}로 넘기고 있었다. 사람이 기다리는 경로만
     * 그 보호가 빠져 있던 것이라 같은 것을 쓴다 — 주문 완성을 세 번 다시 시도하고,
     * 끝내 안 되면 보상 환불로 상쇄한다(SEQ-08).
     *
     * @return 완성된 주문 id. 보상으로 넘어갔으면 {@code null}
     */
    private Long finalizeOrRecover(
            PurchaseClaimService.Claim claim, String providerPaymentKey, Instant now) {

        try {
            return finalizer.finalizeSuccess(
                    claim.paymentId(), providerPaymentKey, now, claim.priceOfferId());
        } catch (UnsupportedOperationException e) {
            // 접점 미구현은 재시도로 풀리지 않는다. 시끄럽게 실패해야 한다.
            throw e;
        } catch (RuntimeException e) {
            log.warn("승인 후 확정에 실패했다. 복구로 넘긴다. payment={}", claim.paymentId(), e);
            compensationService.recover(
                    claim.paymentId(), providerPaymentKey, now, claim.priceOfferId());
            return orderRepository.findByPaymentId(claim.paymentId()).map(Order::getId).orElse(null);
        }
    }

    /**
     * 등록 카드 경로의 빌링키. 결제수단을 지목하지 않았으면 {@code null}이고 위젯 경로가 된다.
     *
     * <p><b>선점보다도 앞에서 부른다.</b> 소유·상태는 로컬 읽기뿐이라 뒤로 미룰 이유가 없고,
     * 검증 실패가 멱등키 마커 뒤로 가면 아무도 처리할 수 없는 건이 대사 큐에 쌓인다. 여기서
     * 막으면 결제 행도, 매물 선점도 생기지 않는다.
     *
     * <p>판정은 자동구매와 같은 {@link PaymentMethodReader#requireUsable}이 한다 —
     * 없으면 404, 남의 것이면 403(존재를 은닉하지 않는다), 쓸 수 없으면 409다. 빌링키도 그
     * 호출이 읽은 값을 그대로 쓴다. 다시 읽으면 그 사이 행이 사라졌을 때 500이 난다.
     */
    private String resolveBillingKey(Long paymentMethodId) {
        return paymentMethodId == null ? null : paymentMethodReader.requireUsable(paymentMethodId);
    }

    /** 결과 트랜잭션이 커밋된 <b>뒤에</b> 읽어서 만든다. 응답과 DB가 어긋나지 않게 하려는 것이다. */
    private PurchaseResponse snapshot(
            PurchaseClaimService.Claim claim, Long orderId, String deliveryMethod) {

        Payment payment = paymentRepository.findById(claim.paymentId()).orElseThrow();
        Optional<Order> order = orderId == null
                ? Optional.empty()
                : orderRepository.findById(orderId);

        return new PurchaseResponse(
                order.map(Order::getId).orElse(null),
                order.map(o -> o.getStatus().name()).orElse(null),
                payment.getId(),
                paymentState(payment),
                claim.priceOfferId(),
                payment.getListingId(),
                payment.getUnitPrice(),
                payment.getQuantity(),
                payment.getShippingFee(),
                payment.getTotalAmount(),
                payment.getPointsUsed(),
                deliveryMethod,
                order.isPresent() ? autoConfirmAt(payment.getListingId()) : null,
                order.map(Order::getVersion).orElse(null));
    }

    /**
     * 응답이 쓰는 결제 상태 어휘. 내부 {@code payment.status}를 그대로 노출하지 않는다.
     *
     * <p>{@code UNKNOWN}과 {@code REVIEW_REQUIRED}를 사용자에게 구분해 보여줄 실익이 없고,
     * "미확정"이라는 말은 사용자가 무엇을 해야 할지 알려 주지 않는다.
     */
    private static String paymentState(Payment payment) {
        return switch (payment.getStatus()) {
            case SUCCEEDED -> "PAID";
            case FAILED -> "FAILED";
            case CANCELLED -> "CANCELLED";
            case UNKNOWN, REVIEW_REQUIRED -> "UNDER_REVIEW";
            case REQUESTED -> "AWAITING_RESULT";
        };
    }

    /** 공연 회차 시작 + 24시간. 매물은 회차를 통해서만 공연에 이어져 있다(ERD §3.7). */
    private java.time.OffsetDateTime autoConfirmAt(Long listingId) {
        return jdbcClient.sql("""
                        SELECT s.starts_at FROM listing l
                        JOIN performance_session s ON s.id = l.session_id
                        WHERE l.id = :id
                        """)
                .param("id", listingId)
                .query((rs, n) -> Utc.fromDb(rs, "starts_at"))
                .optional()
                .map(startsAt -> Kst.at(startsAt.plus(AUTO_CONFIRM_AFTER_SESSION_START)))
                .orElse(null);
    }

    /**
     * 잠그기 전에 한 번 본다 — 이미 팔린 매물에 몰린 요청을 잠금 줄에 세우지 않으려는 것이다.
     *
     * <p>인기 매물이 팔리는 순간 구매 요청 수천 건이 같은 매물 행의 {@code FOR UPDATE}에 줄을 선다.
     * 선점 트랜잭션은 짧지만 한 건씩 지나가므로, 그동안 요청마다 커넥션을 하나씩 쥐고 기다려 풀이
     * 바닥나고 홈·검색까지 같이 멈춘다. 첫 판매가 커밋된 뒤의 요청은 여기서 잠금 없이 409로 끝난다.
     *
     * <p><b>트랜잭션 밖이어야 한다.</b> 선점 트랜잭션 안에서 잠금 전에 일반 SELECT를 하면
     * REPEATABLE READ 스냅숏이 그 시점에 고정돼, 잠금을 얻은 뒤의 상태 재확인이 낡은 값을 읽는다.
     * 이 확인은 빠른 거절일 뿐이고 판정은 여전히 {@link PurchaseClaimService}가 잠근 뒤에 한다.
     *
     * <p>오류 순서(404 → 본인 매물 409 → 상태 409)를 바꾸지 않으려고, 없는 매물과 본인 매물은
     * 여기서 판정하지 않고 선점 쪽에 넘긴다.
     */
    private void rejectIfAlreadyTaken(Long listingId, Long buyerId) {
        jdbcClient.sql("SELECT seller_id, status FROM listing WHERE id = :id AND deleted_at IS NULL")
                .param("id", listingId)
                .query((rs, n) -> new String[] {rs.getString("seller_id"), rs.getString("status")})
                .optional()
                .ifPresent(row -> {
                    boolean own = String.valueOf(buyerId).equals(row[0]);
                    if (!own && !"AVAILABLE".equals(row[1])) {
                        throw PurchaseErrors.listingNotAvailable();
                    }
                });
    }
}
