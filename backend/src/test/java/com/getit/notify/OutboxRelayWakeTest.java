package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** 커밋 직후 깨움만으로 큐에 도착한다. 주기는 1시간으로 늘려 틱이 끼어들지 못하게 한다. */
@SpringBootTest(properties = {"getit.scheduling.enabled=true", "getit.notification.relay-tick=PT1H"})
@Import(TestcontainersConfiguration.class)
class OutboxRelayWakeTest {

    private static final long USER = 6403L;

    @Autowired NotificationDeliveryRepository repository;
    @Autowired org.springframework.context.ApplicationEventPublisher events;
    @Autowired TransactionTemplate tx;
    @Autowired RabbitTemplate rabbitTemplate;
    @Autowired AmqpAdmin amqpAdmin;
    @Autowired JdbcClient jdbcClient;

    @BeforeEach
    void setUp() {
        cleanUp();
        jdbcClient.sql("""
                INSERT INTO user (id, email, password_hash, nickname, encore_vibe_score,
                                  seller_status, role, point_balance, version,
                                  created_at, updated_at)
                VALUES (:id, 'wake@relay.test', 'x', '깨움', 50, 'ACTIVE', 'USER', 0, 0, :now, :now)
                """).param("id", USER).param("now", Utc.toDb(Instant.now())).update();
        // 컨텍스트가 뜰 때의 첫 틱이 끝나기를 기다린다.
        sleep(500);
    }

    @AfterEach
    void cleanUp() {
        jdbcClient.sql("DELETE FROM notification_delivery WHERE user_id = :u").param("u", USER).update();
        jdbcClient.sql("DELETE FROM user WHERE id = :u").param("u", USER).update();
        amqpAdmin.purgeQueue(NotificationRabbitConfig.PUSH_QUEUE, true);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void wakesOnCommitWithoutTick() {
        tx.executeWithoutResult(status -> {
            repository.save(NotificationDelivery.create(USER, "WEB_PUSH", null, "제목", "본문", null, null,
                    Instant.now().minusSeconds(1), 0, java.util.UUID.randomUUID().toString()));
            events.publishEvent(new NotificationEnqueuedEvent());
        });

        Message m = rabbitTemplate.receive(NotificationRabbitConfig.PUSH_QUEUE, 1000);

        assertThat(m).isNotNull();
        // 메시지는 확인 직후 도착하고 삭제는 그 바로 뒤라, 잠깐 기다린다.
        long deadline = System.currentTimeMillis() + 2000;
        while (repository.count() > 0 && System.currentTimeMillis() < deadline) {
            sleep(50);
        }
        assertThat(repository.count()).isZero();
    }
}
