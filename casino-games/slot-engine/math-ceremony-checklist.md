# Slot Math Discovery & Engineering Ceremony Checklist

**Role:** Architect (`agents/02-design/architect.md`) with Backend Developer and Principal Developer ceremony panel  
**Project:** `online-casino / casino-games/slot-engine`  
**Requirement:** `REQ-MT-004` ([`specs/math-pack-and-verification.md`](specs/math-pack-and-verification.md) §5)  
**Acceptance criterion:** `AC-MATH-12`  
**Status:** Authored for Slice 1 (`classic-3reel` v1.0.0); refine after each subsequent slot ceremony.

This is a lightweight, repeatable ceremony run **before** any new slot type's math or engine changes merge. It prevents ad-hoc math hacks, clean-room contamination, and silent drift between certified math and the production Java evaluator. Every new slot model (Slice 1b 5-Reel Multi-Payline and later slices) completes Steps 1–4 in order.

---

## Step 1 — AI + Human Math Discovery (Clean-Room)

### 1.1 Select the target mechanic
- Name the mechanic in generic, non-trademarked terms (for example `FIXED_PAYLINES`, `WAYS`, `DYNAMIC_WAYS`, `CLUSTER_CASCADES`, `SCATTER_PAYS`, `HOLD_AND_WIN`).
- Confirm the slice scope and explicitly record any mechanics deferred out of the slice.
- If the mechanic requires a new kernel/state-machine primitive, the Architect amends `architecture.md` / ADRs **before** implementation (see Step 2 gate).

### 1.2 Consult structural references only
Use references strictly for structural understanding of PAR-sheet layout, probability modeling, and mechanic shape:
- `http://easy.vegas/games/slots/par-sheets`
- Academic PAR-sheet literature (for example Harrigan & Dixon)
- Open-source GitHub slot-math / simulator repositories (targeted structural searches)
- Internal `projects/docu/Math Models/4/` catalog for post-MVP mechanic structure only

**Clean-room rule (non-negotiable):**
- Never copy legacy JSON files, commercial game names, trademarked mechanic names, branded assets, typos, non-ASCII homoglyphs, commercial PAR sheets, or unknown-license/copyleft tables verbatim.
- Author original ASCII symbol IDs matching `^[A-Z0-9_]{1,24}$`, original reel strips, original integer paytables, original paylines, original PAR sheet prose, and an explicit `provenance` block.
- Do not place third-party commercial trademark terms anywhere in a Math Pack or Game Descriptor.

### 1.3 Author the two artifacts and PAR sheet at the canonical paths
- Game Descriptor: `casino-games/slot-engine/backend/src/main/resources/slots/games/<gameId>.json`
  - `gameId` matches `^[a-z0-9][a-z0-9-]{0,63}$` and the filename.
  - `mathModelRef` points to the immutable `(mathModelId, activeVersion)`.
  - Exact integer betting (`coinValuesMinorUnits` strictly ascending positive `long`, `defaultCoinValueMinorUnits` in the list, `maxWinMultiplier` positive) satisfying `ADR-006` ceilings:
    - `minBetMinorUnits = min(coins) * costInCredits >= 1` (`0.01 PLAY`)
    - `maxBetMinorUnits = max(coins) * costInCredits <= effectiveMaxWagerAmount` (`10,000.00 PLAY` global ceiling)
    - `maxBetMinorUnits * maxWinMultiplier <= effectiveMaxPayoutAmount` (`1,000,000.00 PLAY` global ceiling)
  - UI-only `presentation` hints stay outside the hashed Math Pack and never consume outcome `RngPort` calls.
