# 알림 발송 MQ 전환 구현 계획

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 알림 발송을 5초 DB 일꾼에서 "아웃박스(`notification_delivery`) → 릴레이 → RabbitMQ → 채널별 소비자"로 바꾼다. 결제 시한이 걸린 수락 알림을 먼저 보내고, 문자는 기록 + 조회 복구로 중복 과금을 좁힌다.

**Architecture:**
- 거래 트랜잭션은 지금처럼 아웃박스에만 쓴다.
- 커밋 직후 이벤트가 릴레이를 깨운다. 릴레이는 우선순위 순으로 20줄을 읽어 채널별 quorum 큐에 발행하고, 브로커 수신 확인 뒤 줄을 지운다.
- 웹 푸시·문자 소비자는 한 건씩 받아 보낸 뒤 ACK한다.
- 재시도는 아웃박스로 되돌린다. 기존 `NotificationDeliveryWorker`는 `getit.notification.transport=db`일 때만 켜는 되돌리기 경로로 남는다.

**Tech Stack:** Java 21, Spring Boot 4.1.1, Spring AMQP(`spring-boot-starter-amqp`), RabbitMQ 4.3+, MySQL 8.4, Flyway, Testcontainers(MySQL·RabbitMQ), JUnit 5, MockRestServiceServer.

**Spec:** `docs/superpowers/specs/2026-12-05-notification-mq-design.md`(이하 "설계"). 각 작업은 설계의 절 번호를 근거로 단다.

## Before Task 1

- PR #1(`fix/S15P21B105-400-load-hardening`)이 develop에 병합돼 있어야 한다. 설계 §10의 선행 조건이다.
- 이 브랜치(`feature/notification-mq`)를 병합된 origin/develop 위로 리베이스한다.
- 확인: `grep -n 'REQUEST_TIMEOUT' backend/src/main/java/com/getit/notify/WebPushSender.java` 결과에 `Duration.ofSeconds(10)`이 있어야 한다.

## Global Constraints

- 전송 방식 설정: `getit.notification.transport` = `db` | `rabbit`. 기본값은 `rabbit`이다(설계 §4.2).
- 릴레이·소비자·DB 일꾼은 모두 `getit.scheduling.enabled=true`일 때만 돈다. 기존 통합 테스트는 이 값을 `false`로 두고 대기줄 줄을 검사하므로, 이 조건이 없으면 릴레이가 줄을 지워 테스트가 깨진다.
- 큐 이름: `notify.push`, `notify.sms`. DLX 교환기는 `notify.dlx`, DLQ는 `notify.dlq`. 셋 다 quorum·durable이다(설계 §7).
- 큐 인자: `x-queue-type=quorum`, `x-overflow=reject-publish`, `x-delivery-limit=3`, `x-dead-letter-exchange=notify.dlx`, `x-dead-letter-strategy=at-least-once`.
- 메시지: `deliveryMode=2`(영속), `messageId`=`delivery_key`, 우선순위는 `priority>0`이면 5, 아니면 0(0을 명시한다).
- 릴레이: 한 번에 20줄, 보조 주기 1초, 수신 확인 대기 10,000ms.
- 소비자: 큐마다 1개, prefetch 1, 수동 ACK.
- 재시도: 일반 실패는 5분 뒤, 최대 5회(5회째 `abandoned_at`). 문자 1069는 1분 뒤, `attempt_count`를 올리지 않고 첫 시도로부터 60분까지.
- 채팅 합치기 창: 3초(설계 §6.5).
- 우선순위 1은 `OFFER_ACCEPTED`의 웹 푸시·문자 줄뿐이다.
- RabbitMQ 이미지는 4.3 이상 태그로 고정한다(예: `rabbitmq:4.3-management-alpine`). 받기 전에 태그가 실제로 있는지 확인한다.
- API(메서드·경로·필드)는 바꾸지 않는다. `python3 backend/tools/api-diff.py`의 "명세 없음"은 0이어야 한다.
- 테스트는 실제 솔라피를 호출하지 않는다. 테스트는 `.env`를 읽지 않는다(기존 규칙).
- 상태 컬럼을 추가하지 않는다. 시각 컬럼으로 표현한다(루트 `CLAUDE.md`).
- 커밋: Conventional Commits, 한국어 설명, 끝에 마침표 없음. Jira 키는 쓰지 않는다. 문서와 구현은 같은 PR에서 고친다.

## Review Focus

1. **브로커 장애 중에도 거래 API는 성공하고, 아웃박스에 줄이 쌓였다가 복구 뒤 나가야 한다.** 테스트: Task 4 `relayKeepsRowsWhenBrokerUnavailable`.
2. **릴레이가 수신 확인 뒤 삭제 전에 죽은 상태에서 소비자가 재시도로 같은 `delivery_key`를 되돌리면 유니크 충돌이 난다.** 이때 충돌로 죽지 말고 기존 줄을 갱신해야 한다. 테스트: Task 5 `rescheduleUpdatesExistingRowWithSameKey`.
3. **채팅 줄이 릴레이로 나간 뒤 같은 방에 새 메시지가 오면, 새 줄이 만들어져 푸시가 한 번 더 나가야 한다.** 갱신할 줄이 없다고 메시지를 버리면 안 된다. 테스트: Task 2 `chatMessageAfterRelayCreatesNewRow`.
4. **문자 줄을 넣은 뒤 회원이 번호 인증을 해제하면, 소비자는 보내지 않고 ACK해야 한다.** 발송 기록도 남기지 않는다. 테스트: Task 8 `skipsWhenPhoneNoLongerVerified`.
5. **문자 이름표를 붙인 제목이 120자를 넘으면 잘려야 하고, 잘린 뒤에도 이름표는 남아야 한다.** 테스트: Task 2 `smsTitlePrefixSurvivesClip`.

---

## File Structure

