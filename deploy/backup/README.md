# 백업과 되돌리기

DB와 업로드 파일(분쟁 증빙·채팅 사진·프로필 사진)을 한 폴더에 같이 담는다. 둘 중 하나만 되돌리면 DB가 가리키는
사진이 없거나, 새 사진과 이름이 겹쳐 전송이 실패한다.

| | |
|---|---|
| 언제 | 매일 새벽 4시 이후 한 번(`backup` 서비스), 배포 직전마다(`Jenkinsfile`의 `배포 전 백업`) |
| 어디에 | 서버의 `deploy/backup-data/<날짜-시각>-<이름표>/`. 시각은 한국 시간 |
| 얼마나 | 매일 백업 14개. 배포·되돌리기 직전 백업은 최근 5개이면서 14일 이내 |
| 실패하면 | 배포 직전 백업이 실패하면 배포하지 않는다. 매일 백업이 26시간 넘게 없으면 `docker ps`에 `unhealthy`로 보인다 |

**모든 백업은 저장하기 전에 임시 DB에 한 번 되살려 본다.** 되살아나지 않으면 백업으로 남기지 않는다. 남은 디스크가
2GB보다 적으면 시작하지 않는다 — DB와 같은 디스크라 백업이 채워 버리면 서비스가 멈춘다.

매물 10만 건과 파일 2,000개로 잰 값은 한 번에 8~9초, 메모리 최대 약 280MB다(2026-12-17, macOS Docker Desktop).

## 되돌리는 순서

운영 기준이다. 개발은 `~/getit/dev/deploy`에서 `--env-file .env.dev -p getit-dev`로 바꾼다.
**백업 뒤에 생긴 데이터는 사라진다.** 매일 백업만 있으면 최대 하루치다.

```bash
cd ~/getit/deploy
alias dc='docker compose --env-file .env -p deploy'   # -p를 빼면 빈 볼륨이 새로 생긴다

dc run --rm --no-deps backup list                     # 1. 고른다
dc stop backend backup                                # 2. 멈춘다. 켜져 있으면 되돌리기가 거절한다
dc run --rm --no-deps backup restore <백업 이름>        # 3. 되돌린다
```

지금 상태는 `…-before-restore`로 먼저 저장되므로, 잘못 골랐으면 그 이름으로 다시 `restore`한다.

4. `.env`에서 `GETIT_SCHEDULING_ENABLED=false`로 바꾼다. 아래 "돈 맞추기"가 끝날 때까지 켜지 않는다.
5. 서버를 켠다.
   - 데이터만 잘못됐으면 `dc up -d backend backup`.
   - **새 버전이 데이터를 망가뜨렸으면 켜지 않는다.** 켜는 순간 같은 DB 변경이 다시 돈다. 그 변경을 되돌리는 MR을
     `master`에 병합해 Jenkins로 배포한다. 개발 DB에도 같은 변경이 나갔으면 개발도 그 전으로 되돌린다 — 이미
     적용한 마이그레이션 파일이 사라지면 Flyway가 기동을 막는다.

## 돈 맞추기

DB를 되돌려도 **은행과 카드사 기록은 그대로다.** 이미 보낸 정산이 "아직 안 보냄"으로 돌아가므로, 그대로 스케줄러를
켜면 판매자에게 두 번 보낸다. `restore`가 백업 뒤에 나간 돈을 화면에 보여 주고 `…-before-restore/money-after-backup.tsv`에도
남긴다. 아무것도 나오지 않으면 이 단계는 없다.

| 줄 | 열 | 할 일 |
|---|---|---|
| `이체` | 주문, 금액, 은행 거래번호, 기관 거래번호 | 아래 SQL로 "보냄"으로 적는다 |
| `결제` | 매물, 카드 금액, 토스 주문번호, 결제 키 | 되돌린 DB에 그 결제가 없으면 토스 관리 화면에서 취소한다 |
| `환불` | 결제, 금액, 취소 키, 멱등 키 | 할 일이 없다. 다시 요청해도 같은 멱등 키라 한 번만 취소된다 |

```sql
-- 되돌린 DB에 그 주문이 있을 때. 행이 없으면 만들고, 있으면 보냄으로 바꾼다
INSERT INTO settlement (order_id, seller_id, linked_account_id, amount, provider_request_id, institution_tx_id,
                        provider_transaction_id, provider_request_started_at, status, created_at, updated_at)
SELECT o.id, l.seller_id, (SELECT MAX(a.id) FROM linked_account a WHERE a.user_id = l.seller_id), <금액>, UUID(),
       '<기관 거래번호>', '<은행 거래번호>', UTC_TIMESTAMP(6), 'SUCCEEDED', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
FROM `order` o JOIN listing l ON l.id = o.listing_id
WHERE o.id = <주문>
ON DUPLICATE KEY UPDATE status = 'SUCCEEDED', provider_transaction_id = '<은행 거래번호>',
                        provider_request_started_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6);
```

다 맞췄으면 `GETIT_SCHEDULING_ENABLED=true`로 되돌리고 `dc up -d backend`.

## 서버 밖에 한 벌 더

**백업이 DB와 같은 서버에 있다.** 잘못된 배포나 실수로 지운 데이터는 되살리지만, 서버나 디스크가 통째로 사라지면 같이
사라진다. 가끔 자기 PC로 받아 둔다. 회원 연락처와 대화가 들어 있으므로 메신저나 공유 드라이브에 올리지 않는다.

```bash
ssh <서버> 'cd ~/getit/deploy/backup-data && sudo tar -cz "$(ls | grep -- -daily | tail -1)"' > ketit-backup.tar.gz
```

`.env`는 백업에 담지 않는다. 서버를 새로 만들 때 필요하므로 따로 보관한다.

## 고쳤으면

```bash
bash deploy/backup/test.sh
```

임시 MySQL로 백업, 되돌리기, 실패, 정리, 볼륨 분실을 차례로 확인한다(Docker 필요, 2분 안팎). 서비스 DB는 건드리지 않는다.
CI에는 넣지 않았다.
