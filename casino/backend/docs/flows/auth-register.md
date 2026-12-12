# POST /v1/auth/register

- **Status:** Implemented (verified against `origin/feature/identity-hash-lock-login-check`)
- **Spec:** `../../specs/player-registration.md`
- **OpenAPI:** `../../openapi-phase-1.yaml`

## Flow

```mermaid
sequenceDiagram
    actor Client
    participant RateLimit as RateLimitFilter
    participant Security as SecurityFilterChain
    participant Controller as AuthController
    participant Service as RegistrationService
    participant TxService as RegistrationTransactionService
    participant Gamstop as GamstopPort
    participant WalletPort as WalletProvisioningPort
    participant DB as PostgreSQL

    Client->>RateLimit: POST /v1/auth/register
    alt Rate limit exceeded
        RateLimit-->>Client: 429 Too Many Requests (RATE_LIMIT_EXCEEDED)
    end
    RateLimit->>Security: permitAll()
    Security->>Controller: register(@Valid RegisterPlayerRequest)
    alt Bean validation fails
        Controller-->>Client: 400 Bad Request (VALIDATION_ERROR)
    end

    Controller->>Service: register(request)
    Service->>Service: Normalize fields & check 18+ age (Clock UTC)
    alt Under 18 years old
        Service-->>Client: 422 Unprocessable Content (UNDERAGE_APPLICANT)
    end

    Service->>TxService: existsByEmailOrUsername(email, username) [@Transactional(readOnly)]
    TxService->>DB: SELECT EXISTS players
    DB-->>TxService: boolean
    alt Duplicate email or username
        Service-->>Client: 409 Conflict (PLAYER_ALREADY_EXISTS)
    end

    Service->>Service: Compute salted identity_hash
    Service->>TxService: hasActiveInternalSelfExclusion(email, identityHash) [@Transactional(readOnly)]
    TxService->>DB: SELECT EXISTS self_exclusions
    DB-->>TxService: boolean
    alt Active internal self-exclusion
        Service->>TxService: recordRejectedComplianceAudit(...) [@Transactional]
        TxService->>DB: INSERT compliance_audit_logs
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    end

    Note over Service,Gamstop: External call outside @Transactional (enforced by ArchUnit)
    Service->>Gamstop: check(GamstopCheckRequest)
    alt GAMSTOP returns EXCLUDED
        Service->>TxService: recordRejectedComplianceAudit(...) [@Transactional]
        TxService->>DB: INSERT compliance_audit_logs
        Service-->>Client: 403 Forbidden (GAMSTOP_EXCLUDED)
    else GAMSTOP returns UNAVAILABLE or throws
        Service->>TxService: recordRejectedComplianceAudit(...) [@Transactional]
        TxService->>DB: INSERT compliance_audit_logs
        Service-->>Client: 503 Service Unavailable (COMPLIANCE_CHECK_UNAVAILABLE)
    end

    Service->>Service: BCrypt hash password (outside @Transactional)
    Service->>TxService: commitRegistration(details, correlationId, gamstopOutcome) [@Transactional]
    TxService->>DB: pg_advisory_xact_lock(identity_hash)
    TxService->>DB: Re-check active self_exclusions (closes TOCTOU window)
    alt Self-excluded concurrently
        TxService->>DB: INSERT compliance_audit_logs (EXCLUDED)
        TxService-->>Service: RegistrationCommit.Excluded
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    else Clear to register
        TxService->>DB: INSERT players (ACTIVE) + flush
        alt Unique constraint violation (23505)
            DB-->>TxService: DataIntegrityViolationException
            TxService-->>Service: Rollback
            Service-->>Client: 409 Conflict (PLAYER_ALREADY_EXISTS)
        end
        TxService->>WalletPort: provisionWallet(playerId)
        WalletPort->>DB: INSERT wallets (0.00 PLAY)
        TxService->>DB: INSERT compliance_audit_logs (GAMSTOP)
        TxService-->>Service: RegistrationCommit.Created(player)
        Service-->>Controller: PlayerProfileResponse
        Controller-->>Client: 201 Created
    end
```

## Notes
- **Transaction boundary:** `RegistrationService` orchestrates validation, the external `GamstopPort` call, and BCrypt password hashing outside any transaction. `RegistrationTransactionService` owns all `@Transactional` boundaries (read-only pre-checks, rejected audit writes, and the atomic `commitRegistration` transaction).
- **Lock order:** `advisory(identity_hash)` → `players` → `wallets` / `compliance_audit_logs`.
- **Idempotency:** Not applicable; duplicate email or username returns `409 Conflict`.
