# Application Concept Brief — `casino-games/slot-engine`

**Status:** Validated (Discovery Complete)  
**Author Role:** Idea Validator (`agents/01-discovery/idea-validator.md`)  
**Advisory Panel Consulted:** Architect, Principal Developer, Enterprise Reviewer  
**Date:** 2026-12-16  
**Umbrella Project:** `projects/online-casino/` (see root [`concept-brief.md`](../../concept-brief.md))  
**Next Handoff:** Project Coordinator (`project-coordinator`) & Task Coordinator (`task-coordinator`) to prioritize **Slice 0 (`casino` Wallet `WAGER`/`PAYOUT` hardening)** first, followed by Business Analyst (`agents/01-discovery/business-analyst.md`) and Architect (`agents/02-design/architect.md`).

---

## 1. Problem & Goal

The `online-casino` core platform (`casino/`: Player registration, RS256 auth, compliance/self-exclusion, play-money Wallet, and Lobby) is built, but the casino has **no playable games yet** (`hi-low` and `blackjack` have not been implemented yet).

We want to build **`casino-games/slot-engine`**, which delivers two connected capabilities:

1. **Product — Reusable Multi-Mechanic Backend Slot Engine + Unique PixiJS Game UIs:**
   - A single Java 21 / Spring Boot backend engine (`slot-engine`) capable of powering a growing catalog of distinct slot games.
   - Each slot game has its own **unique PixiJS visual UI**, sending bets to `slot-engine` and animating the server-authoritative outcome script returned by the backend.
   - `slot-engine` will be the **first game service** integrating with `casino`'s shared play-money Wallet (`WAGER` / `PAYOUT` contract).

2. **Process — Repeatable, Slot-Type-by-Slot-Type AI Math Discovery & Engineering Ceremony:**
   - Instead of building all slot mechanics in one massive batch, mechanics are delivered **one slot type at a time**.
   - Before writing code for any new slot type, an **AI + Human Math Discovery** step researches open-source slot math models, PAR sheet templates, and simulation repositories as **structural references** to design an original, clean-room declarative math model and PAR sheet.
   - Once the math model is verified via Monte Carlo simulation, an **Engineering Ceremony** (**Architect + Backend Developer + Principal Developer**) reviews the math specification and decides how to cleanly integrate that mechanic into `slot-engine` without degrading modularity or safety.

**Definition of Success:**
- Slice 0 hardens and exposes `casino`'s Wallet `WAGER`/`PAYOUT` contract safely for game services.
- Slice 1 proves the entire end-to-end loop—Math Discovery → Java Monte Carlo Verification → Engineering Ceremony → `slot-engine` → Wallet Settlement → unique PixiJS UI launched from the Lobby—using a **Classic 3-Reel Fruit Slot**.
- Adding a second payline game (e.g., 5-Reel Multi-Payline) requires **only a new math pack + PixiJS skin**, with zero evaluator rewrites, while genuinely new backend mechanics (Ways/Dynamic Ways, Cluster/Cascades, Scatter Pays, Bonus Modes, Jackpots) plug cleanly into the engine one ceremony at a time.

---

## 2. Target User & Context

- **Players:** Web browser users playing strictly **for-fun, play-money (`PLAY` credits)** slot games launched from the `casino` Lobby.
- **Builders / Maintainers:** Single human owner collaborating with the AI specialist agent roster (`AGENTS.md`) to practice enterprise-grade agentic software development (SDD/ODD, ADRs, static analysis, concurrency hardening, mutation testing, and formal architectural ceremonies).
- **Environment:** Local Docker Compose + PostgreSQL + Spring Boot + TypeScript/React (`casino`) + TypeScript/PixiJS (`slot-engine` UIs), following all `online-casino` and root `AGENTS.md` quality gates.

---

## 3. End-to-End Journeys

### 3A. Player Gameplay Journey (Runtime)