- Immutable Math Pack: `casino-games/slot-engine/backend/src/main/resources/slots/math/<mathModelId>/<semver>.json`
  - Header: `schemaVersion` (`1` in Slice 1), `mathModelId`, `version`, `mechanicType`, `targetRtpBps` in `(0, 10000)`.
  - Mandatory non-empty `provenance`: `referenceUrls`, `license`, `originality`.
  - `board.defaultReelHeights[]` (and mode heights only when a mechanic needs them).
  - Closed ASCII `symbols[]` (`id`, display `label`, typed `role`).
  - `evaluation.mode` (`PAYLINES_LEFT_TO_RIGHT` in Slice 1/1b), `costInCredits > 0`, ordered `paylines[]` with unique IDs, in-bounds rows, and no duplicate coordinate paths.
  - Integer `paytable[]` entries `(symbolId, matchCount, scope?, payInCredits)` — `payInCredits` strictly positive `long`, **zero floats/strings**. `scope` defaults to `PAYLINE`; `SCATTER` scope is for `SCATTER`-role symbols only.
  - Mode-scoped `reelSets[]` with at least `BASE`, exactly `reelCount` strips, each `length >= visibleRows`, every symbol declared.
  - Optional `weightedTables[]` using positive integer `weight` only (no manual cumulative bounds or floating probabilities).
  - Additive discriminated `features[]` (`[]` for base-only games).
  - Finite caps: `maxFeatureSpins >= 0`, `maxRespins >= 0`, `maxStepsPerRound >= 1`, `maxWinCapInCredits >= 1` and `<= costInCredits * maxWinMultiplier` for every binding descriptor.
  - No unexplained extra properties; strict deserialization will reject unknown fields and implicit coercions.
- PAR sheet: `casino-games/slot-engine/docs/math/<mathModelId>-<semver>.md`
  - Reel strips, paytable, paylines, RTP proof/breakdown, hit frequency, variance/std-dev, max win, provenance summary, clean-room declaration, target tolerance check, canonical `mathHash`, and ceremony record.
- `mathHash` is SHA-256 over the UTF-8 **canonical** serialization of the parsed pack (recursively key-sorted, compact separators). Formatting/key-order edits do not change it; any semantic edit does and requires a SemVer bump and re-verification.

### 1.4 Discovery computation hygiene
- Optional throwaway Python/spreadsheet scratchpads may tune strips/paytable during discovery.
- **Never commit scratch code, notebooks, or spreadsheets as build or certification truth.**
- Prefer a small enumerable stop space where exact combinatorial proof is feasible (for example `classic-3reel` 32³ = 32,768).
- Record the discovery calculation in the PAR sheet, but mark production certification as pending the Java `./gradlew verifySlotMath` report.

### Step 1 exit checklist
- [ ] Structural references recorded in `provenance.referenceUrls` (non-empty).
- [ ] `provenance.license` and `provenance.originality` explicitly declare clean-room authorship.
- [ ] All symbol IDs match `^[A-Z0-9_]{1,24}$`; no trademarks, legacy copies, or homoglyphs.
- [ ] All money/credit fields are integers; no floats; overflow worst case fits signed `long`.
- [ ] Paylines valid, unique, in bounds; reel strips valid (`length >= visibleRows`); closed symbol universe.
- [ ] Finite caps present and consistent (`maxWinCapInCredits <= costInCredits * maxWinMultiplier`).
- [ ] Game Descriptor betting tiers pass `ADR-006` ceilings.
- [ ] PAR sheet authored with exact combinatorial/target tolerance check and canonical `mathHash`.
- [ ] `schemaVersion` and pack version set; no unverified post-discovery edits.

---

## Step 2 — Engineering Ceremony Panel Gate (Human-in-the-Loop)

Convene **Architect + Backend Developer + Principal Developer** before implementation of the new math/engine changes starts. **Enterprise Reviewer** audits at milestone gates. Look for a recorded, signed-off integration decision (and ADR updates if a new mechanic primitive is introduced) before coding.

### 2.1 Panel review checklist
**PAR sheet & math**
- [ ] Target RTP, exact combinatorial RTP (when state space `<= 10,000,000`), tolerance, hit frequency, variance/std-dev, and max win are documented and internally consistent.
- [ ] Paytable credits and reel strips are original; symbol set, paylines, and any `WILD`/`SCATTER` semantics match the kernel rules in `architecture.md` §11.3 (§11.2 for `scope`).
- [ ] Any special payout rule that the current kernel cannot express is either omitted or escalated to an ADR amendment **before** implementation.
- [ ] `maxWinCapInCredits` behavior is clear (clamped or never reached) and reflected in stats.

