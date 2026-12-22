# 채팅·가격제안 기능 요구사항 정의서

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` (§13 전체, §2.2 매칭 재실행, §10 `chat_room`·`chat_message`·`chat_message_image`·`price_offer`)
> 인접 정본: `docs/requirements/automatic-purchase-requirements.md` (AP-*)
> 작성일: 2026-08-27 · 접두사: `OFFER`

## 1. 목적과 범위

매물 구매 전 협상 채널인 가격제안(`price_offer`, 일반매물 `listing.type = NORMAL`의 공개가격을 건드리지 않는다)과, 결제 이후 실거래에 쓰는 매물의 1:1 채팅을 정의한다. 가격제안이 판매자에게 수락되면 해당 구매자에게만 10분간 매물을 예약해 제안가 결제 권한을 주는 지점까지가 이 문서의 범위다.

**채팅방은 결제(주문 생성) 시점에만 만들어지며 역할은 주문 채팅 하나뿐이다.** 구매 전 협상은 방 없이 가격제안만으로 이뤄진다(`OFFER-OFFER-003`) — 판매자와 자유롭게 대화하는 문의 채널은 결제 전에 존재하지 않는다. 결제가 끝나면 그 순간 방이 처음 만들어지고(`OFFER-CHAT-001`), 주소 교환·PIN 전달·분쟁 증빙 등 실거래에 필요한 대화는 그 방에서 이뤄진다. 방이 주문마다 반드시 있어야 하는 이유도 이것이다.

가격제안은 일반매물로 한정된다. 원본 §13.3이 가격제안 가능 여부(`negotiable`)를 일반매물 등록 항목으로 한정했기 때문이다. 더치 매물(`listing.type = DUTCH`)은 협상 없이 즉시구매·자동구매 매칭으로만 거래되며, 그 매물에도 결제 후 주문 채팅은 똑같이 열린다.

### 1.1 범위 밖 (원본 문서가 만들지 않기로 한 것 + 다른 문서가 정본인 것)

- 제안가 카드 결제의 승인·대사 절차 자체는 `escrow-order-requirements.md`와 AP-PAY-010이 정본이며, 여기서는 결제 권한 부여와 10분 예약까지만 정의한다.
- 에이전트 매칭 알고리즘(트리거·우선순위·상세조건·동시성)은 AP-MATCH-001~009가 정본이며, 여기서는 예약이 매칭을 막는다는 사실과 예약 해제 후 매칭이 재실행된다는 사실만 정의한다.
- 매물 등록 시 `negotiable` 플래그를 포함한 등록 항목 정의는 `listing-requirements.md`(LIST)가 정본이며, 여기서는 그 값이 가격제안 가능 여부를 결정한다는 것만 정의한다.
- 채팅의 파일·음성 메시지, 반응, 답장, 메시지 수정·삭제, 입력 중 표시는 만들지 않는다.
- 메시지별 읽음 표시는 만들지 않는다. 방 단위 안 읽은 수만 계산한다.
- 판매자의 역제안(counter-offer)과 최저 제안가 입력은 만들지 않는다.
- 더치옥션 매물(`listing.type = DUTCH`)에는 가격제안을 만들지 않는다. 결제 후 주문 채팅은 더치 매물에도 정상적으로 열린다.
- 주문의 생성 조건과 결제 승인 절차는 `ESCROW`와 `AP-PAY-*`가 정본이며, 이 문서는 그 주문 생성 트랜잭션이 채팅방을 만든다는 사실(`OFFER-CHAT-001`)만 정의한다.
- `AVAILABLE` 복귀 시 판매자 제재 상태를 확인하는 가드는 `LIST-STATE-007`이 정본이며, 이 문서는 예약 만료 경로가 그 확인을 지난다는 것만 지목한다.
- HTTP 오류코드 관례(스키마에 없는 필드 400, 잘못된 값 422, 타인 리소스 403, 없는 기능 404)는 `escrow-order-requirements.md` §1.2가 정본이다.

## 2. 액터

- 구매자
- 판매자
- API
- 채팅 서비스(REST 전송·조회)
- WebSocket 알림 채널
- 로컬 파일 저장소(앱 서버 디스크)
- 가격제안 서비스
- 예약 만료 스케줄러
- 관리자(결제 대사, AP-REC-001 정본)
- 매칭 서비스(AP-MATCH-* 정본)

## 3. 요구사항 매니페스트

아래 표가 규범(normative) 원본이다. 각 ID는 §4–§6에 원자적 한국어 요구사항으로, §7에 `AC-<ID>` 한 행으로 정확히 한 번씩 대응한다.

| ID | Normative rule |
|---|---|
| OFFER-CHAT-001 | Order creation creates exactly one chat room per listing and buyer pair, for DUTCH listings as well as NORMAL ones; no chat room exists before an order is created. |
| OFFER-CHAT-004 | User-sent message types are TEXT and IMAGE only. |
| OFFER-CHAT-005 | An image message carries at most 5 images of at most 5MB each in JPEG or PNG only. |
| OFFER-CHAT-006 | Image bytes are stored on the app server local disk and the DB keeps path, original name, MIME type, and size. |
| OFFER-CHAT-007 | File, voice, reaction, reply, edit, delete, and typing indicator do not exist. |
| OFFER-CHAT-008 | Unread count is derived per room from each participant's last_read_message_id without per-message read receipts. |
| OFFER-CHAT-009 | Sending and listing messages use REST while new-message notification uses WebSocket after the MySQL commit. |
| OFFER-CHAT-010 | A dropped WebSocket connection never invalidates a message and reconnection recovers gaps by REST from the last read message. |
| OFFER-CHAT-011 | A participant deletes a closed order's room from their own view only while its rows are kept; a later message brings it back for both participants, and once both participants have deleted it more than 30 days ago, a confirmed order's dispute window has closed, the order has never been disputed and no administrator has reviewed the room in a dispute, the room, its messages and their image rows and files are purged. |
| OFFER-CHAT-012 | A new message notifies the counterpart only when they are not currently subscribed to that room; the judgement is per room, not per user. |
| OFFER-CHAT-013 | Marking a room read also marks as read that participant's unread chat notifications for the room created before its first still-unread message, or all of them when none remains. |
| OFFER-OFFER-001 | A price offer never changes listing.price and its acceptance never runs agent matching. |
| OFFER-OFFER-002 | The seller chooses only negotiable or not at listing registration, with no minimum offer price input. |
| OFFER-OFFER-003 | A non-negotiable listing, a DUTCH listing, a listing that is no longer AVAILABLE, or the listing's own seller exposes no price offer action. |
| OFFER-OFFER-004 | An offer is a per-ticket unit price satisfying all three conditions: at least 10% of face value, below the current public unit price, and a multiple of 1,000 KRW. |
| OFFER-OFFER-005 | The minimum offer unit price is ceil(face_value x 10% / 1,000) x 1,000. |
| OFFER-OFFER-006 | A buyer may create at most 3 offers per listing, counting REJECTED, WITHDRAWN, and EXPIRED ones. |
| OFFER-OFFER-007 | A buyer may hold at most one PENDING offer per listing at a time. |
| OFFER-OFFER-008 | The seller has no counter-offer action. |
| OFFER-OFFER-009 | The seller may compare several PENDING offers but accept only one, and acceptance rejects the remaining PENDING offers. |
| OFFER-OFFER-010 | The buyer may withdraw a PENDING offer and may not withdraw after ACCEPTED. |
| OFFER-OFFER-011 | Offer status transitions are limited to PENDING to ACCEPTED, REJECTED, or WITHDRAWN, and ACCEPTED to PAID or EXPIRED. |
| OFFER-OFFER-013 | Any transition that takes a listing out of AVAILABLE through a path other than offer acceptance also rejects that listing's remaining PENDING offers in the same transaction. |
| OFFER-OFFER-014 | Offer creation notifies the seller, and acceptance and rejection notify the buyer, by in-app notification and web push but never SMS. |
| OFFER-OFFER-015 | A seller edit of an AVAILABLE listing also rejects, in the same transaction, each PENDING offer that no longer satisfies OFFER-OFFER-003 and OFFER-OFFER-004 under the edited listing, keeps the ones that still do, and acceptance re-checks the same conditions. |
| OFFER-RESV-001 | Acceptance immediately reserves the listing for that buyer for 10 minutes with RESERVED, reserved_buyer_id, and reserved_until. |
| OFFER-RESV-002 | During the reservation other manual purchases and agent matching are blocked while the public price stays unchanged. |
| OFFER-RESV-003 | Absence of payment within 10 minutes turns the offer EXPIRED and the listing back to AVAILABLE. |
| OFFER-RESV-004 | Immediately after the listing returns to AVAILABLE, agent matching runs again on the existing public price. |
| OFFER-RESV-005 | Offer acceptance, reservation, offer-price payment, and reservation expiry all take SELECT FOR UPDATE on the listing row. |
| OFFER-RESV-006 | Only the reserved buyer may pay, and a successful payment turns the offer PAID. |
| OFFER-RESV-007 | An UNKNOWN offer payment suspends the 10-minute clock, and reconciliation resolves the offer to PAID on success or to EXPIRED with the listing back to AVAILABLE on failure. |

## 4. 채팅 요구사항

채팅은 결제 이후의 주문 채팅이며, 결제·정산 상태를 바꾸는 어떤 권한도 갖지 않는다. 거래 상태의 원본은 언제나 `listing`·`price_offer`·`order`이고 채팅은 그 위의 대화 기록이다. 결제 전 협상은 채팅 없이 가격제안만으로 이뤄진다(§5).

- **OFFER-CHAT-001** 채팅방은 주문이 생성되는 트랜잭션에서만 만들어지며, `매물 + 구매자`당 방을 정확히 하나만 만든다. 매물유형이 `DUTCH`여도 방은 열린다.
  - 주문 생성 전에는 그 매물·구매자 조합의 방이 아예 존재하지 않는다. 판매자와 자유롭게 대화하는 문의 채널은 결제 전에 없다 — 결제 전에 판매자에게 궁금한 점을 확인할 방법은 없고, 협상은 §5의 가격제안 하나뿐이다.
  - 참여자는 그 주문의 구매자와 매물의 판매자이며, 메시지 종류·이미지 제한·안 읽은 수·알림 규칙은 아래 `OFFER-CHAT-004`~`OFFER-CHAT-010`을 그대로 따른다. 주문 채팅 전용 방 종류를 새로 만들지 않는다.
  - 이로써 구매 경로와 무관하게 모든 주문에 주문 채팅이 정확히 하나 존재한다 — 자동구매(에이전트 체결), 더치 매물 체결, 즉시구매, 가격제안 수락 후 결제 넷 다 이 트랜잭션에서 방을 만든다.
  - 방이 반드시 있어야 하는 이유는 셋이다. 거래방식 `SHIPPING`의 주소 교환과 `PIN`의 PIN 전달이 채팅 말고는 경로가 없고, `ESCROW-DISPUTE-004`가 관리자 판정 근거로 지목한 "거래 채팅"이 실재해야 한다.
  - 방 생성은 주문 생성과 같은 트랜잭션에서 일어난다. 주문이 롤백되면 방도 함께 롤백되므로 주문 없는 방이 남지 않는다.
  - 방은 `listing_id`와 `buyer_id`의 조합에 유일 제약을 두고, `chat_room.order_id`는 생성 시점부터 항상 채워진다(NULL로 존재하는 순간이 없다).
- **OFFER-CHAT-004** 사용자가 보낼 수 있는 메시지 종류는 `TEXT`와 `IMAGE` 둘뿐이다.
  - 그 밖의 `chat_message.type` 값은 만들지 않으며, 알 수 없는 종류의 전송 요청은 값 검증 실패로 거부한다.
- **OFFER-CHAT-005** 이미지 메시지는 장수 최대 5장, 장당 최대 5MB이며 JPEG와 PNG만 허용한다.
  - WebP를 포함한 그 밖의 형식은 값 검증 실패로 거부한다. 형식 판정은 확장자가 아니라 실제 MIME 타입으로 한다.
  - 한 장이라도 제한을 어기면 메시지 전체를 거부하고 `chat_message`를 만들지 않는다.
- **OFFER-CHAT-006** 이미지 원본은 앱 서버 로컬 디스크에 저장하고 DB `chat_message_image`에는 파일 경로·원본명·MIME 타입·크기만 남긴다.
  - 외부 객체 스토리지와 이미지 변환·썸네일 생성은 도입하지 않는다.
- **OFFER-CHAT-007** 파일·음성 메시지, 반응, 답장, 메시지 수정·삭제, 입력 중 표시는 제공하지 않는다.
  - 해당 엔드포인트는 존재하지 않으므로 호출은 없는 기능으로 응답한다.
- **OFFER-CHAT-008** 안 읽은 수는 참여자별 `last_read_message_id` 기준으로 방 단위로만 계산한다.
  - `chat_room`은 `seller_last_read_id`와 `buyer_last_read_id` 두 컬럼을 갖고, 안 읽은 수는 그 값보다 큰 `chat_message.id` 개수다.
  - 메시지별 읽음 표시와 읽은 사람 목록은 만들지 않는다.
- **OFFER-CHAT-009** 메시지 전송과 이전 메시지 조회는 REST로 처리하고, 새 메시지 알림은 MySQL 커밋 이후에 WebSocket으로 보낸다.
  - WebSocket은 알림 전용 채널이며 메시지 생성 경로가 아니다. 커밋되지 않은 메시지는 어떤 경우에도 알리지 않는다.
  - 알림 전송 실패는 롤백을 유발하지 않는다. 이미 커밋된 메시지는 유효하다.
- **OFFER-CHAT-010** 연결이 끊겨도 메시지는 유효하며, 재연결한 클라이언트는 REST로 마지막으로 읽은 메시지 이후를 조회해 누락분을 복구한다.
  - 서버는 WebSocket 미수신 메시지를 위한 별도 재전송 큐를 두지 않는다. 복구의 정본은 REST 조회다.
  - 조회는 커서 기반 페이지네이션을 따른다.

- **OFFER-CHAT-011** 참여자는 거래가 끝난 주문의 방을 **삭제**할 수 있다. 삭제는 자기 목록에서만 빠지는 것이고 방·메시지 행은 그대로 남는다. 양쪽 참여자가 모두 삭제한 지 30일이 지나고 아래의 증빙 보존 조건을 모두 만족하면, 방과 메시지·첨부 이미지(행과 디스크 파일)를 파기한다(2026-09-23 개정, 2026-09-24 보존 조건 추가).
  - **사용자에게는 삭제이고, 서버에는 30일 보관이다.** '숨기기'라는 말은 무엇을 위한 동작인지 전해지지 않았고(2026-09-23 사용자 피드백), 사용자가 기대하는 것은 목록 정리다. 메시지는 거래·분쟁 증빙이므로(`ESCROW-DISPUTE-004`) 누르는 즉시 지우지 않고 보관 기간을 둔다. 삭제 확인 창은 30일 보관을 알린다.
  - **파기는 양쪽이 모두 삭제했을 때만 한다.** 한쪽이 아직 목록에 두고 있는 방은 그 사람의 정상적인 대화 기록이다. 30일은 두 번째 삭제 시각부터 센다.
  - **분쟁을 걸 수 있는 동안은 파기하지 않는다.** 주문이 `CONFIRMED`면 분쟁 접수 기간(`ESCROW-STATE-006`)이 끝나야 한다. 확정은 공연 훨씬 전에도 할 수 있으므로, 이 조건이 없으면 일찍 확정하고 채팅을 지운 거래는 현장 입장이 거절돼 분쟁을 걸 때 이미 증빙이 없다. 취소·환불된 주문은 분쟁 대상이 아니라 이 조건을 보지 않는다.
  - **분쟁이 한 번이라도 있었던 주문의 방은 파기하지 않는다.** 판정이 끝났어도 그 판정의 근거다.
  - **관리자가 분쟁에서 그 방의 채팅을 열람한 기록(`admin_dispute_chat_audit`)이 있으면 파기하지 않는다.** 판정의 근거가 된 원본이다.
  - 디스크의 첨부 이미지 파일도 지운다. 행만 지우면 파일이 영원히 남는다. 파일은 행 삭제가 확정된 뒤에 지운다.
  - 파기되면 그 방은 없는 리소스다. 주문 상세에서 방으로 들어가는 경로도 404가 된다.
  - OFFER-CHAT-007의 메시지 삭제 부재와 충돌하지 않는다 — 메시지 단위로는 여전히 아무것도 지울 수 없다.
  - 구매자와 판매자의 숨김은 서로 독립이다. 한쪽이 감춰도 상대 목록·안 읽은 수·메시지는 변하지 않는다.
  - **감출 수 있는 방은 주문이 `CONFIRMED`·`CANCELLED`·`REFUNDED`인 것뿐이다.** 진행 중(`PAID`·`TICKET_SENT`·`REFUND_PENDING`·`DISPUTED`)이면 상태 충돌로 거절한다 — 주소 교환·PIN 전달이 그 방에서 이뤄지므로(OFFER-CHAT-001) 진행 중인 거래의 연락 경로를 없앨 수 없다.
  - 서버는 자기 삭제를 되돌리는 복원을 제공하지만, 화면에는 복원 경로를 두지 않는다 — 사용자에게는 삭제이기 때문이다. 복원은 상대방의 삭제 상태에 영향을 주지 않는다.
  - **새 메시지가 생성되면 양쪽의 삭제를 모두 해제한다.** 이미 지운 방에서 새 소통이 시작된 사실을 놓치지 않도록 목록과 안 읽은 수에 다시 노출한다. 30일 보관도 그때부터 다시 센다.
  - 목록에서만 빠질 뿐 방 상세와 메시지 조회는 그대로 된다. 주문 상세에서 그 방으로 직접 들어오는 경로가 살아 있어야 하기 때문이다.
  - 같은 방을 다시 삭제해도 결과가 같고 처음 삭제한 시각이 유지된다.
  - **방 목록이 그 방을 감출 수 있는지를 함께 알려준다.** 숨김 요청의 거절 판정과 같은 식을 쓰며, 클라이언트가 주문을 따로 조회하지 않고도 삭제 동작을 띄울지 정할 수 있어야 한다. 두 판정이 갈리면 화면에 보이는 버튼이 눌리는 순간 거절되므로 서버는 한 곳에서만 판정한다.

- **OFFER-CHAT-012** 새 메시지 알림은 상대가 그 방을 보고 있지 않을 때만 보낸다.
  - 보고 있는 사람에게는 WebSocket이 이미 즉시 전달했다(OFFER-CHAT-009). 거기에 알림을 더하면 화면에 떠 있는 메시지를 폰이 한 번 더 알리고, 읽고 있는 메시지가 알림함에 안 읽음으로 쌓인다.
  - **판정은 방 단위다.** 그 방을 구독 중이면 보내지 않고, 앱을 닫았든 다른 방을 보고 있든 홈 화면에 있든 보낸다. 회원 단위로 판정하면 앱을 켜 두고 다른 방을 보는 동안 온 메시지를 알 수 없다.
  - 보고 있는지는 STOMP 구독·해지·연결끊김으로 정한다. 한 회원이 여러 기기로 같은 방을 열어 두면 마지막 하나가 나갈 때까지 보고 있는 것으로 본다.
  - **말없이 끊긴 연결은 30초 안에 알아챈다.** 휴대폰 네트워크는 끊겼다는 신호 없이 사라지는 일이 많다. 서버와 화면이 10초마다 확인 신호를 주고받고, 서버가 30초 동안 아무것도 받지 못하면 연결을 닫아 보고 있지 않은 것으로 본다. 그 30초 안에 온 메시지는 알림 없이 남으며, 다시 들어오면 `OFFER-CHAT-010`의 조회로 보인다.
  - **화면을 가리면 보고 있지 않은 것이다.** 다른 앱이나 다른 탭으로 옮기거나 화면을 끄면 화면이 그 방의 구독을 풀고, 다시 보이면 구독한 뒤 그사이 메시지를 조회해 채운다.
  - 알림함 원본과 발송 대기줄은 함께 움직인다. 보낼 때 둘 다 만들고, 건너뛸 때 둘 다 만들지 않는다.
  - **서버가 한 대라는 전제 위에 있다.** 두 대로 늘리면 판정이 갈려 다른 서버에 붙은 사람을 보고 있지 않다고 보고 알림이 중복된다. 틀리는 방향이 안전한 쪽이며 알림이 사라지지는 않는다.

- **OFFER-CHAT-013** 방을 읽음 처리하면 그 참여자가 받은 그 방의 안 읽은 채팅 알림도 읽음으로 바뀐다(2026-09-25 신설).
  - 방에서 이미 읽은 대화의 알림이 알림함과 헤더 종에 안 읽음으로 남으면, 회원은 읽은 것을 알림함에서 한 번 더 지워야 한다.
  - **읽은 데까지만이다.** 알림은 메시지 id를 들고 있지 않으므로, 읽음 처리 뒤에도 안 읽은 메시지가 남아 있으면 그 첫 메시지보다 먼저 생긴 알림만 읽음으로 한다. 남은 메시지가 없으면 그 방의 채팅 알림 전부다. 재연결로 늦게 도착한 낮은 `lastReadMessageId`가 아직 못 본 메시지의 알림을 지우지 않게 한다.
  - 방 읽음과 같은 트랜잭션에서 바뀐다. 이미 읽은 알림의 처음 읽은 시각과 숨긴 알림은 건드리지 않으며(`ACC-NOTIF-001`), 다른 방의 채팅 알림과 거래 알림은 대상이 아니다.
  - 방·메시지 조회는 여전히 읽음이 아니다. 읽음은 방 읽음 처리라는 명시적 호출로만 일어난다.

## 5. 가격제안 요구사항

### 5.1 가격제안이 별도 기능인 이유

일반매물의 공개 `listing.price`를 특정 구매자와 합의한 가격으로 내리면 매물 수정 시점에 에이전트 매칭이 실행된다(AP-MATCH-001의 매물 등록·수정 트리거). 그러면 협상 상대인 구매자가 결제하기 전에 먼저 등록된 에이전트가 내려간 가격으로 체결해 버릴 수 있다. 즉 공개가 인하는 협상 상대에게 가격을 주는 행위가 아니라 대기 중인 모든 에이전트에게 가격을 푸는 행위다.

그래서 가격제안은 공개가격을 바꾸지 않는 별도 레코드 `price_offer`로 만든다. 판매자가 수락해도 에이전트 매칭을 실행하지 않고, 해당 구매자 한 명에게만 제안가로 결제할 권한을 준다.

- **OFFER-OFFER-001** `price_offer`는 `listing.price`를 바꾸지 않으며 제안 수락은 에이전트 매칭을 실행하지 않는다.
  - 제안 생성·수락·거절·철회·만료 중 어느 것도 공개가격을 갱신하지 않는다.
  - 수락은 §6의 예약만 만들고, 매칭 트리거를 발생시키지 않는다.
- **OFFER-OFFER-002** 판매자는 일반매물 등록 시 가격제안 가능·불가만 선택하며 최저 제안가를 입력하지 않는다.
  - 최저선은 OFFER-OFFER-005의 계산식으로 서버가 결정한다. 판매자별 최저 제안가 컬럼은 만들지 않으며, 그 필드는 등록 엔드포인트 스키마에도 없으므로 값을 실은 요청은 400 형식 오류다(오류코드 관례는 `escrow-order-requirements.md` §1.2가 정본).
  - `listing.negotiable` 항목 자체의 등록 규칙은 LIST가 정본이다.
- **OFFER-OFFER-003** 가격제안 불가 매물·상황에서는 가격제안 동작 자체를 노출하지 않는다.
  - 매물 상세 조회 응답의 `offerAvailable`이 이 조건을 그대로 계산한 값이다. 클라이언트는 `offerAvailable = false`면 가격제안 버튼을 그리지 않고, 서버는 그래도 들어온 제안 생성 요청을 상태 충돌로 거부한다.
  - `negotiable = false`인 일반매물과 `DUTCH` 매물이 여기 해당한다. 더치 매물은 `negotiable` 항목 자체를 갖지 않으므로 항상 가격제안 불가다.
  - `listing.status`가 `AVAILABLE`이 아닌 매물도 여기 해당한다 — 이미 팔렸거나(`SOLD`) 예약·결제 진행 중(`RESERVED`·`PAYMENT_PENDING`)이거나 제재로 정지된(`SUSPENDED_BY_POLICY`) 매물은 `negotiable = true`인 일반매물이어도 가격제안을 노출하지 않는다. 이 조건을 빼면 이미 결제까지 끝난 매물이 계속 "제안 가능"으로 보여 실제 동작(제안 생성 시도는 `LISTING_NOT_AVAILABLE` 409)과 어긋난다.
  - **매물의 판매자 본인도 여기 해당한다** — 자기 매물에는 제안할 수 없다. 이 조건은 로그인하지 않았거나 구매자로 조회하는 사람에게는 적용되지 않으며, 매물 등록자 본인으로 인증된 경우에만 걸린다.
- **OFFER-OFFER-004** 제안 금액은 장당 단가이며 정가의 10% 이상, 현재 공개 단가 미만, 1,000원 단위의 세 조건을 모두 만족해야 한다.
  - 세 조건 중 하나라도 어긋나면 값 검증 실패로 거부하고 `price_offer`를 만들지 않으며 시도 횟수에도 포함하지 않는다.
  - 현재 공개 단가와 같은 금액은 협상이 아니므로 거부한다.
- **OFFER-OFFER-005** 최소 제안 단가는 `ceil(face_value × 10% / 1,000) × 1,000`이다.
  - 정가가 132,000원이면 10%인 13,200원을 1,000원 단위로 올림해 최소 제안 단가는 14,000원이다.
  - 올림은 1,000원 단위 조건과 10% 하한을 동시에 만족시키기 위한 것이며 내림하지 않는다.
- **OFFER-OFFER-006** 한 구매자는 한 매물에 최대 3회까지 제안할 수 있고 거절·철회·수락 후 예약 만료도 이 3회에 포함한다.
  - 횟수는 해당 `listing_id`와 `buyer_id`의 `price_offer` 행 수로 센다. 4번째 생성 요청은 상태 충돌로 거부한다.
  - 무한 재제안으로 판매자를 압박하는 것을 막기 위한 상한이며, 실패로 끝난 제안도 소모된다.
- **OFFER-OFFER-007** 한 구매자가 **같은 매물에** 동시에 가질 수 있는 `PENDING` 제안은 하나뿐이며, 서로 다른 매물에 대한 `PENDING` 제안은 개수를 제한하지 않는다.
  - 이미 `PENDING`이 있으면 새 제안 생성을 상태 충돌로 거부한다. 금액을 바꾸려면 먼저 철회한다.
- **OFFER-OFFER-008** 판매자 역제안은 제공하지 않는다.
  - 판매자가 취할 수 있는 동작은 수락과 거절뿐이다. 역제안 엔드포인트는 존재하지 않는다.
- **OFFER-OFFER-009** 판매자는 여러 구매자의 `PENDING` 제안을 비교할 수 있지만 하나만 수락하며, 수락과 같은 트랜잭션에서 나머지 `PENDING` 제안을 모두 `REJECTED`로 바꾼다.
  - 같은 매물의 두 번째 수락 요청은 상태 충돌로 거부한다.
  - `REJECTED`로 바뀐 제안은 각 구매자의 3회 한도에 이미 포함되어 있다.
- **OFFER-OFFER-010** 구매자는 `PENDING` 제안을 철회할 수 있고 `ACCEPTED` 이후에는 철회할 수 없다.
  - 철회는 `WITHDRAWN`을 기록하며 예약이 걸린 제안에는 적용되지 않는다. `ACCEPTED` 이후의 철회 요청은 상태 충돌로 거부한다.
- **OFFER-OFFER-011** 제안 상태 전이는 `PENDING → ACCEPTED`, `PENDING → REJECTED`, `PENDING → WITHDRAWN`, `ACCEPTED → PAID`, `ACCEPTED → EXPIRED`뿐이다.
  - 종결 상태는 `PAID`, `REJECTED`, `WITHDRAWN`, `EXPIRED`이며 종결 상태에서 다시 `PENDING`으로 돌아가지 않는다.
- **OFFER-OFFER-013** 매물이 제안 수락이 아닌 다른 경로로 `AVAILABLE`을 벗어나면(수동구매·에이전트 체결·더치 체결로 `SOLD`가 되거나, 판매자가 삭제·비활성화함), 그 매물에 남아있는 `PENDING` 제안을 같은 트랜잭션에서 전부 `REJECTED`로 바꾼다.
  - `OFFER-OFFER-009`는 "수락"이라는 한 가지 경로만 다룬다. 이 규칙은 나머지 경로를 채운다 — 그렇지 않으면 이미 팔린 매물에 낸 제안이 `PENDING`으로 영원히 남아 구매자에게 "검토 중"으로 잘못 보이고, `GET /api/price-offers` 목록에 끝나지 않는 행으로 쌓인다.
  - `listing.status = AVAILABLE`을 요구하는 수락 자체는 이미 이 상태에서 409로 막히므로(`OFFER-RESV-001`) 이중 수락 같은 위험은 없다. 이 규칙은 순전히 **정리**를 위한 것이다.
  - `REJECTED`로 바뀐 제안은 각 구매자의 3회 한도에 이미 포함되어 있다(`OFFER-OFFER-009`와 동일).

- **OFFER-OFFER-015** 판매자가 `AVAILABLE` 매물을 수정하면, 수정된 매물로 `OFFER-OFFER-003`·`OFFER-OFFER-004`를 더는 만족하지 않는 `PENDING` 제안을 같은 트랜잭션에서 `REJECTED`로 바꾼다. 아직 만족하는 제안은 그대로 둔다. 수락도 같은 조건을 다시 확인한다.
  - 해당하는 경우는 공개 단가를 제안가 이하로 내림, 가격제안 허용을 끔, `DUTCH`로 바꿈, 정가를 올려 최소 제안 단가가 제안가를 넘음이다.
  - 남겨 두면 판매자가 공개가 이상의 제안을 수락해 구매자가 공개가보다 비싸게 사거나, 제안을 끈 매물이 제안으로 예약된다. 구매자도 한 매물에 `PENDING` 하나뿐이라(`OFFER-OFFER-007`) 직접 철회하기 전까지 새 제안을 내지 못한다.
  - 모든 제안을 일괄 거절하지 않는 이유는 설명·전달 방법만 고친 수정으로 구매자의 제안과 한도를 잃게 하지 않기 위해서다. 거절된 제안은 `OFFER-OFFER-013`과 같이 각 구매자의 3회 한도에 이미 포함되어 있다.
  - 수락의 재확인은 방어선이다. 정상 경로에서는 수정이 이미 거절했으므로 409 `OFFER_NOT_ALLOWED`가 나지 않는다.

- **OFFER-OFFER-014** 제안의 도착은 판매자에게, 수락과 거절은 구매자에게 알림 한 건을 보낸다.
  - WebSocket은 그 화면을 보고 있는 사람에게만 닿는다(`OFFER-CHAT-009`). 앱을 보고 있지 않으면 제안이 온 것도 수락된 것도 알 수 없고, 제안에는 시한이 걸려 있어 모르는 사이에 죽는다.
  - **수락 알림 본문에는 결제 시한을 적는다.** 수락은 매물을 그 구매자 전용으로 예약하고 시한 안에 결제하지 않으면 제안이 만료되며 매물이 풀린다(`OFFER-RESV-001`·`OFFER-RESV-003`). 시한을 모르면 알림을 받고도 놓친다.
  - **거절 알림은 네 경로를 모두 포함한다.** 판매자의 직접 거절, 다른 제안이 수락되며 함께 거절된 경우(`OFFER-OFFER-009`), 매물이 `AVAILABLE`을 벗어나며 정리된 경우(`OFFER-OFFER-013`), 매물 수정으로 조건을 잃은 경우(`OFFER-OFFER-015`)다. 빼면 구매자의 제안이 조용히 죽는 경우가 남는다.
  - 웹 알림함에 남기고 웹 푸시로 보내되 **문자로는 보내지 않는다.** 인기 매물이면 제안이 몰려 판매자에게 문자가 쏟아진다. 문자는 놓치면 돈이 걸리는 소식(결제·정산·분쟁)에만 쓴다.
  - 발송 대기줄에서 합치지 않는다. 제안은 구매자당 매물당 3건이 상한이라 몰림이 없고(`OFFER-OFFER-006`), 합치면 어느 제안인지 알 수 없다.
  - 철회·결제·만료는 알리지 않는다. 철회는 구매자 자신의 행위이고, 결제는 판매자가 판매 알림을 따로 받으며(`AP-NOTIFY-004`), 만료는 구매자 자신의 미결제라 알려도 늦다.
  - 저장·발송 경계는 `AP-NOTIFY-001`이 그대로 적용된다. 롤백된 제안은 알림도 대기줄도 남기지 않는다.

## 6. 수락·예약·결제 권한 요구사항

- **OFFER-RESV-001** 판매자가 제안을 수락하면 즉시 매물을 해당 구매자 전용으로 10분간 예약한다.
  - 같은 트랜잭션에서 `listing.status = RESERVED`, `listing.reserved_buyer_id = 제안 구매자`, `listing.reserved_until = 수락 시각 + 10분`, `price_offer.status = ACCEPTED`, `price_offer.expires_at = reserved_until`을 기록한다.
  - 수락 대상 매물이 `AVAILABLE`이 아니면 수락을 상태 충돌로 거부한다.
- **OFFER-RESV-002** 예약 시간 동안 다른 수동 구매와 에이전트 매칭을 막고 공개가격은 그대로 유지한다.
  - `RESERVED` 매물은 AP-MATCH-004의 후보 선별에서 제외된다. `reserved_buyer_id`가 아닌 사용자의 구매 요청은 상태 충돌로 거부한다.
  - `listing.price`는 예약 중에도 변하지 않으므로 예약이 풀리면 원래 공개가격 그대로 다시 거래 가능해진다.
- **OFFER-RESV-003** 예약 구매자가 10분 안에 결제하지 않으면 제안은 `EXPIRED`가 되고 매물은 `AVAILABLE`로 복귀한다.
  - 만료 처리는 `reserved_until`이 지난 `RESERVED` 매물을 스캔하는 스케줄러가 수행하며, 같은 트랜잭션에서 `reserved_buyer_id`와 `reserved_until`을 비운다.
  - `AVAILABLE`로 쓰기 직전에 `LIST-STATE-007`의 판매자 상태 확인을 지난다. 예약 중에 판매자가 제재를 받았다면 매물은 `AVAILABLE`이 아니라 `SUSPENDED_BY_POLICY`로 기록되고 `OFFER-RESV-004`의 매칭 재실행도 일어나지 않는다. 제안은 그와 무관하게 `EXPIRED`가 된다.
  - 스캔 대상은 `RESERVED` 매물뿐이다. 결제가 불명확하게 끝나 매물이 `PAYMENT_PENDING`으로 넘어간 제안은 이 스캔에 걸리지 않으며, 그 경우의 결말은 `OFFER-RESV-007`이 정한다.
  - 만료된 제안은 구매자의 3회 한도에 포함된 채로 남는다.
  - **예약을 푸는 경로는 만료 하나뿐이다.** 구매자는 `ACCEPTED` 이후 철회할 수 없고(`OFFER-OFFER-010`), 판매자가 수락을 되돌리는 동작도 존재하지 않는다(`OFFER-OFFER-009`의 두 번째 수락 거부와 함께, 수락 취소 엔드포인트 자체를 만들지 않는다). 따라서 `AP-MATCH-001`이 트리거로 열거한 "가격제안 예약이 만료·**취소**되어 매물이 `AVAILABLE`로 복귀한 순간" 중 **취소** 쪽은 현재 범위에서 이를 발생시키는 주체가 없다. 그 사건을 만들 별도 핸들러를 구현하지 않으며, 그 트리거는 만료 경로 하나로 충족된다.
- **OFFER-RESV-004** 매물이 `AVAILABLE`로 복귀한 직후 기존 공개가격을 기준으로 에이전트 매칭을 다시 실행한다.
  - 이 트리거는 AP-MATCH-001의 다섯 트리거 중 하나이며 알고리즘과 우선순위는 AP-MATCH-001~009가 정본이다.
  - 제안가는 매칭에 쓰이지 않는다. 매칭 비교 기준은 언제나 공개가격이다.
- **OFFER-RESV-005** 제안 수락, 예약, 제안가 결제, 예약 만료는 모두 매물 행에 `SELECT ... FOR UPDATE`를 적용한다.
  - 네 경로 모두 매물 한 줄만 짧게 잠그고, 먼저 잠금을 잡은 쪽이 이기며 진 쪽은 바뀐 상태를 확인하고 종료한다.
  - 같은 잠금을 수동 구매와 에이전트 매칭도 지나므로 한 매물에 주문은 하나만 생성된다(AP-MATCH-008).
- **OFFER-RESV-006** 제안가 결제 권한자는 예약 구매자 한 명뿐이며, 결제가 성공하면 제안이 `PAID`가 된다.
  - `reserved_buyer_id`가 아닌 사용자의 제안가 결제 요청은 상태 충돌로 거부한다.
  - 주문 금액의 계산과 스냅샷 항목은 `ESCROW-AMT-001`이 정본이다. 배송비 상수는 `ESCROW-AMT-002`, 결제 승인 절차 자체는 AP-PAY-010과 ESCROW 문서가 정본이다. 이 문서가 더하는 것은 제안 상태가 `PAID`로 넘어간다는 사실 하나다.
- **OFFER-RESV-007** 제안가 결제의 승인 응답이 불명확해 매물이 `PAYMENT_PENDING`이 되면 10분 예약 시계는 더 이상 적용되지 않으며, 대사(`AP-PAY-006`)나 관리자(`AP-REC-001`)가 결제를 확정한 결과에 따라 제안의 결말이 갈린다.
  - 결제가 `SUCCEEDED`로 확정되면 제안은 `PAID`가 된다. 예약 시각이 이미 지났더라도 만료시키지 않는다. 구매자는 시간 안에 결제했고 지연은 승인 응답 쪽에서 생긴 일이기 때문이다. 결제 행에는 제안 번호가 없으므로 매물·구매자·단가가 모두 같은 `ACCEPTED` 제안을 찾아 같은 트랜잭션에서 옮긴다.
  - 결제가 `FAILED`로 확정되면 제안은 `EXPIRED`가 되고 매물은 `AP-PAY-004`에 따라 `AVAILABLE`로 돌아가며, 그 복귀는 `AP-MATCH-001`의 트리거이므로 매칭이 다시 실행된다. 이 만료도 구매자의 3회 한도에 포함된 채로 남는다.
  - 이 규칙이 없으면 `PAYMENT_PENDING` 매물은 `OFFER-RESV-003`의 `RESERVED` 스캔에 걸리지 않아 제안이 `ACCEPTED`로 영원히 남는다. 대사 결과가 그 매듭을 푸는 유일한 사건이다.
  - 대사 절차 자체와 결제·매물 측 결과는 `AP-REC-001`·`AP-PAY-003`·`AP-PAY-004`가 정본이며, 여기서는 그에 따라오는 `price_offer` 측 결말만 정의한다.

## 7. 인수 조건

매니페스트의 모든 ID에 `AC-<ID>` 한 행이 대응한다.

### 7.1 채팅

| ID | Given | When | Then |
|---|---|---|---|
| AC-OFFER-CHAT-001 | 채팅방이 하나도 없는 매물 3건 — 자동구매 에이전트가 체결하는 일반매물, 더치 매물, 가격제안 없이 즉시 구매되는 일반매물 — 과 가격제안이 수락돼 결제까지 끝난 매물 1건 | 네 매물이 각각 체결되어 order가 생성됨 | 네 주문 모두 그 순간 chat_room이 1건씩 새로 생성되어 order_id가 처음부터 채워짐(주문보다 먼저 존재한 방 없음), 매물×구매자 조합당 방은 1건뿐, 네 방 모두 참여자는 구매자와 판매자이고 메시지 전송이 가능하며 ESCROW-DISPUTE-004가 참조할 거래 채팅이 네 주문 모두에 존재. 체결 트랜잭션이 롤백되면 방도 함께 롤백되어 chat_room 0건 |
| AC-OFFER-CHAT-004 | 열려 있는 채팅방 | type을 TEXT, IMAGE, 그리고 정의되지 않은 값으로 각각 전송 | TEXT와 IMAGE는 chat_message 생성, 정의되지 않은 값은 422 값 검증 실패이고 chat_message 미생성 |
| AC-OFFER-CHAT-005 | 열려 있는 채팅방 | 5장 JPEG 전송, 6장 전송, 6MB PNG 전송, WebP 1장 전송을 각각 시도 | 5장 JPEG만 성공해 chat_message_image 5행 생성, 나머지 세 요청은 422이고 chat_message와 chat_message_image 모두 미생성 |
| AC-OFFER-CHAT-006 | 이미지 2장이 첨부된 전송 요청 | 전송 성공 | 원본 2개가 앱 서버 로컬 디스크에 저장되고 chat_message_image 각 행에 file_path·original_name·mime_type·size가 기록되며 외부 스토리지 호출 0회 |
| AC-OFFER-CHAT-007 | 열려 있는 채팅방 | 파일 전송, 음성 전송, 반응, 답장, 메시지 수정, 메시지 삭제, 입력 중 표시를 각각 호출 | 모든 호출이 없는 기능으로 404, chat_message 상태 불변 |
| AC-OFFER-CHAT-008 | 판매자가 마지막으로 읽은 이후 구매자가 메시지 3건 전송 | 판매자가 방 목록을 조회한 뒤 방에 들어가 읽음 처리 | 조회 시 해당 방 안 읽은 수 3, 읽음 처리 후 seller_last_read_id가 최신 메시지 id로 갱신되고 안 읽은 수 0, 메시지별 읽음 레코드 0건 |
| AC-OFFER-CHAT-009 | WebSocket으로 연결된 두 참여자 | 한쪽이 REST로 메시지를 전송하고 커밋 직후 WebSocket 알림 발송이 실패 | chat_message는 커밋되어 REST 조회로 확인 가능, 롤백 없음, 알림은 커밋 이후에만 발송 시도됨 |
| AC-OFFER-CHAT-010 | WebSocket 연결이 끊긴 동안 상대가 메시지 4건 전송 | 클라이언트가 재연결해 마지막 읽은 메시지 이후를 REST로 조회 | 누락된 4건이 시간순으로 반환되고 서버측 재전송 큐는 존재하지 않으며 메시지 중복 0건 |
| AC-OFFER-CHAT-011 | 메시지 1건이 오간 방 하나, 주문은 `PAID` | 구매자가 숨김을 호출하고, 주문을 `CONFIRMED`로 바꾼 뒤 다시 호출·숨김 목록 조회·복원하며, 다시 숨긴 뒤 판매자가 메시지 1건 전송 | `PAID`에서는 409이고 목록에 그대로 남으며 숨김 가능 여부가 거짓. `CONFIRMED`에서는 숨김 성공 후 일반 목록 0건·숨김 목록 1건·판매자 목록 1건이고 원본 행은 불변. 복원하면 구매자 일반 목록 1건이며, 다시 숨긴 뒤 판매자의 새 메시지가 오면 구매자 일반 목록에 되살아나고 안 읽은 수가 반영된다. 비참여자의 숨김·복원은 403. 별도로, 양쪽이 모두 31일 전에 삭제한 방 A와 B, 한쪽만 31일 전에 삭제한 방 C, 양쪽이 29일 전에 삭제한 방 D가 있고 B에는 관리자 분쟁 채팅 열람 기록이 있을 때 보관 스케줄러가 한 번 돌면 A의 방·메시지·첨부 이미지 행만 0건이 되고 B·C·D는 그대로 남는다. 또, 양쪽이 31일 전에 삭제한 `CONFIRMED` 주문의 방 중 공연 시작이 23시간 전인 방과 60일 뒤인 방은 남고 25시간 전인 방만 파기되며, 판정이 끝난 분쟁이 있는 주문의 방도 남는다. 파기된 방의 첨부 이미지 파일은 디스크에서 사라지고 남은 방의 파일은 그대로다 |
| AC-OFFER-CHAT-012 | 참여자 둘인 방 하나, 구매자가 푸시 구독 보유 | 구매자가 그 방을 구독하지 않은 채 판매자가 1건 전송, 이어서 구매자가 그 방을 STOMP로 구독한 뒤 1건 더, 다시 구독을 끊고 1건 더. 별도로 구독한 채 네트워크가 신호 없이 끊기고 30초가 지난 뒤 1건 | 구매자 앞 `notification` 행이 2건이고 `WEB_PUSH` 대기줄은 `dedup_key`가 `CHAT_ROOM:{roomId}`라 1줄로 합쳐진다. 구독 중에 보낸 건은 `notification`도 대기줄도 늘리지 않는다. 판매자 앞 알림은 전 구간 0건이고 chat_message는 3건. 신호 없이 끊긴 뒤에 보낸 건은 `notification`을 1건 만든다 |
| AC-OFFER-CHAT-013 | 판매자가 그 방을 보고 있지 않을 때 구매자가 메시지 3건을 보내 판매자 앞 채팅 알림 3건이 생기고, 그중 첫 건은 이미 읽음이며, 판매자에게 다른 방의 채팅 알림 1건과 같은 `ref_id`의 거래 알림 1건이 따로 있다 | 판매자가 둘째 메시지까지 읽음 처리하고, 이어 첫째 메시지로 읽음 처리를 다시 보내고, 메시지 목록을 조회한 뒤, 셋째 메시지까지 읽음 처리 | 둘째까지 읽으면 그 방의 안 읽은 채팅 알림은 셋째 것 1건만 남고 첫 건의 `read_at`은 처음 값 그대로다. 낮은 id의 재요청과 메시지 조회는 알림을 바꾸지 않는다. 셋째까지 읽으면 그 방의 안 읽은 채팅 알림 0건이고, 다른 방의 채팅 알림과 거래 알림은 안 읽음으로 남아 안 읽은 채팅 수는 1이다 |

### 7.2 가격제안

| ID | Given | When | Then |
|---|---|---|---|
| AC-OFFER-OFFER-001 | 공개 단가 100,000원인 일반매물과 조건에 맞는 ACTIVE 에이전트 | 구매자가 80,000원을 제안하고 판매자가 수락 | listing.price 100,000원 불변, price_offer ACCEPTED, 에이전트 매칭 실행 0회, agent ACTIVE 유지, order 0건 |
| AC-OFFER-OFFER-002 | 판매자가 매물을 등록 | 가격제안 가능을 선택하고 최저 제안가 입력을 시도 | listing.negotiable = true로 저장되고, 최저 제안가는 스키마에 없는 필드이므로 그 값을 실은 요청은 escrow-order-requirements.md §1.2 (a)에 따라 400 형식 오류로 거절되며 별도 컬럼 0개 |
| AC-OFFER-OFFER-003 | negotiable = false인 일반매물, DUTCH 매물, 결제 완료로 SOLD가 된 negotiable = true 일반매물, 그리고 negotiable = true인 AVAILABLE 매물을 그 판매자 본인이 조회하는 경우 | 각 상황에서 매물 상세를 조회하고 가격제안 생성을 요청 | 네 상황 모두 매물 상세의 offerAvailable = false·minOfferedPrice = null, 네 제안 생성 요청 모두 409(앞 둘과 판매자 본인 건은 상태 충돌, SOLD 매물은 LISTING_NOT_AVAILABLE), price_offer 미생성. 같은 매물을 그 매물의 구매 희망자(판매자 아닌 다른 인증 사용자)가 조회하면 네 번째 상황만 offerAvailable = true |
| AC-OFFER-OFFER-004 | 정가 100,000원, 공개 단가 60,000원인 매물 | 9,000원, 60,000원, 35,500원, 30,000원을 각각 제안 | 앞의 세 건은 422 값 검증 실패이고 price_offer 미생성이며 3회 한도에 미포함, 30,000원만 PENDING으로 생성 |
| AC-OFFER-OFFER-005 | 정가 132,000원인 매물 | 13,000원과 14,000원을 각각 제안 | 13,000원은 422, 14,000원은 PENDING 생성, 서버가 계산한 최소 제안 단가는 14,000원 |
| AC-OFFER-OFFER-006 | 같은 매물에 구매자 B의 REJECTED 1건과 WITHDRAWN 1건, EXPIRED 1건 | B가 네 번째 제안을 생성 | 409 상태 충돌, price_offer 총 3건 유지, 다른 구매자 C의 첫 제안은 정상 생성 |
| AC-OFFER-OFFER-007 | 구매자 B의 PENDING 제안 1건 | B가 금액이 다른 두 번째 제안을 생성한 뒤, 철회하고 다시 생성 | 첫 생성 시도는 409이고 PENDING 1건 유지, 철회 후 생성은 성공해 PENDING 1건, 총 행 수 2건 |
| AC-OFFER-OFFER-008 | PENDING 제안 1건 | 판매자가 역제안을 시도 | 없는 기능으로 404, price_offer 상태 불변, 수락과 거절만 동작 |
| AC-OFFER-OFFER-009 | 같은 매물에 구매자 B·C·D의 PENDING 제안 3건 | 판매자가 B의 제안을 수락하고 이어서 C의 제안 수락을 시도 | 같은 트랜잭션에서 B는 ACCEPTED, C와 D는 REJECTED, C의 수락 요청은 409 상태 충돌, ACCEPTED는 1건뿐 |
| AC-OFFER-OFFER-010 | 구매자 B의 PENDING 제안 1건과 다른 매물의 ACCEPTED 제안 1건 | 각각 철회를 요청 | PENDING은 WITHDRAWN으로 전이, ACCEPTED 철회는 409 상태 충돌이고 상태·예약 모두 불변 |
| AC-OFFER-OFFER-011 | 각 상태의 price_offer 1건씩 | 정의되지 않은 전이(REJECTED에서 ACCEPTED, EXPIRED에서 PENDING 등)를 시도 | 모두 409 상태 충돌, 허용 전이는 PENDING에서 ACCEPTED·REJECTED·WITHDRAWN과 ACCEPTED에서 PAID·EXPIRED뿐 |
| AC-OFFER-OFFER-013 | 같은 매물에 구매자 B의 PENDING 제안 1건(다른 매물의 PENDING 1건도 함께 보유)과 구매자 C의 PENDING 제안 1건 | 구매자 D가 그 매물을 정가로 즉시구매해 SOLD로 만듦 | 같은 트랜잭션에서 B·C의 그 매물 제안이 모두 REJECTED로 바뀌고, B의 다른 매물 PENDING은 그대로 유지됨. 이후 B가 그 매물 제안을 수락 시도하면 PRICE_OFFER_NOT_TRANSITIONABLE 409 |
| AC-OFFER-OFFER-014 | 협상 가능한 일반매물 하나, 구매자 A·B가 각각 PENDING 제안 1건, 셋 다 푸시 구독 보유 | A의 제안 생성, 판매자가 A의 제안을 수락, 이어서 다른 매물에서 판매자가 제안을 직접 거절 | 생성 시 판매자 앞 `OFFER_RECEIVED` 1건, 수락 시 A 앞 `OFFER_ACCEPTED` 1건과 함께 거절된 B 앞 `OFFER_REJECTED` 1건, 직접 거절 시 그 구매자 앞 `OFFER_REJECTED` 1건. 각 알림마다 `WEB_PUSH` 대기줄 1줄이 생기고 `SMS` 줄은 전 구간 0건. 수락 알림 본문에 결제 시한(분)이 있고, 제안 트랜잭션을 롤백하면 `notification`과 대기줄이 0건 |
| AC-OFFER-OFFER-015 | 공개 단가 105,000원인 협상 가능 일반매물에 같은 구매자의 PENDING 제안 90,000원·50,000원 | 판매자가 공개 단가를 80,000원으로 수정한 뒤, 다시 가격제안 허용을 끔 | 첫 수정에서 90,000원만 REJECTED·50,000원은 PENDING 유지, 두 번째 수정에서 50,000원도 REJECTED, 구매자에게 거절 알림 2건. 수정 이벤트 없이 조건이 바뀐 매물의 제안 수락은 409 OFFER_NOT_ALLOWED이고 매물은 AVAILABLE 유지 |

### 7.3 수락·예약·결제 권한

| ID | Given | When | Then |
|---|---|---|---|
| AC-OFFER-RESV-001 | AVAILABLE 매물의 PENDING 제안 1건과 이미 RESERVED인 다른 매물의 PENDING 제안 1건 | 판매자가 각각 수락 | 첫 건은 한 트랜잭션에서 listing RESERVED·reserved_buyer_id = 제안 구매자·reserved_until = 수락 시각 + 10분, price_offer ACCEPTED·expires_at = reserved_until, 둘째 건은 409 상태 충돌이고 상태 불변 |
| AC-OFFER-RESV-002 | 구매자 B에게 예약된 RESERVED 매물과 조건이 맞는 ACTIVE 에이전트 | 구매자 C의 수동 구매와 에이전트 매칭이 시도됨 | C의 구매는 409 상태 충돌, 매칭 후보 선별에서 제외되어 agent ACTIVE 유지, listing.price 불변, order 0건 |
| AC-OFFER-RESV-003 | reserved_until이 지난 RESERVED 매물과 그 ACCEPTED 제안 | 예약 만료 스케줄러 동작 | price_offer EXPIRED, listing AVAILABLE, reserved_buyer_id와 reserved_until이 NULL, 해당 구매자의 소모 횟수는 그대로 유지 |
| AC-OFFER-RESV-004 | 예약 만료로 AVAILABLE이 된 공개 단가 100,000원 매물과 max_unit_price 100,000원인 ACTIVE 에이전트 | 복귀 직후 매칭 재실행 | 공개가격 100,000원 기준으로 매칭이 1회 실행되어 해당 에이전트가 체결, 제안 단가는 매칭 비교에 사용되지 않음 |
| AC-OFFER-RESV-005 | 같은 매물에 대한 제안 수락, 예약 구매자의 결제, 예약 만료, 다른 구매자의 수동 구매가 동시에 도착 | 네 경로가 같은 매물 행 잠금을 경합 | 먼저 잠금을 잡은 경로만 진행하고 나머지는 바뀐 상태를 확인한 뒤 종료, listing 전이는 1회, order 최대 1건 |
| AC-OFFER-RESV-006 | 공개 단가 100,000원 매물에 80,000원 ACCEPTED 제안, 예약 구매자 A와 제3자 B | A가 제안가로 결제해 성공하고, B도 같은 제안으로 결제를 시도 | A의 결제만 성립해 price_offer PAID, B의 요청은 409 상태 충돌, 주문 금액과 스냅샷 항목은 ESCROW-AMT-001이 규정한 대로 기록됨 |
| AC-OFFER-RESV-007 | ACCEPTED 제안으로 예약된 매물에서 예약 구매자의 결제 승인이 타임아웃되어 payment UNKNOWN·listing PAYMENT_PENDING인 건 2개 | 예약 만료 스케줄러가 동작한 뒤, 관리자 대사가 한 건은 성공으로 다른 한 건은 실패로 확정 | 스케줄러는 두 건 모두 대상으로 잡지 않아 reserved_until 경과만으로는 상태 불변, 성공 확정 건은 price_offer PAID, 실패 확정 건은 price_offer EXPIRED·listing AVAILABLE이며 그 복귀로 매칭이 1회 실행되고 해당 구매자의 소모 횟수는 그대로 유지 |

## 8. 미결 사항

원본 문서에 근거가 없어 이 문서에서 가정한 항목이다.

- 예약 만료 판정 주체: 원본은 "10분 안에 결제하지 않으면"이라고만 적었다. 별도 배치 서버를 두지 않는다는 전제에 따라 앱 서버 내 스케줄러가 `reserved_until`이 지난 `RESERVED` 매물을 스캔해 만료시키는 것으로 가정했다.
- 이미지 형식 판정 기준: 원본은 허용 형식만 적었다. 확장자 위조를 막기 위해 실제 MIME 타입으로 판정하는 것으로 가정했다.
- 금액 검증에서 탈락한 제안의 횟수 소모 여부: 원본은 "거절·철회·수락 후 예약 만료"만 3회 한도에 포함한다고 적었다. 값 검증 실패는 `price_offer` 행을 만들지 않으므로 횟수를 소모하지 않는 것으로 가정했다.
- `PENDING` 제안 1건 제한의 범위(OFFER-OFFER-007): 원본 §13.3은 "동시에 하나"라고만 적고 그 단위를 적지 않았다. 3회 한도가 매물당 계산되므로(OFFER-OFFER-006) 같은 단위로 맞춰 **매물당** 하나로 좁혔다. 즉 한 구매자가 서로 다른 매물에 대해 `PENDING` 제안을 여러 건 동시에 가질 수 있다.
