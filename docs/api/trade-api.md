# 거래 API 명세

돈이 오가는 경로 전체를 담는다 — 결제수단, 자동구매, 매물 구매, 주문, 분쟁, 관리자 대사.

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` (§§1–15)
> 제공자 계약: `docs/integrations/toss-payments-contract.md` (VERDICT: PASS, 2026-09-01, 카드결제 전체를 대체) — 계좌 이체·1원 인증은 그대로 `docs/integrations/ssafy-card-payment-contract.md`(VERDICT: PASS, 2026-08-26)
> 요구사항: `docs/requirements/automatic-purchase-requirements.md` (46개 `AP-*` ID), `docs/requirements/escrow-order-requirements.md` (36개 `ESCROW-*` ID)
> ERD: `docs/erd/getit-erd.md` (엔터티·컬럼·제약·전이표의 정본)
> 작성일: 2026-08-26. 이 문서의 메서드·경로·필드명·오류코드는 시퀀스 다이어그램이 참조하는 정본이다.

## 목차

- [0. 표기 규약과 범위](#0-표기-규약과-범위)
- [1. 공통 규약](#1-공통-규약)
- [2. 결제수단·연결계좌 API](#2-결제수단연결계좌-api)
  - [POST /api/payment-methods/automatic](#post-apipayment-methodsautomatic)
  - [GET /api/payment-methods](#get-apipayment-methods)
  - [PATCH /api/payment-methods/{paymentMethodId}](#patch-apipayment-methodspaymentmethodid)
  - [DELETE /api/payment-methods/{paymentMethodId}](#delete-apipayment-methodspaymentmethodid)
  - [POST /api/linked-accounts](#post-apilinked-accounts)
  - [POST /api/linked-accounts/{linkedAccountId}/verify](#post-apilinked-accountslinkedaccountidverify)
- [3. 자동구매 에이전트 API](#3-자동구매-에이전트-api)
  - [POST /api/automatic-purchases](#post-apiautomatic-purchases)
  - [GET /api/automatic-purchases](#get-apiautomatic-purchases)
  - [GET /api/automatic-purchases/{agentId}](#get-apiautomatic-purchasesagentid)
  - [PATCH /api/automatic-purchases/{agentId}](#patch-apiautomatic-purchasesagentid)
  - [POST /api/automatic-purchases/{agentId}/extend](#post-apiautomatic-purchasesagentidextend)
  - [DELETE /api/automatic-purchases/{agentId}](#delete-apiautomatic-purchasesagentid)
  - [POST /api/automatic-purchases/{agentId}/recreate](#post-apiautomatic-purchasesagentidrecreate)
  - [POST /api/automatic-purchases/{agentId}/hide](#post-apiautomatic-purchasesagentidhide)
  - [POST /api/automatic-purchases/hide-ended](#post-apiautomatic-purchaseshide-ended)
- [4. 구매·주문·결제 API](#4-구매주문결제-api)
  - [POST /api/listings/{listingId}/purchase](#post-apilistingslistingidpurchase)
  - [POST /api/price-offers/{priceOfferId}/purchase](#post-apiprice-offerspriceofferidpurchase)
  - [GET /api/orders/{orderId}](#get-apiordersorderid)
  - [GET /api/payments/{paymentId}](#get-apipaymentspaymentid)
  - [POST /api/orders/{orderId}/ticket-sent](#post-apiordersorderidticket-sent)
  - [POST /api/orders/{orderId}/ticket-received](#post-apiordersorderidticket-received)
  - [POST /api/orders/{orderId}/confirm](#post-apiordersorderidconfirm)
  - [POST /api/orders/{orderId}/cancel](#post-apiordersorderidcancel)
  - [POST /api/orders/{orderId}/disputes](#post-apiordersorderiddisputes)
- [5. 관리자 API](#5-관리자-api)
  - [GET /api/admin/payments/review-required](#get-apiadminpaymentsreview-required)
  - [POST /api/admin/payments/{paymentId}/reconcile](#post-apiadminpaymentspaymentidreconcile)
  - [POST /api/admin/disputes/{disputeId}/resolve](#post-apiadmindisputesdisputeidresolve)
  - [GET /api/admin/settlements/review-required](#get-apiadminsettlementsreview-required)
  - [POST /api/admin/settlements/{settlementId}/reconcile](#post-apiadminsettlementssettlementidreconcile)
  - [GET /api/admin/refunds/review-required](#get-apiadminrefundsreview-required)
  - [POST /api/admin/refunds/{refundId}/reconcile](#post-apiadminrefundsrefundidreconcile)
  - [POST /api/admin/refunds/{refundId}/retry](#post-apiadminrefundsrefundidretry)
  - [GET /api/admin/penalties/review-required](#get-apiadminpenaltiesreview-required)
  - [POST /api/admin/penalties/{penaltyId}/reconcile](#post-apiadminpenaltiespenaltyidreconcile)
- [6. 추적성](#6-추적성)

## 0. 표기 규약과 범위

- 경로는 `### METHOD /api/...` 형태의 제목 한 줄로 시작한다. 이 문서가 정의하는 사용자·관리자 엔드포인트는 정확히 27개다.
- 식별자·필드명·enum은 영문, 설명은 한국어다. JSON 필드는 `camelCase`이고 ERD 컬럼은 `snake_case`다. 대응은 §1.9의 매핑 규칙 하나로 고정한다.
- 상태·enum 값 집합은 요구사항 §3에 동결된 목록뿐이다. 이 문서는 새 상태를 만들지 않는다.
- 스케줄러·복구 서비스가 수행하는 동작은 엔드포인트가 아니다. §6.2의 내부 트리거 표에 `내부`로 표기하고 HTTP 경로를 부여하지 않는다.
- 자동구매 범위 밖(채팅, 리뷰, 검색, 챗봇, 매물 등록·수정, 가격제안 생성·수락)은 이 문서가 정의하지 않는다. 다만 매물 행 잠금 경쟁과 예약 만료는 자동구매 매칭과 같은 경계를 공유하므로 §4·§5에서 그 상호작용만 규정한다.

---

## 1. 공통 규약

### 1.1 인증·인가 (Frozen Contracts 원문)

> - Authentication: `Authorization: Bearer <access-token>`.
> - A `USER` accesses only owned resources; `ADMIN` accesses reconciliation and dispute-resolution endpoints.

모든 엔드포인트는 `Authorization: Bearer <access-token>`을 요구한다. 토큰이 없거나 유효하지 않으면 `401 UNAUTHENTICATED`다.

각 엔드포인트는 **소유 조건(ownership predicate)** 을 명시한다. 소유 조건을 만족하지 않는 접근은 `403 FORBIDDEN`이다 — 존재를 은닉하지 않는다. 역할이 부족한 접근(`USER`가 `/api/admin/**` 호출)도 `403 FORBIDDEN`이다. 즉 **역할 불일치도 소유 불일치도 403**이고, `404`는 누구에게도 존재하지 않는 리소스와 아예 없는 기능에만 쓴다.

> 오류 코드 규율의 정본은 `docs/requirements/escrow-order-requirements.md` §1.2다(타인 소유 리소스에 대한 행위 → 403, 존재 은닉 금지). 이 문서는 그 규율을 따른다.

### 1.2 시각·금액 (Frozen Contracts 원문)

> - Currency amounts: non-negative integer KRW.
> - Timestamps: ISO-8601 with `+09:00` API offsets; MySQL `DATETIME(6)` stores normalized UTC and the application converts with `Asia/Seoul`.
> - Primary keys: `BIGINT` auto-increment, except external and idempotency identifiers which are `VARCHAR`.

- 요청·응답의 모든 시각은 ISO-8601 `+09:00`이다(예: `2026-08-26T18:00:00+09:00`). 저장은 UTC `DATETIME(6)`이며 변환 기준은 `Asia/Seoul`이다.
- 모든 금액은 음이 아닌 정수 KRW이며 소수점·통화기호·구분기호를 쓰지 않는다.
- 배송비는 선택된 거래방식이 `SHIPPING`일 때 정확히 3000, 그 외 0이다. 플랫폼 수수료는 0원이므로 수수료 필드를 두지 않는다.
- 총액은 항상 `unitPrice × quantity + shippingFee`다.

### 1.3 커서 페이지네이션 (Frozen Contracts 원문)

> - Pagination: cursor-based, default 20, maximum 100.

목록 엔드포인트는 `cursor`(불투명 문자열, 생략 가능)와 `limit`(기본 20, 최대 100)을 받는다. `limit > 100`이나 정수가 아닌 값은 `422 VALIDATION_FAILED`다. 해석할 수 없는 `cursor`는 `400 MALFORMED_REQUEST`다.

```json
{
  "items": [],
  "nextCursor": "eyJjcmVhdGVkQXQiOiIyMDI2LTA4LTI2VDE3OjQwOjEyKzA5OjAwIiwiaWQiOjQ4MjF9",
  "hasNext": true
}
```

`nextCursor`는 마지막 항목의 `(created_at, id)`를 인코딩한 값이며 `hasNext = false`일 때 `null`이다. 정렬은 각 목록 엔드포인트가 명시하고, 동일 `created_at`은 항상 `id`로 결정한다.

### 1.4 정수 `version`과 동시 수정 (Frozen Contracts 원문)

> - Mutation concurrency: integer `version`; mismatch returns HTTP 409 `VERSION_CONFLICT`; success increments `version`.
> - New mutable rows start at version 0. Payment-method, agent, order, and dispute mutations require `version`; commands that create settlement or refund require both `version` and `Idempotency-Key`.

- `version`을 가진 리소스는 `listing`, `agent`, `payment_method`, `order`, `dispute`다. 새 행은 `version = 0`으로 시작하고 성공한 변경마다 1 증가한다.
- 변경 요청은 클라이언트가 읽은 `version`을 본문에 포함한다. 본문이 없는 `DELETE`는 필수 쿼리 파라미터 `?version=`으로 같은 값을 보낸다.
- 불일치는 `409 VERSION_CONFLICT`이며 **어떤 상태도 바꾸지 않는다**.
- `payment`·`settlement`·`refund`·`financial_operation`·`linked_account`는 사용자가 상태를 직접 바꾸는 리소스가 아니므로 `version`이 없다. 이들을 만들거나 확정하는 명령은 `Idempotency-Key`로 보호하고, 함께 상태가 바뀌는 versioned 소유 리소스의 `version`을 요구한다(§1.6).

### 1.5 `Idempotency-Key` (Frozen Contracts 원문)

> - Financial mutations require `Idempotency-Key`. Persist its request fingerprint and response; replay the original response for the same payload and return HTTP 409 `IDEMPOTENCY_KEY_REUSED` for a different payload.
> - Idempotency scope is `(authenticated user, method, path, resource)`. Fingerprint method, path, and body; persist the original user-safe status, headers, and response body and replay it before version/state checks.

- 멱등 범위는 `(인증 사용자, 메서드, 정규 라우트 템플릿, 리소스 스코프 키)`다. 저장은 `idempotency_record`이며 유니크 제약은 `ux_idempotency_scope (owner_user_id, method, route_template, resource_scope_key, key)`다.
- `resource_scope_key`는 항상 non-null이다. 기존 리소스는 `<RESOURCE_TYPE>:<id>`(예: `ORDER:9107`), 생성 명령은 `CREATE:<정규 라우트 템플릿>`(예: `CREATE:/api/automatic-purchases`)다.
- 지문은 메서드·정규 경로·본문의 SHA-256이다. 같은 키·같은 지문은 저장된 원 응답(상태코드·사용자 안전 헤더·본문)을 그대로 재생하고, 같은 키·다른 지문은 `409 IDEMPOTENCY_KEY_REUSED`다.
- **재생은 `version`·상태 검사보다 앞선다.** 따라서 이미 성공한 요청의 재전송은 `VERSION_CONFLICT`나 상태 충돌이 아니라 원 응답을 받는다.
- 같은 키의 요청이 아직 처리 중이면 `409 IDEMPOTENCY_REQUEST_IN_PROGRESS`다. 클라이언트는 잠시 후 같은 키로 재시도한다. 처리 중 표시가 **5분**을 넘기면 처리 도중 죽은 요청이 남긴 것으로 보고 같은 지문의 새 요청이 이어받는다(다른 지문은 여전히 `IDEMPOTENCY_KEY_REUSED`). 5분은 가장 긴 요청(제공자 호출 연결 5초 + 응답 15초, 확정 재시도)보다 압도적으로 길게 잡은 값이다.
- **2xx와 4xx 응답만 저장한다.** 5xx와 미확정(`PROVIDER_RESULT_UNKNOWN`) 응답은 저장하지 않는다. DB 교착·잠금 대기 초과로 되돌아간 409도 저장하지 않는다 — 요청이 거절된 것이 아니라 처리되지 않은 것이라, 같은 키로 다시 보내면 다시 처리한다. 같은 키로 다시 들어온 요청은 저장된 응답이 없으므로 핸들러를 다시 타지만, 그때 이미 존재하는 `financial_operation` 마커를 발견하고 **조회 전용 복구 경로로만** 진행한다(§1.7). 수동·제안가 결제는 `provider_order_id`(= `Idempotency-Key`)로 첫 요청이 만든 결제를 찾는다(`POST /api/listings/{listingId}/purchase`의 멱등 동작). 미확정 응답이 mutation 재전송을 유발하는 경로는 없다.
- `Idempotency-Key`를 보내는 JSON 요청의 본문은 1MB까지다. 넘으면 지문을 만들지 않고 `413 PAYLOAD_TOO_LARGE`다.
- `Idempotency-Key`는 최대 200자 문자열이다. 필수인 엔드포인트에서 누락하면 `400 MALFORMED_REQUEST`(`code = IDEMPOTENCY_KEY_REQUIRED`)다.

### 1.6 `version` / `Idempotency-Key` 요구 매트릭스

| 명령 종류 | `version` | `Idempotency-Key` | 근거 |
|---|---|---|---|
| 결제수단·에이전트·주문·분쟁의 상태 변경 | 필수 | 외부 호출을 유발할 때만 필수 | Frozen Contracts, AP-REG-004·AP-REG-005 |
| 결제수단·연결계좌의 제공자 변경 호출(등록·수정·해지·1원 인증) | 결제수단은 필수, 연결계좌는 없음 | 필수 | AP-REG-008 |
| 에이전트 생성·재생성 | 없음(새 행) | 필수 | ERD §4.2(`CREATE:` 스코프) |
| 에이전트 목록 숨김(`hide`·`hide-ended`) | 없음 — 상태 전이가 아니라 소유자 표시 값이고 `version`을 올리지 않는다 | 없음 — 외부 호출이 없고 재요청이 같은 결과다 | AP-REG-011 |
| 매물 등록(`POST /api/listings`) | 없음(새 행) | 필수 — 외부 호출은 없지만 응답을 못 받은 재시도가 매물을 두 건 만든다 | LIST-REG-009 |
| 매물 구매·제안가 결제 | 없음 | 필수 | AP-PAY-009 |
| settlement 또는 refund를 만드는 명령 | 소유 `order`의 `version` 필수 | 필수 | Frozen Contracts |
| 금융 대사(payment·settlement·refund·페널티 reconcile) | **소유 애그리게이트 루트의 `version` 필수(stale-read 가드)** | 필수 | Frozen Contracts, AP-REC-001·AP-ORDER-008 |

`payment`·`settlement`·`refund`·`cancellation_penalty`는 `version`이 없으므로, 대사 명령은 그 금융 행이 매달린 **소유 애그리게이트 루트**(`` `order` `` 또는 `listing`)의 `version`을 함께 받는다. 목적은 그 행을 잠그는 것이 아니라 **관리자가 낡은 화면을 보고 판정하는 것을 막는 stale-read 가드**다. 값이 다르면 관리자가 본 뒤 무언가 바뀐 것이므로 `409 VERSION_CONFLICT`로 되돌려 다시 읽게 한다.

| 대사 대상 | 요구 필드 | 애그리게이트 루트 | 루트 `version` 증가 여부 |
|---|---|---|---|
| `payment` | `listingVersion` | `payment.listing_id`의 `listing`(`SOLD` 또는 `AVAILABLE`로 전이) | 증가(루트가 실제로 전이) |
| `settlement` | `orderVersion` | `settlement.order_id`의 `` `order` `` | **증가하지 않음** — 주문은 `CONFIRMED`에 머물고 값은 확인(assert)에만 쓴다 |
| `refund` (`order_id` non-null) | `orderVersion` | `refund.order_id`의 `` `order` ``(`CANCELLED`/`REFUNDED`로 전이) | 증가(루트가 실제로 전이) |
| `refund` (`cause = APPROVAL_COMPENSATION`, `order_id` NULL) | `listingVersion` | `payment.listing_id`의 `listing`(`AVAILABLE`로 전이) | 증가(루트가 실제로 전이) |
| `cancellation_penalty` | `orderVersion` | `cancellation_penalty.order_id`의 `` `order` `` | **증가하지 않음** — 페널티는 환불·주문과 독립이고(`ESCROW-PT-001`) 값은 확인에만 쓴다 |

`payment` 대사는 `listing`과 함께 `agent`도 전이시키지만 `agentVersion`은 요구하지 않는다. 그 에이전트는 `PAYMENT_PENDING`이라 사용자 변경 경로가 모두 막혀 있고(`409 AGENT_NOT_MUTABLE`), 유일한 경쟁자인 매칭·복구 경로는 같은 매물 행 잠금을 지나므로 `listingVersion` 가드가 그 경쟁까지 덮는다. 토큰을 하나 더 요구할 실익이 없다.

### 1.7 제공자 호출: 토스페이먼츠(`Idempotency-Key`)와 SSAFY(`financial_operation` 마커)

결제수단·결제·환불(전부 토스페이먼츠 카드결제 경계)과 연결계좌·정산(전부 SSAFY 금융망 경계)은 유실 복구 메커니즘이 서로 다르다. 하나의 문서가 두 제공자를 다루므로 각 절이 어느 경계에 속하는지부터 밝힌다(`docs/integrations/toss-payments-contract.md`, `docs/integrations/ssafy-card-payment-contract.md`).

**(1) 토스페이먼츠 경계 — `payment_method`·`payment`·`refund`.** 이 셋은 `financial_operation` 마커를 쓰지 않는다. 대신 각 행이 자기 `provider_idempotency_key`를 직접 들고 재시도마다 재사용한다.

1. 소유 도메인 행을 먼저 커밋한다. 외부 호출 전에 `provider_idempotency_key`(및 `payment`의 `provider_order_id`)를 커밋할 자리가 있어야 하기 때문이다(예: `billing_key`가 NULL인 `payment_method`).
2. `provider_idempotency_key`를 같은 트랜잭션 또는 이어지는 마커 트랜잭션에서 커밋한다. 이후 외부 호출은 DB 트랜잭션 밖에서 이 값을 `Idempotency-Key` 헤더에 실어 발행한다.
3. 응답에 따라 `SUCCEEDED`·`FAILED`·`UNKNOWN`을 기록한다.
4. 유실 복구는 **같은 `provider_idempotency_key`로 재시도하는 것이 1차 수단**이다. 토스페이먼츠가 원 응답을 그대로 재생하므로(최대 15일 유효) 두 번째 승인·취소는 발생하지 않는다.
5. 그래도 판별이 안 되는 극히 드문 경우에만 조회를 보조 수단으로 쓴다 — `payment`·`payment_method`는 `GET /v1/payments/orders/{provider_order_id}`, `refund`는 결제 조회로 원 결제 상태를 확인한다. 판별되면 성공·실패로 확정하고, 그래도 안 되면 즉시 `REVIEW_REQUIRED`로 넘긴다(고정 폴링 일정 없음).
6. 원 mutation은 어떤 경우에도 재전송하지 않는다. 이 규칙은 자동구매·수동구매·가격제안·환불 넷 다 동일하다(SSAFY 시절처럼 경로별로 복구 수단이 갈리지 않는다).

**(2) SSAFY 금융망 경계 — `linked_account`(1원 인증)·`settlement`(판매자 정산 이체). `financial_operation` 마커 절차를 그대로 쓴다.**

> - `provider_request_id` is a GETIT-generated immutable UUID identifying one financial operation. `institution_tx_id` is the provider envelope ID sent on the original authorization and is never reused. Every history call uses a fresh provider-required institution transaction ID while carrying the provider's documented original-transaction lookup identifier. `provider_transaction_id` stores that returned identifier when found.
> - Every SSAFY-mediated call—account verification and settlement transfer—first creates a durable `financial_operation` marker. It stores owner, operation type, internal request ID, original-call institution transaction ID, start time, provider transaction ID, and status. After start, retry uses a verified provider lookup mechanism only.
> - Financial-operation transitions are `PREPARED → STARTED → SUCCEEDED|FAILED|UNKNOWN`, `UNKNOWN → SUCCEEDED|FAILED|REVIEW_REQUIRED`, and `REVIEW_REQUIRED → SUCCEEDED|FAILED` by an administrator. Only PREPARED may issue the original mutation; STARTED and later may only create a child lookup/retry operation permitted by the owner workflow.

1. 소유 도메인 행을 커밋한다.
2. `financial_operation`을 `PREPARED`로 커밋한다. `provider_request_id`(UUID)와 `institution_tx_id`(제공자 요구 형식의 **20자리 난수, 요청마다 새로 채번**)를 이때 배정한다. 원 mutation은 `parent_operation_id = NULL`이다.
3. `request_started_at`을 커밋해 `STARTED`로 만든 **직후에만** 외부 호출을 발행한다. 외부 호출은 DB 트랜잭션 밖이다.
4. 응답에 따라 `SUCCEEDED`·`FAILED`·`UNKNOWN`을 기록한다.
5. `STARTED` 이후 이 작업으로 할 수 있는 일은 **자식 작업 생성뿐**이다. 자식은 원 작업을 `parent_operation_id`로 참조하고 새 `institution_tx_id`와 자체 시작 마커를 쓴다. 허용되는 자식은 두 가지다.
   - 조회(`HISTORY_LOOKUP`)
   - 명확히 `FAILED`로 확정된 정산 이체의 재시도(새 `PREPARED` `ACCOUNT_TRANSFER`)
6. 원 작업은 어떤 경우에도 재전송하지 않는다. 반복 조회로도 판별할 수 없으면 `REVIEW_REQUIRED`로 보류하고 관리자가 해소한다.

**Header `userKey`는 호출마다 주체가 다르다.** 판매자 계좌를 대상으로 하는 호출(1원 송금·1원 송금 검증·예금주 조회)은 그 판매자의 `user.ssafy_user_key`를 쓰고, 출금 계좌가 플랫폼인 호출(정산 이체·정산 대사 조회)은 플랫폼 계정 키(설정값, ERD §5)를 쓴다. 판매자 키가 비어 있으면 계좌 연결 최초 호출에서 제공자 계정 생성으로 발급받아 채운다 — 돈이 움직이지 않고 조회로 언제든 같은 값을 회수할 수 있으므로 이 발급 경로는 `financial_operation` 마커를 쓰지 않는다(`ACC-BANK-002`, `docs/integrations/ssafy-card-payment-contract.md`).

`owner_type`은 `LINKED_ACCOUNT`·`SETTLEMENT` 두 개, `operation_type`은 `ACCOUNT_AUTH_OPEN`·`ACCOUNT_AUTH_CHECK`·`ACCOUNT_TRANSFER`·`HISTORY_LOOKUP` 네 개다. **결제수단·결제·환불은 이 테이블을 전혀 쓰지 않는다**(위 (1)). 카드 거래 취소에 대응하는 `financial_operation`도 없다 — 환불의 카드 취소는 `refund.provider_idempotency_key`로만 관리한다.

`institution_tx_id`는 항상 새로 채번하는 20자리 난수 형식이다. 날짜를 박아 넣는 형식은 쓰지 않는다. 중복은 제공자가 `H1007`로 거부하므로 같은 번호 재전송에 의한 이중 승인은 제공자 수준에서도 차단된다.

### 1.8 비노출 규칙 (Frozen Contracts 원문)

> - Provider raw payloads, full card numbers, CVC, institution credentials, and internal billing/subscription identifiers never appear in user-facing responses.

어떤 사용자·관리자 응답에도 나가지 않는 값이다.

| 값 | 위치 |
|---|---|
| 카드번호 전체·CVC·카드 비밀번호·생년월일(주민등록번호 앞자리) | 요청 본문으로만 받고 저장·응답·로그에 남기지 않는다(토스페이먼츠 결제위젯·빌링키 발급 API 요청 전용) |
| 빌링키 | `payment_method.billing_key` |
| 제공자 멱등키·주문 식별자·결제 키·취소 키 | `payment_method`·`payment`·`refund`의 `provider_idempotency_key`, `payment.provider_order_id`, `payment.provider_payment_key`, `refund.provider_cancel_key` |
| 기관거래고유번호·내부 요청 ID·제공자 거래 식별자(SSAFY 경계) | `linked_account`·`settlement`·`financial_operation`의 `institution_tx_id`, `provider_request_id`, `provider_transaction_id` |
| 제공자 사용자 키(SSAFY 경계) | `user.ssafy_user_key`. 판매자 귀속 호출의 Header에만 실린다. 플랫폼 계정 키는 설정값이며 역시 노출하지 않는다 |
| 대사 내부 축 | `payment.unknown_since` |
| 1원 인증 값 | `authText`(서비스 상수), `authCode`(사용자 입력) — 저장하지 않고 응답에도 넣지 않는다 |
| 제공자 원문 payload·응답코드 | 사용자 메시지는 GETIT 오류코드와 행동 안내로만 구성한다 |
| 해지 요청 시각 | `payment_method.revocation_requested_at`. 사용자에게는 파생 값 `revocation`(`NONE`·`DEFERRED`·`COMPLETED`)만 노출한다 |
| 파일 경로 | `dispute_evidence.file_path` |

관리자 응답에는 대사 근거로 `financial_operation.id`를 `operationRef`로 노출한다. 이 값은 관리자 콘솔이 서버 측에서 이력을 조회하는 데 쓰는 불투명 참조이며 제공자 식별자가 아니다.

### 1.9 필드명 매핑

JSON `camelCase`는 ERD `snake_case` 컬럼과 1:1로 대응한다(`maxUnitPrice` ↔ `max_unit_price`). 예외는 하나뿐이며 ERD §3.10이 정본으로 지정했다.

| JSON | 컬럼 | 비고 |
|---|---|---|
| `unitPrice`(주문) | `` `order`.price `` | 컬럼 정본은 `price`, API 표기는 `unitPrice` |
| `maskedNumber` | `payment_method.masked_number` | 마스킹 카드번호 |
| `maskedAccountNo` | `linked_account.account_no`의 마스킹 파생 | 원문 계좌번호는 노출하지 않는다 |

### 1.10 오류 응답

```json
{
  "code": "PAYMENT_METHOD_INVALID",
  "message": "자동결제 카드를 다시 확인해 주세요.",
  "fieldErrors": []
}
```

`fieldErrors`는 값 검증 실패에서만 채운다.

```json
{
  "code": "VALIDATION_FAILED",
  "message": "입력값을 확인해 주세요.",
  "fieldErrors": [
    { "field": "expiresAt", "code": "EXPIRES_AT_OUT_OF_RANGE", "message": "만료시각은 현재부터 24시간 이내이고 공연 마지막 회차 시작시각보다 앞서야 합니다." },
    { "field": "maxFrontNumber", "code": "FRONT_NUMBER_REQUIRES_SEAT_TYPE", "message": "앞번호 상한은 좌석유형을 선택했을 때만 입력할 수 있습니다." }
  ]
}
```

### 1.11 HTTP 상태 코드 규율 (Frozen Contracts 원문)

> - Error statuses: 400 malformed, 401 unauthenticated, 403 forbidden, 404 absent, 409 state/version/idempotency conflict, 422 domain validation, 429 throttled, 5xx server/provider failure.

| 코드 | 의미 | 이 명세에서의 판단 기준 |
|---|---|---|
| 200 | 성공 | 상태 변경·조회 성공 |
| 201 | 생성 | 새 행 생성(결제수단, 연결계좌, 에이전트, 주문) |
| 202 | 접수 | 카드 승인 응답이 불명확해 결과가 아직 확정되지 않음. 202를 반환하는 두 경로(수동구매·제안가 결제)는 §4.3에 따라 같은 결과 트랜잭션에서 `REVIEW_REQUIRED`까지 전이하므로 응답 스냅샷은 `paymentState = UNDER_REVIEW`다 |
| 400 | 형식 오류 | JSON 파싱 실패, 필수 헤더 누락, 커서 해석 실패 |
| 401 | 미인증 | 토큰 없음·만료 |
| 403 | 권한 없음 | 역할 불일치(`USER`의 `/api/admin/**` 접근), 소유 조건 불일치(타인 소유 리소스에 대한 행위) |
| 404 | 부재 | 누구에게도 존재하지 않는 리소스, **존재하지 않는 기능**(부분 구매, 에이전트 일시정지, 권한 승격) |
| 409 | 상태·version·멱등 충돌 | 상태 전이 불가, `version` 불일치, 멱등키 재사용, 행 잠금 경쟁 패배 |
| 422 | 도메인 검증 실패 | 값·범위·조합 위반, 제공자의 명확한 거절(한도 초과 등) |
| 429 | 제한 초과 | 인증 시도·알림 발송 등 호출 제한 |
| 503 | 제공자 실패·미확정 | 제공자 연결 실패(`PROVIDER_UNAVAILABLE`), 결과 판별 불가(`PROVIDER_RESULT_UNKNOWN`) |
| 500 | 서버 오류 | 그 외 서버 실패 |

**규율 네 줄.** 없는 리소스와 없는 기능은 404다. 타인 소유 리소스에 대한 행위와 역할 불일치는 403이다. 상태·version·멱등 충돌은 409다. 값·도메인 위반은 422다. 이 네 줄로 판단이 갈리지 않는 오류는 이 명세에 존재하지 않는다.

에이전트 관련 두 코드는 다음과 같이 고정한다.

