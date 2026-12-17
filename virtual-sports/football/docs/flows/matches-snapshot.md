# GET /v1/matches/{seriesId}/snapshot

- **Status:** Implemented (Slice 1)
- **OpenAPI:** `../../openapi-engine-snapshot.yaml`
- **Architecture:** `../../architecture.md` (§5.5, ADR-FB-05)
- **Auth:** per-consumer RS256 reader Service JWT (`aud=virtual-football-engine-snapshot`, scope `SNAPSHOT_READER`)

## Flow

```mermaid
sequenceDiagram
    actor Sportsbook as Sportsbook gap-recovery worker
    participant Security as Snapshot reader Service JWT verifier
    participant Controller as SnapshotController
    participant Query as SnapshotQueryService
    participant DB as Engine PostgreSQL

    Sportsbook->>Security: GET /v1/matches/{seriesId}/snapshot
    alt Missing/invalid/unknown-reader/expired token
        Security-->>Sportsbook: 401 UNAUTHORIZED (no-store)
    else Disabled reader or missing SNAPSHOT_READER scope
        Security-->>Sportsbook: 403 FORBIDDEN (no-store)
    end
    Security->>Controller: verified SNAPSHOT_READER principal
    Controller->>Query: snapshot(seriesId)
    Query->>DB: read-only repeatable snapshot at lastSequenceNumber
    alt Unknown or malformed seriesId
        DB-->>Query: no row
        Query-->>Controller: not found
        Controller-->>Sportsbook: 404 MATCH_NOT_FOUND (no fabricated state)
    else Match exists
        DB-->>Query: match + markets/selections/results/validUntil
        Query-->>Controller: MatchSnapshotResponse
        Controller-->>Sportsbook: 200 OK (Cache-Control: no-store, X-Correlation-Id)
    end
    Note over Security,Controller: 429/503 fail closed; no mutation route exists
```

## Notes
- **Transaction boundary:** single read-only/repeatable snapshot transaction; never writes.
- **Lock order:** none (read-only); `snapshot` has no outbox or mutation repository dependency.
- **Idempotency / external calls:** none; per-reader rate limit default 120 req/min.
- **Error paths:** `401` missing/invalid/unknown-reader/expired token, `403` disabled reader or
  missing `SNAPSHOT_READER` scope, `404 MATCH_NOT_FOUND`, `429`, `503` DB/transaction failure only
  (invalid key config fails startup); responses `no-store`.