1. **Launch from Lobby:** Logged-in `ACTIVE` player selects a slot game from `casino` Lobby (carrying their in-memory RS256 Bearer JWT from `ADR-003` / `ADR-005`).
2. **Load Game & Recover State:** The game's PixiJS UI initializes, loads game metadata/paytable (`GET /v1/games/{gameId}/config`), and calls `GET /v1/games/{gameId}/rounds/latest` (or `/active` once interactive rounds exist) to recover any interrupted/last round and current play-money balance.
3. **Place Bet / Spin:** Player chooses a bet amount (within game min/max limits) and clicks **Spin**. PixiJS generates a client `Idempotency-Key` and calls `POST /v1/games/{gameId}/rounds`.
4. **Guard & Persist (`slot-engine`):**
   - Verifies RS256 JWT (`playerId`) using `casino`'s public key / JWKS.
   - Enforces at most one non-terminal round per `(player_id, game_id)` via a PostgreSQL partial unique index (returning `409 Conflict` on rapid double-click / dual-tab races before calling `casino`).
   - Persists a durable `game_rounds` row (`status = INITIATED`) **before** any remote HTTP call (never holding a DB transaction open across HTTP).
5. **Wallet Debit (`slot-engine` → `casino`):** Calls `casino` Wallet `WAGER` with deterministic `Idempotency-Key: wager:{roundId}`.
   - Fails closed on `403` (self-excluded), `422` (insufficient balance), or `503` (compliance/wallet unavailable) → marks round `FAILED` and returns error to UI.
6. **Server-Authoritative Resolution (`slot-engine`):**
   - Loads the immutable versioned math pack (`mathVersion`, SHA-256 `mathHash`).
   - Executes the evaluator using injected `RngPort` (`SecureRandom` in prod) and injected `Clock`.
   - Commits resolved outcome + ordered `steps[]` event script + `totalWin` (`status = PAYOUT_PENDING` if `totalWin > 0`, else `SETTLED`).
7. **Wallet Credit (`slot-engine` → `casino`):**
   - If `totalWin > 0`, calls `casino` Wallet `PAYOUT` with deterministic `Idempotency-Key: payout:{roundId}` (protected by Resilience4j retries + asynchronous reconciliation sweeper for transient failures).
   - Marks round `SETTLED`.
8. **Animate in PixiJS:** PixiJS receives `{ roundId, mathVersion, status, wager, totalWin, balanceAfter, steps[], nextAction }` and acts as a **stateless event-script player** (`SPIN_LAND` → `PAYLINE_WIN` → `CASCADE` → `BONUS_TRIGGER` → `JACKPOT_WIN`), animating reels, win highlights, and balance updates.
9. **Future Interactive Extension (Later Slices Only):** For true player-choice mechanics (Pick-a-Bonus, Interactive i-Slots), `status` pauses at `AWAITING_ACTION` with `availableActions[]`. Player submits choices via `POST /v1/games/{gameId}/rounds/{roundId}/actions` (idempotent on `actionSeq`), appending new `steps[]` until `COMPLETED` and triggering a single `PAYOUT` on round completion.

### 3B. Repeatable Mechanic Onboarding Workflow (Build-Time)

Executed **one slot type at a time**:

1. **Step 1 — AI + Human Math Discovery:**
   - Select the next target mechanic from the roadmap.
   - Research open-source math models, PAR sheet literature (e.g., Harrigan & Dixon academic PAR sheet papers), and GitHub simulation repositories (using targeted mechanic queries such as `"reelstrips" "ways" slot math OR rtp`, `"cluster pays" OR "avalanche" slot simulator`, `"hold and win" OR "respin" slot rtp simulator`, `"progressive jackpot" contribution rtp math slot`) strictly as **structural references**.
   - Author an **original, clean-room** PAR sheet (`docs/math/<gameId>-<semver>.md`) and declarative JSON math pack (`src/main/resources/math/<gameId>/<semver>.json`) including a mandatory `provenance` block (`referenceUrls`, `license`, `originality`).
   - *(Optional)* Use throwaway Python scratchpad scripts during exploration to tune strip weights/volatility—**never** committed as build or certification truth.
2. **Step 2 — Engineering Ceremony (Human-in-the-Loop Gate):**
   - Convene **Architect + Backend Developer + Principal Developer** (with **Enterprise Reviewer** audit at milestone gates) to review the proposed PAR sheet, JSON schema extensions, `provenance` hygiene, state-machine/locking impacts, and Wallet/Jackpot concurrency effects.
   - Output: Signed-off implementation decision (ADR update if needed) defining how the mechanic plugs into `slot-engine` (`SlotEvaluator` / `StepEvent` types / math schema).
