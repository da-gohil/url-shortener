# URL Shortener

[![CI](https://github.com/da-gohil/url-shortener/actions/workflows/ci.yml/badge.svg)](https://github.com/da-gohil/url-shortener/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Java 25](https://img.shields.io/badge/Java-25-orange)
![Spring Boot 4.1](https://img.shields.io/badge/Spring%20Boot-4.1-6DB33F)
![Spring Security 7](https://img.shields.io/badge/Spring%20Security-7-6DB33F)
![Thymeleaf](https://img.shields.io/badge/Thymeleaf-3-005F0F)
![Bootstrap 5](https://img.shields.io/badge/Bootstrap-5.3-7952B3)
![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-336791)
![Redis 7](https://img.shields.io/badge/Redis-7-DC382D)

**A URL shortener with accounts, an admin dashboard and the defences a public
link shortener needs.** It turns long links into short `/s/{key}` links and
counts every click. Signed-in users keep private links and manage them from one
page, and admins moderate every link and account from a dashboard with an
audit log.

Because a link shortener is easy to abuse, every destination is checked before
it's accepted: it must exist, it must resolve to a public address (no SSRF into
the server's own network), and it mustn't be on a blocklist. Sign-in,
sign-up, link creation and redirects are rate-limited.

The redirect path is built to stay fast and keep working when parts fail: links
are cached in Redis, clicks are buffered in memory and written once a second,
and a database outage turns into quick 503s instead of hung requests. The
[design doc](docs/DESIGN.md) explains each choice and the alternatives, and
[docs/benchmarks](docs/benchmarks/README.md) shows how it is measured. It runs
on your own computer with one command, with PostgreSQL and Redis started for you
in Docker.

![The My URLs page: link stats, search and filters, and a table of links with edit and delete buttons](docs/images/my-urls.png)

## Contents

- [Features](#features)
- [Screenshots](#screenshots)
- [Quick start](#quick-start)
- [How to use it](#how-to-use-it)
- [Configuration](#configuration)
- [Tech stack](#tech-stack)
- [Architecture](#architecture)
- [Design and benchmarks](#design-and-benchmarks)
- [Development](#development)
- [Testing](#testing)
- [Operations](#operations)
- [Troubleshooting](#troubleshooting)
- [Security](#security)
- [Known limitations](#known-limitations)
- [License](#license)

## Features

| Area | What you get |
|---|---|
| **Shortening** | Shorten any public `http(s)` link; `https://` can be left off. The new short link appears straight away with a copy button. Links created without signing in are public and expire after 30 days. |
| **Redirects and clicks** | `/s/{key}` redirects (`302`, never cached by the browser) to the destination and counts a click. Lookups are cached in Redis; clicks are buffered in memory and added to the database in one batch a second, so a popular link doesn't turn every visit into a write. |
| **Public links** | The home page lists every public link, with pagination and a copy button on each one. |
| **Accounts** | Registration and sign-in, with BCrypt-hashed passwords. A new account is signed in straight away and lands on *My URLs*. Every sign-up is recorded in the audit log. |
| **Private links** | Only their owner can open them. For anyone else a private link returns the same 404 as an unknown key, so it can't be found by guessing. |
| **Expiry** | Signed-in users choose an expiry in days, or never. |
| **My URLs** | Stats (links, total clicks, active, expired); search by short key or destination; filter by visibility and status; sort by newest, oldest, most clicks or soonest expiry. Filters live in the URL, so paging and bookmarks keep them. Select-all and bulk delete, plus a delete button on each row. |
| **Editing a link** | Make it public or private, and keep, remove or reset its expiry. The destination is fixed, so a link you've already shared keeps going where it went. |
| **Admin: Overview** | Site-wide totals, a chart of links created per day over the last 14 days (with a table view), and the most-clicked links. |
| **Admin: Links** | Every link, with the same search, filters and sorting, plus a filter by owner (one user or guests). Edit, delete, and **disable/enable**: a disabled link stops redirecting but keeps its record, clicks and short key. |
| **Admin: Users** | Search accounts, see each user's link count, **make/remove admin**, and **disable/enable** accounts. Changes take effect at once, because the user's live session is ended. An admin can't demote or disable themselves, so there's always at least one admin. |
| **Admin: Audit log** | Who edited, deleted, disabled or changed the role of what, and when. Each entry is written in the same transaction as the change it records. |
| **About page** | Explains how the service works and what each kind of account can do. Its numbers (guest expiry, guest rate limit) are read from configuration, so they always match the app. |
| **Works on any screen** | Every page fits a 390 px phone screen, and works with a keyboard and without JavaScript. |

Admins can do everything a user can (role hierarchy `ADMIN > USER`).

## Screenshots

| Home | Admin overview |
|---|---|
| ![The home page: the shorten form and the list of public links](docs/images/home.png) | ![The admin overview: site totals, links created per day and the most-clicked links](docs/images/admin-overview.png) |

| Phone |
|---|
| <img src="docs/images/phone.png" alt="My URLs on a phone, with stat cards stacked two by two" width="300"> |

All screenshots use the sample data from `db/seed`.

## Quick start

You need **JDK 25** and [Docker Desktop](https://www.docker.com/products/docker-desktop/)
(or Docker Engine with Compose v2). Maven comes with the project (`./mvnw`).

```bash
git clone https://github.com/da-gohil/url-shortener.git
cd url-shortener
./mvnw spring-boot:run
```

Spring Boot starts the PostgreSQL and Redis containers from [compose.yaml](compose.yaml)
itself and stops them when the app exits. Flyway creates the schema and loads the
sample data. Open **http://localhost:8080** and sign in with one of the sample
accounts:

| Email | Password | Role |
|---|---|---|
| `admin@example.com` | `password` | Admin |
| `john.doe@example.com` | `password` | User |
| `jane.smith@example.com` | `password` | User |

These come from the seed migrations in `src/main/resources/db/seed`, which run
only because `spring.flyway.locations` includes that folder. Anywhere real, leave
them out with `SPRING_FLYWAY_LOCATIONS=classpath:db/migration`, so no account with
a known password is ever created.

`curl http://localhost:8080/ping` answers once the app is up. If it doesn't
start, see [Troubleshooting](#troubleshooting).

To run the app in a container too (image built with Cloud Native Buildpacks, no
Dockerfile):

```bash
./mvnw spring-boot:build-image
docker compose --profile app up
```

Ports already in use? Move them, e.g. `POSTGRES_PORT=5433 REDIS_PORT=6380 APP_PORT=8081`.

## How to use it

1. **Shorten a link** from the home page, signed in or not. Signed out, the link
   is public and expires in 30 days.
2. **Register** to keep links private and choose their expiry. You're signed in
   straight away.
3. **Manage your links** under *My URLs*: search, filter, edit visibility and
   expiry, or delete several at once.
4. **Share** the short link with the *Copy* button. Each visit counts a click.
5. **Moderate as an admin** under *Admin Dashboard*: disable a bad link, disable
   an abusive account, promote another admin, and review the audit log.

## Configuration

All settings live in [application.properties](src/main/resources/application.properties).
Any of them can be overridden with an environment variable, upper-cased with
dots and dashes turned into underscores (e.g. `APP_PAGE_SIZE=20`).

| Setting | Default | What it does |
|---|---|---|
| `app.base-url` | `http://localhost:8080` | Used to build short links, and to spot links back to this site. |
| `app.default-expiry-in-days` | `30` | Expiry for links created without signing in. |
| `app.validate-original-url` | `true` | Check that a destination exists before shortening it. |
| `app.page-size` | `10` | Rows per page in every listing. |
| `app.cache.enabled` | `true` | Cache redirect lookups in Redis. Off only to benchmark without it. |
| `app.url-safety.blocked-hosts` | (empty) | Comma-separated hosts (and their subdomains) that can't be shortened. |
| `app.url-safety.safe-browsing-api-key` | (empty) | Google Safe Browsing v4 key; blank turns the lookup off. Set it via `APP_URL_SAFETY_SAFE_BROWSING_API_KEY` rather than committing it. |

**Rate limits** (in memory, per instance).

| Setting | Default | What it does |
|---|---|---|
| `app.rate-limit.anonymous-links-per-hour` | `10` | Link-creation attempts per IP when signed out. |
| `app.rate-limit.user-links-per-hour` | `100` | Link-creation attempts per signed-in user (admins are exempt). |
| `app.rate-limit.login-failures-per-account` | `5` | Failed sign-ins for one email before it's locked. |
| `app.rate-limit.login-failures-per-ip` | `20` | Failed sign-ins from one IP before it's locked. |
| `app.rate-limit.login-lockout-minutes` | `15` | How long a lock lasts. |
| `app.rate-limit.registrations-per-ip-per-hour` | `5` | Registration attempts per IP that pass form validation. |
| `app.rate-limit.redirects-per-ip-per-minute` | `600` | Short-link redirects per IP; caps how fast one client can guess keys. |

**Database.** The defaults match [compose.yaml](compose.yaml): database
`urlshortener-db` on `localhost:5432`, user `postgres`, password `abc123`.
Override them with `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and
`SPRING_DATASOURCE_PASSWORD`. These are development credentials; use your own
anywhere else. The app waits at most 2 s for a database connection
(`spring.datasource.hikari.connection-timeout`), then answers 503.

**Redis.** `localhost:6379` by default; override with `SPRING_DATA_REDIS_HOST` and
`SPRING_DATA_REDIS_PORT`. Commands time out after 100 ms
(`spring.data.redis.timeout`), and the request then goes to the database, so a slow
or missing Redis never breaks a redirect.

## Tech stack

**Backend**

| | |
|---|---|
| Language and framework | Java 25, Spring Boot 4.1 (Web MVC, Security, Data JPA, Validation) |
| Database | PostgreSQL 17; schema owned by Flyway migrations `V1` to `V8`, validated by Hibernate at startup |
| Cache | Redis 7 (Spring Data Redis, Lettuce), cache-aside for redirect lookups |
| Observability | Spring Boot Actuator health probes, Micrometer metrics in Prometheus format, JSON (ECS) logs |
| Auth | Spring Security 7 form login, BCrypt passwords, role hierarchy, `@PreAuthorize` method security |
| Queries | Spring Data JPA (Hibernate) with JPA Specifications for search and filters |

**Frontend**

| | |
|---|---|
| Rendering | Thymeleaf with Layout Dialect and Spring Security extras, rendered on the server |
| UI | Bootstrap 5.3 (WebJar), one small `app.js` for copy buttons, select-all and confirmations |

**Infrastructure and quality**

| | |
|---|---|
| Local services | Docker Compose, started and stopped by Spring Boot's Docker Compose support |
| Container image | Cloud Native Buildpacks (`./mvnw spring-boot:build-image`) |
| Tests | JUnit 5, Mockito, AssertJ, MockMvc and Spring Security Test, against real PostgreSQL and Redis started by Testcontainers |
| Load tests | k6 in Docker ([loadtest/](loadtest/README.md)) |
| CI | GitHub Actions: `./mvnw verify` on every push to `main` and every pull request |

## Architecture

```mermaid
flowchart LR
    Browser["Browser<br/>HTML forms"] --> Filters["Security filters<br/>sign-in throttle, CSRF, URL rules"]
    Filters --> Controllers["Controllers<br/>Home, Auth, Admin"]
    Controllers --> Services["Services<br/>@PreAuthorize, URL safety, audit log"]
    Services -->|"redirect lookups first"| Cache[("Redis 7")]
    Services --> DB[("PostgreSQL 17")]
    Services -.->|"click counts, batched every second"| DB
    Services -.->|"check destination exists"| Web["Destination site"]
    Services -.->|"optional"| GSB["Google Safe Browsing"]
```

```
src/main/java/com/darshangohil/urlshortener/
├── config/           security filter chain, method security, role hierarchy, Redis client
├── domain/
│   ├── entities/     JPA entities: ShortUrl, User, AuditEvent
│   ├── models/       DTOs, commands, filters, stats records
│   ├── repository/   Spring Data repositories and JPA Specifications
│   ├── exception/    domain errors (not found, unsafe URL, self-modification…)
│   └── services/     business logic, authorization, URL safety, audit log, link cache, click buffer
└── web/
    ├── controllers/  Home / My URLs, auth, admin, /ping
    ├── security/     rate limiting, sign-in throttling, sign-in after registration
    ├── dtos/         form objects
    └── utils/        filter links, current-user helpers
src/main/resources/
├── db/migration/     Flyway schema migrations V1 and V4 to V8
├── db/seed/          sample accounts and links (V2, V3), local development only
├── templates/        Thymeleaf pages (layout.html decorates the rest) and shared fragments
└── static/           styles.css, app.js, favicon.svg
```

The rules the code keeps:

- **Authorization in two layers.** URL rules in the security filter chain, and
  `@PreAuthorize` on the service methods, with ownership checks for editing and
  deleting links. A controller that forgets a check still can't reach the data.
- **Private means invisible.** A private link opened by anyone but its owner
  returns the same 404 as an unknown key.
- **Every admin action is audited** in the same transaction as the change, so
  there's never a change without its log entry, or the other way round.
- **Destinations never change.** Editing a link changes its visibility and
  expiry only, so a shared short link can't be pointed somewhere else.
- **Disabling keeps the record.** A disabled link or account stops working but
  keeps its history, and can be enabled again.
- **No network calls inside a database transaction.** Checking that a
  destination exists can take a minute; it runs before the short transaction
  that saves the link, so slow URLs can't use up the connection pool and stall
  redirects.
- **Redis is an optimisation, never a dependency.** Every cache error falls
  through to the database, and a cached entry is dropped only after the change
  to its link commits, so a concurrent read can't cache the old row again.
- **Flyway owns the schema.** Hibernate only validates that the entities match
  it (`ddl-auto=validate`), so a forgotten migration fails at startup instead of
  being patched over in development.
- **No inline scripts or unescaped output.** That's what lets the strict
  Content-Security-Policy block scripts from anywhere else.

## Design and benchmarks

[docs/DESIGN.md](docs/DESIGN.md) is the design doc: scale targets, key generation,
why redirects are `302`, the cache and its invalidation, click buffering, failure
behaviour, the alternatives considered, and how the design would scale 100x.

[docs/benchmarks](docs/benchmarks/README.md) holds the redirect benchmark: before vs.
after the cache, with skewed and uniform traffic, three runs each, reproducible with
`loadtest/bench.sh`, plus the failure cases and the tests that check them. On one
laptop, redirects went from about 7,900/s (p95 16 ms) before these changes to about
24,000-28,000/s (p95 about 4 ms) after, with no failed requests; the page explains how
noisy those numbers are and where the gain comes from.

## Development

You need **JDK 25** and Docker.

```bash
./mvnw spring-boot:run
```

`spring.thymeleaf.cache=false` is set, so template changes show on a browser
refresh without a restart.

- **Schema changes** go in a new `src/main/resources/db/migration/V<n>__description.sql`.
  Never edit an applied migration.
- **Pages** decorate `templates/layout.html`; the URL table, filter bar, pager,
  admin tabs and alerts are shared fragments in `templates/fragments/`.
- **Every page must work without JavaScript.** `app.js` only adds copy buttons,
  select-all and delete confirmations on top of normal form posts.
- **Accessibility** is part of each page: one `<h1>`, a skip link and `<main>`
  landmark, form errors tied to their field with `aria-describedby`, and buttons
  repeated on each row that say which row they act on.
- **To try it without the network check** (offline, or with made-up URLs), run
  with `--app.validate-original-url=false`.

## Testing

The integration tests start their own PostgreSQL 17 and Redis 7 containers with
Testcontainers, so all they need is Docker running:

```bash
./mvnw verify
```

Tests that write data roll back or clean up after themselves. Flyway builds the
schema from the migrations on startup, and Hibernate validates the entities
against it, so a missing migration fails the build. They cover:
- authorization on every service method, for guests, users and admins
  (`ShortUrlServiceSecurityTest`, `UserServiceSecurityTest`);
- ownership: users can't edit or delete each other's links (`OwnershipIntegrationTest`);
- the SSRF guard on private, loopback, link-local and IPv6 ranges, including
  each redirect hop (`DestinationGuardTest`, `UrlExistenceValidatorRedirectTest`);
- the URL safety policy and Safe Browsing client (`UrlSafetyPolicyTest`, `SafeBrowsingClientTest`);
- rate limits and the sign-in lockout, including a burst of parallel guesses
  (`FixedWindowRateLimiterTest`, `LoginThrottleTest`);
- buffered clicks: none lost or counted twice when 1,000 visits race 20 flushes, and
  kept for the next flush when the database is down (`ClickCounterTest`,
  `ShortUrlRepositoryIntegrationTest`);
- the Redis cache: TTLs, eviction only after commit, a disabled link stopping at
  once, and falling through quickly with Redis down (`LinkCacheIntegrationTest`);
- 7-character keys retrying on a real unique-index collision
  (`ShortUrlServiceTest`, `ShortUrlCreationIntegrationTest`);
- health probes and the Prometheus scrape (`ActuatorIntegrationTest`);
- the URL check running outside any transaction, and timestamps stored as exact
  instants (`ShortUrlCreationIntegrationTest`);
- password rules (`PasswordPolicyTest`);
- registration and sign-in after sign-up (`RegistrationIntegrationTest`);
- admin account changes ending live sessions, and the audit log
  (`AccountAdministrationIntegrationTest`, `AuditLogIntegrationTest`);
- every controller through MockMvc, including the redirect 429 and the 503 when the
  database is down (`HomeControllerWebTest`, `AuthControllerWebTest`,
  `AdminControllerWebTest`, `HealthCheckControllerWebTest`).

[CI](.github/workflows/ci.yml) runs `./mvnw verify` on every push to `main` and
every pull request.

A few tests of the URL checker call real websites and are skipped by default.
Run them with:

```bash
./mvnw test -Dtest=UrlExistenceValidatorTest -Dnetwork.tests=true
```

## Operations

| Task | Command |
|---|---|
| Start the app (and Postgres and Redis) | `./mvnw spring-boot:run` |
| Run everything in containers | `./mvnw spring-boot:build-image && docker compose --profile app up -d` |
| Check it's up | `curl http://localhost:8080/ping` |
| Liveness / readiness probes | `curl localhost:8080/actuator/health/liveness`, `.../readiness` (readiness includes the database) |
| Metrics (Prometheus format) | `curl localhost:8080/actuator/prometheus`; see `cache.requests`, `clicks.flushed`, `clicks.flush.failures`, `ratelimit.rejections`, `http.server.requests` |
| Start only Postgres and Redis | `docker compose up -d` |
| Stop them | `docker compose stop` |
| Database shell | `docker compose exec postgres psql -U postgres -d urlshortener-db` |
| Look at the cache | `docker compose exec redis redis-cli --scan --pattern 'link:*'` |
| Wipe the database and start fresh | `docker compose down -v` (deletes every link and account) |

The data lives in the `postgres_data` Docker volume, so it survives restarts.
Redis holds only cache entries; losing it loses nothing.

## Troubleshooting

| Symptom | Fix |
|---|---|
| `FATAL: role "postgres" does not exist` at startup | Another PostgreSQL (e.g. one from Homebrew) is already on port 5432, and the app connects to it instead of the container. Stop it (`brew services stop postgresql`), or map the container to another port and set `SPRING_DATASOURCE_URL` to match. |
| `Cannot connect to the Docker daemon` | Start Docker Desktop; the app starts Postgres and Redis through it, and the tests start their own containers. |
| `port is already allocated` | Something else uses 5432, 6379 or 8080. Move ours with `POSTGRES_PORT`, `REDIS_PORT` or `APP_PORT`. |
| Pages show "Service unavailable" (503) | The app can't reach Postgres within 2 s. Check `docker compose ps`; cached short links keep redirecting meanwhile. |
| Lots of 429s on short links in a load test | Every request comes from one IP. Raise `APP_RATELIMIT_REDIRECTSPERIPPERMINUTE`. |
| Every link is refused with "Could not reach URL" | The server checks destinations over the network. Check its internet access, or set `app.validate-original-url=false` for offline development. |
| A link to `localhost` or a private IP is refused | Expected: the SSRF guard only accepts destinations that resolve to public addresses. |
| "Too many failed sign-in attempts" | 5 failed attempts lock that email for 15 minutes, and 20 lock that IP. Wait, or restart the app in development (limits are in memory). |
| Rate limits treat every visitor as one IP | Behind a reverse proxy, set `server.forward-headers-strategy=native` so the real client IP is used. |
| Integration tests fail to start containers | Testcontainers needs a running Docker. |
| `Schema-validation: missing column` at startup | An entity changed without a migration. Add `V<n>__description.sql` for it; Hibernate no longer alters the schema itself. |

## Security

- **SSRF protection.** Before a link is accepted, the server checks that the URL
  exists. Every host it connects to, including each redirect hop (followed by
  hand, up to 5), must resolve to a public address. Loopback, private,
  link-local (including the cloud metadata address `169.254.169.254`),
  carrier-grade NAT and IPv6 private ranges are all refused.
- **Unsafe destinations are refused:** URLs with embedded credentials
  (`https://yourbank.com@evil.example`), links back to this site, a configurable
  host blocklist, and sites flagged by Google Safe Browsing if you configure an
  API key.
- **Rate limits:**
  - link creation: 10 attempts an hour per IP for guests, 100 per account for
    signed-in users;
  - redirects: 600 a minute per IP, so a scanner guessing keys can't push its
    whole request rate onto the database;
  - registration: 5 attempts an hour per IP. Only attempts that pass form
    validation count, so typos don't use the allowance up;
  - sign-in: locked for 15 minutes after 5 failed attempts for one email or 20
    from one IP. Every attempt is counted, in one atomic step, before the
    password is checked, so a burst of parallel guesses can't slip past the
    limit; a correct password hands its attempt back. The lockout message
    doesn't reveal whether the account exists.
- **Password rules:** 8 characters to 72 bytes (BCrypt's real limit, since emoji
  and accented letters take several bytes each); no common passwords, and
  nothing containing your name or email.
- **Sessions:** disabling an account or changing its role ends its live session
  at once.
- **Headers and forms:** a strict Content-Security-Policy (scripts only from this
  site; the page can't be framed), Referrer-Policy and Permissions-Policy. CSRF
  protection is on for every form. All values are HTML-escaped.

Keep API keys and real database credentials out of version control; pass them
as environment variables.

## Known limitations

This is a portfolio project, and a few things would need more work for
production:

- **Single instance only.** The link cache is shared in Redis, but rate limits
  and the session registry (used to sign users out when an admin changes their
  account) live in memory. Several instances would need those in a shared store
  such as Redis or Spring Session. [DESIGN.md](docs/DESIGN.md#scaling-100x-beyond-what-was-tested-not-tested)
  sketches the rest.
- **Click counts lag by up to a second**, and a crash (not a normal shutdown)
  loses up to a second of clicks.
- **A rare stale cache entry.** A cache miss that reads a link just before an
  admin's change commits can re-cache the old value for up to an hour (the
  classic cache-aside race).
- **Metrics are public.** `/actuator/prometheus` is on the app port; in
  production move it to a private `management.server.port`.
- **DNS rebinding.** A host can resolve to a public address during the SSRF
  check and a private one when the connection is made. Closing that gap needs
  an outbound proxy.
- **Per-account lockout can be abused.** Someone who knows an email address can
  lock that account out for 15 minutes.
- **Email addresses aren't verified.** A new account works immediately, so
  anyone can register with an address they don't own. Verification would need
  an SMTP server and confirmation tokens.
- **Registration says when an email is taken.** That tells a visitor the address
  has an account (sign-in doesn't). Without email verification there's no other
  way to tell someone why they can't register; the per-IP limit caps how fast
  addresses can be probed.
- **Common passwords come from a short bundled list.** A production system would
  check a breached-password service instead.
- **No deployment setup.** There's a container image and a Compose file, but no
  Kubernetes manifests or cloud deployment.

## License

[MIT](LICENSE) © Darshan Gohil
