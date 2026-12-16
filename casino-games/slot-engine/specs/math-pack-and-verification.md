# Feature Specification (SDD) — Two-Artifact Math Packs, Exact Integer Kernel & Verification Pipeline

**Role:** Business Analyst (`agents/01-discovery/business-analyst.md`)  
**Project:** `online-casino / casino-games/slot-engine`  
**Capability IDs:** `REQ-MT-001` – `REQ-MT-004`  
**Scope:** Slice 1 (`classic-3reel` v1.0.0) & Slice 1b (5-Reel Multi-Payline Config-Only Reuse Proof)  
**Date:** 2026-12-16  
**Status:** Ready for Architecture, Math Discovery & QA Review  
**Related Documents:** [`../requirements-phase-1.md`](../requirements-phase-1.md), [`../concept-brief.md`](../concept-brief.md), [`slot-round-lifecycle.md`](slot-round-lifecycle.md), [`classic-3reel-and-ui.md`](classic-3reel-and-ui.md)

---

## 1. Overview & Business Goal

### 1.1 Business Goal
Enable `slot-engine` to host a growing catalog of fair, auditable, play-money slot games configured declaratively through **immutable versioned math packs** decoupled from game/Lobby presentation descriptors. Every game's theoretical return-to-player (RTP), volatility, hit frequency, and payout ceiling must be mathematically verified directly against the **exact production Java evaluator**—with zero floating-point rounding drift, strict clean-room IP provenance, and zero core evaluator rewrites when onboarding additional payline games (proven in Slice 1b).

---

## 2. Two-Artifact Configuration Model — `REQ-MT-001`

Every slot game is defined by **two distinct, strictly validated JSON artifacts**:

### 2.1 Artifact 1 — Game Descriptor (`slots/games/<gameId>.json`)
Binds a public Lobby/API `gameId` to an immutable certified Math Pack and defines commercial/presentation configuration that may evolve independently of certified math:
- `gameId`: Lowercase kebab-case identifier matching `^[a-z0-9][a-z0-9-]{0,63}$` (must match the filename `<gameId>.json` and the `casino` Lobby catalog / `allowedGameIds` entry).
- `displayName` & `description`: Human-readable strings (free of third-party commercial trademarks).
- `mathModelRef`:
  - `mathModelId`: Identifier of the target math model (e.g., `classic-3reel`).
  - `activeVersion`: SemVer string pointing to an existing immutable math pack (e.g., `1.0.0`).
- `betting`:
  - `coinValuesMinorUnits`: Non-empty, strictly ascending array of positive 64-bit integers (`long > 0`, where `1 PLAY = 100 minor units`).
  - `defaultCoinValueMinorUnits`: Must exist inside `coinValuesMinorUnits`.
  - `maxWinMultiplier`: Positive integer ceiling on total round win relative to `totalBet`, satisfying `ADR-006` wallet bounds:
    - `minBetMinorUnits = min(coinValuesMinorUnits) * costInCredits >= 1` (`0.01 PLAY`).
    - `maxBetMinorUnits = max(coinValuesMinorUnits) * costInCredits <= effectiveMaxWagerAmount` (in minor units).
    - `maxBetMinorUnits * maxWinMultiplier <= effectiveMaxPayoutAmount` (in minor units).
- `presentation`: UI-only hints (e.g., `stripPreviewPadding` for non-scoring decorative symbols above/below the visible reel window, theme/skin key).
  - **Strict Isolation Rule:** `presentation` lives strictly **outside** the SHA-256-hashed Math Pack and MUST NEVER influence payline evaluation or consume outcome `RngPort` calls.

### 2.2 Artifact 2 — Immutable Versioned Math Pack (`slots/math/<mathModelId>/<semver>.json`)
Defines the complete, deterministic, server-authoritative mathematical model of a slot game. Once verified and committed, a `(mathModelId, version)` pack is **immutable**—any math adjustment requires bumping the SemVer version and re-running verification.

The entire canonical Math Pack content is SHA-256 hashed (`mathHash`), stamped onto every `game_rounds` record for auditability, and verified against the committed math verification report.

