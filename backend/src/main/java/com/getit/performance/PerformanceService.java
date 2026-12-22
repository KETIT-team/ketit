package com.getit.performance;

import com.getit.common.error.ApiException;
import com.getit.common.error.FieldErrorItem;
import com.getit.common.page.CursorPage;
import com.getit.common.time.Kst;
import com.getit.performance.PerformanceCursorCodec.PerformanceCursor;
import com.getit.performance.PerformanceCursorCodec.SessionCursor;
import com.getit.performance.dto.PerformanceDetailResponse;
import com.getit.performance.dto.GenreListResponse;
import com.getit.performance.dto.PerformanceSummaryResponse;
import com.getit.performance.dto.SeatGradeResponse;
import com.getit.performance.dto.SeatOptionResponse;
import com.getit.performance.dto.SessionResponse;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import com.getit.search.SearchResponse;
import com.getit.search.SearchResponse.ListingRollup;
import com.getit.search.SearchService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 공연 카탈로그 조회.
 *
 * <p>요청 처리 중 KOPIS를 호출하지 않는다. 마지막 성공 적재 스냅샷만 읽으므로 KOPIS 장애와
 * 무관하게 응답한다({@code PERF-BATCH-001}·{@code PERF-BATCH-002}).
 */
@Service
public class PerformanceService {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;

    private final PerformanceRepository performanceRepository;
    private final PerformanceSessionRepository performanceSessionRepository;
    private final PerformanceCursorCodec cursorCodec;
    private final SeatOptionRepository seatOptionRepository;
    private final SearchService searchService;

    public PerformanceService(
            PerformanceRepository performanceRepository,
            PerformanceSessionRepository performanceSessionRepository,
            PerformanceCursorCodec cursorCodec,
            SeatOptionRepository seatOptionRepository,
            SearchService searchService) {
        this.performanceRepository = performanceRepository;
        this.performanceSessionRepository = performanceSessionRepository;
        this.cursorCodec = cursorCodec;
        this.seatOptionRepository = seatOptionRepository;
        this.searchService = searchService;
    }

    /** 카탈로그에 적재된 공연 목록. 공연 기간과 요청 기간이 겹치는 항목을 반환한다. */
    @Transactional(readOnly = true)
    public CursorPage<PerformanceSummaryResponse> getPerformances(
            String q,
            String genre,
            String startsFromRaw,
            String startsToRaw,
            String rawHasAvailableListings,
            String rawCursor,
            String rawLimit) {
        int limit = parseLimit(rawLimit);
        SearchCondition condition = parseSearchCondition(q, genre, startsFromRaw, startsToRaw);
        boolean hasAvailableListings = parseBoolean("hasAvailableListings", rawHasAvailableListings);
        PerformanceCursor cursor = cursorCodec.decodePerformance(rawCursor);

        List<Performance> fetched = performanceRepository.search(
                literal(condition.q()),
                condition.genre(),
                condition.startsFrom(),
                condition.startsTo(),
                hasAvailableListings,
                cursor == null ? null : cursor.startsOn(),
                cursor == null ? null : cursor.id(),
                PageRequest.of(0, limit + 1));

        boolean hasNext = fetched.size() > limit;
        List<Performance> items = hasNext ? fetched.subList(0, limit) : fetched;
        String nextCursor = hasNext
                ? cursorCodec.encode(new PerformanceCursor(
                        items.getLast().getStartsOn(), items.getLast().getId()))
                : null;
        // 집계는 이 페이지에 실제로 실릴 공연에 대해서만 한 번 조회한다(PERF-BROWSE-001).
        Map<Long, ListingRollup> rollups = searchService.rollupByPerformance(
                items.stream().map(Performance::getId).toList());
        return new CursorPage<>(
                items.stream()
                        .map(performance -> PerformanceSummaryResponse.of(
                                performance, rollups.getOrDefault(performance.getId(), ListingRollup.EMPTY)))
                        .toList(),
                nextCursor,
                hasNext);
    }

