package com.getit.offer;

import com.getit.common.error.ApiException;
import com.getit.common.error.ClientRequestMessages;
import com.getit.common.error.ErrorCode;
import com.getit.common.error.FieldErrorItem;
import com.getit.contract.ListingStateService;
import com.getit.contract.PriceOfferService;
import com.getit.listing.ListingContextReader;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * 가격제안. 정본은 offer-chat-api.md §4와 OFFER-OFFER-001~013·OFFER-RESV-001~007이다.
 *
 * <p>{@code price_offer}의 쓰기 소유자다. {@code listing}은 행 잠금과 읽기만 하고 상태 쓰기는
 * {@link ListingStateService}(BE-2)에 위임한다 — {@code listing.status}를 쓰는 곳이 두 곳이면 전이 규칙이
 * 두 벌이 된다. 제안은 {@code listing.price}를 바꾸지 않고 수락은 매칭을 돌리지 않는다(OFFER-OFFER-001).
 *
 * <p>{@link PriceOfferService}(BE-2 접점)는 {@link PriceOfferContract}가 이 클래스의 {@link #requirePayable}·
 * {@link #markPaid}로 위임한다. 접점 빈을 따로 둔 이유는 테스트다 — BE-2 테스트가 접점을 모의해도 이 서비스와
 * 컨트롤러가 그 모의 빈으로 바뀌지 않아야 한다.
 */
@Service
public class OfferService {
    static final Duration RESERVATION = Duration.ofMinutes(10);
    static final int MAX_OFFERS_PER_LISTING = 3;
    /** 구매자의 제안 목록 화면. 수락·거절 알림을 누르면 여기로 온다(App.tsx의 /my/offers 리다이렉트 대상). */
    private static final String BUYER_OFFERS_PATH = "/my/purchases?tab=offers";
    private static final Set<String> ROLES = Set.of("BUYER", "SELLER");
    private static final Set<String> LIST_KEYS = Set.of("role", "listingId", "status", "cursor", "limit");

    private final OfferRepository offers;
    private final ListingStateService states;
    private final OfferEventPublisher events;
    private final OfferCursorCodec cursors;
    private final com.getit.contract.NotificationService notifications;
    private final OfferExpiryService expiry;

    OfferService(OfferRepository offers, ListingStateService states, OfferEventPublisher events, OfferCursorCodec cursors,
            com.getit.contract.NotificationService notifications, OfferExpiryService expiry) {
        this.offers = offers;
        this.states = states;
        this.events = events;
        this.cursors = cursors;
        this.notifications = notifications;
        this.expiry = expiry;
    }

    // ---- POST /api/price-offers ------------------------------------------------------------

    @Transactional
    public OfferResponses.Offer create(long buyerId, JsonNode body, Instant now) {
        CreateRequest request = CreateRequest.parse(body);
        // 같은 매물의 3회 한도·동시 PENDING 검사를 직렬화하기 위해 잠근다. 매물 자체는 바꾸지 않는다.
        OfferRepository.Listing listing = offers.lockListing(request.listingId()).orElseThrow(OfferErrors::listingNotFound);
        if (listing.sellerId() == buyerId || !"NORMAL".equals(listing.type()) || !listing.negotiable()) {
            throw OfferErrors.conflict("OFFER_NOT_ALLOWED");
        }
        if (!"AVAILABLE".equals(listing.status()) || listing.deleted()) {
            throw OfferErrors.conflict("LISTING_NOT_AVAILABLE");
        }
        if (offers.count(listing.id(), buyerId) >= MAX_OFFERS_PER_LISTING) {
            throw OfferErrors.conflict("OFFER_LIMIT_EXCEEDED");
        }
        if (offers.hasPending(listing.id(), buyerId)) {
            throw OfferErrors.conflict("OFFER_ALREADY_PENDING");
        }
        validatePrice(request.offeredPrice(), listing);
        long id = offers.create(listing.id(), buyerId, request.offeredPrice(), now);
        OfferRepository.Row row = offers.find(id).orElseThrow();
        events.afterCommit(row.listingId(), row.id(), "CREATED", row.price(), OfferStatus.PENDING, null, now);
        notifyReceived(listing.sellerId(), row);
        return row.response();
    }

    /** §4.2 — 세 조건을 모두 검사해 위반 코드를 전부 싣는다. 탈락한 요청은 행을 만들지 않으므로 한도를 소모하지 않는다. */
    private static void validatePrice(int offeredPrice, OfferRepository.Listing listing) {
        List<FieldErrorItem> errors = new ArrayList<>();
        if (offeredPrice < ListingContextReader.minOfferedPrice(listing.faceValue())) {
            errors.add(new FieldErrorItem("offeredPrice", "OFFER_BELOW_MINIMUM", "정가의 10% 이상이어야 합니다."));
        }
        if (offeredPrice >= listing.price()) {
            errors.add(new FieldErrorItem("offeredPrice", "OFFER_NOT_BELOW_PUBLIC_PRICE", "현재 판매가보다 낮아야 합니다."));
        }
        if (offeredPrice % 1000 != 0) {
            errors.add(new FieldErrorItem("offeredPrice", "OFFER_NOT_MULTIPLE_OF_1000", "1,000원 단위로 입력해 주세요."));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    // ---- GET /api/price-offers -------------------------------------------------------------

    @Transactional(readOnly = true)
    public OfferResponses.Page list(long userId, Map<String, String> params) {
        if (params.keySet().stream().anyMatch(k -> !LIST_KEYS.contains(k))) {
            throw OfferErrors.malformed();
        }
        String role = params.get("role");
        if (role == null) {
            throw OfferErrors.malformed();
        }
        if (!ROLES.contains(role)) {
            throw OfferErrors.invalid("role", "BUYER 또는 SELLER여야 합니다.");
        }
        Long listingId = null;
        if (params.get("listingId") != null) {
            listingId = positiveLong(params.get("listingId"), "listingId");
            OfferRepository.Listing listing = offers.listing(listingId).orElseThrow(OfferErrors::listingNotFound);
            if ("SELLER".equals(role) && listing.sellerId() != userId) {
                throw OfferErrors.listingForbidden();
            }
        }
        List<String> statuses = params.get("status") == null ? List.of()
                : Arrays.stream(params.get("status").split(",", -1)).distinct().toList();
        for (String status : statuses) {
            if (Arrays.stream(OfferStatus.values()).noneMatch(s -> s.name().equals(status))) {
                throw OfferErrors.invalid("status", "정의되지 않은 상태입니다.");
            }
        }
        int limit = limit(params.get("limit"));
        String scope = "list:" + userId + ":" + role + ":" + listingId + ":" + String.join(",", statuses);
        List<OfferRepository.Row> rows = offers.list(userId, role, listingId, statuses, cursors.decode(params.get("cursor"), scope), limit + 1);
        boolean hasNext = rows.size() > limit;
        List<OfferRepository.Row> visible = rows.subList(0, Math.min(rows.size(), limit));
        String next = null;
        if (hasNext) {
            OfferRepository.Row last = visible.getLast();
            next = cursors.encode(scope, new OfferCursorCodec.Position(last.price(), last.createdAt(), last.id()));
        }
        return new OfferResponses.Page(visible.stream().map(OfferRepository.Row::response).toList(), next, hasNext);
    }

    // ---- accept / reject / withdraw --------------------------------------------------------

    /**
     * 수락. 나머지 {@code PENDING}을 같은 트랜잭션에서 모두 거절한다(OFFER-OFFER-009).
     *
     * <p><b>{@code READ_COMMITTED}인 이유가 있다.</b> 매물 잠금을 기다리는 동안 커밋된 제안도 거절해야 하는데, 기본
     * 격리 수준에서는 첫 조회의 스냅숏에 없어 보이지 않는다. 그 제안은 팔린 매물에 {@code PENDING}으로 남는다. 제안을
     * 잠금 읽기로 다시 읽는 방법은 쓰지 않았다 — 옆 매물의 제안 구간까지 갭 잠금이 걸려 서로 교착할 수 있다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OfferResponses.Accepted accept(long sellerId, long priceOfferId, JsonNode body, Instant now) {
        int version = AcceptRequest.parse(body);
        OfferRepository.Listing listing = offers.lockListingForOffer(priceOfferId).orElseThrow(OfferErrors::notFound);
        OfferRepository.Row row = offers.find(priceOfferId).orElseThrow(OfferErrors::notFound);
        if (listing.sellerId() != sellerId) {
            throw OfferErrors.forbidden();
        }
        if (row.status() != OfferStatus.PENDING) {
            throw OfferErrors.notTransitionable();
        }
        if (!"AVAILABLE".equals(listing.status()) || listing.deleted()) {
            throw OfferErrors.conflict("LISTING_NOT_AVAILABLE");
        }
        if (listing.version() != version) {
            throw ApiException.of(ErrorCode.VERSION_CONFLICT);
        }
        if (!stillFits(row.price(), listing)) {
            // 매물 수정이 제안을 거절했어야 한다(OFFER-OFFER-015). 그 경로를 놓친 수정이 있어도
            // 공개가 이상의 제안가나 제안을 끈 매물의 예약은 만들지 않는다.
            throw OfferErrors.conflict("OFFER_NOT_ALLOWED");
        }
        expiry.expireLeftovers(listing.id(), now);
        Instant expires = now.plus(RESERVATION);
        if (offers.transition(priceOfferId, OfferStatus.PENDING, OfferStatus.ACCEPTED, expires, now) == 0) {
            throw OfferErrors.notTransitionable();
        }
        // 매물 전이는 거래 영역 소유다. 같은 트랜잭션·같은 행 잠금 안에서 실행된다(OFFER-RESV-001·005).
        states.reserveForOffer(listing.id(), row.buyerId(), expires, version);
        List<Long> rejected = new ArrayList<>();
        for (OfferRepository.Row other : offers.byStatus(listing.id(), OfferStatus.PENDING)) {
            if (offers.transition(other.id(), OfferStatus.PENDING, OfferStatus.REJECTED, null, now) == 1) {
                rejected.add(other.id());
                events.afterCommit(listing.id(), other.id(), "REJECTED", other.price(), OfferStatus.REJECTED, null, now);
                notifyRejected(other.buyerId(), other.id());
            }
        }
        events.afterCommit(listing.id(), priceOfferId, "ACCEPTED", row.price(), OfferStatus.ACCEPTED, expires, now);
        notifyAccepted(row);
        OfferRepository.Listing reserved = offers.listing(listing.id()).orElseThrow();
        return new OfferResponses.Accepted(priceOfferId, listing.id(), row.buyerId(), row.price(), OfferStatus.ACCEPTED,
                OfferResponses.seoul(expires), reserved.status(), OfferResponses.seoul(reserved.reservedUntil()),
                rejected, reserved.version(), OfferResponses.seoul(now));
    }

    @Transactional
    public OfferResponses.Rejected reject(long sellerId, long priceOfferId, Instant now) {
        OfferRepository.Listing listing = offers.lockListingForOffer(priceOfferId).orElseThrow(OfferErrors::notFound);
        OfferRepository.Row row = offers.find(priceOfferId).orElseThrow(OfferErrors::notFound);
        if (listing.sellerId() != sellerId) {
            throw OfferErrors.forbidden();
        }
        if (offers.transition(priceOfferId, OfferStatus.PENDING, OfferStatus.REJECTED, null, now) == 0) {
            throw OfferErrors.notTransitionable();
        }
        events.afterCommit(listing.id(), priceOfferId, "REJECTED", row.price(), OfferStatus.REJECTED, null, now);
        notifyRejected(row.buyerId(), priceOfferId);
        return new OfferResponses.Rejected(priceOfferId, listing.id(), row.buyerId(), row.price(), OfferStatus.REJECTED,
                null, OfferResponses.seoul(now));
    }

    /** 철회는 예약을 풀지 않는다 — {@code ACCEPTED}는 여기서 409이고 예약을 푸는 경로는 만료 하나다(OFFER-RESV-003). */
    @Transactional
    public OfferResponses.Withdrawn withdraw(long buyerId, long priceOfferId, Instant now) {
        OfferRepository.Listing listing = offers.lockListingForOffer(priceOfferId).orElseThrow(OfferErrors::notFound);
        OfferRepository.Row row = offers.find(priceOfferId).orElseThrow(OfferErrors::notFound);
        if (row.buyerId() != buyerId) {
            throw OfferErrors.forbidden();
        }
        if (offers.transition(priceOfferId, OfferStatus.PENDING, OfferStatus.WITHDRAWN, null, now) == 0) {
            throw OfferErrors.notTransitionable();
        }
        events.afterCommit(listing.id(), priceOfferId, "WITHDRAWN", row.price(), OfferStatus.WITHDRAWN, null, now);
        int remaining = ListingContextReader.remainingOffers(offers.count(listing.id(), buyerId));
        return new OfferResponses.Withdrawn(priceOfferId, listing.id(), row.price(), OfferStatus.WITHDRAWN, null,
                remaining, OfferResponses.seoul(now));
    }

    /**
     * OFFER-OFFER-015 — 판매 조건이 바뀐 매물에서 지금 조건으로 받을 수 없게 된 {@code PENDING}을 거절한다.
     *
     * <p>남겨 두면 판매자가 공개가 이상의 제안을 수락해 구매자가 공개가보다 비싸게 사거나, 제안을 끈 매물이
     * 제안으로 예약된다. 구매자도 한 매물에 {@code PENDING} 하나뿐이라(OFFER-OFFER-007) 직접 철회하기
     * 전까지 새 제안을 못 낸다. 아직 맞는 제안은 그대로 둔다 — 설명만 고친 것으로 제안을 잃지 않게 한다.
     */
    @Transactional
    public void rejectPendingThatNoLongerFit(long listingId, Instant now) {
        OfferRepository.Listing listing = offers.listing(listingId).orElse(null);
        if (listing == null) {
            return;
        }
        for (OfferRepository.Row row : offers.byStatus(listingId, OfferStatus.PENDING)) {
            if (stillFits(row.price(), listing)) {
                continue;
            }
            if (offers.transition(row.id(), OfferStatus.PENDING, OfferStatus.REJECTED, null, now) == 1) {
                events.afterCommit(listingId, row.id(), "REJECTED", row.price(), OfferStatus.REJECTED, null, now);
                notifyRejected(row.buyerId(), row.id());
            }
        }
    }

    /** 생성 때와 같은 조건(OFFER-OFFER-003·004)을 지금 매물로 다시 본다. 1,000원 단위는 제안가 자체의 성질이라 빼도 된다. */
    private static boolean stillFits(int offeredPrice, OfferRepository.Listing listing) {
        return "NORMAL".equals(listing.type())
                && listing.negotiable()
                && offeredPrice < listing.price()
                && offeredPrice >= ListingContextReader.minOfferedPrice(listing.faceValue());
    }

    /** OFFER-OFFER-013 — 발행자의 트랜잭션에 합류해 같은 트랜잭션에서 거절한다. */
    @Transactional
    public void rejectPendingForListing(long listingId, Instant now) {
        for (OfferRepository.Row row : offers.byStatus(listingId, OfferStatus.PENDING)) {
            if (offers.transition(row.id(), OfferStatus.PENDING, OfferStatus.REJECTED, null, now) == 1) {
                events.afterCommit(listingId, row.id(), "REJECTED", row.price(), OfferStatus.REJECTED, null, now);
                notifyRejected(row.buyerId(), row.id());
            }
        }
    }

    // ---- 알림(OFFER-OFFER-014) ----------------------------------------------------------------

    /**
     * 제안이 도착했음을 판매자에게 알린다.
     *
     * <p><b>호출자의 트랜잭션 안에서 부른다</b>({@code AP-NOTIFY-001}). 롤백된 제안은 알림도
     * 남기지 않는다. 문자로는 보내지 않는다 — 인기 매물이면 제안이 몰려 소란이 된다.
     *
     * <p>본문에 공연 제목을 넣지 않는다. {@link OfferRepository.Row}에도
     * {@link OfferRepository.Listing}에도 없어 조인이 하나 더 필요한데, 이 호출은 트랜잭션
     * 안이라 무거운 조회를 넣지 않는다.
     */
    private void notifyReceived(long sellerId, OfferRepository.Row row) {
        notifications.notifyPush(sellerId, "OFFER_RECEIVED", row.id(),
                "새 가격제안이 도착했습니다",
                money(row.price()) + "원 제안이 들어왔습니다. 수락하거나 거절해 주세요.",
                // 역할 없이 열면 화면은 구매자 관점이라 받은 제안이 보이지 않는다.
                "/tickets/" + row.listingId() + "/offers?role=SELLER");
    }

    /**
     * 수락을 구매자에게 알린다.
     *
     * <p><b>시한을 본문에 적는다.</b> 수락은 매물을 그 구매자 전용으로 예약하고, 그 안에
     * 결제하지 않으면 제안이 만료되며 매물이 풀린다({@code OFFER-RESV-001}·{@code -003}).
     * 시한을 모르면 알림을 받고도 놓친다. 분 수는 {@link #RESERVATION}에서 꺼내 쓴다 —
     * 문구에 숫자를 박아 두면 상수가 바뀔 때 한쪽만 바뀐다.
     */
    private void notifyAccepted(OfferRepository.Row row) {
        notifications.notifyPush(row.buyerId(), "OFFER_ACCEPTED", row.id(),
                "가격제안이 수락되었습니다",
                money(row.price()) + "원에 수락되었습니다. " + RESERVATION.toMinutes()
                        + "분 안에 결제하지 않으면 제안이 만료됩니다.",
                BUYER_OFFERS_PATH);
    }

    /**
     * 거절을 구매자에게 알린다.
     *
     * <p>판매자가 직접 거절한 경우뿐 아니라 <b>다른 제안이 수락되어 함께 거절된 경우</b>
     * ({@code OFFER-OFFER-009})와 <b>매물이 {@code AVAILABLE}을 벗어나며 정리된 경우</b>
     * ({@code OFFER-OFFER-013})에도 부른다. 빼면 내 제안이 조용히 죽는 경우가 남는다.
     */
    private void notifyRejected(long buyerId, long priceOfferId) {
        notifications.notifyPush(buyerId, "OFFER_REJECTED", priceOfferId,
                "가격제안이 거절되었습니다",
                "다른 가격으로 다시 제안할 수 있습니다.",
                BUYER_OFFERS_PATH);
    }

    private static String money(int amount) {
        return String.format(Locale.ROOT, "%,d", amount);
    }

    // ---- PriceOfferService (BE-2 접점) --------------------------------------------------------

    /**
     * 호출자(제안가 결제)의 트랜잭션 안이다. <b>매물 행을 먼저 잠근 뒤</b> 제안도
     * 잠금 읽기로 조회한다(OFFER-RESV-005). 일반 읽기는 MySQL REPEATABLE READ 스냅샷의
     * 낡은 {@code ACCEPTED}를 볼 수 있으므로 만료가 이긴 경우에도 조건부 매물 전이까지 통과할 수 있다.
     * 호출자가 이어서 잡는 매물 잠금은 같은 트랜잭션의 같은 행이라 다시 기다리지 않는다.
     */
    public PriceOfferService.PayableOffer requirePayable(Long priceOfferId, Long buyerId) {
        offers.lockListingForOffer(priceOfferId).orElseThrow(OfferErrors::notFound);
        OfferRepository.PayableRow row = offers.lockPayable(priceOfferId).orElseThrow(OfferErrors::notFound);
        if (row.buyerId() != buyerId) {
            throw OfferErrors.payerForbidden();
        }
        if (row.status() != OfferStatus.ACCEPTED) {
            throw OfferErrors.notPayable();
        }
        if (row.expiresAt() == null || !row.expiresAt().isAfter(Instant.now())) {
            throw OfferErrors.reservationExpired();
        }
        return new PriceOfferService.PayableOffer(row.id(), row.listingId(), row.buyerId(), row.price());
    }

    /** 수락은 매물을 예약하므로 한 매물에 {@code ACCEPTED}는 하나뿐이다. 남의 제안·다른 단가는 거른다. */
    public Optional<Long> findAccepted(Long listingId, Long buyerId, int unitPrice) {
        return offers.byStatus(listingId, OfferStatus.ACCEPTED).stream()
                .filter(row -> row.buyerId() == buyerId && row.price() == unitPrice)
                .map(OfferRepository.Row::id)
                .findFirst();
    }

    /** 호출자의 주문 생성 트랜잭션 안이다. 대사로 늦게 확정된 결제도 여기 오므로 {@code expires_at}은 보지 않는다(OFFER-RESV-007). */
    public void markPaid(Long priceOfferId) {
        Instant now = Instant.now();
        OfferRepository.Row row = offers.find(priceOfferId).orElseThrow(OfferErrors::notFound);
        if (offers.transition(priceOfferId, OfferStatus.ACCEPTED, OfferStatus.PAID, row.expiresAt(), now) == 0) {
            throw OfferErrors.notTransitionable();
        }
        events.afterCommit(row.listingId(), priceOfferId, "PAID", row.price(), OfferStatus.PAID, null, now);
    }

    // ---- 요청 해석 -----------------------------------------------------------------------------

    /** 스키마 밖 필드(최저 제안가 등)는 400, 값 오류는 422다. Coercion 없이 타입을 본다. */
    record CreateRequest(long listingId, int offeredPrice) {
        static CreateRequest parse(JsonNode body) {
            requireObjectWithOnly(body, Set.of("listingId", "offeredPrice"));
            JsonNode listingId = body.path("listingId");
            JsonNode price = body.path("offeredPrice");
            if (listingId.isMissingNode() || listingId.isNull()) {
                throw OfferErrors.invalid("listingId", "매물을 지정해 주세요.");
            }
            if (!listingId.isIntegralNumber() || !listingId.canConvertToLong() || listingId.asLong() < 1) {
                throw OfferErrors.invalid("listingId", "매물 식별자가 올바르지 않습니다.");
            }
            if (price.isMissingNode() || price.isNull()) {
                throw OfferErrors.invalid("offeredPrice", "제안 금액을 입력해 주세요.");
            }
            if (!price.isIntegralNumber() || !price.canConvertToInt() || price.asInt() < 1) {
                throw OfferErrors.invalid("offeredPrice", "제안 금액이 올바르지 않습니다.");
            }
            return new CreateRequest(listingId.asLong(), price.asInt());
        }
    }

    /** {@code listingVersion} 누락은 400(§4 accept 오류표), 0 이상 정수가 아니면 422다. */
    static final class AcceptRequest {
        private AcceptRequest() { }

        static int parse(JsonNode body) {
            requireObjectWithOnly(body, Set.of("listingVersion"));
            JsonNode version = body.path("listingVersion");
            if (version.isMissingNode()) {
                throw OfferErrors.malformed();
            }
            if (!version.isIntegralNumber() || !version.canConvertToInt() || version.asInt() < 0) {
                throw OfferErrors.invalid("listingVersion", ClientRequestMessages.ACTION_RELOAD);
            }
            return version.asInt();
        }
    }

    private static void requireObjectWithOnly(JsonNode body, Set<String> keys) {
        if (body == null || !body.isObject() || body.properties().stream().anyMatch(e -> !keys.contains(e.getKey()))) {
            throw OfferErrors.malformed();
        }
    }

    private static long positiveLong(String raw, String field) {
        try {
            long value = Long.parseLong(raw);
            if (value < 1) {
                throw OfferErrors.invalid(field, ClientRequestMessages.LIST_RELOAD);
            }
            return value;
        } catch (NumberFormatException e) {
            throw OfferErrors.invalid(field, ClientRequestMessages.LIST_RELOAD);
        }
    }

    private static int limit(String raw) {
        if (raw == null) {
            return 20;
        }
        try {
            int value = Integer.parseInt(raw);
            if (value < 1 || value > 100) {
                throw OfferErrors.invalid("limit", ClientRequestMessages.LIST_RELOAD);
            }
            return value;
        } catch (NumberFormatException e) {
            throw OfferErrors.invalid("limit", ClientRequestMessages.LIST_RELOAD);
        }
    }
}
