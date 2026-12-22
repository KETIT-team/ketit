package com.getit.chat;

import com.getit.account.dto.ProfileImageResponse;
import com.getit.common.time.Utc;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 매물·주문·사용자 표현을 한 번에 읽는다. 해당 영역의 데이터는 수정하지 않는다. */
@Repository
class ChatQueryRepository {
    private final JdbcClient jdbc;
    ChatQueryRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    record Context(long roomId, long listingId, long buyerId, long sellerId, long orderId, String orderStatus,
                   String listingType, String listingStatus, int unitPrice, int faceValue, int quantity,
                   String title, String seatType, String seatGrade, String buyerNickname, String sellerNickname,
                   String buyerImageKey, String sellerImageKey,
                   BigDecimal buyerScore, BigDecimal sellerScore, Long buyerRead, Long sellerRead, Instant createdAt) {
        boolean isBuyer(long userId) { return buyerId == userId; }
        String role(long userId) { return isBuyer(userId) ? "BUYER" : "SELLER"; }
        String nickname(long userId) { return isBuyer(userId) ? sellerNickname : buyerNickname; }
        /** 상대방의 사진 주소. 내 사진은 어떤 경로로도 돌려주지 않는다. */
        String imageUrl(long userId) {
            return ProfileImageResponse.urlOf(isBuyer(userId) ? sellerImageKey : buyerImageKey);
        }
        Long read(long userId) { return isBuyer(userId) ? buyerRead : sellerRead; }
        void requireMember(long userId) {
            if (buyerId != userId && sellerId != userId) { throw ChatErrors.forbidden(); }
        }
    }

    private static final String CONTEXT = """
            SELECT r.id, r.listing_id, r.buyer_id, r.order_id, r.created_at,
                   r.buyer_last_read_message_id, r.seller_last_read_message_id,
                   o.status AS order_status,
                   l.seller_id, l.type AS listing_type, l.status AS listing_status,
                   CASE WHEN l.type = 'DUTCH' THEN o.price ELSE l.price END AS unit_price,
                   l.face_value, l.quantity, l.seat_type, l.seat_grade, p.title,
                   b.nickname AS buyer_nickname, s.nickname AS seller_nickname,
                   b.profile_image_key AS buyer_image_key, s.profile_image_key AS seller_image_key,
                   b.review_score AS buyer_score, s.review_score AS seller_score
            FROM chat_room r
            JOIN listing l ON l.id = r.listing_id
            JOIN `order` o ON o.id = r.order_id
            JOIN `user` b ON b.id = r.buyer_id
            JOIN `user` s ON s.id = l.seller_id
            JOIN performance_session ps ON ps.id = l.session_id
            JOIN performance p ON p.id = ps.performance_id
            """;

    Context require(long roomId) {
        return jdbc.sql(CONTEXT + " WHERE r.id = :id").param("id", roomId)
                .query(this::context).optional().orElseThrow(ChatErrors::roomNotFound);
    }

    Context requireForDispute(long disputeId) {
        return jdbc.sql(CONTEXT + " JOIN dispute d ON d.order_id = r.order_id WHERE d.id = :disputeId")
                .param("disputeId", disputeId).query(this::context).optional()
                .orElseThrow(ChatErrors::disputeChatNotFound);
    }

    boolean imageBelongsToDispute(long disputeId, long imageId) {
        return jdbc.sql("""
                SELECT COUNT(*)
                FROM dispute d
                JOIN chat_room r ON r.order_id = d.order_id
                JOIN chat_message m ON m.room_id = r.id
                JOIN chat_message_image i ON i.message_id = m.id
                WHERE d.id = :disputeId AND i.id = :imageId
                """).param("disputeId", disputeId).param("imageId", imageId)
                .query(Long.class).single() == 1;
    }

    void recordAdminView(long disputeId, long roomId, long adminId) {
        jdbc.sql("""
                INSERT INTO admin_dispute_chat_audit (dispute_id, room_id, admin_id, viewed_at)
                VALUES (:disputeId, :roomId, :adminId, NOW(6))
                """).param("disputeId", disputeId).param("roomId", roomId).param("adminId", adminId).update();
    }

    record RoomRow(Context context, Long messageId, String type, String text, Instant messageTime,
                   int imageCount, long unreadCount, ChatCursorCodec.Position position) { }

