package com.getit.common.idempotency;

import com.getit.common.time.Utc;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 보관 기간이 지난 멱등 레코드를 지운다(ERD §4.4, {@code ix_idempotency_created}).
 *
 * <p>멱등 레코드는 재요청에 원 응답을 돌려주려고 두는 것이라 영원히 둘 이유가 없다. 지워도 되는 근거가 둘이다.
 * {@code payment.idempotency_key}는 FK 없는 논리 참조라 행 삭제를 막지 않는다. 그리고 수동·제안가 구매의
 * 재요청은 레코드 없이도 {@code provider_order_id}로 앞 결제를 찾는다(trade-api §1.5).
 *
 * <p>보관 기간 30일은 토스가 같은 멱등키를 기억하는 15일보다 길다. 제공자가 그 키를 기억하는 동안은 우리도
 * 원 응답을 재생한다는 뜻이다. 실제 재시도는 몇 초에서 몇 분 안에 온다. 처리 중인 채 30일이 지난 행도 함께
 * 지운다 — 5분이 지나면 이미 버려진 것으로 본다(IdempotencyService#ABANDONED_AFTER).
 */
@Component
public class IdempotencyRecordPurger {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyRecordPurger.class);

    static final Duration RETENTION = Duration.ofDays(30);
    /** 한 번에 지우는 행 수. 큰 DELETE 하나가 잠금을 오래 쥐지 않게 하고, 남은 것은 다음 주기가 잇는다. */
    static final int BATCH = 1000;

    private final JdbcClient jdbc;

    public IdempotencyRecordPurger(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Scheduled(fixedDelayString = "${getit.scheduling.idempotency-purge-interval:PT1H}")
    public void purgeExpired() {
        int purged = purge(Instant.now());
        if (purged > 0) {
            log.info("보관 기간이 지난 멱등 레코드를 지웠다. count={}", purged);
        }
    }

    /** 지운 행 수. 시각을 받는 이유는 테스트가 경계를 고정하기 위해서다. */
    public int purge(Instant now) {
        return jdbc.sql("""
                        DELETE FROM idempotency_record
                        WHERE created_at < :before
                        ORDER BY created_at
                        LIMIT :batch
                        """)
                .param("before", Utc.toDb(now.minus(RETENTION)))
                .param("batch", BATCH)
                .update();
    }
}
