#!/bin/bash
# DB와 업로드 파일을 함께 백업하고 되돌린다. 되돌리는 순서는 README.md에 있다.
#
#   backup.sh watch                매일 새벽 4시 이후 한 번(compose의 backup 서비스)
#   backup.sh now <이름표>          지금 한 번(Jenkins가 배포 직전에 deploy로 부른다)
#   backup.sh list                 가진 백업 목록
#   backup.sh restore <백업> [--no-save]   그 시점으로 되돌린다
#   backup.sh healthy              26시간 안에 매일 백업이 있었는가(healthcheck)
#
# 백업 하나는 폴더 하나다 — db.sql.gz와 files/. 파일은 바뀐 것만 새로 담고 나머지는 이전 백업과
# 하드 링크로 나눠 쓴다. 폴더마다 완전한 사본이면서 자리는 한 벌만 차지한다.
#
# 함수로 감싸고 맨 끝에서 부르는 이유: 배포가 이 파일을 덮어써도 돌고 있던 bash가 바뀐 내용을
# 중간부터 읽지 않는다.
set -euo pipefail
umask 077   # 회원 연락처와 대화가 들어 있다. root만 읽는다.

BACKUPS=/backups
DATA=/data
KEEP_DAILY=14
KEEP_OTHER=5
MIN_FREE_MB=${MIN_FREE_MB:-2048}
COUNT_TABLES='SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()'
export MYSQL_PWD=$DB_PASSWORD

say() { echo "$(date '+%F %T') $*"; }
fail() { say "실패: $*" >&2; exit 1; }
sql() { mysql -h "$DB_HOST" -u "$DB_USERNAME" --default-character-set=utf8mb4 -N "$DB_NAME" "$@"; }

# 포스터 캐시는 원본 주소에서 다시 만들어지므로 뺀다.
list_files() { (cd "$1" && find . -path ./poster-cache -prune -o -type f -printf '%P\t%s\t%T@\n' | LC_ALL=C sort); }

# 백업을 임시 DB에 실제로 넣어 본다. 되살려 보지 않은 백업은 백업이 아니다.
# 네트워크를 열지 않는 별도 mysqld라 서비스 DB에는 닿지 않는다.
verify() {
    local dump=$1 want=$2 box pid got=실패
    rm -rf /tmp/verify.*   # 지난번에 중간에 꺼졌으면 남아 있다
    box=$(mktemp -d /tmp/verify.XXXXXX)
    chown mysql "$box"
    mysqld --no-defaults --initialize-insecure --user=mysql --datadir="$box/data" 2> "$box/log" \
        || { tail -5 "$box/log" >&2; rm -rf "$box"; return 1; }
    mysqld --no-defaults --user=mysql --datadir="$box/data" --socket="$box/sock" --pid-file="$box/pid" \
        --skip-networking --mysqlx=OFF --skip-log-bin --performance-schema=OFF \
        --innodb-buffer-pool-size=64M --innodb-flush-log-at-trx-commit=0 \
        --character-set-server=utf8mb4 --collation-server=utf8mb4_0900_ai_ci 2>> "$box/log" &
    pid=$!
    local inner=(env -u MYSQL_PWD mysql --no-defaults -uroot --socket="$box/sock" --default-character-set=utf8mb4 -N)
    for _ in $(seq 60); do "${inner[@]}" -e 'CREATE DATABASE restored' 2> /dev/null && break; sleep 1; done
    if gunzip -c "$dump" | "${inner[@]}" restored; then got=$("${inner[@]}" restored -e "$COUNT_TABLES"); fi
    kill "$pid" 2> /dev/null; wait "$pid" || true
    rm -rf "$box"
    [ "$got" != 실패 ] && [ "$got" -gt 0 ] && { [ -z "$want" ] || [ "$got" = "$want" ]; }
}

