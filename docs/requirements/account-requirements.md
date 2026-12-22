# 회원·계정·판매자 신뢰도 기능 요구사항 정의서

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` (§7.7, §9.4, §10, §11.3)
> 공유 계약: 고정 어휘·문서 형식·경계 규칙은 GETIT 요구사항 공유 계약을 따른다.
> 작성일: 2026-08-27 · 접두사: `ACC`

## 1. 목적과 범위

이 문서는 GETIT의 계정 경계를 정의한다. 회원가입과 로그인, 인증 토큰, SMS 알림이 사용할 인증된 휴대전화번호, `user` 프로필(`nickname`, `review_score`, `seller_status`, `sell_suspended_until`), 주문 리뷰와 그로부터 파생되는 `review_score`, 그리고 **판매 제한 상태를 가진 사용자가 무엇을 할 수 있고 없는가와 그 상태의 노출**이 범위다.

원본 설계 문서에는 인증·회원가입 절이 없다. 따라서 이 문서의 인증 관련 조항은 §10 `user` 테이블과 §9.4 "회원의 인증된 휴대전화번호", 공유 계약의 `Authorization: Bearer <access-token>` 규율에서 파생한 최소 설계이며, 파생 근거는 §10 미결 사항에 모두 기록한다.

### 1.1 범위 밖 (원본 문서가 만들지 않기로 한 것 + 다른 문서가 정본인 것)

- 소셜 로그인, 이메일 인증, 세션 목록·다중 기기 로그아웃 관리, 2단계 인증. 원본 문서에 근거가 없고 6주 데모의 어떤 기능도 이것을 필요로 하지 않는다. **비밀번호 재설정은 2026-09-10에 이 목록에서 빠졌다** — 뒤집은 경위는 §10의 가정 A1에 있고 규범 문장은 `ACC-AUTH-008`이다.
- 결제수단(정기결제 카드) 등록·교체·해지, 그리고 계좌 연결·결제수단 외부 호출의 `financial_operation` 시작 마커와 복구 규칙. `AP-REG-008`이 정본이며 여기서는 재정의하지 않는다. 계좌 연결의 **사용자 측 계약**(누가·몇 개·어떻게 인증·교체·미연결의 효과)은 §5-2가 정의한다.
- 정산 이체의 실행, 환불(카드 취소)의 실행. `AP-ORDER-004`·`AP-PAY-011`이 정본이며 §5-2는 매물 등록에 인증 계좌를 요구한다는 사실만 지목한다(등록 시점에 이미 걸러지므로 정산 시점의 계좌 부재는 발생하지 않는다).
- 알림 저장·발송 절차 자체(결과 트랜잭션 안 저장, 커밋 뒤 릴레이·소비자 발송, SMS 발신번호 사전 등록, 발송 실패의 무해성). `AP-NOTIFY-001~003`이 정본이며 이 문서는 **발송 대상이 될 수 있는 휴대전화번호의 조건**만 정의한다.
- 판매자 제재의 발생 조건·누적 횟수·기간 산정·판정 절차. `AP-ORDER-006`과 에스크로 주문 요구사항 문서(분쟁)가 정본이며 이 문서는 **제재 상태의 효과 범위와 노출, 그리고 임시 정지 기간이 끝났을 때의 상태 복귀(`ACC-SANCT-006`)**만 정의한다.
- 제재로 `SUSPENDED_BY_POLICY`가 된 매물의 재활성화와 `AVAILABLE` 복귀 경로의 판매자 상태 가드. `LIST-STATE-006`·`LIST-STATE-007`이 정본이다.
- HTTP 오류코드 관례(스키마에 없는 필드 400, 스키마에 있는 필드의 잘못된 값 422, 타인 리소스 행위 403, 없는 기능 404). `escrow-order-requirements.md` §1.2가 정본이며 이 문서는 그 관례를 적용만 한다.
- 분쟁 제기·증빙·판정, 주문 상태 전이, 정산·환불. 에스크로 주문 요구사항 문서와 `AP-ORDER-001~008`이 정본이다.
- 매칭에서 `min_seller_review_score`를 비교하는 방식. `AP-MATCH-005`·`AP-MATCH-006`이 정본이며 이 문서는 비교 대상 값인 `review_score`의 산출과 미평가 표현만 정의한다.
- GETIT 자체 잔액·충전·출금, 벌금·보증금, 플랫폼 수수료. 원본 §3.1·§7.7·§14.1이 만들지 않기로 한 것이다.

## 2. 액터

- 회원 (구매자와 판매자를 겸하는 하나의 계정)
- 관리자
- 비로그인 방문자
- API
- 인증 서비스 (토큰 발급·검증)
- 리뷰 집계 서비스 (`review_score` 재계산)
- SMS 제공자 (알림 SMS 발송)
- 판매 정지 만료 스케줄러 (이 문서가 `ACC-SANCT-006`으로 소유한다. 제재의 발생 자체는 `AP-ORDER-006`이 정본)

## 3. 요구사항 매니페스트

아래 표가 규범(normative) 원본이다. 각 ID는 §4–§8에 원자적 한국어 요구사항으로, §9에 `AC-<ID>` 인수 조건 한 행으로 정확히 한 번씩 대응한다.

| ID | Normative rule |
|---|---|
| ACC-AUTH-001 | Sign-up requires a unique email, a password, a unique nickname, and a phone number whose ownership has already been verified, and creates one user with default seller_status ACTIVE. |
| ACC-AUTH-002 | Passwords are stored only as a one-way salted hash and are never returned by any API. |
| ACC-AUTH-003 | Login returns one access token on success and one indistinguishable rejection for wrong email and wrong password. |
| ACC-AUTH-004 | Every protected endpoint authenticates by Bearer access token, USER reaches only its own resources, and ADMIN reaches disputes and reconciliation. |
| ACC-AUTH-005 | The access token expires 24 hours after issue and its own validity cannot be revoked before then. |
| ACC-AUTH-006 | Login also issues a refresh token backed by a server-side session record; a valid, unrevoked refresh token exchanges for a new access token and a new refresh token, and revokes the one just presented. |
| ACC-AUTH-007 | Logout revokes the session behind the presented refresh token; a revoked, expired, or unknown refresh token is rejected and grants nothing. |
| ACC-AUTH-008 | Proving ownership of a verified phone number replaces the password of the single account holding that number, consumes the verification, revokes every live session of that member, deletes every web push subscription of that member, discards that member's unfinished phone-number change, and issues no token. |
| ACC-AUTH-009 | Login attempts are limited per client address and account and per client address, counted before the password is checked, and the limit reveals nothing about whether the account exists. |
| ACC-PHONE-001 | Phone verification issues a numeric code that the member sends by SMS to the shared shortcode, and records verified_at only when a server-side lookup at the provider confirms that message arrived from that number. |
| ACC-PHONE-002 | A verification code is 6 digits behind a service prefix, expires 5 minutes after issue, is stored as plain text because the lookup needs it, must be presented to use its verification, and is capped by a per-number issuance limit and a per-verification lookup limit. |
| ACC-PHONE-003 | A verified phone number belongs to exactly one account, and replacing a number swaps the number and verified_at together in one transaction only when the new number is verified. |
| ACC-PHONE-004 | SMS is dispatched only to a number with verified_at set; without one the web notification is still persisted and no SMS call is made. |
| ACC-PHONE-005 | A verification is issued for exactly one purpose out of SIGNUP, CHANGE and PASSWORD_RESET, which decides whether it is bound to a member and what consumes it once ownership is proven. |
| ACC-PHONE-006 | Issuing a CHANGE verification requires the member's current password, checked before any other issuance rule and counted against the login attempt limit; a missing or wrong password issues nothing. |
| ACC-BANK-001 | Sellers link a bank account for settlement, and a user holds at most one verified account; buyers no longer need one, since refunds are a card cancellation. |
| ACC-BANK-002 | An account is verified by a 1 KRW transfer whose 4-digit code the user submits back, and only a successful check records verified_at. |
| ACC-BANK-003 | The verification code lives 10 minutes and is discarded after 5 failed checks, and a discarded or expired code leaves the previously verified account untouched. |
| ACC-BANK-004 | Linking a new account replaces the previously verified one only at the moment the new one passes verification. |
| ACC-BANK-005 | A seller must already have a verified linked account before registering a listing; purchase requires no linked account for either buyer or seller. |
| ACC-NOTIF-001 | A user lists their own notifications newest first and marks them read, where read_at records when that user read it and never gates dispatch. |
| ACC-NOTIF-002 | A user hides every notification they have already read from their own inbox in one request, leaving unread notifications and other users' notifications untouched. |
| ACC-PUSH-001 | A push subscription is stored per device, and re-registering the same endpoint updates the owner instead of creating another row; endpoints outside known browser push services are rejected. |
| ACC-PUSH-002 | A subscription the push service reports as gone is deleted, and no further delivery is attempted to it. |
| ACC-PUSH-003 | Notification channels are switched per channel, and SMS is off until the member turns it on. |
| ACC-PUSH-004 | A member with no push subscription and SMS off reads notifications only in the in-app list. |
| ACC-PUSH-005 | A browser installation keeps one subscription per member; registering a new endpoint from the same installation replaces its previous row, while other installations keep theirs. |
| ACC-PROF-001 | The user record carries nickname, review_score, seller_status, and sell_suspended_until, defaulting to seller_status ACTIVE, sell_suspended_until NULL, and review_score NULL. |
| ACC-PROF-002 | Nickname is unique across accounts and only its owner may change it, with an integer version on the update. |
| ACC-PROF-003 | review_score is derived only from the average of that user's review scores and no endpoint or administrator action writes it directly. |
| ACC-PROF-004 | The public profile exposes only nickname, review_score, seller_status, cumulative seller cancellations, and the profile image, while sell_suspended_until, email, and phone number are visible to the owner and ADMIN only. |
| ACC-PROF-005 | Cumulative seller cancellations are aggregated from that seller's CANCELLED orders and are the only reputation consequence of AP-ORDER-005. |
| ACC-PROF-006 | A member may register, replace, and delete one profile image. Only the owner changes it; the server stores a single 256x256 JPEG converted from the upload and discards the original. The stored image is addressed only by a per-account random key, never by member id. When absent the image field is null and the server generates no placeholder. |
| ACC-REV-001 | Exactly one review per order may be written, by that order's buyer, about that order's seller. |
| ACC-REV-002 | A review may be written only after the order reaches CONFIRMED, and never for CANCELLED, REFUNDED, REFUND_PENDING, DISPUTED, PAID, or TICKET_SENT orders. |
| ACC-REV-003 | A review score is an integer from 1 to 5 and a free-text comment is optional. |
| ACC-REV-004 | Reviews cannot be edited or deleted after submission. |
| ACC-REV-005 | Writing a review recalculates the seller's review_score as the average of all that seller's review scores in the same transaction. |
| ACC-REV-006 | A seller with no review has review_score NULL, which mismatches any agent that sets min_seller_review_score. |
| ACC-VIBE-001 | Writing a review increments the seller's encore_vibe_score by a fixed amount keyed to that review's score, clamped to 0-100, starting from a baseline of 50. |
| ACC-VIBE-002 | The screen shows encore_vibe_score together with one of four audience-reaction tiers derived only from that score: 0-39 조용한 객석, 40-59 박수, 60-79 환호, 80-100 앵콜. |
| ACC-SANCT-001 | sell_suspended_until is non-null only while seller_status is TEMPORARILY_SUSPENDED and is NULL for ACTIVE and PERMANENTLY_SUSPENDED. |
| ACC-SANCT-002 | Buyer-side endpoints never inspect seller_status, so the scope of a sanction defined by AP-ORDER-006 needs no per-endpoint restatement. |
| ACC-SANCT-003 | A permission denial caused by a sanction carries seller_status and, for a temporary suspension, sell_suspended_until in its response body. |
| ACC-SANCT-004 | The seller's own screen shows the sanction state, the release time for a temporary suspension, and the count of listings awaiting manual reactivation. |
| ACC-SANCT-005 | Each violation record is readable by its seller and ADMIN and references the deciding dispute and the resolving administrator. |
| ACC-SANCT-006 | When sell_suspended_until passes, the expiry scheduler sets seller_status to ACTIVE and sell_suspended_until to NULL, never expires PERMANENTLY_SUSPENDED, and reactivates no listing. |

## 4. 인증·계정 요구사항

원본 문서는 인증 방식을 규정하지 않지만 `Authorization: Bearer <access-token>`, `USER`는 본인 리소스만, `ADMIN`은 분쟁·대사라는 접근 규율은 공유 계약에 고정되어 있다. 아래 요구사항은 그 규율을 성립시키는 최소 집합이다. 6주 안에 자동구매·에스크로·검색·채팅을 모두 동작시켜야 하므로 계정 기능은 그 이상으로 넓히지 않는다.

- **ACC-AUTH-001** 회원가입은 유일한 이메일, 비밀번호, 유일한 닉네임, 그리고 **소유 확인을 마친 휴대전화번호**를 받아 `user` 1건을 생성하고 `seller_status = ACTIVE`, `sell_suspended_until = NULL`, `review_score = NULL`로 초기화한다. 그 번호와 확인 시각을 `user`에 함께 기록한다.
  - 이메일 형식 위반, 비밀번호 길이 미달, 닉네임 길이 위반은 값 검증 실패(422)이고 `user`를 만들지 않는다.
  - 이미 사용 중인 이메일 또는 닉네임은 충돌(409)이고 `user`를 만들지 않는다.
  - 소유 확인은 `SIGNUP` 목적의 인증 건으로 미리 마쳐야 한다(`ACC-PHONE-005`). 아직 확인되지 않은 건, 이미 소진된 건, 확인 후 유효 시간이 지난 건으로는 가입할 수 없고 어느 경우도 `user`를 만들지 않는다. 그 인증 건은 가입 성공과 같은 트랜잭션에서 소진되므로 **같은 건으로 두 번 가입할 수 없다.**
  - 계좌 연결과 결제수단 등록은 여전히 가입 시점에 요구하지 않는다. `AP-REG-008`이 필요한 시점에 요구한다.
  - **가입을 가볍게 유지한다는 원래 결정을 번호 하나만큼 뒤집은 것이다.** 근거는 §10의 가정 A3다 — 계정 복구 수단이 인증된 번호뿐인데 번호 없는 계정은 잠기면 열 방법이 없고, 이미 만들어진 계정 7건에는 번호가 없어 그 사실이 눈에 보이지 않는다. 외부 제공자 의존이 가입 경로에 들어오는 대가는 인정하고 받는다(제공자 키가 없는 환경에서는 가입이 503이다).
- **ACC-AUTH-002** 비밀번호는 솔트를 포함한 단방향 해시로만 저장하며 어떤 API 응답·알림 본문·로그에도 원문이나 해시를 싣지 않는다.
  - 복호화 가능한 형태로 저장하지 않는다. 잊은 비밀번호를 원문 그대로 돌려주는 경로는 어디에도 없다는 뜻이다. 번호 소유를 증명해 **새 비밀번호로 덮어쓰는** 경로는 있으며 그것이 `ACC-AUTH-008`이다 — 되찾는 것이 아니라 바꾸는 것이므로 이 요구사항과 충돌하지 않는다.
- **ACC-AUTH-003** 로그인 성공은 액세스 토큰 1개를 발급하고, 존재하지 않는 이메일과 틀린 비밀번호는 구분되지 않는 동일한 인증 실패(401)로 응답한다.
  - 응답 본문과 응답 시간으로 계정 존재 여부를 알아낼 수 없어야 한다. 계정 열거를 막기 위한 규칙이다.
- **ACC-AUTH-004** 보호 대상 엔드포인트는 `Authorization: Bearer <access-token>`으로 인증하며, 그 범위 안에서 `USER` 권한은 본인 소유 리소스만, `ADMIN` 권한은 분쟁과 대사 리소스를 다룰 수 있다.
  - 토큰이 없거나 유효하지 않으면 401, 유효하지만 타인 리소스에 접근하면 403이다.
  - **"본인 소유 리소스만"은 보호 대상 엔드포인트에만 적용된다.** 인증을 요구하지 않는 공개 읽기 엔드포인트는 이 제한의 대상이 아니며, 대표적인 것이 `ACC-PROF-004`가 정의하는 공개 프로필 조회다. 공개 프로필은 타인이 읽어도 403이 아니고 토큰이 없어도 401이 아니라 200이다. 이 규칙이 통제하는 것은 결제수단 목록, 계좌 정보, 주문 상세, 채팅방처럼 소유자가 정해진 리소스다.
  - `ADMIN` 권한은 회원가입으로 얻을 수 없고 초기 데이터로만 부여한다. 권한 승격 엔드포인트를 만들지 않는다.
  - **`ADMIN` 토큰은 요청마다 DB의 역할을 다시 본다.** 토큰은 만료까지 폐기할 수 없으므로(`ACC-AUTH-005`) 토큰에 적힌 역할만 믿으면 권한을 거둔 뒤에도 최대 24시간 동안 정산과 환불을 확정할 수 있다. 지금 `ADMIN`이 아니면 그 요청은 `USER`로 처리한다.
- **ACC-AUTH-005** 액세스 토큰은 발급 후 24시간에 만료된다. 액세스 토큰 자체는 상태를 저장하지 않는 자기완결형 토큰이며, 만료 전에 그 토큰만 개별 폐기하는 경로는 없다(로그아웃은 리프레시 토큰의 세션을 폐기할 뿐 이미 발급된 액세스 토큰을 즉시 무효화하지 않는다).
  - 만료된 액세스 토큰은 401이고 클라이언트는 리프레시 토큰으로 갱신하거나(`ACC-AUTH-006`) 재로그인한다.
- **ACC-AUTH-006** 로그인은 액세스 토큰과 함께 리프레시 토큰 1개를 발급하고, 그 토큰에 대응하는 세션 레코드 1건을 서버에 커밋한다. 유효하고 폐기되지 않은 리프레시 토큰을 제출하면 새 액세스 토큰과 새 리프레시 토큰을 발급하며, 같은 트랜잭션에서 제출된 리프레시 토큰의 세션을 폐기한다(회전).
  - 리프레시 토큰은 원문을 저장하지 않고 해시만 저장한다(`ACC-AUTH-002`의 비밀번호 저장 방식과 같은 원칙). 휴대전화 인증코드는 이 원칙의 예외이며 그 이유는 `ACC-PHONE-002`에 있다 — 코드는 비밀이 아니고 원문이 있어야 조회가 성립한다.
  - 세션은 발급 후 14일에 만료된다. 존재하지 않는 리프레시 토큰의 제출은 404, 만료·이미 폐기된(재사용) 토큰의 제출은 409이며 두 경우 모두 새 토큰을 발급하지 않는다(`escrow-order-requirements.md` §1.2의 오류코드 관례를 그대로 적용한다).
  - 회전은 리프레시 토큰 탈취 시 재사용 창을 좁히기 위한 최소 장치다. 탈취된 토큰의 재사용을 감지해 그 사용자의 다른 세션까지 연쇄 폐기하는 기능은 만들지 않는다(6주 데모 범위 밖).
  - 한 사용자가 여러 기기에서 로그인하면 세션이 여러 건 동시에 존재할 수 있다. 이는 자연스러운 결과일 뿐이며 그 목록을 사용자에게 보여주는 조회 경로는 만들지 않는다(§1.1 범위 밖).
- **ACC-AUTH-007** 로그아웃은 클라이언트가 제출한 리프레시 토큰에 대응하는 세션을 폐기한다(`revoked_at`을 기록). 폐기된 세션의 리프레시 토큰은 이후 갱신에 쓸 수 없다.
  - 로그아웃은 그 세션이 발급한 마지막 액세스 토큰을 무효화하지 않는다. 그 토큰은 `ACC-AUTH-005`에 따라 자신의 24시간 만료까지 그대로 유효하다.
  - 존재하지 않거나 이미 폐기·만료된 리프레시 토큰으로 로그아웃을 요청해도 200이며 그 무엇도 바뀌지 않는다(자연 멱등, `ACC-NOTIF-001`의 읽음 처리와 같은 원칙).
- **ACC-AUTH-008** 비밀번호 재설정은 소유 확인을 마친 `PASSWORD_RESET` 목적의 인증 건을 받아 그 번호로 가입한 회원의 비밀번호를 새 값으로 바꾸고, 같은 트랜잭션에서 그 인증 건을 소진하며 그 회원의 살아 있는 세션을 **전부** 폐기한다. 로그인 상태를 요구하지 않고 어떤 토큰도 발급하지 않는다.
  - 요청은 인증 건 식별자, 그 건의 코드, 새 비밀번호 셋뿐이다. 이메일을 받지 않는다 — 인증된 번호는 계정 하나에만 속하므로(`ACC-PHONE-003`) 번호만으로 회원이 유일하게 정해지고, 이메일까지 잊은 회원도 들어올 수 있어야 한다.
  - **코드가 그 인증 건의 소유 증표다**(`ACC-PHONE-002`). 불일치는 403이고 확인 상한을 1 소모하며 비밀번호는 바뀌지 않는다. 상한을 이미 넘긴 건은 429이고 코드 대조 자체를 하지 않는다. 상한 소모는 403과 함께 되돌려지지 않는다 — 되돌리면 추측이 공짜가 되어 상한이 성립하지 않는다.
  - 목적이 `PASSWORD_RESET`이 아닌 건은 404이며 존재하지 않는 건과 구별되지 않는다. 아직 확인되지 않은 건, 이미 소진된 건, 확인 후 유효 시간이 지난 건은 어느 쪽도 비밀번호를 바꾸지 않으며, 그 선행조건은 `ACC-AUTH-001`의 가입과 같다 — 규칙을 두 벌 두지 않는다.
  - 그 번호로 가입한 계정이 없으면 404다. **계정 열거가 아니다** — 이 응답은 그 번호의 소유를 이미 증명한 사람에게만 도달하고, 자기 번호가 가입에 쓰였는지는 본인이 알 자격이 있는 사실이다.
  - **세션 일괄 폐기는 이 요구사항의 일부이지 부가 기능이 아니다.** 비밀번호를 빼앗긴 회원이 계정을 되찾는 경로인데 공격자가 쥔 리프레시 토큰이 살아 있으면 되찾은 것이 아니다. 이미 발급된 액세스 토큰은 `ACC-AUTH-005`에 따라 자기 만료까지 유효하며 이 규칙도 그것을 바꾸지 않는다. 회원이 세션 목록을 보고 고르는 것이 아니라 서버가 전부 지우는 것이므로 §1.1의 세션 목록 조회 부재와 충돌하지 않는다.
  - **같은 트랜잭션에서 그 회원의 웹 푸시 구독(`push_subscription`)도 전부 지운다.** 구독은 세션 없이도 그 기기로 채팅·주문 알림을 보내므로, 세션만 폐기하면 계정을 빼앗았던 브라우저에 알림이 계속 뜬다. 회원 자신의 기기는 다음 로그인 뒤 화면이 다시 등록한다(`ACC-PUSH-005`). 다른 회원의 구독은 건드리지 않는다. 재설정 전에 발급된 액세스 토큰으로는 구독을 다시 등록할 수 없다(401) — 토큰은 24시간이면 끝나지만 구독은 그 뒤에도 알림을 보낸다.
  - **같은 트랜잭션에서 그 회원이 시작해 두고 끝내지 않은 번호 교체(`CHANGE` 인증 건)도 소진한다.** 현재 비밀번호는 교체를 시작할 때만 확인하므로(`ACC-PHONE-006`), 남겨 두면 옛 비밀번호로 시작한 교체가 재설정 뒤에 성립해 비밀번호를 되찾는 유일한 수단인 번호가 넘어간다.
  - 토큰을 발급하지 않는다. 클라이언트는 새 비밀번호로 로그인을 한 번 더 한다(`ACC-AUTH-003`) — 토큰 발급 경로를 하나로 두는 것은 `ACC-AUTH-001`의 가입과 같은 이유다.
- **ACC-AUTH-009** 로그인 실패는 접속 주소와 계정을 묶어 10분에 10회, 접속 주소마다 10분에 100회까지 허용한다. 넘으면 비밀번호를 대조하지 않고 429로 거절하며, 맞는 비밀번호도 거절한다.
  - **계정만으로 세지 않는다.** 남의 이메일로 일부러 틀려서 주인의 로그인을 막을 수 있기 때문이다. 다른 주소에 있는 주인은 그대로 로그인한다. 대신 주소를 많이 가진 공격자는 주소마다 10회씩 시도할 수 있고, 이 요구사항은 그것까지 막지 않는다.
  - 주소별 100회는 계정을 바꿔 가며 같은 비밀번호를 넣어 보는 시도를 막는다. 학교처럼 여러 사람이 한 주소를 쓰는 곳이 막히지 않도록 계정별 상한보다 크게 둔다.
  - **비밀번호를 대조하기 전에 센다.** 틀린 뒤에 세면 한꺼번에 보낸 요청이 모두 상한 아래로 보고 통과한다.
  - 존재하지 않는 이메일도 똑같이 세고 똑같이 거절한다(`ACC-AUTH-003`). 가입된 계정은 저장된 이메일로 센다. 이메일은 대소문자와 악센트를 구분하지 않고 찾으므로, 요청에 적힌 글자로 세면 표기만 바꿔 계속 시도할 수 있다.
  - 로그인에 성공하면 그 주소·계정의 기록을 지우고, 주소별 기록에서는 그 시도만 뺀다. 비밀번호를 재설정하면(`ACC-AUTH-008`) 그 계정의 기록을 모든 주소에서 지운다.
  - 접속 주소는 우리 프록시가 적어 준 값만 쓰고 클라이언트가 보낸 값은 쓰지 않는다. 기록은 서버 메모리에 두며 서버를 다시 켜면 지워진다.

## 5. 휴대전화 인증 요구사항

원본 §9.4는 자동구매 이벤트의 보조 알림을 "회원의 인증된 휴대전화번호"로 보낸다고 규정한다. 따라서 SMS가 겨냥할 수 있는 번호는 인증을 통과한 번호뿐이며, 이 절은 그 인증의 성립 조건만 정의한다. 발송 절차와 실패 처리는 `AP-NOTIFY-001~003`이 정본이다.

- **ACC-PHONE-001** 회원이 휴대전화번호를 제출하면 서버가 인증코드를 발급해 응답으로 내려주고, **회원이 그 코드를 지정된 대표번호로 문자 발신한 뒤** 서버가 제공자를 조회해 그 발신 사실을 확인한 경우에만 해당 번호와 `verified_at`을 기록한다.
  - 방향이 반대다. 서버가 문자를 보내지 않으므로 발송도 발송 실패도 없고, 소유를 증명하는 것은 코드 대조가 아니라 제공자 조회다. 발급은 순수한 DB 쓰기다(코드를 다시 제출받는 것은 `ACC-PHONE-002`의 인증 건 소유 확인이며 번호 소유와 다른 이야기다).
  - 제공자 조회는 회원이 확인을 요청한 시점에 **DB 트랜잭션 밖에서** 1회 수행한다. 조회 창은 코드 만료보다 넉넉해 만료 직전에 도착한 문자를 놓치지 않는다.
  - **아직 문자가 도착하지 않은 상태는 오류가 아니다.** 확인 요청은 "아직 아님"을 정상 응답으로 돌려주고 `verified_at`을 남기지 않으며, 회원은 다시 요청할 수 있다.
  - 서버가 문자를 보내지 않으므로 폴링을 두지 않는다. 조회는 회원이 확인을 요청할 때만 일어난다.
- **ACC-PHONE-002** 인증코드는 서비스 접두사와 6자리 숫자로 이뤄지고 발급 후 5분에 만료하며, **그 인증 건을 쓰는 모든 요청이 코드를 함께 제출해야 하고**, 같은 번호로 3분에 3건까지만 발급하고 인증 건 하나당 제공자 조회를 10회까지만 수행한다.
  - 만료된 코드나 이미 소진된 코드로는 확인할 수 없고, 회원은 새 코드를 요청해야 한다.
  - **코드는 원문으로 저장한다.** 확인이 제공자 조회 요청의 본문으로 코드를 그대로 넘기는 방식이라 해시로는 조회 요청을 만들 수조차 없다. 원문 저장은 여기서 위험이 아니다 — 코드는 응답으로 내려가고 화면에 표시되며 QR에 담기므로 애초에 비밀이 아니다.
  - **코드가 인증 건의 소유 증표다.** 확인 요청과 가입 요청은 인증 건 식별자와 함께 그 코드를 제출해야 하고, 불일치는 403이며 인증 건의 상태를 아무것도 알려 주지 않는다. 식별자는 순차 정수라 남의 것을 훑을 수 있는 반면 코드는 발급 응답을 받은 사람만 안다 — 이 규칙이 없으면 익명 호출자가 식별자를 훑어 소유 확인이 끝난 남의 인증 건을 골라 그 번호로 가입할 수 있고, 피해자는 그 번호로 영영 가입하지 못한다. 코드가 제공자에 대해 비밀이 아닌 것과 우리 서버에 대해 증표인 것은 서로 다른 이야기다.
  - **추측 시도는 조회 상한과 같은 칸으로 센다.** 확인 요청과 가입 요청 **양쪽 모두** 불일치가 `check_count`를 1 올리고 그 증가는 거절(403)과 함께 남으므로, 100만 가지 중 인증 건당 두 경로를 합쳐 10회만 시도할 수 있다. 상한을 다 쓴 인증 건은 두 경로 모두 코드를 대조하기 전에 429로 거절한다. 세는 곳을 둘로 나누면 둘 다 우회 경로가 생긴다 — 한쪽만 세면 세지 않는 쪽이 같은 여섯 자리를 무제한으로 두드리는 통로가 된다. 통신사 망에서 발신번호를 위조하는 쪽은 이 상한과 무관하며 여전히 방어 대상이 아니다.
  - 두 상한이 지키는 것은 **제공자 호출 예산과 코드 추측**이다. 조회 상한이 없으면 클라이언트 한 대가 월 호출 한도를 태우거나 코드를 끝까지 맞혀 볼 수 있다. 발급 상한은 **타인 번호 점유를 막지 못한다** — 번호만으로 세고 모바일 발급은 제공자 호출이 0회라, 익명 호출자가 대상 번호로 3분마다 3건씩 계속 발급해 그 번호의 인증을 영구히 밀어낼 수 있다. 가입이 인증된 번호를 요구하므로(`ACC-AUTH-001`) 그것은 곧 특정인의 가입 차단이다. 막으려면 호출자 단위(IP·기기) 제한이 필요하고 이번 반복에는 없다. 로그인 전 경로라 회원이 아니라 번호로 세는 것이 그 원인이다.
  - 대표번호를 제공자의 모든 고객사가 공유하고 본문이 완전 일치로 대조되므로, 숫자만 보내면 같은 시간대 다른 서비스의 코드와 겹쳐 오인증이 될 수 있다. 접두사는 그 충돌을 막는다.
  - 이 조항은 인증코드 하나에만 적용된다. **비밀번호는 여전히 `ACC-AUTH-002`의 단방향 해시 규칙을 따른다.**
- **ACC-PHONE-003** 인증 완료된 휴대전화번호는 계정 하나에만 속하며, 회원이 번호를 교체하면 새 번호의 소유 확인이 성립하는 순간 같은 트랜잭션에서 `phone_number`와 `verified_at`을 함께 바꾼다.
  - 다른 계정이 이미 인증한 번호로의 인증 요청은 충돌(409)이고 어떤 상태도 바꾸지 않는다.
  - **교체를 시작했다는 이유만으로 기존 인증을 비우지 않는다.** 새 번호가 성립하기 전까지 회원은 이전 번호로 계속 인증된 상태이고, 성립하면 두 값이 원자적으로 갈린다. 중간에 인증된 번호가 없는 구간을 만들면 그동안 SMS 대상에서 빠지는데(`ACC-PHONE-004`), 교체를 시도하다 그만둔 회원까지 알림을 잃을 이유가 없다. 계좌 교체(`ACC-BANK-004`)와 같은 판단이다.
- **ACC-PHONE-004** SMS는 `verified_at`이 기록된 번호로만 발송하고, 인증된 번호가 없는 회원에게는 웹 알림만 저장하며 SMS 발송 API를 호출하지 않는다.
  - 웹 알림은 SMS 가능 여부와 무관하게 항상 저장한다. 웹 알림함이 알림의 원본이라는 `AP-NOTIFY-002`의 전제를 이 규칙이 지탱한다.
  - 인증된 번호의 부재는 거래를 막지 않는다. 자동구매 체결과 주문 상태 전이는 그대로 진행한다.
- **ACC-PHONE-005** 인증 건은 발급 시점에 `SIGNUP`, `CHANGE`, `PASSWORD_RESET` 중 하나의 목적을 갖고, 그 목적이 회원 귀속 여부와 소유 확인 이후의 소진 주체를 결정한다.
  - `CHANGE`만 로그인한 회원의 것이다. 인증을 요청한 회원을 건에 기록하고, 확인과 소진 모두 **그 회원 본인만** 수행할 수 있다(타인은 403). 소유 확인이 성립하는 순간 같은 트랜잭션에서 건을 소진하고 `user`의 번호와 `verified_at`을 함께 바꾼다(`ACC-PHONE-003`).
  - `SIGNUP`과 `PASSWORD_RESET`은 로그인 전 경로라 회원이 특정되지 않는다. 확인이 성립해도 그 자리에서는 아무 `user`도 바뀌지 않으며, 뒤이은 가입 요청(`ACC-AUTH-001`)이 그 건을 소진하고, `PASSWORD_RESET`은 뒤이은 비밀번호 재설정 요청(`ACC-AUTH-008`)이 소진한다.
  - 소유 확인을 마친 건은 **확인 시각으로부터 10분 안에** 소진해야 한다. 지나면 소진할 수 없고 새로 발급받아야 한다. 만료 판정의 기준이 발급 시각이 아니라 확인 시각인 것은, 확인까지 쓴 시간과 그 다음 화면을 채우는 시간이 서로 다른 일이기 때문이다.
  - 발급 시점에 **이미 다른 계정이 인증을 마친 번호**인지 보는 것은 `SIGNUP`과 `CHANGE`뿐이고, 그 경우는 충돌(409)이며 어떤 상태도 바꾸지 않는다(`ACC-PHONE-003`). `PASSWORD_RESET`은 이 검사를 하지 않는다 — 여기서 409를 내면 그 번호로 가입한 계정이 있는지가 로그인 전 화면에서 드러난다. 가입 화면에서 "이미 가입된 번호"를 알리는 것은 반대로 정상적인 안내다. 숨기면 회원이 중복 가입을 시도하다 막힌다.
  - 같은 번호·같은 목적으로 새로 발급하면 이전 미소진 건은 소진 처리되어 밀려난다. 살아 있는 건은 목적당 항상 최대 1개다.
- **ACC-PHONE-006** `CHANGE` 인증 건은 회원의 현재 비밀번호를 함께 받아야 발급한다.
  - **번호는 비밀번호를 되찾는 유일한 수단이다**(`ACC-AUTH-008`). 로그인 상태만으로 번호를 바꿀 수 있으면, 훔친 액세스 토큰(만료까지 폐기할 수 없다, `ACC-AUTH-005`)이 번호 교체 → 재설정을 거쳐 영구 탈취가 된다. 비밀번호는 그 토큰만으로는 알 수 없는 것이다.
  - 다른 발급 규칙보다 먼저 본다. 번호 선점(409, `ACC-PHONE-003`)보다 앞서야 비밀번호를 모르는 사람에게 그 번호의 가입 여부를 알려 주지 않는다.
  - 대조 전에 로그인과 같은 시도 상한을 센다(`ACC-AUTH-009`). 세지 않으면 이 경로가 토큰을 쥔 사람의 무제한 비밀번호 대입 창구가 된다.
  - 없거나 틀린 비밀번호는 422이며 인증 건을 만들지 않는다. 401이 아닌 것은 의도다 — 토큰은 유효하고, 401은 클라이언트가 세션 만료로 읽는다.
  - `SIGNUP`·`PASSWORD_RESET`은 이 값을 보지 않는다. 둘 다 로그인 전 경로이고 대조할 회원이 없다.

## 5-2. 계좌 연결(1원 인증) 요구사항

원본 §10의 `linked_account`(`user_id`, `bank_code`, `account_no`, `holder_name`, `verified_at`)와 §14.2의 1원 송금 인증 흐름이 근거다. GETIT의 정산은 **플랫폼 정산 계좌에서 판매자의 1원 인증 완료 계좌로 보내는 이체**이므로, 계좌를 인증한 판매자가 없으면 돈이 나갈 곳이 없다(환불은 카드 결제 취소로 처리하므로 이 계좌 인증과 무관하다 — `AP-PAY-011`, 2026-09-01 개정). 이 절은 그 계좌가 어떻게 인증되고 교체되는지, 그리고 계좌가 없는 상태가 거래를 막는지 아닌지를 정의한다.

외부 금융망 호출 앞뒤의 `financial_operation` 시작 마커와 조회 전용 복구 규칙은 `AP-REG-008`이 정본이며 여기서 다시 쓰지 않는다. 이 절은 사용자에게 보이는 계약만 정한다.

- **ACC-BANK-001** 판매자는 정산 수령을 위해 계좌를 연결하며, 사용자당 인증 완료 계좌는 하나다. 구매자는 계좌 연결이 필요 없다 — 환불이 카드 결제 취소(`AP-PAY-011`)로 바뀌면서 구매자의 계좌 수령처 자체가 없어졌다(2026-09-01 개정. 원래는 판매자 정산과 구매자 환불이 같은 계좌를 공유했으나, 그 근거였던 "환불=계좌이체" 설계가 폐기됐다).
  - 여러 계좌를 등록해 두고 고르는 기능은 만들지 않는다. 고를 일이 없는 선택지이고, 어느 계좌로 보냈는지를 정산 건마다 추적할 이유도 없다.
  - 한 계정이 구매자·판매자를 겸하더라도(하나의 계정) 계좌 연결은 판매 행위를 하려는 시점에만 의미가 있다. 구매만 하는 회원은 계좌를 아예 연결하지 않아도 된다.
- **ACC-BANK-002** 계좌 연결은 서버가 입력받은 계좌로 1원을 송금하고, 그 입금 적요에 담긴 4자리 인증코드를 사용자가 되돌려 제출해 검증에 성공한 경우에만 `linked_account`의 `verified_at`을 기록한다.
  - 검증 전의 계좌는 인증 완료 계좌가 아니며 정산의 수령처가 되지 않는다. 환불은 카드 결제 취소이므로 이 계좌를 쓰지 않는다(`AP-PAY-011`).
  - 예금주명(`holder_name`)과 은행 코드(`bank_code`)는 금융망 응답값을 저장하며 사용자가 고쳐 쓸 수 없다. 출처는 예금주 조회(`inquireDemandDepositAccountHolderName`)의 `userName`·`bankCode`다 — 1원 송금·검증 응답에는 예금주명이 없다(2026-09-02 확인).
  - **계좌 연결 호출은 판매자 귀속 제공자 사용자 키를 요구한다.** 1원 송금·검증·예금주 조회는 대상 계좌 소유자의 키를 요청 Header에 실어야 하므로, 최초 계좌 연결 시점에 그 키를 발급받아 `user.ssafy_user_key`에 보관한다. 이미 발급된 계정이면 조회로 같은 값을 회수한다. **가입은 이 키를 요구하지 않는다** — 구매만 하는 회원은 계좌가 필요 없고(`ACC-BANK-001`), 가입 경로에 외부 제공자 의존성을 넣으면 `ACC-AUTH-001`이 가입을 가볍게 유지한 취지가 깨진다. 계약은 `docs/integrations/ssafy-card-payment-contract.md`가 정본이다.
- **ACC-BANK-003** 인증코드는 발급 후 10분에 만료하고 검증 실패 5회 이후에는 폐기되며, 폐기·만료는 이전에 인증된 계좌에 아무 영향을 주지 않는다.
  - 폐기된 코드로는 정답이어도 검증되지 않고 사용자는 1원 송금부터 다시 시작한다. 같은 계좌로 다시 시작할 수 있고, 실패 횟수는 새로 받은 코드부터 다시 센다 — 폐기는 계좌가 아니라 그 코드에 걸린다.
  - 시도 제한은 4자리 코드에 대한 무차별 대입과 반복 송금 남용을 막는 신뢰 경계이므로 생략하지 않는다. 상수의 근거는 §10의 가정 A10이다.
- **ACC-BANK-004** 새 계좌 연결은 그 계좌가 검증을 통과하는 시점에만 기존 인증 계좌를 대체하며, 검증에 실패하거나 중단되면 기존 인증 계좌가 그대로 유효하다.
  - 교체를 시작했다는 이유만으로 기존 인증을 비우지 않는다. 비우면 교체 도중에는 판매자가 인증 계좌를 하나도 갖지 못하는 순간이 생기고, 그 순간 진행 중인 정산이 이체할 곳을 잃는다. 교체가 끝나면 아직 보내지 않은 정산은 새 계좌로 나간다(`AP-ORDER-004`). 휴대전화 교체(`ACC-PHONE-003`)와 갈리는 지점이며, 인증된 번호가 없는 것은 SMS 한 통을 못 보내는 일이지만 인증된 계좌가 없는 것은 이체가 멈추는 일이기 때문이다.
- **ACC-BANK-005** 매물 등록은 판매자가 이미 인증 완료 계좌를 갖고 있어야 가능하며, 구매(수동구매·가격제안 결제·자동구매)는 구매자·판매자 어느 쪽에도 계좌 연결을 요구하지 않는다(2026-09-01 개정).
  - 판매자가 인증 계좌 없이 매물 등록을 시도하면 거부된다(`LIST-REG-007`이 매물 등록 측 시행 지점). 등록이 성공했다는 것은 곧 그 시점에 인증 계좌가 있었다는 뜻이고, `ACC-BANK-004`의 원자적 교체 규칙 덕분에 그 이후로도 인증 계좌가 0개가 되는 순간이 없다. 그래서 구매확정 시점의 `settlement` 생성은 계좌가 없어 보류되는 경우가 생기지 않는다 — `AP-ORDER-004`가 그 이체를 항상 즉시 실행한다.
  - 환불(`AP-PAY-011`)은 애초에 계좌와 무관하다 — 카드 취소는 구매자의 계좌 연결 여부와 상관없이 즉시 실행된다. 구매자는 계좌를 연결할 필요도, 연결할 화면도 없다.
  - 등록 시점에 이 검사를 두는 이유는, 검사를 미루면 판매자가 물건을 팔고도 정산받을 계좌가 없어 돈이 플랫폼 정산계좌에 무기한 묶이는 상황이 생기기 때문이다. 계좌가 없으면 아예 팔 수 없게 막는 편이, 팔아놓고 돈을 못 받는 것보다 낫다.

## 5-3. 알림함 요구사항

- **ACC-NOTIF-001** 회원은 자기 알림을 최신순으로 조회하고 개별 또는 전체 읽음 처리하며 알림함에서 숨길 수 있다. `read_at`은 그 회원이 알림을 읽은 시각을 뜻할 뿐 알림의 저장·발송 여부와 무관하다.
  - 알림의 저장 시점과 발송 경로(웹 푸시·SMS)는 `AP-NOTIFY-001~003`이 정본이다. 이 문서는 저장된 알림을 사용자가 읽는 표면만 정의한다.
  - 목록은 공유 계약의 커서 기반 페이지네이션을 따르며 본인 알림만 조회된다. 타인의 알림 조회는 403이다.
  - 읽음 처리는 `read_at`이 `NULL`인 알림에만 값을 쓰고, 이미 읽은 알림에 다시 요청해도 처음 읽은 시각을 덮어쓰지 않는다. 안 읽은 수는 `read_at IS NULL` 개수다.
  - 삭제는 원본 행을 지우지 않고 `dismissed_at`을 기록해 본인 알림함에서 숨긴다. 숨김과 전체 읽음은 자연 멱등이며 읽음 취소는 만들지 않는다.
- **ACC-NOTIF-002** 회원은 이미 읽은 알림을 한 번의 요청으로 모두 본인 알림함에서 숨길 수 있다(2026-09-26 신설). 안 읽은 알림과 타인의 알림은 대상이 아니다.
  - 숨김의 뜻은 `ACC-NOTIF-001`의 건별 삭제와 같다 — 행을 지우지 않고 `read_at IS NOT NULL AND dismissed_at IS NULL`인 본인 알림에 `dismissed_at`을 기록한다. 이미 숨긴 알림의 처음 숨긴 시각은 덮어쓰지 않는다.
  - 대상은 분류(거래·채팅)와 무관하게 그 회원의 읽은 알림 전부다. 요청이 숨긴 개수를 돌려주며, 대상이 없어도 실패가 아니라 0이다(자연 멱등).
  - 안 읽은 알림은 건드리지 않으므로 안 읽은 수(`read_at IS NULL AND dismissed_at IS NULL`)는 이 요청으로 바뀌지 않는다.

## 5-4. 웹 푸시 구독 요구사항

- **ACC-PUSH-001** 회원의 기기마다 푸시 구독을 하나 저장하며, 같은 `endpoint`로 다시 등록하면 행을 새로 만들지 않고 소유 회원만 갱신한다. 브라우저 푸시 서비스의 주소가 아닌 `endpoint`는 받지 않는다.
  - 브라우저는 재구독 시 같은 `endpoint`를 준다. 멱등이 아니면 같은 기기의 행이 쌓여 같은 알림이 여러 번 발송된다.
  - 서버가 `endpoint`로 직접 요청을 보낸다. 아무 주소나 받으면 회원이 서버를 시켜 내부망이나 남의 서버를 부를 수 있다. 허용하는 호스트는 `docs/integrations/web-push-contract.md`가 정본이다. 이미 저장된 구독에도 발송 직전에 같은 기준을 적용한다.
- **ACC-PUSH-002** 푸시 서비스가 구독이 없다고 응답하면 그 구독을 삭제하고 더 이상 발송하지 않는다.
  - 회원이 브라우저를 지우거나 권한을 철회하면 구독이 조용히 죽는다. 남겨 두면 매 발송마다 헛호출을 한다.
- **ACC-PUSH-003** 알림 수단은 수단별로 켜고 끄며, SMS는 회원이 켜기 전까지 꺼져 있다.
  - 웹 푸시의 켜짐 여부는 구독의 존재가 말한다. 별도 설정 항목을 두지 않는다 — 두면 설정과 구독이 어긋날 때 어느 쪽이 참인지 정할 수 없다.
  - 알림 종류별로 수단을 다르게 정하지 않는다.
- **ACC-PUSH-004** 푸시 구독이 없고 SMS도 꺼져 있는 회원은 웹 알림함으로만 알림을 확인한다.
  - 웹 푸시는 브라우저 권한을, iOS는 홈 화면 설치를 추가로 요구한다. 회원이 아무 동작도 하지 않은 상태가 정상이며 그 회원에게는 어떤 수단도 발송되지 않는다.
  - SMS는 `ACC-PUSH-003`에 따라 독립적으로 켤 수 있다 — 이 요구사항은 두 수단이 모두 꺼져 있는 회원에게만 적용되며, SMS만 켠 회원은 SMS로 발송받는다.
- **ACC-PUSH-005** 브라우저 설치 하나는 회원마다 구독을 하나만 가진다. 같은 설치가 다른 `endpoint`로 등록하면 그 설치의 이전 행을 새 `endpoint`로 교체하고, 다른 설치의 구독은 그대로 둔다.
  - 브라우저는 구독을 갱신하면서 `endpoint`를 바꿀 수 있다. `ACC-PUSH-001`의 `endpoint` 멱등만으로는 옛 행이 남아 같은 기기에 같은 알림이 두 번 간다. 설치 식별자(`installationId`)는 프론트가 설치마다 한 번 만들어 유지한다.

## 6. 프로필·신뢰도 요구사항

원본 §10의 `user`는 `nickname`, `review_score`, `seller_status`, `sell_suspended_until` 네 항목만 갖는다. 이 절은 그 네 항목의 기본값·소유·노출 범위와 `review_score`의 산출 경계를 고정한다.

- **ACC-PROF-001** `user`는 `nickname`, `review_score`, `seller_status`, `sell_suspended_until`을 가지며 생성 시 `seller_status = ACTIVE`, `sell_suspended_until = NULL`, `review_score = NULL`이다.
  - `seller_status`의 값 집합은 `ACTIVE`, `TEMPORARILY_SUSPENDED`, `PERMANENTLY_SUSPENDED`뿐이다.
  - 별도의 구매자 계정과 판매자 계정을 두지 않는다. 같은 회원이 매물을 등록하면 판매자, 주문을 만들면 구매자다.
- **ACC-PROF-002** 닉네임은 계정 간 유일하며 본인만 변경할 수 있고, 변경 요청은 정수 `version`을 함께 보내 불일치 시 409로 거부한다.
  - 이미 사용 중인 닉네임으로의 변경은 409, 길이 제약 위반은 422다.
  - 닉네임 변경 이력은 저장하지 않는다.
- **ACC-PROF-003** `review_score`는 해당 회원이 받은 리뷰 점수의 평균에서만 파생되며, 이 값을 직접 쓰는 사용자 엔드포인트도 관리자 기능도 존재하지 않는다.
  - 원본 §7.7이 명시한 규칙이다. 허위 연석 위반은 `seller_violation`과 `seller_status`로 기록할 뿐 `review_score`를 차감하지 않는다.
  - 판정·제재·주문 취소를 이유로 `review_score`를 조정하는 경로를 만들면 리뷰 평균이라는 정의가 깨지므로 만들지 않는다.
- **ACC-PROF-004** 타인에게 보이는 공개 프로필은 `nickname`, `review_score`, `seller_status`, 누적 판매자 취소 건수, 프로필 사진만 담고, `sell_suspended_until`·이메일·휴대전화번호는 본인과 `ADMIN`에게만 보인다.
  - **프로필 읽기는 두 엔드포인트로 갈린다.** 본인 조회(본인 전용, 인증 필요)는 위 다섯 항목에 더해 `sell_suspended_until`·이메일·휴대전화번호까지 담고, 공개 조회(인증 불필요)는 위 다섯 항목만 담는다. `ADMIN`은 본인 조회와 같은 항목 집합을 임의 회원에 대해 받는다.
  - 공개 조회는 `ACC-AUTH-004`가 말하는 보호 대상 엔드포인트가 아니다. 토큰 없이 호출해도 401이 아니고, 다른 회원의 프로필을 조회해도 403이 아니라 200이다. `ACC-AUTH-004`의 "본인 소유 리소스만" 제한은 본인 조회 엔드포인트와 결제수단·계좌·주문 같은 소유자 있는 리소스에만 걸린다.
  - 항목 가시성의 정본은 이 규칙 하나다. 엔드포인트를 둘로 나눈 것은 같은 응답에서 요청자 신원에 따라 필드를 빼는 것보다 응답 스키마가 고정되어 짧기 때문이며, 어느 항목이 어느 쪽에 속하는지는 위 목록이 전부다.
  - 계좌 정보, 결제수단, 주문 내역, 위반 기록은 어느 프로필 응답에도 넣지 않는다.
  - 비로그인 방문자도 공개 프로필을 조회할 수 있다. 매물 목록에서 판매자 평점을 보고 판단하는 것이 구매 흐름의 전제이기 때문이다.
- **ACC-PROF-005** 누적 판매자 취소 건수는 그 판매자의 `CANCELLED` 주문을 집계해 산출하며, `AP-ORDER-005`가 말하는 판매자 신뢰도 불이익은 이 노출 하나로만 나타난다.
  - 별도 컬럼을 두지 않고 주문 집계로 계산한다. 취소 이력이 이미 `order`에 남아 있으므로 중복 저장할 이유가 없다.
  - 이 규칙이 `AP-ORDER-005`의 "신뢰도 불이익"과 ACC-PROF-003의 "직접 차감 금지"를 모순 없이 성립시킨다.
- **ACC-PROF-006** 회원은 프로필 사진 한 장을 등록·교체·삭제할 수 있다. 본인만 변경하며, 서버는 업로드를 정사각 256×256 JPEG 한 장으로 변환해 보관하고 원본은 버린다. 저장된 사진은 회원 번호로 주소를 만들지 않고 계정마다 임의 키를 통해서만 조회된다. 사진이 없으면 사진 필드는 `null`이며 대체 이미지를 서버가 만들지 않는다.
  - 타인의 사진을 바꾸는 경로는 존재하지 않는다. 변경 엔드포인트가 `me` 하나뿐이므로 타인을 지목하는 호출은 404다(`ACC-PROF-002`와 같은 방식).
  - 사진은 공개 프로필과 채팅 상대방 표시에만 보인다. 검색 결과·매물 카드·리뷰 목록에는 싣지 않는다.

## 7. 리뷰 요구사항

원본 §10은 `review order_id, score → user.review_score` 한 줄만 규정한다. 작성 가능 시점과 수정·삭제 가능 여부는 원본에 없으므로 §10의 가정 A4에 따라 6주 데모에 맞는 최소 형태로 확정한다.

- **ACC-REV-001** 리뷰는 주문 하나당 정확히 1건이며, 그 주문의 구매자가 그 주문의 판매자에 대해 작성한다.
  - `review.order_id`는 유일하다. 같은 주문에 두 번째 리뷰를 쓰려는 요청은 409다.
  - 구매자가 아닌 사용자의 작성 요청은 403이다. 판매자가 구매자를 평가하는 역방향 리뷰는 만들지 않는다.
- **ACC-REV-002** 리뷰는 주문이 `CONFIRMED`가 된 이후에만 작성할 수 있고 `CANCELLED`·`REFUNDED`·`REFUND_PENDING`·`DISPUTED`·`PAID`·`TICKET_SENT` 주문에는 작성할 수 없다.
  - 열거는 `CONFIRMED`를 뺀 `order` 상태 전부다. `REFUND_PENDING`은 환불 이체 결과를 기다리는 중간 상태이고 그 끝은 `CANCELLED` 또는 `REFUNDED`이므로(`ESCROW-FLOW-002`) 어느 쪽으로 끝나도 리뷰 대상이 아니다.
  - 구매확정과 자동확정 모두 `CONFIRMED`이므로 두 경로 모두 리뷰 대상이다.
  - 거래가 끝나지 않았거나 환불로 끝난 주문에 평점을 남기면 `review_score`가 거래 결과와 무관해진다. `CONFIRMED` 하나로 제한해 그 경우를 없앤다.
  - 조건을 만족하지 않는 주문에 대한 작성 요청은 409이고 `review`를 만들지 않는다.
  - 환불 요청이 거절된 구매자도 그 주문이 `SELLER_WON`(환불 거절)으로 `CONFIRMED`가 되었다면 리뷰를 쓸 수 있다. 심사 결과는 리뷰 작성 권한을 제한하지 않는다. 심사는 그 거래의 환불 여부를 정하는 것이고 리뷰는 구매자가 겪은 거래 경험을 남기는 것이므로, 둘을 연동하면 환불이 거절된 분쟁마다 판매자 평점이 자동으로 보호된다.
- **ACC-REV-003** 리뷰 점수는 1 이상 5 이하의 정수이고 자유 서술 코멘트는 선택이다.
  - 범위를 벗어난 점수와 정수가 아닌 점수는 422다.
  - 이미지 첨부, 항목별 세부 평점, 판매자 답글은 만들지 않는다.
- **ACC-REV-004** 제출된 리뷰는 수정·삭제할 수 없다.
  - 수정·삭제를 허용하면 `review_score` 재계산 경로가 늘고 평점 조작 여지가 생긴다. 6주 데모에서는 한 번 쓰고 끝내는 편이 짧고 안전하다.
  - 수정·삭제 엔드포인트를 만들지 않으므로 해당 요청은 404다.
- **ACC-REV-005** 리뷰 저장과 같은 트랜잭션에서 해당 판매자의 `review_score`를 그 판매자가 받은 전체 리뷰 점수의 평균으로 다시 계산한다.
  - 증분 갱신이 아니라 전체 평균 재계산이다. 리뷰 수가 데모 규모이므로 집계 한 번이면 충분하고, 값이 실제 평균에서 어긋날 수 없다.
  - 트랜잭션이 롤백되면 리뷰와 `review_score`가 함께 롤백된다.
- **ACC-REV-006** 리뷰가 하나도 없는 판매자의 `review_score`는 `NULL`이며, `min_seller_review_score`를 지정한 에이전트에 대해서는 불일치다.
  - 판매자 쪽 빈 값은 불일치라는 원본 §7.4의 NULL 해석 규칙을 그대로 적용한 결과다. 확인할 수 없는 평점을 통과시키지 않는다.
  - `min_seller_review_score`를 지정하지 않은 에이전트는 제한 없음이므로 `review_score`가 `NULL`인 판매자와도 매칭된다. 비교 규칙 자체는 `AP-MATCH-005`·`AP-MATCH-006`이 정본이다.

## 7-2. Encore Vibe 점수 요구사항

`review_score`(리뷰 평균)와는 별개로, 프로필 화면에 등급 아이콘과 함께 보여줄 0~100 표시 점수를 둔다. 원본 문서에는 근거가 없는 순수 파생 기능이며, §10의 가정 A13에 근거를 남긴다.

- **ACC-VIBE-001** `user.encore_vibe_score`는 50에서 시작해 0~100으로 클램프되는 점수이며, 리뷰 저장과 같은 트랜잭션에서 그 리뷰의 점수에 따라 고정 가감치만큼만 증분한다.
  - 가감치는 점수별로 고정이다: 1점 −5, 2점 −3, 3점 0(변화 없음), 4점 +3, 5점 +5.
  - `review_score`의 재계산(`ACC-REV-005`, 전체 평균 재계산)과 달리 **증분 갱신**이다 — 새 리뷰의 가감치만 현재 값에 더하거나 뺀다.
  - 증분 결과가 0 미만이면 0으로, 100을 초과하면 100으로 자른다.
  - 이 점수는 `review_score`를 대체하지도, `review_score`의 계산에 관여하지도 않는다. `review_score`는 여전히 리뷰 점수의 순수 평균이며 원본 §7.7의 "리뷰 평균을 직접 차감하지 않는다"는 제약은 `review_score`에만 적용되고 이 컬럼과는 무관하다 — 서로 다른 두 컬럼이다.
  - 리뷰가 하나도 없는 판매자도 baseline 50으로 시작하므로 `review_score`처럼 `NULL`을 별도로 표현할 필요가 없다.
  - 판매 제재(`seller_violation`, 주문 취소)로 인한 감점은 이 점수에 반영하지 않는다. 이 점수는 오직 리뷰 점수만의 함수다. 위반·취소 페널티까지 반영하려면 별도 ID로 확장한다(범위 밖).
  - 공개 프로필과 본인 프로필 양쪽에 노출한다(§6의 두 표현 모두에 더해진다).

- **ACC-VIBE-002** 화면은 `encore_vibe_score`를 네 구간의 객석 반응 등급과 함께 표시한다 — 0~39 `조용한 객석`, 40~59 `박수`, 60~79 `환호`, 80~100 `앵콜`.
  - 등급은 점수에서만 파생되는 표시값이다. 서버는 등급을 저장하거나 응답에 싣지 않으며, 화면은 서버가 준 점수를 다시 계산하지 않고 구간만 나눈다.
  - 경계값은 아래 구간에 포함한다(39는 `조용한 객석`, 40은 `박수`).

## 8. 판매자 제재 상태 요구사항

제재의 발생 조건, 누적 횟수별 기간, 판정 절차는 `AP-ORDER-006`과 에스크로 주문 요구사항 문서가 정본이다. 이 절은 **이미 제재 상태인 회원이 무엇을 할 수 있고 없는가**와 **그 상태를 누구에게 어떻게 보이는가**만 정의한다.

- **ACC-SANCT-001** `sell_suspended_until`은 `seller_status = TEMPORARILY_SUSPENDED`일 때만 값을 가지며 `ACTIVE`와 `PERMANENTLY_SUSPENDED`에서는 `NULL`이다.
  - 영구 정지에는 종료 시각이 없다. `sell_suspended_until`이 `NULL`이라는 사실만으로 제재 여부를 판단하면 안 되고 항상 `seller_status`를 함께 본다.
`AP-ORDER-006`이 정본이며, ACC는 제재 상태의 **API 표면**(권한 거부 응답에 `seller_status`·`sell_suspended_until` 동봉)과 **화면 노출**만 정의한다. 무엇이 금지되고 무엇이 허용되는지의 목록은 그 규칙에 있으므로 여기서 다시 나열하지 않는다.

- **ACC-SANCT-002** 구매자 측 엔드포인트는 `seller_status`를 검사하지 않는다.
  - 제재 범위가 판매자 행위에 한정된다는 규칙(`AP-ORDER-006`)이 API 표면에서 성립하는 방식이 이것 하나다. 구매·채팅·분쟁 대응 경로에 제재 검사를 넣지 않으면 그 규칙을 엔드포인트마다 다시 옮겨 적을 필요가 없고, 옮겨 적은 목록이 원본과 어긋날 여지도 없다.
  - 검사 대상은 판매자 행위 엔드포인트뿐이며, 어떤 엔드포인트가 거기 해당하는지는 `AP-ORDER-006`이 정한다.
- **ACC-SANCT-003** 제재로 인한 권한 거부 응답에는 `seller_status`와, 임시 정지인 경우 `sell_suspended_until`을 함께 담는다.
  - 사용자가 거부 사유와 언제부터 다시 판매할 수 있는지를 응답 하나로 알 수 있어야 한다. 상태 코드만 돌려주면 화면이 프로필을 한 번 더 조회해야 한다.
  - 거부 자체는 어떤 상태도 바꾸지 않는다. 거부 조건과 상태 코드는 `AP-ORDER-006`이 정본이다.
- **ACC-SANCT-004** 판매자 본인 화면은 현재 제재 상태, 임시 정지일 경우 해제 시각, 그리고 직접 재활성화해야 하는 `SUSPENDED_BY_POLICY` 매물 수를 표시한다.
  - 표시는 상태 조회일 뿐이며 어떤 상태도 바꾸지 않는다.
  - 기간이 끝나도 매물이 자동으로 다시 팔리지 않는다는 사실을 화면에서 알 수 있어야 한다. 그렇지 않으면 판매자는 정지가 풀린 뒤 매물이 보이지 않는 이유를 알 수 없다.
- **ACC-SANCT-005** 각 위반 기록은 근거가 된 분쟁과 판정한 관리자를 참조하며 해당 판매자 본인과 `ADMIN`만 조회할 수 있다.
  - `seller_violation`은 `dispute_id`와 위반 순번을 가지고, 판정자는 그 분쟁의 `resolved_by`로 추적한다. 위반 하나가 어느 분쟁의 `BUYER_WON` 판정에서 나왔는지 언제든 되짚을 수 있어야 한다.
  - 위반 기록은 공개 프로필에 노출하지 않는다. 공개 노출은 ACC-PROF-004의 `seller_status`까지다.
- **ACC-SANCT-006** 판매 정지 만료 스케줄러는 `sell_suspended_until`이 지난 `TEMPORARILY_SUSPENDED` 회원을 찾아 같은 트랜잭션에서 `seller_status = ACTIVE`, `sell_suspended_until = NULL`로 기록한다.
  - `PERMANENTLY_SUSPENDED`는 종료 시각이 없으므로(`ACC-SANCT-001`) 이 스캔의 대상이 아니며 어떤 경과로도 `ACTIVE`가 되지 않는다.
  - **매물은 자동으로 재활성화하지 않는다.** 이 스케줄러는 `listing`을 한 행도 쓰지 않으며, `SUSPENDED_BY_POLICY → AVAILABLE`을 기록하는 유일한 주체는 여전히 `LIST-STATE-006`의 판매자 직접 재활성화 요청이다. 그 쓰기도 `LIST-STATE-007`의 판매자 상태 확인을 지나므로, 상태가 `ACTIVE`로 돌아온 뒤에야 재활성화가 성립한다. 판매자 화면이 이 사실을 보여주는 것은 `ACC-SANCT-004`다.
  - 이 전이의 설계 출처는 ERD 문서 §5.9의 `seller_status` 상태 정의이며, 제재가 애초에 걸리는 조건과 기간 산정은 `AP-ORDER-006`이 정본이다. 두 문서 어디에도 만료 전이를 **수행하는 주체**가 요구사항으로 적혀 있지 않아 이 문서가 그 소유권을 가져온다.
  - 스캔 주기는 1분이며(§10의 가정 A12) 다른 스케줄러와 같은 주기를 써서 종류를 늘리지 않는다. 만료 시각을 조금 넘겨 `ACTIVE`가 되는 것은 무해하다 — 그 사이 판매자 행위는 `AP-ORDER-006`에 따라 계속 거부될 뿐이다.
  - 스케줄러가 한동안 돌지 못했다면 다음 실행이 밀린 회원을 모두 한 번에 처리한다. 밀린 주기를 되돌려 실행하는 보정 로직을 두지 않는다.

## 9. 인수 조건

매니페스트의 모든 ID에 `AC-<ID>` 한 행이 대응한다.

| ID | Given | When | Then |
|---|---|---|---|
| AC-ACC-AUTH-001 | 가입된 계정이 없는 상태와, 소유 확인을 마친 SIGNUP 목적 인증 건 1개 | 유일한 이메일·비밀번호·닉네임과 그 인증 건으로 회원가입하고, 이어서 같은 인증 건으로 한 번 더 회원가입을 시도 | 첫 요청은 user 1건 생성, seller_status ACTIVE, sell_suspended_until NULL, review_score NULL, 그리고 그 인증 건의 번호와 확인 시각이 user에 기록되고 인증 건은 소진됨. 두 번째 요청은 409이고 user 미생성. 같은 이메일이나 같은 닉네임 재요청은 409이고 user 미생성, 형식 위반은 422이고 user 미생성. 인증 건을 빼고 요청하면 422이고 user 미생성, 아직 확인되지 않은 건으로 요청하면 409이고 user 미생성, 그 건의 코드가 아닌 값으로 요청하면 403이고 user 미생성이며 인증 건은 소진되지 않음 |
| AC-ACC-AUTH-002 | 회원가입을 마친 계정 | 회원가입 응답·본인 프로필 조회·서버 로그를 확인 | 어디에도 비밀번호 원문과 해시가 없고, DB에는 솔트를 포함한 단방향 해시만 저장되며 복호화 가능한 형태의 저장이 0건 |
| AC-ACC-AUTH-003 | 가입된 계정 하나와 가입되지 않은 이메일 하나 | 틀린 비밀번호로 로그인하고 가입되지 않은 이메일로도 로그인 | 두 요청 모두 동일한 401 본문, 계정 존재 여부를 구분할 수 있는 응답 차이 0건. 올바른 비밀번호는 200과 액세스 토큰 1개 |
| AC-ACC-AUTH-004 | 서로 다른 회원 A·B와 ADMIN 계정, 그리고 B가 가진 결제수단 1건과 주문 1건 | A의 토큰으로 A의 결제수단 목록과 B의 결제수단 목록·B의 주문 상세를 각각 조회하고, 같은 세 요청을 토큰 없이도 전송하고, 마지막으로 토큰 없이 B의 공개 프로필을 조회 | A 자신의 결제수단 목록 200, B의 결제수단 목록과 B의 주문 상세는 403, 토큰 없는 세 요청은 모두 401. 토큰 없는 B의 공개 프로필 조회는 200이며 `ACC-PROF-004`의 공개 다섯 항목만 담김(보호 대상 엔드포인트가 아니므로 401·403 아님). ADMIN은 분쟁·대사 리소스 접근 200이고 권한 승격 엔드포인트는 404. ADMIN 권한을 거둔 뒤에는 그 전에 받은 토큰으로도 같은 요청이 403 |
| AC-ACC-AUTH-005 | 발급 후 24시간이 지난 액세스 토큰 | 그 토큰으로 보호 엔드포인트 호출 | 401. 재로그인 또는 리프레시로 받은 새 토큰은 200 |
| AC-ACC-AUTH-006 | 로그인으로 발급된 리프레시 토큰 1개 | 그 토큰으로 갱신을 요청하고, 이어서 같은(이미 회전된) 토큰으로 다시 갱신을 요청 | 첫 요청은 200과 새 액세스 토큰·새 리프레시 토큰, 원래 토큰의 세션은 폐기됨. 두 번째 요청(재사용)은 409이고 새 토큰 미발급. 존재하지 않는 임의 문자열로 요청하면 404 |
| AC-ACC-AUTH-007 | 로그인으로 발급된 리프레시 토큰 1개와 그 로그인이 발급한 액세스 토큰 1개 | 리프레시 토큰으로 로그아웃을 요청한 뒤, 그 액세스 토큰으로 보호 엔드포인트를 호출하고, 같은 리프레시 토큰으로 다시 로그아웃을 요청 | 로그아웃 200, 세션 `revoked_at` 기록. 액세스 토큰 호출은 자신의 24시간 만료 전까지 계속 200(로그아웃이 즉시 무효화하지 않음). 재로그아웃 요청도 200이고 상태 변경 0건 |
| AC-ACC-AUTH-008 | 인증된 번호로 가입한 회원 A(살아 있는 세션 2건·웹 푸시 구독 2건)와 다른 회원 B(살아 있는 세션 1건·웹 푸시 구독 1건), 그리고 A의 번호로 소유 확인을 마친 PASSWORD_RESET 인증 건 1개 | 그 건의 코드가 아닌 값으로 재설정을 한 번 요청하고, 이어서 맞는 코드와 새 비밀번호로 재설정한 뒤, 같은 인증 건으로 한 번 더 요청 | 첫 요청은 403이고 A의 비밀번호 불변, 세션 3건 모두 불변, 그 인증 건의 확인 상한만 1 소모됨. 두 번째 요청은 200이고 응답 본문 없음, 발급된 토큰 0개, 옛 비밀번호 로그인은 401이고 새 비밀번호 로그인은 200, A의 세션 2건은 모두 `revoked_at` 기록, A의 구독 2건은 삭제, B의 세션 1건과 구독 1건은 불변, 인증 건은 소진됨. 재설정 전에 A의 비밀번호로 시작한 번호 교체의 확인은 409이고 A의 번호 불변, 재설정 전에 받은 액세스 토큰의 푸시 구독 등록은 401. 세 번째 요청은 409. 가입한 계정이 없는 번호의 인증 건으로 같은 요청을 하면 404이고 어떤 user도 바뀌지 않음 |
| AC-ACC-AUTH-009 | 가입된 계정 하나와 가입되지 않은 이메일 하나, 접속 주소 둘 | 첫 주소에서 두 이메일로 각각 틀린 비밀번호를 10회 보낸 뒤 맞는 비밀번호를 보내고, 둘째 주소에서 맞는 비밀번호를 보냄. 이어서 새 주소에서 틀린 비밀번호 30건을 동시에 보냄 | 첫 주소의 11번째는 두 이메일 모두 같은 429이고 세션 0건. 둘째 주소의 가입된 계정은 200. 동시 30건은 401이 10건, 429가 20건 |
| AC-ACC-PHONE-001 | 인증된 번호가 없는 회원 | 휴대전화번호를 제출해 코드를 받고, 문자를 보내기 전에 확인을 한 번 요청한 뒤, 그 코드를 대표번호로 발신하고 다시 확인을 요청 | 첫 확인 요청은 오류가 아닌 정상 응답으로 "아직 아님"을 돌려주고 verified_at NULL 유지. 두 번째 확인 요청에서 verified_at 기록. 서버가 보낸 문자 0건, 제공자 조회는 확인 요청 1회당 1회이고 DB 트랜잭션 밖에서 일어남 |
| AC-ACC-PHONE-002 | 발급된 인증코드 1건과 같은 번호 | 5분 경과 후 확인 요청, 같은 번호로 3분 안에 네 번째 발급 요청, 그리고 별도 인증 건에 확인을 11회 요청 | 만료 건의 확인은 409이고 verified_at NULL 유지이며 새 코드 요청만 가능. 네 번째 발급 요청은 429이고 새 인증 건 미생성. 11번째 확인 요청은 429이고 그 요청에 대한 제공자 조회 0회(앞선 10회까지만 조회). 코드는 접두사 + 6자리 숫자이고 DB에 원문 그대로 저장되며 응답 본문에 그대로 실림. 틀린 코드로 확인하면 403이고 제공자 조회 0회이며 그 시도도 상한을 1 소모함. 틀린 코드로 가입해도 같다 — 403이고 user 미생성이며 check_count가 1 올라간 채 남고, 상한을 다 쓴 인증 건의 가입 요청은 코드가 맞아도 대조 전에 429 |
| AC-ACC-PHONE-003 | 회원 A가 인증을 마친 번호와 회원 B | B가 같은 번호로 인증을 시도하고, 이어서 A가 다른 번호로 교체 | B의 요청은 409이고 A의 verified_at 불변. A의 교체는 새 번호의 소유 확인이 성립하는 순간에만 phone_number와 verified_at을 한 트랜잭션에서 함께 바꾸고, 그 전까지 A는 이전 번호로 인증된 상태를 유지 |
| AC-ACC-PHONE-004 | 인증된 번호가 없는 회원과 인증된 번호가 있는 회원 | 두 회원 각각에게 자동구매 체결 알림이 발생 | 두 회원 모두 notification 1건 저장. 인증된 번호가 없는 회원에 대한 SMS 발송 호출 0회, 있는 회원에 대해 1회. 두 경우 모두 payment·order 상태 동일 |
| AC-ACC-PHONE-005 | 같은 번호에 대한 SIGNUP·CHANGE·PASSWORD_RESET 인증 건과, 회원 A·B | 세 목적으로 각각 발급받아 확인을 마치고, B가 A의 CHANGE 건에 확인을 요청하며, 확인 후 10분이 지난 SIGNUP 건으로 가입을 시도 | CHANGE 건만 user_id가 채워지고 확인 성립 즉시 A의 번호와 verified_at이 바뀌며 건이 소진됨. SIGNUP·PASSWORD_RESET 건은 user_id NULL이고 확인만으로 user UPDATE 0건. B의 요청은 403이고 A의 인증 건 불변. 10분이 지난 SIGNUP 건의 가입은 409이고 user 미생성. 이미 다른 계정이 인증한 번호로의 발급은 SIGNUP·CHANGE만 409이고 PASSWORD_RESET은 201 |
| AC-ACC-PHONE-006 | 현재 비밀번호를 아는 회원 A의 토큰 | `CHANGE` 발급을 비밀번호 없이, 틀린 비밀번호로, 맞는 비밀번호로 각각 요청하고, 다른 주소에서 틀린 비밀번호로 10번 요청한 뒤 맞는 비밀번호로 요청 | 앞의 둘은 422(`currentPassword`의 `CURRENT_PASSWORD_REQUIRED`·`CURRENT_PASSWORD_MISMATCH`)이고 `phone_verification` 0건, 셋째는 201. 다른 주소의 11번째 요청은 비밀번호가 맞아도 429 `RATE_LIMITED`이고 인증 건을 만들지 않음 |
| AC-ACC-BANK-001 | 인증 계좌가 없는 판매자 1명 | 계좌 A를 연결해 인증을 마친 뒤 계좌 B를 연결해 인증을 마침 | 어느 시점에도 그 회원의 인증 완료 `linked_account`는 1건뿐이고, 최종 인증 계좌는 B이며, 정산 수령처로만 쓰임(환불은 이 계좌를 쓰지 않음) |
| AC-ACC-BANK-002 | 계좌번호를 제출한 회원 | 1원 송금으로 받은 4자리 코드를 제출하고, 별도 회원은 코드를 제출하지 않은 채로 둠 | 코드 검증에 성공한 회원만 `verified_at` 기록, 미제출 회원은 `verified_at` NULL이고 인증 완료 계좌 0건, `holder_name`은 금융망 응답값으로 저장되고 사용자 지정값은 반영되지 않음 |
| AC-ACC-BANK-003 | 발급된 4자리 인증코드와, 이미 인증을 마친 계좌 A를 가진 회원 | 10분 경과 후 제출, 그리고 별도 코드로 5회 오답 뒤 정답 제출 | 두 경우 모두 검증 실패이고 새 계좌의 `verified_at` NULL, 5회 실패한 코드는 폐기되어 정답으로도 통과하지 않음, 두 경우 모두 계좌 A의 인증은 그대로 유효 |
| AC-ACC-BANK-004 | 계좌 A를 인증한 회원 | 계좌 B 연결을 시작해 인증에 실패한 뒤, 다시 시도해 성공 | 실패 시점에는 인증 계좌가 여전히 A이고 그 사이 발생한 정산 이체가 A로 실행됨, 성공 시점에만 인증 계좌가 B로 대체되고 아직 보내지 않은 정산은 B로 실행됨 |
| AC-ACC-BANK-005 | 인증 계좌가 없는 판매자, 인증 계좌를 마친 다른 판매자, 계좌를 아예 연결하지 않은 구매자 | 첫 판매자가 매물 등록을 시도하고, 계좌 인증 후 재시도. 둘째 판매자는 바로 매물을 등록해 판매하고 구매확정까지 발생. 구매자는 계좌 연결 없이 수동구매·가격제안 결제·자동구매를 각각 시도, 이후 판매자 취소로 환불이 발생 | 첫 판매자의 첫 등록 시도는 거부되고, 계좌 인증 후 재시도만 성공. 둘째 판매자의 등록·구매확정은 계좌 미연결을 이유로 한 거부 없이 전부 성공하고 `settlement`는 즉시 실행됨(보류 없음). 구매자 쪽 세 결제 경로 모두 계좌 미연결을 이유로 한 거부 0건. `refund`는 구매자 계좌 연결 여부와 무관하게 카드 취소로 즉시 실행됨(보류 없음) |
| AC-ACC-NOTIF-001 | 안 읽은 알림 3건을 가진 회원 A와 다른 회원 B | A가 알림 목록을 조회하고 1건을 읽음 처리한 뒤 같은 알림에 다시 읽음 처리를 요청하며, B가 A의 알림 조회를 시도 | 목록은 최신순 3건이고 안 읽은 수 3, 읽음 처리 후 그 행에만 `read_at` 기록되고 안 읽은 수 2, 재요청은 처음 읽은 시각을 덮어쓰지 않음, B의 조회는 403 |
| AC-ACC-NOTIF-002 | 읽은 알림 2건(거래 1·채팅 1)과 안 읽은 알림 1건을 가진 회원 A, 읽은 알림 1건을 가진 회원 B | A가 읽은 알림 일괄 숨김을 요청한 뒤 한 번 더 요청하고, 토큰 없이도 요청 | 첫 요청은 200이고 숨긴 개수 2, A의 읽은 두 행에만 `dismissed_at`이 기록되며 행은 남음, A의 목록에는 안 읽은 1건만 남고 안 읽은 수 1 그대로, B의 알림은 불변. 두 번째 요청은 200이고 숨긴 개수 0. 토큰 없는 요청은 401 |
| AC-ACC-PUSH-001 | 특정 `endpoint`로 이미 등록된 `push_subscription` 1건 | 같은 `endpoint`로 구독을 다시 등록 | `push_subscription` 행이 여전히 1건이고 `user_id`가 마지막 요청자로 갱신됨. 등록 요청 2회에도 행 생성은 1회뿐. 허용하지 않는 호스트의 `endpoint`는 422이고 행이 생기지 않으며, 이미 저장돼 있어도 그 주소로의 요청은 0건 |
| AC-ACC-PUSH-002 | 유효한 `push_subscription` 1건 | 발송 시도에 대해 푸시 서비스가 404 또는 410을 응답 | 그 `push_subscription` 행이 삭제되고, 이후 같은 구독으로의 발송 시도는 0건 |
| AC-ACC-PUSH-003 | `notification_channel_setting` 행이 없는 회원 | 그 회원에게 알림을 발행 | `notification` 행은 생성되나 SMS 발송 대기 항목은 0건. 회원이 SMS 채널을 켠 뒤 같은 종류의 알림을 다시 발행하면 SMS 발송 대기 항목이 생성됨 |
| AC-ACC-PUSH-004 | `push_subscription`이 없고 `notification_channel_setting`에 SMS 행도 없는 회원 | 그 회원에게 알림을 발행 | `notification` 행 1건만 남고 웹 푸시·SMS 발송 대기 항목은 0건 |
| AC-ACC-PUSH-005 | 회원에게 브라우저 설치 A의 구독 1건과 설치 B의 구독 1건이 등록됨 | 설치 A가 새 endpoint로 다시 등록 | 설치 A의 기존 행이 새 endpoint로 교체되어 A는 1건만 남고, 설치 B의 구독은 그대로 유지됨 |
| AC-ACC-PROF-001 | 방금 생성된 user | 프로필 조회, 이어서 `seller_status`를 직접 쓰는 엔드포인트를 탐색해 호출 | nickname 존재, review_score NULL, seller_status ACTIVE, sell_suspended_until NULL. `seller_status`를 사용자·관리자가 직접 쓰는 엔드포인트는 존재하지 않으므로 그 호출은 404이고(`escrow-order-requirements.md` §1.2 (d)) 값은 불변. 이 컬럼을 쓰는 경로는 `AP-ORDER-006`의 제재 적용과 `ACC-SANCT-006`의 만료 스케줄러뿐 |
| AC-ACC-PROF-002 | 닉네임을 가진 회원 A와 다른 닉네임을 가진 회원 B | A가 자신의 닉네임을 변경하고, B의 닉네임과 같은 값으로도 변경 시도하고, C가 A의 닉네임 변경을 시도 | 첫 요청 200과 version 1 증가, 중복 값 요청 409, 타인 요청 403. 낡은 version을 보낸 요청은 409이고 nickname 불변 |
| AC-ACC-PROF-003 | review_score가 4.0인 판매자 | review_score를 직접 쓰는 엔드포인트를 호출하고, 허위 연석 위반을 확정 | 직접 쓰기 엔드포인트 404, review_score 4.0 불변. 위반 확정 후에도 review_score 4.0 불변이고 seller_violation과 seller_status만 변경 |
| AC-ACC-PROF-004 | TEMPORARILY_SUSPENDED 판매자 | 타인·비로그인·본인·ADMIN이 각각 그 프로필을 조회 | 타인과 비로그인은 nickname·review_score·seller_status·누적 판매자 취소 건수·프로필 사진만 수신. 본인과 ADMIN은 sell_suspended_until·이메일·휴대전화번호도 수신. 계좌·결제수단·위반 기록은 어느 응답에도 없음 |
| AC-ACC-PROF-005 | CANCELLED 주문 2건을 가진 판매자 | 공개 프로필 조회 | 누적 판매자 취소 건수 2. 별도 취소 카운트 컬럼 0개이고 값은 order 집계에서 산출. review_score는 변하지 않음 |
| AC-ACC-PROF-006 | 사진 없는 회원 A와 사진을 등록한 회원 B | A의 토큰으로 A의 사진을 등록·교체·삭제하고, 토큰 없이 B의 공개 프로필과 B의 사진을 조회하고, `PUT /api/users/{id}/profile-image`로 타인 사진 변경을 시도 | A의 등록·교체·삭제는 200·200·204이고 교체 뒤 옛 주소는 404. 토큰 없는 B의 공개 프로필은 200이며 사진 주소를 담고 그 주소 조회는 200 `image/jpeg`. A의 공개 프로필에서 사진 필드는 `null`. 타인 지정 경로는 존재하지 않아 404. 저장 파일은 256×256 JPEG 한 장 |
| AC-ACC-REV-001 | CONFIRMED 주문 1건 | 구매자가 리뷰를 쓰고 다시 쓰며, 판매자와 제3자도 같은 주문에 리뷰를 시도 | 첫 요청만 review 1건 생성. 두 번째 요청 409, 판매자와 제3자 요청 403, review 총 1건 |
| AC-ACC-REV-002 | PAID·TICKET_SENT·DISPUTED·REFUND_PENDING·CANCELLED·REFUNDED·CONFIRMED 주문 각 1건 | 구매자가 각각 리뷰 작성 | CONFIRMED 주문만 review 1건 생성. 나머지 여섯은 409이고 review 미생성, review_score 불변 |
| AC-ACC-REV-003 | CONFIRMED 주문 1건 | score 0·6·3.5·3으로 각각 작성 시도 | 앞의 세 요청 422이고 review 미생성. score 3 요청만 review 생성, 코멘트를 생략해도 정상 생성 |
| AC-ACC-REV-004 | 이미 작성된 review 1건 | 수정과 삭제를 각각 요청 | 두 요청 모두 404, review 내용과 판매자 review_score 불변 |
| AC-ACC-REV-005 | 점수 5·3 리뷰를 받아 review_score가 4.0인 판매자와 그 판매자의 새 CONFIRMED 주문 | 구매자가 점수 1로 리뷰 작성 | 같은 트랜잭션에서 review 1건 생성과 review_score 3.0 기록. 트랜잭션 롤백 시 review 미생성이고 review_score 4.0 유지 |
| AC-ACC-REV-006 | 리뷰가 0건인 판매자의 AVAILABLE 매물과 min_seller_review_score 4.0을 지정한 ACTIVE 에이전트, 그리고 min_seller_review_score 미지정 에이전트 | 두 에이전트에 대해 매칭 실행 | review_score NULL이므로 4.0을 지정한 에이전트는 불일치로 후보 탈락. 미지정 에이전트는 다른 조건 충족 시 정상 체결 |
| AC-ACC-VIBE-001 | encore_vibe_score가 50인 신규 판매자 | 1점 리뷰, 이어서 5점 리뷰, 이어서 4점 리뷰를 순서대로 받음 | 1점 리뷰 후 45, 5점 리뷰 후 50, 4점 리뷰 후 53. 매 단계 review_score는 전체 평균으로 별도 재계산되고 encore_vibe_score와 값이 다르게 움직임(둘은 독립). 어떤 단계에서도 0~100 범위를 벗어나지 않음 |
| AC-ACC-VIBE-002 | encore_vibe_score가 각각 0·39·40·59·60·79·80·100인 판매자 8명 | 각 판매자의 공개 프로필을 연다 | 등급이 순서대로 조용한 객석·조용한 객석·박수·박수·환호·환호·앵콜·앵콜로 점수와 함께 표시됨. 프로필·리뷰 API 응답 필드와 encore_vibe_score 값은 불변 |
| AC-ACC-SANCT-001 | ACTIVE·TEMPORARILY_SUSPENDED·PERMANENTLY_SUSPENDED 판매자 각 1명 | 세 회원의 sell_suspended_until 확인, 이어서 PERMANENTLY_SUSPENDED 회원에게 종료 시각을 쓰는 엔드포인트를 탐색해 호출 | TEMPORARILY_SUSPENDED만 non-null이고 나머지 둘은 NULL. `sell_suspended_until`을 직접 쓰는 엔드포인트가 존재하지 않으므로 그 호출은 404이고(`escrow-order-requirements.md` §1.2 (d)) 세 값 모두 불변. 이 컬럼을 쓰는 경로는 `AP-ORDER-006`의 제재 적용과 `ACC-SANCT-006`의 만료 스케줄러뿐 |
| AC-ACC-SANCT-002 | TEMPORARILY_SUSPENDED 판매자 | 매물 구매, 채팅 전송, 분쟁 증빙 제출을 각각 수행하고 각 요청 처리 경로를 확인 | 세 요청 모두 성공하고, 구매자 측 엔드포인트에서 seller_status를 읽는 검사 0건 |
| AC-ACC-SANCT-003 | TEMPORARILY_SUSPENDED 판매자와 PERMANENTLY_SUSPENDED 판매자 | 각자 AP-ORDER-006이 금지한 판매자 행위를 하나씩 요청 | 두 응답 모두 본문에 seller_status를 포함하고, 임시 정지 건만 sell_suspended_until을 함께 포함하며 영구 정지 건은 그 값이 NULL. 두 경우 모두 상태 변경 0건 |
| AC-ACC-SANCT-004 | SUSPENDED_BY_POLICY 매물 3건을 가진 TEMPORARILY_SUSPENDED 판매자 | 본인 판매자 화면 조회 | seller_status TEMPORARILY_SUSPENDED, 해제 시각, 재활성화 대기 매물 수 3을 수신. 조회로 인한 상태 변경 0건이고 매물은 자동 재활성화되지 않음 |
| AC-ACC-SANCT-005 | BUYER_WON 판정으로 생성된 seller_violation 1건 | 해당 판매자 본인·ADMIN·제3자가 각각 조회 | 본인과 ADMIN은 dispute_id와 그 분쟁의 resolved_by를 포함한 기록 수신, 제3자는 403. 같은 기록이 공개 프로필 응답에는 없음 |
| AC-ACC-SANCT-006 | `sell_suspended_until`이 방금 지난 TEMPORARILY_SUSPENDED 판매자(그 판매자의 SUSPENDED_BY_POLICY 매물 2건 포함), 아직 남은 TEMPORARILY_SUSPENDED 판매자, PERMANENTLY_SUSPENDED 판매자 | 만료 스케줄러가 1회 동작 | 첫 판매자만 seller_status ACTIVE·sell_suspended_until NULL로 갱신되고, 두 번째와 세 번째는 불변이며 영구 정지는 어떤 경과로도 만료되지 않음. 세 경우 모두 `listing` UPDATE 0건이라 매물 2건은 SUSPENDED_BY_POLICY 그대로이고, 첫 판매자가 LIST-STATE-006의 재활성화를 요청할 때만 AVAILABLE이 됨 |

## 10. 미결 사항

원본 설계 문서에 인증·회원가입 절이 없으므로 아래 항목은 파생 가정이다. 각 가정은 6주 데모에서 동작하는 최소 형태를 택했고, 요구사항 본문은 §3~§8에서 확정해 기술했다.

- **A1. 자격 증명 모델.** 원본에 로그인 수단 규정이 없다. 이메일 + 비밀번호 하나만 채택하고 소셜 로그인과 이메일 인증은 만들지 않는다(ACC-AUTH-001~003). 근거: 원본 §1의 6주 제약과 공유 계약 §0의 "추측성 기능을 요구사항으로 만들지 않는다". 이 둘에 대한 판단은 지금도 그대로다 — 근거가 없고, 각각 새 외부 의존을 하나씩 끌고 들어온다.
  - **비밀번호 재설정은 같은 근거로 만들지 않기로 했다가 2026-09-10에 그 결정만 뒤집었다(ACC-AUTH-008).** 원래 판단은 이랬다: 재설정을 성립시키려면 본인 확인 수단이 먼저 있어야 하는데 그 수단을 도입하는 비용이 6주 안에서 기능 하나보다 컸고, 그래서 "비밀번호를 잊으면 되찾을 수 없으며 이는 데모 범위에서 수용한 한계다"라고 적어 두었다.
  - 뒤집은 근거는 둘이고, 둘 다 그때는 없던 사실이다. **(1) 수용한 한계가 실제로 발생했다** — 운영 중에 계정에 들어가지 못하는 회원이 나왔고 그 계정을 열 방법이 없었다. 가정이 틀린 것이 아니라 감수하기로 한 비용이 청구된 것이다(A3에서 가입이 번호를 요구하게 된 것과 같은 사건이다). **(2) 비용이 사라졌다** — A3의 MO 전환으로 무료·즉시 발급되는 본인 확인 수단이 이미 가입 경로에 들어와 있고, 재설정은 그 인증의 목적 값 하나(`PASSWORD_RESET`, ACC-PHONE-005)를 더 쓰는 것으로 끝난다. 새 외부 의존도, 새 테이블도, 새 상태 값도 필요 없었다.
  - 따라서 이것은 공유 계약 §0이 금지하는 추측성 기능의 추가가 아니다. **관측된 요구를 이미 있는 수단으로 받은 것**이고, 금지 조항은 여전히 유효하다 — 소셜 로그인과 이메일 인증이 아직 목록 밖에 있는 이유가 그 증거다.
- **A2. 토큰 수명과 리프레시 모델.** 공유 계약이 `Bearer <access-token>`만 고정하고 수명·갱신을 규정하지 않는다. 액세스 토큰은 24시간 만료의 자기완결형 토큰으로 확정하고(ACC-AUTH-005), 로그인 세션이 접속을 유지하는 동안 자동 갱신될 수 있도록 서버측 세션 레코드에 근거한 리프레시 토큰을 추가한다(ACC-AUTH-006, ACC-AUTH-007). 근거: 24시간 이내에 끝나는 단발 흐름(자동구매, 에스크로)은 원래 액세스 토큰만으로 충분하지만, 사용자가 앱을 오래 켜 두는 경우 재로그인 없이 접속을 유지하려면 회전형 리프레시 토큰이 최소 장치다. 세션 목록 조회·다중 기기 강제 로그아웃 같은 관리 기능은 여전히 만들지 않는다(§1.1).
- **A3. 휴대전화 인증의 방향과 상수.** 원본 §9.4는 "인증된 휴대전화번호"만 말하고 절차와 상수를 규정하지 않는다. **회원이 대표번호로 문자를 보내고 서버가 조회하는 MO 방식**으로 확정하고, 접두사 + 6자리 코드, 5분 만료, 같은 번호 3분에 3건 발급, 인증 건당 조회 10회로 정한다(ACC-PHONE-001·ACC-PHONE-002). 가입도 이 인증을 요구한다(ACC-AUTH-001). 근거: 서버 발송(MT) 방식은 발신번호 사전등록과 건당 과금을 요구해 운영 환경에서 인증이 동작하지 않는 상태였고, 무료·즉시 발급되는 MO 제공자를 확보하면서 그 장벽이 사라졌다(`docs/integrations/octomo-contract.md`). **방향이 바뀌면서 위협 모델도 바뀐다** — 증명 대상이 "코드를 안다"에서 "그 번호에서 발신했다"로 옮겨가므로 원문 미저장은 지킬 대상을 잃는다. 다만 **코드는 인증 건의 소유 증표라는 두 번째 역할을 얻었고**, 그래서 시도 횟수 제한은 남았다 — 조회 상한과 같은 칸으로 센다(ACC-PHONE-002). 발급 상한은 제공자 호출 예산에는 소용이 없고 타인 번호 점유도 막지 못한다(설계 문서 `2026-09-10-octomo-phone-auth-design.md` §12의 위험 항목). 상수를 3분에서 5분으로 늘린 것은 회원이 문자 앱을 열고 보내고 돌아오는 시간이 필요해서다.
- **A4. 리뷰 작성 시점과 불변성.** 원본 §10은 `review order_id, score → user.review_score` 한 줄뿐이다. 주문이 `CONFIRMED`가 된 이후 주문당 1회 작성, 수정·삭제 없음, 점수는 1~5 정수로 확정한다(ACC-REV-001~004). 근거: 구매확정과 자동확정이 모두 `CONFIRMED`이므로 시점 판정이 단순하고, 수정·삭제를 빼면 `review_score` 재계산 경로가 하나로 줄어든다.
- **A5. 미평가 판매자의 표현.** 원본은 리뷰가 없는 판매자의 `review_score`를 규정하지 않는다. `NULL`로 두고 `min_seller_review_score`가 지정된 경우 불일치로 확정한다(ACC-REV-006). 근거: 원본 §7.4의 "판매자 쪽 빈 값은 불일치". 0점으로 초기화하면 신규 판매자가 최저 평점으로 보이고 평균 계산도 오염된다.
- **A6. 판매자 신뢰도 불이익의 해석.** `AP-ORDER-005`는 판매자 취소 시 "판매자 신뢰도에 불이익"을 준다고만 하고, 원본 §7.7은 `review_score` 직접 차감을 금지한다. 두 조항을 모순 없이 성립시키기 위해 불이익을 `CANCELLED` 주문 집계의 공개 노출로 확정한다(ACC-PROF-005). 근거: 새 컬럼도 새 차감 경로도 만들지 않고 이미 있는 주문 데이터만 쓴다.
- **A7. 닉네임 제약.** 원본은 `nickname`의 유일성과 변경 가능 여부를 규정하지 않는다. 계정 간 유일, 본인만 변경, `version` 동반으로 확정한다(ACC-PROF-002). 근거: 채팅과 공개 프로필에서 사람을 식별하는 유일한 표시값이므로 중복을 허용할 수 없다.
- **A8. 관리자 권한 부여 경로.** 원본은 `ADMIN`이 분쟁·대사를 다룬다고만 하고 계정 생성 방법을 규정하지 않는다. 초기 데이터로만 부여하고 권한 승격 엔드포인트를 만들지 않는다(ACC-AUTH-004). 근거: 데모에 관리자 계정은 소수이고, 승격 경로는 그 자체가 취약점이다.
- **A9. 공개 프로필 노출 범위.** 원본은 `user`의 항목만 나열하고 누구에게 무엇을 보일지 규정하지 않는다. 공개는 `nickname`·`review_score`·`seller_status`·누적 판매자 취소 건수·프로필 사진까지, 본인과 `ADMIN`에게만 `sell_suspended_until`·이메일·휴대전화번호로 확정한다(ACC-PROF-004). 공개 조회를 별도 엔드포인트로 두고 `ACC-AUTH-004`의 본인 리소스 제한에서 제외하는 것도 같은 가정에 포함한다. 근거: 구매자가 판매자를 판단하는 데 필요한 최소값과, `AP-MATCH-005`의 판매자 평점 조건이 참조하는 값이 일치해야 한다. 비로그인 방문자가 매물 목록에서 판매자 평점을 보지 못하면 구매 흐름 자체가 성립하지 않는다.
- **A10. 1원 인증 상수.** 원본 §14.2는 1원 송금과 인증코드 검증 흐름만 적고 코드 길이·유효시간·시도 상한을 규정하지 않는다. 4자리 코드, 10분 만료, 5회 실패 후 폐기로 확정한다(ACC-BANK-002·ACC-BANK-003). 근거: 4자리는 입금 적요에 담기는 통상적인 길이이고, 유효시간을 휴대전화 인증(5분)보다 길게 잡은 것은 사용자가 은행 앱에서 입금 내역을 확인하고 돌아오는 시간이 필요하기 때문이다. 시도 상한은 4자리 공간에 대한 무차별 대입을 막는 최소값으로 5회를 썼다. 1원 인증은 코드 자체가 계좌 소유의 증명이라 이 상한이 무차별 대입을 막는다. 휴대전화 인증(ACC-PHONE-002)에서도 코드를 제출하지만 그쪽에서 코드가 증명하는 것은 번호 소유가 아니라 인증 건의 소유이고, 상한을 제공자 조회 예산과 한 칸에 합쳐 센다는 점이 갈리는 지점이다.
- **A11. 알림함 표면.** 원본 §9.4와 `AP-NOTIFY-001~003`은 알림의 저장과 발송만 규정하고 사용자가 그것을 어떻게 읽는지는 규정하지 않는다. 최신순 커서 조회, 건별·전체 읽음 처리와 사용자별 숨김을 제공한다(ACC-NOTIF-001). 쌓인 알림을 한 번에 정리할 수 있게 읽은 알림 일괄 숨김을 더한다(ACC-NOTIF-002) — 안 읽은 알림까지 지우는 전체 삭제는 두지 않는다. 못 본 알림을 한 번의 실수로 잃게 되기 때문이다. 숨김은 `dismissed_at`으로 표현해 웹 알림 원본과 발송 이력을 보존하며 읽음 취소는 제공하지 않는다.
- **A12. 판매 정지 만료의 수행 주체와 주기.** `AP-ORDER-006`은 임시 정지의 기간만 정하고 `TEMPORARILY_SUSPENDED → ACTIVE` 전이를 수행하는 주체를 규정하지 않는다. 그 전이는 ERD 문서 §5.9의 상태 정의에만 존재했다. 별도 배치 서버를 두지 않는다는 전제에 따라 앱 서버 내 스케줄러가 1분 주기로 `sell_suspended_until`이 지난 회원을 스캔하는 것으로 확정한다(ACC-SANCT-006). 근거: 자동확정 스케줄러와 같은 1분 주기를 써서 스케줄러 종류를 늘리지 않았고(더치 틱은 이후 10초로 내려 더 이상 같은 주기가 아니다), 만료가 1분 늦게 반영되는 것은 그 사이 판매자 행위가 계속 거부될 뿐이라 무해하다.
- **A13. Encore Vibe 점수의 계산 모델.** 원본에 근거가 없는 순수 표시 기능이다. `review_score`(순수 평균)와 별개로 등급 아이콘에 쓸 0~100 점수를 baseline 50에서 시작해 리뷰 점수별 고정 가감치(1점 −5, 2점 −3, 3점 0, 4점 +3, 5점 +5)로 증분한다(ACC-VIBE-001). 근거: 평균은 리뷰가 쌓일수록 개별 리뷰의 영향력이 희석돼 오래된 판매자의 최근 변화가 잘 안 보이는데, 증분 점수는 매 리뷰가 고정폭으로 움직여 최근 평판 변화를 더 즉각적으로 드러낸다. `review_score`를 그대로 두고 별도 컬럼으로 둔 이유는 원본 §7.7의 "리뷰 평균 직접 차감 금지"를 건드리지 않기 위해서다 — 이 점수는 `review_score`가 아니다. 위반·취소 페널티는 포함하지 않는다: 반영하려면 그 페널티가 발생하는 트랜잭션(제재 판정, 주문 취소)마다 이 컬럼을 갱신하는 경로를 새로 열어야 하는데, 6주 데모에서는 "리뷰만의 함수"로 좁히는 편이 트랜잭션 개수가 적고 검증하기 쉽다.
