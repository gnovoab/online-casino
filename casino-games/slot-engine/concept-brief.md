# Application Concept Brief — `casino-games/slot-engine`

**Status:** Validated & Panel-Hardened (Ready for Code Owner Final Sign-Off → BA Handoff)  
**Author Role:** Idea Validator (`agents/01-discovery/idea-validator.md`)  
**Advisory Panel Consulted:** Architect, Principal Developer, Enterprise Reviewer  
**Pre-BA Review Incorporated:** Architect & Principal Developer (C1–C5, H1–H4, `ADR-006` alignment, `Math Models/4/` analysis)  
**Date:** 2026-12-16  
**Umbrella Project:** `projects/online-casino/` (see root [`concept-brief.md`](../../concept-brief.md))  
**Aligned Contract:** Accepted [`casino/adr-006-wallet-game-contract.md`](../../casino/adr-006-wallet-game-contract.md) (+ small Slice 0 read-only ledger lookup addendum)  
**Next Handoff:** Small Slice 0 addendum (`GET /v1/internal/wallets/{playerId}/ledger-entries`) & Slice 0 implementation, followed by Business Analyst (`agents/01-discovery/business-analyst.md`) authoring Slice 1 SDD requirements (`slot-engine` core + `classic-3reel` + Lobby `launchPath`).

---

## 1. Problem & Goal

The `online-casino` core platform (`casino/`: Player registration, RS256 auth, compliance/self-exclusion, play-money Wallet, and Lobby) is built, but the casino has **no playable games yet** (`hi-low` and `blackjack` have not been implemented yet).

We want to build **`casino-games/slot-engine`**, which delivers two connected capabilities:

1. **Product — Reusable Multi-Mechanic Backend Slot Engine + Unique PixiJS Game UIs:**
   - A single Java 21 / Spring Boot backend engine (`slot-engine`), backed by its own dedicated PostgreSQL database (`slot_engine`), capable of powering a growing catalog of distinct slot games.
   - Each slot game has its own **unique PixiJS visual UI**, mounted inside `casino/frontend` (`/games/slots/:gameId`), sending bets to `/v1/slots/{gameId}/...` and animating the server-authoritative outcome script returned by the backend.
   - `slot-engine` will be the **first game service** integrating with `casino`'s shared play-money Wallet (`ADR-006` `WAGER` / `PAYOUT` contract).

2. **Process — Repeatable, Slot-Type-by-Slot-Type AI Math Discovery & Engineering Ceremony:**
   - Instead of building all slot mechanics in one massive batch, mechanics are delivered **one slot type at a time**.
   - Before writing code for any new slot type, an **AI + Human Math Discovery** step researches open-source slot math models, PAR-sheet references, and simulation repositories strictly as **structural references** to design an original, clean-room declarative **Game Descriptor + Immutable Versioned Math Pack** and PAR sheet.
   - Once the math model is verified via exact combinatorial proof (where feasible) and deterministic Java Monte Carlo simulation, an **Engineering Ceremony** (**Architect + Backend Developer + Principal Developer**) reviews the math specification and decides how to cleanly integrate that mechanic into `slot-engine` without degrading modularity or safety.

**Definition of Success:**
- Slice 0 (`ADR-006` + small read-only ledger lookup addendum) hardens and exposes `casino`'s Wallet `WAGER`/`PAYOUT` contract safely for all game services.
- Slice 1 proves the entire end-to-end loop—Math Discovery → Exact/Java Monte Carlo Verification → Engineering Ceremony → `slot-engine` → Wallet Settlement → unique PixiJS UI launched from the Lobby via `launchPath`—using **`classic-3reel`** (Classic 3-Reel Fruit Slot).
- Adding a second payline game (e.g., 5-Reel Multi-Payline) requires **only a new Game Descriptor + Math Pack + PixiJS skin**, with zero evaluator rewrites, while genuinely new backend mechanics (Ways/Dynamic Ways, Cluster/Cascades, Scatter Pays, Bonus Modes, Jackpots) plug cleanly into the engine one ceremony at a time.

---

## 2. Target User & Context

- **Players:** Web browser users playing strictly **for-fun, play-money (`PLAY` credits)** slot games launched from the `casino` Lobby.
- **Builders / Maintainers:** Single human owner collaborating with the AI specialist agent roster (`AGENTS.md`) to practice enterprise-grade agentic software development (SDD/ODD, ADRs, static analysis, concurrency hardening, mutation testing, and formal architectural ceremonies).
- **Environment:** Local Docker Compose + dedicated PostgreSQL databases (`casino` and `slot_engine`) + Spring Boot 4.2.0 + TypeScript/React (`casino/frontend`) + TypeScript/PixiJS (`casino-games/slot-engine/frontend/`), following all `online-casino` and root `AGENTS.md` quality gates.

---

## 3. End-to-End Journeys

### 3A. Player Gameplay Journey (Runtime)

