# Morning rush

This is a local benchmark on synthetic data for the fictional Helios Fabrication Campus (`HFC-LOAD`). It is not a deployment, and it is not a production capacity number. The same scenario runs as a short smoke job in CI; that job checks the thresholds and uploads its own summary. The table below is the local full run.

## Dataset

`SPRING_PROFILES_ACTIVE=load` seeds a deterministic campus and writes `perf/fixtures/morning-rush.json`. The generator is integer arithmetic in `HeliosLoadPlan` (layout version 42), so the same UTC anchor date produces the same rows. The anchor is the UTC date of the application clock.

Three starts on 2026-12-14 logged the same counts. Seed time was 2428 ms, 2567 ms, and 2398 ms.

| | |
| --- | --- |
| People | 5,000 |
| Permits | 20,000 across 6 zones |
| Deny-list entries | 120 |
| Watch-list entries | 250 |
| Gate events | 34,777 (183 history days plus the open morning) |
| Permits ready for a new check-in | 3,500 |
| People already on site | 400 |

The password is `Demo#Access1`, the same bcrypt hash the demo profile uses. Scheduling and Kafka are off. The site code is `HFC-LOAD`, so this profile does not touch the demo site `HFC`.

## How the numbers were taken

Machine: the cloud agent VM, PostgreSQL 16.16, `shared_buffers` 128MB, `work_mem` 4MB, `max_connections` 100, `effective_cache_size` 4GB, `TimeZone` `Etc/UTC`. k6 1.4.2. The API was `java -jar` with profile `load` against that database. SQL logging was off for every k6 run. A probe check-in used to count statements was deleted before k6, and `gate_event` was back to 34,777 rows.

k6 (`perf/morning-rush.js`) logs in with `POST /api/v1/auth/login` and sends the JWT. The full run is 30 VUs and 4,000 shared iterations: 8 of every 10 iterations are a gate check-in, 1 is the live roster, and 1 is permits expiring within 48 hours. Each check-in uses a distinct ready permit from the fixture, including that permit's zone. A business `DENIED` is HTTP 200 and counts as a successful request. All 3,200 check-ins in each run below were admitted.

Thresholds, and why: check-in p95 under 500 ms, and `http_req_failed` under 1%. Half a second is the fail line for a guard standing at the gate, including on a shared CI runner. The local runs are tighter than that line. `checks` must pass more than 99%. Roster and expiring have a 30 s p95 threshold only so k6 keeps those series in the summary; they do not fail the run.

Statement counts:

- Check-in uses Hibernate. `PerfSqlFilter` (profile `sql-capture`) reports `prepareStatementCount`. `CheckInStatementCountTest` locks the admitted check-in at 9.
- Roster and the daily report use JDBC for the aggregates. Hibernate statistics do not count those statements. Their after counts were read from the PostgreSQL log with `log_min_duration_statement = 0` on one serial request each, counting SQL statements rather than parse/bind/execute log lines.

`EXPLAIN (ANALYZE, BUFFERS)` ran on a fresh seed of 34,777 gate events, before k6. The before plans are the queries the old code sent. The after plans are the queries the new code sends.

## What the baseline showed

Check-in SQL was already sub-millisecond. The k6 tail was the connection pool. Hikari's default of 10 connections was shared with the live roster and the expiring-permit read, and both of those were N+1.

One serial request with SQL logging on, before the rewrite:

| Request | Hibernate statements | Wall time with SQL logging |
| --- | ---: | ---: |
| Admitted check-in | 9 | 0.026 s |
| Live roster (400 people) | 1,603 | 1.042 s |
| Expiring permits (200) | 881 | 0.540 s |
| Daily report | 4 | 0.284 s |

Those wall times include logging and are not the k6 table. They show where the pool time went. The roster was one correlated `max(id)` query (209.662 ms, 17,147 subquery loops, 101,828 buffer hits, JIT about 113 ms) plus a lazy load of person, permit, zones, and watch-list per row. Expiring was one index scan (0.069 ms) plus a lazy load of advisories per permit. The daily report loaded the day's 3,480 events as entities and ran the open-visit query only to take its size.

The before k6 summary did not keep roster or expiring percentiles. Those thresholds were added after that run, and the run was not repeated on a database k6 had already written to.

