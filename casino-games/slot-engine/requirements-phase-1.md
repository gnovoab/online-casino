# Phase 1 Requirements & SDD/ODD Development Plan — `online-casino / casino-games/slot-engine`

**Role:** Business Analyst (`agents/01-discovery/business-analyst.md`)  
**Source:** Signed-Off [`concept-brief.md`](concept-brief.md)  
**Scope:** Slice 1 (`slot-engine` Core + `classic-3reel` + `casino` Lobby `launchPath` Activation) & Slice 1b (5-Reel Multi-Payline Config-Only Reuse Proof)  
**Prerequisite:** Slice 0 — `casino` Wallet Game-Service Contract ([`../../casino/specs/wallet-game-contract.md`](../../casino/specs/wallet-game-contract.md), [`../../casino/adr-006-wallet-game-contract.md`](../../casino/adr-006-wallet-game-contract.md), plus Slice 0 read-only ledger lookup addendum `GET /v1/internal/wallets/{playerId}/ledger-entries`)  
**Date:** 2026-12-16  
**Status:** Ready for Architecture, API Design, Product Design, QA & Task Board Handoff

---

## 1. Human-Readable Solution Overview

`online-casino` already provides player accounts, RS256 authentication, GAMSTOP/self-exclusion compliance, a play-money Wallet, and a public Lobby (`casino/`), but players cannot play a game yet. **`casino-games/slot-engine`** delivers the casino's **first playable game service** and establishes a reusable foundation for a growing catalog of distinct slot games:

- **Strictly Play-Money (`PLAY` Credits):** Every bet and win uses for-fun virtual `PLAY` credits held in `casino`'s shared Wallet. There is no real money, no payment rails, and no gambling license claim.
- **Slice 1 — Full End-to-End Vertical Slice (`slot-engine` Core + `classic-3reel`):**
  - A dedicated backend slot engine (`slot-engine`, with its own isolated PostgreSQL database) accepts authenticated player spins under `/v1/slots/{gameId}/...`, debits `WAGER` and credits `PAYOUT` against `casino`'s Wallet via `ADR-006`, evaluates outcomes purely on the server using exact integer arithmetic and an immutable certified Math Pack, and recovers cleanly from timeouts or outages through a multi-replica reconciliation sweeper.
  - **`classic-3reel`** (Classic 3-Reel Fruit Slot, 3×3 grid, 5 fixed paylines) replaces the Phase 1 `slot-classic` `COMING_SOON` placeholder in the `casino` Lobby and becomes launchable via an additive nullable `launchPath` (`"/games/slots/classic-3reel"`).
  - Inside `casino/frontend`, a lazy-loaded `/games/slots/:gameId` route shares the single in-memory `ADR-005` player session and mounts **`classic-3reel`'s** unique PixiJS UI via a strict typed bridge (`mount`, `sendCommand`, `onEvent`, `destroy`) — complying with strict CSP (`no unsafe-eval`, `no unsafe-inline`) and WCAG 2.2 AA accessibility.
- **Slice 1b — Config-Only Reuse Proof (5-Reel Multi-Payline):**
  - Immediately after Slice 1, a **5-Reel Multi-Payline** slot (5×3 grid, 10–20 paylines, Wild/Scatter) is onboarded using **only** a new Game Descriptor, Immutable Versioned Math Pack, verification report, and unique PixiJS UI — proving **zero core evaluator rewrites** are needed to expand the payline catalog.
- **Repeatable Math Discovery & Engineering Ceremony:**
  - Every new slot type follows a clean-room AI + Human Math Discovery step (consulting structural references, authoring original PAR sheets and two-artifact JSON configs, and running exact combinatorial + deterministic sharded Java Monte Carlo verification) followed by an Engineering Ceremony panel gate (**Architect + Backend Developer + Principal Developer**), documented in `math-ceremony-checklist.md`.

---

## 2. Measurable Outcome (ODD) & Definition of Done

> **Target Outcome:** An authenticated `ACTIVE` player launches `classic-3reel` from the `casino` Lobby, places play-money spins with 100% server-authoritative RNG accuracy, exact wallet ledger parity, clean failure/refresh recovery, strict CSP, and WCAG 2.2 AA accessibility — and onboarding a second 5-Reel Multi-Payline slot requires only declarative math/game configuration and a new PixiJS skin with zero core evaluator rewrites.

### Measurable Success Criteria (Definition of Done)
1. **End-to-End Playability:** A logged-in `ACTIVE` player completes Register/Login → Deposit → Lobby → Launch `classic-3reel` → Spin (winning & losing rounds) → Balance & Transaction History verification with zero balance discrepancies and zero uncredited balance fabrication.
2. **Idempotency & Saga Safety:** Concurrent spins, rapid double-clicks, client retries, ambiguous `WAGER` timeouts (`WAGER_UNKNOWN`), transient `PAYOUT` outages (`PAYOUT_PENDING`), mid-round self-exclusion (`403 SELF_EXCLUDED` / 48h `PAYOUT` window), and multi-replica sweeper contention all pass deterministic automated concurrency and fault-injection tests (`CONC-RND-1`..`CONC-RND-8`) with zero RNG re-rolls and zero player lockouts on 20h ops halt.
3. **Mathematical Integrity:** `classic-3reel` v1.0.0 passes 100% exact combinatorial RTP proof, 10,000,000-spin deterministic sharded Java Monte Carlo verification (`./gradlew verifySlotMath`), strict fail-fast schema/cross-reference/`ADR-006`-ceiling/`provenance`/`mathHash` validation, and committed PAR sheet sign-off.
4. **Frontend Security & Accessibility:** `/games/slots/classic-3reel` is lazy-loaded, passes strict CSP (`no unsafe-eval`, `no unsafe-inline`), recovers cleanly from `webglcontextlost`, tears down immediately on `LOGOUT`/`SELF_EXCLUDED`, and meets WCAG 2.2 AA (`aria-live`, keyboard controls, `prefers-reduced-motion`).
5. **Config-Only Reuse (Slice 1b):** A 5-Reel Multi-Payline game passes all math validation, 10M-spin verification, and playable UI checks with zero changes to the core payline evaluator.
6. **Workspace Quality Gates:** Backend passes `./gradlew check`, `./gradlew pitest` (≥ 80% mutation score), and `./gradlew verifySlotMath`; Frontend passes `npm run check` (OpenAPI drift, Prettier, ESLint `--max-warnings=0`, `tsc --noEmit`, Vitest ≥ 80% V8 coverage, Vite production build).

