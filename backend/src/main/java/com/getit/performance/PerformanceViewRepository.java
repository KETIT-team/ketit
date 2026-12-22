package com.getit.performance;

import com.getit.common.page.Cursor;
import com.getit.common.time.Utc;
import com.getit.listing.ListingSql;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 조회 기록과 인기 순위. 계약의 정본은 `PERF-VIEW-001`·`PERF-VIEW-002`다.
 *
 * <p>순위 쿼리의 유효단가는 {@link ListingSql#UNIT_PRICE}다 — 검색·공연 목록·임박 공연과 같은
 * 식이다. 예전에는 이 파일과 {@code SearchRepository}가 같은 수식을 각자 적고 있었는데, 공연
 * 카드가 모두 이 값을 적게 되면서(`PERF-BROWSE-001`) 네 곳이 되어 한 곳으로 모았다.
 */
@Repository
public class PerformanceViewRepository {

    /** 더치 매물의 조회 시점 단가. `listing-api.md` §2.3. */
    private static final String UNIT_PRICE = ListingSql.UNIT_PRICE;

    private final JdbcClient jdbc;

    public PerformanceViewRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 같은 회원·공연을 이 시각 이후에 이미 봤는가. 한 시간 창 중복 판정에 쓴다. */
    boolean viewedSince(long userId, long performanceId, Instant since) {
        Integer count = jdbc.sql("""
                        SELECT COUNT(*) FROM performance_view
                        WHERE user_id = :userId AND performance_id = :performanceId AND viewed_at >= :since
                        """)
                .param("userId", userId)
                .param("performanceId", performanceId)
                .param("since", Utc.toDb(since))
                .query(Integer.class)
                .single();
        return count > 0;
    }

    /**
     * 최근 조회가 많은 공연. **거래 가능한 매물이 있는 공연만** 담는다(`PERF-VIEW-002`) —
     * 조회가 많아도 살 수 없으면 목록이 쓸모없다. {@code genre}가 {@code null}이면 전체를
     * 대상으로 한다(`PERF-VIEW-005`).
     *
     * <p>순위에 오를 공연을 먼저 {@code limit}개로 자르고, 매물은 그 공연들 것만 센다. 전체
     * 매물을 공연별로 센 뒤 자르면 결과에 나오지 않을 공연까지 매번 다 읽는다. 거래 가능 여부와
     * 장르는 자르기 <b>전에</b> 거른다 — 뒤에 거르면 자리가 비어 {@code limit}보다 적게 나온다.
     *
     * <p>조회 집계와 매물 집계는 따로 묶는다. 한 쿼리에서 두 축을 같이 세면 조회 수가 매물
     * 수만큼 부풀려진다.
     *
     * <p>{@code JdbcClient}는 명명 파라미터라 조건부 필터는 SQL 문자열 분기가 되고, 분기하지
     * 않은 문자열에는 {@code genre} 파라미터를 바인딩하지 않는다.
     *
     * <p>{@code dutch_listing_count}·{@code lowest_normal_price} 식은
     * {@code com.getit.search.SearchRepository#rollupByPerformance}와 같다 —
     * {@code GET /api/performances}가 같은 이름으로 돌려주는 값과 어긋나면 화면마다 매물 수가
     * 달라진다.
     *
     * <p>적격 매물 판정과 집계에서 <b>지난 회차를 직접 뺀다</b>({@code s.starts_at > :now}). 그 매물은
     * {@code LIST-STATE-008}에 따라 스케줄러가 {@code deleted_at}을 채워 빼 주지만, 스케줄러는
     * 60초 주기라 그 사이에 이미 시작한 공연이 순위에 남고 스케줄러가 멈추면 계속 남는다.
     * {@code PERF-VIEW-002}가 말하는 것은 "<b>지금</b> 거래 가능한 매물"이므로 조회 시점에 직접
     * 확인한다 — 홈 더치({@code HomeDutchRepository})·신규 티켓({@code RecentListingRepository})이
     * 이미 같은 조건을 직접 본다.
     */
    List<PopularRow> popular(Instant since, Instant now, int limit, String genre) {
        String genreFilter = genre == null ? "" : " AND p.genre = :genre";
        var spec = jdbc.sql("""
                        SELECT p.id AS performance_id, p.title, p.genre, p.venue_name, p.poster_url,
                               p.starts_on, p.ends_on,
                               top.viewer_count, a.listing_count, a.dutch_listing_count,
                               a.lowest_normal_price, a.lowest_unit_price
                        FROM (SELECT v.performance_id, v.viewer_count
                              FROM (SELECT performance_id, COUNT(DISTINCT user_id) AS viewer_count
                                    FROM performance_view
                                    WHERE viewed_at >= :since
                                    GROUP BY performance_id) v
                              JOIN performance p ON p.id = v.performance_id
                              WHERE EXISTS (SELECT 1 FROM performance_session s
                                            JOIN listing l ON l.session_id = s.id
                                            WHERE s.performance_id = v.performance_id AND s.starts_at > :now
                                              AND %1$s)%2$s
                              ORDER BY v.viewer_count DESC, v.performance_id ASC
                              LIMIT :limit) top
                        JOIN performance p ON p.id = top.performance_id
                        JOIN LATERAL (SELECT COUNT(*) AS listing_count,
                                             SUM(CASE WHEN l.type = 'DUTCH' THEN 1 ELSE 0 END) AS dutch_listing_count,
                                             MIN(CASE WHEN l.type = 'NORMAL' THEN l.price END) AS lowest_normal_price,
                                             MIN(%3$s) AS lowest_unit_price
                                      FROM performance_session s
                                      JOIN listing l ON l.session_id = s.id
                                      LEFT JOIN listing_dutch d ON d.listing_id = l.id
                                      WHERE s.performance_id = top.performance_id AND s.starts_at > :now
                                        AND %1$s) a
                        ORDER BY top.viewer_count DESC, p.id ASC
                        """.formatted(ListingSql.AVAILABLE, genreFilter, UNIT_PRICE))
                .param("since", Utc.toDb(since))
                .param("now", Utc.toDb(now))
                .param("limit", limit);
        if (genre != null) {
            spec = spec.param("genre", genre);
        }
        return spec.query((rs, rowNum) -> new PopularRow(rs.getLong("performance_id"), rs.getString("title"),
                        rs.getString("genre"), rs.getString("venue_name"), rs.getString("poster_url"),
                        rs.getObject("starts_on", LocalDate.class), rs.getObject("ends_on", LocalDate.class),
                        rs.getLong("viewer_count"), rs.getLong("listing_count"), rs.getLong("dutch_listing_count"),
                        rs.getObject("lowest_normal_price", Integer.class), rs.getInt("lowest_unit_price")))
                .list();
    }

    /**
     * 인기 순위에 오른 공연이 있는 장르와 그 공연 수({@code PERF-VIEW-006}).
     *
     * <p><b>{@link #popular}와 같은 술어를 쓴다.</b> 홈의 장르 탭이 이 목록으로 만들어지므로,
     * 조건이 조금이라도 다르면 "탭은 있는데 눌러도 빈 화면"이 생긴다 — 실제로 탭이
     * {@code PERF-BROWSE-003}(거래 가능한 매물이 있는 공연 수)으로 만들어져 있어서, 매물은
     * 있지만 24시간 안에 아무도 보지 않은 장르가 늘 빈 결과를 냈다.
     *
     * <p>세는 것은 <b>공연 수</b>다({@code GenreListResponse}와 같은 단위). 순위의 정렬 축인
     * 조회한 회원 수가 아니다 — 이 목록은 순서를 만들지 않고 "무엇을 누를 수 있는가"만 말한다.
     */
    List<GenreCount> popularGenres(Instant since, Instant now) {
        return jdbc.sql("""
                        SELECT p.genre AS genre, COUNT(DISTINCT p.id) AS performance_count
                        FROM (SELECT performance_id
                              FROM performance_view
                              WHERE viewed_at >= :since
                              GROUP BY performance_id) v
                        JOIN performance p ON p.id = v.performance_id
                        JOIN (SELECT s.performance_id
                              FROM listing l
                              JOIN performance_session s ON s.id = l.session_id
                              WHERE l.status = 'AVAILABLE' AND l.deleted_at IS NULL AND s.starts_at > :now
                              GROUP BY s.performance_id) a ON a.performance_id = p.id
                        WHERE p.genre IS NOT NULL AND p.genre <> ''
                        GROUP BY p.genre
                        ORDER BY COUNT(DISTINCT p.id) DESC, p.genre ASC
                        """)
                .param("since", Utc.toDb(since))
                .param("now", Utc.toDb(now))
                .query((rs, rowNum) -> new GenreCount(rs.getString("genre"), rs.getLong("performance_count")))
                .list();
    }

    /** 장르 한 줄. {@code GenreListResponse.Item}과 같은 단위(공연 수)다. */
    public record GenreCount(String genre, long performanceCount) {
    }

    /**
     * 본인이 최근에 본 공연({@code PERF-VIEW-004}).
     *
     * <p>한 시간 창 때문에 같은 공연의 행이 여럿 생기므로({@code PERF-VIEW-001}) 공연마다
     * 가장 최근 시각만 남겨 접는다 — 같은 공연이 세 번 나오는 목록은 "최근 본" 목록이 아니다.
     *
     * <p>{@code ix_view_dedup (user_id, performance_id, viewed_at)}을 그대로 탄다. 이 조회를
     * 위해 테이블이나 인덱스를 새로 두지 않는 근거다.
     *
     * <p>{@code after}가 {@code null}이면 첫 페이지다. 커서는 앞 페이지 마지막 줄의
     * {@code (viewed_at, performance_id)}다({@code PERF-VIEW-007}).
     *
     * <p>회원이 목록에서 지운 공연은 접기 <b>전에</b> 뺀다({@code PERF-VIEW-008}). 페이지를 자른
     * 뒤에 거르면 페이지가 짧아지고, 커서가 걸리는 {@code (viewed_at, performance_id)}는 그대로라
     * 순회 중에 지워도 다음 페이지가 겹치거나 건너뛰지 않는다.
     */
    List<ViewedRow> recentlyViewed(long userId, Cursor after, int limit) {
        // 커서 조건은 접은 뒤의 값(MAX(viewed_at))에 걸어야 하므로 WHERE가 아니라 HAVING이다.
        // WHERE viewed_at < :at으로 자르면 커서 뒤에 본 적도 있는 공연이 옛 시각으로 다시 나온다.
        String having = after == null ? "" : """
                HAVING MAX(viewed_at) < :viewedAt
                    OR (MAX(viewed_at) = :viewedAt AND performance_id < :performanceId)
                """;
        var spec = jdbc.sql("""
                        SELECT performance_id, MAX(viewed_at) AS viewed_at
                        FROM performance_view v
                        WHERE v.user_id = :userId
                          AND NOT EXISTS (SELECT 1 FROM performance_view_hide h
                                          WHERE h.user_id = v.user_id AND h.performance_id = v.performance_id)
                        GROUP BY performance_id
                        %s
                        ORDER BY viewed_at DESC, performance_id DESC
                        LIMIT :limit
                        """.formatted(having))
                .param("userId", userId)
                .param("limit", limit);
        if (after != null) {
            spec = spec.param("viewedAt", Utc.toDb(after.createdAt())).param("performanceId", after.id());
        }
        return spec.query((rs, rowNum) -> new ViewedRow(rs.getLong("performance_id"), Utc.fromDb(rs, "viewed_at")))
                .list();
    }

    /**
     * 최근 본 목록에서 그 공연을 지운다({@code PERF-VIEW-008}). 조회 기록은 건드리지 않는다.
     *
     * <p>본 적이 없는 공연(없는 공연 포함)은 아무것도 쓰지 않는다 — 지울 줄이 없으니 결과가
     * 요청과 같다. 이미 지웠으면 시각만 새로 쓴다.
     */
    void hide(long userId, long performanceId, Instant now) {
        jdbc.sql("""
                        INSERT INTO performance_view_hide (user_id, performance_id, hidden_at)
                        SELECT :userId, :performanceId, :now FROM DUAL
                        WHERE EXISTS (SELECT 1 FROM performance_view
                                      WHERE user_id = :userId AND performance_id = :performanceId)
                        ON DUPLICATE KEY UPDATE hidden_at = :now
                        """)
                .param("userId", userId)
                .param("performanceId", performanceId)
                .param("now", Utc.toDb(now))
                .update();
    }

    /** 최근 본 목록을 전부 지운다({@code PERF-VIEW-008}). 본 공연마다 한 줄씩 쓴다. */
    void hideAll(long userId, Instant now) {
        jdbc.sql("""
                        INSERT INTO performance_view_hide (user_id, performance_id, hidden_at)
                        SELECT DISTINCT :userId, performance_id, :now FROM performance_view
                        WHERE user_id = :userId
                        ON DUPLICATE KEY UPDATE hidden_at = :now
                        """)
                .param("userId", userId)
                .param("now", Utc.toDb(now))
                .update();
    }

    /**
     * 그 공연을 다시 봤으니 목록에 되돌린다({@code PERF-VIEW-008}). 한 시간 창 안의 재조회는
     * 조회 행을 만들지 않으므로({@code PERF-VIEW-001}) 조회 시각으로 판정하지 않고 표시를 지운다.
     */
    void unhide(long userId, long performanceId) {
        jdbc.sql("DELETE FROM performance_view_hide WHERE user_id = :userId AND performance_id = :performanceId")
                .param("userId", userId)
                .param("performanceId", performanceId)
                .update();
    }

    /** 최근 본 공연 한 줄. 공연 정보는 호출자가 카탈로그에서 채운다. */
    public record ViewedRow(long performanceId, Instant viewedAt) {
    }

    /** 순위 한 줄. 화면이 쓰는 값만 담는다. */
    public record PopularRow(long performanceId, String title, String genre, String venueName, String posterUrl,
            LocalDate startsOn, LocalDate endsOn, long viewerCount, long listingCount, long dutchListingCount,
            Integer lowestNormalPrice, int lowestUnitPrice) {
    }
}
