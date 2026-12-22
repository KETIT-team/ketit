# SSAFY 금융망 연동 계약 — 계좌 이체·1원 인증

> 근거 문서: 공식 SSAFY 금융망 API 명세 (https://project.ssafy.com/docs/ssafy-finance, 로그인 필요).
> 원문 발췌: [ssafy-api-details.md](ssafy-api-details.md), API 목록: [ssafy-api-list.md](ssafy-api-list.md). 확인일: 2026-08-26, 재확인 2026-09-02.
> 2026-09-02 재확인은 제공자가 배포한 `SSAFY_교육용_금융망_API_Inferface_예제.xlsx`(시트 173개, 인터페이스별 요청·응답 항목과 JSON 예제·에러코드)와 `SSAFY_교육용_금융망_API+플로우.pdf`(23쪽 업무흐름도) 원본을 대조한 결과다.
> **2026-09-01 개정**: 이 문서는 원래 카드결제·계좌이체·1원인증을 전부 다뤘다. 카드결제 부분(정기결제 등록·즉시결제·이력조회·카드결제·카드결제취소·정기결제 서비스 등록/조회, 원 문서의 API 1~8·13·14)은 `docs/integrations/toss-payments-contract.md`로 완전히 대체되어 이 문서에서 들어냈다 — 자동구매 승인·수동구매·가격제안 결제·환불은 이제 전부 토스페이먼츠를 쓴다. 이 문서에는 지금도 실제로 쓰는 두 가지, **판매자 정산 이체**와 **1원 계좌 인증**만 남긴다.
> **2026-09-02 개정**: 제공자 원본을 재대조해 세 가지를 고쳤다. (1) 사용자 귀속 API가 요구하는 `userKey`의 발급 경로(계정 생성·조회)가 검증 대상에서 빠져 있었다 — 제공자 업무흐름도가 앱이 사용자별 `userKey`를 발급받아 보관하는 것을 전제하므로 이 두 API를 추가한다. (2) `AC-ACC-BANK-002`가 요구하는 예금주명의 출처가 없었다 — 1원 송금·검증 응답에는 예금주명이 없고 예금주 조회 API가 정본이므로 추가한다. (3) `checkAuthCode`의 `REC.status`와 에러 `A1090`이 누락돼 있었다.

## 검증 대상 API

| # | API | URL (base: `https://finopenapi.ssafy.io/ssafy/api/v1`) | Method | GETIT 용도 | 공통 Header |
|---|---|---|---|---|---|
| 1 | 계좌 이체 | `/edu/demandDeposit/updateDemandDepositAccountTransfer` | POST | 판매자 정산 | 요구(플랫폼 `userKey`) |
| 2 | 계좌 거래 내역 조회(단건/목록) | `/edu/demandDeposit/inquireTransactionHistory`, `.../inquireTransactionHistoryList` | POST | 정산 대사 | 요구(플랫폼 `userKey`) |
| 3 | 1원 송금 | `/edu/accountAuth/openAccountAuth` | POST | 판매자 계좌 인증 | 요구(판매자 `userKey`) |
| 4 | 1원 송금 검증 | `/edu/accountAuth/checkAuthCode` | POST | 판매자 계좌 인증 | 요구(판매자 `userKey`) |
| 5 | 예금주 조회 | `/edu/demandDeposit/inquireDemandDepositAccountHolderName` | POST | `linked_account.holder_name`·`bank_code` 확보 | 요구(판매자 `userKey`) |
| 6 | 계정 생성 | `/member` | POST | 판매자 `userKey` 발급 | **없음**(`apiKey` + `userId`만) |
| 7 | 계정 조회 | `/member/search` | POST | 이미 발급된 `userKey` 회수 | **없음**(`apiKey` + `userId`만) |

6·7번은 `/edu/` 접두사가 없고 공통 `Header` 객체도 받지 않는다. 나머지 API와 요청 형태가 다르므로 클라이언트에서 별도로 다뤄야 한다.

## 인증·공통 헤더

모든 API는 POST + JSON이며 요청 `Header` 객체를 요구한다.

| 필드 | 값·형식 | 비고 |
|---|---|---|
| apiName / apiServiceCode | 엔드포인트명과 동일 | |
| transmissionDate / transmissionTime | YYYYMMDD / HHMMSS | |
| institutionCode | `00100` 고정 | |
| fintechAppNo | `001` 고정 | |
| institutionTransactionUniqueNo | 기관거래고유번호, **요청마다 항상 새로 채번** (YYYYMMDDHHMMSS+일련 6자리 또는 20자리 난수) | 중복 시 `H1007` |
| apiKey | 앱 관리자 발급 키 | 서버 보관 |
| userKey | 사용자 키 | 사용자 귀속 API만 포함 |

응답 `Header.responseCode`는 정상 시 `H0000`, 요청 Header 필드가 그대로 echo된다. 공통 에러: `H1000`~`H1010`(H1007 = 기관거래고유번호 중복, H1009 = USER_KEY 오류), `Q1000`, `Q1001`.

## 제공자 사용자 키(`userKey`) 발급과 보관

제공자 업무흐름도(`API+플로우.pdf` 2쪽)가 규정하는 순서는 아래와 같다. 원문 표현을 그대로 인용한다.

> 1. 교육생은 API KEY 발급을 통해 `apiKey`를 발급받아 개발 앱에 설정합니다.
> 2. 사용자는 앱을 접속하여 계정을 생성합니다.
> 3. 상품을 등록 또는 조회하여 계좌를 생성합니다.

흐름도는 계정 생성 응답(`userKey`)을 받은 앱이 **"사용자 정보 + `userKey` 관리"** 하는 것을 전제한다. 즉 사용자 귀속 API의 `userKey`는 플랫폼 하나로 대체할 수 있는 값이 아니라 **사용자마다 발급받아 앱이 보관하는 값**이다.

| API | 요청 | 응답 | 에러 |
|---|---|---|---|
| `POST /member` | `apiKey`, `userId`(이메일 형식, 40자) | `userId`, `username`, `institutionCode`, `userKey`(60자, 랜덤 UUID), `created`, `modified` | `E4001` 형식 오류, `E4002` **이미 존재하는 ID**, `E4004` 없는 API KEY |
| `POST /member/search` | `apiKey`, `userId` | 위와 동일 | `E4001`, `E4004` 없는 ID·없는 API KEY |

`username`은 제공자가 이메일의 `@` 앞부분에서 파생하므로 GETIT이 보내지 않는다. 두 API 모두 공통 `Header`를 받지 않는다.

**재발급이 아니라 회수다.** 같은 `userId`로 `POST /member`를 다시 부르면 `E4002`로 거부되므로, `E4002`를 받으면 `POST /member/search`로 기존 `userKey`를 가져온다. 이 두 단계 조합이 멱등하게 동작하므로 발급 경로에는 `financial_operation` 마커가 필요 없다 — 돈이 움직이지 않고, 실패해도 조회로 언제든 같은 값을 얻는다.

**플랫폼 `userKey`와 사용자 `userKey`는 쓰이는 곳이 다르다.**

| 호출 | Header `userKey` | 근거 |
|---|---|---|
| 판매자 정산 이체·정산 대사 조회 | 플랫폼 계정 | 출금 계좌가 플랫폼 계좌다. 값은 애플리케이션 설정값이며 테이블을 만들지 않는다(ERD §5) |
| 1원 송금·1원 송금 검증·예금주 조회 | 판매자 계정 | 대상 계좌가 판매자 소유다 |

## 기관거래고유번호와 중복 방지

- `institutionTransactionUniqueNo`는 클라이언트(GETIT)가 채번하며 **모든 요청에 새로운 값**을 써야 한다. 중복 값은 `H1007`로 거부된다 — 같은 번호 재전송에 의한 이중 승인 자체가 제공자 수준에서 차단된다.
- 응답 Header가 요청의 기관거래고유번호를 그대로 echo하므로 응답–요청 상관은 확정적이다. 단, **기관거래고유번호로 과거 거래를 조회하는 API는 없다** — 유실 복구는 각 도메인의 조회 API(계좌 거래 내역)로만 가능하다.
- 따라서 GETIT의 at-most-once는 제공자 same-ID replay가 아니라 애플리케이션 계약으로 달성한다. 외부 호출 전에 `provider_request_id`·기관거래고유번호·`provider_request_started_at`을 커밋한다. 마커가 이미 있으면 이체류 API를 다시 호출하지 않고 조회로만 복구한다.

## 정산·계좌 API 계약

- **계좌 이체**: 요청에 자유 텍스트 `withdrawalTransactionSummary`/`depositTransactionSummary`(255자)를 넣을 수 있고, 이 값이 거래 내역 조회의 `transactionSummary`로 그대로 조회된다. GETIT은 정산의 내부 `provider_request_id`를 summary에 기록한다. 그래서 응답이 유실돼도 플랫폼 계좌 거래 내역(기간 조회)에서 원거래를 결정적으로 찾을 수 있다. 응답 `REC[]`는 출금·입금 두 레그의 `transactionUniqueNo`를 반환한다. 실패 에러: `A1014` 잔액 부족, `A1016`/`A1017` 이체 한도 초과.
- **거래 내역 조회**: 목록(계좌+기간, `transactionSummary` 포함)과 단건(`transactionUniqueNo`)이 모두 있어 정산 대사와 재기동 복구가 성립한다.
- **1원 인증**: `openAccountAuth`(accountNo, authText) → 거래 내역에 `authText 인증코드` 형태로 표시, `checkAuthCode`(accountNo, authText, authCode)로 검증. 인증코드는 제공자가 숫자 4자리로 랜덤 생성하고 `authText`(기업명, 20자)는 GETIT이 정하는 서비스 상수다. 원화 수시입출금 상품에만 쓸 수 있다. `openAccountAuth` 응답은 `REC.transactionUniqueNo`·`REC.accountNo`뿐이고 **예금주명은 없다**. `checkAuthCode`의 에러코드가 상태를 판별해 준다: `A1086` 발급 기록 없음(원 요청 미도달), `A1087` 만료, `A1088` 코드 불일치(도달함), `A1090` 인증코드 형식 부적합. 재송금 없이 유실 복구가 가능하다.
  - **`H0000`만으로 성공을 판정하지 않는다.** `checkAuthCode`는 정상 응답(`H0000`)에도 `REC.status`가 `SUCCESS`\|`FAIL`로 갈린다. 클라이언트는 `Header.responseCode`와 `REC.status`를 함께 보고 `SUCCEEDED`\|`FAILED`를 정한다. `openAccountAuth`에는 `REC.status`가 없다.
  - `openAccountAuth`는 `bankCode`를 받지 않는다. 계좌번호(16자)만으로 대상을 지정한다.
- **예금주 조회**: `inquireDemandDepositAccountHolderName`(accountNo) → `REC`에 `bankCode`(3자)·`bankName`(20자)·`accountNo`(16자)·`userName`(예금주명, 50자)·`currency`를 반환한다. **`linked_account.holder_name`과 `bank_code`의 제공자 정본이 이 응답이다** — `AC-ACC-BANK-002`가 "`holder_name`은 금융망 응답값으로 저장되고 사용자 지정값은 반영되지 않음"을 요구하는데, 1원 송금·검증 응답에는 예금주명이 없으므로 이 API 없이는 그 인수조건을 만족할 수 없다. 돈이 움직이지 않는 조회이므로 `financial_operation` 마커 없이 호출한다.

## GETIT 매핑

| GETIT 동작 | 제공자 API | 저장 식별자 | 유실 복구 경로 |
|---|---|---|---|
| 판매자 정산 | `updateDemandDepositAccountTransfer` | `settlement.provider_request_id`(summary에 기록), `REC[].transactionUniqueNo` | `inquireTransactionHistoryList` summary 매칭 |
| 판매자 계좌 인증 | `openAccountAuth` / `checkAuthCode` | `linked_account` + `financial_operation` | `checkAuthCode` 에러코드(A1086/A1087/A1088) |
| 판매자 예금주·은행 확인 | `inquireDemandDepositAccountHolderName` | `linked_account.holder_name`·`bank_code` | 재호출(조회이므로 마커 없음) |
| 판매자 제공자 사용자 키 확보 | `POST /member` → 실패 시 `POST /member/search` | `user.ssafy_user_key` | `POST /member/search` 재조회 |

## Capability verdict

검증 결과 (각 항목의 근거 필드는 위 섹션에 인용). 번호는 최초 검증(2026-08-26, 카드결제 포함 11개 항목) 때 매긴 번호를 그대로 유지한다 — 카드결제 쪽 CAP-01~04·06~08·11은 이 문서 범위에서 빠졌으므로 제거했다.

CAP-05 기관거래고유번호는 GETIT 채번으로 영속 가능하고 응답 Header echo로 상관되며 중복은 H1007로 거부된다(단, 번호로 과거 거래를 조회하는 API는 없음) — PASS
CAP-09 계좌 이체가 거래고유번호를 반환하고, 거래 내역 목록·단건 조회와 summary 자유 텍스트로 정산 대사·유실 복구가 성립한다 — PASS(원거래를 찾았을 때만 확정한다. 못 찾은 건은 실패로 적지 않고 관리자가 확인한다, AP-ORDER-008)
CAP-10 1원 인증은 checkAuthCode 에러코드(A1086/A1087/A1088)로 송금 반복 없이 원 요청 도달 여부를 판별할 수 있다 — PASS
CAP-12 사용자 귀속 API의 userKey는 계정 생성(POST /member)으로 발급되고, 이미 발급된 경우 E4002 뒤 계정 조회(POST /member/search)로 같은 값을 회수할 수 있어 발급 경로가 멱등하다 — PASS
CAP-13 linked_account.holder_name·bank_code는 예금주 조회 응답의 userName·bankCode로 확보되므로 사용자 입력값에 의존하지 않는다(AC-ACC-BANK-002) — PASS

### 판정

판매자 정산 이체와 1원 계좌 인증에 필요한 5개 capability 전부 PASS(CAP-12·CAP-13은 2026-09-02 재확인에서 추가된 항목이며, 번호는 최초 검증에서 쓰지 않은 값을 이어 붙였다). 카드결제 관련 검증(과거 CAP-01~04·06~08·11 및 그에 따른 환불=계좌이체 설계)은 2026-09-01 토스페이먼츠 도입으로 폐기됐다 — 현재 판정은 `docs/integrations/toss-payments-contract.md`를 참조한다.

VERDICT: PASS — 판매자 정산 이체·1원 계좌 인증 구현에 그대로 쓴다.
