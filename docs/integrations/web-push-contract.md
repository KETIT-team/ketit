# 웹 푸시 계약

> 근거: Web Push 프로토콜 RFC 8030(Generic Event Delivery Using HTTP Push — TTL 의미와 404 규정), RFC 8291(Message Encryption for Web Push — `aes128gcm`), RFC 8292(VAPID for Web Push — `sub` 클레임은 RFC 자체는 권장(SHOULD)이지만 애플 푸시 서비스가 실무상 요구), `dev.blanke.webpush:webpush`가 상속한 `web-push-libs/webpush-java`(GitHub, 패키지명 `nl.martijndwars.webpush`) 문서. 확인일: 2026-09-10.
> 실물 검증(iOS 홈 화면 설치·앱 종료 상태 수신)은 별도로 표에 적는다.

| | |
|---|---|
| 대상 | 브라우저 푸시 서비스 (애플·구글·모질라·마이크로소프트). 표준 Web Push 규격이라 창구가 하나다 |
| 라이브러리 | `dev.blanke.webpush:webpush:6.1.3` + `dev.blanke.webpush.jwt:webpush-jwt-nimbus:6.1.3` |
| 근거 | `ACC-PUSH-001`~`ACC-PUSH-004`, `AP-NOTIFY-001`~`AP-NOTIFY-002` |
| 실물 검증 | 2026-09-09 아이폰. 앱 종료 + 화면 잠금 상태에서 수신 확인. 표준 VAPID만으로 되며 애플 개발자 계정도 APNs 인증서도 필요 없었다 |

## 키

| 환경 변수 | 내용 |
|---|---|
| `GETIT_PUSH_VAPID_PUBLIC_KEY` | base64url 공개키. `GET /api/push/vapid-public-key`로 나간다 |
| `GETIT_PUSH_VAPID_PRIVATE_KEY` | base64url 개인키. 서버에서만 관리한다. 어떤 응답·로그·문서에도 원문이 나가지 않는다 |
| `GETIT_PUSH_VAPID_SUBJECT` | VAPID 연락 주체. 배포 오리진을 쓴다 |

생성은 `npx web-push generate-vapid-keys`다.

세 값 중 하나라도 비어 있으면 `PushService` 빈이 만들어지지 않고 웹 푸시 채널(`WebPushChannel`)도 등록되지 않는다(`WebPushProperties.isConfigured()` 하나가 두 곳의 조건을 겸한다). 그 환경에서는 웹 푸시 대기줄 줄이 애초에 생기지 않는다 — 발송 시도도, 실패 로그도 없다. `subject`도 이 조건에 들어간다 — RFC 8292 자체는 VAPID JWT의 `sub` 클레임을 권장(SHOULD)으로 두지만, 애플의 푸시 서비스는 그게 없는 요청을 실제로 거부하므로, 공개키·개인키만 있고 subject가 빠진 환경은 매 발송이 실패하기 전에 애초에 빈을 만들지 않는다.

**환경마다 다른 키를 쓴다.** 같은 키를 쓰면 개발 환경에서 만든 구독이 운영에서도 유효해 알림이 섞인다.

**운영 키는 한 번 정하면 유지한다.** 교체하면 기존 구독이 전부 무효가 되어 모든 회원이 다시 권한을 허용해야 한다.

## 허용하는 푸시 서비스

`endpoint`는 브라우저가 준 값을 회원이 보내오는 것이고, 서버는 그 주소로 직접 요청한다. https이기만 하면 받아 주면 회원이 서버를 시켜 내부망이나 남의 서버를 부를 수 있다. 그래서 아래 호스트만 받는다(`ACC-PUSH-001`). 확인일: 2026-12-17.

