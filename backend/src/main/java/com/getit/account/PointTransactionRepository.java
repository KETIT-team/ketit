package com.getit.account;

import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * {@code point_transaction} 저장소. 조회 전용이다 — 쓰기는 {@link PointLedgerService}가 소유한다.
 */
public interface PointTransactionRepository extends JpaRepository<PointTransaction, Long> {

    @Query("""
            select p from PointTransaction p
            where p.userId = :userId
              and (
                    :cursorCreatedAt is null
                 or p.createdAt < :cursorCreatedAt
                 or (p.createdAt = :cursorCreatedAt and p.id < :cursorId)
              )
            order by p.createdAt desc, p.id desc
            """)
    List<PointTransaction> findPage(
            @Param("userId") Long userId,
            @Param("cursorCreatedAt") Instant cursorCreatedAt,
            @Param("cursorId") Long cursorId,
            Limit limit);

    /** 캐시({@code user.point_balance})와 대조하는 원장 합계. */
    @Query("select coalesce(sum(p.amount), 0) from PointTransaction p where p.userId = :userId")
    long sumAmountOf(@Param("userId") Long userId);
}
