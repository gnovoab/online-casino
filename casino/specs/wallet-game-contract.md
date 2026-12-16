# Feature Specification (SDD) — Wallet Game-Service Contract (`WAGER` / `PAYOUT`) & Hardening

**Role:** Business Analyst (`agents/01-discovery/business-analyst.md`)  
**Project:** `online-casino / casino`  
**Feature:** Trusted Game-Service `WAGER` / `PAYOUT` Ledger Operations, Permanent Round Deduplication, Mid-Round Self-Exclusion Settlement & Public JWKS Exposure (Slice 0 — Board `#103`)  
**Date:** 2026-12-16  
**Status:** Approved for Stage 3 QA Review  
**Related Documents:** [`wallet.md`](wallet.md), [`self-exclusion.md`](self-exclusion.md), [`cross-cutting-nfr.md`](cross-cutting-nfr.md), [`architecture-phase-1.md`](../architecture-phase-1.md) (`ADR-002`, `ADR-003`, `ADR-004`), [`adr-006-wallet-game-contract.md`](../adr-006-wallet-game-contract.md) (`ADR-006`), [`openapi-internal-wallet.yaml`](../openapi-internal-wallet.yaml), [`casino-games/slot-engine/concept-brief.md`](../../casino-games/slot-engine/concept-brief.md)

---

## 1. Overview & Business Goal

### 1.1 Problem Statement
Phase 1 of `casino` delivered a play-money Wallet supporting player-initiated `DEPOSIT` and `WITHDRAWAL` operations (`specs/wallet.md`), with 24-hour `Idempotency-Key` retention (`ADR-002`, `V2`). However, `casino` has no contract yet for trusted backend game services to debit game wagers or credit game winnings.

Furthermore, game-round settlement introduces three critical risks that Phase 1's player-facing deposit/withdrawal rules do not cover:
1. **Trust-Boundary Abuse:** If player browsers could call `WAGER` or `PAYOUT` directly, a player could arbitrarily credit play-money credits to their own wallet.
2. **24-Hour Idempotency Purge Trap:** Because `idempotency_records` expire and are purged after 24 hours (`specs/wallet.md §5`, `V2`), a delayed retry or reconciliation sweeper replaying a game `WAGER` or `PAYOUT` after 24 hours would silently double-debit or double-credit a player unless round-level deduplication is enforced permanently on the ledger.
3. **Mid-Round Self-Exclusion Confiscation vs. Unbacked Crediting:** A player may trigger self-exclusion in the milliseconds between a game service's `WAGER` debit and its `PAYOUT` credit. Rejecting the `PAYOUT` would confiscate legitimately won credits, while blindly allowing any `PAYOUT` to a `SELF_EXCLUDED` (or `ACTIVE`) wallet without verifying a prior `WAGER` (and bounding the settlement window) would allow unbacked or indefinite post-exclusion crediting.

### 1.2 Business Goal
Enable trusted backend game services—starting with **`casino-games/slot-engine`** and reusable by all future games (`hi-low`, `blackjack`, `roulette`, `virtual-sports`)—to debit `WAGER`s and credit `PAYOUT`s against a player's `PLAY` wallet with strict ledger integrity, permanent round deduplication, fail-closed compliance, and stateless RS256 public-key verification (`ADR-003`, `ADR-006`).

### 1.3 Measurable Success Criteria (Definition of Done for Slice 0)
- Trusted game services can atomically debit `WAGER` and credit `PAYOUT` on `PLAY` wallets with zero negative balances and zero deadlocks under concurrent load.
- Replaying any `WAGER` or `PAYOUT` for the same `(walletId, externalReferenceId, type)` returns the original settled response **both within 24 hours** (Tier 1: `idempotency_records`) **and after 24 hours** (Tier 2: permanent `ledger_entries`).
- Player browsers / player-only JWTs cannot invoke `WAGER` or `PAYOUT`; each game service can only transact for its explicitly configured `allowedGameIds` (checked before any DB query).
- New `WAGER`s fail closed for `SELF_EXCLUDED` players (`403 SELF_EXCLUDED`), while an already-committed `WAGER` replay returns `200 OK` safely, and a `PAYOUT` backed by an existing settled `WAGER` succeeds within the bounded settlement window (`48h` default) even if the player self-excluded mid-round.
- Unbacked `PAYOUT` requests (`422 WAGER_NOT_FOUND`), cross-game mismatches (`409 GAME_MISMATCH`), and expired self-excluded settlement windows (`422 PAYOUT_WINDOW_EXPIRED`) are always rejected.
- Trusted game services can reconcile ambiguous `WAGER_UNKNOWN` timeouts read-only via `GET /v1/internal/wallets/{playerId}/ledger-entries` (acquiring zero `FOR UPDATE` locks, enforcing pre-DB `allowedGameIds`, and returning leak-free `404 LEDGER_ENTRY_NOT_FOUND` on absence or cross-`gameId` mismatch) without risking surprise late debits.
- `GET /v1/wallets/me/transactions` exposes `WAGER` and `PAYOUT` entries and filter support without breaking Phase 1 `DEPOSIT`/`WITHDRAWAL` clients.
- `GET /.well-known/jwks.json` serves `casino`'s active RS256 public key with `ETag`, `Cache-Control`, and per-IP rate limiting so game services can verify player JWTs statelessly.

### 1.4 Actors & Trust Boundaries
| Actor | Allowed Capabilities | Explicitly Forbidden |
| --- | --- | --- |
| **Player (Web Browser / SPA)** | `GET /v1/wallets/me`, `POST /v1/wallets/me/deposits`, `POST /v1/wallets/me/withdrawals`, `GET /v1/wallets/me/transactions` (with RS256 player JWT `aud=casino-api`, `ACTIVE` status only) | Direct calls to `/v1/internal/wallets/**` (`WAGER`, `PAYOUT`, or read-only `ledger-entries` lookup) |
| **Trusted Game Service** (e.g., `slot-engine`, future `hi-low`, `blackjack`, `roulette`, `virtual-sports`) | `POST /v1/internal/wallets/{playerId}/wagers`, `POST /v1/internal/wallets/{playerId}/payouts`, `GET /v1/internal/wallets/{playerId}/ledger-entries` (with per-service RS256 Service JWT `aud=casino-wallet-internal` and exact `allowedGameIds`), `GET /.well-known/jwks.json` | Transacting or querying for unauthorized `gameId`s; querying `DEPOSIT`/`WITHDRAWAL` entries via internal lookup; crediting a `PAYOUT` without a prior settled `WAGER`; debiting a new `WAGER` for a `SELF_EXCLUDED` player; mutating currency away from `PLAY` |
| **`casino` Core Platform** | Authoritative owner of `players`, `self_exclusions`, `wallets`, `ledger_entries`, `idempotency_records`, and RS256 keypair | Delegating balance or compliance authority to game services |

### 1.5 Scope & Out of Scope
- **In Scope:**
  - Trusted game-service `WAGER` (debit) and `PAYOUT` (credit) operations on single-currency `PLAY` wallets via `POST /v1/internal/wallets/{playerId}/wagers` and `POST /v1/internal/wallets/{playerId}/payouts`.
  - Read-only game-service reconciliation lookup via `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type={WAGER|PAYOUT}&gameId={gameId}` (`add_readonly_lookup` addendum) to resolve `WAGER_UNKNOWN` timeouts without risking late debits.
  - Dedicated `@Order(1)` `SecurityFilterChain` for `/v1/internal/**` with per-service RS256 Service JWT authentication (`ROLE_GAME_SERVICE`) and pre-DB exact `allowedGameIds` authorization.
  - Two-tier deduplication (Tier 1: 24h `idempotency_records` → Tier 2: permanent `(wallet_id, external_reference_id, type)` on `ledger_entries`).
  - Prior-wager invariant (`422 WAGER_NOT_FOUND`), cross-game mismatch check (`409 GAME_MISMATCH`), and bounded mid-round self-exclusion settlement window (`48h` default → `422 PAYOUT_WINDOW_EXPIRED`).
  - Extending `GET /v1/wallets/me/transactions` (`TransactionType` enum + optional `gameId` / `externalReferenceId` fields).
  - Public `GET /.well-known/jwks.json` endpoint with `ETag`, `Cache-Control`, and per-IP rate limiting.
