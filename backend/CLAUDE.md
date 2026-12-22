# GETIT 백엔드

Spring Boot 4.1.1 + JPA/Hibernate + Flyway + MySQL 8.4, Java 21. 리포 전체 공통 규칙(요구사항 ID·상태 어휘·HTTP 오류 규약·문서 검증·브랜치·커밋)은 루트 `CLAUDE.md`에 있다. Spring 구현 세부 규칙(의존성 주입, JSON 직렬화, 엔티티 매핑, 트랜잭션 원칙, 테스트 전략)은 `docs/conventions/backend-spring-convention.md`가 정본이며 여기서 다시 옮겨 적지 않는다.

## 명령어

**테스트는 로컬에서 돌린다.** Docker(macOS는 Docker Desktop)가 떠 있으면 Testcontainers가 테스트마다 MySQL 8.4를 띄우고, 알림 경로 때문에 RabbitMQ 컨테이너(`rabbitmq:4.3-management-alpine`)도 MySQL 곁에 함께 띄운다(테스트 전체가 하나를 공유한다).

```bash
cd backend && ./gradlew --no-daemon cleanTest test
./gradlew test --tests "com.getit.account.*"   # 일부만
./gradlew perfTest                              # perf 태그 지연 비교(test에서는 빠진다)
```

**알림 전송 방식 스위치.** `getit.notification.transport`(환경변수 `GETIT_NOTIFICATION_TRANSPORT`)는 `db` 또는 `rabbit`이고 기본은 `rabbit`이다. `rabbit`이면 아웃박스 릴레이가 줄을 RabbitMQ로 옮기고 소비자가 발송하며, `db`이면 예전 DB 폴링 일꾼이 보낸다. 릴레이·소비자·DB 일꾼은 `getit.scheduling.enabled=true`일 때만 뜬다. 접속은 `SPRING_RABBITMQ_HOST`·`PORT`·`USERNAME`·`PASSWORD`이고 로컬 값은 `backend/.env.example`에 있다. `perfTest`는 두 방식의 지연을 비교하는 측정이라 수 분이 걸려 기본 `test`에서 뺐다.

**PR을 열면 GitHub Actions도 같은 것을 돌린다**(`.github/workflows/ci.yml`의 `backend` 잡). PR은 바뀐 패키지와 그것을 직접 쓰는 패키지만(`-PtestPackages=chat,notify`), 느린 테스트(`@Tag("slow")`)를 빼고(`-PskipSlow`) 돈다. develop·master push는 테스트 묶음 3개(`-PtestGroup=<묶음>`, `build.gradle`의 `testGroup`)를 잡 3개로 나눠 전부 돈다. 범위 판정은 `tools/ci-scope.py`다. 로컬에서도 같은 속성으로 일부만 돌릴 수 있다. 실제 대기로 수십 초를 쓰는 새 테스트에는 `@Tag("slow")`를 붙인다. 재시도는 없다. 그래도 로컬 실행은 남는다 — PR을 올리기 전에 자기 브랜치에서 확인하려면 CI를 기다릴 이유가 없고, 특정 테스트만 돌릴 수 있다.

예전에는 배포 서버 `j15b105`에서 돌렸다(로컬 WSL 셸이 docker 그룹 자격을 얻지 못하는 환경이 있었다). 그 서버는 2026-11 기준 내려가 있다.

로컬 실행(`bootRun`)은 `backend/.env`(`.env.example`을 복사)로 DB·시크릿을 채운다. **`JWT_SECRET`은 각자 만든다** — 비었거나 예시 값(`change-me`)이면 로컬이든 운영이든 서버가 뜨지 않는다. 로컬 MySQL은 `docker-compose.yml`이 띄우지만, 통합 테스트는 이 컨테이너를 쓰지 않는다 — Testcontainers가 테스트마다 별도 MySQL을 띄운다(잠금·예약어·JSON·`DATETIME(6)` 동작을 H2로 대체하지 않는다).

