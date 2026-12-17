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

/**
 * 대기줄 줄 하나를 발송하고 결과를 정리한다. 정본은 {@code AP-NOTIFY-001~002}와 설계 §5.3이다.
 *
 * <p><b>이 클래스는 트랜잭션을 열지 않는다.</b> 줄을 읽고, 트랜잭션 밖에서 보내고, 결과만
 * {@link NotificationDeliveryTransactions}의 짧은 트랜잭션에 적는다. 예전에는 발송까지 한
 * 트랜잭션이라, 푸시 서비스 하나가 응답하지 않으면 DB 커넥션과 열린 트랜잭션을 그동안 붙잡았다.
 *
 * <p>발송 예외는 여기서 잡아 실패로 적는다. 밖으로 던지면 시도 횟수가 오르지 않아 같은 줄을
 * 영원히 재시도한다.
 */
@Service
public class NotificationDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(NotificationDeliveryService.class);

    /** 설계 §5.2의 값이다. */
    private static final int MAX_ATTEMPTS = 5;
    private static final Duration RETRY_DELAY = Duration.ofMinutes(5);

    private final NotificationDeliveryRepository deliveries;
    private final NotificationDeliveryTransactions transactions;
    private final Map<String, NotificationChannel> channels;

    public NotificationDeliveryService(NotificationDeliveryRepository deliveries,
            NotificationDeliveryTransactions transactions, List<NotificationChannel> channels) {
        this.deliveries = deliveries;
        this.transactions = transactions;
        this.channels = channels.stream()
                .collect(Collectors.toMap(NotificationChannel::name, Function.identity()));
    }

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
            transactions.remove(delivery);
            return;
        }
        if (!channel.canSend(delivery.getUserId())) {
            // 등록 이후 회원이 수단을 껐다. 정상 흐름이라 info로 남긴다. 재시도해도 결과가 같다.
            log.info("보낼 수 없는 줄을 지운다. delivery={}, channel={}", deliveryId, delivery.getChannel());
            transactions.remove(delivery);
            return;
        }

        try {
            channel.send(delivery.getUserId(), delivery);
        } catch (RuntimeException e) {
            recordFailure(delivery, e);
            return;
        }
        transactions.remove(delivery);
    }

    private void recordFailure(NotificationDelivery delivery, RuntimeException cause) {
        Instant now = Instant.now();
        transactions.recordFailure(delivery, now.plus(RETRY_DELAY), MAX_ATTEMPTS, now).ifPresentOrElse(
                failed -> log.warn("알림 발송{}. delivery={}, channel={}, attempt={}",
                        failed.getAbandonedAt() != null ? "을 포기했다" : "에 실패했다",
                        failed.getId(), failed.getChannel(), failed.getAttemptCount(), cause),
                () -> log.warn("알림 발송에 실패했지만 그 사이 새 내용으로 바뀌어 다음 차례에 다시 보낸다. "
                        + "delivery={}, channel={}", delivery.getId(), delivery.getChannel(), cause));
    }
}
