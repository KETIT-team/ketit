package com.getit.refund;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefundRepository extends JpaRepository<Refund, Long> {

    /**
     * 관리자가 실패로 확정한 환불을 새 멱등키로 다시 연다(ERD §5.6 {@code FAILED → REQUESTED}).
     *
     * <p>조건부 UPDATE라 두 관리자가 동시에 눌러도 한 번만 열린다. 읽고 고쳐 쓰면 늦은 쪽이 앞의
     * 키를 덮어써, 그 키로 이미 나간 취소와 다른 키로 두 번째 취소가 나갈 수 있다. 원 실패 시도의
     * 키를 쓰지 않는 이유는 토스가 같은 키에 실패 응답을 재생할 뿐이기 때문이다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Refund r
            set r.status = com.getit.refund.RefundStatus.REQUESTED,
                r.providerIdempotencyKey = :key,
                r.updatedAt = :now
            where r.id = :id and r.status = com.getit.refund.RefundStatus.FAILED
            """)
    int reopenFailed(@Param("id") Long id, @Param("key") String key, @Param("now") Instant now);

    /**
     * 관리자 판정이 상태를 다시 볼 때 쓴다. 두 관리자가 같은 환불을 함께 열어 두었으면 둘 다 확인 대기를 읽은
     * 상태라, 잠그지 않으면 늦게 쓴 쪽이 앞의 판정을 덮는다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Refund r where r.id = :id")
    Optional<Refund> findByIdForUpdate(@Param("id") Long id);

    /** 주문당 환불 최대 하나({@code ux_refund_order}). */
    Optional<Refund> findByOrderId(Long orderId);

    Optional<Refund> findByPaymentId(Long paymentId);

    /**
     * 카드 취소를 집어 갈 환불.
     *
     * <p><b>정산과 달리 지연이 없다</b>({@code ESCROW-STATE-009}). 공연 시작 +24시간을 기다리는
     * 것은 판매자에게 나가는 돈뿐이고, 구매자에게 돌려주는 돈은 늦출 이유가 없다.
     */
    @Query("""
            select r from Refund r
            where r.status = com.getit.refund.RefundStatus.REQUESTED
              and r.createdAt <= :threshold
            order by r.createdAt asc, r.id asc
            """)
    List<Refund> findExecutable(@Param("threshold") Instant threshold, Limit limit);

    /**
     * 대사 대상 — 취소 응답이 유실된 환불.
     *
     * <p>복구는 <b>같은 {@code provider_idempotency_key} 재전송</b>이다(토스 경계). 정산처럼
     * 마커를 보고 판단하지 않는다 — 제공자가 원 응답을 재생해 주기 때문이다.
     */
    @Query("""
            select r from Refund r
            where r.status = com.getit.refund.RefundStatus.UNKNOWN
              and r.updatedAt <= :threshold
            order by r.updatedAt asc, r.id asc
            """)
    List<Refund> findUnknownBefore(@Param("threshold") Instant threshold, Limit limit);
}