## 패키지 구조

도메인별 패키지다. 공통은 `com.getit.common`(보안·JWT·에러·페이지네이션·멱등성·시간대 변환), 계약 인터페이스는 `com.getit.contract`(패키지 간 순환 의존을 인터페이스로 끊는다).

```
account      회원·인증·계좌 연결·1원 인증
agent        자동구매 에이전트
billing      정기결제 카드(결제수단)
chat         채팅
common       보안·에러·페이지네이션·멱등성·시간대(com.getit.common.security.Role이 권한 enum이다)
contract     패키지 간 계약 인터페이스
dispute      분쟁
finance      SSAFY 금융망(정산 이체·1원 인증) 연동
listing      매물
matching     자동구매 매칭
notify       알림(웹 알림함·웹 푸시·SMS·발송 대기줄)
offer        가격제안
order        주문
payment      결제(토스페이먼츠)
performance  공연 정보(KOPIS 동기화)
purchase     수동구매
refund       환불(카드 결제 취소)
search       검색·챗봇
settlement   판매자 정산
```

패키지 안에 `README.md`가 있으면 그게 그 패키지의 지침이다 — 지금은 `search`(검색 챗봇), `offer`(가격제안), `listing/ocr`(티켓 OCR) 셋이다. 건드리기 전에 읽는다.

API 문서는 Swagger UI로도 뜬다(`/swagger-ui.html`, `/v3/api-docs`). `SWAGGER_ENABLED=false`로 끌 수 있고 nginx가 두 경로를 프록시한다. 다만 **계약의 정본은 `docs/api/`이지 Swagger가 아니다** — 둘이 갈라지면 `python3 backend/tools/api-diff.py`로 어느 쪽이 튀는지 확인한다(리포 루트에서 돌린다).

## Flyway 마이그레이션 번호

**번호를 사람별로 예약해 두었다. 자기 구간에서 다음 번호를 딴다.**

```text
V1 ~ V19    공통(베이스라인·초기 스키마)
V20 ~       BE-1  계정·결제
V40 ~       BE-2  거래·주문
V60 ~       BE-3  매물·탐색
```

그래서 `out-of-order: true`다. 기본값(`false`)이면 이미 V40을 적용한 DB에 V20이 뒤늦게 들어올 때 "Detected resolved migration not applied to database"로 부팅이 죽는다. **테스트는 매번 빈 스키마에 순서대로 적용하므로 이 문제를 잡지 못한다** — 번호가 낮은 마이그레이션을 추가할 때 테스트 통과는 안전하다는 증거가 아니다.

`validate-on-migrate: true`이므로 **이미 적용된 마이그레이션 파일은 한 글자도 고치지 않는다.** 주석이어도 체크섬이 어긋나 부팅이 멈춘다 — `V1__baseline_schema.sql:424`의 `afterCommit` 주석이 낡은 걸 알면서 남겨 둔 이유가 그것이다. 스키마 정본은 `docs/erd/getit-erd.md`이고, `ddl-auto: validate`가 엔티티와 그 스키마가 갈라지면 부팅을 실패시킨다.

## 트랜잭션 규약

**호출자의 트랜잭션 안에서 상태를 확정하고, 외부 호출은 그 트랜잭션 밖에서 한다.** 스케줄러·워커가 그 바깥 호출을 담당하며, 항목마다 자기 트랜잭션을 `@Transactional(propagation = Propagation.REQUIRES_NEW)`로 강제한다 — 한 항목의 실패가 나머지를 되돌리지 못하게 하려는 것이고, 그 전제가 애너테이션이 아니라 호출자의 관례에만 있으면 나중에 트랜잭션 안에서 부르는 호출이 생겨도 조용히 깨진다. `AutoConfirmScheduler`/`AutoConfirmService`, `NotificationDeliveryWorker`/`NotificationDeliveryService`(전송 방식이 `db`일 때)가 같은 모양이다. 기본 `rabbit`에서는 `OutboxRelay`가 대기 항목을 브로커로 옮기고 `PushConsumer`·`SmsConsumer`가 바깥 호출을 맡는다. 항목마다 외부를 부르는 일은 한 번 더 나눈다 — 부르는 빈은 트랜잭션을 열지 않고, 결과를 적는 빈만 연다.

