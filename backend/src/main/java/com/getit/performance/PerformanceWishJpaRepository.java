package com.getit.performance;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** 찜 읽기·쓰기({@code PERF-WISH-001}). 유일성은 {@code ux_wish_member}가 지킨다. */
public interface PerformanceWishJpaRepository extends JpaRepository<PerformanceWish, Long> {

    boolean existsByUserIdAndPerformanceId(Long userId, Long performanceId);

    /** 중복 찜이면 최초 시각을 유지하고, 외래 키 위반은 그대로 보고한다. */
    @Modifying
    @Query(value = """
            INSERT INTO performance_wish (user_id, performance_id, created_at)
            VALUES (:userId, :performanceId, :createdAt)
            ON DUPLICATE KEY UPDATE user_id = user_id
            """, nativeQuery = true)
    void insertIfAbsent(@Param("userId") long userId, @Param("performanceId") long performanceId,
            @Param("createdAt") Instant createdAt);

    @Transactional
    long deleteByUserIdAndPerformanceId(Long userId, Long performanceId);

    /**
     * 찜 목록의 첫 페이지. 찜한 순서(최근 먼저)이며 <b>기간이 끝난 공연을 여기서 뺀다</b>
     * ({@code PERF-WISH-003}, {@code PERF-WISH-004}).
     *
     * <p>예전에는 행을 먼저 자르고 서비스가 끝난 공연을 걸렀다. 한 번에 한 페이지만 주던
     * 때는 그래도 됐지만, 커서로 이어 받게 되면 끝난 공연이 많은 페이지가 짧아지거나 비어서
     * "더 있다"면서 아무것도 안 보이는 페이지가 생긴다. 자르기 전에 걸러야 페이지가 꽉 찬다.
     */
    @Query("""
            SELECT w FROM PerformanceWish w, Performance p
            WHERE p.id = w.performanceId AND w.userId = :userId AND p.endsOn >= :today
            ORDER BY w.createdAt DESC, w.id DESC
            """)
    List<PerformanceWish> findListed(
            @Param("userId") Long userId, @Param("today") LocalDate today, Pageable pageable);

    /** {@link #findListed}의 다음 페이지. 커서는 앞 페이지 마지막 행의 {@code (created_at, id)}다. */
    @Query("""
            SELECT w FROM PerformanceWish w, Performance p
            WHERE p.id = w.performanceId AND w.userId = :userId AND p.endsOn >= :today
              AND (w.createdAt < :createdAt OR (w.createdAt = :createdAt AND w.id < :id))
            ORDER BY w.createdAt DESC, w.id DESC
            """)
    List<PerformanceWish> findListedAfter(
            @Param("userId") Long userId, @Param("today") LocalDate today,
            @Param("createdAt") Instant createdAt, @Param("id") Long id, Pageable pageable);

    /**
     * 이 회원이 찜한 공연 식별자 전체.
     *
     * <p>목록 화면이 카드마다 찜 여부를 묻지 않게 하려는 것이다. 공연 목록은 공개 읽기라
     * 응답에 회원별 값을 실을 수 없으므로({@code SecurityConfig}), 화면이 이 집합을 한 번
     * 받아 들고 카드에 겹쳐 그린다. 정수 배열이라 수백 개여도 가볍다.
     */
    @Query("SELECT w.performanceId FROM PerformanceWish w WHERE w.userId = :userId ORDER BY w.performanceId ASC")
    List<Long> findAllPerformanceIds(@Param("userId") Long userId);

    /** 이 회원이 찜한 공연만 골라 준다. 목록의 하트 상태를 한 번에 채우는 데 쓴다. */
    @Query("""
            SELECT w.performanceId
            FROM PerformanceWish w
            WHERE w.userId = :userId AND w.performanceId IN :performanceIds
            """)
    List<Long> findWishedPerformanceIds(
            @Param("userId") Long userId, @Param("performanceIds") Collection<Long> performanceIds);
}
