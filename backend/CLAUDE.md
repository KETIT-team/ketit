# KETIT 백엔드

Spring Boot 4.1 + JPA/Hibernate + Flyway + MySQL 8.4 + RabbitMQ 4.3, Java 21. 저장소 공통 규칙은 루트 `CLAUDE.md`, Spring 구현 규칙(주입, 직렬화, 엔티티, 잠금, 예외, 테스트)은 `docs/conventions/backend-spring-convention.md`를 따른다.

## 명령어

```bash
cd backend
./gradlew test --tests "com.getit.account.*"   # 일부만
./gradlew cleanTest test                        # 전체
./gradlew test -PtestPackages=chat,notify -PskipSlow   # CI가 PR에서 돌리는 방식
./gradlew perfTest                              # 알림 지연 비교. 수 분 걸린다
./gradlew bootRun                               # backend/.env를 읽는다
```

- 테스트는 Testcontainers로 실제 MySQL과 RabbitMQ를 띄우므로 Docker가 필요하다.
- 로컬 실행은 `docker compose up -d` 뒤 `.env.example`을 `.env`로 복사해서 한다. 설정 이름과 설명은 `.env.example`이 정본이다. `JWT_SECRET`은 각자 만들어 넣어야 기동한다.
- API 문서는 `/swagger-ui.html`에 뜬다. 계약의 정본은 `docs/api/`이고, 저장소 루트에서 `python3 backend/tools/api-diff.py`로 둘을 대조한다.

## 패키지

도메인마다 패키지 하나다. 공통 코드(보안, 오류, 페이지네이션, 멱등성, 시간대)는 `common`, 패키지끼리 서로 부를 때 쓰는 인터페이스는 `contract`에 둔다. 이름만으로 알기 어려운 것은 다음과 같다.

| 패키지 | 맡는 것 |
|---|---|
| `agent` / `matching` | 자동구매 조건 / 조건과 매물을 맞추는 일 |
| `billing` / `payment` | 등록한 카드 / 토스페이먼츠 결제 |
| `purchase` / `order` | 직접 구매 / 결제 뒤의 주문 |
| `settlement` / `finance` | 판매자 정산 / SSAFY 금융망 호출 |

## 데이터베이스 마이그레이션

- **번호는 담당 영역의 구간에서 다음 것을 쓴다.** 계정·결제 V20~V39, 거래·주문 V40~V59, 매물·탐색과 그 밖은 V60 이후다. 구간이 섞여 들어오므로 `out-of-order: true`를 유지한다.
- **적용된 마이그레이션 파일은 주석까지 그대로 둔다.** 체크섬이 달라지면 서버가 뜨지 않는다. 고칠 것은 새 파일로 넣는다.
- 스키마를 바꾸면 `docs/erd/getit-erd.md`와 엔티티를 함께 고친다. `ddl-auto: validate`가 둘이 다르면 기동을 막는다.
- 테스트는 빈 DB에 번호 순서대로 적용한다. 낮은 번호를 나중에 추가할 때는 이미 높은 번호가 적용된 DB에서도 확인한다.

## 트랜잭션

- **상태는 호출자의 트랜잭션 안에서 확정하고, 외부 호출은 그 밖에서 한다.** `afterCommit`도 연결을 쥐고 있으므로 외부 호출을 넣지 않는다. 연결 풀(`DB_POOL_SIZE`)이 이 앱의 동시성 상한이라, 연결을 쥐고 기다리면 서비스 전체가 멈춘다.
- **순서를 정하는 빈과 트랜잭션을 여는 빈을 나눈다.** 같은 빈 안에서 부르면 `@Transactional`이 오류 없이 무시된다. 본보기는 `RefundExecutor`와 `RefundTransactions`다.
- **결제사와 은행의 응답은 확실한 거절 코드일 때만 실패로 적는다**(`TossDeclineCodes`, `SsafyBankTransferGateway.lookupHistory`). 토스는 이미 승인된 결제도 4xx로 알릴 수 있고, 은행 내역에 없다고 이체가 안 나간 것도 아니다. 모르면 `UNKNOWN`으로 둔다. 실패로 적으면 매물이 다시 팔리거나 돈이 두 번 나간다.
- **스케줄러는 항목마다 `REQUIRES_NEW`로 처리한다.** 한 항목의 실패가 나머지를 되돌리지 않는다. 본보기는 `AutoConfirmScheduler`와 `AutoConfirmService`다.
- `@Scheduled`는 `SchedulingConfig`의 `taskScheduler`에서 돈다. 이 빈이 없으면 채팅 브로커의 스레드를 나눠 쓰게 되어, 외부 호출이 느려질 때 알림과 만료 처리가 함께 멈춘다.

## 알림

경로는 `NotificationPublisher` → 아웃박스(`notification_delivery`) → `OutboxRelay` → RabbitMQ → `PushConsumer`·`SmsConsumer`다. 설계는 `docs/superpowers/specs/2026-12-05-notification-mq-design.md`에 있다.

