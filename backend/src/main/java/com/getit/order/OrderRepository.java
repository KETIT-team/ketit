package com.getit.order;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface OrderRepository extends JpaRepository<Order, Long> {

    /**
     * 결제당 주문 하나라는 불변식({@code ux_order_payment})을 애플리케이션 쪽에서 먼저 확인할 때
     * 쓴다. 확정 트랜잭션이 재시도될 때 같은 주문을 두 번 만들지 않기 위한 것이며, <b>제약을
     * 대신하지는 않는다</b> — 경합에서 최종 판정은 유니크 제약이 한다.
     */
    Optional<Order> findByPaymentId(Long paymentId);

    /**
     * 주문 행을 잠그고 읽는다. 분쟁 접수가 쓴다 — 정산 이체 선점({@code SettlementTransactions.prepareAndStart})도
     * 같은 행을 먼저 잠그므로, 둘이 겹치면 한쪽이 커밋한 결과를 다른 쪽이 보고 판단한다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Order> findWithLockById(Long id);

    /** 에이전트당 주문 하나({@code ux_order_agent}). 자동구매 응답의 {@code orderId}가 이 값이다. */
    Optional<Order> findByAgentId(Long agentId);

    /** 목록 응답의 {@code orderId}를 일괄 조회한다. 한 건씩 읽으면 N+1이 된다. */
    List<Order> findByAgentIdIn(Collection<Long> agentIds);

    /**
     * 자동확정 대상({@code AP-ORDER-003}, {@code ESCROW-STATE-003}).
     *
     * <p>기준은 {@code performance_session.starts_at + 24h}이며 <b>별도 컬럼이 없다</b> —
     * {@code listing → performance_session}을 조인해 계산한다.
     *
     * <p>{@code DISPUTED}는 애초에 스캔에서 빠진다. 분쟁은 자동확정과 정산을 함께 멈춘다.
     * 발송 표시 시각({@code TICKET_SENT})은 이 시각에 영향을 주지 않는다.
     *
     * <p>네이티브 질의인 이유는 {@code listing}에 엔티티가 없기 때문이다(BE-3 소유).
     */
    @Query(value = """
            SELECT o.id FROM `order` o
            JOIN listing l ON l.id = o.listing_id
            JOIN performance_session ps ON ps.id = l.session_id
            WHERE o.status IN ('PAID', 'TICKET_SENT')
              AND DATE_ADD(ps.starts_at, INTERVAL 24 HOUR) <= :now
              AND NOT EXISTS (
                    SELECT 1 FROM dispute d WHERE d.order_id = o.id AND d.status = 'OPEN')
            ORDER BY o.created_at ASC, o.id ASC
            LIMIT :limit
            """, nativeQuery = true)
    List<Long> findAutoConfirmable(
            @org.springframework.data.repository.query.Param("now") java.time.Instant now,
            @org.springframework.data.repository.query.Param("limit") int limit);
}
