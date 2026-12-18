package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.AmqpTimeoutException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/** 릴레이 한 번의 동작(설계 §6.1). 릴레이를 직접 만들어 쓰므로 스케줄링은 끈다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class OutboxRelayTest {

    private static final long USER = 6402L;

    @Autowired NotificationDeliveryRepository repository;
    @Autowired RabbitTemplate rabbitTemplate;
    @Autowired AmqpAdmin amqpAdmin;
    @Autowired JdbcClient jdbcClient;
    @Autowired NotificationPublisher publisher;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    private final NotificationTransportProperties props = new NotificationTransportProperties(
            NotificationTransportProperties.Transport.RABBIT, 20, Duration.ofSeconds(1),
            Duration.ofSeconds(3), Duration.ofSeconds(10), List.of(Duration.ofSeconds(1)), 5);

    @BeforeEach
    void setUp() {
        cleanUp();
        jdbcClient.sql("""
                INSERT INTO user (id, email, password_hash, nickname, encore_vibe_score,
                                  seller_status, role, point_balance, version,
                                  created_at, updated_at)
                VALUES (:id, 'relay@relay.test', 'x', '릴레이', 50, 'ACTIVE', 'USER', 0, 0, :now, :now)
                """).param("id", USER).param("now", Utc.toDb(Instant.now())).update();
    }

    @AfterEach
    void cleanUp() {
        jdbcClient.sql("DELETE FROM notification_delivery WHERE user_id = :u").param("u", USER).update();
        jdbcClient.sql("DELETE FROM user WHERE id = :u").param("u", USER).update();
        amqpAdmin.purgeQueue(NotificationRabbitConfig.PUSH_QUEUE, true);
        amqpAdmin.purgeQueue(NotificationRabbitConfig.SMS_QUEUE, true);
    }

    private OutboxRelay relay() {
        return new OutboxRelay(rabbitTemplate, repository, props);
    }

    private NotificationDelivery save(String channel, int priority, Instant due) {
        return repository.save(NotificationDelivery.create(USER, channel, null, "제목", "본문", null, null,
                due, priority, java.util.UUID.randomUUID().toString()));
    }

    private long count() {
        return repository.count();
    }

    @Test
    void publishesThenDeletesAfterConfirm() {
        Instant past = Instant.now().minusSeconds(5);
        NotificationDelivery a = save("WEB_PUSH", 0, past);
        NotificationDelivery b = save("WEB_PUSH", 0, past);
        NotificationDelivery c = save("SMS", 0, past);

        assertThat(relay().relayOnce()).isEqualTo(3);

        assertThat(count()).isZero();
        Message m1 = rabbitTemplate.receive(NotificationRabbitConfig.PUSH_QUEUE, 3000);
        Message m2 = rabbitTemplate.receive(NotificationRabbitConfig.PUSH_QUEUE, 3000);
        Message m3 = rabbitTemplate.receive(NotificationRabbitConfig.SMS_QUEUE, 3000);
        assertThat(m1).isNotNull();
        assertThat(m2).isNotNull();
        assertThat(m3).isNotNull();
        assertThat(rabbitTemplate.receive(NotificationRabbitConfig.PUSH_QUEUE, 200)).isNull();
        assertThat(java.util.List.of(
                (String) m1.getMessageProperties().getHeader("deliveryKey"),
                (String) m2.getMessageProperties().getHeader("deliveryKey")))
                .containsExactlyInAnyOrder(a.getDeliveryKey(), b.getDeliveryKey());
        assertThat((String) m3.getMessageProperties().getHeader("deliveryKey")).isEqualTo(c.getDeliveryKey());
        assertThat(NotificationMessage.fromAmqp(m3).title()).isEqualTo("제목");
    }

    @Test
    void publishesHighPriorityFirst() {
        Instant past = Instant.now().minusSeconds(60);
        for (int i = 0; i < 25; i++) {
            save("WEB_PUSH", 0, past);
        }
        NotificationDelivery high = save("WEB_PUSH", 1, Instant.now().minusSeconds(1));

        assertThat(relay().relayOnce()).isEqualTo(20);

        // 높은 우선순위 줄은 배치에 들어갔고, 큐도 그것을 먼저 내준다.
        Message first = rabbitTemplate.receive(NotificationRabbitConfig.PUSH_QUEUE, 3000);
        assertThat(first).isNotNull();
        assertThat(first.getMessageProperties().getPriority()).isEqualTo(5);
        assertThat((String) first.getMessageProperties().getHeader("deliveryKey"))
                .isEqualTo(high.getDeliveryKey());
        assertThat(count()).isEqualTo(6);
    }

    @Test
    void relayKeepsRowsWhenBrokerUnavailable() {
        save("WEB_PUSH", 0, Instant.now().minusSeconds(5));
        RabbitTemplate broken = mock(RabbitTemplate.class);
        when(broken.invoke(any())).thenThrow(new AmqpConnectException(new java.io.IOException("down")));

        assertThat(new OutboxRelay(broken, repository, props).relayOnce()).isZero();

        assertThat(count()).isEqualTo(1);
    }

    @Test
    void keepsRowsWhenConfirmFails() throws Exception {
        save("WEB_PUSH", 0, Instant.now().minusSeconds(5));
        RabbitTemplate template = mock(RabbitTemplate.class);
        RabbitOperations ops = mock(RabbitOperations.class);
        org.mockito.Mockito.doThrow(new AmqpTimeoutException("no confirm"))
                .when(ops).waitForConfirmsOrDie(org.mockito.ArgumentMatchers.anyLong());
        when(template.invoke(any())).thenAnswer(inv ->
                ((RabbitOperations.OperationsCallback<?>) inv.getArgument(0)).doInRabbit(ops));

        assertThat(new OutboxRelay(template, repository, props).relayOnce()).isZero();

        assertThat(count()).isEqualTo(1);
    }

    @Test
    void skipsAbandonedRows() {
        NotificationDelivery dead = save("WEB_PUSH", 0, Instant.now().minusSeconds(5));
        dead.failed(Instant.now(), 1, Instant.now());
        repository.save(dead);

        assertThat(relay().relayOnce()).isZero();

        assertThat(rabbitTemplate.receive(NotificationRabbitConfig.PUSH_QUEUE, 200)).isNull();
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void leavesRowsWithUnknownChannel() {
        save("EMAIL", 0, Instant.now().minusSeconds(5));

        assertThat(relay().relayOnce()).isZero();

        assertThat(count()).isEqualTo(1);
    }

    @Test
    void keepsRowsReturnedAsUnroutable() {
        // 큐가 없으면 기본 교환기는 메시지를 버리고도 컨펌을 준다. mandatory 반송으로 그 줄을 알아내야 한다.
        NotificationDelivery lost = save("WEB_PUSH", 0, Instant.now().minusSeconds(5));
        NotificationDelivery routed = save("SMS", 0, Instant.now().minusSeconds(5));
        OutboxRelay relay = new OutboxRelay(rabbitTemplate, repository, props, java.util.Map.of(
                "WEB_PUSH", "notify.no-such-queue", "SMS", NotificationRabbitConfig.SMS_QUEUE));

        assertThat(relay.relayOnce()).isEqualTo(1);

        assertThat(repository.findById(lost.getId())).isPresent();
        assertThat(repository.findById(routed.getId())).isEmpty();
        assertThat(rabbitTemplate.receive(NotificationRabbitConfig.SMS_QUEUE, 3000)).isNotNull();
    }

    @Test
    void keepsRowRefreshedWhilePublishing() {
        // 릴레이가 줄을 읽어 발행하는 사이 같은 방의 새 메시지가 그 줄의 내용을 바꿨다(설계 §6.5).
        // 지우면 가장 최근 메시지의 푸시가 나가지 않는다.
        NotificationDelivery chat = repository.save(NotificationDelivery.create(USER, "WEB_PUSH", null,
                "새 메시지", "첫 메시지", "/chat/12", "CHAT_ROOM:12", Instant.now().minusSeconds(5), 0,
                java.util.UUID.randomUUID().toString()));
        RabbitTemplate template = mock(RabbitTemplate.class);
        when(template.invoke(any())).thenAnswer(invocation -> {
            new org.springframework.transaction.support.TransactionTemplate(transactionManager)
                    .executeWithoutResult(status -> publisher.enqueue(USER, "WEB_PUSH", null, "새 메시지",
                            "둘째 메시지", "/chat/12", "CHAT_ROOM:12", Instant.now(), 0));
            return null; // 발행과 컨펌까지 끝난 것으로 친다.
        });

        new OutboxRelay(template, repository, props).relayOnce();

        assertThat(repository.findById(chat.getId())).get()
                .extracting(NotificationDelivery::getBody).isEqualTo("둘째 메시지");
    }
}
