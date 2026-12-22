package com.getit.account;

import com.getit.common.time.Utc;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 기간이 지난 임시 정지를 푼다({@code ACC-SANCT-006}).
 *
 * <p><b>매물은 건드리지 않는다.</b> 정지로 내려간 매물은 판매자가 직접 되살린다({@code LIST-STATE-006}) —
 * 정지 기간에 가격이나 사정이 달라졌을 수 있다.
 *
 * <p>UPDATE 한 문장이라 배치도 항목별 트랜잭션도 없다. 조건에 {@code TEMPORARILY_SUSPENDED}가 들어 있어
 * 그사이 영구 정지로 바뀐 판매자는 걸리지 않는다.
 */
@Component
@ConditionalOnProperty(name = "getit.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SellerSuspensionExpiryScheduler {

    private static final Logger log = LoggerFactory.getLogger(SellerSuspensionExpiryScheduler.class);

    private final JdbcClient jdbcClient;

    public SellerSuspensionExpiryScheduler(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Scheduled(fixedDelayString = "${getit.scheduling.seller-suspension-interval:PT1M}")
    public void liftElapsed() {
        int lifted = lift(Instant.now());
        if (lifted > 0) {
            log.info("임시 정지 {}건을 풀었다.", lifted);
        }
    }

    int lift(Instant now) {
        return jdbcClient.sql("""
                        UPDATE `user`
                        SET seller_status = 'ACTIVE', sell_suspended_until = NULL, updated_at = UTC_TIMESTAMP(6)
                        WHERE seller_status = 'TEMPORARILY_SUSPENDED' AND sell_suspended_until <= :now
                        """)
                .param("now", Utc.toDb(now))
                .update();
    }
}