Required Math Pack sections:
1. **Header Metadata:**
   - `schemaVersion`: Positive integer (`1` in Slice 1).
   - `mathModelId`: Lowercase kebab-case identifier matching directory `<mathModelId>`.
   - `version`: SemVer string (`MAJOR.MINOR.PATCH`) matching filename `<semver>.json`.
   - `mechanicType`: Generic, non-trademarked mechanic identifier (e.g., `FIXED_PAYLINES`; future slices add `WAYS`, `DYNAMIC_WAYS`, `CLUSTER_CASCADES`, `SCATTER_PAYS`, etc.).
   - `targetRtpBps`: Target theoretical RTP expressed as an **integer in basis points** (e.g., `9600` = `96.00%`; must be within `(0, 10000)`).
2. **Mandatory `provenance` Block:**
   - `referenceUrls`: Non-empty list of structural reference URLs or workspace reference identifiers consulted during Math Discovery.
   - `license`: Explicit statement of clean-room originality / compatible reference licensing (rejecting unknown-license or copyleft verbatim copies).
   - `originality`: Explicit declaration confirming the reel strips, paytables, symbols, and names are original clean-room works (never copied verbatim from commercial PAR sheets or legacy catalogs).
3. **`board` Geometry:**
   - `defaultReelHeights`: Non-empty integer array defining the visible row count per reel (e.g., `[3, 3, 3]` for `classic-3reel`; `[3, 3, 3, 3, 3]` for Slice 1b 5-reel; future slices support asymmetric grids like `[2, 3, 4, 4, 3, 2]` and optional `modeReelHeights`).
4. **Explicit ASCII `symbols[]` Registry:**
   - Every symbol has an explicit `id` matching **`^[A-Z0-9_]{1,24}$`** (strict uppercase ASCII only — zero non-ASCII homoglyphs or whitespace), a display label, and a typed `role` (`REGULAR`, `WILD`, `SCATTER`; future slices extend with `MYSTERY`, `CASH_TAG`, `COLLECTOR`).
   - Symbol IDs MUST be unique within the pack.
5. **`evaluation` Rules:**
   - `mode`: Evaluation rule (e.g., `PAYLINES_LEFT_TO_RIGHT` in Slice 1 & 1b).
   - `costInCredits`: Strictly positive integer (`> 0`) representing the fixed credit cost per spin (e.g., `5` for 5 fixed paylines).
   - `paylines[]`: Non-empty ordered list of payline definitions; each payline defines one valid row index `0 <= row < defaultReelHeights[reelIndex]` for every reel, with unique payline IDs and zero duplicate coordinate paths.
6. **Integer `paytable[]`:**
   - Entries map `(symbolId, matchCount)` (and optional payline/scatter scope) to **`payInCredits`** (strictly positive 64-bit integer `long > 0`, **zero floats**).
   - Every referenced `symbolId` MUST exist in `symbols[]`, and `matchCount` MUST be within `[1, reelCount]`.
7. **Mode-Scoped `reelSets[]`:**
   - At least one base reel set (`BASE`) containing exactly `reelCount` reel strips.
   - Each strip is a non-empty ordered array of valid `symbolId`s from `symbols[]` with `strip.length >= defaultReelHeights[reelIndex]` (so a visible window never wraps onto the same stop index twice).
   - Schema allows future additive `extendsReelSetId` / `reelOverrides` without breaking v1 packs.
8. **Weight-Only `weightedTables` (Optional in Slice 1, Required Pattern for Weighted Draws):**
   - Any weighted selection table MUST specify **positive integer `weight` (`long > 0`) values only**.
   - Precomputed manual cumulative bounds (`rangeWidth`, `rangeCeiling`, floating-point probabilities) are **forbidden** in JSON to prevent human authoring/summation bugs.
9. **Additive Discriminated `features[]`:**
   - Empty list `[]` permitted for base-only games (`classic-3reel`).
   - Each feature entry uses an explicit type discriminator (`type`) with strict schema validation (unknown properties and implicit type coercions rejected fail-fast; zero untyped key-value trigger maps).
