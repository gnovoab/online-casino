# POST /v1/wallets/me/deposits

- **Status:** Planned (flow derived from spec & OpenAPI; not yet implemented)
- **Spec:** `../../specs/wallet.md`
- **OpenAPI:** `../../openapi-phase-1.yaml`

## Flow

```mermaid
sequenceDiagram
    actor Client
    participant RateLimit as RateLimitFilter
    participant JwtFilter as JwtAuthenticationFilter
    participant Security as SecurityFilterChain
    participant Controller as WalletController
    participant Service as WalletService
    participant DB as PostgreSQL

    Client->>RateLimit: POST /v1/wallets/me/deposits (Bearer JWT, Idempotency-Key)
    alt Rate limit exceeded
        RateLimit-->>Client: 429 Too Many Requests (RATE_LIMIT_EXCEEDED)
    end
    RateLimit->>JwtFilter: Validate RS256 JWT signature & expiry
    alt Missing, invalid, or expired JWT
        Security-->>Client: 401 Unauthorized (UNAUTHORIZED)
    end
    JwtFilter->>Security: Populate AuthenticatedPlayer principal
    Security->>Controller: depositFunds(@AuthenticationPrincipal, Idempotency-Key, @Valid WalletMutationRequest)
    alt Missing/invalid Idempotency-Key or invalid amount (scale > 2 or out of [1.00, 10000.00])
        Controller-->>Client: 400 Bad Request (VALIDATION_ERROR)
    end

    Controller->>Service: deposit(principal.playerId(), idempotencyKey, amount) [@Transactional]
    Service->>DB: SELECT players FOR UPDATE (lock order step 1)
    alt Player status != ACTIVE
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    end

    Service->>DB: SELECT wallets FOR UPDATE WHERE player_id = playerId (lock order step 2)
    Service->>DB: SELECT idempotency_records WHERE player_id = ? AND key = ? AND not expired (24h)
    alt Existing record with same operation (DEPOSIT) and same amount
        Service-->>Controller: Cached WalletTransactionResponse (replay)
        Controller-->>Client: 200 OK
    else Existing record with different operation or amount
        Service-->>Client: 409 Conflict (IDEMPOTENCY_KEY_CONFLICT)
    else No active idempotency record
        Service->>DB: UPDATE wallets SET balance = balance + amount, updated_at = now
        Service->>DB: INSERT ledger_entries (DEPOSIT, amount, balance_after, created_at)
        Service->>DB: INSERT idempotency_records (24h retention)
        Service-->>Controller: WalletTransactionResponse
        Controller-->>Client: 200 OK
    end
```

## Notes
- **Transaction boundary:** `WalletService.deposit` executes player status verification, wallet balance credit, immutable ledger append, and idempotency record persistence in a single `@Transactional` ACID transaction. No external calls occur.
- **Lock order:** `players` (`SELECT ... FOR UPDATE`) → `wallets` (`SELECT ... FOR UPDATE`). Locking `players` first ensures consistent global lock ordering with self-exclusion (AC-SE-8) and serializes concurrent identical idempotency keys (AC-WAL-9).
- **Idempotency:** Required `Idempotency-Key` header (8–128 chars), retained for 24 hours. Exact `(DEPOSIT, amount)` replay returns the original `200 OK` response; mismatched operation or amount returns `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`).
