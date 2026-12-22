# 알림 발송 부하 측정

가격 제안 수락 → 아웃박스(`notification_delivery`) → 릴레이 → RabbitMQ(`notify.push`) → 푸시 소비자 구간의 처리량, 지연, 적체를 잰다. 푸시 서비스 자리에는 모의 서버를 둔다.

**모든 요청은 127.0.0.1에만 간다.** 구독 주소는 `http://127.0.0.1:<18766 + 회원 % 4>/p/<회원>`이다. `drive.py`는 그 밖의 구독 주소, 전화번호가 있는 회원, 비어 있지 않은 아웃박스·`notify.push`, 예상과 다른 큐 소비자 수가 있으면 시작하지 않는다.

## 재는 것과 말할 수 없는 것

재는 것: 초당 발송 건수, 수락에서 발송 응답까지의 시간, 수락 API 응답 시간, 아웃박스와 큐의 적체, 유실과 중복, 앱·MySQL·RabbitMQ의 CPU 시간.

말할 수 없는 것:

- **푸시 서비스의 요청 제한(429).** 모의 서버는 동시 요청을 얼마든지 받는다.
- **TLS와 HTTP/2 비용.** 모의 서버는 평문 HTTP/1.1이다. 실제 발송은 연결과 암호화 비용이 더 든다.
- **기기 도착.** 시간의 끝은 모의 서버가 201을 돌려준 때다. 브라우저에 알림이 뜨는 시각이 아니다.

모의 서버의 응답 지연은 `latency-samples-ms.txt`를 고정 시드로 섞어 쓴다. FCM 응답 시간을 실제로 잰 600건(ms)이며, 크롬 구독 하나에 차례로 보내 잰 값이라 다른 푸시 서비스나 다른 망의 분포는 아니다.

## 필요한 것

Docker, JDK 21, Python 3(표준 라이브러리만), git, bash. macOS와 Linux에서 돈다. 컨테이너 CPU 시간은 cgroup v2에서 읽는다.

## 한 번에 확인하기

```bash
tools/load-test/run.sh smoke
```

MySQL 8.4(메모리 1g)와 RabbitMQ 4.3(512m) 컨테이너를 띄우고, `HEAD`를 빌드해 예열 뒤 `accept` 70/s를 5초 돌리고, 전부 끄고 지운다. `ok=true`일 때만 종료 코드가 0이다. 커밋하지 않은 변경은 빌드에 들어가지 않는다. 실패하거나 Ctrl-C로 끊어도 띄운 것만 정리한다. 이미 떠 있는 컨테이너나 앱이 있으면 시작하지 않는다(`run.sh down` 뒤에 다시).

`smoke`는 도구와 빌드가 도는지 확인하는 것이다. 여기서 나온 수치는 성능 근거로 쓰지 않는다.

## 두 커밋 비교하기

```bash
tools/load-test/run.sh up
tools/load-test/build-jar.sh <기준 커밋> a.jar        # work/a.jar
tools/load-test/build-jar.sh <바꾼 커밋> b.jar

tools/load-test/run.sh app a.jar 5 20                 # jar, 동시 발송 수, relay-batch
tools/load-test/run.sh drive --mode bulk --size 20000 --runs 3 --tag a
tools/load-test/run.sh drive --mode accept --rate 140 --seconds 60 --tag a-quiet   # 적체가 없을 때의 수락 API 시간
tools/load-test/run.sh drive --mode accept --rate 770 --seconds 60 --runs 3 --tag a
tools/load-test/run.sh cost --seconds 20              # 선택. drive가 부하를 거는 동안 다른 셸에서

tools/load-test/run.sh app b.jar 5 20                 # 이전 앱은 끄고 띄운다. 같은 명령을 태그만 바꿔 반복
tools/load-test/run.sh down
```

동시 발송 수가 작으면 큐가 비워지는 데 오래 걸린다(20,000줄을 초당 30여 건으로 보내면 10분 가까이). `bulk`와 `accept`는 한 jar를 여러 회 재고, 같은 기기에서 다른 작업 없이 돌린다.

`app`이 `PRECONDITION_FAILED`로 실패하면 두 커밋의 큐 인자가 다른 것이다. `run.sh down` 뒤 `up`부터 다시 한다.

결과에서 예열을 뺀 줄만 보기:

```bash
python3 -c 'import json
for l in open("tools/load-test/work/results.jsonl"):
    r = json.loads(l)
    if not r["warmup"]:
        print(r["tag"], r["mode"], r["ok"], r["throughput_per_s"], r["relay_per_s"], r["accept_http_p95_s"], r["backlog_growing"])'
```

## 명령