- **Explicitly Out of Scope:**
  - Real-money currency, payment processors, or multi-currency wallets (strictly `PLAY` credits).
  - Game-specific round state machines, RNG, paytables, or progressive jackpot pools (owned by each game service, e.g. `slot-engine`).
  - Zero-amount `PAYOUT` calls (losing rounds with `totalWin = 0.00` do not call `PAYOUT`).
  - Combined net `WAGER_AND_SETTLE` endpoint (explicitly rejected per `ADR-006` D3).
  - Multi-key JWKS automatic rotation scheduler (single active key with deterministic RFC 7638 `kid` thumbprint for Slice 0).

---

## 2. Operations & Contract Semantics

*(Locked to [`adr-006-wallet-game-contract.md`](../adr-006-wallet-game-contract.md) and [`openapi-internal-wallet.yaml`](../openapi-internal-wallet.yaml).)*

### 2.1 Game-Service Wager Debit (`WAGER`)
- **Endpoint:** `POST /v1/internal/wallets/{playerId}/wagers`
- **Authentication & Authorization:** Per-service RS256 Service JWT (`Authorization: Bearer <service-jwt>`, `aud = casino-wallet-internal`, `iss = sub = <serviceId>`, `exp - iat <= 300s`, 60s TTL recommended, 30s max clock skew, non-blank UUID `jti`) verified on the isolated `@Order(1)` `SecurityFilterChain` (`ROLE_GAME_SERVICE`, no CORS, no browser cookies). Player JWTs (`aud = casino-api`) and unauthenticated callers are always rejected (`401 UNAUTHORIZED`).
- **Path Parameters:**
  - `playerId` (UUID, required) — target player whose `PLAY` wallet will be debited. Malformed non-UUID values MUST return `400 Bad Request` (`VALIDATION_ERROR`), never `500`.
- **Required & Optional Headers:**
  - `Idempotency-Key` (required, pattern `^[\x21-\x7E]{8,128}$` — 8–128 printable ASCII non-whitespace characters; MUST be distinct across `WAGER` and `PAYOUT` for the same round, e.g. `wager:{roundId}`). Missing or malformed header MUST return `400 Bad Request` (`VALIDATION_ERROR`), never `500`.
  - `X-Correlation-Id` (optional, pattern `^[A-Za-z0-9._-]{1,128}$`; if missing or invalid, silently replaced with a generated UUID — never `400` — propagated for distributed tracing and echoed in the `X-Correlation-Id` response header, `TM-L3`).
- **Request Body Cap (`TM-M1`):** Maximum **`<= 8 KB` (`8192` bytes)** enforced **before** JSON deserialization; oversized payloads return `413 Payload Too Large` (`PAYLOAD_TOO_LARGE`, `Cache-Control: no-store`).
- **Request Body Fields (`additionalProperties: false`):**

| Field | Type | Required | Rules / Constraints |
| --- | --- | --- | --- |
| `gameId` | String | Yes | Pattern `^[a-z0-9][a-z0-9-]{0,63}$` (1–64 chars, lowercase kebab-case, e.g., `classic-3reel`); must be in the calling service's exact `allowedGameIds` list |
| `externalReferenceId` | String | Yes | Pattern `^[A-Za-z0-9._:/-]{1,128}$` (1–128 printable ASCII chars); stable game-side round/bet identifier (e.g., `roundId`), permanently unique per `(walletId, externalReferenceId, WAGER)` |
| `amount` | Decimal (`BigDecimal`) | Yes | Scale `<= 2`; `>= 0.01` and `<= 10,000.00` (`PLAY` credits), and `<=` optional per-service `maxWagerAmount` cap (when configured lower); must be `<= available balance` |

- **Processing Semantics (Strict Evaluation Order):**
  1. **Edge Auth & Input Validation (Pre-DB, No Locks):**
     - Authenticate per-service RS256 Service JWT (`401 UNAUTHORIZED` on failure).
     - Enforce per-`serviceId` `WAGER` rate limit (`600 req/min` default, `429 RATE_LIMIT_EXCEEDED` when exceeded) and `<= 8 KB` (`8192` bytes) pre-deserialization request body cap (`413 PAYLOAD_TOO_LARGE`, `Cache-Control: no-store`).
     - Validate `{playerId}` UUID, `Idempotency-Key`, `gameId`, `externalReferenceId`, and `amount` scale/global bounds (`400 VALIDATION_ERROR` on failure).
     - Enforce per-service exact `allowedGameIds` authorization **before** any DB query or row lock (`403 GAME_ACCESS_DENIED` if unauthorized — prevents player/round existence oracles) and optional lower per-service `maxWagerAmount` cap (`400 VALIDATION_ERROR` if exceeded).
  2. **Lock Acquisition (Single ACID Transaction, `lock_timeout = 5000ms`):**
     - Acquire `SELECT ... FOR UPDATE` on `players` (`id = playerId`) **first** (`ADR-002`). If player does not exist → roll back and return `404 Not Found` (`PLAYER_NOT_FOUND`).
     - Acquire `SELECT ... FOR UPDATE` on `wallets` (`player_id = playerId`) **second** (`ADR-002`).
  3. **Two-Tier Deduplication Check (BEFORE `player.status == ACTIVE` check — `TM-H5`):**
     - **Tier 1 (`idempotency_records`, non-expired 24h) FIRST:** Look up `(wallet_id, idempotency_key)` where `expires_at > now`.
       - If found with matching canonical request hash `SHA-256(WAGER|amount.scale2|gameId|externalReferenceId)` → commit and return `200 OK` with the stored response (`replaySource = idempotency_record`, zero balance mutation — even if player subsequently self-excluded).
       - If found with different request hash → roll back and return `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`).
     - **Tier 2 (`ledger_entries`, permanent) SECOND:** Look up `(wallet_id, external_reference_id, WAGER)`.
       - If found with identical `(amount, gameId)` → commit and return `200 OK` with the reconstructed original settled transaction (`replaySource = permanent_ledger`, zero balance mutation — even after 24h purge and even if player subsequently self-excluded).
       - If found with different `amount` or `gameId` → roll back and return `409 Conflict` (`EXTERNAL_REFERENCE_CONFLICT`).
  4. **New-Wager Compliance & Balance Checks:**
     - Verify `player.status == ACTIVE`. If `SELF_EXCLUDED` (or any non-`ACTIVE` status) → roll back and return `403 Forbidden` (`SELF_EXCLUDED`, `clearRefreshCookie = false`).
     - Verify `wallet.balance >= amount`. If insufficient → roll back and return `422 Unprocessable Entity` (`INSUFFICIENT_FUNDS`).
  5. **Atomic Commit:**
     - Decrement `wallet.balance`, append immutable `WAGER` row to `ledger_entries` (storing `gameId`, `externalReferenceId`, `idempotencyKey`), upsert/renew `idempotency_records` (`expires_at = now + 24h`), commit, and return `200 OK` (`Cache-Control: no-store`).

### 2.2 Game-Service Payout Credit (`PAYOUT`)
- **Endpoint:** `POST /v1/internal/wallets/{playerId}/payouts`
- **Authentication & Authorization:** Same isolated `@Order(1)` per-service RS256 Service JWT (`ROLE_GAME_SERVICE`) and pre-DB exact `allowedGameIds` check as `WAGER`.
- **Path Parameters:**
  - `playerId` (UUID, required). Malformed non-UUID values MUST return `400 Bad Request` (`VALIDATION_ERROR`), never `500`.
