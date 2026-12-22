package com.getit.finance;

import com.getit.common.page.Cursor;
import com.getit.common.page.CursorCodec;
import com.getit.common.page.CursorPage;
import com.getit.common.page.CursorPageRequest;
import com.getit.common.time.Kst;
import com.getit.common.time.Utc;
import com.getit.finance.dto.ReviewRequiredPaymentItem;
import com.getit.finance.dto.ReviewRequiredPenaltyItem;
import com.getit.finance.dto.ReviewRequiredRefundItem;
import com.getit.finance.dto.ReviewRequiredSettlementItem;
import com.getit.order.dto.ExposedState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 관리자가 확인할 금전 건의 목록. 계약의 정본은 docs/api/trade-api.md §5이고 규범 문장은
 * {@code AP-REC-001}이다.
 *
 * <p>판정({@link AdminReconciliationService})과 나눈 이유는 여기에 <b>쓰기가 하나도 없어서</b>다. 네 목록
 * 모두 오래 기다린 건이 먼저고({@code updated_at ASC, id ASC}) 각 테이블의 {@code (status, updated_at)}
 * 인덱스가 이 순서를 받친다.
 *
 * <p>커서는 {@link Cursor}를 재사용하지만 담는 값이 {@code created_at}이 아니라 <b>{@code updated_at}</b>이다 —
 * 기다린 시간은 만든 때가 아니라 확인 대기가 된 때부터다. 커서는 클라이언트에게 불투명한 문자열이라 형식은
 * 그대로 두고 의미만 바꿔 쓴다.
 */
@Service
@Transactional(readOnly = true)
public class AdminReviewQueueService {

    /** 어느 거래인지 알아보게 하는 공연명. 번호만 있으면 관리자가 다른 화면을 열어 찾아야 한다. */
    private static final String JOIN_PERFORMANCE = """
              JOIN performance_session ps ON ps.id = l.session_id
              JOIN performance pf ON pf.id = ps.performance_id
            """;

    private final JdbcClient jdbcClient;
    private final CursorCodec cursorCodec;

    public AdminReviewQueueService(JdbcClient jdbcClient, CursorCodec cursorCodec) {
        this.jdbcClient = jdbcClient;
        this.cursorCodec = cursorCodec;
    }

    public CursorPage<ReviewRequiredPaymentItem> payments(CursorPageRequest page) {
        return find(page, """
                SELECT t.id, t.updated_at, t.status, t.agent_id, t.buyer_id, t.listing_id,
                       t.unit_price, t.quantity, t.shipping_fee, t.total_amount, t.unknown_since,
                       l.status AS listing_status, l.version AS listing_version,
                       a.status AS agent_status,
                       pf.title, ub.nickname AS buyer_nickname
                  FROM payment t
                  JOIN listing l ON l.id = t.listing_id
                """ + JOIN_PERFORMANCE + """
                  JOIN `user` ub ON ub.id = t.buyer_id
                  LEFT JOIN agent a ON a.id = t.agent_id
                 WHERE t.status = 'REVIEW_REQUIRED'
                """,
                rs -> new ReviewRequiredPaymentItem(
                        rs.getLong("id"),
                        ExposedState.ofPayment(rs.getString("status")),
                        rs.getObject("agent_id") == null ? "MANUAL" : "AUTOMATIC",
                        rs.getString("title"),
                        rs.getLong("buyer_id"),
                        rs.getString("buyer_nickname"),
                        rs.getLong("listing_id"),
                        rs.getString("listing_status"),
                        rs.getInt("listing_version"),
                        rs.getObject("agent_id", Long.class),
                        rs.getString("agent_status"),
                        rs.getInt("unit_price"),
                        rs.getInt("quantity"),
                        rs.getInt("shipping_fee"),
                        rs.getInt("total_amount"),
                        Kst.format(Utc.fromDb(rs, "unknown_since"))));
    }

    /**
     * 확인 대기 정산. 이체를 여러 번 보냈을 수 있어 <b>마지막</b> {@code ACCOUNT_TRANSFER} 작업으로 까닭을
     * 정한다. 거래 내역 조회({@code HISTORY_LOOKUP})는 돈을 보낸 작업이 아니라 보지 않는다.
     */
    public CursorPage<ReviewRequiredSettlementItem> settlements(CursorPageRequest page) {
        return find(page, """
                SELECT t.id, t.updated_at, t.status, t.seller_id, t.amount,
                       op.id AS operation_id, op.status AS operation_status,
                       o.id AS order_id, o.status AS order_status, o.version AS order_version,
                       pf.title, us.nickname AS seller_nickname
                  FROM settlement t
                  JOIN `order` o ON o.id = t.order_id
                  JOIN listing l ON l.id = o.listing_id
                """ + JOIN_PERFORMANCE + """
                  JOIN `user` us ON us.id = t.seller_id
                  LEFT JOIN financial_operation op ON op.id = (
                        SELECT MAX(last.id) FROM financial_operation last
                         WHERE last.owner_type = 'SETTLEMENT' AND last.owner_id = t.id
                           AND last.operation_type = 'ACCOUNT_TRANSFER')
                 WHERE t.status = 'REVIEW_REQUIRED'
                """,
                rs -> new ReviewRequiredSettlementItem(
                        rs.getLong("id"),
                        ExposedState.of(rs.getString("status")),
                        ReviewRequiredSettlementItem.Reason.from(rs.getString("operation_status")),
                        rs.getObject("operation_id", Long.class),
                        rs.getLong("order_id"),
                        rs.getString("order_status"),
                        rs.getInt("order_version"),
                        rs.getString("title"),
                        rs.getLong("seller_id"),
                        rs.getString("seller_nickname"),
                        rs.getInt("amount"),
                        Kst.format(Utc.fromDb(rs, "updated_at"))));
    }

