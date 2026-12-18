package com.getit.notify;

import com.getit.common.jpa.BaseCreatedAtEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 문자 한 건의 발송 기록(설계 §6.3, ERD §3.36). 솔라피에 멱등키가 없어서 호출 전에 남기는 시작 기록이다.
 *
 * <p>상태 컬럼 대신 시각 둘로 표현한다. {@code completedAt}이 비어 있으면 "시작했지만 결과를
 * 모름"이고, 그때는 솔라피 조회로 접수 여부를 확인한다. {@code startedAt}은 처음 한 번만 정하고
 * 바꾸지 않는다 — 1069(반복 발송 제한)의 60분 상한이 첫 시도부터 센다.
 */
@Entity
@Table(name = "sms_send_attempt")
public class SmsSendAttempt extends BaseCreatedAtEntity {

    @Id
    @Column(name = "delivery_key", nullable = false, length = 36)
    private String deliveryKey;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "provider_message_id", length = 40)
    private String providerMessageId;

    protected SmsSendAttempt() {
    }

    static SmsSendAttempt started(String deliveryKey, Long userId, Instant now) {
        SmsSendAttempt attempt = new SmsSendAttempt();
        attempt.deliveryKey = deliveryKey;
        attempt.userId = userId;
        attempt.startedAt = now;
        return attempt;
    }

    void completed(String providerMessageId, Instant now) {
        this.completedAt = now;
        this.providerMessageId = providerMessageId;
    }

    public String getDeliveryKey() {
        return deliveryKey;
    }

    public Long getUserId() {
        return userId;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public String getProviderMessageId() {
        return providerMessageId;
    }
}
