package com.getit.performance;

import static org.assertj.core.api.Assertions.assertThat;

import com.getit.TestcontainersConfiguration;
import java.sql.Connection;
import java.time.LocalDateTime;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ScriptUtils;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class SessionSeedTimezoneMigrationTest {

    private static final long USER_ID = 61998L;
    private static final long PAYMENT_METHOD_ID = 61998L;
    private static final long PERFORMANCE_WITH_CANONICAL = 61998L;
    private static final long PERFORMANCE_WITHOUT_CANONICAL = 61999L;
    private static final long BAD_WITH_CANONICAL = 5751L;
    private static final long CANONICAL = 5752L;
    private static final long BAD_WITHOUT_CANONICAL = 5753L;
    private static final long UNRELATED = 5754L;

    @Autowired JdbcClient jdbc;
    @Autowired DataSource dataSource;

    @BeforeEach
    void setUp() {
        jdbc.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (61998, 'session-migration@getit.test', 'x', 'session-migration', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO payment_method
                    (id, user_id, issuer_code, masked_number, alias, status, created_at, updated_at)
                VALUES (61998, 61998, 'TEST', '****1111', 'migration', 'ACTIVE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES
                    (61998, 'MIGRATION-61998', '중복 회차 공연', '2026-01-01', '2026-12-31', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)),
                    (61999, 'MIGRATION-61999', '단독 회차 공연', '2026-01-01', '2026-12-31', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES
                    (5751, 61998, '2026-10-01 14:00:00', '2026-09-18 02:20:39.179855'),
                    (5752, 61998, '2026-10-01 05:00:00', '2026-09-18 02:20:39.179855'),
                    (5753, 61999, '2026-10-02 19:00:00', '2026-09-18 04:56:52.130736'),
                    -- 시드 배치가 아닌 회차. 시각이 14:00이어도 건드리지 않는다.
                    (5754, 61999, '2026-10-03 14:00:00', '2026-09-19 00:00:00.000000')
                """).update();
        insertListing(61981L, BAD_WITH_CANONICAL, "2026-09-18 02:20:39.179855");
        insertListing(61982L, BAD_WITHOUT_CANONICAL, "2026-09-18 04:56:52.722077");
        insertListing(61983L, UNRELATED, "2026-09-19 00:00:00.000000");
        jdbc.sql("""
                INSERT INTO agent
                    (id, user_id, payment_method_id, performance_id, session_id, max_unit_price, quantity,
                     seat_grades, delivery_methods, expires_at, created_at, updated_at)
                VALUES
                    (61998, 61998, 61998, 61998, 5751, 100000, 1,
                     JSON_ARRAY(), JSON_ARRAY(), '2026-10-01 04:00:00', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """).update();
    }

    @Test
    void repairsOnlyKnownSeedBatchesAndMergesAnExistingCanonicalSession() throws Exception {
        // 5751(14:00, 시드 배치) → 05:00으로 고쳐야 하는데 같은 공연에 05:00 회차(5752)가 이미
        // 있다. (performance_id, starts_at) 유니크 키 때문에 새로 만들 수 없으므로 매물과
        // 에이전트를 5752로 옮기고 5751을 지운다.
        // 5753(19:00, 시드 배치) → 10:00. 짝이 없으므로 제자리에서 시각만 바꾼다.
        // 5754(14:00, 시드 배치 아님) → 그대로 둔다.
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection,
                    new ClassPathResource("db/migration/V62__repair_dev_seed_session_times_again.sql"));
        }

        assertThat(sessionIdOfListing(61981L)).isEqualTo(CANONICAL);
        assertThat(sessionIdOfAgent(61998L)).isEqualTo(CANONICAL);
        assertThat(sessionExists(BAD_WITH_CANONICAL)).isFalse();
        assertThat(startsAt(BAD_WITHOUT_CANONICAL)).isEqualTo(LocalDateTime.of(2026, 10, 2, 10, 0));
        assertThat(startsAt(UNRELATED)).isEqualTo(LocalDateTime.of(2026, 10, 3, 14, 0));
    }

    private void insertListing(long id, long sessionId, String createdAt) {
        jdbc.sql("""
                INSERT INTO listing
                    (id, seller_id, session_id, type, quantity, seat_type, seat_grade, seat_numbers,
                     delivery, price, face_value, created_at, updated_at)
                VALUES
                    (:id, 61998, :sessionId, 'NORMAL', 1, 'RESERVED', 'R', JSON_ARRAY(1),
                     JSON_ARRAY('PIN'), 100000, 100000, :createdAt, :createdAt)
                """).param("id", id).param("sessionId", sessionId).param("createdAt", createdAt).update();
    }

    private long sessionIdOfListing(long listingId) {
        return jdbc.sql("SELECT session_id FROM listing WHERE id = :id")
                .param("id", listingId).query(Long.class).single();
    }

    private long sessionIdOfAgent(long agentId) {
        return jdbc.sql("SELECT session_id FROM agent WHERE id = :id")
                .param("id", agentId).query(Long.class).single();
    }

    private boolean sessionExists(long sessionId) {
        return jdbc.sql("SELECT COUNT(*) FROM performance_session WHERE id = :id")
                .param("id", sessionId).query(Integer.class).single() > 0;
    }

    private LocalDateTime startsAt(long sessionId) {
        return jdbc.sql("SELECT starts_at FROM performance_session WHERE id = :id")
                .param("id", sessionId).query(LocalDateTime.class).single();
    }
}
