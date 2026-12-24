# Feature Specification (SDD) — Play-Money Wallet

**Role:** Business Analyst (`agents/business-analyst.md`)  
**Project:** `online-casino / casino`  
**Feature:** Wallet Balance, Simulated Deposit, Simulated Withdrawal & Filterable Transaction History  
**Date:** 2026-12-11  
**Status:** Draft for Review

---

## 1. Overview & Business Goal

Every `ACTIVE` Player owns exactly one play-money Wallet (`currency = PLAY`, initialized at `0.00` upon registration). Players can view their balance, perform simulated **deposits** and **withdrawals** (no real payment rails or bank attachments), and inspect their immutable transaction history with pagination and optional filtering by type and date range.

Even though `PLAY` credits have no monetary value, the Wallet enforces production-grade ledger integrity, idempotency, and concurrency safety so it can reliably serve real-time casino games and virtual sports betting in Phases 2–5.

---

## 2. Operations & Rules

### 2.1 View Balance (`GET /v1/wallets/me`)
- Returns the authenticated `ACTIVE` Player's `walletId`, `playerId`, `balance` (`NUMERIC(19,2)`), `currency` (`PLAY`), and `updatedAt`.

### 2.2 Simulated Deposit (`POST /v1/wallets/me/deposits`)
- **Required Header:** `Idempotency-Key` (8–128 chars).
- **Amount:** Decimal with at most 2 fractional digits (`>= 1.00` and `<= 10,000.00`).
- **Atomicity:** Acquires `SELECT ... FOR UPDATE` on the Player's wallet row, checks `idempotency_records`, increments balance, appends an immutable `DEPOSIT` ledger entry, and stores the idempotency record in a single ACID transaction.

### 2.3 Simulated Withdrawal (`POST /v1/wallets/me/withdrawals`)
- **Required Header:** `Idempotency-Key` (8–128 chars).
- **Amount:** Decimal with at most 2 fractional digits (`>= 1.00` and `<= 10,000.00`, and `<= available balance`).
- **Atomicity:** Acquires `SELECT ... FOR UPDATE` on the Player's wallet row, checks `idempotency_records`, verifies `balance >= amount`, decrements balance, appends an immutable `WITHDRAWAL` ledger entry, and stores the idempotency record in a single ACID transaction.

### 2.4 Transaction History (`GET /v1/wallets/me/transactions`)
- Returns immutable ledger entries for the authenticated `ACTIVE` Player ordered **newest-first** (`createdAt DESC`, then `id DESC` so equal timestamps page stably).
- **Pagination:** `page` (default `0`, min `0`), `pageSize` (default `20`, min `1`, max `100`).
- **Optional Filters:**
  - `type`: `DEPOSIT` or `WITHDRAWAL`
  - `from`: ISO-8601 UTC timestamp (inclusive)
  - `to`: ISO-8601 UTC timestamp (inclusive)
  - Validation: if both `from` and `to` are provided and `from > to`, reject with `400 Bad Request` (`INVALID_DATE_RANGE`).

---

## 3. Business Rules

- **BR-WAL-1 (Strict Precision):** All amounts use `BigDecimal` with exact scale `2` (never `float`/`double`). More than 2 decimal places is rejected with `400 Bad Request`.
- **BR-WAL-2 (Never Negative):** Wallet balance can never drop below `0.00` (enforced in both service logic and PostgreSQL `CHECK (balance >= 0)`).
- **BR-WAL-3 (Idempotency with Conflict Detection):**
  - Replaying the same `Idempotency-Key` with the exact same `(operationType, amount)` returns the original `200 OK` response without re-applying the balance change.
  - Reusing an existing `Idempotency-Key` with a different `operationType` or `amount` is rejected with `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`).
- **BR-WAL-4 (Player Isolation & Active Status):** `playerId` is always derived from the verified RS256 JWT `sub`. A Player can never view or mutate another Player's wallet. `SELF_EXCLUDED` players are rejected with `403 Forbidden`.
- **BR-WAL-5 (Forward Compatibility):** Ledger schema supports future Phase 2+ transaction types (`WAGER`, `PAYOUT`) without breaking Phase 1 records.

