#!/usr/bin/env bash
# 부하 측정 도구의 진입점. 쓰는 법은 README.md.
#   run.sh smoke                          컨테이너 기동, HEAD 빌드, 짧은 accept 1회, 전부 정리. ok=true일 때만 0
#   run.sh up                             컨테이너를 띄운다(borrowed면 접속만 확인한다)
#   run.sh app <jar> <동시 발송> <relay-batch> | app stop
#   run.sh drive --mode ... --tag ...     drive.py
#   run.sh cost --seconds <초>            relay_cost.py
#   run.sh down                           이 도구가 띄운 것을 끄고 지운다
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
load_env() { . "$here/env.sh"; }
label=ketit.loadtest

owner() { docker inspect -f "{{index .Config.Labels \"$label\"}}" "$1" 2>/dev/null; }
exists() { docker container inspect "$1" >/dev/null 2>&1; }

start_container() { # <이름> <docker run 인자...>
  local name="$1"; shift
  if exists "$name"; then
    [ "$(owner "$name")" = "$LOADTEST_WORK" ] || { echo "컨테이너 $name 이 이미 있고 이 작업 폴더의 것이 아니다" >&2; exit 1; }
    docker start "$name" >/dev/null
  else
    docker run -d --name "$name" --label "$label=$LOADTEST_WORK" "$@" >/dev/null
  fi
}

wait_for() { # <설명> <명령...>
  local what="$1"; shift
  for _ in $(seq 90); do "$@" >/dev/null 2>&1 && return 0; sleep 2; done
  echo "$what 이(가) 180초 안에 준비되지 않았다" >&2; exit 1
}

up() {
  if [ "$LOADTEST_ENV" = local ]; then
    start_container "$LOADTEST_MYSQL" --memory 1g -p "127.0.0.1:$DB_PORT:3306" -e MYSQL_ROOT_PASSWORD="$DB_PASSWORD" mysql:8.4
    start_container "$LOADTEST_RABBIT" --memory 512m -p "127.0.0.1:$RABBIT_PORT:5672" \
      -e RABBITMQ_DEFAULT_USER="$RABBIT_USER" -e RABBITMQ_DEFAULT_PASS="$RABBIT_PASSWORD" rabbitmq:4.3-management-alpine
  fi
  # -h127.0.0.1: 초기화 중의 임시 서버는 TCP를 열지 않는다
  wait_for MySQL docker exec -e MYSQL_PWD="$DB_PASSWORD" "$LOADTEST_MYSQL" mysql -uroot -h127.0.0.1 -e 'SELECT 1'
  wait_for RabbitMQ docker exec "$LOADTEST_RABBIT" rabbitmqctl -q await_startup
  echo "준비됨: $LOADTEST_MYSQL, $LOADTEST_RABBIT"
}

stop_mocks() { # drive.py가 강제 종료돼 남은 모의 서버. 명령줄이 이 폴더의 fake_push.py일 때만 끈다
  local pid
  [ -f "$LOADTEST_WORK/mocks.pid" ] || return 0
  while read -r pid; do
    case "$(ps -ww -o command= -p "$pid" 2>/dev/null)" in *"$here/fake_push.py"*) kill "$pid" || true ;; esac
  done < "$LOADTEST_WORK/mocks.pid"
  rm -f "$LOADTEST_WORK/mocks.pid"
}

down() {
  local c tree repo
  "$here/run-app.sh" stop || true
  stop_mocks
  repo="$(git -C "$here" rev-parse --show-toplevel)"
  for tree in "$LOADTEST_WORK"/build-*; do
    [ -d "$tree" ] || continue
    git -C "$repo" worktree remove --force "$tree" 2>/dev/null || { rm -rf "$tree"; git -C "$repo" worktree prune; }
  done
  if [ "$LOADTEST_ENV" = local ]; then
    for c in "$LOADTEST_MYSQL" "$LOADTEST_RABBIT"; do
      if exists "$c" && [ "$(owner "$c")" = "$LOADTEST_WORK" ]; then docker rm -f -v "$c" >/dev/null; fi
    done
  fi
}

smoke() {
  [ "$LOADTEST_ENV" = local ] || { echo "smoke는 LOADTEST_ENV=local에서만 돈다" >&2; exit 2; }
  # smoke는 띄운 것을 전부 지우므로, 이미 떠 있는 것이 있으면 시작하지 않는다
  for c in "$LOADTEST_MYSQL" "$LOADTEST_RABBIT"; do
    ! exists "$c" || { echo "컨테이너 $c 이 이미 있다. 쓰던 것이면 run.sh down 뒤에 다시 돌린다" >&2; exit 1; }
  done
  if [ -f "$LOADTEST_WORK/app.pid" ] && kill -0 "$(cat "$LOADTEST_WORK/app.pid")" 2>/dev/null; then
    echo "앱이 떠 있다. run.sh down 뒤에 다시 돌린다" >&2; exit 1
  fi
  trap 'rc=$?; trap "" INT TERM HUP; echo "정리한다"; down; exit $rc' EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM
  trap 'exit 129' HUP
  up
  "$here/build-jar.sh" HEAD smoke.jar
  "$here/run-app.sh" "$LOADTEST_WORK/smoke.jar" 5 20
  python3 "$here/drive.py" --mode accept --rate 70 --seconds 5 --tag smoke
  echo "smoke 통과. 결과: $LOADTEST_WORK/results.jsonl"
}

cmd="${1:-}"; [ $# -eq 0 ] || shift
case "$cmd" in
  smoke) load_env; smoke ;;
  up)    load_env; up ;;
  app)   exec "$here/run-app.sh" "$@" ;;
  drive) exec python3 "$here/drive.py" "$@" ;;
  cost)  exec python3 "$here/relay_cost.py" "$@" ;;
  down)  load_env; down ;;
  *) sed -n '2,8p' "$0" >&2; exit 2 ;;
esac
