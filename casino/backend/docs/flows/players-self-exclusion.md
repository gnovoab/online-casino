# POST /v1/players/me/self-exclusions

- **Status:** Planned (flow derived from spec & OpenAPI; not yet implemented)
- **Spec:** `../../specs/self-exclusion.md`
- **OpenAPI:** `../../openapi-phase-1.yaml`

## Flow

```mermaid
sequenceDiagram
    actor Client
    participant RateLimit as RateLimitFilter
    participant JwtFilter as JwtAuthenticationFilter
    participant Security as SecurityFilterChain
    participant Controller as SelfExclusionController
    participant Service as SelfExclusionService
    participant TxService as SelfExclusionTransactionService
    participant DB as PostgreSQL

    Client->>RateLimit: POST /v1/players/me/self-exclusions (Authorization: Bearer JWT)
    alt Rate limit exceeded
        RateLimit-->>Client: 429 Too Many Requests (RATE_LIMIT_EXCEEDED)
    end
    RateLimit->>JwtFilter: Validate RS256 JWT signature & expiry
    alt Missing, invalid, or expired JWT
        Security-->>Client: 401 Unauthorized (UNAUTHORIZED)
    end
    JwtFilter->>Security: Populate AuthenticatedPlayer principal
    Security->>Controller: selfExclude(@AuthenticationPrincipal, @Valid SelfExclusionRequest)
    alt Bean validation fails
        Controller-->>Client: 400 Bad Request (VALIDATION_ERROR)
    end

    Controller->>Service: selfExclude(principal.playerId(), request)
    Service->>TxService: findPlayer(playerId) [@Transactional(readOnly)]
    TxService->>DB: SELECT players WHERE id = playerId
    DB-->>TxService: Player
    alt Player already SELF_EXCLUDED
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    end

    Service->>Service: BCrypt verify currentPassword (outside @Transactional)
    alt Wrong currentPassword
        Service-->>Client: 401 Unauthorized (INVALID_CREDENTIALS)
    end

    Service->>Service: Compute salted identity_hash & expiresAt (Clock UTC)
    Service->>TxService: activateSelfExclusion(playerId, identityHash, duration, startsAt, expiresAt) [@Transactional]
    TxService->>DB: pg_advisory_xact_lock(identity_hash)
    TxService->>DB: SELECT players FOR UPDATE
    alt Player already SELF_EXCLUDED (re-checked under lock)
        TxService-->>Service: AlreadyExcluded
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    else Player is ACTIVE
        TxService->>DB: INSERT self_exclusions (active = true)
        TxService->>DB: UPDATE players SET status = SELF_EXCLUDED
        TxService->>DB: UPDATE refresh_tokens SET revoked_at = now WHERE player_id = ?
        TxService->>DB: INSERT compliance_audit_logs (INTERNAL_SELF_EXCLUSION, SELF_EXCLUSION_ACTIVATED)
        TxService-->>Service: SelfExclusionResponse
        Service-->>Controller: SelfExclusionResponse
        Controller-->>Client: 201 Created
    end
```

## Notes
- **Transaction boundary:** BCrypt verification of `currentPassword` runs outside `@Transactional` in `SelfExclusionService`. `SelfExclusionTransactionService.activateSelfExclusion` atomically inserts the `self_exclusions` row, updates `players.status = SELF_EXCLUDED`, revokes all active `refresh_tokens`, and writes the `compliance_audit_logs` entry in one ACID transaction. No external calls occur.
- **Lock order:** `advisory(identity_hash)` → `players` (`SELECT ... FOR UPDATE`) → `self_exclusions` / `refresh_tokens` / `compliance_audit_logs`. Acquiring `advisory(identity_hash)` first closes the `READ COMMITTED` write-skew window with concurrent registration, and locking `players` serializes against concurrent wallet mutations (AC-SE-8).
- **Idempotency:** Irreversible while active; no `PATCH`, `PUT`, or `DELETE` endpoints exist (AC-SE-7).