---

## 4. Acceptance Criteria (Given-When-Then)

### AC-WAL-1: Deposit Credits Balance & Records Ledger Entry
- **Given** an authenticated `ACTIVE` Player has balance `100.00`
- **When** they submit a deposit of `250.00` with `Idempotency-Key: K1`
- **Then** `200 OK` returns `balanceAfter = 350.00` and a `DEPOSIT` ledger entry of `250.00` is persisted.

### AC-WAL-2: Deposit Idempotent Replay & Conflict Detection
- **Given** a deposit of `250.00` with `Idempotency-Key: K1` already succeeded
- **When** the same deposit (`250.00`, `K1`) is retried, it returns the original `200 OK` response without double-crediting
- **And** if `K1` is reused with `amount = 500.00`, it is rejected with `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`).

### AC-WAL-3: Withdrawal Debits Balance & Rejects Insufficient Funds
- **Given** an authenticated `ACTIVE` Player has balance `100.00`
- **When** they withdraw `60.00` with `Idempotency-Key: K2`, balance becomes `40.00` (`200 OK`)
- **And** when they attempt to withdraw `50.00` with `Idempotency-Key: K3`, it is rejected with `422 Unprocessable Entity` (`INSUFFICIENT_FUNDS`) and balance remains `40.00`.

### AC-WAL-4: Concurrent Withdrawals Never Overdraw
- **Given** an authenticated `ACTIVE` Player has balance `100.00`
- **When** two concurrent withdrawal requests of `80.00` each (distinct idempotency keys) arrive simultaneously
- **Then** exactly one succeeds (leaving `20.00`) and the other fails with `422 Unprocessable Entity` (`INSUFFICIENT_FUNDS`).

### AC-WAL-5: Invalid Precision or Out-of-Bounds Amount Rejected
- **Given** an authenticated `ACTIVE` Player submits `amount = 10.999`, `0.00`, `-5.00`, or `10000.01`
- **When** the deposit or withdrawal request is processed
- **Then** it is rejected with `400 Bad Request` (`VALIDATION_ERROR`) and the balance remains unchanged.

### AC-WAL-6: Filtered & Paginated Transaction History
- **Given** an authenticated `ACTIVE` Player has 3 `DEPOSIT` and 2 `WITHDRAWAL` entries across multiple timestamps
- **When** they query `GET /v1/wallets/me/transactions?type=DEPOSIT&from=...&to=...&page=0&pageSize=10`
- **Then** only matching `DEPOSIT` entries within the timestamp range are returned newest-first with accurate `totalItems` and `totalPages`.

### AC-WAL-7: Invalid Date Range Rejected
- **Given** an authenticated `ACTIVE` Player queries `/v1/wallets/me/transactions` with `from > to`
- **When** the request is processed
- **Then** `400 Bad Request` (`INVALID_DATE_RANGE`) is returned.

### AC-WAL-8: Self-Excluded Player Blocked from Wallet
- **Given** a Player has status `SELF_EXCLUDED`
- **When** they call any `/v1/wallets/me/**` endpoint
- **Then** `403 Forbidden` (`SELF_EXCLUDED`) is returned.

### AC-WAL-9: Concurrent Identical Idempotency Keys Apply Once
- **Given** an authenticated `ACTIVE` Player has balance `100.00`
- **When** two requests arrive simultaneously, both a deposit of `50.00` with the same `Idempotency-Key: K4`
- **Then** exactly one balance change is applied (balance becomes `150.00`, one `DEPOSIT` ledger entry), and both callers receive `200 OK` with the same `transactionId`.

---

## 5. Idempotency Key Retention

- Idempotency records are retained for **24 hours** from creation (`created_at`). A scheduled cleanup removes expired records.
- Replaying a key after its 24-hour retention is treated as a new request.
