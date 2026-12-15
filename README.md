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
- JWT authentication and four roles. Every decision is appended to an audit log.

## Architecture

```mermaid
flowchart TB
  callers[Host, security manager, guard]
  api[Spring Boot API]
  security[Spring Security JWT and roles]
  services[Permit, gate, and watchlist services]
  policy[AccessPolicy]
  audit[Audit log]
  outbox[(outbox_event)]
  db[(PostgreSQL)]
  relay[Outbox relay]
  kafka[Kafka KRaft]
  topics[site.gate-events and site.permit-events]

  callers --> security --> api --> services
  services --> policy
  services --> audit
  services --> db
  services --> outbox
  audit --> db
  outbox --> db
  relay --> outbox
  relay --> kafka --> topics
```

Flyway owns the schema. Hibernate validates it and does not generate tables. The approval and gate rules live in `AccessPolicy`, which has no database and no Spring types, so the rules can be unit-tested on their own. Services apply those rules inside a transaction and write the audit row in the same transaction. That same transaction also writes an outbox row for every gate event and every permit status change. A blocked approval is the exception: that attempt is committed on its own, because the permit change is rolled back and the attempt still has to be on the record. The outbox row is not written in that case, because the permit status did not change.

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

The roster N+1 of 1,603 statements and the expiring-permit read of 881 statements were starving the Hikari pool. Set-based reads, the indexes in `V4__read_path_indexes.sql`, and a Hikari pool of 20 fixed that.

```bash
mvn -B -DskipTests package
SPRING_PROFILES_ACTIVE=load java -jar target/site-access-manager.jar
k6 run perf/morning-rush.js
```

## Why outbox?

A gate decision and a Kafka publish are two writes. If the service publishes and then the database rolls back, the stream contains an entry that never happened. If it commits and then the process dies before the publish, the stream misses an entry that did happen. Either failure leaves a downstream consumer arguing with the gate log.

The outbox is a row in PostgreSQL, inserted in the same transaction as the gate event or the permit status change. The transaction stores both or it stores neither. A relay reads pending rows, publishes them, and only then marks them sent. If the broker is down, the row stays pending and the relay tries again with exponential backoff. Publishing is at least once: a crash after the broker accepts the record and before the row is marked sent can send that row twice. `eventId` is in the JSON body and in a Kafka header so a consumer can drop the duplicate. The message key is the person id, and the relay will not publish a later event for that person while an earlier one is still pending, so one person's stream stays in order.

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

Java 21, Spring Boot 3.5, Spring Security (JWT, stateless), Spring Data JPA, Bean Validation, Flyway, PostgreSQL 16, spring-kafka, Kafka 3.9 in KRaft mode, springdoc OpenAPI, Micrometer, JUnit 5, Testcontainers, Docker, GitHub Actions, Terraform (ECS Fargate and RDS).

## Run the demo

Docker is the shortest path. It starts PostgreSQL and a single-node Kafka broker in KRaft mode (no ZooKeeper), applies the schema, and loads the Helios campus. The app container sets `APP_KAFKA_ENABLED=true` and points the relay at `kafka:19092` on the compose network.

```bash
docker compose up --build
```

- API: <http://localhost:8080>
- Swagger UI: <http://localhost:8080/swagger-ui.html>
- Health: <http://localhost:8080/actuator/health>
- Outbox depth: <http://localhost:8080/actuator/metrics/outbox.pending> and <http://localhost:8080/actuator/metrics/outbox.lag>
- Kafka from the host: `localhost:9092`
- Kafka UI: <http://localhost:8085>

