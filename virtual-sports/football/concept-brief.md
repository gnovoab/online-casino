# Application Concept Brief — `virtual-sports/football`

**Status:** Validated (Discovery Complete)  
**Author Role:** Idea Validator (`agents/01-discovery/idea-validator.md`)  
**Advisory Panel Consulted:** Architect, Principal Developer, Enterprise Reviewer  
**Date:** 2026-12-16  
**Umbrella Project:** `projects/online-casino/` (see root [`concept-brief.md`](../../concept-brief.md) and [`casino/adr-006-wallet-game-contract.md`](../../casino/adr-006-wallet-game-contract.md))  
**Next Handoff:** Architect (`agents/02-design/architect.md`) for **`ADR-007`** (`casino` Wallet `VOID`/`REFUND` extension) and Virtual Sports Kafka/Service Architecture, followed by Business Analyst (`agents/01-discovery/business-analyst.md`) and API Designer (`agents/02-design/api-designer.md`) for Slice 1 SDD & AsyncAPI/OpenAPI contracts.

---

## 1. Problem & Goal

Build **`virtual-sports/football`**, an automated **virtual soccer simulation engine and live betting feed** that integrates with `online-casino` for **play-money (`PLAY` credits)** betting today, while keeping the feed engine cleanly operator-agnostic so future external B2B integration providers (including real-money operators under separate governance) can integrate later via an edge gateway without coupling to `online-casino` internals.

- **Engine goal (Operator-Agnostic Feed Producer):** Simulate real-time 90-minute virtual soccer seasons, rounds, squads, and minute-by-minute match events (goals, corners, goalscorers), calculate pre-match and live in-play odds with configurable margins, determine selection settlements, and publish standardized, strictly ordered events onto **Kafka** (~67 concurrent matches across 7 leagues, ~150 messages/min at full scale).
- **Operator goal (`online-casino` Sportsbook Consumer):** Consume the Kafka feed inside `online-casino` to let logged-in players browse virtual soccer fixtures and live odds, place play-money single bets backed by `casino`'s shared Wallet (`ADR-006` + `ADR-007`), enforce strict fail-closed odds freshness (60s TTL), and receive reliable, idempotent automated settlement (Won, Lost, Void, and later Early Payout, Golden Goal, and Full Live Cashout).
- **Learning & engineering goal:** Practice enterprise event-driven architecture (Transactional Outbox, per-match monotonic sequencing, per-match quarantine/DLQ without head-of-line blocking, rate-paced async wallet settlement, and fail-closed live trading safety).

**Definition of Success:**
- **Prerequisite (`ADR-007`):** `casino`'s internal Wallet contract supports an explicit `VOID`/`REFUND` ledger type + `/refunds` endpoint so voided selections and TOCTOU rejected-wager refunds never masquerade as winning `PAYOUT`s.
- **Slice 1:** A single simulated league publishes pre-match `FIXTURE`, `ODDS`, and `RESULT` (`WON`/`LOST`/`VOID`) via Transactional Outbox to Kafka; the `online-casino` Sportsbook consumes them, accepts play-money single bets via `ADR-006`, and settles them asynchronously via a rate-paced settlement dispatcher.
- **Slice 2:** Live 90-minute in-play `ODDS` (with skew-bounded `validUntil` TTL and immediate event-driven suspensions on goals/red cards), `MATCH_STATUS`, `MATCH_NOTIFICATIONS`, and backoffice kill switches + delivery-delay auto-disable hysteresis are live and verified under failure/lag tests.
- **Slice 3:** Special mechanics—Early Payout, Golden Goal, and Full Live Cashout—run safely with serialized bet-state locking against concurrent `RESULT` arrival.

---

## 2. Target User & Context

- **Players (`online-casino`):** Web browser users betting strictly with **play-money (`PLAY` credits)** launched from the `casino` Lobby.
- **Backoffice Operators (Internal):** Authorized operator/admin roles (strictly distinct from `ROLE_PLAYER`) who monitor feed health, manage competition circuit breakers (`Active`, `Odds disable`, `All disable`, force odds to `0`), and replay quarantined/DLQ'd match events within the `< 20h` ops SLA.
- **Future External B2B Integrators (Out of Scope for v1):** Third-party betting operators (play-money or real-money under separate regulatory/commercial governance) who will connect only through a future **Partner Feed Gateway** (signed HTTP webhooks / gRPC / SSE or isolated edge Kafka mirror), never directly to internal Kafka.
- **Environment & Scale:** Local Docker Compose + PostgreSQL + Kafka + Spring Boot 4.2.0 (`Java 21`, Gradle 9.9.3) + TypeScript/React UI. Reference full scale: ~67 concurrent real-time 90-minute matches across 7 leagues (~150 messages/minute, ~2.5 messages/sec). *(Note: Legacy PHP Laravel/Lumen + AMQP + HTTP webhook description is domain reference only; all implementation uses the workspace Java 21 / Spring Boot stack.)*

