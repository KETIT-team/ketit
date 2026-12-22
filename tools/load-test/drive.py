#!/usr/bin/env python3
"""알림 처리량 측정. 앱은 `run.sh app`으로 먼저 띄운다. 모의 푸시 서버는 이 스크립트가 띄우고 끈다.

  run.sh drive --mode burst|bulk|accept|insert [--rate 초당] [--seconds 초] [--size 건] [--runs n] --tag 이름

앱(PID)마다 첫 측정 전에 예열 회차를 돌린다(결과에 warmup=true, 집계에서 뺀다).
accept·burst 앞은 accept 140/s 10초, bulk·insert 앞은 bulk 2,000줄. accept 예열은 bulk 예열을 겸한다.

  burst   매물 1개, 제안 --size개(기본 10001), 수락 1회
  bulk    아웃박스에 --size줄(기본 20000)을 한 트랜잭션으로 넣는다
  accept  제안 70개짜리 매물을 초당 rate/70개씩 정한 시각에 수락한다(앞 응답을 기다리지 않는다)
  insert  아웃박스에 초당 rate줄을 0.1초마다 나눠 넣는다. 70줄 중 1줄은 priority=1

회원 한 명이 회차마다 알림을 정확히 한 건 받는다. 유실·중복은 모의 서버 기록을 회원 번호로 센다.
지연의 시작 시각: accept·burst는 그 매물의 수락 응답이 돌아온 때, bulk·insert는 그 줄의 커밋이 돌아온 때.
응답보다 알림이 먼저 닿으면 음수가 될 수 있다. 끝은 모의 서버가 201을 돌려준 때다.
"""
import argparse, base64, collections, hashlib, hmac, json, math, os, secrets, socket, struct, subprocess
import signal, sys, threading, time, urllib.request, uuid
from concurrent.futures import ThreadPoolExecutor

SRC = os.path.dirname(os.path.abspath(__file__))
SELLER, BASE_USER, SEEDED = 9_000_000, 9_100_000, 46_200
PERF_ID = SESSION_ID = 9_000_000
GROUP = 70
WINDOW = (30.0, 60.0)  # 적체를 보는 유입 구간(초). --window는 짧은 확인용
HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}))  # 프록시 환경 변수를 타지 않는다


class Fail(Exception):
    pass


def load_env():
    r = subprocess.run(["bash", "-c", 'set -a; . "$1" && env -0', "_", SRC + "/env.sh"], capture_output=True)
    if r.returncode:
        raise SystemExit("env.sh를 읽지 못했다: " + r.stderr.decode()[:400])
    return dict(x.split("=", 1) for x in r.stdout.decode().split("\0") if "=" in x)


def mysql_cmd(cfg, *extra):
    return ["docker", "exec", "-i", "-e", "MYSQL_PWD=" + cfg["DB_PASSWORD"], cfg["LOADTEST_MYSQL"], "mysql", "-uroot",
            "-N", "-B", "--default-character-set=utf8mb4", *extra, cfg["LOADTEST_DB"]]


def sql(cfg, q):
    r = subprocess.run(mysql_cmd(cfg), input=q, capture_output=True, text=True)
    if r.returncode:
        raise Fail("SQL 실패: " + r.stderr[:400])
    return r.stdout.strip()


class Session:
    """계속 열어 두는 mysql 클라이언트 하나. 마지막에 한 줄을 돌려주는 SQL만 보낸다."""

    def __init__(self, cfg):
        self.p = subprocess.Popen(mysql_cmd(cfg, "--unbuffered"), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                  stderr=subprocess.PIPE, text=True)

    def one(self, q):
        self.p.stdin.write(q.rstrip("; \n") + ";\n")
        self.p.stdin.flush()
        line = self.p.stdout.readline()
        if not line:
            raise Fail("mysql 세션이 끊겼다: " + self.p.stderr.read()[:300])
        return line.strip()

    def close(self):
        try:
            self.p.stdin.close()
            self.p.wait(10)
        except Exception:
            self.p.kill()


