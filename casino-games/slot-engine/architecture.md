# Slice 1 Architecture — `online-casino / casino-games/slot-engine`

**Role:** Software Architect (`agents/02-design/architect.md`)
**Work item:** `ai-task-board#107` (`WI-SE-002`, Todo/P0/architect), parent `ai-task-board#104`
**Status:** Ready for Security Reviewer + Principal Developer gate. Per the brief for #107, the
Security/Principal zero-Critical/High gate is applied **later by reviewers**; this document does
not claim that gate has passed. §17 lists every unresolved tension found while self-checking this
design against ADR-006 and REQ-SL-002 — nothing there is silently resolved by invented semantics.
**Scope:** Slice 1 backend architecture for `REQ-SL-001`–`REQ-SL-005` and `REQ-MT-001`–`REQ-MT-003`
only. `REQ-MT-004` (Math Discovery ceremony process, WI-SE-005) and `REQ-UI-001`–`REQ-UI-005`
(frontend, WI-SE-004/011/012) are out of scope for this document; §11.6 names the exact hooks they consume.
**Date:** 2026-12-16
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
credited if it wins, and recoverable after crashes/timeouts/multi-replica contention — with zero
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
| `walletclient` | `WalletPort` (`wager`, `payout`, `lookupWager`) returning typed outcomes | `walletclient.http` (RestClient + Service-JWT minter), resilience config | None | Direct synchronous REST to `casino` per ADR-006; `game_rounds` status is the durable intent log (no outbox in Slice 1 — see ADR-SL-02 note). |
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
| `casino` `POST .../wagers` (`wallet-wager`) | Bounded retries (3s read); ambiguous timeout → `WAGER_UNKNOWN`, never blind `FAILED` | Explicit reject/connect-refused/circuit-open → `FAILED` + `503` (never spin) | `429` → honor `Retry-After`; `4xx` business → no breaker trip (§9) |
| `casino` `POST .../payouts` (`wallet-payout`) | Keep `PAYOUT_PENDING`, return committed outcome `200`, sweeper settles async | Same degraded-async path; 1h WARN, 20h halt → `RECONCILIATION_REQUIRED` | Non-retryable `422`/`409` → halt retries → `RECONCILIATION_REQUIRED` + ERROR |
| `casino` `GET .../ledger-entries` (`wallet-lookup`) | Keep `WAGER_UNKNOWN`, backoff-retry | Keep `WAGER_UNKNOWN`, backoff-retry (never re-POST `WAGER`) | `404` → `FAILED`; `200` → resolve/settle (§9) |
| `slot_engine` PostgreSQL | Pool pressure → fail fast `503` (no HTTP started, no round half-committed beyond `INITIATED` if already persisted) | Service unavailable; no wager/payout calls issued without persisted intent | `CHECK`/unique violations are the correctness backstop (§5) |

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
| `status` | `VARCHAR(32)` | no | `CHECK` over exactly the six Slice 1 states (§8.1) |
| `coin_value_minor` | `BIGINT` | no | `> 0`; validated against descriptor allowlist before persistence |
| `total_bet_minor` | `BIGINT` | no | `= coin_value_minor × costInCredits` (exact, from pack) |
| `total_win_minor` | `BIGINT` | yes | `NULL` until the single RNG commit (§8.4); then `>= 0` |
| `math_model_id` / `math_version` / `math_hash` | `VARCHAR(64)` / `VARCHAR(32)` / `CHAR(64)` | yes | Stamped **only** in the single-commit update (the evaluated pack); `NULL` in `INITIATED`/`WAGER_UNKNOWN`-pre-resolution |
| `steps` | `JSONB` | yes | `NULL` until RNG commit; then a JSON array of step objects (§11.4); `CHECK (steps IS NULL OR jsonb_typeof(steps) = 'array')` |
| `balance_after_wager_minor` | `BIGINT` | yes | Casino `balanceAfter` of the confirmed `WAGER`, minor units; `NULL` until wager confirmed |
| `balance_after_payout_minor` | `BIGINT` | yes | Casino `balanceAfter` of `PAYOUT`; zero-win `SETTLED` ⇒ equals `balance_after_wager_minor`; else `NULL` while unsettled — never computed locally |
| `failure_code` / `failure_http_status` | `VARCHAR(64)` / `INTEGER` | yes | Persisted failure replay payload for `FAILED` rounds (§8.2 case 4) |
| `attempt_count` | `INTEGER NOT NULL DEFAULT 0` | no | Sweeper evaluation attempts (observability/backoff input) |
| `next_retry_at` | `TIMESTAMPTZ` | yes | Sweeper due time (injected `Clock`) |
| `locked_until` / `lease_owner` | `TIMESTAMPTZ` / `VARCHAR(128)` | yes | Multi-replica lease (§10); `lease_owner` is a fencing token |
| `created_at` / `updated_at` / `settled_at` | `TIMESTAMPTZ` | last yes→null | `settled_at` set exactly on transition to `SETTLED` |

