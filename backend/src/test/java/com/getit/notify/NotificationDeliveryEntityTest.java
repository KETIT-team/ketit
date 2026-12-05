package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 대기줄 줄의 재시도·포기 규칙. 정본은 {@code AP-NOTIFY-001}과 설계 §5.2다.
 *
 * <p>DB가 필요 없는 순수 상태 전이라 Testcontainers 없이 돈다.
 */
class NotificationDeliveryEntityTest {

    private static final int MAX_ATTEMPTS = 5;
    private static final Instant NOW = Instant.parse("2026-09-09T00:00:00Z");

    @Test
    @DisplayName("한 번 실패하면 시도 횟수가 오르고 다음 시도 시각이 미뤄진다")
    void failedOnce() {
        NotificationDelivery delivery = sample();

        delivery.failed(NOW.plusSeconds(300), MAX_ATTEMPTS, NOW);

        assertThat(delivery.getAttemptCount()).isEqualTo(1);
        assertThat(delivery.getAbandonedAt()).isNull();
    }

    @Test
    @DisplayName("5회째 실패면 포기 시각을 찍고 묶음 표시를 비운다")
    void abandonedAtLimit() {
        NotificationDelivery delivery = sample();

        for (int i = 0; i < MAX_ATTEMPTS; i++) {
            delivery.failed(NOW.plusSeconds(300), MAX_ATTEMPTS, NOW);
        }

        assertThat(delivery.getAttemptCount()).isEqualTo(MAX_ATTEMPTS);
        assertThat(delivery.getAbandonedAt()).isEqualTo(NOW);
        assertThat(delivery.getDedupKey()).isNull();
    }

    @Test
    @DisplayName("8인자 create는 우선순위 0과 무작위 발송 키로 위임한다")
    void legacyCreateDefaults() {
        NotificationDelivery a = sample();
        NotificationDelivery b = sample();

        assertThat(a.getPriority()).isZero();
        assertThat(a.getDeliveryKey()).hasSize(36).isNotEqualTo(b.getDeliveryKey());
    }

    @Test
    @DisplayName("10인자 create는 우선순위와 발송 키를 그대로 담는다")
    void fullCreateKeepsPriorityAndKey() {
        NotificationDelivery d = NotificationDelivery.create(
                7L, "SMS", null, "제목", "본문", null, null, NOW, 1, "11111111-1111-1111-1111-111111111111");

        assertThat(d.getPriority()).isEqualTo(1);
        assertThat(d.getDeliveryKey()).isEqualTo("11111111-1111-1111-1111-111111111111");
    }

    private static NotificationDelivery sample() {
        return NotificationDelivery.create(
                7L, "WEB_PUSH", 11L, "제목", "본문", "/trade/9107", "CHAT_ROOM:12", NOW);
    }
}
