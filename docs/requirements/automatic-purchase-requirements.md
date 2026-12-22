# 자동구매 기능 요구사항 정의서

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` (§§1–15)
> 제공자 계약: 카드결제(자동구매 승인·환불)는 `docs/integrations/toss-payments-contract.md`(VERDICT: PASS, 2026-09-01)가 정본이다. 계좌 인증·판매자 정산 이체는 여전히 `docs/integrations/ssafy-card-payment-contract.md`(VERDICT: PASS, 2026-08-26)가 정본이다 — 카드결제 제공자만 SSAFY 금융망에서 토스페이먼츠로 교체됐다(2026-09-01 개정).
> 작성일: 2026-08-26. 이 문서의 요구사항 ID는 ERD·API 명세·시퀀스 다이어그램이 참조하는 유일한 식별자 집합이다. ID를 지우거나 번호를 재사용하지 않는다.

## 목차

- [1. 목적과 범위](#1-목적과-범위)
- [2. 액터](#2-액터)
- [3. 상태 정의](#3-상태-정의)
- [4. 등록·수정·종료 요구사항](#4-등록수정종료-요구사항)
- [5. 매칭 요구사항](#5-매칭-요구사항)
- [6. 카드 결제·복구 요구사항](#6-카드-결제복구-요구사항)
- [7. 알림 요구사항](#7-알림-요구사항)
- [8. 정산·환불 연계 요구사항](#8-정산환불-연계-요구사항)
- [9. 비기능 요구사항](#9-비기능-요구사항)
- [10. 인수 조건](#10-인수-조건)
- [11. 추적성 매트릭스](#11-추적성-매트릭스)

## 1. 목적과 범위

조건 등록부터 카드 자동결제 결과 확정, 실패 복구, 알림까지를 정의한다.

### 1.1 범위 안

- 자동구매 에이전트(조건)의 등록·수정·연장·취소·만료·재생성
- 매물/에이전트/더치 틱/복구 스캔이 촉발하는 매칭과 우선순위
- 매물 선점, 토스페이먼츠 빌링 승인 한 번, 결과 확정
- 불명확 응답 대사(reconciliation), 재시작 복구, 관리자 확인
- 웹 알림과 SMS 보조 알림
- 자동구매 주문의 구매확정·정산(계좌 이체), 판매자 취소·분쟁으로 인한 환불(카드 취소) 연계

### 1.2 범위 밖

- 암표 규제 대응, 실제 예매처 연동
- GETIT 지갑·충전·출금·예치금 잠금, 플랫폼 수수료 계산
- 부분 구매, 부분 환불, 여러 카드 연속 승인 시도, 에이전트 일시정지·자동 연장·자동 재생성

**환불 수단이 2026-09-01에 뒤집혔다.** 원래는 SSAFY 금융망의 원 카드 거래 취소(`deleteTransaction`)를 카드번호·CVC 원문 요구·취소 식별자 부재·청구서 발행 후 취소 불가라는 세 제약으로 배제하고, 환불을 플랫폼 정산 계좌 → 구매자 인증 계좌 이체로 재설계했었다. 카드결제 제공자를 토스페이먼츠로 바꾸면서 그 세 제약이 사라졌다 — 토스페이먼츠의 결제 취소는 `paymentKey`만으로 되고 카드 원문이 필요 없다. 그래서 환불은 다시 카드 취소로 되돌아간다(`AP-PAY-011`). **판매자에게 나가는 정산은 이 변경과 무관하게 여전히 계좌 이체다** — PG는 가맹점 정산계좌로 돈을 넣어줄 뿐 플랫폼이 판매자에게 나눠주는 건 플랫폼의 책임이기 때문이다.

### 1.3 요구사항 매니페스트

아래 표가 규범(normative) 원본이다. ID와 규칙 문장은 변경하지 않으며, 하위 산출물은 이 ID만 사용한다. 각 ID는 §4–§9에 원자적 한국어 요구사항으로, §10에 `AC-<ID>` 인수 조건 한 행으로 정확히 한 번씩 대응한다.

| ID | Normative rule |
|---|---|
| AP-REG-001 | Registration requires an ACTIVE owned payment method, performance, max unit price, quantity, and expiry. |
| AP-REG-002 | Registration does not check card balance or available credit. |
| AP-REG-003 | Expiry is at most 24 hours and never later than the performance's final session start. |
| AP-REG-004 | ACTIVE edit or extension updates created_at and version. |
| AP-REG-005 | PAYMENT_PENDING and terminal agents reject edit, extension, and cancellation. |
| AP-REG-006 | Pause, automatic extension, and automatic recreation do not exist. |
| AP-REG-007 | Recreate copies conditions into a new id and created_at after payment-method validation. |
| AP-REG-008 | Revocation terminates linked ACTIVE agents and is deferred for PAYMENT_PENDING agents. |
| AP-REG-009 | Zone choices are aggregated from the performance's available listings and may be typed only when that aggregate is empty; floor is a range that never depends on the aggregate. |
| AP-REG-010 | A member may hold at most one ACTIVE or PAYMENT_PENDING agent per performance; registration and recreate beyond that are rejected. |
| AP-REG-011 | The owner may hide terminal agents from the list one by one or all at once; the row, status, and version do not change. |
| AP-MATCH-001 | All five matching trigger classes execute immediately or through the recovery scan. |
| AP-MATCH-002 | Listing-triggered candidates use agent.created_at then agent.id. |
| AP-MATCH-003 | Agent/recovery candidates use listing.created_at then listing.id and reapply agent priority. |
| AP-MATCH-004 | Candidate prefilter uses performance, optional session, exact quantity, max price, and active/available states. |
| AP-MATCH-005 | Detail matching applies seat, floor, number, adjacency, delivery, and seller-rating rules. |
| AP-MATCH-006 | Buyer NULL allows all; missing required seller data mismatches. |
| AP-MATCH-007 | Partial purchase is forbidden and quantity must match exactly. |
| AP-MATCH-008 | The listing row lock precedes conditional agent claim, and listing-triggered automatic matching wins a concurrent manual purchase for that listing. |
| AP-MATCH-009 | Dutch unit price is calculated at match time and snapshotted. |
| AP-MATCH-010 | An agent never matches a listing its own owner is selling. |
| AP-PAY-001 | Claim transaction writes listing/agent PAYMENT_PENDING and payment REQUESTED. |
| AP-PAY-002 | Before one external authorization after claim commit, a durable provider idempotency key and order id are committed; every retry or restart reuses the same key so the provider's own idempotency guarantee prevents a second charge. |
| AP-PAY-003 | Success writes payment SUCCEEDED, order PAID, listing SOLD, and agent DONE atomically. |
| AP-PAY-004 | Clear decline writes payment FAILED, listing AVAILABLE, and agent PAYMENT_FAILED, then matches the next candidate. |
| AP-PAY-005 | Ambiguous response writes only payment UNKNOWN; listing and agent stay PAYMENT_PENDING. |
| AP-PAY-006 | Reconciliation retries with the same provider idempotency key and, if still undetermined, queries the provider by order id; no fixed polling schedule. |
| AP-PAY-007 | If idempotency-key retry and order lookup both fail to determine the result, payment becomes REVIEW_REQUIRED immediately and no second authorization occurs. |
| AP-PAY-008 | Approval followed by local failure retries finalization before refund compensation. |
| AP-PAY-009 | Provider idempotency key, provider order id, order listing, order payment, and non-null order agent are unique. |
| AP-PAY-010 | Manual, offer, and automatic purchases all use the same card payment provider; manual and offer purchases charge either a saved billing key or a widget-issued payment key, while automatic purchase always charges an arbitrary amount against a stored billing key. |
| AP-PAY-011 | Refund to the buyer is a card payment cancellation against the original payment's provider payment key, not an account transfer; settlement to the seller remains an account transfer. |
| AP-REC-001 | Administrator reconciliation resolves REVIEW_REQUIRED through normal success or failure transitions. |
| AP-REC-002 | Server restart resumes REQUESTED and UNKNOWN reconciliation without a new charge. |
| AP-REC-003 | ACTIVE agents expire automatically; PAYMENT_PENDING agents resolve before termination. |
| AP-NOTIFY-001 | Web notification and its delivery queue entry are persisted inside the result transaction; dispatch happens after commit: an outbox relay moves the queue entry to a message broker and a consumer sends it. |
| AP-NOTIFY-002 | Secondary channel (web push and SMS) failure never rolls back or changes payment/order state. |
| AP-NOTIFY-003 | Card decline and review-required states notify the buyer without exposing provider secrets. |
| AP-NOTIFY-004 | Every successful approval notifies the listing's seller that it sold, carrying the settled amount taken from the payment snapshot. |
| AP-ORDER-001 | Card-approved funds remain unsettled until buyer confirmation or automatic confirmation. |
| AP-ORDER-002 | Buyer confirmation creates settlement REQUESTED with order CONFIRMED atomically. |
| AP-ORDER-003 | Automatic confirmation occurs 24 hours after performance start unless disputed. |
| AP-ORDER-004 | Settlement transfers total amount to the verified seller account outside the DB transaction. |
| AP-ORDER-005 | Seller cancellation before ticket sent creates refund REQUESTED and order REFUND_PENDING. |
| AP-ORDER-006 | Buyer dispute victory creates refund REQUESTED and order REFUND_PENDING. |
| AP-ORDER-007 | Refund success ends as CANCELLED or REFUNDED according to its cause. |
| AP-ORDER-008 | Settlement/refund persist a durable request-start marker before one external call; afterward UNKNOWN recovery uses history lookup only and may become REVIEW_REQUIRED. |
| AP-TEST-001 | MySQL concurrency proves one order per listing and one successful order per agent. |
| AP-TEST-002 | Contract doubles cover success, decline, timeout, lost response, delayed result, and malformed response. |
| AP-TEST-003 | Restart recovery and refund-transfer compensation are verified. |
| AP-TEST-004 | Relay/consumer-side secondary channel (web push/SMS) delivery failure is verified not to alter the transaction result. |

## 2. 액터

- 구매자
- 판매자
- 관리자
- API
- 매칭 서비스
- 더치 틱 스케줄러
- AVAILABLE 매물 복구 스케줄러
- 에이전트 만료 스케줄러
- 결제 조회·조정 스케줄러
- 정산·환불 복구 서비스
- SSAFY 교육용 금융망
- 웹 알림 저장소
- SMS 제공자

## 3. 상태 정의

자동구매가 사용하는 상태 집합은 아래로 고정한다. 이 목록에 없는 상태는 만들지 않는다.

```text
payment_method       = ACTIVE, REVOKED
listing              = AVAILABLE, RESERVED, PAYMENT_PENDING, SUSPENDED_BY_POLICY, SOLD
agent                = ACTIVE, PAYMENT_PENDING, DONE, PAYMENT_FAILED,
                       PAYMENT_METHOD_INVALID, CANCELLED, EXPIRED
payment              = REQUESTED, UNKNOWN, SUCCEEDED, FAILED, REVIEW_REQUIRED, CANCELLED
order                = PAID, TICKET_SENT, CONFIRMED, REFUND_PENDING,
                       CANCELLED, DISPUTED, REFUNDED
