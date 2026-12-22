# 매물 API 명세

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` (§2.1, §4, §6, §7.1, §9.2, §10)
> 요구사항: `docs/requirements/listing-requirements.md` (동결된 40개 `LIST-*` ID)
> ERD: `docs/erd/getit-erd.md` §3.6 `listing`, §3.7 `listing_dutch`, §5.1 `listing.status`
> 공통 규약: `docs/api/trade-api.md` §1 (인증·페이지네이션·`version`·오류 형태)
> 작성일: 2026-08-27 · 상태: 확정. 이 문서의 메서드·경로·필드명·오류코드는 매물 영역의 유일한 정본이다.

## 목차

- [1. 범위와 경계](#1-범위와-경계)
- [2. 정가·가격·더치 계산 공통 규칙](#2-정가가격더치-계산-공통-규칙)
- [3. 매물 엔드포인트](#3-매물-엔드포인트)
  - [POST /api/listings](#post-apilistings)
  - [GET /api/listings/{listingId}](#get-apilistingslistingid)
  - [PATCH /api/listings/{listingId}](#patch-apilistingslistingid)
  - [POST /api/listings/{listingId}/hide](#post-apilistingslistingidhide)
  - [DELETE /api/listings/{listingId}](#delete-apilistingslistingid)
  - [GET /api/listings/mine](#get-apilistingsmine)
  - [POST /api/listings/{listingId}/reactivate](#post-apilistingslistingidreactivate)
  - [POST /api/listings/ocr-autofill](#post-apilistingsocr-autofill)
  - [GET /api/home/dutch-listings](#get-apihomedutch-listings)
  - [GET /api/home/recent-listings](#get-apihomerecent-listings)
- [4. 내부 트리거 (엔드포인트 없음)](#4-내부-트리거-엔드포인트-없음)
- [5. 추가 결정](#5-추가-결정)
- [6. 요구사항 추적성](#6-요구사항-추적성)

## 1. 범위와 경계

### 1.1 이 문서가 정의하는 것

판매자가 매물을 등록·수정·숨기기(소프트 삭제)·영구 삭제하는 경로, 누구나 볼 수 있는 매물 상세와 홈 DUTCH 목록·홈 최신 매물 목록 조회, 판매자 본인의 매물 목록, 제재로 정지되거나 숨긴 매물의 재활성화, 등록 전 티켓 이미지로 폼을 미리 채우는 OCR 자동 채움, 그리고 매물 측 스케줄러 두 개다. 엔드포인트는 정확히 10개다.

### 1.2 다른 문서가 정본인 것

| 주제 | 정본 |
|---|---|
| `POST /api/listings/{listingId}/purchase` (수동 구매) | `docs/api/trade-api.md` §4 |
| `POST /api/price-offers/{priceOfferId}/purchase`, 주문·결제·환불 | `docs/api/trade-api.md` §4 |
| 매물 검색·필터·정렬·옵션 집계 | `search-api.md` (`SRCH-*`) |
| 공연 적재·회차 확보·좌석등급 정가 파싱 | `performance-catalog-api.md` (`PERF-*`) |
| 가격제안 제출·수락·10분 예약과 `listing.status = RESERVED` | `offer-chat-api.md` (`OFFER-*`) |
| 매칭 알고리즘·후보 선별·우선순위 | `trade-api.md` §4 (`AP-MATCH-*`) |
| 판매자 제재 판정·기간·`AVAILABLE → SUSPENDED_BY_POLICY` | `trade-api.md` (`AP-ORDER-006`) |
| 배송비 상수(`SHIPPING` 3000, 그 외 0) | `escrow-order-requirements.md` (`ESCROW-AMT-002`) |

### 1.3 공통 규약 요약

- 인증은 `Authorization: Bearer <access-token>`이다. `GET /api/listings/{listingId}`, `GET /api/home/dutch-listings`, `GET /api/home/recent-listings`는 공개 읽기이며 토큰 없이 호출할 수 있다.
- 소유 조건을 만족하지 않는 변경 요청은 `403 FORBIDDEN`이다. 매물은 검색·상세가 공개된 리소스여서 존재를 숨길 이유가 없으므로 404로 위장하지 않는다(`escrow-order-requirements.md` §1.2).
- 변경 엔드포인트는 정수 `version`을 요구하고 불일치 시 `409 VERSION_CONFLICT`다. 새 행은 `version = 0`이다.
- 이 문서의 엔드포인트는 외부 금융망을 호출하지 않으므로 `Idempotency-Key`를 요구하지 않는다. **예외는 `POST /api/listings` 하나다** — 새 행을 만드는 명령이라 응답을 못 받은 재시도가 매물을 두 건 만들기 때문이다(`LIST-REG-009`). 규약은 `trade-api.md` §1.5 그대로다.
- 시각은 ISO-8601 `+09:00`, 금액은 정수 KRW, JSON은 `camelCase`이며 ERD 컬럼(`snake_case`)과 1:1 대응한다.
- 오류 응답 형태는 `{ "code": ..., "message": ..., "fieldErrors": [] }`다.

### 1.4 공통 오류코드

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `UNKNOWN_FIELD` | 스키마에 없는 필드. 배송비 필드가 여기 해당한다(`LIST-DELIV-002`) |
| 401 | `UNAUTHENTICATED` | 토큰 없음·무효 |
| 403 | `FORBIDDEN` | 타인 매물에 대한 변경 |
| 404 | `LISTING_NOT_FOUND` | 매물 부재 |
| 409 | `VERSION_CONFLICT` | `version` 불일치 |
| 422 | `VALIDATION_FAILED` | 위 표에 이름이 없는 값 검증 실패 |

---

## 2. 정가·가격·더치 계산 공통 규칙

### 2.1 `face_value`의 두 출처 (`LIST-PRICE-001`, `LIST-PRICE-004`)

`performance`의 `pcseguidance` 파싱 결과 불리언(`PERF-PRICE-003`)이 분기점이다.

| 파싱 결과 | 요청의 `faceValue` | 저장되는 `listing.face_value` |
|---|---|---|
| 성공 | 실려 있어도 **무시**한다. 400도 422도 아니다 | 서버가 좌석등급 정가로 채운다(`PERF-PRICE-004`) |
| 실패 | **필수**. 없으면 422 `FACE_VALUE_REQUIRED` | 판매자 입력값(`PERF-PRICE-005`) |

`faceValue`는 스키마에 있는 필드이므로 파싱 성공 공연에 실어 보내도 400이 아니다. 어느 경로든 저장된 `listing.face_value`는 non-null이며 등록 시점 스냅샷이라 카탈로그의 등급 정가가 나중에 갱신돼도 변하지 않는다. 수정 요청에도 같은 분기가 그대로 적용된다.

### 2.2 가격 눈금과 상한

| 규칙 | 대상 | 위반 시 |
|---|---|---|
| 1,000의 배수이고 1,000 이상 (`LIST-PRICE-006`) | `price`, `dutch.startPrice`, `dutch.floorPrice` | 422 `PRICE_UNIT_INVALID` |
| `price <= faceValue` (`LIST-PRICE-002`) | `NORMAL` | 422 `PRICE_EXCEEDS_FACE_VALUE` |
| `dutch.startPrice <= faceValue` (`LIST-PRICE-003`) | `DUTCH` | 422 `PRICE_EXCEEDS_FACE_VALUE` |
| `0 < floorPrice <= startPrice`, `stepAmount >= 1`, `stepIntervalSec >= 1` (`LIST-REG-006`) | `DUTCH` | 422 `DUTCH_PARAMS_INVALID` |
| `1 <= quantity <= 20`, `-10 <= floor <= 99`, 좌석·입장번호 각각 `>= 1`, `faceValue <= 100,000,000` (`LIST-REG-008`) | 공통 | 422 `VALIDATION_FAILED` (`fieldErrors[].field`에 해당 필드) |

하락폭(`stepAmount`)에는 1,000원 눈금을 걸지 않는다. 최저가가 1,000원 눈금·1,000원 하한을 지키면 계산 현재가가 그 아래로 내려가지 않으므로 모든 시점의 단가가 1,000원 이상임이 이미 보장된다. 최저가와 계산 현재가는 `face_value`와 비교하지 않는다 — 시작가만 막으면 이후 모든 시점의 가격이 정가 이하임이 수식으로 나온다.

### 2.3 더치 현재가와 할인율 (`LIST-DUTCH-001`, `LIST-DUTCH-002`, `LIST-PRICE-005`)

```
currentUnitPrice = max(floor_price,
                       start_price - step_amount × ⌊(now - started_at) / step_interval_sec⌋)
