#!/usr/bin/env bash
# run-app.sh <jar> <push-concurrency> <relay-batch>   앱을 띄운다(이 도구가 띄운 이전 앱은 먼저 끈다)
# run-app.sh stop                                     이 도구가 띄운 앱만 끈다
# notify.push·notify.sms에 메시지나 소비자가 있으면 띄우지 않는다. 띄운 뒤 로그에 PRECONDITION_FAILED가
# 있거나 notify.push 소비자가 30초 안에 동시 발송 수가 되지 않으면 끄고 실패한다(루트 health에는 RabbitMQ가 없다).
# PID는 work/app.pid에 적는다. 그 PID의 명령줄이 기록해 둔 jar일 때만 끈다.
set -euo pipefail
. "$(dirname "$0")/env.sh"
pidfile="$LOADTEST_WORK/app.pid"
info="$LOADTEST_WORK/app.info"
marker="-Dloadtest.app=$LOADTEST_WORK"

stop_app() {
  [ -f "$pidfile" ] || return 0
  local pid jar cmd
  pid="$(cat "$pidfile")"
  jar="$(sed -n 's/^jar=//p' "$info" 2>/dev/null || true)"
  cmd="$(ps -ww -o command= -p "$pid" 2>/dev/null || true)"
  if [ -n "$cmd" ]; then
    if [ -n "$jar" ] && [[ "$cmd" == *"$marker -jar $jar"* ]]; then
      kill "$pid"
      for _ in $(seq 60); do kill -0 "$pid" 2>/dev/null || break; sleep 0.5; done
      if kill -0 "$pid" 2>/dev/null; then kill -9 "$pid"; fi
    else
      echo "app.pid의 PID $pid 는 이 도구의 앱이 아니라 건드리지 않는다" >&2
    fi
  fi
  rm -f "$pidfile"
}

if [ "${1:-}" = stop ]; then stop_app; exit 0; fi
[ $# -eq 3 ] || { echo "사용법: run-app.sh <jar> <push-concurrency> <relay-batch> | stop" >&2; exit 2; }
jar="$1"; [[ "$jar" = /* ]] || { if [ -f "$jar" ]; then jar="$PWD/$jar"; else jar="$LOADTEST_WORK/$jar"; fi; }
[ -f "$jar" ] || { echo "jar가 없다: $jar" >&2; exit 1; }
stop_app
queues() { PYTHONDONTWRITEBYTECODE=1 PYTHONPATH="$LOADTEST_DIR" python3 -c "import sys, drive; drive.$1" "${@:2}"; }
queues 'require_idle_queues(drive.load_env())'
python3 -c 'import socket,sys
s=socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind(("127.0.0.1",int(sys.argv[1])))' "$APP_PORT" 2>/dev/null \
  || { echo "포트 $APP_PORT 를 다른 프로세스가 쓰고 있다" >&2; exit 1; }
docker exec -e MYSQL_PWD="$DB_PASSWORD" "$LOADTEST_MYSQL" mysql -uroot -e "CREATE DATABASE IF NOT EXISTS $LOADTEST_DB"
mkdir -p "$LOADTEST_WORK/data"
log="$LOADTEST_WORK/app-$(date +%Y%m%d-%H%M%S).log"
java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"
java_bin="$(command -v "$java_bin")"
sha="$(python3 -c 'import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest()[:12])' "$jar")"
printf 'jar=%s\nconcurrency=%s\nrelay_batch=%s\nlog=%s\nsha=%s\n' "$jar" "$2" "$3" "$log" "$sha" > "$info"
trap 'rc=$?; if [ $rc -ne 0 ]; then [ -f "$log" ] && tail -30 "$log" >&2; stop_app; fi' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP
cd "$LOADTEST_WORK"
# env -i: 셸에 남아 있을 수 있는 제공자 키(솔라피·토스 등)가 앱에 들어가지 않게 한다.
nohup env -i PATH="$PATH" HOME="$HOME" LANG=C.UTF-8 TZ="${TZ:-Asia/Seoul}" \
  DB_HOST=127.0.0.1 DB_PORT="$DB_PORT" DB_NAME="$LOADTEST_DB" DB_USERNAME=root DB_PASSWORD="$DB_PASSWORD" \
  SERVER_PORT="$APP_PORT" SERVER_ADDRESS=127.0.0.1 \
  GETIT_NOTIFICATION_PUSH_CONCURRENCY="$2" GETIT_NOTIFICATION_RELAYBATCH="$3" \
  JWT_SECRET="$JWT_SECRET" GETIT_SCHEDULING_ENABLED=true \
  GETIT_PUSH_VAPID_PUBLIC_KEY="$VAPID_PUBLIC" GETIT_PUSH_VAPID_PRIVATE_KEY="$VAPID_PRIVATE" GETIT_PUSH_VAPID_SUBJECT="$VAPID_SUBJECT" \
  GETIT_EVIDENCE_ROOT="$LOADTEST_WORK/data/evidence" CHAT_IMAGE_DIR="$LOADTEST_WORK/data/chat" USER_IMAGE_DIR="$LOADTEST_WORK/data/user" \
  SPRING_RABBITMQ_HOST=127.0.0.1 SPRING_RABBITMQ_PORT="$RABBIT_PORT" SPRING_RABBITMQ_USERNAME="$RABBIT_USER" SPRING_RABBITMQ_PASSWORD="$RABBIT_PASSWORD" \
  "$java_bin" -Xmx1g "$marker" -jar "$jar" > "$log" 2>&1 < /dev/null &
pid=$!
echo "$pid" > "$pidfile"
for _ in $(seq 180); do
  kill -0 "$pid" 2>/dev/null || { echo "앱이 기동 중에 죽었다. 로그: $log" >&2; exit 1; }
  if python3 -c 'import sys,urllib.request as u
o=u.build_opener(u.ProxyHandler({})); sys.exit(0 if b"UP" in o.open(sys.argv[1],timeout=2).read() else 1)' "http://127.0.0.1:$APP_PORT/actuator/health" 2>/dev/null; then
    precondition() {
      if grep -q PRECONDITION_FAILED "$log"; then
        echo "큐 선언이 거절됐다(PRECONDITION_FAILED). 기존 큐의 인자가 이 jar와 다르다. 로그: $log" >&2; return 1
      fi
    }
    precondition || exit 1
    queues 'wait_consumers(drive.load_env(), int(sys.argv[1]))' "$2" || { precondition; exit 1; }
    precondition || exit 1
    echo "기동 완료 pid=$pid concurrency=$2 relay-batch=$3 jar_sha=$sha log=$log"; exit 0
  fi
  sleep 1
done
echo "180초 안에 기동하지 못했다. 로그: $log" >&2
exit 1
