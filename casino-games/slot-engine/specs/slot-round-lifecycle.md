# Feature Specification (SDD) — Slot Round Lifecycle, Auth, Idempotency & Saga Reconciliation

**Role:** Business Analyst (`agents/01-discovery/business-analyst.md`)  
**Project:** `online-casino / casino-games/slot-engine`  
**Capability IDs:** `REQ-SL-001` – `REQ-SL-005`  
**Scope:** Slice 1 Core Engine (`slot-engine` Backend & `casino` Wallet Integration)  
**Date:** 2026-12-16  
**Status:** Ready for Architecture, API Design & QA Review  
**Related Documents:** [`../requirements-phase-1.md`](../requirements-phase-1.md), [`../concept-brief.md`](../concept-brief.md), [`math-pack-and-verification.md`](math-pack-and-verification.md), [`classic-3reel-and-ui.md`](classic-3reel-and-ui.md), [`../../../casino/specs/wallet-game-contract.md`](../../../casino/specs/wallet-game-contract.md), [`../../../casino/adr-006-wallet-game-contract.md`](../../../casino/adr-006-wallet-game-contract.md)

---

## 1. Overview, Business Goal & Trust Boundaries

### 1.1 Business Goal
Provide a server-authoritative, concurrency-safe, and compliance-first slot round execution engine (`slot-engine`) that accepts player spin requests, settles play-money (`PLAY`) wagers and winnings accurately against `casino`'s shared Wallet (`ADR-006` + Slice 0 read-only ledger lookup addendum), guarantees idempotent client retries without re-spinning or double-debiting, and recovers cleanly from transient network or service failures across multiple service replicas.

### 1.2 Trust & Isolation Boundaries