- **Required & Optional Headers:**
  - `Idempotency-Key` (required, pattern `^[\x21-\x7E]{8,128}$`; MUST be distinct from the round's `WAGER` key, e.g. `payout:{roundId}`). Missing or malformed header MUST return `400 Bad Request` (`VALIDATION_ERROR`), never `500`.
  - `X-Correlation-Id` (optional, pattern `^[A-Za-z0-9._-]{1,128}$`; if missing or invalid, silently replaced with a generated UUID — never `400` — echoed in the `X-Correlation-Id` response header, `TM-L3`).
- **Request Body Cap (`TM-M1`):** Maximum **`<= 8 KB` (`8192` bytes)** enforced **before** JSON deserialization; oversized payloads return `413 Payload Too Large` (`PAYLOAD_TOO_LARGE`, `Cache-Control: no-store`).
- **Request Body Fields (`additionalProperties: false`):**

| Field | Type | Required | Rules / Constraints |
| --- | --- | --- | --- |
| `gameId` | String | Yes | Pattern `^[a-z0-9][a-z0-9-]{0,63}$`; must be in the calling service's exact `allowedGameIds` list AND match the `gameId` of the prior settled `WAGER` |
| `externalReferenceId` | String | Yes | Pattern `^[A-Za-z0-9._:/-]{1,128}$`; MUST match the `externalReferenceId` of an existing settled `WAGER` for this wallet; permanently unique per `(walletId, externalReferenceId, PAYOUT)` |
| `amount` | Decimal (`BigDecimal`) | Yes | Scale `<= 2`; `>= 0.01` and `<= 1,000,000.00` (`PLAY` credits), and `<=` optional per-service `maxPayoutAmount` cap (when configured lower). Zero-win rounds (`0.00`) MUST NOT call `PAYOUT` (`amount <= 0` rejected with `400`). |

- **Processing Semantics (Strict Evaluation Order):**
  1. **Edge Auth & Input Validation (Pre-DB, No Locks):**
     - Authenticate per-service RS256 Service JWT (`401 UNAUTHORIZED` on failure).
     - Enforce per-`serviceId` `PAYOUT` rate limit (`600 req/min` default, separate budget from `WAGER`, `429 RATE_LIMIT_EXCEEDED` when exceeded) and `<= 8 KB` (`8192` bytes) pre-deserialization request body cap (`413 PAYLOAD_TOO_LARGE`, `Cache-Control: no-store`).
     - Validate `{playerId}` UUID, `Idempotency-Key`, `gameId`, `externalReferenceId`, and `amount` scale/global bounds (`400 VALIDATION_ERROR` on failure).
     - Enforce per-service exact `allowedGameIds` authorization **before** any DB query or row lock (`403 GAME_ACCESS_DENIED` if unauthorized) and optional lower per-service `maxPayoutAmount` cap (`400 VALIDATION_ERROR` if exceeded).
  2. **Lock Acquisition (Single ACID Transaction, `lock_timeout = 5000ms`):**
     - Acquire `SELECT ... FOR UPDATE` on `players` (`id = playerId`) **first** (`ADR-002`). If player does not exist → roll back and return `404 Not Found` (`PLAYER_NOT_FOUND`).
     - Acquire `SELECT ... FOR UPDATE` on `wallets` (`player_id = playerId`) **second** (`ADR-002`).
  3. **Two-Tier Deduplication Check (`BR-WG-2`):**
     - **Tier 1 (`idempotency_records`, non-expired 24h) FIRST:** Look up `(wallet_id, idempotency_key)` where `expires_at > now`.
       - If found with matching canonical request hash `SHA-256(PAYOUT|amount.scale2|gameId|externalReferenceId)` → commit and return `200 OK` with stored response (`replaySource = idempotency_record`, zero balance mutation).
       - If found with different request hash → roll back and return `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`).
     - **Tier 2 (`ledger_entries`, permanent) SECOND:** Look up `(wallet_id, external_reference_id, PAYOUT)`.
       - If found with identical `(amount, gameId)` → commit and return `200 OK` with reconstructed original settled transaction (`replaySource = permanent_ledger`, zero balance mutation — even after 24h and regardless of `player.status` or settlement window).
       - If found with different `amount` or `gameId` → roll back and return `409 Conflict` (`EXTERNAL_REFERENCE_CONFLICT`).
  4. **New-Payout Status, Prior-Wager & Settlement Window Checks (`BR-WG-3`):**
     - Allowlist `player.status IN (ACTIVE, SELF_EXCLUDED)` (any other future non-eligible status → roll back and return `403 FORBIDDEN`).
     - Look up prior settled `WAGER` in `ledger_entries` by `(wallet_id, external_reference_id, WAGER)`:
       - If absent → roll back and return `422 Unprocessable Entity` (`WAGER_NOT_FOUND`).
       - If present but `!wagerEntry.gameId.equals(gameId)` → roll back and return `409 Conflict` (`GAME_MISMATCH`) *(reached only because `gameId` already passed service-level `allowedGameIds` authorization in Step 1)*.
     - **Bounded Mid-Round Self-Exclusion Window (`TM-H4`):** If `player.status == SELF_EXCLUDED`, verify `now <= wagerEntry.createdAt + selfExcludedPayoutWindow` (default `48 hours`, configurable via `casino.wallet.self-excluded-payout-window-hours`). If exceeded → roll back and return `422 Unprocessable Entity` (`PAYOUT_WINDOW_EXPIRED`).
     - Do **not** alter `player.status`.
  5. **Atomic Commit:**
     - Increment `wallet.balance`, append immutable `PAYOUT` row to `ledger_entries` (storing `gameId`, `externalReferenceId`, `idempotencyKey`), upsert/renew `idempotency_records` (`expires_at = now + 24h`), commit, and return `200 OK` (`Cache-Control: no-store`).

### 2.3 Game-Service Read-Only Reconciliation Lookup (`GET /v1/internal/wallets/{playerId}/ledger-entries`)
- **Endpoint:** `GET /v1/internal/wallets/{playerId}/ledger-entries`
- **Purpose:** Allows a trusted game service's reconciliation sweeper to verify whether an ambiguous timed-out `WAGER` (or `PAYOUT`) actually committed on `casino` **without** blindly re-POSTing `WAGER` (which could cause surprise late debits after a crashed or failed spin).
- **Authentication & Authorization:** Same isolated `@Order(1)` per-service RS256 Service JWT (`ROLE_GAME_SERVICE`, no CORS, no browser cookies) and pre-DB exact `allowedGameIds` check as `WAGER` and `PAYOUT`. Player JWTs (`aud = casino-api`) and unauthenticated callers are always rejected (`401 UNAUTHORIZED`).
- **Path Parameters:**
  - `playerId` (UUID, required). Malformed non-UUID values MUST return `400 Bad Request` (`VALIDATION_ERROR`), never `500`.
- **Headers:**
  - **No `Idempotency-Key` required** (read-only `GET` operation).
  - `X-Correlation-Id` (optional, pattern `^[A-Za-z0-9._-]{1,128}$`; if missing or invalid, silently replaced with a generated UUID — never `400` — echoed in the `X-Correlation-Id` response header, `TM-L3`).
- **Required Query Parameters (Strict Regexes — No Silent `.trim()`):**

| Parameter | Type | Required | Rules / Constraints |
| --- | --- | --- | --- |
| `externalReferenceId` | String | Yes | Pattern `^[A-Za-z0-9._:/-]{1,128}$` (1–128 printable ASCII chars); round/bet identifier to look up |
| `type` | Enum | Yes | Strictly `WAGER` or `PAYOUT` (`DEPOSIT`, `WITHDRAWAL`, missing, or invalid values MUST be rejected with `400 VALIDATION_ERROR`) |
| `gameId` | String | Yes | Pattern `^[a-z0-9][a-z0-9-]{0,63}$`; MUST be in the calling service's exact `allowedGameIds` list (checked **strictly before any DB query**, returning `403 GAME_ACCESS_DENIED` if unauthorized) |

- **Processing Semantics (Strict Evaluation Order):**
  1. **Edge Auth, Rate Limit & Input Validation (Pre-DB, No Locks):**
     - Authenticate per-service RS256 Service JWT (`401 UNAUTHORIZED` on failure).
     - Enforce separate post-auth per-`serviceId` `LOOKUP` rate limit (`600 req/min` default, distinct from `WAGER` and `PAYOUT` budgets → `429 RATE_LIMIT_EXCEEDED` with `Retry-After`) and Resilience4j semaphore bulkhead (`60%` of HikariCP max pool → `503 SERVICE_UNAVAILABLE`).
     - Validate `{playerId}` UUID and required query parameters `externalReferenceId`, `type ∈ {WAGER, PAYOUT}`, and `gameId` (`400 VALIDATION_ERROR` on missing or malformed values, never `500`).
     - Enforce per-service exact `allowedGameIds` authorization **before** any DB query (`403 GAME_ACCESS_DENIED` if unauthorized — prevents player/round existence oracles, `TM-H2`).
  2. **Lock-Free Read-Only Query (`@Transactional(readOnly = true)`, Zero `FOR UPDATE` Locks):**
     - Resolve the player's wallet by `{playerId}` without acquiring row locks. If the player does not exist → return `404 Not Found` (`PLAYER_NOT_FOUND`, `Cache-Control: no-store`).
     - Query `ledger_entries` via `uq_ledger_entries_wallet_ext_ref_type` for `(wallet_id, external_reference_id, type)`.
     - If no row exists **or** `!entry.gameId.equals(gameId)` (whether owned by another service or by the same service under a different game) → return `404 Not Found` (`LEDGER_ENTRY_NOT_FOUND`, `Cache-Control: no-store`) so cross-game or cross-service entry existence is never leaked.
     - On match → return `200 OK` (`Cache-Control: no-store`) with `WalletTransactionResponse` (`transactionId`, `walletId`, `type`, `amount`, `balanceAfter`, `createdAt`, `externalReferenceId`, `gameId`) regardless of whether the player is `ACTIVE` or `SELF_EXCLUDED`.

