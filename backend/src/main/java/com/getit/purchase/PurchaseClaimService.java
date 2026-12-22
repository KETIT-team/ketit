package com.getit.purchase;

import com.getit.agent.AgentErrors;
import com.getit.common.time.Utc;
import com.getit.matching.DutchPricer;
import com.getit.matching.ListingRow;
import com.getit.matching.MatchRules;
import com.getit.matching.MatchingRepository;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;

import com.getit.contract.ListingUnavailableEvent;
import com.getit.contract.PointService;
import com.getit.contract.PriceOfferService;
import java.time.Instant;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사람이 사는 두 경로의 선점 트랜잭션. 정본은 docs/api/trade-api.md §4다.
 *
 * <p><b>매물 행 잠금이 먼저다</b>({@code ESCROW-BUY-003}). 수동구매·제안가 결제·예약 만료·자동
 * 매칭이 모두 같은 행에 {@code SELECT ... FOR UPDATE}를 걸고 지나가며, 먼저 잡은 쪽만 체결한다.
 * 진 쪽은 바뀐 상태를 보고 409로 끝낸다 — <b>제공자 호출은 0회다.</b>
 *
 * <p>이 트랜잭션 안에서 외부 호출을 하지 않는다. 카드 확정은 커밋 이후 정확히 한 번이다.
 *
 * <p>{@link com.getit.matching.MatchClaimService}와 나란한 클래스다. 자동구매는 조건이 맞는
 * 에이전트를 서버가 고르고, 여기서는 사람이 이미 고른 상태로 온다는 것만 다르다.
 */
@Service
public class PurchaseClaimService {

    /** 토스 orderId 제약: 6–64자, 영문·숫자·하이픈·밑줄(§4). */
    private static final java.util.regex.Pattern ORDER_ID =
            java.util.regex.Pattern.compile("[A-Za-z0-9_-]{6,64}");

    private final MatchingRepository matchingRepository;
    private final PaymentRepository paymentRepository;
    private final PriceOfferService priceOfferService;
    private final PointService pointService;
    private final JdbcClient jdbcClient;
    private final ApplicationEventPublisher events;

    public PurchaseClaimService(
            MatchingRepository matchingRepository,
            PaymentRepository paymentRepository,
            PriceOfferService priceOfferService,
            PointService pointService,
            JdbcClient jdbcClient,
            ApplicationEventPublisher events) {

        this.matchingRepository = matchingRepository;
        this.paymentRepository = paymentRepository;
        this.priceOfferService = priceOfferService;
        this.pointService = pointService;
        this.jdbcClient = jdbcClient;
        this.events = events;
    }