| Boundary | Rule |
| --- | --- |
| **Database Isolation** | `slot-engine` owns a dedicated PostgreSQL database (`slot_engine`), dedicated least-privilege runtime database credentials, and independent migrations. It never accesses `casino`'s database directly. |
| **Player Browser → `slot-engine`** | Public endpoints live strictly under `/v1/slots/{gameId}/...` and authenticate players statelessly using `casino`'s RS256 player access token (`aud = casino-api`) verified via cached `GET /.well-known/jwks.json`. |
| **`slot-engine` → `casino` Wallet** | Server-to-server calls to `/v1/internal/wallets/{playerId}/...` authenticate exclusively with `slot-engine`'s per-service RS256 Service JWT (`aud = casino-wallet-internal`, `iss = sub = slot-engine`, required `kid`, short TTL, UUID `jti`). Player JWTs are **never** forwarded to `casino`'s internal wallet endpoints. |
| **Real-Time Compliance Authority** | Because `slot-engine` validates player JWTs statelessly (`15m` token lifetime), `casino` remains the sole real-time fail-closed authority for self-exclusion (`POST .../wagers` rejects `SELF_EXCLUDED` with `403`, and the frontend fetches balance from `casino`'s `GET /v1/wallets/me`). |
| **Authoritative Outcome Authority** | All RNG draws, symbol stop selections, payline/feature evaluations, and win totals execute exclusively on the `slot-engine` backend. Clients never compute outcomes or influence RNG. |

---

## 2. Public API Capabilities (`/v1/slots/{gameId}/...`) — `REQ-SL-001`

### 2.1 Endpoints & Responsibilities

| Capability | Route | Auth | Purpose & Behavioral Contract |
| --- | --- | --- | --- |
| **Game Configuration** | `GET /v1/slots/{gameId}/config` | Player RS256 JWT | Returns the active game's player-facing metadata: `gameId`, display name, active `mathVersion`, theoretical RTP (basis points / percentage), grid dimensions, fixed payline definitions, symbol definitions, paytable (credit values), allowed `coinValuesMinorUnits`, `defaultCoinValueMinorUnits`, `costInCredits`, min/max total bet, `maxWinMultiplier`, and UI `presentation` hints. Returns `404 GAME_NOT_FOUND` for unknown or inactive `gameId`. |
| **Play a Round (Spin)** | `POST /v1/slots/{gameId}/rounds` | Player RS256 JWT | Executes a single play-money slot spin for the authenticated player. Requires an `Idempotency-Key` header (8–128 printable non-whitespace ASCII characters) and a bet selection (`coinValueMinorUnits` matching an allowed coin value for `gameId`, producing `totalBetMinorUnits = coinValueMinorUnits * costInCredits` within game min/max bounds). Returns the persisted round outcome (`200 OK` on `SETTLED` or `PAYOUT_PENDING`; `202 Accepted` or `409 ROUND_IN_PROGRESS` on in-flight idempotent replay). |
| **Retrieve Specific Round** | `GET /v1/slots/{gameId}/rounds/{roundId}` | Player RS256 JWT | Returns the persisted state and outcome script (`steps[]`) for `roundId` **strictly if it belongs to the authenticated player and `gameId`**. Any lookup for another player's `roundId`, a mismatched `gameId`, or a non-existent `roundId` returns `404 ROUND_NOT_FOUND` (preventing cross-player round existence oracles). |
| **Recover Latest Round** | `GET /v1/slots/{gameId}/rounds/latest` | Player RS256 JWT | Returns the authenticated player's most recently created round for `gameId` (including `SETTLED`, `PAYOUT_PENDING`, `INITIATED`, `WAGER_UNKNOWN`, `FAILED`, or `RECONCILIATION_REQUIRED`) so the UI can recover state cleanly after refresh or reconnect. When the player has never initiated a round for `gameId`, returns `204 No Content` (empty recovery state). |

### 2.2 Explicit Balance Fields on Round Responses
To prevent the frontend from ever displaying an uncredited or fabricated wallet balance:
- `balanceAfterWager`: Decimal (`PLAY`, scale 2), nullable — `null` only before `WAGER` confirmation (`INITIATED`, `WAGER_UNKNOWN`, or pre-debit `FAILED`); populated with `casino`'s exact `WAGER` `balanceAfter` once the wager is confirmed.
- `balanceAfterPayout`: Decimal (`PLAY`, scale 2), **explicitly nullable**:
  - For a losing round (`totalWin == 0.00`, `status = SETTLED`): equals `balanceAfterWager`.
  - For a settled winning round (`totalWin > 0.00`, `status = SETTLED`): populated with `casino`'s exact `PAYOUT` `balanceAfter`.
  - For any unsettled round (`PAYOUT_PENDING`, `INITIATED`, `WAGER_UNKNOWN`, `FAILED`, `RECONCILIATION_REQUIRED`): MUST be `null` (the backend and UI must never fabricate `balanceAfterWager + totalWin` before `casino` confirms the payout).
- Every resolved round response also includes: `roundId`, `gameId`, `status`, `mathModelId`, `mathVersion`, `mathHash`, `totalBet`, `totalWin`, `currency` (`"PLAY"`), ordered `steps[]` script, `createdAt`, and `settledAt` (nullable).

---

## 3. Stateless RS256 Player Auth & JWKS Caching — `REQ-SL-002`

- **Stateless Verification:** `slot-engine` verifies every incoming player `Authorization: Bearer <token>` locally using public RSA key(s) fetched from `casino`'s `GET /.well-known/jwks.json`. Valid tokens must have `alg = RS256`, matching `kid`, `aud = casino-api`, valid `iss`, non-expired `exp` (evaluated against injected `Clock`), and valid player UUID `sub`.
- **Caching & Conditional Refresh:**
  - Cache JWKS in memory, honoring `Cache-Control` (`max-age=300`) and conditional `ETag` (`If-None-Match` → `304 Not Modified`) so `slot-engine` stays well below `casino`'s `120 req/min` per-IP JWKS rate limit.
  - On encountering a syntactically valid JWT carrying an unknown `kid`, trigger at most **one** bounded JWKS refresh per **30 seconds** (`<= 1/30s`) across the replica to support future key rotation without allowing unknown-`kid` traffic to DoS `casino`.
- **Fail-Closed Behavior:**
  - Missing, malformed, expired, wrong-audience, or bad-signature player tokens return `401 Unauthorized` (`UNAUTHORIZED`).
  - If `casino`'s JWKS endpoint is unreachable and `slot-engine` has **no valid cached key** (e.g., cold startup outage) or cannot cryptographically verify the signature due to JWKS unavailability, fail closed with `503 Service Unavailable` (`SERVICE_UNAVAILABLE`) — never bypass signature verification.
  - While a valid key remains cached within its lifetime, temporary `casino` JWKS slowness/unavailability does not interrupt verification of tokens signed with that cached key.

---

## 4. Client Idempotency & Active-Round Concurrency Guard — `REQ-SL-003`

### 4.1 Canonical Request Hash & Lookup-Before-Conflict Order
Every `POST /v1/slots/{gameId}/rounds` request persists `(playerId, gameId, clientIdempotencyKey)` together with a deterministic `requestHash = SHA-256(gameId, betAmount, future bet-mode options)`.

When a `POST /v1/slots/{gameId}/rounds` request arrives, `slot-engine` MUST evaluate **client idempotency lookup BEFORE checking the active-round uniqueness guard**:

| Case | Condition | Required Outcome |
| --- | --- | --- |
| **1. Payload Mismatch** | `(playerId, gameId, clientIdempotencyKey)` exists AND stored `requestHash != incoming requestHash` | `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`). No spin, no debit, no state change. |
| **2. Settled / Pending Replay** | `(playerId, gameId, clientIdempotencyKey)` exists AND `requestHash` matches AND `status IN {SETTLED, PAYOUT_PENDING}` | `200 OK` returning the persisted round payload verbatim (zero re-spin, zero RNG re-roll, zero re-debit). |
| **3. In-Flight Same-Key Replay** | `(playerId, gameId, clientIdempotencyKey)` exists AND `requestHash` matches AND `status IN {INITIATED, WAGER_UNKNOWN}` | Return `202 Accepted` or `409 Conflict` (`ROUND_IN_PROGRESS` — exact HTTP status locked by API Designer in `openapi.yaml`) including `roundId` and a `Retry-After` header so the client polls `GET /v1/slots/{gameId}/rounds/{roundId}` without minting a new `Idempotency-Key`. |
| **4. Failed Round Replay** | `(playerId, gameId, clientIdempotencyKey)` exists AND `requestHash` matches AND `status == FAILED` | Replay the persisted failure outcome (including its recorded error code/status, e.g., `422 INSUFFICIENT_FUNDS` or `403 SELF_EXCLUDED` or `503 SERVICE_UNAVAILABLE`). Never silently re-execute a failed spin under the same key; the client must mint a new `Idempotency-Key` for a new spin intent. |
| **5. Ops-Escalated Replay** | `(playerId, gameId, clientIdempotencyKey)` exists AND `requestHash` matches AND `status == RECONCILIATION_REQUIRED` | Return the persisted round (`status = RECONCILIATION_REQUIRED`) without re-debiting or re-rolling RNG. |
| **6. Distinct Key Active Conflict** | `(playerId, gameId, clientIdempotencyKey)` does NOT exist, AND another round for `(playerId, gameId)` exists in `{INITIATED, WAGER_UNKNOWN, PAYOUT_PENDING}` | `409 Conflict` (`ACTIVE_ROUND_IN_PROGRESS`). No new round created; existing active round untouched. |
| **7. New Round Allowed** | `(playerId, gameId, clientIdempotencyKey)` does NOT exist, AND no round for `(playerId, gameId)` is in `{INITIATED, WAGER_UNKNOWN, PAYOUT_PENDING}` | Create and commit durable round in `INITIATED` state and proceed to `WAGER`. |