Indexes/constraints (the concurrency contract, REQ-SL-003):

```sql
-- client idempotency identity (any status, insert-once)
UNIQUE (player_id, game_id, client_idempotency_key)
-- positive-allowlist active-round lock: at most one ACTIVE round per (player, game).
-- SETTLED / FAILED / RECONCILIATION_REQUIRED are deliberately excluded (never brick a player at the 20h halt).
UNIQUE (player_id, game_id) WHERE status IN ('INITIATED','WAGER_UNKNOWN','PAYOUT_PENDING')
-- sweeper due-scan (partial, only unresolved rows)
INDEX (next_retry_at, locked_until) WHERE status IN ('WAGER_UNKNOWN','PAYOUT_PENDING')
-- recovery + ownership reads
INDEX (player_id, game_id, created_at DESC)
CHECK (total_bet_minor > 0 AND coin_value_minor > 0)
CHECK (total_win_minor IS NULL OR total_win_minor >= 0)
CHECK (balance_after_wager_minor IS NULL OR balance_after_wager_minor >= 0)
CHECK (balance_after_payout_minor IS NULL OR balance_after_payout_minor >= 0)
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
| `POST /v1/slots/{gameId}/rounds` | Create/replay a spin | Full saga of §8. `Idempotency-Key` header mandatory (8–128 printable non-whitespace ASCII); bet validation failures (`coinValueMinorUnits` not allowlisted, bounds) → `400 VALIDATION_ERROR` **before persistence**, zero wallet calls (AC-RND-4). |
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
- **Decision (outbound):** Sign our own RS256 Service JWT per wallet HTTP attempt:
  `iss=sub=slot-engine`, `aud=casino-wallet-internal`, active `kid`, fresh UUID `jti` per attempt,
  TTL 60s (`exp−iat=60`, hard cap 300 per ADR-006). Private key from environment/secret only,
  distinct from `casino`'s player key, never logged. Player JWTs are extraction-only at our edge
  (`sub` → `playerId`) and are never forwarded.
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
like validation).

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
INITIATED ──(explicit WAGER reject / connect fail / circuit open)──► FAILED
    ├──(WAGER read timeout / mid-response reset)──────────────────► WAGER_UNKNOWN
    │        lookup FOUND  + RNG totalWin==0 ─────────────────────► SETTLED
    │        lookup FOUND  + RNG totalWin>0 ──────────────────────► PAYOUT_PENDING
    │        lookup NOT_FOUND ────────────────────────────────────► FAILED
    │        unresolved at 20h ───────────────────────────────────► RECONCILIATION_REQUIRED
    ├──(WAGER 200 + single-commit RNG, totalWin==0)───────────────► SETTLED
    └──(WAGER 200 + single-commit RNG, totalWin>0)────────────────► PAYOUT_PENDING ──(PAYOUT 200)──► SETTLED
PAYOUT_PENDING ──(422 PAYOUT_WINDOW_EXPIRED / non-retryable 409·422)──► RECONCILIATION_REQUIRED
```