# DB를 먼저 뜨고 파일을 나중에 담는다. 그래야 DB가 가리키는 파일이 빠지지 않는다.
copy_files() {
    local to=$1 prev list
    list=$(mktemp -d)
    mkdir "$to" || return 1
    prev=$(find "$BACKUPS" -mindepth 2 -maxdepth 2 -path "$BACKUPS/2*/files" | sort | tail -1)
    list_files "$DATA" > "$list/now" || return 1
    if [ -n "$prev" ]; then list_files "$prev" > "$list/prev" || return 1; else : > "$list/prev"; fi
    # 담는 사이 지워지거나 쓰이는 중인 파일은 cp가 놓칠 수 있다. 끝까지 그대로 있던 파일만 아래에서 따진다.
    LC_ALL=C comm -12 "$list/now" "$list/prev" | cut -f1 | (cd "${prev:-/}" && xargs -r -d '\n' cp -al --parents -t "$to") || true
    LC_ALL=C comm -23 "$list/now" "$list/prev" | cut -f1 | (cd "$DATA" && xargs -r -d '\n' cp -a --parents -t "$to") || true
    list_files "$DATA" > "$list/after" || return 1
    list_files "$to" > "$list/copied" || return 1
    LC_ALL=C comm -12 "$list/now" "$list/after" | LC_ALL=C comm -23 - "$list/copied" > "$list/missing"
    if [ -s "$list/missing" ]; then head -3 "$list/missing" >&2; return 1; fi
    rm -rf "$list"
}

take() {
    local label=$1 free tables name
    tables=$(sql -e "$COUNT_TABLES") || fail "DB에 붙지 못했다"
    # 빈 DB를 백업하면 볼륨을 잘못 물린 날부터 멀쩡한 백업이 하나씩 밀려난다.
    if [ "$tables" = 0 ]; then say "표가 하나도 없어 백업하지 않는다"; return 0; fi
    # DB와 같은 디스크다. 백업이 디스크를 채우면 서비스가 멈춘다.
    free=$(df --output=avail -m "$BACKUPS" | tail -1)
    [ "$free" -ge "$MIN_FREE_MB" ] || fail "남은 디스크가 ${free}MB다(최소 ${MIN_FREE_MB}MB)"

    find "$BACKUPS" -maxdepth 1 -name '.partial-*' -mmin +1440 -exec rm -rf {} +
    name=$(date +%Y%m%d-%H%M%S)-$label
    PARTIAL=$BACKUPS/.partial-$name   # 다 되기 전에는 백업으로 보이지 않는다
    trap 'rm -rf "$PARTIAL"' EXIT
    mkdir "$PARTIAL" || fail "백업 폴더에 쓰지 못했다"
    mysqldump -h "$DB_HOST" -u "$DB_USERNAME" --single-transaction --quick --routines --events --hex-blob \
        --no-tablespaces --set-gtid-purged=OFF --default-character-set=utf8mb4 "$DB_NAME" \
        | gzip > "$PARTIAL/db.sql.gz" || fail "DB를 내려받지 못했다"
    verify "$PARTIAL/db.sql.gz" "$tables" || fail "내려받은 백업이 되살아나지 않는다"
    copy_files "$PARTIAL/files" || fail "업로드 파일을 다 담지 못했다"
    mv "$PARTIAL" "$BACKUPS/$name" || fail "백업에 이름을 붙이지 못했다"
    say "백업 완료: $name (표 $tables개, DB $(du -h "$BACKUPS/$name/db.sql.gz" | cut -f1), 파일 $(find "$BACKUPS/$name/files" -type f | wc -l)개)"
}

# 새 백업이 성공한 뒤에만 부른다. 백업이 계속 실패하는 동안 남은 것까지 지우지 않는다.
prune() {
    find "$BACKUPS" -mindepth 1 -maxdepth 1 -name '2*-daily' | sort -r | tail -n +$((KEEP_DAILY + 1)) | xargs -r rm -rf
    find "$BACKUPS" -mindepth 1 -maxdepth 1 -name '2*' ! -name '*-daily' | sort -r | tail -n +$((KEEP_OTHER + 1)) | xargs -r rm -rf
    find "$BACKUPS" -mindepth 1 -maxdepth 1 -name '2*' ! -name '*-daily' -mtime +"$KEEP_DAILY" -exec rm -rf {} +
}

# 백업 뒤에 실제로 나간 돈. DB를 되돌려도 은행과 카드사 기록은 그대로라서, 이미 보낸 정산이 "아직 안 보냄"으로
# 돌아가 또 이체된다. 백업 이름의 시각은 한국 시간이고 DB는 UTC다.
money_after() {
    local d=$1 since
    since=$(date -u -d "@$(date -d "${d:0:4}-${d:4:2}-${d:6:2} ${d:9:2}:${d:11:2}:${d:13:2}" +%s)" '+%F %T')
    sql -e "SELECT '이체', order_id, amount, provider_transaction_id, institution_tx_id FROM settlement WHERE provider_request_started_at >= '$since'
            UNION ALL SELECT '결제', listing_id, total_amount - points_used, provider_order_id, provider_payment_key FROM payment WHERE provider_payment_key IS NOT NULL AND updated_at >= '$since'
            UNION ALL SELECT '환불', payment_id, amount, provider_cancel_key, provider_idempotency_key FROM refund WHERE provider_cancel_key IS NOT NULL AND updated_at >= '$since'"
}

