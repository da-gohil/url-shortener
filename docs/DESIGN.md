# URL Shortener: Design

Status: implemented on one machine. Numbers in this document are **local benchmarks**
(see [benchmarks](benchmarks/README.md)), not production measurements. Anything marked
_not tested_ is design only.

## Context

A web app that turns long URLs into `/s/{key}` links, counts clicks, and lets signed-in
users keep private links. Admins can disable any link. The redirect is the hot path: it
is public, read-heavy, latency-sensitive, and an obvious target for abuse.

The app started as a single Spring Boot service on Postgres where every redirect did a
lookup plus an `UPDATE ... click_count + 1` on the link's row. This document covers the
changes that made the redirect path scale and degrade gracefully.

## Goals and non-goals

Goals
- Redirects stay fast under skewed traffic (a few links get most clicks).
- Redirects keep working when the cache is down, and cached links keep working when the
  database is down.
- Disabling or editing a link takes effect at once, on every instance.
- Every claim about performance is backed by a reproducible benchmark in this repo.

Non-goals
- Per-click analytics (referrer, geography, time series). Only a total count is kept.
- Multi-region deployment, sharding and read replicas: designed below, not built.
- Exact real-time click counts. Counts may lag by about a second.

## Scale assumptions (design target)

| | Value | How |
|---|---|---|
| New links | 1M/day | ~12/s average, ~60/s at a 5x peak |
| Reads:writes | 100:1 | |
| Redirects | 100M/day | ~1,160/s average, ~6,000/s at peak |
| Rows after 5 years | ~1.8B | 1M x 365 x 5 |
| Storage | ~900 GB | ~500 bytes/row with indexes, before replication |

These are targets for the design, not measured traffic.

## Design

```mermaid
flowchart LR
    client([Browser]) -->|GET /s/key| app[Spring Boot app]
    app -->|1. GET link:key| redis[(Redis)]
    app -->|2. on miss: SELECT by short_key| pg[(Postgres)]
    app -->|record click in memory| buffer[[Click buffer]]
    buffer -->|every 1s: one batched UPDATE| pg
    admin([Admin edits / disables]) --> app
    app -->|after commit: DEL link:key| redis
```

### Short keys

Seven random base62 characters (62^7 = 3.5 trillion keys), generated independently on
each instance with `SecureRandom`. At 1.8B links about 0.05% of the space is used, so a
new key collides about once in 2,000 creates, and a guessed key hits a real link about
once in 2,000 tries.

Creation inserts straight away and lets the unique index on `short_key` detect a
collision, retrying with a fresh key up to three times. An earlier version checked
`existsByShortKey` first, which cost an extra round trip and left a race between the
check and the insert. Only the `short_urls_short_key_key` constraint triggers a retry;
any other violation is rethrown (`ShortUrlService.isShortKeyCollision`, tested against a
real Postgres).

### Redirect: 302, never cached by the client

Redirects are `302` with `Cache-Control: no-store` (Spring Security's default headers).
A `301` would let browsers and CDNs skip the server, which would lose clicks and keep a
link working after it is disabled or expires. Read scaling comes from the server-side
cache instead, where it stays under our control.

### Cache: Redis, cache-aside

- **Lookup**: `GET link:{key}`; on a miss, read Postgres and `SET` the entry.
- **What is cached**: the link record (id, URL, owner, private, disabled, expiry), not a
  yes/no answer. The visibility, expiry and disabled checks run on every request
  (`CachedLink.resolvesFor`), so private links stay private and one entry serves every
  viewer.
- **TTL**: one hour, or the time until the link expires if sooner, so an expired link
  is never served from cache.
- **Invalidation**: edit, disable and delete call `evictAfterCommit`, which deletes the
  entry after the database transaction commits. Deleting before the commit would let a
  concurrent miss re-cache the old row.
- **Failure**: Redis commands time out after 100 ms, and while Redis is unreachable the
  Lettuce client rejects commands at once instead of queueing them. Every cache error
  falls through to Postgres and is counted in `cache.requests{result="error"}`.
- **No transaction on the redirect**: `accessOriginalUrl` runs with
  `Propagation.NOT_SUPPORTED`, so a cache hit takes no database connection. That is
  what lets cached links redirect while Postgres is down.

Known gap: a miss that reads the row just before an admin's change commits can write
the old value after the eviction runs (the classic cache-aside race). The stale entry
lives until its TTL (at most an hour). The usual fixes are a second delayed delete or
versioned entries; neither is built.

### Click counting: buffered, flushed once a second

A redirect only does `pending.merge(id, 1, Long::sum)` on a `ConcurrentHashMap`. A
scheduled task removes each entry and writes all of them in one batched
`UPDATE short_urls SET click_count = click_count + ? WHERE id = ?`, inside one
transaction, once a second, plus once more on shutdown.

- `merge` and `remove` are atomic per key, so a click recorded during a flush either
  goes with it or waits for the next one. A test races 1,000 visits against 20 flushes
  and checks the database total is exactly 1,000.
- Rows are updated in id order so two instances flushing at once cannot deadlock.
- If a flush fails, the counts go back into the buffer. The buffer holds one entry per
  link, not per click, so a database outage grows it only to the number of distinct
  links clicked.
- Trade-off: counts lag by up to a second, and a crash (not a normal shutdown) loses up
  to a second of that instance's clicks.

### Data layer

`short_urls` has a unique index on `short_key` (the redirect lookup), an index on
`(created_by, created_at DESC)` for each user's link list (it also covers the foreign
key), and a partial index on `expires_at` for links that have one. Schema changes go
through Flyway; Hibernate only validates.