class QueueCounter:
    """AMQP queue.declare(passive)로 큐에 대기 중인(ready) 건수를 읽는다. 연결 하나를 계속 써서 부담이 거의 없다.
    소비자가 쥐고 있는(unacked) 건수는 빠진다 — 소비자 수를 넘지 않는다."""

    def __init__(self, cfg):
        self.s = socket.create_connection(("127.0.0.1", int(cfg["RABBIT_PORT"])), timeout=10)
        self.f = self.s.makefile("rb")
        self.s.sendall(b"AMQP\x00\x00\x09\x01")
        self._expect(10, 10)
        auth = f"\0{cfg['RABBIT_USER']}\0{cfg['RABBIT_PASSWORD']}".encode()
        self._send(0, 10, 11, struct.pack(">I", 0) + self._short("PLAIN") + struct.pack(">I", len(auth)) + auth
                   + self._short("en_US"))
        self._expect(10, 30)
        self._send(0, 10, 31, struct.pack(">HIH", 1, 131072, 0))  # channel-max 1, heartbeat 0
        self._send(0, 10, 40, self._short("/") + self._short("") + b"\0")
        self._expect(10, 41)
        self._send(1, 20, 10, self._short(""))
        self._expect(20, 11)

    @staticmethod
    def _short(s):
        return bytes([len(s)]) + s.encode()

    def _send(self, ch, cls, meth, args):
        payload = struct.pack(">HH", cls, meth) + args
        self.s.sendall(struct.pack(">BHI", 1, ch, len(payload)) + payload + b"\xce")

    def _expect(self, cls, meth):
        head = self.f.read(7)
        if len(head) < 7:
            raise Fail("RabbitMQ 연결이 끊겼다")
        size = struct.unpack(">BHI", head)[2]
        body = self.f.read(size + 1)[:-1]
        got = struct.unpack(">HH", body[:4])
        if got != (cls, meth):
            raise Fail(f"RabbitMQ 응답 {got}, 기대 {(cls, meth)}: {body[4:200]!r}")
        return body[4:]

    def declare_ok(self, name="notify.push"):
        """(대기 건수, 소비자 수)"""
        self._send(1, 50, 10, struct.pack(">H", 0) + self._short(name) + b"\x01" + struct.pack(">I", 0))
        body = self._expect(50, 11)
        return struct.unpack(">II", body[1 + body[0]:9 + body[0]])

    def ready(self):
        return self.declare_ok()[0]

    def close(self):
        self.s.close()


def queue_states(cfg, names=("notify.push", "notify.sms")):
    """{큐: (대기 건수, 소비자 수)}. 아직 없는 큐는 뺀다. rabbitmqctl의 quorum 큐 건수는 늦을 수 있어
    이름만 rabbitmqctl로 확인하고 값은 AMQP로 읽는다."""
    r = subprocess.run(["docker", "exec", cfg["LOADTEST_RABBIT"], "rabbitmqctl", "-q", "list_queues", "name",
                        "--no-table-headers"], capture_output=True, text=True, timeout=60)
    if r.returncode:
        raise Fail("큐 목록을 읽지 못했다: " + r.stderr[:200])
    have = set(r.stdout.split())
    out = {}
    q = QueueCounter(cfg)
    try:
        for name in names:
            if name in have:
                out[name] = q.declare_ok(name)
    finally:
        q.close()
    return out


def require_idle_queues(cfg, wait=5):
    """run-app.sh가 앱을 띄우기 전에 부른다. 메시지나 소비자가 있으면 끝낸다."""
    end = time.time() + wait  # 방금 끈 앱의 소비자가 빠지는 시간
    while True:
        bad = {k: v for k, v in queue_states(cfg).items() if v != (0, 0)}
        if not bad:
            return
        if time.time() > end:
            raise SystemExit("앱을 띄우지 않는다: " + ", ".join(
                f"{k} 대기 {m}건 소비자 {c}개" for k, (m, c) in bad.items()))
        time.sleep(0.5)


def wait_consumers(cfg, want, timeout=30):
    """notify.push 소비자 수가 want가 될 때까지 기다린다."""
    end = time.time() + timeout
    while True:
        got = queue_states(cfg, ("notify.push",)).get("notify.push", (0, 0))[1]
        if got == want:
            return
        if time.time() > end:
            raise SystemExit(f"notify.push 소비자가 {timeout}초 안에 {want}개가 되지 않았다(지금 {got}개)")
        time.sleep(1)


def parse_pid_stat(text, hz):
    """/proc/<pid>/stat → 누적 CPU 초(utime + stime)."""
    f = text.rsplit(")", 1)[1].split()
    return (int(f[11]) + int(f[12])) / hz


def parse_proc_stat(text):
    """/proc/stat 첫 줄 → (바쁜 틱, 전체 틱). idle과 iowait는 한가한 것으로 센다. guest는 user에 이미 들어 있다."""
    f = [int(x) for x in text.split("\n", 1)[0].split()[1:9]]
    return sum(f) - f[3] - f[4], sum(f)


def parse_cgroup_cpu(text):
    """cgroup v2 cpu.stat → 누적 CPU 초."""
    return int(dict(l.split() for l in text.splitlines())["usage_usec"]) / 1e6


def proc_cpu(pid):
    """프로세스 누적 CPU 초."""
    if sys.platform.startswith("linux"):
        return parse_pid_stat(open(f"/proc/{pid}/stat").read(), os.sysconf("SC_CLK_TCK"))
    out = subprocess.check_output(["ps", "-o", "cputime=", "-p", str(pid)], text=True).strip()
    total = 0.0
    for part in out.replace("-", ":").split(":"):
        total = total * 60 + float(part)
    return total


def container_cpu(name):
    out = subprocess.check_output(["docker", "exec", name, "cat", "/sys/fs/cgroup/cpu.stat"], text=True)
    return parse_cgroup_cpu(out)