알림이 그 대표 사례다(`AP-NOTIFY-001`, `com.getit.notify` 패키지).

1. 결과 확정 트랜잭션 안에서 `NotificationPublisher`(계약은 `com.getit.contract.NotificationService`)를 호출한다. `@Transactional`을 붙이지 않는다 — 호출자의 트랜잭션에 그대로 얹혀야 롤백이 알림까지 되돌린다. `notification` 행 하나와, 그 순간 회원이 켠 채널 수만큼의 `notification_delivery` 행을 같은 트랜잭션에 커밋한다(`NotificationChannel.canSend`는 이 트랜잭션 안에서 불리므로 로컬 조회만 해야 한다 — 외부 호출·무거운 조회를 넣으면 결제·주문 확정이 알림 판정 때문에 실패할 수 있다).
2. 커밋 뒤 `OutboxRelay`가 깨어나(`NotificationEnqueuedEvent`의 `afterCommit`, 놓치면 1초 주기) 만기 줄을 `notify.push`·`notify.sms`에 발행하고, 퍼블리셔 컨펌을 받고 반송(mandatory)되지 않은 줄만 지운다. `PushConsumer`·`SmsConsumer`가 트랜잭션 밖에서 보낸다(설계 `docs/superpowers/specs/2026-12-05-notification-mq-design.md` §6). 전송 방식이 `db`면 `NotificationDeliveryWorker`가 5초마다 훑는 예전 경로다. 한 줄씩 차례로 보내므로 **채널 구현은 응답 대기에 상한을 둔다**(푸시·문자 모두 연결 3초, 응답 5초). 보내는 사이 같은 채팅방의 새 메시지로 바뀐 줄은 지우지 않는다 — 릴레이와 `db` 경로 모두 읽은 내용과 같을 때만 지운다.
3. 발송 실패는 큐 재배달이 아니라 아웃박스로 되돌린다(`DeliveryRescheduler` — 같은 `delivery_key`, 5분 뒤, 5회째 `abandoned_at`, 행은 지우지 않는다). 웹 푸시 404·410은 구독을 지운다(`ACC-PUSH-002`) — 보낸 그 주소일 때만(`ACC-PUSH-005`). 푸시는 `PushEndpoints`가 아는 푸시 서비스로만 나간다 — 구독 주소는 회원이 보내온 값이다. 문자는 솔라피에 멱등키가 없어 부르기 전에 `sms_send_attempt` 시작 기록을 커밋하고, 시작만 남은 재시도는 목록 조회로 접수부터 확인한다 — 못 찾으면 다시 보낸다(누락보다 중복). 1069는 횟수를 세지 않고 1분 뒤로(첫 시도부터 60분이 지나면 포기), 확정 거절은 재시도 없이 포기한다(설계 §6.3, `docs/integrations/solapi-sms-contract.md`).
4. 소비자가 처리 자체에 실패하면 ACK하지 않는다(`ConsumerBackoff`). DB 연결 실패 같은 기반 장애는 잠시 기다렸다 nack — 쿼럼 큐 배달 횟수를 올리지 않아 DB가 오래 내려가도 DLQ로 가지 않는다. 메시지 변환 실패 같은 독 메시지는 reject해 배달 한도(3) 뒤 `notify.dlq`로 간다. 다시 보내기는 아래 "알림 브로커 운영"의 절차다.