### 2.4 Transaction History Visibility & Filtering (`GET /v1/wallets/me/transactions`)
- **Backward-Compatible Extension of `specs/wallet.md §2.4`:**
  - `TransactionType` enum expands from `{DEPOSIT, WITHDRAWAL}` to `{DEPOSIT, WITHDRAWAL, WAGER, PAYOUT}`.
  - Optional query parameter `type` accepts any of `DEPOSIT`, `WITHDRAWAL`, `WAGER`, `PAYOUT`. When omitted, all four types are returned newest-first (`createdAt DESC`).
  - Each transaction item includes two optional/nullable metadata fields:
    - `gameId`: string or `null` (`null` for `DEPOSIT` and `WITHDRAWAL`; populated for `WAGER` and `PAYOUT`).
    - `externalReferenceId`: string or `null` (`null` for `DEPOSIT` and `WITHDRAWAL`; populated for `WAGER` and `PAYOUT`).
  - Existing pagination (`page`, `pageSize`), date-range filtering (`from`, `to`, `400 INVALID_DATE_RANGE`), and `SELF_EXCLUDED` (`403`) rules remain unchanged.

### 2.5 Public Key Discovery (`GET /.well-known/jwks.json`)
- **Purpose:** Enables game services (`slot-engine` and future services) to verify player RS256 Bearer JWTs statelessly (`ADR-003`, `ADR-006` D2) without sharing private signing material or calling `casino` on every read request.
- **Access:** Public, unauthenticated (`security: []`), read-only `GET`, protected by a per-IP rate limit of **`120 req/min`** (`429 RATE_LIMIT_EXCEEDED`). Non-`GET` requests (`POST`, `PUT`, `PATCH`, `DELETE`) are rejected fail-closed: unauthenticated non-`GET` returns `401 Unauthorized` (`UNAUTHORIZED`) via Spring Security, and authenticated non-`GET` returns `405 Method Not Allowed` (`METHOD_NOT_ALLOWED`).
- **Response (`200 OK` / `304 Not Modified`, `application/json`):** Standard RFC 7517 JWK Set (`{ "keys": [ ... ] }`) containing the active RSA player access-token public key(s) with `kty: "RSA"`, `use: "sig"`, `alg: "RS256"`, deterministic RFC 7638 SHA-256 thumbprint `kid`, `n`, and `e`. Emits `ETag` (supporting conditional `If-None-Match` → `304 Not Modified`) and `Cache-Control: public, max-age=300, stale-while-revalidate=60`. Must never include private key parameters (`d`, `p`, `q`, `dp`, `dq`, `qi`) or internal service keys.

---

## 3. Business Rules

- **BR-WG-1 (Trusted Game-Service Boundary & Pre-DB `allowedGameIds` Authorization):**
  - Player browsers and player RS256 JWTs (`aud = casino-api`) MUST NEVER be authorized to call `/v1/internal/wallets/**`. These routes run on an isolated `@Order(1)` `SecurityFilterChain` (CORS disabled, CSRF disabled, no cookie auth) requiring a short-lived per-service RS256 Service JWT (`aud = casino-wallet-internal`, `ROLE_GAME_SERVICE`).
  - Each registered service has an explicit, exact `allowedGameIds` allowlist checked **before** any DB query or row lock. Unauthorized `gameId`s return `403 Forbidden` (`GAME_ACCESS_DENIED`), preventing player or round existence oracles (`TM-H2`).
- **BR-WG-2 (Two-Tier Permanent Ledger Deduplication — Closing the 24h `ADR-002` Purge Trap):**
  - Unlike player `DEPOSIT`/`WITHDRAWAL` (where expired `Idempotency-Key` values may be reused as new transactions after 24 hours per `specs/wallet.md §5` and `V2`), `WAGER` and `PAYOUT` carry a mandatory, permanent `externalReferenceId`.
  - `(wallet_id, external_reference_id, type)` MUST be permanently unique on `ledger_entries` (partial unique index `WHERE external_reference_id IS NOT NULL`).
  - Deduplication always executes in strict order: **Tier 1 (`idempotency_records`, non-expired 24h) FIRST → Tier 2 (`ledger_entries` by `(wallet_id, external_reference_id, type)`) SECOND**.
  - Replaying a `WAGER` or `PAYOUT` with matching canonical payload returns `200 OK` with the original settled transaction (`transactionId`, `balanceAfter`, `createdAt`) both **within 24 hours** and **after 24 hours** (even after `idempotency_records` cleanup).
  - Reusing a non-expired `Idempotency-Key` with a different `(type, amount, gameId, externalReferenceId)` returns `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`). Reusing `(wallet_id, externalReferenceId, type)` with a different `amount` or `gameId` returns `409 Conflict` (`EXTERNAL_REFERENCE_CONFLICT`).
  - Callers MUST use distinct `Idempotency-Key` values across `WAGER` and `PAYOUT` for the same round (e.g., `wager:{roundId}` vs. `payout:{roundId}`).
- **BR-WG-3 (Mid-Round Self-Exclusion Settlement, Prior-Wager Invariant & Bounded Window — Extending `AC-SE-8`):**
  - **`WAGER`:** Deduplication runs **before** checking `player.status == ACTIVE` so an already-committed `WAGER` replay returns `200 OK` with zero balance mutation (preventing stranded stakes on a timeout + self-exclusion race). Any **new** `WAGER` for a `SELF_EXCLUDED` player fails closed with `403 Forbidden` (`SELF_EXCLUDED`, `clearRefreshCookie = false`).
  - **`PAYOUT` Prior-Wager Invariant:** A new `PAYOUT` MUST match an existing settled `WAGER` ledger entry for `(wallet_id, externalReferenceId)`. If no prior `WAGER` exists → `422 Unprocessable Entity` (`WAGER_NOT_FOUND`). If a prior `WAGER` exists under a different `gameId` → `409 Conflict` (`GAME_MISMATCH`).
  - **`PAYOUT` Bounded Self-Exclusion Settlement Window (`TM-H4`):** If a player self-excludes *after* a `WAGER` was accepted and *before* `PAYOUT` arrives, a trusted game-service `PAYOUT` referencing that existing settled `WAGER` MUST succeed (`200 OK`) provided `now <= wager.createdAt + 48h` (configurable via `casino.wallet.self-excluded-payout-window-hours`). If the window has elapsed for a new `PAYOUT`, reject with `422 Unprocessable Entity` (`PAYOUT_WINDOW_EXPIRED`). The player remains `SELF_EXCLUDED`.
- **BR-WG-4 (Deadlock-Free Lock Ordering, Non-Negative Balance & Deterministic Time):**
  - All `WAGER` and `PAYOUT` transactions MUST acquire `SELECT ... FOR UPDATE` on `players` **first** and `wallets` **second** (`ADR-002`), preserving global deadlock freedom with self-exclusion and player wallet mutations.
  - Balance can never drop below `0.00` (service check + PostgreSQL `CHECK (balance >= 0)`), currency remains strictly `PLAY` (`CHECK (currency = 'PLAY')`), and all ledger amounts remain strictly positive (`CHECK (amount > 0)`).
  - Database `lock_timeout` (`55P03`), deadlock (`40P01`), or HikariCP pool exhaustion MUST roll back cleanly (leaving no ledger entry or idempotency tombstone) and map to `503 Service Unavailable` (`SERVICE_UNAVAILABLE`).
  - All timestamps, 24-hour idempotency checks, and 48-hour settlement-window checks MUST use the injected `java.time.Clock` bean.
- **BR-WG-5 (Player Transaction History Backward Compatibility):**
  - `WAGER` and `PAYOUT` entries appear in `GET /v1/wallets/me/transactions` alongside `DEPOSIT` and `WITHDRAWAL`, filterable via `type`.
  - `gameId` and `externalReferenceId` are nullable fields (`null` on `DEPOSIT`/`WITHDRAWAL`) so Phase 1 frontend clients continue operating without breaking changes.
