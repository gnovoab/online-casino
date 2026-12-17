# GET /v1/bets/{betId}

- **Status:** Implemented (Slice 1)
- **OpenAPI:** `../../openapi-sportsbook-player.yaml`
- **Architecture:** `../../architecture.md` (§6.2, §6.4, §6.7)
- **Auth:** casino player RS256 JWT (`aud=casino-api`, verified locally via cached JWKS; `sub` = playerId)

## Flow

```mermaid
sequenceDiagram
    actor Player
    participant Security as SecurityFilterChain + PlayerJwtVerifier
    participant Controller as BetController
    participant Query as BetQueryService
    participant DB as Sportsbook PostgreSQL

    Player->>Security: GET /v1/bets/{betId}
    alt Missing/invalid/expired player JWT
        Security-->>Player: 401 UNAUTHORIZED (no-store)
    end
    Security->>Controller: AuthenticatedPlayer(sub)
    Controller->>Query: getBet(sub, betId)
    Query->>DB: read bet WHERE id = betId AND player_id = sub
    alt Missing or non-owned bet
        DB-->>Query: no row (collapse both to same error)
        Query-->>Controller: not found
        Controller-->>Player: 404 BET_NOT_FOUND (leak-free, no-store)
    else Owned bet exists
        DB-->>Query: single bet row
        Query-->>Controller: BetResponse (payoutAmount only for win states)
        Controller-->>Player: 200 OK (Cache-Control: no-store, X-Correlation-Id)
    end
    Note over Player,Query: 429/503 fail closed; read-only, never triggers wallet movement
```

## Notes
- **Transaction boundary:** short read-only query; ownership-scoped to verified JWT `sub`.
- **Lock order:** none (read-only); no wallet/Engine HTTP call.
- **Idempotency / external calls:** none; missing and non-owned bets collapse to one
  leak-free `404 BET_NOT_FOUND`.
- **Error paths:** `401`, `404 BET_NOT_FOUND`, `429`, `503`; responses `no-store`.