    /**
     * PERF-BROWSE-003: 적재된 장르 목록. 화면이 장르를 하드코딩하지 않게 하는 근거다.
     *
     * <p>목록 화면이 이 값을 그대로 칩으로 그린다. 마켓 홈 탭이 `콘서트`·`뮤지컬`로 고정돼
     * 있었고 KOPIS에는 그 장르가 없어서 두 탭이 언제나 빈 목록이었다(S15P21B105-138).
     */
    @Transactional(readOnly = true)
    public GenreListResponse getGenres(String rawHasAvailableListings) {
        boolean hasAvailableListings = parseBoolean("hasAvailableListings", rawHasAvailableListings);
        return new GenreListResponse(performanceRepository.countByGenre(hasAvailableListings).stream()
                .map(row -> new GenreListResponse.Item(row.getGenre(), row.getPerformanceCount()))
                .toList());
    }

    /**
     * PERF-BROWSE-002: 그 공연의 회차에 걸린 구매 가능 매물 목록.
     *
     * <p>선별·정렬은 매물 검색과 같은 술어이므로 {@link SearchService}에 위임한다. 이 메서드가
     * 하는 일은 공연 존재 확인과 {@code sessionId} 소속 검증뿐이다.
     *
     * @throws com.getit.common.error.ApiException 없는 공연이면 404, 다른 공연의 회차를 지목하면 422
     */
    @Transactional(readOnly = true)
    public SearchResponse.ListingPage getListings(
            Long performanceId, String rawSessionId, String seatGrade, String rawCursor, String rawLimit) {
        int limit = parseLimit(rawLimit);
        requirePerformance(performanceId);
        Long sessionId = parseSessionId(performanceId, rawSessionId);
        requireSeatGrade(seatGrade);
        return searchService.browseByPerformance(performanceId, sessionId, seatGrade, rawCursor, limit);
    }