| 명령 | 하는 일 |
|---|---|
| `run.sh smoke` | 위의 확인 |
| `run.sh up` / `down` | 컨테이너 기동 / 이 도구가 띄운 앱·모의 서버·임시 워크트리·컨테이너 정리. `work/`의 결과는 남는다 |
| `run.sh app <jar> <동시 발송> <relay-batch>` / `app stop` | 앱 기동·종료(127.0.0.1:18765, `-Xmx1g`). 상대 경로 jar는 `work/`에서 찾는다 |
| `run.sh drive ...` | 부하와 측정(`drive.py`) |
| `run.sh cost --seconds <초>` | 릴레이의 SQL 시간 내역과 JFR 기록(`relay_cost.py`) |
| `build-jar.sh <커밋> <jar>` | 임시 워크트리에서 패치를 적용해 빌드한다 |
| `python3 tools/load-test/mock_capacity.py` | 앱 없이 모의 서버의 한계를 잰다. `drive`와 동시에 돌리지 않는다 |

`drive` 모드:

| 모드 | 부하 |
|---|---|
| `accept` | 제안 70개짜리 매물을 초당 `rate/70`개씩 수락한다. 앞 응답을 기다리지 않는다 |
| `insert` | 아웃박스에 초당 `rate`줄을 직접 넣는다 |
| `bulk` | 아웃박스에 `--size`줄(기본 20000)을 한 번에 넣는다. 릴레이의 배출 속도를 본다 |
| `burst` | 매물 1개에 제안 `--size`개(기본 10001)를 두고 한 번 수락한다 |

앱 프로세스마다 첫 측정 전에 `drive`가 예열 회차를 돌린다(`accept`·`burst` 앞은 accept 140/s 10초, `bulk`·`insert` 앞은 bulk 2,000줄).

## 측정용 패치

앱은 알려진 푸시 서비스의 https 주소로만 보낸다. 모의 서버로 보내려면 `allow-loopback.patch`(`http://127.0.0.1` 허용)가 필요하다. **운영 코드에는 우회 설정을 두지 않는다.** 그래서 패치 파일만 추적하고, `build-jar.sh`가 `work/` 아래의 임시 워크트리에만 적용한 뒤 그 워크트리를 지운다. 호출한 사람의 작업 트리는 바뀌지 않는다. 이 패치를 `backend/`에 커밋하지 않고, 이 jar를 배포하지 않는다. `PushEndpoints`가 바뀌어 패치가 안 붙으면 `build-jar.sh`가 실패한다.

## 이미 떠 있는 컨테이너 빌려 쓰기

`env.example.sh`를 `work/`에 복사해 컨테이너 이름, 포트, 계정을 채운 뒤 source 한다. 값은 환경 변수로만 받는다.

```bash
mkdir -p tools/load-test/work
cp tools/load-test/env.example.sh tools/load-test/work/borrowed.sh
. tools/load-test/work/borrowed.sh
tools/load-test/run.sh up        # 컨테이너를 띄우지 않고 접속만 확인한다
```

- 컨테이너는 만들지도 지우지도 않는다. `smoke`는 쓸 수 없다.
- DB는 `getit_loadtest`를 새로 만들어 쓴다. 끝난 뒤에도 남으므로 필요 없으면 직접 지운다.
- 큐 `notify.push`·`notify.sms`는 그 브로커의 것을 쓴다. 다른 앱이 같은 큐를 쓰고 있으면 시작하지 않는다.
- 공식 이미지 안의 `mysql`, `rabbitmqctl`을 `docker exec`으로 부른다. 포트는 127.0.0.1에 열려 있어야 한다.

## 작업 폴더

jar, 로그, 비밀값(`secrets.env`, 처음 한 번 임의로 만든다), 표본, 결과는 `tools/load-test/work/`에 쌓인다. Git이 추적하지 않는다. `LOADTEST_WORK`로 다른 곳을 지정한다.

| 파일 | 내용 |
|---|---|
| `results.jsonl` | 회차마다 한 줄 |
| `relay_cost.jsonl` | `cost`마다 한 줄 |
| `samples.jsonl` | 아웃박스·큐 표본(0.5초 간격, `bulk`는 0.2초) |
| `sends.jsonl` | 발송 기록(회원, 도착, 응답) |
| `app-*.log`, `relay-*.jfr` | 앱 로그, JFR |

## 결과 읽기

`ok`가 `false`면 `fail`에 이유가 있고 그 줄의 수치는 쓰지 않는다. `drive`는 종료 코드 1로 끝나고 남은 회차를 돌지 않는다.