- `PAYMENT_PENDING` 또는 종결 상태의 에이전트를 수정·연장·취소하려 하면 `409 AGENT_NOT_MUTABLE`(AP-REG-005).
- 재생성이 허용되지 않는 상태(`ACTIVE`, `PAYMENT_PENDING`, `DONE`)를 원본으로 재생성하려 하면 `409 AGENT_NOT_RECREATABLE`(AP-REG-007).
- 같은 공연에 이미 진행 중(`ACTIVE`·`PAYMENT_PENDING`)인 본인 에이전트가 있는데 등록·재생성하면 `409 AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE`(AP-REG-010). 값이 틀린 것이 아니라 지금 상태와 부딪친 것이라 422가 아니다.

### 1.12 공통 오류코드

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `MALFORMED_REQUEST` | 본문·파라미터 형식 오류 |
| 400 | `IDEMPOTENCY_KEY_REQUIRED` | 필수 `Idempotency-Key` 누락 |
| 400 | `VERSION_REQUIRED` | 필수 `version` 누락 |
| 401 | `UNAUTHENTICATED` | 인증 실패 |
| 403 | `FORBIDDEN` | 역할 불일치 또는 소유 조건 불일치 |
| 409 | `VERSION_CONFLICT` | `version` 불일치 |
| 409 | `IDEMPOTENCY_KEY_REUSED` | 같은 키·다른 지문 |
| 409 | `IDEMPOTENCY_REQUEST_IN_PROGRESS` | 같은 키의 요청이 처리 중 |
| 422 | `VALIDATION_FAILED` | 값 검증 실패(`fieldErrors` 채움) |
| 429 | `RATE_LIMITED` | 호출 제한 초과 |
| 503 | `PROVIDER_UNAVAILABLE` | 제공자 연결·응답 실패이며 원 요청 미도달이 확인됨 |
| 503 | `PROVIDER_RESULT_UNKNOWN` | 결과 판별 불가. 마커가 남아 있고 이후 복구는 조회 전용 |
| 500 | `INTERNAL_ERROR` | 그 외 |

### 1.13 상태 노출 매핑

내부 상태를 사용자·관리자에게 어떤 이름으로, 어떤 필드와 함께, 어떤 다음 행동과 함께 보여주는지 고정한다. "허용 다음 행동"에 없는 조작은 이 API에 존재하지 않는다.

| 리소스 | 내부 상태 | 노출 상태 | 노출 필드 | 허용 다음 행동 | 행동 주체 |
|---|---|---|---|---|---|
| `payment_method` | `ACTIVE` (`revocation_requested_at` NULL) | `ACTIVE` / `revocation: NONE` | §2.1 정본 표현(`id`, `issuerCode`, `cardType`, `maskedNumber`, `alias`, `status`, `version`, `revocation`) | 카드 교체(PATCH), 해지(DELETE), 에이전트에서 선택 | 소유 구매자 |
| `payment_method` | `ACTIVE` (`revocation_requested_at` non-null) | `ACTIVE` / `revocation: DEFERRED` | 위와 동일 | 없음(해지 마무리 대기). 새 에이전트 선택 불가 | 내부 |
| `payment_method` | `REVOKED` | `REVOKED` / `revocation: COMPLETED` | 위와 동일 | 없음(재등록은 새 행) | — |
| `linked_account` | `verified_at` NULL | `verified: false` | `id`, `bankCode`, `maskedAccountNo`, `holderName`, `verified` | 1원 인증코드 제출 | 소유자 |
| `linked_account` | `verified_at` non-null | `verified: true` | 위 + `verifiedAt` | 없음(정산 수취 계좌로만 사용 — 환불은 카드 취소) | 내부 |
| `agent` | `ACTIVE` | `ACTIVE` | 조건 전체, `status`, `version`, `createdAt`, `expiresAt` | 수정, 연장, 취소 | 소유 구매자 |
| `agent` | `PAYMENT_PENDING` | `PAYMENT_PENDING` | 위 + `payment.state` | 조회만 | — |
| `agent` | `DONE` | `DONE` | 위 + `orderId` | 주문 상세 조회, 목록에서 숨김 | 소유 구매자 |
| `agent` | `PAYMENT_FAILED` | `PAYMENT_FAILED` | 위 + `payment.state = FAILED` | 재생성, 목록에서 숨김 | 소유 구매자 |
| `agent` | `PAYMENT_METHOD_INVALID` | `PAYMENT_METHOD_INVALID` | 위 | 다른 카드로 재생성, 목록에서 숨김 | 소유 구매자 |
| `agent` | `CANCELLED` | `CANCELLED` | 위 | 재생성, 목록에서 숨김 | 소유 구매자 |
| `agent` | `EXPIRED` | `EXPIRED` | 위 | 재생성, 목록에서 숨김 | 소유 구매자 |
| `listing` | `AVAILABLE` | `AVAILABLE` | 매물 공개 필드, `version` | 구매, 가격제안 | 구매자 |
| `listing` | `RESERVED` | `RESERVED` | 위 | 예약 구매자만 제안가 결제 | 예약 구매자 |
| `listing` | `PAYMENT_PENDING` | `PAYMENT_PENDING` | 위 | 없음 | — |
| `listing` | `SUSPENDED_BY_POLICY` | `SUSPENDED_BY_POLICY` | 위 | 임시 정지 종료 후 판매자 수동 재활성화(범위 밖 엔드포인트) | 판매자 |
| `listing` | `SOLD` | `SOLD` | 위 | 없음 | — |
| `payment` | `REQUESTED` | `AWAITING_RESULT` | `id`, 금액 4종, `listingId`, `agentId`, `orderId`, `createdAt` | 없음(결과 대기) | — |
| `payment` | `UNKNOWN` | `AWAITING_RESULT` | 위 | 없음(내부 대사 진행) | 내부 |
| `payment` | `REVIEW_REQUIRED` | `UNDER_REVIEW` | 위 | 관리자 대사 | `ADMIN` |
| `payment` | `SUCCEEDED` | `PAID` | 위 + `orderId` | 주문 흐름으로 이동 | 구매자 |
| `payment` | `FAILED` | `FAILED` | 위 | 에이전트 재생성 또는 재구매 | 구매자 |
| `payment` | `CANCELLED` | `OFFSET_BY_REFUND` | 위 + `refund.state` | 없음 | — |
| `` `order` `` | `PAID` | `PAID` | 주문 필드 전체, `version`, `autoConfirmAt` | 발송 표시(판매자), 수령 확인·분쟁(구매자), 취소(판매자). 구매확정은 `TICKET_SENT`부터 | 판매자·구매자 |
| `` `order` `` | `TICKET_SENT` | `TICKET_SENT` | 위 | 구매확정·분쟁(구매자) | 구매자 |
| `` `order` `` | `CONFIRMED` | `CONFIRMED` | 위 + `settlement.state` | 없음(종결) | — |
| `` `order` `` | `DISPUTED` | `DISPUTED` | 위 + `dispute` 요약 | 관리자 판정 | `ADMIN` |
| `` `order` `` | `REFUND_PENDING` | `REFUND_PENDING` | 위 + `refund.state` | 없음(이체 결과 대기) | 내부 |
| `` `order` `` | `CANCELLED` | `CANCELLED` | 위 + `refund.state` | 없음(종결) | — |
| `` `order` `` | `REFUNDED` | `REFUNDED` | 위 + `refund.state` | 없음(종결) | — |
| `settlement` | `REQUESTED` | `REQUESTED` | `id`, `amount`, `state`, `createdAt` | 계좌 연결·인증(판매자) | 판매자 |
| `settlement` | `UNKNOWN` | `AWAITING_RESULT` | 위 | 없음(내부 대사) | 내부 |
| `settlement` | `SUCCEEDED` | `SUCCEEDED` | 위 + `completedAt` | 없음 | — |
| `settlement` | `FAILED` | `FAILED` | 위 | 계좌 수정 후 재시도(내부 새 작업). 플랫폼측 실패는 복구 서비스가 자동 재시도 | 판매자 또는 정산·환불 복구 서비스 |
| `settlement` | `REVIEW_REQUIRED` | `UNDER_REVIEW` | 위 + `operationRef`(ADMIN) | 관리자 대사 | `ADMIN` |
| `refund` | `REQUESTED` | `REQUESTED` | `id`, `amount`, `state`, `cause` | 없음(카드 취소 진행 대기) | 내부 |
| `refund` | `UNKNOWN` | `AWAITING_RESULT` | 위 | 없음(내부 대사) | 내부 |
| `refund` | `SUCCEEDED` | `SUCCEEDED` | 위 + `completedAt` | 없음 | — |
| `refund` | `FAILED` | `FAILED` | 위 | 관리자가 취소 거절 사유 확인 후 재시도(새 `provider_idempotency_key`, `POST /api/admin/refunds/{refundId}/retry`) | 관리자 |
| `refund` | `REVIEW_REQUIRED` | `UNDER_REVIEW` | 위 | 관리자 대사 | `ADMIN` |
| `cancellation_penalty` | `REVIEW_REQUIRED` | `UNDER_REVIEW` | §5 확인 대기 페널티 목록의 필드(ADMIN) | 관리자 대사 | `ADMIN` |
| `financial_operation` | `PREPARED`·`STARTED`·`UNKNOWN` | 노출하지 않음 | — | 내부 복구 | 내부 |
| `financial_operation` | `REVIEW_REQUIRED` | `UNDER_REVIEW`(ADMIN) | `operationRef`, `ownerType`, `operationType`, `status`, `createdAt`, `updatedAt` | 관리자 대사 | `ADMIN` |
| `financial_operation` | `SUCCEEDED`·`FAILED` | `SUCCEEDED`·`FAILED`(ADMIN) | 위 | 없음 | — |
| `user.seller_status` | `ACTIVE` | `ACTIVE` | `sellerStatus` | 매물 등록·활성화 가능 | 판매자 |
| `user.seller_status` | `TEMPORARILY_SUSPENDED` | `TEMPORARILY_SUSPENDED` | `sellerStatus`, `sellSuspendedUntil`(본인) | 구매·이행·채팅·분쟁 대응만 | 판매자 |
| `user.seller_status` | `PERMANENTLY_SUSPENDED` | `PERMANENTLY_SUSPENDED` | `sellerStatus` | 판매 불가(종결) | — |

`payment`·`settlement`·`refund`의 `UNKNOWN`은 사용자에게 `AWAITING_RESULT`으로만 보인다. 내부 대사 단계를 사용자 화면 상태로 만들지 않기 위한 규칙이며, 카드 승인 불명확 시 `listing`과 `agent`가 `PAYMENT_PENDING`에 남는 동결 규칙과 일관된다.

---

## 2. 결제수단·연결계좌 API

이 절의 모든 제공자 변경 엔드포인트는 §1.7을 따르고 `Idempotency-Key`를 요구한다. 결제수단(카드) 쪽은 `docs/integrations/toss-payments-contract.md`(VERDICT PASS)에 문서화된 필드만 사용하고, 연결계좌(1원 인증) 쪽은 그대로 `docs/integrations/ssafy-card-payment-contract.md`(VERDICT PASS)를 따른다. 어느 쪽 제공자 원문 값도 사용자 응답에 나가지 않는다.

**공통 소유 조건**: `payment_method.user_id = :authUserId`, `linked_account.user_id = :authUserId`. 불일치는 403 `FORBIDDEN`이고, 어느 사용자에게도 없는 식별자는 404다.

**2026-09-01 개정: 결제수단은 이제 구매자 전용이 아니다.** 구매자는 자동구매 승인용으로, 판매자는 취소 시 페널티 청구용으로 같은 결제수단을 등록한다(`ESCROW-PT-001`, `listing-api.md`의 `LIST-REG-007`). 등록·조회·수정·해지 절차는 두 역할에서 동일하며, 이 절이 정의하는 엔드포인트도 늘지 않는다 — 한 사람이 구매자·판매자 역할을 동시에 가질 수 있으므로 같은 `payment_method` 행을 두 목적으로 함께 쓸 수 있다.

### 2.1 정본 결제수단 표현

등록·목록·수정·해지 응답과 §1.13의 노출 필드는 **아래 여덟 필드로 고정한다.** 다른 필드를 더하지 않는다.

```json
{
  "id": 7,
  "issuerCode": "41",
  "cardType": "신용",
  "maskedNumber": "100576******8098",
  "alias": "신한 자동결제",
  "status": "ACTIVE",
  "version": 0,
  "revocation": "NONE"
}
```

| 필드 | 설명 |
|---|---|
| `id`·`issuerCode`·`maskedNumber`·`alias`·`status` | 브리프가 고정한 다섯 개의 노출 필드. `maskedNumber`는 빌링키 발급 응답의 마스킹 카드번호 값 |
| `issuerCode` | **제공자가 준 값이다.** 토스 빌링 응답 `card.issuerCode`를 그대로 보관한다(`41`·`11`). 값 목록의 정본은 토스 기관 코드 문서이며 우리가 정하지 않는다. **숫자로 단정하지 않는다** — 우리카드(우리 매입)는 `W1`이다. 등록 확정 전과 발급이 거절된 행은 `UNKNOWN`이다 |
| `cardType` | 제공자가 준 `card.cardType`. `신용`·`체크`·`기프트` 중 하나이며 **한글 그대로다**. 확정 전에는 `null` |
| `version` | 동시성 토큰. `PATCH`·`DELETE`가 요구하므로 클라이언트가 읽을 수 있어야 한다 |
| `revocation` | `revocation_requested_at`에서 파생한 `NONE`·`DEFERRED`·`COMPLETED`. 원 시각은 노출하지 않는다 |

**에이전트가 이 결제수단을 선택할 수 있는 조건은 `status = ACTIVE AND revocation = NONE`이다.** 이 노출 조건은 내부 불변식 `status = 'ACTIVE' AND billing_key IS NOT NULL AND revocation_requested_at IS NULL`과 정확히 대응한다(`billing_key IS NOT NULL`이 등록 확정 전 창구간을, `revocation_requested_at IS NULL`이 `revocation = DEFERRED`를 배제한다. ERD §3.5·§4.5·§5.2·§5.7). 별도 파생 플래그를 두지 않는다. `billingKey`·`providerIdempotencyKey`·`revocationRequestedAt`과 제공자 원문은 어떤 응답에도 없다.

해지 응답만 이 표현에 `terminatedAgentIds`·`deferredAgentIds` 두 필드를 더한다(그 호출의 결과 보고이며 리소스 표현의 일부가 아니다).

### POST /api/payment-methods/automatic

자동결제 카드를 토스페이먼츠 빌링키로 등록한다.

- **액터**: `USER`(구매자)
- **소유 조건**: 생성 결과는 인증 사용자 소유로 고정한다. 다른 사용자를 지정하는 파라미터는 없다.
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `CREATE:/api/payment-methods/automatic`)
- **`version`**: 없음(새 행은 `version = 0`)

요청