| 파일 | 책임 | 작업 |
|---|---|---|
| `backend/src/main/resources/db/migration/V84__notification_outbox_mq.sql` | `priority`·`delivery_key` 컬럼, 인덱스 교체, `sms_send_attempt` 표 | 1 |
| `backend/src/main/java/com/getit/notify/NotificationDelivery.java` | 엔터티에 `priority`·`deliveryKey`, `refresh`가 발송 시각을 미루지 않음 | 1, 2 |
| `backend/src/main/java/com/getit/notify/NotificationDeliveryRepository.java` | `findDue` 정렬, `findByDeliveryKey` | 1 |
| `backend/src/main/java/com/getit/notify/NotificationPublisher.java` | 우선순위, `delivery_key`, 채팅 창, 문자 이름표, 커밋 이벤트 | 2 |
| `backend/src/main/java/com/getit/notify/SmsSubjectLabel.java` (신규) | 알림 종류 → 문자 이름표 | 2 |
| `backend/src/main/java/com/getit/notify/NotificationEnqueuedEvent.java` (신규) | 커밋 뒤 릴레이를 깨우는 이벤트 | 2 |
| `backend/src/main/java/com/getit/notify/NotificationTransportProperties.java` (신규) | `getit.notification.*` 설정 | 3 |
| `backend/src/main/java/com/getit/notify/NotificationRabbitConfig.java` (신규) | 큐·교환기 선언, 리스너 컨테이너 팩토리 | 3 |
| `backend/src/main/java/com/getit/notify/NotificationDeliveryWorker.java` | `transport=db`일 때만 | 3 |
| `backend/src/main/java/com/getit/notify/NotificationMessage.java` (신규) | 아웃박스 줄 ↔ AMQP 메시지 변환(헤더 계약) | 4 |
| `backend/src/main/java/com/getit/notify/OutboxRelay.java` (신규) | 아웃박스 → 브로커 | 4 |
| `backend/src/main/java/com/getit/notify/DeliveryRescheduler.java` (신규) | 실패한 메시지를 아웃박스로 되돌리거나 포기 기록 | 5 |
| `backend/src/main/java/com/getit/notify/PushConsumer.java` (신규) | `notify.push` 소비 | 6 |
| `backend/src/main/java/com/getit/account/SmsSender.java`, `SolapiSmsSender.java`, `SmsSenderFallbackConfig.java` | 발송 결과 분류, `customFields`, 목록 조회 | 7 |
| `backend/src/main/java/com/getit/notify/SmsSendAttempt.java`, `SmsSendAttemptRepository.java` (신규) | 문자 발송 기록 | 8 |
| `backend/src/main/java/com/getit/notify/SmsConsumer.java` (신규), `SmsChannel.java` | `notify.sms` 소비, 기록·조회 복구 | 8 |
| `backend/src/test/java/com/getit/TestcontainersConfiguration.java` | 공유 RabbitMQ 컨테이너 | 3 |
| `backend/src/test/java/com/getit/notify/NotificationMqReliabilityTest.java` (신규) | 장애 주입·우선순위·합치기 종단 테스트 | 9 |
| `backend/src/test/java/com/getit/notify/perf/NotificationLatencyComparisonTest.java` (신규) | 전후 재측정(`@Tag("perf")`) | 10 |
| `backend/build.gradle`, `deploy/docker-compose.yml`, `backend/docker-compose.yml`, `backend/.env.example`, `backend/src/main/resources/application.yml` | 의존성·배포·설정 | 3, 10 |
| `docs/...` (설계 §9 표) | 규범·ERD·시퀀스·계약 문서 | 1, 7, 11 |

---

### Task 1: 아웃박스 스키마와 엔터티

근거: 설계 §5. 문서 동기화: ERD §3.31과 새 표 절, 표 목록(같은 커밋).

**Files:**
- Create: `backend/src/main/resources/db/migration/V84__notification_outbox_mq.sql`
- Modify: `backend/src/main/java/com/getit/notify/NotificationDelivery.java`, `NotificationDeliveryRepository.java`
- Modify: `docs/erd/getit-erd.md`(§3.31, 새 절 `sms_send_attempt`, 표 목록)
- Test: `backend/src/test/java/com/getit/notify/NotificationDeliveryEntityTest.java`, `NotificationDeliveryRepositoryTest.java`(신규, Testcontainers MySQL)

**Interfaces:**
- Produces:
  - `NotificationDelivery.create(Long userId, String channel, Long notificationId, String title, String body, String path, String dedupKey, Instant firstAttemptAt, int priority, String deliveryKey)`
  - 기존 8인자 `create(...)`는 `priority=0`, `deliveryKey=UUID.randomUUID().toString()`으로 위임한다.
  - `int getPriority()`, `String getDeliveryKey()`
  - `NotificationDeliveryRepository.findDue(Instant now, int limit)`: 정렬이 `ORDER BY priority DESC, next_attempt_at`
  - `Optional<NotificationDelivery> findByDeliveryKey(String deliveryKey)`

- [ ] **Step 1: 실패하는 테스트 작성**

```java
@Test void findDueOrdersByPriorityThenAttemptTime() {
    // given: 같은 next_attempt_at의 줄 3개(priority 0,1,0)와 더 이른 priority 0 줄 1개
    // then: findDue(now, 10)의 첫 id가 priority 1 줄, 그다음 next_attempt_at 오름차순
}
@Test void deliveryKeyIsUniqueAndBackfilled() {
    // V84 적용 후 기존 줄의 delivery_key가 NULL이 아니고 서로 다르다
    // 같은 delivery_key로 두 번 save하면 DataIntegrityViolationException
}
@Test void abandonedRowsAreNotDue() { /* abandoned_at이 찍힌 줄은 findDue에 없다 */ }
```

- [ ] **Step 2: 실패 확인**
  Run: `cd backend && ./gradlew test --tests 'com.getit.notify.NotificationDeliveryRepositoryTest'`
  Expected: FAIL. 컬럼 `priority` 없음.