---

## 3. Personas & Actors

| Actor | Role & Responsibilities |
| --- | --- |
| **Player** | Authenticated `ACTIVE` browser user playing for-fun `PLAY`-credit slot games launched from the `casino` Lobby. Expects responsive animations, transparent paytables/RTP, accurate wallet balances, keyboard/screen-reader accessibility, and safe session recovery on refresh. Guests are blocked from playing and prompted to authenticate; `SELF_EXCLUDED` players are blocked fail-closed. |
| **Slot Engine Backend (`slot-engine`)** | Dedicated Java 21 / Spring Boot microservice owning the `slot_engine` database, immutable versioned Math Packs, server-authoritative RNG evaluation, round saga persistence, multi-replica reconciliation sweeper, and public `/v1/slots/{gameId}/...` APIs. |
| **Casino Core Platform (`casino`)** | Authoritative owner of player accounts, GAMSTOP/self-exclusion compliance, RS256 player keypair (`GET /.well-known/jwks.json`), public Lobby catalog (`GET /v1/lobby/games` with `launchPath`), and the shared `PLAY` Wallet (`ADR-006` `WAGER`/`PAYOUT` + read-only ledger lookup). |
| **Slot Math Author / Ceremony Panel** | Human owner and AI specialist agents (**Architect**, **Backend Developer**, **Principal Developer**, plus **Enterprise Reviewer** at milestone gates) who perform clean-room Math Discovery, verify PAR sheets and `./gradlew verifySlotMath` outputs, and sign off on engine integration before implementation. |

---

## 4. Functional Requirements & SDD Specifications (Single Source of Truth)

All detailed functional requirements, business rules, edge cases, and testable Given-When-Then acceptance criteria live exclusively in the dedicated capability specifications under `specs/` (zero duplicated ACs here):

| Capability Area | Requirement IDs | Specification File | Acceptance Criteria |
| --- | --- | --- | --- |
| **Slot Round Lifecycle, Auth, Idempotency, Saga & Sweeper** | `REQ-SL-001` – `REQ-SL-005` | [`specs/slot-round-lifecycle.md`](specs/slot-round-lifecycle.md) | `AC-RND-1` – `AC-RND-18` + `CONC-RND-1` – `CONC-RND-8` |
| **Two-Artifact Math Packs, Exact Integer Kernel & Verification** | `REQ-MT-001` – `REQ-MT-004` | [`specs/math-pack-and-verification.md`](specs/math-pack-and-verification.md) | `AC-MATH-1` – `AC-MATH-12` |
| **`classic-3reel` Gameplay, Lobby Activation & PixiJS UI** | `REQ-UI-001` – `REQ-UI-005` | [`specs/classic-3reel-and-ui.md`](specs/classic-3reel-and-ui.md) | `AC-UI-1` – `AC-UI-14` |

**Total Specification Coverage:** 14 capability requirements (`REQ-SL-001..005`, `REQ-MT-001..004`, `REQ-UI-001..005`), **44 Given-When-Then acceptance criteria** (`AC-RND-1..18`, `AC-MATH-1..12`, `AC-UI-1..14`), and **8 deterministic concurrency/fault scenarios** (`CONC-RND-1..8`).

---

## 5. High-Level Business Rules

1. **No Real Money:** Strictly `PLAY` virtual credits. Every UI screen, paytable, and Lobby card clearly communicates play-money / for-fun play.
2. **Server-Authoritative Outcomes & Single-Commit RNG Immutability:** All RNG draws and win evaluations run exclusively on `slot-engine`. Once a round's outcome (`steps[]`, `totalWin`, `mathVersion`, `mathHash`) commits atomically with `WAGER` confirmation, no retry or sweeper path may ever re-roll RNG.
3. **Compliance Is Fail-Closed:** `casino` remains the real-time self-exclusion authority (`403 SELF_EXCLUDED` on new `WAGER`; bounded 48h `PAYOUT` settlement for mid-round exclusion). `slot-engine` fails closed (`503`) if player JWT signatures cannot be cryptographically verified via JWKS.
4. **Exact Integer Monetary Arithmetic:** Internal bet and payout calculations use exact 64-bit integer minor units (`1 PLAY = 100`) with overflow checks and zero floating-point arithmetic, converting to 2-decimal currency strictly at REST/DB boundaries.
5. **Two-Artifact Isolation & Clean-Room Provenance:** UI presentation hints and commercial bet tiers live in the Game Descriptor outside the SHA-256-hashed Immutable Math Pack. All symbols, reel strips, paytables, and names are original clean-room works with mandatory `provenance` metadata and zero third-party commercial trademarks.
6. **Never Fabricate Uncredited Balances:** `balanceAfterPayout` is explicitly nullable (`null` while `PAYOUT_PENDING` or unsettled); the frontend never adds uncredited wins to the displayed wallet balance before `casino` confirms settlement.

---

## 6. Cross-Cutting Non-Functional Requirements (NFRs)

