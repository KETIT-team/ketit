# 결제·환불 프론트엔드 연동 계약

이 문서는 S15P21B105-65에서 프론트엔드가 따라야 할 확정 계약과 실제 연동 전 확인할 협업 블로커를 정리한다. 규범 원본은 `docs/requirements/`와 `docs/api/`이며, 이 파일은 새 API나 정책을 정의하지 않는다. 정본이 바뀌면 정본 소유자가 먼저 반영하고 프론트엔드는 그 변경을 따른다.

## 1. 수동구매·제안가 결제 순서

`trade-api.md` §4와 `toss-payments-contract.md`에 따라 준비 API를 추가하지 않는다.

1. 매물 상세와 `GET /api/users/me`를 조회해 전량 가격, 배송비, 표시용 포인트 잔액을 계산한다.
2. 브라우저에서 UUID 하나를 만든다. 이 값은 토스 위젯의 `orderId`이자 구매 API의 `Idempotency-Key`다.
3. 카드 청구액을 `unitPrice × quantity + shippingFee - pointsUsed`로 설정하고 토스 위젯을 연다.
4. 성공 콜백의 `paymentKey`, `orderId`, `amount`를 세션에 보관한 시도 값과 대조한다. URL만으로 성공 처리하지 않는다.
   - 대조는 돌아온 순간의 시도 기록으로 한다. 맞으면 매물 상세 조회가 끝난 뒤 **누르지 않아도 한 번** 5번의 구매 API를 부른다(ref로 StrictMode 이중 effect·재렌더에도 한 번). `결제 결과 확인하기` 버튼은 결과를 모르는 실패(5xx·네트워크 — 시도 기록이 남은 경우) 뒤에만 나오고 같은 키로 다시 보낸다. 확정된 거절(4xx) 뒤에는 버튼을 두지 않고, 매물을 읽은 화면이면 콜백 쿼리를 걷어 결제 화면으로 되돌린다(다시 결제하면 새 키).
   - 실패·취소 콜백(`code`, `message`, `orderId`)은 토스 `message`를 한 줄로 보여 주고 결제 버튼을 그대로 둔다. 다시 결제하면 콜백의 `orderId`가 보관한 시도와 같을 때 그 시도를 버려 새 UUID로 시작한다 — 청구가 없다는 확정 결과이고 그 키로 구매 API를 부른 적도 없다.
5. 같은 UUID를 `Idempotency-Key`로 보내 구매 API를 한 번 호출한다. `orderId`는 본문에 넣지 않는다.
   - 일반 구매: `POST /api/listings/{listingId}/purchase`, 본문에 `paymentKey`, `amount`, `deliveryMethod`, `expectedUnitPrice`, `pointsUsed`.
   - 제안가 구매: `POST /api/price-offers/{priceOfferId}/purchase`, 본문에 `paymentKey`, `amount`, `deliveryMethod`, `pointsUsed`.
6. `orderId != null`, `orderStatus = PAID`인 서버 응답만 주문 성공으로 표시한다. 성공하면 `/trade/{orderId}`로 `replace` 이동하고 완료 안내는 주문 화면 토스트(`state.notice`)가 띄운다 — 콜백 주소가 히스토리에 남지 않아 새로고침·뒤로가기에 불일치 경고가 뜨지 않는다. `202`는 성공으로 표시하지 않고 `GET /api/payments/{paymentId}`의 안전한 상태와 `nextAction`을 보여준다(`features/trade/PaymentStatusPanel`). 제목은 상태마다 다르고, 끝나지 않은 결제(`AWAITING_RESULT` 3초·열 번 뒤 15초, `UNDER_REVIEW` 30초)는 스스로 다시 물어 `PAID`가 되면 주문으로 간다. **`FAILED`·`OFFSET_BY_REFUND`면 시도 기록(멱등키)을 버린다** — 5xx 뒤 같은 키로 다시 산 요청은 앞 결제의 상태를 202로 돌려주므로(trade-api §1.5) 키를 지키면 같은 실패만 재생된다. 같은 패널이 결제 확인 중 알림의 목적지 `/payments/:paymentId`(`PaymentStatusPage`)에도 있다.
   - 결제 버튼은 매물이 `AVAILABLE`일 때만(제안가 결제는 `RESERVED`도) 그린다. 그 밖의 상태는 상세와 같은 `구매할 수 없어요` 안내와 상세 링크다.
