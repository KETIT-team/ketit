package com.getit.common.idempotency;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * {@code idempotency_record} 저장소.
 *
 * <p>조회 축은 유니크 제약 {@code ux_idempotency_scope
 * (owner_user_id, method, route_template, resource_scope_key, `key`)}와 같다.
 */
public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, String> {

    String SCOPE_QUERY = """
            select r from IdempotencyRecord r
            where r.ownerUserId = :#{#scope.ownerUserId()}
              and r.method = :#{#scope.method()}
              and r.routeTemplate = :#{#scope.routeTemplate()}
              and r.resourceScopeKey = :#{#scope.resourceScopeKey()}
              and r.key = :#{#scope.key()}
            """;

    @Query(SCOPE_QUERY)
    Optional<IdempotencyRecord> findByScope(@Param("scope") IdempotencyScope scope);

    /** INSERT가 먼저 온 요청을 기다린 뒤라면 최초 조회 시점의 스냅샷 대신 최신 행을 읽어야 한다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(SCOPE_QUERY)
    Optional<IdempotencyRecord> findByScopeForUpdate(@Param("scope") IdempotencyScope scope);

    @Modifying
    @Query(value = """
            INSERT INTO idempotency_record (id, owner_user_id, operation, resource_type, resource_scope_key,
                                            method, route_template, `key`, request_fingerprint, created_at)
            VALUES (:#{#record.id}, :#{#record.ownerUserId}, :#{#record.operation}, :#{#record.resourceType},
                    :#{#record.resourceScopeKey}, :#{#record.method}, :#{#record.routeTemplate},
                    :#{#record.key}, :#{#record.requestFingerprint}, :createdAt)
            ON DUPLICATE KEY UPDATE id = id
            """, nativeQuery = true)
    void insertIfAbsent(@Param("record") IdempotencyRecord record, @Param("createdAt") Instant createdAt);

    /**
     * 버려진 처리 중 표시를 지운다. 조건부라 이어받으려는 요청이 둘이어도 한쪽만 1을 받는다 — 다른 쪽은 행 잠금을
     * 기다렸다가 0을 받고, 먼저 이어받은 요청이 처리 중이라는 판정으로 돌아간다.
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            delete from IdempotencyRecord r
            where r.id = :id and r.responseStatus is null and r.createdAt <= :abandonedBefore
            """)
    int deleteAbandoned(@Param("id") String id, @Param("abandonedBefore") Instant abandonedBefore);
}