- [ ] **Step 3: 마이그레이션 작성**
  - `notification_delivery`에 `priority INT NOT NULL DEFAULT 0`(엔터티 `int`와 맞추려 `TINYINT` 금지)을 더한다.
  - `delivery_key CHAR(36) NULL`을 더하고 → `UPDATE ... SET delivery_key = UUID()` → `NOT NULL`로 바꾼 뒤 `ux_notification_delivery_key`를 만든다.
  - 인덱스 `ix_notification_delivery_due`를 `(abandoned_at, priority, next_attempt_at)`로 교체한다.
  - `sms_send_attempt` 표를 만든다. 컬럼은 설계 §5 표 그대로이고, PK는 `delivery_key`, `fk_sms_send_attempt_user`를 둔다.

- [ ] **Step 4: 엔터티·리포지토리 수정, 테스트 통과**
  Run: 위와 같음. Expected: PASS.

- [ ] **Step 5: ERD 갱신**
  - §3.31에 두 컬럼을 추가하고, 인덱스 이름 변경을 반영한다.
  - 새 절 `sms_send_attempt`를 만든다. 컬럼표, "상태 대신 시각 두 개" 설명, `delivery_key` 키를 적는다.
  - 상단 표 목록에 한 줄 추가한다.

- [ ] **Step 6: 커밋**
  `feat(notify): 아웃박스에 우선순위·발송 키를 두고 문자 발송 기록 표를 만든다`

---

### Task 2: 발행 시점의 우선순위·발송 키·채팅 창·문자 이름표·커밋 이벤트

근거: 설계 §4.1, §6.4, §6.5.

**Files:**
- Create: `backend/src/main/java/com/getit/notify/SmsSubjectLabel.java`, `NotificationEnqueuedEvent.java`
- Modify: `backend/src/main/java/com/getit/notify/NotificationPublisher.java`, `NotificationDelivery.java`(`refresh`)
- Test: `backend/src/test/java/com/getit/notify/NotificationPublishTest.java`, `NotificationPublisherChatTest.java`, `SmsSubjectLabelTest.java`(신규)

**Interfaces:**
- Consumes: Task 1의 10인자 `NotificationDelivery.create`
- Produces:
  - `record NotificationEnqueuedEvent()`: 줄을 하나 이상 넣은 트랜잭션에서 `ApplicationEventPublisher.publishEvent`로 발행한다. 커밋 후 처리는 Task 4가 `@TransactionalEventListener(phase = AFTER_COMMIT, fallbackExecution = true)`로 받는다.
  - `SmsSubjectLabel.prefix(String type, Long refId)`: `Optional<String>`. 예: `Optional.of("[주문 #123] ")`. 표에 없는 종류나 `refId == null`이면 empty.
  - `NotificationTransportProperties.chatCoalesceWindow()`: `Duration`, 기본 `PT3S`(Task 3이 정의한다. 이 작업에서는 생성자 주입으로 쓴다. 순서상 Task 3을 먼저 해도 된다).

- [ ] **Step 1: 실패하는 테스트 작성**

```java
@Test void acceptedOfferRowsGetPriorityOne() { /* notifyPush(.., "OFFER_ACCEPTED", ..) → 줄 priority == 1 */ }
@Test void otherTypesGetPriorityZero() { /* "OFFER_REJECTED" → 0 */ }
@Test void everyRowGetsDistinctDeliveryKey() { /* notify가 만든 WEB_PUSH·SMS 줄의 delivery_key가 서로 다르고 UUID 형식 */ }
@Test void smsRowTitleHasLabelButPushAndInboxDoNot() {
    // notify(user, "PURCHASE_DONE", 123L, "결제가 완료되었습니다", ...) with SMS 켜짐
    // SMS 줄 title == "[주문 #123] 결제가 완료되었습니다"
    // WEB_PUSH 줄·notification 원본 title == "결제가 완료되었습니다"
}
@Test void smsTitlePrefixSurvivesClip() { /* 120자 제목 → SMS 줄 title 길이 ≤ 120, "[주문 #123] "로 시작 */ }
@Test void publishesEnqueuedEventOncePerTransaction() { /* 한 트랜잭션에서 notify 3번 → 커밋 후 이벤트 처리 1번 이상, 롤백 시 0번 */ }
// NotificationPublisherChatTest
@Test void chatRowWaitsCoalesceWindow() { /* 첫 채팅 줄 next_attempt_at == 저장 시각 + 3초(±200ms) */ }
@Test void chatRefreshDoesNotPostponeAttempt() { /* 2초 뒤 갱신해도 next_attempt_at 그대로, 본문은 갱신 */ }
@Test void chatMessageAfterRelayCreatesNewRow() { /* 기존 줄을 지운 뒤 같은 방 메시지 → 새 줄 1개 */ }
// SmsSubjectLabelTest
@Test void labelsByReferencedEntity() {
    assertThat(SmsSubjectLabel.prefix("PURCHASE_DONE", 1L)).contains("[주문 #1] ");
    assertThat(SmsSubjectLabel.prefix("DISPUTE_OPENED", 2L)).contains("[분쟁 #2] ");
    assertThat(SmsSubjectLabel.prefix("AUTO_PURCHASE_COMPENSATED", 3L)).contains("[자동구매 #3] ");
    assertThat(SmsSubjectLabel.prefix("PURCHASE_ABANDONED", 4L)).contains("[매물 #4] ");
    assertThat(SmsSubjectLabel.prefix("LINKED_ACCOUNT_VERIFIED", 5L)).isEmpty();
}
```

- [ ] **Step 2: 실패 확인**
  Run: `./gradlew test --tests 'com.getit.notify.NotificationPublish*' --tests 'com.getit.notify.SmsSubjectLabelTest'`
  Expected: FAIL.

