#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""并发压测：对比平台线程与虚拟线程（S4）。

为什么不用 JMeter：本机没装，而这一步要的只是「同一条接口、同一并发下
P95 与吞吐」的对照，不是复杂场景编排。用标准库写一个带持久连接的压测器，
没有额外依赖，结果可复现，也不会因为客户端自身配置（JMeter 的 heap、
GUI 模式）污染对照。

用法：
    # 1) 平台线程基线（默认）
    docker compose up -d backend
    python test/perf_tests/load_compare.py --label platform

    # 2) 虚拟线程
    FERRY_VIRTUAL_THREADS=true docker compose up -d backend
    python test/perf_tests/load_compare.py --label virtual

    # 3) 两份结果对比
    python test/perf_tests/load_compare.py --summary platform.json virtual.json

口径说明（读结果前必看）：
  - 压测客户端与服务端在同一台机器上，争抢同一个 CPU。数字只用于「两种
    线程模型之间的相对比较」，不能当容量规划。
  - 走的是 nginx 的 8088 入口（compose 不暴露 8080）。两种模型都经过同一条
    链路，nginx 的开销在两侧相同，不影响对照。
  - 连接池是 Hikari 默认 10 条：请求线程再多，真正同时打到 MySQL 的也只有 10 个。
    所以「虚拟线程能不能提升吞吐」的答案取决于瓶颈在请求线程还是在连接池。
"""
import argparse
import json
import statistics
import sys
import threading
import time
import http.client
from urllib.parse import urlparse


def worker(host, port, path, deadline, latencies, errors, lock):
    """一个压测线程：复用一条连接，尽量把时间花在等响应而不是建连上。"""
    conn = http.client.HTTPConnection(host, port, timeout=30)
    local = []
    local_err = 0
    while time.time() < deadline:
        start = time.perf_counter()
        try:
            conn.request("GET", path, headers={"Connection": "keep-alive"})
            resp = conn.getresponse()
            resp.read()
            if resp.status != 200:
                local_err += 1
            else:
                local.append((time.perf_counter() - start) * 1000.0)
        except Exception:
            local_err += 1
            try:
                conn.close()
            except Exception:
                pass
            conn = http.client.HTTPConnection(host, port, timeout=30)
    conn.close()
    with lock:
        latencies.extend(local)
        errors[0] += local_err


def percentile(sorted_values, p):
    if not sorted_values:
        return 0.0
    k = int(round((p / 100.0) * (len(sorted_values) - 1)))
    return sorted_values[k]


def run(url, threads, seconds, warmup):
    parsed = urlparse(url)
    host, port, path = parsed.hostname, parsed.port or 80, parsed.path or "/"
    if parsed.query:
        path += "?" + parsed.query

    latencies, errors, lock = [], [0], threading.Lock()

    # 预热：让 JIT、连接池、nginx 的 upstream 都热起来，避免把冷启动算进结果
    warm_deadline = time.time() + warmup
    warm = [threading.Thread(target=worker,
                             args=(host, port, path, warm_deadline, [], [0], threading.Lock()))
            for _ in range(threads)]
    for t in warm:
        t.start()
    for t in warm:
        t.join()

    started = time.time()
    deadline = started + seconds
    pool = [threading.Thread(target=worker,
                             args=(host, port, path, deadline, latencies, errors, lock))
            for _ in range(threads)]
    for t in pool:
        t.start()
    for t in pool:
        t.join()
    elapsed = time.time() - started

    latencies.sort()
    total = len(latencies) + errors[0]
    return {
        "url": url,
        "threads": threads,
        "seconds": round(elapsed, 2),
        "requests": total,
        "ok": len(latencies),
        "errors": errors[0],
        "error_rate": round(errors[0] / total * 100, 2) if total else 0.0,
        "rps": round(len(latencies) / elapsed, 1) if elapsed else 0.0,
        "p50_ms": round(percentile(latencies, 50), 1),
        "p95_ms": round(percentile(latencies, 95), 1),
        "p99_ms": round(percentile(latencies, 99), 1),
        "max_ms": round(latencies[-1], 1) if latencies else 0.0,
        "mean_ms": round(statistics.fmean(latencies), 1) if latencies else 0.0,
    }


def print_row(label, r):
    print(f"{label:<10} {r['rps']:>9} {r['p50_ms']:>8} {r['p95_ms']:>8} "
          f"{r['p99_ms']:>8} {r['max_ms']:>8} {r['error_rate']:>7}%  ({r['ok']}/{r['requests']})")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default="http://localhost:8088/api/job/1")
    ap.add_argument("--threads", type=int, default=200)
    ap.add_argument("--seconds", type=int, default=20)
    ap.add_argument("--warmup", type=int, default=3)
    ap.add_argument("--label", default="platform")
    ap.add_argument("--out", default=None, help="结果写入的 json 文件")
    ap.add_argument("--summary", nargs=2, metavar=("A", "B"), help="对比两份结果")
    args = ap.parse_args()

    if args.summary:
        rows = []
        for path in args.summary:
            with open(path, encoding="utf-8") as f:
                rows.append((path, json.load(f)))
        print(f"{'模型':<10} {'RPS':>9} {'P50':>8} {'P95':>8} {'P99':>8} {'MAX':>8} {'错误率':>8}")
        for path, r in rows:
            print_row(r.get("label", path), r)
        if len(rows) == 2:
            a, b = rows[0][1], rows[1][1]
            delta = (b["rps"] - a["rps"]) / a["rps"] * 100 if a["rps"] else 0
            print(f"\n吞吐变化：{delta:+.1f}%   "
                  f"P95 变化：{b['p95_ms'] - a['p95_ms']:+.1f} ms")
        return 0

    print(f"目标 {args.url}  并发 {args.threads}  时长 {args.seconds}s（预热 {args.warmup}s）")
    result = run(args.url, args.threads, args.seconds, args.warmup)
    result["label"] = args.label
    print(f"{'模型':<10} {'RPS':>9} {'P50':>8} {'P95':>8} {'P99':>8} {'MAX':>8} {'错误率':>8}")
    print_row(args.label, result)
    if args.out:
        with open(args.out, "w", encoding="utf-8") as f:
            json.dump(result, f, ensure_ascii=False, indent=2)
        print(f"已写入 {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
