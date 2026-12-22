package com.getit.agent;

import com.getit.common.error.ApiException;
import com.getit.common.error.FieldErrorItem;
import com.getit.common.time.Utc;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 에이전트 조건의 공통 도메인 검증. 정본은 docs/api/trade-api.md §3.2다.
 *
 * <p>생성·수정·연장·재생성에 <b>같은 규칙</b>을 적용한다. 규칙이 네 곳에 흩어지면 갈라진다.
 *
 * <p>Bean Validation 애너테이션을 쓰지 않는 이유는 §3.2가 필드마다 고유 오류코드를 규정하기
 * 때문이다({@code ADJACENCY_NOT_APPLICABLE}, {@code FLOOR_REQUIRES_RESERVED_SEAT_TYPE} 등).
 * 표준 애너테이션으로는 그 코드를 낼 수 없다.
 *
 * <p>공연·회차 조회는 {@link JdbcClient}로 한다. {@code performance}는 BE-3이 쓰기를 소유하며
 * 여기서는 읽기만 한다 — 읽기 전용 교차라 접점 인터페이스를 두지 않았다.
 */
@Component
public class AgentValidator {

    /** 등록·연장 시 만료시각 상한. 하나는 지금부터 24시간이다({@code AP-REG-003}). */
    private static final Duration MAX_LIFETIME = Duration.ofHours(24);

    /** 단가는 1,000원 단위다. {@code quantity >= 1}과 함께 승인 금액 하한 2원을 보장한다(ERD §4.5). */
    private static final int UNIT_PRICE_STEP = 1_000;
    /** 한 번의 자동구매에 과도한 승인 한도가 걸리지 않도록 장당 가격을 1,000만원으로 제한한다. */
    private static final int MAX_UNIT_PRICE = 10_000_000;
    /** 판매 매물의 등록 상한과 같다. 이를 넘으면 매칭 가능한 매물이 존재할 수 없다. */
    private static final int MAX_QUANTITY = 20;

    /** 구역 조건 개수 상한({@code AP-REG-009}). 후보 없는 공연에서 직접 적을 때의 한계이기도 하다. */
    private static final int MAX_ZONES = 10;

    private static final Set<String> SEAT_TYPES = Set.of("RESERVED", "STANDING");
    private static final Set<String> DELIVERY_METHODS = Set.of("PIN", "ONSITE", "SHIPPING", "OTHER");
    private static final BigDecimal MIN_SCORE = new BigDecimal("0.00");
    private static final BigDecimal MAX_SCORE = new BigDecimal("5.00");

    private final JdbcClient jdbcClient;