- **BR-WG-6 (Strict Precision, Printable ASCII Patterns & Tiered Bounds):**
  - All monetary amounts use `BigDecimal` with scale `<= 2` (stored as `NUMERIC(19,2)`). Global bounds: `WAGER` `0.01`–`10,000.00`, `PAYOUT` `0.01`–`1,000,000.00`; services may additionally be configured with lower per-service `maxWagerAmount` / `maxPayoutAmount` caps. Violations return `400 Bad Request` (`VALIDATION_ERROR`). Zero-win rounds (`0.00`) do not invoke `PAYOUT`.
  - Strict printable ASCII input patterns (`TM-M4`): `Idempotency-Key` `^[\x21-\x7E]{8,128}$`, `externalReferenceId` `^[A-Za-z0-9._:/-]{1,128}$`, `gameId` `^[a-z0-9][a-z0-9-]{0,63}$`. Malformed `{playerId}` UUID path parameters or missing/malformed headers return `400 Bad Request` (`VALIDATION_ERROR`), never `500`. Request bodies exceeding `8 KB` (`8192` bytes) are rejected pre-deserialization with `413 Payload Too Large` (`PAYLOAD_TOO_LARGE`, `Cache-Control: no-store`, `TM-M1`).

---

## 4. Acceptance Criteria (Given-When-Then)

### AC-WG-1: Happy-Path `WAGER` Debit & `PAYOUT` Credit
- **Given** an `ACTIVE` Player has a `PLAY` wallet balance of `100.00`
- **When** a trusted game service authorized for `gameId = "classic-3reel"` submits `POST /v1/internal/wallets/{playerId}/wagers` for `2.50` with `externalReferenceId = "round-001"` and `Idempotency-Key: wager:round-001`
- **Then** `200 OK` returns `type = WAGER`, `amount = 2.50`, `balanceAfter = 97.50`, `gameId = "classic-3reel"`, `externalReferenceId = "round-001"`, and an immutable `WAGER` ledger entry is persisted
- **And when** the trusted game service subsequently submits `POST /v1/internal/wallets/{playerId}/payouts` for `12.50` with `gameId = "classic-3reel"`, `externalReferenceId = "round-001"`, and `Idempotency-Key: payout:round-001`
- **Then** `200 OK` returns `type = PAYOUT`, `amount = 12.50`, `balanceAfter = 110.00`, `gameId = "classic-3reel"`, `externalReferenceId = "round-001"`, and an immutable `PAYOUT` ledger entry is persisted.

### AC-WG-2: Insufficient Funds Rejected on `WAGER`
- **Given** an `ACTIVE` Player has a wallet balance of `1.00`
- **When** a trusted game service submits a `WAGER` of `2.50` with `externalReferenceId = "round-002"` and `Idempotency-Key: wager:round-002`
- **Then** `422 Unprocessable Entity` (`INSUFFICIENT_FUNDS`) is returned, the balance remains `1.00`, and no `WAGER` ledger entry or idempotency record is persisted.

### AC-WG-3: Concurrent `WAGER`s Never Overdraw
- **Given** an `ACTIVE` Player has a wallet balance of `10.00`
- **When** two concurrent `WAGER` requests of `8.00` each (distinct `externalReferenceId` and `Idempotency-Key` values) arrive simultaneously
- **Then** exactly one succeeds (`200 OK`, leaving `balanceAfter = 2.00`) and the other fails with `422 Unprocessable Entity` (`INSUFFICIENT_FUNDS`), and the wallet balance never drops below `0.00`.

### AC-WG-4: Two-Tier Idempotent Replay Within 24h AND Permanent Replay After 24h
- **Given** a `WAGER` of `5.00` (`externalReferenceId = "round-003"`, `gameId = "classic-3reel"`, `Idempotency-Key: wager:round-003`) succeeded with `transactionId = T1` and `balanceAfter = 95.00`
- **When** the exact same `WAGER` is replayed **within 24 hours**
- **Then** Tier 1 (`idempotency_records`) returns `200 OK` with the original response (`transactionId = T1`, `balanceAfter = 95.00`) without debiting again
- **And when** the clock advances beyond 24 hours and the scheduled cleanup purges `idempotency_records`, and the same `WAGER` (`externalReferenceId = "round-003"`, `gameId = "classic-3reel"`, `amount = 5.00`, whether with the same or a new `Idempotency-Key`) is replayed
- **Then** Tier 2 (`ledger_entries`) returns `200 OK` with the original settled transaction (`transactionId = T1`, `balanceAfter = 95.00`) without debiting a second time (and the same guarantee holds identically for `PAYOUT`).

### AC-WG-5: Payload Mismatch on Replay Returns `409 Conflict`
- **Given** a `WAGER` of `5.00` (`externalReferenceId = "round-004"`, `gameId = "classic-3reel"`, `Idempotency-Key: wager:round-004`) already succeeded
- **When** a trusted game service reuses the active (non-expired) `Idempotency-Key: wager:round-004` with a different `type`, `externalReferenceId`, `gameId`, or `amount` (Tier 1 checked first)
- **Then** `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`) is returned and the wallet balance is unchanged
- **And when** a trusted game service submits another `WAGER` for `(playerId, externalReferenceId = "round-004")` with a new `Idempotency-Key` (or after 24h cleanup) and a different `amount = 10.00` OR a different authorized `gameId` (Tier 2)
- **Then** `409 Conflict` (`EXTERNAL_REFERENCE_CONFLICT`) is returned and the wallet balance is unchanged.

### AC-WG-6: Self-Excluded Player Rejected on New `WAGER` — Committed `WAGER` Replay Still Succeeds
- **Given** a Player has status `SELF_EXCLUDED` (or a concurrent self-exclusion commits before a new `WAGER` acquires the `players` row lock per `AC-SE-8`)
- **When** a trusted game service submits a **new** `WAGER` for that Player
- **Then** `403 Forbidden` (`SELF_EXCLUDED`, `clearRefreshCookie = false`) is returned, the wallet balance is unchanged, and no `WAGER` ledger entry is created
- **And given** a `WAGER` (`externalReferenceId = "round-006"`) was **already committed** while the Player was `ACTIVE` and the Player then self-excluded
- **When** the game service replays that exact same `WAGER`
- **Then** deduplication runs before the `ACTIVE` status check and returns `200 OK` with the original settled receipt and zero balance mutation.

### AC-WG-7: Mid-Round Self-Exclusion Settlement Succeeds Within Bounded Window (`48h`)
- **Given** an `ACTIVE` Player has balance `100.00` and a trusted game service successfully debits a `WAGER` of `5.00` (`gameId = "classic-3reel"`, `externalReferenceId = "round-005"`, leaving `balance = 95.00`)
- **And** the Player subsequently activates self-exclusion (`players.status = SELF_EXCLUDED`)
- **When** the trusted game service submits a `PAYOUT` of `25.00` for that same `(playerId, gameId = "classic-3reel", externalReferenceId = "round-005")` within the configured settlement window (`<= 48h` from `wager.createdAt`)
- **Then** `200 OK` is returned with `balanceAfter = 120.00`, the `PAYOUT` ledger entry is persisted, `settledWhileSelfExcluded = true` is logged/recorded, and `players.status` remains `SELF_EXCLUDED`.

### AC-WG-8: Unbacked `PAYOUT` Rejected (`422 WAGER_NOT_FOUND`)
- **Given** a Player (whether `ACTIVE` or `SELF_EXCLUDED`) has no settled `WAGER` ledger entry for `(walletId, externalReferenceId = "round-never-wagered")`
- **When** a trusted game service authorized for `gameId = "classic-3reel"` submits a `PAYOUT` of `50.00` with `externalReferenceId = "round-never-wagered"`
- **Then** `422 Unprocessable Entity` (`WAGER_NOT_FOUND`) is returned, the wallet balance is unchanged, and no `PAYOUT` ledger entry is persisted.

### AC-WG-9: Direct Player-JWT or Unauthenticated Caller Rejected
- **Given** an authenticated `ACTIVE` Player holds a valid RS256 player access token (`aud = casino-api`) and no trusted game-service JWT
- **When** the Player (or an unauthenticated caller) invokes `POST /v1/internal/wallets/{playerId}/wagers` or `/payouts`
- **Then** `401 Unauthorized` (`UNAUTHORIZED`) is returned on the isolated `@Order(1)` chain (with no CORS headers), and the wallet balance is unchanged.

