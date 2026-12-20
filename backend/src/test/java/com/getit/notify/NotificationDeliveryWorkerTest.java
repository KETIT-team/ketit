package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.getit.TestcontainersConfiguration;
import com.getit.account.SmsSender;
import com.getit.common.time.Utc;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 대기줄 일꾼. 정본은 {@code AP-NOTIFY-001~002}와 설계 §5.2~§5.3이다.
 *
 * <p>요점 넷. <b>성공하면 줄을 지우고</b>, <b>실패하면 미루고</b>, <b>한도를 넘기면 포기하고</b>,
 * <b>보내는 사이 바뀐 줄은 건드리지 않는다.</b>
 *
 * <p>스케줄러 자동 실행을 끄고 {@code deliverDue()}를 직접 부른다 — 주기를 기다리면 테스트가
 * 느려지고 타이밍에 흔들린다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class NotificationDeliveryWorkerTest {

    private static final String DOMAIN = "@delivery.test";
    private static final long USER = 6201L;
    private static final String PHONE = "01077778888";
    private static final String CHAT_ROOM = "CHAT_ROOM:1";

    @Autowired
    private NotificationDeliveryRepository deliveries;

    @Autowired
    private NotificationDeliveryService deliveryService;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private NotificationPublisher publisher;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private SmsSender smsSender;

    private TransactionTemplate transactions;

    private NotificationDeliveryWorker worker;

    @BeforeEach
    void setUp() {
        // getit.scheduling.enabled=false로 인해 NotificationDeliveryWorker 빈이 등록되지 않는다
        // (@ConditionalOnProperty). 다른 스케줄러 테스트(ListingSchedulerIntegrationTest)와 같은
        // 방식으로, 자동 실행 없이 직접 부르기 위해 빈이 아니라 인스턴스를 만든다.
        worker = new NotificationDeliveryWorker(deliveries, deliveryService);
        transactions = new TransactionTemplate(transactionManager);
        // 채팅 저장은 다른 요청의 일이다. 발송 쪽 트랜잭션이 열려 있어도 거기에 얹히지 않게 한다.
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        jdbcClient.sql("""
                INSERT INTO user (id, email, password_hash, nickname, phone_number,
                                  phone_verified_at, encore_vibe_score, seller_status, role,
                                  point_balance, version, created_at, updated_at)
                VALUES (:id, :email, 'x', '테스터', :phone, :now, 50, 'ACTIVE', 'USER',
                        0, 0, :now, :now)
                """)
                .param("id", USER).param("email", USER + DOMAIN)
                .param("phone", PHONE).param("now", Utc.toDb(Instant.now()))
                .update();
        jdbcClient.sql("""
                INSERT INTO notification_channel_setting (user_id, channel, enabled, updated_at)
                VALUES (:id, 'SMS', TRUE, :now)
                """)
                .param("id", USER).param("now", Utc.toDb(Instant.now()))
                .update();
    }

    @AfterEach
    void tearDown() {
        jdbcClient.sql("DELETE FROM notification_delivery WHERE user_id = :id")
                .param("id", USER).update();
        jdbcClient.sql("DELETE FROM notification_channel_setting WHERE user_id = :id")
                .param("id", USER).update();
        jdbcClient.sql("DELETE FROM notification WHERE user_id = :id")
                .param("id", USER).update();
        jdbcClient.sql("DELETE FROM user WHERE id = :id").param("id", USER).update();
    }

    @Test
    @DisplayName("발송에 성공하면 줄을 지운다")
    void deletesOnSuccess() {
        when(smsSender.send(anyString(), anyString(), any()))
                .thenReturn(new com.getit.account.SmsSendResult.Accepted("M1"));
        insertDelivery(0);

        worker.deliverDue();

        verify(smsSender).send(anyString(), anyString(), any());
        assertThat(remaining()).isZero();
    }

    @Test
    @DisplayName("발송에 실패하면 줄을 남기고 시도 횟수를 올린다")
    void keepsAndCountsOnFailure() {
        doThrow(new IllegalStateException("제공자 오류")).when(smsSender)
                .send(anyString(), anyString(), any());
        insertDelivery(0);

        worker.deliverDue();

        assertThat(remaining()).isEqualTo(1);
        assertThat(attemptCount()).isEqualTo(1);
        assertThat(abandoned()).isZero();
    }

    @Test
    @DisplayName("5회째 실패면 포기 시각을 찍고 다시 집지 않는다")
    void abandonsAtLimit() {
        doThrow(new IllegalStateException("제공자 오류")).when(smsSender)
                .send(anyString(), anyString(), any());
        insertDelivery(4);

        worker.deliverDue();
        assertThat(abandoned()).isEqualTo(1);

        worker.deliverDue();
        assertThat(attemptCount()).isEqualTo(5);
    }

    @Test
    @DisplayName("채널 구현이 등록되지 않은 줄은 던지지 않고 지운다")
    void deletesRowWithUnregisteredChannel() {
        insertDelivery(0, "WEB_PUSH");

        worker.deliverDue();

        assertThat(remaining()).isZero();
    }

    @Test
    @DisplayName("대기 중 회원이 채널을 끄면 발송을 시도하지 않고 지운다")
    void deletesRowWhenChannelTurnedOffBeforeDelivery() {
        insertDelivery(0);
        jdbcClient.sql("""
                UPDATE notification_channel_setting SET enabled = FALSE
                 WHERE user_id = :id AND channel = 'SMS'
                """)
                .param("id", USER).update();

        worker.deliverDue();

        verify(smsSender, never()).send(anyString(), anyString(), any());
        assertThat(remaining()).isZero();
    }

    @Test
    @DisplayName("발송하는 동안 DB 트랜잭션도 커넥션도 붙잡지 않는다")
    void holdsNoConnectionWhileSending() throws Exception {
        var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        AtomicBoolean inTransaction = new AtomicBoolean(true);
        AtomicInteger heldConnections = new AtomicInteger(-1);
        doAnswer(sending -> {
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            heldConnections.set(pool.getActiveConnections());
            return new com.getit.account.SmsSendResult.Accepted("M1");
        }).when(smsSender).send(anyString(), anyString(), any());
        insertDelivery(0);

        worker.deliverDue();

        assertThat(inTransaction).isFalse();
        assertThat(heldConnections).hasValue(0);
    }

    @Test
    @DisplayName("발송하는 사이 같은 방에 새 메시지가 오면 새 내용은 지우지 않고 다음 차례에 보낸다")
    void keepsMessageArrivedWhileSending() {
        enqueueChat("첫 메시지");
        doAnswer(sending -> {
            enqueueChat("새 메시지");
            return new com.getit.account.SmsSendResult.Accepted("M1");
        }).doReturn(new com.getit.account.SmsSendResult.Accepted("M1")).when(smsSender).send(anyString(), anyString(), any());

        worker.deliverDue();
        assertThat(bodies()).containsExactly("새 메시지");

        worker.deliverDue();
        verify(smsSender).send(anyString(), contains("첫 메시지"), any());
        verify(smsSender).send(anyString(), contains("새 메시지"), any());
        assertThat(remaining()).isZero();
    }

    @Test
    @DisplayName("발송에 실패하는 사이 온 새 메시지를 옛 내용으로 되돌리지 않는다")
    void failureDoesNotOverwriteMessageArrivedWhileSending() {
        enqueueChat("첫 메시지");
        doAnswer(sending -> {
            enqueueChat("새 메시지");
            throw new IllegalStateException("제공자 오류");
        }).when(smsSender).send(anyString(), anyString(), any());

        worker.deliverDue();

        assertThat(bodies()).containsExactly("새 메시지");
    }

    @Test
    @DisplayName("메시지를 저장하는 사이 앞선 알림 발송이 끝나도 메시지 저장은 실패하지 않는다")
    void finishedDeliveryDoesNotBreakChatTransaction() throws Exception {
        enqueueChat("첫 메시지");
        CompletableFuture<Void> delivering = new CompletableFuture<>();

        transactions.executeWithoutResult(chat -> {
            publisher.enqueue(USER, "SMS", null, "새 메시지", "새 메시지", "/chat/1", CHAT_ROOM, dueNow(), 0);
            delivering.completeAsync(() -> {
                worker.deliverDue();
                return null;
            });
            // 발송이 먼저 끝나거나, 이 트랜잭션이 끝나기를 기다린다. 둘 다 정상이다.
            waitUpTo(Duration.ofSeconds(1), delivering);
        });
        delivering.get(10, TimeUnit.SECONDS);

        assertThat(bodies()).containsExactly("새 메시지");
    }

    /** 채팅 줄은 합치기 창(기본 3초)만큼 늦게 나간다. 창을 이미 지난 시각으로 넣어 바로 차례가 오게 한다. */
    private static Instant dueNow() {
        return Instant.now().minusSeconds(60);
    }

    private void enqueueChat(String body) {
        transactions.executeWithoutResult(chat -> publisher.enqueue(
                USER, "SMS", null, "판매자님", body, "/chat/1", CHAT_ROOM, dueNow(), 0));
    }

    private static void waitUpTo(Duration limit, CompletableFuture<?> work) {
        try {
            work.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // 아직 안 끝났다.
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<String> bodies() {
        return jdbcClient.sql("SELECT body FROM notification_delivery WHERE user_id = :id")
                .param("id", USER).query(String.class).list();
    }

    private void insertDelivery(int attemptCount) {
        insertDelivery(attemptCount, "SMS");
    }

    private void insertDelivery(int attemptCount, String channel) {
        jdbcClient.sql("""
                INSERT INTO notification_delivery
                    (user_id, channel, notification_id, title, body, path, dedup_key,
                     attempt_count, delivery_key, next_attempt_at, abandoned_at, created_at)
                VALUES (:id, :channel, NULL, '체결', '본문', '/trade/9107', NULL,
                        :attempts, UUID(), :past, NULL, :now)
                """)
                .param("id", USER).param("channel", channel).param("attempts", attemptCount)
                .param("past", Utc.toDb(Instant.now().minusSeconds(60)))
                .param("now", Utc.toDb(Instant.now()))
                .update();
    }

    private long remaining() {
        return jdbcClient.sql("SELECT COUNT(*) FROM notification_delivery WHERE user_id = :id")
                .param("id", USER).query(Long.class).single();
    }

    private long attemptCount() {
        return jdbcClient.sql(
                "SELECT attempt_count FROM notification_delivery WHERE user_id = :id")
                .param("id", USER).query(Long.class).single();
    }

    private long abandoned() {
        return jdbcClient.sql("""
                SELECT COUNT(*) FROM notification_delivery
                 WHERE user_id = :id AND abandoned_at IS NOT NULL
                """)
                .param("id", USER).query(Long.class).single();
    }
}
