package com.getit.refund;

import com.getit.payment.PaymentStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CancellationPenaltyRepository extends JpaRepository<CancellationPenalty, Long> {

    /** 판매자 취소 또는 판매자 귀책 분쟁 환불로 종결된 주문당 정확히 하나({@code ux_cancellation_penalty_order}). */
    Optional<CancellationPenalty> findByOrderId(Long orderId);

    /** 관리자 판정이 상태를 다시 볼 때 쓴다. 잠그지 않으면 늦게 쓴 관리자가 앞의 판정을 덮는다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from CancellationPenalty p where p.id = :id")
    Optional<CancellationPenalty> findByIdForUpdate(@Param("id") Long id);

    /**
     * 청구를 집어 갈 페널티.
     *
     * <p><b>환불과 완전히 독립이다</b>({@code ESCROW-PT-001}). 환불이 성공했든 실패했든 이
     * 스캔은 자기 일을 한다 — 페널티 청구 실패가 구매자 환불을 막으면 안 되고, 그 반대도
     * 마찬가지다.
     */
    @Query("""
            select p from CancellationPenalty p
            where p.status in (:statuses)
              and p.createdAt <= :threshold
            order by p.createdAt asc, p.id asc
            """)
    List<CancellationPenalty> findByStatusIn(
            @Param("statuses") List<PaymentStatus> statuses,
            @Param("threshold") Instant threshold,
            Limit limit);

    /**
     * 미확정으로 오래 남은 페널티({@code ix_cancellation_penalty_recovery}).
     *
     * <p>만든 시각이 아니라 <b>미확정이 된 시각</b>으로 잰다. 서버가 멈춰 있다가 늦게 처음 청구한 건을 만든
     * 시각으로 재면, 응답을 한 번 잃자마자 재시도 없이 사람에게 넘어간다. 재시도는 상태를 바꾸지 않아
     * {@code updatedAt}을 올리지 않는다.
     */
    @Query("""
            select p from CancellationPenalty p
            where p.status = com.getit.payment.PaymentStatus.UNKNOWN
              and p.updatedAt <= :threshold
            order by p.updatedAt asc, p.id asc
            """)
    List<CancellationPenalty> findUnknownBefore(@Param("threshold") Instant threshold, Limit limit);
}
