# 채팅·가격제안 API 명세

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` (§13 전체, §10 `chat_room`·`chat_message`·`chat_message_image`·`price_offer`)
> 요구사항: `docs/requirements/offer-chat-requirements.md` (동결된 27개 `OFFER-*` ID)
> **2026-09-01 개정**: 결제 전 채팅방을 없앴다. 결제 전 협상은 가격제안(`price_offer`)만으로 이뤄지고, 채팅방은 결제(주문 생성) 시점에만 만들어진다(`OFFER-CHAT-001`). `offerAvailable`·`minOfferedPrice`·`remainingOfferCount`는 이제 매물 상세(`listing-api.md`)가 노출한다.
> 형식·공통규약 정본: `docs/api/trade-api.md` §1
> ERD: `docs/erd/getit-erd.md` (`listing`·`price_offer`의 정본), 공유 계약 §3 (`chat_room`·`chat_message`·`chat_message_image`의 정본)
> 작성일: 2026-08-27

## 목차

- [1. 범위와 경계](#1-범위와-경계)
- [2. 채팅방 API](#2-채팅방-api)
  - [GET /api/chat-rooms](#get-apichat-rooms)
  - [GET /api/chat-rooms/{roomId}](#get-apichat-roomsroomid)
- [3. 메시지 API](#3-메시지-api)
  - [GET /api/chat-rooms/{roomId}/messages](#get-apichat-roomsroomidmessages)
  - [POST /api/chat-rooms/{roomId}/messages](#post-apichat-roomsroomidmessages)
  - [POST /api/chat-rooms/{roomId}/read](#post-apichat-roomsroomidread)
  - [DELETE /api/chat-rooms/{roomId}](#delete-apichat-roomsroomid)
  - [GET /api/chat-images/{imageId}](#get-apichat-imagesimageid)
- [4. 가격제안 API](#4-가격제안-api)
  - [POST /api/price-offers](#post-apiprice-offers)
  - [GET /api/price-offers](#get-apiprice-offers)
  - [POST /api/price-offers/{priceOfferId}/accept](#post-apiprice-offerspriceofferidaccept)
  - [POST /api/price-offers/{priceOfferId}/reject](#post-apiprice-offerspriceofferidreject)
  - [POST /api/price-offers/{priceOfferId}/withdraw](#post-apiprice-offerspriceofferidwithdraw)
- [5. WebSocket 알림 계약 (HTTP 엔드포인트가 아님)](#5-websocket-알림-계약-http-엔드포인트가-아님)
- [6. 추적성](#6-추적성)

## 1. 범위와 경계

### 1.1 이 문서가 정의하는 것 — 엔드포인트 12개

```
GET    /api/chat-rooms                          GET    /api/chat-rooms/{roomId}
GET    /api/chat-rooms/{roomId}/messages        POST   /api/chat-rooms/{roomId}/messages
POST   /api/chat-rooms/{roomId}/read            DELETE /api/chat-rooms/{roomId}
POST   /api/chat-rooms/{roomId}/restore
GET    /api/chat-images/{imageId}
POST   /api/price-offers                        GET    /api/price-offers
POST   /api/price-offers/{priceOfferId}/accept  POST   /api/price-offers/{priceOfferId}/reject
POST   /api/price-offers/{priceOfferId}/withdraw
```

채팅방을 만드는 공개 엔드포인트는 없다. 방은 주문 생성 트랜잭션이 내부적으로 만든다(`OFFER-CHAT-001`, §6.2).

여기에 HTTP가 아닌 계약 두 개를 더한다 — WebSocket 알림 채널(§5)과 내부 트리거(§6.2).

### 1.2 다른 문서가 정본인 것

| 대상 | 정본 | 이 문서의 역할 |
|---|---|---|
| 제안가 결제 `POST /api/price-offers/{priceOfferId}/purchase` | `docs/api/trade-api.md` §4 | **이 문서는 정의하지 않는다.** 수락이 부여한 결제 권한을 그 엔드포인트가 소비한다 |
| 카드 승인·대사 절차 | `escrow-order-requirements.md`, AP-PAY-010, AP-REC-001 | 대사 결과가 `price_offer`에 미치는 결말만 정의(§6.2) |
| 에이전트 매칭 알고리즘 | AP-MATCH-001~009 | 예약이 매칭을 막는다는 사실과 복귀 시 재실행된다는 사실만 정의 |
| 매물 등록의 `negotiable` 항목 | `listing-requirements.md`(LIST) | 그 값이 가격제안 가능 여부를 결정한다는 것만 정의(OFFER-OFFER-002) |
| 매물 삭제·비활성화, `AVAILABLE` 복귀 시 판매자 제재 확인 | LIST-STATE-003, LIST-STATE-007 | 그 사건이 남은 `PENDING` 제안을 정리한다는 것(`OFFER-OFFER-013`)과 만료 경로가 그 확인을 지난다는 것만 정의 |
| 주문 금액·스냅샷·배송비 | ESCROW-AMT-001, ESCROW-AMT-002 | 참조만 한다 |

### 1.3 공통 규약 승계

`docs/api/trade-api.md` §1을 그대로 따른다. 이 문서에서 실제로 걸리는 항목만 다시 적는다.

- 인증은 `Authorization: Bearer <access-token>`. 없으면 `401 UNAUTHENTICATED`.
- **소유 불일치는 403이다.** `escrow-order-requirements.md` §1.2가 정본이며(타인 소유 리소스에 대한 행위 → 403, 존재 은닉 안 함), 이 문서는 그 규율을 따른다. 아예 없는 리소스·없는 기능은 404다.
- 스키마에 없는 필드는 400, 스키마에 있으나 값이 부적합하면 422, 상태 충돌은 409다.
- 목록은 커서 기반이며 `cursor`(불투명 문자열)와 `limit`(기본 20, 최대 100)을 받는다. 응답은 `items`·`nextCursor`·`hasNext`다.
- 시각은 ISO-8601 `+09:00`, 금액은 정수 KRW, JSON은 `camelCase`이며 ERD 컬럼 `snake_case`와 1:1이다.
- 오류 응답은 `{ "code", "message", "fieldErrors" }`이며 `fieldErrors`는 값 검증 실패에서만 채운다.
- `Idempotency-Key`는 **이 문서의 어떤 엔드포인트에서도 요구하지 않는다.** 외부 금융망 호출을 유발하는 명령이 하나도 없기 때문이다. 결제는 `POST /api/price-offers/{priceOfferId}/purchase`가 담당하고 그 멱등 계약은 자동구매 API §4가 정본이다.
- `version`을 요구하는 명령은 `POST /api/price-offers/{priceOfferId}/accept` 하나뿐이다(§4.3). `chat_room`·`chat_message`·`chat_message_image`·`price_offer`에는 `version` 컬럼이 없다(공유 계약 §3, ERD §3.15).

### 1.4 필드명 ↔ 컬럼 대응

| JSON | 컬럼 | 비고 |
|---|---|---|
| `roomId` | `chat_room.id` | |
| `buyerLastReadMessageId` / `sellerLastReadMessageId` | `chat_room.buyer_last_read_message_id` / `chat_room.seller_last_read_message_id` | 공유 계약 §3의 이름을 그대로 쓴다 |
| `orderId` | `chat_room.order_id` | 방 생성 시점부터 항상 채워져 있다(NOT NULL, 2026-09-01 개정) |
| `messageId` | `chat_message.id` | |
| `offeredPrice` | `price_offer.offered_price` | 장당 단가 |
| `expiresAt` | `price_offer.expires_at` | `ACCEPTED` 이후의 10분 예약 만료 시각 |
| `unreadCount` | 파생값 | 컬럼이 아니라 `id > last_read_message_id` 메시지 개수(OFFER-CHAT-008) |
| `minOfferedPrice` | 파생값 | `ceil(listing.face_value × 0.1 / 1000) × 1000`(OFFER-OFFER-005). 컬럼을 만들지 않는다 |
| `canHide` | 파생값 | 컬럼이 아니라 `order.status ∈ {CONFIRMED, CANCELLED, REFUNDED}`(OFFER-CHAT-011). `DELETE /api/chat-rooms/{roomId}`의 409 판정과 **같은 식**이다 |

### 1.5 존재하지 않는 엔드포인트 — 전부 404 `FEATURE_NOT_FOUND`

OFFER-CHAT-007과 OFFER-OFFER-008에 따라 아래 기능은 만들지 않는다. 경로 자체가 없으므로 404다.

파일 메시지, 음성 메시지, 메시지 반응, 답장, 메시지 수정, 메시지 삭제, 입력 중 표시, 메시지별 읽음 표시·읽은 사람 목록, 판매자 역제안, 수락 취소, 결제 전 채팅방 개설(구매자·판매자 모두 — 방은 주문 생성 시에만 서버가 만든다, `OFFER-CHAT-001`).

`DELETE /api/chat-rooms/{roomId}`는 여기 해당하지 않는다. 메시지를 지우는 경로가 아니라 요청자 목록에서만 방을 감추는 경로이며(`OFFER-CHAT-011`), `chat_message`는 한 행도 건드리지 않는다. 메시지 단위 삭제는 위 목록대로 여전히 없다.

### 1.6 이미지 업로드 계약 — `multipart/form-data` 하나로 고정

**presigned URL을 쓰지 않는다.** OFFER-CHAT-006이 이미지 원본을 앱 서버 로컬 디스크에 저장하도록 정했고 외부 객체 스토리지가 없으므로 presigned가 가리킬 대상 자체가 없다. 또 OFFER-CHAT-005는 한 장이라도 제한을 어기면 메시지 전체를 거부하도록 요구하는데, presigned는 업로드와 메시지 생성이 두 요청으로 갈라져 부분 업로드된 고아 파일이 남는다. 요청 하나 = 트랜잭션 하나가 6주 데모에서 가장 단순하고 all-or-nothing 요구를 그대로 만족한다.

- `type = IMAGE` 전송은 `Content-Type: multipart/form-data`다. 파트는 `payload`(`application/json`) 1개와 `images`(파일) 1~5개다.
- `type = TEXT` 전송은 `Content-Type: application/json`이다. 텍스트 전송에 파일 파트가 없으므로 multipart를 강요하지 않는다.
- 검증은 **저장 전에** 전부 수행한다. 장수 > 5, 장당 크기 > 5,242,880 바이트, 실제 MIME이 `image/jpeg`·`image/png`가 아닌 경우 중 하나라도 걸리면 422로 거부하고 `chat_message`·`chat_message_image`를 만들지 않으며 디스크에도 아무것도 남기지 않는다. MIME 판정은 확장자가 아니라 **바이트 스니핑 결과**로 한다.
- 저장 경로는 `{app.chat.image-dir}/{roomId}/{messageId}-{순번}.{확장자}`이며 이 값이 `chat_message_image.file_path`다. `original_name`·`mime_type`·`size`도 같은 행에 기록한다. 썸네일·리사이즈는 만들지 않는다.
- `file_path`는 응답에 그대로 내보내지 않는다. 클라이언트는 `GET /api/chat-rooms/{roomId}/messages`가 돌려주는 `imageUrl`(`/api/chat-images/{imageId}`)만 쓴다. **그 경로도 이 문서가 정의하는 엔드포인트다**(§3 마지막). 정적 파일 서빙이라 처음에는 세지 않았으나, 인증과 참여자 검사를 거치는 애플리케이션 경로이므로 명세에 둔다 — 빼 두면 구현·명세 대조(`backend/tools/api-diff.py`)에서 "명세 없음"으로 잡힌다.

### 1.7 추가 결정

요구사항 문서에 근거가 없어 이 문서에서 확정한 항목이다.

| 결정 | 이유 |
|---|---|
| `chat_message.text`는 `VARCHAR(2000)` NOT NULL(`type = TEXT`일 때), 공백만으로 이루어진 값 금지 | 공유 계약 §3이 `text?`의 길이를 정하지 않았다. 빈 메시지 생성을 막고 컬럼 타입을 확정해야 구현이 갈리지 않는다 |
| 메시지를 보낸 참여자의 `last_read_message_id`를 같은 트랜잭션에서 그 메시지 id로 올린다 | OFFER-CHAT-008의 계산식(`id > last_read_message_id`)만으로는 자기가 보낸 메시지가 자기 안 읽은 수에 잡힌다 |
| `POST /api/chat-rooms/{roomId}/read`는 단조 증가만 반영한다 | 재연결·경합으로 낮은 id가 늦게 도착해도 읽음이 되감기지 않게 한다 |
| `offerAvailable`·`minOfferedPrice`·`remainingOfferCount`는 매물 상세(`listing-api.md`의 `GET /api/listings/{listingId}`)가 노출하고 이 문서는 정의하지 않는다 | 결제 전에는 채팅방이 없으므로 방 응답에 실을 자리가 없다. 구매자가 "이 매물을 볼 때" 협상 가능 여부를 알아야 하는 지점은 매물 상세이지 방이 아니다(2026-09-01 개정) |
| 가격제안 실시간 알림은 방이 아니라 매물·제안 단위 WebSocket 채널로 발행한다(§5) | 결제 전에는 방이 없어 `/sub/chat-rooms/{roomId}`로 보낼 수 없다. 판매자는 자기 매물의 새 제안을, 구매자는 자기 제안의 상태 변화를 구독한다 |

---

## 2. 채팅방 API

방을 만드는 공개 엔드포인트는 없다. 아래 다섯 엔드포인트는 전부 주문 생성 트랜잭션이 이미 만들어 둔 방을 다룬다(`OFFER-CHAT-001`, §6.2).

### GET /api/chat-rooms

내 채팅방 목록을 방 단위 안 읽은 수와 함께 조회한다. 구매자로 참여한 방과 판매자로 참여한 방을 모두 돌려준다.

- **액터**: `USER`
- **소유 조건**: `chat_room.buyer_id = :authUserId OR listing.seller_id = :authUserId`
- **쿼리 파라미터**: `role`(`BUYER`·`SELLER`, 생략 시 전체), `hidden`(기본 `false`; `true`면 요청자가 감춘 방만 조회), `cursor`, `limit`(기본 20, 최대 100)
- **정렬**: 마지막 메시지의 `(created_at, id)` 내림차순. 메시지가 없는 방은 `chat_room.created_at`을 쓴다.

응답 `200 OK`

```json
{
  "items": [
    {
      "roomId": 7781,
      "listingId": 5133,
      "performanceTitle": "IU HEREH WORLD TOUR",
      "listingTitleSummary": "IU HEREH WORLD TOUR 2매 · 지정석 A석",
      "counterpartNickname": "티켓요정",
      "counterpartImageUrl": "/api/user-images/3fa2c1e0-...",
      "counterpartReviewScore": 4.60,
      "myRole": "BUYER",
      "orderId": 61042,
      "unreadCount": 3,
      "canHide": false,
      "lastMessage": {
        "messageId": 91204,
        "type": "TEXT",
        "preview": "네 오늘 저녁에 PIN 보내드릴게요",
        "createdAt": "2026-08-27T18:31:40+09:00"
      }
    }
  ],
  "nextCursor": "eyJjcmVhdGVkQXQiOiIyMDI2LTA4LTI3VDE4OjMxOjQwKzA5OjAwIiwiaWQiOjc3ODF9",
  "hasNext": false
}
```

- `unreadCount`는 내 역할에 해당하는 `last_read_message_id`보다 큰 `chat_message.id`의 개수다. NULL이면 방의 전체 메시지 수다. 상한 없이 정확히 센다 — 한 방의 메시지 수가 데모 규모에서 문제되지 않는다.
- `orderId`는 항상 non-null이다 — 방은 주문 생성 시에만 만들어지기 때문이다(OFFER-CHAT-001).
- `canHide`는 이 방을 `DELETE /api/chat-rooms/{roomId}`로 감출 수 있는지다(OFFER-CHAT-011). 서버가 그 요청에서 쓰는 판정을 그대로 실어 보내므로, 클라이언트가 주문을 따로 조회하지 않고도 삭제 동작을 띄울지 정할 수 있고 409 `ORDER_IN_PROGRESS`를 맞기 전에 막을 수 있다. 두 값이 갈리지 않도록 서버는 한 곳에서만 판정한다.
- `canHide`는 역할과 무관하다 — 주문 상태만 보므로 같은 방이면 구매자와 판매자에게 같은 값이다. `hidden=true` 응답에서도 같은 값을 유지한다.
- `performanceTitle`은 그 방이 딸린 매물의 공연 제목 그대로다. `listingTitleSummary`가 공연 제목·매수·좌석을 한 문장으로 합친 표시용 문자열인 것과 달리 제목만 담는다 — 목록 한 줄에 상대 닉네임과 나란히 놓을 때 쓴다. **두 필드의 합성 규칙은 서버만 안다.** 클라이언트가 `listingTitleSummary`를 구분자로 잘라 제목을 얻으려 하면 제목 자체에 들어간 구분자에서 깨지므로, 제목이 필요하면 이 필드를 쓴다(2026-09-19 신설).
- `counterpartImageUrl`은 `/api/user-images/{key}`이고, 상대가 사진을 등록하지 않았으면 `null`이다. **이 응답은 요청자 본인의 사진 주소를 어떤 필드로도 담지 않는다** — `counterpartNickname`과 마찬가지로 상대방 것만 나온다(`ACC-PROF-006`).
- `lastMessage.type = 'IMAGE'`이면 `preview`는 `"사진 3장"` 형태의 서버 생성 문자열이다.

상태 선행조건: 없음.

부수 효과: 없음(조회 전용).

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | `cursor` 해석 실패 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `VALIDATION_FAILED` | 422 | `limit > 100` 또는 정수가 아님, `role`이 정의되지 않은 값 |

- **요구사항**: OFFER-CHAT-001, OFFER-CHAT-008, OFFER-CHAT-011

### GET /api/chat-rooms/{roomId}

방 하나의 상세를 조회한다.

- **액터**: `USER`(그 방의 구매자 또는 판매자)
- **소유 조건**: `chat_room.buyer_id = :authUserId OR listing.seller_id = :authUserId`. 불일치는 403 `ROOM_ACCESS_FORBIDDEN`이다.
- **경로 파라미터**: `roomId`

응답 `200 OK`

```json
{
  "roomId": 7781,
  "listingId": 5133,
  "listingType": "NORMAL",
  "listingStatus": "PAID",
  "unitPrice": 52000,
  "faceValue": 100000,
  "quantity": 2,
  "buyerId": 40219,
  "sellerId": 31088,
  "counterpartNickname": "티켓요정",
  "counterpartImageUrl": "/api/user-images/3fa2c1e0-...",
  "myRole": "BUYER",
  "orderId": 61042,
  "unreadCount": 3,
  "myLastReadMessageId": 91180,
  "createdAt": "2026-08-27T18:31:03+09:00"
}
```

이 응답은 결제 이후에만 존재하는 주문 채팅을 조회한다. 결제 전 가격제안 목록·상태는 `GET /api/price-offers`가 정본이며 이 방과 아무 연결이 없다(2026-09-01 개정).

- `unitPrice`는 `NORMAL`이면 `listing.price`(가격제안을 거쳐 체결됐어도 협상 단가가 아니라 그 시점의 공개가·확정가), `DUTCH`이면 체결 시점의 계산 단가다.
- `counterpartImageUrl`은 `/api/user-images/{key}`이고, 상대가 사진을 등록하지 않았으면 `null`이다. **이 응답은 요청자 본인의 사진 주소를 어떤 필드로도 담지 않는다** — `counterpartNickname`과 마찬가지로 상대방 것만 나온다(`ACC-PROF-006`).

상태 선행조건: 없음.

부수 효과: 없음(조회 전용). **읽음 처리를 하지 않는다** — 읽음은 `POST .../read`가 전담한다.

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `ROOM_ACCESS_FORBIDDEN` | 403 | 그 방의 구매자·판매자가 아님 |
| `CHAT_ROOM_NOT_FOUND` | 404 | `roomId` 없음 |

- **요구사항**: OFFER-CHAT-001, OFFER-CHAT-008

---

## 3. 메시지 API

### GET /api/chat-rooms/{roomId}/messages

방의 메시지를 커서 기반으로 조회한다. **재연결 복구의 정본 경로다**(OFFER-CHAT-010).

- **액터**: `USER`(그 방의 구매자 또는 판매자)
- **소유 조건**: `GET /api/chat-rooms/{roomId}`와 동일. 불일치는 403 `ROOM_ACCESS_FORBIDDEN`이다.
- **쿼리 파라미터**

| 이름 | 필수 | 의미 |
|---|---|---|
| `afterMessageId` | 아니오 | 이 id **초과**의 메시지를 `id` 오름차순으로 돌려준다. 재연결 복구용이며 보통 `myLastReadMessageId`를 넣는다 |
| `cursor` | 아니오 | 앞선 응답의 `nextCursor` |
| `limit` | 아니오 | 기본 20, 최대 100 |

- `afterMessageId`가 있으면 오름차순(과거 → 최신), 없으면 내림차순(최신 → 과거)으로 위로 스크롤한다. 두 방향 모두 정렬 축은 `(chat_message.created_at, chat_message.id)`이며 `afterMessageId`와 `cursor`는 함께 쓸 수 있다.

응답 `200 OK`

```json
{
  "items": [
    {
      "messageId": 91201,
      "roomId": 7781,
      "senderId": 31088,
      "type": "TEXT",
      "text": "연석 맞습니다. 사진 보내드릴게요",
      "images": [],
      "createdAt": "2026-08-27T18:29:02+09:00"
    },
    {
      "messageId": 91202,
      "roomId": 7781,
      "senderId": 31088,
      "type": "IMAGE",
      "text": null,
      "images": [
        {
          "imageId": 5510,
          "imageUrl": "/api/chat-images/5510",
          "originalName": "ticket_1.jpg",
          "mimeType": "image/jpeg",
          "size": 842113
        }
      ],
      "createdAt": "2026-08-27T18:29:40+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

**재연결 복구 절차(OFFER-CHAT-010).** 클라이언트는 WebSocket이 끊겼다가 다시 붙으면 (1) `GET /api/chat-rooms/{roomId}` 또는 로컬에 남은 마지막 `messageId`를 기준값으로 잡고, (2) `?afterMessageId=<기준값>`으로 `hasNext = false`가 될 때까지 이 엔드포인트를 호출해 누락분을 시간순으로 채운다. 서버는 미수신 메시지를 위한 재전송 큐를 두지 않는다. `id`가 단조 증가하고 조회가 초과(exclusive) 조건이므로 중복도 유실도 없다.

상태 선행조건: 없음.

부수 효과: 없음(조회 전용).

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | `cursor` 해석 실패 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `ROOM_ACCESS_FORBIDDEN` | 403 | 그 방의 구매자·판매자가 아님 |
| `CHAT_ROOM_NOT_FOUND` | 404 | `roomId` 없음 |
| `VALIDATION_FAILED` | 422 | `limit > 100`, `afterMessageId`가 양의 정수가 아님 |

- **요구사항**: OFFER-CHAT-008, OFFER-CHAT-009, OFFER-CHAT-010

### POST /api/chat-rooms/{roomId}/messages

메시지를 전송한다. 종류는 `TEXT`와 `IMAGE` 둘뿐이다(OFFER-CHAT-004).

- **액터**: `USER`(그 방의 구매자 또는 판매자)
- **소유 조건**: `GET /api/chat-rooms/{roomId}`와 동일. 불일치는 403 `ROOM_ACCESS_FORBIDDEN`이다.
- **헤더**: `Authorization` 필수. `Content-Type`은 `TEXT`면 `application/json`, `IMAGE`면 `multipart/form-data`(§1.6).
- **`version`**: 요구하지 않는다. `chat_message`는 수정·삭제가 없어 경합할 상태가 없다.

요청 — `TEXT`

```json
{ "type": "TEXT", "text": "혹시 오늘 안에 PIN 전달 가능하실까요?" }
```

요청 — `IMAGE` (`multipart/form-data`)

```
--boundary
Content-Disposition: form-data; name="payload"
Content-Type: application/json

{ "type": "IMAGE" }
--boundary
Content-Disposition: form-data; name="images"; filename="ticket_1.jpg"
Content-Type: image/jpeg

<바이너리>
--boundary
Content-Disposition: form-data; name="images"; filename="ticket_2.png"
Content-Type: image/png

<바이너리>
--boundary--
```

응답 `201 Created`

```json
{
  "messageId": 91205,
  "roomId": 7781,
  "senderId": 40219,
  "type": "IMAGE",
  "text": null,
  "images": [
    { "imageId": 5511, "imageUrl": "/api/chat-images/5511", "originalName": "ticket_1.jpg", "mimeType": "image/jpeg", "size": 842113 },
    { "imageId": 5512, "imageUrl": "/api/chat-images/5512", "originalName": "ticket_2.png", "mimeType": "image/png", "size": 1204880 }
  ],
  "createdAt": "2026-08-27T18:33:12+09:00"
}
```

값 규칙

| 항목 | 규칙 | 위반 시 |
|---|---|---|
| `type` | `TEXT` 또는 `IMAGE`만 | 422 `VALIDATION_FAILED` |
| `text` | `TEXT`에서 필수, 공백 제외 1~2000자. `IMAGE`에서는 보내지 않는다 | 422 `VALIDATION_FAILED` |
| `images` 개수 | `IMAGE`에서 1~5개 | 422 `IMAGE_COUNT_EXCEEDED` |
| 장당 크기 | 5,242,880 바이트 이하 | 422 `IMAGE_TOO_LARGE` |
| 실제 MIME | `image/jpeg` 또는 `image/png`만(바이트 스니핑) | 422 `IMAGE_TYPE_NOT_ALLOWED` |

상태 선행조건: 없음. 매물 상태·주문 상태는 전송을 막지 않는다 — 방이 존재하는 한(즉 그 주문이 생성된 이후) 메시지는 언제나 보낼 수 있다.

멱등성: 요구하지 않는다. 같은 본문을 두 번 보내면 메시지 두 건이 생기며, 이는 채팅에서 정상 동작이다.

부수 효과

1. 한 트랜잭션에서 `chat_message` 1행과 `IMAGE`면 `chat_message_image` 1~5행을 만든다. 이미지 바이트는 검증 통과 후 디스크에 쓰고, 트랜잭션이 롤백되면 쓴 파일을 지운다.
2. 같은 트랜잭션에서 발신자 쪽 `last_read_message_id`를 새 메시지 id로 올린다(§1.7).
3. **MySQL 커밋 이후에** §5의 WebSocket으로 `MESSAGE_CREATED`를 발행한다. 발행 실패는 롤백을 유발하지 않으며 이미 커밋된 메시지는 유효하다(OFFER-CHAT-009).
4. 외부 호출 없음.

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | JSON 파싱 실패, 스키마에 없는 필드, `type`과 `Content-Type` 불일치 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `ROOM_ACCESS_FORBIDDEN` | 403 | 그 방의 구매자·판매자가 아님 |
| `CHAT_ROOM_NOT_FOUND` | 404 | `roomId` 없음 |
| `FEATURE_NOT_FOUND` | 404 | 파일·음성 등 정의되지 않은 전송 경로 호출(§1.5) |
| `VALIDATION_FAILED` | 422 | `type`이 `TEXT`·`IMAGE`가 아님, `text` 길이·공백 위반 |
| `IMAGE_COUNT_EXCEEDED` | 422 | 이미지 6장 이상 또는 `IMAGE`인데 0장 |
| `IMAGE_TOO_LARGE` | 422 | 한 장이라도 5MB 초과 |
| `IMAGE_TYPE_NOT_ALLOWED` | 422 | 한 장이라도 JPEG·PNG가 아님 |
| `PAYLOAD_TOO_LARGE` | 413 | 전체 요청 본문이 서버 상한(26MB)을 넘음 |

- **요구사항**: OFFER-CHAT-004, OFFER-CHAT-005, OFFER-CHAT-006, OFFER-CHAT-007, OFFER-CHAT-008, OFFER-CHAT-009

### POST /api/chat-rooms/{roomId}/read

방을 읽음 처리한다. 참여자별 `last_read_message_id` 하나만 갱신하며 메시지별 읽음 레코드를 만들지 않는다(OFFER-CHAT-008).

- **액터**: `USER`(그 방의 구매자 또는 판매자)
- **소유 조건**: `GET /api/chat-rooms/{roomId}`와 동일. 불일치는 403 `ROOM_ACCESS_FORBIDDEN`이다.
- **`version`**: 요구하지 않는다. 단조 증가 갱신이라 되감기가 구조적으로 불가능하다.

요청

```json
{ "lastReadMessageId": 91205 }
```

응답 `200 OK`

```json
{ "roomId": 7781, "myRole": "BUYER", "lastReadMessageId": 91205, "unreadCount": 0 }
```

- 갱신 컬럼은 `myRole`에 따라 `chat_room.buyer_last_read_message_id` 또는 `chat_room.seller_last_read_message_id`다.
- `lastReadMessageId`가 현재 값보다 작거나 같으면 **아무것도 바꾸지 않고** 현재 값으로 `200 OK`를 반환한다. 재연결 시 같은 값을 여러 번 보내도 안전하다.

상태 선행조건: 없음.

멱등성: 본질적으로 멱등하다(단조 증가). `Idempotency-Key`를 요구하지 않는다.

부수 효과: `chat_room` 1행의 해당 컬럼 갱신과, 같은 트랜잭션에서 요청자가 받은 그 방의 안 읽은 `CHAT_MESSAGE_RECEIVED` 알림을 읽은 데까지 읽음으로 바꾸는 것(OFFER-CHAT-013 — 갱신 뒤 마커보다 큰 메시지가 남아 있으면 그 첫 메시지의 `created_at`보다 먼저 생긴 알림만, 없으면 그 방 전부). 새 알림 발행·외부 호출 없음. 상대방에게 읽음 이벤트를 보내지 않는다 — 메시지별 읽음 표시를 만들지 않기 때문이다.

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | JSON 파싱 실패, 스키마에 없는 필드 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `ROOM_ACCESS_FORBIDDEN` | 403 | 그 방의 구매자·판매자가 아님 |
| `CHAT_ROOM_NOT_FOUND` | 404 | `roomId` 없음 |
| `MESSAGE_NOT_IN_ROOM` | 422 | `lastReadMessageId`가 그 방의 메시지가 아님 |
| `VALIDATION_FAILED` | 422 | `lastReadMessageId`가 양의 정수가 아님 |

- **요구사항**: OFFER-CHAT-008, OFFER-CHAT-013

---

### DELETE /api/chat-rooms/{roomId}

거래가 끝난 방을 삭제한다. 요청자 목록에서만 빠지고 방·메시지 행은 30일 보관 뒤 파기 조건을 만족할 때 지운다(OFFER-CHAT-011). 화면의 이름도 '삭제'다.

- **액터**: `USER`(그 방의 구매자 또는 판매자)
- **소유 조건**: `GET /api/chat-rooms/{roomId}`와 동일. 불일치는 403 `ROOM_ACCESS_FORBIDDEN`이다.
- **`version`**: 요구하지 않는다. `chat_room`에 `version`이 없고(ERD §3.22) 되돌릴 수 있는 전이가 아니다.

요청 본문 없음. 응답 `204 No Content`, 본문 없음.

- 갱신 컬럼은 요청자 역할에 따라 `chat_room.buyer_hidden_at` 또는 `chat_room.seller_hidden_at`이다.
- **감춘 뒤에도** `GET /api/chat-rooms/{roomId}`와 `GET /api/chat-rooms/{roomId}/messages`는 그대로 `200 OK`다. 빠지는 것은 `GET /api/chat-rooms` 목록뿐이다. 주문 상세에서 그 방으로 직접 들어오는 경로를 살려 두기 위해서다.
- 새 메시지가 저장되면 구매자와 판매자의 `hidden_at`을 모두 NULL로 되돌려 양쪽 목록에 방을 다시 노출한다.
- 상대방의 목록·안 읽은 수·메시지는 아무 영향을 받지 않는다.

상태 선행조건: 그 방 주문의 `order.status`가 `CONFIRMED`·`CANCELLED`·`REFUNDED` 중 하나여야 한다. `PAID`·`TICKET_SENT`·`REFUND_PENDING`·`DISPUTED`는 409 `ORDER_IN_PROGRESS`다.

멱등성: 본질적으로 멱등하다. 이미 감춘 방을 다시 감춰도 `204`이고 처음 감춘 시각이 유지된다. `Idempotency-Key`를 요구하지 않는다.

부수 효과: `chat_room` 1행의 해당 컬럼 갱신. 이 요청으로는 `chat_message`·`chat_message_image`가 바뀌지 않는다 — 파기는 §6.2의 보관 스케줄러가 한다. 알림·외부 호출·WebSocket 발행 없음.

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `ROOM_ACCESS_FORBIDDEN` | 403 | 그 방의 구매자·판매자가 아님 |
| `CHAT_ROOM_NOT_FOUND` | 404 | `roomId` 없음 |
| `ORDER_IN_PROGRESS` | 409 | 주문이 아직 종결되지 않음 |

- **요구사항**: OFFER-CHAT-011

---

### POST /api/chat-rooms/{roomId}/restore

요청자가 삭제한 방을 일반 채팅 목록에 다시 표시한다(OFFER-CHAT-011). 화면에는 이 경로를 쓰는 곳이 없다 — 사용자에게는 삭제이기 때문이다. 이미 파기된 방은 404 `CHAT_ROOM_NOT_FOUND`다.

- **액터**: `USER`(그 방의 구매자 또는 판매자)
- **소유 조건**: `GET /api/chat-rooms/{roomId}`와 동일. 불일치는 403 `ROOM_ACCESS_FORBIDDEN`이다.
- 요청 본문 없음. 응답 `204 No Content`, 본문 없음.
- 요청자 역할의 `buyer_hidden_at` 또는 `seller_hidden_at`만 NULL로 되돌리며 상대방 상태는 바꾸지 않는다.
- 이미 표시 중인 방에 다시 요청해도 `204`인 멱등 동작이다. 주문 상태 선행조건은 없다.

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `ROOM_ACCESS_FORBIDDEN` | 403 | 그 방의 구매자·판매자가 아님 |
| `CHAT_ROOM_NOT_FOUND` | 404 | `roomId` 없음 |

- **요구사항**: OFFER-CHAT-011

---

### GET /api/chat-images/{imageId}

이미지 메시지의 원본 바이트를 내려준다. 메시지 목록의 `imageUrl`이 가리키는 경로이며 클라이언트가 직접 조립하지 않는다.

- **액터**: `USER`(그 이미지가 속한 방의 구매자 또는 판매자)
- **소유 조건**: `imageId` → `chat_message_image.message_id` → `chat_message.room_id`로 거슬러 올라가 그 방의 참여자인지 본다. 불일치는 403 `ROOM_ACCESS_FORBIDDEN`이다.
- **`version`·`Idempotency-Key`**: 요구하지 않는다. 읽기다.

요청 본문 없음. 쿼리 파라미터를 받지 않는다 — 붙이면 400 `MALFORMED_REQUEST`다.

응답 `200 OK`. **본문은 JSON이 아니라 이미지 바이트다** — 공통 규약(§1.3)의 봉투 형태가 적용되지 않는 이 문서의 유일한 응답이다.

| 헤더 | 값 | 이유 |
|---|---|---|
| `Content-Type` | `chat_message_image.mime_type` (`image/jpeg` 또는 `image/png`) | 저장 시 바이트 스니핑으로 판정한 값 그대로다(§1.6) |
| `Content-Length` | `chat_message_image.size` | |
| `Content-Disposition` | `inline` | 채팅 말풍선 안에서 바로 보여 준다. 내려받기를 강요하지 않는다 |
| `Cache-Control` | `no-store` | 참여자 전용 자원이라 공유 캐시·디스크에 남기지 않는다 |
| `X-Content-Type-Options` | `nosniff` | 업로더가 만든 파일이므로 브라우저가 타입을 다시 추측하게 두지 않는다 |

- **방을 감춘 뒤에도 200이다.** `DELETE /api/chat-rooms/{roomId}`는 목록에서만 뺀다.
- 썸네일·리사이즈 파라미터는 없다. 원본 한 장뿐이다(§1.6).
- 파일이 DB 행은 있는데 디스크에 없으면 500이다. 404로 바꾸지 않는다 — 없는 리소스가 아니라 서버 상태가 깨진 것이다.

부수 효과: 없다. 읽기 전용이며 알림·WebSocket 발행도 없다.

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 허용하지 않는 쿼리 파라미터가 붙음 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `ROOM_ACCESS_FORBIDDEN` | 403 | 그 이미지가 속한 방의 참여자가 아님 |
| `NOT_FOUND` | 404 | `imageId` 없음, 또는 그 이미지가 가리키는 메시지가 없음 |

- **요구사항**: OFFER-CHAT-006 (원본 저장 위치와 메타데이터), OFFER-CHAT-001 (참여자는 그 주문의 구매자와 매물의 판매자뿐)

---

## 4. 가격제안 API

### 4.1 가격제안 표현

```json
{
  "priceOfferId": 2061,
  "listingId": 5133,
  "buyerId": 40219,
  "buyerNickname": "콘서트가자",
  "buyerReviewScore": 4.20,
  "offeredPrice": 52000,
  "status": "ACCEPTED",
  "expiresAt": "2026-08-27T18:41:03+09:00",
  "createdAt": "2026-08-27T18:29:55+09:00",
  "updatedAt": "2026-08-27T18:31:03+09:00"
}
```

- `status`는 `PENDING`·`ACCEPTED`·`PAID`·`REJECTED`·`WITHDRAWN`·`EXPIRED` 여섯 개뿐이다.
- 허용 전이는 `PENDING → ACCEPTED`·`REJECTED`·`WITHDRAWN`과 `ACCEPTED → PAID`·`EXPIRED`뿐이며, 그 밖의 전이 요청은 전부 409 `PRICE_OFFER_NOT_TRANSITIONABLE`이다(OFFER-OFFER-011). 종결 상태에서 `PENDING`으로 돌아가는 경로는 없다.
- `expiresAt`은 `ACCEPTED`에서만 non-null이다.
- `price_offer`에는 `version` 컬럼이 없다(ERD §3.15). 동시성은 상태 전이 조건부 갱신과 매물 행 잠금으로 막는다(OFFER-RESV-005).

### 4.2 공통 도메인 검증 — 제안 금액

`offeredPrice`는 **장당 단가**이며 아래 세 조건을 모두 만족해야 한다(OFFER-OFFER-004).

| 조건 | 식 | 위반 시 `fieldErrors[].code` |
|---|---|---|
| 정가의 10% 이상 | `offeredPrice >= ceil(listing.face_value × 0.1 / 1000) × 1000` | `OFFER_BELOW_MINIMUM` |
| 현재 공개 단가 미만 | `offeredPrice < listing.price` | `OFFER_NOT_BELOW_PUBLIC_PRICE` |
| 1,000원 단위 | `offeredPrice % 1000 == 0` | `OFFER_NOT_MULTIPLE_OF_1000` |

- 최소 제안 단가는 `ceil(face_value × 10% / 1,000) × 1,000`이며 올림한다(OFFER-OFFER-005). 정가 132,000원이면 13,200원을 올려 14,000원이다.
- 공개 단가와 **같은** 금액은 협상이 아니므로 거부한다.
- 이 검증에서 탈락한 요청은 `price_offer` 행을 만들지 않으므로 **3회 한도를 소모하지 않는다**.

### POST /api/price-offers

구매자가 일반매물에 가격을 제안한다. **채팅방을 거치지 않는다** — 결제 전에는 방이 없으므로 이 요청은 매물에 직접 걸린다(2026-09-01 개정).

- **액터**: `USER`(구매자)
- **소유 조건**: `listing.seller_id <> :authUserId`. 매물의 판매자 본인이 호출하면 409 상태 충돌이다 — 자기 매물에는 제안할 수 없다(OFFER-OFFER-003).
- **헤더**: `Authorization` 필수. `Idempotency-Key`는 요구하지 않는다(외부 호출 없음).
- **`version`**: 요구하지 않는다. 이 명령은 `listing`을 바꾸지 않는다(OFFER-OFFER-001).

요청

```json
{ "listingId": 5133, "offeredPrice": 52000 }
```

응답 `201 Created` — §4.1의 표현, `status = "PENDING"`, `expiresAt = null`.

상태 선행조건

- `listing.seller_id <> :authUserId`여야 한다. 아니면 409 `OFFER_NOT_ALLOWED`다(자기 매물 제안 금지).
- `listing.type = 'NORMAL' AND listing.negotiable = true`여야 한다. 아니면 409 `OFFER_NOT_ALLOWED`다. `DUTCH` 매물과 `negotiable = false` 매물이 여기 해당한다(OFFER-OFFER-003).
- `listing.status = 'AVAILABLE'`이어야 한다. 아니면 409 `LISTING_NOT_AVAILABLE`이다.
- 같은 `(listing_id, buyer_id)`의 `price_offer` 행 수가 3 미만이어야 한다. 3이면 409 `OFFER_LIMIT_EXCEEDED`이며, 이 개수에는 `REJECTED`·`WITHDRAWN`·`EXPIRED`가 모두 포함된다(OFFER-OFFER-006).
- 같은 `(listing_id, buyer_id)`에 `PENDING` 제안이 없어야 한다. 있으면 409 `OFFER_ALREADY_PENDING`이며, 금액을 바꾸려면 먼저 철회한다(OFFER-OFFER-007). 서로 다른 매물의 `PENDING`은 개수를 제한하지 않는다.

부수 효과

1. `price_offer` 1행 생성(`status = 'PENDING'`, `listing_id = :listingId`, `expires_at = NULL`).
2. `listing.price`를 바꾸지 않고 에이전트 매칭도 실행하지 않는다(OFFER-OFFER-001).
3. 커밋 이후 판매자에게 §5의 `PRICE_OFFER_EVENT`(`eventType = "CREATED"`)를 발행한다.

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | JSON 파싱 실패, 스키마에 없는 필드(최저 제안가 등 존재하지 않는 필드 포함, OFFER-OFFER-002) |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `LISTING_NOT_FOUND` | 404 | `listingId` 매물 없음 |
| `OFFER_NOT_ALLOWED` | 409 | 매물의 판매자 본인, `DUTCH` 매물, 또는 `negotiable = false` |
| `LISTING_NOT_AVAILABLE` | 409 | 매물이 `AVAILABLE`이 아님 |
| `OFFER_LIMIT_EXCEEDED` | 409 | 그 매물에 이미 3건 제안함 |
| `OFFER_ALREADY_PENDING` | 409 | 그 매물에 `PENDING` 제안이 이미 있음 |
| `VALIDATION_FAILED` | 422 | §4.2의 세 금액 조건 중 하나라도 위반(`fieldErrors`에 위반 코드 전부 채움) |

- **요구사항**: OFFER-OFFER-001, OFFER-OFFER-002, OFFER-OFFER-003, OFFER-OFFER-004, OFFER-OFFER-005, OFFER-OFFER-006, OFFER-OFFER-007

### GET /api/price-offers

가격제안 목록을 조회한다. **판매자가 한 매물의 여러 `PENDING` 제안을 비교하는 화면의 정본 경로다**(OFFER-OFFER-009).

- **액터**: `USER`(구매자 또는 판매자)
- **소유 조건**: `role = 'SELLER'`면 `listing.seller_id = :authUserId`, `role = 'BUYER'`면 `price_offer.buyer_id = :authUserId`. 소유하지 않은 매물의 `listingId`를 지정하면 403 `LISTING_ACCESS_FORBIDDEN`이다.
- **쿼리 파라미터**: `role`(`BUYER`·`SELLER`, 필수), `listingId`(선택, `SELLER`에서 한 매물로 좁힐 때), `status`(선택, 콤마 구분 다중 지정), `cursor`, `limit`(기본 20, 최대 100)
- **정렬**: `offered_price` 내림차순, 동률은 `created_at` 오름차순. 판매자가 가장 높은 제안부터 비교하도록 금액을 1축으로 둔다.

응답 `200 OK`

```json
{
  "items": [
    {
      "priceOfferId": 2061, "listingId": 5133,
      "buyerId": 40219, "buyerNickname": "콘서트가자", "buyerReviewScore": 4.20,
      "offeredPrice": 52000, "status": "PENDING", "expiresAt": null,
      "createdAt": "2026-08-27T18:29:55+09:00", "updatedAt": "2026-08-27T18:29:55+09:00"
    },
    {
      "priceOfferId": 2058, "listingId": 5133,
      "buyerId": 40488, "buyerNickname": "직관러", "buyerReviewScore": 5.00,
      "offeredPrice": 48000, "status": "PENDING", "expiresAt": null,
      "createdAt": "2026-08-27T17:55:31+09:00", "updatedAt": "2026-08-27T17:55:31+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

- `role = 'BUYER'`이면 `buyerNickname`·`buyerReviewScore`는 본인 값이며 판매자 식별자는 노출하지 않는다.
- 판매자는 여러 `PENDING`을 **볼 수만** 있고 수락은 하나만 가능하다. 그 제약은 아래 accept가 강제한다.

상태 선행조건: 없음.

부수 효과: 없음(조회 전용).

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | `cursor` 해석 실패, `role` 누락 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `LISTING_ACCESS_FORBIDDEN` | 403 | `role = 'SELLER'`인데 `listingId`가 내 매물이 아님 |
| `LISTING_NOT_FOUND` | 404 | `listingId` 매물 없음 |
| `VALIDATION_FAILED` | 422 | `limit > 100`, `role`·`status`가 정의되지 않은 값 |

- **요구사항**: OFFER-OFFER-009, OFFER-OFFER-011

### POST /api/price-offers/{priceOfferId}/accept

판매자가 제안 하나를 수락한다. **같은 트랜잭션에서 매물을 그 구매자 전용으로 10분 예약하고 나머지 `PENDING`을 전부 거절한다.**

- **액터**: `USER`(매물의 판매자)
- **소유 조건**: `listing.seller_id = :authUserId`. 불일치는 403 `PRICE_OFFER_ACCESS_FORBIDDEN`이다.
- **헤더**: `Authorization` 필수. `Idempotency-Key`는 요구하지 않는다(외부 호출 없음).
- **`version`**: `listingVersion` 필수. 판매자가 낡은 화면을 보고 수락하는 것을 막는 stale-read 가드이며, 성공하면 `listing.version`이 1 증가한다. `price_offer`에는 `version`이 없다.

요청

```json
{ "listingVersion": 3 }
```

응답 `200 OK`

```json
{
  "priceOfferId": 2061,
  "listingId": 5133,
  "buyerId": 40219,
  "offeredPrice": 52000,
  "status": "ACCEPTED",
  "expiresAt": "2026-08-27T18:41:03+09:00",
  "listingStatus": "RESERVED",
  "reservedUntil": "2026-08-27T18:41:03+09:00",
  "rejectedPriceOfferIds": [2058, 2044],
  "listingVersion": 4,
  "updatedAt": "2026-08-27T18:31:03+09:00"
}
```

상태 선행조건

- `price_offer.status = 'PENDING'`이어야 한다. 그 외는 409 `PRICE_OFFER_NOT_TRANSITIONABLE`이다.
- `listing.status = 'AVAILABLE'`이어야 한다. 아니면 409 `LISTING_NOT_AVAILABLE`이며 아무 상태도 바꾸지 않는다(OFFER-RESV-001). 같은 매물의 **두 번째 수락 요청은 이 조건에 걸려 409**다 — 첫 수락이 이미 매물을 `RESERVED`로 바꿨기 때문이다(OFFER-OFFER-009).
- `listingVersion`이 현재 값과 다르면 409 `VERSION_CONFLICT`이며 아무 상태도 바꾸지 않는다.
- 제안이 지금 매물 조건(`OFFER-OFFER-003`·`OFFER-OFFER-004`)을 만족하지 않으면 409 `OFFER_NOT_ALLOWED`이며 아무 상태도 바꾸지 않는다(OFFER-OFFER-015). 매물 수정이 그런 제안을 이미 거절하므로 정상 경로에서는 나지 않는 방어선이다.

부수 효과 — 전부 한 트랜잭션이며 시작 시 `SELECT ... FOR UPDATE`로 매물 행을 잠근다(OFFER-RESV-005).

1. 매물 행 잠금 획득 후 위 선행조건을 재확인한다.
2. `price_offer.status = 'ACCEPTED'`, `price_offer.expires_at = now + 10분`.
3. `listing.status = 'RESERVED'`, `listing.reserved_buyer_id = price_offer.buyer_id`, `listing.reserved_until = price_offer.expires_at`, `listing.version += 1`.
4. 같은 매물의 나머지 `PENDING` 제안을 전부 `REJECTED`로 바꾼다(OFFER-OFFER-009). 그 제안들은 이미 각 구매자의 3회 한도에 포함되어 있다.
5. **`listing.price`를 바꾸지 않고 에이전트 매칭을 실행하지 않는다**(OFFER-OFFER-001). 예약 동안 다른 수동 구매와 매칭은 `RESERVED` 상태로 차단된다(OFFER-RESV-002).
6. 커밋 이후 수락된 구매자와 거절된 구매자들에게 §5의 `PRICE_OFFER_EVENT`를 발행한다.
7. 외부 호출 없음.

**결제 권한.** 이 엔드포인트가 하는 일은 여기까지다. 예약 구매자는 `POST /api/price-offers/{priceOfferId}/purchase`(자동구매 API §4가 정본)로 `expiresAt` 전에 제안가를 결제하며, 성공하면 그 엔드포인트가 `price_offer.status = 'PAID'`를 기록한다(OFFER-RESV-006). 예약 구매자가 아닌 사용자의 결제 요청은 그 엔드포인트에서 409다.

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | JSON 파싱 실패, `listingVersion` 누락, 스키마에 없는 필드 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `PRICE_OFFER_ACCESS_FORBIDDEN` | 403 | 그 매물의 판매자가 아님 |
| `PRICE_OFFER_NOT_FOUND` | 404 | `priceOfferId` 없음 |
| `FEATURE_NOT_FOUND` | 404 | 수락 취소·역제안 호출(§1.5) |
| `PRICE_OFFER_NOT_TRANSITIONABLE` | 409 | 제안이 `PENDING`이 아님 |
| `LISTING_NOT_AVAILABLE` | 409 | 매물이 `AVAILABLE`이 아님(두 번째 수락 포함) |
| `VERSION_CONFLICT` | 409 | `listingVersion` 불일치 |
| `OFFER_NOT_ALLOWED` | 409 | 제안이 지금 매물 조건을 만족하지 않음(`DUTCH`·`negotiable = false`·제안가 ≥ 공개 단가·최소 제안 단가 미달) |
| `VALIDATION_FAILED` | 422 | `listingVersion`이 0 이상 정수가 아님 |

- **요구사항**: OFFER-OFFER-001, OFFER-OFFER-008, OFFER-OFFER-009, OFFER-OFFER-011, OFFER-OFFER-015, OFFER-RESV-001, OFFER-RESV-002, OFFER-RESV-005, OFFER-RESV-006

### POST /api/price-offers/{priceOfferId}/reject

판매자가 제안을 거절한다.

- **액터**: `USER`(매물의 판매자)
- **소유 조건**: `listing.seller_id = :authUserId`. 불일치는 403 `PRICE_OFFER_ACCESS_FORBIDDEN`이다.
- **헤더**: `Authorization` 필수.
- **`version`**: 요구하지 않는다. 이 명령은 `listing`을 바꾸지 않는다.

요청: 본문 없음.

응답 `200 OK`

```json
{
  "priceOfferId": 2058,
  "listingId": 5133,
  "buyerId": 40488,
  "offeredPrice": 48000,
  "status": "REJECTED",
  "expiresAt": null,
  "updatedAt": "2026-08-27T18:33:50+09:00"
}
```

상태 선행조건: `price_offer.status = 'PENDING'`이어야 한다. 그 외는 409 `PRICE_OFFER_NOT_TRANSITIONABLE`이다(OFFER-OFFER-011).

부수 효과: `price_offer.status = 'REJECTED'` 1행. 매물·공개가격·매칭에 아무 영향이 없다. 거절된 제안도 그 구매자의 3회 한도에 포함된 채로 남는다(OFFER-OFFER-006). 커밋 이후 구매자에게 `PRICE_OFFER_EVENT`를 발행한다. 판매자에게 역제안 경로는 없다(OFFER-OFFER-008).

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `PRICE_OFFER_ACCESS_FORBIDDEN` | 403 | 그 매물의 판매자가 아님 |
| `PRICE_OFFER_NOT_FOUND` | 404 | `priceOfferId` 없음 |
| `PRICE_OFFER_NOT_TRANSITIONABLE` | 409 | 제안이 `PENDING`이 아님 |

- **요구사항**: OFFER-OFFER-006, OFFER-OFFER-008, OFFER-OFFER-009, OFFER-OFFER-011

### POST /api/price-offers/{priceOfferId}/withdraw

구매자가 자기 `PENDING` 제안을 철회한다. `ACCEPTED` 이후에는 철회할 수 없다(OFFER-OFFER-010).

- **액터**: `USER`(제안한 구매자)
- **소유 조건**: `price_offer.buyer_id = :authUserId`. 불일치는 403 `PRICE_OFFER_ACCESS_FORBIDDEN`이다.
- **헤더**: `Authorization` 필수.
- **`version`**: 요구하지 않는다. 이 명령은 `listing`을 바꾸지 않는다.

요청: 본문 없음.

응답 `200 OK`

```json
{
  "priceOfferId": 2061,
  "listingId": 5133,
  "offeredPrice": 52000,
  "status": "WITHDRAWN",
  "expiresAt": null,
  "remainingOfferCount": 1,
  "updatedAt": "2026-08-27T18:35:12+09:00"
}
```

상태 선행조건

- `price_offer.status = 'PENDING'`이어야 한다. `ACCEPTED`·`PAID`·`REJECTED`·`WITHDRAWN`·`EXPIRED`는 409 `PRICE_OFFER_NOT_TRANSITIONABLE`이며 예약도 매물 상태도 바뀌지 않는다.
- **철회는 예약을 풀지 않는다.** 예약을 푸는 경로는 만료 하나뿐이다(OFFER-RESV-003).

부수 효과: `price_offer.status = 'WITHDRAWN'` 1행. 철회한 제안도 3회 한도에 포함된 채로 남으므로 `remainingOfferCount`는 늘지 않는다(OFFER-OFFER-006). 철회 후에는 같은 매물에 새 제안을 만들 수 있다(잔여 횟수가 있을 때, OFFER-OFFER-007). 커밋 이후 판매자에게 `PRICE_OFFER_EVENT`를 발행한다.

오류

| 코드 | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `PRICE_OFFER_ACCESS_FORBIDDEN` | 403 | 내 제안이 아님 |
| `PRICE_OFFER_NOT_FOUND` | 404 | `priceOfferId` 없음 |
| `PRICE_OFFER_NOT_TRANSITIONABLE` | 409 | 제안이 `PENDING`이 아님(`ACCEPTED` 이후 철회 포함) |

- **요구사항**: OFFER-OFFER-006, OFFER-OFFER-007, OFFER-OFFER-010, OFFER-OFFER-011

---

## 5. WebSocket 알림 계약 (HTTP 엔드포인트가 아님)

**이 절은 엔드포인트를 정의하지 않는다.** WebSocket은 알림 전용 단방향 채널이며 메시지 생성 경로가 아니다(OFFER-CHAT-009). 서버는 클라이언트 → 서버 방향의 목적지(`@MessageMapping`)를 **하나도 두지 않는다.** 전송은 언제나 `POST /api/chat-rooms/{roomId}/messages`다.

### 5.1 연결과 구독

메시지 알림과 가격제안 알림은 서로 다른 목적지를 쓴다 — 결제 전에는 방이 없으므로 방 기준 채널 하나로 둘 다 못 보낸다(2026-09-01 개정).

| 항목 | 값 |
|---|---|
| 프로토콜 | STOMP over WebSocket (Spring `@EnableWebSocketMessageBroker`) |
| 핸드셰이크 경로 | `/ws-chat` |
| 인증 | STOMP `CONNECT` 프레임의 `Authorization: Bearer <access-token>` 헤더. 없거나 유효하지 않으면 `ERROR` 프레임 후 연결 종료 |
| 확인 신호 | STOMP `heart-beat` 양방향 10초(`app.chat.heartbeat`). 서버가 간격의 세 배(30초) 동안 아무것도 받지 못하면 `message:Session closed.`인 `ERROR` 프레임을 보내고 닫는다(OFFER-CHAT-012) |
| 발행 주체 | 서버 전용 (`SimpMessagingTemplate`) |

| 구독 경로 | 용도 | 구독 인가 |
|---|---|---|
| `/sub/chat-rooms/{roomId}` | `MESSAGE_CREATED` — 그 방의 메시지 알림 | `chat_room.buyer_id = 인증 사용자 OR listing.seller_id = 인증 사용자`. 방은 결제 이후에만 존재하므로 이 구독도 결제 이후에만 의미가 있다 |
| `/sub/listings/{listingId}/price-offers` | `PRICE_OFFER_EVENT` 중 `CREATED`·`WITHDRAWN`·`EXPIRED` — 그 매물에 새로 들어오거나 사라진 제안 알림(판매자용, 여러 `PENDING`을 실시간으로 비교하는 화면이 씀) | `listing.seller_id = 인증 사용자` |
| `/sub/price-offers/{priceOfferId}` | `PRICE_OFFER_EVENT` 중 그 제안 하나의 `ACCEPTED`·`REJECTED`·`EXPIRED`·`PAID` — 자기 제안의 결과 알림(구매자용) | `price_offer.buyer_id = 인증 사용자` |

불일치면 `ERROR` 프레임을 보내고 구독을 거부한다. 참여자·소유자가 아닌 구독으로 남의 대화·제안을 받는 경로는 없다.

클라이언트는 `ERROR`를 받으면 다시 연결하지 않는다. 같은 거절이 되풀이되기 때문이다. **`message:Session closed.`만 예외다** — 권한 거절이 아니라 확인 신호가 늦은 것이므로 다시 연결한다. 가려진 탭은 브라우저가 타이머를 늦춰 이 경로로 자주 끊긴다.

### 5.2 이벤트 페이로드

**커밋 순서 불변식.** 모든 이벤트는 **MySQL 트랜잭션 커밋 이후**(`TransactionSynchronization.afterCommit`)에만 발행한다. 커밋되지 않은 메시지·제안은 어떤 경우에도 알리지 않는다. 발행 실패는 롤백을 유발하지 않으며 이미 커밋된 행은 유효하다(OFFER-CHAT-009).

`MESSAGE_CREATED` — `POST /api/chat-rooms/{roomId}/messages` 커밋 직후, `/sub/chat-rooms/{roomId}`로 발행

```json
{
  "eventType": "MESSAGE_CREATED",
  "roomId": 7781,
  "message": {
    "messageId": 91205,
    "senderId": 40219,
    "type": "IMAGE",
    "text": null,
    "images": [
      { "imageId": 5511, "imageUrl": "/api/chat-images/5511", "originalName": "ticket_1.jpg", "mimeType": "image/jpeg", "size": 842113 }
    ],
    "createdAt": "2026-08-27T18:33:12+09:00"
  }
}
```

`PRICE_OFFER_EVENT` — 제안 생성·수락·거절·철회·만료 커밋 직후, `/sub/listings/{listingId}/price-offers`와 `/sub/price-offers/{priceOfferId}` 양쪽에 각각 발행(§5.1의 구독 인가에 따라 실제로 받는 쪽만 받는다)

```json
{
  "eventType": "PRICE_OFFER_EVENT",
  "listingId": 5133,
  "priceOfferId": 2061,
  "offerEvent": "ACCEPTED",
  "offeredPrice": 52000,
  "status": "ACCEPTED",
  "expiresAt": "2026-08-27T18:41:03+09:00",
  "occurredAt": "2026-08-27T18:31:03+09:00"
}
```

- `offerEvent`는 `CREATED`·`ACCEPTED`·`REJECTED`·`WITHDRAWN`·`EXPIRED`·`PAID`다.
- 이 이벤트는 방과 무관하다. 결제 전 가격제안에는 방이 없고, 클라이언트는 이 이벤트를 받으면 `GET /api/price-offers`를 다시 호출해 최신 상태를 갱신한다.

### 5.3 재연결 복구

연결이 끊겨도 메시지·제안은 유효하다. **서버는 미수신 이벤트 재전송 큐를 두지 않는다.** 복구의 정본은 REST 조회다(OFFER-CHAT-010).

메시지 복구

1. 클라이언트가 `/ws-chat`에 다시 연결하고 `/sub/chat-rooms/{roomId}`를 다시 구독한다. 화면을 가렸다가 다시 열면 연결이 남아 있어도 구독부터 다시 한다(OFFER-CHAT-012).
2. 구독 직후 `GET /api/chat-rooms/{roomId}/messages?afterMessageId=<로컬에 남은 마지막 messageId>`를 `hasNext = false`가 될 때까지 호출한다. 로컬 값이 없으면 `GET /api/chat-rooms/{roomId}`의 `myLastReadMessageId`를 기준으로 삼는다.
3. 복구 중 도착한 실시간 이벤트는 `messageId` 기준으로 중복 제거한다. 조회가 초과(exclusive) 조건이고 `id`가 단조 증가하므로 유실도 중복도 남지 않는다.

가격제안 복구: 재구독 직후 `GET /api/price-offers`를 한 번 호출해 최신 상태로 맞춘다. `price_offer`는 최종 상태만 의미가 있으므로(중간 이벤트를 순서대로 재생할 필요 없음) 이 조회 하나로 충분하다.

---

## 6. 추적성

### 6.1 엔드포인트 → 요구사항

| # | 엔드포인트 | 액터 | 구현 요구사항 |
|---|---|---|---|
| 1 | `GET /api/chat-rooms` | USER | OFFER-CHAT-001, OFFER-CHAT-008, OFFER-CHAT-011 |
| 2 | `GET /api/chat-rooms/{roomId}` | USER | OFFER-CHAT-001, OFFER-CHAT-008 |
| 3 | `GET /api/chat-rooms/{roomId}/messages` | USER | OFFER-CHAT-008, OFFER-CHAT-009, OFFER-CHAT-010 |
| 4 | `POST /api/chat-rooms/{roomId}/messages` | USER | OFFER-CHAT-004, OFFER-CHAT-005, OFFER-CHAT-006, OFFER-CHAT-007, OFFER-CHAT-008, OFFER-CHAT-009 |
| 5 | `POST /api/chat-rooms/{roomId}/read` | USER | OFFER-CHAT-008, OFFER-CHAT-013 |
| 6 | `DELETE /api/chat-rooms/{roomId}` | USER | OFFER-CHAT-011 |
| 7 | `POST /api/chat-rooms/{roomId}/restore` | USER | OFFER-CHAT-011 |
| 8 | `GET /api/chat-images/{imageId}` | USER | OFFER-CHAT-001, OFFER-CHAT-006 |
| 8 | `POST /api/price-offers` | USER(구매자) | OFFER-OFFER-001, OFFER-OFFER-002, OFFER-OFFER-003, OFFER-OFFER-004, OFFER-OFFER-005, OFFER-OFFER-006, OFFER-OFFER-007 |
| 9 | `GET /api/price-offers` | USER | OFFER-OFFER-009, OFFER-OFFER-011 |
| 10 | `POST /api/price-offers/{priceOfferId}/accept` | USER(판매자) | OFFER-OFFER-001, OFFER-OFFER-008, OFFER-OFFER-009, OFFER-OFFER-011, OFFER-RESV-001, OFFER-RESV-002, OFFER-RESV-005, OFFER-RESV-006 |
| 11 | `POST /api/price-offers/{priceOfferId}/reject` | USER(판매자) | OFFER-OFFER-006, OFFER-OFFER-008, OFFER-OFFER-009, OFFER-OFFER-011 |
| 12 | `POST /api/price-offers/{priceOfferId}/withdraw` | USER(구매자) | OFFER-OFFER-006, OFFER-OFFER-007, OFFER-OFFER-010, OFFER-OFFER-011 |
| — | `POST /api/price-offers/{priceOfferId}/purchase` | USER(예약 구매자) | **자동구매 API §4가 정본.** 이 문서는 정의하지 않고 OFFER-RESV-006의 결제 권한 소비 지점으로만 참조한다 |
| — | `GET /api/listings/{listingId}`의 `offerAvailable`·`minOfferedPrice`·`remainingOfferCount` | 누구나 | **`listing-api.md`가 정본.** 이 문서는 OFFER-OFFER-003·005·006의 노출 지점으로만 참조한다 |

### 6.2 내부 트리거 (엔드포인트 없음)

아래 동작에는 HTTP 경로가 없다.

| 내부 트리거 | 실행 시점 | 하는 일 | 요구사항 |
|---|---|---|---|
| **10분 예약 만료 스케줄러** | 고정 지연 스케줄러가 `ix_listing_reservation (status, reserved_until)`로 `status = 'RESERVED' AND reserved_until <= now`인 매물을 스캔 | 매물별 트랜잭션에서 `SELECT ... FOR UPDATE`로 매물 행을 잠근 뒤 ① 그 매물의 `ACCEPTED` 제안을 `EXPIRED`로, ② `reserved_buyer_id`·`reserved_until`을 NULL로, ③ `LIST-STATE-007`의 판매자 제재 확인을 지나 `listing.status`를 `AVAILABLE`로(제재 중이면 `SUSPENDED_BY_POLICY`로) 쓰고, ④ `AVAILABLE`로 복귀한 경우에만 기존 공개가격 기준으로 에이전트 매칭을 재실행한다(`SUSPENDED_BY_POLICY`면 재실행하지 않는다). 만료된 제안은 구매자의 3회 한도에 포함된 채로 남는다. 커밋 이후 구매자·판매자에게 `PRICE_OFFER_EVENT`(`EXPIRED`)를 발행한다. **스캔 대상은 `RESERVED`뿐이므로 `PAYMENT_PENDING`으로 넘어간 건은 잡히지 않는다** | OFFER-RESV-003, OFFER-RESV-004, OFFER-RESV-005 |
| **UNKNOWN 제안가 결제의 대사 결말** | 관리자 대사(`POST /api/admin/payments/{paymentId}/reconcile`, 자동구매 API §5가 정본)의 결과 트랜잭션 | 제안가 결제의 승인 응답이 불명확해 `payment UNKNOWN`·`listing PAYMENT_PENDING`이 된 건은 10분 시계가 더 이상 적용되지 않는다. 대사가 **`SUCCEEDED`로 확정하면 `price_offer.status = 'PAID'`**이며 `reserved_until`이 이미 지났어도 만료시키지 않는다. **`FAILED`로 확정하면 `price_offer.status = 'EXPIRED'`**이고 매물은 `AP-PAY-004`에 따라 `AVAILABLE`로 복귀하며 그 복귀가 `AP-MATCH-001`의 트리거이므로 매칭이 1회 재실행된다. 제안 쪽 정리는 10분 예약 만료와 같은 틱이 하며, 그 전에 다른 제안을 수락하면 수락 트랜잭션이 먼저 끝낸다. 이 만료도 3회 한도에 포함된 채로 남는다 | OFFER-RESV-007, OFFER-RESV-003 |
| **주문 생성 트랜잭션의 채팅방 생성** | `POST /api/listings/{listingId}/purchase`, `POST /api/price-offers/{priceOfferId}/purchase`, 에이전트 체결, 더치 체결의 주문 생성 트랜잭션 | 그 `매물 + 구매자` 조합의 `chat_room`을 새로 만들고 `order_id`를 처음부터 채운다. 이 트랜잭션 이전에는 그 조합의 방이 존재하지 않는다. 같은 트랜잭션이므로 주문이 롤백되면 방도 롤백된다. `(listing_id, buyer_id)` 유니크 제약을 지난다 | OFFER-CHAT-001 |
| **잔여 제안 정리** | 매물이 수락이 아닌 경로로 `AVAILABLE`을 벗어나는 트랜잭션(주문 생성, 판매자의 매물 삭제·비활성화 `LIST-STATE-003`) | 그 매물에 남아있는 `PENDING` 제안을 같은 트랜잭션에서 전부 `REJECTED`로 바꾼다 — 수락(`OFFER-OFFER-009`)이 아닌 경로로 팔리거나 매물이 사라져도 제안이 방치되지 않게 한다 | OFFER-OFFER-013 |
| **조건 잃은 제안 정리** | 판매자의 매물 수정 트랜잭션(`PATCH /api/listings/{listingId}`, 매칭 재실행 전) | 수정된 매물로 `OFFER-OFFER-003`·`OFFER-OFFER-004`를 더는 만족하지 않는 `PENDING` 제안만 같은 트랜잭션에서 `REJECTED`로 바꾸고 구매자에게 거절 알림을 저장한다. 아직 만족하는 제안은 그대로 둔다. 커밋 뒤 `PRICE_OFFER_EVENT`를 발행한다 | OFFER-OFFER-015, OFFER-OFFER-014 |
| **채팅 보관 스케줄러** | 고정 지연 스케줄러(`getit.scheduling.chat-retention-interval`, 기본 1시간) | `buyer_hidden_at`·`seller_hidden_at`이 모두 30일보다 오래됐고, 주문이 `CONFIRMED`면 `performance_session.starts_at + 24h`가 지났으며(`ESCROW-STATE-006`), 그 주문의 `dispute` 행이 없고, `admin_dispute_chat_audit`에 그 방의 행이 없는 방을 한 번에 최대 500개 골라, 한 트랜잭션에서 `chat_message_image` → `chat_message` → `chat_room` 순서로 지운다. 커밋 뒤 첨부 이미지 파일도 지운다. 한쪽만 삭제한 방, 새 메시지로 삭제가 풀린 방은 대상이 아니다 | OFFER-CHAT-011, ESCROW-STATE-006 |
| **커밋 이후 WebSocket 발행** | 메시지·제안 관련 모든 결과 트랜잭션의 `afterCommit` | §5의 `MESSAGE_CREATED`·`PRICE_OFFER_EVENT`를 발행한다. 발행 실패는 롤백·상태 변경을 유발하지 않으며 재전송 큐를 두지 않는다 | OFFER-CHAT-009, OFFER-CHAT-010 |

### 6.3 요구사항 → 구현 지점 (30개)

| 요구사항 | 구현 지점 |
|---|---|
| OFFER-CHAT-001 | 내부 트리거 3(주문 생성 트랜잭션의 채팅방 생성), `(listing_id, buyer_id)` 유니크 제약, 엔드포인트 1·2의 `orderId`(항상 non-null) |
| OFFER-CHAT-004 | 엔드포인트 4의 `type` 검증(422) |
| OFFER-CHAT-005 | 엔드포인트 4의 장수·크기·MIME 검증(422, all-or-nothing) |
| OFFER-CHAT-006 | §1.6 저장 경로 규칙, `chat_message_image`의 `file_path`·`original_name`·`mime_type`·`size` |
| OFFER-CHAT-007 | §1.5 존재하지 않는 엔드포인트(404 `FEATURE_NOT_FOUND`) |
| OFFER-CHAT-008 | 엔드포인트 1·2의 `unreadCount`, 엔드포인트 5, 두 `last_read_message_id` 컬럼 |
| OFFER-CHAT-009 | 엔드포인트 4의 부수효과 3, §5.2 커밋 순서 불변식, 내부 트리거 5 |
| OFFER-CHAT-010 | 엔드포인트 3의 `afterMessageId`, §5.3 재연결 복구 |
| OFFER-CHAT-011 | 엔드포인트 6·7, `chat_room`의 `buyer_hidden_at`·`seller_hidden_at`, 엔드포인트 1의 일반·숨김 목록 조건과 `canHide`, 메시지 생성 시 자동 복원, 내부 트리거 채팅 보관 스케줄러 |
| OFFER-CHAT-013 | 엔드포인트 5의 부수효과(그 방 `CHAT_MESSAGE_RECEIVED` 알림의 `read_at`) |
| OFFER-OFFER-001 | 엔드포인트 7·9의 부수효과(공개가 불변, 매칭 미실행) |
| OFFER-OFFER-002 | 엔드포인트 7의 400(스키마에 없는 필드), §1.4의 `minOfferedPrice` 파생값. 등록 스키마 자체는 LIST가 정본 |
| OFFER-OFFER-003 | `listing-api.md`의 `offerAvailable`(자기 매물·`DUTCH`·`negotiable=false`·`AVAILABLE` 아님이면 false), 엔드포인트 7의 409 `OFFER_NOT_ALLOWED` |
| OFFER-OFFER-004 | §4.2 세 조건과 `fieldErrors` 코드 |
| OFFER-OFFER-005 | §4.2 최소 단가 식, `listing-api.md`의 `minOfferedPrice` |
| OFFER-OFFER-006 | 엔드포인트 7의 409 `OFFER_LIMIT_EXCEEDED`, `listing-api.md`의 `remainingOfferCount` |
| OFFER-OFFER-007 | 엔드포인트 7의 409 `OFFER_ALREADY_PENDING`(매물 단위), 엔드포인트 11 이후 재제안 허용 |
| OFFER-OFFER-008 | §1.5(역제안 404), 엔드포인트 9·10만 판매자 동작 |
| OFFER-OFFER-009 | 엔드포인트 8(비교 목록), 엔드포인트 9의 부수효과 4와 두 번째 수락 409 |
| OFFER-OFFER-010 | 엔드포인트 11의 `PENDING` 한정과 409 `PRICE_OFFER_NOT_TRANSITIONABLE` |
| OFFER-OFFER-011 | §4.1 전이표, 엔드포인트 9·10·11의 409 |
| OFFER-OFFER-013 | 내부 트리거 4(잔여 제안 정리) |
| OFFER-OFFER-015 | 내부 트리거 조건 잃은 제안 정리, 엔드포인트 9의 409 `OFFER_NOT_ALLOWED` |
| OFFER-RESV-001 | 엔드포인트 9의 부수효과 2·3 |
| OFFER-RESV-002 | 엔드포인트 9의 부수효과 5, `RESERVED`가 매칭 후보에서 제외됨(AP-MATCH-004 정본) |
| OFFER-RESV-003 | 내부 트리거 1 |
| OFFER-RESV-004 | 내부 트리거 1의 ④ |
| OFFER-RESV-005 | 엔드포인트 9의 매물 행 `FOR UPDATE`, 내부 트리거 1, 제안가 결제(자동구매 API §4) |
| OFFER-RESV-006 | 엔드포인트 9의 결제 권한 절, `POST /api/price-offers/{priceOfferId}/purchase`(자동구매 API §4 정본) |
| OFFER-RESV-007 | 내부 트리거 2 |