3. **Step 3 — Implementation & Java Monte Carlo Verification:**
   - Implement the mechanic in `slot-engine`, run fast `./gradlew check` (schema validation, golden-spin tests, ArchUnit, JaCoCo, Pitest, fast seeded smoke run), and run `./gradlew verifySlotMath` (10M–100M seeded spins against the **exact production Java evaluator**) to verify empirical RTP, hit frequency, volatility, and max-win caps.
   - Commit the checksummed math verification report alongside the PAR sheet.
4. **Step 4 — Unique PixiJS Game UI & Lobby Registration:**
   - Design (`product-designer`) and build (`frontend-developer`) the game's unique PixiJS UI consuming the `steps[]` contract, and register the game in `casino`'s Lobby catalog.

---

## 4. Feasibility, Constraints & Non-Negotiables

- **Strictly Play-Money:** `PLAY` credits only. No real money, payment rails, or gambling license claims.
- **Server-Authoritative Outcomes:** All RNG, reel stops, cascades, bonus triggers, and jackpot awards execute exclusively on the Java backend. PixiJS never computes wins or holds RNG state.
- **Compliance is Fail-Closed:** `WAGER` calls to `casino` must fail closed (`403` on self-exclusion, `503` on unavailability). Never log raw PII, tokens, or secrets.
- **IP, Trademark & Open-Source Provenance Hygiene:**
  - Never use trademarked commercial names (e.g., "Megaways™", third-party branded movie/music IPs) in code, APIs, or UI—use generic mechanic names (e.g., *Dynamic Ways*, *Expanding Book*, *Cascading Cluster*).
  - Never copy commercial PAR sheets or unknown-license/copyleft tables verbatim into the repo. Every math pack must pass a `provenance` schema check (`referenceUrls`, `license`, `originality: clean-room | attributed-permissive`) audited during the Engineering Ceremony.
- **Workspace Tech Stack & Quality Gates (`AGENTS.md`):**
  - Backend: Java 21 (`--release 21`), Spring Boot 4.2.0, Gradle 9.9.3 (`./gradlew`), PostgreSQL + Flyway, Testcontainers, OpenAPI 3.1, base package `com.gnovoab.casino.slot.*` (to be confirmed in Architecture).
  - Determinism: Inject both `java.time.Clock` **and** `RngPort` (`SecureRandom` in prod; seeded `SplittableRandom`/`RandomGenerator` in tests and simulations), enforced by ArchUnit.
  - Backend gates: `./gradlew check` (Spotless, Error Prone, NullAway, ArchUnit, JaCoCo ≥ 85% line / 80% branch, JSON math + provenance schema validation, deterministic golden spins, fast smoke simulation) + `./gradlew pitest` (≥ 80% mutation score) + dedicated cacheable `./gradlew verifySlotMath` (10M–100M spin certification).
  - Frontend gates: TypeScript + PixiJS with `npm run check` (OpenAPI drift check, Prettier, ESLint `--max-warnings=0`, `tsc --noEmit`, Vitest ≥ 80% coverage, Vite build).
- **Phase 1 Integration Anchors (`casino/architecture-phase-1.md`):**
  - `ADR-002`: `players` → `wallets` lock order + 24h `idempotency_records`.
  - `ADR-003`: Stateless RS256 JWT verification via public key / JWKS.
  - `ADR-004`: Synchronous REST `WAGER` / `PAYOUT` calls with `Idempotency-Key`, timeouts, retries, and circuit breakers (`skills/backend/resilience-patterns.md`).

---

## 5. Key Decisions & Trade-Offs

