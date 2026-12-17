# REST API 개발 컨벤션

GETIT의 모든 HTTP API에 공통으로 적용되는 규칙이다. 개별 엔드포인트의 계약(경로·필드·오류코드·상태 전이·비즈니스 규칙)은 `docs/api/`와 `docs/requirements/`가 정본이며 이 문서는 그것을 다시 쓰지 않는다.

| 구분 | 규칙 |
| --- | --- |
| API 방식 | REST |
| 데이터 형식 | JSON (파일 업로드만 `multipart/form-data`) |
| 통신 방식 | HTTPS |
| 기본 경로 | `/api` |
| 인증 | `Authorization: Bearer <access-token>` |

---

## 1. URL과 HTTP 메서드

### 1.1 URL 작성 규칙

URL 접두사는 `/api/`다. **버전 세그먼트를 쓰지 않는다.**

리소스는 복수 명사로 쓰고, 두 단어 이상이면 kebab-case를 쓴다.

```
/api/listings
/api/orders
/api/price-offers
/api/payment-methods
/api/automatic-purchases
```

일반적인 생성·조회·수정·삭제는 URL에 동사를 쓰지 않고 HTTP 메서드로 표현한다.

```
GET    /api/listings
POST   /api/listings
GET    /api/listings/{listingId}
PATCH  /api/listings/{listingId}
DELETE /api/listings/{listingId}
```

경로 파라미터 이름에는 대상 리소스명을 포함한다.

```
{listingId}  {orderId}  {priceOfferId}  {disputeId}
```

리소스 관계는 필요한 경우에만 중첩 URL로 표현하고, 중첩은 2단계를 넘지 않는다.

```
GET  /api/chat-rooms/{roomId}/messages
POST /api/orders/{orderId}/disputes
```

ID만으로 직접 조회할 수 있는 리소스는 독립된 URL을 쓴다.

```
GET /api/disputes/{disputeId}
```

CRUD만으로 의미를 표현하기 어려운 상태 전이 동작은 예외적으로 URL에 동사를 쓴다.

```
POST /api/orders/{orderId}/confirm
POST /api/orders/{orderId}/cancel
POST /api/listings/{listingId}/purchase
POST /api/automatic-purchases/{agentId}/extend
```

### 1.2 HTTP 메서드

| 목적 | 메서드 |
| --- | --- |
| 목록 조회 | GET |
| 단건 조회 | GET |
| 생성 | POST |
| 전체 교체 | PUT |
| 일부 수정 | PATCH |
| 삭제 | DELETE |

- 일반적인 수정은 `PATCH`를 쓴다. `PUT`은 리소스 전체를 교체할 때만 쓴다.
- GET 요청에는 요청 본문을 쓰지 않는다. 조회 조건은 경로·쿼리 파라미터로 전달한다.

---

## 2. 인증과 권한

- 인증 헤더는 `Authorization: Bearer <access-token>`이다. 토큰이 없거나 유효하지 않으면 `401 UNAUTHENTICATED`다.
- `USER`는 **본인 소유 리소스**에만 접근한다. `ADMIN`은 분쟁 판정과 금융 대사(reconcile) 엔드포인트에 접근한다.
- 소유 조건 불일치와 역할 불일치는 모두 `403 FORBIDDEN`이다. **존재를 은닉하지 않는다.**
- 각 엔드포인트는 명세에 **소유 조건(ownership predicate)** 을 한 줄로 명시한다.

### 2.1 공개 읽기 엔드포인트

다음은 토큰 없이 호출할 수 있고 타인 리소스를 조회해도 200이다. 토큰이 있으면 검증하되 응답 내용은 토큰 유무로 달라지지 않는다.

