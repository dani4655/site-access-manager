# Site Access Manager

[![CI](https://github.com/dani4655/site-access-manager/actions/workflows/ci.yml/badge.svg)](https://github.com/dani4655/site-access-manager/actions/workflows/ci.yml)

REST API for visitors, contractors, and entry permits at a secured industrial site.

A gate does not only need a badge database. It needs a decision: is this person expected, is the permit still valid, do they hold the safety training required for that zone, and are they on a deny list? When the answer is no, the refusal itself is a security event. This service is that decision, with an audit trail a security manager can defend afterwards.

The demo site, Helios Fabrication Campus, is fictional. The rules are the ones I use when a host asks for a contractor, a manager has to approve it, and a guard has to enforce it.

## What it does

- Sites and zones, with sensitivity (`PUBLIC`, `CONTROLLED`, `RESTRICTED`, `CRITICAL`) and an escort flag.
- People: employees, visitors, and contractors. Permits are for visitors and contractors. Employees are admitted on staff credentials.
- Permit workflow: `REQUESTED` → `APPROVED` or `REJECTED`, then `REVOKED` or `EXPIRED`.
- Time-boxed validity, a maximum visit length, and an explicit list of zones.
- Approval is blocked unless site induction (and restricted-area training, when the zones need it) covers the whole visit, and the person is not on an active deny list.
- A watch-list hit does not block entry. It is shown to the guard and written into the audit.
- Gate check-in and check-out. A refused entry is stored as `DENIED`, not thrown away as an HTTP error.
- Live roster of who is on site, permits expiring soon, and a daily gate-activity report in the site's timezone.
- Emergency muster: snapshot who is on site, check people off at a muster point, stream the roll over Server-Sent Events, and close with a compliance summary.
- JWT authentication and four roles. Every decision is appended to an audit log.
- Optional `Idempotency-Key` on check-in and check-out, and a Redis sliding window that temporarily locks login after repeated failures.

## Architecture

```mermaid
flowchart TB
  callers[Host, security manager, guard]
  api[Spring Boot API]
  security[Spring Security JWT and roles]
  services[Permit, gate, watchlist, and muster services]
  policy[AccessPolicy]
  audit[Audit log]
  outbox[(outbox_event)]
  db[(PostgreSQL)]
  redis[(Redis 7)]
  relay[Outbox relay]
  kafka[Kafka KRaft]
  topics[site.gate-events, site.permit-events, and site.muster-events]
  sse[Muster SSE stream]

  callers --> security --> api --> services
  api --> redis
  services --> policy
  services --> audit
  services --> db
  services --> outbox
  services --> sse
  audit --> db
  outbox --> db
  relay --> outbox
  relay --> kafka --> topics
```

Flyway owns the schema. Hibernate validates it and does not generate tables. The approval and gate rules live in `AccessPolicy`, which has no database and no Spring types, so the rules can be unit-tested on their own. Services apply those rules inside a transaction and write the audit row in the same transaction. That same transaction also writes an outbox row for every gate event, every permit status change, and every muster trigger, check-off, and close. A blocked approval is the exception: that attempt is committed on its own, because the permit change is rolled back and the attempt still has to be on the record. The outbox row is not written in that case, because the permit status did not change.

```mermaid
sequenceDiagram
  participant Host
  participant API
  participant Manager
  participant Guard
  Host->>API: Request a permit
  Note over API: Request is accepted before training is booked
  Manager->>API: Approve
  Note over API: Induction, restricted-area training, deny list
  Guard->>API: Check in
  API-->>Guard: CHECKED_IN, or a stored DENIED event
  Guard->>API: Check out
  Note over API: Exit is allowed even if the permit was revoked or has expired
```

## Performance

These figures are a local k6 benchmark on synthetic data (30 VUs, 4,000 iterations, PostgreSQL 16), not a production deployment. Check-in p50 went from 403.7 ms to 102.8 ms, p95 from 1,028.6 ms to 209.3 ms, and p99 from 1,521.5 ms to 299.3 ms. Throughput went from 36.81 to 146.37 check-ins/s, with 0 HTTP errors. Each admitted check-in is 9 queries, locked by `CheckInStatementCountTest`. The live-roster plan went from 209.662 ms to 16.831 ms. The runs, the plans, and the statement counts are in [docs/performance.md](docs/performance.md).

A separate pair of runs on 2026-12-17, on this VM, measured the hash chain against the build from `main` before it. Same script, 30 VUs, 4,000 iterations, 3,200 admitted check-ins, 0 HTTP errors. Check-in p50 went from 139.5661975 ms to 168.2257105 ms (+28.659513 ms) and p95 from 263.78546504999997 ms to 320.00134259999993 ms (+56.21587754999996 ms). Admitted throughput went from 133.1282237883445 / s to 129.48911019191274 / s. Hibernate still counts 9 statements; the lock and the head read are extra JDBC round trips. The raw k6 fields are in [docs/performance.md](docs/performance.md#audit-hash-chain).

The roster N+1 of 1,603 statements and the expiring-permit read of 881 statements were starving the Hikari pool. Set-based reads, the indexes in `V4__read_path_indexes.sql`, and a Hikari pool of 20 fixed that.

```bash
mvn -B -DskipTests package
SPRING_PROFILES_ACTIVE=load java -jar target/site-access-manager.jar
k6 run perf/morning-rush.js
```

## Why outbox?

A gate decision and a Kafka publish are two writes. If the service publishes and then the database rolls back, the stream contains an entry that never happened. If it commits and then the process dies before the publish, the stream misses an entry that did happen. Either failure leaves a downstream consumer arguing with the gate log.

The outbox is a row in PostgreSQL, inserted in the same transaction as the gate event, the permit status change, or the muster fact. The transaction stores both or it stores neither. A relay reads pending rows, publishes them, and only then marks them sent. If the broker is down, the row stays pending and the relay tries again with exponential backoff. Publishing is at least once: a crash after the broker accepts the record and before the row is marked sent can send that row twice. `eventId` is in the JSON body and in a Kafka header so a consumer can drop the duplicate. The message key is the person id, and the relay will not publish a later event for that person while an earlier one is still pending, so one person's stream stays in order.

```mermaid
sequenceDiagram
  participant API
  participant DB as PostgreSQL
  participant Relay as Outbox relay
  participant Kafka
  API->>DB: Commit the gate or permit change and the outbox row
  Relay->>DB: Read pending rows
  Relay->>Kafka: Publish, key is personId, header is eventId
  Relay->>DB: Mark the row sent
  Note over Relay,Kafka: A failed publish leaves the row pending and retries with backoff
```

`app.kafka.enabled` defaults to false. The API, the tests, and `mvn spring-boot:run` without a broker still commit gate and permit changes, and they still write the outbox row. Setting the flag starts the relay and nothing else about the request path changes. The contract, the header, and the field mapping onto the anomaly detector's `EventCreate` model are in [docs/events.md](docs/events.md).

Gauges `outbox.pending` and `outbox.lag` are on the Actuator metrics endpoint. Pending is the number of rows still waiting. Lag is the age, in seconds, of the oldest of those rows, or zero when the outbox is empty.

## Idempotency and brute-force protection

A guard's terminal retries a check-in when the network blinks. Without a key, the second call is a second gate decision: the person is already inside, so the API stores `DENIED` / `ALREADY_ON_SITE`. With an `Idempotency-Key` header, the first request claims the key in Redis with `SET NX` and stores the response for 24 hours. The retry returns that stored response and does not write another `gate_event` or another outbox row. The same key with a different body returns HTTP 422 `IDEMPOTENCY_KEY_REUSED`. Omitting the header leaves the original behaviour, and that path does not call Redis. `CheckInStatementCountTest` still passes, so an admitted check-in without the header is still 9 prepared statements.

Check-in and check-out each have their own key space (`idempo:v1:check-in:` and `idempo:v1:check-out:`). A 401, 403, or 5xx releases the claim so the client can try again. Two concurrent calls with the same key and the same body: one claim wins and runs the gate; the other waits for the stored response.

```mermaid
sequenceDiagram
  participant Guard
  participant API
  participant Redis
  participant DB as PostgreSQL
  Guard->>API: POST check-in with Idempotency-Key
  API->>Redis: SET key NX with the request hash, TTL 24h
  alt This caller claimed the key
    API->>DB: One gate_event and one outbox row
    API->>Redis: Store the hash and the response
    API-->>Guard: 200 CHECKED_IN
  else Same key and same body
    API->>Redis: Read the stored response
    API-->>Guard: Replay, no second write
  else Same key and a different body
    API-->>Guard: 422 IDEMPOTENCY_KEY_REUSED
  else Redis is down
    API->>DB: Run the gate anyway
    Note over API: Log a warning and increment redis.fallbacks
    API-->>Guard: The normal gate response
  end
```

`mvn verify` ran `GateIdempotencyTest` with 8 identical check-ins at once. All 8 returned HTTP 200 and the same event id. The database had 1 `CHECK_IN`, 0 `DENIED`, and 1 `gate.entry` outbox row. The `idempotency.replays` counter increased by 7.

Login uses two Redis sliding windows that do not share a threshold. The username window locks that account after 5 failures in 15 minutes (`app.login-protection.max-failures`, `LOGIN_MAX_FAILURES`). The client-IP window locks the address after 20 failures in the same 15 minutes (`app.login-protection.max-ip-failures`, `LOGIN_MAX_IP_FAILURES`). The window length is `app.login-protection.window` (`LOGIN_WINDOW`).

Guard tablets at a site often sit behind one NAT address. If the IP limit were also 5, one guard mistyping a password would lock every other guard on that address. The higher IP limit keeps a single bad username from taking the booth offline, and still stops a sustained burst of failures from that address. Failures against a username that is already locked keep counting toward the IP window until the address itself locks. A window that is already at its limit does not gain another entry, so retries do not push the lock forward. A correct password for a locked username is still HTTP 429 and does not clear that username. A successful login deletes that username's window and the client IP window. Reaching either limit returns HTTP 429 with `Retry-After` and writes an audit row `LOGIN_LOCKED`.

`mvn verify` on 2026-12-17 ran 59 tests, 0 failures, 0 errors, 0 skipped. `LoginProtectionTest` printed `userFailures=5 ipFailures=20 otherUserAfterUserLimit=200 otherUserAfterIpLimit=429 retryAfter=900`. In that same run the lockout case returned `Retry-After: 900` with 2 `LOGIN_LOCKED` audit rows, and `auth.login.lockouts` increased by 2.0. Four failures then a successful login left the next failure at HTTP 401.

### Fail-open when Redis is down

The gate has to keep admitting and releasing people when the cache is unavailable. If a Redis command fails, check-in and check-out proceed, a warning is logged, and `redis.fallbacks` increments. The same is true for login: a cache outage must not lock the booth out of the API, so the limiter is skipped and the fallback counter increments. While Redis is down, duplicate check-ins are not collapsed and failed passwords are not counted. That is the trade-off. Refusing the gate because the cache is down would stop entry and exit for a component that does not decide whether the permit is valid.

`/actuator/health` does not include Redis. A cache outage must not fail the health check and pull the API out of service. The outage shows up in the log and in `redis.fallbacks`.

`RedisDownFailOpenTest` pointed the API at `127.0.0.1:1`. The first check-in that carried an `Idempotency-Key` returned `CHECKED_IN`. The second identical call returned `DENIED` with `ALREADY_ON_SITE`: it ran for real, because nothing had been stored. That was 1 `CHECK_IN`, 1 `DENIED`, and the check-in fallback counter increased by 2.

### Curl demo

These calls were made against a local process with `SPRING_PROFILES_ACTIVE=demo`, PostgreSQL 16, and Redis 7 on localhost. This repository has not been deployed. The permit `PRM-2026-10004` is the fictional campus seed.

```bash
TOKEN=$(curl -sS -X POST http://localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"guard","password":"Demo#Access1"}' | jq -r .accessToken)

curl -sS -X POST http://localhost:8080/api/v1/gates/check-in \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-check-in-lina-1' \
  -d '{"permitReference":"PRM-2026-10004","gateName":"Gate A","zoneId":2}'
```

HTTP 200:

```json
{
  "outcome": "CHECKED_IN",
  "reasonCode": null,
  "message": "Entry allowed",
  "warnings": [],
  "event": {
    "id": 5,
    "siteId": 1,
    "personId": 7,
    "personName": "Lina Farouk",
    "permitId": 4,
    "permitReference": "PRM-2026-10004",
    "zoneId": 2,
    "zoneCode": "PRODUCTION",
    "eventType": "CHECK_IN",
    "gateName": "Gate A",
    "occurredAt": "2026-12-16T07:34:53.272159654Z",
    "denialReason": null,
    "note": null
  }
}
```

The same request again returned the same bytes, including `"id": 5`. `TTL idempo:v1:check-in:demo-check-in-lina-1` was `86400` seconds. Sending the same key with `"gateName":"Gate B"` returned HTTP 422:

```json
{
  "type": "about:blank",
  "title": "Business rule violation",
  "status": 422,
  "detail": "IDEMPOTENCY_KEY_REUSED: This Idempotency-Key was already used with a different request body",
  "path": "/api/v1/gates/check-in",
  "blockers": [
    {
      "message": "This Idempotency-Key was already used with a different request body",
      "code": "IDEMPOTENCY_KEY_REUSED"
    }
  ]
}
```

Five logins as `no-such-user` with a wrong password, all from this process's client IP: the first four were HTTP 401, and the fifth was HTTP 429 with `Retry-After: 900` and this body:

```json
{
  "type": "about:blank",
  "title": "Too many requests",
  "status": 429,
  "detail": "Login is temporarily locked",
  "instance": "/api/v1/auth/login",
  "path": "/api/v1/auth/login",
  "code": "LOGIN_LOCKED"
}
```

That fifth failure locks the username. It does not lock the address. The next call, `manager` with the correct demo password from the same IP, returned HTTP 200 (`tokenType` `Bearer`, `expiresInSeconds` 7200, `username` `manager`, `role` `SECURITY_MANAGER`). A successful login clears the IP window, and `no-such-user` stays locked. Twenty further failures as `no-such-user` from that same IP were each HTTP 429 with `Retry-After: 900`. Those attempts still count toward the IP limit. After those 20, `host` with the correct demo password from the same IP was HTTP 429 with `Retry-After: 900` and `code` `LOGIN_LOCKED`. After that sequence the counters were:

- `idempotency.replays` COUNT `1.0` (tag `operation=check-in`)
- `auth.login.lockouts` COUNT `22.0` (tag `scope=username` was `20.0`, `scope=username+ip` was `1.0`, `scope=ip` was `1.0`)
- `GET /actuator/metrics/redis.fallbacks` returned HTTP 404 with an empty body, because Redis was up and the counter had not been incremented

## Tamper-evident audit trail

Every `audit_log` row stores `seq`, `prev_hash`, and `entry_hash`. `entry_hash` is SHA-256 of a canonical JSON document (seq, UTC timestamp, actor id, action, entity type and id, detail, previous hash). The first row's previous hash is 64 zeros. PostgreSQL triggers reject `UPDATE`, `DELETE`, and `TRUNCATE` on `audit_log` and on `audit_checkpoint`. A scheduled job signs the chain head with HMAC-SHA256. The key is `AUDIT_HMAC_KEY`. The value in `application.yml`, `demo-only-audit-hmac-key-not-a-secret`, is a demo fixture, not a secret. The `prod` profile has no default and refuses that demo string.

`GET /api/v1/audit/verify` (also `GET /api/audit/verify`) is `ADMIN` only. It returns `status` `ok` or `broken`, `entriesChecked`, `firstBrokenSeq`, and `reason` (`hash mismatch`, `gap/deletion`, or `checkpoint mismatch`). The gauge `audit.verification.result` is 1, 0, or -1 (never run).

Appends take `pg_advisory_xact_lock(481001, 1)` on the request's database connection and hold it until the business transaction ends, so two check-ins cannot both read the same head. The lock and the head read are raw JDBC, so `CheckInStatementCountTest` still counts 9 Hibernate statements. The design, the threat model, and the measured tamper, deletion, forged-checkpoint, and 50-thread results are in [docs/audit-integrity.md](docs/audit-integrity.md). The check-in latency of this chain, measured on the morning-rush k6 run, is in [docs/performance.md](docs/performance.md).

## Domain

```mermaid
erDiagram
  SITE ||--o{ ZONE : contains
  SITE ||--o{ PERMIT : covers
  PERSON ||--o{ SAFETY_TRAINING : holds
  PERSON ||--o| APP_USER : signs_in_as
  PERSON ||--o{ PERMIT : is_subject
  PERSON ||--o{ PERMIT : hosts
  APP_USER ||--o{ PERMIT : requests
  PERMIT ||--o{ PERMIT_ZONE : authorizes
  ZONE ||--o{ PERMIT_ZONE : included_in
  PERMIT ||--o{ GATE_EVENT : presented_at
  PERSON ||--o{ GATE_EVENT : moves
  PERSON ||--o{ WATCHLIST_ENTRY : flagged_on
  APP_USER ||--o{ AUDIT_LOG : performs
  SITE ||--o{ AUDIT_LOG : scoped_to
```

A person is on site when their latest `CHECK_IN` or `CHECK_OUT` at that site is a check-in. `DENIED` does not change presence. Revoking a permit does not invent a checkout: the person is still inside until the gate records them leaving, and the roster shows the permit as `REVOKED` so the guard can escort them out.

## Roles

| Role | What they can do |
| --- | --- |
| `ADMIN` | Sites, zones, accounts, and everything below |
| `SECURITY_MANAGER` | Approve, reject, and revoke permits. Training records, watchlist, audit, reports |
| `GUARD` | Look up a permit, check in, check out, see who is on site, read the daily report and the expiring queue |
| `HOST_EMPLOYEE` | Register a visitor or contractor and request a permit they host. They only see their own permits |

Hosts cannot write training records. A host who could attach their own certificate could approve their own contractor. Guards cannot approve, and they cannot browse the audit log or the full watchlist. The denial reason is enough at the gate.

## Rules that block an approval

- The subject is a visitor or contractor, active, and not the host.
- The window ends in the future, is at most 14 days, and does not start more than 12 hours ago.
- `SITE_INDUCTION` is valid through the permit's end date, in the site timezone. A certificate that expires on the last day of the visit is still valid that day.
- If any zone is `RESTRICTED` or `CRITICAL`, `RESTRICTED_AREA` training must cover that same date.
- An active `DENY` entry whose window overlaps the visit blocks approval. A `WATCH` entry is returned as an advisory.

A request can be filed before the training exists. The manager cannot approve it until the file is complete. A failed approval leaves the permit in `REQUESTED`.

At the gate the same training and deny checks run again, because a certificate can lapse after approval. Checking into a restricted zone without restricted-area training is refused. Passing the perimeter gate is not: the lobby does not require that certificate, the clean room does.

## Stack

Java 21, Spring Boot 3.5, Spring Security (JWT, stateless), Spring Data JPA, Spring Data Redis, Bean Validation, Flyway, PostgreSQL 16, Redis 7, spring-kafka, Kafka 3.9 in KRaft mode, springdoc OpenAPI, Micrometer, JUnit 5, Testcontainers, Docker, GitHub Actions, Terraform (ECS Fargate and RDS).

## Run the demo

Docker is the shortest path. It starts PostgreSQL, Redis 7, and a single-node Kafka broker in KRaft mode (no ZooKeeper), applies the schema, and loads the Helios campus. The app container sets `APP_KAFKA_ENABLED=true`, points the relay at `kafka:19092`, and points Redis at `redis:6379` on the compose network.

```bash
docker compose up --build
```

- API: <http://localhost:8080>
- Swagger UI: <http://localhost:8080/swagger-ui.html>
- Health: <http://localhost:8080/actuator/health>
- Outbox depth: <http://localhost:8080/actuator/metrics/outbox.pending> and <http://localhost:8080/actuator/metrics/outbox.lag>
- Kafka from the host: `localhost:9092`
- Kafka UI: <http://localhost:8085>

Topics `site.gate-events`, `site.permit-events`, and `site.muster-events` appear when the relay publishes the first row. The UI is [kafbat/kafka-ui](https://github.com/kafbat/kafka-ui), bound to port 8085 so it does not collide with the API.

The process does not need a broker. Outside compose the flag defaults to false, which is how the tests and `mvn spring-boot:run` behave. To start only PostgreSQL and the API from compose, with publishing left off:

```bash
APP_KAFKA_ENABLED=false docker compose up --build postgres redis app
```

Rows still land in `outbox_event`. A later start with the flag on drains them. `docker compose down -v` drops the database so the next start loads a fresh campus. Kafka's log directory is not a named volume, so it is empty on the next start as well.

Every demo account uses the password `Demo#Access1`.

| Username | Role | Person |
| --- | --- | --- |
| `admin` | `ADMIN` | — |
| `manager` | `SECURITY_MANAGER` | Noa Bar |
| `guard` | `GUARD` | Yossi Azulai |
| `host` | `HOST_EMPLOYEE` | Dana Levi |

### Without Docker

Use JDK 21, Maven, a local PostgreSQL database named `siteaccess`, and Redis 7 on `localhost:6379`. If Redis is not running, check-in, check-out, and login still answer; idempotency and the login limiter fail open. See [Fail-open when Redis is down](#fail-open-when-redis-is-down).

```bash
export SPRING_PROFILES_ACTIVE=demo
export SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/siteaccess
export SPRING_DATASOURCE_USERNAME=siteaccess
export SPRING_DATASOURCE_PASSWORD=siteaccess
mvn spring-boot:run
```

Set `JWT_SECRET` to a value of at least 32 characters outside this demo. The `prod` profile has no default secret and no default database, and it turns Swagger off.

## API tour

Log in and call the roster. Omar Haddad is already checked into the clean room (`currentZoneCode` is `CLEANROOM`), and he is on the watch list (`watchSeverity` is `WATCH`). `zoneCodes` is the set of zones his permit allows, which is not the same as where he is standing.

```bash
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"manager","password":"Demo#Access1"}' | jq -r .accessToken)

curl -s http://localhost:8080/api/v1/sites/1/on-site \
  -H "Authorization: Bearer $TOKEN" | jq
```

```bash
curl -s 'http://localhost:8080/api/v1/permits/expiring?siteId=1&withinHours=48' \
  -H "Authorization: Bearer $TOKEN" | jq '.[].reference'

curl -s http://localhost:8080/api/v1/sites/1/gate-activity \
  -H "Authorization: Bearer $TOKEN" | jq
```

Jonas Berg's permit `PRM-2026-10003` cannot be approved. He is on the deny list:

```bash
curl -s -X POST http://localhost:8080/api/v1/permits/3/approve \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"note":"certificates are in date"}' | jq
```

The response is HTTP 422. The permit stays `REQUESTED`, and the audit log gains an `APPROVAL_BLOCKED` row.

A guard admits Lina Farouk on her approved production permit, then records the exit. Check-out does not require the permit to still be active.

```bash
GUARD=$(curl -s -X POST http://localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"guard","password":"Demo#Access1"}' | jq -r .accessToken)

curl -s -X POST http://localhost:8080/api/v1/gates/check-in \
  -H "Authorization: Bearer $GUARD" \
  -H 'Content-Type: application/json' \
  -d '{"permitReference":"PRM-2026-10004","gateName":"Gate A","zoneId":2}' | jq

curl -s -X POST http://localhost:8080/api/v1/gates/check-out \
  -H "Authorization: Bearer $GUARD" \
  -H 'Content-Type: application/json' \
  -d '{"personId":7,"siteId":1,"gateName":"Gate A"}' | jq
```

A refused check-in returns HTTP 200 with `"outcome": "DENIED"` and a stable `reasonCode` (`PERMIT_NOT_ACTIVE`, `OUTSIDE_WINDOW`, `TRAINING_INVALID`, `WATCHLIST_DENY`, `ALREADY_ON_SITE`, `ZONE_NOT_AUTHORIZED`). The event is already stored.

| Method | Path | Who |
| --- | --- | --- |
| POST | `/api/v1/auth/login` | public |
| GET | `/api/v1/me` | any signed-in user |
| GET/POST | `/api/v1/sites`, `/api/v1/sites/{id}/zones` | read: any role, write: admin |
| GET/POST | `/api/v1/people`, `/api/v1/people/{id}/trainings` | create person: admin, manager, host; training write: admin, manager |
| POST/GET | `/api/v1/users` | admin |
| POST/GET | `/api/v1/permits` | host, manager, admin create; hosts only see their own |
| GET | `/api/v1/permits/expiring?siteId=&withinHours=48` | manager, guard, admin |
| POST | `/api/v1/permits/{id}/approve`, `/reject`, `/revoke` | manager, admin |
| POST | `/api/v1/gates/check-in`, `/api/v1/gates/check-out` | guard, manager, admin |
| GET | `/api/v1/sites/{id}/on-site`, `/api/v1/sites/{id}/gate-activity` | guard, manager, admin |
| POST | `/api/v1/sites/{id}/musters` | manager, admin |
| GET | `/api/v1/sites/{id}/musters/{musterId}` | guard, manager, admin |
| POST | `/api/v1/sites/{id}/musters/{musterId}/check-off` | guard, manager, admin |
| POST | `/api/v1/sites/{id}/musters/{musterId}/close` | manager, admin |
| GET | `/api/v1/sites/{id}/musters/{musterId}/stream` | guard, manager, admin |
| GET/POST | `/api/v1/watchlist` | manager, admin |
| GET | `/api/v1/audit` | manager, admin |
| GET | `/api/v1/audit/verify`, `/api/audit/verify` | admin |

Send times as ISO-8601 instants (`2026-12-07T08:00:00Z`). Errors use `application/problem+json`. Validation errors include `fieldErrors`. Rule failures include `blockers` with a stable `code`.

## Tests

```bash
mvn verify
```

Docker must be running. Integration tests start PostgreSQL 16 and Redis 7 with Testcontainers and share those containers. `RedisDownFailOpenTest` uses the same PostgreSQL container and points Redis at a closed port.

- `AccessPolicyTest` covers training dates in the site timezone, restricted zones, deny versus watch, and the gate refusals.
- `PermitLifecycleTest` files a clean-room visit, blocks approval until both certificates exist, records the blocked attempt, and checks host scope.
- `GateOperationsTest` checks in, shows the escort warning, keeps a revoked visitor on the roster, allows the exit, and checks the daily report, the expiring queue, and the expiry job.
- `WatchlistFlowTest` blocks approval and a later check-in on `DENY`, and shows `WATCH` on the live roster.
- `SecurityAccessTest` covers a missing token, a bad password, validation, and the role boundaries.
- `DemoPasswordHashTest` locks the bcrypt hash in the demo migration to `Demo#Access1`.
- `OutboxRelayIntegrationTest` starts Kafka with Testcontainers. A committed check-in arrives on `site.gate-events` with the same `eventId` in the body and the header. A check-in whose transaction is rolled back leaves no gate row and nothing on the topic. A publish that throws is retried, and the original row is the one that lands on the topic. Two concurrent drains published each pending row once (`sent=3 publishes=3`).
- `OutboxSkipLockedTest` holds `FOR UPDATE` on a pending outbox row from another connection. `lockById` returned empty in 7 ms.
- `ConcurrentPermitExpiryTest` expires 8 due permits from 4 threads. After the `SKIP LOCKED` claim, replica counts were `[0, 0, 0, 8]`, with 8 `PERMIT_EXPIRED` audit rows and 8 outbox rows.
- `FlywayConcurrentStartupTest` runs two Flyway migrators against an empty database. One applied 6 migrations, the other applied 0, and `flyway_schema_history` held 6 versions.
- `HealthProbeTest` checks `/actuator/health/liveness`, `/readiness`, and `/startup`.
- `KafkaDisabledTest` checks that the default test profile starts with no Kafka client and that a permit request still writes a pending outbox row.
- `ConcurrentPermitApprovalTest` approves one requested permit from two threads. One call returns 200, the other returns 409, the permit is `APPROVED`, and there is one `permit.approved` outbox row.
- `GateIdempotencyTest` sends the same check-in from 8 threads with one `Idempotency-Key`. In `mvn verify` that was 8 HTTP 200 responses, 1 `CHECK_IN`, 1 `gate.entry` outbox row, and 7 replays. It also covers a reused key with a different body, a missing key, and one idempotent check-out.
- `LoginProtectionTest` locks a username after 5 failures, checks `Retry-After`, writes `LOGIN_LOCKED`, and checks that a successful login clears the window. Five failures on one username from an IP do not block a correct login for a different user on that IP. Twenty failures from that IP do.
- `RedisDownFailOpenTest` admits a visitor while Redis is unreachable and shows that the duplicate is executed rather than replayed.
- `AuditIntegrityTest` tampers a row, deletes a row, forges a checkpoint, and runs 50 concurrent check-ins and approvals. `AuditCanonicalSerializerTest` locks the canonical bytes, including object-key order. `AuditChainBackfillTest` backfills two rows through Flyway V5. The numbers from those runs are in [docs/audit-integrity.md](docs/audit-integrity.md).
- `MusterLifecycleTest` snapshots only people whose latest movement is a check-in, rejects a second active muster, checks off idempotently, accepts a late discovery, closes with a compliance summary, verifies the audit chain, and checks the outbox. `MusterConcurrencyTest` fires concurrent triggers and concurrent guard check-offs. `MusterSseTest` reads the snapshot, a live roll update, and the closure event. `MusterSnapshotTimingTest` times a trigger against a synthetic headcount.

## Continuous integration

`.github/workflows/ci.yml` runs `mvn verify` and a short morning-rush k6 smoke (`perf-smoke`) on every push and pull request. The smoke job starts PostgreSQL 16 and Redis 7. `docker build` runs after the tests pass. The image is built and not pushed. There is no registry credential in this repository.

`.github/workflows/kind.yml` lints the Helm chart, starts a kind cluster, installs two API replicas, runs the smoke flow in `scripts/kind-smoke.sh`, and measures readiness traffic during `kubectl rollout restart`.

## Running on Kubernetes

The Helm chart in `charts/site-access-manager` runs two API replicas behind a ClusterIP Service. A rolling update keeps `maxUnavailable: 0`. Each pod has a `preStop` sleep so kube-proxy can drop the endpoint before SIGTERM. The process then shuts down gracefully (`server.shutdown=graceful`, 30s phase timeout). Startup, liveness, and readiness probes call the Actuator groups.

```mermaid
flowchart TB
  clients[Guards and managers]
  svc[ClusterIP Service]
  api1[API replica]
  api2[API replica]
  pg[(PostgreSQL)]
  redis[(Redis)]
  kafka[Kafka or Redpanda]
  sse[In-process muster SSE]

  clients --> svc
  svc --> api1
  svc --> api2
  api1 --> pg
  api2 --> pg
  api1 --> redis
  api2 --> redis
  api1 --> kafka
  api2 --> kafka
  api1 --> sse
  api2 --> sse
```

Outside demo mode the chart refuses to render unless `secrets.jwtSecret` and `secrets.auditHmacKey` are set, or `secrets.existingSecret` names a Secret that already holds `JWT_SECRET`, `AUDIT_HMAC_KEY`, and the datasource keys. Demo values live in `values-kind-demo.yaml` and start PostgreSQL, Redis, and Redpanda beside the API. Those demo passwords and HMAC strings are fixtures.

```bash
docker build --platform linux/amd64 -t site-access-manager:kind .
kind create cluster --name site-access --config scripts/kind-config.yaml
docker save --platform linux/amd64 site-access-manager:kind -o /tmp/site-access-manager-kind.tar
kind load image-archive /tmp/site-access-manager-kind.tar --name site-access
helm upgrade --install site-access charts/site-access-manager \
  --namespace site-access --create-namespace \
  --values charts/site-access-manager/values-kind-demo.yaml
```

A production install points at an external database and supplies secrets:

```bash
helm upgrade --install site-access charts/site-access-manager \
  --namespace site-access --create-namespace \
  --set image.repository=registry.example/site-access-manager \
  --set image.tag=1.0.0 \
  --set secrets.existingSecret=site-access-prod \
  --set redis.host=redis.internal \
  --set kafka.bootstrapServers=kafka.internal:9092 \
  --set kafkaEnabled=true
```

`scripts/kind-smoke.sh` is the local equivalent of the kind CI job.

### Multi-replica safety

- **Outbox relay.** `lockById` takes `FOR UPDATE SKIP LOCKED`. A replica that loses the race skips the row. Publishing stays at least once if a process dies after the broker accepts the record and before the row is marked sent.
- **Permit expiry.** Due permits are claimed with `FOR UPDATE SKIP LOCKED` in the sweep transaction. Concurrent jobs no longer collide on `permit.version`.
- **Flyway.** PostgreSQL Flyway locks schema history. Two startups apply each version once.
- **Audit hash chain.** Appends and checkpoints take `pg_advisory_xact_lock(481001, 1)` until the business transaction ends.
- **Muster SSE.** Subscribers are local to one JVM. A check-off handled by replica B is not pushed to a browser connected to replica A. `GET` of the roll still reads PostgreSQL on any replica. Cross-pod fan-out needs Redis pub/sub or sticky sessions. Neither is in this chart.
- **Login lockout and idempotency** stay in Redis, so they are shared across replicas. Redis health is not part of readiness: a cache outage still fail-opens.

`mvn -B verify` on this branch ran 72 tests, 0 failures, 0 errors, 0 skipped. Before the expiry claim, the same 4-thread sweep printed `replicaCounts=[8] failures=3` and `ObjectOptimisticLockingFailureException` on permit 1. After the claim it printed `EXPIRY_RESULT replicaCounts=[0, 0, 0, 8] claimed=8 auditRows=8 outboxRows=8`.

`helm lint` of the default chart and of `values-kind-demo.yaml` each reported `1 chart(s) linted, 0 chart(s) failed`. `helm template` with default values exited 1 with `secrets.jwtSecret is required outside demo mode`. Demo values and a default render with secrets set both exited 0.

On this VM, `KEEP_CLUSTER=1 bash scripts/kind-smoke.sh` installed 2 ready API pods, created synthetic permit `PRM-2026-11003`, and checked the visitor in (`CHECKED_IN`). The rolling restart printed `total_requests=388`, `failed_requests=0`, and `rollout_duration_seconds=42`. Those figures are from this kind cluster, not a production deployment. The smoke script pulls and saves `linux/amd64` archives before `kind load image-archive`, so a multi-arch tag is not imported with missing platform digests.

## Deploying to AWS

This stack has not been deployed. There are no cloud credentials in the repo, and nothing here is live. The ECS task does not set `APP_KAFKA_ENABLED`, and the Terraform sketch does not include a Kafka cluster or Redis. With the Kafka flag off, the API still commits gate and permit changes and leaves them in `outbox_event`. With Redis unset, check-in, check-out, and login still answer; idempotency and the login limiter fail open. `/actuator/health` does not depend on Redis, which is the path the load balancer in the sketch already uses.

`infra/terraform` is a starting point for a real account:

- VPC with two public and two private subnets
- Application Load Balancer in front of ECS Fargate
- RDS PostgreSQL 16 in the private subnets, encrypted, not public
- Secrets Manager for the database password and the JWT secret
- ECR for the image, CloudWatch logs, and a circuit breaker on the service

Fargate tasks are placed in the public subnets with a public IP so they can pull the image without a NAT gateway. The database stays private. A production network would move the tasks private and add VPC endpoints. The load balancer listens on HTTP. Terminate TLS with an ACM certificate before exposing it.

The task runs with `SPRING_PROFILES_ACTIVE=prod`. Flyway migrates on startup. Swagger is disabled in that profile.

```bash
aws ecr get-login-password --region eu-west-1 \
  | docker login --username AWS --password-stdin "$ACCOUNT.dkr.ecr.eu-west-1.amazonaws.com"
docker build -t site-access-manager:1.0.0 .
docker tag site-access-manager:1.0.0 "$ACCOUNT.dkr.ecr.eu-west-1.amazonaws.com/site-access:1.0.0"
docker push "$ACCOUNT.dkr.ecr.eu-west-1.amazonaws.com/site-access:1.0.0"

cd infra/terraform
cp terraform.tfvars.example terraform.tfvars   # then edit image, db_password, jwt_secret
terraform init
terraform plan
terraform apply
```

Create the ECR repository first (`terraform apply -target=aws_ecr_repository.app`), push the image, then apply the rest. `terraform output alb_dns_name` is the public endpoint. Do not commit `terraform.tfvars`.

## Concurrency

Two managers can open the same requested permit and approve it together. `permit.version` is incremented on every update. The approval update matches the version that was read, so the second commit changes no row. Spring raises `OptimisticLockingFailureException`, and the API returns HTTP 409. That transaction rolls back, including the outbox insert, so only the approval that committed is published.

A later approval, after the first has committed, is still rejected by the status check in `PermitTransitions.require`. The version check covers the overlap that check cannot see.

## Emergency muster

A security manager or admin triggers a muster for one site. The service writes an `ACTIVE` `muster_event` and a `MISSING` roll entry for every person whose latest `CHECK_IN` or `CHECK_OUT` at that site is a check-in. `DENIED` does not put anyone on the roll. A partial unique index allows at most one `ACTIVE` muster per site. A second trigger returns HTTP 409.

Guards, managers, and admins read the roll, optionally filtered by `status` and `zone`. Check-off marks a person `ACCOUNTED_FOR` or `ASSISTANCE_NEEDED` at a muster point. The same person, status, muster point, and notes is a replay and does not write a second audit or outbox row. `ASSISTANCE_NEEDED` can move to `ACCOUNTED_FOR`. A person who was not in the snapshot is added as a late discovery and the headcount grows by one. Check-off on a closed muster returns HTTP 409. Close is manager or admin only and returns duration, headcount, accounted count, unaccounted people, and assistance events.

`GET .../stream` is `text/event-stream`. The server registers the `SseEmitter` first, then sends a `snapshot` event, so a check-off that commits during connect is either in that snapshot or arrives as a later `roll-update`. `roll-update` and `muster-closed` are published only after the database transaction commits. A heartbeat comment is sent every 15 seconds. Timeout, completion, and error remove the emitter. Hosts cannot trigger, view, check off, close, or stream.

### Snapshot consistency

The trigger transaction runs at `REPEATABLE READ`. PostgreSQL freezes that snapshot at the first statement. The roster query then sees one committed gate log: a check-in that commits afterwards is not on the roll, and a check-out that commits afterwards does not remove someone who was on site when the alarm started. `READ COMMITTED` would re-read between statements and could mix two moments of the gate log. The gate path is left unlocked so check-in and check-out stay available during the snapshot. Concurrent triggers for the same site take `pg_advisory_xact_lock(481002, siteId)`. Under `REPEATABLE READ` a waiter may not see the winner's `ACTIVE` row. PostgreSQL then raises a serialization failure, or the insert hits the partial unique index. The trigger retries once in a new transaction; that attempt sees the ACTIVE row and returns 409.

### Concurrent check-off

Each check-off locks the muster row `FOR UPDATE`, then the roll entry. Two guards checking off different people serialize on the muster row, so the headcount and the summary cannot lose an update. The same person checked off twice with the same status and muster point returns the stored row. Close takes the same muster lock, so a check-off cannot land after the muster is closed.

### SSE delivery

The emitter is added to the in-process hub before the snapshot is read. Live events are registered with `TransactionSynchronization.afterCommit`, so a rolled-back check-off is not streamed. This hub is per JVM. A second API process would not see another process's emitters. Nothing in this repository is deployed.

`mvn -B verify` on this branch ran 67 tests, 0 failures. `MusterConcurrencyTest` started 8 trigger threads together: 1 created the muster, 7 returned 409, and the site had 1 ACTIVE row. The same class checked off 64 people from 16 threads, 1,024 requests, in 2,885 ms. The final roll was 64 `ACCOUNTED_FOR` and 0 `MISSING`. `MusterSnapshotTimingTest` triggered a muster for 800 synthetic checked-in people; trigger to snapshot response was 113 ms, and the roll headcount was 800. Those timings are from this Testcontainers run on the development VM, not a production deployment.

## Distributed tracing

A gate check-in can be followed as one trace: the HTTP request, the outbox row, the Kafka publish on `site.gate-events`, and the detector consumer. Tracing stays off unless `MANAGEMENT_TRACING_ENABLED=true` and `OTEL_TRACES_EXPORT_ENABLED=true`. Tests keep both flags false.

```mermaid
sequenceDiagram
  participant Guard
  participant SAM as site-access-manager
  participant Outbox as outbox_event
  participant Kafka as site.gate-events
  participant Detector as security-log-anomaly-detector
  Guard->>SAM: POST /api/v1/gates/check-in
  SAM->>Outbox: store event and W3C traceparent
  SAM->>Kafka: publish with traceparent header
  Kafka->>Detector: consume, score, alert, webhook
```

The local end-to-end stack lives in the detector repository. With tracing enabled, Jaeger is at <http://localhost:16686>. Search service `site-access-manager`.

The check-in run on this tree printed:

```
SAM CHECKED_IN permit PRM-2026-10001 gate=Gate A zone=CLEANROOM person=4
trace_id: cfeb57456f0355d3118b2f0f0e52157c
site-access-manager: http post /api/v1/gates/check-in, trace.continue
security-log-anomaly-detector-consumer: kafka.consume, model.score
security-log-anomaly-detector-webhook: webhook.deliver, POST
```

### Limitations

- Export is off by default and in tests. A process with tracing enabled and no collector will retry OTLP export and log the failure.
- The outbox relay restores context stored on the row. A row written while tracing was off has no `traceparent`, so the publish starts without an upstream parent.
- Scheduled jobs such as the outbox poll create their own traces when tracing is on.
- Flyway `V7` adds nullable `traceparent` and `tracestate` columns. Open pull requests #18 and #19 do not add a migration. If another change later claims `V7`, this version has to move.
- Nothing in this repository is deployed.

## Design choices

- **Request and approval are separate.** A host can book the visit before the contractor has finished induction. The manager is the person who is allowed to say the file is complete.
- **Refusals are data.** A deny at the gate is a `DENIED` row with a reason code, and it shows up on the daily report. Returning only an error status would hide the attempt.
- **People can always leave.** Check-out works after expiry or revocation. The roster stays truthful until the exit is recorded.
- **Watch and deny are different tools.** Deny stops approval and entry. Watch is extra scrutiny, visible on the permit and on the live roster, including when the flag is added after the person is already inside.
- **Stateless JWT, no session cookie, CSRF disabled.** The token carries the role. Passwords are bcrypt hashes and are never returned. Sort fields are chosen by the server so a client cannot request an arbitrary column.
- **One clock.** Expiry and "is this permit valid now" use an injected `Clock`. The expiry job marks due permits; check-in also expires the permit it is holding so a guard is not admitted on a visit that ended a minute ago.
- **One person, one entry.** Check-in and check-out lock the person row. Two guards cannot both record an entry.
- **Publish after commit.** Gate and permit facts are written to `outbox_event` in the same transaction as the domain change. The relay is the only thing that talks to Kafka, and it can be left off. See [Why outbox?](#why-outbox).
- **Idempotency is optional and fail-open.** An `Idempotency-Key` collapses a retry into the stored gate response. A missing key behaves as before. If Redis is down, the gate still decides. See [Idempotency and brute-force protection](#idempotency-and-brute-force-protection).
- **Login failures are counted per username and, separately, per IP.** Five failures in 15 minutes lock that username. Twenty failures in 15 minutes lock the client IP. Guard tablets often share one NAT address, so one mistyped username must not lock every guard behind it. A successful login before either lock clears that username and the IP window. If Redis is down, login still works and the limiter is skipped.
- **The audit log is append-only and hash-chained.** Each row's SHA-256 covers the previous hash. Checkpoints are HMAC-SHA256 of the head, with the key outside the database. See [Tamper-evident audit trail](#tamper-evident-audit-trail).
- **A muster freezes one roster.** Trigger snapshots the live presence rule at `REPEATABLE READ`, check-off is serialized on the muster row, and SSE is published after commit. See [Emergency muster](#emergency-muster).
- **Document ids are operational PII.** Guards need them to match a passport or company badge. They are not encrypted here. A production deployment should encrypt that column, limit who can read it, and set a retention period. That work is not done in this repo.

## Layout

```
src/main/java/dev/fridman/siteaccess
  domain/          entities, status machine, AccessPolicy
  repository/      Spring Data
  outbox/          transactional outbox, relay, event contract
  service/         permit, gate, watchlist, muster, audit
  security/        JWT issue and the filter chain
  web/             controllers, DTOs, problem responses
  job/             permit expiry sweep, audit checkpoints, outbox relay
  tracing/         W3C capture, restore, and Kafka header inject
  audit/           hash chain, canonical bytes, verify
docs/audit-integrity.md           hash chain, checkpoints, what verify detects
src/main/resources/db/migration   schema
src/main/resources/db/demo        Helios campus, demo profile only
perf/                             k6 morning-rush scenario
docs/performance.md               measured morning-rush before and after, including the hash-chain run
docs/events.md                    event contract and the detector field mapping
infra/terraform                   ECS Fargate + RDS, not applied
charts/site-access-manager        Helm chart, two replicas by default
scripts/kind-smoke.sh             kind smoke flow and rolling-restart measurement
```

## License

MIT. See [LICENSE](LICENSE).
