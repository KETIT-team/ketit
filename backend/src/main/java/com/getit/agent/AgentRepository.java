package com.getit.agent;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * {@code agent} 저장소.
 */
public interface AgentRepository extends JpaRepository<Agent, Long> {

    /**
     * 본인 에이전트 목록. 정렬은 {@code created_at DESC, id DESC}이고 커서는 그 축을 따른다.
     *
     * <p>{@code statuses}가 비어 있으면 상태로 거르지 않는다. {@code performanceId}가 null이면
     * 공연으로 거르지 않는다. 커서가 없으면 처음부터 읽는다.
     *
     * <p>소유자가 숨긴 행({@code hidden_at IS NOT NULL})은 늘 뺀다({@code AP-REG-011}). 상세 조회와
     * 재생성 판정({@link #existsBySourceAgentId})은 숨김과 무관하다.
     */
    @Query("""
            select a from Agent a
            where a.userId = :userId
              and a.hiddenAt is null
              and (:performanceId is null or a.performanceId = :performanceId)
              and (:#{#statuses.isEmpty()} = true or a.status in :statuses)
              and (
                    :cursorCreatedAt is null
                 or a.createdAt < :cursorCreatedAt
                 or (a.createdAt = :cursorCreatedAt and a.id < :cursorId)
              )
            order by a.createdAt desc, a.id desc
            """)
    List<Agent> findPage(
            @Param("userId") Long userId,
            @Param("performanceId") Long performanceId,
            @Param("statuses") List<AgentStatus> statuses,
            @Param("cursorCreatedAt") Instant cursorCreatedAt,
            @Param("cursorId") Long cursorId,
            Limit limit);

    Optional<Agent> findByIdAndUserId(Long id, Long userId);

    /**
     * 원본이 이미 재생성됐는지({@code AP-REG-007}). {@code ux_agent_source}를 탄다.
     *
     * <p><b>숨김을 보지 않는다.</b> 재생성본을 목록에서 숨겨도 원본의 재생성 1회는 이미 쓴 것이다
     * ({@code AP-REG-011}).
     */
    boolean existsBySourceAgentId(Long sourceAgentId);

    /**
     * 주어진 에이전트 중 이미 재생성된 원본의 id. 목록 응답의 {@code recreated}를 채운다.
     *
     * <p>재생성본이 숨겨졌거나 다른 페이지에 있어도 원본은 재생성됐다고 답해야 하므로, 목록
     * 응답의 {@code sourceAgentId}로 화면이 짐작하게 두지 않고 서버가 직접 센다.
     */
    @Query("select a.sourceAgentId from Agent a where a.sourceAgentId in :ids")
    List<Long> findRecreatedSourceIds(@Param("ids") Collection<Long> ids);

    /**
     * 종결된 에이전트 하나를 목록에서 숨긴다({@code AP-REG-011}). 바뀐 행 수를 돌려준다.
     *
     * <p>벌크 갱신이라 {@code @Version}과 {@code updated_at}을 건드리지 않는다 — {@link Agent#getHiddenAt()}을 보라.
     * 이미 숨긴 행은 {@code hidden_at is null}에 걸려 0을 돌려주고 처음 숨긴 시각이 남는다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Agent a set a.hiddenAt = :now
            where a.id = :id
              and a.status in :hideable
              and a.hiddenAt is null
            """)
    int hide(@Param("id") Long id, @Param("hideable") Collection<AgentStatus> hideable,
            @Param("now") Instant now);

    /** 한 회원의 종결된 에이전트를 전부 숨긴다. 진행 중인 것은 남는다({@code AP-REG-011}). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Agent a set a.hiddenAt = :now
            where a.userId = :userId
              and a.status in :hideable
              and a.hiddenAt is null
            """)
    int hideAllEnded(@Param("userId") Long userId,
            @Param("hideable") Collection<AgentStatus> hideable, @Param("now") Instant now);

    /**
     * 회원 행을 배타 잠금으로 잡는다. 등록·재생성이 같은 회원끼리 줄을 서게 하는 자리다
     * ({@code AP-REG-010}).
     *
     * <p>잠글 대상이 (회원, 공연) 조합인데 그런 행이 없어 회원 행을 잡는다. 같은 회원의
     * 다른 공연 등록도 잠깐 기다리게 되지만 잠금 구간에 외부 호출이 없어 짧다.
     */
    @Query(value = "SELECT id FROM `user` WHERE id = :userId FOR UPDATE", nativeQuery = true)
    Optional<Long> lockOwner(@Param("userId") Long userId);

