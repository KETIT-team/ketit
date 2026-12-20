package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

import com.getit.TestcontainersConfiguration;
import com.getit.account.SmsSendResult;
import com.getit.common.time.Utc;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * 문자 소비자(설계 §6.3). 실제 RabbitMQ·MySQL을 쓰고 솔라피는 {@link FakeSmsSender}로 바꾼다.
 * 릴레이 틱은 한 시간으로 늘려 되돌린 아웃박스 줄이 테스트 중 큐로 다시 나가지 않게 한다.
 */
// 실제 대기로 수십 초를 쓴다. CI는 PR에서 빼고 develop·master push에서만 돌린다(build.gradle의 skipSlow).
@Tag("slow")
@SpringBootTest(properties = {
        "getit.scheduling.enabled=true",
        "getit.notification.relay-tick=PT1H",
        // DB 장애 재투입 대기를 줄여 배달 한도(3)를 넘는 횟수를 몇 초 안에 재현한다.
        "getit.notification.consumer-backoff=PT0.1S"
})
@Import({TestcontainersConfiguration.class, SmsConsumerTest.FakeSolapi.class})
// 이 컨텍스트의 소비자가 캐시에 남으면 같은 브로커의 notify.sms를 다른 클래스가 보낸 메시지까지 삼킨다(PushConsumerTest와 같다).
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SmsConsumerTest {

    private static final long USER = 6801L;
    private static final String PHONE = "01012345678";

    @TestConfiguration
    static class FakeSolapi {
        @Bean
        @Primary
        FakeSmsSender fakeSmsSender() {
            return new FakeSmsSender();
        }
    }

    @Autowired FakeSmsSender sms;
    @MockitoSpyBean SmsSendAttemptRepository attemptRepository;
    @Autowired RabbitTemplate rabbitTemplate;
    @Autowired AmqpAdmin amqpAdmin;
    @Autowired JdbcClient jdbcClient;
    @Autowired NotificationDeliveryRepository deliveries;

    @BeforeEach
    void setUp() {
        cleanUp();
        sms.reset();
        Object now = Utc.toDb(Instant.now());
        jdbcClient.sql("""
                INSERT INTO user (id, email, password_hash, nickname, encore_vibe_score,
                                  seller_status, role, point_balance, version,
                                  phone_number, phone_verified_at, created_at, updated_at)
                VALUES (:id, 'smsc@consumer.test', 'x', '문자소비', 50, 'ACTIVE', 'USER', 0, 0,
                        :phone, :now, :now, :now)
                """).param("id", USER).param("phone", PHONE).param("now", now).update();
        jdbcClient.sql("""
                INSERT INTO notification_channel_setting (user_id, channel, enabled, updated_at)
                VALUES (:id, 'SMS', TRUE, :now)
                """).param("id", USER).param("now", now).update();
    }

    @AfterEach
    void cleanUp() {
        jdbcClient.sql("DELETE FROM sms_send_attempt WHERE user_id = :u").param("u", USER).update();
        jdbcClient.sql("DELETE FROM notification_delivery WHERE user_id = :u").param("u", USER).update();
        jdbcClient.sql("DELETE FROM notification_channel_setting WHERE user_id = :u").param("u", USER).update();
        jdbcClient.sql("DELETE FROM user WHERE id = :u").param("u", USER).update();
        amqpAdmin.purgeQueue(NotificationRabbitConfig.SMS_QUEUE, true);
        amqpAdmin.purgeQueue(NotificationRabbitConfig.DLQ, true);
    }

    private NotificationMessage message(String key, int attempt) {
        return new NotificationMessage(null, key, USER, "SMS", null, "[주문 #9] 결제 완료", "본문", "/p", attempt);
    }

    private void publish(NotificationMessage m) {
        rabbitTemplate.send(NotificationRabbitConfig.SMS_QUEUE, m.toAmqp(0));
    }

    /** 소비자가 큐를 비웠는지. 직접 꺼내 보아 아무것도 없음을 확인한다(PushConsumerTest와 같다). */
    private void awaitQueueEmpty() {
        assertThat(rabbitTemplate.receive(NotificationRabbitConfig.SMS_QUEUE, 1500)).isNull();
    }

    private void await(BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 8000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private void seedAttempt(String key, Instant startedAt, Instant completedAt, String messageId) {
        jdbcClient.sql("""
                INSERT INTO sms_send_attempt (delivery_key, user_id, started_at, completed_at,
                                              provider_message_id, created_at)
                VALUES (:k, :u, :s, :c, :m, :s)
                """).param("k", key).param("u", USER).param("s", Utc.toDb(startedAt))
                .param("c", completedAt == null ? null : Utc.toDb(completedAt)).param("m", messageId)
                .update();
    }

    private Map<String, Object> attempt(String key) {
        return jdbcClient.sql("SELECT * FROM sms_send_attempt WHERE delivery_key = :k")
                .param("k", key).query().singleRow();
    }

    private long attemptRows() {
        return jdbcClient.sql("SELECT COUNT(*) FROM sms_send_attempt WHERE user_id = :u")
                .param("u", USER).query(Long.class).single();
    }

    private boolean completed(String key) {
        return jdbcClient.sql("SELECT completed_at IS NOT NULL FROM sms_send_attempt WHERE delivery_key = :k")
                .param("k", key).query(Boolean.class).optional().orElse(false);
    }

    private boolean outboxExists(String key) {
        return deliveries.findByDeliveryKey(key).isPresent();
    }

    @Test
    @DisplayName("접수되면 완료 시각과 메시지 ID를 기록하고 ACK한다")
    void normalSendRecordsCompletion() {
        sms.willReturn(new SmsSendResult.Accepted("M1"));
        String key = UUID.randomUUID().toString();

        publish(message(key, 0));

        await(() -> completed(key));
        awaitQueueEmpty();
        assertThat(attempt(key).get("provider_message_id")).isEqualTo("M1");
        assertThat(sms.sendCount()).isEqualTo(1);
        assertThat(outboxExists(key)).isFalse();
    }

    @Test
    @DisplayName("완료 기록이 있는 키는 다시 보내지 않는다")
    void completedAttemptIsNotResent() {
        String key = UUID.randomUUID().toString();
        seedAttempt(key, Instant.now().minusSeconds(60), Instant.now().minusSeconds(59), "M0");

        publish(message(key, 0));

        awaitQueueEmpty();
        assertThat(sms.sendCount()).isZero();
        assertThat(outboxExists(key)).isFalse();
    }

    @Test
    @DisplayName("시작만 있고 솔라피에 접수 기록이 있으면 조회로 복구한다")
    void startedButAcceptedIsRecoveredByLookup() {
        String key = UUID.randomUUID().toString();
        Instant startedAt = Instant.now().minusSeconds(120);
        seedAttempt(key, startedAt, null, null);
        sms.seedAccepted(key, "MX");

        publish(message(key, 1));

        await(() -> completed(key));
        awaitQueueEmpty();
        // DB는 마이크로초까지만 저장하므로 그 정밀도로 맞춘다.
        assertThat(sms.lastSince()).isBetween(
                startedAt.minus(Duration.ofMinutes(1)).minusMillis(1),
                startedAt.minus(Duration.ofMinutes(1)).plusMillis(1));
        assertThat(attempt(key).get("provider_message_id")).isEqualTo("MX");
        assertThat(sms.sendCount()).isZero();
    }

    @Test
    @DisplayName("시작만 있고 접수 기록이 없으면 다시 보낸다(누락보다 중복)")
    void startedButUnknownIsResent() {
        String key = UUID.randomUUID().toString();
        seedAttempt(key, Instant.now().minusSeconds(120), null, null);

        publish(message(key, 1));

        await(() -> completed(key));
        awaitQueueEmpty();
        assertThat(sms.sendCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("조회가 실패하면 다시 보낸다")
    void lookupFailureFallsBackToResend() {
        String key = UUID.randomUUID().toString();
        seedAttempt(key, Instant.now().minusSeconds(120), null, null);
        sms.failLookupWith(new IllegalStateException("조회 장애"));

        publish(message(key, 1));

        await(() -> completed(key));
        awaitQueueEmpty();
        assertThat(sms.sendCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("응답이 유실돼도 재배달 때 조회로 찾아 이중 과금하지 않는다")
    void lostResponseThenRedeliveryDoesNotDoubleCharge() {
        String key = UUID.randomUUID().toString();
        sms.willAcceptButLoseResponse("ML");

        publish(message(key, 0));

        await(() -> outboxExists(key));
        awaitQueueEmpty();
        assertThat(deliveries.findByDeliveryKey(key).orElseThrow().getAttemptCount()).isEqualTo(1);
        assertThat(completed(key)).isFalse();

        // 릴레이가 5분 뒤 같은 키로 다시 발행한 것을 흉내 낸다.
        publish(message(key, 1));

        await(() -> completed(key));
        awaitQueueEmpty();
        assertThat(sms.sendCount()).isEqualTo(1);
        assertThat(sms.acceptedCount()).isEqualTo(1);
        assertThat(attempt(key).get("provider_message_id")).isEqualTo("ML");
    }

    @Test
    @DisplayName("1069는 시도 횟수를 올리지 않고 1분 뒤로 미룬다")
    void rateLimitedPostponesWithoutAttempt() {
        sms.willReturn(new SmsSendResult.RateLimited());
        String key = UUID.randomUUID().toString();
        Instant before = Instant.now();

        publish(message(key, 2));

        await(() -> outboxExists(key));
        awaitQueueEmpty();
        NotificationDelivery row = deliveries.findByDeliveryKey(key).orElseThrow();
        assertThat(row.getAttemptCount()).isEqualTo(2);
        assertThat(row.getAbandonedAt()).isNull();
        assertThat(row.getNextAttemptAt()).isBetween(before.plus(Duration.ofSeconds(50)),
                Instant.now().plus(Duration.ofSeconds(70)));
        assertThat(completed(key)).isFalse();
    }

    @Test
    @DisplayName("1069가 첫 시도로부터 60분을 넘으면 포기한다")
    void rateLimitedGivesUpAfterSixtyMinutes() {
        sms.willReturn(new SmsSendResult.RateLimited());
        String key = UUID.randomUUID().toString();
        seedAttempt(key, Instant.now().minus(Duration.ofMinutes(61)), null, null);

        publish(message(key, 0));

        await(() -> outboxExists(key));
        awaitQueueEmpty();
        assertThat(deliveries.findByDeliveryKey(key).orElseThrow().getAbandonedAt()).isNotNull();
    }

    @Test
    @DisplayName("1069가 59분째면 아직 포기하지 않고 1분 뒤로 미룬다")
    void rateLimitedKeepsRetryingAtFiftyNineMinutes() {
        sms.willReturn(new SmsSendResult.RateLimited());
        String key = UUID.randomUUID().toString();
        seedAttempt(key, Instant.now().minus(Duration.ofMinutes(59)), null, null);

        publish(message(key, 0));

        await(() -> outboxExists(key));
        awaitQueueEmpty();
        assertThat(deliveries.findByDeliveryKey(key).orElseThrow().getAbandonedAt()).isNull();
    }

    @Test
    @DisplayName("1069로 거절돼 목록에 남은 기록은 접수가 아니므로 재배달 때 다시 보낸다")
    void refusedRecordInLookupIsResent() {
        sms.willReturn(new SmsSendResult.RateLimited());
        String key = UUID.randomUUID().toString();

        publish(message(key, 0));
        await(() -> outboxExists(key));
        awaitQueueEmpty();
        sms.seedRefused(key);
        publish(message(key, 0));

        await(() -> completed(key));
        awaitQueueEmpty();
        assertThat(sms.sendCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("확정 거절은 재시도 없이 포기한다")
    void rejectedIsAbandonedWithoutRetry() {
        sms.willReturn(new SmsSendResult.Rejected("1030", "잔액 부족"));
        String key = UUID.randomUUID().toString();

        publish(message(key, 0));

        await(() -> outboxExists(key));
        awaitQueueEmpty();
        assertThat(deliveries.findByDeliveryKey(key).orElseThrow().getAbandonedAt()).isNotNull();
        assertThat(sms.sendCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("전송 실패는 시도 횟수를 올리고 5분 뒤로 되돌린다")
    void transportFailureRetriesFiveMinutes() {
        sms.willThrow(new IllegalStateException("연결 실패"));
        String key = UUID.randomUUID().toString();
        Instant before = Instant.now();

        publish(message(key, 0));

        await(() -> outboxExists(key));
        awaitQueueEmpty();
        NotificationDelivery row = deliveries.findByDeliveryKey(key).orElseThrow();
        assertThat(row.getAttemptCount()).isEqualTo(1);
        assertThat(row.getNextAttemptAt()).isBetween(before.plus(Duration.ofSeconds(290)),
                Instant.now().plus(Duration.ofSeconds(310)));
        assertThat(completed(key)).isFalse();
    }

    @Test
    @DisplayName("받는 사이 인증 번호가 사라졌으면 보내지 않고 기록도 남기지 않는다")
    void skipsWhenPhoneNoLongerVerified() {
        jdbcClient.sql("UPDATE user SET phone_verified_at = NULL WHERE id = :u").param("u", USER).update();
        String key = UUID.randomUUID().toString();

        publish(message(key, 0));

        awaitQueueEmpty();
        assertThat(sms.sendCount()).isZero();
        assertThat(attemptRows()).isZero();
        assertThat(outboxExists(key)).isFalse();
    }

    @Test
    @DisplayName("DB가 배달 한도보다 오래 끊겨도 DLQ로 보내지 않고, 돌아오면 한 번 보낸다")
    void dbOutageLongerThanDeliveryLimitIsNotDeadLettered() {
        sms.willReturn(new SmsSendResult.Accepted("MDB"));
        String key = UUID.randomUUID().toString();
        // 배달 한도 3을 넘는 6번 동안 DB 연결을 못 얻는다. 마지막 실패에서 스텁을 지워 이후 호출은
        // 스파이가 진짜 빈으로 넘긴다(리포지터리는 인터페이스라 callRealMethod가 안 된다).
        int outageCalls = 6;
        AtomicInteger failures = new AtomicInteger();
        doAnswer(invocation -> {
            if (failures.incrementAndGet() >= outageCalls) {
                Mockito.reset(attemptRepository);
            }
            throw new CannotGetJdbcConnectionException("주입한 장애: DB 연결을 얻지 못함");
        }).when(attemptRepository).findById(key);

        publish(message(key, 0));

        await(() -> completed(key));
        awaitQueueEmpty();
        assertThat(failures.get()).isEqualTo(outageCalls);
        assertThat(sms.sendCount()).isEqualTo(1);
        assertThat(rabbitTemplate.receive(NotificationRabbitConfig.DLQ, 500)).isNull();
    }

    @Test
    @DisplayName("헤더가 깨진 메시지는 배달 한도 뒤 DLQ로 간다")
    void mappingErrorGoesToDlqAfterLimit() {
        MessageProperties props = new MessageProperties();
        props.setHeader("userId", USER); // deliveryKey·channel 없음
        rabbitTemplate.send(NotificationRabbitConfig.SMS_QUEUE, new Message("{}".getBytes(), props));

        Message dead = rabbitTemplate.receive(NotificationRabbitConfig.DLQ, 15000);

        assertThat(dead).isNotNull();
        assertThat(rabbitTemplate.receive(NotificationRabbitConfig.DLQ, 300)).isNull();
        assertThat(sms.sendCount()).isZero();
    }
}