10. **Finite Execution Caps:**
    - Explicit positive integer bounds: `maxFeatureSpins` (`>= 0`, `0` when no free spins), `maxRespins` (`>= 0`), `maxStepsPerRound` (`>= 1`), and `maxWinCapInCredits` (`>= 1`).
    - `maxWinCapInCredits` MUST NOT exceed `costInCredits * maxWinMultiplier` for any Game Descriptor binding that Math Pack.

---

## 3. Exact Integer Arithmetic, Unbiased RNG & Fail-Fast Validation — `REQ-MT-002`

### 3.1 Exact Integer Credit & Minor-Unit Math Kernel
- The math kernel operates as a pure, framework-free deterministic domain module with **zero floating-point types** (`float`/`double`) in bet, paytable, or payout calculations.
- **Exact Money Mapping:**
  - `1.00 PLAY` = `100` minor units (`long`).
  - `totalBetMinorUnits = Math.multiplyExact(coinValueMinorUnits, costInCredits)`.
  - `lineWinMinorUnits = Math.multiplyExact(payInCredits, coinValueMinorUnits)`.
  - `totalWinMinorUnits = min(sum(lineWinMinorUnits), Math.multiplyExact(maxWinCapInCredits, coinValueMinorUnits))` (using exact overflow-checked addition/multiplication).
  - Conversion to/from 2-decimal `BigDecimal` occurs strictly at the REST API and database boundaries.
- **Unbiased RNG (`RngPort`):**
  - All random reel stops and weighted draws MUST flow through an injected `RngPort` providing unbiased uniform integers in `[0, bound)`.
  - Production uses a cryptographically strong RNG; verification and golden tests inject deterministic/seeded implementations.
  - Non-cryptographic global RNGs and modulo-biased reductions are strictly prohibited in production math logic (enforced by automated architecture rules).

### 3.2 Fail-Fast Validation (Build-Time `./gradlew check` AND Service Startup)
The exact same validation suite MUST run during **both** `./gradlew check` and `slot-engine` application startup, failing fast (blocking build or aborting startup) on any violation:
1. **Strict Deserialization:** Unknown JSON properties fail immediately; implicit type coercions (e.g., stringified integers `"100"`, floats `10.5` in integer fields, numeric booleans) are rejected.
2. **ASCII & Closed Symbol Universe:** Every symbol ID in `symbols[]` matches `^[A-Z0-9_]{1,24}$`; every symbol referenced in `reelSets[]`, `paytable[]`, `weightedTables`, and `features[]` exists in `symbols[]`.
3. **Board, Strip & Payline Integrity:** Reel counts match `defaultReelHeights.length`; every reel strip has `length >= visibleRows`; every payline coordinate is in bounds and no two paylines share identical coordinates.
4. **Weight-Only Tables & Execution Caps:** Every weighted table entry has `weight > 0` and total weight does not overflow `long`; all finite execution caps are present and consistent.
5. **Betting & `ADR-006` Ceiling Compliance:** `coinValuesMinorUnits` strictly ascending and positive; `defaultCoinValueMinorUnits` is an allowed value; `minBet >= 0.01 PLAY`, `maxBet <= effectiveMaxWagerAmount`, `maxBet * maxWinMultiplier <= effectiveMaxPayoutAmount`, and `maxWinCapInCredits <= costInCredits * maxWinMultiplier`.
6. **`provenance` & Trademark Hygiene:** Mandatory `provenance` fields (`referenceUrls`, `license`, `originality`) are non-empty; disallowed trademarked terms (e.g., `Megaways`) are rejected.
7. **`mathHash` Report Parity:** Computed SHA-256 `mathHash` of each loaded Math Pack MUST match the `mathHash` recorded in its committed verification report. Any unverified edit to a Math Pack immediately breaks both `./gradlew check` and service startup.

---

## 4. Exact Combinatorial Proof, Sharded Java Monte Carlo & Slice 1b Reuse — `REQ-MT-003`

