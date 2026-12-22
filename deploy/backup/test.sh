#!/bin/bash
# 백업이 정말 되살아나는지 확인한다. 임시 MySQL을 따로 띄우므로 로컬·개발·운영 DB는 건드리지 않는다.
#
#   bash deploy/backup/test.sh        (Docker 필요, 2분 안팎)
#
# 배포와 같은 docker-compose.yml을 다른 프로젝트 이름(-p)과 임시 폴더로 띄운다.
set -uo pipefail
cd "$(dirname "$0")/.."

WORK=$(mktemp -d)
P=ketit-backup-test
cat > "$WORK/env" <<ENV
STACK=$P
MYSQL_ROOT_PASSWORD=$(openssl rand -hex 12)
DB_NAME=getit
DB_USERNAME=getit
DB_PASSWORD=$(openssl rand -hex 12)
BACKUP_DIR=$WORK/backups
ENV
export ENV_FILE="$WORK/env"
mkdir "$WORK/backups"

dc() { docker compose --env-file "$WORK/env" -p $P "$@"; }
clean() { dc down -v >/dev/null 2>&1; docker volume rm ${P}_app-data >/dev/null 2>&1; }
trap 'clean; docker run --rm -v "$WORK":/w --entrypoint rm mysql:8.4 -rf /w/backups; rm -rf "$WORK"' EXIT

backup() { dc run --rm --no-deps -T ${EXTRA:-} backup "$@"; }
sql() { dc exec -T mysql sh -c 'MYSQL_PWD=$MYSQL_PASSWORD exec mysql --default-character-set=utf8mb4 -N -u"$MYSQL_USER" getit'; }
box() { docker run --rm -v "$WORK/backups":/b --entrypoint bash mysql:8.4 -c "$1"; }
data() { docker run --rm -i -v ${P}_app-data:/data --entrypoint bash mysql:8.4 -c "$1"; }
# 모든 표의 내용과 업로드 파일의 내용을 한 값으로 줄인다.
fingerprint() {
    {
        echo "SELECT GROUP_CONCAT('\`', table_name, '\`' ORDER BY table_name) FROM information_schema.tables WHERE table_schema='getit'" \
            | sql | sed 's/^/SET SESSION group_concat_max_len=99999; CHECKSUM TABLE /' | sql
        data 'cd /data && find . -path ./poster-cache -prune -o -type f -print | sort | xargs -r sha256sum'
    } | shasum | cut -d' ' -f1
}
count() { ls "$WORK/backups" | grep -c -- "$1"; }
FAILED=0
check() { if [ "$2" = "$3" ]; then echo "통과  $1"; else echo "실패  $1 — 기대 '$3', 실제 '$2'"; FAILED=1; fi; }

echo "임시 DB에 실제 스키마와 예시 데이터를 넣는다"
dc up -d --wait mysql >/dev/null 2>&1 || { echo "MySQL이 뜨지 않았다"; exit 1; }
{ echo "SET SESSION group_concat_max_len=99999;"; ls ../backend/src/main/resources/db/migration/V*.sql | sort -V | while read -r f; do cat "$f"; echo; done; cat dev-seed/seed.sql; } | sql >/dev/null || exit 1
data 'mkdir -p /data/chat-images/1 /data/evidence/3 /data/poster-cache && echo 첫사진 > /data/chat-images/1/10-0.jpg && echo 증빙 > /data/evidence/3/a.pdf && echo 캐시 > /data/poster-cache/x.img'
BEFORE=$(fingerprint)

backup now deploy >"$WORK/log" 2>&1; check "배포 직전 백업이 끝난다" $? 0
B=$(ls "$WORK/backups" | grep -- -deploy | head -1)
check "백업이 하나 생긴다" "$(count -deploy)" 1
check "다른 계정은 읽지 못한다" "$(box "stat -c %a /b/$B /b/$B/db.sql.gz" | tr '\n' ' ')" "700 600 "
check "다시 만들 수 있는 포스터 캐시는 담지 않는다" "$(box "ls /b/$B/files" | tr '\n' ' ')" "chat-images evidence "

echo "배포가 잘못되어 데이터가 망가진 상황을 만든다"
printf 'SET FOREIGN_KEY_CHECKS=0; DELETE FROM listing; UPDATE `user` SET nickname=CONCAT("깨짐",id); CREATE TABLE added_later(id INT);' | sql
# 백업 뒤에 카드 결제 한 건과 판매자 이체 한 건이 나갔다. 되돌려도 은행과 카드사 기록은 그대로다.
printf 'SET FOREIGN_KEY_CHECKS=0;
    INSERT INTO payment(listing_id,buyer_id,unit_price,quantity,shipping_fee,total_amount,provider_order_id,provider_payment_key,status,created_at,updated_at)
        VALUES (1,3,50000,1,0,50000,"later-order","later-pay","PAID",UTC_TIMESTAMP(6),UTC_TIMESTAMP(6));
    INSERT INTO settlement(order_id,seller_id,linked_account_id,amount,provider_request_id,institution_tx_id,provider_transaction_id,provider_request_started_at,created_at,updated_at)
        VALUES (77,1,1,48000,UUID(),"later-inst","later-bank",UTC_TIMESTAMP(6),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6));' | sql
