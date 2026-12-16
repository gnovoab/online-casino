# Application Concept Brief — `virtual-sports/tennis`

**Status:** Validated (Discovery Complete)  
**Author Role:** Idea Validator (`agents/01-discovery/idea-validator.md`)  
**Advisory Panel Consulted:** Architect (`agents/02-design/architect.md`)  
**Date:** 2026-12-16  
**Umbrella Project:** `projects/online-casino/` (see root [`concept-brief.md`](../../concept-brief.md), [`virtual-sports/football/concept-brief.md`](../football/concept-brief.md), and [`casino/adr-006-wallet-game-contract.md`](../../casino/adr-006-wallet-game-contract.md))  
**Next Handoff:** Architect (`agents/02-design/architect.md`) for **`ADR-007`** (shared prerequisite with Football, including a dedicated per-service `/refunds` rate budget) and `virtual-sports/tennis/architecture.md`, followed by Business Analyst (`agents/01-discovery/business-analyst.md`) and API Designer (`agents/02-design/api-designer.md`) for Slice 1 SDD & AsyncAPI/OpenAPI contracts.

---

## 1. Problem & Goal

Build **`virtual-sports/tennis`**, an automated **virtual tennis tournament & point-by-point simulation engine and live betting feed** that runs **strictly separated** from `virtual-sports/football` while sharing the same canonical Kafka event conventions and `casino` Wallet contracts (`ADR-006` + `ADR-007`). Today, `online-casino` consumes the feed for **play-money (`PLAY` credits)** betting; future external B2B integration providers (including real-money operators under separate governance) will connect only via a deferred multi-sport **Edge Partner Feed Gateway**.

- **Engine goal (Operator-Agnostic Feed Producer):** Generate dynamic elimination tournament brackets (**Draw Generator**), advance winners transactionally into Round `R+1` fixtures, simulate real-time **point-by-point** matches (`Point → Game → Set → Match`, including deuce/advantage and tiebreaks at ~20–30s per point), recalculate rapid in-play Markov odds with configurable margins, broadcast granular live scores (point state, server, games, sets), and emit real-time micro-market settlements (`Current Game`, `Current Set`, `Match`, and later `Next Point`) onto **Kafka**.
- **Operator goal (`online-casino` Sportsbook Consumer):** Consume the Tennis Kafka feed to let logged-in players browse dynamic tournament brackets, live point-by-point scores, and active odds, place play-money single bets backed by `casino`'s shared Wallet (`ADR-006` + `ADR-007`), enforce tight fail-closed point-level odds freshness (`20–25s` `validUntil` TTL + rally suspensions), and settle micro-markets asynchronously via a rate-paced settlement dispatcher.
- **Multi-sport roadmap goal (Rule of Three):** Keep `football` and `tennis` strictly separated as independent vertical services with standardized event contracts now; only **after both Football and Tennis are proven** (before building `basketball` and `baseball`), extract domain-neutral plumbing into `virtual-sports/common-sdk`.

**Definition of Success:**
- **Shared Prerequisite (`ADR-007`):** `casino`'s internal Wallet contract exposes `VOID`/`REFUND` (`POST /v1/internal/wallets/{playerId}/refunds`) with a **dedicated per-service rate-limit budget** separate from `WAGER` and `PAYOUT` so point-start TOCTOU refunds or match aborts never starve winning `PAYOUT`s.
- **Slice 1:** An 8-player elimination cup (`QF → SF → F`) generates draws, advances winners transactionally into `SF`/`F` fixtures via `vs.tennis.tournament-events.v1`, publishes pre-match Match Winner `ODDS` and `RESULT` via Transactional Outbox to `vs.tennis.match-events.v1`, and settles singles bets asynchronously in `online-casino`.
- **Slice 2:** Full real-time point state machine (`BETWEEN_POINTS` → `POINT_IN_PLAY` → `POINT_RESOLVED`), event-driven rally suspensions, `20–25s` `validUntil` TTL + `1s` pre-debit expiry guard, granular Livescore, live **Match + Current Set + Current Game** micro-markets, and Backoffice kill switches / `ABORT_MATCH` (`RESULT(VOID)` + `BYE_ADVANCE`).
- **Slice 3:** **Next-Point** micro-markets (gated by a `casino` HikariCP/rate-limit load test) and **Full Live Cashout** serialized via single-winner bet locking.