    public AgentValidator(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 조건 한 벌을 검증한다. 위반이 하나라도 있으면 422 {@code VALIDATION_FAILED}를 던지며
     * {@code fieldErrors}에 개별 코드를 전부 담는다 — 한 번에 다 보여줘야 사용자가 왕복하지 않는다.
     */
    public void validate(Candidate candidate, Instant now) {
        List<FieldErrorItem> errors = new ArrayList<>();

        validateRequired(candidate, errors);
        validatePerformanceAndSession(candidate, errors);
        validatePrices(candidate, errors);
        validateSeatConditions(candidate, errors);
        validateDeliveryAndScore(candidate, errors);
        validateExpiresAt(candidate, now, errors);

        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    private void validateRequired(Candidate c, List<FieldErrorItem> errors) {
        if (c.performanceId() == null) {
            errors.add(new FieldErrorItem("performanceId", "REQUIRED", "공연을 선택해 주세요."));
        }
        if (c.paymentMethodId() == null) {
            errors.add(new FieldErrorItem("paymentMethodId", "REQUIRED", "결제수단을 선택해 주세요."));
        }
        if (c.expiresAt() == null) {
            errors.add(new FieldErrorItem("expiresAt", "REQUIRED", "만료시각을 입력해 주세요."));
        }
    }

    private void validatePerformanceAndSession(Candidate c, List<FieldErrorItem> errors) {
        if (c.performanceId() == null) {
            return;
        }
        if (!performanceExists(c.performanceId())) {
            errors.add(new FieldErrorItem("performanceId", "PERFORMANCE_NOT_FOUND", "공연 정보를 찾을 수 없습니다."));
            return;
        }
        // 회차는 그 공연에 속해야 한다. DB FK는 회차의 존재만 보장하고 소속은 보장하지 않는다(ERD §3.8).
        if (c.sessionId() != null && !sessionBelongsToPerformance(c.sessionId(), c.performanceId())) {
            errors.add(new FieldErrorItem("sessionId", "SESSION_NOT_IN_PERFORMANCE",
                    "선택한 회차가 이 공연의 회차가 아닙니다."));
        } else if (c.sessionId() != null && sessionStarted(c.sessionId())) {
            // 시작한 회차의 매물은 팔리지 않으므로 이 자동구매는 아무것도 잡지 못한 채 만료까지
            // 공연당 하나뿐인 자리(AP-REG-010)를 차지한다. 판매 등록의 회차 기준(PERF-SESSION-007)과 같다.
            errors.add(new FieldErrorItem("sessionId", "SESSION_ALREADY_STARTED",
                    "이미 시작한 회차예요. 다른 회차를 골라 주세요."));
        }
    }

    private boolean sessionStarted(Long sessionId) {
        return jdbcClient.sql("SELECT 1 FROM performance_session WHERE id = :id AND starts_at <= UTC_TIMESTAMP(6)")
                .param("id", sessionId).query(Integer.class).optional().isPresent();
    }

    private void validatePrices(Candidate c, List<FieldErrorItem> errors) {
        Integer price = c.maxUnitPrice();
        if (price == null || price < UNIT_PRICE_STEP || price > MAX_UNIT_PRICE || price % UNIT_PRICE_STEP != 0) {
            errors.add(new FieldErrorItem("maxUnitPrice", "MAX_UNIT_PRICE_INVALID",
                    "장당 최대가격은 1,000원 단위로 1,000만원까지 입력해 주세요."));
        }
        Integer quantity = c.quantity();
        if (quantity == null || quantity < 1 || quantity > MAX_QUANTITY) {
            errors.add(new FieldErrorItem("quantity", "QUANTITY_INVALID", "매수는 1 이상 20 이하여야 합니다."));
        }
    }

    private void validateSeatConditions(Candidate c, List<FieldErrorItem> errors) {
        String seatType = c.seatType();
        boolean seatTypeValid = seatType == null || SEAT_TYPES.contains(seatType);
        if (!seatTypeValid) {
            errors.add(new FieldErrorItem("seatType", "SEAT_TYPE_INVALID", "좌석유형이 올바르지 않습니다."));
        }
        if (c.seatGrades() == null) {
            errors.add(new FieldErrorItem("seatGrades", "SEAT_GRADE_INVALID",
                    "좌석등급 조건은 비우려면 빈 배열을 보내 주세요."));
        }
        validateFloors(c, seatType, errors);
        if (c.zones() == null) {
            errors.add(new FieldErrorItem("zones", "ZONE_INVALID",
                    "구역 조건은 비우려면 빈 배열을 보내 주세요."));
        } else if (c.zones().size() > MAX_ZONES) {
            // 화면은 후보 목록에서 고르게 하지만(AP-REG-009) 후보가 없는 공연은 직접 적는다.
            // 그때 몇 개까지인지는 서버가 정한다 — 화면 규칙만 있으면 다른 클라이언트가 안 지킨다.
            errors.add(new FieldErrorItem("zones", "ZONE_INVALID",
                    "구역 조건은 최대 " + MAX_ZONES + "개까지 걸 수 있습니다."));
        } else if (c.zones().stream().anyMatch(zone -> zone == null || zone.isBlank() || zone.length() > 30)) {
            // 구역은 listing.zone 문자열과 정확히 일치로 대조한다. 빈 문자열은 값이 아니다.
            errors.add(new FieldErrorItem("zones", "ZONE_INVALID",
                    "구역 값은 30자 이하의 문자열이어야 합니다."));
        }
        validateRows(c, seatType, errors);
        validateFrontNumbers(c, seatType, errors);
        if (c.adjacentOnly() && !("RESERVED".equals(seatType) && c.quantity() != null && c.quantity() >= 2)) {
            errors.add(new FieldErrorItem("adjacentOnly", "ADJACENCY_NOT_APPLICABLE",
                    "연석 조건은 지정석 2매 이상에서만 쓸 수 있습니다."));
        }
    }

    /**
     * 층 범위. 지정석에만 있다 — {@code listing.floor}는 {@code RESERVED} 필수·{@code STANDING}
     * NULL이다(ERD §3.6).
     *
     * <p><b>후보 목록과 대조하지 않는다.</b> 그 공연에 지금 그런 층의 매물이 있는지는 보지 않는다 —
     * 에이전트는 아직 오지 않은 매물을 기다리는 것이라, 지금 없는 층이라고 막으면 매물이 하나도
     * 없는 공연에는 층을 걸 수 없게 된다({@code AP-REG-009}). 없는 층을 적으면 안 잡힐 뿐이다.
     */
    private void validateFloors(Candidate c, String seatType, List<FieldErrorItem> errors) {
        Integer min = c.minFloor();
        Integer max = c.maxFloor();
        if (min == null && max == null) {
            return;
        }
        if (!"RESERVED".equals(seatType)) {
            errors.add(new FieldErrorItem("minFloor", "FLOOR_REQUIRES_RESERVED_SEAT_TYPE",
                    "층 조건은 지정석을 선택했을 때만 쓸 수 있습니다."));
            return;
        }
        // 상한은 listing.floor가 담을 수 있는 범위와 같게만 둔다(ERD §3.6).
        if (outsideFloorBounds(min) || outsideFloorBounds(max)) {
            errors.add(new FieldErrorItem("minFloor", "FLOOR_RANGE_INVALID",
                    "층은 -10에서 99 사이여야 합니다."));
            return;
        }
        if (min != null && max != null && min > max) {
            errors.add(new FieldErrorItem("minFloor", "FLOOR_RANGE_INVALID",
                    "층 하한은 상한보다 클 수 없습니다."));
        }
    }

    private static boolean outsideFloorBounds(Integer floor) {
        return floor != null && (floor < -10 || floor > 99);
    }

    /**
     * 열 범위. 지정석에만 있다 — {@code row_no}는 {@code RESERVED} 필수·{@code STANDING} NULL이다
     * (ERD §3.6).
     *
     * <p>여기서 "숫자 열만 걸린다"를 검증하지는 않는다. 그것은 구매자 입력의 문제가 아니라 매물
     * 쪽 판정이며({@code AP-MATCH-005}), 조건 자체는 정수 범위로 언제나 정상이다.
     */
    private void validateRows(Candidate c, String seatType, List<FieldErrorItem> errors) {
        Integer min = c.minRowNo();
        Integer max = c.maxRowNo();
        if (min == null && max == null) {
            return;
        }
        if (!"RESERVED".equals(seatType)) {
            errors.add(new FieldErrorItem("minRowNo", "ROW_REQUIRES_RESERVED_SEAT_TYPE",
                    "열 조건은 지정석을 선택했을 때만 쓸 수 있습니다."));
            return;
        }
        if ((min != null && min < 1) || (max != null && max < 1)) {
            errors.add(new FieldErrorItem("minRowNo", "ROW_RANGE_INVALID", "열은 1 이상이어야 합니다."));
            return;
        }
        if (min != null && max != null && min > max) {
            errors.add(new FieldErrorItem("minRowNo", "ROW_RANGE_INVALID",
                    "열 하한은 상한보다 클 수 없습니다."));
        }
    }

    /**
     * 앞번호 범위. 하한·상한 모두 좌석유형을 골랐을 때만 쓸 수 있고, 둘 다 있으면 하한 ≤ 상한이다
     * ({@code AP-REG-001}).
     *
     * <p>좌석유형 없이는 앞번호가 좌석번호인지 입장번호인지 정해지지 않는다(설계 §7.2).
     */
    private void validateFrontNumbers(Candidate c, String seatType, List<FieldErrorItem> errors) {
        Integer min = c.minFrontNumber();
        Integer max = c.maxFrontNumber();
        if ((min != null || max != null) && seatType == null) {
            errors.add(new FieldErrorItem("maxFrontNumber", "FRONT_NUMBER_REQUIRES_SEAT_TYPE",
                    "앞번호 조건은 좌석유형을 선택했을 때만 입력할 수 있습니다."));
            return;
        }
        if ((min != null && min < 1) || (max != null && max < 1)) {
            errors.add(new FieldErrorItem("minFrontNumber", "FRONT_NUMBER_RANGE_INVALID",
                    "앞번호는 1 이상이어야 합니다."));
            return;
        }
        if (min != null && max != null && min > max) {
            errors.add(new FieldErrorItem("minFrontNumber", "FRONT_NUMBER_RANGE_INVALID",
                    "앞번호 하한은 상한보다 클 수 없습니다."));
        }
    }

    private void validateDeliveryAndScore(Candidate c, List<FieldErrorItem> errors) {
        if (c.deliveryMethods() == null) {
            errors.add(new FieldErrorItem("deliveryMethods", "DELIVERY_METHOD_INVALID",
                    "거래방식 조건은 비우려면 빈 배열을 보내 주세요."));
        } else if (!DELIVERY_METHODS.containsAll(c.deliveryMethods())) {
            errors.add(new FieldErrorItem("deliveryMethods", "DELIVERY_METHOD_INVALID",
                    "거래방식이 올바르지 않습니다."));
        }
        BigDecimal score = c.minSellerReviewScore();
        if (score != null && (score.compareTo(MIN_SCORE) < 0 || score.compareTo(MAX_SCORE) > 0)) {
            errors.add(new FieldErrorItem("minSellerReviewScore", "REVIEW_SCORE_OUT_OF_RANGE",
                    "판매자 최소평점은 0.00에서 5.00 사이여야 합니다."));
        }
    }

    /**
     * 만료시각은 <b>요청 시각 기준</b>으로 두 상한 안이어야 한다 —
     * 지금부터 24시간, 그리고 공연 마지막 회차 시작시각({@code AP-REG-003}).
     *
     * <p>회차가 하나도 없는 공연이면 두 번째 상한이 성립하지 않으므로 24시간만 본다.
     * 회차는 판매자가 매물을 등록할 때 생기므로 아무도 팔지 않은 공연에는 회차가 없다.
     */
    private void validateExpiresAt(Candidate c, Instant now, List<FieldErrorItem> errors) {
        Instant expiresAt = c.expiresAt();
        if (expiresAt == null || c.performanceId() == null) {
            return;
        }
        Instant upperBound = now.plus(MAX_LIFETIME);
        Optional<Instant> lastSession = lastSessionStart(c.performanceId());
        if (lastSession.isPresent() && lastSession.get().isBefore(upperBound)) {
            upperBound = lastSession.get();
        }
        if (!expiresAt.isAfter(now) || expiresAt.isAfter(upperBound)) {
            errors.add(new FieldErrorItem("expiresAt", "EXPIRES_AT_OUT_OF_RANGE",
                    "만료시각은 현재부터 24시간 이내이고 공연 마지막 회차 시작시각보다 앞서야 합니다."));
        }
    }

    // ---- 읽기 전용 조회 (쓰기 소유자는 BE-3) --------------------------------

    private boolean performanceExists(Long performanceId) {
        return jdbcClient.sql("SELECT 1 FROM performance WHERE id = :id")
                .param("id", performanceId)
                .query(Integer.class).optional().isPresent();
    }

    private boolean sessionBelongsToPerformance(Long sessionId, Long performanceId) {
        return jdbcClient.sql(
                        "SELECT 1 FROM performance_session WHERE id = :id AND performance_id = :performanceId")
                .param("id", sessionId)
                .param("performanceId", performanceId)
                .query(Integer.class).optional().isPresent();
    }

    private Optional<Instant> lastSessionStart(Long performanceId) {
        return jdbcClient.sql("SELECT MAX(starts_at) AS last_starts_at FROM performance_session WHERE performance_id = :id")
                .param("id", performanceId)
                .query((rs, n) -> Utc.fromDb(rs, "last_starts_at"))
                .optional()
                .filter(java.util.Objects::nonNull);
    }

    /**
     * 검증 대상 조건 한 벌. 생성·수정·재생성이 각자의 요청을 이 모양으로 정규화해 넘긴다.
     *
     * <p>요청 DTO를 그대로 받지 않는 이유는 PATCH가 "보낸 필드만" 갱신하기 때문이다 —
     * 병합이 끝난 <b>최종 상태</b>를 검증해야 한다.
     */
    public record Candidate(
            Long performanceId,
            Long sessionId,
            Integer maxUnitPrice,
            Integer quantity,
            Long paymentMethodId,
            String seatType,
            List<String> seatGrades,
            Integer minFloor,
            Integer maxFloor,
            List<String> zones,
            Integer minRowNo,
            Integer maxRowNo,
            Integer minFrontNumber,
            Integer maxFrontNumber,
            boolean adjacentOnly,
            List<String> deliveryMethods,
            BigDecimal minSellerReviewScore,
            Instant expiresAt) {
    }
}
