# GET /v1/wallets/me/transactions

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

    Client->>JwtFilter: GET /v1/wallets/me/transactions?type&from&to&page&pageSize (Bearer JWT)
    JwtFilter->>JwtFilter: Validate RS256 JWT signature & expiry
    alt Missing, invalid, or expired JWT
        Security-->>Client: 401 Unauthorized (UNAUTHORIZED)
    end
    JwtFilter->>Security: Populate AuthenticatedPlayer principal
    Security->>Controller: listMyTransactions(@AuthenticationPrincipal, type, from, to, page, pageSize)
    alt Invalid pagination params or from > to
        Controller-->>Client: 400 Bad Request (VALIDATION_ERROR / INVALID_DATE_RANGE)
    end

    Controller->>Service: listTransactions(principal.playerId(), filter, pageable) [@Transactional(readOnly)]
    Service->>DB: SELECT players.status WHERE id = playerId
    alt Player status == SELF_EXCLUDED
        Service-->>Client: 403 Forbidden (SELF_EXCLUDED)
    else Player status == ACTIVE
        Service->>DB: SELECT ledger_entries WHERE wallet_id = ? [AND type/from/to] ORDER BY created_at DESC, id DESC LIMIT/OFFSET
        DB-->>Service: Page<LedgerEntry>
        Service-->>Controller: TransactionPageResponse (items, page, pageSize, totalItems, totalPages)
        Controller-->>Client: 200 OK
    end
```

## Notes
- **Transaction boundary:** Single `@Transactional(readOnly = true)` query in `WalletService`. No external calls.
- **Lock order:** No write locks acquired (read-only).
- **Idempotency:** Safe, read-only `GET` endpoint. Defaults: `page = 0`, `pageSize = 20` (max `100`).
