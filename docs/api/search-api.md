# 검색 API 명세

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` §8(검색 필터), §12(검색 전용 챗봇)
> 요구사항: `docs/requirements/search-requirements.md` (동결된 35개 `SRCH-*` ID)
> 공통 규약 정본: `docs/api/trade-api.md` §1 (인증·페이지네이션·오류·시각·금액 표기)
> ERD: `docs/erd/getit-erd.md` (`listing`, `listing_dutch`, `performance`, `performance_session` 컬럼의 정본)
> 작성일: 2026-08-27

## 목차

- [1. 범위와 경계](#1-범위와-경계)
- [2. 공통 검색 조건](#2-공통-검색-조건)
- [3. 매물 검색](#3-매물-검색)
  - [GET /api/search/listings](#get-apisearchlistings)
- [4. 필터 옵션 조회](#4-필터-옵션-조회)
  - [GET /api/search/filter-options](#get-apisearchfilter-options)
- [5. 검색 전용 챗봇](#5-검색-전용-챗봇)
  - [POST /api/search/chat](#post-apisearchchat)
- [6. 요구사항 추적성](#6-요구사항-추적성)
- [7. 추가 결정](#7-추가-결정)

## 1. 범위와 경계

이 문서가 정의하는 엔드포인트는 정확히 세 개다.

```
GET  /api/search/listings         매물 검색(공개 읽기, 커서 페이지네이션)
GET  /api/search/filter-options   필터 드롭다운 옵션 집계
POST /api/search/chat             검색 전용 챗봇 질의
```

- 경로는 `### METHOD /api/...` 제목 한 줄로 시작한다. 표기·오류·페이지네이션·시각·금액 규약은 `docs/api/trade-api.md` §1이 정본이며 이 문서는 그것을 적용만 한다.
- **매물 데이터 자체와 DUTCH 현재가 계산식은 `docs/api/listing-api.md`가 정본이다.** 계산식 본문은 `listing-requirements.md` `LIST-DUTCH-001`에 있으며 이 문서는 그 값을 정렬 키와 목록 표시 가격으로 쓰는 관점만 정의한다(`SRCH-FLT-003`, `LIST-DUTCH-003`).
- **공연·회차 조회와 그 식별자 체계는 `docs/api/performance-catalog-api.md`가 정본이다.** 이 문서는 `performance.title`과 `performance_session.starts_at`을 검색 조건으로 대조하는 관점만 정의한다.
- 자동구매 에이전트의 조건 항목(`AP-REG-001`)은 검색 필터와 다른 집합이다. 두 곳이 공유하는 것은 앞번호 상한 판정 술어 하나뿐이며 그 정본은 `AP-MATCH-005`다(§2.4).
- 이 문서에는 스케줄러 등 내부 트리거가 없다. 검색은 조회 요청에만 반응하고 어떤 상태도 바꾸지 않는다.
- 새 테이블·새 컬럼을 만들지 않는다. 세 엔드포인트 모두 기존 `listing`·`listing_dutch`·`performance`·`performance_session` 행을 읽기만 한다. 자연어 원문과 대화 이력을 어느 테이블에도 저장하지 않는다(`SRCH-BOT-016`).

### 1.1 인증과 부수효과

| 엔드포인트 | 인증 | 부수효과 |
|---|---|---|
| `GET /api/search/listings` | 불필요(공개 읽기) | 없음 |
| `GET /api/search/filter-options` | 불필요(공개 읽기) | 없음 |
| `POST /api/search/chat` | `Authorization` 필수 | DB 변경 없음. 외부 LLM 호출 1회 |

공개 읽기 두 개는 공유 계약이 명시한 인증 예외다. 토큰이 있으면 검증하되 없다고 거부하지 않으며, 응답 내용은 토큰 유무에 따라 달라지지 않는다(검색은 `listing`의 공개 컬럼만 노출한다). 챗봇만 인증을 요구하는 이유는 §7의 추가 결정에 적는다.

세 엔드포인트 모두 상태를 바꾸지 않으므로 `version`도 `Idempotency-Key`도 요구하지 않는다.

---

## 2. 공통 검색 조건

### 2.1 필터 항목 (`SRCH-FLT-001`, `SRCH-FLT-010`, `SRCH-FLT-011`, `SRCH-FLT-012`, `SRCH-FLT-013`)

필터는 닫힌 집합이며 아래 열세 개뿐이다. 공연 선택 드롭다운도 열(row) 필터도 없다. 모든 조건은 서로 AND로 결합한다.

| # | 필터 | 쿼리 파라미터 | 대조 대상 컬럼 | 규칙 |
|---|---|---|---|---|
| 1 | 공연 일시 | `dateFrom`, `dateTo`, `time` | `performance_session.starts_at` | 날짜는 범위 조건, 시간대는 별개 조건이며 둘을 AND로 결합한다. 하나의 타임스탬프 범위로 합치지 않는다 |
| 2 | 좌석유형+등급 | `seatTypes`, `seatGrades` | `listing.seat_type`, `listing.seat_grade` | 복수 선택. 각 파라미터 안은 OR, 두 파라미터 사이는 AND |
| 3 | 층 | `floors` | `listing.floor` | 복수 선택. `seatTypes = [STANDING]`이면 옵션도 조건도 만들지 않는다 |
| 4 | 구역 | `zones` | `listing.zone` | 복수 선택. 판매자가 입력한 문자열 그대로 대조한다(`SRCH-FLT-008`) |
| 5 | 앞번호 상한 | `maxFrontNumber` | `listing.seat_numbers` / `listing.entry_no` | §2.4의 술어 |
| 6 | 수량 | `quantity` | `listing.quantity` | **정확히 일치**하는 매물만 남긴다(`SRCH-FLT-005`) |
| 7 | 연석만 보기 | `adjacentOnly` | `listing.seller_attested_adjacent`, `listing.seat_type` | `true`이면 `seat_type = 'RESERVED' AND seller_attested_adjacent = TRUE`. `STANDING`은 어떤 경우에도 포함하지 않는다(`SRCH-FLT-004`) |
| 8 | 검색어 | `keyword` | `performance.title`, `performance.venue_name`, `performance.cast_names`, `listing.description` | 네 필드 중 하나라도 부분 일치하면 통과. 나머지 필터와 AND(`SRCH-FLT-009`) |
| 9 | 거래방식 | `deliveryMethods` | `listing.delivery` | 복수 선택. 매물의 거래방식 배열과 **교집합이 하나라도 있으면** 통과 |
| 10 | 장르 | `genres` | `performance.genre` | 복수 선택. 각 값과 **문자열 완전 일치**. 값이 없는(NULL) 공연의 매물은 어떤 선택에도 걸리지 않는다(`SRCH-FLT-010`) |
| 11 | 공연 집합 | `performanceIds` | `performance.id` | 복수. 최대 30개. **챗봇 주제 판정(§5.8)이 만든 값을 다음 요청으로 옮기는 용도이며 사람이 고르는 드롭다운이 아니다.** 옵션 목록이 없고 자동 해제 대상도 아니다. 없는 식별자는 오류가 아니라 걸리는 매물이 없을 뿐이다(`SRCH-FLT-011`) |
| 12 | 장당 가격 상한 | `maxUnitPrice` | 유효단가(§2.2) | 조회 시각의 유효단가가 이 값 이하인 매물만. DUTCH는 그 시각의 현재가로 비교한다. 옵션 목록도 자동 해제도 없다(`SRCH-FLT-012`) |
| 13 | 관람연령 | `viewerAge` | `performance.min_age_months` | 관람자 만 나이. `min_age_months`가 `viewerAge × 12`보다 큰 공연의 매물만 뺀다. 관람연령을 모르는(NULL) 공연은 남긴다. 옵션 목록도 자동 해제도 없다(`SRCH-FLT-013`) |

모든 파라미터는 생략 가능하고, 생략하면 그 조건을 걸지 않는다. 복수 선택 파라미터는 콤마 구분 문자열이다(`floors=1,2`). 빈 문자열로 보낸 복수 선택 파라미터는 생략과 같게 취급한다. 같은 쿼리 키를 반복하면 해석이 모호하므로 `400 MALFORMED_REQUEST`로 거부한다.

- `seatTypes` 허용값: `RESERVED`, `STANDING`.
- `deliveryMethods` 허용값: `PIN`, `ONSITE`, `SHIPPING`, `OTHER`. UI 라벨은 `PIN` \| `현장` \| `배송` \| `기타`이며 라벨은 클라이언트가 붙인다.
- `time` 허용값: `MORNING`, `AFTERNOON`, `EVENING`. 경계는 §7의 추가 결정에 고정한다.
- `performanceIds`는 1 이상 정수의 콤마 목록이고 원소는 최대 30개다. 31개 이상은 `422 VALIDATION_FAILED`, 비정수는 `400 MALFORMED_REQUEST`다.
- `maxUnitPrice`는 원 단위 1 이상 정수이고 검증은 `quantity`와 같다(1 미만은 `422 VALIDATION_FAILED`).
- `viewerAge`는 1 이상 정수(만 나이)이고 검증은 `quantity`와 같다.
- `genres`에는 고정 허용값 집합이 **없다.** `performance.genre`에 적재된 문자열(`대중음악`, `뮤지컬` 등)을 그대로 쓰며 enum이 아니다(`SRCH-FLT-010`). 따라서 지금 매물이 없는 장르를 보내도 422가 아니라 **§4.3의 자동 해제 대상**이 되어 `clearedSelections`에 담기고 그 조건 없이 검색된다 — 다른 옵션형 필터와 같은 처리다(`SRCH-OPT-005`). 지금 매물이 있는 값은 §4의 `options.genres`가 알려준다. 구분자는 다른 복수 선택 파라미터와 같은 콤마이며, KOPIS 장르명에 콤마가 들어가지 않으므로 구분자가 값과 충돌하지 않는다.

### 2.2 결과 집합과 정렬 (`SRCH-FLT-002`, `SRCH-FLT-003`, `SRCH-FLT-006`)

