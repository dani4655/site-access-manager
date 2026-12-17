# Tamper-evident audit trail

Each `audit_log` row is chained to the previous row with SHA-256. A scheduled job signs the head of the chain with HMAC-SHA256. `GET /api/v1/audit/verify` (and the same handler at `GET /api/audit/verify`) walks the chain and the checkpoints. This is a local design in this repository. Nothing here is deployed.

## What a verifier can see

- A changed `detail`, actor, action, entity, timestamp, `seq`, `prev_hash`, or `entry_hash` fails the recomputed hash. The response names that `seq` and the reason `hash mismatch`.
- A deleted row in the middle of the chain leaves a gap in `seq`. The response names the missing `seq` and the reason `gap/deletion`.
- A checkpoint whose `head_seq` is no longer in the chain (the anchored row was removed) is also `gap/deletion`.
- A checkpoint whose `head_hash` does not match that row, or whose HMAC does not match the key this process holds, is `checkpoint mismatch`.
- An empty chain, and a chain with no checkpoints yet, both verify as `ok`.

The gauge `audit.verification.result` is `1` after an intact walk, `0` after a broken one, and `-1` until verify has run in this process.

## What this does not catch

The triggers reject `UPDATE`, `DELETE`, and `TRUNCATE` for a role that cannot disable them. The table owner and a superuser can `ALTER TABLE ... DISABLE TRIGGER`, then change or delete rows. Verify still sees those edits, which is the point of the hash.

An attacker who can rewrite `audit_log` and who also holds `AUDIT_HMAC_KEY` can recompute every `entry_hash`, delete the old checkpoints, and sign new ones. The database then verifies as `ok`. The chain is evidence against someone who lacks the key, or who lacks the ability to rewrite the rows. It is not evidence against someone who has both.

Deleting every checkpoint, then rewriting the chain so the hashes agree with each other, also verifies as `ok`. Checkpoints are anchors only while a copy of them exists somewhere the attacker did not rewrite. This process stores checkpoints in the same database. An operator who wants an external anchor copies a checkpoint (head seq, head hash, signature, time) out of band.

Deleting only the tail, with no checkpoint that named that head, leaves `seq` contiguous from 1. Verify reports `ok`. A checkpoint that named the deleted head reports `gap/deletion`.

`site_id` is stored and is not an input to the hash. Changing it does not change `entry_hash`. The actor input is `actor_id`, the numeric primary key, so a later username change does not rewrite history.

## Canonical bytes

`AuditCanonicalSerializer` is the only writer of the hashed bytes. `entry_hash` is lowercase hex SHA-256 over the UTF-8 of one JSON object. Keys are in code-point order, with no insignificant whitespace:

`action`, `actor`, `detail`, `entityId`, `entityType`, `occurredAt`, `prevHash`, `seq`.

- `actor` is the user id, or JSON `null` when the row has no actor.
- `occurredAt` is UTC with exactly six fractional digits (`2026-12-17T07:34:29.000000Z`). The clock value is truncated to microseconds before it is stored, which is the precision `timestamptz` keeps.
- `detail` that parses as a JSON object or array is rewritten with object keys sorted. `{"b":1,"a":2}` and `{"a":2,"b":1}` hash the same. A number with scale 0 is written as an integer, so `1.0` and `1` match. Any other detail, including text that only looks like JSON, is a JSON string. Null detail is JSON `null`.
- The first row's `prev_hash` is 64 zeros (`AuditCanonicalSerializer.GENESIS_PREV_HASH`).

`AuditCanonicalSerializerTest` checks that field order does not change the bytes, and checks SHA-256(`abc`) against the NIST vector `ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad`.

Flyway `V5__AuditHashChain` adds `seq`, `prev_hash`, and `entry_hash`, backfills existing rows with this same class in `id` order (insert order, not `occurred_at`), then sets the three columns `NOT NULL` and unique on `seq` and `entry_hash`. The triggers are created after the backfill. `AuditChainBackfillTest` applies that migration to two inserted rows on PostgreSQL 16 and checks the hashes, the id order, and that `UPDATE` and `DELETE` raise `audit_log is append-only`.

The demo profile's historical audit rows moved from `V1000__demo.sql` to `db.demo.V1001__DemoAuditChain`, because a `NOT NULL` chain cannot be filled by the old `INSERT`. A volume created before that checksum change needs `docker compose down -v` before the demo profile will migrate.

## One successor at a time

Appends take `pg_advisory_xact_lock(481001, 1)` on the Hibernate session connection, inside the business transaction. The lock is held until that transaction commits or rolls back. A sentinel row (`SELECT ... FOR UPDATE`) was the other option. The empty chain has no row to lock, and a sentinel is another mutable row. The advisory lock works before the first insert and does not add a row.

Two details make the lock cover the insert:

1. The connection stays checked out until the session closes. `hibernate.connection.handling_mode` is `DELAYED_ACQUISITION_AND_HOLD` (`ON_CLOSE`). Spring closes the transaction-scoped session at commit, so the lock still covers the insert. That release mode is also what lets the verify transaction set `REPEATABLE READ`. If Hibernate returned the connection to Hikari after the lock statement, Hikari would roll that transaction back, drop the lock, and the insert would run on a later checkout.
2. The lock and the head read are two statements. Under `READ COMMITTED`, a statement that waits on a lock keeps the snapshot from when the statement started. Reading `max(seq)` in the same statement as `pg_advisory_xact_lock` lets a waiter append a `seq` the previous transaction already committed. The head read starts only after this session holds the lock.

The lock is reentrant, so one transaction can append several rows (permit expiry does this). Each insert is flushed before the next head read. That flush also writes other dirty rows in the transaction. A permit version that lost a concurrent update is thrown as `ObjectOptimisticLockingFailureException`, which the API already returns as HTTP 409.

`CheckInStatementCountTest` still asserts 9. That number is Hibernate's `prepareStatementCount`: the signed-in user, the permit graph, the person lock, the latest movement, training, the watch list, then the gate, outbox, and audit inserts. The lock and the head read are raw JDBC on the session connection, so they are two extra round trips and they are not part of those 9. The test was left at 9 on purpose.

The checkpoint job takes the same lock for its own short transaction. The `load` profile and the tests set `app.scheduling.enabled=false`, so the morning-rush run pays for the per-append lock and hash, and does not pay for the checkpoint scan.

## Checkpoints

`audit_checkpoint` stores `head_seq`, `head_hash`, and an HMAC-SHA256 signature. The signed payload is `{"headHash":"<hex>","headSeq":<n>}` with those keys in that order. The same append-only triggers protect the table.

`AuditCheckpointJob` runs every `app.audit.checkpoint-scan-ms` (default 15000) when scheduling is on. It writes a row when the head has moved and either at least `app.audit.checkpoint-every-entries` new rows exist since the previous checkpoint (default 100) or `app.audit.checkpoint-every` has elapsed (default `5m`). It does not sign the same head twice.

The key is `app.audit.hmac-key`, which reads `AUDIT_HMAC_KEY`. The default in `application.yml` is `demo-only-audit-hmac-key-not-a-secret`. That string is a demo fixture. It is not a secret, and it is the only key committed in this repository. The `prod` profile has no default and refuses to start when the key is still that demo string. Tests use `test-only-audit-hmac-key-not-a-secret`.

## Verify

`AuditVerificationService.verify` requires role `ADMIN` (the controller's `@PreAuthorize` and a second check in the service). Audit search stays available to `SECURITY_MANAGER`. The walk is one `REPEATABLE READ` read-only transaction.

The body is:

| Field | Intact | Broken |
| --- | --- | --- |
| `status` | `ok` | `broken` |
| `entriesChecked` | rows walked | rows before the first problem, or the full chain when a checkpoint fails |
| `firstBrokenSeq` | JSON `null` | the `seq` that failed, or the checkpoint's `headSeq` |
| `reason` | JSON `null` | `hash mismatch`, `gap/deletion`, or `checkpoint mismatch` |

```bash
curl -s http://localhost:8080/api/v1/audit/verify \
  -H "Authorization: Bearer $ADMIN_TOKEN"
```

## Measured checks

`mvn -B -Dtest=AuditIntegrityTest,CheckInStatementCountTest test` on 2026-12-17, PostgreSQL 16.16 via Testcontainers, finished `Tests run: 7, Failures: 0, Errors: 0, Skipped: 0`. `CheckInStatementCountTest` was the one statement-count test and it passed at 9. The six integrity tests share one database, so the `seq` values below are from that order, not from a fresh database per test.

- While one transaction held `lockAndReadHead`, another connection's `pg_try_advisory_xact_lock(481001, 1)` returned false (`AUDIT_RESULT tryLockWhileHeld=false`).
- Deleting the `seq` 1 row with the trigger disabled: `{"status":"broken","entriesChecked":0,"firstBrokenSeq":1,"reason":"gap/deletion"}`. After the row was put back: `{"status":"ok","entriesChecked":10,"firstBrokenSeq":null,"reason":null}`.
- Fifty threads at one barrier (25 check-ins and 25 approvals): `{"status":"ok","entriesChecked":245,"firstBrokenSeq":null,"reason":null}` with `rows=245`, `distinct=245`, `min=1`, `max=245`. No duplicate `seq`.
- A checkpoint written at seq 265 verified `ok` with `entriesChecked` 265. Replacing its signature with the trigger disabled: `{"status":"broken","entriesChecked":265,"firstBrokenSeq":265,"reason":"checkpoint mismatch"}`. Restoring the signature verified `ok` again at 265 entries.
- Changing that database's next site-created row (`seq` 266) `detail` with the trigger disabled: `{"status":"broken","entriesChecked":265,"firstBrokenSeq":266,"reason":"hash mismatch"}`. Restoring the detail and finishing the test's later writes verified `ok` at 275 entries.

The direct `UPDATE` and `DELETE` without disabling the trigger raise `audit_log is append-only`. The tamper and deletion cases disable the trigger only for the raw JDBC statement that plants the fault, then turn it back on.