---

## 2. Target User & Context

- **Players (`online-casino`):** Web browser users playing strictly **for-fun, play-money (`PLAY` credits)** virtual tennis betting launched from the `casino` Lobby.
- **Backoffice Operators (Internal):** Authorized operator/admin roles (strictly distinct from `ROLE_PLAYER`) managing tournament configurations, pricing margins, global/tournament circuit breakers (`ACTIVE`, `ODDS_DISABLE`, `ALL_DISABLE`, force odds `0`), stalled-match `ABORT_MATCH`, and Sportsbook quarantine replay (`< 20h` ops SLA).
- **Future External B2B Integrators (Deferred Slice 4):** Third-party operators connecting only via a shared **Edge Partner Feed Gateway** (signed webhooks / gRPC / SSE or isolated edge mirror)—never direct access to internal Kafka.
- **Pace & Scale:** Real-time virtual tennis pace (~20–30 seconds per point; ~45–120 minutes per best-of-3 match; variable match duration with no fixed clock). Compact single-day elimination cups in v1 (8-player in Slice 1; 16/32-player draws completing in `< 12h` in Slice 2). Stack: **Java 21, Spring Boot 4.2.0, Gradle 9.9.3, PostgreSQL + Flyway, Kafka + Testcontainers, TypeScript/React**.

---

## 3. Bounded Contexts, Component Mapping & End-to-End Journeys

### 3A. Collapsing the 10 Logical Components Into 2 Deployable Services

To avoid 10-microservice latency and dual-write overhead inside a ~20–30s point loop, the 10 functional components map cleanly onto **two independent Spring Boot services** (+ one deferred Edge Gateway):

| Functional Component | Deployable / Module | Responsibility |
| --- | --- | --- |
| **Draw Generator** | `virtual-tennis-engine` (`tournament`) | Tournament creation, seeding, elimination bracket DAG, serialized Round `R+1` winner advancement. |
| **Simulation Engine** | `virtual-tennis-engine` (`simulation`) | Single-writer per-match point→game→set→match RNG (`RngPort` + `Clock`), deuce/advantage, tiebreaks. |
| **Odds Calculator** | `virtual-tennis-engine` (`pricing`) | Synchronous Markov odds computation (Match, Current Set, Current Game, margin, `validUntil`) inside state transitions. |
| **Data Adapter & Feed Pusher** | `virtual-tennis-engine` (`feed/outbox`) | Canonical JSON Schema envelope mapping, atomic PostgreSQL **Transactional Outbox**, ordered Kafka relay. |
| **Adapter API, Prematch Feed API, Live Feed API, Livescore API** | `virtual-tennis-engine` (`snapshot` REST API) + Kafka | Real-time push over Kafka (`match-events`, `tournament-events`); cold-start bootstrap, active brackets, pre-match, and livescore pull via one read-only Snapshot REST API. |
| **Backoffice & Internal APIs** | `virtual-tennis-engine` (`backoffice`) + `virtual-tennis-sportsbook` (ops) | Operator-authenticated kill switches (`vs.tennis.control.v1`), `ABORT_MATCH`, margin configs, and Sportsbook quarantine replay. |
| **Database** | Isolated PostgreSQL DBs per service | Engine DB (`tournaments`, `bracket_slots`, `matches`, `pending_bracket_advances`, `outbox_events`) vs. Sportsbook DB (`read_model_*`, `processed_feed_messages`, `quarantined_events`, `bets`, `selection_results`, `settlement_outbox`). |
| **External APIs** | `virtual-tennis-sportsbook` (v1) + deferred **Partner Feed Gateway** (Slice 4) | Player-facing REST/SSE for `online-casino` UI today; external B2B operators strictly behind the future Edge Gateway. |

### 3B. Multi-Sport Architecture Boundary (Rule of Three)