    /**
     * 좌석 등급은 {@code listing.seat_grade}(VARCHAR(30))와 정확히 일치로 대조한다. 그 공연에 없는
     * 등급은 오류가 아니라 0건이다 — 등급 목록은 KOPIS 카탈로그이고 매물은 그 밖의 표기도 가질 수
     * 있어(등급 파싱 실패 공연은 판매자가 직접 적는다), "없는 등급"을 서버가 판정할 근거가 없다.
     */
    private void requireSeatGrade(String seatGrade) {
        if (seatGrade == null) {
            return;
        }
        if (seatGrade.isBlank()) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "seatGrade", "REQUIRED", "좌석 등급이 비어 있습니다.")));
        }
        if (seatGrade.length() > 30) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "seatGrade", "TOO_LONG", "좌석 등급은 30자를 넘을 수 없습니다.")));
        }
    }

    /**
     * 다른 공연의 회차를 지목하면 404가 아니라 422다 — 경로가 가리킨 리소스(공연)는 존재하고
     * 잘못된 것은 스키마에 있는 필드의 값이다(escrow-order-requirements.md §1.2).
     */
    private Long parseSessionId(Long performanceId, String raw) {
        if (raw == null) {
            return null;
        }
        long sessionId;
        try {
            sessionId = Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw invalidSessionId();
        }
        boolean belongs = performanceSessionRepository.findById(sessionId)
                .filter(session -> session.getPerformanceId().equals(performanceId))
                .isPresent();
        if (!belongs) {
            throw invalidSessionId();
        }
        return sessionId;
    }

    private ApiException invalidSessionId() {
        return ApiException.validation(List.of(new FieldErrorItem(
                "sessionId", "NOT_IN_PERFORMANCE", "이 공연의 회차가 아닙니다.")));
    }

    /**
     * 공연 한 건의 상세.
     *
     * @throws com.getit.common.error.ApiException 없는 공연이면 404 {@code PERFORMANCE_NOT_FOUND}
     */
    @Transactional(readOnly = true)
    public PerformanceDetailResponse getDetail(Long performanceId) {
        Performance performance = requirePerformance(performanceId);

        long sessionCount = performanceSessionRepository.countByPerformanceId(performanceId);
        return PerformanceDetailResponse.of(performance, sessionCount);
    }

    /** 매물 등록 폼이 정가 자동 입력 여부와 등급별 정가를 확인하는 좁은 응답. */
    @Transactional(readOnly = true)
    public SeatGradeResponse getSeatGrades(Long performanceId) {
        return SeatGradeResponse.from(requirePerformance(performanceId));
    }

    /**
     * 자동구매 조건으로 걸 수 있는 층·구역 후보({@code AP-REG-009}).
     *
     * <p>매물이 없으면 두 배열 모두 빈 목록이다. 공연이 없으면 404다 — 빈 목록과 없는 공연은
     * 다르고, 화면이 "후보가 없다"와 "잘못된 링크"를 구분해야 한다.
     */
    @Transactional(readOnly = true)
    public SeatOptionResponse getSeatOptions(Long performanceId) {
        Performance performance = requirePerformance(performanceId);
        return new SeatOptionResponse(
                performance.getId(),
                seatOptionRepository.findFloors(performance.getId()),
                seatOptionRepository.findZones(performance.getId()));
    }

    /** 판매자가 매물을 등록하며 만들어진 회차 목록. 이 메서드는 회차를 생성하지 않는다. */
    @Transactional(readOnly = true)
    public CursorPage<SessionResponse> getSessions(
            Long performanceId,
            String rawUpcomingOnly,
            String rawCursor,
            String rawLimit) {
        int limit = parseLimit(rawLimit);
        boolean upcomingOnly = parseBoolean("upcomingOnly", rawUpcomingOnly);
        SessionCursor cursor = cursorCodec.decodeSession(rawCursor);
        requirePerformance(performanceId);

        List<PerformanceSession> fetched = performanceSessionRepository.findSessions(
                performanceId,
                upcomingOnly ? Kst.now() : null,
                cursor == null ? null : cursor.startsAt(),
                cursor == null ? null : cursor.id(),
                PageRequest.of(0, limit + 1));

        boolean hasNext = fetched.size() > limit;
        List<PerformanceSession> items = hasNext ? fetched.subList(0, limit) : fetched;
        String nextCursor = hasNext
                ? cursorCodec.encode(new SessionCursor(
                        items.getLast().getStartsAt(), items.getLast().getId()))
                : null;
        return new CursorPage<>(
                items.stream().map(SessionResponse::from).toList(),
                nextCursor,
                hasNext);
    }

    private Performance requirePerformance(Long performanceId) {
        return performanceRepository.findById(performanceId)
                .orElseThrow(PerformanceErrors::performanceNotFound);
    }

    private SearchCondition parseSearchCondition(
            String q, String genre, String startsFromRaw, String startsToRaw) {
        List<FieldErrorItem> errors = new ArrayList<>();
        if (q != null && (q.isEmpty() || q.length() > 100)) {
            errors.add(new FieldErrorItem(
                    "q", "SIZE", "검색어는 1자 이상 100자 이하로 입력해 주세요."));
        }

        LocalDate startsFrom = parseDate("startsFrom", startsFromRaw, errors);
        LocalDate startsTo = parseDate("startsTo", startsToRaw, errors);
        if (startsFrom != null && startsTo != null && startsFrom.isAfter(startsTo)) {
            errors.add(new FieldErrorItem(
                    "startsFrom", "INVALID_RANGE", "시작일은 종료일보다 늦을 수 없습니다."));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        return new SearchCondition(q, genre, startsFrom, startsTo);
    }

    /** {@code LIKE}의 {@code %}와 {@code _}를 글자 그대로 찾게 한다. 이스케이프 문자는 쿼리의 {@code ESCAPE '!'}와 같다. */
    private static String literal(String q) {
        return q == null ? null : q.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private LocalDate parseDate(String field, String raw, List<FieldErrorItem> errors) {
        if (raw == null) {
            return null;
        }
        try {
            return CatalogDates.parse(raw);
        } catch (DateTimeParseException e) {
            errors.add(new FieldErrorItem(
                    field, "INVALID_FORMAT", "날짜는 YYYY-MM-DD 형식으로 입력해 주세요."));
            return null;
        }
    }

    private int parseLimit(String raw) {
        if (raw == null) {
            return DEFAULT_LIMIT;
        }
        int limit;
        try {
            limit = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw invalidLimit();
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw invalidLimit();
        }
        return limit;
    }

    private ApiException invalidLimit() {
        return ApiException.validation(List.of(new FieldErrorItem(
                "limit", "RANGE", "조회 개수는 1 이상 100 이하로 입력해 주세요.")));
    }

    private boolean parseBoolean(String field, String raw) {
        if (raw == null) {
            return false;
        }
        if ("true".equals(raw)) {
            return true;
        }
        if ("false".equals(raw)) {
            return false;
        }
        throw ApiException.validation(List.of(new FieldErrorItem(
                field, "INVALID_BOOLEAN", "true 또는 false를 입력해 주세요.")));
    }

    private record SearchCondition(
            String q,
            String genre,
            LocalDate startsFrom,
            LocalDate startsTo) {
    }
}