1. **Launch from Lobby:** Logged-in `ACTIVE` player selects a slot game (e.g., `classic-3reel`) from `casino` Lobby using the game's optional nullable `launchPath` (`"/games/slots/classic-3reel"`; `null` when `COMING_SOON`). The SPA lazy-loads the PixiJS game route inside `casino/frontend`, sharing the single `ADR-005` in-memory RS256 Bearer JWT, `navigator.locks` zero-grace refresh coordinator, and `BroadcastChannel` session sync.
2. **Load Game, Balance & Recover State:**
   - React fetches authoritative initial/refreshed balance directly from `casino`'s `GET /v1/wallets/me` (never proxied through `slot-engine`).
   - React fetches game config/paytable (`GET /v1/slots/{gameId}/config`) and calls `GET /v1/slots/{gameId}/rounds/latest` to recover any interrupted or last round (snapping PixiJS to the final grid and showing a pending-settlement banner if `PAYOUT_PENDING`, without re-animating already-acknowledged rounds).
3. **Place Bet / Spin:** Player chooses a bet amount (from integer coin values within game min/max limits) and clicks **Spin**. React generates a client `Idempotency-Key` and calls `POST /v1/slots/{gameId}/rounds`.
4. **Auth, Client Idempotency & Active-Round Guard (`slot-engine`):**
   - Verifies the player's RS256 JWT statelessly (`15m` TTL) using `casino`'s cached `GET /.well-known/jwks.json` (in-memory cache honoring `ETag`/`max-age=300`, `120 req/min` per IP on `casino`, bounded unknown-`kid` refresh `<= 1/30s`, fail-closed `503`). Because JWT verification is stateless, `casino` `WAGER` and `GET /v1/wallets/me` remain the real-time fail-closed self-exclusion authorities.
   - Performs **client idempotency lookup before active-round conflict** against `game_rounds` (`UNIQUE (player_id, game_id, client_idempotency_key)` with `request_hash = SHA-256(gameId, betAmount, future bet-mode options)`):
     - Existing key + mismatched `request_hash` → `409 IDEMPOTENCY_KEY_CONFLICT`.
     - Existing key + matching `request_hash` + `SETTLED`/`PAYOUT_PENDING` → `200 OK` replay of the persisted round (zero re-spin, zero re-debit).
     - Existing key + matching `request_hash` + in-flight (`INITIATED`/`WAGER_UNKNOWN`) → `202 Accepted` or `409 ROUND_IN_PROGRESS` with `roundId` + `Retry-After` so the client polls `GET /v1/slots/{gameId}/rounds/{roundId}` without minting a new key.
     - Existing key + matching `request_hash` + `FAILED` → replays the persisted failure (client must mint a new key for a new spin intent).
     - New key colliding with an active round on the positive-allowlist partial unique index `UNIQUE (player_id, game_id) WHERE status IN ('INITIATED', 'WAGER_UNKNOWN', 'PAYOUT_PENDING')` → `409 ACTIVE_ROUND_IN_PROGRESS`.
   - Persists a durable `game_rounds` row (`status = INITIATED`) **before** any remote HTTP call (never holding a DB transaction open across HTTP).
5. **Wallet Debit (`slot-engine` → `casino`):** Calls `POST /v1/internal/wallets/{playerId}/wagers` authenticated with `slot-engine`'s per-service RS256 Service JWT (`aud=casino-wallet-internal`, `iss=sub=slot-engine`, required `kid`, 60s recommended / 300s hard cap, UUID `jti`; player JWTs are **never** forwarded) and deterministic `Idempotency-Key: wager:{roundId}` (`wallet-wager` Resilience4j instance, `3s` read timeout, honoring `429 Retry-After`).
   - Explicit `403 SELF_EXCLUDED` (React clears in-memory session and broadcasts `SELF_EXCLUDED`), `422 INSUFFICIENT_FUNDS`, `400`, or exhausted `503` → marks round `FAILED` and returns error to UI.
   - Ambiguous read timeout / mid-response reset → transitions round to `WAGER_UNKNOWN`; the reconciliation sweeper probes `casino` read-only via `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER` before deciding whether to resolve/settle or mark `FAILED` (eliminating surprise late debits after a crashed failed wager).
6. **Single-Commit Server-Authoritative Resolution (`slot-engine`):**
   - Loads the immutable versioned math pack (`mathVersion`, SHA-256 `mathHash`) and evaluates the spin purely in memory using exact `long` minor units, injected `RngPort` (`SecureRandom` in prod), and injected `Clock`.
   - Collapses `WAGER` confirmation (`balanceAfterWager`), RNG evaluation, ordered `steps[]` (`JSONB` column on `game_rounds` in Slice 1), `totalWin`, `mathVersion`/`mathHash`, and transition to `PAYOUT_PENDING` (if `totalWin > 0`) or `SETTLED` (if `totalWin == 0`) into **one guarded atomic DB commit** (`WHERE id = :id AND status IN ('INITIATED', 'WAGER_UNKNOWN')`).
   - Once committed, **no retry or sweeper path may ever re-invoke `RngPort`**.