- **Strictly Separated Per Sport (Forever):** Simulation Engine, Odds Calculator, Schedule/Bracket domain, PostgreSQL DBs & migrations, Kafka topics (`vs.tennis.*` vs. `vs.soccer.*`), and `ADR-006` `serviceId` + RS256 keypairs + `allowedGameIds: ["virtual-tennis"]` (giving Tennis its own isolated `600 req/min` `WAGER` and `PAYOUT` budgets).
- **Standardized by Spec/Convention NOW (No Shared Runtime Jar Coupling):** Identical canonical Kafka Event Envelope (`messageId`, `schemaVersion`, `sport`, `eventType`, `seriesId`, `sequenceNumber`, `occurredAt`, `validUntil`, `traceparent`), typed string enums (`WON`/`LOST`/`VOID`, `OPEN`/`SUSPENDED`/`CLOSED`), string-encoded `BigDecimal` odds, Transactional Outbox + ArchUnit ban, per-`seriesId` quarantine, and rate-paced `settlement_outbox`.
- **Extracted ONLY After Sport #2 (Before Basketball & Baseball):** Domain-neutral `virtual-sports/common-sdk` (RS256 Wallet client, Outbox relay + ArchUnit rule pack, Envelope DTOs + quarantine helper, `settlement_outbox` worker) and one sport-agnostic Edge Partner Feed Gateway.

### 3C. End-to-End Journeys

#### 1. Dynamic Tournament Draw & Bracket Progression (Engine → Kafka)
1. **Draw Creation:** `Draw Generator` builds an 8- or 16-player seeded elimination bracket, persists `tournaments`, `bracket_slots`, Round-1 `matches`, and `outbox_events` (`DRAW_CREATED` to `vs.tennis.tournament-events.v1` keyed by `tournamentId`, plus self-contained `MATCH_CREATED` per Round-1 match to `vs.tennis.match-events.v1` keyed by `seriesId`) in one PostgreSQL transaction.
2. **Concurrent Match Simulation:** Each active match runs under an exclusive single-writer simulation lease locking **only its `matches` row** (never locking `tournaments` during point ticks).
3. **Serialized Round `R+1` Advancement:** When a match reaches `MATCH_FINISHED`, its final TX emits `RESULT(Match)` and writes a `pending_bracket_advances` row. A serialized **Tournament Bracket Coordinator** locks `tournaments (FOR UPDATE)` → `bracket_slots (FOR UPDATE ORDER BY slot_index)`, filling `playerA` or `playerB` in the next slot. When both feeders are present, it atomically creates the Round `R+1` match (guarded by `UNIQUE (tournament_id, round, slot_index)`, with a configurable `5–10m` pre-match betting lead buffer) and emits `BRACKET_UPDATED` + self-contained `MATCH_CREATED` in one TX.

#### 2. Real-Time Point-by-Point Trading Loop (Slice 2)
1. **`BETWEEN_POINTS` (~12–18s open betting window):** Engine emits `ODDS(OPEN)` with `validUntil = occurredAt + 20s` (hard cap `25s`), `oddsVersion`, and monotonic `sequenceNumber`. During changeovers (90s), set breaks (120s), and pre-match, Engine emits heartbeat `ODDS(OPEN)` every `15s` with `validUntil = occurredAt + 25s`.
2. **`POINT_IN_PLAY` (~5–12s rally):** Before resolving point RNG, Engine immediately emits **`ODDS(SUSPENDED)`** so no bets can be placed during break/set/match-point rallies.
3. **`POINT_RESOLVED`:** Engine advances `Point → Game → Set → Match` (including deuce/advantage and tiebreaks), emits granular `LIVESCORE` (`point`, `server`, `games`, `sets`, `tiebreak`), immediately emits irreversible `RESULT` for any closed micro-market (`Current Game`, `Current Set`, `Match`), recalculates Markov odds, and re-enters `BETWEEN_POINTS` (or `MATCH_FINISHED`).

