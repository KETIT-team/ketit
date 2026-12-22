# 개발 공연 회차 수동 적재

로컬에서 화면을 띄워 볼 데이터가 필요할 뿐이면 `seed.sql`을 통째로 넣는다 — 공연 9건·회차
14건·매물 16건(자동인하 3건)·조회 기록 146건과 계정 다섯이 들어간다. 실행법과 주의는 그
파일 머리말에 있다. **빈 DB 전용이고 개발·운영 서버에는 넣지 않는다.**

```bash
docker exec -i getit-mysql mysql --default-character-set=utf8mb4 -ugetit -pgetit getit \
  < deploy/dev-seed/seed.sql
```

아래는 회차를 한 건씩 직접 넣을 때의 규칙이다. `seed.sql`도 같은 규칙을 따른다.

개발 환경은 KOPIS 동기화를 끄므로 공연 데이터를 수동으로 옮길 수 있다. DB의 모든
`DATETIME(6)` 시각은 UTC 벽시계 값이다. 한국 공연 시작 시각을 그대로
`performance_session.starts_at`에 넣지 않는다.

아래처럼 KST 벽시계 값을 명시적으로 UTC로 바꿔 저장한다.

```sql
SET @performance_id = 1;
SET @session_starts_at_kst = '2026-10-01 19:00:00';

INSERT INTO performance_session (performance_id, starts_at, created_at)
VALUES (
    @performance_id,
    CONVERT_TZ(@session_starts_at_kst, '+09:00', '+00:00'),
    UTC_TIMESTAMP(6)
)
ON DUPLICATE KEY UPDATE id = LAST_INSERT_ID(id);
```

위 예시의 DB 저장값은 `2026-10-01 10:00:00`이고 API 응답은
`2026-10-01T19:00:00+09:00`이다. 적재 후에는 다음 쿼리로 두 값을 함께 확인한다.

```sql
SELECT
    id,
    starts_at AS starts_at_utc,
    CONVERT_TZ(starts_at, '+00:00', '+09:00') AS starts_at_kst
FROM performance_session
WHERE performance_id = @performance_id
ORDER BY starts_at;
```

서버 세션의 `time_zone` 설정에 의존하는 `TIMESTAMP()`나 `NOW()` 변환은 사용하지 않는다.
오프셋을 명시한 `CONVERT_TZ(..., '+09:00', '+00:00')`와 `UTC_TIMESTAMP(6)`를 사용한다.

## 개발 서버 시연 데이터 덧붙이기 — `demo-topup.sql`

`seed.sql`은 빈 DB 전용이라 이미 데이터가 있는 개발 서버에는 넣을 수 없다. 그 서버에서
후기·포인트·진행 중 자동구매·채팅이 비어 있는 것을 메우는 것이 `demo-topup.sql`이다.

들어가는 것(주요 계정 id 8, id 14 기준):

| 대상 | 건수 | 내용 |
|---|---|---|
| 자동구매 `ACTIVE` | 5 | id 8에 셋(재등록본 포함)·id 14에 둘. 조건 칩이 섞여 `+N` 접힘이 보인다 |
| 자동구매 `PAYMENT_PENDING` | 1 | id 8 |
| 재등록 쌍 | 1 | 종결된 원본과 `source_agent_id`로 그것을 가리키는 `ACTIVE` 하나 |
| 후기 | 6 | 기존 `CONFIRMED` 주문 넷과 아래 주문 둘. 평점 3~5 혼합, 두 건은 별점만, 한 건은 이모지 포함 |
| 포인트 원장 | 4 | 적립 둘(`PENALTY_COMPENSATION`)·사용 둘(`PURCHASE_REDEMPTION`) |
| 채팅 메시지 | 33 | 방 다섯에 양쪽이 번갈아 말하는 대화 |
| 주문 체인 | 4 | 매물·결제·주문(+취소 페널티 둘). 위 포인트·후기·채팅이 붙을 자리다 |

포인트 원장의 `reason`은 셋뿐이고 `ref_id`가 `cancellation_penalty.id` 또는 `` `order`.id ``를
가리켜야 한다(ERD §3.27). id 8·14에는 주문이 하나도 없었으므로 원장을 붙일 주문 체인을
먼저 만든다 — 그래서 매물·결제·주문이 함께 들어간다. 새 매물은 전부 `SOLD`라 마켓에 뜨지 않는다.

### 돌리는 법

```bash
ssh -i ~/J15B105T.pem ubuntu@j15b105.p.ssafy.io
# 리포의 SQL을 표준입력으로 흘려 넣는다
P=$(sudo docker exec getit-dev-mysql printenv MYSQL_PASSWORD)
sudo docker exec -i getit-dev-mysql mysql --default-character-set=utf8mb4 -ugetit -p"$P" getit \
  < deploy/dev-seed/demo-topup.sql
```

**대상은 개발 컨테이너 `getit-dev-mysql` 하나다. `getit-mysql`은 운영이다.**

### 여러 번 돌려도 된다

이 스크립트가 넣은 행은 `created_at`의 마이크로초가 `909000~909999`라는 표식을 갖는다.
블록마다 그 표식을 먼저 세고 0일 때만 `INSERT`하므로 재실행해도 행이 늘지 않는다.
재실행은 오히려 쓸모가 있다 — 이 스크립트가 넣은 `ACTIVE`·`PAYMENT_PENDING` 자동구매의
`expires_at`을 다시 23시간 뒤로 민다. 시연 전날 한 번 더 돌리면 `진행 중` 탭이 살아 있다.

`DELETE`·`TRUNCATE`·`DROP`은 없다. `UPDATE`는 셋뿐이고 전부 이 스크립트가 넣은 행에서
다시 계산하는 캐시다 — `user.point_balance`(원장 합계), `user.review_score`(후기 평균),
그리고 위의 만료 연장이다.

### 시각과 매칭

모든 리터럴은 UTC이고 현재 시각은 `UTC_TIMESTAMP(6)`로만 얻는다(`NOW()` 금지 — 위 규칙과 같다).

`ACTIVE` 자동구매 다섯 건은 **지금 남아 있는 매물과 매칭되지 않는 조건**으로 넣었다
(매수 불일치 또는 최대가격 미달). 시연 데이터가 실제 카드 승인을 일으키면 안 되기 때문이다.
조건을 고칠 때는 이 성질을 다시 확인한다.
