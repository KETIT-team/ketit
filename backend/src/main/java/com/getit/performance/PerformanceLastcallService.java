package com.getit.performance;

import com.getit.common.error.ApiException;
import com.getit.common.error.FieldErrorItem;
import com.getit.common.page.CursorPage;
import com.getit.common.time.Kst;
import com.getit.performance.PerformanceCursorCodec.SessionCursor;
import com.getit.performance.dto.LastcallResponse;
import com.getit.search.SearchResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 임박 공연({@code PERF-LAST-001~007}).
 *
 * <p>{@code PerformanceShelfService}에 얹지 않는다 — 그건 "내 선반"(최근 본 공연·찜)이라
 * 회원 축이고 이쪽은 공개·회차 축이다.
 *
 * <p>커서 코덱을 새로 만들지 않고 {@link PerformanceCursorCodec}의 {@code SessionCursor}를
 * 쓴다. 정렬 키가 {@code (startsAt, id)}로 같아서다.
 */
@Service
public class PerformanceLastcallService {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;
    /** 달력이 한 화면에 그리는 최대 기간. 상한이 없으면 1년치 집계 쿼리가 열린다. */
    private static final int MAX_CALENDAR_DAYS = 92;

    private final LastcallRepository repository;
    private final PerformanceCursorCodec cursorCodec;

    public PerformanceLastcallService(LastcallRepository repository, PerformanceCursorCodec cursorCodec) {
        this.repository = repository;
        this.cursorCodec = cursorCodec;
    }

    @Transactional(readOnly = true)
    public CursorPage<LastcallResponse.Item> list(String rawFrom, String rawTo, String rawCursor, String rawLimit) {
        LocalDate from = requireDate(rawFrom, "from");
        LocalDate to = optionalDate(rawTo, "to");
        requireOrder(from, to);
        int limit = parseLimit(rawLimit);
        SessionCursor cursor = cursorCodec.decodeSession(rawCursor);

        List<LastcallRepository.SessionRow> fetched = repository.findSessions(
                startOfDay(from),
                to == null ? null : startOfDay(to.plusDays(1)),
                cursor == null ? null : cursor.startsAt(),
                cursor == null ? null : cursor.id(),
                limit + 1);

        boolean hasNext = fetched.size() > limit;
        List<LastcallRepository.SessionRow> rows = hasNext ? fetched.subList(0, limit) : fetched;
        Instant now = Instant.now();
        Map<Long, LastcallRepository.SessionRollup> rollups = repository.rollupBySession(
                rows.stream().map(LastcallRepository.SessionRow::sessionId).toList(), now);
        Map<Long, Long> viewers = repository.viewerCountByPerformance(
                rows.stream().map(LastcallRepository.SessionRow::performanceId).distinct().toList(),
                now.minus(PerformanceViewService.RANKING_WINDOW));

        List<LastcallResponse.Item> items = rows.stream().map(row -> {
            LastcallRepository.SessionRollup session =
                    rollups.getOrDefault(row.sessionId(), LastcallRepository.SessionRollup.EMPTY);
            SearchResponse.ListingRollup rollup = session.listings();
            return new LastcallResponse.Item(row.performanceId(), row.sessionId(),
                    Kst.format(row.startsAt()), row.title(), row.genre(), row.venueName(), row.posterUrl(),
                    rollup.availableCount(), rollup.dutchCount(), rollup.lowestNormalPrice(),
                    rollup.lowestUnitPrice(), session.maxDiscountRate(),
                    viewers.getOrDefault(row.performanceId(), 0L));
        }).toList();

        String nextCursor = hasNext
                ? cursorCodec.encode(new SessionCursor(rows.getLast().startsAt(), rows.getLast().sessionId()))
                : null;
        return new CursorPage<>(items, nextCursor, hasNext);
    }

    @Transactional(readOnly = true)
    public LastcallResponse.Calendar calendar(String rawFrom, String rawTo) {
        LocalDate from = requireDate(rawFrom, "from");
        LocalDate to = requireDate(rawTo, "to");
        requireOrder(from, to);
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_CALENDAR_DAYS) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "to", "RANGE", "조회 기간은 92일 이하로 입력해 주세요.")));
        }
        return new LastcallResponse.Calendar(
                repository.countByKstDate(startOfDay(from), startOfDay(to.plusDays(1))));
    }

    private Instant startOfDay(LocalDate date) {
        return date.atStartOfDay(Kst.ZONE).toInstant();
    }

    LocalDate requireDate(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    field, "REQUIRED", "조회 날짜를 입력해 주세요.")));
        }
        return parseDate(raw, field);
    }

    LocalDate optionalDate(String raw, String field) {
        return raw == null || raw.isBlank() ? null : parseDate(raw, field);
    }

    private LocalDate parseDate(String raw, String field) {
        try {
            return CatalogDates.parse(raw);
        } catch (DateTimeParseException e) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    field, "FORMAT", "날짜는 YYYY-MM-DD 형식으로 입력해 주세요.")));
        }
    }

    void requireOrder(LocalDate from, LocalDate to) {
        if (to != null && from.isAfter(to)) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "to", "RANGE", "끝 날짜는 시작 날짜와 같거나 그보다 뒤여야 합니다.")));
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
}