    /**
     * 확인 대기 환불과, 실패로 확정돼 재시도를 기다리는 환불.
     *
     * <p>{@code FAILED}를 빼면 관리자가 "취소 안 됨"으로 확정한 순간 그 건이 목록에서 사라져, 주문이
     * {@code REFUND_PENDING}에 묶인 채 아무도 다시 열지 않는다. 승인 보상 환불은 주문이 없으므로 매물과 구매자를
     * 원 결제에서 읽는다.
     */
    public CursorPage<ReviewRequiredRefundItem> refunds(CursorPageRequest page) {
        return find(page, """
                SELECT t.id, t.updated_at, t.status, t.cause, t.amount,
                       o.id AS order_id, o.status AS order_status, o.version AS order_version,
                       l.id AS listing_id, l.version AS listing_version,
                       st.status AS settlement_status,
                       pf.title, p.buyer_id, ub.nickname AS buyer_nickname
                  FROM refund t
                  JOIN payment p ON p.id = t.payment_id
                  JOIN listing l ON l.id = p.listing_id
                """ + JOIN_PERFORMANCE + """
                  JOIN `user` ub ON ub.id = p.buyer_id
                  LEFT JOIN `order` o ON o.id = t.order_id
                  LEFT JOIN settlement st ON st.order_id = t.order_id
                 WHERE t.status IN ('REVIEW_REQUIRED', 'FAILED')
                """,
                rs -> {
                    Long orderId = rs.getObject("order_id", Long.class);
                    String settlement = rs.getString("settlement_status");
                    return new ReviewRequiredRefundItem(
                            rs.getLong("id"),
                            ExposedState.of(rs.getString("status")),
                            rs.getString("cause"),
                            orderId,
                            rs.getString("order_status"),
                            orderId == null ? null : rs.getInt("order_version"),
                            rs.getLong("listing_id"),
                            orderId == null ? rs.getInt("listing_version") : null,
                            settlement == null ? null : ExposedState.of(settlement),
                            rs.getString("title"),
                            rs.getLong("buyer_id"),
                            rs.getString("buyer_nickname"),
                            rs.getInt("amount"),
                            Kst.format(Utc.fromDb(rs, "updated_at")));
                });
    }

    public CursorPage<ReviewRequiredPenaltyItem> penalties(CursorPageRequest page) {
        return find(page, """
                SELECT t.id, t.updated_at, t.status, t.seller_id, t.amount,
                       o.id AS order_id, o.status AS order_status, o.version AS order_version, o.buyer_id,
                       pf.title, us.nickname AS seller_nickname, ub.nickname AS buyer_nickname
                  FROM cancellation_penalty t
                  JOIN `order` o ON o.id = t.order_id
                  JOIN listing l ON l.id = o.listing_id
                """ + JOIN_PERFORMANCE + """
                  JOIN `user` us ON us.id = t.seller_id
                  JOIN `user` ub ON ub.id = o.buyer_id
                 WHERE t.status = 'REVIEW_REQUIRED'
                """,
                rs -> new ReviewRequiredPenaltyItem(
                        rs.getLong("id"),
                        ExposedState.of(rs.getString("status")),
                        rs.getLong("order_id"),
                        rs.getString("order_status"),
                        rs.getInt("order_version"),
                        rs.getString("title"),
                        rs.getLong("seller_id"),
                        rs.getString("seller_nickname"),
                        rs.getLong("buyer_id"),
                        rs.getString("buyer_nickname"),
                        rs.getInt("amount"),
                        Kst.format(Utc.fromDb(rs, "updated_at"))));
    }

    /**
     * 네 목록이 함께 쓰는 커서 읽기.
     *
     * <p>{@code updated_at}만으로 끊으면 같은 시각의 두 건이 페이지 경계에서 사라지거나 겹친다. {@code id}가 그
     * 동점을 깬다. 다음 커서는 <b>방금 읽은 줄의 값</b>으로 만든다 — 다시 조회하면 그 사이 판정된 건의 바뀐
     * 시각으로 커서가 앞서 나가 뒤의 건을 건너뛴다.
     *
     * @param sql {@code WHERE}까지 적은 조회. 대상 테이블의 별칭은 {@code t}이고 {@code id}·{@code updated_at}을 고른다
     */
    private <T> CursorPage<T> find(CursorPageRequest page, String sql, ItemMapper<T> mapper) {
        Cursor cursor = page.cursor();
        List<Row<T>> rows = jdbcClient.sql(sql + """
                   AND (:cursorUpdatedAt IS NULL
                        OR t.updated_at > :cursorUpdatedAt
                        OR (t.updated_at = :cursorUpdatedAt AND t.id > :cursorId))
                 ORDER BY t.updated_at ASC, t.id ASC
                 LIMIT :limit
                """)
                .param("cursorUpdatedAt", cursor == null ? null : Utc.toDb(cursor.createdAt()))
                .param("cursorId", cursor == null ? null : cursor.id())
                .param("limit", page.fetchSize())
                .query((rs, rowNum) -> new Row<>(
                        new Cursor(Utc.fromDb(rs, "updated_at"), rs.getLong("id")), mapper.map(rs)))
                .list();

        if (rows.size() <= page.limit()) {
            return CursorPage.last(rows.stream().map(Row::item).toList());
        }
        List<Row<T>> shown = rows.subList(0, page.limit());
        return CursorPage.of(
                shown.stream().map(Row::item).toList(), cursorCodec.encode(shown.getLast().position()));
    }

    private record Row<T>(Cursor position, T item) {
    }

    @FunctionalInterface
    private interface ItemMapper<T> {
        T map(ResultSet rs) throws SQLException;
    }
}
