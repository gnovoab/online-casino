# GET /v1/matches/active

- **Status:** Implemented (Slice 1)
- **OpenAPI:** `../../openapi-engine-snapshot.yaml`
- **Architecture:** `../../architecture.md` (§5.5, ADR-FB-05)
- **Auth:** per-consumer RS256 reader Service JWT (`aud=virtual-football-engine-snapshot`, scope `SNAPSHOT_READER`)

## Flow

```mermaid
sequenceDiagram
    actor Sportsbook as Sportsbook bootstrap/recovery worker
    participant Security as Snapshot reader Service JWT verifier
    participant Controller as SnapshotController
    participant Query as SnapshotQueryService
    participant DB as Engine PostgreSQL

    Sportsbook->>Security: GET /v1/matches/active?page=&pageSize=
    alt Missing/invalid reader JWT or disabled reader
        Security-->>Sportsbook: 401/403 UNAUTHORIZED (no-store)
    end
    Security->>Controller: verified SNAPSHOT_READER principal
    Controller->>Query: listActive(page, pageSize)
    Query->>DB: read-only repeatable snapshot query
    DB-->>Query: active matches + markets/selections/results/validUntil/lastSequenceNumber
    Query-->>Controller: paginated DTO records
    Controller-->>Sportsbook: 200 OK (Cache-Control: no-store, X-Correlation-Id)
    Note over Security,Controller: 429 RATE_LIMIT_EXCEEDED or 503 SERVICE_UNAVAILABLE fail closed; non-GET -> 405
```

## Notes
- **Transaction boundary:** read-only PostgreSQL transaction; never writes or publishes outbox rows.
- **Lock order:** none (read-only); no mutation repository reachable from `snapshot`.
- **Idempotency / external calls:** none; per-reader rate limit default 120 req/min.
- **Error paths:** `401` fail-closed auth, `403` unknown/disabled reader, `429` rate limit, `503`
  DB/key config unavailable, `405` non-GET on matched route; no fabricated state.