    List<RoomRow> rooms(long userId, String role, boolean hidden, ChatCursorCodec.Position cursor, int count) {
        // 숨김은 참여자별이다. 내 쪽 컬럼만 보므로 상대 목록은 영향을 받지 않는다(OFFER-CHAT-011).
        String hiddenPredicate = hidden ? "IS NOT NULL" : "IS NULL";
        String asBuyer = "r.buyer_id = :userId AND r.buyer_hidden_at " + hiddenPredicate;
        String asSeller = "l.seller_id = :userId AND r.seller_hidden_at " + hiddenPredicate;
        // 산 방과 판 방을 따로 찾아 합친다. 두 조건은 서로 다른 표에 있어 OR로 묶으면 인덱스를 못 쓰고
        // 방 전체를 읽는다. 자기 매물은 살 수 없으므로(lockOrderListing) 한 방이 양쪽에 나오지 않는다.
        List<String> scopes = switch (role == null ? "" : role) {
            case "BUYER" -> List.of(asBuyer);
            case "SELLER" -> List.of(asSeller);
            default -> List.of(asBuyer, asSeller);
        };
        String select = CONTEXT.replace("SELECT r.id,", """
                SELECT lm.id AS message_id, lm.type AS message_type, lm.text AS message_text,
                       lm.created_at AS message_time,
                       COALESCE(lm.created_at, r.created_at) AS sort_time,
                       COALESCE(lm.id, r.id) AS sort_id,
                       (SELECT COUNT(*) FROM chat_message_image i WHERE i.message_id = lm.id) AS image_count,
                       (SELECT COUNT(*) FROM chat_message um WHERE um.room_id = r.id AND um.id >
                           COALESCE(CASE WHEN r.buyer_id = :userId THEN r.buyer_last_read_message_id
                                         ELSE r.seller_last_read_message_id END, 0)) AS unread_count,
                       r.id,
                """) + """
                LEFT JOIN chat_message lm ON lm.id = (
                    SELECT m.id FROM chat_message m WHERE m.room_id = r.id
                    ORDER BY m.created_at DESC, m.id DESC LIMIT 1)
                WHERE """ + " ";
        String sql = "SELECT page.* FROM (" + scopes.stream().map(scope -> "(" + select + scope + ")")
                .collect(Collectors.joining(" UNION ALL ")) + ") page ";
        if (cursor != null) {
            sql += " WHERE (sort_time, sort_id, id) < (:time, :lastId, :roomId)";
        }
        var query = jdbc.sql(sql + " ORDER BY sort_time DESC, sort_id DESC, id DESC LIMIT :count")
                .param("userId", userId).param("count", count);
        if (cursor != null) {
            query = query.param("time", Utc.toDb(cursor.time())).param("lastId", cursor.id())
                    .param("roomId", cursor.roomId());
        }
        return query.query((rs, row) -> new RoomRow(context(rs, row),
                rs.getObject("message_id", Long.class), rs.getString("message_type"),
                rs.getString("message_text"), instantOrNull(rs, "message_time"),
                rs.getInt("image_count"), rs.getLong("unread_count"),
                new ChatCursorCodec.Position(Utc.fromDb(rs, "sort_time"),
                        rs.getLong("sort_id"), rs.getLong("id")))).list();
    }

    record MessageRow(long id, long roomId, long senderId, String type, String text, Instant createdAt) { }

    List<MessageRow> messages(long roomId, Long after, ChatCursorCodec.Position cursor, int count) {
        String sql = "SELECT id, room_id, sender_id, type, text, created_at FROM chat_message WHERE room_id = :room";
        if (after != null) { sql += " AND id > :after"; }
        if (cursor != null) { sql += " AND (created_at, id) " + (after == null ? "<" : ">") + " (:time, :id)"; }
        String direction = after == null ? " DESC" : " ASC";
        var query = jdbc.sql(sql + " ORDER BY created_at" + direction + ", id" + direction + " LIMIT :count")
                .param("room", roomId).param("count", count);
        if (after != null) { query = query.param("after", after); }
        if (cursor != null) { query = query.param("time", Utc.toDb(cursor.time())).param("id", cursor.id()); }
        return query.query((rs, row) -> new MessageRow(rs.getLong("id"), rs.getLong("room_id"),
                rs.getLong("sender_id"), rs.getString("type"), rs.getString("text"),
                Utc.fromDb(rs, "created_at"))).list();
    }

    /** 유일 키 경쟁을 방지한다. 주문 생성 측의 매물 잠금과 같은 잠금 순서를 사용한다. */
    void lockOrderListing(long orderId, long listingId, long buyerId) {
        var id = jdbc.sql("SELECT id FROM listing WHERE id = :id FOR UPDATE")
                .param("id", listingId).query(Long.class).optional();
        if (id.isEmpty() || jdbc.sql("""
                SELECT COUNT(*) FROM `order` o JOIN listing l ON l.id = o.listing_id
                WHERE o.id = :orderId AND o.listing_id = :listingId AND o.buyer_id = :buyerId
                  AND l.seller_id <> :buyerId
                """).param("orderId", orderId).param("listingId", listingId).param("buyerId", buyerId)
                .query(Long.class).single() != 1) {
            throw new IllegalArgumentException("주문과 채팅방 참여자가 일치하지 않습니다.");
        }
    }

    private Context context(ResultSet rs, int row) throws SQLException {
        return new Context(rs.getLong("id"), rs.getLong("listing_id"), rs.getLong("buyer_id"),
                rs.getLong("seller_id"), rs.getLong("order_id"), rs.getString("order_status"),
                rs.getString("listing_type"),
                rs.getString("listing_status"), rs.getInt("unit_price"), rs.getInt("face_value"),
                rs.getInt("quantity"), rs.getString("title"), rs.getString("seat_type"), rs.getString("seat_grade"),
                rs.getString("buyer_nickname"), rs.getString("seller_nickname"),
                rs.getString("buyer_image_key"), rs.getString("seller_image_key"),
                rs.getBigDecimal("buyer_score"), rs.getBigDecimal("seller_score"),
                rs.getObject("buyer_last_read_message_id", Long.class),
                rs.getObject("seller_last_read_message_id", Long.class), Utc.fromDb(rs, "created_at"));
    }
    private Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        return Utc.fromDb(rs, column);
    }
}
