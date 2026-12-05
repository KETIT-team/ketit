package com.getit.notify;

import com.getit.account.SmsSendResult;
import com.getit.account.SmsSender;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * 테스트용 가짜 솔라피. 다음 응답을 큐로 지정하고, 접수한 메시지를 기록해 {@link #findAccepted}가
 * 그 기록에서 찾게 한다. 진짜 솔라피나 {@code .env}는 건드리지 않는다.
 *
 * <p>큐가 비면 {@code Accepted}로 답한다. {@code Accepted}는 접수 기록을 남긴다.
 */
class FakeSmsSender implements SmsSender {

    /** 발송 키를 받아 응답하거나 던진다. */
    private final Deque<Function<String, SmsSendResult>> responses = new ArrayDeque<>();
    private final Map<String, String> acceptedByKey = new HashMap<>();
    private int sendCount;
    private int acceptedTotal;
    private RuntimeException lookupFailure;
    private Instant lastSince;
    private final java.util.Set<String> refusedKeys = new java.util.HashSet<>();

    synchronized void reset() {
        responses.clear();
        acceptedByKey.clear();
        sendCount = 0;
        acceptedTotal = 0;
        lookupFailure = null;
        lastSince = null;
        refusedKeys.clear();
    }

    synchronized void willReturn(SmsSendResult result) {
        responses.add(key -> {
            if (result instanceof SmsSendResult.Accepted a) {
                accept(key, a.messageId());
            }
            return result;
        });
    }

    synchronized void willThrow(RuntimeException e) {
        responses.add(key -> {
            throw e;
        });
    }

    /** 접수 기록을 남긴 뒤 예외를 던진다. 솔라피는 받았는데 응답이 유실된 경우다. */
    synchronized void willAcceptButLoseResponse(String messageId) {
        responses.add(key -> {
            accept(key, messageId);
            throw new IllegalStateException("응답 유실");
        });
    }

    synchronized void failLookupWith(RuntimeException e) {
        this.lookupFailure = e;
    }

    /** 접수 기록만 심는다. 이전 프로세스가 보낸 것을 흉내 낸다. */
    synchronized void seedAccepted(String deliveryKey, String messageId) {
        acceptedByKey.put(deliveryKey, messageId);
    }

    /** 솔라피 목록에는 있으나 1069 등으로 거절된 기록. 실제 어댑터는 이를 접수로 보지 않는다. */
    synchronized void seedRefused(String deliveryKey) {
        refusedKeys.add(deliveryKey);
    }

    synchronized Instant lastSince() {
        return lastSince;
    }

    synchronized int sendCount() {
        return sendCount;
    }

    /** 접수된 메시지 수. 중복 과금 여부를 센다(같은 키의 재접수도 센다). */
    synchronized int acceptedCount() {
        return acceptedTotal;
    }

    private void accept(String deliveryKey, String messageId) {
        acceptedByKey.put(deliveryKey, messageId);
        acceptedTotal++;
    }

    @Override
    public synchronized SmsSendResult send(String phoneNumber, String text, String deliveryKey) {
        sendCount++;
        Function<String, SmsSendResult> next = responses.poll();
        if (next == null) {
            String id = "M-" + sendCount;
            next = key -> {
                accept(key, id);
                return new SmsSendResult.Accepted(id);
            };
        }
        return next.apply(deliveryKey);
    }

    @Override
    public synchronized Optional<String> findAccepted(String phoneNumber, Instant since, String deliveryKey) {
        lastSince = since;
        if (refusedKeys.contains(deliveryKey)) {
            return Optional.empty();
        }
        if (lookupFailure != null) {
            throw lookupFailure;
        }
        return Optional.ofNullable(acceptedByKey.get(deliveryKey));
    }
}
