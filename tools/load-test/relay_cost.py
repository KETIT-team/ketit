#!/usr/bin/env python3
"""릴레이 시간 내역. run.sh cost --seconds <초> — 부하(run.sh drive)를 돌리는 동안 다른 셸에서 실행한다.

performance_schema의 문장 요약을 비우고 정한 시간 뒤 한 번에 읽어 findDue 조회, findAllById, 삭제, 커밋의
횟수와 총 시간을 낸다. 묶음 수는 findAllById 횟수이고 per_batch는 각 총 시간 ÷ 묶음 수다. 같은 동안 앱을
JFR(profile)로 기록한다. 결과는 $LOADTEST_WORK/relay_cost.jsonl에 더한다.
커밋은 서버 전체 COMMIT 문장이다. findAllById의 읽기 전용 트랜잭션 COMMIT(묶음당 1번)과 다른 트랜잭션의
커밋이 섞이므로 커밋 평균 시간은 내지 않는다.
"""
import argparse, json, os, shutil, subprocess, time
import drive

KINDS = {
    "findDue": "DIGEST_TEXT LIKE 'SELECT `id` FROM `notification_delivery`%ORDER BY `priority`%'",
    "findAllById": "DIGEST_TEXT LIKE 'SELECT %FROM `notification_delivery` %WHERE % `id` IN (%'",
    "delete": "DIGEST_TEXT LIKE 'DELETE FROM `notification_delivery` WHERE%'",
    "commit": "DIGEST_TEXT = 'COMMIT'",
}


def find_jcmd(cfg, pid):
    """jcmd 실행 파일이 없으면(headless JRE) jdk.jcmd 모듈을 java로 돌린다. 이 앱에 붙는지까지 확인한다."""
    home = cfg.get("JAVA_HOME")
    jcmd = shutil.which(os.path.join(home, "bin", "jcmd") if home else "jcmd")
    if jcmd:
        cmd = [jcmd]
    else:
        java = shutil.which(os.path.join(home, "bin", "java") if home else "java")
        if not java:
            raise SystemExit("jcmd도 java도 찾지 못했다")
        cmd = [java, "-m", "jdk.jcmd/sun.tools.jcmd.JCmd"]
    r = subprocess.run(cmd + [str(pid), "VM.version"], capture_output=True, text=True)
    if r.returncode:
        raise SystemExit("jcmd로 앱에 붙지 못했다: " + (r.stderr or r.stdout)[:300])
    return cmd


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--seconds", type=int, required=True)
    args = p.parse_args()
    cfg = drive.load_env()
    pid, info = drive.app_state(cfg)
    jcmd = find_jcmd(cfg, pid)  # 통계를 비우기 전에 확인한다
    jfr = f"{cfg['LOADTEST_WORK']}/relay-{time.strftime('%Y%m%d-%H%M%S')}.jfr"
    drive.sql(cfg, "TRUNCATE TABLE performance_schema.events_statements_summary_by_digest;")
    t0 = time.time()
    subprocess.run(jcmd + [str(pid), "JFR.start", "name=relay", "settings=profile", f"duration={args.seconds}s",
                           f"filename={jfr}"], check=True, capture_output=True)
    time.sleep(max(0, args.seconds - (time.time() - t0)))
    cols = ", ".join(f"COALESCE(SUM(IF({w}, COUNT_STAR, 0)),0), COALESCE(SUM(IF({w}, SUM_TIMER_WAIT, 0)),0)"
                     for w in KINDS.values())
    values = drive.sql(cfg, f"SELECT {cols} FROM performance_schema.events_statements_summary_by_digest "
                            f"WHERE SCHEMA_NAME='{cfg['LOADTEST_DB']}';").split("\t")
    elapsed = time.time() - t0
    row = dict(at=time.strftime("%Y-%m-%dT%H:%M:%S%z"), seconds=round(elapsed, 1), jar=os.path.basename(info["jar"]),
               jar_sha=info.get("sha"), concurrency=int(info["concurrency"]), relay_batch=int(info["relay_batch"]),
               jcmd=os.path.basename(jcmd[-1]))
    for i, name in enumerate(KINDS):
        row[name] = dict(count=int(values[2 * i]), total_ms=round(int(values[2 * i + 1]) / 1e9, 1))
        if name != "commit":
            n = row[name]["count"]
            row[name]["avg_ms"] = round(row[name]["total_ms"] / n, 3) if n else None
    batches = row["findAllById"]["count"]
    row["batches"] = batches
    row["per_batch"] = None if not batches else dict(
        {f"{k}_ms": round(row[k]["total_ms"] / batches, 3) for k in KINDS},
        commits=round(row["commit"]["count"] / batches, 2), deletes=round(row["delete"]["count"] / batches, 2))
    for _ in range(30):  # JFR 파일이 다 쓰일 때까지
        if os.path.exists(jfr) and os.path.getsize(jfr) > 0:
            break
        time.sleep(1)
    row["jfr"] = jfr if os.path.exists(jfr) and os.path.getsize(jfr) > 0 else None
    os.makedirs(cfg["LOADTEST_WORK"], exist_ok=True)
    with open(cfg["LOADTEST_WORK"] + "/relay_cost.jsonl", "a") as f:
        f.write(json.dumps(row) + "\n")
    print(json.dumps(row))


if __name__ == "__main__":
    main()