7. 포인트 전액 결제는 위젯을 열지 않고 `paymentKey`와 `amount`를 생략한 채 같은 구매 API를 호출한다.

현재 대응 구현은 `ApiCheckoutPage.tsx`, `checkout.ts`, `tossWidget.ts`, `commerce.ts`다. 콜백 시도에는 카드 원문이나 비밀키를 저장하지 않는다.

## 2. 포인트 동시 사용과 최종 잔액

- 화면의 `pointBalance`와 `maxPoints`는 입력 보조값일 뿐 승인값이 아니다.
- 서버가 매물 선점 트랜잭션에서 `pointsUsed`가 `totalAmount`와 쓸 수 있는 포인트(잔액 − 끝나지 않은 결제가 쓰기로 한 포인트)를 넘지 않는지 다시 확인한다.
- 다른 탭·주문이 먼저 포인트를 사용하면 서버의 `422 POINTS_INSUFFICIENT`를 표시하고 최신 프로필을 다시 조회한다. 프론트 계산만으로 재승인하거나 차액을 임의 조정하지 않는다.
- 성공 결과 트랜잭션에서만 `PURCHASE_REDEMPTION`과 최종 `user.point_balance`가 갱신된다. 결제 실패·미확정 동안에는 차감 성공으로 표시하지 않는다.
- 전액 환불 시 서버가 `REDEMPTION_REVERSED`로 사용 포인트 전액을 복원한다. 카드에는 실제 카드 청구분만 취소된다.

## 3. 판매자 페널티와 카드 해지

확정된 부분:

- 매물 등록은 인증 정산계좌와 활성 결제수단을 모두 요구한다(`LIST-REG-007`).
- 판매자 취소 환불은 구매자의 원 결제에 대한 카드 취소이며, 판매자 페널티 청구와 독립적으로 먼저 처리한다(`ESCROW-PT-001`).
- 페널티는 주문 총액의 10%를 판매자의 등록 카드에 청구한다. 실패해도 구매자 환불을 되돌리지 않는다.
- 판매자 귀책 사유(미전달·정보 불일치·입장 불가·정가 허위)의 분쟁에서 환불이 승인될 때도 같은 페널티를 청구한다(`ESCROW-PT-004`). 허위 연석은 판매 정지로, 기타는 처분 없이 끝난다.
- 카드 해지는 연결된 `ACTIVE` 자동구매를 종료하고 `PAYMENT_PENDING` 자동구매가 있으면 `DEFERRED`로 보류한다(`AP-REG-008`).

협업 블로커:

- 현재 카드 해지 계약에는 판매자의 `AVAILABLE` 매물이나 아직 취소 가능한 판매 주문을 검사하는 규칙이 없다.
- 따라서 등록 시 활성 카드가 있었더라도 판매자가 이후 모든 카드를 해지하면 취소 페널티 청구 시 활성 카드가 없을 수 있다. 이는 `ESCROW-PT-001`의 “판매자 등록 카드에 항상 청구” 및 “청구 대상에게 결제수단이 없는 경우는 생기지 않는다”는 설명과 충돌한다.
- 프론트는 임의로 해지를 막거나 특정 카드를 페널티 카드로 고정하지 않는다. 정본 소유자가 해지 거부 조건, 매물·주문 자동 처리, 또는 페널티 대상 카드 스냅샷 중 하나를 확정해 API 오류와 AC에 반영해야 실연동할 수 있다.

## 4. 환불·정산 문구

| 대상 | 수단 | 사용자 문구 |
|---|---|---|
| 구매자 환불 | 토스페이먼츠 원 결제 카드 취소 | `카드 결제 취소`, `포인트 복원` |
| 판매자 정산 | 플랫폼 계좌에서 판매자 인증계좌로 이체 | `정산계좌 이체` |
| 판매자 취소 페널티 | 판매자 등록 카드 빌링 승인 | `판매자 카드 페널티 청구` |

