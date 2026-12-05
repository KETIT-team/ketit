package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

import com.getit.TestcontainersConfiguration;
import com.getit.account.SmsSender;
import com.getit.common.time.Utc;
import java.time.Instant;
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
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 알림 발행 계약. 정본은 {@code AP-NOTIFY-001~003}과 SEQ-13이다.
 *
 * <p>요점 셋. <b>웹 알림 원본과 대기줄 줄을 호출자 트랜잭션 안에서 함께 저장</b>하고,
 * <b>발송은 여기서 하지 않으며</b>, <b>보낼 수 없는 채널의 줄은 애초에 만들지 않는다.</b> 셋 다
 * 커밋 경계를 사이에 두고 관찰해야 드러나므로 {@link TransactionTemplate}으로 경계를 직접 잡는다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, NotificationPublishTest.CountingListener.class})
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class NotificationPublishTest {

    private static final String DOMAIN = "@publish.test";
    private static final long VERIFIED = 6101L;
    private static final long UNVERIFIED = 6102L;
    private static final String PHONE = "01055556666";

    @Autowired
    private com.getit.contract.NotificationService notifications;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private SmsSender smsSender;

    @Autowired
    private CountingListener listener;

    /** 커밋 뒤에 처리된 신호를 센다. Task 4의 릴레이 깨움과 같은 조건으로 받는다. */
    @org.springframework.stereotype.Component
    static class CountingListener {
        final java.util.concurrent.atomic.AtomicInteger count =
                new java.util.concurrent.atomic.AtomicInteger();

        @org.springframework.transaction.event.TransactionalEventListener(
                phase = org.springframework.transaction.event.TransactionPhase.AFTER_COMMIT,
                fallbackExecution = true)
        void on(NotificationEnqueuedEvent event) {
            count.incrementAndGet();
        }
    }

    @BeforeEach
    @AfterEach
    void clean() {
        jdbcClient.sql("""
                DELETE FROM notification_channel_setting
                WHERE user_id IN (SELECT id FROM `user` WHERE email LIKE :domain)
                """).param("domain", "%" + DOMAIN).update();
        jdbcClient.sql("""
                DELETE FROM notification_delivery
                WHERE user_id IN (SELECT id FROM `user` WHERE email LIKE :domain)
                """).param("domain", "%" + DOMAIN).update();
        jdbcClient.sql("""
                DELETE FROM notification
                WHERE user_id IN (SELECT id FROM `user` WHERE email LIKE :domain)
                """).param("domain", "%" + DOMAIN).update();
        jdbcClient.sql("DELETE FROM `user` WHERE email LIKE :domain")
                .param("domain", "%" + DOMAIN).update();
    }

    @BeforeEach
    void setUp() {
        insertUser(VERIFIED, "verified" + DOMAIN, PHONE);
        insertUser(UNVERIFIED, "unverified" + DOMAIN, null);
    }

    @Test
    @DisplayName("웹 알림과 대기줄 줄을 호출자 트랜잭션 안에서 함께 저장한다 (AC-AP-NOTIFY-001)")
    void savesNotificationAndDeliveryInCallerTransaction() {
        enableSms(VERIFIED);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            notifications.notify(VERIFIED, "AGENT_MATCHED", 9107L, "체결", "본문", "/trade/9107");

            // 커밋 전인데 이미 보인다 — 같은 트랜잭션 안이다.
            assertThat(countNotifications(VERIFIED)).isEqualTo(1);
            assertThat(countDeliveriesByChannel(VERIFIED, "SMS")).isEqualTo(1);
        });

        // channel과 notification_id 가 실제로 맞게 적재됐는지까지 확인한다 — 행 수만으로는
        // 엉뚱한 채널명이나 끊어진 notification_id 연결을 놓친다.
        assertThat(countDeliveriesByChannel(VERIFIED, "SMS")).isEqualTo(1);
        long notificationId = notificationIdOf(VERIFIED);
        assertThat(deliveryNotificationIdOf(VERIFIED, "SMS")).isEqualTo(notificationId);
        // 알림함 원본도 같은 경로를 든다 — 알림함에서 눌러도 문자 링크와 같은 화면으로 간다.
        assertThat(jdbcClient.sql("SELECT path FROM notification WHERE id = :id")
                .param("id", notificationId).query(String.class).single()).isEqualTo("/trade/9107");
    }

    @Test
    @DisplayName("롤백되면 웹 알림도 대기줄 줄도 남지 않는다 (AC-AP-NOTIFY-001)")
    void rollbackLeavesNothing() {
        enableSms(VERIFIED);

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> {
                    notifications.notify(VERIFIED, "AGENT_MATCHED", 9107L, "체결", "본문", null);
                    throw new IllegalStateException("의도적 롤백");
                })).isInstanceOf(IllegalStateException.class);

        assertThat(countNotifications(VERIFIED)).isZero();
        assertThat(countDeliveries(VERIFIED)).isZero();
    }

    /**
     * 본문을 컬럼 길이로 자를 때 이모지를 반으로 쪼개면 안 된다.
     *
     * <p>{@code notification.body}는 VARCHAR(500)이고 자르는 기준은 자바 UTF-16 코드유닛이다.
     * 경계가 서로게이트 쌍 한가운데면 반쪽만 남고, utf8mb4가 그 행을 거부해
     * <b>호출자 트랜잭션이 통째로 죽는다</b> — 판매자 취소처럼 사용자 원문을 본문에 인용하는
     * 경로에서 실제로 닿는 자리다. 잘린 본문이 저장되고 끝이 온전한 이모지여야 한다.
     */
    @Test
    @DisplayName("본문을 자를 때 이모지를 반으로 쪼개지 않는다")
    void clipsBodyWithoutSplittingEmoji() {
        String ticket = "\uD83C\uDF9F";
        // 홀수 위치에서 잘리도록 한 글자 앞세운다. 그대로 자르면 500번째가 서로게이트 상위다.
        String body = "가" + ticket.repeat(400);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                notifications.notify(VERIFIED, "ORDER_SELLER_CANCELLED", 9108L, "취소", body, null));

        String stored = jdbcClient.sql("SELECT body FROM notification WHERE user_id = :id")
                .param("id", VERIFIED).query(String.class).single();
        assertThat(stored).isEqualTo(body.substring(0, 499));
        assertThat(Character.isHighSurrogate(stored.charAt(stored.length() - 1))).isFalse();
    }

    @Test
    @DisplayName("문자 줄만 이름표를 달고, 120자 제목도 이름표가 살아남는다")
    void smsRowCarriesLabelAndPrefixSurvivesClip() {
        enableSms(VERIFIED);
        String longTitle = "가".repeat(120);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            notifications.notify(VERIFIED, "PURCHASE_DONE", 123L, "결제가 완료되었습니다", "본문", null);
            notifications.notify(VERIFIED, "PURCHASE_DONE", 124L, longTitle, "본문", null);
        });

        var titles = jdbcClient.sql("""
                SELECT title FROM notification_delivery
                 WHERE user_id = :id AND channel = 'SMS' ORDER BY id
                """).param("id", VERIFIED).query(String.class).list();
        assertThat(titles.get(0)).isEqualTo("[주문 #123] 결제가 완료되었습니다");
        assertThat(titles.get(1)).hasSizeLessThanOrEqualTo(120).startsWith("[주문 #124] ");
        assertThat(jdbcClient.sql("SELECT title FROM notification WHERE user_id = :id ORDER BY id")
                .param("id", VERIFIED).query(String.class).list().get(0))
                .isEqualTo("결제가 완료되었습니다");
    }

    @Test
    @DisplayName("줄마다 delivery_key가 다르고 우선순위는 OFFER_ACCEPTED만 1이다")
    void rowsGetDistinctKeysAndPriority() {
        enableSms(VERIFIED);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            notifications.notify(VERIFIED, "OFFER_ACCEPTED", 1L, "수락", "본문", null);
            notifications.notify(VERIFIED, "OFFER_REJECTED", 2L, "거절", "본문", null);
        });

        var rows = jdbcClient.sql("""
                SELECT delivery_key, priority FROM notification_delivery
                 WHERE user_id = :id AND channel = 'SMS' ORDER BY id
                """).param("id", VERIFIED)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getInt(2)}).list();
        assertThat(rows).hasSize(2);
        assertThat((String) rows.get(0)[0]).isNotEqualTo((String) rows.get(1)[0])
                .matches("[0-9a-f-]{36}");
        assertThat(rows.get(0)[1]).isEqualTo(1);
        assertThat(rows.get(1)[1]).isEqualTo(0);
    }

    @Test
    @DisplayName("커밋 뒤에 대기줄 신호가 가고 롤백이면 가지 않는다")
    void publishesEnqueuedEventAfterCommitOnly() {
        enableSms(VERIFIED);
        listener.count.set(0);

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> {
                    notifications.notify(VERIFIED, "AGENT_MATCHED", 1L, "체결", "본문", null);
                    throw new IllegalStateException("의도적 롤백");
                })).isInstanceOf(IllegalStateException.class);
        assertThat(listener.count.get()).isZero();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            notifications.notify(VERIFIED, "AGENT_MATCHED", 1L, "체결", "본문", null);
            notifications.notify(VERIFIED, "AGENT_MATCHED", 2L, "체결", "본문", null);
            notifications.notify(VERIFIED, "AGENT_MATCHED", 3L, "체결", "본문", null);
            assertThat(listener.count.get()).isZero();
        });
        assertThat(listener.count.get()).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("보낼 수 없는 채널의 줄은 만들지 않는다 (AC-ACC-PUSH-004)")
    void noDeliveryForUnavailableChannel() {
        // SMS 설정 행이 없고(기본 꺼짐) 푸시 구독도 없다.
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                notifications.notify(UNVERIFIED, "AGENT_MATCHED", 9107L, "체결", "본문", null));

        assertThat(countNotifications(UNVERIFIED)).isEqualTo(1);
        assertThat(countDeliveries(UNVERIFIED)).isZero();
    }

    @Test
    @DisplayName("발송은 이 시점에 일어나지 않는다 (AC-AP-NOTIFY-001)")
    void doesNotSendDuringPublish() {
        enableSms(VERIFIED);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                notifications.notify(VERIFIED, "AGENT_MATCHED", 9107L, "체결", "본문", null));

        verifyNoInteractions(smsSender);
    }

    // ---- 도우미 ---------------------------------------------------------

    private void enableSms(long userId) {
        jdbcClient.sql("""
                INSERT INTO notification_channel_setting (user_id, channel, enabled, updated_at)
                VALUES (:userId, 'SMS', TRUE, :now)
                """)
                .param("userId", userId)
                .param("now", Utc.toDb(Instant.now()))
                .update();
    }

    /** {@code phone}이 null이면 인증된 번호가 없는 회원이다. */
    private void insertUser(long id, String email, String phone) {
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, phone_number,
                                    phone_verified_at, created_at, updated_at)
                VALUES (:id, :email, '$2a$10$notusedinthistest', :nickname, :phone,
                        :verifiedAt, NOW(6), NOW(6))
                """)
                .param("id", id).param("email", email).param("nickname", "수신자" + id)
                .param("phone", phone)
                .param("verifiedAt", phone == null ? null : Utc.toDb(Instant.now()))
                .update();
    }

    private long countNotifications(long userId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM notification WHERE user_id = :userId")
                .param("userId", userId).query(Long.class).single();
    }

    private long countDeliveries(long userId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM notification_delivery WHERE user_id = :userId")
                .param("userId", userId).query(Long.class).single();
    }

    /**
     * {@code channel}로 좁혀서 센다. 이 환경엔 VAPID 키가 없어 {@code WEB_PUSH} 대기줄 줄이
     * 생기지 않지만, 그 사정에 기대어 좁히지 않은 총계를 1로 단언하면 키가 설정된 환경에서
     * 이유 없이 깨진다.
     */
    private long countDeliveriesByChannel(long userId, String channel) {
        return jdbcClient.sql("""
                SELECT COUNT(*) FROM notification_delivery
                 WHERE user_id = :userId AND channel = :channel
                """)
                .param("userId", userId).param("channel", channel).query(Long.class).single();
    }

    private long notificationIdOf(long userId) {
        return jdbcClient.sql("SELECT id FROM notification WHERE user_id = :userId")
                .param("userId", userId).query(Long.class).single();
    }

    private long deliveryNotificationIdOf(long userId, String channel) {
        return jdbcClient.sql("""
                SELECT notification_id FROM notification_delivery
                 WHERE user_id = :userId AND channel = :channel
                """)
                .param("userId", userId).param("channel", channel).query(Long.class).single();
    }
}
