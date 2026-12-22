package com.getit.search;

import com.getit.common.page.PriceCursorCodec;
import com.getit.common.time.Kst;
import com.getit.common.time.Utc;
import com.getit.listing.ListingSql;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** 공개 컬럼만 투영한다. 검색·집계는 동일한 WHERE 생성기를 사용한다. */
@Repository
public class SearchRepository {
    enum Facet { DATETIME, SEAT, FLOOR, ZONE, QUANTITY, DELIVERY, GENRE }

    record Bucket(Object value, String qualifier, long count) {
    }

    record Hit(SearchResponse.Listing listing, BigDecimal reviewScore) {
    }

    /**
     * SRCH-FLT-006: 구매 가능 매물의 술어. 검색·옵션 집계·공연별 매물 목록·공연 카드 집계가
     * 모두 이 상수를 쓴다. 문자열을 옮겨 적으면 한쪽만 고쳐져 공연 카드의 건수와 실제 목록이
     * 어긋난다(PERF-BROWSE-001).
     */
    static final String AVAILABLE = ListingSql.AVAILABLE;

    private static final String FROM = """
             FROM listing l
             JOIN performance_session s ON s.id = l.session_id
             JOIN performance p ON p.id = s.performance_id
             LEFT JOIN listing_dutch d ON d.listing_id = l.id
            """;
    // 시각대는 애플리케이션이 해석해 오프셋으로 바인딩한다. DB 세션 타임존에 의존하지 않는다.
    private static final String LOCAL_START = "TIMESTAMPADD(SECOND, :kstOffset, s.starts_at)";
    private static final String TIME_SLOT = "CASE WHEN HOUR(" + LOCAL_START + ") < 12 THEN 'MORNING' "
            + "WHEN HOUR(" + LOCAL_START + ") < 18 THEN 'AFTERNOON' ELSE 'EVENING' END";
    private static final String PRICE = ListingSql.UNIT_PRICE;
    private static final Pattern SESSION_ALIAS = Pattern.compile("\\bs\\.");
    private static final Pattern PERFORMANCE_ALIAS = Pattern.compile("\\bp\\.");
    private static final Pattern DUTCH_ALIAS = Pattern.compile("\\bd\\.");

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public SearchRepository(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** SRCH-BOT-022: 조건을 통과한 매물이 있는 공연. 주제 판정의 범위다. */
    List<Long> performanceIds(SearchFilters filters, Instant now) {
        Conditions c = conditions(filters, null, now);
        c.params().put("now", Utc.toDb(now));
        return jdbc.sql("SELECT DISTINCT p.id" + FROM + c.sql()).params(c.params()).query(Long.class).list();
    }

    List<Hit> search(SearchFilters filters, PriceCursorCodec.Cursor cursor, int limit, Instant now) {
        return page(conditions(filters, null, now), cursor, limit, now);
    }

    /**
     * PERF-BROWSE-002: 공연 한 건의 매물 목록. 열 필터는 걸지 않고 공연(과 선택적으로 회차)만
     * 범위로 삼되, 선별과 정렬은 {@link #search}와 같은 SQL을 탄다.
     */
    List<Hit> browse(long performanceId, Long sessionId, String seatGrade, PriceCursorCodec.Cursor cursor, int limit, Instant now) {
        List<String> predicates = new ArrayList<>(List.of(AVAILABLE, "s.performance_id = :performanceId"));
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("performanceId", performanceId);
        if (sessionId != null) {
            predicates.add("l.session_id = :sessionId");
            params.put("sessionId", sessionId);
        }
        if (seatGrade != null) {
            // 검색의 seatGrades와 같은 이진 비교다 — 기본 콜레이션은 `vip`를 `VIP`로 읽는다.
            predicates.add("l.seat_grade COLLATE utf8mb4_0900_bin = :seatGrade");
            params.put("seatGrade", seatGrade);
        }
        return page(new Conditions(" WHERE " + String.join(" AND ", predicates), params), cursor, limit, now);
    }

    private List<Hit> page(Conditions c, PriceCursorCodec.Cursor cursor, int limit, Instant now) {
        String sql = """
                SELECT result.* FROM (
                SELECT l.id, l.type, p.id AS performance_id, p.title, p.genre, l.session_id, s.starts_at,
                  p.venue_name, l.seat_type, l.seat_grade, l.floor, l.zone, l.row_no, l.quantity,
                  l.seller_attested_adjacent, l.delivery, l.face_value, l.negotiable, l.status,
                  l.version, l.created_at, u.review_score,
                """ + PRICE + " AS unit_price " + FROM
                + " JOIN `user` u ON u.id = l.seller_id "
                + c.sql() + ") result WHERE 1 = 1 ";
        c.params().put("now", Utc.toDb(now));
        if (cursor != null) {
            sql += """
                     AND (unit_price > :cursorPrice OR (unit_price = :cursorPrice AND
                       (COALESCE(review_score, -1) < :cursorScore OR
                        (COALESCE(review_score, -1) = :cursorScore AND id > :cursorId))))
                    """;
            c.params().put("cursorPrice", cursor.unitPrice());
            c.params().put("cursorScore", cursor.reviewScore() == null ? BigDecimal.valueOf(-1) : cursor.reviewScore());
            c.params().put("cursorId", cursor.id());
        }
        sql += " ORDER BY unit_price ASC, review_score DESC, id ASC LIMIT :pageSize";
        c.params().put("pageSize", limit + 1);
        return jdbc.sql(sql).params(c.params()).query((rs, rowNum) -> new Hit(listing(rs), rs.getBigDecimal("review_score"))).list();
    }

    /**
     * PERF-BROWSE-001: 공연 id 묶음의 매물 집계. 매물이 한 건도 없는 공연은 결과에 키가 없다 —
     * 호출자가 0건으로 읽는다.
     */
    Map<Long, SearchResponse.ListingRollup> rollupByPerformance(Collection<Long> performanceIds, Instant now) {
        if (performanceIds.isEmpty()) {
            return Map.of();
        }
        String sql = """
                SELECT s.performance_id AS performance_id,
                  COUNT(*) AS available_count,
                  MIN(CASE WHEN l.type = 'NORMAL' THEN l.price END) AS lowest_normal_price,
                  SUM(CASE WHEN l.type = 'DUTCH' THEN 1 ELSE 0 END) AS dutch_count,
                  MIN(""" + PRICE + """
                ) AS lowest_unit_price
                FROM listing l
                JOIN performance_session s ON s.id = l.session_id
                LEFT JOIN listing_dutch d ON d.listing_id = l.id
                WHERE s.performance_id IN (:performanceIds) AND
                """ + AVAILABLE + " GROUP BY s.performance_id";
        Map<Long, SearchResponse.ListingRollup> result = new LinkedHashMap<>();
        for (Map.Entry<Long, SearchResponse.ListingRollup> row : jdbc.sql(sql).param("performanceIds", performanceIds)
                .param("now", Utc.toDb(now))
                .query((rs, rowNum) -> Map.entry(rs.getLong("performance_id"),
                        new SearchResponse.ListingRollup(rs.getLong("available_count"),
                                rs.getObject("lowest_normal_price", Integer.class),
                                rs.getLong("dutch_count"),
                                rs.getObject("lowest_unit_price", Integer.class))))
                .list()) {
            result.put(row.getKey(), row.getValue());
        }
        return result;
    }

    /** SRCH-OPT-002: 드롭다운에 보여 줄 모든 축의 옵션과 건수. */
    Map<Facet, List<Bucket>> aggregateAll(SearchFilters filters, Instant now) {
        return aggregate(filters, now, facet -> facet != Facet.FLOOR || !filters.standingOnly());
    }

    /**
     * SRCH-OPT-005: 고른 값이 있는 축만 센다. 목록 조회는 그 값이 아직 있는지만 확인하므로,
     * 고르지 않은 축은 세어도 쓰지 않는다.
     */
    Map<Facet, List<Bucket>> aggregateSelected(SearchFilters f, Instant now) {
        return aggregate(f, now, facet -> switch (facet) {
            case DATETIME -> f.dateFrom() != null || f.dateTo() != null || f.time() != null;
            case SEAT -> !f.seatTypes().isEmpty() || !f.seatGrades().isEmpty();
            case FLOOR -> !f.floors().isEmpty() && !f.standingOnly();
            case ZONE -> !f.zones().isEmpty();
            case QUANTITY -> f.quantity() != null;
            case DELIVERY -> !f.deliveryMethods().isEmpty();
            case GENRE -> !f.genres().isEmpty();
        });
    }

    /** 세지 않은 축도 빈 목록으로 담는다. */
    private Map<Facet, List<Bucket>> aggregate(SearchFilters filters, Instant now, Predicate<Facet> needed) {
        Map<Facet, List<Bucket>> result = new EnumMap<>(Facet.class);
        for (Facet facet : Facet.values()) {
            result.put(facet, needed.test(facet) ? aggregate(filters, facet, now) : List.of());
        }
        return result;
    }

    private List<Bucket> aggregate(SearchFilters filters, Facet facet, Instant now) {
        Conditions c = conditions(filters, facet, now);
        String value = switch (facet) {
            case DATETIME -> "DATE(" + LOCAL_START + ")";
            case SEAT -> "l.seat_grade COLLATE utf8mb4_0900_bin";
            case FLOOR -> "l.floor";
            case ZONE -> "l.zone COLLATE utf8mb4_0900_bin";
            case QUANTITY -> "l.quantity";
            case DELIVERY -> "delivery_option.value";
            case GENRE -> "p.genre COLLATE utf8mb4_0900_bin";
        };
        String qualifier = switch (facet) {
            case DATETIME -> TIME_SLOT;
            case SEAT -> "l.seat_type";
            default -> "'ALL'";
        };
        String join = facet == Facet.DELIVERY
                ? " JOIN JSON_TABLE(l.delivery, '$[*]' COLUMNS (value VARCHAR(20) PATH '$')) delivery_option " : "";
        // 매물 하나가 여러 줄이 되는 축은 JSON 배열을 펼치는 거래방식뿐이다. 나머지는 줄 수가 곧 매물 수다.
        String count = facet == Facet.DELIVERY ? "COUNT(DISTINCT l.id)" : "COUNT(*)";
        String sql = "SELECT " + value + " AS value, " + qualifier + " AS qualifier, " + count + " AS count "
                + from(value + qualifier + c.sql()) + join + c.sql()
                + " AND " + value + " IS NOT NULL GROUP BY value, qualifier ORDER BY value, qualifier";
        return jdbc.sql(sql).params(c.params()).query((rs, rowNum) -> new Bucket(
                switch (facet) {
                    case DATETIME -> rs.getObject("value", LocalDate.class);
                    case FLOOR, QUANTITY -> rs.getInt("value");
                    default -> rs.getString("value");
                }, rs.getString("qualifier"), rs.getLong("count"))).list();
    }

    /**
     * 식이 쓰는 별칭의 표만 붙인 FROM 절. 회차·공연은 매물마다 반드시 하나고 더치 정보는 많아야
     * 하나라, 붙이지 않아도 줄 수가 같다. 빠뜨리면 MySQL이 모르는 컬럼이라며 바로 실패한다.
     */
    private static String from(String expressions) {
        boolean performance = PERFORMANCE_ALIAS.matcher(expressions).find();
        return " FROM listing l"
                + (performance || SESSION_ALIAS.matcher(expressions).find()
                        ? " JOIN performance_session s ON s.id = l.session_id" : "")
                + (performance ? " JOIN performance p ON p.id = s.performance_id" : "")
                + (DUTCH_ALIAS.matcher(expressions).find() ? " LEFT JOIN listing_dutch d ON d.listing_id = l.id" : "");
    }

    private Conditions conditions(SearchFilters f, Facet excluded, Instant now) {
        List<String> predicates = new ArrayList<>(List.of(AVAILABLE));
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("kstOffset", Kst.ZONE.getRules().getOffset(now).getTotalSeconds());
        if (excluded != Facet.DATETIME) {
            if (f.dateFrom() != null) {
                predicates.add("s.starts_at >= :dateFrom");
                params.put("dateFrom", Utc.toDb(f.dateFrom().atStartOfDay(Kst.ZONE).toInstant()));
            }
            if (f.dateTo() != null) {
                predicates.add("s.starts_at < :dateToExclusive");
                params.put("dateToExclusive", Utc.toDb(f.dateTo().plusDays(1).atStartOfDay(Kst.ZONE).toInstant()));
            }
            if (f.time() != null) {
                predicates.add("(" + TIME_SLOT + ") = :time");
                params.put("time", f.time());
            }
        }
        if (excluded != Facet.SEAT) {
            in(predicates, params, "l.seat_type", "seatTypes", f.seatTypes());
            in(predicates, params, "l.seat_grade COLLATE utf8mb4_0900_bin", "seatGrades", f.seatGrades());
        }
        if (excluded != Facet.FLOOR && !f.standingOnly()) {
            in(predicates, params, "l.floor", "floors", f.floors());
        }
        if (excluded != Facet.ZONE) {
            in(predicates, params, "l.zone COLLATE utf8mb4_0900_bin", "zones", f.zones());
        }
        if (excluded != Facet.QUANTITY && f.quantity() != null) {
            predicates.add("l.quantity = :quantity");
            params.put("quantity", f.quantity());
        }
        if (excluded != Facet.DELIVERY && !f.deliveryMethods().isEmpty()) {
            predicates.add("JSON_OVERLAPS(l.delivery, CAST(:deliveryMethods AS JSON))");
            params.put("deliveryMethods", mapper.writeValueAsString(f.deliveryMethods()));
        }
        if (excluded != Facet.GENRE) {
            // SRCH-FLT-010: 적재 문자열 완전 일치. IN이 NULL을 걸러 장르 미상 공연의 매물은 어떤 선택에도 안 걸린다.
            in(predicates, params, "p.genre COLLATE utf8mb4_0900_bin", "genres", f.genres());
        }
        // SRCH-FLT-011: 옵션 축이 아니므로 어떤 집계에서도 빼지 않는다 — 결과와 옵션 건수가 같은 기준을 쓴다.
        in(predicates, params, "p.id", "performanceIds", f.performanceIds());
        if (f.adjacentOnly()) {
            predicates.add("l.seat_type = 'RESERVED' AND l.seller_attested_adjacent = TRUE");
        }
        if (f.maxFrontNumber() != null) {
            String numbers = "CASE WHEN l.seat_type = 'RESERVED' THEN l.seat_numbers ELSE l.entry_no END";
            // 상한 이하인 원소 수가 전체 길이와 같아야 한다. 빈 배열·NULL 원소도 통과시키지 않는다.
            predicates.add("JSON_LENGTH(" + numbers + ") > 0 AND (SELECT COUNT(*) FROM JSON_TABLE("
                    + numbers + ", '$[*]' COLUMNS (number BIGINT PATH '$')) n WHERE n.number <= :maxFrontNumber) = JSON_LENGTH(" + numbers + ")");
            params.put("maxFrontNumber", f.maxFrontNumber());
        }
        if (f.maxUnitPrice() != null) {
            // SRCH-FLT-012: 정렬 키와 같은 조회 시각 유효단가. DUTCH는 지금 현재가로 비교한다.
            predicates.add("(" + PRICE + ") <= :maxUnitPrice");
            params.put("maxUnitPrice", f.maxUnitPrice());
            params.put("now", Utc.toDb(now));
        }
        if (f.viewerAge() != null) {
            // SRCH-FLT-013: 관람연령을 모르는 공연(NULL)은 남긴다 — 확인된 제한만 건다.
            predicates.add("(p.min_age_months IS NULL OR p.min_age_months <= :viewerAgeMonths)");
            params.put("viewerAgeMonths", f.viewerAge() * 12L);
        }
        if (f.keyword() != null) {
            // SRCH-FLT-009: 공연명·공연장명·출연진·매물 설명.
            predicates.add("(p.title LIKE :keyword ESCAPE '!' OR p.venue_name LIKE :keyword ESCAPE '!'"
                    + " OR p.cast_names LIKE :keyword ESCAPE '!'"
                    + " OR l.description LIKE :keyword ESCAPE '!')");
            params.put("keyword", "%" + f.keyword().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        return new Conditions(" WHERE " + String.join(" AND ", predicates), params);
    }

    private static void in(List<String> predicates, Map<String, Object> params, String column, String key, List<?> values) {
        if (!values.isEmpty()) {
            predicates.add(column + " IN (:" + key + ")");
            params.put(key, values);
        }
    }

    private SearchResponse.Listing listing(ResultSet rs) throws SQLException {
        boolean standing = "STANDING".equals(rs.getString("seat_type"));
        return new SearchResponse.Listing(rs.getLong("id"), rs.getString("type"), rs.getLong("performance_id"),
                rs.getString("title"), rs.getString("genre"), rs.getLong("session_id"), Kst.at(Utc.fromDb(rs, "starts_at")),
                rs.getString("venue_name"), rs.getString("seat_type"), rs.getString("seat_grade"),
                standing ? null : rs.getObject("floor", Integer.class), standing ? null : rs.getString("zone"),
                standing ? null : rs.getString("row_no"), rs.getInt("quantity"), rs.getBoolean("seller_attested_adjacent"),
                mapper.readValue(rs.getString("delivery"), new TypeReference<List<String>>() { }),
                rs.getInt("unit_price"), rs.getInt("face_value"), rs.getBoolean("negotiable"), rs.getString("status"),
                rs.getInt("version"), Kst.at(Utc.fromDb(rs, "created_at")));
    }

    private record Conditions(String sql, Map<String, Object> params) {
    }
}
