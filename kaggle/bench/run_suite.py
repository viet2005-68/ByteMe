#!/usr/bin/env python3
"""Bộ chạy benchmark pha 2 (ADR-01): so sánh nhiều phiên bản jar trên CÙNG một máy, cùng phiên.

Mỗi lượt đo (biến thể x kịch bản x lần lặp):
  1. Tạo lại database: schema của biến thể + seed.sql (+ bench-seed.sql).
  2. Khởi động jar với cấu hình JVM/pool giống notebook pha 1 (+ biến môi trường riêng của biến thể).
  3. Chạy k6 (kaggle/k6/<kịch bản>.js), lấy mẫu CPU của java/mysqld/k6 mỗi giây.
  4. Đọc /actuator/prometheus cuối lượt (nếu jar có), dừng jar, ghi một dòng JSON vào results.jsonl.
Thứ tự các lượt được xáo trộn trong mỗi vòng lặp để trôi hiệu năng của máy không thiên vị biến thể nào.

Ví dụ (Kaggle):
  python run_suite.py --variant phase1=/data/phase1.jar:/data/schema-phase1.sql \
      --variant phase2=/data/phase2.jar:/data/schema-phase2.sql \
      --scenario phase1-mixed --scenario browse --reps 3 --out /kaggle/working/results
"""
import argparse
import json
import os
import random
import re
import shlex
import signal
import subprocess
import threading
import time
import urllib.request

import psutil

HERE = os.path.dirname(os.path.abspath(__file__))
K6_DIR = os.path.join(os.path.dirname(HERE), "k6")

# Cấu hình giống notebook pha 1 (kaggle/script/byteme_kaggle_benchmark.ipynb) để so sánh công bằng.
BASE_ENV = {
    "SERVER_PORT": "8080",
    "AUTH_LOGIN_EMAIL_LIMIT": "1000000",
    "AUTH_LOGIN_IP_LIMIT": "1000000",
    "AUTH_LOGIN_WINDOW_SECONDS": "900",
    # Rate limit API/đăng ký (ADR-08): k6 chạy từ một IP với ít tài khoản, nên tắt khi đo các kịch bản cũ.
    "API_RATE_LIMIT_ENABLED": "false",
    "AUTH_REGISTER_IP_LIMIT": "1000000",
    "SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE": "50",
    "SERVER_TOMCAT_THREADS_MAX": "200",
}
JVM_OPTS = ["-Xms2g", "-Xmx6g"]

# Kịch bản cần bench-seed.sql (2.000 khách benchmark, tồn kho lớn).
NEEDS_BENCH_SEED = {"mixed-distinct", "mixed-refresh", "checkout", "checkout-spread", "order-lifecycle", "order-mixed"}

# Bất biến dữ liệu, kiểm tra trước và sau mỗi lượt (mysql -N -B):
#  - mỗi món: tồn kho + tổng số lượng trong các đơn chưa hủy phải KHÔNG ĐỔI
#    (đặt đơn trừ kho bao nhiêu thì dòng đơn ghi bấy nhiêu; hủy đơn hoàn đúng phần đã trừ);
#  - không có đơn rỗng; không món nào tồn kho âm.
INVARIANT_SQL = """
SELECT CONCAT('food:', f.id), f.stock_quantity + COALESCE((SELECT SUM(oi.quantity) FROM order_items oi
       JOIN orders o ON o.id = oi.order_id WHERE oi.food_id = f.id AND o.status <> 'CANCELLED'), 0)
FROM foods f ORDER BY f.id;
SELECT 'empty_orders', COUNT(*) FROM orders o WHERE NOT EXISTS (SELECT 1 FROM order_items i WHERE i.order_id = o.id);
SELECT 'negative_stock', COUNT(*) FROM foods WHERE stock_quantity < 0;
SELECT 'orders', COUNT(*) FROM orders;
SELECT 'cancelled', COUNT(*) FROM orders WHERE status = 'CANCELLED';
SELECT 'completed', COUNT(*) FROM orders WHERE status = 'COMPLETED';
"""

# Metrics phía server lấy từ /actuator/prometheus (chỉ có ở jar pha 2).
PROM_KEYS = {
    "verified_cache_hit": r'byteme_auth_verified_cache_total\{[^}]*result="hit"[^}]*\} ([0-9.eE+]+)',
    "verified_cache_miss": r'byteme_auth_verified_cache_total\{[^}]*result="miss"[^}]*\} ([0-9.eE+]+)',
    "hikari_timeouts": r'hikaricp_connections_timeout_total\{[^}]*\} ([0-9.eE+]+)',
}


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


