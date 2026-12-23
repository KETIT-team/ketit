# 백엔드 Spring 구현 규칙

Spring Boot + JPA + MySQL 백엔드의 구현 규칙을 정의한다.
공통 API 규칙은 [rest-api-convention.md](rest-api-convention.md), 스키마 정본은 [../erd/getit-erd.md](../erd/getit-erd.md)다.

---

## 1. 의존성 주입

- 스프링 빈의 의존성은 **생성자 주입**으로만 받는다.
- 필드 주입(`@Autowired` 필드)과 세터 주입을 사용하지 않는다.
- 주입 대상 필드는 `private final`로 선언한다.
- 생성자가 하나면 `@Autowired`를 생략한다.

```java
@Service
public class OrderService {

    private final OrderRepository orderRepository;
    private final CurrentUserProvider currentUserProvider;

    public OrderService(
            OrderRepository orderRepository,
            CurrentUserProvider currentUserProvider
    ) {
        this.orderRepository = orderRepository;
        this.currentUserProvider = currentUserProvider;
    }
}
```

---

## 2. JSON 직렬화

- JSON 직렬화·역직렬화는 `com.fasterxml.jackson`을 표준으로 사용한다.
- 요청·응답 JSON 필드명은 `camelCase`로 직렬화하고, ERD 컬럼 `snake_case`와 1:1 대응시킨다.
- **enum과 상태값은 대문자 그대로 직렬화한다.** `AVAILABLE`, `PAYMENT_PENDING`, `BUYER_WON`처럼 DB에 저장하는 문자열과 API 응답 문자열이 같다. 변환하지 않는다.
- 엔티티를 요청·응답 객체로 직접 노출하지 않고 요청 DTO·응답 DTO를 사용한다.
- PATCH 요청의 "필드 생략 vs 명시적 `null`" 구분([rest-api-convention.md](rest-api-convention.md) §3.2)은 Jackson 기반으로 처리한다.

---

## 3. 엔티티 매핑

### 3.1 enum

`@Enumerated(EnumType.STRING)`으로 매핑하고 DB 컬럼은 `VARCHAR`다. MySQL `ENUM` 타입을 쓰지 않는다. 상태 어휘는 `docs/requirements/automatic-purchase-requirements.md` §3에 동결된 집합이 전부이며 새 값을 만들지 않는다.

```java
@Enumerated(EnumType.STRING)
@Column(name = "status", nullable = false, length = 32)
private ListingStatus status;
```

### 3.2 `order`는 MySQL 예약어다

엔티티 테이블명을 백틱으로 감싼다. 네이티브 쿼리와 마이그레이션 SQL에서도 항상 인용한다.

```java
@Entity
@Table(name = "`order`")
public class Order { }
```

```sql
SELECT o.id FROM `order` o WHERE o.buyer_id = ?
```

### 3.3 시각

- 저장은 `DATETIME(6)` UTC다.
- API 표현은 ISO-8601 `+09:00`이다.
- 변환은 애플리케이션이 `Asia/Seoul` 기준으로 수행한다. DB에 타임존 변환을 맡기지 않는다.
- `JdbcClient`로 `DATETIME` 컬럼을 오갈 때는 `com.getit.common.time.Utc`만 쓴다. `java.sql.Timestamp.from()`과 `rs.getTimestamp()`는 커넥션 시간대로 벽시계를 만들어, 그 값이 UTC가 아니면 9시간 어긋난다. JPA 경로는 `hibernate.jdbc.time_zone=UTC`가 같은 일을 한다.
- SQL 안에서 현재 시각을 쓸 때는 `NOW()`가 아니라 `UTC_TIMESTAMP(6)`이다. `NOW()`는 MySQL 세션 타임존을 따르므로, 서버가 UTC로 고정돼 있지 않으면 같은 컬럼에 서로 다른 기준이 섞인다. 테스트 시드 SQL은 컨테이너가 UTC라 아직 `NOW(6)`을 쓰는 곳이 남아 있다.

---

## 4. 리스트 참조 컬럼