토스페이먼츠(카드결제·환불)는 `Idempotency-Key`가 진짜 멱등성을 보장하므로 재시도마다 같은 `provider_idempotency_key`만 재사용하면 된다. SSAFY 금융망(정산·1원 인증)은 이 보장이 없어 `financial_operation` 마커(`PREPARED→STARTED`)를 커밋하고 조회 기반으로 복구한다 — 두 제공자의 마커 규약이 다르다는 점은 루트 `CLAUDE.md`가 이미 적었다.

**같은 빈 안에서 자기 `@Transactional` 메서드를 부르면 경계가 사라진다.** 프록시를 거치지 않기 때문이고, 오류도 나지 않는다. 그래서 순서를 정하는 빈과 트랜잭션을 여는 빈을 나눈다 — `RefundExecutor`/`RefundTransactions`, `SettlementExecutor`/`SettlementTransactions`, `ApprovalCompensationService`/`ApprovalCompensationTransactions`, `NotificationDeliveryService`/`NotificationDeliveryTransactions`, `AdminReconciliationService`/`AdminDecisionTransactions`(판정과 감사 기록을 한 트랜잭션에 묶는다).

**제공자 응답은 믿을 코드만 실패로 본다.** 토스는 이미 승인된 결제도 4xx로 알려 주고, 은행 거래 내역에 없다고 이체가 안 나간 것도 아니다. 실패로 적으면 매물이 다시 팔리거나 돈을 두 번 보내므로, 확실하지 않으면 `UNKNOWN`으로 두고 사람이 확인한다(`TossDeclineCodes`, `SsafyBankTransferGateway.lookupHistory`).

## 운영 제약

**인스턴스가 하나라는 전제가 다섯 곳에 박혀 있다.** 늘리려면 다섯을 한꺼번에 푼다 — 하나만 고치면 나머지가 조용히 깨진다.

| 전제 | 어디 | 늘릴 때 필요한 것 |
|---|---|---|
| 알림 발송 대기줄 | `OutboxRelay`·`PushConsumer`·`SmsConsumer`(기본 `rabbit`), `NotificationDeliveryWorker`(`db`), 공통으로 `NotificationDeliveryRepository.findDue` (설계 2026-12-05 §10) | 아웃박스 조회에 잠금도 리스도 없다. `FOR UPDATE SKIP LOCKED`나 `locked_until` 리스 컬럼. 푸시 소비자는 `getit.notification.push-concurrency`(기본 5)로 늘려도 되지만 prefetch 1은 지킨다 — 미리 쥔 메시지에는 우선순위가 듣지 않는다. 문자 소비자는 1개로 고정한다(둘이면 이중 과금) |
| 채팅 브로커 | `ChatWebSocketConfig` — STOMP `/ws-chat`, `enableSimpleBroker("/sub")` | 인메모리 브로커라 인스턴스끼리 메시지가 건너가지 않는다. 외부 브로커(Relay) |
| 분쟁 증빙 | `getit.evidence.root` (앱 서버 로컬 디스크) | 오브젝트 스토리지. 교체 지점은 `EvidenceStorage` 하나다 |
| 채팅 이미지 원본 | `app.chat.image-dir` | 같음 |
| 요청 횟수 제한 | `LoginAttemptLimit`(`ACC-AUTH-009`)·`SearchChatRateLimit`·`OcrRateLimit`, 인증번호 발급의 번호별 잠금(`PhoneVerificationService`, `ACC-PHONE-002`) — 서버 메모리 | 공유 저장소(Redis 등). 그대로 두면 상한이 서버 수만큼 늘어난다 |

나머지 스케줄러(대사·만료·복구·자동확정·정산)도 같은 전제 위에 있다. 단 **정산 이체 발행만은 예외다** — `SettlementRepository.claimForTransfer`가 조건부 UPDATE로 선점하므로 여러 곳에서 동시에 돌아도 한 번만 나간다(`AP-ORDER-008`). 정산의 `UNKNOWN` 대사에는 선점이 없다.

