# 가격제안

Jira: S15P21B105-59. 근거: OFFER-OFFER-001~013, OFFER-RESV-001~007, offer-chat-api.md §4·§5·§6.2.

`price_offer`의 쓰기 소유자다. `listing`은 행 잠금과 읽기만 하고 상태 쓰기는 `contract.ListingStateService`(구현 `matching.ListingStateTransitions`)에 위임한다. 제안은 `listing.price`를 바꾸지 않고 수락은 매칭을 돌리지 않는다.

## 경계

- `PriceOfferService`(BE-2가 호출)는 `PriceOfferContract`가 구현하고 `OfferService`에 위임한다. 접점 빈을 따로 둔 이유는 BE-2 테스트가 접점을 `@MockitoBean`으로 바꿔도 이 패키지의 빈이 함께 바뀌지 않게 하기 위해서다. `requirePayable`은 403 `FORBIDDEN`·404 `PRICE_OFFER_NOT_FOUND`·409 `PRICE_OFFER_NOT_PAYABLE`·409 `RESERVATION_EXPIRED`를 낸다(trade-api.md §4). `markPaid`는 `expires_at`을 보지 않는다 — 대사로 늦게 확정된 결제도 `PAID`가 맞다(OFFER-RESV-007).
- OFFER-OFFER-013(수락 외 경로로 매물이 `AVAILABLE`을 벗어나면 같은 트랜잭션에서 남은 `PENDING` 거절)은 `contract.ListingUnavailableEvent`로 받는다. 발행 지점은 매물 숨김·영구 삭제·회차 경과 비활성(BE-3)과 `MatchClaimService`·`PurchaseClaimService`의 `AVAILABLE → PAYMENT_PENDING` 전이(BE-2, 이 티켓에서 한 줄씩 추가)다. `@EventListener`는 발행 스레드에서 동기로 실행되어 발행 트랜잭션에 합류한다.
- OFFER-OFFER-015(매물 수정으로 조건을 잃은 `PENDING`만 거절)는 `contract.ListingTermsChangedEvent`로 받는다. 발행 지점은 `ListingService.update`(설명 단독 수정 제외)이고 매칭 재실행보다 먼저다. 수락도 같은 조건(`stillFits`)을 다시 본다.
- WebSocket `PRICE_OFFER_EVENT`는 커밋 뒤 `/sub/listings/{listingId}/price-offers`(판매자)와 `/sub/price-offers/{priceOfferId}`(구매자)에 발행한다. 구독 인가는 `chat.ChatStompInterceptor`가 `OfferSubscriptionGuard`로 확인한다.

## 예약 만료

`OfferReservationExpiryScheduler`가 30초마다 `RESERVED AND reserved_until <= now`를 스캔하고 매물마다 자기 트랜잭션에서 매물 행을 잠근 뒤 `ACCEPTED → EXPIRED`, `releaseReservation`(판매자 제재 가드 포함)을 수행한다. 매물이 `AVAILABLE`로 복귀한 경우에만 커밋 뒤 `ListingMatchingService.matchForListing`을 부른다. 스캔 대상이 `RESERVED`뿐이므로 결제로 `PAYMENT_PENDING`이 된 건은 잡히지 않는다.

같은 틱이 `ACCEPTED`인데 매물이 `RESERVED`·`PAYMENT_PENDING` 어느 쪽도 아닌 제안을 `EXPIRED`로 정리한다. 예약 시각이 남았어도 기다리지 않는다. 그 전에 다른 제안을 수락하면 수락 트랜잭션이 먼저 정리한다 — 두면 `ACCEPTED`가 둘이 되고, 같은 구매자가 옛 제안가로 결제할 수 있다. 제안가 결제가 실패로 확정돼 BE-2가 매물을 `AVAILABLE`로 되돌린 뒤 남는 제안이 여기 해당한다. `PriceOfferService`에 실패 통지 메서드를 더하지 않은 이유는 접점 시그니처 변경이 협의 대상이기 때문이며, 이 정리는 최대 한 주기 늦게 같은 결과에 도달한다.