| Decision | Choice | Alternatives Rejected | Rationale |
| --- | --- | --- | --- |
| **Phase Order / First Priority** | **Slice 0 (`casino` Wallet `WAGER`/`PAYOUT` contract & hardening)** prioritized first for the orchestrator, ahead of `hi-low`/`blackjack` | Building `slot-engine` against a mocked wallet first | `slot-engine` is the first game integrating with `casino`; hardening the real `WAGER`/`PAYOUT` contract (permanent dedup + mid-round payout rule) prevents rework for all future games. |
| **Round Execution Model (Q2 — Unanimous Panel)** | **Option C: Staged Hybrid** — atomic `POST /v1/games/{gameId}/rounds` returning an ordered `steps[]` script on a durable `game_rounds` + `round_steps` state machine (`INITIATED → WAGERED → [AWAITING_ACTION] → PAYOUT_PENDING → SETTLED \| FAILED`) | Pure Option A (blocks true i-Slots/pick-me later); Pure Option B (premature locks, TTLs, and auto-resolve complexity in Slice 1) | Stabilizes the API, DB ledger, and PixiJS script-player contract on Day 1 while deferring stateful action endpoints and abandonment TTLs until interactive mechanics actually arrive. |
| **Math Artifact & Verification (Q3 — Unanimous Panel)** | **Immutable versioned JSON math packs + PAR sheet doc** (`math/<gameId>/<semver>.json`), verified by a **seeded Java Monte Carlo runner** (`./gradlew verifySlotMath`) executing the exact production Java `SlotEvaluator` | Python as certification runtime alongside Java (rejected: guaranteed silent RTP drift); running 10M+ spins inside `./gradlew check` (rejected: ruins CI feedback speed) | Single source of truth with 100% behavioral parity between certification and production, while keeping `./gradlew check` fast (< 2 min). Throwaway Python scratchpads remain optional during discovery only. |
| **Mechanic Taxonomy Compression** | Group ~23 industry slot labels into **~6–7 distinct backend math/state primitives** plus config/UI skins; exclude **Crash** | Building 23 separate backend engines; forcing Crash into `/spin` | Classic 3-reel vs. 5/6/7-reel, single vs. multi-payline, penny vs. high-limit, and 3D/branded visuals are config or PixiJS presentation—not separate backend engines. Crash is a real-time cash-out curve game, not a slot spin loop. |
| **Slice 1 Starter Slot** | **Classic 3-Reel Fruit Slot** (3×3 grid, 5 fixed paylines), followed by **5-Reel Multi-Payline** (10–20 lines) to prove config-only reuse | Starting with Megaways or Cluster+Cascades | Minimal math complexity lets us focus Slice 1 on proving the full Wallet saga, Java Monte Carlo pipeline, Ceremony workflow, and PixiJS script player. |
| **PixiJS UI Workspace Layout** | Multi-game frontend workspace under `casino-games/slot-engine/frontend/` (shared script-player core, OpenAPI client, auth bridge + isolated per-game PixiJS UI modules under `src/games/<game-id>/`) | Separate standalone repo/build per slot UI from Day 1 | Gives every game a completely unique PixiJS visual experience while avoiding duplicated build pipelines, auth plumbing, and OpenAPI type generation. Can be split later if a game outgrows it. |

---

## 6. MVP Scope vs. Later

### Priority 1 — Slice 0: `casino` Wallet `WAGER`/`PAYOUT` Contract & Hardening (Prerequisite)
- Extend `casino` (`Wallet` module) with service-authenticated `WAGER` and `PAYOUT` ledger operations per `ADR-004`.
- Add a **permanent unique deduplication constraint** `(wallet_id, external_reference_id, type)` on `casino.ledger_entries` to eliminate the 24-hour `idempotency_records` purge trap.
- Specify and enforce the **mid-round self-exclusion settlement rule** (`AC-SE-8`): `WAGER` strictly requires `ACTIVE` status (fail-closed `403`), while server-authenticated `PAYOUT` for an already-accepted `WAGER` is permitted to settle legitimately won credits (or provide an atomic `WAGER_AND_SETTLE` net endpoint for single-call rounds — final design to be locked by Architect in ADR).
- Expose JWKS / RS256 public-key verification endpoint or config for `slot-engine`.

### Slice 1 — MVP Vertical Slice: `slot-engine` Core + Classic 3-Reel Fruit Slot
- **Backend (`casino-games/slot-engine/backend/`):**
  - Spring Boot 4.2.0 walking skeleton + PostgreSQL/Flyway (`game_rounds`, `round_steps` with partial unique active-round index).
  - RS256 JWT verification, Wallet REST client with Resilience4j (timeouts, retries, circuit breaker), durable local saga + asynchronous reconciliation sweeper (halting auto-retry before 24h, e.g. at 20h, with alerting).
  - Immutable JSON math-pack loader + JSON Schema & `provenance` validator + `RngPort` + `Clock` ArchUnit rules.
  - Payline `SlotEvaluator` supporting configurable grid sizes and fixed paylines.
  - Dedicated `./gradlew verifySlotMath` Java Monte Carlo verifier (10M+ seeded spins).
  - First AI Math Discovery + Engineering Ceremony deliverable: **Classic 3-Reel Fruit Slot** (`classic-3reel` v1.0.0, 3×3, 5 fixed paylines).
