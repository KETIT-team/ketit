package com.getit.notify;

import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 아웃박스 줄을 RabbitMQ로 옮기고, 브로커의 수신 확인을 받은 뒤에만 지운다(설계 §6.1).
 *
 * <p>커밋 직후 깨움({@link NotificationEnqueuedEvent})과 고정 주기 틱이 모두 단일 스레드 실행기로
 * 넘어간다. 이미 대기 중인 실행이 있으면 합친다. 발행은 기본 교환기에 큐 이름을 라우팅 키로
 * 보낸다. 확인 실패·브로커 장애에서는 줄을 그대로 두므로 다음 주기에 다시 나가고, 그 사이 이미
 * 도착한 메시지는 소비자가 {@code deliveryKey}로 거른다.
 *
 * <p>채널을 모르는 줄은 발행하지 않고 경고만 남기며 지우지도 않는다.
 */
@Component
@ConditionalOnProperty(name = "getit.scheduling.enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(name = "getit.notification.transport", havingValue = "rabbit",
        matchIfMissing = true)
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private static final int HIGH_PRIORITY = 5;

    private static final Map<String, String> QUEUE_BY_CHANNEL = Map.of(
            "WEB_PUSH", NotificationRabbitConfig.PUSH_QUEUE,
            "SMS", NotificationRabbitConfig.SMS_QUEUE);

    private final RabbitTemplate rabbitTemplate;
    private final NotificationDeliveryRepository deliveries;
    private final NotificationTransportProperties properties;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "outbox-relay");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean pending = new AtomicBoolean(false);

    public OutboxRelay(RabbitTemplate rabbitTemplate, NotificationDeliveryRepository deliveries,
            NotificationTransportProperties properties) {
        this.rabbitTemplate = rabbitTemplate;
        this.deliveries = deliveries;
        this.properties = properties;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onEnqueued(NotificationEnqueuedEvent event) {
        wake();
    }

    @Scheduled(fixedDelayString = "${getit.notification.relay-tick:PT1S}")
    void tick() {
        wake();
    }

    private void wake() {
        if (!pending.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(this::drain);
        } catch (RuntimeException e) {
            pending.set(false);
        }
    }

    private void drain() {
        pending.set(false);
        try {
            while (relayOnce() > 0) {
                // 배치가 다 찼을 수 있으니 한 번 더 돈다. 0이 나오면 멈춘다.
            }
        } catch (RuntimeException e) {
            log.warn("아웃박스 릴레이 실행이 실패했다. 다음 주기에 다시 시도한다.", e);
        }
    }

    /** 보낼 때가 된 줄을 한 배치만큼 발행하고 확인 뒤 지운다. 발행·삭제한 줄 수를 돌려준다. */
    int relayOnce() {
        List<Long> ids = deliveries.findDue(Instant.now(), properties.relayBatch());
        if (ids.isEmpty()) {
            return 0;
        }
        Map<Long, NotificationDelivery> byId = new java.util.HashMap<>();
        deliveries.findAllById(ids).forEach(row -> byId.put(row.getId(), row));
        List<NotificationDelivery> rows = new ArrayList<>();
        for (Long id : ids) {
            NotificationDelivery row = byId.get(id);
            if (row == null) {
                continue;
            }
            if (!QUEUE_BY_CHANNEL.containsKey(row.getChannel())) {
                log.warn("알 수 없는 채널의 발송 줄을 건너뛴다. id={}, channel={}", id, row.getChannel());
                continue;
            }
            rows.add(row);
        }
        if (rows.isEmpty()) {
            return 0;
        }
        try {
            rabbitTemplate.invoke(ops -> {
                for (NotificationDelivery row : rows) {
                    int priority = row.getPriority() > 0 ? HIGH_PRIORITY : 0;
                    ops.send("", QUEUE_BY_CHANNEL.get(row.getChannel()),
                            NotificationMessage.from(row).toAmqp(priority));
                }
                ops.waitForConfirmsOrDie(properties.confirmTimeout().toMillis());
                return null;
            });
        } catch (AmqpException e) {
            log.warn("알림을 큐로 옮기지 못했다. 줄은 그대로 두고 다음 주기에 다시 시도한다. count={}",
                    rows.size(), e);
            return 0;
        }
        for (NotificationDelivery row : rows) {
            // 발행하는 사이 소비자가 줄을 되돌렸다면 지우지 않는다. 그 줄은 나중에 다시 나간다.
            if (deliveries.deleteIfUnchanged(row.getId(), row.getNextAttemptAt(),
                    row.getAttemptCount()) == 0) {
                log.info("발행 중 줄이 바뀌어 지우지 않았다. 다시 릴레이된다. id={}, key={}",
                        row.getId(), row.getDeliveryKey());
            }
        }
        return rows.size();
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