- 소규모 값·ID 참조 목록은 별도 정규화 테이블 대신 **JSON 컬럼**으로 저장한다.
- Hibernate `@JdbcTypeCode(SqlTypes.JSON)`을 사용하고, DB 컬럼은 `JSON NOT NULL DEFAULT (JSON_ARRAY())`로 정의한다.
- 사용처: `agent.seat_grades`, `agent.floors`, `agent.delivery_methods`, `listing.seat_numbers`, `listing.entry_no`, `listing.delivery`.

```java
@JdbcTypeCode(SqlTypes.JSON)
@Column(name = "seat_grades", nullable = false, columnDefinition = "json")
private List<String> seatGrades = List.of();
```

### 예외: 삭제를 DB가 막아야 하는 참조

참조 대상이 삭제될 때 DB가 삭제 자체를 막아야 하는 관계는 JSON 컬럼 대신 **조인 테이블과 FK**를 쓴다. JSON 컬럼에는 FK를 걸 수 없어 참조 무결성이 애플리케이션 검사에만 의존한다.

- 해당 예시: `price_offer`·`chat_room`이 `listing`을 FK로 참조한다. 진행 중인 제안·채팅방이 있으면 매물 행을 물리 삭제할 수 없으므로, 매물 삭제는 `listing.deleted_at` 소프트 삭제로 처리한다.
- 조인 테이블·FK 컬렉션은 지연 로딩 N+1이 생기므로 컬렉션에 `@BatchSize`를 지정한다.
- FK 위반은 500으로 나가므로, 계약이 요구하는 오류 코드가 있으면 삭제 전에 애플리케이션에서도 확인한다.

---

## 5. 동시성

### 5.1 낙관적 잠금

사용자가 직접 수정하는 리소스(`listing`, `agent`, `payment_method`, `order`, `dispute`)는 정수 `version` 컬럼과 `@Version`을 쓴다. 새 행은 0에서 시작하고 성공한 변경마다 1 증가한다.

```java
@Version
@Column(name = "version", nullable = false)
private int version;
```

`OptimisticLockingFailureException`은 예외 핸들러에서 `409 VERSION_CONFLICT`로 변환한다. 변환 시 어떤 상태도 바꾸지 않는다.

### 5.2 비관적 잠금

매물 체결 경로(수동구매, 제안가 결제, 에이전트 매칭, 예약 만료)는 `listing` **행 하나만** `SELECT ... FOR UPDATE`로 짧게 잡는다.

```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("select l from Listing l where l.id = :id")
Optional<Listing> findByIdForUpdate(@Param("id") Long id);
```

- 한 트랜잭션에서 여러 매물 행을 잠그지 않는다.
- 잠금 구간 안에서 외부 호출을 하지 않는다.
- 잠금 경쟁에서 진 요청은 `409`로 되돌린다.

---

## 6. 트랜잭션과 외부 금융망 호출

**외부 금융망 호출은 DB 트랜잭션 밖에서 수행한다.** 호출 직전에 `financial_operation` 마커를 **별도 트랜잭션으로 커밋**하고, 그 커밋 이후에만 호출을 발행한다.

```
[TX1] 소유 도메인 행 커밋
[TX2] financial_operation PREPARED → STARTED 커밋
      ── 트랜잭션 밖 ── 외부 호출
[TX3] 응답 기록(SUCCEEDED | FAILED | UNKNOWN)
```

- 마커가 이미 있으면 원 호출을 재전송하지 않고 조회 전용 복구 경로로만 진행한다.
- 알림은 다르다 — `notification`과 발송 대기 항목은 결과 트랜잭션 안에 커밋하고, 발송은 그 뒤 아웃박스 릴레이가 브로커로 옮기고 소비자가 회원이 켠 채널로 수행한다(`AP-NOTIFY-001`). 위 3단계 마커 절차는 SSAFY 금융망(정산 이체·1원 인증) 호출에만 해당하고 알림 발송에는 적용되지 않는다.
- 자세한 절차는 `docs/api/trade-api.md` §1.7과 `docs/sequences/automatic-purchase-sequences.md`가 정본이다.

---