Topics `site.gate-events` and `site.permit-events` appear when the relay publishes the first row. The UI is [kafbat/kafka-ui](https://github.com/kafbat/kafka-ui), bound to port 8085 so it does not collide with the API.

The process does not need a broker. Outside compose the flag defaults to false, which is how the tests and `mvn spring-boot:run` behave. To start only PostgreSQL and the API from compose, with publishing left off:

```bash
APP_KAFKA_ENABLED=false docker compose up --build postgres app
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

Use JDK 21, Maven, and a local PostgreSQL database named `siteaccess`.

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
| GET/POST | `/api/v1/watchlist` | manager, admin |
| GET | `/api/v1/audit` | manager, admin |

Send times as ISO-8601 instants (`2026-12-07T08:00:00Z`). Errors use `application/problem+json`. Validation errors include `fieldErrors`. Rule failures include `blockers` with a stable `code`.

## Tests

```bash
mvn verify
```

Docker must be running. Integration tests start PostgreSQL 16 with Testcontainers and share one container.

- `AccessPolicyTest` covers training dates in the site timezone, restricted zones, deny versus watch, and the gate refusals.
- `PermitLifecycleTest` files a clean-room visit, blocks approval until both certificates exist, records the blocked attempt, and checks host scope.
- `GateOperationsTest` checks in, shows the escort warning, keeps a revoked visitor on the roster, allows the exit, and checks the daily report, the expiring queue, and the expiry job.
- `WatchlistFlowTest` blocks approval and a later check-in on `DENY`, and shows `WATCH` on the live roster.
- `SecurityAccessTest` covers a missing token, a bad password, validation, and the role boundaries.
- `DemoPasswordHashTest` locks the bcrypt hash in the demo migration to `Demo#Access1`.
- `OutboxRelayIntegrationTest` starts Kafka with Testcontainers. A committed check-in arrives on `site.gate-events` with the same `eventId` in the body and the header. A check-in whose transaction is rolled back leaves no gate row and nothing on the topic. A publish that throws is retried, and the original row is the one that lands on the topic.
- `KafkaDisabledTest` checks that the default test profile starts with no Kafka client and that a permit request still writes a pending outbox row.
- `ConcurrentPermitApprovalTest` approves one requested permit from two threads. One call returns 200, the other returns 409, the permit is `APPROVED`, and there is one `permit.approved` outbox row.

## Continuous integration

`.github/workflows/ci.yml` runs `mvn verify` and a short morning-rush k6 smoke (`perf-smoke`) on every push and pull request. `docker build` runs after the tests pass. The image is built and not pushed. There is no registry credential in this repository.

## Deploying to AWS

This stack has not been deployed. There are no cloud credentials in the repo, and nothing here is live. The ECS task does not set `APP_KAFKA_ENABLED`, and the Terraform sketch does not include a Kafka cluster. With the flag off, the API still commits gate and permit changes and leaves them in `outbox_event`.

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

## Design choices

- **Request and approval are separate.** A host can book the visit before the contractor has finished induction. The manager is the person who is allowed to say the file is complete.
- **Refusals are data.** A deny at the gate is a `DENIED` row with a reason code, and it shows up on the daily report. Returning only an error status would hide the attempt.
- **People can always leave.** Check-out works after expiry or revocation. The roster stays truthful until the exit is recorded.
- **Watch and deny are different tools.** Deny stops approval and entry. Watch is extra scrutiny, visible on the permit and on the live roster, including when the flag is added after the person is already inside.
- **Stateless JWT, no session cookie, CSRF disabled.** The token carries the role. Passwords are bcrypt hashes and are never returned. Sort fields are chosen by the server so a client cannot request an arbitrary column.
- **One clock.** Expiry and "is this permit valid now" use an injected `Clock`. The expiry job marks due permits; check-in also expires the permit it is holding so a guard is not admitted on a visit that ended a minute ago.
- **One person, one entry.** Check-in and check-out lock the person row. Two guards cannot both record an entry.
- **Publish after commit.** Gate and permit facts are written to `outbox_event` in the same transaction as the domain change. The relay is the only thing that talks to Kafka, and it can be left off. See [Why outbox?](#why-outbox).
- **Document ids are operational PII.** Guards need them to match a passport or company badge. They are not encrypted here. A production deployment should encrypt that column, limit who can read it, and set a retention period. That work is not done in this repo.

## Layout

```
src/main/java/dev/fridman/siteaccess
  domain/          entities, status machine, AccessPolicy
  repository/      Spring Data
  outbox/          transactional outbox, relay, event contract
  service/         permit, gate, watchlist, audit
  security/        JWT issue and the filter chain
  web/             controllers, DTOs, problem responses
  job/             permit expiry sweep and the outbox relay schedule
src/main/resources/db/migration   schema
src/main/resources/db/demo        Helios campus, demo profile only
perf/                             k6 morning-rush scenario
docs/performance.md               measured morning-rush before and after
docs/events.md                    event contract and the detector field mapping
infra/terraform                   ECS Fargate + RDS, not applied
```

## License

MIT. See [LICENSE](LICENSE).