class Mocks:
    def __init__(self, cfg):
        self.cfg = cfg
        base = int(cfg["MOCK_BASE_PORT"])
        self.ports = [base + i for i in range(int(cfg["LOADTEST_MOCKS"]))]
        self.procs = []

    def __enter__(self):
        for port in self.ports:  # 남이 쓰는 포트면 그 서버에 붙지 않고 멈춘다
            with socket.socket() as s:
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                try:
                    s.bind(("127.0.0.1", port))
                except OSError:
                    raise SystemExit(f"포트 {port}를 다른 프로세스가 쓰고 있다")
        try:
            for port in self.ports:
                self.procs.append(subprocess.Popen([sys.executable, SRC + "/fake_push.py", "--port", str(port),
                                                    "--samples", self.cfg["LOADTEST_LATENCY_SAMPLES"]]))
                with open(self.pidfile(), "w") as f:
                    f.write("".join(f"{p.pid}\n" for p in self.procs))
            end = time.time() + 15
            while True:
                self.check()
                try:
                    self.count()
                    return self
                except OSError:
                    if time.time() > end:
                        raise Fail("모의 서버가 뜨지 않았다")
                    time.sleep(0.2)
        except BaseException:
            self.__exit__()
            raise

    def __exit__(self, *_):
        for p in self.procs:
            p.terminate()
        for p in self.procs:
            try:
                p.wait(10)
            except subprocess.TimeoutExpired:
                p.kill()
        if self.procs and os.path.exists(self.pidfile()):
            os.remove(self.pidfile())

    def pidfile(self):
        return self.cfg["LOADTEST_WORK"] + "/mocks.pid"

    def check(self):
        if any(p.poll() is not None for p in self.procs):
            raise Fail("모의 서버가 죽었다")

    def _get(self, port, path):
        with HTTP.open(f"http://127.0.0.1:{port}{path}", timeout=60) as r:
            return r.read()

    def count(self, key="n"):
        """n은 받은 건수, users는 중복을 뺀 회원 수(회원은 프로세스 하나에만 간다)."""
        return sum(json.loads(self._get(p, "/count"))[key] for p in self.ports)

    def reset(self):
        for p in self.ports:
            self._get(p, "/reset")

    def records(self):
        return [x for p in self.ports for x in json.loads(self._get(p, "/stats"))["rec"]]

    def cpu(self):
        return sum(proc_cpu(p.pid) for p in self.procs)


def app_state(cfg):
    work = cfg["LOADTEST_WORK"]
    try:
        pid = int(open(work + "/app.pid").read())
        info = dict(l.rstrip("\n").split("=", 1) for l in open(work + "/app.info") if "=" in l)
    except OSError:
        raise SystemExit("앱이 없다. run.sh app으로 먼저 띄운다")
    if not alive(pid, info["jar"]):
        raise SystemExit("app.pid의 프로세스가 앱이 아니다. run.sh app으로 다시 띄운다")
    return pid, info


def alive(pid, jar):
    r = subprocess.run(["ps", "-ww", "-o", "command=", "-p", str(pid)], capture_output=True, text=True)
    return f"-jar {jar}" in r.stdout


def preflight(cfg):
    """하나라도 어긋나면 아무것도 보내지 않고 멈춘다."""
    bad = []
    n = sql(cfg, "SELECT COUNT(*) FROM push_subscription WHERE BINARY LEFT(endpoint,17) <> 'http://127.0.0.1:';")
    if n != "0":
        bad.append(f"http://127.0.0.1: 로 시작하지 않는 push_subscription {n}건")
    n = sql(cfg, "SELECT COUNT(*) FROM `user` WHERE phone_number IS NOT NULL;")
    if n != "0":
        bad.append(f"phone_number가 있는 회원 {n}명")
    n = sql(cfg, "SELECT COUNT(*) FROM notification_delivery;")
    if n != "0":
        bad.append(f"아웃박스 {n}줄")
    r = subprocess.run(["docker", "exec", cfg["LOADTEST_RABBIT"], "rabbitmqctl", "-q", "list_queues", "name", "messages",
                        "--no-table-headers"], capture_output=True, text=True, timeout=60)
    queues = dict(l.split() for l in r.stdout.splitlines() if len(l.split()) == 2)
    if r.returncode or "notify.push" not in queues:
        bad.append("notify.push 큐를 읽지 못했다: " + r.stderr[:200])
    elif queues["notify.push"] != "0":
        bad.append(f"notify.push {queues['notify.push']}건")
    # rabbitmqctl의 quorum 큐 건수는 몇 초 늦을 수 있어 AMQP로 한 번 더 본다
    q = QueueCounter(cfg)
    try:
        ready, consumers = q.declare_ok()
    finally:
        q.close()
    if ready:
        bad.append(f"notify.push 대기 {ready}건")
    want = int(app_state(cfg)[1]["concurrency"])
    if consumers != want:
        bad.append(f"notify.push 소비자 {consumers}개(이 앱은 {want}개여야 한다. 다른 앱이 같은 큐를 쓰는지 확인)")
    if bad:
        raise SystemExit("시작하지 않는다: " + "; ".join(bad))


def b64(b):
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