- [ ] **Step 3: 구현**
  - **`SmsSubjectLabel`:** 종류 → 이름표 `Map`을 둔다. 설계 §6.4 표를 시작점으로 삼는다. 그다음 `grep -rn '\.notify(' backend/src/main/java --include=*.java`로 모든 `notify(...)` 호출의 종류와 `refId` 출처를 확인해 표를 완성한다. 종류마다 `refId`가 무엇을 가리키는지 주석 한 줄을 단다.
  - **`NotificationPublisher.notify`:** 문자 채널 줄에만 이름표를 앞에 붙인 뒤 `clip(..., TITLE_MAX)`한다. 이름표를 먼저 붙이고 그다음 자른다.
  - **우선순위:** `pushOnly`와 `notify` 모두 `"OFFER_ACCEPTED".equals(type) ? 1 : 0`이다.
  - **채팅 줄:** `dedupKey != null`이면 첫 저장 시 `next_attempt_at = now + chatCoalesceWindow`다. `NotificationDelivery.refresh`는 `nextAttemptAt` 인자를 없애고 내용만 바꾼다.
  - **커밋 이벤트:** `enqueue`에서 줄을 저장하면 이벤트를 발행한다. 같은 트랜잭션에서 여러 번 발행해도 된다. 릴레이는 깨움을 합친다.

- [ ] **Step 4: 통과 확인**
  Run: Step 2와 같음. Expected: PASS. 기존 `NotificationPublisherChatTest`의 다른 단정도 통과해야 한다.

- [ ] **Step 5: 커밋**
  `feat(notify): 수락 알림 우선순위·발송 키·채팅 합치기 창·문자 이름표를 발행 시점에 정한다`

---

### Task 3: 전송 방식 스위치, RabbitMQ 구성, 테스트 컨테이너

근거: 설계 §4.2, §7.

**Files:**
- Create: `backend/src/main/java/com/getit/notify/NotificationTransportProperties.java`, `NotificationRabbitConfig.java`
- Modify: `backend/build.gradle`, `backend/src/main/resources/application.yml`, `NotificationDeliveryWorker.java`
- Modify: `backend/src/test/java/com/getit/TestcontainersConfiguration.java`
- Modify: `deploy/docker-compose.yml`, `backend/docker-compose.yml`, `backend/.env.example`
- Test: `backend/src/test/java/com/getit/notify/NotificationRabbitConfigTest.java`(신규)

**Interfaces:**
- Produces:
  - `@ConfigurationProperties("getit.notification") record NotificationTransportProperties(Transport transport, int relayBatch, Duration relayTick, Duration chatCoalesceWindow, Duration confirmTimeout)`
  - 기본값: `RABBIT`, `20`, `PT1S`, `PT3S`, `PT10S`
  - `enum Transport { DB, RABBIT }`
  - 큐 이름 상수: `NotificationRabbitConfig.PUSH_QUEUE = "notify.push"`, `SMS_QUEUE = "notify.sms"`, `DLX = "notify.dlx"`, `DLQ = "notify.dlq"`
  - 리스너 컨테이너 팩토리 빈 이름 `notifyListenerFactory`: 수동 ACK, prefetch 1, 동시성 1, `autoStartup`은 `getit.scheduling.enabled`를 따른다.

- [ ] **Step 1: 실패하는 테스트 작성**

```java
@Test void declaresQuorumQueuesWithDlq() {
    // RabbitAdmin 또는 RabbitMQ 관리 API로 notify.push·notify.sms의 인자를 읽어
    // x-queue-type=quorum, x-overflow=reject-publish, x-delivery-limit=3,
    // x-dead-letter-exchange=notify.dlx, x-dead-letter-strategy=at-least-once 단정
    // notify.dlq가 quorum이고 notify.dlx에 라우팅 키 notify.push·notify.sms로 바인딩됨
}
@Test void dbWorkerOnlyWhenTransportDb() {
    // ApplicationContextRunner: transport=db, scheduling.enabled=true → NotificationDeliveryWorker 있음
    // transport=rabbit → 없음
    // scheduling.enabled=false → 둘 다 없음
}
```

- [ ] **Step 2: 실패 확인**
  Run: `./gradlew test --tests 'com.getit.notify.NotificationRabbitConfigTest'`
  Expected: FAIL.

- [ ] **Step 3: 구현**
  - **의존성:**
    - `implementation 'org.springframework.boot:spring-boot-starter-amqp'`
    - 테스트: `testImplementation 'org.testcontainers:testcontainers-rabbitmq'`. Boot 4의 AMQP 테스트 스타터가 있으면 기존 `*-test` 스타터 관례를 따른다.
    - 버전은 Boot BOM이 정한다.
  - **`application.yml`:**
    - `spring.rabbitmq.host/port/username/password`(환경 변수)
    - `spring.rabbitmq.publisher-confirm-type: simple`
    - `getit.notification.*` 기본값
  - **`TestcontainersConfiguration`:**
    - MySQL과 같은 방식으로 정적 공유 `RabbitMQContainer`(4.3+ 이미지)를 둔다.
    - 접속 정보는 Boot 4의 `RabbitConnectionDetails` 빈으로 넘긴다. 정확한 패키지는 빌드로 확인한다. 기존 `JdbcConnectionDetails`가 `org.springframework.boot.jdbc.autoconfigure`에 있으므로 같은 모듈 규칙을 따른다.
  - **`NotificationDeliveryWorker`:** 기존 조건에 `@ConditionalOnProperty(name = "getit.notification.transport", havingValue = "db")`를 더한다.
  - **compose:**
    - `deploy/docker-compose.yml`과 `backend/docker-compose.yml`에 `rabbitmq` 서비스를 추가한다. 이미지 태그는 고정하고, 볼륨 `rabbitmq-data`, 메모리 상한, 관리 포트 `127.0.0.1:15672`만 연다.
    - `backend` 서비스는 `depends_on: rabbitmq`(healthy).
  - **`.env.example`:** `SPRING_RABBITMQ_HOST`, `_PORT`, `_USERNAME`, `_PASSWORD`. 주석에 큐 이름 규칙을 적는다.

- [ ] **Step 4: 통과 확인, 전체 테스트**
  Run: `./gradlew --no-daemon cleanTest test`
  Expected: 기존 테스트 전부 통과. 공유 RabbitMQ 컨테이너로 시간이 수 초 늘어나는 것은 정상이다.

- [ ] **Step 5: 커밋**
  `feat(notify): 전송 방식 스위치와 RabbitMQ 큐·DLQ 구성을 둔다`

---

### Task 4: 아웃박스 릴레이

근거: 설계 §6.1.

