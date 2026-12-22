package com.getit.listing;

import com.getit.contract.ListingTermsChangedEvent;
import org.springframework.context.ApplicationEventPublisher;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.error.FieldErrorItem;
import com.getit.common.security.AuthPrincipal;
import com.getit.common.security.CurrentUserProvider;
import com.getit.common.time.Kst;
import com.getit.listing.dto.CreateListingRequest;
import com.getit.listing.dto.DutchPayload;
import com.getit.listing.dto.ListingResponse;
import com.getit.listing.dto.UpdateListingRequest;
import com.getit.matching.MatchClaimService;
import com.getit.performance.Performance;
import com.getit.performance.PerformanceRepository;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 매물 등록·수정·상세 조회의 <b>트랜잭션 안</b> 절차. 정본은 docs/api/listing-api.md §3이다.
 *
 * <p>커밋 이후에 일어나야 하는 카드 승인은 여기 없다 — {@link ListingRegistrationService}가
 * 트랜잭션 밖에서 위임한다.
 *
 * <h2>매칭을 자기 트랜잭션 안에서 부른다</h2>
 * 등록·수정은 {@code ListingMatchingService.matchForListing}이 아니라
 * {@link MatchClaimService#claimBestAgent}를 직접 부른다. 그래야 이 트랜잭션이 매물 행 잠금을
 * 보유한 채 매칭까지 끝내고, 자동 매칭이 동시 수동 구매를 이긴다({@code AP-MATCH-008}).
 *
 * <h2>매칭 이후 엔터티를 다시 읽는다</h2>
 * 매칭은 {@code listing.status}·{@code version}을 JDBC로 바꾼다. 응답은 그 해소된 상태를 실어야
 * 하므로({@code §3} 부수 효과 4) {@link EntityManager#refresh}로 다시 읽는다. 안 하면
 * 체결됐는데도 {@code AVAILABLE}을 돌려준다.
 */
@Service
public class ListingService {

    private final ListingRepository listingRepository;
    private final ListingDutchRepository dutchRepository;
    private final PerformanceRepository performanceRepository;
    private final ListingContextReader contextReader;
    private final ListingValidator validator;
    private final SellerEligibilityReader eligibilityReader;
    private final SessionAcquisition sessionAcquisition;
    private final MatchClaimService matchClaimService;
    private final CurrentUserProvider currentUserProvider;
    private final EntityManager entityManager;
    private final ApplicationEventPublisher events;

    public ListingService(
            ListingRepository listingRepository,
            ListingDutchRepository dutchRepository,
            PerformanceRepository performanceRepository,
            ListingContextReader contextReader,
            ListingValidator validator,
            SellerEligibilityReader eligibilityReader,
            SessionAcquisition sessionAcquisition,
            MatchClaimService matchClaimService,
            CurrentUserProvider currentUserProvider,
            EntityManager entityManager,
            ApplicationEventPublisher events) {

        this.listingRepository = listingRepository;
        this.dutchRepository = dutchRepository;
        this.performanceRepository = performanceRepository;
        this.contextReader = contextReader;
        this.validator = validator;
        this.eligibilityReader = eligibilityReader;
        this.sessionAcquisition = sessionAcquisition;
        this.matchClaimService = matchClaimService;
        this.currentUserProvider = currentUserProvider;
        this.entityManager = entityManager;
        this.events = events;
    }

    // ---- 등록 -------------------------------------------------------------

    /**
     * 매물을 등록하고 같은 트랜잭션에서 매칭을 1회 실행한다({@code LIST-STATE-001}).
     *
     * @return 매물 식별자와, 매칭이 체결됐다면 커밋 이후 승인할 결제 식별자
     */
    @Transactional
    public Claimed create(CreateListingRequest request) {
        Long sellerId = currentUserProvider.requireUserId();
        Instant now = Instant.now();

        // 0단계. 스키마 검증보다도 먼저다(LIST-REG-007).
        eligibilityReader.requireEligible(sellerId);

        if (request.performanceId() == null) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "performanceId", "REQUIRED", "공연을 선택해 주세요.")));
        }
        Performance performance = performanceRepository.findById(request.performanceId())
                .orElseThrow(ListingErrors::performanceNotFound);

        Long sessionId = sessionAcquisition.acquire(
                performance.getId(), toInstant(request.sessionStartsAt()), now);

        Integer faceValue = resolveFaceValue(performance, request.seatGrade(), request.faceValue());

        ListingValidator.Candidate candidate = new ListingValidator.Candidate(
                request.type(),
                request.quantity(),
                request.seatType(),
                request.seatGrade(),
                request.floor(),
                request.zone(),
                request.rowNo(),
                request.entryNo(),
                request.seatNumbers(),
                Boolean.TRUE.equals(request.sellerAttestedAdjacent()),
                request.delivery(),
                request.price(),
                faceValue,
                Boolean.TRUE.equals(request.negotiable()),
                request.description(),
                toDutchCandidate(request.dutch()),
                presentFieldsOf(request));

        validator.validate(candidate);

        boolean dutch = Listing.TYPE_DUTCH.equals(candidate.type());
        Listing listing = Listing.register(
                sellerId,
                sessionId,
                candidate.type(),
                candidate.quantity(),
                candidate.seatType(),
                candidate.seatGrade(),
                candidate.floor(),
                candidate.zone(),
                candidate.rowNo(),
                candidate.entryNo(),
                candidate.seatNumbers(),
                candidate.sellerAttestedAdjacent(),
                candidate.delivery(),
                dutch ? null : candidate.price(),
                candidate.faceValue(),
                !dutch && candidate.negotiable(),
                candidate.description());

        listingRepository.saveAndFlush(listing);
        if (dutch) {
            dutchRepository.saveAndFlush(newDutch(listing.getId(), candidate.dutch()));
        }

        return new Claimed(listing.getId(), runMatching(listing));
    }

    // ---- 수정 -------------------------------------------------------------

    /**
     * 매물을 수정한다. 정본은 §3의 수정 가능 필드 표와 부수 효과다.
     *
     * <p>{@code description}만 실린 요청은 상태 검사도 매칭 재실행도 없이 그 컬럼만 갱신한다.
     * {@code version} 일치는 그 경로에서도 여전히 요구한다({@code LIST-STATE-002}).
     */
    @Transactional
    public Claimed update(Long listingId, UpdateListingRequest request) {
        Long userId = currentUserProvider.requireUserId();
        Instant now = Instant.now();

        Listing listing = listingRepository.findForUpdate(listingId)
                .orElseThrow(ListingErrors::listingNotFound);
        if (listing.isHidden()) {
            throw ListingErrors.listingNotFound();
        }
        currentUserProvider.requireOwner(listing.getSellerId());
        requireVersion(request.getVersion(), listing);

        if (request.isDescriptionOnly()) {
            validator.validateDescription(request.getDescription());
            listing.changeDescription(request.getDescription());
            flushAndAdvanceVersion(listing, request.getVersion());
            return new Claimed(listing.getId(), Optional.empty());
        }

        List<FieldErrorItem> nullBooleans = new java.util.ArrayList<>();
        if (request.hasNegotiable() && request.getNegotiable() == null) {
            nullBooleans.add(new FieldErrorItem("negotiable", "REQUIRED", "참/거짓 값을 입력해 주세요."));
        }
        if (request.hasSellerAttestedAdjacent() && request.getSellerAttestedAdjacent() == null) {
            nullBooleans.add(new FieldErrorItem("sellerAttestedAdjacent", "REQUIRED", "참/거짓 값을 입력해 주세요."));
        }
        if (!nullBooleans.isEmpty()) {
            throw ApiException.validation(nullBooleans);
        }

        if (!listing.isAvailable()) {
            throw ListingErrors.listingNotAvailable();
        }

        ListingDutch currentDutch = dutchRepository.findById(listingId).orElse(null);
        String finalType = request.hasType() ? request.getType() : listing.getType();
        rejectUneditableTransitions(request, listing, currentDutch, finalType, now);

        Performance performance = findPerformanceOf(listing);
        String finalSeatGrade = request.hasSeatGrade() ? request.getSeatGrade() : listing.getSeatGrade();
        Integer faceValue = resolveFaceValue(
                performance,
                finalSeatGrade,
                request.hasFaceValue() ? request.getFaceValue() : listing.getFaceValue());

        boolean toDutch = Listing.TYPE_DUTCH.equals(finalType);
        boolean seatTypeChanged = request.hasSeatType()
                && !java.util.Objects.equals(request.getSeatType(), listing.getSeatType());
        String finalSeatType = request.hasSeatType() ? request.getSeatType() : listing.getSeatType();
        boolean reserved = Listing.SEAT_TYPE_RESERVED.equals(finalSeatType);

        // 좌석유형이 바뀌면 옛 유형 전용 컬럼은 자동으로 비운다(§3 부수 효과 7). 남겨 두면
        // 지정석이었던 매물이 스탠딩이 된 뒤에도 층·열을 들고 있게 된다.
        Integer floor = reserved
                ? pick(request.hasFloor(), request.getFloor(), seatTypeChanged ? null : listing.getFloor())
                : null;
        String rowNo = reserved
                ? pick(request.hasRowNo(), request.getRowNo(), seatTypeChanged ? null : listing.getRowNo())
                : null;
        List<Integer> seatNumbers = reserved
                ? pick(request.hasSeatNumbers(), request.getSeatNumbers(),
                        seatTypeChanged ? null : listing.getSeatNumbers())
                : null;
        List<Integer> entryNo = reserved
                ? null
                : pick(request.hasEntryNo(), request.getEntryNo(),
                        seatTypeChanged ? null : listing.getEntryNo());

        ListingValidator.Candidate candidate = new ListingValidator.Candidate(
                finalType,
                pick(request.hasQuantity(), request.getQuantity(), listing.getQuantity()),
                finalSeatType,
                finalSeatGrade,
                floor,
                pick(request.hasZone(), request.getZone(), listing.getZone()),
                rowNo,
                entryNo,
                seatNumbers,
                pick(request.hasSellerAttestedAdjacent(),
                        Boolean.TRUE.equals(request.getSellerAttestedAdjacent()),
                        listing.isSellerAttestedAdjacent()),
                pick(request.hasDelivery(), request.getDelivery(), listing.getDelivery()),
                // NORMAL → DUTCH 전환은 price를 NULL로 강제한다(§3 부수 효과 6).
                toDutch ? null : pick(request.hasPrice(), request.getPrice(), listing.getPrice()),
                faceValue,
                !toDutch && pick(request.hasNegotiable(),
                        Boolean.TRUE.equals(request.getNegotiable()), listing.isNegotiable()),
                pick(request.hasDescription(), request.getDescription(), listing.getDescription()),
                toDutch
                        ? toDutchCandidate(request.getDutch(), currentDutch)
                        : null,
                presentFieldsOf(request));

        validator.validate(candidate);

        listing.apply(
                candidate.type(),
                candidate.quantity(),
                candidate.seatType(),
                candidate.seatGrade(),
                candidate.floor(),
                candidate.zone(),
                candidate.rowNo(),
                candidate.entryNo(),
                candidate.seatNumbers(),
                candidate.sellerAttestedAdjacent(),
                candidate.delivery(),
                candidate.price(),
                candidate.faceValue(),
                candidate.negotiable(),
                candidate.description());

        if (toDutch && currentDutch == null) {
            // NORMAL → DUTCH 전환. 새 listing_dutch 행을 같은 트랜잭션에서 커밋한다.
            dutchRepository.save(newDutch(listing.getId(), candidate.dutch()));
        }
        flushAndAdvanceVersion(listing, request.getVersion());
        // 바뀐 조건으로 받을 수 없게 된 가격제안을 매칭보다 먼저 거절한다(OFFER-OFFER-015). 매칭이
        // 매물을 선점하면 OFFER-OFFER-013이 남은 제안을 전부 거절하므로 순서가 결과를 바꾸지 않는다.
        events.publishEvent(new ListingTermsChangedEvent(listing.getId()));

        return new Claimed(listing.getId(), runMatching(listing));
    }

    // ---- 상세 조회 ---------------------------------------------------------

    /**
     * 매물 상세. 공개 읽기이며 숨겨진 매물은 404다.
     *
     * <p>이 조회는 {@code listing}·{@code listing_dutch}에 어떤 UPDATE도 발생시키지 않는다.
     */
    @Transactional(readOnly = true)
    public ListingResponse detail(Long listingId) {
        Listing listing = listingRepository.findById(listingId)
                .orElseThrow(ListingErrors::listingNotFound);
        if (listing.isHidden()) {
            throw ListingErrors.listingNotFound();
        }
        return toResponse(listing, true);
    }

    /** 등록·수정 응답. 판매자 본인 경로라 가격제안 파생값은 싣지 않는다. */
    @Transactional(readOnly = true)
    public ListingResponse ownerView(Long listingId) {
        Listing listing = listingRepository.findById(listingId)
                .orElseThrow(ListingErrors::listingNotFound);
        return toResponse(listing, false);
    }

    // ---- 내부 ------------------------------------------------------------

    /**
     * 같은 트랜잭션에서 매칭을 1회 실행하고, 바뀐 상태를 다시 읽는다.
     *
     * @return 체결됐다면 커밋 이후 승인할 결제 식별자
     */
    private Optional<Long> runMatching(Listing listing) {
        Optional<Long> paymentId = matchClaimService.claimBestAgent(listing.getId(), Instant.now());
        entityManager.flush();
        entityManager.refresh(listing);
        return paymentId;
    }

    private void flushAndAdvanceVersion(Listing listing, int previousVersion) {
        listingRepository.flush();
        // 같은 값을 보낸 수정도 성공 응답마다 동시성 토큰을 소비한다.
        if (listing.getVersion() == previousVersion) {
            entityManager.createNativeQuery("UPDATE listing SET version=version+1, updated_at=UTC_TIMESTAMP(6) WHERE id=:id AND version=:version")
                    .setParameter("id", listing.getId()).setParameter("version", previousVersion).executeUpdate();
            entityManager.refresh(listing);
        }
    }

    /**
     * §2.1의 분기. 파싱 성공 공연에서는 <b>요청 값을 무시하고</b> 좌석등급 정가를 쓴다
     * ({@code PERF-PRICE-004}). 파싱 실패 공연에서만 판매자 입력값이 저장된다.
     *
     * @return 확정된 정가. 파싱 실패 공연에서 판매자가 빼면 {@code null}이고 검증이 422로 끊는다
     */
    private Integer resolveFaceValue(Performance performance, String seatGrade, Integer requested) {
        if (!performance.isSeatGradeParsed()) {
            return requested;
        }
        if (seatGrade == null) {
            // 등급 누락은 공통 필수 필드 검증이 422로 낸다. 여기서 앞질러 던지지 않는다.
            return null;
        }
        Integer catalogPrice = performance.getSeatGradePrices().get(seatGrade);
        if (catalogPrice == null) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "seatGrade", "SEAT_GRADE_NOT_IN_CATALOG", "이 공연에 없는 좌석등급입니다.")));
        }
        return catalogPrice;
    }

    /**
     * 수정 불가 전환을 검증 이전에 끊는다.
     *
     * <p>{@code DUTCH → NORMAL}은 422이고({@code FIELD_NOT_EDITABLE}), 이미 시작된 더치의
     * 기존 파라미터 수정은 409다({@code DUTCH_AUCTION_STARTED}). 후자가 상태 충돌인 이유는
     * 값이 틀려서가 아니라 <b>시점</b> 때문이다.
     */
    private void rejectUneditableTransitions(
            UpdateListingRequest request, Listing listing, ListingDutch currentDutch,
            String finalType, Instant now) {

        if (listing.isDutch() && Listing.TYPE_NORMAL.equals(finalType)) {
            throw ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "FIELD_NOT_EDITABLE",
                    "더치옥션을 일반매물로 되돌릴 수 없습니다.");
        }
        if (listing.isDutch() && request.hasDutch()
                && currentDutch != null && currentDutch.hasStarted(now)) {
            throw ListingErrors.dutchAuctionStarted();
        }
        if (listing.isDutch() && request.hasDutch() && currentDutch != null) {
            // 시작 전이라도 기존 조건 수정은 명세상 불가다(LIST-DUTCH-007). 시작 전 매물은
            // 409가 아니라 422다 — 시점이 아니라 필드 자체가 수정 대상이 아니기 때문이다.
            throw ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "FIELD_NOT_EDITABLE",
                    "더치옥션 조건은 수정할 수 없습니다.");
        }
    }

    private Performance findPerformanceOf(Listing listing) {
        Long performanceId = contextReader.findSession(listing.getSessionId())
                .map(ListingContextReader.SessionContext::performanceId)
                .orElseThrow(ListingErrors::performanceNotFound);
        return performanceRepository.findById(performanceId)
                .orElseThrow(ListingErrors::performanceNotFound);
    }

    private void requireVersion(Integer requested, Listing listing) {
        if (requested == null) {
            throw ApiException.of(ErrorCode.VERSION_REQUIRED);
        }
        if (requested != listing.getVersion()) {
            throw ApiException.of(ErrorCode.VERSION_CONFLICT);
        }
    }

    private ListingResponse toResponse(Listing listing, boolean withOfferFields) {
        Instant now = Instant.now();
        ListingDutch dutch = listing.isDutch()
                ? dutchRepository.findById(listing.getId()).orElse(null)
                : null;

        int currentUnitPrice = ListingPricing.currentUnitPrice(listing, dutch, now);
        int discountRate = ListingPricing.discountRate(listing.getFaceValue(), currentUnitPrice);

        ListingContextReader.SessionContext session =
                contextReader.findSession(listing.getSessionId()).orElse(null);
        ListingContextReader.SellerContext seller =
                contextReader.findSeller(listing.getSellerId()).orElse(null);

        Boolean offerAvailable = null;
        Integer minOfferedPrice = null;
        Integer remainingOfferCount = null;
        if (withOfferFields) {
            AuthPrincipal principal = currentUserProvider.findPrincipal();
            Long viewerId = principal == null ? null : principal.userId();
            boolean available = Listing.TYPE_NORMAL.equals(listing.getType())
                    && listing.isNegotiable()
                    && listing.isAvailable()
                    && !listing.getSellerId().equals(viewerId);
            offerAvailable = available;
            if (available) {
                minOfferedPrice = ListingContextReader.minOfferedPrice(listing.getFaceValue());
                if (viewerId != null) {
                    remainingOfferCount = ListingContextReader.remainingOffers(
                            contextReader.countOffers(listing.getId(), viewerId));
                }
            }
        }

        AuthPrincipal viewer = currentUserProvider.findPrincipal();
        boolean canSeeReservation = viewer != null && (listing.getSellerId().equals(viewer.userId())
                || java.util.Objects.equals(listing.getReservedBuyerId(), viewer.userId()));
        return new ListingResponse(
                listing.getId(),
                listing.getSellerId(),
                seller == null ? null : seller.nickname(),
                seller == null ? null : seller.reviewScore(),
                session == null ? null : session.performanceId(),
                listing.getSessionId(),
                session == null ? null : Kst.at(session.startsAt()),
                listing.getType(),
                listing.getQuantity(),
                listing.getSeatType(),
                listing.getSeatGrade(),
                listing.getFloor(),
                listing.getZone(),
                listing.getRowNo(),
                listing.getSeatNumbers(),
                listing.getEntryNo(),
                listing.isSellerAttestedAdjacent(),
                listing.getDelivery(),
                listing.getPrice(),
                listing.getFaceValue(),
                currentUnitPrice,
                discountRate,
                listing.isNegotiable(),
                offerAvailable,
                minOfferedPrice,
                remainingOfferCount,
                toDutchResponse(dutch, now),
                listing.getDescription(),
                listing.getStatus(),
                listing.getVersion(),
                Kst.at(listing.getCreatedAt()),
                Kst.at(now),
                canSeeReservation ? listing.getReservedBuyerId() : null,
                canSeeReservation ? Kst.at(listing.getReservedUntil()) : null);
    }

    private static ListingResponse.DutchResponse toDutchResponse(ListingDutch dutch, Instant now) {
        if (dutch == null) {
            return null;
        }
        return new ListingResponse.DutchResponse(
                dutch.getStartPrice(),
                dutch.getFloorPrice(),
                dutch.getStepAmount(),
                dutch.getStepIntervalSec(),
                Kst.at(dutch.getStartedAt()),
                Kst.at(ListingPricing.nextDropAt(dutch, now)),
                ListingPricing.nextUnitPrice(dutch, now));
    }

    private static ListingDutch newDutch(Long listingId, ListingValidator.DutchCandidate dutch) {
        return ListingDutch.of(
                listingId,
                dutch.startPrice(),
                dutch.floorPrice(),
                dutch.stepAmount(),
                dutch.stepIntervalSec(),
                dutch.startedAt());
    }

    private static ListingValidator.DutchCandidate toDutchCandidate(DutchPayload payload) {
        if (payload == null) {
            return null;
        }
        return new ListingValidator.DutchCandidate(
                payload.startPrice(),
                payload.floorPrice(),
                payload.stepAmount(),
                payload.stepIntervalSec(),
                toInstant(payload.startedAt()));
    }

    /** 전환이 아닌 수정에서는 기존 행의 값을 그대로 후보로 삼는다. */
    private static ListingValidator.DutchCandidate toDutchCandidate(
            DutchPayload payload, ListingDutch current) {

        if (payload != null) {
            return toDutchCandidate(payload);
        }
        if (current == null) {
            return null;
        }
        return new ListingValidator.DutchCandidate(
                current.getStartPrice(),
                current.getFloorPrice(),
                current.getStepAmount(),
                current.getStepIntervalSec(),
                current.getStartedAt());
    }

    /** 등록에서 "실린 필드"는 곧 non-null 필드다. 생략과 명시적 null을 구분하지 않는다. */
    private static Set<String> presentFieldsOf(CreateListingRequest request) {
        Set<String> present = new HashSet<>();
        if (request.floor() != null) {
            present.add("floor");
        }
        if (request.rowNo() != null) {
            present.add("rowNo");
        }
        if (request.seatNumbers() != null) {
            present.add("seatNumbers");
        }
        if (request.entryNo() != null) {
            present.add("entryNo");
        }
        if (request.price() != null) {
            present.add("price");
        }
        if (request.negotiable() != null) {
            present.add("negotiable");
        }
        if (request.dutch() != null) {
            present.add("dutch");
        }
        return present;
    }

    private static Set<String> presentFieldsOf(UpdateListingRequest request) {
        Set<String> present = new HashSet<>();
        if (request.hasFloor()) {
            present.add("floor");
        }
        if (request.hasRowNo()) {
            present.add("rowNo");
        }
        if (request.hasSeatNumbers()) {
            present.add("seatNumbers");
        }
        if (request.hasEntryNo()) {
            present.add("entryNo");
        }
        if (request.hasPrice()) {
            present.add("price");
        }
        if (request.hasNegotiable()) {
            present.add("negotiable");
        }
        if (request.hasDutch()) {
            present.add("dutch");
        }
        return present;
    }

    private static <T> T pick(boolean present, T sent, T current) {
        return present ? sent : current;
    }

    private static Instant toInstant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    /**
     * 트랜잭션 안 절차의 결과.
     *
     * @param paymentId 매칭이 체결됐다면 커밋 이후 승인할 결제. 아니면 비어 있다
     */
    public record Claimed(Long listingId, Optional<Long> paymentId) {
    }
}