### Abuse

- Destination checks before a link is accepted: it must be reachable, resolve to a
  public address (no SSRF into private networks), not be on the blocklist, and pass
  Google Safe Browsing when a key is configured.
- Per-IP limits on redirects (600/min), link creation, registration and sign-in
  attempts, all in-memory fixed windows (`FixedWindowRateLimiter`). Refusals are counted
  in `ratelimit.rejections{limiter=...}`.
- Private, expired, disabled and unknown keys all return the same 404, so a private key
  cannot be confirmed by probing.

### Reliability

| Failure | Behaviour |
|---|---|
| Redis down | Redirects go to Postgres; readiness stays UP (Redis is not in the readiness group) |
| Postgres down | Cached links redirect; misses and DB-backed pages return 503 with `Retry-After: 5` within ~2 s (Hikari `connection-timeout=2000`); click counts wait in memory |
| Shutdown | Graceful (Spring Boot default); final click flush |

See [failure tests](benchmarks/README.md#failure-tests) for what was measured.

### Operability

- `/actuator/health/liveness` and `/actuator/health/readiness` (readiness includes the
  database).
- `/actuator/prometheus` with latency histogram buckets for every route (tagged by
  route template, never by key), plus `cache.requests`, `clicks.flushed`,
  `clicks.flush.failures` and `ratelimit.rejections`.
- One ECS JSON object per log line.

### Testing

Unit tests (JUnit 5, Mockito), MVC slice tests, and integration tests against real
Postgres 17 and Redis 7 started by Testcontainers. The k6 load test and the failure
drills are in `loadtest/` and `docs/benchmarks/`.

## Alternatives considered

| Choice | Alternative | Why not |
|---|---|---|
| Random 7-char keys | DB sequence encoded in base62 | No collisions, but keys are sequential and easy to enumerate, and every create depends on one sequence |
| | Snowflake-style 64-bit ids | Needs a unique worker id per instance and gives ~11-char keys; too much machinery for ~60 creates/s |
| | Hash of the URL | Collisions grow when truncated, and the same URL always gets the same key, which breaks private links and per-user expiry |
| 302 + no-store | 301 | Free read scaling, but loses clicks and makes disable/expiry unenforceable for anyone who cached it |
| Redis cache-aside | In-process cache per instance (e.g. Caffeine) | Faster, but an admin's disable would not reach other instances until their TTL ran out |
| Buffered counts | Increment in Redis, flush to DB | Survives app crashes, but puts Redis on the write path and still needs the flush job |
| | Click events to a log (Kafka / Pub/Sub) | The right answer for per-click analytics at large scale; heavy to run for a total count |
| In-memory rate limits | Redis-backed limiter | Correct across instances, but makes sign-in protection depend on Redis being up |

## Scaling 100x beyond what was tested (not tested)

The local benchmark exercises one app instance, one Postgres and one Redis on a laptop.
At 100x that load:

1. **App tier**: stateless apart from sessions and in-memory rate limits; run N instances
   behind a load balancer. Sessions move to a shared store (e.g. Spring Session on
   Redis) and rate limits to a shared limiter, or the limits are enforced at the edge.
2. **Hot keys**: put a small in-process cache with a seconds-long TTL in front of Redis
   for the hottest keys, so one viral link does not saturate a single Redis shard.
3. **Redis**: Redis Cluster, sharded by key. Losing a shard falls back to Postgres for
   that slice, which the fall-through path already handles.
4. **Postgres reads**: read replicas for redirect misses. Replica lag means a link
   created a moment ago can miss on a replica; on a replica miss, retry on the primary.
5. **Postgres writes and size**: hash-shard `short_urls` by `short_key`. A redirect
   knows its key, so it touches one shard; random keys spread evenly with no hotspots.
   A user's link list then becomes a scatter-gather, or reads a secondary
   `user_id -> short_key` table sharded by user.
6. **Clicks**: replace the in-memory buffer with an append-only event log (Kafka or
   Pub/Sub) and aggregate counts downstream. That also removes the crash-loss window and
   enables per-click analytics.
7. **Enumeration at scale**: a Bloom filter of existing keys per instance answers
   "definitely not a key" without touching the database, which blunts distributed scans
   the per-IP limit cannot stop.
