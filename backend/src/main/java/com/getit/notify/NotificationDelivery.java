package com.getit.notify;

import com.getit.common.jpa.BaseCreatedAtEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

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

    /** 클수록 먼저 꺼낸다. 기본 0이고 {@code OFFER_ACCEPTED}만 1이다(설계 §5). */
    @Column(nullable = false)
    private int priority;

    /** 발송 지시의 영구 식별자(UUID). 재시도로 줄이 다시 만들어져도 유지된다. */
    @Column(name = "delivery_key", nullable = false, updatable = false, length = 36)
    private String deliveryKey;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "abandoned_at")
    private Instant abandonedAt;

    protected NotificationDelivery() {
    }

    public static NotificationDelivery create(Long userId, String channel, Long notificationId,
            String title, String body, String path, String dedupKey, Instant firstAttemptAt) {
        return create(userId, channel, notificationId, title, body, path, dedupKey, firstAttemptAt,
                0, UUID.randomUUID().toString());
    }

    public static NotificationDelivery create(Long userId, String channel, Long notificationId,
            String title, String body, String path, String dedupKey, Instant firstAttemptAt,
            int priority, String deliveryKey) {
        NotificationDelivery delivery = new NotificationDelivery();
        delivery.userId = userId;
        delivery.channel = channel;
        delivery.notificationId = notificationId;
        delivery.title = title;
        delivery.body = body;
        delivery.path = path;
        delivery.dedupKey = dedupKey;
        delivery.attemptCount = 0;
        delivery.priority = priority;
        delivery.deliveryKey = deliveryKey;
        delivery.nextAttemptAt = firstAttemptAt;
        return delivery;
    }

    /**
     * 같은 {@code dedupKey}로 몰린 요청을 새 행으로 쌓지 않고 이 행의 내용만 최신으로 바꾼다.
     * 채팅방에 메시지가 연달아 와도 대기줄에 방마다 한 줄만 남기려는 호출자(3단계 채팅 푸시)가
     * 이 메서드를 쓴다.
     *
     * <p>{@code attemptCount}는 그대로 둔다 — 1단계에서는 {@code dedupKey}가 항상 NULL이라 이
     * 메서드가 호출되지 않으므로 무해하지만, 3단계에서 이미 여러 번 실패한 묶음에 새 메시지가
     * 도착하면 남은 재시도 여유 없이 곧바로 포기 판정에 가까워질 수 있다.
     *
     * <p>{@code nextAttemptAt}도 건드리지 않는다. 계속 미루면 쉬지 않고 대화하는 방의 푸시가 영영
     * 나가지 않는다(설계 §6.5).
     */
    void refresh(String title, String body, String path) {
        this.title = title;
        this.body = body;
        this.path = path;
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

    /**
     * MQ에서 실패해 돌아온 메시지의 횟수를 그대로 반영한다(증가가 아니라 대입). 한도에 닿으면 포기한다.
     */
    void rescheduled(int attemptCount, Instant nextAttemptAt, int maxAttempts, Instant now) {
        this.attemptCount = attemptCount;
        this.nextAttemptAt = nextAttemptAt;
        if (attemptCount >= maxAttempts) {
            this.abandonedAt = now;
            this.dedupKey = null;
        }
    }

    /** 횟수를 세지 않고 다음 시도만 미룬다(제공자 속도 제한). */
    void postponed(Instant nextAttemptAt) {
        this.nextAttemptAt = nextAttemptAt;
    }

    /** 확정 거절로 포기한다. 줄은 남겨 수동 복구 대상이 된다. */
    void abandoned(Instant now) {
        this.abandonedAt = now;
        this.dedupKey = null;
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

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public int getPriority() {
        return priority;
    }

    public String getDeliveryKey() {
        return deliveryKey;
    }

    public Instant getAbandonedAt() {
        return abandonedAt;
    }
}
