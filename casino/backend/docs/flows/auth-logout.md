# POST /v1/auth/logout

- **Status:** Implemented (verified against `origin/feature/identity-hash-lock-login-check`)
- **Spec:** `../../specs/player-login.md`
- **OpenAPI:** `../../openapi-phase-1.yaml`

## Flow

```mermaid
sequenceDiagram
    actor Client
    participant JwtFilter as JwtAuthenticationFilter
    participant Security as SecurityFilterChain
    participant Controller as AuthController
    participant Service as AuthService
    participant TxService as AuthTransactionService
    participant DB as PostgreSQL

    Client->>JwtFilter: POST /v1/auth/logout (Authorization: Bearer JWT)
    JwtFilter->>JwtFilter: Validate RS256 JWT signature & expiry
    alt Missing, invalid, or expired JWT
        Security-->>Client: 401 Unauthorized (UNAUTHORIZED)
    end
    JwtFilter->>Security: Populate AuthenticatedPlayer principal
    Security->>Controller: logout(@AuthenticationPrincipal, @Valid RefreshTokenRequest)
    alt Bean validation fails
        Controller-->>Client: 400 Bad Request (VALIDATION_ERROR)
    end

    Controller->>Service: logout(principal.playerId(), request)
    Service->>Service: SHA-256 hash refresh token
    Service->>TxService: revokeRefreshToken(playerId, tokenHash) [@Transactional]
    TxService->>DB: SELECT refresh_tokens by tokenHash
    alt Token belongs to playerId and is not yet revoked
        TxService->>DB: UPDATE refresh_tokens SET revoked_at = now
    else Token already revoked or not owned by playerId
        Note over TxService: No-op (idempotent)
    end
    TxService-->>Service: void
    Service-->>Controller: void
    Controller-->>Client: 204 No Content
```

## Notes
- **Transaction boundary:** `AuthTransactionService.revokeRefreshToken` runs in a single `@Transactional` method. No external calls occur.
- **Lock order:** Single-row update on `refresh_tokens` scoped to the authenticated `playerId`.
- **Idempotency:** Naturally idempotent — submitting an already-revoked refresh token is a no-op and still returns `204 No Content`.
