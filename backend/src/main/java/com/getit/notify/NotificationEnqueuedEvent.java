package com.getit.notify;

/**
 * 발송 대기줄에 줄을 하나 이상 넣은 트랜잭션이 발행하는 신호. 커밋 뒤에 릴레이를 깨우는 쪽이
 * {@code @TransactionalEventListener(phase = AFTER_COMMIT, fallbackExecution = true)}로 받는다.
 * 한 트랜잭션에서 여러 번 발행해도 된다 — 릴레이가 깨움을 합친다.
 */
public record NotificationEnqueuedEvent() {
}
