package com.getit.settlement;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SettlementRepository extends JpaRepository<Settlement, Long> {

    /** 주문당 정산 하나({@code ux_settlement_order}). 확정 재시도가 두 번째를 만들지 않게 한다. */
    Optional<Settlement> findByOrderId(Long orderId);

    /**
     * 관리자 판정이 상태를 다시 볼 때 쓴다. 두 관리자가 같은 정산을 함께 열어 두었으면 둘 다 확인 대기를 읽은
     * 상태라, 잠그지 않으면 늦게 쓴 쪽이 앞의 판정을 덮는다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Settlement s where s.id = :id")
    Optional<Settlement> findByIdForUpdate(@Param("id") Long id);

    /**
     * 분쟁 접수가 "이체가 이미 나갔는가"를 볼 때 쓴다. 잠그며 읽어야 진행 중인 이체 선점이 커밋되기를 기다려
     * 그 결과를 본다 — 스냅숏으로 읽으면 선점 직전의 값을 보고 접수를 받아 버린다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Settlement> findWithLockByOrderId(Long orderId);

    /**
     * 이체를 집어 갈 정산. 조건 셋을 <b>전부</b> 만족해야 한다({@code ESCROW-STATE-009}).
     *
     * <ol>
     *   <li>아직 발행하지 않았다({@code provider_request_started_at IS NULL}).</li>
     *   <li><b>공연 시작 +24시간이 지났다.</b> 구매자가 공연 3일 전에 확정해도 그때 이체하지
     *       않는다 — 그 시각 전까지는 {@code CONFIRMED} 주문도 분쟁을 받을 수 있기 때문이다
     *       ({@code ESCROW-STATE-006}). 돈이 나간 뒤에는 되돌릴 수단이 없다.</li>
     *   <li>그 주문에 {@code OPEN} 분쟁이 없다.</li>
     *   <li><b>주문이 {@code CONFIRMED}다.</b> 정산이 생기는 경로는 구매확정과 {@code SELLER_WON}
     *       판정 둘뿐이고 둘 다 주문을 {@code CONFIRMED}로 옮긴다. 그러니 다른 상태의 주문에
     *       이체가 나간다면 그건 판정이 뒤집혔다는 뜻이다 — {@code BUYER_WON}은 주문을
     *       {@code REFUND_PENDING}으로 보내면서 환불을 만들므로, 이 조건이 없으면 같은 거래에
     *       환불과 정산이 <b>둘 다</b> 나간다. 분쟁이 {@code OPEN}인 동안만 막는 것으로는
     *       부족하다 — 판정이 끝나면 그 분쟁은 더 이상 {@code OPEN}이 아니다.</li>
     * </ol>
     *
     * <p>네이티브 질의인 이유는 {@code listing → performance_session} 조인이 필요하고
     * {@code listing}·{@code dispute}에 엔티티가 없기 때문이다(각각 BE-3, 분쟁 티켓 소유).
     */
    @Query(value = """
            SELECT s.* FROM settlement s
            JOIN `order` o ON o.id = s.order_id
            JOIN listing l ON l.id = o.listing_id
            JOIN performance_session ps ON ps.id = l.session_id
            WHERE s.status = 'REQUESTED'
              AND s.provider_request_started_at IS NULL
              AND DATE_ADD(ps.starts_at, INTERVAL 24 HOUR) <= :now
              AND o.status = 'CONFIRMED'
              AND NOT EXISTS (
                    SELECT 1 FROM dispute d WHERE d.order_id = o.id AND d.status = 'OPEN')
            ORDER BY s.created_at ASC, s.id ASC
            LIMIT :limit
            """, nativeQuery = true)
    List<Settlement> findTransferable(@Param("now") Instant now, @Param("limit") int limit);

    /**
     * 이체 발행을 선점한다({@code AP-ORDER-008}). <b>이 한 문장이 이중 이체의 방어선이다.</b>
     *
     * <p>읽어서 검사하고 엔티티로 쓰면, 동시에 들어온 두 실행이 둘 다 "아직 안 보냈다"를 읽고
     * 둘 다 이체를 발행한다. 조건을 {@code WHERE}에 두면 행 잠금을 먼저 얻은 쪽만 1을 받고,
     * 기다리던 쪽은 커밋된 최신 값으로 조건을 다시 평가해 0을 받는다.
     *
     * <p>받는 계좌도 <b>같은 문장에서</b> 적는다. 엔티티를 고쳐 두고 선점하면 그 저장이 먼저 나가면서
     * 낡은 사본의 컬럼 전부를 덮어쓴다 — 다른 실행이 방금 적은 발행 표시까지 지워져 이체가 두 번 나간다.
     *
     * <p>주문이 아직 {@code CONFIRMED}인지도 <b>같은 문장에서</b> 본다. 이체 스캔({@link #findTransferable})이
     * 집은 뒤 선점하기 전에 분쟁이 접수되면 주문은 {@code DISPUTED}가 되는데, 정산 컬럼만 보면 그대로
     * 선점해 판매자에게 돈이 나가고 뒤이은 {@code BUYER_WON}이 구매자에게도 환불한다({@code ESCROW-STATE-006}).
     * 판단의 직렬화는 호출자({@code SettlementTransactions.prepareAndStart})가 주문 행을 먼저 잠가 맞추고,
     * 이 조건은 그 잠금 없이 불려도 분쟁 중인 주문을 선점하지 않게 하는 마지막 방어다.
     *
     * <p>벌크 갱신은 {@code @LastModifiedDate}를 거치지 않으므로 {@code updatedAt}을 직접 적는다. 네이티브인
     * 이유는 {@code order} 테이블을 함께 봐야 해서다.
     *
     * @return 영향 행 수. 0이면 다른 실행이 이미 가져갔거나 주문이 확정 상태가 아니므로 <b>이체를 발행하면 안 된다</b>
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE settlement s
               SET s.provider_request_started_at = :now,
                   s.linked_account_id = :linkedAccountId,
                   s.updated_at = :now
             WHERE s.id = :id
               AND s.status = 'REQUESTED'
               AND s.provider_request_started_at IS NULL
               AND EXISTS (SELECT 1 FROM `order` o WHERE o.id = s.order_id AND o.status = 'CONFIRMED')
            """, nativeQuery = true)
    int claimForTransfer(
            @Param("id") Long id, @Param("linkedAccountId") Long linkedAccountId, @Param("now") Instant now);

    /**
     * 다시 보낼 때가 된 {@code FAILED} 정산({@code AP-ORDER-008}). 주문이 {@code CONFIRMED}인 것만이다 —
     * 분쟁 환불로 닫은 정산도 {@code FAILED}라서 이 조건이 없으면 환불한 거래에 정산이 다시 나간다.
     *
     * <ul>
     *   <li>판매자가 고칠 실패(받는 계좌 오류)는 거절된 계좌가 아닌 다른 계좌가 인증돼 있거나, 실패 뒤에 다시 인증했을
     *       때만. 시각만 비교하면 이체가 나가 있는 사이 계좌를 바꾼 건을 놓친다 — 거절이 교체보다 늦게 적힌다.</li>
     *   <li>그 밖의 실패는 {@code platformDueBefore} 이전에 실패한 것. 호출자가 첫 백오프
     *       ({@link SettlementPolicy#RETRY_BACKOFF_BASE})만큼 앞선 시각을 넘긴다. 시도 횟수에 따른
     *       정확한 간격은 {@code SettlementTransactions.reopenIfDue}가 본다.</li>
     * </ul>
     *
     * <p>판매자를 기다리는 건을 조건에서 미리 걸러야 한다. 시각 순으로 잘라 읽으므로, 오래 기다리는
     * 건이 앞자리를 차지하면 뒤의 건이 영영 집히지 않는다. {@code ix_settlement_recovery}를 탄다.
     */
    @Query(value = """
            SELECT s.* FROM settlement s
            JOIN `order` o ON o.id = s.order_id
            WHERE s.status = 'FAILED'
              AND o.status = 'CONFIRMED'
              AND (
                    (s.failure_code IN (:sellerFixable)
                     AND EXISTS (SELECT 1 FROM linked_account la
                                 WHERE la.user_id = s.seller_id AND la.verified_at IS NOT NULL
                                   AND (la.id <> s.linked_account_id OR la.verified_at > s.updated_at)))
                 OR ((s.failure_code IS NULL OR s.failure_code NOT IN (:sellerFixable))
                     AND s.updated_at <= :platformDueBefore))
            ORDER BY s.updated_at ASC, s.id ASC
            LIMIT :limit
            """, nativeQuery = true)
    List<Settlement> findRetryable(
            @Param("platformDueBefore") Instant platformDueBefore,
            @Param("sellerFixable") Collection<String> sellerFixable,
            @Param("limit") int limit);

    /**
     * 이체를 보내 놓고 결과를 적지 못한 정산. 이체 직후 서버가 죽으면 이 모양으로 남는다.
     *
     * <p>{@link #findTransferable}은 발행 표시가 없는 건만, {@link #findUnknownBefore}는
     * {@code UNKNOWN}만 보므로 여기서 집지 않으면 판매자가 영원히 돈을 받지 못한다.
     */
    @Query("""
            select s from Settlement s
            where s.status = com.getit.settlement.SettlementStatus.REQUESTED
              and s.providerRequestStartedAt <= :threshold
            order by s.providerRequestStartedAt asc, s.id asc
            """)
    List<Settlement> findStartedUnsettledBefore(
            @Param("threshold") Instant threshold, org.springframework.data.domain.Limit limit);

    /**
     * 결과를 적지 못한 정산을 미확정으로 옮긴다. 그 사이 결과가 적혔으면 아무것도 바꾸지 않는다.
     *
     * @return 영향 행 수
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Settlement s
               set s.status = com.getit.settlement.SettlementStatus.UNKNOWN,
                   s.updatedAt = :now
             where s.id = :id
               and s.status = com.getit.settlement.SettlementStatus.REQUESTED
               and s.providerRequestStartedAt <= :threshold
            """)
    int markStartedUnknown(
            @Param("id") Long id, @Param("threshold") Instant threshold, @Param("now") Instant now);

    /**
     * 대사 대상 — 이체를 발행했는데 결과가 미확정인 정산({@code ix_settlement_recovery}).
     *
     * <p><b>재이체하지 않는다.</b> 거래 내역 조회로만 판별하고, 그래도 안 되면
     * {@code REVIEW_REQUIRED}로 넘긴다.
     */
    @Query("""
            select s from Settlement s
            where s.status = com.getit.settlement.SettlementStatus.UNKNOWN
              and s.updatedAt <= :threshold
            order by s.updatedAt asc, s.id asc
            """)
    List<Settlement> findUnknownBefore(
            @Param("threshold") Instant threshold, org.springframework.data.domain.Limit limit);
}
