package com.getit.contract;

import java.util.Optional;

/**
 * 가격제안의 결제 연계. <b>구현은 BE-3(가격제안), 호출은 BE-2(제안가 결제)다.</b>
 *
 * <p>제안의 상태 어휘와 전이 규칙은 전부 BE-3이 소유한다. BE-2가 하는 일은 두 가지뿐이다 —
 * 결제해도 되는 제안인지 확인하고, 결제가 끝나면 그 제안을 {@code PAID}로 넘기는 것.
 */
public interface PriceOfferService {

    /**
     * 결제 가능한 제안인지 확인하고 체결 조건을 돌려준다.
     *
     * <p>세 가지를 함께 본다 — 상태가 {@code ACCEPTED}인가, 요청자가 그 제안의 구매자인가,
     * 10분 예약 창 안인가({@code ESCROW-BUY-002}).
     *
     * @param priceOfferId 대상 제안
     * @param buyerId      결제를 시도하는 사용자
     * @return 체결에 필요한 값
     * @throws com.getit.common.error.ApiException 그 구매자가 아니면 403, 상태가 아니거나 창이
     *                                            지났으면 409
     */
    PayableOffer requirePayable(Long priceOfferId, Long buyerId);

    /**
     * 이 결제로 체결된 제안을 찾는다. 결제 요청이 끝난 뒤 대사·관리자가 늦게 확정할 때 쓴다
     * ({@code OFFER-RESV-007}).
     *
     * <p>단가까지 맞춰 보는 이유는, 제안가 결제가 실패한 직후 같은 구매자가 정가로 다시 사면
     * {@code ACCEPTED} 제안이 잠시 남아 있기 때문이다. 정가로 산 결제가 그 제안을 가져가면 안 된다.
     *
     * @return {@code ACCEPTED}인 제안의 식별자. 제안가 결제가 아니면 비어 있다
     */
    Optional<Long> findAccepted(Long listingId, Long buyerId, int unitPrice);

    /**
     * 결제가 확정된 제안을 {@code ACCEPTED → PAID}로 넘긴다.
     *
     * <p><b>호출자의 주문 생성 트랜잭션 안에서 실행된다.</b>
     *
     * @param priceOfferId 대상 제안
     */
    void markPaid(Long priceOfferId);

    /**
     * 결제 가능한 제안의 스냅샷. 엔티티를 경계 너머로 넘기지 않기 위한 값 타입이다.
     *
     * @param priceOfferId 제안 식별자
     * @param listingId    대상 매물
     * @param buyerId      제안자이자 결제 주체
     * @param unitPrice    수락된 장당 단가. 이 값으로 승인 금액을 계산한다
     */
    record PayableOffer(Long priceOfferId, Long listingId, Long buyerId, int unitPrice) {
    }
}
