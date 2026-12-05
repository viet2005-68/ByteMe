"""Gộp các file JSON của login_browse_load.py thành bảng trung vị (3 lần chạy mỗi cấu hình)."""
import glob, json, os, statistics, sys

root = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), "raw")
groups = {}
for f in sorted(glob.glob(os.path.join(root, "*.json"))):
    name = os.path.basename(f).rsplit("-", 1)[0]
    groups.setdefault(name, []).append(json.load(open(f)))

def med(runs, path):
    vals = []
    for r in runs:
        v = r
        for k in path: v = v.get(k) if isinstance(v, dict) else None
        if v is not None: vals.append(v)
    return statistics.median(vals) if vals else None

print("| Cấu hình | Browse P50 (ms) | Browse P95 (ms) | Browse P99 (ms) | Browse RPS | Browse lỗi (%) | Login OK/s | Login OK P95 (ms) | Login 503 (%) |")
print("| --- | --- | --- | --- | --- | --- | --- | --- | --- |")
for name, runs in groups.items():
    rej = statistics.median([100 * r["login"]["status_counts"].get("503", 0) / max(1, r["login"]["requests"]) for r in runs])
    login = runs[0]["config"]["login"] > 0
    row = [name, med(runs, ["browse", "p50_ms"]), med(runs, ["browse", "p95_ms"]), med(runs, ["browse", "p99_ms"]),
           med(runs, ["browse", "rps"]), med(runs, ["browse", "errors_pct"]),
           med(runs, ["login", "ok_per_s"]) if login else "—", med(runs, ["login", "ok_p95_ms"]) if login else "—",
           round(rej, 1) if login else "—"]
    print("| " + " | ".join(str(x) for x in row) + f" |  <!-- {len(runs)} lần -->")
