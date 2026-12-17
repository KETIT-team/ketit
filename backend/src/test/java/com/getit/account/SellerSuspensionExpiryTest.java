package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;

import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

/** 임시 정지 만료({@code AC-ACC-SANCT-006}). */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
@Transactional
class SellerSuspensionExpiryTest {

    private static final long EXPIRED = 97801L;
    private static final long STILL_SUSPENDED = 97802L;
    private static final long PERMANENT = 97803L;

    @Autowired private JdbcClient jdbc;

    private final Instant now = Instant.parse("2026-12-16T03:00:00Z");

    @BeforeEach
    void setUp() {
        insertSeller(EXPIRED, "TEMPORARILY_SUSPENDED", now);
        insertSeller(STILL_SUSPENDED, "TEMPORARILY_SUSPENDED", now.plus(Duration.ofSeconds(1)));
        insertSeller(PERMANENT, "PERMANENTLY_SUSPENDED", null);
        jdbc.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (97801, 'PF-EXPIRY', '만료 공연', '2026-09-01', '2099-12-31', NOW(6), NOW(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (97801, 97801, '2099-01-01 00:00:00', NOW(6))
                """).update();
        jdbc.sql("""
                INSERT INTO listing
                    (seller_id, session_id, type, quantity, seat_type, seat_grade, floor, seat_numbers,
                     seller_attested_adjacent, delivery, price, face_value, status, created_at, updated_at)
                VALUES (:seller, 97801, 'NORMAL', 1, 'RESERVED', 'VIP', 1, '[5]', FALSE, '["PIN"]',
                        100000, 100000, 'SUSPENDED_BY_POLICY', NOW(6), NOW(6))
                """).param("seller", EXPIRED).update();
    }

    @Test
    @DisplayName("기간이 지난 임시 정지만 풀고 영구 정지와 매물은 그대로 둔다")
    void liftsOnlyElapsedTemporarySuspensions() {
        int lifted = new SellerSuspensionExpiryScheduler(jdbc).lift(now);

        assertThat(lifted).isEqualTo(1);
        assertThat(sellers()).containsExactly(
                "97801 ACTIVE -", "97802 TEMPORARILY_SUSPENDED 2026-12-16 03:00:01.000000", "97803 PERMANENTLY_SUSPENDED -");
        // 매물은 판매자가 직접 되살린다(LIST-STATE-006).
        assertThat(jdbc.sql("SELECT CONCAT(status, ' ', version) FROM listing WHERE seller_id = :id")
                .param("id", EXPIRED).query(String.class).single()).isEqualTo("SUSPENDED_BY_POLICY 0");
    }

    private List<String> sellers() {
        return jdbc.sql("""
                        SELECT CONCAT(id, ' ', seller_status, ' ', COALESCE(sell_suspended_until, '-'))
                        FROM `user` WHERE id IN (97801, 97802, 97803) ORDER BY id
                        """).query(String.class).list();
    }

    private void insertSeller(long id, String status, Instant until) {
        jdbc.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, seller_status, sell_suspended_until,
                                    created_at, updated_at)
                VALUES (:id, :email, 'x', :nickname, :status, :until, NOW(6), NOW(6))
                """)
                .param("id", id).param("email", id + "@getit.test").param("nickname", "정지" + id)
                .param("status", status).param("until", until == null ? null : Utc.toDb(until)).update();
    }
}