| 엔드포인트 | 정본 |
| --- | --- |
| `GET /api/users/{userId}` (공개 프로필) | `docs/api/account-api.md` |
| `GET /api/users/{userId}/reviews` | `docs/api/account-api.md` |
| 공연·회차 조회 4개 | `docs/api/performance-catalog-api.md` |
| `GET /api/listings/{listingId}` (매물 상세) | `docs/api/listing-api.md` |
| `GET /api/home/dutch-listings` (홈 DUTCH 목록) | `docs/api/listing-api.md` |
| `GET /api/home/recent-listings` (홈 최신 매물 목록) | `docs/api/listing-api.md` |
| `GET /api/search/listings`, `GET /api/search/filter-options` | `docs/api/search-api.md` |

이 목록에 없는 엔드포인트는 모두 인증을 요구한다.

---

## 3. 요청 규칙

### 3.1 JSON 규칙

| 항목 | 규칙 |
| --- | --- |
| 필드명 | camelCase |
| 상태값 및 enum | **대문자 SNAKE_CASE 그대로** |
| Boolean | `true`, `false` |
| 빈 목록 | `[]` |
| 값이 없는 단일 필드 | `null` |
| 스키마에 없는 요청 필드 | `400 MALFORMED_REQUEST` |
| 요청·응답 객체 | 요청 DTO·응답 DTO 사용 |

- 데이터베이스 엔티티를 API 요청·응답 객체로 직접 쓰지 않는다.
- JSON `camelCase`는 ERD `snake_case` 컬럼과 1:1 대응한다(`maxUnitPrice` ↔ `max_unit_price`). 예외는 `docs/api/trade-api.md` §1.9의 매핑 표에 있는 것뿐이다.
- 명세에 정의된 응답 필드는 생략하지 않는다. 값이 없는 단일 필드는 `null`, 값이 없는 목록은 `[]`로 내보낸다.
- 응답 스키마에 없는 필드는 반환하지 않는다.

### 3.2 PATCH 요청

PATCH 요청에서는 필드 생략과 명시적 `null`을 구분한다.

| 요청 형태 | 처리 기준 |
| --- | --- |
| 필드 생략 | 기존 값을 변경하지 않음 |
| nullable 필드에 `null` 전달 | 기존 값을 제거함 |
| null을 허용하지 않는 필드에 `null` 전달 | `422 VALIDATION_FAILED` |
| 값을 전달 | 전달된 값으로 변경 |

PATCH 요청 DTO는 필드가 전달되었는지 여부를 구분할 수 있도록 구현한다.

### 3.3 파일 업로드

파일을 싣는 요청만 `multipart/form-data`를 쓴다. 응답은 JSON이다. presigned URL을 쓰지 않으며 업로드와 리소스 생성을 두 요청으로 나누지 않는다.

- 형식 판정은 확장자가 아니라 **실제 MIME 타입(바이트 스니핑)** 으로 한다.
- 검증은 저장 전에 전부 수행한다. 한 파일이라도 제한을 어기면 요청 전체를 거부하고 디스크에 아무것도 남기지 않는다.
- 제한 위반은 `422`다(예: `IMAGE_TOO_LARGE`, `EVIDENCE_TOO_LARGE`, `VIDEO_TOO_LONG`, `EVIDENCE_TYPE_NOT_ALLOWED`).

실제 사용처는 두 곳이다.

| 용도 | 한도 | 정본 |
| --- | --- | --- |
| 채팅 이미지 | 메시지당 1~5장, 장당 5MB, `image/jpeg`·`image/png` | `docs/api/offer-chat-api.md` §1.6 |
| 분쟁 증빙 | 이미지 최대 3장·장당 5MB(`image/jpeg`·`image/png`) + 영상 최대 1개·20MB·재생 30초(`video/mp4`) | `docs/api/order-api.md` §5 |

새 업로드 엔드포인트를 추가하면 허용 형식·개별 최대 용량·최대 개수를 해당 API 문서에 적는다.

---

## 4. 응답 규칙

### 4.1 성공 상태 코드

| 상태 코드 | 사용 기준 |
| --- | --- |
| `200 OK` | 조회 또는 수정 성공 |
| `201 Created` | 리소스 생성 성공 |
| `202 Accepted` | 결과가 아직 확정되지 않은 접수 |
| `204 No Content` | 응답 본문이 필요 없는 성공 |