**Files:**
- Create: `backend/src/main/java/com/getit/notify/NotificationMessage.java`, `OutboxRelay.java`
- Test: `backend/src/test/java/com/getit/notify/OutboxRelayTest.java`(Testcontainers), `NotificationMessageTest.java`(단위)

**Interfaces:**
- Consumes: Task 1 `findDue`·`getPriority`·`getDeliveryKey`, Task 2 `NotificationEnqueuedEvent`, Task 3 `NotificationTransportProperties`·큐 상수
- Produces:
  - `record NotificationMessage(Long deliveryId, String deliveryKey, Long userId, String channel, Long notificationId, String title, String body, String path, int attemptCount)`
    - `static NotificationMessage from(NotificationDelivery row)`
    - `Message toAmqp(int amqpPriority)`
    - `static NotificationMessage fromAmqp(Message message)`
    - 헤더 키: `deliveryId`, `deliveryKey`, `userId`, `channel`, `notificationId`, `path`, `attemptCount`
    - 본문은 UTF-8 JSON `{title, body}`이다. 한글 헤더 인코딩 문제를 피하려고 제목·본문은 본문에 둔다.
  - `OutboxRelay`
    - `@TransactionalEventListener(phase = AFTER_COMMIT, fallbackExecution = true) void onEnqueued(NotificationEnqueuedEvent e)`
    - `@Scheduled(fixedDelayString = "${getit.notification.relay-tick:PT1S}") void tick()`
    - `int relayOnce()`: 반환값은 발행·삭제한 줄 수
    - 깨움과 주기는 단일 스레드 실행기에 넘기고, 이미 대기 중인 실행이 있으면 합친다.
  - 채널 → 큐 라우팅: `WEB_PUSH` → `notify.push`, `SMS` → `notify.sms`
  - 조건: `transport=rabbit` 그리고 `getit.scheduling.enabled=true`

- [ ] **Step 1: 실패하는 테스트 작성**

```java
@Test void publishesThenDeletesAfterConfirm() { /* 줄 3개 → relayOnce()==3, 큐에 3건, 아웃박스 0건, 헤더 deliveryKey==줄 키 */ }
@Test void publishesHighPriorityFirst() { /* priority 0 줄 25개 + 1 줄 1개 → 첫 발행 메시지가 priority 5 */ }
@Test void wakesOnCommitWithoutTick() { /* relay-tick=PT1H, 트랜잭션에서 notify 커밋 → 1초 안에 큐에 도착 */ }
@Test void relayKeepsRowsWhenBrokerUnavailable() {
    // RabbitOperations 목이 AmqpConnectException → relayOnce()는 예외를 밖으로 던지지 않고 0을 반환, 줄 그대로
}
@Test void keepsRowsWhenConfirmFails() { /* waitForConfirmsOrDie가 AmqpTimeoutException → 줄 삭제 0건 */ }
@Test void skipsAbandonedRows() { /* abandoned_at 줄은 발행하지 않는다 */ }
// NotificationMessageTest
@Test void roundTripsKoreanTitleAndNulls() { /* from(row)→toAmqp→fromAmqp 왕복이 같은 값, notificationId·path null 유지 */ }
```

- [ ] **Step 2: 실패 확인**
  Run: `./gradlew test --tests 'com.getit.notify.OutboxRelayTest' --tests 'com.getit.notify.NotificationMessageTest'`
  Expected: FAIL.

- [ ] **Step 3: 구현**
  - 발행은 `RabbitTemplate.invoke(ops -> { 각 줄 send; ops.waitForConfirmsOrDie(confirmTimeout); return ...; })`로 한다(Spring AMQP scoped operations).
  - 확인을 받은 뒤 `deleteAllByIdInBatch(ids)`를 호출한다.
  - `AmqpException`은 잡아서 경고 로그를 남기고 줄을 그대로 둔다.

- [ ] **Step 4: 통과 확인**
  Run: Step 2와 같음. Expected: PASS.

- [ ] **Step 5: 커밋**
  `feat(notify): 아웃박스 줄을 커밋 직후 RabbitMQ로 옮기고 수신 확인 뒤 지우는 릴레이를 둔다`

---

### Task 5: 실패한 메시지를 아웃박스로 되돌리기

근거: 설계 §6.2(재시도 행), §6.3(1069·확정 거절).

**Files:**
- Create: `backend/src/main/java/com/getit/notify/DeliveryRescheduler.java`
- Test: `backend/src/test/java/com/getit/notify/DeliveryReschedulerTest.java`(Testcontainers MySQL)

**Interfaces:**
- Consumes: Task 1 `findByDeliveryKey`, Task 4 `NotificationMessage`
- Produces:
  - `void retryLater(NotificationMessage m)`: `attempt_count = m.attemptCount()+1`, `next_attempt_at = now + 5분`. 결과가 5 이상이면 `abandoned_at = now`.
  - `void rateLimited(NotificationMessage m)`: `attempt_count`는 그대로 두고 `next_attempt_at = now + 1분`으로 미룬다. 포기 판정(첫 시도로부터 60분)은 호출자인 Task 8이 하고, 그때는 `abandon`을 부른다.
  - `void abandon(NotificationMessage m)`: 줄을 `abandoned_at = now`로 저장한다(확정 거절).
  - 세 메서드 모두 같은 `delivery_key`의 줄이 이미 있으면 그 줄을 갱신하고, 없으면 새로 만든다(upsert). 각자 자기 트랜잭션(`REQUIRES_NEW`)에서 돈다.

- [ ] **Step 1: 실패하는 테스트 작성**

```java
@Test void retryLaterRecreatesRowWithSameKey() { /* 줄 없음 → 새 줄, delivery_key 같음, attempt_count 1, next_attempt_at≈now+5m */ }
@Test void fifthFailureAbandons() { /* attemptCount=4 메시지 → abandoned_at not null */ }
@Test void rescheduleUpdatesExistingRowWithSameKey() { /* 같은 키 줄이 남아 있으면 예외 없이 갱신, 줄 1개 */ }
@Test void abandonKeepsRowForManualRevival() { /* abandon → 줄 남음, abandoned_at not null, findDue에 없음 */ }
@Test void rateLimitedPostponesOneMinuteWithoutCountingAttempt() { /* attempt_count 그대로, next_attempt_at≈now+1m */ }
```