| Category | Requirement |
| --- | --- |
| **Security & Privacy** | Stateless RS256 player JWT verification via cached JWKS (`<= 1/30s` unknown-`kid` refresh, fail-closed `503`); per-service RS256 Service JWTs to `casino` (player JWTs never forwarded); zero PII/tokens in logs, error bodies, or OpenTelemetry spans; RFC 7807 `ProblemDetail` errors with validated `X-Correlation-Id` echo; strict frontend CSP (`no unsafe-eval`, `no unsafe-inline`); no tokens in browser storage. |
| **Reliability & Data Isolation** | Dedicated `slot_engine` PostgreSQL database with least-privilege runtime DB user; never hold DB transactions across HTTP calls; separate `wallet-wager` (`3s`) and `wallet-payout` (`6s`) resilience clients honoring `429 Retry-After`; multi-replica leased sweeper with 1h `WARN` alert and 20h `RECONCILIATION_REQUIRED` halt (positive-allowlist active-round guard prevents player lockouts). |
| **Performance & Concurrency** | Target `p99` end-to-end synchronous spin `< 400ms` (in-memory math `< 5ms`); deterministic concurrency safety under rapid double-clicks, dual-tab spins, and concurrent sweeper replicas. |
| **Deterministic Time & RNG** | All time-dependent logic uses injected `java.time.Clock`; all outcome randomness flows through unbiased injected `RngPort` (ArchUnit-enforced). |
| **Observability** | W3C `traceparent` + `X-Correlation-Id` propagation to `casino`; bounded-cardinality Micrometer metrics (never tagging `playerId` or `roundId`); structured JSON audit logs. |
| **Accessibility** | WCAG 2.2 AA compliance on `/games/slots/:gameId`: `aria-live` spin/win/balance/error announcements, full keyboard navigation + modal focus trap, `prefers-reduced-motion` support, contrast `>= 4.5:1` / `>= 3:1`, non-color-only win indicators. |
| **Workspace Quality Gates** | Backend: `./gradlew check` (Spotless, Error Prone, NullAway, ArchUnit, JaCoCo ≥ 85% line / 80% branch, math & provenance validation, golden spins, smoke sim), `./gradlew pitest` (≥ 80% mutation score), `./gradlew verifySlotMath`. Frontend: `npm run check` (OpenAPI drift, Prettier, ESLint `--max-warnings=0`, `tsc --noEmit`, Vitest ≥ 80% coverage, Vite build). |

---

## 7. Scope, Prerequisites & Explicit Out of Scope

### 7.1 Mandatory Prerequisite (Blocking Slice 1 Backend Integration)
- **Slice 0 (`casino` Wallet Game-Service Contract — `ADR-006` + Read-Only Ledger Lookup Addendum):**
  - Implementation of `ADR-006` (`POST /v1/internal/wallets/{playerId}/wagers`, `POST /v1/internal/wallets/{playerId}/payouts`, `GET /.well-known/jwks.json`, `V3` permanent ledger dedup, per-service RS256 Service JWTs, pre-DB `allowedGameIds`, 48h `SELF_EXCLUDED` payout window).
  - **Slice 0 Small Addendum:** Read-only `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER&gameId={gameId}` (under the same `@Order(1)` `ROLE_GAME_SERVICE` chain and pre-DB `allowedGameIds` guard) required for `slot-engine`'s read-only `WAGER_UNKNOWN` reconciliation (`AC-RND-13`).

### 7.2 In Scope
- **Slice 1:** `slot-engine` walking skeleton + dedicated `slot_engine` DB; `/v1/slots/{gameId}/...` APIs; stateless JWKS auth; client idempotency + positive-allowlist active-round lock; full 6-state saga + `WAGER_UNKNOWN` read-only reconciliation + multi-replica leased sweeper; pure Java exact-integer math kernel + two-artifact JSON loader + fail-fast validator; `./gradlew verifySlotMath` (exact combinatorial + 10M-spin deterministic sharded Monte Carlo); `math-ceremony-checklist.md`; `classic-3reel` v1.0.0 PAR sheet & verified Math Pack; `casino` Lobby activation (`slot-classic` → `classic-3reel` + nullable `launchPath`); lazy-loaded `/games/slots/:gameId` route in `casino/frontend`; unique PixiJS UI for `classic-3reel` with typed bridge, `webglcontextlost`, session teardown, strict CSP, and WCAG 2.2 AA.
- **Slice 1b:** Onboarding a **5-Reel Multi-Payline** slot (5×3, 10–20 fixed paylines, Wild/Scatter) strictly via new Game Descriptor + Immutable Math Pack + verification report + unique PixiJS UI + Lobby entry, proving zero core evaluator rewrites.

### 7.3 Explicit Out of Scope (Phase 1 / Slices 1 & 1b)
- **Interactive player-choice rounds (`AWAITING_ACTION` state, child action table, `POST .../actions`):** Explicitly deferred to **Slice 6** (must not exist as dead code or unused enum state in Slice 1).
- **Cross-spin persistent player state** (collection meters, persistent wilds, or progressive bonus bars carried across separate paid spins): Explicitly **excluded for Slices 1–6** (requires a dedicated future ADR covering per-bet-level locking and self-exclusion forfeiture rules).
- **Post-Slice-1b slot mechanics:** Both-Ways, Expanding Book, Mystery Stacks, Random Wild Overlays, Variable Active Lines / Extra Bet, Bonus Buy, Ways / Dynamic Ways / Asymmetric Grids, Cluster + Cascades, Scatter Pays ("Pay Anywhere"), Hold & Win / Cash Collectors, Progressive / Must-Drop Jackpots (each delivered one ceremony at a time in later slices).
- **Real-money wagering, payment processors, or regulatory RNG lab certification (e.g., GLI-19).**
- **Crash / Instant-Win Hybrid games** (belong in a separate `casino-games/crash/` service).
- **Third-party commercial / branded IP, trademarked mechanic names (e.g., "Megaways™"), and WebXR / VR headsets.**

---

## 8. Sequenced SDD Development Plan & Board-Ready Work Items

Work items below follow the Business Analyst Work Item Template so `task-coordinator` can create self-contained issues directly on the `gnovoab/ai-task-board` GitHub Projects board. Slices follow `workflows/slice-delivery.md` (small, independently verifiable PRs).

### 8.1 Stage 0 — Prerequisite Addendum (Small Diff on Slice 0)

