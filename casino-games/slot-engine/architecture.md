# Slice 1 Architecture — `online-casino / casino-games/slot-engine`

**Role:** Software Architect (`agents/02-design/architect.md`)
**Work item:** `ai-task-board#107` (`WI-SE-002`, Todo/P0/architect), parent `ai-task-board#104`
**Status:** Review fixes applied 2026-12-17 (H1–H3, M1–M3, L1–L3, CR-1, CR-2, and iteration-2 follow-ups from the #107 review); ready
for Security Reviewer + Principal Developer gate. Per the brief for #107, the
Security/Principal zero-Critical/High gate is applied **by reviewers**; this document does
not claim that gate has passed. §17 lists the resolved review findings separately from the
remaining non-critical/non-high open tensions — no tension is silently resolved by invented semantics.
**Scope:** Slice 1 backend architecture for `REQ-SL-001`–`REQ-SL-005` and `REQ-MT-001`–`REQ-MT-003`
only. `REQ-MT-004` (Math Discovery ceremony process, WI-SE-005) and `REQ-UI-001`–`REQ-UI-005`
(frontend, WI-SE-004/011/012) are out of scope for this document; §11.6 names the exact hooks they consume.
**Date:** 2026-12-16 (review fixes 2026-12-17)
**Build gate note:** Code-owner decision 2026-12-16 — slots DESIGN runs parallel with #103
implementation. This design needs ADR-006 design only (landed via #52); the requirements body's
"Blocked by #103" is superseded **for this design slice**. Build slices (WI-SE-006…009) remain gated.

**Sources consumed (read, not modified):**

| Source | What this design takes from it |
| --- | --- |
| [`requirements-phase-1.md`](requirements-phase-1.md) | Slice 1 scope, NFRs, WI-SE-002 acceptance text |
| [`specs/slot-round-lifecycle.md`](specs/slot-round-lifecycle.md) | REQ-SL-001…005, AC-RND-1…18, CONC-RND-1…8 |
| [`specs/math-pack-and-verification.md`](specs/math-pack-and-verification.md) | REQ-MT-001…003, AC-MATH-1…11 |
| [`concept-brief.md`](concept-brief.md) | Panel-hardened decisions C1–C5/H1–H4, service shape |
| [`../../casino/adr-006-wallet-game-contract.md`](../../casino/adr-006-wallet-game-contract.md) | Wallet contract this design consumes: D1–D6, error matrix, client resilience policy (§5), degradation matrix |
| [`../../casino/specs/wallet-game-contract.md`](../../casino/specs/wallet-game-contract.md) | BR-WG-1…6, AC-WG-1…20 semantics (two-tier dedup, 48h window, pre-DB `allowedGameIds`, lookup) |

Existing platform conventions come from [`../../casino/architecture-phase-1.md`](../../casino/architecture-phase-1.md)
(feature packages, Flyway + `ddl-auto=validate`, injected `Clock`, RFC 7807 errors, ArchUnit fitness
rules) and workspace `AGENTS.md` (Java 21, Spring Boot 4.2.0, Gradle wrapper, `./gradlew check` gates).

---

## 1. Problem, Goals & Non-Functional Requirements

`casino` owns players, compliance, and the `PLAY` wallet, but has no playable game. `slot-engine` is
the first game service consuming ADR-006. Slice 1 must prove, end-to-end for `classic-3reel`: a player
spin is authenticated, idempotently accepted, debited, evaluated by certified math using exact integer arithmetic,
credited if it wins, and recoverable after crashes/timeouts/multi-replica contention from **every**
persisted state (including a crash immediately after the `INITIATED` commit) — with zero
double-debit, zero double-credit, zero RNG re-rolls, and zero fabricated balances.

| NFR | Target (source) |
| --- | --- |
| Consistency | Zero double-debit/credit; `balanceAfterPayout` never fabricated (§6.1). Casino guarantees permanent dedup after the 24h `idempotency_records` purge (ADR-006 D4). |
| Latency | `p99` synchronous spin < 400ms end-to-end; in-memory math kernel < 5ms (lifecycle §8). |
| Availability | Fail closed on auth/compliance/unverifiable-JWT (503); degraded async settlement via `PAYOUT_PENDING` + sweeper, never fail-open spin. |
| Concurrency | Deterministic safety for double-clicks, dual tabs, same/distinct idempotency keys, multi-replica sweepers (CONC-RND-1…8). |
| Security | Player JWTs verified locally, never forwarded; per-service RS256 Service JWT outbound; zero PII/tokens in logs/errors/spans; cross-player round oracle closed (§12). |
| Determinism | All time via injected `Clock`; all randomness via unbiased injected `RngPort` (ArchUnit-enforced). |
| Observability | W3C `traceparent` + validated `X-Correlation-Id` propagation; bounded-cardinality metrics (never `playerId`/`roundId` tags). |
| Math integrity | Exact `long` minor-unit kernel; certified math verified against the production evaluator by `./gradlew verifySlotMath` (§11). |

## 2. Context, Trust Boundaries & Requirement Coverage

```mermaid
flowchart LR
    Browser["Player Browser<br/>(casino/frontend, ADR-005 session)"]
    subgraph SE["slot-engine (new service)"]
        API["REST /v1/slots/{gameId}/...<br/>stateless RS256 player-JWT auth"]
        Saga["Round saga + game_rounds<br/>(dedicated slot_engine DB)"]
        Kernel["Pure Java math kernel<br/>+ two-artifact loader/validator"]
        Sweeper["Leased reconciliation sweeper"]
        API --> Saga --> Kernel
        Sweeper --> Saga
    end
    subgraph Casino["casino (ADR-006)"]
        JWKS["GET /.well-known/jwks.json"]
        Wallet["POST /v1/internal/wallets/{playerId}/wagers|payouts<br/>GET .../ledger-entries"]
    end
    DB[("PostgreSQL<br/>slot_engine database only")]
    Browser -- "Bearer player JWT (aud=casino-api)" --> API
    API -. "verify via cached JWKS" .-> JWKS
    Saga -- "Service JWT (aud=casino-wallet-internal)<br/>player JWT never forwarded" --> Wallet
    Sweeper -- "Service JWT: payout retry / read-only lookup" --> Wallet
    Saga --> DB
    Sweeper --> DB
```

Trust boundaries (REQ-SL-001/002, ADR-006 D1/D5):

1. **DB isolation:** `slot-engine` owns a dedicated `slot_engine` PostgreSQL database, its own
   least-privilege runtime user and Flyway migrations. It never reads/writes `casino` tables (§5, ADR-SL-01).
2. **Browser → slot-engine:** player RS256 JWT (`aud=casino-api`) verified locally via cached JWKS (§7).
3. **slot-engine → casino wallet:** per-service RS256 Service JWT (`aud=casino-wallet-internal`,
   `iss=sub=slot-engine`) only. Player JWTs are never forwarded — sweeper retries run after player
   token expiry and inside the mid-round self-exclusion window (ADR-006 §3.1 "Why slot-engine MUST NOT
   forward Player JWTs").
4. **Compliance authority stays in `casino`:** slot-engine auth is stateless signature verification
   only; it performs **no** player-status lookup. `casino` `WAGER` is the real-time fail-closed
   self-exclusion authority (`403 SELF_EXCLUDED` on new wagers; replay-before-status ordering and the
   bounded 48h `PAYOUT` window are casino-side, ADR-006 D5). Consequence, stated explicitly for
   reviewers: a `SELF_EXCLUDED` player holding an unexpired JWT still passes slot-engine signature
   auth for read endpoints (`/config`, `GET .../rounds/*`); the first new spin attempt is rejected at
   `WAGER` and the SPA tears the session down on `403 SELF_EXCLUDED` (REQ-SL-002/004, AC-RND-12). See TENSION T-7.
5. **Outcome authority is slot-engine:** all RNG/evaluation server-side; the client never computes outcomes.

### 2.1 Requirement coverage map

| REQ | Requirement | Sections here | ADR-SL |
| --- | --- | --- | --- |
| REQ-SL-001 | Public `/v1/slots/{gameId}/...` APIs, balance-field semantics, ownership isolation | §6, §12 | SL-11 |
| REQ-SL-002 | Stateless RS256 player auth + JWKS caching, fail-closed | §7 | SL-10 |
| REQ-SL-003 | Client idempotency (lookup-before-conflict) + positive-allowlist active-round guard | §8.2, §5 | SL-03, SL-04 |
| REQ-SL-004 | Saga: persist-before-call, single-commit RNG, `WAGER`/`PAYOUT` settlement, read-only `WAGER_UNKNOWN` reconciliation | §8, §9 | SL-02, SL-05, SL-06 |
| REQ-SL-005 | Multi-replica leased sweeper, backoff, 1h WARN / 20h halt | §10 | SL-08 |
| REQ-MT-001 | Two-artifact JSON schemas (Game Descriptor + immutable Math Pack) | §11.1–11.2 | SL-09 |
| REQ-MT-002 | Exact integer kernel, unbiased `RngPort`, fail-fast validation | §11.3–11.5 | SL-09 (+ §3 ArchUnit rules) |
| REQ-MT-003 | `./gradlew verifySlotMath`: exact combinatorial + deterministic sharded Monte Carlo; Slice 1b reuse | §11.5–11.6 | SL-12 |

## 3. Module & Package Blueprint

Base package `com.gnovoab.casino.slot.*` (concept brief §4), under `casino-games/slot-engine/backend/`.
Layered by feature, mirroring `casino` conventions. There is exactly one table in Slice 1 (`game_rounds`, §5).

| Module (package) | Public API (usable by other modules) | Internal packages | Tables owned | Cross-module interaction |
| --- | --- | --- | --- | --- |
| `round` | `RoundService` (create/replay/get/latest), round DTO records, `RoundStatus` enum | `round.saga` (state transitions), `round.persistence` | `game_rounds` (exclusive R/W) | Direct synchronous calls to `math` kernel port, `wallet` port, `auth` principal. Sweeper lives **inside** `round` (`round.sweeper`) so it never reaches into another module's tables. |
| `math` | `SlotEvaluator` port, `MathPackCatalog` (loaded packs by `(mathModelId, version)`), `GameCatalog` (descriptors by `gameId`), `RngPort` interface | `math.kernel` (pure), `math.config` (Jackson loader + validator) | None (classpath JSON artifacts are read-only inputs) | Direct calls only; no Spring/JPA dependency in `math.kernel` (§11.3). |
| `walletclient` | `WalletPort` (`wager`, `payout`, `lookupWager`) returning typed outcomes; `wager` receives a pre-attempt `WagerAttemptGuard` fence (ADR-SL-02/§8.3) that the client must call before every send/retry and map a deny to `WagerOutcome.LeaseLost` (no send) | `walletclient.http` (RestClient + Service-JWT minter), resilience config | None | Direct synchronous REST to `casino` per ADR-006; `game_rounds` status is the durable intent log (no outbox in Slice 1 — see ADR-SL-02 note). |
| `auth` | `PlayerJwtVerifier` port, JWKS cache component | filter wiring in `config` | None | Direct calls to `casino` JWKS (cached); no DB. |
| `web` | REST controllers for the four REQ-SL-001 routes | `web.error` (RFC 7807 mapping) | None | `controller → round/math services` only; never repositories (casino convention). |
| `config`/`shared` | `Clock` bean, security config, resilience instance config, correlation-id filter, metrics | — | None | — |

**Dependency rules (ArchUnit in `./gradlew check`; WI-SE-006):**

- `web.controller → service → repository`; controllers never touch repositories or the sweepers.
- `math.kernel` imports **zero** Spring, JPA, servlet, or Jackson types; it consumes already-validated
  immutable records and `long` minor units. `math.config` (loader/validator) may use Jackson and is
  the only math package that parses JSON.
- No `@Transactional` method performs an HTTP call: transactions are short DB-only units (§8.3).
- No `Instant.now()`/`LocalDate.now()`/`LocalDateTime.now()` outside the `Clock` bean definition;
  no `Math.random()`, `new Random(`, `ThreadLocalRandom`, `SplittableRandom` in production
  evaluator paths (deterministic seeded adapters exist only under test/`verifySlotMath` source sets).
- Filters are constructed in `SecurityConfig`, never `@Component`/`@Service` (ADR-006 `TM-H3` lesson;
  prevents accidental servlet auto-registration).
- `round.sweeper` may only drive rounds through the same guarded transition methods as the request
  path (`round.saga`) — there is no second, sweeper-only write path to `game_rounds`.

**Cross-module interaction style:** all Slice 1 interactions are direct synchronous calls plus the
durable `game_rounds` row. A transactional outbox is **rejected for Slice 1**: the only external
side effects are casino `WAGER`/`PAYOUT` calls keyed by deterministic `wager:{roundId}` /
`payout:{roundId}`, whose recovery semantics are fully defined by the persisted status machine +
read-only lookup + sweeper (§8–§10). An outbox would duplicate that intent log. Revisit if a future
slice must publish events to parties other than `casino`.

## 4. External Dependencies & Degradation (one line each)

| Dependency | Slow | Down | Stale/error |
| --- | --- | --- | --- |
| `casino` JWKS (`GET /.well-known/jwks.json`) | Serve from cache within `max-age` | No cached key → fail closed `503`; cached key → keep verifying (§7) | Unknown `kid` → ≤1 refresh/30s, then `401` |
| `casino` `POST .../wagers` (`wallet-wager`) | Bounded retries (3s read); ambiguous timeout or exhausted `502`/`504` or unverified proxy `503`/`429`, or a sticky `possiblyCommitted` flag from any earlier ambiguous attempt → `WAGER_UNKNOWN`, never blind `FAILED` | Verified casino RFC 7807 pre-commit reject / connect-refused / circuit-open-before-send → `FAILED` + terminal non-leaking `503 WAGER_NOT_COMMITTED` (or persisted `403 SELF_EXCLUDED`/`422 INSUFFICIENT_FUNDS`; never spin) **only when every attempt in the retry chain was verified pre-commit or never sent** | `429` → honor `Retry-After`; `4xx` business → no breaker trip (§9) |
| `casino` `POST .../payouts` (`wallet-payout`) | Keep `PAYOUT_PENDING`, return committed outcome `200`, sweeper settles async | Same degraded-async path; 1h WARN, 20h halt → `RECONCILIATION_REQUIRED` | Non-retryable `422`/`409` → halt retries → `RECONCILIATION_REQUIRED` + ERROR |
| `casino` `GET .../ledger-entries` (`wallet-lookup`) | Keep `WAGER_UNKNOWN`, backoff-retry | Keep `WAGER_UNKNOWN`, backoff-retry (never re-POST `WAGER`) | `404` → `FAILED` with terminal non-leaking `503 WAGER_NOT_COMMITTED` replay (stale-`INITIATED` only after confirmation window); `200` → resolve/settle; also recovers stale `INITIATED` (§9, §10) |
| `slot_engine` PostgreSQL | Pool pressure → fail fast `503` (no HTTP started, no round half-committed beyond `INITIATED` if already persisted) | Service unavailable; no wager/payout calls issued without persisted intent; an abandoned `INITIATED` row is recovered by the sweeper after its in-flight grace expires (§10) | `CHECK`/unique violations are the correctness backstop (§5) |

## 5. Data Architecture — dedicated `slot_engine` PostgreSQL & `game_rounds`

### ADR-SL-01: Dedicated database, dedicated credentials, one owned table

- **Decision:** A dedicated slot_engine PostgreSQL database (database name `slot_engine`), a least-privilege runtime role
  (DML only on `game_rounds`; no DDL — migrations run as a separate Flyway role, mirroring ADR-006
  `TM-L4`), independent Flyway history. The application connects **only** to `slot_engine`.
  Local Docker Compose may run it as a second database on the same PostgreSQL server with separate
  credentials/volume; the contract is separate database + credentials + migrations, not necessarily a
  separate server in dev.
- **Alternatives:** Shared `casino` database with a `slot_` table prefix (rejected: couples schema,
  credentials, migration cadence and blast radius across services; violates lifecycle §1.2 DB isolation);
  shared database+credentials (rejected outright); separate PostgreSQL server in Slice 1 (rejected as
  premature operational cost — isolation contract is already satisfied at database/credential level;
  splitting servers later is a deployment change, not a schema change).
- **Consequences:** No FK from `game_rounds.player_id` to `casino.players` (cross-database) — `player_id`
  is a plain `UUID` copied from the verified JWT `sub`. Orphan-player rounds are a casino-side concern;
  slot-engine must still handle `404 PLAYER_NOT_FOUND` from the wallet contract (§9, TENSION T-4).

### 5.1 `game_rounds` schema (Slice 1, Flyway `V1`)

Money is stored as exact minor units (`BIGINT`, `1 PLAY = 100`) and converted to scale-2 decimals
**only** at the REST boundary (REQ-MT-002; casino returns `BigDecimal` scale ≤2, converted exactly
via `movePointRight(2)` after scale validation — a scale>2 wallet response is a contract violation →
fail closed, never rounded).

| Column | Type | Null | Notes |
| --- | --- | --- | --- |
| `id` | `UUID PK` | no | `roundId`; also casino `externalReferenceId` (UUID string satisfies `^[A-Za-z0-9._:/-]{1,128}$`) |
| `player_id` | `UUID` | no | From verified player JWT `sub` only; never from request body |
| `game_id` | `VARCHAR(64)` | no | `CHECK (game_id ~ '^[a-z0-9][a-z0-9-]{0,63}$')` |
| `client_idempotency_key` | `VARCHAR(128)` | no | Client header, 8–128 printable non-whitespace ASCII (§8.2) |
| `request_hash` | `CHAR(64)` | no | Hex SHA-256 canonical request (§8.2) |
| `status` | `VARCHAR(32)` | no | `CHECK` over exactly the six Slice 1 states (ADR-SL-03, §8) |
| `coin_value_minor` | `BIGINT` | no | `> 0`; validated against descriptor allowlist before persistence |
| `total_bet_minor` | `BIGINT` | no | `= coin_value_minor × costInCredits` (exact, from pack) |
| `total_win_minor` | `BIGINT` | yes | `NULL` until the single RNG commit (§8.4); then `>= 0` |
| `math_model_id` / `math_version` / `math_hash` | `VARCHAR(64)` / `VARCHAR(32)` / `CHAR(64)` | yes | Stamped **only** in the single-commit update (the evaluated pack); `NULL` in `INITIATED`/`WAGER_UNKNOWN`-pre-resolution |
| `steps` | `JSONB` | yes | `NULL` until RNG commit; then a JSON array of step objects (§11.4); `CHECK (steps IS NULL OR jsonb_typeof(steps) = 'array')` |
| `balance_after_wager_minor` | `BIGINT` | yes | Casino `balanceAfter` of the confirmed `WAGER`, minor units; `NULL` until wager confirmed |
| `balance_after_payout_minor` | `BIGINT` | yes | Casino `balanceAfter` of `PAYOUT`; zero-win `SETTLED` ⇒ equals `balance_after_wager_minor`; else `NULL` while unsettled — never computed locally |
| `failure_code` / `failure_http_status` | `VARCHAR(64)` / `INTEGER` | yes | Persisted failure replay payload for `FAILED` rounds (§8.2 case 4). Pre-commit wallet rejections store the verified casino `errorCode`/HTTP status; reconciliation-derived `FAILED` (ledger lookup `404`, including the post-confirmation stale-`INITIATED` path) stores the **synthetic payload** `failure_code='WAGER_NOT_COMMITTED'`, `failure_http_status=503`. All persisted `FAILED` rounds replay per §8.2 case 4: `403 SELF_EXCLUDED`, `422 INSUFFICIENT_FUNDS`, or — for every other `FAILED` row, including this synthetic payload — the terminal static RFC 7807 `503 WAGER_NOT_COMMITTED` outcome (zero debit); `503 SERVICE_UNAVAILABLE` is reserved for transient/fail-closed unavailability with no terminal round outcome (see §8.2 case 4, §9.1, §10) |
| `attempt_count` | `INTEGER NOT NULL DEFAULT 0` | no | Sweeper evaluation attempts (observability/backoff input) |
| `next_retry_at` | `TIMESTAMPTZ` | yes (status-checked) | Sweeper due time (injected `Clock`). **Always initialized atomically on entry into `WAGER_UNKNOWN` (`:now + 30s`) and `PAYOUT_PENDING` (`:now + :leaseGrace`, matching its creator lease); `NOT NULL` for those two statuses and `NULL` for all others** (SQL `NULL <= :now` is false, so the status `CHECK` prevents an unclaimable row — H3, CR-1). Failed sweeps reschedule `:now + backoff(attempt_count)` (starting `30s`); terminal writes clear it to `NULL`; the claim predicate also tolerates `NULL` as defense-in-depth (§10) |
| `locked_until` | `TIMESTAMPTZ` | yes | Lease / in-flight grace expiry (§10); `NULL` when unleased. All three lease columns are set and cleared together (CHECK below) |
| `lease_owner` | `VARCHAR(128)` | yes | Holder identity of the current lease (`:replicaId` for a sweeper claim; request-handler id for the TX1 in-flight marker and `PAYOUT_PENDING` creator lease) — **diagnostics only, never a fencing predicate** (CR-2) |
| `lease_token` | `UUID` | yes | Fresh per-acquisition **fencing token** (new UUID on the TX1 insert, the single-commit creator lease, and every sweeper claim — DB `gen_random_uuid()` + `RETURNING` for claims); the **sole fencing predicate**, together with expected `status`, on every guarded transition/finish write (§10). Re-claiming a row — even by the same replica after lease expiry — always yields a new token, fencing the stale worker (CR-2). Before **every** `WAGER` send/retry attempt the sync handler re-checks `status='INITIATED' AND lease_token=:syncToken AND locked_until > :now` in a short guarded read and aborts without sending if the lease was revoked (§8.3, H1 residual) |
| `created_at` / `updated_at` / `settled_at` | `TIMESTAMPTZ` | last yes→null | `created_at` immutable and is the **sole origin of the 1h/20h escalation clock** (never `updated_at` — L1); `updated_at` observational only; `settled_at` set exactly on transition to `SETTLED` |

Indexes/constraints (the concurrency contract, REQ-SL-003):

```sql
-- client idempotency identity (any status, insert-once)
UNIQUE (player_id, game_id, client_idempotency_key)
-- positive-allowlist active-round lock: at most one ACTIVE round per (player, game).
-- SETTLED / FAILED / RECONCILIATION_REQUIRED are deliberately excluded (never brick a player at the 20h halt).
UNIQUE (player_id, game_id) WHERE status IN ('INITIATED','WAGER_UNKNOWN','PAYOUT_PENDING')
-- sweeper due-scan (partial, only unresolved retryable rows; matches §10 claim predicate + deterministic ORDER BY)
INDEX (next_retry_at, locked_until, id) WHERE status IN ('WAGER_UNKNOWN','PAYOUT_PENDING')
-- stale-INITIATED recovery scan (in-flight processing grace expired; deterministic ORDER BY locked_until, id)
INDEX (locked_until, id) WHERE status = 'INITIATED'
-- recovery + ownership reads
INDEX (player_id, game_id, created_at DESC)
CHECK (total_bet_minor > 0 AND coin_value_minor > 0)
CHECK (total_win_minor IS NULL OR total_win_minor >= 0)
CHECK (balance_after_wager_minor IS NULL OR balance_after_wager_minor >= 0)
CHECK (balance_after_payout_minor IS NULL OR balance_after_payout_minor >= 0)
-- next_retry_at must be set on entry into every sweeper-managed status, and cleared otherwise
CHECK (status NOT IN ('WAGER_UNKNOWN','PAYOUT_PENDING') OR next_retry_at IS NOT NULL)
CHECK (status IN ('WAGER_UNKNOWN','PAYOUT_PENDING') OR next_retry_at IS NULL)
-- lease columns are set and cleared together (all-or-nothing); lease_token is the fence
CHECK ((locked_until IS NULL) = (lease_owner IS NULL)
   AND (locked_until IS NULL) = (lease_token IS NULL))
-- INITIATED rows must always carry a live in-flight marker; DB backstop for Arm-2 recovery
CHECK (status <> 'INITIATED' OR (locked_until IS NOT NULL AND lease_owner IS NOT NULL
                                 AND lease_token IS NOT NULL))
```

Slice 1 has **no** child/action table, **no** jackpot pools, and **no** cross-spin state tables
(out of scope, requirements §7.3). Retention/purge of `game_rounds` is unspecified by the sources —
flagged as TENSION T-9 (assumed: retain indefinitely in Slice 1; a purge design needs its own
decision because `steps`/audit value grows with volume).

## 6. Public API Architecture (REQ-SL-001)

Wire-level contract is owned by WI-SE-003 (`openapi.yaml`); this section fixes the architectural
semantics that contract must express. Routes (all require a valid player RS256 JWT, including
`/config` — requirements §9.2 assumption):

| Route | Purpose | Architectural rules |
| --- | --- | --- |
| `GET /v1/slots/{gameId}/config` | Active descriptor + active math pack player view (paytable, bet tiers, RTP, `presentation`) | Unknown/inactive `gameId` → `404 GAME_NOT_FOUND`, no wallet call. Served from the validated in-memory catalog (§11); `presentation` never affects evaluation. |
| `POST /v1/slots/{gameId}/rounds` | Create/replay a spin | Explicit loaded-catalog check **before TX1/wallet**: unknown or inactive `gameId` → `404 GAME_NOT_FOUND`, no round row, zero wallet calls (AC-RND-3 — L3). Full saga of §8. `Idempotency-Key` header mandatory (8–128 printable non-whitespace ASCII); bet validation failures (`coinValueMinorUnits` not allowlisted, bounds) → `400 VALIDATION_ERROR` **before persistence**, zero wallet calls (AC-RND-4). |
| `GET /v1/slots/{gameId}/rounds/{roundId}` | Persisted round by id | Ownership-scoped read: `WHERE id AND player_id AND game_id` — another player's round, wrong game, or missing id all return identical `404 ROUND_NOT_FOUND` (existence-oracle closed, AC-RND-6). |
| `GET /v1/slots/{gameId}/rounds/latest` | Newest round for (player, game) | Refresh recovery; none → `204 No Content`. Includes non-terminal statuses. |

### 6.1 Balance fields — never fabricate uncredited money

`balanceAfterWager` (scale-2 decimal) is `null` until `WAGER` is confirmed, then exactly casino's
`WAGER balanceAfter`. `balanceAfterPayout` is explicitly nullable: losing `SETTLED` ⇒ equals
`balanceAfterWager`; winning `SETTLED` ⇒ casino `PAYOUT balanceAfter`; **every** unsettled status
(`INITIATED`, `WAGER_UNKNOWN`, `PAYOUT_PENDING`, `FAILED`, `RECONCILIATION_REQUIRED`) ⇒ `null`.
slot-engine never returns `balanceAfterWager + totalWin` as a balance (lifecycle §2.2, AC-RND-15).
Resolved responses carry `roundId, gameId, status, mathModelId, mathVersion, mathHash, totalBet,
totalWin, currency="PLAY", steps[], createdAt, settledAt`. For unresolved responses, which of
`steps[]`/`totalWin` are present is part of the WI-SE-003 contract (TENSION T-8).

### ADR-SL-11: Ownership-scoped reads, oracle-free 404s

- **Decision:** Every round read is predicated on `(id, player_id, game_id)` in one query; all
  non-owned outcomes collapse to one `404 ROUND_NOT_FOUND` with identical body shape.
- **Alternatives:** Fetch-by-id then ownership-check with distinct `403` (rejected: leaks existence —
  the exact oracle lifecycle §2.1 forbids); global admin read in Slice 1 (rejected: no such requirement; ops triage uses DB/support tooling out of band).
- **Consequences:** `GET` endpoints need no casino call; cost is that support cannot distinguish
  "missing" vs "not yours" from API responses (intentional).

## 7. Authentication Architecture (REQ-SL-002)

### ADR-SL-10: Stateless JWKS verification inbound; per-service Service JWT outbound

- **Decision (inbound):** Verify player JWTs locally against `casino`'s `GET /.well-known/jwks.json`.
  Required: `alg=RS256` (no algorithm agility), present `kid` matching a cached key, `aud` exactly
  `casino-api` (single string), valid issuer (pinned config value — see TENSION T-2), `exp`/`nbf`
  evaluated against the injected `Clock`, `sub` parses as UUID. Reject `crit`-bearing tokens and
  oversized tokens, mirroring ADR-006's pre-parse discipline (length/control-char checks before
  JSON parse). Failures: `401 UNAUTHORIZED`; signature unverifiable because JWKS is unreachable
  **and** no valid cached key exists → fail closed `503 SERVICE_UNAVAILABLE`
  (never bypass verification).
- **JWKS caching:** In-memory per-replica cache honoring `Cache-Control: max-age=300` and `ETag`
  (`If-None-Match` → `304`), keeping slot-engine far below casino's `120 req/min` per-IP limit.
  Unknown `kid` on a syntactically valid JWT triggers **at most one** bounded refresh per 30s per
  replica (atomic last-refresh timestamp under the injected `Clock`); still-unknown after refresh →
  `401`. Startup performs a best-effort fetch but does not require casino reachability (first
  request then either verifies from cache or fails closed `503`).
- **Decision (outbound):** Sign our own RS256 Service JWT per wallet HTTP attempt, matching the
  ADR-006 D1 header/claim contract: JWS header `alg=RS256`, `typ="service+jwt"` (the accepted
  verifier set is `typ ∈ {"JWT","service+jwt"}`), and a non-blank `kid` naming the active configured
  signing key; claims `iss=sub=slot-engine`, single-string `aud=casino-wallet-internal`, fresh UUID
  `jti` per attempt, integer `iat`/`exp`, TTL 60s (`exp−iat=60`, hard cap 300 per ADR-006), no
  `crit` header. Private key from environment/secret only, distinct from `casino`'s player key,
  never logged. **Fail-fast startup validation** (all profiles, L2): the configured active `kid` is
  non-blank; the configured private key parses as an `RSAPrivateKey` with modulus bit length
  `>= 2048` and public exponent `>= 65537` and is internally consistent (public modulus derived
  from the private key matches any configured public key); non-blank issuer `slot-engine`, non-blank
  exact single-string audience `casino-wallet-internal`, and `1 <= ttlSeconds <= 60` (hard ceiling
  `300`); any missing/invalid value aborts startup rather than emitting unverifiable tokens. Player
  JWTs are extraction-only at our edge (`sub` → `playerId`) and are never forwarded.
- **Alternatives:** Forwarding player JWTs to `/v1/internal/**` (rejected by ADR-006 D1 — wrong
  audience/key, breaks sweeper-after-expiry and mid-round-exclusion settlement); static API keys /
  HMAC (rejected in ADR-006); per-request JWKS fetch (rejected: `120 req/min` IP budget and latency);
  calling a casino "validate token" endpoint per request (rejected: coupling + latency + no such endpoint).
- **Consequences:** slot-engine needs RSA signing configuration and a JWKS cache lifecycle; key
  rotation is supported via unknown-`kid` refresh + multi-kid casino config (ADR-006 D1/D2) with no
  redeploy of slot-engine trust anchors. Residual risks are collected in §17 (T-2 issuer pin,
  T-7 status-blind reads, stale-cache window).

Rate limiting (public surface): `POST .../rounds` gets a per-player limiter keyed by the **verified**
`sub` (post-auth, so unauthenticated floods still pay JWKS/signature cost only at the filter),
returning `429 RATE_LIMIT_EXCEEDED` + `Retry-After`/`RateLimit-*`. The numeric default is **not**
fixed here (lifecycle §8 says "exact default confirmed in Architecture/API design"; the candidate
`120 req/min` in that section is an example, not a decision) — TENSION T-3, owner WI-SE-003.
The failed-rate-limit outcome must never create a persisted round (limiter runs pre-persistence,
like validation). Implementation note: the limiter is process-local/per-replica (in-memory fixed
window; no shared store), so `N` replicas provide an aggregate budget of up to `N ×` the per-player
limit; stale windows are pruned at window rollover and the tracked-player map is bounded (oldest
entry evicted at capacity) to prevent unbounded memory growth.

## 8. Round Lifecycle, Idempotency & Saga (REQ-SL-003, REQ-SL-004)

### ADR-SL-03: Six-state Slice 1 enum — no `AWAITING_ACTION`

- **Decision:** Exactly six persisted states: `INITIATED`, `WAGER_UNKNOWN`, `PAYOUT_PENDING`,
  `SETTLED`, `FAILED`, `RECONCILIATION_REQUIRED`. `AWAITING_ACTION` must not exist in the Java
  enum, the DB `CHECK`, the active-round index, or any dead branch in Slice 1 (lifecycle §5.1).
  It is a Slice 6 addition together with the child action table and `POST .../actions` endpoint.
- **Alternatives:** Reserve the enum constant now "for later" (rejected: dead branches poison
  JaCoCo/Pitest gates and invite accidental routing into an unimplemented state — the exact
  rationale in concept-brief C1–C3).
- **Consequences:** Slice 6 is an explicit enum + index + schema migration slice, not a flag flip.

```text
INITIATED ──(every WAGER attempt verified casino RFC 7807 pre-commit reject or never sent; possiblyCommitted=false)──► FAILED
    ├──(any attempt ambiguous: possiblyCommitted=true / timeout / reset / 502·504 / unverified proxy 503·429)──► WAGER_UNKNOWN
    ├──(WAGER 200 + single-commit RNG, totalWin==0)─────────────────────────────────► SETTLED
    ├──(WAGER 200 + single-commit RNG, totalWin>0)──────────────────────────────────► PAYOUT_PENDING ──(PAYOUT 200)──► SETTLED
    └──(sweeper stale-INITIATED claim after sync grace expires, read-only lookup)
             lookup FOUND (amount/game match) + single-commit RNG totalWin==0 ──────► SETTLED
             lookup FOUND + single-commit RNG totalWin>0 ───────────────────────────► PAYOUT_PENDING
             lookup NOT_FOUND (pre-confirmation) ───────────────────────────────────► WAGER_UNKNOWN (confirm wait)
             lookup transient ─────────────────────────────────────────────────────► WAGER_UNKNOWN (backoff)
             confirmation NOT_FOUND at/after :wagerConfirmationWindow ─────────────► FAILED (WAGER_NOT_COMMITTED/503)
WAGER_UNKNOWN ──(lookup FOUND + single-commit RNG totalWin==0)──► SETTLED
    ├──(lookup FOUND + single-commit RNG totalWin>0)─────────────► PAYOUT_PENDING ──(PAYOUT 200)──► SETTLED
    ├──(lookup NOT_FOUND, sender fenced)─────────────────────────► FAILED (WAGER_NOT_COMMITTED/503)
    └──(unresolved at 20h from created_at)───────────────────────► RECONCILIATION_REQUIRED
PAYOUT_PENDING ──(verified 422 PAYOUT_WINDOW_EXPIRED / non-retryable 409·422)──► RECONCILIATION_REQUIRED
PAYOUT_PENDING ──(unresolved at 20h from created_at)────────────────────────────► RECONCILIATION_REQUIRED
```

Every transition out of `INITIATED`/`WAGER_UNKNOWN` is a guarded update; every entry into
`WAGER_UNKNOWN`/`PAYOUT_PENDING` sets `next_retry_at` atomically. An `INITIATED` row is never
terminal: if the request handler crashes after TX1 commits, the in-flight marker (`locked_until`)
expires and the sweeper resolves it through the read-only lookup (H1, §10). The sync handler
re-checks its `INITIATED` lease (`status='INITIATED' AND lease_token=:syncToken AND
locked_until > :now`) before every `WAGER` send/retry and aborts without sending if revoked; a
stale-`INITIATED` lookup `404` therefore first moves to `WAGER_UNKNOWN` with a
`:wagerConfirmationWindow` due time and only a confirmation `404` afterwards transitions to
`FAILED` (H1 residual). Reconciliation-derived `FAILED` stores
`failure_code='WAGER_NOT_COMMITTED'`, `failure_http_status=503` (§8.2 case 4, §10).

### ADR-SL-04: Lookup-before-conflict + positive-allowlist active index

- **Decision:** For every `POST .../rounds`, evaluate the **client idempotency lookup before** the
  active-round guard, in this exact order (lifecycle §4.1):

  | # | Condition (key = `(playerId, gameId, clientIdempotencyKey)`) | Outcome |
  | --- | --- | --- |
  | 1 | exists ∧ `request_hash` mismatch | `409 IDEMPOTENCY_KEY_CONFLICT`; no spin/debit/state change |
  | 2 | exists ∧ hash match ∧ `SETTLED`/`PAYOUT_PENDING` | `200` persisted round verbatim (no re-spin, no `WAGER`) |
  | 3 | exists ∧ hash match ∧ `INITIATED`/`WAGER_UNKNOWN` | in-flight same-key replay with `roundId` + `Retry-After`, no second round — HTTP status **open, TENSION T-1** |
  | 4 | exists ∧ hash match ∧ `FAILED` | replay the persisted client-facing failure (no re-execution/RNG/re-WAGER under the same key): `403 SELF_EXCLUDED` for a persisted `SELF_EXCLUDED` failure, `422 INSUFFICIENT_FUNDS` for a persisted `INSUFFICIENT_FUNDS` failure, and the fixed terminal non-leaking RFC 7807 `503 WAGER_NOT_COMMITTED` for every other persisted `FAILED` row (verified contract/config faults, exhausted casino `429`/`503`, connect-refused/circuit-open before send, and reconciliation-derived synthetic `failure_code='WAGER_NOT_COMMITTED'`, `failure_http_status=503`); never expose raw upstream `errorCode`/status; never silently re-execute under the same key. A fresh request whose `WAGER` saga concludes by persisting `FAILED` returns the same client-facing outcome. `503 SERVICE_UNAVAILABLE` is only transient/fail-closed unavailability with no terminal round outcome |
  | 5 | exists ∧ hash match ∧ `RECONCILIATION_REQUIRED` | return persisted round; no re-debit/re-roll |
  | 6 | not exists ∧ another round in `{INITIATED, WAGER_UNKNOWN, PAYOUT_PENDING}` | `409 ACTIVE_ROUND_IN_PROGRESS`; nothing created |
  | 7 | not exists ∧ none active | insert `INITIATED`, proceed to `WAGER` |

  `request_hash = SHA-256` hex over the canonical string
  `slot-round-v1|gameId|coinValueMinorUnits|totalBetMinorUnits` (currency is always `PLAY` in
  Slice 1; a future bet-mode option must be appended to this canonical form **before** it ships —
  concept-brief §3A.4). Hashing `totalBetMinorUnits` (already validated against the descriptor)
  binds the hash to the debited amount, not merely to the client-supplied coin field.
- **Atomicity:** The decision+insert runs in one short transaction. Concurrent identical requests
  can both miss the lookup and race the `INSERT`; exactly one wins the
  `UNIQUE(player_id, game_id, client_idempotency_key)`, and the loser **catches the constraint
  violation and re-runs the lookup-before-conflict decision** against the now-visible row (it must
  not blindly return `409 ACTIVE_ROUND_IN_PROGRESS`). Concurrent distinct keys race the
  positive-allowlist partial unique index; the loser maps to `409 ACTIVE_ROUND_IN_PROGRESS`
  (re-checked via the same lookup path after catching the violation, so a same-key race and a
  distinct-key race are told apart by data, not by which exception fired first).
- **Alternatives:** Active-guard-first ordering (rejected: a settled round replayed under its own
  key would collide with its *own* sibling active round or be misreported — lifecycle §4.1 exists
  precisely to prevent this); negative-exclusion index
  `WHERE status NOT IN ('SETTLED','FAILED')` (rejected: would include `RECONCILIATION_REQUIRED`
  and permanently brick a player after the 20h ops halt — AC-RND-17); in-memory locks/Redis
  (rejected: not multi-replica safe, adds infrastructure the persistence layer already provides);
  optimistic-version retry loops instead of unique indexes (rejected: unique constraints are the
  simpler, DB-enforced invariant and produce deterministic losers).
- **Consequences:** Two unique indexes carry the whole concurrency contract for creation; the
  application code is a decision table over persisted state. Cross-game spins don't block each
  other here — cross-game balance safety is casino's `players→wallets` lock order (ADR-006 D5).

### ADR-SL-02: Persist-before-call; zero transactions across HTTP

- **Decision:** Commit the `INITIATED` row **before** any casino HTTP call, and make that commit
  carry an **in-flight marker**: TX1 sets `locked_until = :now + :syncWagerGrace`,
  `lease_owner = :handlerId`, and the fencing `lease_token = :syncToken` alongside
  `status='INITIATED'`. No DB transaction or connection is
  ever held across a remote call; each saga step is
  *short-tx read-decide → commit → HTTP outside tx → short-tx guarded write* (§8.3 diagram).
  Every subsequent transition is predicated on the expected `status` (and the handler's
  `lease_token` for `INITIATED`/`PAYOUT_PENDING` writes), so a crash between the TX1
  commit and the next write can never leave an unreachable `INITIATED` row: once
  `locked_until <= :now` the sweeper claims the stale `INITIATED` row (minting a new
  `lease_token`, which revokes the original handler) and resolves it via the read-only ledger
  lookup (`200` → single-commit RNG with cross-checked `balanceAfter`; transient → `WAGER_UNKNOWN`
  with backoff; `404` → guarded `WAGER_UNKNOWN` with a `:wagerConfirmationWindow` due time, then
  a **confirmation** `404` observed after that window — when the revoked sender can no longer be
  live — transitions to `FAILED`; a `200` found before confirmation resolves normally — H1, §10).
  **Pre-send/retry fencing (H1 residual):** immediately before sending `WAGER` and before **each**
  retry attempt, the sync handler performs a short guarded read
  `SELECT 1 FROM game_rounds WHERE id=:id AND status='INITIATED' AND lease_token=:syncToken
  AND locked_until > :now`; if it fails, the handler sends nothing further, stops retries, re-reads
  the persisted row and returns its in-flight/unresolved state (TENSION T-1) — a handler resuming
  after its grace expired and the row was reclaimed can never send a late `WAGER`/debit.
  `:syncWagerGrace` is a bounded grace period exceeding the worst-case synchronous `WAGER`
  processing budget (tunable config, default 2m; §10).
- **Alternatives:** Hold one transaction across `WAGER`+RNG+`PAYOUT` (rejected: pins connections
  across network latency, couples slot-engine tx outcomes to casino availability, and cannot
  represent `WAGER_UNKNOWN`/`PAYOUT_PENDING` at all); in-memory saga state (rejected: lost on
  crash — exactly the ambiguities the sweeper exists to resolve); transactional outbox for wallet
  calls (rejected for Slice 1, §3 — the `game_rounds` status row *is* the durable intent, and
  casino dedups every replay); relying on the synchronous request handler to always advance
  `INITIATED` (rejected: a replica crash after the TX1 commit leaves the row `INITIATED`
  forever, the positive-allowlist active index permanently returns
  `409 ACTIVE_ROUND_IN_PROGRESS`, the 20h halt never fires because the sweeper never sees the
  row, and a committed debit can be stranded with no outcome — H1).

### 8.3 Saga execution (request path)

```mermaid
sequenceDiagram
    participant C as Client
    participant A as slot-engine API/saga
    participant DB as slot_engine DB
    participant W as casino wallet (ADR-006)
    C->>A: POST /v1/slots/{gameId}/rounds (Idempotency-Key, coinValueMinorUnits)
    A->>A: authN (JWKS) → catalog check (404 GAME_NOT_FOUND) → validate bet → request_hash
    A->>DB: TX1 lookup-before-conflict (§8.2) → INSERT INITIATED + in-flight marker (commit)
    alt replay / conflict outcomes (§8.2 cases 1–6)
        A-->>C: persisted outcome (no HTTP to casino)
    else new round
        A->>DB: before EACH WAGER attempt: lease check status='INITIATED' ∧ lease_token=:syncToken ∧ locked_until > :now
        alt lease lost (row reclaimed/revoked by stale-INITIATED sweeper)
            A-->>C: abort retries, send NO WAGER, re-read/reconcile persisted state (TENSION T-1)
        else lease held
            A->>W: POST wagers (wallet-wager, Idempotency-Key: wager:{roundId})
            alt every attempt verified casino RFC 7807 pre-commit reject or provably never sent (possiblyCommitted=false)
                A->>DB: guarded INITIATED→FAILED + failure_code, clear lease marker (commit)
                A-->>C: mapped error (§9 table)
            else any attempt ambiguous (possiblyCommitted=true) incl. final verified 429/503 or connect-refused
                A->>DB: guarded INITIATED→WAGER_UNKNOWN, next_retry_at = now+30s, clear lease (commit)
                A-->>C: unresolved response (TENSION T-1)
            else 200 + balanceAfter
                A->>A: evaluate math kernel (RngPort) in memory
                A->>DB: TX2 single-commit RNG (§8.4) → SETTLED (win=0) or PAYOUT_PENDING (+next_retry_at/creator lease)
                alt totalWin > 0
                    A->>W: POST payouts (wallet-payout, Idempotency-Key: payout:{roundId})
                    alt 200
                        A->>DB: guarded status='PAYOUT_PENDING' ∧ lease_token=:syncToken→SETTLED + balance_after_payout + settled_at
                        A-->>C: 200 SETTLED
                    else transient failure
                        A->>DB: guarded release lease, next_retry_at = now+30s, stay PAYOUT_PENDING (balanceAfterPayout=null)
                        A-->>C: 200 PAYOUT_PENDING with steps[]
                    else non-retryable (verified 422 window / 409 mismatch / 422 no-wager)
                        A->>DB: guarded → RECONCILIATION_REQUIRED + ERROR alert (commit)
                        A-->>C: 200 PAYOUT_PENDING-shaped committed outcome (see §9 note)
                    end
                else totalWin == 0
                    A-->>C: 200 SETTLED (zero payout calls)
                end
            end
        end
    end
```

Interpretation of the diagram: the `wallet-wager` retry chain carries the sticky
`possiblyCommitted` flag (§9.1, ADR-SL-06); it is set by **any** ambiguous attempt and is never
cleared by a later pre-commit rejection, so at exhaustion any earlier ambiguity forces
`WAGER_UNKNOWN` regardless of the final attempt's result. If the saga replica crashes after the
TX1 commit, the row stays `INITIATED` only until its `locked_until` in-flight grace expires; the
sweeper then claims it (minting a new `lease_token`, revoking the original handler) and resolves
it read-only (§10). A resumed handler whose lease was reclaimed fails the pre-send/retry lease
check and sends no `WAGER`. All sync-path finish writes above are guarded on `status` and the
handler's `lease_token` fencing token; 0 affected rows means the lease was lost or the row was
already resolved, so the handler re-reads and returns persisted state instead of overwriting it
(M1, CR-2, H1 residual).

### ADR-SL-05: Single-commit RNG (one guarded atomic update)

- **Decision:** Once `WAGER` is confirmed (sync `200`, or sweeper lookup `200` for
  `WAGER_UNKNOWN`), evaluation and persistence collapse into **one** state-guarded atomic update:

  ```sql
  UPDATE game_rounds
  SET balance_after_wager_minor = :balanceAfterWager,
      total_win_minor = :totalWin, steps = :steps,
      math_model_id = :model, math_version = :version, math_hash = :hash,
      status = :nextStatus,           -- SETTLED if totalWin=0 else PAYOUT_PENDING
      balance_after_payout_minor = :balanceAfterWagerIfZeroWin,
      settled_at = :settledAtIfZeroWin,
      next_retry_at = :nextRetryAt,   -- NULL if SETTLED; :now + :leaseGrace if PAYOUT_PENDING
      locked_until = :lockedUntil,    -- NULL if SETTLED; :now + :leaseGrace if PAYOUT_PENDING
      lease_owner = :leaseOwner,      -- NULL if SETTLED; :handlerId or :replicaId (diagnostics only)
      lease_token = :leaseToken,      -- NULL if SETTLED; :syncToken or the claimed sweep token (fencing)
      updated_at = :now
  WHERE id = :roundId AND status IN ('INITIATED','WAGER_UNKNOWN')
    AND lease_token = :leaseToken;    -- TX1 in-flight token or the caller's current sweep token
  ```

  The kernel runs purely in memory beforehand (fresh `RngPort` draws); the update itself is the
  commit point. If it affects 0 rows, a concurrent worker already resolved the round — discard the
  unpersisted evaluation, re-read and return the persisted outcome. **Every entry into
  `PAYOUT_PENDING` carries a due time and creator lease** (`next_retry_at = locked_until =
  :now + :leaseGrace`, `lease_token = :creatorToken`, `lease_owner = :handlerId` / `:replicaId`;
  `SETTLED` clears all four), so the
  sweeper cannot claim a winning row while its synchronous creator is still completing `PAYOUT`
  and never sees a `next_retry_at IS NULL` row (H3, M1, CR-1). The same guarded update is used
  when the sweeper resolves a `WAGER_UNKNOWN` or stale-`INITIATED` lookup `200`, passing its
  claimed `lease_token` as both the guard and the creator token it continues to hold through
  `PAYOUT` (CR-2). **Invariant:** after leaving `INITIATED`/`WAGER_UNKNOWN`, no path (retry,
  sweep, replay) ever re-invokes `RngPort` or mutates `steps`/`total_win_minor`/math stamp
  (AC-RND-14, CONC-RND-6).
- **Alternatives:** Commit RNG outcome and `WAGER` confirmation in two updates (rejected: a crash
  between them strands a paid-for round with confirmed debit but no outcome, or an outcome with no
  debit record); persist RNG draws incrementally per reel (rejected: partial outcomes are
  meaningless and multiply guarded writes); `SELECT ... FOR UPDATE` row lock held across kernel
  evaluation (rejected: the kernel is <5ms in-memory, but the guarded-update pattern is simpler,
  lock-free for readers, and identical in effect — the status predicate *is* the lock).

### ADR-SL-06: `WAGER_UNKNOWN` reconciles read-only — never blind re-POST of `WAGER`

- **Decision:** An ambiguous wager outcome transitions to `WAGER_UNKNOWN` (with
  `next_retry_at = :now + 30s`, the active guard held and `RngPort` **not** yet invoked). Only a
  response that proves pre-commit rejection — a verified casino RFC 7807 body with a recognized
  ADR-006 `errorCode` matching a pre-commit row of the §9.1 matrix, or connect-refused/circuit-open
  **before** any request bytes were sent — may map to `FAILED`, **and only when every attempt in
  the `wallet-wager` retry chain was such a verified pre-commit rejection or provably never
  sent**. **Sticky ambiguity (H2 residual):** the retry chain accumulates a `possiblyCommitted`
  flag across all attempts, set on ANY ambiguous outcome (read timeout, mid-response reset,
  `502`/`504`, `503`/`429` without a recognized casino RFC 7807 `errorCode`, unparseable/unknown
  body, or any sent attempt without a recognized pre-commit `errorCode`); it is never cleared by a
  later attempt. At exhaustion, `possiblyCommitted=true` forces `WAGER_UNKNOWN` regardless of the
  last attempt's result — even if the final attempt was a verified `429`/`503` or
  connect-refused/circuit-open — because a later pre-commit rejection does not prove that no
  earlier attempt committed (e.g. attempt 1 committed `WAGER` with response lost, attempt 2 hit
  pre-DB `429`/`503`/connect-refused). `FAILED` is allowed only when EVERY attempt was a verified
  pre-commit rejection or provably never sent (H2). Resolution is only via ADR-006's read-only lookup
  `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER&gameId={gameId}`:
  `200` → single-commit RNG with the entry's `balanceAfter` (amount cross-checked against
  `total_bet_minor` and `gameId`; mismatch → `RECONCILIATION_REQUIRED` + ERROR, never RNG — §9);
  `404 LEDGER_ENTRY_NOT_FOUND` on a `WAGER_UNKNOWN` whose sender is already fenced → `FAILED`
  (zero debit ever happened, lock released), persisting the synthetic failure payload
  `failure_code='WAGER_NOT_COMMITTED'`, `failure_http_status=503` (replayed as terminal
  non-leaking RFC 7807 `503 WAGER_NOT_COMMITTED` per §8.2 case 4);
  a transient failure → stay `WAGER_UNKNOWN`, backoff (guarded TX-B sets
  `next_retry_at = :now + backoff(attempt_count)`, starting at `30s` — CR-1). The exact same
  read-only lookup resolves a stale `INITIATED` row claimed after its sync grace expires (§10);
  because the original handler's lease was revoked only at that claim, a `404` there is **not**
  terminal immediately: it moves to guarded `WAGER_UNKNOWN` with
  `next_retry_at = :now + :wagerConfirmationWindow`, and only a confirmation `404` after that
  window (sender provably unable to send or still commit) transitions to `FAILED` with the same
  synthetic payload (a `200` found before confirmation resolves normally). The sweeper **never**
  re-POSTs `wagers` for a `WAGER_UNKNOWN` round (lifecycle §5.2.3; ADR-006 D3 rationale 4: a blind
  re-POST can debit a player minutes after a spin they believed failed).
- **Deterministic tests required:** (i) attempt 1 times out after casino committed `WAGER` and
  attempt 2 receives a verified `429`/`503` or connect-refused → round becomes `WAGER_UNKNOWN`,
  reconciler lookup `200` resolves via single-commit RNG, never `FAILED`; (ii) stale-`INITIATED`
  lookup `404` moves to `WAGER_UNKNOWN`, confirmation `404` after the window transitions to
  `FAILED` with terminal non-leaking `503 WAGER_NOT_COMMITTED`; (iii) resumed handler after lease loss sends no
  `WAGER` (§10, §16).
- **Contrast (deliberate asymmetry):** `PAYOUT` retries *do* re-POST — safe because the prior
  `WAGER` must exist in casino, casino enforces at-most-one `PAYOUT` per
  `(wallet_id, external_reference_id)` permanently (ADR-006 D4 Tier 2), and a lost-response retry
  returns the original receipt. `WAGER` re-POST from a background sweeper has the late-debit
  hazard; `PAYOUT` re-POST has no equivalent hazard (credit only, backed by a committed wager).
- **Alternatives:** Mark ambiguous wagers `FAILED` immediately (rejected: if casino did commit,
  the stake is stranded with no outcome — money destroyed from the player's perspective);
  blind wager re-POST with the same deterministic key (rejected above despite casino dedup
  safety — dedup prevents *double* debit but not the *surprise late* debit).

## 9. Wallet Client & Resilience (REQ-SL-004; consumes ADR-006 D1/D3/D5/D6)

### ADR-SL-07: Separate `wallet-wager` / `wallet-payout` / `wallet-lookup` Resilience4j clients

- **Decision:** Three independent Resilience4j instances (ADR-006 §5 policy), decorator order
  `CircuitBreaker → Retry → Bulkhead → timed RestClient`, `Retry` ignoring
  `CallNotPermittedException` as defense-in-depth:

  | Instance | Used for | Connect | Read | Retries (transient only) | Why separate |
  | --- | --- | --- | --- | --- | --- |
  | `wallet-wager` | sync `POST .../wagers` | 1s | **3s** | 3 retries (4 attempts), backoff 200ms×2 jitter, cap 2s; honor `429 Retry-After` | Player-facing path; a wager outage must not starve settlement (AC-RND-18) |
  | `wallet-payout` | sync + sweeper `POST .../payouts` | 1s | **6s** (> casino 5s `lock_timeout`, so casino surfaces `503` first) | same policy | Settlement lifeline during wager incidents |
  | `wallet-lookup` | sweeper read-only `GET .../ledger-entries` | 1s | 6s (ADR-006 §5) | same policy | Reconciliation reads must not consume wager/payout budgets |

  Circuit breaker per instance: sliding window 20, min calls 20, 50% failure rate, 30s open,
  3 half-open permits. **Never retry** `400/401/403/404/409/413/422`; `4xx` business responses are
  excluded from breaker failure rate (insufficient funds / self-excluded / not-found must never
  trip protection). Every write attempt re-sends the identical deterministic key
  (`wager:{roundId}` / `payout:{roundId}`) and `externalReferenceId={roundId}` with a fresh Service
  JWT `jti` (§7). Amounts cross the boundary as scale-2 decimals converted from minor units.
  **Sticky ambiguity (H2 residual):** the `wallet-wager` chain carries `possiblyCommitted` across
  all retry attempts — set by any ambiguous outcome (read timeout, reset, `502`/`504`, unverified
  `503`/`429`/body, or any sent attempt without a recognized pre-commit `errorCode`) and never
  cleared by a later attempt; at exhaustion it forces `WAGER_UNKNOWN` even when the final attempt
  was a verified `429`/`503` or connect-refused (§9.1, ADR-SL-06). The retry policy itself never
  retries non-transient business responses; it also stops retrying if the handler's `INITIATED`
  lease check fails before an attempt (H1 residual, §8.3).
- **Alternatives:** One shared wallet client (rejected: wager storms trip the breaker that
  settlement depends on — AC-RND-18); HTTP calls without timeouts/retries hand-rolled per call
  site (rejected: three call sites (sync wager, sync payout, sweeper) must share one policy);
  `wallet-payout` read timeout ≤ `lock_timeout` (rejected: client gives up while casino still
  holds locks → ambiguous payouts that ADR-006's 6s rule exists to prevent).

### 9.1 Casino → round-state error mapping (normative for WI-SE-009)

`WAGER` (`wallet-wager`): **"verified"** below means the HTTP response body parses as casino's RFC 7807
`ProblemDetail` carrying a recognized `errorCode` from ADR-006's error matrix. The retry chain
carries a sticky `possiblyCommitted` flag across the whole sequence of attempts (outside the
per-attempt retry result): it is set on ANY ambiguous attempt — read timeout, mid-response reset,
`502`/`504`, `503`/`429` without a recognized casino RFC 7807 `errorCode` (proxy/gateway-generated),
unparseable/unknown error body, or any sent attempt lacking a recognized pre-commit `errorCode` —
and is **never cleared by a later attempt**. At retry exhaustion, `possiblyCommitted=true` forces
`WAGER_UNKNOWN` regardless of the final attempt's result, including a verified `429`/`503` or
connect-refused/circuit-open. `FAILED` is permitted ONLY when EVERY attempt in the sequence was a
verified casino RFC 7807 pre-commit rejection or provably never sent (connect refused/circuit-open
before send) (H2 residual). The table below classifies a single attempt; the exhaustion transition
applies the sticky-rule row explicitly.

| Casino result | Round transition | Client response |
| --- | --- | --- |
| `200` | proceed to single-commit RNG | per §8.3 |
| verified `403 SELF_EXCLUDED` | `FAILED` (store failure) — only if `possiblyCommitted == false` | propagate `403 SELF_EXCLUDED` (SPA session teardown) |
| verified `422 INSUFFICIENT_FUNDS` | `FAILED` — only if `possiblyCommitted == false` | propagate `422 INSUFFICIENT_FUNDS` |
| verified `400 VALIDATION_ERROR`, `409 IDEMPOTENCY_KEY_CONFLICT`/`EXTERNAL_REFERENCE_CONFLICT`, `413 PAYLOAD_TOO_LARGE` | `FAILED` + ERROR alert (contract/config fault — deterministic keys make this unreachable unless a bug); only if `possiblyCommitted == false` | terminal non-leaking `503 WAGER_NOT_COMMITTED` |
| verified `401 UNAUTHORIZED`, `403 GAME_ACCESS_DENIED`, `404 PLAYER_NOT_FOUND` | `FAILED` + ERROR alert (our Service-JWT/`allowedGameIds` config fault); only if `possiblyCommitted == false` | terminal non-leaking `503 WAGER_NOT_COMMITTED` |
| verified `429 RATE_LIMIT_EXCEEDED` exhausted after honoring `Retry-After` | `FAILED` (pre-DB rate-limit rejection in casino processing order — provably not debited) **only when every attempt was verified pre-commit or never sent**; otherwise sticky row below | terminal non-leaking `503 WAGER_NOT_COMMITTED` |
| verified `503 SERVICE_UNAVAILABLE` exhausted after retries (casino rolled back: `55P03`/`40P01`/bulkhead/DB — zero debit) | `FAILED` **only when every attempt was verified pre-commit or never sent**; otherwise sticky row below | terminal non-leaking `503 WAGER_NOT_COMMITTED` |
| connect refused / circuit-open before any request bytes sent | `FAILED` (never sent ⇒ not debited) **only when every earlier attempt was also verified pre-commit or never sent**; otherwise sticky row below | terminal non-leaking `503 WAGER_NOT_COMMITTED` |
| **sticky: `possiblyCommitted == true` at exhaustion, regardless of the final attempt's result (including verified `429`/`503` or connect-refused)** | `WAGER_UNKNOWN` (§ADR-SL-06; `next_retry_at = now+30s`), read-only reconcile via `wallet-lookup` | unresolved response incl. `roundId` (status open — TENSION T-1) |
| retries-exhausted `502`/`504`; `503`/`429` without recognized casino RFC 7807 `errorCode` (proxy/gateway-generated); unparseable or unknown error body | `WAGER_UNKNOWN` (§ADR-SL-06; `next_retry_at = now+30s`), read-only reconcile via `wallet-lookup` | unresolved response incl. `roundId` (status open — TENSION T-1) |
| read timeout / mid-response reset after retries | `WAGER_UNKNOWN` (§ADR-SL-06; `next_retry_at = now+30s`) | unresolved response incl. `roundId` (status open — TENSION T-1) |

**Persisted `FAILED` replay and terminal marker:** for a round persisted as `FAILED` (only when
every attempt was verified pre-commit or never sent), the client-facing outcome is `403
SELF_EXCLUDED` for verified `SELF_EXCLUDED`, `422 INSUFFICIENT_FUNDS` for verified
`INSUFFICIENT_FUNDS`, and the terminal, non-leaking RFC 7807 `503 WAGER_NOT_COMMITTED` for every
other row above (contract/config faults, exhausted `429`/`503`, connect-refused/circuit-open before
send, and reconciliation-derived synthetic `WAGER_NOT_COMMITTED`/503) — both on the fresh request
that persists `FAILED` and on same-key replay; raw upstream `errorCode`/HTTP status is never
exposed. `503 SERVICE_UNAVAILABLE` is reserved for transient/fail-closed unavailability with no
terminal round outcome (e.g., JWKS unreachable with no cached key, or slot-engine
DB/infrastructure unavailable before a round outcome is persisted); the client may safely retry
the same `Idempotency-Key`.

**Deterministic test required (WI-SE-009):** attempt 1 times out after casino committed `WAGER`
(response lost), attempt 2 receives a verified `429`/`503` (or connect-refused) → the round
MUST be `WAGER_UNKNOWN` (never `FAILED`), and the sweeper read-only lookup `200` reconciles via
single-commit RNG (no duplicate `POST wagers`).

`PAYOUT` (`wallet-payout`): every transition below is a **guarded** update predicated on
`status='PAYOUT_PENDING'` and the caller's `lease_token` fencing token (§10); 0 rows ⇒ re-read
persisted state, never overwrite (M1, CR-2).

| Casino result | Round transition | Client/sweeper behavior |
| --- | --- | --- |
| `200` | guarded `SETTLED`, store `balance_after_payout_minor`, `settled_at`, clear `next_retry_at`/lease | sync: `200 SETTLED`; sweeper replay `200` (Tier 1/2) is success, not error |
| transient `502/503/504/429`/timeout/reset/circuit-open | stays `PAYOUT_PENDING`, `balanceAfterPayout=NULL`; guarded backoff write sets `next_retry_at` (`:now + 30s` on sync release; `:now + backoff(attempt_count)` on sweep) and releases lease | sync: `200` committed outcome with `PAYOUT_PENDING` + `steps[]` (UI polls); sweeper backs off (§10) |
| verified `422 PAYOUT_WINDOW_EXPIRED`, `422 WAGER_NOT_FOUND`, `409 GAME_MISMATCH`, `409 EXTERNAL_REFERENCE_CONFLICT`/`IDEMPOTENCY_KEY_CONFLICT`/`SETTLEMENT_CONFLICT` | guarded `RECONCILIATION_REQUIRED` + ERROR alert, retries halted on first occurrence | player unblocked (positive-allowlist excludes this state) |
| other non-retryable verified `400/401/403/404/413` | guarded `RECONCILIATION_REQUIRED` + ERROR alert (config fault; retrying cannot fix it) | as above |
| unverified `4xx`, or a code outside the two rows above | stays `PAYOUT_PENDING` (treated as transient; no in-call retry) | sweeper backs off; `20h` halt (§10) |

Note on the sync `PAYOUT`-failure response shape: lifecycle §5.2.5 fixes `200 OK` with the
committed `PAYOUT_PENDING` outcome for *transient* failures. For the `RECONCILIATION_REQUIRED`
row above, the source specs define the persisted state and alert but not the synchronous HTTP
response that already-committed `steps[]` should ride on — grouped under TENSION T-1/T-8 for
WI-SE-003 to lock (this design's constraint: never return an error body that hides a committed
win outcome).

`LOOKUP` (`wallet-lookup`, sweeper only; resolves `WAGER_UNKNOWN` and stale-`INITIATED` claims):

| Casino result | Round transition |
| --- | --- |
| `200` ∧ amount = `total_bet_minor`/100 ∧ gameId matches | single-commit RNG (§ADR-SL-05) → `SETTLED`/`PAYOUT_PENDING` (from `WAGER_UNKNOWN` or stale `INITIATED`) |
| `200` amount/game mismatch | `RECONCILIATION_REQUIRED` + ERROR (never RNG on mismatched money) |
| `404 LEDGER_ENTRY_NOT_FOUND` for a `WAGER_UNKNOWN` whose sender is already fenced (normal sync-exhausted `WAGER_UNKNOWN`, or a stale-`INITIATED`-origin `WAGER_UNKNOWN` observed at/after its confirmation window) | guarded `FAILED` with **synthetic failure payload** `failure_code='WAGER_NOT_COMMITTED'`, `failure_http_status=503` (zero late debit; replayed as terminal non-leaking RFC 7807 `503 WAGER_NOT_COMMITTED` per §8.2 case 4) |
| `404 LEDGER_ENTRY_NOT_FOUND` on a stale-`INITIATED` claim (before confirmation) | guarded `WAGER_UNKNOWN` with `next_retry_at = :now + :wagerConfirmationWindow` (sender lease revoked at claim; confirmation `404` after window → guarded `FAILED` + synthetic payload; `200` before confirmation settles normally) |
| `404 PLAYER_NOT_FOUND`, `401`, `403 GAME_ACCESS_DENIED` | **open mapping — TENSION T-4** (interim safe posture: stay `WAGER_UNKNOWN` / move stale `INITIATED` to `WAGER_UNKNOWN`, ERROR alert, no RNG, no re-POST; resolves at 20h halt) |
| transient `5xx`/`429`/timeout | stay `WAGER_UNKNOWN`, or stale `INITIATED` → guarded `WAGER_UNKNOWN`, `next_retry_at = :now + backoff(attempt_count)` (starts at `30s`; §10) |

Mid-round self-exclusion needs no slot-engine logic beyond the above: casino `PAYOUT` succeeds
within 48h of `wager.createdAt` under our Service JWT (player JWT absent — by design), and
`422 PAYOUT_WINDOW_EXPIRED` lands in the halt row (AC-RND-16). slot-engine's 20h halt (§10)
always fires before casino's 48h window and the 24h idempotency purge; permanent Tier-2 dedup
(ADR-006 D4) keeps even manual replays after 20h safe.

## 10. Multi-Replica Leased Sweeper (REQ-SL-005)

### ADR-SL-08: Lease-claim with `FOR UPDATE SKIP LOCKED`; lease committed before HTTP

- **Decision:** A `@Scheduled` sweeper (poll 30s) per replica claims due rows with bounded batch
  and bounded-concurrency bulkhead so catch-up bursts cannot saturate our DB pool or casino rate
  budgets (600 req/min per operation per ADR-006). Claims cover **two arms**: (1) due
  `WAGER_UNKNOWN`/`PAYOUT_PENDING` rows whose status-checked `next_retry_at ≤ :now` and whose
  lease is free/expired; (2) **stale `INITIATED` rows** whose TX1 in-flight marker
  `locked_until ≤ :now` has expired (sync grace elapsed — H1). Arm 2 is NULL-safe
  (`locked_until IS NULL OR locked_until <= :now`) and the §5 DDL adds
  `CHECK (status <> 'INITIATED' OR (locked_until IS NOT NULL AND lease_owner IS NOT NULL AND
  lease_token IS NOT NULL))` as a DB backstop so an `INITIATED` row can never be unclaimable or
  missing its in-flight marker (L4). Claim is two short transactions;
  a global `next_retry_at IS NULL` row can no longer exist because entry into
  `WAGER_UNKNOWN`/`PAYOUT_PENDING` always initializes it and the §5 `CHECK` enforces it (H3),
  while `(next_retry_at IS NULL OR next_retry_at <= :now)` is kept as defense-in-depth. Both
  claim arms order deterministically by due time then `id` (matching the partial indexes in §5.1
  — CR-1), so replicas contend for the same oldest rows rather than arbitrary ties:

  ```sql
  -- TX-A claim (rows locked only inside this tx; SKIP LOCKED = other replicas skip, never block)
  -- Arm 1: due unresolved retryable rows (WAGER_UNKNOWN / PAYOUT_PENDING), oldest first
  SELECT id FROM game_rounds
  WHERE status IN ('WAGER_UNKNOWN','PAYOUT_PENDING')
    AND (next_retry_at IS NULL OR next_retry_at <= :now)
    AND (locked_until IS NULL OR locked_until <= :now)
  ORDER BY next_retry_at, id LIMIT :batch
  FOR UPDATE SKIP LOCKED;
  -- Arm 2: stale INITIATED rows (synchronous in-flight grace expired; crash recovery).
  -- NULL-safe predicate; the INITIATED-marker CHECK forbids NULL for INITIATED, and this
  -- predicate treats any legacy/defensive NULL as claimable rather than never-claimable.
  SELECT id FROM game_rounds
  WHERE status = 'INITIATED' AND (locked_until IS NULL OR locked_until <= :now)
  ORDER BY locked_until, id LIMIT :batch
  FOR UPDATE SKIP LOCKED;
  -- one fresh fencing token per claimed row; lease_owner is diagnostics only.
  -- Minting a new lease_token revokes the original handler's INITIATED lease (H1 residual).
  UPDATE game_rounds
  SET locked_until = :now + :lease, lease_owner = :replicaId,
      lease_token = gen_random_uuid(), updated_at = :now
  WHERE id IN (:claimed)
  RETURNING id, lease_token;   -- COMMIT before any HTTP; worker keeps id -> :leaseToken map
  -- HTTP phase (no tx open), per claimed row:
  --   INITIATED or WAGER_UNKNOWN -> read-only GET ledger-entries (§9.1 LOOKUP); never re-POST WAGER
  --      200 (amount+game match) -> single-commit RNG (§ADR-SL-05) guarded by lease_token + status
  --      404 LEDGER_ENTRY_NOT_FOUND on stale INITIATED -> guarded WAGER_UNKNOWN with
  --          next_retry_at = :now + :wagerConfirmationWindow (NOT FAILED; confirmation required)
  --      404 on WAGER_UNKNOWN whose sender is fenced -> guarded FAILED + synthetic failure payload
  --      transient -> guarded WAGER_UNKNOWN + backoff
  --   PAYOUT_PENDING -> re-POST payouts with deterministic key; 200 -> guarded SETTLED;
  --      transient -> guarded backoff + lease release; non-retryable -> guarded RECONCILIATION_REQUIRED
  -- TX-B guarded finish: EVERY transition predicates expected status + the row's current
  --   lease_token (:leaseToken from the claim RETURNING) and writes all settlement/backoff fields, e.g.
  UPDATE game_rounds
  SET status = 'SETTLED', balance_after_payout_minor = :balanceAfterPayout, settled_at = :now,
      next_retry_at = NULL, locked_until = NULL, lease_owner = NULL, lease_token = NULL,
      attempt_count = attempt_count + 1, updated_at = :now
  WHERE id = :id AND status = 'PAYOUT_PENDING' AND lease_token = :leaseToken;
  -- transient failure or transient lookup: keep/extend retryable status, set due time, release lease
  UPDATE game_rounds
  SET next_retry_at = :nextRetry, locked_until = NULL, lease_owner = NULL, lease_token = NULL,
      attempt_count = attempt_count + 1, updated_at = :now
  WHERE id = :id AND status IN ('WAGER_UNKNOWN','PAYOUT_PENDING') AND lease_token = :leaseToken;
  -- stale INITIATED + lookup 404 (confirmation wait) or transient lookup -> WAGER_UNKNOWN
  -- :nextRetry = :now + :wagerConfirmationWindow for a 404, else :now + backoff(attempt_count)
  UPDATE game_rounds
  SET status = 'WAGER_UNKNOWN', next_retry_at = :nextRetry,
      locked_until = NULL, lease_owner = NULL, lease_token = NULL,
      attempt_count = attempt_count + 1, updated_at = :now
  WHERE id = :id AND status = 'INITIATED' AND lease_token = :leaseToken;
  -- confirmation lookup 404 (or WAGER_UNKNOWN lookup 404) -> FAILED with synthetic replay payload
  -- (stale-INITIATED 404 only reaches here after its :wagerConfirmationWindow confirmation wait)
  UPDATE game_rounds
  SET status = 'FAILED', failure_code = 'WAGER_NOT_COMMITTED', failure_http_status = 503,
      next_retry_at = NULL,
      locked_until = NULL, lease_owner = NULL, lease_token = NULL,
      attempt_count = attempt_count + 1, updated_at = :now
  WHERE id = :id AND status = 'WAGER_UNKNOWN' AND lease_token = :leaseToken;
  -- non-retryable PAYOUT error or 20h halt -> RECONCILIATION_REQUIRED
  UPDATE game_rounds
  SET status = 'RECONCILIATION_REQUIRED', next_retry_at = NULL,
      locked_until = NULL, lease_owner = NULL, lease_token = NULL,
      attempt_count = attempt_count + 1, updated_at = :now
  WHERE id = :id AND status IN ('INITIATED','WAGER_UNKNOWN','PAYOUT_PENDING')
    AND lease_token = :leaseToken;
  ```

  **Guarded-write rule (M1, CR-2, H1 residual):** every TX-B write carries both the expected
  `status` and the row's current fencing token `lease_token = :leaseToken` (from the claim
  `RETURNING`; `lease_owner` is diagnostics only and never appears in a guard) and sets all fields
  owned by that transition (`balance_after_payout_minor`/`settled_at` only on settle;
  `failure_code`/`failure_http_status` on reconciliation-derived `FAILED`; `next_retry_at` on
  every retryable entry/release, `:now + backoff(attempt_count)` starting at `30s`, cleared on
  terminal statuses). A finish affecting 0 rows means the lease was lost, the row was re-claimed
  (possibly by the same replica, which then holds a different `lease_token`), or another worker
  already resolved the row: the worker **re-reads the persisted row and returns its state**; it
  never performs an unguarded or status-omitting fallback write. The sync request path follows the
  identical rule: before sending `WAGER` and before each retry attempt it performs the short
  guarded lease check `status='INITIATED' AND lease_token=:syncToken AND locked_until > :now`;
  if the check fails it sends nothing further, stops retries and re-reads/reconciles persisted
  state. A stale-`INITIATED` claim overwrites `lease_token`, revoking the handler, so a handler
  resuming after grace expiry cannot send a late `WAGER`/debit. A stale-`INITIATED` lookup `404`
  therefore moves to guarded `WAGER_UNKNOWN` with `next_retry_at = :now +
  :wagerConfirmationWindow`; only a confirmation `404` at/after that due time (sender fenced,
  revocation window elapsed) transitions to `FAILED` (synthetic `WAGER_NOT_COMMITTED`/503,
  replayed as terminal non-leaking RFC 7807 `503 WAGER_NOT_COMMITTED` per §8.2 case 4). A
  normal `WAGER_UNKNOWN` `404` (sender already exhausted/fenced) transitions directly to `FAILED`
  with the same synthetic payload. Single-commit creating `PAYOUT_PENDING` sets the creator's
  lease (`lease_owner = :handlerId`, `lease_token = :syncToken`, `locked_until = next_retry_at =
  :now + :syncPayoutGrace`), its `200`/transient/non-retryable writes are guarded on
  `status='PAYOUT_PENDING'` and `lease_token = :syncToken` (0 rows ⇒ re-read and return persisted
  state), and a transient write releases the lease with `next_retry_at = :now + 30s`.
  Consequently a sweeper cannot claim a freshly created `PAYOUT_PENDING` row while the synchronous
  request is still completing `PAYOUT`, and an expired-lease race can never regress
  `SETTLED → PAYOUT_PENDING` or settle without storing
  `balance_after_payout_minor`/`settled_at`.

  **Caller-to-token mapping (CR-2):** the sync request path passes `:leaseToken = :syncToken`
  (minted at TX1 and carried through the single-commit creator lease into its guarded
  `PAYOUT_PENDING` finish/non-retryable writes); the sweeper passes the `:leaseToken` returned by
  its claim `RETURNING` for that row on every TX-B write and on the leased single-commit
  (`WAGER_UNKNOWN`/stale-`INITIATED` lookup `200`). A worker never substitutes another
  acquisition's token or `lease_owner`; any token mismatch affects 0 rows and is followed by a
  re-read with no fallback write.

  Grace/lease defaults (tunable config, not contract; each must exceed the bounded worst-case
  HTTP/retry budget): `lease = 5m` for a claimed row (lookup/payout each ≤ ~4×(1s connect + 6s
  read) + ≤ ~1.4s retry backoff); `syncWagerGrace = 2m` for the TX1 `INITIATED` in-flight marker
  (sync `WAGER` ≤ ~4×(1s + 3s) + backoff < 20s); `syncPayoutGrace = 60s` for the creator lease
  on `PAYOUT_PENDING` (sync `PAYOUT` ≤ ~4×(1s + 6s) + backoff < 35s). `:leaseGrace` is the
  creator's grace for that row (`:syncPayoutGrace` on the sync path; `:lease` when the sweeper's
  single-commit creates `PAYOUT_PENDING`). `:wagerConfirmationWindow = 60s` is the stale-`INITIATED`
  confirmation wait after revocation (exceeds the client single-attempt timeout 1s+3s plus
  casino's 5s `lock_timeout` plus margin; any request sent before revocation is bounded by that
  budget). Lease tokens are never reused: every acquisition
  (TX1 in-flight marker, single-commit creator lease, sweeper claim) mints a fresh UUID — claims
  via DB `gen_random_uuid()` (PostgreSQL 13+ built-in), which is lease infrastructure and never
  an `RngPort` draw. Tests manipulate injected `Clock` to expire leases deterministically.
- **Lease-expiry safety:** if a lease expires mid-processing, another replica may re-claim (or
  the same replica may claim it again); correctness does not depend on lease exclusivity at HTTP
  time — casino deterministic keys + permanent dedup make duplicate `PAYOUT` attempts idempotent,
  the status guard in ADR-SL-05 makes duplicate RNG commits no-ops, and the fencing
  `lease_token` + expected-`status` predicate stops a stale finisher overwriting newer state.
  Because every re-claim mints a new `lease_token`, even a same-replica stale worker (which
  shares `lease_owner`) is fenced (CR-2). The lease is a work-distribution + rate-limiting
  mechanism, not the correctness mechanism (that layering is deliberate).
- **Backoff/escalation (injected `Clock`, origin = immutable `created_at` — L1):** per-round
  exponential backoff `30s → 1m → 2m → 5m → 15m` cap stored in `next_retry_at` (entry into
  `WAGER_UNKNOWN` sets `:now + 30s`; entry into `PAYOUT_PENDING` sets `:now + :leaseGrace`
  matching its creator lease; never left `NULL`). On a retryable finish/release, the next
  `next_retry_at` is `:now + backoff(attempt_count)`, starting at `30s`.
  Unresolved age is always `Clock.now() − created_at` (never `updated_at`), for all three
  unresolved statuses including stale `INITIATED`: `> 1h` → structured `WARN` + stuck-round
  metric (retries continue); `≥ 20h` → halt retries, **guarded** transition to
  `RECONCILIATION_REQUIRED` + `ERROR` alert (checked on claim before any HTTP call). Because the
  active index is a positive allowlist (§5), the halted player can immediately spin again under
  a new key (AC-RND-17/CONC-RND-8) — the 20h state is an ops queue entry, not a player lockout.
- **Alternatives:** Leader-only scheduling (rejected: needs election infra; a partitioned leader
  silently stalls reconciliation); `FOR UPDATE` blocking claim (rejected: replicas queue behind
  each other's claims and duplicate work after timeouts); per-replica in-memory queues (rejected:
  lost on crash, invisible across replicas); `lease_owner = replicaId` as the fencing token
  (rejected: a same replica re-claiming after lease expiry reuses the id, so a stale in-flight
  worker could still pass the guard and overwrite newer state — CR-2; the per-claim `lease_token`
  closes this); immediate claim-by-update without row locks
  (rejected: two replicas can both pass the `UPDATE` and need a fencing predicate anyway;
  `SKIP LOCKED` claim is the standard PostgreSQL idiom and gives deterministic single-claimant
  discovery in one round-trip); sweeping only `WAGER_UNKNOWN`/`PAYOUT_PENDING` and trusting the
  request handler to advance `INITIATED` (rejected: a crash after TX1 strands the debit and
  permanently locks the player — H1).
- **Consequences:** Sweeper correctness under CONC-RND-4 is testable with two claimants on one DB
  (Testcontainers + `Clock` manipulation); ops burden is two alerts (WARN/hour-stuck,
  ERROR/20h-halt). Deterministic tests required in addition to CONC-RND-1…8: (a) crash after the
  `INITIATED` commit **before** any `WAGER` send (grace expires via `Clock` → sweeper stale claim →
  lookup `404` → guarded `WAGER_UNKNOWN` with confirmation due time, NO immediate `FAILED`; after
  `:wagerConfirmationWindow` a confirmation lookup `404` → guarded `FAILED` with
  `failure_code='WAGER_NOT_COMMITTED'`, `failure_http_status=503`, lock released, no debit);
  (a2) same-key replay of that lookup-404 `FAILED` round returns the persisted fixed RFC 7807
  `503 WAGER_NOT_COMMITTED` replay without re-WAGER/RNG/debit (§8.2 case 4); (b) crash after the
  `INITIATED` commit **after** casino committed `WAGER` `200` (stale claim → lookup `200` →
  single-commit RNG once with entry `balanceAfter`, no duplicate `POST wagers`); (c) sync-vs-sweeper
  race on a `PAYOUT_PENDING` row created by single-commit (sweeper skips while sync lease is live;
  after a simulated expired lease a stale finish affects 0 rows, never regressing
  `SETTLED`→`PAYOUT_PENDING` and never settling without `balance_after_payout_minor`); (d)
  escalation thresholds anchored to `created_at` via injected `Clock`; (e) same-replica re-claim
  after lease expiry — the re-claim mints a new `lease_token`, so the stale worker's
  TX-B/single-commit affects 0 rows (CR-2); (f) **resumed stale handler:** a handler pauses past
  grace expiry while the sweeper claims/revokes the `INITIATED` row (new `lease_token`), then the
  handler resumes and attempts `WAGER` — its pre-send lease check fails, it sends NO `WAGER`/debit
  and re-reads/reconciles persisted state; (g) sticky ambiguity chain: attempt 1 times out after
  casino committed `WAGER`, attempt 2 gets verified `429`/`503` or connect-refused → `WAGER_UNKNOWN`
  (never `FAILED`) and lookup `200` reconciles via single-commit RNG (§9.1, ADR-SL-06).

## 11. Math Architecture (REQ-MT-001…003)

Slice 1 math is two-artifact configuration evaluated by one reusable kernel: every game ships a
Game Descriptor plus an immutable Math Pack (§11.1–11.2), and the two-artifact separation is what
lets bet tiers/UI hints change without touching certified math.

### ADR-SL-09: Two-artifact separation; pure Java exact-integer kernel; unbiased `RngPort`

- **Decision:** Two strictly validated JSON artifacts per game (lifecycle of config in §11.1–11.2):
  (1) a mutable-by-design **Game Descriptor** binding `gameId` → active math pack + commercial/UI
  config, and (2) an **immutable, SHA-256-hashed Math Pack** holding all certified math.
  `presentation` hints live only in (1), outside `mathHash`, and must never consume outcome
  `RngPort` draws or influence evaluation. The evaluator is a framework-free pure Java kernel over
  `long` minor units with zero floating-point in bet/paytable/payout paths; conversions to/from
  scale-2 `BigDecimal` happen only at REST/DB/wallet boundaries.
- **Alternatives:** Single monolithic config per game (rejected: a UI skin or bet-tier change
  would invalidate certified math and force re-verification — AC-MATH-1 exists to forbid this);
  `BigDecimal`/`double` in the hot kernel (rejected: rounding drift, slower, and paytable values
  are integers by construction); Python/spreadsheet certification as truth (rejected: REQ-MT-003 —
  certification must run the exact production Java evaluator; scratchpads are exploration aids only).

### 11.1 Artifact 1 — Game Descriptor (`slots/games/<gameId>.json`, REQ-MT-001)

`gameId` (`^[a-z0-9][a-z0-9-]{0,63}$`, must equal filename and casino `allowedGameIds` entry),
`displayName`/`description` (trademark-free), `mathModelRef{mathModelId, activeVersion}`,
`betting{coinValuesMinorUnits[] (strictly ascending long >0), defaultCoinValueMinorUnits (∈ list),
maxWinMultiplier (>0)}` satisfying ADR-006 ceilings
(`minBet = min(coins)×costInCredits ≥ 1` minor unit; `maxBet = max(coins)×costInCredits ≤ effectiveMaxWagerAmount`;
`maxBet×maxWinMultiplier ≤ effectiveMaxPayoutAmount`), and `presentation{}` UI-only hints.
`costInCredits` is read from the referenced Math Pack (single source of truth for line count/cost);
the ceiling cross-check therefore runs **after** both artifacts load (§11.5), not per-file.

### 11.2 Artifact 2 — Immutable Math Pack (`slots/math/<mathModelId>/<semver>.json`, REQ-MT-001)

Header (`schemaVersion=1`, `mathModelId`, `version`, `mechanicType=FIXED_PAYLINES` in Slice 1,
`targetRtpBps` integer basis points in `(0,10000)`), mandatory `provenance{referenceUrls,
license, originality}` (non-empty; trademark denylist enforced — e.g. "Megaways" rejected),
`board.defaultReelHeights[]`, closed ASCII `symbols[]` (`^[A-Z0-9_]{1,24}$`, unique, typed roles
`REGULAR|WILD|SCATTER`), `evaluation{mode=PAYLINES_LEFT_TO_RIGHT, costInCredits>0, paylines[]}`
(each payline: one in-bounds row per reel, unique ids, no duplicate coordinate paths),
`paytable[]` (`(symbolId, matchCount, scope?) → payInCredits` strictly positive `long`,
`matchCount ∈ [1, reelCount]`; `scope ∈ {PAYLINE, SCATTER}` defaulting to `PAYLINE`: `SCATTER`-scope
entries are board-count awards for `SCATTER`-role symbols only, while `REGULAR`/`WILD` symbols carry
only `PAYLINE`-scope entries — semantics in §11.3), mode-scoped `reelSets[]` (≥1 `BASE`, exactly `reelCount` strips,
`strip.length ≥ visibleRows`), optional weight-only `weightedTables[]` (`weight` positive `long`
only — manual cumulative/range fields forbidden), additive discriminated `features[]` (Slice 1:
`[]` for `classic-3reel`; unknown `type`/properties rejected), finite caps
(`maxFeatureSpins ≥0, maxRespins ≥0, maxStepsPerRound ≥1, maxWinCapInCredits ≥1`, and
`maxWinCapInCredits ≤ costInCredits × maxWinMultiplier` per binding descriptor). Any content change
requires a SemVer bump + re-verification; `(mathModelId, version)` is immutable once committed.

**`mathHash` canonicalization (architect decision, reviewer-visible):** SHA-256 over the
*canonical serialization* of the parsed pack — UTF-8, recursively key-sorted, compact separators —
computed by the same loader code path in `./gradlew check`, at startup, and in `verifySlotMath`.
*Rationale:* formatting-only edits (whitespace/key order) must not invalidate certification
(AC-MATH-1 spirit), while any semantic edit changes the hash. *Rejected alternative:* raw-file-bytes
hash (simpler, but makes every reformat a re-certification event and couples certification to
editor settings). Strict parsing (duplicate-key detection, coercion rejection, §11.5) runs before
canonicalization, so two different byte strings hashing equal would require semantic equality.
The loaded `mathHash` must equal the committed verification report's (§11.5 gate 8).

### 11.3 Pure Java kernel & `RngPort` (REQ-MT-002)

```text
SlotEvaluator.evaluate(pack: MathPack, bet: BetContext, rng: RngPort): Evaluation
  BetContext = (coinValueMinorUnits)          // costInCredits read from pack
  Evaluation = (totalWinMinorUnits, steps: List<StepEvent>, winningPaylines)
  totalBetMinorUnits    = Math.multiplyExact(coinValueMinorUnits, pack.costInCredits)
  lineWinMinorUnits     = Math.multiplyExact(payInCredits, coinValueMinorUnits)
  scatterWinMinorUnits  = Math.multiplyExact(scatterPayInCredits, coinValueMinorUnits) // 0 if none
  totalWinMinorUnits    = min(addExact(Σ line wins, scatterWinMinorUnits),
                              multiplyExact(maxWinCapInCredits, coinValueMinorUnits))
```

**Evaluation semantics (normative for Slice 1 kernel and Slice 1b config-only reuse — M3).** The
kernel implements both payline and scatter rules from day one; `classic-3reel` simply declares no
`WILD`/`SCATTER` symbols and only `PAYLINE`-scope paytable entries, so its behavior is unchanged.

- **Payline (`PAYLINES_LEFT_TO_RIGHT`, scope `PAYLINE`):** for each payline, scan positions
  left-to-right (reel 0 → reelCount−1). For each candidate paytable symbol `S` that is
  `REGULAR` or `WILD` and has `PAYLINE`-scope entries, count the leading run of positions showing
  `S` or `WILD` (a `WILD` substitutes for any `REGULAR` symbol, and also for itself; a `SCATTER`
  symbol never matches and `WILD` never substitutes for `SCATTER`). Take `S`'s greatest declared
  `matchCount ≤ that run`; its `payInCredits` is the candidate win. Per payline the **single**
  highest-paying candidate wins, with a deterministic tie-break by earliest `S` in the pack's
  `symbols[]` order (a line containing only `WILD`s is evaluated the same way: every declared
  `PAYLINE` candidate `S` matches the full run, so the highest-paying entry wins; a `WILD` symbol
  may carry its own `PAYLINE` paytable entries). Emit at most one `PAYLINE_WIN` per payline,
  recording the winning (substituted) symbol id, `matchCount`, and the payline id.
- **Scatter (scope `SCATTER`):** `SCATTER`-role symbols pay by **board count**, independent of
  paylines and reel adjacency. For each declared `SCATTER`-role symbol, count that symbol's own
  visible occurrences on the final board across all reels and visible rows (`WILD` never counts as
  `SCATTER`, and different scatter symbols are **not** aggregated into one combined count). Look up
  the greatest declared `SCATTER`-scope `matchCount ≤` that symbol's count. If at least one scatter
  symbol qualifies, choose the single highest `payInCredits` with deterministic tie-break by
  earliest symbol in the pack's `symbols[]` order, and emit exactly one `SCATTER_WIN` step recording
  the winning symbol id, its actual board count, the declared `payInCredits`, and the win; if no
  scatter symbol qualifies, omit `SCATTER_WIN`. Scatter wins are added to line wins before the
  single `maxWinCapInCredits` clamp.
- **Scope validation:** `S`'s paytable entries must all match its role: `SCATTER` role ⇒ only
  `SCATTER` scope; `REGULAR`/`WILD` role ⇒ only `PAYLINE` scope. Duplicate `(symbolId, matchCount,
  scope)` keys are rejected.
- Exact overflow-checked `long` arithmetic throughout; a config that *could* overflow is rejected
  at validation time (§11.5 gate 6 — M2), and `*Exact` failures at runtime are bugs (fail the
  round's evaluation; round stays unresolved for sweeper/ops — never clamp silently).
- `RngPort` exposes one operation: unbiased bounded uniform `int nextInt(int bound)`, `bound > 0`.
  Reel stops are drawn per-reel; weighted entries draw `nextInt(totalWeight)` over exact positive
  integer weights (validator caps `totalWeight ≤ Integer.MAX_VALUE` so the `int` port suffices —
  Slice 1 games are far below this; widening the port is a future ADR if a pack ever needs it).
  Production adapter: `java.security.SecureRandom`-backed (JDK rejection sampling ⇒ no modulo bias).
  Test/verification adapters: deterministic seeded implementations behind the same port.
  **Forbidden in production math paths (ArchUnit):** `Math.random()`, `new Random`, `ThreadLocalRandom`,
  `SplittableRandom`, any hand-rolled `% bound` reduction.
- The kernel is deterministic given `(pack, bet, stop sequence)`: golden spins (§11.5) pin this.

### 11.4 `steps[]` production (Slice 1, `FIXED_PAYLINES`)

The kernel emits an ordered, discriminated step list persisted as JSONB in `game_rounds.steps` and
returned verbatim (PixiJS is a stateless script player; exact wire schema is WI-SE-003's):

1. `SPIN_LAND` — final visible symbol matrix per reel (the authoritative stops).
2. `PAYLINE_WIN` ×N — one per winning payline: payline id, winning (post-substitution) symbol id,
   match count, line win (minor units in the persisted internal form; wire conversion is
   API-designer's).
3. `SCATTER_WIN` — at most one per round when `SCATTER` board count qualifies: scatter count,
   scatter pay credits, win in minor units (emitted only when the pack has `SCATTER`-scope pays;
   `classic-3reel` never emits it).
4. `ROUND_COMPLETE` — terminal step carrying `totalWinMinorUnits`.

`maxStepsPerRound` bounds the list (validator + kernel assertion). Step emission is part of the
certified evaluation: golden-spin tests compare full step lists, not just totals.

### 11.5 Fail-fast validation — same suite in `./gradlew check` AND at startup (REQ-MT-002)

One validator implementation, invoked in both places; any violation blocks the build or aborts
startup with a file+field-identifying error (AC-MATH-4…8):

1. **Strict deserialization:** unknown properties rejected (`FAIL_ON_UNKNOWN_PROPERTIES`), duplicate
   keys rejected, implicit coercions rejected (stringified ints, floats/strings in integer fields,
   numeric booleans) — enforced at the Jackson token level, not post-parse casts.
2. **Closed symbol universe & paytable scope:** every `symbols[].id` matches `^[A-Z0-9_]{1,24}$`;
   every reference in `reelSets/paytable/weightedTables/features` resolves to a declared symbol;
   paytable `scope` matches the symbol's role (`SCATTER` ⇒ `SCATTER` only; `REGULAR`/`WILD` ⇒
   `PAYLINE` only); duplicate `(symbolId, matchCount, scope)` keys rejected.
3. **Structural integrity:** reel counts match `defaultReelHeights`; strips `length ≥ visibleRows`;
   payline coordinates in bounds, unique ids, no duplicate paths; paytable `matchCount ∈ [1, reelCount]`.
4. **Weights & caps:** `weight > 0`, total weight overflow-checked; all finite caps present/consistent.
5. **Betting & ADR-006 ceilings:** coins strictly ascending positive; default ∈ list; min/max bet and
   `maxBet×maxWinMultiplier` within **effective** ceilings (min of ADR-006 globals
   10,000.00/1,000,000.00 and any tighter configured per-service caps — slot-engine cannot query
   casino for its caps, so effective ceilings are deployment configuration that must be kept in sync;
   TENSION T-6); `maxWinCapInCredits ≤ costInCredits×maxWinMultiplier`.
6. **Worst-case arithmetic overflow across allowed coins (M2, AC-MATH-2):** for **every** descriptor
   binding, with `maxCoin = max(coinValuesMinorUnits)`, prove via `Math.*Exact` (validation-time
   check, no clamping) that all kernel arithmetic fits in signed `long`: `maxCoin × costInCredits`;
   every paytable entry's `payInCredits × maxCoin`; the exact sum of maximum possible per-payline
   wins (`Σ over paylines of max applicable PAYLINE payInCredits × maxCoin`, computed with
   `addExact`) plus the maximum scatter award (if any) — i.e. the total line/scatter win sum before
   cap; and `maxWinCapInCredits × maxCoin`. Any overflow fails build/startup with the offending
   artifact file + field/entry, with negative fixtures committed to `./gradlew check`.
7. **Provenance/trademark hygiene:** `provenance` fields non-empty; denylisted trademark terms rejected.
8. **`mathHash` parity:** hash of every loaded pack equals its committed verification report; a
   post-certification edit fails build and startup alike.

`./gradlew check` additionally runs golden spins (losing / single-line / multi-line / top-symbol /
win-cap boundary; AC-MATH-10), parameterized `WILD`/`SCATTER` golden fixtures (wild substitution,
all-wild line, scatter count thresholds, mixed line+scatter+cap — pinning the §11.3 semantics so
Slice 1b onboarding needs no evaluator change; AC-MATH-11), overflow negative fixtures (§11.5
gate 6), and a fast seeded smoke simulation (seconds), keeping the full 10M-spin run out of the
per-compile path.

### ADR-SL-12: `./gradlew verifySlotMath` — exact proof + deterministic sharded Monte Carlo (REQ-MT-003)

- **Decision:** A dedicated cacheable Gradle task (`verifySlotMath`; declared inputs = both artifacts,
  outputs = verification report) executing the **production** evaluator:
  (a) **exact combinatorial proof** whenever total stop combinations ≤ 10,000,000 (e.g.
  `classic-3reel` 32³=32,768) — 100% enumeration, exact RTP/hit-frequency/variance/max-win;
  (b) **deterministic sharded Monte Carlo for every pack** — fixed spin count (10M Slice 1/1b;
  100M high-volatility/jackpot slices), fixed shard split with ordered reduction and per-shard
  seeded `RngPort` adapters, byte-identical metrics for identical `(seed, shardCount)` input on any
  machine; every bet mode/branch certified separately when they exist. Pass thresholds are the
  spec's: exact RTP within ±5bps of `targetRtpBps` (or exact equality when target is PAR-derived),
  Monte Carlo observed RTP within `ci95`, observed max win ≤ `maxWinCapInCredits`.
  Committed per-pack artifacts: PAR sheet `docs/math/<mathModelId>-<semver>.md` + checksummed report
  `{mathModelId, mathVersion, mathHash, verificationMode, seed, spinCount, shardCount, exactRtpBps?,
  observedRtp, stdDev, hitFreq, maxObservedWinCredits, ci95Low, ci95High, status=PASSED}`.
- **Alternatives:** Certifying a Python model and porting results (rejected: model/port drift is
  precisely what REQ-MT-003 forbids); Monte-Carlo-only for small state spaces (rejected: sampling
  error where exact proof is cheap); including the 10M run in `./gradlew check` (rejected: compile
  latency — the fast smoke + golden spins guard `check`, the full run guards release/commit of packs).
- **Slice 1b consequence (config-only reuse, M3):** the `WILD` substitution and `SCATTER`
  board-payout semantics (including paytable `scope`, per-payline best-candidate/tie-break rule,
  and `SCATTER_WIN` step) are fully specified in §11.2–§11.4 and implemented in the Slice 1 kernel,
  exercised by parameterized golden fixtures and validator checks (§11.5) even though
  `classic-3reel` itself declares no `WILD`/`SCATTER`. A 5-Reel Multi-Payline game (5×3, 10–20
  paylines, `WILD` substitution + `SCATTER` pays) therefore onboards via a new descriptor + new pack
  + PAR/report + new UI skin with **zero evaluator changes** (AC-MATH-11); Slice 1b (WI-SE-015,
  not a Slice 1 deliverable) must add its own WILD/SCATTER golden fixtures and pass all validation
  and `verifySlotMath` gates without editing `math.kernel`, and any uncovered semantic gap requires
  an ADR amendment before implementation (§11.6).

### 11.6 Hooks consumed by out-of-scope work

REQ-MT-004/WI-SE-005 (ceremony) consumes: the two artifact schemas (§11.1–11.2), `provenance`
block, `verifySlotMath` task + report format, and this document's ADR amendment rule (a new mechanic
primitive that needs kernel/state-machine changes updates `architecture.md` ADRs **before**
implementation). REQ-UI/WI-SE-004/011/012 consumes: §6 response semantics + `steps[]` (§11.4).
Lobby `launchPath` activation (WI-SE-010) is a `casino`-side catalog change; the only slot-engine
obligation is that `gameId` in the descriptor equals the Lobby/`allowedGameIds` string.

## 12. Security Self-Check (against ADR-006 threats & REQ-SL-002)

This section is the author's self-check, **not** the review gate (§17). Mapping of ADR-006 threat
controls to the slot-engine side:

| Threat/control (ADR-006) | Slot-engine enforcement in this design |
| --- | --- |
| TM-H1/H2 service auth, pre-DB `allowedGameIds` | Outbound calls use only our Service JWT; we never call wallet endpoints for a `gameId` not in our loaded catalog, and casino re-checks pre-DB anyway (defense in depth — our catalog check is not the security boundary, casino's is). |
| TM-H2 existence oracles | Round reads ownership-scoped `404` (§ADR-SL-11); `/config` unknown game `404`; wallet-error translation to player-facing responses is non-leaking (§9.1) |
| TM-H3 dual-chain/filter hygiene (casino side) | slot-engine filters constructed in config, never `@Component`; strict firewall defaults kept; JWKS endpoint is consumed, not exposed |
| TM-M3 zero-PII logging | Logs/metrics/spans never contain player/service JWTs, `Authorization`, or PII; `playerId` excluded from logs and **never** a metric tag; `roundId` may appear in logs (audit join key, not PII) but never as a metric tag; structured wallet-outcome logs use the bounded field set of ADR-006 §5 spirit (`gameId, roundId-as-externalReferenceId, operation, outcome, correlationId, traceId`) |
| TM-M4 strict patterns, no silent trim | `Idempotency-Key`, `gameId`, correlation-id regexes enforced exactly as sourced; amounts scale ≤2 validated before conversion |
| TM-L2 deterministic time/coverage | Injected `Clock` everywhere (JWKS TTL, sweeper, JWT expiry); math/auth/saga packages inside JaCoCo/Pitest gated sets (WI-SE-006) |
| Replay/double-spend | Deterministic wallet keys + casino permanent dedup; lookup-before-conflict + single-commit RNG (§8) |
| JWKS abuse (casino 120 req/min IP) | Cached JWKS `max-age=300`+`ETag`; unknown-`kid` refresh ≤1/30s/replica (§7) |

Trust-boundary residual (inherited from ADR-006 TM-H4, restated for slot-engine reviewers):
casino bounds a compromised slot-engine via `allowedGameIds`, prior-wager requirement, per-service
caps, 48h window, and rate limits. Our side adds: signing-key custody (env/secret, rotation via
`kid`), and the invariant that slot-engine code paths issuing `PAYOUT` exist only behind the
single-commit transition (no free-standing credit endpoint).

## 13. Observability & Performance

- **Propagation:** W3C `traceparent` and validated `X-Correlation-Id`
  (`^[A-Za-z0-9._-]{1,128}$`, silent UUID fallback, echoed on responses) flow browser → slot-engine
  → casino (JWKS + wallet calls).
- **Metrics (bounded tags only):** round outcomes `{game_id∈loaded catalog|invalid, status}`;
  wallet client `{operation∈wager|payout|lookup, outcome∈success|replayed|nonretryable|transient|ambiguous|circuit_open}`;
  JWKS `{outcome∈cache_hit|refresh|unknown_kid|unavailable}`; sweeper counters/gauges
  `stuck_over_1h`, `reconciliation_required`, backlog by status. **Never** `playerId`/`roundId` tags.
- **Alerts:** sweeper WARN at >1h stuck, ERROR at 20h halt (§10); payout-anomaly signals are
  casino-side (ADR-006) — slot-engine additionally ERROR-alerts on every §9.1 contract-fault row.
- **Performance budget:** p99 sync spin <400ms locally (casino tx <150ms each per ADR-006 NFRs +
  kernel <5ms + one DB commit); sweeper work is off-request-path and bulkhead-bounded.

## 14. Failure-Mode Summary

Covered normatively in §4 (degradation), §9.1 (error mapping), §10 (sweeper) and lifecycle
CONC-RND-1…8. The money/lock invariants every failure path must preserve:

1. **No spin without a confirmed wager** (every `WAGER` attempt verified pre-commit reject or
   provably never sent ⇒ `FAILED`, RNG never invoked — AC-RND-12). Only when EVERY attempt in the
   `wallet-wager` retry chain was a verified pre-commit rejection or never sent may the round map
   to `FAILED`; the sticky `possiblyCommitted` flag set by any ambiguous attempt (outcome lost,
   `502`/`504`, unverified proxy `503`/`429`/body) forces `WAGER_UNKNOWN` at exhaustion even if a
   later attempt got verified `429`/`503` or connect-refused, and reconciles read-only (§9.1,
   ADR-SL-06, H2 residual). No debited round is ever marked `FAILED`: a stale-`INITIATED` lookup
   `404` moves to `WAGER_UNKNOWN` confirmation wait before any `FAILED` transition (H1 residual).
2. **No outcome change after the single commit** (guarded update; replays read persisted state — AC-RND-14).
3. **No fabricated balance** (`balanceAfterPayout` stays `null` until casino confirms — AC-RND-15).
4. **Every persisted state is recoverable and fenced** — a crash after the `INITIATED` commit leaves
   the row claimable after its in-flight grace via read-only lookup (§10, H1); the sync handler
   checks its `INITIATED` lease before every `WAGER` send/retry and aborts without sending if the
   row was reclaimed/revoked (H1 residual); every entry into
   `WAGER_UNKNOWN`/`PAYOUT_PENDING` carries a status-checked non-null `next_retry_at` (H3, CR-1),
   so the sweeper due-scan (`next_retry_at <= :now`, deterministic `(next_retry_at, id)` order)
   always sees synchronously created rows and failed sweeps reschedule them via backoff; every
   `INITIATED` row is DB-enforced to carry its in-flight marker and Arm-2 claim is NULL-safe (L4);
   every persisted `FAILED` round replays its persisted client-facing outcome (`403 SELF_EXCLUDED`,
   `422 INSUFFICIENT_FUNDS`, or terminal non-leaking `503 WAGER_NOT_COMMITTED`, including
   reconciliation-derived synthetic `WAGER_NOT_COMMITTED`/503) per §8.2 case 4; and
   every transition/finish write is guarded by expected `status` plus the row's per-acquisition
   `lease_token` fence (M1, CR-2) — `lease_owner` is diagnostics only, so even a same-replica
   re-claim after lease expiry fences the stale worker.

Plus the availability invariant: a halted round never bricks its player (positive-allowlist, §5;
no unresolved state — including abandoned `INITIATED` — can lock a player out past the sweeper's
escalation/terminal transitions).

## 15. ADR Index

| ADR | Decision | § |
| --- | --- | --- |
| ADR-SL-01 | Dedicated `slot_engine` PostgreSQL, least-privilege runtime role, one owned table | §5 |
| ADR-SL-02 | Persist-before-call; in-flight `INITIATED` marker; zero DB transactions across HTTP; no outbox in Slice 1 | §8.3, §3 |
| ADR-SL-03 | Six-state enum; `AWAITING_ACTION` absent until Slice 6 | §8 |
| ADR-SL-04 | Lookup-before-conflict + `request_hash` + positive-allowlist active index | §8.2, §5 |
| ADR-SL-05 | Single-commit RNG guarded atomic update; initializes `next_retry_at`/creator lease (`lease_token`) on `PAYOUT_PENDING`; guarded by `lease_token` + expected `status` | §8.4 |
| ADR-SL-06 | `WAGER_UNKNOWN` reconciles read-only; provable-pre-commit-only `FAILED`; asymmetric `PAYOUT` retry rule | §8 |
| ADR-SL-10* | Stateless JWKS auth inbound; per-service Service JWT outbound (header/startup-validated); player JWT never forwarded | §7 |
| ADR-SL-07 | Separate `wallet-wager`(3s)/`wallet-payout`(6s)/`wallet-lookup`(6s) Resilience4j clients | §9 |
| ADR-SL-08 | Multi-replica leased sweeper: `FOR UPDATE SKIP LOCKED`, per-claim `lease_token` fencing, stale-`INITIATED` recovery, armed `next_retry_at`, lease-before-HTTP, guarded finish writes, backoff, `created_at`-anchored 1h/20h | §10 |
| ADR-SL-09 | Two-artifact separation, canonical `mathHash`, pure Java exact-integer kernel, unbiased `RngPort` | §11 |
| ADR-SL-12 | `./gradlew verifySlotMath`: exact combinatorial + deterministic sharded Monte Carlo on production evaluator; WILD/SCATTER config-only reuse | §11.5 |
| ADR-SL-11 | Ownership-scoped reads with oracle-free `404` | §6 |

*Numbered to keep the auth decision adjacent to its REQ-SL-002 home; index order is by section.*

## 16. Implementation Handoff (build slices remain gated on #103)

| Slice | Delivers (this design's sections) |
| --- | --- |
| WI-SE-006 scaffold | §3 packages/rules, §5 `slot_engine` DB + Flyway `V1` (status-checked `next_retry_at`, deterministic due-scan/stale-`INITIATED` indexes, `lease_token` fencing column + lease CHECK, `INITIATED` in-flight-marker CHECK, synthetic failure payload columns), runtime role, `Clock` bean, ArchUnit Clock/RngPort/filter rules, quality gates |
| WI-SE-007 math | §11 artifacts (incl. paytable `scope`, WILD/SCATTER validation), loader/validator (both `check` + startup, including gate 6 worst-case overflow + negative fixtures), kernel with WILD substitution/SCATTER payout, `RngPort`, golden spins incl. WILD/SCATTER fixtures, `./gradlew verifySlotMath` |
| WI-SE-008 rounds+auth | §6 routes (incl. POST `404 GAME_NOT_FOUND` catalog check), §7 JWKS auth, §5 schema indexes, §8.2 decision table + creation race handling |
| WI-SE-009 saga+sweeper | §7 Service-JWT minter + startup validation, §9 three resilience clients + error mapping (sticky `possiblyCommitted` retry chain; every-attempt-verified-only `FAILED`), §8.3/8.4 saga + pre-send/retry `INITIATED` lease check + guarded sync finish writes, §10 sweeper (stale-`INITIATED` recovery with confirmation window, `lease_token`-guarded TX-B, per-claim fencing token, `created_at` escalation, synthetic `WAGER_NOT_COMMITTED`/503 replay payload) + deterministic tests for crash-after-`INITIATED` pre/post-WAGER and confirmation 404, lookup-404 FAILED same-key replay, resumed stale-handler no-send/no-debit, sticky-ambiguity retry chain (timeout-after-commit then verified 429/503/connect-refused → `WAGER_UNKNOWN` reconciled via lookup), sync-vs-sweeper race, and same-replica re-claim stale-fence |

Dependencies not resolved by this document: WI-SE-003 wire contract (see T-1/T-3/T-8),
WI-SE-005 ceremony artifacts (REQ-MT-004), Slice 0 implementation of ADR-006 incl. the read-only
lookup addendum (WI-SE-001) for live integration tests.

## 17. Open Tensions, Assumptions & Review Gates

**Resolved in this revision (2026-12-17 review fixes — H1–H3, M1–M3, L1–L3, CR-1, CR-2, plus
iteration-2 follow-ups — no longer open findings):**

- **H1 Stale-`INITIATED` crash recovery:** TX1 now writes an in-flight marker (`lease_owner =
  :handlerId`, `lease_token = :syncToken`, `locked_until = :now + :syncWagerGrace`); the sweeper
  claims abandoned `INITIATED` rows after the grace expires and resolves them via the read-only
  lookup (`200` → single-commit RNG with amount/game cross-check; `404` → guarded `WAGER_UNKNOWN`
  with `:wagerConfirmationWindow` due time, then confirmation `404` at/after the window →
  `FAILED` with synthetic `WAGER_NOT_COMMITTED`/503; transient → `WAGER_UNKNOWN` with backoff).
  See ADR-SL-02, §8.3, §10, §5.
- **H1 residual — stale-`INITIATED` sender fencing & confirmation:** the sync handler now checks
  `status='INITIATED' AND lease_token=:syncToken AND locked_until > :now` immediately before
  every `WAGER` send and before each retry attempt, aborting without sending and stopping retries
  if the lease was reclaimed/revoked; stale-`INITIATED` lookup `404` never transitions straight to
  `FAILED` and requires a confirmation `404` after `:wagerConfirmationWindow` (sender provably
  fenced/live impossible). Deterministic test covers a resumed handler after grace expiry sending
  no `WAGER`/debit. See §5, ADR-SL-02, §8.3, §9.1, §10, §14.
- **H2 `WAGER` error mapping:** only a verified casino RFC 7807 pre-commit rejection (recognized
  `errorCode`; required for `503`/`429`) or connect-refused/circuit-open-before-send maps to
  `FAILED`; retries-exhausted `502`/`504` and unverified proxy `503`/`429` map to `WAGER_UNKNOWN`
  and reconcile read-only. See §4, §9.1, ADR-SL-06, §14.
- **H2 residual — sticky `possiblyCommitted` across the `wallet-wager` retry chain:** any attempt
  whose outcome is ambiguous (timeout, reset, `502`/`504`, unverified `503`/`429`/body, sent
  attempt without recognized pre-commit `errorCode`) sets a sticky flag never cleared by later
  attempts; at exhaustion a set flag forces `WAGER_UNKNOWN` even if the final attempt was verified
  `429`/`503` or connect-refused, and `FAILED` is allowed only when every attempt was verified
  pre-commit or provably never sent. Deterministic test: attempt 1 timeout after commit, attempt 2
  verified `429`/`503`/connect-refused → `WAGER_UNKNOWN`, reconciled via lookup, never `FAILED`.
  See §4, §9.1, ADR-SL-06, ADR-SL-07, §14.
- **Reconciliation-derived `FAILED` replay payload:** lookup `404` (including confirmation path)
  now stores synthetic `failure_code='WAGER_NOT_COMMITTED'`, `failure_http_status=503` in the
  guarded SQL update; §8.2 case 4 defines same-key replay (and every other persisted `FAILED`
  round) as `403 SELF_EXCLUDED`, `422 INSUFFICIENT_FUNDS`, or the fixed terminal non-leaking RFC
  7807 `503 WAGER_NOT_COMMITTED` outcome with zero re-execution/debit, and a replay test is
  required. `503 SERVICE_UNAVAILABLE` remains transient/fail-closed unavailability with no
  terminal round outcome. See §5, §8.2, §9.1, §10, §16.
- **L4 `INITIATED` in-flight marker DB backstop & NULL-safe Arm-2 claim:** §5 DDL adds
  `CHECK (status <> 'INITIATED' OR (locked_until IS NOT NULL AND lease_owner IS NOT NULL AND
  lease_token IS NOT NULL))`; §10 Arm-2 claim uses `(locked_until IS NULL OR locked_until <= :now)`
  as defense-in-depth. See §5, §10.
- **H3 `next_retry_at` initialization:** atomically set on every entry into
  `WAGER_UNKNOWN`/`PAYOUT_PENDING`, included in the single-commit update and WAGER_UNKNOWN
  transitions, and status-checked `NOT NULL`/`NULL` (claim predicate also tolerates `NULL` for
  defense-in-depth). See §5, ADR-SL-05, §10.
- **M1 Guarded `PAYOUT_PENDING` transitions & sync/sweeper race:** single-commit sets a creator
  lease + due time; every settle/backoff/failure/halt write predicates `status` and
  `lease_token` fencing (CR-2) and writes `balance_after_payout_minor`/`settled_at`/`next_retry_at`
  explicitly; 0 rows ⇒ re-read; deterministic sync-vs-sweeper race test required. See §10, §9.1,
  §8.3, §16.
- **M2 Worst-case arithmetic overflow validation:** new §11.5 gate 6 checks with max allowed coin
  that `maxCoin×costInCredits`, `payInCredits×maxCoin`, total max line wins (+ scatter), and
  `maxWinCapInCredits×maxCoin` fit `long`, with file+field errors and negative fixtures. See §11.3, §11.5.
- **M3 `WILD`/`SCATTER` semantics:** paytable `scope`, WILD substitution/tie-break, SCATTER
  board-count payout, and `SCATTER_WIN` step are specified in §11.2–§11.4 and required to be
  covered by golden/fixture tests so the Slice 1b zero-evaluator-change claim is supported. See
  ADR-SL-12, §11.5, §16.
- **L1 Escalation clock origin:** 1h/20h thresholds are computed from immutable `created_at` (not
  `updated_at`) via injected `Clock`, tested under CONC-RND-8. See §5, §10.
- **L2 Outbound Service JWT contract:** `alg=RS256`, `typ="service+jwt"` (accepted set
  `{"JWT","service+jwt"}`), non-blank `kid`, and fail-fast startup validation of RSA key/issuer/
  audience/TTL config. See §7.
- **L3 `POST /rounds` unknown/inactive game:** explicit catalog check before TX1/wallet returns
  `404 GAME_NOT_FOUND` (AC-RND-3). See §6.
- **CR-1 Sweeper due-scan arms every unresolved row:** every entry into
  `WAGER_UNKNOWN`/`PAYOUT_PENDING` (sync or sweeper, including the single-commit `PAYOUT_PENDING`
  write) sets a non-null `next_retry_at` (`:now + 30s` / `:now + :leaseGrace`), DB `CHECK`s enforce
  status ⇔ non-null, and the claim predicate keeps `(next_retry_at IS NULL OR next_retry_at <= :now)`
  as defense-in-depth. Both claim arms order deterministically by due time then `id`, backed by
  matching partial indexes; failed sweeps reschedule `:now + backoff(attempt_count)` (starting
  `30s`) and terminal writes clear it to `NULL`. See §5, ADR-SL-05/06, §9.1, §10, §14.
- **CR-2 Per-claim fencing token:** new `lease_token UUID` is minted fresh on every lease
  acquisition (TX1 in-flight marker, single-commit creator lease, sweeper claim via
  `gen_random_uuid()` + `RETURNING`) and is the sole fencing predicate — together with expected
  `status` — on every guarded single-commit/finish write; `lease_owner` is diagnostics only. A
  same-replica re-claim after lease expiry receives a new token, so the stale in-flight worker's
  write affects 0 rows and it re-reads; deterministic test (e) covers this. See §5, ADR-SL-02/05,
  §8.3, §9.1, §10, §14.

**Remaining unresolved tensions — for Security Reviewer / Principal Developer / WI-SE-003 (all
non-critical/non-high). None is silently resolved above; each interim posture is the fail-safe
choice (no spin, no RNG, no debit/credit, no fabricated balance) pending an owner decision.**

- **T-1 In-flight/unresolved synchronous HTTP status (API contract).** Lifecycle §4.1 case 3 allows
  `202 Accepted` **or** `409 ROUND_IN_PROGRESS` (with `roundId`+`Retry-After`); §5.2.2 allows
  `202` **or** `503` for a synchronous `WAGER_UNKNOWN`; §9.1's non-retryable-`PAYOUT` row needs a
  sync response shape (§9 note). *Interim:* contract must carry `roundId`+`Retry-After` and the
  persisted `status` either way; *owner:* WI-SE-003 `openapi.yaml`.
- **T-2 Player-JWT issuer pin & leeway.** REQ-SL-002 requires "valid `iss`" but neither source names
  the literal issuer string, and no clock-skew leeway for player tokens is specified (ADR-006's 30s
  skew is for *service* JWTs at casino). *Interim:* issuer = deployment-pinned config compared
  exactly; `exp/nbf` vs injected `Clock` with zero leeway. *Owner:* WI-SE-003/008 to pin against
  casino `JwtProperties`.
- **T-3 Public rate-limit numeric default.** Lifecycle §8 floats `120 req/min`/player as an example
  and defers the exact default to architecture/API design. *Interim:* mechanism fixed (§7),
  pre-persistence, post-auth; value **undecided**. *Owner:* WI-SE-003.
- **T-4 Lookup outcomes `PLAYER_NOT_FOUND` / `401` / `403 GAME_ACCESS_DENIED`.** ADR-006 defines
  these codes; REQ-SL-004/005 map only `200`/`404 LEDGER_ENTRY_NOT_FOUND`/transient for the
  sweeper lookup. *Interim posture (§9.1):* stay `WAGER_UNKNOWN` + ERROR alert (never RNG, never
  re-POST, never `FAILED` on an unproven debit), resolving at the 20h halt. *Owner:* Security +
  Principal review — a permanently missing player may deserve an earlier terminal transition, but
  that is a semantics decision, not an implementation detail.
- **T-5 JWKS staleness window.** ADR-006 serves `max-age=300, stale-while-revalidate=60`; REQ-SL-002
  specifies honoring `max-age=300` and failing closed with no cached key, but does not state whether
  slot-engine may verify with a key up to 60s past `max-age` during a JWKS outage (key-rotation
  safety argues yes-within-SWR, strictness argues no). *Interim:* treat cached keys as valid until
  `max-age` expiry only. *Owner:* Security review (T-5 interacts with T-2 key rotation timing).
- **T-6 Effective wallet ceilings are configuration, not discovery.** §11.5 gate 5 needs casino's
  effective per-service caps; no endpoint exposes them, so slot-engine config must mirror ADR-006
  globals (10,000.00 / 1,000,000.00) and any tighter per-service values by deployment contract.
  *Risk:* drift surfaces only as casino `400`s at wager time (§9.1 handles as `FAILED` + terminal
  `503 WAGER_NOT_COMMITTED` + alert).
  *Owner:* deployment checklist in WI-SE-006/009; consider failing startup when mirrors absent.
- **T-7 Status-blind reads for `SELF_EXCLUDED` players.** Stateless verification (§2 boundary 4)
  means a self-excluded player's unexpired JWT still authorizes `/config` and round reads until
  expiry; only new wagers are blocked (at casino). Consistent with REQ-SL-002 as written, flagged
  because reviewers may require a casino status check on reads. *Owner:* Security gate.
- **T-8 Unresolved-round response payload.** Which fields (`steps[]`, `totalWin`) appear on
  `INITIATED`/`WAGER_UNKNOWN` responses, and the persisted internal step form (minor units) vs
  wire form, are WI-SE-003 decisions (§6.1, §11.4). *Interim constraint:* `balanceAfterPayout`
  is `null` in all of them — non-negotiable.
- **T-9 Retention of `game_rounds`.** No source specifies retention/purge; §5 assumes retain-all in
  Slice 1 (audit + replay safety). Volume/privacy review needed before any purge design.
- **T-10 `wallet-lookup` client visibility.** ADR-006 §5/D6 mandates a third `wallet-lookup`
  Resilience4j instance (6s); lifecycle §5 names only `wallet-wager`/`wallet-payout` policies and
  gives no lookup timeout. This design follows ADR-006 (the contract owner) — flagged here because
  the brief's acceptance text names only the two write clients; reviewers should confirm the third
  instance is the intended reading.

**Assumptions (stated, sourced):** casino↔slot-engine clocks within 30s UTC (ADR-006 §7);
`classic-3reel` numbers (3×3, 5 lines, `costInCredits=5`) come from the math sources and are
pack data, not architecture constants; ingress blocks `/v1/internal/**` publicly (ADR-006 TM-M1) —
slot-engine relies on it and adds no compensating control.

**Review gates:** Security Reviewer + Principal Developer zero-Critical/High review of this
document (brief for #107) → WI-SE-003 locks T-1/T-3/T-8 in `openapi.yaml` → build slices (§16)
remain gated on #103. Known self-check result: every REQ-SL-001…005 and REQ-MT-001…003 invariant
in §2.1 is addressed; the 2026-12-17 review findings and iteration-2 follow-ups (H1–H3, H1/H2
residuals, M1–M3, L1–L3, CR-1/CR-2, reconciliation `FAILED` replay payload, `INITIATED` marker DB
backstop) are resolved above, and the remaining T-1…T-10 tensions are the author's currently open
(non-critical/non-high) items between ADR-006 + REQ-SL-002 + lifecycle/math specs and this design
— this list is not claimed to be exhaustive beyond what has been reviewed.
