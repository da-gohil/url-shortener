# Benchmarks

Local measurements of the redirect path (`GET /s/{key}`), the numbers behind the
performance claims in [DESIGN.md](../DESIGN.md). They come from one laptop, where k6,
the app, Postgres and Redis share the same CPU, so read them as a comparison between
scenarios, not as production capacity.

## Results

_Pending: the full matrix below has not been run to completion yet._ The table will be
the output of `python3 loadtest/summarize.py`, pasted here unedited, together with the
machine it ran on.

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