data 'rm /data/evidence/3/a.pdf && echo 나중사진 > /data/chat-images/1/11-0.jpg'
BROKEN=$(fingerprint)
check "망가진 상태는 백업과 다르다" "$([ "$BROKEN" != "$BEFORE" ] && echo 다름)" 다름

(echo 'SELECT SLEEP(25);' | sql >/dev/null 2>&1 &) ; sleep 3
backup restore "$B" >"$WORK/log" 2>&1; check "서버가 DB를 쓰는 동안에는 되돌리지 않는다" $? 1
check "거절하면 아무것도 바뀌지 않는다" "$(fingerprint)" "$BROKEN"
sleep 24

backup restore "$B" >"$WORK/log" 2>&1; check "되돌리기가 끝난다" $? 0
check "백업 뒤에 나간 결제와 이체를 알려 준다" "$(grep -c 'later-order\|later-bank' "$WORK/log")" 2
check "그 내역을 파일로도 남긴다" "$(box 'cat /b/*-before-restore/money-after-backup.tsv' | grep -c 'later-order\|later-bank')" 2
check "모든 표와 파일이 백업 때와 같다" "$(fingerprint)" "$BEFORE"
check "나중에 생긴 표도 사라진다" "$(echo "SHOW TABLES LIKE 'added_later'" | sql)" ""
check "포스터 캐시는 그대로다" "$(data 'cat /data/poster-cache/x.img')" 캐시
U=$(ls "$WORK/backups" | grep -- -before-restore | head -1)
backup restore "$U" >"$WORK/log" 2>&1; check "되돌린 것을 다시 취소할 수 있다" "$? $(fingerprint)" "0 $BROKEN"
backup restore "$B" >"$WORK/log" 2>&1

echo "백업이 실패하는 상황을 만든다"
N=$(ls "$WORK/backups" | wc -l)
EXTRA="-e DB_PASSWORD=wrong" backup now deploy >"$WORK/log" 2>&1; check "DB에 붙지 못하면 실패로 끝난다" "$([ $? -ne 0 ] && echo 실패)" 실패
EXTRA="-e MIN_FREE_MB=999999999" backup now deploy >"$WORK/log" 2>&1; check "디스크가 모자라면 시작하지 않는다" "$([ $? -ne 0 ] && echo 실패)" 실패
check "실패한 백업은 남지 않는다" "$(ls -A "$WORK/backups" | wc -l)" "$N"
box "cp -a /b/$B /b/20200101-000000-broken && echo 깨짐 > /b/20200101-000000-broken/db.sql.gz"
backup restore 20200101-000000-broken >"$WORK/log" 2>&1; check "깨진 백업으로는 되돌리지 않는다" "$([ $? -ne 0 ] && echo 거절) $(fingerprint)" "거절 $BEFORE"

echo "오래된 백업을 정리하고 매일 도는지 본다"
box 'for i in $(seq 10 29); do mkdir -p /b/202001$i-040000-daily/files; done'
dc up -d backup >/dev/null 2>&1
for _ in $(seq 60); do [ "$(ls "$WORK/backups" | grep -c "^$(TZ=KST-9 date +%Y%m%d)-.*-daily")" = 1 ] && break; sleep 2; done
sleep 2
check "켜면 오늘 백업을 만든다" "$(ls "$WORK/backups" | grep -c "^$(TZ=KST-9 date +%Y%m%d)-.*-daily")" 1
check "매일 백업은 14개만 남긴다" "$(count -daily)" 14
check "가장 오래된 것부터 지운다" "$(ls "$WORK/backups" | grep -- -daily | head -1)" 20200117-040000-daily
dc exec -T backup bash /backup/backup.sh healthy >/dev/null 2>&1; check "오늘 백업이 있으면 정상으로 보인다" $? 0
N=$(count -deploy)
backup now deploy >"$WORK/log" 2>&1; check "백업 서비스가 떠 있어도 배포 직전 백업이 된다" "$? $(count -deploy)" "0 $((N + 1))"
check "안 바뀐 파일은 자리를 한 번만 차지한다" "$(box "stat -c %h /b/\$(ls /b | grep -- -deploy | tail -1)/files/chat-images/1/10-0.jpg | awk '{ print (\$1 > 1) ? \"함께씀\" : \"따로씀\" }'")" 함께씀
box 'find /b -maxdepth 1 -name "*-daily" -exec touch -d "2 days ago" {} +'
dc exec -T backup bash /backup/backup.sh healthy >/dev/null 2>&1; check "하루 넘게 없으면 비정상으로 보인다" $? 1

echo "DB와 파일 볼륨이 통째로 사라진 상황을 만든다"
clean
dc up -d --wait mysql >/dev/null 2>&1
check "볼륨이 정말 비었다" "$(echo 'SHOW TABLES' | sql | wc -l | tr -d ' ')" 0
backup now deploy >"$WORK/log" 2>&1; check "빈 DB는 백업하지 않고, 있던 백업도 지우지 않는다" "$? $(count -deploy)" "0 $((N + 1))"
backup restore "$B" >"$WORK/log" 2>&1; check "새 볼륨에 그대로 되살린다" "$? $(fingerprint)" "0 $BEFORE"

[ $FAILED = 0 ] && echo "모두 통과" || { echo "실패가 있다. 마지막 실행 로그:"; cat "$WORK/log"; exit 1; }