- **Frontend (`casino-games/slot-engine/frontend/`):**
  - Shared PixiJS `steps[]` script-player shell + unique PixiJS UI for **Classic 3-Reel Fruit Slot**, launched from `casino` Lobby with live balance sync and refresh recovery (`GET .../rounds/latest`).

### Slice 1b — Config-Only Reuse Proof
- Add a **5-Reel Multi-Payline Slot** (e.g., 5×3, 10–20 paylines, Wild/Scatter) via a new math pack + unique PixiJS UI, verifying zero core evaluator rewrites.

### Later Slices (One Slot Type / Ceremony at a Time)
Each slice runs the full **AI Math Discovery → Engineering Ceremony → Implementation → `./gradlew verifySlotMath` → Unique PixiJS UI** loop:
1. **Payline Variants:** Both-Ways Paylines; Expanding-Symbol ("Book of"-style) Free Spins; Bonus Buy (Feature Buy) entry pricing.
2. **Ways & Dynamic Ways:** Fixed Ways (243 / 1,024 / 4,096+) → Variable Reel-Height Dynamic Ways (generic Megaways-style) + Cascades/Tumbles.
3. **Grid & Cluster Pays:** Flood-fill Cluster Pays + Avalanche/Cascading Reels + progressive multipliers + Split-Symbol / Megaclusters-style cell splitting.
4. **Scatter Pays ("Pay Anywhere"):** Count-anywhere symbol evaluation + tumble multipliers.
5. **Bonus State Machines:** Hold & Win / Link & Spin (weighted prize coins + 3-respin reset loop); Fixed Jackpot tiers.
6. **Stateful Interactive Rounds (Activates `AWAITING_ACTION`):** Pick-a-Bonus and Interactive i-Slots (`POST .../rounds/{roundId}/actions`, `GET .../rounds/active`, mid-round self-exclusion/TTL auto-resolver).
7. **Shared Jackpots:** Progressive Jackpots (Standalone, Local, Wide-Area Network) and Must-Drop / Daily Jackpots (`jackpot_pools` table, atomic contribution on `WAGER`, short-locked award/reset on winning step).
8. **Presentation / Config Variants (No New Backend Primitive Required):** 6-Reel / 7-Reel grids, Single-Line, Penny & High-Limit bet-tier configs, stylized 3D-rendered PixiJS skins.

### Explicitly Out of Scope
- **Real-money wagering, payment processors, or regulatory RNG certification** (e.g., GLI-19 lab submission).
- **Crash / Instant-Win Hybrid games:** Real-time multiplier curves and live cash-out timing belong in a separate game service (`casino-games/crash/`), not inside `slot-engine`.
- **Branded / Licensed third-party IP** and **WebXR / VR headsets** (VR/3D headsets are out of scope unless revisited as a separate frontend experiment later).

---

## 7. Risks, Edge Cases & Open Questions