### 4.2 Positive-Allowlist Active-Round Lock
- Concurrency protection MUST enforce at most one active round per `(playerId, gameId)` using a **positive allowlist** of active states: **`{INITIATED, WAGER_UNKNOWN, PAYOUT_PENDING}`**.
- Terminal and ops-escalated states — **`SETTLED`**, **`FAILED`**, and **`RECONCILIATION_REQUIRED`** — MUST be **excluded** from the active-round lock.
- **Business Reason:** If a single round halts at the 20-hour sweeper ceiling (`RECONCILIATION_REQUIRED`) awaiting operator investigation, the player MUST NOT be permanently locked out ("bricked") from placing future spins on that game.
- Rounds in **different** games (e.g., `classic-3reel` vs. a future 5-reel slot) do not block each other at the `slot-engine` active-round guard; concurrent balance safety across games is enforced by `casino`'s `players` → `wallets` lock order (`ADR-002`, `ADR-006`).

---

## 5. Saga State Machine, Wallet Settlement & Multi-Replica Sweeper — `REQ-SL-004` & `REQ-SL-005`

### 5.1 Slice 1 State Machine
Slice 1 supports exactly **six** lifecycle states (`AWAITING_ACTION` is explicitly deferred to Slice 6 and MUST NOT exist as an unused state in Slice 1):

```text
INITIATED ──(explicit WAGER reject / connect fail)──► FAILED
    │
    ├──(WAGER read timeout / mid-response reset)────► WAGER_UNKNOWN
    │                                                     │
    │                     ┌─(read-only lookup: NOT found)─┴──► FAILED
    │                     │
    │                     ├─(read-only lookup: FOUND + single-commit RNG, totalWin == 0)──► SETTLED
    │                     ├─(read-only lookup: FOUND + single-commit RNG, totalWin > 0)───► PAYOUT_PENDING
    │                     └─(unresolved at 20h sweeper halt)──────────────────────────────► RECONCILIATION_REQUIRED
    │
    ├──(WAGER 200 + single-commit RNG, totalWin == 0)─────────────────────────────────────► SETTLED
    │
    └──(WAGER 200 + single-commit RNG, totalWin > 0)──► PAYOUT_PENDING
                                                             │
                        ┌─(PAYOUT 200)───────────────────────┴──► SETTLED
                        └─(422 PAYOUT_WINDOW_EXPIRED or unresolved at 20h)────────────────► RECONCILIATION_REQUIRED
```

### 5.2 Execution & Persistence Rules
1. **Persist Before Remote Call / Zero Transactions Across HTTP:**
   - Persist and commit the `INITIATED` round record **before** sending any HTTP request to `casino`.
   - Never hold a database transaction or connection open while waiting for a remote HTTP call to `casino`.
2. **`WAGER` Debit Call (`wallet-wager` Resilience Policy):**
   - Calls `POST /v1/internal/wallets/{playerId}/wagers` using `slot-engine`'s RS256 Service JWT, `gameId`, `externalReferenceId = {roundId}`, `amount = totalBet`, and deterministic `Idempotency-Key: wager:{roundId}`.
   - Uses a dedicated `wallet-wager` resilience configuration (`1s` connect timeout, `3s` read timeout, up to 3 retries on transient `502`/`503`/`504`/`429`/connect/timeout honoring `429 Retry-After`; never retries `400`/`401`/`403`/`404`/`409`/`413`/`422`; ignores `4xx` business responses in circuit-breaker failure rate).
   - **Explicit rejections:**
     - `403 SELF_EXCLUDED` → mark round `FAILED` (recording failure code) and propagate `403 SELF_EXCLUDED` to the client so the SPA clears the session and broadcasts `SELF_EXCLUDED`.
     - `422 INSUFFICIENT_FUNDS` → mark round `FAILED` and return `422 INSUFFICIENT_FUNDS` to the client.
     - `400 VALIDATION_ERROR`, `403 GAME_ACCESS_DENIED`, `404 PLAYER_NOT_FOUND`, connection refused, circuit open, or exhausted explicit `503` → mark round `FAILED` and return the corresponding non-leaking error (`503 SERVICE_UNAVAILABLE` for upstream unavailability).
   - **Ambiguous outcome (read timeout or mid-response socket reset after synchronous retries exhaust):**
     - Outcome on `casino` is unknown (the debit may or may not have committed).
     - Transition round to `WAGER_UNKNOWN` (keeping the active-round guard intact) and return `202 Accepted` or `503` with `roundId` so the client/sweeper resolves cleanly without blindly marking `FAILED`.
