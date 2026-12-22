package com.getit.matching;

import com.getit.common.time.Utc;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 매칭이 {@code listing}에 하는 읽기·잠금·상태 전이.
 *
 * <p><b>왜 JPA가 아닌가.</b> {@code listing}의 엔티티 소유자는 BE-3다. 여기서 엔티티를 만들면
 * BE-3의 매물 티켓과 정면으로 충돌한다. 반면 {@code AVAILABLE ↔ PAYMENT_PENDING → SOLD}
 * 전이의 <b>상태 소유자는 매칭 서비스</b>이므로(시퀀스 §0.2, ERD §5.1) 이 세 전이를 여기서
 * 쓰는 것 자체는 설계대로다. 그래서 읽기·전이만 {@link JdbcClient}로 하고 엔티티는 만들지 않는다.
 *
 * <p><b>모든 상태 전이가 조건부다.</b> {@code WHERE status = '이전 상태'}를 붙이고 영향 행 수를
 * 돌려준다. 잠금을 잡고 있어도 조건을 붙이는 이유는, 잠금 구간 밖에서 불리는 경로(승인 결과
 * 확정)가 있기 때문이다 — 거기서는 조건부 갱신이 유일한 방어선이다.
 */
@Repository
public class MatchingRepository {

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };
    private static final TypeReference<List<Integer>> INT_LIST = new TypeReference<>() {
    };

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public MatchingRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    // ---- 읽기 -----------------------------------------------------------

    /**
     * 매물 행을 <b>잠근 채</b> 읽는다({@code SELECT ... FOR UPDATE}).
     *
     * <p>이 잠금이 매칭의 직렬화 지점이다. 자동 매칭·수동 구매·복구 스캔이 같은 매물을 두고
     * 경쟁할 때 먼저 이 잠금을 잡은 쪽만 진행하고 나머지는 바뀐 상태를 보고 종료한다
     * ({@code AP-MATCH-008}).
     *
     * <p><b>매물과 자동인하 설정만 잠근다.</b> 조인한 판매자·회차까지 잠그면 같은 판매자나 같은 회차의 다른
     * 매물이 서로를 기다리고, 판매자 → 매물 순으로 잠그는 판매 정지와 순서가 엇갈려 교착한다.
     *
     * <p>반드시 트랜잭션 안에서 부른다. 잠금 구간 안에서 외부 호출을 하지 않는 것은
     * backend-spring-convention.md §5.2의 규칙이다.
     */
    public Optional<ListingRow> lockListing(Long listingId) {
        return jdbcClient.sql(selectListing("WHERE l.id = :id AND l.deleted_at IS NULL FOR UPDATE OF l, d"))
                .param("id", listingId)
                .query(this::mapListing)
                .optional();
    }

    /** 잠그지 않고 읽는다. 상세 표시·검증용이며 전이 판단에 쓰지 않는다. */
    public Optional<ListingRow> findListing(Long listingId) {
        return jdbcClient.sql(selectListing("WHERE l.id = :id AND l.deleted_at IS NULL"))
                .param("id", listingId)
                .query(this::mapListing)
                .optional();
    }

    /**
     * 에이전트 트리거의 후보 매물 <b>전부</b>. {@code listing.created_at, listing.id} 순이다
     * ({@code AP-MATCH-003}) — 먼저 올라온 매물이 먼저 팔린다. 건수를 자르면 앞쪽이 상세 조건에서
     * 떨어졌을 때 뒤쪽의 맞는 매물을 놓친다. 한 공연·한 매수로 좁힌 뒤라 양은 그 공연의 매물 수가 정한다.
     *
     * <p>SQL 프리필터는 공연·회차·매수·최대가격·상태만 본다({@code AP-MATCH-004}). 나머지
     * 조건은 {@link MatchRules}가 애플리케이션에서 판정한다. JSON 배열 조건을 SQL로 내리면
     * 인덱스를 못 타고 규칙이 두 언어로 갈라진다.
     *
     * <p>더치 매물은 가격 술어에서 <b>제외하지 않는다</b>. {@code listing.price}가 NULL이라
     * SQL로는 판정할 수 없고, 실제 단가는 {@link DutchPricer}가 매칭 시각에 계산한다.
     */
    public List<ListingRow> findCandidateListings(
            Long performanceId, Long sessionId, int quantity, int maxUnitPrice) {

        String sql = selectListing("""
                WHERE l.status = 'AVAILABLE'
                  AND l.deleted_at IS NULL
                  AND l.quantity = :quantity
                  AND s.performance_id = :performanceId
                  AND (:sessionId IS NULL OR l.session_id = :sessionId)
                  AND (l.price IS NULL OR l.price <= :maxUnitPrice)
                  AND s.starts_at > UTC_TIMESTAMP(6)
                ORDER BY l.created_at ASC, l.id ASC
                """);

        return jdbcClient.sql(sql)
                .param("quantity", quantity)
                .param("performanceId", performanceId)
                .param("sessionId", sessionId)
                .param("maxUnitPrice", maxUnitPrice)
                .query(this::mapListing)
                .list();
    }

    /**
     * 매물이 속한 공연. 매물은 회차를 통해서만 공연에 이어져 있다(ERD §3.7).
     *
     * <p>회차가 이미 시작했으면 비어 있다. {@link #findCandidateListings}와 같은 기준이다.
     * 에이전트 만료는 공연의 마지막 회차까지라서, 앞 회차가 시작한 뒤에도 그 회차 에이전트가
     * 살아 있을 수 있다.
     */
    public Optional<Long> findPerformanceIdOfUpcomingSession(Long sessionId) {
        return jdbcClient.sql("SELECT performance_id FROM performance_session WHERE id = :id AND starts_at > UTC_TIMESTAMP(6)")
                .param("id", sessionId)
                .query(Long.class)
                .optional();
    }

    /**
     * 복구 스캔이 볼 공연 — 에이전트와 매물이 SQL 후보 조건({@code AP-MATCH-004})으로 한 쌍이라도 이어지는
     * 곳. 나머지 공연은 상세 매칭을 볼 필요가 없으므로 매물도 에이전트도 읽지 않는다.
     *
     * <p>에이전트를 회차·매수별 최고가 한 줄로 먼저 묶는다. 그 값에도 안 되는 매물은 누구에게도 안 된다.
     * 묶지 않으면 대기자와 매물이 한 공연에 몰렸을 때 둘을 곱한 만큼 짝을 세어 수십 초가 걸린다.
     */
    public List<Long> findPerformanceIdsWithCandidates() {
        return jdbcClient.sql("""
                        SELECT DISTINCT wanted.performance_id
                        FROM (SELECT performance_id, session_id, quantity, MAX(max_unit_price) AS max_unit_price
                              FROM agent
                              WHERE status = 'ACTIVE'
                              GROUP BY performance_id, session_id, quantity) wanted
                        WHERE EXISTS (
                                SELECT 1
                                FROM performance_session s
                                JOIN listing l ON l.session_id = s.id
                                WHERE s.performance_id = wanted.performance_id
                                  AND (wanted.session_id IS NULL OR s.id = wanted.session_id)
                                  AND l.status = 'AVAILABLE'
                                  AND l.deleted_at IS NULL
                                  AND l.quantity = wanted.quantity
                                  AND (l.price IS NULL OR l.price <= wanted.max_unit_price))
                        """)
                .query(Long.class)
                .list();
    }

    /**
     * 복구 스캔 대상 — 한 공연에서 아직 팔리지 않은 매물 전부를 오래된 것부터({@code AP-MATCH-003}).
     * 잠그지 않는다.
     */
    public List<ListingRow> findAvailableListings(Long performanceId, Instant createdBefore) {
        return jdbcClient.sql(selectListing("""
                        WHERE l.status = 'AVAILABLE'
                          AND l.deleted_at IS NULL
                          AND s.performance_id = :performanceId
                          AND l.created_at <= :before
                        ORDER BY l.created_at ASC, l.id ASC
                        """))
                .param("performanceId", performanceId)
                .param("before", Utc.toDb(createdBefore))
                .query(this::mapListing)
                .list();
    }

    // ---- 전이 -----------------------------------------------------------

    /**
     * 조건부 에이전트 선점. <b>이 한 줄이 이중 체결의 1차 방어선이다.</b>
     *
     * <p>에이전트 행에 조회 잠금을 걸지 않는 것이 설계 결정이다(SEQ-10). 두 매물이 같은
     * 에이전트를 동시에 노려도 {@code WHERE status = 'ACTIVE'}를 만족시키는 갱신은 하나뿐이고,
     * 영향 행 0을 받은 쪽은 그 후보를 건너뛴다. 잠금을 쓰면 매물 잠금과 순서가 엇갈려
     * 데드락이 생긴다.
     *
     * <p><b>{@code version}은 조건에도 넣고 올리기도 한다.</b> 조건에 넣어야 매칭이 읽은 뒤 사용자가 고친
     * 조건을 무시하고 옛 조건으로 사지 않는다. 올려야 먼저 읽어 둔 취소·수정이 {@code @Version}에 걸려
     * 선점을 덮어쓰지 못한다. 아래 세 갱신이 {@code version}을 올리는 이유도 같다.
     *
     * <p>만료시각도 여기서 본다. 만료 전이는 만료 스케줄러가 1분에 200건씩만 하므로, 인기 공연의
     * 에이전트 수천 건이 회차 시작으로 한꺼번에 만료되면 그 뒤 수십 분 동안 {@code ACTIVE}로 남는다.
     * 상태만 보면 회원이 정한 기한(AP-REG-003)이 지난 에이전트로 카드가 승인된다.
     *
     * @param version 매칭 조건을 판정할 때 읽은 {@code agent.version}
     * @return 영향 행 수. 1이면 선점 성공, 0이면 다른 매물이 이미 가져갔거나 만료·취소·수정됐다
     */
    public int claimAgent(Long agentId, int version) {
        return jdbcClient.sql("""
                        UPDATE agent
                        SET status = 'PAYMENT_PENDING', version = version + 1, updated_at = UTC_TIMESTAMP(6)
                        WHERE id = :id AND status = 'ACTIVE' AND version = :version
                          AND expires_at > UTC_TIMESTAMP(6)
                        """)
                .param("id", agentId)
                .param("version", version)
                .update();
    }

    /**
     * 선점할 에이전트의 카드를 공유 잠금으로 잡는다. {@link #claimAgent}보다 <b>먼저</b> 부른다.
     *
     * <p>카드 해지는 카드 → 에이전트 순으로 잠근다(SEQ-12). 선점이 에이전트를 먼저 잡으면 뒤이은
     * {@code payment} INSERT의 외래 키 검사가 카드를 기다려 서로 교착한다.
     *
     * @return 그 카드로 승인을 낼 수 있으면 참. 해지가 자동구매를 끝내므로 보통은 참이지만, 돈이 나가기 직전이라
     *         잠근 상태로 한 번 더 본다
     */
    public boolean lockUsablePaymentMethod(Long paymentMethodId) {
        return jdbcClient.sql("""
                        SELECT status = 'ACTIVE' AND billing_key IS NOT NULL AND revocation_requested_at IS NULL
                        FROM payment_method WHERE id = :id FOR SHARE
                        """)
                .param("id", paymentMethodId)
                .query(Boolean.class)
                .optional()
                .orElse(false);
    }

    /** 선점을 되돌린다. 같은 트랜잭션 안에서 뒤 단계가 실패했을 때만 쓴다. */
    public int releaseAgent(Long agentId) {
        return jdbcClient.sql("""
                        UPDATE agent SET status = 'ACTIVE', version = version + 1, updated_at = UTC_TIMESTAMP(6)
                        WHERE id = :id AND status = 'PAYMENT_PENDING'
                        """)
                .param("id", agentId)
                .update();
    }

    public int finishAgent(Long agentId, String terminalStatus) {
        return jdbcClient.sql("""
                        UPDATE agent SET status = :status, version = version + 1, updated_at = UTC_TIMESTAMP(6)
                        WHERE id = :id AND status = 'PAYMENT_PENDING'
                        """)
                .param("id", agentId)
                .param("status", terminalStatus)
                .update();
    }

    /**
     * 만료. {@code PAYMENT_PENDING}은 건드리지 않는다 — 진행 중인 승인을 만료로 되돌리면
     * 이미 청구된 돈에 대응하는 에이전트가 사라진다({@code AP-REC-003}, SEQ-11).
     *
     * <p>만료시각을 다시 확인한다. 스케줄러가 대상을 뽑은 뒤 사용자가 연장했을 수 있다.
     */
    public int expireAgent(Long agentId, Instant now) {
        return jdbcClient.sql("""
                        UPDATE agent SET status = 'EXPIRED', version = version + 1, updated_at = UTC_TIMESTAMP(6)
                        WHERE id = :id AND status = 'ACTIVE' AND expires_at <= :now
                        """)
                .param("id", agentId)
                .param("now", Utc.toDb(now))
                .update();
    }

    public int transitionListing(Long listingId, String from, String to) {
        return jdbcClient.sql("""
                        UPDATE listing SET status = :to, version = version + 1, updated_at = UTC_TIMESTAMP(6)
                        WHERE id = :id AND status = :from AND deleted_at IS NULL
                        """)
                .param("id", listingId)
                .param("from", from)
                .param("to", to)
                .update();
    }

    /**
     * 결제가 깨진 매물을 다시 판다({@code PAYMENT_PENDING → AVAILABLE}). 그사이 판매자가 정지됐으면
     * {@code SUSPENDED_BY_POLICY}로 보낸다({@code LIST-STATE-007}).
     *
     * <p>판매자 행을 <b>매물보다 먼저</b> 공유 잠금으로 읽는다. 판매 정지가 같은 순서로 잠그므로 교착하지 않고,
     * 정지가 진행 중이면 끝날 때까지 기다렸다가 바뀐 상태를 본다.
     *
     * @return 실제로 다시 팔리면 true. 호출자는 그때만 다음 후보를 찾는다
     */
    public boolean returnToSale(Long listingId, Long paymentId) {
        String sellerStatus = jdbcClient.sql("""
                        SELECT u.seller_status FROM listing l JOIN `user` u ON u.id = l.seller_id
                        WHERE l.id = :id FOR SHARE OF u
                        """)
                .param("id", listingId).query(String.class).single();
        boolean sellable = "ACTIVE".equals(sellerStatus);
        // 이 결제가 아닌 열린 결제가 매물을 잡고 있으면 그 결제의 PAYMENT_PENDING이다. 실패로 정리된 결제에 늦게 온
        // 승인을 보상하는 경로가 여기까지 오면, 되돌리는 순간 같은 표가 두 번 팔릴 수 있다.
        int moved = jdbcClient.sql("""
                        UPDATE listing SET status = :to, version = version + 1, updated_at = UTC_TIMESTAMP(6)
                        WHERE id = :id AND status = 'PAYMENT_PENDING' AND deleted_at IS NULL
                          AND NOT EXISTS (SELECT 1 FROM payment p WHERE p.listing_id = :id AND p.id <> :payment
                                          AND p.status IN ('REQUESTED', 'UNKNOWN', 'REVIEW_REQUIRED'))
                        """)
                .param("id", listingId).param("payment", paymentId)
                .param("to", sellable ? "AVAILABLE" : "SUSPENDED_BY_POLICY")
                .update();
        return sellable && moved == 1;
    }

    // ---- 매핑 -----------------------------------------------------------

    private static String selectListing(String tail) {
        return """
                SELECT l.id, l.seller_id, l.session_id, l.status, l.type, l.quantity, l.seat_type, l.seat_grade,
                       l.floor, l.zone, l.row_no_num, l.entry_no, l.seat_numbers, l.seller_attested_adjacent, l.delivery,
                       l.price, l.created_at, u.review_score,
                       d.start_price, d.floor_price, d.step_amount, d.step_interval_sec, d.started_at
                FROM listing l
                JOIN performance_session s ON s.id = l.session_id
                JOIN `user` u ON u.id = l.seller_id
                LEFT JOIN listing_dutch d ON d.listing_id = l.id
                """ + tail;
    }

    private ListingRow mapListing(ResultSet rs, int rowNum) throws SQLException {
        Integer stepAmount = nullableInt(rs, "step_amount");
        ListingRow.DutchParams dutch = stepAmount == null ? null : new ListingRow.DutchParams(
                rs.getInt("start_price"),
                rs.getInt("floor_price"),
                stepAmount,
                rs.getInt("step_interval_sec"),
                Utc.fromDb(rs, "started_at"));

        return new ListingRow(
                rs.getLong("id"),
                rs.getLong("seller_id"),
                rs.getLong("session_id"),
                rs.getString("type"),
                rs.getInt("quantity"),
                rs.getString("seat_type"),
                rs.getString("seat_grade"),
                nullableInt(rs, "floor"),
                rs.getString("zone"),
                nullableInt(rs, "row_no_num"),
                readIntArray(rs.getString("entry_no")),
                readIntArray(rs.getString("seat_numbers")),
                rs.getBoolean("seller_attested_adjacent"),
                readStringArray(rs.getString("delivery")),
                nullableInt(rs, "price"),
                Utc.fromDb(rs, "created_at"),
                rs.getBigDecimal("review_score"),
                dutch,
                rs.getString("status"));
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private List<String> readStringArray(String json) {
        return json == null ? List.of() : objectMapper.readValue(json, STRING_LIST);
    }

    /**
     * 좌석번호·입장번호 배열. 문자열로 들어온 값도 숫자로 읽어 본다 — 매물 등록이 {@code "12"}
     * 처럼 문자열로 저장할 수 있고, 앞번호 비교는 숫자여야 성립한다.
     *
     * <p>숫자로 못 읽는 원소는 {@code null}로 남긴다. {@link MatchRules}가 그것을 불일치로
     * 다루므로, 판정할 수 없는 값이 조용히 통과하지 않는다.
     */
    private List<Integer> readIntArray(String json) {
        if (json == null) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, INT_LIST);
        } catch (RuntimeException e) {
            List<String> raw = objectMapper.readValue(json, STRING_LIST);
            List<Integer> parsed = new ArrayList<>(raw.size());
            for (String value : raw) {
                parsed.add(toIntOrNull(value));
            }
            return parsed;
        }
    }

    private static Integer toIntOrNull(String value) {
        if (value == null) {
            return null;
        }
        String digits = value.replaceAll("\\D+", "");
        if (digits.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(digits);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 판매자 평점만 따로 필요한 경우. 후보 조회에서는 조인으로 함께 읽는다. */
    public Optional<BigDecimal> findSellerReviewScore(Long sellerId) {
        return jdbcClient.sql("SELECT review_score FROM `user` WHERE id = :id")
                .param("id", sellerId)
                .query(BigDecimal.class)
                .optional();
    }
}