```json
{
  "cardNumber": "1005760000008096",
  "cardExpirationYear": "28",
  "cardExpirationMonth": "07",
  "cardPassword": "12",
  "customerIdentityNumber": "960101",
  "alias": "신한 자동결제"
}
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `cardNumber` | Y | 숫자 16자리이고 Luhn 체크섬(ISO/IEC 7812)이 맞아야 한다. **저장하지 않고 응답·알림·로그에도 남기지 않는다.** 위반 시 422 `CARD_NUMBER_INVALID` |
| `cardExpirationYear`/`cardExpirationMonth` | Y | 각 2자리이고 월은 `01`–`12`다. `YY`는 2000년대로 읽는다. 오늘이 속한 달보다 앞서면 422 `CARD_EXPIRED`. 저장하지 않는다 |
| `cardPassword` | Y | 카드 비밀번호 앞 2자리. 저장하지 않는다 |
| `customerIdentityNumber` | Y | 생년월일 6자리 또는 사업자등록번호 10자리. 저장하지 않는다 |
| `alias` | Y | 1–30자. 사용자 지정 별칭 |

**카드사는 요청으로 받지 않는다.** 카드번호를 검증한 제공자가 응답으로 알려주므로 사용자의 자기 신고를 믿을 이유가 없다. 스키마에 없는 필드는 400이므로 `issuerCode`를 실으면 `MALFORMED_REQUEST`다(escrow-order-requirements.md §1.2 (a)).

응답 `201 Created`

```json
{
  "id": 7,
  "issuerCode": "41",
  "cardType": "신용",
  "maskedNumber": "100576******8098",
  "alias": "신한 자동결제",
  "status": "ACTIVE",
  "version": 0,
  "revocation": "NONE"
}
```

§2.1의 정본 표현 그대로다.

부수 효과와 순서

토스페이먼츠 빌링키 발급은 `POST /v1/billing/authorizations/card` **단일 호출**로 끝난다. SSAFY 시절의 "서비스 생성 → 구독 등록" 2단계 복합 작업과 그 조회 기반 복구, `financial_operation` 마커 자체가 필요 없다(`docs/integrations/toss-payments-contract.md`).

1. `payment_method` 행을 `status = 'ACTIVE'`, `billing_key = NULL`로 커밋한다. 이 시점에는 아직 에이전트가 선택할 수 없다(§3.5).
2. `provider_idempotency_key`를 같은 트랜잭션에서 커밋한다.
3. DB 트랜잭션 밖에서 `POST /v1/billing/authorizations/card(customerKey, cardNumber, cardExpirationYear, cardExpirationMonth, cardPassword, customerIdentityNumber)`를 이 키를 `Idempotency-Key` 헤더에 실어 한 번 호출한다.
4. 성공하면 같은 트랜잭션에서 `billing_key`(응답 `billingKey`)와 `masked_number`를 기록한다. **이 시점부터 에이전트가 이 결제수단을 선택할 수 있다**(`status = 'ACTIVE' AND billing_key IS NOT NULL AND revocation_requested_at IS NULL`).
5. 명확한 실패(카드 정보 불일치·한도 초과 등 제공자의 명확한 거절)는 `payment_method`를 `REVOKED`로 남겨 감사 흔적을 유지한다. 요구사항 §3에 없는 중간 상태를 만들지 않기 위한 처리다.
6. 등록 확정 시 알림과 발송 대기 항목을 트랜잭션 안에 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001).

유실 응답 복구

- 토스페이먼츠의 응답을 잃으면 `503 PROVIDER_RESULT_UNKNOWN`을 반환한다. 행은 `billing_key` 없이 `ACTIVE`로 남는다. 결제수단을 고르는 곳은 모두 `billing_key IS NOT NULL`을 요구하므로 이 행으로는 결제도, 매물 등록 자격도, 페널티 청구도 되지 않는다.
- 카드 원문을 저장하지 않으므로 서버가 스스로 다시 부르지 않는다. 회원이 다시 누르면 카드 정보를 새로 받아 **새 행과 새 `provider_idempotency_key`로 발급한다.** 503은 저장하지 않으므로 같은 `Idempotency-Key`로 다시 보내도 마찬가지다.
- 첫 발급이 사실은 성공했다면 쓰지 않는 빌링키 하나가 토스페이먼츠에 남는다. 발급은 돈을 움직이지 않으므로 청구는 없다.

**같은 카드의 중복 등록은 허용되며 무해하다.** GETIT은 카드번호를 저장하지 않으므로 **같은 카드인지 알 수 없고 알 필요도 없다.** 두 번 등록하면 서로 다른 빌링키 두 개가 생길 뿐이고, 각 결제수단은 독립적으로 승인·해지된다. 따라서 "이미 등록된 카드"를 뜻하는 오류는 이 엔드포인트에 존재하지 않는다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `IDEMPOTENCY_KEY_REQUIRED` | 멱등키 누락 |
| 409 | `IDEMPOTENCY_KEY_REUSED` | 같은 키·다른 지문 |
| 422 | `CARD_NUMBER_INVALID` | `cardNumber` 형식 또는 체크섬 위반 |
| 422 | `CARD_EXPIRED` | 유효기간이 이미 지났다. 제공자를 부르기 전에 판정한다 |
| 422 | `CARD_NOT_REGISTRABLE` | 제공자의 명확한 거절(카드 없음·소유자 불일치·비정상·만료), 또는 **빌링키는 발급됐지만 국내 승인이 되지 않는 해외 발급사 카드**(`issuerCode`가 `4V`·`4M`·`7A`·`6D`·`4J`·`3C`). 후자는 발급된 빌링키를 삭제하고 행을 `REVOKED`로 남긴다. 사용자 메시지는 "카드 정보를 확인해 주세요"이며 제공자 코드는 노출하지 않는다 |
| 422 | `VALIDATION_FAILED` | `alias` 등 값 검증 실패 |
| 503 | `PROVIDER_UNAVAILABLE` | 원 요청 미도달이 확인된 연결 실패 |
| 503 | `PROVIDER_RESULT_UNKNOWN` | 결과 판별 불가. 마커 유지, 재승인·재등록 없음 |

- **요구사항**: AP-REG-008, AP-NOTIFY-001, AP-NOTIFY-003

### GET /api/payment-methods

본인 결제수단 목록을 조회한다.

- **액터**: `USER`
- **소유 조건**: `payment_method.user_id = :authUserId`인 행만 반환한다.
- **헤더**: `Authorization` 필수
- **쿼리**: `status`(`ACTIVE`·`REVOKED`, 생략 시 전체), `cursor`, `limit`(기본 20, 최대 100)
- **정렬**: `created_at DESC, id DESC`

응답 `200 OK`

```json
{
  "items": [
    {
      "id": 7,
      "issuerCode": "41",
      "cardType": "신용",
      "maskedNumber": "100576******8098",
      "alias": "신한 자동결제",
      "status": "ACTIVE",
      "version": 0,
      "revocation": "NONE"
    },
    {
      "id": 4,
      "issuerCode": "11",
      "cardType": "체크",
      "maskedNumber": "552003******1177",
      "alias": "국민 예비",
      "status": "ACTIVE",
      "version": 2,
      "revocation": "DEFERRED"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

- 항목은 §2.1의 정본 표현이다. 두 번째 항목은 `revocation = DEFERRED`이므로 새 에이전트가 선택할 수 없다.
- 조회 전용이므로 제공자 호출과 `financial_operation`이 없다.

오류: 401 `UNAUTHENTICATED`, 400 `MALFORMED_REQUEST`(커서 해석 실패), 422 `VALIDATION_FAILED`(`limit > 100`).

- **요구사항**: AP-REG-001(등록 시 선택 가능 카드 확인), AP-REG-008

### PATCH /api/payment-methods/{paymentMethodId}

별칭을 수정하거나, 재발급된 카드로 새 빌링키를 발급받아 결제수단의 카드를 교체한다.

- **액터**: `USER`
- **소유 조건**: `payment_method.id = :paymentMethodId AND user_id = :authUserId`
- **헤더**: `Authorization` 필수. 카드 교체 요청(제공자 변경)은 `Idempotency-Key` 필수(스코프 `PAYMENT_METHOD:7`)
- **`version`**: 필수

요청(별칭만 — 제공자 호출 없음)

```json
{ "version": 0, "alias": "신한 자동구매용" }
```

요청(카드 교체 — 새 빌링키 발급)

```json
{
  "version": 0,
  "cardNumber": "1005760000009912",
  "cardExpirationYear": "29",
  "cardExpirationMonth": "03",
  "cardPassword": "34",
  "customerIdentityNumber": "960101"
}
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `version` | Y | 불일치 시 409 `VERSION_CONFLICT` |
| `alias` | N | 1–30자 |
| `cardNumber`·`cardExpirationYear`·`cardExpirationMonth`·`cardPassword`·`customerIdentityNumber` | N | 카드 교체 시 다섯 필드 모두 필수. **검증 규칙은 등록과 같다.** 저장하지 않는다. 포함되면 제공자 변경 호출이 발생한다 |

`alias`와 카드 교체 필드 다섯 개가 전부 없으면 422 `VALIDATION_FAILED`다.

응답 `200 OK`

```json
{
  "id": 7,
  "issuerCode": "41",
  "cardType": "신용",
  "maskedNumber": "100576******9911",
  "alias": "신한 자동구매용",
  "status": "ACTIVE",
  "version": 1,
  "revocation": "NONE"
}
```

§2.1의 정본 표현 그대로다.

상태·version 선행조건

- `status = 'ACTIVE'`여야 한다. `REVOKED`는 나가는 전이가 없으므로 409 `PAYMENT_METHOD_REVOKED`다.
- `revocation = 'DEFERRED'`(해지 지연 중)면 409 `PAYMENT_METHOD_REVOCATION_PENDING`이다.
- 카드 교체는 이 결제수단에 `REQUESTED`·`UNKNOWN` 결제가 없어야 한다. 있으면 409 `PAYMENT_IN_PROGRESS`다. 직렬화 불변식을 카드 교체가 깨뜨리지 못하게 하는 규칙이다(AP-PAY-002). 새 빌링키를 발급받는 사이 결제가 시작돼도 같은 409이며, 쓰던 카드를 그대로 두고 새 빌링키를 지운다.

부수 효과

- 별칭만 바꾸는 요청은 로컬 갱신 하나이며 `version`이 1 증가한다. 제공자 호출이 없다.
- **카드 교체는 기존 빌링키를 "수정"하는 제공자 API가 없다.** 새 `provider_idempotency_key`를 커밋하고 등록과 같은 `POST /v1/billing/authorizations/card`를 한 번 호출해 **새 빌링키를 발급받아** `billing_key`를 덮어쓴다. 성공 시 `masked_number`를 갱신하고 `version`을 1 증가시킨다. `payment_method.id`는 바뀌지 않으므로 이 결제수단을 참조하는 에이전트는 영향을 받지 않는다.

유실 응답 복구

- 토스페이먼츠의 응답을 잃으면 503 `PROVIDER_RESULT_UNKNOWN`을 반환하고 **쓰던 카드를 그대로 둔다.** 다시 요청하면 등록과 같이 새 키로 발급하며, 쓰지 않는 빌링키가 하나 남을 수 있다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 403 | `FORBIDDEN` | 타인 소유 결제수단 |
| 404 | `PAYMENT_METHOD_NOT_FOUND` | 어느 사용자에게도 없는 결제수단 |
| 409 | `VERSION_CONFLICT` | `version` 불일치 |
| 409 | `PAYMENT_METHOD_REVOKED` | 이미 해지됨 |
| 409 | `PAYMENT_METHOD_REVOCATION_PENDING` | 해지 지연 중 |
| 409 | `PAYMENT_IN_PROGRESS` | 같은 결제수단에 `REQUESTED`/`UNKNOWN` 결제 존재 |
| 409 | `IDEMPOTENCY_KEY_REUSED` | 같은 키·다른 지문 |
| 422 | `CARD_NUMBER_INVALID` / `CARD_EXPIRED` / `VALIDATION_FAILED` | 값 검증 실패. 등록과 같은 규칙이다 |
| 422 | `CARD_NOT_REGISTRABLE` | 제공자의 명확한 거절 |
| 503 | `PROVIDER_UNAVAILABLE` / `PROVIDER_RESULT_UNKNOWN` | 제공자 실패·미확정 |

- **요구사항**: AP-REG-008, AP-PAY-002(직렬화 불변식 보호)

### DELETE /api/payment-methods/{paymentMethodId}

자동결제 카드를 해지한다. 연결된 `ACTIVE` 에이전트는 즉시 종료하고, `PAYMENT_PENDING` 에이전트가 있으면 해지를 지연한다.

- **액터**: `USER`
- **소유 조건**: `payment_method.id = :paymentMethodId AND user_id = :authUserId`
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `PAYMENT_METHOD:7`)
- **쿼리**: `version` 필수(본문이 없는 메서드이므로 `?version=0`으로 보낸다)

요청 본문 없음. 예: `DELETE /api/payment-methods/7?version=0`

응답 `200 OK` — 즉시 해지된 경우

```json
{
  "id": 7,
  "issuerCode": "41",
  "cardType": "신용",
  "maskedNumber": "100576******8098",
  "alias": "신한 자동결제",
  "status": "REVOKED",
  "version": 1,
  "revocation": "COMPLETED",
  "terminatedAgentIds": [4821, 4830],
  "deferredAgentIds": []
}
```

응답 `200 OK` — `PAYMENT_PENDING` 에이전트 때문에 지연된 경우

```json
{
  "id": 7,
  "issuerCode": "41",
  "cardType": "신용",
  "maskedNumber": "100576******8098",
  "alias": "신한 자동결제",
  "status": "ACTIVE",
  "version": 1,
  "revocation": "DEFERRED",
  "terminatedAgentIds": [4821],
  "deferredAgentIds": [4835]
}
```

상태 선행조건

- `status = 'ACTIVE'`여야 한다. 이미 `REVOKED`면 409 `PAYMENT_METHOD_REVOKED`다.
- `version` 불일치는 409 `VERSION_CONFLICT`다.
- `revocation = 'DEFERRED'` 상태에서의 재요청은 같은 키·같은 지문이면 원 응답 재생, 다른 키면 409 `PAYMENT_METHOD_REVOCATION_PENDING`이다.
- 쓸 수 있는 마지막 카드이고 판매가 아직 끝나지 않았으면 409 `PAYMENT_METHOD_REQUIRED_FOR_SALE`이다. 무엇을 "끝나지 않은 판매"로 보는지는 `ESCROW-PT-001`이 정본이다. 카드 교체(PATCH)는 이 조건과 무관하게 된다.

부수 효과와 순서

1. 트랜잭션 1: 요청자의 활성 카드를 `id` 순서로 모두 잠그고(두 장을 동시에 해지해도 마지막 한 장은 남는다) `ix_agent_payment_method`로 참조 에이전트를 찾는다.
   - `ACTIVE` 에이전트는 **즉시** `PAYMENT_METHOD_INVALID`로 종료하고 각각 `version`을 1 증가시킨다(AP-REG-008).
   - `PAYMENT_PENDING` 에이전트가 하나라도 있으면 `revocation_requested_at = now`를 기록하고 `payment_method.status`는 `ACTIVE`로 유지한 채 `version`을 1 증가시킨다. **이 시점부터 `revocation = DEFERRED`이므로 새 에이전트가 이 결제수단을 선택할 수 없다.** 제공자 해지 호출은 하지 않는다.
2. 지연이 아닌 경우: **`payment_method.status`를 먼저 `REVOKED`로 커밋한다.** 토스페이먼츠 빌링키 삭제 API의 재호출(이미 삭제된 빌링키 재삭제) 안전성은 확인되지 않았으므로(`docs/integrations/toss-payments-contract.md` — 원문 미확인), GETIT 쪽 상태를 먼저 확정해 그 호출의 성패와 무관하게 사용자 관점의 해지가 항상 성립하게 한다. 그 뒤 새 `provider_idempotency_key`로 빌링키 삭제 API를 한 번 호출한다.
3. 지연된 경우의 마무리는 **내부 트리거**다(§6.2). 30초마다 `ix_payment_method_revocation`을 훑어, `PAYMENT_PENDING` 에이전트가 모두 `DONE` 또는 `PAYMENT_FAILED`로 종결한 결제수단에 대해 2번 절차를 수행한다. `revocation_requested_at`이 영속되므로 서버 재시작 후에도 이어진다.
   - **승인 후 확정 불가로 보상 환불이 끝난 건도 이 조건을 만족시킨다.** 보상 환불이 `SUCCEEDED`가 되는 상쇄 트랜잭션이 에이전트를 `PAYMENT_PENDING → PAYMENT_FAILED`로 종결하므로(ERD §5.2 `보상 환불 복구 서비스` 행), 그 에이전트 때문에 지연되어 있던 해지도 같은 트리거로 마무리된다. 이 전이가 없으면 지연 해지는 영구히 완료되지 않는다.
4. 해지 확정 시 알림과 발송 대기 항목을 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001). 종료된 에이전트는 알림 본문에 개수로만 표기하고 제공자 식별자를 넣지 않는다.

유실 응답 복구(mutation 재전송 없음)

- **GETIT 쪽 `REVOKED`는 이미 확정되어 있으므로 사용자 응답은 영향받지 않는다.** 빌링키 삭제 호출이 실패하거나 응답이 유실되면 재시도하지 않고 로그로 남긴다(SEQ-12). 제공자 쪽에 빌링키가 남을 수 있지만 GETIT은 해지된 결제수단으로 승인을 내지 않는다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `VERSION_REQUIRED` | `version` 쿼리 누락 |
| 400 | `IDEMPOTENCY_KEY_REQUIRED` | 멱등키 누락 |
| 403 | `FORBIDDEN` | 타인 소유 결제수단 |
| 404 | `PAYMENT_METHOD_NOT_FOUND` | 어느 사용자에게도 없는 결제수단 |
| 409 | `VERSION_CONFLICT` | `version` 불일치 |
| 409 | `PAYMENT_METHOD_REVOKED` | 이미 해지됨 |
| 409 | `PAYMENT_METHOD_REVOCATION_PENDING` | 다른 키로 지연 해지 재요청 |
| 409 | `PAYMENT_METHOD_REQUIRED_FOR_SALE` | 끝나지 않은 판매가 있는 판매자의 마지막 카드 |
| 409 | `IDEMPOTENCY_KEY_REUSED` | 같은 키·다른 지문 |

빌링키 삭제 호출의 실패·미확정은 이 엔드포인트의 HTTP 응답에 영향을 주지 않는다 — `payment_method.status`가 이미 `REVOKED`로 커밋된 뒤에 호출하기 때문이다(감사 로그 수준으로만 남긴다).

- **요구사항**: AP-REG-008, AP-REG-005(진행 중 결제 보호), AP-NOTIFY-001, ESCROW-PT-001(마지막 카드)

### POST /api/linked-accounts

입금 계좌를 연결하고 1원 인증을 시작한다. **판매자 정산 수취 전용이다** — 환불은 카드 결제 취소로 처리하므로 구매자는 이 엔드포인트를 쓸 필요가 없다(`AP-PAY-011`).

- **액터**: `USER`(판매자·구매자 공용)
- **소유 조건**: 생성 결과는 인증 사용자 소유로 고정한다.
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `CREATE:/api/linked-accounts`)
- **`version`**: 없음(`linked_account`는 `version`을 두지 않는다 — 인증 후 값이 바뀌지 않고 연결·해지만 있다)

요청

```json
{
  "bankCode": "001",
  "accountNo": "0016174648358792",
  "holderName": "김구매"
}
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `bankCode` | Y | 3자 숫자. 제공자 예금주 조회 응답 `bankCode`와 다르면 그 응답값을 저장한다 — 사용자 입력은 조회 대상 확인용이다 |
| `accountNo` | Y | 최대 16자 숫자. 같은 사용자가 이미 **인증한** 계좌번호면 409(`ux_linked_account_user_no`). 인증되지 않은 같은 번호는 아래 부수 효과 2대로 그 행에서 1원 인증을 다시 시작한다 |
| `holderName` | Y | 1–60자. **저장값은 이 입력이 아니라 예금주 조회 응답 `userName`이다**(`AC-ACC-BANK-002`). 불일치는 거부 사유가 아니며 응답에는 조회된 값이 나간다 |

응답 `201 Created`

```json
{
  "id": 12,
  "bankCode": "001",
  "maskedAccountNo": "001617******8792",
  "holderName": "김구매",
  "verified": false,
  "verifiedAt": null,
  "purpose": ["SETTLEMENT"]
}
```

노출은 마스킹 계좌 정보와 인증 상태뿐이다. **인증코드(`authCode`), 서비스 인증 문구(`authText`), 기관 인증정보, 제공자 원문 payload는 응답·알림·로그에 넣지 않는다.**

부수 효과와 순서

1. 인증 사용자의 `user.ssafy_user_key`가 NULL이면 제공자 계정 생성(`POST /member`, 요청은 `apiKey`와 사용자 이메일뿐)으로 발급받아 커밋한다. `E4002`(이미 존재하는 ID)면 계정 조회(`POST /member/search`)로 같은 값을 회수해 커밋한다. **이 단계는 `financial_operation` 마커를 쓰지 않는다** — 돈이 움직이지 않고 조회로 언제든 같은 값을 얻으므로 재시도가 안전하다(§1.7 (2), `ACC-BANK-002`).
2. `linked_account` 행을 `verified_at = NULL`로 커밋한다. 이 상태에서는 정산 이체 대상이 아니다. (환불은 카드 결제 취소라 이 테이블과 무관하다 — `AP-PAY-011`)
   - **같은 번호의 인증되지 않은 행이 있으면 새로 만들지 않고 그 행을 쓴다**(응답 `201`, 같은 `id`). 코드가 만료·폐기됐을 때와 교체로 인증이 풀린 옛 계좌로 되돌릴 때의 복구가 이 재연결이다(`ACC-BANK-003`). 새 행은 `ux_linked_account_user_no`에 막힌다. 같은 번호를 동시에 두 번 처음 연결하면 늦은 쪽이 409 `LINKED_ACCOUNT_DUPLICATE`다.
3. 예금주 조회(`inquireDemandDepositAccountHolderName`)로 `holder_name`·`bank_code`를 확보해 커밋한다. 조회이므로 마커 없이 호출하며, 제공자가 계좌를 거절하면 422 `ACCOUNT_NOT_VERIFIABLE`이다.
4. `financial_operation(owner_type = LINKED_ACCOUNT, operation_type = ACCOUNT_AUTH_OPEN, parent = NULL)`을 `PREPARED → STARTED`로 커밋한 뒤 `openAccountAuth(accountNo, authText)`를 한 번 호출한다. 세 호출 모두 Header `userKey`는 이 판매자의 키다.
5. 사용자는 계좌 거래내역에 표시된 인증코드를 확인해 `POST /api/linked-accounts/{linkedAccountId}/verify`로 제출한다.
6. 유실 응답 복구: 원 작업을 부모로 하는 새 `PREPARED` `ACCOUNT_AUTH_CHECK` 자식 작업으로 판별한다. `A1086`(발급 기록 없음)은 원 요청 미도달, `A1087`(만료)·`A1088`(코드 불일치)은 도달을 뜻한다. 송금을 반복하지 않고 판별할 수 있다. 판별 불가면 `UNKNOWN`으로 남기고 503 `PROVIDER_RESULT_UNKNOWN`을 반환한다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `IDEMPOTENCY_KEY_REQUIRED` | 멱등키 누락 |
| 409 | `LINKED_ACCOUNT_DUPLICATE` | 같은 사용자가 이미 인증한 계좌번호, 또는 같은 번호의 첫 연결이 동시에 두 번 들어옴 |
| 409 | `IDEMPOTENCY_KEY_REUSED` | 같은 키·다른 지문 |
| 422 | `ACCOUNT_NUMBER_INVALID` / `VALIDATION_FAILED` | 값 검증 실패 |
| 422 | `ACCOUNT_NOT_VERIFIABLE` | 제공자의 명확한 거절(존재하지 않는 계좌 등) |
| 429 | `RATE_LIMITED` | 1원 인증 시도 제한 초과 |
| 503 | `PROVIDER_UNAVAILABLE` / `PROVIDER_RESULT_UNKNOWN` | 제공자 실패·미확정 |

- **요구사항**: AP-REG-008(계좌 인증 마커), AP-ORDER-004(정산 수취 계좌)

### POST /api/linked-accounts/{linkedAccountId}/verify

1원 인증코드를 검증해 계좌를 인증 완료 상태로 만든다.

- **액터**: `USER`
- **소유 조건**: `linked_account.id = :linkedAccountId AND user_id = :authUserId`
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `LINKED_ACCOUNT:12`)
- **`version`**: 없음

요청

```json
{ "authCode": "7412" }
```

`authCode`는 4자 숫자이며 **저장하지 않는다.** 검증 후 즉시 폐기한다.

응답 `200 OK`

```json
{
  "id": 12,
  "bankCode": "001",
  "maskedAccountNo": "001617******8792",
  "holderName": "김구매",
  "verified": true,
  "verifiedAt": "2026-08-26T18:03:11+09:00",
  "purpose": ["SETTLEMENT"]
}
```

상태 선행조건

- `verified_at IS NULL`이어야 한다. 이미 인증된 계좌는 409 `LINKED_ACCOUNT_ALREADY_VERIFIED`다.
- 인증 개시 작업(`ACCOUNT_AUTH_OPEN`)이 존재해야 한다. 없으면 409 `ACCOUNT_AUTH_NOT_ISSUED`다. 다시 연결해 여러 개면 가장 최근 것이 기준이다.
- 그 개시 작업을 부모로 둔 실패한 `ACCOUNT_AUTH_CHECK`가 5건이면 429 `RATE_LIMITED`다(`ACC-BANK-003`). 횟수는 코드마다 센다 — 다시 연결해 새 코드를 받으면 0부터다.

부수 효과와 순서

1. `financial_operation(LINKED_ACCOUNT, ACCOUNT_AUTH_CHECK, parent = 원 ACCOUNT_AUTH_OPEN 작업)`을 `PREPARED → STARTED`로 커밋한 뒤 `checkAuthCode(accountNo, authText, authCode)`를 호출한다. Header `userKey`는 이 판매자의 `user.ssafy_user_key`다.
   - **`Header.responseCode`만으로 성공을 판정하지 않는다.** `checkAuthCode`는 정상 응답(`H0000`)에도 `REC.status`가 `SUCCESS`\|`FAIL`로 갈린다. 두 값을 함께 보고 `SUCCEEDED`\|`FAILED`를 정한다. `H0000` + `FAIL`은 성공이 아니며 `verified_at`을 쓰지 않는다.
2. 성공하면 `verified_at = now`를 커밋한다. 이 계좌는 그 순간부터 정산 이체 대상이다. 매물 등록이 이미 인증 계좌를 전제하므로(`LIST-REG-007`) 이 시점에 계좌를 기다리는 보류 중인 정산은 없다(2026-09-01 개정 — `POST /api/listings`가 등록 시점에 미리 막는다).
3. 알림은 결과 트랜잭션 안에 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001).

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 403 | `FORBIDDEN` | 타인 소유 연결계좌 |
| 404 | `LINKED_ACCOUNT_NOT_FOUND` | 어느 사용자에게도 없는 연결계좌 |
| 409 | `LINKED_ACCOUNT_ALREADY_VERIFIED` | 이미 인증됨 |
| 409 | `ACCOUNT_AUTH_NOT_ISSUED` | 인증 개시 기록 없음(`A1086`) |
| 409 | `ACCOUNT_AUTH_EXPIRED` | 인증코드 만료(`A1087`). 계좌를 다시 연결해 인증을 재개시한다 |
| 409 | `IDEMPOTENCY_KEY_REUSED` | 같은 키·다른 지문 |
| 422 | `AUTH_CODE_MISMATCH` | 인증코드 불일치(`A1088`) |
| 422 | `VALIDATION_FAILED` | 인증코드 형식 부적합. 서버가 4자 숫자 검증에서 먼저 잡으므로 제공자 `A1090`은 정상 경로에서 발생하지 않는다 |
| 429 | `RATE_LIMITED` | 그 코드에 5회 실패해 폐기됨(`ACC-BANK-003`). 계좌를 다시 연결하면 새 코드를 받는다 |
| 503 | `PROVIDER_UNAVAILABLE` / `PROVIDER_RESULT_UNKNOWN` | 제공자 실패·미확정 |

- **요구사항**: AP-REG-008, AP-NOTIFY-001

---

## 3. 자동구매 에이전트 API

에이전트는 데이터 한 줄이며 스레드·큐를 갖지 않는다. 이 절의 엔드포인트는 그 한 줄의 조건과 상태를 다루고, 매칭 실행 자체는 내부 트리거다(§6.2).

**공통 소유 조건**: `agent.user_id = :authUserId`. 불일치는 403 `FORBIDDEN`이고, 어느 사용자에게도 없는 `agentId`는 404 `AGENT_NOT_FOUND`다.

### 3.1 에이전트 표현

```json
{
  "id": 4821,
  "status": "ACTIVE",
  "version": 0,
  "performanceId": 101,
  "sessionId": null,
  "maxUnitPrice": 120000,
  "quantity": 2,
  "paymentMethodId": 7,
  "paymentMethod": {
    "id": 7,
    "alias": "신한 자동결제",
    "maskedNumber": "100576******8098",
    "status": "ACTIVE"
  },
  "seatType": "RESERVED",
  "seatGrades": ["VIP"],
  "minFloor": 1,
  "maxFloor": 1,
  "zones": ["A"],
  "minRowNo": 3,
  "maxRowNo": 12,
  "minFrontNumber": 5,
  "maxFrontNumber": 15,
  "adjacentOnly": true,
  "deliveryMethods": ["PIN", "ONSITE"],
  "minSellerReviewScore": 4.0,
  "expiresAt": "2026-08-26T18:00:00+09:00",
  "createdAt": "2026-08-26T15:12:44+09:00",
  "orderId": null,
  "payment": null
}
```

- 복수 선택 조건 `seatGrades`·`zones`·`deliveryMethods`는 **절대 `null`이 아니다.** `[]`가 제한 없음이고 비어 있지 않은 배열은 그중 하나 일치다.
- `sessionId`·`seatType`·`minFloor`·`maxFloor`·`minRowNo`·`maxRowNo`·`minFrontNumber`·`maxFrontNumber`·`minSellerReviewScore`의 `null`과 `adjacentOnly = false`가 제한 없음이다.
- `orderId`는 `status = DONE`일 때만 non-null이다. `payment`는 결제가 시작된 뒤 §1.13의 사용자 노출 상태(`AWAITING_RESULT`·`UNDER_REVIEW`·`PAID`·`FAILED`·`OFFSET_BY_REFUND`)로 채워진다.
- `createdAt`은 우선순위 축이다. 수정·연장은 이 값을 현재 시각으로 갱신해 대기열 뒤로 이동시킨다(AP-REG-004).
- `recreated`는 이 에이전트를 원본으로 한 재생성본이 있는지다(AP-REG-007, `ux_agent_source`). 목록·상세·생성 응답 모두에 싣는다. 재생성본이 목록에서 숨겨졌거나(AP-REG-011) 다른 페이지에 있어도 참이므로, 화면은 목록의 `sourceAgentId`로 짐작하지 않고 이 값을 본다.
- 목록에서 숨긴 여부(`agent.hidden_at`)는 싣지 않는다. 숨긴 에이전트는 목록에 나오지 않을 뿐 상세는 그대로 조회된다.

### 3.2 공통 도메인 검증

아래 검증은 생성·수정·연장·재생성에 동일하게 적용한다. 위반은 `422 VALIDATION_FAILED`이며 `fieldErrors`에 개별 코드를 담는다.

| `fieldErrors[].code` | 규칙 | 근거 |
|---|---|---|
| `PERFORMANCE_NOT_FOUND` | `performanceId`가 존재해야 한다 | AP-REG-001 |
| `SESSION_NOT_IN_PERFORMANCE` | `sessionId`는 해당 공연의 회차여야 한다 | ERD §3.8 |
| `SESSION_ALREADY_STARTED` | `sessionId`를 지목했으면 그 회차의 시작 시각이 처리 시점보다 미래여야 한다. 시작한 회차의 매물은 판매에서 내려가므로(`LIST-STATE-008`) 그 자동구매는 아무것도 잡지 못한 채 공연당 한 자리를 차지한다. 판매 등록의 같은 이름 검증(`PERF-SESSION-007`)과 같은 기준이다 | AP-REG-003, AP-REG-010 |
| `MAX_UNIT_PRICE_INVALID` | `maxUnitPrice`는 1,000원 이상 10,000,000원 이하의 정수 KRW이며 1,000원 단위다. `quantity >= 1`과 함께 **자동구매 승인 금액 `payment.total_amount >= 2`를 보장**한다(ERD §4.5). 이 하한이 §4.3의 1원 항목 제외 규칙을 성립시킨다 | AP-REG-001, AP-PAY-002 |
| `QUANTITY_INVALID` | `quantity`는 1 이상 20 이하 정수. 판매 매물의 등록 상한과 같아 이 범위 밖의 매칭 불가능한 조건은 저장하지 않는다 | AP-MATCH-007 |
| `SEAT_TYPE_INVALID` | `seatType`은 `RESERVED`·`STANDING`·`null` | 요구사항 §3.2 |
| `SEAT_GRADE_INVALID` | `seatGrades` 항목은 문자열이며 배열은 `null`이 아니다 | AP-MATCH-006 |
| `FLOOR_REQUIRES_RESERVED_SEAT_TYPE` | `minFloor`·`maxFloor`는 `seatType = RESERVED`일 때만 입력 가능. 스탠딩에는 층이 없다 | AP-REG-001, ERD §3.6 |
| `FLOOR_RANGE_INVALID` | 각각 -10~99 정수이고, 둘 다 있으면 `minFloor <= maxFloor` | AP-REG-001 |
| `FRONT_NUMBER_REQUIRES_SEAT_TYPE` | `minFrontNumber`·`maxFrontNumber`는 `seatType`이 non-null일 때만 입력 가능 | AP-REG-001, 설계 §7.2 |
| `FRONT_NUMBER_RANGE_INVALID` | 각각 1 이상 정수이고, 둘 다 있으면 `minFrontNumber <= maxFrontNumber` | AP-REG-001 |
| `ROW_REQUIRES_RESERVED_SEAT_TYPE` | `minRowNo`·`maxRowNo`는 `seatType = RESERVED`일 때만 입력 가능. 스탠딩에는 열이 없다 | AP-REG-001, ERD §3.6 |
| `ROW_RANGE_INVALID` | 각각 1 이상 정수이고, 둘 다 있으면 `minRowNo <= maxRowNo` | AP-REG-001 |
| `ADJACENCY_NOT_APPLICABLE` | `adjacentOnly = true`는 `seatType = RESERVED AND quantity >= 2` | AP-MATCH-005 |
| `DELIVERY_METHOD_INVALID` | `deliveryMethods` 항목은 `PIN`·`ONSITE`·`SHIPPING`·`OTHER` | 요구사항 §3.2 |
| `REVIEW_SCORE_OUT_OF_RANGE` | `minSellerReviewScore`는 0.00–5.00 | ERD §3.8 |
| `EXPIRES_AT_OUT_OF_RANGE` | `expiresAt <= min(now + 24h, 공연 마지막 회차 시작시각)`이고 `expiresAt > now` | AP-REG-003 |
| `ZONE_INVALID` | `zones`는 최대 10개이고 각 항목은 공백이 아닌 30자 이하 문자열이며 배열은 `null`이 아니다. 단수 `zone` 필드는 없다 — 보내면 스키마에 없는 필드라 400이다 | AP-REG-001, ERD §3.6 |

**`ZONE_NOT_A_CONDITION`은 2026-09-23에 없앴다.** 구역은 이제 복수 선택 조건 `zones`다(`AP-REG-001`). 다만 후보가 있는 공연에서는 구매자가 그 목록에서만 고르고, 자유 입력은 후보가 하나도 없을 때만 화면이 연다(`AP-REG-009`). 서버는 어느 쪽이든 후보 목록을 강제하지 않는다 — 후보는 조회 시점의 집계라 검증 기준으로 삼으면 같은 요청이 매물 상황에 따라 되기도 하고 안 되기도 한다. 옛 클라이언트가 보내던 단수 `zone`은 여전히 스키마에 없는 필드라 400이다.

**`zones` 항목은 판매자가 `listing.zone`에 적은 문자열 그대로다.** 위 예시가 `"A구역"`이 아니라 `"A"`인 것은 이 때문이며, `listing-api.md`·`search-api.md`의 `zone` 예시와 같은 값이다(2026-09-23에 맞췄다 — 이 문서만 `"A구역"`이라 명세대로 구현하면 `"A"`로 저장된 매물에 영원히 안 걸렸다). 구역 표기는 공연장마다 다르므로 `A`·`가`·`F14`·`플로어`가 전부 정상값이다. **허용 글자를 좁히지 않는 이유가 여기 있다** — 대조가 정확히 일치라, 글자 종류를 제한하면 그 표기로 저장된 매물을 구매자가 표현할 방법이 사라진다. 서버가 보는 것은 개수·길이뿐이다.

결제수단 검증은 값 검증이 아니라 상태 검증이므로 422가 아니다.

- 부재: `404 PAYMENT_METHOD_NOT_FOUND` / 타인 소유: `403 FORBIDDEN`
- `REVOKED`이거나 `billing_key IS NULL`이거나 해지 지연 중: `409 PAYMENT_METHOD_INVALID`

**등록 시 카드 한도·결제 가능 금액을 조회하지 않는다**(AP-REG-002). 한도는 체결 시각의 승인 호출에서만 판단하며 한도 초과는 AP-PAY-004의 명확한 실패로 처리한다.

### POST /api/automatic-purchases

자동구매 에이전트를 등록한다.

- **액터**: `USER`(구매자)
- **소유 조건**: 생성 결과는 인증 사용자 소유로 고정한다.
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `CREATE:/api/automatic-purchases`)
- **`version`**: 없음. 새 행은 `version = 0`, `status = ACTIVE`로 생성한다.

요청 — 전체 필드

```json
{
  "performanceId": 101,
  "sessionId": null,
  "maxUnitPrice": 120000,
  "quantity": 2,
  "paymentMethodId": 7,
  "seatType": "RESERVED",
  "seatGrades": ["VIP"],
  "minFloor": 1,
  "maxFloor": 1,
  "zones": ["A"],
  "minRowNo": 3,
  "maxRowNo": 12,
  "minFrontNumber": 5,
  "maxFrontNumber": 15,
  "adjacentOnly": true,
  "deliveryMethods": ["PIN", "ONSITE"],
  "minSellerReviewScore": 4.0,
  "expiresAt": "2026-08-26T18:00:00+09:00"
}
```

| 필드 | 필수 | 생략 시 |
|---|---|---|
| `performanceId`, `maxUnitPrice`, `quantity`, `paymentMethodId`, `expiresAt` | Y | 422 `VALIDATION_FAILED` |
| `sessionId` | N | `null` = 전 회차 |
| `seatType` | N | `null` = 둘 다 허용 |
| `seatGrades`, `zones`, `deliveryMethods` | N | `[]` = 제한 없음 |
| `minFloor`, `maxFloor`, `minRowNo`, `maxRowNo`, `minFrontNumber`, `maxFrontNumber` | N | `null` = 제한 없음 |
| `adjacentOnly` | N | `false` = 제한 없음 |
| `minSellerReviewScore` | N | `null` = 제한 없음 |

응답 `201 Created` — §3.1의 에이전트 표현 그대로, `version = 0`. **`status`는 생성 시점 값이 아니라 즉시 탐색이 끝난 뒤의 해소된 상태다**(아래 표).

| 즉시 탐색 결과 | 응답 `status` | 응답 `payment` / `orderId` |
|---|---|---|
| 체결 매물 없음, 또는 먼저 등록된 에이전트가 체결 | `ACTIVE` | `payment: null`, `orderId: null` |
| 체결되어 승인이 성공 | `DONE` | `payment.state = PAID`, `orderId` non-null |
| 체결되었으나 승인이 명확히 거절 | `PAYMENT_FAILED` | `payment.state = FAILED`, `orderId: null` |
| 체결되었고 제공자 응답이 불명확해 대사가 필요 | `PAYMENT_PENDING` | `payment.state = AWAITING_RESULT`, `orderId: null` |

부수 효과와 순서

1. 검증 통과 후 `agent` 행을 `status = ACTIVE`, `version = 0`으로 커밋한다. 이 트랜잭션의 외부 호출은 없다(제공자 호출 0회, `financial_operation` 0건).
2. 커밋하고 트랜잭션이 끝난 뒤 **에이전트 활성화 트리거**로 기존 매물을 즉시 탐색한다(AP-MATCH-001). 매칭은 매물을 `listing.created_at, listing.id` 순으로 확인하고 각 매물에서 에이전트 우선순위를 다시 적용한다(AP-MATCH-003).
3. 매칭이 체결되면 매물 행 잠금 안에서 `agent ACTIVE → PAYMENT_PENDING` 조건부 갱신(조건을 읽은 시점의 `version` 일치 포함)이 1행일 때만 결제가 진행된다(AP-MATCH-008). 이어지는 카드 승인은 §1.7의 마커 절차로 정확히 1회다.
4. **응답은 이 즉시 탐색이 끝난 뒤에 반환한다.** 따라서 위 표의 해소된 상태를 싣는다. 제공자 대사가 필요한 경우에만 `PAYMENT_PENDING`으로 남으며, 그 이후의 확정(`DONE` 또는 `PAYMENT_FAILED`)은 알림과 `GET /api/automatic-purchases/{agentId}`로 확인한다. 정본 흐름은 SEQ-01이다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `IDEMPOTENCY_KEY_REQUIRED` | 멱등키 누락 |
| 403 | `FORBIDDEN` | 타인 소유 결제수단 |
| 404 | `PAYMENT_METHOD_NOT_FOUND` | 어느 사용자에게도 없는 결제수단 |
| 409 | `PAYMENT_METHOD_INVALID` | 결제수단이 `REVOKED`·식별자 미확정·해지 지연 중 |
| 409 | `AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE` | 같은 공연에 본인의 `ACTIVE`·`PAYMENT_PENDING` 에이전트가 이미 있음(AP-REG-010). 아무것도 생성하지 않는다 |
| 409 | `IDEMPOTENCY_KEY_REUSED` | 같은 키·다른 지문 |
| 422 | `VALIDATION_FAILED` | §3.2 검증 실패 |

**공연당 하나의 판정 순서.** 값 검증(422)과 결제수단 판정(403·404·409) 뒤에 센다. 같은 회원의 등록·재생성은 트랜잭션 첫 문장에서 `user` 행을 `SELECT … FOR UPDATE`로 잡아 줄을 세우므로, 동시에 두 건이 들어와도 하나만 생성되고 나머지는 이 409다. 같은 `Idempotency-Key`의 재전송은 핸들러 전에 원 응답을 재생하므로(§1.5) 이 판정에 닿지 않는다.

- **요구사항**: AP-REG-001, AP-REG-002, AP-REG-003, AP-REG-010, AP-MATCH-001, AP-MATCH-003, AP-MATCH-005, AP-MATCH-006, AP-MATCH-007, AP-PAY-009

### GET /api/automatic-purchases

본인 에이전트 목록을 조회한다.

- **액터**: `USER`
- **소유 조건**: `agent.user_id = :authUserId`인 행만 반환한다. 소유자가 숨긴 행(`hidden_at IS NOT NULL`, AP-REG-011)은 `status` 필터와 무관하게 늘 뺀다.
- **쿼리**: `status`(반복 가능, 예: `status=ACTIVE&status=PAYMENT_PENDING`), `performanceId`, `cursor`, `limit`(기본 20, 최대 100)
- **정렬**: `created_at DESC, id DESC`

응답 `200 OK`