## Changes

- `V4__read_path_indexes.sql` adds `idx_gate_event_movement` on `(site_id, person_id, occurred_at DESC, id DESC)` where `event_type` is `CHECK_IN` or `CHECK_OUT`. The latest-movement and roster queries name those two types as literals. A bind parameter `IN` list does not prove the partial predicate, so the planner would ignore the index.
- The same migration replaces `idx_gate_event_site_time` with `(site_id, occurred_at) INCLUDE (event_type, gate_name, denial_reason)`, and adds `idx_permit_site_status_until` on `(site_id, status, valid_until)`. The expiry job still uses `idx_permit_status_until`.
- The live roster is one `DISTINCT ON (person_id)` query ordered by `occurred_at DESC, id DESC`, plus one watch-list query and one zone query for the people it returns. Presence is the latest `CHECK_IN` or `CHECK_OUT`. `DENIED` does not change presence. Inserts in this application are chronological, so this matches the old `max(id)` roster on the existing tests.
- Expiring permits load site, subject, host, zones, and the two user associations in one entity graph, then one training query and one watch-list query for the whole page. The watch window is still applied per permit in memory.
- The daily report aggregates in SQL: counts by gate and event type, denial reasons, and an open-visit count. It does not hydrate the day's events.
- Check-in is unchanged in shape: user, permit graph, person `FOR UPDATE`, latest movement, training, watch-list, then inserts for the gate event, the outbox row, and the audit row. That is 9 statements. The regression test asserts 9 so a later change cannot quietly add a query per check-in.
- HikariCP `maximum-pool-size` defaults to 20, overridable with `HIKARI_MAX_POOL_SIZE`. The measurement is below.
- No deny-list or watch-list cache. The watch-list lookup is an index scan of 0.016 ms before and 0.028 ms after. A cache would be a stale security decision. `WatchlistFlowTest` already checks that a deny entry added now blocks the next check-in.

## EXPLAIN

Execution time is the planner's `Execution Time` on the fresh seed. Plans are abbreviated to the nodes that did the work.

### Before

Latest movement for person 81, the parameterized query with the site and person joins. Index scan on `idx_gate_event_person`. **0.068 ms.**

```
Limit  (actual time=0.051..0.052 rows=1 loops=1)
  -> Nested Loop
       -> Index Scan using idx_gate_event_person on gate_event
            Index Cond: (person_id = 81)
            Filter: (event_type = ANY ('{CHECK_IN,CHECK_OUT}') AND site_id = 1)
Execution Time: 0.068 ms
```

Watch-list for person 81. Index scan on `idx_watchlist_person`. **0.016 ms.**

Permit by reference. Index scan on `permit_reference_unique`. **0.020 ms.** Training for person 81. Index scan on `idx_training_person`. **0.027 ms.**

Live roster, correlated `max(id)` over the site-time index. **209.662 ms.**

```
Index Scan Backward using idx_gate_event_site_time on gate_event
  Filter: (event_type = ANY ('{CHECK_IN,CHECK_OUT}') AND event_type = 'CHECK_IN' AND id = (SubPlan 1))
  Rows Removed by Filter: 34377
  SubPlan 1
    -> Aggregate  (actual time=0.004..0.004 rows=1 loops=17147)
         -> Bitmap Index Scan on idx_gate_event_person
Execution Time: 209.662 ms
```

Expiring approved permits. Index scan on `idx_permit_status_until`, filter `site_id = 1`, 200 rows. **0.069 ms.** The SQL was cheap; the N+1 around it was not.

Daily range for the Asia/Jerusalem day (`2026-12-13 22:00Z` through `2026-12-14 22:00Z`). Bitmap index scan on `idx_gate_event_site_time`, 3,480 rows. **1.448 ms.** The request then loaded those rows as entities.

### After

Latest movement, literals `CHECK_IN` and `CHECK_OUT`. Index scan on `idx_gate_event_movement`. **0.033 ms.**

```
Limit  (actual time=0.023..0.023 rows=1 loops=1)
  -> Index Scan using idx_gate_event_movement on gate_event
       Index Cond: ((site_id = 1) AND (person_id = 81))
Execution Time: 0.033 ms
```

