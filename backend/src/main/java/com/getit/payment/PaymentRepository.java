package com.getit.payment;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    Optional<Payment> findByAgentId(Long agentId);

    /** 에이전트 목록 응답의 결제 요약. 한 건씩 읽으면 N+1이 된다. */
    List<Payment> findByAgentIdIn(Collection<Long> agentIds);

    /**
     * 같은 결제수단에 아직 열려 있는 다른 결제가 있는지 본다({@code AP-PAY-002}).
     *
     * <p>있으면 승인을 발행하지 않고 미룬다. 한 카드에 두 승인이 동시에 떠 있으면 한도 판정이
     * 순서에 따라 달라져 재현되지 않는 실패가 생긴다. {@code ix_payment_method_open}을 탄다.
     *
     * <p><b>나보다 늦게 만들어졌고 아직 승인을 보내지 않은 자동구매 결제는 세지 않는다.</b> 그 결제도 이
     * 조회로 나를 기다리므로, 서로 세면 둘 다 영원히 승인되지 않고 매물 두 건이 묶인다.
     */
    @Query("""
            select count(p) from Payment p
            where p.paymentMethodId = :paymentMethodId
              and p.id <> :selfId
              and p.status in (com.getit.payment.PaymentStatus.REQUESTED,
                               com.getit.payment.PaymentStatus.UNKNOWN)
              and (p.id < :selfId or p.agentId is null or p.providerIdempotencyKey is not null)
            """)
    long countOpenOnPaymentMethod(
            @Param("paymentMethodId") Long paymentMethodId, @Param("selfId") Long selfId);

    /**
     * 대사 대상 — 응답이 유실된 채 남아 있는 결제. {@code ix_payment_recovery}를 탄다.
     *
     * <p>{@code unknownSince}가 오래된 것부터 집는다. 고정 폴링 일정이 아니라 "밀린 것부터"라는
     * 뜻이며, 실제 복구 수단은 폴링이 아니라 같은 멱등키 재전송이다({@code AP-PAY-006}).
     */
    @Query("""
            select p from Payment p
            where p.status = com.getit.payment.PaymentStatus.UNKNOWN
              and p.unknownSince <= :threshold
            order by p.unknownSince asc, p.id asc
            """)
    List<Payment> findUnknownBefore(@Param("threshold") Instant threshold, Limit limit);

    /**
     * 재시작 후 재개 대상 — 승인을 아직 발행하지 않은 결제({@code AP-REC-002}).
     *
     * <p>멱등키가 {@code null}이라는 것이 "아직 한 번도 승인을 발행하지 않았다"의 표지다.
     * 그 값이 커밋된 뒤에만 외부 호출이 나가기 때문이다.
     *
     * <p><b>{@code agentId}로 거른다 — {@code paymentMethodId}가 아니다.</b> 사람이 등록 카드로
     * 사는 경로도 {@code paymentMethodId}를 채우게 됐으므로 그 컬럼은 더 이상 "자동구매인가"의
     * 대리 표지가 아니다. 사람이 응답을 기다리는 결제를 배경 작업이 나중에 대신 승인하면
     * 구매자가 보지 못한 청구가 생긴다.
     *
     * <p>수동 경로의 미발행 건은 {@link #findStalledHumanBefore}가 집어 취소한다
     * ({@code ESCROW-BUY-006}). 두 경로가 같은 모양의 행을 {@code agentId}로 나눠 가진다.
     */
    @Query("""
            select p from Payment p
            where p.status = com.getit.payment.PaymentStatus.REQUESTED
              and p.providerIdempotencyKey is null
              and p.agentId is not null
              and p.createdAt <= :threshold
            order by p.createdAt asc, p.id asc
            """)
    List<Payment> findUnissuedBefore(@Param("threshold") Instant threshold, Limit limit);

    /**
     * 승인을 발행하기 전에 멈춘 <b>수동·제안</b> 결제({@code ESCROW-BUY-006}).
     *
     * <p>{@code findUnissuedBefore}와 모양이 같고 {@code agentId} 조건만 반대다. 자동구매의
     * 미발행 건은 같은 멱등키로 승인을 이어 발행해 재개하지만, 사람이 기다리는 요청은 그 재개
     * 대상이 아니라서(사용자가 보지 못한 청구가 생긴다) 아무도 치우지 않고 남아 있었다.
     *
     * <p>{@code providerIdempotencyKey}가 {@code null}이므로 제공자 호출은 한 번도 나가지
     * 않았다 — 조회 없이 실패로 끝내도 청구를 놓치지 않는다.
     */
    @Query("""
            select p from Payment p
            where p.status = com.getit.payment.PaymentStatus.REQUESTED
              and p.providerIdempotencyKey is null
              and p.agentId is null
              and p.createdAt <= :threshold
            order by p.createdAt asc, p.id asc
            """)
    List<Payment> findStalledHumanBefore(@Param("threshold") Instant threshold, Limit limit);

    /**
     * 승인을 <b>발행해 놓고</b> 결과를 적지 못한 결제.
     *
     * <p>위 두 스캔과 멱등키 조건이 반대다. 키가 커밋된 뒤에만 외부 호출이 나가므로,
     * 키가 있는데 아직 {@code REQUESTED}라는 것은 <b>승인을 보냈고 그 결과를 모른다</b>는
     * 뜻이다 — {@code UNKNOWN}의 정의 그대로인데 상태만 그렇게 적히지 못한 것이다.
     *
     * <p>이 모양이 남는 경로는 둘이다. 확정 중에 프로세스가 죽거나, 확정 트랜잭션이
     * 롤백되면서 {@code SUCCEEDED}와 승인 키가 함께 사라지거나. 어느 쪽이든 카드는
     * 긁혔는데 우리 쪽에 흔적이 없고, 매물은 {@code PAYMENT_PENDING}에 갇힌다.
     *
     * <p>집어서 할 일은 {@code UNKNOWN}으로 적는 것뿐이다. 그 다음은 이미 있는 대사가
     * 한다 — 같은 멱등키로 재전송하면 제공자가 원 응답을 재생해 준다({@code AP-PAY-006}).
     * <b>여기서 새 키를 채번하는 경로는 없다.</b>
     *
     * <p><b>유예는 {@code updatedAt}으로 잰다 — 승인을 발행한 시각이다.</b> 이 모양에서 마지막 쓰기는 마커
     * 커밋이다(그 뒤의 쓰기는 상태를 바꾼다). {@code createdAt}으로 재면 자동구매 재개(AP-REC-002)가 오래전에
     * 만든 결제에 방금 마커를 커밋하고 응답을 기다리는 동안 이 스캔이 그 결제를 끌어간다.
     */
    @Query("""
            select p from Payment p
            where p.status = com.getit.payment.PaymentStatus.REQUESTED
              and p.providerIdempotencyKey is not null
              and p.updatedAt <= :threshold
            order by p.updatedAt asc, p.id asc
            """)
    List<Payment> findIssuedUnsettledBefore(@Param("threshold") Instant threshold, Limit limit);

    /**
     * 아직 끝나지 않은 결제들이 쓰기로 한 포인트({@code ESCROW-PT-005}). 차감은 성공 확정 때 하므로 그때까지는
     * 잔액에 남아 있다 — 빼고 보지 않으면 같은 포인트로 두 주문을 낸다. {@code ix_payment_buyer}를 탄다.
     */
    @Query("""
            select coalesce(sum(p.pointsUsed), 0) from Payment p
            where p.buyerId = :buyerId
              and p.status in (com.getit.payment.PaymentStatus.REQUESTED,
                               com.getit.payment.PaymentStatus.UNKNOWN,
                               com.getit.payment.PaymentStatus.REVIEW_REQUIRED)
            """)
    int sumPointsOfUnsettled(@Param("buyerId") Long buyerId);

    /**
     * 결제 하나를 배타 잠금으로 읽는다. {@code payment}에는 {@code version}이 없어(ERD §2) 결과를 적는 두 경로가
     * 겹치면 늦게 쓴 쪽이 이긴다 — 읽고-고쳐-쓰는 쪽은 이것으로 읽어 커밋된 결과 위에 낡은 판단을 쓰지 않는다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.id = :id")
    Optional<Payment> findByIdForUpdate(@Param("id") Long id);

    /**
     * 토스 {@code orderId}로 결제를 찾는다. 수동·제안 결제는 이 값이 곧 클라이언트의 {@code Idempotency-Key}라,
     * 5xx 뒤 같은 키로 다시 온 요청이 첫 요청이 만든 결제를 찾는 길이기도 하다(trade-api §1.5).
     */
    Optional<Payment> findByProviderOrderId(String providerOrderId);
}
