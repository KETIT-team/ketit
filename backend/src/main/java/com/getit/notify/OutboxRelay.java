package com.getit.notify;

import com.rabbitmq.client.ReturnListener;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.support.DefaultMessagePropertiesConverter;
import org.springframework.amqp.rabbit.support.MessagePropertiesConverter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 아웃박스 줄을 RabbitMQ로 옮기고, 브로커의 수신 확인을 받은 뒤에만 지운다(설계 §6.1).
 *
 * <p>커밋 직후 깨움({@link NotificationEnqueuedEvent})과 고정 주기 틱이 모두 단일 스레드 실행기로
 * 넘어간다. 이미 대기 중인 실행이 있으면 합친다. 발행은 기본 교환기에 큐 이름을 라우팅 키로,
 * {@code mandatory}로 보낸다. 확인 실패·브로커 장애·반송(큐 없음)에서는 줄을 그대로 두므로 다음
 * 주기에 다시 나가고, 그 사이 이미 도착한 메시지는 소비자가 {@code deliveryKey}로 거른다.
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

    private static final MessagePropertiesConverter PROPERTIES = new DefaultMessagePropertiesConverter();

    private static final Map<String, String> DEFAULT_QUEUE_BY_CHANNEL = Map.of(
            "WEB_PUSH", NotificationRabbitConfig.PUSH_QUEUE,
            "SMS", NotificationRabbitConfig.SMS_QUEUE);

    private final RabbitTemplate rabbitTemplate;
    private final NotificationDeliveryRepository deliveries;
    private final NotificationTransportProperties properties;
    private final Map<String, String> queueByChannel;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "outbox-relay");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean pending = new AtomicBoolean(false);

    @Autowired
    public OutboxRelay(RabbitTemplate rabbitTemplate, NotificationDeliveryRepository deliveries,
            NotificationTransportProperties properties) {
        this(rabbitTemplate, deliveries, properties, DEFAULT_QUEUE_BY_CHANNEL);
    }

    /** 채널→큐 대응을 바꿔 끼운다. 없는 큐로 발행하는 경우를 재현하는 테스트용이다. */
    OutboxRelay(RabbitTemplate rabbitTemplate, NotificationDeliveryRepository deliveries,
            NotificationTransportProperties properties, Map<String, String> queueByChannel) {
        this.rabbitTemplate = rabbitTemplate;
        this.deliveries = deliveries;
        this.properties = properties;
        this.queueByChannel = Map.copyOf(queueByChannel);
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

    /**
     * 보낼 때가 된 줄을 한 배치만큼 발행하고 확인 뒤 지운다. 컨펌을 받고 큐에 들어간(반송되지 않은) 줄
     * 수를 돌려준다. 0이면 {@link #drain}이 멈춘다 — 반송된 줄만 남았을 때 같은 실행 안에서 계속 다시
     * 발행하지 않게 하려는 것이다.
     */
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
            if (!queueByChannel.containsKey(row.getChannel())) {
                log.warn("알 수 없는 채널의 발송 줄을 건너뛴다. id={}, channel={}", id, row.getChannel());
                continue;
            }
            rows.add(row);
        }
        if (rows.isEmpty()) {
            return 0;
        }
        // 큐가 없으면 기본 교환기는 메시지를 버리고도 컨펌을 준다. mandatory로 발행해 반송된 것을 모은다.
        // 브로커는 반송(basic.return)을 컨펌(basic.ack)보다 먼저 보내고 클라이언트는 같은 수신 스레드에서
        // 차례로 처리하므로, waitForConfirmsOrDie가 돌아왔을 때 이 집합은 이미 채워져 있다.
        Set<String> returned = ConcurrentHashMap.newKeySet();
        ReturnListener onReturn = (replyCode, replyText, exchange, routingKey, props, body) -> {
            if (props != null && props.getMessageId() != null) {
                returned.add(props.getMessageId());
            }
        };
        try {
            rabbitTemplate.invoke(ops -> {
                ops.execute(channel -> {
                    channel.addReturnListener(onReturn);
                    return null;
                });
                try {
                    for (NotificationDelivery row : rows) {
                        int priority = row.getPriority() > 0 ? HIGH_PRIORITY : 0;
                        Message message = NotificationMessage.from(row).toAmqp(priority);
                        String queue = queueByChannel.get(row.getChannel());
                        ops.execute(channel -> {
                            channel.basicPublish("", queue, true, PROPERTIES.fromMessageProperties(
                                    message.getMessageProperties(), StandardCharsets.UTF_8.name()),
                                    message.getBody());
                            return null;
                        });
                    }
                    ops.waitForConfirmsOrDie(properties.confirmTimeout().toMillis());
                } finally {
                    removeReturnListener(ops, onReturn);
                }
                return null;
            });
        } catch (AmqpException e) {
            log.warn("알림을 큐로 옮기지 못했다. 줄은 그대로 두고 다음 주기에 다시 시도한다. count={}",
                    rows.size(), e);
            return 0;
        }
        int routed = 0;
        for (NotificationDelivery row : rows) {
            if (returned.contains(row.getDeliveryKey())) {
                // 컨펌은 왔지만 어느 큐에도 들어가지 않았다. 지우면 조용히 사라지므로 남긴다.
                log.warn("큐가 없어 발행이 반송됐다. 줄은 그대로 두고 다음 주기에 다시 시도한다. id={}, key={}, queue={}",
                        row.getId(), row.getDeliveryKey(), queueByChannel.get(row.getChannel()));
                continue;
            }
            routed++;
            // 발행하는 사이 소비자가 줄을 되돌렸거나 채팅 합치기가 내용을 바꿨다면 지우지 않는다.
            // 그 줄은 나중에 다시 나간다.
            if (deliveries.deleteIfUnchanged(row.getId(), row.getNextAttemptAt(),
                    row.getAttemptCount(), row.getTitle(), row.getBody(), row.getPath()) == 0) {
                log.info("발행 중 줄이 바뀌어 지우지 않았다. 다시 릴레이된다. id={}, key={}",
                        row.getId(), row.getDeliveryKey());
            }
        }
        return routed;
    }

    private static void removeReturnListener(RabbitOperations ops, ReturnListener listener) {
        try {
            ops.execute(channel -> channel.removeReturnListener(listener));
        } catch (RuntimeException e) {
            // 채널이 이미 닫혔다면 리스너도 함께 사라졌다. 원래 예외를 가리지 않는다.
            log.debug("반송 리스너를 떼지 못했다(채널이 닫힌 것으로 본다).", e);
        }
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