Watch-list for person 81. Index scan on `idx_watchlist_person`. **0.028 ms.**

Live roster, `DISTINCT ON`. Index scan on `idx_gate_event_movement`, 400 open check-ins. **16.831 ms.**

```
Subquery Scan on latest
  -> Unique
       -> Index Scan using idx_gate_event_movement on gate_event
            Index Cond: (site_id = 1)
            (actual time=0.007..12.398 rows=33894 loops=1)
Execution Time: 16.831 ms
```

Expiring permits. Index scan on `idx_permit_site_status_until`, 200 rows. **0.083 ms.** The planner picked the new composite index. The time is the same order as the old 0.069 ms plan; the statement count is the change.

Daily aggregate. Bitmap heap scan on the replaced `idx_gate_event_site_time`, 3,480 rows, 7 groups. **1.138 ms.** Denial reasons on the same index, 80 rows. **0.474 ms.**

The covering `INCLUDE` columns did not produce an index-only scan on this freshly loaded table. `ANALYZE` ran in the migration; `VACUUM` did not, so the visibility map was unset. The report is faster because it aggregates in the database instead of hydrating 3,480 entities.

## k6

Latency is `med`, `p(95)`, and `p(99)` of `http_req_duration{op:checkin}`, rounded to 0.1 ms from the k6 summary. Throughput is `checkins_admitted` per second, and the all-request rate is `http_reqs`. Queries per check-in are the 9 Hibernate statements above. `http_req_failed` rate was 0 across all 4,001 requests in every run, including the login.

| | Before | After, pool 10 | After, pool 20 (shipped) |
| --- | ---: | ---: | ---: |
| Check-in p50 | 403.7 ms | 116.0 ms | 102.8 ms |
| Check-in p95 | 1,028.6 ms | 297.7 ms | 209.3 ms |
| Check-in p99 | 1,521.5 ms | 408.7 ms | 299.3 ms |
| Check-ins admitted | 36.81 / s | 152.14 / s | 146.37 / s |
| All HTTP requests | 46.02 / s | 190.23 / s | 183.01 / s |
| Queries per check-in | 9 | 9 | 9 |
| HTTP error rate | 0 | 0 | 0 |
| k6 clock | 4,000 iterations at 46.01 / s | 21.0 s | 21.9 s |

Before failed the 500 ms p95 threshold (1,028.6 ms). Both after runs passed it. Each run admitted 3,200 check-ins and issued 4,001 HTTP requests (4,000 iterations plus login).

Roster and expiring k6 latency was recorded only on the after runs:

| | Pool 10 p50 | Pool 10 p95 | Pool 20 p50 | Pool 20 p95 |
| --- | ---: | ---: | ---: | ---: |
| Live roster | 335.0 ms | 504.5 ms | 521.2 ms | 650.6 ms |
| Expiring permits | 139.8 ms | 341.9 ms | 177.3 ms | 341.5 ms |

There is no before k6 percentile for those two. The before evidence for them is the statement count and the single logged request in the first table.

### Statements per request

| Request | Before | After |
| --- | ---: | ---: |
| Check-in | 9 | 9 |
| Live roster | 1,603 | 5 |
| Expiring permits | 881 | 5 |
| Daily report | 4 | 5 |

After the roster, the five statements are the user, the site, the open-visit query, the watch-list query, and the zone query. After the report, they are the user, the site, the gate aggregate, the denial-reason aggregate, and the open-visit count. Expiring is the user, the site, the permit graph, trainings, and watch-list entries.

### Pool size

On this 4-vCPU VM the usual Hikari starting point is `(cores * 2) + 1`, about 10. Pool 10 is the before configuration and the first after run. Pool 20, set with `HIKARI_MAX_POOL_SIZE=20` on a fresh reseed, cut check-in p95 from 297.7 ms to 209.3 ms and p99 from 408.7 ms to 299.3 ms. Roster p95 went from 504.5 ms to 650.6 ms, and the all-request rate went from 190.23/s to 183.01/s. The roster holds a connection for a few hundred milliseconds; with 30 VUs and 10 connections, check-ins waited behind it. Twenty connections let check-ins proceed, and the concurrent roster queries then spend more time on CPU. The default is 20 because the fail line for this scenario is check-in p95. `HIKARI_MAX_POOL_SIZE` overrides it.

