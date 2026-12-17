# GET /v1/bets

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

    Player->>Security: GET /v1/bets?status=&page=&pageSize=
    alt Missing/invalid/expired player JWT
        Security-->>Player: 401 UNAUTHORIZED (no-store)
    end
    Security->>Controller: AuthenticatedPlayer(sub)
    Controller->>Query: listBets(sub, status, page, pageSize)
    Query->>DB: read bets WHERE player_id = sub ORDER BY created_at DESC
    DB-->>Query: bet rows (all honest states)
    Query-->>Controller: paginated BetResponse records (payoutAmount/failureCode rules)
    Controller-->>Player: 200 OK (Cache-Control: no-store, X-Correlation-Id)
    Note over Player,Query: 429 RATE_LIMIT_EXCEEDED or 503 fail closed; never triggers wallet movement
```

## Notes
- **Transaction boundary:** short read-only query; ownership-scoped to verified JWT `sub`.
- **Lock order:** none (read-only); no wallet/Engine HTTP call.
- **Idempotency / external calls:** none; exposes persisted honest states including `FAILED`,
  `WAGER_UNKNOWN`, `REJECTED_REFUND_PENDING`, and settled states without fabricating balances.
- **Error paths:** `401`, `429`, `503`; responses `no-store`, RFC 7807 errors.
