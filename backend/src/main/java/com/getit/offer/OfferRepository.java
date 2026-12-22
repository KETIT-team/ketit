package com.getit.offer;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import com.getit.common.time.Utc;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 가격제안의 쓰기 소유자. listing은 조회/행 잠금만 하고 상태 쓰기는 BE-2 접점에 위임한다. */
@Repository
class OfferRepository {
    private final JdbcClient jdbc;

    OfferRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    record Listing(long id, long sellerId, String type, boolean negotiable, String status,
            int price, int faceValue, int version, Long reservedBuyerId, Instant reservedUntil, boolean deleted) { }
    record Row(long id, long listingId, long buyerId, String nickname, BigDecimal reviewScore,
            int price, OfferStatus status, Instant expiresAt, Instant createdAt, Instant updatedAt) {
        OfferResponses.Offer response() {
            return new OfferResponses.Offer(id, listingId, buyerId, nickname, reviewScore, price, status,
                    OfferResponses.seoul(status == OfferStatus.ACCEPTED ? expiresAt : null),
                    OfferResponses.seoul(createdAt), OfferResponses.seoul(updatedAt));
        }
    }
    record PayableRow(long id, long listingId, long buyerId, int price, OfferStatus status, Instant expiresAt) { }

    Optional<Listing> listing(long id) { return listing("id = :id", id, false); }
    Optional<Listing> lockListing(long id) { return listing("id = :id", id, true); }
    Optional<Listing> lockListingForOffer(long offerId) {
        // 외부 쿼리의 listing 행만 잠근다. 안쪽 조회는 잠금 없는 읽기라, 기본 격리 수준이면 여기서 스냅숏이
        // 고정된다. 잠금을 기다린 뒤 다른 제안까지 읽어야 하는 수락은 READ_COMMITTED로 연다(OfferService.accept).
        return listing("id = (SELECT listing_id FROM price_offer WHERE id = :id)", offerId, true);
    }

    private Optional<Listing> listing(String where, long id, boolean lock) {
        return jdbc.sql("""
                SELECT id, seller_id, type, negotiable, status, price, face_value, version,
                       reserved_buyer_id, reserved_until, deleted_at
                FROM listing WHERE
                """ + where + (lock ? " FOR UPDATE" : ""))
                .param("id", id).query((rs, n) -> new Listing(rs.getLong("id"), rs.getLong("seller_id"),
                        rs.getString("type"), rs.getBoolean("negotiable"), rs.getString("status"),
                        rs.getInt("price"), rs.getInt("face_value"), rs.getInt("version"),
                        rs.getObject("reserved_buyer_id", Long.class), instant(rs, "reserved_until"),
                        instant(rs, "deleted_at") != null)).optional();
    }

    Optional<Row> find(long offerId) {
        return jdbc.sql(select() + " WHERE o.id = :id").param("id", offerId).query(this::map).optional();
    }

    Optional<PayableRow> lockPayable(long offerId) {
        return jdbc.sql("""
                SELECT id, listing_id, buyer_id, offered_price, status, expires_at
                FROM price_offer WHERE id = :id FOR UPDATE
                """).param("id", offerId).query((rs, n) -> new PayableRow(
                        rs.getLong("id"), rs.getLong("listing_id"), rs.getLong("buyer_id"),
                        rs.getInt("offered_price"), OfferStatus.valueOf(rs.getString("status")),
                        instant(rs, "expires_at"))).optional();
    }

    int count(long listingId, long buyerId) {
        return jdbc.sql("SELECT COUNT(*) FROM price_offer WHERE listing_id = :listing AND buyer_id = :buyer")
                .param("listing", listingId).param("buyer", buyerId).query(Integer.class).single();
    }

    boolean hasPending(long listingId, long buyerId) {
        return jdbc.sql("SELECT COUNT(*) FROM price_offer WHERE listing_id = :listing AND buyer_id = :buyer AND status = 'PENDING'")
                .param("listing", listingId).param("buyer", buyerId).query(Integer.class).single() > 0;
    }

