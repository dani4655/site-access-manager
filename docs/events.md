# Event contract

Gate decisions, permit status changes, and muster facts are published from the transactional outbox. The database row is the source of truth. Kafka is a copy, delivered at least once.

Nothing here is deployed. The payloads below are the contract a future consumer would decode. They are not a feed from a live site.

## Topics and key

| Topic | When |
| --- | --- |
| `site.gate-events` | A gate entry, exit, or refusal is committed |
| `site.permit-events` | A permit enters `REQUESTED`, `APPROVED`, `REJECTED`, `REVOKED`, or `EXPIRED` |
| `site.muster-events` | A muster is triggered, a person is checked off, or a muster is closed |

The Kafka message key is the person id (`personRef`) for gate and permit events. One person's events stay in one partition. Muster events use the muster id as the key, so one roll-call stays in one partition. The relay also refuses to publish a later row for that key while an earlier row for the same key is still pending, including while that earlier row is waiting out a backoff.

## Schema version 1

`schemaVersion` is `1`. Every field is present on every message. `readerId` and `reason` are JSON `null` when they do not apply.

| Field | JSON type | Meaning |
| --- | --- | --- |
| `schemaVersion` | number | `1` |
| `eventId` | string (UUID) | Stable id for this fact. Retries reuse it |
| `eventType` | string | See the vocabulary below |
| `occurredAt` | string (ISO-8601, UTC) | When the domain fact happened |
| `siteZone` | string | Zone code, or the site code when the read is not tied to a zone. Permit events use the site code |
| `readerId` | string or null | Gate name for a gate event. Null for a permit event |
| `personRef` | string | Person id. Same value as the message key. This service does not issue badge ids |
| `result` | string | `granted` or `denied` for a gate event. The new permit status, in lowercase, for a permit event |
| `reason` | string or null | Denial code, decision note, `validUntil elapsed`, or null |
| `personType` | string | `employee`, `visitor`, or `contractor` |
| `zoneSensitivity` | string | `low`, `medium`, `high`, or `critical` |

`eventType` values:

| eventType | result | reason |
| --- | --- | --- |
| `gate.entry` | `granted` | null |
| `gate.exit` | `granted` | null |
| `gate.denied` | `denied` | denial code, such as `TRAINING_INVALID` or `ALREADY_ON_SITE` |
| `permit.requested` | `requested` | null |
| `permit.approved` | `approved` | decision note, or null |
| `permit.rejected` | `rejected` | decision note |
| `permit.revoked` | `revoked` | decision note |
| `permit.expired` | `expired` | `validUntil elapsed` |

A gate read with no zone uses the site code as `siteZone` and `low` as `zoneSensitivity` (the same bucket as `PUBLIC`). A permit uses the highest sensitivity among its zones, or `low` when it has none.

Sensitivity:

| Zone on the permit or the read | `zoneSensitivity` |
| --- | --- |
| `PUBLIC` | `low` |
| `CONTROLLED` | `medium` |
| `RESTRICTED` | `high` |
| `CRITICAL` | `critical` |

Person type is the stored enum in lowercase. This service has no `guard` person type. Guards are user accounts, not subjects of a gate event.

### Gate entry

```json
{
  "schemaVersion": 1,
  "eventId": "6f1c0b5e-1a2b-4c3d-8e9f-0a1b2c3d4e5f",
  "eventType": "gate.entry",
  "occurredAt": "2026-12-09T08:15:00Z",
  "siteZone": "PRODUCTION",
  "readerId": "Gate A",
  "personRef": "42",
  "result": "granted",
  "reason": null,
  "personType": "visitor",
  "zoneSensitivity": "medium"
}
```

### Gate refusal

```json
{
  "schemaVersion": 1,
  "eventId": "91aa0c44-7b10-4f5e-9c2a-11b0c0ffee01",
  "eventType": "gate.denied",
  "occurredAt": "2026-12-09T08:16:00Z",
  "siteZone": "PRODUCTION",
  "readerId": "Gate A",
  "personRef": "42",
  "result": "denied",
  "reason": "ALREADY_ON_SITE",
  "personType": "visitor",
  "zoneSensitivity": "medium"
}
```

### Permit approval

```json
{
  "schemaVersion": 1,
  "eventId": "c0ffee00-0000-4000-8000-000000000001",
  "eventType": "permit.approved",
  "occurredAt": "2026-12-09T08:00:00Z",
  "siteZone": "S-NORTH",
  "readerId": null,
  "personRef": "42",
  "result": "approved",
  "reason": "Induction is on file",
  "personType": "contractor",
  "zoneSensitivity": "high"
}
```

