# Runbook: Per-`seriesId` Quarantine Replay (Slice 1, `A4`)

**Owner:** Backend Developer + DevOps / CI-CD (`#128` skeleton; `#129` implements the worker)
**Status:** Planned — procedure contract from [`../architecture.md`](../architecture.md) §6.3.3.
**Scope:** Slice 1 ships no backoffice/replay HTTP endpoint (`A4`). Operator replay is requested
only through the parameterized SQL transaction below; the in-process `QuarantineReplayWorker`
drains buffered rows in `(partition, offset)` order. Strict SLA: **< 20h** from
`matches.quarantined_at` (inside `casino` ADR-006's 48h `SELF_EXCLUDED` settlement window). Never manually update `processed_feed_messages`,
`selection_results`, `bets`, `settlement_outbox`, or clear `matches.quarantined` directly.

## 1. Detect

Monitor DLQ alert envelopes on `vs.soccer.sportsbook.dlq.v1`, `vs.quarantine.total{reason}`,
`vs.quarantine.buffer.rows`, `vs.dlq.publish.pending`/`failures{outcome}`, and on-call alerting.
Identify `seriesId`, original `topic`/`partition`/`offset`, static `errorCode`, and
`quarantinedAt`. Confirm the match is quarantined and buffered events exist:

```sql
SELECT series_id, quarantined, quarantine_reason, quarantined_at, replay_state,
       replay_requested_at
FROM matches
WHERE series_id = :seriesId;

SELECT count(*) AS buffered_rows,
       count(*) FILTER (WHERE applied_at IS NULL) AS unreplayed_rows
FROM quarantine_buffer
WHERE series_id = :seriesId;

SELECT is_quarantine_trigger, partition, kafka_offset, error_code, received_at
FROM quarantine_buffer
WHERE series_id = :seriesId
ORDER BY partition, kafka_offset
LIMIT 20;
```

Betting on the quarantined match is fail-closed blocked; sibling matches on the partition
continue normally.

## 2. Diagnose and remediate the root cause

Inspect the trigger row metadata and static `errorClassificationCode` (never raw exception
stack/SQL/secrets). Fix the deterministic cause through the normal incident/change process
(corrected consumer/schema mapping or Engine payload fix; confirm `schemaVersion` compatibility
and expected selection/result data). Do not mutate ledger/bet/result/processed-marker rows or
manually clear `quarantined`.

## 3. Request replay (only operator write)

Run as the designated ops DB role with the incident/change ID recorded; `:now` is bound from
the ops transaction clock and `:seriesId` is the target key.

```sql
BEGIN;
UPDATE matches
SET replay_state = 'REQUESTED', replay_requested_at = :now
WHERE series_id = :seriesId
  AND quarantined = TRUE
  AND replay_state = 'NONE'
RETURNING series_id, quarantined_at, replay_requested_at;
-- Expect exactly 1 row; if 0 rows, wait/observe (IN_PROGRESS) or escalate.
-- An IN_PROGRESS row whose replay_lease_expires_at is NULL or <= :now is
-- automatically reclaimed by QuarantineReplayWorker with a fresh fencing token
-- (old workers are fenced by token), so operator SQL must not clear it manually.
COMMIT;
```

## 4. Observe replay

`QuarantineReplayWorker` claims `REQUESTED` rows and expired `IN_PROGRESS` replay leases
(`replay_lease_expires_at IS NULL OR <= :now`) with fresh fenced lease tokens, sets
`IN_PROGRESS`, applies buffered rows strictly `ORDER BY partition, kafka_offset` through the
same validation/apply pipeline as the consumer (each row its own short transaction; no HTTP),
records `applied_at`/`replayed_at`/`replay_outcome` (`APPLIED`/`FENCED`/`FAILED`), and clears
quarantine only when no unreplayed rows remain under the final `matches FOR UPDATE` transaction.
Verify:

```sql
SELECT series_id, quarantined, quarantine_reason, replay_state, replay_requested_at
FROM matches WHERE series_id = :seriesId;

SELECT count(*) FILTER (WHERE applied_at IS NULL) AS still_unreplayed,
       count(*) FILTER (WHERE replayed_at IS NOT NULL) AS replayed
FROM quarantine_buffer WHERE series_id = :seriesId;
```

Check structured logs (bounded fields only; no PII/JWT/raw payload) and DLQ/replay metrics.
`QuarantineSlaMonitor` emits bounded structured `WARN` at 1h from `quarantined_at` and escalates
with `ERROR` before the strict `< 20h` SLA (18h escalation, 20h breach; seriesId only as a log
join key, never a metric tag).

## 5. Failure path and escalation

If a buffered row fails deterministically again, replay stops immediately, `quarantined`
stays `true`, remaining rows stay buffered, and a new DLQ alert/anomaly is emitted. Repeat
diagnosis/remediation and request replay again. Escalate as an incident before the **< 20h**
SLA (WARN at 1h; halt unresolved work at < 20h with `RECONCILIATION_REQUIRED` where applicable).
Any `OPEN` bets on the match remain unsettled until the replayed `RESULT` applies; no `casino`
wallet call is made by quarantine/replay itself.
