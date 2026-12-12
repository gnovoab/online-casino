# GET /v1/players/me

- **Status:** Planned (flow derived from spec & OpenAPI; not yet implemented)
- **Spec:** `../../specs/site-and-lobby.md`
- **OpenAPI:** `../../openapi-phase-1.yaml`

## Flow

```mermaid
sequenceDiagram
    actor Client
    participant JwtFilter as JwtAuthenticationFilter
    participant Security as SecurityFilterChain
    participant Controller as PlayerController
    participant Service as PlayerService
    participant DB as PostgreSQL

    Client->>JwtFilter: GET /v1/players/me (Authorization: Bearer JWT)
    JwtFilter->>JwtFilter: Validate RS256 JWT signature & expiry
    alt Missing, invalid, or expired JWT
        Security-->>Client: 401 Unauthorized (UNAUTHORIZED)
    end
    JwtFilter->>Security: Populate AuthenticatedPlayer principal
    Security->>Controller: getCurrentPlayer(@AuthenticationPrincipal)

    Controller->>Service: getProfile(principal.playerId()) [@Transactional(readOnly)]
    Service->>DB: SELECT players WHERE id = playerId
    DB-->>Service: Player
    alt Player status == SELF_EXCLUDED
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    else Player status == ACTIVE
        Service-->>Controller: PlayerProfileResponse
        Controller-->>Client: 200 OK
    end
```

## Notes
- **Transaction boundary:** Read-only `@Transactional(readOnly = true)` lookup in `PlayerService`. No external calls.
- **Lock order:** No write locks acquired (read-only).
- **Idempotency:** Safe, read-only `GET` endpoint. `playerId` is always derived from the verified JWT `sub` claim.