```json
{
  "items": [
    {
      "id": 4821,
      "sourceAgentId": null,
      "recreated": false,
      "status": "ACTIVE",
      "version": 0,
      "performanceId": 101,
      "sessionId": null,
      "maxUnitPrice": 120000,
      "quantity": 2,
      "paymentMethodId": 7,
      "seatType": "RESERVED",
      "seatGrades": ["VIP"],
      "minFloor": 1,
      "maxFloor": 1,
      "zones": ["A"],
      "minRowNo": 3,
      "maxRowNo": 12,
      "minFrontNumber": 5,
      "maxFrontNumber": 15,
      "adjacentOnly": true,
      "deliveryMethods": ["PIN", "ONSITE"],
      "minSellerReviewScore": 4.0,
      "expiresAt": "2026-08-26T18:00:00+09:00",
      "createdAt": "2026-08-26T15:12:44+09:00",
      "orderId": null,
      "payment": null
    },
    {
      "id": 4790,
      "sourceAgentId": null,
      "recreated": true,
      "status": "PAYMENT_FAILED",
      "version": 1,
      "performanceId": 101,
      "sessionId": 733,
      "maxUnitPrice": 90000,
      "quantity": 1,
      "paymentMethodId": 7,
      "seatType": null,
      "seatGrades": [],
      "minFloor": null,
      "maxFloor": null,
      "zones": [],
      "minRowNo": null,
      "maxRowNo": null,
      "minFrontNumber": null,
      "maxFrontNumber": null,
      "adjacentOnly": false,
      "deliveryMethods": [],
      "minSellerReviewScore": null,
      "expiresAt": "2026-08-26T14:00:00+09:00",
      "createdAt": "2026-08-26T11:02:10+09:00",
      "orderId": null,
      "payment": { "id": 33001, "state": "FAILED", "totalAmount": 90000 }
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

조회 전용이며 상태를 바꾸지 않는다. 오류: 401, 400 `MALFORMED_REQUEST`, 422 `VALIDATION_FAILED`(`limit`·`status` 값 오류).

- **요구사항**: AP-REG-005(종결 상태는 조회만), AP-REG-011(숨긴 행 제외), AP-NOTIFY-003(비밀값 없는 상태 표시)

### GET /api/automatic-purchases/{agentId}

에이전트 하나를 상세 조회한다.

- **액터**: `USER`
- **소유 조건**: `agent.id = :agentId AND user_id = :authUserId`

응답 `200 OK` — §3.1의 표현에 결제·주문 요약을 더한다.

```json
{
  "id": 4835,
  "sourceAgentId": 4790,
  "recreated": false,
  "status": "PAYMENT_PENDING",
  "version": 1,
  "performanceId": 101,
  "sessionId": 733,
  "maxUnitPrice": 120000,
  "quantity": 2,
  "paymentMethodId": 7,
  "paymentMethod": {
    "id": 7,
    "alias": "신한 자동결제",
    "maskedNumber": "100576******8098",
    "status": "ACTIVE"
  },
  "seatType": "RESERVED",
  "seatGrades": ["VIP", "R"],
  "minFloor": 1,
  "maxFloor": 2,
  "zones": ["A"],
  "minRowNo": null,
  "maxRowNo": null,
  "minFrontNumber": null,
  "maxFrontNumber": null,
  "adjacentOnly": true,
  "deliveryMethods": ["PIN"],
  "minSellerReviewScore": 4.0,
  "expiresAt": "2026-08-26T20:00:00+09:00",
  "createdAt": "2026-08-26T16:41:03+09:00",
  "orderId": null,
  "payment": {
    "id": 33012,
    "state": "AWAITING_RESULT",
    "unitPrice": 105000,
    "quantity": 2,
    "shippingFee": 0,
    "totalAmount": 210000,
    "listingId": 5120
  },
  "allowedActions": []
}
```

- `allowedActions`는 §1.13의 "허용 다음 행동"을 그대로 반영한다. `ACTIVE`는 `["PATCH", "EXTEND", "CANCEL"]`, `PAYMENT_PENDING`은 `[]`, `DONE`은 `["HIDE"]`, 그 밖의 종결 상태는 `["RECREATE", "HIDE"]`다. 이미 숨긴 에이전트에도 `HIDE`가 남는다 — 재요청이 성공하는 멱등 명령이다.
- `payment.state`는 사용자 노출 상태다. `REQUESTED`·`UNKNOWN`은 모두 `AWAITING_RESULT`으로만 보이고 기관거래고유번호·내부 요청 ID·제공자 응답은 노출하지 않는다.

오류: 404 `AGENT_NOT_FOUND`(어느 사용자에게도 없음), 403 `FORBIDDEN`(타인 소유), 401.

- **요구사항**: AP-REG-005, AP-REG-011, AP-PAY-005, AP-PAY-007, AP-NOTIFY-003

### PATCH /api/automatic-purchases/{agentId}

`ACTIVE` 에이전트의 조건·최대가격·매수·카드·만료시각을 수정한다.

- **액터**: `USER`
- **소유 조건**: `agent.id = :agentId AND user_id = :authUserId`
- **헤더**: `Authorization` 필수. 외부 호출이 없으므로 `Idempotency-Key`는 요구하지 않는다.
- **`version`**: 필수

요청 — 보낸 필드만 갱신한다. 복수 선택 조건을 비우려면 `[]`를, 스칼라 조건을 비우려면 `null`을 명시한다.

```json
{
  "version": 0,
  "maxUnitPrice": 135000,
  "seatGrades": ["VIP", "R"],
  "minFloor": null,
  "maxFloor": null,
  "zones": [],
  "minRowNo": null,
  "maxRowNo": null,
  "minFrontNumber": null,
  "maxFrontNumber": null,
  "deliveryMethods": ["PIN", "SHIPPING"],
  "expiresAt": "2026-08-26T21:00:00+09:00"
}
```

응답 `200 OK` — 갱신된 §3.1 표현. `version`이 1 증가하고 `createdAt`이 현재 시각으로 갱신된다.

```json
{
  "id": 4821,
  "status": "ACTIVE",
  "version": 1,
  "performanceId": 101,
  "sessionId": null,
  "maxUnitPrice": 135000,
  "quantity": 2,
  "paymentMethodId": 7,
  "seatType": "RESERVED",
  "seatGrades": ["VIP", "R"],
  "minFloor": null,
  "maxFloor": null,
  "zones": [],
  "minRowNo": null,
  "maxRowNo": null,
  "minFrontNumber": null,
  "maxFrontNumber": null,
  "adjacentOnly": true,
  "deliveryMethods": ["PIN", "SHIPPING"],
  "minSellerReviewScore": 4.0,
  "expiresAt": "2026-08-26T21:00:00+09:00",
  "createdAt": "2026-08-26T17:05:22+09:00",
  "orderId": null,
  "payment": null
}
```

상태·version 선행조건

- `status = 'ACTIVE'`가 아니면 `409 AGENT_NOT_MUTABLE`이다. `PAYMENT_PENDING`과 모든 종결 상태(`DONE`, `PAYMENT_FAILED`, `PAYMENT_METHOD_INVALID`, `CANCELLED`, `EXPIRED`)가 여기에 해당한다. **어떤 상태도 바꾸지 않는다**(AP-REG-005).
- `version` 불일치는 `409 VERSION_CONFLICT`다.
- `paymentMethodId`를 바꾸면 §3.2의 결제수단 상태 검증을 다시 수행한다.
- `expiresAt`은 **요청 시각을 기준으로** `min(now + 24h, 공연 마지막 회차 시작시각)` 이내여야 한다.

부수 효과

1. 조건 갱신, `created_at = now`, `version + 1`을 한 트랜잭션에 기록한다. `created_at` 갱신은 우선순위 대기열 뒤로 이동시키며, 반복 수정으로 1순위를 영구 점유하는 것을 막는다(AP-REG-004).
2. 커밋 이후 에이전트 활성화 트리거로 매칭을 다시 실행한다(AP-MATCH-001).
3. 외부 호출 0회, `financial_operation` 0건, 알림 없음.

오류: 403 `FORBIDDEN`(타인 소유 에이전트·결제수단), 404 `AGENT_NOT_FOUND`, 409 `AGENT_NOT_MUTABLE`, 409 `VERSION_CONFLICT`, 409 `PAYMENT_METHOD_INVALID`, 404 `PAYMENT_METHOD_NOT_FOUND`, 422 `VALIDATION_FAILED`, 400 `VERSION_REQUIRED`.

- **요구사항**: AP-REG-003, AP-REG-004, AP-REG-005, AP-MATCH-001, AP-MATCH-003, AP-MATCH-006

### POST /api/automatic-purchases/{agentId}/extend

`ACTIVE` 에이전트의 만료시각을 연장한다.

- **액터**: `USER`
- **소유 조건**: `agent.id = :agentId AND user_id = :authUserId`
- **헤더**: `Authorization` 필수. 외부 호출이 없으므로 `Idempotency-Key`는 요구하지 않는다.
- **`version`**: 필수

요청

```json
{ "version": 1, "expiresAt": "2026-08-27T09:00:00+09:00" }
```

응답 `200 OK`

```json
{
  "id": 4821,
  "status": "ACTIVE",
  "version": 2,
  "expiresAt": "2026-08-27T09:00:00+09:00",
  "createdAt": "2026-08-26T17:22:40+09:00"
}
```

응답은 변경된 필드와 식별자만 담는 축약 표현이다. 전체 조건은 `GET /api/automatic-purchases/{agentId}`로 조회한다.

상태·version 선행조건

- `status = 'ACTIVE'`가 아니면 `409 AGENT_NOT_MUTABLE`이다.
- `version` 불일치는 `409 VERSION_CONFLICT`다.
- `expiresAt`은 **연장 요청 시각을 기준으로** 다시 `min(now + 24h, 공연 마지막 회차 시작시각)` 이내여야 한다. 위반은 422 `EXPIRES_AT_OUT_OF_RANGE`다. 화면은 `1시간 연장` 버튼 하나이며 새 만료를 `min(max(현재 만료, now) + 1h, 위 상한)`으로 보낸다 — `now + 1h`로 보내면 1시간 넘게 남은 에이전트의 만료가 오히려 줄어든다. 더 늘어날 게 없으면 버튼을 막고 이유를 보여 주며, `created_at = now`로 대기 순서가 뒤로 밀린다는 것(AP-REG-004)을 버튼 옆에 적는다.

부수 효과: `expires_at` 갱신, `created_at = now`, `version + 1`을 한 트랜잭션에 기록하고 커밋 이후 매칭을 다시 실행한다. 외부 호출 0회. **자동 연장은 존재하지 않는다**(AP-REG-006).

오류: 403 `FORBIDDEN`(타인 소유), 404 `AGENT_NOT_FOUND`, 409 `AGENT_NOT_MUTABLE`, 409 `VERSION_CONFLICT`, 422 `VALIDATION_FAILED`, 400 `VERSION_REQUIRED`.

- **요구사항**: AP-REG-003, AP-REG-004, AP-REG-005, AP-REG-006, AP-MATCH-001, AP-MATCH-003

### DELETE /api/automatic-purchases/{agentId}

`ACTIVE` 에이전트를 취소한다.

- **액터**: `USER`
- **소유 조건**: `agent.id = :agentId AND user_id = :authUserId`
- **헤더**: `Authorization` 필수. 외부 호출이 없으므로 `Idempotency-Key`는 요구하지 않는다.
- **쿼리**: `version` 필수(본문이 없는 메서드이므로 쿼리로 보낸다). 예: `DELETE /api/automatic-purchases/4821?version=2`

응답 `200 OK`

```json
{ "id": 4821, "status": "CANCELLED", "version": 3 }
```

상태 선행조건: `status = 'ACTIVE'`만 취소 가능하다. `PAYMENT_PENDING`과 종결 상태는 `409 AGENT_NOT_MUTABLE`이며 상태를 바꾸지 않는다(AP-REG-005). `version` 불일치는 409 `VERSION_CONFLICT`다. 요청을 처리하는 사이 매칭이나 만료가 먼저 커밋해도 `VERSION_CONFLICT`이며 취소되지 않는다 — 수정·연장도 같다.

부수 효과: `status = CANCELLED`, `version + 1`. 외부 호출 0회, 알림 없음. **일시정지는 존재하지 않으므로** 잠시 멈추려면 취소하고 다시 등록한다. 새 에이전트는 새 `created_at`으로 우선순위를 받는다(AP-REG-006). `POST /api/automatic-purchases/{agentId}/pause` 같은 경로는 존재하지 않으므로 404다.

오류: 403 `FORBIDDEN`(타인 소유), 404 `AGENT_NOT_FOUND`, 409 `AGENT_NOT_MUTABLE`, 409 `VERSION_CONFLICT`, 400 `VERSION_REQUIRED`.

- **요구사항**: AP-REG-005, AP-REG-006

### POST /api/automatic-purchases/{agentId}/recreate

종결된 에이전트의 조건을 복사해 **새 에이전트를 생성한다.** 수정 명령이 아니라 별개의 생성 명령이다.

- **액터**: `USER`
- **소유 조건**: 원본 `agent.id = :agentId AND user_id = :authUserId`
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `CREATE:/api/automatic-purchases/{agentId}/recreate`)
- **`version`**: **요구하지 않는다.** 원본을 변경하지 않으므로 낙관적 잠금 대상이 없다.

요청

```json
{
  "expiresAt": "2026-08-27T02:00:00+09:00",
  "paymentMethodId": 9
}
```

| 필드 | 필수 | 설명 |
|---|---|---|
| `expiresAt` | Y | 원본의 만료시각은 이미 지났을 수 있으므로 항상 새로 지정한다. §3.2의 두 상한을 요청 시각 기준으로 검증한다 |
| `paymentMethodId` | N | 생략하면 원본의 결제수단을 그대로 쓴다. 어느 경우든 `ACTIVE` + 식별자 확정 + 해지 지연 아님을 검증한다 |

그 외 조건(`performanceId`, `sessionId`, `maxUnitPrice`, `quantity`, `seatType`, `seatGrades`, `minFloor`, `maxFloor`, `zones`, `minRowNo`, `maxRowNo`, `minFrontNumber`, `maxFrontNumber`, `adjacentOnly`, `deliveryMethods`, `minSellerReviewScore`)은 원본에서 그대로 복사한다. 조건을 바꾸려면 재생성 후 `PATCH`를 호출한다.

응답 `201 Created`

```json
{
  "id": 4902,
  "sourceAgentId": 4790,
  "recreated": false,
  "status": "ACTIVE",
  "version": 0,
  "performanceId": 101,
  "sessionId": 733,
  "maxUnitPrice": 90000,
  "quantity": 1,
  "paymentMethodId": 9,
  "seatType": null,
  "seatGrades": [],
  "minFloor": null,
  "maxFloor": null,
  "zones": [],
  "minRowNo": null,
  "maxRowNo": null,
  "minFrontNumber": null,
  "maxFrontNumber": null,
  "adjacentOnly": false,
  "deliveryMethods": [],
  "minSellerReviewScore": null,
  "expiresAt": "2026-08-27T02:00:00+09:00",
  "createdAt": "2026-08-26T17:44:02+09:00",
  "orderId": null,
  "payment": null
}
```

새 `id`, `version = 0`, 현재 시각의 새 `createdAt`으로 생성한다. **원본은 종결 상태와 `version`을 그대로 유지한다.** `sourceAgentId`는 이번 재생성의 원본 `agentId`이며 `agent.source_agent_id`에 저장되는 값이다 — 재생성 응답에서만 채워지는 휘발성 필드가 아니다.

상태 선행조건

- 원본 상태가 `PAYMENT_FAILED`, `PAYMENT_METHOD_INVALID`, `CANCELLED`, `EXPIRED` 중 하나여야 한다.
- 그 외 상태(`ACTIVE`, `PAYMENT_PENDING`, `DONE`)는 `409 AGENT_NOT_RECREATABLE`이며 아무것도 생성하지 않는다.
- 결제수단이 `REVOKED`·식별자 미확정·해지 지연 중이면 `409 PAYMENT_METHOD_INVALID`이며 생성하지 않는다.
- 원본이 이미 재생성된 적이 있으면 `409 AGENT_ALREADY_RECREATED`이며 아무것도 생성하지 않는다.
- 같은 공연에 본인의 **다른** `ACTIVE`·`PAYMENT_PENDING` 에이전트가 있으면 `409 AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE`이며 아무것도 생성하지 않는다(AP-REG-010). 원본은 종결 상태라 세지 않는다. 이 거절은 원본의 재생성 1회를 쓰지 않으므로, 막던 것을 취소하면 같은 원본으로 다시 요청할 수 있다. 판정 순서와 경합 처리는 등록과 같다.

부수 효과: 새 `agent` 행 커밋, 커밋 이후 에이전트 활성화 트리거로 매칭 실행. 외부 호출 0회. **자동 재생성은 존재하지 않으며 재생성은 언제나 사용자 호출이다**(AP-REG-006).

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `IDEMPOTENCY_KEY_REQUIRED` | 멱등키 누락 |
| 403 | `FORBIDDEN` | 타인 소유 원본 에이전트 또는 타인 소유 결제수단 |
| 404 | `AGENT_NOT_FOUND` | 어느 사용자에게도 없는 원본 에이전트 |
| 404 | `PAYMENT_METHOD_NOT_FOUND` | 어느 사용자에게도 없는 결제수단 |
| 409 | `AGENT_NOT_RECREATABLE` | 원본 상태가 재생성 허용 목록에 없음 |
| 409 | `AGENT_ALREADY_RECREATED` | 원본이 이미 재생성됨 |
| 409 | `AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE` | 같은 공연에 본인의 다른 진행 중 에이전트가 있음(AP-REG-010) |
| 409 | `PAYMENT_METHOD_INVALID` | 결제수단 상태 불가 |
| 409 | `IDEMPOTENCY_KEY_REUSED` | 같은 키·다른 지문 |
| 422 | `VALIDATION_FAILED` | `expiresAt` 등 §3.2 검증 실패 |

- **요구사항**: AP-REG-001, AP-REG-002, AP-REG-003, AP-REG-006, AP-REG-007, AP-REG-010, AP-MATCH-001, AP-MATCH-003, AP-PAY-004(실패 후 재등록 경로), AP-PAY-009

### POST /api/automatic-purchases/{agentId}/hide

종결된 에이전트 하나를 **목록에서 숨긴다.** 행·상태·`version`은 바뀌지 않는다(AP-REG-011).

- **액터**: `USER`
- **소유 조건**: `agent.id = :agentId AND user_id = :authUserId`
- **헤더**: `Authorization` 필수. 외부 호출이 없고 재요청이 같은 결과이므로 `Idempotency-Key`는 요구하지 않는다.
- **`version`**: **요구하지 않는다.** 종결 상태에서 나가는 전이가 없어 막을 동시 수정이 없고, 숨김은 `version`을 올리지 않는다(§1.6).
- **본문**: 없다.

응답 `204 No Content`

상태 선행조건

- `status`가 `DONE`·`PAYMENT_FAILED`·`PAYMENT_METHOD_INVALID`·`CANCELLED`·`EXPIRED` 중 하나여야 한다.
- `ACTIVE`·`PAYMENT_PENDING`은 `409 AGENT_NOT_HIDEABLE`이며 아무것도 바꾸지 않는다. 멈추려면 먼저 취소한다(`DELETE /api/automatic-purchases/{agentId}`).
- 이미 숨긴 에이전트에 다시 요청하면 `204`이고 처음 숨긴 시각(`agent.hidden_at`)이 그대로 남는다.

부수 효과: `agent.hidden_at = 현재 시각`. 이후 `GET /api/automatic-purchases`에 나오지 않는다. 상세 조회, 연결된 결제·주문 조회, 재생성 1회 판정(AP-REG-007)은 숨김과 무관하다 — 숨긴 원본을 재생성하면 이미 재생성한 경우 `409 AGENT_ALREADY_RECREATED`이고, 재생성본을 숨겨도 원본의 `recreated`는 참이다. 되돌리는 경로는 없다. 외부 호출 0회, 알림 없음.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 403 | `FORBIDDEN` | 타인 소유 에이전트 |
| 404 | `AGENT_NOT_FOUND` | 어느 사용자에게도 없는 에이전트 |
| 409 | `AGENT_NOT_HIDEABLE` | `ACTIVE`·`PAYMENT_PENDING` |

- **요구사항**: AP-REG-011

### POST /api/automatic-purchases/hide-ended

본인의 **종결된 에이전트를 한 번에** 목록에서 숨긴다. 진행 중(`ACTIVE`·`PAYMENT_PENDING`)인 것은 남는다(AP-REG-011).

- **액터**: `USER`
- **소유 조건**: `agent.user_id = :authUserId`인 행만 대상이다.
- **헤더**: `Authorization` 필수. `Idempotency-Key`·`version`은 요구하지 않는다(단건 숨김과 같은 이유).
- **본문**: 없다.

응답 `200 OK`

```json
{ "hiddenCount": 12 }
```

`hiddenCount`는 이번 요청으로 새로 숨긴 수다. 이미 숨긴 것과 진행 중인 것은 세지 않으므로 다시 요청하면 `0`이다. 대상은 요청 시점의 종결 에이전트이며, 화면이 받아 둔 목록 페이지와 무관하게 전부다.

부수 효과: 대상 행마다 `agent.hidden_at = 현재 시각`. 상태·`version` 불변, 외부 호출 0회, 알림 없음.

오류: 401.

- **요구사항**: AP-REG-011

---

## 4. 구매·주문·결제 API

세 결제 경로(자동구매, 수동구매, 제안가 결제)는 승인 후 공통 `payment`·`order` 흐름으로 합류한다(AP-PAY-010). 자동구매는 매칭 서비스가 시작하므로 HTTP 엔드포인트가 없고, 수동구매와 제안가 결제만 이 절의 두 엔드포인트를 쓴다.

**두 엔드포인트의 제공자 호출은 요청 본문이 고른다.** `paymentMethodId`를 보내면 등록해 둔 카드의 빌링키로 `POST /v1/billing/{billingKey}`(빌링 승인)를, `paymentKey`를 보내면 `POST /v1/payments/confirm`(결제 승인)을 **정확히 한 번** 호출한다. 카드 청구액이 0보다 크면 둘 중 정확히 하나여야 하고, 둘 다이거나 둘 다 없으면 422 `VALIDATION_FAILED`(`field = "paymentMethodId"`, `code = "PAYMENT_SOURCE_INVALID"`)다. 포인트로 총액을 다 내 카드 청구액이 0원이면 둘 다 보내지 않으며 제공자 호출 자체가 없다. 규칙의 정본은 AP-PAY-010이다.

**결제수단 검증은 매물 검증보다 먼저 한다.** 지목한 `paymentMethodId`가 없으면 404 `PAYMENT_METHOD_NOT_FOUND`, 남의 것이면 403 `FORBIDDEN`(존재를 은닉하지 않는다), 해지됐거나 빌링키가 없으면 409 `PAYMENT_METHOD_INVALID`이며, 이 셋은 매물 오류(`LISTING_NOT_FOUND`·`LISTING_NOT_AVAILABLE`·`PRICE_CHANGED`)와 위 422보다 **앞선다.** 따라서 `paymentKey`와 잘못된 `paymentMethodId`를 함께 보내면 422가 아니라 404다. 이 경우 `payment` 행도 매물 선점도 생기지 않는다.

### 4.1 매물 행 잠금 경쟁 규칙

- 수동구매, 제안가 결제, 예약 만료, 자동 매칭은 **모두 같은 `listing` 행에 `SELECT ... FOR UPDATE`를 걸고 지나간다.** 먼저 잠금을 잡은 경로만 체결하고 진 쪽은 바뀐 상태를 보고 종료한다.
- 진 수동 구매자는 `409 LISTING_NOT_AVAILABLE`을 받는다. 밀린 에이전트에게는 알림을 보내지 않는다.
- **매물 등록·수정이 촉발한 자동 매칭은 같은 매물에 대한 동시 수동 구매를 이긴다.** 근거는 그 매칭이 매물 등록·수정 트랜잭션 안에서, 이미 매물 행 잠금을 보유한 상태로 실행된다는 것이다. 그 경쟁에서는 자동 매칭이 항상 먼저 잠금을 보유한다(AP-MATCH-008).
- 그 외 일반 경쟁(에이전트 트리거 매칭, 복구 스캔, 두 수동 구매자)은 먼저 잠금을 잡은 쪽이 이긴다.
- 매물당 주문 하나(`ux_order_listing`), 결제당 주문 하나(`ux_order_payment`), 에이전트당 결제·주문 하나(`ux_payment_agent`·`ux_order_agent`)가 마지막 방어선이다.

### 4.2 부분 구매가 없다는 사실의 API 표현

매수는 정확히 일치해야 하고 부분 구매는 금지된다(AP-MATCH-007). 따라서 구매 요청에 `quantity` 파라미터가 **없다.** 매물의 `quantity` 전체가 거래 단위다. 부분 구매를 시도하는 경로(`/api/listings/{listingId}/purchase/partial` 등)는 존재하지 않으므로 404다.

### 4.3 제공자 응답 분류와 대사 계약

**(1) 응답 분류.** 승인 호출의 결과를 세 갈래 중 어디로 넣을지는 **아래 표 하나로 결정한다.** 이 분류는 구현 재량이 아니다.

| 관측한 것 | 분류 | 후속 |
|---|---|---|
| 토스페이먼츠 응답이 명확한 성공(`status = DONE`) | `SUCCEEDED` | AP-PAY-003 |
| 문서화된 업무 거절 코드(카드 정보 불일치, 한도 초과 등 토스페이먼츠가 명확히 거절로 응답한 에러코드). 목록은 `docs/integrations/toss-payments-contract.md` "오류 코드 분류" | `FAILED`(명확한 거절) | AP-PAY-004. 엔드포인트 14·15의 `422 PAYMENT_DECLINED`가 이 경로로 도달 가능한 유일한 근거다 |
| **그 밖의 모든 것** — 타임아웃, 연결 실패·전송 오류, HTTP 5xx, 본문 파싱 실패·필드 누락, `status`가 `DONE`이 아닌 2xx, 목록에 없는 4xx 코드 | `UNKNOWN` | AP-PAY-005 → 아래 (2)의 대사 |

**기본값은 `UNKNOWN`이며 `FAILED`가 아니다.** 위 `FAILED` 목록에 정확히 들어맞지 않는 응답은 예외 없이 `UNKNOWN`으로 떨어진다.

근거: 두 오분류의 비용이 대칭이 아니다. 실제로는 성공했거나 결과를 알 수 없는 건을 `FAILED`로 적으면 매물이 즉시 `AVAILABLE`로 풀려 다른 구매자에게 팔리고, 에이전트는 `PAYMENT_FAILED`로 종결한다. 두 상태 모두 나가는 전이가 없으므로 **되돌릴 수 없고**, 구매자는 대금이 빠져나간 채 매물을 잃는다. 반대로 실제로는 실패한 건을 `UNKNOWN`으로 적으면 재시도·조회로 정확히 확정되거나 관리자 대사로 넘어갈 뿐이다. 비가역적 손실과 지연 사이의 선택이므로 **모르는 것은 전부 `UNKNOWN`** 이다.

전송 계층 오류를 `UNKNOWN`으로 넣는 이유도 같다. 연결 실패는 원 요청이 제공자에 도달했는지 알려 주지 않는다. 도달 여부가 **확인된** 경우에만 `503 PROVIDER_UNAVAILABLE`(미도달 확정)을 쓰고, 그 밖에는 `503 PROVIDER_RESULT_UNKNOWN`이다(§1.12).

**(2) 대사 — 세 경로 공통.** 토스페이먼츠의 `Idempotency-Key`가 진짜 응답 재생을 보장하므로(최대 15일 유효), **자동구매·수동구매·가격제안 결제 셋 다 같은 복구 경로를 쓴다.** SSAFY 시절처럼 경로에 따라 조회 API 유무가 갈리지 않는다(`docs/integrations/toss-payments-contract.md`).

| 순서 | 수단 | 결과 |
|---|---|---|
| 1차 | 같은 `provider_idempotency_key`로 즉시 재시도. 위젯 결제와 빌링키가 사라진 결제는 다시 보낼 수단이 없어 건너뛴다 | 토스페이먼츠가 원 응답을 재생 → 성공·실패 확정 |
| 2차(1차로 판별하지 못한 경우) | `GET /v1/payments/orders/{provider_order_id}` 조회(조회 전용, 재승인 없음) | `DONE`이면 성공, `ABORTED`·`EXPIRED`이거나 404 `NOT_FOUND_PAYMENT`면 실패. 그 밖의 상태는 판별 불가 |
| 1·2차 모두 실패 | 즉시 `payment`만 `REVIEW_REQUIRED` | 관리자 대사로만 확정 |

- **고정된 폴링 일정은 없다.** SSAFY 시절의 5·15·30·60·120초 스케줄과 (구독, 결제일, 금액) 이력 대사, 1원 센티널 배제 규칙은 토스페이먼츠의 멱등 보장이 그 문제 자체를 없애 더 이상 필요 없다.
- **재승인은 어떤 경우에도 하지 않는다.** 이 금지는 세 경로 모두 동일하다.
- 판별이 안 되면 결제를 `UNKNOWN`으로 기록한 뒤 **같은 결과 트랜잭션 안에서** 곧바로 `REVIEW_REQUIRED`로 전이시킨다(`unknown_since`는 기록하되 조회 일정은 잡지 않는다). 매물은 `PAYMENT_PENDING`에 머물러 재판매되지 않는다. 그 커밋 이후에 만들어지는 202 응답은 이미 `paymentState = UNDER_REVIEW`다.
- 확정 근거는 서버 안(조회 API)에서 확보하는 것이 원칙이다. 두 수단 모두로 안 되는 극히 드문 경우에만 관리자가 out-of-band 증빙으로 판단해 `POST /api/admin/payments/{paymentId}/reconcile`로 정상 성공·실패 전이를 기록한다.

### POST /api/listings/{listingId}/purchase

`AVAILABLE` 매물을 일반 카드 결제로 즉시 구매한다(수동구매).

- **액터**: `USER`(구매자). 자신의 매물은 구매할 수 없다.
- **소유 조건**: `listing.status = 'AVAILABLE' AND listing.deleted_at IS NULL AND listing.seller_id <> :authUserId`. 판매자 자신의 호출은 `409 SELF_PURCHASE_FORBIDDEN`이다. 비활성(소프트 삭제)된 매물은 `409 LISTING_NOT_AVAILABLE`이다.
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `LISTING:5120`)
- **`version`**: 요구하지 않는다. 가격 보호는 `expectedUnitPrice`로 한다(더치 매물의 단가는 시간의 함수이므로 `version`이 바뀌지 않아도 값이 달라진다).

등록해 둔 결제수단으로 살 때는 `paymentMethodId`만 보내면 되고 위젯을 띄우지 않는다. 위젯 경로에서는 프론트엔드가 토스페이먼츠 결제위젯으로 카드 인증을 마치면 브라우저가 `paymentKey`·`amount`를 받아 서버로 전달한다.

**`orderId`는 이 요청의 `Idempotency-Key`와 같은 값이다.** 프론트엔드가 UUID 하나를 만들어 위젯의 `orderId`와 이 요청의 `Idempotency-Key`에 **똑같이** 쓰고, 서버는 선점 트랜잭션에서 그 값을 `payment.provider_order_id`에 그대로 적는다. 요청 본문에는 넣지 않는다.

근거: 토스 위젯은 `requestPayment()`를 부를 때 `orderId`를 미리 받고, 서버의 `POST /v1/payments/confirm`은 그 값이 일치할 때만 승인한다. 따라서 `orderId`는 **위젯 호출 전에** 정해져 있어야 하며 서버가 나중에 채번할 수 없다. 새 준비 엔드포인트를 만들어 미리 받아 오는 방법도 있으나, 그러면 매물을 잡아 둔 채 사용자가 위젯을 닫는 경우의 만료 처리와 그 선점을 악용한 잠금이 새 문제로 따라온다. 클라이언트 멱등키를 그대로 쓰면 왕복도 새 상태도 없다. `docs/integrations/toss-payments-contract.md`가 **내부 `Idempotency-Key`를 토스 호출에 그대로 전달**하기로 이미 정한 것과 같은 방향이다.

- 값은 토스 `orderId` 제약을 만족해야 한다 — **6–64자, 영문·숫자·`-`·`_`**. 위반은 422 `VALIDATION_FAILED`(`field = "Idempotency-Key"`, `code = "ORDER_ID_FORMAT_INVALID"`)다. UUID v4가 이 제약을 만족한다.
- **회차 경과**: 선점은 매물 행을 잠근 채 `performance_session.starts_at`이 아직 미래인지 본다. 지났으면 409 `LISTING_NOT_AVAILABLE`이고 승인을 부르지 않는다. 비활성 스케줄러(`LIST-STATE-008`)가 주기적으로 도는 사이에도 시작한 공연의 표가 팔리지 않게 하려는 것이다 — 자동구매 선점과 같은 조건이다.
- 매물을 미리 잡지 않으므로 카드 인증 중에 다른 구매자가 먼저 체결할 수 있다. 그 경우 이 요청은 409 `LISTING_NOT_AVAILABLE`(더치 하락이면 409 `PRICE_CHANGED`)로 끝나며 **`POST /v1/payments/confirm`은 호출되지 않는다.** 세 검증(상태·가격·금액)이 모두 승인 호출보다 앞에 있으므로 청구가 일어나지 않는다.
- 등록 카드 경로에도 위젯이 없지만 `orderId` 규칙은 같다 — `Idempotency-Key`를 그대로 `provider_order_id`로 쓰고 그 값을 빌링 승인의 `orderId`로 보낸다. 두 경로가 같은 규칙을 쓰므로 여기에 분기가 없다.
- 자동구매는 이 규칙과 무관하다 — HTTP 요청이 없고 매칭 서비스가 `POST /v1/billing/{billingKey}`를 직접 부르므로 `provider_order_id`를 서버가 채번한다.

요청

```json
{
  "paymentKey": "tviva20260826182233abcd",
  "amount": 213000,
  "deliveryMethod": "SHIPPING",
  "expectedUnitPrice": 105000,
  "pointsUsed": 0
}
```

등록해 둔 카드로 결제하면 `paymentKey` 자리에 `paymentMethodId`가 온다.

```json
{
  "paymentMethodId": 4417,
  "amount": 213000,
  "deliveryMethod": "SHIPPING",
  "expectedUnitPrice": 105000,
  "pointsUsed": 0
}
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `paymentKey` | 조건부 | 결제위젯이 발급한 토스페이먼츠 결제 키. **서버는 카드 원문·CVC를 절대 받지 않는다**(PCI 준수 — 카드 정보 입력은 프론트 위젯이 전담한다). 카드 청구액이 0보다 크면 `paymentMethodId`와 **정확히 하나**여야 한다. `pointsUsed`가 `totalAmount`와 같아 카드 청구액이 0원이면 이 필드는 받지 않는다(부수 효과 1 참고) |
| `paymentMethodId` | 조건부 | 등록해 둔 결제수단(§2). 본인 소유의 `ACTIVE`·빌링키 보유·해지 요청 없음이어야 한다 — 아니면 404 `PAYMENT_METHOD_NOT_FOUND` · 403 `FORBIDDEN` · 409 `PAYMENT_METHOD_INVALID`이며, 이 판정이 매물 검증과 `PAYMENT_SOURCE_INVALID`보다 앞선다. 카드 청구액이 0보다 크면 `paymentKey`와 **정확히 하나**여야 하고, 둘 다이거나 둘 다 없으면 422 `VALIDATION_FAILED`(`code = "PAYMENT_SOURCE_INVALID"`)다. 청구액이 0원이면 이 필드를 보내지 않는다 — **유효한** 값이면 거부하지 않고 무시하며, 카드를 긁지 않았으므로 `payment.payment_method_id`도 비운다. 다만 위 404·403·409 판정은 청구액을 알기 전에 먼저 하므로(선점 트랜잭션이 열리기 전이다 — 거절이 `payment` 행과 `PAYMENT_PENDING` 매물을 남기지 않게 하려는 것) 없는·남의·해지된 id는 청구액이 0원이어도 그대로 거부된다 |
| `amount` | 조건부 | 클라이언트가 계산한 카드 청구액(위젯 경로에서는 위젯이 확정한 금액). 서버가 계산한 `totalAmount - pointsUsed`와 다르면 422 `AMOUNT_MISMATCH`. 카드 청구액이 0원이면 받지 않는다 |
| `deliveryMethod` | Y | 매물의 `delivery` 배열에 포함된 값이어야 한다. 아니면 422 `DELIVERY_METHOD_NOT_ALLOWED` |
| `expectedUnitPrice` | Y | 체결 시각에 계산한 단가와 다르면 409 `PRICE_CHANGED`(더치 하락 등) |
| `pointsUsed` | N(기본 0) | 2026-09-01 신설(`ESCROW-PT-005`). `0 <= pointsUsed <= min(totalAmount, 쓸 수 있는 포인트)` 위반은 422 `POINTS_INSUFFICIENT`. 쓸 수 있는 포인트는 `user.point_balance`에서 그 회원의 끝나지 않은 결제가 쓰기로 한 포인트를 뺀 값이다. 실제 카드 청구액은 `totalAmount - pointsUsed`다 |