### Known Failure Modes & Mitigations (Validated by Panel)
1. **Crash or timeout between `WAGER` and `PAYOUT`:** Mitigated by never holding DB transactions across HTTP calls, persisting `game_rounds` *before* calling `casino`, deriving deterministic keys (`wager:{roundId}`, `payout:{roundId}`), and running an outbox/sweeper reconciler.
2. **24-hour `casino` idempotency purge (`ADR-002`) causing double-debit/double-credit:** Mitigated on both sides—permanent unique `(wallet_id, external_reference_id, type)` on `casino.ledger_entries` (Slice 0) + `slot-engine` reconciliation cutoff strictly under 24h (alert at 1h, halt auto-retry at 20h for manual inspection).
3. **Rapid clicks or dual-tab concurrent spins:** Mitigated by PostgreSQL partial unique index `UNIQUE (player_id, game_id) WHERE status NOT IN ('SETTLED', 'FAILED')` returning `409 Conflict` before touching `casino`.
4. **Mid-round self-exclusion race (`AC-SE-8`):** Mitigated by failing closed on `WAGER` while allowing settlement `PAYOUT` for an already-accepted wager (Slice 0 ADR), and—when Option B activates later—auto-resolving open interactive rounds server-side if a player excludes mid-bonus.
5. **Silent math drift between research and runtime:** Eliminated by certifying the immutable JSON math pack directly through `slot-engine`'s production Java `SlotEvaluator` via `./gradlew verifySlotMath`, stamping `mathVersion` + SHA-256 `mathHash` onto every `game_rounds` row.
6. **Progressive jackpot lock contention (later slice):** Mitigated by never locking jackpot rows across player think-time; contribute atomically on `WAGER` and award/reset via a single short row lock at the winning step.
7. **Open-source license / trademark contamination:** Mitigated by mandatory `provenance` JSON block validated in `./gradlew check` and audited at every Engineering Ceremony.

### Open Questions for Next Stage (Architect / BA / API Designer)
1. **Service-to-service auth for `slot-engine` → `casino` Wallet calls:** Should `slot-engine` forward the player's RS256 Bearer JWT alongside a service credential / mTLS / signed internal header so `casino` can distinguish player-initiated deposits/withdrawals from trusted game-engine `WAGER`/`PAYOUT` calls (especially for mid-round `PAYOUT` after self-exclusion)?
2. **Two-call (`WAGER` + `PAYOUT`) vs. single atomic `WAGER_AND_SETTLE`:** For atomic Option A rounds, should `casino` expose `WAGER` and `PAYOUT` separately (uniform across all games, including future multi-step/table games) or also offer a combined net endpoint?
3. **Math Discovery Agent / Skill formalization:** Should we create a reusable project workflow or skill doc (e.g., `casino-games/slot-engine/math-ceremony-workflow.md`) capturing the exact GitHub search templates, PAR sheet structure, JSON schema, and Ceremony sign-off checklist?
4. **Lobby ↔ PixiJS hosting/routing:** Should PixiJS game UIs mount inside the `casino` React SPA route (e.g., `/games/slots/:gameId`) or run as a separately served frontend app linked from the Lobby?

---

## 8. Handoff Notes

1. **→ Project Coordinator (`project-coordinator`) & Task Coordinator (`task-coordinator`) — TOP PRIORITY:**
   - Schedule **Slice 0 (`casino` Wallet `WAGER`/`PAYOUT` contract & hardening)** as **Priority #1** on the task board before any `slot-engine` implementation begins.
   - Note the roadmap update: `slot-engine` supersedes `hi-low` as the first game integrating with `casino`'s Wallet.
2. **→ Architect (`agents/02-design/architect.md`):**
   - Draft the Wallet ↔ Game Integration ADR (resolving Open Questions #1 and #2: service auth, permanent ledger dedup, mid-round `PAYOUT` semantics) for Slice 0.
   - Draft `casino-games/slot-engine/architecture.md` (package layout, `game_rounds` / `round_steps` schema, saga/sweeper design, `SlotEvaluator` plugin boundary, `RngPort`, JSON math-pack schema + `provenance`, and `./gradlew verifySlotMath` Gradle task).
3. **→ Business Analyst (`agents/01-discovery/business-analyst.md`):**
   - Author formal SDD specifications (Given-When-Then) for Slice 0 (Wallet `WAGER`/`PAYOUT`) and Slice 1 (`slot-engine` core + Classic 3-Reel vertical slice).
4. **→ API Designer (`agents/02-design/api-designer.md`):**
   - Extend `casino/openapi-phase-1.yaml` (or author Phase 2 Wallet Game Contract OpenAPI) for `WAGER`/`PAYOUT` and author `casino-games/slot-engine/openapi.yaml` (`GET /config`, `POST /rounds`, `GET /rounds/latest`, forward-compatible `steps[]` envelope).
5. **→ Product Designer (`agents/02-design/product-designer.md`):**
   - Define the PixiJS UI specification, accessibility/keyboard controls, animation timing, and design tokens for the Classic 3-Reel Fruit Slot once Slice 1 requirements are signed off.
