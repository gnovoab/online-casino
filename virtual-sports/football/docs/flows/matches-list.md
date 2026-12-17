# GET /v1/matches

- **Status:** Implemented (Slice 1)
- **OpenAPI:** `../../openapi-sportsbook-player.yaml`
- **Architecture:** `../../architecture.md` (§6.1, §6.7, ADR-FB-11)
- **Auth:** casino player RS256 JWT (`aud=casino-api`, verified locally via cached JWKS; `sub` = playerId)

## Flow

```mermaid
sequenceDiagram
    actor Player
    participant Security as SecurityFilterChain + PlayerJwtVerifier
    participant Controller as MatchReadController
    participant Query as MatchReadModelQueryService
    participant Evaluator as MarketStateEvaluator
    participant DB as Sportsbook PostgreSQL

    Player->>Security: GET /v1/matches
    alt Missing/invalid/expired player JWT or JWKS unavailable
        Security-->>Player: 401 UNAUTHORIZED / 503 SERVICE_UNAVAILABLE (no-store)
    end
    Security->>Controller: AuthenticatedPlayer(sub)
    Controller->>Query: listMatches(page, pageSize, clock)
    Query->>DB: read local matches + market_selections + selection_results
    DB-->>Query: read-model rows with validUntil/status/quarantined
    Query->>Evaluator: evaluateAvailability(row, clock.instant())
    Evaluator-->>Query: honest OPEN/SUSPENDED/EXPIRED/CLOSED
    Query-->>Controller: paginated MatchResponse records
    Controller-->>Player: 200 OK (Cache-Control: no-store, X-Correlation-Id)
    Note over Player,Query: 429 RATE_LIMIT_EXCEEDED or 503 fail closed; no Engine/casino HTTP call on reads
```

## Notes
- **Transaction boundary:** short read-only transaction over the Sportsbook local read model.
- **Lock order:** none (read-only); no wallet or Engine call from the read path.
- **Idempotency / external calls:** none; price/results come only from consumed feed events.
- **Error paths:** `401`, `429`, `503`; missing/stale/quarantined state fails closed as suspended
  or expired, never "open by default"; responses `no-store`.