### AC-WG-10: Transaction History Returns & Filters `WAGER` and `PAYOUT` Without Breaking Phase 1
- **Given** an authenticated `ACTIVE` Player has `DEPOSIT`, `WITHDRAWAL`, `WAGER`, and `PAYOUT` ledger entries
- **When** the Player calls `GET /v1/wallets/me/transactions` (unfiltered)
- **Then** all four transaction types are returned newest-first, with `gameId` and `externalReferenceId` populated on `WAGER`/`PAYOUT` and `null` on `DEPOSIT`/`WITHDRAWAL`
- **And when** the Player filters with `?type=WAGER` or `?type=PAYOUT` (optionally combined with `from`, `to`, `page`, `pageSize`)
- **Then** only matching entries of that type are returned with accurate `totalItems` and `totalPages`, and existing `?type=DEPOSIT` / `?type=WITHDRAWAL` queries behave identically to Phase 1.

### AC-WG-11: Precision, Bounds, Patterns, Malformed UUID/Header (`400`) & Oversized Body (`413`) Rejected
- **Given** a trusted game service submits a `WAGER` or `PAYOUT` with:
  - `amount = 0.00`, `-1.00`, `1.999`, or exceeding global or per-service `maxWagerAmount`/`maxPayoutAmount` caps, OR
  - missing or non-printable-ASCII `Idempotency-Key` (failing `^[\x21-\x7E]{8,128}$`), OR
  - invalid `gameId` (failing `^[a-z0-9][a-z0-9-]{0,63}$`) or `externalReferenceId` (failing `^[A-Za-z0-9._:/-]{1,128}$`), OR
  - a malformed non-UUID `{playerId}` path parameter (e.g., `/v1/internal/wallets/not-a-uuid/wagers`)
- **When** the request is processed
- **Then** `400 Bad Request` (`VALIDATION_ERROR`) is returned with RFC 7807 `ProblemDetail` (never `500`) and the wallet balance remains unchanged
- **And when** a request body to `/v1/internal/wallets/**` exceeds `8 KB` (`8192` bytes)
- **Then** it is rejected pre-deserialization with `413 Payload Too Large` (`PAYLOAD_TOO_LARGE`, `Cache-Control: no-store`) and the wallet balance remains unchanged.

### AC-WG-12: Lock Timeout & Pool Exhaustion Map to Retryable `503 Service Unavailable`
- **Given** another transaction holds the row lock on the target player/wallet beyond PostgreSQL's configured `lock_timeout` (`5000ms`), or the HikariCP bulkhead is exhausted
- **When** a `WAGER` or `PAYOUT` request fails to acquire the lock/connection
- **Then** the transaction rolls back cleanly (no ledger entry, no idempotency tombstone) and returns `503 Service Unavailable` (`SERVICE_UNAVAILABLE`).

### AC-WG-13: Public JWKS Endpoint Exposes RS256 Public Key with `ETag`, `304`, Caching, Method Guard & Rate Limit
- **Given** `casino` is running with its configured RS256 keypair (`ADR-003`, `ADR-006` D2)
- **When** any client calls `GET /.well-known/jwks.json` without authentication
- **Then** `200 OK` returns a valid RFC 7517 JWK Set containing the active RSA public key (`kty = RSA`, `use = sig`, `alg = RS256`, deterministic RFC 7638 `kid`, `n`, `e`) capable of verifying player JWTs issued by `/v1/auth/login`, containing zero private key material, with `ETag` and `Cache-Control: public, max-age=300, stale-while-revalidate=60`
- **And** a conditional `GET` with matching `If-None-Match` returns `304 Not Modified`
- **And** an unauthenticated non-`GET` request (`POST`, `PUT`, `PATCH`, `DELETE`) returns `401 Unauthorized` (`UNAUTHORIZED`), while an authenticated non-`GET` request returns `405 Method Not Allowed` (`METHOD_NOT_ALLOWED`)
- **And** exceeding `120 req/min` from a single IP returns `429 Too Many Requests` (`RATE_LIMIT_EXCEEDED`).

### AC-WG-14: Pre-DB `allowedGameIds` Authorization Prevents Player/Round Existence Oracles (`TM-H2`)
- **Given** a trusted game service (`serviceId = "slot-engine"`) is configured with `allowedGameIds = ["classic-3reel"]`
- **When** it submits a `WAGER` or `PAYOUT` with `gameId = "blackjack"` for **either** an existing `playerId` **or** a non-existent `playerId`
- **Then** `403 Forbidden` (`GAME_ACCESS_DENIED`) is returned immediately **before** any DB query or row lock (never `404 PLAYER_NOT_FOUND` or `422 WAGER_NOT_FOUND`), preventing player and round existence oracles.

### AC-WG-15: `PAYOUT` Cross-Game Mismatch Returns `409 GAME_MISMATCH` (`TM-H5`)
- **Given** a trusted game service (`serviceId = "slot-engine"`) is authorized for both `classic-3reel` and `fruit-5reel`
- **And** a settled `WAGER` exists for `(walletId, externalReferenceId = "round-007", gameId = "classic-3reel")`
- **When** `slot-engine` submits a `PAYOUT` for `(walletId, externalReferenceId = "round-007", gameId = "fruit-5reel")`
- **Then** `409 Conflict` (`GAME_MISMATCH`) is returned and the wallet balance is unchanged.

### AC-WG-16: Mid-Round Self-Exclusion `PAYOUT` Beyond Bounded Settlement Window Rejected (`TM-H4`)
- **Given** a Player placed a settled `WAGER` (`externalReferenceId = "round-008"`) at `T0` and subsequently self-excluded (`players.status = SELF_EXCLUDED`)
- **When** a trusted game service submits a new `PAYOUT` for `round-008` at `T0 + 48h + 1s` (past `casino.wallet.self-excluded-payout-window-hours = 48`)
- **Then** `422 Unprocessable Entity` (`PAYOUT_WINDOW_EXPIRED`) is returned and the wallet balance is unchanged
- **And** if a `PAYOUT` for `round-008` had **already** been settled within the 48h window, replaying that settled `PAYOUT` after 48h still returns `200 OK` via Tier 2 permanent deduplication without mutating balance.

### AC-WG-17: Read-Only Reconciliation Lookup Returns Settled `WAGER` / `PAYOUT` Without Locks (`add_readonly_lookup`)
- **Given** a Player (whether `ACTIVE` or `SELF_EXCLUDED`) has a settled `WAGER` (or `PAYOUT`) ledger entry for `gameId = "classic-3reel"` and `externalReferenceId = "round-009"`
- **When** a trusted game service authorized for `classic-3reel` calls `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId=round-009&type=WAGER&gameId=classic-3reel` (with no `Idempotency-Key` header)
- **Then** `200 OK` (`Cache-Control: no-store`) returns the exact `WalletTransactionResponse` (`transactionId`, `walletId`, `type`, `amount`, `balanceAfter`, `createdAt`, `externalReferenceId = "round-009"`, `gameId = "classic-3reel"`) under `@Transactional(readOnly = true)` with zero `FOR UPDATE` row locks and zero wallet mutation.

### AC-WG-18: Read-Only Lookup Returns Leak-Free `404 LEDGER_ENTRY_NOT_FOUND` on Absence or Cross-`gameId` Mismatch
- **Given** a trusted game service (`serviceId = "slot-engine"`) is authorized for both `classic-3reel` and `fruit-5reel`
- **And** a settled `WAGER` exists for `(playerId, externalReferenceId = "round-010", gameId = "classic-3reel")`
- **When** `slot-engine` queries `GET /v1/internal/wallets/{playerId}/ledger-entries` for either an absent `externalReferenceId = "round-missing"` (`gameId = "classic-3reel"`) OR the existing `externalReferenceId = "round-010"` with mismatched `gameId = "fruit-5reel"`
- **Then** `404 Not Found` (`LEDGER_ENTRY_NOT_FOUND`, `Cache-Control: no-store`) is returned identically in both cases, never leaking that an entry exists under another `gameId`
- **And when** `slot-engine` queries with an authorized `gameId` for a non-existent `{playerId}`
- **Then** `404 Not Found` (`PLAYER_NOT_FOUND`, `Cache-Control: no-store`) is returned.

