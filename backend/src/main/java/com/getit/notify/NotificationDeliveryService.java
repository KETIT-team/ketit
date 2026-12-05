package com.getit.notify;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 대기줄 줄 하나를 발송하고 결과를 정리한다. 정본은 {@code AP-NOTIFY-001~002}와 설계 §5.3이다.
 *
 * <p><b>줄마다 자기 트랜잭션이다.</b> {@code REQUIRES_NEW}로 강제한다({@code AutoConfirmService}와
 * 같은 이유) — 지금은 이 메서드를 트랜잭션 밖에서만 부르지만, 그 전제가 애너테이션이 아니라
 * 호출자의 관례에만 있으면 나중에 트랜잭션 안에서 부르는 호출이 생겨도 조용히 깨진다.
 *
 * <p>발송 예외를 이 메서드 안에서 잡는다. 그래서 시도 횟수 증가와 다음 시도 시각 연기가 함께
 * 커밋된다 — 예외를 밖으로 던지면 그 기록까지 롤백되어 같은 줄을 영원히 재시도한다.
 */
@Service
public class NotificationDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(NotificationDeliveryService.class);

    /** 설계 §5.2의 값이다. */
    static final int MAX_ATTEMPTS = 5;
    static final Duration RETRY_DELAY = Duration.ofMinutes(5);

    private final NotificationDeliveryRepository deliveries;
    private final Map<String, NotificationChannel> channels;

    public NotificationDeliveryService(NotificationDeliveryRepository deliveries,
            List<NotificationChannel> channels) {
        this.deliveries = deliveries;
        this.channels = channels.stream()
                .collect(Collectors.toMap(NotificationChannel::name, Function.identity()));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deliver(Long deliveryId) {
        NotificationDelivery delivery = deliveries.findById(deliveryId).orElse(null);
        if (delivery == null || delivery.getAbandonedAt() != null) {
            // 다른 주기가 이미 처리했거나 포기한 줄이다.
            return;
        }

        NotificationChannel channel = channels.get(delivery.getChannel());
        if (channel == null) {
            // 채널 빈이 이 JVM에 없다 — 설정 키가 빠진 오설정이다. 회원이 끈 것과 달리 발송
            // 대상이 전부 조용히 사라지는 사고이므로 info가 아니라 warn으로 남긴다.
            log.warn("채널 빈이 없어 줄을 지운다. 설정 누락일 수 있다. delivery={}, channel={}",
                    deliveryId, delivery.getChannel());
            deliveries.delete(delivery);
            return;
        }
        if (!channel.canSend(delivery.getUserId())) {
            // 등록 이후 회원이 수단을 껐다. 정상 흐름이라 info로 남긴다. 재시도해도 결과가 같다.
            log.info("보낼 수 없는 줄을 지운다. delivery={}, channel={}", deliveryId, delivery.getChannel());
            deliveries.delete(delivery);
            return;
        }

        try {
            channel.send(delivery.getUserId(), delivery);
            deliveries.delete(delivery);
        } catch (RuntimeException e) {
            Instant now = Instant.now();
            delivery.failed(now.plus(RETRY_DELAY), MAX_ATTEMPTS, now);
            if (delivery.getAbandonedAt() != null) {
                log.warn("알림 발송을 포기했다. delivery={}, channel={}, attempt={}",
                        deliveryId, delivery.getChannel(), delivery.getAttemptCount(), e);
            } else {
                log.warn("알림 발송에 실패했다. delivery={}, channel={}, attempt={}",
                        deliveryId, delivery.getChannel(), delivery.getAttemptCount(), e);
            }
        }
    }
}