- `201 Created` 응답에는 가능한 경우 생성된 리소스의 URL을 `Location` 헤더로 반환한다.
- `204 No Content` 응답에는 본문을 포함하지 않는다.
- `202 Accepted`는 **카드 승인 응답이 불명확한 두 경로**(`POST /api/listings/{listingId}/purchase`, `POST /api/price-offers/{priceOfferId}/purchase`)에만 쓴다. 그 응답 스냅샷의 `paymentState`는 `UNDER_REVIEW`이며 관리자 대사로 확정된다(`docs/api/trade-api.md` §4.3). 그 밖의 용도로 202를 쓰지 않는다.

### 4.2 단일 리소스

단일 리소스는 `data` 등의 공통 필드로 감싸지 않고 직접 반환한다.

```json
{
  "id": 9107,
  "status": "PAID",
  "unitPrice": 88000
}
```

### 4.3 목록과 커서 페이지네이션

페이지네이션이 필요 없는 목록은 `items` 배열만 반환한다.

```json
{ "items": [] }
```

**목록 페이지네이션은 커서 기반이다.** 오프셋·페이지 번호를 쓰지 않는다.

- 쿼리 파라미터는 `cursor`(불투명 문자열, 생략 가능)와 `limit`(기본 20, 최대 100)이다.
- `limit`이 100을 넘거나 정수가 아니면 `422 VALIDATION_FAILED`, 해석할 수 없는 `cursor`는 `400 MALFORMED_REQUEST`다.

```json
{
  "items": [],
  "nextCursor": "eyJjcmVhdGVkQXQiOiIyMDI2LTA4LTI2VDE3OjQwOjEyKzA5OjAwIiwiaWQiOjQ4MjF9",
  "hasNext": true
}
```

- `nextCursor`는 마지막 항목의 `(created_at, id)`를 인코딩한 값이고, `hasNext = false`일 때 `null`이다.
- **목록 엔드포인트는 정렬 기준을 명세에 반드시 정의한다.** 동일 `created_at`은 항상 `id`로 결정한다(예: `created_at DESC, id DESC`, 관리자 큐는 `created_at ASC, id ASC`).

### 4.4 삭제 응답

- 삭제 대상이 존재하면 삭제 후 `204 No Content`를 반환한다.
- 삭제 대상이 존재하지 않으면 `404`다.
- 본문이 없는 `DELETE`도 동시성 토큰이 필요하면 쿼리 파라미터 `?version=`으로 받는다(§6.1).

---

## 5. 시각·금액·enum

- 모든 시각은 ISO-8601 `+09:00`이다(예: `2026-08-26T18:00:00+09:00`). 저장은 UTC `DATETIME(6)`이며 변환 기준은 `Asia/Seoul`이다.
- 모든 금액은 음이 아닌 **정수 KRW**다. 소수점·통화기호·자릿수 구분기호를 쓰지 않는다.
- enum과 상태값은 **대문자 SNAKE_CASE 그대로** 직렬화한다(`AVAILABLE`, `PAYMENT_PENDING`, `BUYER_WON`). 요청·응답·DB 저장 문자열이 모두 같다.
- 상태 어휘는 고정이다. 새 상태값을 API에서 만들지 않는다.

---

## 6. 동시성

### 6.1 정수 `version`

사용자가 수정하는 리소스(`listing`, `agent`, `payment_method`, `order`, `dispute`)는 정수 `version`을 갖는다.

- 새 행은 `version = 0`으로 시작하고 성공한 변경마다 1 증가한다.
- 변경 요청은 클라이언트가 읽은 `version`을 본문에 싣는다. 본문 없는 `DELETE`는 `?version=`으로 보낸다.
- 불일치는 `409 VERSION_CONFLICT`이며 **어떤 상태도 바꾸지 않는다.**
- `version`이 없는 리소스(`payment`, `settlement`, `refund`, `linked_account` 등)를 바꾸는 명령은 그 리소스가 매달린 소유 애그리게이트 루트의 `version`을 요구한다.

### 6.2 `Idempotency-Key`