    long create(long listingId, long buyerId, int price, Instant now) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO price_offer (listing_id, buyer_id, offered_price, status, created_at, updated_at)
                VALUES (:listing, :buyer, :price, 'PENDING', :now, :now)
                """).param("listing", listingId).param("buyer", buyerId).param("price", price)
                .param("now", Utc.toDb(now)).update(keys, "id");
        return keys.getKey().longValue();
    }

    int transition(long id, OfferStatus from, OfferStatus to, Instant expires, Instant now) {
        return jdbc.sql("""
                UPDATE price_offer SET status = :to, expires_at = :expires, updated_at = :now
                WHERE id = :id AND status = :from
                """).param("id", id).param("from", from.name()).param("to", to.name())
                .param("expires", expires == null ? null : Utc.toDb(expires), java.sql.Types.TIMESTAMP)
                .param("now", Utc.toDb(now)).update();
    }

    List<Row> byStatus(long listingId, OfferStatus status) {
        return jdbc.sql(select() + " WHERE o.listing_id = :listing AND o.status = :status ORDER BY o.id")
                .param("listing", listingId).param("status", status.name()).query(this::map).list();
    }

    List<Row> list(long userId, String role, Long listingId, List<String> statuses,
            OfferCursorCodec.Position cursor, int limit) {
        StringBuilder sql = new StringBuilder(select()).append(" JOIN listing l ON l.id = o.listing_id WHERE ")
                .append("SELLER".equals(role) ? "l.seller_id = :user" : "o.buyer_id = :user");
        if (listingId != null) { sql.append(" AND o.listing_id = :listing"); }
        if (!statuses.isEmpty()) { sql.append(" AND o.status IN (:statuses)"); }
        if (cursor != null) {
            sql.append("""
                     AND (o.offered_price < :price OR (o.offered_price = :price AND
                         (o.created_at > :created OR (o.created_at = :created AND o.id > :id))))
                    """);
        }
        sql.append(" ORDER BY o.offered_price DESC, o.created_at ASC, o.id ASC LIMIT :limit");
        var query = jdbc.sql(sql.toString()).param("user", userId).param("limit", limit);
        if (listingId != null) { query.param("listing", listingId); }
        if (!statuses.isEmpty()) { query.param("statuses", statuses); }
        if (cursor != null) {
            query.param("price", cursor.price()).param("created", Utc.toDb(cursor.createdAt())).param("id", cursor.id());
        }
        return query.query(this::map).list();
    }

    List<Long> expiredReservations(Instant now, int limit) {
        return jdbc.sql("""
                SELECT id FROM listing WHERE status = 'RESERVED' AND reserved_until <= :now
                ORDER BY reserved_until, id LIMIT :limit
                """).param("now", Utc.toDb(now)).param("limit", limit).query(Long.class).list();
    }

    /**
     * 매물이 이미 다른 경로로 예약을 벗어난 {@code ACCEPTED} 제안. 제안가 결제가 실패로 확정돼 매물이
     * {@code AVAILABLE}로 복귀한 경우(OFFER-RESV-007)가 여기 잡힌다. 수락과 예약, 결제 확정과 {@code PAID}는
     * 각각 한 트랜잭션이라 정상 제안은 잡히지 않는다. {@code PAYMENT_PENDING}은 대사 결말을 기다리므로
     * 건드리지 않는다.
     */
    List<Long> orphanedAcceptedOffers(int limit) {
        return jdbc.sql("""
                SELECT o.id FROM price_offer o JOIN listing l ON l.id = o.listing_id
                WHERE o.status = 'ACCEPTED' AND l.status NOT IN ('RESERVED', 'PAYMENT_PENDING')
                ORDER BY o.expires_at, o.id LIMIT :limit
                """).param("limit", limit).query(Long.class).list();
    }

    String listingStatus(long listingId) {
        return jdbc.sql("SELECT status FROM listing WHERE id = :id").param("id", listingId).query(String.class).single();
    }

    private String select() {
        return """
                SELECT o.id, o.listing_id, o.buyer_id, u.nickname, u.review_score,
                       o.offered_price, o.status, o.expires_at, o.created_at, o.updated_at
                FROM price_offer o JOIN `user` u ON u.id = o.buyer_id
                """;
    }

    private Row map(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getLong("id"), rs.getLong("listing_id"), rs.getLong("buyer_id"),
                rs.getString("nickname"), rs.getBigDecimal("review_score"), rs.getInt("offered_price"),
                OfferStatus.valueOf(rs.getString("status")), instant(rs, "expires_at"),
                instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return Utc.fromDb(rs, column);
    }
}
