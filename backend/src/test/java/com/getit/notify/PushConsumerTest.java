package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.mockito.Mockito;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * 웹 푸시 소비자(설계 §6.2). 실제 RabbitMQ·MySQL을 쓰고 {@link WebPushSender}만 목으로 바꾼다.
 * 릴레이 틱은 한 시간으로 늘려 테스트 중 아웃박스 줄이 큐로 다시 나가지 않게 한다.
 */
// 실제 대기로 수십 초를 쓴다. CI는 PR에서 빼고 develop·master push에서만 돌린다(build.gradle의 skipSlow).
@Tag("slow")
@SpringBootTest(properties = {
        "getit.scheduling.enabled=true",
        "getit.notification.relay-tick=PT1H",
        // DB 장애 재투입 대기를 줄여 배달 한도(3)를 넘는 횟수를 몇 초 안에 재현한다.
        "getit.notification.consumer-backoff=PT0.1S",
        "getit.push.vapid.public-key=BCE1z9Oi3ZtD-iVeyClm5Inib0p0JyMS3j-8x6zf6-7tB8LGtwkdrgBShUw22_N0eFQwrVJTb40Jx7RqeuUHDGo",
        "getit.push.vapid.private-key=0_VWi7SefKJPtV9Vl5FzQCGgKL9Gx9u0QBl1F5GUES4",
        "getit.push.vapid.subject=https://j15b105.p.ssafy.io"
})
@Import(TestcontainersConfiguration.class)
// 이 컨텍스트의 소비자가 캐시에 남으면 같은 브로커의 notify.push를 다른 클래스(NotificationMqReliabilityTest)가 보낸 메시지까지 삼킨다.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class PushConsumerTest {

    private static final long USER = 6601L;

    @MockitoBean WebPushSender sender;
    @MockitoSpyBean PushSubscriptionRepository subscriptions;

    @Autowired RabbitTemplate rabbitTemplate;
    @Autowired AmqpAdmin amqpAdmin;
    @Autowired JdbcClient jdbcClient;
    @Autowired NotificationDeliveryRepository deliveries;

    @BeforeEach
    void setUp() {
        cleanUp();
        jdbcClient.sql("""
                INSERT INTO user (id, email, password_hash, nickname, encore_vibe_score,
                                  seller_status, role, point_balance, version,
                                  created_at, updated_at)
                VALUES (:id, 'pushc@consumer.test', 'x', '푸시소비', 50, 'ACTIVE', 'USER', 0, 0, :now, :now)
                """).param("id", USER).param("now", Utc.toDb(Instant.now())).update();
    }

    @AfterEach
    void cleanUp() {
        jdbcClient.sql("DELETE FROM push_subscription WHERE user_id = :u").param("u", USER).update();
        jdbcClient.sql("DELETE FROM notification_delivery WHERE user_id = :u").param("u", USER).update();
        jdbcClient.sql("DELETE FROM sms_send_attempt WHERE user_id = :u").param("u", USER).update();
        jdbcClient.sql("DELETE FROM user WHERE id = :u").param("u", USER).update();
        amqpAdmin.purgeQueue(NotificationRabbitConfig.PUSH_QUEUE, true);
        amqpAdmin.purgeQueue(NotificationRabbitConfig.DLQ, true);
    }

    private void subscribe(String endpoint) {
        jdbcClient.sql("""
                INSERT INTO push_subscription (user_id, endpoint, p256dh, auth, created_at)
                VALUES (:u, :e, 'k', 'a', :now)
                """).param("u", USER).param("e", endpoint).param("now", Utc.toDb(Instant.now())).update();
    }

    private long subscriptionCount() {
        return jdbcClient.sql("SELECT COUNT(*) FROM push_subscription WHERE user_id = :u")
                .param("u", USER).query(Long.class).single();
    }

    private NotificationMessage message(String key) {
        return new NotificationMessage(null, key, USER, "WEB_PUSH", null, "제목", "본문", "/p", 0);
    }

    private void publish(NotificationMessage m) {
        rabbitTemplate.send(NotificationRabbitConfig.PUSH_QUEUE, m.toAmqp(0));
    }

    /**
     * 소비자가 큐를 비웠는지. 쿼럼 큐의 메시지 수 통계는 늦게 갱신돼 믿을 수 없으므로, 직접 꺼내 보아
     * 아무것도 없음을 확인한다(소비자가 없으면 여기서 메시지가 나온다).
     */
    private void awaitQueueEmpty() {
        assertThat(rabbitTemplate.receive(NotificationRabbitConfig.PUSH_QUEUE, 1500)).isNull();
    }

    private long outboxRows() {
        return jdbcClient.sql("SELECT COUNT(*) FROM notification_delivery WHERE user_id = :u")
                .param("u", USER).query(Long.class).single();
    }

    @Test
    @DisplayName("보낸 뒤 ACK한다")
    void sendsThenAcks() {
        subscribe("https://fcm.googleapis.com/fcm/send/ok");
        when(sender.send(any(), anyString())).thenReturn(201);

        publish(message(UUID.randomUUID().toString()));

        verify(sender, timeout(5000).times(1)).send(any(), anyString());
        awaitQueueEmpty();
        // 재배달이 있었다면 여기서 두 번째 호출이 잡힌다.
        verify(sender, after(1000).times(1)).send(any(), anyString());
        assertThat(outboxRows()).isZero();
    }

    @Test
    @DisplayName("구독이 없으면 보내지 않고 ACK한다")
    void dropsWhenCannotSend() {
        publish(message(UUID.randomUUID().toString()));

        awaitQueueEmpty();
        verify(sender, after(500).never()).send(any(), anyString());
        assertThat(outboxRows()).isZero();
    }

    @Test
    @DisplayName("일시 실패는 같은 키로 아웃박스에 되돌리고 ACK한다")
    void transientFailureReturnsToOutbox() {
        subscribe("https://fcm.googleapis.com/fcm/send/down");
        when(sender.send(any(), anyString())).thenReturn(503);
        String key = UUID.randomUUID().toString();

        publish(message(key));

        awaitQueueEmpty();
        NotificationDelivery row = deliveries.findByDeliveryKey(key).orElseThrow();
        assertThat(row.getAttemptCount()).isEqualTo(1);
        assertThat(outboxRows()).isEqualTo(1);
        verify(sender, after(500).times(1)).send(any(), anyString());
    }

    @Test
    @DisplayName("410이면 구독을 지우고(ACC-PUSH-002) ACK한다")
    void goneSubscriptionDeletedAndAcked() {
        subscribe("https://fcm.googleapis.com/fcm/send/gone");
        when(sender.send(any(), anyString())).thenReturn(410);

        publish(message(UUID.randomUUID().toString()));

        verify(sender, timeout(5000).times(1)).send(any(), anyString());
        awaitQueueEmpty();
        assertThat(subscriptionCount()).isZero();
        verify(sender, after(500).times(1)).send(any(), anyString());
        assertThat(outboxRows()).isZero();
    }

    @Test
    @DisplayName("헤더가 깨진 메시지는 배달 한도 뒤 DLQ로 간다")
    void mappingErrorGoesToDlqAfterLimit() {
        MessageProperties props = new MessageProperties();
        props.setHeader("userId", USER); // deliveryKey·channel 없음
        rabbitTemplate.send(NotificationRabbitConfig.PUSH_QUEUE, new Message("{}".getBytes(), props));

        Message dead = rabbitTemplate.receive(NotificationRabbitConfig.DLQ, 15000);

        assertThat(dead).isNotNull();
        assertThat(rabbitTemplate.receive(NotificationRabbitConfig.DLQ, 300)).isNull();
        verify(sender, never()).send(any(), anyString());
    }

    @Test
    @DisplayName("DB가 배달 한도보다 오래 끊겨도 DLQ로 보내지 않고, 돌아오면 보낸다")
    void dbOutageLongerThanDeliveryLimitIsNotDeadLettered() {
        subscribe("https://fcm.googleapis.com/fcm/send/db-down");
        when(sender.send(any(), anyString())).thenReturn(201);
        // 배달 한도 3을 넘는 6번 동안 DB 연결을 못 얻는다. 리포지터리는 인터페이스라 callRealMethod가
        // 안 되므로, 마지막 실패에서 스텁을 지워 이후 호출이 진짜 빈으로 가게 한다.
        int outageCalls = 6;
        AtomicInteger failures = new AtomicInteger();
        doAnswer(invocation -> {
            if (failures.incrementAndGet() >= outageCalls) {
                Mockito.reset(subscriptions);
            }
            throw new CannotGetJdbcConnectionException("주입한 장애: DB 연결을 얻지 못함");
        }).when(subscriptions).existsByUserId(USER);

        publish(message(UUID.randomUUID().toString()));

        verify(sender, timeout(10000).times(1)).send(any(), anyString());
        assertThat(failures.get()).isEqualTo(outageCalls);
        assertThat(rabbitTemplate.receive(NotificationRabbitConfig.DLQ, 500)).isNull();
        awaitQueueEmpty();
    }
}
