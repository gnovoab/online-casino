# POST /v1/auth/refresh

- **Status:** Implemented (verified against `origin/feature/identity-hash-lock-login-check`)
- **Spec:** `../../specs/player-login.md`
- **OpenAPI:** `../../openapi-phase-1.yaml`

## Flow

```mermaid
sequenceDiagram
    actor Client
    participant Security as SecurityFilterChain
    participant Controller as AuthController
    participant Service as AuthService
    participant TxService as AuthTransactionService
    participant Jwt as JwtService
    participant DB as PostgreSQL

    Client->>Security: POST /v1/auth/refresh
    Security->>Controller: permitAll() -> refresh(@Valid RefreshTokenRequest)
    alt Bean validation fails
        Controller-->>Client: 400 Bad Request (VALIDATION_ERROR)
    end

    Controller->>Service: refresh(request)
    Service->>Service: Hash incoming token & generate new refresh token + SHA-256 hash
    Service->>TxService: rotateRefreshToken(oldTokenHash, newTokenHash, newExpiresAt) [@Transactional]

    TxService->>DB: Scalar lookup: findPlayerIdByTokenHash(oldTokenHash)
    alt Token hash not found
        TxService-->>Service: RefreshRotationResult.Invalid
        Service-->>Client: 401 Unauthorized (INVALID_REFRESH_TOKEN)
    end

    TxService->>DB: SELECT players FOR UPDATE (serialize concurrent rotations)
    TxService->>DB: SELECT refresh_tokens by oldTokenHash (fresh state under lock)
    alt Token already revoked (reuse detected)
        TxService->>DB: UPDATE refresh_tokens SET revoked_at = now WHERE player_id = ?
        TxService-->>Service: RefreshRotationResult.ReuseDetected
        Service-->>Client: 401 Unauthorized (INVALID_REFRESH_TOKEN)
    else Token expired
        TxService-->>Service: RefreshRotationResult.Invalid
        Service-->>Client: 401 Unauthorized (INVALID_REFRESH_TOKEN)
    else Player status != ACTIVE or active self-exclusion
        TxService-->>Service: RefreshRotationResult.PlayerExcluded
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    else Valid token & ACTIVE player
        TxService->>DB: UPDATE old refresh_token SET revoked_at = now
        TxService->>DB: INSERT new refresh_token (same family_id)
        TxService-->>Service: RefreshRotationResult.Rotated(playerId, username, lastLoginAt)
        Service->>Jwt: issueAccessToken(playerId, username)
        Jwt-->>Service: RS256 JWT
        Service-->>Controller: AuthTokenResponse
        Controller-->>Client: 200 OK
    end
```

## Notes
- **Transaction boundary:** `AuthTransactionService.rotateRefreshToken` executes the scalar owner lookup, player row lock, fresh token read, revocation/reuse handling, and new token insert in a single `@Transactional` method. No external calls occur.
- **Lock order:** `players` (`SELECT ... FOR UPDATE`) → `refresh_tokens`. A scalar `playerId` query precedes the lock so JPA does not cache a stale `RefreshToken` entity before locking `players`.
- **Idempotency:** Refresh tokens are single-use. Concurrent or repeated presentation of a revoked token triggers family-wide revocation (`ReuseDetected`) and returns `401 Unauthorized`.
- **Rate limiting:** OpenAPI documents `429 Too Many Requests`; `RateLimitFilter` currently enforces per-IP limits on `/v1/auth/login` and `/v1/auth/register`.
