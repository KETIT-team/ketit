# GETIT 백엔드

Spring Boot 4.1.1 + JPA/Hibernate + Flyway + MySQL 8.4, Java 21. 리포 전체 공통 규칙(요구사항 ID·상태 어휘·HTTP 오류 규약·문서 검증·브랜치·커밋)은 루트 `CLAUDE.md`에 있다. Spring 구현 세부 규칙(의존성 주입, JSON 직렬화, 엔티티 매핑, 트랜잭션 원칙, 테스트 전략)은 `docs/conventions/backend-spring-convention.md`가 정본이며 여기서 다시 옮겨 적지 않는다.

## 명령어

**테스트는 배포 서버 `j15b105`에서 돈다.** 로컬 WSL 셸이 docker 그룹 자격을 얻지 못하는 환경이 있어(`newgrp`/`sg` 없음) Testcontainers가 뜨지 않기 때문이다. JDK나 Docker가 갖춰진 환경이라면 `./gradlew test`를 로컬에서 돌려도 되지만, **기준선 숫자는 배포 서버에서 잰 값이다.**

**푸시하면 Jenkins도 같은 것을 돌린다**(`Jenkinsfile`의 `백엔드 테스트` 단계 — `cleanTest test bootJar`, 모든 브랜치). 실패하면 배포가 멈추고 재시도는 없다. 그래도 아래 수동 실행은 남는다 — MR을 올리기 전에 자기 브랜치에서 확인하려면 CI를 기다릴 이유가 없고, 특정 테스트만 돌릴 수 있다.

리포에 체크인된 실행 스크립트는 없다(`.superpowers/`는 `.gitignore` 대상이라 그 안의 헬퍼는 각자의 작업 디렉터리에만 있다). 명령은 이 형태다.

```bash
rsync -az --delete -e "ssh -i ~/J15B105T.pem" --exclude build --exclude .gradle \
  backend/ ubuntu@j15b105.p.ssafy.io:~/rtest/backend/
ssh -i ~/J15B105T.pem ubuntu@j15b105.p.ssafy.io "sudo docker run --rm --network host \
  -v /var/run/docker.sock:/var/run/docker.sock -v getit-gradle-cache:/root/.gradle \
  -v \$HOME/rtest/backend:/w -w /w eclipse-temurin:21-jdk ./gradlew --no-daemon cleanTest test"
```

`--network host`는 서버 방화벽이 막는 Testcontainers Ryuk 연결에 필요하다. 특정 태스크만 돌리려면 마지막 gradle 인자만 바꾼다(예: `test --tests "com.getit.account.*"`).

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

**호출자의 트랜잭션 안에서 상태를 확정하고, 외부 호출은 그 트랜잭션 밖에서 한다.** 스케줄러·워커가 그 바깥 호출을 담당하며, 항목마다 자기 트랜잭션을 `@Transactional(propagation = Propagation.REQUIRES_NEW)`로 강제한다 — 한 항목의 실패가 나머지를 되돌리지 못하게 하려는 것이고, 그 전제가 애너테이션이 아니라 호출자의 관례에만 있으면 나중에 트랜잭션 안에서 부르는 호출이 생겨도 조용히 깨진다. `AutoConfirmScheduler`/`AutoConfirmService`가 그 모양이다. 항목마다 외부를 부르는 일은 한 번 더 나눈다 — 아래 알림처럼 부르는 빈은 트랜잭션을 열지 않고, 결과를 적는 빈만 연다.

알림이 그 대표 사례다(`AP-NOTIFY-001`, `com.getit.notify` 패키지).

1. 결과 확정 트랜잭션 안에서 `NotificationPublisher`(계약은 `com.getit.contract.NotificationService`)를 호출한다. `@Transactional`을 붙이지 않는다 — 호출자의 트랜잭션에 그대로 얹혀야 롤백이 알림까지 되돌린다. `notification` 행 하나와, 그 순간 회원이 켠 채널 수만큼의 `notification_delivery` 행을 같은 트랜잭션에 커밋한다(`NotificationChannel.canSend`는 이 트랜잭션 안에서 불리므로 로컬 조회만 해야 한다 — 외부 호출·무거운 조회를 넣으면 결제·주문 확정이 알림 판정 때문에 실패할 수 있다).
2. `NotificationDeliveryWorker`가 `getit.scheduling.notification-delivery-interval`(기본 5초)마다 만기 항목을 훑어 `NotificationDeliveryService.deliver`에 넘긴다. 채널 발송은 여기서, 트랜잭션 밖에서 일어나고 결과만 `NotificationDeliveryTransactions`(`REQUIRES_NEW`)가 적는다. 한 줄씩 차례로 보내므로 **채널 구현은 응답 대기에 상한을 둔다**(푸시·문자 모두 연결 3초, 응답 5초). 보내는 사이 같은 채팅방의 새 메시지로 바뀐 줄은 지우지 않는다.
3. 실패하면 5분 뒤 재시도, 5회째에 `abandoned_at`을 남기고 포기한다(행은 지우지 않는다 — 알림함 원본은 남아 있다). 웹 푸시가 404·410을 주면 그 `push_subscription`을 지운다. 푸시는 `PushEndpoints`가 아는 푸시 서비스로만 나간다 — 구독 주소는 회원이 보내온 값이다.