**Two-artifact JSON schema impacts**
- [ ] Game Descriptor binding and betting fields match the schema; `presentation` does not affect `mathHash` or evaluation.
- [ ] Math Pack fields match §11.1–§11.2 and remain extensible (`extendsReelSetId` / `reelOverrides`, discriminated `features[]`); no untyped trigger maps.
- [ ] Strict deserialization expectations documented (unknown properties, duplicate keys, coercion rejection).
- [ ] Any schema extension is additive and does not break existing v1 packs.

**Provenance & IP hygiene**
- [ ] `referenceUrls`, `license`, `originality` are non-empty and accurately describe structural-only sources.
- [ ] Trademark/legacy-copy review clean; no commercial names, legacy JSON, or unknown-license content.

**Finite execution caps & arithmetic**
- [ ] `maxFeatureSpins`, `maxRespins`, `maxStepsPerRound`, `maxWinCapInCredits` present and bounded.
- [ ] Worst-case arithmetic across allowed coins (`maxCoin * cost`, `payInCredits * maxCoin`, total line/scatter sum, `maxWinCapInCredits * maxCoin`) fits `long` with exact overflow checks.
- [ ] `ADR-006` wager/payout ceilings and `maxWinCapInCredits <= costInCredits * maxWinMultiplier` pass.

**State machine, locking, wallet & concurrency effects**
- [ ] Confirm whether the mechanic changes round states, `steps[]` types, bet modes, or `AWAITING_ACTION` behavior.
- [ ] Confirm no new persisted player state, no cross-spin state, and no changes to wallet `WAGER`/`PAYOUT` semantics or sweeper locking without an ADR.
- [ ] Confirm every bet mode / player-choice branch (when present) will be certified separately.
- [ ] Confirm deterministic `RngPort` usage and no modulo bias; all randomness stays server-side.

**Executable checklist / #112 handoff**
- [ ] Name the `./gradlew check` negative fixtures and golden spins (losing, single-line, multi-line, top-symbol, win-cap boundary; parameterized `WILD`/`SCATTER` fixtures once applicable).
- [ ] Name the `./gradlew verifySlotMath` mode(s), spin counts (10M Slice 1/1b; 100M high-volatility/jackpot), seed/shard determinism, and committed report format with `mathHash`.
- [ ] Record open items and owner (usually Backend Developer under the math implementation work item).

### Step 2 output
- Signed-off integration decision (recorded in the ceremony record below; ADR amendments if required).
- Implementation is blocked until this gate is recorded.

---

## Step 3 — Verification & Commit

- [ ] Run strict validation + golden spins + fast smoke: `cd casino-games/slot-engine/backend && ./gradlew check`.
- [ ] Run certification against the **exact production Java evaluator**: `./gradlew verifySlotMath`.
  - Exact combinatorial proof when total stop combinations `<= 10,000,000`.
  - Deterministic sharded Java Monte Carlo for every pack (minimum 10,000,000 spins for Slice 1/1b; re-running with the same seed/shard count yields byte-identical metrics).
  - Pass thresholds: exact RTP within `±5 bps` of `targetRtpBps` (or exact equality when PAR-derived), Monte Carlo observed RTP inside `ci95`, observed max win `<= maxWinCapInCredits`.
- [ ] Commit the checksummed verification report alongside the PAR sheet and immutable Math Pack. The report records `{ mathModelId, mathVersion, mathHash, verificationMode, seed, spinCount, shardCount, exactRtpBps?, observedRtp, stdDev, hitFreq, maxObservedWinCredits, ci95Low, ci95High, status }` and its `mathHash` must equal the loaded pack hash (`./gradlew check` and startup both enforce parity).
- [ ] Confirm no scratchpad code or generated temp files are committed.
- [ ] Do not record `observedRtp` or Monte Carlo results until the Java run actually produces them.

---

## Step 4 — Unique PixiJS UI & Lobby Registration

