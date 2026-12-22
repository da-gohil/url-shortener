#!/usr/bin/env python3
"""Turn k6 summaries in docs/benchmarks/raw into a Markdown table.

Usage: python3 loadtest/summarize.py [raw_dir]

Files named <scenario>-r<N>.json are repetitions of one scenario. Each row shows the
median across repetitions, and the min..max range, so no single run is cherry-picked.
Latencies are k6's http_req_duration in milliseconds, measured inside the Docker VM.
"""
import json
import re
import statistics
import sys
from collections import defaultdict
from pathlib import Path

raw = Path(sys.argv[1] if len(sys.argv) > 1 else "docs/benchmarks/raw")
runs = defaultdict(list)
for path in sorted(raw.glob("*.json")):
    match = re.fullmatch(r"(.+)-r(\d+)", path.stem)
    if not match:
        continue
    metrics = json.loads(path.read_text())["metrics"]
    duration = metrics["http_req_duration"]["values"]
    checks = metrics["checks"]["values"]
    runs[match.group(1)].append({
        "rps": metrics["http_reqs"]["values"]["rate"],
        "p50": duration["p(50)"],
        "p95": duration["p(95)"],
        "p99": duration["p(99)"],
        "max": duration["max"],
        "failed": checks["fails"],
        "total": checks["passes"] + checks["fails"],
    })


def cell(values, fmt):
    mid = statistics.median(values)
    if len(values) == 1:
        return fmt.format(mid)
    return f"{fmt.format(mid)} ({fmt.format(min(values))} to {fmt.format(max(values))})"


print("| Scenario | Runs | Requests/s | p50 ms | p95 ms | p99 ms | max ms | Non-302 |")
print("|---|---|---|---|---|---|---|---|")
for scenario, reps in runs.items():
    failed = sum(r["failed"] for r in reps)
    total = sum(r["total"] for r in reps)
    print(f"| {scenario} | {len(reps)} | {cell([r['rps'] for r in reps], '{:,.0f}')} "
          f"| {cell([r['p50'] for r in reps], '{:.2f}')} | {cell([r['p95'] for r in reps], '{:.2f}')} "
          f"| {cell([r['p99'] for r in reps], '{:.2f}')} | {cell([r['max'] for r in reps], '{:.1f}')} "
          f"| {failed:,} of {total:,} |")