토스페이먼츠(카드결제·환불)는 `Idempotency-Key`가 진짜 멱등성을 보장하므로 재시도마다 같은 `provider_idempotency_key`만 재사용하면 된다. SSAFY 금융망(정산·1원 인증)은 이 보장이 없어 `financial_operation` 마커(`PREPARED→STARTED`)를 커밋하고 조회 기반으로 복구한다 — 두 제공자의 마커 규약이 다르다는 점은 루트 `CLAUDE.md`가 이미 적었다.

**같은 빈 안에서 자기 `@Transactional` 메서드를 부르면 경계가 사라진다.** 프록시를 거치지 않기 때문이고, 오류도 나지 않는다. 그래서 순서를 정하는 빈과 트랜잭션을 여는 빈을 나눈다 — `RefundExecutor`/`RefundTransactions`, `SettlementExecutor`/`SettlementTransactions`, `ApprovalCompensationService`/`ApprovalCompensationTransactions`, `NotificationDeliveryService`/`NotificationDeliveryTransactions`.

**제공자 응답은 믿을 코드만 실패로 본다.** 토스는 이미 승인된 결제도 4xx로 알려 주고, 은행 거래 내역에 없다고 이체가 안 나간 것도 아니다. 실패로 적으면 매물이 다시 팔리거나 돈을 두 번 보내므로, 확실하지 않으면 `UNKNOWN`으로 두고 사람이 확인한다(`TossDeclineCodes`, `SsafyBankTransferGateway.lookupHistory`).

## 운영 제약

**인스턴스가 하나라는 전제가 다섯 곳에 박혀 있다.** 늘리려면 다섯을 한꺼번에 푼다 — 하나만 고치면 나머지가 조용히 깨진다.

| 전제 | 어디 | 늘릴 때 필요한 것 |
|---|---|---|
| 알림 발송 대기줄 | `NotificationDeliveryWorker`/`NotificationDeliveryRepository.findDue` (설계 §5.2) | 잠금도 리스도 없다. `FOR UPDATE SKIP LOCKED`나 `locked_until` 리스 컬럼 |
| 채팅 브로커 | `ChatWebSocketConfig` — STOMP `/ws-chat`, `enableSimpleBroker("/sub")` | 인메모리 브로커라 인스턴스끼리 메시지가 건너가지 않는다. 외부 브로커(Relay) |
| 분쟁 증빙 | `getit.evidence.root` (앱 서버 로컬 디스크) | 오브젝트 스토리지. 교체 지점은 `EvidenceStorage` 하나다 |
| 채팅 이미지 원본 | `app.chat.image-dir` | 같음 |
| 요청 횟수 제한 | `LoginAttemptLimit`(`ACC-AUTH-009`)·`SearchChatRateLimit`·`OcrRateLimit` — 서버 메모리 | 공유 저장소(Redis 등). 그대로 두면 상한이 서버 수만큼 늘어난다 |

나머지 스케줄러(대사·만료·복구·자동확정·정산)도 같은 전제 위에 있다. 단 **정산 이체 발행만은 예외다** — `SettlementRepository.claimForTransfer`가 조건부 UPDATE로 선점하므로 여러 곳에서 동시에 돌아도 한 번만 나간다(`AP-ORDER-008`). 정산의 `UNKNOWN` 대사에는 선점이 없다.


## 설정 스위치와 조건부 빈

SMS(솔라피)와 웹 푸시(VAPID) 둘 다 같은 패턴이다 — 필요한 값이 모두 채워진 환경에서만 발송기 빈이 만들어지고, 없으면 그 채널의 대기줄 자체가 생기지 않는다(발송 시도도 실패 로그도 없다). 계약은 각각 `docs/integrations/solapi-sms-contract.md`, `docs/integrations/web-push-contract.md`다. 필요한 환경 변수 전체 목록은 `backend/.env.example`이 정본이다.

**휴대전화 인증은 예외다.** 제공자는 OCTOMO(MO 방식 — 회원이 대표번호로 문자를 보내고 서버가 조회한다)이고, `GETIT_OCTOMO_API_KEY`가 비어 있으면 `OctomoClient` 빈이 아예 만들어지지 않아 **제공자를 부르는 경로가 전부 `503 PROVIDER_UNAVAILABLE`을 낸다** — 확인(`POST .../check`) 전부와 `channel = PC` 발급(QR 호출)이다. 모바일 발급은 외부 호출이 없어 키가 없어도 201로 성공하지만, 확인이 503이라 인증은 성립하지 못한다. 가입이 인증된 번호를 요구하므로(`ACC-AUTH-001`) 결국 키가 없으면 가입도 막힌다. 조용히 물러나는 대체 구현을 두지 않는 것은 의도다 — 알림에서 물러나는 것은 옳지만 인증에서 물러나는 스텁은 아무나 통과시키는 것과 같다. 계약은 `docs/integrations/octomo-contract.md`다. 솔라피는 이제 알림 발송에만 쓴다.

## 테스트

1133개 테스트, 113개 클래스, 실패 0건이 이 브랜치의 기준선이다(`cleanTest test`). 배포 서버가 정본이지만 이 값은 Docker Desktop이 뜬 macOS에서 잰 것이다(2분) — Testcontainers가 뜨는 환경이면 로컬에서도 같은 수가 나온다. 통합 테스트는 Testcontainers로 실제 MySQL을 띄운다. `com.getit.chat.*` 메인 소스와 리포 전반의 `StatusResultMatchers.isUnprocessableEntity()`/`JsonNode.asText()` 사용에서 나오는 `compileTestJava` deprecation 경고는 이 브랜치 이전부터 있던 것이며 이 브랜치에서 고치지 않았다.