#### `WI-SE-001`
- **Summary:** Design and add Slice 0 read-only `WAGER` ledger lookup addendum in `casino`
- **Description:** Before Slice 0 backend implementation completes, extend `ADR-006` and `casino/openapi-internal-wallet.yaml` with read-only `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER&gameId={gameId}` (under `@Order(1)` `ROLE_GAME_SERVICE` + pre-DB `allowedGameIds`) so `slot-engine` can reconcile `WAGER_UNKNOWN` rounds without risking surprise late debits. Implements prerequisite for `REQ-SL-004` ([`specs/slot-round-lifecycle.md §5.2`](specs/slot-round-lifecycle.md)).
- **Acceptance Criteria:**
  - **Given** a trusted game service authorized for `gameId` calls `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER&gameId={gameId}`, **When** a matching `WAGER` ledger entry exists, **Then** `200 OK` returns the original ledger entry (`transactionId`, `amount`, `balanceAfter`, `gameId`, `externalReferenceId`, `createdAt`) with zero wallet mutation.
  - **Given** no matching `WAGER` entry exists for `(playerId, externalReferenceId, gameId)`, **When** the authorized game service queries the endpoint, **Then** `404 Not Found` (or empty result per OpenAPI contract) is returned with zero side effects.
  - **Given** an unauthenticated caller, player JWT, or service lacking `gameId` in `allowedGameIds` calls the endpoint, **When** processed, **Then** it fails closed pre-DB with `401 UNAUTHORIZED` or `403 GAME_ACCESS_DENIED`.
- **Priority:** `P0`
- **Owner agent:** `architect` (with `api-designer`)
- **Status:** `todo`
- **Dependencies:** Accepted `ADR-006` (done)

---

### 8.2 Stage 2 — Slice 1 Architecture, API Contract & Product Design

#### `WI-SE-002`
- **Summary:** Author `casino-games/slot-engine/architecture.md` covering core engine, saga, sweeper, math kernel & DB isolation
- **Description:** Design the Slice 1 backend architecture for `casino-games/slot-engine` implementing `REQ-SL-001`–`REQ-SL-005` and `REQ-MT-001`–`REQ-MT-003` ([`specs/slot-round-lifecycle.md`](specs/slot-round-lifecycle.md), [`specs/math-pack-and-verification.md`](specs/math-pack-and-verification.md)): dedicated `slot_engine` PostgreSQL DB + least-privilege runtime user, `game_rounds` persistence (`steps` JSONB, `(player_id, game_id, client_idempotency_key)` + `request_hash`, positive-allowlist partial unique active-round index, sweeper lease columns), single-commit RNG boundary, separate `wallet-wager`/`wallet-payout` Resilience4j clients, two-artifact JSON schemas + pure Java math kernel, unbiased `RngPort`, and `./gradlew verifySlotMath` sharded runner.
- **Acceptance Criteria:**
  - **Given** `specs/slot-round-lifecycle.md` and `specs/math-pack-and-verification.md`, **When** `architecture.md` is authored, **Then** every architectural invariant (6-state Slice 1 enum with no `AWAITING_ACTION`, lookup-before-conflict, positive-allowlist active index, single-commit RNG, multi-replica leasing, two-artifact separation, exact integer math) is documented with explicit ADRs and trade-offs.
  - **Given** the threat boundaries in `ADR-006` and `REQ-SL-002`, **When** Security Reviewer and Principal Developer inspect `architecture.md`, **Then** zero unresolved Critical/High architectural or concurrency gaps remain.
- **Priority:** `P0`
- **Owner agent:** `architect`
- **Status:** `todo`
- **Dependencies:** `WI-SE-001`

#### `WI-SE-003`
- **Summary:** Author `casino-games/slot-engine/openapi.yaml` and `casino` Lobby `launchPath` contract update
- **Description:** Produce the contract-first OpenAPI 3.1 specification for `slot-engine`'s public endpoints (`GET /v1/slots/{gameId}/config`, `POST /v1/slots/{gameId}/rounds`, `GET /v1/slots/{gameId}/rounds/{roundId}`, `GET /v1/slots/{gameId}/rounds/latest`) including RFC 7807 `ProblemDetail` error codes, `steps[]` discriminated schema, explicit `balanceAfterWager` + nullable `balanceAfterPayout`, and `ROUND_IN_PROGRESS` response shape; plus specify the additive nullable `launchPath` update to `casino/openapi-phase-1.yaml`'s `GameCatalogItem`. Implements `REQ-SL-001`, `REQ-SL-003`, `REQ-UI-002` ([`specs/slot-round-lifecycle.md §2, §4`](specs/slot-round-lifecycle.md), [`specs/classic-3reel-and-ui.md §3`](specs/classic-3reel-and-ui.md)).
- **Acceptance Criteria:**
  - **Given** `specs/slot-round-lifecycle.md` and `specs/classic-3reel-and-ui.md`, **When** `openapi.yaml` is validated, **Then** all four `/v1/slots/{gameId}/...` routes, required `Idempotency-Key` header, `steps[]` event types, nullable `balanceAfterPayout`, and all error codes (`VALIDATION_ERROR`, `UNAUTHORIZED`, `SELF_EXCLUDED`, `GAME_NOT_FOUND`, `ROUND_NOT_FOUND`, `IDEMPOTENCY_KEY_CONFLICT`, `ROUND_IN_PROGRESS`, `ACTIVE_ROUND_IN_PROGRESS`, `INSUFFICIENT_FUNDS`, `RATE_LIMIT_EXCEEDED`, `SERVICE_UNAVAILABLE`) are defined cleanly.
  - **Given** `GameCatalogItem` in `casino`'s Lobby spec, **When** `launchPath` (`string | null`) is added, **Then** existing Phase 1 `COMING_SOON` consumers remain 100% backward-compatible.
- **Priority:** `P0`
- **Owner agent:** `api-designer`
- **Status:** `todo`
- **Dependencies:** `WI-SE-002`