    /**
     * 수동구매 선점.
     *
     * <p>검증 순서에 뜻이 있다 — 매물 존재(404) → 판매자 본인(409) → 상태(409) → 거래방식(422)
     * → 가격(409) → 포인트(422). 상태 충돌을 값 검증보다 앞에 두는 이유는, 이미 팔린 매물에
     * "거래방식이 틀렸다"고 답하면 사용자가 고쳐서 다시 보내도 어차피 실패하기 때문이다.
     *
     * <p>{@code READ_COMMITTED}인 이유는 포인트다. 매물을 잠근 뒤의 첫 조회에서 스냅숏이 고정되면, 회원 행을
     * 기다리는 사이 커밋된 다른 결제의 포인트가 보이지 않는다({@link #requireUsablePoints}).
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Claim claimListing(Long listingId, Long buyerId, PurchaseInput input, Instant now) {
        ListingRow listing = matchingRepository.lockListing(listingId)
                .orElseThrow(PurchaseErrors::listingNotFound);

        if (listing.sellerId().equals(buyerId)) {
            throw PurchaseErrors.selfPurchaseForbidden();
        }
        requireStatus(listingId, "AVAILABLE");
        requireSessionNotStarted(listing);
        requireDeliveryOffered(listing, input.deliveryMethod());

        int unitPrice = DutchPricer.unitPriceOf(listing, now);
        if (input.expectedUnitPrice() == null || input.expectedUnitPrice() != unitPrice) {
            throw PurchaseErrors.priceChanged(unitPrice);
        }
        return claim(listing, buyerId, unitPrice, input, null, "AVAILABLE");
    }

    /**
     * 제안가 결제 선점.
     *
     * <p>단가는 {@code price_offer.offered_price}로 고정이라 가격 보호 필드가 없다. 대신 예약
     * 창과 예약 구매자를 확인한다({@code ESCROW-BUY-002}).
     *
     * <p>제안의 상태·소유·만료 판정은 {@link PriceOfferService}가 한다 — {@code price_offer}의
     * 소유자는 BE-3이고 여기서 그 규칙을 다시 쓰면 두 곳이 갈라진다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Claim claimPriceOffer(Long priceOfferId, Long buyerId, PurchaseInput input, Instant now) {
        PriceOfferService.PayableOffer offer = priceOfferService.requirePayable(priceOfferId, buyerId);
        ListingRow listing = matchingRepository.lockListing(offer.listingId())
                .orElseThrow(PurchaseErrors::listingNotFound);

        requireStatus(offer.listingId(), "RESERVED");
        requireReservedFor(offer.listingId(), buyerId, now);
        requireSessionNotStarted(listing);
        requireDeliveryOffered(listing, input.deliveryMethod());

        return claim(listing, buyerId, offer.unitPrice(), input, priceOfferId, "RESERVED");
    }

    // ---- 공통 -----------------------------------------------------------

    /**
     * 시작한 공연의 표는 팔지 않는다 — 자동구매 선점({@code MatchClaimService})과 같은 조건이다.
     *
     * <p>회차가 지난 매물을 숨기는 스케줄러({@code LIST-STATE-008})만 믿으면 두 틈이 남는다. 그 스케줄러는
     * {@code AVAILABLE}만 숨기므로 회차 직전에 수락된 제안의 {@code RESERVED} 매물은 예약 창(10분)이 끝날 때까지
     * 결제할 수 있고, {@code AVAILABLE}도 다음 주기까지는 살 수 있다. 그렇게 만든 주문은 자동확정 시한(시작
     * +24시간)이 이미 지나 있거나 코앞이라 구매자의 분쟁 기간이 사라진다. 매물 잠금을 쥔 채 보므로 판정과
     * 선점 사이에 틈이 없다.
     */
    private void requireSessionNotStarted(ListingRow listing) {
        if (matchingRepository.findPerformanceIdOfUpcomingSession(listing.sessionId()).isEmpty()) {
            throw PurchaseErrors.listingNotAvailable();
        }
    }