- [ ] Product Designer authors the unique game UI spec/design tokens; Frontend Developer builds the unique PixiJS skin consuming only the server-authoritative `steps[]` script (no client-side outcome computation or RNG).
- [ ] Typed React ↔ PixiJS bridge, strict CSP (`no unsafe-eval`, `no unsafe-inline`), `webglcontextlost` recovery, and WCAG 2.2 AA behaviors are covered.
- [ ] Register `gameId` and nullable `launchPath` in the `casino` Lobby catalog (status `AVAILABLE`) and add the `gameId` to `allowedGameIds`.
- [ ] Run frontend `npm run check` and backend/service quality gates; record results in the PR.

---

## Ceremony Record / Sign-Off Template

Copy this block into the PAR sheet (or a linked ceremony record) for each new `(mathModelId, version)` and attach it to the PR.

```markdown
## Engineering Ceremony Record — <mathModelId> v<semver>

- **Date:** YYYY-MM-DD
- **Work item / issue:** #<issue> (<WI-id>)
- **Mechanic:** <mechanicType> — <one-line scope>
- **Branch / base commit:** <branch> from <base-sha>

### Artifacts reviewed
| Artifact | Path | Hash / reference |
| --- | --- | --- |
| Game Descriptor | `casino-games/slot-engine/backend/src/main/resources/slots/games/<gameId>.json` | raw SHA-256 `<...>` |
| Immutable Math Pack | `casino-games/slot-engine/backend/src/main/resources/slots/math/<mathModelId>/<semver>.json` | canonical `mathHash` `<...>` |
| PAR sheet | `casino-games/slot-engine/docs/math/<mathModelId>-<semver>.md` | self-excluded / reviewed revision |
| Ceremony checklist | `casino-games/slot-engine/math-ceremony-checklist.md` | this guide |

### Panel review record
| Role | Focus | Date | Verdict / evidence |
| --- | --- | --- | --- |
| Architect | PAR sheet, schema impact, ADR need, provenance, caps | YYYY-MM-DD | Reviewed — no objection / changes requested |
| Backend Developer | Kernel compatibility, overflow, golden/fixture plan, loader feasibility | YYYY-MM-DD | Reviewed — no objection / changes requested |
| Principal Developer | Exact math, cap/overflow, state-machine/locking/wallet concurrency | YYYY-MM-DD | Reviewed — no blockers / changes requested |
| Enterprise Reviewer | Milestone audit (when applicable) | YYYY-MM-DD | Pending / gathered findings |

### Decisions
- <Frozen pack hash, schema decisions, WILD/SCATTER scope, caps, ADR updates>
- <Explicit deferrals / non-goals>

### Open items before verification / implementation merges
- [ ] `./gradlew check` and `./gradlew verifySlotMath` report + committed checksummed report (`mathHash` parity)
- [ ] Golden spins and negative fixtures
- [ ] <Other items and owners>

### Sign-off
- Agent/preparation status: <what was reviewed by agent roles; no human signature implied>
- Independent reviewer PR verdicts (SHA-bound): Pending / `<link or comment>`
- Human code owner sign-off / merge authority: Pending / `<date + approval reference>`

| Role | Name | Verdict | Date | Signature / evidence |
| --- | --- | --- | --- | --- |
| Architect | | | | |
| Backend Developer | | | | |
| Principal Developer | | | | |
| Human code owner | | | | |
```

---

## Ceremony execution records

| Math model / version | Issue | PAR sheet | `mathHash` | Status |
| --- | --- | --- | --- | --- |
| `classic-3reel` v1.0.0 | #110 (`WI-SE-005`) | [`docs/math/classic-3reel-1.0.0.md`](docs/math/classic-3reel-1.0.0.md) | `16db0ba7ef4e7666d27c2a448b9c403060bff86400f23c112220d2e876931d58` | Discovery + agent panel record complete; Java verification report (`PASSED`) / 10M Monte Carlo / golden fixtures delivered in #112 (`WI-SE-007`); Enterprise Reviewer, independent reviewer and human code-owner sign-off lines remain Pending in the PAR sheet |
