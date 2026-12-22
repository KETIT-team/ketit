# 매물 등록·수정·더치옥션 기능 요구사항 정의서

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` (§2.1, §4, §6, §7.1, §9.2, §10)
> 공유 계약: `docs/requirements/` 공통 어휘·형식 계약 (2026-08-27)
> 작성일: 2026-08-27 · 상태: 확정. 이 문서의 `LIST-*` ID는 ERD·API 명세·시퀀스 다이어그램이 참조하는 식별자 집합이다.

## 1. 목적과 범위

판매자가 티켓 매물을 등록·수정·삭제하는 절차, 지정석·스탠딩 좌석 모델과 연석 보증, 정가 상한 규칙, 더치옥션 가격 계산·하락 틱·홈 노출, 그리고 `listing` 행이 거치는 상태 전이 중 이 문서가 소유하는 부분을 정의한다.

이 문서는 **매물이라는 데이터가 어떻게 만들어지고 어떤 값을 가지며 언제 거래 가능해지는가**만 다룬다. 그 매물을 누가 사가는가는 다루지 않는다.

### 1.1 범위 밖 (원본 문서가 만들지 않기로 한 것 + 다른 문서가 정본인 것)

- 매칭 알고리즘·우선순위·에이전트 생명주기: `AP-MATCH-001~009`, `AP-REG-001~008`이 정본이며 여기서는 매칭을 촉발하는 매물 측 사건만 정의한다.
- 검색 필터·정렬 UI와 옵션 집계: `SRCH`가 정본이며 여기서는 낮은가격순 정렬이 의존하는 더치 가격 SQL 표현식만 정의한다.
- 가격제안 제출·수락·10분 예약: `OFFER`가 정본이다.
- `listing`의 `RESERVED` 진입과 해제: `OFFER`가 정본이며 이 문서는 `RESERVED`로 전이시키지 않는다.
- 카드 승인·주문·정산·환불과 `PAYMENT_PENDING`·`SOLD` 전이: `AP-PAY-001~010`, `ESCROW`가 정본이다.
- KOPIS 적재와 `pcseguidance` 정가 파싱 구현: `PERF`가 정본이며 여기서는 파싱 결과를 매물이 어떻게 소비하는지만 정의한다.
- 판매자 제재의 판정·누적 횟수·기간과 그로 인한 매물 측 효과: `AP-ORDER-006`이 정본이며 여기서는 그 결과인 `SUSPENDED_BY_POLICY → AVAILABLE` 재활성화 전이(`LIST-STATE-006`)와 `AVAILABLE` 복귀 경로의 판매자 상태 가드(`LIST-STATE-007`)만 정의한다.
- 제재 기간 만료로 `seller_status`가 `ACTIVE`로 돌아오는 전이: `ACC-SANCT-006`이 정본이며 여기서는 그 값을 읽는 관점만 정의한다.
- 회차 확보(생성·재사용·유일성)와 회차 시각의 검증(공연기간 안 + 미래 시각): `PERF-SESSION-003`·`PERF-SESSION-005`·`PERF-SESSION-007`이 정본이다.
- 좌석등급별 정가의 출처와 파싱 성공·실패 분기: `PERF-PRICE-004`·`PERF-PRICE-005`가 정본이며 여기서는 그 결과가 `listing.face_value`에 어떻게 앉는지만 정의한다.
- 가격 변동 이력 테이블, 더치 가격의 주기적 DB 갱신, 판매자별 배송비 설정, 부분 판매. 원본 문서가 만들지 않기로 한 것이다.

### 1.2 요구사항 매니페스트

아래 표가 규범(normative) 원본이다. 각 ID는 §4–§9에 원자적 한국어 요구사항으로, §10에 `AC-<ID>` 인수 조건 한 행으로 정확히 한 번씩 대응한다.

`LIST-STATE` 그룹의 004·005는 `AP-ORDER-006`의 재진술이어서 삭제했고 번호는 재사용하지 않는다. 기존 ID의 안정성이 번호의 연속성보다 중요하기 때문이다.

| ID | Normative rule |
|---|---|
| LIST-REG-001 | Every listing requires performance, session, quantity, seat type, seat grade, at least one delivery method, and the pricing fields of its listing type. |
| LIST-REG-002 | A RESERVED listing additionally requires floor, row number, and exactly one seat number per ticket. |
| LIST-REG-003 | A STANDING listing additionally requires exactly one entry number per ticket and rejects floor and row number. |
| LIST-REG-004 | Zone and description are optional for both seat types and an absent zone is never substituted with a placeholder. |
| LIST-REG-005 | Session is a mandatory registration field whose acquisition is canonical in PERF-SESSION-003, and its start time is validated by PERF-SESSION-005 and PERF-SESSION-007. |
| LIST-REG-006 | A NORMAL listing stores price and a negotiable flag; a DUTCH listing stores start price, floor price, step amount, step interval in seconds, and start time in listing_dutch. |
| LIST-REG-007 | Listing registration is rejected unless the seller already has a verified linked account and an active payment method (ACC-BANK-005 and ESCROW-PT-001 are canonical for why each is required). |
| LIST-REG-008 | Registration bounds: quantity is an integer from 1 to 20, floor is an integer from -10 to 99, every seat number and entry number is a positive integer, and face value is at most 100,000,000 won; a violation is 422 VALIDATION_FAILED with the offending field named. |
| LIST-REG-009 | Listing registration requires an Idempotency-Key and follows the shared idempotency contract (trade-api.md §1.5): the same key with the same body replays the original response without creating a second listing, and the same key with a different body is 409 IDEMPOTENCY_KEY_REUSED. |
| LIST-SEAT-001 | row_no and entry_no are separate columns and are never merged into one seat-type-dependent column. |
| LIST-SEAT-002 | The adjacency attestation checkbox is shown only for RESERVED listings of two or more tickets. |
| LIST-SEAT-003 | Attested adjacency requires one session, one floor, one zone, and one row with no duplicate seat numbers, and never requires arithmetic continuity of those numbers. |
| LIST-SEAT-004 | Adjacency attestation is not available for STANDING listings and seller_attested_adjacent stays false for them. |
| LIST-PRICE-001 | listing.face_value is non-null on every persisted listing row and is a registration-time snapshot, sourced per PERF-PRICE-004 on parse success and per PERF-PRICE-005 on parse failure. |
| LIST-PRICE-002 | A NORMAL listing whose price exceeds face_value is rejected at registration and at edit. |
| LIST-PRICE-003 | A DUTCH listing whose start price exceeds face_value is rejected, and only the start price is checked against face_value. |
| LIST-PRICE-004 | On parse success the seller can neither set nor edit face value, and on parse failure it is a required seller-supplied field rejected with 422 when missing. |
| LIST-PRICE-005 | Every listing card renders face value, current unit price, and the derived discount rate truncated to an integer percent. |
| LIST-PRICE-006 | listing.price and the Dutch start and floor prices are multiples of 1,000 KRW with a minimum of 1,000, rejected with 422 otherwise. |
| LIST-DUTCH-001 | The current Dutch unit price is computed as max(floor price, start price - step amount x floor((now - start time) / step interval)) and is never written back to the database. |
| LIST-DUTCH-002 | No Dutch price history table exists. |
| LIST-DUTCH-003 | Lowest-price sorting evaluates the same Dutch formula as a SQL expression rather than a stored price column. |
| LIST-DUTCH-004 | A 5-second fixed-delay tick selects AVAILABLE Dutch listings that crossed a drop boundary within the last lookup window and invokes matching once per listing in its own transaction. |
| LIST-DUTCH-005 | The lookup window is the tick period plus 5 seconds so that consecutive ticks deliberately overlap, and no last-run timestamp or event queue is stored. |
| LIST-DUTCH-006 | Drops that occurred while the server was down are picked up by the recovery scan instead of a catch-up replay. |
| LIST-DUTCH-007 | Dutch parameters and listing type cannot be edited after the auction has started. |
| LIST-DUTCH-008 | The public home Dutch feed returns up to the requested limit of active sellable Dutch listings, ordering listings still dropping ahead of those at their floor price and then by current unit price, seller rating, and listing ID, with one server pricing timestamp for the whole response. |
| LIST-DUTCH-009 | The public home Dutch feed pages through the same ordering with an opaque cursor, reporting the next cursor and whether more remain. |
| LIST-HOME-001 | The home recent feed returns sellable listings ordered by registration time, newest first, including both normal and dutch listings. |
| LIST-HOME-002 | The home recent feed pages through the same ordering with an opaque cursor, reporting the next cursor and whether more remain. |
| LIST-HOME-003 | When the caller is signed in, the home recent feed and the public home Dutch feed exclude listings the caller is selling; an anonymous caller receives every eligible listing. |
| LIST-STATE-001 | A successful registration persists the listing as AVAILABLE and triggers matching. |
| LIST-STATE-002 | A seller may edit a listing only while it is AVAILABLE and a successful edit re-triggers matching, except a description-only edit is allowed in any state and never re-triggers matching; listing type may convert NORMAL to DUTCH but never back, and seat type may convert either direction. |
| LIST-STATE-003 | A seller may hide a listing only while it is AVAILABLE, and hiding sets listing.deleted_at instead of moving listing.status. |
| LIST-STATE-009 | A seller may permanently delete a listing while it is AVAILABLE; the row is never physically removed, but permanently_deleted_at blocks any future reactivation and removes it from the seller's own list too. |
| LIST-STATE-006 | The SUSPENDED_BY_POLICY to AVAILABLE transition is written only by an explicit reactivation request from that listing's own seller. |
| LIST-STATE-007 | Any path that would write a listing back to AVAILABLE first reads the seller's seller_status and writes SUSPENDED_BY_POLICY instead whenever it is not ACTIVE. |
| LIST-STATE-008 | A scheduler deactivates every AVAILABLE listing whose session start time has passed, using the same deleted_at deactivation mechanism as LIST-STATE-003. |
| LIST-DELIV-001 | A listing must offer at least one of PIN, ONSITE, SHIPPING, and OTHER, stored as a JSON set. |
| LIST-DELIV-002 | The seller cannot submit a shipping fee and a request carrying one is rejected with 400; the constant itself is defined by ESCROW-AMT-002. |
| LIST-OCR-001 | A seller may submit one ticket image to a dedicated endpoint before registering a listing; the call creates or modifies no listing, session, or performance data. |
| LIST-OCR-002 | The response returns a best-match performanceId plus session date/time, seat fields, and face value read from the ticket; any field not confidently read is null. |
| LIST-OCR-003 | Every returned field is a pre-fill suggestion only; the seller reviews and may edit each one, and the subsequent listing registration is validated identically regardless of whether OCR was used. |
| LIST-OCR-004 | Any extraction failure (unreadable image, model error or timeout, no performance match) returns success with every field null and no error code; the form states in one neutral line that nothing was read and leaves manual entry open. |

## 2. 액터

- 판매자
- 구매자 (매물 카드·상세 조회)
- API
- 매칭 서비스 (`AP-MATCH-*`)
- 더치 틱 스케줄러
- 회차 경과 매물 비활성 스케줄러
- AVAILABLE 매물 복구 스케줄러
- 공연 카탈로그 (`PERF`, 좌석등급·정가 파싱 결과 제공)
- 비전 지원 LLM (티켓 OCR 자동 채움, `LIST-OCR-*`)

## 3. 상태와 고정 값

이 문서가 사용하는 `listing` 상태 집합은 아래로 고정하며 새 상태를 만들지 않는다.

```text
listing   = AVAILABLE, RESERVED, PAYMENT_PENDING, SUSPENDED_BY_POLICY, SOLD
좌석유형   = RESERVED, STANDING
매물유형   = NORMAL, DUTCH
거래방식   = PIN, ONSITE, SHIPPING, OTHER   (UI 라벨: PIN, 현장, 배송, 기타)
```

- 좌석유형의 `RESERVED`(지정석)와 `listing.status`의 `RESERVED`(예약됨)는 이름이 같지만 서로 다른 컬럼의 값이다. 이 문서에서 좌석 문맥의 `RESERVED`는 항상 `listing.seat_type`을 가리킨다.
- 이 문서가 직접 기록하는 전이는 `(신규) → AVAILABLE`, `SUSPENDED_BY_POLICY → AVAILABLE`, 그리고 `LIST-STATE-007`이 규정하는 **`AVAILABLE` 복귀의 `SUSPENDED_BY_POLICY` 대체 기록**뿐이다. **삭제·비활성은 상태 전이가 아니다** — `listing.deleted_at DATETIME(6) NULL`에 시각을 쓰는 것이며 `listing.status`는 그대로 남는다(`LIST-STATE-003`). `AVAILABLE → SUSPENDED_BY_POLICY`는 `AP-ORDER-006`이, `PAYMENT_PENDING`·`SOLD`는 `AP-PAY-*`가, `RESERVED`는 `OFFER`가 기록한다.
- 금액은 음이 아닌 정수 KRW다. 시각은 API에서 ISO-8601 `+09:00`, 저장은 MySQL `DATETIME(6)` UTC이며 변환 기준은 `Asia/Seoul`이다.
- 변경 API는 정수 `version`을 받고 불일치 시 409를 반환한다. 요청 필드 단위의 오류코드 관례(스키마에 없는 필드 400, 스키마에 있는 필드의 잘못된 값 422, 타인 리소스 행위 403, 없는 기능 404)는 `escrow-order-requirements.md` §1.2가 정본이며 여기서 다시 정의하지 않는다.

## 4. 등록 항목 요구사항

### 4.1 지정석과 스탠딩을 분기시킨 이유

좌석 항목을 하나의 공통 폼으로 받으면 스탠딩 판매자는 층과 열을 비울 수 없으므로 `0`이나 `-` 같은 값을 채워 넣는다. 그런 값은 데이터로서는 존재하지만 의미가 없고, 층 조건으로 후보를 거르는 매칭과 층 목록을 집계하는 검색 필터가 그것을 실재하는 층으로 취급한다. 판매자 데이터의 빈 값은 불일치로 안전하게 처리되지만 `0`으로 채워진 값은 불일치로 처리되지 않는다. 그래서 좌석유형을 폼 분기점으로 삼아 스탠딩에서는 층·열 입력 자체를 없앤다.

원본 §7.1 표를 그대로 옮기면 다음과 같다.

| 항목 | 지정석 | 스탠딩 |
|---|---|---|
| 공연 / 회차(날짜·시간) / 매수 | 필수 | 필수 |
| 가격(일반) 또는 시작가·최저가·하락폭·간격(더치) | 필수 | 필수 |
| 정가 (`face_value`) | 필수 | 필수 |
| 거래방식 (PIN/배송/현장/기타, 최소 1개) | 필수 | 필수 |
| 좌석유형 / 좌석등급 | 필수 | 필수 |
| 층 · 열 | 필수 | 해당 없음 |
| 좌석번호 (매수만큼) | 필수 | 해당 없음 |
| 입장번호 (매수만큼) | 해당 없음 | 필수 |
| 실제 연석 보증 (2장 이상) | 선택 | 해당 없음 |
| 구역 | 선택 | 선택 |
| 설명 | 선택 | 선택 |

위 표에서 정가만 **요청 필드로서의 필수 여부가 공연에 따라 갈린다**. 파싱에 성공한 공연에서는 서버가 저장된 등급 정가로 채우므로 판매자가 보낼 수 없고(`PERF-PRICE-004`), 파싱에 실패한 공연에서만 판매자 입력 필수다(`PERF-PRICE-005`). 어느 경로든 저장된 `listing.face_value`는 항상 non-null이다(§6).

### 4.2 요구사항

- **LIST-REG-001** 모든 매물은 공연, 회차, 매수, 좌석유형, 좌석등급, 거래방식 1개 이상, 그리고 매물유형에 해당하는 가격 항목을 갖춰야 등록된다.
  - 하나라도 빠지면 422로 거절하고 `listing` 행을 만들지 않는다.
  - `face_value`는 이 필수 요청 항목 목록에 넣지 않는다. 파싱 성공 공연에서는 판매자가 보내는 값 자체가 무시되므로 "요청에 있어야 하는 항목"이 될 수 없기 때문이다. 저장 값의 필수성과 출처는 `LIST-PRICE-001`이 규정한다.
  - 매수는 1 이상의 정수다. 매물이 거래 단위이므로 부분 판매를 위한 항목은 두지 않는다(`AP-MATCH-007`).
- **LIST-REG-002** 좌석유형이 `RESERVED`인 매물은 층, 열, 그리고 매수와 정확히 같은 개수의 좌석번호를 추가로 요구한다.
  - 좌석번호 개수가 매수와 다르면 422다.
  - `entry_no`는 `NULL`로 남긴다.
- **LIST-REG-003** 좌석유형이 `STANDING`인 매물은 매수와 정확히 같은 개수의 입장번호를 요구하며, 층과 열이 함께 전송되면 422로 거절한다.
  - `floor`와 `row_no`는 `NULL`로 남긴다. 서버가 임의의 기본값으로 채우지 않는다.
- **LIST-REG-004** 구역과 설명은 두 좌석유형 모두에서 선택 항목이며, 구역이 없으면 `NULL`로 저장하고 대체 문자열을 넣지 않는다.
  - 구역은 같은 층 안의 블록이고 이름 체계가 공연장마다 다르며(`가/나/다`, `A/B/C`, `201·202`) 소극장에는 아예 없다. 따라서 필수로 만들 수 없다.
  - **구역명에 쉼표는 넣을 수 없다**(`ZONE_COMMA_NOT_ALLOWED`, 422). 자동구매의 구역 조건은 구매자가 쉼표로 나눠 적으므로(`AP-REG-009`), 쉼표가 든 구역으로 올라온 매물은 **어떤 구매자도 조건으로 지목할 수 없어 자동구매에 영영 잡히지 않는다.**
  - **그 외의 글자는 막지 않는다.** 표기 체계가 공연장 것이라 우리가 좁힐 수 없고, 조건 대조가 정확히 일치라 좁히는 만큼 지목할 수 없는 자리가 늘어난다. 같은 자리를 `A`·`A구역`·`A 구역`으로 적으면 한쪽만 걸리는 한계는 남으며, 줄이는 수단은 강제가 아니라 안내다 — 화면은 `티켓에 적힌 구역 이름만 적어 주세요(A구역 → A)`와 위 목록 그대로의 예시를 적고, 값이 `구역`으로 끝나면 뗀 값을 권한다(강제하지 않는다). 쉼표·30자 규칙은 어길 때 오류로만 알린다.
  - **등록 폼이 구역 선택지를 고르는 순서는 `PERF-ZONE-003`이 정본이다**(2026-09-23 추가). 공식 구역(`PERF-ZONE-001`)이나 이미 쓰인 구역이 있으면 폼은 선택지를 먼저 내놓고, 티켓의 구역이 목록에 없으면 직접 입력을 연다. 서버 검증은 이 조항 그대로이며 공식 목록 밖의 값을 거부하지 않는다.
- **LIST-REG-005** 회차는 필수 등록 항목이며 회차 확보(생성·재사용·유일성)는 `PERF-SESSION-003`이 정본이다.
  - 등록 요청에 회차 날짜·시간이 없으면 422로 거절한다. 매물이 지목할 회차를 확보하는 절차 자체는 `PERF-SESSION-003`·`PERF-SESSION-004`가 수행한다.
  - 등록 검증 목록에는 회차 시각 검증 두 건이 함께 포함된다. 입력한 회차 시작시각이 KOPIS 공연기간 밖이면 `PERF-SESSION-005`에 따라, 등록 처리 시점보다 미래가 아니면 `PERF-SESSION-007`에 따라 각각 422로 거절하고 회차도 매물도 만들지 않는다.
  - KOPIS `dtguidance`는 `"화~금(19:30), 토(15:00,19:00)"` 형태의 문자열이라 요일 파서와 기간 전개, 예외 회차 처리에 며칠을 쓰고도 틀린다. 판매자는 자기 티켓의 날짜·시간을 정확히 알고 있으므로 직접 입력이 더 짧고 더 정확하다.
- **LIST-REG-006** 매물유형이 `NORMAL`이면 `listing.price`와 가격제안 가능 여부(`negotiable`)를 저장하고, `DUTCH`이면 시작가·최저가·하락폭·하락간격·시작시각을 `listing_dutch`에 저장한다.
  - 더치 컬럼을 자식 테이블로 분리한 이유는 일반매물 행마다 `NULL` 5개가 붙는 것을 피하기 위해서다. `listing.price`는 일반매물만 사용한다.
  - 최저가는 0보다 크고 시작가 이하여야 하며, 하락폭과 하락간격은 1 이상이어야 한다. 위반은 422다.
- **LIST-REG-007** 판매자가 인증 완료 계좌(`linked_account.verified_at IS NOT NULL`)와 활성 결제수단(`payment_method.status = 'ACTIVE'`) 둘 다 갖고 있지 않으면 매물 등록을 거부한다(2026-09-01 개정, 결제수단 조건은 취소 페널티 신설과 함께 추가).
  - 계좌 인증 규칙 자체(누가·몇 개·어떻게 인증·교체)는 `account-requirements.md`의 `ACC-BANK-*`가 정본이며, 이 문서는 등록 시점에 그 상태를 확인한다는 사실만 정의한다. 결제수단 등록 규칙 자체는 `trade-api.md` §2가 정본이다.
  - 계좌·결제수단 미보유는 값 검증 실패가 아니라 판매자 상태 문제이므로 409 상태 충돌로 거부하고 `listing` 행을 만들지 않는다. 계좌 없음과 결제수단 없음은 서로 다른 오류코드다.
  - 결제수단을 요구하는 이유는 판매자 취소 시 페널티를 그 카드로 즉시 청구하기 때문이다(`ESCROW-PT-001`). 자동구매용으로 등록해둔 결제수단이 있으면 그걸 그대로 쓰고, 페널티 전용 결제수단을 따로 두지 않는다.
  - 구매(수동구매·가격제안 결제·자동구매)에는 이 검사가 없다 — 구매자에게는 계좌 연결 자체가 필요 없고(결제는 등록해 둔 카드로 하거나 그때그때 토스 위젯으로 한다 — AP-PAY-010), 판매자 쪽도 구매 시점엔 다시 확인하지 않는다(등록 시점에 이미 확인됐고, `ACC-BANK-004`의 원자적 교체 규칙 덕분에 그 뒤로 계좌가 0개가 되는 순간이 없다. 결제수단은 판매자가 스스로 해지하지 않는 한 유지된다).
  - 이 검사를 등록 시점에 두는 이유는, 미루면 판매자가 물건을 팔고도 정산받을 계좌·페널티를 낼 카드가 없어 돈이 플랫폼 정산계좌에 무기한 묶이거나 페널티를 못 걷는 상황이 생기기 때문이다.
  - 시작가와 최저가에는 `LIST-PRICE-006`의 1,000원 단위·1,000원 하한이 함께 걸린다. 하락폭에는 걸지 않는다 — 하락폭이 1,000원 배수가 아니어도 시작가와 최저가가 배수이면 계산 결과가 최저가 아래로 내려가지 않아 체결 단가는 언제나 1,000원 이상이기 때문이다.

- **LIST-REG-009** 매물 등록은 `Idempotency-Key`를 요구하며 공통 멱등 규약(`trade-api.md` §1.5)을 따른다. 같은 키·같은 본문의 재요청은 새 매물을 만들지 않고 원 응답을 재생하고, 같은 키·다른 본문은 409 `IDEMPOTENCY_KEY_REUSED`로 거부한다.
  - 등록은 외부 금융망을 부르지 않지만 새 행을 만드는 명령이다. 판매자가 응답을 받지 못한 채(네트워크 끊김·시트 닫힘·새로고침) 다시 누르면 서버는 그것을 새 요청으로 받아 같은 좌석의 매물이 두 건 생긴다. 두 건 모두 매칭 대상이라 한 좌석이 두 구매자에게 팔릴 수 있다. 자동구매 생성이 같은 이유로 키를 요구한다(`trade-api.md` §1.6).
  - 키 검사는 판매 조건 검사(`LIST-REG-007`)보다 앞선다. 키가 없으면 판매 조건과 무관하게 400이다.
  - 4xx 응답도 저장·재생되므로, 거절(판매 조건 409·값 422)을 받은 클라이언트는 입력을 고치거나 조건을 채운 뒤 **새 키**로 보낸다. 같은 키를 유지하는 것은 결과를 모르는 재시도(응답 유실·5xx·`IDEMPOTENCY_REQUEST_IN_PROGRESS`)뿐이다.

## 5. 좌석 모델과 연석 요구사항

```
지정석:  좌석등급 + 층 + [구역] + 열 + 좌석번호[]
스탠딩:  좌석등급 +      [구역] +      입장번호[]
```

- **LIST-SEAT-001** `row_no`(열)와 `entry_no`(입장번호)는 `listing`의 별도 컬럼이며 하나로 합치지 않는다.
  - 한 컬럼에 두 의미를 담으면 값을 읽을 때마다 `seat_type`을 먼저 확인해야 하고, 6주 뒤에는 이 컬럼의 `20`이 열 20인지 입장번호 20인지 아무도 못 읽는다. 같은 이유로 에이전트의 앞번호 상한도 좌석유형 선택을 전제로 잠근다(`AP-REG-001`).
- **LIST-SEAT-002** 실제 연석 보증 확인란은 좌석유형이 `RESERVED`이고 매수가 2 이상인 매물에만 노출하며, 체크하면 `seller_attested_adjacent = true`로 저장한다.
  - 노출되지 않는 조건에서 `true`가 전송되면 422로 거절한다.
  - 체크하지 않은 다매수 매물은 연석이 아닌 일반 다매수 매물이다.
- **LIST-SEAT-003** `seller_attested_adjacent = true`인 매물은 모든 좌석이 같은 회차·층·구역·열이어야 하고 좌석번호가 중복되지 않아야 하지만, 서버는 좌석번호가 산술적으로 연속일 것을 요구하지 않는다.
  - 공연장에 따라 홀수·짝수 번호 체계가 있어 나란히 붙은 좌석이 5·7이 될 수 있다. 연속성을 강제하면 실제 연석이 거절된다.
  - 핵심은 **판매자가 티켓의 실제 배치를 확인하고 보증한다**는 것이다. 플랫폼은 통로와 블록 경계를 알 수 없으므로 표기만으로 붙어 있음을 판정할 수 없고, 판정하는 척하지 않는다. 보증이 사실과 다르면 구매자가 `FALSE_ADJACENCY` 사유로 분쟁을 제기하고 제재로 이어진다(`ESCROW`).
- **LIST-SEAT-004** 좌석유형이 `STANDING`인 매물에는 연석 개념을 적용하지 않으며 `seller_attested_adjacent`는 항상 `false`다.
  - 입장번호는 입장 순서일 뿐 좌석 위치가 아니므로 번호가 붙어 있어도 나란히 서게 되지 않는다.

## 6. 정가 규칙 요구사항

**정가 초과 판매는 등록 자체가 불가하다.**

- **LIST-PRICE-001** 저장된 `listing.face_value`(장당 정가)는 항상 non-null이며 등록 시점 값의 스냅샷이다. 그 값의 출처는 두 갈래뿐이다 — 파싱 성공 공연에서는 서버가 저장된 등급 정가로 채우고(`PERF-PRICE-004`), 파싱 실패 공연에서는 판매자 입력값이다(`PERF-PRICE-005`).
  - 따라서 `face_value`는 "요청에 반드시 실려야 하는 필드"가 아니라 "행에 반드시 있어야 하는 값"이다. 두 출처 중 어느 쪽으로도 값이 정해지지 않는 등록 요청은 성립하지 않는다.
  - 공연의 등급별 정가를 참조만 하지 않는 이유는 두 가지다. 파싱 실패 시 판매자 입력값이 들어와야 하고, 나중에 카탈로그의 정가가 갱신돼도 등록 당시 값이 남아야 한다(`PERF-PRICE-007`). `order.price` 스냅샷과 같은 이유다.
- **LIST-PRICE-002** 매물유형이 `NORMAL`이고 `price > face_value`이면 등록과 수정을 422로 거절한다.
- **LIST-PRICE-003** 매물유형이 `DUTCH`이고 시작가가 `face_value`를 넘으면 422로 거절하며, 최저가와 계산된 현재가는 `face_value`와 비교하지 않는다.
  - 더치 가격은 시작가에서 내려가기만 하므로 시작가만 막으면 이후 모든 시점의 가격이 정가 이하임이 수식으로 보장된다. 틱마다 상한을 다시 검사할 필요가 없다.
- **LIST-PRICE-004** 파싱 성공 공연에서 판매자는 `face_value`를 지정할 수도 수정할 수도 없고(요청에 실린 값은 `PERF-PRICE-004`에 따라 무시된다), 파싱 실패 공연에서는 판매자 입력이 필수이며 빠지면 422로 거절한다.
  - 어느 쪽 분기인지는 `performance`의 파싱 결과 불리언으로 판정한다(`PERF-PRICE-003`). 매물 수정에서도 같은 분기가 적용되어 파싱 성공 공연의 `face_value` 수정 요청은 값이 반영되지 않는다.
  - 파싱 실패 시 판매자가 정가를 부풀려 상한을 우회할 수 있다는 것은 알고 있다. 그러나 정가는 구매자에게 그대로 보이고 실제 티켓에도 인쇄돼 있어 인수 시점에 드러난다. 구매자는 구매확정을 거부하고 `FALSE_FACE_VALUE` 사유로 분쟁을 제기하며 전액 환불받는다. 에스크로가 이미 잡는 문제이므로 외부 시세 조회나 관리자 승인 같은 사전 검증 장치를 만들지 않는다.
- **LIST-PRICE-005** 매물 카드는 `정가 132,000 → 105,000 (-20%)` 형태로 정가, 현재 장당 가격, 할인율을 함께 표기하며, 할인율은 `floor((face_value - 현재가) × 100 / face_value)`로 정수 퍼센트까지 **버림**한 값이다.
  - 할인율은 `face_value`와 현재가에서 파생되는 표시값이며 저장하지 않는다. 더치옥션은 시간이 갈수록 이 숫자가 커진다.
  - 위 예시의 실제 할인율은 20.45%이고 버림하면 20%다. 버림을 택한 이유는 표시된 할인율이 실제 할인율을 넘지 않아야 하기 때문이다 — 반올림하면 20.5% 할인을 21%로 적어 구매자가 받는 혜택을 과장하게 된다.

- **LIST-PRICE-006** 일반매물의 `listing.price`와 더치 매물의 시작가·최저가는 1,000원의 배수이며 최솟값은 1,000원이다. 위반하면 등록과 수정을 422로 거절한다.
  - 가격제안 단가에 이미 1,000원 단위 조건이 걸려 있으므로(`OFFER-OFFER-004`) 공개가격에도 같은 단위를 적용해 두 값이 같은 눈금 위에 놓이게 한다.
  - 이 규칙이 `AP-PAY-002`의 `total_amount >= 2` 불변식을 수식으로 성립시킨다. 장당 단가가 1,000원 이상이고 매수가 1 이상이므로 총액은 언제나 1,000원 이상이며, 따라서 정확히 1원인 제공자 이력 항목은 GETIT 주문일 수 없다.
  - 더치 매물의 계산 현재가는 최저가 아래로 내려가지 않으므로(`LIST-DUTCH-001`) 최저가 하한 하나로 모든 시점의 단가가 1,000원 이상임이 보장된다. 계산 현재가 자체에 1,000원 단위를 다시 요구하지 않는다.

## 7. 더치옥션 요구사항

### 7.1 가격은 상태가 아니라 시간의 함수

```
현재가 = max(최저가, 시작가 - 하락폭 × ⌊(now - 시작시각) / 하락간격⌋)
```

- **LIST-DUTCH-001** 더치 매물의 장당 현재가는 조회 시점에 위 수식으로 계산하며, 계산 결과를 DB에 갱신하지 않는다.
  - 옥션이 몇 개든 백그라운드 UPDATE가 0건이고, 서버가 꺼졌다 켜져도 가격은 항상 정확하다.
  - 체결 시점의 계산값은 `payment`와 `order`에 스냅샷한다(`AP-MATCH-009`가 정본).
- **LIST-DUTCH-002** 더치 가격 변동 이력 테이블을 만들지 않는다.
  - 시작가·하락폭·간격·시작시각 네 값이 있으면 임의 시점의 가격을 되짚을 수 있다. 수식이 곧 이력이다.
- **LIST-DUTCH-003** 낮은가격순 정렬은 저장된 가격 컬럼이 아니라 위 수식을 SQL 표현식으로 계산해 일반매물의 `price`와 함께 정렬한다.
  - 정렬 대상이 되는 시점 기준은 쿼리 실행 시각이다. 검색 결과 응답 형식과 필터 조합은 `SRCH`가 정본이다.
  - **한계는 실측했다**(`docs/verification/dutch-sort-and-tick-2026-09-21.md`). 필터 없는 전체 낮은가격순은 매물 수에 선형이며 약 5만 건에서 250ms를 넘는다. 공연 한 건 범위(`PERF-BROWSE-002`)는 50만 건 환경에서도 4.6ms다. 지배 비용은 계산식이 아니라 조인 후 전량 정렬이므로, 한계를 넘으면 가격 컬럼과 커버링 인덱스로 페이지를 먼저 고른 뒤 조인하는 형태로 바꾼다. 그때도 체결가는 계산한다(`AP-MATCH-009`).

### 7.2 하락 틱

```java
@Scheduled(fixedDelayString = "${getit.scheduling.listing-interval:PT5S}")
void tick() {
    for (Long id : dutchRepo.findRecentlyDropped()) {   // 최근 한 창(10초) 안에 하락 경계를 넘긴 AVAILABLE 더치
        self.onListingAvailable(id);                    // 건별 트랜잭션
    }
}
```

- **LIST-DUTCH-004** 5초 고정 지연 틱(`getit.scheduling.listing-interval`)은 최근 한 조회 창 안에 하락 경계를 넘긴 `AVAILABLE` 더치 매물만 골라 매물 하나마다 별도 트랜잭션으로 매칭을 호출한다.
  - 경계 판정은 SQL 한 줄이다. LIST-DUTCH-001 수식으로 계산한 단가가 한 창 전과 지금이 다른 매물만 대상이며, 대부분의 틱에는 0~2건이다. 구간 번호 `⌊경과초 / 간격⌋`이 아니라 단가를 비교하는 이유는 최저가다 — 최저가에 닿은 뒤에는 구간 번호가 늘어도 단가가 그대로이므로 하락이 아니고, 그 매물은 복구 스캔(LIST-DUTCH-006)이 맡는다.
  - `AVAILABLE`이 아닌 더치 매물은 대상에서 제외한다. 매칭 함수 첫 줄에서 어차피 걸러지지만 조회 단계에서 빼는 편이 짧다.
  - 한 매물의 트랜잭션이 실패해도 같은 틱의 나머지 매물 처리를 중단하지 않는다.
- **LIST-DUTCH-005** 조회 창을 주기(5초)보다 5초 긴 10초로 잡아 연속한 두 틱의 대상이 겹치도록 하고, 마지막 실행 시각이나 별도 이벤트 큐를 저장하지 않는다.
  - 매칭 함수는 매물 행을 잠그고 `AVAILABLE`이 아니면 즉시 종료하므로 같은 매물에 두 번 호출돼도 주문이 두 개 생기지 않는다. **중복 호출이 무해하니 놓치는 것보다 겹치는 게 낫다.** 반대로 창을 주기와 똑같이 잡으면 스케줄러 지연 한 번에 하락 한 칸이 통째로 사라진다.
- **LIST-DUTCH-006** 서버가 꺼져 있던 동안 지나간 하락은 밀린 틱을 되돌려 실행하지 않고 `AVAILABLE` 매물 복구 스캔이 메꾼다.
  - 복구 스캔은 `AP-MATCH-001`이 정본이다. 재시작 후 첫 스캔이 그 매물을 다시 검사할 때 가격은 이미 수식으로 정확하므로, 놓친 하락 횟수를 따로 셀 필요가 없다.
- **LIST-DUTCH-007** 옥션이 시작된 뒤에는 시작가·최저가·하락폭·하락간격·시작시각과 매물유형을 수정할 수 없다.
  - 진행 중인 옥션의 계수를 바꾸면 이미 표시된 가격 곡선이 소급해 달라지고, 수식이 곧 이력이라는 전제가 깨진다. 조건을 바꾸려면 매물을 삭제하고 다시 등록한다.

### 7.2 홈 DUTCH 노출

- **LIST-DUTCH-008** 공개 홈 피드는 `GET /api/home/dutch-listings`로 조회하며, 요청한 `limit` 안에서 판매 가능한 활성 더치 매물을 반환한다.
  - 적격 조건은 `listing.type = DUTCH`, `listing.status = AVAILABLE`, `listing.deleted_at IS NULL`, `listing.permanently_deleted_at IS NULL`, `listing_dutch.started_at <= pricedAt < performance_session.starts_at`이다. 따라서 `SOLD`·`RESERVED`·`PAYMENT_PENDING`·`SUSPENDED_BY_POLICY`, 숨김·영구 삭제·시작 전 옥션·지난 회차는 제외한다. 최저가에 도달한 매물은 계속 포함한다.
  - 판매자 제재로 거래할 수 없는 매물은 `LIST-STATE-007`에 따라 `SUSPENDED_BY_POLICY`이므로 별도 `seller_status` 조건을 중복 적용하지 않는다.
  - 전체 적격 집합을 **최저가 도달 여부 오름차순**(아직 내려가는 중인 매물이 먼저), `currentUnitPrice ASC`, 판매자 `review_score DESC`(`NULL` 마지막), `listing.id ASC`로 정렬한 뒤 `limit`을 적용한다. 동일 공연의 서로 다른 매물은 허용하지만 같은 `listingId`는 한 번만 반환한다.
  - 첫 단이 있는 이유는 끝까지 내려간 매물이 곧 그 매물의 가장 싼 값이어서다. 현재가만으로 정렬하면 매물이 살아 있는 동안 목록 앞쪽으로 계속 이동해, 작은 `limit`의 홈 노출이 바닥에 닿은 매물로만 채워지고 다음 하락을 기다리는 매물이 한 건도 보이지 않는다. 최저가에 도달한 매물을 제외하지는 않는다 — 순서만 뒤로 민다.
  - 서버는 응답 전체에 같은 `pricedAt`을 사용해 현재가·다음 가격·다음 하락 시각·할인율을 계산한다. 클라이언트는 가격을 계산하거나 변경하지 않고 countdown이 0초가 되면 목록 전체를 다시 조회해 교체한다.

### 7.3 홈 최신 매물 노출

- **LIST-DUTCH-009** 같은 목록을 커서로 이어 받는다. 응답은 `nextCursor`(불투명 문자열, 마지막 페이지면 `null`)와 `hasNext`를 함께 싣고 둘은 항상 일치한다. 커서는 정렬 3중값 `(유효단가, 판매자 평점, listingId)`을 담으며 검색(`SRCH-FLT-002`)과 같은 축이라 같은 구현을 쓴다. 해석할 수 없는 커서는 `400`이다.
  - 홈 구획과 전체보기 화면이 같은 엔드포인트를 쓴다. 다른 것은 `limit`과 커서뿐이며 필터·정렬 파라미터는 여전히 받지 않는다 — 조건을 걸어 매물을 고르는 경로는 `SRCH-FLT-001`이 맡는다.
  - 페이지를 넘기는 동안 가격이 내려간 매물이 이미 지나온 자리로 옮겨가 빠질 수 있다. `LIST-DUTCH-001`이 계산 가격을 저장하지 않기로 한 것의 직접적 귀결이며 커서를 보정하지 않는다.
- **LIST-HOME-001** 홈의 최신 매물 목록은 판매 가능한 매물을 등록 시각 역순으로 최대 `limit`건 담는다. 일반 매물과 더치 매물을 함께 담으며, 시작하지 않은 더치 매물은 제외한다.
  - 가격·`pricedAt`·할인율 계산은 여기서 다시 정하지 않는다. `LIST-DUTCH-001`·`LIST-DUTCH-008`·`LIST-PRICE-005`가 정본이다.
- **LIST-HOME-002** 같은 목록을 커서로 이어 받는다. 응답은 `nextCursor`와 `hasNext`를 함께 싣고 둘은 항상 일치한다. 커서는 `(created_at, listingId)` 2중값이다 — 정렬 축이 등록 시각이라 검색·홈 더치의 3중값 커서와 다르다. 해석할 수 없는 커서는 `400`이다.
  - 정렬 키가 불변이라 커서가 안정적이다. 다만 페이지 사이에 등록된 매물은 이번 순회에서 보이지 않으며, 등록 역순 목록의 정상 동작이라 보정하지 않는다.
  - 시작 전 더치를 빼는 이유는 옥션이 아직 시작하지 않아 가격 하락도 아직 시작하지 않았기 때문이다. 담으면 "신규 티켓" 카드가 아직 도래하지 않은 하락 일정의 카운트다운과, 실제로는 내려가고 있지 않은 가격을 내려가는 중인 것처럼 보여주게 된다.
- **LIST-HOME-003** 홈의 두 매물 목록 — 최신 매물(`LIST-HOME-001`)과 자동인하 피드(`LIST-DUTCH-008`) — 은 로그인한 사용자가 조회하면 자기가 판매자인 매물을 뺀다. 비로그인 조회는 적격 매물을 모두 받는다.
  - 홈은 사러 온 사람이 보는 목록이다. 자기 매물은 판매 관리(`/my/listings`)에서 본다. 검색과 공연별 매물 목록은 이 규칙을 따르지 않는다 — 판매자가 자기 매물이 어떻게 노출되는지 확인하는 경로이기도 하다. 커서는 같은 조회자 기준으로 이어지며, 로그인 상태가 바뀌면 첫 페이지부터 다시 받는다.

## 8. 상태 전이·거래방식 요구사항

### 8.1 이 문서가 소유하는 전이

- **LIST-STATE-001** 등록 검증을 통과한 매물은 `AVAILABLE` 상태로 저장되고, 같은 트랜잭션에서 해당 매물에 대한 매칭을 실행한다.
  - 매칭 트리거·후보 순서·동시성은 `AP-MATCH-001`·`AP-MATCH-008`이 정본이다.
- **LIST-STATE-002** 판매자는 `AVAILABLE` 상태에서만 매물을 수정할 수 있고, 수정이 성공하면 매칭을 다시 실행한다. 단, 요청 본문이 `description`(과 `version`) 외의 필드를 하나도 담지 않으면 이 상태 제한에서 예외이며 매칭도 다시 실행하지 않는다.
  - `RESERVED`·`PAYMENT_PENDING`·`SOLD`·`SUSPENDED_BY_POLICY`에서의 수정 요청은 409다. `version`이 어긋나도 409다.
  - 예외: `description`만 바꾸는 요청은 거래 조건(가격·수량·좌석·거래방식)에 영향을 주지 않으므로 어떤 상태에서도 허용한다. `version`은 여전히 요구하고 불일치는 409다. 가격·수량·좌석 등 거래 조건 필드가 하나라도 같은 요청에 실리면 예외는 적용되지 않고 통상 규칙(`AVAILABLE`만 허용)으로 되돌아간다. 진행 중인 예약·결제의 스냅샷 근거는 손대지 않으면서 판매자가 오타 같은 사소한 실수를 그 자리에서 고칠 수 있게 하는 최소 구멍이다.
  - 공개가격을 특정 구매자와 합의한 값으로 내리는 협상은 수정이 아니라 `price_offer`로 처리한다(`OFFER`가 정본). 공개가격 수정은 선등록 에이전트를 즉시 깨우기 때문이다.
  - **매물유형 전환은 `NORMAL → DUTCH` 한 방향만 허용한다.** 전환 요청은 등록과 같은 더치 파라미터 검증(`LIST-REG-006`)을 거치고, 성공하면 `price`를 `NULL`로, `negotiable`을 `false`로 함께 바꾼다. `DUTCH → NORMAL`은 허용하지 않는다 — 되돌리면 그 매물의 `listing_dutch` 행을 지워야 하는데 이미 진행된 하락 이력(네 파라미터가 곧 이력이라는 전제)이 근거 없이 사라지기 때문이다.
  - **좌석유형은 `RESERVED ↔ STANDING` 양방향 전환을 허용한다.** 전환 요청은 새 좌석유형이 요구하는 필드를 등록과 같은 규칙(`LIST-SEAT-002`·`LIST-SEAT-003`·`LIST-SEAT-004`)으로 다시 받고, 옛 유형 전용 필드는 `NULL`로 비운다. 공연·회차(`performanceId`·`sessionStartsAt`)는 이 예외에 포함되지 않으며 여전히 수정 불가다 — 좌석유형은 매물 등록 실수(지정석·스탠딩을 잘못 고름)로 흔히 발생하는 오류이지만, 공연·회차를 바꾸는 것은 애초에 다른 상품으로 바꿔치기하는 것이라 같은 급의 실수가 아니다.
- **LIST-STATE-003** 판매자는 `AVAILABLE` 상태에서만 매물을 **숨길** 수 있으며, 그 처리는 `listing.deleted_at`에 현재 시각을 쓰는 것이다. (사용자에게는 "삭제하기"로 노출하지만, 복구 가능한 숨김 처리이며 되돌릴 수 없는 영구 삭제는 `LIST-STATE-009`다.)
  - 다른 상태에서의 요청은 409다. 진행 중인 주문의 근거 데이터를 판매자가 지울 수 없어야 한다.
  - **행을 물리적으로 지우지 않고 `listing.status`도 바꾸지 않는다.** `price_offer`·`chat_room`·`chat_message`가 `listing_id`를 `RESTRICT`로 참조하므로 물리 삭제는 애초에 불가능하고, `SUSPENDED_BY_POLICY`를 대신 쓰면 판매자가 스스로 내린 매물이 "정책 위반으로 정지됨"으로 표시된다. 그래서 소프트 삭제 컬럼 `listing.deleted_at DATETIME(6) NULL` 하나를 쓴다. 상태 어휘는 그대로다.
  - 숨긴 매물은 마지막 `status`를 유지한 채 `deleted_at`이 non-null이 되고, 검색 결과·매물 상세·매칭 후보 선별(`AP-MATCH-004`)·수동 구매(`ESCROW-BUY-001`)가 모두 `deleted_at IS NULL`을 함께 확인해 이 매물을 보지 않는다. 판매자 본인 목록(`GET /api/listings/mine`)만 예외로 계속 보여 준다.
  - `deleted_at`을 다시 NULL로 되돌리는 유일한 경로는 `LIST-STATE-006`의 판매자 재활성화 요청이며, `LIST-STATE-009`로 영구 삭제 표시된 매물에는 그 경로가 통하지 않는다.
- **LIST-STATE-009** 판매자는 `AVAILABLE` 상태에서 매물을 **영구 삭제**할 수 있다. 행은 물리적으로 지우지 않고(`LIST-STATE-003`과 같은 이유 — FK `RESTRICT`, 그리고 물리 삭제는 이 시스템 어떤 비즈니스 데이터에도 쓰지 않는 방식이다), 대신 `deleted_at`과 함께 `listing.permanently_deleted_at`에 현재 시각을 쓴다. 이 값이 있으면 어떤 경로로도 되돌릴 수 없다.
  - `price_offer`·`chat_room`·`order` 이력 유무와 무관하게 항상 가능하다. 물리 삭제가 아니므로 이력을 보존하지 못할 위험이 없다.
  - `permanently_deleted_at`이 non-null인 매물은 `LIST-STATE-006`의 재활성화 요청을 받아도 409다 — `LIST-STATE-003`의 숨김과 달리 되돌릴 방법이 없다.
  - 판매자 본인 목록(`GET /api/listings/mine`)에서도 이 매물은 제외한다. 숨긴 매물과 달리 판매자 자신에게도 더 이상 보이지 않아야 사용자가 기대하는 "영구 삭제"의 의미와 맞는다.
  - 다른 상태에서의 요청은 409다. `version` 불일치도 409다.
`AP-ORDER-006`이 정본이며 매물 측 효과(`AVAILABLE → SUSPENDED_BY_POLICY`, 매칭 제외, 임시 정지 종료 후 판매자 직접 재활성화)는 그 규칙의 결과다. 아래 `LIST-STATE-006`은 그 결과 중 이 문서가 실제로 기록하는 전이 한 줄만 규정한다.

- **LIST-STATE-006** `SUSPENDED_BY_POLICY → AVAILABLE` 전이는 그 매물의 판매자 본인이 보낸 명시적 재활성화 요청으로만 기록되며, 성공하면 그 즉시 매칭이 실행된다. 이때의 매칭 실행은 `AP-MATCH-001`의 **"매물이 거래 가능 상태로 등록·수정된 순간"** 트리거 계열에 속하며, 여섯 번째 트리거를 새로 만드는 것이 아니다.
  - 시간 경과나 스케줄러가 이 전이를 기록하지 않는다. 제재 기간이 끝나 `seller_status`가 `ACTIVE`로 돌아와도(`ACC-SANCT-006`) `listing.status`는 그대로다.
  - 판매자 본인이 아닌 요청은 403, 매물이 `SUSPENDED_BY_POLICY`가 아니거나 판매자가 아직 제재 중이면 409다.
  - 재활성화도 등록과 같이 활성 결제수단을 요구한다(`LIST-REG-007`). 숨긴 동안에는 카드를 해지할 수 있어서, 확인하지 않으면 페널티를 청구할 카드 없이 판매가 열린다(`ESCROW-PT-001`).
  - 재활성화 쓰기도 `LIST-STATE-007`의 판매자 상태 확인을 지난다. 판매자가 아직 제재 중이면 그 확인 이전에 409로 걸리므로 두 규칙이 충돌하지 않는다.

- **LIST-STATE-007** `listing.status`를 `AVAILABLE`로 되돌리는 **모든 경로**는 쓰기 직전에 그 매물 판매자의 `seller_status`를 읽고, 값이 `ACTIVE`가 아니면 `AVAILABLE` 대신 `SUSPENDED_BY_POLICY`를 기록한다.
  - 이 확인이 걸리는 복귀 경로는 다음과 같다.
    - 가격제안 10분 예약 만료(`OFFER-RESV-003`)
    - 카드 승인 실패·명확한 거절로 인한 복귀(`AP-PAY-004`)
    - 승인 결과가 뒤집혀 체결이 보상 취소되면서 매물이 다시 걸리는 경로(`AP-REC-001`·`AP-PAY-004`의 대사 결과 반영)
    - 판매자 본인의 재활성화 요청(`LIST-STATE-006`)
    - 승인은 성공했으나 로컬 확정이 실패해 보상 환불까지 끝난 뒤 매물을 다시 공개하는 경로(`AP-PAY-008`)
    - `AVAILABLE` 매물 복구 스캔(`AP-MATCH-001`)
  - 제재의 판정·기간·매물 측 효과 자체는 `AP-ORDER-006`이 정본이며 여기서 다시 쓰지 않는다. 이 규칙은 그 제재가 걸린 시점에 `AVAILABLE`이 아니었던 매물 — 예약 중이거나 결제 대기 중이던 매물 — 이 나중에 복귀할 때 제재를 우회하지 못하게 하는 매물 측 가드 하나만 더한다.
  - 가드를 매칭 선별이 아니라 `listing.status` 쓰기에 두는 이유는, 매칭 후보 선별(`AP-MATCH-004`)이 `listing.status`만 읽고 수동 구매(`ESCROW-BUY-001`)와 검색 결과(`SRCH-FLT-006`)도 같은 컬럼을 읽기 때문이다. 상태 컬럼을 진실로 유지하면 그 세 곳을 고칠 필요가 없다.
  - 이 쓰기는 복귀를 수행하는 트랜잭션 안에서 함께 일어난다. 별도 스캔이나 보정 배치를 두지 않는다.

- **LIST-STATE-008** 회차 경과 매물 비활성 스케줄러는 더치 틱(`LIST-DUTCH-004`)과 같은 5초 틱에서 `AVAILABLE` 상태이고 `deleted_at`이 NULL이면서 지목한 회차의 `starts_at`이 이미 지난 매물을 찾아, `LIST-STATE-003`이 정의한 것과 **같은 삭제·비활성 처리**(`deleted_at = now`)를 적용한다.
  - 새 `listing.status` 값을 만들지 않고 기존 `listing.status`도 바꾸지 않는다. 비활성 처리된 매물은 `deleted_at`이 non-null이 되며, 매칭 후보 선별(`AP-MATCH-004`)·수동 구매(`ESCROW-BUY-001`)·검색 결과(`SRCH-FLT-006`) 세 곳이 `listing.status = 'AVAILABLE'`과 함께 `deleted_at IS NULL`을 읽으므로 이 매물을 동시에 보지 않게 된다. 회차가 지난 것은 정책 위반이 아니므로 `SUSPENDED_BY_POLICY`로 적지 않는다.
  - 대상은 `AVAILABLE`뿐이다. `RESERVED`와 `PAYMENT_PENDING`은 10분 예약이나 카드 승인이 진행 중인 매물이므로 스케줄러가 건드리지 않고 각자의 규칙대로 끝맺는다. 그 결과 매물이 다시 `AVAILABLE`로 돌아오면 다음 회차 경과 스캔이 그때 집어간다. `SUSPENDED_BY_POLICY`와 `SOLD`는 이미 `AVAILABLE`이 아니므로 대상이 아니다.
  - 등록 시점 검증(`PERF-SESSION-007`)과 이 스케줄러가 짝을 이룬다. 전자는 지난 회차로 새 매물이 들어오는 것을 막고, 후자는 등록 이후 시간이 흘러 회차가 지나간 기존 매물을 유통에서 뺀다. 둘 중 하나만으로는 구멍이 남는다.
  - 판정은 `Asia/Seoul` 기준 현재 시각과 `performance_session.starts_at`의 비교 하나다. 매물 하나마다 별도 트랜잭션으로 처리하며 한 건의 실패가 같은 회차 나머지 매물의 처리를 막지 않는다. 이는 `LIST-DUTCH-004`가 이미 쓰는 처리 형태와 같다.

### 8.2 거래방식과 배송비

- **LIST-DELIV-001** 매물은 `PIN`, `ONSITE`, `SHIPPING`, `OTHER` 중 최소 1개를 제공해야 하며 선택된 방식들을 `listing.delivery` JSON 집합으로 저장한다.
  - 0개면 422다. 판매자가 빈 값을 남기면 어떤 에이전트와도 교집합이 생기지 않아 팔리지 않는 매물이 되므로 등록 단계에서 막는다.
  - 교집합이 여러 개일 때 실제 주문 방식을 고르는 고정 순서는 `AP-MATCH-005`가 정본이다.
- **LIST-DELIV-002** 판매자는 배송비를 입력할 수 없으며, 배송비를 담은 등록·수정 요청은 400 형식 오류로 거절한다.
  - 배송비 상수 자체(거래방식 `SHIPPING`일 때 3,000원, 나머지 0원)는 `ESCROW-AMT-002`가 정본이며 여기서 다시 정의하지 않는다.
  - 판매자가 배송비를 자유롭게 정할 수 있으면 정가 초과분을 배송비에 숨길 수 있다. `LIST-PRICE-002`의 상한이 티켓값에만 걸리므로, 배송비가 판매자 입력이면 상한 전체가 무의미해진다.
  - 배송비는 등록·수정 엔드포인트의 스키마에 아예 없는 필드이므로 값 검증(422)이 아니라 형식 오류(400)다. 오류코드 관례는 `escrow-order-requirements.md` §1.2가 정본이다. 조용히 무시하지 않고 거절하는 이유는, 무시하면 판매자가 자기가 설정한 값이 반영됐다고 믿기 때문이다.

## 9. 티켓 OCR 자동 채움 요구사항

2026-09-01 개정. 판매자가 매물을 등록하기 전에 티켓 이미지를 업로드하면 공연·회차·좌석·정가 후보값을 읽어 등록 폼을 미리 채워주는 보조 기능이다. 등록 자체(§4)의 검증 규칙은 이 기능과 무관하게 그대로다 — 이 기능은 등록 요청에 실릴 값을 미리 채워줄 뿐, 그 값이 무엇이든 최종 등록은 §4의 규칙으로 검증된다.

- **LIST-OCR-001** 판매자는 매물을 등록하기 전에 티켓 이미지 한 장을 전용 엔드포인트에 제출할 수 있으며, 이 호출은 어떤 매물·회차·공연 데이터도 만들거나 바꾸지 않는다.
  - 아무 상태도 바꾸지 않으므로 재시도가 항상 안전하고 `Idempotency-Key`가 필요 없다.
  - 이미지 하나 = 좌석 하나라는 전제다. 여러 장을 한 번에 올려 여러 좌석을 동시에 등록하는 기능은 만들지 않는다.
- **LIST-OCR-002** 응답은 카탈로그에서 가장 유사한 공연 하나(`performanceId`)와, 티켓에서 읽은 회차 날짜·시간, 좌석 필드, 정가를 담으며, 확신 있게 읽지 못한 값은 개별적으로 `null`이다.
  - 공연 매칭은 후보 여러 개를 보여주고 고르게 하지 않고 하나만 자동으로 채운다. 못 찾으면 `null`이며, 판매자는 기존 공연 검색 UI로 직접 고른다 — 카탈로그에 그 공연이 아예 없을 수 있다는 것은 이 기능이 생기기 전부터 있던 한계(`PERF-BATCH-*`가 KOPIS 주간 배치로만 공연을 적재)이며 이 기능이 그 구멍을 메우지 않는다.
  - `quantity`(매수)는 읽지 않는다. 티켓 한 장이 좌석 하나를 나타낼 뿐, 몇 장을 묶어 팔지는 판매자의 결정이라 티켓에 없다.
  - **공연을 특정하지 못하면 회차·좌석·정가도 채우지 않는다**(`LIST-OCR-004`). 그 값들은 그 공연에 매인 것이라, 남겨 두면 판매자가 나중에 검색해 고른 전혀 다른 공연에 이 티켓의 좌석이 붙는다.
  - 좌석유형(`RESERVED`/`STANDING`)조차 확신 있게 못 읽으면 좌석 관련 필드 전부가 `null`이다 — 등급·층·구역·열·좌석번호와 입장번호 중 일부만 채워 넣지 않는다. 어중간하게 반만 채워진 값이 오히려 판매자를 헷갈리게 한다.
- **LIST-OCR-003** 이 응답의 모든 값은 미리 채워보는 제안일 뿐이며, 판매자는 등록 화면에서 각 값을 확인·수정할 수 있고, 실제 등록 요청은 OCR을 거쳤는지와 무관하게 §4의 규칙으로 똑같이 검증된다.
  - 이 기능이 등록 검증을 대신하거나 건너뛰게 하는 특례는 없다. `POST /api/listings`는 요청이 OCR을 거쳤는지 모른다.
- **LIST-OCR-004** 이미지를 읽지 못하거나(흐릿함, 티켓이 아님), 모델 호출이 오류·타임아웃 나거나, 매칭되는 공연이 없는 경우 전부 오류를 띄우지 않고 모든 필드가 `null`인 성공 응답으로 처리한다.
  - 실패를 알리는 별도 오류 코드는 만들지 않는다. 응답은 성공이고 판매자는 그대로 직접 입력으로 이어 간다.
  - **화면은 "읽어낸 정보가 없다"를 한 줄로 알린다**(2026-09-25 개정). 예전 문구는 "수동 입력 화면과 똑같이 보인다"였는데, 그러면 `티켓 읽기`를 누른 뒤 아무것도 바뀌지 않아 실패인지 아직 읽는 중인지 알 수 없다. 그 한 줄은 원인을 짐작해 적지 않는다 — 서버가 키 없음·타임아웃도 같은 빈 응답으로 주므로 "사진이 흐리다"고 적으면 멀쩡한 사진을 다시 찍게 만든다. 다른 사진으로 다시 읽거나 직접 입력하라고만 한다.
  - 응답이 이 규약과 달리 공연만 비고 좌석 등 다른 값을 담아 오면, 화면은 그 값을 적용하지 않고(`LIST-OCR-002`) "공연을 찾지 못했어요"로 막힌 이유를 알린 뒤 공연을 먼저 검색해 고르게 한다. 값을 읽어 왔는데 "읽어낸 정보가 없어요"라고 하면 사실과 다르다.

## 10. 인수 조건

| ID | Given | When | Then |
|---|---|---|---|
| AC-LIST-REG-001 | 정상 판매자와 파싱에 성공한 적재 공연 | 필수 항목을 모두 채운 등록 요청, 좌석등급을 뺀 등록 요청, 그리고 `face_value`만 뺀 등록 요청을 각각 전송 | 첫 요청은 `listing` 1건 `AVAILABLE`·`version` 0, 좌석등급 누락은 422이고 `listing` 미생성, `face_value` 누락 요청은 필수 요청 항목이 아니므로 정상 생성되고 `face_value`는 서버가 등급 정가로 채움 |
| AC-LIST-REG-002 | 좌석유형 `RESERVED`, 매수 3 | 층·열과 좌석번호 3개를 담아 등록, 이어서 좌석번호 2개만 담아 등록 | 전자는 `seat_numbers` 3개·`entry_no` NULL로 생성, 후자는 422이고 미생성 |
| AC-LIST-REG-003 | 좌석유형 `STANDING`, 매수 2 | 입장번호 2개만 담아 등록, 이어서 층·열을 함께 담아 등록 | 전자는 `floor`·`row_no` NULL로 생성, 후자는 422이고 미생성 |
| AC-LIST-REG-004 | 구역 표기가 없는 소극장 공연과, 구역이 `A,B`인 등록 요청 1건 | 구역과 설명을 비운 채 등록하고, 이어서 쉼표가 든 구역으로 등록 | 앞 요청은 `zone`과 설명이 NULL로 저장되고 `-`·`0` 같은 대체 문자열이 들어가지 않음. 뒤 요청은 422 `ZONE_COMMA_NOT_ALLOWED`이고 매물 미생성. `A 구역`·`A-1`처럼 쉼표 없는 표기는 그대로 저장됨 |
| AC-LIST-REG-005 | 공연기간이 2026-09-01~2026-09-30인 공연과 현재 시각 2026-09-10 12:00 | 회차 없이 등록 요청, `2026-10-05 19:30` 회차로 등록 요청, `2026-09-05 19:30` 회차로 등록 요청, `2026-09-12 19:30` 회차로 등록 요청을 각각 전송 | 회차 누락은 422, 기간 밖 회차는 `PERF-SESSION-005`에 따라 422, 기간 안이지만 이미 지난 회차는 `PERF-SESSION-007`에 따라 422이고 세 경우 모두 회차·매물 미생성. 마지막 요청만 성공하며 회차 확보 결과는 `PERF-SESSION-003`을 따름 |
| AC-LIST-REG-006 | 매물유형 `DUTCH` | 시작가 100,000·최저가 60,000·하락폭 10,000·간격 10분으로 등록, 이어서 최저가 120,000으로 등록 | 전자는 `listing_dutch` 1건 생성·`listing.price` 미사용, 후자는 422이고 미생성 |
| AC-LIST-REG-007 | 계좌·결제수단 둘 다 없는 판매자 A, 계좌만 있고 결제수단은 없는 판매자 B, 계좌·결제수단 둘 다 있는 판매자 C | A가 등록을 시도하고, 계좌만 인증한 뒤 재시도. B가 등록을 시도하고, 결제수단까지 등록한 뒤 재시도. C는 바로 등록하고, 계좌 없는 구매자 D로 하여금 그 매물을 수동구매·가격제안 결제·자동구매 각각으로 사게 함 | A의 첫 시도는 409 상태 충돌, 계좌만 인증한 재시도도 여전히 409(결제수단 없음), 둘 다 갖춘 뒤에야 성공. B의 첫 시도도 409, 결제수단 등록 후 성공. C의 등록은 처음부터 성공하고, D의 세 결제 경로 모두 계좌 미연결을 이유로 한 거부 0건 |
| AC-LIST-REG-008 | 정상 판매자, 정가 132,000원 지정석 공연 | 매수 21로 등록, 층 100으로 등록, 좌석번호 `[0]`로 등록, 정가 직접 입력 공연에서 정가 100,000,001원으로 등록 | 네 요청 모두 422 `VALIDATION_FAILED`이고 `fieldErrors[0].field`가 각각 `quantity`·`floor`·`seatNumbers`·`faceValue`이며 미생성. 매수 20·층 99·좌석번호 1·정가 100,000,000원은 생성 |
| AC-LIST-REG-009 | 정상 판매자, 파싱 성공 공연 | 키 K로 등록 요청을 보내고, 응답을 버린 채 같은 K·같은 본문으로 다시 보내고, 이어서 같은 K로 좌석번호만 바꾼 본문을 보내고, 마지막으로 키 없이 보냄 | 첫 두 요청은 같은 `listingId`의 201이고 `listing`은 1건. 세 번째는 409 `IDEMPOTENCY_KEY_REUSED`이고 추가 생성 없음. 키 없는 요청은 400 `IDEMPOTENCY_KEY_REQUIRED`이고 계좌 없는 판매자가 보내도 같은 400 |
| AC-LIST-SEAT-001 | 지정석 매물과 스탠딩 매물 각 1건 | 두 매물을 조회 | 지정석은 `row_no`에만, 스탠딩은 `entry_no`에만 값이 있고 두 컬럼이 각각 독립적으로 존재 |
| AC-LIST-SEAT-002 | 지정석 1매 매물과 스탠딩 2매 매물의 등록 폼 | 두 경우 모두 연석 보증에 `true`를 담아 전송 | 두 요청 모두 422, 폼에도 확인란이 노출되지 않음 |
| AC-LIST-SEAT-003 | 지정석 2매, 같은 회차·층·구역·열 | 좌석번호 5와 7로 연석 보증을 체크해 등록, 이어서 5와 5로 등록, 이어서 열이 다른 두 좌석으로 등록 | 첫 요청은 번호가 비연속이어도 `seller_attested_adjacent = true`로 생성, 나머지 두 요청은 422 |
| AC-LIST-SEAT-004 | 스탠딩 3매 매물 | 입장번호 11·12·13으로 등록 | `seller_attested_adjacent = false`로 저장되고 연석 검증을 수행하지 않음 |
| AC-LIST-PRICE-001 | 정가 132,000원으로 파싱된 등급을 가진 공연과 파싱에 실패한 공연 | 두 공연에 각각 매물을 등록한 뒤 카탈로그의 등급 정가가 150,000원으로 갱신됨 | 두 `listing` 모두 `face_value`가 non-null이고, 파싱 성공 건은 서버가 넣은 132,000원, 파싱 실패 건은 판매자 입력값이며, 갱신 후에도 두 값 모두 불변 |
| AC-LIST-PRICE-002 | `face_value` 132,000원인 일반매물 | 가격 140,000원으로 등록, 이어서 105,000원으로 등록한 뒤 140,000원으로 수정 | 첫 등록 422, 두 번째 등록 성공, 수정은 422이고 `price`는 105,000원 유지 |
| AC-LIST-PRICE-003 | `face_value` 132,000원 | 시작가 140,000원 더치 등록, 이어서 시작가 130,000·최저가 20,000원 더치 등록 | 전자는 422, 후자는 생성되고 최저가는 정가와 비교하지 않음 |
| AC-LIST-PRICE-004 | `pcseguidance` 파싱에 성공한 공연(등급 정가 132,000원)과 실패한 공연 | 성공 공연에 `face_value` 200,000원을 실어 등록하고, 실패 공연에 `face_value` 없이 등록한 뒤 값을 채워 재등록 | 성공 공연은 저장값 132,000원이고 요청 값 무시, 실패 공연의 누락 요청은 422이고 미생성, 값을 채운 요청은 외부 검증·관리자 승인 없이 등록됨 |
| AC-LIST-PRICE-005 | `face_value` 132,000원·현재가 105,000원인 매물 | 매물 카드를 조회 | 응답에 정가 132,000, 현재가 105,000, 할인율 -20%가 함께 포함되고, 실제 비율 20.45%가 버림되어 20으로 표시되며 할인율은 저장 컬럼이 아님 |
| AC-LIST-PRICE-006 | `face_value` 132,000원인 공연 | 일반매물을 가격 105,500원으로 등록, 이어서 105,000원으로 등록, 이어서 시작가 100,500·최저가 60,000원 더치 등록, 이어서 시작가 100,000·최저가 500원 더치 등록 | 105,500원 등록과 두 더치 등록은 모두 422이고 미생성, 105,000원 등록만 성공하며 저장된 모든 가격이 1,000의 배수이자 1,000 이상이어서 `AP-PAY-002`의 `total_amount >= 2` 불변식이 성립 |
| AC-LIST-DUTCH-001 | 시작가 100,000·최저가 60,000·하락폭 10,000·간격 10분·시작 후 25분 경과한 더치 매물 | 매물 상세를 조회 | 현재가 80,000원이 계산으로 반환되고 조회 전후로 `listing`·`listing_dutch`에 UPDATE가 발생하지 않음 |
| AC-LIST-DUTCH-002 | 여러 번 하락한 더치 매물 | 스키마와 하락 이력을 확인 | 가격 이력 테이블이 존재하지 않고, 시작가·하락폭·간격·시작시각으로 과거 임의 시점 가격을 재계산할 수 있음 |
| AC-LIST-DUTCH-003 | 현재가 80,000원 더치 매물과 90,000원·70,000원 일반매물 | 낮은가격순 정렬로 목록을 조회 | 70,000 → 80,000 → 90,000 순으로 반환되고 정렬 키가 저장된 더치 가격 컬럼이 아닌 SQL 수식 |
| AC-LIST-DUTCH-004 | 최근 한 조회 창(10초) 안에 하락 경계를 넘긴 `AVAILABLE` 더치 2건, 경계를 넘지 않은 1건, 이미 `SOLD`인 1건 | 틱이 1회 실행됨 | 대상 2건에만 매칭이 각각 별도 트랜잭션으로 1회씩 호출되고, 한 건이 예외로 롤백돼도 나머지 한 건은 정상 처리 |
| AC-LIST-DUTCH-005 | 같은 하락 경계가 연속한 두 틱의 10초 창에 모두 걸리는 더치 매물 | 두 틱이 연달아 실행됨 | 매칭이 2회 호출되지만 `order`는 최대 1건, 마지막 실행 시각이나 이벤트 큐 행이 생성되지 않음 |
| AC-LIST-DUTCH-006 | 하락 3회분 동안 서버가 중단됐던 더치 매물 | 서버 재시작 후 복구 스캔이 실행됨 | 밀린 3회 틱을 재생하지 않고 스캔이 현재 계산가로 매칭을 1회 실행 |
| AC-LIST-DUTCH-007 | 시작된 더치 매물 | 하락폭을 5,000원으로 바꾸는 수정과 `NORMAL`로 바꾸는 수정을 각각 요청 | 두 요청 모두 409이고 `listing_dutch` 값과 `listing.type`이 변경되지 않음 |
| AC-LIST-DUTCH-008 | 현재가가 서로 다른 활성 더치, 내려가는 중인 매물보다 싼 최저가 도달 더치, 같은 공연의 다른 매물 2건, `SOLD`·숨김·정책 정지·지난 회차 매물과 평점 `NULL` 판매자가 섞여 있음 | 공개 홈 피드를 `limit=3`으로 조회 | 제외 대상은 반환되지 않고 최저가 도달 및 같은 공연 매물은 포함되며, 전체 적격 집합에서 최저가 도달 여부 오름차순(내려가는 중이 먼저) → 현재가 오름차순 → 판매자 평점 내림차순(`NULL` 마지막) → listingId 오름차순으로 고른 최대 3건과 공통 `pricedAt`이 반환되고, 더 싼 최저가 도달 매물이 내려가는 중인 매물보다 뒤에 오며 listingId 중복이 없음 |
| AC-LIST-DUTCH-009 | 적격 더치 매물 4건이 최저가 도달 여부·현재가·평점으로 정렬돼 있고 그중 하나는 내려가는 중인 매물보다 싼 최저가 도달 매물임 | 공개 홈 피드를 `limit=2`로 조회한 뒤 받은 `nextCursor`로 다시 조회 | 1페이지 2건과 2페이지 2건이 겹치지도 빠지지도 않고 정렬 순서를 잇는다. 최저가 도달 매물은 더 싸도 2페이지에 온다. 2페이지의 `hasNext`는 거짓이고 `nextCursor`는 없다 |
| AC-LIST-HOME-001 | 방금 등록된 예약 시작 더치 매물 A와 10분 전 등록된 일반 매물 B가 있고 A의 옥션 시작 시각은 미래다 | 누구나 홈 최신 매물을 조회한다 | B만 목록에 있다. A는 시작 전이므로 담기지 않는다 |
| AC-LIST-HOME-002 | 등록 시각이 다른 판매 가능 매물 3건이 있음 | 홈 최신 매물을 `limit=2`로 조회한 뒤 받은 `nextCursor`로 다시 조회 | 1페이지 2건과 2페이지 1건이 등록 역순을 잇고 겹치지 않는다. 2페이지의 `hasNext`는 거짓이고 `nextCursor`는 없다 |
| AC-LIST-HOME-003 | 사용자 U가 판매 중인 매물 A와 다른 판매자의 매물 B가 있고, 둘은 각각 일반 매물 한 쌍과 진행 중인 더치 매물 한 쌍이다 | U의 토큰으로 홈 최신 매물과 홈 자동인하 피드를 조회한 뒤 토큰 없이 다시 조회 | 토큰을 실은 두 응답에는 B만 있고 A는 없다. 토큰 없는 두 응답에는 A와 B가 모두 있다 |
| AC-LIST-STATE-001 | 조건이 맞는 `ACTIVE` 에이전트 1건 | 매물 등록이 성공 | `listing`이 `AVAILABLE`로 저장되고 같은 트랜잭션에서 매칭이 1회 실행됨 |
| AC-LIST-STATE-002 | `AVAILABLE` 매물과 `PAYMENT_PENDING` 매물, `AVAILABLE`인 `NORMAL` 매물 1건과 `AVAILABLE`인 `DUTCH` 매물 1건, `AVAILABLE`인 `RESERVED`(지정석) 매물 1건 | 각각 가격 인하 수정을 요청하고, `AVAILABLE` 매물에는 어긋난 `version`으로도 요청하고, `PAYMENT_PENDING` 매물에 `description`만 바꾸는 요청과 `description` + `price`를 함께 바꾸는 요청을 각각 전송하고, `NORMAL` 매물을 `DUTCH`로 전환 요청하고, `DUTCH` 매물을 `NORMAL`로 전환 요청하고, 지정석 매물을 입장번호와 함께 스탠딩으로 전환 요청 | `AVAILABLE` 정상 요청만 성공하며 매칭을 재실행하고, `PAYMENT_PENDING` 요청과 `version` 불일치 요청은 409. `PAYMENT_PENDING`의 `description` 단독 수정은 200으로 성공하고 매칭 재실행 0회, 같은 상태에서 `description` + `price` 요청은 409(예외 미적용). `NORMAL → DUTCH` 전환은 200과 함께 `price NULL`·`negotiable false`·`listing_dutch` 신규 행, `DUTCH → NORMAL` 전환은 422이고 `listing.type` 불변. 지정석 → 스탠딩 전환은 200과 함께 `floor`·`row_no`·`seat_numbers`가 `NULL`로 비워지고 `entry_no`가 채워짐 |
| AC-LIST-STATE-003 | `AVAILABLE` 매물과 `SOLD` 매물 | 각각 판매자가 숨기기를 요청 | `AVAILABLE` 매물만 `deleted_at`이 non-null이 되고 `listing.status`는 `AVAILABLE` 그대로이며 `SUSPENDED_BY_POLICY`로 바뀌지 않음. `listing` 행과 그에 매달린 `price_offer`·`chat_room`·`chat_message`는 한 건도 삭제되지 않음. `SOLD` 요청은 409이며 주문 근거 데이터가 유지됨 |
| AC-LIST-STATE-009 | 가격제안·채팅 이력이 있는 `AVAILABLE` 매물 | 판매자가 영구 삭제를 요청한 뒤, 제3자가 매물 상세를 조회하고, 판매자 본인이 `GET /api/listings/mine`을 조회하고, 이어서 재활성화를 요청 | 영구 삭제 요청은 200이고 `listing` 행은 물리적으로 남아있음(price_offer·chat_room 참조 무결성 유지). 제3자 상세 조회는 404. 판매자 본인 목록에도 이 매물이 나타나지 않음(숨긴 매물과 다름). 재활성화 요청은 409이고 영구히 실패 |
| AC-LIST-STATE-006 | 임시 정지가 끝나 `seller_status`가 `ACTIVE`로 돌아온 판매자의 `SUSPENDED_BY_POLICY` 매물 | 기간 종료 시점을 지나 대기한 뒤, 제3자가 재활성화를 요청하고 이어서 판매자 본인이 요청 | 기간 종료만으로는 상태가 그대로이고 스케줄러의 전이 0건, 제3자 요청은 403, 판매자 본인 요청 시에만 `AVAILABLE`이 되며 그 즉시 매칭이 1회 실행됨 |
| AC-LIST-STATE-007 | `seller_status`가 `TEMPORARILY_SUSPENDED`인 판매자와, 제재 시점에 가격제안 수락으로 `RESERVED` 상태였던 그 판매자의 매물 1건, 그리고 조건이 맞는 `ACTIVE` 에이전트 1건 | 10분 예약이 만료되어 예약 만료 스케줄러가 매물을 복귀시킴 | `listing.status`가 `AVAILABLE`이 아니라 `SUSPENDED_BY_POLICY`로 기록되고, `reserved_buyer_id`·`reserved_until`은 비워지며, 매칭 실행 0회·`order` 0건. 같은 상황에서 판매자가 `ACTIVE`이면 `AVAILABLE`로 복귀하고 매칭이 1회 실행됨 |
| AC-LIST-STATE-008 | 같은 공연의 이미 시작한 회차를 지목한 `AVAILABLE` 매물 1건·`RESERVED` 매물 1건·`PAYMENT_PENDING` 매물 1건, 그리고 아직 시작하지 않은 회차의 `AVAILABLE` 매물 1건 | 회차 경과 매물 비활성 스케줄러가 1회 실행되고, 이어서 `RESERVED` 매물의 10분 예약이 만료되어 `AVAILABLE`로 복귀한 뒤 스케줄러가 다시 실행됨 | 첫 실행에서 지난 회차의 `AVAILABLE` 매물만 `LIST-STATE-003`과 같은 삭제·비활성 처리를 받아 `deleted_at`이 non-null이 되고, 나머지 세 건은 무변경. 비활성된 매물의 `listing.status`는 `AVAILABLE` 그대로이며 `SUSPENDED_BY_POLICY`로 바뀌지 않고, 검색 결과·수동 구매 대상·매칭 후보에서 모두 빠지되 판매자 본인 목록에는 `deletedAt`과 함께 남으며 새로운 `listing.status` 값은 생기지 않음. 두 번째 실행에서 복귀한 매물도 비활성 처리되며, 아직 시작하지 않은 회차의 매물은 끝까지 `deleted_at`이 NULL인 `AVAILABLE` 유지 |
| AC-LIST-DELIV-001 | 등록 요청 2건 | 하나는 거래방식 `PIN`·`SHIPPING`, 다른 하나는 거래방식 0개로 전송 | 전자는 `delivery` JSON에 두 값이 저장되고, 후자는 422이며 미생성 |
| AC-LIST-DELIV-002 | 거래방식 `SHIPPING`을 포함한 매물 | 배송비 10,000원을 지정한 등록 요청, 이어서 같은 값을 실은 수정 요청, 이어서 배송비 필드 없는 등록 | 두 배송비 포함 요청은 모두 400 형식 오류이고 `listing` 미생성·미변경, 배송비 없는 등록만 성공하며 체결 시 배송비는 `ESCROW-AMT-002`가 계산 |
| AC-LIST-OCR-001 | 좌석 정보가 선명하게 인쇄된 티켓 이미지 1장 | OCR 자동 채움 엔드포인트에 두 번 연속 제출 | 두 호출 모두 200이고, 두 호출 사이 `listing`·`performance_session`·`performance` 어디에도 행이 추가·변경되지 않음(재시도 안전) |
| AC-LIST-OCR-002 | 카탈로그에 있는 공연의 티켓 이미지와, 카탈로그에 없는 공연의 티켓 이미지 | 각각 OCR 자동 채움 요청 | 전자는 `performanceId`가 채워지고 나머지 필드(회차·좌석·정가)도 티켓에서 읽은 대로 채워짐, 후자는 `LIST-OCR-004`에 따라 `performanceId`를 포함한 모든 필드가 null(회차·좌석은 공연에 매인 값이라 공연을 특정하지 못하면 채우지 않음). 두 경우 모두 `quantity`는 응답 스키마에 없음 |
| AC-LIST-OCR-003 | OCR 자동 채움으로 좌석등급이 잘못 채워진 상태 | 판매자가 화면에서 좌석등급을 고쳐서 매물 등록을 제출 | 등록 요청은 판매자가 고친 값으로 처리되고, 검증 결과는 OCR을 거치지 않고 처음부터 그 값을 직접 입력했을 때와 완전히 동일 |
| AC-LIST-OCR-004 | 흐릿한 사진, 티켓이 아닌 사진, 모델 호출 타임아웃을 각각 유발하는 이미지 3장 | 각각 OCR 자동 채움 요청 | 세 요청 모두 200이고 모든 필드가 null이며 오류 코드가 없다. 화면은 "읽어낸 정보가 없어요"로 시작하는 안내 한 줄만 보이고 원인(사진 품질 등)을 적지 않으며, 입력란은 비어 있는 채로 직접 입력할 수 있다 |

## 11. 미결 사항

원본 설계 문서에 직접 근거가 없어 가정한 항목은 다음 다섯이다.

1. **더치 계수 수정 금지(`LIST-DUTCH-007`)** — 원본은 진행 중 더치 매물의 수정 가능 여부를 적지 않았다. 가격이 시간의 함수이고 이력을 저장하지 않는다는 §2.1의 전제를 지키려면 계수는 시작 후 불변이어야 하므로 수정 불가로 확정했다.
2. **판매자 수정·삭제의 허용 상태(`LIST-STATE-002`·`LIST-STATE-003`)** — 원본은 매물 수정이 매칭을 촉발한다고만 적고 어떤 상태에서 허용되는지는 적지 않았다. `RESERVED`·`PAYMENT_PENDING`·`SOLD`에서의 변경은 진행 중인 결제·예약의 스냅샷 근거를 흔들므로 `AVAILABLE` 한 상태로 한정했다. 단 `description`만 바꾸는 요청은 이 제한에서 뺐다(`LIST-STATE-002`) — 오타·설명 보완처럼 거래 조건과 무관한 실수를 고치자고 판매자가 예약·결제가 끝날 때까지 기다리게 하는 것은 지나치다고 판단했다. 가격·수량·좌석처럼 스냅샷에 실리는 필드는 여전히 `AVAILABLE`로만 한정한다.
3. **회차 경과 매물 비활성 스케줄러의 주기(`LIST-STATE-008`)** — 원본 설계 문서는 회차가 지난 매물을 언제 유통에서 빼는지도, 그 스캔 주기도 적지 않는다. 지난 회차 매물이 계속 팔리면 구매자가 쓸 수 없는 티켓을 사고 그 주문은 `AP-ORDER-003`의 분쟁 기간(공연 시작 +24시간)이 이미 끝난 채로 생기므로 비활성 처리는 있어야 한다. 주기는 더치 틱(`LIST-DUTCH-004`)과 같은 틱을 공유하는 것으로 확정했다. 새 주기 상수를 만들 이유가 없다. 더치 틱이 5초로 줄면서 이 스캔도 5초마다 돌지만 `ix_listing_recovery`를 타는 조회라 부담이 없다.
4. **배송비 입력 필드에 대한 응답(`LIST-DELIV-002`)** — 원본은 배송비가 플랫폼 상수라고만 적었다. 값을 조용히 무시하면 판매자가 반영됐다고 오해하므로 거절하는 쪽을 택했고, 스키마에 없는 필드이므로 `escrow-order-requirements.md` §1.2 (a)의 400을 적용한다.
5. **매물 가격의 1,000원 단위와 1,000원 하한(`LIST-PRICE-006`)** — 원본 설계 문서는 `listing.price`와 더치 시작가·최저가에 어떤 단위도 하한도 걸지 않는다. 그런데 `AP-PAY-002`는 "단가가 1,000원 단위이고 `quantity >= 1`이면 `total_amount >= 2`"라는 불변식을 근거로, 정확히 1원인 제공자 이력 항목을 GETIT 주문이 아닌 것으로 걸러낸다. 이 전제(단가가 1,000원 단위라는 것)를 실제로 강제하는 규칙이 어느 문서에도 없었다. 그 상태로는 1원짜리 매물 하나만 등록돼도 이 불변식이 깨져 대사 기준이 모호해진다. 그래서 이미 확정돼 있던 가격제안 단가의 1,000원 단위 조건(`OFFER-OFFER-004`)과 같은 눈금을 공개가격에도 그대로 적용하기로 했다. 즉 이 규칙 자체는 원본에 없던 것을 대사 불변식을 지키려고 새로 채택한 것이고, 값(1,000원)만은 원본이 이미 다른 곳에서 쓰던 상수를 그대로 가져온 것이다.
