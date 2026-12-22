#!/usr/bin/env python3
"""FCM 대신 쓰는 모의 푸시 서버(127.0.0.1 전용). fake_push.py --port <p> --samples <파일>

POST /p/<회원번호> 를 받으면 실측 FCM 응답 시간 표본(시드 42로 섞은 순서)만큼 기다린 뒤 201을 준다.
동시 요청 수 제한은 없다. /reset 은 기록을 지우고 지연 순서를 처음으로 돌린다.
GET /count 는 받은 건수(n)와 중복을 뺀 회원 수(users), GET /stats 는 [회원, 도착 시각, 응답 시각] 목록을 준다.
"""
import argparse, asyncio, json, random, time

p = argparse.ArgumentParser()
p.add_argument("--port", type=int, required=True)
p.add_argument("--samples", required=True)
args = p.parse_args()
delays = [float(x) / 1000 for x in open(args.samples) if x.strip()]
random.Random(42).shuffle(delays)
rec, users, state = [], set(), {"n": 0, "inflight": 0, "peak": 0}


async def handle(r, w):
    try:
        while True:
            head = await r.readuntil(b"\r\n\r\n")
            lines = head.decode("latin1").split("\r\n")
            method, path, _ = lines[0].split(" ", 2)
            h = {k.lower(): v.strip() for k, v in (l.split(":", 1) for l in lines[1:] if ":" in l)}
            if int(h.get("content-length", 0)):
                await r.readexactly(int(h["content-length"]))
            status, body = "200 OK", b""
            if path == "/reset":
                rec.clear()
                users.clear()
                state.update(n=0, peak=state["inflight"])
            elif path == "/count":
                body = json.dumps({"n": len(rec), "users": len(users), "inflight": state["inflight"], "peak": state["peak"]}).encode()
            elif path == "/stats":
                body = json.dumps({"peak": state["peak"], "rec": rec}).encode()
            elif method == "POST" and path.startswith("/p/"):
                arrived = time.time()
                d = delays[state["n"] % len(delays)]
                state["n"] += 1
                state["inflight"] += 1
                state["peak"] = max(state["peak"], state["inflight"])
                await asyncio.sleep(d)
                state["inflight"] -= 1
                rec.append([int(path[3:]), arrived, time.time()])
                users.add(rec[-1][0])
                status = "201 Created"
            else:
                status = "404 Not Found"
            w.write(f"HTTP/1.1 {status}\r\nContent-Length: {len(body)}\r\n\r\n".encode() + body)
            await w.drain()
    except (asyncio.IncompleteReadError, ConnectionError):
        pass
    finally:
        w.close()


async def main():
    s = await asyncio.start_server(handle, "127.0.0.1", args.port, backlog=1024)
    async with s:
        await s.serve_forever()

try:
    asyncio.run(main())
except KeyboardInterrupt:
    pass