- **`NotificationPublisher`는 호출자의 트랜잭션에 그대로 참여한다.** 여기에 `@Transactional`을 붙이면 거래가 취소돼도 알림이 남는다. 이 안에서 부르는 `NotificationChannel.canSend`는 로컬 조회만 한다.
- **채널은 응답을 기다리는 시간에 상한을 둔다**(연결 3초, 응답 5초).
- **소비자의 prefetch는 1이다.** 미리 받아 둔 메시지에는 우선순위가 듣지 않는다. 푸시는 `getit.notification.push-concurrency`로 늘리고, **문자 소비자는 1개로 둔다.** 둘이면 문자가 이중 과금된다.
- 발송에 실패하면 아웃박스로 되돌려 5분 뒤 다시 보낸다(`DeliveryRescheduler`). 처리 자체에 실패하면 `ConsumerBackoff`가 큐로 돌려보낸다.
- 푸시는 `PushEndpoints`가 허용한 주소로만 보낸다. 구독 주소는 회원이 보내온 값이라, 그대로 믿으면 서버가 내부망을 호출할 수 있다.
- 전송 방식은 `getit.notification.transport`로 고른다. `rabbit`이 기본이고 `db`는 되돌리기용이다. **`db`로 바꾸기 전에 `notify.push`와 `notify.sms`가 비었는지 확인한다.** 큐에 남은 알림은 `rabbit`으로 돌아올 때까지 나가지 않는다.

### 알림 브로커 운영

브로커 상태는 `/actuator/health/notify`에서 본다. 브로커가 죽어도 거래는 계속되므로 루트 health에서는 일부러 뺐다.

**`notify.dlq`에 쌓인 알림을 다시 보낼 때**는 원인을 고쳐 배포한 뒤 한다. 관리 화면에서 볼 때는 **Nack message requeue true**를 고른다. Reject로 보면 배달 횟수가 올라 메시지가 버려질 수 있다.

```bash
docker exec getit-rabbitmq rabbitmq-plugins enable rabbitmq_shovel
docker exec getit-rabbitmq rabbitmqctl set_parameter shovel notify-dlq-redrive \
  '{"src-protocol":"amqp091","src-uri":"amqp://","src-queue":"notify.dlq","src-delete-after":"queue-length","dest-protocol":"amqp091","dest-uri":"amqp://","dest-exchange":""}'
```

`dest-exchange`는 `""`로 준다. 비우면 메시지가 다시 DLQ로 돌아온다.

## 키가 없을 때의 동작

- **알림(솔라피, 웹 푸시)과 챗봇은 조용히 물러난다.** 키가 없으면 그 채널의 발송 줄이 생기지 않고, 챗봇은 문장 전체를 검색어로 쓴다.
- **휴대전화 인증(OCTOMO)은 503을 낸다.** 인증에서 물러나는 대체 구현은 아무나 통과시키는 것과 같다. 키가 없으면 가입도 되지 않으므로 로컬에서는 `deploy/dev-seed/seed.sql`의 계정을 쓴다.

## 운영 제약

**DB 연결 풀이 동시 처리의 상한이다.** 연결을 쥔 채 외부 호출이나 파일 쓰기를 하지 않는다(위 "트랜잭션").

**앱은 지금 한 대에서만 올바르게 동작한다.** 아래를 모두 풀어야 늘릴 수 있다. 순서는 `docs/decisions/0001-production-premise.md`에 있다.

| 한 대에 묶인 것 | 어디 | 필요한 것 |
|---|---|---|
| 아웃박스 조회 | `NotificationDeliveryRepository.findDue` | 잠금(`FOR UPDATE SKIP LOCKED`)이나 리스. 없으면 알림이 중복 발송된다 |
| 채팅 브로커 | `ChatWebSocketConfig` | 외부 STOMP 브로커 |
| 증빙과 채팅 이미지 | `getit.evidence.root`, `app.chat.image-dir` | 오브젝트 스토리지 |
| 요청 횟수 제한 | `LoginAttemptLimit`, `SearchChatRateLimit`, `OcrRateLimit`, `PhoneVerificationService` | 공유 저장소 |
| 정산 이체를 뺀 스케줄러 | `@Scheduled` 작업 | 항목 선점. 본보기는 `SettlementRepository.claimForTransfer`다 |

## 테스트

- 겹침 테스트는 `Contention.collide`를 쓴다. 다툴 행을 쥔 채 둘이 잠금 앞에 선 것을 확인하고 놓으므로 매번 실제로 부딪힌다.
- 관리자 권한은 요청마다 DB에서 다시 본다(`CurrentAdminReader`). `ADMIN` 토큰을 쓰는 테스트는 `TestAdmins.grant`로 DB에서도 관리자로 만든다.
- 실제 대기로 수십 초가 걸리는 테스트에는 `@Tag("slow")`를 붙인다.