응답 `201 Created` — 승인이 명확히 성공한 경우

```json
{
  "orderId": 9107,
  "orderStatus": "PAID",
  "paymentId": 33020,
  "paymentState": "PAID",
  "listingId": 5120,
  "unitPrice": 105000,
  "quantity": 2,
  "shippingFee": 3000,
  "totalAmount": 213000,
  "pointsUsed": 0,
  "deliveryMethod": "SHIPPING",
  "autoConfirmAt": "2026-08-29T20:00:00+09:00",
  "version": 0
}
```

응답 `202 Accepted` — 승인 응답이 불명확한 경우

```json
{
  "orderId": null,
  "orderStatus": null,
  "paymentId": 33020,
  "paymentState": "UNDER_REVIEW",
  "listingId": 5120,
  "unitPrice": 105000,
  "quantity": 2,
  "shippingFee": 3000,
  "totalAmount": 213000,
  "deliveryMethod": "SHIPPING"
}
```

**수동구매는 §4.3의 공통 대사 경로를 따른다.** 1차(`Idempotency-Key` 재시도)·2차(`GET /v1/payments/orders/{provider_order_id}` 조회) 모두로 판별 안 되는 극히 드문 경우에만 `payment`가 `REVIEW_REQUIRED`가 된다. `UNKNOWN` 기록과 그 전이는 같은 결과 트랜잭션 안에서 끝나고(`unknown_since`는 기록하되 조회 일정은 잡지 않는다) 그 커밋 이후에 응답을 만들므로, 그 경우 **202 스냅샷의 `paymentState`는 `AWAITING_RESULT`가 아니라 이미 전이된 `UNDER_REVIEW`다.** `listing`은 계속 `PAYMENT_PENDING`이며 대사를 기다린다. 재승인은 없다.

부수 효과와 순서

1. 선점 트랜잭션: `listing FOR UPDATE` → `AVAILABLE` 확인 → `pointsUsed` 검증(0보다 크면 구매자 `user` 행을 잠그고, 잔액에서 끝나지 않은 결제의 `points_used` 합을 뺀 값과 비교한다) → `listing PAYMENT_PENDING`, `payment REQUESTED`(`agent_id = NULL`. `payment_method_id`는 등록 카드로 청구할 때만 그 값이고 위젯 경로·청구액 0원은 NULL이다 — 자동구매 판별자는 `agent_id`뿐이다, AP-PAY-010) 생성. 단가·매수·거래방식·배송비·총액·`pointsUsed`를 스냅샷하고 `provider_order_id`에 **요청의 `Idempotency-Key`를 그대로** 적어 커밋한다(위 `orderId` 절). **`pointsUsed = totalAmount`(카드 청구액 0원)면 토스 확정 호출 자체를 건너뛰고 바로 3번으로 간다** — 이 경우 `paymentKey`도 받지 않는다.
2. `provider_idempotency_key`를 커밋한 뒤 DB 트랜잭션 밖에서 승인을 **정확히 한 번** 호출한다 — 위젯 경로는 `POST /v1/payments/confirm(paymentKey, orderId = provider_order_id, amount = totalAmount - pointsUsed)`, 등록 카드 경로는 `POST /v1/billing/{billingKey}(customerKey, orderId = provider_order_id, amount = totalAmount - pointsUsed)`다. 빌링키는 결제수단 검증이 읽은 값을 그대로 쓰고 어떤 응답·로그에도 싣지 않는다(§1.8). 카드 청구액이 0원이면 이 단계 자체가 없다.
3. 결과 트랜잭션: 성공(또는 카드 청구액 0원) → `payment SUCCEEDED` + `order PAID` + `listing SOLD` 원자적 기록. 카드로 낸 경우 응답의 `paymentKey`를 `payment.provider_payment_key`에 저장. `pointsUsed > 0`이면 같은 트랜잭션에서 `point_transaction`(`-pointsUsed`, `PURCHASE_REDEMPTION`)을 기록하고 `user.point_balance`를 갱신한다(`ESCROW-PT-005`). 명확한 실패 → `payment FAILED` + `listing AVAILABLE`, 포인트는 차감하지 않는다. 불명확 → `payment UNKNOWN`(`unknown_since` 기록) 후 §4.3의 공통 대사 경로로 넘어간다(이 경우도 포인트는 아직 차감하지 않고 대사 확정 시점에 처리한다).
4. 알림은 결과 트랜잭션 안에 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001·002). 성공 확정은 **구매자 결제 완료 알림과 판매자 판매 알림 두 건**이며, 판매자 알림은 결제 스냅샷 금액과 티켓 전달 안내를 담는다(AP-NOTIFY-004). 더치 매물이면 그 금액이 체결 시각의 하락가다.
5. 유실 응답 복구는 §4.3과 동일하다 — 같은 `provider_idempotency_key` 재시도가 1차, `GET /v1/payments/orders/{provider_order_id}` 조회가 보조 수단이다. **원 승인은 어떤 경우에도 재전송하지 않는다.**
6. 이 주문이 나중에 전액 환불되면(판매자 취소 등) 3번에서 차감했던 `pointsUsed`만큼 `point_transaction`(`+pointsUsed`, `REDEMPTION_REVERSED`)으로 그대로 복원한다(`ESCROW-PT-005`). 카드로 낸 부분은 그 금액만 토스 취소하면 되므로 서로 겹치지 않는다.

멱등 동작: 같은 키·같은 지문의 재요청은 저장된 원 응답을 재생하고 새 결제를 만들지 않는다. 같은 키·다른 지문은 409 `IDEMPOTENCY_KEY_REUSED`다. 재생은 상태 검사보다 앞서므로 이미 `SOLD`가 된 매물에 대해서도 원 응답이 돌아온다. **첫 요청이 5xx였거나 처리 도중 끊겼으면** 저장된 응답이 없으므로(§1.5), 서버는 이 키를 `provider_order_id`로 가진 결제를 찾아 **선점·승인 없이 그 결제의 지금 상태**를 응답한다 — 주문이 있으면 201, 없으면 202 스냅샷이고 `paymentState`는 그 결제의 지금 값(`AWAITING_RESULT`·`UNDER_REVIEW`·`FAILED`·`CANCELLED`)이다. 다시 선점하면 이미 `PAYMENT_PENDING`인 매물이라 409 `LISTING_NOT_AVAILABLE`이 나가는데, 그건 첫 요청이 만든 결제의 결과가 아니기 때문이다. 그 결제가 다른 매물이나 다른 회원의 것이면 남의 결제를 보여 주지 않고 409 `IDEMPOTENCY_KEY_REUSED`다.

오류

| HTTP | `code` | 조건 |
|---|---|---|
| 400 | `IDEMPOTENCY_KEY_REQUIRED` | 멱등키 누락 |
| 403 | `FORBIDDEN` | 지목한 `paymentMethodId`가 남의 결제수단(존재를 은닉하지 않는다) |
| 404 | `PAYMENT_METHOD_NOT_FOUND` | 지목한 `paymentMethodId`가 없음. 매물 검증보다 먼저 판정한다 |
| 404 | `LISTING_NOT_FOUND` | 매물 부재 |
| 409 | `PAYMENT_METHOD_INVALID` | 지목한 결제수단이 `ACTIVE`가 아니거나 빌링키가 없거나 해지 대기 중 |
| 409 | `LISTING_NOT_AVAILABLE` | `AVAILABLE`이 아님, 행 잠금 경쟁 패배(자동 매칭·다른 구매자·예약), 또는 회차가 이미 시작함(비활성 스케줄러가 아직 숨기지 않았어도 — 아래 "회차 경과") |
| 409 | `SELF_PURCHASE_FORBIDDEN` | 판매자 자신의 구매 |
| 409 | `PRICE_CHANGED` | `expectedUnitPrice` 불일치 |
| 409 | `IDEMPOTENCY_KEY_REUSED` | 같은 키·다른 지문, 또는 그 키로 만든 결제가 다른 매물·다른 회원의 것 |
| 422 | `DELIVERY_METHOD_NOT_ALLOWED` | 매물이 허용하지 않는 거래방식 |
| 422 | `AMOUNT_MISMATCH` | 요청의 `amount`가 서버 계산 `totalAmount - pointsUsed`와 다름 |
| 422 | `VALIDATION_FAILED`(`PAYMENT_SOURCE_INVALID`) | 카드 청구액이 0보다 큰데 `paymentKey`·`paymentMethodId`가 둘 다 왔거나 둘 다 없음. `field = "paymentMethodId"`. **`AMOUNT_MISMATCH`가 먼저 판정된다** — 결제수단 없이 `amount`도 빠진 요청은 이 코드가 아니라 `AMOUNT_MISMATCH`다 |
| 422 | `PAYMENT_DECLINED` | 제공자의 명확한 거절(§4.3 분류표). 그 밖의 응답은 거절이 아니라 `UNKNOWN`이다. `payment FAILED`, `listing AVAILABLE`로 복귀 |
| 422 | `POINTS_INSUFFICIENT` | `pointsUsed`가 `totalAmount` 또는 쓸 수 있는 포인트를 초과. 결과를 확인 중인 다른 결제가 쓰기로 한 포인트는 쓸 수 없다 |
| 422 | `VALIDATION_FAILED` | 값 검증 실패 |
| 503 | `PROVIDER_UNAVAILABLE` | 원 요청 미도달이 확인된 연결 실패. `payment FAILED`, `listing AVAILABLE` |

- **요구사항**: AP-PAY-010, AP-PAY-009, AP-MATCH-007, AP-MATCH-008, AP-PAY-001, AP-PAY-003, AP-PAY-004, AP-PAY-005, AP-NOTIFY-004, AP-ORDER-001, ESCROW-PT-005

### POST /api/price-offers/{priceOfferId}/purchase

수락된 가격제안의 제안가로 결제한다. 10분 예약 창 안에서만 가능하다.

- **액터**: `USER`(제안한 구매자)
- **소유 조건**: `price_offer.id = :priceOfferId AND price_offer.buyer_id = :authUserId`. 대상 매물은 `status = 'RESERVED' AND reserved_buyer_id = :authUserId`여야 한다.
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `PRICE_OFFER:2044`)
- **`version`**: 요구하지 않는다. 단가는 `price_offer.offered_price`로 고정되어 있어 가격 보호 필드가 필요 없다.

요청

```json
{
  "paymentKey": "tviva20260826182240efgh",
  "amount": 88000,
  "deliveryMethod": "PIN",
  "pointsUsed": 0
}
```

`paymentKey`·`paymentMethodId`의 배타 규칙과 결제수단 검증은 수동구매와 같다. 등록해 둔 카드로 결제하면 `paymentKey` 대신 `paymentMethodId`를 보낸다.

응답 `201 Created`

```json
{
  "orderId": 9112,
  "orderStatus": "PAID",
  "paymentId": 33024,
  "paymentState": "PAID",
  "priceOfferId": 2044,
  "listingId": 5133,
  "unitPrice": 88000,
  "quantity": 1,
  "shippingFee": 0,
  "totalAmount": 88000,
  "pointsUsed": 0,
  "deliveryMethod": "PIN",
  "autoConfirmAt": "2026-08-30T15:00:00+09:00",
  "version": 0
}
```

승인 응답이 불명확하면 수동구매와 동일하게 `202 Accepted`이며 `listing`은 `PAYMENT_PENDING`으로 남는다. 제안가 결제도 §4.3의 공통 대사 경로(`Idempotency-Key` 재시도 → 조회 → 극히 드문 경우에만 관리자 대사)를 따른다. 재승인은 없다.

상태 선행조건

- `price_offer.status = 'ACCEPTED'`여야 한다. 그 외(`PENDING`·`PAID`·`REJECTED`·`WITHDRAWN`·`EXPIRED`)는 409 `PRICE_OFFER_NOT_PAYABLE`이다.
- `price_offer.expires_at`(10분 예약)이 지나지 않아야 한다. 지났으면 409 `RESERVATION_EXPIRED`이며, 예약 만료 스케줄러가 매물을 `AVAILABLE`로 복귀시키고 매칭을 재실행한다(AP-MATCH-001).
- 매물이 `RESERVED`가 아니거나 예약 구매자가 다르면 409 `LISTING_NOT_AVAILABLE`이다.
- 예약 창이 남아 있어도 회차가 이미 시작했으면 409 `LISTING_NOT_AVAILABLE`이다. 비활성 스케줄러(`LIST-STATE-008`)는 `RESERVED` 매물을 숨기지 않으므로, 회차 직전에 수락된 제안은 이 검사가 없으면 시작 뒤에도 결제된다.

`orderId` 규칙도 수동구매와 같다 — 프론트가 만든 UUID 하나를 위젯의 `orderId`와 이 요청의 `Idempotency-Key`에 똑같이 쓴다. 등록 카드 경로는 위젯이 없지만 같은 값을 빌링 승인의 `orderId`로 보낸다.

부수 효과: 수동구매와 동일한 단계(결제수단 검증 → 선점(`provider_order_id` = `Idempotency-Key`) → `pointsUsed` 검증 → 카드 청구액 `totalAmount - pointsUsed`로 `provider_idempotency_key` 커밋 후 승인 1회 호출(위젯 경로는 `POST /v1/payments/confirm`, 등록 카드 경로는 `POST /v1/billing/{billingKey}`. 청구액 0원이면 생략) → 결과 확정 → `pointsUsed > 0`이면 `point_transaction` 기록·환불 시 복원)를 수행하고, 추가로 성공 시 `price_offer.status = 'PAID'`를 같은 결과 트랜잭션에 기록한다. 단가는 `offered_price`이며 총액은 `offered_price × quantity + shippingFee`다(`ESCROW-PT-005`).

오류: 수동구매의 오류 집합(`POINTS_INSUFFICIENT`·`PAYMENT_SOURCE_INVALID`와 결제수단 404·403·409 포함)에서 `PRICE_CHANGED`·`SELF_PURCHASE_FORBIDDEN`을 제외하고 `403 FORBIDDEN`(타인의 가격제안), `404 PRICE_OFFER_NOT_FOUND`(어느 사용자에게도 없음), `409 PRICE_OFFER_NOT_PAYABLE`, `409 RESERVATION_EXPIRED`를 더한다.

멱등 동작도 수동구매와 같다 — 5xx 뒤 같은 키의 재요청은 앞 결제의 지금 상태를 돌려주고, 그 결제의 매물이 이 제안의 매물이 아니면 409 `IDEMPOTENCY_KEY_REUSED`다.

- **요구사항**: AP-MATCH-001(예약 만료 트리거), AP-MATCH-008, AP-PAY-001, AP-PAY-005, AP-PAY-009, AP-PAY-010, AP-NOTIFY-004, AP-ORDER-001, ESCROW-PT-005

### GET /api/orders/{orderId}

주문 상세를 조회한다. 자동구매·수동구매·제안가 결제 주문이 같은 표현을 쓴다.

- **액터**: `USER`(구매자 또는 판매자), `ADMIN`
- **소유 조건**: `order.buyer_id = :authUserId` 또는 `listing.seller_id = :authUserId`. `ADMIN`은 전체 조회가 가능하다. 그 외는 403 `FORBIDDEN`이고, 존재하지 않는 `orderId`는 404 `ORDER_NOT_FOUND`다.

응답 `200 OK` (구매자 시점)

```json
{
  "id": 9107,
  "status": "PAID",
  "version": 0,
  "buyerId": 4021,
  "sellerId": 3110,
  "listing": {
    "id": 5120,
    "performanceId": 101,
    "sessionId": 733,
    "sessionStartsAt": "2026-08-28T20:00:00+09:00",
    "seatType": "RESERVED",
    "seatGrade": "VIP",
    "floor": 1,
    "zone": "A",
    "rowNo": "12",
    "seatNumbers": [5, 7],
    "entryNo": null,
    "sellerAttestedAdjacent": true,
    "status": "SOLD"
  },
  "unitPrice": 105000,
  "quantity": 2,
  "shippingFee": 3000,
  "totalAmount": 213000,
  "deliveryMethod": "SHIPPING",
  "agentId": 4835,
  "payment": { "id": 33012, "state": "PAID" },
  "settlement": null,
  "refund": null,
  "dispute": null,
  "autoConfirmAt": "2026-08-29T20:00:00+09:00",
  "allowedActions": ["CONFIRM", "OPEN_DISPUTE"],
  "createdAt": "2026-08-26T16:42:07+09:00"
}
```

- `autoConfirmAt`은 `performance_session.starts_at + 24h`로 계산한 파생값이며 별도 컬럼이 아니다. 거래방식과 판매자의 발송 표시 시각은 이 값을 바꾸지 않는다(AP-ORDER-003).
- `settlement`는 판매자와 `ADMIN`에게만, `refund`는 구매자와 `ADMIN`에게만 노출한다. 각각 §1.13의 노출 상태(`REQUESTED`·`AWAITING_RESULT`·`SUCCEEDED`·`FAILED`·`UNDER_REVIEW`)를 쓴다.
- `allowedActions`는 §1.13의 허용 다음 행동을 요청자 역할로 필터한 값이다. 판매자 시점의 `PAID`는 `["MARK_TICKET_SENT", "CANCEL"]`, `TICKET_SENT`는 `[]`다. 구매자 시점의 `PAID`에는 `MARK_TICKET_RECEIVED`(아래 `POST /api/orders/{orderId}/ticket-received`)가 들어간다.
- `unitPrice`는 `` `order`.price `` 컬럼의 API 표기다(§1.9).
- `listing`의 좌석 칸은 `listing` 행 그대로다. 지정석은 `floor`·`rowNo`·`seatNumbers`를 싣고 `entryNo`가 `null`, 스탠딩은 `entryNo`(입장번호 배열)를 싣고 `floor`·`rowNo`가 `null`, `seatNumbers`가 `[]`다(ERD §3.6 `entry_no`).
- 빌링키·제공자 멱등키·주문 식별자·결제 키·취소 키, 그리고 SSAFY 경계의 기관거래고유번호·내부 요청 ID·제공자 거래 식별자는 어떤 역할에도 노출하지 않는다.

오류: 403 `FORBIDDEN`(당사자가 아님), 404 `ORDER_NOT_FOUND`, 401.

- **요구사항**: AP-ORDER-001, AP-ORDER-003, AP-NOTIFY-003, AP-PAY-003

### GET /api/payments/{paymentId}

결제 하나의 사용자 안전 상태를 조회한다.

- **액터**: `USER`(결제 소유 구매자), `ADMIN`
- **소유 조건**: `payment.buyer_id = :authUserId` 또는 `ADMIN`. 그 외는 403 `FORBIDDEN`이고, 존재하지 않는 `paymentId`는 404 `PAYMENT_NOT_FOUND`다.

응답 `200 OK`

```json
{
  "id": 33012,
  "state": "UNDER_REVIEW",
  "unitPrice": 105000,
  "quantity": 2,
  "shippingFee": 0,
  "totalAmount": 210000,
  "listingId": 5120,
  "agentId": 4835,
  "orderId": null,
  "refundId": null,
  "nextAction": "관리자 확인 중입니다. 확인이 끝나면 알림으로 알려 드립니다.",
  "createdAt": "2026-08-26T16:42:07+09:00",
  "listingVersion": 3
}
```

`listingVersion`은 **`ADMIN` 요청에만 포함하는 필드**다. 구매자 응답에는 나타나지 않는다. 승인 보상 환불(`refund.order_id` NULL)은 소유 애그리게이트 루트가 주문이 아니라 매물이므로, 관리자가 `POST /api/admin/refunds/{refundId}/reconcile`에 넣을 `listingVersion`을 읽을 경로가 필요하다. 이 필드가 그 유일한 경로이며, `GET /api/admin/payments/review-required` 목록에도 같은 값이 있다(§1.6의 stale-read 가드).

`state`는 §1.13의 사용자 노출 상태다.

| 내부 `payment.status` | `state` | `nextAction` 문구 |
|---|---|---|
| `REQUESTED`, `UNKNOWN` | `AWAITING_RESULT` | 결제 결과를 확인하는 중입니다. |
| `SUCCEEDED` | `PAID` | 주문 상세에서 진행 상황을 확인하세요. |
| `FAILED` | `FAILED` | 카드 승인이 거절되었습니다. 카드를 확인하고 같은 조건으로 다시 등록할 수 있습니다. |
| `REVIEW_REQUIRED` | `UNDER_REVIEW` | 관리자 확인 중입니다. |
| `CANCELLED` | `OFFSET_BY_REFUND` | 환불이 완료되어 결제가 상쇄되었습니다. |

**비노출**: `provider_idempotency_key`, `provider_order_id`, `provider_payment_key`, `unknown_since`, `idempotency_key`, `request_fingerprint`, 제공자 원문 응답. 실패 사유도 제공자 코드가 아니라 사용자 행동 안내로만 표현한다(AP-NOTIFY-003).

오류: 403 `FORBIDDEN`(당사자가 아님), 404 `PAYMENT_NOT_FOUND`, 401.

- **요구사항**: AP-PAY-005, AP-PAY-007, AP-NOTIFY-003, AP-ORDER-007

### POST /api/orders/{orderId}/ticket-sent

판매자가 티켓 발송·전달을 표시한다. 이행 표시일 뿐 구매확정이 아니다.

- **액터**: `USER`(판매자)
- **소유 조건**: `listing.seller_id = :authUserId`. 구매자·제3자 호출은 403 `FORBIDDEN`이고, 존재하지 않는 `orderId`는 404 `ORDER_NOT_FOUND`다.
- **헤더**: `Authorization` 필수. 외부 호출·정산·환불 생성이 없으므로 `Idempotency-Key`는 요구하지 않는다.
- **`version`**: 필수

요청

```json
{ "version": 0 }
```

응답 `200 OK`

```json
{ "id": 9107, "status": "TICKET_SENT", "version": 1, "autoConfirmAt": "2026-08-29T20:00:00+09:00" }
```

상태·version 선행조건: `status = 'PAID'`만 허용한다. 그 외는 409 `ORDER_NOT_MUTABLE`이며 상태를 바꾸지 않는다. `version` 불일치는 409 `VERSION_CONFLICT`다.

부수 효과: `status = TICKET_SENT`, `version + 1`. `settlement`을 만들지 않고 정산도 하지 않는다. 카드 승인금은 계속 논리적 에스크로다(AP-ORDER-001). `autoConfirmAt`은 바뀌지 않는다(AP-ORDER-003). 구매자 알림을 결과 트랜잭션 안에 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001).

오류: 403 `FORBIDDEN`(판매자가 아님), 404 `ORDER_NOT_FOUND`, 409 `ORDER_NOT_MUTABLE`, 409 `VERSION_CONFLICT`, 400 `VERSION_REQUIRED`.

- **요구사항**: AP-ORDER-001, AP-ORDER-003, AP-NOTIFY-001

### POST /api/orders/{orderId}/ticket-received

판매자가 발송 표시를 빠뜨린 주문에 구매자가 티켓 수령을 기록한다. 결과는 `POST /api/orders/{orderId}/ticket-sent`와 같은 `PAID → TICKET_SENT`이며, 구매확정이 아니다.

- **액터**: `USER`(구매자)
- **소유 조건**: `order.buyer_id = :authUserId`. 판매자·제3자 호출은 403 `FORBIDDEN`이고, 존재하지 않는 `orderId`는 404 `ORDER_NOT_FOUND`다.
- **헤더**: `Authorization` 필수. 외부 호출·정산·환불 생성이 없으므로 `Idempotency-Key`는 요구하지 않는다(§1.6).
- **`version`**: 필수
- **경로 파라미터**: `orderId` — `` `order`.id ``.

요청

