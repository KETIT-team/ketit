# 토스페이먼츠 카드결제 연동 계약

> 근거: 토스페이먼츠 개발자센터 공식 문서(https://docs.tosspayments.com/guides/v2/billing, /guides/v2/billing/integration-api, /guides/v2/cancel-payment, /en/webhooks, /resources/faq). 확인일: 2026-09-01.
> 이 문서는 `ssafy-card-payment-contract.md`가 원래 다루던 **카드 결제·정기결제 부분**(자동결제 카드 등록·자동구매 승인·수동구매/가격제안 결제·카드결제 취소·정기결제 서비스 관리)을 대체한다. `ssafy-card-payment-contract.md`는 그 부분을 들어내고 지금은 **계좌 이체·1원 인증만** 다룬다 — 이 문서가 다루지 않는 부분이다. 토스페이먼츠는 카드에서 걷어 가맹점(GETIT 플랫폼) 정산계좌로 넣어주는 역할만 하고, 플랫폼이 판매자에게 나눠주는 정산·환불 지급은 여전히 플랫폼의 책임이라 계좌 이체로 남는다.

## 왜 바꿨는가

SSAFY 교육용 금융망은 응답 유실 시 **결과를 알 수 없는 상태(UNKNOWN)**가 근본적으로 생기고, 그걸 판별하려고 `financial_operation` 마커·조회 기반 대사(`inquireSubscriptionHistory` 등)·실패 시 `REVIEW_REQUIRED` 에스컬레이션이라는 복잡한 장치를 이 프로젝트 전체에 깔아야 했다. 토스페이먼츠는 **모든 POST 요청에 `Idempotency-Key` 헤더로 진짜 멱등성을 보장**한다 — 같은 키로 재요청하면 서버가 처리 여부와 무관하게 저장된 원 응답을 그대로 반환한다(최대 300자, 15일 유효). 타임아웃·네트워크 오류가 나도 **같은 키로 재시도만 하면** 원 결과를 확정적으로 받을 수 있으므로, SSAFY용으로 설계한 조회 기반 대사·`UNKNOWN`·`REVIEW_REQUIRED` 에스컬레이션 경로 대부분이 카드결제 쪽에서는 필요 없어진다.

또한 토스페이먼츠는 **자체 `paymentKey`만으로 결제 취소(환불)가 된다** — 카드 원문·CVC가 전혀 필요 없다. SSAFY는 `deleteTransaction`이 카드 원문·CVC를 요구해서 못 썼고(그래서 환불을 계좌 이체로 재설계했었다), 토스페이먼츠에서는 이 제약 자체가 없으므로 **구매자 환불은 카드 취소로 되돌린다.**

## 검증 대상 API

| # | API | 엔드포인트 | GETIT 용도 |
|---|---|---|---|
| 1 | 빌링키 발급 | `POST /v1/billing/authorizations/card` | 자동결제 카드 등록(SSAFY의 2단계 등록을 대체하는 단일 호출) |
| 2 | 빌링 승인(자동청구) | `POST /v1/billing/{billingKey}` | 자동구매 카드 승인(임의 금액). **수동구매·가격제안 결제가 등록해 둔 결제수단을 지목한 경우에도 이 API를 쓴다**(AP-PAY-010) |
| 3 | 결제 승인(confirm) | `POST /v1/payments/confirm` | 수동구매·가격제안 결제 중 **위젯 경로**의 확정(프론트 위젯이 발급한 `paymentKey` 확정) |
| 4 | 결제 취소 | `POST /v1/payments/{paymentKey}/cancel` | **환불**(구매자 카드로 직접 취소) — 자동구매·수동구매·제안가 결제 모두 같은 API 하나로 통일 |
| 5 | 결제 단건 조회 | `GET /v1/payments/{paymentKey}` 또는 `GET /v1/payments/orders/{orderId}` | 보조 대사 수단(1차 수단은 `Idempotency-Key` 재생) |
| 6 | 빌링키 삭제 | `POST /v1/billing/{billingKey}/... ` (빌링키 삭제 API) | 결제수단 해지 |

## 인증·공통 헤더

- 인증은 `Authorization: Basic base64(시크릿키:)` 헤더 하나다. **다만 시크릿키가 둘이다** — 아래 "키가 둘이다" 절을 먼저 읽는다. SSAFY의 `apiKey`+`userKey`+기관코드 조합과 달리 사용자 식별은 GETIT이 정하는 `customerKey`(문자열, 우리 쪽 `user.id` 등을 매핑)로 요청 본문에 싣는다.
- 멱등성이 필요한 모든 POST 요청에 `Idempotency-Key` 헤더를 싣는다. GETIT은 이미 자체 `Idempotency-Key`(REST 컨벤션 §6.2)를 쓰고 있으므로, **내부 API의 `Idempotency-Key`를 토스 쪽 호출에도 그대로 전달**해 두 계층의 멱등 범위를 일치시킨다.
- 테스트 환경은 회원가입만으로 즉시 발급되는 테스트 시크릿키로 쓸 수 있다(전자결제 계약 불필요). 라이브 전환 시에만 심사·계약이 필요하며, **자동결제(빌링)는 라이브 전환 시 별도 리스크 검토·추가 계약이 필요**하다(테스트 환경에는 적용되지 않는다).

## 키가 둘이다 — 빌링 상점과 위젯 상점 (2026-09-12 실측)

**토스는 연동 방식별로 상점이 갈리고 한 키로 두 경로를 다 쓸 수 없다.** 시크릿키 하나만 들고 있던 동안 수동구매·가격제안 결제창을 아예 띄울 수 없었다.

| 경로 | 필요한 키 | 확인된 동작 |
|---|---|---|
| 자동구매(빌링 승인·카드 등록) | **API 개별 연동 키** `test_ck_`/`test_sk_` | 빌링키 발급 200, 승인 200 `DONE`, 취소 200 `CANCELED` |
| 수동구매·가격제안 결제(결제위젯) | **주문서형·결제창형 키** `test_gck_`/`test_gsk_` | API 키로 위젯을 띄우면 거절: "주문서형, 결제창형 연동 키의 클라이언트 키로 SDK를 연동해주세요. API 개별 연동 키는 지원하지 않습니다." |
| 위젯 키로 빌링 API 호출 | — | `404 NOT_FOUND_MERCHANT` — 위젯 키에는 빌링 API가 없다 |

어느 상점으로 부를지는 **`payment.payment_method_id`가 정한다.** 있으면 빌링키로 승인했다는 뜻이고(`TRACE-AP-PAY-010`) 없으면 위젯이 그 자리에서 받았다는 뜻이다. 새 컬럼도 마이그레이션도 필요 없다.

**`agent_id`로 가르면 안 된다.** 등록해 둔 카드를 지목한 *수동*구매는 `agent_id`가 없는데도 빌링키로 `approve`를 타므로 빌링 상점에서 난다(`AP-PAY-010`). `agent_id` 기준이면 그 결제의 환불이 위젯 상점을 찾아가 "그런 결제 없음"으로 실패한다 — 2026-09-12 실측으로 걸렸다. `approve`는 언제나 빌링 상점, `confirm`은 언제나 위젯 상점이므로 인자가 없고, **`cancel`과 `lookupByOrderId`만 원 결제를 만든 상점을 인자로 받는다** — 다른 상점에서 부르면 그 결제가 없다.

### 위젯 키의 출처와 그 대가

우리 상점의 위젯 키는 **전자결제 신청(사업자등록번호) 후에만** 발급된다. 학생 프로젝트는 신청 대상이 아니므로, 위젯 경로는 토스 문서에 공개된 **문서 상점 테스트 키**(`test_gck_docs_…` / `test_gsk_docs_…`)를 쓴다. 토스 문서가 명시한 방식이다.

**공개 키이므로 그 상점의 테스트 결제 내역은 누구나 조회·취소할 수 있다.** 개발·시연 전용이며 라이브 전환 시 반드시 자기 상점 키로 교체한다.

대가가 하나 더 있다. **문서 상점은 `GET /v1/payments/orders/{orderId}`를 지원하지 않는다** — 유효한 키로 불러도 `404 NOT_FOUND_MERCHANT`가 온다(2026-09-12 실측). 그래서 위젯 결제의 대사 2차 수단이 사실상 없다.

그래서 이 404를 "승인된 적 없음"으로 읽지 않는다. 상점을 잘못 골랐다는 뜻일 뿐 결제의 성패에 대해 아무것도 말하지 않는다. 아래 "오류 코드 분류"가 실패로 인정하는 코드에 없으므로 `UNKNOWN`이 되고, 이런 결제는 관리자가 확인한다.

같은 이유로 **거절 판정이 아닌 4xx**도 `UNKNOWN`이다(2026-11-25, 토스 오류 코드 문서 확인). `ALREADY_PROCESSING_REQUEST`(400 "이미 처리중인 요청입니다"), `ALREADY_PROCESSED_PAYMENT`(400), `DUPLICATED_ORDER_ID`(400), `PROVIDER_ERROR`(400 "일시적인 오류"), `CARD_PROCESSING_ERROR`(400 "카드사에서 오류"), `FORBIDDEN_CONSECUTIVE_REQUEST`(403 "반복적인 요청"), `ALREADY_CANCELED_PAYMENT`(400), 그리고 상태코드 409·429다. 첫째가 가장 위험하다 — 토스가 느린 구간에 대사가 같은 멱등키로 재전송하면 원 요청이 아직 도는 중이라 이 응답이 오는데, `FAILED`로 적으면 매물이 풀린 뒤 원 승인이 끝나 돈만 빠져나간다. 이 코드들은 아래 "오류 코드 분류"의 실패 코드에 없으므로 따로 예외를 두지 않아도 `UNKNOWN`이 된다 — 구현은 §4.3의 허용 목록 방식("문서화된 거절 코드만 `FAILED`", `TossDeclineCodes`)이다.

### 테스트 카드번호

카드번호는 BIN(앞 6\~8자리)이 유효한 **국내** 카드사 번호여야 승인까지 통과한다. `4330…`·`4111…` 같은 해외 테스트 번호는 빌링키는 발급되지만 승인이 `NOT_SUPPORTED_CARD_TYPE`으로 거절된다. 테스트에 쓸 번호는 `5327501112345675`다 — BIN은 그대로 두고 마지막 체크 자리만 Luhn에 맞췄다. 토스 문서가 적은 `5327501112345678`은 체크섬이 맞지 않아 우리 등록 검증(`CARD_NUMBER_INVALID`)에서 걸린다. **빌링키가 발급된다는 것이 승인된다는 뜻이 아니다.** 그래서 형식·체크섬·유효기간은 제공자에 묻기 전에 우리가 보고, 발급 응답의 `card.issuerCode`가 해외 카드사(`4V` VISA·`4M` 마스터·`7A` AMEX·`6D` 다이너스·`4J` JCB·`3C` 유니온페이)면 빌링키를 삭제하고 등록을 거절한다. 그 판정을 결제 시점까지 미루면 사용자가 매물을 놓친다.

## 빌링키 발급 (자동결제 카드 등록)

`POST /v1/billing/authorizations/card` — 요청: `customerKey`(Y), `cardNumber`(Y), `cardExpirationYear`/`cardExpirationMonth`(Y), `cardPassword`(카드 비밀번호 앞 2자리, Y), `customerIdentityNumber`(생년월일 6자리 또는 사업자등록번호 10자리 중 하나, Y).

응답은 `Billing` 객체다. 우리가 읽는 값은 `billingKey`와 `card` 객체 안의 셋이다(확인일 2026-09-14).

| 필드 | 값 | 우리 쪽 보관 위치 |
|---|---|---|
| `billingKey` | 자동결제 승인에 쓰는 값 | `payment_method.billing_key`(비노출) |
| `card.number` | 마스킹 카드번호 | `payment_method.masked_number` |
| `card.issuerCode` | 카드 발급사 코드. 두 자리이나 **숫자라는 보장은 없다** — 우리카드(우리 매입)는 `W1`이다 | `payment_method.issuer_code` |
| `card.cardType` | `신용`·`체크`·`기프트` 중 하나. **한글이다** | `payment_method.card_type` |

`card.acquirerCode`(매입사)와 `card.ownerType`(개인·법인)은 읽지 않는다 — 화면에도 규칙에도 쓰이지 않는다.

**`cardCompany`·`cardNumber`는 보지 않는다.** 토스 버전 2024-06-01부터 응답에서 빠졌고 `card.issuerCode`·`card.number`가 그 자리를 대신한다.

발급사 코드의 값 목록 정본은 토스 기관 코드 문서(`https://docs.tosspayments.com/codes/org-codes`)다. 우리 문서에 목록을 베껴 두지 않는다 — 제공자가 늘리면 갈라진다. 화면 표시용 이름·로고 매핑은 프론트엔드에 있으며(`frontend/src/features/my/paymentMethod.ts`) **표시 전용이라 허용값을 정하지 않는다**. 목록에 없는 코드도 정상으로 받아 코드 원문으로 그린다.

- **단일 호출로 끝난다.** SSAFY처럼 "서비스 생성 → 구독 등록" 두 단계를 거칠 필요가 없다 — `payment_method.subscription_service_id`/`subscription_service_name`에 해당하는 컬럼과 그 복구 경로(`inquireSubscriptionService`) 자체가 필요 없어진다.
- 실패하면 명확한 에러코드로 응답한다(카드 정보 불일치, 한도 초과 등). 모호한 응답이 원천적으로 적다 — 그래도 네트워크 타임아웃은 발생할 수 있으므로 `Idempotency-Key`로 재시도해 원 결과를 재생한다.

## 빌링 승인 (자동구매 카드 승인)

`POST /v1/billing/{billingKey}` — 요청: `customerKey`(Y), `amount`(Y, **요청마다 임의 KRW 금액 지정**), `orderId`(Y, GETIT이 채번하는 유일 주문 식별자), `orderName`(Y). 응답: `paymentKey`, `status`(`DONE` 등), `approvedAt`, `totalAmount`.

- **응답이 그 자리에서 승인 결과를 확정한다.** SSAFY의 `paySubscriptionNow`처럼 별도 "취소 대상 식별자 없음" 문제가 없다 — 응답의 `paymentKey`가 곧 이 결제의 영구 식별자이자 취소 시 쓸 키다.
- 유실 복구는 `Idempotency-Key` 재시도가 1차 수단이다. 그래도 판별이 안 되는 극단적 경우엔 `GET /v1/payments/orders/{orderId}`로 상태를 조회해 확정할 수 있다(카드 원문 불필요, `orderId`만 있으면 됨) — SSAFY의 `inquireSubscriptionHistory`(구독·결제일·금액 스냅샷 비교라는 간접적 방법)보다 훨씬 직접적이다.

## 결제 승인 (수동구매·가격제안 결제의 위젯 경로)

수동구매·가격제안 결제는 **제공자 호출이 두 갈래다.** 구매자가 등록해 둔 결제수단을 지목하면 위의 빌링 승인(`POST /v1/billing/{billingKey}`)으로 가고, 지목하지 않은 경우에만 이 절의 결제 승인으로 온다. 경로 구분의 정본은 AP-PAY-010이다.

- **빌링키는 정기결제용으로 발급받는 값이다.** 일회성 구매를 그 키로 승인하는 것은 테스트 환경에서 그대로 동작한다. 다만 위 "인증·공통 헤더" 절이 적은 대로 **자동결제(빌링)는 라이브 전환 시 별도 리스크 검토·추가 계약 대상**이므로, 실서비스라면 심사에서 용도를 일회성 구매까지 포함해 신고해야 한다. 이 프로젝트는 테스트 환경만 쓰므로 그대로 간다.
- **등록 카드 경로도 서버가 카드 원문·CVC를 받지 않는다.** 아래 진술은 두 경로 모두에 그대로 참이며, 등록 카드 경로가 쓰는 것은 발급 시점에 받아 둔 `billingKey` 하나뿐이다.

프론트엔드가 토스페이먼츠 결제위젯으로 카드 인증을 마치면 브라우저가 `paymentKey`·`orderId`·`amount`를 받아 서버로 전달한다. 서버는 그 값을 그대로 실어 `POST /v1/payments/confirm`을 호출해 승인을 확정한다.

- **서버는 카드 원문·CVC를 절대 받지 않는다** — SSAFY 시절엔 GETIT 서버가 `cardNo`+`cvc`를 직접 받아 그대로 전달했지만(§API 요청 본문), 토스페이먼츠는 카드 정보 입력 자체를 프론트 위젯이 처리하고 서버는 위젯이 발급한 결과 키만 받는다. **PATCH 대상은 이 프로젝트의 프론트엔드 결제 화면이며, 지금은 목데이터 단계라 당장 영향은 없다.**
- `orderId`는 위젯 호출 **전에** 정해져 있어야 한다(토스 쪽이 만들어주지 않으며, `confirm`은 위젯이 쓴 값과 일치할 때만 승인한다). 서버가 나중에 채번할 수 없으므로 **프론트가 만든 `Idempotency-Key`를 그대로 `orderId`로 쓴다** — 위 "인증·공통 헤더" 절이 정한 "내부 멱등키를 토스 호출에 그대로 전달한다"의 연장이다. 제약은 6–64자, 영문·숫자·`-`·`_`이며 UUID v4가 이를 만족한다. 정본 서술은 `docs/api/trade-api.md` §4다.
- 유실 복구는 `GET /v1/payments/orders/{orderId}` 조회로 한다. `paymentKey`는 승인 응답을 받은 뒤에만 저장하므로 응답을 잃으면 같은 요청을 다시 보낼 수 없다. SSAFY 시절의 "서버 측 조회 복구 수단이 없어 곧바로 `REVIEW_REQUIRED`" 규칙(구 `AP-PAY-005`~`007`)은 이 전환으로 대부분 불필요해진다.

## 결제 취소 (환불)

`POST /v1/payments/{paymentKey}/cancel` — 요청: `cancelReason`(Y, 사용자에게 보일 문구 아님, 내부 사유), `cancelAmount`(N, 미입력 시 전액 취소). 응답: 취소 결과가 담긴 `cancels[]` 배열, 각 항목에 `transactionKey`.

- **카드 원문·CVC가 전혀 필요 없다** — `paymentKey` 하나로 끝난다. 자동구매(빌링 승인)·수동구매·제안가 결제 셋 다 승인 시점에 받은 `paymentKey`를 그대로 쓰므로 환불 경로가 하나로 통일된다.
- 판매자 취소(`SELLER_CANCEL`)·분쟁 판정(`DISPUTE_BUYER_WON`)·승인 후 로컬 확정 실패 보상(`APPROVAL_COMPENSATION`) 세 경우 모두 이 API 하나로 처리한다. GETIT은 항상 전액 취소만 쓰므로(`cancelAmount` 생략) 부분취소의 결제수단별 제약(가상계좌 미입금 등)은 해당하지 않는다.
- 카드사·결제수단에 따라 승인 후 일정 기간(예: 매입 마감)이 지나면 취소가 거절되는 정책이 있을 수 있다(원문에 구체 일수는 명시돼 있지 않음 — **원문 미확인, 구현 전 검증 필요**). 거절되면 `refund`는 `REVIEW_REQUIRED`가 되고 관리자가 확정한다(`AP-ORDER-008`).
- 유실 복구는 `Idempotency-Key` 재시도. 이 취소 요청 자체에도 새 `Idempotency-Key`를 실어 중복 취소를 막는다.

## 오류 코드 분류 — 4xx를 전부 거절로 읽지 않는다

`docs/api/trade-api.md` §4.3은 "문서화된 업무 거절 코드"만 `FAILED`로 본다. 그 목록이 여기다. 출처는 `https://docs.tosspayments.com/reference/error-codes`(2026-12-17 확인)이고, 구현은 `com.getit.billing.TossDeclineCodes`다.

**상태코드만으로는 거절인지 알 수 없다.** 토스는 이미 승인된 결제(`400 ALREADY_PROCESSED_PAYMENT`)와 같은 요청이 처리 중인 경우(`409 IDEMPOTENT_REQUEST_PROCESSING`)도 4xx로 준다. 그래서 막을 코드가 아니라 믿을 코드를 적고, 목록에 없으면 `UNKNOWN`이다.

| 호출 | `FAILED`로 인정하는 코드 |
|---|---|
| 승인·확정 — 카드 문제 | `INVALID_REJECT_CARD` `INVALID_CARD_EXPIRATION` `INVALID_STOPPED_CARD` `INVALID_CARD_LOST_OR_STOLEN` `INVALID_CARD_NUMBER` `NOT_SUPPORTED_CARD_TYPE` `NOT_REGISTERED_CARD_COMPANY` |
| 승인·확정 — 카드사·은행 거절 | `REJECT_CARD_PAYMENT` `REJECT_CARD_COMPANY` `REJECT_ACCOUNT_PAYMENT` `REJECT_TOSSPAY_INVALID_ACCOUNT` `RESTRICTED_TRANSFER_ACCOUNT` `INVALID_ACCOUNT_INFO_RE_REGISTER` `INVALID_PASSWORD` `KYC_BLOCKED` `FDS_ERROR` `NOT_AVAILABLE_PAYMENT` `NOT_AVAILABLE_BANK` |
| 승인·확정 — 한도 | `EXCEED_MAX_DAILY_PAYMENT_COUNT` `EXCEED_MAX_PAYMENT_AMOUNT` `EXCEED_MAX_MONTHLY_PAYMENT_AMOUNT` `EXCEED_MAX_ONE_DAY_AMOUNT` `EXCEED_MAX_ONE_DAY_WITHDRAW_AMOUNT` `EXCEED_MAX_ONE_TIME_WITHDRAW_AMOUNT` `EXCEED_MAX_AMOUNT` `EXCEED_MAX_AUTH_COUNT` `BELOW_MINIMUM_AMOUNT` |
| 승인·확정 — 할부·포인트 | `EXCEED_MAX_CARD_INSTALLMENT_PLAN` `INVALID_CARD_INSTALLMENT_PLAN` `NOT_SUPPORTED_INSTALLMENT_PLAN_CARD_OR_MERCHANT` `NOT_SUPPORTED_MONTHLY_INSTALLMENT_PLAN` `NOT_ALLOWED_POINT_USE` |
| 승인·확정 — 인증 없음·만료 | `NOT_FOUND_PAYMENT_SESSION` `INVALID_BILL_KEY_REQUEST` `NOT_MATCHES_CUSTOMER_KEY` |
| 취소 | `NOT_CANCELABLE_PAYMENT` `NOT_CANCELABLE_AMOUNT` `NOT_CANCELABLE_PAYMENT_FOR_DORMANT_USER` `EXCEED_MAX_REFUND_DUE` `EXCEED_CANCEL_LIMIT` `REFUND_REJECTED` |
| 주문 조회 | `NOT_FOUND_PAYMENT` |

- `ALREADY_CANCELED_PAYMENT`·`ALREADY_REFUND_PAYMENT`는 취소 거절이 아니다. 돈이 이미 돌아갔다는 뜻이라 관리자가 확인한다.
- 키나 설정이 틀린 응답(`UNAUTHORIZED_KEY`·`INVALID_API_KEY`·`NOT_FOUND_MERCHANT` 등)은 결제에 대한 판정이 아니므로 `UNKNOWN`이다.
- 조회 결과의 `status`는 `DONE`이면 성공, `ABORTED`(승인 실패)·`EXPIRED`(인증 후 만료)면 실패다. `CANCELED`·`IN_PROGRESS` 등 나머지는 `UNKNOWN`이다.

## 빌링키 삭제 (결제수단 해지)

토스페이먼츠는 빌링키 삭제 API를 제공한다(더 이상 쓰지 않을 빌링키를 명시적으로 폐기). 삭제하지 않고 그냥 안 쓰는 것도 가능하지만, GETIT은 해지 요청 시 명시적으로 삭제를 호출해 감사 흔적을 남긴다.

- SSAFY의 `cancelSubscription`과 달리 "이미 해지됨" 재호출 안전성 여부는 **원문 미확인 — 구현 전 검증 필요**. 우선은 `payment_method.status`를 `REVOKED`로 먼저 커밋한 뒤 삭제 호출을 시도하고, 실패해도 GETIT 쪽 상태는 이미 `REVOKED`이므로 사용자 관점의 해지는 성립한다(제공자 쪽 빌링키 잔존은 감사팀이 별도 정리).

## GETIT 매핑

| GETIT 동작 | 제공자 API | 저장 식별자 | 유실 복구 경로 |
|---|---|---|---|
| 자동결제 카드 등록 | `POST /v1/billing/authorizations/card` | `payment_method.billing_key` ← `billingKey` | `Idempotency-Key` 재생(1차). 단일 호출이라 SSAFY식 2단계 복구 자체가 불필요 |
| 자동구매 승인 | `POST /v1/billing/{billingKey}` | `payment.provider_payment_key` ← `paymentKey` | `Idempotency-Key` 재생(1차), `GET /v1/payments/orders/{orderId}` 조회(보조) |
| 수동구매·가격제안 승인 | `POST /v1/payments/confirm` | `payment.provider_payment_key` ← `paymentKey` | 위와 동일 |
| 환불(판매자취소·분쟁승소·승인보상) | `POST /v1/payments/{paymentKey}/cancel` | `refund.provider_payment_key`(원 결제의 `paymentKey`를 그대로 참조) | `Idempotency-Key` 재생 |
| 결제수단 해지 | 빌링키 삭제 API | `payment_method.billing_key` | GETIT 쪽 `REVOKED` 선기록으로 사용자 관점 해지는 항상 성립 |
| 판매자 정산 | (변경 없음) `updateDemandDepositAccountTransfer` — SSAFY 금융망 | `settlement.provider_request_id` | SSAFY 계약 그대로(`ssafy-card-payment-contract.md` 정산·계좌 API 계약 절 참조) |
| 판매자 계좌 인증(1원 인증) | (변경 없음) `openAccountAuth`/`checkAuthCode` — SSAFY 금융망 | `linked_account` | SSAFY 계약 그대로 |

환불 행의 상점은 **원 결제가 난 상점을 따라간다.** 자동구매 주문의 환불은 빌링 상점 키로, 수동구매·제안 주문의 환불은 위젯 상점 키로 취소된다.

## Capability verdict

CAP-T01 빌링키 발급이 재사용 가능한 `billingKey`를 단일 호출로 반환한다(SSAFY의 2단계 대비 단순) — PASS
CAP-T02 빌링 승인 API가 요청별 임의 KRW 금액을 지정할 수 있다 — PASS
CAP-T03 `Idempotency-Key`가 진짜 응답 재생을 보장해(15일 유효) 조회 기반 대사 없이도 유실 응답을 결정적으로 복구할 수 있다 — PASS(SSAFY 대비 강화)
CAP-T04 결제 취소가 `paymentKey`만으로 되며 카드 원문·CVC가 필요 없다 — 환불을 계좌 이체 대신 카드 취소로 되돌릴 수 있다 — PASS
CAP-T05 결제 단건/주문별 조회 API가 있어 극단적 상황의 보조 대사가 가능하다 — PASS
CAP-T06 빌링키 삭제 API가 있다 — PASS(재호출 안전성은 **원문 미확인**)
CAP-T07 테스트 환경은 사업자등록·전자결제 계약 없이 즉시 사용 가능하다(회원가입만 필요) — **PARTIAL**(2026-09-12 정정). 빌링 경로는 그대로 PASS다. 그러나 **결제위젯 경로의 우리 상점 키는 전자결제 신청 후에만 발급되므로 회원가입만으로는 얻을 수 없다** — 문서 상점 테스트 키로 우회한다("키가 둘이다" 절). 자동결제(빌링)의 라이브 전환에 별도 리스크 검토·계약이 필요하다는 것은 종전대로 참고사항이다

### 판정

VERDICT: PASS — 카드결제 경계를 토스페이먼츠로 교체해 진행한다. **구현 전 검증 필요 항목**: (1) 결제 취소의 매입마감 후 거절 정책과 정확한 기한, (2) 빌링키 삭제 API의 재호출(이미 삭제된 빌링키 재삭제) 안전성. 두 항목 모두 사용자 응답에 영향은 없고(GETIT 쪽 상태는 항상 먼저 확정) 감사 로그 수준의 리스크이므로 구현 착수를 막지 않는다.