**금전을 움직이는 모든 변경은 `Idempotency-Key` 헤더가 필수다.** 카드 승인, 정기결제 등록·교체·해지, 1원 인증, 정산·환불 생성과 대사가 여기 해당한다.

- 멱등 범위는 `(인증 사용자, method, path, resource)`다.
- 같은 키·같은 payload는 저장된 **원 응답을 그대로 재생**한다. 재생은 `version`·상태 검사보다 앞선다.
- 같은 키·다른 payload는 `409 IDEMPOTENCY_KEY_REUSED`다.
- 같은 키의 요청이 처리 중이면 `409 IDEMPOTENCY_REQUEST_IN_PROGRESS`다.
- 필수인 엔드포인트에서 헤더가 없으면 `400 IDEMPOTENCY_KEY_REQUIRED`다.
- 키는 최대 200자 문자열이다.

어떤 명령에 `version`과 `Idempotency-Key` 중 무엇이 필요한지는 `docs/api/trade-api.md` §1.6의 요구 매트릭스가 정본이다.

---

## 7. 오류 응답

### 7.1 형태

오류 응답 본문은 아래 세 필드가 기본이다. 코드만으로 다음 행동을 정할 수 없는 오류는 API 명세가 최상위 필드를 더할 수 있다 — 지금은 `SELLER_SUSPENDED` 하나뿐이다([`../api/account-api.md`](../api/account-api.md) §1.5).

```json
{
  "code": "PAYMENT_METHOD_INVALID",
  "message": "자동결제 카드를 다시 확인해 주세요.",
  "fieldErrors": []
}
```

- `code`는 대문자 SNAKE_CASE다. **클라이언트는 `message`가 아니라 `code`로 분기한다.**
- `message`는 사용자에게 보여줄 한국어 문구다. 서버 내부 사정을 담지 않는다.
- `fieldErrors`는 **값 검증 실패에서만** 채운다. 그 밖의 오류에서는 `[]`다.

```json
{
  "code": "VALIDATION_FAILED",
  "message": "입력값을 확인해 주세요.",
  "fieldErrors": [
    { "field": "expiresAt", "code": "EXPIRES_AT_OUT_OF_RANGE", "message": "만료시각은 현재부터 24시간 이내여야 합니다." }
  ]
}
```

### 7.2 상태 코드 선택

**오류 코드 매핑의 정본은 [`../requirements/escrow-order-requirements.md`](../requirements/escrow-order-requirements.md) §1.2다.** 여기서는 판단에 바로 쓸 네 줄만 둔다.

- 엔드포인트 스키마에 없는 필드가 요청에 실렸다 → **400**
- 스키마에 있는 필드에 허용되지 않는 값이 실렸다 → **422**
- 타인 소유 리소스에 대한 행위, 역할 불일치 → **403** (존재를 은닉하지 않는다)
- 없는 기능·없는 리소스 → **404**

상태·`version`·멱등 충돌은 **409**다.

그 밖의 코드는 다음과 같이 쓴다.

| 코드 | 의미 |
| --- | --- |
| `401` | 미인증(토큰 없음·만료) |
| `415` | 지원하지 않는 `Content-Type` |
| `429` | 호출 제한 초과 |
| `503` | 제공자 연결 실패 또는 결과 판별 불가 |
| `500` | 그 외 서버 오류 |

공통 오류 코드 목록(`MALFORMED_REQUEST`, `UNAUTHENTICATED`, `FORBIDDEN`, `VERSION_CONFLICT`, `VALIDATION_FAILED`, `RATE_LIMITED`, `PROVIDER_UNAVAILABLE`, `PROVIDER_RESULT_UNKNOWN`, `INTERNAL_ERROR` 등)은 `docs/api/trade-api.md` §1.12가 정본이다.

---

## 8. 내부 정보 노출 금지

다음은 어떤 응답에도 포함하지 않는다.

