# GETIT ERD

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` (§§1–15, 특히 §10 테이블·§11 상태머신)
> 제공자 계약: `docs/integrations/ssafy-card-payment-contract.md` (VERDICT: PASS, 2026-08-26)
> 요구사항: `docs/requirements/automatic-purchase-requirements.md` (`AP-*` ID 51개)
> 작성일: 2026-08-26 · 상태: 동결(freeze). 이 문서의 엔터티·컬럼·제약 이름은 API 명세와 시퀀스 다이어그램이 참조하는 유일한 정본이다.

**이 문서는 GETIT 플랫폼 스키마 전체의 단일 정본이다.** 자동구매 영역이 가장 먼저 작성되어 그 부분이 문서의 뼈대를 이루지만, 계정·공연 카탈로그·매물·검색·채팅·주문 API 명세가 선언한 컬럼과 테이블도 여기에 합쳐 두며, 각 영역 문서는 이 문서를 참조할 뿐 자기 스키마를 따로 정의하지 않는다.

## 목차

- [0. 표기 규약](#0-표기-규약)
- [1. 엔터티 카탈로그](#1-엔터티-카탈로그)
- [2. ER 다이어그램](#2-er-다이어그램)
- [3. 컬럼 카탈로그](#3-컬럼-카탈로그)
- [4. 제약과 인덱스](#4-제약과-인덱스)
- [5. 상태 전이](#5-상태-전이)
- [6. 요구사항 추적](#6-요구사항-추적)

## 0. 표기 규약

- 식별자는 영문 `snake_case`, 설명은 한국어다.
- 기본키는 `BIGINT` auto-increment다. 예외는 외부 식별자와 멱등 식별자이며 `VARCHAR`/`CHAR`를 쓴다(`idempotency_record.id`).
- enum은 별도 DB 타입을 만들지 않고 `VARCHAR`로 저장하고 애플리케이션에서 검증한다. 값 집합은 요구사항 §3에 동결된 목록뿐이다.
- 시각은 모두 `DATETIME(6)`이며 정규화된 UTC를 저장한다. API는 ISO-8601 `+09:00`으로 변환해 노출하고 변환 기준은 `Asia/Seoul`이다.
- 금액은 음이 아닌 정수 KRW이며 `INT`다. 신뢰점수는 `DECIMAL(3,2)`(0.00–5.00)다.
- `order`와 `idempotency_record.key`는 MySQL 예약어이므로 **모든 SQL에서 백틱으로 감싼다**(`` `order` ``, `` `key` ``).
- API로 변경되는 리소스에는 정수 `version`을 둔다. 대상은 `listing`, `agent`, `payment_method`, `order`, `dispute`, 그리고 `user`(닉네임 변경, §3.1)다. 새 행은 `version = 0`으로 시작하고 성공한 변경마다 1 증가한다. `payment`·`settlement`·`refund`·`financial_operation`은 사용자가 직접 상태를 바꾸는 리소스가 아니라 서버·스케줄러가 결과를 기록하는 리소스이므로 `version`을 두지 않고, 이들을 만드는 명령은 `Idempotency-Key`로 보호한다. 대신 결과를 적는 서버 경로끼리(승인 확정·미확정 전환·대사·보상·환불 확정)는 `payment` 행을 `SELECT … FOR UPDATE`로 읽어 직렬화한다 — 버전도 잠금도 없으면 늦게 쓴 쪽이 커밋된 결과를 낡은 사본으로 덮는다.
- API 노출 열의 값은 `공개`(목록·상세 응답), `본인`(소유자 또는 거래 상대만), `ADMIN`(대사·분쟁 판정 엔드포인트만), `비노출`(어떤 사용자 응답에도 나가지 않음)이다.
- 다중 선택 조건은 JSON 배열이며 **SQL NULL을 쓰지 않는다**. `[]`는 제한 없음, 비어 있지 않은 배열은 그중 하나 일치다.

---

## 1. 엔터티 카탈로그

| 엔터티 | 책임 | 소유·기록 주체 | 자동구매에서의 경계 |
|---|---|---|---|
| `user` | 회원, 판매자 신뢰점수, 판매 제재 상태 | 회원 본인(프로필), 제재 서비스(`seller_status`) | `seller_status`·`sell_suspended_until`이 매칭 후보와 매물 활성화를 제한한다 |
| `performance` | KOPIS에서 매일 밤 적재한 공연 마스터 | KOPIS 적재 배치 | 에이전트 조건의 최상위 축(`agent.performance_id`) |
| `performance_session` | 공연 회차(날짜·시간) | 판매자가 없으면 생성, 있으면 재사용 | 회차 조건과 자동확정 기준 시각(`starts_at + 24h`)의 원본 |
| `performance_view` | 로그인 회원의 공연 조회 기록(공연 상세·매물 상세, `PERF-VIEW-001`) | 조회한 회원 | 인기 목록의 유일한 근거(`PERF-VIEW-002`). 회원·공연·시각만 갖는다 |
| `performance_view_hide` | 회원이 최근 본 목록에서 지운 공연(2026-09-26 신설, `PERF-VIEW-008`) | 그 회원 | 자동구매 흐름 밖. 조회 기록을 지우지 않고 목록에서만 빼는 표시다 — 인기 순위(`PERF-VIEW-002`)는 이 테이블을 보지 않는다 |
| `performance_seat_zone` | 공연별 공식 구역 이름과 표시 순서(2026-09-23 신설) | 관리자 | 자동구매 흐름 밖. 매물 등록 폼의 구역 선택지다(`PERF-ZONE-003`). 에이전트의 구역 후보는 이 테이블이 아니라 매물 집계다(`AP-REG-009`) |
| `linked_account` | 1원 인증을 마친 입금 계좌 | 계좌 소유자(판매자) | 정산 수취 계좌. 환불은 토스페이먼츠 카드 취소로 처리하므로 구매자는 이 테이블을 쓰지 않는다. `verified_at`이 NULL이면 이체 대상이 아니다 |
| `payment_method` | 토스페이먼츠 빌링키와 마스킹 카드 정보 | 구매자·판매자 | 구매자에게는 자동구매 승인의 유일한 결제 수단이고, 판매자에게는 취소 페널티 청구 대상이다(`ESCROW-PT-001`, 2026-09-01 개정 — 매물 등록 전제조건이 됐다). 카드번호 전체와 CVC는 저장하지 않는다 |
| `listing` | 판매 매물과 좌석·거래방식·가격 스냅샷의 원본 | 판매자 | 매칭의 대상이며 행 잠금으로 이중 판매를 막는 동시성 경계 |
| `listing_dutch` | 더치옥션 파라미터 | 판매자 | 단가는 저장하지 않고 체결 시각에 계산해 `payment`·`order`에 스냅샷한다 |
| `agent` | 자동구매 조건 한 줄(스레드·큐 없음) | 구매자 | 조건, 우선순위(`created_at`), 종결 상태를 모두 보관하는 자동구매의 주체 |
| `payment` | 카드 승인 1회의 요청·결과와 금액 스냅샷 | 매칭 서비스·결제 서비스 | 외부 승인 at-most-once 계약의 durable 마커를 담는다 |
| `order` | 체결된 주문과 에스크로 상태머신 | 결제 결과 서비스, 이후 구매자·판매자·관리자 | 자동화 경계의 종점. 이후 인수·구매확정은 사람이 한다 |
| `settlement` | 판매자 인증 계좌로의 정산 이체 | 구매확정·자동확정 트랜잭션, 정산 복구 서비스 | 주문과 1:1. 플랫폼 정산 계좌에서 나가는 계좌 이체다 |
| `refund` | 토스페이먼츠 카드 결제 취소 | 판매자 취소·관리자 판정·승인 보상 복구 | `payment`와 1:1. 구매자 계좌 연결과 무관하게 `paymentKey`만으로 실행된다 |
| `financial_operation` | SSAFY 금융망(계좌 인증·정산 이체) 변경 호출의 durable 마커와 이력 | 금융망 연동 서비스 | 원 mutation은 `PREPARED`에서만, 이후에는 `parent_operation_id` 자식 작업만 발행한다. 결제수단·결제·환불(토스페이먼츠)은 이 테이블을 쓰지 않는다 |
| `notification` | 웹 알림 원본 | 알림 서비스 | 호출자 트랜잭션 안에서 저장하고, 발송은 `notification_delivery`(아웃박스)를 거쳐 커밋 뒤 릴레이가 브로커로 옮기고 소비자가 한다 |
| `push_subscription` | 기기별 웹 푸시 구독 | 알림 서비스 | `endpoint` 유니크로 재등록이 멱등이다(`ACC-PUSH-001`) |
| `notification_channel_setting` | 회원별 알림 수단 on/off | 알림 서비스 | 행이 없으면 꺼짐이다. `WEB_PUSH`는 넣지 않는다(`ACC-PUSH-003`) |
| `notification_delivery` | 발송 대기줄 | 알림 서비스 | 트랜잭션 안에서 등록하고 릴레이가 브로커로 옮겨 소비자가 발송한다(`AP-NOTIFY-001`) |
| `sms_send_attempt` | 문자 한 건의 발송 기록 | 알림 문자 소비자 | 솔라피 호출 직전에 `started_at`을 커밋하고 접수 확인 뒤 `completed_at`을 채운다. `delivery_key`가 PK라 같은 지시의 중복 발송을 가린다(§3.36) |
| `price_offer` | 가격제안과 10분 예약 | 구매자·판매자 | **공유 경계.** 자동구매는 `listing.status = RESERVED`와 예약 만료 트리거만 소비한다. 제안 횟수·상태 규칙 전체는 설계 §13이 원본이다 |
| `dispute` | 분쟁 접수와 관리자 판정 | 구매자, 관리자 | **공유 경계.** 자동구매는 `DISPUTED` 진입과 `BUYER_WON`/`SELLER_WON` 결과만 소비한다. 절차 전체는 설계 §11.3이 원본이다 |
| `dispute_evidence` | 분쟁 증빙 파일 메타데이터 | 구매자 | **공유 경계.** 파일은 앱 서버 로컬 디스크, DB에는 경로·원본명·MIME·크기만 남는다 |
| `seller_violation` | 확정된 허위 연석 위반 이력 | 관리자 판정 트랜잭션 | 누적 횟수(`sequence_no`)가 `user.seller_status` 제재 단계를 결정한다 |
| `admin_reconciliation_audit` | 결제·정산·환불·페널티에 대한 관리자 판정과 환불 재시도 1건(2026-12-22 신설) | 관리자 판정 트랜잭션 | 자동구매 결제의 `REVIEW_REQUIRED` 해소도 여기에 남는다. 분쟁 판정은 `dispute`가 직접 갖는다 |
| `idempotency_record` | HTTP 멱등키 범위와 재생용 원 응답 | API 필터 | 금융 변경 API의 재요청을 원 응답 재생 또는 409로 확정한다 |
| `phone_verification` | 휴대전화 인증 코드 원문·목적·만료·조회 횟수 | 계정 서비스 | `account-api.md` §1.7이 선언. 자동구매는 `user.phone_number`의 인증 여부만 소비한다 |
| `user_session` | 리프레시 토큰 해시·만료·폐기 시각 | 계정 서비스 | `account-api.md` §1.7이 선언. 자동구매 흐름은 이 테이블을 읽지 않는다 |
| `performance_sync_run` | KOPIS 야간 적재 실행 1회의 통계와 실패 목록 | 적재 배치 | `performance-catalog-api.md` §1.3이 선언. 자동구매 경로에서 읽지 않는다 |
| `chat_room` | 매물 × 구매자 하나의 대화방 | 구매자·판매자 | 공유 계약 §3이 선언. 주문 생성 트랜잭션이 방을 만들면서 `order_id`를 함께 채우며, `price_offer`와는 아무 연결이 없다(2026-09-01 개정) |
| `chat_message` | 방 안의 텍스트·이미지 메시지 1건 | 발신 참여자 | 공유 계약 §3이 선언. 수정·삭제가 없어 `version`·`updated_at`이 없다 |
| `chat_message_image` | 이미지 메시지의 파일 메타데이터 | 발신 참여자 | 공유 계약 §3이 선언. 파일은 앱 서버 로컬 디스크, DB에는 경로·원본명·MIME·크기만 남는다 |
| `review` | 구매확정 주문에 대한 구매자의 판매자 평가 1건 | 구매자 | 공유 계약 §3이 선언. `user.review_score`가 이 테이블의 평균 캐시다 |
| `point_transaction` | 포인트 적립·사용·복원 1건(2026-09-01 신설) | 취소 페널티 청구 성공 트랜잭션, 구매·환불 트랜잭션 | 자동구매 흐름 밖. `user.point_balance`가 이 테이블 합계의 캐시다. 자동구매 에이전트는 포인트를 쓰지 않는다 |
| `cancellation_penalty` | 판매자 취소, 또는 판매자 귀책 분쟁의 환불 승인 시 카드로 걷는 페널티 청구 1건(2026-09-01 신설, `ESCROW-PT-004`) | 판매자 취소 트랜잭션, 분쟁 판정 트랜잭션, 청구 복구 서비스 | 자동구매 흐름 밖이지만 `payment_method`(빌링키)를 공유한다. 환불 실행을 막지 않는다 |

위 표의 `phone_verification`부터 `cancellation_penalty`까지 아홉 엔터티(`phone_verification`, `user_session`, `performance_sync_run`, `chat_room`, `chat_message`, `chat_message_image`, `review`, `point_transaction`, `cancellation_penalty`)는 **자동구매 흐름 밖**이며 각각 계정·공연 카탈로그·채팅·리뷰·에스크로 주문 영역이 소유한다. 자동구매는 이 중 `user.review_score`(리뷰 평균의 캐시)로만 접하며, `chat_room`은 주문 생성 시 `order_id`를 채우는 것 말고는, `cancellation_penalty`는 `payment_method`(빌링키)를 공유하는 것 말고는 접점이 없다. 스키마 정본을 한 곳에 두기 위해 카탈로그·다이어그램·컬럼 카탈로그에 함께 싣는다.

`financial_operation`은 `owner_type`·`owner_id`로 두 소유 엔터티(`linked_account`, `settlement` — 둘 다 SSAFY 금융망 대상)를 가리키는 다형 참조이므로 DB FK를 두지 않는다. `payment_method`·`payment`·`refund`(토스페이먼츠 대상)는 각자 `provider_idempotency_key`로 재시도를 관리하며 이 테이블을 쓰지 않는다. 정합성은 애플리케이션이 `owner_type`별 저장소를 통해 보장한다. `admin_reconciliation_audit`의 `target_type`·`target_id`도 네 엔터티를 가리키는 다형 참조라 DB FK가 없다.

---

## 2. ER 다이어그램

```mermaid
erDiagram
  USER ||--o{ LISTING : sells
  USER ||--o{ PAYMENT : pays
  USER ||--o{ ORDER : buys
  PERFORMANCE ||--o{ PERFORMANCE_SESSION : schedules
  USER ||--o{ PAYMENT_METHOD : registers
  USER ||--o{ LINKED_ACCOUNT : verifies
  USER ||--o{ AGENT : creates
  PERFORMANCE_SESSION ||--o{ LISTING : contains
  LISTING ||--o| LISTING_DUTCH : configures
  PAYMENT_METHOD ||--o{ PAYMENT : charges
  LISTING ||--o{ PAYMENT : attempts
  AGENT ||--o| PAYMENT : initiates
  PAYMENT ||--o| ORDER : creates
  ORDER ||--o| SETTLEMENT : settles
  LINKED_ACCOUNT ||--o{ SETTLEMENT : receives
  ORDER ||--o| REFUND : refunds
  USER ||--o{ NOTIFICATION : receives
  PERFORMANCE ||--o{ AGENT : targets
  PERFORMANCE_SESSION ||--o{ AGENT : narrows
  USER ||--o{ SETTLEMENT : earns
  PAYMENT ||--o| REFUND : offsets
  LISTING ||--o{ PRICE_OFFER : negotiates
  USER ||--o{ PRICE_OFFER : offers
  ORDER ||--o{ DISPUTE : raises
  USER ||--o{ DISPUTE : resolves
  DISPUTE ||--o{ DISPUTE_EVIDENCE : proves
  DISPUTE ||--o| SELLER_VIOLATION : sanctions
  USER ||--o{ SELLER_VIOLATION : accumulates
  USER ||--o{ IDEMPOTENCY_RECORD : scopes
  IDEMPOTENCY_RECORD ||--o{ PAYMENT : guards
  FINANCIAL_OPERATION ||--o{ FINANCIAL_OPERATION : parents
  USER ||--o{ PHONE_VERIFICATION : requests
  LISTING ||--o{ CHAT_ROOM : hosts
  USER ||--o{ CHAT_ROOM : chats
  ORDER ||--|| CHAT_ROOM : binds
  CHAT_ROOM ||--o{ CHAT_MESSAGE : carries
  USER ||--o{ CHAT_MESSAGE : sends
  CHAT_MESSAGE ||--o{ CHAT_MESSAGE_IMAGE : attaches
  ORDER ||--o| REVIEW : rates
  USER ||--o{ REVIEW : writes
  USER ||--o{ POINT_TRANSACTION : earns_spends
  ORDER ||--o| CANCELLATION_PENALTY : incurs
  USER ||--o{ CANCELLATION_PENALTY : owes
  PERFORMANCE ||--o{ PERFORMANCE_SEAT_ZONE : names

  USER {
    bigint id PK
    varchar email UK
    varchar password_hash
    datetime password_changed_at
    varchar nickname UK
    varchar phone_number "NULL 허용"
    datetime phone_verified_at
    decimal review_score "리뷰 없으면 NULL"
    varchar seller_status "ACTIVE|TEMPORARILY_SUSPENDED|PERMANENTLY_SUSPENDED"
    datetime sell_suspended_until "임시 정지만"
    int point_balance
    varchar ssafy_user_key "NULL 허용. 최초 계좌 연결 시 발급"
    varchar profile_image_key "NULL 허용. 사진 등록 시 발급"
    int version
    datetime created_at
    datetime updated_at
  }

  PERFORMANCE {
    bigint id PK
    varchar kopis_id UK
    varchar title
    varchar genre
    varchar venue_name
    varchar cast_names "KOPIS prfcast"
    int min_age_months "KOPIS prfage in months"
    varchar poster_url
    date starts_on
    date ends_on
    int seat_scale "공연장 총 객석수 참고값"
    json seat_grade_prices "pcseguidance 파싱 결과"
    boolean seat_grade_parsed "파싱 성공 여부"
    datetime last_synced_at
    text synopsis "소개 이미지 전사본의 줄거리"
    blob synopsis_embedding
    varchar synopsis_embedding_model
    varchar synopsis_kind "STORY | INTRO"
    varchar style_tag "대중음악 스타일"
    datetime created_at
    datetime updated_at
  }

  PERFORMANCE_SESSION {
    bigint id PK
    bigint performance_id FK
    datetime starts_at
    datetime created_at
  }

  LINKED_ACCOUNT {
    bigint id PK
    bigint user_id FK
    varchar bank_code
    varchar account_no
    varchar holder_name
    datetime verified_at "NULL이면 이체 대상 아님"
    datetime created_at
    datetime updated_at
  }

  PAYMENT_METHOD {
    bigint id PK
    bigint user_id FK
    varchar billing_key UK
    varchar issuer_code
    varchar card_type
    varchar masked_number
    varchar alias
    varchar provider_idempotency_key UK
    varchar status "ACTIVE|REVOKED"
    datetime revocation_requested_at
    int version
    datetime created_at
    datetime updated_at
  }

  LISTING {
    bigint id PK
    bigint seller_id FK
    bigint session_id FK
    varchar type "NORMAL|DUTCH"
    int quantity
    varchar seat_type "RESERVED|STANDING"
    varchar seat_grade
    int floor
    varchar zone
    varchar row_no
    int row_no_num "숫자 열만 파생. 비숫자는 NULL"
    json entry_no "STANDING 입장번호 배열"
    json seat_numbers "RESERVED 좌석번호 배열"
    boolean seller_attested_adjacent
    json delivery "PIN|ONSITE|SHIPPING|OTHER"
    int price "NORMAL만"
    int face_value
    boolean negotiable
    varchar description
    varchar status "AVAILABLE|RESERVED|PAYMENT_PENDING|SUSPENDED_BY_POLICY|SOLD"
    bigint reserved_buyer_id FK
    datetime reserved_until
    datetime deleted_at "소프트 삭제(비활성)"
    int version
    datetime created_at
    datetime updated_at
  }

  LISTING_DUTCH {
    bigint listing_id PK,FK
    int start_price
    int floor_price
    int step_amount
    int step_interval_sec
    datetime started_at
  }

  AGENT {
    bigint id PK
    bigint user_id FK
    bigint payment_method_id FK
    bigint performance_id FK
    bigint session_id FK
    int max_unit_price
    int quantity
    varchar seat_type
    json seat_grades
    int min_floor
    int max_floor
    json zones
    int min_row_no
    int max_row_no
    int min_front_number
    int max_front_number
    boolean adjacent_only
    json delivery_methods
    decimal min_seller_review_score
    datetime expires_at
    varchar status "ACTIVE|PAYMENT_PENDING|DONE|PAYMENT_FAILED|PAYMENT_METHOD_INVALID|CANCELLED|EXPIRED"
    int version
    datetime created_at
    datetime updated_at
  }

  PAYMENT {
    bigint id PK
    bigint listing_id FK
    bigint agent_id FK,UK
    bigint buyer_id FK
    bigint payment_method_id FK
    int unit_price
    int quantity
    int shipping_fee
    varchar delivery_method "PIN|ONSITE|SHIPPING|OTHER"
    int total_amount
    int points_used
    varchar provider_idempotency_key UK
    varchar provider_order_id UK
    varchar provider_payment_key
    char idempotency_key "논리 참조"
    char request_fingerprint
    varchar status "REQUESTED|UNKNOWN|SUCCEEDED|FAILED|REVIEW_REQUIRED|CANCELLED"
    datetime unknown_since
    datetime created_at
    datetime updated_at
  }

  ORDER {
    bigint id PK
    bigint payment_id FK,UK
    bigint listing_id FK,UK
    bigint buyer_id FK
    bigint agent_id FK,UK
    int price
    int quantity
    int shipping_fee
    int total_amount
    varchar delivery_method "PIN|ONSITE|SHIPPING|OTHER"
    varchar status "PAID|TICKET_SENT|CONFIRMED|REFUND_PENDING|CANCELLED|DISPUTED|REFUNDED"
    int version
    datetime created_at
    datetime updated_at
  }

  SETTLEMENT {
    bigint id PK
    bigint order_id FK,UK
    bigint seller_id FK
    bigint linked_account_id FK
    int amount
    char provider_request_id UK
    varchar institution_tx_id UK
    varchar provider_transaction_id
    datetime provider_request_started_at
    varchar failure_code
    varchar status "REQUESTED|UNKNOWN|SUCCEEDED|FAILED|REVIEW_REQUIRED"
    datetime created_at
    datetime updated_at
  }

  REFUND {
    bigint id PK
    bigint order_id FK,UK
    bigint payment_id FK,UK
    int amount
    varchar cause "SELLER_CANCEL|DISPUTE_BUYER_WON|APPROVAL_COMPENSATION"
    varchar provider_idempotency_key UK
    varchar provider_cancel_key
    varchar status "REQUESTED|UNKNOWN|SUCCEEDED|FAILED|REVIEW_REQUIRED"
    datetime created_at
    datetime updated_at
  }

  FINANCIAL_OPERATION {
    bigint id PK
    varchar owner_type "LINKED_ACCOUNT|SETTLEMENT"
    bigint owner_id
    varchar operation_type "ACCOUNT_AUTH_OPEN|ACCOUNT_AUTH_CHECK|ACCOUNT_TRANSFER|HISTORY_LOOKUP"
    bigint parent_operation_id FK
    char provider_request_id UK
    varchar institution_tx_id UK
    varchar provider_transaction_id
    datetime request_started_at
    varchar status "PREPARED|STARTED|UNKNOWN|SUCCEEDED|FAILED|REVIEW_REQUIRED"
    datetime created_at
    datetime updated_at
  }

  NOTIFICATION {
    bigint id PK
    bigint user_id FK
    varchar type
    bigint ref_id
    varchar title
    varchar body
    datetime read_at
    datetime created_at
  }

  PRICE_OFFER {
    bigint id PK
    bigint listing_id FK
    bigint buyer_id FK
    int offered_price
    varchar status "PENDING|ACCEPTED|PAID|REJECTED|WITHDRAWN|EXPIRED"
    datetime expires_at
    datetime created_at
    datetime updated_at
  }

  DISPUTE {
    bigint id PK
    bigint order_id FK
    varchar reason "TICKET_NOT_DELIVERED|TICKET_INFO_MISMATCH|FALSE_ADJACENCY|UNUSABLE_OR_DUPLICATE_TICKET|FALSE_FACE_VALUE|OTHER"
    varchar description
    varchar status "OPEN|RESOLVED"
    varchar resolution "BUYER_WON|SELLER_WON"
    bigint resolved_by FK
    datetime resolved_at
    int version
    datetime created_at
    datetime updated_at
  }

  DISPUTE_EVIDENCE {
    bigint id PK
    bigint dispute_id FK
    varchar file_path
    varchar original_name
    varchar mime_type
    int size
  }

  SELLER_VIOLATION {
    bigint id PK
    bigint seller_id FK
    bigint dispute_id FK,UK
    varchar type "FALSE_ADJACENCY"
    int sequence_no
    datetime suspended_until "영구 정지는 NULL"
    datetime created_at
  }

  IDEMPOTENCY_RECORD {
    char id PK
    bigint owner_user_id FK
    varchar operation
    varchar resource_type
    bigint resource_id
    varchar resource_scope_key
    varchar method
    varchar route_template
    varchar key
    char request_fingerprint
    int response_status
    json response_headers
    json response_body
    datetime created_at
  }

  PHONE_VERIFICATION {
    bigint id PK
    bigint user_id FK
    varchar purpose
    varchar phone_number
    varchar code
    datetime expires_at
    datetime verified_at
    int check_count
    datetime consumed_at
    datetime created_at
  }

  PERFORMANCE_SYNC_RUN {
    bigint id PK
    datetime started_at
    datetime finished_at
    int attempted_count
    int created_count
    int updated_count
    int skipped_count
    boolean budget_exhausted
    json failures
    datetime created_at
  }

  PERFORMANCE_SEAT_ZONE {
    bigint id PK
    bigint performance_id FK
    varchar name "공연 안에서 유일"
    int display_order
    datetime created_at
  }

  CHAT_ROOM {
    bigint id PK
    bigint listing_id FK
    bigint buyer_id FK
    bigint order_id FK
    bigint seller_last_read_message_id
    bigint buyer_last_read_message_id
    datetime created_at
    datetime updated_at
  }

  CHAT_MESSAGE {
    bigint id PK
    bigint room_id FK
    bigint sender_id FK
    varchar type "TEXT|IMAGE"
    varchar text
    datetime created_at
  }

  CHAT_MESSAGE_IMAGE {
    bigint id PK
    bigint message_id FK
    varchar file_path
    varchar original_name
    varchar mime_type
    int size
    datetime created_at
  }

  REVIEW {
    bigint id PK
    bigint order_id FK,UK
    bigint reviewer_id FK
    bigint seller_id FK
    int score
    varchar comment
    datetime created_at
  }

  POINT_TRANSACTION {
    bigint id PK
    bigint user_id FK
    int amount
    varchar reason "PENALTY_COMPENSATION|PURCHASE_REDEMPTION|REDEMPTION_REVERSED"
    bigint ref_id "논리 참조"
    datetime created_at
  }

  CANCELLATION_PENALTY {
    bigint id PK
    bigint order_id FK,UK
    bigint seller_id FK
    int amount
    varchar provider_idempotency_key UK
    varchar provider_payment_key
    varchar status "REQUESTED|UNKNOWN|SUCCEEDED|FAILED|REVIEW_REQUIRED"
    datetime created_at
    datetime updated_at
  }
```

다이어그램의 타입은 도형 제약 때문에 길이를 생략한 요약이다. **정확한 타입·길이·NULL 여부는 §3의 컬럼 카탈로그가 정본이다.** `FINANCIAL_OPERATION`이 소유 엔터티로 향하는 다형 참조는 FK가 없어 다이어그램에 선으로 표현하지 않는다(§1 마지막 문단). 반면 `IDEMPOTENCY_RECORD ||--o{ PAYMENT`는 **FK 없는 논리 참조를 표기용으로 남긴 관계선**이다(`payment.idempotency_key` → `idempotency_record.id`, §4.4). 두 경우의 차이는 표기 규칙 하나다. 대상이 한 엔터티로 고정된 논리 참조는 선으로 그리고, 소유 타입이 런타임에 갈리는 다형 참조는 그리지 않는다.

---

## 3. 컬럼 카탈로그

### 3.1 `user`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 공개 | 회원 식별자 |
| `email` | `VARCHAR(120)` | NOT NULL | — | `ux_user_email` | 본인 | 로그인 식별자. 계정마다 유일하다(`ACC-AUTH-001`·`ACC-AUTH-003`) |
| `password_hash` | `VARCHAR(100)` | NOT NULL | — | — | 비노출 | 솔트를 포함한 단방향 해시. 원문과 해시 모두 어떤 응답에도 나가지 않는다(`ACC-AUTH-002`) |
| `password_changed_at` | `DATETIME(6)` | NULL | — | — | 비노출 | 비밀번호를 재설정한 시각(V30). 재설정한 적이 없으면 NULL. 이보다 먼저 발급된 액세스 토큰의 푸시 구독 등록을 거절하는 근거다(`ACC-AUTH-008`) |
| `nickname` | `VARCHAR(30)` | NOT NULL | — | `ux_user_nickname` | 공개 | 표시 이름 |
| `phone_number` | `VARCHAR(20)` | NULL | — | `ix_user_phone (phone_number)` | 본인 | 휴대전화번호. SMS 보조 알림 수신처(AP-NOTIFY-001). **가입 시 인증을 요구하지 않으므로 NULL을 허용한다**(`ACC-AUTH-001`) |
| `phone_verified_at` | `DATETIME(6)` | NULL | — | `ux_user_phone_verified` — 이 값이 non-null인 행의 `phone_number`에만 걸리는 **유니크 함수 인덱스**(V29) | 본인 | 휴대전화 인증 성공 시각. 인증된 번호는 계정 하나에만 속한다(`ACC-PHONE-001`·`ACC-PHONE-003`) |
| `review_score` | `DECIMAL(3,2)` | NULL, DEFAULT NULL | — | — | 공개 | 리뷰 평균의 캐시(0.00–5.00). **리뷰가 하나도 없으면 NULL이다** — 0.00으로 초기화하면 신규 판매자가 최저 평점으로 보이고 `min_seller_review_score` 비교가 오염된다(`ACC-PROF-001`·`ACC-REV-006`). `min_seller_review_score`를 요구한 에이전트는 NULL 판매자를 불일치로 본다. 제재로 직접 차감하지 않는다(AP-ORDER-006) |
| `encore_vibe_score` | `INT` | NOT NULL, DEFAULT 50 | — | — | 공개 | 0~100으로 클램프되는 누적 점수. 50에서 시작해 리뷰 1건마다 점수 구간별 가감치만큼 증분·차감된다(`ACC-VIBE-001`). `review_score`와 달리 리뷰가 없어도 NULL이 아니라 baseline 50이다 — 애초에 델타 누적 방식이라 "평가 없음"을 별도로 표현할 필요가 없다 |
| `seller_status` | `VARCHAR(30)` | NOT NULL, DEFAULT `'ACTIVE'` | — | — | 공개 | `ACTIVE`·`TEMPORARILY_SUSPENDED`·`PERMANENTLY_SUSPENDED` |
| `sell_suspended_until` | `DATETIME(6)` | NULL | — | `ix_user_suspension (seller_status, sell_suspended_until)` | 본인 | 임시 정지의 종료 시각. 영구 정지와 정상 상태는 NULL |
| `role` | `VARCHAR(20)` | NOT NULL, DEFAULT `'USER'` | — | — | 비노출 | `USER`·`ADMIN`. 로그인 응답의 `role`이 읽는 값이다(`account-api.md` §2). **회원가입은 항상 `USER`를 만들고 `ADMIN`은 이 컬럼을 직접 쓰는 초기 데이터로만 부여한다** — 권한 승격 엔드포인트는 존재하지 않는다(`ACC-AUTH-004`). 2026-09-02 신설, 근거는 `account-api.md` §1.7 |
| `point_balance` | `INT` | NOT NULL, DEFAULT 0 | — | — | 본인 | `point_transaction`(§3.27) 합계의 캐시(2026-09-01 신설, `ESCROW-PT-003`·`ESCROW-PT-005`). `review_score`·`encore_vibe_score`와 같은 패턴 — 원장은 별도 테이블, 여기엔 캐시값만 둔다 |
| `ssafy_user_key` | `VARCHAR(60)` | NULL, DEFAULT NULL | — | — | **비노출** | SSAFY 금융망이 계정 생성 시 발급하는 사용자 키(랜덤 UUID). 1원 인증·예금주 조회의 요청 Header에 필요하다(2026-09-02 신설, `ACC-BANK-002`). **가입 시점에 발급하지 않는다** — 계좌 연결은 판매자만 하고 구매자는 환불이 카드 취소라 계좌가 필요 없으므로, 최초 계좌 연결(`POST /api/linked-accounts`) 시점에 발급받아 채운다. 그때까지 NULL이다. 제공자 식별자이므로 어떤 응답·로그에도 나가지 않는다 |
| `profile_image_key` | `VARCHAR(36)` | NULL, DEFAULT NULL | — | `ux_user_profile_image_key (profile_image_key)` | 공개 | 프로필 사진 조회 키(랜덤 UUID, 2026-09-20 신설, `ACC-PROF-006`). 사진이 없으면 NULL이다. **회원 번호로 사진 주소를 만들지 않기 위한 컬럼이다** — 회원 번호가 연번이라 id 기반 주소는 전체 사진을 순서대로 긁을 수 있다. 교체하면 새 키를 발급하므로 이전 주소는 더는 열리지 않고, 그 덕에 긴 캐시를 안전하게 걸 수 있다. 파일 자체는 DB에 두지 않는다 |
| `version` | `INT` | NOT NULL, DEFAULT 0 | — | — | 본인 | 변경 동시성 토큰. 닉네임 변경이 사용자 변경 경로가 되면서 필요해졌다(`ACC-PROF-002`). `seller_status`·`sell_suspended_until`을 바꾸는 제재 판정·만료 스케줄러는 이 토큰을 요구하지도 증가시키지도 않는다 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 가입 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 갱신 시각 |

로그인 자격증명(`email`·`password_hash`)은 계정 영역이 소유하며 `account-api.md` §1.7이 근거다. `user`에 `version`을 둔 것도 같은 문서의 선언이며, 자동구매 경로는 이 토큰을 읽지도 쓰지도 않는다(`seller_status`는 관리자 판정 트랜잭션과 정지 만료 스케줄러만 바꾼다).

### 3.2 `performance`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 공개 | 공연 식별자 |
| `kopis_id` | `VARCHAR(32)` | NOT NULL | — | `ux_performance_kopis` | 비노출 | KOPIS 공연 ID(예: `PF251017`). 야간 적재의 멱등 키 |
| `title` | `VARCHAR(255)` | NOT NULL | — | `ix_performance_title (title)` | 공개 | 공연명 |
| `genre` | `VARCHAR(50)` | NULL | — | — | 공개 | 장르 |
| `venue_name` | `VARCHAR(255)` | NULL | — | — | 공개 | 공연장명 |
| `cast_names` | `VARCHAR(1000)` | NULL | — | — | 비노출 | KOPIS `prfcast`(출연진) 문자열 그대로. 검색어가 부분 일치로 대조한다(`PERF-BATCH-009`, `SRCH-FLT-009`) |
| `min_age_months` | `INT` | NULL | — | — | 비노출 | KOPIS `prfage`(관람연령)를 개월로 푼 값(`만 7세 이상` → 84, `전체 관람가` → 0). 못 풀면 NULL. 관람연령 필터가 대조한다(`PERF-BATCH-009`, `SRCH-FLT-013`) |
| `poster_url` | `VARCHAR(512)` | NULL | — | — | 공개 | 포스터 URL |
| `starts_on` | `DATE` | NOT NULL | — | — | 공개 | 공연 시작일 |
| `ends_on` | `DATE` | NOT NULL | — | — | 공개 | 공연 종료일 |
| `seat_scale` | `INT` | NULL | — | — | 공개 | KOPIS `seatscale`(공연장 총 객석수) **참고값**. KOPIS가 주지 않으면 NULL이다. **좌석 선택·잔여좌석·연석 판정의 근거로 쓰지 않는다** — 총 객석수 하나로는 좌석을 특정할 수 없고, 층·구역·열·좌석번호는 전부 판매자 입력이다(`PERF-VERIFY-002`). 적재 대상 필드 집합에 포함된다(`PERF-BATCH-009`) |
| `seat_grade_parsed` | `BOOLEAN` | NOT NULL, DEFAULT FALSE | — | — | 공개 | `pcseguidance` 파싱 성공 여부. TRUE면 `seat_grade_prices`에 쌍이 1개 이상, FALSE면 정확히 `{}`이며 두 값은 항상 같은 트랜잭션에서 함께 갱신한다. 적재가 안 된 공연과 적재는 됐으나 파싱에 실패한 공연을 구분하기 위한 명시적 불리언이다(`PERF-PRICE-003`) |
| `seat_grade_prices` | `JSON` | NOT NULL, DEFAULT (`'{}'`) | — | — | 공개 | `pcseguidance` 파싱 결과인 `{등급: 장당 정가}` 맵. 매물 등록 시 `face_value` 자동 입력에 쓰고 파싱 실패면 `{}`로 두어 판매자 직접 입력을 받는다(설계 §4) |
| `last_synced_at` | `DATETIME(6)` | NULL | — | — | 비노출 | 마지막 KOPIS 적재 시각 |
| `synopsis` | `TEXT` | NULL | — | — | 비노출 | 소개 이미지 전사본에서 잘라내거나 골라낸 줄거리·작품 소개·아티스트 소개·곡목 원문(`PERF-SYNOP-001`). 모델이 쓴 문장은 들어가지 않는다. 검토된 데이터 마이그레이션으로만 쓴다(`PERF-SYNOP-002`) |
| `synopsis_embedding` | `BLOB` | NULL | — | — | 비노출 | 제목·장르·줄거리를 이은 텍스트의 임베딩. float32 little-endian 배열. 애플리케이션이 만든다(`PERF-SYNOP-003`). 주제 검색 후보 순위에 쓴다(`SRCH-BOT-022`) |
| `synopsis_embedding_model` | `VARCHAR(64)` | NULL | — | — | 비노출 | 그 임베딩을 만든 모델명. 설정된 모델과 다르면 검색이 이 벡터를 쓰지 않는다 |
| `style_tag` | `VARCHAR(10)` | NULL | — | `트로트` \| `발라드` \| `록·밴드` \| `힙합` \| `재즈` \| `아이돌` \| `인디·포크` | 비노출 | 대중음악 공연의 음악 스타일. 가수·밴드로 판정해 데이터 마이그레이션이 넣고 모르면 NULL. 주제어에 스타일이 있으면 이 값이 붙은 공연이 주제 후보가 된다(`SRCH-BOT-022`) |
| `synopsis_kind` | `VARCHAR(10)` | NOT NULL | `'STORY'` | `STORY` \| `INTRO` | 비노출 | `synopsis`가 이야기를 옮긴 것(`STORY`)인지 소개 이미지의 홍보·안내 문구인지(`INTRO`). 주제 후보를 두 묶음으로 따로 뽑는 데 쓴다(`PERF-SYNOP-001`, `SRCH-BOT-022`) |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 생성 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 갱신 시각 |

**임베딩 두 컬럼은 함께 채워지거나 함께 비어 있다.** `synopsis_embedding`·`synopsis_embedding_model`은 둘 다 NULL이거나 둘 다 NULL이 아니며 한 트랜잭션에서 쓰고, `synopsis`가 NULL이면 음악 공연(대중음악·클래식·국악)만 제목·장르·출연진으로 만든 임베딩을 가질 수 있다(§4.5, `PERF-SYNOP-003`). `synopsis`만 있고 임베딩이 없는 상태는 정상이다 — 마이그레이션이 줄거리를 넣은 직후이며 `PERF-SYNOP-003`이 채운다. 줄거리는 API에 노출하지 않는다. 쓰는 곳은 챗봇 주제 해석 하나다.

**`seat_scale`은 누락을 메운 것이지 새 결정이 아니다.** 요구사항이 이미 이 값을 저장하도록 정해 두었는데(`PERF-BATCH-009`의 적재 필드 집합, `PERF-VERIFY-002`의 "참고값으로만 저장하며") 이 카탈로그에만 빠져 있었다. 그 사이 `performance-catalog-api.md` §2는 `seatScale`을 응답 필드로 명세했으므로, 컬럼이 없으면 그 계약을 구현할 방법이 없었다. 요구사항이 규범 원본이고 ERD는 그 파생이므로 ERD를 맞춘다.

### 3.3 `performance_session`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 공개 | 회차 식별자 |
| `performance_id` | `BIGINT` | NOT NULL | FK → `performance.id` | `ux_session_performance_starts` | 공개 | 소속 공연 |
| `starts_at` | `DATETIME(6)` | NOT NULL | — | `ux_session_performance_starts (performance_id, starts_at)` | 공개 | 회차 시작 시각. 판매자가 입력하며 같은 값이 있으면 재사용한다. 자동확정 기준(`starts_at + 24h`)과 에이전트 만료 상한(공연 마지막 회차)의 원본 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 생성 시각 |

### 3.4 `linked_account`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 계좌 식별자 |
| `user_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ux_linked_account_user_no` | 본인 | 계좌 소유자(판매자 정산 수취 전용 — 환불은 토스페이먼츠 카드 취소이므로 구매자는 계좌 연결이 불필요하다) |
| `bank_code` | `VARCHAR(3)` | NOT NULL | — | — | 본인 | 금융망 은행 코드. 길이 3은 제공자 명세가 명시한 값이다(예금주 조회 응답 `bankCode` String 3, 2026-09-02 확인). 값은 사용자 입력이 아니라 예금주 조회 응답에서 받는다 |
| `account_no` | `VARCHAR(16)` | NOT NULL | — | `ux_linked_account_user_no (user_id, account_no)` | 본인(마스킹) | 계좌번호. 길이 16은 제공자 명세가 명시한 값이다(`accountNo` String 16, 2026-09-02 확인) |
| `holder_name` | `VARCHAR(60)` | NOT NULL | — | — | 본인 | 예금주명. **사용자 입력이 아니라 예금주 조회(`inquireDemandDepositAccountHolderName`) 응답 `userName`(제공자 길이 50)을 저장한다**(`AC-ACC-BANK-002`). 1원 송금·검증 응답에는 예금주명이 없다 |
| `verified_at` | `DATETIME(6)` | NULL | — | `ix_linked_account_verified (user_id, verified_at)` | 본인 | 1원 인증(`openAccountAuth` → `checkAuthCode`) 완료 시각. **NULL이면 정산 이체 대상이 아니다**(환불은 토스페이먼츠 카드 취소이므로 이 컬럼과 무관하다) |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 생성 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 갱신 시각 |

1원 인증의 `authText`는 서비스 상수이고 `authCode`는 사용자 입력값이므로 저장하지 않는다. `openAccountAuth`·`checkAuthCode`·예금주 조회의 요청 Header는 **판매자 본인의** `user.ssafy_user_key`를 쓴다(§3.1). 플랫폼 계정 키는 출금 계좌가 플랫폼인 정산 이체·정산 대사 조회에만 쓴다(§5). 인증 호출의 durable 마커는 `financial_operation(owner_type = LINKED_ACCOUNT, operation_type = ACCOUNT_AUTH_OPEN | ACCOUNT_AUTH_CHECK)`에 남는다. 계좌는 인증 후 값이 바뀌지 않고 연결·해지만 있으므로 `version`을 두지 않는다.

### 3.5 `payment_method`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 결제수단 식별자 |
| `user_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_payment_method_user (user_id, status)` | 본인 | 소유 구매자 |
| `billing_key` | `VARCHAR(200)` | NULL | — | `ux_payment_method_billing_key` | **비노출** | 토스페이먼츠 빌링키(`billingKey`, 결제수단당 1회 발급). 등록 마커 커밋 시점에는 NULL이고 등록 성공 시 기록한다. 어떤 사용자 응답에도 나가지 않는다(`docs/integrations/toss-payments-contract.md`) |
| `issuer_code` | `VARCHAR(20)` | NOT NULL | — | — | 본인 | 카드사 코드. **제공자가 준 값이다** — 토스 빌링 응답 `card.issuerCode`를 그대로 보관한다(`41`·`11`). 허용값의 정본은 토스 기관 코드 문서이며 우리가 정하지 않는다. **숫자로 단정하지 않는다** — 우리카드(우리 매입)는 `W1`이다. 등록 확정 전과 발급 거절 행은 `UNKNOWN` |
| `card_type` | `VARCHAR(10)` | NULL | — | — | 본인 | 카드 종류. 토스 응답 `card.cardType`을 그대로 보관한다(`신용`·`체크`·`기프트`). **한글 그대로 저장한다** — 영문 enum으로 옮기면 그 매핑이 또 하나의 규칙이 되고 제공자가 값을 늘리면 먼저 깨진다. 화면 표기도 같은 낱말이라 옮길 이유가 없다. 확정 전에는 NULL |
| `masked_number` | `VARCHAR(16)` | NOT NULL | — | — | 본인 | 마스킹 카드번호(예: `100576******8098`). 전체 카드번호와 CVC는 저장하지 않는다 |
| `alias` | `VARCHAR(30)` | NOT NULL | — | — | 본인 | 사용자 지정 별칭 |
| `provider_idempotency_key` | `VARCHAR(80)` | NULL | — | `ux_payment_method_provider_idem` | 비노출 | 빌링키 발급 호출마다 보내는 `Idempotency-Key`. 등록 트랜잭션에서 커밋하고 재시도는 항상 같은 값을 재사용한다 |
| `status` | `VARCHAR(30)` | NOT NULL, DEFAULT `'ACTIVE'` | — | — | 본인 | `ACTIVE`·`REVOKED` |
| `revocation_requested_at` | `DATETIME(6)` | NULL | — | `ix_payment_method_revocation (revocation_requested_at)` | 본인 | 해지 요청 시각. `PAYMENT_PENDING` 에이전트 때문에 해지를 지연할 때 기록하며, 이 값이 남아 있어 서버 재시작 후에도 지연 해지가 이어진다(AP-REG-008) |
| `version` | `INT` | NOT NULL, DEFAULT 0 | — | — | 본인 | 변경 동시성 토큰 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 등록 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 갱신 시각 |

**선택 가능 불변식**: 에이전트가 참조할 수 있는 결제수단은 `status = 'ACTIVE' AND billing_key IS NOT NULL AND revocation_requested_at IS NULL`뿐이다. 마지막 조건은 지연 해지(`revocation = DEFERRED`) 중인 결제수단을 새 에이전트가 고르지 못하게 막는 용도다(API §2.1, 요구사항 §11.2와 동일한 조건).

`payment_method` 행이 생기는 순서는 이렇다. 먼저 `provider_idempotency_key`를 커밋할 자리가 필요해서 `billing_key`가 NULL인 채로 행이 먼저 생성된다. 빌링키 발급이 확정되면 그때 `billing_key` 값이 채워진다. 등록이 명확히 실패하면 그 행을 지우지 않고 `REVOKED`로 남겨 감사 흔적을 유지한다. 요구사항 §3의 상태 집합에 없는 새 중간 상태를 만들지 않으려고 이렇게 설계했다.

이 순서 때문에 `status = 'ACTIVE' AND billing_key IS NULL`인 **등록 확정 전 창구간**이 실제로 존재한다. 이 구간의 결제수단은 아직 선택할 수 없다(§5.7).

**카드에 관한 사실은 전부 제공자에게서 온다.** `issuer_code`·`card_type`·`masked_number` 셋 다 빌링키 발급 응답의 `card` 객체에서 받아 확정 시점에 덮어쓴다. 예전에는 `issuer_code`를 등록 요청 본문으로 받아 길이만 검사하고 저장했는데, 카드번호를 검증한 제공자가 정확한 값을 주는데도 사용자의 자기 신고를 믿는 구조였다 — 신한카드를 등록하며 `KB`라고 적으면 영구히 국민카드로 표시되고 바로잡을 경로가 없었다.

토스페이먼츠 빌링키 발급은 호출 한 번으로 끝난다(`docs/integrations/toss-payments-contract.md`). 그래서 SSAFY 시절의 "서비스 생성 → 구독 등록" 2단계 작업, 그 유실 시 복구 경로, `financial_operation` 마커까지 전부 필요 없어졌다. 유실된 응답은 `Idempotency-Key` 재시도만으로 결정적으로 복구된다.

### 3.6 `listing`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 공개 | 매물 식별자 |
| `seller_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_listing_seller (seller_id, status)` | 공개 | 판매자 |
| `session_id` | `BIGINT` | NOT NULL | FK → `performance_session.id` | `ix_listing_match (session_id, status, quantity)` | 공개 | 회차. 공연 축은 회차를 통해 결정된다 |
| `type` | `VARCHAR(20)` | NOT NULL | — | — | 공개 | `NORMAL`·`DUTCH` |
| `quantity` | `INT` | NOT NULL | — | `ix_listing_match` | 공개 | 매수. 부분 구매가 없으므로 매칭에서 정확히 일치해야 한다(AP-MATCH-007) |
| `seat_type` | `VARCHAR(20)` | NOT NULL | — | — | 공개 | `RESERVED`·`STANDING` |
| `seat_grade` | `VARCHAR(30)` | NOT NULL | — | — | 공개 | 좌석등급 |
| `floor` | `INT` | NULL | — | — | 공개 | 층. `RESERVED`는 필수, `STANDING`은 NULL. 판매자 값이 NULL이면 층 조건을 요구한 에이전트와 불일치다(AP-MATCH-006) |
| `zone` | `VARCHAR(30)` | NULL | — | — | 공개 | 구역. 공연장에 구역 체계가 있을 때만 입력한다. 검색 필터(`SRCH-FLT-008`)와 에이전트 조건(`agent.zones`)이 이 문자열과 정확히 일치로 대조한다. **쉼표는 넣을 수 없다**(`LIST-REG-004`) — 에이전트 구역 조건의 구분자라 쉼표가 든 값은 어떤 구매자도 지목할 수 없다. 그 밖의 글자는 제한하지 않는다 |
| `row_no` | `VARCHAR(20)` | NULL | — | — | 공개 | 열. `RESERVED` 필수, `STANDING` NULL. 공연장 표기가 숫자가 아닐 수 있어 문자열이다 |
| `row_no_num` | `INT` | NULL, GENERATED STORED | — | `ix_listing_row_no_num` | 공개 | `row_no`가 **순수 숫자일 때만** 그 정수, 아니면 NULL. 저장 정본은 어디까지나 `row_no`이고 이 컬럼은 범위 비교 전용 파생값이다 — `가`열·`A`열 사이에 대소가 없어 문자열로는 범위를 판정할 수 없기 때문이다(`AP-MATCH-005`). 표시는 항상 판매자 표기 `row_no`를 쓴다 |
| `entry_no` | `JSON` | NULL | — | — | 공개 | `STANDING` 입장번호 배열(길이 = `quantity`). `RESERVED`는 NULL |
| `seat_numbers` | `JSON` | NULL | — | — | 공개 | `RESERVED` 좌석번호 배열(길이 = `quantity`, 중복 금지). `STANDING`은 NULL |
| `seller_attested_adjacent` | `BOOLEAN` | NOT NULL, DEFAULT FALSE | — | — | 공개 | 판매자의 실제 연석 보증. `RESERVED` 2매 이상에만 TRUE가 될 수 있다 |
| `delivery` | `JSON` | NOT NULL | — | — | 공개 | 판매자 허용 거래방식 배열(최소 1개). 값은 `PIN`·`ONSITE`·`SHIPPING`·`OTHER` |
| `price` | `INT` | NULL | — | — | 공개 | 일반매물 장당 공개가. `DUTCH`는 NULL이고 단가를 항상 계산한다 |
| `face_value` | `INT` | NOT NULL | — | — | 공개 | 장당 정가. 등록 시 `price <= face_value` 검증의 기준이며 등록 당시 값을 보존한다 |
| `negotiable` | `BOOLEAN` | NOT NULL, DEFAULT FALSE | — | — | 공개 | 가격제안 가능 여부(`NORMAL`만 TRUE 가능) |
| `description` | `VARCHAR(1000)` | NULL | — | — | 공개 | 판매자 설명 |
| `status` | `VARCHAR(30)` | NOT NULL, DEFAULT `'AVAILABLE'` | — | `ix_listing_recovery`, `ix_listing_match` | 공개 | `AVAILABLE`·`RESERVED`·`PAYMENT_PENDING`·`SUSPENDED_BY_POLICY`·`SOLD` |
| `reserved_buyer_id` | `BIGINT` | NULL | FK → `user.id` | — | 본인 | 가격제안 수락으로 10분 예약된 구매자 |
| `reserved_until` | `DATETIME(6)` | NULL | — | `ix_listing_reservation (status, reserved_until)` | 본인 | 예약 만료 시각. 만료 스케줄러가 `AVAILABLE`로 복귀시키고 매칭을 재실행한다 |
| `deleted_at` | `DATETIME(6)` | NULL, DEFAULT NULL | — | `ix_listing_match`, `ix_listing_recovery` | 공개 | **소프트 삭제(숨김) 시각.** 판매자의 `POST /api/listings/{listingId}/hide`, `DELETE /api/listings/{listingId}`(영구 삭제), 회차 경과 비활성 스케줄러가 이 컬럼에 시각을 쓴다. `listing.status`는 비활성 직전 값 그대로 남는다 — `SUSPENDED_BY_POLICY`는 "정책 위반으로 정지됨"을 뜻하므로 판매자가 스스로 내린 매물과 회차가 지난 매물에 쓰지 않는다(`LIST-STATE-003`·`LIST-STATE-008`). **모든 읽기 경로가 `deleted_at IS NULL`을 함께 확인한다** — 검색 결과와 옵션 집계(`SRCH-FLT-006`), 매물 상세, 매칭 후보 선별(`AP-MATCH-004`), 수동 구매(`ESCROW-BUY-001`)다. 판매자 본인 목록(`GET /api/listings/mine`)은 예외로 보여 주되, `permanently_deleted_at`이 non-null인 행은 이 목록에서도 뺀다. `POST /api/listings/{listingId}/reactivate`가 NULL로 되돌리는 경로이며, `permanently_deleted_at`이 non-null이면 이 경로도 통하지 않는다 |
| `permanently_deleted_at` | `DATETIME(6)` | NULL, DEFAULT NULL | — | — | 비노출(판매자 본인 목록에서도 제외되므로 노출할 응답 자체가 없다) | **영구 삭제 표시.** `DELETE /api/listings/{listingId}`(`LIST-STATE-009`)가 `deleted_at`과 함께 이 컬럼에 시각을 쓴다. non-null이면 `reactivate`가 항상 409이고 `GET /api/listings/mine`에도 나타나지 않는다 — 사용자 체감상 완전 삭제와 구별되지 않지만 행 자체는 물리적으로 남아있다(이 시스템은 어떤 비즈니스 데이터도 물리 삭제하지 않는다) |
| `version` | `INT` | NOT NULL, DEFAULT 0 | — | — | 공개 | 변경 동시성 토큰 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | `ix_listing_recovery` | 공개 | 등록 시각. 에이전트·복구 스캔 매칭의 매물 우선순위 축(AP-MATCH-003) |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 갱신 시각 |

`entry_no`를 JSON 배열로 둔 근거: 설계 §6·§7.1은 스탠딩에 **매수만큼의 입장번호**를 요구하고, 같은 절은 "`row_no`와 `entry_no`는 별도 컬럼"이라며 좌석유형에 따라 한 컬럼의 의미가 바뀌는 설계를 금지한다. 따라서 `seat_numbers`는 지정석 좌석번호 전용, `entry_no`는 스탠딩 입장번호 전용으로 분리한다. `min_front_number`·`max_front_number`는 `RESERVED`에서 `seat_numbers`, `STANDING`에서 `entry_no`의 **모든 번호**와 비교한다. 배열의 번호가 하나라도 범위를 벗어나면 불일치이며, 최솟값만 보지 않는다(AP-MATCH-005, `SRCH-FLT-007`). 하한은 에이전트에만 있다 — 검색 필터는 `SRCH-FLT-001`의 닫힌 집합이라 축을 늘리지 않는다.

### 3.7 `listing_dutch`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `listing_id` | `BIGINT` | NOT NULL | PK, FK → `listing.id` | PK가 1:1을 보장 | 공개 | 소유 매물. 공유 기본키로 더치 파라미터를 1:1로 붙인다 |
| `start_price` | `INT` | NOT NULL | — | — | 공개 | 시작가. `start_price <= listing.face_value` |
| `floor_price` | `INT` | NOT NULL | — | — | 공개 | 최저가 |
| `step_amount` | `INT` | NOT NULL | — | — | 공개 | 하락폭 |
| `step_interval_sec` | `INT` | NOT NULL | — | — | 공개 | 하락 간격(초). 1 이상. `V83`에서 분(`step_interval_min`)을 ×60으로 옮겼다 |
| `started_at` | `DATETIME(6)` | NOT NULL | — | `ix_dutch_started (started_at)` | 공개 | 하락 기준 시각. 현재가 = `max(floor_price, start_price - step_amount × ⌊(now - started_at)/step_interval_sec⌋)` |

가격 갱신 UPDATE와 가격 변동 이력 테이블은 만들지 않는다. 수식이 곧 이력이다(설계 §2.1).

### 3.8 `agent`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | `ix_agent_candidate` | 본인 | 에이전트 식별자. 같은 `created_at`일 때의 우선순위 결정 축 |
| `user_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_agent_user (user_id, status)` | 본인 | 구매자 |
| `payment_method_id` | `BIGINT` | NOT NULL | FK → `payment_method.id` | `ix_agent_payment_method (payment_method_id, status)` | 본인 | 사용할 자동결제 카드 하나. 해지 시 이 인덱스로 종료 대상 `ACTIVE` 에이전트를 찾는다 |
| `source_agent_id` | `BIGINT` | NULL | FK → `agent.id` | `ux_agent_source (source_agent_id)` | 본인 | 재생성의 원본. 직접 등록한 에이전트는 NULL이다. **유니크라 원본 하나당 재생성이 한 번으로 강제된다**(`AP-REG-007`) |
| `performance_id` | `BIGINT` | NOT NULL | FK → `performance.id` | `ix_agent_candidate` | 본인 | 공연 조건(필수) |
| `session_id` | `BIGINT` | NULL | FK → `performance_session.id` | `ix_agent_candidate` | 본인 | 회차 조건. NULL이면 전 회차 허용 |
| `max_unit_price` | `INT` | NOT NULL | — | `ix_agent_candidate` | 본인 | 장당 최대가격. `max_unit_price >= 체결 단가`만 후보다 |
| `quantity` | `INT` | NOT NULL | — | `ix_agent_candidate` | 본인 | 매수. 정확히 일치해야 한다 |
| `seat_type` | `VARCHAR(20)` | NULL | — | — | 본인 | 좌석유형 조건. NULL이면 둘 다 허용 |
| `seat_grades` | `JSON` | NOT NULL, DEFAULT (`'[]'`) | — | — | 본인 | 좌석등급 복수 조건. `[]`는 제한 없음 |
| `min_floor` | `INT` | NULL | — | — | 본인 | 층 하한. NULL이면 제한 없음. `seat_type = RESERVED`일 때만 입력 가능하고 `-10`에서 `99` 사이여야 하며(`listing.floor`와 같은 범위) `max_floor`가 있으면 그 값 이하여야 한다. **후보 목록에 매이지 않는다** — 매물이 하나도 없는 공연에도 걸 수 있고, 없는 층이면 안 잡힐 뿐이다(`AP-REG-009`) |
| `max_floor` | `INT` | NULL | — | — | 본인 | 층 상한. 나머지 규칙은 `min_floor`와 같다 |
| `zones` | `JSON` | NOT NULL, DEFAULT (`'[]'`) | — | — | 본인 | 구역 복수 조건. `[]`는 제한 없음. `listing.zone` 문자열과 정확히 일치할 때만 통과하며 `zone`이 NULL인 매물은 불일치다. 후보는 그 공연의 매물에서 집계한다(`AP-REG-009`) |
| `min_row_no` | `INT` | NULL | — | — | 본인 | 열 하한. NULL이면 제한 없음. `seat_type = RESERVED`일 때만 입력 가능하고 `max_row_no`가 있으면 그 값 이하여야 한다. **`listing.row_no_num`과 비교하므로 숫자로 적힌 열에만 걸린다**(`AP-MATCH-005`) |
| `max_row_no` | `INT` | NULL | — | — | 본인 | 열 상한. 나머지 규칙은 `min_row_no`와 같다 |
| `min_front_number` | `INT` | NULL | — | — | 본인 | 앞번호 하한. NULL이면 제한 없음. 좌석유형을 선택했을 때만 입력 가능하고 `max_front_number`가 있으면 그 값 이하여야 한다 |
| `max_front_number` | `INT` | NULL | — | — | 본인 | 앞번호 상한. NULL이면 제한 없음. 좌석유형을 선택했을 때만 입력 가능 |
| `adjacent_only` | `BOOLEAN` | NOT NULL, DEFAULT FALSE | — | — | 본인 | 연석 조건. FALSE는 제한 없음. TRUE는 `RESERVED` 2매 이상에서만 설정 가능하고 `seller_attested_adjacent = TRUE` 매물만 후보로 삼는다 |
| `delivery_methods` | `JSON` | NOT NULL, DEFAULT (`'[]'`) | — | — | 본인 | 허용 거래방식 복수 조건. `[]`는 네 방식 전부 허용 |
| `min_seller_review_score` | `DECIMAL(3,2)` | NULL | — | — | 본인 | 판매자 최소평점. NULL이면 제한 없음 |
| `expires_at` | `DATETIME(6)` | NOT NULL | — | `ix_agent_expiry (status, expires_at)` | 본인 | 만료 시각. 현재부터 최대 24시간이며 공연 마지막 회차 시작시각을 넘지 못한다 |
| `status` | `VARCHAR(30)` | NOT NULL, DEFAULT `'ACTIVE'` | — | `ix_agent_candidate`, `ix_agent_expiry` | 본인 | `ACTIVE`·`PAYMENT_PENDING`·`DONE`·`PAYMENT_FAILED`·`PAYMENT_METHOD_INVALID`·`CANCELLED`·`EXPIRED` |
| `version` | `INT` | NOT NULL, DEFAULT 0 | — | — | 본인 | 변경 동시성 토큰 |
| `hidden_at` | `DATETIME(6)` | NULL | — | — | 비노출 | 소유자가 목록에서 숨긴 시각(`AP-REG-011`). NULL이면 목록에 보인다. 종결 상태에서만 채워지고 한 번 채우면 바뀌지 않는다. 상태가 아니라 표시 값이라 `version`·`updated_at`을 건드리지 않고, 상세 조회·재생성 판정(`ux_agent_source`)은 이 값을 보지 않는다 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | `ix_agent_candidate` | 본인 | 우선순위 축. **수정·연장 시 현재 시각으로 갱신해 대기열 뒤로 이동한다**(AP-REG-004) |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 갱신 시각 |

`session_id`는 `performance_id`에 속한 회차여야 하며 애플리케이션이 검증한다. 인덱스 대상 스칼라 조건은 타입 컬럼이고 복수 선택 세 개만 JSON 배열이다(동결된 canonical agent schema).

**2026-09-26 개정: `hidden_at`을 추가했다(`AP-REG-011`, V78).** 끝난 자동구매가 목록에 끝없이 쌓여 소유자가 지울 수 있게 한 것이다. 행을 지우지 않는 이유는 `payment.agent_id`·`order.agent_id`·`agent.source_agent_id`가 이 행을 참조하기 때문이고, 새 상태를 만들지 않은 이유는 숨김이 전이가 아니라 소유자의 표시 값이기 때문이다 — `listing.deleted_at`·`chat_room.buyer_hidden_at`과 같은 소프트 숨김 관용구다. 목록 질의는 `ix_agent_user`로 좁힌 뒤의 NULL 여부만 보므로 별도 인덱스를 두지 않는다. 되돌리는 경로는 없다.

### 3.9 `payment`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 결제 식별자 |
| `listing_id` | `BIGINT` | NOT NULL | FK → `listing.id` | `ix_payment_listing (listing_id, status)` | 본인 | 대상 매물 |
| `agent_id` | `BIGINT` | NULL | FK → `agent.id` | `ux_payment_agent` | 본인 | 자동구매 에이전트. 수동·가격제안 결제는 NULL이고, non-null 값은 유일하다 |
| `buyer_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_payment_buyer (buyer_id, created_at)` | 본인 | 구매자 |
| `payment_method_id` | `BIGINT` | NULL | FK → `payment_method.id` | `ix_payment_method_open (payment_method_id, status)` | 본인 | **청구한 등록 카드.** 자동구매뿐 아니라 수동구매·제안가 결제가 등록해 둔 결제수단을 지목한 경우에도 채운다(AP-PAY-010). 위젯이 발급한 키로 낸 결제와 포인트로 총액을 다 낸 결제는 NULL이다. **자동구매 여부의 판별자가 아니다 — 그건 `agent_id`다**(AP-PAY-010, `TRACE-AP-PAY-010`) |
| `unit_price` | `INT` | NOT NULL | — | — | 본인 | 체결 시각의 장당 단가 스냅샷. 더치 하락은 이 값을 바꾸지 않는다 |
| `quantity` | `INT` | NOT NULL | — | — | 본인 | 매수 스냅샷 |
| `shipping_fee` | `INT` | NOT NULL | — | — | 본인 | `SHIPPING`이면 3,000, 그 외 0 |
| `delivery_method` | `VARCHAR(20)` | NULL | — | — | 비노출 | 선점할 때 정해진 거래방식 스냅샷(`ESCROW-AMT-001`). 수동구매·제안가 결제는 구매자가 고른 값, 자동구매는 서버가 고른 값이다. 주문은 이 값을 그대로 쓴다. V27 전에 만든 결제만 NULL이다 |
| `total_amount` | `INT` | NOT NULL | — | — | 본인 | `unit_price × quantity + shipping_fee`. 카드 승인 요청 금액은 `total_amount - points_used`다(대사 축의 금액은 여전히 `total_amount` — 카드로 얼마를 냈는지가 아니라 매물 값 전체를 기준으로 삼는다) |
| `points_used` | `INT` | NOT NULL, DEFAULT 0 | — | — | 본인 | 결제 시 사용한 포인트(2026-09-01 신설, `ESCROW-PT-005`). `0 <= points_used <= total_amount`. 이 값만큼 `point_transaction`(`PURCHASE_REDEMPTION`)이 함께 커밋되고, 환불 시 같은 값만큼 복원(`REDEMPTION_REVERSED`)한다. `total_amount`와 같으면 토스 승인 호출 자체가 없다 |
| `provider_idempotency_key` | `VARCHAR(80)` | NULL | — | `ux_payment_provider_idem` | 비노출 | GETIT이 채번해 토스페이먼츠 호출마다 `Idempotency-Key` 헤더로 보내는 값. 선점 트랜잭션에서 커밋하고 이후 재시도·재시작은 항상 같은 값을 재사용한다 — 이 값이 토스페이먼츠 쪽 진짜 멱등성과 맞물려 이중 승인을 막는다(`docs/integrations/toss-payments-contract.md`) |
| `provider_order_id` | `VARCHAR(64)` | NOT NULL | — | `ux_payment_provider_order` | 비노출 | GETIT이 채번해 `orderId`로 토스페이먼츠에 보내는 값(`GET /v1/payments/orders/{orderId}` 조회의 조회 키이기도 하다) |
| `provider_payment_key` | `VARCHAR(200)` | NULL | — | — | 비노출 | 토스페이먼츠 `paymentKey`. 응답을 받는 순간 기록하며, 이 값이 곧 환불(`POST /v1/payments/{paymentKey}/cancel`) 호출의 대상 식별자다. 관리자 대사로 `SUCCEEDED`를 확정한 결제는 NULL로 남고, 환불 실행이 `provider_order_id`로 주문 조회해 찾은 값을 채운다(한 번 채우면 덮어쓰지 않는다) |
| `idempotency_key` | `CHAR(36)` | NULL | 논리 참조(`idempotency_record.id`, **FK 제약 없음**) | `ix_payment_idem (idempotency_key)` | 비노출 | **원문 HTTP 헤더 값이 아니다.** 요청을 보호한 멱등 레코드의 내부 식별자를 담는다(GETIT 자신의 API 계층 멱등성 — `provider_idempotency_key`와는 다른 계층이다). FK 제약을 두지 않는 이유는 `ix_idempotency_created`로 보관 기간이 지난 `idempotency_record` 행을 삭제할 때 `RESTRICT`가 정리를 영구히 막지 않게 하기 위해서다(§4.4). 매칭 서비스가 시작한 자동구매 결제는 HTTP 요청이 없으므로 NULL |
| `request_fingerprint` | `CHAR(64)` | NULL | — | — | 비노출 | 결제 요청 payload의 SHA-256. 멱등 레코드 정리 후에도 결제 행 단독으로 같은 요청을 판별하기 위해 보존한다 |
| `status` | `VARCHAR(30)` | NOT NULL, DEFAULT `'REQUESTED'` | — | `ix_payment_recovery` | 본인 | `REQUESTED`·`UNKNOWN`·`SUCCEEDED`·`FAILED`·`REVIEW_REQUIRED`·`CANCELLED` |
| `unknown_since` | `DATETIME(6)` | NULL | — | `ix_payment_recovery` | 비노출 | `UNKNOWN` 진입 시각. `provider_idempotency_key` 재시도와 `GET /v1/payments/orders/{orderId}` 조회로도 판별이 안 된 극히 드문 경우에만 도달하며, 그 경우 즉시 `REVIEW_REQUIRED`로 넘긴다(폴링 일정 없음) |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 선점 트랜잭션 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | `ix_payment_recovery` | 비노출 | 갱신 시각 |

**직렬화 불변식**: 같은 `payment_method_id`에 `REQUESTED` 또는 `UNKNOWN` 결제가 있으면 새 승인 호출을 지연한다. `ix_payment_method_open`이 이 검사를 인덱스 한 번으로 끝낸다. 등록 카드로 낸 수동·제안가 결제도 이 컬럼을 채우므로 **승인이 열려 있는 동안의 카드 교체 차단**(AP-PAY-002)이 그 건에도 걸린다. 승인 지연은 **한 방향이다** — 사람이 응답을 기다리는 요청은 다른 결제 때문에 미루지 않지만, 열려 있는 수동 결제는 같은 카드의 이후 에이전트 승인을 미루게 한다. 에이전트 결제끼리는 `payment.id`가 작은 것부터 승인한다 — 나보다 늦고 `provider_idempotency_key`가 NULL인 에이전트 결제는 세지 않는다.

> **`V1__baseline_schema.sql`의 컬럼 주석은 낡았다.** 거기엔 `payment_method_id`가 "자동구매의 정기결제 카드. 일반 카드 결제 경로는 NULL"이라고 적혀 있지만, 등록 카드로 내는 수동·제안가 결제가 생긴 뒤로 그 문장은 거짓이다. 적용이 끝난 마이그레이션이라 `validate-on-migrate`가 체크섬을 검증하므로 **그 파일은 고치지 않는다.** 이 표가 정본이다.

### 3.10 `` `order` ``

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 주문 식별자 |
| `payment_id` | `BIGINT` | NOT NULL | FK → `payment.id` | `ux_order_payment` | 본인 | 승인된 결제. 결제 하나에 주문 하나 |
| `listing_id` | `BIGINT` | NOT NULL | FK → `listing.id` | `ux_order_listing` | 본인 | 매물. 매물 하나에 주문 하나(이중 판매 차단) |
| `buyer_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_order_buyer (buyer_id, status)` | 본인 | 구매자 |
| `agent_id` | `BIGINT` | NULL | FK → `agent.id` | `ux_order_agent` | 본인 | 자동구매 에이전트. 수동 주문은 NULL, non-null 값은 유일 |
| `price` | `INT` | NOT NULL | — | — | 본인 | 체결 장당 단가 스냅샷. **정본 필드명은 `price`이며 API의 `unitPrice`가 이 컬럼에 대응한다** |
| `quantity` | `INT` | NOT NULL | — | — | 본인 | 매수 |
| `shipping_fee` | `INT` | NOT NULL | — | — | 본인 | 선택된 거래방식이 `SHIPPING`일 때만 3,000 |
| `total_amount` | `INT` | NOT NULL | — | — | 본인 | `price × quantity + shipping_fee`. 정산액과 환불액이 모두 이 값이며 플랫폼 수수료는 0원 |
| `delivery_method` | `VARCHAR(20)` | NOT NULL | — | — | 본인 | 실제 거래방식 하나. `payment.delivery_method`를 옮겨 적는다. 자동구매는 교집합에서 `PIN → ONSITE → SHIPPING → OTHER` 순서로 서버가 고른다 |
| `status` | `VARCHAR(30)` | NOT NULL, DEFAULT `'PAID'` | — | `ix_order_autoconfirm (status, created_at)` | 본인 | `PAID`·`TICKET_SENT`·`CONFIRMED`·`REFUND_PENDING`·`CANCELLED`·`DISPUTED`·`REFUNDED` |
| `version` | `INT` | NOT NULL, DEFAULT 0 | — | — | 본인 | 변경 동시성 토큰 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | `ix_order_autoconfirm` | 본인 | 체결 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 갱신 시각 |

자동확정 기준 시각은 `listing → performance_session.starts_at + 24h`로 조인해 계산하며 별도 컬럼을 두지 않는다. 거래방식과 판매자의 발송 표시 시각은 자동확정 시각을 바꾸지 않는다(AP-ORDER-003). 판매자는 `listing.seller_id`로 조회하므로 주문에 판매자 컬럼을 중복하지 않는다.

### 3.11 `settlement`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 정산 식별자 |
| `order_id` | `BIGINT` | NOT NULL | FK → `` `order`.id `` | `ux_settlement_order` | 본인 | 대상 주문. 주문과 1:1 |
| `seller_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_settlement_seller (seller_id, status)` | 본인 | 정산 수취 판매자 |
| `linked_account_id` | `BIGINT` | NOT NULL | FK → `linked_account.id` | — | 본인 | 판매자 인증 계좌. 매물 등록 시점에 이미 인증 계좌가 있어야 하므로(`LIST-REG-007`) 정산 행 생성 시점부터 항상 non-null이다(2026-09-01 개정). 이체를 보낼 때 그 시점에 인증된 계좌로 다시 적는다(AP-ORDER-004) |
| `amount` | `INT` | NOT NULL | — | — | 본인 | `order.total_amount` 전액(상품금액 + 배송비, 수수료 0원) |
| `provider_request_id` | `CHAR(36)` | NOT NULL | — | `ux_settlement_provider_request` | 비노출 | 내부 요청 ID(UUID). 이체 요약 텍스트에 기록해 응답 유실 시 계좌 거래 내역에서 원거래를 찾는 상관 키 |
| `institution_tx_id` | `VARCHAR(20)` | NOT NULL | — | `ux_settlement_institution` | 비노출 | 이체 호출의 기관거래고유번호(20자리) |
| `provider_transaction_id` | `VARCHAR(32)` | NULL | — | — | 비노출 | 이체 응답이 반환한 입금 레그 `transactionUniqueNo`(Long)를 문자열로 저장 |
| `provider_request_started_at` | `DATETIME(6)` | NULL | — | — | 비노출 | 이체 직전 마커 커밋 시각. non-null이면 그 작업에 두 번째 이체를 발행하지 않는다 |
| `failure_code` | `VARCHAR(10)` | NULL | — | — | 비노출 | 마지막 이체 실패의 제공자 거절 코드. 누가 재시도를 촉발하는지 가른다(§5.5) — 상대 계좌측(`A1003`)은 판매자의 계좌 교체, 그 밖은 정산 복구 서비스의 백오프. 다시 보낼 때 지우지 않는다. 분쟁 환불로 닫거나 관리자가 실패로 확정한 정산은 NULL |
| `status` | `VARCHAR(30)` | NOT NULL, DEFAULT `'REQUESTED'` | — | `ix_settlement_recovery (status, updated_at)` | 본인 | `REQUESTED`·`UNKNOWN`·`SUCCEEDED`·`FAILED`·`REVIEW_REQUIRED` |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 구매확정·자동확정 트랜잭션 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | `ix_settlement_recovery` | 비노출 | 갱신 시각 |

**2026-09-01 개정: `linked_account_id`를 NOT NULL로 되돌렸다.** 원래(2026-08-26) 판매자 인증 계좌 없이도 매물을 등록·판매할 수 있게 했던 탓에, `AP-ORDER-002`가 `order CONFIRMED`와 `settlement REQUESTED`를 한 트랜잭션으로 요구하는 시점에 계좌가 없으면 정산 행을 만들 수 없어 주문이 종결 불가 상태로 남는 문제가 있었다. 그래서 한동안 `linked_account_id`를 NULL 허용으로 두고 `REQUESTED`로 보류했다가 계좌 연결 후 이어서 이체하는 방식으로 우회했다(설계 §10이 원래 이 컬럼을 필수처럼 나열한 것과는 다른 결정이었다). 지금은 매물 등록 자체가 인증 계좌를 전제하므로(`LIST-REG-007`) 판매자에게 팔린 매물이 있다는 것은 곧 인증 계좌가 있다는 뜻이고, `ACC-BANK-004`의 원자적 교체 규칙 덕분에 그 이후로도 계좌가 0건이 되지 않는다. 우회가 필요했던 전제 자체가 사라졌으므로 원래 설계대로 NOT NULL로 되돌렸다. `refund`는 카드 취소이므로 애초에 이 컬럼과 무관하다(§3.12).

**플랫폼 정산 계좌는 DB 엔터티가 아니다.** 정산 이체의 출금 계좌(`withdrawalAccountNo`)와 그 계좌를 소유한 플랫폼 계정의 `userKey`는 **애플리케이션 설정값**(환경 변수·설정 파일)이며 테이블도 컬럼도 만들지 않는다. 이는 **플랫폼 계정** 키에만 해당한다 — 1원 인증·예금주 조회처럼 판매자 소유 계좌를 대상으로 하는 호출은 판매자 본인의 `user.ssafy_user_key`(§3.1)를 쓰며, 그건 사용자마다 갈라지므로 컬럼으로 둔다. 값이 하나뿐이고 사용자별로 갈라지지 않으므로 엔터티로 만들 이유가 없다. 데모에서는 이 계좌에 **계좌 입금 API로 시드 금액을 넣어** 잔액을 마련한다. 에스크로는 어디까지나 **논리적**이다(AP-ORDER-001). 그 결과 잔액 부족(`A1014`)이나 한도 초과(`A1016`·`A1017`)로 이체가 `FAILED`가 될 수 있고, 이 경우는 §5.5의 `FAILED → REQUESTED` 복구 경로(정산 복구 서비스의 지수 백오프 재시도, 최대 5회)를 그대로 탄다. 환불(§3.12)은 이 계좌를 거치지 않는다 — 토스페이먼츠 카드 취소이므로 GETIT 쪽 플랫폼 계좌 잔액과 무관하다.

### 3.12 `refund`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 환불 식별자 |
| `order_id` | `BIGINT` | NULL | FK → `` `order`.id `` | `ux_refund_order` | 본인 | 대상 주문. **승인 보상 환불만 NULL**이다(주문이 존재하지 않으므로) |
| `payment_id` | `BIGINT` | NOT NULL | FK → `payment.id` | `ux_refund_payment` | 본인 | 상쇄 대상 결제. 환불은 결제와 1:1이며, 취소 호출의 대상 식별자(`payment.provider_payment_key`)를 이 FK로 얻는다 |
| `amount` | `INT` | NOT NULL | — | — | 본인 | 배송비를 포함한 결제 전액. 부분 환불은 없다(`cancelAmount` 생략 = 전액 취소) |
| `cause` | `VARCHAR(30)` | NOT NULL | — | — | 본인 | `SELLER_CANCEL`·`DISPUTE_BUYER_WON`·`APPROVAL_COMPENSATION`. 취소 성공 시 주문을 `CANCELLED`(판매자 취소)와 `REFUNDED`(구매자 승소)로 나누는 근거이며 보상 환불은 주문이 없다 |
| `provider_idempotency_key` | `VARCHAR(80)` | NULL | — | `ux_refund_provider_idem` | 비노출 | 취소 호출마다 보내는 `Idempotency-Key`. 첫 시도 직전의 마커 트랜잭션에서 커밋하고 재시도는 항상 같은 값을 재사용한다 |
| `provider_cancel_key` | `VARCHAR(200)` | NULL | — | — | 비노출 | 토스페이먼츠 취소 응답 `cancels[].transactionKey`. 성공 시 기록한다 |
| `status` | `VARCHAR(30)` | NOT NULL, DEFAULT `'REQUESTED'` | — | `ix_refund_recovery (status, updated_at)` | 본인 | `REQUESTED`·`UNKNOWN`·`SUCCEEDED`·`FAILED`·`REVIEW_REQUIRED` |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 환불 생성 트랜잭션 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | `ix_refund_recovery` | 비노출 | 갱신 시각 |

**환불은 토스페이먼츠 카드 결제 취소다** — `linked_account`가 필요 없다. 원 결제의 `paymentKey`(`payment.provider_payment_key`)만으로 `POST /v1/payments/{paymentKey}/cancel`을 호출하며 구매자의 계좌·카드 원문 어느 것도 필요 없다(`docs/integrations/toss-payments-contract.md`). SSAFY 시절 "환불 = 플랫폼 정산 계좌 → 구매자 인증 계좌 이체"로 재설계했던 이유(카드 원문·CVC 필수, 취소 식별자 부재, 청구서 발행 후 취소 불가)는 토스페이먼츠의 취소 API엔 해당하지 않는다. **판매자에게 나가는 정산(`settlement`)은 이 변경과 무관하게 여전히 계좌 이체다** — PG는 가맹점(플랫폼) 정산계좌로 돈을 넣어줄 뿐 플랫폼이 판매자에게 나눠주는 건 플랫폼의 책임이기 때문이다.

`settlement`의 마커 3개 컬럼(`provider_request_id`·`institution_tx_id`·`provider_request_started_at`)은 여전히 SSAFY 계좌 이체용이며 그대로다. `refund`는 이제 `provider_idempotency_key` 하나로 재시도를 관리한다 — 명확히 `FAILED`로 확정된 취소를 재시도하면 새 값을 커밋하고 재호출한다.

### 3.13 `financial_operation`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | ADMIN | 작업 식별자 |
| `owner_type` | `VARCHAR(30)` | NOT NULL | — | `ix_fin_op_owner (owner_type, owner_id, created_at)` | ADMIN | `LINKED_ACCOUNT`·`SETTLEMENT` |
| `owner_id` | `BIGINT` | NOT NULL | 다형 참조(FK 없음) | `ix_fin_op_owner` | ADMIN | 소유 엔터티의 PK |
| `operation_type` | `VARCHAR(30)` | NOT NULL | — | — | ADMIN | `ACCOUNT_AUTH_OPEN`·`ACCOUNT_AUTH_CHECK`·`ACCOUNT_TRANSFER`·`HISTORY_LOOKUP` |
| `parent_operation_id` | `BIGINT` | NULL | FK → `financial_operation.id` | `ix_fin_op_parent (parent_operation_id)` | ADMIN | 원 mutation은 NULL. 조회·멱등 취소 재호출·확정 실패 후 재시도는 원 작업을 non-null로 참조한다 |
| `provider_request_id` | `CHAR(36)` | NOT NULL | — | `ux_financial_operation_request` | 비노출 | 이 작업의 내부 요청 ID(UUID) |
| `institution_tx_id` | `VARCHAR(20)` | NOT NULL | — | `ux_financial_operation_institution` | 비노출 | 이 작업의 기관거래고유번호. `PREPARED`에서 채번해 커밋하며 작업마다 새 값을 쓰고 재사용하지 않는다 |
| `provider_transaction_id` | `VARCHAR(32)` | NULL | — | — | 비노출 | 제공자가 반환한 거래 식별자 또는 조회로 찾아낸 원거래 식별자 |
| `request_started_at` | `DATETIME(6)` | NULL | — | — | 비노출 | `PREPARED → STARTED` 전이 시각. non-null이면 이 작업의 mutation을 다시 보내지 않는다 |
| `status` | `VARCHAR(30)` | NOT NULL, DEFAULT `'PREPARED'` | — | `ix_fin_op_status (status, updated_at)` | ADMIN | `PREPARED`·`STARTED`·`UNKNOWN`·`SUCCEEDED`·`FAILED`·`REVIEW_REQUIRED` |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | ADMIN | 마커 커밋 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | `ix_fin_op_status` | ADMIN | 갱신 시각 |

`owner_type`·`operation_type` 조합의 허용 목록은 다음과 같다.

| `owner_type` | 허용 `operation_type` |
|---|---|
| `LINKED_ACCOUNT` | `ACCOUNT_AUTH_OPEN`, `ACCOUNT_AUTH_CHECK`, `HISTORY_LOOKUP` |
| `SETTLEMENT` | `ACCOUNT_TRANSFER`, `HISTORY_LOOKUP` |

**`payment_method`·`payment`·`refund`는 더 이상 `financial_operation` 마커를 쓰지 않는다.** 이 셋은 전부 토스페이먼츠가 대상이고, 토스페이먼츠는 `Idempotency-Key`로 진짜 멱등성을 보장하므로 "외부 호출 전 마커 커밋 → STARTED 이후 재호출 금지"라는 `PREPARED→STARTED` 게이트 자체가 필요 없다. 대신 각 테이블이 자기 행에 `provider_idempotency_key`를 직접 들고 재시도마다 재사용한다(§3.5·§3.9·§3.12). `financial_operation`은 이제 SSAFY 금융망이 대상인 두 가지 — 판매자 계좌 인증(`LINKED_ACCOUNT`)과 판매자 정산 이체(`SETTLEMENT`) — 에만 쓰인다. 둘 다 SSAFY 응답이 여전히 모호할 수 있어(§0의 전제) 마커·조회 기반 대사가 계속 필요하다.

### 3.14 `notification`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 알림 식별자 |
| `user_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_notification_user (user_id, created_at)` | 본인 | 수신자 |
| `type` | `VARCHAR(40)` | NOT NULL | — | — | 본인 | 알림 종류. 값 목록과 수신자·채널은 `docs/api/account-api.md` §7 「알림 종류」가 정본이다 |
| `ref_id` | `BIGINT` | NULL | 논리 참조 | — | 본인 | 관련 리소스 PK(주로 `order.id` 또는 `agent.id`) |
| `title` | `VARCHAR(120)` | NOT NULL | — | — | 본인 | 제목 |
| `body` | `VARCHAR(500)` | NOT NULL | — | — | 본인 | 본문. 제공자 원문 payload, 카드번호 전체, CVC, 기관 인증정보, 내부 정기결제 식별자를 넣지 않는다 |
| `path` | `VARCHAR(255)` | NULL | — | — | 본인 | 눌렀을 때 열 화면 경로(2026-09-26 신설). 발행 시점에 만든 값을 저장하며 `notification_delivery.path`(§3.31)와 같은 값이다 — `ref_id`만으로 화면을 정할 수 없는 종류(가격제안 도착은 `ref_id`가 제안이라 매물을 모른다)가 있어서다. 이 컬럼 이전 알림과 경로 없이 발행한 알림은 NULL |
| `read_at` | `DATETIME(6)` | NULL | — | — | 본인 | 읽은 시각 |
| `dismissed_at` | `DATETIME(6)` | NULL | — | `ix_notification_user_dismissed (user_id, dismissed_at, created_at)` | 미노출 | 사용자가 알림함에서 숨긴 시각. 원본과 발송 기록은 보존한다 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | `ix_notification_user` | 본인 | 저장 시각. 결과 트랜잭션 안에서 커밋하고 발송은 `notification_delivery`를 거쳐 릴레이·소비자가 한다 |

발송 결과는 저장하지 않는다. 웹 푸시와 SMS는 보조 채널이고 거래 상태의 원본이 아니며, 실패해도 이 행이 같은 내용을 웹 알림함에 남긴다(`AP-NOTIFY-002`).

### 3.15 `price_offer` (공유 경계)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 제안 식별자 |
| `listing_id` | `BIGINT` | NOT NULL | FK → `listing.id` | `ix_price_offer_listing (listing_id, status)` | 본인 | 대상 매물. 제안은 채팅방을 거치지 않고 매물에 직접 생성된다(2026-09-01 개정, `chat_room`은 결제 이후에만 존재한다 — `OFFER-CHAT-001`) |
| `buyer_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_price_offer_buyer (buyer_id, listing_id)` | 본인 | 제안자. 구매자별·매물별 최대 3회, 동시 `PENDING` 하나 |
| `offered_price` | `INT` | NOT NULL | — | — | 본인 | 제안 장당 단가 |
| `status` | `VARCHAR(20)` | NOT NULL, DEFAULT `'PENDING'` | — | `ix_price_offer_listing` | 본인 | `PENDING`·`ACCEPTED`·`PAID`·`REJECTED`·`WITHDRAWN`·`EXPIRED` |
| `expires_at` | `DATETIME(6)` | NULL | — | `ix_price_offer_expiry (status, expires_at)` | 본인 | `ACCEPTED` 이후의 10분 예약 만료 시각 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 생성 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 갱신 시각 |

자동구매가 이 엔터티에서 소비하는 것은 두 가지뿐이다. `ACCEPTED` 예약이 `listing.status = RESERVED`로 매칭을 차단하는 것, 그리고 만료·철회로 매물이 `AVAILABLE`로 복귀할 때 매칭 트리거가 발생하는 것이다. 제안 횟수·최소 제안가·수락 규칙 전체는 설계 §13이 원본이다.

### 3.16 `dispute` (공유 경계)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 분쟁 식별자 |
| `order_id` | `BIGINT` | NOT NULL | FK → `` `order`.id `` | `ix_dispute_order (order_id, status)` | 본인 | 대상 주문. 주문당 `OPEN` 분쟁은 하나이며 애플리케이션이 보장한다 |
| `reason` | `VARCHAR(40)` | NOT NULL | — | — | 본인 | `TICKET_NOT_DELIVERED`·`TICKET_INFO_MISMATCH`·`FALSE_ADJACENCY`·`UNUSABLE_OR_DUPLICATE_TICKET`·`FALSE_FACE_VALUE`·`OTHER` |
| `description` | `VARCHAR(1000)` | NOT NULL | — | — | 본인 | 필수 설명 |
| `status` | `VARCHAR(20)` | NOT NULL, DEFAULT `'OPEN'` | — | `ix_dispute_order` | 본인 | `OPEN`·`RESOLVED` |
| `resolution` | `VARCHAR(20)` | NULL | — | — | 본인 | `BUYER_WON`·`SELLER_WON`. `RESOLVED`일 때만 non-null |
| `resolution_note` | `VARCHAR(500)` | NULL | — | — | ADMIN | 선택 판정 근거. 앞뒤 공백을 제거하며 공백만 입력하면 NULL로 저장한다 |
| `resolved_by` | `BIGINT` | NULL | FK → `user.id` | — | ADMIN | 판정한 관리자. `seller_violation`의 감사 근거 |
| `resolved_at` | `DATETIME(6)` | NULL | — | — | 본인 | 판정 시각 |
| `version` | `INT` | NOT NULL, DEFAULT 0 | — | — | 본인 | 변경 동시성 토큰 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 접수 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 갱신 시각 |

### 3.17 `dispute_evidence` (공유 경계)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 증빙 식별자 |
| `dispute_id` | `BIGINT` | NOT NULL | FK → `dispute.id` | `ix_dispute_evidence_dispute (dispute_id)` | 본인 | 소속 분쟁. 분쟁당 이미지 최대 3장 + 영상 최대 1개이며 애플리케이션이 검증한다 |
| `file_path` | `VARCHAR(512)` | NOT NULL | — | — | 비노출 | 앱 서버 로컬 디스크 경로. 사용자에게는 다운로드 엔드포인트로만 제공한다 |
| `original_name` | `VARCHAR(255)` | NOT NULL | — | — | 본인 | 업로드 원본 파일명 |
| `mime_type` | `VARCHAR(100)` | NOT NULL | — | — | 본인 | `image/jpeg`·`image/png`·`video/mp4`만 허용한다. 확장자가 아니라 실제 MIME으로 판정하며, 영상과 이미지는 같은 테이블에서 이 값으로만 구분한다(새 테이블 없음, `ESCROW-DISPUTE-003`) |
| `size` | `INT` | NOT NULL | — | — | 본인 | 바이트 크기. 이미지는 장당 5MB 이하, 영상은 20MB 이하(재생 30초 이하) |

### 3.17.1 `admin_dispute_chat_audit`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 비노출 | 관리자 채팅 열람 감사 식별자 |
| `dispute_id` | `BIGINT` | NOT NULL | FK → `dispute.id` | `ix_admin_dispute_chat_audit_dispute (dispute_id, viewed_at)` | 비노출 | 열람한 분쟁 |
| `room_id` | `BIGINT` | NOT NULL | FK → `chat_room.id` | — | 비노출 | 분쟁 주문과 연결된 거래 채팅방 |
| `admin_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_admin_dispute_chat_audit_admin (admin_id, viewed_at)` | 비노출 | 열람한 관리자 |
| `viewed_at` | `DATETIME(6)` | NOT NULL | — | 위 두 인덱스 | 비노출 | 채팅 페이지를 조회한 시각 |

관리자 열람은 채팅 참여자의 `last_read_message_id`와 숨김 시각을 변경하지 않는다. 이 테이블은 `ESCROW-DISPUTE-007`의 감사 기록이며 제품 API 응답에는 노출하지 않는다.

### 3.18 `seller_violation`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | ADMIN | 위반 기록 식별자 |
| `seller_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ux_seller_violation_sequence (seller_id, sequence_no)` | 본인 | 제재 대상 판매자 |
| `dispute_id` | `BIGINT` | NOT NULL | FK → `dispute.id` | `ux_seller_violation_dispute` | ADMIN | 근거 분쟁. 판정 관리자는 `dispute.resolved_by`로 추적한다. 한 분쟁이 두 번 제재를 만들지 못하게 유일하다 |
| `type` | `VARCHAR(30)` | NOT NULL | — | — | 본인 | `FALSE_ADJACENCY` 하나뿐이다 |
| `sequence_no` | `INT` | NOT NULL | — | `ux_seller_violation_sequence` | 본인 | 누적 확정 횟수(1·2·3…). 1회 7일, 2회 30일, 3회 이상 영구 정지를 결정한다 |
| `suspended_until` | `DATETIME(6)` | NULL | — | — | 본인 | 임시 정지 종료 시각. 영구 정지는 NULL |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 확정 시각 |

벌금·보증금·잔액 차감 컬럼은 만들지 않으며 `user.review_score`도 이 기록으로 직접 차감하지 않는다(AP-ORDER-006).

### 3.19 `idempotency_record`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `CHAR(36)` | NOT NULL | PK | — | 비노출 | 멱등 레코드 식별자(UUID). 기본키가 `VARCHAR` 계열인 유일한 예외이며 `payment.idempotency_key`가 이 값을 **논리적으로** 참조한다(FK 제약 없음 — 보관 기간 경과분 정리가 `payment`를 건드리지 않고 삭제될 수 있어야 한다) |
| `owner_user_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ux_idempotency_scope` | 비노출 | 인증 사용자. 다른 사용자의 키와 절대 충돌하지 않는다 |
| `operation` | `VARCHAR(60)` | NOT NULL | — | — | 비노출 | 논리 명령명(예: `CREATE_AUTOMATIC_PURCHASE`) |
| `resource_type` | `VARCHAR(40)` | NOT NULL | — | — | 비노출 | 대상 리소스 종류(예: `AGENT`, `PAYMENT_METHOD`, `REFUND`) |
| `resource_id` | `BIGINT` | NULL | 논리 참조 | — | 비노출 | 확정된 리소스 PK. 생성 결과가 나오기 전에는 NULL |
| `resource_scope_key` | `VARCHAR(120)` | NOT NULL | — | `ux_idempotency_scope` | 비노출 | **항상 non-null.** 기존 리소스는 `<resource-type>:<id>`, 생성 결과가 없을 때는 `CREATE:<정규 라우트 템플릿>`(예: `CREATE:/api/automatic-purchases`) |
| `method` | `VARCHAR(10)` | NOT NULL | — | `ux_idempotency_scope` | 비노출 | 정규화된 HTTP 메서드 |
| `route_template` | `VARCHAR(200)` | NOT NULL | — | `ux_idempotency_scope` | 비노출 | 정규 라우트 템플릿. 실제 파라미터가 박힌 경로 원문을 저장하지 않는다 |
| `` `key` `` | `VARCHAR(200)` | NOT NULL | — | `ux_idempotency_scope` | 비노출 | 클라이언트가 보낸 `Idempotency-Key` 원문. MySQL 예약어이므로 백틱으로 감싼다. 원문 키는 이 유니크 인덱스 범위 안에서만 유일하다 |
| `request_fingerprint` | `CHAR(64)` | NOT NULL | — | — | 비노출 | 메서드·경로·본문의 SHA-256. 같은 값은 원 응답 재생, 다른 값은 409 `IDEMPOTENCY_KEY_REUSED` |
| `response_status` | `INT` | NULL | — | — | 비노출 | 저장된 원 응답 상태 코드 |
| `response_headers` | `JSON` | NULL | — | — | 비노출 | 사용자에게 안전한 원 응답 헤더 |
| `response_body` | `JSON` | NULL | — | — | 비노출 | 사용자에게 안전한 원 응답 본문. 제공자 원문 payload는 넣지 않는다 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | `ix_idempotency_created (created_at)` | 비노출 | 생성 시각. 보관 기간 경과분 정리에 사용한다. 응답이 비어 있는(처리 중) 행은 이 값에서 5분이 지나면 버려진 것으로 보고 같은 지문의 새 요청이 지우고 이어받는다(trade-api §1.5) |

재생은 `version`·상태 검사보다 앞선다. 따라서 같은 payload의 재요청은 새 결제·정산·환불을 만들지 않고 원 응답을 그대로 돌려준다.

### 3.20 `phone_verification` (계정 영역)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 인증 시도 식별자 |
| `user_id` | `BIGINT` | NULL | FK → `user.id` | `ix_phone_verification_user (user_id, created_at)` | 본인 | 인증을 요청한 회원. **`purpose = CHANGE`에서만 채운다** — 가입과 비밀번호 찾기는 로그인 전 경로라 회원이 특정되지 않는다(`ACC-PHONE-005`) |
| `purpose` | `VARCHAR(20)` | NOT NULL | — | — | 비노출 | 허용값: `SIGNUP`, `CHANGE`, `PASSWORD_RESET`. 회원 귀속 여부와 소진 주체를 결정한다(`ACC-PHONE-005`) |
| `phone_number` | `VARCHAR(20)` | NOT NULL | — | `ix_phone_verification_phone (phone_number, created_at)` | 본인 | 인증 대상 번호. `010`으로 시작하는 11자리 숫자다 |
| `code` | `VARCHAR(30)` | NOT NULL | — | — | 본인 | 회원이 문자로 보낼 본문 전체. 접두사 + 6자리 숫자(예: `GETIT 482913`) |
| `expires_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 발급 후 5분 |
| `verified_at` | `DATETIME(6)` | NULL | — | — | 본인 | 소유 확인이 성립한 시각. NULL이면 아직 문자가 도착하지 않았다. 소진 기한(확인 후 10분)의 기준이다 |
| `check_count` | `INT` | NOT NULL, DEFAULT 0 | — | — | 비노출 | 제공자 조회 횟수와 실패한 코드 대조 시도를 같은 칸으로 센다. 10회에 도달하면 더 조회하지 않는다(`ACC-PHONE-002`) |
| `consumed_at` | `DATETIME(6)` | NULL | — | — | 본인 | 소진된 시각. 미소진은 NULL |
| `created_at` | `DATETIME(6)` | NOT NULL | — | `ix_phone_verification_user`, `ix_phone_verification_phone` | 비노출 | 발급 시각 |

근거는 `account-api.md` §1.7·§3이며 규범 문장은 `ACC-PHONE-001`(발신 조회로 성립)·`ACC-PHONE-002`(접두사 + 6자리·5분 만료·두 상한)·`ACC-PHONE-005`(목적별 소진)다. 제공자 계약은 `docs/integrations/octomo-contract.md`다.

**`code`는 원문으로 저장한다.** 예전 스키마의 `code_hash`를 지운 것은 규칙을 완화해서가 아니라 방향이 반대가 되었기 때문이다. 확인은 코드를 제공자 조회 요청의 본문으로 그대로 넘겨 대조하므로 해시로는 요청을 만들 수조차 없고, 코드는 어차피 발급 응답으로 내려가 화면에 표시되고 QR에 담긴다. 같은 이유로 `attempt_count`도 지웠다 — 회원이 코드를 제출하는 단계가 없어 실패 시도라는 개념이 존재하지 않는다(`ACC-PHONE-002`).

`user_id`가 NULL 가능해지면서 `ix_phone_verification_user`만으로는 발급 상한을 셀 수 없어 `ix_phone_verification_phone`을 더했다. 로그인 전 경로의 조회 기준이 회원이 아니라 번호이기 때문이다.

`consumed_at`이 채워지는 경로는 넷이다 — 번호 교체 완료, 가입 완료, 비밀번호 재설정 완료, 그리고 같은 번호·같은 목적으로 새로 발급해 이전 건이 밀려나는 경우. 수정 대상 컬럼이 있어도 낙관적 잠금 경합은 없고(가입은 배타 행 잠금으로 읽는다) `version`과 `updated_at`은 두지 않는다.

### 3.21 `performance_sync_run` (공연 카탈로그 영역)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | ADMIN | 적재 실행 식별자 |
| `started_at` | `DATETIME(6)` | NOT NULL | — | `ix_sync_run_started (started_at)` | ADMIN | 실행 시작 시각 |
| `finished_at` | `DATETIME(6)` | NULL | — | — | ADMIN | 종료 시각. 진행 중이면 NULL |
| `attempted_count` | `INT` | NOT NULL | — | — | ADMIN | 시도한 공연 수 |
| `created_count` | `INT` | NOT NULL | — | — | ADMIN | 새로 만든 공연 수 |
| `updated_count` | `INT` | NOT NULL | — | — | ADMIN | 갱신한 공연 수 |
| `skipped_count` | `INT` | NOT NULL | — | — | ADMIN | 건너뛴 공연 수 |
| `budget_exhausted` | `BOOLEAN` | NOT NULL | — | — | ADMIN | 일일 호출 한도 소진으로 정상 종료했는지 |
| `failures` | `JSON` | NOT NULL, DEFAULT `('[]')` | — | — | ADMIN | 항목별 실패 목록. 원소는 `{ "kopisId": ..., "reason": ... }`이며 **KOPIS 응답 원문을 담지 않는다** |
| `aborted_reason` | `VARCHAR(500)` | NULL | — | — | ADMIN | **실행 자체가 중단된 사유**(2026-09-17 신설, `PERF-BATCH-006`). 정상 종료면 NULL이다. 예외 종류와 요약 메시지만 담으며 스택 트레이스와 KOPIS 응답 원문은 로그에만 둔다. **서비스 키는 가려서 저장한다** — 호출 예외 메시지에 요청 URL이 섞이면 키가 그대로 적히게 된다 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | ADMIN | 행 생성 시각 |

근거는 `performance-catalog-api.md` §1.3이며 규범 문장은 `PERF-BATCH-006`이다. 수정·삭제가 없으므로 `version`과 `updated_at`을 두지 않는다.

### 3.22 `chat_room` (채팅 영역)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 방 식별자 |
| `listing_id` | `BIGINT` | NOT NULL | FK → `listing.id` | `ux_chat_room_listing_buyer (listing_id, buyer_id)` | 본인 | 대상 매물 |
| `buyer_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ux_chat_room_listing_buyer`, `ix_chat_room_buyer (buyer_id, updated_at)` | 본인 | 구매자. 판매자는 `listing.seller_id`로 결정되므로 컬럼을 두지 않는다 |
| `order_id` | `BIGINT` | NOT NULL | FK → `` `order`.id `` | — | 본인 | 주문 생성 트랜잭션이 방을 만들면서 함께 채운다. 방이 주문 없이 먼저 존재하는 순간이 없으므로 NULL 상태가 없다(2026-09-01 개정, `OFFER-CHAT-001`) |
| `seller_last_read_message_id` | `BIGINT` | NULL | 논리 참조(`chat_message.id`) | — | 본인 | 판매자가 마지막으로 읽은 메시지. 안 읽은 수는 `id >` 비교로 센다 |
| `buyer_last_read_message_id` | `BIGINT` | NULL | 논리 참조(`chat_message.id`) | — | 본인 | 구매자가 마지막으로 읽은 메시지 |
| `buyer_hidden_at` | `DATETIME(6)` | NULL | — | — | 비노출 | 구매자가 이 방을 삭제한 시각(`OFFER-CHAT-011`). NULL이면 목록에 보인다. 판매자 쪽과 함께 30일이 지나면 방이 파기된다 |
| `seller_hidden_at` | `DATETIME(6)` | NULL | — | — | 비노출 | 판매자가 이 방을 삭제한 시각(`OFFER-CHAT-011`). 구매자 쪽과 서로 독립이다 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 생성 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | `ix_chat_room_buyer` | 비노출 | 갱신 시각 |

컬럼 목록은 공유 계약 §3이 고정했다. `(listing_id, buyer_id)`에 유일 제약을 두어 매물 × 구매자 조합마다 방 하나를 강제한다(`OFFER-CHAT-001`). 두 `last_read_message_id`를 `chat_message`에 FK로 걸지 않는 이유는 방 생성 시점에 메시지가 없어 NULL이고, 순환 FK(`chat_room` → `chat_message` → `chat_room`)를 만들지 않기 위해서다. 사용자가 상태를 직접 바꾸는 리소스가 아니므로 `version`을 두지 않는다.

**2026-09-19 개정: `buyer_hidden_at`·`seller_hidden_at`을 추가했다(`OFFER-CHAT-011`).** 종료된 거래의 방을 목록에서 정리하기 위한 것으로, 참여자가 둘로 고정돼 있어 별도 테이블 없이 컬럼 두 개로 족하다. 누르는 즉시 방·메시지를 지우지 않는 이유는 `ESCROW-DISPUTE-004`가 거래 채팅을 분쟁 증빙으로 참조하기 때문이다 — `listing.deleted_at`과 같은 소프트 삭제 관용구다. **2026-09-23 개정: 화면 이름이 '삭제'가 됐고, 두 값이 모두 30일보다 오래됐고, `CONFIRMED` 주문이면 회차 `starts_at + 24h`가 지났으며, 그 주문의 `dispute` 행과 `admin_dispute_chat_audit`의 그 방 행이 없으면 보관 스케줄러가 `chat_message_image` → `chat_message` → `chat_room` 순서로 행을 지우고 커밋 뒤 이미지 파일도 지운다**(`ChatRetentionScheduler`, 기본 1시간 주기, `OFFER-CHAT-011`). 숨김 목록 조회는 요청자 역할의 값이 NULL이 아닌 행을 읽고, 직접 복원 또는 새 메시지 생성 시 해당 값을 NULL로 되돌린다. 목록 질의는 `ix_chat_room_buyer`로 좁힌 뒤의 NULL 여부만 보므로 별도 인덱스를 두지 않는다.

**2026-09-01 개정: `read_only` 컬럼을 제거했다.** 결제 전 협상 채널이던 "구매자가 먼저 여는 방"이 없어지면서, 결제 전 문의·협상은 채팅이 아니라 가격제안(`price_offer`)만으로 이뤄진다(`OFFER-CHAT-001`). 낙찰받지 못한 다른 구매자의 방이라는 개념 자체가 사라졌으므로 — 애초에 결제로 주문이 생겨야만 방이 생기고, 방은 그 주문의 구매자·판매자 것뿐이다 — 방을 읽기 전용으로 만들 대상이 없다.

### 3.23 `chat_message` (채팅 영역)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 메시지 식별자이자 정렬·읽음 비교 축 |
| `room_id` | `BIGINT` | NOT NULL | FK → `chat_room.id` | `ix_chat_message_room (room_id, created_at, id)` | 본인 | 소속 방 |
| `sender_id` | `BIGINT` | NOT NULL | FK → `user.id` | — | 본인 | 발신 참여자 |
| `type` | `VARCHAR(20)` | NOT NULL | — | — | 본인 | `TEXT`·`IMAGE` |
| `text` | `VARCHAR(2000)` | NULL | — | — | 본인 | `type = TEXT`일 때 필수이며 공백만으로 이루어진 값을 금지한다. `IMAGE`는 NULL |
| `created_at` | `DATETIME(6)` | NOT NULL | — | `ix_chat_message_room` | 본인 | 전송 시각 |

컬럼 목록은 공유 계약 §3이 고정했다. 수정·삭제가 없으므로 `version`도 `updated_at`도 두지 않는다. 가격제안은 `price_offer`가 별도로 관리하며 이 테이블에 행을 만들지 않는다 — 2026-09-01 개정으로 가격제안과 채팅방은 아무 연결이 없어졌다(§3.15).

### 3.24 `chat_message_image` (채팅 영역)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 이미지 식별자 |
| `message_id` | `BIGINT` | NOT NULL | FK → `chat_message.id` | `ix_chat_message_image_message (message_id)` | 본인 | 소속 메시지. 메시지당 1~5장 |
| `file_path` | `VARCHAR(512)` | NOT NULL | — | — | 비노출 | 앱 서버 로컬 디스크 경로. 사용자에게는 다운로드 경로로만 제공한다 |
| `original_name` | `VARCHAR(255)` | NOT NULL | — | — | 본인 | 업로드 원본 파일명 |
| `mime_type` | `VARCHAR(100)` | NOT NULL | — | — | 본인 | `image/jpeg`·`image/png`만 허용. 확장자가 아니라 바이트 스니핑 결과로 판정한다 |
| `size` | `INT` | NOT NULL | — | — | 본인 | 바이트 크기. 장당 5MB 이하 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 생성 시각 |

컬럼 목록은 공유 계약 §3이 고정했다. 수정·삭제가 없으므로 `version`과 `updated_at`을 두지 않는다.

### 3.25 `review` (리뷰 영역)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 공개 | 리뷰 식별자 |
| `order_id` | `BIGINT` | NOT NULL | FK → `` `order`.id `` | `ux_review_order (order_id)` | 공개 | 대상 주문. **주문당 리뷰 하나** |
| `reviewer_id` | `BIGINT` | NOT NULL | FK → `user.id` | — | 공개 | 작성자(그 주문의 구매자) |
| `seller_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_review_seller (seller_id, created_at, id)` | 공개 | 평가 대상 판매자. 공개 프로필의 리뷰 목록 조회 축이다 |
| `score` | `INT` | NOT NULL | — | — | 공개 | 1~5 정수. 애플리케이션이 검증한다 |
| `comment` | `VARCHAR(1000)` | NULL | — | — | 공개 | 선택 입력 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | `ix_review_seller` | 공개 | 작성 시각 |

컬럼 목록은 공유 계약 §3이 고정했다. `user.review_score`는 이 테이블의 `score` 평균 캐시이며 리뷰가 하나도 없는 판매자는 NULL이다(§3.1). 수정·삭제가 없으므로 `version`과 `updated_at`을 두지 않는다(`ACC-REV-004`).

### 3.26 `user_session` (계정 영역)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 비노출 | 세션 식별자 |
| `user_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_user_session_user (user_id, revoked_at)` | 비노출 | 이 세션의 소유자 |
| `refresh_token_hash` | `VARCHAR(255)` | NOT NULL | — | `ux_user_session_token (refresh_token_hash)` | 비노출 | 리프레시 토큰의 해시. **토큰 원문은 저장하지 않는다** |
| `expires_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 발급 후 14일 |
| `revoked_at` | `DATETIME(6)` | NULL | — | `ix_user_session_user` | 비노출 | 회전(재사용 방지) 또는 로그아웃으로 폐기된 시각. 미폐기는 NULL |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 발급 시각 |

근거는 `account-api.md` §1.7이며 규범 문장은 `ACC-AUTH-006`(회전)·`ACC-AUTH-007`(로그아웃 폐기)이다. 토큰 원문·해시는 어떤 API 응답에도 실리지 않는다(`user.password_hash`와 같은 비노출 원칙. `phone_verification.code`는 이 원칙의 예외이며 그 이유는 §3.20에 있다). 수정 대상 컬럼이 `revoked_at` 하나뿐이고 낙관적 잠금 경합이 없으므로 `version`을 두지 않는다.

### 3.27 `point_transaction` (2026-09-01 신설)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인 | 원장 행 식별자 |
| `user_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_point_transaction_user (user_id, created_at)` | 본인 | 적립·차감 대상 |
| `amount` | `INT` | NOT NULL | — | — | 본인 | 양수 = 적립, 음수 = 사용·취소. 0은 만들지 않는다 |
| `reason` | `VARCHAR(30)` | NOT NULL | — | `ux_point_transaction_source (reason, ref_id)` | 본인 | `PENALTY_COMPENSATION`·`PURCHASE_REDEMPTION`·`REDEMPTION_REVERSED` |
| `ref_id` | `BIGINT` | NOT NULL | 논리 참조 | `ux_point_transaction_source` | 본인 | `PENALTY_COMPENSATION`은 `cancellation_penalty.id`, `PURCHASE_REDEMPTION`·`REDEMPTION_REVERSED`는 `` `order`.id `` |
| `created_at` | `DATETIME(6)` | NOT NULL | — | `ix_point_transaction_user` | 본인 | 기록 시각 |

수정·삭제가 없는 순수 원장이다(`phone_verification`·`performance_sync_run`과 같은 이유로 `version`·`updated_at`을 두지 않는다). `user.point_balance`는 이 테이블에서 `user_id`로 묶은 `amount` 합계의 캐시이며, 잔액이 필요한 모든 응답은 원장을 다시 합산하지 않고 이 캐시를 읽는다. 원장과 캐시는 항상 한 트랜잭션에서 함께 쓴다. 근거 하나(`reason`·`ref_id`)에 행은 하나뿐이라 `ux_point_transaction_source`가 이중 적립·차감·복원을 막는다. 근거는 `ESCROW-PT-003`(적립)·`ESCROW-PT-005`(사용·복원)다.

### 3.28 `cancellation_penalty` (2026-09-01 신설)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 본인(판매자)·ADMIN | 페널티 청구 식별자 |
| `order_id` | `BIGINT` | NOT NULL | FK → `` `order`.id `` | `ux_cancellation_penalty_order` | 본인·ADMIN | 대상 주문. 판매자 취소 또는 판매자 귀책 분쟁 환불(`ESCROW-PT-004`)로 종결된 주문당 정확히 하나 |
| `seller_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_cancellation_penalty_seller (seller_id, status)` | 본인·ADMIN | 청구 대상 판매자 |
| `amount` | `INT` | NOT NULL | — | — | 본인·ADMIN | `floor(order.total_amount × 0.1)` |
| `provider_idempotency_key` | `VARCHAR(80)` | NULL | — | `ux_cancellation_penalty_provider_idem` | 비노출 | 빌링 청구 호출의 `Idempotency-Key`. 재시도는 항상 같은 값을 재사용한다(다른 빌링 승인과 같은 규칙) |
| `provider_payment_key` | `VARCHAR(64)` | NULL | — | — | 비노출 | 청구 성공 시 토스가 반환하는 `paymentKey` |
| `status` | `VARCHAR(30)` | NOT NULL, DEFAULT `'REQUESTED'` | — | `ix_cancellation_penalty_recovery (status, updated_at)` | 본인·ADMIN | `REQUESTED`·`UNKNOWN`·`SUCCEEDED`·`FAILED`·`REVIEW_REQUIRED`(`payment.status`와 같은 어휘) |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 본인·ADMIN | 판매자 취소 또는 분쟁 판정 트랜잭션 시각 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | `ix_cancellation_penalty_recovery` | 비노출 | 갱신 시각 |

`payment`를 재사용하지 않는 이유: `payment`는 "구매자가 매물에 결제"라는 의미로 `listing_id`·`buyer_id`가 고정 개념인데, 이 청구는 판매자가 플랫폼에 내는 돈이라 의미가 다르다. 청구 대상 `billing_key`는 `payment_method`(§3.5)에서 그 판매자의 `status = 'ACTIVE'`인 행을 그대로 쓴다 — 페널티 전용 결제수단을 따로 두지 않는다. 유실 복구는 `payment`와 동일하게 `provider_idempotency_key` 재시도가 1차 수단이며 `financial_operation`을 쓰지 않는다. `REVIEW_REQUIRED`에서 나가는 전이는 관리자의 `SUCCEEDED`·`FAILED` 확정뿐이고, 성공 확정은 `point_transaction` 적립과 한 트랜잭션이다(AP-REC-001). 근거는 `ESCROW-PT-001`·`ESCROW-PT-002`다.

### 3.29 `push_subscription` (2026-09-09 신설)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 비노출 | 구독 식별자 |
| `user_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_push_subscription_user (user_id)` | 비노출 | 구독 소유자 |
| `installation_id` | `VARCHAR(64)` | NULL | — | `ux_push_subscription_installation (user_id, installation_id)` | 비노출 | 브라우저 설치 식별자. 기존 행은 NULL이며 다음 등록 때 채운다 |
| `endpoint` | `VARCHAR(512)` | NOT NULL | — | `ux_push_subscription_endpoint (endpoint)` | 비노출 | 브라우저 푸시 서비스 URL. 허용하는 호스트만 저장한다(`ACC-PUSH-001`) |
| `p256dh` | `VARCHAR(255)` | NOT NULL | — | — | 비노출 | 본문 암호화 공개키. 브라우저가 만든 재료이며 제공자 비밀값은 아니지만 응답에 나갈 이유가 없다 |
| `auth` | `VARCHAR(64)` | NOT NULL | — | — | 비노출 | 본문 암호화 인증 비밀값. `p256dh`와 같은 이유로 비노출이다 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 구독 등록 시각 |

`endpoint` 유니크가 동일 endpoint 등록을 멱등하게 만들고, `(user_id, installation_id)` 유니크가 같은 브라우저 설치의 갱신된 endpoint를 한 행으로 유지한다(`ACC-PUSH-005`). 다른 설치의 구독은 각각 남아 여러 기기로 알림을 보낼 수 있다. 길이 512는 utf8mb4에서 2048바이트로 MySQL 인덱스 한도 3072 안이며, 애플 엔드포인트는 200자 안쪽이고 FCM이 가장 길다. 행이 지워지는 경로는 셋이다 — 회원의 해지(`DELETE /api/push/subscriptions`, 로그아웃 때 화면이 먼저 부른다), 푸시 서비스의 404·410(`ACC-PUSH-002`), 비밀번호 재설정의 회원 구독 일괄 삭제(`ACC-AUTH-008`).

### 3.30 `notification_channel_setting` (2026-09-09 신설)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `user_id` | `BIGINT` | NOT NULL | PK(복합), FK → `user.id` | — | 본인 | 설정 대상 |
| `channel` | `VARCHAR(20)` | NOT NULL | PK(복합) | — | 본인 | 허용값: `SMS` 하나뿐이다. `WEB_PUSH` 줄은 만들지 않는다 — 웹 푸시 수신 여부의 유일한 근거는 `push_subscription` 행의 존재다(`ACC-PUSH-003`) |
| `enabled` | `BOOLEAN` | NOT NULL | — | — | 본인 | 켜짐 여부 |
| `updated_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 갱신 시각 |

**줄이 없으면 꺼짐이다.** 스키마 기본값으로 "켜짐"을 표현하지 않으므로 "문자 기본 꺼짐"이 기본값을 스키마와 코드 두 곳에 적지 않고 성립한다.

### 3.31 `notification_delivery` (2026-09-09 신설)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 비노출 | 대기줄 행 식별자 |
| `user_id` | `BIGINT` | NOT NULL | FK → `user.id` | — | 비노출 | 수신자 |
| `channel` | `VARCHAR(20)` | NOT NULL | — | — | 비노출 | 발송 채널. `WEB_PUSH`·`SMS` |
| `notification_id` | `BIGINT` | NULL | 논리 참조(FK 없음) | — | 비노출 | 원본 `notification.id`. 채팅 새 메시지는 원본 행을 만들지 않으므로(§6.3) NULL이며, 줄이 보낼 내용을 직접 들고 있어 발송에 문제가 없다 — `notification.ref_id`(§3.14)와 같은 취급이다 |
| `title` | `VARCHAR(120)` | NOT NULL | — | — | 비노출 | 제목 |
| `body` | `VARCHAR(500)` | NOT NULL | — | — | 비노출 | 본문. `notification.body`와 같은 금지 항목이 적용된다(제공자 원문 payload·카드번호·CVC·기관 인증정보·내부 정기결제 식별자 없음) |
| `path` | `VARCHAR(255)` | NULL | — | — | 비노출 | 클릭 시 열릴 화면 경로 |
| `dedup_key` | `VARCHAR(100)` | NULL | — | `ux_notification_delivery_dedup (user_id, channel, dedup_key)` | 비노출 | 몰림 합치기 키(`CHAT_ROOM:{roomId}` 등). 거래 알림은 비워 둔다 |
| `attempt_count` | `INT` | NOT NULL, DEFAULT 0 | — | — | 비노출 | 발송 재시도 횟수 |
| `priority` | `INT` | NOT NULL, DEFAULT 0 | — | `ix_notification_delivery_due` | 비노출 | 클수록 먼저 꺼낸다. `OFFER_ACCEPTED`만 1(2026-12-05 신설) |
| `delivery_key` | `CHAR(36)` | NOT NULL | — | `ux_notification_delivery_key (delivery_key)` | 비노출 | 발송 지시의 영구 식별자(UUID). 재시도로 줄이 다시 만들어져도 유지되며 메시지 `messageId`·솔라피 `customFields`·`sms_send_attempt`(§3.36)의 키가 된다(2026-12-05 신설) |
| `next_attempt_at` | `DATETIME(6)` | NOT NULL | — | `ix_notification_delivery_due (abandoned_at, priority, next_attempt_at)` | 비노출 | 다음 시도 예정 시각. 우선순위 높은 것, 같으면 오래된 것부터 집는다 |
| `abandoned_at` | `DATETIME(6)` | NULL | — | `ix_notification_delivery_due` | 비노출 | 포기 시각. 5회 실패 후 이 값을 찍고 더 시도하지 않는다 |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 등록 시각 |

**상태 컬럼을 두지 않는다.** 발송 성공·실패 기록을 남기지 않으므로 성공한 줄은 지우고, 남아 있는 줄이 곧 "아직 못 보낸 것"이다. 포기한 것만 `abandoned_at`에 시각을 찍는다. 매물 소프트 삭제를 새 상태값으로 처리하려다 `deleted_at` 컬럼으로 바꾼 전례(루트 `CLAUDE.md`)와 같은 이유다. 성공한 줄을 지우므로 대기줄은 자라지 않는다 — 남는 것은 포기한 줄뿐이고, 그 줄을 지우는 정리 일꾼은 아직 없다.

**`ux_notification_delivery_dedup`은 `dedup_key`가 NULL인 행끼리 충돌하지 않는다.** MySQL이 UNIQUE 인덱스에서 NULL을 서로 다른 값으로 보기 때문이며, 거래 알림이 이 컬럼을 비워 두는 것이 이 성질에 기댄다. 포기 처리 시 `dedup_key`를 비워, 실패한 옛 줄이 새 알림을 막지 않게 한다.

`notification_id`에 FK를 두지 않는다 — 채팅 알림은 원본 행이 없어 NULL이며 논리 참조다(`AP-NOTIFY-001`).

---

### 3.32 `performance_view`

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 비노출 | 조회 기록 식별자 |
| `user_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ix_view_dedup`·`ix_view_ranking` | 비노출 | 조회한 회원. 비로그인 조회는 기록하지 않는다(`PERF-VIEW-001`) |
| `performance_id` | `BIGINT` | NOT NULL | FK → `performance.id` | `ix_view_dedup`·`ix_view_ranking` | 비노출 | 조회한 공연 |
| `viewed_at` | `DATETIME(6)` | NOT NULL | — | `ix_view_dedup (user_id, performance_id, viewed_at)`·`ix_view_ranking (viewed_at, performance_id, user_id)` | 비노출 | 조회 시각. 한 시간 창 중복 판정과 24시간 순위 창의 근거 |

**방문자 정보를 더 두지 않는다**(`PERF-VIEW-003`). IP·기기·유입 경로 컬럼이 없다 — 인기 순위가 필요로 하지 않고, 남기면 목적이 늘어난다.

`ix_view_dedup`은 본인의 최근 본 공연 조회도 함께 받는다(`PERF-VIEW-004`) — `user_id` 선두에 `performance_id`별 최근 `viewed_at`을 읽는 형태라 같은 인덱스로 끝난다. 그래서 최근 본 공연을 위한 별도 테이블을 두지 않는다. 회원이 목록에서 지운 공연만 §3.35가 따로 적는다.

**이 테이블의 행은 지우지 않는다.** 최근 본 목록에서 지우는 것(`PERF-VIEW-008`)도 이 행이 아니라 §3.35의 표시를 남긴다 — 이 행을 지우면 인기 순위가 바뀐다.

### 3.33 `performance_wish` (2026-09-17 신설)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 비노출 | 찜 식별자 |
| `user_id` | `BIGINT` | NOT NULL | FK → `user.id` | `ux_wish_member` | 본인 | 찜한 회원 |
| `performance_id` | `BIGINT` | NOT NULL | FK → `performance.id` | `ux_wish_member (user_id, performance_id)` | 본인 | 찜한 공연. **매물이 아니라 공연이다**(`PERF-WISH-001`) |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 본인 | 찜한 시각. 목록 정렬 기준 |

**행을 지우는 것은 사용자의 해제뿐이다**(`PERF-WISH-003`). 매물이 없어져도, 공연 기간이 끝나도 서버가 지우지 않는다 — 기간은 배치가 다시 읽어 고칠 수 있고(`PERF-BATCH-011`), 목록에서 빼는 것으로 충분하다.

### 3.34 `performance_seat_zone` (2026-09-23 신설)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 비노출 | 행 식별자 |
| `performance_id` | `BIGINT` | NOT NULL | FK → `performance.id` `ON DELETE CASCADE` | `uk_performance_seat_zone_name` | 공개 | 소속 공연 |
| `name` | `VARCHAR(30)` | NOT NULL | — | `uk_performance_seat_zone_name (performance_id, name)` | 공개 | 공식 구역 이름. 앞뒤 공백을 걷어내고 쉼표가 없는 30자 이하 값만 들어온다(`PERF-ZONE-001`). 매물의 `listing.zone`과 FK로 잇지 않는다 — 매물은 여전히 문자열을 저장한다(`LIST-REG-004`) |
| `display_order` | `INT` | NOT NULL | — | — | 비노출(순서로만 드러남) | 표시 순서. 관리자가 저장한 배열의 위치 `0, 1, 2, …`다. 조회는 이 값의 오름차순이다(`PERF-ZONE-002`) |
| `created_at` | `DATETIME(6)` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP(6)` | — | — | 비노출 | 생성 시각 |

**행을 고치지 않고 통째로 갈아 끼운다**(`PERF-ZONE-001`). 저장은 그 공연의 행을 모두 지우고 배열 순서대로 다시 넣는 한 트랜잭션이므로 `updated_at`과 `version`이 없다. 행이 0건이면 그 공연은 구역 관리를 하지 않는 것이다.

**`uk_performance_seat_zone_name`은 테이블 기본 정렬 규칙 `utf8mb4_0900_ai_ci`를 따른다.** 대소문자·악센트만 다른 두 이름은 같은 값으로 충돌한다. 애플리케이션의 중복 검사는 대소문자를 구분하므로, 그런 두 이름을 한 번에 저장하면 422가 아니라 유니크 위반으로 떨어진다.

**`ON DELETE CASCADE`는 §4.4의 `RESTRICT` 원칙의 예외다.** 공식 구역은 거래 데이터가 아니라 공연에 딸린 표시용 목록이라 공연 없이 남을 이유가 없다. 다만 `performance`를 지우는 경로가 없으므로(`PERF-BATCH-008`) 실제로 발동하지 않는다.

### 3.35 `performance_view_hide` (2026-09-26 신설)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `user_id` | `BIGINT` | NOT NULL | PK, FK → `user.id` | PK `(user_id, performance_id)` | 비노출 | 목록에서 지운 회원 |
| `performance_id` | `BIGINT` | NOT NULL | PK, FK → `performance.id` | PK `(user_id, performance_id)` | 비노출 | 지운 공연 |
| `hidden_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 마지막으로 지운 시각. 이미 지운 공연을 다시 지우면 이 값만 새로 쓴다 |

**조회 기록이 아니라 목록 표시다**(`PERF-VIEW-008`). `performance_view`(§3.32)는 인기 순위의 근거라 지우지 않고, 최근 본 목록(`PERF-VIEW-004`)만 이 행이 있는 공연을 접기 전에 뺀다. 인기 순위·임박 공연의 조회 회원 수는 이 테이블을 읽지 않는다.

**판정은 행의 유무다. 시각을 비교하지 않는다.** 그 공연의 조회 요청(`POST /api/performances/{performanceId}/views`)이 오면 한 시간 창 판정(`PERF-VIEW-001`)보다 먼저 이 행을 지운다 — 창 안의 재조회는 조회 행을 만들지 않으므로 `MAX(viewed_at) > hidden_at`으로 판정하면 지운 직후 다시 본 공연이 돌아오지 않는다. 한 건 지우기는 그 회원의 조회 행이 있는 공연에만 행을 쓰고, 전체 지우기는 그 회원이 본 공연마다 한 행을 쓴다.

**대리 키가 없다.** 회원·공연당 한 행이고 외부에 식별자를 노출하지 않으므로 복합 기본키가 곧 유일성이며, 최근 본 목록의 `NOT EXISTS` 판정도 이 키를 탄다.

### 3.36 `sms_send_attempt` (2026-12-05 신설)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `delivery_key` | `CHAR(36)` | NOT NULL | PK | PK `(delivery_key)` | 비노출 | 아웃박스 줄의 `delivery_key`(§3.31). 같은 발송 지시는 한 행이다 |
| `user_id` | `BIGINT` | NOT NULL | FK → `user.id` (`fk_sms_send_attempt_user`) | — | 비노출 | 수신자 |
| `started_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 솔라피 호출 직전에 커밋한다 |
| `completed_at` | `DATETIME(6)` | NULL | — | — | 비노출 | 솔라피가 접수(`2000`)했거나 조회로 접수를 확인한 시각 |
| `provider_message_id` | `VARCHAR(40)` | NULL | — | — | 비노출 | 솔라피 `messageId` |
| `created_at` | `DATETIME(6)` | NOT NULL | — | — | 비노출 | 등록 시각 |

**상태 컬럼 대신 시각 두 개다.** 상태 어휘를 늘리지 않으려고 `started_at`·`completed_at`으로 표현한다(`deleted_at` 선례, 루트 `CLAUDE.md`). `completed_at`이 비어 있으면 "시작했지만 결과를 모름"이며, 재시도는 이 행을 보고 솔라피를 조회해 중복 발송을 피한다.

**`delivery_key`가 키다.** 대리 키를 따로 두지 않는다 — 발송 지시당 한 행이고 외부에 식별자를 노출하지 않는다.

### 3.37 `admin_reconciliation_audit` (2026-12-22 신설)

| 컬럼 | MySQL 타입 | NULL/기본값 | PK/FK | 유니크/인덱스 | API 노출 | 설명 |
|---|---|---|---|---|---|---|
| `id` | `BIGINT` | NOT NULL, AI | PK | — | 비노출 | 기록 식별자 |
| `admin_id` | `BIGINT` | NOT NULL | FK → `user.id` (`fk_admin_reconciliation_audit_admin`) | `ix_admin_reconciliation_audit_admin (admin_id, decided_at)` | 비노출 | 판정한 관리자 |
| `target_type` | `VARCHAR(20)` | NOT NULL | 다형 참조 | `ix_admin_reconciliation_audit_target (target_type, target_id, decided_at)` | 비노출 | `PAYMENT`·`SETTLEMENT`·`REFUND`·`PENALTY` |
| `target_id` | `BIGINT` | NOT NULL | 다형 참조(FK 없음) | 위 인덱스 | 비노출 | `payment.id`·`settlement.id`·`refund.id`·`cancellation_penalty.id` |
| `decision` | `VARCHAR(20)` | NOT NULL | — | — | 비노출 | `SUCCEEDED`·`FAILED`는 대사 판정, `RETRY`는 실패로 확정된 환불을 다시 연 것이다 |
| `note` | `VARCHAR(500)` | NOT NULL | — | — | 비노출 | 관리자가 적은 근거 |
| `decided_at` | `DATETIME(6)` | NOT NULL | — | 위 두 인덱스 | 비노출 | 판정 시각 |

`AP-REC-001`의 감사 기록이다. 판정과 같은 트랜잭션에서 INSERT하고 고치지 않는다. **대상 테이블의 컬럼이 아니라 별도 행인 이유는 한 대상에 판정이 여러 번 붙기 때문이다** — 실패로 확정한 환불·정산은 다시 보내진 뒤 또 확인 대기로 올 수 있어, 컬럼이면 앞의 판정이 덮인다. `decision`은 상태가 아니라 관리자가 내린 명령의 종류다.

## 4. 제약과 인덱스

### 4.1 동결된 유니크·인덱스 정의

```sql
CREATE UNIQUE INDEX ux_payment_provider_idem ON payment (provider_idempotency_key);
CREATE UNIQUE INDEX ux_payment_provider_order ON payment (provider_order_id);
CREATE UNIQUE INDEX ux_payment_agent ON payment (agent_id);
CREATE UNIQUE INDEX ux_payment_method_billing_key ON payment_method (billing_key);
CREATE UNIQUE INDEX ux_payment_method_provider_idem ON payment_method (provider_idempotency_key);
CREATE UNIQUE INDEX ux_idempotency_scope
  ON idempotency_record (owner_user_id, method, route_template, resource_scope_key, `key`);
CREATE UNIQUE INDEX ux_financial_operation_request ON financial_operation (provider_request_id);
CREATE UNIQUE INDEX ux_financial_operation_institution ON financial_operation (institution_tx_id);
CREATE UNIQUE INDEX ux_settlement_order ON settlement (order_id);
CREATE UNIQUE INDEX ux_settlement_provider_request ON settlement (provider_request_id);
CREATE UNIQUE INDEX ux_settlement_institution ON settlement (institution_tx_id);
CREATE UNIQUE INDEX ux_refund_order ON refund (order_id);
CREATE UNIQUE INDEX ux_refund_payment ON refund (payment_id);
CREATE UNIQUE INDEX ux_cancellation_penalty_order ON cancellation_penalty (order_id);
CREATE UNIQUE INDEX ux_cancellation_penalty_provider_idem ON cancellation_penalty (provider_idempotency_key);
CREATE UNIQUE INDEX ux_refund_provider_idem ON refund (provider_idempotency_key);
CREATE UNIQUE INDEX ux_point_transaction_source ON point_transaction (reason, ref_id);
CREATE UNIQUE INDEX ux_order_payment ON `order` (payment_id);
CREATE UNIQUE INDEX ux_order_listing ON `order` (listing_id);
CREATE UNIQUE INDEX ux_order_agent ON `order` (agent_id);
CREATE INDEX ix_agent_candidate
  ON agent (status, performance_id, session_id, quantity, max_unit_price, created_at, id);
CREATE UNIQUE INDEX ux_user_email ON `user` (email);
CREATE UNIQUE INDEX ux_chat_room_listing_buyer ON chat_room (listing_id, buyer_id);
CREATE UNIQUE INDEX ux_review_order ON review (order_id);
CREATE INDEX ix_listing_recovery ON listing (status, deleted_at, created_at, id);
CREATE INDEX ix_payment_recovery ON payment (status, unknown_since, updated_at);
CREATE UNIQUE INDEX ux_user_session_token ON user_session (refresh_token_hash);
CREATE UNIQUE INDEX ux_push_subscription_endpoint ON push_subscription (endpoint);
CREATE UNIQUE INDEX ux_push_subscription_installation ON push_subscription (user_id, installation_id);
CREATE UNIQUE INDEX ux_notification_delivery_dedup ON notification_delivery (user_id, channel, dedup_key);
CREATE UNIQUE INDEX ux_notification_delivery_key ON notification_delivery (delivery_key);
```

위 목록 중 `ux_user_email`·`ux_chat_room_listing_buyer`·`ux_review_order`·`ux_user_session_token`·`ux_push_subscription_endpoint`·`ux_push_subscription_installation`·`ux_notification_delivery_dedup`은 §3.20–§3.26, §3.31의 새 테이블·컬럼과 함께 들어온 것이며 근거는 각 절이 인용한다. `ix_listing_recovery`에 `deleted_at`이 들어간 이유는 회차 경과 비활성 스케줄러가 `status = 'AVAILABLE' AND deleted_at IS NULL`을 함께 읽기 때문이다(§3.6). `AVAILABLE` 매물 복구 스캔은 공연별로 읽으므로 이 인덱스가 아니라 `ix_listing_match`를 탄다(AP-MATCH-001).

`ix_agent_candidate`의 성능 한계(명시): 후보 선별은 `max_unit_price >= :price` 범위 조건과 `session_id IS NULL OR session_id = :id` 형태의 OR 조건을 `created_at`·`id`보다 **앞선** 컬럼에서 쓴다. 범위·OR 술어 뒤에 오는 컬럼은 인덱스가 정렬 순서를 제공하지 못한다. 그래서 우선순위 정렬은 filesort로 떨어진다. 6주 데모 규모(공연당 에이전트 수백 건)에서는 이 정도로 충분하다. 후보 스캔 건수가 커지면 `(status, performance_id, quantity, created_at, id)`로 정렬 축을 앞당기고 가격·회차는 필터로 미루는 형태를 재검토한다.

### 4.2 유니크 제약의 해석

- MySQL은 유니크 인덱스에 NULL을 여러 개 허용한다. 따라서 `ux_order_agent`는 non-null 자동구매 에이전트마다 주문 하나를 강제하면서 `agent_id = NULL`인 수동 주문은 여러 개를 허용한다. 자동 결제 생성에는 **같은 에이전트에 두 번째 결제 행을 거부하는 애플리케이션 가드**도 함께 둔다.
- `ux_notification_delivery_dedup (user_id, channel, dedup_key)`도 같은 성질에 기댄다 — `dedup_key`가 NULL인 행끼리는 충돌하지 않는다. 거래 알림은 이 컬럼을 항상 비워 두므로 회원·채널이 같아도 여러 줄을 허용하고, 몰림 합치기가 필요한 발송(채팅 등)만 `dedup_key`를 채워 이 제약으로 묶인다. 포기 처리 시 `dedup_key`를 비우는 이유도 이 성질 때문이다 — 비우지 않으면 포기한 옛 줄이 새 알림과 유니크 충돌한다(§3.31).
- `ux_payment_agent`가 에이전트당 결제 하나, `ux_order_listing`이 매물당 주문 하나, `ux_order_payment`가 결제당 주문 하나를 보장한다. 이 세 제약이 이중 승인·이중 판매·중복 주문의 마지막 방어선이다.
- `ux_payment_provider_idem`과 `ux_payment_provider_order`는 값이 생기면 재사용을 금지한다. `payment_method`·`refund`의 `provider_idempotency_key`도 같은 규칙이다.
- `payment.idempotency_key`는 **내부 파생 식별자이며 원문 HTTP 헤더 값이 아니다.** 전체 스코프 튜플에서 파생하거나 `idempotency_record.id`를 참조한다(본 ERD는 **FK 제약 없는 논리 참조** 방식을 택한다 — §4.4). 클라이언트가 보낸 원문 키는 오직 `ux_idempotency_scope` 범위 안에서만 유일하다.
- `resource_scope_key`는 항상 non-null이다. 기존 리소스에는 `<resource-type>:<id>`, 생성 결과가 존재하기 전에는 `CREATE:<정규 라우트 템플릿>`(예: `CREATE:/api/automatic-purchases`)이다. 따라서 결제수단·연결계좌·에이전트·매물 구매·제안 구매의 POST 요청도 ID가 배정되기 전에 보호된다. `method`와 `route_template`에는 원문 파라미터 경로가 아니라 정규 값을 저장한다.
- 정산은 주문과 1:1이다. 환불은 결제와 1:1(`ux_refund_payment`)이며 `refund.order_id`는 승인 보상 환불(주문 부재)에서만 NULL이므로, MySQL의 다중 NULL 유니크 의미 아래에서 `ux_refund_order`는 여전히 "주문당 환불 최대 하나"를 강제한다.
- 정산의 `provider_request_id`와 현재 유효한 시도의 기관거래고유번호는 non-null이다(재시도 시 두 값을 새 시도 값으로 갱신하는 규칙은 §3.12). 모두 존재할 때 유일하다. **조회 봉투의 새 ID는 원래 값을 덮어쓰지 않고 별도 `financial_operation` 행으로 기록한다.** `refund`는 더 이상 `linked_account`를 참조하지 않는다 — 카드 취소이므로 구매자 계좌 연결 여부와 무관하게 항상 실행 가능하다.

### 4.3 추가 인덱스

동결된 목록 외에 각 컬럼 카탈로그가 명시한 인덱스를 함께 만든다. 요구사항을 새로 만들지 않고 위 규칙의 조회 경로만 지원한다.

| 인덱스 | 정의 | 지원하는 요구사항 |
|---|---|---|
| `ix_payment_method_open` | `payment (payment_method_id, status)` | AP-PAY-002의 직렬화 불변식(같은 결제수단에 `REQUESTED`/`UNKNOWN`이 있으면 승인 지연). 등록 카드로 낸 수동·제안가 결제도 포함한다(AP-PAY-010) |
| `ix_agent_expiry` | `agent (status, expires_at)` | AP-REC-003 만료 스케줄러가 `ACTIVE`만 골라내고 `PAYMENT_PENDING`은 건드리지 않음 |
| `ix_agent_payment_method` | `agent (payment_method_id, status)` | AP-REG-008 해지 시 종료 대상 `ACTIVE` 에이전트 탐색 |
| `ux_agent_source` | `agent (source_agent_id)` UNIQUE | AP-REG-007 원본 하나당 재생성 한 번. `source_agent_id`가 NULL인 직접 등록 에이전트끼리는 유니크 인덱스에서 서로 충돌하지 않는다 |
| `ix_payment_method_revocation` | `payment_method (revocation_requested_at)` | AP-REG-008 지연 해지의 재시작 후 이어받기 |
| `ix_listing_match` | `listing (session_id, status, deleted_at, quantity)` | AP-MATCH-004 SQL 후보 선별. 모든 읽기 경로가 `deleted_at IS NULL`을 함께 보므로 상태 바로 뒤에 넣는다(§3.6) |
| `ix_listing_reservation` | `listing (status, reserved_until)` | AP-MATCH-001 예약 만료 트리거 |
| `ix_dutch_started` | `listing_dutch (started_at)` | AP-MATCH-001 더치 하락 경계 판정 |
| `ix_order_autoconfirm` | `` `order` (status, created_at) `` | AP-ORDER-003 자동확정 후보 스캔 |
| `ix_settlement_recovery` | `settlement (status, updated_at)` | AP-ORDER-008 정산 복구 스캔, AP-REC-001 관리자 확인 대기 목록 |
| `ix_refund_recovery` | `refund (status, updated_at)` | AP-ORDER-008 환불 복구 스캔, AP-REC-001 관리자 확인 대기 목록 |
| `ix_fin_op_owner` | `financial_operation (owner_type, owner_id, created_at)` | 소유 리소스의 작업 이력 조회 |
| `ix_fin_op_parent` | `financial_operation (parent_operation_id)` | 원 작업의 자식 조회·재시도 추적 |
| `ix_fin_op_status` | `financial_operation (status, updated_at)` | `PREPARED`/`STARTED`/`UNKNOWN` 잔여 작업 복구 |
| `ix_user_suspension` | `user (seller_status, sell_suspended_until)` | AP-ORDER-006 임시 정지 만료 처리 |
| `ix_user_phone` | `user (phone_number)` | ACC-PHONE-001·ACC-PHONE-003 인증 번호로 회원 찾기. 유일 인덱스가 아니다 — 유일성은 인증된 행에만 걸리는 `ux_user_phone_verified`가 맡는다 |
| `ix_admin_reconciliation_audit_target` | `admin_reconciliation_audit (target_type, target_id, decided_at)` | AP-REC-001 한 결제·정산·환불·페널티의 판정 이력 조회 |
| `ix_admin_reconciliation_audit_admin` | `admin_reconciliation_audit (admin_id, decided_at)` | AP-REC-001 한 관리자의 판정 이력 조회 |
| `ux_seller_violation_dispute` | `seller_violation (dispute_id)` | 한 분쟁이 제재를 두 번 만들지 못하게 함 |
| `ux_seller_violation_sequence` | `seller_violation (seller_id, sequence_no)` | 누적 횟수의 중복 부여 방지 |
| `ux_session_performance_starts` | `performance_session (performance_id, starts_at)` | 회차 "없으면 생성, 있으면 재사용" |
| `ix_view_dedup` | `performance_view (user_id, performance_id, viewed_at)` | PERF-VIEW-001 같은 회원·공연의 한 시간 창 중복 판정, PERF-VIEW-004 본인의 최근 본 공연 조회 |
| `ix_view_ranking` | `performance_view (viewed_at, performance_id, user_id)` | PERF-VIEW-002 최근 24시간 조회 회원 수 집계. 회원 번호까지 인덱스에 있어 원본 행을 읽지 않는다 |
| `ux_wish_member` | `performance_wish (user_id, performance_id)` | PERF-WISH-001 회원별·공연별 찜 유일성. 찜 목록 조회도 이 인덱스를 탄다 |
| `PRIMARY` | `performance_view_hide (user_id, performance_id)` | PERF-VIEW-008 회원·공연당 표시 하나. 최근 본 목록(PERF-VIEW-004)이 지운 공연을 빼는 판정도 이 키를 탄다 |
| `uk_performance_seat_zone_name` | `performance_seat_zone (performance_id, name)` UNIQUE | PERF-ZONE-001 공연 안 구역 이름 유일성. 선두 컬럼이 PERF-ZONE-002의 공연별 조회도 받는다(정렬 `display_order`는 filesort, 공연당 최대 100행) |
| `ux_linked_account_user_no` | `linked_account (user_id, account_no)` | 같은 계좌를 행 하나로 묶는다. 인증되지 않은 같은 번호를 다시 연결하면 새 행 없이 그 행에서 1원 인증을 다시 시작한다(`ACC-BANK-003`) |
| `ix_idempotency_created` | `idempotency_record (created_at)` | 보관 기간 경과분 정리 |
| `ix_user_session_user` | `user_session (user_id, revoked_at)` | ACC-AUTH-006·ACC-AUTH-007 로그인·로그아웃 시 그 사용자의 유효 세션 조회 |
| `ix_phone_verification_user` | `phone_verification (user_id, created_at)` | ACC-PHONE-005 `CHANGE` 목적 인증 건의 회원별 조회 |
| `ix_phone_verification_phone` | `phone_verification (phone_number, created_at)` | ACC-PHONE-002 번호 기준 발급 상한 계산(로그인 전이라 회원을 모른다) |
| `ix_sync_run_started` | `performance_sync_run (started_at)` | PERF-BATCH-006 적재 이력 최신순 조회 |
| `ix_chat_room_buyer` | `chat_room (buyer_id, updated_at)` | OFFER-CHAT-001 구매자 방 목록 |
| `ux_point_transaction_source` | `point_transaction (reason, ref_id)` | ESCROW-PT-003·005 같은 근거의 이중 적립·차감·복원 방지 |
| `ix_point_transaction_user` | `point_transaction (user_id, created_at)` | ESCROW-PT-003·005의 포인트 내역 조회, `user.point_balance` 재계산 검증 |
| `ix_cancellation_penalty_seller` | `cancellation_penalty (seller_id, status)` | 판매자별 페널티 이력 조회 |
| `ix_cancellation_penalty_recovery` | `cancellation_penalty (status, updated_at)` | ESCROW-PT-002 청구 복구 스캔(자동구매 승인과 같은 패턴), 관리자 확인 대기 목록 |
| `ix_chat_message_room` | `chat_message (room_id, created_at, id)` | OFFER-CHAT-005 방 메시지 페이지네이션과 안 읽은 수 계산 |
| `ix_chat_message_image_message` | `chat_message_image (message_id)` | OFFER-CHAT-006 메시지의 이미지 조회 |
| `ix_review_seller` | `review (seller_id, created_at, id)` | ACC-REV-005 공개 프로필의 판매자 리뷰 목록 |

**공연 탐색(`PERF-BROWSE-001`·`PERF-BROWSE-002`)에는 새 인덱스를 두지 않는다.** 두 조회 모두 `performance → performance_session → listing` 순으로 타는데, 그 두 구간을 이미 있는 인덱스가 각각 덮는다. 공연 하나의 회차 id 집합은 `ux_session_performance_starts (performance_id, starts_at)`의 선두 컬럼으로 얻고, 그 회차들의 구매 가능 매물은 `ix_listing_match (session_id, status, deleted_at, quantity)`의 앞 세 컬럼이 그대로 `session_id = ? AND status = 'AVAILABLE' AND deleted_at IS NULL`에 대응한다. `listing`에 `performance_id`를 비정규화해 넣거나 공연 축 전용 인덱스를 만들 이유가 없다 — 매물이 공연을 직접 참조하지 않는다는 결정(§3.6 `session_id`)이 여기서도 유지된다.

**임박 공연(`PERF-LAST-001`·`PERF-LAST-007`)은 `starts_at`으로 시작하는 다른 접근 경로이고, 여기에도 새 인덱스를 두지 않는다 — 다만 이유가 위 문단과 다르다.** 위 경로는 이미 있는 인덱스가 덮지만, 이 경로는 **덮지 못한다.** `ux_session_performance_starts`의 선두 컬럼이 `performance_id`라 `starts_at` 단독 range scan도 `ORDER BY starts_at`도 그 인덱스로 처리되지 않는다. 실측은 MySQL 8.4에 직접 시드한 **회차 12,000행 · 구매 가능 매물 9,000건**이다 — 매물 축으로 스펙 §1.2의 개발 환경 실측 2,272건의 약 4배다(회차 축의 전체 실측값은 스펙에 없다. 거기 적힌 것은 월별 공연×회차이고 10월이 1,303이다). 그 규모에서 두 질의 모두 `type=index` 전체 커버링 인덱스 스캔 **12,000행** + `Using filesort`로 돌았다. 그래서 `KEY ix_session_starts_at (starts_at, id)`를 얹고 다시 재 봤고, **얹지 않기로 했다.**

- 하루를 보는 화면 질의(`from = to`)는 인덱스가 계획도 시간도 낫게 만든다 — `type=range`, 스캔 **599행**, filesort 없음. **주 비용이 회차 스캔과 정렬이었기 때문이다.** 인덱스 없이 총 2.45ms인데 그중 커버링 스캔이 0.905ms, 필터가 1.5ms, 정렬이 1.58ms에 끝난다(≈64%). 회차 599건마다 한 번씩 타는 `ix_listing_match` 존재 판정은 0.46ms(≈19%), `performance` 기본키 조회가 0.35ms(≈14%)다. 인덱스를 얹으면 총 1.33ms로 **약 45% 줄고** 벽시계도 `[3,3,2,3,3]` → `[3,2,2,2,2]`ms다
- 홈 배너 질의(`to` 없음, `starts_at >= 오늘`)는 인덱스가 **고치지 못한다.** 10~12ms에서 9~11ms로 같고, 그 시간은 정렬이 아니라 `EXISTS` 세미조인이 쓴다 — 옵티마이저가 구매 가능 매물 9,000행을 `MATERIALIZED`로 말아 쥔다(`actual time=7.73`). 인덱스를 얹으면 옵티마이저가 그것을 쓰지 않고 오히려 계획이 `listing` `LooseScan` + `performance` 전체 스캔 해시 조인으로 뒤집혀, 선택도가 나아지지도 않으면서 계획만 불안해진다

즉 인덱스가 값을 갖는 쪽은 화면 질의 하나이고(총 2.45 → 1.33ms), **홈을 열 때마다 도는 배너 질의는 그 인덱스를 아예 쓰지 않으면서 계획이 뒤집힌다.** 1.1ms를 얻으려고 홈 핫패스의 계획을 흔드는 대가가 더 크다고 봤다. 지금 규모(스펙 §1.2 실측 2,272 매물)에서 화면 질의는 2~3ms, 배너 질의는 10ms다. 병목이 되면 손댈 자리는 `starts_at` 인덱스가 아니라 **배너 질의에 상한(`to`)을 주는 것**이다 — 배너는 10장만 그리므로 "오늘부터 N일"로 좁히면 `EXISTS` 대상이 그만큼 줄고, 그때는 `ix_session_starts_at`도 함께 값을 갖는다. 근거: `docs/superpowers/specs/2026-09-22-lastcall-endpoint-design.md` §11.

명시해 두는 성능 한계: 공연 목록의 `hasAvailableListings=true`와 집계 세 필드는 **공연 한 건마다 위 두 인덱스를 한 번씩 타는 형태**이며, 공연을 가로질러 한 번에 좁혀 주는 인덱스는 없다. 한 페이지가 최대 100건이라 6주 데모 규모에서는 충분하다. 카탈로그가 커져 이 집계가 병목이 되면 `performance`에 구매 가능 매물 수를 물리는 캐시 컬럼을 검토하되, 그때는 매물 상태가 바뀌는 모든 경로가 그 컬럼을 갱신해야 하므로 **`SRCH-FLT-006`의 술어와 갈라질 위험**을 함께 따진다. 지금 계산식으로 두는 이유가 그것이다.

### 4.4 외래키와 삭제 정책

거래·금융 데이터는 삭제하지 않는다. 모든 외래키는 기본 동작인 `RESTRICT`를 쓰고 `CASCADE` 삭제를 두지 않는다. 예외는 `listing_dutch`(`listing_id`)와 `dispute_evidence`(`dispute_id`)로, 부모가 삭제될 수 있는 경로가 없으므로 실질적으로 동일하다. `performance_seat_zone`(`performance_id`)은 `ON DELETE CASCADE`를 선언한 유일한 FK인데, `performance`를 지우는 경로가 없으므로(`PERF-BATCH-008`) 역시 발동하지 않는다(§3.34). `financial_operation`의 소유 참조는 다형이므로 FK가 없고(§1), `notification.ref_id`는 논리 참조다. `chat_room`의 두 `last_read_message_id`도 논리 참조다 — `chat_room` → `chat_message` → `chat_room`의 순환 FK를 만들지 않기 위해서다(§3.22).

`listing`을 물리적으로 삭제하는 경로는 존재하지 않는다. `price_offer`·`chat_room`이 `listing_id`를 `RESTRICT`로 참조하므로 물리 삭제는 애초에 불가능할뿐더러, 이 시스템은 이력 유무와 무관하게 어떤 비즈니스 데이터도 물리 삭제하지 않는 방식을 택한다. 판매자의 매물 숨기기(`LIST-STATE-003`)와 영구 삭제(`LIST-STATE-009`) 둘 다 `listing.deleted_at`에 시각을 쓰는 소프트 삭제이며(§3.6), 영구 삭제는 여기에 `listing.permanently_deleted_at`까지 함께 써서 되돌릴 수 없게 만드는 것뿐이다.

`payment.idempotency_key`가 FK 없는 논리 참조인 이유는 다형 참조가 아니라 **보관 기간 경과분 정리(purge)** 다. `idempotency_record`는 `ix_idempotency_created`로 보관 기간이 지난 행을 주기적으로 삭제하는 유일한 테이블인데, FK를 걸면 `RESTRICT`가 참조된 행의 삭제를 영구히 막아 정리가 성립하지 않는다. 보관 기간은 30일이고 한 시간마다 1,000행씩 지운다(`IdempotencyRecordPurger`) — 토스가 같은 멱등키를 기억하는 15일보다 길게 잡아, 제공자가 그 키를 기억하는 동안은 우리도 원 응답을 재생한다. 멱등 레코드가 사라진 뒤에도 결제 행은 `idempotency_key`와 `request_fingerprint`만으로 같은 요청을 판별할 수 있다(§3.9).

### 4.5 애플리케이션이 강제하는 불변식

DB 제약으로 표현하지 않고 애플리케이션에서 검증하는 규칙이다. 6주 데모에서 CHECK 제약과 트리거를 늘리지 않기 위한 선택이며, 모두 단위 테스트 대상이다.

| 불변식 | 근거 |
|---|---|
| `listing.price <= listing.face_value`, `listing_dutch.start_price <= listing.face_value` | 정가 초과 판매 금지 |
| `performance.synopsis_embedding`·`synopsis_embedding_model`은 둘 다 NULL이거나 둘 다 NULL이 아니고, `synopsis`가 NULL이면 음악 장르일 때만 NULL이 아니다 | PERF-SYNOP-004 |
| `RESERVED`는 `floor`·`row_no`·`seat_numbers` 필수, `STANDING`은 `entry_no` 필수이고 배열 길이 = `quantity` | 설계 §6·§7.1 |
| `seller_attested_adjacent = TRUE`는 `seat_type = 'RESERVED' AND quantity >= 2` | 연석 보증 범위 |
| `agent.adjacent_only = TRUE`는 `seat_type = 'RESERVED' AND quantity >= 2` | AP-MATCH-005 |
| `agent.min_front_number`·`agent.max_front_number`는 `seat_type`이 non-null일 때만 입력 가능 | 설계 §7.2 |
| 둘 다 있으면 `agent.min_front_number <= agent.max_front_number` | AP-REG-001 |
| `agent.min_row_no`·`agent.max_row_no`는 `seat_type = 'RESERVED'`일 때만 입력 가능 | AP-REG-001 |
| 둘 다 있으면 `agent.min_row_no <= agent.max_row_no` | AP-REG-001 |
| `agent.min_floor`·`agent.max_floor`는 `seat_type = 'RESERVED'`일 때만 입력 가능하고 각각 -10~99 | AP-REG-001 |
| 둘 다 있으면 `agent.min_floor <= agent.max_floor` | AP-REG-001 |
| `agent.expires_at <= min(now + 24h, 마지막 회차 시작시각)` | AP-REG-003 |
| 한 `user_id`·`performance_id`에 `status IN ('ACTIVE','PAYMENT_PENDING')`인 `agent`는 최대 1행(새 등록·재생성에만 적용하고 규칙 이전의 중복 행은 소급하지 않는다). 부분 유니크를 MySQL이 표현하지 못해 등록·재생성 트랜잭션이 `user` 행을 `FOR UPDATE`로 잡은 뒤 `ix_agent_user`로 센다 | AP-REG-010 |
| `shipping_fee = 3000`은 `delivery_method = 'SHIPPING'`일 때만, 그 외 0 | 고정 배송비 |
| `total_amount = unit_price × quantity + shipping_fee` (`order`는 `price` 기준) | 금액 스냅샷 |
| `payment.total_amount >= 2` (자동구매 승인 금액) | 단가가 1,000원 단위이고 `quantity >= 1`이니 이 값은 자명하게 성립한다. 그래도 명시해두는 이유는 AP-PAY-002의 대사 축 때문이다 — 거기서 **"정확히 1원인 항목은 GETIT 승인이 아니다"라는 제외 규칙이 바로 이 하한에 기대고 있다.** 이 불변식이 깨지면 제공자 자체 월 청구(정확히 1원)와 GETIT 승인을 금액만으로 구분할 수 없게 된다 |
| 에이전트 참조 결제수단은 `status = 'ACTIVE' AND billing_key IS NOT NULL AND revocation_requested_at IS NULL` | §3.5 선택 가능 불변식 |
| 같은 `payment_method_id`에 `REQUESTED`/`UNKNOWN` 결제가 있으면 **에이전트의** 새 승인 호출을 지연(사람이 기다리는 수동·제안가 승인은 미루지 않는다. 다만 그 열린 수동 결제는 이후 에이전트 승인을 미루게 한다 — §3.9 참조) | AP-PAY-002 대사 축 직렬화, AP-PAY-010 |
| 같은 에이전트에 두 번째 결제 행 생성 거부 | `ux_payment_agent`의 애플리케이션 가드 |
| `settlement.linked_account_id`는 생성 시점부터 항상 non-null(등록 시점 계좌 검사 `LIST-REG-007`이 보장. `refund`는 카드 취소라 해당 없음) | AP-ORDER-004·AP-ORDER-007 |
| `refund.cause = 'APPROVAL_COMPENSATION'`일 때만 `order_id IS NULL` | AP-PAY-008 |
| 주문당 `OPEN` 분쟁은 하나, 분쟁당 증빙 최대 3장·장당 5MB | 설계 §11.3 |
| `dispute.status = 'RESOLVED'`면 `resolution`·`resolved_by`·`resolved_at`이 non-null | 판정 감사 |
| `sell_suspended_until`은 `seller_status = 'TEMPORARILY_SUSPENDED'`일 때만 non-null | 요구사항 §3.2 |

---

## 5. 상태 전이

전이표에 없는 전이는 존재하지 않는다. 모든 행의 "불변식"은 전이 직전에 검사하며, 실패하면 상태를 바꾸지 않고 거부한다(API 경로는 HTTP 409 상태 충돌).

### 5.1 `listing.status`

| From | To | 주체 | 전이 전 검사 불변식 |
|---|---|---|---|
| (신규) | `AVAILABLE` | 판매자 / 매물 등록 서비스 | `seller_status`가 신규 등록 허용, `price <= face_value`, 좌석·거래방식 필수값 충족 |
| `AVAILABLE` | `RESERVED` | 판매자(가격제안 수락) | 매물 행 `FOR UPDATE` 보유, 제안이 `PENDING`, `reserved_buyer_id`·`reserved_until` 기록 |
| `RESERVED` | `AVAILABLE` | 예약 만료 스케줄러 / 구매자 철회 | `reserved_until` 경과 또는 제안 철회. `seller_status = 'ACTIVE'`(`LIST-STATE-007`)이면 복귀 직후 매칭 재실행 |
| `RESERVED` | `SUSPENDED_BY_POLICY` | 예약 해제 경로 | 위 예약 해제 조건을 충족하고 `seller_status`가 `ACTIVE` 이외의 값(`LIST-STATE-007`). 예약 필드를 비우며 매칭을 재실행하지 않는다 |
| `RESERVED` | `PAYMENT_PENDING` | 예약 구매자(제안가 결제) | 매물 행 잠금 보유, `reserved_buyer_id` 일치, `reserved_until` 미경과 |
| `AVAILABLE` | `PAYMENT_PENDING` | 매칭 서비스 / 수동 구매 | 매물 행 잠금 보유. 자동 매칭은 `agent ACTIVE → PAYMENT_PENDING` 조건부 갱신이 1행일 때만 계속한다 |
| `PAYMENT_PENDING` | `SOLD` | 결제 결과 서비스 / 관리자 대사 | 같은 트랜잭션에서 `payment SUCCEEDED` + `order PAID` |
| `PAYMENT_PENDING` | `AVAILABLE` | 결제 결과 서비스 / 보상 환불 복구 | `payment FAILED`, 또는 확정 불가 승인 건의 보상 환불이 `SUCCEEDED`. **그 매물을 잡은 다른 열린 결제(`REQUESTED`·`UNKNOWN`·`REVIEW_REQUIRED`)가 없고** `seller_status = 'ACTIVE'`(`LIST-STATE-007`). 실패로 정리된 결제에 늦게 온 승인을 보상할 때 매물은 이미 다른 결제의 `PAYMENT_PENDING`일 수 있다 |
| `PAYMENT_PENDING` | `SUSPENDED_BY_POLICY` | 결제 결과 서비스 / 보상 환불 복구 | 위 결제 해제 조건을 충족하고 `seller_status`가 `ACTIVE` 이외의 값(`LIST-STATE-007`). 매칭을 재실행하지 않는다 |
| `AVAILABLE` | `SUSPENDED_BY_POLICY` | 제재 서비스(관리자 `BUYER_WON` 판정 트랜잭션) | 판매자 위반 확정. `PAYMENT_PENDING`·`SOLD`·진행 중 주문은 건드리지 않는다 |
| `SUSPENDED_BY_POLICY` | `AVAILABLE` | 판매자(수동 재활성화) | `seller_status = 'ACTIVE'`(임시 정지 종료). 자동 재판매는 없고 복귀 직후 매칭 재실행 |

`payment`가 `UNKNOWN` 또는 `REVIEW_REQUIRED`인 동안 매물은 `PAYMENT_PENDING`에 머문다. 이는 전이가 아니라 전이의 부재이며 매물 재판매를 차단한다(AP-PAY-005·AP-PAY-007).

판매자의 매물 비활성과 회차 경과 비활성은 `listing.deleted_at`에 시각을 쓰는 소프트 삭제다(§3.6, `LIST-STATE-003`·`LIST-STATE-008`). 재활성화(`SUSPENDED_BY_POLICY → AVAILABLE`)는 같은 트랜잭션에서 `deleted_at`도 NULL로 되돌린다.

### 5.2 `agent.status`

| From | To | 주체 | 전이 전 검사 불변식 |
|---|---|---|---|
| (신규) | `ACTIVE` | 구매자 / API | 본인 소유 결제수단이 `ACTIVE`이고 `billing_key` non-null이며 `revocation_requested_at IS NULL`, 필수 조건 5종 충족, `expires_at` 두 상한 이내. `version = 0` |
| `ACTIVE` | `ACTIVE` | 구매자(수정·연장) | `version` 일치, `status = 'ACTIVE'`. `created_at`을 현재로 갱신하고 `version`을 1 증가 |
| `ACTIVE` | `PAYMENT_PENDING` | 매칭 서비스 | 매물 행 잠금과 카드 공유 잠금 보유 상태에서 조건부 `UPDATE ... WHERE status = 'ACTIVE' AND version = :readVersion`이 1행. 0행이면 후보를 건너뛴다 |
| `PAYMENT_PENDING` | `DONE` | 결제 결과 서비스 / 관리자 대사 | 같은 트랜잭션에서 `payment SUCCEEDED` + `order PAID` + `listing SOLD` |
| `PAYMENT_PENDING` | `PAYMENT_FAILED` | 결제 결과 서비스 / 관리자 대사 | `payment FAILED`가 확정. 다른 카드로 재시도하지 않고 다음 후보 매칭을 실행한다 |
| `PAYMENT_PENDING` | `PAYMENT_FAILED` | 보상 환불 복구 서비스 | 승인 후 확정 불가로 보상 환불이 `SUCCEEDED`가 되어 `payment CANCELLED`-상쇄가 확정된 시점. `listing PAYMENT_PENDING → AVAILABLE`과 같은 트랜잭션이며, 이 전이가 없으면 에이전트가 영원히 `PAYMENT_PENDING`에 갇힌다(AP-PAY-008) |
| `ACTIVE` | `CANCELLED` | 구매자 | `version` 일치, `status = 'ACTIVE'` |
| `ACTIVE` | `EXPIRED` | 만료 스케줄러 | `min(expires_at, 마지막 회차 시작시각)` 경과 **그리고** `status = 'ACTIVE'`. 두 조건을 갱신문에서 다시 확인하므로 대상으로 뽑힌 뒤 연장한 에이전트는 만료되지 않는다. `PAYMENT_PENDING`은 건드리지 않는다 |
| `ACTIVE` | `PAYMENT_METHOD_INVALID` | 결제수단 해지 서비스 | **소유자의 해지 요청이 수락된 시점**(`DELETE /api/payment-methods/{id}`의 첫 트랜잭션)에 전이한다. 토스페이먼츠 빌링키 삭제 확정 이전이며, 지연 해지 여부와도 무관하다 |

**모든 전이가 `version`을 1 올린다.** 사용자 요청뿐 아니라 매칭·만료·결제 확정도 그렇다. 올리지 않으면 먼저 읽어 둔 취소·수정이 `version` 검사를 통과해 선점이나 만료를 덮어쓴다(AP-REG-005).

`ACTIVE → PAYMENT_METHOD_INVALID`의 기준 시각은 **해지 요청 수락 시각**이지 제공자 해지 확정 시각이 아니다. 해지 요청을 받은 트랜잭션에서 참조 `ACTIVE` 에이전트를 먼저 종료하고, 제공자 해지는 그 뒤에 이어진다(API §부수 효과와 순서, SEQ-12). `PAYMENT_PENDING` 에이전트가 있는 결제수단의 해지는 `revocation_requested_at`만 기록하고 지연한다. 결제가 확정되어 에이전트가 `DONE` 또는 `PAYMENT_FAILED`로 종결한 뒤 해지를 마무리한다. **보상 환불로 종결하는 경로도 같은 트리거를 만족시킨다** — 위 표의 `보상 환불 복구 서비스` 행이 에이전트를 `PAYMENT_FAILED`로 종결하므로, 확정 불가 승인 건 때문에 지연된 해지도 그 시점에 마무리된다. 종결 상태(`DONE`·`PAYMENT_FAILED`·`PAYMENT_METHOD_INVALID`·`CANCELLED`·`EXPIRED`)에서 나가는 전이는 없다. 같은 조건의 재사용은 새 `id`·`created_at`·`version = 0`의 새 행이다(AP-REG-007).

### 5.3 `payment.status`

| From | To | 주체 | 전이 전 검사 불변식 |
|---|---|---|---|
| (신규) | `REQUESTED` | 매칭 서비스 / 수동·제안 결제 서비스 | 선점 트랜잭션에서 `listing`이 `PAYMENT_PENDING`, 자동구매(`agent_id` non-null)면 `agent`도 함께 `PAYMENT_PENDING`(수동·제안 결제는 `agent_id`가 NULL이므로 에이전트 전이가 없다), 단가·매수·거래방식·배송비·총액 스냅샷 저장 |
| `REQUESTED` | `SUCCEEDED` | 결제 결과 서비스 | 토스페이먼츠 응답이 명확한 성공(`status = DONE`), `provider_payment_key` 기록. `order PAID`·`listing SOLD`·`agent DONE`과 원자적 |
| `REQUESTED` | `FAILED` | 결제 결과 서비스 | 제공자 응답이 명확한 거절. **판정 기준은 API §4.3 분류표가 정본이며, 거기 열거된 업무 거절 코드에 정확히 들어맞는 응답만 이 전이를 쓴다.** 그 밖의 모든 응답은 `UNKNOWN`이다(기본값이 `UNKNOWN`인 이유는 이 전이가 `listing AVAILABLE`·`agent PAYMENT_FAILED`와 원자적이어서 되돌릴 수 없기 때문이다) |
| `REQUESTED` | `UNKNOWN` | 결제 결과 서비스 | 타임아웃·응답 유실·형식 오류. `unknown_since` 기록, `listing`·`agent`는 `PAYMENT_PENDING` 유지 |
| `UNKNOWN` | `SUCCEEDED`, `FAILED` | 결제 결과 서비스 | `provider_idempotency_key`로 같은 요청을 재시도해 토스페이먼츠가 재생한 원 응답으로 확정하거나, 다시 보낼 수단이 없으면 주문 조회로 확정. 두 번째 승인은 발생하지 않는다(토스페이먼츠 자체의 멱등 보장) |
| `UNKNOWN` | `REVIEW_REQUIRED` | 대사 스케줄러 | `Idempotency-Key` 재시도와 `GET /v1/payments/orders/{provider_order_id}` 조회로도 판별 불가한 극히 드문 경우. 폴링 일정 없이 판별 실패가 확인되는 즉시 전이한다. **`listing`·`agent`는 `PAYMENT_PENDING` 유지하고 재승인하지 않는다** |
| `REVIEW_REQUIRED` | `SUCCEEDED` | 관리자 | 조회 근거로 성공 확정. 결과는 `REQUESTED → SUCCEEDED`와 동일하게 기록 |
| `REVIEW_REQUIRED` | `FAILED` | 관리자 | 조회 근거로 실패 확정. 결과는 `REQUESTED → FAILED`와 동일하게 기록 |
| `SUCCEEDED` | `CANCELLED` | 환불 서비스 | 같은 트랜잭션에서 `refund SUCCEEDED`(토스페이먼츠 카드 취소 확정) |
| `FAILED` | `SUCCEEDED` | 승인 보상 서비스 | 실패로 정리된 결제에 승인이 늦게 확인됐다(AP-PAY-008). 주문을 만들지 않고 `provider_payment_key`를 기록해 같은 트랜잭션에서 보상 환불(`APPROVAL_COMPENSATION`)을 만든다. 매물은 위 `PAYMENT_PENDING → AVAILABLE`의 조건을 따른다 |

관리자 전용 상태를 새로 만들지 않는다. `REVIEW_REQUIRED`의 해소는 정상 성공·실패 전이뿐이다(AP-REC-001).

`provider_idempotency_key`는 `REQUESTED`에서만 처음 기록한다. 키 없이 이미 다른 상태가 된 결제(오래 멈춘 수동 결제를 `FAILED`로 정리한 경우)에는 키를 붙이지 않고 승인도 보내지 않는다 — 붙이면 종결된 결제로 카드가 청구된다(AP-PAY-002).

### 5.4 `` `order`.status ``

| From | To | 주체 | 전이 전 검사 불변식 |
|---|---|---|---|
| (신규) | `PAID` | 결제 결과 서비스 | `payment SUCCEEDED`, `ux_order_payment`·`ux_order_listing`·`ux_order_agent` 통과 |
| `PAID` | `TICKET_SENT` | 판매자 | `version` 일치. 이행 표시일 뿐 구매확정이 아니다 |
| `PAID` | `TICKET_SENT` | 구매자(수령 확인) | `version` 일치. 판매자가 표시를 빠뜨린 주문의 수령 기록이며 새 화살표가 아니다. `settlement`을 만들지 않는다(`ESCROW-STATE-010`) |
| `TICKET_SENT` | `CONFIRMED` | 구매자(구매확정) | `TICKET_SENT`에서만(`ESCROW-STATE-002`), `version` 일치, 분쟁 없음. 같은 트랜잭션에서 `settlement REQUESTED` 생성 |
| `PAID`, `TICKET_SENT` | `CONFIRMED` | 자동확정 스케줄러 | 회차 `starts_at + 24h` 경과, `DISPUTED` 아님. 같은 트랜잭션에서 `settlement REQUESTED` 생성 |
| `PAID` | `REFUND_PENDING` | 판매자(취소) | `status = 'PAID'`(티켓 전송 전), `version` 일치. `refund REQUESTED`(`cause = SELLER_CANCEL`)를 같은 트랜잭션에서 생성 |
| `PAID`, `TICKET_SENT` | `DISPUTED` | 구매자(분쟁 제기) | 자동확정 이전, 고정 사유 1개·필수 설명·증빙 제출. 자동확정과 정산을 중단한다 |
| `DISPUTED` | `REFUND_PENDING` | 관리자(`BUYER_WON`) | 판정 트랜잭션에서 `refund REQUESTED`(`cause = DISPUTE_BUYER_WON`)와 `seller_violation`·제재를 함께 기록. 조기 확정으로 만든 `settlement REQUESTED`는 이체 전이면 `FAILED`로 닫는다. 이체를 이미 발행했으면(`provider_request_started_at` non-null) 정산은 `REVIEW_REQUIRED`로, 환불도 `REVIEW_REQUIRED`로 만들어 자동으로 보내지 않는다 — 같은 거래에 돈이 두 번 나가지 않게 사람이 판매자 회수와 함께 정한다 |
| `DISPUTED` | `CONFIRMED` | 관리자(`SELLER_WON`) | 판정 트랜잭션에서 `settlement REQUESTED` 생성 |
| `REFUND_PENDING` | `CANCELLED` | 환불 서비스 | `refund SUCCEEDED` **그리고** `refund.cause = 'SELLER_CANCEL'`. 같은 트랜잭션에서 `payment CANCELLED` |
| `REFUND_PENDING` | `REFUNDED` | 환불 서비스 | `refund SUCCEEDED` **그리고** `refund.cause = 'DISPUTE_BUYER_WON'`. 같은 트랜잭션에서 `payment CANCELLED` |

`CONFIRMED`·`CANCELLED`·`REFUNDED`는 종결이며 자동확정 후에는 분쟁·환불을 허용하지 않는다. 구매자의 단순 변심 취소는 기능 자체가 없다.

### 5.5 `settlement.status`

| From | To | 주체 | 전이 전 검사 불변식 |
|---|---|---|---|
| (신규) | `REQUESTED` | 구매확정·자동확정·`SELLER_WON` 트랜잭션 | `order CONFIRMED`와 원자적, `amount = order.total_amount`, `provider_request_id`·`institution_tx_id` 배정 |
| `REQUESTED` | `SUCCEEDED` | 정산 이체 서비스 | 이체 시점에 `linked_account.verified_at`이 non-null인 계좌로 실행한 이체가 명확히 성공. 그 계좌를 `linked_account_id`에 적는다 |
| `REQUESTED` | `FAILED` | 정산 이체 서비스 | 명확한 실패. **제공자가 이체를 실행하기 전에 거절했다고 믿을 수 있는 코드만이다** — 헤더 검증(`H1007` 제외), 본문 형식(`Q1001`), 이체 API의 업무 거절(`A1003`·`A1011`·`A1014`·`A1016`·`A1017`·`A1018`). `H1007`(기관거래고유번호 중복)·`Q1000`(기타)·명세 밖 코드는 원거래가 나갔을 수 있어 `UNKNOWN`으로 적고 조회로 판별한다. 코드는 `failure_code`에 남긴다. `order CONFIRMED`는 되돌리지 않는다. 원인은 두 갈래다 — **상대 계좌측**(`A1003`)이면 같은 트랜잭션에서 판매자에게 `SETTLEMENT_FAILED`를 알리고, 그 밖은 **플랫폼측**(`A1014` 잔액 부족, `A1016`/`A1017` 이체 한도 초과 등)이다 |
| `REQUESTED` | `UNKNOWN` | 정산 이체 서비스 | 응답 유실·타임아웃. 마커가 있으므로 두 번째 이체를 발행하지 않는다 |
| `REQUESTED` | `UNKNOWN` | 정산 복구 서비스 | `provider_request_started_at`이 5분 넘게 지났는데 결과가 없음. 이체 직후 서버가 꺼진 건이다. 이체 작업도 `STARTED → UNKNOWN`으로 함께 옮긴다 |
| `UNKNOWN` | `SUCCEEDED` | 정산 복구 서비스 | 플랫폼 계좌 거래 내역 기간 조회에서 `provider_request_id` 요약으로 원거래를 찾음 |
| `UNKNOWN` | `REVIEW_REQUIRED` | 정산 복구 서비스 | 내역에서 찾지 못했거나 조회 실패. 내역에 없다는 것은 보내지 않았다는 증거가 아니므로 `FAILED`로 적지 않는다. 이체 재발행 0회 |
| `REVIEW_REQUIRED` | `SUCCEEDED`, `FAILED` | 관리자 | 거래 내역 근거로 확정 |
| `FAILED` | `REQUESTED` | 판매자(계좌 수정 후 재시도) | **상대 계좌측 원인**에만 해당. 거절된 계좌가 아닌 다른 계좌가 인증돼 있거나(`linked_account.id` ≠ `settlement.linked_account_id`) 실패 뒤에 다시 인증했으면(`linked_account.verified_at` > 실패 시각) 정산 복구 스캔이 다시 연다. 다음 이체는 새 `PREPARED` `financial_operation`(부모 = 실패한 원 작업)과 새 기관거래고유번호로 발행 표시를 다시 적고, 지금 인증된 계좌로 보낸다. **원래의 실패 작업은 재전송하지 않는다** |
| `FAILED` | `REQUESTED` | 정산·환불 복구 서비스 | **플랫폼측 원인**(`A1014`·`A1016`·`A1017`)의 자동 재시도. `ix_settlement_recovery`로 `FAILED`를 스캔하고 지수 백오프를 둔 뒤, 위와 같은 규칙(새 `PREPARED` `ACCOUNT_TRANSFER`, 부모 = 실패한 원 작업, 새 기관거래고유번호)으로만 재시도한다. 상대방 개입이 필요 없는 실패에 재시도 주체가 없으면 정산이 영구히 멈추기 때문이다. 백오프는 실패 시각(`updated_at`)부터 5·10·20·40분이다. **자동 재시도는 최대 5회다.** 관리자가 실패로 확정한 정산(`failure_code` NULL)도 이 경로로 한 번 더 보낸다 |
| `REQUESTED` | `FAILED` | 관리자(`BUYER_WON`) | 조기 확정 뒤 분쟁이 환불로 끝났고 이체를 아직 발행하지 않았다. 새 상태를 만들지 않고 "이체 없이 끝남"을 `FAILED`로 적는다 |
| `REQUESTED` | `REVIEW_REQUIRED` | 관리자(`BUYER_WON`) | 이체를 이미 발행한 정산에 환불 판정이 내려졌다. 접수와 이체 사이의 경합으로만 생긴다(아래 "이체 발행 선점") |
| `FAILED` | `REVIEW_REQUIRED` | 정산·환불 복구 서비스 | 플랫폼측 원인의 자동 재시도가 **연속 5회 실패해 한도에 도달**했을 때(5회째 실패를 적는 트랜잭션에서 바로 옮긴다). 무한 재시도 대신 관리자 대사 경로로 에스컬레이션하며, 이후 해소는 `REVIEW_REQUIRED → SUCCEEDED\|FAILED`(엔드포인트 25)뿐이다. 상대 계좌측 원인의 `FAILED`는 이 전이를 쓰지 않고 판매자의 계좌 수정을 기다린다 |

**이체 발행 선점**은 상태를 바꾸지 않고 `provider_request_started_at`을 적는 조건부 갱신이다(`AP-ORDER-008`). 조건은 `status = REQUESTED`·발행 표시 없음·주문 `CONFIRMED` 셋이고, 하나라도 어긋나면 0행이라 이체를 발행하지 않는다. 선점은 주문 행을 먼저 잠그고(`FOR UPDATE`) 분쟁 접수도 같은 행을 먼저 잠근다. 그래서 둘이 겹치면 먼저 잠근 쪽이 커밋한 결과를 다른 쪽이 본다 — 선점이 이기면 접수는 409 `SETTLEMENT_ALREADY_TRANSFERRED`, 접수가 이기면 주문이 `DISPUTED`라 선점이 0행이다(`ESCROW-STATE-006`).

### 5.6 `refund.status`

**환불은 토스페이먼츠 카드 결제 취소다.** SSAFY 계좌 이체 시절의 "계좌 연결 전까지 `REQUESTED`로 보류" 개념 자체가 없다 — `payment.provider_payment_key`만 있으면 되고, 카드로 낸 금액이 있는 `SUCCEEDED` 결제에는 그 값이 항상 이미 있다. 전액을 포인트로 낸 결제(`points_used = total_amount`)에는 취소할 카드가 없으므로 제공자를 부르지 않고 포인트 복원만으로 `SUCCEEDED`가 된다(`ESCROW-PT-005`).

| From | To | 주체 | 전이 전 검사 불변식 |
|---|---|---|---|
| (신규) | `REQUESTED` | 판매자 취소·`BUYER_WON` 판정·승인 보상 복구 | `order REFUND_PENDING`과 원자적(보상 환불은 주문 없음), `amount = payment.total_amount`, `cause` 확정, `provider_idempotency_key` 커밋 |
| `REQUESTED` | `SUCCEEDED` | 환불 서비스 | `POST /v1/payments/{paymentKey}/cancel`이 명확히 성공, `provider_cancel_key` 기록. 같은 트랜잭션에서 `payment CANCELLED`와 `order CANCELLED`/`REFUNDED`(보상 환불은 `listing AVAILABLE`) |
| (신규) | `REVIEW_REQUIRED` | `BUYER_WON` 판정 | 그 주문의 정산 이체를 이미 발행했다(§5.5 "이체 발행 선점" 이전의 경합이 남긴 조합). 자동으로 취소하지 않고 관리자가 판매자 회수와 함께 정한다. 주문은 `REFUND_PENDING` |
| `REQUESTED`, `UNKNOWN` | `REVIEW_REQUIRED` | 환불 서비스 | 제공자가 취소를 거절(매입 마감 등). 주문은 `REFUND_PENDING`에 머문다. `FAILED`로 닫으면 관리자 확정 대상에서 빠져 구매자 돈이 묶인다 |
| `REQUESTED` | `UNKNOWN` | 환불 서비스 | 응답 유실·타임아웃 |
| `UNKNOWN` | `SUCCEEDED` | 환불 서비스 | `provider_idempotency_key`로 같은 취소 요청을 재시도해 토스페이먼츠가 재생한 원 응답으로 확정. 두 번째 취소는 발생하지 않는다 |
| `UNKNOWN` | `REVIEW_REQUIRED` | 환불 복구 서비스 | `Idempotency-Key` 재시도와 결제 조회로도 판별 불가한 극히 드문 경우 |
| `REVIEW_REQUIRED` | `SUCCEEDED`, `FAILED` | 관리자 | 조회 근거로 확정 |
| `FAILED` | `REQUESTED` | 관리자 | 명확한 취소 거절 사유가 해소된 뒤(예: 결제사 정책 확인 후 재시도 승인) 새 `provider_idempotency_key`로 재시도(`POST /api/admin/refunds/{refundId}/retry`, `WHERE status = 'FAILED'` 조건부 UPDATE). 원 실패 시도는 재전송하지 않는다. 주문은 `REFUND_PENDING`에 머문다 |

**판매자에게 나가는 정산(`settlement`)은 이 변경과 무관하다** — 여전히 §5.5의 SSAFY 계좌 이체 전이표를 그대로 따른다.

### 5.7 `payment_method.status`

| From | To | 주체 | 전이 전 검사 불변식 |
|---|---|---|---|
| (신규) | `ACTIVE` | 구매자 / 결제수단 등록 서비스 | **등록 트랜잭션에서 `billing_key` NULL 상태로 행을 만든다.** 토스페이먼츠 빌링키 발급 호출 전에 행이 먼저 있어야 `provider_idempotency_key`를 커밋할 자리가 생기므로, 등록 성공을 조건으로 삼지 않는다. `version = 0` |
| `ACTIVE` | `ACTIVE` | 결제수단 등록 서비스 | 빌링키 발급 성공(또는 `Idempotency-Key` 재생으로 복구)으로 `billing_key` 확정. 이 갱신 이후에만 에이전트가 선택할 수 있다 |
| `ACTIVE` | `ACTIVE` | 구매자(카드 교체) | `version` 일치. 새 카드로 빌링키를 다시 발급해(같은 `POST /v1/billing/authorizations/card`) `billing_key`를 교체한다 — 기존 빌링키를 "수정"하는 API가 아니라 새로 발급해 값을 덮어쓰는 것이다 |
| `ACTIVE` | `REVOKED` | 구매자(해지) / 해지 마무리 작업 | `version` 일치. GETIT 쪽 `REVOKED` 커밋이 먼저이고 빌링키 삭제 호출은 그 뒤를 잇는다(재호출 안전성 미확인이라 순서를 이렇게 둔다 — `docs/integrations/toss-payments-contract.md`). **참조하는 `PAYMENT_PENDING` 에이전트가 없어야 하며**, 있으면 `revocation_requested_at`만 기록하고 결제 확정 후 마무리한다 |
| `ACTIVE` | `REVOKED` | 결제수단 등록 서비스 | 등록이 명확히 실패한 경우 `billing_key` NULL 상태 그대로 `REVOKED`로 남겨 감사 흔적을 유지한다 |

**등록 확정 전 창구간(window)**: 행은 `status = 'ACTIVE'`이지만 `billing_key`가 아직 NULL인 구간이 등록 트랜잭션 커밋부터 등록 결과 확정까지 존재한다. 이 구간의 결제수단은 **선택 불가**다. 선택 가능 조건은 `status = 'ACTIVE' AND billing_key IS NOT NULL AND revocation_requested_at IS NULL`이며(§3.5), `status`만으로 판단하는 구현은 이 명세를 위반한다. 창구간이 실패로 끝나면 같은 행이 `REVOKED`가 되고, 성공으로 끝나면 `billing_key`가 채워져 선택 가능해진다. 요구사항 §3에 없는 중간 상태를 만들지 않기 위한 선택이다.

`REVOKED`에서 나가는 전이는 없다. 재등록은 새 행이다.

### 5.8 `financial_operation.status`

| From | To | 주체 | 전이 전 검사 불변식 |
|---|---|---|---|
| (신규) | `PREPARED` | 금융망 연동 서비스 | 외부 호출 전에 `provider_request_id`·`institution_tx_id`(새 채번)·소유 정보를 커밋. 원 mutation은 `parent_operation_id` NULL, 조회·재시도는 non-null |
| `PREPARED` | `STARTED` | 금융망 연동 서비스 | `request_started_at`을 커밋한 직후에만 외부 호출을 발행한다. **원 mutation을 발행할 수 있는 상태는 `PREPARED`뿐이다** |
| `STARTED` | `SUCCEEDED` | 금융망 연동 서비스 | 명확한 성공 응답 |
| `STARTED` | `FAILED` | 금융망 연동 서비스 | 명확한 실패 응답 |
| `STARTED` | `UNKNOWN` | 금융망 연동 서비스 | 타임아웃·응답 유실·형식 오류 |
| `UNKNOWN` | `SUCCEEDED`, `FAILED` | 복구 서비스 | 자식 `HISTORY_LOOKUP` 작업의 결과로 판별하고 원 작업과 자식에 같은 결과를 적는다. 정산 이체는 이 경로로 `FAILED`가 되지 않는다(§5.5). mutation 재전송 0회 |
| `UNKNOWN` | `REVIEW_REQUIRED` | 복구 서비스 | 반복 조회로도 판별 불가 |
| `REVIEW_REQUIRED` | `SUCCEEDED`, `FAILED` | 관리자 | 제공자 이력·거래 내역 근거로 확정 |

`STARTED` 이후 이 작업으로 할 수 있는 일은 **자식 작업 생성뿐**이다. 자식은 조회(`HISTORY_LOOKUP`)이거나, 명확히 `FAILED`로 확정된 정산 이체의 재시도(새 `PREPARED` `ACCOUNT_TRANSFER`)다(§5.5). 두 경우 모두 원 작업을 `parent_operation_id`로 참조하고 새 기관거래고유번호와 자체 시작 마커를 쓴다. 원 작업은 어떤 경우에도 재전송하지 않는다. **`financial_operation`은 이제 `SETTLEMENT`·`LINKED_ACCOUNT`(둘 다 SSAFY 금융망)에만 쓰인다** — 결제수단·결제·환불(전부 토스페이먼츠)은 각자의 `provider_idempotency_key`로 재시도를 관리하며 이 테이블을 거치지 않는다(§3.5·§3.9·§3.12).

### 5.9 `user.seller_status`

| From | To | 주체 | 전이 전 검사 불변식 |
|---|---|---|---|
| `ACTIVE` | `TEMPORARILY_SUSPENDED` | 관리자 `BUYER_WON` 판정 트랜잭션 | 새 `seller_violation.sequence_no`가 1 또는 2. `sell_suspended_until = now + 7일`(1회) 또는 `+ 30일`(2회). `AVAILABLE` 매물을 `SUSPENDED_BY_POLICY`로 전환 |
| `TEMPORARILY_SUSPENDED` | `TEMPORARILY_SUSPENDED` | 관리자 `BUYER_WON` 판정 트랜잭션 | `sequence_no = 2`. `sell_suspended_until`을 30일 기준으로 갱신 |
| `TEMPORARILY_SUSPENDED` | `ACTIVE` | 정지 만료 스케줄러 | `sell_suspended_until` 경과. `sell_suspended_until`을 NULL로 되돌리고 **매물은 자동 재활성화하지 않는다** |
| `ACTIVE`, `TEMPORARILY_SUSPENDED` | `PERMANENTLY_SUSPENDED` | 관리자 `BUYER_WON` 판정 트랜잭션 | `sequence_no >= 3`. `sell_suspended_until`은 NULL |

판매 제한 중에도 구매, 기존 주문 이행, 채팅, 분쟁 대응은 가능하다. 신규 매물 등록과 기존 매물 활성화만 막는다. `PERMANENTLY_SUSPENDED`에서 나가는 전이는 없다.

---

## 6. 요구사항 추적

`AP-*` ID가 이 ERD의 어디에 실리는지 요약한다. ID의 규범 문장은 요구사항 정의서가 원본이다.

| 요구사항 | 지지하는 엔터티·컬럼·제약 |
|---|---|
| AP-REG-001 ~ AP-REG-007 | `agent`(조건 컬럼 전체, `status`, `version`, `created_at`, `expires_at`), `payment_method.status`·`billing_key`, `ix_agent_expiry`, §4.5의 등록 검증 불변식, §5.2 전이표 |
| AP-REG-010 | `agent.user_id`·`performance_id`·`status`, `ix_agent_user`, §4.5의 공연당 하나 불변식 |
| AP-REG-008 | `payment_method.revocation_requested_at`·`billing_key`, `payment_method.provider_idempotency_key`, `ix_agent_payment_method`, §5.2·§5.7 |
| AP-MATCH-001 ~ AP-MATCH-003 | `ix_agent_candidate`, `ix_listing_match`, `ix_listing_reservation`, `ix_dutch_started`, `listing.created_at`, `agent.created_at` |
| AP-MATCH-004 ~ AP-MATCH-007 | `agent`의 타입 컬럼과 세 JSON 배열, `listing`의 좌석·거래방식·`seller_attested_adjacent`, `user.review_score`, `ix_listing_match` |
| AP-MATCH-008 | `listing.status`(행 잠금 대상), `agent.status` 조건부 갱신, `ux_order_listing`, §5.1·§5.2 |
| AP-MATCH-009 | `listing_dutch`(계산 파라미터), `payment.unit_price`·`total_amount`, `` `order`.price `` |
| AP-PAY-001 | `payment`(`status = REQUESTED`, 금액 스냅샷 4종), `listing`·`agent`의 `PAYMENT_PENDING` |
| AP-PAY-002 | `payment.provider_idempotency_key`·`provider_order_id`·`provider_payment_key`, `ix_payment_method_open` — `Idempotency-Key` 재시도가 1차 복구 수단이라 `financial_operation` 마커가 필요 없다(`docs/integrations/toss-payments-contract.md`) |
| AP-PAY-003 ~ AP-PAY-007 | `payment.status`·`unknown_since`, `ix_payment_recovery`, §5.1·§5.2·§5.3 전이표. 폴링 일정(5·15·30·60·120초)은 더 이상 없다 — 판별 안 되면 즉시 `REVIEW_REQUIRED` |
| AP-PAY-008 | `refund.order_id` NULL + `payment_id` non-null + `cause = APPROVAL_COMPENSATION`, `ux_refund_payment` |
| AP-PAY-009 | `ux_payment_provider_idem`, `ux_payment_provider_order`, `ux_payment_agent`, `ux_order_payment`, `ux_order_listing`, `ux_order_agent`, `ux_idempotency_scope`, `idempotency_record` 전체 |
| AP-PAY-010 | `payment.agent_id`(자동구매 여부 구분), `payment.payment_method_id`(등록 카드로 청구한 경로에서만 non-null — 사람이 사는 경로도 포함한다), `provider_payment_key`(셋 다 채워짐 — 토스페이먼츠는 결제 경로 무관하게 같은 취소 API를 쓴다), `` `order` ``로의 공통 합류 |
| AP-PAY-011 | `refund.provider_idempotency_key`·`provider_cancel_key`(계좌 참조 없음), `payment.provider_payment_key`만으로 취소 대상을 식별 — §3.12·§4.2·§5.6이 "환불은 카드 결제 취소" 규칙을 이 컬럼 구성으로 구현 |
| AP-REC-001 ~ AP-REC-003 | `payment.status`의 `REVIEW_REQUIRED` 해소 전이, `admin_reconciliation_audit`, `ix_payment_recovery`, `ix_agent_expiry`. 재시작 후 재개는 `payment.provider_idempotency_key` 재사용으로 이뤄지며 `financial_operation`을 거치지 않는다 |
| AP-NOTIFY-001 ~ AP-NOTIFY-003 | `notification`(`body`의 비밀값 금지, 커밋 안 저장), API 노출 열의 `비노출` 표시 |
| AP-ORDER-001 ~ AP-ORDER-003 | `` `order`.status ``, `performance_session.starts_at`, `ix_order_autoconfirm`, `settlement` 생성 원자성 |
| AP-ORDER-004 | `settlement`(`linked_account_id`, `amount`, 마커 3종), `linked_account.verified_at`, `ix_settlement_recovery` |
| AP-ORDER-005 ~ AP-ORDER-007 | `refund`(`cause`, `payment_id`를 경유한 `provider_payment_key`), `ux_refund_order`, `ux_refund_payment`, `seller_violation`, `user.seller_status`·`sell_suspended_until`, `listing.SUSPENDED_BY_POLICY`, §5.4·§5.6·§5.9 |
| AP-ORDER-008 | `settlement`의 마커 3종과 유니크 제약(SSAFY 계좌 이체, 변경 없음), `refund.provider_idempotency_key`(토스페이먼츠 카드 취소, 마커 불필요), `financial_operation`(`ACCOUNT_TRANSFER`, `HISTORY_LOOKUP`, `parent_operation_id` — 이제 `SETTLEMENT`/`LINKED_ACCOUNT`에만 쓰인다) |
| `ACC-*`·`PERF-*`·`LIST-*`·`SRCH-*`·`OFFER-*`·`ESCROW-*` | 이 ERD가 담는 영역 밖 요구사항의 추적성은 각 영역 API 명세의 추적성 절이 정본이다. 이 문서는 그 문서들이 선언한 스키마(§3.1 `user`의 계정 컬럼, §3.2 `seat_grade_parsed`, §3.6 `deleted_at`, §3.17 `mime_type`의 `video/mp4`, §3.20–§3.25, §3.34 `performance_seat_zone`의 `PERF-ZONE-001`·`PERF-ZONE-002`, §3.35 `performance_view_hide`의 `PERF-VIEW-008`)만 받아 적는다 |
| AP-TEST-001 ~ AP-TEST-004 | 검증 대상은 `ux_payment_agent`·`ux_order_listing`·`ux_payment_provider_idem`·`ux_payment_provider_order`의 동시성 효과, 마커 컬럼의 재시작 복구, `notification` 행의 커밋 경계 |