## Header and dedupe

The producer sets a Kafka header `eventId` to the same UUID as the payload field `eventId`. A retry sends that same id again. Consumers should treat the header as the dedupe key and fall back to the payload field if the header is missing.

Delivery is at least once. The relay marks a row sent only after the broker accepts the record. A crash in between publishes the row again. The id does not change.

## Retry

A failed publish increments `attempts`, stores the error, and sets `next_attempt_at` to now plus the backoff. The row stays `PENDING`. Rows are not dropped.

```
delay = min(retryMax, retryMin * 2^(attempts - 1))
```

`attempts` starts at 1 on the first failure. Defaults are `retryMin` 1000 ms and `retryMax` 300000 ms, so the waits are 1s, 2s, 4s, and so on, capped at 5 minutes. `app.kafka.enabled=false` does not delete rows. Turning the flag on later drains whatever is still pending.

## Mapping to the anomaly detector

The ingest model is `EventCreate` in [dani4655/security-log-anomaly-detector](https://github.com/dani4655/security-log-anomaly-detector) `src/detector/schemas.py`. `POST /events` accepts one `EventCreate`, a JSON array, or `{"events": [...]}`. This service does not call that API. The table is the translation a consumer would apply to a **gate** event.

| `EventCreate` | This contract | Notes |
| --- | --- | --- |
| `badge_id` | `personRef` | Pattern `^[A-Za-z0-9_-]+$`, length 1–64. A decimal person id fits |
| `person_type` | `personType` | `employee`, `visitor`, `contractor`. The detector also allows `guard`; this service never emits that |
| `door_id` | `readerId` | Detector max length is 32. Gate names here can be 80 characters, so the consumer must shorten `readerId` to 32 characters |
| `zone` | `siteZone` | Detector max length is 64. Zone codes and site codes here are at most 32 |
| `zone_sensitivity` | `zoneSensitivity` | Already `low`, `medium`, `high`, or `critical` |
| `occurred_at` | `occurredAt` | ISO-8601 UTC. The detector treats a naive timestamp as UTC; these values include the `Z` |
| `result` | `result` | Use this only for `gate.entry` (`granted`), `gate.exit` (`granted`), and `gate.denied` (`denied`) |
| `planted_anomaly` | constant `false` | Not on the wire. Live gate events are not labelled |
| `anomaly_type` | `reason` when `result` is `denied`, otherwise null | Detector max length 64. Denial codes here are at most 64 characters |

`gate.exit` is an exit, and `EventCreate.result` has no exit value. The mapped result is `granted`. A consumer that only wants arrivals should skip `gate.exit`.

Permit events are not door reads. `result` is `requested`, `approved`, `rejected`, `revoked`, or `expired`, and `readerId` is null. Those values are outside the detector's `granted` / `denied` literal, so a consumer should not post a permit event to `/events` without a separate decision about what it means.

## Muster events

Muster rows use a separate JSON body on `site.muster-events`. They are not `EventCreate` door reads.

| Field | JSON type | Meaning |
| --- | --- | --- |
| `schemaVersion` | number | `1` |
| `eventId` | string (UUID) | Stable id for this fact. Retries reuse it |
| `eventType` | string | `muster.triggered`, `muster.check-off`, or `muster.closed` |
| `occurredAt` | string (ISO-8601, UTC) | When the domain fact happened |
| `siteId` | number | Site primary key |
| `siteCode` | string | Site code |
| `musterId` | number | Muster primary key. Same value as the message key |
| `personRef` | string or null | Person id on a check-off. Null on trigger and close |
| `result` | string | `active`, `accounted_for`, `assistance_needed`, or `closed` |
| `reason` | string or null | Trigger reason, check-off notes, or the original muster reason on close |
| `musterPoint` | string or null | Assembly point on a check-off. Null otherwise |
| `headcount` | number | Roll size after this fact, including late discoveries |

```json
{
  "schemaVersion": 1,
  "eventId": "0f2c1a90-6b44-4d2e-9c11-77aa00bbcc01",
  "eventType": "muster.check-off",
  "occurredAt": "2026-12-21T07:15:00Z",
  "siteId": 1,
  "siteCode": "S-NORTH",
  "musterId": 12,
  "personRef": "42",
  "result": "accounted_for",
  "reason": null,
  "musterPoint": "Assembly North",
  "headcount": 18
}
```

The detector assigns its own integer `event_ids` when it stores a swipe. That id is not `eventId`. Keep `eventId` on the consumer side to drop Kafka duplicates before ingesting.