| 브라우저 | 호스트 | 근거 |
|---|---|---|
| 크롬·크로뮴 계열 | `fcm.googleapis.com` | [Chrome for Developers](https://developer.chrome.com/blog/web-push-interop-wins) |
| 파이어폭스 | `*.push.services.mozilla.com` | [Mozilla autopush](https://mozilla-services.github.io/autopush-rs/http.html). 예시 주소는 `updates.push.services.mozilla.com`이고 주소가 바뀔 수 있다고 적혀 있어 뒷부분만 본다 |
| 사파리 | `*.push.apple.com` | [Apple](https://developer.apple.com/documentation/usernotifications/sending-web-push-notifications-in-web-apps-and-browsers) |
| 엣지 | `*.notify.windows.com` | [Microsoft](https://learn.microsoft.com/en-us/windows/apps/design/shell/tiles-and-notifications/firewall-allowlist-config) |

- 포트는 443만, 주소에 사용자 정보(`user@`)가 있으면 받지 않는다.
- 막을 주소를 늘어놓지 않고 보낼 곳만 적는다. 내부 주소는 표기가 많고 도메인이 내부 IP를 가리키게 만들 수도 있다.
- 등록할 때와 보내기 직전에 모두 확인한다. 이 규칙이 생기기 전에 저장된 구독이 남아 있을 수 있어서다. 그런 구독은 지우지 않고 건너뛰며 경고 로그를 남긴다.
- 등록을 거절하면 호스트를 경고 로그에 남긴다. 새 브라우저가 다른 푸시 서비스를 쓰기 시작하면 이 로그로 알고 목록(`PushEndpoints`)에 더한다.

## 응답 처리

| 상태코드 | 처리 |
|---|---|
| 201 · 200 | 성공. 대기줄 줄을 지운다 |
| 404 · 410 | 구독이 없다. 그 `push_subscription` 행을 지운다(`ACC-PUSH-002`) |
| 3xx | 따라가지 않고 실패로 센다. 따라가면 위에서 확인한 주소가 아닌 곳으로 요청이 나간다 |
| 응답 없음 | 연결 3초, 응답까지 5초를 넘기면 요청을 취소하고 실패로 센다. 문자 발송과 같은 값이다 |
| 그 외 4xx · 5xx | 5분 뒤 재시도. 5회를 넘기면 포기 시각(`abandoned_at`)을 남기고 행은 지우지 않는다 |

재시도 큐를 따로 두지 않는다 — 실패한 `notification_delivery` 행 자체가 재시도 단위다. 알림함에 원본(`notification`)이 남아 있어 회원이 잃는 것이 없다.

기기가 여러 대인 회원은 기기마다 한 번씩 보낸다. 일부 구독이 죽어 있고 일부가 살아 있는 것이 정상이며 각각 독립적으로 처리한다 — 죽은 구독을 지우는 것도, 한 기기의 시간 초과도 나머지 기기로의 발송을 막지 않는다. 한 기기라도 받았으면 다시 보내지 않고, 모두 실패했을 때만 재시도한다.

**대기줄은 한 줄씩 차례로 보낸다.** 그래서 한 곳이 응답하지 않으면 뒤의 알림이 문자까지 기다린다. 시간 제한이 없던 때에는 응답 없는 구독 하나로 60초가 지나도 네 건이 모두 남아 있었다(2026-12-16 실측). 보내는 동안에는 DB 트랜잭션을 열어 두지 않는다.

## 발송 파라미터

| 항목 | 값 |
|---|---|
| TTL | 86400초(24시간). 폰이 꺼져 있어도 그 안에 켜지면 전달된다 |
| 본문 | `{"title":…,"body":…,"path":…,"tag":…}`. 웹 알림함과 같은 문구다 |
| 암호화 | aes128gcm. 라이브러리가 처리한다 |

본문에 제공자 원문 payload·카드번호 전체·CVC·기관 인증정보·내부 정기결제 식별자를 넣지 않는다(`AP-NOTIFY-003`). 웹 알림함과 같은 문구를 쓰는 것이 이 규칙을 자동으로 지키는 방법이다 — 알림 본문을 채널별로 따로 만들면 이 금지 규칙을 한쪽에만 적용하는 실수가 생긴다.

`tag`는 재시도로 인한 중복 발송을 폰 화면에서 한 알림으로 합치기 위한 식별 키다(웹 알림함 원본 PK, 없으면 `dedupKey`, 둘 다 없으면 `path`). 지금은 값만 채워 보내고, 실제로 합치는 동작은 2단계에서 설치할 서비스 워커(`sw.js`)가 `showNotification(title, { tag, ... })`으로 구현한다 — 브라우저는 같은 `tag`의 알림을 새 것으로 교체하지 별도로 쌓지 않는다.

## 브라우저 전제

| 플랫폼 | 조건 |
|---|---|
| 안드로이드 Chrome | 브라우저에서 바로 된다 |
| iOS Safari | **홈 화면에 추가해 설치한 뒤 그 아이콘으로 열어야 한다.** iOS 16.4 이상 |
| 데스크톱 | 브라우저에서 바로 된다 |

iOS는 사파리 탭에서 `PushManager`가 아예 없다 — 홈 화면에 추가해 설치하기 전에는 구독을 만들 방법 자체가 없다. 홈 화면 추가는 Safari에서만 되고 다른 브라우저나 인앱 브라우저에서는 되지 않는다.

권한이 없는 회원, 그리고 iOS에서 아직 홈 화면에 설치하지 않은 회원은 웹 알림함으로만 알림을 확인한다(`ACC-PUSH-004`). SMS를 켠 회원은 그 채널로도 받는다(`ACC-PUSH-003`).

## 로그인·로그아웃과 구독

브라우저 구독은 기기의 것이고 `push_subscription` 행은 "이 기기로 누구에게 보낼지"다. 둘의 수명을 따로 둔다.

| 때 | 서버 행 | 브라우저 구독 |
|---|---|---|
| 사용자가 로그아웃 | 화면이 `DELETE /api/push/subscriptions`로 지운다. 안 지우면 같은 브라우저로 다음에 로그인한 사람이 앞 사람의 채팅·주문 알림을 받는다 | 남긴다. 지우면 다시 켤 때 권한 대화와 클릭이 필요하다 |
| 로그인 | 남은 구독이 있으면 화면이 그 회원으로 다시 등록한다(`ACC-PUSH-001`의 소유자 교체). 새 구독은 만들지 않는다 | 그대로 |
| 비밀번호 재설정 | 그 회원의 행을 전부 지운다(`ACC-AUTH-008`) | 그대로. 자기 기기는 다음 로그인 때 위 줄로 돌아온다 |
| 서버가 세션을 끝냄(401) | 지우지 않는다 — 토큰이 이미 죽어 부를 수 없다. 다음 로그인의 재등록이 소유자를 바꾼다 | 그대로 |

## 이 문서가 다루지 않는 것

브라우저가 구독을 생성해 서버에 등록하는 화면(권한 요청, 서비스 워커 등록, 홈 화면 설치 유도)은 2단계(프론트엔드 PWA)의 몫이다. 이 문서는 서버가 이미 저장된 구독으로 무엇을 어떻게 보내는지만 다룬다.