def seed(cfg, n):
    """판매자 1명, 공연·회차 1개, 회원 n명과 구독. 이미 있으면 건너뛴다."""
    ports, base = int(cfg["LOADTEST_MOCKS"]), int(cfg["MOCK_BASE_PORT"])
    ok = sql(cfg, f"SELECT COUNT(*) FROM push_subscription WHERE user_id BETWEEN {BASE_USER} AND {BASE_USER + n - 1} "
                  f"AND endpoint = CONCAT('http://127.0.0.1:', {base} + user_id % {ports}, '/p/', user_id);")
    if int(ok) == n:
        return 0.0
    t = time.time()
    now = "UTC_TIMESTAMP(6)"
    p256dh, auth = cfg["VAPID_PUBLIC"], b64(secrets.token_bytes(16))  # 모의 서버는 복호화하지 않는다. 유효한 P-256 점이면 된다
    q = ["SET autocommit=0;",
         f"DELETE FROM push_subscription WHERE user_id >= {BASE_USER};",
         f"INSERT IGNORE INTO `user`(id,email,password_hash,nickname,created_at,updated_at) VALUES "
         f"({SELLER},'loadtest-seller@example.test','x','loadtest판매자',{now},{now});",
         f"INSERT IGNORE INTO performance(id,kopis_id,title,starts_on,ends_on,created_at,updated_at) VALUES "
         f"({PERF_ID},'LOADTEST-1','부하 측정 공연','2027-01-01','2027-12-31',{now},{now});",
         f"INSERT IGNORE INTO performance_session(id,performance_id,starts_at,created_at) VALUES "
         f"({SESSION_ID},{PERF_ID},'2027-06-01 10:00:00',{now});"]
    for lo in range(BASE_USER, BASE_USER + n, 2000):
        us = range(lo, min(lo + 2000, BASE_USER + n))
        q.append("INSERT IGNORE INTO `user`(id,email,password_hash,nickname,created_at,updated_at) VALUES "
                 + ",".join(f"({u},'load{u}@example.test','x','load{u}',{now},{now})" for u in us) + ";")
        q.append("INSERT INTO push_subscription(user_id,endpoint,p256dh,auth,created_at) VALUES "
                 + ",".join(f"({u},'http://127.0.0.1:{base + u % ports}/p/{u}','{p256dh}','{auth}',{now})" for u in us) + ";")
    q.append("COMMIT;")
    sql(cfg, "\n".join(q))
    return time.time() - t


def jwt(cfg, uid):
    now = int(time.time())
    m = b64(b'{"alg":"HS256"}') + "." + b64(json.dumps({"iss": "getit", "sub": str(uid), "iat": now, "exp": now + 7200,
        "jti": str(uuid.uuid4()), "role": "USER", "typ": "access"}).encode())
    return m + "." + b64(hmac.new(cfg["JWT_SECRET"].encode(), m.encode(), hashlib.sha256).digest())


class Load:
    """한 회차의 부하. start[회원]=지연 시작 시각, group[회원]=매물(또는 70줄 묶음), accepted=수락 알림을 받는 회원."""

    def __init__(self, cfg):
        self.cfg = cfg
        self.start, self.group, self.accepted = {}, {}, set()
        self.users, self.errors, self.accept_s, self.listings = [], [], [], []
        self.inflow_t0 = None
        self.commits = []  # (커밋을 확인한 시각, 그때 생긴 알림 수)
        self.send_lag_max = 0.0


def prepare_offers(load, groups):
    """매물 len(groups)개와 제안을 만들고 [(매물, 수락할 제안 id, 회원들)]을 돌려준다."""
    cfg = load.cfg
    first = int(sql(cfg, "SELECT COALESCE(MAX(id),9000000)+1 FROM listing;"))
    ids = [first + i for i in range(len(groups))]
    load.listings = ids
    now = "UTC_TIMESTAMP(6)"
    q = ["SET autocommit=0;"]
    q.append("INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,seat_numbers,"
             "seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at) VALUES "
             + ",".join(f"({l},{SELLER},{SESSION_ID},'NORMAL',1,'RESERVED','VIP',1,'A','12','[8]',FALSE,'[\"PIN\"]',"
                        f"100000,100000,TRUE,'AVAILABLE',0,{now},{now})" for l in ids) + ";")
    rows = [f"({l},{u},90000,'PENDING',{now},{now})" for l, g in zip(ids, groups) for u in g]
    for i in range(0, len(rows), 2000):
        q.append("INSERT INTO price_offer(listing_id,buyer_id,offered_price,status,created_at,updated_at) VALUES "
                 + ",".join(rows[i:i + 2000]) + ";")
    q.append("COMMIT;")
    sql(cfg, "\n".join(q))
    pairs = ",".join(f"({l},{g[0]})" for l, g in zip(ids, groups))
    offers = dict(l.split("\t") for l in sql(cfg, f"SELECT listing_id,id FROM price_offer WHERE (listing_id,buyer_id) IN ({pairs});").splitlines())
    return [(l, int(offers[str(l)]), g) for l, g in zip(ids, groups)]