- [ ] **Step 2: 실패 확인 → Step 3: 구현 → Step 4: 통과 확인**
  Run: `./gradlew test --tests 'com.getit.notify.DeliveryReschedulerTest'`

- [ ] **Step 5: 커밋**
  `feat(notify): 실패한 발송을 같은 발송 키로 아웃박스에 되돌린다`

> 1069 상한은 "첫 시도(`sms_send_attempt.started_at`)로부터 60분"이다. 실패한 메시지는 아웃박스로 돌아갔다가 릴레이가 새로 발행하므로, 메시지 헤더에 실은 횟수는 이어지지 않는다. 그래서 횟수가 아니라 시간으로 판정한다(설계 §6.3도 같이 고쳤다).

---

### Task 6: 웹 푸시 소비자

근거: 설계 §6.2.

**Files:**
- Create: `backend/src/main/java/com/getit/notify/PushConsumer.java`
- Test: `backend/src/test/java/com/getit/notify/PushConsumerTest.java`(Testcontainers MySQL+RabbitMQ, `WebPushSender` 목)

**Interfaces:**
- Consumes: Task 4 `NotificationMessage.fromAmqp`, Task 5 `retryLater`, 기존 `WebPushChannel.canSend/send`, Task 3 `notifyListenerFactory`
- Produces: `@RabbitListener(queues = PUSH_QUEUE, containerFactory = "notifyListenerFactory") void onMessage(Message message, Channel channel)`

- [ ] **Step 1: 실패하는 테스트 작성**

```java
@Test void sendsThenAcks() { /* 메시지 1건 → sender 1회 호출, 큐·미확인 0 */ }
@Test void dropsWhenCannotSend() { /* 구독 없음 → sender 0회, ACK */ }
@Test void transientFailureReturnsToOutbox() { /* sender 503 → 아웃박스 줄 1개(같은 키, attempt 1), ACK */ }
@Test void goneSubscriptionDeletedAndAcked() { /* sender 410 → push_subscription 삭제(ACC-PUSH-002), ACK */ }
@Test void mappingErrorGoesToDlqAfterLimit() { /* 헤더가 깨진 메시지 → reject(requeue) 3회 뒤 notify.dlq에 1건 */ }
```

- [ ] **Step 2–4:** 실패 확인 → 구현 → 통과.
  - `channel.send` 안의 `RuntimeException`은 `retryLater` 뒤 ACK한다.
  - 메시지 변환이나 DB 오류처럼 발송 밖에서 난 예외는 `basicReject(tag, true)`한다.
  Run: `./gradlew test --tests 'com.getit.notify.PushConsumerTest'`

- [ ] **Step 5: 커밋**
  `feat(notify): 웹 푸시 큐 소비자를 두고 실패는 아웃박스로 되돌린다`

---

### Task 7: 솔라피 발송 결과 분류, `customFields`, 목록 조회

근거: 설계 §6.3. 문서 동기화: `docs/integrations/solapi-sms-contract.md`(같은 커밋).

**Files:**
- Modify: `backend/src/main/java/com/getit/account/SmsSender.java`, `SolapiSmsSender.java`, `SmsSenderFallbackConfig.java`
- Create: `backend/src/main/java/com/getit/account/SmsSendResult.java`
- Modify: `docs/integrations/solapi-sms-contract.md`
- Test: `backend/src/test/java/com/getit/account/SolapiSmsSenderTest.java`(MockRestServiceServer)

**Interfaces:**
- Produces:
  - `sealed interface SmsSendResult permits Accepted, RateLimited, Rejected`
    - `record Accepted(String messageId)`
    - `record RateLimited()`
    - `record Rejected(String statusCode, String statusMessage)`
  - `SmsSender`
    - `SmsSendResult send(String phoneNumber, String text, String deliveryKey)`: HTTP 수준 실패(연결·시간초과·5xx)는 `RuntimeException`
    - `Optional<String> findAccepted(String phoneNumber, Instant since, String deliveryKey)`: `GET /messages/v4/list?to=&startDate=`에서 `customFields.deliveryKey`가 같은 메시지의 `messageId`
  - 분류 규칙: `statusCode == "2000"` → `Accepted`, `"1069"` → `RateLimited`, 그 밖의 statusCode → `Rejected`. 계약 문서의 "확정 거절은 재시도하지 않는다"를 따른다.
  - 대체(로깅) 발송기: `send`는 `Accepted("logged-" + deliveryKey)`, `findAccepted`는 empty

- [ ] **Step 1: 실패하는 테스트 작성**

```java
@Test void sendsCustomFieldsDeliveryKey() { /* 요청 JSON의 message.customFields.deliveryKey == 키 */ }
@Test void classifiesAccepted() { /* {"statusCode":"2000","messageId":"M1"} → Accepted("M1") */ }
@Test void classifiesRateLimited() { /* "1069" → RateLimited */ }
@Test void classifiesOtherStatusAsRejected() { /* "3059" → Rejected("3059", ...) */ }
@Test void throwsOnServerError() { /* HTTP 503 → RuntimeException */ }
@Test void findAcceptedMatchesCustomField() {
    // GET /messages/v4/list?to=010..&startDate=... 응답 messageList 2건 중 customFields.deliveryKey 일치하는 1건의 messageId
}
@Test void findAcceptedEmptyWhenNoMatch() { /* 일치 없음 → Optional.empty() */ }
```

- [ ] **Step 2–4:** 실패 확인 → 구현 → 통과.
  - 서명은 기존 `SolapiSignature`를 쓴다.
  - `startDate`는 ISO 8601 UTC다.
  - 로그에 본문·번호 전체를 남기지 않는다(기존 규칙).
  Run: `./gradlew test --tests 'com.getit.account.SolapiSmsSender*'`

