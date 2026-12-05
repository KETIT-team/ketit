package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 채팅 합치기 갱신이 릴레이 삭제와 겹칠 때(설계 §6.5). 갱신하려고 찾은 줄을 릴레이가 그 사이 지운
 * 경우다 — 채팅 트랜잭션이 깨지지 않고, 최신 내용이 새 줄로 남아야 한다. 반대 순서(릴레이가 읽은 뒤
 * 갱신)는 {@code OutboxRelayTest#keepsRowRefreshedWhilePublishing}이 본다.
 */
@SpringBootTest(properties = "getit.scheduling.enabled=false")
@Import(TestcontainersConfiguration.class)
class NotificationPublisherRefreshRaceTest {

    private static final long USER = 6901L;
    private static final String ROOM = "CHAT_ROOM:12";

    @MockitoSpyBean NotificationDeliveryRepository deliveries;

    @Autowired NotificationPublisher publisher;
    @Autowired JdbcClient jdbcClient;
    @Autowired PlatformTransactionManager transactionManager;
    @PersistenceContext EntityManager entityManager;

    @BeforeEach
    void setUp() {
        cleanUp();
        jdbcClient.sql("""
                INSERT INTO user (id, email, password_hash, nickname, encore_vibe_score,
                                  seller_status, role, point_balance, version,
                                  created_at, updated_at)
                VALUES (:id, 'race@refresh.test', 'x', '합치기', 50, 'ACTIVE', 'USER', 0, 0, :now, :now)
                """).param("id", USER).param("now", Utc.toDb(Instant.now())).update();
    }

    @AfterEach
    void cleanUp() {
        jdbcClient.sql("DELETE FROM notification_delivery WHERE user_id = :u").param("u", USER).update();
        jdbcClient.sql("DELETE FROM user WHERE id = :u").param("u", USER).update();
    }

    @Test
    @DisplayName("갱신하려던 줄을 릴레이가 먼저 지웠으면 채팅 트랜잭션은 성공하고 최신 내용이 새 줄로 남는다")
    void refreshAfterRelayDeleteKeepsCallerAndLatestContent() {
        NotificationDelivery pending = deliveries.saveAndFlush(NotificationDelivery.create(USER, "WEB_PUSH",
                null, "새 메시지", "첫 메시지", "/chat/12", ROOM, Instant.now().minusSeconds(1), 0,
                UUID.randomUUID().toString()));
        // 채팅 트랜잭션이 줄을 찾은 직후, 릴레이가 그 줄을 발행·컨펌하고 따로 커밋해 지운다.
        doAnswer(invocation -> {
            NotificationDelivery found = entityManager.find(NotificationDelivery.class, pending.getId());
            inNewTransaction().executeWithoutResult(status -> jdbcClient
                    .sql("DELETE FROM notification_delivery WHERE id = :id")
                    .param("id", pending.getId()).update());
            return Optional.of(found);
        }).when(deliveries).findByUserIdAndChannelAndDedupKey(USER, "WEB_PUSH", ROOM);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> publisher.enqueue(
                USER, "WEB_PUSH", null, "새 메시지", "가장 최근 메시지", "/chat/12", ROOM, Instant.now(), 0));

        String body = jdbcClient.sql("""
                SELECT body FROM notification_delivery WHERE user_id = :u AND dedup_key = :k
                """).param("u", USER).param("k", ROOM).query(String.class).single();
        assertThat(body).isEqualTo("가장 최근 메시지");
    }

    private TransactionTemplate inNewTransaction() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }
}
