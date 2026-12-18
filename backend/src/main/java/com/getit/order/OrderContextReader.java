package com.getit.order;

import com.getit.common.time.Utc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 주문 표현이 필요로 하는 <b>다른 영역의 읽기</b>를 한곳에 모은다.
 *
 * <p>{@code listing}과 {@code performance_session}의 쓰기 소유자는 BE-3, {@code linked_account}는
 * BE-1이다. 여기서는 읽기만 하며 엔티티를 만들지 않는다 — 만들면 그쪽 티켓과 충돌한다.
 *
 * <p>모아 두는 이유는 N+1이다. 주문 상세 하나에 매물·회차·판매자를 따로 조회하면 목록
 * 엔드포인트({@code S15P21B105-47})가 그 비용을 그대로 곱해서 받는다.
 */
@Component
public class OrderContextReader {

    private static final TypeReference<List<Integer>> INT_LIST = new TypeReference<>() {
    };

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public OrderContextReader(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    public Optional<OrderContext> find(Long listingId) {
        return jdbcClient.sql("""
                        SELECT l.id, l.seller_id, l.session_id, s.performance_id, s.starts_at,
                               l.seat_type, l.seat_grade, l.floor, l.zone, l.row_no, l.seat_numbers, l.entry_no,
                               l.seller_attested_adjacent, l.status
                        FROM listing l
                        JOIN performance_session s ON s.id = l.session_id
                        WHERE l.id = :id
                        """)
                .param("id", listingId)
                .query(this::map)
                .optional();
    }

    /**
     * 판매자의 인증 계좌. {@code verified_at}이 있는 것만 정산 대상이다.
     *
     * <p>여러 개면 가장 최근에 인증한 것을 쓴다. 계좌 선택 UI가 없으므로 서버가 정해야 하고,
     * "가장 최근"이 사용자가 마지막으로 의도한 계좌일 가능성이 가장 높다.
     */
    public Optional<Long> findVerifiedAccountId(Long sellerId) {
        return jdbcClient.sql("""
                        SELECT id FROM linked_account
                        WHERE user_id = :id AND verified_at IS NOT NULL
                        ORDER BY verified_at DESC, id DESC
                        LIMIT 1
                        """)
                .param("id", sellerId)
                .query(Long.class)
                .optional();
    }

    /**
     * 그 주문에 열려 있는 분쟁이 있는지. 있으면 구매확정이 막힌다.
     *
     * <p>{@code dispute}의 소유자는 분쟁 티켓({@code S15P21B105-48})이다. 그 테이블이 아직
     * 비어 있어도 이 조회는 성립하며, 분쟁이 생기는 순간 자동으로 반영된다.
     */
    public boolean hasOpenDispute(Long orderId) {
        return jdbcClient.sql("SELECT 1 FROM dispute WHERE order_id = :id AND status = 'OPEN' LIMIT 1")
                .param("id", orderId)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    private OrderContext map(ResultSet rs, int rowNum) throws SQLException {
        String seatNumbers = rs.getString("seat_numbers");
        String entryNo = rs.getString("entry_no");
        Integer floor = rs.getInt("floor");
        if (rs.wasNull()) {
            floor = null;
        }
        return new OrderContext(
                rs.getLong("id"),
                rs.getLong("seller_id"),
                rs.getLong("session_id"),
                rs.getLong("performance_id"),
                Utc.fromDb(rs, "starts_at"),
                rs.getString("seat_type"),
                rs.getString("seat_grade"),
                floor,
                rs.getString("zone"),
                rs.getString("row_no"),
                seatNumbers == null ? List.of() : objectMapper.readValue(seatNumbers, INT_LIST),
                entryNo == null ? null : objectMapper.readValue(entryNo, INT_LIST),
                rs.getBoolean("seller_attested_adjacent"),
                rs.getString("status"));
    }

    /**
     * 주문 표현에 필요한 매물·회차 정보.
     *
     * @param sessionStartsAt 자동확정 시각의 기준. 여기에 24시간을 더한 값이 파생된다
     */
    public record OrderContext(
            Long listingId,
            Long sellerId,
            Long sessionId,
            Long performanceId,
            Instant sessionStartsAt,
            String seatType,
            String seatGrade,
            Integer floor,
            String zone,
            String rowNo,
            List<Integer> seatNumbers,
            List<Integer> entryNo,
            boolean sellerAttestedAdjacent,
            String listingStatus) {
    }
}
