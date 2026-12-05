# 솔라피 SMS 연동 계약

> 근거: 솔라피 개발자 문서(https://solapi.com/developers/api/start, /developers/api/authentication, API Key 인증 방식 문서, 단일 메시지 발송 레퍼런스). 확인일: 2026-09-03.
> 이 문서는 **거래 알림 SMS**(`AP-NOTIFY-001~003`)가 쓰는 유일한 발송 제공자 계약이다. 카드결제는 토스페이먼츠, 계좌 이체·1원 인증은 SSAFY 금융망이며 이 문서와 무관하다.
>
> **솔라피는 더 이상 휴대전화 인증에 쓰이지 않는다(2026-09-10).** 인증은 회원이 문자를 보내고 서버가 조회하는 MO 방식으로 옮겼고 제공자는 OCTOMO다 — 정본은 `docs/integrations/octomo-contract.md`이며 규범 문장은 `ACC-PHONE-001`이다. 아래의 발신번호·비용·실패 규율은 전부 **알림 발송에만** 적용된다. 남은 사용처는 `com.getit.notify.SmsChannel` 하나다.

## 왜 솔라피인가

국내 SMS 발송은 전기통신사업법상 **발신번호 사전등록**이 강제된다. 대부분의 국내 제공자는 그 등록에 통신서비스 이용증명원 같은 서류를 요구하고, 그 서류는 사실상 사업자 명의를 전제한다. 6주 팀 프로젝트에서 그 리드타임은 감당할 수 없다.

솔라피는 **가입 시 본인인증한 번호가 발신번호로 자동 등록**되어 서류 없이 즉시 발송할 수 있고, 가입과 함께 소액 크레딧이 들어온다. 다른 후보는 이렇게 걸렸다.

| 후보 | 걸린 지점 |
|---|---|
| 알리고 | 단가는 가장 싸지만 발신번호 등록이 사업자 확인을 요구한다 |
| Firebase Phone Auth | 인증 흐름 전체를 가져가므로 `ACC-PHONE-001~003`과 정면으로 겹친다. Blaze(카드 등록) 필수 |
| Twilio·Vonage | 사업자 없이 가입되지만 한국 수신이 통신사 스팸 필터에 걸린다 |

## 인증

모든 요청은 API Key 방식 헤더 하나로 인증한다.

```
Authorization: HMAC-SHA256 apiKey=<API Key>, date=<ISO-8601>, salt=<난수 hex>, signature=<hex>
signature = HMAC-SHA256(apiSecret, date + salt)
```

- `date`와 `salt`는 **요청마다 새로 만든다.** 서명을 재사용하면 재전송 공격의 창이 열리고, 제공자가 시각 오차를 검사하므로 서버 시계가 어긋나면 인증이 실패한다.
- `apiSecret`은 서명 계산에만 쓰이고 요청으로 전송되지 않는다. 설정 파일에 적지 않고 환경 변수로만 주입한다(`GETIT_SOLAPI_API_SECRET`).
- 구현은 `com.getit.account.SolapiSignature`이며 헤더 형식과 서명식을 테스트가 검증한다.

## 단일 메시지 발송

`POST https://api.solapi.com/messages/v4/send`

```json
{ "message": { "to": "01012345678", "from": "01000000000", "text": "[GETIT] 자동구매가 체결되었습니다. 앱에서 주문을 확인해 주세요.", "customFields": { "deliveryKey": "<delivery_key>" } } }
```

| 필드 | 필수 | 내용 |
|---|---|---|
| `message.to` | Y | 수신번호(숫자만) |
| `message.from` | Y | **사전 등록된 발신번호.** 등록되지 않은 번호는 제공자가 거절한다 |
| `message.text` | Y | 본문. 90바이트를 넘으면 LMS로 과금된다 |
| `message.customFields.deliveryKey` | N | 아웃박스 줄의 `delivery_key`. 접수 여부를 되묻는 열쇠다(아래 "멱등키가 없다") |

응답은 `statusCode`가 `2000`이면 접수 성공이다(`groupId`·`messageId` 동반). **접수 성공은 단말 도달을 뜻하지 않는다** — 이통사 전달 결과는 이 응답이 말하지 않는다.

### 결과 분류

`SmsSender.send`는 응답을 받은 경우 셋 중 하나를 돌려준다(`SmsSendResult`).

| statusCode | 결과 | 호출자의 다음 행동 |
|---|---|---|
| `2000` | `Accepted(messageId)` | 끝 |
| `1069` | `RateLimited` | 속도 제한이다. 시간이 지나면 풀리므로 잠시 뒤 다시 보낸다 |
| 그 밖 | `Rejected(statusCode, statusMessage)` | 확정 거절이다. **재시도하지 않는다** |

연결·시간초과·5xx처럼 응답을 받지 못한 실패는 `RuntimeException`이다 — 접수됐는지 모르는 상태이므로 아래 조회로 확인한다.

**1069**는 계정 설정의 발송 속도 제한이다. 설정 범위는 1~60분 동안 1~1,000건이다. 이 한도를 넘기면 접수되지 않고 1069가 돌아온다.

## 멱등키가 없다

솔라피에는 멱등키가 없다(출처: 공식 공지·업데이트 노트, 2026-09). 그래서 발송 직후 비정상 종료하면 접수 여부를 알 수 없고, 그냥 다시 보내면 중복 과금·중복 수신이 생긴다. 대신 발송에 `customFields.deliveryKey`를 싣고, 재시도 전에 목록 조회로 같은 키의 접수 메시지가 있는지 묻는다.

- `customFields`는 발송 응답과 목록 조회 응답에 돌아온다. 2026-12-05 실측 1통에서 목록 반영까지 0.2~0.7초였다.
- 조회: `GET /messages/v4/list?to=<수신번호>&startDate=<ISO 8601 UTC, 초 단위>&limit=100`. 응답의 `messageList`에서 `customFields.deliveryKey`가 같은 메시지의 `messageId`를 쓴다(`SmsSender.findAccepted`). `messageList`의 모양(messageId를 키로 한 객체인지 배열인지)은 아직 실측으로 기록하지 못해 구현이 둘 다 읽는다.
- `limit`은 100을 싣는다. 솔라피 목록 API의 최대값을 계약 문서나 공식 문서에서 확인하지 못해 정한 값이다(기본값은 20건 안팎). 쪽 넘김은 하지 않으므로 같은 번호로 그 뒤 100건이 넘게 쌓여 첫 쪽에서 못 찾으면 없는 것으로 보고 다시 보낸다 — 누락이 아니라 중복이 되는 쪽이다.
- 조회도 HTTP 수준으로 실패할 수 있다. 그때는 `RuntimeException`이며 어떻게 할지는 호출자가 정한다.

## 실패를 어떻게 다루나

**발송 실패는 거래 처리로 올리지 않는다.** 알림 발송은 결과가 확정되어 커밋된 뒤 발송 대기줄에서 트랜잭션 밖으로 일어나므로, 여기서 예외를 던지면 이미 끝난 결제·주문이 실패로 보인다. 발송 실패는 결제·주문 상태를 바꾸지 않는다(`AP-NOTIFY-003`). 웹 알림함이 알림의 원본을 이미 갖고 있으므로 못 보낸 문자는 잃어버린 것이 아니다(`AP-NOTIFY-002`).

접수되지 않은 응답(`statusCode != 2000`)과 통신 실패는 **경고 로그만 남긴다.** 본문은 로그에 남기지 않는다 — 알림 본문에 거래 내용이 들어 있다.

자주 보게 될 거절 사유는 등록되지 않은 발신번호, 잔액 부족, 수신 거부 번호다. 셋 다 재시도로 풀리지 않으므로 **확정 거절은 재시도하지 않는다**(`Rejected`). 속도 제한(1069)만 시간이 지나면 풀리는 사유로 따로 다룬다.

## 설정과 스위치

| 키 | 환경 변수 | 없을 때 |
|---|---|---|
| `getit.sms.solapi.api-key` | `GETIT_SOLAPI_API_KEY` | 발송기 빈이 만들어지지 않고 로깅 대체 발송기가 남는다 |
| `getit.sms.solapi.api-secret` | `GETIT_SOLAPI_API_SECRET` | 키만 있고 이게 없으면 기동 시 실패한다 |
| `getit.sms.solapi.sender` | `GETIT_SOLAPI_SENDER` | 같음 |

키가 없는 환경(로컬·테스트·CI)에서는 `SmsSenderFallbackConfig`의 로깅 발송기가 남아 **아무것도 발송되지 않는다.** 키가 있으면 `@Primary`가 붙은 솔라피 발송기가 이긴다.

## 비용

단가는 SMS 18원, LMS 45원이다. 가입 시 지급되는 크레딧으로 십수 건을 보낼 수 있다. 발송은 사용자 요청이 아니라 거래 결과가 촉발하고 수신 대상도 SMS 채널을 켠 회원으로 한정되므로(`ACC-PUSH-003`) 사용자가 루프로 비용을 태울 수 있는 경로가 아니다. 90바이트를 넘기면 LMS 단가가 적용되므로 알림 문구를 짧게 유지한다.

휴대전화 인증에는 이제 솔라피 비용이 전혀 들지 않는다 — 문자는 회원이 보내고 회원이 그 값을 부담한다(`docs/integrations/octomo-contract.md`).