def run_accepts(load, jobs, interval):
    """정한 시각마다 수락 요청을 보낸다. 앞 요청의 응답을 기다리지 않는다."""
    token = jwt(load.cfg, SELLER)
    url = f"http://127.0.0.1:{load.cfg['APP_PORT']}/api/price-offers/"

    def accept(job, due):
        listing, offer, users = job
        t_sent = time.time()
        load.send_lag_max = max(load.send_lag_max, t_sent - due)
        req = urllib.request.Request(f"{url}{offer}/accept", data=b'{"listingVersion":0}', method="POST",
                                     headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"})
        try:
            with HTTP.open(req, timeout=600) as r:
                r.read()
                if r.status != 200:
                    raise Fail(f"HTTP {r.status}")
        except Exception as e:
            body = e.read()[:200].decode(errors="replace") if hasattr(e, "read") else ""
            load.errors.append(f"listing {listing}: {e} {body}".strip())
            return
        t1 = time.time()
        load.accept_s.append(t1 - t_sent)
        load.commits.append((t1, len(users)))
        for u in users:
            load.start[u] = t1

    with ThreadPoolExecutor(max_workers=min(len(jobs), 800)) as pool:
        load.inflow_t0 = time.time()
        for i, job in enumerate(jobs):
            due = load.inflow_t0 + i * interval
            time.sleep(max(0, due - time.time()))
            pool.submit(accept, job, due)


def delivery_insert(rows):
    """rows: [(회원, priority)] → 아웃박스 INSERT 문들."""
    now = "UTC_TIMESTAMP(6)"
    return ["INSERT INTO notification_delivery(user_id,channel,title,body,path,priority,delivery_key,next_attempt_at,created_at) VALUES "
            + ",".join(f"({u},'WEB_PUSH','가격제안이 거절되었습니다','다른 가격으로 다시 제안할 수 있습니다.','/my/offers',{p},UUID(),{now},{now})"
                       for u, p in rows[i:i + 2000]) for i in range(0, len(rows), 2000)]


def run_bulk(load):
    q = ["SET autocommit=0"] + delivery_insert([(u, 0) for u in load.users]) + ["COMMIT", "SELECT 1"]
    s = Session(load.cfg)
    try:
        load.inflow_t0 = time.time()
        s.one(";\n".join(q))
    finally:
        s.close()
    t = time.time()
    load.commits.append((t, len(load.users)))
    for u in load.users:
        load.start[u] = t
        load.group[u] = 0


def run_insert(load, rate):
    s = Session(load.cfg)
    try:
        load.inflow_t0 = time.time()
        done, tick, total = 0, 0, len(load.users)
        while done < total:
            tick += 1
            due = load.inflow_t0 + (tick - 1) * 0.1
            time.sleep(max(0, due - time.time()))
            load.send_lag_max = max(load.send_lag_max, time.time() - due)
            upto = min(total, round(rate * tick * 0.1))
            if upto <= done:
                continue
            rows = [(load.users[i], 1 if i % GROUP == 0 else 0) for i in range(done, upto)]
            s.one(";\n".join(["SET autocommit=0"] + delivery_insert(rows) + ["COMMIT", "SELECT 1"]))
            t = time.time()
            load.commits.append((t, upto - done))
            for i in range(done, upto):
                u = load.users[i]
                load.start[u] = t
                load.group[u] = i // GROUP
                if i % GROUP == 0:
                    load.accepted.add(u)
            done = upto
    finally:
        s.close()


def inflow_rate(commits):
    """전체 유입 속도. 첫 커밋 뒤에 생긴 알림 수 ÷ 첫 커밋~마지막 커밋. 커밋이 한 번뿐이면 None."""
    c = sorted(commits)
    if len(c) < 2 or c[-1][0] <= c[0][0]:
        return None
    return sum(n for _, n in c[1:]) / (c[-1][0] - c[0][0])


def window_rate(commits, t0, lo, hi):
    """유입 구간 [t0+lo, t0+hi)에 커밋된 알림 수 ÷ 구간 길이."""
    return sum(n for t, n in commits if lo <= t - t0 < hi) / (hi - lo)


def relay_rate(samples):
    """아웃박스 최댓값 → 0의 배출 속도. 시작은 최댓값이 마지막으로 보인 표본이라 릴레이가 깨기 전 대기는 빠진다."""
    if not samples:
        return None
    peak = max(s["outbox"] for s in samples)
    if not peak:
        return None
    first = next(i for i, s in enumerate(samples) if s["outbox"] == peak)
    end = next((s for s in samples[first + 1:] if s["outbox"] == 0), None)
    if not end:
        return None
    start = max(s["t"] for s in samples[first:] if s["outbox"] == peak and s["t"] < end["t"])
    return round(peak / (end["t"] - start), 1)


def busy_pct(samples, t_from, t_to):
    """구간 안 첫 표본과 마지막 표본 사이의 기기 전체 CPU 사용률. /proc/stat이 없으면 None."""
    s = [x["stat"] for x in samples if x.get("stat") and t_from <= x["t"] <= t_to]
    if len(s) < 2 or s[-1][1] == s[0][1]:
        return None
    return round(100 * (s[-1][0] - s[0][0]) / (s[-1][1] - s[0][1]), 1)


def sampler(cfg, mocks, stop, ready, out, pid, jar, interval):
    """interval초마다 아웃박스 줄 수, 큐 대기 건수, 모의 서버 수신 건수를 적는다."""
    db = q = None
    try:
        db, q = Session(cfg), QueueCounter(cfg)
        nxt = time.time()
        while not stop.is_set():
            t = time.time()
            try:
                stat = parse_proc_stat(open("/proc/stat").read()) if sys.platform.startswith("linux") else None
                out.append(dict(t=t, outbox=int(db.one("SELECT COUNT(*) FROM notification_delivery")),
                                queue=q.ready(), sent=mocks.count(), app=alive(pid, jar), stat=stat))
            except Exception as e:
                out.append(dict(t=t, error=str(e)[:200]))
            ready.set()
            nxt += interval
            stop.wait(max(0, nxt - time.time()))
    except Exception as e:
        out.append(dict(t=time.time(), error=str(e)[:200]))
    finally:
        ready.set()
        for x in (db, q):
            if x:
                x.close()


def pct(values, p):
    """nearest-rank."""
    if not values:
        return None
    v = sorted(values)
    return round(v[max(0, math.ceil(p / 100 * len(v)) - 1)], 3)


def slope(points):
    n = len(points)
    mx, my = sum(x for x, _ in points) / n, sum(y for _, y in points) / n
    d = sum((x - mx) ** 2 for x, _ in points)
    return sum((x - mx) * (y - my) for x, y in points) / d if d else None


def cleanup(load):
    """이 회차가 만든 매물·제안·알림함 줄을 지운다. 10분 뒤 예약 만료 스케줄러가 끼어드는 것을 막는다."""
    q = [f"DELETE FROM notification WHERE user_id >= {BASE_USER} OR user_id = {SELLER};"]
    if load.listings:
        ids = ",".join(map(str, load.listings))
        q += [f"DELETE FROM price_offer WHERE listing_id IN ({ids});", f"DELETE FROM listing WHERE id IN ({ids});"]
    sql(load.cfg, "\n".join(q))


def warm_up(cfg, args, mocks):
    """이 앱(PID·로그 파일)에서 아직 예열하지 않았으면 한 회차를 돌린다."""
    pid, info = app_state(cfg)
    path = cfg["LOADTEST_WORK"] + "/warmup.json"
    try:
        done = json.load(open(path))
    except (OSError, ValueError):
        done = {}
    app = f"{pid} {info['log']}"
    kinds = done.get("kinds", []) if done.get("app") == app else []
    kind = "accept" if args.mode in ("accept", "burst") else "bulk"
    if kind in kinds or "accept" in kinds:
        return True
    w = argparse.Namespace(mode=kind, tag=args.tag, idle_timeout=args.idle_timeout, window=WINDOW,
                           rate=140.0 if kind == "accept" else None, seconds=10.0 if kind == "accept" else None,
                           size=None if kind == "accept" else 2000)
    if not one_run(cfg, w, mocks, 0, warmup=True):
        return False
    with open(path, "w") as f:
        json.dump(dict(app=app, kinds=kinds + [kind]), f)
    return True


def one_run(cfg, args, mocks, run, warmup=False):
    pid, info = app_state(cfg)
    preflight(cfg)
    load = Load(cfg)
    if args.mode == "accept":
        total = round(args.rate * args.seconds / GROUP) * GROUP
    elif args.mode == "insert":
        total = round(args.rate * args.seconds)
    else:
        total = args.size
    took = seed(cfg, max(SEEDED, total))
    if took:
        print(f"시드 {max(SEEDED, total)}명 {took:.1f}초", flush=True)
        preflight(cfg)
    load.users = list(range(BASE_USER, BASE_USER + total))
    jobs = None
    if args.mode in ("accept", "burst"):
        size = GROUP if args.mode == "accept" else total
        groups = [load.users[i:i + size] for i in range(0, total, size)]
        jobs = prepare_offers(load, groups)
        for i, g in enumerate(groups):
            load.accepted.add(g[0])
            for u in g:
                load.group[u] = i
    mocks.reset()
    log_from = os.path.getsize(info["log"])
    cpu = lambda: dict(app=proc_cpu(pid), mysql=container_cpu(cfg["LOADTEST_MYSQL"]),
                       rabbit=container_cpu(cfg["LOADTEST_RABBIT"]), mock=mocks.cpu())
    fail, samples, stop, ready = [], [], threading.Event(), threading.Event()
    cpu0, wall0 = cpu(), time.time()
    interval = 0.2 if args.mode == "bulk" else 0.5  # 1초 릴레이 주기와 맞물리지 않게 0.5초
    th = threading.Thread(target=sampler, args=(cfg, mocks, stop, ready, samples, pid, info["jar"], interval),
                          daemon=True)
    th.start()
    cpu1 = t_end = None
    try:
        ready.wait(30)  # 첫 표본 뒤에 부하를 건다
        if args.mode == "bulk":
            run_bulk(load)
        elif args.mode == "insert":
            run_insert(load, args.rate)
        else:
            run_accepts(load, jobs, GROUP / args.rate if args.mode == "accept" else 0)
        # 수락에 실패한 매물의 알림은 오지 않으므로 성공한 몫만 기다린다
        want, last, last_t = len(load.start), -1, time.time()
        while True:
            mocks.check()
            if not alive(pid, info["jar"]):
                raise Fail("앱이 죽었다")
            got = mocks.count("users")
            if got >= want:
                break
            if got != last:
                last, last_t = got, time.time()
            elif time.time() - last_t > args.idle_timeout:
                fail.append(f"{args.idle_timeout}초 동안 수신이 늘지 않았다({got}/{want})")
                break
            time.sleep(1)
        cpu1, t_end, wall = cpu(), time.time(), time.time() - wall0
        time.sleep(5)  # 중복 발송이 더 닿는지 본다
    except Exception as e:
        fail.append(str(e))
        wall = time.time() - wall0
    except BaseException:  # 신호로 멈춰도 이 회차의 매물·제안은 지운다
        cleanup(load)
        raise
    finally:
        stop.set()
        th.join(30)

    rec = mocks.records() if all(p.poll() is None for p in mocks.procs) else []
    expected = set(load.users)
    first_done = {}
    for u, _, done in rec:
        if u in expected and (u not in first_done or done < first_done[u]):
            first_done[u] = done
    lat = {u: first_done[u] - load.start[u] for u in first_done if u in load.start}
    lost = len(expected) - len(first_done)
    mine = sum(1 for x in rec if x[0] in expected)
    last_by_group = {}
    for u, v in lat.items():
        if u in load.accepted:
            continue  # 매물별 마지막 도착은 거절 묶음만 본다
        g = load.group[u]
        last_by_group[g] = max(v, last_by_group.get(g, v))
    accepted = [lat[u] for u in load.accepted if u in lat]
    span = (max(x[2] for x in rec) - min(x[1] for x in rec)) if rec else 0

    good = [s for s in samples if "error" not in s]
    sample_errors = len(samples) - len(good)
    growth = growing = inflow_window = None
    lo, hi = args.window
    steady = args.mode in ("accept", "insert")
    inflow = inflow_rate(load.commits) if steady else None
    if steady and args.seconds >= hi and load.inflow_t0:
        inflow_window = window_rate(load.commits, load.inflow_t0, lo, hi)
        pts = [(s["t"] - load.inflow_t0, s["outbox"] + s["queue"]) for s in good
               if lo <= s["t"] - load.inflow_t0 <= hi]
        if len(pts) >= max(3, (hi - lo) / interval * 2 / 3):
            growth = round(slope(pts), 1)
        else:
            fail.append(f"{lo:g}~{hi:g}초 구간 표본이 {len(pts)}개뿐이라 적체를 판정하지 못한다")
        if inflow_window < args.rate * 0.95:
            fail.append(f"{lo:g}~{hi:g}초 구간 유입 {inflow_window:.1f}/s가 rate {args.rate:g}/s의 95%에 못 미쳐 "
                        "적체를 판정하지 않는다")
        elif growth is not None:
            growing = growth > args.rate * 0.05
    busy = None
    if load.inflow_t0:
        if inflow_window is not None:
            busy = busy_pct(good, load.inflow_t0 + lo, load.inflow_t0 + hi)
        elif steady and load.commits:
            busy = busy_pct(good, load.inflow_t0, max(t for t, _ in load.commits))
        elif t_end:
            busy = busy_pct(good, load.inflow_t0, t_end)
    if load.errors:
        fail.append(f"수락 요청 실패 {len(load.errors)}건: {load.errors[0]}")
    if lost:
        fail.append(f"유실 {lost}건")
    stray = len(rec) - mine
    if stray:
        fail.append(f"이 회차에 없는 회원의 발송 {stray}건")
    if not good or sample_errors > len(samples) * 0.1:
        fail.append(f"표본 실패 {sample_errors}/{len(samples)}: " + next((s["error"] for s in samples if "error" in s), "표본 없음"))
    if not alive(pid, info["jar"]):
        fail.append("앱이 죽었다")
    with open(info["log"], "rb") as f:
        f.seek(log_from)
        conn_timeouts = sum(1 for line in f if b"Connection is not available" in line)
    pending = int(sql(cfg, "SELECT COUNT(*) FROM notification_delivery;"))
    if pending:
        fail.append(f"끝난 뒤 아웃박스 {pending}줄")
    q = QueueCounter(cfg)
    try:
        queue_after = q.ready()
    finally:
        q.close()
    if queue_after:
        fail.append(f"끝난 뒤 notify.push {queue_after}건")
    fail = list(dict.fromkeys(fail))

    row = dict(tag=args.tag, mode=args.mode, run=run, warmup=warmup, at=time.strftime("%Y-%m-%dT%H:%M:%S%z"), ok=not fail, fail=fail,
        rate=args.rate if args.mode in ("accept", "insert") else None,
        seconds=args.seconds if args.mode in ("accept", "insert") else None,
        jar=os.path.basename(info["jar"]), jar_sha=info.get("sha"), concurrency=int(info["concurrency"]), relay_batch=int(info["relay_batch"]),
        expected=len(expected), received=mine, lost=lost, dup=mine - len(first_done),
        throughput_per_s=round(len(rec) / span, 1) if span else None, last_s=pct(list(lat.values()), 100),
        all_p50_s=pct(list(lat.values()), 50), all_p99_s=pct(list(lat.values()), 99),
        accepted_p50_s=pct(accepted, 50), accepted_p99_s=pct(accepted, 99),
        listing_last_p99_s=pct(list(last_by_group.values()), 99), listing_last_max_s=pct(list(last_by_group.values()), 100),
        accept_requests=len(load.accept_s) + len(load.errors) or None, accept_http_p95_s=pct(load.accept_s, 95),
        send_lag_max_s=round(load.send_lag_max, 3),
        outbox_max=max((s["outbox"] for s in good), default=None), queue_max=max((s["queue"] for s in good), default=None),
        inflow_per_s=None if inflow is None else round(inflow, 1),
        inflow_window_per_s=None if inflow_window is None else round(inflow_window, 1),
        window_s=[lo, hi] if inflow_window is not None else None,
        backlog_growth_per_s=growth, backlog_growing=growing,
        relay_per_s=relay_rate(good) if args.mode == "bulk" else None, machine_cpu_busy_pct=busy,
        cpu_s={k: round(cpu1[k] - cpu0[k], 2) for k in cpu0} if cpu1 else None,
        wall_s=round(wall, 1), conn_timeouts=conn_timeouts, sample_errors=sample_errors, outbox_after=pending, queue_after=queue_after)
    out = cfg["LOADTEST_WORK"]
    os.makedirs(out, exist_ok=True)
    with open(out + "/results.jsonl", "a") as f:
        f.write(json.dumps(row, ensure_ascii=False) + "\n")
    t0 = load.inflow_t0 or wall0
    with open(cfg["LOADTEST_WORK"] + "/samples.jsonl", "a") as f:
        f.write(json.dumps(dict(tag=args.tag, run=run, t0=t0, samples=samples), ensure_ascii=False) + "\n")
    with open(cfg["LOADTEST_WORK"] + "/sends.jsonl", "a") as f:
        f.write(json.dumps(dict(tag=args.tag, run=run, t0=t0, start=load.start, rec=rec)) + "\n")
    print(json.dumps(row, ensure_ascii=False), flush=True)
    cleanup(load)
    return row["ok"]


def main():
    p = argparse.ArgumentParser(description="알림 처리량 측정")
    p.add_argument("--mode", required=True, choices=["burst", "bulk", "accept", "insert"])
    p.add_argument("--rate", type=float, help="초당 알림 수(accept·insert)")
    p.add_argument("--seconds", type=float, help="유입 시간(accept·insert)")
    p.add_argument("--size", type=int, help="burst의 제안 수(기본 10001), bulk의 줄 수(기본 20000)")
    p.add_argument("--runs", type=int, default=1)
    p.add_argument("--tag", required=True)
    p.add_argument("--idle-timeout", type=int, default=120, help="수신이 이만큼 늘지 않으면 실패로 끝낸다")
    p.add_argument("--window", type=lambda s: tuple(float(x) for x in s.split(",")), default=WINDOW,
                   help="적체를 보는 유입 구간 '시작,끝'(초). 기본 30,60. 짧은 확인용이며 실측에는 쓰지 않는다")
    args = p.parse_args()
    if args.mode in ("accept", "insert"):
        if not args.rate or not args.seconds or args.rate <= 0 or args.seconds <= 0 or args.size is not None:
            p.error("accept·insert는 --rate와 --seconds를 쓰고 --size는 쓰지 않는다")
        if args.mode == "accept" and round(args.rate * args.seconds / GROUP) < 1:
            p.error("매물이 1개도 되지 않는다")
    else:
        if args.rate is not None or args.seconds is not None:
            p.error("burst·bulk는 --rate·--seconds를 쓰지 않는다")
        args.size = args.size or (10001 if args.mode == "burst" else 20000)
    if len(args.window) != 2 or not 0 <= args.window[0] < args.window[1]:
        p.error("--window는 '시작,끝'이고 시작 < 끝이어야 한다")
    stop_on_signals()
    cfg = load_env()
    app_state(cfg)
    preflight(cfg)
    with Mocks(cfg) as mocks:
        if not warm_up(cfg, args, mocks):
            sys.exit("예열 회차가 실패해 멈춘다")
        for run in range(1, args.runs + 1):
            if not one_run(cfg, args, mocks, run):
                sys.exit("실패한 회차가 있어 멈춘다")


def stop_on_signals():
    """SIGINT·SIGTERM·SIGHUP을 예외로 바꿔 모의 서버를 끄는 정리 코드가 돌게 한다. nohup이 무시한 SIGHUP은 그대로 둔다."""
    def handler(num, _):
        for s in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
            signal.signal(s, signal.SIG_IGN)
        raise SystemExit(128 + num)
    for s in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        if signal.getsignal(s) != signal.SIG_IGN:
            signal.signal(s, handler)


if __name__ == "__main__":
    try:
        main()
    except Fail as e:
        sys.exit("실패: " + str(e))