#### 3. Player Single-Bet Placement & Micro-Market Settlement (UI → Sportsbook → `casino`)
1. **Pre-Debit Guard (Short TX):** Player submits a single bet `(seriesId, marketId, selectionCode, stake, expectedOdds, oddsVersion)`. Sportsbook verifies control state is `ACTIVE`, match is not quarantined, selection is `OPEN` (`result IS NULL`), `clock.instant() <= validUntil`, **and `validUntil - clock.instant() >= 1s`** (1-second pre-debit expiry guard to minimize point-start TOCTOU collisions). Inserts `bets(status = PENDING_WAGER)`.
2. **Wallet Debit (Outside TX):** Sportsbook calls `casino` `POST /v1/internal/wallets/{playerId}/wagers` (`externalReferenceId = {betId}`, `Idempotency-Key = wager:{betId}`, `gameId = "virtual-tennis"`). Explicit `403`/`422`/`503` → `FAILED`; ambiguous read timeout → `WAGER_UNKNOWN` (reconciled by sweeper; if debited after market suspension/closure/TTL, auto-routed to `ADR-007` `/refunds`).
3. **Finalize Barrier (Short TX):** Lock `market_selections FOR SHARE` (serializing against `ODDS(SUSPENDED)` / `RESULT` acquiring `FOR UPDATE`). Re-verify `OPEN`, `result IS NULL`, and `clock.instant() <= validUntil`. If valid → `OPEN`; if suspended/closed/expired mid-flight → `REJECTED_REFUND_PENDING` + `settlement_outbox` row for `ADR-007` `/refunds`.
4. **Zero-HTTP Kafka Consumption + Rate-Paced Settlement:** On `RESULT`, Sportsbook executes one fast local DB TX (`processed_feed_messages` dedup, monotonic `sequenceNumber` check, `market_selections FOR UPDATE`, `bets FOR UPDATE ORDER BY id`, insert `settlement_outbox`) and commits the Kafka offset. A separate dispatcher drains `settlement_outbox` (`FOR UPDATE SKIP LOCKED`) paced below `casino`'s `600 req/min` (`<= 8 req/sec` default) and `60%` HikariCP bulkhead (`LOST` bets never call `casino`).
5. **Quarantine Isolation:** A poison event on Sportsbook quarantines **only that `seriesId`** (never blocking sibling courts or Round `R+1` matches; ops DLQ replay SLA `< 20h`). An Engine-side stalled match is resolved by Backoffice `ABORT_MATCH` (`RESULT(VOID)` on still-`OPEN` markets + deterministic `BYE_ADVANCE`).

---

## 4. Feasibility, Constraints & Non-Negotiables

- **Strictly Play-Money Inside `online-casino` (`AGENTS.md §1`):** `PLAY` credits only. Future real-money external operators require the deferred Edge Partner Feed Gateway and separate regulatory governance.
- **Server-Authoritative Outcomes (`AGENTS.md §3`):** All draws, point RNG, Markov odds, and micro-market settlements run on the Java backend with injected `java.time.Clock` and `RngPort`.
- **Fail-Closed Compliance & Market-State Precedence Lattice:**
  `Backoffice ALL_DISABLE` > `Backoffice ODDS_DISABLE` > `Match Quarantined` > `RESULT closed (irreversible)` > `POINT_IN_PLAY suspended` > `TTL expired (validUntil)` > `Active OPEN odds`.
- **Transactional Outbox Only (ArchUnit-Enforced):** Zero Kafka producer imports outside `..infrastructure.outbox..`.
- **Deadlock-Free Lock Ordering:**
  - `virtual-tennis-engine`: Match ticks lock only `matches (FOR UPDATE)`; Bracket Coordinator locks `tournaments (FOR UPDATE)` → `bracket_slots (FOR UPDATE ORDER BY slot_index)` and inserts new Round `R+1` `matches` (never locking active Round `R` matches).
  - `virtual-tennis-sportsbook`: `matches` → `market_selections` (`FOR SHARE` for bet/cashout; `FOR UPDATE` for `ODDS`/`RESULT`) → `bets (FOR UPDATE ORDER BY id)` → `settlement_outbox`.
  - `casino`: `advisory(identity_hash)` → `players (FOR UPDATE)` → `wallets (FOR UPDATE)` → child tables (`ADR-002`, `ADR-006`, `ADR-007`).
  - PostgreSQL `lock_timeout = 5000ms` via HikariCP `connection-init-sql` (`55P03`/`40P01` → `503`).
