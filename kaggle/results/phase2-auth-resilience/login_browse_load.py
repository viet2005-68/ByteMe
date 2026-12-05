"""Tải "login + browse song song" bằng Python thuần (dùng khi máy không có k6).

Cùng kịch bản với scripts/k6/login-browse.js: BROWSE người dùng xem thực đơn liên tục
(GET /api/foods, /api/foods/search, /api/foods/1, nghỉ 0,1 s), cùng lúc LOGIN người dùng
POST /api/auth/token liên tục. Login KHÔNG lùi lại khi nhận 503 (giả lập client xấu bỏ qua
Retry-After), nên đây là trường hợp xấu nhất cho bulkhead.

    python3 login_browse_load.py --browse 100 --login 100 --seconds 40 --out result.json

Mỗi tiến trình chạy một nhóm luồng (tránh GIL giới hạn tải); mỗi luồng giữ một kết nối keep-alive.
"""
import argparse, http.client, json, multiprocessing as mp, statistics, threading, time

FOOD_PATHS = ["/api/foods", "/api/foods/search?q=ph%E1%BB%9F", "/api/foods/1"]
ACCOUNTS = ["an.customer@byteme.example", "binh.customer@byteme.example"]


def request(conn_box, host, port, method, path, body=None):
    headers = {"Content-Type": "application/json"} if body else {}
    for attempt in (0, 1):
        try:
            if conn_box[0] is None:
                conn_box[0] = http.client.HTTPConnection(host, port, timeout=30)
            start = time.perf_counter()
            conn_box[0].request(method, path, body=body, headers=headers)
            resp = conn_box[0].getresponse()
            resp.read()
            return resp.status, (time.perf_counter() - start) * 1000
        except (OSError, http.client.HTTPException):
            if conn_box[0] is not None:
                conn_box[0].close()
            conn_box[0] = None
            if attempt:
                return 0, 0.0


def worker(kind, threads, host, port, warmup, seconds, queue):
    results, lock = [], threading.Lock()
    t_start = time.time()
    measure_from, stop_at = t_start + warmup, t_start + warmup + seconds

    def loop(i):
        box, local, it = [None], [], 0
        while time.time() < stop_at:
            now = time.time()
            if kind == "browse":
                for path in FOOD_PATHS:
                    status, ms = request(box, host, port, "GET", path)
                    if now >= measure_from:
                        local.append((status, ms))
                time.sleep(0.1)
            else:
                body = json.dumps({"email": ACCOUNTS[(i + it) % 2], "password": "ByteMeDemo!2026"})
                status, ms = request(box, host, port, "POST", "/api/auth/token", body)
                if now >= measure_from:
                    local.append((status, ms))
                it += 1
        with lock:
            results.extend(local)

    ts = [threading.Thread(target=loop, args=(i,)) for i in range(threads)]
    for t in ts: t.start()
    for t in ts: t.join()
    queue.put((kind, results))


def pct(values, p):
    if not values: return None
    values = sorted(values)
    return round(values[min(len(values) - 1, int(len(values) * p / 100))], 1)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="localhost"); ap.add_argument("--port", type=int, default=8080)
    ap.add_argument("--browse", type=int, default=100); ap.add_argument("--login", type=int, default=100)
    ap.add_argument("--seconds", type=int, default=40); ap.add_argument("--warmup", type=int, default=10)
    ap.add_argument("--procs", type=int, default=4); ap.add_argument("--out")
    a = ap.parse_args()
    q = mp.Queue()
    procs = []
    for kind, total in (("browse", a.browse), ("login", a.login)):
        if total <= 0: continue
        n = min(a.procs, total)
        for k in range(n):
            share = total // n + (1 if k < total % n else 0)
            procs.append(mp.Process(target=worker, args=(kind, share, a.host, a.port, a.warmup, a.seconds, q)))
    for p in procs: p.start()
    data = {"browse": [], "login": []}
    for _ in procs:
        kind, res = q.get()
        data[kind].extend(res)
    for p in procs: p.join()

    b, l = data["browse"], data["login"]
    b_ok = [ms for s, ms in b if s == 200]
    l_ok = [ms for s, ms in l if s == 200]
    summary = {
        "config": vars(a),
        "browse": {"requests": len(b), "rps": round(len(b) / a.seconds, 1),
                   "errors_pct": round(100 * sum(1 for s, _ in b if s != 200) / max(1, len(b)), 2),
                   "p50_ms": pct(b_ok, 50), "p95_ms": pct(b_ok, 95), "p99_ms": pct(b_ok, 99)},
        "login": {"requests": len(l), "ok_per_s": round(len(l_ok) / a.seconds, 1),
                  "status_counts": {str(s): sum(1 for x, _ in l if x == s) for s in sorted({s for s, _ in l})},
                  "ok_p50_ms": pct(l_ok, 50), "ok_p95_ms": pct(l_ok, 95)},
    }
    print(json.dumps(summary, ensure_ascii=False))
    if a.out:
        with open(a.out, "w") as f: json.dump(summary, f, ensure_ascii=False, indent=2)


if __name__ == "__main__":
    main()
