#!/usr/bin/env python3
"""모의 서버의 한계를 잰다. 앱 없이 동시 연결 300개로 10초 동안 POST를 반복한다.

모의 서버 $LOADTEST_MOCKS개(기본 4)를 직접 띄우고 끝나면 끈다. 합계가 초당 1,500건에 못 미치면 1로 끝난다.
"""
import asyncio, json, sys, time
import drive

CONNS, SECONDS, NEED = 300, 10, 1500


async def one(c, ports, end, counts):
    port = ports[c % len(ports)]
    r, w = await asyncio.open_connection("127.0.0.1", port)
    req = f"POST /p/{c} HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 200\r\n\r\n".encode() + b"x" * 200
    try:
        while time.time() < end:
            w.write(req)
            await w.drain()
            head = await r.readuntil(b"\r\n\r\n")
            if head.startswith(b"HTTP/1.1 201"):
                if time.time() <= end:
                    counts["ok"] += 1
            else:
                counts["bad"] += 1
    finally:
        w.close()


async def load(ports):
    counts = {"ok": 0, "bad": 0}
    end = time.time() + SECONDS
    res = await asyncio.gather(*(one(c, ports, end, counts) for c in range(CONNS)), return_exceptions=True)
    counts["errors"] = [repr(x) for x in res if isinstance(x, BaseException)]
    return counts


def main():
    drive.stop_on_signals()
    cfg = drive.load_env()
    with drive.Mocks(cfg) as mocks:
        cpu0, t0 = mocks.cpu(), time.process_time()
        counts = asyncio.run(load(mocks.ports))
        row = dict(mocks=len(mocks.ports), conns=CONNS, seconds=SECONDS, ok=counts["ok"], bad=counts["bad"],
                   errors=len(counts["errors"]), per_s=round(counts["ok"] / SECONDS, 1),
                   mock_cpu_s=round(mocks.cpu() - cpu0, 2), client_cpu_s=round(time.process_time() - t0, 2))
    row["pass"] = row["per_s"] >= NEED and not row["bad"] and not row["errors"]
    print(json.dumps(row))
    if counts["errors"]:
        print(counts["errors"][:3], file=sys.stderr)
    sys.exit(0 if row["pass"] else 1)


if __name__ == "__main__":
    main()