| 필드 | 뜻 |
|---|---|
| `tag`, `mode`, `run`, `at` | 회차 식별 |
| `warmup` | 예열 회차. 집계에서 뺀다 |
| `ok`, `fail` | 실패 사유가 없으면 `true` |
| `rate`, `seconds` | 요청한 유입(`accept`·`insert`) |
| `jar`, `jar_sha`, `concurrency`, `relay_batch` | 대상 jar(sha256 앞 12자리)와 앱 설정 |
| `expected`, `received`, `lost`, `dup` | 회원 번호로 센 건수 |
| `throughput_per_s` | 받은 건수 ÷ (첫 요청 도착 ~ 마지막 201) |
| `relay_per_s` | `bulk`만. 아웃박스 최댓값(마지막으로 보인 때) → 0의 배출 속도 |
| `inflow_per_s`, `inflow_window_per_s`, `window_s` | 실제 유입 속도(전체, 적체를 보는 구간) |
| `backlog_growth_per_s` | 유입 30~60초 구간의 (아웃박스 + 큐) 기울기. `--seconds`가 60 미만이면 `null` |
| `backlog_growing` | 기울기가 `rate`의 5%를 넘으면 `true`. 판정하지 못하면 `null` |
| `all_p50_s`, `all_p99_s`, `last_s` | 지연 시작 → 201. 시작은 `accept`·`burst`는 수락 응답, `bulk`·`insert`는 커밋이 돌아온 때다. 응답보다 먼저 닿으면 음수다 |
| `accepted_p50_s`, `accepted_p99_s` | 수락 알림(우선순위 1)만 |
| `listing_last_p99_s`, `listing_last_max_s` | 매물별(`insert`는 70줄 묶음별) 거절 알림의 마지막 도착 |
| `accept_requests`, `accept_http_p95_s` | 수락 API 요청 수와 응답 시간 |
| `send_lag_max_s` | 정한 시각보다 늦게 보낸 최댓값. 크면 부하를 거는 쪽이 못 따라간 것이다 |
| `outbox_max`, `queue_max` | 표본의 최댓값 |
| `cpu_s` | 부하 시작~마지막 수신의 CPU 초(앱, MySQL, RabbitMQ, 모의 서버) |
| `machine_cpu_busy_pct` | Linux만. 유입 구간의 기기 전체 CPU 사용률. macOS는 `null` |
| `conn_timeouts` | 앱 로그의 `Connection is not available` 줄 수 |
| `wall_s`, `sample_errors`, `outbox_after`, `queue_after` | 회차 시간, 실패한 표본 수, 끝난 뒤 남은 건 |

`cost`의 `per_batch`는 문장별 총 시간 ÷ 묶음 수(`findAllById` 횟수)다. `commit`은 서버 전체의 COMMIT 문장이라 `findAllById`의 읽기 전용 트랜잭션 COMMIT(묶음당 1번)과 다른 트랜잭션의 커밋이 섞인다. 그래서 커밋 평균 시간은 내지 않는다.

## 잘못 읽기 쉬운 곳

- **`relay_per_s`는 `cost`를 같이 돌리지 않은 회차끼리만 비교한다.** `cost`는 문장 통계를 읽고 JFR(profile)을 켜서 앱을 느리게 한다.
- **`ok=true`인데 `backlog_growing=null`이면 통과가 아니다.** 60초 미만이거나 `bulk`·`burst`라 적체를 판정하지 않은 것이다. 유입이 `rate`의 95%에 못 미치면 `ok=false`다.
- **예열 줄(`warmup: true`)은 뺀다.** 갓 띄운 JVM은 수락 API 시간이 부풀려진다.
- **부하를 거는 쪽이 앱과 CPU를 나눠 쓴다.** `drive.py`, 모의 서버, DB, 브로커가 같은 기기에서 돈다. 절대값이 아니라 같은 기기에서의 전후 차이로 읽는다.
- **`accept_http_p95_s`를 처리량과 함께 본다.** 릴레이가 빨라지면 같은 CPU와 DB를 더 써서 수락 API가 느려질 수 있다.
- `bulk`의 `relay_per_s`는 표본 0.2초 간격이라 줄 수가 적으면 거칠다. 비교에는 20,000줄을 쓴다.
- `insert`·`bulk`는 앱의 커밋 후 깨움이 없어 릴레이가 1초 주기로 깨어난다. 지연에 최대 1초가 더해진다.
- 큐 길이는 대기 건수다. 소비자가 쥔 건(동시 발송 수 이하)은 빠진다.
- `--window 시작,끝`은 도구를 짧게 확인할 때만 쓴다. 실측은 기본값(30,60)으로 한다.
- 발송이 실패하면 앱은 5분 뒤 다시 보낸다. 수신이 120초 동안 늘지 않으면 실패로 끝낸다(`--idle-timeout`).
- `drive`를 SIGKILL로 죽이면 모의 서버가 남는다. `run.sh down`이 `work/mocks.pid`를 보고 끈다.
