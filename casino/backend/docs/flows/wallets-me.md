# GET /v1/wallets/me

- **Status:** Planned (flow derived from spec & OpenAPI; not yet implemented)
- **Spec:** `../../specs/wallet.md`
- **OpenAPI:** `../../openapi-phase-1.yaml`

## Flow

```mermaid
sequenceDiagram
    actor Client
    participant JwtFilter as JwtAuthenticationFilter
    participant Security as SecurityFilterChain
    participant Controller as WalletController
    participant Service as WalletService
    participant DB as PostgreSQL

    Client->>JwtFilter: GET /v1/wallets/me (Authorization: Bearer JWT)
    JwtFilter->>JwtFilter: Validate RS256 JWT signature & expiry
    alt Missing, invalid, or expired JWT
        Security-->>Client: 401 Unauthorized (UNAUTHORIZED)
    end
    JwtFilter->>Security: Populate AuthenticatedPlayer principal
    Security->>Controller: getMyWallet(@AuthenticationPrincipal)

    Controller->>Service: getWallet(principal.playerId()) [@Transactional(readOnly)]
    Service->>DB: SELECT players.status WHERE id = playerId
    alt Player status == SELF_EXCLUDED
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    else Player status == ACTIVE
        Service->>DB: SELECT wallets WHERE player_id = playerId
        DB-->>Service: Wallet (balance NUMERIC(19,2), currency PLAY)
        Service-->>Controller: WalletResponse
        Controller-->>Client: 200 OK
    end
```

## Notes
- **Transaction boundary:** Single `@Transactional(readOnly = true)` read in `WalletService`. No external calls.
- **Lock order:** No write locks acquired (read-only).
- **Idempotency:** Safe, read-only `GET` endpoint. `playerId` is always derived from the verified JWT `sub` claim.