```json
{ "version": 0 }
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `version` | Y | 정수. 없으면 400 `VERSION_REQUIRED`, 현재 `` `order`.version ``과 다르면 409 `VERSION_CONFLICT` |

스키마에 없는 필드가 실리면 400 `MALFORMED_REQUEST`다(요구사항 §1.2 (a)).

응답 `200 OK` — `POST /api/orders/{orderId}/ticket-sent`와 같은 모양이다.

```json
{ "id": 9107, "status": "TICKET_SENT", "version": 1, "autoConfirmAt": "2026-08-29T20:00:00+09:00" }
```

상태·version 선행조건: 검사 순서는 주문 존재(404) → 구매자 본인(403) → `version`(400·409) → 상태다. `status = 'PAID'`만 허용하며, 그 밖의 상태(판매자가 이미 표시한 `TICKET_SENT` 포함)는 409 `ORDER_NOT_MUTABLE`이고 상태를 바꾸지 않는다.

멱등성: `Idempotency-Key`가 없으므로 응답 재생도 없다. 중복 요청은 `version`이 막는다 — 첫 요청이 `version`을 올리므로 같은 본문의 재전송은 409 `VERSION_CONFLICT`, 새 `version`으로 다시 보내면 상태가 이미 `TICKET_SENT`라 409 `ORDER_NOT_MUTABLE`이다. 어느 쪽도 상태·알림을 다시 만들지 않는다. 응답을 잃은 클라이언트는 `GET /api/orders/{orderId}`로 결과를 확인한다.

부수 효과: `status = TICKET_SENT`, `version + 1`. `settlement`을 만들지 않고 구매확정도 아니다. `autoConfirmAt`은 바뀌지 않는다(AP-ORDER-003). 판매자에게 알림(`ORDER_TICKET_RECEIVED`)을 결과 트랜잭션 안에 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001). 이후 구매자 `allowedActions`는 `TICKET_SENT`의 값(`["CONFIRM", "OPEN_DISPUTE"]`)이 된다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `VERSION_REQUIRED` | 400 | 본문에 `version` 없음 |
| `MALFORMED_REQUEST` | 400 | 스키마에 없는 필드, JSON 해석 실패 |
| `FORBIDDEN` | 403 | 그 주문의 구매자가 아님 |
| `ORDER_NOT_FOUND` | 404 | `orderId`에 해당하는 주문 없음 |
| `VERSION_CONFLICT` | 409 | `version` 불일치(같은 요청의 재전송 포함) |
| `ORDER_NOT_MUTABLE` | 409 | `status ≠ PAID` |

- **요구사항**: ESCROW-STATE-010, ESCROW-STATE-001, AP-ORDER-001, AP-ORDER-003, AP-NOTIFY-001

### POST /api/orders/{orderId}/confirm

구매자가 구매확정한다. **`settlement`을 만드는 명령이므로 `version`과 `Idempotency-Key`를 모두 요구한다.**

- **액터**: `USER`(구매자)
- **소유 조건**: `order.buyer_id = :authUserId`. 그 외는 403 `FORBIDDEN`이고, 존재하지 않는 `orderId`는 404 `ORDER_NOT_FOUND`다.
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `ORDER:9107`)
- **`version`**: 필수

요청

```json
{ "version": 1 }
```

응답 `200 OK`

```json
{
  "id": 9107,
  "status": "CONFIRMED",
  "version": 2,
  "settlement": {
    "id": 771,
    "state": "REQUESTED",
    "amount": 213000
  }
}
```

상태·version 선행조건

- `status = TICKET_SENT`여야 한다(`ESCROW-STATE-002`). `PAID`를 포함한 그 외는 409 `ORDER_NOT_MUTABLE`이다. 판매자가 전달을 표시하지 않은 주문은 구매자가 먼저 `POST /api/orders/{orderId}/ticket-received`로 수령을 기록한다.
- 해당 주문에 `OPEN` 분쟁이 있으면 409 `ORDER_DISPUTED`다. 분쟁은 자동확정과 정산을 중단한다.
- `version` 불일치는 409 `VERSION_CONFLICT`다.

부수 효과와 순서

1. 한 트랜잭션에서 `order CONFIRMED`(`version + 1`)와 `settlement REQUESTED`를 원자적으로 기록한다. `amount = order.total_amount`(상품금액 + 배송비, 수수료 0원)다(AP-ORDER-002). 판매자는 매물 등록 시점에 이미 인증 계좌를 갖고 있으므로(`LIST-REG-007`) `settlement.linked_account_id`는 이 시점에 바로 채워진다 — 계좌를 기다리며 보류되는 경우가 없다(2026-09-01 개정).
2. 커밋 이후 §1.7의 마커 절차로 `financial_operation(SETTLEMENT, ACCOUNT_TRANSFER)`를 만들고 **DB 트랜잭션 밖에서** 플랫폼 정산 계좌 → 판매자 인증 계좌 이체를 한 번 실행한다. 받는 계좌는 이체 시점에 인증된 계좌이며 `settlement.linked_account_id`를 그 계좌로 다시 적는다. 이체 요약 텍스트에 `settlement.provider_request_id`를 기록해 유실 응답을 거래 내역으로 대사한다(AP-ORDER-004·AP-ORDER-008).
3. 이체 실패는 `order CONFIRMED`를 되돌리지 않는다.
4. 구매자·판매자 각각에게 알림과 발송 대기 항목을 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001).

멱등 동작: 같은 키·같은 지문의 재요청은 원 응답을 재생하며 두 번째 `settlement`을 만들지 않는다(`ux_settlement_order`가 마지막 방어선). 같은 키·다른 지문은 409 `IDEMPOTENCY_KEY_REUSED`다.

오류: 403 `FORBIDDEN`(구매자가 아님), 404 `ORDER_NOT_FOUND`, 409 `ORDER_NOT_MUTABLE`, 409 `ORDER_DISPUTED`, 409 `VERSION_CONFLICT`, 409 `IDEMPOTENCY_KEY_REUSED`, 400 `VERSION_REQUIRED`, 400 `IDEMPOTENCY_KEY_REQUIRED`.

- **요구사항**: AP-ORDER-001, AP-ORDER-002, AP-ORDER-004, AP-ORDER-008, AP-NOTIFY-001

### POST /api/orders/{orderId}/cancel

판매자가 티켓 전송 전에 주문을 취소한다. **`refund`를 만드는 명령이므로 `version`과 `Idempotency-Key`를 모두 요구한다.**

- **액터**: `USER`(판매자)
- **소유 조건**: `listing.seller_id = :authUserId`. **구매자에게는 이 경로가 없다.** 구매자가 호출하면 소유 조건 불일치로 403 `FORBIDDEN`이다. 결제 후 단순 변심 취소는 기능 자체가 존재하지 않는다(AP-ORDER-001).
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `ORDER:9107`)
- **`version`**: 필수

요청

```json
{ "version": 0, "reason": "좌석 중복 판매로 이행이 불가합니다." }
```

`reason`은 1–500자 필수이며 구매자 알림 본문에 인용한다.

응답 `200 OK`

```json
{
  "id": 9107,
  "status": "REFUND_PENDING",
  "version": 1,
  "refund": {
    "id": 512,
    "state": "REQUESTED",
    "cause": "SELLER_CANCEL",
    "amount": 213000
  },
  "penalty": {
    "id": 88,
    "status": "REQUESTED",
    "amount": 21300
  }
}
```

상태·version 선행조건

- `status = 'PAID'`만 허용한다. `TICKET_SENT` 이후는 409 `ORDER_NOT_CANCELLABLE`이다(AP-ORDER-005).
- `version` 불일치는 409 `VERSION_CONFLICT`다.

부수 효과와 순서

1. 한 트랜잭션에서 `order REFUND_PENDING`(`version + 1`)과 `refund REQUESTED`(`cause = SELLER_CANCEL`, `amount = payment.total_amount`, 배송비 포함 전액, `provider_idempotency_key` 커밋)를 원자적으로 기록한다. **구매자의 계좌 연결 여부는 무관하다** — 환불은 원 결제의 `payment.provider_payment_key`를 대상으로 한 카드 결제 취소이며 보류 개념이 없다(AP-PAY-011).
2. 커밋 이후 DB 트랜잭션 밖에서 `POST /v1/payments/{paymentKey}/cancel(cancelReason)`을 한 번 호출한다(`cancelAmount` 생략 = 전액 취소). **`linked_account`는 필요 없다.** 전액을 포인트로 낸 주문은 취소할 카드가 없으므로 이 호출을 건너뛴다.
3. 취소 성공 시 같은 트랜잭션에서 `refund SUCCEEDED`(`provider_cancel_key` 기록, 전액 포인트면 NULL) + `payment CANCELLED` + `order CANCELLED`를 기록하고 쓴 포인트를 복원한다(AP-ORDER-007, `ESCROW-PT-005`).
4. **환불과 별개로, 같은 요청 처리 안에서 `cancellation_penalty` 청구를 시작한다(2026-09-01 신설, `ESCROW-PT-001`).** `amount = floor(payment.total_amount × 0.1)`로 행을 커밋하고, 판매자의 활성 결제수단으로 `POST /v1/billing/{billingKey}`를 호출한다. 제공자 `orderId`에는 커밋해 둔 `provider_idempotency_key`를 그대로 써서 재시도마다 같은 값을 보낸다. **이 청구의 성패는 위 1~3단계의 환불 실행을 절대 막지 않는다** — 환불이 먼저 확정된 뒤 별도로 진행된다. 청구가 `SUCCEEDED`로 확정되는 순간 그 전액이 `point_transaction`(`PENALTY_COMPENSATION`)으로 구매자에게 적립되고 `user.point_balance`가 갱신된다(`ESCROW-PT-003`). 유실·실패 복구는 자동구매 카드 승인과 같은 사다리를 쓴다 — 같은 `provider_idempotency_key` 재시도(1차) → 판별 불가 시 `REVIEW_REQUIRED`(`ESCROW-PT-002`). 다만 응답을 잃은 청구는 다시 보내기 전에 주문 조회부터 한다. 청구할 카드를 그때그때 고르므로 그사이 판매자가 카드를 바꿨으면 같은 키라도 다른 카드로 나가기 때문이다. 조회로 앞 청구가 없다고 확인된 때만 다시 청구한다.
5. 판매자 취소는 신뢰도 불이익 대상으로 기록한다. `review_score` 계산은 리뷰·신뢰도 서비스의 책임이다.
6. 구매자 알림을 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001).

유실 응답 복구는 §1.7 (1)과 동일하다 — 같은 `provider_idempotency_key`로 재시도가 1차 수단이다(환불·페널티 각자 자기 `provider_idempotency_key`를 쓴다).

오류: 403 `FORBIDDEN`(판매자가 아님), 404 `ORDER_NOT_FOUND`, 409 `ORDER_NOT_CANCELLABLE`, 409 `VERSION_CONFLICT`, 409 `IDEMPOTENCY_KEY_REUSED`, 422 `VALIDATION_FAILED`(`reason` 누락), 400 `VERSION_REQUIRED`, 400 `IDEMPOTENCY_KEY_REQUIRED`, 503 `PROVIDER_UNAVAILABLE` / `PROVIDER_RESULT_UNKNOWN`. 위 오류 표는 환불(1~3단계) 기준이며, 페널티 청구(4단계) 실패는 이 응답의 HTTP 상태에 영향을 주지 않는다 — `penalty.status`로만 드러난다.

- **요구사항**: AP-ORDER-005, AP-ORDER-007, AP-ORDER-008, AP-PAY-011, AP-NOTIFY-001, AP-ORDER-001(구매자 변심 취소 부재), ESCROW-PT-001, ESCROW-PT-002, ESCROW-PT-003

### POST /api/orders/{orderId}/disputes

구매자가 자동확정 전에 분쟁을 제기한다.

- **액터**: `USER`(구매자)
- **소유 조건**: `order.buyer_id = :authUserId`. 그 외는 403 `FORBIDDEN`이고, 존재하지 않는 `orderId`는 404 `ORDER_NOT_FOUND`다.
- **헤더**: `Authorization` 필수. `Content-Type: multipart/form-data`. 외부 호출·정산·환불 생성이 없으므로 `Idempotency-Key`는 요구하지 않는다.
- **`version`**: 필수(주문 상태를 `DISPUTED`로 바꾼다)

요청(`multipart/form-data`)

| 파트 이름 | 반복 | 필수 | 검증 |
|---|---|---|---|
| `payload`(JSON) | 1회 | Y | 아래 스키마 |
| `evidence`(파일) | 최대 4회 | N | 이미지와 영상이 같은 파트 이름을 공유하고 서버가 **실제 MIME**으로 분류한다. 이미지 최대 3장·장당 5MB(`image/jpeg`·`image/png`), 영상 최대 1개·20MB·재생 30초(`video/mp4`) |

검증 순서와 위반 코드는 `docs/api/order-api.md` §5(분쟁 접수의 요청 모양·검증표)가 정본이며 여기서 다시 쓰지 않는다. 확장자가 아니라 실제 MIME으로 판정하고, 하나라도 걸리면 어떤 파일도 디스크에 쓰지 않는다.

```json
{
  "version": 0,
  "reason": "FALSE_ADJACENCY",
  "description": "같은 열이라고 안내받았으나 실제로는 통로를 사이에 둔 좌석이었습니다."
}
```

`reason`은 `TICKET_NOT_DELIVERED`, `TICKET_INFO_MISMATCH`, `FALSE_ADJACENCY`, `UNUSABLE_OR_DUPLICATE_TICKET`, `FALSE_FACE_VALUE`, `OTHER` 여섯 개 중 하나다. `description`은 1–1000자 필수다.

응답 `201 Created`

```json
{
  "id": 88,
  "orderId": 9107,
  "reason": "FALSE_ADJACENCY",
  "status": "OPEN",
  "resolution": null,
  "version": 0,
  "evidence": [
    { "id": 301, "originalName": "seat-a.jpg", "mimeType": "image/jpeg", "size": 1843200 },
    { "id": 302, "originalName": "seat-b.png", "mimeType": "image/png", "size": 2201044 },
    { "id": 304, "originalName": "entrance.mp4", "mimeType": "video/mp4", "size": 18874368 }
  ],
  "order": { "id": 9107, "status": "DISPUTED", "version": 1 },
  "createdAt": "2026-08-29T10:12:00+09:00"
}
```

파일 경로는 노출하지 않는다. 증빙 파일은 `GET /api/disputes/{disputeId}/evidence/{evidenceId}`로만 내려받으며, 그 엔드포인트는 `docs/api/order-api.md` §4가 정본이다.

상태·version 선행조건

- `order.status ∈ {PAID, TICKET_SENT, CONFIRMED}`여야 한다. 그 외(`DISPUTED`, `REFUND_PENDING`, `CANCELLED`, `REFUNDED`)는 409 `ORDER_NOT_MUTABLE`이다.

| 주문 상태 | 접수 가능 | 추가 조건 |
|---|---|---|
| `PAID`, `TICKET_SENT` | 가능 | 공연 시작 +24시간 전 |
| `CONFIRMED` | 조건부 가능 | 공연 시작 +24시간이 아직 지나지 않았고 **그리고** 그 주문의 `settlement` 외부 이체가 아직 실행되지 않았을 것 |
| `DISPUTED`, `REFUND_PENDING`, `CANCELLED`, `REFUNDED` | 불가 | — |

- `CONFIRMED`를 받는 여덟 번째 화살표는 `ESCROW-STATE-006`이 확정했고, 정산 이체를 공연 시작 +24시간까지 미루는 `ESCROW-STATE-009`가 그 창을 실제로 열어 준다. 정본 서술은 `docs/api/order-api.md` §6.3이다.
- 공연 시작 +24시간(`sessionStartsAt + 24h`)을 지났으면 상태와 무관하게 409 `AUTO_CONFIRM_PASSED`다. 없는 기능(404)이 아니라 시한이 지난 상태 충돌이다(AP-ORDER-003, `ESCROW-DISPUTE-005`).
- `CONFIRMED` 주문의 `settlement` 외부 이체가 이미 실행되었으면 409 `SETTLEMENT_ALREADY_TRANSFERRED`다. 판매자에게 나간 돈을 되찾을 수단이 없다. 접수는 주문 행을 잠그고 판단하고 이체 선점도 같은 행을 먼저 잠그므로, 시한 직전에 둘이 겹치면 먼저 잠근 쪽이 이긴다(ERD §5.5 "이체 발행 선점").
- 같은 주문에 `OPEN` 분쟁이 있으면 409 `DISPUTE_ALREADY_OPEN`, `RESOLVED` 분쟁이 있으면 409 `DISPUTE_ALREADY_RESOLVED`다. 주문당 분쟁은 이력을 통틀어 하나이며 심사 결과를 뒤집는 경로를 만들지 않는다(`ESCROW-DISPUTE-004`).
- `version` 불일치는 409 `VERSION_CONFLICT`다.

동결된 연석 규칙 검증 (`reason = FALSE_ADJACENCY`)

- 대상 매물이 `seat_type = 'RESERVED'`이고 `quantity >= 2`여야 한다. `STANDING`은 연석에 참여하지 않으므로 422 `ADJACENCY_NOT_APPLICABLE`이다.
- 매물의 `seller_attested_adjacent = true`여야 한다. 판매자가 보증하지 않은 매물에는 허위 연석 분쟁이 성립하지 않으므로 422 `ADJACENCY_NOT_ATTESTED`다.
- 검증은 같은 회차·층·구역·열 여부와 좌석번호 존재·중복 없음까지다. **좌석번호의 산술적 연속성은 검사하지 않으며, 번호가 연속이 아니라는 사실만으로 허위 연석을 추론하지 않는다.** 판매자 표기를 신뢰하는 동결 규칙이며 관리자 판정도 같은 원칙을 따른다.

부수 효과

1. 한 트랜잭션에서 `dispute`(`status = OPEN`, `version = 0`), `dispute_evidence` 행들, `order DISPUTED`(`version + 1`)를 기록한다.
2. **자동확정 스케줄러와 정산을 중단한다.** `DISPUTED` 주문은 자동확정 후보에서 제외되고 `settlement`을 만들지 않는다(AP-ORDER-003). `CONFIRMED`에서 접수된 경우 이미 만들어진 `settlement` 행은 삭제하지 않고 이체만 보류한다(`ESCROW-STATE-006`).
3. 구매자·판매자·관리자 알림을 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001).
4. 외부 호출 0회.

오류: 403 `FORBIDDEN`(구매자가 아님), 404 `ORDER_NOT_FOUND`, 409 `ORDER_NOT_MUTABLE`, 409 `AUTO_CONFIRM_PASSED`, 409 `DISPUTE_ALREADY_OPEN`, 409 `DISPUTE_ALREADY_RESOLVED`, 409 `SETTLEMENT_ALREADY_TRANSFERRED`, 409 `VERSION_CONFLICT`, 422 `ADJACENCY_NOT_APPLICABLE`, 422 `ADJACENCY_NOT_ATTESTED`, 422 `EVIDENCE_TOO_MANY`, 422 `EVIDENCE_TOO_LARGE`, 422 `EVIDENCE_TYPE_NOT_ALLOWED`, 422 `VIDEO_TOO_MANY`, 422 `VIDEO_TOO_LONG`, 422 `VALIDATION_FAILED`, 400 `VERSION_REQUIRED`.

- **요구사항**: AP-ORDER-006, AP-ORDER-003, AP-MATCH-005(연석 규칙), AP-NOTIFY-001, `ESCROW-STATE-006`·`ESCROW-STATE-009`·`ESCROW-DISPUTE-003`·`ESCROW-DISPUTE-004`(허용 상태 확장·영상 증빙)

---

## 5. 관리자 API

`ADMIN` 역할만 접근한다. `USER` 토큰의 호출은 `403 FORBIDDEN`이다(역할 불일치). 이 절의 404는 `ADMIN`에게도 존재하지 않는 식별자에만 쓴다.

관리자 대사는 **정상 성공 전이 또는 정상 실패 전이로만** `REVIEW_REQUIRED`를 해소한다. 관리자 전용 상태를 새로 만들지 않고, 어떤 대사도 새 승인·새 이체를 발행하지 않는다(AP-REC-001·AP-ORDER-008). 대사 근거 조회는 `HISTORY_LOOKUP` 자식 작업으로만 수행한다.

모든 대사 명령은 `Idempotency-Key`와 §1.6의 **소유 versioned 리소스 `version`** 을 함께 요구한다.

### GET /api/admin/payments/review-required

관리자 확인이 필요한 결제 목록을 조회한다.

- **액터**: `ADMIN`
- **소유 조건**: 없음(관리자 전역 조회)
- **쿼리**: `cursor`, `limit`(기본 20, 최대 100)
- **정렬**: `updated_at ASC, id ASC`(오래 기다린 건 먼저)

응답 `200 OK`

```json
{
  "items": [
    {
      "paymentId": 33012,
      "state": "UNDER_REVIEW",
      "path": "AUTOMATIC",
      "performanceTitle": "뮤지컬 〈시카고〉",
      "buyerId": 4021,
      "buyerNickname": "앞열헌터",
      "listingId": 5120,
      "listingStatus": "PAYMENT_PENDING",
      "listingVersion": 3,
      "agentId": 4835,
      "agentStatus": "PAYMENT_PENDING",
      "unitPrice": 105000,
      "quantity": 2,
      "shippingFee": 0,
      "totalAmount": 210000,
      "unknownSince": "2026-08-26T16:42:09+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

- `path`는 `AUTOMATIC`(자동구매) 또는 `MANUAL`(수동구매·가격제안 결제)이며 **`payment.agent_id`만의 파생값이다** — `payment_method_id`는 사람이 등록 카드로 사는 경우에도 채워지므로 판별에 쓰지 않는다(AP-PAY-010). 토스페이먼츠 전환 이후 세 경로 모두 같은 대사 경로(§4.3)를 쓰므로 `path`는 원인 분류가 아니라 표시용 구분일 뿐이다.
- `listingVersion`은 대사 명령에 그대로 넣는 값이다(§1.6).
- `unknownSince`는 `payment.unknown_since`다. **`payment`는 `financial_operation`을 쓰지 않으므로 `operationRef`가 없다** — `provider_idempotency_key`·`provider_order_id`·`provider_payment_key`는 어떤 응답에도 노출하지 않는다(§1.8). 이 목록에 오르는 건은 `Idempotency-Key` 재시도와 `GET /v1/payments/orders/{provider_order_id}` 조회로도 판별되지 않은 극히 드문 경우다.

조회 전용이므로 상태 변경과 제공자 호출이 없다. 오류: 401, 403 `FORBIDDEN`, 400 `MALFORMED_REQUEST`, 422 `VALIDATION_FAILED`.

- **요구사항**: AP-PAY-007, AP-REC-001

### POST /api/admin/payments/{paymentId}/reconcile

`REVIEW_REQUIRED` 결제를 성공 또는 실패로 확정한다.

- **액터**: `ADMIN`
- **소유 조건**: 없음
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `PAYMENT:33012`)
- **`version`**: `listingVersion` 필수(§1.6 — 이 대사로 `listing`이 `SOLD` 또는 `AVAILABLE`로 전이한다)

요청

```json
{
  "listingVersion": 3,
  "outcome": "SUCCEEDED",
  "note": "GET /v1/payments/orders/{orderId} 조회에서 결제 완료를 확인했습니다."
}
```

`outcome`은 `SUCCEEDED` 또는 `FAILED`뿐이다. 그 외 값은 422 `VALIDATION_FAILED`다. `note`는 1–500자 필수이며, 판정한 관리자·대상·결과와 함께 판정과 같은 트랜잭션에서 `admin_reconciliation_audit`에 남긴다. 응답이나 목록에는 나오지 않는다. 정산·환불·페널티 판정도 같다.

응답 `200 OK` — `outcome = SUCCEEDED`

```json
{
  "paymentId": 33012,
  "state": "PAID",
  "orderId": 9107,
  "listing": { "id": 5120, "status": "SOLD", "version": 4 },
  "agent": { "id": 4835, "status": "DONE", "version": 2 }
}
```

응답 `200 OK` — `outcome = FAILED`

```json
{
  "paymentId": 33012,
  "state": "FAILED",
  "orderId": null,
  "listing": { "id": 5120, "status": "AVAILABLE", "version": 4 },
  "agent": { "id": 4835, "status": "PAYMENT_FAILED", "version": 2 }
}
```

상태·version 선행조건

- `payment.status = 'REVIEW_REQUIRED'`여야 한다. 그 외는 409 `PAYMENT_NOT_REVIEWABLE`이다.
- `listingVersion` 불일치는 409 `VERSION_CONFLICT`다.

부수 효과

- `SUCCEEDED`: 한 트랜잭션에서 `payment SUCCEEDED` + `order PAID` + `listing SOLD` + (자동구매면) `agent DONE`을 기록한다. AP-PAY-003과 동일한 결과다. 수동·제안 결제(`agent_id = NULL`)는 에이전트 전이가 없다.
- `FAILED`: 한 트랜잭션에서 `payment FAILED` + `listing AVAILABLE` + (자동구매면) `agent PAYMENT_FAILED`를 기록한다. AP-PAY-004와 동일한 결과이며, 커밋 이후 그 매물에 대해 다음 후보 매칭을 실행한다.
- **새 승인 호출은 없다.** `payment`는 `financial_operation`을 쓰지 않으므로(§1.7) 이 명령이 확정하는 것은 `payment.status` 자체다. 제공자 `paymentKey`는 이 명령으로 들어오지 않아 `provider_payment_key`가 비어 남는다 — 그 결제를 나중에 환불하면 환불 실행이 `GET /v1/payments/orders/{provider_order_id}`로 키를 찾아 채운 뒤 취소한다. 조회가 응답을 남기지 않으면 환불은 `UNKNOWN`으로 재전송 주기를 타고, 제공자가 승인된 적 없다고 답하면 취소하지 않고 `REVIEW_REQUIRED`로 넘긴다. 근거는 관리자가 `GET /v1/payments/orders/{provider_order_id}` 조회나 제공자 콘솔의 out-of-band 증빙으로 확보한다 — 자동구매·수동구매·가격제안 세 경로 모두 같은 조회 API를 쓴다(§4.3).
- 구매자 알림을 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001, AP-NOTIFY-003 — 제공자 비밀값 없이 상태와 다음 행동만). `SUCCEEDED` 판정은 체결이 그때 성립하므로 판매자 판매 알림도 함께 저장한다(AP-NOTIFY-004).

멱등 동작: 같은 키·같은 지문은 원 응답 재생, 다른 지문은 409 `IDEMPOTENCY_KEY_REUSED`다.

오류: 403 `FORBIDDEN`, 404 `PAYMENT_NOT_FOUND`, 409 `PAYMENT_NOT_REVIEWABLE`, 409 `VERSION_CONFLICT`, 409 `IDEMPOTENCY_KEY_REUSED`, 422 `VALIDATION_FAILED`, 400 `VERSION_REQUIRED`, 400 `IDEMPOTENCY_KEY_REQUIRED`.

- **요구사항**: AP-REC-001, AP-PAY-003, AP-PAY-004, AP-PAY-007, AP-NOTIFY-003, AP-NOTIFY-004

### POST /api/admin/disputes/{disputeId}/resolve

관리자가 분쟁을 판정한다. `BUYER_WON`은 `refund`를, `SELLER_WON`은 `settlement`을 만든다.

- **액터**: `ADMIN`
- **소유 조건**: 없음
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `DISPUTE:88`)
- **`version`**: `dispute.version`과 `orderVersion`을 모두 요구한다. 분쟁과 주문 두 행이 함께 전이하기 때문이다.

요청

```json
{
  "version": 0,
  "orderVersion": 1,
  "resolution": "BUYER_WON",
  "note": "좌석 배치도와 증빙 사진으로 통로 사이 좌석임을 확인했습니다."
}
```

`resolution`은 `BUYER_WON` 또는 `SELLER_WON`뿐이다. 부분환불·분쟁 상담 같은 제3의 판정은 존재하지 않는다.

`note`는 선택 판정 근거다. 공백만 입력하면 저장하지 않으며, 앞뒤 공백을 제거한 뒤 최대 500자까지 허용한다. 저장된 메모와 `resolvedBy`는 관리자 분쟁 상세에만 노출하고 `resolvedAt`은 거래 당사자 상세에도 노출한다.

응답 `200 OK` — `BUYER_WON` (사유가 `FALSE_ADJACENCY`이고 판매자의 두 번째 확정 위반)

```json
{
  "disputeId": 88,
  "status": "RESOLVED",
  "resolution": "BUYER_WON",
  "version": 1,
  "resolvedAt": "2026-08-29T14:20:00+09:00",
  "order": { "id": 9107, "status": "REFUND_PENDING", "version": 2 },
  "refund": {
    "id": 514,
    "state": "REQUESTED",
    "cause": "DISPUTE_BUYER_WON",
    "amount": 213000
  },
  "penalty": null,
  "sanction": {
    "violationId": 27,
    "type": "FALSE_ADJACENCY",
    "sequenceNo": 2,
    "sellerStatus": "TEMPORARILY_SUSPENDED",
    "sellSuspendedUntil": "2026-09-28T14:20:00+09:00",
    "suspendedListingCount": 4
  }
}
```

응답 `200 OK` — `SELLER_WON`

```json
{
  "disputeId": 88,
  "status": "RESOLVED",
  "resolution": "SELLER_WON",
  "version": 1,
  "resolvedAt": "2026-08-29T14:31:00+09:00",
  "order": { "id": 9107, "status": "CONFIRMED", "version": 2 },
  "settlement": { "id": 774, "state": "REQUESTED", "amount": 213000 },
  "penalty": null,
  "sanction": null
}
```

`penalty`는 판매자 귀책 사유(`TICKET_NOT_DELIVERED`·`TICKET_INFO_MISMATCH`·`UNUSABLE_OR_DUPLICATE_TICKET`·`FALSE_FACE_VALUE`)의 `BUYER_WON`에서만 채워지며 모양은 판매자 취소 응답(`POST /api/orders/{orderId}/cancel`)의 `penalty`와 같다 — 예: `{ "id": 61, "status": "REQUESTED", "amount": 21300 }`(`ESCROW-PT-004`). 그 밖의 판정은 `null`이다.

상태·version 선행조건