- [ ] **Step 5: 계약 문서 갱신**
  - 멱등키가 없다. 출처는 공식 공지·업데이트 노트(2026-09)다.
  - `customFields`가 발송 응답·목록 조회에 돌아온다. 2026-12-05 실측 1통, 반영 0.2~0.7초였다.
  - 1069 동작과 계정 설정 범위(1~60분, 1~1,000건)를 적는다.
  - 확정 거절은 재시도하지 않는다.
  - 단가는 SMS 18원, LMS 45원이다.

- [ ] **Step 6: 커밋**
  `feat(account): 솔라피 발송 결과를 접수·제한·거절로 나누고 발송 키로 접수 여부를 조회한다`

---

### Task 8: 문자 소비자와 발송 기록

근거: 설계 §6.3.

**Files:**
- Create: `backend/src/main/java/com/getit/notify/SmsSendAttempt.java`, `SmsSendAttemptRepository.java`, `SmsConsumer.java`
- Modify: `backend/src/main/java/com/getit/notify/SmsChannel.java`
- Test: `backend/src/test/java/com/getit/notify/SmsConsumerTest.java`(Testcontainers, 가짜 `SmsSender`)

**Interfaces:**
- Consumes: Task 5 `retryLater`·`rateLimited`·`abandon`, Task 7 `SmsSender`·`SmsSendResult`, Task 4 `NotificationMessage`, Task 3 `notifyListenerFactory`
- Produces:
  - `SmsChannel`
    - `Optional<String> verifiedPhoneNumber(Long userId)`: 공개
    - `String text(String title, String body, String path)`: 공개, 지금 형식 그대로
    - `send(Long, NotificationDelivery)`는 `db` 전송 방식용으로 유지한다. `Accepted`가 아니면 지금처럼 예외를 던진다.
  - `SmsConsumer`: `@RabbitListener(queues = SMS_QUEUE, containerFactory = "notifyListenerFactory") void onMessage(Message, Channel)`
  - 가짜 발송기 `FakeSmsSender`(테스트 소스)
    - 다음 응답을 큐로 지정한다(`Accepted`·`RateLimited`·`Rejected`·예외).
    - "접수됐지만 응답 유실"을 흉내 낸다. 접수 기록을 남긴 뒤 예외를 던진다.
    - `findAccepted`는 그 기록에서 찾는다.

- [ ] **Step 1: 실패하는 테스트 작성**

```java
@Test void normalSendRecordsCompletion() { /* Accepted("M1") → attempt completed_at not null, provider_message_id "M1", 발송 1회 */ }
@Test void completedAttemptIsNotResent() { /* completed 기록 있는 키 재수신 → 발송 0회, ACK */ }
@Test void startedButAcceptedIsRecoveredByLookup() { /* started만 있고 가짜 솔라피에 접수 기록 있음 → 발송 0회, completed 기록 */ }
@Test void startedButUnknownIsResent() { /* started만 있고 접수 기록 없음 → 발송 1회(누락보다 중복) */ }
@Test void lookupFailureFallsBackToResend() { /* findAccepted가 예외 → 발송 1회 */ }
@Test void lostResponseThenRedeliveryDoesNotDoubleCharge() {
    // 1차: 가짜가 접수 후 예외(응답 유실) → retryLater로 아웃박스 복귀
    // 2차 처리: started 있음 → 조회로 찾음 → 발송 0회. 총 접수 1건
}
@Test void rateLimitedPostponesWithoutAttempt() { /* RateLimited → 아웃박스 next_attempt_at≈now+1m, attempt_count 그대로 */ }
@Test void rateLimitedGivesUpAfterSixtyMinutes() { /* started_at이 61분 전 + RateLimited → abandoned_at */ }
@Test void rejectedIsAbandonedWithoutRetry() { /* Rejected → abandoned_at, 재발송 없음 */ }
@Test void transportFailureRetriesFiveMinutes() { /* RuntimeException(접수 없음) → attempt 1, 5분 뒤 */ }
@Test void skipsWhenPhoneNoLongerVerified() { /* 인증 번호 없음 → 발송 0회, attempt 기록 없음, ACK */ }
```

- [ ] **Step 2–4:** 실패 확인 → 구현 → 통과.
  - 흐름은 설계 §6.3의 1·2·3 그대로다.
  - `started_at`은 솔라피 호출 전에 자기 트랜잭션으로 커밋한다.
  - 조회 시작 시각은 `started_at - 1분`이다.
  Run: `./gradlew test --tests 'com.getit.notify.SmsConsumerTest'`

- [ ] **Step 5: 커밋**
  `feat(notify): 문자 큐 소비자를 두고 시작 기록과 솔라피 조회로 중복 과금을 막는다`

---

### Task 9: 종단 신뢰성 테스트(장애 주입·우선순위·합치기)

근거: 설계 §8. 원형은 리포 밖 `ketit-notification-baseline/reliable-mq/src/ReliableFaultTest.java`다.

**Files:**
- Create: `backend/src/test/java/com/getit/notify/NotificationMqReliabilityTest.java`
- Test: 같은 파일

**Interfaces:**
- Consumes: Task 2–8 전부. `getit.scheduling.enabled=true`, `transport=rabbit`으로 띄운다.

- [ ] **Step 1: 테스트 작성** (구현은 이미 있으므로 실패하면 결함이다)

| 테스트 | 장애 주입 방법(권장) | 단정 |
|---|---|---|
| `acceptedNotificationBeatsRejections` | 없음. 제안 301개 매물을 API로 수락한다 | `OFFER_ACCEPTED` 수신자의 푸시가 거절 300건 중 어느 것보다 먼저 발송된다 |
| `chatBurstCoalescesToOnePush` | 없음. 3초 안에 같은 방 메시지 20통 | 푸시 1건 |
| `relayCrashAfterConfirmDuplicatesOnlyThatBatch` | `NotificationDeliveryRepository.deleteAllByIdInBatch`를 스파이로 1회 예외 | 100건 중 유실 0, 중복 ≤ 20 |
| `consumerCrashAfterSendDuplicatesOne` | 소비자 발송 직후 연결 팩토리 `resetConnection()`을 1회 호출. ACK 전에 연결이 끊긴다 | 유실 0, 중복 ≤ 1 |
| `poisonMessageEndsInDlq` | 헤더가 깨진 메시지를 직접 발행 | `notify.dlq` 1건, 나머지 99건 발송 |
| `brokerRestartKeepsQueuedMessages` | 소비자 정지 상태에서 100건 발행 → `rabbitmqctl stop_app/start_app` → 소비자 시작 | 유실 0 |
| `tradeSucceedsWhileBrokerDown` | 브로커 정지 상태에서 가격제안 수락 API | HTTP 200, 아웃박스 줄 쌓임. 브로커 복구 뒤 1분 안에 모두 발송 |

