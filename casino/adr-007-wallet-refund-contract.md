# ADR-007: Wallet `REFUND` Contract for Voids & Rejected-Wager Refunds

- **Status:** Proposed — pending Code Owner sign-off (human gate before implementation)
- **Date:** 2026-12-17
- **Author Role:** Software Architect (`agents/02-design/architect.md`)
- **Work Item:** Prerequisite for football Slice 1 — [#125](https://github.com/gnovoab/ai-task-board/issues/125) (`WI-FB-001`)
- **Supersedes / Extends:** Extends `ADR-006` in [`adr-006-wallet-game-contract.md`](adr-006-wallet-game-contract.md), `ADR-002`/`ADR-003` in [`architecture-phase-1.md`](architecture-phase-1.md), `casino/specs/wallet-game-contract.md`, and [`casino/openapi-internal-wallet.yaml`](openapi-internal-wallet.yaml)
- **Source Context:** [`virtual-sports/football/concept-brief.md`](../virtual-sports/football/concept-brief.md) (§5, §6 Prerequisite, §8 Handoff Notes item 2), [`virtual-sports/football/requirements-phase-1.md`](../virtual-sports/football/requirements-phase-1.md) (§4.2, `REQ-FB-001`, `REQ-FB-002`, `REQ-FB-019`, `REQ-FB-020`, `REQ-FB-021` VOID branch, `REQ-FB-022`), [`specs/wallet-game-contract.md`](specs/wallet-game-contract.md), [`specs/wallet.md`](specs/wallet.md)

---

## 1. Context & Problem Statement

`casino` exposes the ADR-006 internal game-wallet contract: `POST /v1/internal/wallets/{playerId}/wagers`, `POST /v1/internal/wallets/{playerId}/payouts`, and the read-only `GET /v1/internal/wallets/{playerId}/ledger-entries` lookup, backed by the ADR-006 `V3` schema (implementation pending `online-casino#103`: `WAGER`/`PAYOUT` rows, permanent `(wallet_id, external_reference_id, type)` dedup, dual-chain RS256 service auth; only `V1`/`V2` migrations exist in the repository today).

`virtual-sports/football` (Slice 1) introduces two money-return paths that are **not winning payouts**:

1. **Voided selection (`RESULT = VOID`):** A bet whose market settles `VOID` must return the player's stake. `REQ-FB-021` transitions it to `SETTLED_VOID_REFUND_PENDING` and requires a **refund** outbox row, never a payout row.
2. **TOCTOU rejected-wager refund:** A bet whose `/wagers` debit already committed but whose finalize barrier finds the selection suspended/closed/expired (or whose `WAGER_UNKNOWN` reconciliation confirms a late debit after closure) transitions to `REJECTED_REFUND_PENDING` and must return the stake automatically (`REQ-FB-019`, `REQ-FB-020`).

Mapping both to `PAYOUT(stake)` under ADR-006 unchanged is explicitly rejected by the concept brief §5: it would distort player transaction history, GGR/RTP reporting, and `payout_anomaly` telemetry, and would conflate a stake return with a winning credit.

This ADR defines the minimal additive extension the concept brief expects (§6 Prerequisite): a Flyway `V4` migration adding a dedicated refund transaction type to `ledger_entries` with **mutual exclusion against `PAYOUT`** for the same `(wallet_id, external_reference_id)`, and `POST /v1/internal/wallets/{playerId}/refunds` under the existing ADR-006 trust boundary, locking, deduplication, bounds, and operational controls. No implementation code is part of this item; the API Designer extends `casino/openapi-internal-wallet.yaml` separately (`#127`), and backend implementation follows later (`#129`).

### Non-Functional Requirements (NFRs)

| Dimension | Target / Constraint |
| --- | --- |
| **Ledger integrity** | A `(wallet_id, external_reference_id)` may be settled by **either** one `PAYOUT` **or** one `REFUND`, never both. Refunds are credits (`balance` increases by a positive `amount`) capped at `<= priorWager.amount`; a partial refund is accepted with the remainder permanently forfeited (at most one `REFUND` per reference); zero negative balances; permanent DB-level dedup and exclusion. |
| **Consistency & concurrency** | Strictly linearizable per-player/per-wallet balance mutations; global lock order `advisory(identity_hash)` → `players (FOR UPDATE)` → `wallets (FOR UPDATE)` → child tables; PostgreSQL `lock_timeout = 5000ms` (`55P03`/`40P01` → `503`). |
| **Latency** | `p99` internal `REFUND` DB transaction latency < 150 ms; bounded by the same `60%` HikariCP semaphore bulkhead as ADR-006. |
| **Security** | Same ADR-006 dual-chain RS256 service JWT auth (`ROLE_GAME_SERVICE`), exact mutually-exclusive pre-DB `allowedGameIds`, `<= 8 KB` body cap, `Cache-Control: no-store`, RFC 7807 errors, zero PII/JWT leakage. Refund blast radius is bounded: requires a persisted prior `WAGER`, `amount <= priorWager.amount`, at most one refund per reference, mutual exclusion with `PAYOUT`, bounded `SELF_EXCLUDED` window, and per-`serviceId` rate limiting. |
| **Availability & Resilience** | Fail closed on auth/compliance/DB unavailability; separate post-auth per-`serviceId` `REFUND` rate budget (`600 req/min` default, isolated from `WAGER`/`PAYOUT`/`LOOKUP`); `SELF_EXCLUDED` refunds permitted within the existing `48h` settlement window from `wager.createdAt`; replay safe forever via Tier 1/Tier 2 dedup. |
| **Backward compatibility** | Preserves `V3` row-validity semantics: `V4` drops and recreates the ADR-006 `V3` `type` and game-field `CHECK` constraints as additive supersets, so every existing `DEPOSIT`/`WITHDRAWAL`/`WAGER`/`PAYOUT` row remains valid without backfill, and leaves the `V3` partial unique index `uq_ledger_entries_wallet_ext_ref_type` unchanged. Zero breaking changes to Phase 1 player endpoints, `V1`/`V2` data, `DEPOSIT`/`WITHDRAWAL` 24h semantics, or existing ADR-006 request/response shapes (only additive `REFUND` enum values and additive `SETTLEMENT_CONFLICT` error code). `V3` itself lands via `online-casino#103`. |

---

## 2. Decision Summary

| # | Area | Proposed Decision (pending Code Owner sign-off) |
| --- | --- | --- |
| **D1** | Canonical ledger type & `V4` schema | Add one canonical `TransactionType.REFUND` value (not two separate `VOID`/`REFUND` ledger types). Flyway `V4__wallet_refund_contract.sql` adds nullable `refund_reason VARCHAR(24)`, replaces the ADR-006 `V3` `type` and game-field `CHECK` constraints (implementation pending `online-casino#103`) with additive supersets (`DEPOSIT`/`WITHDRAWAL`/`WAGER`/`PAYOUT`/`REFUND`) where the `REFUND` branch requires `refund_reason IS NOT NULL` and `refund_reason IN ('VOID', 'REJECTED_WAGER')`, adds a defensive table `CHECK (refund_reason IS NULL OR refund_reason IN ('VOID', 'REJECTED_WAGER'))`, and leaves the `V3` partial unique index `uq_ledger_entries_wallet_ext_ref_type` unchanged. |
| **D2** | Mutual exclusion vs `PAYOUT` | Enforce at the database with a **new partial unique index** `uq_ledger_entries_wallet_ext_ref_settlement ON ledger_entries (wallet_id, external_reference_id) WHERE external_reference_id IS NOT NULL AND type IN ('PAYOUT', 'REFUND')`. Combined with the preserved ADR-006 `V3` `(wallet_id, external_reference_id, type)` unique index this permits **at most one `PAYOUT` or one `REFUND` per `(wallet_id, external_reference_id)`**. Both `/refunds` and the ADR-006 `/payouts` path check the other settlement type; on a concurrent unique-index violation they deterministically re-resolve after rollback by reading the existing settlement row for `(wallet_id, external_reference_id)` (`type IN ('PAYOUT', 'REFUND')`) and return `409 EXTERNAL_REFERENCE_CONFLICT` when it has the same `type` or `409 SETTLEMENT_CONFLICT` when it is the other settlement type. |
| **D3** | Refunds endpoint contract | Expose `POST /v1/internal/wallets/{playerId}/refunds` under the existing ADR-006 `@Order(1)` dual-chain RS256 Service JWT auth, pre-DB `allowedGameIds`, `players` → `wallets` lock order, two-tier dedup (Tier 1 24h `idempotency_records` → Tier 2 permanent `ledger_entries`), `amount >= 0.01` and `<= priorWager.amount`, `gameId` matching the prior `WAGER`, and `ACTIVE` **or** `SELF_EXCLUDED` allowed (with the existing `48h` settlement window from `wager.createdAt` applied when `SELF_EXCLUDED`). Returns the existing `WalletTransactionResponse` with `type = REFUND`. Partial refunds (`amount < priorWager.amount`) are accepted; the remainder is permanently forfeited (no second `REFUND` for the same reference in v1; multi-leg/partial cashout out of scope), and callers (football `REQ-FB-019`/`REQ-FB-021`) always send the full stake. |
| **D4** | Refund reason handling | Require `reason ∈ {VOID, REJECTED_WAGER}` in the request body. Persist it on the `REFUND` ledger row (`refund_reason`, DB-`CHECK`ed: non-null and `IN ('VOID', 'REJECTED_WAGER')` for `REFUND`, plus the defensive `refund_reason IS NULL OR refund_reason IN ('VOID', 'REJECTED_WAGER')` table check), include it in the canonical request hash, and add `refundReason` to the structured audit allowlist. Reason is **internal metadata**: not exposed in the response body or public player transaction history in this ADR (additive future option only). |
| **D5** | Idempotency key convention | Same required-header regex `^[\x21-\x7E]{8,128}$`; caller convention `refund:{betId}` (Sportsbook uses the same `refund:{betId}` for both VOID and rejected-wager refunds because each `(betId)` settles at most once). Reusing an active key with a different `(type, amount, gameId, externalReferenceId, reason)` → `409 IDEMPOTENCY_KEY_CONFLICT`; different `(amount, gameId, reason)` for the same existing refund → `409 EXTERNAL_REFERENCE_CONFLICT`. |
| **D6** | Rate limiting | Dedicated post-auth per-`serviceId` `REFUND` budget of `600 req/min` (new config key `casino.security.internal-services.refund-rate-limit-per-minute`, default `600`), **separate** from `WAGER`, `PAYOUT`, and `LOOKUP` so FT-fan-out refunds cannot starve payout settlement (and vice versa). `/refunds` stays excluded from per-IP `RateLimitFilter`. |
| **D7** | Error taxonomy | Additive RFC 7807 error codes: `409 SETTLEMENT_CONFLICT` (reference already settled by the other type), `422 REFUND_EXCEEDS_WAGER` (`amount > priorWager.amount`), `422 REFUND_WINDOW_EXPIRED` (`SELF_EXCLUDED` beyond the settlement window). Reuse `400 VALIDATION_ERROR`, `401 UNAUTHORIZED`, `403 FORBIDDEN`/`GAME_ACCESS_DENIED`, `404 PLAYER_NOT_FOUND`, `409 IDEMPOTENCY_KEY_CONFLICT`/`EXTERNAL_REFERENCE_CONFLICT`/`GAME_MISMATCH`, `413 PAYLOAD_TOO_LARGE`, `422 WAGER_NOT_FOUND`, `429 RATE_LIMIT_EXCEEDED`, `503 SERVICE_UNAVAILABLE`. |
| **D8** | Ledger semantics & reporting | `REFUND` is a positive-amount credit (`amount > 0`, balance increases) representing a stake return, never a winning `PAYOUT`. Reports must partition `PAYOUT` (wins) from `REFUND` (stake returns); `REFUND` rows are excluded from win/payout-anomaly/high-multiplier metrics and GGR/RTP payout totals. Player transaction history (`GET /v1/wallets/me/transactions`) exposes `type = REFUND` with `gameId`/`externalReferenceId` populated and supports `?type=REFUND`. |
| **D9** | Operational/compliance bounds | Inherit ADR-006 in full: `60%` HikariCP semaphore bulkhead, `5s` `lock_timeout` → retryable `503`, `<= 8 KB` body cap, `Cache-Control: no-store`, no CORS, `X-Correlation-Id` validation, RFC 7807 errors, `< 20h` sweeper auto-retry halt + `1h` `WARN` alerting on the caller side, zero PII/JWT logging, audit allowlist extended only with `refundReason`, bounded-cardinality Micrometer tags (`operation=REFUND` and a `refund_anomaly` counter). |
| **D10** | Reconciliation lookup scope | `GET /v1/internal/wallets/{playerId}/ledger-entries` remains restricted to `type ∈ {WAGER, PAYOUT}` in this ADR. Callers reconcile an ambiguous refund by replaying `POST /refunds` with the same `refund:{betId}` key and payload (Tier 1/Tier 2 return the original receipt). Extending lookup to `REFUND` is a possible additive follow-up, not part of this prerequisite. |

---

## 3. Detailed Architectural Decisions & Trade-Offs

### 3.1 Decision D1 & D2 — Canonical `REFUND` Type, Flyway `V4` Schema & Mutual Exclusion vs `PAYOUT`

#### Decision

Use **one canonical ledger transaction type `REFUND`** rather than two distinct ledger types (`VOID` and `REFUND`). Both football money-return paths—voided-selection stake return and TOCTOU rejected-wager return—have identical money semantics (credit the stake back, capped at the original `WAGER`, mutually exclusive with `PAYOUT`); they differ only in caller context, which is recorded as the explicit `reason` (`VOID` | `REJECTED_WAGER`, D4) on the `REFUND` row. The endpoint is `/refunds`, and a single type keeps transaction-history mapping, reporting, error handling, and tests uniform.

#### Schema Design (`V4__wallet_refund_contract.sql`)

```sql
-- V4__wallet_refund_contract.sql
-- ADR-007: Dedicated REFUND ledger transaction type for VOID / rejected-wager refunds.
-- Additive extension of the ADR-006 V3 schema (implementation pending online-casino#103);
-- assumes V3 has been applied (Flyway order).
-- Preserves V2 behavior for DEPOSIT/WITHDRAWAL and ADR-006 V3 semantics for WAGER/PAYOUT.

ALTER TABLE ledger_entries
    ADD COLUMN refund_reason VARCHAR(24);

-- Replace the ADR-006 V3 type CHECK with an additive superset adding REFUND.
ALTER TABLE ledger_entries
    DROP CONSTRAINT ledger_entries_type_check;

ALTER TABLE ledger_entries
    ADD CONSTRAINT ledger_entries_type_check
        CHECK (type IN ('DEPOSIT', 'WITHDRAWAL', 'WAGER', 'PAYOUT', 'REFUND'));

-- Replace the ADR-006 V3 game-fields CHECK with an additive superset:
-- existing DEPOSIT/WITHDRAWAL/WAGER/PAYOUT rules unchanged; REFUND mirrors WAGER/PAYOUT
-- reference fields and requires a non-null refund_reason from the closed enum.
-- PostgreSQL CHECK passes when the expression evaluates to NULL, so the REFUND branch
-- needs an explicit refund_reason IS NOT NULL guard before the IN test.
ALTER TABLE ledger_entries
    DROP CONSTRAINT ledger_entries_game_fields_check;

ALTER TABLE ledger_entries
    ADD CONSTRAINT ledger_entries_game_fields_check
        CHECK (
            (type IN ('DEPOSIT', 'WITHDRAWAL')
                AND external_reference_id IS NULL
                AND game_id IS NULL
                AND refund_reason IS NULL)
            OR
            (type IN ('WAGER', 'PAYOUT')
                AND external_reference_id IS NOT NULL
                AND LENGTH(TRIM(external_reference_id)) >= 1
                AND game_id IS NOT NULL
                AND LENGTH(TRIM(game_id)) >= 1
                AND refund_reason IS NULL)
            OR
            (type = 'REFUND'
                AND external_reference_id IS NOT NULL
                AND LENGTH(TRIM(external_reference_id)) >= 1
                AND game_id IS NOT NULL
                AND LENGTH(TRIM(game_id)) >= 1
                AND refund_reason IS NOT NULL
                AND refund_reason IN ('VOID', 'REJECTED_WAGER'))
        );

-- Defensive table-level guard independent of the type branches: a NULL refund_reason
-- is allowed (for non-REFUND rows), but any non-NULL value must be in the closed enum.
-- This CHECK is NULL-passing like any SQL CHECK; combined with the explicit
-- IS NOT NULL guard above, every REFUND row is forced to a non-null valid enum value.
ALTER TABLE ledger_entries
    ADD CONSTRAINT ledger_entries_refund_reason_check
        CHECK (refund_reason IS NULL OR refund_reason IN ('VOID', 'REJECTED_WAGER'));

-- Mutual exclusion: at most ONE settlement credit among PAYOUT / REFUND per (wallet_id, external_reference_id).
-- Existing ADR-006 V3 index uq_ledger_entries_wallet_ext_ref_type (wallet_id, external_reference_id, type)
-- remains unchanged and separately guarantees at most one row per (wallet_id, external_reference_id, type);
-- together the two unique indexes permit at most one PAYOUT OR one REFUND for a reference.
-- Because these unique indexes overlap, application unique-violation handling must NOT map by
-- constraint name: after rollback, read the existing settlement row for (wallet_id,
-- external_reference_id) with type IN ('PAYOUT', 'REFUND'); same type as the attempted insert ->
-- 409 EXTERNAL_REFERENCE_CONFLICT; other settlement type -> 409 SETTLEMENT_CONFLICT.
CREATE UNIQUE INDEX uq_ledger_entries_wallet_ext_ref_settlement
    ON ledger_entries (wallet_id, external_reference_id)
    WHERE external_reference_id IS NOT NULL
      AND type IN ('PAYOUT', 'REFUND');
```

**Backward compatibility, rollout & DB privilege notes:**

- All existing rows (`DEPOSIT`/`WITHDRAWAL`, and once `V3` lands its `WAGER`/`PAYOUT` rows) have `refund_reason = NULL` after the additive `ADD COLUMN`, and satisfy the replaced `CHECK` constraints and the defensive `refund_reason` check with zero data backfill. The `V3` partial unique index `uq_ledger_entries_wallet_ext_ref_type` is not dropped or modified; `DEPOSIT`/`WITHDRAWAL` 24h expired-key reuse semantics remain untouched.
- `V4` depends on the ADR-006 `V3` schema being present (ADR-006 Slice `S0-A` implementation, pending `online-casino#103`; only `V1`/`V2` exist in the repository today). Flyway version ordering guarantees this; the backend implementation lane (`#129`) must not author `V4` before the `V3` migration lands and must verify `V3`'s actual constraint/index/column names (`ledger_entries_type_check`, `ledger_entries_game_fields_check`, `uq_ledger_entries_wallet_ext_ref_type`, `external_reference_id`, `game_id`) match `V4`'s `DROP CONSTRAINT` and references (see Q1).
- **Production rollout note:** matching ADR-006's note for `V3`, on a high-volume pre-existing database `CREATE UNIQUE INDEX CONCURRENTLY` should move to a non-transactional Flyway migration. Current pre-launch databases are empty/small, so running inside `V4` is atomic and fast.
- **Runtime least privilege (`TM-L4` inherited):** deployed runtime role remains `SELECT, INSERT, UPDATE` only on runtime tables—no `ALTER`/`DROP`/`CREATE` and no `UPDATE`/`DELETE` on append-only `ledger_entries`.
- **DB-level final safety nets:** `ledger_entries_game_fields_check` REFUND branch (`refund_reason IS NOT NULL AND refund_reason IN ('VOID', 'REJECTED_WAGER')`) plus the defensive `ledger_entries_refund_reason_check` (no `REFUND` row without a valid reason; SQL `CHECK` NULL semantics explicitly handled by the `IS NOT NULL` guard), `uq_ledger_entries_wallet_ext_ref_type` (no second `REFUND` for the same reference → no partial/multiple refunds in this contract), `uq_ledger_entries_wallet_ext_ref_settlement` (no `PAYOUT` + `REFUND` mix), `CHECK (amount > 0)`, `CHECK (balance >= 0)`, and the unmodified `PLAY` currency constraint. Because the two unique indexes overlap, a duplicate settlement insert can violate either; mapping is **not** by constraint name but deterministic after rollback: read the existing settlement row for `(wallet_id, external_reference_id)` with `type IN ('PAYOUT', 'REFUND')`; same `type` as the attempted insert → `409 EXTERNAL_REFERENCE_CONFLICT`; other settlement type → `409 SETTLEMENT_CONFLICT` (never `500`).

#### Alternatives Considered & Rejected

| Alternative | Pros | Cons / Why Rejected |
| --- | --- | --- |
| **Two separate ledger types `VOID` and `REFUND`** | Explicit type name distinguishes voided selections from TOCTOU rejections. | Duplicates one money semantic across enum values, request-hash branches, reporting buckets, history filters, and tests; the distinction is caller context, not ledger movement, and is already captured precisely by `refund_reason`. The concept brief states a single `VOID`/`REFUND` type ("`VOID` (or `REFUND`)"). |
| **Mutual exclusion only in application code** | No new index; fewer migration DDL statements. | Two concurrent requests (`/payouts` and `/refunds` for the same reference) could each pass their read check and produce both a winning payout and a refund. A `CHECK` cannot reference another row; the partial unique index is the simplest PostgreSQL-native guarantee. |
| **`EXCLUDE USING gist` constraint / trigger** | PostgreSQL exclusion constraint can express richer predicates. | Requires the `btree_gist` extension and more DDL/operational complexity than a partial unique index for an equality-only predicate. Rejected as heavier than necessary. |
| **Single combined `SETTLEMENT` credit type** | One row type for payouts and refunds. | Directly violates the concept brief requirement that voids/refunds never masquerade as winning `PAYOUT`s and would distort history and GGR/RTP reporting. |

---

### 3.2 Decision D3, D4, D5 & D6 — `POST /v1/internal/wallets/{playerId}/refunds` Contract

#### Decision

Expose one write primitive: `POST /v1/internal/wallets/{playerId}/refunds` (atomic stake-return credit). It reuses the ADR-006 trust boundary, lock ordering, two-tier permanent dedup, bounds style, and operational guardrails, adding only the refund-specific semantics below.

#### Trust Boundary, Auth & Pre-DB Guards

- Runs on the **existing `@Order(1)` `/v1/internal/**` `SecurityFilterChain`** (CORS disabled, CSRF disabled, stateless, `anonymous` disabled, `ROLE_GAME_SERVICE`, `Cache-Control: no-store` on every response, `enabled=false` → `denyAll()`). No new security chain and no new key type: per-service RS256 Service JWTs with the ADR-006 claims/header checks (`aud=casino-wallet-internal`, `iss=sub`, `kid`, `jti`, 300s max TTL, 30s skew) apply identically. Player JWTs (`aud=casino-api`) are always rejected with `401 UNAUTHORIZED`.
- **Pre-DB authorization (`TM-H2` inherited):** `principal.isGameAllowed(request.gameId())` executes **strictly before any DB query or lock** → `403 GAME_ACCESS_DENIED`. Unauthorized `gameId`s never reveal player or round existence.
- **Pre-DB input validation (`TM-M4` inherited, no silent `.trim()`):**
  - `{playerId}` path UUID; malformed → `400 VALIDATION_ERROR`.
  - Required header `Idempotency-Key` matching `^[\x21-\x7E]{8,128}$`; missing/malformed → `400 VALIDATION_ERROR`. Caller convention: `refund:{betId}` (Sportsbook uses the same `refund:{betId}` for VOID and rejected-wager refunds because a given `betId`/`externalReferenceId` can transition to at most one refund). Must be distinct from the round's `wager:{betId}` and `payout:{betId}` keys; accidentally reusing an active key returns `409 IDEMPOTENCY_KEY_CONFLICT`.
  - Optional `X-Correlation-Id` matching `^[A-Za-z0-9._-]{1,128}$`; invalid/missing silently replaced with a generated UUID (never `400`), echoed on the response.
  - `<= 8 KB` (`8192` bytes) request body cap enforced before JSON deserialization → `413 PAYLOAD_TOO_LARGE` (`Cache-Control: no-store`).
  - `amount`: `BigDecimal`, `@NotNull`, fixed sanity checks only — scale `<= 2`, `>= 0.01`, `@Digits(integer = 17, fraction = 2)` (fits `NUMERIC(19, 2)`). The mutable current global wager cap `casino.wallet.max-wager-amount` is **not** applied pre-DB: if an operator later lowers the global cap, a refund for a previously accepted larger wager must still succeed. The prior-`WAGER` amount cap is authoritative: `amount <= priorWager.amount` is enforced under lock after the prior-`WAGER` lookup (`422 REFUND_EXCEEDS_WAGER`). Per-service `maxWagerAmount` is likewise **not** re-applied at refund time.
  - `externalReferenceId`: `@NotNull`, `^[A-Za-z0-9._:/-]{1,128}$`.
  - `gameId`: `@NotNull`, `^[a-z0-9][a-z0-9-]{0,63}$`, present in `principal.allowedGameIds()`.
  - `reason`: `@NotNull`, enum **`VOID` | `REJECTED_WAGER`** (strict; unknown/missing/lowercase variants → `400 VALIDATION_ERROR`).
- **Rate limit (D6):** post-auth per-`serviceId` fixed-window **`REFUND` budget of `600 req/min` default**, configured via new `casino.security.internal-services.refund-rate-limit-per-minute: 600` (fail-fast validated positive, matching the ADR-006 rate-limit config style). It is **separate** from the `WAGER`, `PAYOUT`, and `LOOKUP` `600 req/min` budgets and from `GET /.well-known/jwks.json`'s per-IP limit. Exceeding it returns `429 RATE_LIMIT_EXCEEDED` with `Retry-After`, `RateLimit-Limit`, `RateLimit-Remaining`, `RateLimit-Reset`. `/v1/internal/wallets/**` remains excluded from per-IP `RateLimitFilter` (shared internal pod IPs).
- **Bulkhead & DB resilience:** same Resilience4j semaphore bulkhead capped at `60%` of HikariCP `maximum-pool-size` and PostgreSQL session `lock_timeout = 5000ms`; bulkhead exhaustion, `55P03`, `40P01`, or DB unavailability roll back cleanly (no ledger row, no idempotency tombstone) and map to retryable `503 SERVICE_UNAVAILABLE`.

#### Request & Response Shapes

**Request headers:** `Authorization: Bearer <service-jwt>` (required), `Idempotency-Key` (required), `X-Correlation-Id` (optional).

**Request body (`InternalRefundRequest` record, `additionalProperties: false`, `<= 8192` bytes):**

| Field | Type | Required | Rules / Constraints |
| --- | --- | --- | --- |
| `amount` | Decimal (`BigDecimal`) | Yes | Scale `<= 2`; `>= 0.01`; fixed sanity precision (`@Digits(integer = 17, fraction = 2)`); no pre-DB global wager ceiling and no per-service `maxWagerAmount` re-application; authoritative bound under lock is `<= priorWager.amount` else `422 REFUND_EXCEEDS_WAGER`. A partial amount is accepted with the remainder permanently forfeited (no second refund in v1). |
| `gameId` | String | Yes | `^[a-z0-9][a-z0-9-]{0,63}$`; must be in the calling service's exact `allowedGameIds` (pre-DB `403 GAME_ACCESS_DENIED`) and must equal the prior `WAGER`'s `gameId` (`409 GAME_MISMATCH`). |
| `externalReferenceId` | String | Yes | `^[A-Za-z0-9._:/-]{1,128}$`; must match an existing settled `WAGER` for this wallet; permanently unique per `(walletId, externalReferenceId, REFUND)` and mutually exclusive with `PAYOUT`. |
| `reason` | Enum String | Yes | Exactly `VOID` or `REJECTED_WAGER` (overflow `400 VALIDATION_ERROR`). Recorded as `refund_reason` on the ledger row, included in the request hash, and emitted in the audit log; internal-only (not returned in the response body). |

**Response body (`200 OK`, existing `WalletTransactionResponse` record, `Cache-Control: no-store`):** existing fields `transactionId`, `walletId`, `type` (now `WAGER | PAYOUT | REFUND` for internal game entries), `amount`, `balanceAfter`, `createdAt`, `externalReferenceId`, `gameId`. No new response field is added for `reason` (D4); the original receipt is reconstructed identically from `idempotency_records` (Tier 1) or from the persisted `REFUND` `LedgerEntry` (Tier 2). Response headers: `Cache-Control: no-store`, `X-Correlation-Id`, `RateLimit-*`.

#### Request Hash Extension (Two-Tier Dedup)

- `DEPOSIT` / `WITHDRAWAL` (unchanged): `SHA-256(type + "|" + amount.scale2)`
- `WAGER` / `PAYOUT` (unchanged): `SHA-256(type + "|" + amount.scale2 + "|" + gameId + "|" + externalReferenceId)`
- **`REFUND` (new):** `SHA-256("REFUND" + "|" + amount.scale2 + "|" + gameId + "|" + externalReferenceId + "|" + reason)`

#### Processing Semantics (Strict Evaluation Order; Single ACID Transaction)

Executed only after auth, rate limit, pre-DB validation, pre-DB `allowedGameIds`, body cap, and bulkhead acquisition:

1. **Lock acquisition (global order):** `SELECT ... FROM players WHERE id = ? FOR UPDATE` **first** (`404 PLAYER_NOT_FOUND` if absent) → `SELECT ... FROM wallets WHERE player_id = ? FOR UPDATE` **second** (ADR-002 lock order, matching `WAGER`, `PAYOUT`, `DEPOSIT`, `WITHDRAWAL`, and self-exclusion). No pre-lock JPA entity loads.
2. **Tier 1 — non-expired `idempotency_records` lookup (`<= 24h`):**
   - Must be **first**. If found and `expires_at > now`: different `requestHash` → `409 IDEMPOTENCY_KEY_CONFLICT`; matching hash → return stored `200 OK` receipt with zero DB writes.
3. **Tier 2 — permanent `ledger_entries` lookup** by `(wallet_id, externalReferenceId, type = REFUND)` via `uq_ledger_entries_wallet_ext_ref_type`:
   - If found: compare `amount.scale2`, `gameId`, and persisted `refundReason` with the request. Mismatch → `409 EXTERNAL_REFERENCE_CONFLICT`; exact match → reconstruct and return `WalletTransactionResponse.fromLedgerEntry(existingEntry)` (`200 OK`, original `transactionId`/`balanceAfter`/`createdAt`, zero mutation, metric `replaySource=permanent_ledger`). This replay succeeds regardless of current `player.status` or elapsed settlement window (even after `> 24h` purge or `> 48h`).
4. **Mutual-exclusion check vs `PAYOUT`:** look up `(wallet_id, externalReferenceId, type = PAYOUT)` via `uq_ledger_entries_wallet_ext_ref_type` (or the settlement index). If present → `409 SETTLEMENT_CONFLICT` (the reference is already settled by a winning payout; no refund is allowed). Emit `refund_anomaly` metric (`reason=settlement_conflict`) and roll back.
5. **Player status allowlist (exhaustive Java 21 `switch (player.getStatus())` over `{ACTIVE, SELF_EXCLUDED}`):** both are permitted for refunds; any future non-eligible status fails closed with `403 FORBIDDEN` (`clearRefreshCookie = false`). Never mutate `player.status`.
6. **Prior-`WAGER` invariant:** look up `(wallet_id, externalReferenceId, type = WAGER)`:
   - Absent → `422 WAGER_NOT_FOUND` (+ anomaly metric); a refund is never unbacked.
   - Present but `!wagerEntry.gameId.equals(gameId)` → `409 GAME_MISMATCH` (+ anomaly metric); reached only after pre-DB `allowedGameIds` already authorized `gameId`.
7. **Refund cap (authoritative):** require `amount.scale2 <= wagerEntry.amount.scale2`; otherwise `422 REFUND_EXCEEDS_WAGER` (+ anomaly metric). This prior-`WAGER` check is the authoritative upper bound (no mutable global wager cap is applied pre-DB). Partial refunds smaller than the wager are accepted by the cap (`amount <= priorWager.amount`), but the **remainder is permanently forfeited**: at most one `REFUND` row exists per reference (D2/`uq_ledger_entries_wallet_ext_ref_type`), so there is no second refund in v1 and multi-leg/partial cashout is out of scope. Caller expectation: football (`REQ-FB-019`, `REQ-FB-021`) always sends the full stake, and any partial caller accepts the stranded remainder.
8. **Bounded `SELF_EXCLUDED` settlement window:** if `player.status == SELF_EXCLUDED`, measure elapsed time from `wagerEntry.createdAt` using the injected `Clock` against the existing ADR-006 property `casino.wallet.self-excluded-payout-window-hours` (default **`48` hours**; same key, no divergent second knob). If `now.isAfter(wagerEntry.createdAt.plus(Duration.ofHours(windowHours)))` → `422 REFUND_WINDOW_EXPIRED` (+ anomaly metric). `ACTIVE` refunds have no elapsed-time window (consistent with `PAYOUT` for `ACTIVE` players and with the concept brief's "permitted for `SELF_EXCLUDED` within the bounded settlement window").
9. **Atomic commit:** increment `wallet.balance` by `amount` and update `wallet.updatedAt` (`applyCredit` path, enforcing `balance >= 0` untouched as a credit; `CHECK (amount > 0)` preserved), append immutable `LedgerEntry` (`type = REFUND`, `amount`, `balanceAfter`, `externalReferenceId`, `gameId`, `refundReason = reason`, `idempotencyKey`, `createdAt = clock.instant()`), insert/renew `idempotency_records` in place (`expires_at = now + 24h`, request hash per above), commit, and return `200 OK` (`Cache-Control: no-store`).
10. **DB final safety net (deterministic unique-violation re-resolution):** the two unique indexes overlap, so a duplicate settlement insert can violate either `uq_ledger_entries_wallet_ext_ref_type` or `uq_ledger_entries_wallet_ext_ref_settlement`; do **not** map by constraint name. After rollback, read the existing settlement row for `(wallet_id, external_reference_id)` with `type IN ('PAYOUT', 'REFUND')` (lock-free read in a fresh transaction): if the existing row has the same `type` as the attempted insert (`REFUND` duplicate race) → `409 EXTERNAL_REFERENCE_CONFLICT`; if the existing row is the other settlement type (`PAYOUT`) → `409 SETTLEMENT_CONFLICT`. Neither may surface as `500`. Idempotent same-key replays are handled earlier at Tier 1/Tier 2 (returning `200 OK`) and remain distinct from this unique-violation path.

#### Impact on Existing ADR-006 `PAYOUT` Path (Additive)

`ADR-006` `PAYOUT` already requires a prior `WAGER` and is unique per `(wallet_id, external_reference_id, PAYOUT)`. Because a `REFUND` may now settle a reference first, the new-payout path (after Tier 1/Tier 2 `PAYOUT` replay checks, before/with its prior-`WAGER` validation) must additionally verify that no `REFUND` row exists for `(wallet_id, externalReferenceId)`; if one does, reject with `409 SETTLEMENT_CONFLICT`. The new partial unique index `uq_ledger_entries_wallet_ext_ref_settlement` is the database final safety net; because it overlaps the existing `(wallet_id, external_reference_id, type)` unique index, a concurrent `/payouts` unique violation must use the same deterministic re-resolution: after rollback, read the existing settlement row for `(wallet_id, external_reference_id)` with `type IN ('PAYOUT', 'REFUND')`; same type (`PAYOUT`) → `409 EXTERNAL_REFERENCE_CONFLICT`; other settlement type (`REFUND`) → `409 SETTLEMENT_CONFLICT` (never `500`). Existing `/payouts` idempotent same-key replay (Tier 1/Tier 2) remains unchanged. No change to `WAGER`, lookup, `DEPOSIT`, `WITHDRAWAL`, or self-exclusion paths.

#### Sequence Diagram

```mermaid
sequenceDiagram
    participant S as Sportsbook (virtual-football)
    participant F as InternalServiceJwtAuthFilter
    participant C as InternalWalletController / WalletService
    participant WS as WalletTransactionService
    participant DB as PostgreSQL

    S->>F: POST /v1/internal/wallets/{playerId}/refunds<br/>Authorization: Bearer <service-jwt><br/>Idempotency-Key: refund:{betId}<br/>{amount, gameId, externalReferenceId, reason}
    F->>F: ADR-006 pre-parse guard (<=4096B), strict JSON, RS256+kid, aud, iss=sub, exp/iat/nbf, jti
    alt Invalid service JWT
        F-->>S: 401 UNAUTHORIZED (Cache-Control: no-store)
    else Authenticated ROLE_GAME_SERVICE
        F->>C: Pre-DB: allowedGameIds, regex/payload validation, <=8KB cap, REFUND rate limit (600/m), bulkhead (60%)
        alt Disallowed gameId / Rate limited / Bulkhead full
            C-->>S: 403 GAME_ACCESS_DENIED / 429 RATE_LIMIT_EXCEEDED / 503 SERVICE_UNAVAILABLE
        else Permitted (pre-DB checks passed)
            C->>WS: refund(playerId, idempotencyKey, amount, extRef, gameId, reason)
            WS->>DB: BEGIN TX (lock_timeout=5000ms)
            WS->>DB: SELECT * FROM players WHERE id = ? FOR UPDATE
            alt Player not found
                WS-->>S: 404 PLAYER_NOT_FOUND
            else Player locked
                WS->>DB: SELECT * FROM wallets WHERE player_id = ? FOR UPDATE
                WS->>DB: Tier 1: SELECT idempotency_records WHERE expires_at > now
                alt Tier 1 hit & hash matches
                    WS->>DB: COMMIT
                    WS-->>S: 200 OK (cached original receipt)
                else Tier 1 hit & hash differs
                    WS->>DB: ROLLBACK
                    WS-->>S: 409 IDEMPOTENCY_KEY_CONFLICT
                else Tier 1 miss/expired
                    WS->>DB: Tier 2: SELECT ledger_entries WHERE (wallet_id, extRef, type='REFUND')
                    alt Tier 2 hit & (amount, gameId, reason) matches (>24h safe replay)
                        WS->>DB: COMMIT
                        WS-->>S: 200 OK (reconstructed from LedgerEntry)
                    else Tier 2 hit & mismatch
                        WS->>DB: ROLLBACK
                        WS-->>S: 409 EXTERNAL_REFERENCE_CONFLICT
                    else New REFUND
                        WS->>DB: Check no PAYOUT for (wallet_id, extRef)
                        alt PAYOUT already exists
                            WS->>DB: ROLLBACK
                            WS-->>S: 409 SETTLEMENT_CONFLICT
                        else No settlement conflict
                            WS->>DB: Verify player.status IN (ACTIVE, SELF_EXCLUDED)
                            WS->>DB: SELECT ledger_entries WHERE (wallet_id, extRef, type='WAGER')
                            alt No prior WAGER
                                WS->>DB: ROLLBACK
                                WS-->>S: 422 WAGER_NOT_FOUND
                            else Prior WAGER gameId mismatch
                                WS->>DB: ROLLBACK
                                WS-->>S: 409 GAME_MISMATCH
                            else amount > priorWager.amount
                                WS->>DB: ROLLBACK
                                WS-->>S: 422 REFUND_EXCEEDS_WAGER
                            else SELF_EXCLUDED && now > wager.createdAt + 48h
                                WS->>DB: ROLLBACK
                                WS-->>S: 422 REFUND_WINDOW_EXPIRED
                            else Eligible
                                WS->>DB: UPDATE wallets SET balance = balance + amount
                                WS->>DB: INSERT ledger_entries (type=REFUND, extRef, gameId, refundReason)
                                WS->>DB: UPSERT/RENEW idempotency_records (24h)
                                WS->>DB: COMMIT (unique indexes are DB final safety nets)
                                WS-->>S: 200 OK (WalletTransactionResponse type=REFUND, no-store)
                            end
                        end
                    end
                end
            end
        end
    end
```

#### Alternatives Considered & Rejected

| Alternative | Pros | Cons / Why Rejected |
| --- | --- | --- |
| **Share the `PAYOUT` 600 req/min budget for `/refunds`** | One fewer config key and rate-limit bucket. | A football `VOID` fan-out or a burst of compensating refunds could exhaust the `PAYOUT` budget and delay legitimate winning settlements (or vice versa), reopening the exact starvation risk ADR-006 D6 split `WAGER`/`PAYOUT`/`LOOKUP` to eliminate. Dedicated `REFUND` budget is consistent with the per-operation isolation contract and additive (`600 req/min` default). |
| **New per-service `maxRefundAmount` cap** | Extra per-service tightening. | Redundant: a refund is already capped by `priorWager.amount` (which was itself bounded by global/per-service wager caps at debit time). Adds config surface without changing the blast radius. |
| **New settlement-window config key for refunds** | Could tune refunds independently of payouts. | Two windows for the same "mid-round self-exclusion settlement" concern could diverge and confuse ops/tests. Reusing `casino.wallet.self-excluded-payout-window-hours` (48h default from `wager.createdAt`) preserves ADR-006's bounded-window invariant and the `< 20h` dispatcher halt buffer. |
| **Derive `reason` from `Idempotency-Key` prefix instead of a request field** | Smaller body. | Fragile parsing of caller-chosen strings; replay/audit/reporting need an explicit closed enum persisted with the ledger row. Explicit required `reason` is simple and validated. |
| **Let a `PAYOUT` follow a `REFUND` (compensating net)** | Could model result corrections. | Violates mutual exclusion and is out of scope for v1 (result corrections/clawbacks deferred, `REQ-FB-111`). A reference settles exactly once. |
| **Allow multiple partial `REFUND`s per reference** | Flexible partial stake returns. | Out of v1 scope (partial cashout/progressive payouts deferred, `REQ-FB-108`); single `REFUND` per `(wallet_id, external_reference_id)` keeps reconciliation 1:1 with a bet and matches the brief's stated cap-only surface. Consequence accepted explicitly in D3: a caller may send `amount <= priorWager.amount`, but any partial amount below the full stake permanently strands the remainder (no second refund in v1); football callers (`REQ-FB-019`/`REQ-FB-021`) always send the full stake. |

---

### 3.3 Decision D7 — Contract Summary & Standardized Error Matrix

#### Endpoints (ADR-006 table extended)

| Method & Path | Auth | Caching & Rate Limit | Purpose |
| --- | --- | --- | --- |
| `POST /v1/internal/wallets/{playerId}/refunds` **(new)** | `ROLE_GAME_SERVICE` RS256 JWT | `Cache-Control: no-store`, `600 req/min` per `serviceId` under dedicated `REFUND` budget, bulkhead `60%` DB pool, `<= 8 KB` body | Credit a capped stake-return `REFUND` (`amount <= priorWager.amount`); prior `WAGER` required; `ACTIVE` or `SELF_EXCLUDED` within `48h` window; mutually exclusive with `PAYOUT`. |
| Existing `POST /wagers`, `POST /payouts`, `GET /ledger-entries`, `GET /.well-known/jwks.json` | Unchanged | Unchanged (except `/payouts` now also documents `409 SETTLEMENT_CONFLICT` when a `REFUND` exists for the reference) | ADR-006 unchanged; `/payouts` gains the additive mutual-exclusion conflict check. |

#### Strict Validation Rules (no silent `.trim()`)

- `Idempotency-Key`: `^[\x21-\x7E]{8,128}$`; caller convention `refund:{betId}`; distinct from `wager:{betId}` / `payout:{betId}`; missing/malformed → `400 VALIDATION_ERROR`.
- `X-Correlation-Id`: optional `^[A-Za-z0-9._-]{1,128}$`; invalid/missing replaced with UUID, never `400`.
- `amount`: `BigDecimal`, `@NotNull`, `@Digits(integer = 17, fraction = 2)` (scale `<= 2`), `>= 0.01`; **no** pre-DB global `casino.wallet.max-wager-amount` cap and no per-service `maxWagerAmount` re-application (a lowered mutable cap must not break refunds of previously accepted wagers). Authoritative bound under lock after the prior-`WAGER` lookup: `<= priorWager.amount` (`422 REFUND_EXCEEDS_WAGER`).
- `externalReferenceId`: `@NotNull`, `^[A-Za-z0-9._:/-]{1,128}$`.
- `gameId`: `@NotNull`, `^[a-z0-9][a-z0-9-]{0,63}$`, in `principal.allowedGameIds()` pre-DB (`403 GAME_ACCESS_DENIED`), equals prior `WAGER`'s `gameId` (`409 GAME_MISMATCH`).
- `reason`: `@NotNull`, exactly `VOID` or `REJECTED_WAGER` (`400 VALIDATION_ERROR` otherwise).

#### RFC 7807 Error Code Matrix (ADR-006 taxonomy + additive rows marked **new**)

| HTTP Status | `errorCode` | Trigger | Client Retryable? |
| --- | --- | --- | --- |
| `400` | `VALIDATION_ERROR` | Invalid amount/scale or fixed sanity precision, malformed `{playerId}` UUID, missing/malformed `Idempotency-Key`, invalid `externalReferenceId`/`gameId`/`reason` regex or enum, unreadable JSON, oversized nested payload parsing failure. Static, leak-free detail. | No |
| `401` | `UNAUTHORIZED` | Missing/oversized/malformed/expired/wrong-`aud`/unknown-`iss`/`kid`/`crit`-bearing/invalid-signature service JWT (including any player JWT). | No (refresh service JWT if expired) |
| `403` | `FORBIDDEN` | Spring Security role denial, internal chain disabled (`enabled=false` → `denyAll()`), or refund target player is in a status other than `ACTIVE`/`SELF_EXCLUDED`. | No |
| `403` | `GAME_ACCESS_DENIED` | Service's exact `allowedGameIds` does not include body `gameId` (checked before any DB query/lock). | No |
| `404` | `PLAYER_NOT_FOUND` | `{playerId}` does not exist in `players`. | No |
| `409` | `IDEMPOTENCY_KEY_CONFLICT` | Non-expired `Idempotency-Key` reused with different `(type, amount, gameId, externalReferenceId, reason)` (including reusing a `WAGER`/`PAYOUT` key for a refund). | No |
| `409` | `EXTERNAL_REFERENCE_CONFLICT` | `(wallet_id, external_reference_id, REFUND)` already settled with different `amount`, `gameId`, or `reason`; also the deterministic post-rollback resolution of a same-type unique-index race (existing settlement row has the same `type`). | No |
| `409` | `GAME_MISMATCH` | Refund `gameId` does not match prior `WAGER`'s `gameId`. | No |
| `409` | **`SETTLEMENT_CONFLICT`** | `(wallet_id, external_reference_id)` already settled by the mutually exclusive other type: refund attempted after a `PAYOUT`, or payout attempted after a `REFUND` (also the deterministic post-rollback resolution when a concurrent unique violation finds the existing settlement row is the other type; applies to both `/refunds` and `/payouts`). | No |
| `413` | `PAYLOAD_TOO_LARGE` | Request body exceeds `8 KB` (`8192` bytes), rejected before JSON deserialization. | No |
| `422` | `WAGER_NOT_FOUND` | Refund has no persisted prior `WAGER` for `(wallet_id, external_reference_id)`. | No |
| `422` | **`REFUND_EXCEEDS_WAGER`** | Refund `amount > priorWager.amount` (authoritative prior-`WAGER` cap; no mutable global wager cap applied pre-DB). | No |
| `422` | **`REFUND_WINDOW_EXPIRED`** | Refund for a `SELF_EXCLUDED` player where `now > wager.createdAt + casino.wallet.self-excluded-payout-window-hours` (`48h` default). | No |
| `429` | `RATE_LIMIT_EXCEEDED` | Post-auth per-`serviceId` `REFUND` budget (`600 req/min` default), or other ADR-006 budgets/JWKS IP limit exceeded (`Retry-After` emitted; isolated per budget). | **Yes** (after `Retry-After`) |
| `503` | `SERVICE_UNAVAILABLE` | PostgreSQL `lock_timeout` (`55P03`), deadlock (`40P01`), internal semaphore bulkhead full (`60%` DB pool cap), or DB/infrastructure unavailability. Rolled back cleanly (no row/tombstone). | **Yes** (same `Idempotency-Key`; safe direct retry for `GET`) |

- `400`/`401`/`403`/`404`/`409`/`413`/`422` are non-retryable; retries are allowed only for `429`, `503`, and transient transport failures with the exact same `refund:{betId}` `Idempotency-Key` and payload.
- Additive code name `SETTLEMENT_CONFLICT` is a new term introduced by this ADR; Code Owner/API Designer may rename consistently across `openapi-internal-wallet.yaml` before acceptance, but the semantics (cross-type settlement exclusion) remain fixed.

---

### 3.4 Decision D8, D9 & D10 — Ledger Semantics, Reporting, Operational/Compliance Bounds & Lookup Scope

#### Ledger Semantics & Reporting Implications (D8)

- **Single canonical type `REFUND`** on `ledger_entries` with `amount > 0` representing a credit (wallet `balance` increases by `amount`; `balance_after` records the post-credit balance; `created_at` from injected `Clock`). `WAGER` remains the only stake debit; `PAYOUT` remains the only winning credit; `REFUND` is a stake-return credit.
- **A void or TOCTOU refund never masquerades as a winning `PAYOUT`:** reports and telemetry must not count `REFUND` rows as wins, gross winnings, or payout volume. Recommended reporting split: `WAGER` = stakes debited; `PAYOUT` = winnings credited; `REFUND` = stakes returned (contra-stake / void and rejection compensation), `DEPOSIT`/`WITHDRAWAL` unchanged. GGR/RTP calculations must consume `PAYOUT` alone for winnings and treat `REFUND` separately (e.g., exclude both voided stakes and their refunds from net GGR where the reporting definition requires stake-return neutralization), so a void does not inflate RTP.
- **Payout anomaly telemetry isolation:** ADR-006's `casino.wallet.payout_anomaly.total` (high-multiplier, `window_expired`, `wager_not_found`, `game_mismatch`, `self_excluded_settlement`) stays scoped to `PAYOUT` operations; refund failures are not reported as payout anomalies. A separate bounded counter `casino.wallet.refund_anomaly.total{reason, caller_service, game_id}` is introduced (see Observability below).
- **Mutual exclusion is structural:** at most one of `PAYOUT` / `REFUND` exists per `(wallet_id, external_reference_id)`, enforced in application logic and by `uq_ledger_entries_wallet_ext_ref_settlement`; at most one `REFUND` per reference via preserved `uq_ledger_entries_wallet_ext_ref_type`. Reconciliation of a reference is therefore deterministic: `WAGER` (+ optional `PAYOUT` **xor** optional `REFUND`).
- **Player transaction history mapping (`GET /v1/wallets/me/transactions`, additive):** `TransactionType` enum expands from `{DEPOSIT, WITHDRAWAL, WAGER, PAYOUT}` (ADR-006) to include **`REFUND`**; the optional `type` query filter accepts `REFUND`. A refund item returns `type = REFUND`, positive `amount`, updated `balanceAfter`, `createdAt`, `gameId`, and `externalReferenceId` populated (`null` on `DEPOSIT`/`WITHDRAWAL`). `refundReason` is **not** exposed on the player-facing response (D4: internal metadata); the UI can label it as a stake return/refund. Existing pagination, date filters, `DEPOSIT`/`WITHDRAWAL`/`WAGER`/`PAYOUT` queries remain unchanged. Per ADR-006, `casino/openapi-phase-1.yaml` + generated frontend types remain a separate additive Slice `S0-C`/implementation change so the frontend schema drift check stays green.
- **Internal response mapping:** `WalletTransactionResponse` gains `REFUND` in its internal type enum; `amount` positive, `balanceAfter` post-credit, `externalReferenceId`/`gameId` populated, `createdAt` original row timestamp. Replays return the original `transactionId`/`balanceAfter`/`createdAt` via Tier 1 stored response or Tier 2 reconstructed `LedgerEntry`.

#### Operational & Compliance Bounds Inherited from ADR-006 (D9)

- **Sweeper/ops bounds (caller side, Sportsbook):** the `settlement_outbox` dispatcher draining `/refunds` follows ADR-006 operational bounds: `1h` `WARN` alert on stuck/undrained refund rows, auto-retry halt at `< 20h` (`RECONCILIATION_REQUIRED`) with manual ops escalation—inside the `48h` `SELF_EXCLUDED` window (`28h (~58%)` of the `48h` `SELF_EXCLUDED` window remains as recovery buffer). No unbounded silent retry loop. `casino` side exposes standard counters/latency so the caller can pace below `600 req/min` and the `60%` bulkhead.
- **Structured audit-log allowlist (`TM-M3` inherited, extended only with `refundReason`):** every `REFUND` request emits one structured ECS JSON audit record containing **only**:
  `serviceId`, `jti`, `gameId`, `externalReferenceId`, `transactionId`, `transactionType` (`REFUND`), `refundReason` (`VOID` \| `REJECTED_WAGER` \| sentinel `"invalid"` on malformed input), `outcome`, `replaySource`, `settledWhileSelfExcluded` (true when a `SELF_EXCLUDED` refund succeeds), `correlationId`, `traceId`, `spanId`.
  Never log raw JWTs, `Authorization` headers, player PII, passwords, or raw SQL. Expected `4xx` rejections at `INFO`; `503` lock timeouts/bulkhead rejections at `WARN` (exception class name only). The existing `SensitiveHeaderObservationFilter` redaction (`token`, `secret`, `jwt`, `password`, `cookie`, `authorization`) applies unchanged.
- **Observability (bounded cardinality):** timer/counter `casino.wallet.game_transactions.total` / `casino.wallet.game_transactions.duration` tagged by `{operation, outcome, game_id, caller_service}` gains bounded `operation = REFUND`; new counter `casino.wallet.refund_anomaly.total` tagged strictly by `{reason, caller_service, game_id}` with `reason ∈ {window_expired, wager_not_found, game_mismatch, self_excluded_refund, refund_exceeds_wager, settlement_conflict}`. Tag hygiene inherited: `caller_service`/`game_id` only from verified startup allowlists or fixed sentinels (`"unauthenticated"`, `"unauthorized"`, `"invalid"`); never attach `playerId`, `externalReferenceId`, or `jti` as metric tags. Alert on `settlement_conflict` (indicates a caller attempted double settlement) and on sustained `refund_anomaly` spikes.
- **Trace/log propagation:** W3C Trace Context (`traceparent`/`tracestate`) and validated `X-Correlation-Id` propagate from Sportsbook → `casino` into `REFUND` spans and logs; span attributes use the same low-cardinality keys with `wallet.operation = REFUND`.
- **Edge/ingress/body/CORS/cache:** mandatory ingress block on `/v1/internal/**` (unchanged), `Cache-Control: no-store` on all `/refunds` responses (`200`, `4xx`, `5xx`), no `Access-Control-Allow-*` headers (CORS disabled), `<= 8 KB` body cap, `<= 8 KB` validation errors leak-free RFC 7807 (never echo rejected values or Java type names).
- **Determinism/domains:** all timestamps, 24h idempotency checks, and 48h settlement-window checks use injected `java.time.Clock`; `BigDecimal` scale `<= 2`; `PLAY` credits only; no real-money rails; `casino` gains zero Kafka dependency.

#### Reconciliation Lookup Scope (D10)

- `GET /v1/internal/wallets/{playerId}/ledger-entries` keeps its ADR-006 contract (`type` strictly `WAGER | PAYOUT`, pre-DB `allowedGameIds`, `@Transactional(readOnly = true)`, zero `FOR UPDATE` locks, leak-free `404 LEDGER_ENTRY_NOT_FOUND`). It is **not** extended to `REFUND` in this ADR, preserving its documented query enum and error contract; ambiguity for a refund POST is resolved by idempotently replaying `POST /refunds` with the exact same `refund:{betId}` key and payload (Tier 1/Tier 2 return the original receipt). If future operations require a read-only refund lookup, it can be added additively as a separate follow-up with its own acceptance criteria.

---

## 4. Module Blueprint, Codebase Impact & Rollout

### Module Ownership & Dependency Boundaries (unchanged from ADR-006)

| Module | Impact of ADR-007 | Tables Owned |
| --- | --- | --- |
| `wallet` | `TransactionType.REFUND`; `LedgerEntry.refundReason`; refund credit path (`applyCredit`/`applyRefund`) preserving `balance >= 0`; `WalletTransactionService.refund(...)` with `players` → `wallets` locks, two-tier dedup, mutual-exclusion check, prior-`WAGER` invariant, cap, bounded `SELF_EXCLUDED` window; `Payout` path checks existing `REFUND` and deterministically re-resolves unique violations (same type → `EXTERNAL_REFERENCE_CONFLICT`, other type → `SETTLEMENT_CONFLICT`); `InternalWalletController` `POST /refunds` with pre-DB `allowedGameIds`/regex/`reason` validation; separate post-auth `REFUND` rate bucket; `WalletTransactionResponse` type enum includes `REFUND`. | `wallets`, `ledger_entries`, `idempotency_records` (no new tables) |
| `shared.security` | No new chain/keys; existing `@Order(1)` internal service JWT chain reused. `InternalServiceJwtProperties` gains optional global `casino.security.internal-services.refund-rate-limit-per-minute` (default `600`, fail-fast positive) alongside the existing `wager`/`payout`/`lookup` per-operation rate config. | None |
| `shared.web` / `shared.error` | `GlobalExceptionHandler` maps new `SETTLEMENT_CONFLICT` (`409`), `REFUND_EXCEEDS_WAGER` (`422`), `REFUND_WINDOW_EXPIRED` (`422`) RFC 7807 errors via existing `CasinoException` mechanism; `RateLimit` post-auth counters gain `REFUND` bucket (existing `X-Correlation-Id`, `no-store`, `Cache-Control` filters unchanged). | None |
| `player` / `compliance` | Zero behavioral change; refunds read `player.status` under the `players` lock and never mutate `players`; `SELF_EXCLUDED` refunds never clear the refresh cookie and never change status. | None |

### Migration & Rollout Strategy

1. **Prerequisite ordering:** `V4__wallet_refund_contract.sql` applies after ADR-006 `V3` in Flyway order. ADR-006 Slice `S0-A` (`V3` + `WAGER`/`PAYOUT` domain, implementation pending `online-casino#103`; only `V1`/`V2` exist in the repository today) must be present; no `V4` is authored in this design-only item. `#129` must verify `V3`'s actual constraint/index/column names match `V4`'s `DROP CONSTRAINT` and references when `#103` lands (Q1).
2. **Zero-downtime / backward compatibility:** additive column (`refund_reason` nullable, old rows `NULL`), additive `CHECK` supersets (existing rows satisfy immediately), additive partial unique index (existing rows contain no `REFUND`; a pre-existing `PAYOUT` row remains the only settlement row, so index build succeeds). No backfill. On a high-volume pre-existing DB use `CREATE UNIQUE INDEX CONCURRENTLY` in a non-transactional Flyway migration; pre-launch DBs may run atomically in `V4`.
3. **Rollout order:** migrate `V4` → deploy `casino` refund endpoint + payout mutual-exclusion check + `REFUND` history enum/additive public spec regen → set the global `casino.security.internal-services.refund-rate-limit-per-minute: 600` (alongside the existing `wager`/`payout`/`lookup` rate keys) and enable the `virtual-football` client entry (`allowedGameIds: ["virtual-football"]`, service JWT key, optional per-service caps) → Sportsbook dispatcher begins calling `/refunds`. Until Sportsbook dispatches refunds, existing ADR-006 behavior is unchanged; rollback of the client is safe because `REFUND` rows persist and replay deterministically. Database migration rollback is forward-only (no destructive down migration).
4. **Config fail-fast validation:** global `casino.security.internal-services.refund-rate-limit-per-minute` must be a positive integer defaulting to `600`; existing startup validations (keys, mutually-exclusive `allowedGameIds`, TTL/skew bounds, `maxWagerAmount`/`maxPayoutAmount` caps) remain unchanged.
5. **Quality gates (implementation lane `#129`, not this ADR):** `./gradlew check` (Spotless, Error Prone, NullAway, ArchUnit, Testcontainers integration/concurrency tests, JaCoCo ≥ 85% line / 80% branch on `player`, `wallet`, `compliance`, `shared.security`) and `./gradlew pitest` (≥ 80% mutation score). Concurrency tests must cover concurrent `PAYOUT` vs `REFUND` on the same reference (exactly one wins, other `409 SETTLEMENT_CONFLICT`), concurrent duplicate `REFUND` and same-type vs other-type unique-violation re-resolution on both `/refunds` and `/payouts`, >24h Tier 2 replay, cap breach, `48h` `SELF_EXCLUDED` expiry, cross-`gameId` mismatch, unauthorized pre-DB `gameId`, `DEPOSIT`/`WITHDRAWAL` isolation, and body-cap/rate-limit/bulkhead behavior.

---

## 5. Handoff Notes

### → API Designer (`#127`, WI-FB-003): `casino/openapi-internal-wallet.yaml` Refunds Extension

Extend the existing internal spec (keep `casino/openapi-phase-1.yaml` player-facing focus; schedule the additive `REFUND` enum there with the frontend schema regen/`npm run api:check` slice):

1. Add path `POST /v1/internal/wallets/{playerId}/refunds` (`operationId` e.g. `refundGameWager`, tag `InternalWallets`) with:
   - Reuse parameters `PlayerId` and `CorrelationId`; add `RefundIdempotencyKey` header parameter (`^[\x21-\x7E]{8,128}$`, example `refund:0193c9e0-7c4b-7a10-9f11-2a3b4c5d6e7f`, description noting `refund:{betId}` convention and distinctness from `wager:{betId}`/`payout:{betId}`).
   - New schema `InternalRefundRequest` (`additionalProperties: false`, required `[amount, gameId, externalReferenceId, reason]`): `amount` decimal with `minimum: 0.01`, `multipleOf: 0.01`, fixed storage sanity precision (fits `NUMERIC(19, 2)`), and **no** pre-DB global wager `maximum` (authoritative `amount <= priorWager.amount` → `422 REFUND_EXCEEDS_WAGER`); `gameId` `^[a-z0-9][a-z0-9-]{0,63}$`; `externalReferenceId` `^[A-Za-z0-9._:/-]{1,128}$`; `reason` enum `[VOID, REJECTED_WAGER]`.
   - Description paragraphs: pre-DB `allowedGameIds` (`403 GAME_ACCESS_DENIED`), `players` → `wallets` lock order, two-tier dedup (Tier 1 24h → Tier 2 permanent, `>24h` replay safe), `amount <= priorWager.amount`, `ACTIVE`/`SELF_EXCLUDED` allowed with the existing `48h` settlement window from `wager.createdAt`, mutual exclusion with `PAYOUT` (`409 SETTLEMENT_CONFLICT`), dedicated `REFUND` `600 req/min` budget, `<= 8 KB` cap, `Cache-Control: no-store`, no CORS, retry policy (`429`/`503`/transport only with same `Idempotency-Key`).
   - `200` response: `InternalWalletTransactionResponse` with `type = REFUND`, `gameId`/`externalReferenceId` populated, `amount`/`balanceAfter` positive credit; add example `refundSettled` with `transactionId`, `walletId`, `type: REFUND`, `amount: 2.50`, `balanceAfter: 100.00`, `gameId: virtual-football`, `externalReferenceId`, `createdAt`.
   - Error responses: `400 BadRequest`; `401 Unauthorized`; `403` (`GAME_ACCESS_DENIED`/`FORBIDDEN`/ineligible status — do **not** reuse `WagerForbidden`'s `SELF_EXCLUDED` example since refunds are allowed for `SELF_EXCLUDED`); `404 PlayerNotFound`; `409` conflict response documenting `IDEMPOTENCY_KEY_CONFLICT`, `EXTERNAL_REFERENCE_CONFLICT`, `GAME_MISMATCH`, `SETTLEMENT_CONFLICT`; `413 PayloadTooLarge`; `422` unprocessable response documenting `WAGER_NOT_FOUND`, `REFUND_EXCEEDS_WAGER`, `REFUND_WINDOW_EXPIRED`; `429 InternalTooManyRequests` (update description to mention the dedicated `REFUND` budget alongside `WAGER`/`PAYOUT`/`LOOKUP`); `503 InternalServiceUnavailable`.
2. Extend `InternalTransactionType` enum to `[WAGER, PAYOUT, REFUND]` for responses; keep the lookup query parameter `LookupTransactionTypeQuery` constrained to `WAGER | PAYOUT` only (do **not** add `REFUND` to `GET /ledger-entries` in this pass — D10). Consider separating the response enum from the lookup query enum if needed to keep `GET` query validation exact.
3. Extend `InternalWalletErrorCode` enum with `SETTLEMENT_CONFLICT`, `REFUND_EXCEEDS_WAGER`, `REFUND_WINDOW_EXPIRED`; add `ProblemDetail` examples for each; update `/payouts` `PayoutConflict` description to mention `SETTLEMENT_CONFLICT` when a prior `REFUND` exists for the reference; update the spec's top-level description (per-operation rate budgets, `REFUND` mutual exclusion, `refund:{betId}` convention, `reason` internal-only not in response, deterministic unique-violation re-resolution rather than constraint-name mapping).
4. Additive public diff for `casino/openapi-phase-1.yaml` (scheduled with Slice `S0-C` / implementation + `casino/frontend` `npm run api:gen` + `npm run api:check`): add `REFUND` to `components.schemas.TransactionType.enum` and document `?type=REFUND` filter; do **not** add `refundReason` to player-facing transaction items.
5. Update the spec header's "Planned Phase 1 OpenAPI Diff" notes/docs as appropriate; do not modify this ADR's decisions unilaterally.

### → Security Reviewer (`#128`/WI-FB-008): Refund Abuse Bounds Review Focus

Review and confirm (advisory SHA-bound verdict on the implementation/OpenAPI PRs; this ADR is design-only):

1. **Blast radius of a compromised game-service key/runtime:** refunds require a persisted prior `WAGER` for `(wallet_id, external_reference_id, game_id)`; `amount <= priorWager.amount`; at most one `REFUND` per reference; mutual exclusion with `PAYOUT` (no payout + refund for same reference); pre-DB exact `allowedGameIds`; per-`serviceId` `REFUND` rate limit (`600 req/min` default, separate budget) and `60%` HikariCP bulkhead; `<= 8 KB` body cap; ingress block on `/v1/internal/**` remains mandatory. A compromised service cannot mint net credits by refunding (returns at most the stake it already debited) or combine payout and refund for the same reference.
2. **`SELF_EXCLUDED` window & bypass:** refunds are allowed for `SELF_EXCLUDED` only if `now <= wager.createdAt + casino.wallet.self-excluded-payout-window-hours` (48h default, reused from ADR-006); Tier 2 permanent replay succeeds beyond 48h only for an already-persisted identical refund (no new credit). Confirm no status mutation and `clearRefreshCookie = false`; confirm exhaustive status `switch` fails closed for any future non-`ACTIVE`/non-`SELF_EXCLUDED` status.
3. **Reason spoofing / audit:** `reason` is an untrusted caller-supplied enum (`VOID` \| `REJECTED_WAGER`), bounded and persisted/audited; it does not alter money rules or authorization. Confirm logs/errors/spans contain zero PII, passwords, player/service JWTs, or `Authorization` headers; audit allowlist includes only approved fields + `refundReason`.
4. **Idempotency / conflict behavior:** check `refund:{betId}` convention, Tier 1 hash includes `reason`, Tier 2 cap/mismatch returns `409`, active-key reuse across `WAGER`/`PAYOUT`/`REFUND` returns `409 IDEMPOTENCY_KEY_CONFLICT`, and concurrent `PAYOUT` vs `REFUND` races resolve to exactly one settlement (`409 SETTLEMENT_CONFLICT` for the loser, never `500`). Confirm no `.trim()` normalization or oracle leaks (`404 PLAYER_NOT_FOUND` only after auth/pre-DB service checks; `403 GAME_ACCESS_DENIED` pre-DB).
5. **Migration/DB least privilege:** confirm `V4` is additive (preserves `V3` row-validity semantics and index for existing types, drops/recreates only the two `CHECK` constraints as supersets, no data backfill), runtime role remains least-privilege (no DDL, append-only ledger), and `V4` ordering depends on ADR-006 `V3` (pending `online-casino#103`).

### → Downstream Consumers (brief)

- **Business Analyst / SDD:** finalize Given-When-Then acceptance criteria for `POST /refunds` against this contract (amount cap, prior wager, reason, bounded `SELF_EXCLUDED` window, mutual exclusion, replay, rate limit/error codes) and remove the "ADR-007 open" status once accepted.
- **Backend Developer (`#129`, WI-FB-005):** implement `V4`, `TransactionType.REFUND`/`LedgerEntry.refundReason`, `WalletTransactionService.refund` (with `wager`/`payout` lock order untouched), controller/pre-DB validation, separate post-auth `REFUND` bucket, `/payouts` mutual-exclusion check + deterministic unique-violation re-resolution (`EXTERNAL_REFERENCE_CONFLICT` vs `SETTLEMENT_CONFLICT`), audit/metrics allowlist, and Testcontainers concurrency tests once this ADR and `#127` OpenAPI are accepted. Do not add a Kafka dependency to `casino`.
- **API Designer (football Slice 1):** Sportsbook calls `/refunds` with `externalReferenceId = {betId}`, `Idempotency-Key = refund:{betId}`, `gameId = "virtual-football"`, `reason = VOID` for `RESULT=VOID` settlement, `reason = REJECTED_WAGER` for TOCTOU/`WAGER_UNKNOWN` late-debit refunds; `amount = stake` (the full stake, within `<= priorWager.amount`; any partial amount below the full stake permanently forfeits the remainder in v1); dispatcher pacing strictly below `600 req/min` for `PAYOUT` and `REFUND` budgets separately, and `< 20h` sweep halt + `1h` `WARN` alerting inherited from ADR-006.

---

## 6. Implementation Plan (High-Level, for `#129` — not this item)

1. **Migration + domain (`V4`):** add `refund_reason` column, replace the ADR-006 `V3` `type`/game-field `CHECK` constraints additively (REFUND branch requires `refund_reason IS NOT NULL AND refund_reason IN ('VOID', 'REJECTED_WAGER')`) plus defensive `ledger_entries_refund_reason_check`, add `uq_ledger_entries_wallet_ext_ref_settlement`; add `REFUND` to `TransactionType`, `@Nullable String refundReason` to `LedgerEntry`, and refund credit method on `Wallet` (`balance >= 0` preserved).
2. **Service semantics:** implement `WalletTransactionService.refund` in the same `@Transactional` pattern as `wager`/`payout` (players → wallets locks, Tier 1 `idempotency_records` hash `REFUND|amount.scale2|gameId|externalReferenceId|reason`, Tier 2 permanent `REFUND` lookup, mutual-exclusion `PAYOUT` check, status allowlist, prior-`WAGER` lookup + `GAME_MISMATCH`, `amount <= priorWager.amount` cap, bounded `SELF_EXCLUDED` window using injected `Clock`, atomic balance credit + ledger insert + idempotency upsert). Extend `payout` new-settlement path with existing-`REFUND` check and deterministic post-rollback unique-violation re-resolution (existing settlement row same type → `409 EXTERNAL_REFERENCE_CONFLICT`; other settlement type → `409 SETTLEMENT_CONFLICT`).
3. **HTTP/validation/abuse controls:** `POST /v1/internal/wallets/{playerId}/refunds` controller/record validation (strict regexes, `reason` enum, fixed amount sanity bounds without a live global wager cap, pre-DB `allowedGameIds`, 8KB body cap), dedicated post-auth per-`serviceId` `REFUND` rate bucket (global `casino.security.internal-services.refund-rate-limit-per-minute: 600` default), bulkhead reuse, RFC 7807 error mapping for the three additive error codes, `Cache-Control: no-store`/no CORS inherited.
4. **Observability/audit/history:** extend structured audit allowlist with `refundReason` and bounded Micrometer tags (`operation=REFUND`, `casino.wallet.refund_anomaly.total`), `WalletTransactionResponse`/public transaction history `REFUND` enum additive diff (with frontend schema regen in the coordinated UI slice), and update `casino/openapi-internal-wallet.yaml` per `#127`.
5. **Verification:** Testcontainers concurrency/edge tests (see §4 item 5) plus docs/spec consistency review; human code-owner sign-off gate before implementation begins.

---

## 7. Open Questions, Decisions Awaiting Confirmation & Operational Assumptions

### Decisions Proposed by This ADR — Pending Code Owner Confirmation (Human Gate)

All decisions D1–D10 in §2 are pending explicit Code Owner confirmation. **New confirmable choices:** D1, D2, D3, D4, D5, D6, D7, D8, D10. **Inherited ADR-006-derived bounds applied to `REFUND` (confirmable):** D9.

1. **D1 (new confirmable choice) — canonical type name `REFUND` and `V4` `CHECK` hardening:** single type, `reason` distinguishes `VOID` vs `REJECTED_WAGER`, rather than separate `VOID` and `REFUND` ledger types; `V4` additive `CHECK` supersets require `refund_reason IS NOT NULL AND refund_reason IN ('VOID', 'REJECTED_WAGER')` for `REFUND` plus the defensive `refund_reason IS NULL OR refund_reason IN ('VOID', 'REJECTED_WAGER')` table check.
2. **D2 (new confirmable choice) — mutual exclusion mechanism:** new partial unique index `uq_ledger_entries_wallet_ext_ref_settlement` plus `409 SETTLEMENT_CONFLICT` error code and deterministic post-rollback unique-violation re-resolution (`EXTERNAL_REFERENCE_CONFLICT` when the existing settlement row has the same `type`, `SETTLEMENT_CONFLICT` when it is the other settlement type; applied to both `/refunds` and `/payouts`). Name may be adjusted by API Designer before acceptance; semantics fixed.
3. **D3 (new confirmable choice) — refunds endpoint contract and partial-refund consequence:** `POST /refunds` contract as in §3.2; **partial refund accepted (`amount <= priorWager.amount`), remainder permanently forfeited** — no second `REFUND` per reference in v1, multi-leg/partial cashout out of scope; football callers (`REQ-FB-019`/`REQ-FB-021`) always send the full stake; the prior-`WAGER` amount cap is authoritative (no mutable pre-DB global `max-wager-amount` cap, no per-service `maxWagerAmount` re-application).
4. **D4 (new confirmable choice) — `reason` field required in request and persisted as `refund_reason`, internal-only** (not in response body or player transaction history). If the product later wants to show "Voided" vs "Rejected" in player history/UI, it can be exposed additively without changing ledger data.
5. **D5 (new confirmable choice) — idempotency key convention `refund:{betId}`** for both VOID and rejected-wager refunds, canonical request hash includes `reason`, active-key mismatch → `409 IDEMPOTENCY_KEY_CONFLICT`, Tier 2 mismatch for the same existing refund → `409 EXTERNAL_REFERENCE_CONFLICT`.
6. **D6 (new confirmable choice) — dedicated `REFUND` `600 req/min` per-service budget** (global `casino.security.internal-services.refund-rate-limit-per-minute`) rather than sharing the `PAYOUT` budget.
7. **D7 (new confirmable choice) — additive error taxonomy** `409 SETTLEMENT_CONFLICT`, `422 REFUND_EXCEEDS_WAGER`, `422 REFUND_WINDOW_EXPIRED` (names may be adjusted by API Designer before acceptance; semantics fixed), with deterministic unique-violation re-resolution rather than constraint-name mapping.
8. **D8 (new confirmable choice) — `REFUND` representation in player transaction history** as a distinct `type = REFUND` value (`?type=REFUND` filter), excluded from win/payout/GGR/RTP payout metrics; frontend presentation/labels for refunds are delegated to the football UI/API tasks (no UI change in this ADR).
9. **D9 (ADR-006-derived, confirmable) — operational/compliance bounds applied to `REFUND`:** inherited `60%` HikariCP semaphore bulkhead, `5s` `lock_timeout` → retryable `503`, `<= 8 KB` body cap, `Cache-Control: no-store`, no CORS, `X-Correlation-Id` validation, RFC 7807 errors, `< 20h` sweeper auto-retry halt + `1h` `WARN` alerting on the caller side (leaving `28h`/`~58%` of the `48h` `SELF_EXCLUDED` window as recovery buffer), zero PII/JWT logging, audit allowlist extended only with `refundReason`, bounded-cardinality Micrometer tags (`operation=REFUND` and `refund_anomaly` counter).
10. **D10 (new confirmable choice) — `GET /ledger-entries` lookup stays `WAGER | PAYOUT`**; refund reconciliation uses idempotent `POST /refunds` replay rather than extending the read-only lookup now.

### Open Questions / Delegations (Non-Blocking for ADR Acceptance, Must Be Recorded Not Assumed)

- **Q1 (Sequencing dependency and identifier verification, not a design choice):** ADR-006's `V3__wallet_game_contract.sql` and implementation (`online-casino#103`) must land before `V4` can be applied (only `V1`/`V2` exist in the repository today); confirm `#129`/its slice lands `V4` only after `V3` exists in `main`. Until then this ADR documents the intended `V4` on top of the accepted ADR-006 schema. `#129`/implementation must verify that `V3`'s actual constraint, index, and column names (`ledger_entries_type_check`, `ledger_entries_game_fields_check`, `uq_ledger_entries_wallet_ext_ref_type`, `external_reference_id`, `game_id`) match `V4`'s `DROP CONSTRAINT` and references when `#103` lands; any mismatch is fixed in `#129` without changing the ADR's semantics.
- **Q2 (Security Reviewer review, `#128`):** confirm the refund abuse bounds in §5 (especially `ACTIVE` refunds having no elapsed-time window while `SELF_EXCLUDED` refunds use the `48h` window from `wager.createdAt`; residual trust boundary is the authenticated game service plus prior-`WAGER`/cap/mutual-exclusion/rate-limit bounds). Any additional tightening (e.g., optional per-service refund window) would be an additive config decision, not assumed here.
- **Q3 (BA/SDD alignment):** confirm accepted wording of `reason` values `VOID` and `REJECTED_WAGER` against football `settlement_outbox` / bet states (`SETTLED_VOID_REFUND_PENDING`, `REJECTED_REFUND_PENDING`) and `WAGER_UNKNOWN` late-debit refund routing; no extra reason values are defined in this ADR.
- **Q4 (API Designer):** confirm additive public `openapi-phase-1.yaml` `REFUND` enum + frontend schema regen lands in a coordinated slice so `npm run api:check` stays green; this ADR does not modify OpenAPI files.

### Operational Assumptions

- `casino` and `virtual-football` Sportsbook clocks stay within 30 seconds of UTC (NTP/Docker host clock); all 24h/48h checks use injected `Clock`.
- Public edge/ingress explicitly blocks `/v1/internal/**` in all non-local environments (`TM-M1` inherited from ADR-006).
- Sportsbook paces `/payouts` and `/refunds` dispatcher calls strictly below their respective per-service budgets (`600 req/min` default each) and respects the `60%` HikariCP bulkhead; `< 20h` auto-retry halt + `1h` `WARN` alerting applies (REQ-FB-024 inherited).
- Existing ADR-006 guarantees (two-tier permanent dedup, `PLAY`-only currency, append-only ledger, `players` → `wallets` lock order, no PII/JWT logging, fail-closed compliance/auth) remain in force unchanged; this ADR adds no new tables, no new service, no Kafka dependency in `casino`, and no real-money behavior.

### Quality Checklist (Architect)

- [x] Problem statement and NFRs explicitly stated (§1)
- [x] At least one realistic alternative evaluated with trade-offs (§3.1, §3.2, §7)
- [x] Failure modes, retries/idempotency, and data consistency addressed (two-tier dedup, mutual exclusion index, lock order, `503`/retry policy)
- [x] Module/service boundaries and dependency directions clear (§4)
- [x] Migration/rollout strategy defined including backward compatibility (§4)
- [x] Open questions, proposed decisions, and assumptions clearly listed (§7)
- [x] Aligned with ADR-006 auth chain, lock order, dedup, rate limiting, bounded `SELF_EXCLUDED` window, and concept brief/requirements scope without inventing out-of-surface behavior
- [x] Handoff notes included for API Designer, Security Reviewer, and downstream consumers (§5)


