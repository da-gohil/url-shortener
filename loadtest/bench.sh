#!/usr/bin/env bash
# One benchmark scenario: (re)start the app container with the given settings, wait for
# readiness, warm up for 15s (not recorded), then run the measured k6 pass.
#
#   loadtest/bench.sh <name> [KEY=VALUE ...]
#   e.g. loadtest/bench.sh cache-on-zipf SKEW=zipf
#        loadtest/bench.sh cache-off-zipf APP_CACHE_ENABLED=false SKEW=zipf
#        loadtest/bench.sh baseline-zipf APP_IMAGE=url-shortener:baseline-d75c9e7 SKEW=zipf
#
# Settings starting with APP_ go to the app container; the rest (SKEW, VUS, DURATION,
# KEYS) go to k6. Postgres and Redis must already be up and seeded (see README.md).
# The summary lands in docs/benchmarks/raw/<name>.json.
set -euo pipefail
cd "$(dirname "$0")/.."

name=$1; shift
app_env=(APP_RATELIMIT_REDIRECTSPERIPPERMINUTE=100000000)
k6_env=()
for kv in "$@"; do
  case $kv in APP_*) app_env+=("$kv") ;; *) k6_env+=(-e "$kv") ;; esac
done

env "${app_env[@]}" docker compose --profile app up -d --no-deps --force-recreate app >/dev/null 2>&1
for _ in $(seq 1 60); do
  curl -fs localhost:${APP_PORT:-8080}/actuator/health/readiness >/dev/null 2>&1 && break
  sleep 1
done

k6() {
  docker run --rm -i --network url-shortener_default \
    -v "$PWD/loadtest:/scripts" -v "$PWD/docs/benchmarks/raw:/results" \
    grafana/k6 run -q -e BASE_URL=http://app:8080 "${k6_env[@]}" "$@" /scripts/redirect.js
}
mkdir -p docs/benchmarks/raw
k6 -e DURATION=15s -e SUMMARY_PATH=/results/.warmup.json >/dev/null
k6 -e SUMMARY_PATH="/results/$name.json"
