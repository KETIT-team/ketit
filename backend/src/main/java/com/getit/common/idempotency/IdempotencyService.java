package com.getit.common.idempotency;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 멱등 레코드의 수명주기. 정본은 docs/api/trade-api.md §1.5다.
 *
 * <p>모든 메서드가 {@code REQUIRES_NEW}인 이유는 시작 표시가 <b>핸들러 트랜잭션과 무관하게</b>
 * 즉시 커밋돼야 하기 때문이다. 그래야 같은 키의 동시 요청이 그 행을 보고
 * 409 {@code IDEMPOTENCY_REQUEST_IN_PROGRESS}로 갈라진다.
 */
@Service
public class IdempotencyService {

    /**
     * 처리 중 표시를 버려진 것으로 보는 나이.
     *
     * <p>처리 도중 프로세스가 죽으면 {@code afterCompletion}이 돌지 않아 표시가 남고, 만료가 없으면 그 키는 영원히
     * 409 {@code IDEMPOTENCY_REQUEST_IN_PROGRESS}다. 가장 긴 요청(제공자 호출 연결 5초 + 응답 15초, 확정 재시도
     * 세 번)보다 압도적으로 길게 잡는다 — 살아 있는 요청을 이어받으면 핸들러가 둘 돈다. 그래도 그 둘은 상태·버전
     * 검사와 매물 선점에서 갈라지므로 이중 처리로 번지지 않는다.
     */
    static final Duration ABANDONED_AFTER = Duration.ofMinutes(5);

    private final IdempotencyRecordRepository repository;

    public IdempotencyService(IdempotencyRecordRepository repository) {
        this.repository = repository;
    }

    /**
     * 요청을 멱등 레코드에 등록하거나, 이미 있는 레코드로 판정한다.
     *
     * @throws ApiException 같은 키·다른 지문이면 409 {@code IDEMPOTENCY_KEY_REUSED},
     *                      같은 키의 요청이 처리 중이면 409 {@code IDEMPOTENCY_REQUEST_IN_PROGRESS}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public IdempotencyOutcome begin(IdempotencyScope scope, String fingerprint) {
        Optional<IdempotencyRecord> existing = find(scope);
        if (existing.isPresent() && !takeOverIfAbandoned(existing.get(), fingerprint)) {
            return judge(existing.get(), fingerprint);
        }

        IdempotencyRecord record = IdempotencyRecord.start(
                UUID.randomUUID().toString(),
                scope.ownerUserId(),
                scope.operation(),
                scope.resourceType(),
                scope.resourceScopeKey(),
                scope.method(),
                scope.routeTemplate(),
                scope.key(),
                fingerprint);
        try {
            repository.saveAndFlush(record);
        } catch (DataIntegrityViolationException e) {
            // 같은 키의 동시 요청이 먼저 들어왔다. 유니크 제약이 승자를 정한다.
            IdempotencyRecord winner = find(scope)
                    .orElseThrow(() -> ApiException.of(ErrorCode.IDEMPOTENCY_REQUEST_IN_PROGRESS));
            return judge(winner, fingerprint);
        }
        return new IdempotencyOutcome.Proceed(record.getId());
    }

    /**
     * 원 응답을 저장한다. <b>2xx와 4xx만</b> 저장한다.
     *
     * <p>5xx와 미확정 응답은 저장하지 않고 레코드 자체를 지운다. 같은 키로 다시 들어온 요청이
     * 핸들러를 다시 타야 하기 때문이다 — 그때 이미 존재하는 제공자 마커를 발견하고
     * 조회 전용 복구 경로로만 진행한다(§1.5·§1.7).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void complete(String recordId, int status, String headersJson, String bodyJson) {
        IdempotencyRecord record = repository.findById(recordId).orElse(null);
        if (record == null) {
            return;
        }
        if (status >= 500 || status < 200) {
            repository.delete(record);
            return;
        }
        record.completeWith(status, headersJson, bodyJson);
        repository.save(record);
    }

    /** 핸들러가 처리 도중 죽어 응답 상태를 알 수 없을 때 시작 표시를 되돌린다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void abandon(String recordId) {
        repository.findById(recordId).ifPresent(repository::delete);
    }

    /** 생성 명령이 확정한 리소스 PK를 레코드에 기록한다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void assignResource(String recordId, Long resourceId) {
        repository.findById(recordId).ifPresent(record -> {
            record.assignResource(resourceId);
            repository.save(record);
        });
    }

    /**
     * 같은 요청이 남긴 버려진 표시면 지우고 {@code true}. 지문이 다르면 이어받지 않는다 — 그건 버려진 요청의
     * 재시도가 아니라 키 오용이고, {@link #judge}가 409 {@code IDEMPOTENCY_KEY_REUSED}로 답한다.
     */
    private boolean takeOverIfAbandoned(IdempotencyRecord record, String fingerprint) {
        Instant abandonedBefore = Instant.now().minus(ABANDONED_AFTER);
        if (!record.isInProgress()
                || !record.getRequestFingerprint().equals(fingerprint)
                || record.getCreatedAt().isAfter(abandonedBefore)) {
            return false;
        }
        return repository.deleteAbandoned(record.getId(), abandonedBefore) == 1;
    }

    private Optional<IdempotencyRecord> find(IdempotencyScope scope) {
        return repository.findByScope(
                scope.ownerUserId(),
                scope.method(),
                scope.routeTemplate(),
                scope.resourceScopeKey(),
                scope.key());
    }

    private static IdempotencyOutcome judge(IdempotencyRecord record, String fingerprint) {
        if (!record.getRequestFingerprint().equals(fingerprint)) {
            throw ApiException.of(ErrorCode.IDEMPOTENCY_KEY_REUSED);
        }
        if (record.isInProgress()) {
            throw ApiException.of(ErrorCode.IDEMPOTENCY_REQUEST_IN_PROGRESS);
        }
        return new IdempotencyOutcome.Replay(
                record.getResponseStatus(),
                record.getResponseHeaders(),
                record.getResponseBody());
    }
}
