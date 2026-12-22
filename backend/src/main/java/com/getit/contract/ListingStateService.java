package com.getit.contract;

/**
 * 매물 상태 전이. <b>구현은 BE-2(거래·주문), 호출은 BE-3(매물·가격제안)다.</b>
 *
 * <p>{@code listing.status}를 쓰는 곳을 한 군데로 모으기 위한 접점이다. 이 컬럼은
 * 판매자 등록·자동구매 매칭·수동구매·가격제안 예약·스케줄러가 모두 건드리는 이 시스템의
 * 가장 경합이 심한 값이고, 복귀 경로만 여섯 개다(listing-api.md §4.3).
 *
 * <p><b>BE-3은 매물의 나머지 컬럼(등록 정보, {@code deleted_at})만 쓰고 {@code status}는
 * 여기로 위임한다.</b> 반대로 BE-2는 등록 정보를 건드리지 않는다.
 */
public interface ListingStateService {

    /**
     * 가격제안 수락으로 매물을 10분 예약한다({@code AVAILABLE → RESERVED}).
     *
     * <p>매물 행 잠금을 잡고 상태를 확인한 뒤 전이한다. 이미 팔렸거나 다른 예약이 걸려 있으면
     * 상태 충돌이다.
     *
     * @param listingId      대상 매물
     * @param buyerId        예약을 가져가는 구매자. {@code listing.reserved_buyer_id}가 된다
     * @param reservedUntil  예약 만료 시각(수락 시점 + 10분)
     * @param expectedVersion 호출자가 읽은 {@code listing.version}
     * @throws com.getit.common.error.ApiException 상태 충돌이면 409, {@code version} 불일치면
     *                                            409 {@code VERSION_CONFLICT}
     */
    void reserveForOffer(Long listingId, Long buyerId, java.time.Instant reservedUntil, int expectedVersion);

    /**
     * 예약을 풀고 매물을 다시 유통시킨다({@code RESERVED → AVAILABLE}).
     *
     * <p>호출자는 10분 예약 만료 스케줄러 하나다({@code OFFER-RESV-003}). 철회·거절은 예약을 풀지 않는다 —
     * {@code ACCEPTED} 제안은 철회할 수 없고({@code OFFER-OFFER-010}) 거절은 {@code PENDING}에만 걸리기 때문이다.
     *
     * <p><b>멱등이다.</b> 매물이 {@code RESERVED}가 아니면 아무것도 바꾸지 않고 돌아온다. 만료 스케줄러와
     * 제안가 결제가 같은 매물 잠금을 경합해 결제가 먼저 {@code PAYMENT_PENDING}으로 바꿨으면 여기서 그만둔다
     * ({@code OFFER-RESV-005}).
     *
     * <p><b>판매자 상태 가드가 이 안에 들어 있다.</b> {@code user.seller_status}가 {@code ACTIVE}가
     * 아니면 {@code AVAILABLE}이 아니라 {@code SUSPENDED_BY_POLICY}로 되돌린다
     * ({@code LIST-STATE-007}). 호출자가 이 판단을 하지 않는다 — 같은 가드가 걸리는 복귀 경로가
     * 여섯 개고 그중 다섯이 BE-2 소유라 한 곳에 모아야 한다.
     *
     * @param listingId 대상 매물
     */
    void releaseReservation(Long listingId);

    /**
     * 판매자 본인의 요청으로 매물을 되살린다({@code SUSPENDED_BY_POLICY → AVAILABLE}, 또는 숨김
     * 해제 — {@code deleted_at}을 NULL로 되돌린다).
     *
     * <p>{@code POST /api/listings/{listingId}/reactivate}가 소유 확인을 끝낸 뒤 호출한다
     * ({@code LIST-STATE-006}). 호출자의 트랜잭션에 합류하며, 매물 행 잠금을 잡고 아래를 차례로 본다.
     * <ul>
     *   <li>영구 삭제({@code permanently_deleted_at}) — 409 {@code LISTING_PERMANENTLY_DELETED}</li>
     *   <li>되살릴 상태인가({@code SUSPENDED_BY_POLICY} 또는 숨김) — 아니면 409 {@code LISTING_NOT_SUSPENDED}</li>
     *   <li>{@code version} 일치 — 아니면 409 {@code VERSION_CONFLICT}</li>
     *   <li>회차 시작 전인가 — 아니면 409 {@code SESSION_ALREADY_STARTED}(listing-api.md 재활성화 5단계)</li>
     *   <li>판매자 상태 가드({@code LIST-STATE-007}) — {@code seller_status}가 {@code ACTIVE}가 아니면
     *       409 {@code SELLER_SUSPENDED}. 이 경로는 복귀 대신 거절한다 — 사람이 낸 요청이라 결과를 바로 돌려줄 수 있다</li>
     * </ul>
     *
     * <p>2026-09-07 BE-2·BE-3 협의로 추가한 접점이다. 매물 재활성이 {@code listing.status}를 쓰는 여섯
     * 복귀 경로 중 하나(listing-api.md §4.3)이므로 다른 다섯과 같은 소유자가 구현한다.
     *
     * @param listingId       대상 매물
     * @param expectedVersion 호출자가 읽은 {@code listing.version}
     * @throws com.getit.common.error.ApiException 위 순서의 409 중 하나
     */
    void reactivate(Long listingId, int expectedVersion);

    /**
     * 판매자가 정지될 때 그 판매자의 판매 중 매물을 모두 내린다({@code AVAILABLE → SUSPENDED_BY_POLICY},
     * {@code AP-ORDER-006}).
     *
     * <p>예약·결제 중·판매 완료 매물은 그대로 둔다. 예약과 결제가 깨져 돌아오는 매물은 각 복귀 경로의 가드가
     * 막는다({@code LIST-STATE-007}). 내려간 매물에 걸린 {@code PENDING} 가격제안은 같은 트랜잭션에서
     * 거절된다({@code OFFER-OFFER-013}).
     *
     * <p>호출자가 <b>판매자 행을 먼저 잠근 상태</b>에서 부른다. 잠금 순서는 판매자 → 매물이다.
     *
     * @param sellerId 정지되는 판매자
     */
    void suspendOnSale(Long sellerId);
}