7. **Wallet Credit (`slot-engine` → `casino`):**
   - Zero-win rounds skip `/payouts` completely (`status = SETTLED`, `balanceAfterPayout = balanceAfterWager`).
   - If `totalWin > 0`, calls `POST /v1/internal/wallets/{playerId}/payouts` with deterministic `Idempotency-Key: payout:{roundId}` (`wallet-payout` Resilience4j instance, `6s` read timeout > `casino`'s `5s` `lock_timeout`, honoring `429 Retry-After`). Mid-round `SELF_EXCLUDED` payouts succeed within `casino`'s 48h window from `wager.createdAt` (`422 PAYOUT_WINDOW_EXPIRED` thereafter).
   - On success, marks round `SETTLED` and records `balanceAfterPayout`. On transient failure, returns the committed `PAYOUT_PENDING` round (`balanceAfterPayout = null` — never fabricating an uncredited balance); the client performs bounded polling on `GET /v1/slots/{gameId}/rounds/{roundId}` while the multi-replica sweeper reconciles asynchronously.
8. **Animate in PixiJS (Typed React ↔ PixiJS Bridge):**
   - React owns auth, `Idempotency-Key` lifecycle, API calls, and authoritative balance, communicating with PixiJS through a strict typed bridge (`mount`, `sendCommand`, `onEvent`, `destroy`).
   - PixiJS acts as a **stateless event-script player** for `steps[]` (`SPIN_LAND` → `PAYLINE_WIN` → future `CASCADE` / `BONUS_TRIGGER` / `JACKPOT_WIN`), handles `webglcontextlost` by snapping to canonical React state, and tears down immediately on unmount or `BroadcastChannel` `LOGOUT` / `SELF_EXCLUDED`.
9. **Future Interactive Extension (Slice 6 Only):** For true player-choice mechanics (Free-Spins Exchange, Volatility Picker, Multi-Stage Pick-a-Bonus, Interactive i-Slots), `AWAITING_ACTION` is added to the Java enum and active-round allowlist index, along with a child action table and `POST /v1/slots/{gameId}/rounds/{roundId}/actions` (idempotent on `actionSeq`), plus deterministic `COLLECT`/default auto-resolve on TTL expiry or mid-round self-exclusion.

### 3B. Repeatable Mechanic Onboarding Workflow (Build-Time)

Executed **one slot type at a time**, guided by a concise, lightweight `casino-games/slot-engine/math-ceremony-checklist.md` (refined after Slice 1's first run):

1. **Step 1 — AI + Human Math Discovery:**
   - Select the next target mechanic from the roadmap.
   - Research open-source math models, PAR-sheet references (**`http://easy.vegas/games/slots/par-sheets`**, Harrigan & Dixon academic PAR-sheet papers), GitHub simulation repositories (using targeted queries such as `"reelstrips" "ways" slot math OR rtp`, `"cluster pays" OR "avalanche" slot simulator`, `"hold and win" OR "respin" slot rtp simulator`, `"progressive jackpot" contribution rtp math slot`), and the internal **`projects/docu/Math Models/` (v4 JSON catalog)** for post-MVP mechanic structure—strictly as **structural references** (never copying legacy files, typos/homoglyphs, or commercial names verbatim).
   - Author an **original, clean-room** PAR sheet (`docs/math/<mathModelId>-<semver>.md`) and two-artifact JSON config: **Game Descriptor** (`src/main/resources/slots/games/<gameId>.json`) + **Immutable Versioned Math Pack** (`src/main/resources/slots/math/<mathModelId>/<semver>.json`) with a mandatory `provenance` block (`referenceUrls`, `license`, `originality`).
   - *(Optional)* Use throwaway Python scratchpad scripts during exploration to tune strip weights/volatility—**never** committed as build or certification truth.
2. **Step 2 — Engineering Ceremony (Human-in-the-Loop Gate):**
   - Convene **Architect + Backend Developer + Principal Developer** (with **Enterprise Reviewer** audit at milestone gates) to review the PAR sheet, JSON schema extensions, `provenance` hygiene, finite execution caps, state-machine/locking impacts, and Wallet/Jackpot concurrency effects.
   - Output: Signed-off implementation decision (ADR update if needed) defining how the mechanic plugs into `slot-engine` (`SlotEvaluator` / `StepEvent` / discriminated `features[]`).
3. **Step 3 — Implementation & Exact / Java Monte Carlo Verification:**
   - Implement the mechanic in `slot-engine`, run fast `./gradlew check` (strict JSON schema + cross-reference validator, golden-spin tests, ArchUnit, JaCoCo, Pitest, fast seeded smoke run), and run `./gradlew verifySlotMath` against the **exact production Java evaluator**.
   - For small state spaces like `classic-3reel` (e.g., \(32^3\)), run **100% exact combinatorial RTP proof + 10M-spin deterministic sharded Monte Carlo** (`SplittableGenerator.split()` in fixed shards, ordered reduction, recording `{ mathVersion, mathHash, seed, spinCount, shardCount, rtp, stdDev, hitFreq, maxObservedWin, ci95 }`), scaling to 100M spins for high-volatility / jackpot slices. For multi-mode bet options or Option B player choices, certify **every** bet mode and choice branch separately.
   - Commit the checksummed math verification report alongside the PAR sheet; startup and `./gradlew check` verify `mathHash` parity.
4. **Step 4 — Unique PixiJS Game UI & Lobby Registration:**
   - Design (`product-designer`) and build (`frontend-developer`) the game's unique PixiJS UI consuming the `steps[]` contract under `casino-games/slot-engine/frontend/`, mount it via `/games/slots/:gameId`, and activate its `gameId` + `launchPath` in `casino`'s Lobby catalog and `allowedGameIds`.

---

## 4. Feasibility, Constraints & Non-Negotiables

- **Strictly Play-Money:** `PLAY` credits only. No real money, payment rails, or gambling license claims.
- **Server-Authoritative Outcomes:** All RNG, reel stops, cascades, bonus triggers, and jackpot awards execute exclusively on the Java backend. PixiJS never computes wins or holds RNG state.
- **Compliance is Fail-Closed:** `casino` `WAGER` and `GET /v1/wallets/me` are the real-time fail-closed self-exclusion authorities (`403` on exclusion, `503` on unavailability). Never log raw PII, passwords, or tokens.
- **Dedicated Database Isolation:** `slot-engine` owns its own PostgreSQL database (`slot_engine`), dedicated least-privilege runtime DB user (`ADR-006 TM-L4`), and independent Flyway migrations—never sharing tables or credentials with `casino`.
- **Two-Artifact JSON & Exact Integer Math Kernel:**
  - **Game Descriptor (`slots/games/<gameId>.json`):** Binds Lobby `gameId` (`^[a-z0-9][a-z0-9-]{0,63}$`) → `mathModelRef` (`mathModelId`, `activeVersion`), exact integer betting config (`coinValuesMinorUnits: long[]`, `defaultCoinValueMinorUnits`, `maxWinMultiplier` satisfying `minBet >= 0.01`, `maxBet <= maxWagerAmount`, `maxBet * maxWinMultiplier <= maxPayoutAmount`), and UI-only `presentation` hints (`stripPreviewPadding`, etc. — outside the SHA-256-hashed math pack and never consuming outcome `RngPort` calls).
  - **Immutable Versioned Math Pack (`slots/math/<mathModelId>/<semver>.json`):** SHA-256 hashed (`mathHash` stamped on every `game_rounds` row), containing: `schemaVersion: 1`, `mathModelId`, `version`, `mechanicType`, `targetRtpBps` (integer basis points, e.g., `9600`), mandatory `provenance`, `board` (`defaultReelHeights[]`, optional `modeReelHeights`), explicit ASCII `symbols[]` registry (`^[A-Z0-9_]{1,24}$`) with typed roles (`REGULAR`, `WILD`, `SCATTER`, future `MYSTERY`, `CASH_TAG`, `COLLECTOR`), `evaluation` (`mode`, `costInCredits: int > 0`, `paylines[]`), integer `paytable[]` (`payInCredits: long > 0`), mode-scoped `reelSets[]` (with future `extendsReelSetId`/`reelOverrides`), weight-only `weightedTables` (positive integer `weight: long > 0` only — no manual `rangeWidth`/`rangeCeiling`), additive discriminated `features[]` (Java 21 `sealed interface` + `@JsonTypeInfo`, `FAIL_ON_UNKNOWN_PROPERTIES = true`, strict Jackson coercion disabled — zero untyped trigger maps or stringified ints), and finite execution caps (`maxFeatureSpins`, `maxRespins`, `maxStepsPerRound`, `maxWinCapInCredits`).
  - **Zero-Spring Pure Java Math Kernel:** Uses exact `long` minor units (`1 PLAY = 100`, `totalBetMinorUnits = coinValueMinorUnits * costInCredits`, zero JSON floats for money/paytables, `Math.addExact`/`Math.multiplyExact` overflow checks), converting to/from `BigDecimal(scale = 2)` strictly at REST/DB boundaries.
  - **Unbiased RNG & Fail-Fast Validation:** Unbiased `RngPort.nextInt(int bound)` (ArchUnit forbids `Math.random()`, `new Random()`, `ThreadLocalRandom`, and modulo reduction). Fail-fast structural + cross-reference validator runs in **both `./gradlew check` and service startup**: ASCII symbol registry + closed symbol universe across reels/paytable/features, non-empty reels (`length >= visibleRows`), valid & non-duplicate payline coordinates, finite execution caps, `ADR-006` wager/payout ceiling compliance, and loaded `mathHash` parity with the committed verification report.
- **IP, Trademark & Open-Source Provenance Hygiene:**
  - Never use trademarked commercial names (e.g., "Megaways™", third-party branded IPs) in code, APIs, or UI—use generic mechanic names (*Dynamic Ways*, *Expanding Book*, *Cascading Cluster*).
  - Never copy commercial PAR sheets, unknown-license/copyleft tables, or internal `projects/docu/Math Models/` (v4) legacy JSONs verbatim (which contain legacy typos/homoglyphs/commercial names). Every math pack must pass clean-room renaming, `provenance` validation, Engineering Ceremony review, and `./gradlew verifySlotMath`.
- **Frontend Security & Accessibility (`ADR-005` + WCAG 2.2 AA):**
  - Mandatory Slice 1 verification of **strict CSP (`no unsafe-eval`, `no unsafe-inline`)** for PixiJS shader compilation.
  - WCAG 2.2 AA accessibility: `aria-live` spin/win/balance announcements, full keyboard controls, and `prefers-reduced-motion` support.
- **Workspace Tech Stack & Quality Gates (`AGENTS.md`):**
  - Backend: Java 21 (`--release 21`), Spring Boot 4.2.0, Gradle 9.9.3 (`./gradlew`), PostgreSQL + Flyway, Testcontainers, OpenAPI 3.1, base package `com.gnovoab.casino.slot.*`.
  - Backend gates: `./gradlew check` (Spotless, Error Prone, NullAway, ArchUnit, JaCoCo ≥ 85% line / 80% branch, JSON math + provenance + cross-reference validation, deterministic golden spins, fast smoke simulation) + `./gradlew pitest` (≥ 80% mutation score) + dedicated cacheable `./gradlew verifySlotMath`.
  - Frontend gates: TypeScript + React/PixiJS with `npm run check` (OpenAPI drift check, Prettier, ESLint `--max-warnings=0`, `tsc --noEmit`, Vitest ≥ 80% coverage, Vite production build).
- **Platform Integration Anchors (`casino/architecture-phase-1.md` & `casino/adr-006-wallet-game-contract.md`):**
  - `ADR-002`: `players` → `wallets` lock order + 24h `idempotency_records`.
  - `ADR-003` & `ADR-005`: Stateless RS256 player JWT via `GET /.well-known/jwks.json`; single in-memory SPA JWT + `navigator.locks` refresh + `BroadcastChannel` sync.
  - `ADR-004` & `ADR-006`: Per-service RS256 Service JWTs on `/v1/internal/**`, two write primitives (`WAGER` / `PAYOUT`) + read-only `WAGER` lookup, permanent ledger dedup, 48h `SELF_EXCLUDED` payout window, separate `wallet-wager` (`3s`) and `wallet-payout` (`6s`) Resilience4j clients.

---

## 5. Key Decisions & Trade-Offs

| Decision | Choice | Alternatives Rejected | Rationale |
| --- | --- | --- | --- |
| **Phase Order / First Priority** | **Slice 0 (`casino` Wallet `WAGER`/`PAYOUT` contract + read-only lookup addendum)** prioritized first, ahead of `hi-low`/`blackjack` | Building `slot-engine` against a mocked wallet first | `slot-engine` is the first game integrating with `casino`; hardening the real `ADR-006` contract prevents rework for all future games. |
| **Service-to-Service Auth (`ADR-006` D1 — Closed Q#1)** | **Per-service RS256 Service JWTs** (`aud=casino-wallet-internal`, `iss=sub=slot-engine`, required `kid`, 60s/300s cap, UUID `jti`) on isolated `@Order(1)` `SecurityFilterChain` + pre-DB exact mutually-exclusive `allowedGameIds`; never forward player JWTs | Forwarding player JWTs; static API keys; mTLS-only locally | Works for async sweeper retries after player token expiry and mid-round self-exclusion, eliminates shared symmetric secrets, and bounds blast radius per game. |
| **Wallet Primitives (`ADR-006` D3 + C2 Addendum — Closed Q#2)** | **Two uniform write primitives** (`POST .../wagers`, `POST .../payouts`; zero-win skips `/payouts`) **plus** read-only `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER` | Combined `WAGER_AND_SETTLE` net endpoint; blind `WAGER` retries on `WAGER_UNKNOWN` | Uniform across all game types, enforces compliance before RNG, and lets the sweeper reconcile `WAGER_UNKNOWN` read-only without risking surprise late debits after a crashed failed wager. |
| **Frontend Hosting, Routing & API Prefix (Closed Q#4)** | Mount PixiJS UIs inside `casino/frontend` as a **lazy-loaded route (`/games/slots/:gameId`)** importing isolated modules from `casino-games/slot-engine/frontend/`; scope `slot-engine` public APIs under **`/v1/slots/{gameId}/...`**; add nullable **`launchPath`** to Lobby `GameCatalogItem` | Cross-origin standalone PixiJS app; unscoped `/v1/games/...` prefix | Preserves `ADR-005` single in-memory JWT, `navigator.locks` refresh, and `BroadcastChannel` sync without cross-origin auth hacks; `/v1/slots/` routes cleanly alongside future `hi-low`/`blackjack`/`roulette`/`virtual-sports` services. |
| **Round Execution, Saga & State Machine (C1–C3)** | **Staged Hybrid** with states `INITIATED → WAGER_UNKNOWN → PAYOUT_PENDING → SETTLED \| FAILED \| RECONCILIATION_REQUIRED` (`AWAITING_ACTION` deferred from Java enum until Slice 6); positive-allowlist active-round index; persisted `client_idempotency_key` + `request_hash`; single-commit RNG immutability (`steps` JSONB in Slice 1) | Pure Option A; Pure Option B in Slice 1; negative-exclusion active index (`NOT IN ('SETTLED','FAILED')`); multi-commit RNG | Zero dead enum branches for JaCoCo/Pitest, prevents `RECONCILIATION_REQUIRED` from permanently bricking a player, guarantees idempotent client retries without re-spin/re-debit, and ensures `RngPort` is never re-invoked on retries. |
| **Two-Artifact Math Config & Verification (C4, H1, H3)** | **Game Descriptor** (`slots/games/<gameId>.json`) + **Immutable SHA-256 Math Pack** (`slots/math/<mathModelId>/<semver>.json`), exact `long` minor-unit pure Java kernel, verified via **exact combinatorial proof (small state spaces) + deterministic sharded Java Monte Carlo** (`./gradlew verifySlotMath`) | Single monolithic config file; float/BigDecimal math in hot loop; Python certification runtime | Decouples Lobby skins/bet tiers/UI hints from immutable certified math, guarantees zero float rounding drift and 100% parity with production Java, and keeps `./gradlew check` fast. |
| **Math Ceremony Artifact (Closed Q#3)** | Lightweight **`casino-games/slot-engine/math-ceremony-checklist.md`** refined after Slice 1's first run | Heavyweight upfront workflow specification | Captures the exact search/provenance/ceremony gates immediately without over-engineering before the first real run. |
| **Slice 1 Canonical Starter Slot** | **`classic-3reel`** (Classic 3-Reel Fruit Slot, 3×3, 5 fixed paylines — replacing Phase 1 `COMING_SOON` placeholder `slot-classic` in `LobbyService` on activation), followed by 5-Reel Multi-Payline | Starting with Dynamic Ways or Cluster+Cascades | Matches `ADR-006` & `openapi-internal-wallet.yaml`, enables 100% exact combinatorial RTP proof, and focuses Slice 1 on proving the full saga, verification pipeline, and React↔PixiJS bridge. |

---

## 6. MVP Scope vs. Later

### Priority 1 — Slice 0: `casino` Wallet `WAGER`/`PAYOUT` Contract & Hardening (Prerequisite — Accepted `ADR-006`)
- Implement `ADR-006` (`S0-A`, `S0-B`, `S0-C`): Flyway `V3` permanent ledger dedup, `GET /.well-known/jwks.json`, dual-chain RS256 Service JWT auth with pre-DB exact mutually-exclusive `allowedGameIds`, `POST /v1/internal/wallets/{playerId}/wagers` and `/payouts`, tiered bounds, 48h `SELF_EXCLUDED` payout window, and split `openapi-internal-wallet.yaml`.
- **Small Slice 0 Addendum (C2):** Add read-only `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER` (under the same `@Order(1)` `ROLE_GAME_SERVICE` chain and `allowedGameIds` guard) so `slot-engine`'s sweeper reconciles `WAGER_UNKNOWN` read-only before retrying.

### Slice 1 — MVP Vertical Slice: `slot-engine` Core + `classic-3reel`
- **Backend (`casino-games/slot-engine/backend/`):**
  - Spring Boot 4.2.0 walking skeleton + dedicated `slot_engine` PostgreSQL DB, least-privilege runtime DB user, and Flyway (`game_rounds` with `steps` JSONB, `client_idempotency_key` + `request_hash` unique constraint, positive-allowlist active-round partial unique index, and sweeper lease columns `locked_until` / `next_retry_at`).
  - Public REST APIs under `/v1/slots/{gameId}/...` (`/config`, `/rounds`, `/rounds/{roundId}`, `/rounds/latest`) with explicit `balanceAfterWager` and nullable `balanceAfterPayout`.
  - Stateless RS256 player JWT verification via cached `GET /.well-known/jwks.json` (`<= 1/30s` unknown-`kid` refresh, fail-closed `503`).
  - Outbound Wallet REST client with per-service RS256 Service JWTs, separate `wallet-wager` (`3s`) and `wallet-payout` (`6s`) Resilience4j instances, single-commit RNG resolution, and multi-replica leased sweeper (`FOR UPDATE SKIP LOCKED`, bounded bulkhead/batch, alert at 1h, halt at 20h → `RECONCILIATION_REQUIRED`).
  - Pure Java exact `long` minor-unit math kernel, two-artifact JSON loader (`slots/games/<gameId>.json` + `slots/math/<mathModelId>/<semver>.json`), strict Jackson coercion/unknown-property guards, fail-fast cross-reference + `provenance` + `mathHash` validator (startup + `./gradlew check`), and unbiased `RngPort` + `Clock` ArchUnit rules.
  - Dedicated `./gradlew verifySlotMath` runner (exact combinatorial proof + 10M-spin deterministic sharded Monte Carlo).
  - First Math Discovery + Engineering Ceremony deliverable: **`classic-3reel`** v1.0.0 (3×3, 5 fixed paylines) + `casino-games/slot-engine/math-ceremony-checklist.md`.
- **`casino` Lobby Activation:** Replace `slot-classic` `COMING_SOON` placeholder with `classic-3reel` and expose nullable `launchPath` (`"/games/slots/classic-3reel"`) on `GameCatalogItem`.
- **Frontend (`casino/frontend` route + `casino-games/slot-engine/frontend/`):**
  - Lazy-loaded `/games/slots/:gameId` route in `casino/frontend` with typed React ↔ PixiJS bridge (`mount`, `sendCommand`, `onEvent`, `destroy`), direct `GET /v1/wallets/me` balance sync, bounded `PAYOUT_PENDING` polling, clean `/rounds/latest` recovery, `webglcontextlost` recovery, `BroadcastChannel` `LOGOUT`/`SELF_EXCLUDED` teardown, strict CSP verification (`no unsafe-eval`, `no unsafe-inline`), and WCAG 2.2 AA accessibility.
  - Unique PixiJS UI for **`classic-3reel`**.

### Slice 1b — Config-Only Reuse Proof
- Add a **5-Reel Multi-Payline Slot** (e.g., 5×3, 10–20 paylines, Wild/Scatter) via a new Game Descriptor + Math Pack + unique PixiJS UI, verifying zero core evaluator rewrites.

### Later Slices (One Slot Type / Ceremony at a Time)
Each slice runs the full **AI Math Discovery → Engineering Ceremony → Implementation → `./gradlew verifySlotMath` → Unique PixiJS UI** loop (informed structurally by `http://easy.vegas/games/slots/par-sheets`, academic/GitHub references, and clean-room analysis of `projects/docu/Math Models/4/`):
1. **Payline & Reel-Modifier Variants:** Both-Ways Paylines; Expanding-Symbol ("Book of"-style) Free Spins; **Mystery Stacks**; **Random Wild Overlays**; **Variable Active Lines / Extra Bet** (included in `request_hash`, each bet mode certified separately); Bonus Buy entry pricing.
2. **Ways, Dynamic Ways & Asymmetric Grids:** Fixed Ways (243 / 1,024 / 4,096+) → **Asymmetric/Expanding Grids** (e.g., `2-3-4-4-3-2 → 4-4-4-4-4-4`) and Variable Reel-Height Dynamic Ways + Cascades/Tumbles.
3. **Grid & Cluster Pays:** Flood-fill Cluster Pays + Avalanche/Cascading Reels + progressive multipliers + Split-Symbol cell splitting.
4. **Scatter Pays ("Pay Anywhere"):** Count-anywhere symbol evaluation + tumble multipliers.
5. **Bonus State Machines:** Hold & Win / Link & Spin (weighted prize coins + 3-respin reset loop); **Sticky Wild Respins**; **Cash-Tag Collectors**; Fixed Jackpot tiers.
6. **Stateful Interactive Rounds (Activates `AWAITING_ACTION` + Child Action Table):** **Interactive Feature Choices** (Free-Spins Exchange, Volatility Picker, Multi-Stage Pick-a-Bonus, Interactive i-Slots) via `POST /v1/slots/{gameId}/rounds/{roundId}/actions` with deterministic `COLLECT`/default auto-resolve on TTL expiry or mid-round self-exclusion (every choice branch certified separately).
7. **Shared Jackpots:** Progressive Jackpots (Standalone, Local, Wide-Area Network) and Must-Drop / Daily Jackpots (`jackpot_pools` table, atomic contribution on `WAGER`, short-locked award/reset on winning step; 100M-spin certification).
8. **Presentation / Config Variants (No New Backend Primitive Required):** 6-Reel / 7-Reel grids, Single-Line, Penny & High-Limit bet-tier descriptors, stylized 3D-rendered PixiJS skins.

### Explicitly Out of Scope
- **Real-money wagering, payment processors, or regulatory RNG certification** (e.g., GLI-19 lab submission).
- **Cross-spin persistent player state** (collection meters or persistent wilds carried across separate paid spins) is out of scope for Slices 1–6 (zero v4 reference models require it; any future persistent meter requires a dedicated ADR covering per-bet-level locking and self-exclusion forfeiture rules).
- **Crash / Instant-Win Hybrid games:** Real-time multiplier curves and live cash-out timing belong in a separate game service (`casino-games/crash/`), not inside `slot-engine`.
- **Branded / Licensed third-party IP** and **WebXR / VR headsets**.

---

## 7. Risks, Edge Cases & Open Questions

### Known Failure Modes & Mitigations (Panel-Hardened)
1. **Ambiguous timeout or crash during `WAGER` (`WAGER_UNKNOWN`) causing surprise late debits:** Mitigated by never holding DB transactions across HTTP, persisting `INITIATED` first, and having the leased sweeper probe `casino` read-only via `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER` before deciding whether to resolve/settle or mark `FAILED`.
2. **RNG re-roll on retry or multi-replica sweeper collision:** Mitigated by collapsing `WAGER` confirmation + pure in-memory RNG evaluation + `steps` JSONB + transition to `PAYOUT_PENDING`/`SETTLED` into one guarded atomic DB commit (`WHERE id = :id AND status IN ('INITIATED', 'WAGER_UNKNOWN')`), and leasing sweeper rows via `SELECT ... FOR UPDATE SKIP LOCKED` + `locked_until` committed before any HTTP call (with bounded sweeper bulkhead/batch).
3. **24-hour `casino` idempotency purge (`ADR-002`) & player bricking on 20h ops halt:** Mitigated by permanent `UNIQUE (wallet_id, external_reference_id, type)` on `casino.ledger_entries` (`ADR-006`), `slot-engine` alerting at 1h and halting auto-retry at 20h (`RECONCILIATION_REQUIRED`), and a positive-allowlist active-round index excluding `RECONCILIATION_REQUIRED` so a stuck round never permanently locks a player out of the game.
4. **Rapid double-clicks, client retries, or dual-tab concurrent spins:** Mitigated by lookup-before-conflict on persisted `(player_id, game_id, client_idempotency_key)` + `request_hash` (replaying settled/pending rounds cleanly, returning `202`/`409 ROUND_IN_PROGRESS` for in-flight keys, `409 IDEMPOTENCY_KEY_CONFLICT` on hash mismatch) plus the positive-allowlist partial unique index (`409 ACTIVE_ROUND_IN_PROGRESS`) for distinct keys.
5. **Mid-round self-exclusion race (`AC-SE-8`) & stale stateless player JWT:** Mitigated by `casino` `WAGER` failing closed (`403 SELF_EXCLUDED`, triggering React session clear + `BroadcastChannel`), bounded 48h `SELF_EXCLUDED` `PAYOUT` settlement (`ADR-006` D5), and deterministic auto-resolve when Option B activates in Slice 6.
6. **Silent math drift, float rounding bugs, or invalid config:** Mitigated by exact `long` minor-unit math with overflow checks, unbiased `RngPort`, strict fail-fast structural + cross-reference + `mathHash` parity validation in `./gradlew check` and startup, and exact combinatorial + deterministic sharded Java Monte Carlo certification (`./gradlew verifySlotMath`).
7. **PixiJS CSP violations or WebGL context loss:** Mitigated by mandatory Slice 1 strict-CSP verification (`no unsafe-eval`, `no unsafe-inline`) and `webglcontextlost` recovery snapping PixiJS to canonical React state.
8. **Open-source license / trademark / legacy-catalog contamination:** Mitigated by clean-room authoring, mandatory `provenance` validation in `./gradlew check`, and Engineering Ceremony audit (never copying `projects/docu/Math Models/` or external PAR sheets verbatim).

### Open Questions
- **None blocking Slice 0 or Slice 1 handoff.** All four original discovery open questions (Q#1 Service-to-Service Auth, Q#2 Wallet Primitives, Q#3 Math Ceremony Artifact, Q#4 Lobby ↔ PixiJS Hosting/Routing) are closed and recorded in §5 above and in `ADR-006`.

---

## 8. Handoff Notes

1. **→ Architect (`agents/02-design/architect.md`) & API Designer (`agents/02-design/api-designer.md`) — Slice 0 Small Addendum:**
   - `ADR-006`, `casino/specs/wallet-game-contract.md`, and `casino/openapi-internal-wallet.yaml` are already designed and accepted. Add a **small Slice 0 addendum** for the read-only `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER` lookup (under `@Order(1)` `ROLE_GAME_SERVICE` + `allowedGameIds` guard) so `slot-engine` can reconcile `WAGER_UNKNOWN` rounds read-only before Slice 0 implementation begins.
2. **→ Project Coordinator (`project-coordinator`) & Task Coordinator (`task-coordinator`):**
   - Execute Slice 0 (including the read-only lookup addendum) as **Priority #1**, then sequence Slice 1 (`slot-engine` core + `classic-3reel` + Lobby `launchPath`).
3. **→ Business Analyst (`agents/01-discovery/business-analyst.md`) — Slice 1 SDD Requirements:**
   - Author formal SDD specifications (Given-When-Then) for Slice 1 covering: `slot-engine` core (`/v1/slots/{gameId}/...`, client idempotency & saga invariants C1–C3, dedicated `slot_engine` DB, leased sweeper), two-artifact JSON math kernel & `./gradlew verifySlotMath`, **`classic-3reel`** v1.0.0, and `casino` Lobby `launchPath` activation.
4. **→ Architect (`agents/02-design/architect.md`) & API Designer (`agents/02-design/api-designer.md`) — Slice 1 Design:**
   - Draft `casino-games/slot-engine/architecture.md` (package layout, `game_rounds` schema, single-commit RNG + leased sweeper, `SlotEvaluator` & discriminated `features[]` boundary, two-artifact JSON schemas, `RngPort`, and `./gradlew verifySlotMath`) and `casino-games/slot-engine/openapi.yaml` (`/v1/slots/{gameId}/config`, `/rounds`, `/rounds/{roundId}`, `/rounds/latest`), plus `casino` Lobby `launchPath` contract update.
5. **→ Product Designer (`agents/02-design/product-designer.md`):**
   - Define the PixiJS UI specification, typed React ↔ PixiJS bridge contract, strict-CSP constraints, WCAG 2.2 AA accessibility (`aria-live`, keyboard controls, `prefers-reduced-motion`), animation timing, and design tokens for **`classic-3reel`** once Slice 1 requirements are signed off.
