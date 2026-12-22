package com.getit.contract;

/**
 * 포인트 원장. <b>구현은 BE-1(계정), 호출은 BE-2(주문 취소·구매·환불)다.</b>
 *
 * <p>{@code point_transaction}은 수정·삭제가 없는 순수 원장이고 {@code user.point_balance}는
 * 그 합계의 캐시다. <b>두 곳을 항상 같은 트랜잭션에서 함께 움직여야</b> 하므로 한 곳에 모은다.
 *
 * <p>자동구매 에이전트는 포인트를 쓰지 않는다(ERD §3.27).
 */
public interface PointService {

    /**
     * 포인트를 적립한다. 0이면 아무것도 적지 않는다.
     *
     * <p>판매자 취소로 피해를 본 구매자에게 보상할 때 쓴다
     * ({@code PENALTY_COMPENSATION}, {@code ESCROW-PT-003}).
     *
     * @param userId 적립 대상
     * @param amount 적립액(양수)
     * @param refId  근거 {@code cancellation_penalty.id}
     */
    void award(Long userId, int amount, Long refId);

    /**
     * 결제에 포인트를 사용한다({@code PURCHASE_REDEMPTION}, {@code ESCROW-PT-005}).
     *
     * <p>{@code 0 <= amount <= payment.total_amount}이며 사용액만큼 카드 승인 금액이 줄어든다.
     * 전액을 포인트로 내면 <b>토스 승인 호출 자체가 없다</b>.
     *
     * <p><b>호출자의 결제 트랜잭션 안에서 실행된다.</b>
     *
     * @param userId  사용자
     * @param amount  사용액(양수로 넘긴다. 원장에는 음수로 기록된다)
     * @param orderId 근거 주문
     * @throws com.getit.common.error.ApiException 잔액이 모자라면 422 {@code POINTS_INSUFFICIENT}
     */
    void redeem(Long userId, int amount, Long orderId);

    /**
     * 환불 시 사용했던 포인트를 되돌린다({@code REDEMPTION_REVERSED}).
     *
     * <p>{@code payment.points_used}와 같은 값을 복원한다.
     *
     * @param userId  사용자
     * @param amount  복원액(양수)
     * @param orderId 근거 주문
     */
    void reverseRedemption(Long userId, int amount, Long orderId);

    /**
     * 뒤에서 {@link #redeem}할 회원 행을 미리 잠근다.
     *
     * <p>{@code redeem}은 주문 id가 있어야 해서 주문 INSERT보다 뒤에 온다. 그런데 주문 INSERT가 외래 키
     * 검사로 구매자 행에 공유 잠금을 걸기 때문에, 같은 구매자의 두 결제가 그 잠금을 쥔 채 서로의 차감을
     * 기다리면 교착한다. <b>주문을 만들기 전에</b> 부르면 한쪽이 처음부터 기다린다.
     */
    void lockBalance(Long userId);
}