구매자 환불에 `계좌이체`, `환불계좌`, `계좌 미연결로 보류`를 쓰지 않는다. 판매자 정산에 `카드 환불`을 쓰지 않는다. `payment = CANCELLED`는 사용자 화면에서 “결제가 환불로 상쇄됨”으로 표현하며 제공자 내부 키는 노출하지 않는다.

## 5. 관리자 대사 화면에 필요한 계약

### 결제

- 확정: `GET /api/admin/payments/review-required`가 `paymentId`, `listingVersion`, `unknownSince`를 제공한다.
- 확정: `POST /api/admin/payments/{paymentId}/reconcile`은 `listingVersion`, `outcome`, `note`와 `Idempotency-Key`를 받는다.
- 결제는 토스 경계라 `operationRef`가 없다. 제공자 `orderId`와 `paymentKey`도 API로 노출하지 않는다.

### 분쟁

- 확정: `GET /api/admin/disputes`가 `dispute.version`과 `orderVersion`을 제공하고 상세·보호 증빙 조회로 이어진다.

### 정산·환불

- 명령 계약만 확정: `POST /api/admin/settlements/{settlementId}/reconcile`, `POST /api/admin/refunds/{refundId}/reconcile`.
- **조회 경로 미확정**: `REVIEW_REQUIRED` 정산·환불을 발견하고 `settlementId`·`refundId` 및 `orderVersion`을 얻을 관리자 목록 API가 문서와 서버 구현에 없다. 알려진 주문 ID를 전제로 한 주문 상세만으로는 전역 작업 큐를 만들 수 없다.
- **식별자 설명 충돌**: `trade-api.md` §1.13은 `refund REVIEW_REQUIRED`에 `operationRef`를 적지만, 같은 문서 §1.7·§4.3은 환불이 토스 경계라 `financial_operation`을 사용하지 않는다고 확정한다. 환불 화면은 정본 수정 전까지 `operationRef`를 가정하지 않는다.
- 정산은 SSAFY 경계이므로 관리자에게 안전한 내부 참조인 `operationRef`가 필요하다. 기관거래고유번호·제공자 거래 ID·내부 비밀값은 노출하지 않는다.

정본 소유자가 조회 경로와 응답 필드를 확정하기 전에는 관리자 정산·환불 큐를 구현하지 않는다.

## 6. 실연동 체크리스트

- [x] 위젯 `orderId`와 구매 요청 `Idempotency-Key`가 같은 UUID다.
- [x] 일반 구매만 `expectedUnitPrice`를 보낸다.
- [x] 카드 청구액 0원이면 위젯·`paymentKey`·`amount`를 생략한다.
- [x] URL 콜백만으로 주문 성공을 표시하지 않는다.
- [x] `202`는 상태별 제목과 중복 결제 금지를 표시하고, 끝날 때까지 다시 묻는다. 청구 없이 끝나면 새 키로 다시 결제한다.
- [x] 성공 후 프로필을 다시 읽어 포인트 잔액을 동기화한다.
- [x] 인증 갱신 뒤 변경 요청을 자동 재전송하지 않는다.
- [ ] 실제 토스 테스트 결제로 `paymentKey`·`orderId`·`amount` 왕복을 검증한다.
- [x] 동시 포인트 사용 두 요청의 `POINTS_INSUFFICIENT`와 최종 잔액을 서버 통합 테스트로 검증한다(`PointPurchaseFlowTest`).
- [ ] 판매자 카드 해지 정책 충돌을 정본 소유자가 해결한다.
- [ ] 관리자 정산·환불 조회 경로와 식별자 계약을 정본 소유자가 확정한다.

## 7. 검증 기록

- `npm.cmd run lint`: 통과(기존 Fast Refresh 경고 3건).
- `npm.cmd run build`: 통과(기존 번들 크기 경고 1건).
- 실제 토스 테스트 결제와 서버 동시 포인트 사용 통합 검증은 수행하지 않았으며 통과로 기록하지 않는다.
