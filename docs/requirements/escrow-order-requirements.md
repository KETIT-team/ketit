# 에스크로 주문 기능 요구사항 정의서

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` §3 거래·정산 모델, §11 에스크로 상태머신·분쟁, §13.5 제안가 결제, §14 수수료·정산 정책
> 참조(정본 아님): `docs/requirements/automatic-purchase-requirements.md`(AP-*), `docs/api/trade-api.md` §4.3, `docs/integrations/ssafy-card-payment-contract.md`
> 작성일: 2026-08-27 · 접두사: `ESCROW`

## 1. 목적과 범위

주문(`order`)의 생명주기 전체와, 수동구매·가격제안가 결제라는 두 개의 사람 주도 주문 생성 경로를 정의한다. 구체적으로는 매물 상세에서의 즉시 구매와 수락된 가격제안의 결제가 어떻게 주문이 되는지, 생성된 주문이 `PAID`에서 종결 상태까지 어떤 전이를 지나는지, 자동확정과 분쟁이 그 전이를 어떻게 바꾸는지, 그리고 에스크로 금액이 어떻게 계산되고 어떤 사건이 정산·환불을 촉발하는지를 다룬다.

GETIT의 거래 모델은 에스크로다. `카드 승인 → 판매자 발송·전달 → 구매자 인수 → 구매확정 → 판매자 계좌 정산` 순서이며, 카드 승인금은 구매확정 또는 자동확정 전까지 논리적 에스크로로 보유한다.

**티켓 인수는 사람이 한다(PIN·직거래·택배).** 플랫폼의 자동화 경계는 "조건 충족 → 카드 승인 → 주문 생성 → 알림"까지이고, 실물·PIN의 전달과 수령 확인, 그리고 구매확정은 사람이 한다. GETIT은 티켓이 실제로 인수되었는지를 기계적으로 판정할 수단이 없으므로 주문 상태는 사람의 표시(`TICKET_SENT`, 구매확정)와 시간(자동확정)으로만 움직인다. `TICKET_SENT`를 자동확정의 기준이나 정산의 조건으로 삼지 않는 이유도 이것이다 — 판매자의 일방적 표시이므로 인수의 증거가 되지 못한다.

### 1.1 범위 밖 (원본 문서가 만들지 않기로 한 것 + 다른 문서가 정본인 것)

- **부분환불**과 **분쟁 상담** 기능은 만들지 않는다(설계 §11.3 명시). 관리자는 전액 환불 또는 전액 정산 둘 중 하나만 선택한다.
- **자동확정된 주문의 에스크로 분쟁·환불**은 허용하지 않는다(설계 §11.3 명시). 자동확정은 정의상 공연 시작 +24시간에 일어나므로 그 시각 이후에는 어떤 주문에도 분쟁을 접수할 수 없고, 별도 신고 창구를 두더라도 종결된 주문 상태와 이미 실행된 정산은 되돌리지 않는다. 다만 구매자가 그보다 **먼저 직접 구매확정한 주문**은 공연 시작 +24시간이 지나기 전까지 분쟁을 접수할 수 있다(`ESCROW-STATE-006`). 이 예외는 분쟁 가능 기한을 늘리지 않는다 — 자동확정이든 이른 구매확정이든 기한은 공연 시작 +24시간으로 같다.
- **플랫폼 밖 구제(경찰 신고, 민사 소송, 예매처 직접 문의)**는 GETIT이 다루지 않는다. 환불 요청 심사 결과와 무관하게 이용자가 언제든 별도로 진행할 수 있으며, GETIT은 그 절차를 대행하지도 중개하지도 않고 심사 결과가 그 절차를 막거나 대체하지도 않는다. GETIT의 심사 범위는 **제출된 증빙으로 판별 가능한 환불 요청**까지이며, 그 범위를 넘는 사기 피해 구제는 수사·사법 기관의 몫이다.
- **플랫폼 수수료 계산·컬럼·화면**, **부분 구매**, **GETIT 자체 잔액·충전·출금**은 만들지 않는다.
- 환불은 원 결제의 `paymentKey`를 대상으로 한 토스페이먼츠 카드 결제 취소다(`AP-PAY-011`, 2026-09-01 개정). SSAFY 카드결제 시절엔 원 카드 거래 취소가 3중 제약(카드 원문·CVC 필수, 취소 식별자 부재, 청구서 발행 후 불가)으로 막혀 계좌 이체로 재설계했었지만, 카드결제 제공자가 토스페이먼츠로 바뀌면서 그 제약이 사라져 카드 취소로 되돌아갔다. 판매자에게 나가는 정산은 이 변경과 무관하게 여전히 플랫폼 정산 계좌 → 판매자의 1원 인증 완료 계좌 이체다.
- **정산·환불의 외부 이체 실행, durable 시작 마커, `UNKNOWN` 복구, `REVIEW_REQUIRED` 에스컬레이션**은 AP-ORDER-004·007·008이 정본이다. 이 문서는 그 외부 호출을 촉발하는 사건과 주문 측 결과만 정의한다.
- **카드 승인 자체(요청·응답 분류·재시도 금지·대사)**는 AP-PAY-001~010, AP-REC-001~003이 정본이다. 특히 승인 응답의 세 갈래 분류표는 `docs/api/trade-api.md` §4.3이 정본이다.
- **구매확정·자동확정·판매자 취소가 만드는 트랜잭션의 모양**(무엇을 한 트랜잭션에 기록하고 무엇을 커밋 밖으로 내보내는지, 자동확정 시한과 분쟁 시 중단)은 AP-ORDER-002·003·005가 정본이다. 이 문서는 그 전이를 누가 어떤 상태에서 촉발할 수 있는지와 주문 측 결과만 정의한다.
- **매물 행 잠금 경쟁의 승패 규칙**은 AP-MATCH-008이 정본이다.
- **알림 저장과 발송 경계**(결과 트랜잭션 안 저장, 커밋 뒤 릴레이·소비자 발송)는 AP-NOTIFY-001~003이 정본이다. 이 문서는 알림을 발생시키는 주문 사건만 지목한다.
- **허위 연석 판정 결과의 제재 적용(위반 횟수·정지 기간·매물 `SUSPENDED_BY_POLICY` 전환)**은 AP-ORDER-006이 정본이고, **제재 상태에서의 행동 제약과 사용자 화면 표시**는 `docs/requirements/account-requirements.md`(ACC)가 정본이다. 이 문서는 환불 요청(분쟁)의 접수·증빙·심사 절차 자체만 정의한다.
- **가격제안의 생성·수락·10분 예약·만료**는 `docs/requirements/offer-chat-requirements.md`(OFFER)가 정본이다. 이 문서는 수락된 제안이 결제되어 주문이 되는 지점만 정의한다.
- **매물 상태 전이의 매물 측 규칙**은 `docs/requirements/listing-requirements.md`(LIST)가 정본이다.

### 1.2 오류코드 관례 (여섯 요구사항 문서 공통, 이 절이 유일한 규범 진술)

공유 계약의 HTTP 코드 규율(404 = 없는 리소스·없는 기능, 409 = 상태·버전·멱등 충돌, 422 = 값 검증 실패)을 요청 필드 단위까지 내린 관례를 여기서 한 번만 정한다. `ACC`·`LIST`·`SRCH`·`OFFER`·`PERF` 문서는 이 절을 참조하며 다시 정의하지 않는다.

- **(a) 엔드포인트 스키마에 없는 필드가 요청에 실렸다 → 400 형식 오류.** 서버가 해석할 자리가 없는 값이므로 값 검증 이전 단계에서 끊는다. 조용히 무시하지 않는 이유는 무시하면 요청자가 그 값이 반영됐다고 믿기 때문이다.
- **(b) 스키마에 있는 필드에 허용되지 않는 값이 실렸다 → 422 값 검증 실패.**
- **(c) 자기 소유가 아닌 리소스에 대한 행위 → 403 권한 없음.** 존재를 숨기는 404로 바꾸지 않는다. GETIT의 주문과 매물은 이미 거래 양측 모두에게 보이므로 숨겨서 얻는 것이 없고, 숨기면 정상 사용자가 자기 요청이 왜 실패했는지 알 수 없다.
- **(d) 엔드포인트 자체가 존재하지 않는 기능에 대한 호출 → 404.**

상태·버전·멱등 충돌은 종전대로 409다.

## 2. 액터

- 구매자
- 판매자
- 관리자
- API
- 자동확정 스케줄러
- 정산·환불 복구 서비스 (AP-ORDER-008이 정본)
- SSAFY 교육용 금융망
- 웹 알림 저장소

## 3. 요구사항 매니페스트

| ID | Normative rule |
|---|---|
| ESCROW-BUY-001 | Manual purchase pays an AVAILABLE listing with ordinary card payment and forbids the seller buying their own listing. |
| ESCROW-BUY-002 | Offer-price payment is available only to the accepting offer's buyer inside the reservation window and charges the accepted unit price. |
| ESCROW-BUY-003 | Both human purchase paths take the listing row lock first and terminate with a state conflict when they lose it. |
| ESCROW-BUY-004 | An approved manual or offer purchase joins the common payment and order flow with a null agent reference. |
| ESCROW-BUY-005 | An ambiguous manual or offer approval creates no order and keeps the listing held until administrator reconciliation. |
| ESCROW-BUY-006 | A manual or offer payment stalled before the approval call is released so the listing and the card do not stay locked. |
| ESCROW-STATE-001 | The seller marks PAID as TICKET_SENT, the buyer's receipt record in ESCROW-STATE-010 being the only other path, and the mark is fulfilment evidence rather than purchase confirmation. |
| ESCROW-STATE-002 | Only that order's buyer may confirm, and only from TICKET_SENT, with the resulting transaction shape canonical in AP-ORDER-002 and an early confirmation shortening no protection. |
| ESCROW-STATE-003 | The automatic confirmation scheduler applies AP-ORDER-003 to due orders, and its order-side effect is identical to a buyer confirmation. |
| ESCROW-STATE-004 | A buyer cannot cancel a paid order for a change of mind on any purchase path. |
| ESCROW-STATE-005 | Only the seller may cancel and only from PAID, TICKET_SENT onward being a state conflict, with the resulting transaction shape canonical in AP-ORDER-005. |
| ESCROW-STATE-006 | A buyer dispute moves PAID, TICKET_SENT, or a CONFIRMED order whose settlement transfer has not executed to DISPUTED before performance start plus 24 hours, and halts automatic confirmation and settlement. |
| ESCROW-STATE-007 | An approved refund request (BUYER_WON) sends the order to REFUND_PENDING and a rejected one (SELLER_WON) sends it to CONFIRMED. |
| ESCROW-STATE-008 | The eight documented arrows are the only order transitions, and CONFIRMED is terminal once performance start plus 24 hours has passed. |
| ESCROW-STATE-009 | The settlement transfer is never executed before performance start plus 24 hours, however early the confirmation happened. |
| ESCROW-STATE-010 | Only that order's buyer may record ticket receipt on a PAID order, moving it to TICKET_SENT exactly as ESCROW-STATE-001 does, without confirming the purchase or creating a settlement. |
| ESCROW-DISPUTE-001 | Only the order's buyer may open one OPEN dispute, from PAID, TICKET_SENT, or a not-yet-settled CONFIRMED order never disputed before, until performance start plus 24 hours. |
| ESCROW-DISPUTE-002 | A dispute requires exactly one fixed reason code and a non-empty description. |
| ESCROW-DISPUTE-003 | Evidence is at most 3 images of at most 5MB each plus at most one MP4 video of at most 30 seconds and 20MB, stored on the application server local disk with path, original name, MIME type, and size in the database. |
| ESCROW-DISPUTE-004 | The administrator approves or rejects the refund request solely on whether the submitted evidence and the trade chat clearly support the stated reason, and the dispute becomes RESOLVED. |
| ESCROW-DISPUTE-005 | Partial refund, dispute consultation, and post-automatic-confirmation disputes do not exist. |
| ESCROW-DISPUTE-006 | A dispute has no decision deadline and no timeout outcome, and an unresolved dispute holds both settlement and refund indefinitely. |
| ESCROW-DISPUTE-007 | An administrator may read only the trade chat linked through a dispute's order without changing either participant's read state; every access and the administrator-only decision note are retained for audit. |
| ESCROW-DISPUTE-008 | A buyer may list every dispute they opened across their orders, newest first, and sees no other user's disputes. |
| ESCROW-AMT-001 | Escrow amount is unit price times quantity plus shipping fee, snapshotted on the order at approval time. |
| ESCROW-AMT-002 | This rule is the single normative statement of the shipping fee constant: exactly 3,000 KRW for SHIPPING and 0 otherwise. |
| ESCROW-AMT-003 | The platform fee is 0% and no fee calculation, column, or screen exists. |
| ESCROW-AMT-004 | Seller settlement equals goods amount plus the full shipping fee, identical to what the buyer paid. |
| ESCROW-FLOW-001 | The order lifecycle is identical for automatic, manual, and offer-price purchases and branches only on the agent reference. |
| ESCROW-FLOW-002 | REFUND_PENDING persists until the external transfer succeeds, and the order is never marked terminal before it. |
| ESCROW-FLOW-003 | Ticket handover and purchase confirmation are human actions that the platform never infers automatically. |
| ESCROW-PT-001 | A seller cancellation always charges the seller's registered card a penalty of 10% of the order's total amount, independent of and never blocking the buyer's refund. |
| ESCROW-PT-002 | Penalty charge failure follows the same idempotency-key retry then REVIEW_REQUIRED ladder as billing approvals, and the refund is unaffected by the penalty outcome. |
| ESCROW-PT-003 | A penalty charge that reaches SUCCEEDED credits its full amount to the buyer as points; a charge that never succeeds credits nothing. |
| ESCROW-PT-004 | A dispute refund approved (BUYER_WON) for a seller-fault reason charges the same penalty as a seller cancellation; FALSE_ADJACENCY is punished by suspension instead and OTHER by nothing. |
| ESCROW-PT-005 | Manual and offer-price purchases accept optional points up to the lesser of the order total and the buyer's usable points (balance minus points committed to the buyer's still-unsettled payments), reducing the card charge by that amount; a full refund of that order restores the points used. |

## 4. 수동구매·제안가 결제 주문 생성

수동구매와 가격제안가 결제는 구매자가 등록해 둔 결제수단을 지목하면 **토스페이먼츠 빌링 승인**으로, 지목하지 않으면 프론트엔드 결제위젯이 발급한 결제 키를 서버가 확정하는 **결제 승인**으로 청구한다. 자동구매는 언제나 빌링 승인이다. 이 경로 구분과 어느 필드가 어느 경로를 고르는지는 AP-PAY-010이 정본이며, 세 경로는 승인 후 공통 `payment`·`order` 흐름으로 합류한다(ESCROW-FLOW-001).

- **ESCROW-BUY-001** 구매자는 `AVAILABLE` 매물의 상세 화면에서 즉시 구매를 요청하고, 서버는 일반 카드 결제 승인 한 번으로 주문을 만든다.
  - 판매자가 자기 매물을 구매하는 요청은 상태 충돌로 거부한다.
  - 매물이 `AVAILABLE`이 아니면(`RESERVED`·`PAYMENT_PENDING`·`SUSPENDED_BY_POLICY`·`SOLD`) 상태 충돌로 거부하고 어떤 상태도 바꾸지 않는다.
  - 매수는 매물 전량과 정확히 일치해야 한다. 부분 구매는 기능 자체가 없다(AP-MATCH-007이 정본).
  - 더치 매물의 단가는 시간의 함수이므로 구매 요청은 구매자가 화면에서 본 단가를 함께 보내 체결 직전 계산값과 다르면 거부한다. 값 검증 실패로 처리하며 승인을 호출하지 않는다.
- **ESCROW-BUY-002** 수락된 가격제안의 결제는 그 제안을 낸 구매자만, 예약이 유효한 동안, 수락된 제안 단가로 수행한다.
  - 제안의 상태 전이(`PENDING`·`ACCEPTED`·`PAID`·`REJECTED`·`WITHDRAWN`·`EXPIRED`)와 10분 예약·만료는 OFFER 문서가 정본이다. 여기서는 결제가 성립하는 조건과 그 결과 만들어지는 주문만 정의한다.
  - 예약 대상이 아닌 구매자의 결제 요청, 예약이 끝난 뒤의 결제 요청은 상태 충돌로 거부한다.
  - 주문 단가는 매물 공개가격이 아니라 수락된 제안 단가다. 예약 중에도 공개가격은 그대로 유지되므로 두 값이 다를 수 있다.
- **ESCROW-BUY-003** 수동구매와 제안가 결제는 결제 승인 전에 매물 행 잠금을 잡고, 잠금 경쟁에서 지면 바뀐 상태를 확인한 뒤 상태 충돌로 종료한다.
  - 매물 등록·수정에서 시작한 자동 매칭이 같은 매물의 동시 수동 구매를 이기는 이유와 잠금 순서 규칙은 AP-MATCH-008이 정본이다. 이 문서는 진 쪽의 주문 측 결과만 규정한다 — 승인을 호출하지 않고, `payment`와 `order`를 만들지 않는다.
  - 진 쪽에는 알림을 보내지 않는다.
- **ESCROW-BUY-004** 승인에 성공한 수동·제안 주문은 `payment SUCCEEDED`·`order PAID`·`listing SOLD`를 한 트랜잭션으로 기록하며 `order.agent_id`는 NULL이다.
  - 결과 트랜잭션의 원자성과 성공 시 기록 항목은 AP-PAY-003이 정본이다. 이 문서가 더하는 것은 사람 주도 경로에는 종결시킬 에이전트가 없다는 사실 하나다.
  - 명확한 거절은 `payment FAILED`와 `listing AVAILABLE`로 끝나며 주문을 만들지 않는다. 다른 카드로 연속 승인 시도를 하지 않는다.
  - GETIT은 결제 화면에서 받은 카드번호 전체와 CVC를 저장하지 않는다.
- **ESCROW-BUY-005** 수동·제안 결제의 불명확한 승인 응답은 주문을 만들지 않고 매물을 `PAYMENT_PENDING`으로 붙잡아 둔 채 관리자 대사를 기다린다.
  - 응답 분류표와 경로별 대사 계약은 `docs/api/trade-api.md` §4.3이 정본이다. 응답이 불명확하면 `UNKNOWN` 기록과 `REVIEW_REQUIRED` 전이를 같은 트랜잭션에서 끝낸다. 구매자가 응답을 기다리고 있어, 화면에 보여 줄 상태와 DB가 같은 것을 말해야 하기 때문이다.
  - 서버가 꺼져 응답을 아예 적지 못한 결제는 대사 스케줄러가 집어 AP-PAY-006을 따른다. 위젯 결제는 다시 보낼 수 없어 주문 조회로만 판별한다.
  - 주문 측 결과는 하나다. 주문이 없으므로 판매자에게 아무 이행 의무가 생기지 않고, 매물이 재판매되지 않으며, 구매자는 확인 대기 안내를 받는다. 재승인은 하지 않는다.
- **ESCROW-BUY-006** 승인 호출을 발행하기 전에 멈춘 수동·제안 결제는 정리해서 매물과 결제수단을 풀어 준다.
  - 대상은 `payment.status = REQUESTED`이면서 `provider_idempotency_key`가 NULL이고 `agent_id`가 NULL인 결제다. 그 NULL이 **제공자 호출이 한 번도 나가지 않았다는 확정**이다 — 마커를 커밋한 뒤에만 승인을 발행하기 때문이다(`AP-PAY-002`). 청구가 일어났을 가능성이 없으므로 조회 없이 실패로 끝낼 수 있다.
  - `payment FAILED`과 `listing PAYMENT_PENDING → AVAILABLE`로 끝낸다. `REVIEW_REQUIRED`로 넘기지 않는다 — 관리자가 확인할 것이 없는 건을 큐에 쌓으면 정말 봐야 하는 건이 묻힌다.
  - 정리하지 않으면 두 자물쇠가 남는다. 그 매물이 `PAYMENT_PENDING`에 무기한 머물러 아무도 살 수 없고(`ESCROW-BUY-001`의 진입 조건을 영구히 벗어난다), 그 카드에 열린 결제가 남아 카드 교체(`AP-PAY-002`)와 같은 카드를 쓰는 에이전트의 승인이 함께 멈춘다.
  - 자동구매 경로는 대상이 아니다. 그쪽의 미발행 건은 같은 멱등키로 승인을 이어서 발행하는 재개가 맡는다(`AP-REC-002`) — 사람이 기다리는 요청은 그 재개 대상이 아니므로 이 규칙이 필요하다.
  - 유예 시간을 둔다. 선점 커밋과 마커 커밋 사이는 한 요청 안의 짧은 구간이므로, 진행 중인 정상 요청을 건드리지 않을 만큼만 기다리면 된다.
  - 수락된 가격제안은 이 규칙이 건드리지 않는다. 예약 창이 지난 `ACCEPTED` 제안은 이미 만료 경로가 따로 정리한다(`OFFER-RESV-004`).

## 5. 주문 상태머신

`order.status`의 전이는 다음 여덟 개 화살표가 전부다. 설계 §11.2의 일곱 개에 `CONFIRMED → DISPUTED` 하나를 더한 것이며, 그 화살표를 더한 이유는 §10의 가정 6에 적었다.

```
PAID ──판매자 티켓 전송 또는 구매자 수령 확인──> TICKET_SENT
TICKET_SENT ──구매자 구매확정──> CONFIRMED
PAID 또는 TICKET_SENT ──공연 시작 24시간 경과──> CONFIRMED
PAID ──판매자 취소──> REFUND_PENDING ──환불 이체 성공──> CANCELLED
PAID 또는 TICKET_SENT ──구매자 분쟁──> DISPUTED
CONFIRMED ──구매자 분쟁(공연 시작 +24시간 전, 정산 이체 미실행)──> DISPUTED
DISPUTED ──관리자 환불 승인(BUYER_WON)──> REFUND_PENDING ──환불 이체 성공──> REFUNDED
DISPUTED ──관리자 환불 거절(SELLER_WON)──> CONFIRMED
```

**구매확정이 뜻하는 것.** 구매확정 버튼은 티켓 전달이 기록된 뒤(`TICKET_SENT`)라면 언제든 누를 수 있다. 그러나 그것은 구매자가 이상 없음을 선언해 자동확정을 기다리지 않겠다는 표시일 뿐이며, 공연 시작 +24시간 전에는 정산을 앞당기지 않는다(`ESCROW-STATE-009`). 보호 기간도 줄지 않는다 — 이르게 확정한 구매자도 공연 시작 +24시간까지는 분쟁을 접수할 수 있다(`ESCROW-STATE-006`). PIN·배송 거래에서는 구매자가 티켓을 실제로 써 보기 며칠 전에 확정 버튼을 누를 수 있고, 그 뒤 현장에서 입장을 거절당하는 일이 실제로 일어나기 때문이다.

- **ESCROW-STATE-001** 판매자가 `PAID` 주문을 `TICKET_SENT`로 표시하며(다른 경로는 `ESCROW-STATE-010`의 구매자 수령 확인 하나뿐이다), 이 표시는 이행 사실의 기록일 뿐 구매확정이 아니다.
  - `TICKET_SENT`는 구매자 구매확정(`ESCROW-STATE-002`)의 전제 조건이다. 판매자가 표시를 빠뜨려도 구매자가 수령을 기록해(`ESCROW-STATE-010`) 확정으로 나아갈 수 있고, 아무도 기록하지 않으면 기한이 지나 자동확정된다(`ESCROW-STATE-003`).
  - `TICKET_SENT`는 정산을 만들지 않으며 판매자 계좌에 아무것도 입금되지 않는다.
- **ESCROW-STATE-002** 구매확정은 그 주문의 구매자 본인만, `TICKET_SENT`에서만 호출할 수 있다.
  - 판매자·제3자의 호출은 권한 없음, 그 밖의 상태(`PAID` 포함)에서의 호출은 상태 충돌로 거부한다.
  - **`PAID`에서 확정을 받지 않는 이유.** 구매확정은 대금을 판매자에게 넘기는 되돌릴 수 없는 행동이다. 티켓을 받기 전에 확정할 수 있으면 "먼저 확정해 주시면 보내드릴게요" 같은 유도가 그대로 통한다. 전달 기록이 먼저 있어야 한다는 한 단계가 그 유도를 막는다. 판매자가 기록하지 않아도 구매자가 직접 수령을 기록할 수 있으므로(`ESCROW-STATE-010`) 구매자가 막히는 경로는 없다.
  - 자동확정(`ESCROW-STATE-003`)은 이 제한을 받지 않는다. 아무도 전달을 기록하지 않은 `PAID` 주문도 기한이 지나면 확정된다.
  - 확정이 만드는 트랜잭션의 모양(`CONFIRMED` + `settlement(REQUESTED)`를 한 트랜잭션에 기록하고 외부 이체는 커밋 밖에서 실행)은 AP-ORDER-002가 정본이며 여기서 다시 쓰지 않는다. 구매확정이 이르든 늦든 이 트랜잭션은 확정 시점에 그대로 실행된다.
  - 이 문서가 더하는 것은 호출 주체와 허용 상태, 그리고 **이른 구매확정이 아무것도 앞당기지 않는다**는 점이다. 정산 외부 이체 시점은 `ESCROW-STATE-009`가, 확정 후에도 남는 분쟁 가능 기간은 `ESCROW-STATE-006`이 규정한다.
  - 정산액 계산은 §7이 정본이다.
- **ESCROW-STATE-003** 자동확정 스케줄러는 확정 시한이 지난 `PAID`·`TICKET_SENT` 주문에 AP-ORDER-003을 적용하며, 주문 측 결과는 구매자 구매확정과 완전히 동일하다.
  - 자동확정의 규범 진술 — 공연 시작 24시간 후, 분쟁 발생 시 중단 — 은 AP-ORDER-003이 정본이다. 기준 시각이 거래방식이나 판매자의 `TICKET_SENT` 표시 시각과 무관하다는 것도 그 규칙에서 나온다.
  - 이 문서가 더하는 것은 둘이다. 그 판정을 수행하는 주체가 앱 서버 내 자동확정 스케줄러라는 것(§10의 가정 2가 주기를 확정한다)과, 그 결과 주문이 `CONFIRMED`가 되어 `ESCROW-STATE-008`의 종결 상태 규칙을 그대로 따른다는 것이다.
  - `DISPUTED` 주문은 스캔 대상에서 제외한다. 자동확정 중단 자체는 AP-ORDER-003이, 분쟁이 주문을 `DISPUTED`로 옮기는 것은 `ESCROW-STATE-006`이 규정한다.
  - **최소 분쟁 기간은 자동확정 규칙이 아니라 구매 시점의 회차 검증이 보장한다.** AP-ORDER-003은 "공연 시작 +24시간"이라는 시한만 정할 뿐 그 시한이 주문 생성 시점보다 미래인지는 따지지 않으므로, 이미 시작한 공연의 매물로 주문이 만들어지면 생성 즉시 시한이 지난 주문 — 구매자가 분쟁을 제기할 시간이 0인 주문 — 이 나온다. 그 경우가 아예 생기지 않는 근거는 이 문서 밖에 있다. 지난 회차로는 매물을 새로 등록할 수 없고(`PERF-SESSION-007`), 등록 이후 회차가 지나간 `AVAILABLE` 매물은 스케줄러가 비활성 처리해(`LIST-STATE-008`) 수동 구매(`ESCROW-BUY-001`)와 매칭 후보에서 빠지기 때문이다. 스케줄러는 주기적으로 돌고 `RESERVED` 매물은 숨기지 않으므로, 선점(수동 구매·제안가 결제·자동구매)도 매물 잠금을 쥔 채 회차가 아직 시작하지 않았는지 다시 본다. 따라서 자동확정 스케줄러는 시한 판정만 하면 되고, 여기서 별도의 최소 유예 규칙을 더하거나 AP-ORDER-003을 다시 쓰지 않는다.
- **ESCROW-STATE-004** 구매자는 결제 후 단순 변심으로 주문을 취소할 수 없으며, 이 규칙은 자동구매·수동구매·제안가 결제에 동일하게 적용한다.
  - 구매자 취소 기능 자체를 만들지 않는다. 요청은 없는 기능으로 응답한다.
  - 구매자가 결제 후 되돌릴 수 있는 경로는 분쟁 제기 하나뿐이며, 그것도 고정 사유와 증빙을 요구하는 관리자 중재형이다.
- **ESCROW-STATE-005** 주문 취소는 판매자만, 티켓 전송 전인 `PAID`에서만 할 수 있다.
  - `TICKET_SENT` 이후의 판매자 취소 요청은 상태 충돌(409)로 거부한다. 구매자의 취소는 경로 자체가 없다(`ESCROW-STATE-004`).
  - 취소가 만드는 트랜잭션의 모양(`REFUND_PENDING` + `refund(REQUESTED)`를 한 트랜잭션에 기록하고 외부 이체는 커밋 밖에서 실행)과 전액 환불이라는 것은 AP-ORDER-005가 정본이며 여기서 다시 쓰지 않는다.
  - 판매자 신뢰도 불이익이 실제로 무엇인지는 `ACC-PROF-005`가 정본이다 — `CANCELLED` 주문 집계로 계산하며 별도 컬럼도 별도 이력 기록도 두지 않는다. 이 불이익은 §6의 허위 연석 제재와 별개의 사안이다.
- **ESCROW-STATE-006** 구매자 분쟁 접수는 `PAID`·`TICKET_SENT` 주문과, 공연 시작 +24시간이 지나지 않았고 정산 외부 이체가 아직 실행되지 않은 `CONFIRMED` 주문을 `DISPUTED`로 바꾸고, 그 주문의 자동확정과 정산을 중단한다.
  - `DISPUTED` 동안에는 구매확정, 판매자 취소, 자동확정을 모두 거부한다. 주문을 움직일 수 있는 것은 관리자의 환불 요청 심사뿐이다.
  - 분쟁 중에는 `settlement`를 만들지 않는다. `CONFIRMED`에서 넘어온 경우에는 이미 만들어진 `settlement` 행의 외부 이체를 실행하지 않고 보류한다 — `ESCROW-STATE-009`가 공연 시작 +24시간 전의 이체를 이미 막고 있으므로 이 시점의 정산 행은 아직 이체되지 않은 상태다.
  - `CONFIRMED → DISPUTED`는 공연 시작 +24시간 전에만, 그리고 그 주문에 이전 분쟁이 없을 때만 성립한다. 시한이 지난 뒤의 접수, 이미 이체된 정산이 있는 주문의 접수, `RESOLVED` 분쟁이 이미 있는 주문의 재접수는 모두 상태 충돌로 거부한다. 심사 결과를 뒤집는 경로를 만들지 않는다는 `ESCROW-DISPUTE-004`의 규칙이 확정 후 재접수에도 그대로 적용된다.
- **ESCROW-STATE-007** 관리자가 환불 요청을 승인하면(`BUYER_WON`) 주문을 `REFUND_PENDING`으로 바꾸고 `refund(REQUESTED)`를 만드는 한 트랜잭션 뒤 외부 금융망을 호출하며, 거절하면(`SELLER_WON`) 주문을 `CONFIRMED`로 바꾸고 `settlement(REQUESTED)`를 만든다.
  - 저장 값 `BUYER_WON`은 **환불 승인**을, `SELLER_WON`은 **환불 거절**을 뜻한다. 두 값은 고정 어휘이고 AP-ORDER-006이 그대로 참조하므로 이름을 바꾸지 않지만, 화면·문구·이 문서의 산문은 승소·패소가 아니라 승인·거절로 쓴다. 관리자는 누가 이겼는지를 정하는 것이 아니라 제출된 환불 요청을 받아들일지 말지를 정한다.
  - 두 결과 모두 전액 처리다. 상품금액과 배송비를 나누어 일부만 돌려주는 결과는 존재하지 않는다.
  - 거절로 만들어진 `settlement` 행의 외부 이체도 `ESCROW-STATE-009`의 시점 규칙을 그대로 따른다.
  - 허위 연석 환불 승인(`BUYER_WON`)이 낳는 판매자 제재 적용은 AP-ORDER-006이 정본이다.
- **ESCROW-STATE-008** 위 여덟 개 화살표에 없는 전이는 모두 거부하며, `CANCELLED`·`REFUNDED`는 나가는 전이가 없는 종결 상태이고 `CONFIRMED`는 공연 시작 +24시간이 지난 뒤부터 종결 상태다.
  - `CONFIRMED`의 유일한 나가는 화살표는 `ESCROW-STATE-006`의 `CONFIRMED → DISPUTED` 하나이며 공연 시작 +24시간 전에만 열려 있다. 그 시각 이후의 `CONFIRMED` 주문은 예외 없이 종결이다. 자동확정으로 `CONFIRMED`가 된 주문은 정의상 그 시각에 확정되므로 처음부터 종결이다.
  - `REFUND_PENDING`은 종결 상태가 아니라 구매자 계좌로의 환불 이체 결과를 기다리는 상태다.
  - 거부는 상태 충돌로 응답하며 어떤 상태도 바꾸지 않는다. 주문 변경 요청은 정수 `version`을 요구하고 불일치는 버전 충돌로 거부한다.
- **ESCROW-STATE-009** 정산의 **외부 이체**는 공연 시작 +24시간 이전에는 실행하지 않으며, 구매확정이 그보다 이르면 정산 행은 확정 시점에 만들어진 채 그 시각까지 이체를 기다린다. 확정이 그 시각 이후면 지연 없이 곧바로 이체한다.
  - 이 규칙은 AP-ORDER-002도 AP-ORDER-004도 바꾸지 않는다. `CONFIRMED` + `settlement(REQUESTED)`를 한 트랜잭션에 원자적으로 기록하는 것(AP-ORDER-002)과 이체를 인증 계좌 대상으로 DB 트랜잭션 밖에서 실행하는 것(AP-ORDER-004)은 그대로다. 달라지는 것은 정산·환불 복구 서비스가 그 행을 **언제 집어 가는가** 하나뿐이다 — 공연 시작 +24시간이 지나지 않은 `settlement(REQUESTED)` 행은 집어 가지 않는다.
  - 이 시점 규칙을 두는 이유는 하나다. 이체가 나가 버리면 판매자에게서 돈을 되찾을 수단이 없어 `CONFIRMED → DISPUTED`가 무의미해지므로, 분쟁 가능 기간과 이체 시점을 어긋나지 않게 맞춘다.
  - 환불 이체에는 이 지연을 적용하지 않는다. 환불은 구매자에게 돌려주는 이체이므로 늦출 이유가 없다.
- **ESCROW-STATE-010** 구매자는 판매자가 전달 표시를 하지 않은 `PAID` 주문에 티켓 수령 사실을 기록할 수 있고, 그 결과는 `ESCROW-STATE-001`과 같은 `PAID → TICKET_SENT` 전이다.
  - 새 화살표가 아니다. `ESCROW-STATE-008`의 여덟 화살표 중 `PAID → TICKET_SENT`에 행동 주체가 하나 더해질 뿐이며, 새 상태도 만들지 않는다.
  - 판매자가 티켓을 실제로 넘기고도 버튼을 누르지 않으면 거래가 `PAID`에 머문다. 실제로 받은 사람이 그 사실을 기록할 수 있게 해 그 공백을 메운다.
  - 수령 기록은 구매확정이 아니다. `settlement`을 만들지 않고, 자동확정 시각(AP-ORDER-003)도 분쟁 가능 기간(`ESCROW-STATE-006`)도 바꾸지 않는다. 구매확정은 이 기록 뒤에 따로 `ESCROW-STATE-002`로 한다.
  - 판매자·제3자의 기록은 권한 없음, `PAID`가 아닌 주문의 기록은 상태 충돌로 거부한다. 기록하면 판매자에게 알린다.

## 6. 분쟁

분쟁은 **환불 요청 심사**다. 재판이 아니다. 구매자가 사유와 증빙을 붙여 환불을 요청하면 관리자가 그 증빙이 사유를 뒷받침하는지만 보고 **승인**하거나 **거절**한다. 관리자가 사실관계를 조사해 누가 옳은지를 가려 주는 절차가 아니고, GETIT은 그럴 수단도 권한도 없다 — 티켓 인수는 플랫폼 밖에서 사람 사이에 일어나고 6주 데모에 조사 인력도 자동 판정 수단도 없다. 증빙으로 판별되지 않는 사기 피해의 구제는 §1.1이 적은 대로 플랫폼 밖(수사·사법 기관)의 몫이다.

저장 값 `BUYER_WON`·`SELLER_WON`이 각각 **환불 승인**·**환불 거절**을 뜻한다는 것은 `ESCROW-STATE-007`이 정한다.

**경계**: 이 절은 환불 요청의 접수·증빙·심사 절차만 정의한다. `FALSE_ADJACENCY` 환불 승인(`BUYER_WON`)이 낳는 판매 제재의 적용 규칙은 AP-ORDER-006이, 제재 상태에서 판매자가 할 수 있는 행동과 그 표시는 ACC 문서가 정본이다.

- **ESCROW-DISPUTE-001** 주문의 구매자 본인만, 공연 시작 +24시간 전에, `PAID`·`TICKET_SENT` 주문과 정산 이체가 아직 실행되지 않은 `CONFIRMED` 주문에 대해 환불 요청(분쟁)을 접수할 수 있고 한 주문에 `OPEN` 분쟁은 하나만 존재한다.
  - 이른 구매확정이 접수 자격을 없애지 않는 이유와 그 전이 조건은 `ESCROW-STATE-006`이 규정한다. 기한은 확정 여부와 무관하게 공연 시작 +24시간 하나다.
  - 이미 `OPEN` 분쟁이 있는 주문의 추가 접수, 이미 `RESOLVED` 분쟁이 있는 주문의 재접수, `CANCELLED`·`REFUNDED`·`REFUND_PENDING` 주문의 접수, 공연 시작 +24시간이 지난 주문의 접수는 모두 상태 충돌로 거부한다.
  - 판매자와 제3자의 접수 요청은 §1.2 (c)에 따라 403 권한 없음으로 거부한다. 주문의 존재를 숨기는 404로 바꾸지 않는다 — 주문은 이미 구매자와 판매자 양쪽에 보이므로 숨겨서 얻는 것이 없다.
- **ESCROW-DISPUTE-002** 분쟁 접수는 `TICKET_NOT_DELIVERED`·`TICKET_INFO_MISMATCH`·`FALSE_ADJACENCY`·`UNUSABLE_OR_DUPLICATE_TICKET`·`FALSE_FACE_VALUE`·`OTHER` 중 정확히 하나의 사유와 비어 있지 않은 설명을 요구한다.
  - 사유는 고정 목록이며 자유 입력 사유를 만들지 않는다. 목록 밖의 값과 빈 설명은 값 검증 실패로 거부한다.
  - 사유를 하나로 제한하는 이유는 심사 결과가 승인·거절 두 갈래뿐이어서 사유를 여러 개 받아도 처리 결과가 갈리지 않기 때문이다.
- **ESCROW-DISPUTE-003** 증빙은 분쟁당 이미지 최대 3장(장당 최대 5MB)과 영상 최대 1개(길이 30초 이하, 20MB 이하)이며, 둘 다 앱 서버 로컬 디스크에 저장하고 DB에는 파일 경로·원본명·MIME 타입·크기를 기록한다.
  - 영상 허용 포맷은 MP4(H.264) 하나뿐이며 서버는 재인코딩하지 않는다. 그 밖의 컨테이너·코덱은 거부한다.
  - 장수 초과, 영상 2개 이상, 용량 초과, 길이 초과, 허용 목록 밖 포맷은 모두 값 검증 실패(422)로 거부하고 어떤 파일도 저장하지 않는다. 형식 판정은 확장자가 아니라 실제 MIME 타입으로 한다.
  - 별도 오브젝트 스토리지도 별도 인코딩 파이프라인도 두지 않는다. 앱 서버 1대 구성이므로 로컬 디스크로 충분하고, 30초·20MB·단일 포맷이라는 제한 자체가 변환을 불필요하게 만든다.
  - 영상을 허용하는 이유는 §10의 가정 7에 적었다.
- **ESCROW-DISPUTE-004** 관리자는 제출된 증빙과 거래 채팅이 신고 사유를 명확히 뒷받침하는지만 보고 환불 요청을 승인(`BUYER_WON`) 또는 거절(`SELLER_WON`)하며, 그와 동시에 분쟁은 `RESOLVED`가 된다.
  - **심사 기준은 하나다.** 뒷받침하면 승인한다. 증빙이 없거나, 증빙이 신고 사유와 무관하거나, 뒷받침하는지 여부가 불명확하면 거절한다. 입증 책임은 신고한 구매자에게 있다.
  - 관리자는 사실관계를 추가로 조사하지 않는다. 양측에 소명을 요구하지도, 예매처나 공연장에 확인하지도 않는다. 판단 자료는 주문·매물 스냅샷, 거래 채팅, 제출된 증빙 세 가지로 닫혀 있다.
  - 관리자 역할만 호출할 수 있다. 일반 사용자 호출은 권한 없음으로 거부한다.
  - 심사 결과에 따른 주문 전이는 ESCROW-STATE-007이 규정한다. 심사는 분쟁과 주문을 같은 트랜잭션에서 함께 바꾼다.
  - 이미 `RESOLVED`인 분쟁의 재심사 요청은 상태 충돌로 거부한다. 결과를 뒤집는 기능을 만들지 않는다.
- **ESCROW-DISPUTE-005** 부분환불, 분쟁 상담, 자동확정 이후의 에스크로 분쟁·환불은 기능으로 만들지 않는다.
  - 부분환불 금액을 담는 필드와 화면을 만들지 않는다. 판정은 전액 환불 또는 전액 정산 둘 중 하나로만 귀결된다.
  - 공연 시작 +24시간 이후의 분쟁 접수 요청은 없는 기능이 아니라 시한이 지난 상태 충돌로 거부한다. 종결된 주문 상태와 이미 실행된 정산은 되돌리지 않는다. 그 시각 전의 이른 구매확정 주문은 여기서 말하는 "자동확정 이후"가 아니며 `ESCROW-DISPUTE-001`에 따라 접수할 수 있다.
- **ESCROW-DISPUTE-006** 환불 요청 심사에는 처리 기한(SLA)이 없고 기한 경과로 자동 결정되는 결과도 없으며, `OPEN` 분쟁은 관리자가 승인·거절을 결정할 때까지 그 주문의 정산과 환불을 모두 보류시킨다.
  - 시한이 지나면 자동으로 한쪽에 유리하게 끝내는 규칙을 두지 않은 이유는 그것이 심사가 아니기 때문이다. 증빙을 본 사람이 없는데 승인이 나오거나, 증빙이 충분한데 아무도 보지 않았다는 이유로 거절이 나오는 결과는 어느 쪽이든 근거 없는 결정이다.
  - 그 대가는 정직하게 적는다. **미판정 분쟁은 판매자 정산과 구매자 환불을 모두 무기한 보류시킨다.** 판매자는 돈을 받지 못하고 구매자도 돌려받지 못한 채 관리자의 결정만 기다린다.
  - 그래서 `OPEN` 분쟁 목록은 관리자 화면의 상시 작업 큐다. 자동으로 비워지지 않으므로 사람이 비워야 한다.
- **ESCROW-DISPUTE-007** 관리자는 분쟁이 연결된 주문의 거래 채팅만 읽기 전용으로 열람할 수 있으며, 이 열람과 최종 판정 근거를 감사 가능한 상태로 남긴다.
  - 채팅방은 `dispute → order → chat_room` 관계로만 선택한다. 분쟁과 무관한 채팅방이나 이미지에는 접근할 수 없다.
  - 구매자나 판매자가 숨긴 채팅방도 심사 자료에서는 조회할 수 있지만, 관리자 열람은 어느 참여자의 읽음 위치도 변경하지 않는다. 관리자는 메시지를 전송·삭제·숨김 처리할 수 없다.
  - 채팅 페이지를 열 때마다 분쟁·채팅방·관리자·열람 시각을 기록한다.
  - 판정 메모는 선택 입력이며 공백만 입력하면 저장하지 않고, 저장 시 앞뒤 공백을 제거한 뒤 최대 500자까지 허용한다. 판정 관리자와 메모는 관리자에게만 노출하고 판정 시각은 거래 당사자도 볼 수 있다.
- **ESCROW-DISPUTE-008** 구매자는 자기 주문들에 접수한 분쟁 전부를 최신 접수순으로 한 목록에서 볼 수 있고, 그 목록에는 다른 사용자의 분쟁이 들어오지 않는다.
  - 항목은 분쟁을 찾아 들어가기 위한 요약(사유·상태·판정 결과·접수 시각과 주문)이다. 설명·증빙은 분쟁 상세에서 본다.
  - 판매자 쪽 목록은 두지 않는다. 판매자는 거래 채팅과 주문에서 분쟁을 확인한다.

## 7. 금액 계산

```
에스크로 금액 = 티켓 단가 × 매수 + 배송비
구매자 결제액 = 티켓 상품금액 + 배송비
판매자 정산액 = 티켓 상품금액 + 배송비
플랫폼 수수료 = 0원
```

- **ESCROW-AMT-001** 주문 금액은 체결 시각의 티켓 단가 × 매수 + 배송비로 계산하고 `payment`와 `order`에 스냅샷한다.
  - 스냅샷 항목은 단가, 매수, 거래방식, 배송비, 총액이다. 스냅샷 이후 매물 가격이 바뀌어도 확정된 주문 금액은 바뀌지 않는다.
  - 더치 매물의 체결 시각 단가 계산식은 AP-MATCH-009가 정본이다.
  - 금액은 음이 아닌 정수 KRW다.
- **ESCROW-AMT-002** 배송비는 거래방식이 `SHIPPING`일 때 정확히 3,000원이고 `PIN`·`ONSITE`·`OTHER`는 0원인 플랫폼 고정 상수다. **이 규칙이 배송비 상수의 유일한 규범 진술이며 다른 문서는 이 ID를 참조한다.**
  - 거래방식이 여럿 가능한 매물에서 실제 주문 거래방식이 하나로 정해진 뒤에 배송비를 계산한다. 그 선택 순서는 `AP-MATCH-005`가 정본이다.
  - 판매자가 자유롭게 정할 수 있으면 정가 초과분을 배송비에 숨겨 정가 규칙(설계 §4)을 우회할 수 있으므로 배송비는 판매자 입력이 아니다. 매물 등록 요청에 배송비가 실렸을 때의 처리(§1.2 (a)에 따른 400 거절)는 `LIST-DELIV-002`가 정본이다.
- **ESCROW-AMT-003** 플랫폼 수수료는 0%이며 수수료 계산 로직, DB 컬럼, 화면 표시를 만들지 않는다.
  - 6주 데모에서 쓰지 않을 수익 정책을 미리 구현하지 않는다는 결정이다. 0으로 채워진 수수료 컬럼도 만들지 않는다 — 값이 있으면 화면과 정산 계산이 그 값을 참조하게 되어 실제로는 쓰지 않는 분기가 늘어난다.
  - 교육용 데모이므로 카드 수수료도 계산하지 않는다.
- **ESCROW-AMT-004** 판매자 정산액은 상품금액과 배송비 전액이며 구매자가 결제한 금액과 같다.
  - 배송비도 판매자에게 넘어간다. 실제로 배송 비용을 부담하는 쪽이 판매자이기 때문이다.
  - 환불도 같은 원칙으로 배송비를 포함한 결제 전액이다.

## 8. 주문 생명주기 경계

- **ESCROW-FLOW-001** 주문 생명주기(상태 전이, 자동확정, 분쟁, 정산·환불 촉발)는 자동구매·수동구매·제안가 결제 세 경로에 완전히 동일하게 적용되며 경로별 분기를 두지 않는다.
  - 세 경로가 남기는 차이는 `order.agent_id`의 유무와 `payment`가 참조하는 제공자 식별자의 종류뿐이다.
  - 따라서 자동구매 주문에도 구매자 단순 변심 취소가 없고, 수동구매 주문에도 같은 자동확정 시한과 같은 분쟁 절차가 적용된다.
- **ESCROW-FLOW-002** `REFUND_PENDING` 주문은 외부 환불 이체가 성공할 때까지 그 상태를 유지하며, 이체 성공 전에는 주문을 `CANCELLED`나 `REFUNDED`로 표시하지 않는다.
  - 원인별 종결 매핑(판매자 취소 → `CANCELLED`, 환불 승인 → `REFUNDED`), 시작 마커, `UNKNOWN` 복구, `REVIEW_REQUIRED` 전환은 AP-ORDER-007·008이 정본이다. 이 요구사항은 그 결과가 확정되기 전 주문 측이 무엇을 하지 않아야 하는지만 규정한다.
  - 환불은 원 결제의 `paymentKey`를 대상으로 한 토스페이먼츠 카드 결제 취소이며 전액 취소한다(`AP-PAY-011`). 구매자의 계좌 연결 여부와 무관하게 즉시 실행되며 보류 개념이 없다.
- **ESCROW-FLOW-003** 티켓 인수와 구매확정은 사람의 행위이며 플랫폼은 인수 여부를 자동으로 판정하지 않는다.
  - 자동화 경계는 "조건 충족 → 카드 승인 → 주문 생성 → 알림"까지다. PIN 전달, 현장 만남, 택배 수령 어느 것도 플랫폼이 관측하지 못한다.
  - 그래서 주문을 종결시키는 장치는 사람의 구매확정과 시간 기반 자동확정 둘뿐이고, 그 사이의 이견은 사람(관리자)이 제출된 증빙만 보고 환불 요청을 승인·거절하는 것으로 처리한다.
  - 판매자의 `TICKET_SENT` 표시를 인수의 증거로 쓰지 않는 것도 같은 이유다.

## 9. 취소 페널티와 포인트

2026-09-01 신설. 크림·번개장터 조사 결과 크림은 판매자 귀책 취소에 카드 페널티를 걷고 그 일부를 구매자에게 포인트로 보상한다. GETIT은 지금까지 판매자 취소(`ESCROW-FLOW-002`가 다루는 `REFUND_PENDING` 경로 중 `SELLER_CANCEL`)에 신뢰도 기록 외의 금전 페널티가 없었다. 현금(계좌 이체) 보상은 위약금이 소득세법상 기타소득 원천징수 대상이 될 수 있고 구매자에게도 계좌 연결을 요구하게 돼 범위가 크게 늘어나므로, 결제 차감에만 쓰는 포인트로 채택한다.

- **ESCROW-PT-001** 판매자 취소는 환불과 별개로 판매자의 등록 카드에 주문 총액의 10%를 페널티로 청구하며, 이 청구의 성패는 환불 실행을 막지 않는다.
  - 환불(카드 결제 취소)이 항상 먼저·독립적으로 실행된다. 페널티 청구는 환불과 다른 트랜잭션이며, 청구가 실패해도 이미 실행된 환불은 되돌리지 않는다.
  - 페널티 금액은 `floor(order.total_amount × 0.1)`이며 매물 가격의 1,000원 단위 눈금과는 무관하다.
  - 판매자가 취소 시점에 활성 결제수단을 갖고 있어야만 청구를 시도할 수 있다. 매물 등록이 활성 결제수단을 전제하지만(`LIST-REG-007`), 등록한 뒤 카드를 지우면 페널티를 피할 수 있으므로 **판매가 끝나지 않은 판매자의 마지막 카드는 해지할 수 없다**(2026-12-22). 끝나지 않은 판매는 셋 중 하나다 — 판매 중이거나 결제가 진행 중인 매물(`AVAILABLE`·`RESERVED`·`PAYMENT_PENDING`, 숨긴 매물 제외), `PAID`·`TICKET_SENT`·`DISPUTED` 판매 주문, 아직 결과가 나지 않은 페널티(`REQUESTED`·`UNKNOWN`). 다른 활성 카드가 있거나 카드를 교체하는 것은 막지 않는다.
  - 숨긴 매물만 있으면 해지할 수 있다. 대신 재공개할 때 활성 결제수단을 다시 확인한다(`LIST-STATE-006`).
- **ESCROW-PT-002** 페널티 청구가 불명확하거나 실패하면 자동구매 카드 승인과 같은 복구 절차(같은 `provider_idempotency_key` 재시도 → 판별 불가 시 `REVIEW_REQUIRED`)를 그대로 따르며, 이 과정 어디에서도 이미 확정된 환불에는 영향이 없다. 응답을 잃은 청구는 다시 보내기 전에 주문 조회로 앞 청구의 결과부터 확인한다 — 그사이 판매자가 카드를 바꾸면 같은 키라도 다른 카드로 나가 두 번 청구될 수 있다.
  - 새 복구 메커니즘을 만들지 않는다. AP-PAY-003~007의 판별·에스컬레이션 규칙을 그대로 재사용한다. 재시도 10분은 미확정이 된 시각부터 세고, 관리자 확인으로 넘기기 전에 주문번호로 결제를 한 번 조회해 승인·실패가 확인되면 그 결과로 확정한다.
  - `REVIEW_REQUIRED`가 된 페널티는 관리자가 성공 또는 실패로 확정한다(2026-12-22, AP-REC-001과 같은 규칙). 성공이면 그 트랜잭션에서 `ESCROW-PT-003`대로 적립하고, 실패면 적립 없이 끝낸다. 어느 쪽도 판매자 카드를 새로 청구하지 않는다. 두 관리자가 동시에 판정하면 먼저 쓴 쪽만 적용되고 늦은 쪽은 409다.
- **ESCROW-PT-003** 페널티 청구가 `SUCCEEDED`로 확정되는 순간에만 그 전액이 구매자에게 포인트로 적립되며, 청구가 끝내 성공하지 못하면 포인트도 적립되지 않는다.
  - 청구가 재시도 끝에 나중에 성공하면 그 시점에 적립한다. 환불이 이미 끝났다는 사실은 포인트 적립 여부와 무관하다 — 둘은 서로 다른 판매자 귀책의 결과일 뿐이다.
- **ESCROW-PT-004** 분쟁 판정(`BUYER_WON`)으로 인한 환불은 사유가 판매자 귀책(`TICKET_NOT_DELIVERED`·`TICKET_INFO_MISMATCH`·`UNUSABLE_OR_DUPLICATE_TICKET`·`FALSE_FACE_VALUE`)이면 판매자 취소와 같은 페널티를 청구한다. `FALSE_ADJACENCY`와 `OTHER`에는 청구하지 않는다.
  - 청구 금액·복구·포인트 적립은 판매자 취소와 같다(`ESCROW-PT-001`~`003`). 환불과 같은 판정 트랜잭션에서 `cancellation_penalty` 행을 만들고, 청구는 커밋 이후에 한다.
  - 페널티가 없으면 티켓을 보내지 않고 분쟁에서 환불되는 쪽이 직접 취소(10%)보다 싸다. 판매자가 취소 대신 버티게 만드는 구조이고, 그 사이 구매자는 공연 직전까지 티켓 없이 기다린다.
  - `FALSE_ADJACENCY`는 누적 위반 횟수에 따른 판매 정지(7일·30일·영구, `AP-ORDER-006`)로 처벌하므로 금전 페널티를 얹지 않는다 — 같은 사건에 두 처벌을 얹지 않는다.
  - `OTHER`는 판매자 귀책을 특정하지 못한 사유라 청구하지 않는다.
  - 2026-12-18 개정. 이전 문구는 "분쟁 판정에는 페널티를 적용하지 않는다"였고 근거를 "분쟁 패소는 이미 판매 정지 체계를 갖고 있다"고 적었으나, 판매 정지는 `FALSE_ADJACENCY`에만 걸려 나머지 사유의 패소에는 아무 처벌도 없었다.
- **ESCROW-PT-005** 수동구매·제안가 결제는 쓸 수 있는 포인트와 주문 총액 중 작은 값까지를 결제에 사용할 수 있으며, 실제 카드 청구액은 총액에서 그만큼을 뺀 값이다. 그 주문이 전액 환불되면 사용한 포인트도 그대로 복원한다.
  - 쓸 수 있는 포인트는 잔액에서 그 회원의 아직 끝나지 않은 결제(`REQUESTED`·`UNKNOWN`·`REVIEW_REQUIRED`)가 쓰기로 한 포인트를 뺀 값이다. 차감은 성공 확정 때 하므로, 빼지 않으면 같은 포인트로 두 주문을 내고 늦은 쪽은 카드가 승인된 뒤에 환불된다. 결제가 실패로 끝나면 따로 되돌릴 것 없이 다시 쓸 수 있다(2026-12-22 개정).
  - 카드 청구액이 총액과 포인트 사용액의 차이이므로, 포인트를 총액만큼 쓰면 카드 청구액이 0이 되어 그 결제에는 토스 승인 호출 자체가 없다.
  - 자동구매 에이전트는 포인트 사용 대상이 아니다. 에이전트는 사람이 없는 상태에서 체결되므로 그 순간 포인트 사용 여부·금액을 판단할 주체가 없다.
  - 포인트 복원은 카드 취소와 별개의 로컬 연산이다 — 카드 쪽은 애초에 차감된 금액만 결제됐으므로 그 금액만 취소하면 되고, 포인트와 카드 금액이 겹치지 않아 이중 계산이 생기지 않는다.

## 10. 인수 조건

| ID | Given | When | Then |
|---|---|---|---|
| AC-ESCROW-BUY-001 | `AVAILABLE`인 2매 매물과 그 판매자, 다른 구매자 | 구매자가 2매 즉시 구매를 요청하고, 별도로 판매자가 자기 매물 구매를 요청하고, 또 별도로 1매만 구매를 시도 | 구매자 요청은 일반 카드 결제 승인 1회로 `order` 1건 생성, 판매자 요청은 409 상태 충돌이고 `payment` 미생성, 부분 구매는 기능 부재로 404 |
| AC-ESCROW-BUY-002 | `ACCEPTED` 제안으로 예약된 매물, 제안자 A와 제3자 B | A가 제안 단가로 결제하고, 같은 시각 B도 결제를 시도하며, 예약 만료 후 A가 다시 결제를 시도 | A의 결제만 성립해 `order.price`가 매물 공개가격이 아닌 수락 제안 단가로 기록, B는 409 상태 충돌, 만료 후 A의 요청도 409이고 `order` 총 1건 |
| AC-ESCROW-BUY-003 | 같은 매물을 노리는 수동 구매와 매물 등록·수정 트리거 자동 매칭이 동시 도착 | 두 경로가 같은 매물 행 잠금을 경합 | 잠금을 잡지 못한 수동 구매는 바뀐 상태를 확인하고 409로 종료, 카드 승인 0회, `payment`·`order` 미생성, 진 쪽에 알림 0건 (승패 규칙은 AP-MATCH-008) |
| AC-ESCROW-BUY-004 | 승인 성공 응답을 받은 수동구매 결제 1건 | 결과 트랜잭션 커밋 | 한 트랜잭션에서 `payment SUCCEEDED`·`order PAID`·`listing SOLD` 기록, `order.agent_id`는 NULL, 카드번호 전체와 CVC는 어디에도 저장되지 않음 |
| AC-ESCROW-BUY-005 | 수동구매 승인 호출이 타임아웃 | 결과 트랜잭션 커밋 | `payment`는 `UNKNOWN` 기록 후 같은 트랜잭션에서 `REVIEW_REQUIRED`, `listing PAYMENT_PENDING` 유지, `order` 0건, 이력 조회 0회, 재승인 0회, 구매자에게 확인 대기 안내 알림 1건 |
| AC-ESCROW-BUY-006 | `REQUESTED`이고 `provider_idempotency_key`가 NULL이며 `agent_id`가 NULL인 결제 1건과 그 매물(`PAYMENT_PENDING`), 같은 카드를 쓰는 다른 에이전트 결제 | 유예 시간이 지난 뒤 정리를 실행 | `payment FAILED`, `listing AVAILABLE`, 카드 승인·주문 조회 0회, `order` 0건, 그 카드의 열린 결제 수가 0이 되어 교체와 에이전트 승인이 다시 진행, 유예 시간 안의 결제와 `agent_id`가 있는 결제는 그대로 |
| AC-ESCROW-STATE-001 | `order PAID` 1건 | 판매자가 티켓 전송을 표시하고, 구매자가 같은 표시를 시도 | 판매자 호출로 `order TICKET_SENT`, 구매자 호출은 403 권한 없음, `settlement` 0건, 판매자 계좌 입금 없음 |
| AC-ESCROW-STATE-002 | 공연 시작 3일 전인 `order PAID` 1건, `order TICKET_SENT` 1건, `order CONFIRMED` 1건 | 각 주문의 구매자가 구매확정을 요청하고, 별도로 판매자와 제3자가 `TICKET_SENT` 주문의 확정을 시도 | `TICKET_SENT` 건만 성립해 AP-ORDER-002가 규정한 트랜잭션이 확정 시점에 실행되고(`CONFIRMED` + `settlement REQUESTED`) 정산액은 상품금액 + 배송비 전액이나 외부 이체는 0건, `PAID` 건은 409이고 상태 불변, `CONFIRMED` 건의 재확정은 409, 판매자·제3자 호출은 403 |
| AC-ESCROW-STATE-003 | 확정 시한이 지난 `PAID` 주문, `TICKET_SENT`를 방금 표시했으나 시한이 지난 주문, `DISPUTED` 주문 | 자동확정 스케줄러 동작 | 앞 두 건은 구매자 확정과 동일한 주문 측 결과(`CONFIRMED` + `settlement REQUESTED`)를 얻고 시한 판정은 AP-ORDER-003을 따르며, `DISPUTED` 건은 스캔 대상에서 빠져 상태 유지에 `settlement` 0건 |
| AC-ESCROW-STATE-004 | `order PAID`인 자동구매 주문과 수동구매 주문 | 각 구매자가 단순 변심 취소를 요청 | 두 건 모두 기능 부재로 404, `order PAID` 유지, `refund` 0건 |
| AC-ESCROW-STATE-005 | `order PAID`인 주문과 `order TICKET_SENT`인 주문 | 각 판매자가 취소를 요청하고, `PAID` 주문에는 구매자도 취소를 시도 | `PAID` 건의 판매자 요청만 성립해 AP-ORDER-005가 규정한 트랜잭션이 실행되고 환불액은 배송비 포함 결제 전액, `TICKET_SENT` 건은 409, 구매자 요청은 기능 부재로 404, 신뢰도 불이익용 별도 컬럼·이력 행 0건이고 노출은 `ACC-PROF-005`의 집계로만 이뤄짐 |
| AC-ESCROW-STATE-006 | 공연 시작 +24시간 전의 `order TICKET_SENT` 1건과 구매자가 이미 확정해 정산 이체 대기 중인 `order CONFIRMED` 1건, 그리고 공연 시작 +24시간이 지난 `order CONFIRMED` 1건 | 각 구매자가 분쟁을 접수하고 이후 자동확정 스케줄러가 동작 | 앞 두 건은 `order DISPUTED` + `dispute OPEN` 1건이 되고 자동확정 대상에서 빠지며 `CONFIRMED`에서 온 건의 기존 `settlement` 행은 이체 0건으로 보류, 시한이 지난 건의 접수는 409이고 상태 불변, 세 건 모두 이 상태에서의 구매확정·판매자 취소 요청은 409 |
| AC-ESCROW-STATE-007 | `order DISPUTED` 2건 | 관리자가 하나는 환불 승인, 다른 하나는 환불 거절로 심사 | 승인 건은 `resolution BUYER_WON` + `order REFUND_PENDING` + `refund REQUESTED`, 거절 건은 `resolution SELLER_WON` + `order CONFIRMED` + `settlement REQUESTED`, 두 건 모두 전액이고 부분 금액 필드 없음, 응답·화면 문구에 승소·패소 표현 0건 |
| AC-ESCROW-STATE-008 | 공연 시작 +24시간이 지난 `order CONFIRMED`, `order CANCELLED`, `order REFUNDED` 각 1건과 `order PAID` 1건 | 종결 주문에 분쟁 접수를 포함한 임의 전이를 요청하고, `PAID` 주문에 낡은 `version`으로 전이를 요청 | 종결 주문의 모든 전이 요청은 409 상태 충돌이고 시한이 지난 `CONFIRMED`의 분쟁 접수도 409, 낡은 `version` 요청은 409 버전 충돌, 네 건 모두 상태 불변 |
| AC-ESCROW-STATE-009 | 공연 시작 3일 전에 구매자가 확정한 주문 1건과 공연 시작 +24시간이 지난 뒤 확정된 주문 1건 | 두 주문의 확정 직후와 공연 시작 +24시간 경과 후에 정산·환불 복구 서비스가 동작 | 앞 건은 확정 시점에 `settlement REQUESTED` 1행이 생기지만 공연 시작 +24시간 전까지 외부 이체 0건이고 그 시각 이후 첫 동작에서 이체 실행, 뒤 건은 확정 직후 동작에서 곧바로 이체 실행, 두 건 모두 AP-ORDER-002의 트랜잭션 모양과 AP-ORDER-004의 인증 계좌 이체 규칙은 그대로 |
| AC-ESCROW-STATE-010 | 판매자가 전달 표시를 하지 않은 `order PAID` 1건과 `order TICKET_SENT` 1건 | `PAID` 주문의 구매자가 수령을 기록하고, 판매자와 제3자가 같은 기록을 시도하며, 구매자가 처음 받은 `version`으로 한 번 더 요청하고, `TICKET_SENT` 주문에도 기록을 시도 | 구매자 요청만 성립해 `order TICKET_SENT`에 `version` 1 증가, 자동확정 시각 불변, `settlement` 0건, 판매자 알림 1건, 판매자·제3자는 403, 재요청은 409 버전 충돌, `TICKET_SENT` 건은 409 상태 충돌이고 상태 불변 |
| AC-ESCROW-DISPUTE-001 | `order TICKET_SENT` 1건과 그 주문의 `OPEN` 분쟁 1건, 공연 시작 +24시간이 지난 다른 주문 1건, 그리고 이른 구매확정으로 `CONFIRMED`이고 정산 이체가 아직 실행되지 않은 주문 1건 | 구매자가 같은 주문에 분쟁을 추가 접수하고, 판매자가 접수를 시도하며, 시한이 지난 주문과 이른 확정 주문에도 각각 접수를 시도 | 중복 접수 409, 판매자 접수는 §1.2 (c)에 따라 403이고 존재를 숨기는 404가 아님, 시한 초과 409, 이른 확정 주문의 접수만 성립해 `order DISPUTED` + `dispute OPEN` 1건 추가 |
| AC-ESCROW-DISPUTE-002 | 자동확정 전 `order PAID` | 사유 없이, 목록 밖 사유로, 설명 없이 각각 접수하고 마지막으로 `FALSE_ADJACENCY` + 설명으로 접수 | 앞 세 요청은 422 값 검증 실패이고 `dispute` 미생성, 마지막 요청만 `dispute OPEN` 1건에 사유 1개와 설명 저장 |
| AC-ESCROW-DISPUTE-003 | 공연 시작 +24시간 전 `order PAID` | 이미지 4장으로, 6MB 이미지 1장으로, 45초 MP4 1개로, 25MB MP4 1개로, MP4 2개로, MOV 1개로 각각 접수하고 마지막으로 3MB 이미지 3장 + 20초·10MB MP4 1개로 접수 | 앞 여섯 요청은 모두 422이고 디스크에 파일 0건, 마지막 요청만 성공해 파일 4건이 로컬 디스크에 저장되고 DB에 경로·원본명·MIME 타입·크기 각 4행 기록되며 서버 재인코딩 0회 |
| AC-ESCROW-DISPUTE-004 | 사유를 명확히 뒷받침하는 증빙이 붙은 `dispute OPEN` 1건과 증빙이 아예 없는 `dispute OPEN` 1건, 사유와 무관한 증빙이 붙은 `dispute OPEN` 1건 | 일반 사용자가 심사를 시도한 뒤 관리자가 세 건을 심사하고, 이어서 첫 건을 반대 결과로 재심사 시도 | 일반 사용자 호출 403, 첫 건은 승인되어 같은 트랜잭션에서 `dispute RESOLVED` + `resolution BUYER_WON` + 주문 전이 기록, 뒤 두 건은 거절되어 `resolution SELLER_WON`, 세 건 모두 추가 조사·소명 요청 0건, 재심사 요청은 409이고 결과 불변 |
| AC-ESCROW-DISPUTE-005 | `dispute OPEN` 1건과 자동확정으로 `CONFIRMED`가 된 주문 1건 | 부분환불 금액을 지정해 심사를 시도하고, 상담 요청을 시도하며, 자동확정된 `CONFIRMED` 주문에 분쟁을 접수 | 부분환불 금액 필드가 존재하지 않아 400 형식 오류, 상담은 기능 부재로 404, 자동확정된 주문의 접수는 시한 초과 409, 세 경우 모두 `refund` 0건 |
| AC-ESCROW-DISPUTE-006 | `dispute OPEN` 1건이 붙은 `order DISPUTED` 1건 | 접수 후 임의의 긴 시간이 흐르도록 두고 그동안 판매자가 정산을, 구매자가 환불을 각각 요청 | 기한 경과만으로 `dispute`가 `RESOLVED`가 되거나 `resolution`이 채워지는 동작 0건, `settlement`·`refund` 외부 이체 0건, 주문은 `DISPUTED` 유지, 두 요청 모두 409이며 관리자 승인·거절이 있어야만 상태가 움직임 |
| AC-ESCROW-DISPUTE-007 | 구매자·판매자가 모두 숨긴 거래 채팅과 이미지가 연결된 `dispute OPEN` 1건, 양측의 기존 읽음 위치 | 관리자가 채팅과 이미지를 조회하고 메모를 붙여 판정한 뒤 일반 사용자가 같은 채팅·관리자 판정 정보를 조회하고, 관리자가 다른 분쟁으로 그 이미지를 조회 | 관리자는 참여자·메시지·이미지를 조회하고 열람 감사 행이 생기지만 양측 읽음 위치는 불변, 일반 사용자의 관리자 채팅 경로는 403, 다른 분쟁의 이미지는 404, 판정 메모·판정 관리자는 관리자 상세에만 노출되고 500자 초과 메모는 422 |
| AC-ESCROW-DISPUTE-008 | 구매자 A가 서로 다른 두 주문에 차례로 접수한 분쟁 2건(하나는 `RESOLVED`)과, 분쟁을 접수한 적 없는 사용자 B | A와 B가 각각 자기 분쟁 목록을 조회 | A는 나중에 접수한 분쟁이 먼저 오는 2건을 받고 `RESOLVED` 건에는 판정 결과가 실리며, B는 빈 목록을 받고 A의 분쟁이 0건 노출. 같은 구매자의 분쟁 3건 중 2건이 같은 시각이면 `limit=2`의 1페이지와 그 `nextCursor`의 2페이지가 겹치지도 빠지지도 않고 최신순을 잇는다 |
| AC-ESCROW-AMT-001 | 단가 50,000원·2매·거래방식 `SHIPPING`으로 체결되는 매물 | 결제 승인 성공 후 매물 가격이 변경됨 | `payment`와 `order`에 단가 50,000·매수 2·배송비 3,000·총액 103,000과 거래방식이 스냅샷되고, 이후 가격 변경에도 불변 |
| AC-ESCROW-AMT-002 | 거래방식이 각각 `SHIPPING`·`PIN`·`ONSITE`·`OTHER`인 주문 4건과 배송비를 지정하려는 판매자 | 각 주문의 금액을 계산하고 판매자가 매물 등록에서 배송비 입력을 시도 | `SHIPPING` 건만 배송비 3,000원이고 나머지 3건은 0원, 판매자가 지정한 값은 어떤 주문 금액에도 반영되지 않으며 그 요청 자체는 `LIST-DELIV-002`에 따라 400 형식 오류로 거절됨 |
| AC-ESCROW-AMT-003 | 총액 103,000원인 `CONFIRMED` 주문 | 정산액을 계산하고 주문·정산 화면을 조회 | 수수료 컬럼과 수수료 표시 항목이 스키마·응답 어디에도 없고, 정산액에서 차감되는 수수료와 카드 수수료가 0건 |
| AC-ESCROW-AMT-004 | 상품금액 100,000원 + 배송비 3,000원으로 결제된 주문 | 구매확정으로 정산이 요청되고, 별도의 동일 조건 주문이 판매자 취소로 환불됨 | 정산액 103,000원이 판매자 인증 계좌 이체로 기록되고, 환불액도 103,000원 전액이 원 결제의 카드 취소로 기록 |
| AC-ESCROW-FLOW-001 | 같은 공연·같은 금액의 자동구매 주문 1건과 수동구매 주문 1건 | 두 주문에 티켓 전송 표시, 분쟁 접수, 자동확정을 각각 동일하게 시도 | 두 주문이 같은 전이와 같은 시한을 따르고, 유일한 차이는 `order.agent_id`가 non-null / NULL이라는 점뿐 |
| AC-ESCROW-FLOW-002 | `order REFUND_PENDING`과 `refund REQUESTED` 1건 | 외부 이체가 아직 확정되지 않은 상태에서 주문을 조회하고, 이후 이체가 성공 | 확정 전에는 `order REFUND_PENDING` 유지이고 종결 상태 표시 없음, 이체 성공 후에만 원인에 따라 `CANCELLED` 또는 `REFUNDED`로 종결 (종결 매핑은 AP-ORDER-007) |
| AC-ESCROW-FLOW-003 | 티켓을 실제로 수령했지만 구매확정을 누르지 않은 구매자 | 공연 시작 +24시간까지 대기 | 플랫폼이 수령 사실을 자동 감지해 확정하는 동작이 0건이고, 주문은 자동확정 시각까지 `PAID` 또는 `TICKET_SENT`에 머무름 |
| AC-ESCROW-PT-001 | 총액 100,000원 주문과 활성 결제수단을 가진 판매자 | 판매자가 티켓 전송 전 취소를 요청 | 환불(카드 취소) 100,000원이 즉시 실행되고, 별도로 페널티 청구 10,000원이 판매자 카드로 시도됨. 환불은 페널티 청구 결과를 기다리지 않고 먼저 완료됨. 취소하기 전에 마지막 카드 해지를 요청했다면 409이고 카드는 `ACTIVE` 그대로 |
| AC-ESCROW-PT-002 | 판매자 카드가 한도 초과로 페널티 청구가 실패하는 취소 건 | 청구 시도 후 재시도, 그래도 판별 불가 | 환불은 이미 완료된 채 불변, 페널티 청구는 같은 `provider_idempotency_key`로 재시도 후 `REVIEW_REQUIRED`로 전환. 구매자 포인트 적립 0건. 이후 관리자가 성공으로 확정하면 새 청구 없이 `SUCCEEDED`와 포인트 적립 1건, 실패로 확정하면 `FAILED`와 적립 0건 |
| AC-ESCROW-PT-003 | 페널티 청구가 즉시 성공하는 건과, 재시도 끝에 나중에 성공하는 건 | 각 청구가 `SUCCEEDED`로 확정됨 | 두 건 모두 확정되는 그 트랜잭션에서 구매자에게 청구액 전액(10,000원)이 `point_transaction`(`PENALTY_COMPENSATION`)으로 적립되고 `user.point_balance`가 갱신됨 |
| AC-ESCROW-PT-004 | 총액 213,000원 주문의 분쟁 셋 — 사유 `TICKET_NOT_DELIVERED`, `FALSE_ADJACENCY`, `OTHER` | 각각 관리자가 `BUYER_WON`으로 판정 | `TICKET_NOT_DELIVERED`는 같은 트랜잭션에 `cancellation_penalty` 21,300원(`REQUESTED`)이 생기고 판정 응답 `penalty`와 판매자 판정 알림에 그 금액이 실림. `FALSE_ADJACENCY`는 판매 정지(위반 누적에 따른 7일·30일·영구)만 적용되고 `cancellation_penalty` 0건. `OTHER`는 둘 다 0건. `SELLER_WON`은 사유와 무관하게 0건 |
| AC-ESCROW-PT-005 | 보유 포인트 5,000원인 구매자와 총액 50,000원 매물, 그리고 보유 포인트 60,000원인 구매자와 총액 50,000원 매물 | 각각 `pointsUsed`로 5,000원과 50,000원을 실어 구매를 요청한 뒤, 두 주문 모두 판매자 취소로 환불됨 | 첫 요청은 카드 청구 45,000원(토스 승인 호출 있음), 둘째 요청은 카드 청구 0원(토스 승인 호출 없음, 포인트만으로 확정). 두 주문 모두 환불되면 사용한 포인트(5,000원·50,000원)가 각각 그대로 복원됨. 첫 요청의 결제가 아직 확인 중이면 같은 5,000원을 실은 다른 매물 구매는 422 `POINTS_INSUFFICIENT`이고 토스 승인 호출 0회 |

## 11. 미결 사항

원본 설계 문서에 명시적 근거가 없어 이 문서에서 확정한 가정이다.

1. **자동확정 기준 시각**: 설계 §11.1의 "공연 시작"을 주문이 지목하는 회차(`performance_session`)의 시작시각으로 해석했다. 매물은 하나의 회차를 지목하므로 주문 단위로 기준 시각이 유일하게 정해진다. 회차 행은 어떤 카탈로그 작업으로도 삭제되지 않으므로(`PERF-SESSION-006`) 이미 확정된 주문의 기준 시각이 사후에 사라지지 않는다.
2. **자동확정 스캔 주기**: 자동확정 스케줄러는 1분 주기로 대상 주문을 스캔한다. 자동확정은 기한이 일 단위라 1분보다 촘촘할 이유가 없다. (더치 틱도 처음에는 1분이었으나 자동구매 매칭 지연을 줄이려고 10초로 내렸다 — 두 주기는 더 이상 같지 않다.)
3. **주문당 `OPEN` 분쟁 1건 제한**: 설계 §11.3은 분쟁 개수를 언급하지 않는다. 심사 결과가 승인·거절 두 갈래뿐이고 주문 하나의 결말도 하나이므로 동시에 열린 분쟁을 하나로 제한했다.
4. **증빙 이미지 허용 MIME 타입**: 가정이 아니라 이미 확정된 규칙의 적용이다. 설계 §13.1과 `OFFER-CHAT-005`가 이미지 첨부를 JPEG와 PNG로 고정했고, 분쟁 증빙도 같은 로컬 디스크 저장 경로를 쓰므로 같은 허용 목록(`image/jpeg`, `image/png`)을 그대로 적용한다.
5. **더치 매물 구매 요청의 화면 단가 대조(`ESCROW-BUY-001`)**: 설계 문서에 없는 규칙을 이 문서가 만들었다. 더치 단가는 시간의 함수라 사용자가 본 가격과 체결 직전 계산값이 다를 수 있는데, 원본은 그 불일치를 어떻게 다룰지 적지 않았다. 구매 요청에 화면 단가를 실어 불일치 시 승인 전에 값 검증 실패로 거부하는 것으로 확정했다. 근거: 사용자가 보지 않은 가격으로 카드가 승인되는 것이 데모에서 가장 나쁜 결말이고, 대조는 요청 필드 하나로 끝난다.
6. **여덟 번째 화살표 `CONFIRMED → DISPUTED`와 정산 이체 지연(`ESCROW-STATE-006`·`ESCROW-STATE-009`)**: 설계 §11.2의 상태 다이어그램에는 화살표가 일곱 개뿐이고 `CONFIRMED`는 종결이다. 이 문서는 여덟 번째 화살표를 더했다. 근거: 원본의 일곱 화살표는 구매확정이 **구매자가 티켓을 실제로 써 본 뒤에** 일어난다는 전제 위에 서 있는데, `PIN`과 `SHIPPING` 거래는 그 전제를 깬다 — PIN과 택배는 공연 며칠 전에 도착하므로 구매자는 티켓을 쓰기 한참 전에 확정 버튼을 누를 수 있고, 그러고 나서 현장에서 입장을 거절당하면 원본 모델에서는 구제 경로가 전혀 없다. 확정을 막는 대신(구매자가 정산을 앞당겨 주고 싶어 누르는 버튼을 없앨 이유가 없다) 확정이 보호 기간을 줄이지 않게 했다. 그래서 분쟁 가능 기한은 확정 여부와 무관하게 공연 시작 +24시간 하나로 유지되고, 그 기한이 실효를 가지도록 정산 외부 이체도 같은 시각까지 미룬다. AP-ORDER-002의 원자성과 AP-ORDER-003의 자동확정 시한, AP-ORDER-004의 이체 규칙은 어느 것도 바꾸지 않았다.
7. **증빙 영상의 포맷·길이·용량(`ESCROW-DISPUTE-003`)**: 설계 문서는 증빙에 대해 이미지 3장·5MB만 정하고 영상은 언급하지 않는다. 영상 1개, MP4(H.264), 30초 이하, 20MB 이하, 서버 재인코딩 없음으로 확정했다. 허용하는 이유는 현장 입장 거부처럼 정지 이미지로는 입증하기 어려운 상황이 실제 사기 유형에서 반복되기 때문이고, 하나·짧게·한 포맷으로 묶은 이유는 앱 서버 1대의 로컬 디스크에 그대로 저장하고 변환 없이 재생만 하기 위해서다. MP4/H.264는 모바일 카메라 기본 산출 포맷이자 브라우저 기본 재생 포맷이라 이 조합에서 변환이 필요 없는 유일한 선택이다.
