# POST /v1/wallets/me/withdrawals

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

    Client->>RateLimit: POST /v1/wallets/me/withdrawals (Bearer JWT, Idempotency-Key)
    alt Rate limit exceeded
        RateLimit-->>Client: 429 Too Many Requests (RATE_LIMIT_EXCEEDED)
    end
    RateLimit->>JwtFilter: Validate RS256 JWT signature & expiry
    alt Missing, invalid, or expired JWT
        Security-->>Client: 401 Unauthorized (UNAUTHORIZED)
    end
    JwtFilter->>Security: Populate AuthenticatedPlayer principal
    Security->>Controller: withdrawFunds(@AuthenticationPrincipal, Idempotency-Key, @Valid WalletMutationRequest)
    alt Missing/invalid Idempotency-Key or invalid amount (scale > 2 or out of [1.00, 10000.00])
        Controller-->>Client: 400 Bad Request (VALIDATION_ERROR)
    end

    Controller->>Service: withdraw(principal.playerId(), idempotencyKey, amount) [@Transactional]
    Service->>DB: SELECT players FOR UPDATE (lock order step 1)
    alt Player status != ACTIVE
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    end

    Service->>DB: SELECT wallets FOR UPDATE WHERE player_id = playerId (lock order step 2)
    Service->>DB: SELECT idempotency_records WHERE player_id = ? AND key = ? AND not expired (24h)
    alt Existing record with same operation (WITHDRAWAL) and same amount
        Service-->>Controller: Cached WalletTransactionResponse (replay)
        Controller-->>Client: 200 OK
    else Existing record with different operation or amount
        Service-->>Client: 409 Conflict (IDEMPOTENCY_KEY_CONFLICT)
    else No active idempotency record
        alt wallet.balance < amount
            Service-->>Client: 422 Unprocessable Content (INSUFFICIENT_FUNDS)
        else wallet.balance >= amount
            Service->>DB: UPDATE wallets SET balance = balance - amount, updated_at = now (CHECK balance >= 0)
            Service->>DB: INSERT ledger_entries (WITHDRAWAL, amount, balance_after, created_at)
            Service->>DB: INSERT idempotency_records (24h retention)
            Service-->>Controller: WalletTransactionResponse
            Controller-->>Client: 200 OK
        end
    end
```

## Notes
- **Transaction boundary:** `WalletService.withdraw` executes player status verification, balance sufficiency check, wallet debit, immutable ledger append, and idempotency record persistence in a single `@Transactional` ACID transaction. No external calls occur.
- **Lock order:** `players` (`SELECT ... FOR UPDATE`) → `wallets` (`SELECT ... FOR UPDATE`). Serializes concurrent withdrawals so balance never drops below `0.00` (AC-WAL-4) and honors concurrent self-exclusion (AC-SE-8).
- **Idempotency:** Required `Idempotency-Key` header (8–128 chars), retained for 24 hours. Exact `(WITHDRAWAL, amount)` replay returns the original `200 OK` response; mismatched operation or amount returns `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`).