def mysql(cmd, sql_file=None, sql=None, database=None):
    args = shlex.split(cmd) + ([database] if database else [])
    data = open(sql_file, "rb").read() if sql_file else sql.encode()
    res = subprocess.run(args, input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    err = res.stderr.decode(errors="replace")
    err = "\n".join(l for l in err.splitlines() if "Using a password" not in l)
    if res.returncode != 0:
        raise RuntimeError(f"mysql lỗi ({sql_file or sql[:60]}): {err}")


def query(a, sql):
    args = shlex.split(a.mysql_cmd) + ["-N", "-B", a.db]
    res = subprocess.run(args, input=sql.encode(), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if res.returncode != 0:
        raise RuntimeError(f"mysql lỗi: {res.stderr.decode(errors='replace')}")
    out = {}
    for line in res.stdout.decode().splitlines():
        k, _, v = line.partition("\t")
        out[k] = int(float(v)) if v not in ("", "NULL") else 0
    return out


def check_invariants(before, after):
    foods = [k for k in before if k.startswith("food:")]
    broken = [k for k in foods if before[k] != after.get(k)]
    return {
        "foods_conservation_broken": len(broken),
        "units_lost": sum(abs(before[k] - after.get(k, 0)) for k in broken),
        "empty_orders": after.get("empty_orders", 0) - before.get("empty_orders", 0),
        "negative_stock": after.get("negative_stock", 0),
        "orders_created": after.get("orders", 0) - before.get("orders", 0),
        "orders_cancelled": after.get("cancelled", 0) - before.get("cancelled", 0),
        "orders_completed": after.get("completed", 0) - before.get("completed", 0),
    }


def reset_database(a, schema, bench_seed):
    mysql(a.mysql_cmd, sql=f"DROP DATABASE IF EXISTS {a.db}; CREATE DATABASE {a.db} CHARACTER SET utf8mb4 "
                           f"COLLATE utf8mb4_unicode_ci;")
    mysql(a.mysql_cmd, sql_file=schema, database=a.db)
    mysql(a.mysql_cmd, sql_file=a.seed, database=a.db)
    if bench_seed:
        mysql(a.mysql_cmd, sql_file=a.bench_seed, database=a.db)
    # Dọn buffer/redo của lượt trước để mỗi lượt bắt đầu như nhau.
    mysql(a.mysql_cmd, sql="FLUSH TABLES;")


def wait_health(proc, timeout_s):
    deadline = time.time() + timeout_s
    while time.time() < deadline:
        if proc.poll() is not None:
            return False
        try:
            with urllib.request.urlopen("http://localhost:8080/actuator/health", timeout=2) as r:
                if r.status == 200:
                    return True
        except Exception:
            pass
        time.sleep(1)
    return False


class CpuSampler(threading.Thread):
    """Lấy mẫu %CPU (tính theo 1 nhân = 100%) của java, mysqld, k6 mỗi giây."""

    def __init__(self, java_pid):
        super().__init__(daemon=True)
        self.java_pid = java_pid
        self.samples = []
        self.stop_event = threading.Event()

    def _procs(self):
        procs = {}
        try:
            procs["java"] = psutil.Process(self.java_pid)
        except psutil.Error:
            pass
        for p in psutil.process_iter(["name"]):
            name = (p.info.get("name") or "")
            if name.startswith("mysqld"):
                procs["mysqld"] = p
            elif name == "k6":
                procs["k6"] = p
        return procs

    def run(self):
        procs = self._procs()
        for p in procs.values():
            try:
                p.cpu_percent(None)
            except psutil.Error:
                pass
        psutil.cpu_percent(None)
        while not self.stop_event.wait(1.0):
            if "k6" not in procs:
                procs.update({k: v for k, v in self._procs().items() if k not in procs})
                for k, p in procs.items():
                    try:
                        p.cpu_percent(None)
                    except psutil.Error:
                        pass
            row = {"t": time.time(), "total": psutil.cpu_percent(None)}
            try:
                row["java_rss_mb"] = procs["java"].memory_info().rss / 1e6 if "java" in procs else None
            except psutil.Error:
                row["java_rss_mb"] = None
            for k, p in procs.items():
                try:
                    row[k] = p.cpu_percent(None)
                except psutil.Error:
                    row[k] = None
            self.samples.append(row)

    def stop(self):
        self.stop_event.set()
        self.join(timeout=5)


def scrape_prometheus():
    try:
        with urllib.request.urlopen("http://localhost:8080/actuator/prometheus", timeout=5) as r:
            text = r.read().decode()
    except Exception:
        return {}
    out = {}
    for key, pattern in PROM_KEYS.items():
        values = [float(v) for v in re.findall(pattern, text)]
        if values:
            out[key] = sum(values)
    return out


# Tổng thời gian các stage tải trong kaggle/k6/lib.js (30 + 60 + 60 + 30 s) trước khi nhân TIME_SCALE.
STAGE_SECONDS = 180


def summarize_k6(path, time_scale):
    m = json.load(open(path))["metrics"]
    main = ""
    for tag in ("{phase:main}", "{scenario:default}"):
        if m.get("http_reqs" + tag, {}).get("count"):
            main = tag
            break
    dur = m.get("http_req_duration" + main, {})
    reqs = m.get("http_reqs" + main, {})
    failed = m.get("http_req_failed" + main, {})
    res = {
        "p50": dur.get("med"), "p90": dur.get("p(90)"), "p95": dur.get("p(95)"), "p99": dur.get("p(99)"),
        "max": dur.get("max"), "avg": dur.get("avg"),
        # RPS tính theo thời gian các stage tải, không tính thời gian setup() (đăng nhập trước của checkout),
        # vì "rate" của k6 chia cho cả thời gian setup.
        "requests": reqs.get("count"), "rps": (reqs.get("count") or 0) / (STAGE_SECONDS * time_scale),
        "k6_rate": reqs.get("rate"),
        "error_rate": failed.get("value", failed.get("rate")),
        "endpoints": {},
    }
    for key, val in m.items():
        g = re.match(r"http_req_duration\{ep:([\w-]+)\}", key)
        if g and g.group(1) != "setup":
            ep = g.group(1)
            res["endpoints"][ep] = {
                "p50": val.get("med"), "p95": val.get("p(95)"), "p99": val.get("p(99)"),
                "count": m.get(f"http_reqs{{ep:{ep}}}", {}).get("count"),
                "error_rate": m.get(f"http_req_failed{{ep:{ep}}}", {}).get("value"),
            }
    return res


def run_once(a, variant, scenario, rep):
    name, jar, schema, extra_env = variant
    tag = f"{name}__{scenario}__r{rep}"
    raw = os.path.join(a.out, "raw")
    os.makedirs(raw, exist_ok=True)
    reset_database(a, schema, scenario in NEEDS_BENCH_SEED)
    if a.reset_cmd:
        # Dọn trạng thái ngoài MySQL (cache Redis, hàng đợi RabbitMQ) để lượt trước không ảnh hưởng lượt sau.
        subprocess.run(a.reset_cmd, shell=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    before = query(a, INVARIANT_SQL)

    env = os.environ.copy()
    env.update(BASE_ENV)
    env.update({
        "DB_URL": f"jdbc:mysql://127.0.0.1:3306/{a.db}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
        "DB_USERNAME": a.db_user, "DB_PASSWORD": a.db_password,
        "AUTH_JWT_PRIVATE_KEY_FILE": a.private_key, "AUTH_JWT_PUBLIC_KEY_FILE": a.public_key,
    })
    env.update(extra_env)
    server_log = open(os.path.join(raw, tag + ".server.log"), "w")
    started = time.time()
    proc = subprocess.Popen(["java", *JVM_OPTS, "-jar", jar], stdout=server_log, stderr=subprocess.STDOUT, env=env,
                            start_new_session=True)
    try:
        if not wait_health(proc, a.health_timeout):
            raise RuntimeError(f"{tag}: server không lên (xem {server_log.name})")
        startup_s = time.time() - started
        time.sleep(a.settle)
        sampler = CpuSampler(proc.pid)
        sampler.start()
        summary = os.path.join(raw, tag + ".summary.json")
        k6_args = [a.k6, "run", "--quiet", "--no-color", f"--summary-export={summary}",
                   "-e", f"TIME_SCALE={a.time_scale}", "-e", f"VU_SCALE={a.vu_scale}",
                   os.path.join(K6_DIR, scenario + ".js")]
        with open(os.path.join(raw, tag + ".k6.txt"), "w") as k6_out:
            k6_exit = subprocess.run(k6_args, stdout=k6_out, stderr=subprocess.STDOUT).returncode
        sampler.stop()
        prom = scrape_prometheus()
    finally:
        try:
            os.killpg(proc.pid, signal.SIGTERM)
            proc.wait(timeout=30)
        except Exception:
            os.killpg(proc.pid, signal.SIGKILL)
        server_log.close()

    invariants = check_invariants(before, query(a, INVARIANT_SQL))
    with open(os.path.join(raw, tag + ".cpu.json"), "w") as f:
        json.dump(sampler.samples, f)
    busy = [s for s in sampler.samples if s.get("k6") is not None]

    def avg(key):
        vals = [s[key] for s in busy if s.get(key) is not None]
        return round(sum(vals) / len(vals), 1) if vals else None

    server_text = open(server_log.name, errors="replace").read()
    record = {
        "variant": name, "scenario": scenario, "rep": rep, "startup_s": round(startup_s, 1),
        "k6_exit": k6_exit, **summarize_k6(summary, a.time_scale),
        "cpu_avg": {k: avg(k) for k in ("total", "java", "mysqld", "k6")},
        "java_rss_mb_max": max((s["java_rss_mb"] for s in sampler.samples if s.get("java_rss_mb")), default=None),
        "server_errors": server_text.count(" ERROR "),
        "deadlocks": server_text.count("Deadlock found"),
        "prometheus": prom,
        "invariants": invariants,
        "time_scale": a.time_scale, "vu_scale": a.vu_scale,
    }
    with open(os.path.join(a.out, "results.jsonl"), "a") as f:
        f.write(json.dumps(record, ensure_ascii=False) + "\n")
    log(f"{tag}: p95={record['p95']:.0f} ms rps={record['rps']:.1f} lỗi={record['error_rate']*100:.2f}% "
        f"cpu(java)={record['cpu_avg']['java']} deadlocks={record['deadlocks']} "
        f"bất_biến_hỏng={invariants['foods_conservation_broken']} đơn_mới={invariants['orders_created']}")
    return record


def parse_variant(text):
    # tên=jar:schema[:KEY=VAL,KEY=VAL]
    name, rest = text.split("=", 1)
    parts = rest.split(":")
    env = {}
    if len(parts) > 2:
        for kv in parts[2].split(","):
            if kv:
                k, v = kv.split("=", 1)
                env[k] = v
    return name, parts[0], parts[1], env


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--variant", action="append", required=True, type=parse_variant,
                   help="tên=đường_dẫn_jar:schema.sql[:ENV=giá_trị,...]")
    p.add_argument("--scenario", action="append", required=True)
    p.add_argument("--only", action="append", default=[],
                   help="giới hạn cặp kịch_bản=biến_thể1,biến_thể2 (mặc định: mọi biến thể)")
    p.add_argument("--reps", type=int, default=3)
    p.add_argument("--out", required=True)
    p.add_argument("--seed", default=os.path.join(HERE, "..", "..", "src", "main", "resources", "db", "seed.sql"))
    p.add_argument("--bench-seed", default=os.path.join(HERE, "bench-seed.sql"))
    p.add_argument("--mysql-cmd", default="mysql -uroot")
    p.add_argument("--db", default="starter")
    p.add_argument("--db-user", default="starter")
    p.add_argument("--db-password", default="local-development-only")
    p.add_argument("--private-key", required=True)
    p.add_argument("--public-key", required=True)
    p.add_argument("--k6", default="k6")
    p.add_argument("--reset-cmd", default="", help="lệnh shell chạy trước mỗi lượt, vd. xóa Redis/RabbitMQ")
    p.add_argument("--time-scale", type=float, default=1.0)
    p.add_argument("--vu-scale", type=float, default=1.0)
    p.add_argument("--settle", type=float, default=5.0, help="giây chờ sau khi server lên")
    p.add_argument("--health-timeout", type=float, default=600)
    p.add_argument("--shuffle-seed", type=int, default=2026)
    a = p.parse_args()
    os.makedirs(a.out, exist_ok=True)

    only = {}
    for item in a.only:
        sc, names = item.split("=", 1)
        only[sc] = set(names.split(","))
    plan = [(v, s) for s in a.scenario for v in a.variant if s not in only or v[0] in only[s]]
    rng = random.Random(a.shuffle_seed)
    log(f"{len(plan)} cặp x {a.reps} lần = {len(plan) * a.reps} lượt đo")
    for rep in range(1, a.reps + 1):
        order = plan[:]
        rng.shuffle(order)
        for variant, scenario in order:
            try:
                run_once(a, variant, scenario, rep)
            except Exception as e:  # ghi lỗi rồi đo tiếp các lượt khác
                log(f"LỖI {variant[0]}/{scenario}/r{rep}: {e}")
                with open(os.path.join(a.out, "errors.log"), "a") as f:
                    f.write(f"{variant[0]}\t{scenario}\t{rep}\t{e}\n")


if __name__ == "__main__":
    main()