**`@Scheduled`는 `SchedulingConfig`의 `taskScheduler`(스레드 8개)에서 돈다.** 이 빈을 지우면 STOMP 설정이 만든 `messageBrokerTaskScheduler`(스레드 = vCPU 수)를 채팅 브로커와 나눠 쓰게 된다 — Boot는 `TaskScheduler` 빈이 하나라도 있으면 자기 것을 만들지 않는다. 토스가 느려지면 대사·환불 루프가 그 몇 개 스레드를 다 붙잡아 알림·만료가 같이 멈춘다.

**연결 풀이 사실상 유일한 동시성 상한이다.** 가상 스레드라 톰캣 스레드 수가 동시 요청을 막지 못한다. 그래서 `spring.datasource.hikari`를 명시하고(`DB_POOL_SIZE` 기본 30, 대기 5초, 누수 탐지 20초) **트랜잭션 안에서, 그리고 `afterCommit` 안에서 외부 호출을 하지 않는다** — `afterCommit`도 바깥 트랜잭션의 커넥션을 아직 쥔 채 불린다.


## 알림 브로커 운영

**루트 `/actuator/health`에는 브로커가 없다.** 브로커가 죽어도 거래는 아웃박스에만 쓰므로 계속되고(설계 §7), 배포 게이트(`Jenkinsfile`)는 루트가 UP인지 본다. 브로커 상태는 `/actuator/health/notify`에서 본다. `management.endpoint.health.group.notify.include=rabbit`이 그룹을 만들고 `NotificationRabbitConfig#notifyBrokerOutOfRootHealth`(`HealthEndpointGroupsPostProcessor`)가 루트에서만 `rabbit`을 뺀다 — Boot 4.1에는 루트에서 지표를 빼는 프로퍼티가 없다. `management.health.rabbit.enabled=false`로 바꾸지 않는다. 그룹에서도 사라진다.

**`notify.dlq` 다시 보내기는 수동이다**(설계 §7·§10). 원인을 고쳐 배포한 뒤에 한다.

1. 관리 UI(호스트 루프백 `RABBITMQ_MGMT_PORT`, SSH 터널)에서 `notify.dlq` → Get messages로 들여다본다. Ack mode는 **Nack message requeue true**로 둔다. Reject로 보면 배달 횟수가 올라가고, DLQ에도 쿼럼 큐 기본 배달 한도(20)가 있어 쌓이면 메시지가 버려진다. `deliveryKey` 헤더로 아웃박스·로그를 찾는다.
2. 원래 큐로 옮긴다. 컨테이너 이름은 운영 `getit-rabbitmq`, 개발 `getit-dev-rabbitmq`다.

```bash
docker exec getit-rabbitmq rabbitmq-plugins enable rabbitmq_shovel
docker exec getit-rabbitmq rabbitmqctl set_parameter shovel notify-dlq-redrive \
  '{"src-protocol":"amqp091","src-uri":"amqp://","src-queue":"notify.dlq","src-delete-after":"queue-length","dest-protocol":"amqp091","dest-uri":"amqp://","dest-exchange":""}'
```

`dest-exchange`는 반드시 `""`(기본 교환기)로 준다. 데드레터된 메시지의 교환기는 `notify.dlx`라서 비우면 그리로 다시 나가 DLQ로 돌아온다. 라우팅 키는 데드레터 때 원래 큐 이름(`x-dead-letter-routing-key`)으로 바뀌어 있어 기본 교환기가 원래 큐로 보낸다. `queue-length`는 시작 시점의 개수만 옮기고 shovel을 스스로 지운다. 2026-12-05 `rabbitmq:4.3-management-alpine`에서 푸시·문자 각 1건이 원래 큐로 가고 DLQ가 비며 shovel이 사라지는 것을 확인했다. 다시 받은 문자는 `sms_send_attempt`가 이미 보낸 것을 거르고, 웹 푸시는 한 번 더 나갈 수 있다(기기 태그로 합쳐진다).