    private Claim claim(
            ListingRow listing,
            Long buyerId,
            int unitPrice,
            PurchaseInput input,
            Long priceOfferId,
            String fromStatus) {

        requireUsableAsOrderId(input.idempotencyKey());
        if (input.paymentMethodId() != null && !matchingRepository.lockUsablePaymentMethod(input.paymentMethodId())) {
            // 요청 앞에서 확인한 뒤 해지됐다. 카드를 회원보다 먼저 잠가 해지·자동구매 선점과 순서를 맞춘다.
            throw AgentErrors.paymentMethodInvalid();
        }

        int shippingFee = MatchRules.shippingFeeFor(input.deliveryMethod());
        int totalAmount = unitPrice * listing.quantity() + shippingFee;
        int pointsUsed = requireUsablePoints(buyerId, input.pointsUsed(), totalAmount);
        int chargeAmount = totalAmount - pointsUsed;

        // 카드 청구액이 0원이 아니면 위젯이 확정한 금액과 서버 계산이 같아야 한다.
        if (chargeAmount > 0 && (input.amount() == null || input.amount() != chargeAmount)) {
            throw PurchaseErrors.amountMismatch(chargeAmount);
        }
        // 청구액이 남으면 위젯 키와 등록 결제수단 중 정확히 하나여야 한다. 청구액이 0이면
        // 제공자 호출 자체가 없으므로 둘 다 없는 것이 정상이다.
        boolean hasPaymentKey = input.paymentKey() != null && !input.paymentKey().isBlank();
        boolean hasPaymentMethod = input.paymentMethodId() != null;
        if (chargeAmount > 0 && hasPaymentKey == hasPaymentMethod) {
            throw PurchaseErrors.paymentSourceInvalid();
        }

        if (matchingRepository.transitionListing(listing.id(), fromStatus, "PAYMENT_PENDING") == 0) {
            // 잠금을 쥐고 있으므로 정상 경로에서는 일어나지 않는다. 일어났다면 경쟁에 진 것이다.
            throw PurchaseErrors.listingNotAvailable();
        }
        if ("AVAILABLE".equals(fromStatus)) {
            // 수동구매가 매물을 AVAILABLE에서 빼냈다. 남은 가격제안은 같은 트랜잭션에서 거절된다(OFFER-OFFER-013).
            events.publishEvent(new ListingUnavailableEvent(listing.id()));
        }

        Payment payment = paymentRepository.saveAndFlush(Payment.forHuman(
                listing.id(),
                buyerId,
                // 등록 카드로 냈으면 어느 카드였는지 남긴다(TRACE-AP-PAY-010). 이 값이 있어야
                // 승인 중인 카드의 교체도 막힌다(AP-PAY-002).
                //
                // 포인트로 전액을 내면 카드를 긁지 않으므로 비운다. 청구하지도 않은 카드를
                // 적으면 TRACE-AP-PAY-010이 거짓을 말하고, 그 카드가 쓸데없이
                // countOpenOnPaymentMethod에 잡혀 다른 승인을 막는다.
                chargeAmount > 0 ? input.paymentMethodId() : null,
                unitPrice,
                listing.quantity(),
                shippingFee,
                input.deliveryMethod(),
                pointsUsed,
                // provider_order_id는 채번하지 않고 클라이언트 멱등키를 그대로 쓴다(§4).
                input.idempotencyKey(),
                input.idempotencyKey(),
                null));

        return new Claim(payment.getId(), payment.getProviderOrderId(), chargeAmount, priceOfferId);
    }

    /**
     * 멱등키가 토스 {@code orderId}로 쓸 수 있는 모양인지 확인한다(§4).
     *
     * <p>이 값이 곧 {@code provider_order_id}다. 프론트가 위젯의 {@code orderId}와 이 요청의
     * {@code Idempotency-Key}에 같은 UUID를 쓰기로 한 결정의 서버 쪽 방어선이다 — 여기서
     * 막지 않으면 승인 호출까지 갔다가 제공자가 거절하고, 그때는 이미 매물이
     * {@code PAYMENT_PENDING}으로 잡혀 있다.
     *
     * <p>{@code payment.provider_order_id} 컬럼이 VARCHAR(64)라는 것과도 같은 상한이다.
     * 멱등키 자체는 200자까지 허용되므로(§1.5) 이 경로에서만 좁힌다.
     */
    private static void requireUsableAsOrderId(String idempotencyKey) {
        if (idempotencyKey == null || !ORDER_ID.matcher(idempotencyKey).matches()) {
            throw PurchaseErrors.orderIdFormatInvalid();
        }
    }

    /** 상태는 잠금을 잡은 뒤 다시 읽는다. 잠금 전에 읽은 값은 이미 낡았을 수 있다. */
    private void requireStatus(Long listingId, String expected) {
        String status = jdbcClient.sql("SELECT status FROM listing WHERE id = :id")
                .param("id", listingId).query(String.class).single();
        if (!expected.equals(status)) {
            throw PurchaseErrors.listingNotAvailable();
        }
    }

