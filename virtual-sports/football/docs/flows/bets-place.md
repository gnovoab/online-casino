# POST /v1/bets

- **Status:** Implemented (Slice 1)
- **OpenAPI:** `../../openapi-sportsbook-player.yaml`
- **Architecture:** `../../architecture.md` (§6.4–§6.6, §7.1, ADR-FB-07/09)
- **Auth:** casino player RS256 JWT (`aud=casino-api`, verified locally via cached JWKS; `sub` = playerId)

## Flow

```mermaid
sequenceDiagram
    actor Player
    participant Security as Security + PlayerJwtVerifier
    participant Controller as BetController
    participant Placement as BetPlacementService
    participant DB as Sportsbook PostgreSQL
    participant Wallet as casino ADR-006/ADR-007 REST
    participant Sweeper as WAGER_UNKNOWN sweeper

    Player->>Security: POST /v1/bets (player JWT, Idempotency-Key)
    Security->>Controller: AuthenticatedPlayer(sub)
    Controller->>Placement: place(sub, request, idempotencyKey)
    Placement->>DB: TX1 pre-check lattice + duplicate key/request_hash lookup
    alt Pre-check fails (closed/suspended/expired/quarantined/odds mismatch) or key conflict
        Placement-->>Player: 4xx ProblemDetail (no bet row, no wallet call)
    else New submission accepted for debit
        Placement->>DB: INSERT bets(PENDING_WAGER, placement lease, finalize_deadline)
        DB-->>Placement: committed betId
    end
    Note over Placement,Wallet: Phase 2 wallet debit outside any DB transaction
    Placement->>Wallet: POST /v1/internal/wallets/{playerId}/wagers (Service JWT, wager:{betId})
    alt 403 SELF_EXCLUDED / 422 INSUFFICIENT_FUNDS / terminal pre-commit 503
        Placement->>DB: TX mark FAILED (failure_code/http_status, clear lease)
        Placement-->>Player: persisted mapped error (no OPEN bet)
    else Ambiguous timeout / transient exhausted
        Placement->>DB: TX mark WAGER_UNKNOWN + reconcile_next_at
        Placement-->>Player: 202 Accepted (honest WAGER_UNKNOWN)
        Sweeper->>Wallet: GET /ledger-entries (read-only lookup, never re-POST /wagers)
        Sweeper->>DB: 404 -> FAILED; confirmed late -> REJECTED_REFUND_PENDING + refund outbox
    else 200 OK confirmed debit
        Placement->>DB: TX3 finalize barrier: matches FOR SHARE -> market_selections FOR SHARE -> bets FOR UPDATE
        alt Selection still OPEN, no result, match not quarantined, clock.instant() <= validUntil
            Placement->>DB: PENDING_WAGER -> OPEN; clear placement lease
            Placement-->>Player: 201 Created (status OPEN)
        else TOCTOU closed mid-flight
            Placement->>DB: PENDING_WAGER -> REJECTED_REFUND_PENDING + settlement_outbox REFUND(REJECTED_WAGER)
            Placement-->>Player: 202 Accepted (honest refund-pending)
        end
    end
    Note over Player,Wallet: duplicate same key+payload replays 200 existing state with zero second wallet call; 400/401/404/409/422/429/503 leak-free
```

## Notes
- **Transaction boundary:** three short DB-only transactions (pre-check/insert, guarded status
  updates, finalize barrier); wallet HTTP runs strictly between transactions.
- **Lock order:** `matches` → `market_selections` (`FOR SHARE`) → `bets (FOR UPDATE)` →
  `settlement_outbox`; `lock_timeout = 5000ms`; `55P03`/`40P01` rollback → retryable `503`.
- **Idempotency / external calls:** `UNIQUE(player_id, client_idempotency_key)` + canonical
  request hash; deterministic keys `wager:{betId}` / `refund:{betId}`; sticky ambiguity never
  maps to debited/not-debited; `sub` is the sole player identity and player JWT is never forwarded.
- **Error paths:** `403 SELF_EXCLUDED`, `422 INSUFFICIENT_FUNDS`, `409 IDEMPOTENCY_KEY_CONFLICT`,
  `404` unknown match/market/selection, `429`, `503`, honest `202` intermediate states.