    /** 한 회원이 한 공연에 둔 에이전트 수. {@code ix_agent_user (user_id, status)}를 탄다. */
    long countByUserIdAndPerformanceIdAndStatusIn(
            Long userId, Long performanceId, java.util.Collection<AgentStatus> statuses);

    /** 결제수단 해지가 정리 대상을 찾는 축. {@code ix_agent_payment_method}를 탄다. */
    List<Agent> findByPaymentMethodIdAndStatusIn(Long paymentMethodId, List<AgentStatus> statuses);

    /**
     * 매물 트리거 매칭의 후보 에이전트 번호 <b>전부</b>. 정렬은 {@code created_at ASC, id ASC}로
     * <b>먼저 등록한 사람이 먼저</b>다({@code AP-MATCH-002}).
     *
     * <p>건수를 자르지 않는다. 앞사람들이 상세 조건에서 떨어지면 잘린 뒤쪽의 맞는 사람을 놓친다. 대신
     * 가볍게 번호만 읽고, 조건은 호출자가 {@link #findByIdInOrderByCreatedAtAscIdAsc}로 나눠서 읽는다.
     *
     * <p>SQL 프리필터가 보는 축은 다섯뿐이다 — 상태·공연·회차·매수·최대단가({@code AP-MATCH-004}).
     * 좌석·연석·거래방식·평점 같은 나머지 조건은 {@code MatchRules}가 애플리케이션에서 판정한다.
     * JSON 배열 조건을 SQL로 내리면 인덱스를 못 타는 데다 규칙이 두 언어로 갈라진다.
     *
     * <p>{@code sessionId is null}인 에이전트는 그 공연의 전 회차를 받는다.
     *
     * <p>만료시각이 지난 에이전트는 후보에서 뺀다. 상태 전이({@code ACTIVE → EXPIRED})는 여전히 만료
     * 스케줄러가 소유하지만, 그 스케줄러는 1분에 200건씩만 바꾼다. 상태만 보면 인기 공연에서 한꺼번에
     * 기한이 지난 수천 건까지 번호를 읽어 묶음마다 상세 조건을 판정하게 된다. 최종 방어선은
     * {@code claimAgent}의 같은 조건이다.
     */
    @Query("""
            select a.id from Agent a
            where a.status = com.getit.agent.AgentStatus.ACTIVE
              and a.performanceId = :performanceId
              and (a.sessionId is null or a.sessionId = :sessionId)
              and a.quantity = :quantity
              and a.maxUnitPrice >= :unitPrice
              and a.expiresAt > :now
            order by a.createdAt asc, a.id asc
            """)
    List<Long> findCandidateIds(
            @Param("performanceId") Long performanceId,
            @Param("sessionId") Long sessionId,
            @Param("quantity") int quantity,
            @Param("unitPrice") int unitPrice,
            @Param("now") java.time.Instant now);

    /** 후보 번호 한 묶음을 우선순위 그대로 읽는다({@code AP-MATCH-002}). */
    List<Agent> findByIdInOrderByCreatedAtAscIdAsc(Collection<Long> ids);

    /** 한 공연의 에이전트를 먼저 등록한 순으로({@code AP-MATCH-002}). */
    List<Agent> findByPerformanceIdAndStatusOrderByCreatedAtAscIdAsc(Long performanceId, AgentStatus status);

    /**
     * 만료 대상 — 만료시각이 지난 {@code ACTIVE} 에이전트({@code ix_agent_expiry}).
     *
     * <p>{@code PAYMENT_PENDING}은 애초에 조회되지 않는다. 진행 중인 승인은 그대로 확정하고
     * 만료로 되돌리지 않는다(SEQ-11).
     */
    @Query("""
            select a.id from Agent a
            where a.status = com.getit.agent.AgentStatus.ACTIVE
              and a.expiresAt <= :now
            order by a.expiresAt asc
            """)
    List<Long> findExpiredIds(@Param("now") Instant now, Limit limit);
}