3. **Read-Only `WAGER_UNKNOWN` Reconciliation (Slice 0 Addendum):**
   - The reconciliation sweeper MUST **never** blindly re-POST `WAGER` for a `WAGER_UNKNOWN` round (which could execute a surprise late debit minutes after a player thought a failed spin was cancelled).
   - Instead, the sweeper probes `casino` **read-only** via `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER&gameId={gameId}`:
     - **Found (`200 OK` with `WAGER` entry):** The wager was committed. Proceed to single-commit RNG evaluation (with `balanceAfterWager` from the returned ledger entry) and subsequent `PAYOUT` if `totalWin > 0`.
     - **Not Found (`404` / empty result):** The wager never committed on `casino`. Transition round to `FAILED` (releasing the player's active-round lock with zero balance impact).
     - **Transient Error (`5xx` / timeout / `429`):** Keep `WAGER_UNKNOWN`, increment retry backoff, and retry on next scheduled lease window up to the 20h halt ceiling.
4. **Single-Commit Server-Authoritative RNG Immutability:**
   - Once `WAGER` is confirmed, `slot-engine` loads the active immutable math pack (`mathVersion`, `mathHash`), evaluates the spin purely in memory using exact integer arithmetic, injected `RngPort`, and injected `Clock`, and produces `totalWin` and ordered `steps[]`.
   - `WAGER` confirmation (`balanceAfterWager`), RNG outcome (`steps[]`, `totalWin`), `mathModelId`/`mathVersion`/`mathHash`, and state transition to `PAYOUT_PENDING` (if `totalWin > 0`) or `SETTLED` (if `totalWin == 0`, with `balanceAfterPayout = balanceAfterWager`) MUST commit in **one atomic, state-guarded database update** (succeeding only if the round is still in `INITIATED` or `WAGER_UNKNOWN`).
   - If a concurrent worker or duplicate execution attempts to resolve an already-resolved round, the guarded update affects zero rows and discards the unpersisted evaluation.
   - **Invariant:** Once a round has transitioned out of `INITIATED`/`WAGER_UNKNOWN` into `PAYOUT_PENDING` or `SETTLED`, **no retry, API handler, or sweeper run may ever re-invoke `RngPort` or alter `steps[]`/`totalWin`**.
5. **Zero-Win Fast Path & `PAYOUT` Settlement (`wallet-payout` Resilience Policy):**
   - **Zero-Win (`totalWin == 0`):** Skip `POST .../payouts` completely. Round commits directly to `SETTLED` with `balanceAfterPayout = balanceAfterWager`.
   - **Winning Round (`totalWin > 0`):** Calls `POST /v1/internal/wallets/{playerId}/payouts` with `slot-engine`'s RS256 Service JWT, `gameId`, `externalReferenceId = {roundId}`, `amount = totalWin`, and deterministic `Idempotency-Key: payout:{roundId}`.
   - Uses a **separate** `wallet-payout` resilience configuration (`1s` connect timeout, `6s` read timeout — strictly greater than `casino`'s `5s` `lock_timeout` so `casino` surfaces deterministic `503` before client timeout — honoring `429 Retry-After`) so `WAGER` traffic spikes or breaker trips never starve `PAYOUT` settlement.
   - **On `200 OK`:** Persist `balanceAfterPayout` and `settledAt`, transition round to `SETTLED`, and return `200 OK`.
   - **On transient failure (`502`/`503`/`504`/`429`/timeout/circuit open):** Keep round in `PAYOUT_PENDING` with `balanceAfterPayout = null` and return `200 OK` containing the committed outcome (`status = PAYOUT_PENDING`, `steps[]`, `totalWin`, `balanceAfterWager`, `balanceAfterPayout = null`) so the UI can animate the win and poll `GET /v1/slots/{gameId}/rounds/{roundId}` while the sweeper settles asynchronously.
   - **Mid-round `SELF_EXCLUDED` settlement:** Per `ADR-006`, `casino` accepts `PAYOUT` for a `SELF_EXCLUDED` player within 48 hours of `wager.createdAt`. If `casino` returns non-retryable `422 PAYOUT_WINDOW_EXPIRED` (or `409 GAME_MISMATCH` / `422 WAGER_NOT_FOUND`), immediately halt retries and transition the round to `RECONCILIATION_REQUIRED` with `ERROR` alert.
   - **Payout conflicts:** `409 EXTERNAL_REFERENCE_CONFLICT`, `409 IDEMPOTENCY_KEY_CONFLICT` and `409 SETTLEMENT_CONFLICT` likewise halt retries on the first occurrence and transition the round to `RECONCILIATION_REQUIRED` with `ERROR` alert.
6. **Multi-Replica Leased Reconciliation Sweeper:**
   - Periodically scans for due rounds in `{WAGER_UNKNOWN, PAYOUT_PENDING}` whose retry window is due and whose lease has expired (evaluated via injected `Clock`).
   - Acquires an exclusive time-bounded lease per claimed row (skipping rows currently locked/leased by other replicas) and commits the lease **before** issuing any HTTP call to `casino`.
   - Enforces a bounded batch size and bounded concurrency bulkhead per replica so sweeper catch-up bursts never saturate `slot-engine`'s DB pool or `casino`'s rate limits.
   - Uses per-round exponential backoff (`30s` → `1m` → `2m` → `5m` → `15m` cap).
   - **Escalation thresholds (strictly `< 24h`):**
     - **> 1 hour** stuck in `WAGER_UNKNOWN` or `PAYOUT_PENDING` → emit structured `WARN` operational alert + increment stuck-round metric.
     - **>= 20 hours** unresolved → halt automatic retries, transition round to `RECONCILIATION_REQUIRED`, emit `ERROR` alert for manual operations triage (preserving a 4h margin before `casino`'s 24h idempotency purge and 28h margin before `casino`'s 48h self-exclusion payout window), and release the player's active-round guard.

---

## 6. Acceptance Criteria (Given-When-Then)

### AC-RND-1: Happy-Path Winning Spin (`WAGER` → Single-Commit RNG → `PAYOUT` → `SETTLED`)
- **Given** an authenticated `ACTIVE` Player with a `PLAY` wallet balance of `100.00`
- **And** `classic-3reel` is active with a coin value of `0.20` (`5` fixed lines → `totalBet = 1.00`)
- **When** the Player calls `POST /v1/slots/classic-3reel/rounds` with `Idempotency-Key: spin-win-001` and a winning outcome of `5.00` is rolled by `RngPort`
- **Then** `slot-engine` persists the round as `INITIATED` before calling `casino`, debits `1.00` via `POST /v1/internal/wallets/{playerId}/wagers` (`Idempotency-Key: wager:{roundId}`), atomically commits `balanceAfterWager = 99.00`, `steps[]`, `totalWin = 5.00`, `mathVersion`, `mathHash`, and `PAYOUT_PENDING`, then credits `5.00` via `POST /v1/internal/wallets/{playerId}/payouts` (`Idempotency-Key: payout:{roundId}`)
- **And** `200 OK` returns `status = SETTLED`, `totalBet = 1.00`, `totalWin = 5.00`, `balanceAfterWager = 99.00`, `balanceAfterPayout = 104.00`, non-empty `steps[]`, `mathVersion`, and `mathHash`.

### AC-RND-2: Happy-Path Losing Spin (`totalWin = 0.00`) Skips `/payouts`
- **Given** an authenticated `ACTIVE` Player with wallet balance `100.00`
- **When** the Player submits `POST /v1/slots/classic-3reel/rounds` (`totalBet = 1.00`) and `RngPort` produces `totalWin = 0.00`
- **Then** `slot-engine` debits `1.00` via `WAGER`, commits the round directly to `SETTLED` in the single atomic RNG commit, makes **zero** HTTP calls to `POST /v1/internal/wallets/{playerId}/payouts`
- **And** `200 OK` returns `status = SETTLED`, `totalWin = 0.00`, `balanceAfterWager = 99.00`, and `balanceAfterPayout = 99.00`.

### AC-RND-3: Game Config Retrieval & Unknown Game Rejection
- **Given** an authenticated `ACTIVE` Player calls `GET /v1/slots/classic-3reel/config`
- **When** `classic-3reel` is registered and loaded
- **Then** `200 OK` returns `gameId`, `mathModelId`, `mathVersion`, target RTP, grid dimensions, 5 fixed paylines, symbols, paytable, allowed `coinValuesMinorUnits`, `defaultCoinValueMinorUnits`, `costInCredits`, min/max total bet, `maxWinMultiplier`, and UI `presentation` hints
- **And when** the Player calls `GET /v1/slots/non-existent-game/config` or `POST /v1/slots/non-existent-game/rounds`
- **Then** `404 Not Found` (`GAME_NOT_FOUND`) is returned with no wallet interaction.

### AC-RND-4: Bet Input Validation Rejected Pre-Persistence
- **Given** an authenticated `ACTIVE` Player submits `POST /v1/slots/classic-3reel/rounds`
- **When** `coinValueMinorUnits` is not in `classic-3reel`'s allowed `coinValuesMinorUnits`, OR `Idempotency-Key` is missing or fails printable-ASCII length/pattern validation (`8..128` printable non-whitespace ASCII)
- **Then** `400 Bad Request` (`VALIDATION_ERROR`) is returned, no round row is persisted, and no HTTP call is made to `casino`.

### AC-RND-5: Stateless RS256 JWKS Auth, Bounded Unknown-`kid` Refresh & Fail-Closed `503`
- **Given** `slot-engine` verifies player RS256 JWTs locally using `casino`'s `GET /.well-known/jwks.json`
- **When** a request arrives without a Bearer token, or with an expired, malformed, wrong-audience, or invalid-signature JWT
- **Then** `401 Unauthorized` (`UNAUTHORIZED`) is returned with zero database writes or `casino` wallet calls
- **And when** multiple requests arrive within 30 seconds bearing unknown `kid` values
- **Then** `slot-engine` triggers at most **one** JWKS refresh to `casino` per 30-second window (returning `401` for still-unknown `kid`s)
- **And when** `casino`'s JWKS endpoint is unreachable and `slot-engine` holds no valid cached public key
- **Then** `slot-engine` fails closed with `503 Service Unavailable` (`SERVICE_UNAVAILABLE`).

### AC-RND-6: Player Ownership Isolation on `GET /rounds/{roundId}` & Recovery via `GET /rounds/latest`
- **Given** Player A owns settled round `R1` for `classic-3reel` and Player B has never played `classic-3reel`
- **When** Player A calls `GET /v1/slots/classic-3reel/rounds/{R1}` or `GET /v1/slots/classic-3reel/rounds/latest`
- **Then** `200 OK` returns `R1` with its exact `steps[]`, `balanceAfterWager`, and `balanceAfterPayout`
- **And when** Player B calls `GET /v1/slots/classic-3reel/rounds/{R1}`
- **Then** `404 Not Found` (`ROUND_NOT_FOUND`) is returned (never leaking Player A's round existence)
- **And when** Player B calls `GET /v1/slots/classic-3reel/rounds/latest`
- **Then** `204 No Content` is returned.

### AC-RND-7: Lookup-Before-Conflict Idempotent Replay on `SETTLED` & `PAYOUT_PENDING`
- **Given** Player A submitted `POST /v1/slots/classic-3reel/rounds` with `Idempotency-Key: spin-dup-001` and `coinValueMinorUnits = 20`, resulting in round `R2` in state `SETTLED` (or `PAYOUT_PENDING`)
- **When** Player A replays the exact same request (`Idempotency-Key: spin-dup-001`, `coinValueMinorUnits = 20`)
- **Then** `200 OK` returns the exact persisted round `R2` (identical `roundId`, `steps[]`, `totalWin`, `balanceAfterWager`, `balanceAfterPayout`), without returning `409 ACTIVE_ROUND_IN_PROGRESS`, without re-invoking `RngPort`, and without calling `casino` `WAGER` a second time.

### AC-RND-8: Client `Idempotency-Key` Payload Mismatch Returns `409 IDEMPOTENCY_KEY_CONFLICT`
- **Given** Player A already used `Idempotency-Key: spin-mismatch-001` on `classic-3reel` with `coinValueMinorUnits = 20`
- **When** Player A sends `POST /v1/slots/classic-3reel/rounds` with the same `Idempotency-Key: spin-mismatch-001` and a different `coinValueMinorUnits = 50`
- **Then** `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`) is returned (even if the earlier round is still active), with no new round created and no wallet call made.

### AC-RND-9: Same-Key Replay While In-Flight (`INITIATED` / `WAGER_UNKNOWN`) Returns `roundId` + `Retry-After`
- **Given** Player A has an in-flight round `R3` in state `INITIATED` or `WAGER_UNKNOWN` for `Idempotency-Key: spin-inflight-001`
- **When** Player A replays the exact same request with `Idempotency-Key: spin-inflight-001` and matching `requestHash`
- **Then** `slot-engine` returns `202 Accepted` (or `409 ROUND_IN_PROGRESS`, per `openapi.yaml`) containing `roundId = R3` and a `Retry-After` header, without starting a second wager or creating a second round.

### AC-RND-10: Replay on `FAILED` Round Replays Persisted Failure Without Re-Executing
- **Given** Player A's spin with `Idempotency-Key: spin-fail-001` transitioned to `FAILED` due to `422 INSUFFICIENT_FUNDS`
- **And** Player A subsequently deposits play-money credits into their wallet
- **When** Player A replays `POST /v1/slots/classic-3reel/rounds` with the same `Idempotency-Key: spin-fail-001`
- **Then** `slot-engine` replays the persisted failure (`422 INSUFFICIENT_FUNDS`) without debiting the wallet or spinning; a new spin succeeds only when Player A sends a new `Idempotency-Key`.

### AC-RND-11: Distinct Key While Active Round Exists Returns `409 ACTIVE_ROUND_IN_PROGRESS`
- **Given** Player A has an active round for `classic-3reel` in state `INITIATED`, `WAGER_UNKNOWN`, or `PAYOUT_PENDING`
- **When** Player A sends a concurrent `POST /v1/slots/classic-3reel/rounds` with a **different** `Idempotency-Key`
- **Then** `409 Conflict` (`ACTIVE_ROUND_IN_PROGRESS`) is returned, no second round is persisted, and no second `WAGER` call is sent to `casino`.

### AC-RND-12: Explicit `403 SELF_EXCLUDED` & `422 INSUFFICIENT_FUNDS` Fail Closed
- **Given** Player A submits a new spin on `classic-3reel`
- **When** `casino` responds to `POST /v1/internal/wallets/{playerId}/wagers` with `403 SELF_EXCLUDED`
- **Then** `slot-engine` marks the round `FAILED`, never invokes `RngPort`, never calls `PAYOUT`, and returns `403 Forbidden` (`SELF_EXCLUDED`) to the client (releasing the active-round lock)
- **And when** `casino` responds with `422 INSUFFICIENT_FUNDS`
- **Then** `slot-engine` marks the round `FAILED`, never invokes `RngPort`, never calls `PAYOUT`, and returns `422 Unprocessable Entity` (`INSUFFICIENT_FUNDS`) to the client.

### AC-RND-13: Ambiguous `WAGER` Timeout Transitions to `WAGER_UNKNOWN` & Reconciles Read-Only (Both Branches)
- **Given** `slot-engine` submits `WAGER` for round `R4` and all synchronous retries exhaust on read timeouts / mid-response socket resets
- **When** the synchronous request completes
- **Then** `R4` is persisted in state `WAGER_UNKNOWN` (not blindly `FAILED`), `RngPort` has **not** been invoked yet, and the player's active-round guard remains held
- **And when** the reconciliation sweeper runs and probes `casino` read-only via `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={R4}&type=WAGER&gameId=classic-3reel`:
  - **Branch A (Entry Found):** `slot-engine` executes single-commit RNG evaluation using the returned `balanceAfter` as `balanceAfterWager`, settles `PAYOUT` if `totalWin > 0` (or marks `SETTLED` directly if `totalWin == 0`), and never sends a duplicate `POST .../wagers`.
  - **Branch B (Entry Not Found):** `slot-engine` transitions `R4` to `FAILED` without sending any `POST .../wagers` (eliminating surprise late debits) and releases the player's active-round lock.

### AC-RND-14: Single-Commit RNG Immutability Across Retries & Sweeper Runs
- **Given** round `R5` confirmed its `WAGER` and atomically committed its RNG outcome (`steps[] = S1`, `totalWin = 10.00`, `status = PAYOUT_PENDING`)
- **When** the initial `PAYOUT` call fails transiently (`503`), and the client retries `POST /rounds` with the same `Idempotency-Key` AND the reconciliation sweeper later executes `PAYOUT`
- **Then** `RngPort` is invoked **exactly once** across the entire lifetime of `R5`, `steps[]` and `totalWin` remain byte-for-byte identical to `S1` / `10.00`, and `PAYOUT` is sent with deterministic `Idempotency-Key: payout:{R5}` until settled (`SETTLED`).

### AC-RND-15: Transient `PAYOUT` Failure Returns `PAYOUT_PENDING` (`balanceAfterPayout = null`) & Sweeper Settles Asynchronously
- **Given** a winning spin (`totalWin = 15.00`, `balanceAfterWager = 99.00`) commits `PAYOUT_PENDING` and `casino`'s `POST .../payouts` fails transiently (`503` / timeout)
- **When** the spin request returns to the client
- **Then** `200 OK` returns `status = PAYOUT_PENDING`, `totalWin = 15.00`, `balanceAfterWager = 99.00`, `balanceAfterPayout = null` (never fabricated as `114.00`), and full `steps[]`
- **And when** `casino` recovers and the sweeper claims `R6` and retries `POST .../payouts` (`Idempotency-Key: payout:{R6}`)
- **Then** `casino` credits `15.00`, `R6` transitions to `SETTLED` with `balanceAfterPayout = 114.00`, and subsequent `GET /v1/slots/classic-3reel/rounds/{R6}` returns `SETTLED` with `balanceAfterPayout = 114.00`.

### AC-RND-16: Mid-Round Self-Exclusion `PAYOUT` Succeeds Within 48h & Escalates on `422 PAYOUT_WINDOW_EXPIRED`
- **Given** Player A's `WAGER` for round `R7` committed while `ACTIVE`, `R7` committed a `20.00` win (`PAYOUT_PENDING`), and Player A subsequently self-excluded (`SELF_EXCLUDED`)
- **When** `slot-engine` (synchronously or via sweeper) submits `PAYOUT` for `R7` within `casino`'s 48-hour settlement window (authenticating solely with `slot-engine`'s RS256 Service JWT, with no player JWT)
- **Then** `casino` returns `200 OK`, `R7` transitions to `SETTLED`, and `balanceAfterPayout` reflects the credited `20.00`
- **And when** `casino` returns `422 PAYOUT_WINDOW_EXPIRED` for a delayed settlement beyond 48h
- **Then** the sweeper immediately halts retries, transitions `R7` to `RECONCILIATION_REQUIRED`, and emits an `ERROR` operational alert.

### AC-RND-17: Multi-Replica Sweeper Leasing Prevents Double Processing & 1h Alert / 20h Halt Never Bricks Player
- **Given** two `slot-engine` replicas run the reconciliation sweeper simultaneously against a due `PAYOUT_PENDING` round `R8`
- **When** both sweepers poll at the same instant
- **Then** exactly one replica acquires the lease and issues the outbound `casino` call while the second replica skips `R8`
- **And when** `Clock` advances past **1 hour** with `R8` still unresolved (`WAGER_UNKNOWN` or `PAYOUT_PENDING`)
- **Then** a structured `WARN` alert and stuck-round metric are emitted while automatic retries continue with exponential backoff
- **And when** `Clock` advances to **20 hours** with `R8` still unresolved
- **Then** automatic retries halt, `R8` transitions to `RECONCILIATION_REQUIRED` with an `ERROR` alert, and Player A can immediately start a **new** spin on `classic-3reel` (receiving `200 OK`, not `409 ACTIVE_ROUND_IN_PROGRESS`).

### AC-RND-18: Separate Resilience Policies Protect `PAYOUT` From `WAGER` Outage & Honor `429 Retry-After`
- **Given** `slot-engine` configures separate `wallet-wager` (`3s` read timeout) and `wallet-payout` (`6s` read timeout) resilience instances
- **When** `wallet-wager`'s circuit breaker opens due to upstream `WAGER` `503` failures
- **Then** `wallet-payout` remains closed and continues settling `PAYOUT_PENDING` rounds normally
- **And when** `casino` responds with `429 Too Many Requests` and a `Retry-After` header
- **Then** `slot-engine` honors `Retry-After` before retrying (and does not trip the breaker on `4xx` business errors such as `403`, `409`, `422`).

---

## 7. Deterministic Concurrency & Failure Scenarios (QA Verification Matrix)

QA Engineer (`agents/04-verify/qa-engineer.md`) MUST map these exact scenarios to deterministic automated tests (using `CountDownLatch` barriers, Testcontainers PostgreSQL, injected `Clock`, deterministic `RngPort`, and stubbed `casino` HTTP fault injection):

| Scenario ID | Concurrent / Fault Setup | Expected Deterministic Invariant | Maps To |
| --- | --- | --- | --- |
| **CONC-RND-1** | Two threads fire `POST /v1/slots/classic-3reel/rounds` for the same player & game at the same instant via `CountDownLatch`, using **distinct** `Idempotency-Key`s | Exactly 1 round succeeds (`200`); the other fails with `409 ACTIVE_ROUND_IN_PROGRESS`; exactly 1 `WAGER` call reaches `casino`. | `AC-RND-11` |
| **CONC-RND-2** | Two threads fire `POST /v1/slots/classic-3reel/rounds` for the same player & game at the same instant via `CountDownLatch`, using the **same** `Idempotency-Key` and identical bet | Zero `409 ACTIVE_ROUND_IN_PROGRESS`; exactly 1 `WAGER` debit and 1 `RngPort` invocation; second caller receives either `200 OK` (replay) or `202`/`409 ROUND_IN_PROGRESS` with the same `roundId`. | `AC-RND-7`, `AC-RND-9` |
| **CONC-RND-3** | Two threads fire `POST /rounds` with the **same** `Idempotency-Key` and **different** `coinValueMinorUnits` | Exactly one commits; the mismatched request receives `409 IDEMPOTENCY_KEY_CONFLICT`. | `AC-RND-8` |
| **CONC-RND-4** | Two sweeper worker instances poll simultaneously via `CountDownLatch` against the same due `PAYOUT_PENDING` / `WAGER_UNKNOWN` row | Lease lock ensures exactly 1 worker claims and calls `casino`; the other skips without error or duplicate HTTP call. | `AC-RND-17` |
| **CONC-RND-5** | Simulated crash/fault immediately after `WAGER` succeeds on `casino` (read timeout → `WAGER_UNKNOWN`), followed by sweeper read-only lookup returning `200` (found) vs. `404` (not found) | Found → single-commit RNG + settlement with zero duplicate `POST .../wagers`; Not found → `FAILED` with zero late `POST .../wagers`. | `AC-RND-13` |
| **CONC-RND-6** | Simulated concurrent attempt to commit RNG resolution twice for the same `roundId` | Guarded atomic update (`status IN {INITIATED, WAGER_UNKNOWN}`) commits once; second update affects 0 rows; persisted `steps[]`/`totalWin` never mutate. | `AC-RND-14` |
| **CONC-RND-7** | `WAGER` returns `200`, `PAYOUT` returns `503` (then `200` on sweeper run); client polls `GET /rounds/{roundId}` before and after sweeper | Before sweeper: `PAYOUT_PENDING`, `balanceAfterPayout = null`; after sweeper: `SETTLED`, `balanceAfterPayout = balanceAfterWager + totalWin`, `RngPort` called once. | `AC-RND-15` |
| **CONC-RND-8** | Advance injected `Clock` to `+61m` then `+20h01m` while `casino` continues returning `503` on `PAYOUT` | At `+61m`: `WARN` alert emitted, still `PAYOUT_PENDING`; at `+20h01m`: transitions to `RECONCILIATION_REQUIRED`, `ERROR` alert emitted, and a new spin with a fresh key succeeds (`200`). | `AC-RND-17` |

---

## 8. Non-Functional Requirements

- **Security & Zero-PII Logging:** Never log player JWTs, service JWTs, `Authorization` headers, or raw PII in structured logs, RFC 7807 `ProblemDetail` bodies, or OpenTelemetry spans. All errors use RFC 7807 `ProblemDetail` with machine-readable `errorCode` and echoed `X-Correlation-Id` response header (validated against `^[A-Za-z0-9._-]{1,128}$` with silent UUID fallback).
- **Rate Limiting:** Protect `POST /v1/slots/{gameId}/rounds` against runaway automated spin loops with a per-player rate limit (e.g., `120 req/min` per player, returning `429 RATE_LIMIT_EXCEEDED` with `Retry-After` and `RateLimit-*` headers; exact default confirmed in Architecture/API design).
- **Observability:** Propagate W3C `traceparent` and `X-Correlation-Id` to `casino`; emit bounded-cardinality Micrometer metrics for round outcomes (`status`, `game_id`), wallet call latency/outcomes (`operation`, `outcome`), JWKS refreshes, and sweeper backlog/escalation counts (`stuck_over_1h`, `reconciliation_required`). Never attach `playerId` or `roundId` as metric tags.
- **Deterministic Time:** All timestamps, JWT expiry checks, JWKS cache TTLs, sweeper lease expiry, retry backoff, and 1h/20h escalation checks MUST use an injected `Clock`.
- **Performance:** Target `p99` synchronous spin end-to-end latency `< 400ms` (including `casino` `WAGER` + in-memory RNG + `PAYOUT` on local/Docker network), with pure in-memory math evaluation `< 5ms`.
