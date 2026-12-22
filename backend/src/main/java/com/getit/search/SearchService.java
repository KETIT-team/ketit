package com.getit.search;

import com.getit.common.page.PriceCursorCodec;
import com.getit.search.SearchRepository.Bucket;
import com.getit.search.SearchRepository.Facet;
import com.getit.search.SearchResponse.ClearedSelection;
import com.getit.search.SearchResponse.Option;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** SRCH-OPT-005: 두 공개 API가 선택값 정리와 자기 제외 집계를 공유한다. */
@Service
@Transactional(readOnly = true)
public class SearchService {
    private static final DateTimeFormatter DATE_LABEL = DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREAN);
    private final SearchRepository repository;
    private final PriceCursorCodec cursors;

    public SearchService(SearchRepository repository, PriceCursorCodec cursors) {
        this.repository = repository;
        this.cursors = cursors;
    }

    /** 조건을 통과한 매물이 있는 공연 식별자. 자동 해제는 하지 않는다 — 호출자가 이미 값을 대조했다. */
    public List<Long> performanceIds(SearchFilters filters) {
        return repository.performanceIds(filters, Instant.now());
    }

    public SearchResponse.Page search(SearchFilters filters, String cursor, int limit) {
        PriceCursorCodec.Cursor decoded = cursors.decode(cursor);
        Resolved resolved = resolve(filters, Instant.now(), repository::aggregateSelected);
        // 가격은 옵션 집계 시각이 아닌 실제 목록 조회 시각에 다시 계산한다.
        var hits = repository.search(resolved.filters(), decoded, limit, Instant.now());
        boolean hasNext = hits.size() > limit;
        var visible = hits.subList(0, Math.min(hits.size(), limit));
        String next = null;
        if (hasNext) {
            var last = visible.getLast();
            next = cursors.encode(new PriceCursorCodec.Cursor(last.listing().unitPrice(), last.reviewScore(), last.listing().listingId()));
        }
        return new SearchResponse.Page(visible.stream().map(SearchRepository.Hit::listing).toList(), next, hasNext, resolved.cleared());
    }

    /**
     * PERF-BROWSE-002: 공연 한 건의 매물 목록. 열 필터를 받지 않는 대신 공연(과 선택적으로
     * 회차·좌석 등급)을 범위로 삼고, 선별·정렬은 {@link #search}와 같은 SQL을 탄다. 커서는 정렬
     * 키만 담으므로 다음 페이지도 같은 회차·등급을 다시 실어 보내야 같은 목록이 이어진다.
     */
    public SearchResponse.ListingPage browseByPerformance(
            long performanceId, Long sessionId, String seatGrade, String cursor, int limit) {
        PriceCursorCodec.Cursor decoded = cursors.decode(cursor);
        var hits = repository.browse(performanceId, sessionId, seatGrade, decoded, limit, Instant.now());
        boolean hasNext = hits.size() > limit;
        var visible = hits.subList(0, Math.min(hits.size(), limit));
        String next = null;
        if (hasNext) {
            var last = visible.getLast();
            next = cursors.encode(new PriceCursorCodec.Cursor(
                    last.listing().unitPrice(), last.reviewScore(), last.listing().listingId()));
        }
        return new SearchResponse.ListingPage(visible.stream().map(SearchRepository.Hit::listing).toList(), next, hasNext);
    }

    /** PERF-BROWSE-001: 공연 카드가 싣는 매물 집계. 키가 없는 공연은 구매 가능 매물이 0건이다. */
    public Map<Long, SearchResponse.ListingRollup> rollupByPerformance(Collection<Long> performanceIds) {
        return repository.rollupByPerformance(performanceIds, Instant.now());
    }

    public SearchResponse.FilterOptions options(SearchFilters filters) {
        Resolved resolved = resolve(filters, Instant.now(), repository::aggregateAll);
        var buckets = resolved.buckets();
        Map<String, List<?>> options = new LinkedHashMap<>();
        Map<LocalDate, Long> dates = new LinkedHashMap<>();
        Map<String, Long> times = new LinkedHashMap<>();
        for (Bucket b : buckets.get(Facet.DATETIME)) {
            dates.merge((LocalDate) b.value(), b.count(), Long::sum);
            times.merge(b.qualifier(), b.count(), Long::sum);
        }
        options.put("dates", dates.entrySet().stream().map(e -> new Option(e.getKey(), DATE_LABEL.format(e.getKey()), e.getValue())).toList());
        options.put("timeSlots", List.of("MORNING", "AFTERNOON", "EVENING").stream().filter(times::containsKey)
                .map(t -> new Option(t, switch (t) {
                    case "MORNING" -> "오전 공연";
                    case "AFTERNOON" -> "낮 공연";
                    default -> "저녁 공연";
                }, times.get(t))).toList());
        options.put("seatGrades", buckets.get(Facet.SEAT).stream().map(b -> new SearchResponse.SeatGrade(
                b.qualifier(), (String) b.value(), ("RESERVED".equals(b.qualifier()) ? "지정석 " : "") + b.value(), b.count())).toList());
        if (!resolved.filters().standingOnly()) {
            options.put("floors", buckets.get(Facet.FLOOR).stream()
                    .map(b -> floorOption((Integer) b.value(), b.count())).toList());
        }
        options.put("zones", buckets.get(Facet.ZONE).stream().map(b -> new Option(b.value(), b.value().toString(), b.count())).toList());
        options.put("quantities", buckets.get(Facet.QUANTITY).stream().map(b -> new Option(b.value(), b.value() + "매", b.count())).toList());
        options.put("deliveryMethods", buckets.get(Facet.DELIVERY).stream().map(b -> new Option(b.value(), switch (b.value().toString()) {
            case "PIN" -> "PIN";
            case "ONSITE" -> "현장";
            case "SHIPPING" -> "배송";
            default -> "기타";
        }, b.count())).toList());
        // SRCH-FLT-010: 라벨은 값과 같다 — 적재 문자열이 이미 사람이 읽는 한국어다.
        options.put("genres", buckets.get(Facet.GENRE).stream()
                .map(b -> new Option(b.value(), b.value().toString(), b.count())).toList());
        // 수량 자기 제외 집계에서 선택 수량만 합하면 전체 조건 COUNT와 같아 추가 쿼리가 없다.
        long total = buckets.get(Facet.QUANTITY).stream()
                .filter(b -> resolved.filters().quantity() == null || resolved.filters().quantity().equals(b.value()))
                .mapToLong(Bucket::count).sum();
        return new SearchResponse.FilterOptions(total, options, resolved.cleared(), resolved.filters());
    }

    /** {@code aggregate}는 적어도 고른 값이 있는 축을 세야 한다. 그 축만 보고 사라진 값을 가린다. */
    private Resolved resolve(SearchFilters original, Instant now,
            BiFunction<SearchFilters, Instant, Map<Facet, List<Bucket>>> aggregate) {
        List<ClearedSelection> cleared = new ArrayList<>();
        SearchFilters filters = original;
        // 스탠딩만 고른 조회에서 층은 조건으로 쓰지 않는다(§4.3). 유령 옵션이 아니라 구조적 제거이므로
        // 집계를 보기 전에 떼어내고, 아래 유령 판정에서는 세지 않는다.
        if (filters.standingOnly() && !filters.floors().isEmpty()) {
            filters.floors().forEach(v -> cleared.add(new ClearedSelection("floors", v)));
            filters = filters.withoutFloors();
        }
        while (true) {
            Map<Facet, List<Bucket>> buckets = aggregate.apply(filters, now);
            List<ClearedSelection> round = new ArrayList<>();
            SearchFilters next = clearMissing(filters, buckets, round);
            // 한 회차에 두 축 이상이 동시에 사라지면 그것은 값이 사라진 것이 아니라 이 조합에 매물이
            // 없는 것이다. 자기 제외 집계는 교집합이 0이면 모든 축에서 비므로, 그대로 해제하면 조건
            // 일곱 개를 건 요청이 조건과 무관한 전체 목록을 답으로 받는다. SRCH-OPT-005는 고른 값의
            // 마지막 매물이 팔린 경우를 위한 규칙이고, 그 목적은 원인 모를 0건을 없애는 것이다 —
            // 전체 목록을 내놓는 것은 그 목적을 달성하지 못하고 더 나쁘다. 0건으로 답한다.
            if (ghostAxes(round) > 1) {
                return new Resolved(filters, buckets, List.copyOf(cleared));
            }
            if (filters.equals(next)) {
                return new Resolved(filters, buckets, List.copyOf(cleared));
            }
            cleared.addAll(round);
            // 조건은 제거만 한다. 반복마다 적어도 한 선택값이 줄어 유한 번에 종료한다.
            filters = next;
        }
    }

    /**
     * 이번 회차에 사라진 값이 걸쳐 있는 조건 축의 수. {@code dateFrom}·{@code dateTo}는 날짜 범위
     * 하나이므로 함께 빠져도 한 축이다(§4.3).
     */
    private static long ghostAxes(List<ClearedSelection> round) {
        return round.stream().map(ClearedSelection::filter)
                .map(name -> name.startsWith("date") ? "dates" : name).distinct().count();
    }

    private SearchFilters clearMissing(SearchFilters f, Map<Facet, List<Bucket>> b, List<ClearedSelection> cleared) {
        List<LocalDate> dates = b.get(Facet.DATETIME).stream().map(v -> (LocalDate) v.value()).toList();
        // 날짜는 개별 옵션의 정확 일치가 아니라 범위다. 경계 날짜에 회차가 없어도 범위 안 매물이 있으면 유지한다.
        boolean rangeExists = dates.stream().anyMatch(d -> (f.dateFrom() == null || !d.isBefore(f.dateFrom()))
                && (f.dateTo() == null || !d.isAfter(f.dateTo())));
        LocalDate from = keep("dateFrom", f.dateFrom(), rangeExists, cleared);
        LocalDate to = keep("dateTo", f.dateTo(), rangeExists, cleared);
        String time = keep("time", f.time(), b.get(Facet.DATETIME).stream().anyMatch(v -> v.qualifier().equals(f.time())), cleared);
        List<String> types = keepEach("seatTypes", f.seatTypes(), v -> b.get(Facet.SEAT).stream().anyMatch(x -> x.qualifier().equals(v)), cleared);
        List<String> grades = keepEach("seatGrades", f.seatGrades(), v -> contains(b.get(Facet.SEAT), v), cleared);
        List<Integer> floors = keepEach("floors", f.floors(), v -> contains(b.get(Facet.FLOOR), v), cleared);
        List<String> zones = keepEach("zones", f.zones(), v -> contains(b.get(Facet.ZONE), v), cleared);
        Integer quantity = keep("quantity", f.quantity(), contains(b.get(Facet.QUANTITY), f.quantity()), cleared);
        List<String> delivery = keepEach("deliveryMethods", f.deliveryMethods(), v -> contains(b.get(Facet.DELIVERY), v), cleared);
        List<String> genres = keepEach("genres", f.genres(), v -> contains(b.get(Facet.GENRE), v), cleared);
        return new SearchFilters(from, to, time, types, grades, floors, zones, f.maxFrontNumber(), quantity, f.adjacentOnly(),
                f.keyword(), delivery, genres, f.performanceIds(), f.maxUnitPrice(), f.viewerAge());
    }

    private static boolean contains(List<Bucket> buckets, Object value) {
        return buckets.stream().anyMatch(b -> b.value().equals(value));
    }

    private static <T> T keep(String field, T value, boolean exists, List<ClearedSelection> cleared) {
        if (value != null && !exists) {
            cleared.add(new ClearedSelection(field, value));
            return null;
        }
        return value;
    }

    private static <T> List<T> keepEach(String field, List<T> values, Predicate<T> exists, List<ClearedSelection> cleared) {
        return values.stream().filter(v -> keep(field, v, exists.test(v), cleared) != null).toList();
    }

    private record Resolved(SearchFilters filters, Map<Facet, List<Bucket>> buckets, List<ClearedSelection> cleared) {
    }

    private static Option floorOption(int floor, long count) {
        return new Option(floor, floorLabel(floor) + (floor < 0 ? " (B" + -floor + ")" : " (" + floor + "F)"), count);
    }

    /** 지하는 음수로 저장한다({@code LIST-REG-008}). 화면에는 티켓에 적힌 대로 "지하 1층"으로 보인다. */
    static String floorLabel(int floor) {
        return floor < 0 ? "지하 " + -floor + "층" : floor + "층";
    }
}
