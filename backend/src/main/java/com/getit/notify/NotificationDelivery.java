package com.getit.notify;

import com.getit.common.jpa.BaseCreatedAtEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 발송 대기줄 1건. 스키마 정본은 docs/erd/getit-erd.md다.
 *
 * <p><b>상태 컬럼이 없다.</b> 발송에 성공하면 이 행을 지우므로 남아 있는 행이 곧 "아직 못 보낸
 * 것"이고, 재시도 한도를 넘긴 것만 {@code abandonedAt}에 시각이 찍힌다. 상태 어휘를 늘리지
 * 않는다는 리포 규칙(루트 CLAUDE.md)에 따른 선택이며, 덤으로 테이블이 자라지 않는다.
 *
 * <p>{@code notificationId}가 NULL인 경우가 있다 — 웹 알림함에 원본을 남기지 않는 발송 대상이
 * 있어서다(예: 채팅 새 메시지). 이 행이 보낼 내용을 직접 들고 있어 발송에 지장이 없다.
 */
@Entity
@Table(name = "notification_delivery")
public class NotificationDelivery extends BaseCreatedAtEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, length = 20)
    private String channel;

    /** 웹 알림함 원본의 PK이며 논리 참조다. 원본 없이 직접 발송하는 알림은 NULL이다. */
    @Column(name = "notification_id")
    private Long notificationId;

    @Column(nullable = false, length = 120)
    private String title;

    @Column(nullable = false, length = 500)
    private String body;

    @Column(length = 255)
    private String path;

    /** 같은 값이면 새 행을 만들지 않고 이 행을 갱신한다. 거래 알림은 NULL이다. */
    @Column(name = "dedup_key", length = 100)
    private String dedupKey;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "abandoned_at")
    private Instant abandonedAt;

    protected NotificationDelivery() {
    }

    public static NotificationDelivery create(Long userId, String channel, Long notificationId,
            String title, String body, String path, String dedupKey, Instant firstAttemptAt) {
        NotificationDelivery delivery = new NotificationDelivery();
        delivery.userId = userId;
        delivery.channel = channel;
        delivery.notificationId = notificationId;
        delivery.title = title;
        delivery.body = body;
        delivery.path = path;
        delivery.dedupKey = dedupKey;
        delivery.attemptCount = 0;
        delivery.nextAttemptAt = firstAttemptAt;
        return delivery;
    }

    /**
     * 발송 실패 1회를 기록한다.
     *
     * <p>한도에 닿으면 {@code dedupKey}를 비운다. 비우지 않으면 포기한 옛 행이 유니크 제약으로
     * 같은 묶음의 새 알림을 막는다.
     */
    void failed(Instant nextAttemptAt, int maxAttempts, Instant now) {
        this.attemptCount++;
        if (this.attemptCount >= maxAttempts) {
            this.abandonedAt = now;
            this.dedupKey = null;
            return;
        }
        this.nextAttemptAt = nextAttemptAt;
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public String getChannel() {
        return channel;
    }

    public Long getNotificationId() {
        return notificationId;
    }

    public String getTitle() {
        return title;
    }

    public String getBody() {
        return body;
    }

    public String getPath() {
        return path;
    }

    public String getDedupKey() {
        return dedupKey;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    /** 다음 시도 시각. 새 내용으로 바뀔 때도 움직여서, 읽은 뒤 줄이 바뀌었는지 알려 준다. */
    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public Instant getAbandonedAt() {
        return abandonedAt;
    }
}