    private void requireReservedFor(Long listingId, Long buyerId, Instant now) {
        Reservation reservation = jdbcClient.sql(
                        "SELECT reserved_buyer_id, reserved_until FROM listing WHERE id = :id")
                .param("id", listingId)
                .query((rs, n) -> new Reservation(
                        rs.getObject("reserved_buyer_id", Long.class),
                        Utc.fromDb(rs, "reserved_until")))
                .single();

        if (!buyerId.equals(reservation.buyerId())) {
            // 다른 사람의 예약이다. 예약자가 누구인지는 알려 주지 않는다.
            throw PurchaseErrors.listingNotAvailable();
        }
        if (reservation.until() == null || !reservation.until().isAfter(now)) {
            throw PurchaseErrors.reservationExpired();
        }
    }

    private static void requireDeliveryOffered(ListingRow listing, String deliveryMethod) {
        if (deliveryMethod == null || !listing.delivery().contains(deliveryMethod)) {
            throw PurchaseErrors.deliveryMethodNotAllowed();
        }
    }

    /**
     * {@code 0 <= pointsUsed <= min(totalAmount, 쓸 수 있는 포인트)}({@code ESCROW-PT-005}).
     *
     * <p>차감은 성공 확정 시점이라, 진행 중인 결제가 쓰기로 한 포인트가 잔액에 그대로 남아 있다. 그것을 빼지 않으면
     * 카드가 승인된 뒤에 포인트가 모자라 환불로 되돌리거나, 관리자가 성공으로 확정하지 못한다. 따로 적어 두는 대신
     * 결제 행에서 센다 — 결제가 끝나면 저절로 풀리고, 풀기를 빠뜨려 포인트가 묶이는 일이 없다.
     *
     * <p><b>회원 행을 먼저 잠근다.</b> 매물이 다르면 매물 잠금이 두 요청을 세우지 못하므로, 같은 회원의 포인트
     * 결제는 여기서 한 줄로 선다. 이 결제 행이 커밋된 뒤에야 다음 요청이 세므로 둘 다 통과하지 않는다.
     */
    private int requireUsablePoints(Long buyerId, Integer requested, int totalAmount) {
        int points = requested == null ? 0 : requested;
        if (points == 0) {
            return 0;
        }
        if (points < 0) {
            throw PurchaseErrors.pointsInsufficient(0);
        }
        pointService.lockBalance(buyerId);
        int balance = jdbcClient.sql("SELECT point_balance FROM `user` WHERE id = :id")
                .param("id", buyerId).query(Integer.class).single();
        int usable = Math.max(0, balance - paymentRepository.sumPointsOfUnsettled(buyerId));
        int max = Math.min(totalAmount, usable);
        if (points > max) {
            throw PurchaseErrors.pointsInsufficient(max);
        }
        return points;
    }

    /** 선점 결과. 커밋 이후 승인 확정에 필요한 것만 담는다. */
    public record Claim(Long paymentId, String providerOrderId, int chargeAmount, Long priceOfferId) {

        /** 포인트로 총액을 다 낸 경우. 토스 확정 호출 자체를 건너뛴다(§4 부수 효과 1). */
        public boolean isFullyPaidByPoints() {
            return chargeAmount == 0;
        }
    }

    private record Reservation(Long buyerId, Instant until) {
    }

    /**
     * 두 경로의 요청에서 선점이 보는 값만 추린 것.
     *
     * @param idempotencyKey 요청 헤더의 {@code Idempotency-Key}. <b>이 값이 곧 토스
     *                       {@code orderId}이자 {@code payment.provider_order_id}다</b>(§4)
     */
    public record PurchaseInput(
            String paymentKey,
            Long paymentMethodId,
            Integer amount,
            String deliveryMethod,
            Integer expectedUnitPrice,
            Integer pointsUsed,
            String idempotencyKey) {
    }
}