### ADR-SL-04: Lookup-before-conflict + positive-allowlist active index

- **Decision:** For every `POST .../rounds`, evaluate the **client idempotency lookup before** the
  active-round guard, in this exact order (lifecycle §4.1):

  | # | Condition (key = `(playerId, gameId, clientIdempotencyKey)`) | Outcome |
  | --- | --- | --- |
  | 1 | exists ∧ `request_hash` mismatch | `409 IDEMPOTENCY_KEY_CONFLICT`; no spin/debit/state change |
  | 2 | exists ∧ hash match ∧ `SETTLED`/`PAYOUT_PENDING` | `200` persisted round verbatim (no re-spin, no `WAGER`) |
  | 3 | exists ∧ hash match ∧ `INITIATED`/`WAGER_UNKNOWN` | in-flight same-key replay with `roundId` + `Retry-After`, no second round — HTTP status **open, TENSION T-1** |
  | 4 | exists ∧ hash match ∧ `FAILED` | replay persisted `failure_code`/`failure_http_status`; never re-execute under same key |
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

- **Decision:** Commit the `INITIATED` row **before** any casino HTTP call. No DB transaction or
  connection is ever held across a remote call; each saga step is
  *short-tx read-decide → commit → HTTP outside tx → short-tx guarded write* (§8.3 diagram).
- **Alternatives:** Hold one transaction across `WAGER`+RNG+`PAYOUT` (rejected: pins connections
  across network latency, couples slot-engine tx outcomes to casino availability, and cannot
  represent `WAGER_UNKNOWN`/`PAYOUT_PENDING` at all); in-memory saga state (rejected: lost on
  crash — exactly the ambiguities the sweeper exists to resolve); transactional outbox for wallet
  calls (rejected for Slice 1, §3 — the `game_rounds` status row *is* the durable intent, and
  casino dedups every replay).

### 8.3 Saga execution (request path)