#### `WI-SE-004`
- **Summary:** Author `classic-3reel` UI specification, design tokens & React ↔ PixiJS bridge contract
- **Description:** Design the complete UI specification (`casino-games/slot-engine/design/ui-spec.md`) and tokens (`design/tokens.json`) for `classic-3reel` implementing `REQ-UI-001`–`REQ-UI-005` ([`specs/classic-3reel-and-ui.md`](specs/classic-3reel-and-ui.md)): 3×3 reel viewport, 5 payline highlights, HUD (balance, bet tier selector, Spin, Paytable/Rules modal, audio mute, Back to Lobby), `PAYOUT_PENDING` / `webglcontextlost` / `INSUFFICIENT_FUNDS` / `GAME_NOT_FOUND` states, typed bridge contract (`mount`, `sendCommand`, `onEvent`, `destroy`), strict CSP constraints, and WCAG 2.2 AA (`aria-live`, keyboard map, focus order, `prefers-reduced-motion`).
- **Acceptance Criteria:**
  - **Given** `specs/classic-3reel-and-ui.md` and `casino/design/ui-spec.md`, **When** `classic-3reel` UI spec is reviewed, **Then** every required state (initial, spinning, win celebration, zero-win, `PAYOUT_PENDING`, exhausted poll banner, `INSUFFICIENT_FUNDS`, `webglcontextlost`, `GAME_NOT_FOUND`, `SELF_EXCLUDED` redirect) and WCAG 2.2 AA requirement is explicitly specified.
  - **Given** the strict CSP and bridge requirements (`AC-UI-10`, `AC-UI-12`, `AC-UI-13`), **When** Frontend Developer picks up the UI spec, **Then** no ambiguous visual, motion, contrast, or bridge lifecycle details remain.
- **Priority:** `P0`
- **Owner agent:** `product-designer`
- **Status:** `todo`
- **Dependencies:** `WI-SE-003`

---

### 8.3 Stage 2b — Math Discovery & Engineering Ceremony (`classic-3reel` v1.0.0)

#### `WI-SE-005`
- **Summary:** Create `math-ceremony-checklist.md` and complete clean-room Math Discovery + Ceremony sign-off for `classic-3reel` v1.0.0
- **Description:** Author the lightweight repeatable ceremony guide (`casino-games/slot-engine/math-ceremony-checklist.md`), run clean-room Math Discovery for `classic-3reel` v1.0.0 (3×3, 5 fixed paylines, ASCII symbols, integer `payInCredits`, target RTP ~96%, referencing `http://easy.vegas/games/slots/par-sheets` and academic/GitHub structural sources with strict `provenance`), draft `docs/math/classic-3reel-1.0.0.md` + Game Descriptor + Immutable Math Pack, and obtain Engineering Ceremony panel sign-off (**Architect + Backend Developer + Principal Developer**). Implements `REQ-MT-004` ([`specs/math-pack-and-verification.md §5`](specs/math-pack-and-verification.md)).
- **Acceptance Criteria:**
  - **Given** `specs/math-pack-and-verification.md §2, §5`, **When** `classic-3reel` v1.0.0 PAR sheet and two-artifact JSON files are authored, **Then** `provenance` documents clean-room originality and structural references, all symbols match `^[A-Z0-9_]{1,24}$`, zero trademarks or legacy copies appear, and exact combinatorial RTP falls within target tolerance.
  - **Given** the Engineering Ceremony panel reviews the artifacts, **When** sign-off is recorded, **Then** `AC-MATH-12` is satisfied before backend math implementation merges.
- **Priority:** `P0`
- **Owner agent:** `architect` (with `backend-developer` + `principal-developer` ceremony panel)
- **Status:** `todo`
- **Dependencies:** `WI-SE-002`

---

### 8.4 Stage 3 — Slice 1 Backend Implementation (Small Reviewable PR Slices)

#### `WI-SE-006`
- **Summary:** Scaffold `casino-games/slot-engine/backend/` walking skeleton, isolated `slot_engine` DB & quality gates
- **Description:** Bootstrap the Java 21 / Spring Boot 4.2.0 / Gradle 9.9.3 `slot-engine` service (`com.gnovoab.casino.slot.*`) with dedicated `slot_engine` PostgreSQL database, least-privilege runtime DB user, Flyway baseline, Docker Compose wiring, observability/health endpoints, OpenAPI 3.1 (`dev` profile), Spotless, Error Prone, NullAway, ArchUnit (including `Clock` and `RngPort` rules), JaCoCo (≥ 85% line / 80% branch), and Pitest (≥ 80%). Implements foundation for `REQ-SL-001` and NFRs.
- **Acceptance Criteria:**
  - **Given** the scaffolded `casino-games/slot-engine/backend/` project, **When** `./gradlew check` and `./gradlew pitest` run against Testcontainers PostgreSQL, **Then** all static analysis, architecture, coverage, and mutation gates pass with zero suppressions.
  - **Given** `slot-engine` starts locally via Docker Compose, **When** health and `slot_engine` DB connectivity are inspected, **Then** it connects solely to `slot_engine` using least-privilege runtime credentials with zero access to `casino`'s database.
- **Priority:** `P0`
- **Owner agent:** `project-scaffolder`
- **Status:** `todo`
- **Dependencies:** `WI-SE-002`

#### `WI-SE-007`
- **Summary:** Implement pure Java exact-integer math kernel, two-artifact loader, fail-fast validator & `./gradlew verifySlotMath`
- **Description:** Build the framework-free exact `long` minor-unit payline evaluator, unbiased `RngPort`, two-artifact JSON loader (`slots/games/<gameId>.json` + `slots/math/<mathModelId>/<semver>.json`), strict Jackson deserialization (`FAIL_ON_UNKNOWN_PROPERTIES`, disabled implicit coercion), fail-fast structural/cross-reference/`ADR-006`-ceiling/`provenance`/`mathHash` validator (running in both `./gradlew check` and startup), deterministic golden-spin suite, and cacheable `./gradlew verifySlotMath` task (exact combinatorial proof + 10M-spin deterministic sharded Monte Carlo), certifying `classic-3reel` v1.0.0. Implements `REQ-MT-001`–`REQ-MT-003` ([`specs/math-pack-and-verification.md`](specs/math-pack-and-verification.md)).
- **Acceptance Criteria:**
  - **Given** `classic-3reel` v1.0.0 and negative invalid-config test fixtures, **When** `./gradlew check` runs, **Then** `AC-MATH-1` through `AC-MATH-8` and `AC-MATH-10` pass automatically (all malformed/unverified configs fail fast).
  - **Given** `./gradlew verifySlotMath` runs against `classic-3reel` v1.0.0, **When** exact combinatorial and 10M-spin sharded Monte Carlo complete, **Then** `AC-MATH-9` passes, re-running with the same seed yields byte-for-byte identical metrics, and the committed verification report matches the loaded `mathHash`.