- `dispute.status = 'OPEN'`여야 한다. `RESOLVED`는 409 `DISPUTE_NOT_OPEN`이다.
- `order.status = 'DISPUTED'`여야 한다. 아니면 409 `ORDER_NOT_MUTABLE`이다.
- `version` 또는 `orderVersion` 불일치는 409 `VERSION_CONFLICT`다.

부수 효과 — `BUYER_WON`

1. 한 트랜잭션에서 `dispute RESOLVED`(`resolution`, `resolution_note`, `resolved_by`, `resolved_at`, `version + 1`), `order REFUND_PENDING`(`version + 1`), `refund REQUESTED`(`cause = DISPUTE_BUYER_WON`, `amount = order.total_amount`, `provider_idempotency_key` 커밋)를 기록한다. 상품금액과 배송비 전액이며 판매자에게 정산하지 않는다.
2. `reason = FALSE_ADJACENCY`인 경우에만 제재를 같은 트랜잭션에 기록한다.
   - `seller_violation`을 `sequence_no = 기존 확정 횟수 + 1`로 삽입한다(`ux_seller_violation_dispute`가 한 분쟁의 이중 제재를 막는다).
   - 1회는 7일, 2회는 30일 `TEMPORARILY_SUSPENDED`(`sell_suspended_until` 기록), 3회 이상은 `PERMANENTLY_SUSPENDED`(`sell_suspended_until` NULL)다.
   - 판매자의 **`AVAILABLE` 매물 전부**를 `SUSPENDED_BY_POLICY`로 바꾼다. 이 매물은 에이전트 매칭에서 제외된다.
   - **진행 중 주문과 이미 예약된 가격제안은 취소하지 않는다.** `PAYMENT_PENDING`·`RESERVED`·`SOLD` 매물도 건드리지 않는다.
   - **벌금·보증금·잔액 차감·추가 금전 공제는 없고 `review_score`도 직접 차감하지 않는다.**
   - 임시 정지가 끝나면 매물은 자동 재판매되지 않는다. 판매자가 판매자 소유 매물 변경 계약(자동구매 엔드포인트 집합 밖)으로 **직접, 항상 수동으로** 재활성화한다.
3. 다른 사유(`TICKET_NOT_DELIVERED` 등)의 `BUYER_WON`은 제재를 기록하지 않는다(`sanction: null`). 판매자 위반 유형은 `FALSE_ADJACENCY` 하나뿐이다.
4. 조기 확정으로 만든 `settlement REQUESTED`는 같은 트랜잭션에서 닫는다. 이체 전이면 `FAILED`다. 이체를 이미 발행했으면 정산과 환불을 둘 다 `REVIEW_REQUIRED`로 두어 환불을 자동으로 보내지 않는다(응답의 `refund.state`가 `REVIEW_REQUIRED`). 같은 거래에 정산과 환불이 둘 다 나가지 않게 사람이 판매자 회수와 함께 정하며, 구매자·판매자 알림도 "운영팀이 확인한 뒤"로 바뀐다.
   - 판매자 귀책 사유(`TICKET_NOT_DELIVERED`·`TICKET_INFO_MISMATCH`·`UNUSABLE_OR_DUPLICATE_TICKET`·`FALSE_FACE_VALUE`)이면 같은 트랜잭션에 `cancellation_penalty REQUESTED`(`amount = floor(order.total_amount × 0.1)`, `provider_idempotency_key` 커밋)를 기록한다. 판매자 취소와 같은 행이며 청구·복구·구매자 포인트 적립도 같다(`ESCROW-PT-001`~`004`). 판매자 판정 알림에 그 금액을 적는다.
   - `FALSE_ADJACENCY`(판매 정지로 처벌)와 `OTHER`(귀책 불명)에는 페널티가 없다.
4. 커밋 이후 DB 트랜잭션 밖에서 `POST /v1/payments/{paymentKey}/cancel(cancelReason)`을 한 번 호출해 원 결제를 전액 취소한다(`payment.provider_payment_key`가 대상). **구매자의 계좌 연결 여부는 무관하며 보류 개념이 없다**(AP-PAY-011).
5. 취소 성공 시 같은 트랜잭션에서 `refund SUCCEEDED`(`provider_cancel_key` 기록) + `payment CANCELLED` + `order REFUNDED`를 기록한다(AP-ORDER-007).

부수 효과 — `SELLER_WON`

1. 한 트랜잭션에서 `dispute RESOLVED`, `order CONFIRMED`(`version + 1`), `settlement REQUESTED`(전액)를 기록한다.
2. 커밋 이후 정산 이체를 §1.7 절차로 한 번 실행한다. 제재는 기록하지 않는다.

두 경우 모두 구매자와 판매자에게 각각 알림을 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001).

**연석 판정의 금지 사항**: 좌석번호가 연속이 아니라는 사실만으로 허위 연석을 인정하지 않는다. 판정 근거는 같은 회차·층·구역·열 표기, 증빙, 채팅 기록이며 번호의 산술적 연속성은 근거가 아니다.

오류: 403 `FORBIDDEN`, 404 `DISPUTE_NOT_FOUND`, 409 `DISPUTE_NOT_OPEN`, 409 `ORDER_NOT_MUTABLE`, 409 `VERSION_CONFLICT`, 409 `IDEMPOTENCY_KEY_REUSED`, 422 `VALIDATION_FAILED`(`resolution`·`note`), 400 `VERSION_REQUIRED`, 400 `IDEMPOTENCY_KEY_REQUIRED`.

- **요구사항**: AP-ORDER-006, AP-ORDER-007, AP-ORDER-008, AP-PAY-011, AP-MATCH-005, AP-NOTIFY-001, ESCROW-DISPUTE-007, ESCROW-PT-004

### GET /api/admin/settlements/review-required

관리자 확인이 필요한 정산 목록을 조회한다.

- **액터**: `ADMIN`
- **소유 조건**: 없음(관리자 전역 조회)
- **쿼리**: `cursor`, `limit`(기본 20, 최대 100)
- **정렬**: `updated_at ASC, id ASC`(오래 기다린 건 먼저)

응답 `200 OK`