```mermaid
sequenceDiagram
    participant C as Client
    participant A as slot-engine API/saga
    participant DB as slot_engine DB
    participant W as casino wallet (ADR-006)
    C->>A: POST /v1/slots/{gameId}/rounds (Idempotency-Key, coinValueMinorUnits)
    A->>A: authN (JWKS) → validate bet → request_hash
    A->>DB: TX1 lookup-before-conflict (§8.2) → INSERT INITIATED (commit)
    alt replay / conflict outcomes (§8.2 cases 1–6)
        A-->>C: persisted outcome (no HTTP to casino)
    else new round
        A->>W: POST wagers (wallet-wager, Idempotency-Key: wager:{roundId})
        alt explicit reject (403 SELF_EXCLUDED / 422 INSUFFICIENT_FUNDS / …)
            A->>DB: guarded INITIATED→FAILED + failure_code (commit)
            A-->>C: mapped error (§9 table)
        else ambiguous (read timeout / reset after retries)
            A->>DB: guarded INITIATED→WAGER_UNKNOWN (commit)
            A-->>C: unresolved response (TENSION T-1)
        else 200 + balanceAfter
            A->>A: evaluate math kernel (RngPort) in memory
            A->>DB: TX2 single-commit RNG (§8.4) → SETTLED (win=0) or PAYOUT_PENDING
            alt totalWin > 0
                A->>W: POST payouts (wallet-payout, Idempotency-Key: payout:{roundId})
                alt 200 / transient failure
                    A->>DB: SETTLED+balance_after_payout / stay PAYOUT_PENDING (balanceAfterPayout=null)
                    A-->>C: 200 SETTLED or 200 PAYOUT_PENDING with steps[]
                else non-retryable (422 window / 409 mismatch / 422 no-wager)
                    A->>DB: → RECONCILIATION_REQUIRED + ERROR alert (commit)
                    A-->>C: 200 PAYOUT_PENDING-shaped committed outcome (see §9 note)
                end
            else totalWin == 0
                A-->>C: 200 SETTLED (zero payout calls)
            end
        end
    end
```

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
      settled_at = :settledAtIfZeroWin, updated_at = :now
  WHERE id = :roundId AND status IN ('INITIATED','WAGER_UNKNOWN');
  ```

  The kernel runs purely in memory beforehand (fresh `RngPort` draws); the update itself is the
  commit point. If it affects 0 rows, a concurrent worker already resolved the round — discard the
  unpersisted evaluation, re-read and return the persisted outcome. **Invariant:** after leaving
  `INITIATED`/`WAGER_UNKNOWN`, no path (retry, sweep, replay) ever re-invokes `RngPort` or mutates
  `steps`/`total_win_minor`/math stamp (AC-RND-14, CONC-RND-6).
- **Alternatives:** Commit RNG outcome and `WAGER` confirmation in two updates (rejected: a crash
  between them strands a paid-for round with confirmed debit but no outcome, or an outcome with no
  debit record); persist RNG draws incrementally per reel (rejected: partial outcomes are
  meaningless and multiply guarded writes); `SELECT ... FOR UPDATE` row lock held across kernel
  evaluation (rejected: the kernel is <5ms in-memory, but the guarded-update pattern is simpler,
  lock-free for readers, and identical in effect — the status predicate *is* the lock).

### ADR-SL-06: `WAGER_UNKNOWN` reconciles read-only — never blind re-POST of `WAGER`

- **Decision:** An ambiguous wager outcome (read timeout / mid-response reset after synchronous
  retries) transitions to `WAGER_UNKNOWN` with the active guard held and `RngPort` **not** yet
  invoked. Resolution is only via ADR-006's read-only lookup
  `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER&gameId={gameId}`:
  `200` → single-commit RNG with the entry's `balanceAfter` (amount cross-checked against
  `total_bet_minor`; mismatch → `RECONCILIATION_REQUIRED` + ERROR, never RNG — §9);
  `404 LEDGER_ENTRY_NOT_FOUND` → `FAILED` (zero debit ever happened, lock released);
  transient failure → stay `WAGER_UNKNOWN`, backoff. The sweeper **never** re-POSTs `wagers` for a
  `WAGER_UNKNOWN` round (lifecycle §5.2.3; ADR-006 D3 rationale 4: a blind re-POST can debit a
  player minutes after a spin they believed failed).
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
- **Alternatives:** One shared wallet client (rejected: wager storms trip the breaker that
  settlement depends on — AC-RND-18); HTTP calls without timeouts/retries hand-rolled per call
  site (rejected: three call sites (sync wager, sync payout, sweeper) must share one policy);
  `wallet-payout` read timeout ≤ `lock_timeout` (rejected: client gives up while casino still
  holds locks → ambiguous payouts that ADR-006's 6s rule exists to prevent).

### 9.1 Casino → round-state error mapping (normative for WI-SE-009)

`WAGER` (`wallet-wager`):

| Casino result | Round transition | Client response |
| --- | --- | --- |
| `200` | proceed to single-commit RNG | per §8.3 |
| `403 SELF_EXCLUDED` | `FAILED` (store failure) | propagate `403 SELF_EXCLUDED` (SPA session teardown) |
| `422 INSUFFICIENT_FUNDS` | `FAILED` | propagate `422 INSUFFICIENT_FUNDS` |
| `400 VALIDATION_ERROR`, `409 IDEMPOTENCY_KEY_CONFLICT`/`EXTERNAL_REFERENCE_CONFLICT`, `413` | `FAILED` + ERROR alert (contract/config fault — deterministic keys make this unreachable unless a bug) | `503 SERVICE_UNAVAILABLE` (non-leaking) |
| `401 UNAUTHORIZED`, `403 GAME_ACCESS_DENIED`, `404 PLAYER_NOT_FOUND` | `FAILED` + ERROR alert (our Service-JWT/`allowedGameIds` config fault) | `503 SERVICE_UNAVAILABLE` (non-leaking) |
| `429` exhausted after honoring `Retry-After` | `FAILED` (rate-limit rejection is pre-DB in casino processing order — provably not debited) | `503` + `Retry-After` |
| explicit `503`, connect error, circuit-open, retries exhausted on `502/503/504` | `FAILED` (explicit response or never-sent ⇒ not debited) | `503 SERVICE_UNAVAILABLE` |
| read timeout / mid-response reset after retries | `WAGER_UNKNOWN` (§ADR-SL-06) | unresolved response incl. `roundId` (status open — TENSION T-1) |

`PAYOUT` (`wallet-payout`):

| Casino result | Round transition | Client/sweeper behavior |
| --- | --- | --- |
| `200` | `SETTLED`, store `balanceAfterPayout`, `settled_at` | sync: `200 SETTLED`; sweeper replay `200` (Tier 1/2) is success, not error |
| transient `502/503/504/429`/timeout/reset/circuit-open | stays `PAYOUT_PENDING`, `balanceAfterPayout=NULL` | sync: `200` committed outcome with `PAYOUT_PENDING` + `steps[]` (UI polls); sweeper backs off (§10) |
| `422 PAYOUT_WINDOW_EXPIRED`, `422 WAGER_NOT_FOUND`, `409 GAME_MISMATCH`, `409 EXTERNAL_REFERENCE_CONFLICT` | `RECONCILIATION_REQUIRED` + ERROR alert, retries halted | player unblocked (positive-allowlist excludes this state) |
| other non-retryable `400/401/403/404/413` | `RECONCILIATION_REQUIRED` + ERROR alert (config fault; retrying cannot fix it) | as above |

Note on the sync `PAYOUT`-failure response shape: lifecycle §5.2.5 fixes `200 OK` with the
committed `PAYOUT_PENDING` outcome for *transient* failures. For the `RECONCILIATION_REQUIRED`
row above, the source specs define the persisted state and alert but not the synchronous HTTP
response that already-committed `steps[]` should ride on — grouped under TENSION T-1/T-8 for
WI-SE-003 to lock (this design's constraint: never return an error body that hides a committed
win outcome).

`LOOKUP` (`wallet-lookup`, sweeper only):

| Casino result | Round transition |
| --- | --- |
| `200` ∧ amount = `total_bet_minor`/100 ∧ gameId matches | single-commit RNG (§ADR-SL-05) → `SETTLED`/`PAYOUT_PENDING` |
| `200` amount/game mismatch | `RECONCILIATION_REQUIRED` + ERROR (never RNG on mismatched money) |
| `404 LEDGER_ENTRY_NOT_FOUND` | `FAILED` (wager provably never committed; zero late debit) |
| `404 PLAYER_NOT_FOUND`, `401`, `403 GAME_ACCESS_DENIED` | **open mapping — TENSION T-4** (interim safe posture: stay `WAGER_UNKNOWN`, ERROR alert, no RNG, no re-POST; resolves at 20h halt) |
| transient `5xx`/`429`/timeout | stay `WAGER_UNKNOWN`, exponential backoff (§10) |

Mid-round self-exclusion needs no slot-engine logic beyond the above: casino `PAYOUT` succeeds
within 48h of `wager.createdAt` under our Service JWT (player JWT absent — by design), and
`422 PAYOUT_WINDOW_EXPIRED` lands in the halt row (AC-RND-16). slot-engine's 20h halt (§10)
always fires before casino's 48h window and the 24h idempotency purge; permanent Tier-2 dedup
(ADR-006 D4) keeps even manual replays after 20h safe.

## 10. Multi-Replica Leased Sweeper (REQ-SL-005)

### ADR-SL-08: Lease-claim with `FOR UPDATE SKIP LOCKED`; lease committed before HTTP

- **Decision:** A `@Scheduled` sweeper (poll 30s) per replica claims due rows
  (`status IN (WAGER_UNKNOWN, PAYOUT_PENDING)`, `next_retry_at ≤ Clock.now()`) with bounded batch
  and bounded-concurrency bulkhead so catch-up bursts cannot saturate our DB pool or casino rate
  budgets (600 req/min per operation per ADR-006). Claim is two short transactions:

  ```sql
  -- TX-A claim (rows locked only inside this tx; SKIP LOCKED = other replicas skip, never block)
  SELECT id FROM game_rounds
  WHERE status IN ('WAGER_UNKNOWN','PAYOUT_PENDING')
    AND next_retry_at <= :now AND (locked_until IS NULL OR locked_until <= :now)
  ORDER BY next_retry_at LIMIT :batch
  FOR UPDATE SKIP LOCKED;
  UPDATE game_rounds SET locked_until = :now + :lease, lease_owner = :replicaId, updated_at = :now
  WHERE id IN (:claimed);   -- COMMIT before any HTTP
  -- HTTP phase (no tx open): lookup / payout per §9, kernel only via §ADR-SL-05 guarded update
  -- TX-B finish ONLY IF lease_owner still = :replicaId (fencing):
  UPDATE game_rounds SET status = :next, next_retry_at = :nextRetry,
         locked_until = NULL, lease_owner = NULL, attempt_count = attempt_count + 1
  WHERE id = :id AND lease_owner = :replicaId;
  ```

  `lease` default 5m: it must exceed the bounded worst-case per-round processing (all HTTP attempts
  are timeout/retry-bounded by §9 — lookup ≤ ~4×(6s+backoff), payout likewise) with margin, while a
  crashed replica's rows become claimable again within minutes, well inside the backoff schedule.
  The lease duration/bulkhead sizes are tunable configuration, not contract.
- **Lease-expiry safety:** if a lease expires mid-processing, another replica may re-claim;
  correctness does not depend on lease exclusivity at HTTP time — casino deterministic keys +
  permanent dedup make duplicate `PAYOUT` attempts idempotent, the guard predicate in
  ADR-SL-05 makes duplicate RNG commits no-ops, and the fencing `lease_owner` predicate stops a
  stale finisher overwriting newer state. The lease is a work-distribution + rate-limiting
  mechanism, not the correctness mechanism (that layering is deliberate).
- **Backoff/escalation (injected `Clock`):** per-round exponential backoff
  `30s → 1m → 2m → 5m → 15m` cap stored in `next_retry_at`; `>1h` unresolved →
  structured `WARN` + stuck-round metric (retries continue); `≥20h` unresolved → halt retries,
  guarded transition to `RECONCILIATION_REQUIRED` + `ERROR` alert. Because the active index is a
  positive allowlist (§5), the halted player can immediately spin again under a new key
  (AC-RND-17/CONC-RND-8) — the 20h state is an ops queue entry, not a player lockout.
- **Alternatives:** Leader-only scheduling (rejected: needs election infra; a partitioned leader
  silently stalls reconciliation); `FOR UPDATE` blocking claim (rejected: replicas queue behind
  each other's claims and duplicate work after timeouts); per-replica in-memory queues (rejected:
  lost on crash, invisible across replicas); immediate claim-by-update without row locks
  (rejected: two replicas can both pass the `UPDATE` ... actually only with a fencing predicate —
  `SKIP LOCKED` claim is the standard PostgreSQL idiom and gives deterministic single-claimant
  discovery in one round-trip).
- **Consequences:** Sweeper correctness under CONC-RND-4 is testable with two claimants on one DB
  (Testcontainers + `Clock` manipulation); ops burden is two alerts (WARN/hour-stuck, ERROR/20h-halt).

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
`paytable[]` (`(symbolId, matchCount) → payInCredits` strictly positive `long`,
`matchCount ∈ [1, reelCount]`), mode-scoped `reelSets[]` (≥1 `BASE`, exactly `reelCount` strips,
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
The loaded `mathHash` must equal the committed verification report's (§11.5 gate 7).

### 11.3 Pure Java kernel & `RngPort` (REQ-MT-002)

```text
SlotEvaluator.evaluate(pack: MathPack, bet: BetContext, rng: RngPort): Evaluation
  BetContext = (coinValueMinorUnits)          // costInCredits read from pack
  Evaluation = (totalWinMinorUnits, steps: List<StepEvent>, winningPaylines)
  totalBetMinorUnits  = Math.multiplyExact(coinValueMinorUnits, pack.costInCredits)
  lineWinMinorUnits   = Math.multiplyExact(payInCredits, coinValueMinorUnits)
  totalWinMinorUnits  = min(Σ line wins (addExact), multiplyExact(maxWinCapInCredits, coinValueMinorUnits))
