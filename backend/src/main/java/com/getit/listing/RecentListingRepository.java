package com.getit.listing;

import com.getit.common.page.Cursor;
import com.getit.common.time.Utc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 홈 최신 매물 피드의 목록 projection. 정본은 listing-api.md {@code GET /api/home/recent-listings}와 {@code LIST-HOME-001}이다.
 *
 * <p>일반 매물과 더치 매물을 함께 등록 역순으로 담는다. 더치는 {@code LEFT JOIN}이라 일반 매물도 남지만,
 * 더치일 때만 {@code listing_dutch.started_at <= :now} 조건을 건다 — 시작 전 더치는 가격 하락이 아직
 * 시작하지 않았으므로, 담으면 카드가 아직 도래하지 않은 하락 일정의 {@code nextDropAt} 카운트다운과
 * 실제로는 내려가고 있지 않은 가격을 내려가는 중인 것처럼 보여주게 된다.
 */
@Repository
public class RecentListingRepository {

    private final JdbcClient jdbc;

    public RecentListingRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Row(long listingId, long performanceId, String performanceTitle, String posterUrl, long sessionId,
            Instant sessionStartsAt, String type, String seatType, String seatGrade, Integer floor, String zone,
            String rowNo, int quantity, int faceValue, Integer price, String status, Instant createdAt, ListingDutch dutch) {
    }

    /**
     * {@code AVAILABLE}, 숨김·영구 삭제 아님, 회차 시작 전인 매물(일반·더치 모두)을 등록 역순으로 {@code limit}개.
     * 시작하지 않은 더치 매물은 제외한다.
     *
     * <p>일반 매물의 {@code l.price}가 {@code NULL}인 행도 SQL에서 뺀다. 공개·비로그인 경로라 자바 쪽
     * null 검사로 개별 카드만 건너뛰는 대신, 애초에 선택되지 않게 해 한 행의 결함이 홈 전체를 500으로
     * 끌어내리지 않게 한다.
     */
    public List<Row> findRecent(Instant now, Cursor cursor, int limit, Long excludedSellerId) {
        String sql = """
                        SELECT l.id, p.id AS performance_id, p.title, p.poster_url, s.id AS session_id, s.starts_at,
                               l.type, l.seat_type, l.seat_grade, l.floor, l.zone, l.row_no, l.quantity, l.face_value,
                               l.price, l.status, l.created_at,
                               d.start_price, d.floor_price, d.step_amount, d.step_interval_min, d.step_interval_sec, d.started_at
                        FROM listing l
                        LEFT JOIN listing_dutch d ON d.listing_id = l.id
                        JOIN performance_session s ON s.id = l.session_id
                        JOIN performance p ON p.id = s.performance_id
                        WHERE l.status = 'AVAILABLE'
                          AND l.deleted_at IS NULL AND l.permanently_deleted_at IS NULL
                          AND s.starts_at > :now
                          AND (l.type <> 'DUTCH' OR d.started_at <= :now)
                          AND (l.type = 'DUTCH' OR l.price IS NOT NULL)
                        """;
        Map<String, Object> params = new HashMap<>();
        params.put("now", Utc.toDb(now));
        if (cursor != null) {
            // 등록 역순이라 부등호가 `<`다. 같은 `created_at`이 여럿일 수 있어 `id`가 타이브레이크다.
            sql += """
                     AND (l.created_at < :cursorCreatedAt
                          OR (l.created_at = :cursorCreatedAt AND l.id < :cursorId))
                    """;
            params.put("cursorCreatedAt", Utc.toDb(cursor.createdAt()));
            params.put("cursorId", cursor.id());
        }
        if (excludedSellerId != null) {
            sql += " AND l.seller_id <> :excludedSellerId ";
            params.put("excludedSellerId", excludedSellerId);
        }
        // 한 건 더 받아 다음 페이지가 있는지 본다. 그 한 건은 호출자가 잘라낸다.
        sql += " ORDER BY l.created_at DESC, l.id DESC LIMIT :pageSize";
        params.put("pageSize", limit + 1);
        return jdbc.sql(sql).params(params).query(this::map).list();
    }

    private Row map(ResultSet rs, int rowNum) throws SQLException {
        long listingId = rs.getLong("id");
        String type = rs.getString("type");
        ListingDutch dutch = Listing.TYPE_DUTCH.equals(type)
                ? ListingDutch.of(listingId, rs.getInt("start_price"), rs.getInt("floor_price"),
                        rs.getInt("step_amount"), rs.getInt("step_interval_min"), Utc.fromDb(rs, "started_at"), rs.getObject("step_interval_sec", Integer.class))
                : null;
        return new Row(listingId, rs.getLong("performance_id"), rs.getString("title"), rs.getString("poster_url"),
                rs.getLong("session_id"), Utc.fromDb(rs, "starts_at"), type, rs.getString("seat_type"),
                rs.getString("seat_grade"), rs.getObject("floor", Integer.class), rs.getString("zone"), rs.getString("row_no"),
                rs.getInt("quantity"), rs.getInt("face_value"), rs.getObject("price", Integer.class), rs.getString("status"),
                Utc.fromDb(rs, "created_at"), dutch);
    }
}
