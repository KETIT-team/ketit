package com.getit.common.time;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.getit.IntegrationTest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@link Utc}가 실제 커넥션에서 UTC 벽시계로 오간다는 것을 고정한다. {@link UtcTest}는 변환식만 보고
 * 드라이버를 통과하지 않으므로 커넥션 시간대가 바뀌어도 통과한다 — 9시간 어긋남이 났던 지점이 바로 거기다.
 *
 * <p>테이블을 쓰지 않는다. 검증 대상은 어느 컬럼이 아니라 바인딩·읽기 그 자체이고, 시드가 없으면
 * 다른 영역의 스키마 변경에 흔들리지 않는다.
 */
@IntegrationTest
class UtcBindingIntegrationTest {

    private static final Instant AT = Instant.parse("2026-09-07T03:00:00Z");

    @Autowired JdbcClient jdbc;

    @Test
    void bindsUtcWallClock() {
        String stored = jdbc.sql("SELECT DATE_FORMAT(:at, '%Y-%m-%d %H:%i:%s') AS wall_clock")
                .param("at", Utc.toDb(AT))
                .query(String.class).single();

        assertThat(stored).isEqualTo("2026-09-07 03:00:00");
    }

    @Test
    void readsUtcWallClockBack() {
        Instant read = jdbc.sql("SELECT CAST(:at AS DATETIME(6)) AS at")
                .param("at", Utc.toDb(AT))
                .query((rs, n) -> Utc.fromDb(rs, "at"))
                .single();

        assertThat(read).isEqualTo(AT);
    }

    /** 세션 시각도 UTC다. 메인 코드가 {@code NOW()} 대신 {@code UTC_TIMESTAMP(6)}을 쓰는 전제다. */
    @Test
    void sessionUtcTimestampMatchesServerClock() {
        Instant db = jdbc.sql("SELECT UTC_TIMESTAMP(6) AS now")
                .query((rs, n) -> Utc.fromDb(rs, "now"))
                .single();

        assertThat(db).isCloseTo(Instant.now(), within(5, ChronoUnit.MINUTES));
    }
}