- 서버 내부 예외 메시지, 데이터베이스 오류 메시지, SQL, 스택 트레이스
- 서버 파일 경로, 내부 클래스명
- 비밀번호 및 비밀번호 해시
- 액세스 토큰, `Authorization` 헤더, 인증 쿠키
- 카드번호 전체·CVC, 정기결제 식별자, 기관거래고유번호·제공자 거래 식별자
- 제공자 원문 payload와 응답코드

비노출 값의 전체 목록은 `docs/api/trade-api.md` §1.8이 정본이다.

---

## 9. API 변경과 파괴적 변경

이미 사용 중인 API는 임의로 변경하지 않는다. 다음 변경은 사전에 공유하고 최소 1명의 코드 리뷰를 받는다.

- URL 변경, HTTP 메서드 변경
- 요청·응답 필드 삭제, 필드 타입 변경, nullable 여부 변경
- 필수 요청 필드 추가
- 상태 코드 변경, 오류 코드 변경
- enum 값 변경 또는 삭제, 기존 필드 의미 변경
- 페이지네이션·정렬·필터 방식 변경

선택적인 응답 필드를 추가할 때도 클라이언트 담당자에게 공유한다.

이 중 **기존 클라이언트가 수정 없이 사용할 수 없는 변경**(응답 필드 삭제, 필드 타입 변경, 필수 요청 필드 추가, 기존 enum 값 삭제, 기존 필드 의미 변경, 응답 구조 변경)이 파괴적 변경이다. 파괴적 변경은 기존 API를 즉시 바꾸지 않는다. 팀에서 검토한 뒤 `docs/api/`의 명세를 먼저 고치고, 커밋·PR 제목에 `!`와 `BREAKING CHANGE`를 표시한다([git-convention.md](git-convention.md) §6).

---

## 10. 새 엔드포인트를 추가할 때

1. `docs/api/`의 해당 영역 문서에 **명세를 먼저 쓴다.** 기존 엔드포인트와 같은 형식(경로 제목, 액터, 소유 조건, 헤더, `version`, 요청, 응답, 오류표)을 지킨다.
2. 근거 **요구사항 ID**(`LIST-SEAT-001` 등)를 인용한다. 근거가 없으면 요구사항 문서를 먼저 정한다.
3. 이 문서가 이미 정한 공통 규칙(인증, 페이지네이션, `version`, `Idempotency-Key`, 오류 형태)은 다시 쓰지 않고 참조만 한다.
4. 그다음에 구현한다.

---

## 11. 코드 리뷰 체크리스트
```
[ ] URL이 /api/ 접두사, 복수 명사, kebab-case인가? 버전 세그먼트가 없는가?
[ ] CRUD가 적절한 HTTP 메서드로 표현되었는가?
[ ] GET 요청에 요청 본문을 쓰지 않았는가?
[ ] 요청과 응답에 엔티티를 직접 쓰지 않았는가?
[ ] JSON 필드가 camelCase이고 enum이 대문자 그대로인가?
[ ] 시각이 ISO-8601 +09:00이고 금액이 정수 KRW인가?
[ ] PATCH의 필드 생략과 null이 구분되는가?
[ ] 목록이 items + nextCursor + hasNext이고 정렬 기준이 명세에 있는가?
[ ] limit 기본 20 / 최대 100을 지키는가?
[ ] 사용자가 수정하는 리소스의 변경에 version이 실리고 불일치가 409인가?
[ ] 금전 변경에 Idempotency-Key가 필수이고 재생·재사용 처리가 있는가?
[ ] 오류가 { code, message, fieldErrors } 형태인가?
[ ] 400 / 403 / 404 / 409 / 422 선택이 §7.2와 맞는가?
[ ] fieldErrors를 값 검증 실패에서만 채우는가?
[ ] 공개 읽기가 아닌 엔드포인트가 인증과 소유 조건을 검사하는가?
[ ] 내부 정보와 금융 식별자가 응답에 노출되지 않는가?
[ ] 파일 업로드가 실제 MIME 판정과 한도 검증을 저장 전에 수행하는가?
[ ] docs/api/의 명세와 구현이 일치하고 요구사항 ID가 인용되었는가?
[ ] 파괴적 변경 여부를 확인했는가?
```
