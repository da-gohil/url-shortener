# Benchmarks

Local measurements of the redirect path (`GET /s/{key}`), the numbers behind the
performance claims in [DESIGN.md](../DESIGN.md). They come from one laptop, where k6,
the app, Postgres and Redis share the same CPU, so read them as a comparison between
scenarios, not as production capacity.

## Results

Run on 2026-12-21: Apple M3 Pro (11 cores, 18 GB), macOS 27, Docker Desktop VM with
11 CPUs and 8 GB, holding k6, the app, Postgres and Redis together. Output of
`python3 loadtest/summarize.py`, unedited: median of 3 runs, with the min to max range.

| Scenario | Runs | Requests/s | p50 ms | p95 ms | p99 ms | max ms | Non-302 |
|---|---|---|---|---|---|---|---|
| baseline-uniform | 3 | 7,872 (2,974 to 8,059) | 5.13 (4.88 to 9.04) | 16.00 (15.27 to 56.97) | 29.32 (27.67 to 127.41) | 217.6 (137.9 to 1274.1) | 0 of 1,134,282 |
| baseline-zipf | 3 | 7,837 (5,074 to 11,473) | 4.86 (3.85 to 6.52) | 15.92 (9.83 to 28.39) | 32.76 (14.67 to 59.09) | 432.7 (50.0 to 573.2) | 0 of 1,463,922 |
| cache-off-uniform | 3 | 19,208 (8,273 to 30,681) | 1.94 (1.22 to 3.75) | 5.96 (3.62 to 16.56) | 10.44 (6.15 to 39.17) | 106.5 (61.2 to 289.2) | 0 of 3,490,032 |
| cache-off-zipf | 3 | 12,657 (11,205 to 34,848) | 2.72 (1.12 to 2.77) | 9.59 (3.06 to 12.09) | 20.94 (4.89 to 27.30) | 233.0 (32.5 to 238.7) | 0 of 3,522,734 |
| cache-on-uniform | 3 | 28,251 (11,619 to 35,235) | 1.33 (1.13 to 3.05) | 3.91 (2.85 to 10.57) | 7.40 (5.31 to 20.44) | 73.0 (54.2 to 137.4) | 0 of 4,506,445 |
| cache-on-zipf | 3 | 24,005 (10,158 to 32,235) | 1.57 (1.21 to 3.07) | 4.56 (3.09 to 13.20) | 8.39 (5.95 to 30.33) | 215.1 (181.0 to 1026.4) | 0 of 3,984,499 |

What it shows:

- **About 3x the throughput of the baseline**, with every request answered `302`:
  the median goes from about 7,900 to 24,000-28,000 redirects/s, and p95 latency from
  about 16 ms to about 4 ms.
- **Most of the gain comes from buffering clicks**, not from Redis. The cache-off runs,
  which still read Postgres on every redirect but no longer write to it or open a
  transaction for it, already reach
  about 13,000-19,000/s. The cache adds roughly another 1.5x on top and halves the p95.
- **The runs are noisy.** One laptop runs everything, so a run can land at a third of
  another's speed (see the ranges), and the cache-off and cache-on ranges overlap. Trust
  the medians as a direction, not as exact numbers.
- Uniform traffic is no slower than zipf here: all 10,000 links fit easily in Redis and
  in Postgres's memory, so skew doesn't change the hit rate. It would matter with far
  more links than memory.

## Scenarios

| Scenario | App | Cache | Traffic |
|---|---|---|---|
| `baseline-zipf`, `baseline-uniform` | image built from `d75c9e7`, before the cache and click buffer (synchronous `UPDATE` per click) | none | zipf / uniform |
| `cache-off-zipf`, `cache-off-uniform` | current | `APP_CACHE_ENABLED=false` | zipf / uniform |
| `cache-on-zipf`, `cache-on-uniform` | current | Redis | zipf / uniform |

- **zipf**: 80% of requests go to the hottest 1% of keys, like real link traffic.
  **uniform**: every key equally likely, the cache's worst case.
- 10,000 seeded public links, 50 virtual users, 60 s measured after a 15 s warm-up that
  is not recorded.
- Each scenario runs 3 times. The table shows the median and the min..max range, so no
  single run is picked.
- The redirect rate limit is raised for the run: every request comes from one IP.

## Reproduce

From the repo root, with Docker running:

```bash
# app images: current, and the baseline before the redirect-path changes
./mvnw spring-boot:build-image
git worktree add /tmp/baseline d75c9e7 && (cd /tmp/baseline && ./mvnw spring-boot:build-image \
  -Dspring-boot.build-image.imageName=url-shortener:baseline-d75c9e7)

# Postgres and Redis, seeded with 10,000 links
docker compose up -d postgres redis
docker exec -i url-shortener-db psql -U postgres -d urlshortener-db < loadtest/seed.sql

# the matrix: 6 scenarios x 3 runs, about 30 minutes
for r in 1 2 3; do
  for skew in zipf uniform; do
    loadtest/bench.sh baseline-$skew-r$r APP_IMAGE=url-shortener:baseline-d75c9e7 SKEW=$skew
    loadtest/bench.sh cache-off-$skew-r$r APP_CACHE_ENABLED=false SKEW=$skew
    loadtest/bench.sh cache-on-$skew-r$r SKEW=$skew
  done
done

python3 loadtest/summarize.py
```

Raw k6 summaries land in `docs/benchmarks/raw/`. See [loadtest/README.md](../../loadtest/README.md)
for running k6 by hand.

## Failure tests

Failure behaviour is checked by automated tests against real Postgres and Redis
(Testcontainers), not by load runs:

| Failure | Expected | Test |
|---|---|---|
| Redis down | every cache call falls through to the database quickly | `LinkCacheIntegrationTest.withRedisDownEveryCallFallsThroughQuickly` |
| Postgres down | a quick 503 with `Retry-After`, not a 500 or a hang | `HomeControllerWebTest.anUnreachableDatabaseIsAQuick503NotA500`, `aTransactionThatCannotStartIsAlsoA503` |
| Postgres down during a click flush | counts stay in memory for the next flush | `ClickCounterTest.clicksAreKeptWhenTheTransactionCannotEvenOpen`, `clicksFromAFailedFlushAreKeptForTheNextOne` |
| Link disabled while cached | stops redirecting at once | `LinkCacheIntegrationTest.disablingALinkStopsItRedirectingFromTheCacheAtOnce` |
| One IP floods redirects | 429 before any lookup | `HomeControllerWebTest.anIpOverTheRedirectLimitGets429WithoutTouchingTheService` |

Not tested: Redis or Postgres failing in the middle of a load run.