### AC-WG-19: Read-Only Lookup Enforces Pre-DB `allowedGameIds` (`403`) & Rejects Player JWTs (`401`)
- **Given** a trusted game service (`serviceId = "slot-engine"`) has `allowedGameIds = ["classic-3reel"]`
- **When** `slot-engine` calls `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId=round-010&type=WAGER&gameId=blackjack` for either an existing or non-existent `playerId`
- **Then** `403 Forbidden` (`GAME_ACCESS_DENIED`, `Cache-Control: no-store`) is returned immediately **before** any DB query (preventing player/round existence oracles)
- **And when** an authenticated Player holding a valid RS256 player JWT (`aud = casino-api`) or an unauthenticated caller invokes `GET /v1/internal/wallets/{playerId}/ledger-entries`
- **Then** `401 Unauthorized` (`UNAUTHORIZED`, no CORS headers, `Cache-Control: no-store`) is returned on the isolated `@Order(1)` chain.

### AC-WG-20: Read-Only Lookup Rejects `DEPOSIT`/`WITHDRAWAL`, Missing/Malformed Params (`400`), & Enforces Separate `LOOKUP` Rate Limit (`429`) / Bulkhead (`503`)
- **Given** a trusted game service calls `GET /v1/internal/wallets/{playerId}/ledger-entries`
- **When** `type` is `DEPOSIT`, `WITHDRAWAL`, or invalid, OR any required query parameter (`externalReferenceId`, `type`, `gameId`) is missing or fails strict printable-ASCII regex validation, OR `{playerId}` is not a valid UUID
- **Then** `400 Bad Request` (`VALIDATION_ERROR`, `Cache-Control: no-store`, never `500`) is returned
- **And when** the service exceeds its separate `600 req/min` `LOOKUP` rate budget
- **Then** `429 Too Many Requests` (`RATE_LIMIT_EXCEEDED`, `Retry-After`) is returned without affecting its `WAGER` or `PAYOUT` rate budgets
- **And when** the internal DB bulkhead (`60%` of HikariCP max pool) is exhausted or DB is unavailable
- **Then** `503 Service Unavailable` (`SERVICE_UNAVAILABLE`, `Cache-Control: no-store`) is returned.

---

## 5. Non-Functional Requirements

- **Security & Privacy:**
  - Compliance is strictly fail-closed on new `WAGER`s (`403 SELF_EXCLUDED`), unauthorized `gameId`s (`403 GAME_ACCESS_DENIED` pre-DB), and lock/DB unavailability (`503 SERVICE_UNAVAILABLE`).
  - **Zero-PII / Zero-JWT Logging Rule (`TM-M3`):** Never log raw PII (`email`, `firstName`, `lastName`, `dateOfBirth`, `postcode`, `address`), player passwords, player JWTs, or game-service JWTs in structured logs, RFC 7807 error bodies, or OpenTelemetry spans.
  - All error responses conform to RFC 7807 `ProblemDetail` with machine-readable `errorCode`. The correlation ID is returned in the **`X-Correlation-Id` HTTP response header** (matching Phase 1 `GlobalExceptionHandler`, not inside the JSON `ProblemDetail` body). Incoming `X-Correlation-Id` headers are validated against `^[A-Za-z0-9._-]{1,128}$` with silent fallback to a freshly generated UUID when missing or invalid (never `400`, `TM-L3`).
- **Structured Audit-Log Allowlist (`TM-M3`):**
  - Every `WAGER`, `PAYOUT`, and read-only `LOOKUP` request emits a structured JSON audit log containing **only** fields from this explicit allowlist:
    `serviceId`, `jti`, `gameId`, `externalReferenceId`, `transactionId`, `transactionType`, `outcome`, `replaySource`, `settledWhileSelfExcluded`, `correlationId`, `traceId`, `spanId`.
- **Rate Limiting, Payload Cap & Bulkheading (`TM-M1`, `TM-M2`):**
  - Internal `/v1/internal/wallets/**` endpoints are excluded from per-IP `RateLimitFilter` (avoiding pod/container IP starvation) and instead enforce **post-auth per-`serviceId` rate limits** of **`600 req/min` default** with **separate `WAGER`, `PAYOUT`, and `LOOKUP` budgets** (`429 Too Many Requests`, `RATE_LIMIT_EXCEEDED`), so wager or reconciliation lookup spikes cannot starve payout settlement.
  - Request payloads on `/v1/internal/wallets/**` are capped at **`<= 8 KB` (`8192` bytes)** pre-deserialization (`413 Payload Too Large`, `PAYLOAD_TOO_LARGE`, `Cache-Control: no-store`).
  - Database access is protected by a Resilience4j semaphore bulkhead capped at **`60%` of HikariCP `maximum-pool-size`** and PostgreSQL session `lock_timeout = 5000ms`, mapping bulkhead/pool exhaustion or lock timeouts to retryable `503 SERVICE_UNAVAILABLE`.
  - `GET /.well-known/jwks.json` enforces a **per-IP rate limit of `120 req/min`** (`429 RATE_LIMIT_EXCEEDED`) alongside `ETag` (`304 Not Modified`) and `Cache-Control: public, max-age=300, stale-while-revalidate=60`.
  - Player-facing `/v1/wallets/me/deposits` and `/withdrawals` retain their `30 req/min` per-player rate limit (`AC-NFR-1`).
- **Observability:**
  - Propagate W3C Trace Context (`traceparent`) and `X-Correlation-Id` from calling game services into `casino`'s `WAGER`/`PAYOUT` spans.
  - Expose Micrometer counters/timers (`casino.wallet.game_transactions.total`, `casino.wallet.game_transactions.duration`) segmented by `operation`, `outcome`, `game_id`, and `caller_service`. Alert if `replaySource = permanent_ledger` > 0 (indicates retry past 24h).
- **Performance & Concurrency:**
  - Target `p99` internal DB transaction latency `< 150ms` (overall endpoint `< 250ms`), zero deadlocks under mixed concurrent workloads (`WAGER` + `PAYOUT` + `DEPOSIT` + `WITHDRAWAL` + `self-exclusion`).
- **Quality Gates (`AGENTS.md`):**
  - `./gradlew check` (Spotless, Error Prone, NullAway, ArchUnit, Testcontainers integration & concurrency tests, JaCoCo >= 85% line / 80% branch on `player`, `wallet`, `compliance`) and `./gradlew pitest` (>= 80% mutation score).

---

## 6. Slice Delivery Breakdown (Small Reviewable Slices)

Per `workflows/slice-delivery.md`, Slice 0 (`#103`) is decomposed into completed design artifacts followed by **three small, reviewable backend PR slices (<400 LOC each)** and final verification:

