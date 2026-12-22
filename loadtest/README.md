# Redirect load test

A k6 load test for `GET /s/{shortKey}`. k6 runs from the `grafana/k6` Docker image, so nothing needs installing.
All commands run from the repo root.

## 1. Start Postgres and seed

```bash
docker compose up -d
docker exec -i url-shortener-db psql -U postgres -d urlshortener-db < loadtest/seed.sql
```

The seed adds 10,000 public, non-expiring links `lt00001` .. `lt10000` and is safe to re-run.
Remove them with `docker exec -i url-shortener-db psql -U postgres -d urlshortener-db < loadtest/cleanup.sql`.

## 2. Start the app

The per-IP redirect rate limit (`app.rate-limit.redirects-per-ip-per-minute`) must be raised: every k6 request
comes from one IP, so the default limit turns most of the run into 429s.

```bash
# cache on (default)
APP_RATELIMIT_REDIRECTSPERIPPERMINUTE=100000000 ./mvnw spring-boot:run

# cache off
APP_RATELIMIT_REDIRECTSPERIPPERMINUTE=100000000 APP_CACHE_ENABLED=false ./mvnw spring-boot:run
```

## 3. Run k6

```bash
mkdir -p docs/benchmarks/raw
docker run --rm -i -v "$PWD/loadtest:/scripts" -v "$PWD/docs/benchmarks/raw:/results" grafana/k6 run \
  -e VUS=50 -e DURATION=60s -e SKEW=zipf -e SUMMARY_PATH=/results/redirect-cache-on-zipf.json \
  /scripts/redirect.js
```

| Variable | Default | Meaning |
|---|---|---|
| `BASE_URL` | `http://host.docker.internal:8080` | App URL as seen from the container (on Linux add `--add-host=host.docker.internal:host-gateway`) |
| `KEYS` | `10000` | How many seeded keys to spread over (max 99999) |
| `VUS` | `50` | Concurrent virtual users |
| `DURATION` | `60s` | Run length |
| `SKEW` | `zipf` | `zipf`: 80% of requests go to the hottest 1% of keys. `uniform`: every key equally likely |
| `SUMMARY_PATH` | `/results/summary.json` | Where the full JSON summary is written inside the container |

Requests do not follow redirects and are checked for status 302. The p95 and error-rate targets printed after
the summary are informational and never fail the run. Repeat step 2 with the cache off and change
`SUMMARY_PATH` to compare.

These are local, single-machine numbers: k6, the app and Postgres share one host's CPU, so treat them as a
relative comparison (cache on vs off, zipf vs uniform), not production capacity.
