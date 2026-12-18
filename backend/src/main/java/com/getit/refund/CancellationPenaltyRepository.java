package com.getit.refund;

import com.getit.payment.PaymentStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CancellationPenaltyRepository extends JpaRepository<CancellationPenalty, Long> {

    /** 판매자 취소 또는 판매자 귀책 분쟁 환불로 종결된 주문당 정확히 하나({@code ux_cancellation_penalty_order}). */
    Optional<CancellationPenalty> findByOrderId(Long orderId);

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
}