```

- Exact overflow-checked `long` arithmetic throughout; a config that *could* overflow is rejected
  at validation time (§11.5), and `*Exact` failures at runtime are bugs (fail the round's
  evaluation; round stays unresolved for sweeper/ops — never clamp silently).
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
2. `PAYLINE_WIN` ×N — one per winning payline: payline id, winning symbol, match count,
   line win (minor units in the persisted internal form; wire conversion is API-designer's).
3. `ROUND_COMPLETE` — terminal step carrying `totalWinMinorUnits`.

`maxStepsPerRound` bounds the list (validator + kernel assertion). Step emission is part of the
certified evaluation: golden-spin tests compare full step lists, not just totals.

### 11.5 Fail-fast validation — same suite in `./gradlew check` AND at startup (REQ-MT-002)

One validator implementation, invoked in both places; any violation blocks the build or aborts
startup with a file+field-identifying error (AC-MATH-4…8):

1. **Strict deserialization:** unknown properties rejected (`FAIL_ON_UNKNOWN_PROPERTIES`), duplicate
   keys rejected, implicit coercions rejected (stringified ints, floats/strings in integer fields,
   numeric booleans) — enforced at the Jackson token level, not post-parse casts.
2. **Closed symbol universe:** every `symbols[].id` matches `^[A-Z0-9_]{1,24}$`; every reference in
   `reelSets/paytable/weightedTables/features` resolves to a declared symbol.
3. **Structural integrity:** reel counts match `defaultReelHeights`; strips `length ≥ visibleRows`;
   payline coordinates in bounds, unique ids, no duplicate paths; paytable `matchCount ∈ [1, reelCount]`.
4. **Weights & caps:** `weight > 0`, total weight overflow-checked; all finite caps present/consistent.
5. **Betting & ADR-006 ceilings:** coins strictly ascending positive; default ∈ list; min/max bet and
   `maxBet×maxWinMultiplier` within **effective** ceilings (min of ADR-006 globals
   10,000.00/1,000,000.00 and any tighter configured per-service caps — slot-engine cannot query
   casino for its caps, so effective ceilings are deployment configuration that must be kept in sync;
   TENSION T-6); `maxWinCapInCredits ≤ costInCredits×maxWinMultiplier`.
6. **Provenance/trademark hygiene:** `provenance` fields non-empty; denylisted trademark terms rejected.
7. **`mathHash` parity:** hash of every loaded pack equals its committed verification report; a
   post-certification edit fails build and startup alike.

`./gradlew check` additionally runs golden spins (losing / single-line / multi-line / top-symbol /
win-cap boundary; AC-MATH-10) and a fast seeded smoke simulation (seconds), keeping the full
10M-spin run out of the per-compile path.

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
- **Slice 1b consequence (config-only reuse):** a 5-Reel Multi-Payline game (5×3, 10–20 paylines,
  `WILD`/`SCATTER` roles already in the Slice 1 schema) onboards via new descriptor + new pack +
  PAR/report + new UI skin with **zero evaluator changes** (AC-MATH-11) — this is a test of this
  design's kernel generality, scheduled as WI-SE-015, not a Slice 1 deliverable.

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
CONC-RND-1…8. The three money/lock invariants every failure path must preserve:

1. **No spin without a confirmed wager** (explicit reject ⇒ `FAILED`, RNG never invoked — AC-RND-12).
2. **No outcome change after the single commit** (guarded update; replays read persisted state — AC-RND-14).
3. **No fabricated balance** (`balanceAfterPayout` stays `null` until casino confirms — AC-RND-15).

Plus the availability invariant: a halted round never bricks its player (positive-allowlist, §5).

## 15. ADR Index

| ADR | Decision | § |
| --- | --- | --- |
| ADR-SL-01 | Dedicated `slot_engine` PostgreSQL, least-privilege runtime role, one owned table | §5 |
| ADR-SL-02 | Persist-before-call; zero DB transactions across HTTP; no outbox in Slice 1 | §8.3, §3 |
| ADR-SL-03 | Six-state enum; `AWAITING_ACTION` absent until Slice 6 | §8 |
| ADR-SL-04 | Lookup-before-conflict + `request_hash` + positive-allowlist active index | §8.2, §5 |
| ADR-SL-05 | Single-commit RNG guarded atomic update | §8.4 |
| ADR-SL-06 | `WAGER_UNKNOWN` reconciles read-only; asymmetric `PAYOUT` retry rule | §8 |
| ADR-SL-10* | Stateless JWKS auth inbound; per-service Service JWT outbound; player JWT never forwarded | §7 |
| ADR-SL-07 | Separate `wallet-wager`(3s)/`wallet-payout`(6s)/`wallet-lookup`(6s) Resilience4j clients | §9 |
| ADR-SL-08 | Multi-replica leased sweeper: `FOR UPDATE SKIP LOCKED`, lease-before-HTTP, backoff, 1h/20h | §10 |
| ADR-SL-09 | Two-artifact separation, canonical `mathHash`, pure Java exact-integer kernel, unbiased `RngPort` | §11 |
| ADR-SL-12 | `./gradlew verifySlotMath`: exact combinatorial + deterministic sharded Monte Carlo on production evaluator | §11.5 |
| ADR-SL-11 | Ownership-scoped reads with oracle-free `404` | §6 |

*Numbered to keep the auth decision adjacent to its REQ-SL-002 home; index order is by section.*

## 16. Implementation Handoff (build slices remain gated on #103)

| Slice | Delivers (this design's sections) |
| --- | --- |
| WI-SE-006 scaffold | §3 packages/rules, §5 `slot_engine` DB + Flyway `V1`, runtime role, `Clock` bean, ArchUnit Clock/RngPort/filter rules, quality gates |
| WI-SE-007 math | §11 artifacts, loader/validator (both `check` + startup), kernel, `RngPort`, golden spins, `./gradlew verifySlotMath` |
| WI-SE-008 rounds+auth | §6 routes, §7 JWKS auth, §5 schema indexes, §8.2 decision table + creation race handling |
| WI-SE-009 saga+sweeper | §7 Service-JWT minter, §9 three resilience clients + error mapping, §8.3/8.4 saga, §10 sweeper |

Dependencies not resolved by this document: WI-SE-003 wire contract (see T-1/T-3/T-8),
WI-SE-005 ceremony artifacts (REQ-MT-004), Slice 0 implementation of ADR-006 incl. the read-only
lookup addendum (WI-SE-001) for live integration tests.

## 17. Open Tensions, Assumptions & Review Gates

**Unresolved tensions — for Security Reviewer / Principal Developer / WI-SE-003. None is silently
resolved above; each interim posture is the fail-safe choice (no spin, no RNG, no debit/credit,
no fabricated balance) pending an owner decision.**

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
  *Risk:* drift surfaces only as casino `400`s at wager time (§9.1 handles as `FAILED`+`503`+alert).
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
in §2.1 is addressed; the tensions above are the complete list the author found between
ADR-006 + REQ-SL-002 + lifecycle/math specs and this design.