- **Priority:** `P0`
- **Owner agent:** `backend-developer`
- **Status:** `todo`
- **Dependencies:** `WI-SE-005`, `WI-SE-006`

#### `WI-SE-008`
- **Summary:** Implement stateless RS256 JWKS auth, `/v1/slots/{gameId}/config`, `game_rounds` persistence & client idempotency guard
- **Description:** Implement JWKS client caching (`ETag`/`max-age=300`, `<= 1/30s` unknown-`kid` refresh, fail-closed `503`), RS256 player JWT authentication, `GET /v1/slots/{gameId}/config`, `GET /v1/slots/{gameId}/rounds/{roundId}` (player ownership isolation), `GET /v1/slots/{gameId}/rounds/latest`, Flyway `game_rounds` schema (with `steps` JSONB, `(player_id, game_id, client_idempotency_key)` + `request_hash`, positive-allowlist active-round partial unique index, and lease columns), and lookup-before-conflict idempotency handling. Implements `REQ-SL-001`, `REQ-SL-002`, `REQ-SL-003` ([`specs/slot-round-lifecycle.md §2–§4`](specs/slot-round-lifecycle.md)).
- **Acceptance Criteria:**
  - **Given** player JWTs (valid, expired, malformed, unknown `kid`) and JWKS outage scenarios, **When** `/v1/slots/{gameId}/...` endpoints are called, **Then** `AC-RND-3`, `AC-RND-4`, `AC-RND-5`, and `AC-RND-6` pass.
  - **Given** duplicate, mismatched, in-flight, `FAILED`, and distinct-key concurrent spin requests, **When** `POST /v1/slots/{gameId}/rounds` is invoked, **Then** `AC-RND-7` through `AC-RND-11` and `CONC-RND-1` through `CONC-RND-3` pass under Testcontainers PostgreSQL.
- **Priority:** `P0`
- **Owner agent:** `backend-developer`
- **Status:** `todo`
- **Dependencies:** `WI-SE-003`, `WI-SE-007`

#### `WI-SE-009`
- **Summary:** Implement `casino` Wallet REST client, single-commit RNG saga & multi-replica leased reconciliation sweeper
- **Description:** Implement per-service RS256 Service JWT signing (`aud=casino-wallet-internal`, `iss=sub=slot-engine`, `kid`, UUID `jti`; never forwarding player JWTs), separate `wallet-wager` (`3s`) and `wallet-payout` (`6s`) Resilience4j clients honoring `429 Retry-After`, synchronous `WAGER` → single-commit RNG → zero-win fast path / `PAYOUT` flow, explicit `403 SELF_EXCLUDED` & `422 INSUFFICIENT_FUNDS` handling, `WAGER_UNKNOWN` read-only reconciliation via `GET /v1/internal/wallets/{playerId}/ledger-entries`, and multi-replica leased sweeper (`FOR UPDATE SKIP LOCKED`, bounded batch/bulkhead, 1h `WARN` alert, 20h `RECONCILIATION_REQUIRED` halt). Implements `REQ-SL-004`, `REQ-SL-005` ([`specs/slot-round-lifecycle.md §5`](specs/slot-round-lifecycle.md)).
- **Acceptance Criteria:**
  - **Given** stubbed and real Slice 0 `casino` Wallet endpoints (including fault injection for timeouts, `503`, `429`, `403 SELF_EXCLUDED`, `422 INSUFFICIENT_FUNDS`, and `422 PAYOUT_WINDOW_EXPIRED`), **When** integration tests run, **Then** `AC-RND-1`, `AC-RND-2`, `AC-RND-12` through `AC-RND-18`, and `CONC-RND-4` through `CONC-RND-8` pass deterministically.
  - **Given** the complete backend test suite, **When** `./gradlew check` and `./gradlew pitest` execute, **Then** JaCoCo (≥ 85% line / 80% branch) and Pitest (≥ 80% mutation score) pass green.
- **Priority:** `P0`
- **Owner agent:** `backend-developer`
- **Status:** `todo`
- **Dependencies:** `WI-SE-008`, Slice 0 `casino` backend implementation (including `WI-SE-001`)

---

### 8.5 Stage 3b — `casino` Lobby Activation & Slice 1 Frontend (`classic-3reel` PixiJS UI)

#### `WI-SE-010`
- **Summary:** Activate `classic-3reel` in `casino` Lobby catalog with additive nullable `launchPath`
- **Description:** Update `casino`'s `LobbyService`, `GameCatalogItem`, `openapi-phase-1.yaml`, and `casino/frontend` Lobby components to replace the `slot-classic` `COMING_SOON` placeholder with `classic-3reel` (`status = AVAILABLE`, `launchPath = "/games/slots/classic-3reel"`) while returning `launchPath = null` for remaining `COMING_SOON` games; also add `classic-3reel` to `slot-engine`'s `allowedGameIds` config in `casino`. Implements `REQ-UI-002` ([`specs/classic-3reel-and-ui.md §3`](specs/classic-3reel-and-ui.md)).
- **Acceptance Criteria:**
  - **Given** `GET /v1/lobby/games` is called, **When** the catalog is returned, **Then** `AC-UI-1` passes (`classic-3reel` is `AVAILABLE` with `launchPath = "/games/slots/classic-3reel"`; all other items are `COMING_SOON` with `launchPath = null`).
  - **Given** Guest vs. `ACTIVE` Player interactions in the Lobby UI, **When** clicking **Play** on `classic-3reel`, **Then** `AC-UI-2` passes and both `casino` `./gradlew check` and `casino/frontend` `npm run check` pass green.
- **Priority:** `P0`
- **Owner agent:** `backend-developer` (with `frontend-developer` for Lobby card navigation)
- **Status:** `todo`
- **Dependencies:** `WI-SE-003`, `WI-SE-009`