restore() {
    local from=$BACKUPS/$1 save=${2:-} others money
    [ -n "$1" ] && [ -f "$from/db.sql.gz" ] || fail "그런 백업이 없다: '$1' (list로 확인한다)"
    others=$(sql -e "SELECT COUNT(*) FROM information_schema.processlist WHERE user = '$DB_USERNAME' AND id <> CONNECTION_ID()" 2> /dev/null) \
        || fail "DB에 붙지 못했다"
    [ "$others" = 0 ] || fail "DB를 쓰는 연결이 ${others}개 있다. 백엔드를 먼저 멈춘다"
    verify "$from/db.sql.gz" "" || fail "이 백업은 되살아나지 않는다. 다른 백업을 고른다. 서비스 DB는 그대로다"
    money=$(money_after "$1") || money="(읽지 못했다. 은행과 토스 관리 화면에서 직접 확인한다)"
    if [ "$save" != --no-save ]; then
        (take before-restore) || fail "지금 상태를 저장하지 못해 멈췄다. 저장 없이 덮어쓰려면 끝에 --no-save를 붙인다"
        local saved; saved=$(find "$BACKUPS" -maxdepth 1 -name '2*-before-restore' | sort | tail -1)
        [ -z "$saved" ] || echo "$money" > "$saved/money-after-backup.tsv"
    fi

    # 표만 덮어쓰면 백업 뒤에 생긴 표가 남아, 다음 기동 때 Flyway가 같은 표를 또 만들다 멈춘다.
    local half="중간에 멈췄다. 백엔드를 켜지 말고 같은 명령을 끝에 --no-save를 붙여 다시 실행한다"
    sql -e "DROP DATABASE \`$DB_NAME\`; CREATE DATABASE \`$DB_NAME\`" || fail "$half"
    gunzip -c "$from/db.sql.gz" | sql || fail "$half"
    # 백업 뒤에 올라온 파일도 치운다. 메시지 번호가 되돌아가므로 남겨 두면 새 사진과 이름이 겹쳐 전송이 실패한다.
    find "$DATA" -mindepth 1 -maxdepth 1 ! -name poster-cache -exec rm -rf {} + || fail "$half"
    cp -a "$from/files/." "$DATA/" || fail "$half"
    say "되돌리기 완료: $1"
    [ -z "$money" ] || printf '\n이 백업 뒤에 실제로 나간 돈이다. 처리하기 전에는 스케줄러를 켜지 않는다(README.md "돈 맞추기").\n%s\n' "$money"
}

watch() {
    while :; do
        # 시각을 정해 자지 않고 매시간 "오늘 것이 있나"를 본다. 새벽에 꺼져 있었거나 실패했으면 다음 시간에 다시 한다.
        if ! compgen -G "$BACKUPS/2*-daily" > /dev/null \
            || { [ "$(date +%H)" -ge 4 ] && ! compgen -G "$BACKUPS/$(date +%Y%m%d)-*-daily" > /dev/null; }; then
            bash "$0" now daily || say "1시간 뒤 다시 한다"
        fi
        sleep 3600
    done
}

main() {
    case ${1:-} in
        watch) watch ;;
        now) take "${2:?이름표가 필요하다}"; prune ;;
        list) (cd "$BACKUPS" && find . -mindepth 1 -maxdepth 1 -name '2*' -printf '%P\n' | sort | while read -r b; do echo "$b  $(du -h "$b/db.sql.gz" | cut -f1)"; done) ;;
        restore) restore "${2:-}" "${3:-}" ;;
        healthy) [ -n "$(find "$BACKUPS" -maxdepth 1 -name '2*-daily' -mmin -1560)" ] ;;
        *) fail "쓰는 법: watch | now <이름표> | list | restore <백업> [--no-save] | healthy" ;;
    esac
}
main "$@"; exit