## CI smoke

`.github/workflows/ci.yml` job `perf-smoke` packages the jar, starts it with profile `load` on a PostgreSQL 16 service, and runs `K6_SMOKE=1 k6 run perf/morning-rush.js` (8 VUs, 200 iterations, 45 s cap). The same check-in p95 and error-rate thresholds fail the job. The summary is uploaded as artifact `k6-summary`. That run is shorter than the table above, so its latency is not copied here.

## Audit hash chain

The table in [k6](#k6) is an earlier measurement of the roster and pool changes. It is not re-measured here. The pair below is the hash-chain overhead, taken on 2026-12-17 on this VM with the same script (`perf/morning-rush.js`, 30 VUs, 4,000 iterations, 3,200 check-ins).

Machine: 4 vCPU, k6 1.4.2, Java 21.0.13, PostgreSQL 16.16 (`shared_buffers` 128MB, `work_mem` 4MB, `max_connections` 100, `effective_cache_size` 4GB, `TimeZone` `Etc/UTC`), Redis 7. SQL logging was off. Profile `load` (scheduling and Kafka off). Each run started from an empty `siteaccess` database. The seed log was `layout=42 anchor=2026-12-17 people=5000 permits=20000 gateEvents=34777 deny=120 watch=250 readyPool=3500`, in 6486 ms before the change and 6636 ms after it. No probe check-in was sent before k6. After the second run, `gate_event` had 37,977 rows (34,777 + 3,200) and `audit_log` had 3,200 rows, `seq` 1 through 3,200, all distinct. `audit_checkpoint` had 0 rows, because the load profile does not run the checkpoint job. `GET /api/v1/audit/verify` as `admin` returned HTTP 200 in 0.032945 s: `{"status":"ok","entriesChecked":3200,"firstBrokenSeq":null,"reason":null}`. The gauge `audit.verification.result` was 1.0.

The before jar is the build from `main` before this change. The after jar is this change. Both summaries are k6's `http_req_duration{op:checkin}` (`med`, `p(95)`, `p(99)`), `checkins_admitted`, and `http_reqs`. `http_req_failed` rate was 0 on 4,001 requests in both runs, and `checks` passed 7,200 of 7,200.

| | Before | With the hash chain | Difference (unrounded) |
| --- | ---: | ---: | ---: |
| Check-in p50 | 139.5661975 ms | 168.2257105 ms | +28.659513 ms |
| Check-in p95 | 263.78546504999997 ms | 320.00134259999993 ms | +56.21587754999996 ms |
| Check-in p99 | 377.2572796699993 ms | 451.77290021 ms | +74.51562054000067 ms |
| Check-ins admitted | 133.1282237883445 / s | 129.48911019191274 / s | −3.639114 / s |
| All HTTP requests | 166.45188230536448 / s | 161.90185308682592 / s | −4.550029 / s |
| HTTP error rate | 0 | 0 | 0 |
| Check-ins admitted (count) | 3,200 | 3,200 | 0 |
| Hibernate statements per admitted check-in | 9 | 9 | 0 |

Rounded the same way as the earlier table (0.1 ms, rates to 0.01): check-in p50 139.6 ms to 168.2 ms, p95 263.8 ms to 320.0 ms, p99 377.3 ms to 451.8 ms, admitted 133.13 / s to 129.49 / s, all HTTP 166.45 / s to 161.90 / s.

The same summaries also recorded the read paths. Roster p50/p95 went from 338.5535285 / 496.1207641499999 ms to 197.70217 / 278.6726832999999 ms. Expiring p50/p95 went from 174.164204 / 337.9782174999999 ms to 101.3828405 / 209.29595379999972 ms. Those reads do not append an audit row. The two runs were 25 minutes apart on a shared VM, so that drop is recorded and not attributed to the chain.

`CheckInStatementCountTest` still asserts 9 Hibernate `prepareStatementCount` values. The chain adds two JDBC round trips on that same connection, `pg_advisory_xact_lock(481001, 1)` and the head read. Hibernate does not count them. The p50 increase of 28.659513 ms is the measured cost of holding that lock across the check-in transaction under 30 concurrent VUs, plus the hash. It is not a production capacity number.