#### `WI-SE-011`
- **Summary:** Build lazy-loaded `/games/slots/:gameId` route, React state controller & typed React ↔ PixiJS bridge
- **Description:** Mount the code-split `/games/slots/:gameId` route inside `casino/frontend` sharing `ADR-005` in-memory JWT, `navigator.locks` refresh, and `BroadcastChannel` sync; wire generated OpenAPI types from `casino-games/slot-engine/openapi.yaml`; implement direct `GET /v1/wallets/me` balance sync, client `Idempotency-Key` lifecycle, bounded `PAYOUT_PENDING` polling, clean `/rounds/latest` refresh recovery, `422 INSUFFICIENT_FUNDS` / `404 GAME_NOT_FOUND` UX, immediate teardown on `403 SELF_EXCLUDED` or cross-tab `LOGOUT`/`SELF_EXCLUDED`, and the typed bridge (`mount`, `sendCommand`, `onEvent`, `destroy`). Implements `REQ-UI-003`, `REQ-UI-004` ([`specs/classic-3reel-and-ui.md §4–§5`](specs/classic-3reel-and-ui.md)).
- **Acceptance Criteria:**
  - **Given** the `/games/slots/:gameId` route and mocked/live `slot-engine` + `casino` APIs, **When** automated RTL/Vitest tests run, **Then** `AC-UI-3`, `AC-UI-4`, `AC-UI-6`, `AC-UI-7`, `AC-UI-8`, `AC-UI-9`, and `AC-UI-11` pass with ≥ 80% V8 coverage.
  - **Given** the production Vite build output, **When** bundle chunks are inspected, **Then** the PixiJS slot chunk is strictly code-split and not loaded on Lobby/Auth/Wallet routes.
- **Priority:** `P0`
- **Owner agent:** `frontend-developer`
- **Status:** `todo`
- **Dependencies:** `WI-SE-004`, `WI-SE-010`

#### `WI-SE-012`
- **Summary:** Build unique `classic-3reel` PixiJS game UI with `steps[]` script player, `webglcontextlost`, strict CSP & WCAG 2.2 AA
- **Description:** Implement the `classic-3reel` PixiJS canvas module under `casino-games/slot-engine/frontend/` conforming to the typed bridge (`mount`, `sendCommand`, `onEvent`, `destroy`): 3×3 reel strip playback for `steps[]` (`SPIN_LAND` → `PAYLINE_WIN` → `ROUND_COMPLETE`), Paytable/Rules modal (bet-scaled payouts, 5 paylines, RTP, `mathVersion`, play-money notice), `webglcontextlost`/`webglcontextrestored` recovery snapping to canonical React state, strict CSP compatibility (`no unsafe-eval`, `no unsafe-inline`), and WCAG 2.2 AA (`aria-live`, keyboard controls, focus trap, `prefers-reduced-motion`). Implements `REQ-UI-001`, `REQ-UI-004`, `REQ-UI-005` ([`specs/classic-3reel-and-ui.md §2, §5, §6`](specs/classic-3reel-and-ui.md)).
- **Acceptance Criteria:**
  - **Given** `classic-3reel` is mounted at `/games/slots/classic-3reel`, **When** spins (winning and losing), paytable interactions, `webglcontextlost`, reduced-motion, and keyboard-only journeys run, **Then** `AC-UI-5`, `AC-UI-10`, `AC-UI-12`, `AC-UI-13`, and `AC-UI-14` pass.
  - **Given** `npm run check` runs across the frontend workspace, **Then** OpenAPI drift check, Prettier, ESLint (`--max-warnings=0`), `tsc --noEmit`, Vitest (≥ 80% coverage), and Vite production build all pass with zero warnings.
- **Priority:** `P0`
- **Owner agent:** `frontend-developer`
- **Status:** `todo`
- **Dependencies:** `WI-SE-011`

---

### 8.6 Stage 4 — Slice 1 QA, End-to-End & Security Verification

#### `WI-SE-013`
- **Summary:** Execute Slice 1 QA verification matrix (backend concurrency, E2E Playwright, strict CSP & axe WCAG 2.2 AA)
- **Description:** Author `casino-games/slot-engine/test-plan-phase-1.md` mapping all 44 ACs (`AC-RND-1..18`, `AC-MATH-1..12`, `AC-UI-1..14`) and 8 concurrency scenarios (`CONC-RND-1..8`), verify real cross-service E2E gameplay (`casino` + `slot-engine` + `casino/frontend`) via Playwright, verify zero CSP console errors under strict CSP (`no unsafe-eval`, `no unsafe-inline`), and run automated axe WCAG 2.2 AA accessibility audits.
- **Acceptance Criteria:**
  - **Given** both `casino` and `slot-engine` services run locally with PostgreSQL, **When** Playwright E2E and axe audits execute Register → Deposit → Lobby → Launch `classic-3reel` → Spin → Refresh → Wallet History, **Then** 100% of Slice 1 ACs pass with zero axe Critical/Serious violations and zero CSP violations.
  - **Given** `./gradlew check`, `./gradlew pitest`, `./gradlew verifySlotMath`, and `npm run check` execute, **Then** every quality gate passes green with full traceability in `test-plan-phase-1.md`.
- **Priority:** `P0`
- **Owner agent:** `qa-engineer`
- **Status:** `todo`
- **Dependencies:** `WI-SE-009`, `WI-SE-012`

#### `WI-SE-014`
- **Summary:** Conduct Slice 1 security & threat-model review (JWKS, Service JWT, CSP, session teardown, provenance)
- **Description:** Perform advisory Security Reviewer audit across `slot-engine` backend and `/games/slots/:gameId` frontend covering stateless JWKS fail-closed behavior (`<= 1/30s` unknown-`kid` refresh), per-service RS256 Service JWT isolation (zero player JWT forwarding), cross-player round isolation (`404 ROUND_NOT_FOUND`), strict CSP (`no unsafe-eval`, `no unsafe-inline`), `403 SELF_EXCLUDED` teardown, zero-PII/zero-token logging, and clean-room `provenance` hygiene.
- **Acceptance Criteria:**
  - **Given** the complete Slice 1 diff, **When** Security Reviewer audits auth boundaries, CSP headers, logging, dependencies, and compliance fail-closed paths, **Then** zero unresolved Critical or High findings remain and a SHA-bound advisory verdict is recorded.