- **Workspace Quality Gates (`AGENTS.md`):** `./gradlew check` (Spotless, Error Prone, NullAway, ArchUnit, JaCoCo ≥ 85% line / 80% branch), `./gradlew pitest` (≥ 80% mutation score), Testcontainers (PostgreSQL + Kafka), AsyncAPI 3.0 / JSON Schema (`BACKWARD_TRANSITIVE`), OpenAPI 3.1, W3C Trace Context propagation, and Frontend `npm run check`.

---

## 5. Key Decisions & Trade-Offs

| Decision | Choice | Alternatives Rejected | Rationale |
| --- | --- | --- | --- |
| **Multi-Sport Separation** | **Strict vertical separation** from Football (`virtual-sports/tennis/` services, DBs, `vs.tennis.*` topics, dedicated `ADR-006` `serviceId`) + standardized Event Envelope now + **Rule-of-Three SDK extraction** before Basketball & Baseball | Universal multi-sport engine or unified Sportsbook on Sport #2 (rejected: premature leaky abstractions, coupled migrations, shared `ADR-006` `600/min` rate budget) | Preserves clean domain boundaries, independent SLOs, and isolated `casino` rate quotas while preventing 4x copy-paste rot before Sport #3/#4. |
| **Component Packaging** | **2 Spring Boot services** (`virtual-tennis-engine` + `virtual-tennis-sportsbook`) + 1 deferred Edge Gateway | 10 separate microservices matching the conceptual block list (rejected: extra network hops inside ~20–30s point loops and dual-write overhead) | Captures every logical capability with clean module boundaries and zero premature distributed-systems tax. |
| **Kafka Topic Topology** | **3 topics:** `vs.tennis.match-events.v1` (`key = seriesId`), `vs.tennis.tournament-events.v1` (`key = tournamentId`), compacted `vs.tennis.control.v1` (`key = scopeId`) + consumer DLQ | Single topic keyed by `tournamentId` (rejected: serializes 16–32 concurrent Round-1 matches onto one partition and widens quarantine blast radius) | Preserves strict per-match `ODDS`/`LIVESCORE`/`RESULT` order AND strict per-tournament bracket order with full court parallelism. |
| **Point Trading & TTL** | **Explicit point state machine** with `POINT_IN_PLAY` suspension, **`20–25s` `validUntil` TTL**, `15s` changeover heartbeats, and **`1s` pre-debit expiry guard** | Reusing Football's 60s TTL (rejected: 60s spans 2–3 points and breaks live odds safety) | Eliminates break/match-point past-posting and sawtooth blackouts while keeping TOCTOU refunds low. |
| **Match Pace & Market Scope** | **Real-time pace (~20–30s/point)**; **Match + Current Set + Current Game** in Slices 1–2; **Next-Point** deferred to Slice 3 (load-test gated) | Accelerated 5s points or Next-Point in Slice 1 (rejected: extreme wallet QPS & TOCTOU contention before proving core flow) | Natural betting windows between points and manageable steady-state `casino` wallet throughput. |
| **Retirements & Outrights** | **No simulated retirements/walkovers** (`VOID` reserved for operational `ABORT_MATCH` only); **no Tournament-Winner Outrights** in v1 (compact 8/16-player cups `< 12h`) | Simulating mid-set retirements or multi-day 64-player outrights (rejected: messy void-rule variance and `> 48h` collision with `ADR-006`'s `SELF_EXCLUDED` payout window) | Clean, unambiguous settlement rules and zero cross-round quarantine blocking in v1. |
| **`ADR-007` Refund Isolation** | Require a **dedicated per-service `/refunds` rate budget** in `ADR-007` (separate from `WAGER` and `PAYOUT`) | Sharing the `PAYOUT` rate bucket for refunds | Prevents a burst of point-start TOCTOU refunds or an `ABORT_MATCH` from starving winning `PAYOUT`s. |

---

## 6. MVP Scope vs. Later

### Shared Prerequisite — `ADR-007`: `casino` Wallet `VOID`/`REFUND` Extension
- Shared with `virtual-sports/football`: Flyway `V4` adding `VOID`/`REFUND` ledger type mutually exclusive with `PAYOUT` per `(wallet_id, external_reference_id)`, plus `POST /v1/internal/wallets/{playerId}/refunds` with a **dedicated per-service rate budget**.

### Slice 1 — Walking Skeleton (Dynamic Bracket + Pre-Match Match Winner)
- **Engine:** 8-player elimination cup (`QF → SF → F`), `Draw Generator`, single-writer Tournament Bracket Coordinator (`vs.tennis.tournament-events.v1`), deterministic point-by-point match simulator publishing `MATCH_CREATED`, pre-match Match Winner `ODDS`, and final Match `RESULT` via Transactional Outbox (`vs.tennis.match-events.v1`), plus read-only Snapshot/Bracket REST API.
- **Sportsbook (`online-casino`):** Kafka consumers (`match-events` + `tournament-events`), idempotent `processed_feed_messages`, per-`seriesId` quarantine + DLQ (`< 20h` SLA), two-phase single-bet placement (`ADR-006` `/wagers` + TOCTOU barrier + `ADR-007` `/refunds`), async rate-paced `settlement_outbox`, and Lobby-launched Tennis UI (bracket view, fixtures, singles betslip, settled bets).

### Slice 2 — Live Point-by-Point Trading, Granular Livescore & Game/Set Micro-Markets
- Full point state machine (`BETWEEN_POINTS` → `POINT_IN_PLAY` → `POINT_RESOLVED`), rally suspensions, `20–25s` `validUntil` TTL + `15s` changeover heartbeats + `1s` pre-debit guard, NTP clock-skew guard, granular Livescore (`point`, `server`, `games`, `sets`, `tiebreak`, `deuce/adv`), and live **Match + Current Set + Current Game** micro-markets with immediate settlement.
- Backoffice control plane (`vs.tennis.control.v1`, operator auth): tournament/global kill switches, force odds `0`, `ABORT_MATCH` (`RESULT(VOID)` on still-`OPEN` markets + deterministic `BYE_ADVANCE`), delivery-delay auto-disable with hysteresis, and multi-tournament scale-up (16/32-player draws `< 12h`).

### Slice 3 — Next-Point Micro-Markets & Full Live Cashout
- **Next-Point** micro-markets (explicitly gated by a load test verifying `casino` HikariCP pool & per-service rate headroom under multi-court point churn).
- **Full Live Cashout** serialized via single-winner `market_selections FOR SHARE` → `bets FOR UPDATE` transition (`OPEN` → terminal), aligned with the Security Reviewer decision on self-excluded Cashout.

### Explicitly Out of Scope for v1 (Deferred)
- **Shared `virtual-sports/common-sdk` extraction** (scheduled via Rule of Three after Football + Tennis are proven, ahead of `basketball` and `baseball`).
- **External real-money B2B Partner Feed Gateway** (Slice 4 under separate governance).
- **Simulated player retirements / walkovers** (matches always play to completion; `VOID` is strictly for operational `ABORT_MATCH`).
- **Tournament-Winner Outrights** and multi-day tournaments exceeding `48h`.
- **Multi-match Accumulators / Combo bets** (v1 is singles-only).
- **Partial Cashout** and **Result corrections / clawbacks**.

---

## 7. Risks, Edge Cases & Open Questions

### Known Failure Modes & Mitigations
1. **Simultaneous Round-1 feeder finishes creating duplicate Round-2 matches:** Eliminated by decoupling point ticks from `tournaments` and serializing `pending_bracket_advances` on `tournaments FOR UPDATE → bracket_slots` with `UNIQUE (tournament_id, round, slot_index)`.
2. **Stalled Round-1 match freezing an elimination bracket:** Mitigated by an Engine match watchdog + Backoffice `ABORT_MATCH` emitting `RESULT(VOID)` for still-`OPEN` markets (leaving closed Game/Set `RESULT`s immutable) and advancing a deterministic seeded bye (`BYE_ADVANCE`).
3. **Cross-topic arrival order between `MATCH_CREATED` and `BRACKET_UPDATED`:** Mitigated by making `MATCH_CREATED` self-contained and making both consumer handlers idempotent upserts.
4. **High-frequency point-start TOCTOU (`POINT_IN_PLAY` arrives during `/wagers` HTTP call):** Minimized by the `1s` pre-debit expiry guard and closed cleanly by the `market_selections FOR SHARE` finalize barrier + durable `ADR-007` `/refunds` (on a dedicated refund rate budget).
5. **Cross-sport contention on `casino`'s shared `60%` HikariCP bulkhead:** Mitigated by per-sport `serviceId` isolation, rate-paced `settlement_outbox` (`<= 8 req/sec` default), skipping `/payouts` for `LOST` bets, honoring `503`/`429` (`Retry-After`) with jitter, and load-test gating Slice 3 Next-Point markets.
6. **Quarantined Round-1 match stalling Round-2 betting on Sportsbook:** Prevented by per-`seriesId` quarantine isolation and excluding Tournament-Winner Outrights in v1.

### Open Questions for Next Stage (Architect / Principal Developer / Security Reviewer / BA)
1. **Markov Tennis Pricing Model Precision:** Define the exact player-rating parameters (surface/serve-win probability `p_serve` per player, margin model, and tiebreak/deuce closed-form probabilities) during Architecture/Math Design.
2. **Inter-Round Pre-Match Buffer & Match-Start Cadence:** Confirm exact default lead buffer before a newly materialized Round `R+1` match starts (e.g., `5–10m` pre-match betting window).
3. **Shared `casino` HikariCP Bulkhead Sizing Across Multiple Services:** When `slot-engine`, `virtual-football`, and `virtual-tennis` all run concurrently, confirm `casino`'s HikariCP `maximum-pool-size` and per-service `payout`/`refund` rate limits in `ADR-007`.
4. **Self-Exclusion Policy on Manual Full Live Cashout (Slice 3):** Align with Football's Security Reviewer decision on whether a recently self-excluded player (holding a <= 15m JWKS-verified JWT) may execute manual Cashout.
5. **Optional Pre-Architecture Panel Audit:** Run **Principal Developer** + **Enterprise Reviewer** against `virtual-sports/tennis/architecture.md` once the Architect drafts it (matching the Football rigor).

---

## 8. Handoff Notes

1. **→ Project Coordinator (`project-coordinator`) & Task Coordinator (`task-coordinator`):**
   - Schedule **`ADR-007`** (shared prerequisite for Football and Tennis, including the dedicated `/refunds` rate budget) first, then sequence `virtual-sports/tennis` Slices 1–3 after (or alongside) `virtual-sports/football`, with a Rule-of-Three `common-sdk` extraction checkpoint before `basketball` and `baseball`.
2. **→ Architect (`agents/02-design/architect.md`):**
   - Include Tennis's dedicated `/refunds` rate budget requirement in **`casino/adr-007-wallet-refund-contract.md`**.
   - Author **`virtual-sports/tennis/architecture.md`** covering the 2-service modular layout, PostgreSQL schemas (`tournaments`, `bracket_slots`, `matches`, `pending_bracket_advances`, `outbox_events`), 3-topic Kafka config, point state machine & Markov pricing interface, Snapshot/Bracket REST API, and `settlement_outbox`.
3. **→ Business Analyst (`agents/01-discovery/business-analyst.md`):**
   - Author Given-When-Then SDD specs for Slice 1 (8-player dynamic bracket + pre-match Match Winner) and Slice 2 (live point state machine, granular Livescore, Current Game/Set micro-markets, and `ABORT_MATCH`).
4. **→ API Designer (`agents/02-design/api-designer.md`):**
   - Author `virtual-sports/tennis/asyncapi.yaml` (using the standardized canonical Event Envelope shared by convention with Football) and OpenAPI 3.1 specs for Engine Snapshot/Bracket API and Sportsbook Player/Backoffice APIs.
5. **→ Principal Developer & Enterprise Reviewer (`agents/04-verify/`):**
   - Audit `virtual-sports/tennis/architecture.md` (specifically bracket-advancement locking, `20–25s` TTL / `1s` guard TOCTOU interleavings, and multi-sport `casino` HikariCP contention) before Slice 1 implementation.