- 주입 방법은 권장안이다. 동작이 같으면 빌더가 바꿔도 된다.
- 단정 값은 바꾸지 않는다.

- [ ] **Step 2: 실행**
  Run: `./gradlew test --tests 'com.getit.notify.NotificationMqReliabilityTest'`
  Expected: PASS. 실패하면 해당 작업으로 돌아가 고친다.

- [ ] **Step 3: 커밋**
  `test(notify): 아웃박스·RabbitMQ 경로의 장애 주입·우선순위·합치기를 종단으로 검증한다`

---

### Task 10: 전후 재측정 하네스

근거: 설계 §8 "전후 재측정".

**Files:**
- Create: `backend/src/test/java/com/getit/notify/perf/NotificationLatencyComparisonTest.java`, `backend/src/test/resources/perf/latency-samples-ms.txt`
- Modify: `backend/build.gradle`
  - 기본 `test` 태스크에서 `perf` 태그를 제외한다.
  - `perfTest` 태스크를 추가한다.

**Interfaces:**
- 리포 밖 `accept-compare/src/AcceptedOrderCompareBase.java`의 장면(control·same·cross·mid)과 단정(회원별 1회, 잔여 0)을 옮긴다.
- 실측 표본은 리포 밖 `push-latency/latency-samples-ms.txt`를 복사한다.
- 전송 방식을 `db`와 `rabbit` 두 하위 클래스로 돌린다.

- [ ] **Step 1: 하네스 작성**
  - 결과는 `build/perf/notification-latency-<transport>.csv`에 쓴다.
  - 수락 알림 대기(초)를 표로 출력한다.

- [ ] **Step 2: 실행**
  Run: `./gradlew perfTest`
  Expected: `rabbit`의 수락 알림 대기(same·cross·mid)가 1초 미만, `db`는 수십 초. 수치는 PR 본문에 적는다.
  Run: `./gradlew test`
  Expected: perf 테스트는 돌지 않는다.

- [ ] **Step 3: 커밋**
  `test(notify): DB·RabbitMQ 전송 방식의 수락 알림 지연을 같은 코드로 다시 잰다`

---

### Task 11: 규범 문서·지침 정리와 최종 확인

근거: 설계 §9.

**Files:**
- Modify:
  - `docs/requirements/automatic-purchase-requirements.md`(`AP-NOTIFY-001` 문장과 `AC-AP-NOTIFY-001` 행)
  - `docs/requirements/account-requirements.md`(인용부)
  - `docs/sequences/automatic-purchase-sequences.md`(알림 시퀀스)
  - `docs/superpowers/specs/2026-09-09-web-push-notifications-design.md`(§2.1·§5.2 머리 표시)
  - `backend/CLAUDE.md`, 루트 `CLAUDE.md`

- [ ] **Step 1: 문서 수정**
  - **`AP-NOTIFY-001`:** "발송은 트랜잭션 밖에서 스케줄러가 수행한다"를 "발송은 커밋 뒤 아웃박스 릴레이가 메시지 브로커로 옮기고 소비자가 수행한다"로 바꾼다. 원자성 문장은 그대로 둔다. `AC-` 행의 기대 결과도 같은 뜻으로 고친다. 인용처는 `grep -rn 'AP-NOTIFY-001' docs/`로 찾는다.
  - **시퀀스:** 커밋 → 릴레이 → 브로커 → 소비자 경계와, 재시도가 아웃박스로 돌아오는 화살표를 그린다.
  - **2026-09-09 설계:** §2.1과 §5.2 제목 아래에 "2026-12-05 `2026-12-05-notification-mq-design.md`로 대체" 한 줄을 넣는다.
  - **`backend/CLAUDE.md`:** 테스트가 RabbitMQ 컨테이너도 띄운다는 것, `perfTest` 실행법, 전송 방식 스위치를 적는다.
  - **루트 `CLAUDE.md`:** 배포 구성에 `rabbitmq`를 추가한다.

- [ ] **Step 2: 문서 검증**
  Run: 루트 `CLAUDE.md` "문서 검증"의 네 명령
  Expected:
  - 매니페스트 ↔ 인수조건 `mismatch=0 dup=0`
  - 경로 중복 없음
  - 금지어 없음
  - `api-diff.py`의 "명세 없음" 0

- [ ] **Step 3: 전체 테스트**
  Run: `cd backend && ./gradlew --no-daemon cleanTest test`
  Expected: 실패 0. 통과 수와 시간을 PR 본문에 적는다.

- [ ] **Step 4: 커밋**
  `docs(notify): 알림 발송 규범·시퀀스·지침을 아웃박스 릴레이와 RabbitMQ 기준으로 고친다`

---

## 배포 전 수동 확인 (코드 작업 아님)

1. 솔라피 콘솔 "조직 관리"에서 동일 수신번호 반복 발송 제한 설정을 확인하고 PR에 적는다.
2. 실제 솔라피로 SMS를 보낸다(포인트 약 90원). 2026-12-05 기준 잔액은 201원이다.
   - 정상 1통: `customFields` 왕복 확인
   - 같은 번호 연속 4통: 1069 응답 형태 확인. 신규 계정 기본값 기준이다.
3. 결과가 Task 7의 분류 가정과 다르면, 계약 문서와 분류 코드를 고치는 후속 작업을 연다.