- **Priority:** `P0`
- **Owner agent:** `security-reviewer`
- **Status:** `todo`
- **Dependencies:** `WI-SE-013`

---

### 8.7 Slice 1b — Config-Only Reuse Proof (5-Reel Multi-Payline)

#### `WI-SE-015`
- **Summary:** Complete Math Discovery, Ceremony & `./gradlew verifySlotMath` certification for Slice 1b 5-Reel Multi-Payline slot
- **Description:** Execute `math-ceremony-checklist.md` (incorporating any refinements learned in Slice 1) to author an original clean-room **5-Reel Multi-Payline** slot (5×3 grid, 10–20 fixed paylines, `WILD` substitution and `SCATTER` payout) via a new Game Descriptor + Immutable Versioned Math Pack (`1.0.0`) + PAR sheet + 10,000,000-spin deterministic sharded Java Monte Carlo verification report, proving **zero core payline evaluator rewrites**. Implements `REQ-MT-003`, `REQ-MT-004` ([`specs/math-pack-and-verification.md §4.2`](specs/math-pack-and-verification.md)).
- **Acceptance Criteria:**
  - **Given** the new 5-Reel Game Descriptor and Math Pack are added to `slot-engine`, **When** `./gradlew check` and `./gradlew verifySlotMath` run, **Then** `AC-MATH-11` passes with zero modifications to core payline evaluator classes and observed 10M-spin RTP lies within `ci95`.
  - **Given** the Engineering Ceremony panel reviews the 5-Reel PAR sheet and provenance, **Then** sign-off is recorded before frontend/Lobby activation.
- **Priority:** `P1`
- **Owner agent:** `backend-developer` (with ceremony panel)
- **Status:** `todo`
- **Dependencies:** `WI-SE-014`

#### `WI-SE-016`
- **Summary:** Build unique PixiJS UI & activate Slice 1b 5-Reel Multi-Payline slot in `casino` Lobby
- **Description:** Design (`product-designer`) and implement (`frontend-developer`) a distinct PixiJS skin for the 5-Reel Multi-Payline slot reusing the typed React ↔ PixiJS bridge and `/games/slots/:gameId` route, and register its `gameId` + `launchPath` in `casino` Lobby catalog and `slot-engine`'s `allowedGameIds`. Implements Slice 1b end-to-end reuse proof.
- **Acceptance Criteria:**
  - **Given** an authenticated `ACTIVE` Player clicks **Play** on the 5-Reel slot in the Lobby, **When** `/games/slots/<5reel-gameId>` loads and executes winning/losing spins, **Then** the game runs end-to-end via the shared bridge, strict CSP, and WCAG 2.2 AA standards with both `classic-3reel` and the 5-Reel slot playable concurrently without regressions.
  - **Given** `./gradlew check` and `npm run check` run across `casino` and `slot-engine`, **Then** all quality gates pass green.
- **Priority:** `P1`
- **Owner agent:** `frontend-developer` (with `product-designer` + `qa-engineer`)
- **Status:** `todo`
- **Dependencies:** `WI-SE-015`

---

## 9. Assumptions, Open Questions & Handoff Checklist

### Assumptions
1. **Slice 0 Completion:** `casino` implements `ADR-006` plus the small read-only `GET /v1/internal/wallets/{playerId}/ledger-entries` addendum (`WI-SE-001`) before `WI-SE-009` integration tests run against a live `casino` instance.
2. **Auth Uniformity on `/v1/slots/{gameId}/config`:** All `/v1/slots/{gameId}/...` routes (including `/config`) require a valid RS256 player JWT (`AC-SITE-2`), since Guests see game summaries in the public Lobby (`GET /v1/lobby/games`) and are prompted to authenticate before launching a game. If a future requirement calls for public unauthenticated paytable previews, `/config` can be relaxed without breaking authenticated callers.
3. **Clock Synchronization:** `casino` and `slot-engine` clocks stay within 30 seconds of UTC (consistent with `ADR-006 §7`).

### Open Questions
- **None blocking handoff.** One minor HTTP status choice (`202 Accepted` vs. `409 Conflict` with `ROUND_IN_PROGRESS` for in-flight same-key replay in `AC-RND-9`) is intentionally delegated to API Designer (`WI-SE-003`) to lock cleanly in `openapi.yaml`.

### Handoff Checklist
- **→ Architect (`agents/02-design/architect.md`):** Pick up `WI-SE-001` (Slice 0 read-only lookup addendum) and `WI-SE-002` (`casino-games/slot-engine/architecture.md`), then lead the `WI-SE-005` Math Ceremony for `classic-3reel`.
- **→ API Designer (`agents/02-design/api-designer.md`):** Pick up `WI-SE-001` (`casino/openapi-internal-wallet.yaml` addendum) and `WI-SE-003` (`casino-games/slot-engine/openapi.yaml` + `GameCatalogItem.launchPath` spec).
- **→ Product Designer (`agents/02-design/product-designer.md`):** Pick up `WI-SE-004` (`classic-3reel` UI spec, design tokens, bridge contract, strict CSP & WCAG 2.2 AA).
- **→ QA Engineer (`agents/04-verify/qa-engineer.md`):** Review all 44 ACs (`AC-RND-1..18`, `AC-MATH-1..12`, `AC-UI-1..14`) and 8 concurrency scenarios (`CONC-RND-1..8`) ahead of `WI-SE-013`.
- **→ Security Reviewer (`agents/04-verify/security-reviewer.md`):** Flagged early for JWKS fail-closed auth, Service JWT boundary, cross-player round isolation, strict CSP, `403 SELF_EXCLUDED` teardown, and clean-room `provenance` (`WI-SE-014`).
- **→ Task Coordinator (`agents/meta/task-coordinator.md`):** Create board issues in `gnovoab/ai-task-board` from `WI-SE-001` through `WI-SE-016` respecting the dependency chain.
