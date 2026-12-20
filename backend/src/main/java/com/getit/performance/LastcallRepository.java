package com.getit.performance;

import com.getit.common.time.Kst;
import com.getit.common.time.Utc;
import com.getit.listing.ListingSql;
import com.getit.performance.dto.LastcallResponse;
import com.getit.search.SearchResponse;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 임박 공연 조회. {@code JdbcClient}를 쓰는 이유는 회차별 집계가 JPQL로 표현하기 어려운
 * 조건부 집계({@code MIN(CASE WHEN ...)})이고, 구매 가능 술어를 검색과 문자열로 공유해야
 * 하기 때문이다({@code PERF-LAST-005}).
 *
 * <p>{@code SearchRepository}에 넣지 않는다 — 이미 큰 파일이고 "검색"이 라스트콜 쿼리를
 * 소유하는 것은 경계가 맞지 않는다. 공유하는 것은 {@link ListingSql#AVAILABLE} 한 줄이다.
 */
@Repository
public class LastcallRepository {

    private final JdbcClient jdbc;

    public LastcallRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record SessionRow(long sessionId, long performanceId, Instant startsAt, String title,
            String genre, String venueName, String posterUrl) {
    }

    /**
     * 구매 가능 매물이 1건 이상인 회차를 시작시각 오름차순으로 돌려준다
     * ({@code PERF-LAST-001}, {@code PERF-LAST-002}).
     *
     * <p>정렬 키가 {@code (starts_at, id)}뿐인 이유는 {@code performance_session.id}가
     * 테이블 기본키라 전역 유일해서다. 공연 식별자를 타이브레이크에 더하지 않는다.
     *
     * @param toExclusive     끝 경계. {@code null}이면 상한 없음({@code PERF-LAST-003})
     * @param cursorStartsAt  {@code null}이면 첫 페이지
     * @param fetchSize       {@code limit + 1}을 넘긴다. 호출부가 다음 페이지 존재를 판단한다
     */
    public List<SessionRow> findSessions(Instant fromInclusive, Instant toExclusive,
            Instant cursorStartsAt, Long cursorId, int fetchSize) {
        String sql = """
                SELECT s.id AS session_id, s.performance_id AS performance_id, s.starts_at AS starts_at,
                  p.title AS title, p.genre AS genre, p.venue_name AS venue_name, p.poster_url AS poster_url
                FROM performance_session s
                JOIN performance p ON p.id = s.performance_id
                WHERE s.starts_at >= :fromInclusive
                  AND (:toExclusive IS NULL OR s.starts_at < :toExclusive)
                  AND (:cursorStartsAt IS NULL
                       OR s.starts_at > :cursorStartsAt
                       OR (s.starts_at = :cursorStartsAt AND s.id > :cursorId))
                  AND EXISTS (SELECT 1 FROM listing l WHERE l.session_id = s.id AND
                """ + ListingSql.AVAILABLE + """
                )
                ORDER BY s.starts_at ASC, s.id ASC
                LIMIT :fetchSize
                """;
        return jdbc.sql(sql)
                .param("fromInclusive", Utc.toDb(fromInclusive))
                .param("toExclusive", Utc.toDb(toExclusive))
                .param("cursorStartsAt", Utc.toDb(cursorStartsAt))
                .param("cursorId", cursorId)
                .param("fetchSize", fetchSize)
                .query((rs, rowNum) -> new SessionRow(
                        rs.getLong("session_id"),
                        rs.getLong("performance_id"),
                        Utc.fromDb(rs, "starts_at"),
                        rs.getString("title"),
                        rs.getString("genre"),
                        rs.getString("venue_name"),
                        rs.getString("poster_url")))
                .list();
    }

    /**
     * 회차 집계와 그 회차의 최대 할인율. 할인율은 매물마다 조회 시각의 유효단가로 계산해
     * 최댓값을 취한다 — 화면이 한 시각 구간 안의 카드를 이 값으로 정렬한다. 금액이 아니라
     * 비율인 이유는 정가가 싼 소극장이 금액순에서 늘 앞에 오기 때문이다.
     */
    public record SessionRollup(SearchResponse.ListingRollup listings, int maxDiscountRate) {
        static final SessionRollup EMPTY = new SessionRollup(SearchResponse.ListingRollup.EMPTY, 0);
    }

    /**
     * 회차별 매물 집계({@code PERF-LAST-005}). 술어와 집계식이
     * {@code SearchRepository#rollupByPerformance}와 같으므로 한 공연의 회차별 건수 합은
     * 그 공연의 건수와 같고, 회차별 {@code lowest_unit_price}의 최솟값은 그 공연의 값과 같다.
     * 매물이 0건인 회차는 키가 없다.
     */
    public Map<Long, SessionRollup> rollupBySession(Collection<Long> sessionIds, Instant now) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        String sql = """
                SELECT l.session_id AS session_id,
                  COUNT(*) AS available_count,
                  MIN(CASE WHEN l.type = 'NORMAL' THEN l.price END) AS lowest_normal_price,
                  SUM(CASE WHEN l.type = 'DUTCH' THEN 1 ELSE 0 END) AS dutch_count,
                  MIN(""" + ListingSql.UNIT_PRICE + """
                ) AS lowest_unit_price,
                  MAX(""" + ListingSql.DISCOUNT_RATE + """
                ) AS max_discount_rate
                FROM listing l
                LEFT JOIN listing_dutch d ON d.listing_id = l.id
                WHERE l.session_id IN (:sessionIds) AND
                """ + ListingSql.AVAILABLE + " GROUP BY l.session_id";
        Map<Long, SessionRollup> result = new LinkedHashMap<>();
        jdbc.sql(sql).param("sessionIds", sessionIds).param("now", Utc.toDb(now))
                .query((rs, rowNum) -> Map.entry(rs.getLong("session_id"), new SessionRollup(
                        new SearchResponse.ListingRollup(rs.getLong("available_count"),
                                rs.getObject("lowest_normal_price", Integer.class),
                                rs.getLong("dutch_count"),
                                rs.getObject("lowest_unit_price", Integer.class)),
                        rs.getInt("max_discount_rate"))))
                .list()
                .forEach(row -> result.put(row.getKey(), row.getValue()));
        return result;
    }

    /**
     * 공연별 조회 회원 수. 창과 세는 방식은 인기 순위({@code PERF-VIEW-002})와 같다 — 한 회원이
     * 몇 번을 보든 1이다. 조회가 없는 공연은 키가 없다.
     *
     * <p>세는 축이 회차가 아니라 공연인 이유는 조회 기록이 공연 상세에서 남기 때문이다
     * ({@code PERF-VIEW-001}). 같은 공연의 회차는 같은 값을 받는다.
     */
    public Map<Long, Long> viewerCountByPerformance(Collection<Long> performanceIds, Instant since) {
        if (performanceIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> result = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT performance_id, COUNT(DISTINCT user_id) AS viewer_count
                        FROM performance_view
                        WHERE performance_id IN (:performanceIds) AND viewed_at >= :since
                        GROUP BY performance_id
                        """)
                .param("performanceIds", performanceIds)
                .param("since", Utc.toDb(since))
                .query((rs, rowNum) -> Map.entry(rs.getLong("performance_id"), rs.getLong("viewer_count")))
                .list()
                .forEach(row -> result.put(row.getKey(), row.getValue()));
        return result;
    }

    /**
     * KST 날짜별 distinct 회차 수({@code PERF-LAST-007}). 회차가 0건인 날짜는 행이 없다.
     *
     * <p>KST 오프셋을 애플리케이션이 초로 계산해 바인딩한다. DB 세션 타임존에 의존하지
     * 않는 것은 {@code SearchRepository}가 시간대 버킷을 만드는 방식과 같다.
     */
    public List<LastcallResponse.Day> countByKstDate(Instant fromInclusive, Instant toExclusive) {
        long kstOffsetSeconds = Kst.ZONE.getRules().getOffset(fromInclusive).getTotalSeconds();
        String sql = """
                SELECT DATE(TIMESTAMPADD(SECOND, :kstOffset, s.starts_at)) AS kst_date,
                  COUNT(DISTINCT s.id) AS session_count
                FROM performance_session s
                WHERE s.starts_at >= :fromInclusive AND s.starts_at < :toExclusive
                  AND EXISTS (SELECT 1 FROM listing l WHERE l.session_id = s.id AND
                """ + ListingSql.AVAILABLE + """
                )
                GROUP BY kst_date
                ORDER BY kst_date ASC
                """;
        return jdbc.sql(sql)
                .param("kstOffset", kstOffsetSeconds)
                .param("fromInclusive", Utc.toDb(fromInclusive))
                .param("toExclusive", Utc.toDb(toExclusive))
                .query((rs, rowNum) -> new LastcallResponse.Day(
                        rs.getDate("kst_date").toLocalDate().toString(),
                        rs.getLong("session_count")))
                .list();
    }
}