| Work Item ID | Summary | Priority | Owner Agent | Dependencies | Scope & Acceptance Criteria |
| --- | --- | --- | --- | --- | --- |
| **WI-S0-D1** | Author `ADR-006` (Wallet ↔ Game-Service Auth, Permanent Dedup & Mid-Round Payout) *(Done — Code Owner Approved 2026-12-16)* | `P0` | `architect` | This spec | Locked RS256 per-service JWTs, `/v1/internal/wallets/{playerId}/{wagers,payouts}`, two-tier dedup, mid-round `PAYOUT` settlement, and Threat Model (`TM-H1`..`TM-H5`, `TM-M1`..`TM-M5`) controls. |
| **WI-S0-D2** | Author `casino/openapi-internal-wallet.yaml` for `WAGER`, `PAYOUT` & JWKS *(Done — Split Spec Approved 2026-12-16)* | `P0` | `api-designer` | `WI-S0-D1` | Documented `POST /v1/internal/wallets/{playerId}/wagers`, `POST /v1/internal/wallets/{playerId}/payouts`, `GET /.well-known/jwks.json`, and RFC 7807 error codes (`GAME_ACCESS_DENIED`, `WAGER_NOT_FOUND`, `GAME_MISMATCH`, `PAYOUT_WINDOW_EXPIRED`, `EXTERNAL_REFERENCE_CONFLICT`). *(Phase 1 `openapi-phase-1.yaml` additive history diff scheduled in Slice S0-C alongside `casino/frontend` schema regen.)* |
| **WI-S0-A** | **Slice S0-A:** DB `V3` migration + `LedgerEntry`/`TransactionType` extension + `GET /.well-known/jwks.json` | `P0` | `backend-developer` | `WI-S0-D2` | • **Given** Flyway `V3__wallet_game_contract.sql` runs on PostgreSQL, **When** `ledger_entries` is inspected, **Then** nullable `game_id` and `external_reference_id` columns, `CHECK` constraints, and partial unique index `uq_ledger_entries_wallet_ext_ref_type` exist without breaking `DEPOSIT`/`WITHDRAWAL` (`V2`).<br>• **Given** `GET /.well-known/jwks.json` is called unauthenticated, **Then** `AC-WG-13` passes (RFC 7638 `kid`, `ETag`, `Cache-Control`, `120 req/min` per-IP rate limit, verifies issued player JWT). |
| **WI-S0-B** | **Slice S0-B:** Trusted game-service RS256 auth chain + `WAGER` debit with two-tier dedup | `P0` | `backend-developer` | `WI-S0-A` | • **Given** `@Order(1)` RS256 Service JWT chain + pre-DB `allowedGameIds` + per-`serviceId` rate limit are enforced, **Then** `AC-WG-9` and `AC-WG-14` pass.<br>• **Given** trusted game-service `WAGER` requests arrive, **Then** `AC-WG-1` (wager), `AC-WG-2`, `AC-WG-3`, `AC-WG-4` (Tier 1 & Tier 2), `AC-WG-5`, `AC-WG-6` (new rejected + committed replay succeeds), `AC-WG-11`, and `AC-WG-12` pass under Testcontainers. |
| **WI-S0-C** | **Slice S0-C:** `PAYOUT` credit (prior-wager, `GAME_MISMATCH`, 48h self-excluded window) + read-only `GET /ledger-entries` lookup + history filter & `openapi-phase-1.yaml` sync | `P0` | `backend-developer` | `WI-S0-B` | • **Given** trusted game-service `PAYOUT` requests arrive, **Then** `AC-WG-1` (payout), `AC-WG-4` (payout Tier 1 & Tier 2), `AC-WG-5`, `AC-WG-7` (mid-round self-exclusion within 48h), `AC-WG-8` (`WAGER_NOT_FOUND`), `AC-WG-11`, `AC-WG-12`, `AC-WG-15` (`GAME_MISMATCH`), and `AC-WG-16` (`PAYOUT_WINDOW_EXPIRED`) pass under Testcontainers.<br>• **Given** trusted game-service read-only `GET /v1/internal/wallets/{playerId}/ledger-entries` requests arrive, **Then** `AC-WG-17`, `AC-WG-18`, `AC-WG-19`, and `AC-WG-20` pass under Testcontainers.<br>• **Given** a player queries `GET /v1/wallets/me/transactions`, **Then** `AC-WG-10` passes and `openapi-phase-1.yaml` + `casino/frontend` types stay in sync. |
| **WI-S0-V1** | Verify Slice 0 test matrix, mutation score & security controls | `P0` | `qa-engineer` + `security-reviewer` | `WI-S0-C` | All `AC-WG-1`..`AC-WG-20` covered by automated tests, `./gradlew check` and `./gradlew pitest` green, and Security Reviewer advisory sign-off on auth boundary, audit-log allowlist, and compliance fail-closed guarantees. |

---

## 7. Resolved Design Decisions & Assumptions

All Stage 1 open questions have been **Resolved** via [`ADR-006`](../adr-006-wallet-game-contract.md), Code Owner confirmation (`2026-12-16`: `rs256_service_jwt`, `tiered_bounds`, `split_internal_spec`, `add_readonly_lookup`), and the Stage 2 Security Threat Model (`TM-H1`..`TM-H5`, `TM-M1`..`TM-M5`):

1. **[Resolved — `ADR-006` D1 & Code Owner `rs256_service_jwt`, 2026-12-16] Game-Service Authentication Mechanism:** Per-service **RS256 Service JWTs** (`Authorization: Bearer <service-jwt>`, `aud = casino-wallet-internal`, `iss = sub = <serviceId>`, `exp - iat <= 300s`, 60s TTL recommended, 30s skew, UUID `jti`) verified on an isolated `@Order(1)` `SecurityFilterChain` (`ROLE_GAME_SERVICE`, no CORS, no player JWTs), paired with pre-DB exact `allowedGameIds` authorization (`403 GAME_ACCESS_DENIED`, `TM-H2`).
2. **[Resolved — `ADR-006` D3 & Code Owner `split_internal_spec`, `add_readonly_lookup`, 2026-12-16] Endpoint Path Namespace & OpenAPI Split:** Locked to `POST /v1/internal/wallets/{playerId}/wagers`, `POST /v1/internal/wallets/{playerId}/payouts`, `GET /v1/internal/wallets/{playerId}/ledger-entries`, and `GET /.well-known/jwks.json`, documented in dedicated [`casino/openapi-internal-wallet.yaml`](../openapi-internal-wallet.yaml) (keeping player-facing `openapi-phase-1.yaml` clean for `casino/frontend`, with the additive `TransactionType` + nullable metadata diff applied in Slice S0-C).
3. **[Resolved — `ADR-006` D3 & Code Owner `add_readonly_lookup`, 2026-12-16] Separate `WAGER` + `PAYOUT` + Read-Only Lookup vs. `WAGER_AND_SETTLE`:** Expose **two uniform write primitives** (`WAGER` and `PAYOUT`) plus **one read-only reconciliation lookup** (`GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId=...&type=WAGER|PAYOUT&gameId=...`, `@Transactional(readOnly = true)`, zero `FOR UPDATE` locks, pre-DB `allowedGameIds`, leak-free `404 LEDGER_ENTRY_NOT_FOUND`). Combined net `WAGER_AND_SETTLE` remains rejected to preserve compliance-before-RNG ordering and uniform contracts across all game types.
4. **[Resolved — `ADR-006` §3.5 & `TM-H5`, 2026-12-16] Unbacked `PAYOUT` & Cross-Game Mismatch Status Codes:** Unbacked `PAYOUT` returns **`422 Unprocessable Entity` (`WAGER_NOT_FOUND`)**; `PAYOUT` with an authorized `gameId` that differs from the prior settled `WAGER`'s `gameId` returns **`409 Conflict` (`GAME_MISMATCH`)**; mid-round `SELF_EXCLUDED` `PAYOUT` past the `48h` window returns **`422 Unprocessable Entity` (`PAYOUT_WINDOW_EXPIRED`)** (`TM-H4`).
5. **[Resolved — `ADR-006` §3.5 & Code Owner `tiered_bounds`, 2026-12-16] Wager & Payout Amount Bounds:** Global bounds locked to `WAGER` `0.01`–`10,000.00` and `PAYOUT` `0.01`–`1,000,000.00` (`PLAY` credits, scale `<= 2`), with optional lower per-service `maxWagerAmount` and `maxPayoutAmount` caps.
6. **[Resolved — `ADR-006` D4 & §7, 2026-12-16] Cardinality of `externalReferenceId` (`1 WAGER : 0..1 PAYOUT`):** Permanent partial unique index `uq_ledger_entries_wallet_ext_ref_type` enforces at most one `WAGER` and at most one `PAYOUT` per `(wallet_id, external_reference_id)`. Future multi-leg games (e.g., blackjack split/double-down) scope `externalReferenceId` per bet leg (`{roundId}:leg-1`).
7. **[Resolved — `ADR-006` D6 & `TM-M1`, `TM-M2`, 2026-12-16] Rate Limiting, Payload Cap & Bulkheading on Game-Service Wallet & JWKS Endpoints:** `/v1/internal/wallets/**` is excluded from per-IP `RateLimitFilter` and enforces **per-`serviceId` rate limits (`600 req/min` default)** with separate `WAGER`, `PAYOUT`, and `LOOKUP` budgets (`429 RATE_LIMIT_EXCEEDED`), `<= 8 KB` (`8192` bytes) request body cap (`413 PAYLOAD_TOO_LARGE`), and a **`60%` HikariCP semaphore bulkhead** (`503 SERVICE_UNAVAILABLE`). `GET /.well-known/jwks.json` enforces **`120 req/min` per IP** (`429 RATE_LIMIT_EXCEEDED`).
8. **[Resolved — `ADR-006` D2 & `TM-M2`, `TM-L1`, 2026-12-16] JWKS `kid`, `ETag`, `304` & Caching Headers:** Single active RSA public key with deterministic RFC 7638 SHA-256 thumbprint `kid`, `ETag` (`If-None-Match` → `304`), and `Cache-Control: public, max-age=300, stale-while-revalidate=60` (multi-key rotation deferred to a future hardening slice).