---

## 3. Bounded Contexts & End-to-End Journeys

### 3A. Service Boundary Topology (Confirmed by Panel)

1. **Virtual Sports Feed Engine (`virtual-sports/football/engine/` or shared `virtual-sports/engine/`):**
   - **Operator- and currency-agnostic.** Knows nothing about players, bets, wallets, self-exclusion, or `casino` JWTs.
   - Owns leagues, seasons, fixtures, squads, single-writer match RNG simulation, pre-match & live odds pricing, selection results, competition control states, PostgreSQL + **Transactional Outbox**, Kafka publishing, and a **read-only Snapshot REST API** (`GET /v1/matches/active`, `GET /v1/matches/{seriesId}/snapshot`) for bootstrap and gap recovery.
2. **Virtual Football Sportsbook (`virtual-sports/football/sportsbook/`):**
   - The `online-casino`-specific operator consumer.
   - Owns the local match/odds read model + TTL state, betslip validation, singles bet placement, Full Live Cashout (Slice 3), per-match quarantine buffer, `bets`, `selection_results`, and `settlement_outbox` + rate-paced settlement dispatcher.
   - Integrates with `casino` **exclusively via `ADR-006` / `ADR-007` REST** (verifying player RS256 JWTs locally via `GET /.well-known/jwks.json`, authenticating to `/v1/internal/wallets/**` with its own per-service RS256 service JWT and static `allowedGameIds: ["virtual-football"]`).
3. **`casino` Core Platform (`casino/`):**
   - **Zero Kafka dependency.** Remains the authoritative ledger, player identity, and compliance boundary behind `/v1/internal/wallets/**` (`ADR-002`, `ADR-006`, `ADR-007`).

### 3B. End-to-End Feed & Betting Journeys

#### 1. Simulation & Feed Publication (Engine → Kafka)
1. **Fixture (~90m pre-kickoff):** Single-writer match scheduler creates a match (`seriesId`), persists state + `outbox_events` row (`matchSeq = 1`, type `FIXTURE`) in one PostgreSQL transaction; ordered outbox relay publishes to `vs.soccer.match-events.v1` keyed by `seriesId`.
2. **Pre-Match & Live `ODDS` (Slice 1 pre-match; Slice 2 live):** Engine computes full active market odds snapshots with explicit `validUntil`, `oddsVersion`, `sequenceNumber`, and contextual `info` (`sc`, `co`, `pl`, `plsc`). In-play snapshots publish faster than hard TTL (or with explicit `validUntil = occurredAt + cadence + grace`), **plus immediate event-driven `ODDS` suspension/reprice messages** on goals, red cards, or backoffice overrides (serialized through the per-match writer so an in-flight tick can never overwrite an operator kill-switch).
3. **`MATCH_STATUS` & `MATCH_NOTIFICATIONS` (Slice 2):** Minute-by-minute score/clock/state (`PLAY`, `HT`, `FT`) and `HT`/`FT` milestone notifications published on the same `seriesId`-keyed topic.
4. **`RESULT` (Real-time as selections close):** Engine settles selections as `WON`, `LOST`, or `VOID` (with `partial` flag where applicable) atomically in PostgreSQL + `outbox_events`. Closed selections are strictly irreversible and never reopen.
5. **Backoffice Circuit Breakers (Slice 2):** Competition control changes (`Active`, `Odds disable`, `All disable`, force odds `0`) publish immediately to compacted `vs.soccer.control.v1` (keyed by `competitionId`) so kill switches never queue behind match-event lag.

