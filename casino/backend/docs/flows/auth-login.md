# POST /v1/auth/login

- **Status:** Implemented (verified against `origin/feature/identity-hash-lock-login-check`)
- **Spec:** `../../specs/player-login.md`
- **OpenAPI:** `../../openapi-phase-1.yaml`

## Flow

```mermaid
sequenceDiagram
    actor Client
    participant RateLimit as RateLimitFilter
    participant Security as SecurityFilterChain
    participant Controller as AuthController
    participant Service as AuthService
    participant TxService as AuthTransactionService
    participant Gamstop as GamstopPort
    participant Jwt as JwtService
    participant DB as PostgreSQL

    Client->>RateLimit: POST /v1/auth/login
    alt Rate limit exceeded
        RateLimit-->>Client: 429 Too Many Requests (RATE_LIMIT_EXCEEDED)
    end
    RateLimit->>Security: permitAll()
    Security->>Controller: login(@Valid LoginRequest)
    alt Bean validation fails
        Controller-->>Client: 400 Bad Request (VALIDATION_ERROR)
    end

    Controller->>Service: login(request)
    Service->>TxService: findPlayerByIdentifier(identifier) [@Transactional(readOnly)]
    TxService->>DB: SELECT players by email or username
    DB-->>TxService: Optional<Player>
    alt Player not found
        Service->>Service: BCrypt dummy comparison (timing parity)
        Service-->>Client: 401 Unauthorized (INVALID_CREDENTIALS)
    end

    Service->>TxService: reserveLoginAttempt(playerId, now) [@Transactional]
    TxService->>DB: SELECT players FOR UPDATE
    alt Account currently locked (lockedUntil > now)
        TxService-->>Service: AttemptReservation(allowed=false, lockedUntil)
        Service->>Service: BCrypt dummy comparison (timing parity)
        Service-->>Client: 423 Locked (ACCOUNT_LOCKED + Retry-After)
    else Attempt reserved (resets expired lock, increments counter, locks at 5th)
        TxService->>DB: UPDATE players (failed_login_attempts, locked_until)
        TxService-->>Service: AttemptReservation(allowed=true)
    end

    Service->>Service: BCrypt verify password (outside @Transactional)
    alt Password mismatch
        Service-->>Client: 401 Unauthorized (INVALID_CREDENTIALS)
    end

    Service->>TxService: clearFailedLogins(playerId) [@Transactional]
    TxService->>DB: SELECT players FOR UPDATE + reset counter/lock

    Service->>Service: Compute salted identity_hash
    Service->>TxService: hasActiveInternalSelfExclusion(playerId, email, identityHash) [@Transactional(readOnly)]
    TxService->>DB: SELECT EXISTS self_exclusions
    alt Player status SELF_EXCLUDED or active internal exclusion
        Service->>TxService: recordComplianceAudit(INTERNAL_SELF_EXCLUSION, EXCLUDED) [@Transactional]
        TxService->>DB: INSERT compliance_audit_logs
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    end

    Note over Service,Gamstop: External call outside @Transactional (enforced by ArchUnit)
    Service->>Gamstop: check(GamstopCheckRequest)
    alt GAMSTOP returns EXCLUDED
        Service->>TxService: transitionToSelfExcludedAndRevokeTokens(...) [@Transactional]
        TxService->>DB: SELECT players FOR UPDATE + SET SELF_EXCLUDED + revoke refresh_tokens + INSERT audit
        Service-->>Client: 403 Forbidden (GAMSTOP_EXCLUDED)
    else GAMSTOP returns UNAVAILABLE or throws
        Service->>TxService: recordComplianceAudit(GAMSTOP, UNAVAILABLE) [@Transactional]
        TxService->>DB: INSERT compliance_audit_logs
        Service-->>Client: 503 Service Unavailable (COMPLIANCE_CHECK_UNAVAILABLE)
    else GAMSTOP returns NOT_EXCLUDED or PREVIOUSLY_EXCLUDED
        Service->>TxService: recordComplianceAudit(GAMSTOP, outcome) [@Transactional]
        TxService->>DB: INSERT compliance_audit_logs
    end

    Service->>Service: Generate opaque refresh token & SHA-256 hash
    Service->>TxService: commitLogin(playerId, identityHash, tokenHash, familyId, expiresAt) [@Transactional]
    TxService->>DB: SELECT players FOR UPDATE
    TxService->>DB: Re-check status ACTIVE & active self_exclusions
    alt Excluded concurrently during GAMSTOP call
        TxService-->>Service: LoginCommit.Excluded
        Service->>TxService: recordComplianceAudit(INTERNAL_SELF_EXCLUSION, EXCLUDED) [@Transactional]
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    else Still ACTIVE
        TxService->>DB: UPDATE players.last_login_at + INSERT refresh_tokens
        TxService-->>Service: LoginCommit.Issued(previousLastLoginAt)
        Service->>Jwt: issueAccessToken(playerId, username)
        Jwt-->>Service: RS256 JWT
        Service-->>Controller: AuthTokenResponse
        Controller-->>Client: 200 OK
    end
```

## Notes
- **Transaction boundary:** `AuthService` runs BCrypt comparisons and the external `GamstopPort` check outside any transaction. `AuthTransactionService` wraps each discrete DB step (`reserveLoginAttempt`, `clearFailedLogins`, `recordComplianceAudit`, `transitionToSelfExcludedAndRevokeTokens`, `commitLogin`) in its own `@Transactional` boundary.
- **Lock order:** `players` (`SELECT ... FOR UPDATE`) → `refresh_tokens` / `compliance_audit_logs`.
- **Idempotency:** Not applicable; each successful login issues a new token family and updates `last_login_at`.
