#!/usr/bin/env python3
"""Tổng hợp results.jsonl của run_suite.py: trung vị theo (biến thể, kịch bản), xuất summary.md,
summary.json và biểu đồ P95/RPS. Chạy: python summarize.py <thư_mục_kết_quả> [thứ_tự_biến_thể...]"""
import json
import os
import statistics
import sys
from collections import defaultdict

SCENARIO_NOTES = {
    "phase1-mixed": "Kịch bản gốc pha 1: foods + search + cart + login (cùng một tài khoản) mỗi vòng lặp",
    "mixed-distinct": "Như phase1-mixed nhưng login bằng 2.000 tài khoản khác nhau (hash riêng)",
    "browse": "Chỉ đọc: thực đơn, lọc danh mục, tìm kiếm, chi tiết món, giỏ hàng",
    "checkout": "Ghi: thêm 2 món (1 món hot) vào giỏ rồi đặt đơn, mỗi VU một khách",
    "checkout-spread": "Ghi: như checkout nhưng 2 món ngẫu nhiên, không có món hot",
    "order-lifecycle": "Vòng đời đơn: thêm món #1, đặt đơn, rồi hủy hoặc nhân viên xác nhận -> PROCESSING -> COMPLETED",
    "order-mixed": "Hỗn hợp đồng thời: đặt đơn có món hot (tới 500 VU) + 20 nhân viên xử lý hàng đợi + 50 khách xem lịch sử đơn",
}


def med(values):
    values = [v for v in values if v is not None]
    return statistics.median(values) if values else None


def fmt(v, digits=0):
    if v is None:
        return "—"
    return f"{v:,.{digits}f}".replace(",", " ")


