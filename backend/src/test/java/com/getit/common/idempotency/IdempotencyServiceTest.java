package com.getit.common.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.getit.TestcontainersConfiguration;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 멱등 계약(trade-api.md §1.5).
 *
 * <p>진짜 MySQL에 붙는다. {@code ux_idempotency_scope} 유니크 제약이 동시 요청의 승자를 정하는
 * 구조라서 H2로 대체하면 검증 대상 자체가 사라진다(backend-spring-convention.md §8).
 *
 * <p>{@link IdempotencyService}의 모든 메서드가 {@code REQUIRES_NEW}라 테스트 트랜잭션으로
 * 롤백되지 않는다. 그래서 {@code @Transactional}을 붙이지 않고 매 테스트마다 직접 지운다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class IdempotencyServiceTest {

    private static final long OWNER = 1L;
    private static final String FINGERPRINT = "a".repeat(64);
    private static final String OTHER_FINGERPRINT = "b".repeat(64);

    @Autowired
    private IdempotencyService service;

    @Autowired
    private IdempotencyRecordRepository repository;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private PlatformTransactionManager transactions;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        // idempotency_record.owner_user_id가 user를 FK로 참조한다. 계정 영역 엔터티가 아직 없으므로
        // 스키마가 요구하는 최소 행만 직접 넣는다.
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                ON DUPLICATE KEY UPDATE email = VALUES(email)
                """)
                .param("id", OWNER)
                .param("email", "idem@getit.test")
                .param("nickname", "idem-test")
                .update();
    }

    @Test
    @DisplayName("처음 보는 키는 시작 표시를 남기고 핸들러로 넘긴다")
    void firstRequestProceeds() {
        Instant before = Instant.now().minusSeconds(1);
        IdempotencyOutcome outcome = service.begin(scope("key-1"), FINGERPRINT);

        assertThat(outcome).isInstanceOf(IdempotencyOutcome.Proceed.class);
        String recordId = ((IdempotencyOutcome.Proceed) outcome).recordId();

        IdempotencyRecord saved = repository.findById(recordId).orElseThrow();
        assertThat(saved.isInProgress()).isTrue();
        assertThat(saved.getResponseStatus()).isNull();
        assertThat(saved.getCreatedAt()).isBetween(before, Instant.now().plusSeconds(1));
    }

    @Test
    @DisplayName("같은 키·같은 지문의 재요청은 원 응답을 그대로 재생한다")
    void replaysStoredResponse() {
        String recordId = proceed("key-2");
        service.complete(recordId, 201, "{\"Location\":\"/api/orders/9107\"}", "{\"orderId\":9107}");

        IdempotencyOutcome outcome = service.begin(scope("key-2"), FINGERPRINT);

        assertThat(outcome).isInstanceOf(IdempotencyOutcome.Replay.class);
        IdempotencyOutcome.Replay replay = (IdempotencyOutcome.Replay) outcome;
        assertThat(replay.status()).isEqualTo(201);
        assertThat(replay.bodyJson()).contains("9107");
        assertThat(replay.headersJson()).contains("/api/orders/9107");
    }

    @Test
    @DisplayName("동시 요청의 INSERT 대기가 끝났을 때 원 응답이 확정돼 있으면 재생한다")
    void concurrentRequestReplaysCommittedWinner() throws Exception {
        String key = "concurrent-complete";
        var replay = new TransactionTemplate(transactions).execute(status -> {
            IdempotencyScope scope = scope(key);
            var winner = IdempotencyRecord.start("123e4567-e89b-12d3-a456-426614174000", OWNER,
                    scope.operation(), scope.resourceType(), scope.resourceScopeKey(), scope.method(),
                    scope.routeTemplate(), key, FINGERPRINT);
            winner.completeWith(201, null, "{\"orderId\":9107}");
            repository.saveAndFlush(winner);

            var pending = CompletableFuture.supplyAsync(() -> service.begin(scope, FINGERPRINT));
            Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> jdbcClient.sql("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'idempotency_record'
                    """).query(Integer.class).single() > 0);
            return pending;
        });

        assertThat(replay.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(IdempotencyOutcome.Replay.class, result -> {
            assertThat(result.status()).isEqualTo(201);
            assertThat(result.bodyJson()).contains("9107");
        });
        assertThat(repository.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 키·다른 지문은 409 IDEMPOTENCY_KEY_REUSED")
    void differentFingerprintIsReuse() {
        String recordId = proceed("key-3");
        service.complete(recordId, 200, null, "{}");

        assertThatThrownBy(() -> service.begin(scope("key-3"), OTHER_FINGERPRINT))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED.name());
    }

    @Test
    @DisplayName("아직 처리 중인 키는 409 IDEMPOTENCY_REQUEST_IN_PROGRESS")
    void inProgressIsConflict() {
        proceed("key-4");

        assertThatThrownBy(() -> service.begin(scope("key-4"), FINGERPRINT))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo(ErrorCode.IDEMPOTENCY_REQUEST_IN_PROGRESS.name());
    }

    @Test
    @DisplayName("지문 검사가 처리중 검사보다 앞선다")
    void reuseWinsOverInProgress() {
        proceed("key-5");

        // 처리 중이면서 지문도 다르면, 클라이언트가 알아야 할 사실은 키 오용 쪽이다.
        assertThatThrownBy(() -> service.begin(scope("key-5"), OTHER_FINGERPRINT))
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED.name());
    }

    @Test
    @DisplayName("처리 중 표시가 5분을 넘기면 버려진 것으로 보고 새 요청이 이어받는다")
    void staleInProgressIsTakenOver() {
        // 처리 도중 프로세스가 죽으면 afterCompletion이 돌지 않아 시작 표시가 남는다. 만료가 없으면 그 키는
        // 영원히 409 IDEMPOTENCY_REQUEST_IN_PROGRESS다 — 클라이언트는 같은 키로 재시도하라고 배웠다.
        String abandoned = proceed("key-stale");
        jdbcClient.sql("UPDATE idempotency_record SET created_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 6 MINUTE) WHERE id = :id")
                .param("id", abandoned).update();

        IdempotencyOutcome outcome = service.begin(scope("key-stale"), FINGERPRINT);

        assertThat(outcome).isInstanceOf(IdempotencyOutcome.Proceed.class);
        assertThat(((IdempotencyOutcome.Proceed) outcome).recordId()).isNotEqualTo(abandoned);
        assertThat(repository.findById(abandoned)).isEmpty();
    }

    @Test
    @DisplayName("버려진 표시라도 다른 지문이면 이어받지 않고 키 오용이다")
    void staleInProgressStillRejectsDifferentPayload() {
        String abandoned = proceed("key-stale-2");
        jdbcClient.sql("UPDATE idempotency_record SET created_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 6 MINUTE) WHERE id = :id")
                .param("id", abandoned).update();

        assertThatThrownBy(() -> service.begin(scope("key-stale-2"), OTHER_FINGERPRINT))
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED.name());
    }

    @Test
    @DisplayName("4xx 응답도 저장해서 재생한다")
    void storesClientErrors() {
        String recordId = proceed("key-6");
        service.complete(recordId, 422, null, "{\"code\":\"VALIDATION_FAILED\"}");

        IdempotencyOutcome outcome = service.begin(scope("key-6"), FINGERPRINT);

        assertThat(outcome).isInstanceOf(IdempotencyOutcome.Replay.class);
        assertThat(((IdempotencyOutcome.Replay) outcome).status()).isEqualTo(422);
    }

    @Test
    @DisplayName("5xx는 저장하지 않고 레코드를 지워 재요청이 핸들러를 다시 타게 한다")
    void doesNotStoreServerErrors() {
        String recordId = proceed("key-7");

        service.complete(recordId, 500, null, "{\"code\":\"INTERNAL_ERROR\"}");

        assertThat(repository.findById(recordId)).isEmpty();
        // 같은 키가 다시 들어오면 처리중(409)이 아니라 새 요청으로 취급된다.
        assertThat(service.begin(scope("key-7"), FINGERPRINT))
                .isInstanceOf(IdempotencyOutcome.Proceed.class);
    }

    @Test
    @DisplayName("멱등 범위는 사용자별로 갈린다")
    void scopeIsPerUser() {
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (2, 'other@getit.test', 'x', 'other-test', NOW(6), NOW(6))
                ON DUPLICATE KEY UPDATE email = VALUES(email)
                """).update();
        proceed("shared-key");

        IdempotencyScope otherUser = new IdempotencyScope(
                2L, "POST", "/api/automatic-purchases", "CREATE:/api/automatic-purchases",
                "shared-key", "CREATE_AUTOMATIC_PURCHASE", "AGENT");

        // 다른 사용자가 우연히 같은 키를 써도 충돌하지 않는다.
        assertThat(service.begin(otherUser, FINGERPRINT))
                .isInstanceOf(IdempotencyOutcome.Proceed.class);
    }

    @Test
    @DisplayName("같은 키라도 리소스 스코프가 다르면 별개 요청이다")
    void scopeIsPerResource() {
        proceed("same-key");

        IdempotencyScope otherResource = new IdempotencyScope(
                OWNER, "POST", "/api/orders/{orderId}/cancel", "ORDER:9107",
                "same-key", "CANCEL_ORDER", "ORDER");

        assertThat(service.begin(otherResource, FINGERPRINT))
                .isInstanceOf(IdempotencyOutcome.Proceed.class);
    }

    @Test
    @DisplayName("생성 명령이 확정한 리소스 PK를 레코드에 남긴다")
    void assignsResourceId() {
        String recordId = proceed("key-8");

        service.assignResource(recordId, 4821L);

        assertThat(repository.findById(recordId).orElseThrow().getResourceId()).isEqualTo(4821L);
    }

    private String proceed(String key) {
        IdempotencyOutcome outcome = service.begin(scope(key), FINGERPRINT);
        return ((IdempotencyOutcome.Proceed) outcome).recordId();
    }

    private static IdempotencyScope scope(String key) {
        return new IdempotencyScope(
                OWNER,
                "POST",
                "/api/automatic-purchases",
                "CREATE:/api/automatic-purchases",
                key,
                "CREATE_AUTOMATIC_PURCHASE",
                "AGENT");
    }
}
