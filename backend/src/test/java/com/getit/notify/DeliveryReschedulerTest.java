package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class DeliveryReschedulerTest {

    private static final long USER = 6501L;

    @Autowired
    private DeliveryRescheduler rescheduler;
    @Autowired
    private NotificationDeliveryRepository repository;
    @Autowired
    private JdbcClient jdbcClient;

    @BeforeEach
    void setUp() {
        cleanUp();
        jdbcClient.sql("""
                INSERT INTO user (id, email, password_hash, nickname, encore_vibe_score,
                                  seller_status, role, point_balance, version,
                                  created_at, updated_at)
                VALUES (:id, 'resched@repo.test', 'x', '재시도', 50, 'ACTIVE', 'USER', 0, 0, :now, :now)
                """)
                .param("id", USER).param("now", Utc.toDb(Instant.now())).update();
    }

    @AfterEach
    void cleanUp() {
        jdbcClient.sql("DELETE FROM notification_delivery WHERE user_id = :u").param("u", USER).update();
        jdbcClient.sql("DELETE FROM user WHERE id = :u").param("u", USER).update();
    }

    @Test
    @DisplayName("줄이 없으면 같은 발송 키로 새로 만들고 5분 뒤로 미룬다")
    void retryLaterRecreatesRowWithSameKey() {
        NotificationMessage m = message(UUID.randomUUID().toString(), 0);
        Instant before = Instant.now();

        rescheduler.retryLater(m);

        NotificationDelivery row = repository.findByDeliveryKey(m.deliveryKey()).orElseThrow();
        assertThat(row.getAttemptCount()).isEqualTo(1);
        assertThat(row.getAbandonedAt()).isNull();
        assertThat(row.getPriority()).isZero();
        assertThat(row.getNextAttemptAt()).isBetween(
                before.plus(Duration.ofMinutes(5)).minusSeconds(2),
                Instant.now().plus(Duration.ofMinutes(5)).plusSeconds(2));
    }

    @Test
    @DisplayName("다섯 번째 실패는 포기한다")
    void fifthFailureAbandons() {
        NotificationMessage m = message(UUID.randomUUID().toString(), 4);

        rescheduler.retryLater(m);

        NotificationDelivery row = repository.findByDeliveryKey(m.deliveryKey()).orElseThrow();
        assertThat(row.getAttemptCount()).isEqualTo(5);
        assertThat(row.getAbandonedAt()).isNotNull();
    }

    @Test
    @DisplayName("같은 키의 줄이 남아 있으면 예외 없이 갱신하고 줄은 하나다")
    void rescheduleUpdatesExistingRowWithSameKey() {
        String key = UUID.randomUUID().toString();
        repository.saveAndFlush(NotificationDelivery.create(USER, "WEB_PUSH", null, "제목", "본문", null,
                null, Instant.now().minusSeconds(10), 1, key));

        rescheduler.retryLater(message(key, 2));

        assertThat(repository.findAll().stream().filter(r -> USER == r.getUserId())).hasSize(1);
        NotificationDelivery row = repository.findByDeliveryKey(key).orElseThrow();
        assertThat(row.getAttemptCount()).isEqualTo(3);
        assertThat(row.getPriority()).isEqualTo(1);
        assertThat(row.getNextAttemptAt()).isAfter(Instant.now().plus(Duration.ofMinutes(4)));
    }

    @Test
    @DisplayName("확정 거절은 줄을 남기되 보낼 줄에서 뺀다")
    void abandonKeepsRowForManualRevival() {
        NotificationMessage m = message(UUID.randomUUID().toString(), 1);

        rescheduler.abandon(m);

        NotificationDelivery row = repository.findByDeliveryKey(m.deliveryKey()).orElseThrow();
        assertThat(row.getAbandonedAt()).isNotNull();
        assertThat(repository.findDue(Instant.now().plus(Duration.ofDays(1)), 100)).doesNotContain(row.getId());
    }

    @Test
    @DisplayName("속도 제한은 횟수를 세지 않고 1분 미룬다")
    void rateLimitedPostponesOneMinuteWithoutCountingAttempt() {
        NotificationMessage m = message(UUID.randomUUID().toString(), 2);
        Instant before = Instant.now();

        rescheduler.rateLimited(m);

        NotificationDelivery row = repository.findByDeliveryKey(m.deliveryKey()).orElseThrow();
        assertThat(row.getAttemptCount()).isEqualTo(2);
        assertThat(row.getAbandonedAt()).isNull();
        assertThat(row.getNextAttemptAt()).isBetween(
                before.plus(Duration.ofMinutes(1)).minusSeconds(2),
                Instant.now().plus(Duration.ofMinutes(1)).plusSeconds(2));
    }

    @Test
    @DisplayName("릴레이가 읽은 뒤 되돌려진 줄은 조건부 삭제가 지우지 않고, 그대로인 줄은 지운다")
    void conditionalDeleteSkipsRescheduledRow() {
        String key = UUID.randomUUID().toString();
        NotificationDelivery read = repository.saveAndFlush(NotificationDelivery.create(USER, "WEB_PUSH",
                null, "제목", "본문", null, null, Instant.now().minusSeconds(10), 0, key));
        NotificationDelivery untouched = repository.saveAndFlush(NotificationDelivery.create(USER, "WEB_PUSH",
                null, "제목", "본문", null, null, Instant.now().minusSeconds(10), 0,
                UUID.randomUUID().toString()));

        rescheduler.retryLater(message(key, 0));

        assertThat(repository.deleteIfUnchanged(read.getId(), read.getNextAttemptAt(),
                read.getAttemptCount())).isZero();
        NotificationDelivery after = repository.findByDeliveryKey(key).orElseThrow();
        assertThat(after.getNextAttemptAt()).isAfter(Instant.now().plus(Duration.ofMinutes(4)));
        assertThat(repository.deleteIfUnchanged(untouched.getId(), untouched.getNextAttemptAt(),
                untouched.getAttemptCount())).isEqualTo(1);
        assertThat(repository.findById(untouched.getId())).isEmpty();
    }

    private NotificationMessage message(String key, int attemptCount) {
        return new NotificationMessage(999_999L, key, USER, "WEB_PUSH", null, "제목", "본문", "/p", attemptCount);
    }
}