```json
{
  "items": [
    {
      "settlementId": 771,
      "state": "UNDER_REVIEW",
      "reason": "RESULT_UNKNOWN",
      "operationRef": 90112,
      "orderId": 9107,
      "orderStatus": "CONFIRMED",
      "orderVersion": 2,
      "performanceTitle": "뮤지컬 〈시카고〉",
      "sellerId": 3307,
      "sellerNickname": "막공지기",
      "amount": 213000,
      "waitingSince": "2026-08-30T09:01:12+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

- `reason`은 관리자가 무엇을 확인해야 하는지 가르는 값이다. 저장된 상태가 아니라 가장 최근 `ACCOUNT_TRANSFER` 작업에서 파생하며, 제공자 거절 코드는 싣지 않는다(§1.8).

| `reason` | 파생 조건 | 뜻 |
|---|---|---|
| `RESULT_UNKNOWN` | 작업이 있고 `FAILED`가 아니다 | 이체를 보냈지만 결과를 모른다. **이미 나갔을 수 있으니 거래 내역을 확인하기 전에 실패로 확정하지 않는다** |
| `RETRY_EXHAUSTED` | 작업이 `FAILED`다 | 은행이 매번 거절했다. 나간 돈이 없다 |
| `ACCOUNT_MISSING` | 작업이 없다 | 보낼 인증 계좌를 찾지 못했다. 나간 돈이 없다 |

- `operationRef`는 그 `ACCOUNT_TRANSFER` 작업의 `financial_operation.id`다(§1.8). `ACCOUNT_MISSING`이면 `null`이다.
- `orderVersion`은 아래 대사 명령에 그대로 넣는 값이다(§1.6).
- `waitingSince`는 확인 대기가 된 시각(`settlement.updated_at`)이다.

조회 전용이므로 상태 변경과 제공자 호출이 없다. 오류: 401, 403 `FORBIDDEN`, 400 `MALFORMED_REQUEST`, 422 `VALIDATION_FAILED`.

- **요구사항**: AP-REC-001, AP-ORDER-008

### POST /api/admin/settlements/{settlementId}/reconcile

`REVIEW_REQUIRED` 정산을 성공 또는 실패로 확정한다.

- **액터**: `ADMIN`
- **소유 조건**: 없음
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `SETTLEMENT:771`)
- **`version`**: `orderVersion` 필수(§1.6 — 소유 `order`의 `version`)

요청

```json
{
  "orderVersion": 2,
  "outcome": "SUCCEEDED",
  "note": "플랫폼 계좌 거래 내역에서 내부 요청 ID 요약으로 원거래를 확인했습니다."
}
```

응답 `200 OK`

```json
{
  "settlementId": 771,
  "state": "SUCCEEDED",
  "amount": 213000,
  "order": { "id": 9107, "status": "CONFIRMED", "version": 2 },
  "completedAt": "2026-08-30T09:10:00+09:00"
}
```

상태·version 선행조건

- `settlement.status = 'REVIEW_REQUIRED'`여야 한다. 그 외는 409 `SETTLEMENT_NOT_REVIEWABLE`이다.
- `orderVersion` 불일치는 409 `VERSION_CONFLICT`다.

부수 효과

- `SUCCEEDED`: `settlement SUCCEEDED`와 소유 `financial_operation` `SUCCEEDED`를 기록한다. `order`는 `CONFIRMED`에 머무르며 상태가 바뀌지 않는다(`version`은 증가하지 않는다 — 대사 대상은 `settlement`이고 `orderVersion`은 낙관적 잠금 값이다).
- `FAILED`: `settlement FAILED`를 기록한다. `order CONFIRMED`는 되돌리지 않는다(AP-ORDER-004). 재시도는 이 엔드포인트가 직접 하지 않는다 — 오직 **새 `PREPARED` `ACCOUNT_TRANSFER`**(원 작업을 부모로 참조, 새 기관거래고유번호)로만 재시도한다(§6.2). 누가 재시도를 촉발하는지는 실패 원인에 따라 둘로 갈린다. 원인이 상대 계좌 쪽이면, 판매자에게 계좌 수정 안내 알림을 보내고 판매자의 계좌 재연결이 재시도를 촉발한다. 원인이 플랫폼 쪽(`A1014`·`A1016`·`A1017`)이면, 판매자가 할 일이 없으므로 정산·환불 복구 서비스가 대신 처리한다. 관리자가 확정한 실패는 원인 코드가 없어(`failure_code` NULL) 플랫폼 쪽처럼 백오프 뒤 한 번 더 보내고, 그것도 실패하면 그 코드로 다시 갈린다 — `ix_settlement_recovery`를 스캔해 지수 백오프로 **최대 5회**까지 자동 재시도한다. 연속 5회 실패로 한도에 도달하면 `settlement`를 `REVIEW_REQUIRED`로 올려 이 엔드포인트의 대사 대상으로 넘긴다(ERD §5.5). 원래의 실패 작업 자체는 어떤 경우에도 재전송하지 않는다.
- **이 명령은 어떤 경우에도 새 이체를 발행하지 않는다.** 근거 조회는 `HISTORY_LOOKUP` 자식 작업이다.
- 판매자 알림을 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001).

오류: 403 `FORBIDDEN`, 404 `SETTLEMENT_NOT_FOUND`, 409 `SETTLEMENT_NOT_REVIEWABLE`, 409 `VERSION_CONFLICT`, 409 `IDEMPOTENCY_KEY_REUSED`, 422 `VALIDATION_FAILED`, 400 `VERSION_REQUIRED`, 400 `IDEMPOTENCY_KEY_REQUIRED`.

- **요구사항**: AP-REC-001, AP-ORDER-004, AP-ORDER-008

### GET /api/admin/refunds/review-required

관리자가 손대야 끝나는 환불 목록을 조회한다. 확인 대기(`REVIEW_REQUIRED`)와, 실패로 확정돼 재시도를 기다리는 건(`FAILED`)이 함께 나온다 — 둘 다 구매자 돈이 묶여 있고 스스로 풀리지 않는다.

- **액터**: `ADMIN`
- **소유 조건**: 없음(관리자 전역 조회)
- **쿼리**: `cursor`, `limit`(기본 20, 최대 100)
- **정렬**: `updated_at ASC, id ASC`(오래 기다린 건 먼저)

응답 `200 OK`

```json
{
  "items": [
    {
      "refundId": 512,
      "state": "UNDER_REVIEW",
      "cause": "SELLER_CANCEL",
      "orderId": 9107,
      "orderStatus": "REFUND_PENDING",
      "orderVersion": 1,
      "listingId": 5120,
      "listingVersion": null,
      "settlementState": null,
      "performanceTitle": "뮤지컬 〈시카고〉",
      "buyerId": 4021,
      "buyerNickname": "앞열헌터",
      "amount": 213000,
      "waitingSince": "2026-08-30T09:12:40+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

- `state`가 `UNDER_REVIEW`면 아래 reconcile, `FAILED`면 retry가 다음 행동이다.
- 승인 보상 환불(`APPROVAL_COMPENSATION`)은 주문이 없어 `orderId`·`orderStatus`·`orderVersion`이 `null`이고 `listingVersion`이 채워진다. 그 밖에는 반대다. 채워진 `version`을 그대로 명령에 넣는다(§1.6).
- `settlementState`는 그 주문의 정산 상태이고 정산 행이 없으면 `null`이다. 정산을 이미 보낸 주문의 환불(ERD §5.6 `(신규) → REVIEW_REQUIRED`)은 환불하면 플랫폼이 두 번 내므로 판매자 회수와 함께 정해야 한다 — 그 구분을 위해 싣는다.
- `waitingSince`는 지금 상태가 된 시각(`refund.updated_at`)이다.
- `refund`는 `financial_operation`을 쓰지 않으므로 `operationRef`가 없고, 제공자 식별자도 싣지 않는다(§1.7·§1.8).

조회 전용이므로 상태 변경과 제공자 호출이 없다. 오류: 401, 403 `FORBIDDEN`, 400 `MALFORMED_REQUEST`, 422 `VALIDATION_FAILED`.

- **요구사항**: AP-REC-001, AP-ORDER-008, AP-PAY-011

### POST /api/admin/refunds/{refundId}/reconcile

`REVIEW_REQUIRED` 환불을 성공 또는 실패로 확정한다.

- **액터**: `ADMIN`
- **소유 조건**: 없음
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `REFUND:512`)
- **`version`**: `order_id`가 non-null이면 `orderVersion` 필수, `cause = APPROVAL_COMPENSATION`(주문 없음)이면 `listingVersion` 필수(§1.6). 두 값 모두 `GET /api/admin/refunds/review-required` 목록에서 읽는다.

요청 — 주문이 있는 환불

```json
{
  "orderVersion": 1,
  "outcome": "SUCCEEDED",
  "note": "결제 조회에서 카드 취소 완료를 확인했습니다."
}
```

요청 — 승인 보상 환불(주문 없음)

```json
{
  "listingVersion": 3,
  "outcome": "SUCCEEDED",
  "note": "결제 조회에서 보상 취소 완료를 확인했습니다."
}
```

응답 `200 OK` — 판매자 취소 원인

```json
{
  "refundId": 512,
  "state": "SUCCEEDED",
  "cause": "SELLER_CANCEL",
  "amount": 213000,
  "payment": { "id": 33020, "state": "OFFSET_BY_REFUND" },
  "order": { "id": 9107, "status": "CANCELLED", "version": 2 },
  "listing": null,
  "completedAt": "2026-08-30T09:22:00+09:00"
}
```

응답 `200 OK` — 승인 보상 환불

```json
{
  "refundId": 520,
  "state": "SUCCEEDED",
  "cause": "APPROVAL_COMPENSATION",
  "amount": 210000,
  "payment": { "id": 33031, "state": "OFFSET_BY_REFUND" },
  "order": null,
  "listing": { "id": 5140, "status": "AVAILABLE", "version": 4 },
  "completedAt": "2026-08-30T09:25:00+09:00"
}
```

상태·version 선행조건

- `refund.status = 'REVIEW_REQUIRED'`여야 한다. 그 외는 409 `REFUND_NOT_REVIEWABLE`이다.
- 요구된 `version` 불일치는 409 `VERSION_CONFLICT`다. `order_id`가 non-null인데 `listingVersion`만 보내면 400 `VERSION_REQUIRED`다.

부수 효과 — `outcome = SUCCEEDED` (한 트랜잭션)

| `refund.cause` | 결과 |
|---|---|
| `SELLER_CANCEL` | `refund SUCCEEDED` + `payment CANCELLED` + `order CANCELLED` |
| `DISPUTE_BUYER_WON` | `refund SUCCEEDED` + `payment CANCELLED` + `order REFUNDED` |
| `APPROVAL_COMPENSATION` | `refund SUCCEEDED` + `payment CANCELLED` + `listing AVAILABLE`(주문 없음) |

`payment = CANCELLED`는 **환불 완료로 결제가 상쇄되었음**을 뜻하며 카드 거래 취소가 아니다.

부수 효과 — `outcome = FAILED`: `refund FAILED`를 기록하고 주문은 `REFUND_PENDING`에 머문다. 제공자의 취소 거절은 자동으로 `FAILED`가 되지 않고 `REVIEW_REQUIRED`로 이 엔드포인트에 온다. 환불은 토스페이먼츠 카드 결제 취소이므로 정산과 달리 상대 계좌측/플랫폼측 원인 구분이나 자동 재시도 스캐줄이 없다(AP-ORDER-008) — 명확한 취소 거절 사유(매입 마감 등)가 해소된 뒤 **관리자**가 새 `provider_idempotency_key`로 재시도를 승인해야 하며(`POST /api/admin/refunds/{refundId}/retry`), 원 실패 시도는 재전송하지 않는다.

**이 명령 자체는 새 카드 취소를 발행하지 않는다.** `refund`는 `financial_operation`을 쓰지 않으므로(§1.7) 확정 근거는 결제 조회나 제공자 콘솔의 out-of-band 증빙에서 확보한다. 구매자 알림을 저장한 뒤, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행한다(AP-NOTIFY-001).

오류: 403 `FORBIDDEN`, 404 `REFUND_NOT_FOUND`, 409 `REFUND_NOT_REVIEWABLE`, 409 `VERSION_CONFLICT`, 409 `IDEMPOTENCY_KEY_REUSED`, 422 `VALIDATION_FAILED`, 400 `VERSION_REQUIRED`, 400 `IDEMPOTENCY_KEY_REQUIRED`.

- **요구사항**: AP-REC-001, AP-ORDER-007, AP-ORDER-008, AP-PAY-008, AP-PAY-011

### POST /api/admin/refunds/{refundId}/retry

관리자가 실패로 확정한 환불(`refund FAILED`)을 새 `provider_idempotency_key`로 다시 연다(ERD §5.6 `FAILED → REQUESTED`, 관리자).

- **액터**: `ADMIN`
- **소유 조건**: 없음
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `REFUND:512`)
- **`version`**: 위 reconcile과 같다 — `order_id`가 non-null이면 `orderVersion`, 승인 보상 환불이면 `listingVersion`(§1.6).

요청

```json
{
  "orderVersion": 2,
  "note": "카드사에 매입 취소 가능 여부를 확인했습니다."
}
```

`note`는 1–500자이며 `decision = RETRY`로 `admin_reconciliation_audit`에 남긴다.

응답 `200 OK`

```json
{
  "refundId": 512,
  "state": "REQUESTED",
  "cause": "SELLER_CANCEL",
  "amount": 213000,
  "order": { "id": 9107, "status": "REFUND_PENDING", "version": 2 },
  "listing": null,
  "requestedAt": "2026-08-31T10:05:00+09:00"
}
```

상태·version 선행조건

- `refund.status = 'FAILED'`여야 한다. 주문이 있으면 그 주문이 `REFUND_PENDING`이어야 한다. 그 외는 409 `REFUND_NOT_RETRYABLE`이다.
- 요구된 `version` 불일치는 409 `VERSION_CONFLICT`, 누락은 400 `VERSION_REQUIRED`다.

부수 효과

1. `refund`를 조건부 UPDATE(`WHERE status = 'FAILED'`)로 `REQUESTED`로 되돌리고 새 `provider_idempotency_key`를 같은 문장에서 커밋한다. 두 관리자가 동시에 눌러도 한 번만 열리고, 늦은 쪽은 409 `REFUND_NOT_RETRYABLE`이다. 원 실패 시도의 키를 다시 쓰지 않는다 — 토스가 같은 키에 실패 응답을 재생할 뿐이다.
2. **이 명령은 카드 취소를 직접 부르지 않는다.** 환불 스케줄러(§6.2 환불 취소)가 `REQUESTED`를 집어 가 판매자 취소·`BUYER_WON` 환불과 같은 실행기로 보낸다. 결과는 그 실행기의 전이를 그대로 따른다 — 성공이면 주문 `CANCELLED`/`REFUNDED`, 다시 거절되면 `REVIEW_REQUIRED`.
3. 주문 상태와 `version`은 바뀌지 않는다. 알림이 없다 — 구매자 알림은 환불이 성공할 때 나간다.

오류: 403 `FORBIDDEN`, 404 `REFUND_NOT_FOUND`, 409 `REFUND_NOT_RETRYABLE`, 409 `VERSION_CONFLICT`, 409 `IDEMPOTENCY_KEY_REUSED`, 422 `VALIDATION_FAILED`, 400 `VERSION_REQUIRED`, 400 `IDEMPOTENCY_KEY_REQUIRED`.

- **요구사항**: AP-ORDER-007, AP-ORDER-008, AP-PAY-011

### GET /api/admin/penalties/review-required

관리자 확인이 필요한 판매자 페널티 목록을 조회한다. 판매자 취소와 판매자 귀책 분쟁 환불(`ESCROW-PT-004`)의 페널티가 함께 나온다.

- **액터**: `ADMIN`
- **소유 조건**: 없음(관리자 전역 조회)
- **쿼리**: `cursor`, `limit`(기본 20, 최대 100)
- **정렬**: `updated_at ASC, id ASC`(오래 기다린 건 먼저)

응답 `200 OK`

```json
{
  "items": [
    {
      "penaltyId": 61,
      "state": "UNDER_REVIEW",
      "orderId": 9107,
      "orderStatus": "CANCELLED",
      "orderVersion": 2,
      "performanceTitle": "뮤지컬 〈시카고〉",
      "sellerId": 3307,
      "sellerNickname": "막공지기",
      "buyerId": 4021,
      "buyerNickname": "앞열헌터",
      "amount": 21300,
      "waitingSince": "2026-08-30T09:22:00+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

- `buyerId`는 청구가 성공으로 확정되면 포인트를 받는 회원이다(`ESCROW-PT-003`).
- `waitingSince`는 확인 대기가 된 시각(`cancellation_penalty.updated_at`)이다. 제공자 식별자는 싣지 않는다(§1.8).

조회 전용이므로 상태 변경과 제공자 호출이 없다. 오류: 401, 403 `FORBIDDEN`, 400 `MALFORMED_REQUEST`, 422 `VALIDATION_FAILED`.

- **요구사항**: AP-REC-001, ESCROW-PT-002

### POST /api/admin/penalties/{penaltyId}/reconcile

`REVIEW_REQUIRED` 페널티를 성공 또는 실패로 확정한다.

- **액터**: `ADMIN`
- **소유 조건**: 없음
- **헤더**: `Authorization` 필수, `Idempotency-Key` 필수(스코프 `PENALTY:61`)
- **`version`**: `orderVersion` 필수(§1.6 — 소유 `order`의 `version`)

요청

```json
{
  "orderVersion": 2,
  "outcome": "SUCCEEDED",
  "note": "결제사 콘솔에서 판매자 카드 청구 21,300원 승인을 확인했습니다."
}
```

응답 `200 OK`

```json
{
  "penaltyId": 61,
  "state": "SUCCEEDED",
  "amount": 21300,
  "order": { "id": 9107, "status": "CANCELLED", "version": 2 },
  "completedAt": "2026-08-30T10:02:00+09:00"
}
```

상태·version 선행조건

- `cancellation_penalty.status = 'REVIEW_REQUIRED'`여야 한다. 그 외는 409 `PENALTY_NOT_REVIEWABLE`이다. 행을 잠근 뒤 다시 보므로 두 관리자가 동시에 판정하면 늦은 쪽이 이 409를 받는다.
- `orderVersion` 불일치는 409 `VERSION_CONFLICT`다.

부수 효과

- `SUCCEEDED`: 한 트랜잭션에서 페널티 `SUCCEEDED`, 구매자 포인트 적립(`point_transaction` `PENALTY_COMPENSATION`, 청구액 전액), 구매자 알림을 기록한다. 자동으로 확인됐을 때와 같은 결과다(`ESCROW-PT-003`).
- `FAILED`: 페널티 `FAILED`만 기록한다. 포인트 적립도 알림도 없다.
- **판매자 카드를 새로 청구하지 않는다.** 주문·환불·`version`도 바뀌지 않는다(`ESCROW-PT-001`). 확정 근거는 관리자가 제공자 콘솔 등에서 확보한다.

오류: 403 `FORBIDDEN`, 404 `PENALTY_NOT_FOUND`, 409 `PENALTY_NOT_REVIEWABLE`, 409 `VERSION_CONFLICT`, 409 `IDEMPOTENCY_KEY_REUSED`, 422 `VALIDATION_FAILED`, 400 `VERSION_REQUIRED`, 400 `IDEMPOTENCY_KEY_REQUIRED`.

- **요구사항**: AP-REC-001, ESCROW-PT-002, ESCROW-PT-003

---

## 6. 추적성

### 6.1 엔드포인트 → 요구사항

| # | 엔드포인트 | 액터 | 구현 요구사항 |
|---|---|---|---|
| 1 | `POST /api/payment-methods/automatic` | USER | AP-REG-008, AP-NOTIFY-001, AP-NOTIFY-003 |
| 2 | `GET /api/payment-methods` | USER | AP-REG-001, AP-REG-008 |
| 3 | `PATCH /api/payment-methods/{paymentMethodId}` | USER | AP-REG-008, AP-PAY-002 |
| 4 | `DELETE /api/payment-methods/{paymentMethodId}` | USER | AP-REG-005, AP-REG-008, AP-NOTIFY-001 |
| 5 | `POST /api/linked-accounts` | USER | AP-REG-008, AP-ORDER-004 |
| 6 | `POST /api/linked-accounts/{linkedAccountId}/verify` | USER | AP-REG-008, AP-NOTIFY-001 |
| 7 | `POST /api/automatic-purchases` | USER | AP-REG-001, AP-REG-002, AP-REG-003, AP-REG-010, AP-MATCH-001, AP-MATCH-003, AP-MATCH-005, AP-MATCH-006, AP-MATCH-007, AP-PAY-009 |
| 8 | `GET /api/automatic-purchases` | USER | AP-REG-005, AP-REG-011, AP-NOTIFY-003 |
| 9 | `GET /api/automatic-purchases/{agentId}` | USER | AP-REG-005, AP-REG-011, AP-PAY-005, AP-PAY-007, AP-NOTIFY-003 |
| 10 | `PATCH /api/automatic-purchases/{agentId}` | USER | AP-REG-003, AP-REG-004, AP-REG-005, AP-MATCH-001, AP-MATCH-003, AP-MATCH-006 |
| 11 | `POST /api/automatic-purchases/{agentId}/extend` | USER | AP-REG-003, AP-REG-004, AP-REG-005, AP-REG-006, AP-MATCH-001, AP-MATCH-003 |
| 12 | `DELETE /api/automatic-purchases/{agentId}` | USER | AP-REG-005, AP-REG-006 |
| 13 | `POST /api/automatic-purchases/{agentId}/recreate` | USER | AP-REG-001, AP-REG-002, AP-REG-003, AP-REG-006, AP-REG-007, AP-REG-010, AP-MATCH-001, AP-MATCH-003, AP-PAY-004, AP-PAY-009 |
| 14 | `POST /api/listings/{listingId}/purchase` | USER | AP-MATCH-007, AP-MATCH-008, AP-PAY-001, AP-PAY-003, AP-PAY-004, AP-PAY-005, AP-PAY-009, AP-PAY-010, AP-NOTIFY-004, AP-ORDER-001, ESCROW-PT-005 |
| 15 | `POST /api/price-offers/{priceOfferId}/purchase` | USER | AP-MATCH-001, AP-MATCH-008, AP-PAY-001, AP-PAY-005, AP-PAY-009, AP-PAY-010, AP-NOTIFY-004, AP-ORDER-001, ESCROW-PT-005 |
| 16 | `GET /api/orders/{orderId}` | USER·ADMIN | AP-PAY-003, AP-NOTIFY-003, AP-ORDER-001, AP-ORDER-003 |
| 17 | `GET /api/payments/{paymentId}` | USER·ADMIN | AP-PAY-005, AP-PAY-007, AP-NOTIFY-003, AP-ORDER-007 |
| 18 | `GET /api/admin/payments/review-required` | ADMIN | AP-PAY-007, AP-REC-001 |
| 19 | `POST /api/admin/payments/{paymentId}/reconcile` | ADMIN | AP-PAY-003, AP-PAY-004, AP-PAY-007, AP-REC-001, AP-NOTIFY-003, AP-NOTIFY-004 |
| 20 | `POST /api/orders/{orderId}/ticket-sent` | USER(판매자) | AP-NOTIFY-001, AP-ORDER-001, AP-ORDER-003 |
| 21 | `POST /api/orders/{orderId}/confirm` | USER(구매자) | AP-NOTIFY-001, AP-ORDER-001, AP-ORDER-002, AP-ORDER-004, AP-ORDER-008 |
| 22 | `POST /api/orders/{orderId}/cancel` | USER(판매자) | AP-NOTIFY-001, AP-ORDER-001, AP-ORDER-005, AP-ORDER-007, AP-ORDER-008, AP-PAY-011, ESCROW-PT-001, ESCROW-PT-002, ESCROW-PT-003 |
| 23 | `POST /api/orders/{orderId}/disputes` | USER(구매자) | AP-MATCH-005, AP-NOTIFY-001, AP-ORDER-003, AP-ORDER-006 |
| 24 | `POST /api/admin/disputes/{disputeId}/resolve` | ADMIN | AP-MATCH-005, AP-NOTIFY-001, AP-ORDER-006, AP-ORDER-007, AP-ORDER-008, AP-PAY-011 |
| 25 | `POST /api/admin/settlements/{settlementId}/reconcile` | ADMIN | AP-REC-001, AP-ORDER-004, AP-ORDER-008 |
| 26 | `POST /api/admin/refunds/{refundId}/reconcile` | ADMIN | AP-PAY-008, AP-REC-001, AP-ORDER-007, AP-ORDER-008, AP-PAY-011 |
| 27 | `POST /api/orders/{orderId}/ticket-received` | USER(구매자) | AP-NOTIFY-001, AP-ORDER-001, AP-ORDER-003, ESCROW-STATE-010 |
| 28 | `POST /api/automatic-purchases/{agentId}/hide` | USER | AP-REG-011 |
| 29 | `POST /api/automatic-purchases/hide-ended` | USER | AP-REG-011 |
| 30 | `POST /api/admin/refunds/{refundId}/retry` | ADMIN | AP-ORDER-007, AP-ORDER-008, AP-PAY-011 |
| 31 | `GET /api/admin/settlements/review-required` | ADMIN | AP-REC-001, AP-ORDER-008 |
| 32 | `GET /api/admin/refunds/review-required` | ADMIN | AP-REC-001, AP-ORDER-008, AP-PAY-011 |
| 33 | `GET /api/admin/penalties/review-required` | ADMIN | AP-REC-001, ESCROW-PT-002 |
| 34 | `POST /api/admin/penalties/{penaltyId}/reconcile` | ADMIN | AP-REC-001, ESCROW-PT-002, ESCROW-PT-003 |

### 6.2 내부 트리거(엔드포인트 없음)

아래 동작에는 HTTP 경로가 없다. 실행 주체는 서버 코드 한 군데이며 에이전트마다 스레드·큐를 두지 않는다.

| 내부 트리거 | 실행 시점 | 하는 일 | 요구사항 |
|---|---|---|---|
| 더치 틱 | 5초 고정 지연 스케줄러(최근 10초 하락 경계 통과분) | 하락한 `AVAILABLE` 더치 매물마다 건별 트랜잭션으로 매칭 실행. 단가는 체결 시각 계산값 | AP-MATCH-001, AP-MATCH-009 |
| AVAILABLE 매물 복구 스캔 | 주기 스캔 | `AVAILABLE` 매물 전부를 공연별로 `listing.created_at, listing.id` 순으로 재검사한다. 잠그지 않고 먼저 맞춰 본 뒤, 맞는 에이전트가 있는 매물만 매물별 멱등 매칭 실행 | AP-MATCH-001, AP-MATCH-003 |
| 예약 만료 처리 | `ix_listing_reservation` 스캔 | `reserved_until` 경과 예약을 `EXPIRED`로 만들고 매물을 `AVAILABLE`로 복귀시킨 뒤 매칭 재실행 | AP-MATCH-001 |
| 에이전트 만료 | `ix_agent_expiry` 스캔 | `min(expires_at, 공연 마지막 회차 시작시각)` 경과한 **`ACTIVE`만** `EXPIRED`로 전이. `PAYMENT_PENDING`은 건드리지 않는다 | AP-REC-003 |
| 결제 대사(자동구매·수동구매·가격제안 공통) | `payment UNKNOWN` 즉시 | 같은 `provider_idempotency_key`로 재시도(1차), 그래도 판별 안 되면 `GET /v1/payments/orders/{provider_order_id}` 조회(보조). 둘 다 판별 불가한 극히 드문 경우만 즉시 `payment REVIEW_REQUIRED`. **고정 폴링 일정 없음** — 세 경로 모두 동일(§4.3) | AP-PAY-005, AP-PAY-006, AP-PAY-007 |
| 서버 재시작 복구 | 부팅 후 | `provider_idempotency_key` 없는 `REQUESTED`는 커밋 후 승인 1회, 있는 건은 같은 키로 재시도·조회만. 중복 결제 0건 | AP-REC-002 |
| 승인 후 확정 실패 복구 | 확정 실패 감지 시 | 주문 완성을 먼저 재시도하고, 끝내 불가하면 `refund(order_id NULL, cause = APPROVAL_COMPENSATION)`로 카드 취소 보상 후 매물 재공개 | AP-PAY-008 |
| 자동 구매확정 | `ix_order_autoconfirm` 스캔, `session.starts_at + 24h` | `PAID`·`TICKET_SENT`를 `CONFIRMED`로 전이하고 같은 트랜잭션에서 `settlement REQUESTED` 생성. `DISPUTED`는 제외 | AP-ORDER-003, AP-ORDER-002 |
| 정산 이체 실행·복구(SSAFY) | **공연 시작 +24시간이 지난 뒤**(`ESCROW-STATE-009`), 그리고 `ix_settlement_recovery` 스캔 | 정산 생성 커밋만으로 이체하지 않는다. 공연 시작 +24시간이 지났고 그 주문에 `OPEN` 분쟁이 없을 때에만 집어 간다 — 그 시각 전까지는 `CONFIRMED` 주문도 분쟁을 받을 수 있기 때문이다(`ESCROW-STATE-006`). 조건을 만족하면 `financial_operation` 마커 커밋 후 DB 트랜잭션 밖에서 이체 1회. `UNKNOWN`은 거래 내역 요약 조회로만 대사하고 두 번째 이체를 발행하지 않으며, 원거래를 찾지 못하면 `FAILED`가 아니라 `REVIEW_REQUIRED`다. 이체를 보낸 뒤 5분이 지나도 결과가 없는 `REQUESTED`는 `UNKNOWN`으로 옮겨 같은 대사를 탄다 | AP-ORDER-004, AP-ORDER-008 |
| 환불 카드 취소 실행·복구(토스페이먼츠) | 환불 생성 커밋 이후 | `POST /v1/payments/{paymentKey}/cancel` 1회 호출. 유실 시 같은 `provider_idempotency_key`로 재시도(1차), 결제 조회(보조). `financial_operation` 마커를 쓰지 않는다 | AP-ORDER-007, AP-ORDER-008, AP-PAY-011 |
| 실패 이체 재시도(상대 계좌측 원인, 정산 전용) | 판매자의 계좌 수정·재연결 이후. 실패(`failure_code = A1003`)한 정산은 거절된 계좌가 아닌 다른 계좌가 인증돼 있거나 실패 뒤에 계좌를 다시 인증했으면 1분 주기 복구 스캔이 정산을 `REQUESTED`로 되돌리고, 실패를 적는 트랜잭션은 판매자에게 `SETTLEMENT_FAILED`를 알린다 | 원 실패 작업을 부모로 하는 **새 `PREPARED` `ACCOUNT_TRANSFER`** 와 새 기관거래고유번호로만 재시도. 원 작업 재전송 0회. **환불은 카드 취소이므로 이 경로가 없다**(관리자가 재시도를 승인) | AP-ORDER-008 |
| 실패 이체 재시도(플랫폼측 원인, 정산 전용) | `ix_settlement_recovery`로 `FAILED` 스캔, 지수 백오프(실패 시각부터 5·10·20·40분). 실패를 적는 트랜잭션과 다시 여는 트랜잭션이 나뉘어 있어도 행이 `FAILED`로 남으므로 그 사이 서버가 죽어도 스캔이 다시 집는다 | `A1014` 잔액 부족·`A1016`/`A1017` 한도 초과처럼 **상대방 개입이 필요 없는 실패**를 정산 복구 서비스가 자동 재시도한다. 새 `PREPARED` `ACCOUNT_TRANSFER`(부모 = 실패한 원 작업), 새 기관거래고유번호. **최대 5회이며 연속 5회 실패로 한도에 도달하면 `settlement`를 `REVIEW_REQUIRED`로 에스컬레이션**해 관리자 대사 경로(25)로 넘긴다. 무한 재시도를 두지 않기 위한 상한이다 | AP-ORDER-008, AP-ORDER-004 |
| 지연 승인 재개 | 주기 스캔 | 직렬화 불변식(AP-PAY-002) 때문에 승인을 미룬 결제를 재개한다. 대상은 `payment.status = 'REQUESTED' AND provider_idempotency_key IS NULL`(`ix_payment_recovery`)이며, 같은 결제수단에 `REQUESTED`/`UNKNOWN` 선행 결제가 없어진 건부터(에이전트 결제끼리는 먼저 만든 것이 선행이다) `provider_idempotency_key`를 커밋하고 승인을 1회 발행한다. 이 트리거가 없으면 지연된 승인은 서버 재시작 전까지 스스로 깨어나지 못한다 | AP-PAY-002, AP-REC-002 |
| 지연 해지 마무리 | 30초 주기, `ix_payment_method_revocation` 스캔 | `revocation_requested_at`이 남았고 `PAYMENT_PENDING` 에이전트가 없는 결제수단을 `REVOKED`로 확정하고 해지 알림을 저장한 뒤, 커밋 밖에서 빌링키 삭제 API를 한 번 호출 | AP-REG-008 |
| 판매 정지 만료 | `ix_user_suspension` 스캔 | `sell_suspended_until` 경과 시 `seller_status`를 `ACTIVE`로, `sell_suspended_until`을 NULL로 되돌린다. **매물은 자동 재활성화하지 않는다** | AP-ORDER-006 |
| 알림 저장과 발송 | 결과 트랜잭션 안 저장 + 커밋 뒤 발송. 기본 전송 방식 `getit.notification.transport=rabbit`에서는 아웃박스 릴레이(`getit.notification.relay-tick` 기본 1초, `relay-batch` 기본 20건)가 대기 항목을 RabbitMQ로 옮기고 소비자가 발송한다. `db`에서는 예전 `NotificationDeliveryWorker`가 `getit.scheduling.notification-delivery-interval`(기본 5초)마다 발송한다 | 알림과 발송 대기 항목은 트랜잭션 안에 저장, 발송은 트랜잭션 밖에서 회원이 켠 채널로 수행. 발송 실패는 롤백·상태 변경을 유발하지 않는다 | AP-NOTIFY-001, AP-NOTIFY-002, AP-NOTIFY-003 |
| 멱등 레코드 정리 | `ix_idempotency_created` 스캔 | 보관 기간 경과분 삭제. `payment.idempotency_key`는 FK 없는 논리 참조이므로 정리를 막지 않는다 | AP-PAY-009 |

### 6.3 요구사항 → 트리거 (46개 전수)

두 열은 서로 다른 것을 뜻하며 한쪽에서 다른 쪽을 추론하지 않는다.

- `사용자 엔드포인트`가 `—`인 행은 HTTP 경로가 **하나도 없는** 요구사항이다.
- `구분`은 그 요구사항을 **성립시키는 주체**다. `내부`는 규칙의 성립이 스케줄러·복구 서비스·발송 경로에 달려 있다는 뜻이며, 엔드포인트 열이 비어 있다는 뜻이 아니다. 예를 들어 AP-NOTIFY-001(커밋 경계)과 AP-ORDER-003(자동확정 시각)은 여러 엔드포인트에서 관찰되지만 규칙을 성립시키는 주체는 발송 경로(아웃박스 릴레이와 소비자, 전송 방식이 `db`이면 `NotificationDeliveryWorker`)와 자동확정 스케줄러뿐이므로 `내부`다. 괄호 주석이 붙은 `내부(…)` 행은 그 예외 경로를 덧붙인 것일 뿐 같은 규칙이다.

| 요구사항 | 사용자 엔드포인트 | 내부 트리거 | 구분 |
|---|---|---|---|
| AP-REG-001 | 2, 7, 13 | — | 사용자 |
| AP-REG-002 | 7, 13 | — | 사용자 |
| AP-REG-003 | 7, 10, 11, 13 | 에이전트 만료 | 사용자 |
| AP-REG-004 | 10, 11 | — | 사용자 |
| AP-REG-005 | 4, 8, 9, 10, 11, 12 | — | 사용자 |
| AP-REG-006 | 11, 12, 13 | — | 사용자 |
| AP-REG-007 | 13 | — | 사용자 |
| AP-REG-008 | 1, 2, 3, 4, 5, 6 | 지연 해지 마무리 | 사용자 |
| AP-REG-010 | 7, 13 | — | 사용자 |
| AP-REG-011 | 8, 9, 28, 29 | — | 사용자 |
| AP-MATCH-001 | 7, 10, 11, 13, 15 | 더치 틱, 복구 스캔, 예약 만료 | 사용자 + 내부 |
| AP-MATCH-002 | — | 매물 등록·수정 트리거 매칭 | 내부 |
| AP-MATCH-003 | 7, 10, 11, 13 | 복구 스캔 | 사용자 + 내부 |
| AP-MATCH-004 | — | 모든 매칭 트리거의 SQL 후보 선별 | 내부 |
| AP-MATCH-005 | 7, 23, 24 | 상세 매칭 | 사용자 + 내부 |
| AP-MATCH-006 | 7, 10 | 상세 매칭 | 사용자 + 내부 |
| AP-MATCH-007 | 7, 14 | 상세 매칭 | 사용자 + 내부 |
| AP-MATCH-008 | 14, 15 | 매물 등록·수정 트리거 매칭 | 사용자 + 내부 |
| AP-MATCH-009 | — | 더치 틱, 체결 시각 계산 | 내부 |
| AP-PAY-001 | 14, 15 | 매칭 선점 트랜잭션 | 사용자 + 내부 |
| AP-PAY-002 | 3 | `provider_idempotency_key`·`provider_order_id` 커밋과 같은 결제수단 직렬화 불변식, 지연 승인 재개 | 사용자 + 내부 |
| AP-PAY-003 | 14, 16, 19 | 결과 트랜잭션 | 사용자 + 내부 |
| AP-PAY-004 | 13, 14, 19 | 결과 트랜잭션, 다음 후보 매칭 | 사용자 + 내부 |
| AP-PAY-005 | 9, 14, 15, 17 | 결과 트랜잭션 | 사용자 + 내부 |
| AP-PAY-006 | — | 결제 이력 조회 대사(자동구매 전용) | 내부 |
| AP-PAY-007 | 9, 17, 18, 19 | 결제 이력 조회 대사 | 내부(조회는 사용자) |
| AP-PAY-008 | 5, 6, 26 | 승인 후 확정 실패 복구 | 내부(대사는 관리자) |
| AP-PAY-009 | 7, 13, 14, 15 | 멱등 레코드 정리 | 사용자 |
| AP-PAY-010 | 14, 15 | 자동구매 승인 | 사용자 + 내부 |
| AP-PAY-011 | 22, 24, 26 | 환불 이체 실행·복구 | 사용자 + 내부 |
| AP-REC-001 | 18, 19, 25, 26 | — | 관리자 |
| AP-REC-002 | — | 서버 재시작 복구, 지연 승인 재개 | 내부 |
| AP-REC-003 | — | 에이전트 만료 | 내부 |
| AP-NOTIFY-001 | 1, 4, 6, 20, 21, 22, 23, 24, 27 | 알림 저장과 발송 | 내부 |
| AP-NOTIFY-002 | — | 알림 저장과 발송 | 내부 |
| AP-NOTIFY-003 | 1, 8, 9, 16, 17, 19 | 알림 저장과 발송 | 내부(노출 규칙은 응답에도 적용) |
| AP-NOTIFY-004 | 14, 15, 19 | 매물 등록·수정 트리거 매칭, 더치 틱, 결과 트랜잭션 | 사용자 + 내부 |
| AP-ORDER-001 | 14, 15, 16, 20, 21, 22, 27 | — | 사용자 |
| AP-ORDER-002 | 21 | 자동 구매확정 | 사용자 + 내부 |
| AP-ORDER-003 | 16, 20, 23, 27 | 자동 구매확정 | 내부 |
| AP-ORDER-004 | 5, 21, 25 | 정산 이체 실행·복구 | 사용자 + 내부 |
| AP-ORDER-005 | 22 | — | 사용자 |
| AP-ORDER-006 | 23, 24 | 판매 정지 만료 | 관리자 + 내부 |
| AP-ORDER-007 | 17, 22, 24, 26 | 환불 카드 취소 실행·복구 | 사용자 + 내부 |
| AP-ORDER-008 | 21, 22, 24, 25, 26 | 정산·환불 복구, 실패 이체 재시도(정산 전용) | 사용자 + 내부 |
| AP-TEST-001 | — | 검증 요구사항(엔드포인트 아님) | 검증 |
| AP-TEST-002 | — | 검증 요구사항(엔드포인트 아님) | 검증 |
| AP-TEST-003 | — | 검증 요구사항(엔드포인트 아님) | 검증 |
| AP-TEST-004 | — | 검증 요구사항(엔드포인트 아님) | 검증 |

숫자는 §6.1의 엔드포인트 번호다. **§6.1과 §6.3은 하나의 (엔드포인트, 요구사항) 쌍 집합에서 생성한 두 방향 뷰이므로 항상 서로를 함축한다.** `n`이 §6.3의 `AP-X` 행에 있으면 §6.1의 `n`행에도 `AP-X`가 있고, 그 역도 같다.

- 스케줄러·발송 경로 전용 요구사항(AP-MATCH-002·004·009, AP-PAY-006, AP-REC-002·003, AP-NOTIFY-002)은 `내부`로만 표기된다.
- AP-PAY-002는 마커·직렬화 자체는 내부지만, 엔드포인트 3(카드 교체)이 `REQUESTED`/`UNKNOWN` 결제 존재 시 `409 PAYMENT_IN_PROGRESS`로 직렬화 불변식을 지키므로 사용자 엔드포인트를 하나 갖는다.
- AP-MATCH-007의 엔드포인트 14는 **`quantity` 파라미터의 부재**로, AP-ORDER-001의 엔드포인트 22는 **구매자 변심 취소 경로의 부재(구매자 호출은 403)** 로 요구사항을 구현한다. 기능의 부재도 계약이다.
- `AP-TEST-*`는 검증 요구사항이므로 엔드포인트를 갖지 않는다.

### 6.4 외부 호출 매핑 — 토스페이먼츠(`provider_idempotency_key`)와 SSAFY(`financial_operation`)

각 외부 호출 지점의 소유 도메인 리소스, 제공자와 호출한 API, 유실 복구 수단, 근거 요구사항, 그리고 이를 보여주는 시퀀스를 정리한다. 시퀀스 열은 §6.5의 Task 5 다이어그램 목록을 **참조**하는 값이다(다이어그램의 정본은 Task 5다). 해당 호출을 담는 다이어그램이 없으면 `—`로 두며 없는 ID를 만들지 않는다.

**(1) 토스페이먼츠 경계 — `payment_method`·`payment`·`refund`.** `financial_operation`을 쓰지 않는다. 유실 복구는 표 전체에서 "같은 `provider_idempotency_key` 재시도(1차) → 조회(보조) → 극히 드문 경우만 `REVIEW_REQUIRED`"로 동일하다(§1.7, §4.3).

| 트리거(엔드포인트 또는 내부) | 소유 리소스 | 제공자 API | 유실 복구 | 요구사항 | 시퀀스 |
|---|---|---|---|---|---|
| 1 `POST /api/payment-methods/automatic` | `payment_method` | `POST /v1/billing/authorizations/card`(빌링키 발급, 단일 호출) | 같은 `provider_idempotency_key` 재시도(1차), `GET /v1/payments/orders/{orderId}`는 해당 없음(빌링키 발급은 주문이 아니므로 재시도만) | AP-REG-008 | SEQ-01(등록 선행조건으로 등장) |
| 3 `PATCH /api/payment-methods/{paymentMethodId}`(카드 교체) | `payment_method` | `POST /v1/billing/authorizations/card`(새 빌링키 발급) | 같은 `provider_idempotency_key` 재시도 | AP-REG-008 | — |
| 4 `DELETE /api/payment-methods/{paymentMethodId}` | `payment_method` | 빌링키 삭제 API | GETIT 쪽 `REVOKED` 선커밋 + 같은 `provider_idempotency_key` 재시도(재호출 안전성 원문 미확인 — `docs/integrations/toss-payments-contract.md`) | AP-REG-008 | SEQ-12 |
| 지연 해지 마무리(내부) | `payment_method` | 빌링키 삭제 API | 동일(지연분) | AP-REG-008, AP-REG-005 | SEQ-12 |
| 자동구매 승인(내부, 매칭 서비스) | `payment` | `POST /v1/billing/{billingKey}`(빌링 승인) | 같은 `provider_idempotency_key` 재시도(1차), `GET /v1/payments/orders/{orderId}` 조회(보조) | AP-PAY-002, AP-PAY-010 | SEQ-04(성공), SEQ-05(명확한 거절) |
| 14 `POST /api/listings/{listingId}/purchase` | `payment` | `paymentKey`면 `POST /v1/payments/confirm`(결제 승인), `paymentMethodId`면 `POST /v1/billing/{billingKey}`(빌링 승인). 카드 청구액 0원이면 호출 없음 | 동일 | AP-PAY-010, AP-PAY-009 | SEQ-09 |
| 15 `POST /api/price-offers/{priceOfferId}/purchase` | `payment` | 14와 동일한 두 갈래 | 동일 | AP-PAY-010, AP-PAY-009 | SEQ-09 |
| 결제 대사(내부, 세 경로 공통) | `payment` | `GET /v1/payments/orders/{orderId}`(조회 전용) | 조회로도 판별 안 되면 즉시 `REVIEW_REQUIRED`. 고정 폴링 일정 없음 | AP-PAY-006, AP-PAY-007 | SEQ-06 |
| 19 `POST /api/admin/payments/{paymentId}/reconcile` | `payment` | `GET /v1/payments/orders/{orderId}`(근거 조회만, 새 승인 없음) | — | AP-REC-001 | SEQ-07 |
| 22 `POST /api/orders/{orderId}/cancel` 이후 취소(내부) | `refund` | `POST /v1/payments/{paymentKey}/cancel`(카드 취소) | 같은 `provider_idempotency_key` 재시도(1차), 결제 조회(보조) | AP-ORDER-005, AP-ORDER-007, AP-PAY-011 | SEQ-15 |
| 22 `POST /api/orders/{orderId}/cancel` 이후 페널티 청구(내부, 2026-09-01 신설) | `cancellation_penalty` | `POST /v1/billing/{billingKey}`(빌링 승인, 자동구매 승인과 같은 API) | `GET /v1/payments/orders/{orderId}` 조회로 앞 청구가 없음을 확인한 뒤 같은 `provider_idempotency_key` 재시도 | ESCROW-PT-001, ESCROW-PT-002, ESCROW-PT-003 | — |
| 34 `POST /api/admin/penalties/{penaltyId}/reconcile` | `cancellation_penalty` | 없음(새 청구 없음. 근거는 제공자 콘솔) | — | AP-REC-001, ESCROW-PT-002 | — |
| 24 `BUYER_WON` 이후 취소(내부) | `refund` | `POST /v1/payments/{paymentKey}/cancel`(카드 취소) | 동일 | AP-ORDER-006, AP-ORDER-007, AP-PAY-011 | SEQ-15 |
| 승인 후 확정 실패 보상 취소(내부) | `refund`(`order_id` NULL) | `POST /v1/payments/{paymentKey}/cancel`(카드 취소) | 동일 | AP-PAY-008 | SEQ-08 |
| 환불 `UNKNOWN` 복구(내부) | `refund` | 결제 조회(`GET /v1/payments/orders/{orderId}` 또는 `GET /v1/payments/{paymentKey}`) | 판별되면 확정, 안 되면 `REVIEW_REQUIRED` | AP-ORDER-008 | SEQ-15, SEQ-08(보상 환불) |
| `POST /api/admin/refunds/{refundId}/retry` 이후 환불 `FAILED` 재시도 | `refund` | `POST /v1/payments/{paymentKey}/cancel`(카드 취소) | 새 `provider_idempotency_key`로 재시도. 원 실패 시도는 재전송하지 않는다 | AP-ORDER-008 | SEQ-15 |
| 26 `POST /api/admin/refunds/{refundId}/reconcile` | `refund` | 결제 조회(근거 조회만, 새 취소 없음) | — | AP-REC-001, AP-PAY-008, AP-ORDER-008, AP-PAY-011 | SEQ-15 |

**빌링키 발급의 SSAFY식 2단계(서비스 생성 → 구독 등록)나 `HISTORY_LOOKUP` 자식 작업은 존재하지 않는다.** 토스페이먼츠 빌링키 발급은 단일 호출이고, 유실 복구는 `Idempotency-Key` 재시도만으로 끝난다(`docs/integrations/toss-payments-contract.md`).

**(2) SSAFY 금융망 경계 — `linked_account`·`settlement`. `financial_operation` 마커 절차(§1.7 (2))를 그대로 쓴다.**

| 트리거(엔드포인트 또는 내부) | 소유 리소스 | `owner_type` | `operation_type` | 부모·자식 | 허용 전이 | 요구사항 | 시퀀스 |
|---|---|---|---|---|---|---|---|
| 5 `POST /api/linked-accounts` | `linked_account` | `LINKED_ACCOUNT` | `ACCOUNT_AUTH_OPEN` | 원 mutation, `parent = NULL` | `PREPARED → STARTED → SUCCEEDED\|FAILED\|UNKNOWN` | AP-REG-008 | SEQ-14(연결계좌 검증 단계) |
| 6 `POST /api/linked-accounts/{linkedAccountId}/verify` | `linked_account` | `LINKED_ACCOUNT` | `ACCOUNT_AUTH_CHECK` | 자식, `parent = ACCOUNT_AUTH_OPEN` | 동일 | AP-REG-008 | SEQ-14(연결계좌 검증 단계) |
| 21 `POST /api/orders/{orderId}/confirm` 이후 이체(내부) | `settlement` | `SETTLEMENT` | `ACCOUNT_TRANSFER` | 원 mutation, `parent = NULL` | `PREPARED → STARTED → SUCCEEDED\|FAILED\|UNKNOWN` | AP-ORDER-004, AP-ORDER-008 | SEQ-14 |
| 자동 구매확정 이후 이체(내부) | `settlement` | `SETTLEMENT` | `ACCOUNT_TRANSFER` | 원 mutation, `parent = NULL` | 동일 | AP-ORDER-003, AP-ORDER-004 | SEQ-14 |
| 24 `SELLER_WON` 이후 이체(내부) | `settlement` | `SETTLEMENT` | `ACCOUNT_TRANSFER` | 원 mutation, `parent = NULL` | 동일 | AP-ORDER-006, AP-ORDER-004 | SEQ-14(정산 이체 다이어그램. SEQ-15는 환불 전용) |
| 정산 `UNKNOWN` 복구(내부) | `settlement` | `SETTLEMENT` | `HISTORY_LOOKUP` | 자식, `parent = ACCOUNT_TRANSFER` | `UNKNOWN → SUCCEEDED\|REVIEW_REQUIRED`. 원 작업에도 같은 결과를 적는다 | AP-ORDER-008 | SEQ-14 |
| 정산 `FAILED` 재시도(계좌 수정 후 또는 자동) | `settlement` | `SETTLEMENT` | `ACCOUNT_TRANSFER` | 자식, `parent = 실패한 원 이체`, 새 기관거래고유번호 | `PREPARED → STARTED → SUCCEEDED\|FAILED\|UNKNOWN` | AP-ORDER-008 | — |
| 25 `POST /api/admin/settlements/{settlementId}/reconcile` | `settlement` | `SETTLEMENT` | `HISTORY_LOOKUP`(근거 조회만) | 자식, `parent = ACCOUNT_TRANSFER` | 소유 작업 `REVIEW_REQUIRED → SUCCEEDED\|FAILED` | AP-REC-001, AP-ORDER-008 | SEQ-14 |
| 서버 재시작 복구(내부, `settlement`만) | `settlement` | `SETTLEMENT` | `HISTORY_LOOKUP` | 자식, `parent = 원 작업` | `STARTED → UNKNOWN`(5분 뒤) → `SUCCEEDED\|REVIEW_REQUIRED` | AP-REC-002, AP-ORDER-008 | SEQ-14 |

**카드 취소에 대응하는 `financial_operation`은 없다.** 환불의 카드 취소(위 (1))는 `refund.provider_idempotency_key`로만 관리하며, `financial_operation`은 이제 `LINKED_ACCOUNT`·`SETTLEMENT` 두 owner_type에만 쓰인다(§1.7).

`—`인 행은 다이어그램이 없다는 뜻일 뿐이며 계약이 약하다는 뜻이 아니다. 해당 호출의 마커·부모·전이 규칙은 이 표와 §1.7이 규정한다.

### 6.5 Task 5 시퀀스 목록(참조 전용)

Task 5는 아래 **15개** 다이어그램을 만든다. 제목은 고정값이며 **이 절은 §6.4의 시퀀스 열이 가리키는 대상을 확인하기 위한 읽기 전용 참조**다. 다이어그램의 범위와 내용은 Task 5의 산출물이 정한다.

| ID | 제목 |
|---|---|
| SEQ-01 | 등록과 기존 매물 탐색 |
| SEQ-02 | 신규 매물 즉시 매칭 |
| SEQ-03 | 더치 틱과 AVAILABLE 복구 스캔 |
| SEQ-04 | 카드 자동결제 성공 |
| SEQ-05 | 명확한 카드 거절과 다음 후보 |
| SEQ-06 | UNKNOWN 조회 후 성공 |
| SEQ-07 | REVIEW_REQUIRED 관리자 조정 |
| SEQ-08 | 승인 후 DB 확정 실패와 환불 이체 보상 |
| SEQ-09 | 자동매칭·수동구매·두 서버가 한 매물 경쟁 |
| SEQ-10 | 두 매물이 한 에이전트 경쟁 |
| SEQ-11 | 만료와 PAYMENT_PENDING 경쟁 |
| SEQ-12 | 자동결제 카드 해지 |
| SEQ-13 | 대기줄 등록과 발송 실패 |
| SEQ-14 | 구매확정·자동확정과 판매자 정산 |
| SEQ-15 | 판매자 취소·분쟁 승소와 계좌 환불 |