**전송 방식을 `rabbit`에서 `db`로 되돌리기 전에 `notify.push`·`notify.sms`가 비기를 기다린다**(`docker exec getit-rabbitmq rabbitmqctl list_queues name messages`, 쿼럼 큐 통계는 몇 초 늦으므로 한 번 더 본다). 릴레이가 컨펌 뒤 아웃박스 줄을 지운 메시지는 큐에만 있고, `db`에서는 소비자가 뜨지 않는다. 남은 메시지는 사라지지 않지만 `rabbit`으로 되돌릴 때까지 나가지 않는다.

## 설정 스위치와 조건부 빈

SMS(솔라피)와 웹 푸시(VAPID) 둘 다 같은 패턴이다 — 필요한 값이 모두 채워진 환경에서만 발송기 빈이 만들어지고, 없으면 그 채널의 대기줄 자체가 생기지 않는다(발송 시도도 실패 로그도 없다). 계약은 각각 `docs/integrations/solapi-sms-contract.md`, `docs/integrations/web-push-contract.md`다. 필요한 환경 변수 전체 목록은 `backend/.env.example`이 정본이다.

**휴대전화 인증은 예외다.** 제공자는 OCTOMO(MO 방식 — 회원이 대표번호로 문자를 보내고 서버가 조회한다)이고, `GETIT_OCTOMO_API_KEY`가 비어 있으면 `OctomoClient` 빈이 아예 만들어지지 않아 **제공자를 부르는 경로가 전부 `503 PROVIDER_UNAVAILABLE`을 낸다** — 확인(`POST .../check`) 전부와 `channel = PC` 발급(QR 호출)이다. 모바일 발급은 외부 호출이 없어 키가 없어도 201로 성공하지만, 확인이 503이라 인증은 성립하지 못한다. 가입이 인증된 번호를 요구하므로(`ACC-AUTH-001`) 결국 키가 없으면 가입도 막힌다. 조용히 물러나는 대체 구현을 두지 않는 것은 의도다 — 알림에서 물러나는 것은 옳지만 인증에서 물러나는 스텁은 아무나 통과시키는 것과 같다. 계약은 `docs/integrations/octomo-contract.md`다. 솔라피는 이제 알림 발송에만 쓴다.

## 테스트

**돈·로그인을 바꾸는 코드를 고치면 `docs/verification/money-and-login-checks.md`의 그 행도 고친다.** 겹침 테스트는 스레드를 함께 출발시키지 말고 `Contention.collide`를 쓴다 — 다툴 행을 쥔 채 둘이 잠금 앞에 선 것을 DB에서 확인하고 놓으므로 매번 정말로 부딪힌다. `ADMIN` 토큰을 쓰는 테스트는 `TestAdmins.grant`로 그 회원을 DB에서도 관리자로 만든다. 관리자 권한은 토큰만 믿지 않고 요청마다 DB에서 다시 본다(`CurrentAdminReader`).

1,435개 테스트, 130개 클래스, 실패 0건이 이 브랜치의 기준선이다(2026-12-22, 돈·로그인 점검 후). Docker Desktop이 뜬 macOS에서 한 번에 돌리면(`cleanTest test`) 1,336개일 때 3분 31초, CI처럼 세 묶음(`-PtestGroup`)으로 나눠 동시에 돌리면 약 2분 40초가 걸렸고, GitHub Actions ubuntu 러너에서는 develop 기준 6분 13초였다. 통합 테스트는 Testcontainers로 실제 MySQL을 띄운다. `com.getit.chat.*` 메인 소스와 리포 전반의 `StatusResultMatchers.isUnprocessableEntity()`/`JsonNode.asText()` 사용에서 나오는 `compileTestJava` deprecation 경고는 이 브랜치 이전부터 있던 것이며 이 브랜치에서 고치지 않았다.