settlement           = REQUESTED, UNKNOWN, SUCCEEDED, FAILED, REVIEW_REQUIRED
refund               = REQUESTED, UNKNOWN, SUCCEEDED, FAILED, REVIEW_REQUIRED
financial_operation  = PREPARED, STARTED, UNKNOWN, SUCCEEDED, FAILED, REVIEW_REQUIRED
seller_status        = ACTIVE, TEMPORARILY_SUSPENDED, PERMANENTLY_SUSPENDED
```

### 3.1 상태 해석 규칙

- 카드 승인 응답이 불명확할 때 `REVIEW_REQUIRED`로 바뀌는 것은 `payment`뿐이다. 같은 건의 `listing`과 `agent`는 `PAYMENT_PENDING`으로 남는다.
- `settlement`와 `refund`는 각자의 `UNKNOWN` 대사가 실패하면 독립적으로 자신의 `REVIEW_REQUIRED`가 될 수 있다.
- `payment = CANCELLED`는 "환불 완료로 결제가 상쇄됨"을 의미하며 `refund = SUCCEEDED`와 같은 트랜잭션에서 기록한다. 환불은 원 결제를 대상으로 한 토스페이먼츠 카드 취소다(`AP-PAY-011`, 2026-09-01 개정 — 이전엔 계좌 이체였고 카드 취소를 명시적으로 배제했었다).
- 에이전트 종결 상태는 `DONE`, `PAYMENT_FAILED`, `PAYMENT_METHOD_INVALID`, `CANCELLED`, `EXPIRED`다.
- `financial_operation` 전이는 `PREPARED → STARTED → SUCCEEDED|FAILED|UNKNOWN`, `UNKNOWN → SUCCEEDED|FAILED|REVIEW_REQUIRED`, `REVIEW_REQUIRED → SUCCEEDED|FAILED`(관리자)뿐이다. 원 mutation은 `PREPARED`에서만 발행하고, `STARTED` 이후에는 조회 작업 또는 실패 이체의 재시도만 생성한다. 두 경우 모두 원 작업을 `parent_operation_id`로 참조하는 새 `PREPARED` 작업이며 새 기관거래고유번호와 자체 시작 마커를 쓴다. **이 전이는 이제 `LINKED_ACCOUNT`·`SETTLEMENT`(둘 다 SSAFY 금융망)에만 적용된다** — `payment_method`·`payment`·`refund`(전부 토스페이먼츠)는 각자의 `provider_idempotency_key`로 재시도하며 이 테이블을 쓰지 않는다.
- `financial_operation.owner_type`은 이제 `LINKED_ACCOUNT`, `SETTLEMENT` 둘뿐이다. `operation_type`도 `ACCOUNT_AUTH_OPEN`, `ACCOUNT_AUTH_CHECK`, `ACCOUNT_TRANSFER`, `HISTORY_LOOKUP` 넷뿐이다(SSAFY 전용). 환불은 이 테이블을 전혀 쓰지 않고 `refund.provider_idempotency_key`로 토스페이먼츠 카드 취소를 재시도한다(`AP-PAY-011`).

### 3.2 고정 값

- 거래방식 enum은 `PIN`, `ONSITE`, `SHIPPING`, `OTHER`이고 UI 표기는 `PIN`, `현장`, `배송`, `기타`다. 교집합 선택 순서는 `PIN → ONSITE → SHIPPING → OTHER`.
- 좌석유형은 `RESERVED`, `STANDING`. 매물 유형은 `NORMAL`, `DUTCH`.
- 배송비는 `SHIPPING`일 때 정확히 3,000원, 그 외 0원. 플랫폼 수수료는 0원.
- 분쟁 사유는 `TICKET_NOT_DELIVERED`, `TICKET_INFO_MISMATCH`, `FALSE_ADJACENCY`, `UNUSABLE_OR_DUPLICATE_TICKET`, `FALSE_FACE_VALUE`, `OTHER`. 분쟁 상태는 `OPEN`, `RESOLVED`, 판정은 `BUYER_WON`, `SELLER_WON`.
- 판매자 위반 유형은 `FALSE_ADJACENCY` 하나다. `sell_suspended_until`은 임시 정지에만 존재하고 영구 정지는 종료 시각이 없다.
- 금액은 음이 아닌 정수 KRW, 시각은 API에서 ISO-8601 `+09:00`, 저장은 MySQL `DATETIME(6)` UTC, 변환 기준은 `Asia/Seoul`이다.

## 4. 등록·수정·종료 요구사항

- **AP-REG-001** 구매자는 ACTIVE 상태의 본인 자동결제 카드, 공연, 장당 최대가격, 1매 이상 20매 이하의 매수, 만료시각을 지정해야 한다.
  - 선택 조건은 회차, 좌석등급(복수), 좌석유형, 층 범위, 구역(복수), 열 범위, 앞번호 범위, 연석, 거래방식(복수), 판매자 최소평점이다.
  - 앞번호 범위는 하한(`min_front_number`)과 상한(`max_front_number`)이고 둘 다 좌석유형을 선택했을 때만 입력할 수 있다. 한쪽만 넣어도 되며 둘 다 넣으면 하한 ≤ 상한이어야 한다. 연석은 지정석 2매 이상일 때만 노출한다.
  - 열 범위는 하한(`min_row_no`)과 상한(`max_row_no`)이며 지정석에서만 입력할 수 있다. 스탠딩에는 열이 없다(ERD §3.6에서 `row_no`는 `RESERVED` 필수·`STANDING` NULL). 한쪽만 넣어도 되고 둘 다 넣으면 하한 ≤ 상한이어야 한다.
  - **층도 2026-09-23부터 범위다**(`min_floor`·`max_floor`). 지정석에서만 입력할 수 있고 각각 -10~99이며(`listing.floor`와 같은 범위) 둘 다 넣으면 하한 ≤ 상한이다. 원래는 복수 선택(`floors` JSON)이었고 그 공연의 매물에서 집계한 후보 중에서만 고를 수 있었는데, **그러면 매물이 하나도 없는 공연에서 층을 걸 방법이 사라진다.** 아직 오지 않은 매물을 기다리는 것이 에이전트의 본래 쓰임인데 그 경우에만 축 하나가 빠지는 셈이었다. `listing.floor`는 INT라 구역과 달리 구매자가 적은 `1`과 판매자가 적은 `1` 사이에 표기가 갈라질 여지가 없어, 후보 없이 적게 해도 위험이 없다. 없는 층을 적으면 안 잡힐 뿐이다.
  - **구역은 2026-09-23부터 조건이다.** 원본 설계 §7.2는 "미래 매물의 구역 표기를 예측할 수 없다"는 이유로 뺐고 그 근거 자체는 지금도 옳다 — 다만 그것은 구매자가 구역을 **아무 근거 없이 적는** 경우의 이야기다. 후보가 있으면 그 목록에서만 고르게 해 표기를 예측할 필요를 없앤다(`AP-REG-009`). 검색 필터가 같은 방식으로 이미 구역을 다룬다(`SRCH-FLT-008`).
  - 새 에이전트는 `version = 0`, `status = ACTIVE`로 생성한다.
- **AP-REG-009** 구역 조건의 후보는 그 공연에 지금 등록된 구매 가능 매물에서 집계한다. 후보가 있으면 구매자는 그 목록에서만 고르고, **후보가 하나도 없을 때에 한해 직접 적을 수 있다.** 층은 범위이므로 이 집계에 매이지 않는다.
  - **구역만 후보에 매인다.** 구역은 판매자 자유 입력 문자열이라 구매자가 짐작해 적으면 한 글자만 달라도 영영 안 잡히는 조건이 만들어진다. 층은 INT라 그 위험이 없어 후보와 무관하게 범위로 적는다(`AP-REG-001`).
  - **후보가 비면 구역도 직접 입력을 연다.** 아직 매물이 하나도 없는 공연에 미리 조건을 걸어 두는 것이 에이전트의 본래 쓰임인데, 후보가 비었다고 구역 줄 자체를 지우면 그 사람은 구역을 영영 걸 수 없다. 후보가 생기는 순간부터는 다시 목록에서만 고른다 — 고를 수 있는 값이 있는데 적게 하면 오타가 들어온다.
  - **집계한 층은 버리지 않고 참고로 보여 준다.** `seat-options`의 `floors`는 그대로 두고 화면이 "지금 올라온 매물은 1·2층"이라고 한 줄 적는다. 고를 값을 강제하는 것이 아니라 범위를 정할 근거를 주는 것이다.
  - **직접 입력의 파싱 규칙은 하나다.** 쉼표(`,`)로 나누고, 각 조각의 **앞뒤 공백만** 없애고, 빈 조각과 완전히 같은 중복을 버린다. 최대 10개이며 각 30자 이하다(`ZONE_INVALID`와 같은 한계).
    - **가운데 공백·대소문자·기호는 손대지 않는다.** 판매자 등록도 `zone`을 `trim()`만 하고 저장하며(ERD §3.6), 매칭은 정확히 일치다. 여기서 더 다듬으면 판매자가 실제로 저장한 문자열과 어긋나 오히려 안 잡힌다.
    - 쉼표가 들어간 구역명은 이 규칙으로 표현할 수 없다. 그래서 **판매 등록이 구역명의 쉼표를 막는다**(`LIST-REG-004`, 422 `ZONE_COMMA_NOT_ALLOWED`) — 표현할 수 없는 값이 애초에 저장되지 않으므로 구분자 선택이 지목 불가능한 매물을 만들지 않는다. 그 규칙보다 먼저 저장된 값이 있다면 후보 목록에서 고르는 길만 남는다.
    - 화면은 파싱 결과를 칩으로 되비춰 무엇이 조건으로 나가는지 보이게 한다. 적은 그대로가 아니라 파싱된 값이 저장된다.
  - 집계는 후보 목록일 뿐 조건의 의미를 바꾸지 않는다. 고른 값의 매물이 팔려 후보에서 사라져도 에이전트 조건은 그대로 남는다 — 에이전트는 아직 오지 않은 매물을 기다리는 것이므로 검색의 `SRCH-OPT-005`(사라진 선택값 자동 해제)를 적용하지 않는다.
  - **목록에 없는 표기로 올라온 매물은 잡히지 않는다.** 같은 자리를 `A구역`과 `A블록`으로 적는 판매자가 있으면 한쪽만 걸린다. 구역이 판매자 자유 입력 문자열인 한 없앨 수 없는 한계이므로(`SRCH-FLT-008`과 같다) 화면이 "지금 등록된 매물 기준"임을, 직접 입력 자리에서는 "적은 것과 똑같이 적힌 매물만 잡힌다"를 밝힌다.
  - 서버는 후보 목록을 강제하지 않는다. 목록 밖의 값이 와도 400·422가 아니다 — 후보는 조회 시점의 집계라 검증 기준으로 삼으면 같은 요청이 매물 상황에 따라 되기도 하고 안 되기도 한다. 서버가 보는 것은 개수·길이뿐이다(`ZONE_INVALID`).
- **AP-REG-002** 등록 시 카드 한도나 결제 가능 금액을 조회하지 않는다.
  - 카드 한도·상태 판단은 체결 시각의 승인 호출에서만 이뤄진다. 한도 초과는 AP-PAY-004의 명확한 실패로 처리한다.
- **AP-REG-003** 만료시각은 현재부터 최대 24시간이며 공연 마지막 회차 시작시각을 넘지 않는다.
  - 등록·연장 화면은 `10분 / 30분 / 1시간 / 3시간` 빠른 선택과 직접 입력을 제공한다.
  - 두 상한 중 하나라도 넘는 요청은 도메인 검증 실패로 거부하고 에이전트를 생성·갱신하지 않는다.
- **AP-REG-004** ACTIVE 상태의 수정·연장은 created_at과 version을 갱신한다.
  - 수정 대상은 조건, 장당 최대가격, 매수, 자동결제 카드, 만료시각이다.
  - `created_at` 갱신으로 에이전트는 우선순위 대기열 뒤로 이동한다. 오래된 에이전트를 고쳐 쓰거나 반복 연장해 1순위를 영구 점유하는 것을 막기 위한 규칙이다.
- **AP-REG-005** PAYMENT_PENDING 및 종결 상태는 수정·연장·취소를 거부한다.
  - `PAYMENT_PENDING`부터는 조회만 허용한다. 거부는 상태 충돌로 응답하며 어떤 상태도 바꾸지 않는다.
  - **동시에 도착해도 먼저 커밋한 쪽만 성립한다.** 수정·연장·취소가 선점·만료·카드 해지와 겹치면 뒤에 온 쪽은 409이거나 후보를 건너뛴다. 취소된 에이전트에 결제가 생기거나, 고치기 전 조건으로 결제되거나, 만료된 에이전트가 되살아나는 일이 없어야 한다. 그래서 사용자 요청뿐 아니라 매칭·만료·결제 확정의 전이도 `version`을 올린다.
- **AP-REG-006** 일시정지·자동 연장·자동 재생성은 제공하지 않으며, 사용자 호출 재생성은 AP-REG-007로만 수행한다.
  - 잠시 멈추려면 취소하고 다시 등록한다. 새 에이전트는 새 `created_at`으로 우선순위를 받는다.
- **AP-REG-007** 본인 소유 ACTIVE 자동결제 카드로 조건을 복사해 새 id, created_at, version 0의 에이전트를 생성한다.
  - 원본 에이전트의 종결 상태는 그대로 유지하고, 카드가 `REVOKED`이거나 타인 소유면 생성하지 않는다.
  - **원본 하나당 재생성은 한 번뿐이다.** 이미 재생성한 원본에 다시 요청하면 `409 AGENT_ALREADY_RECREATED`이며 아무것도 생성하지 않는다. 같은 조건을 한 건 더 걸고 싶으면 새로 등록한다 — 재생성 버튼을 두 번 눌러 조건이 같은 ACTIVE 에이전트가 둘이 되면 각자 다른 매물을 잡아 카드가 두 번 청구된다.
- **AP-REG-008** 결제수단 등록·수정·해지는 외부 호출 전에 `provider_idempotency_key`를 커밋한다(AP-PAY-002와 같은 원리). 계좌 인증(SSAFY, 판매자 전용)은 여전히 `financial_operation` 시작 마커를 쓴다. 결제수단 해지는 연결된 ACTIVE 에이전트를 PAYMENT_METHOD_INVALID로 종료하고 PAYMENT_PENDING 에이전트는 결제 결과 확정 뒤 해지한다.
  - GETIT은 카드번호 전체와 CVC를 저장하지 않는다. 토스페이먼츠 빌링키, 카드사, 마스킹 번호, 별칭만 저장한다.
  - 등록은 빌링키 발급 **단일 호출**이다(카드번호·유효기간·카드 비밀번호 앞 2자리·생년월일 또는 사업자등록번호). 응답을 잃으면 빌링키 없는 행이 남고 이 행은 어디에도 쓰이지 않는다. 카드 원문을 저장하지 않으므로 서버가 다시 부르지 않고, 회원이 다시 요청하면 새 키로 발급한다. 발급은 돈을 움직이지 않는다. 카드 교체 중이었다면 쓰던 카드가 그대로 남는다. 카드 교체는 새 빌링키를 다시 발급해 값을 덮어쓰는 것이며, 기존 빌링키를 "수정"하는 별도 API가 아니다. 해지는 빌링키 삭제 API를 호출하며, GETIT 쪽 `REVOKED` 커밋이 먼저이므로 삭제 호출이 실패해도 사용자 관점의 해지는 이미 성립한다(빌링키 삭제의 재호출 안전성은 **원문 미확인**).
- **AP-REG-010** 한 회원이 한 공연에 진행 중으로 둘 수 있는 에이전트는 하나다. 진행 중은 `ACTIVE`·`PAYMENT_PENDING`이며, 이미 하나가 있으면 등록(`AP-REG-001`)과 재생성(`AP-REG-007`)을 `409 AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE`로 거부하고 아무것도 생성하지 않는다(2026-09-26 제품 결정).
  - **독점을 막기 위한 규칙이다.** 에이전트는 조건이 맞는 매물을 먼저 등록한 순서로 잡으므로(`AP-MATCH-002`) 한 사람이 같은 공연에 조건을 조금씩 바꾼 에이전트를 여러 개 걸어 두면 그 공연의 새 매물을 혼자 쓸어 간다. 만료 상한 24시간(`AP-REG-003`)은 그대로 두고 개수로 막는다.
  - **종결된 에이전트는 세지 않는다**(`DONE`·`PAYMENT_FAILED`·`PAYMENT_METHOD_INVALID`·`CANCELLED`·`EXPIRED`). 취소하거나 끝나면 곧바로 다시 걸 수 있다. `PAYMENT_PENDING`을 세는 것은 결제 결과가 나오기 전에 새 에이전트를 받으면 같은 공연에 청구가 둘 걸릴 수 있어서다.
  - **공연 단위다.** 회차·좌석 조건이 달라도 같은 공연이면 하나로 센다. 다른 공연에는 영향이 없다.
  - **재생성도 같은 제한을 받는다.** 원본은 종결 상태여야만 재생성되므로(`AP-REG-007`) 원본 자신은 세지 않고, 같은 공연에 **다른** 진행 중 에이전트가 있을 때만 막힌다. 이 거절은 원본의 재생성 1회를 쓰지 않는다 — 막던 것을 취소하면 같은 원본을 다시 재생성할 수 있다. 수정·연장(`AP-REG-004`)은 새 에이전트를 만들지 않으므로 해당이 없다.
  - **소급하지 않는다.** 이 규칙 이전에 같은 공연에 여러 개를 걸어 둔 회원의 에이전트는 그대로 두고 취소하지 않는다. 막는 것은 새 등록·재생성뿐이며, 그 회원은 진행 중인 것이 하나 이하로 줄어들 때까지 그 공연에 새로 걸 수 없다.
  - **동시 요청에도 하나만 생긴다.** 같은 회원의 등록·재생성 두 건이 동시에 들어와도 둘 다 세지 않고 지나가 둘 다 생성되는 일이 없어야 한다. 같은 `Idempotency-Key`의 재전송은 원 응답을 재생하므로(trade-api.md §1.5) 이 제한에 걸리지 않는다.
- **AP-REG-011** 소유자는 종결된 에이전트를 목록에서 한 건씩 또는 한 번에 숨길 수 있다. 숨겨도 에이전트 행·상태·`version`은 바뀌지 않는다(2026-09-26 제품 결정).
  - **끝난 자동구매가 목록에 끝없이 쌓인다.** 종결 상태는 조회만 허용되므로(`AP-REG-005`) 지울 길이 없었고, 이전 기록이 늘수록 다시 등록할 원본을 찾기 어려워졌다.
  - **행을 지우지 않는다.** `payment`·`order`가 `agent_id`로, 재생성본이 `source_agent_id`로 이 행을 참조한다. 숨김은 새 상태가 아니라 소유자의 표시 값이다 — 상태 어휘를 늘리지 않는다(`listing.deleted_at`·`chat_room.buyer_hidden_at`과 같은 소프트 숨김 관용구).
  - **종결 상태만 숨긴다**(`DONE`·`PAYMENT_FAILED`·`PAYMENT_METHOD_INVALID`·`CANCELLED`·`EXPIRED`). `ACTIVE`·`PAYMENT_PENDING`은 결제가 걸릴 수 있는 에이전트라 화면에서 사라지면 안 되므로 `409 AGENT_NOT_HIDEABLE`로 거부하고 아무것도 바꾸지 않는다. 한 번에 숨기기는 요청 시점의 종결 에이전트만 숨기고 진행 중인 것은 남긴다.
  - **이미 숨긴 것을 다시 숨겨도 성공이며 처음 숨긴 시각이 남는다.** 응답을 못 받은 재시도가 오류로 보이면 안 된다.
  - **숨김은 목록에만 작용한다.** 상세 조회, 결제·주문 조회, 재생성 1회 판정(`AP-REG-007`), 공연당 하나 판정(`AP-REG-010`)은 숨김과 무관하다. 재생성본을 숨겨도 원본은 이미 재생성된 것이고, 숨긴 원본도 다시 재생성할 수 없다.
  - **`version`을 올리지 않는다.** 종결 상태에서 나가는 전이가 없어 막을 동시 수정이 없고, 올리면 목록을 연 다른 화면이 들고 있는 값만 낡는다.
  - **되돌리기는 제공하지 않는다.** 화면은 지우기 전에 한 번 확인을 받는다.

## 5. 매칭 요구사항

- **AP-MATCH-001** 다섯 종류의 매칭 트리거는 즉시 실행되거나 복구 스캔으로 실행된다. 트리거는 매물이 거래 가능 상태로 등록·수정된 순간, 가격제안 예약이 만료·취소되어 매물이 AVAILABLE로 복귀한 순간, 더치옥션 가격이 한 칸 내려간 순간(1분 스케줄), 에이전트가 등록·수정으로 ACTIVE가 된 순간, 그리고 AVAILABLE 매물 주기 재검사다.
  - 복구 스캔은 정상 경로가 아니라 이벤트 유실과 서버 중단을 메꾸는 안전망이다. 한 번 돌 때마다 `AVAILABLE` 매물 **전부**를 대상으로 하며 건수로 자르지 않는다 — 오래된 것부터 N건만 보면 안 팔리는 매물이 그 자리를 계속 차지해 뒤의 매물은 영영 다시 확인되지 않는다.
  - 복구 스캔은 잠그지 않고 먼저 맞춰 본 뒤 맞는 에이전트가 있는 매물만 잠근다. 최종 판정은 잠근 뒤에 다시 한다.
  - 매물별 매칭 함수는 멱등하다. 첫 줄에서 매물 상태가 `AVAILABLE`이 아니면 종료하므로 즉시 실행과 스캔이 겹쳐도 주문을 중복 생성하지 않는다. 별도 분산 락과 이벤트 큐를 두지 않는다.
- **AP-MATCH-002** 매물에서 시작한 매칭은 후보 에이전트를 `agent.created_at ASC, agent.id ASC`로 확인한다.
- **AP-MATCH-003** 에이전트에서 시작한 매칭과 복구 스캔은 매물을 `listing.created_at ASC, listing.id ASC`로 확인하고, 각 매물에서 전체 에이전트 우선순위를 다시 적용한다.
  - 따라서 새 에이전트가 오래된 매물을 발견해도 더 먼저 등록된 에이전트가 있으면 그 에이전트가 체결된다.
  - 새 에이전트의 탐색은 누가 샀든 한 건이 체결되면 끝난다. 등록 요청 하나가 다른 사람의 카드 승인을 여러 번 기다리지 않게 하려는 것이고, 남은 매물은 복구 스캔이 잇는다.
  - 에이전트는 공연 하나에만 걸리므로(`AP-REG-001`) 복구 스캔이 공연별로 나눠 확인해도 이 순서는 같다.
- **AP-MATCH-004** SQL 후보 선별은 같은 공연, 선택된 경우의 회차, 정확히 일치하는 매수, `max_unit_price >= current_unit_price`, 에이전트 `ACTIVE`, 매물 `AVAILABLE`만 사용한다.
  - 전부 인덱스 조건이며 자식 테이블 JOIN을 만들지 않는다. 남은 후보는 **건수를 자르지 않고** 상세 매칭이 순서대로 확인한다. 앞쪽 후보가 상세 조건에서 떨어졌을 때 잘린 뒤쪽의 맞는 후보를 놓치지 않기 위해서다.
- **AP-MATCH-005** 연석 조건은 RESERVED·2매 이상에만 적용한다. 모든 좌석은 같은 회차·층·구역·열이고 번호가 존재하며 중복되지 않아야 하지만, 번호의 산술적 연속성은 요구하지 않고 판매자 표기를 신뢰한다. STANDING에는 연석 조건을 적용하지 않는다.
  - 상세 매칭은 좌석유형·좌석등급, 층, 구역, 앞번호 범위, 연석, 거래방식 교집합, 판매자 평점을 확인한다.
  - `min_front_number`·`max_front_number`는 `RESERVED`에서 좌석번호, `STANDING`에서 입장번호와 비교한다.
  - 앞번호 판정은 **매물의 모든 번호가 범위 안일 때만 통과**한다. 번호 하나라도 범위를 벗어나면 불일치다. 최솟값만 보면 앞자리 1장과 뒷자리 1장을 묶은 2매 매물이 앞자리 조건을 통과해 버린다.
  - **상한 판정은 검색 필터와 같은 술어다**(`SRCH-FLT-007`). 하한은 에이전트에만 있다 — 검색 필터 항목은 `SRCH-FLT-001`이 못박은 닫힌 집합이라 거기에 축을 더하지 않는다. 검색은 지금 있는 것을 훑는 일이라 목록을 보며 좁히면 되지만, 에이전트는 아직 없는 것을 기다리므로 "너무 앞자리는 비싸서 싫다" 같은 하한을 미리 적어 둘 데가 필요하다.
  - 구역은 `listing.zone` 문자열과 정확히 일치할 때만 통과한다. 부분 일치·대소문자 무시·공백 제거 같은 느슨한 대조를 하지 않는다 — 자동구매는 일치하는 순간 결제가 나가므로 틀린 자리를 사는 쪽이 못 사는 쪽보다 나쁘다.
  - **열 범위는 숫자로만 적힌 열에만 걸린다.** `listing.row_no`는 `VARCHAR(20)`이고 ERD §3.6이 그 이유를 적어 뒀다 — "공연장 표기가 숫자가 아닐 수 있어 문자열이다". `가`열·`A`열 사이에는 대소 관계가 없어 범위 판정이 성립하지 않으므로, 순수 숫자인 열만 정수로 읽어(`listing.row_no_num`) 비교한다. **열 범위 조건을 건 에이전트에게 숫자가 아닌 열의 매물은 불일치다**(`AP-MATCH-006`의 "판정에 필요한 판매자 값이 없으면 불일치"와 같다). 조건을 걸지 않으면 그런 매물도 그대로 후보다.
  - 거래방식은 매물과 에이전트의 교집합이 하나라도 있으면 일치이고, 없으면 불일치다. 교집합이 여럿이면 서버가 `PIN → ONSITE → SHIPPING → OTHER` 고정 순서로 실제 주문 방식 하나를 고른다. 구매자에게 선호 순서를 입력받지 않는다.
  - 판매자 평점 조건은 `min_seller_review_score` 이상인 판매자만 통과시킨다.
  - 연석 조건을 켠 에이전트는 `seller_attested_adjacent = true` 매물만 후보로 삼고, 다른 조건까지 충족하면 별도 구매자 확인 없이 §6의 자동결제를 즉시 실행한다.
- **AP-MATCH-006** 구매자 조건의 빈 값은 전부 허용이고, 매칭에 필요한 판매자 값이 없으면 불일치다.
  - 복수 선택 JSON 조건은 SQL NULL이 아니다. `[]`는 제한 없음, 비어 있지 않은 배열은 그중 하나 일치다.
  - `seat_type`, `session_id`, `min_floor`, `max_floor`, `min_row_no`, `max_row_no`, `min_front_number`, `max_front_number`, `min_seller_review_score`의 NULL과 `adjacent_only = false`는 제한 없음을 뜻한다.
  - 구역 조건을 건 에이전트에게 `zone`이 NULL인 매물은 불일치다. 구역은 판매자 선택 입력이라 비어 있을 수 있고, 값이 없으면 판정할 수 없다.
  - 열 범위 조건을 건 에이전트에게 `row_no_num`이 NULL인 매물(숫자가 아닌 열, 그리고 열이 없는 스탠딩)은 불일치다.
  - 층 범위 조건을 건 에이전트에게 `floor`가 NULL인 매물(스탠딩)은 불일치다. 범위 밖의 층도 불일치이며, **그 공연에 그런 층이 아예 없으면 아무것도 안 잡힐 뿐 오류가 아니다**(`AP-REG-009`).
  - 따라서 판매자 필수 항목만 구매자 조건이 될 수 있다.
- **AP-MATCH-007** 부분 구매는 금지하고 매수는 정확히 일치해야 한다. 3매 매물을 2매만 살 수 없고, 2매 조건에 3매 매물은 잡히지 않는다.
- **AP-MATCH-008** 매물 행 잠금이 조건부 에이전트 선점보다 앞서고, 매물에서 시작한 자동 매칭은 같은 매물에 대한 동시 수동 구매를 이긴다.
  - 매칭은 `SELECT ... FOR UPDATE`로 매물 한 줄만 짧게 잡는다. 여러 행을 잡지 않는다.
  - 에이전트는 조회 잠금 없이 `UPDATE agent SET status = 'PAYMENT_PENDING', version = version + 1 WHERE id = :id AND status = 'ACTIVE' AND version = :readVersion`으로 선점한다. `:readVersion`은 상세 매칭이 조건을 읽은 시점의 값이다. 영향 행이 1인 트랜잭션만 결제를 계속하고, 0이면 해당 후보를 건너뛴다.
  - 수동 구매·가격제안 결제·예약 만료도 같은 매물 행 잠금을 지나므로, 먼저 잠금을 잡은 쪽이 이기고 진 쪽은 바뀐 상태를 보고 종료한다.
  - 자동 매칭이 동시 수동 구매를 이기는 근거는 매물 등록·수정 매칭이 그 매물의 등록·수정 트랜잭션 안에서, 이미 매물 행 잠금을 보유한 상태로 실행된다는 것이다. 따라서 그 경쟁에서는 자동 매칭이 항상 먼저 잠금을 보유한다.
  - 밀린 후보에게는 알림을 보내지 않는다.
- **AP-MATCH-010** 에이전트는 자기 소유자가 판매하는 매물을 매칭하지 않는다. `listing.seller_id = agent.user_id`인 매물은 SQL 후보 선별을 통과하더라도 상세 매칭에서 제외한다.
  - 수동 구매의 `SELF_PURCHASE_FORBIDDEN`과 같은 규칙이며 자동구매에서의 표현이다. 구매자에게는 오류를 돌려줄 자리가 없으므로 후보에서 조용히 빠진다.
  - 본인 매물을 체결하면 승인까지 나간 뒤 주문·채팅방 생성이 실패한다. 채팅방은 판매자와 구매자가 서로 다름을 전제하기 때문이다(OFFER-CHAT-001). 그 경우 보상 환불로만 풀리고 에이전트는 `PAYMENT_FAILED`로 끝난다.
- **AP-MATCH-009** 더치옥션 장당 가격은 `max(최저가, 시작가 - 하락폭 × ⌊(now - 시작시각) / 하락간격⌋)`로 체결 시각에 계산하고 `payment`와 `order`에 스냅샷한다.
  - 더치 가격은 DB에 갱신하지 않고 가격 변동 이력 테이블도 두지 않는다. 스냅샷 이후의 가격 하락은 확정된 주문 금액을 바꾸지 않는다.

## 6. 카드 결제·복구 요구사항

- **AP-PAY-001** 선점 트랜잭션은 listing과 agent를 PAYMENT_PENDING으로 바꾸고 payment REQUESTED를 저장한다.
  - 같은 트랜잭션에서 체결 단가, 매수, 거래방식, 배송비, 총액을 스냅샷한다. 총액은 `단가 × 매수 + 배송비`다.
- **AP-PAY-002** 선점 커밋 뒤 `provider_idempotency_key`와 `provider_order_id`를 별도 커밋한 후 카드 승인 API를 한 번만 호출하며, 재시작·재시도는 항상 같은 `provider_idempotency_key`를 재사용한다.
  - `provider_idempotency_key`는 GETIT이 채번해 토스페이먼츠 호출마다 `Idempotency-Key` 헤더로 보내는 값이다. 토스페이먼츠는 같은 키의 재요청에 저장된 원 응답을 그대로 재생하므로(15일 유효), 재시도는 새 승인을 일으키지 않는다(`docs/integrations/toss-payments-contract.md`).
  - 외부 호출은 DB 트랜잭션 밖에서 수행한다. `provider_order_id`도 같은 마커 트랜잭션에서 커밋하며 재사용하지 않는다.
  - SSAFY 시절의 (구독, 결제일, 금액) 이력 대사, 1원 센티널 배제 규칙, 동일 결제수단 직렬화 불변식은 더 이상 필요 없다 — 토스페이먼츠의 멱등 보장이 그 문제 자체를 없앤다.
  - 승인이 열려 있는 동안 그 결제수단을 교체하지 못하게 하는 보호(`ix_payment_method_open`, `PATCH /api/payment-methods/{paymentMethodId}`의 409 `PAYMENT_IN_PROGRESS`)는 **수동·가격제안의 등록 카드 승인에도 그대로 적용된다.** 그 경로가 `payment.payment_method_id`를 채우게 됐기 때문이다(AP-PAY-010). 직렬화 지연은 **한 방향으로만** 작동한다 — 사람의 승인은 같은 카드에 열린 결제가 있어도 미루지 않지만(누군가 응답을 기다리고 있다), 사람의 승인이 열려 있으면 같은 카드의 **이후 에이전트 승인은 미뤄진다.** 열린 결제를 세는 쪽이 사람의 결제도 함께 세기 때문이며, 이것이 이 기능이 만든 새 결과다.
  - 에이전트 결제끼리는 **먼저 만든 것부터** 승인한다. 나보다 늦게 만들어졌고 아직 승인을 보내지 않은 에이전트 결제는 선행 결제로 세지 않는다. 서로 세면 두 결제가 상대를 기다리며 영원히 승인되지 않는다.
- **AP-PAY-003** 성공은 payment SUCCEEDED, order PAID, listing SOLD, agent DONE을 원자적으로 기록한다.
- **AP-PAY-004** 명확한 실패는 payment FAILED, listing AVAILABLE, agent PAYMENT_FAILED로 기록하고 다음 후보를 매칭한다.
  - 여러 카드를 차례로 승인 시도하지 않는다. 구매자는 실패 원인을 확인한 뒤 AP-REG-007로 같은 조건의 새 에이전트를 등록할 수 있다.
  - "명확한 실패"의 판정 기준은 API 명세 §4.3의 응답 분류표가 정본이다. 문서화된 업무 거절 코드 목록에 정확히 들어맞는 응답만 `FAILED`이며 그 밖의 모든 응답은 `UNKNOWN`이다.
- **AP-PAY-005** 불명확 응답은 payment UNKNOWN으로 기록하고 listing과 agent는 PAYMENT_PENDING으로 유지한다.
  - 타임아웃, 응답 유실, 형식이 깨진 응답은 실패가 아니라 `UNKNOWN`이다. `UNKNOWN` 동안 매물을 다시 판매하지 않는다.
  - 분류의 기본값은 `UNKNOWN`이며 `FAILED`가 아니다. 전체 분류표는 API 명세 §4.3에 있다. `FAILED`로 오분류하면 매물이 풀리고 에이전트가 종결해 되돌릴 수 없기 때문이다.
- **AP-PAY-006** `UNKNOWN`이 되면 같은 `provider_idempotency_key`로 즉시 재시도하고, 그래도 판별이 안 되면 `GET /v1/payments/orders/{provider_order_id}`로 조회한다. 고정된 폴링 일정은 없다.
  - 이 경로는 자동구매·수동구매·가격제안 결제 **셋 다 동일**하다 — 셋 다 토스페이먼츠 하나를 쓰므로 SSAFY 시절처럼 경로별로 복구 수단이 갈리지 않는다.
  - **위젯으로 낸 결제와 승인 뒤 빌링키가 사라진 결제는 재시도를 건너뛰고 조회로 간다.** 다시 보낼 수단이 없을 뿐이지 승인이 실패한 것은 아니므로 여기서 `FAILED`로 적지 않는다. 위젯이 준 결제 키는 승인 응답을 받은 뒤에만 저장하므로 응답을 잃으면 남아 있지 않다.
  - 조회로 확인한 성공도 확정 절차는 같다. 주문을 만들지 못하면 AP-PAY-008의 보상으로 간다.
  - 재시도·조회로도 성공·실패를 판별하지 못하면 AP-PAY-007로 넘긴다.
  - 조회는 조회 전용이므로 반복 호출해도 결제를 만들지 않는다.
- **AP-PAY-007** 재시도·조회로도 판별이 안 되면 그 즉시 payment를 REVIEW_REQUIRED로 바꾸고 재승인하지 않는다.
  - 같은 건의 listing과 agent는 `PAYMENT_PENDING`으로 유지하고 관리자 확인 전까지 매물을 보류한다. 새 `provider_idempotency_key`로도 승인을 재전송하지 않는다. 이 경로는 토스페이먼츠의 멱등 보장 덕에 극히 드물게만 발생한다.
- **AP-PAY-008** 승인 후 로컬 확정 실패는 확정 재시도 후에만 환불 보상을 수행한다.
  - 복구 작업은 먼저 주문 완성을 재시도한다. 끝내 완성할 수 없을 때만 결제 전액을 카드 취소로 환불하고(AP-PAY-011) 매물을 재공개한다.
  - 이 보상 환불은 주문이 없으므로 `refund.order_id`가 NULL이며 원 `payment`를 참조한다.
  - 보상으로 바꾸는 상태는 한 트랜잭션에 기록한다. 중간에 실패하면 아무것도 남기지 않고 다음 대사가 처음부터 다시 한다.
- **AP-PAY-009** `provider_idempotency_key`·`provider_order_id`·scoped idempotency tuple과 order의 listing/payment 및 non-null agent가 유일하다.
  - 멱등 범위는 (인증 사용자, 메서드, 경로, 리소스) 조합이다. 요청 지문과 원 응답을 저장해둔다. 같은 payload로 재요청하면 저장해둔 원 응답을 그대로 재생한다. payload가 다르면 멱등키 재사용 충돌로 거부한다. 이 재생 처리는 version·상태 검사보다 먼저 일어난다. 이건 GETIT 자체 API 계층의 멱등성이며, 토스페이먼츠에 보내는 `provider_idempotency_key`(AP-PAY-002)와는 다른 층이다.
  - 하나의 에이전트에는 성공 주문이 최대 하나다. HTTP 재요청은 기존 결제 상태를 반환하고 새 결제를 만들지 않는다.
- **AP-PAY-010** 수동·가격제안·자동구매 세 경로 모두 같은 카드결제 제공자(토스페이먼츠)를 쓴다. 자동구매는 미리 발급해둔 빌링키에 임의 금액을 청구한다(빌링 승인 API). 수동·가격제안은 **결제 경로가 둘이다** — 구매자가 등록해 둔 결제수단을 지목하면 자동구매와 같은 빌링 승인으로 청구하고, 지목하지 않으면 그때그때 프론트엔드 결제위젯이 발급한 결제 키를 확정한다(결제 승인 API). 요청이 `paymentMethodId`를 실었는지 `paymentKey`를 실었는지가 그 분기이며, 필드명·오류코드는 `docs/api/trade-api.md` §4가 정본이다.
  - **왜 경로가 둘인가.** 구매자가 이미 등록해 둔 카드를 살 때마다 다시 입력하게 할 이유가 없다. 그리고 분기 비용이 제공자 호출 한 줄뿐이다 — 승인 이후는 세 경로가 한 줄도 갈리지 않고 같은 `payment`·`order` 흐름으로 합류한다(`ESCROW-FLOW-001`).
  - **빌링키는 정기결제용으로 발급받는 값이다.** 일회성 구매를 그 키로 승인하는 것은 테스트 환경에서 그대로 동작하지만, 실서비스라면 라이브 심사에서 용도를 그렇게 신고해야 한다(`docs/integrations/toss-payments-contract.md` — 자동결제(빌링)는 라이브 전환 시 별도 리스크 검토·추가 계약 대상이다). 이 프로젝트는 테스트 환경만 쓰므로 그대로 간다. 이 판단을 여기 적어 두는 이유는, 적어 두지 않으면 나중에 같은 논의를 처음부터 다시 하기 때문이다.
  - 카드 청구액이 0보다 크면 `paymentMethodId`와 `paymentKey` 중 **정확히 하나**만 온다. 둘 다 오거나 둘 다 없는 것은 모양이 아니라 값 조합이 성립하지 않는 것이므로 422다(`escrow-order-requirements.md` §1.2). 포인트로 총액을 다 내면 카드 청구액이 0이라 **둘 다 없는 것이 정상**이고 제공자 호출 자체가 없다.
  - 지목한 결제수단은 **본인 소유이고 쓸 수 있어야 한다** — 없으면 404, 남의 것이면 403(존재를 은닉하지 않는다), 해지됐거나 빌링키가 없으면 409다. 자동구매 등록이 쓰는 것과 같은 판정이며 같은 오류코드를 쓴다(AP-REG-002의 상태 조건). 이 판정은 **매물 검증보다도, 위 422보다도 먼저** 한다 — 소유·상태는 로컬 읽기뿐이라 미룰 이유가 없고, 검증 실패가 선점·멱등키 커밋 뒤로 가면 아무도 처리할 수 없는 결제 행이 대사 큐에 쌓인다.
  - 세 경로는 승인 후 공통 `payment`·`order` 흐름으로 합류하며, 모두 `payment.provider_payment_key`를 얻는다는 점에서 이제 대칭적이다(SSAFY 시절엔 자동구매 경로만 취소 식별자가 없었다).
  - `payment.payment_method_id`는 등록 카드로 청구한 경우 **사람이 사는 경로에서도 채워진다.** 자동구매인지 아닌지는 `payment.agent_id`로만 판별한다(ERD §3.9).
- **AP-PAY-011** 구매자에게 나가는 환불은 원 결제의 `provider_payment_key`를 대상으로 한 카드 결제 취소이며 계좌 이체가 아니다.
  - 판매자 취소(`SELLER_CANCEL`), 분쟁 구매자 승소(`DISPUTE_BUYER_WON`), 승인 후 로컬 확정 실패 보상(`APPROVAL_COMPENSATION`) 셋 다 같은 카드 취소 API 하나로 처리한다.
  - **판매자에게 나가는 정산은 이 규칙과 무관하며 여전히 계좌 이체다**(AP-ORDER-004). PG는 가맹점 정산계좌로 돈을 넣어줄 뿐 플랫폼이 판매자에게 나눠주는 건 플랫폼의 책임이기 때문이다.
  - 카드 취소는 구매자의 계좌 연결 여부와 무관하게 항상 실행 가능하다 — `linked_account`는 더 이상 구매자 환불에 쓰이지 않는다(ACC-BANK-*는 판매자 정산 전용으로 좁아진다).
- **AP-REC-001** 관리자 대사는 REVIEW_REQUIRED를 정상 성공 전이 또는 정상 실패 전이로 해소한다.
  - 성공 판정은 AP-PAY-003과 같은 결과를, 실패 판정은 AP-PAY-004와 같은 결과를 기록한다. 별도 관리자 전용 상태를 만들지 않는다.
  - `settlement`·`refund`의 `REVIEW_REQUIRED`도 같은 방식으로 `SUCCEEDED` 또는 `FAILED`로만 해소한다. 판매자 페널티(`cancellation_penalty`)도 같으며 그 결과는 ESCROW-PT-002가 정한다.
  - 확인할 건을 찾지 못하면 해소할 수도 없다. 관리자는 결제·정산·환불·페널티 각각의 확인 대기 목록을 오래 기다린 순서로 조회하고, 목록이 판정에 필요한 `version`을 함께 준다. 환불 목록에는 실패로 확정돼 관리자의 재시도를 기다리는 건도 넣는다 — 주문이 `REFUND_PENDING`에 남아 구매자 돈이 묶인 상태이기 때문이다(AP-ORDER-008).
  - 판정한 관리자·대상·결과·근거·시각을 판정과 **같은 트랜잭션**에 남긴다. 남기지 못하면 판정도 적용하지 않는다 — 돈의 결말을 바꾼 사람을 나중에 찾을 수 없으면 안 되기 때문이다. 실패로 확정된 환불을 다시 여는 명령도 같다. 늦어서 적용되지 않은 판정은 남기지 않는다.
- **AP-REC-002** 서버 재시작은 REQUESTED와 UNKNOWN 결제의 대사를 새 승인 없이 이어받는다.
  - 시작 마커가 없는 `REQUESTED`는 승인 미호출이므로 마커를 만들고 승인을 한 번 호출할 수 있다. 마커가 있으면 이력 조회만 수행한다.
- **AP-REC-003** ACTIVE 에이전트는 만료시각 또는 공연 마지막 회차 시작시각 중 빠른 시각에 자동으로 EXPIRED가 되고, PAYMENT_PENDING 에이전트는 결제 결과를 확정한 뒤 종결한다.
  - 만료와 결제 선점이 충돌하면 `PAYMENT_PENDING`이 우선한다. 만료 스케줄러는 `PAYMENT_PENDING` 에이전트를 건드리지 않는다.

## 7. 알림 요구사항

- **AP-NOTIFY-001** 웹 알림과 발송 대기 항목을 결과 트랜잭션 안에서 저장하고, 발송은 커밋 뒤 아웃박스 릴레이가 메시지 브로커로 옮기고 소비자가 수행한다.
  - 롤백된 트랜잭션은 알림도 발송 대기 항목도 남기지 않는다.
  - 발송하는 동안 DB 트랜잭션을 열어 두지 않고, 제공자 응답을 기다리는 시간에 상한을 둔다. 대기 항목을 차례로 보내므로 한 곳이 응답하지 않으면 나머지가 모두 기다린다.
  - 발송하는 사이 새 내용으로 바뀐 대기 항목은 지우지 않고 다음 차례에 보낸다. 같은 채팅방의 새 메시지는 대기 항목을 새로 만들지 않고 내용만 바꾸기 때문이다.
  - 발송 수단은 웹 푸시와 SMS 둘이다. 웹 푸시가 기본이고 SMS는 회원이 켠 경우에만 쓴다.
  - 발송 대기 항목은 발송에 성공하면 삭제하고, 재시도 한도를 넘기면 포기 시각을 남긴다. 발송 결과 자체는 저장하지 않는다.
  - SMS에는 로그인한 구매자만 조회할 수 있는 자동구매 주문 상세 URL을 넣는다.
- **AP-NOTIFY-002** 보조 채널(웹 푸시·SMS) 발송 실패는 롤백을 유발하지 않고 payment·order 상태를 바꾸지 않는다.
  - 보조 채널은 거래 상태의 원본이 아니다. 회원은 웹 알림함에서 같은 내용을 확인한다.
  - SMS 발신번호는 문자 발송 서비스에 사전 등록·인증하고, 웹 푸시 VAPID 키와 SMS API 키는 서버에서만 관리한다.
- **AP-NOTIFY-003** 카드 결제 실패와 확인 대기 상태는 제공자 비밀값을 노출하지 않고 구매자에게 알린다.
  - 제공자 원문 payload, 카드번호 전체, CVC, 기관 인증정보, 내부 정기결제 식별자는 사용자 노출 응답과 알림 본문에 넣지 않는다.
  - 알림은 사용자가 취할 행동만 담는다. 실패는 재등록 안내, 확인 대기는 관리자 확인 중 안내다.
- **AP-NOTIFY-004** 승인에 성공한 모든 구매 경로는 그 매물의 판매자에게 판매 알림 한 건을 보낸다.
  - 자동구매·수동구매·제안가 결제를 구분하지 않는다. 판매자에게는 셋이 같은 사건이고 다음 행동도 티켓 전달 하나다. 자동구매는 구매자와 말을 섞는 일조차 없어 알림 말고는 판매를 알 수단이 없다.
  - 본문에 체결 금액을 담는다. 더치 매물의 체결가는 시각의 함수라 판매자도 그 값을 미리 알지 못한다. 금액은 `payment` 스냅샷을 그대로 쓰고 알림 시점에 다시 계산하지 않는다 — 다시 계산하면 이미 청구된 금액과 다른 값을 알릴 수 있다.
  - 본문의 금액은 천단위를 끊어 적는다(`200,000원`). 화면이 금액을 찍는 방식과 같다. 구분자는 문구의 일부이지 표시 설정이 아니므로 읽는 사람의 로캘에 기대지 않는다.
  - 저장·발송 경계는 AP-NOTIFY-001이, 본문 비밀값 금지는 AP-NOTIFY-003이 그대로 적용된다.
  - 주문이 만들어지지 않은 경로(명확한 거절, 미확정, 선점 경쟁 패배)에는 이 알림이 없다. 알릴 판매가 아직 성립하지 않았다.

## 8. 정산·환불 연계 요구사항

- **AP-ORDER-001** 카드 승인금은 구매확정 또는 자동확정 전까지 논리적 에스크로로 보유하며 판매자에게 정산하지 않는다.
  - `TICKET_SENT`는 판매자의 이행 표시일 뿐 구매확정이 아니다. 구매자는 결제 후 단순 변심으로 취소할 수 없고, 자동구매에도 같은 규칙을 적용한다.
- **AP-ORDER-002** 구매자 구매확정은 order CONFIRMED와 settlement REQUESTED를 한 트랜잭션으로 기록한다.
  - 정산액은 상품금액과 배송비 전액이며 플랫폼 수수료는 0원이다.
- **AP-ORDER-003** 자동확정은 공연 시작 24시간 후에 일어나며 분쟁이 접수되면 중단한다.
  - 거래방식과 판매자의 발송·전달 표시 시각은 자동확정 시각을 바꾸지 않는다. 자동확정 후에는 에스크로 분쟁·환불을 허용하지 않는다.
- **AP-ORDER-004** 정산 이체는 판매자의 1원 인증 완료 계좌로 총액을 보내며 DB 트랜잭션 밖에서 실행한다.
  - 받는 계좌는 **이체를 보내는 시점에 인증된 계좌**다. 정산이 만들어진 뒤 판매자가 계좌를 바꿨으면 새 계좌로 보내고(`ACC-BANK-004`), 보낸 계좌를 `settlement.linked_account_id`에 남긴다.
  - 이체 실패는 주문의 `CONFIRMED`를 되돌리지 않는다. 재시도는 AP-ORDER-008에 따라 새 `PREPARED` financial_operation으로만 수행한다. 누가 재시도를 촉발하는지는 실패 원인에 따라 갈린다. 원인이 상대 계좌 쪽이면 판매자의 계좌 수정이 재시도를 촉발한다. 원인이 플랫폼 쪽(`A1014` 잔액 부족, `A1016`·`A1017` 한도 초과)이면 정산·환불 복구 서비스가 `FAILED` 건을 스캔해 백오프로 자동 재시도한다.
- **AP-ORDER-005** 판매자는 티켓 전송 전 PAID에서만 취소할 수 있고, 취소는 refund REQUESTED와 order REFUND_PENDING을 만든다.
  - 배송비를 포함한 결제 전액을 원 결제의 카드로 취소 환불하고(AP-PAY-011) 판매자 신뢰도에 불이익을 준다.
- **AP-ORDER-006** 허위 연석 분쟁이 구매자 승소로 확정되면 1·2·3회 위반에 각각 판매 7일 정지·30일 정지·영구 정지를 적용하고 AVAILABLE 매물을 SUSPENDED_BY_POLICY로 바꾼다. 진행 중 주문과 이미 예약된 가격제안은 취소하지 않는다. 별도 벌금·보증금·지갑 차감·추가 금전 공제는 없으며 review_score도 직접 차감하지 않는다. 임시 정지 종료 후 판매자가 기존 매물을 직접 재활성화한다.
  - 관리자 판정에서 구매자가 승소하면 주문을 `REFUND_PENDING`으로 바꾸고 `refund(REQUESTED)`를 만드는 한 트랜잭션을 수행한 뒤 카드 취소를 호출한다(AP-PAY-011). 상품금액과 배송비를 전액 환불하고 판매자에게 정산하지 않는다.
  - 구매자는 자동확정 전에 고정 사유 하나, 필수 설명, 이미지 증빙(분쟁당 최대 3장, 장당 5MB)을 제출한다. 관리자는 `BUYER_WON` 또는 `SELLER_WON` 하나만 선택한다. `SELLER_WON`은 주문을 `CONFIRMED`로 바꾸고 판매자에게 전액 정산한다. 부분환불과 분쟁 상담은 만들지 않는다.
  - 판매 제한 중에도 구매, 기존 주문 이행, 채팅, 분쟁 대응은 가능하지만 신규 매물 등록과 기존 매물 활성화는 할 수 없다. `SUSPENDED_BY_POLICY` 매물은 에이전트 매칭에서 제외한다. 재활성화된 매물은 AP-MATCH-001에 따라 즉시 매칭한다.
  - 위반 횟수와 판매 제한 상태는 `seller_violation`과 `user.seller_status`·`sell_suspended_until`에 기록한다. 각 위반 기록은 근거 분쟁과 관리자 판정자를 참조해 감사 가능하게 남긴다. `sell_suspended_until`은 임시 정지에만 존재한다.
- **AP-ORDER-007** 카드 취소 성공은 원인에 따라 주문을 CANCELLED 또는 REFUNDED로 종결한다.
  - 판매자 취소 원인은 `CANCELLED`, 관리자 구매자 승소 원인은 `REFUNDED`다. 취소 성공 전에는 주문을 종결 상태로 표시하지 않는다.
  - 환불이 완료되면 같은 트랜잭션에서 원 `payment`를 `CANCELLED`로 기록해 결제가 상쇄되었음을 남긴다.
  - 카드 취소는 구매자의 계좌 연결 여부와 무관하게 즉시 실행한다 — 보류 개념이 없다(SSAFY 계좌 이체 시절과의 핵심 차이).
- **AP-ORDER-008** 정산(계좌 이체, SSAFY)과 환불(카드 취소, 토스페이먼츠)은 각자 다른 유실 복구 메커니즘을 쓴다.
  - **정산**은 외부 호출 한 번 전에 durable 시작 마커(`financial_operation`)를 커밋하고, 이후의 `UNKNOWN` 복구는 이력 조회만 사용한다. 조회로 원거래를 찾으면 `SUCCEEDED`, 찾지 못하면 `REVIEW_REQUIRED`다. **내역에 없다는 것은 보내지 않았다는 증거가 아니므로 `FAILED`로 적지 않는다** — 조회 기간 밖이거나 아직 내역에 오르지 않았을 수 있고, 실패로 굳으면 나간 돈을 한 번 더 보내게 된다. 이체를 보낸 직후 서버가 꺼져 결과를 적지 못한 건은 5분 뒤 `UNKNOWN`으로 옮겨 같은 조회를 탄다. 마커는 내부 요청 ID, 원 호출 기관거래고유번호, 요청 시작 시각을 담는다. 마커가 존재하면 그 작업에 대해 두 번째 이체를 발행하지 않는다. 명확히 `FAILED`로 확정된 이체는 재시도할 수 있으며, 상대 계좌측 원인은 상대방의 계좌 수정이, 플랫폼측 원인(`A1014`·`A1016`·`A1017`)은 정산 복구 서비스가 `FAILED`를 스캔해 백오프로 자동 재시도한다(최대 5회, 이후 `REVIEW_REQUIRED`).
  - **환불**은 `refund.provider_idempotency_key`로 재시도를 관리한다(AP-PAY-002와 같은 원리). `financial_operation` 마커를 쓰지 않는다 — 토스페이먼츠의 멱등 보장이 두 번째 취소를 막는다. 재시도로도 판별하지 못했거나 **제공자가 취소를 거절하면** `REVIEW_REQUIRED`로 전환하고 관리자가 확정한다. 거절을 `FAILED`로 닫으면 관리자 확정 대상에서 빠져 구매자 돈이 묶인다.

## 9. 비기능 요구사항

### 9.1 구현 제약

- 스택은 Spring Boot, JPA, MySQL, RabbitMQ(알림 발송), React다. 새 미들웨어는 [결정 0001](../decisions/0001-production-premise.md)의 "고르는 기준"으로 정한다. 회원이 돈을 충전해 두는 지갑은 두지 않는다.
- 자동구매는 SSAFY 금융망 정기결제 등록과 즉시 결제를 사용한다. 카드번호 전체와 CVC는 저장하지 않는다.
- 외부 금융망 호출은 DB 트랜잭션 밖에서 수행하고 요청마다 새 기관거래고유번호를 채번한다.
- 에이전트는 데이터 한 줄이며 스레드·스케줄러·큐를 에이전트마다 두지 않는다. 실행 주체는 서버 코드 한 군데다.
- 인덱스 대상 스칼라 조건은 타입 컬럼(`performance_id`, `session_id`, `max_unit_price`, `quantity`, `payment_method_id`, `seat_type`, `max_front_number`, `adjacent_only`, `min_seller_review_score`, `expires_at`, `status`, `created_at`, `version`)이고 `seat_grades`·`zones`·`delivery_methods`만 JSON 배열이다.
- 기본키는 `BIGINT` auto-increment이고 외부·멱등 식별자만 `VARCHAR`다.

### 9.2 API 규약

- 인증은 `Authorization: Bearer <access-token>`이다. `USER`는 본인 리소스만, `ADMIN`은 대사·분쟁 판정 엔드포인트에 접근한다.
- 페이지네이션은 커서 기반이며 기본 20, 최대 100이다.
- 변경 요청은 정수 `version`을 쓴다. 불일치는 HTTP 409 `VERSION_CONFLICT`이고 성공 시 `version`이 증가한다. 새 행은 version 0으로 시작한다.
- 결제수단·에이전트·주문·분쟁 변경은 `version`을 요구하고, settlement 또는 refund를 만드는 명령은 `version`과 `Idempotency-Key`를 함께 요구한다.
- 오류 상태는 400 형식 오류, 401 미인증, 403 권한 없음, 404 부재, 409 상태·version·멱등 충돌, 422 도메인 검증 실패, 429 제한 초과, 5xx 서버·제공자 실패다.
- 제공자 원문 payload, 카드번호 전체, CVC, 기관 인증정보, 내부 정기결제 식별자는 사용자 응답에 나타나지 않는다.

### 9.3 검증 요구사항

- **AP-TEST-001** MySQL 동시성 테스트로 매물당 주문 하나, 에이전트당 성공 주문 하나를 증명한다.
  - MySQL 잠금 동작은 H2로 대체하지 않고 Testcontainers MySQL로 검증한다. 기관거래고유번호 유일성과 결제 실패 후 다음 후보 매칭도 같은 계층에서 검증한다.
- **AP-TEST-002** 계약 테스트 더블이 성공·명확한 실패·타임아웃·응답 유실·지연 확정·잘못된 응답을 모두 재현한다.
  - 실제 SSAFY 금융망은 소수의 수동 샌드박스 시나리오로 요청·응답 필드와 임의 금액 즉시 결제 지원 여부를 확인한다.
- **AP-TEST-003** 재시작 복구와 환불 이체 보상을 검증한다.
  - 선점 직후와 카드 승인 직후 서버가 종료되는 상황을 만들고, 재시작 후 `REQUESTED`·`UNKNOWN` 복구가 새 승인을 발행하지 않음을 확인한다. 복구 불가 승인 건은 구매자 계좌 환불 이체 보상으로 끝나는지 확인한다.
- **AP-TEST-004** 발송 경로(릴레이·소비자)의 보조 채널(웹 푸시·SMS) 발송 실패가 거래 결과를 바꾸지 않음을 검증한다.
  - 웹 알림과 발송 대기 항목의 저장은 결과 트랜잭션 안에, 보조 채널 발송은 그 밖 릴레이·소비자에 있음을 확인한다.

## 10. 인수 조건

매니페스트의 모든 ID에 `AC-<ID>` 한 행이 대응한다. 각 행은 기대 DB 상태, 외부 호출 횟수, 알림 결과, 승인 결과를 함께 명시한다. "승인 결과"는 카드 승인 또는 해당 요구사항이 사용하는 외부 금융 동작의 결과를 뜻한다.

### 10.1 등록·수정·종료

| ID | Given | When | Then (DB 상태) | 외부 호출 수 | 알림 결과 | 승인 결과 |
|---|---|---|---|---|---|---|
| AC-AP-REG-001 | ACTIVE 결제수단을 가진 구매자 | 공연·장당 최대가격·매수·만료시각·카드를 지정해 등록 | agent 1건 ACTIVE, version 0, 필수값 누락 요청은 422이고 agent 미생성 | 0 | 알림 없음 | 카드 승인 호출 없음 |
| AC-AP-REG-002 | 한도가 소진된 ACTIVE 카드 | 에이전트 등록 | agent ACTIVE 생성, 한도 조회 기록 없음, payment 미생성 | 0 | 알림 없음 | 카드 승인 호출 없음, 한도 판단은 체결 시각으로 미룸 |
| AC-AP-REG-003 | 마지막 회차가 3시간 뒤 시작하는 공연 | 만료시각을 24시간 뒤로 지정해 등록 | 422 도메인 검증 실패, agent 미생성, 3시간 이내 값은 정상 생성 | 0 | 알림 없음 | 카드 승인 호출 없음 |
| AC-AP-REG-004 | created_at이 10분 전인 ACTIVE 에이전트와 더 늦게 등록된 다른 에이전트 | 최대가격을 수정하거나 만료시각을 연장 | agent created_at이 현재로, version이 1 증가, 매칭 우선순위는 늦게 등록된 에이전트가 앞섬 | 0 | 알림 없음 | 카드 승인 호출 없음 |
| AC-AP-REG-005 | PAYMENT_PENDING 에이전트와 EXPIRED 에이전트, 그리고 요청이 읽은 직후 선점·만료가 먼저 커밋된 ACTIVE 에이전트 | 수정·연장·취소를 각각 요청 | 모두 409 상태 충돌, 요청이 agent status와 version을 바꾸지 않음, payment 불변 | 0 | 알림 없음 | 카드 승인 호출 없음 |
| AC-AP-REG-006 | EXPIRED 에이전트를 가진 구매자 | 일시정지를 시도하고 만료 후 24시간 대기 | 일시정지 엔드포인트 부재로 404, EXPIRED 유지, 자동 연장·자동 재생성으로 만들어진 agent 0건 | 0 | 알림 없음 | 카드 승인 호출 없음 |
| AC-AP-REG-007 | PAYMENT_FAILED 에이전트와 ACTIVE 카드 | 같은 조건으로 재생성 요청 | 새 agent가 새 id·현재 created_at·version 0·ACTIVE로 생성, 원본은 PAYMENT_FAILED 유지, 카드가 REVOKED면 409 상태 충돌이고 미생성, 같은 원본에 재생성을 두 번째로 요청하면 409 AGENT_ALREADY_RECREATED이고 agent 행은 늘지 않는다 | 0 | 알림 없음 | 카드 승인 호출 없음 |
| AC-AP-REG-008 | 같은 카드를 참조하는 ACTIVE 에이전트 1건과 PAYMENT_PENDING 에이전트 1건 | 구매자가 결제수단 해지 요청 | payment_method REVOKED 즉시 커밋(빌링키 삭제 호출보다 먼저), ACTIVE agent PAYMENT_METHOD_INVALID, PAYMENT_PENDING agent는 결제 확정 후 종결 | 빌링키 삭제 1회. 실패해도 GETIT 쪽은 이미 REVOKED라 사용자 관점 해지는 성립 | 해지 웹 알림 저장 성공 후 릴레이가 브로커로 옮기고 소비자가 웹 푸시(기본) 또는 SMS(켠 경우)로 발송 | 해지 성공(제공자 쪽 삭제 실패는 감사 대상으로만 남음) |
| AC-AP-REG-009 | 한 공연에 `1층 A구역`·`2층 B구역` 매물이 AVAILABLE로 있고 `3층 C구역` 매물은 SOLD임. 매물이 하나도 없는 공연도 하나 있음 | 구매자가 두 공연의 후보를 조회하고, 매물 없는 공연에는 층을 `1~3`으로, 구역을 ` A구역 , , B구역 ,A구역`으로 적어 등록 | 앞 공연의 후보는 층 `[1, 2]`·구역 `[A구역, B구역]`뿐이고 SOLD 매물의 `3층`·`C구역`은 없음. 고른 뒤 그 매물이 팔려 후보에서 사라져도 agent의 `zones`·`min_floor`·`max_floor`는 그대로 남음. **매물 없는 공연에서도 층 범위는 그대로 입력·저장되고**(`min_floor = 1`·`max_floor = 3`) 구역만 직접 입력으로 열려 파싱 결과 `["A구역", "B구역"]`이 저장됨(앞뒤 공백 제거·빈 조각과 중복 버림, 가운데 공백과 대소문자는 그대로). 11개째 값이나 31자 값은 422 `ZONE_INVALID`, 스탠딩에 층 범위는 422 `FLOOR_REQUIRES_RESERVED_SEAT_TYPE` | 0 | 알림 없음 | 외부 호출 없음 |
| AC-AP-REG-010 | 공연 A에 ACTIVE 에이전트 1건을 가진 구매자, 같은 공연 A의 PAYMENT_FAILED 원본 1건, 에이전트가 없는 공연 B | 공연 A에 새로 등록, 원본을 재생성, 공연 B에 등록, 공연 A에 같은 회원이 등록 요청 두 건을 동시에 보냄 | 공연 A 등록과 재생성은 409 `AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE`이고 agent 행 불변(재생성 1회도 쓰지 않음). 공연 B는 ACTIVE로 생성. 기존 것이 PAYMENT_PENDING이어도 409, CANCELLED·EXPIRED면 공연 A에 다시 생성. 동시 두 건(에이전트 없는 상태에서 시작)은 정확히 1건 생성·나머지 409. 같은 `Idempotency-Key` 재전송은 원 응답 재생이고 행이 늘지 않음. 규칙 이전의 중복 에이전트는 상태 불변 | 0 | 알림 없음 | 카드 승인 호출 없음 |
| AC-AP-REG-011 | 구매자의 EXPIRED·DONE·PAYMENT_FAILED 에이전트 각 1건과 서로 다른 공연의 ACTIVE·PAYMENT_PENDING 각 1건, 다른 구매자의 EXPIRED 1건. PAYMENT_FAILED 원본은 이미 재생성됨 | EXPIRED를 한 건 숨기고 다시 한 번 숨김, ACTIVE와 PAYMENT_PENDING을 숨기려 함, 다른 구매자의 것을 숨기려 함, 한 번에 숨기기, 숨긴 원본을 재생성 | 한 건 숨김은 `agent.hidden_at`만 채우고 `status`·`version` 불변, 재요청도 성공하고 처음 시각 유지. ACTIVE·PAYMENT_PENDING은 409 `AGENT_NOT_HIDEABLE`이고 `hidden_at` NULL 유지. 타인 것은 403. 한 번에 숨기기는 본인 종결 에이전트만 숨기고 개수를 돌려주며 ACTIVE·PAYMENT_PENDING과 타인 것은 그대로. 목록 조회에는 숨긴 행이 없고 상세는 그대로 열림. 숨긴 원본의 재생성은 409 `AGENT_ALREADY_RECREATED`이고 agent 행 불변. 재생성본이 숨겨져도 원본 응답의 `recreated`는 참 | 0 | 알림 없음 | 카드 승인 호출 없음 |

### 10.2 매칭

| ID | Given | When | Then (DB 상태) | 외부 호출 수 | 알림 결과 | 승인 결과 |
|---|---|---|---|---|---|---|
| AC-AP-MATCH-001 | 조건이 맞는 ACTIVE 에이전트 1건 | 매물 등록, 예약 만료, 더치 하락, 에이전트 활성화 트리거를 각각 발생시키고 한 트리거의 이벤트 처리를 강제로 누락시킴 | 각 트리거에서 매칭 1회 실행, 누락된 이벤트는 더 오래된 미체결 매물이 몇 건이든 복구 스캔에서 동일 결과, order는 매물당 1건 | 체결 건마다 카드 승인 1회 | 체결 1건당 알림 1건 | 승인 성공 |
| AC-AP-MATCH-002 | 같은 매물에 맞는 에이전트 A(먼저 등록)와 B | 매물이 AVAILABLE로 등록됨 | A가 PAYMENT_PENDING→DONE, B는 ACTIVE 유지, order.agent_id = A | 카드 승인 1회 | A에게만 알림, B에게 알림 없음 | A의 승인 성공 |
| AC-AP-MATCH-003 | 조건에 맞는 오래된 매물 L1과 새 매물 L2, 그리고 L1에 맞는 더 오래된 다른 에이전트 X | 새 에이전트 Y가 ACTIVE가 됨 | L1을 먼저 검사하고 그 매물에서 우선순위 재적용으로 X가 체결, Y는 ACTIVE 유지, L2는 AVAILABLE | 카드 승인 1회 | X에게만 알림 | X의 승인 성공 |
| AC-AP-MATCH-004 | 매수 2·최대가격 90,000원 조건 에이전트 | 매수 3 매물과 최대가격 초과 매물이 각각 등록됨 | SQL 후보 0건, agent ACTIVE 유지, listing AVAILABLE 유지, payment 미생성. SQL 후보에는 들지만 상세 조건이 맞지 않는 후보가 앞에 수백 건 있어도 그 뒤의 맞는 후보는 체결 | 0 | 알림 없음 | 카드 승인 호출 없음 |
| AC-AP-MATCH-005 | RESERVED 2매 연석 조건 에이전트, 판매자 최소평점 4.0 조건 | 같은 회차·층·구역·열에 좌석번호 5와 7이고 seller_attested_adjacent = true인 매물, 그리고 attested = false 매물이 등록됨 | 번호가 비연속이어도 attested 매물이 체결되어 SOLD, attested = false 매물과 평점 미달 매물은 AVAILABLE 유지, 거래방식 교집합에서 PIN이 선택되면 배송비 0원 | 체결 건에 카드 승인 1회 | 체결 건만 알림 | 승인 성공 |
| AC-AP-MATCH-006 | 층 조건이 없고 좌석유형이 NULL인 에이전트, 층 범위 `1~1`을 건 다른 에이전트 | floor가 NULL인 매물이 등록됨 | 조건이 빈 에이전트는 통과해 체결, 층을 요구한 에이전트는 불일치로 ACTIVE 유지 | 카드 승인 1회 | 체결 에이전트만 알림 | 승인 성공 |
| AC-AP-MATCH-007 | 매수 2 조건 에이전트 | 매수 3 매물이 등록되고 부분 구매를 시도 | 후보 제외로 listing AVAILABLE, agent ACTIVE, 부분 구매는 기능 자체가 없으므로 404, order 0건 | 0 | 알림 없음 | 카드 승인 호출 없음 |
| AC-AP-MATCH-008 | 같은 매물을 노리는 구매자 두 명의 수동 구매와 매물 등록·수정 트리거 자동 매칭이 동시 도착 | 두 경로가 같은 매물 행 잠금을 경합 | 등록·수정 트랜잭션이 매물 행 잠금을 보유한 채 매칭을 실행하므로 그 경쟁에서는 자동 매칭이 승리하고, 그 외 일반 동시 경쟁은 먼저 매물 행 잠금을 잡은 경로만 체결, listing은 1회만 PAYMENT_PENDING, order 1건, 진 쪽은 바뀐 상태를 확인한 뒤 종료하고 수동 구매자는 409 충돌 응답 | 승리한 경로만 카드 승인 1회 | 체결자 1명만 알림 | 승인 성공 1건, 중복 승인 0건 |
| AC-AP-MATCH-009 | 시작가 100,000원·하락폭 10,000원·간격 10분인 더치 매물 | 두 번째 하락 직후 매칭이 체결되고 이후 가격이 더 하락 | payment.unit_price와 order.price가 체결 시각 계산값 80,000원으로 고정, 이후 하락에도 불변, 총액은 단가×매수+배송비 | 카드 승인 1회, 금액은 스냅샷 총액 | 체결 알림 1건 | 스냅샷 금액으로 승인 성공 |
| AC-AP-MATCH-010 | 구매자 B가 스스로 등록한 매물과, 그 매물 조건에 맞는 B 소유 에이전트 | 매물 트리거와 에이전트 트리거를 각각 발생시킴 | 두 방향 모두 후보에서 제외되어 listing AVAILABLE 유지, agent ACTIVE 유지, payment 0건, order 0건 | 0 | 알림 없음 | 카드 승인 호출 없음 |

### 10.3 카드 결제·복구

| ID | Given | When | Then (DB 상태) | 외부 호출 수 | 알림 결과 | 승인 결과 |
|---|---|---|---|---|---|---|
| AC-AP-PAY-001 | AVAILABLE 매물과 ACTIVE 에이전트가 상세 매칭까지 통과 | 선점 트랜잭션 커밋 | listing PAYMENT_PENDING, agent PAYMENT_PENDING, payment REQUESTED 1건, 단가·매수·거래방식·배송비·총액 스냅샷 저장 | 0 (선점 트랜잭션 안에서는 외부 호출 없음) | 알림 없음 | 승인 아직 호출되지 않음 |
| AC-AP-PAY-002 | 선점이 커밋된 payment REQUESTED | 승인 직전 provider_idempotency_key·provider_order_id 커밋 후 프로세스가 죽고 재시작 | payment는 REQUESTED 또는 UNKNOWN이고 provider_idempotency_key·provider_order_id가 남아있음. 같은 카드의 에이전트 결제 2건이 함께 미발행으로 남았으면 먼저 만든 것부터 차례로 승인 | 재시작 후 재시도는 같은 Idempotency-Key로만, 승인 1회 이하 | 확정 전 알림 없음 | 승인 재전송 0회(토스페이먼츠가 같은 키의 원 응답을 재생) |
| AC-AP-PAY-003 | 승인 성공 응답을 받은 payment | 결과 트랜잭션 커밋 | payment SUCCEEDED, order PAID, listing SOLD, agent DONE이 한 트랜잭션에 원자적으로 기록 | 카드 승인 1회 | 웹 알림 저장 성공 후 릴레이가 브로커로 옮기고 소비자가 웹 푸시(기본) 또는 SMS(켠 경우)로 발송 | 승인 성공 |
| AC-AP-PAY-004 | 한도 초과로 명확히 거절된 승인 | 결과 트랜잭션 커밋 후 다음 후보 매칭 | payment FAILED, listing AVAILABLE, agent PAYMENT_FAILED, 다음 후보 에이전트로 매칭 재실행, order 0건 | 실패 승인 1회, 다른 카드 재시도 0회 | 실패 알림 1건 | 승인 명확한 실패 |
| AC-AP-PAY-005 | 승인 호출이 타임아웃 또는 형식 오류 응답 | 결과 트랜잭션 커밋 | payment UNKNOWN, listing PAYMENT_PENDING 유지, agent PAYMENT_PENDING 유지, order 0건, 매물 재판매 차단 | 승인 1회 | 확정 전 알림 없음 | 승인 결과 미확정 |
| AC-AP-PAY-006 | 자동구매 경로 payment UNKNOWN 1건과 수동 경로 payment UNKNOWN 1건 | 대사 스케줄러가 동작 | 두 경로 모두 같은 provider_idempotency_key로 즉시 재시도하고(위젯 결제처럼 다시 보낼 수단이 없으면 건너뜀), 그래도 판별 안 되면 `GET /v1/payments/orders/{provider_order_id}` 조회로 판별. 성공 판별 시 AP-PAY-003 결과, 실패 판별 시 AP-PAY-004 결과 | 두 경로 모두 재시도 최대 1회 + 조회 최대 1회, 신규 승인 0회 | 확정 시점에 알림 1건 | 경로 구분 없이 같은 방식으로 확정 |
| AC-AP-PAY-007 | 재시도·조회로도 판별 불가한 UNKNOWN | 판별 실패 확인 즉시 상태 전이 | payment REVIEW_REQUIRED, listing PAYMENT_PENDING 유지, agent PAYMENT_PENDING 유지, order 0건 | 재시도 1회, 조회 1회, 승인 0회 | 확인 대기 알림 1건 | 재승인 없음 |
| AC-AP-PAY-008 | 승인 성공 후 결과 트랜잭션이 계속 실패 | 복구 작업이 확정을 재시도하고 끝내 실패 | 확정 재시도 성공 시 AP-PAY-003 결과, 최종 실패 시 refund REQUESTED(order_id NULL, payment 참조) 생성 후 카드 취소 성공 시 같은 트랜잭션에서 payment CANCELLED·listing AVAILABLE·agent PAYMENT_PENDING → PAYMENT_FAILED | 확정 재시도에 외부 호출 0회, 카드 취소 1회 | 보상 환불 알림 1건 | 승인은 성공 상태로 유지되고 카드 취소로 상쇄 |
| AC-AP-PAY-009 | 성공한 자동구매 주문 1건 | 같은 payload로 같은 Idempotency-Key 재요청, 다른 payload로 같은 키 재요청, 같은 매물·에이전트에 두 번째 주문 시도 | 같은 payload는 원 응답 재생, 다른 payload는 409 IDEMPOTENCY_KEY_REUSED, 매물·payment·non-null agent 유일 제약으로 두 번째 order 실패, order 총 1건 | 재요청에 외부 호출 0회 | 재요청으로 추가 알림 없음 | 추가 승인 0회 |
| AC-AP-PAY-010 | 같은 매물에 대한 자동구매, 등록 카드를 지목한 수동구매, 위젯 키로 내는 수동·가격제안 결제 | 각각 결제 실행. 등록 카드 경로에 결제수단을 하나도 안 보내거나 두 필드를 다 보내는 요청, 없는·남의·해지된 결제수단을 지목한 요청도 함께 시도 | 자동구매와 등록 카드 경로는 빌링 승인, 위젯 경로는 결제 승인(confirm)으로 각각 provider_payment_key를 얻어 payment 기록. payment.payment_method_id는 등록 카드 경로에서만 non-null이고 위젯·포인트 전액은 NULL이며 자동구매 판별은 agent_id로만 한다. 세 경로 모두 order PAID로 합류. 둘 다\|둘 다 아님은 422 PAYMENT_SOURCE_INVALID, 결제수단은 없으면 404·남의 것이면 403·쓸 수 없으면 409이고 이 셋이 매물 오류와 422보다 먼저 판정되며 payment 행도 매물 선점도 생기지 않는다 | 경로별 승인 1회, 오류 요청은 0회 | 경로별 알림 1건 | 세 경로 모두 승인 성공 |
| AC-AP-PAY-011 | SUCCEEDED 상태이고 provider_payment_key가 있는 payment | 판매자 취소·분쟁 구매자 승소·승인 보상 세 원인 각각으로 환불 실행 | 세 경우 모두 같은 카드 취소 API 하나로 refund SUCCEEDED, payment CANCELLED 기록. 구매자 계좌 연결 여부와 무관하게 즉시 실행 | 카드 취소 1회, 계좌 이체 0회 | 환불 완료 알림 1건 | 원 결제를 대상으로 한 취소 성공 |
| AC-AP-REC-001 | payment REVIEW_REQUIRED 1건 | 관리자가 이력 근거로 성공 또는 실패로 판정 | 성공 판정은 payment SUCCEEDED·order PAID·listing SOLD·agent DONE, 실패 판정은 payment FAILED·listing AVAILABLE·agent PAYMENT_FAILED, 관리자 전용 상태 신설 없음. 정산·환불·페널티도 확인 대기 목록에서 오래된 순으로 조회되고 목록이 준 `version`으로 판정됨. 적용된 판정과 환불 재시도마다 `admin_reconciliation_audit` 1행이 같은 트랜잭션에 남고, 남기지 못하면 판정도 롤백됨 | 조회 호출만, 승인 0회 | 판정 결과 알림 1건 | 재승인 없이 확정 |
| AC-AP-REC-002 | 마커 없는 REQUESTED 1건과 마커 있는 UNKNOWN 1건 | 서버 재시작 후 복구 실행 | 마커 없는 건은 마커 생성 후 승인 1회 진행, 마커 있는 건은 이력 조회로만 확정, 중복 payment 0건 | 마커 없는 건 승인 1회, 마커 있는 건 승인 0회 | 확정된 건만 알림 | 이중 승인 0회 |
| AC-AP-REC-003 | 만료시각이 지난 ACTIVE 에이전트와 만료시각이 지난 PAYMENT_PENDING 에이전트 | 만료 스케줄러 동작 | ACTIVE는 EXPIRED, PAYMENT_PENDING은 상태 유지 후 결제 확정 시점에 DONE 또는 PAYMENT_FAILED로 종결 | 만료 처리에 외부 호출 0회 | 만료 알림은 EXPIRED 건만 | 진행 중 승인은 그대로 확정 |

### 10.4 알림

| ID | Given | When | Then (DB 상태) | 외부 호출 수 | 알림 결과 | 승인 결과 |
|---|---|---|---|---|---|---|
| AC-AP-NOTIFY-001 | 승인 성공 | 결과 트랜잭션 커밋과 릴레이·소비자 발송 | notification 행과 발송 대기 항목이 결과 트랜잭션 안에 저장되고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 수행, 롤백된 트랜잭션은 notification·대기 항목 0건, 릴레이가 읽은 뒤 바뀐 대기 항목은 지우지 않고 새 내용으로 발송 | 카드 승인 1회, 릴레이·소비자 발송은 트랜잭션과 분리 | 웹 알림 저장 성공 후 릴레이가 브로커로 옮기고 소비자가 웹 푸시(기본) 또는 SMS(켠 경우)로 발송 | 승인 성공 |
| AC-AP-NOTIFY-002 | 커밋 완료된 성공 주문 | 보조 채널(웹 푸시·SMS) 제공자가 오류를 반환 | payment SUCCEEDED·order PAID·listing SOLD·agent DONE 유지, 롤백 없음, notification 행 유지 | 보조 채널 발송 1회 실패, 재승인 0회 | 웹 알림함에서 동일 내용 확인 가능 | 승인 결과 불변 |
| AC-AP-NOTIFY-003 | payment FAILED 1건과 payment REVIEW_REQUIRED 1건 | 각 상태 알림 발송 | notification 본문에 제공자 원문·카드번호·CVC·기관 인증정보·정기결제 식별자가 없고 상태와 다음 행동만 포함 | 상태별 SMS 1회 | 실패는 재등록 안내, 확인 대기는 관리자 확인 중 안내 | 승인 결과는 알림으로 바뀌지 않음 |
| AC-AP-NOTIFY-004 | 같은 판매자의 일반 매물 1건과 더치 매물 1건, 그리고 거절로 끝나는 결제 1건 | 앞의 둘은 각각 자동구매·수동구매로 체결하고 셋째는 명확한 거절 | 체결 두 건에 판매자 앞 notification이 각 1건이고 ref_id가 그 order.id, 거절 건에는 판매자 알림 0건, 구매자 알림 건수는 종전과 같음 | 체결 건당 카드 승인 1회 | 판매자 알림 본문에 결제 스냅샷 금액과 티켓 전달 안내가 있고, 금액은 천단위를 끊어 적으며, 더치 건의 금액은 체결 시각의 하락가 | 승인 성공 |

### 10.5 정산·환불 연계

| ID | Given | When | Then (DB 상태) | 외부 호출 수 | 알림 결과 | 승인 결과 |
|---|---|---|---|---|---|---|
| AC-AP-ORDER-001 | order PAID인 자동구매 주문 | 판매자가 TICKET_SENT로 표시하고 구매확정 전까지 대기 | order TICKET_SENT, settlement 0건, 판매자 계좌 입금 없음, 구매자 단순 변심 취소는 기능 자체가 없으므로 404 | 정산 이체 0회 | 발송 알림 1건 | 카드 승인금은 에스크로 보유 |
| AC-AP-ORDER-002 | order TICKET_SENT(구매자 구매확정의 허용 상태는 ESCROW-STATE-002) | 구매자가 구매확정 | 한 트랜잭션에서 order CONFIRMED와 settlement REQUESTED 생성, 정산액은 상품금액과 배송비 전액, 수수료 0원 | 트랜잭션 안 외부 호출 0회 | 구매확정 알림 1건 | 승인금이 정산 대상으로 확정 |
| AC-AP-ORDER-003 | 공연 시작 후 24시간이 지난 order PAID, order TICKET_SENT, DISPUTED 주문 | 자동확정 스케줄러 동작 | PAID와 TICKET_SENT는 모두 CONFIRMED와 settlement REQUESTED, DISPUTED는 상태 유지와 settlement 0건, 발송 표시 시각은 자동확정 시각에 영향 없음 | 트랜잭션 안 외부 호출 0회 | 자동확정 알림 1건 | 승인금이 정산 대상으로 확정 |
| AC-AP-ORDER-004 | settlement REQUESTED와 인증 완료된 판매자 계좌. 정산 생성 뒤 판매자가 계좌를 바꾼 건 포함 | 커밋 후 정산 이체 실행, 이후 실패 케이스 재시도 | 이체는 실행 시점에 인증된 계좌로 나가고 linked_account_id가 그 계좌를 가리킴. 성공 시 settlement SUCCEEDED, 실패 시 settlement FAILED이고 order CONFIRMED 유지, 계좌 수정 후 같은 정산 건을 새 PREPARED financial_operation과 새 기관거래고유번호로 재시도 가능 | 최초 계좌 이체 1회, 재시도 시 새 작업으로 1회, 모두 DB 트랜잭션 밖 | 정산 결과 알림 1건 | 총액 이체 성공 또는 실패 |
| AC-AP-ORDER-005 | order PAID이고 티켓 미전송 | 판매자가 취소 | 한 트랜잭션에서 order REFUND_PENDING과 refund REQUESTED 생성, TICKET_SENT 이후 취소 요청은 409, 환불액은 배송비 포함 결제 전액 | 트랜잭션 안 외부 호출 0회, 이후 카드 취소 1회 | 취소 알림 1건 | 카드 취소로 처리(계좌 이체 아님) |
| AC-AP-ORDER-006 | 허위 연석 사유 분쟁이 OPEN이고 판매자 위반 이력 1회 | 관리자가 BUYER_WON으로 판정 | order REFUND_PENDING과 refund REQUESTED 생성, seller_violation sequence_no 2와 seller_status TEMPORARILY_SUSPENDED·sell_suspended_until 30일 기록, AVAILABLE 매물 SUSPENDED_BY_POLICY, 진행 중 주문과 예약된 가격제안 유지, review_score 직접 차감 없음 | 트랜잭션 안 외부 호출 0회 | 판정 알림을 구매자와 판매자에게 각 1건 | 판매자 정산 0회, 카드 취소 예정 |
| AC-AP-ORDER-007 | 판매자 취소 원인 refund와 구매자 승소 원인 refund | 각 카드 취소가 성공 | 판매자 취소 건은 order CANCELLED, 구매자 승소 건은 order REFUNDED, 두 건 모두 refund SUCCEEDED와 원 payment CANCELLED를 같은 트랜잭션에 기록. 구매자 계좌 연결 여부와 무관하게 즉시 실행(보류 없음) | 건당 카드 취소 1회 | 환불 완료 알림 1건 | 계좌 이체 0회 |
| AC-AP-ORDER-008 | settlement 이체 응답이 유실된 UNKNOWN 건, 이체 직후 서버가 꺼져 REQUESTED에 시작 시각만 남은 건, 명확히 FAILED로 확정된 건, 그리고 refund 취소 응답이 유실된 UNKNOWN 건과 취소가 거절된 건 | settlement는 재시작 후 복구 실행·FAILED 건은 계좌 수정 후 재시도, refund는 같은 provider_idempotency_key로 재시도 | settlement UNKNOWN 건은 시작 마커로 두 번째 이체를 발행하지 않고 거래 내역에서 provider_request_id 요약으로 대사해 원거래를 찾으면 SUCCEEDED, 찾지 못하면 REVIEW_REQUIRED, 시작 시각만 남은 건은 5분 뒤 UNKNOWN이 되어 같은 대사를 탐, FAILED 건은 원 작업을 재전송하지 않고 새 PREPARED financial_operation과 새 기관거래고유번호로만 재시도. refund UNKNOWN 건은 같은 Idempotency-Key 재시도로 원 응답을 재생받아 확정, 취소가 거절된 건은 REVIEW_REQUIRED이고 주문은 REFUND_PENDING 유지, financial_operation을 거치지 않음 | settlement UNKNOWN 건은 이체 1회 후 거래 내역 조회만, FAILED 재시도는 새 작업으로 이체 1회. refund UNKNOWN 건은 재시도 1회, 거절된 건은 재시도 0회 | 확정 시점에 알림 1건 | 같은 작업의 이체·취소 중복 0회 |

### 10.6 검증

| ID | Given | When | Then (DB 상태) | 외부 호출 수 | 알림 결과 | 승인 결과 |
|---|---|---|---|---|---|---|
| AC-AP-TEST-001 | Testcontainers MySQL, 같은 매물을 노리는 동시 매칭 스레드 여러 개와 서로 다른 두 매물이 같은 에이전트를 동시에 선택하는 시나리오 | 동시성 테스트 실행 | 매물당 order 1건, 에이전트당 성공 order 1건, 두 번째 선점은 조건부 갱신 0행으로 건너뜀, 기관거래고유번호 유일 | 체결된 건 수와 같은 승인 호출 수, 초과 0회 | 체결 건만 알림 | 이중 승인 0회 |
| AC-AP-TEST-002 | 가짜 금융망 계약 더블 | 성공·명확한 실패·타임아웃·응답 유실·지연 확정·잘못된 응답 시나리오를 각각 실행 | 각 시나리오가 AP-PAY-003부터 AP-PAY-007까지의 기대 상태와 정확히 일치 | 시나리오별 승인 1회, 이력 조회는 규정 횟수 | 시나리오별 기대 알림 | 시나리오별 기대 승인 결과 |
| AC-AP-TEST-003 | 선점 직후와 승인 직후 종료되는 서버 | 재시작 복구와 복구 불가 승인 건 처리 | REQUESTED와 UNKNOWN이 새 승인 없이 확정, 복구 불가 건은 refund REQUESTED(order_id NULL)에서 SUCCEEDED와 payment CANCELLED로 종결 | 재시작 후 승인 0회, 보상 이체 1회 | 확정과 보상 환불 알림 | 이중 승인 0회 |
| AC-AP-TEST-004 | 커밋된 성공 주문과 실패하도록 설정한 보조 채널(웹 푸시·SMS) 더블 | 릴레이·소비자가 트랜잭션 밖에서 보조 채널 발송 시도 | payment·order·listing·agent 상태가 모두 불변, notification 행 유지, 롤백 0회 | 보조 채널 1회 실패 | 웹 알림으로 동일 내용 확인 | 승인 결과 불변 |

## 11. 추적성 매트릭스

Task 1–5 산출물의 교차 정합 결과다. 각 `AP-*` 요구사항은 아래 표에 `TRACE-AP-*` 행 하나로 정확히 한 번 등장한다. 첫 열의 `TRACE-` 접두사는 §1.3 매니페스트 행·§10 인수 조건 행과 기계적으로 구분하기 위한 것이다.

정본 관계는 다음과 같다. 규범 문장은 이 문서, 엔터티·컬럼·제약·전이표는 `docs/erd/getit-erd.md`, 메서드·경로·필드명·오류코드는 `docs/api/trade-api.md`, 상호작용과 트랜잭션 경계는 `docs/sequences/automatic-purchase-sequences.md`가 정본이다.

### 11.1 요구사항 → ERD · API · 시퀀스 · 인수 조건

`API 또는 내부 트리거` 열의 숫자는 API 명세 §6.1의 엔드포인트 번호이고, `내부:` 뒤의 이름은 §6.2의 내부 트리거다. **외부 금융 호출을 포함하는 요구사항의 행은 도메인 엔터티와 `financial_operation`을 함께 적고, `PREPARED`/`STARTED`/복구를 보이는 시퀀스를 가리킨다.**

| Requirement | ERD entity/constraint | API or internal trigger | Sequence | Acceptance test |
|---|---|---|---|---|
| TRACE-AP-REG-001 | `agent`(필수 5종 컬럼 `payment_method_id`·`performance_id`·`max_unit_price`·`quantity`·`expires_at`, `status`, `version`), `payment_method.status`+`billing_key`, §4.5 등록 검증 불변식, §5.2 `(신규) → ACTIVE` | 7 `POST /api/automatic-purchases`, 13 recreate, 2 `GET /api/payment-methods` | SEQ-01 | §10.1 AC-AP-REG-001 |
| TRACE-AP-REG-002 | `agent` 생성 트랜잭션에 한도 조회 컬럼·`financial_operation` 없음(§5.2 전이 불변식에 한도 항목 부재) | 7, 13. 제공자 호출 0회 | SEQ-01 | §10.1 AC-AP-REG-002 |
| TRACE-AP-REG-003 | `agent.expires_at`, `performance_session.starts_at`, §4.5 `expires_at <= min(now + 24h, 마지막 회차 시작시각)` | 7, 10 PATCH, 11 extend, 13 recreate / 내부: 에이전트 만료 | SEQ-01 | §10.1 AC-AP-REG-003 |
| TRACE-AP-REG-004 | `agent.created_at`(우선순위 축)·`version`, `ix_agent_candidate`, §5.2 `ACTIVE → ACTIVE` | 10 PATCH, 11 extend | SEQ-01, SEQ-05 | §10.1 AC-AP-REG-004 |
| TRACE-AP-REG-005 | `agent.status`의 종결·`PAYMENT_PENDING` 행에서 나가는 사용자 전이 부재(§5.2), `payment_method.revocation_requested_at` | 10, 11, 12 DELETE, 8, 9(조회만), 4 결제수단 해지의 지연 | SEQ-11, SEQ-12 | §10.1 AC-AP-REG-005 |
| TRACE-AP-REG-006 | 일시정지 상태가 `agent.status` 집합에 없음(요구사항 §3), 재생성은 새 행(§5.2 마지막 문단) | 11, 12, 13. 자동 연장·자동 재생성 내부 트리거 없음 | SEQ-05, SEQ-11 | §10.1 AC-AP-REG-006 |
| TRACE-AP-REG-007 | 새 `agent` 행(새 `id`·`created_at`·`version = 0`), 원본 종결 상태 불변, `payment_method` 선택 가능 불변식 | 13 recreate | SEQ-05 | §10.1 AC-AP-REG-007 |
| TRACE-AP-REG-008 | `payment_method`(`status`, `billing_key`, `provider_idempotency_key`, `revocation_requested_at`) + `financial_operation`(`LINKED_ACCOUNT` 소유의 `ACCOUNT_AUTH_OPEN`·`ACCOUNT_AUTH_CHECK`·`HISTORY_LOOKUP`만 — 결제수단은 더 이상 이 테이블을 쓰지 않는다), `ix_agent_payment_method`, `ix_payment_method_revocation`, §5.2·§5.7 | 1 등록, 2 목록 조회, 3 카드 교체, 4 해지, 5 계좌 연결, 6 1원 인증 / 내부: 지연 해지 마무리 | SEQ-01(빌링키 발급과 Idempotency-Key 재시도), SEQ-12(해지, GETIT REVOKED 선커밋), SEQ-14(계좌 인증 마커, SSAFY 그대로) | §10.1 AC-AP-REG-008 |
| TRACE-AP-REG-009 | `listing.floor`·`listing.zone`(`status = AVAILABLE`·`deleted_at IS NULL` 집계), `agent.min_floor`·`agent.max_floor`(집계에 매이지 않음)·`agent.zones` | `GET /api/performances/{performanceId}/seat-options` | — | §10.1 AC-AP-REG-009 |
| TRACE-AP-REG-010 | `agent.user_id`·`performance_id`·`status`(`ACTIVE`·`PAYMENT_PENDING`), `ix_agent_user (user_id, status)`, `user` 행 배타 잠금(등록·재생성 트랜잭션 첫 문장), ERD §4.5 | 7 `POST /api/automatic-purchases`, 13 recreate, 8 `GET /api/automatic-purchases`(화면의 사전 안내) | SEQ-01 | §10.1 AC-AP-REG-010 |
| TRACE-AP-REG-011 | `agent.hidden_at`(V78, 목록에서만 거름), `agent.status`의 종결 상태(전이 없음·`version` 불변), `ux_agent_source`(숨김과 무관) | 8 `GET /api/automatic-purchases`, 9 상세(`recreated`·`allowedActions`), 28 hide, 29 hide-ended | — | §10.1 AC-AP-REG-011 |
| TRACE-AP-MATCH-001 | `ix_agent_candidate`, `ix_listing_match`, `ix_listing_reservation`, `ix_dutch_started`, §5.1 `AVAILABLE → PAYMENT_PENDING` | 7, 10, 11, 13, 15 / 내부: 더치 틱, AVAILABLE 복구 스캔, 예약 만료 처리 | SEQ-01, SEQ-02, SEQ-03 | §10.2 AC-AP-MATCH-001 |
| TRACE-AP-MATCH-002 | `ix_agent_candidate (status, performance_id, session_id, quantity, max_unit_price, created_at, id)` | 내부: 매물 등록·수정 트리거 매칭 | SEQ-02, SEQ-05 | §10.2 AC-AP-MATCH-002 |
| TRACE-AP-MATCH-003 | `ix_listing_match`로 공연별 매물을 읽어 `listing.created_at, listing.id`로 정렬 + `ix_agent_candidate` 재적용 | 7, 10, 11, 13 / 내부: 복구 스캔 | SEQ-01, SEQ-03 | §10.2 AC-AP-MATCH-003 |
| TRACE-AP-MATCH-004 | `ix_listing_match (session_id, status, quantity)`, `ix_agent_candidate`, `agent`의 타입 컬럼 | 내부: 모든 매칭 트리거의 SQL 후보 선별 | SEQ-01, SEQ-02 | §10.2 AC-AP-MATCH-004 |
| TRACE-AP-MATCH-005 | `listing.seat_type`·`seat_grade`·`floor`·`zone`·`row_no`·`seat_numbers`·`seller_attested_adjacent`·`delivery`, `agent`의 대응 조건, `user.review_score`, §4.5 연석 불변식 | 7, 23 분쟁 제기, 24 분쟁 판정 / 내부: 상세 매칭 | SEQ-02, SEQ-15 | §10.2 AC-AP-MATCH-005 |
| TRACE-AP-MATCH-006 | `agent`의 JSON 배열 `NOT NULL DEFAULT '[]'`과 nullable 스칼라 조건, `listing`의 nullable 판매자 값 | 7, 10 / 내부: 상세 매칭 | SEQ-02 | §10.2 AC-AP-MATCH-006 |
| TRACE-AP-MATCH-007 | `agent.quantity` = `listing.quantity` 정확 일치(§3.6), `ix_listing_match`의 `quantity` 축 | 7, 14(`quantity` 파라미터 부재) / 내부: 상세 매칭 | SEQ-02 | §10.2 AC-AP-MATCH-007 |
| TRACE-AP-MATCH-008 | `listing` 행 잠금 대상 `status`, `agent.status` 조건부 갱신, `ux_order_listing`, `ux_payment_agent`, §5.1·§5.2 | 14, 15 / 내부: 매물 등록·수정 트리거 매칭 | SEQ-09, SEQ-10, SEQ-11 | §10.2 AC-AP-MATCH-008 |
| TRACE-AP-MATCH-009 | `listing_dutch`(`start_price`, `floor_price`, `step_amount`, `step_interval_sec`, `started_at`), `payment.unit_price`·`total_amount`, `` `order`.price `` | 내부: 더치 틱, 체결 시각 단가 계산 | SEQ-03 | §10.2 AC-AP-MATCH-009 |
| TRACE-AP-MATCH-010 | `listing.seller_id`, `agent.user_id` | 내부: 상세 매칭 | SEQ-01, SEQ-02 | §10.2 AC-AP-MATCH-010 |
| TRACE-AP-PAY-001 | `payment`(`status = REQUESTED`, `unit_price`·`quantity`·`shipping_fee`·`total_amount` 스냅샷), `listing.status`·`agent.status`의 `PAYMENT_PENDING`, §5.3 `(신규) → REQUESTED` | 14, 15 / 내부: 매칭 선점 트랜잭션 | SEQ-01, SEQ-02, SEQ-04 | §10.3 AC-AP-PAY-001 |
| TRACE-AP-PAY-002 | `payment.provider_idempotency_key`·`provider_order_id`, `ux_payment_provider_idem`, `ux_payment_provider_order`, `ix_payment_method_open` | 3(직렬화 불변식 보호) / 내부: 승인 전 마커 커밋 | SEQ-04(마커 커밋 → 승인 1회, 재시도는 같은 Idempotency-Key) | §10.3 AC-AP-PAY-002 |
| TRACE-AP-PAY-003 | `payment.status = SUCCEEDED`·`provider_payment_key`, `` `order` ``(`ux_order_payment`·`ux_order_listing`·`ux_order_agent`), `listing SOLD`, `agent DONE` | 14, 16, 19 / 내부: 결과 트랜잭션 | SEQ-04, SEQ-06, SEQ-07 | §10.3 AC-AP-PAY-003 |
| TRACE-AP-PAY-004 | `payment.status = FAILED`, `listing AVAILABLE`, `agent PAYMENT_FAILED`, §5.1·§5.2·§5.3 | 13(실패 후 재등록), 14, 19 / 내부: 결과 트랜잭션과 다음 후보 매칭 | SEQ-05, SEQ-07 | §10.3 AC-AP-PAY-004 |
| TRACE-AP-PAY-005 | `payment.status = UNKNOWN`·`unknown_since`, `listing`·`agent`의 `PAYMENT_PENDING` 유지, `ix_payment_recovery` | 9, 14, 15, 17 / 내부: 결과 트랜잭션 | SEQ-06 | §10.3 AC-AP-PAY-005 |
| TRACE-AP-PAY-006 | `payment.provider_idempotency_key`(재시도)·`provider_order_id`(조회 키), `ix_payment_recovery` | 내부: Idempotency-Key 재시도 → 결제 조회(`GET /v1/payments/orders/{provider_order_id}`). 경로 구분 없이 동일 | SEQ-06 | §10.3 AC-AP-PAY-006 |
| TRACE-AP-PAY-007 | `payment.status = REVIEW_REQUIRED`(listing·agent는 `PAYMENT_PENDING` 유지), §5.3 | 9, 17, 18 목록, 19 대사 / 내부: 재시도·조회 판별 실패 | SEQ-07(재승인 0회와 관리자 해소) | §10.3 AC-AP-PAY-007 |
| TRACE-AP-PAY-008 | `refund`(`order_id` NULL, `payment_id` non-null, `cause = APPROVAL_COMPENSATION`, `provider_idempotency_key`), `ux_refund_payment`, §4.5 보상 환불 불변식 | 5, 6, 26 대사 / 내부: 승인 후 확정 실패 복구 | SEQ-08(확정 재시도 → 카드 취소 → 판별 실패 시 조회 전용 복구) | §10.3 AC-AP-PAY-008 |
| TRACE-AP-PAY-009 | `ux_payment_provider_idem`, `ux_payment_provider_order`, `ux_payment_agent`, `ux_order_payment`, `ux_order_listing`, `ux_order_agent`, `ux_idempotency_scope`, `idempotency_record` 전체 | 7, 13, 14, 15 / 내부: 멱등 레코드 정리 | SEQ-09, SEQ-10 | §10.3 AC-AP-PAY-009 |
| TRACE-AP-PAY-010 | `payment.agent_id`(자동구매 여부의 유일한 구조적 판별자), `payment.payment_method_id`(등록 카드로 청구한 경우에만 non-null — 사람이 사는 경로도 채우므로 자동구매 판별에는 쓰지 않는다), `provider_payment_key`(경로 무관 공통), 공통 `` `order` `` 합류 | 14, 15 / 내부: 자동구매 승인 | SEQ-04(빌링 승인), SEQ-09(결제 승인 confirm) | §10.3 AC-AP-PAY-010 |
| TRACE-AP-PAY-011 | `refund.provider_idempotency_key`·`provider_cancel_key`, `payment.provider_payment_key` 경유 | 22, 24, 26 / 내부: 승인 보상 복구 | SEQ-15(카드 취소, financial_operation 미사용) | §10.3 AC-AP-PAY-011 |
| TRACE-AP-REC-001 | `payment`·`settlement`·`refund`의 `REVIEW_REQUIRED → SUCCEEDED\|FAILED` 전이(관리자 전용 상태 없음) + `financial_operation` `REVIEW_REQUIRED → SUCCEEDED\|FAILED`와 근거 `HISTORY_LOOKUP` 자식 + `admin_reconciliation_audit` | 18, 19, 25, 26, 31, 32, 33, 34 | SEQ-07(결제), SEQ-14(정산), SEQ-15(환불) | §10.3 AC-AP-REC-001 |
| TRACE-AP-REC-002 | `payment.provider_idempotency_key`·`unknown_since`, `ix_payment_recovery`(재시작 후 재개는 `Idempotency-Key` 재사용으로 이뤄지며 `financial_operation`을 거치지 않는다) + 정산 경로는 여전히 `financial_operation.request_started_at`(non-null이면 mutation 재전송 금지)과 `HISTORY_LOOKUP` 자식 | 내부: 서버 재시작 복구 | SEQ-03, SEQ-08, SEQ-14(정산 마커 이후 조회 전용 복구) | §10.3 AC-AP-REC-002 |
| TRACE-AP-REC-003 | `agent.status`·`expires_at`, `ix_agent_expiry (status, expires_at)`, §5.2 `ACTIVE → EXPIRED`(`PAYMENT_PENDING` 제외) | 내부: 에이전트 만료 | SEQ-11 | §10.3 AC-AP-REC-003 |
| TRACE-AP-NOTIFY-001 | `notification`(결과 트랜잭션 안 INSERT) + `notification_delivery`(결과 트랜잭션 안 INSERT), `ix_notification_user`, `ix_notification_delivery_due` | 1, 4, 6, 20, 21, 22, 23, 24 / 내부: 발송은 커밋 뒤 릴레이가 브로커로 옮기고 소비자가 수행 | SEQ-04, SEQ-13 | §10.4 AC-AP-NOTIFY-001 |
| TRACE-AP-NOTIFY-002 | `notification_delivery` 행은 발송 결과 자체를 저장하지 않음(§3.14) — 성공하면 삭제, 재시도 한도 초과 시 `abandoned_at`만 기록, `payment`·`` `order` ``의 상태 불변 | 내부: 소비자 발송(트랜잭션 밖), 실패해도 재승인 없음 | SEQ-13 | §10.4 AC-AP-NOTIFY-002 |
| TRACE-AP-NOTIFY-003 | `notification.body`·`notification_delivery.title`·`notification_delivery.body`의 비밀값 금지(§3.14), API 노출 열의 `비노출` 표시(`billing_key`, `provider_idempotency_key`, `provider_order_id`, `provider_payment_key`, `provider_cancel_key`) | 1, 8, 9, 16, 17, 19 / 내부: 발송은 커밋 뒤 릴레이가 브로커로 옮기고 소비자가 수행 | SEQ-05, SEQ-07, SEQ-13 | §10.4 AC-AP-NOTIFY-003 |
| TRACE-AP-NOTIFY-004 | `notification`(`user_id` = `listing.seller_id`, `ref_id` = `` `order`.id ``, 결과 트랜잭션 안 INSERT), `payment.unit_price`·`total_amount` 스냅샷, `listing_dutch`(체결가가 시각의 함수인 근거), `ix_notification_user` | 14, 15, 19 / 내부: 매물 등록·수정 트리거 매칭, 더치 틱 | SEQ-04, SEQ-06, SEQ-13 | §10.4 AC-AP-NOTIFY-004 |
| TRACE-AP-ORDER-001 | `` `order`.status `` `PAID`·`TICKET_SENT`에서 `settlement` 행이 존재하지 않음(§5.4·§5.5), `ux_settlement_order` | 14, 15, 16, 20, 21, 22(구매자 변심 취소 경로 부재) | SEQ-04, SEQ-14 | §10.5 AC-AP-ORDER-001 |
| TRACE-AP-ORDER-002 | `` `order`.status = CONFIRMED ``와 `settlement (신규) → REQUESTED`의 원자성, `settlement.amount = order.total_amount`, `ux_settlement_order` | 21 confirm / 내부: 자동 구매확정 | SEQ-14 | §10.5 AC-AP-ORDER-002 |
| TRACE-AP-ORDER-003 | `performance_session.starts_at + 24h`(파생), `ix_order_autoconfirm (status, created_at)`, `DISPUTED` 제외 규칙(§5.4) | 16, 20, 23 / 내부: 자동 구매확정 | SEQ-14 | §10.5 AC-AP-ORDER-003 |
| TRACE-AP-ORDER-004 | `settlement`(`linked_account_id` NOT NULL, `amount`, `provider_request_id`, `institution_tx_id`, `provider_request_started_at`), `linked_account.verified_at`, `ix_settlement_recovery`, `ux_settlement_provider_request`, `ux_settlement_institution` + `financial_operation`(`SETTLEMENT`/`ACCOUNT_TRANSFER`, `HISTORY_LOOKUP` 자식). 계좌 보유는 `LIST-REG-007`이 등록 시점에 이미 강제한다 | 5, 6, 21, 25 / 내부: 정산 이체 실행·복구 | SEQ-14(마커 `PREPARED → STARTED` → 이체 1회 → 조회 전용 복구) | §10.5 AC-AP-ORDER-004 |
| TRACE-AP-ORDER-005 | `` `order` `` `PAID → REFUND_PENDING`(§5.4), `refund (신규) → REQUESTED`(`cause = SELLER_CANCEL`), `ux_refund_payment` | 22 cancel | SEQ-15 | §10.5 AC-AP-ORDER-005 |
| TRACE-AP-ORDER-006 | `dispute`(`resolution`, `resolved_by`), `seller_violation`(`sequence_no`, `ux_seller_violation_dispute`, `ux_seller_violation_sequence`), `user.seller_status`·`sell_suspended_until`, `ix_user_suspension`, `listing SUSPENDED_BY_POLICY`, §5.9 | 23 분쟁 제기, 24 판정 / 내부: 판매 정지 만료 | SEQ-15 | §10.5 AC-AP-ORDER-006 |
| TRACE-AP-ORDER-007 | `refund.cause`로 갈리는 `` `order` `` `REFUND_PENDING → CANCELLED\|REFUNDED`, `payment SUCCEEDED → CANCELLED`, `refund.provider_idempotency_key`·`provider_cancel_key`, `ux_refund_order`, `ux_refund_payment`(`financial_operation` 미사용 — §5.6) | 17, 22, 24, 26 / 내부: 카드 취소 실행·복구 | SEQ-15(취소 1회 → 판별 실패 시 조회 전용 복구), SEQ-08(보상 환불) | §10.5 AC-AP-ORDER-007 |
| TRACE-AP-ORDER-008 | **정산**: `settlement`의 마커 3종과 유니크 제약, §3.12 마커 갱신 규칙 + `financial_operation`(`ACCOUNT_TRANSFER` 원 작업, `HISTORY_LOOKUP` 자식, `FAILED` 재시도용 새 `PREPARED` 작업), `ix_settlement_recovery`, `ix_fin_op_status`. **환불**: `refund.provider_idempotency_key`, `ix_refund_recovery`(financial_operation 미사용) | 21, 22, 24, 25, 26 / 내부: 정산 복구·실패 이체 재시도, 환불 Idempotency-Key 재시도 | SEQ-14(정산 `PREPARED`/`STARTED`/복구), SEQ-15(환불 카드 취소·재시도) | §10.5 AC-AP-ORDER-008 |
| TRACE-AP-TEST-001 | 검증 대상 제약: `ux_order_listing`, `ux_payment_agent`, `ux_order_agent`, `ux_payment_provider_idem`, `ux_payment_provider_order`와 `listing` 행 잠금·조건부 `agent` 갱신의 동시성 효과 | 내부: 매칭 선점 경로 전체(Testcontainers MySQL) | SEQ-09, SEQ-10 | §10.6 AC-AP-TEST-001 |
| TRACE-AP-TEST-002 | 검증 대상 컬럼: `payment.status`·`unknown_since` + `financial_operation.status`의 여섯 시나리오별 최종값(정산 경로) | 내부: 계약 테스트 더블(제공자 대체) | SEQ-04, SEQ-05, SEQ-06, SEQ-07 | §10.6 AC-AP-TEST-002 |
| TRACE-AP-TEST-003 | 검증 대상 컬럼: `payment.provider_idempotency_key`, `refund`(`order_id` NULL, `cause = APPROVAL_COMPENSATION`) + 정산 경로는 여전히 `financial_operation.request_started_at`과 `parent_operation_id` 자식 체인 | 내부: 서버 재시작 복구, 승인 후 확정 실패 복구 | SEQ-08, SEQ-14 | §10.6 AC-AP-TEST-003 |
| TRACE-AP-TEST-004 | 검증 대상: `notification` 행의 커밋 경계와 `payment`·`` `order` ``·`listing`·`agent` 상태 불변 | 내부: 릴레이·소비자가 트랜잭션 밖에서 보조 채널(웹 푸시·SMS) 발송 시도, 더블로 실패 유도 | SEQ-13 | §10.6 AC-AP-TEST-004 |

### 11.2 소유자 한정 상태 어휘 매트릭스

자동구매가 쓰는 상태 어휘 전체다. 이 목록은 §3의 고정 집합과 동일하며, 소유자를 붙이지 않은 상태 이름은 이 설계에 존재하지 않는다.

```text
payment_method={ACTIVE,REVOKED}
listing={AVAILABLE,RESERVED,PAYMENT_PENDING,SUSPENDED_BY_POLICY,SOLD}
agent={ACTIVE,PAYMENT_PENDING,DONE,PAYMENT_FAILED,PAYMENT_METHOD_INVALID,CANCELLED,EXPIRED}
payment={REQUESTED,UNKNOWN,SUCCEEDED,FAILED,REVIEW_REQUIRED,CANCELLED}
order={PAID,TICKET_SENT,CONFIRMED,REFUND_PENDING,CANCELLED,DISPUTED,REFUNDED}
settlement={REQUESTED,UNKNOWN,SUCCEEDED,FAILED,REVIEW_REQUIRED}
refund={REQUESTED,UNKNOWN,SUCCEEDED,FAILED,REVIEW_REQUIRED}
financial_operation={PREPARED,STARTED,UNKNOWN,SUCCEEDED,FAILED,REVIEW_REQUIRED}
seller_status={ACTIVE,TEMPORARILY_SUSPENDED,PERMANENTLY_SUSPENDED}
```

아래 표는 위 46개 소유자·상태 쌍을 ERD 전이표, API 노출 매핑, 시퀀스에 각각 대조한 결과다. **내부 전용 상태는 API 매핑이 있어야 하지만 사용자 응답 예시에 원값으로 등장할 필요는 없다.**

| 소유자 | 상태 | ERD 전이표 | API 노출(§1.13) | 시퀀스 | 확인 메모 |
|---|---|---|---|---|---|
| `payment_method` | `ACTIVE` | §5.7 `(신규) → ACTIVE`, `ACTIVE → ACTIVE` | `ACTIVE` / `revocation: NONE\|DEFERRED` | SEQ-01, SEQ-12 | 선택 가능 조건은 `ACTIVE AND billing_key IS NOT NULL AND revocation_requested_at IS NULL`(노출 표현으로는 `revocation = NONE`) |
| `payment_method` | `REVOKED` | §5.7 `ACTIVE → REVOKED`(해지·등록 실패) | `REVOKED` / `revocation: COMPLETED` | SEQ-12 | 나가는 전이 없음. 재등록은 새 행 |
| `listing` | `AVAILABLE` | §5.1 신규·`RESERVED`·`PAYMENT_PENDING`·`SUSPENDED_BY_POLICY`에서 진입 | `AVAILABLE` | SEQ-02, SEQ-03, SEQ-05 | 매칭 후보의 유일한 진입 상태 |
| `listing` | `RESERVED` | §5.1 `AVAILABLE → RESERVED`(가격제안 수락) | `RESERVED` | — | 자동구매는 이 상태를 소비만 한다(공유 경계). 예약 진입·만료를 그리는 다이어그램은 없다 |
| `listing` | `PAYMENT_PENDING` | §5.1 `AVAILABLE\|RESERVED → PAYMENT_PENDING` | `PAYMENT_PENDING`, 허용 행동 없음 | SEQ-02, SEQ-04, SEQ-06, SEQ-07, SEQ-09 | `payment`가 `UNKNOWN`·`REVIEW_REQUIRED`인 동안 머문다(전이의 부재) |
| `listing` | `SUSPENDED_BY_POLICY` | §5.1 `AVAILABLE → SUSPENDED_BY_POLICY`(제재) | `SUSPENDED_BY_POLICY` | SEQ-15 | 판매자 수동 재활성화만 나가는 전이 |
| `listing` | `SOLD` | §5.1 `PAYMENT_PENDING → SOLD` | `SOLD`, 허용 행동 없음 | SEQ-04, SEQ-06, SEQ-07, SEQ-09 | 종결 |
| `agent` | `ACTIVE` | §5.2 `(신규) → ACTIVE`, `ACTIVE → ACTIVE` | `ACTIVE`, 행동 `PATCH`·`EXTEND`·`CANCEL` | SEQ-01, SEQ-02 | 등록 응답의 미체결 값 |
| `agent` | `PAYMENT_PENDING` | §5.2 `ACTIVE → PAYMENT_PENDING`(조건부 1행) | `PAYMENT_PENDING`, 행동 없음(409 `AGENT_NOT_MUTABLE`) | SEQ-04, SEQ-09, SEQ-10, SEQ-11 | 등록 응답이 이 값을 실을 수 있는 경우는 제공자 대사 대기뿐. 나가는 전이는 `DONE`과 `PAYMENT_FAILED` 둘뿐이며, 보상 환불 경로도 `PAYMENT_FAILED`로 종결하므로 갇히는 경우가 없다 |
| `agent` | `DONE` | §5.2 `PAYMENT_PENDING → DONE` | `DONE` + `orderId` | SEQ-04, SEQ-06, SEQ-07 | 종결 |
| `agent` | `PAYMENT_FAILED` | §5.2 `PAYMENT_PENDING → PAYMENT_FAILED`(결제 결과 서비스·관리자 대사, 그리고 보상 환불 복구 서비스) | `PAYMENT_FAILED` + `payment.state = FAILED\|OFFSET_BY_REFUND`, 행동 `RECREATE` | SEQ-05, SEQ-07, SEQ-08 | `payment` 소유의 `FAILED`와 다른 토큰이다. 보상 환불로 종결한 건은 `payment CANCELLED`와 짝을 이룬다 |
| `agent` | `PAYMENT_METHOD_INVALID` | §5.2 `ACTIVE → PAYMENT_METHOD_INVALID`(해지 요청 수락 시점) | `PAYMENT_METHOD_INVALID`, 행동 `RECREATE`(다른 카드) | SEQ-12 | 제공자 해지 확정 이전에 전이한다 |
| `agent` | `CANCELLED` | §5.2 `ACTIVE → CANCELLED`(구매자) | `CANCELLED`, 행동 `RECREATE` | — | 사용자 취소를 그리는 다이어그램은 없다(SEQ-11은 `EXPIRED`만 그린다). `payment`·`` `order` `` 소유의 `CANCELLED`와 다른 토큰이다 |
| `agent` | `EXPIRED` | §5.2 `ACTIVE → EXPIRED`(만료 스케줄러) | `EXPIRED`, 행동 `RECREATE` | SEQ-11 | `PAYMENT_PENDING`은 만료시키지 않는다 |
| `payment` | `REQUESTED` | §5.3 `(신규) → REQUESTED` | 내부 상태. 노출은 `AWAITING_RESULT` | SEQ-01, SEQ-02, SEQ-04 | `settlement`·`refund` 소유의 `REQUESTED`와 다른 토큰이다 |
| `payment` | `UNKNOWN` | §5.3 `REQUESTED → UNKNOWN` | 내부 상태. 노출은 `AWAITING_RESULT` | SEQ-06 | 자동구매만 폴링. 수동·제안은 같은 트랜잭션에서 `REVIEW_REQUIRED` |
| `payment` | `SUCCEEDED` | §5.3 `REQUESTED\|UNKNOWN\|REVIEW_REQUIRED → SUCCEEDED` | `PAID` | SEQ-04, SEQ-06, SEQ-07 | 노출 이름이 내부 이름과 다르다 |
| `payment` | `FAILED` | §5.3 `REQUESTED\|UNKNOWN\|REVIEW_REQUIRED → FAILED` | `FAILED` | SEQ-05, SEQ-07 | **owner-qualified**. `agent.PAYMENT_FAILED`와 혼동 금지 |
| `payment` | `REVIEW_REQUIRED` | §5.3 `UNKNOWN → REVIEW_REQUIRED` | `UNDER_REVIEW` | SEQ-07 | `listing`·`agent`는 `PAYMENT_PENDING` 유지 |
| `payment` | `CANCELLED` | §5.3 `SUCCEEDED → CANCELLED`(환불 상쇄) | `OFFSET_BY_REFUND` | SEQ-08, SEQ-15 | 카드 거래 취소가 아니다 |
| `order` | `PAID` | §5.4 `(신규) → PAID` | `PAID` | SEQ-04, SEQ-06, SEQ-07, SEQ-09 | 에스크로 시작 |
| `order` | `TICKET_SENT` | §5.4 `PAID → TICKET_SENT` | `TICKET_SENT` | SEQ-14(자동확정 대상에 포함) | 이행 표시일 뿐 구매확정이 아니다 |
| `order` | `CONFIRMED` | §5.4 `PAID\|TICKET_SENT\|DISPUTED → CONFIRMED` | `CONFIRMED` + `settlement.state` | SEQ-14 | `settlement REQUESTED`와 원자적 |
| `order` | `REFUND_PENDING` | §5.4 `PAID → REFUND_PENDING`, `DISPUTED → REFUND_PENDING` | `REFUND_PENDING` + `refund.state` | SEQ-15 | `refund REQUESTED`와 원자적 |
| `order` | `CANCELLED` | §5.4 `REFUND_PENDING → CANCELLED`(`cause = SELLER_CANCEL`) | `CANCELLED` + `refund.state` | SEQ-15 | **owner-qualified**. `agent.CANCELLED`·`payment.CANCELLED`와 다른 토큰 |
| `order` | `DISPUTED` | §5.4 `PAID\|TICKET_SENT → DISPUTED` | `DISPUTED` + `dispute` 요약 | SEQ-15 | 자동확정과 정산을 중단 |
| `order` | `REFUNDED` | §5.4 `REFUND_PENDING → REFUNDED`(`cause = DISPUTE_BUYER_WON`) | `REFUNDED` + `refund.state` | SEQ-15 | 종결 |
| `settlement` | `REQUESTED` | §5.5 `(신규) → REQUESTED`, `FAILED → REQUESTED`(새 작업) | `REQUESTED` | SEQ-14 | 생성 시점에 판매자 계좌가 이미 확정돼 있다(`LIST-REG-007`이 등록 시점에 검사). 계좌가 없어 보류되는 경우가 없다 |
| `settlement` | `UNKNOWN` | §5.5 `REQUESTED → UNKNOWN` | 내부 상태. 노출은 `AWAITING_RESULT` | SEQ-14 | 두 번째 이체 0회 |
| `settlement` | `SUCCEEDED` | §5.5 `REQUESTED\|UNKNOWN\|REVIEW_REQUIRED → SUCCEEDED` | `SUCCEEDED` + `completedAt` | SEQ-14 | 종결 |
| `settlement` | `FAILED` | §5.5 `REQUESTED\|UNKNOWN\|REVIEW_REQUIRED → FAILED` | `FAILED` | SEQ-14 | **owner-qualified**. 재시도는 새 `PREPARED` 작업 |
| `settlement` | `REVIEW_REQUIRED` | §5.5 `UNKNOWN → REVIEW_REQUIRED`, `FAILED → REVIEW_REQUIRED`(자동 재시도 5회 한도 도달) | `UNDER_REVIEW` + `operationRef`(ADMIN) | SEQ-14 | 엔드포인트 25가 해소 |
| `refund` | `REQUESTED` | §5.6 `(신규) → REQUESTED`, `FAILED → REQUESTED`(재시도) | `REQUESTED` | SEQ-08, SEQ-15 | 카드 결제 취소라 계좌와 무관하게 즉시 이체 단계(카드 취소 호출)로 진입한다(`AP-PAY-011`) |
| `refund` | `UNKNOWN` | §5.6 `REQUESTED → UNKNOWN` | 내부 상태. 노출은 `AWAITING_RESULT` | SEQ-08, SEQ-15 | 두 번째 이체 0회 |
| `refund` | `SUCCEEDED` | §5.6 `REQUESTED\|UNKNOWN\|REVIEW_REQUIRED → SUCCEEDED` | `SUCCEEDED` + `completedAt` | SEQ-08, SEQ-15 | `payment CANCELLED`와 같은 트랜잭션 |
| `refund` | `FAILED` | §5.6 `REQUESTED\|UNKNOWN\|REVIEW_REQUIRED → FAILED` | `FAILED` | SEQ-15 | **owner-qualified**. 주문은 `REFUND_PENDING`에 머문다 |
| `refund` | `REVIEW_REQUIRED` | §5.6 `UNKNOWN → REVIEW_REQUIRED`, `FAILED → REVIEW_REQUIRED`(자동 재시도 5회 한도 도달) | `UNDER_REVIEW` + `operationRef`(ADMIN) | SEQ-15 | 엔드포인트 26이 해소 |
| `financial_operation` | `PREPARED` | §5.8 `(신규) → PREPARED` | 비노출 | SEQ-01, SEQ-04, SEQ-08, SEQ-12, SEQ-14, SEQ-15 | 원 mutation을 발행할 수 있는 유일한 상태 |
| `financial_operation` | `STARTED` | §5.8 `PREPARED → STARTED` | 비노출 | SEQ-04, SEQ-12, SEQ-14, SEQ-15 | 이후에는 자식 작업 생성만 가능 |
| `financial_operation` | `UNKNOWN` | §5.8 `STARTED → UNKNOWN` | 비노출 | SEQ-01, SEQ-06, SEQ-12, SEQ-14 | 조회 전용 복구만 |
| `financial_operation` | `SUCCEEDED` | §5.8 `STARTED\|UNKNOWN\|REVIEW_REQUIRED → SUCCEEDED` | `SUCCEEDED`(ADMIN) | SEQ-04, SEQ-12 | — |
| `financial_operation` | `FAILED` | §5.8 `STARTED\|UNKNOWN\|REVIEW_REQUIRED → FAILED` | `FAILED`(ADMIN) | SEQ-05, SEQ-14 | **owner-qualified**. 원 실패 작업은 재전송 0회 |
| `financial_operation` | `REVIEW_REQUIRED` | §5.8 `UNKNOWN → REVIEW_REQUIRED` | `UNDER_REVIEW`(ADMIN) + `operationRef` | SEQ-07 | 관리자만 해소 |
| `seller_status` | `ACTIVE` | §5.9 `TEMPORARILY_SUSPENDED → ACTIVE`(정지 만료) | `ACTIVE` | SEQ-15 | 매물은 자동 재활성화하지 않는다 |
| `seller_status` | `TEMPORARILY_SUSPENDED` | §5.9 `ACTIVE\|TEMPORARILY_SUSPENDED → TEMPORARILY_SUSPENDED` | `TEMPORARILY_SUSPENDED` + `sellSuspendedUntil`(본인) | SEQ-15 | `sell_suspended_until`은 이 상태에서만 non-null |
| `seller_status` | `PERMANENTLY_SUSPENDED` | §5.9 `ACTIVE\|TEMPORARILY_SUSPENDED → PERMANENTLY_SUSPENDED` | `PERMANENTLY_SUSPENDED` | SEQ-15 | 나가는 전이 없음 |

**동음이의 토큰 확인.** 소유자 없이 쓰면 충돌하는 이름은 다음 넷이며, 위 표에서 모두 소유자 한정 토큰으로 확인했다.

- `FAILED`: `payment`·`settlement`·`refund`·`financial_operation` 네 소유자가 각자 갖는다. `agent.PAYMENT_FAILED`는 **다른 토큰**이며 `agent`에는 `FAILED`가 없다.
- `CANCELLED`: `agent`(구매자 취소), `payment`(환불 상쇄), `` `order` ``(판매자 취소 종결) 세 소유자가 각자 갖는다. 셋은 서로 다른 사건이다.
- `ACTIVE`: `payment_method`, `agent`, `user.seller_status` 세 소유자가 각자 갖는다.
- `UNKNOWN`·`REVIEW_REQUIRED`·`SUCCEEDED`·`REQUESTED`: `payment`·`settlement`·`refund`·`financial_operation`이 같은 이름을 쓰지만 각자의 행에서 독립적으로 전이한다. 카드 승인 불명확이 `REVIEW_REQUIRED`로 만드는 것은 `payment` 하나뿐이다(§3.1).

**노출 이름이 내부 이름과 다른 경우**는 넷이다. `payment.REQUESTED`·`UNKNOWN`과 `settlement`·`refund`의 `UNKNOWN`은 `AWAITING_RESULT`, 모든 소유자의 `REVIEW_REQUIRED`는 `UNDER_REVIEW`, `payment.SUCCEEDED`는 `PAID`, `payment.CANCELLED`는 `OFFSET_BY_REFUND`로 보인다. 내부 대사 단계를 사용자 화면 상태로 만들지 않기 위한 규칙이며 새 상태를 만드는 것이 아니다.
