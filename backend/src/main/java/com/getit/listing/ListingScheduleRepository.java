package com.getit.listing;

import com.getit.common.time.Utc;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 매물 측 스케줄러 두 개가 쓰는 대상 선별 조회. 정본은 listing-api.md §4다.
 *
 * <p>두 조회 모두 {@code status = 'AVAILABLE' AND deleted_at IS NULL}만 본다. {@code RESERVED}·
 * {@code PAYMENT_PENDING}은 각자의 규칙대로 끝맺고 {@code AVAILABLE}로 돌아온 뒤에 집힌다
 * ({@code LIST-STATE-008}). 가격이나 마지막 실행 시각은 어디에도 쓰지 않는다
 * ({@code LIST-DUTCH-001}·{@code LIST-DUTCH-005}).
 */
@Repository
public class ListingScheduleRepository {

    /**
     * 조회 창이 틱 주기보다 이만큼 길다. 연속한 두 틱의 창이 겹쳐야 지연된 한 칸을 잃지 않는다
     * ({@code LIST-DUTCH-005}). 틱 자체가 이 시간보다 오래 걸리면 그 사이의 하락을 놓치므로,
     * 주기를 늘리면 이 값도 같이 보아야 한다.
     */
    private static final long OVERLAP_SECONDS = 5;

    private final JdbcClient jdbc;

    /**
     * 조회 창. <b>틱 주기에서 파생한다</b> — 두 값을 따로 적으면 한쪽만 고쳐 창이 주기보다
     * 짧아지고, 그러면 두 틱 사이에 떨어진 하락을 영영 집지 못한다.
     */
    private final long windowSeconds;

    public ListingScheduleRepository(
            JdbcClient jdbc,
            @Value("${getit.scheduling.listing-interval:PT10S}") Duration tickInterval) {
        this.jdbc = jdbc;
        this.windowSeconds = tickInterval.toSeconds() + OVERLAP_SECONDS;
    }

    /** 테스트가 오프셋을 이 값에서 계산한다 — 창을 바꿔도 테스트가 같이 따라오도록. */
    long windowSeconds() {
        return windowSeconds;
    }

    /**
     * 회차 시작 시각이 지난 {@code AVAILABLE} 매물. {@code ix_listing_recovery}를 탄다.
     * 한 틱이 다 처리하지 못하면 다음 틱이 이어서 집는다.
     */
    public List<Long> expired(Instant now, int limit) {
        return jdbc.sql("""
                        SELECT l.id
                        FROM listing l
                        JOIN performance_session s ON s.id = l.session_id
                        WHERE l.status = 'AVAILABLE' AND l.deleted_at IS NULL AND s.starts_at <= :now
                        ORDER BY l.id
                        LIMIT :limit
                        """)
                .param("now", Utc.toDb(now))
                .param("limit", limit)
                .query(Long.class)
                .list();
    }

    /**
     * 최근 한 창 안에 단가가 실제로 내려간 {@code AVAILABLE} 더치 매물({@code LIST-DUTCH-004}).
     *
     * <p>창의 길이는 {@link #windowSeconds}이며 틱 주기에서 파생한다.
     *
     * <p>비교하는 것은 하락 구간 번호가 아니라 {@code LIST-DUTCH-001} 수식으로 계산한 단가다.
     * 최저가에 닿은 뒤에는 구간 번호가 계속 늘어도 단가가 그대로이므로 대상에서 빠진다 —
     * 그 매물은 복구 스캔({@code AP-MATCH-001})이 맡는다. 회차가 지난 매물은 비활성 스케줄러가
     * 같은 틱에서 먼저 내리므로 여기서도 뺀다.
     */
    public List<Long> recentlyDropped(Instant now, int limit) {
        return jdbc.sql("""
                        SELECT l.id
                        FROM listing_dutch d
                        JOIN listing l ON l.id = d.listing_id
                        JOIN performance_session s ON s.id = l.session_id
                        WHERE l.status = 'AVAILABLE' AND l.deleted_at IS NULL
                          AND s.starts_at > :now
                          AND d.started_at <= :now
                          AND GREATEST(d.floor_price, d.start_price - d.step_amount
                                * FLOOR(TIMESTAMPDIFF(SECOND, d.started_at, :now) / COALESCE(d.step_interval_sec, d.step_interval_min * 60)))
                            < GREATEST(d.floor_price, d.start_price - d.step_amount
                                * FLOOR(GREATEST(0, TIMESTAMPDIFF(SECOND, d.started_at, :before)) / COALESCE(d.step_interval_sec, d.step_interval_min * 60)))
                        ORDER BY l.id
                        LIMIT :limit
                        """)
                .param("now", Utc.toDb(now))
                .param("before", Utc.toDb(now.minusSeconds(windowSeconds)))
                .param("limit", limit)
                .query(Long.class)
                .list();
    }
}