- 결과에는 `listing.status = 'AVAILABLE' AND listing.deleted_at IS NULL`인 매물만 들어간다. `RESERVED`·`PAYMENT_PENDING`·`SUSPENDED_BY_POLICY`·`SOLD`와 비활성(소프트 삭제)된 매물은 결과와 옵션 집계 **양쪽에서** 제외한다(`listing.deleted_at`은 `listing-api.md` §5가 정본이다). 두 곳의 기준이 어긋나면 옵션 건수와 결과 건수가 달라진다.
- 정렬은 낮은가격순 하나뿐이다. `sort` 파라미터는 값 `PRICE_ASC`만 허용하며 생략 시 기본값도 `PRICE_ASC`다. 가격 상한은 `maxUnitPrice`(§2.1 #12) 하나이고, 가격 하한·구간 파라미터는 존재하지 않으므로 그런 이름의 쿼리 파라미터를 보내면 스키마에 없는 필드로서 `400 MALFORMED_REQUEST`다.
- 정렬 키는 **유효단가**다.
  - `listing.type = 'NORMAL'`이면 `listing.price`.
  - `listing.type = 'DUTCH'`이면 `LIST-DUTCH-001`의 계산식을 SQL 표현식으로 평가한 값이다. 계산에 쓰는 파라미터는 `listing_dutch.start_price`·`floor_price`·`step_amount`·`step_interval_sec`·`started_at`이며, 계산 결과를 DB에 쓰지 않으므로 정렬은 항상 **쿼리 실행 시각** 기준이다(`LIST-DUTCH-003`).
- 유효단가가 완전히 같은 매물끼리는 매물 판매자의 `user.review_score DESC`로 순서를 정한다(`review_score`가 `NULL`인 판매자는 가장 낮은 값 취급해 맨 뒤로 간다). 그마저 같으면 `listing.id ASC`다. 따라서 전체 정렬은 `유효단가 ASC, review_score DESC, listing.id ASC`다(2026-09-01 개정, `SRCH-FLT-002`).
  - 이건 순수 타이브레이크다. `review_score`를 가격과 합쳐 하나의 점수로 만들지 않으며, 가격 순서 자체는 이 규칙으로 절대 바뀌지 않는다. 정렬 선택지가 늘어난 것도 아니다 — `sort` 파라미터는 여전히 `PRICE_ASC` 하나뿐이고, 그 정렬 하나의 동점 처리 방식만 3단으로 확장됐다.
  - `review_score`는 `listing_dutch`의 유효단가처럼 조회 시점마다 재계산하는 값이 아니라 `user.review_score` 컬럼을 그대로 읽는다. 정렬에 추가되는 비용이 거의 없다.

### 2.3 커서 페이지네이션

공유 계약대로 `cursor`(불투명 문자열, 생략 가능)와 `limit`(기본 20, 최대 100)을 받고 응답에 `items`·`nextCursor`·`hasNext`를 담는다. 다만 정렬 축이 `created_at`이 아니므로 **`nextCursor`는 마지막 항목의 `(유효단가, review_score, id)`를 인코딩한다.** 정렬이 3단이므로 커서도 그 세 값을 전부 실어야 다음 페이지가 같은 지점에서 정확히 이어진다. 해석할 수 없는 커서는 `400 MALFORMED_REQUEST`, `limit > 100`이나 비정수는 `422 VALIDATION_FAILED`다.

DUTCH 매물의 유효단가는 페이지마다 다시 계산되므로, 페이지를 넘기는 동안 가격이 내려간 매물이 이미 지나온 위치로 이동해 다음 페이지에서 빠질 수 있다. 이는 계산 가격을 저장하지 않기로 한 `LIST-DUTCH-001`의 직접적 귀결이며, 커서를 보정하지 않는다.

### 2.4 앞번호 상한 술어 (`SRCH-FLT-007`)

`maxFrontNumber = N`인 요청에서 매물이 통과하는 조건은 다음과 같다.

- `seat_type = 'RESERVED'`: `seat_numbers` 배열의 **모든** 원소가 `N` 이하.
- `seat_type = 'STANDING'`: `entry_no` 배열의 **모든** 원소가 `N` 이하.

최솟값만 비교하지 않는다. 앞자리 1장과 뒷자리 1장을 묶은 2매 매물이 앞자리 조건을 통과해 버리기 때문이다. 이 술어는 `AP-MATCH-005`의 앞번호 상한 하위 규칙과 **같은 정의**이며, 검색과 자동구매 매칭이 같은 조건으로 서로 다른 매물 집합을 내놓지 않게 하는 것이 목적이다.

### 2.5 매물 요약 표현

세 엔드포인트가 반환하는 검색 결과 항목은 아래 필드로 고정한다. `listing`의 공개 컬럼과 조인한 공연·회차의 공개 컬럼만 담으며, 매물의 완전한 표현은 `docs/api/listing-api.md`가 정본이다.

```json
{
  "listingId": 5120,
  "type": "DUTCH",
  "performanceId": 88,
  "performanceTitle": "아이유 콘서트 : The Golden Hour",
  "genre": "대중음악",
  "sessionId": 341,
  "sessionStartsAt": "2026-09-12T19:00:00+09:00",
  "venueName": "올림픽공원 KSPO DOME",
  "seatType": "RESERVED",
  "seatGrade": "VIP",
  "floor": 1,
  "zone": "A",
  "rowNo": "12",
  "quantity": 2,
  "sellerAttestedAdjacent": true,
  "delivery": ["PIN", "ONSITE"],
  "unitPrice": 82000,
  "faceValue": 110000,
  "negotiable": false,
  "status": "AVAILABLE",
  "version": 0,
  "createdAt": "2026-09-08T10:22:31+09:00"
}
```

| 필드 | 근거 |
|---|---|
| `unitPrice` | `NORMAL`은 `listing.price`, `DUTCH`는 조회 시각의 계산 현재가다. 정렬 키와 같은 값이므로 목록 표시 가격과 정렬 순서가 어긋나지 않는다(`SRCH-FLT-003`) |
| `genre` | 조인한 `performance.genre`. 장르 필터의 대조 대상이자 목록에서 카테고리를 표시하는 값이다. 장르 미상 공연은 `null`이다. 이 필드가 없으면 클라이언트가 목록에 나온 공연마다 `GET /api/performances/{id}`를 따로 불러야 장르를 알 수 있다(`SRCH-FLT-010`) |
| `floor`·`zone`·`rowNo` | `STANDING` 매물에서는 `null`이다. 열은 표시값일 뿐 검색 조건이 아니다 |
| `version` | 목록에서 바로 구매·가격제안으로 넘어갈 때 필요한 동시성 토큰이다 |

`reserved_buyer_id`·`reserved_until`은 본인 노출 컬럼이므로 검색 응답에 넣지 않는다. `entry_no`·`seat_numbers`는 좌석 노출 정책상 매물 상세(`listing-api.md`)에서만 다루며 검색 목록에는 넣지 않는다 — 검색은 그 값을 조건으로 쓰기만 한다.

---

## 3. 매물 검색

### GET /api/search/listings

필터 열 항목으로 `AVAILABLE` 매물을 낮은가격순으로 조회한다.

- **액터**: 누구나(공개 읽기). 소유 조건 없음.
- **헤더**: 없음. `Authorization`은 선택이며 결과를 바꾸지 않는다.
- **`version`·`Idempotency-Key`**: 없음(조회 전용).

요청 — 쿼리 파라미터

| 파라미터 | 타입 | 필수 | 검증 |
|---|---|---|---|
| `dateFrom` | `YYYY-MM-DD` | N | `Asia/Seoul` 기준 날짜. `dateTo`와 함께 쓰면 `dateFrom <= dateTo` |
| `dateTo` | `YYYY-MM-DD` | N | 위와 동일 |
| `time` | enum | N | `MORNING` \| `AFTERNOON` \| `EVENING` |
| `seatTypes` | 콤마 목록 | N | `RESERVED` \| `STANDING` |
| `seatGrades` | 콤마 목록 | N | 각 30자 이하 문자열. 값 존재 여부는 옵션 집계가 보장한다 |
| `floors` | 콤마 목록(정수) | N | -10~99 정수. 지하는 음수다(`LIST-REG-008`) |
| `zones` | 콤마 목록 | N | 각 30자 이하 문자열 |
| `maxFrontNumber` | 정수 | N | 1 이상 |
| `quantity` | 정수 | N | 1 이상 |
| `adjacentOnly` | boolean | N | `true`일 때만 조건이 걸린다 |
| `keyword` | 문자열 | N | 1–200자. 챗봇 대체 경로(§5.6)가 원문 전체를 이 파라미터로 돌려주므로 §5.1 `query`와 같은 상한이다 |
| `deliveryMethods` | 콤마 목록 | N | `PIN` \| `ONSITE` \| `SHIPPING` \| `OTHER` |
| `genres` | 콤마 목록 | N | 각 50자 이하 문자열(`performance.genre`의 컬럼 길이). enum이 아니므로 미등록 값은 422가 아니라 §4.3의 자동 해제 대상이다 |
| `performanceIds` | 콤마 목록(정수) | N | 1 이상 정수, 최대 30개. 챗봇 응답의 `interpretation.filters`에서 온다(§5.8) |
| `maxUnitPrice` | 정수 | N | 원 단위 1 이상. 장당 유효단가 상한 |
| `viewerAge` | 정수 | N | 1 이상. 관람자 만 나이 |
| `sort` | enum | N | `PRICE_ASC`만 허용. 기본값 `PRICE_ASC` |
| `cursor` | 문자열 | N | 불투명 커서 |
| `limit` | 정수 | N | 기본 20, 최대 100 |

예시

```
GET /api/search/listings?dateFrom=2026-09-12&dateTo=2026-09-13&time=EVENING
    &seatTypes=RESERVED&seatGrades=VIP&floors=1&zones=A&quantity=2
    &adjacentOnly=true&deliveryMethods=PIN,ONSITE&genres=대중음악&sort=PRICE_ASC&limit=20
```

응답 `200 OK`

```json
{
  "items": [
    {
      "listingId": 5120,
      "type": "DUTCH",
      "performanceId": 88,
      "performanceTitle": "아이유 콘서트 : The Golden Hour",
      "genre": "대중음악",
      "sessionId": 341,
      "sessionStartsAt": "2026-09-12T19:00:00+09:00",
      "venueName": "올림픽공원 KSPO DOME",
      "seatType": "RESERVED",
      "seatGrade": "VIP",
      "floor": 1,
      "zone": "A",
      "rowNo": "12",
      "quantity": 2,
      "sellerAttestedAdjacent": true,
      "delivery": ["PIN", "ONSITE"],
      "unitPrice": 82000,
      "faceValue": 110000,
      "negotiable": false,
      "status": "AVAILABLE",
      "version": 0,
      "createdAt": "2026-09-08T10:22:31+09:00"
    },
    {
      "listingId": 4977,
      "type": "NORMAL",
      "performanceId": 88,
      "performanceTitle": "아이유 콘서트 : The Golden Hour",
      "genre": "대중음악",
      "sessionId": 341,
      "sessionStartsAt": "2026-09-12T19:00:00+09:00",
      "venueName": "올림픽공원 KSPO DOME",
      "seatType": "RESERVED",
      "seatGrade": "VIP",
      "floor": 1,
      "zone": "A",
      "rowNo": "3",
      "quantity": 2,
      "sellerAttestedAdjacent": true,
      "delivery": ["PIN"],
      "unitPrice": 99000,
      "faceValue": 110000,
      "negotiable": true,
      "status": "AVAILABLE",
      "version": 1,
      "createdAt": "2026-09-07T21:04:10+09:00"
    }
  ],
  "nextCursor": "eyJ1bml0UHJpY2UiOjk5MDAwLCJyZXZpZXdTY29yZSI6NC44LCJpZCI6NDk3N30",
  "hasNext": true,
  "clearedSelections": []
}
```

`clearedSelections`는 `SRCH-OPT-005`의 자동 해제 결과다. §4.3의 규칙이 이 엔드포인트에도 그대로 적용되며, 해제된 조건 없이 그대로 검색된 요청에서는 빈 배열이다.

상태·`version` 선행조건: 없음. 조회 시점에 `AVAILABLE`인 행만 읽는다.

부수효과: 없음. DB 쓰기·알림·외부 호출이 모두 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 커서 해석 실패, 스키마에 없는 쿼리 파라미터(가격 하한 등), 키 중복, `limit` 이외 정수 파라미터에 비정수 문자열 |
| `VALIDATION_FAILED` | 422 | `limit`이 1~100 밖이거나 비정수, 잘못된 날짜·`dateFrom > dateTo`, 허용 enum·boolean·문자열 길이 위반, 정수 범위·양수 조건 위반 |
| `RATE_LIMITED` | 429 | 호출 제한 초과 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: SRCH-FLT-001 ~ SRCH-FLT-013, SRCH-OPT-005(자동 해제 후 재검색)

---

## 4. 필터 옵션 조회

### GET /api/search/filter-options

지금 실제로 `AVAILABLE` 매물이 있는 값만으로 드롭다운 옵션을 만든다. 드롭다운은 "고를 수 있는 값의 목록"이 아니라 "지금 매물이 있는 값의 목록"이며, 이 성질이 결과 0건인 조합을 구조적으로 없앤다(`SRCH-OPT-001`).

- **액터**: 누구나(공개 읽기). 소유 조건 없음.
- **헤더**: 없음.
- **`version`·`Idempotency-Key`**: 없음(조회 전용).

요청 — 쿼리 파라미터는 §3의 필터 열 항목과 **완전히 같다.** 클라이언트는 현재 화면의 필터 상태를 그대로 이 엔드포인트에도 보낸다. `sort`·`cursor`·`limit`은 옵션 집계와 무관하므로 받지 않으며, 보내면 `400 MALFORMED_REQUEST`다.

```
GET /api/search/filter-options?dateFrom=2026-09-12&dateTo=2026-09-13&time=EVENING
    &seatTypes=RESERVED&seatGrades=VIP&floors=1&quantity=2&adjacentOnly=true&genres=대중음악
```

### 4.1 집계 규칙 (`SRCH-OPT-002`, `SRCH-OPT-003`, `SRCH-OPT-004`, `SRCH-OPT-006`)

- 각 옵션 목록은 **자기 자신을 뺀 나머지 필터를 모두 적용한 상태**에서 집계한다. 예를 들어 `floors` 목록은 일시·등급·구역·수량·거래방식·앞번호·연석·검색어 조건을 적용하고 층 조건만 제외한 뒤 `GROUP BY listing.floor`로 센다. 자기 조건까지 적용하면 이미 고른 층 하나만 남아 다른 층으로 옮겨갈 수 없다.
- 필터당 쿼리 1번이고 **집계 1회당 6~7번**이다. 자동 해제가 없으면 요청당 집계 1회이며, §4.3에서 선택값이 해제된 경우에만 다시 집계한다. 옵션을 갖는 필터는 공연 일시·좌석유형+등급·층·구역·수량·거래방식·장르 일곱 개이며, `seatTypes = [STANDING]`이면 층 목록을 만들지 않으므로 여섯 번이다. 앞번호 상한·연석만 보기·검색어·공연 집합·가격 상한은 사람이 고르는 열거 값이 아니므로 옵션 목록을 만들지 않는다. 공연 집합은 다른 목록의 집계에 조건으로만 적용한다(`SRCH-FLT-011`). `totalCount`는 수량 자기 제외 집계에서 적용 수량의 건수를 합산하므로 별도 COUNT 쿼리를 요구하지 않는다.
- 공연 일시 옵션은 한 번의 `GROUP BY DATE(starts_at), 시간대` 집계로 `dates`와 `timeSlots` 두 목록을 함께 만든다. 두 목록은 같은 결과 집합의 서로 다른 투영이므로 쿼리는 하나다.
- **집계 결과를 캐시하지 않는다**(`SRCH-OPT-003`). 매물이 실시간으로 사라지는 서비스라서, 캐시는 이미 팔린 매물에서 뽑힌 유령 옵션을 남기고 사용자가 그것을 고르면 결과 0건이 나온다. 따라서 매 요청 집계를 수행한다. 응답에 `Cache-Control: no-store`를 붙인다.
- 모든 옵션에 `count`(그 값을 골랐을 때의 매물 건수)를 함께 담는다. 라벨 `1층 (1F) · 12`는 `{ "value": 1, "label": "1층 (1F)", "count": 12 }`로 조립한다.
- 등급 → 층 → 구역의 연쇄는 이 집계 규칙이 만들어내는 결과이며 별도의 규칙 테이블이 없다(`SRCH-OPT-004`). 등급을 고르면 `floors` 목록이 그 등급 매물이 있는 층으로 줄고, 층을 고르면 `zones` 목록이 그 층의 구역으로 준다.
- 집계 대상은 검색 결과와 같은 `status = 'AVAILABLE' AND deleted_at IS NULL` 조건이다(`SRCH-FLT-006`). 두 곳의 기준이 같아야 옵션 건수와 결과 건수가 일치한다.

### 4.2 응답

`200 OK`

```json
{
  "totalCount": 27,
  "options": {
    "dates": [
      { "value": "2026-09-12", "label": "9월 12일 (토)", "count": 18 },
      { "value": "2026-09-13", "label": "9월 13일 (일)", "count": 9 }
    ],
    "timeSlots": [
      { "value": "AFTERNOON", "label": "낮 공연", "count": 11 },
      { "value": "EVENING", "label": "저녁 공연", "count": 16 }
    ],
    "seatGrades": [
      { "seatType": "RESERVED", "value": "VIP", "label": "지정석 VIP", "count": 12 },
      { "seatType": "RESERVED", "value": "R", "label": "지정석 R", "count": 9 },
      { "seatType": "STANDING", "value": "스탠딩 A", "label": "스탠딩 A", "count": 6 }
    ],
    "floors": [
      { "value": 1, "label": "1층 (1F)", "count": 12 },
      { "value": 2, "label": "2층 (2F)", "count": 4 }
    ],
    "zones": [
      { "value": "A", "label": "A", "count": 7 },
      { "value": "B", "label": "B", "count": 5 }
    ],
    "quantities": [
      { "value": 1, "label": "1매", "count": 8 },
      { "value": 2, "label": "2매", "count": 14 },
      { "value": 4, "label": "4매", "count": 1 }
    ],
    "deliveryMethods": [
      { "value": "PIN", "label": "PIN", "count": 19 },
      { "value": "ONSITE", "label": "현장", "count": 11 },
      { "value": "SHIPPING", "label": "배송", "count": 3 }
    ],
    "genres": [
      { "value": "대중음악", "label": "대중음악", "count": 21 },
      { "value": "뮤지컬", "label": "뮤지컬", "count": 6 }
    ]
  },
  "clearedSelections": [
    { "filter": "zones", "value": "C", "reason": "OPTION_DISAPPEARED" }
  ],
  "appliedFilters": {
    "dateFrom": "2026-09-12",
    "dateTo": "2026-09-13",
    "time": "EVENING",
    "seatTypes": ["RESERVED"],
    "seatGrades": ["VIP"],
    "floors": [1],
    "zones": [],
    "maxFrontNumber": null,
    "quantity": 2,
    "adjacentOnly": true,
    "keyword": null,
    "deliveryMethods": [],
    "genres": []
  }
}
```

| 필드 | 의미 |
|---|---|
| `totalCount` | `appliedFilters`(= 해제 반영 후 조건) 전체를 적용했을 때의 매물 건수. 검색 결과 건수와 항상 같다 |
| `options.<필터>[]` | 그 필터를 제외한 나머지 조건으로 집계한 값·라벨·건수. **자기 자신을 뺀 집계이므로 `count`의 합은 `totalCount`와 다를 수 있다** |
| `options.floors` | `seatTypes`가 `["STANDING"]`일 때는 키 자체를 내보내지 않는다. 클라이언트는 키 부재로 층 드롭다운 비노출을 판정한다 |
| `options.seatGrades[].seatType` | 등급은 좌석유형과 함께 고르므로 항목마다 소속 좌석유형을 함께 담는다 |
| `options.genres` | 지금 매물이 있는 장르만 담는다. 라벨은 값과 같다 — 적재 문자열이 이미 사람이 읽는 한국어다. 클라이언트의 카테고리 탭은 이 목록으로 그린다. 탭 목록을 클라이언트에 하드코딩하면 KOPIS 장르가 늘거나 표기가 바뀔 때 항상 0건인 탭이 생긴다 |
| `clearedSelections` | §4.3 |
| `appliedFilters` | 자동 해제를 반영한 **실제로 적용된** 조건. 클라이언트는 이 값으로 화면 필터 상태를 덮어써 서버와 동기화한다 |

라벨 문자열은 서버가 조립한다. `dates`의 요일, `timeSlots`·`deliveryMethods`의 한국어 라벨, `seatGrades`의 좌석유형 접두어가 여기 해당하며, 클라이언트가 건수 표기(`· 12`)를 덧붙인다.

### 4.3 사라진 선택값의 자동 해제 (`SRCH-OPT-005`)

`GET /api/search/filter-options`와 `GET /api/search/listings` 두 엔드포인트가 **같은 규칙**을 쓴다.

1. 요청에 담긴 옵션형 조건값 각각이 자기 자신을 뺀 집계 결과에 아직 존재하는지 확인한다. 대상은 `dateFrom`·`dateTo`·`time`·`seatTypes`·`seatGrades`·`floors`·`zones`·`quantity`·`deliveryMethods`·`genres`다.
   - `dateFrom`·`dateTo`는 개별 날짜의 정확 일치가 아니라 **범위 안 날짜 존재 여부**로 판단한다. 12~13일 범위에서 13일 회차가 없어도 12일 회차가 있으면 두 경계를 유지한다(`SRCH-OPT-005`, `AC-SRCH-FLT-001`). 범위 안 날짜가 전혀 없으면 두 경계를 해제한다.
   - `seatTypes = [STANDING]`일 때 전달된 `floors`는 조건에 쓰지 않고 해제 결과에 담는다.
   - `GET /api/search/listings`는 **고른 값이 있는 축만** 집계한다. 옵션 목록을 돌려주지 않으므로 나머지 축은 세어도 쓸 곳이 없다. 조건이 없으면 집계 쿼리도 없다.
2. 존재하지 않는 값은 조건에서 **자동으로 제거한다.** 복수 선택 필터는 사라진 원소만 빼고 남은 원소를 유지하며, 원소가 모두 사라지면 그 필터 전체가 해제된다.
3. 해제된 항목을 `clearedSelections`에 `{ filter, value, reason }`으로 담는다. `reason`은 `OPTION_DISAPPEARED` 하나뿐이다. 클라이언트는 이 배열이 비어 있지 않으면 토스트를 띄운다.
4. **한 회차에 한 축까지만 해제한다.** 사라진 값이 두 축 이상에 걸쳐 있으면 아무것도 해제하지 않고 현재 조건 그대로 0건을 반환한다(`clearedSelections`는 빈 배열이다). 자기 제외 집계는 교집합이 0이면 모든 축에서 비므로, 전부 제거하면 조건을 여러 개 건 요청이 조건과 무관한 전체 목록을 받게 된다. `dateFrom`·`dateTo`는 날짜 범위 하나이므로 함께 빠져도 한 축이다. 1번의 `seatTypes = [STANDING]` + `floors` 제거는 유령 옵션이 아니라 구조적 제거이므로 이 축 수에 세지 않는다.
5. **남은 조건으로 집계와 검색을 그대로 수행해 같은 응답에 담는다.** 한 축을 제거하면 다시 집계하며, 더 이상 해제할 값이 없으면 끝낸다. 제거된 값을 다시 넣지 않으므로 반복은 유한하다. 사용자가 다시 요청할 필요가 없다.

`maxFrontNumber`·`adjacentOnly`·`keyword`·`performanceIds`·`maxUnitPrice`·`viewerAge`는 옵션 목록에서 고르는 값이 아니므로 해제 대상이 아니다. 공연 집합이 빠지면 주제가 통째로 사라지므로, 넣은 공연의 매물이 모두 팔렸다면 0건이 맞는 답이다(`SRCH-FLT-011`). 앞의 세 조건 때문에 결과가 0건이 되는 것은 사용자가 직접 입력한 값의 결과이며 유령 옵션이 아니다.

부수효과: 없음.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 스키마에 없는 쿼리 파라미터(`sort`·`cursor`·`limit` 포함), 정수 파라미터에 비정수 문자열 |
| `VALIDATION_FAILED` | 422 | `dateFrom > dateTo`, `time`·`seatTypes`·`deliveryMethods`의 허용 enum 위반, `maxFrontNumber`·`quantity`·`maxUnitPrice`·`viewerAge` 1 미만, `keyword`·`genres` 원소 길이 위반, `performanceIds` 11개 이상 |
| `RATE_LIMITED` | 429 | 호출 제한 초과 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: SRCH-OPT-001, SRCH-OPT-002, SRCH-OPT-003, SRCH-OPT-004, SRCH-OPT-005, SRCH-OPT-006, SRCH-FLT-006, SRCH-FLT-010, SRCH-FLT-011, SRCH-FLT-012, SRCH-FLT-013

---

## 5. 검색 전용 챗봇

### POST /api/search/chat

한국어 문장 하나를 검색 조건으로 바꿔 §3과 **동일한 검색 서비스**를 호출하고, 해석된 필터 칩·미지원 표현·검색 결과를 한 응답에 담아 돌려준다.

- **액터**: `USER`(구매자). 소유 조건 없음(어떤 리소스도 소유하지 않는 조회다).
- **헤더**: `Authorization` 필수.
- **`version`·`Idempotency-Key`**: 없음(상태를 바꾸지 않는다).
- **대화 상태 없음**: 요청 하나가 곧 요청 전부다. 이전 대화나 이전 검색 조건을 이어받지 않으며 대화 식별자 파라미터가 존재하지 않는다(`SRCH-BOT-011`). 원문과 이력을 어느 저장소에도 남기지 않는다(`SRCH-BOT-016`).

### 5.1 요청

```json
{
  "query": "이번 주말 아이유 VIP 1층 연석 2장 싼 것부터",
  "limit": 20
}
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `query` | Y | 1–200자 문자열. 공백만 있는 값은 빈 값으로 본다. 위반 시 `422 CHAT_QUERY_INVALID`이며 **모델을 호출하지 않는다**(`SRCH-BOT-003`) |
| `limit` | N | 기본 20, 최대 100. 초과는 `422 VALIDATION_FAILED` |

`cursor`는 받지 않는다. 다음 페이지는 응답의 `interpretation.filters`를 그대로 `GET /api/search/listings`에 실어 커서로 이어 가며, 그때부터는 수동 필터 검색과 완전히 같은 요청이다.

### 5.2 처리 7단계

| 단계 | 하는 일 | 요구사항 |
|---|---|---|
| 1 | 입력 길이·형식 검증. 통과하지 못하면 모델을 호출하지 않고 422로 거부한다 | SRCH-BOT-003 |
| 2 | 시스템 프롬프트에 현재 시각(`Asia/Seoul`, ISO-8601 `+09:00`)과 §5.3의 슬롯 스키마를 넣어 모델을 Structured Outputs 모드로 **한 번** 호출한다. 엔드포인트와 모델은 설정값이며 기본값은 SSAFY GMS 프록시와 `gpt-5.4-mini`다(`backend/.env.example`). 제한시간 6초, 재시도 없음 | SRCH-BOT-002, SRCH-BOT-010, SRCH-BOT-017 |
| 3 | 서버가 허용 필드·타입·enum만 통과시킨다. 위반이 하나라도 있으면 스키마 위반으로 §5.6의 대체 경로로 넘어간다 | SRCH-BOT-006 |
| 4 | 서버가 문자열 값을 DB의 공연·회차·등급·거래방식·장르와 대조한다. 존재하지 않는 값은 조건에서 빼고 `unresolvedValues`로 알린다. 조건 전체를 실패시키지 않는다 | SRCH-BOT-007 |
| 4-1 | `themeQuery`가 있으면 4단계까지 해석된 나머지 조건을 통과한 공연 안에서 주제를 판정해(§5.8) 공연 집합을 만든다. 재정렬 1회와 범위가 클 때만 임베딩 1회, 판정 시작부터 센 마감, 재시도 없음. 실패해도 대체 경로로 가지 않는다 | SRCH-BOT-022, SRCH-BOT-024 |
| 5 | 검증된 조건으로 §3과 같은 검색 서비스를 호출한다. 챗봇 전용 쿼리 경로를 만들지 않으므로 §2·§4의 규칙이 그대로 적용된다 | SRCH-BOT-008 |
| 6 | 해석 결과를 필터 칩으로 조립한다 | SRCH-BOT-009 |
| 7 | 칩·미지원 표현·미해석 값·검색 결과를 한 응답에 담아 반환한다 | SRCH-BOT-009 |

**LLM은 DB에 접근하지 않는다**(`SRCH-BOT-004`). 슬롯 호출에서 모델에게 주는 것은 사용자 문장·현재 시각·슬롯 스키마뿐이고, 4-1의 재정렬 호출에서는 서버가 고른 후보의 제목·장르·줄거리 목록뿐이며 모델은 목록 순번과 근거 구절만 돌려준다. 어느 호출에도 도구 호출도 DB 커넥션도 주지 않는다. 모델은 문자열과 정해진 enum만 반환하며 DB 식별자를 만들지 않는다. 문자열을 실제 DB 값으로 해석하는 일은 전부 4단계의 서버가 한다. 모델이 `performanceId` 같은 식별자 필드를 반환하면 허용 필드가 아니므로 3단계에서 스키마 위반이다.

**LLM 출력을 SQL이나 실행 명령으로 해석하지 않는다**(`SRCH-BOT-019`). 통과한 값은 전부 파라미터 바인딩으로만 쿼리에 들어가므로, 사용자 입력에 프롬프트 인젝션이 섞여도 검증된 검색 조건 밖의 동작은 일어나지 않는다. 에이전트 등록·구매·상담·SQL 생성 요청은 조건 변환을 수행하지 않고 미지원 표현으로 알린다(`SRCH-BOT-001`).

### 5.3 모델 출력 슬롯 스키마 (`SRCH-BOT-005`)

Structured Outputs로 강제하는 스키마는 아래 열아홉 키로 **고정**한다(`themeQuery`·`maxUnitPrice`·`viewerAge`는 2026-09-25 추가). 스키마에 없는 키는 어떤 이유로도 추가하지 않으며, 필터가 늘어나면 스키마를 함께 늘리는 것이 유일한 확장 방법이다.

```json
{
  "performanceQuery": "아이유",
  "dateFrom": "2026-09-12",
  "dateTo": "2026-09-13",
  "time": null,
  "seatTypes": ["RESERVED"],
  "seatGrades": ["VIP"],
  "floors": [1],
  "zones": [],
  "maxFrontNumber": null,
  "quantity": 2,
  "adjacentOnly": true,
  "deliveryMethods": [],
  "genres": [],
  "keyword": null,
  "themeQuery": null,
  "maxUnitPrice": null,
  "viewerAge": null,
  "sort": "PRICE_ASC",
  "unsupportedExpressions": []
}
```

3단계의 허용 필드·타입·enum 검증표다. 하나라도 위반하면 §5.6으로 넘어간다.

| 키 | 타입 | 허용값 | 대응 필터 |
|---|---|---|---|
| `performanceQuery` | `string` \| `null` | 1–100자 | **검색어**(§5.4) |
| `dateFrom` | `string` \| `null` | `YYYY-MM-DD` | 공연 일시 |
| `dateTo` | `string` \| `null` | `YYYY-MM-DD`, `dateFrom` 이상 | 공연 일시 |
| `time` | `string` \| `null` | `MORNING` \| `AFTERNOON` \| `EVENING` | 공연 일시 |
| `seatTypes` | `string[]` | `RESERVED` \| `STANDING` | 좌석유형+등급 |
| `seatGrades` | `string[]` | 각 1–30자 | 좌석유형+등급 |
| `floors` | `integer[]` | 각 -10~99 | 층. 지하는 음수 |
| `zones` | `string[]` | 각 1–30자 | 구역 |
| `maxFrontNumber` | `integer` \| `null` | 1 이상 | 앞번호 상한 |
| `quantity` | `integer` \| `null` | 1 이상 | 수량 |
| `adjacentOnly` | `boolean` | `true` \| `false` | 연석만 보기 |
| `deliveryMethods` | `string[]` | `PIN` \| `ONSITE` \| `SHIPPING` \| `OTHER` | 거래방식 |
| `genres` | `string[]` | 각 1–50자. enum 아님 | 장르 |
| `keyword` | `string` \| `null` | 1–100자 | 검색어 |
| `themeQuery` | `string` \| `null` | 1–100자 | **공연 집합**(서버가 §5.8로 해석). 줄거리·분위기·주제를 말한 부분만 담는다 |
| `maxUnitPrice` | `integer` \| `null` | 1 이상(원) | 장당 가격 상한. 총액과 매수를 함께 말하면 장당으로 나눈 값 |
| `viewerAge` | `integer` \| `null` | 1 이상(만 나이) | 관람연령. 동반자 중 가장 어린 사람의 나이. 나이 없는 `아이`·`어린이`·`초등학생`은 7, `유아`·`미취학`·`아기`는 3(`SRCH-BOT-025`) |
| `sort` | `string` | `PRICE_ASC`만 허용 | 정렬 지정(필터 아님) |
| `unsupportedExpressions` | `string[]` | 각 1–50자 | 응답 구성 요소(필터 아님) |

`unsupportedExpressions`와 `sort`를 뺀 열일곱 키가 열세 필터에 대응한다 — `performanceQuery`·`keyword`가 검색어에, `maxUnitPrice`가 장당 가격 상한에, `viewerAge`가 관람연령에, `dateFrom`·`dateTo`·`time`이 공연 일시에, `seatTypes`·`seatGrades`가 좌석유형+등급에, `themeQuery`가 서버 해석을 거쳐 공연 집합에, 나머지 일곱이 각각 하나씩이다.

배열 슬롯의 빈 배열과 스칼라 슬롯의 `null`은 "조건 없음"이라는 같은 뜻이다. `sort`는 허용값이 하나뿐이므로 실질적으로 상수이며, `PRICE_DESC` 같은 값이 오면 enum 위반으로 §5.6이 작동한다.

### 5.4 `performanceQuery`의 매핑

공연은 필터 항목이 아니므로(`SRCH-FLT-001`) **`performanceQuery`는 검색어 조건(`SRCH-FLT-009`)으로 매핑한다.** 즉 `performance.title`·`performance.venue_name`·`performance.cast_names`·`listing.description`을 대상으로 대조한다. 배우·가수 이름도 이 슬롯으로 온다. 전용 공연 필터나 `performanceId` 조건을 만들지 않는다.

`performanceQuery`와 `keyword`가 둘 다 채워지면 **`performanceQuery`가 검색어가 되고 `keyword`는 조건에 넣지 않는다.** 남은 `keyword`는 `unsupportedExpressions`에 `NO_CRITERION`으로 알린다. `GET /api/search/listings`의 검색어 파라미터가 하나뿐이라 두 검색어를 AND로 걸면 `interpretation.filters`를 그대로 다음 요청에 실을 수 없기 때문이다(§5.1). 슬롯을 둘로 나눠 둔 이유는 모델이 공연명으로 지목한 부분과 그 밖의 자유 검색어를 구분해 반환하는 편이 필터 칩 표시에 유리하기 때문이며, 서버 쪽 조건으로는 같은 술어다.

공연명이 없으면(`performanceQuery = null`) 나머지 조건으로 전체 매물을 검색하고, 여러 공연과 일치하면 모두 반환한다. 공연을 하나로 좁히라고 되묻지 않는다 — 되묻는 순간 단일 요청 방식이 무너진다(`SRCH-BOT-015`).

### 5.5 상대 시간 해석 (`SRCH-BOT-010`)

모델은 시계를 갖고 있지 않다. 서버가 2단계에서 프롬프트에 현재 시각을 `Asia/Seoul` 기준 ISO-8601 `+09:00`으로 넣고, 모델은 `이번 주말`·`내일 저녁` 같은 표현을 절대 날짜 범위(`dateFrom`·`dateTo`)와 `time`으로 바꿔 반환한다.

현재 시각 아래에 서버가 계산한 기준 날짜(오늘·내일·모레·이번 주·이번 주말·다음 주·다음 주말·이번 달·다음 달, 주는 월요일 시작)를 함께 넣는다(SRCH-BOT-010). 현재 시각이 `2026-09-10T21:00:00+09:00`이고 입력이 `이번 주말`이면 `dateFrom = "2026-09-12"`, `dateTo = "2026-09-13"`이다. 변환 결과도 3단계·4단계의 검증을 다시 통과해야 하며, 통과하지 못하면 §5.6이 작동한다.

`time`의 시간대 경계는 §7의 추가 결정에 고정한 값을 프롬프트에도 그대로 넣는다. 서버 조건과 모델 해석이 같은 경계를 쓰게 하기 위해서다.

### 5.6 해석 원칙과 미지원 표현

| 입력 유형 | 처리 | 요구사항 |
|---|---|---|
| 의미가 하나로 확정되는 표현(`싼 것` → `sort = PRICE_ASC`, `연석` → `adjacentOnly = true`) | 필터 값으로 정규화한다 | SRCH-BOT-012 |
| 기준이 없는 표현(`좋은 자리`, `앞쪽`, `적당한 가격`) | 어떤 숫자 조건도 만들지 않고 `unsupportedExpressions`에 담는다. `앞쪽`을 앞번호 상한 10으로 바꾸는 추측은 사용자가 요청하지 않은 조건을 몰래 거는 것이며, 그 조건 때문에 빠진 매물을 사용자는 볼 수 없다 | SRCH-BOT-013 |
| 같이 볼 사람의 나이(`7살 아이랑`, `중학생 딸이랑`, `아이랑`) | `viewerAge`에 만 나이를 담아 관람연령 필터로 건다(`SRCH-FLT-013`). 칩 라벨은 `만 7세 관람 가능`이다 | SRCH-BOT-025 |
| 금액이 있는 가격 상한(`10만 원 이하`, `두 장에 20만 원 이하`) | `maxUnitPrice`에 장당 금액을 담아 필터로 건다(`SRCH-FLT-012`). 금액이 없는 가격 표현(`적당한 가격`)은 `NO_CRITERION`이다 | SRCH-BOT-014 |
| 검색이 아닌 요청(자동구매 등록·구매·상담·SQL 생성) | 조건 변환을 수행하지 않고 `unsupportedExpressions`에 담는다. 어떤 상태도 바꾸지 않는다 | SRCH-BOT-001 |
| DB에 없는 공연명·회차·등급·거래방식·장르 (주제는 §5.8) | 그 조건만 빼고 `unresolvedValues`에 담는다. 공연명은 `performance.title`·`performance.venue_name`·`performance.cast_names` 중 하나에 부분 일치, 회차는 `dateFrom`·`dateTo`·`time`에 맞는 `performance_session` 존재 여부(시간대만 안 맞으면 `time`만, 날짜부터 없으면 날짜 범위와 시간대 전부), 등급·구역·거래방식·장르는 유통 중인 매물이 실제로 가진 값과 대조한다. 매물에 없는 구역이 공연명·공연장명에 맞고 검색어가 비어 있으면 검색어로 옮긴다(모델이 `대학로`·`부산`을 구역으로 옮기는 경우). 미지원 표현과 원인이 다르므로 별도 목록으로 구분한다 | SRCH-BOT-007 |

**대체 경로 — 타임아웃 폴백(`SRCH-BOT-017`, `SRCH-BOT-018`).** 아래 세 경우에 발동한다.

- 모델 호출이 6초 안에 응답하지 않음(6초에 호출을 끊고 **재호출하지 않는다**)
- OpenAI API 오류
- Structured Outputs 스키마 위반(허용 필드·타입·enum 위반 포함)

발동하면 서버는 **입력 원문 전체를 `검색어`(`keyword`) 조건 하나로 삼아** §3의 검색을 그대로 수행하고(원문은 1–200자이고 §2의 `keyword` 상한도 200자라 `interpretation.filters`를 그대로 `GET /api/search/listings`에 실을 수 있다), 응답에 `fallback`을 담아 `"조건 분석에 실패해 검색어로 조회했습니다"`를 표시한다. **오류 응답으로 끝내지 않는다** — 외부 API 장애가 핵심 검색 기능을 막지 않게 하는 규칙이므로 HTTP 상태는 `200 OK`이고 검색 결과도 정상적으로 반환한다.

### 5.7 응답

`200 OK` — 정상 해석

```json
{
  "interpretation": {
    "chips": [
      { "filter": "keyword", "value": "아이유", "label": "검색어 · 아이유", "source": "performanceQuery" },
      { "filter": "dateFrom", "value": "2026-09-12", "label": "9월 12일부터", "source": "slot" },
      { "filter": "dateTo", "value": "2026-09-13", "label": "9월 13일까지", "source": "slot" },
      { "filter": "seatTypes", "value": ["RESERVED"], "label": "지정석", "source": "slot" },
      { "filter": "seatGrades", "value": ["VIP"], "label": "등급 VIP", "source": "slot" },
      { "filter": "floors", "value": [1], "label": "1층", "source": "slot" },
      { "filter": "quantity", "value": 2, "label": "2매", "source": "slot" },
      { "filter": "adjacentOnly", "value": true, "label": "연석만 보기", "source": "slot" }
    ],
    "filters": {
      "dateFrom": "2026-09-12",
      "dateTo": "2026-09-13",
      "time": null,
      "seatTypes": ["RESERVED"],
      "seatGrades": ["VIP"],
      "floors": [1],
      "zones": [],
      "maxFrontNumber": null,
      "quantity": 2,
      "adjacentOnly": true,
      "keyword": "아이유",
      "deliveryMethods": [],
      "genres": [],
      "performanceIds": [],
      "maxUnitPrice": null,
      "viewerAge": null,
      "sort": "PRICE_ASC"
    }
  },
  "unsupportedExpressions": [
    { "expression": "좋은 자리", "reason": "NO_CRITERION" }
  ],
  "unresolvedValues": [
    { "filter": "seatGrades", "value": "프리미엄", "reason": "NOT_FOUND" }
  ],
  "fallback": null,
  "search": {
    "items": [],
    "nextCursor": null,
    "hasNext": false,
    "clearedSelections": []
  },
  "totalCount": 312,
  "refinements": [
    { "filter": "dateFrom", "value": "2026-09-20", "label": "9월 20일", "count": 87 },
    { "filter": "seatGrades", "value": "R", "label": "R석", "count": 198 }
  ]
}
```

`search`는 §3 응답과 **같은 구조**다(위 예시의 `items`는 지면상 생략했으며 실제로는 §3의 항목 배열이 그대로 들어간다). 같은 검색 서비스를 호출하므로 형태가 다를 이유가 없다.

| 필드 | 의미 |
|---|---|
| `interpretation.chips[]` | 화면에 보이는 필터 칩. `filter`는 `GET /api/search/listings`의 쿼리 파라미터 이름과 1:1이므로, 칩을 지우거나 고친 클라이언트는 남은 칩을 그대로 그 엔드포인트에 실어 재검색한다. 그때부터는 수동 필터 검색과 완전히 같은 요청이다(`SRCH-BOT-009`) |
| `chips[].source` | `slot`(같은 이름 슬롯에서 옴), `performanceQuery`(공연명으로 지목된 부분이 검색어로 매핑됨), `themeQuery`(주제가 공연 집합으로 해석됨, §5.8). 칩 표시에만 쓰이며 서버 조건으로는 둘 다 검색어다 |
| `interpretation.filters` | 실제로 검색에 적용된 조건 전체. 칩과 같은 내용을 파라미터 형태로 담아 클라이언트가 그대로 다음 요청에 쓸 수 있게 한다 |
| `unsupportedExpressions[].reason` | `NO_CRITERION`(기준 없는 표현) \| `PRICE_CEILING`(모델이 금액 있는 상한을 `maxUnitPrice`로 옮기지 못하고 표현으로만 남긴 경우) \| `OUT_OF_SCOPE`(검색이 아닌 요청). 모델은 표현만 돌려주고 사유는 서버가 표현 문자열로 가른다 — 금액이 있으면 가격 상한, 자동구매·등록·결제·상담·삭제 같은 요청이면 검색 밖, 나머지는 기준 없음. 스키마에 사유 키를 더하면 §5.3의 열여섯 키 고정이 깨진다 |
| `unresolvedValues[].reason` | `NOT_FOUND` 또는 `UNAVAILABLE`. `NOT_FOUND`는 DB 대조에서 값을 찾지 못해 그 조건만 제외했다는 뜻이며 미지원 표현과 구분한다. `filter`는 `keyword`(공연명으로 지목된 값)·`dateFrom`·`dateTo`·`time`·`seatGrades`·`zones`·`deliveryMethods`·`genres`·`themeQuery` 중 하나다. `themeQuery`만 `UNAVAILABLE`(주제 해석 호출 실패)을 가질 수 있다(§5.8) |
| `fallback` | 정상 해석이면 `null` |
| `totalCount` | 조건에 맞는 **전체** 건수(`SRCH-BOT-020`). `search.items`는 요청한 개수만큼만 담기므로, 이 값이 없으면 클라이언트가 "이게 전부인가"를 알 수 없다 |
| `refinements[]` | 좁히기 제안(`SRCH-BOT-021`). **값이 두 종류 이상인 항목만** 담는다 — 한 종류면 눌러도 줄지 않아 제안이 아니라 방해다. 항목마다 대표값 하나를 낸다 — **장르만 건수가 아니라 `뮤지컬 → 대중음악 → 연극 → 서양음악(클래식) → 한국음악(국악) → 서커스/마술 → 무용` 순서**로 고르고(적재량이 가장 많은 `서양음악(클래식)`이 늘 제안되던 것을 막는다. 마켓 홈의 장르 탭과 같은 순서다), 나머지 항목은 건수가 가장 큰 값이다. **단 현재 결과의 10%에 못 미치는 장르는 순서가 앞서도 권하지 않는다** — 378건에서 3건짜리 장르를 권하는 것은 좁히기가 아니라 무관한 장르로 갈아타는 것이다. 권하는 항목의 순서는 `날짜 → 시간대 → 장르 → 좌석등급 → 매수 → 층 → 구역 → 전달방식`이며 최대 세 개다. `filter`는 칩과 같은 어휘이므로 클라이언트는 고른 값을 칩에 더해 재검색하면 된다 |
| `refinements[].count` | 그 값을 더했을 때의 건수. 사용자가 누르기 전에 결과를 예상할 수 있어야 한다 |

**제안은 관문이 아니다.** 사용자가 아무것도 고르지 않아도 `search`에 결과가 이미 들어 있다. 되묻고 나서 결과를 주는 흐름을 만들지 않는다(`SRCH-BOT-021`).

**무엇을 볼지가 실재하지 않으면 결과를 내지 않는다(`SRCH-BOT-007`).** `unresolvedValues`에 `genres`나 `keyword`, 또는 `NOT_FOUND`인 `themeQuery`가 있으면 `search.items`는 비고 `totalCount`는 `0`이며, `refinements[]`에는 그 조건을 뺀 집계에서 나온 **장르 대안**이 건수와 함께 담긴다(다른 축은 담지 않는다). 등급·층·수량처럼 어떻게 볼지에 해당하는 값이 없을 때는 그 조건만 빼고 결과를 반환한다 — 두 경우를 구분하는 이유는 요구사항 본문에 있다.

**조건이 결과를 없애는 경우는 여기서 다루지 않는다.** §3의 검색이 값 없는 선택을 스스로 제거하고 `search.clearedSelections`로 알리므로, 챗봇 경로에도 그 동작이 그대로 적용된다. 별도의 완화 필드를 두지 않는다.

`200 OK` — 대체 경로(타임아웃·API 오류·스키마 위반)

```json
{
  "interpretation": {
    "chips": [
      { "filter": "keyword", "value": "이번 주말 아이유 싼 자리", "label": "검색어 · 이번 주말 아이유 싼 자리", "source": "fallback" }
    ],
    "filters": {
      "dateFrom": null,
      "dateTo": null,
      "time": null,
      "seatTypes": [],
      "seatGrades": [],
      "floors": [],
      "zones": [],
      "maxFrontNumber": null,
      "quantity": null,
      "adjacentOnly": false,
      "keyword": "이번 주말 아이유 싼 자리",
      "deliveryMethods": [],
      "genres": [],
      "performanceIds": [],
      "maxUnitPrice": null,
      "viewerAge": null,
      "sort": "PRICE_ASC"
    }
  },
  "unsupportedExpressions": [],
  "unresolvedValues": [],
  "fallback": {
    "reason": "MODEL_TIMEOUT",
    "notice": "조건 분석에 실패해 검색어로 조회했습니다"
  },
  "search": {
    "items": [],
    "nextCursor": null,
    "hasNext": false,
    "clearedSelections": []
  }
}
```

`fallback.reason`은 `MODEL_TIMEOUT` \| `MODEL_API_ERROR` \| `MODEL_SCHEMA_VIOLATION` 셋 중 하나다. `notice`는 세 경우 모두 같은 문구 `"조건 분석에 실패해 검색어로 조회했습니다"`다.

상태·`version` 선행조건: 없음.

부수효과: DB 쓰기 없음. 알림 없음. 외부 호출은 설정된 모델 **1회**와, `themeQuery`가 있을 때 그 뒤에 도는 주제 판정의 재정렬 1회·임베딩 최대 1회다(§5.8). 어느 것도 재시도하지 않는다. 요청 원문과 모델 응답은 처리 동안 메모리에만 두고 응답 후 버린다(`SRCH-BOT-016`).

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | JSON 파싱 실패, 스키마에 없는 요청 필드(`cursor` 포함) |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `CHAT_QUERY_INVALID` | 422 | `query`가 비었거나 200자 초과. 모델을 호출하지 않고 거부한다 |
| `VALIDATION_FAILED` | 422 | `limit > 100`, `limit` 비정수 |
| `RATE_LIMITED` | 429 | 호출 제한 초과 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패. **모델 타임아웃·API 오류·스키마 위반은 여기 해당하지 않는다** — 그 셋은 §5.6의 대체 경로로 `200 OK`를 반환한다 |

- **요구사항**: SRCH-BOT-001 ~ SRCH-BOT-025, SRCH-FLT-001 ~ SRCH-FLT-013(같은 검색 서비스 재사용)

### 5.8 주제 판정 (`SRCH-BOT-022`, `SRCH-BOT-023`, `SRCH-BOT-024`)

`themeQuery`(예: `애절한 사랑 이야기`)는 DB 필드로 거를 수 없는 조건이라 모델이 줄거리를 읽고 판정한다. 판정 대상은 **나머지 확실한 조건을 모두 통과한 매물이 있는 공연**이고, 맞다고 판정된 공연을 공연 집합 필터(`performanceIds`)에 싣는다. 줄거리의 출처는 `PERF-SYNOP-001`이다.

**슬롯 호출(§5.2 2단계)과 4단계 값 대조가 끝난 뒤에 한다.** `themeQuery`가 `null`이면 판정하지 않는다.

1. **범위.** `themeQuery`를 뺀 해석된 조건(날짜·시간대·좌석·층·구역·앞번호·수량·연석·검색어·거래방식·장르·가격 상한·관람연령)으로 §3과 같은 조건을 걸어, `AVAILABLE` 매물이 하나 이상 남는 공연을 모은다. 비었으면 판정하지 않는다 — 0건의 이유는 그 조건이다.
2. **후보.** 범위가 설정된 수(`getit.search.theme.judge-all`, 기본 40) 이하면 범위 전부가 후보다. 임베딩을 부르지 않고, 임베딩이 없는 공연도 제목·출연진으로 후보가 된다. 넘으면 `themeQuery`만 설정된 임베딩 모델(기본 `text-embedding-3-large`, SSAFY GMS 프록시)로 한 번 임베딩하고, 범위 안에서 `synopsis_embedding_model`이 설정 모델과 같은 공연과 코사인 유사도를 잰다. 줄거리(`synopsis_kind = STORY`) 공연, 소개 문구(`INTRO`) 공연, 줄거리 없이 제목·출연진만 있는 공연을 **묶음마다 따로** 40개씩 뽑고, 같은 작품(지역·회차 표기를 뗀 제목)은 하나만 올린다. `themeQuery`에 음악 스타일 단어(`트로트`·`발라드`·`록`·`힙합`·`재즈`·`아이돌`·`인디` 등)가 있으면 그 `style_tag`가 붙은 공연도 60개까지 후보에 넣는다 — 제목에 스타일이 없는 콘서트는 임베딩으로 찾히지 않는다. 공연 수가 수천 건 규모라 별도 벡터 저장소 없이 서버가 메모리에서 전수 비교한다.
3. **판정.** 후보를 `[0] 제목 (장르): 설명` 목록(설명은 앞 200자, 줄거리가 없으면 `출연: …`)으로 만들어 `themeQuery`와 함께 모델에 넘기고, 주제에 분명히 맞는 것을 맞는 순서대로 최대 20개 받는다(Structured Outputs, `{ id, evidence }` 배열). `evidence`는 그 후보가 맞는 근거를 후보 설명에서 글자 그대로 옮긴 구절이다(음악 공연이면 제목·출연진의 아티스트 이름). **서버는 공백만 무시하고 그 구절이 후보 설명에 실제로 있는지 대조해, 없으면 그 후보를 버린다.** 목록 밖 순번과 중복도 버린다.
4. **마감.** 판정 시작부터 설정된 시간(`getit.search.theme.deadline`, 기본 9초)까지만 기다린다. 슬롯 호출 뒤에 시작하므로 주제가 있는 질문의 응답은 보통 5~8초, 최대 약 15초다. 두 호출 모두 재시도하지 않는다.
5. **결과.** 고른 작품마다 범위 안의 같은 작품 공연을 모두 담아 최대 30개를 `interpretation.filters.performanceIds`에 넣고, 칩 하나를 `{ "filter": "performanceIds", "value": [301, 318, 322], "label": "주제 · 애절한 사랑 이야기", "source": "themeQuery" }`로 만든다(라벨은 `themeQuery` 문구). 다음 페이지와 칩 수정은 이 필터로 `GET /api/search/listings`를 부르며 모델을 다시 부르지 않는다(`SRCH-BOT-023`).

| 상황 | 처리 |
|---|---|
| 재정렬·임베딩 호출이 마감까지 답하지 않음·오류·스키마 위반 | 주제를 빼고 나머지 조건으로 검색한다. `unresolvedValues`에 `{ "filter": "themeQuery", "value": "<주제>", "reason": "UNAVAILABLE" }` |
| 재정렬이 빈 배열을 돌려줬거나 대조를 통과한 선택이 없음 | 없는 주제다(`SRCH-BOT-007`). `unresolvedValues`에 `reason: "NOT_FOUND"`로 담고 결과를 비우며, 장르 대안을 건수와 함께 준다 |
| 나머지 조건만으로 매물이 0건 | 판정하지 않는다. `themeQuery`는 `unresolvedValues`에 담지 않는다 |

어느 경우에도 §5.6의 원문 검색어 대체 경로로 가지 않는다 — 슬롯 해석은 이미 성공했다(`SRCH-BOT-024`). 슬롯 호출이 대체 경로로 떨어지면 판정도 하지 않는다. 주제어와 그 임베딩은 처리 동안 메모리에만 두고 버린다(`SRCH-BOT-016`).

**비용.** 주제가 없는 요청에는 임베딩·재정렬이 나가지 않는다. 주제가 있으면 재정렬 1회와, 범위가 클 때만 임베딩 1회다. 슬롯 결과를 기다린 뒤 판정하므로 응답은 슬롯 호출과 판정 시간을 더한 만큼 걸린다.

---

## 6. 요구사항 추적성

| ID | 엔드포인트 | 구현 지점 |
|---|---|---|
| SRCH-OPT-001 | `GET /api/search/filter-options` | §4.1 — 옵션은 `status = 'AVAILABLE' AND deleted_at IS NULL` 매물에서만 뽑는다. 옵션 밖 값을 지정할 자유 입력란을 제공하지 않는다 |
| SRCH-OPT-002 | `GET /api/search/filter-options` | §4.1 — 자기 자신을 뺀 집계, 필터당 쿼리 1번, 회차당 6~7번. 자동 해제 시에만 재집계 |
| SRCH-OPT-003 | `GET /api/search/filter-options` | §4.1 — 캐시 조회·적재 없음, `Cache-Control: no-store` |
| SRCH-OPT-004 | `GET /api/search/filter-options` | §4.1 — 등급 → 층 → 구역 연쇄는 집계 규칙의 결과이며 별도 규칙 테이블이 없다 |
| SRCH-OPT-005 | `GET /api/search/filter-options`, `GET /api/search/listings` | §4.3 — `clearedSelections`·`appliedFilters`, 같은 응답에서 재검색 |
| SRCH-OPT-006 | `GET /api/search/filter-options` | §4.2 — 모든 옵션 항목의 `count` |
| SRCH-FLT-001 | `GET /api/search/listings` | §2.1 — 열 항목 닫힌 집합, `starts_at` 날짜 범위 AND 시간대 |
| SRCH-FLT-002 | `GET /api/search/listings` | §2.2 — `sort = PRICE_ASC`만 허용, 가격 파라미터는 400 |
| SRCH-FLT-003 | `GET /api/search/listings` | §2.2 — `LIST-DUTCH-001` 계산식의 SQL 표현식을 정렬 키이자 `unitPrice`로 쓴다 |
| SRCH-FLT-004 | `GET /api/search/listings` | §2.1 #7 — `RESERVED` + `seller_attested_adjacent = TRUE`, `STANDING` 제외 |
| SRCH-FLT-005 | `GET /api/search/listings` | §2.1 #6 — `listing.quantity` 정확 일치 |
| SRCH-FLT-006 | `GET /api/search/listings`, `GET /api/search/filter-options` | §2.2, §4.1 — 결과와 옵션 집계 양쪽에서 `AVAILABLE`만 |
| SRCH-FLT-007 | `GET /api/search/listings` | §2.4 — 모든 번호가 상한 이하일 때만 통과. `AP-MATCH-005`와 같은 술어 |
| SRCH-FLT-008 | `GET /api/search/filter-options` | §2.1 #4, §4.2 `options.zones` — 판매자 입력 문자열 목록에서 고른다 |
| SRCH-FLT-009 | `GET /api/search/listings` | §2.1 #8 — `performance.title`·`performance.venue_name`·`performance.cast_names`·`listing.description` 대조, 나머지와 AND |
| SRCH-FLT-010 | `GET /api/search/listings`, `GET /api/search/filter-options` | §2.1 #10, §4.2 `options.genres` — `performance.genre` 완전 일치, NULL은 어떤 선택에도 미포함 |
| SRCH-FLT-011 | `GET /api/search/listings`, `GET /api/search/filter-options` | §2.1 #11 — `performance.id` IN, 최대 30개, 옵션 목록 없음, 자동 해제 없음 |
| SRCH-FLT-012 | `GET /api/search/listings`, `GET /api/search/filter-options` | §2.1 #12 — 조회 시각 유효단가 ≤ `maxUnitPrice`, 옵션·자동 해제 없음 |
| SRCH-FLT-013 | `GET /api/search/listings`, `GET /api/search/filter-options` | §2.1 #13 — `min_age_months` ≤ `viewerAge × 12` 또는 NULL, 옵션·자동 해제 없음 |
| SRCH-BOT-001 | `POST /api/search/chat` | §5.2, §5.6 — 조건 변환만 수행. 등록·구매·상담·SQL 요청은 `OUT_OF_SCOPE` |
| SRCH-BOT-002 | `POST /api/search/chat` | §5.2 2단계 — 설정된 OpenAI 규격 엔드포인트의 Structured Outputs, 공급자 분기 없음 |
| SRCH-BOT-003 | `POST /api/search/chat` | §5.1, §5.2 1단계 — 1–200자 검증, 위반 시 모델 미호출 `422 CHAT_QUERY_INVALID` |
| SRCH-BOT-004 | `POST /api/search/chat` | §5.2 — 모델에 DB 접근 수단을 주지 않고 식별자 필드는 스키마 위반 |
| SRCH-BOT-005 | `POST /api/search/chat` | §5.3 — 고정 열아홉 키 |
| SRCH-BOT-006 | `POST /api/search/chat` | §5.2 3단계, §5.3 검증표 |
| SRCH-BOT-007 | `POST /api/search/chat` | §5.2 4단계, §5.7 `unresolvedValues` |
| SRCH-BOT-008 | `POST /api/search/chat` | §5.2 5단계 — §3과 같은 검색 서비스, 전용 쿼리 경로 없음 |
| SRCH-BOT-009 | `POST /api/search/chat` | §5.7 — `chips`·`unsupportedExpressions`·`search`를 한 응답에, 칩은 파라미터 이름과 1:1이라 수정·삭제 가능 |
| SRCH-BOT-010 | `POST /api/search/chat` | §5.5 — 프롬프트의 `Asia/Seoul` 현재 시각으로 절대 날짜 범위 확정 |
| SRCH-BOT-011 | `POST /api/search/chat` | §5 — 대화 식별자 파라미터 없음, 요청마다 조건이 비어 있는 상태에서 시작 |
| SRCH-BOT-012 | `POST /api/search/chat` | §5.6 — 의미가 확정된 표현만 정규화 |
| SRCH-BOT-013 | `POST /api/search/chat` | §5.6 — 기준 없는 표현은 `NO_CRITERION` |
| SRCH-BOT-014 | `POST /api/search/chat` | §5.3 `maxUnitPrice`, §5.6 — 금액 있는 상한은 장당 상한 필터, 금액 없는 가격 표현은 `NO_CRITERION` |
| SRCH-BOT-015 | `POST /api/search/chat` | §5.4 — 공연명 없으면 전체 매물 검색, 되묻지 않음 |
| SRCH-BOT-016 | `POST /api/search/chat` | §1, §5.7 부수효과 — 원문·이력 미저장 |
| SRCH-BOT-017 | `POST /api/search/chat` | §5.2 2단계, §5.6 — 6초 제한, 재시도 없음 |
| SRCH-BOT-018 | `POST /api/search/chat` | §5.6, §5.7 — 원문 전체를 검색어로 조회하고 `fallback.notice` 표시, HTTP 200 |
| SRCH-BOT-019 | `POST /api/search/chat` | §5.2 — 파라미터 바인딩만, SQL·명령 해석 없음 |
| SRCH-BOT-020 | `POST /api/search/chat` | §5.7 — `totalCount` |
| SRCH-BOT-021 | `POST /api/search/chat` | §5.7 — `refinements[]` |
| SRCH-BOT-022 | `POST /api/search/chat` | §5.8 1~3 — 나머지 조건을 통과한 공연만 판정, 40개 이하면 전부·넘으면 주제어 임베딩으로 줄거리·소개 문구·제목 묶음마다 40, 모델은 순번과 근거 구절을 반환하고 서버가 구절을 대조 |
| SRCH-BOT-023 | `POST /api/search/chat`, `GET /api/search/listings` | §5.8 4 — `themeQuery` 칩과 `performanceIds`, 이후 요청은 모델 호출 없음 |
| SRCH-BOT-024 | `POST /api/search/chat` | §5.8 4·표 — 슬롯 뒤 판정 시작부터 센 마감, 재시도 없음, 재정렬·임베딩 실패는 `UNAVAILABLE`, 나머지 조건 0건이면 판정 안 함 |
| SRCH-BOT-025 | `POST /api/search/chat` | §5.3 `viewerAge`, §5.6 — 동반자 나이는 관람연령 필터, 나이 없는 아이·유아는 기본값 |

---

## 7. 추가 결정

### 홈 DUTCH 목록과의 경계

현행 `GET /api/search/listings`에는 거래방식 DUTCH 필터와 홈 전용 정렬이 없다. 목록의 `unitPrice`만으로 다음 가격·하락 시각·서버 기준 시각을 알 수 없으므로 #93이 첫 검색 페이지를 걸러 홈 전체 목록인 것처럼 사용하면 안 된다.

홈 DUTCH 목록은 [listing-api.md의 `GET /api/home/dutch-listings`](listing-api.md#get-apihomedutch-listings)가 정본이다. 기존 검색의 `PRICE_ASC` 정렬, 커서 및 응답 구조는 변경하지 않는다(2026-09-10에 장르 필터가 늘었지만 정렬 축·커서·응답 구조는 그대로다). 두 조회가 같은 SQL 가격식과 동점 정렬을 재사용하더라도 `GET /api/search/listings`에 `type=DUTCH`나 홈 전용 파라미터를 추가하지 않는다. #93은 첫 검색 페이지를 DUTCH로 거르지 않고 홈 전용 endpoint를 사용한다.

### 장르 필터를 검색에 넣는 이유 (2026-09-10, 이슈 116)

메인 화면의 카테고리가 장르 단위로 나뉘어 있는데 서버에 장르 조건이 없어서, 클라이언트가 첫 페이지를 받아 `performance.genre`로 직접 거르고 있었다. 정렬이 유효단가 오름차순이므로 한 장르의 매물이 뒤 페이지에 몰릴 수 있고, 그러면 실제로 있는 매물이 카테고리 화면에서 0건으로 보인다. `limit`을 키워도 경계만 옮겨갈 뿐 없어지지 않으므로 클라이언트에서 고칠 수 없다.

**#93의 `type=DUTCH` 거절과 같은 사안이 아니다.** 그때 거절한 이유는 홈 DUTCH 목록이 다음 가격·하락 시각·서버 기준 시각처럼 검색 응답에 없는 값과, 검색과 다른 정렬을 요구했기 때문이다. 요구가 검색의 형태 자체를 바꾸므로 전용 endpoint로 가르는 편이 옳았다. 장르는 정렬 축도 커서도 응답 구조도 건드리지 않는 AND 술어 하나이며 다른 아홉 필터와 정확히 같은 방식으로 동작한다. 여기서 전용 endpoint를 만들면 아홉 필터를 통째로 복제한 두 번째 검색이 생긴다.

**enum을 만들지 않는다.** `performance.genre`는 KOPIS 적재 문자열을 그대로 담는 컬럼이다(`PERF-BATCH-009`, 컬럼 정의는 ERD가 정본). `CONCERT` 같은 코드 어휘를 도입하려면 KOPIS 장르값 → 우리 코드 매핑이 필요하고, 매핑이 KOPIS의 새 장르를 따라가지 못하면 그 공연의 매물이 어느 탭에도 걸리지 않는다. 미등록 값을 422로 막지 않고 다른 옵션형 필터처럼 자동 해제(`SRCH-OPT-005`)에 맡기는 것도 같은 이유다 — 허용값 집합을 서버가 고정하는 순간 그 집합이 KOPIS와 갈라진다.

**검색 응답에 `genre`를 담는다.** 담지 않으면 클라이언트가 목록에 나온 공연마다 `GET /api/performances/{id}`를 따로 불러야 장르를 알 수 있다. 이미 조인하는 `performance`의 공개 컬럼이라 쿼리도 노출 범위도 늘지 않는다.

**`performance.genre`에 인덱스를 만들지 않으므로 ERD는 바뀌지 않는다.** 장르는 `performance`를 조인한 뒤의 술어이고 그 테이블의 행 수는 KOPIS 주간 적재분이라 작다. 값의 종류도 몇 개뿐이라 선택도가 낮아 옵티마이저가 인덱스를 쓰지 않을 가능성이 크다. 매물 규모가 커져 실측으로 느려지면 그때 ERD에 추가한다.

### 기존 추가 결정

요구사항 문서가 항목만 정하고 값을 정하지 않은 것을 이 문서에서 확정한다.

- **시간대 `time`의 값 집합과 경계.** `SRCH-FLT-001`은 "시간대를 별개 조건으로 AND 결합한다"까지만 정하고 구간은 정하지 않았다. `SRCH-BOT-005`의 슬롯 스키마도 `time`을 값 없이 `null`로만 예시한다. 서버 조건과 모델 프롬프트가 같은 경계를 써야 하므로, 이 문서가 세 값으로 고정한다. `MORNING`은 `TIME(starts_at) < 12:00`, `AFTERNOON`은 `12:00 <= TIME(starts_at) < 18:00`, `EVENING`은 `18:00 <= TIME(starts_at)`이다. 판정 기준 시각대는 `Asia/Seoul`이다. 이 경계는 `AC-SRCH-FLT-001`이 요구하는 결과("9월 12일 19:00 회차만 저녁")와 일치한다.
- **경로 접두어 `/api/search/`.** 세 엔드포인트를 `/api/listings/**` 아래 두면 `listing-api.md`의 매물 CRUD 경로와 이름 공간이 섞인다. 검색은 `listing`을 읽기만 하는 별도 관심사이므로 접두어를 분리했다. 기존 26개 엔드포인트 및 `POST /api/listings/{listingId}/purchase`와 경로가 겹치지 않는다.
- **챗봇만 인증을 요구한다.** 검색 두 개는 공유 계약이 명시한 공개 읽기 예외다. 챗봇은 요청 한 번이 외부 유료 모델 호출 한 번이므로, 익명 호출을 허용하면 비용이 사용자에 묶이지 않아 제한을 걸 대상이 없다. 인증을 요구하고 `429 RATE_LIMITED`로 사용자별 호출 제한을 건다. 제한은 사용자당 분당 10회이며 단일 앱 인스턴스의 메모리 이동 창이다 — 다중 인스턴스로 가면 공유 제한 저장소가 필요하다. 챗봇이 반환하는 데이터 자체는 공개 검색 결과와 같으므로 이 인증은 노출 범위를 좁히지 않는다.
- **챗봇 응답에 커서를 두지 않는다.** `SRCH-BOT-011`이 요청 간 상태 이월을 금지하므로, 챗봇 응답의 다음 페이지는 `interpretation.filters`를 그대로 실어 `GET /api/search/listings`로 이어 가는 것이 유일한 경로다. 챗봇에 커서를 두면 "이전 조건을 이어받는 요청"이 다시 생긴다.
- **`clearedSelections`를 검색 엔드포인트에도 둔다.** `SRCH-OPT-005`는 자동 해제 후 "나머지 조건으로 검색을 다시 수행한다"고 요구한다. 옵션 엔드포인트에만 두면 클라이언트가 해제를 알고 나서 검색을 한 번 더 호출해야 하므로, 두 엔드포인트가 같은 규칙을 적용해 한 번의 왕복으로 끝낸다.
