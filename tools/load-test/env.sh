# 접속 정보. bash에서 source 한다(run.sh, run-app.sh, build-jar.sh, drive.py, relay_cost.py가 함께 읽는다).
#   LOADTEST_ENV=local (기본)  run.sh가 띄운 MySQL 8.4·RabbitMQ 4.3 컨테이너를 쓴다
#   LOADTEST_ENV=borrowed      이미 떠 있는 컨테이너를 빌려 쓴다. 값은 env.example.sh를 본다
#   LOADTEST_WORK              jar·로그·비밀값·표본·결과를 두는 곳(기본 tools/load-test/work)
LOADTEST_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LOADTEST_ENV="${LOADTEST_ENV:-local}"
LOADTEST_WORK="${LOADTEST_WORK:-$LOADTEST_DIR/work}"
mkdir -p "$LOADTEST_WORK"
LOADTEST_WORK="$(cd "$LOADTEST_WORK" && pwd)"
LOADTEST_LATENCY_SAMPLES="$LOADTEST_DIR/latency-samples-ms.txt"
LOADTEST_DB="${LOADTEST_DB:-getit_loadtest}"
LOADTEST_MOCKS="${LOADTEST_MOCKS:-4}"
APP_PORT=18765
MOCK_BASE_PORT=18766

# 비밀값은 이 기기에서 만든 임의 값이다. 리포의 .env는 읽지 않는다.
if [ ! -f "$LOADTEST_WORK/secrets.env" ]; then
  (umask 077; python3 -c 'import secrets
for k in ("JWT_SECRET","LOADTEST_LOCAL_DB_PASSWORD","LOADTEST_LOCAL_RABBIT_PASSWORD"): print(k + "=" + secrets.token_hex(32))' > "$LOADTEST_WORK/secrets.env")
fi
. "$LOADTEST_WORK/secrets.env"

case "$LOADTEST_ENV" in
  local)
    LOADTEST_MYSQL=ketit-loadtest-mysql
    LOADTEST_RABBIT=ketit-loadtest-rabbit
    DB_PORT="${LOADTEST_DB_PORT:-33417}"
    DB_PASSWORD="$LOADTEST_LOCAL_DB_PASSWORD"
    RABBIT_PORT="${LOADTEST_RABBIT_PORT:-35782}"
    RABBIT_USER=loadtest
    RABBIT_PASSWORD="$LOADTEST_LOCAL_RABBIT_PASSWORD"
    ;;
  borrowed)
    for v in LOADTEST_MYSQL LOADTEST_RABBIT LOADTEST_DB_PORT LOADTEST_DB_PASSWORD LOADTEST_RABBIT_PORT LOADTEST_RABBIT_USER LOADTEST_RABBIT_PASSWORD; do
      if [ -z "${!v:-}" ]; then echo "LOADTEST_ENV=borrowed에는 $v 가 필요하다(env.example.sh)" >&2; return 1; fi
    done
    DB_PORT="$LOADTEST_DB_PORT"
    DB_PASSWORD="$LOADTEST_DB_PASSWORD"
    RABBIT_PORT="$LOADTEST_RABBIT_PORT"
    RABBIT_USER="$LOADTEST_RABBIT_USER"
    RABBIT_PASSWORD="$LOADTEST_RABBIT_PASSWORD"
    ;;
  *) echo "LOADTEST_ENV는 local 또는 borrowed다: $LOADTEST_ENV" >&2; return 1 ;;
esac

# 테스트 전용 VAPID 키 쌍. backend/src/test/java/com/getit/notify/NotificationMqReliabilityTest.java에
# 이미 공개돼 있는 값을 그대로 옮겼다. 운영에서 쓰지 않는다.
VAPID_PUBLIC=BCE1z9Oi3ZtD-iVeyClm5Inib0p0JyMS3j-8x6zf6-7tB8LGtwkdrgBShUw22_N0eFQwrVJTb40Jx7RqeuUHDGo
VAPID_PRIVATE=0_VWi7SefKJPtV9Vl5FzQCGgKL9Gx9u0QBl1F5GUES4
VAPID_SUBJECT=https://example.test