## 7. 계층과 예외

- 컨트롤러는 요청 DTO 검증과 응답 DTO 변환만 한다. 도메인 규칙은 서비스에 둔다.
- 도메인 예외는 오류 코드를 들고 있는 예외 타입으로 던지고, `@RestControllerAdvice` 한 곳에서 [rest-api-convention.md](rest-api-convention.md) §7의 오류 응답 형태로 변환한다.
- 컨트롤러·서비스에서 `try-catch`로 오류 응답을 직접 만들지 않는다.

---

## 8. 테스트

- 서비스 단위 테스트는 목(mock) 주입으로 작성한다.
- **MySQL 잠금 동작(`SELECT ... FOR UPDATE`, 예약어 인용, JSON 컬럼, `DATETIME(6)`)은 H2로 대체하지 않고 Testcontainers MySQL로 검증한다.** H2는 잠금 경쟁과 예약어 처리를 MySQL과 다르게 처리한다.
- 체결 경로는 동시 요청 두 건이 하나만 성공하는 것을 확인하는 테스트를 둔다.
- **Testcontainers MySQL은 서버 하나를 공유하고 스프링 컨텍스트마다 별도 DATABASE를 쓴다**(`TestcontainersConfiguration`). 컨테이너를 `@Bean`으로 두면 컨텍스트마다 하나씩 누적돼(실측 23개) Docker VM의 `fs.aio-max-nr`가 차고 이후 컨테이너가 전부 InnoDB 초기화에 실패한다. 같은 컨텍스트를 쓰는 클래스끼리는 DATABASE를 공유하므로, 클래스마다 지울 테이블을 손으로 적으면 앞서 돈 클래스가 남긴 행이 FK에 걸리거나 조회에 섞여 실행 순서 덕에만 통과한다.
- **컨텍스트마다 받는 DATABASE는 마이그레이션을 한 번 적용한 원본(`getit_test_template`)의 복사본이다.** Flyway는 JVM마다 원본에 한 번만 돌고, 컨텍스트마다 `SHOW CREATE TABLE`로 구조를, `INSERT … SELECT`로 시드와 `flyway_schema_history`를 복사한다. 컨텍스트마다 마이그레이션 41개를 다시 적용하던 때는 기동 시간의 절반이 거기에 들었다(로컬 전체 275초→205초, 컨텍스트 기동 중앙값 3.4초→1.1초). 마이그레이션에 뷰·트리거·프로시저·이벤트를 넣으면 이 복사가 놓치므로 `SchemaTemplateCopyTest`가 실패한다 — 그때는 `TestcontainersConfiguration`의 복사에 그 객체를 더한다.
- **새 통합 테스트는 `@IntegrationTest`를 붙인다.** 스프링은 설정 조합(목·프로퍼티·import)마다 컨텍스트를 따로 띄우고, CI 잡마다 컨텍스트 하나에 2.5~3.5초가 든다. 외부 제공자 목(`SmsSender`·`AccountAuthGateway`·OpenAI 클라이언트)과 스파이는 그 애너테이션에 모아 두었으니 `@Autowired`로 받아 스텁한다. 클래스에 `@MockitoBean`이나 `@TestPropertySource`를 따로 붙여야 하면 그 이유를 주석으로 남긴다 — 컨텍스트가 하나 더 뜬다.
- **스프링 테스트는 테스트 메서드마다 그 앞에서 DATABASE가 비워진다**(`TestDatabaseResetListener`가 `TestDatabase#reset()`을 부른다. `META-INF/spring.factories`로 모든 스프링 테스트에 붙는다). 테스트 클래스에 `DELETE FROM` 정리를 쓰지 않는다 — 클래스마다 지울 테이블을 적으면 빠뜨린 테이블이 실행 순서 의존이 된다. 끝난 뒤에도 행이 남으면 안 되는 경우(예: 1초 주기 릴레이가 남은 줄을 공유 브로커로 다시 내보낸다)만 `@AfterEach`에서 `reset()`을 직접 부른다. 고정 ID는 클래스별 대역을 쓴다(예: `535xx`, `555xx`).