discountRate     = ⌊(face_value - currentUnitPrice) × 100 / face_value⌋
```

- 두 값 모두 **응답 조립 시점에 계산하는 파생값이며 저장 컬럼이 아니다.** 매물 조회는 `listing`·`listing_dutch`에 어떤 UPDATE도 발생시키지 않고, 더치 가격 변동 이력 테이블도 존재하지 않는다. 시작가·하락폭·간격·시작시각 네 값이 곧 이력이다.
- `NORMAL` 매물의 `currentUnitPrice`는 `listing.price`다.
- `discountRate`는 정수 퍼센트로 **버림**한다. 132,000 → 105,000의 실제 비율은 20.45%지만 20으로 표기한다. 반올림하면 표시 할인율이 실제 할인율을 넘어 구매자가 받는 혜택을 과장하게 된다.
- 낮은가격순 정렬은 이 수식을 SQL 표현식으로 평가해 `NORMAL`의 `price`와 함께 정렬한다(`LIST-DUTCH-003`). 정렬 기준 시각은 쿼리 실행 시각이며, 검색 응답 형식과 필터 조합은 `search-api.md`가 정본이다.

### 2.4 매물 표현 (`listing` 공통 JSON)

```json
{
  "listingId": 5120,
  "sellerId": 880,
  "performanceId": 101,
  "sessionId": 4410,
  "sessionStartsAt": "2026-09-12T19:30:00+09:00",
  "type": "NORMAL",
  "quantity": 2,
  "seatType": "RESERVED",
  "seatGrade": "VIP",
  "floor": 1,
  "zone": "A",
  "rowNo": "12",
  "seatNumbers": [5, 7],
  "entryNo": null,
  "sellerAttestedAdjacent": true,
  "delivery": ["PIN", "SHIPPING"],
  "price": 105000,
  "faceValue": 132000,
  "currentUnitPrice": 105000,
  "discountRate": 20,
  "negotiable": true,
  "dutch": null,
  "description": "본인 사정으로 양도합니다.",
  "status": "AVAILABLE",
  "version": 0,
  "createdAt": "2026-08-27T14:02:11+09:00"
}
```

- `reservedBuyerId`·`reservedUntil`은 판매자 본인과 예약 구매자에게만 노출한다(ERD §3.6의 `본인`). 공개 상세 응답에는 넣지 않는다.
- `price`는 `NORMAL`만 값을 가진다. `DUTCH`는 `price: null`이고 `dutch` 객체가 채워진다.
- `updated_at`은 어떤 응답에도 넣지 않는다(ERD §3.6 `비노출`).

---

## 3. 매물 엔드포인트

### POST /api/listings

매물을 등록한다.

- **액터**: `USER`(판매자)
- **소유 조건**: 생성 결과는 인증 사용자 소유(`listing.seller_id = :authUserId`)로 고정한다. 요청에 판매자 식별자를 싣지 않는다.
- **선행조건**: 인증 사용자가 인증 완료 계좌(`linked_account.verified_at IS NOT NULL`)와 활성 결제수단(`payment_method.status = 'ACTIVE'`)을 둘 다 갖고 있어야 하고, 판매 정지 상태가 아니어야 한다(`AP-ORDER-006`). 정지 상태면 409 `SELLER_SUSPENDED`, 계좌가 없으면 409 `LINKED_ACCOUNT_NOT_VERIFIED`, 결제수단이 없으면 409 `PAYMENT_METHOD_NOT_REGISTERED`다. `Idempotency-Key` 검사(`LIST-REG-009`)를 빼면 다른 어떤 검증보다 먼저 확인한다(`LIST-REG-007`, 2026-09-01 개정 — 결제수단 조건은 취소 페널티 신설과 함께 추가). 계좌 규칙은 `account-api.md` §8이, 결제수단 등록은 `trade-api.md` §2가 정본이다. 결제수단은 판매자 취소 시 페널티를 청구할 대상이며, 자동구매용으로 이미 등록한 결제수단이 있으면 그대로 쓴다.
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `CREATE:/api/listings`, `LIST-REG-009`). 같은 키·같은 본문은 원 응답(201과 그 본문)을 재생하고 새 매물을 만들지 않는다. 같은 키·다른 본문은 409 `IDEMPOTENCY_KEY_REUSED`다. 4xx도 저장·재생되므로 거절을 받은 클라이언트는 고친 뒤 새 키로 보낸다(`trade-api.md` §1.5)
- **`version`**: 없음. 새 행은 `version = 0`, `status = AVAILABLE`로 생성한다

요청 스키마 — 공통 필드

| 필드 | 필수 | 설명·생략 시 |
|---|---|---|
| `performanceId` | Y | 없으면 422 `VALIDATION_FAILED`, 존재하지 않으면 404 `PERFORMANCE_NOT_FOUND` |
| `sessionStartsAt` | Y | 회차 날짜·시간. 회차 확보(생성·재사용·유일성)는 `PERF-SESSION-003`이 수행한다 |
| `quantity` | Y | 1 이상 20 이하 정수(`LIST-REG-008`). 부분 판매가 없으므로 매수는 거래 단위 그 자체다 |
| `seatType` | Y | `RESERVED` \| `STANDING` |
| `seatGrade` | Y | 좌석등급 |
| `delivery` | Y | `PIN`·`ONSITE`·`SHIPPING`·`OTHER`의 부분집합, 최소 1개 |
| `type` | Y | `NORMAL` \| `DUTCH` |
| `faceValue` | 조건부 | §2.1의 분기. 파싱 실패 공연에서만 필수 |
| `zone` | N | 생략 시 `NULL`. 대체 문자열을 넣지 않는다. 30자 이하이며 **쉼표 금지**(422 `ZONE_COMMA_NOT_ALLOWED`) — 그 밖의 글자는 제한하지 않는다 |
| `description` | N | 생략 시 `NULL`. 최대 1000자 |
| `sellerAttestedAdjacent` | N | 생략 시 `false` |

좌석유형별 추가 필드

| 필드 | `RESERVED` | `STANDING` |
|---|---|---|
| `floor` | 필수 (정수, -10 이상 99 이하 — `LIST-REG-008`) | **금지**. 실리면 422 `SEAT_FIELDS_NOT_ALLOWED` |
| `rowNo` | 필수 (문자열) | **금지**. 실리면 422 `SEAT_FIELDS_NOT_ALLOWED` |
| `seatNumbers` | 필수. 길이 = `quantity`, 각각 1 이상 정수, 중복 금지 | 금지 |
| `entryNo` | 금지 | 필수. 길이 = `quantity`, 각각 1 이상 정수 |
| `sellerAttestedAdjacent` | `quantity >= 2`일 때만 `true` 가능 | 항상 `false`. `true`면 422 |

매물유형별 가격 필드

| 필드 | `NORMAL` | `DUTCH` |
|---|---|---|
| `price` | 필수 | 금지. 저장하지 않는다 |
| `negotiable` | N (기본 `false`) | 금지. `DUTCH`는 가격제안 대상이 아니다 |
| `dutch.startPrice` / `floorPrice` / `stepAmount` / `stepIntervalSec` / `startedAt` | 금지 | 전부 필수 |

**배송비 필드는 이 스키마에 없다.** 어떤 이름으로 실어도 400 `UNKNOWN_FIELD`다. 조용히 무시하지 않는 이유는 무시하면 판매자가 자기 값이 반영됐다고 믿기 때문이고, 판매자가 배송비를 정할 수 있으면 정가 초과분을 배송비에 숨겨 `LIST-PRICE-002`의 상한 전체가 무의미해지기 때문이다.

요청 예시 A — 지정석 · 일반매물 · 연석 보증 (파싱 성공 공연이라 `faceValue`를 싣지 않는다)

```json
{
  "performanceId": 101,
  "sessionStartsAt": "2026-09-12T19:30:00+09:00",
  "quantity": 2,
  "seatType": "RESERVED",
  "seatGrade": "VIP",
  "floor": 1,
  "zone": "A",
  "rowNo": "12",
  "seatNumbers": [5, 7],
  "sellerAttestedAdjacent": true,
  "delivery": ["PIN", "SHIPPING"],
  "type": "NORMAL",
  "price": 105000,
  "negotiable": true,
  "description": "본인 사정으로 양도합니다."
}
```

요청 예시 B — 스탠딩 · 더치옥션 (파싱 실패 공연이라 `faceValue`가 필수다)

```json
{
  "performanceId": 214,
  "sessionStartsAt": "2026-09-20T18:00:00+09:00",
  "quantity": 3,
  "seatType": "STANDING",
  "seatGrade": "STANDING A",
  "zone": null,
  "entryNo": [11, 12, 13],
  "delivery": ["ONSITE"],
  "type": "DUTCH",
  "faceValue": 132000,
  "dutch": {
    "startPrice": 100000,
    "floorPrice": 60000,
    "stepAmount": 10000,
    "stepIntervalSec": 600,
    "startedAt": "2026-08-27T15:00:00+09:00"
  }
}
```

응답 `201 Created` — §2.4의 표현. 예시 B에 대한 응답(등록 직후, 하락 0회)

```json
{
  "listingId": 5121,
  "sellerId": 880,
  "performanceId": 214,
  "sessionId": 4487,
  "sessionStartsAt": "2026-09-20T18:00:00+09:00",
  "type": "DUTCH",
  "quantity": 3,
  "seatType": "STANDING",
  "seatGrade": "STANDING A",
  "floor": null,
  "zone": null,
  "rowNo": null,
  "seatNumbers": null,
  "entryNo": [11, 12, 13],
  "sellerAttestedAdjacent": false,
  "delivery": ["ONSITE"],
  "price": null,
  "faceValue": 132000,
  "currentUnitPrice": 100000,
  "discountRate": 24,
  "negotiable": false,
  "dutch": {
    "startPrice": 100000,
    "floorPrice": 60000,
    "stepAmount": 10000,
    "stepIntervalSec": 600,
    "startedAt": "2026-08-27T15:00:00+09:00"
  },
  "description": null,
  "status": "AVAILABLE",
  "version": 0,
  "createdAt": "2026-08-27T15:00:00+09:00"
}
```

검증 순서

멱등 판정이 모든 단계보다 먼저다 — `Idempotency-Key`가 없으면 400 `IDEMPOTENCY_KEY_REQUIRED`이고, 같은 키의 재요청은 여기서 재생되거나 409로 거부되어 아래 단계로 가지 않는다(`LIST-REG-009`, `trade-api.md` §1.5).

0. 판매 정지 여부 → 409 `SELLER_SUSPENDED`(`AP-ORDER-006`). 인증 완료 계좌 보유 여부 → 409 `LINKED_ACCOUNT_NOT_VERIFIED`. 활성 결제수단 보유 여부 → 409 `PAYMENT_METHOD_NOT_REGISTERED`. 스키마 검증보다도 먼저 확인한다(`LIST-REG-007`).
1. 스키마 외 필드 → 400 `UNKNOWN_FIELD`. 값 검증보다 앞선다.
2. 공통 필수 필드 → 422 `VALIDATION_FAILED`.
3. 회차: `sessionStartsAt`이 KOPIS 공연기간 밖이면 422 `SESSION_OUT_OF_PERIOD`(`PERF-SESSION-005`), 처리 시점보다 미래가 아니면 422 `SESSION_ALREADY_STARTED`(`PERF-SESSION-007`). 두 경우 모두 회차도 매물도 만들지 않는다.
4. 좌석유형 분기 → 422 `SEAT_FIELDS_NOT_ALLOWED` / `SEAT_NUMBERS_COUNT_MISMATCH` / `ENTRY_NUMBERS_COUNT_MISMATCH` / `SEAT_NUMBER_DUPLICATED`.
5. 연석 보증 → 422 `ADJACENCY_NOT_ALLOWED`.
6. 거래방식 0개 → 422 `DELIVERY_METHOD_REQUIRED`.
7. `face_value` 확정(§2.1) → 422 `FACE_VALUE_REQUIRED`.
8. 가격 눈금·상한·더치 파라미터(§2.2).

연석 보증의 판정 범위: `listing`은 회차·층·구역·열을 각각 단일 컬럼으로 갖기 때문에 "모든 좌석이 같은 회차·층·구역·열"은 스키마 구조상 이미 참이다. 따라서 서버가 실제로 검사하는 것은 `seatNumbers`의 중복 금지 하나이며, **좌석번호의 산술적 연속성은 요구하지 않는다.** 홀짝 번호 체계가 있는 공연장에서 나란히 붙은 좌석이 5·7이 될 수 있어 연속성을 강제하면 실제 연석이 거절된다. 플랫폼은 통로와 블록 경계를 알 수 없으므로 붙어 있음을 판정하지 않고, 판정하는 척하지도 않는다. 보증이 사실과 다르면 구매자가 `FALSE_ADJACENCY` 사유로 분쟁을 제기한다.

부수 효과와 순서

1. 회차를 확보한다(`PERF-SESSION-003`). 기존 회차가 있으면 재사용하고 없으면 생성한다.
2. `listing` 행을 `status = AVAILABLE`, `version = 0`으로 저장한다. `DUTCH`면 같은 트랜잭션에서 `listing_dutch` 행을 공유 기본키로 붙인다.
3. **같은 트랜잭션에서** 이 매물에 대한 매칭을 1회 실행한다(`LIST-STATE-001`). 트리거·후보 순서·동시성은 `AP-MATCH-001`·`AP-MATCH-008`이 정본이다.
4. 매칭이 체결되면 응답의 `status`는 이미 `PAYMENT_PENDING` 또는 `SOLD`일 수 있다. 등록 응답은 그 해소된 상태를 싣는다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `IDEMPOTENCY_KEY_REQUIRED` | `Idempotency-Key` 누락(`LIST-REG-009`). 판매 조건 검사보다 앞선다 |
| 409 | `IDEMPOTENCY_KEY_REUSED` | 같은 키로 다른 본문을 보냄(`LIST-REG-009`) |
| 409 | `IDEMPOTENCY_REQUEST_IN_PROGRESS` | 같은 키의 요청이 아직 처리 중. 잠시 뒤 같은 키로 다시 보낸다 |
| 409 | `SELLER_SUSPENDED` | `seller_status`가 `ACTIVE`가 아님. 본문에 `sellerStatus`·`sellSuspendedUntil`을 더한다(`account-api.md` §1.5) |
| 409 | `LINKED_ACCOUNT_NOT_VERIFIED` | 판매자에게 인증 완료 계좌가 없음 |
| 409 | `PAYMENT_METHOD_NOT_REGISTERED` | 판매자에게 활성 결제수단이 없음 |
| 400 | `UNKNOWN_FIELD` | 배송비 등 스키마에 없는 필드 |
| 404 | `PERFORMANCE_NOT_FOUND` | 공연 부재 |
| 422 | `VALIDATION_FAILED` | 공통 필수 필드 누락, `LIST-REG-008` 범위 위반(`quantity`·`floor`·`seatNumbers`·`entryNo`·`faceValue`) |
| 422 | `SESSION_OUT_OF_PERIOD` | 회차 시각이 공연기간 밖 |
| 422 | `SESSION_ALREADY_STARTED` | 회차 시각이 처리 시점보다 미래가 아님 |
| 422 | `SEAT_FIELDS_NOT_ALLOWED` | `STANDING`에 `floor`·`rowNo`·`seatNumbers`, `RESERVED`에 `entryNo` |
| 422 | `ZONE_COMMA_NOT_ALLOWED` | `zone`에 쉼표. 자동구매 구역 조건의 구분자라, 쉼표가 든 구역은 어떤 구매자도 조건으로 지목할 수 없다(`LIST-REG-004`·`AP-REG-009`). 그 밖의 글자는 막지 않는다 — 표기 체계가 공연장 것이다 |
| 422 | `SEAT_NUMBERS_COUNT_MISMATCH` | `RESERVED`의 `seatNumbers` 길이 ≠ `quantity` |
| 422 | `ENTRY_NUMBERS_COUNT_MISMATCH` | `STANDING`의 `entryNo` 길이 ≠ `quantity` |
| 422 | `SEAT_NUMBER_DUPLICATED` | `seatNumbers`에 중복 |
| 422 | `ADJACENCY_NOT_ALLOWED` | `STANDING`이거나 `quantity < 2`인데 `sellerAttestedAdjacent = true` |
| 422 | `DELIVERY_METHOD_REQUIRED` | `delivery`가 빈 배열 |
| 422 | `FACE_VALUE_REQUIRED` | 파싱 실패 공연인데 `faceValue` 누락 |
| 422 | `PRICE_EXCEEDS_FACE_VALUE` | `price > faceValue` 또는 `dutch.startPrice > faceValue` |
| 422 | `PRICE_UNIT_INVALID` | 1,000 배수·1,000 하한 위반 |
| 422 | `DUTCH_PARAMS_INVALID` | `floorPrice <= 0`, `floorPrice > startPrice`, `stepAmount < 1`, `stepIntervalSec < 1` |

- **요구사항**: LIST-REG-001, LIST-REG-002, LIST-REG-003, LIST-REG-004, LIST-REG-005, LIST-REG-006, LIST-REG-007, LIST-REG-009, LIST-SEAT-001, LIST-SEAT-002, LIST-SEAT-003, LIST-SEAT-004, LIST-PRICE-001, LIST-PRICE-002, LIST-PRICE-003, LIST-PRICE-004, LIST-PRICE-006, LIST-STATE-001, LIST-DELIV-001, LIST-DELIV-002

### GET /api/listings/{listingId}

매물 상세를 조회한다. 공개 읽기다.

- **액터**: 누구나. 토큰이 없어도 호출할 수 있다
- **소유 조건**: 없다. 단 `reservedBuyerId`·`reservedUntil`은 판매자 본인과 그 예약 구매자에게만 실린다
- **읽기 조건**: `listing.deleted_at IS NULL`. 비활성(소프트 삭제)된 매물은 404 `LISTING_NOT_FOUND`다
- **헤더**: `Authorization` 선택
- **`version`**: 없음. 응답에 현재 `version`을 싣고 수정·비활성 요청은 그 값을 되돌려 보낸다

경로 파라미터: `listingId` — `listing.id`

요청 본문 없음.

응답 `200 OK` — 더치 매물, 시작 후 25분 경과(하락 2회)

```json
{
  "listingId": 5121,
  "sellerId": 880,
  "sellerNickname": "티켓요정",
  "sellerReviewScore": 4.6,
  "performanceId": 214,
  "sessionId": 4487,
  "sessionStartsAt": "2026-09-20T18:00:00+09:00",
  "type": "DUTCH",
  "quantity": 3,
  "seatType": "STANDING",
  "seatGrade": "STANDING A",
  "floor": null,
  "zone": null,
  "rowNo": null,
  "seatNumbers": null,
  "entryNo": [11, 12, 13],
  "sellerAttestedAdjacent": false,
  "delivery": ["ONSITE"],
  "price": null,
  "faceValue": 132000,
  "currentUnitPrice": 80000,
  "discountRate": 39,
  "negotiable": false,
  "offerAvailable": false,
  "minOfferedPrice": null,
  "remainingOfferCount": null,
  "dutch": {
    "startPrice": 100000,
    "floorPrice": 60000,
    "stepAmount": 10000,
    "stepIntervalSec": 600,
    "startedAt": "2026-08-27T15:00:00+09:00",
    "nextDropAt": "2026-08-27T15:30:00+09:00",
    "nextUnitPrice": 70000
  },
  "description": null,
  "status": "AVAILABLE",
  "version": 0,
  "createdAt": "2026-08-27T15:00:00+09:00",
  "pricedAt": "2026-08-27T15:25:00+09:00"
}
```

- `currentUnitPrice` 80,000 = `max(60000, 100000 - 10000 × ⌊25 / 10⌋)`이며 `discountRate` 39 = `⌊(132000 - 80000) × 100 / 132000⌋`다. 두 값 모두 계산 결과이고 이 조회로 `listing`·`listing_dutch`에 UPDATE는 0건이다.
- `pricedAt`은 그 계산의 기준 시각이다. 시간의 함수인 가격을 반환하면서 기준 시각을 빼면 클라이언트가 응답을 캐시했을 때 언제 가격인지 알 수 없다.
- `nextDropAt`·`nextUnitPrice`는 같은 네 파라미터에서 나오는 파생값이며 `currentUnitPrice`가 이미 `floorPrice`면 둘 다 `null`이다.
- `NORMAL` 매물은 `dutch: null`, `price = currentUnitPrice`다.
- 상태가 `AVAILABLE`이 아닌 매물도 조회된다. 구매 가능 여부는 `status`로 판단한다.
- 구매는 `POST /api/listings/{listingId}/purchase`이며 `trade-api.md` §4가 정본이다. 이 문서는 그 경로를 정의하지 않는다.
- 가격제안은 `offer-chat-api.md` §4가 정본이다. 이 문서는 그 문서가 노출하는 세 파생값만 여기서 함께 반환한다(2026-09-01 개정 — 결제 전에는 채팅방이 없으므로 이 세 값을 실을 자리가 매물 상세뿐이다).
  - `offerAvailable`은 `type = 'NORMAL' AND negotiable = true AND status = 'AVAILABLE' AND seller_id <> 인증 사용자`일 때만 `true`다(`OFFER-OFFER-003`). 토큰이 없거나 인증 사용자가 그 매물의 판매자가 아닌 구매자면 마지막 조건은 항상 통과한다.
  - `minOfferedPrice`는 `offerAvailable`과 무관하게 계산 가능한 값(`ceil(faceValue × 0.1 / 1000) × 1000`, `OFFER-OFFER-005`)이지만, `offerAvailable = false`면 어차피 쓸 곳이 없으므로 `null`로 낸다.
  - `remainingOfferCount`는 인증 사용자가 있고 `offerAvailable = true`일 때만 `3 - (내 price_offer 행 수)`이고(`OFFER-OFFER-006`), 그 외(비로그인, `offerAvailable = false`, 판매자 본인 조회)에는 `null`이다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 404 | `LISTING_NOT_FOUND` | 매물 부재 |

- **요구사항**: LIST-PRICE-001, LIST-PRICE-005, LIST-DUTCH-001, LIST-DUTCH-002, LIST-SEAT-001, LIST-REG-004, OFFER-OFFER-003, OFFER-OFFER-005, OFFER-OFFER-006

### PATCH /api/listings/{listingId}

매물을 수정한다.

- **액터**: `USER`(그 매물의 판매자)
- **소유 조건**: `listing.id = :listingId AND listing.seller_id = :authUserId`. 아니면 403 `FORBIDDEN`
- **헤더**: `Authorization` 필수
- **상태·`version` 전제조건**: `listing.status = 'AVAILABLE'`이고 `version`이 일치해야 한다. 둘 중 하나라도 어긋나면 409다. **예외**: 요청 본문이 `description`(과 `version`) 외의 필드를 하나도 담지 않으면 `status`는 검사하지 않는다 — `version` 일치만 여전히 요구한다(`LIST-STATE-002`).

수정 가능 필드는 등록 스키마의 부분집합이다. 실린 필드만 바꾸고 실리지 않은 필드는 그대로 둔다.

| 필드 | 수정 | 비고 |
|---|---|---|
| `price`, `negotiable` | 가능 (`NORMAL`만) | `LIST-PRICE-002`·`LIST-PRICE-006` 재검사. `AVAILABLE`에서만 |
| `quantity`, `seatGrade`, `floor`, `zone`, `rowNo`, `seatNumbers`, `entryNo`, `sellerAttestedAdjacent` | 가능 | 좌석유형 분기 규칙을 등록과 동일하게 재검사. `AVAILABLE`에서만 |
| `delivery` | 가능 | 최소 1개 규칙 유지. `AVAILABLE`에서만 |
| `description` | 가능 | **상태 무관하게 허용**. 이 필드(와 `version`) 외의 필드가 요청에 하나도 없을 때만 예외가 적용된다 — `description`을 다른 필드와 같이 보내면 그 요청 전체가 통상 규칙(`AVAILABLE`만)으로 판정된다 |
| `faceValue` | 조건부 | 파싱 성공 공연에서는 값이 반영되지 않는다(§2.1). 파싱 실패 공연에서만 반영되며 반영 후 가격 상한을 재검사한다 |
| `type` | **일방향 가능**: `NORMAL → DUTCH`만 | 요청에 `dutch.*` 전체(등록과 같은 필수·검증)를 함께 실어야 한다. 전환 성공 시 `price`는 `NULL`, `negotiable`은 `false`로 강제 전환된다. `DUTCH → NORMAL`은 422 `FIELD_NOT_EDITABLE`(역방향 전환 없음) |
| `seatType` | 가능 (`RESERVED ↔ STANDING`) | 전환 시 새 좌석유형이 요구하는 필드 세트 전체를 등록과 동일한 규칙으로 다시 실어야 한다(예: `STANDING`으로 전환하려면 `entryNo`를 새로 실어야 하고 `floor`·`rowNo`·`seatNumbers`는 실으면 422). 옛 유형의 필드는 자동으로 비워진다 |
| `performanceId`, `sessionStartsAt` | 불가 | 회차가 바뀌면 다른 매물이다. 삭제 후 재등록한다 |
| `dutch.*`(이미 `DUTCH`인 매물의 기존 조건) | 불가 | `LIST-DUTCH-007`. `NORMAL → DUTCH` 전환 시 신규 입력하는 것과는 다른 경우다 |
| 배송비 | 스키마에 없음 | 400 `UNKNOWN_FIELD` |

더치 파라미터(기존 `DUTCH` 매물의 것)의 수정 불가는 `now >= listing_dutch.started_at`인 매물에서 409 `DUTCH_AUCTION_STARTED`로 나타난다. 진행 중인 옥션의 계수를 바꾸면 이미 표시된 가격 곡선이 소급해 달라지고 "수식이 곧 이력"이라는 전제가 깨진다. 조건을 바꾸려면 매물을 비활성하고 다시 등록한다. `NORMAL → DUTCH` 전환은 새 `listing_dutch` 행을 만드는 것이므로 이 게이트와 무관하다 — 전환하는 그 요청 자체가 최초 시작이다.

요청

```json
{
  "version": 0,
  "price": 98000,
  "negotiable": false,
  "delivery": ["PIN"]
}
```

응답 `200 OK` — §2.4의 표현, `version`이 1 증가한 값

```json
{
  "listingId": 5120,
  "type": "NORMAL",
  "price": 98000,
  "faceValue": 132000,
  "currentUnitPrice": 98000,
  "discountRate": 25,
  "negotiable": false,
  "delivery": ["PIN"],
  "status": "AVAILABLE",
  "version": 1
}
```

부수 효과와 순서

1. 요청 본문이 `description`(과 `version`) 외의 필드를 하나도 담지 않으면 2~4단계를 건너뛰고 5단계(`description`만 갱신, `version` 1 증가, 매칭 없음)로 간다. 그 외의 경우 매물 행을 잠그고 `status = 'AVAILABLE'`과 `version` 일치를 확인한다.
2. 변경을 기록하고 `version`을 1 증가시킨다.
3. **같은 트랜잭션에서 매칭을 다시 실행한다**(`LIST-STATE-002`). 공개가격 인하는 선등록 에이전트를 즉시 깨우므로, 특정 구매자와 합의한 값으로 내리는 협상은 수정이 아니라 `price_offer`로 처리한다(`offer-chat-api.md`가 정본).
4. 매칭이 체결되면 응답의 `status`가 `PAYMENT_PENDING` 또는 `SOLD`일 수 있다.
   - 매칭 전에, 수정된 매물로 받을 수 없게 된 `PENDING` 가격제안(공개 단가 이상·제안 허용 끔·`DUTCH` 전환·최소 제안 단가 미달)을 같은 트랜잭션에서 거절한다(`OFFER-OFFER-015`, `offer-chat-api.md` §6.2가 정본). `description` 단독 수정(5단계)은 조건을 바꾸지 않으므로 하지 않는다.
5. `description` 단독 수정은 상태 검사도 매칭 재실행도 없이 `listing.description`을 갱신하고 `version`을 1 증가시킨다. 다른 필드 수정과 같은 낙관적 잠금 규칙이며, 건너뛰는 것은 상태 검사와 매칭 재실행뿐이다.
6. **`type`을 `NORMAL → DUTCH`로 바꾸는 요청**은 등록과 같은 검증(§2.2, `LIST-REG-006`)을 거쳐 새 `listing_dutch` 행을 커밋하고, 같은 트랜잭션에서 `listing.price = NULL`·`listing.negotiable = false`로 함께 갱신한다. `DUTCH → NORMAL` 요청은 검증 이전에 422 `FIELD_NOT_EDITABLE`로 거절한다.
7. **`seatType`을 바꾸는 요청**은 새 좌석유형이 요구하는 필드(§1의 좌석유형별 필드 표와 동일 규칙)를 검증한 뒤, 옛 유형 전용 필드(예: `STANDING`으로 갈 때의 `floor`·`rowNo`·`seatNumbers`)를 `NULL`로 비우고 새 필드를 기록한다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `UNKNOWN_FIELD` | 배송비 등 스키마에 없는 필드 |
| 403 | `FORBIDDEN` | 타인 매물 |
| 404 | `LISTING_NOT_FOUND` | 매물 부재 |
| 409 | `LISTING_NOT_AVAILABLE` | `RESERVED`·`PAYMENT_PENDING`·`SOLD`·`SUSPENDED_BY_POLICY`에서 `description` 외의 필드를 수정 시도 |
| 409 | `VERSION_CONFLICT` | `version` 불일치 |
| 409 | `DUTCH_AUCTION_STARTED` | 이미 시작된 더치 매물의 기존 `dutch.*` 수정 시도(`NORMAL → DUTCH` 전환에는 적용되지 않는다) |
| 422 | `FIELD_NOT_EDITABLE` | `performanceId`·`sessionStartsAt` 수정 시도, 또는 `type`을 `DUTCH → NORMAL`로 되돌리는 시도 |
| 422 | `PRICE_EXCEEDS_FACE_VALUE` / `PRICE_UNIT_INVALID` / `DUTCH_PARAMS_INVALID` / `SEAT_FIELDS_NOT_ALLOWED` / `SEAT_NUMBERS_COUNT_MISMATCH` / `ENTRY_NUMBERS_COUNT_MISMATCH` / `SEAT_NUMBER_DUPLICATED` / `ADJACENCY_NOT_ALLOWED` / `DELIVERY_METHOD_REQUIRED` / `VALIDATION_FAILED` | 등록과 같은 조건. `SEAT_*` 계열은 `seatType` 전환에도 적용된다 |

- **요구사항**: LIST-STATE-002, LIST-PRICE-001, LIST-PRICE-002, LIST-PRICE-003, LIST-PRICE-004, LIST-PRICE-006, LIST-REG-006, LIST-DUTCH-007, LIST-SEAT-001, LIST-SEAT-002, LIST-SEAT-003, LIST-SEAT-004, LIST-DELIV-001, LIST-DELIV-002

### POST /api/listings/{listingId}/hide

매물을 숨긴다. 사용자 화면에는 "삭제하기"로 노출되지만 복구 가능한 처리이며, 되돌릴 수 없는 영구 삭제는 별도 엔드포인트(`DELETE /api/listings/{listingId}`)다.

- **액터**: `USER`(그 매물의 판매자)
- **소유 조건**: `listing.id = :listingId AND listing.seller_id = :authUserId`. 아니면 403 `FORBIDDEN`
- **헤더**: `Authorization` 필수
- **상태·`version` 전제조건**: `listing.status = 'AVAILABLE'`이고 `version`이 일치해야 한다

요청

```json
{ "version": 1 }
```

응답 `200 OK`

```json
{
  "listingId": 5120,
  "status": "AVAILABLE",
  "deletedAt": "2026-08-27T16:10:00+09:00",
  "version": 2
}
```

숨김의 의미와 그 처리 방식

- `listing` 행은 지우지 않고 **소프트 삭제 컬럼 `listing.deleted_at`에 현재 시각을 쓴다**(ERD §3.6). `listing.status`는 마지막 값 그대로 두고 건드리지 않는다. 새 `listing.status` 값도 만들지 않는다(§5의 추가 결정).
- `SUSPENDED_BY_POLICY`를 쓰지 않는 이유는 그 값의 뜻이 "정책 위반으로 정지됨"이기 때문이다. 판매자가 스스로 내린 매물이나 회차가 지나 자동으로 내려간 매물을 그 값으로 적으면 제재당한 매물로 표시된다.
- 읽기 경로는 전부 `deleted_at IS NULL`을 추가로 확인한다 — 매칭 후보 선별(`AP-MATCH-004`), 수동 구매(`ESCROW-BUY-001`), 검색 결과와 옵션 집계(`SRCH-FLT-006`), 매물 상세(`GET /api/listings/{listingId}`)다. 상세 조회는 `deleted_at`이 non-null이면 404 `LISTING_NOT_FOUND`다. `GET /api/listings/mine`만 예외로 계속 보여 주며 `deletedAt`을 함께 싣는다.
- 행을 남기는 이유는 그 매물의 `price_offer`·`chat_room`·`chat_message`가 `listing_id`를 참조하고 있고, ERD §4의 외래키 기본 동작이 `RESTRICT`이기 때문이다. 이력이 있는 매물은 애초에 물리 삭제가 불가능하다(그런 매물에 대해선 이 엔드포인트가 유일한 선택지다).
- `AVAILABLE`이 아닌 상태에서의 요청은 409다. 진행 중인 주문의 근거 데이터를 판매자가 지울 수 없어야 한다. 이미 `deleted_at`이 채워진 매물에 대한 재요청도 409 `LISTING_NOT_AVAILABLE`이다.
- 숨긴 매물은 `GET /api/listings/mine`에 계속 보이며 `POST /api/listings/{listingId}/reactivate`로 판매자가 되살릴 수 있다(그 경로가 `deleted_at`을 NULL로 되돌린다).

부수 효과: 매칭을 실행하지 않는다. 알림도 외부 호출도 없다. `PENDING` 가격제안의 처리는 `offer-chat-api.md`가 정본이다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `UNKNOWN_FIELD` | 스키마에 없는 필드 |
| 403 | `FORBIDDEN` | 타인 매물 |
| 404 | `LISTING_NOT_FOUND` | 매물 부재 |
| 409 | `LISTING_NOT_AVAILABLE` | `AVAILABLE`이 아님 |
| 409 | `VERSION_CONFLICT` | `version` 불일치 |
| 422 | `VALIDATION_FAILED` | `version` 누락 |

- **요구사항**: LIST-STATE-003

### DELETE /api/listings/{listingId}

매물을 **영구 삭제**한다. 사용자에게는 되돌릴 수 없는 삭제로 보이지만, 내부적으로는 여전히 물리 삭제가 아니라 소프트 삭제다 — 이 시스템은 어떤 비즈니스 데이터도 물리적으로 지우지 않는다는 원칙을 여기서도 지킨다(§5의 추가 결정).

- **액터**: `USER`(그 매물의 판매자)
- **소유 조건**: `listing.id = :listingId AND listing.seller_id = :authUserId`. 아니면 403 `FORBIDDEN`
- **헤더**: `Authorization` 필수
- **상태·`version` 전제조건**: `listing.status = 'AVAILABLE'`이고 `version`이 일치해야 한다

쿼리 파라미터

| 이름 | 필수 | 설명 |
|---|---|---|
| `version` | Y | 정수. 불일치 시 409 `VERSION_CONFLICT` |

요청 예: `DELETE /api/listings/5120?version=0`

응답 `204 No Content`

부수 효과와 순서

1. 매물 행을 잠그고 `status = 'AVAILABLE'`과 `version` 일치를 확인한다.
2. 같은 트랜잭션에서 `listing.deleted_at`과 `listing.permanently_deleted_at`을 모두 현재 시각으로 쓰고 `version`을 1 증가시킨다. `listing_dutch`를 포함해 어떤 행도 물리적으로 삭제하지 않는다.
3. `price_offer`·`chat_room`·`order` 등 이 매물을 참조하는 행은 이력 유무와 무관하게 그대로 남는다 — 물리 삭제가 아니므로 `RESTRICT` 제약도, 이력 보존 문제도 애초에 발생하지 않는다.

**클라이언트 관점에서는 진짜 삭제와 동일하게 동작한다**: 이후 `GET /api/listings/{listingId}`는 404, `GET /api/listings/mine`에도 나타나지 않으며(§6.1), `POST /api/listings/{listingId}/reactivate`는 영원히 409다. 서버 내부적으로만 행이 남아있을 뿐이다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `VALIDATION_FAILED` | `version` 쿼리 파라미터 누락 |
| 403 | `FORBIDDEN` | 타인 매물 |
| 404 | `LISTING_NOT_FOUND` | 매물 부재 |
| 409 | `LISTING_NOT_AVAILABLE` | `AVAILABLE`이 아님 |
| 409 | `VERSION_CONFLICT` | `version` 불일치 |

- **요구사항**: LIST-STATE-009

### GET /api/listings/mine

판매자 본인의 매물 목록을 조회한다.

- **액터**: `USER`(판매자)
- **소유 조건**: `listing.seller_id = :authUserId`. 다른 사용자의 매물은 어떤 파라미터로도 조회되지 않는다
- **헤더**: `Authorization` 필수
- **`version`**: 없음(읽기)

쿼리 파라미터

| 이름 | 필수 | 기본값 | 설명 |
|---|---|---|---|
| `status` | N | 전체 | `AVAILABLE`·`RESERVED`·`PAYMENT_PENDING`·`SUSPENDED_BY_POLICY`·`SOLD`. **여러 개를 넘길 수 있다** — 쉼표로 잇거나(`status=AVAILABLE,RESERVED`) 파라미터를 반복한다. 주문 목록(`trade-api.md`의 `GET /api/orders`)이 상태에 쓰는 방식과 같다. 하나라도 어휘 밖이면 422 `VALIDATION_FAILED` |
| `deleted` | N | 전체 | `true`면 숨긴(`deleted_at` non-null) 매물만, `false`면 활성 매물만 |
| `cursor` | N | 없음 | 커서 |
| `limit` | N | 20 | 최대 100 |

정렬은 `created_at DESC, id DESC` 고정이다. 낮은가격순 같은 가격 정렬은 `search-api.md`가 정본이며 여기서 제공하지 않는다.

**이 목록은 `permanently_deleted_at IS NULL`을 항상 함께 확인한다.** `deleted` 파라미터 값과 무관하게, 영구 삭제된 매물은 어떤 조합으로도 이 목록에 나타나지 않는다 — 판매자 본인에게도 "완전히 사라진 것"으로 보여야 `DELETE /api/listings/{listingId}`의 사용자 체감과 맞는다.

응답 `200 OK`

```json
{
  "items": [
    {
      "listingId": 5121,
      "performanceId": 214,
      "performanceTitle": "여름밤 콘서트",
      "posterUrl": "https://www.kopis.or.kr/upload/pfmPoster/PF_214.jpg",
      "sessionStartsAt": "2026-09-20T18:00:00+09:00",
      "type": "DUTCH",
      "quantity": 3,
      "seatType": "STANDING",
      "seatGrade": "STANDING A",
      "faceValue": 132000,
      "currentUnitPrice": 80000,
      "discountRate": 39,
      "delivery": ["ONSITE"],
      "status": "AVAILABLE",
      "deletedAt": null,
      "reservedBuyerId": null,
      "reservedUntil": null,
      "version": 0,
      "createdAt": "2026-08-27T15:00:00+09:00",
      "dutch": {
        "startPrice": 100000,
        "floorPrice": 60000,
        "stepAmount": 10000,
        "stepIntervalSec": 600,
        "startedAt": "2026-08-27T15:00:00+09:00",
        "nextDropAt": "2026-08-27T15:30:00+09:00",
        "nextUnitPrice": 70000
      }
    },
    {
      "listingId": 5120,
      "performanceId": 101,
      "performanceTitle": "가을 뮤지컬",
      "posterUrl": null,
      "sessionStartsAt": "2026-09-12T19:30:00+09:00",
      "type": "NORMAL",
      "quantity": 2,
      "seatType": "RESERVED",
      "seatGrade": "VIP",
      "faceValue": 132000,
      "currentUnitPrice": 98000,
      "discountRate": 25,
      "delivery": ["PIN"],
      "status": "AVAILABLE",
      "deletedAt": "2026-08-27T16:10:00+09:00",
      "reservedBuyerId": null,
      "reservedUntil": null,
      "version": 2,
      "createdAt": "2026-08-27T14:02:11+09:00"
    }
  ],
  "nextCursor": null,
  "pricedAt": "2026-08-27T15:25:00+09:00"
}
```

- 더치 매물의 `currentUnitPrice`·`discountRate`는 목록에서도 §2.3의 수식으로 계산하며 저장하지 않는다. `pricedAt`이 목록 전체의 계산 기준 시각이다.
- **`dutch`는 `type = DUTCH`일 때만 실린다.** `NORMAL` 매물에는 키 자체가 없다. 내용과 계산은 매물 상세(§4.3)의 `dutch`와 같으며 `nextDropAt`·`nextUnitPrice`도 `pricedAt` 기준이다 — 현재가가 이미 `floorPrice`면 둘 다 `null`이다. 판매자가 자기 매물이 어디까지 내려갔고 다음에 언제 얼마가 되는지 알려면 현재가 하나로는 부족하다.
- `posterUrl`은 공연의 포스터다(`performance.poster_url`). 판매자가 목록에서 자기 매물을 눈으로 고를 수 있어야 하며, KOPIS가 주지 않은 공연은 `null`이다.
- `status`를 여러 개 넘기면 그중 하나에 해당하는 매물이 모두 나온다. 판매 관리의 `판매 중` 탭이 "팔린 것 빼고 전부"를 묻는 데 쓴다 — 그 뜻을 담는 새 상태값을 만들지 않기 위해서다(상태 어휘는 `LIST-STATE-*`가 고정한다).
- `reservedBuyerId`·`reservedUntil`은 판매자 본인 응답이므로 실린다.
- `deletedAt`이 non-null인 매물은 비활성 상태다. `status`는 비활성 직전 값 그대로이며, 위 두 번째 항목이 판매자가 스스로 내린 `AVAILABLE` 매물이다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 401 | `UNAUTHENTICATED` | 토큰 없음·무효 |
| 422 | `VALIDATION_FAILED` | 고정 어휘 밖의 `status`, `limit > 100` |

- **요구사항**: LIST-STATE-003, LIST-STATE-006, LIST-PRICE-005, LIST-DUTCH-001

### POST /api/listings/{listingId}/reactivate

제재로 정지된 매물과 비활성(소프트 삭제)된 매물을 다시 유통에 올린다.

- **액터**: `USER`(그 매물의 판매자 본인)
- **소유 조건**: `listing.id = :listingId AND listing.seller_id = :authUserId`. 제3자의 요청은 403 `FORBIDDEN`이며 관리자도 이 전이를 쓰지 않는다
- **헤더**: `Authorization` 필수
- **상태·`version` 전제조건**: `listing.status = 'SUSPENDED_BY_POLICY'` **또는** `listing.deleted_at IS NOT NULL`이고 `version`이 일치해야 한다. `listing.permanently_deleted_at IS NOT NULL`이면 다른 조건과 무관하게 409다 — 영구 삭제는 되돌릴 방법이 없다

요청

```json
{ "version": 2 }
```

응답 `200 OK`

```json
{
  "listingId": 5120,
  "status": "AVAILABLE",
  "deletedAt": null,
  "version": 3
}
```

검증과 부수 효과의 순서

1. 소유 확인. 아니면 403.
2. `permanently_deleted_at`이 non-null이면 즉시 409 `LISTING_PERMANENTLY_DELETED`다. 이후 단계로 진행하지 않는다.
3. 매물 행을 잠그고 `status = 'SUSPENDED_BY_POLICY'`이거나 `deleted_at`이 non-null인지 확인. 둘 다 아니면 409 `LISTING_NOT_SUSPENDED`.
4. `version` 일치 확인. 아니면 409 `VERSION_CONFLICT`.
5. 회차 시각 확인. `performance_session.starts_at`이 이미 지났으면 409 `SESSION_ALREADY_STARTED`. 지난 회차 매물을 되살려도 §4의 비활성 스케줄러가 1분 안에 다시 내리므로 그 왕복을 여기서 끊는다.
6. **판매자 상태 가드**(`LIST-STATE-007`): `user.seller_status`를 읽는다. `ACTIVE`가 아니면 409 `SELLER_SUSPENDED`이며 `listing.status`는 그대로다. `LIST-STATE-007`이 규정하는 "`AVAILABLE` 대신 `SUSPENDED_BY_POLICY`를 쓴다"는 규칙과 충돌하지 않는다 — 이 경로에서는 현재 값이 이미 `SUSPENDED_BY_POLICY`이므로 대체 기록이 무변경이고, 그 사실을 판매자에게 알려야 하므로 성공이 아니라 409로 응답한다. **아직 제재 중인 판매자의 재활성화 요청은 이 단계에서 실패한다.**
7. 활성 결제수단 확인. 없으면 409 `PAYMENT_METHOD_NOT_REGISTERED`이며 매물은 그대로다.
8. `deleted_at`을 NULL로 되돌리고 `status`가 `SUSPENDED_BY_POLICY`였다면 `AVAILABLE`로 쓴 뒤 `version`을 1 증가시킨다.
9. **같은 트랜잭션에서 매칭을 1회 실행한다.** 이 실행은 `AP-MATCH-001`의 "매물이 거래 가능 상태로 등록·수정된 순간" 트리거 계열에 속하며 새 트리거를 만드는 것이 아니다.

시간 경과나 스케줄러는 이 전이를 절대 기록하지 않는다. 제재 기간이 끝나 `seller_status`가 `ACTIVE`로 돌아와도(`ACC-SANCT-006`) `listing.status`는 그대로이며, 판매자 본인의 이 요청만이 매물을 되살린다. `seller_status`를 되돌리는 만료 스케줄러는 `trade-api.md` §6.2의 `판매 정지 만료`이며 매물을 자동 재활성화하지 않는다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 403 | `FORBIDDEN` | 판매자 본인이 아님 |
| 404 | `LISTING_NOT_FOUND` | 매물 부재 |
| 409 | `LISTING_PERMANENTLY_DELETED` | `permanently_deleted_at`이 non-null(`LIST-STATE-009`로 영구 삭제됨) |
| 409 | `LISTING_NOT_SUSPENDED` | `SUSPENDED_BY_POLICY`도 아니고 `deleted_at`도 NULL임 |
| 409 | `VERSION_CONFLICT` | `version` 불일치 |
| 409 | `SELLER_SUSPENDED` | `seller_status`가 `ACTIVE`가 아님. 본문에 `sellerStatus`·`sellSuspendedUntil`을 더한다(`account-api.md` §1.5) |
| 409 | `SESSION_ALREADY_STARTED` | 지목한 회차가 이미 시작함 |
| 409 | `PAYMENT_METHOD_NOT_REGISTERED` | 판매자에게 활성 결제수단이 없음 |
| 422 | `VALIDATION_FAILED` | `version` 누락 |

- **요구사항**: LIST-STATE-006, LIST-STATE-007, LIST-STATE-009

### POST /api/listings/ocr-autofill

티켓 이미지 한 장을 읽어 매물 등록 폼에 미리 채울 값을 돌려준다. **어떤 행도 만들거나 바꾸지 않는다** — 순수 추출 전용이며 실제 등록은 `POST /api/listings`가 그대로 담당한다(2026-09-01 개정, `LIST-OCR-*`).

- **액터**: `USER`(로그인한 누구나 — 아직 매물이 없어 판매자 여부를 가릴 대상이 없다)
- **소유 조건**: 없음
- **헤더**: `Authorization` 필수. `Idempotency-Key` 불요 — 아무 상태도 바꾸지 않아 재시도가 항상 안전하다(`LIST-OCR-001`)
- **`version`**: 없음

요청 — `multipart/form-data`, 파트 `image`(파일) 1개. 형식·크기 검증은 채팅 이미지 업로드와 같은 규칙이다(`offer-chat-api.md` §1.6) — JPEG·PNG만, 5,242,880바이트 이하, 바이트 스니핑으로 MIME 판정.

응답 `200 OK` — 지정석 티켓을 성공적으로 읽은 경우

```json
{
  "performanceId": 214,
  "performanceTitle": "IU HEREH WORLD TOUR",
  "sessionStartsAt": "2026-09-20T18:00:00+09:00",
  "seatType": "RESERVED",
  "seatGrade": "VIP",
  "floor": 1,
  "zone": "A",
  "rowNo": 5,
  "seatNumbers": [12, 13],
  "entryNo": null,
  "faceValue": 132000
}
```

응답 `200 OK` — 인식 실패(흐릿한 사진, 티켓이 아님, 모델 오류·타임아웃, 매칭 공연 없음 등 무엇이든)

```json
{
  "performanceId": null,
  "performanceTitle": null,
  "sessionStartsAt": null,
  "seatType": null,
  "seatGrade": null,
  "floor": null,
  "zone": null,
  "rowNo": null,
  "seatNumbers": null,
  "entryNo": null,
  "faceValue": null
}
```

- `performanceId`는 카탈로그에서 가장 유사한 공연 하나만 자동으로 채운다. 후보 여러 개를 돌려주고 고르게 하지 않는다. 못 찾으면 `null`이며, 판매자는 기존 공연 검색 UI로 직접 고른다 — 이 엔드포인트가 새 공연을 카탈로그에 추가하지 않는다(`LIST-OCR-002`).
- `performanceTitle`은 OCR 원문이 아니라 매칭된 공연의 실제 제목이다 — 판매자가 "이 공연이 맞나?"를 확인하는 용도다.
- `seatType`을 확신 있게 못 읽으면 좌석 관련 필드(`seatGrade`~`entryNo`) 전부가 `null`이다. 절반만 채우지 않는다.
- `quantity`는 이 응답에 없다. 티켓 한 장은 좌석 하나를 나타낼 뿐, 몇 장을 묶어 팔지는 티켓에 없는 판매자의 결정이다(`LIST-OCR-002`).
- 이 응답의 어떤 값도 그대로 저장되지 않는다. 프론트가 매물 등록 폼의 해당 입력란에 값만 미리 넣어두고, 판매자가 확인·수정한 값으로 `POST /api/listings`를 호출한다 — 그 요청은 OCR을 거쳤는지와 무관하게 §2·§3의 규칙으로 똑같이 검증된다(`LIST-OCR-003`).

상태 선행조건: 없음.

부수 효과: 없음. `listing`·`performance_session`·`performance` 어디에도 쓰기가 없다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `MALFORMED_REQUEST` | `image` 파트 없음, 스키마에 없는 필드 |
| 401 | `UNAUTHENTICATED` | 토큰 없음·만료 |
| 422 | `IMAGE_TOO_LARGE` | 5MB 초과 |
| 422 | `IMAGE_TYPE_NOT_ALLOWED` | JPEG·PNG가 아님(바이트 스니핑) |
| 429 | `RATE_LIMITED` | 사용자당 분당 5회 초과(§5) |

모델 타임아웃·오류·매칭 실패는 이 표에 없다 — 전부 `200 OK` + 전 필드 `null`이다(`LIST-OCR-004`). 화면은 이 응답을 "읽어낸 정보가 없어요" 한 줄로 알리고 직접 입력으로 잇는다.

- **요구사항**: LIST-OCR-001, LIST-OCR-002, LIST-OCR-003, LIST-OCR-004

---


### GET /api/home/dutch-listings

홈의 "자동인하 티켓" 카드에 표시할 판매 가능한 더치 매물을 조회한다.

- **요구사항**: LIST-DUTCH-001, LIST-DUTCH-008, LIST-HOME-003, LIST-PRICE-005, LIST-STATE-003, LIST-STATE-007, LIST-STATE-008, LIST-STATE-009
- **액터**: 누구나(공개 읽기). 소유 조건 없음.
- **헤더**: `Authorization`은 선택이다. 유효한 토큰이 있으면 그 사용자가 판매자인 매물을 뺀다(`LIST-HOME-003`). 헤더가 있는데 유효하지 않으면 `401`이다.
- **캐시**: `Cache-Control: no-store`.
- **`version`·`Idempotency-Key`**: 없음(조회 전용).

요청 — 쿼리 파라미터

| 파라미터 | 타입 | 필수 | 검증 |
|---|---|---|---|
| `limit` | 정수 | N | 기본 3, 최소 1, 최대 100 |
| `cursor` | 문자열 | N | 이전 응답의 `nextCursor`. 해석할 수 없으면 `400 MALFORMED_REQUEST` |

`type`, `sort`, 공연·상태 필터와 요청 본문은 받지 않는다. 홈 구획은 상위 N건만 쓰고 전체보기 화면은 `cursor`로 끝까지 이어 받는다 — 같은 엔드포인트가 같은 정렬로 둘 다 답한다. 조건을 걸어 매물을 고르는 경로는 `GET /api/search/listings`가 그대로 맡는다.

응답 200

```json
{
  "items": [
    {
      "listingId": 9301,
      "performanceId": 301,
      "performanceTitle": "예시 공연",
      "posterUrl": "https://example.com/posters/301.jpg",
      "sessionId": 401,
      "sessionStartsAt": "2026-09-12T19:00:00+09:00",
      "type": "DUTCH",
      "seatType": "RESERVED",
      "seatGrade": "R",
      "floor": 1,
      "zone": "A",
      "rowNo": "3",
      "quantity": 2,
      "faceValue": 132000,
      "currentUnitPrice": 80000,
      "discountRate": 39,
      "status": "AVAILABLE",
      "dutch": {
        "floorPrice": 60000,
        "nextUnitPrice": 70000,
        "nextDropAt": "2026-09-07T15:30:00+09:00"
      }
    }
  ],
  "pricedAt": "2026-09-07T15:25:00+09:00",
  "nextCursor": "eyJ1bml0UHJpY2UiOjgwMDAwLCJyZXZpZXdTY29yZSI6NC44LCJpZCI6OTMwMX0",
  "hasNext": true
}
```

| 위치 | 필드·의미 |
|---|---|
| 루트 | `items`: 최대 `limit`개의 목록. 적격 매물이 없으면 빈 배열, `pricedAt`: 모든 항목의 가격·노출 판단에 공통으로 사용한 서버 시각, `nextCursor`·`hasNext`: 아래 「커서」 |
| 공연·회차 | `listingId`, `performanceId`, `performanceTitle`, `posterUrl`, `sessionId`, `sessionStartsAt`. `posterUrl`은 공연 API와 같은 이름·nullable 규칙을 사용한다 |
| 좌석 | `seatType`, `seatGrade`, `floor`, `zone`, `rowNo`, `quantity`. `STANDING`에서는 `floor`·`zone`·`rowNo`가 `null`이며 별도 `seatInfo` 필드를 만들지 않는다 |
| 가격 | `faceValue`, `currentUnitPrice`: 장당 원화 정수, `discountRate`: `LIST-PRICE-005`에 따라 버림한 정수 퍼센트 |
| 상태 | `type`은 `DUTCH`, `status`는 조회 시점의 `AVAILABLE`. 구매 가능성을 예약하거나 보장하는 값은 아니다 |
| `dutch` | `floorPrice`, `nextUnitPrice`, `nextDropAt`. 최저가 도달 시 `nextUnitPrice`와 `nextDropAt`은 `null` |

노출과 정렬

1. 요청 처리 시 서버 시각을 한 번 고정하여 `pricedAt`으로 사용한다.
2. `listing.type = DUTCH`, `listing.status = AVAILABLE`, `deleted_at IS NULL`, `permanently_deleted_at IS NULL`, `listing_dutch.started_at <= pricedAt < performance_session.starts_at`인 행만 남긴다. `SOLD`·예약·결제 중·정책 정지·숨김·영구 삭제·시작 전·지난 회차 매물은 제외하고 최저가 도달 매물은 포함한다.
   유효한 토큰으로 조회하면 `listing.seller_id <> 조회자`도 건다(`LIST-HOME-003`).
3. `LIST-STATE-007`에 따라 정책 제재 매물은 `SUSPENDED_BY_POLICY`이므로 별도 `seller_status` 조건을 적용하지 않는다.
4. 전체 적격 집합을 **최저가 도달 여부 오름차순**(아직 내려가는 중인 매물이 먼저), `currentUnitPrice ASC`, 판매자 `user.review_score DESC`(`NULL` 마지막), `listing.id ASC`로 정렬한 뒤 `limit`을 적용한다. 동일 공연의 서로 다른 매물은 허용하고 같은 `listingId`는 한 번만 반환한다.
5. 첫 단은 `LIST-DUTCH-008`이 정본이다. 최저가에 도달한 매물을 빼지 않고 뒤로만 민다 — 현재가만으로 정렬하면 가장 싼 값에 닿은 매물이 목록 앞을 차지해, 작은 `limit`의 홈 노출에 다음 하락을 기다리는 매물이 한 건도 남지 않는다.

커서 (`LIST-DUTCH-009`)

- `nextCursor`는 마지막 항목의 정렬 4중값 `(최저가 도달 여부, 유효단가, 판매자 평점, listingId)`을 담은 불투명 문자열이다. **`GET /api/search/listings`와 커서를 공유하지 않는다** — 정렬 맨 앞의 `최저가 도달 여부`(`LIST-DUTCH-008`)가 검색에 없기 때문이다. 뒤 3단은 검색과 같지만 그 한 단이 빠진 커서를 받으면 keyset 조건이 경계를 잘못 넘어 바닥에 닿은 매물이 통째로 새거나 빠진다. 그래서 3중값 커서는 `400 MALFORMED_REQUEST`로 막는다.
- `hasNext`와 `nextCursor != null`은 **항상 같다.** 어긋나면 클라이언트가 같은 페이지를 무한히 다시 받는다.
- `pricedAt`은 페이지마다 새로 고정한다. 한 응답 안의 모든 행이 같은 시각의 스냅샷이면 충분하고, 계산 가격을 저장하지 않으므로 페이지를 넘기는 동안 시각을 얼려 둘 방법도 없다.
- 그래서 **페이지를 넘기는 사이 가격이 내려간 매물이 이미 지나온 자리로 옮겨가 다음 페이지에서 빠질 수 있다.** `LIST-DUTCH-001`이 계산 가격을 저장하지 않기로 한 것의 직접적 귀결이며 커서를 보정하지 않는다 — `GET /api/search/listings`가 같은 상황을 같은 방식으로 처리한다(search-api.md §2.3).

가격과 시간

- 서버가 같은 `pricedAt`으로 `currentUnitPrice`, `dutch.nextUnitPrice`, `dutch.nextDropAt`, `discountRate`를 계산한다. 계산 결과를 DB에 쓰지 않는다.
- FE는 `pricedAt`을 countdown 기준으로 사용하고 실제 판매 가격을 계산하거나 변경하지 않는다. 0초가 되면 같은 endpoint와 `limit`으로 목록 전체를 다시 조회해 교체한다.
- 카드마다 `GET /api/listings/{listingId}`를 호출하지 않는다. 매물·더치·공연·회차·판매자 평점을 한 번에 읽는 목록 projection으로 응답한다.
- 카드 선택은 `listingId`로 기존 상세 경로에 진입하며 상세·구매 단계에서 최신 상태와 가격을 다시 확인한다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `MALFORMED_REQUEST` | 정의하지 않은 query key, 같은 query key의 중복 |
| 401 | `UNAUTHENTICATED` | 전달된 토큰이 유효하지 않음 |
| 422 | `VALIDATION_FAILED` | `limit`이 정수가 아니거나 1~100 범위 밖 |

적격 매물이 없으면 404나 409가 아니라 유효한 `pricedAt`과 `items: []`로 200을 반환한다. 서버 오류는 공통 5xx 응답을 사용하며 홈 전용 오류 코드를 추가하지 않는다.

---


### GET /api/home/recent-listings

홈에 표시할 방금 등록된 판매 가능한 매물을 조회한다. 일반 매물과 더치 매물을 함께 담는다.

- **요구사항**: LIST-HOME-001, LIST-HOME-003, LIST-DUTCH-001, LIST-DUTCH-008, LIST-PRICE-005
- **액터**: 누구나(공개 읽기). 소유 조건 없음.
- **헤더**: `Authorization`은 선택이다. 유효한 토큰이 있으면 그 사용자가 판매자인 매물을 뺀다(`LIST-HOME-003`). 헤더가 있는데 유효하지 않으면 `401`이다.
- **캐시**: `Cache-Control: no-store`.
- **`version`·`Idempotency-Key`**: 없음(조회 전용).

요청 — 쿼리 파라미터

| 파라미터 | 타입 | 필수 | 검증 |
|---|---|---|---|
| `limit` | 정수 | N | 기본 5, 최소 1, 최대 100 |
| `cursor` | 문자열 | N | 이전 응답의 `nextCursor`. 해석할 수 없으면 `400 MALFORMED_REQUEST` |

`type`, `sort`, 공연·상태 필터와 요청 본문은 받지 않는다. 홈 구획은 상위 N건만 쓰고 전체보기 화면은 `cursor`로 끝까지 이어 받는다 — 같은 엔드포인트가 같은 정렬로 둘 다 답한다. 조건을 걸어 매물을 고르는 경로는 `GET /api/search/listings`가 그대로 맡는다.

응답 200

```json
{
  "items": [
    {
      "listingId": 9401,
      "performanceId": 301,
      "performanceTitle": "예시 공연",
      "posterUrl": "https://example.com/posters/301.jpg",
      "sessionId": 401,
      "sessionStartsAt": "2026-09-12T19:00:00+09:00",
      "type": "NORMAL",
      "seatType": "RESERVED",
      "seatGrade": "R",
      "floor": 1,
      "zone": "A",
      "rowNo": "3",
      "quantity": 1,
      "faceValue": 132000,
      "currentUnitPrice": 100000,
      "discountRate": 24,
      "status": "AVAILABLE",
      "createdAt": "2026-09-07T15:20:00+09:00",
      "dutch": null
    }
  ],
  "pricedAt": "2026-09-07T15:25:00+09:00",
  "nextCursor": "eyJjcmVhdGVkQXQiOiIyMDI2LTA5LTA3VDE1OjIwOjAwKzA5OjAwIiwiaWQiOjkzMDF9",
  "hasNext": true
}
```

| 위치 | 필드·의미 |
|---|---|
| 루트 | `items`: 최대 `limit`개의 목록. 적격 매물이 없으면 빈 배열, `pricedAt`: 더치 항목의 가격 파생값 계산에 공통으로 사용한 서버 시각, `nextCursor`·`hasNext`: 아래 「커서」 |
| 공연·회차 | `listingId`, `performanceId`, `performanceTitle`, `posterUrl`, `sessionId`, `sessionStartsAt` |
| 좌석 | `seatType`, `seatGrade`, `floor`, `zone`, `rowNo`, `quantity` |
| 가격 | `faceValue`, `currentUnitPrice`, `discountRate`: 계산은 `LIST-DUTCH-001`·`LIST-PRICE-005`가 정본. 일반 매물은 `listing.price`가 곧 `currentUnitPrice` |
| 상태·시각 | `type`은 `NORMAL` 또는 `DUTCH`, `status`는 조회 시점의 `AVAILABLE`, `createdAt`은 등록 시각 |
| `dutch` | `type = DUTCH`일 때만 `GET /api/home/dutch-listings`와 같은 모양(`floorPrice`·`nextUnitPrice`·`nextDropAt`). 일반 매물은 `null` |

노출과 정렬

1. 요청 처리 시 서버 시각을 한 번 고정하여 `pricedAt`으로 사용한다.
2. `listing.status = AVAILABLE`, `deleted_at IS NULL`, `permanently_deleted_at IS NULL`, `performance_session.starts_at > pricedAt`인 행만 남긴다. 더치 매물은 추가로 `listing_dutch.started_at <= pricedAt`을 만족해야 한다 — 시작 전 더치는 가격 하락이 아직 시작하지 않았으므로, 담으면 아직 도래하지 않은 하락 일정의 `nextDropAt` 카운트다운과 실제로는 내려가고 있지 않은 가격을 내려가는 중인 것처럼 보여주게 된다(`LIST-HOME-001`). 일반(`NORMAL`) 매물은 추가로 `listing.price IS NOT NULL`이어야 한다 — 더치는 `price`를 쓰지 않으므로 이 조건에서 제외된다.
   유효한 토큰으로 조회하면 `listing.seller_id <> 조회자`도 건다(`LIST-HOME-003`).
3. 전체 적격 집합을 `listing.created_at DESC`, `listing.id DESC`로 정렬한 뒤 `limit`을 적용한다.

커서 (`LIST-HOME-002`)

- `nextCursor`는 마지막 항목의 `(created_at, listingId)` 2중값을 담은 불투명 문자열이다(trade-api.md §1.3과 같은 형식). **홈 더치·검색의 3중값 커서와 다르다** — 정렬 축이 등록 시각이라 유효단가 커서로는 이 순서를 이을 수 없다.
- `hasNext`와 `nextCursor != null`은 항상 같다.
- 정렬 키가 불변이라 커서가 안정적이다. 다만 **페이지 사이에 등록된 매물은 이번 순회에서 보이지 않는다** — 커서가 과거 지점을 가리키기 때문이며, 등록 역순 목록의 정상 동작이라 보정하지 않는다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `MALFORMED_REQUEST` | 정의하지 않은 query key, 같은 query key의 중복 |
| 401 | `UNAUTHENTICATED` | 전달된 토큰이 유효하지 않음 |
| 422 | `VALIDATION_FAILED` | `limit`이 정수가 아니거나 1~100 범위 밖 |

적격 매물이 없으면 404나 409가 아니라 유효한 `pricedAt`과 `items: []`로 200을 반환한다.

## 4. 내부 트리거 (엔드포인트 없음)

아래 두 동작에는 HTTP 경로가 없다. 실행 주체는 서버 코드 한 군데이며 매물마다 스레드·큐를 두지 않는다.

| 내부 트리거 | 실행 시점 | 하는 일 | 요구사항 |
|---|---|---|---|
| 더치 틱 | `@Scheduled(fixedDelayString = "${getit.scheduling.listing-interval:PT5S}")` | 최근 한 조회 창(주기 + 5초) 안에 하락 경계를 넘긴 `AVAILABLE` 더치 매물마다 건별 트랜잭션으로 매칭을 1회 호출 | LIST-DUTCH-004, LIST-DUTCH-005, LIST-DUTCH-006, LIST-DUTCH-001 |
| 회차 경과 매물 비활성 스케줄러 | 더치 틱과 같은 틱에서 함께 돈다 | `AVAILABLE`이고 `deleted_at IS NULL`이면서 `performance_session.starts_at`이 지난 매물에 `POST /api/listings/{listingId}/hide`와 같은 비활성 처리(`deleted_at = now`)를 적용 | LIST-STATE-008, LIST-STATE-003 |

### 4.1 더치 틱

```java
@Scheduled(fixedDelayString = "${getit.scheduling.listing-interval:PT5S}")
void tick() {
    for (Long id : dutchRepo.findRecentlyDropped()) {   // 최근 한 창 안에 하락 경계를 넘긴 AVAILABLE 더치
        self.onListingAvailable(id);                    // 건별 트랜잭션
    }
}
```

- 대상 선별은 SQL 한 줄이다. `LIST-DUTCH-001` 수식으로 계산한 단가가 한 창 전과 지금이 다르고 `listing.status = 'AVAILABLE'`인 더치 매물만 고른다. 구간 번호 `⌊경과초 / step_interval_sec⌋`이 아니라 단가를 비교하는 이유는 최저가다 — 최저가에 닿은 뒤에는 구간 번호가 계속 늘어도 단가가 그대로이므로 하락이 아니고, 그 매물은 복구 스캔이 맡는다. `ix_dutch_started (started_at)`이 이 조회의 인덱스다. 대부분의 틱에는 0건이다.
- `AVAILABLE`이 아닌 더치 매물은 조회 단계에서 뺀다. 매칭 함수 첫 줄에서 어차피 걸러지지만 조회에서 빼는 편이 짧다.
- 매물 하나의 트랜잭션이 실패해도 같은 틱의 나머지 매물 처리를 중단하지 않는다.
- **조회 창은 주기보다 일부러 길다(주기 + 5초).** 두 값을 따로 적지 않고 `ListingScheduleRepository`가 주기에서 파생한다 — 따로 적으면 한쪽만 고쳐 창이 주기보다 짧아지고, 그러면 두 틱 사이에 떨어진 하락을 영영 집지 못한다. 연속한 두 틱의 대상이 겹치게 해 스케줄러가 한 번 지연돼도 하락 한 칸이 통째로 사라지지 않게 한다. 매칭 함수가 매물 행을 잠그고 `AVAILABLE`이 아니면 즉시 끝나므로 같은 매물에 두 번 호출돼도 `order`는 최대 1건이다. 중복 호출이 무해하니 놓치는 것보다 겹치는 게 낫다.
- 마지막 실행 시각도 이벤트 큐도 저장하지 않는다. 서버가 꺼져 있던 동안 지나간 하락은 밀린 틱을 되돌려 실행하지 않고 `AVAILABLE` 매물 복구 스캔(`AP-MATCH-001`, `trade-api.md` §6.2)이 메꾼다. 재시작 후 첫 스캔이 그 매물을 다시 볼 때 가격은 이미 수식으로 정확하므로 놓친 하락 횟수를 셀 필요가 없다.
- 체결 시각의 계산 단가는 `payment`·`order`에 스냅샷된다(`AP-MATCH-009`가 정본).

### 4.2 회차 경과 매물 비활성 스케줄러

- 판정은 `Asia/Seoul` 기준 현재 시각과 `performance_session.starts_at`의 비교 하나다.
- 대상은 `listing.status = 'AVAILABLE' AND deleted_at IS NULL`뿐이다. `RESERVED`와 `PAYMENT_PENDING`은 10분 예약이나 카드 승인이 진행 중이므로 건드리지 않고 각자의 규칙대로 끝맺는다. 그 결과 매물이 `AVAILABLE`로 돌아오면 다음 스캔이 그때 집어간다. `SUSPENDED_BY_POLICY`와 `SOLD`는 이미 `AVAILABLE`이 아니므로 대상이 아니고, 이미 `deleted_at`이 채워진 매물은 두 번 처리하지 않는다.
- 처리는 `POST /api/listings/{listingId}/hide`와 완전히 같다 — 행을 남기고 `deleted_at`에 현재 시각을 쓰며 `version`을 1 증가시킨다. `listing.status`는 건드리지 않고 새 `listing.status` 값도 만들지 않는다.
- 매물 하나마다 별도 트랜잭션이며 한 건의 실패가 같은 회차 나머지 매물의 처리를 막지 않는다. 더치 틱과 같은 처리 형태다.
- 등록 시점 검증(`PERF-SESSION-007`)과 짝을 이룬다. 전자는 지난 회차로 새 매물이 들어오는 것을 막고 후자는 등록 이후 회차가 지나간 기존 매물을 유통에서 뺀다. 둘 중 하나만으로는 구멍이 남는다.
- 주기는 더치 틱과 같은 틱을 그대로 공유한다. 회차 경과 판정에 그만한 정밀도가 필요하지는 않지만, 같은 틱에서 비활성을 먼저 돌려야 같은 틱의 더치 매칭이 이미 지난 회차의 매물을 집지 않는다.

### 4.3 이 문서 밖에서 매물 상태를 쓰는 경로

`LIST-STATE-007`의 판매자 상태 가드는 `listing.status`를 `AVAILABLE`로 되돌리는 **모든 경로**에 걸린다. 아래 여섯 경로가 그 대상이며 각 경로의 정본은 오른쪽 문서다. 가드는 복귀를 수행하는 그 트랜잭션 안에서 `user.seller_status`를 읽고 `ACTIVE`가 아니면 `AVAILABLE` 대신 `SUSPENDED_BY_POLICY`를 쓴다. 별도 보정 배치를 두지 않는다.

| 복귀 경로 | 정본 |
|---|---|
| 가격제안 10분 예약 만료 | `OFFER-RESV-003` |
| 카드 승인 실패·명확한 거절로 인한 복귀 | `AP-PAY-004` |
| 대사로 승인 결과가 뒤집혀 체결이 보상 취소되는 경로 | `AP-REC-001`, `AP-PAY-004` |
| 승인 성공 후 로컬 확정 실패로 보상 환불까지 끝난 뒤의 재공개 | `AP-PAY-008` |
| `AVAILABLE` 매물 복구 스캔 | `AP-MATCH-001` |
| 판매자 본인의 재활성화 요청 | 이 문서 `POST /api/listings/{listingId}/reactivate` |

---

## 5. 추가 결정

요구사항 문서가 결론만 주고 표현을 남긴 지점 네 개를 여기서 확정한다.

1. **숨기기의 저장 표현 = 소프트 삭제 컬럼 `listing.deleted_at`.** `LIST-STATE-003`은 "숨긴다"라고만 쓰고 `LIST-STATE-008`은 "새 `listing.status` 값을 만들지 않는다"고 못 박는다. 이력이 있는 매물은 행을 물리적으로 지우는 쪽을 택할 수 없다 — `price_offer`·`chat_room`·`chat_message`가 `listing_id`를 `RESTRICT`로 참조하고 있어 지우려면 오간 대화와 제안 이력까지 함께 지워야 하고, 그것은 판매를 접는 행위가 요구하는 범위를 넘는다. 남은 선택지 중 `SUSPENDED_BY_POLICY`를 재사용하는 쪽도 택하지 않았다. 그 값의 뜻은 "정책 위반으로 정지됨"이고, 판매자가 스스로 내린 매물과 회차가 지나 내려간 매물이 제재당한 매물로 표시되기 때문이다. 그래서 상태 어휘를 건드리지 않고 `listing.deleted_at DATETIME(6) NULL` 한 컬럼을 더한다. 숨긴 매물은 마지막 `status`를 그대로 유지한 채 `deleted_at`이 non-null이 되고, 모든 읽기 경로가 `deleted_at IS NULL`을 함께 본다. 되살리기는 `POST /api/listings/{listingId}/reactivate`가 `deleted_at`을 NULL로 되돌리는 것이며, 이는 "숨기기"라는 단어가 이미 뜻하는 가역성이다. ERD §5.1의 상태 전이표는 이 결정으로 한 행도 늘지 않는다 — 숨기기는 상태 전이가 아니기 때문이다.
2. **재활성화의 회차 경과 가드.** `LIST-STATE-006`은 회차 시각을 언급하지 않는다. 그대로 두면 지난 회차 매물이 `AVAILABLE`로 올라갔다가 1분 안에 §4.2 스케줄러에 다시 내려가는 왕복이 생기고, 그 1분 동안 구매 가능한 것으로 보인다. 등록이 `PERF-SESSION-007`로 막는 것과 같은 상황이므로 같은 오류코드(`SESSION_ALREADY_STARTED`)로 재활성화 시점에도 막는다.
3. **OCR 자동 채움의 호출 빈도 제한 = 사용자당 분당 5회.** `LIST-OCR-*`는 원본 근거가 없어 이 문서가 확정했다. `search-api.md`의 `POST /api/search/chat`처럼 외부 유료 모델을 호출하므로 같은 이유(익명 호출을 허용하면 비용이 사용자에 묶이지 않아 제한을 걸 대상이 없음)로 인증을 요구하고 사용자별 호출 빈도를 제한한다. 숫자 자체는 6주 데모 규모에 맞춘 임의값이며 원본에 없다.
4. **영구 삭제(`LIST-STATE-009`)를 별도 엔드포인트로 분리했지만 내부 구현은 물리 삭제가 아닌 이유.** 사용자에게는 "삭제하기(숨기기)"와 "영구 삭제"가 서로 다른, 되돌릴 수 없음이 확실한 기능으로 구분돼야 한다(당근마켓의 숨기기/삭제 구분과 같은 사용자 기대). 하지만 실제로 행을 물리적으로 지우는 것은 이 시스템 어디에도 없는 방식이다 — `payment`·`settlement`·`refund`·`review`·`chat_message` 등 어떤 비즈니스 데이터도 물리 삭제하지 않으며, 이력이 있는 매물은 `price_offer`·`chat_room`·`chat_message`의 `RESTRICT` 참조 때문에 물리 삭제가 기술적으로도 불가능하다. 이력이 없는 매물만 예외로 허용하는 방안도 검토했으나, 그러면 "이력 유무에 따라 삭제 가능 여부가 갈리는" 사용자가 이해하기 어려운 조건이 생기고, 물리 삭제로 얻는 이득(저장공간 등)도 이 시스템 규모에서는 없다. 그래서 영구 삭제도 `deleted_at`과 새 컬럼 `listing.permanently_deleted_at DATETIME(6) NULL`을 함께 쓰는 소프트 처리로 통일한다 — 이력 유무와 무관하게 항상 가능하고, 판매자 본인에게도 다시 보이지 않으며, 재활성화도 영원히 막혀서 사용자 체감상 진짜 삭제와 구별되지 않는다. `DELETE` HTTP 메서드는 이 영구 삭제 쪽에 배정하고(REST 관례상 삭제가 맞는 의미), 기존의 되돌릴 수 있는 처리는 `POST .../hide`로 옮겼다.

추가 컬럼은 `listing.deleted_at DATETIME(6) NULL`과 `listing.permanently_deleted_at DATETIME(6) NULL` 두 개이며 근거는 위 1·4번이다. 그 밖의 모든 필드는 ERD §3.6 `listing`과 §3.7 `listing_dutch`의 컬럼이거나, 그 컬럼들에서 응답 시점에 계산되는 파생값(`currentUnitPrice`, `discountRate`, `pricedAt`, `nextDropAt`, `nextUnitPrice`)이다.

---

## 6. 요구사항 추적성

### 6.1 엔드포인트 → 요구사항

| # | 엔드포인트 | 액터 | 구현 요구사항 |
|---|---|---|---|
| 1 | `POST /api/listings` | USER(판매자) | LIST-REG-001, LIST-REG-002, LIST-REG-003, LIST-REG-004, LIST-REG-005, LIST-REG-006, LIST-REG-007, LIST-REG-009, LIST-SEAT-001, LIST-SEAT-002, LIST-SEAT-003, LIST-SEAT-004, LIST-PRICE-001, LIST-PRICE-002, LIST-PRICE-003, LIST-PRICE-004, LIST-PRICE-006, LIST-STATE-001, LIST-DELIV-001, LIST-DELIV-002 |
| 2 | `GET /api/listings/{listingId}` | 공개 | LIST-PRICE-001, LIST-PRICE-005, LIST-DUTCH-001, LIST-DUTCH-002, LIST-SEAT-001, LIST-REG-004, OFFER-OFFER-003(`offer-chat-api.md` 정본), OFFER-OFFER-005(`offer-chat-api.md` 정본), OFFER-OFFER-006(`offer-chat-api.md` 정본) |
| 3 | `PATCH /api/listings/{listingId}` | USER(판매자) | LIST-STATE-002, LIST-PRICE-002, LIST-PRICE-003, LIST-PRICE-004, LIST-PRICE-006, LIST-DUTCH-007, LIST-SEAT-002, LIST-SEAT-003, LIST-SEAT-004, LIST-DELIV-001, LIST-DELIV-002 |
| 4 | `POST /api/listings/{listingId}/hide` | USER(판매자) | LIST-STATE-003 |
| 5 | `DELETE /api/listings/{listingId}` | USER(판매자) | LIST-STATE-009 |
| 6 | `GET /api/listings/mine` | USER(판매자) | LIST-STATE-003, LIST-STATE-006, LIST-PRICE-005, LIST-DUTCH-001 |
| 7 | `POST /api/listings/{listingId}/reactivate` | USER(판매자) | LIST-STATE-006, LIST-STATE-007 |
| 8 | `POST /api/listings/ocr-autofill` | USER | LIST-OCR-001, LIST-OCR-002, LIST-OCR-003, LIST-OCR-004 |
| 9 | `GET /api/home/dutch-listings` | 공개 | LIST-DUTCH-001, LIST-DUTCH-008, LIST-HOME-003, LIST-PRICE-005, LIST-STATE-003, LIST-STATE-007, LIST-STATE-008, LIST-STATE-009 |
| 10 | `GET /api/home/recent-listings` | 공개 | LIST-HOME-001, LIST-HOME-003, LIST-DUTCH-001, LIST-DUTCH-008, LIST-PRICE-005 |

### 6.2 요구사항 → 트리거 (40개 전수)

`사용자 엔드포인트`의 숫자는 §6.1의 `#`다. `—`는 HTTP 경로가 하나도 없다는 뜻이다.

