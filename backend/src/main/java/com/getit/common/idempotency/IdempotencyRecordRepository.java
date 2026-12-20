package com.getit.common.idempotency;

import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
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

    @Query("""
            select r from IdempotencyRecord r
            where r.ownerUserId = :ownerUserId
              and r.method = :method
              and r.routeTemplate = :routeTemplate
              and r.resourceScopeKey = :resourceScopeKey
              and r.key = :key
            """)
    Optional<IdempotencyRecord> findByScope(
            @Param("ownerUserId") Long ownerUserId,
            @Param("method") String method,
            @Param("routeTemplate") String routeTemplate,
            @Param("resourceScopeKey") String resourceScopeKey,
            @Param("key") String key);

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