### 4.1 Verification Pipeline (`./gradlew verifySlotMath`)
- Math certification runs via a dedicated, cacheable Gradle verification task (`./gradlew verifySlotMath`) executing directly against the **exact production Java evaluator** (ensuring 100% parity between certified math and live gameplay).
- Throwaway Python or spreadsheet scratchpads used during exploratory tuning MUST NEVER be committed as build or certification truth.
- **Two Verification Tiers:**
  1. **Exact Combinatorial RTP Proof (Mandatory for small state spaces where total stop combinations `<= 10,000,000`, including `classic-3reel` e.g. \(32^3 = 32,768\)):** Enumerates 100% of reel-stop combinations through the production evaluator to compute exact theoretical RTP (zero sampling error), exact hit frequency, exact variance/standard deviation, and exact maximum win.
  2. **Deterministic Sharded Java Monte Carlo Simulation (Mandatory for all Math Packs):**
     - Executes a fixed deterministic spin count split across fixed deterministic shards with ordered reduction so identical inputs and seeds produce byte-for-byte reproducible statistics across machines and CPU core counts.
     - Minimum spin counts: **10,000,000 spins** for Slice 1 (`classic-3reel`) and Slice 1b (5-Reel Multi-Payline); scales to **100,000,000 spins** for high-volatility / jackpot slices.
     - For games with multiple bet modes or future player-choice branches, **every** bet mode and choice branch MUST be certified separately.
- **Verification Pass Thresholds:**
  - Exact combinatorial RTP (when applicable) matches `targetRtpBps` within the agreed tolerance (e.g., `± 5 bps` / `± 0.05%`, or exact equality when `targetRtpBps` is set from exact PAR calculation).
  - Monte Carlo observed RTP lies within the **95% confidence interval (`ci95`)** of the exact/target RTP.
  - Observed maximum win never exceeds `maxWinCapInCredits`.
- **Committed Verification Artifacts (per `<mathModelId>/<semver>`):**
  - PAR sheet: `docs/math/<mathModelId>-<semver>.md` (human-readable reel strips, paytable, hit rates, RTP breakdown, volatility index, provenance summary).
  - Checksummed verification report (JSON/Markdown) recording: `mathModelId`, `mathVersion`, `mathHash`, `verificationMode`, `seed`, `spinCount`, `shardCount`, `exactRtpBps` (when applicable), `observedRtp`, `stdDev`, `hitFreq`, `maxObservedWinCredits`, `ci95Low`, `ci95High`, and verification status (`PASSED`).
- **Fast `./gradlew check` Guard:** `./gradlew check` runs strict schema/cross-reference/`mathHash` validation, deterministic golden-spin tests, and a fast seeded smoke simulation (completing in seconds) without requiring the full 10M-spin run on every local compile cycle.

### 4.2 Slice 1b — Config-Only Reuse Proof (5-Reel Multi-Payline)
- Immediately following Slice 1, a **5-Reel Multi-Payline** slot (e.g., 5×3 grid, 10–20 fixed paylines, including `WILD` substitution and `SCATTER` payout symbols) MUST be onboarded using:
  - A new Game Descriptor (`slots/games/<5reel-gameId>.json`),
  - A new Immutable Versioned Math Pack (`slots/math/<5reel-model>/1.0.0.json`),
  - Its PAR sheet & `./gradlew verifySlotMath` verification report (10M-spin deterministic sharded Monte Carlo),
  - A new unique PixiJS UI skin and Lobby catalog registration,
  - **With ZERO rewrites to the core payline evaluator** (proving the engine is genuinely reusable and config-driven).

---

## 5. Build-Time Math Discovery & Engineering Ceremony Workflow — `REQ-MT-004`

To prevent ad-hoc math hacks and architectural decay across slices, every new slot type follows a lightweight, repeatable ceremony documented in **`casino-games/slot-engine/math-ceremony-checklist.md`** (authored during Slice 1 and refined after the first run):

1. **AI + Human Math Discovery (Clean-Room):**
   - Consult structural reference sources only:
     - `http://easy.vegas/games/slots/par-sheets`
     - Academic slot PAR-sheet literature (e.g., Harrigan & Dixon)
     - Open-source GitHub slot math / simulator repositories
     - Internal `projects/docu/Math Models/4/` catalog strictly for structural understanding of post-MVP mechanics.
   - **Clean-Room Rule:** Never copy legacy JSON files, commercial game names, trademarks, typos, or non-ASCII homoglyphs verbatim. Author original symbols, reel strips, paytables, PAR sheet, and `provenance` metadata.