#### 2. Player Single-Bet Placement (UI → Sportsbook → `casino`)
1. Logged-in `ACTIVE` player browses active virtual football matches/odds in the UI and submits a **single bet** carrying `(seriesId, marketId, selectionCode, stake, expectedOdds, oddsVersion)` and a client `Idempotency-Key`.
2. **Pre-HTTP Check & Local Persist (Short TX):** Sportsbook verifies competition control is `ACTIVE`, match is not quarantined, selection is `OPEN` (no `selection_results` row), `clock.instant() <= validUntil`, and odds match. Inserts `bets(status = PENDING_WAGER)`.
3. **Wallet Debit (Outside DB TX):** Sportsbook calls `casino` `POST /v1/internal/wallets/{playerId}/wagers` with `externalReferenceId = {betId}`, `Idempotency-Key = wager:{betId}`, `gameId = "virtual-football"`.
   - Explicit `403` (`SELF_EXCLUDED`), `422` (`INSUFFICIENT_FUNDS`), or terminal `503` → mark bet `FAILED`.
   - Ambiguous read timeout → mark bet `WAGER_UNKNOWN` for async sweeper reconciliation (if later confirmed debited after market closure/suspension/TTL expiry, automatically route to `REJECTED_REFUND_PENDING` via `ADR-007` `/refunds`).
4. **Finalize Barrier (Short TX):** Lock `market_selections FOR SHARE` (serializing cleanly against `ODDS` suspension / `RESULT` closure acquiring `FOR UPDATE`), re-verify `OPEN`, `result IS NULL`, and `clock.instant() <= validUntil`.
   - Valid → transition `bet` to `OPEN` and return confirmation to player.
   - Suspended/closed/expired mid-flight (TOCTOU closed) → transition `bet` to `REJECTED_REFUND_PENDING` and insert a durable `settlement_outbox` row for `ADR-007` `POST /v1/internal/wallets/{playerId}/refunds` (`amount = stake`, `Idempotency-Key = refund:{betId}`).

