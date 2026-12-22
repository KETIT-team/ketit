# 계정·프로필·리뷰·알림 API 명세

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` (§7.7, §9.4, §10, §11.3)
> 요구사항: `docs/requirements/account-requirements.md` (`ACC-*` 47개. 목록의 정본은 그 문서의 매니페스트 표다)
> ERD: `docs/erd/getit-erd.md` (`user`, `linked_account`, `notification`, `seller_violation`, `point_transaction` 컬럼의 정본)
> 형식 정본: `docs/api/trade-api.md` §1 (공통 규약). 이 문서는 그 규약을 그대로 따르고 다시 정의하지 않는다.
> 작성일: 2026-08-27 · 상태: 동결(freeze)

## 목차

- [1. 범위와 경계](#1-범위와-경계)
- [2. 인증 API](#2-인증-api)
  - [POST /api/auth/signup](#post-apiauthsignup)
  - [POST /api/auth/login](#post-apiauthlogin)
  - [POST /api/auth/refresh](#post-apiauthrefresh)
  - [POST /api/auth/logout](#post-apiauthlogout)
  - [POST /api/auth/password-reset](#post-apiauthpassword-reset)
- [3. 휴대전화 인증 API](#3-휴대전화-인증-api)
  - [POST /api/phone-verifications](#post-apiphone-verifications)
  - [POST /api/phone-verifications/{phoneVerificationId}/check](#post-apiphone-verificationsphoneverificationidcheck)
- [4. 프로필 API](#4-프로필-api)
  - [GET /api/users/me](#get-apiusersme)
  - [PATCH /api/users/me](#patch-apiusersme)
  - [GET /api/users/{userId}](#get-apiusersuserid)
  - [PUT /api/users/me/profile-image](#put-apiusersmeprofile-image)
  - [DELETE /api/users/me/profile-image](#delete-apiusersmeprofile-image)
  - [GET /api/user-images/{key}](#get-apiuser-imageskey)
  - [GET /api/admin/users/{userId}](#get-apiadminusersuserid)
- [5. 리뷰 API](#5-리뷰-api)
  - [POST /api/orders/{orderId}/reviews](#post-apiordersorderidreviews)
  - [GET /api/users/{userId}/reviews](#get-apiusersuseridreviews)
- [6. 판매자 위반 기록 API](#6-판매자-위반-기록-api)
  - [GET /api/users/{userId}/violations](#get-apiusersuseridviolations)
- [7. 알림함 API](#7-알림함-api)
  - [GET /api/notifications](#get-apinotifications)
  - [POST /api/notifications/{notificationId}/read](#post-apinotificationsnotificationidread)
- [8. 연결 계좌·포인트 읽기 API와 기존 엔드포인트에 부가되는 ACC 규칙](#8-연결-계좌포인트-읽기-api와-기존-엔드포인트에-부가되는-acc-규칙)
  - [GET /api/linked-accounts](#get-apilinked-accounts)
  - [GET /api/users/me/points](#get-apiusersmepoints)
- [9. 웹 푸시 구독 API](#9-웹-푸시-구독-api)
  - [GET /api/push/vapid-public-key](#get-apipushvapid-public-key)
  - [POST /api/push/subscriptions](#post-apipushsubscriptions)
  - [DELETE /api/push/subscriptions](#delete-apipushsubscriptions)
  - [GET /api/users/me/notification-settings](#get-apiusersmenotification-settings)
  - [PATCH /api/users/me/notification-settings](#patch-apiusersmenotification-settings)
- [10. 추가 결정](#10-추가-결정)
- [11. 요구사항 추적성](#11-요구사항-추적성)
- [12. 내부 트리거 (엔드포인트 없음)](#12-내부-트리거-엔드포인트-없음)

## 1. 범위와 경계

### 1.1 이 문서가 정의하는 것

회원가입·로그인·토큰 갱신·로그아웃·비밀번호 재설정(`ACC-AUTH-*`), 휴대전화 인증(`ACC-PHONE-*`), 본인 프로필과 공개 프로필(`ACC-PROF-*`), 주문 리뷰(`ACC-REV-*`), 알림함(`ACC-NOTIF-*`), 판매자 제재 상태의 노출과 위반 기록 조회(`ACC-SANCT-*`), 연결 계좌의 **읽기 표면**(`ACC-BANK-*` 중 조회에 해당하는 부분), 포인트 내역의 **읽기 표면**(`ESCROW-PT-*` 중 조회에 해당하는 부분, 2026-09-01 신설), 웹 푸시 구독의 등록·해지와 VAPID 공개키 조회(`ACC-PUSH-*` 중 이 구독 표면에 해당하는 부분, 2026-09-09 신설), 그리고 알림 수단(SMS) 켜기/끄기(`ACC-PUSH-003`, 2026-09-09 신설), 프로필 사진의 등록·교체·삭제와 공개 조회(`ACC-PROF-006`, 2026-09-20 신설)이다. 이 문서가 정의하는 엔드포인트는 정확히 29개다. 휴대전화 인증의 제공자 계약은 `docs/integrations/octomo-contract.md`가 정본이며 여기서 다시 정의하지 않는다.

### 1.2 다른 문서가 정본인 것 (여기서 다시 정의하지 않는다)

| 대상 | 정본 |
|---|---|
| 공통 규약(인증 헤더, 커서 페이지네이션, `version`, `Idempotency-Key`, 시각·금액, 비노출 규칙, 오류 응답 형태) | `docs/api/trade-api.md` §1 |
| 계좌 연결 생성과 1원 인증 개시 | `docs/api/trade-api.md`의 `POST /api/linked-accounts`가 정본 |
| 1원 인증코드 검증 | `docs/api/trade-api.md`의 `POST /api/linked-accounts/{linkedAccountId}/verify`가 정본 |
| 결제수단(정기결제 카드) 등록·목록·교체·해지 | `docs/api/trade-api.md` §2의 네 엔드포인트가 정본 |
| 알림 저장과 발송 경계(결과 트랜잭션 안 저장, 커밋 뒤 릴레이·소비자 발송) | `AP-NOTIFY-001~003` |
| 정산 이체의 실행, 환불(카드 취소)의 실행 | `AP-ORDER-004`·`AP-PAY-011` |
| 판매자 제재의 발생 조건·기간 산정·판정 | `AP-ORDER-006`과 에스크로 주문 요구사항 문서 |
| 매물·주문·분쟁 상태 전이 | 자동구매 API 문서 §4·§5와 에스크로 주문 요구사항 문서 |

### 1.3 이 문서에서 갈리는 두 규율

- **소유 불일치는 403이다.** 오류 코드 규율의 정본은 `docs/requirements/escrow-order-requirements.md` §1.2이며, 타인 소유 리소스에 대한 행위는 존재를 은닉하지 않고 403으로 응답한다(`ACC-AUTH-004`, `AC-ACC-NOTIF-001`, `AC-ACC-REV-001`, `AC-ACC-SANCT-005`). 자동구매 API 문서 §1.1이 자기 금융 리소스에 대해 404를 쓰는 것은 그 문서 소관 리소스의 국소 규칙이며, 이 문서의 계정·알림·리뷰·위반 리소스에는 403을 적용한다.
- **공개 읽기 엔드포인트는 본인 리소스 제한의 대상이 아니다.** `GET /api/users/{userId}`와 `GET /api/users/{userId}/reviews`는 토큰이 없어도 401이 아니고 타인을 조회해도 403이 아니라 200이다(`ACC-AUTH-004`, `ACC-PROF-004`). `Authorization: Bearer <access-token>`을 요구하는 것은 29개 중 **18개**다. 나머지 11개는 토큰을 얻기 전이거나 아예 필요 없는 경로다 — §2의 다섯(가입·로그인·갱신·로그아웃·비밀번호 재설정), §3의 둘(인증 발급·확인), 위 공개 읽기 둘, `GET /api/push/vapid-public-key`(구독을 만들기 전에 필요하고 값 자체가 공개 정보다, 추가 결정 D3), 그리고 `GET /api/user-images/{key}`(프로필 사진 파일 자체가 공개 자원이다, `ACC-PROF-006`).

### 1.4 전역으로 적용되어 엔드포인트마다 반복하지 않는 두 규칙

- **`ACC-AUTH-005`** 액세스 토큰은 발급 후 24시간에 만료되며, 만료 전에 그 토큰 하나만 개별 폐기하는 경로는 없다(404). 로그아웃은 §2의 `POST /api/auth/logout`으로 리프레시 토큰의 세션을 폐기할 뿐 이미 발급된 액세스 토큰을 즉시 무효화하지 않는다. 비밀번호 재설정(§2의 `POST /api/auth/password-reset`)은 그 회원의 세션을 **전부** 폐기하지만, 그것도 이미 발급된 액세스 토큰을 무효화하지는 않는다(`ACC-AUTH-008`). 세션 **목록** 조회와 다중 기기 강제 로그아웃 엔드포인트도 존재하지 않는다(404) — `ACC-AUTH-006`·`ACC-AUTH-007`이 정의하는 것은 갱신과 자기 세션 하나의 폐기뿐이다.
- **`ACC-SANCT-002`** 구매자 측 엔드포인트는 `seller_status`를 읽지 않는다. 이 문서의 어떤 엔드포인트도 제재 검사를 하지 않으며, 제재 검사가 걸리는 판매자 행위 엔드포인트의 목록은 `AP-ORDER-006`이 정본이다.

### 1.5 제재로 인한 권한 거부 응답의 형태 (`ACC-SANCT-003`)

`AP-ORDER-006`이 금지한 판매자 행위가 거부될 때, 응답 본문은 공통 오류 형태에 두 필드를 더한다. **이 형태는 이 문서 밖의 판매자 행위 엔드포인트에도 그대로 적용되는 전역 규칙이며, 거부는 어떤 상태도 바꾸지 않는다.**

```json
{
  "code": "SELLER_SUSPENDED",
  "message": "판매 정지 상태에서는 이 작업을 할 수 없습니다.",
  "fieldErrors": [],
  "sellerStatus": "TEMPORARILY_SUSPENDED",
  "sellSuspendedUntil": "2026-09-03T18:00:00+09:00"
}
```

`seller_status = PERMANENTLY_SUSPENDED`인 경우 `sellSuspendedUntil`은 `null`이다(`ACC-SANCT-001`).

### 1.6 프로필 표현 두 가지 (`ACC-PROF-004` 정본)

프로필 읽기는 **필드 집합이 다른 두 표현**으로 갈린다. 같은 응답에서 요청자 신원에 따라 필드를 빼지 않는다.

| 표현 | 필드 | 쓰이는 곳 |
|---|---|---|
| 공개 표현 | `id`, `nickname`, `reviewScore`, `encoreVibeScore`, `sellerStatus`, `sellerCancelledOrderCount`, `profileImageUrl` | `GET /api/users/{userId}` |
| 본인 표현 | 공개 표현의 일곱 필드 + `email`, `phoneNumber`, `phoneVerified`, `sellSuspendedUntil`, `reactivationPendingListingCount`, `pointBalance`, `version` | `GET /api/users/me`, `PATCH /api/users/me`, `GET /api/admin/users/{userId}` |

- `reviewScore`는 리뷰가 하나도 없으면 `null`이다(`ACC-REV-006`). 값이 있으면 소수점 둘째 자리까지의 숫자다(`user.review_score`, `DECIMAL(3,2)`).
- `encoreVibeScore`는 0~100 정수이고 리뷰가 없어도 `null`이 아니라 baseline 50이다(`ACC-VIBE-001`). `reviewScore`와 달리 전체 재계산이 아니라 리뷰 한 건마다 고정 가감치만큼 증분되는 별도 값이다.
- `sellerCancelledOrderCount`는 그 판매자의 `CANCELLED` 주문 집계이며 별도 컬럼이 아니다(`ACC-PROF-005`).
- `profileImageUrl`은 `user.profile_image_key`가 있으면 `/api/user-images/{key}`, 없으면 `null`이다(`ACC-PROF-006`). 회원 번호로 주소를 만들지 않으므로 이 필드가 유일한 조회 경로다.
- `reactivationPendingListingCount`는 그 판매자의 `SUSPENDED_BY_POLICY` 매물 수 집계다(`ACC-SANCT-004`).
- `pointBalance`는 `user.point_balance`를 그대로 노출한다(`ESCROW-PT-003`). 내역은 `GET /api/users/me/points`로 따로 조회하며 공개 표현에는 없다.
- **계좌 정보, 결제수단, 주문 내역, 위반 기록은 두 표현 어디에도 넣지 않는다**(`ACC-PROF-004`). 위반 기록은 §6의 전용 엔드포인트로만 읽는다.
- 비밀번호 원문과 해시는 어떤 응답에도 없다(`ACC-AUTH-002`).

### 1.7 추가 컬럼과 추가 테이블 (근거 명시)

기존 ERD에 없지만 이 문서의 엔드포인트가 요구하는 것들이다. 관례는 기존 ERD와 같다(PK는 `id BIGINT AUTO_INCREMENT`, 시각은 `DATETIME(6)`, enum은 `VARCHAR` + 애플리케이션 검증).

| 대상 | 변경 | 근거 |
|---|---|---|
| `user.email` | `VARCHAR(120) NOT NULL`, `ux_user_email` | `ACC-AUTH-001`(유일한 이메일), `ACC-AUTH-003`(로그인 식별자) |
| `user.password_hash` | `VARCHAR(100) NOT NULL`, 비노출 | `ACC-AUTH-002`(솔트 포함 단방향 해시만 저장) |
| `user.phone_number` | ERD의 `NOT NULL`을 **NULL 허용으로 바꾼다** | `ACC-AUTH-001`(가입 시 휴대전화 인증을 요구하지 않는다) |
| `user.phone_verified_at` | `DATETIME(6) NULL`, `ux_user_phone_verified (phone_number)`는 `phone_verified_at`이 non-null인 행에만 적용되는 애플리케이션 유일성 | `ACC-PHONE-001`(검증 성공 시각 기록), `ACC-PHONE-003`(인증된 번호는 계정 하나에만 속한다) |
| `user.review_score` | ERD의 `NOT NULL DEFAULT 0.00`을 **NULL 허용으로 바꾸고 기본값을 NULL로 한다** | `ACC-PROF-001`·`ACC-REV-006`. 0.00으로 초기화하면 신규 판매자가 최저 평점으로 보이고 `min_seller_review_score` 비교가 오염된다 |
| `user.encore_vibe_score` | `INT NOT NULL DEFAULT 50` | `ACC-VIBE-001`(등급 표시용 0~100 점수, baseline 50에서 리뷰 점수별 고정 가감치로 증분). `review_score`와 별개 컬럼이라 원본 §7.7의 "리뷰 평균 직접 차감 금지"와 무관하다 |
| `user.role` | `VARCHAR(20) NOT NULL DEFAULT 'USER'`, 비노출 | `ACC-AUTH-004`. 로그인·갱신 응답이 `role`을 싣는데 ERD §3.1에 그 값을 둘 자리가 없었다. 컬럼이 없으면 로그인이 항상 `USER`를 반환해 `/api/admin/**` 경로에 아무도 도달할 수 없다. `ADMIN`은 이 컬럼을 직접 쓰는 초기 데이터로만 부여하며 승격 엔드포인트는 만들지 않는다 |
| `user.version` | `INT NOT NULL DEFAULT 0` | `ACC-PROF-002`(닉네임 변경은 정수 `version` 동반). ERD §3.1은 `seller_status`만 보고 `version`을 두지 않았으나, 닉네임이 사용자 변경 대상이 되면서 필요해졌다. `seller_status`·`sell_suspended_until`을 바꾸는 경로(제재 판정, 만료 스케줄러)는 이 토큰을 요구하지 않으며 증가시키지도 않는다 |
| `phone_verification` (테이블) | `id`, `user_id?`, `purpose`, `phone_number`, `code`, `expires_at`, `verified_at?`, `check_count INT NOT NULL DEFAULT 0`, `consumed_at?`, `created_at`, 인덱스 `ix_phone_verification_user (user_id, created_at)`·`ix_phone_verification_phone (phone_number, created_at)` | `ACC-PHONE-002`(접두사 + 6자리·5분 만료·두 상한)·`ACC-PHONE-005`(목적별 소진)를 성립시키려면 코드 원문·목적·확인 시각·조회 횟수를 영속해야 한다. **코드는 해시가 아니라 원문으로 둔다** — 확인이 제공자 조회 요청의 본문으로 코드를 그대로 넘긴다. 컬럼의 정본은 `docs/erd/getit-erd.md` §3.20 |
| `user_session` (신규 테이블) | `id`, `user_id`, `refresh_token_hash`, `expires_at`, `revoked_at?`, `created_at`, 유니크 `ux_user_session_token (refresh_token_hash)`, 인덱스 `ix_user_session_user (user_id, revoked_at)` | `ACC-AUTH-006`(회전형 리프레시 토큰)·`ACC-AUTH-007`(로그아웃 폐기)를 성립시키려면 세션의 존재·만료·폐기 여부를 영속해야 한다. 토큰 원문은 저장하지 않고 해시만 둔다. 수정 대상 컬럼이 `revoked_at` 하나뿐이라 `version`을 두지 않는다 |
| `review` (신규 테이블) | `id`, `order_id`, `reviewer_id`, `seller_id`, `score`, `comment?`, `created_at`. `ux_review_order (order_id)` | 공유 계약 §3이 이름과 컬럼을 고정한 테이블이다. 수정·삭제가 없으므로 `version`과 `updated_at`을 두지 않는다(`ACC-REV-004`) |

---

## 2. 인증 API

### POST /api/auth/signup

이메일·비밀번호·닉네임과 **소유 확인을 마친 휴대전화 인증 건**으로 회원 1건을 만든다.

- **목적**: 계정 생성.
- **액터**: 비로그인 방문자. 인증 불필요.
- **소유 조건**: 없음(새 계정을 만드는 요청이다). `seller_status`·`review_score`를 요청으로 지정하는 파라미터는 존재하지 않는다.
- **헤더**: 없음. `Idempotency-Key`를 요구하지 않는다 — 가입 응답이 걸려 있는 트랜잭션 안에는 외부 호출이 없다. 아래 부수효과의 금융망 호출은 **커밋된 뒤**에 일어나고 그 결과가 응답을 바꾸지 않는다.
- **`version`**: 없음(새 행은 `version = 0`).

요청

```json
{
  "email": "buyer01@example.com",
  "password": "getit-demo-2026",
  "nickname": "김구매",
  "phoneVerificationId": 88,
  "code": "GETIT 482913"
}
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `email` | Y | 이메일 형식, 최대 120자. 위반 시 422 `VALIDATION_FAILED` |
| `password` | Y | 8–72자이면서 UTF-8로 72바이트 이하(bcrypt가 72바이트까지만 본다. 한글은 한 자가 3바이트다). **저장·응답·알림·로그 어디에도 원문을 남기지 않는다**(`ACC-AUTH-002`) |
| `nickname` | Y | 1–30자. 위반 시 422 `VALIDATION_FAILED` |
| `phoneVerificationId` | Y | §3에서 발급받아 소유 확인을 마친 `purpose = SIGNUP` 인증 건의 `id`. 누락은 422 `VALIDATION_FAILED` |
| `code` | Y | 그 인증 건의 발급 응답에 실려 있던 `code` 원문(접두사 포함). **인증 건의 소유 증표다** — id는 순차 정수라 그것만으로는 소유를 증명하지 못한다. 불일치는 403 `FORBIDDEN`(`ACC-PHONE-002`). 누락은 422 `VALIDATION_FAILED` |

응답 `201 Created` — §1.6의 본인 표현

```json
{
  "id": 501,
  "nickname": "김구매",
  "email": "buyer01@example.com",
  "phoneNumber": "01012345678",
  "phoneVerified": true,
  "reviewScore": null,
  "encoreVibeScore": 50,
  "sellerStatus": "ACTIVE",
  "sellSuspendedUntil": null,
  "sellerCancelledOrderCount": 0,
  "reactivationPendingListingCount": 0,
  "pointBalance": 0,
  "version": 0
}
```

액세스 토큰은 이 응답에 담지 않는다. 가입 직후 클라이언트는 `POST /api/auth/login`을 호출한다. 토큰 발급 경로를 하나로 두어 만료 계산과 실패 처리를 한 곳에 모은다.

상태·`version` 선행조건

`phoneVerificationId`가 가리키는 인증 건은 아래 조건을 **적힌 순서대로** 만족해야 한다(`ACC-AUTH-001`, `ACC-PHONE-002`, `ACC-PHONE-005`). 순서가 계약의 일부다 — 시도 상한이 코드 대조보다 앞이고 코드 대조가 나머지보다 앞이라, 코드를 모르는 호출자는 그 뒤의 어떤 상태도 알아내지 못하고 시도 횟수도 무한하지 않다.

- `check_count < 10`이어야 한다. 초과는 429 `RATE_LIMITED`이고 코드 대조도 하지 않는다 — §3의 확인과 같은 상한을 같은 칸으로 센다(`ACC-PHONE-002`).
- `code`가 그 인증 건의 코드와 **정확히 같아야 한다.** 다르면 403 `FORBIDDEN`이고 인증 건은 소진되지 않으며 그 밖의 어떤 상태도 응답에서 구별되지 않는다. 이 경로도 **`check_count`를 1 올린 채 거절하며 그 증가는 가입 트랜잭션과 별개로 커밋된다** — 그래야 추측이 인증 건당 10회로 묶인다(`ACC-PHONE-002`).
- `purpose = 'SIGNUP'`이어야 한다. 다른 목적의 건은 404 `PHONE_VERIFICATION_NOT_FOUND`다 — 소유자 개념이 없으니 403이 아니고, 가입 화면에서 도달할 수 없는 id이니 409도 아니다.
- `consumed_at IS NULL`이어야 한다. 이미 가입에 쓰였거나 새 발급으로 밀려난 건은 409 `PHONE_CODE_DISCARDED`다.
- `verified_at IS NOT NULL`이어야 한다. 아직 문자가 확인되지 않았으면 409 `PHONE_NOT_VERIFIED`다. **소진 판정이 이보다 앞이다** — 확인되기 전에 새 발급으로 밀려난 건은 소진이자 미확인이며, 그 경우 응답은 `PHONE_CODE_DISCARDED`다. 관측 가능한 차이이므로 순서가 계약이다.
- `verified_at + 10분 > now`여야 한다. 지났으면 409 `PHONE_CODE_EXPIRED`이고 새 인증부터 다시 한다. **만료 기준이 `expires_at`이 아니라 `verified_at`이다** — 발급 후 5분은 문자를 보내기까지의 시간이고, 이 10분은 확인을 마치고 가입 화면을 채우는 시간이다.

인증 건은 **배타 행 잠금으로 읽는다.** 같은 `phoneVerificationId`로 동시에 들어온 두 가입이 평범한 조회로는 둘 다 미소진 상태를 보고 통과해, 같은 번호가 서로 다른 두 계정에 인증된 채로 남는다(`ACC-PHONE-003` 위반). `user`에 번호 유니크 제약이 없어 아무도 중재하지 않는다.

멱등성: 해당 없음. 같은 이메일·닉네임의 재요청은 409이며 `user`를 만들지 않는다. **같은 인증 건의 재요청도 409 `PHONE_CODE_DISCARDED`다** — 첫 가입이 그 건을 소진했다.

부수효과: 데모 계좌 자동 개설

가입 트랜잭션이 **커밋된 뒤** 서버가 그 회원 명의의 수시입출금 계좌를 금융망에 열고 1원 인증까지 끝낸다. 데모에서 정산을 받아 보려면 연결계좌가 있어야 하는데, 사용자가 쓸 만한 계좌번호를 구할 방법이 없기 때문이다.

- **새 규칙이 아니다.** 절차는 `POST /api/linked-accounts`와 `POST /api/linked-accounts/{id}/verify`가 하는 것과 글자 그대로 같고(`trade-api.md` §2), `ACC-BANK-001~004`와 `financial_operation` 마커 규율을 그대로 지나간다. 1원도 실제로 나간다. 서버가 대신하는 것은 **사람이 은행 앱에서 적요를 읽어 옮겨 적는 한 걸음**뿐이며, 그것이 가능한 이유는 그 계좌를 우리가 열어 거래내역 조회 권한이 있기 때문이다. 사용자 소유 계좌에는 통하지 않는다.
- **실패는 응답을 바꾸지 않는다.** 금융망이 어떤 이유로든 실패해도 가입은 `201`이고 회원은 남는다. 재시도하는 주체는 없다. 수동 연결 경로는 열려 있지만 데모 회원은 쓸 만한 계좌번호를 구할 수 없으므로, 계좌 개설이 실패한 회원은 사실상 매물을 올리지 못한다(`ACC-BANK-005`).
- 인증코드를 읽지 못하면 **인증 대기 상태의 연결계좌**가 남는다. 사용자가 그 화면에서 코드를 넣어 끝낼 수 있다.
- 이미 인증된 연결계좌가 있는 회원에게는 아무 일도 하지 않는다.
- 끄려면 `getit.ssafy.auto-open-account=false`. 상품 번호(`getit.ssafy.demand-deposit-product`)가 `apiKey`에 없으면 계좌 개설만 거절되고 가입은 정상이다.
- **예금주명이 실명이 아니다.** 금융망 회원 이름이 이메일 로컬파트에서 파생되므로 `holder_name`에 `buyer01`처럼 박힌다. `holder_name`의 정본은 제공자 응답이라(`AC-ACC-BANK-002`) 우리가 덮어쓰지 않는다.

부수 효과

1. `user` 1건을 `seller_status = 'ACTIVE'`, `sell_suspended_until = NULL`, `review_score = NULL`, `version = 0`으로 커밋하고, `phone_number`에 인증 건의 번호를, `phone_verified_at`에 가입 시각을 함께 기록한다(`ACC-AUTH-001`, `ACC-PHONE-003`, `ACC-PROF-001`).
2. `password_hash`에 솔트를 포함한 단방향 해시만 기록한다(`ACC-AUTH-002`).
3. 같은 트랜잭션에서 그 `phone_verification` 행을 소진한다(`consumed_at = now`, `ACC-PHONE-005`).
4. 알림·SMS·외부 호출이 없다. 제공자 조회는 §3의 확인 요청에서 이미 끝났다. 계좌 연결과 결제수단 등록은 여전히 요구하지 않는다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 본문 파싱 실패, 스키마에 없는 필드 |
| `FORBIDDEN` | 403 | `code`가 그 인증 건의 코드와 다름. 남의 티켓을 내민 것이다 |
| `PHONE_VERIFICATION_NOT_FOUND` | 404 | 그런 인증 건이 없거나 `purpose`가 `SIGNUP`이 아님 |
| `EMAIL_DUPLICATE` | 409 | 이미 사용 중인 이메일(`ux_user_email`) |
| `NICKNAME_DUPLICATE` | 409 | 이미 사용 중인 닉네임(`ux_user_nickname`) |
| `PHONE_NOT_VERIFIED` | 409 | 아직 소유 확인이 성립하지 않은 인증 건 |
| `PHONE_CODE_DISCARDED` | 409 | 이미 소진된 인증 건(가입 완료 또는 새 발급으로 밀려남) |
| `PHONE_CODE_EXPIRED` | 409 | 소유 확인 후 10분 경과 |
| `PHONE_NUMBER_TAKEN` | 409 | 가입 직전에 다른 계정이 같은 번호를 인증함 |
| `VALIDATION_FAILED` | 422 | 이메일 형식·비밀번호 길이·닉네임 길이 위반, `phoneVerificationId`·`code` 누락. `user` 미생성 |
| `RATE_LIMITED` | 429 | 그 인증 건의 `check_count`가 10에 도달함. 코드 대조 없이 거절한다 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-AUTH-001, ACC-AUTH-002, ACC-PHONE-002, ACC-PHONE-003, ACC-PHONE-005, ACC-PROF-001

### POST /api/auth/login

이메일·비밀번호를 검증해 액세스 토큰 1개를 발급한다.

- **목적**: 토큰 발급.
- **액터**: 비로그인 방문자. 인증 불필요.
- **소유 조건**: 없음.
- **헤더**: 없음.
- **`version`**: 없음.

요청

```json
{
  "email": "buyer01@example.com",
  "password": "getit-demo-2026"
}
```

응답 `200 OK`

```json
{
  "accessToken": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiI1MDEiLCJyb2xlIjoiVVNFUiJ9.4Qc0m1zVn8Hh3Yk",
  "tokenType": "Bearer",
  "expiresAt": "2026-08-28T18:00:00+09:00",
  "refreshToken": "rt_9f1e7c2a4b3d4e6f8a90b1c2d3e4f5a6",
  "refreshTokenExpiresAt": "2026-09-10T18:00:00+09:00",
  "userId": 501,
  "role": "USER"
}
```

- `expiresAt`은 발급 시각 + 24시간이다(`ACC-AUTH-005`).
- `refreshToken`은 불투명 문자열이며 DB에는 해시만 저장된다(`ACC-AUTH-006`). `refreshTokenExpiresAt`은 발급 시각 + 14일이다.
- `role`은 `USER` 또는 `ADMIN`이다. `ADMIN`은 초기 데이터로만 부여하며 **권한 승격 엔드포인트는 존재하지 않는다**(그 경로 호출은 404, `ACC-AUTH-004`).

상태·`version` 선행조건: 없음.

멱등성: 해당 없음. 같은 자격증명으로 두 번 로그인하면 서로 다른 액세스 토큰·리프레시 토큰 두 쌍이 발급되고, 두 세션은 서로를 폐기하지 않은 채 각자의 만료까지 유효하다(`ACC-AUTH-006`의 다중 기기 로그인 허용).

부수 효과

1. `user_session` 1건을 `refresh_token_hash`, `expires_at = now + 14일`, `revoked_at = NULL`로 커밋한다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 본문 파싱 실패, 스키마에 없는 필드 |
| `AUTHENTICATION_FAILED` | 401 | **존재하지 않는 이메일과 틀린 비밀번호를 구분하지 않는 단일 응답.** 본문과 응답 시간 어느 쪽으로도 계정 존재 여부를 알 수 없다(`ACC-AUTH-003`) |
| `RATE_LIMITED` | 429 | 로그인 시도 제한 초과(`ACC-AUTH-009`). 맞는 비밀번호도 거절하며 가입되지 않은 이메일도 같은 응답이다 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

계정 열거를 막기 위해 존재하지 않는 이메일에 대해서도 비밀번호 해시 비교와 같은 비용의 더미 연산을 수행한 뒤 같은 본문을 반환한다.

- **요구사항**: ACC-AUTH-002, ACC-AUTH-003, ACC-AUTH-004, ACC-AUTH-005, ACC-AUTH-006, ACC-AUTH-009

### POST /api/auth/refresh

리프레시 토큰으로 액세스 토큰을 갱신하고, 같은 트랜잭션에서 리프레시 토큰을 회전시킨다.

- **목적**: 재로그인 없이 접속 유지.
- **액터**: 유효한 리프레시 토큰을 가진 누구나. `Authorization` 헤더는 검사하지 않는다 — 액세스 토큰이 이미 만료된 상태에서 호출하는 경로이기 때문이다.
- **소유 조건**: 리프레시 토큰 자체가 세션을 특정한다. 별도의 사용자 식별 파라미터는 없다.
- **헤더**: 없음.
- **`version`**: 없음(`user_session`은 `version`을 두지 않는다).

요청

```json
{ "refreshToken": "rt_9f1e7c2a4b3d4e6f8a90b1c2d3e4f5a6" }
```

응답 `200 OK`

```json
{
  "accessToken": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiI1MDEiLCJyb2xlIjoiVVNFUiJ9.7Nd2p0xUm6Gg1Xj",
  "tokenType": "Bearer",
  "expiresAt": "2026-08-29T09:40:00+09:00",
  "refreshToken": "rt_3c8b6a1f2e9d4c7b5a01f2e3d4c5b6a7",
  "refreshTokenExpiresAt": "2026-09-11T09:40:00+09:00",
  "userId": 501,
  "role": "USER"
}
```

새 `refreshToken`은 이전 값과 다르다. 이전 토큰은 이 응답과 같은 트랜잭션에서 즉시 폐기되며 재사용할 수 없다(`ACC-AUTH-006` 회전).

상태 선행조건

- 제출된 토큰의 해시로 `user_session`이 조회되지 않으면 404 `REFRESH_TOKEN_NOT_FOUND`다.
- `expires_at <= now`이면 409 `REFRESH_TOKEN_EXPIRED`이고 새 토큰을 발급하지 않는다.
- `revoked_at IS NOT NULL`(이미 회전·로그아웃으로 폐기됨. 재사용 포함)이면 409 `REFRESH_TOKEN_REVOKED`이고 새 토큰을 발급하지 않는다. **탈취된 토큰의 재사용을 감지해 그 사용자의 다른 세션까지 연쇄 폐기하는 기능은 만들지 않는다**(6주 데모 범위 밖).

멱등성: 해당 없음. 회전이 재전송을 막는다 — 같은 리프레시 토큰으로 다시 요청하면 409 `REFRESH_TOKEN_REVOKED`다.

부수 효과

1. 같은 트랜잭션에서 제출된 세션의 `revoked_at = now`를 기록하고, 같은 `user_id`로 새 `user_session`(`expires_at = now + 14일`)을 커밋한다.
2. 새 액세스 토큰을 발급한다. 만료는 발급 시각 + 24시간이다(`ACC-AUTH-005`, 세션의 남은 수명과 무관하게 매번 24시간).

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 본문 파싱 실패, 스키마에 없는 필드 |
| `REFRESH_TOKEN_NOT_FOUND` | 404 | 그런 세션이 없음(형식이 맞지 않는 값 포함) |
| `REFRESH_TOKEN_EXPIRED` | 409 | 발급 후 14일 경과 |
| `REFRESH_TOKEN_REVOKED` | 409 | 이미 회전·로그아웃으로 폐기됨(재사용 시도 포함) |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-AUTH-005, ACC-AUTH-006

### POST /api/auth/logout

리프레시 토큰에 대응하는 세션을 폐기한다.

- **목적**: 리프레시 갱신을 더 이상 쓸 수 없게 만든다.
- **액터**: 리프레시 토큰을 가진 누구나. `Authorization` 헤더는 요구하지 않는다.
- **소유 조건**: 리프레시 토큰 자체가 세션을 특정한다.
- **헤더**: 없음.
- **`version`**: 없음.

요청

```json
{ "refreshToken": "rt_3c8b6a1f2e9d4c7b5a01f2e3d4c5b6a7" }
```

응답 `200 OK`

```json
{ "loggedOut": true }
```

상태 선행조건: 없다. 존재하지 않거나 이미 폐기·만료된 토큰을 제출해도 200이고 상태 변경은 없다(`ACC-AUTH-007`, 자연 멱등).

멱등성: 자연 멱등. 같은 토큰으로 몇 번을 반복해도 결과는 같다.

부수 효과

1. 제출된 해시로 `revoked_at IS NULL`인 `user_session`을 찾으면 `revoked_at = now`를 기록한다. 없으면 DB 쓰기가 없다.
2. **이미 발급된 액세스 토큰은 무효화되지 않는다.** 그 토큰은 `ACC-AUTH-005`에 따라 자신의 24시간 만료까지 그대로 유효하다. 이 세션으로 갱신을 시도하면 이후 `POST /api/auth/refresh`가 404 또는 409로 거부한다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 본문 파싱 실패, 스키마에 없는 필드 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-AUTH-005, ACC-AUTH-007

### POST /api/auth/password-reset

휴대전화 소유를 증명한 인증 건으로 비밀번호를 바꾸고 그 회원의 세션을 전부 폐기한다.

- **목적**: 로그인하지 못하는 회원이 계정을 되찾는다.
- **액터**: 비로그인 방문자. 인증 불필요 — 로그인할 수 없는 사람을 위한 경로이므로 `Authorization`을 요구하면 성립하지 않는다.
- **소유 조건**: 인증 건의 `code`가 소유 증표다. 이메일도 회원 식별자도 요청에 없다 — 인증된 번호는 계정 하나에만 속하므로(`ACC-PHONE-003`) 번호만으로 회원이 유일하게 정해지고, 이메일까지 잊은 회원도 들어올 수 있어야 한다.
- **헤더**: 없음. `Idempotency-Key`를 요구하지 않는다(외부 금융망 호출이 없다).
- **`version`**: 없음. 비밀번호 교체는 `user.version`을 올리지 않는다 — 낙관적 잠금의 대상은 §1.6의 프로필 편집이고, 이 요청의 경합 중재자는 인증 건의 소진이다.

요청

```json
{
  "phoneVerificationId": 91,
  "code": "GETIT 482913",
  "newPassword": "getit-demo-2026-new"
}
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `phoneVerificationId` | Y | §3에서 발급받아 소유 확인을 마친 `purpose = PASSWORD_RESET` 인증 건의 `id`. 누락은 422 `VALIDATION_FAILED` |
| `code` | Y | 그 인증 건의 발급 응답에 실려 있던 `code` 원문(접두사 포함). **인증 건의 소유 증표다** — id는 순차 정수라 그것만으로는 소유를 증명하지 못한다. 불일치는 403 `FORBIDDEN`(`ACC-PHONE-002`). 누락은 422 `VALIDATION_FAILED` |
| `newPassword` | Y | `password`와 같은 길이 규칙(§2 가입). 위반은 422 `VALIDATION_FAILED`. **저장·응답·알림·로그 어디에도 원문을 남기지 않는다**(`ACC-AUTH-002`). 확인 입력(재입력) 필드는 받지 않는다 — 오타 방지는 화면의 장치이지 서버가 판정할 계약이 아니다 |

응답 `200 OK` — **본문 없음**

토큰을 발급하지 않는다. 클라이언트는 새 비밀번호로 `POST /api/auth/login`을 호출한다. 가입과 같은 이유다 — 토큰 발급 경로를 하나로 두어 만료 계산과 실패 처리를 한 곳에 모은다.

상태·`version` 선행조건

`phoneVerificationId`가 가리키는 인증 건은 아래 조건을 **적힌 순서대로** 만족해야 한다(`ACC-AUTH-008`, `ACC-PHONE-002`, `ACC-PHONE-005`). **순서가 가입(`POST /api/auth/signup`)과 반대이며 그것이 계약의 일부다.**

- `purpose = 'PASSWORD_RESET'`이어야 한다. 다른 목적의 건은 404 `PHONE_VERIFICATION_NOT_FOUND`이고 **존재하지 않는 id와 구별되지 않는다.** 가입 절과 달리 목적 판정이 코드 대조보다 앞이다 — 뒤에 두면 아무 id에 아무 코드나 넣어 보는 것만으로 **확인 상한을 태우지 않고** 그 id의 존재를 알아내는 오라클이 생기고, id가 순차 정수라 전수 조사가 공짜가 된다.
- 그 건의 확인 횟수가 상한(10회) 미만이어야 한다. 이미 넘겼으면 429 `RATE_LIMITED`이고 **코드 대조를 하지 않는다** — 뒤에 두면 상한에 걸린 건이 "코드가 맞았다/틀렸다"를 계속 흘린다.
- `code`가 그 인증 건의 코드와 **정확히 같아야 한다.** 다르면 403 `FORBIDDEN`이고 비밀번호는 바뀌지 않으며 인증 건도 소진되지 않는다. **이 실패는 확인 상한을 1 소모하고 그 증가는 403과 함께 되돌려지지 않는다** — 되돌리면 추측이 공짜가 되어 상한이 성립하지 않는다.
- `consumed_at IS NULL`이어야 한다. 이미 재설정에 쓰였거나 새 발급으로 밀려난 건은 409 `PHONE_CODE_DISCARDED`다.
- `verified_at IS NOT NULL`이어야 한다. 아직 문자가 확인되지 않았으면 409 `PHONE_NOT_VERIFIED`다. 가입과 마찬가지로 **소진 판정이 이보다 앞이다** — 확인 전에 밀려난 건은 `PHONE_CODE_DISCARDED`로 답한다.
- `verified_at + 10분 > now`여야 한다. 지났으면 409 `PHONE_CODE_EXPIRED`이고 새 인증부터 다시 한다. 가입과 같은 기준이다.
- 그 번호로 가입해 인증을 마친 `user`가 1건 있어야 한다. 없으면 404 `ACCOUNT_NOT_FOUND`다. **계정 열거가 아니다** — 이 응답은 코드 대조를 통과한 사람, 즉 그 번호의 소유를 이미 증명한 사람에게만 도달하고, 자기 번호가 가입에 쓰였는지는 본인이 알 자격이 있는 사실이다. 번호 발급 단계에서 이 사실을 숨기는 이유는 `ACC-PHONE-005`에 있다.

인증 건은 코드 대조를 통과한 뒤 **배타 행 잠금으로 다시 읽는다.** 가입과 같은 이유다(`ACC-PHONE-003`). 다시 읽을 때 `code`와 `purpose`를 가입 절과 같은 순서(코드 → 목적)로 한 번 더 대조하지만, 위 세 단계를 이미 통과한 요청만 여기 도달하므로 그 두 비교는 어떤 응답도 새로 만들지 않는다 — 위 목록이 관측 가능한 순서의 전부다.

멱등성: 없음. 성공한 요청이 그 인증 건을 소진하므로 같은 본문의 재요청은 409 `PHONE_CODE_DISCARDED`이고 비밀번호는 한 번만 바뀐다. 재시도하려면 §3에서 새 인증 건을 발급받는다.

부수 효과

1. 그 번호로 인증된 `user`의 `password_hash`를 새 비밀번호의 단방향 해시로 교체한다(`ACC-AUTH-002`). `email`·`nickname`·`phone_number`·`version`은 바뀌지 않는다.
2. 같은 트랜잭션에서 그 `phone_verification` 행을 소진한다(`consumed_at = now`, `ACC-PHONE-005`).
3. **같은 트랜잭션에서 그 회원의 살아 있는 `user_session`을 전부 폐기한다**(`revoked_at = now`, `ACC-AUTH-008`). 다른 회원의 세션은 한 건도 건드리지 않는다. 계정을 빼앗긴 회원이 되찾는 경로인데 공격자가 쥔 리프레시 토큰이 살아 있으면 되찾은 것이 아니다. **이미 발급된 액세스 토큰은 여기서도 무효화되지 않는다** — 그 토큰은 `ACC-AUTH-005`에 따라 자신의 24시간 만료까지 유효하고, 그 창을 닫는 경로는 설계상 존재하지 않는다.
4. **같은 트랜잭션에서 그 회원의 `push_subscription`을 전부 지운다**(`ACC-AUTH-008`). 구독은 세션 없이도 그 기기로 알림을 보내므로 세션 폐기만으로는 공격자 브라우저의 알림이 멈추지 않는다. 회원 자신의 기기는 다음 로그인 뒤 다시 등록된다. `password_changed_at`을 적어 그 전에 발급된 액세스 토큰의 구독 등록을 401로 거절한다.
5. **같은 트랜잭션에서 그 회원의 끝나지 않은 `CHANGE` 인증 건을 소진한다**(`ACC-AUTH-008`). 뒤이은 확인은 409 `PHONE_CODE_DISCARDED`다.
6. 토큰을 발급하지 않고 세션을 만들지 않는다. 알림·SMS·외부 호출도 없다 — 제공자 조회는 §3의 확인 요청에서 이미 끝났다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 본문 파싱 실패, 스키마에 없는 필드 |
| `FORBIDDEN` | 403 | `code`가 그 인증 건의 코드와 다름. 확인 상한을 1 소모하고 그 증가는 유지된다 |
| `PHONE_VERIFICATION_NOT_FOUND` | 404 | 그런 인증 건이 없거나 `purpose`가 `PASSWORD_RESET`이 아님(두 경우가 구별되지 않는다) |
| `ACCOUNT_NOT_FOUND` | 404 | 그 번호로 가입해 인증을 마친 계정이 없음 |
| `PHONE_NOT_VERIFIED` | 409 | 아직 소유 확인이 성립하지 않은 인증 건 |
| `PHONE_CODE_DISCARDED` | 409 | 이미 소진된 인증 건(재설정 완료 또는 새 발급으로 밀려남) |
| `PHONE_CODE_EXPIRED` | 409 | 소유 확인 후 10분 경과 |
| `VALIDATION_FAILED` | 422 | `newPassword` 길이 위반, `phoneVerificationId`·`code` 누락. 비밀번호 미변경 |
| `RATE_LIMITED` | 429 | 그 인증 건의 확인 상한(10회) 초과. 코드 대조를 하지 않는다 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-AUTH-002, ACC-AUTH-005, ACC-AUTH-008, ACC-AUTH-009, ACC-PHONE-002, ACC-PHONE-003, ACC-PHONE-005

---

## 3. 휴대전화 인증 API

**서버가 문자를 보내지 않는다.** 회원이 발급받은 코드를 대표번호 `1666-3538`로 **직접 발신**하고, 서버는 회원이 "인증 확인"을 누른 시점에 제공자를 한 번 조회해 그 발신 사실을 확인한다(MO 방식, `ACC-PHONE-001`). 증명하는 것은 "코드를 안다"가 아니라 **"그 번호에서 발신했다"**이며, 그래서 코드는 비밀이 아니고 발급 응답에 그대로 실린다. 제공자 계약과 오류 매핑의 정본은 `docs/integrations/octomo-contract.md`다.

인증 건은 발급 시점에 `SIGNUP` · `CHANGE` · `PASSWORD_RESET` 중 하나의 목적을 갖는다(`ACC-PHONE-005`). **`CHANGE`만 로그인한 회원의 것이고 나머지 둘은 로그인 전 경로다.** `PASSWORD_RESET` 건을 소진하는 것은 §2의 `POST /api/auth/password-reset`이다(`ACC-AUTH-008`).

SMS 보조 알림은 `phone_verified_at`이 기록된 번호로만 발송한다(`ACC-PHONE-004`). 인증된 번호가 없는 회원에게도 `notification` 행은 항상 저장되며 SMS 발송 API만 호출하지 않는다. 발송 절차 자체는 `AP-NOTIFY-001~003`이 정본이고, 그 발송은 솔라피가 담당한다(인증과 다른 제공자다).

### POST /api/phone-verifications

회원이 문자로 보낼 인증 코드를 발급한다.

- **목적**: 코드 발급. 외부 발송은 없다.
- **액터**: 비로그인 방문자(`SIGNUP`·`PASSWORD_RESET`) 또는 `USER`(본인, `CHANGE`).
- **소유 조건**: `purpose = CHANGE`일 때만 `phone_verification.user_id`를 인증 사용자로 고정한다. 다른 사용자를 지정하는 파라미터는 없다. 나머지 두 목적은 `user_id`가 NULL이다.
- **헤더**: `purpose = CHANGE`일 때만 `Authorization` 필수. 그 외에는 토큰을 요구하지 않는다 — 가입과 비밀번호 찾기는 로그인 전에 부르는 경로다.
- **`version`**: 없음(`phone_verification`은 사용자가 낙관적 잠금으로 다투는 리소스가 아니다).

요청

```json
{ "phoneNumber": "01012345678", "purpose": "SIGNUP", "channel": "MOBILE" }
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `phoneNumber` | Y | **`010`으로 시작하는 11자리 숫자.** 위반 시 422 `VALIDATION_FAILED`. 제공자가 그 형식만 받으므로 서버에서 먼저 거른다 |
| `purpose` | Y | `SIGNUP` \| `CHANGE` \| `PASSWORD_RESET`. 누락은 422 `VALIDATION_FAILED`이고, **목록에 없는 문자열은 400 `MALFORMED_REQUEST`다** — 역직렬화가 먼저 실패해 검증까지 가지 않는다 |
| `channel` | N | `MOBILE`(기본) \| `PC`. **`PC`일 때만 QR을 발급한다** — QR도 제공자 호출 예산을 쓴다. 목록에 없는 문자열은 `purpose`와 같은 이유로 400 `MALFORMED_REQUEST`다 |
| `currentPassword` | `CHANGE`만 Y | 회원의 현재 비밀번호(`ACC-PHONE-006`). 없으면 422 `CURRENT_PASSWORD_REQUIRED`, 틀리면 422 `CURRENT_PASSWORD_MISMATCH`(둘 다 `fieldErrors`의 `currentPassword`). 대조 전에 로그인 시도 상한을 세며 넘으면 429 `RATE_LIMITED`다(`ACC-AUTH-009`). `SIGNUP`·`PASSWORD_RESET`은 이 값을 보지 않는다 |

응답 `201 Created`

```json
{
  "id": 88,
  "code": "GETIT 482913",
  "sendTo": "1666-3538",
  "smsUri": "sms:1666-3538?body=GETIT%20482913",
  "qrCode": null,
  "expiresAt": "2026-09-10T18:05:00+09:00"
}
```

| 필드 | 내용 |
|---|---|
| `code` | 회원이 문자로 보내야 하는 **본문 전체.** 접두사 + 6자리 숫자이며 제공자가 완전 일치로 대조한다 |
| `sendTo` | 문자를 보낼 대표번호 |
| `smsUri` | 모바일에서 누르면 본문이 채워진 문자 앱이 열린다. 공백은 `+`가 아니라 `%20`이다 |
| `qrCode` | `data:image/png;base64,...`. **`channel = PC`일 때만 채우고 그 외에는 `null`이다** |

**코드가 응답 본문에 있다.** 회원이 그 값을 문자로 보내야 하므로 화면에 표시해야 하고, MO 방식에서 코드는 비밀이 아니다(`ACC-PHONE-002`).

상태·`version` 선행조건

- `CHANGE`는 **현재 비밀번호 대조가 가장 먼저다**(`ACC-PHONE-006`). 아래 번호 선점 검사보다 앞서야 비밀번호를 모르는 사람에게 그 번호의 가입 여부가 드러나지 않는다.
- `SIGNUP`·`CHANGE`에서 **이미 다른 계정이 인증을 마친 번호**이면 409 `PHONE_NUMBER_TAKEN`이고 어떤 상태도 바꾸지 않는다(`ACC-PHONE-003`). 가입 화면에서 "이미 가입된 번호"를 알리는 것은 정상적인 안내다.
- `PASSWORD_RESET`은 그 검사를 **하지 않는다.** 여기서 409를 내면 그 번호로 가입한 계정이 있는지가 로그인 전 화면에서 드러난다. 계정 존재 여부는 소유를 증명한 뒤에야 알려 준다(`ACC-PHONE-005`).
- `CHANGE`에서 본인이 이미 인증한 번호와 같은 번호를 다시 제출하는 것은 허용한다. 확인이 성립할 때까지 기존 `phone_verified_at`은 그대로다.
- 같은 번호·같은 목적의 이전 미소진 행은 이 요청으로 즉시 폐기(`consumed_at = now`)되어 더 이상 확인에 쓸 수 없다. 살아 있는 건은 목적당 항상 최대 1개다.
- 같은 번호로 **3분에 3건**을 넘겨 발급하면 429 `RATE_LIMITED`다. 로그인 전 경로라 회원이 아니라 번호로 센다(`ACC-PHONE-002`).

멱등성: 해당 없음. 같은 번호·같은 목적으로 다시 요청하면 새 코드가 발급되고 이전 코드는 폐기된다.

부수 효과와 순서

1. 트랜잭션 안에서 이전 미소진 행을 폐기하고 `phone_verification`을 `purpose`, `code`(원문), `expires_at = now + 5분`, `verified_at = NULL`, `check_count = 0`으로 커밋한다(`ACC-PHONE-002`).
2. `channel = PC`일 때만, **커밋 이후 트랜잭션 밖에서** 제공자 QR API를 1회 호출한다. 모바일은 `smsUri`를 서버가 문자열로 조립하므로 외부 호출이 0회다.
3. `user.phone_number`와 `phone_verified_at`은 이 시점에 바뀌지 않는다. **어떤 목적이든 SMS를 보내지 않는다.**

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 본문 파싱 실패, 스키마에 없는 필드, `purpose`·`channel`에 목록에 없는 문자열 |
| `UNAUTHENTICATED` | 401 | `purpose = CHANGE`인데 토큰 없음·만료 |
| `PHONE_NUMBER_TAKEN` | 409 | 다른 계정이 이미 인증한 번호(`SIGNUP`·`CHANGE`만) |
| `VALIDATION_FAILED` | 422 | `phoneNumber` 형식 위반, `purpose` 누락, `CHANGE`의 `currentPassword` 누락·불일치 |
| `RATE_LIMITED` | 429 | 같은 번호로 3분에 3건 초과, `CHANGE`의 비밀번호 시도 상한 초과(`ACC-AUTH-009`), 또는 제공자가 429로 거절(QR 발급) |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패. 제공자가 400을 준 경우도 여기다(우리가 잘못된 요청을 만든 것이다) |
| `PROVIDER_UNAVAILABLE` | 503 | 제공자 키가 없거나(`GETIT_OCTOMO_API_KEY` 미설정) 제공자에 닿지 못함. `channel = PC`에서만 발생한다 |

- **요구사항**: ACC-PHONE-001, ACC-PHONE-002, ACC-PHONE-003, ACC-PHONE-005, ACC-PHONE-006

### POST /api/phone-verifications/{phoneVerificationId}/check

회원이 문자를 보낸 뒤 누른다. 제공자를 조회해 그 번호에서 그 본문이 도착했는지 확인하고, 성립하면 `verified_at`을 기록한다.

- **목적**: 소유 확인 성립.
- **액터**: 비로그인 방문자(`SIGNUP`·`PASSWORD_RESET`) 또는 `USER`(본인, `CHANGE`).
- **소유 조건**: `purpose = CHANGE`인 건은 `phone_verification.user_id = :authUserId`여야 하고 불일치는 403 `FORBIDDEN`이다(§1.3). **`ADMIN`도 통과하지 못한다** — 관리자가 남의 번호를 대신 인증해 주는 경로를 만들지 않는다. 나머지 두 목적은 소유자가 없으므로 이 검사를 하지 않는다.
- **헤더**: `purpose = CHANGE`일 때만 `Authorization` 필수.
- **`version`**: 없음.

요청

```json
{ "code": "GETIT 482913" }
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `code` | Y | 발급 응답의 `code` 원문(접두사 포함). **인증 건의 소유 증표다** — `phoneVerificationId`는 순차 정수라 남의 것을 훑을 수 있고, 발급 응답을 받은 사람만 아는 값은 코드뿐이다. 불일치는 403 `FORBIDDEN`(`ACC-PHONE-002`). 누락·빈 문자열은 422 `VALIDATION_FAILED` |

응답 `200 OK`

```json
{ "verified": true, "expiresAt": "2026-09-10T18:05:00+09:00" }
```

**아직 문자가 도착하지 않았으면 `{"verified": false}`와 함께 `200`이다. 오류가 아니다.** 회원이 조금 이르게 눌렀을 뿐이고 다시 누르면 된다. 409로 만들면 정상 흐름에서 오류 화면이 뜬다.

이미 성립한 건에 다시 부르면 제공자를 조회하지 않고 `verified: true`를 돌려준다. 화면 새로고침마다 호출 예산을 쓸 이유가 없다.

상태 선행조건

검사는 **적힌 순서대로** 한다. 순서가 계약의 일부다.

1. `purpose = CHANGE`의 소유자 검사(위 **소유 조건**). 불일치는 403이고 `check_count`를 올리지 않는다.
2. `check_count < 10`. 초과는 429 `RATE_LIMITED`이고 코드 대조도 제공자 조회도 하지 않는다(`ACC-PHONE-002`).
3. `code` 대조. 불일치는 403 `FORBIDDEN`이고 **`check_count`를 1 올린 채 거절한다** — 그래서 추측은 인증 건당 10회로 묶인다. 이 검사가 아래의 성립 조기 반환보다 **앞이라서**, 이미 성립한 건을 코드 없이 두드리는 것도 공짜가 아니다(`ACC-PHONE-002`).
4. 아래의 성립·소진·만료 검사.

**`verified_at IS NOT NULL`인 건은 (코드가 맞다면) 아래 검사를 하나도 거치지 않는다.** 이미 성립한 건이면 소진 여부·만료 여부·조회 횟수를 보기 전에 `200 {"verified": true}`로 빠져나가고 제공자도 부르지 않는다. 따라서 **가입이나 번호 교체가 끝나 소진된 티켓에 다시 확인을 걸어도 409가 아니라 `200 {"verified": true}`다** — 그 건은 이미 성립했고, 성립했다는 사실은 소진으로 바뀌지 않는다. 아래 세 검사는 아직 성립하지 않은 건에만 적용된다.

- `consumed_at IS NULL`이어야 한다. 409 `PHONE_CODE_DISCARDED`에 실제로 도달하는 경우는 **성립하기 전에 같은 번호·같은 목적의 새 발급으로 밀려난 행** 하나뿐이다. 소진 경로 넷 중 나머지 셋(가입 완료·재설정 완료·번호 교체 완료)은 모두 성립 이후에 일어나므로 위 단락에서 걸러진다.
- `expires_at > now`여야 한다. 지났으면 409 `PHONE_CODE_EXPIRED`이고 회원은 새 코드를 요청한다(`ACC-PHONE-002`).
- `CHANGE`에서 성립 직전에 다른 계정이 같은 번호를 인증했다면 409 `PHONE_NUMBER_TAKEN`이고 `phone_verified_at`을 쓰지 않는다.

멱등성: 자연 멱등이다. 성립한 건에 대한 재요청은 같은 `200 {"verified": true}`이고 상태를 바꾸지 않는다.

부수 효과와 순서

이 엔드포인트는 **세 단계**이며 제공자 호출이 트랜잭션 밖에 있다.

0. 제공자 빈이 없으면 여기서 503이다 — 카운터를 올리기 전에 본다. 프로세스 밖으로 나가지도 않은 호출로 조회 예산을 태우지 않는다.
1. 첫 트랜잭션에서 위 선행조건을 검사하고 `check_count`를 1 증가시켜 **커밋한다.** 코드 불일치도 같은 증가를 커밋한 뒤 403으로 거절한다 — 트랜잭션 안에서 거절하면 롤백이 증가를 지워 추측이 공짜가 된다. 증가와 호출이 한 트랜잭션에 있으면 제공자가 던질 때 롤백이 카운터를 지워, 호출은 실제로 나갔는데 예산은 세지 않는 상태가 된다.
2. 트랜잭션 밖에서 제공자를 1회 조회한다(`ACC-PHONE-001`). 응답 매핑은 `docs/integrations/octomo-contract.md`가 정본이다.
3. 두 번째 트랜잭션에서 행을 **다시 읽어** 결과를 적용한다. 조회하는 사이 다른 요청이 그 건을 성립시켰으면 `200 {"verified": true}`이고, 성립 없이 새 발급으로 밀려났으면 409 `PHONE_CODE_DISCARDED`다. 도착이 확인되면 `verified_at = now`를 기록하고, 도착하지 않았으면 `200 {"verified": false}`다.
4. `purpose = CHANGE`이면 같은 트랜잭션에서 그 건을 소진하고 `user.phone_number`·`user.phone_verified_at`을 함께 바꾼다(`ACC-PHONE-003`, `ACC-PHONE-005`). **번호 교체는 이 시점에만 성립한다** — 새 번호를 제출한 것만으로는 기존 인증이 지워지지 않으며, 인증된 번호가 없는 동안 그 회원은 SMS 대상이 아니다(`ACC-PHONE-004`).
5. `SIGNUP`·`PASSWORD_RESET`이면 `user`를 한 행도 쓰지 않는다. 소진은 뒤이은 가입 요청이 한다(`ACC-AUTH-001`). 알림을 만들지 않는다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 경로 변수 파싱 실패, 본문 파싱 실패, 스키마에 없는 필드 |
| `UNAUTHENTICATED` | 401 | `purpose = CHANGE`인데 토큰 없음·만료 |
| `FORBIDDEN` | 403 | 타인 소유의 `CHANGE` 인증 건, 또는 `code` 불일치(`check_count`를 1 소모한다) |
| `PHONE_VERIFICATION_NOT_FOUND` | 404 | 그런 인증 건이 없음 |
| `PHONE_CODE_EXPIRED` | 409 | 발급 후 5분 경과 |
| `PHONE_CODE_DISCARDED` | 409 | 성립 전에 같은 번호·같은 목적의 새 발급으로 밀려남. **가입·교체 완료로 소진된 건은 여기 해당하지 않는다** — 이미 성립했으므로 `200 {"verified": true}`다 |
| `PHONE_NUMBER_TAKEN` | 409 | 성립 직전에 다른 계정이 같은 번호를 선점(`CHANGE`) |
| `RATE_LIMITED` | 429 | 인증 건당 조회 10회 초과(틀린 코드 시도도 같은 칸으로 센다), 또는 제공자가 429로 거절 |
| `VALIDATION_FAILED` | 422 | `code` 누락·빈 문자열 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패. 제공자가 400을 준 경우도 여기다 |
| `PROVIDER_UNAVAILABLE` | 503 | 제공자 키가 없거나(`GETIT_OCTOMO_API_KEY` 미설정) 제공자에 닿지 못함 |

`PHONE_CODE_MISMATCH`는 **더 이상 존재하지 않는다.** 코드를 다시 제출하긴 하지만 그것이 증명하는 것은 번호 소유가 아니라 **인증 건의 소유**이므로, 불일치는 "코드가 틀렸다"가 아니라 "남의 인증 건이다"이고 403 `FORBIDDEN`이다(`ACC-PHONE-002`, escrow §1.2 (c)).

- **요구사항**: ACC-PHONE-001, ACC-PHONE-002, ACC-PHONE-003, ACC-PHONE-004, ACC-PHONE-005

---

## 4. 프로필 API

### GET /api/users/me

본인 프로필을 조회한다. 판매자 본인 화면이 제재 상태와 재활성화 대기 매물 수를 함께 받는 경로다.

- **목적**: 본인 표현 조회.
- **액터**: `USER`·`ADMIN`(본인 자신).
- **소유 조건**: 인증 사용자 자신. 경로에 사용자 식별자가 없으므로 타인을 지정할 방법이 없다.
- **헤더**: `Authorization` 필수.
- **쿼리**: 없음.

응답 `200 OK` — §1.6의 본인 표현

```json
{
  "id": 733,
  "nickname": "박판매",
  "email": "seller07@example.com",
  "phoneNumber": "01098765432",
  "phoneVerified": true,
  "reviewScore": 4.00,
  "encoreVibeScore": 62,
  "sellerStatus": "TEMPORARILY_SUSPENDED",
  "sellSuspendedUntil": "2026-09-03T18:00:00+09:00",
  "sellerCancelledOrderCount": 2,
  "profileImageUrl": "/api/user-images/3f2a9c1e-8b7d-4a55-9f01-2c6de4b81a77",
  "reactivationPendingListingCount": 3,
  "pointBalance": 21300,
  "version": 5
}
```

- `sellSuspendedUntil`은 `sellerStatus = TEMPORARILY_SUSPENDED`일 때만 non-null이다(`ACC-SANCT-001`).
- `reactivationPendingListingCount`는 `SUSPENDED_BY_POLICY` 매물 수다. **정지 기간이 끝나도 매물은 자동으로 다시 팔리지 않으며**, `AVAILABLE` 복귀는 `LIST-STATE-006`의 판매자 직접 재활성화 요청뿐이다(`ACC-SANCT-004`).
- `pointBalance`는 `user.point_balance`를 그대로 노출한다(2026-09-01 신설, `ESCROW-PT-003`·`ESCROW-PT-005`). 내역은 `GET /api/users/me/points`로 따로 조회한다.
- `version`은 `PATCH /api/users/me`가 요구하는 동시성 토큰이다.

상태·`version` 선행조건: 없음(조회).

멱등성: 해당 없음(조회).

부수 효과: 없다. **조회로 인한 상태 변경 0건이며 매물도 자동 재활성화되지 않는다**(`ACC-SANCT-004`).

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-PROF-001, ACC-PROF-004, ACC-PROF-005, ACC-PROF-006, ACC-SANCT-001, ACC-SANCT-004, ACC-REV-006, ESCROW-PT-003(`pointBalance` 노출)

### PATCH /api/users/me

본인 닉네임을 변경한다.

- **목적**: 닉네임 변경.
- **액터**: `USER`·`ADMIN`(본인 자신). 타인의 닉네임을 바꾸는 경로는 존재하지 않는다(`ACC-PROF-002`).
- **소유 조건**: 인증 사용자 자신.
- **헤더**: `Authorization` 필수. `Idempotency-Key`를 요구하지 않는다(외부 금융망 호출이 없다).
- **`version`**: 필수.

요청

```json
{ "version": 5, "nickname": "박판매자" }
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `version` | Y | 불일치 시 409 `VERSION_CONFLICT`이고 `nickname` 불변 |
| `nickname` | Y | 1–30자, 계정 간 유일 |

`seller_status`·`sell_suspended_until`·`review_score`·`email`·`phoneNumber`는 이 요청의 스키마에 없다. 본문에 넣으면 400 `MALFORMED_REQUEST`다. **`review_score`와 `seller_status`를 직접 쓰는 엔드포인트는 이 API 전체에 존재하지 않는다**(`ACC-PROF-003`, `ACC-SANCT-001`, `AC-ACC-PROF-001`).

응답 `200 OK` — §1.6의 본인 표현, `version`이 1 증가한 상태

```json
{
  "id": 733,
  "nickname": "박판매자",
  "email": "seller07@example.com",
  "phoneNumber": "01098765432",
  "phoneVerified": true,
  "reviewScore": 4.00,
  "encoreVibeScore": 62,
  "sellerStatus": "TEMPORARILY_SUSPENDED",
  "sellSuspendedUntil": "2026-09-03T18:00:00+09:00",
  "sellerCancelledOrderCount": 2,
  "profileImageUrl": "/api/user-images/3f2a9c1e-8b7d-4a55-9f01-2c6de4b81a77",
  "reactivationPendingListingCount": 3,
  "pointBalance": 21300,
  "version": 6
}
```

상태·`version` 선행조건

- `version`이 일치해야 한다. 불일치는 409 `VERSION_CONFLICT`이며 어떤 상태도 바꾸지 않는다.
- 제재 상태는 닉네임 변경을 막지 않는다. 닉네임 변경은 `AP-ORDER-006`이 금지한 판매자 행위가 아니다.

멱등성: 해당 없음. `version`이 재전송을 막는다.

부수 효과

1. `user.nickname`을 갱신하고 `version`을 1 증가시킨다.
2. **제출한 닉네임이 현재 값과 같으면 아무것도 바꾸지 않는다.** 응답은 200이고 `version`도 그대로다 — 프로필 폼을 열어 고치지 않고 저장하는 경로가 정상 사용이며, 그때마다 `version`을 올리면 다른 화면이 들고 있던 토큰이 이유 없이 무효가 된다.
3. 변경 이력을 저장하지 않는다(`ACC-PROF-002`). 알림과 외부 호출이 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 본문 파싱 실패, 스키마에 없는 필드(`reviewScore`·`sellerStatus` 등) |
| `VERSION_REQUIRED` | 400 | `version` 누락 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `VERSION_CONFLICT` | 409 | `version` 불일치. `nickname` 불변 |
| `NICKNAME_DUPLICATE` | 409 | 이미 사용 중인 닉네임(`ux_user_nickname`) |
| `VALIDATION_FAILED` | 422 | 닉네임 길이 위반 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-PROF-002, ACC-PROF-003

### GET /api/users/{userId}

공개 프로필을 조회한다. **인증이 필요하지 않다.**

- **목적**: 구매자가 판매자를 판단하는 데 필요한 최소 항목 노출.
- **액터**: 누구나(비로그인 방문자 포함).
- **소유 조건**: 없다. `ACC-AUTH-004`의 "본인 소유 리소스만" 제한은 **이 엔드포인트에 적용되지 않는다.** 토큰 없이 호출해도 401이 아니고 타인을 조회해도 403이 아니라 200이다(`ACC-PROF-004`).
- **헤더**: 없음. `Authorization`을 보내도 응답 필드 집합은 달라지지 않는다.
- **경로 파라미터**: `userId`(BIGINT).

응답 `200 OK` — §1.6의 공개 표현

```json
{
  "id": 733,
  "nickname": "박판매",
  "reviewScore": 4.00,
  "encoreVibeScore": 62,
  "sellerStatus": "TEMPORARILY_SUSPENDED",
  "sellerCancelledOrderCount": 2,
  "profileImageUrl": "/api/user-images/3f2a9c1e-8b7d-4a55-9f01-2c6de4b81a77"
}
```

- 리뷰가 없는 판매자는 `"reviewScore": null`이다(`ACC-REV-006`). 사진이 없는 판매자는 `"profileImageUrl": null`이다(`ACC-PROF-006`).
- `sellSuspendedUntil`·이메일·휴대전화번호는 **이 응답에 없다**(`ACC-PROF-004`). 계좌·결제수단·주문 내역·위반 기록도 없다.

상태·`version` 선행조건: 없음(조회).

멱등성: 해당 없음(조회).

부수 효과: 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `USER_NOT_FOUND` | 404 | 그런 회원이 없음 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

401과 403은 이 엔드포인트에 존재하지 않는다.

- **요구사항**: ACC-AUTH-004, ACC-PROF-004, ACC-PROF-005, ACC-PROF-006, ACC-REV-006

### PUT /api/users/me/profile-image

본인 프로필 사진을 등록하거나 교체한다. 사진이 한 장뿐이므로 "없으면 만들고 있으면 바꾼다"가 곧 PUT이다.

- **목적**: 프로필 사진 등록·교체.
- **액터**: `USER`·`ADMIN`(본인 자신). 타인의 사진을 바꾸는 경로는 존재하지 않는다(`ACC-PROF-006`).
- **소유 조건**: 인증 사용자 자신. 경로에 사용자 식별자가 없으므로 타인을 지정할 방법이 없다.
- **헤더**: `Authorization` 필수. `Idempotency-Key`를 요구하지 않는다(외부 금융망 호출이 없다).
- **`version`**: 요구하지 않는다. 통째로 바꾸는 사진 한 장이고 바꾸는 사람이 본인뿐이라 잃어버릴 중간 편집이 없다.

요청

`multipart/form-data`, 파트 `image` 하나.

| 파트 | 필수 | 검증 |
|---|---|---|
| `image` | Y | 매직바이트가 JPEG 또는 PNG. 5MB 초과 또는 헤더상 총 픽셀 5천만 초과는 거절. 스키마에 없는 파트가 있으면 400 |

응답 `200 OK`

```json
{
  "profileImageUrl": "/api/user-images/3f2a9c1e-8b7d-4a55-9f01-2c6de4b81a77",
  "version": 7
}
```

- `version`은 `user.version`이 1 증가한 값이다. 닉네임 변경(`PATCH /api/users/me`)이 `version`을 함께 요구하므로(`ACC-PROF-002`), 사진 업로드 뒤 화면이 옛 `version`을 들고 있으면 다음 닉네임 저장이 409가 된다. 이 응답의 `version`으로 화면이 즉시 갱신한다.

상태·`version` 선행조건: 없음. 등록과 교체를 구분하지 않는다 — 기존 사진이 있어도 없어도 같은 요청이 같은 방식으로 처리된다.

멱등성: 해당 없음. 같은 파일을 다시 올려도 매번 새 키가 발급되고 옛 주소는 더는 열리지 않는다.

부수 효과

1. 업로드를 정사각 256×256 JPEG 한 장으로 변환해 `<root>/<key>.jpg`에 저장하고 원본은 버린다. 회원 번호가 경로에 없다(`ACC-PROF-006`). **변환은 트랜잭션을 열기 전에 끝낸다** — 짧은 변이 512px 이상 남을 만큼만 솎아 디코드하고, 동시 변환 수에 상한을 둔다. 트랜잭션은 파일 쓰기와 키 갱신만 감싼다.
2. `user.profile_image_key`를 새로 발급한 키로 갱신하고 `version`을 1 증가시킨다.
3. 이미 사진이 있었으면(교체) 트랜잭션 커밋 뒤 옛 파일을 지운다. 옛 파일을 먼저 지우지 않는다 — DB 커밋이 실패하면 사진이 사라지기 때문이다. 옛 키로의 조회는 이후 404다.
4. 알림과 외부 호출이 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 멀티파트 파싱 실패, `image` 파트 없음, 스키마에 없는 파트 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `VERSION_CONFLICT` | 409 | 같은 회원의 두 업로드가 동시에 `user`에 커밋을 시도해 하나가 `@Version` 충돌로 짐. `version`을 요구하지 않는 엔드포인트지만 내부적으로 `user.version`을 올리므로 일어날 수 있다. 진 쪽의 새 파일은 롤백 훅이 지운다 |
| `PAYLOAD_TOO_LARGE` | 413 | 요청 본문이 서버 업로드 상한을 넘음(가격제안 채팅 이미지 전송의 413 규칙과 같다, `docs/api/offer-chat-api.md` §1.6) |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | `Content-Type`이 `multipart/form-data`가 아님(분쟁 증빙 업로드와 같은 공통 멀티파트 처리 규칙, `GlobalExceptionHandler`) |
| `IMAGE_TOO_LARGE` | 422 | 5MB 초과, 또는 헤더상 총 픽셀 5천만 초과 |
| `IMAGE_TYPE_NOT_ALLOWED` | 422 | 매직바이트가 JPEG·PNG가 아님, 또는 디코드 실패 |
| `INTERNAL_ERROR` | 500 | 변환·저장 실패 |
| `IMAGE_PROCESSING_BUSY` | 503 | 동시 변환 자리가 10초 안에 나지 않음. 파일과 DB는 그대로다 |

- **요구사항**: ACC-PROF-006

### DELETE /api/users/me/profile-image

본인 프로필 사진을 삭제한다.

- **목적**: 프로필 사진 삭제.
- **액터**: `USER`·`ADMIN`(본인 자신).
- **소유 조건**: 인증 사용자 자신.
- **헤더**: `Authorization` 필수.
- **`version`**: 요구하지 않는다.

요청: 본문 없음.

응답 `204 No Content`.

상태·`version` 선행조건: 없음. 사진이 없는 상태에서 호출해도 204다 — 없는 것을 지우는 것을 404로 만들면 두 번 누른 사용자에게 오류를 보여주게 된다.

멱등성: 자연히 멱등이다. 몇 번을 호출해도 결과는 `profile_image_key = NULL`이다.

부수 효과

1. `user.profile_image_key`를 `NULL`로 갱신한다. 삭제의 정본은 이 컬럼이다.
2. 실제 파일 삭제는 최선노력이다. 파일이 남아 있어도 어떤 회원에도 붙어 있지 않으므로 `GET /api/user-images/{key}`는 404다.
3. `version`을 증가시키지 않는다. 알림과 외부 호출이 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-PROF-006

### GET /api/user-images/{key}

프로필 사진 파일을 내려준다. **인증이 필요하지 않다.**

- **목적**: 공개 프로필과 채팅 상대방 표시가 참조하는 사진 파일 조회.
- **액터**: 누구나(비로그인 방문자 포함).
- **소유 조건**: 없다. `SecurityConfig`의 `PUBLIC_GET`에 포함된다.
- **헤더**: 없음.
- **경로 파라미터**: `key`(UUID 형식 문자열).

응답 `200 OK` — `Content-Type: image/jpeg`, `X-Content-Type-Options: nosniff`, `Cache-Control: public, max-age=31536000, immutable`.

- 긴 캐시를 거는 이유는 교체하면 새 키가 발급되어 이전 주소가 다시 쓰이지 않기 때문이다. 채팅 이미지의 `no-store`(참여자 전용 사설 이미지)와는 반대다.

상태·`version` 선행조건: 없음(조회).

멱등성: 해당 없음(조회).

부수 효과: 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `USER_IMAGE_NOT_FOUND` | 404 | 그런 키가 없거나 어떤 회원에도 붙어 있지 않음. `key`가 UUID 형식이 아니어도 같은 404다 — 존재 여부를 구분하지 않는 것이 경로 조작 방어를 겸한다 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-PROF-006

### GET /api/admin/users/{userId}

관리자가 임의 회원의 본인 표현을 조회한다.

- **목적**: `ACC-PROF-004`가 정한 "`ADMIN`은 본인 조회와 같은 항목 집합을 임의 회원에 대해 받는다"를 성립시키는 유일한 경로.
- **액터**: `ADMIN`. `USER`의 호출은 403 `FORBIDDEN`이다(역할 불일치).
- **소유 조건**: 없음(관리자 권한이 소유를 대신한다).
- **헤더**: `Authorization` 필수.
- **경로 파라미터**: `userId`(BIGINT).

응답 `200 OK` — §1.6의 본인 표현(필드 집합이 `GET /api/users/me`와 동일하다)

```json
{
  "id": 733,
  "nickname": "박판매",
  "email": "seller07@example.com",
  "phoneNumber": "01098765432",
  "phoneVerified": true,
  "reviewScore": 4.00,
  "encoreVibeScore": 62,
  "sellerStatus": "TEMPORARILY_SUSPENDED",
  "sellSuspendedUntil": "2026-09-03T18:00:00+09:00",
  "sellerCancelledOrderCount": 2,
  "profileImageUrl": "/api/user-images/3f2a9c1e-8b7d-4a55-9f01-2c6de4b81a77",
  "reactivationPendingListingCount": 3,
  "pointBalance": 21300,
  "version": 6
}
```

`version`은 참고용이며 관리자가 이 값으로 `user`를 바꾸는 엔드포인트는 없다.

상태·`version` 선행조건: 없음(조회).

멱등성: 해당 없음(조회).

부수 효과: 없다. 관리자 조회도 어떤 상태도 바꾸지 않으며, 특히 `seller_status`·`sell_suspended_until`·`review_score`를 쓰지 않는다(`ACC-PROF-003`, `ACC-SANCT-001`).

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `FORBIDDEN` | 403 | `USER` 역할의 `/api/admin/**` 접근 |
| `USER_NOT_FOUND` | 404 | 그런 회원이 없음 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-AUTH-004, ACC-PROF-004, ACC-PROF-006

---

## 5. 리뷰 API

### POST /api/orders/{orderId}/reviews

구매확정된 주문 하나에 대해 리뷰 1건을 작성하고, 같은 트랜잭션에서 판매자 `review_score`를 재계산하고 `encore_vibe_score`를 증분한다.

- **목적**: 주문당 1건의 판매자 평가.
- **액터**: `USER`(그 주문의 구매자).
- **소유 조건**: `order.id = :orderId AND order.buyer_id = :authUserId`. 판매자와 제3자의 요청은 403 `FORBIDDEN`이다(`ACC-REV-001`).
- **헤더**: `Authorization` 필수. `Idempotency-Key`를 요구하지 않는다(외부 금융망 호출이 없고 `ux_review_order`가 중복을 막는다).
- **`version`**: 없음. `review`는 새 행이며 `order`의 상태를 바꾸지 않으므로 주문 `version`을 요구하지 않는다.

요청

```json
{
  "score": 5,
  "comment": "좌석 정보가 정확했고 발송도 빨랐습니다."
}
```

| 필드 | 필수 | 검증 |
|---|---|---|
| `score` | Y | **1 이상 5 이하의 정수.** 0·6·3.5는 422 `VALIDATION_FAILED`이고 `review` 미생성 |
| `comment` | N | 최대 1000자. 생략 가능하며 생략해도 정상 생성된다 |

응답 `201 Created`

```json
{
  "id": 154,
  "orderId": 9107,
  "sellerId": 733,
  "reviewerNickname": "김구매",
  "score": 5,
  "comment": "좌석 정보가 정확했고 발송도 빨랐습니다.",
  "createdAt": "2026-08-27T18:20:05+09:00",
  "sellerReviewScore": 4.20,
  "sellerEncoreVibeScore": 65
}
```

`sellerReviewScore`는 이 리뷰를 반영한 재계산 결과이며 `user.review_score`의 값이다. `sellerEncoreVibeScore`는 이 리뷰의 점수(5점 → `+5`)만큼 증분된 이후 값이며 `user.encore_vibe_score`의 값이다(`ACC-VIBE-001`). `reviewerId`는 응답에 넣지 않고 `reviewerNickname`만 노출한다(공개 표현의 식별 값은 닉네임이다).

상태 선행조건

- 주문이 `CONFIRMED`여야 한다. `PAID`·`TICKET_SENT`·`DISPUTED`·`REFUND_PENDING`·`CANCELLED`·`REFUNDED`는 409 `ORDER_NOT_REVIEWABLE`이고 `review` 미생성, `review_score` 불변이다(`ACC-REV-002`).
- 구매확정과 자동확정 모두 `CONFIRMED`이므로 두 경로 다 리뷰 대상이다.
- 분쟁이 `SELLER_WON`(환불 거절)으로 끝나 주문이 `CONFIRMED`가 된 경우도 리뷰 대상이다. **심사 결과는 리뷰 작성 권한을 제한하지 않는다**(`ACC-REV-002`).
- 그 주문에 이미 리뷰가 있으면 409 `REVIEW_ALREADY_EXISTS`다(`ux_review_order`, `ACC-REV-001`).

멱등성: `ux_review_order (order_id)`가 주문당 1건을 보장한다. 재전송은 409 `REVIEW_ALREADY_EXISTS`이며 새 행을 만들지 않는다.

부수 효과

1. 한 트랜잭션에서 `review`(`order_id`, `reviewer_id = 구매자`, `seller_id = 판매자`, `score`, `comment`)를 커밋한다.
2. **같은 트랜잭션에서** 그 판매자가 받은 전체 리뷰 점수의 평균을 다시 계산해 `user.review_score`에 기록한다. 증분 갱신이 아니라 전체 평균 재계산이다(`ACC-REV-005`). 롤백되면 `review`와 `review_score`가 함께 롤백된다.
3. **같은 트랜잭션에서** `user.encore_vibe_score`를 이번 리뷰의 점수에 대응하는 고정 가감치(1점 −5, 2점 −3, 3점 0, 4점 +3, 5점 +5)만큼 증분하고 0~100으로 클램프한다(`ACC-VIBE-001`). `review_score`와 달리 전체 재계산이 아니라 이번 리뷰 하나의 델타만 반영한다. 롤백되면 이 증분도 함께 롤백된다.
4. `user.version`은 증가하지 않는다. `review_score`·`encore_vibe_score` 모두 사용자 변경 대상이 아니며 닉네임 동시성과 경쟁하지 않는다.
5. `seller_status`·`sell_suspended_until`을 건드리지 않고 알림도 만들지 않는다. 외부 호출이 없다.

**수정·삭제 엔드포인트는 존재하지 않는다.** `PATCH`/`DELETE /api/orders/{orderId}/reviews`와 `/api/reviews/{reviewId}`에 대한 어떤 요청도 404이며 리뷰 내용과 `review_score`는 불변이다(`ACC-REV-004`).

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 본문 파싱 실패, 스키마에 없는 필드 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `FORBIDDEN` | 403 | 그 주문의 구매자가 아님(판매자·제3자) |
| `ORDER_NOT_FOUND` | 404 | 그런 주문이 없음 |
| `ORDER_NOT_REVIEWABLE` | 409 | 주문이 `CONFIRMED`가 아님 |
| `REVIEW_ALREADY_EXISTS` | 409 | 그 주문에 이미 리뷰 1건 존재 |
| `VALIDATION_FAILED` | 422 | `score`가 1–5 정수가 아님, `comment` 길이 초과 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-REV-001, ACC-REV-002, ACC-REV-003, ACC-REV-004, ACC-REV-005, ACC-PROF-003, ACC-VIBE-001

### GET /api/users/{userId}/reviews

한 판매자가 받은 리뷰를 최신순으로 조회한다. **인증이 필요하지 않다.**

- **목적**: 공개 프로필의 `reviewScore` 하나만으로는 판단할 수 없는 근거(점수 분포와 코멘트)를 읽는 경로.
- **액터**: 누구나(비로그인 방문자 포함). `GET /api/users/{userId}`와 같은 공개 읽기 경계다(`ACC-AUTH-004`, `ACC-PROF-004`).
- **소유 조건**: 없다.
- **헤더**: 없음.
- **경로 파라미터**: `userId`(BIGINT, 리뷰를 받은 판매자).
- **쿼리**: `cursor`(불투명 문자열, 생략 가능), `limit`(기본 20, 최대 100).
- **정렬**: `created_at DESC, id DESC`.

응답 `200 OK`

```json
{
  "items": [
    {
      "id": 154,
      "reviewerNickname": "김구매",
      "score": 5,
      "comment": "좌석 정보가 정확했고 발송도 빨랐습니다.",
      "createdAt": "2026-08-27T18:20:05+09:00"
    },
    {
      "id": 121,
      "reviewerNickname": "이관람",
      "score": 3,
      "comment": null,
      "createdAt": "2026-08-25T11:02:40+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false,
  "reviewScore": 4.00,
  "reviewCount": 2
}
```

- `orderId`와 `reviewerId`는 공개 응답에 넣지 않는다. 누가 무엇을 언제 샀는지가 공개되면 안 되기 때문이다.
- 리뷰가 0건이면 `items`는 빈 배열, `reviewScore`는 `null`, `reviewCount`는 0이다(`ACC-REV-006`).

상태·`version` 선행조건: 없음(조회).

멱등성: 해당 없음(조회).

부수 효과: 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | `cursor` 해석 실패 |
| `USER_NOT_FOUND` | 404 | 그런 회원이 없음 |
| `VALIDATION_FAILED` | 422 | `limit > 100` 또는 정수가 아님 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-REV-003, ACC-REV-006, ACC-PROF-004 (§10의 추가 결정 D1 참조)

---

## 6. 판매자 위반 기록 API

### GET /api/users/{userId}/violations

확정된 허위 연석 위반 기록을 조회한다. 해당 판매자 본인과 `ADMIN`만 읽을 수 있다.

- **목적**: `ACC-SANCT-005`가 요구하는 위반 기록의 조회 표면.
- **액터**: `USER`(본인) 또는 `ADMIN`.
- **소유 조건**: `userId = :authUserId` **또는** 인증 사용자의 역할이 `ADMIN`. 그 외 제3자는 403 `FORBIDDEN`이다.
- **헤더**: `Authorization` 필수.
- **경로 파라미터**: `userId`(BIGINT, 제재 대상 판매자).
- **쿼리**: `cursor`, `limit`(기본 20, 최대 100).
- **정렬**: `created_at DESC, id DESC`. 공통 커서 축이 `(created_at, id)`이고(`trade-api.md` §1.3) 같은 판매자의 `sequence_no`는 시간순으로 증가하므로 결과 순서는 `sequence_no DESC`와 같다. 커서와 정렬 축이 다르면 페이지 경계에서 행이 새거나 겹친다.

응답 `200 OK`

```json
{
  "items": [
    {
      "id": 31,
      "type": "FALSE_ADJACENCY",
      "sequenceNo": 2,
      "disputeId": 4410,
      "resolvedBy": 2,
      "suspendedUntil": "2026-09-03T18:00:00+09:00",
      "createdAt": "2026-08-04T18:00:00+09:00"
    },
    {
      "id": 12,
      "type": "FALSE_ADJACENCY",
      "sequenceNo": 1,
      "disputeId": 3980,
      "resolvedBy": 2,
      "suspendedUntil": "2026-07-11T09:30:00+09:00",
      "createdAt": "2026-07-04T09:30:00+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false,
  "sellerStatus": "TEMPORARILY_SUSPENDED",
  "sellSuspendedUntil": "2026-09-03T18:00:00+09:00"
}
```

- `disputeId`는 근거 분쟁이고 `resolvedBy`는 그 분쟁의 `dispute.resolved_by`, 즉 판정한 관리자다(`ACC-SANCT-005`). 위반 하나가 어느 분쟁의 `BUYER_WON` 판정에서 나왔는지 되짚을 수 있다.
- `type`은 `FALSE_ADJACENCY` 하나뿐이다(ERD §3.18).
- 영구 정지를 만든 위반 기록의 `suspendedUntil`은 `null`이다.
- **같은 기록은 공개 프로필 응답(`GET /api/users/{userId}`)에 나가지 않는다**(`ACC-PROF-004`, `ACC-SANCT-005`).

상태·`version` 선행조건: 없음(조회).

멱등성: 해당 없음(조회).

부수 효과: 없다. 조회는 제재 상태를 바꾸지 않는다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | `cursor` 해석 실패 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `FORBIDDEN` | 403 | 본인도 `ADMIN`도 아닌 제3자 |
| `USER_NOT_FOUND` | 404 | 그런 회원이 없음 |
| `VALIDATION_FAILED` | 422 | `limit > 100` 또는 정수가 아님 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-SANCT-001, ACC-SANCT-005 (§10의 추가 결정 D2 참조)

---

## 7. 알림함 API

`notification`과 발송 대기 항목은 결과 트랜잭션 안에서 저장되고, 발송은 커밋 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 회원이 켠 채널로 수행한다(`AP-NOTIFY-001~003`이 정본). 삭제는 원본을 물리 삭제하지 않고 `dismissed_at`으로 본인의 알림함에서만 숨긴다. 읽은 알림은 한 번에 숨길 수 있다(`ACC-NOTIF-002`). 읽음 취소는 제공하지 않는다(`ACC-NOTIF-001`).

#### 알림 종류(`notification.type`)

서버가 만드는 값은 아래가 전부다(2026-09-25, 코드의 `notify`·`notifyPush`·`notifyChatMessage` 호출 전수). **모든 종류가 알림함에 한 건 남는다.** 차이는 보조 채널이다 — "켠 채널"은 회원이 켠 웹 푸시·SMS 전부로 나가고(`ACC-PUSH-003`), "웹 푸시만"은 SMS를 켠 회원에게도 문자로 나가지 않는다.

| `type` | 수신자 | 보조 채널 | 언제 | 근거 |
|---|---|---|---|---|
| `PURCHASE_DONE` | 구매자 | 켠 채널 | 수동·제안가 결제 승인 성공 | AP-NOTIFY-001 |
| `PURCHASE_ABANDONED` | 구매자 | 켠 채널 | 수동·제안가 결제가 청구 없이 끝남(거절되었거나 멈춘 결제를 정리, 매물 `AVAILABLE` 복귀) | AP-NOTIFY-001 |
| `PURCHASE_REVIEW_REQUIRED` | 구매자 | 켠 채널 | 수동·제안가 결제 결과 판별 불가로 확인 중. `refId`는 매물, 경로는 그 결제의 상태 화면(`/payments/{결제}`) — 매물 화면은 그 결제를 한 사람에게 "결제 진행 중"만 말한다. 경로가 없는 옛 알림은 매물을 연다 | AP-NOTIFY-003 |
| `SALE_DONE` | 판매자 | 켠 채널 | 매물이 팔림(수동·제안가·자동구매 승인 성공) | AP-NOTIFY-004 |
| `AUTO_PURCHASE_PAYMENT_FAILED` | 구매자 | 켠 채널 | 자동구매 카드 승인 거절 | AP-NOTIFY-003 |
| `AUTO_PURCHASE_REVIEW_REQUIRED` | 구매자 | 켠 채널 | 자동구매 결제 결과 판별 불가 | AP-PAY-007, AP-NOTIFY-003 |
| `AUTO_PURCHASE_COMPENSATED` | 구매자 | 켠 채널 | 자동구매 승인 뒤 주문을 만들지 못해 승인을 취소함 | AP-PAY-008, AP-NOTIFY-003 |
| `PURCHASE_COMPENSATED` | 구매자 | 켠 채널 | 수동·제안가 결제가 승인된 뒤 주문을 만들지 못해 승인을 취소함. `refId`는 매물, 경로는 `/tickets/{매물}` — 에이전트가 없어 자동구매 종류로는 갈 곳이 없다 | AP-PAY-008, AP-NOTIFY-003 |
| `AUTO_PURCHASE_EXPIRED` | 구매자 | 켠 채널 | 조건에 맞는 매물 없이 만료 | AP-REG-003 |
| `ORDER_TICKET_SENT` | 구매자 | 켠 채널 | 판매자가 티켓 전달을 표시 | ESCROW-STATE-001 |
| `ORDER_TICKET_RECEIVED` | 판매자 | 켠 채널 | 구매자가 수령을 기록 | ESCROW-STATE-010 |
| `ORDER_CONFIRMED` | 구매자·판매자 | 켠 채널 | 구매확정 또는 자동확정 | ESCROW-STATE-002, ESCROW-STATE-003 |
| `ORDER_SELLER_CANCELLED` | 구매자 | 켠 채널 | 판매자 취소 | ESCROW-STATE-005 |
| `PENALTY_COMPENSATION` | 구매자 | 켠 채널 | 판매자 페널티 청구가 성공해 포인트 적립. 판매자 취소면 제목이 `취소 보상 포인트가 적립되었습니다`, 판매자 귀책 분쟁 환불이면 `분쟁 보상 포인트가 적립되었습니다`다(사유는 그 주문 `refund.cause`) | ESCROW-PT-003, ESCROW-PT-004 |
| `REFUND_COMPLETED` | 구매자 | 켠 채널 | 환불(카드 취소) 완료 | ESCROW-PT-005 |
| `DISPUTE_OPENED` | 구매자·판매자 | 켠 채널 | 분쟁 접수 | ESCROW-DISPUTE-001 |
| `DISPUTE_RESOLVED` | 구매자·판매자 | 켠 채널 | 관리자 판정 | ESCROW-STATE-007 |
| `SETTLEMENT_PAID` | 판매자 | 켠 채널 | 정산 이체 완료 | AP-NOTIFY-001 |
| `SETTLEMENT_FAILED` | 판매자 | 켠 채널 | 받는 계좌 오류(`A1003`)로 정산 이체가 거절됨. `refId`는 주문, 경로는 정산 계좌 화면(`/my/accounts`). 다른 계좌를 연결하면 다시 보낸다 | AP-ORDER-004 |
| `LINKED_ACCOUNT_VERIFIED` | 회원 | 켠 채널 | 1원 인증으로 정산 계좌 연결 완료 | AP-NOTIFY-001 |
| `PAYMENT_METHOD_REVOKED` | 회원 | 켠 채널 | 카드 해지 확정(미뤄 둔 해지의 마무리 포함). `refId`는 결제수단, 경로는 카드 화면(`/my/payments`). 함께 종료한 자동구매는 개수만 적는다 | AP-REG-008, AP-NOTIFY-001 |
| `OFFER_RECEIVED` | 판매자 | 웹 푸시만 | 가격제안 도착 | OFFER-OFFER-014 |
| `OFFER_ACCEPTED` | 구매자 | 웹 푸시만 | 가격제안 수락 | OFFER-OFFER-014 |
| `OFFER_REJECTED` | 구매자 | 웹 푸시만 | 가격제안 거절 | OFFER-OFFER-014 |
| `CHAT_MESSAGE_RECEIVED` | 상대 참여자 | 웹 푸시만 | 그 방을 보고 있지 않을 때 새 메시지. 같은 방은 하나로 합친다. `refId`는 방 id이고, 그 방을 읽음 처리하면(`POST /api/chat-rooms/{roomId}/read`) 읽은 데까지의 알림이 함께 읽음이 된다 | OFFER-CHAT-012, OFFER-CHAT-013 |

- 새 종류를 만들면 이 표에 한 줄 넣는다. `refId`가 무엇을 가리키는지는 종류마다 다르다(주문·매물·자동구매·제안·채팅방·분쟁). `DISPUTE_OPENED`·`DISPUTE_RESOLVED`의 `refId`는 주문이 아니라 `dispute.id`다.
- `category=CHAT`은 `CHAT_MESSAGE_RECEIVED`만, `category=TRANSACTION`은 그 밖의 전부다(아래 목록 조회).

### GET /api/notifications

본인 알림을 최신순으로 조회한다.

- **목적**: 알림함 목록과 안 읽은 수.
- **액터**: `USER`·`ADMIN`(본인 자신).
- **소유 조건**: `notification.user_id = :authUserId`인 행만 반환한다. 타인의 알림을 지정하는 파라미터는 없다.
- **헤더**: `Authorization` 필수.
- **쿼리**: `unreadOnly`(`true`·`false`, 기본 `false`), `category`(`ALL`·`TRANSACTION`·`CHAT`, 기본 `ALL`, 대소문자 무시 — 위 알림 종류 표의 분류), `cursor`, `limit`(기본 20, 최대 100).
- **정렬**: `created_at DESC, id DESC`(`ix_notification_user`).

응답 `200 OK`

```json
{
  "items": [
    {
      "id": 9021,
      "type": "AGENT_MATCHED",
      "refId": 9107,
      "title": "자동구매가 체결되었습니다",
      "body": "요청하신 조건의 매물을 결제했습니다. 주문 상세에서 확인해 주세요.",
      "path": "/trade/9107",
      "readAt": null,
      "createdAt": "2026-08-27T18:10:31+09:00"
    },
    {
      "id": 8804,
      "type": "SETTLEMENT_PAID",
      "refId": 9088,
      "title": "정산이 완료되었습니다",
      "body": "구매확정된 주문의 정산 이체가 완료되었습니다.",
      "path": null,
      "readAt": "2026-08-27T09:14:02+09:00",
      "createdAt": "2026-08-26T22:41:18+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false,
  "unreadCount": 3
}
```

- `unreadCount`는 그 회원의 `read_at IS NULL AND dismissed_at IS NULL` 전체 개수이며 현재 페이지에 한정되지 않는다.
- `refId`는 관련 리소스의 PK(주로 `order.id` 또는 `agent.id`)이고 논리 참조다.
- `path`는 그 알림을 눌렀을 때 열 화면 경로다(`notification.path`). 서버가 알림을 만들 때 저장한 값이며 웹 푸시·SMS 링크와 같다. 이 필드를 저장하기 전에 만든 알림과 경로 없이 발행한 알림은 `null`이다 — 키를 빼지 않는다. 화면은 `path`가 있으면 그것을 쓰고, `null`이면 `type`·`refId`로 경로를 정한다(가격제안 도착처럼 `refId`만으로 정할 수 없으면 링크를 두지 않는다).
- `body`에는 제공자 원문 payload, 카드번호 전체, CVC, 기관 인증정보, 내부 정기결제 식별자가 들어가지 않는다(공통 비노출 규칙).

상태·`version` 선행조건: 없음(조회).

멱등성: 해당 없음(조회).

부수 효과: 없다. **목록 조회는 `read_at`을 쓰지 않는다.** 읽음은 다음 엔드포인트의 명시적 호출로만 기록된다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | `cursor` 해석 실패 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `VALIDATION_FAILED` | 422 | `limit > 100` 또는 정수가 아님, `unreadOnly`가 boolean이 아님, `category`가 `ALL`·`TRANSACTION`·`CHAT` 밖 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-NOTIF-001

### POST /api/notifications/read-all

본인의 표시 중인 모든 안 읽은 알림에 최초 읽은 시각을 기록한다. 이미 모두 읽었어도 `200 OK`이며 자연 멱등이다.

```json
{ "unreadCount": 0 }
```

### POST /api/notifications/delete-read

본인의 읽은 알림을 한꺼번에 알림함에서 숨긴다(`ACC-NOTIF-002`). 숨김의 뜻은 아래 건별 삭제와 같다 — 행과 발송 기록을 지우지 않고 `dismissed_at`만 기록한다.

- **액터**: `USER`·`ADMIN`(본인 자신).
- **소유 조건**: `user_id = :authUserId AND read_at IS NOT NULL AND dismissed_at IS NULL`인 행만 바꾼다. 타인의 알림을 지정하는 파라미터는 없다.
- **헤더**: `Authorization` 필수.
- **대상**: 분류(`TRANSACTION`·`CHAT`)와 무관하게 읽은 알림 전부. 안 읽은 알림은 남는다.

요청 본문 없음.

응답 `200 OK`

```json
{ "deletedCount": 12, "unreadCount": 3 }
```

- `deletedCount`는 이 요청이 새로 숨긴 개수다. 이미 숨긴 알림은 세지 않고 처음 숨긴 시각도 덮어쓰지 않는다.
- `unreadCount`는 요청 뒤의 안 읽은 수이며, 안 읽은 알림은 대상이 아니므로 요청 전과 같다.

멱등성: **자연 멱등이다.** 숨길 알림이 없으면 `200 { "deletedCount": 0, ... }`이다. `Idempotency-Key`를 요구하지 않는다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-NOTIF-002

### DELETE /api/notifications/{notificationId}

알림 원본과 발송 기록을 보존하면서 본인의 알림함에서 숨긴다. `dismissed_at`이 이미 있으면 그대로 `200 OK`를 반환한다. 타인의 알림은 `403 FORBIDDEN`, 없는 알림은 `404 NOTIFICATION_NOT_FOUND`다.

```json
{ "unreadCount": 0 }
```

### POST /api/notifications/{notificationId}/read

알림 1건을 읽음 처리한다.

- **목적**: `read_at` 기록.
- **액터**: `USER`·`ADMIN`(그 알림의 수신자).
- **소유 조건**: `notification.id = :notificationId AND user_id = :authUserId`. 타인의 알림에 대한 요청은 403 `FORBIDDEN`이다(§1.3, `AC-ACC-NOTIF-001`).
- **헤더**: `Authorization` 필수.
- **`version`**: 없음(`notification`은 `version`을 두지 않는다).

요청 본문 없음. 예: `POST /api/notifications/9021/read`

응답 `200 OK`

```json
{
  "id": 9021,
  "readAt": "2026-08-27T18:12:00+09:00",
  "unreadCount": 2
}
```

상태 선행조건: 없다. 이미 읽은 알림에 대한 요청도 200이다.

멱등성: **자연 멱등이다.** `read_at IS NULL`인 행에만 값을 쓰고, 이미 값이 있으면 **처음 읽은 시각을 덮어쓰지 않고** 그 값을 그대로 반환한다(`ACC-NOTIF-001`). `Idempotency-Key`를 요구하지 않는다.

부수 효과

1. `read_at IS NULL`이면 `read_at = now`를 커밋한다. 그 외에는 DB 쓰기가 없다.
2. `read_at`은 그 회원이 읽은 시각을 뜻할 뿐이며 **알림의 저장·발송 여부와 무관하다.** 읽음 처리는 재발송을 유발하지 않고 어떤 외부 호출도 하지 않는다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `FORBIDDEN` | 403 | 타인의 알림 |
| `NOTIFICATION_NOT_FOUND` | 404 | 그런 알림이 없음 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-NOTIF-001

---

## 8. 연결 계좌·포인트 읽기 API와 기존 엔드포인트에 부가되는 ACC 규칙

계좌 연결(`POST /api/linked-accounts`)과 1원 인증코드 검증(`POST /api/linked-accounts/{linkedAccountId}/verify`)은 **자동구매 API 문서 §2가 정본이며 이 문서가 다시 정의하지 않는다.** 포인트 적립·사용·복원(취소 페널티, 구매 결제 차감)은 **`escrow-order-requirements.md`의 `ESCROW-PT-*`와 `trade-api.md`의 해당 엔드포인트가 정본이며 이 문서가 다시 정의하지 않는다.** 이 절은 그 엔드포인트들이 다루지 않는 **읽기 표면** 둘(계좌 연결 상태, 포인트 내역)을 정의하고, `ACC-BANK-*`가 계좌 연결 두 엔드포인트의 동작에 부가하는 규칙을 명시한다.

### GET /api/linked-accounts

본인 계좌 연결 상태를 조회한다.

- **목적**: 인증 완료 계좌와 인증 진행 중 계좌를 한 번에 확인.
- **액터**: `USER`(본인). 판매자 정산 수취 전용이다 — 환불은 카드 결제 취소로 처리하므로 구매자는 계좌를 연결할 필요가 없다(`ACC-BANK-001`, 2026-09-01 개정).
- **소유 조건**: `linked_account.user_id = :authUserId`인 행만 반환한다. 타인의 계좌를 지정하는 파라미터는 없다.
- **헤더**: `Authorization` 필수.
- **쿼리**: 없다. **커서 페이지네이션을 쓰지 않는다** — 인증 완료 계좌는 사용자당 최대 1건이고 인증 대기 계좌도 최신 1건만 의미가 있으므로 목록이 아니라 고정 스키마 객체로 응답한다.

응답 `200 OK`

```json
{
  "verified": {
    "id": 12,
    "bankCode": "001",
    "maskedAccountNo": "001617******8792",
    "holderName": "김구매",
    "verified": true,
    "verifiedAt": "2026-08-26T18:03:11+09:00",
    "purpose": ["SETTLEMENT"]
  },
  "pending": {
    "id": 15,
    "bankCode": "088",
    "maskedAccountNo": "088201******4413",
    "holderName": "김구매",
    "verified": false,
    "verifiedAt": null,
    "purpose": ["SETTLEMENT"]
  }
}
```

- 각 객체의 필드 집합은 자동구매 API 문서 §2의 `linked_account` 표현과 정확히 같다. 필드를 더하지 않는다.
- 인증 완료 계좌가 없으면 `"verified": null`이다. 인증 진행 중 계좌가 없으면 `"pending": null`이다.
- **`pending`은 지금 코드를 넣을 수 있는 계좌다.** 인증되지 않은 행 중에서 가장 최근 `ACCOUNT_AUTH_OPEN`의 계좌 하나이고, 그 송금이 거절됐거나(`FAILED`), 시작한 지 10분이 지났거나, 그 코드에 5회 실패했거나, 이미 통과한 코드면 `null`이다(`ACC-BANK-003`). 교체로 인증이 풀린 옛 계좌와 만료된 계좌는 받을 코드가 없으므로 여기 나오지 않는다 — 같은 번호로 다시 연결하면 다시 나온다(자동구매 API 문서 §2). 10분은 표시 기준이고 실제 만료 판정은 제공자다(`A1087`).
- `verified`와 `pending`이 동시에 non-null인 상태가 **계좌 교체 진행 중**이다(`ACC-BANK-004`). 이때도 정산 수취 계좌는 여전히 `verified` 쪽이다. 환불은 이 계좌와 무관하다(카드 결제 취소, `AP-PAY-011`).
- 계좌번호 원문, `authText`, `authCode`, 기관 인증정보, 제공자 원문 payload는 이 응답에 없다.

상태·`version` 선행조건: 없음(조회). `linked_account`는 `version`을 두지 않는다.

멱등성: 해당 없음(조회).

부수 효과: 없다. 제공자 호출과 `financial_operation`이 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

계좌가 하나도 없는 회원도 404가 아니라 `{"verified": null, "pending": null}`과 함께 200이다. 계좌 미연결은 구매자에게는 아무 영향이 없지만, 판매자는 인증 완료 계좌 없이는 매물을 등록할 수 없다(`ACC-BANK-005`, `listing-api.md`의 `LIST-REG-007`이 시행 지점).

- **요구사항**: ACC-BANK-001, ACC-BANK-004, ACC-BANK-005

### GET /api/users/me/points

본인 포인트 내역(원장)을 커서 기반으로 조회한다(2026-09-01 신설).

- **목적**: `point_transaction` 원장 조회. 잔액 자체는 `GET /api/users/me`의 `pointBalance`가 이미 준다.
- **액터**: `USER`(본인).
- **소유 조건**: `point_transaction.user_id = :authUserId`인 행만 반환한다.
- **헤더**: `Authorization` 필수.
- **쿼리**: `cursor`(선택), `limit`(기본 20, 최대 100).

응답 `200 OK`

```json
{
  "items": [
    {
      "id": 401,
      "amount": 21300,
      "reason": "PENALTY_COMPENSATION",
      "refId": 88,
      "createdAt": "2026-08-30T11:02:03+09:00"
    },
    {
      "id": 388,
      "amount": -5000,
      "reason": "PURCHASE_REDEMPTION",
      "refId": 9101,
      "createdAt": "2026-08-27T19:40:11+09:00"
    }
  ],
  "nextCursor": null,
  "hasNext": false
}
```

- 정렬은 `created_at` 내림차순, 최신 내역부터다.
- `reason`은 `PENALTY_COMPENSATION`(판매자 페널티 보상 — 판매자 취소와 판매자 귀책 분쟁 환불 둘 다, `ESCROW-PT-003`·`ESCROW-PT-004`)·`PURCHASE_REDEMPTION`(구매 시 사용)·`REDEMPTION_REVERSED`(환불로 사용분 복원, 둘 다 `ESCROW-PT-005`) 셋뿐이다.
- `refId`는 `reason`에 따라 `cancellation_penalty.id` 또는 `` `order`.id ``를 가리키는 논리 참조다. 어느 리소스를 가리키는지는 `reason`으로 판정한다 — 별도 타입 필드를 두지 않는다.
- 원장 행은 수정·삭제되지 않는다. 이 API는 조회 전용이며 원장에 쓰기를 하는 경로가 아니다.

상태·`version` 선행조건: 없음(조회). `point_transaction`은 `version`을 두지 않는다.

멱등성: 해당 없음(조회).

부수 효과: 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | `cursor` 해석 실패 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `VALIDATION_FAILED` | 422 | `limit > 100` 또는 정수가 아님 |

- **요구사항**: ESCROW-PT-003, ESCROW-PT-005

### 8.1 기존 두 엔드포인트에 부가되는 규칙 (새 엔드포인트 없음)

| 규칙 | 적용 대상 | 내용 |
|---|---|---|
| `ACC-BANK-001` | `POST /api/linked-accounts/{linkedAccountId}/verify` | 인증 완료 계좌는 사용자당 **정확히 1건**이다. 판매자 정산 수취 전용이며(구매자 환불은 카드 취소라 이 계좌를 쓰지 않는다), 여러 계좌 중 하나를 고르는 기능은 존재하지 않으므로 그런 선택 파라미터·엔드포인트 호출은 404다 |
| `ACC-BANK-002` | 두 엔드포인트 모두 | 인증은 1원 송금 적요의 **4자리 코드**를 사용자가 되돌려 제출해 성공한 경우에만 `verified_at`을 기록한다. `holder_name`은 금융망 응답값을 저장하며 사용자 지정값은 반영하지 않는다 |
| `ACC-BANK-003` | `POST /api/linked-accounts/{linkedAccountId}/verify` | 인증코드는 발급 후 **10분**에 만료하고(409 `ACCOUNT_AUTH_EXPIRED`) **5회 실패 후 폐기**된다(429 `RATE_LIMITED` 이후 재제출은 409 `ACCOUNT_AUTH_NOT_ISSUED`로 귀결되며 사용자는 계좌 연결부터 다시 시작한다). **폐기·만료는 이전에 인증된 계좌에 아무 영향을 주지 않는다** |
| `ACC-BANK-004` | `POST /api/linked-accounts/{linkedAccountId}/verify` | 새 계좌의 검증이 **성공하는 그 트랜잭션에서만** 이전 인증 계좌의 `verified_at`을 `NULL`로 되돌려 인증 완료 계좌를 1건으로 유지한다. 교체를 시작했다는 이유만으로 기존 인증을 비우지 않는다 — 비우면 교체 도중 발생한 정산이 사용자가 아무것도 하지 않았는데 멈춘다 |
| `ACC-BANK-005` | `POST /api/listings`(`listing-api.md`), 구매 경로 전체 | 매물 등록은 판매자에게 인증 완료 계좌가 있어야 가능하다 — 없으면 `listing-api.md`가 409 `LINKED_ACCOUNT_NOT_VERIFIED`로 거부한다(`LIST-REG-007`, 2026-09-01 개정). 등록이 성공했다면 그 이후 계좌가 0건이 되는 순간이 없으므로(`ACC-BANK-004`), 구매확정 시점의 정산은 계좌가 없어 보류되는 경우가 생기지 않는다. **`refund`(환불)는 카드 결제 취소라 계좌 연결과 무관하게 항상 즉시 실행된다**(`AP-ORDER-007`). 구매(수동구매·가격제안 결제·자동구매)는 구매자·판매자 어느 쪽에도 계좌를 요구하지 않는다 |

---

## 9. 웹 푸시 구독·알림 수단 설정 API

`push_subscription`은 기기 하나의 웹 푸시 구독이다(`ACC-PUSH-001`). 웹 푸시 수신 여부의 유일한 근거는 이 테이블에 행이 있는지이며 — `notification_channel_setting`에는 `WEB_PUSH` 줄을 두지 않는다(`ACC-PUSH-003`, `docs/erd/getit-erd.md` §3). 발송 자체(대기줄 적재·전송·`ACC-PUSH-002`의 구독 삭제)는 `AP-NOTIFY-001~003`이 정본이며 이 절이 다시 정의하지 않는다. 이 절은 **브라우저가 구독을 등록·해지하는 표면**과 **회원이 SMS 수신 여부를 켜고 끄는 표면**을 정의한다.

### GET /api/push/vapid-public-key

VAPID 공개키를 조회한다(추가 결정 D3).

- **목적**: 브라우저가 `PushManager.subscribe()`를 호출하려면 서버의 VAPID 공개키가 필요하다. 구독을 만들기 **전에** 불러야 하므로 인증 없이 연다.
- **액터**: 없음(비로그인 포함 누구나).
- **헤더**: 없음. `Authorization`이 실려 와도 검증하지 않는다.
- **쿼리**: 없다.

응답 `200 OK`

```json
{
  "publicKey": "BCE1z9Oi3ZtD-iVeyClm5Inib0p0JyMS3j-8x6zf6-7tB8LGtwkdrgBShUw22_N0eFQwrVJTb40Jx7RqeuUHDGo"
}
```

- 키가 설정되지 않은 환경(개발 등)에서는 `"publicKey": ""`이다. 이때 `WebPushChannel`도 등록되지 않으므로 웹 푸시 대기줄이 쌓이지 않는다(`WebPushProperties`).
- **VAPID 개인키는 이 응답에도, 어떤 응답에도 나가지 않는다.**

상태·`version` 선행조건: 없음(조회).

멱등성: 해당 없음(조회).

부수 효과: 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: 추가 결정 D3 (근거 `ACC-PUSH-001`)

### POST /api/push/subscriptions

구독을 등록한다.

- **목적**: 브라우저의 `PushSubscription.toJSON()` 값을 저장해 그 기기로 웹 푸시를 보낼 수 있게 한다.
- **액터**: `USER`·`ADMIN`(본인 자신).
- **소유 조건**: 없음 — 등록은 항상 호출자 본인 명의로 이루어진다. `userId`를 본문에 받지 않는다.
- **헤더**: `Authorization` 필수.

요청 본문

```json
{
  "endpoint": "https://web.push.apple.com/abc123",
  "p256dh": "aGVsbG8",
  "auth": "YXV0aA",
  "installationId": "f93dd1ba-80ca-49a7-949b-88ac3fb826ef"
}
```

- `endpoint`·`p256dh`·`auth`는 브라우저가 주는 이름을 그대로 쓴다.
- `endpoint`는 브라우저 푸시 서비스의 주소여야 한다. 서버가 이 주소로 직접 요청을 보내기 때문이다(`ACC-PUSH-001`). 허용하는 호스트는 `docs/integrations/web-push-contract.md`가 정본이다.
- `installationId`는 브라우저 설치에서 한 번 만들고 유지하는 16~64자 식별자다. endpoint가 갱신돼도 같은 설치의 이전 행을 교체하기 위해 사용한다.
- `p256dh`·`auth`는 브라우저의 본문 암호화 재료다. **어떤 응답에도 되돌려주지 않는다.**

응답 `204 No Content`

- **같은 `endpoint`로 다시 등록해도 행이 늘지 않는다.** 기존 행의 `user_id`·`p256dh`·`auth`만 갱신된다 — 재구독 시 브라우저가 같은 `endpoint`를 주므로, 멱등이 아니면 같은 기기에 알림이 여러 번 간다(`ACC-PUSH-001`).
- **같은 사용자·`installationId`로 다른 endpoint를 등록하면 기존 행의 endpoint를 교체한다.** 다른 설치의 구독은 유지한다(`ACC-PUSH-005`).
- **다른 사용자가 같은 `endpoint`로 등록하면 소유자가 그 사용자로 바뀐다.** 기기를 다른 계정이 쓰는 상황(공유 브라우저 재로그인 등)이며, 별도의 확인 절차는 없다.

상태·`version` 선행조건: 없음. `push_subscription`은 `version`을 두지 않는다.

멱등성: **등록은 멱등이다** — 같은 `endpoint`로 반복 호출해도 행은 1건이다(`AC-ACC-PUSH-001`).

부수 효과: `push_subscription` 1건 조회 후 갱신 또는 삽입(`endpoint` 유니크). 진짜 원자적 upsert가 아니라 조회-후-쓰기이므로, 같은 기기의 최초 등록 요청 두 개가 동시에 도착하면 드물게 하나가 유니크 제약에 걸려 500이 될 수 있다 — 자기 치유적이며(브라우저가 재시도), 발생 시 재시도로 해소된다. 트랜잭션 밖 호출은 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 스키마에 없는 필드 포함 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료, 또는 비밀번호를 재설정하기 전에 발급된 토큰(`ACC-AUTH-008`) |
| `VALIDATION_FAILED` | 422 | `endpoint`가 절대 https URL이 아니거나 512자 초과이거나 허용하지 않는 푸시 서비스(`fieldErrors[].code` = `UNSUPPORTED_PUSH_SERVICE`), `p256dh`·`auth`가 base64url 문자열이 아니거나 `installationId` 형식이 잘못됨 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-PUSH-001, ACC-PUSH-005

### DELETE /api/push/subscriptions

구독을 해지한다.

- **목적**: 더 이상 그 기기로 웹 푸시를 보내지 않게 한다(회원이 브라우저 알림 권한을 끈 경우 등).
- **액터**: `USER`·`ADMIN`(본인 자신).
- **소유 조건**: `push_subscription.user_id = :authUserId`. 타인 소유 구독을 해지하려는 호출은 403이다 — 존재를 숨기는 404로 바꾸지 않는다(`escrow-order-requirements.md` §1.2(c)).
- **헤더**: `Authorization` 필수.
- **쿼리**: `endpoint`(필수, 해지할 구독의 endpoint). 그 외 쿼리 파라미터는 400이다.

응답 `204 No Content`

- 이미 없는 `endpoint`를 지정해도 204다 — 이미 해지된 것과 구별할 이유가 없다.

상태·`version` 선행조건: 없음.

멱등성: 자연 멱등 — 같은 `endpoint`로 반복 호출해도 결과는 항상 204다.

부수 효과: 대상 `push_subscription` 행 삭제(있는 경우).

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | `endpoint` 외 쿼리 파라미터 포함, 또는 `endpoint` 누락 |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `FORBIDDEN` | 403 | 그 `endpoint`가 다른 회원 소유 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-PUSH-001

### GET /api/users/me/notification-settings

본인의 알림 수단 설정을 조회한다.

- **목적**: 회원이 SMS 수신 여부를 확인한다.
- **액터**: `USER`·`ADMIN`(본인 자신).
- **소유 조건**: 없음 — 토큰의 사용자만 조회한다. 다른 회원의 설정을 받는 경로는 없다.
- **헤더**: `Authorization` 필수.
- **쿼리**: 없다.

응답 `200 OK`

```json
{
  "sms": false
}
```

- **응답에 `webPush` 필드가 없다.** 이 기기가 웹 푸시를 받는지는 브라우저가
  `pushManager.getSubscription()`으로 스스로 안다 — 서버가 같은 상태를 또 알려주면 둘이
  어긋날 때 어느 쪽이 참인지 정할 수 없다(`ACC-PUSH-003`).
- **설정한 적이 없으면 `sms`는 `false`다.** `notification_channel_setting`에 행이 없으면
  꺼짐이다(`docs/erd/getit-erd.md` §3). **이 조회는 행을 만들지 않는다** — 조회가 쓰기를
  겸하면 읽기 트랜잭션이라는 가정이 깨지고, 한 번도 설정을 건드리지 않은 회원의 행이
  의미 없이 쌓인다.

상태·`version` 선행조건: 없음(조회). `notification_channel_setting`은 `version`을 두지 않는다.

멱등성: 해당 없음(조회).

부수 효과: 없다.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-PUSH-003 (추가 결정 D4)

### PATCH /api/users/me/notification-settings

본인의 SMS 수신 여부를 켜거나 끈다.

- **목적**: SMS는 기본 꺼짐이며 회원이 명시적으로 켜야 발송 대상이 된다(`ACC-PUSH-003`).
- **액터**: `USER`·`ADMIN`(본인 자신).
- **소유 조건**: 없음 — 토큰의 사용자 행만 쓴다.
- **헤더**: `Authorization` 필수.

요청 본문

```json
{
  "sms": true
}
```

- `sms`만 바꿀 수 있다. `webPush`나 그 밖의 필드를 실으면 400이다 — 이 API는 웹 푸시 상태를
  쓰지 않는다.

응답 `200 OK`

```json
{
  "sms": true
}
```

- **행이 없는 회원이 처음 호출해도** `notification_channel_setting` 행 1건이 생기거나
  갱신된다. 값이 `false`(끄기)여도 마찬가지로 행을 쓴다 — "행 없음"과 "행 있음·`false`"를
  구분해 껐다는 사실 자체를 기록하는 편이, 조회 경로에 "행이 없으면 이 값을 쓰라"는 특례를
  추가하는 것보다 단순하다.
- **같은 회원에 반복 호출해도 행은 늘지 않는다.** `(user_id, channel)` 복합 기본키가
  있고, 존재하면 갱신하고 없으면 삽입한다.

상태·`version` 선행조건: 없음.

멱등성: **자연 멱등** — 같은 `sms` 값으로 반복 호출해도 결과는 항상 그 값이고 행은 1건이다.

부수 효과: `notification_channel_setting`의 `(user_id, 'SMS')` 행 1건 조회 후 갱신 또는 삽입.

오류

| `code` | HTTP | 발생 조건 |
|---|---|---|
| `MALFORMED_REQUEST` | 400 | 스키마에 없는 필드 포함(`webPush` 등) |
| `UNAUTHENTICATED` | 401 | 토큰 없음·만료 |
| `VALIDATION_FAILED` | 422 | `sms` 누락(`null`) |
| `INTERNAL_ERROR` | 500 | 그 외 서버 실패 |

- **요구사항**: ACC-PUSH-003 (추가 결정 D4)

---

## 10. 추가 결정

요구사항 문서에 엔드포인트로 명시되지 않았으나 이 문서가 정의한 네 가지와 그 근거다.

- **D1. `GET /api/users/{userId}/reviews`.** `ACC-REV-003`이 코멘트를 저장하도록 정했지만 그것을 읽는 경로가 요구사항에 없다. 읽는 경로가 없으면 저장된 코멘트가 죽은 데이터가 되고, 구매자는 `reviewScore` 숫자 하나로만 판매자를 판단하게 된다. 공개 프로필과 같은 공개 읽기 경계(`ACC-PROF-004`)에 두고, 주문 식별자와 리뷰어 식별자는 노출하지 않아 공개 범위를 프로필과 동일하게 유지했다.
- **D2. `GET /api/users/{userId}/violations`.** `ACC-SANCT-005`는 위반 기록이 **본인과 `ADMIN`에게만** 조회된다고 규정하지만, `ACC-PROF-004`는 위반 기록을 **어느 프로필 응답에도 넣지 않는다**고 규정한다. 두 규칙을 동시에 만족시키는 방법은 프로필과 분리된 전용 조회 경로뿐이다. 본인용과 관리자용을 두 경로로 나누지 않고 하나로 둔 것은, 반환 필드가 완전히 같고 접근 판정이 `본인 또는 ADMIN` 한 줄이기 때문이다.
- **D3. `GET /api/push/vapid-public-key`.** `ACC-PUSH-001`은 구독 저장 규칙만 정하고 브라우저가 공개키를 어떻게 얻는지는 요구사항에 없다. 그러나 브라우저의 `PushManager.subscribe()`는 그 값 없이는 호출조차 안 된다 — 값을 못 구하면 등록 자체가 불가능하므로, 등록의 전제조건으로 조회 경로를 둔다. 인증을 요구하지 않는 이유는 구독을 만들기 **전에** 필요하기 때문이고(닭이 먼저), 값 자체가 공개 정보이기 때문이다(개인키가 아니다).
- **D4. `GET`·`PATCH /api/users/me/notification-settings`.** `ACC-PUSH-003`은 "SMS는 회원이 켜기 전까지 꺼져 있다"는 동작을 정하지만 회원이 그 상태를 확인하거나 바꾸는 경로는 요구사항에 없다 — 경로가 없으면 SMS는 영영 꺼진 채로만 남는다. 웹 푸시를 넣지 않은 이유는 `ACC-PUSH-003` 본문과 같다: 웹 푸시의 켜짐 여부는 `push_subscription` 행의 존재가 유일한 근거이고, 이 API가 같은 상태를 또 두면 둘이 어긋날 때 어느 쪽이 참인지 정할 수 없다.

이 네 경우를 제외하면 이 문서의 모든 엔드포인트는 §11의 표에서 하나 이상의 `ACC-*` ID에 직접 대응한다.

---

## 11. 요구사항 추적성

### 11.1 엔드포인트 → 요구사항

| 엔드포인트 | 요구사항 |
|---|---|
| `POST /api/auth/signup` | ACC-AUTH-001, ACC-AUTH-002, ACC-PHONE-002, ACC-PHONE-003, ACC-PHONE-005, ACC-PROF-001 |
| `POST /api/auth/login` | ACC-AUTH-002, ACC-AUTH-003, ACC-AUTH-004, ACC-AUTH-005, ACC-AUTH-006, ACC-AUTH-009 |
| `POST /api/auth/refresh` | ACC-AUTH-005, ACC-AUTH-006 |
| `POST /api/auth/logout` | ACC-AUTH-005, ACC-AUTH-007 |
| `POST /api/auth/password-reset` | ACC-AUTH-002, ACC-AUTH-005, ACC-AUTH-008, ACC-AUTH-009, ACC-PHONE-002, ACC-PHONE-003, ACC-PHONE-005 |
| `POST /api/phone-verifications` | ACC-AUTH-009, ACC-PHONE-001, ACC-PHONE-002, ACC-PHONE-003, ACC-PHONE-005, ACC-PHONE-006 |
| `POST /api/phone-verifications/{phoneVerificationId}/check` | ACC-PHONE-001, ACC-PHONE-002, ACC-PHONE-003, ACC-PHONE-004, ACC-PHONE-005 |
| `GET /api/users/me` | ACC-PROF-001, ACC-PROF-004, ACC-PROF-005, ACC-PROF-006, ACC-REV-006, ACC-VIBE-001, ACC-SANCT-001, ACC-SANCT-004 |
| `PATCH /api/users/me` | ACC-PROF-002, ACC-PROF-003 |
| `GET /api/users/{userId}` | ACC-AUTH-004, ACC-PROF-004, ACC-PROF-005, ACC-PROF-006, ACC-REV-006, ACC-VIBE-001 |
| `PUT /api/users/me/profile-image` | ACC-PROF-006 |
| `DELETE /api/users/me/profile-image` | ACC-PROF-006 |
| `GET /api/user-images/{key}` | ACC-PROF-006 |
| `GET /api/admin/users/{userId}` | ACC-AUTH-004, ACC-PROF-004, ACC-PROF-006, ACC-VIBE-001 |
| `POST /api/orders/{orderId}/reviews` | ACC-REV-001, ACC-REV-002, ACC-REV-003, ACC-REV-004, ACC-REV-005, ACC-PROF-003, ACC-VIBE-001 |
| `GET /api/users/{userId}/reviews` | ACC-REV-003, ACC-REV-006, ACC-PROF-004 (추가 결정 D1) |
| `GET /api/users/{userId}/violations` | ACC-SANCT-001, ACC-SANCT-005 (추가 결정 D2) |
| `GET /api/notifications` | ACC-NOTIF-001 |
| `POST /api/notifications/{notificationId}/read` | ACC-NOTIF-001 |
| `POST /api/notifications/read-all` | ACC-NOTIF-001 |
| `DELETE /api/notifications/{notificationId}` | ACC-NOTIF-001 |
| `POST /api/notifications/delete-read` | ACC-NOTIF-002 |
| `GET /api/linked-accounts` | ACC-BANK-001, ACC-BANK-004, ACC-BANK-005 |
| `GET /api/users/me/points` | ESCROW-PT-003, ESCROW-PT-005(`escrow-order-requirements.md` 정본) |
| `GET /api/push/vapid-public-key` | 추가 결정 D3 (근거 ACC-PUSH-001) |
| `POST /api/push/subscriptions` | ACC-PUSH-001, ACC-PUSH-005 |
| `DELETE /api/push/subscriptions` | ACC-PUSH-001 |
| `GET /api/users/me/notification-settings` | ACC-PUSH-003 (추가 결정 D4) |
| `PATCH /api/users/me/notification-settings` | ACC-PUSH-003 (추가 결정 D4) |

### 11.2 요구사항 → 구현 지점 (47개 전수)

| ID | 구현 지점 |
|---|---|
| ACC-AUTH-001 | `POST /api/auth/signup` — `user` 1건 생성, 기본값 세 개, `phoneVerificationId` 필수와 네 선행조건, 409 `EMAIL_DUPLICATE`·`NICKNAME_DUPLICATE` |
| ACC-AUTH-002 | `POST /api/auth/signup`(`password_hash`만 저장), `POST /api/auth/login`, §1.6(어떤 프로필 응답에도 비밀번호 없음) |
| ACC-AUTH-003 | `POST /api/auth/login` — 단일 401 `AUTHENTICATION_FAILED`, 동일 비용 더미 연산 |
| ACC-AUTH-004 | §1.3 전역 인증 규율, `GET /api/users/{userId}`(공개 읽기 제외), `GET /api/admin/users/{userId}`(403 역할 불일치), 권한 승격 엔드포인트 부재(404) |
| ACC-AUTH-005 | §1.4, `POST /api/auth/login`·`POST /api/auth/refresh`의 `expiresAt` = 발급 + 24시간. 액세스 토큰 개별 폐기 경로 부재(404), `POST /api/auth/logout`이 액세스 토큰을 무효화하지 않음 |
| ACC-AUTH-006 | `POST /api/auth/login`(세션 생성), `POST /api/auth/refresh`(회전, 404/409) |
| ACC-AUTH-007 | `POST /api/auth/logout`(세션 폐기, 자연 멱등) |
| ACC-AUTH-008 | `POST /api/auth/password-reset` — 코드 대조(403, 상한 1 소모)와 상한 초과(429), 번호로 회원 조회(404 `ACCOUNT_NOT_FOUND`), 부수효과 1~5(비밀번호 교체·인증 건 소진·세션 일괄 폐기·푸시 구독 삭제·토큰 0개) |
| ACC-AUTH-009 | `POST /api/auth/login` — 429 `RATE_LIMITED`. `POST /api/auth/password-reset` 성공은 그 계정의 기록을 지운다 |
| ACC-PHONE-001 | `POST /api/phone-verifications`(발송 0회, 코드를 응답으로 내려줌), `POST .../check`(트랜잭션 밖 제공자 조회 1회, 도착이 확인될 때만 `verified_at` 기록) |
| ACC-PHONE-002 | `phone_verification`(§1.7) — 접두사 + 6자리 원문, `expires_at = now + 5분`. 발급 상한(번호당 3분에 3건)과 조회 상한(`check_count` 10회) 모두 429 `RATE_LIMITED`. 조회 상한은 확인(§3)과 가입(§2) 두 경로가 함께 쓰고, 두 경로 모두 코드 불일치가 그 칸을 1 태운다. 409 `PHONE_CODE_EXPIRED`·`PHONE_CODE_DISCARDED` |
| ACC-PHONE-003 | `POST /api/phone-verifications`의 409 `PHONE_NUMBER_TAKEN`(`SIGNUP`·`CHANGE`만), `POST .../check` 부수효과 4(교체는 확인 성립 시점에만), `POST /api/auth/signup` 부수효과 1 |
| ACC-PHONE-004 | §3 도입부, `POST .../check` 부수효과 4. 발송 절차 자체는 `AP-NOTIFY-001~003`이 정본 |
| ACC-PHONE-005 | `POST /api/phone-verifications`의 `purpose` 필드와 목적별 소유·열거 규칙, `POST .../check`의 403(`CHANGE` 타인)과 부수효과 4·5, `POST /api/auth/signup`의 선행조건 네 개와 부수효과 3, `POST /api/auth/password-reset`의 선행조건과 부수효과 2(`PASSWORD_RESET` 소진) |
| ACC-PHONE-006 | `POST /api/phone-verifications`의 `currentPassword`(`CHANGE`만) — 422 `CURRENT_PASSWORD_REQUIRED`·`CURRENT_PASSWORD_MISMATCH`, 번호 선점 검사보다 앞선 대조, 로그인 시도 상한 공유(429) |
| ACC-BANK-001 | `GET /api/linked-accounts`(`verified` 최대 1건), §8.1 |
| ACC-BANK-002 | §8.1 — 정본은 `POST /api/linked-accounts/{linkedAccountId}/verify` |
| ACC-BANK-003 | §8.1 — 10분 만료, 5회 실패 후 폐기, 기존 인증 계좌 불변 |
| ACC-BANK-004 | §8.1, `GET /api/linked-accounts`의 `verified` + `pending` 동시 노출 |
| ACC-BANK-005 | §8.1, `GET /api/linked-accounts`가 계좌 0건에도 200(구매자에겐 문제 없음). 등록 시행 지점은 `listing-api.md`의 `LIST-REG-007` |
| ACC-NOTIF-001 | `GET /api/notifications`(최신순, `unreadCount`, 본인 한정), 건별·전체 읽음(첫 시각 보존), 사용자별 숨김(`dismissed_at`, 타인 403). 읽음 취소 부재(404) |
| ACC-NOTIF-002 | `POST /api/notifications/delete-read` — 본인의 읽은 알림만 `dismissed_at` 기록, 안 읽은 알림·타인 알림 불변, 대상 0건도 200(`deletedCount: 0`) |
| ACC-PROF-001 | `POST /api/auth/signup` 부수효과 1, `GET /api/users/me` |
| ACC-PROF-002 | `PATCH /api/users/me` — `version` 필수, 409 `VERSION_CONFLICT`·`NICKNAME_DUPLICATE`, 타인 변경 경로 부재 |
| ACC-PROF-003 | `PATCH /api/users/me`(스키마에 `reviewScore` 없음 → 400), `POST /api/orders/{orderId}/reviews`(유일한 쓰기 경로는 리뷰 평균 재계산) |
| ACC-PROF-004 | §1.6 두 표현, `GET /api/users/me` / `GET /api/users/{userId}` / `GET /api/admin/users/{userId}` |
| ACC-PROF-005 | §1.6 `sellerCancelledOrderCount`(`CANCELLED` 주문 집계, 별도 컬럼 없음) |
| ACC-PROF-006 | `PUT /api/users/me/profile-image`(등록·교체), `DELETE /api/users/me/profile-image`(삭제, 자연 멱등), `GET /api/user-images/{key}`(공개 조회, 404 존재 은닉), 타인 지정 경로 부재(404) |
| ACC-REV-001 | `POST /api/orders/{orderId}/reviews` — 구매자만(403), `ux_review_order`로 주문당 1건(409) |
| ACC-REV-002 | 같은 엔드포인트 — `CONFIRMED`만 허용, 그 외 409 `ORDER_NOT_REVIEWABLE`. `SELLER_WON`으로 확정된 주문도 대상 |
| ACC-REV-003 | 같은 엔드포인트 — `score` 1–5 정수(422), `comment` 선택 |
| ACC-REV-004 | 같은 엔드포인트의 "수정·삭제 엔드포인트는 존재하지 않는다"(404) |
| ACC-REV-005 | 같은 엔드포인트 부수효과 2 — 같은 트랜잭션에서 전체 평균 재계산 |
| ACC-REV-006 | §1.6 `reviewScore = null`, `GET /api/users/{userId}/reviews`의 0건 응답. 비교 규칙은 `AP-MATCH-005`·`AP-MATCH-006`이 정본 |
| ACC-VIBE-001 | §1.6 `encoreVibeScore`(baseline 50, null 없음), `POST /api/orders/{orderId}/reviews` 부수효과 3(점수별 고정 가감치 증분, 0~100 클램프) |
| ACC-VIBE-002 | 이 문서의 범위 밖 — 화면 표시 규칙이다. 등급은 §1.6 `encoreVibeScore`에서 파생되며 응답 필드를 더하지 않는다. 시행 지점은 프론트 `features/profile/vibeTier.ts`. 엔드포인트 없음 |
| ACC-SANCT-001 | §1.5 응답 형태, §1.6, `GET /api/users/{userId}/violations`. `sell_suspended_until`을 직접 쓰는 엔드포인트 부재(404) |
| ACC-SANCT-002 | §1.4 — 이 문서의 어떤 엔드포인트도 `seller_status`를 검사하지 않는다 |
| ACC-SANCT-003 | §1.5 — 거부 응답 본문에 `sellerStatus`와 `sellSuspendedUntil` 동봉, 상태 변경 0건 |
| ACC-SANCT-004 | `GET /api/users/me`의 `sellerStatus`·`sellSuspendedUntil`·`reactivationPendingListingCount` |
| ACC-SANCT-005 | `GET /api/users/{userId}/violations` — `disputeId`·`resolvedBy` 포함, 제3자 403, 공개 프로필 미노출 |
| ACC-SANCT-006 | §12 내부 트리거 T1 |
| ACC-PUSH-001 | `POST /api/push/subscriptions`(`endpoint` 유니크, 조회 후 갱신 또는 삽입으로 소유자 갱신), `DELETE /api/push/subscriptions`(본인 소유만 삭제, 403 존재 은닉 안 함) |
| ACC-PUSH-002 | 이 문서의 범위 밖 — 시행 지점은 `WebPushChannel`·`PushConsumer`(전송 방식이 `db`이면 `NotificationDeliveryWorker`)(발송 실패 응답에 따른 구독 삭제). 엔드포인트 없음 |
| ACC-PUSH-003 | `GET`·`PATCH /api/users/me/notification-settings`(SMS 조회·변경, 행 없으면 `false`, 조회는 행을 만들지 않음), `docs/erd/getit-erd.md` §3(`notification_channel_setting`에 `WEB_PUSH` 행을 두지 않음) |
| ACC-PUSH-004 | 이 문서의 범위 밖 — 시행 지점은 `AP-NOTIFY-001~003`(채널별 발송 여부 판정). 엔드포인트 없음 |
| ACC-PUSH-005 | `POST /api/push/subscriptions` — 같은 회원·`installationId`의 새 endpoint는 기존 행을 교체하고 다른 설치의 구독은 유지 |

---

## 12. 내부 트리거 (엔드포인트 없음)

| 트리거 | 주기 | 동작 | 요구사항 |
|---|---|---|---|
| T1. 판매 정지 만료 스케줄러 | 1분 | `ix_user_suspension (seller_status, sell_suspended_until)`로 `seller_status = 'TEMPORARILY_SUSPENDED' AND sell_suspended_until <= now`인 회원을 찾아 **같은 트랜잭션에서** `seller_status = 'ACTIVE'`, `sell_suspended_until = NULL`로 기록한다. `PERMANENTLY_SUSPENDED`는 `sell_suspended_until`이 NULL이므로 스캔 대상이 아니며 어떤 경과로도 `ACTIVE`가 되지 않는다. **`listing`은 한 행도 쓰지 않는다** — `SUSPENDED_BY_POLICY → AVAILABLE`을 기록하는 유일한 주체는 `LIST-STATE-006`의 판매자 직접 재활성화 요청이고, 그 요청은 `LIST-STATE-007`의 판매자 상태 확인을 지난다. `user.version`을 증가시키지 않는다. 밀린 주기를 되돌려 실행하는 보정 로직을 두지 않는다 | ACC-SANCT-006, ACC-SANCT-001 |

이 전이를 HTTP로 노출하는 엔드포인트는 존재하지 않는다. 사용자가 만료를 앞당기거나 `seller_status`를 직접 쓰는 경로를 호출하면 404다.
