# 주문 API 명세

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` §3·§11·§13.5·§14
> 요구사항: `docs/requirements/escrow-order-requirements.md` (36개 `ESCROW-*` ID)
> 형식·공통 규약 정본: `docs/api/trade-api.md` §1 (인증, 커서 페이지네이션, `version`, `Idempotency-Key`, 오류 응답, 상태 노출 매핑)
> ERD: `docs/erd/getit-erd.md` §3.10 `` `order` ``, §3.16 `dispute`, §3.17 `dispute_evidence`, §3.17.1 `admin_dispute_chat_audit`
> 작성일: 2026-08-27

## 1. 범위와 경계

이 문서는 **주문 영역의 진입점**이다. 주문 생성·전이·분쟁 판정 엔드포인트 열네 개는 이미 `docs/api/trade-api.md`가 정본으로 정의했으므로 여기서 계약을 다시 쓰지 않는다. §2의 색인이 그 열네 개를 한 줄씩 가리킨다.

이 문서가 **직접 정의하는 것**은 여덟 개다. 모두 `docs/api/trade-api.md`의 엔드포인트에 없는 경로다.

- `GET /api/orders` — 구매자 관점 주문 목록
- `GET /api/seller/orders` — 판매자 관점 주문 목록(이행해야 할 주문)
- `GET /api/disputes` — 구매자 본인이 접수한 분쟁 목록
- `GET /api/disputes/{disputeId}` — 분쟁 상세(거래 당사자와 `ADMIN`)
- `GET /api/disputes/{disputeId}/evidence/{evidenceId}` — 증빙 파일 다운로드
- `GET /api/admin/disputes` — 관리자 분쟁 심사 큐
- `GET /api/admin/disputes/{disputeId}/chat` — 분쟁에 연결된 거래 채팅 읽기 전용 조회
- `GET /api/admin/disputes/{disputeId}/chat-images/{imageId}` — 분쟁 거래 채팅 이미지 다운로드

그 밖에 이 문서가 확정하는 것이 셋 있다. 분쟁 증빙을 어떤 요청 모양으로 싣는지(§5), 여덟 개 상태 전이 각각을 어떤 엔드포인트가 일으키고 어떤 전이는 엔드포인트 없이 스케줄러가 소유하는지(§6), 그리고 여덟 번째 화살표 `CONFIRMED → DISPUTED`가 기존 분쟁 접수 계약에 더하는 선행조건(§6.3)이다.

**다른 문서가 정본인 것**: 매물 등록·수정·검색, 가격제안의 생성·수락·만료, 채팅, 리뷰, 공연·회차 카탈로그, 계정·프로필. 결제수단·연결계좌·자동구매 에이전트는 자동구매 API가 정본이다.

---

## 2. 이미 명세된 주문·분쟁 엔드포인트 색인

정본은 모두 `docs/api/trade-api.md`다. 이 표는 찾아가기 위한 색인이며 계약을 요약하거나 대체하지 않는다. 계약이 다르면 언제나 정본이 이긴다.

| 엔드포인트 | 하는 일 | 정본 위치 |
|---|---|---|
| `POST /api/listings/{listingId}/purchase` | `AVAILABLE` 매물을 일반 카드 결제로 즉시 구매해 주문을 만든다 | 자동구매 API §4 |
| `POST /api/price-offers/{priceOfferId}/purchase` | 수락된 제안 단가로 예약 창 안에서 결제해 주문을 만든다 | 자동구매 API §4 |
| `GET /api/orders/{orderId}` | 주문 상세의 정본 표현을 반환한다(구매자·판매자·`ADMIN`) | 자동구매 API §4 |
| `GET /api/payments/{paymentId}` | 결제 하나의 사용자 안전 상태와 다음 행동 문구를 반환한다 | 자동구매 API §4 |
| `POST /api/orders/{orderId}/ticket-sent` | 판매자가 발송·전달을 표시해 `PAID → TICKET_SENT`로 전이한다 | 자동구매 API §4 |
| `POST /api/orders/{orderId}/ticket-received` | 판매자가 표시를 빠뜨린 주문에 구매자가 수령을 기록해 같은 `PAID → TICKET_SENT`로 전이한다. 구매확정이 아니다 | 자동구매 API §4 |
| `POST /api/orders/{orderId}/confirm` | 구매자가 구매확정해 `CONFIRMED` + `settlement REQUESTED`를 만든다 | 자동구매 API §4 |
| `POST /api/orders/{orderId}/cancel` | 판매자가 `PAID` 주문을 취소해 `REFUND_PENDING` + `refund REQUESTED`를 만든다 | 자동구매 API §4 |
| `POST /api/orders/{orderId}/disputes` | 구매자가 분쟁을 접수해 주문을 `DISPUTED`로 옮긴다. **본 문서 §5·§6.3이 증빙 영상과 `CONFIRMED` 접수를 더한다** | 자동구매 API §4 |
| `GET /api/admin/payments/review-required` | 관리자 확인이 필요한 결제 큐를 조회한다 | 자동구매 API §5 |
| `POST /api/admin/payments/{paymentId}/reconcile` | `REVIEW_REQUIRED` 결제를 성공·실패로 확정한다 | 자동구매 API §5 |
| `POST /api/admin/disputes/{disputeId}/resolve` | 관리자가 환불 요청을 승인(`BUYER_WON`)·거절(`SELLER_WON`)한다 | 자동구매 API §5 |
| `POST /api/admin/settlements/{settlementId}/reconcile` | `REVIEW_REQUIRED` 정산을 성공·실패로 확정한다 | 자동구매 API §5 |
| `POST /api/admin/refunds/{refundId}/reconcile` | `REVIEW_REQUIRED` 환불을 성공·실패로 확정한다 | 자동구매 API §5 |
| `POST /api/admin/refunds/{refundId}/retry` | 실패로 확정한 환불을 새 멱등키로 다시 연다 | 자동구매 API §5 |
| `GET /api/admin/{settlements,refunds,penalties}/review-required` | 관리자가 확인할 정산·환불·페널티 목록을 조회한다 | 자동구매 API §5 |
| `POST /api/admin/penalties/{penaltyId}/reconcile` | `REVIEW_REQUIRED` 페널티를 성공·실패로 확정한다 | 자동구매 API §5 |

---

## 3. 주문 목록 API

두 목록은 같은 `` `order` `` 행을 서로 다른 소유 조건과 서로 다른 노출 필드로 본다. 자동구매·수동구매·제안가 결제 주문이 한 목록에 섞여 나오며 경로별 분기를 두지 않는다(`ESCROW-FLOW-001`). 항목 표현은 `GET /api/orders/{orderId}`(자동구매 API §4)의 **부분집합**이며 새 필드를 만들지 않는다.

### GET /api/orders

구매자 본인의 주문 목록을 조회한다.

- **액터**: `USER`(구매자)
- **소유 조건**: `` `order`.buyer_id = :authUserId ``인 행만 반환한다. 다른 사용자의 주문은 애초에 조회 결과에 들어오지 않으므로 이 엔드포인트에는 소유 위반 오류가 없다.
- **헤더**: `Authorization` 필수. 조회 전용이므로 `Idempotency-Key`를 요구하지 않는다.
- **`version`**: 요구하지 않는다(조회).
- **쿼리 파라미터**

| 파라미터 | 필수 | 검증 |
|---|---|---|
| `status` | N | 콤마로 구분한 주문 상태 다중 필터. 값은 `PAID`·`TICKET_SENT`·`CONFIRMED`·`REFUND_PENDING`·`CANCELLED`·`DISPUTED`·`REFUNDED`뿐이며 생략하면 전체. 목록 밖 값은 422 `VALIDATION_FAILED` |
| `cursor` | N | 불투명 문자열. 해석 실패는 400 `MALFORMED_REQUEST` |
| `limit` | N | 기본 20, 최대 100. 초과·비정수는 422 `VALIDATION_FAILED` |

스키마에 없는 쿼리 파라미터가 실리면 400 `MALFORMED_REQUEST`다(요구사항 §1.2 (a)).

- **정렬**: `` `order`.created_at DESC, `order`.id DESC ``. 인덱스는 `ix_order_buyer (buyer_id, status)`로 좁힌 뒤 정렬한다.

요청 예시

```
GET /api/orders?status=PAID,TICKET_SENT&limit=20
Authorization: Bearer <access-token>
```

응답 `200 OK`

```json
{
  "items": [
    {
      "id": 9107,
      "status": "PAID",
      "version": 0,
      "sellerId": 3110,
      "listing": {
        "id": 5120,
        "performanceId": 101,
        "performanceTitle": "2026 서울 재즈 페스티벌",
        "posterUrl": "https://cdn.example.org/poster/101.jpg",
        "venueName": "올림픽공원 88잔디마당",
        "sessionId": 733,
        "sessionStartsAt": "2026-08-28T20:00:00+09:00",
        "seatType": "RESERVED",
        "seatGrade": "VIP"
      },
      "unitPrice": 105000,
      "quantity": 2,
      "shippingFee": 3000,
      "totalAmount": 213000,
      "deliveryMethod": "SHIPPING",
      "agentId": 4835,
      "paymentState": "PAID",
      "refundState": null,
      "disputeStatus": null,
      "autoConfirmAt": "2026-08-29T20:00:00+09:00",
      "disputableUntil": "2026-08-29T20:00:00+09:00",
      "allowedActions": ["MARK_TICKET_RECEIVED", "OPEN_DISPUTE"],
      "createdAt": "2026-08-26T16:42:07+09:00"
    }
  ],
  "nextCursor": "eyJjcmVhdGVkQXQiOiIyMDI2LTA4LTI2VDE2OjQyOjA3KzA5OjAwIiwiaWQiOjkxMDd9",
  "hasNext": true
}
```

| 필드 | 근거 |
|---|---|
| `unitPrice` | `` `order`.price ``의 API 표기(자동구매 API §1.9) |
| `paymentState`·`refundState` | §1.13의 노출 상태. `refund`는 구매자에게만 보이며 `settlement`는 이 목록에 없다 |
| `disputeStatus` | 그 주문의 최신 `dispute.status`(`OPEN`·`RESOLVED`) 또는 분쟁이 없으면 `null` |
| `autoConfirmAt` | `performance_session.starts_at + 24h`의 파생값. 컬럼이 아니다 |
| `disputableUntil` | 같은 시각의 다른 이름이며 분쟁 접수 기한이다(`ESCROW-STATE-006`). `CONFIRMED` 주문에서도 이 시각까지는 `OPEN_DISPUTE`가 남아 있다는 것을 화면이 보여주기 위한 파생값이다 |
| `allowedActions` | §1.13의 허용 다음 행동을 구매자 역할로 필터한 값. `PAID`는 `["MARK_TICKET_RECEIVED", "OPEN_DISPUTE"]`(수령 확인은 `POST /api/orders/{orderId}/ticket-received`, `ESCROW-STATE-010`), `TICKET_SENT`는 `["CONFIRM", "OPEN_DISPUTE"]`, 그 주문에 `OPEN` 분쟁이 있으면 `[]`, `disputableUntil` 이전이고 정산 이체가 실행되지 않은 `CONFIRMED`는 `["OPEN_DISPUTE"]`, 그 밖의 상태는 `[]` |

- **상태·`version` 전제조건**: 없다(조회 전용). 항목의 `version`은 후속 변경 명령에 그대로 넣는 값이다.
- **멱등성**: 해당 없음.
- **부수효과**: 없다. DB 전이 0건, 알림 0건, 외부 호출 0건.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `MALFORMED_REQUEST` | 400 | `cursor` 해석 실패, 스키마에 없는 쿼리 파라미터 |
| `VALIDATION_FAILED` | 422 | `status` 목록 밖 값, `limit > 100` 또는 비정수 |

- **요구사항**: ESCROW-FLOW-001, ESCROW-STATE-004(구매자 취소가 `allowedActions`에 없다), ESCROW-STATE-006(`disputableUntil`), ESCROW-FLOW-002(`REFUND_PENDING`을 종결로 표시하지 않는다)

### GET /api/seller/orders

판매자가 이행해야 할 주문 목록을 조회한다. 판매자는 `` `order` ``에 컬럼이 없고 `listing.seller_id`로만 연결되므로(ERD §3.10) 구매자 목록과 경로를 나눈다.

- **액터**: `USER`(판매자)
- **소유 조건**: `` `order`.listing_id ``가 가리키는 `listing.seller_id = :authUserId`인 행만 반환한다. 조회 계획은 `ix_listing_seller (seller_id, status)`로 판매자 매물을 좁힌 뒤 `ux_order_listing`으로 주문을 잇는다.
- **헤더**: `Authorization` 필수.
- **`version`**: 요구하지 않는다(조회).
- **쿼리 파라미터**: `status`·`cursor`·`limit`. 검증은 `GET /api/orders`와 동일하다. 판매자 화면의 이행 대기 큐는 `status=PAID,TICKET_SENT`로 만든다.
- **정렬**: `` `order`.created_at DESC, `order`.id DESC ``.

응답 `200 OK`

```json
{
  "items": [
    {
      "id": 9107,
      "status": "PAID",
      "version": 0,
      "buyerId": 4021,
      "listing": {
        "id": 5120,
        "performanceId": 101,
        "performanceTitle": "2026 서울 재즈 페스티벌",
        "sessionId": 733,
        "sessionStartsAt": "2026-08-28T20:00:00+09:00",
        "seatType": "RESERVED",
        "seatGrade": "VIP",
        "status": "SOLD"
      },
      "unitPrice": 105000,
      "quantity": 2,
      "shippingFee": 3000,
      "totalAmount": 213000,
      "deliveryMethod": "SHIPPING",
      "settlementState": null,
      "disputeStatus": null,
      "autoConfirmAt": "2026-08-29T20:00:00+09:00",
      "allowedActions": ["MARK_TICKET_SENT", "CANCEL"],
      "createdAt": "2026-08-26T16:42:07+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

- `settlementState`는 §1.13의 정산 노출 상태(`REQUESTED`·`AWAITING_RESULT`·`SUCCEEDED`·`FAILED`·`UNDER_REVIEW`)이며 판매자와 `ADMIN`에게만 노출한다. `refund`는 이 목록에 없다.
- `settlementState = REQUESTED`는 정산 행이 만들어졌다는 뜻이지 입금되었다는 뜻이 아니다. 공연 시작 +24시간 전에는 외부 이체를 실행하지 않는다(`ESCROW-STATE-009`).
- `allowedActions`는 판매자 역할로 필터한다. `PAID`는 `["MARK_TICKET_SENT", "CANCEL"]`, 그 밖의 모든 상태는 `[]`다. 판매자에게는 구매확정·분쟁 접수 경로가 없다.
- `totalAmount`가 곧 정산 예정액이다. 수수료 차감이 없으므로 별도 정산액 필드를 두지 않는다(`ESCROW-AMT-003`·`ESCROW-AMT-004`).
- **부수효과**: 없다.

오류: `GET /api/orders`와 동일한 세 가지(`UNAUTHENTICATED` 401, `MALFORMED_REQUEST` 400, `VALIDATION_FAILED` 422).

- **요구사항**: ESCROW-STATE-001, ESCROW-STATE-005, ESCROW-STATE-009, ESCROW-AMT-004, ESCROW-FLOW-001

---

## 4. 분쟁 조회 API

접수(`POST /api/orders/{orderId}/disputes`)와 판정(`POST /api/admin/disputes/{disputeId}/resolve`)은 자동구매 API가 정본이다. 이 절은 그 사이에 없던 **읽기 경로 여섯 개**를 정의한다.

**소유 위반의 응답 코드**: 분쟁과 주문은 이미 거래 양측 모두에게 보이므로 존재를 숨기지 않는다. 당사자가 아닌 `USER`의 접근은 403 `FORBIDDEN`이다(요구사항 §1.2 (c), `ESCROW-DISPUTE-001`). 역할이 부족한 `/api/admin/**` 접근도 403 `FORBIDDEN`이다.

### GET /api/disputes

로그인한 구매자가 자기 주문들에 접수한 분쟁을 최신 접수순 커서 페이지로 돌려준다. 마이페이지 "분쟁 심사 내역" 화면이 쓰며, 각 항목에서 `GET /api/disputes/{disputeId}`로 들어간다.

- **액터**: `USER`(구매자)
- **소유 조건**: `dispute.order_id`가 가리키는 주문의 `buyer_id = :authUserId`인 행만 반환한다. 다른 사용자의 분쟁은 애초에 결과에 들어오지 않으므로 이 엔드포인트에는 소유 위반 오류가 없다. 판매자로서 받은 분쟁도 들어오지 않는다 — 판매자에게는 이 목록이 없다(`ESCROW-DISPUTE-008`).
- **헤더**: `Authorization` 필수. 조회 전용이므로 `Idempotency-Key`를 요구하지 않는다.
- **`version`**: 요구하지 않는다(조회).
- **쿼리**: `cursor`·`limit`만 받는다. 공통 커서 규약(자동구매 API §1.3)을 따른다 — `limit`은 1~100이고 기본 20, 범위 밖은 422다. 그 밖의 쿼리 파라미터는 400 `MALFORMED_REQUEST`다. 본문은 없다.
- **정렬**: `dispute.created_at DESC`, 같은 시각이면 `dispute.id DESC`. 커서는 이 두 축을 쓴다.
- 주문당 분쟁은 이력을 통틀어 하나라(§6.3) 길이가 주문 수를 넘지 않지만, 주문 수에는 상한이 없어 한 번에 전부 돌려주지 않는다(2026-09-25 개정, 전에는 봉투 없는 배열 하나였다).

요청 예시

```
GET /api/disputes?limit=20
Authorization: Bearer <access-token>
```

응답 `200 OK`

```json
{
  "items": [
    {
      "id": 91,
      "orderId": 9142,
      "reason": "TICKET_NOT_DELIVERED",
      "status": "OPEN",
      "resolution": null,
      "createdAt": "2026-09-03T21:40:00+09:00",
      "performanceTitle": "2026 서울 재즈 페스티벌",
      "sessionStartsAt": "2026-09-05T19:00:00+09:00"
    },
    {
      "id": 88,
      "orderId": 9107,
      "reason": "FALSE_ADJACENCY",
      "status": "RESOLVED",
      "resolution": "SELLER_WON",
      "createdAt": "2026-08-29T10:12:00+09:00",
      "performanceTitle": "2026 서울 재즈 페스티벌",
      "sessionStartsAt": "2026-08-28T20:00:00+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

접수한 분쟁이 없으면 `200 OK`와 `{"items": [], "nextCursor": null, "hasNext": false}`다.

| 필드 | 근거 |
|---|---|
| `id`·`orderId` | `dispute.id`·`dispute.order_id`. 상세 조회와 주문 이동에 쓴다 |
| `reason` | `ESCROW-DISPUTE-002`의 고정 사유 코드 하나 |
| `status` | `OPEN`·`RESOLVED` |
| `resolution` | `RESOLVED`일 때만 non-null이며 `BUYER_WON`(환불 승인)·`SELLER_WON`(환불 거절)이다. 승소·패소 표현을 쓰지 않는다(`ESCROW-STATE-007`) |
| `createdAt` | 접수 시각 |
| `performanceTitle` | `performance.title`. 주문의 매물 → 회차 → 공연을 따라간다. 이름은 주문 목록의 `listing.performanceTitle`과 같다 |
| `sessionStartsAt` | `performance_session.starts_at`(KST). 이름은 주문 목록·관리자 큐의 `sessionStartsAt`과 같다 |

- 공연명·회차 시각은 목록 한 번의 조회에서 조인으로 읽는다. 항목마다 따로 읽지 않는다(2026-09-26 추가 — 전에는 없어 화면이 주문 번호만 보여 줬다).
- 설명(`description`)·증빙·그 밖의 주문 요약·`version`은 이 목록에 없다. 모두 `GET /api/disputes/{disputeId}`에서 읽는다.
- **상태·`version` 전제조건**: 없다(조회 전용).
- **멱등성**: 해당 없음.
- **부수효과**: 없다. DB 전이 0건, 알림 0건, 외부 호출 0건.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | `cursor`·`limit` 밖의 쿼리 파라미터, 해석할 수 없는 `cursor` |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `VALIDATION_FAILED` | 422 | `limit`이 1~100 밖 |

- **요구사항**: ESCROW-DISPUTE-008, ESCROW-DISPUTE-002, ESCROW-STATE-007

### GET /api/disputes/{disputeId}

분쟁 하나의 상세를 조회한다. 구매자·판매자·`ADMIN`이 같은 경로를 쓰고 노출 필드만 다르다.

- **액터**: `USER`(그 주문의 구매자 또는 판매자), `ADMIN`
- **소유 조건**: `dispute.order_id`가 가리키는 주문의 `buyer_id = :authUserId` 또는 그 주문 매물의 `listing.seller_id = :authUserId`. `ADMIN`은 전역 조회한다. 그 밖의 `USER`는 403 `FORBIDDEN`이다.
- **헤더**: `Authorization` 필수.
- **경로 파라미터**: `disputeId` — `dispute.id`.
- **쿼리·본문**: 없다.

응답 `200 OK` (구매자 시점)

```json
{
  "id": 88,
  "orderId": 9107,
  "reason": "FALSE_ADJACENCY",
  "description": "같은 열이라고 안내받았으나 실제로는 통로를 사이에 둔 좌석이었습니다.",
  "status": "OPEN",
  "resolution": null,
  "version": 0,
  "resolvedAt": null,
  "createdAt": "2026-08-29T10:12:00+09:00",
  "order": {
    "id": 9107,
    "status": "DISPUTED",
    "version": 2,
    "totalAmount": 213000,
    "sessionStartsAt": "2026-08-28T20:00:00+09:00"
  },
  "evidence": [
    {
      "id": 301,
      "originalName": "seat-a.jpg",
      "mimeType": "image/jpeg",
      "size": 1843200,
      "downloadUrl": "/api/disputes/88/evidence/301"
    },
    {
      "id": 304,
      "originalName": "entrance.mp4",
      "mimeType": "video/mp4",
      "size": 10485760,
      "downloadUrl": "/api/disputes/88/evidence/304"
    }
  ]
}
```

`ADMIN` 응답은 위에 `resolvedBy`(판정 관리자 `user.id`, ERD §3.16의 노출 등급 `ADMIN`)와 `orderVersion`(= `order.version`, 판정 명령에 넣을 stale-read 가드 값)을 더한다. 판매자 응답은 `resolvedBy`를 포함하지 않는다.

- `dispute_evidence.file_path`는 어떤 역할에도 노출하지 않는다(자동구매 API §1.8). 파일은 `downloadUrl`로만 접근한다.
- `resolution`은 `RESOLVED`일 때만 non-null이며 값은 `BUYER_WON`(환불 승인)·`SELLER_WON`(환불 거절)이다. 응답 어디에도 승소·패소 표현을 쓰지 않는다(`ESCROW-STATE-007`).
- 판정 사유 메모는 `dispute`에 컬럼이 없으므로 어떤 응답에도 넣지 않는다.
- **상태·`version` 전제조건**: 없다(조회 전용). `version`과 `orderVersion`은 `POST /api/admin/disputes/{disputeId}/resolve`가 요구하는 두 값이다.
- **부수효과**: 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `FORBIDDEN` | 403 | 그 주문의 구매자·판매자가 아닌 `USER` |
| `DISPUTE_NOT_FOUND` | 404 | `disputeId`에 해당하는 행 없음 |

- **요구사항**: ESCROW-DISPUTE-002, ESCROW-DISPUTE-003, ESCROW-DISPUTE-004, ESCROW-DISPUTE-006

### GET /api/disputes/{disputeId}/evidence/{evidenceId}

증빙 파일 하나를 내려받는다. 자동구매 API의 분쟁 접수 절이 "증빙은 별도 다운로드 경로로만 제공하며 그 경로는 자동구매 범위 밖"이라고 남겨 둔 경로이며, 관리자가 증빙을 보지 못하면 `ESCROW-DISPUTE-004`의 심사 자체가 성립하지 않는다.

- **액터**: `USER`(그 주문의 구매자 또는 판매자), `ADMIN`
- **소유 조건**: `GET /api/disputes/{disputeId}`와 같다. 추가로 `dispute_evidence.dispute_id = :disputeId`여야 하며, 다른 분쟁의 증빙 id를 끼워 넣으면 404 `EVIDENCE_NOT_FOUND`다.
- **헤더**: `Authorization` 필수. 영상 재생을 위해 `Range` 헤더를 받는다.
- **경로 파라미터**: `disputeId`, `evidenceId`.

응답 `200 OK` — 본문은 JSON이 아니라 파일 바이트다.

```
HTTP/1.1 200 OK
Content-Type: video/mp4
Content-Length: 10485760
Content-Disposition: attachment; filename="entrance.mp4"
Accept-Ranges: bytes
Cache-Control: private, no-store
```

`Range` 헤더가 있으면 `206 Partial Content`로 해당 구간만 보낸다. 영상 30초·20MB 상한 안에서 브라우저가 탐색 재생을 할 수 있게 하는 것이 유일한 목적이며 서버는 어떤 변환도 하지 않는다(`ESCROW-DISPUTE-003`).

- `Content-Type`은 DB의 `dispute_evidence.mime_type`을 그대로 쓴다. 저장 시 실제 MIME으로 판정한 값이므로 확장자를 다시 믿지 않는다.
- `Content-Disposition`의 파일명은 `original_name`이다. `file_path`는 헤더·본문 어디에도 넣지 않는다.
- **상태·`version` 전제조건**: 없다. 분쟁이 `RESOLVED`가 되어도 증빙은 계속 조회할 수 있다(감사 기록).
- **부수효과**: 없다. 외부 호출 0회.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `FORBIDDEN` | 403 | 그 주문의 구매자·판매자가 아닌 `USER` |
| `DISPUTE_NOT_FOUND` | 404 | `disputeId` 부재 |
| `EVIDENCE_NOT_FOUND` | 404 | `evidenceId` 부재 또는 그 분쟁 소속이 아님 |
| `INTERNAL_ERROR` | 500 | DB에 행은 있으나 로컬 디스크에서 파일을 읽을 수 없음 |

- **요구사항**: ESCROW-DISPUTE-003, ESCROW-DISPUTE-004

### GET /api/admin/disputes

관리자 분쟁 심사 큐를 조회한다. `GET /api/admin/payments/review-required`가 결제에 대해 하는 일을 분쟁에 대해 한다. `ESCROW-DISPUTE-006`이 적은 대로 `OPEN` 분쟁은 기한 경과로 스스로 비워지지 않고 정산과 환불을 무기한 보류시키므로, 이 목록은 관리자 화면의 상시 작업 큐다.

- **액터**: `ADMIN`
- **소유 조건**: 없다(관리자 전역 조회). `USER` 토큰의 호출은 403 `FORBIDDEN`이다.
- **헤더**: `Authorization` 필수.
- **쿼리 파라미터**

| 파라미터 | 필수 | 검증 |
|---|---|---|
| `status` | N | `OPEN` 또는 `RESOLVED`. 생략하면 `OPEN`. 그 밖의 값은 422 `VALIDATION_FAILED` |
| `reason` | N | 고정 사유 여섯 개 중 하나. 생략하면 전체. 목록 밖 값은 422 `VALIDATION_FAILED` |
| `cursor` | N | 불투명 문자열. 해석 실패는 400 `MALFORMED_REQUEST` |
| `limit` | N | 기본 20, 최대 100 |

- **정렬**: `dispute.created_at ASC, dispute.id ASC`. 오래 기다린 건이 먼저 나오며 `GET /api/admin/payments/review-required`의 규칙과 같다.

응답 `200 OK`

```json
{
  "items": [
    {
      "disputeId": 88,
      "orderId": 9107,
      "reason": "FALSE_ADJACENCY",
      "status": "OPEN",
      "resolution": null,
      "version": 0,
      "orderStatus": "DISPUTED",
      "orderVersion": 2,
      "buyerId": 4021,
      "buyerNickname": "콘서트가자",
      "sellerId": 3110,
      "sellerNickname": "티켓정리",
      "totalAmount": 213000,
      "deliveryMethod": "SHIPPING",
      "performanceTitle": "로이킴 LIVE TOUR",
      "sessionStartsAt": "2026-08-28T20:00:00+09:00",
      "evidenceCount": { "image": 3, "video": 1 },
      "settlementState": "REQUESTED",
      "refundState": null,
      "createdAt": "2026-08-29T10:12:00+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

- `version`과 `orderVersion`은 `POST /api/admin/disputes/{disputeId}/resolve`가 함께 요구하는 두 값이다. 이 목록이 그 두 값을 한 번에 주므로 관리자 콘솔이 판정 전에 상세를 다시 읽지 않아도 된다.
- `settlementState`가 `REQUESTED`인 항목은 `CONFIRMED`에서 넘어온 분쟁이다. 정산 행은 이미 있으나 외부 이체는 실행되지 않은 상태이며(`ESCROW-STATE-006`·`ESCROW-STATE-009`), `SELLER_WON`으로 판정하면 그 행이 그대로 살아 이체 시점 규칙을 따른다.
- `performanceTitle`·`buyerNickname`·`sellerNickname`은 관리자가 어느 거래인지 알아보라고 싣는다(2026-09-28). 번호(`orderId`·`buyerId`·`sellerId`)만으로는 목록에서 거래를 알아볼 수 없었다. 번호는 그대로 남는다 — 판정·조회 경로가 번호로 움직인다. 닉네임은 `user.nickname`, 공연명은 주문의 매물 → 회차 → 공연을 따라간 `performance.title`이며 셋 다 null이 아니다.
- `evidenceCount`는 `dispute_evidence`를 `mime_type`으로 나눈 개수다. 파일 목록과 경로는 이 응답에 없으며 `GET /api/disputes/{disputeId}`에서 읽는다.
- **상태·`version` 전제조건**: 없다(조회 전용).
- **부수효과**: 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `FORBIDDEN` | 403 | `ADMIN`이 아닌 역할 |
| `MALFORMED_REQUEST` | 400 | `cursor` 해석 실패, 스키마에 없는 쿼리 파라미터 |
| `VALIDATION_FAILED` | 422 | `status`·`reason` 목록 밖 값, `limit > 100` |

- **요구사항**: ESCROW-DISPUTE-004, ESCROW-DISPUTE-006

### GET /api/admin/disputes/{disputeId}/chat

관리자가 신고 거래의 구매자·판매자 대화를 읽기 전용으로 조회한다.

- **액터**: `ADMIN`
- **소유 조건**: `dispute.order_id = chat_room.order_id`인 채팅방 하나만 조회한다. 일반 채팅방 ID를 입력받지 않는다.
- **쿼리**: `cursor` 선택, `limit` 선택(기본 50, 최대 100). 응답 `items`는 최신 메시지부터 내림차순이다.
- 참여자가 숨긴 채팅방도 심사 자료로 조회한다. 관리자 조회는 구매자·판매자의 읽음 위치나 숨김 상태를 바꾸지 않는다.
- 호출할 때마다 `admin_dispute_chat_audit`에 분쟁·채팅방·관리자·열람 시각을 기록한다.

응답 `200 OK`

```json
{
  "disputeId": 88,
  "roomId": 17,
  "orderId": 9107,
  "buyer": { "userId": 4021, "nickname": "구매자" },
  "seller": { "userId": 3110, "nickname": "판매자" },
  "items": [
    {
      "messageId": 701,
      "senderId": 3110,
      "senderRole": "SELLER",
      "senderNickname": "판매자",
      "type": "TEXT",
      "text": "전달한 좌석 정보를 다시 확인해 주세요.",
      "images": [],
      "createdAt": "2026-09-23T10:12:00+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

오류: 401 `UNAUTHENTICATED`, 403 `FORBIDDEN`, 404 `DISPUTE_CHAT_NOT_FOUND`, 400 `MALFORMED_REQUEST`, 422 `VALIDATION_FAILED`(`limit`).

- **요구사항**: ESCROW-DISPUTE-004, ESCROW-DISPUTE-007

### GET /api/admin/disputes/{disputeId}/chat-images/{imageId}

위 관리자 채팅 조회에 포함된 이미지 원본을 인증된 경로로 내려받는다. `imageId`가 같은 분쟁의 거래 채팅에 속할 때만 반환한다.

- **액터**: `ADMIN`
- **응답**: 저장된 실제 MIME과 크기를 사용한 원본 바이트, `Cache-Control: no-store`, `Content-Disposition: inline`, `X-Content-Type-Options: nosniff`.
- **부수효과**: 없음. 채팅 페이지 조회 시점에만 감사 행을 기록한다.

오류: 401 `UNAUTHENTICATED`, 403 `FORBIDDEN`, 404 `DISPUTE_CHAT_NOT_FOUND`.

- **요구사항**: ESCROW-DISPUTE-004, ESCROW-DISPUTE-007

---

## 5. 분쟁 증빙을 싣는 방법 (별도 업로드 엔드포인트를 만들지 않는다)

**결정**: 증빙은 `POST /api/orders/{orderId}/disputes` 요청 본문에 함께 싣는다. 업로드 전용 엔드포인트도, 업로드 토큰도, 임시 첨부 리소스도 만들지 않는다.

근거는 하나다. `dispute`·`dispute_evidence`·`order DISPUTED`는 한 트랜잭션에 기록해야 하는데(자동구매 API §4의 분쟁 접수 부수효과), 업로드를 분리하면 어느 분쟁에도 매달리지 않은 파일이 로컬 디스크에 남고 그것을 지울 회수 작업과 초안 상태를 새로 만들어야 한다. 이미지 3장과 30초 영상 하나는 한 요청으로 보내기에 충분히 작다.

**요청 모양** — `Content-Type: multipart/form-data`

| 파트 이름 | 반복 | 필수 | 내용 |
|---|---|---|---|
| `payload` | 1회 | Y | `version`·`reason`·`description`을 담은 JSON. 스키마는 자동구매 API §4의 분쟁 접수 절이 정본이다 |
| `evidence` | 최대 4회 | N | 증빙 파일. 이미지와 영상이 같은 파트 이름을 공유하고 서버가 실제 MIME으로 분류한다 |

`evidence` 파트를 이미지용과 영상용으로 나누지 않는 이유는, 나누어도 개수·용량·포맷 검증을 양쪽에서 똑같이 해야 해서 파트 이름만 늘기 때문이다.

**검증** (`ESCROW-DISPUTE-003`) — 순서대로 판정하며 하나라도 걸리면 **어떤 파일도 디스크에 쓰지 않고** 분쟁을 만들지 않는다.

| 판정 | 위반 시 |
|---|---|
| 실제 MIME이 `image/jpeg`·`image/png`·`video/mp4` 중 하나 | 422 `EVIDENCE_TYPE_NOT_ALLOWED` |
| 이미지 3장 이하 | 422 `EVIDENCE_TOO_MANY` |
| 이미지 1장당 5MB 이하 | 422 `EVIDENCE_TOO_LARGE` |
| 영상 1개 이하 | 422 `VIDEO_TOO_MANY` |
| 영상 20MB 이하 | 422 `EVIDENCE_TOO_LARGE` |
| 영상 재생 길이 30초 이하 | 422 `VIDEO_TOO_LONG` |
| 파일 이름이 공백이 아니고 255자 이하이며 제어문자가 없을 것 | 422 `VALIDATION_FAILED`(`evidence` / `FILE_NAME_INVALID`) |

- 형식 판정은 확장자가 아니라 실제 MIME 타입으로 한다. `video/mp4`는 컨테이너가 MP4이고 영상 트랙 코덱이 H.264일 때만 통과하며, 그 밖의 컨테이너·코덱은 `EVIDENCE_TYPE_NOT_ALLOWED`다.
- 재생 길이는 업로드한 MP4의 컨테이너 메타데이터에서 읽는다. 서버는 재인코딩하지 않는다.
- 파일 이름 상한 255자는 `dispute_evidence.original_name` VARCHAR(255)와 같은 값이다. 세는 단위는 자바 UTF-16 코드유닛이라 이모지 한 글자가 2로 세지며, MySQL이 세는 문자 수보다 항상 크거나 같다 — 즉 검증을 통과한 이름은 반드시 컬럼에 들어간다. **상한을 올리려면 컬럼도 같이 올린다.** 디렉터리 성분(`/`·`\`)은 저장 전에 버린다.
- 통과한 파일은 앱 서버 로컬 디스크에 저장하고 DB `dispute_evidence`에 `file_path`·`original_name`·`mime_type`·`size` 네 값을 기록한다. 영상과 이미지는 같은 테이블이며 `mime_type`으로만 구분한다(새 테이블 없음).
- 응답은 자동구매 API §4가 정의한 `201 Created` 본문 그대로이고, `evidence` 배열에 영상 항목이 `"mimeType": "video/mp4"`로 함께 나온다.

- **요구사항**: ESCROW-DISPUTE-003, ESCROW-DISPUTE-002

---

## 6. 주문 상태머신의 API 계약

`ESCROW-STATE-008`이 정한 여덟 개 화살표 전부와, 그 화살표를 실제로 움직이는 것이 무엇인지를 한 표에 고정한다. 이 표에 없는 전이는 존재하지 않으며 요청하면 409 상태 충돌이다.

### 6.1 엔드포인트가 일으키는 전이

| 전이 | 엔드포인트 | 주체 | 조건과 근거 |
|---|---|---|---|
| `PAID → TICKET_SENT` | `POST /api/orders/{orderId}/ticket-sent` | 판매자 | `PAID`에서만. 이행 표시일 뿐 정산을 만들지 않는다 (ESCROW-STATE-001) |
| `PAID → TICKET_SENT` | `POST /api/orders/{orderId}/ticket-received` | 구매자 | `PAID`에서만. 판매자가 표시를 빠뜨린 주문의 수령 기록이며 새 화살표가 아니다. 구매확정이 아니고 정산을 만들지 않는다 (ESCROW-STATE-010) |
| `TICKET_SENT → CONFIRMED` | `POST /api/orders/{orderId}/confirm` | 구매자 | `TICKET_SENT`에서만. `PAID`는 409 `ORDER_NOT_MUTABLE`. `OPEN` 분쟁이 없어야 한다. `settlement REQUESTED`를 같은 트랜잭션에 만든다 (ESCROW-STATE-002) |
| `PAID → REFUND_PENDING` | `POST /api/orders/{orderId}/cancel` | 판매자 | `PAID`에서만. `TICKET_SENT` 이후는 409 (ESCROW-STATE-005) |
| `PAID → DISPUTED`, `TICKET_SENT → DISPUTED` | `POST /api/orders/{orderId}/disputes` | 구매자 | 공연 시작 +24시간 전, 그 주문에 분쟁 이력 없음 (ESCROW-STATE-006) |
| `CONFIRMED → DISPUTED` | `POST /api/orders/{orderId}/disputes` | 구매자 | 공연 시작 +24시간 전, 정산 외부 이체 미실행, 분쟁 이력 없음. **여덟 번째 화살표이며 §6.3이 계약을 확정한다** (ESCROW-STATE-006) |
| `DISPUTED → REFUND_PENDING` | `POST /api/admin/disputes/{disputeId}/resolve` (`resolution = BUYER_WON`) | 관리자 | 환불 승인. `refund REQUESTED` 전액 (ESCROW-STATE-007) |
| `DISPUTED → CONFIRMED` | `POST /api/admin/disputes/{disputeId}/resolve` (`resolution = SELLER_WON`) | 관리자 | 환불 거절. `settlement REQUESTED` 전액 (ESCROW-STATE-007) |

### 6.2 엔드포인트가 없는 전이 (스케줄러·복구 서비스가 소유)

HTTP로 촉발할 수 있는 경로가 없다. 관리자용 강제 실행 엔드포인트도 만들지 않는다.

| 전이 또는 동작 | 소유 주체 | 실행 시점 | 근거 |
|---|---|---|---|
| `PAID → CONFIRMED`, `TICKET_SENT → CONFIRMED` (자동확정) | 자동확정 스케줄러(1분 주기) | `performance_session.starts_at + 24h` 경과. `DISPUTED`는 스캔에서 제외 | ESCROW-STATE-003 |
| 정산 외부 이체의 실행 시점 | 정산·환불 복구 서비스 | 공연 시작 +24시간이 지나지 않은 `settlement REQUESTED` 행은 집어 가지 않는다. 그 시각 이후 첫 동작에서 이체하고, 확정이 그 시각 이후면 지연 없이 이체한다. **주문 상태는 이 이체로 바뀌지 않는다** | ESCROW-STATE-009 |
| `REFUND_PENDING → CANCELLED` (판매자 취소분) | 환불 이체 실행·복구 | 외부 환불 이체가 `SUCCEEDED`로 확정된 트랜잭션. 이체 전에는 종결로 표시하지 않는다 | ESCROW-FLOW-002 |
| `REFUND_PENDING → REFUNDED` (환불 승인분) | 환불 이체 실행·복구 | 위와 같다. 환불 이체에는 공연 시작 +24시간 지연을 적용하지 않는다 | ESCROW-FLOW-002, ESCROW-STATE-009 |

세 내부 트리거의 절차·마커·재시도 규칙은 자동구매 API §6.2가 정본이며(자동 구매확정, 정산 이체 실행·복구, 환불 이체 실행·복구) 여기서 다시 쓰지 않는다. 이 문서가 더하는 것은 정산 이체를 집어 가는 시점 조건 하나다.

### 6.3 여덟 번째 화살표: 분쟁 접수가 `CONFIRMED` 주문도 받는다

`docs/api/trade-api.md`의 분쟁 접수 절은 허용 상태를 `PAID`·`TICKET_SENT` 둘로 적었다. `ESCROW-STATE-006`·`ESCROW-DISPUTE-001`이 그보다 나중에 여덟 번째 화살표를 확정했으므로, **같은 엔드포인트가 조건을 만족하는 `CONFIRMED` 주문도 받는다.** 경로·메서드·요청 스키마는 그대로이고 선행조건과 오류 목록만 아래와 같이 확장된다.

허용 상태와 추가 선행조건

| 주문 상태 | 접수 가능 | 추가 조건 |
|---|---|---|
| `PAID`, `TICKET_SENT` | 가능 | 공연 시작 +24시간 전 |
| `CONFIRMED` | 조건부 가능 | 공연 시작 +24시간 전 **그리고** 그 주문의 `settlement` 외부 이체가 아직 실행되지 않았을 것 |
| `DISPUTED`, `REFUND_PENDING`, `CANCELLED`, `REFUNDED` | 불가 | — |

- 주문당 분쟁은 이력을 통틀어 하나다. `OPEN` 분쟁이 있으면 409 `DISPUTE_ALREADY_OPEN`, `RESOLVED` 분쟁이 있으면 409 `DISPUTE_ALREADY_RESOLVED`다. 심사 결과를 뒤집는 경로를 만들지 않는다(`ESCROW-DISPUTE-004`).
- 정산 이체가 이미 실행된 `CONFIRMED` 주문의 접수는 409 `SETTLEMENT_ALREADY_TRANSFERRED`다. 판매자에게 나간 돈을 되찾을 수단이 없으므로 화살표 자체가 성립하지 않는다. 접수는 주문 행을 잠그고 판단하며 이체 선점도 같은 행을 먼저 잠근다 — 시한 직전에 둘이 겹쳐도 "이체가 나간 주문에 분쟁이 열리는" 조합이 생기지 않는다(ERD §5.5 "이체 발행 선점").
- 공연 시작 +24시간이 지난 뒤의 접수는 상태와 무관하게 409 `AUTO_CONFIRM_PASSED`다. 없는 기능(404)이 아니라 시한이 지난 상태 충돌이다(`ESCROW-DISPUTE-005`).
- `CONFIRMED`에서 접수된 분쟁은 이미 만들어진 `settlement` 행을 삭제하지 않는다. 이체를 실행하지 않고 보류하며, `SELLER_WON`으로 판정되면 그 행이 그대로 이체 시점 규칙을 따른다(`ESCROW-STATE-006`).
- 판매자·제3자의 접수 요청은 403 `FORBIDDEN`이다. 요구사항 §1.2 (c)와 `ESCROW-DISPUTE-001`이 존재를 숨기는 404를 금지한다.

확장된 오류 목록(자동구매 API §4의 목록에 더한다)

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `FORBIDDEN` | 403 | 그 주문의 구매자가 아닌 `USER`의 접수 |
| `DISPUTE_ALREADY_RESOLVED` | 409 | 그 주문에 `RESOLVED` 분쟁이 이미 있음 |
| `SETTLEMENT_ALREADY_TRANSFERRED` | 409 | `CONFIRMED` 주문의 정산 외부 이체가 이미 실행됨 |
| `VIDEO_TOO_MANY` | 422 | 영상 증빙 2개 이상 |
| `VIDEO_TOO_LONG` | 422 | 영상 재생 길이 30초 초과 |

- **요구사항**: ESCROW-STATE-006, ESCROW-STATE-008, ESCROW-STATE-009, ESCROW-DISPUTE-001, ESCROW-DISPUTE-003, ESCROW-DISPUTE-004, ESCROW-DISPUTE-005

---

## 7. 추가 결정

요구사항 문서에 직접 적혀 있지 않으나 위 엔드포인트를 만들기 위해 확정한 것이다.

- **인덱스 `ix_dispute_status (status, created_at)` 추가**: `GET /api/admin/disputes`는 `status = 'OPEN'`을 `created_at` 순으로 전역 스캔한다. ERD §3.16의 기존 인덱스는 `ix_dispute_order (order_id, status)` 하나뿐이라 이 질의를 지탱하지 못한다. 새 컬럼은 만들지 않고 인덱스 하나만 더한다.
- **`dispute_evidence.mime_type`에 `video/mp4` 허용**: ERD §3.17의 설명은 JPEG·PNG만 적혀 있으나 `ESCROW-DISPUTE-003`이 영상을 요구한다. 공유 계약이 정한 대로 새 테이블을 만들지 않고 같은 행에서 `mime_type`으로만 구분한다. 컬럼 타입 변경도 필요 없다.
- **`disputableUntil` 파생 필드**: 값은 `autoConfirmAt`과 같은 시각이다. `CONFIRMED` 주문에서도 분쟁 창이 열려 있다는 사실을 화면이 이름으로 알 수 있게 하기 위한 것이며 컬럼이 아니다.

---

## 8. 요구사항 추적성

### 8.1 이 문서가 정의하는 엔드포인트 → 요구사항

| 엔드포인트 | 액터 | 구현 요구사항 |
|---|---|---|
| `GET /api/orders` | USER(구매자) | ESCROW-FLOW-001, ESCROW-FLOW-002, ESCROW-STATE-004, ESCROW-STATE-006 |
| `GET /api/seller/orders` | USER(판매자) | ESCROW-STATE-001, ESCROW-STATE-005, ESCROW-STATE-009, ESCROW-AMT-003, ESCROW-AMT-004, ESCROW-FLOW-001 |
| `GET /api/disputes` | USER(구매자) | ESCROW-DISPUTE-002, ESCROW-DISPUTE-008, ESCROW-STATE-007 |
| `GET /api/disputes/{disputeId}` | USER(당사자)·ADMIN | ESCROW-DISPUTE-002, ESCROW-DISPUTE-003, ESCROW-DISPUTE-004, ESCROW-DISPUTE-006 |
| `GET /api/disputes/{disputeId}/evidence/{evidenceId}` | USER(당사자)·ADMIN | ESCROW-DISPUTE-003, ESCROW-DISPUTE-004 |
| `GET /api/admin/disputes` | ADMIN | ESCROW-DISPUTE-004, ESCROW-DISPUTE-006 |
| `GET /api/admin/disputes/{disputeId}/chat` | ADMIN | ESCROW-DISPUTE-004, ESCROW-DISPUTE-007 |
| `GET /api/admin/disputes/{disputeId}/chat-images/{imageId}` | ADMIN | ESCROW-DISPUTE-004, ESCROW-DISPUTE-007 |

### 8.2 요구사항 36개 → 구현 위치 (전수)

| ID | 구현 위치 |
|---|---|
| ESCROW-BUY-001 | `POST /api/listings/{listingId}/purchase` (자동구매 API §4) |
| ESCROW-BUY-002 | `POST /api/price-offers/{priceOfferId}/purchase` (자동구매 API §4) |
| ESCROW-BUY-003 | 두 구매 엔드포인트의 매물 행 잠금 규칙 (자동구매 API §4.1) |
| ESCROW-BUY-004 | 두 구매 엔드포인트의 성공 트랜잭션 (자동구매 API §4) |
| ESCROW-BUY-005 | 두 구매 엔드포인트의 `202 Accepted` 경로와 `GET /api/admin/payments/review-required` (자동구매 API §4.3·§5) |
| ESCROW-STATE-001 | `POST /api/orders/{orderId}/ticket-sent`; 본 문서 §3 `GET /api/seller/orders`, §6.1 |
| ESCROW-STATE-002 | `POST /api/orders/{orderId}/confirm`; 본 문서 §6.1 |
| ESCROW-STATE-003 | 내부 트리거 자동 구매확정 (자동구매 API §6.2); 본 문서 §6.2 |
| ESCROW-STATE-004 | 구매자 취소 경로 부재. 본 문서 §3의 `allowedActions`와 §6.1에 그 경로가 없다 |
| ESCROW-STATE-005 | `POST /api/orders/{orderId}/cancel`; 본 문서 §6.1 |
| ESCROW-STATE-006 | 본 문서 §6.3 (`CONFIRMED → DISPUTED` 선행조건); `POST /api/orders/{orderId}/disputes` |
| ESCROW-STATE-007 | `POST /api/admin/disputes/{disputeId}/resolve` (자동구매 API §5); 본 문서 §6.1 |
| ESCROW-STATE-008 | 본 문서 §6 전체 (여덟 화살표와 그 밖의 전이 거부) |
| ESCROW-STATE-009 | 본 문서 §6.2 정산 이체 시점 행; §3 `settlementState` 설명 |
| ESCROW-STATE-010 | `POST /api/orders/{orderId}/ticket-received` (자동구매 API §4); 본 문서 §3 `GET /api/orders`의 `MARK_TICKET_RECEIVED`, §6.1 |
| ESCROW-DISPUTE-001 | `POST /api/orders/{orderId}/disputes`; 본 문서 §6.3 (허용 상태·403·중복 접수) |
| ESCROW-DISPUTE-002 | `POST /api/orders/{orderId}/disputes`의 `payload` 스키마; 본 문서 §5 |
| ESCROW-DISPUTE-003 | 본 문서 §5 (검증표), §4 `GET /api/disputes/{disputeId}/evidence/{evidenceId}` |
| ESCROW-DISPUTE-004 | `POST /api/admin/disputes/{disputeId}/resolve`; 본 문서 §4 (심사 자료 조회 세 경로) |
| ESCROW-DISPUTE-005 | 본 문서 §6.3 (기한 초과 409, 재접수 409). 부분환불 금액 필드와 상담 경로가 어떤 스키마에도 없다 |
| ESCROW-DISPUTE-006 | 본 문서 §4 `GET /api/admin/disputes` (기한 없는 상시 큐, 자동 판정 없음) |
| ESCROW-DISPUTE-007 | 본 문서 §4 관리자 분쟁 채팅·이미지 조회, `POST /api/admin/disputes/{disputeId}/resolve`의 관리자 전용 판정 메모 |
| ESCROW-DISPUTE-008 | 본 문서 §4 `GET /api/disputes` |
| ESCROW-AMT-001 | 두 구매 엔드포인트의 금액 스냅샷 (자동구매 API §4); 본 문서 §3 목록 금액 필드 |
| ESCROW-AMT-002 | `shippingFee` 필드. `SHIPPING`만 3000이고 나머지는 0 (자동구매 API §1.2) |
| ESCROW-AMT-003 | 수수료 필드가 어떤 응답에도 없다. 본 문서 §3 `GET /api/seller/orders` 설명 |
| ESCROW-AMT-004 | `totalAmount`가 곧 정산액이자 환불액 (자동구매 API §4·§5); 본 문서 §3 |
| ESCROW-FLOW-001 | 본 문서 §3 두 목록이 세 구매 경로를 한 표현으로 다루고 `agentId`만 다르다 |
| ESCROW-FLOW-002 | 본 문서 §6.2 (`REFUND_PENDING` 종결 전이는 이체 성공이 소유); §3 `refundState` |
| ESCROW-FLOW-003 | 본 문서 §6.2에 인수 자동 판정 트리거가 없다. 종결 장치는 사람의 확정과 시간 기반 자동확정뿐이다 |

---

## 9. 내부 트리거

이 문서는 새 내부 트리거를 만들지 않는다. 주문 영역의 내부 트리거는 자동구매 API §6.2가 정본이며, 그중 주문 상태를 움직이는 것은 §6.2 표의 다섯 항목이다.
