package com.getit.notify;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * MQ 소비자가 발송에 실패한 메시지를 아웃박스 줄로 되돌린다(설계 §6.2·§6.3).
 *
 * <p>되돌린 줄은 원래 {@code delivery_key}를 유지한다. 같은 키의 줄이 이미 있으면(릴레이가 확정
 * 직후·삭제 직전에 죽은 경우) 새로 만들지 않고 그 줄을 갱신한다. 줄이 없을 때만 새로 만들며, 이때
 * 우선순위는 0이다 — 5분 뒤 재시도는 더는 새치기가 필요 없다. 기존 줄을 갱신할 때는 우선순위를
 * 건드리지 않는다.
 *
 * <p><b>릴레이와의 경합은 두 순서다.</b>
 * <ul>
 *   <li>릴레이가 줄을 지운 뒤 되돌린다: 갱신이 없는 줄을 만나 낙관적 잠금 예외가 밖으로 나가고,
 *       호출자는 이를 기반 장애로 보고 메시지를 큐로 돌려보내 다시 받는다({@link ConsumerBackoff}).
 *       다시 받으면 줄이 없으므로 새로 만든다. 중복은 생겨도 유실은 없다.
 *   <li>되돌린 뒤 릴레이가 지우려 한다: {@code deleteIfUnchanged}가 {@code next_attempt_at}·
 *       {@code attempt_count}·{@code abandoned_at}(그리고 내용)이 읽은 때와 같을 때만 지우므로, 되돌린
 *       줄은 지워지지 않고 나중에 다시 나간다.
 * </ul>
 */
@Component
public class DeliveryRescheduler {

    private static final Logger log = LoggerFactory.getLogger(DeliveryRescheduler.class);

    static final Duration RATE_LIMIT_DELAY = Duration.ofMinutes(1);

    private final NotificationDeliveryRepository deliveries;

    public DeliveryRescheduler(NotificationDeliveryRepository deliveries) {
        this.deliveries = deliveries;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void retryLater(NotificationMessage m) {
        Instant now = Instant.now();
        int attempt = m.attemptCount() + 1;
        upsert(m, now, row -> row.rescheduled(attempt, now.plus(NotificationDeliveryService.RETRY_DELAY),
                NotificationDeliveryService.MAX_ATTEMPTS, now));
        if (attempt >= NotificationDeliveryService.MAX_ATTEMPTS) {
            log.warn("알림 발송을 포기했다. key={}, channel={}, attempt={}",
                    m.deliveryKey(), m.channel(), attempt);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void rateLimited(NotificationMessage m) {
        Instant now = Instant.now();
        upsert(m, now, row -> row.postponed(now.plus(RATE_LIMIT_DELAY)));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void abandon(NotificationMessage m) {
        abandon(m, "확정 거절");
    }

    /** @param reason 로그에 남길 포기 사유(예: 확정 거절, 1069 시간 상한) */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void abandon(NotificationMessage m, String reason) {
        Instant now = Instant.now();
        upsert(m, now, row -> row.abandoned(now));
        log.warn("알림 발송을 포기했다. reason={}, key={}, channel={}", reason, m.deliveryKey(), m.channel());
    }

    private void upsert(NotificationMessage m, Instant now, Consumer<NotificationDelivery> change) {
        NotificationDelivery row = deliveries.findByDeliveryKey(m.deliveryKey())
                .orElseGet(() -> {
                    NotificationDelivery created = NotificationDelivery.create(m.userId(), m.channel(),
                            m.notificationId(), m.title(), m.body(), m.path(), null, now, 0, m.deliveryKey());
                    // 재생성 줄의 횟수는 메시지가 들고 온 값에서 이어진다.
                    created.rescheduled(m.attemptCount(), now, Integer.MAX_VALUE, now);
                    return created;
                });
        change.accept(row);
        deliveries.save(row);
    }
}
