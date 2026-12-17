# PAR Sheet — `classic-3reel` v1.0.0

**Role:** Math Discovery & Engineering Ceremony (`WI-SE-005`, issue #110)  
**Project:** `online-casino / casino-games/slot-engine`  
**Requirements:** `REQ-MT-001` – `REQ-MT-004`; `AC-MATH-1` – `AC-MATH-12` ([`../../specs/math-pack-and-verification.md`](../../specs/math-pack-and-verification.md), [`../../specs/classic-3reel-and-ui.md`](../../specs/classic-3reel-and-ui.md))  
**Date:** 2026-12-17  
**Status:** Clean-room Math Discovery and agent ceremony review record complete. Java loader/validator, golden spins, WILD/SCATTER kernel fixtures, deterministic sharded Monte Carlo, `./gradlew verifySlotMath`, and the committed Java verification report were produced in #112 (`WI-SE-007`); report status `PASSED` with canonical `mathHash` parity.

| Field | Value |
| --- | --- |
| `mathModelId` | `classic-3reel` |
| `version` | `1.0.0` |
| `schemaVersion` | `1` |
| `mechanicType` | `FIXED_PAYLINES` |
| `targetRtpBps` | `9600` (96.00%) |
| Exact combinatorial RTP | **9597.4731 bps** (95.9747314453125%) — within ±5 bps of target |
| Exact hit frequency | **29.006958%** (9,505 / 32,768) |
| Exact variance / std dev (per spin, capped) | 521.4721 credits² / 22.8358 credits (4.5672 × 5-credit bet) |
| Exact max win | **500 credits = 100× total bet** (`maxWinCapInCredits = 500`) |
| Canonical `mathHash` (SHA-256) | `16db0ba7ef4e7666d27c2a448b9c403060bff86400f23c112220d2e876931d58` |
| Math Pack | `casino-games/slot-engine/backend/src/main/resources/slots/math/classic-3reel/1.0.0.json` |
| Game Descriptor | `casino-games/slot-engine/backend/src/main/resources/slots/games/classic-3reel.json` |
| Committed verification report | `casino-games/slot-engine/backend/src/main/resources/slots/verification/classic-3reel/1.0.0.json` |
| Verification report SHA-256 | `ad677c9ca3682e75acfd56cc3d77c501bcbdef63a6fe1a4cee1db320f24d5029` |
| Seed / shardCount / spinCount | `2026121701` / `8` / `10,000,000` |
| MC observed RTP | `0.9583775` (CI95 `[0.9555519624590637, 0.9612030375409363]`) |
| MC stdDev / hitFreq | `22.793709805280574` credits / `0.2900223` |
| MC maxObservedWinCredits | `500` (`<= maxWinCapInCredits = 500`) |

---

## 1. Board, Paylines & Cost

- **Board:** 3 reels × 3 visible rows (`defaultReelHeights = [3, 3, 3]`). Reel windows wrap modulo the 32-stop strip; strip length `32 >= 3` guarantees no visible window repeats a stop index.
- **Cost:** `costInCredits = 5` (all 5 fixed paylines are always active; total bet per spin = `5 × coinValueMinorUnits`).
- **Evaluation:** `PAYLINES_LEFT_TO_RIGHT` — for each payline, scan reels left-to-right, count the leading run of the same symbol, and pay the greatest declared `matchCount <= run` for that symbol. Winning lines on the same spin sum, then clamp to `maxWinCapInCredits`.
- **Special symbols:** none. All symbols have role `REGULAR`; `features: []`, `weightedTables: []`, no `WILD`, no `SCATTER`, and no `SCATTER`-scope paytable entries.

| Payline ID | Rows (reel 1, reel 2, reel 3) | Geometry |
| --- | --- | --- |
| `LINE_1` | `[1, 1, 1]` | Middle horizontal |
| `LINE_2` | `[0, 0, 0]` | Top horizontal |
| `LINE_3` | `[2, 2, 2]` | Bottom horizontal |
| `LINE_4` | `[0, 1, 2]` | Top-left to bottom-right diagonal |
| `LINE_5` | `[2, 1, 0]` | Bottom-left to top-right diagonal |

---

## 2. Symbols & Reel Strips

All symbol IDs are original uppercase ASCII matching `^[A-Z0-9_]{1,24}$`. No WILD/SCATTER symbols are declared in Slice 1 `classic-3reel`.

| Symbol ID | Label | Role | Reel 1 count | Reel 2 count | Reel 3 count |
| --- | --- | --- | ---: | ---: | ---: |
| `SEVEN` | Seven | `REGULAR` | 2 | 2 | 2 |
| `BELL` | Bell | `REGULAR` | 3 | 3 | 3 |
| `BAR` | Bar | `REGULAR` | 4 | 4 | 4 |
| `MELON` | Melon | `REGULAR` | 4 | 4 | 4 |
| `LEMON` | Lemon | `REGULAR` | 5 | 5 | 5 |
| `ORANGE` | Orange | `REGULAR` | 6 | 6 | 6 |
| `CHERRY` | Cherry | `REGULAR` | 8 | 8 | 8 |
| **Total** | | | **32** | **32** | **32** |

The three strips are distinct original sequences (same symbol frequencies per reel keep the single-line expectation symmetric across paylines):

| Stop | Reel 1 | Reel 2 | Reel 3 |
| ---: | --- | --- | --- |
| 0 | MELON | BAR | CHERRY |
| 1 | BAR | ORANGE | CHERRY |
| 2 | ORANGE | BAR | SEVEN |
| 3 | ORANGE | CHERRY | ORANGE |
| 4 | CHERRY | ORANGE | MELON |
| 5 | BELL | LEMON | CHERRY |
| 6 | ORANGE | SEVEN | CHERRY |
| 7 | SEVEN | SEVEN | MELON |
| 8 | CHERRY | MELON | BELL |
| 9 | ORANGE | BAR | CHERRY |
| 10 | MELON | LEMON | LEMON |
| 11 | CHERRY | BELL | MELON |
| 12 | CHERRY | LEMON | CHERRY |
| 13 | BAR | ORANGE | ORANGE |
| 14 | CHERRY | BELL | ORANGE |
| 15 | CHERRY | BELL | BAR |
| 16 | CHERRY | CHERRY | ORANGE |
| 17 | LEMON | MELON | BAR |
| 18 | ORANGE | CHERRY | LEMON |
| 19 | BAR | CHERRY | SEVEN |
| 20 | SEVEN | MELON | CHERRY |
| 21 | BELL | ORANGE | BELL |
| 22 | MELON | CHERRY | ORANGE |
| 23 | LEMON | LEMON | BELL |
| 24 | MELON | BAR | LEMON |
| 25 | BELL | MELON | BAR |
| 26 | LEMON | CHERRY | LEMON |
| 27 | CHERRY | ORANGE | LEMON |
| 28 | LEMON | LEMON | CHERRY |
| 29 | BAR | CHERRY | ORANGE |
| 30 | ORANGE | CHERRY | MELON |
| 31 | LEMON | ORANGE | BAR |

**Any-BAR note:** this pack uses one original generic `BAR` symbol paying on a 3-of-a-kind left-to-right run. It does not implement a mixed multi-BAR symbol family, because the Slice 1 kernel matches a single candidate symbol per payline (`architecture.md` §11.3); adding a mixed-BAR rule would require an evaluator/kernel change outside Slice 1 scope.

---

## 3. Paytable

All payouts are exact positive integers in credits at `coinValueMinorUnits = 1` (`lineWinMinorUnits = payInCredits × coinValueMinorUnits`). Paytable entries are `PAYLINE` scope only.

| Symbol | Match count | Scope | `payInCredits` | Line win multiple of 5-credit total bet |
| --- | ---: | --- | ---: | ---: |
| `SEVEN` | 3 | `PAYLINE` | 400 | 80× |
| `BELL` | 3 | `PAYLINE` | 250 | 50× |
| `BAR` | 3 | `PAYLINE` | 50 | 10× |
| `MELON` | 3 | `PAYLINE` | 30 | 6× |
| `LEMON` | 3 | `PAYLINE` | 20 | 4× |
| `CHERRY` | 3 | `PAYLINE` | 10 | 2× |
| `CHERRY` | 2 | `PAYLINE` | 5 | 1× |
| `ORANGE` | 3 | `PAYLINE` | 5 | 1× |

`CHERRY` pays on a leading 2-of-a-kind run from reel 1 (reel 1 and reel 2 are CHERRY, reel 3 is not CHERRY); a 3-of-a-kind CHERRY line uses the higher `matchCount = 3` entry (10 credits). `BELL` 3-of-a-kind pays 250 credits, matching the exact-integer example in `AC-MATH-2` (cost 5, pay 250, coin 20 minor → totalBet 100 minor = 1.00 PLAY, lineWin 5,000 minor = 50.00 PLAY).

---

## 4. Exact Combinatorial RTP Proof (Discovery)

**State space:** each reel has 32 equiprobable stops, so there are exactly `32³ = 32,768` reel-stop combinations. All 32,768 visible 3×3 boards were exhaustively evaluated with the `architecture.md` §11.3 left-to-right rule and the `maxWinCapInCredits = 500` clamp.

**Method:** throwaway local discovery script (not committed; see §9). Every combination had equal probability `1/32,768`; the script summed `totalWinCredits` after clamping for all combinations.

- **Uncapped total win across all 32,768 combinations:** `157,250` credits (uncapped RTP = `157,250 / (32,768 × 5) = 9597.7783203125 bps`).
- **Cap adjustment:** one combination has raw win `505` and is clamped to `500`; reduction = `5` credits (`-0.30517578125 bps`).
- **Capped total win across all 32,768 combinations:** `157,245` credits.
- **Exact RTP** = `157,245 / (32,768 × 5)` = `157,245 / 163,840` = **0.959747314453125 = 95.9747314453125% = 9597.47314453125 bps**.
- **Target tolerance check:** `|9597.47314453125 - 9600| = 2.52685546875 bps <= 5 bps` → **PASS**.

### Per-symbol RTP contribution (uncapped line wins across all 5 paylines, all 32,768 combos)

| Symbol / match | Pay | Winning line occurrences | Contribution (credits) | Contribution (bps) |
| --- | ---: | ---: | ---: | ---: |
| `SEVEN` ×3 | 400 | 40 | 16,000 | 976.5625 |
| `BELL` ×3 | 250 | 135 | 33,750 | 2059.9365 |
| `BAR` ×3 | 50 | 320 | 16,000 | 976.5625 |
| `MELON` ×3 | 30 | 320 | 9,600 | 585.9375 |
| `LEMON` ×3 | 20 | 625 | 12,500 | 762.9395 |
| `CHERRY` ×3 | 10 | 2,560 | 25,600 | 1562.5000 |
| `CHERRY` ×2 | 5 | 7,680 | 38,400 | 2343.7500 |
| `ORANGE` ×3 | 5 | 1,080 | 5,400 | 329.5898 |
| **Uncapped total** | | | **157,250** | **9597.7783** |
| Win-cap clamp (1 board, 505 → 500) | | | −5 | −0.3052 |
| **Capped total** | | | **157,245** | **9597.4731** |

Winning line occurrences are counted across all 5 paylines, so each line's expectation equals the tabulated occurrence count divided by 5; total expected win = `157,245 / 32,768 = 4.798736572265625` credits per spin at coin 1 (on a 5-credit total bet).

### Outcome statistics (capped total win per spin, coin = 1)

- **Hit frequency (any positive win):** `9,505 / 32,768 = 0.290069580078125` = **29.006958%**
- **Mean total win:** `157,245 / 32,768 = 4.798736572265625` credits (RTP = mean / 5 = 95.974731%)
- **Variance:** `521.4720967924222` credits²
- **Standard deviation:** `22.835763547392546` credits = **4.567152709478509 × total bet** (5 credits)
- **Max observed win (capped):** `500` credits = **100× total bet**; 6 boards reach the cap (5 raw 500, 1 raw 505 clamped to 500); raw maximum 505 credits.
- **Max simultaneous winning paylines on any board:** 4; theoretical step bound: `1 SPIN_LAND + 5 PAYLINE_WIN + 1 ROUND_COMPLETE = 7 <= maxStepsPerRound = 7`.

#### Exact capped outcome distribution

| Capped win (credits) | Stop combinations | Probability |
| ---: | ---: | ---: |
| 0 | 23,263 | 70.9930% |
| 5 | 4,517 | 13.7848% |
| 10 | 2,219 | 6.7719% |
| 15 | 866 | 2.6428% |
| 20 | 888 | 2.7100% |
| 25 | 153 | 0.4669% |
| 30 | 313 | 0.9552% |
| 35 | 35 | 0.1068% |
| 40 | 16 | 0.0488% |
| 45 | 5 | 0.0153% |
| 50 | 276 | 0.8423% |
| 55 | 38 | 0.1160% |
| 60 | 5 | 0.0153% |
| 65 | 1 | 0.0031% |
| 70 | 1 | 0.0031% |
| 75 | 1 | 0.0031% |
| 80 | 2 | 0.0061% |
| 250 | 114 | 0.3479% |
| 255 | 7 | 0.0214% |
| 270 | 2 | 0.0061% |
| 400 | 39 | 0.1190% |
| 430 | 1 | 0.0031% |
| 500 | 6 | 0.0183% |
| **Total** | **32,768** | **100.0000%** |

---

## 5. Game Descriptor Betting & `ADR-006` Ceiling Checks

| Setting | Value |
| --- | --- |
| `coinValuesMinorUnits` | `[1, 5, 10, 20, 50, 100, 200, 500]` (strictly ascending positive integers) |
| `defaultCoinValueMinorUnits` | `20` (in list; total bet = `20 × 5 = 100` minor = `1.00 PLAY`) |
| Total bet range | `0.05 PLAY` (5 minor) to `25.00 PLAY` (2,500 minor) |
| `maxWinMultiplier` | `100` |
| `presentation` | `themeKey = "classic-3reel-fruit"`, `stripPreviewPadding = 1` (UI-only, outside `mathHash`) |

| Gate | Calculation | Result |
| --- | --- | --- |
| Minimum bet | `1 × 5 = 5` minor = `0.05 PLAY >= 0.01 PLAY` (1 minor) | PASS |
| Maximum wager | `500 × 5 = 2,500` minor = `25.00 PLAY <= 10,000.00 PLAY` (`1,000,000` minor global ceiling) | PASS |
| Maximum payout bound | `2,500 × 100 = 250,000` minor = `2,500.00 PLAY <= 1,000,000.00 PLAY` (`100,000,000` minor global ceiling) | PASS |
| Pack cap vs. descriptor | `maxWinCapInCredits 500 <= costInCredits 5 × maxWinMultiplier 100 = 500` | PASS |
| Worst-case overflow (gate 6, `maxCoin = 500`) | `maxCoin × cost = 2,500`; `max pay × maxCoin = 400 × 500 = 200,000`; `5-line max sum × maxCoin = 5 × 400 × 500 = 1,000,000` (no scatter); `maxWinCap × maxCoin = 500 × 500 = 250,000` — all fit signed `long` | PASS |

---

## 6. Provenance Summary & Clean-Room Declaration

- **Structural references recorded in the pack `provenance.referenceUrls`:**
  - `http://easy.vegas/games/slots/par-sheets`
  - Harrigan & Dixon, *PAR Sheets, Probabilities, and Slot Machine Play*, Journal of Gambling Issues 23 (2009) — academic structural reference only
  - Open-source GitHub simulator structural search (`https://github.com/search?q=slot+math+rtp+simulator+reelstrips`) — structural reference only
  - `workspace:projects/docu/Math Models/4/` — internal catalog consulted for structural understanding only; no files or text copied
- **License statement:** original clean-room content authored for this repository. Structural references were consulted for general PAR-sheet and probability concepts only; no tables, reel strips, paytables, code, or prose were copied, and no unknown-license or copyleft material was incorporated.
- **Originality declaration:** all symbol IDs, labels, reel strips, paylines, paytable credits, PAR sheet, and names in `classic-3reel` v1.0.0 are original clean-room creations. No commercial PAR sheet, legacy catalog JSON, trademarked mechanic name, or branded asset was copied.
- **Trademark hygiene:** no third-party commercial trademarks or mechanic brand names appear in the Game Descriptor, Math Pack, or this PAR sheet. Symbols are generic fruit/slot motifs with original ASCII IDs.

---

## 7. `mathHash` Canonicalization & Parity

- **Canonicalization (per `architecture.md` §11.2):** SHA-256 over the UTF-8 canonical serialization of the parsed Math Pack: objects recursively key-sorted, compact separators (`,` and `:`, no whitespace), arrays preserving order. Formatting-only edits (indentation/key order) do not change the hash; any semantic edit changes it and requires a SemVer bump plus re-verification.
- **Canonical `mathHash` of `classic-3reel` v1.0.0:**
  `16db0ba7ef4e7666d27c2a448b9c403060bff86400f23c112220d2e876931d58`
- **Raw file SHA-256 of the formatted pack (informational only, not the certification hash):**
  `5c9b88642d8cd13e138329062f5a94bf15d2c91f27028ede4d81a820808c96cd`
- **Game Descriptor raw file SHA-256 (informational; outside `mathHash`):**
  `87661debeda102256000e9baaf5f6b25d280ea0a5ac3770901ecd95db1f1ab66`

`./gradlew check` and service startup (#112) must reject the pack if the loaded canonical `mathHash` differs from the committed math verification report's `mathHash`. The committed verification report from `./gradlew verifySlotMath` is **not yet produced**; #112 must record the exact hash above, and changes to the pack after that require a new version and re-verification.

---

## 8. Verification Status & Open Items for #112 (`WI-SE-007`)

**Completed in #110 (discovery):**
- [x] Clean-room Math Discovery artifacts at the canonical paths.
- [x] Exact combinatorial enumeration of all 32,768 combinations via throwaway scratch calculation (recorded above; scratch code not committed).
- [x] `provenance`, symbol regex, payline/strip/paytable structural checks, finite caps, `ADR-006` ceiling checks, and worst-case overflow check.
- [x] Canonical `mathHash` computed and recorded.
- [x] Agent ceremony record (below) and `math-ceremony-checklist.md`.

**Completed in #112 (`WI-SE-007`, production Java evaluator & gates):**
- [x] `./gradlew check` — strict Jackson deserialization/loader/validator (both build and startup), 117 committed negative fixtures, golden spins, WILD/SCATTER kernel fixtures, fast seeded smoke simulation, ArchUnit/Clock/RngPort/kernel-purity rules, JaCoCo (≥85% line/≥80% branch on math packages) and Pitest (83% mutation score, threshold 80%).
- [x] `./gradlew verifySlotMath` against the production Java evaluator:
  - exact combinatorial `exactRtpBps` = **9597.47314453125 bps** across 32,768 combinations (PAR-derived, within ±5 bps of target `9600`), total win `157,245` credits, hit count `9,505`, exact max win `500` credits.
  - deterministic sharded 10,000,000-spin Java Monte Carlo with fixed seed `2026121701`, `shardCount = 8`, ordered reduction, and byte-identical repeat metrics/report bytes.
  - `observedRtp = 0.9583775` inside `ci95 [0.9555519624590637, 0.9612030375409363]`; `maxObservedWinCredits = 500 <= 500`; `stdDev = 22.793709805280574`, `hitFreq = 0.2900223`.
- [x] Committed checksummed verification report at `casino-games/slot-engine/backend/src/main/resources/slots/verification/classic-3reel/1.0.0.json`: `{ mathModelId: classic-3reel, mathVersion: 1.0.0, mathHash: 16db0ba7ef4e7666d27c2a448b9c403060bff86400f23c112220d2e876931d58, verificationMode: EXACT_COMBINATORIAL_AND_DETERMINISTIC_SHARDED_MONTE_CARLO, seed: 2026121701, spinCount: 10000000, shardCount: 8, exactRtpBps: 9597.47314453125, observedRtp: 0.9583775, stdDev: 22.793709805280574, hitFreq: 0.2900223, maxObservedWinCredits: 500, ci95Low: 0.9555519624590637, ci95High: 0.9612030375409363, status: PASSED }`; report file SHA-256 `ad677c9ca3682e75acfd56cc3d77c501bcbdef63a6fe1a4cee1db320f24d5029`; gate-8 parity enforced in `./gradlew check`, `verifySlotMath`, and startup.
- [x] Golden-spin fixtures generated/asserted by the Java evaluator: losing `(0,0,0)`; single-line BELL ×3 paying 250 (`(3,9,6)`; coin 20 → totalBet 100 minor / lineWin 5,000 minor, `AC-MATH-2`); multi-line `(10,17,4)`; highest-paying `SEVEN` ×3 = 400 (`(5,4,0)`); win-cap boundary `(25,14,21)` raw 505 → capped 500 and `(3,13,21)` raw 500.
- [x] Parameterized `WILD`/`SCATTER` golden fixtures (substitution, all-wild, tie-break, WILD own paytable, WILD-never-SCATTER, per-symbol scatter count thresholds/single `SCATTER_WIN`, mixed line+scatter+cap, step cap) and negative validation fixtures required by `AC-MATH-11`/`AC-MATH-4..8` and `architecture.md` §11.5.
- [x] Cacheable `./gradlew verifySlotMath` task outputs candidate reports under `build/verification`, compares byte-for-byte with committed reports, and refuses to silently re-certify an edited immutable pack; verify report parity gate 8 is shared with startup/check.

---

## 9. Self-Check Against `AC-MATH-1` – `AC-MATH-12`

| AC | Scope in #110 | Status / notes |
| --- | --- | --- |
| `AC-MATH-1` | Two-artifact separation; presentation outside hashed pack | PASS (#112): `presentation` lives only in Game Descriptor; editing presentation/bet tier leaves canonical pack `mathHash` unchanged and a concrete golden spin (stops 3,9,6, coin 20) evaluates identically with the same RNG bounds. |
| `AC-MATH-2` | Exact integer arithmetic & overflow safety | PASS (#112): golden spin BELL ×3 at coin 20 yields totalBet 100 minor / lineWin 5,000 minor strictly with checked `long` arithmetic; worst-case overflow fixtures rejected with file+field errors; `check` and startup pass. |
| `AC-MATH-3` | Unbiased `RngPort` / no modulo bias | PASS (#112): `SecureRandomRngAdapter` production + deterministic test/verify adapters; recording RNG asserts bounded `nextInt(32)` per reel; ArchUnit forbids `Math.random`/`Random`/`ThreadLocalRandom`/`SplittableRandom` in production and kernel purity rule passes. |
| `AC-MATH-4` | Strict deserialization rejects unknown properties & coercions | PASS (#112): strict Jackson 3 token parser rejects unknown properties, duplicate keys, trailing tokens, stringified ints, floats in integer fields, and numeric booleans; committed negative fixtures + loader tests enforce file+field errors. |
| `AC-MATH-5` | Closed ASCII symbol universe & strip/payline structural validation | PASS (#112): validator enforces ASCII `^[A-Z0-9_]{1,24}$` closed universe, strip length ≥ visible rows, in-bounds unique paylines, paytable scope/matchCount; negative fixtures cover each violation. |
| `AC-MATH-6` | Weight-only tables & finite execution caps | PASS (#112): optional `weightedTables` defaults empty; positive weight-only sums with int-range overflow checks; manual cumulative fields rejected; caps present (`0`, `0`, `7`, `500`) consistent and validated. |
| `AC-MATH-7` | `ADR-006` wager & payout ceiling enforcement | PASS (#112): validator enforces configured effective ADR-006 ceilings (defaults 10,000.00 wager / 1,000,000.00 payout, T-6) and `maxWinCapInCredits <= costInCredits × maxWinMultiplier`; negative fixtures for min/max bet, payout bound, and cap exceedance. |
| `AC-MATH-8` | Provenance hygiene & `mathHash` parity | PASS (#112): provenance non-empty, trademark denylist scans every descriptor/pack text field, canonical `mathHash` matches committed report in check/startup/verify; edited pack with stale report is rejected rather than overwritten. |
| `AC-MATH-9` | Exact combinatorial proof & deterministic sharded Monte Carlo | PASS (#112): production Java exact proof over 32,768 boards matches `9597.47314453125` bps (157,245 total / 9,505 hits / max 500) and deterministic 10M-spin 8-shard MC produces committed report `PASSED` (observed 0.9583775 inside ci95, max 500), byte-identical across repeat runs; report parity enforced by check/startup/verify. |
| `AC-MATH-10` | Golden-spin determinism & fast `./gradlew check` smoke | PASS (#112): golden spins assert exact `steps[]`, winning payline IDs, and `totalWinMinorUnits` for losing/single-line/multi-line/top-symbol/cap boundaries; fast seeded smoke runs in `check` while full 10M stays in `verifySlotMath`. |
| `AC-MATH-11` | Slice 1b config-only reuse proof | PASS for kernel readiness (#112): parameterized WILD/SCATTER golden fixtures pin substitution, all-wild tie-break, WILD own pays, WILD-never-SCATTER, per-symbol scatter counts/thresholds, single `SCATTER_WIN`, mixed line+scatter+cap, and step cap; actual 5-reel onboarding remains WI-SE-015. |
| `AC-MATH-12` | Ceremony checklist completed & panel sign-off | PASS deliverables: `math-ceremony-checklist.md` authored/executed; PAR sheet + `provenance` reference structural sources; agent panel review record below. Independent reviewer and human code-owner sign-off remain pending PR/merge gate (faithfully not claimed as human signatures). |

---

## 10. Engineering Ceremony Record & Sign-Off (`AC-MATH-12`)

- **Date:** 2026-12-17
- **Work item / issue:** #110 (`WI-SE-005`), parent #104; branch `docs/slot-math-ceremony-110` from main `55d31d9`
- **Mechanic:** `FIXED_PAYLINES` — `classic-3reel` v1.0.0 (3×3, 5 fixed paylines, 7 original REGULAR symbols, integer paytable, 96% target RTP, 100× max win cap)
- **Ceremony guide:** [`../../math-ceremony-checklist.md`](../../math-ceremony-checklist.md)
- **Architecture basis:** approved `casino-games/slot-engine/architecture.md` on branch `docs/slot-engine-architecture-107` (§3, §11.1–§11.6)

### Artifacts reviewed and hashes

| Artifact | Path | Hash / reference |
| --- | --- | --- |
| Game Descriptor | `casino-games/slot-engine/backend/src/main/resources/slots/games/classic-3reel.json` |
| Committed verification report | `casino-games/slot-engine/backend/src/main/resources/slots/verification/classic-3reel/1.0.0.json` |
| Verification report SHA-256 | `ad677c9ca3682e75acfd56cc3d77c501bcbdef63a6fe1a4cee1db320f24d5029` |
| Seed / shardCount / spinCount | `2026121701` / `8` / `10,000,000` |
| MC observed RTP | `0.9583775` (CI95 `[0.9555519624590637, 0.9612030375409363]`) |
| MC stdDev / hitFreq | `22.793709805280574` credits / `0.2900223` |
| MC maxObservedWinCredits | `500` (`<= maxWinCapInCredits = 500`) | raw SHA-256 `87661debeda102256000e9baaf5f6b25d280ea0a5ac3770901ecd95db1f1ab66` |
| Immutable Math Pack | `casino-games/slot-engine/backend/src/main/resources/slots/math/classic-3reel/1.0.0.json` | canonical `mathHash` `16db0ba7ef4e7666d27c2a448b9c403060bff86400f23c112220d2e876931d58` |
| PAR sheet | `casino-games/slot-engine/docs/math/classic-3reel-1.0.0.md` | this document (self-hash not embedded to avoid circularity) |
| Ceremony guide | `casino-games/slot-engine/math-ceremony-checklist.md` | checklist executed per this record |

### Panel review record (agent-authored, pre-implementation)

This record is the structured ceremony artifact required by `AC-MATH-12` before backend math implementation (#112) merges. It records the agent-run role checks performed during #110 authoring; it does **not** claim independent reviewer approvals or human signatures.

| Role | Review focus | Date | Verdict / evidence |
| --- | --- | --- | --- |
| Architect | PAR sheet completeness, two-artifact schema impact, `architecture.md` §11 alignment, ADR amendment need, provenance hygiene, finite caps | 2026-12-17 | Reviewed — no objection; no new mechanic primitive, no ADR amendment required; `FIXED_PAYLINES` + `features: []` + `PAYLINE` scope only |
| Backend Developer | Loader/schema feasibility for #112, exact-integer fields, overflow worst case, descriptor binding, golden/fixture/verification handoff | 2026-12-17 | Reviewed — no objection; implementation items captured in §8 for #112 |
| Principal Developer | Exact combinatorial math consistency, cap/overflow safety, `mathHash` canonicalization, no state-machine/locking/wallet concurrency impact (pack-only change) | 2026-12-17 | Reviewed — no blockers; cap exercised by one 505→500 board; max win 500 <= cap; no wallet/saga changes |
| Enterprise Reviewer | Milestone-gate audit | — | Not convened for this discovery gate; scheduled at the Slice 1 milestone audit |

### Decisions

1. **Frozen pack content:** `classic-3reel` v1.0.0 pack is frozen at canonical `mathHash` `16db0ba7ef4e7666d27c2a448b9c403060bff86400f23c112220d2e876931d58`; any semantic edit requires a SemVer bump and re-verification.
2. **Slice 1 scope:** no `WILD` or `SCATTER` symbols/entries in `classic-3reel` v1.0.0; kernel `WILD`/`SCATTER` semantics remain mandatory for #112 per `architecture.md` §11.3 and Slice 1b reuse, exercised by fixtures.
3. **Symbol/payout rules:** one generic `BAR` symbol paying 3-of-a-kind left-to-right; `CHERRY` pays 2-of-a-kind (5) and 3-of-a-kind (10); no mixed-BAR multi-symbol rule (would require an evaluator change outside Slice 1 scope).
4. **Caps and betting:** `maxFeatureSpins=0`, `maxRespins=0`, `maxStepsPerRound=7`, `maxWinCapInCredits=500`, `maxWinMultiplier=100`; coin tiers `[1,5,10,20,50,100,200,500]` minor units with default `20`; all `ADR-006` ceilings pass.
5. **Two-artifact isolation:** `presentation` hints remain only in the Game Descriptor outside `mathHash`; Math Pack has no presentation fields.
6. **Schema fields for #112:** Game Descriptor uses `gameId`, `displayName`, `description`, `mathModelRef{mathModelId, activeVersion}`, `betting{coinValuesMinorUnits, defaultCoinValueMinorUnits, maxWinMultiplier}`, `presentation{themeKey, stripPreviewPadding}`; Math Pack uses `schemaVersion`, `mathModelId`, `version`, `mechanicType`, `targetRtpBps`, `provenance{referenceUrls, license, originality}`, `board.defaultReelHeights`, `symbols[{id,label,role}]`, `evaluation{mode,costInCredits,paylines[{id,rows}]}`, `paytable[{symbolId,matchCount,scope,payInCredits}]`, `reelSets[{reelSetId,mode,reels}]`, `weightedTables`, `features`, and the four execution caps.

### Open items before verification / implementation merges

- [ ] #112 (`WI-SE-007`): implement strict loader/validator + production Java kernel, run `./gradlew check` (golden spins, negative fixtures, fast smoke), run `./gradlew verifySlotMath` (exact proof + 10M deterministic sharded Monte Carlo), commit checksummed report with `mathHash` parity.
- [ ] #112: confirm decision 6 schema field names in the Java loader exactly as recorded here (or explicitly re-version/re-sign the pack if names change); do not silently edit the immutable pack.
- [ ] #112: produce golden spins covering losing, single-line, multi-line, highest-paying, and win-cap boundary boards (§8).
- [ ] PR review: independent SHA-bound reviewer verdict(s) per `workflows/pr-review-loop.md`; human code owner approval/merge authority.

### Sign-off lines

| Role | Name / status | Verdict | Date | Signature / evidence |
| --- | --- | --- | --- | --- |
| Architect | Agent panel review during #110 authoring | Reviewed — no objection | 2026-12-17 | this ceremony record |
| Backend Developer | Agent panel review during #110 authoring | Reviewed — no objection | 2026-12-17 | this ceremony record |
| Principal Developer | Agent panel review during #110 authoring | Reviewed — no blockers | 2026-12-17 | this ceremony record |
| Enterprise Reviewer | Milestone audit | Pending (not convened) | — | to be recorded at Slice 1 milestone review |
| Independent PR reviewer | `code-reviewer` (and others per routing) | Pending | — | SHA-bound comment on the PR |
| Human code owner | Merge authority | Pending — no human signature claimed by this artifact | — | human approval on PR before merge |

**Agent panel review summary:** architect/backend/principal role checks recorded for #110; human code owner retains merge authority; independent reviewer verdicts and human sign-off are pending the PR gate.
