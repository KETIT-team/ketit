package com.getit.search;

import static com.getit.listing.ListingValidator.MAX_FLOOR;
import static com.getit.listing.ListingValidator.MIN_FLOOR;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.error.FieldErrorItem;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** HTTP 문자열을 엄격하게 검사하고 검색 조건으로 변환한다. */
public final class SearchQuery {
    private static final Set<String> FILTER_KEYS = Set.of("dateFrom", "dateTo", "time",
            "seatTypes", "seatGrades", "floors", "zones", "maxFrontNumber", "quantity",
            "adjacentOnly", "keyword", "deliveryMethods", "genres", "performanceIds", "maxUnitPrice", "viewerAge");
    private static final Set<String> PAGE_KEYS = Set.of("sort", "cursor", "limit");

    private SearchQuery() {
    }

    public static SearchFilters filters(Map<String, String> values, boolean paged) {
        if (values.keySet().stream().anyMatch(k -> !FILTER_KEYS.contains(k)
                && !(paged && PAGE_KEYS.contains(k)))) {
            throw ApiException.of(ErrorCode.MALFORMED_REQUEST);
        }
        LocalDate from = date(values.get("dateFrom"), "dateFrom");
        LocalDate to = date(values.get("dateTo"), "dateTo");
        if (from != null && to != null && from.isAfter(to)) {
            throw invalid("dateTo");
        }
        String time = oneOf(values.get("time"), "time", Set.of("MORNING", "AFTERNOON", "EVENING"));
        List<String> types = enums(values.get("seatTypes"), "seatTypes", Set.of("RESERVED", "STANDING"));
        List<String> grades = strings(values.get("seatGrades"), "seatGrades", 30);
        List<Integer> floors = csv(values.get("floors")).stream().map(SearchQuery::floor).toList();
        List<String> zones = strings(values.get("zones"), "zones", 30);
        // SRCH-FLT-010: enum이 아니라 performance.genre 적재 문자열이다. 상한은 그 컬럼 길이와 같다.
        List<String> genres = strings(values.get("genres"), "genres", 50);
        String adjacent = oneOf(values.get("adjacentOnly"), "adjacentOnly", Set.of("true", "false"));
        // 챗봇 대체 경로(SRCH-BOT-018)가 원문 1–200자를 그대로 검색어로 돌려주므로 같은 상한을 쓴다.
        String keyword = values.get("keyword");
        if (keyword != null && (keyword.isBlank() || keyword.codePointCount(0, keyword.length()) > 200)) {
            throw invalid("keyword");
        }
        oneOf(values.get("sort"), "sort", Set.of("PRICE_ASC"));
        // SRCH-FLT-011: 챗봇 주제 해석이 만든 공연 집합. 비정수는 400, 31개 이상은 422(search-api.md §2.1).
        List<String> rawIds = csv(values.get("performanceIds"));
        if (rawIds.stream().anyMatch(v -> !v.matches("[0-9]{1,18}"))) {
            throw ApiException.of(ErrorCode.MALFORMED_REQUEST);
        }
        List<Long> performanceIds = rawIds.stream().map(Long::parseLong).toList();
        if (performanceIds.size() > ThemeResolver.MAX_PERFORMANCES || performanceIds.contains(0L)) {
            throw invalid("performanceIds");
        }
        return new SearchFilters(from, to, time, types, grades, floors, zones,
                positive(values.get("maxFrontNumber"), "maxFrontNumber"),
                positive(values.get("quantity"), "quantity"), "true".equals(adjacent), keyword,
                enums(values.get("deliveryMethods"), "deliveryMethods", Set.of("PIN", "ONSITE", "SHIPPING", "OTHER")),
                genres, performanceIds,
                // SRCH-FLT-012: 장당 유효단가 상한(원).
                positive(values.get("maxUnitPrice"), "maxUnitPrice"),
                // SRCH-FLT-013: 관람자 나이(만). 관람연령이 알려진 공연 중 그 나이가 못 보는 것만 뺀다.
                positive(values.get("viewerAge"), "viewerAge"));
    }

    public static int limit(String raw) {
        if (raw == null) {
            return 20;
        }
        try {
            int value = Integer.parseInt(raw);
            if (value < 1 || value > 100) {
                throw invalid("limit");
            }
            return value;
        } catch (NumberFormatException e) {
            throw invalid("limit");
        }
    }

    private static LocalDate date(String raw, String field) {
        if (raw == null) {
            return null;
        }
        try {
            if (!raw.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                throw invalid(field);
            }
            LocalDate value = LocalDate.parse(raw);
            if (value.getYear() < 1000) {
                throw invalid(field);
            }
            return value;
        } catch (DateTimeParseException e) {
            throw invalid(field);
        }
    }

    private static Integer positive(String raw, String field) {
        return raw == null ? null : integer(raw, field, 1, Integer.MAX_VALUE);
    }

    /** 지하는 음수다. 등록할 때와 같은 범위여야 필터가 보여 준 층을 그대로 고를 수 있다({@code LIST-REG-008}). */
    private static Integer floor(String raw) {
        return integer(raw, "floors", MIN_FLOOR, MAX_FLOOR);
    }

    private static int integer(String raw, String field, int min, int max) {
        if (!raw.matches("-?[0-9]+")) {
            throw invalid(field);
        }
        try {
            int value = Integer.parseInt(raw);
            if (value < min || value > max) {
                throw invalid(field);
            }
            return value;
        } catch (NumberFormatException e) {
            throw invalid(field);
        }
    }

    private static List<String> csv(String raw) {
        return raw == null || raw.isEmpty() ? List.of() : Arrays.stream(raw.split(",", -1)).distinct().toList();
    }

    private static List<String> strings(String raw, String field, int max) {
        List<String> values = csv(raw);
        if (values.stream().anyMatch(v -> v.isBlank() || v.codePointCount(0, v.length()) > max)) {
            throw invalid(field);
        }
        return values;
    }

    private static List<String> enums(String raw, String field, Set<String> allowed) {
        List<String> values = csv(raw);
        values.forEach(v -> oneOf(v, field, allowed));
        return values;
    }

    private static String oneOf(String raw, String field, Set<String> allowed) {
        if (raw != null && !allowed.contains(raw)) {
            throw invalid(field);
        }
        return raw;
    }

    private static ApiException invalid(String field) {
        return ApiException.validation(List.of(new FieldErrorItem(field, "VALIDATION_FAILED", "입력값을 확인해 주세요.")));
    }
}