#### 3. Real-Time Settlement & Poison-Message Quarantine (Kafka → Sportsbook → `casino`)
1. **Fast Local Consumer TX (Zero HTTP inside Kafka `poll()`):** On `RESULT`, Sportsbook validates `schemaVersion`, deduplicates `messageId` in `processed_feed_messages`, verifies monotonic `sequenceNumber`, locks `market_selections FOR UPDATE`, records irreversible selection result, transitions matching `OPEN` bets (`ORDER BY id`) to `SETTLED_WIN_PAYOUT_PENDING` / `SETTLED_LOST` / `SETTLED_VOID_REFUND_PENDING`, inserts `settlement_outbox` rows, commits DB, then commits Kafka offset.
2. **Rate-Paced Async Settlement Dispatcher:** Separate worker pool drains `settlement_outbox` (`FOR UPDATE SKIP LOCKED`) at a pace strictly below `casino`'s per-service rate limit (`600 req/min`) and HikariCP bulkhead (`60%`), calling `POST /payouts` (for `WON`) or `POST /refunds` (for `VOID` / rejected-wager refund) and never calling `casino` for `LOST` (`0.00`). Follows `ADR-006`'s `< 20h` sweeper halt + `1h` `WARN` alerting.
3. **Error Handling (Direction A — Revised by Panel):**
   - **Transient infra failures** (PostgreSQL down / `55P03` lock timeout): pause partition + bounded backoff; never skip offsets.
   - **Deterministic poison `RESULT`** (schema/deserialization/unknown-selection error): fail fast → **quarantine only that `seriesId`** (`matches.quarantined = true`, auto-suspend all its markets, block cashout on quarantined markets, buffer subsequent events for that `seriesId` in `(partition, offset)` order), publish an alert copy to consumer-owned `vs.soccer.sportsbook.dlq.v1`, and commit the offset so sibling matches on the partition continue uninterrupted. Ops replay SLA is strictly **`< 20h`** (well inside `ADR-006`'s `48h` `SELF_EXCLUDED` payout window).

#### 4. Live Cashout & Early Payout (Slice 3)
1. Player requests **Full Live Cashout** on an `OPEN` bet (or Engine triggers Early Payout / Golden Goal).
2. Sportsbook acquires `market_selections FOR SHARE` → `bets FOR UPDATE`, re-verifies fresh non-suspended `ODDS` (`clock.instant() <= validUntil`), match not quarantined, and executes a single-winner guarded transition `OPEN → CASHED_OUT_PAYOUT_PENDING` (or `EARLY_PAID_OUT_PAYOUT_PENDING`), inserting **one** `settlement_outbox` row (`payout:{betId}`).
3. Any subsequent `FT` `RESULT` sees a terminal bet state and is a strict no-op, eliminating Cashout-vs-`RESULT` double-payout or split-brain ledger races.

---

## 4. Feasibility, Constraints & Non-Negotiables

- **Strictly Play-Money Inside `online-casino` (`AGENTS.md §1`):** `PLAY` credits only. No real-money rails or licensing inside `online-casino`. Any future real-money external B2B integrator requires a separate Edge Partner Feed Gateway and separate regulatory/compliance governance.
- **Server-Authoritative Outcomes (`AGENTS.md §3`):** All match RNG, odds pricing, and settlements run exclusively on the Java backend with deterministic injected `java.time.Clock` and `RngPort`.
- **Compliance is Fail-Closed (`AGENTS.md §3`, `ADR-006`):** Self-excluded players cannot place new wagers (`403 SELF_EXCLUDED`); feed/odds staleness, clock-skew anomalies, missing snapshots, and quarantine states all fail closed by suspending betting. Never log raw PII, passwords, or JWTs.
- **Market-State Precedence Lattice (Fail-Closed Direction B):** Evaluated synchronously at bet placement and cashout:
  `Backoffice All disable` > `Backoffice Odds disable` > `Match Quarantined` > `RESULT closed (irreversible)` > `MATCH_NOTIFICATIONS (HT/FT)` > `ODDS suspended` > `TTL expired (validUntil)` > `Active OPEN odds`.
- **Transactional Outbox Only (Enforced by ArchUnit):** Engine classes outside `..infrastructure.outbox..` must never import Kafka producer APIs.
- **Deadlock-Free Lock Ordering:**
  - `casino`: `advisory(identity_hash)` → `players (FOR UPDATE)` → `wallets (FOR UPDATE)` → child tables (`ADR-002`, `ADR-006`).
  - `virtual-sports/football`: `matches` → `market_selections` (`FOR SHARE` for bet/cashout; `FOR UPDATE` for `ODDS`/`RESULT`) → `bets (FOR UPDATE ORDER BY id)` → `settlement_outbox`.
  - PostgreSQL `lock_timeout = 5000ms` via HikariCP `connection-init-sql` (`55P03`/`40P01` → `503`).
- **Workspace Tech Stack & Quality Gates (`AGENTS.md`):**
  - Backend: Java 21 (`--release 21`), Spring Boot 4.2.0, Gradle 9.9.3 (`./gradlew`), PostgreSQL + Flyway, Kafka + Testcontainers (PostgreSQL + Kafka), OpenAPI 3.1 + AsyncAPI 3.0 / JSON Schema (`BACKWARD_TRANSITIVE`), W3C Trace Context propagation across Kafka headers & REST.
  - Gates: `./gradlew check` (Spotless, Error Prone, NullAway, ArchUnit, JaCoCo ≥ 85% line / 80% branch) + `./gradlew pitest` (≥ 80% mutation score); Frontend `npm run check`.

---

## 5. Key Decisions & Trade-Offs

| Decision | Choice | Alternatives Rejected | Rationale |
| --- | --- | --- | --- |
| **Wallet Contract for `Void (2)` & TOCTOU Refunds** | **Extend `casino` via `ADR-007`** (add dedicated `VOID`/`REFUND` ledger type + `POST /v1/internal/wallets/{playerId}/refunds`, capped `<= wager.amount`, mutually exclusive with `PAYOUT`) before building `virtual-sports` | Mapping `Void (2)` to `PAYOUT(stake)` under `ADR-006` unchanged (rejected: distorts player transaction history, GGR/RTP reporting, and `payout_anomaly` telemetry) | Clean ledger semantics for stake returns, rejected-wager refunds, and future games (e.g., Blackjack pushes/voids) with strict mutual exclusion against `PAYOUT`. |
| **Kafka Topic Topology** | **Single `seriesId`-partitioned match-events topic** (`vs.soccer.match-events.v1`, `delete` 7d) + **one compacted control topic** (`vs.soccer.control.v1`, keyed by `competitionId`) + consumer-owned DLQ | Splitting `ODDS`, `MATCH_STATUS`, and `RESULT` into separate topics (rejected: loses broker-level causal ordering, allowing stale `ODDS` to race past `RESULT`) | At ~2.5 msg/sec, causal ordering per match and preemptive kill-switches matter far more than per-type throughput isolation. |
| **Poison `RESULT` Handling (Direction A)** | **Per-`seriesId` quarantine + DLQ alert (`< 20h` SLA)** for deterministic poison pills; **pause partition + backoff** for transient DB/infra failures | In-partition blocking retry → DLQ (rejected: stalls sibling matches and trips their 60s `ODDS` TTL); blind offset skip after DLQ (rejected: scrambles per-match order and leaves Cashout open) | Isolates a bad match completely without blacking out healthy matches or corrupting settlement order. |
| **Odds 60s TTL Enforcement (Direction B)** | **Event-time `validUntil` + skew guard + monotonic `sequenceNumber` + immediate event-driven suspensions**, checked synchronously at bet/cashout time via injected `Clock` | Receive-time TTL (rejected: misses Kafka lag); naive `now - timestamp > 60s` on a 60s tick (rejected: guarantees a recurring 60s sawtooth blackout and fails under clock skew) | Eliminates past-posting under consumer lag while preventing false 60s boundary blackouts and future-timestamp bypasses. |
| **Wallet Settlement Execution** | **Async DB-backed `settlement_outbox` + rate-paced dispatcher** completely decoupled from Kafka consumer threads | Calling `casino` `/payouts` inside Kafka `poll()` (rejected: hits `ADR-006`'s `600 req/min` & `60%` HikariCP bulkhead on `FT` fan-out, causing rebalance storms) | Keeps Kafka consumption sub-20ms and prevents `casino` pool/rate-limit saturation. |
| **External Real-Money Integrator Access** | **Future Edge Partner Feed Gateway** (webhooks / gRPC / SSE or isolated edge mirror) consuming internal Kafka | Direct external partner access to internal Kafka via ACLs (rejected: noisy-neighbor storms, credential blast radius, no per-partner margin/entitlement control) | Keeps internal Kafka private and preserves `online-casino`'s play-money boundary. |
| **Event Schema Encoding** | **Typed AsyncAPI 3.0 / JSON Schema enums** (`WON`/`LOST`/`VOID`, `OPEN`/`SUSPENDED`/`CLOSED`) + string-encoded `BigDecimal` odds + explicit `snapshotType` | Legacy PHP numeric sentinels (`1`/`0`/`2`, `val=0`/omission = suspended) | Prevents serializer bugs from silently suspending markets or corrupting decimal odds; keep omission only as a fail-closed defensive guard + anomaly alert. |
| **Match Duration & Bet Types (v1)** | **Real-time 90-minute simulated matches** (`-90m` `FIXTURE` lead time) and **Singles-only bets** in v1 | Accelerated 3–5m matches; multi-match accumulators/combos in v1 | Matches the natural 60s live odds cadence and avoids multi-match AB-BA settlement deadlocks in v1. |
| **Delivery Strategy** | **3-slice ODD roadmap** (+ prerequisite `ADR-007`), deferring External Gateway to Slice 4 | All-at-once build of 67 matches + live trading + all special mechanics | De-risks Outbox, Kafka ordering, TTL safety, and wallet settlement incrementally. |

---

## 6. MVP Scope vs. Later

### Prerequisite — `ADR-007`: `casino` Wallet `VOID`/`REFUND` Extension
- Flyway `V4` migration on `casino` adding `VOID` (or `REFUND`) transaction type to `ledger_entries` with mutual exclusion against `PAYOUT` for the same `(wallet_id, external_reference_id)`.
- `POST /v1/internal/wallets/{playerId}/refunds` (under existing `ADR-006` dual-chain RS256 service auth, `players → wallets` lock order, two-tier dedup, `amount <= priorWager.amount`, permitted for `SELF_EXCLUDED` within the bounded settlement window).

### Slice 1 — Walking Skeleton + Direction A (Pre-Match Feed, Outbox & Settlement)
- **Engine:** Single virtual soccer league, real-time 90m match schedule, deterministic RNG + `Clock`, PostgreSQL + Transactional Outbox (`ArchUnit`-enforced), single-threaded ordered outbox relay, `vs.soccer.match-events.v1` (`FIXTURE`, pre-match `ODDS`, `RESULT` with `WON`/`LOST`/`VOID`, monotonic `sequenceNumber`, `schemaVersion`), and read-only Snapshot REST API.
- **Sportsbook (`online-casino`):** Kafka consumer with `processed_feed_messages` idempotency, per-`seriesId` quarantine + consumer DLQ (`< 20h` SLA), two-phase single-bet placement (`ADR-006` `/wagers` + TOCTOU barrier + `ADR-007` `/refunds`), async `settlement_outbox` + rate-paced settlement dispatcher (`< 600 req/min`), W3C Trace Context propagation, and Lobby-launched UI for browsing fixtures, placing singles, and viewing settled bets.

### Slice 2 — Direction B (Live In-Play Odds, TTL Safety & Operational Controls)
- Live 90-minute match progression (`MATCH_STATUS`, `MATCH_NOTIFICATIONS` for `HT`/`FT`), live `ODDS` snapshots (with `validUntil` grace/cadence headroom + immediate event-driven suspension/reprice on goals & red cards), NTP skew guard + future-timestamp rejection, and full market-state precedence lattice.
- Backoffice control plane (separate operator/admin auth, never `ROLE_PLAYER`) publishing to compacted `vs.soccer.control.v1` (`Active`, `Odds disable`, `All disable`, force odds `0`), automated livescore/betting disable on sustained delivery delay with hysteresis (preventing flapping), and Micrometer SLO metrics (`vs.odds.age_seconds`, `vs.feed.clock_skew_seconds`, `vs.results.dlq.total`).
- Multi-league scale-up (7 leagues, ~67 concurrent matches) verified under load/lag/failover tests.

### Slice 3 — Special Betting Mechanics
- **Early Payout** (e.g., 2-goal lead trigger), **Golden Goal**, **live draw rules**, and **Full Live Cashout** serialized via single-winner `bets FOR UPDATE` transition (`OPEN` → terminal) with concurrency tests (`CountDownLatch`/`CyclicBarrier`) proving zero Cashout-vs-`RESULT` double payouts.

### Explicitly Out of Scope for v1 (Deferred)
- **External real-money B2B Partner Feed Gateway** (Slice 4 under separate governance & security threat model; never direct internal Kafka access).
- **Partial Cashout** and **multi-step progressive payouts** on a single bet (requires multi-leg payout references beyond 1:1 `WAGER`→`PAYOUT`/`REFUND`).
- **Multi-match Accumulators / Combo bets** (v1 is singles-only).
- **Multi-day Outright / Season-Winner markets** spanning `> 48h` (incompatible with `ADR-006`'s `48h` `SELF_EXCLUDED` payout window unless extended per-service).
- **Result corrections / clawbacks** (closed selections are strictly immutable in v1).
- **Additional virtual sports** (`basketball`, `tennis`, `baseball` — will reuse the Engine/Sportsbook blueprint after football proves it).

---

## 7. Risks, Edge Cases & Open Questions

### Known Failure Modes & Mitigations (Validated by Advisory Panel)
1. **Bet-placement TOCTOU (goal/`RESULT` arrives during `/wagers` HTTP call):** Closed via two-phase bet state (`PENDING_WAGER`), `market_selections FOR SHARE` vs. `FOR UPDATE` barrier, and durable compensating `ADR-007` `/refunds`.
2. **`FT` settlement fan-out tripping `casino` `600 req/min` / `60%` bulkhead & causing Kafka rebalances:** Eliminated by zero outbound HTTP inside Kafka consumers + DB-backed rate-paced `settlement_outbox`.
3. **Poison `RESULT` head-of-line blocking or ordering corruption:** Mitigated by per-`seriesId` quarantine + ordered local buffering + DLQ alert (`< 20h` SLA) while sibling matches continue uninterrupted; pause partition on transient DB/infra outages.
4. **60s cadence vs. 60s TTL sawtooth blackout & clock skew:** Mitigated by explicit `validUntil` (> publish cadence) or faster emit interval (e.g., 30s), immediate event-driven suspensions on match events, future-timestamp skew rejection, and monotonic `sequenceNumber` fencing.
5. **Cashout / Early Payout vs. `RESULT` double payout or split-brain:** Closed via single-winner `OPEN` → terminal transition under `market_selections` → `bets FOR UPDATE` and one canonical `Idempotency-Key`.
6. **Engine dual-write loss or non-deterministic RNG replay:** Eliminated by single-writer match lease + atomic PostgreSQL state + `outbox_events` commit + ArchUnit enforcement.
7. **Ambiguous `WAGER_UNKNOWN` timeout while a live match keeps playing:** Sweeper confirms `wager:{betId}`; if confirmed after market suspension/closure/TTL expiry, automatically issues `ADR-007` `/refunds` instead of accepting a past-posted bet.

### Open Questions for Next Stage (Architect / Security Reviewer / BA)
1. **Self-exclusion policy on player-initiated Full Live Cashout (Slice 3):** Player JWTs verified locally via `casino` JWKS remain valid up to 15 minutes (`ADR-006`). Must Cashout call `casino` fail-closed to verify `ACTIVE` status, or is cashing out an already-accepted pre-exclusion bet permitted under `AC-SE-8`? *(Consult **Security Reviewer** + Code Owner before Slice 3.)*
2. **Exact `ODDS` publish cadence vs. `validUntil` grace & auto-disable hysteresis (Slice 2):** Lock concrete numbers (e.g., emit live `ODDS` every 30s with `validUntil = occurredAt + 60s`, or emit every 60s with `validUntil = occurredAt + 70s`; auto-disable after sustained lag `> 10s` over `30s`, require `N` healthy ticks or manual operator ack to re-enable).
3. **`casino` throughput headroom for 67 concurrent matches (Slice 2):** Confirm whether `virtual-football`'s per-service `payout-rate-limit-per-minute` (`600/min` default in `ADR-006`) and `casino`'s HikariCP pool need tuning—or whether rate-paced draining at `< 10 payouts/sec` is acceptable for play-money `online-casino`.
4. **In-play bet acceptance delay (Slice 2):** Confirm default `0s` in play-money dev with a configurable `2–5s` danger-zone delay hook ready for future real-money operator parity.
5. **Backoffice control-plane authentication & RBAC (Slice 2):** Define how internal operator endpoints (`Active`, `Odds disable`, `All disable`, force odds `0`, quarantine replay) authenticate and emit audit logs.
6. **Root docs sync:** Reconcile `projects/online-casino/concept-brief.md` (which still lists Phase 2 as `hi-low`, omits Phase 1 compliance rules, and uses pre-reorg `agents/*.md` links) as a small housekeeping follow-up.

---

## 8. Handoff Notes

1. **→ Project Coordinator (`project-coordinator`) & Task Coordinator (`task-coordinator`):**
   - Track **`ADR-007`** (`casino` Wallet `VOID`/`REFUND` extension) as the prerequisite before `virtual-sports/football` Slice 1 implementation, and schedule the 3 ODD slices cleanly alongside existing `slot-engine` priorities.
2. **→ Architect (`agents/02-design/architect.md`):**
   - Author **`casino/adr-007-wallet-refund-contract.md`** (`V4` migration, `VOID`/`REFUND` mutual exclusion with `PAYOUT`, `/v1/internal/wallets/{playerId}/refunds`).
   - Author **`virtual-sports/football/architecture.md`** covering Engine vs. Sportsbook boundaries, single-writer match lease, PostgreSQL schemas + Transactional Outbox + ArchUnit rule, Kafka topic config (`vs.soccer.match-events.v1`, `vs.soccer.control.v1`, consumer DLQ), Snapshot REST API, per-`seriesId` quarantine, and rate-paced `settlement_outbox`.
3. **→ Business Analyst (`agents/01-discovery/business-analyst.md`):**
   - Author Given-When-Then SDD specifications for `ADR-007` and **Slice 1** (single-league pre-match simulation, Kafka ingestion, singles bet placement, TOCTOU refund, and async settlement).
4. **→ API Designer (`agents/02-design/api-designer.md`):**
   - Extend `casino/openapi-internal-wallet.yaml` with `POST /v1/internal/wallets/{playerId}/refunds`.
   - Author `virtual-sports/football/asyncapi.yaml` (JSON Schema, `BACKWARD_TRANSITIVE`, typed enums, `sequenceNumber`, `validUntil`) and OpenAPI 3.1 specs for Engine Snapshot API and Sportsbook Player/Backoffice APIs.
5. **→ Security Reviewer (`agents/04-verify/security-reviewer.md`):**
   - Review `ADR-007` refund abuse bounds, Slice 2 backoffice RBAC, and Open Question #1 (self-exclusion policy on Live Cashout) before Slice 2/3 build.