| 요구사항 | 사용자 엔드포인트 | 내부 트리거 | 구분 |
|---|---|---|---|
| LIST-REG-001 | 1 | — | 사용자 |
| LIST-REG-002 | 1 | — | 사용자 |
| LIST-REG-003 | 1 | — | 사용자 |
| LIST-REG-004 | 1, 2 | — | 사용자 |
| LIST-REG-005 | 1 | — | 사용자 |
| LIST-REG-006 | 1 | — | 사용자 |
| LIST-REG-007 | 1 | — | 사용자 |
| LIST-REG-008 | 1, 3 | — | 사용자 |
| LIST-REG-009 | 1 | — | 사용자 |
| LIST-SEAT-001 | 1, 2 | — | 사용자 |
| LIST-SEAT-002 | 1, 3 | — | 사용자 |
| LIST-SEAT-003 | 1, 3 | — | 사용자 |
| LIST-SEAT-004 | 1, 3 | — | 사용자 |
| LIST-PRICE-001 | 1, 2 | — | 사용자 |
| LIST-PRICE-002 | 1, 3 | — | 사용자 |
| LIST-PRICE-003 | 1, 3 | — | 사용자 |
| LIST-PRICE-004 | 1, 3 | — | 사용자 |
| LIST-PRICE-005 | 2, 6, 9, 10 | — | 사용자 |
| LIST-PRICE-006 | 1, 3 | — | 사용자 |
| LIST-DUTCH-001 | 2, 6, 9, 10 | 더치 틱 | 사용자 + 내부 |
| LIST-DUTCH-002 | 2 | — | 사용자 |
| LIST-DUTCH-003 | — | 검색 정렬 SQL (`search-api.md`가 정본) | 내부 |
| LIST-DUTCH-004 | — | 더치 틱 | 내부 |
| LIST-DUTCH-005 | — | 더치 틱 | 내부 |
| LIST-DUTCH-006 | — | 더치 틱, `AVAILABLE` 매물 복구 스캔 | 내부 |
| LIST-DUTCH-007 | 3 | — | 사용자 |
| LIST-DUTCH-008 | 9, 10 | — | 사용자 |
| LIST-HOME-001 | 10 | — | 사용자 |
| LIST-HOME-002 | 10 | — | 사용자 |
| LIST-HOME-003 | 9, 10 | — | 사용자 |
| LIST-STATE-001 | 1 | — | 사용자 |
| LIST-STATE-002 | 3 | — | 사용자 |
| LIST-STATE-003 | 4, 6 | 회차 경과 매물 비활성 스케줄러 | 사용자 + 내부 |
| LIST-STATE-006 | 6, 7 | — | 사용자 |
| LIST-STATE-007 | 7 | §4.3의 다섯 복귀 경로 | 사용자 + 내부 |
| LIST-STATE-008 | — | 회차 경과 매물 비활성 스케줄러 | 내부 |
| LIST-STATE-009 | 5 | — | 사용자 |
| LIST-DELIV-001 | 1, 3 | — | 사용자 |
| LIST-DELIV-002 | 1, 3 | — | 사용자 |
| LIST-OCR-001 | 8 | — | 사용자 |
| LIST-OCR-002 | 8 | — | 사용자 |
| LIST-OCR-003 | 8, 1 | — | 사용자 |
| LIST-OCR-004 | 8 | — | 사용자 |

### 6.3 이 문서가 정의하지 않는 매물 관련 경로

| 경로 | 정본 |
|---|---|
| `POST /api/listings/{listingId}/purchase` | `trade-api.md` §4 |
| 매물 검색·필터·정렬 | `search-api.md` |
| 공연·회차 조회 | `performance-catalog-api.md` |
| 가격제안·채팅 | `offer-chat-api.md` |