def main():
    out = sys.argv[1]
    order = sys.argv[2:]
    rows = [json.loads(l) for l in open(os.path.join(out, "results.jsonl"), encoding="utf-8") if l.strip()]
    groups = defaultdict(list)
    for r in rows:
        groups[(r["scenario"], r["variant"])].append(r)
    variants = order or sorted({r["variant"] for r in rows})
    scenarios = [s for s in SCENARIO_NOTES if any(k[0] == s for k in groups)] + \
        sorted({k[0] for k in groups} - set(SCENARIO_NOTES))

    summary = {}
    for (sc, var), rs in groups.items():
        eps = sorted({e for r in rs for e in r["endpoints"]})
        hits = [r["prometheus"].get("verified_cache_hit") for r in rs]
        miss = [r["prometheus"].get("verified_cache_miss") for r in rs]
        hit_rates = [h / (h + m) for h, m in zip(hits, miss) if h is not None and m is not None and h + m > 0]
        summary[f"{sc}/{var}"] = {
            "scenario": sc, "variant": var, "runs": len(rs),
            "p50": med([r["p50"] for r in rs]), "p95": med([r["p95"] for r in rs]),
            "p99": med([r["p99"] for r in rs]), "rps": med([r["rps"] for r in rs]),
            "rps_ok": med([r["rps"] * (1 - (r["error_rate"] or 0)) for r in rs]),
            "error_rate": med([r["error_rate"] for r in rs]),
            "p95_runs": [round(r["p95"]) for r in sorted(rs, key=lambda r: r["rep"])],
            "cpu_java": med([r["cpu_avg"]["java"] for r in rs]),
            "cpu_mysqld": med([r["cpu_avg"]["mysqld"] for r in rs]),
            "cpu_total": med([r["cpu_avg"]["total"] for r in rs]),
            "deadlocks": med([r["deadlocks"] for r in rs]),
            "java_rss_mb_max": med([r.get("java_rss_mb_max") for r in rs]),
            "startup_s": med([r.get("startup_s") for r in rs]),
            "invariant_broken": max((r.get("invariants") or {}).get("foods_conservation_broken", 0) for r in rs),
            "units_lost": max((r.get("invariants") or {}).get("units_lost", 0) for r in rs),
            "empty_orders": max((r.get("invariants") or {}).get("empty_orders", 0) for r in rs),
            "orders_ok_per_s": med([(r.get("invariants") or {}).get("orders_created", 0) / (180 * r.get("time_scale", 1)) for r in rs]),
            "verified_cache_hit_rate": med(hit_rates),
            "endpoints": {e: {"p95": med([r["endpoints"].get(e, {}).get("p95") for r in rs]),
                              "error_rate": med([r["endpoints"].get(e, {}).get("error_rate") for r in rs])}
                          for e in eps},
        }
    json.dump(summary, open(os.path.join(out, "summary.json"), "w"), ensure_ascii=False, indent=2)

    lines = ["# Kết quả benchmark (trung vị các lần lặp)", ""]
    for sc in scenarios:
        lines += [f"## {sc}", "", SCENARIO_NOTES.get(sc, ""), "",
                  "| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |",
                  "|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|"]
        for var in variants:
            s = summary.get(f"{sc}/{var}")
            if not s:
                continue
            hit = s["verified_cache_hit_rate"]
            lines.append(
                f"| {var} | {s['runs']} | {fmt(s['p50'])} | **{fmt(s['p95'])}** | {fmt(s['p99'])} | {fmt(s['rps_ok'], 1)} | "
                f"{fmt((s['error_rate'] or 0) * 100, 2)} | {', '.join(map(str, s['p95_runs']))} | "
                f"{fmt(s['cpu_java'])} / {fmt(s['cpu_mysqld'])} | {fmt(s['deadlocks'])} | "
                f"{'—' if hit is None else fmt(hit * 100, 1) + '%'} | {fmt(s['java_rss_mb_max'])} | "
                f"{fmt(s['orders_ok_per_s'], 1)} | {s['invariant_broken']} / {s['units_lost']} |")
        eps = sorted({e for var in variants for e in summary.get(f"{sc}/{var}", {}).get("endpoints", {})})
        if eps:
            lines += ["", "P95 theo endpoint (ms):", "",
                      "| Biến thể | " + " | ".join(eps) + " |", "|---|" + "---:|" * len(eps)]
            for var in variants:
                s = summary.get(f"{sc}/{var}")
                if s:
                    lines.append(f"| {var} | " + " | ".join(fmt(s["endpoints"].get(e, {}).get("p95")) for e in eps) + " |")
        lines.append("")
    open(os.path.join(out, "summary.md"), "w", encoding="utf-8").write("\n".join(lines))
    print("\n".join(lines))

    try:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
    except ImportError:
        return
    fig, axes = plt.subplots(len(scenarios), 2, figsize=(12, 3.2 * len(scenarios)), squeeze=False)
    for i, sc in enumerate(scenarios):
        vs = [v for v in variants if f"{sc}/{v}" in summary]
        p95 = [summary[f"{sc}/{v}"]["p95"] for v in vs]
        rps = [summary[f"{sc}/{v}"]["rps_ok"] for v in vs]
        ax = axes[i][0]
        ax.barh(vs, p95, color="#4C78A8")
        ax.axvline(500, color="#E45756", linestyle="--", linewidth=1, label="SLA 500 ms")
        ax.set_xscale("log")
        ax.set_title(f"{sc}: P95 (ms, log)")
        ax.invert_yaxis()
        ax.legend(loc="lower right", fontsize=8)
        for y, v in enumerate(p95):
            ax.text(v, y, f" {v:,.0f}", va="center", fontsize=8)
        ax = axes[i][1]
        ax.barh(vs, rps, color="#72B7B2")
        ax.set_title(f"{sc}: RPS thành công")
        ax.invert_yaxis()
        for y, v in enumerate(rps):
            ax.text(v, y, f" {v:,.0f}", va="center", fontsize=8)
    fig.tight_layout()
    fig.savefig(os.path.join(out, "summary.png"), dpi=150)


if __name__ == "__main__":
    main()