2. **Engineering Ceremony Gate (Human-in-the-Loop):**
   - Panel: **Architect + Backend Developer + Principal Developer** (with **Enterprise Reviewer** audit at milestone gates).
   - Reviews: PAR sheet, two-artifact JSON schema impacts, `provenance` cleanliness, finite execution caps, state-machine/locking impacts, and Wallet/Jackpot concurrency effects.
   - Output: Signed-off integration decision (updating `architecture.md` / ADRs if a new mechanic primitive is introduced) before implementation starts.
3. **Verification & Commit:**
   - Run `./gradlew verifySlotMath` against production Java code and commit the checksummed verification report alongside the PAR sheet and immutable Math Pack.

---

## 6. Acceptance Criteria (Given-When-Then)

### AC-MATH-1: Two-Artifact Separation Decouples Presentation & Bet Tiers From `mathHash`
- **Given** a valid Game Descriptor (`slots/games/classic-3reel.json`) references immutable Math Pack `slots/math/classic-3reel/1.0.0.json`
- **When** a UI-only `presentation` hint (such as `stripPreviewPadding`) or an allowed bet tier within ceilings is updated in the Game Descriptor while the Math Pack file is unchanged
- **Then** the computed SHA-256 `mathHash` of `classic-3reel/1.0.0` remains identical, `mathHash` parity with the verification report still passes, and outcome evaluation for any given `RngPort` stop sequence is completely unchanged (presentation never consumes outcome `RngPort` calls).

### AC-MATH-2: Exact Integer Arithmetic & Overflow Safety
- **Given** a Math Pack with `costInCredits = 5`, `payInCredits = 250`, and a Game Descriptor with `coinValueMinorUnits = 20` (`0.20 PLAY`)
- **When** a spin wins that payline
- **Then** `totalBetMinorUnits = 100` (`1.00 PLAY`) and `totalWinMinorUnits = 5000` (`50.00 PLAY`) are computed strictly with exact 64-bit integer arithmetic (`long`) with zero floating-point intermediate conversions
- **And** any arithmetic configuration that would overflow 64-bit integer bounds is rejected fail-fast at validation time.

### AC-MATH-3: Unbiased `RngPort` & No Modulo Bias
- **Given** a reel strip of length `L` (e.g., `L = 32` or a non-power-of-two `L = 37`)
- **When** the evaluator selects a reel stop or a weighted table entry
- **Then** it invokes the injected `RngPort` bounded uniform draw without modulo reduction bias, and automated architecture tests fail the build if production math code calls `Math.random()`, `new Random()`, or `ThreadLocalRandom`.

### AC-MATH-4: Strict Deserialization Rejects Unknown Properties & Implicit Coercions
- **Given** a Game Descriptor or Math Pack JSON contains an unexpected unknown field (e.g., `"extraField": true`) OR a stringified integer (e.g., `"payInCredits": "50"`) OR a decimal float in an integer credit field (e.g., `"payInCredits": 50.5`)
- **When** `./gradlew check` runs or `slot-engine` starts up
- **Then** loading fails fast with a clear validation error identifying the offending file and field, and the service refuses to start.

### AC-MATH-5: Closed ASCII Symbol Universe & Strip/Payline Structural Validation
- **Given** a Math Pack violates any structural invariant:
  - a symbol ID contains non-ASCII, lowercase, or whitespace characters (failing `^[A-Z0-9_]{1,24}$`), OR
  - a reel strip or paytable entry references a symbol ID not declared in `symbols[]`, OR
  - a reel strip has fewer stops than the reel's visible row height (`strip.length < visibleRows`), OR
  - a payline contains an out-of-bounds row index or duplicates another payline's coordinates
- **When** `./gradlew check` runs or `slot-engine` starts up
- **Then** validation fails fast and aborts the build or service startup.

### AC-MATH-6: Weight-Only Tables & Finite Execution Caps Enforced
- **Given** a Math Pack contains a weighted table entry with `weight <= 0` or forbidden manual cumulative ceiling fields, OR omits/sets invalid finite execution caps (`maxStepsPerRound < 1`, `maxWinCapInCredits < 1`, negative feature/respin caps)
- **When** `./gradlew check` runs or `slot-engine` starts up
- **Then** validation fails fast and aborts the build or service startup.

### AC-MATH-7: `ADR-006` Wager & Payout Ceiling Enforcement
- **Given** a Game Descriptor configures `coinValuesMinorUnits` and `maxWinMultiplier` such that `minBet < 0.01 PLAY`, OR `maxBet > effectiveMaxWagerAmount`, OR `maxBet * maxWinMultiplier > effectiveMaxPayoutAmount`, OR the Math Pack's `maxWinCapInCredits > costInCredits * maxWinMultiplier`
- **When** `./gradlew check` runs or `slot-engine` starts up
- **Then** validation fails fast and prevents the misconfigured game from starting or passing CI.

### AC-MATH-8: Provenance Hygiene & `mathHash` Verification Parity
- **Given** a Math Pack omits required `provenance` metadata (`referenceUrls`, `license`, `originality`), contains a prohibited commercial trademark term, OR is modified after verification so its SHA-256 `mathHash` no longer matches the committed verification report
- **When** `./gradlew check` runs or `slot-engine` starts up
- **Then** validation fails fast with a clear `provenance` or `mathHash` mismatch error.

### AC-MATH-9: Exact Combinatorial Proof & Deterministic Sharded Monte Carlo (`classic-3reel` v1.0.0)
- **Given** `classic-3reel` v1.0.0 has a finite enumerable stop space (e.g., `<= 10,000,000` combinations)
- **When** `./gradlew verifySlotMath` executes against the production Java evaluator
- **Then** 100% exact combinatorial evaluation completes and matches `targetRtpBps` within tolerance
- **And** a 10,000,000-spin deterministic sharded Monte Carlo run completes with observed RTP inside `ci95`, `maxObservedWinCredits <= maxWinCapInCredits`, and re-running with the same seed and shard count produces **identical** output metrics
- **And** the committed verification report records `{ mathModelId, mathVersion, mathHash, seed, spinCount, shardCount, exactRtpBps, observedRtp, stdDev, hitFreq, maxObservedWinCredits, ci95Low, ci95High }`.

### AC-MATH-10: Golden-Spin Determinism & Fast `./gradlew check` Smoke Run
- **Given** known deterministic stop sequences for `classic-3reel` v1.0.0 (covering losing spin, single-line win, multi-line simultaneous win, highest-paying symbol win, and win-cap boundary)
- **When** `./gradlew check` runs
- **Then** every golden spin produces exact expected `steps[]`, winning payline IDs, and `totalWinMinorUnits`, and the fast seeded smoke simulation passes within seconds.

### AC-MATH-11: Slice 1b Config-Only Reuse Proof (5-Reel Multi-Payline)
- **Given** Slice 1 (`slot-engine` core + `classic-3reel`) is complete
- **When** a 5-Reel Multi-Payline game (5×3, 10–20 fixed paylines, `WILD` substitution + `SCATTER` payout) is onboarded via a new Game Descriptor, new Immutable Versioned Math Pack (`1.0.0`), PAR sheet, `./gradlew verifySlotMath` 10M-spin verification report, and unique PixiJS UI
- **Then** the game passes all validation, golden-spin, and verification gates with **zero code rewrites to the core payline evaluator**.

### AC-MATH-12: Math Discovery & Engineering Ceremony Checklist Completed
- **Given** a new slot type is proposed (starting with `classic-3reel` in Slice 1)
- **When** Math Discovery concludes before implementation begins
- **Then** `casino-games/slot-engine/math-ceremony-checklist.md` exists and is executed, the clean-room PAR sheet (`docs/math/<mathModelId>-<semver>.md`) and `provenance` block document structural references (including `http://easy.vegas/games/slots/par-sheets`, academic/GitHub references, or clean-room structural notes from `projects/docu/Math Models/4/`), and the Engineering Ceremony panel (**Architect + Backend Developer + Principal Developer**) records its sign-off prior to coding.
