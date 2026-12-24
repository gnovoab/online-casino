# Slot Engine Phase 1 Test Plan and Traceability (`classic-3reel`)

Board: `gnovoab/ai-task-board` #118, stories #472, #473, #474. Traced at `main` `0498438`.

This is a map of acceptance criteria (ACs) to the tests that exist. It is not a sign-off and not
product acceptance. Entries come from reading test names and, for some, test bodies.

| Status | Meaning |
| --- | --- |
| **Covered** | An automated test asserts the criterion. Wallet calls are stubbed unless stated. |
| **Partly** | Some of the criterion is asserted; the gap is named. |
| **Missing** | No automated test found. |
| **Deferred** | Depends on work outside this slice (#117 animation UI, five-reel). |

## 1. Test files

Backend paths are under `casino-games/slot-engine/backend/src/test/java/com/gnovoab/casino/slot/`.

| Short name | File |
| --- | --- |
| Api | `SlotApiIntegrationTest.java` |
| Saga | `SlotSagaWalletIntegrationTest.java` |
| Sweeper | `SlotSweeperIntegrationTest.java` |
| RoundService | `round/RoundServiceTest.java` |
| RoundSaga | `round/saga/RoundSagaTest.java` |
| Jwks, JwksCache, JwtVerifier | `AuthJwksOutageIntegrationTest.java`, `auth/JwksCacheTest.java`, `auth/JwksPlayerJwtVerifierTest.java` |
| WalletClient, Resilience | `walletclient/http/CasinoWalletClientTest.java`, `walletclient/http/WalletResilienceTest.java` |
| Validator, Loader | `math/config/MathValidatorFixtureTest.java`, `math/config/ArtifactLoaderTest.java` |
| Golden, Weighted, WildScatter | `math/kernel/GoldenSpinTest.java`, `math/kernel/WeightedDrawsTest.java`, `math/kernel/WildScatterSemanticsTest.java` |
| Verifier, VerifierMain | `math/verify/SlotMathVerifierTest.java`, `math/verify/SlotMathVerificationMainTest.java` |
| Startup, Rng, Arch | `config/MathConfigStartupTest.java`, `math/SecureRandomRngAdapterTest.java`, `ArchitectureRulesTest.java` |

Frontend paths are under `casino/frontend/src/`.

| Short name | File |
| --- | --- |
| Spin, Recovery, Page, Polling | `features/slots/SlotSpin.test.tsx`, `SlotRecovery.test.tsx`, `SlotGamePage.test.tsx`, `SlotPolling.test.tsx` |
| Lobby, Client | `features/lobby/LobbyPage.test.tsx`, `api/client.test.ts` |

Casino backend paths are under `casino/backend/src/test/java/com/gnovoab/casino/`.

## 2. Round lifecycle: AC-RND

| AC | Status | Tests (file: method or test name) and gaps |
| --- | --- | --- |
| AC-RND-1 winning spin | Covered | Saga: `winningSpinPayoutConfirmedUsesRealClient`; RoundService: `confirmedWinningSpinPayoutConfirmed`. Gap: never run against the real casino wallet. |
| AC-RND-2 losing spin, no payout | Covered | Saga: `confirmedLosingSpinUsesRealClient`; RoundService: `confirmedLosingSpin` |
| AC-RND-3 config, unknown game | Covered | Api: `configContractAndUnknownGame`; RoundService: `getConfigContractFields`, `getConfigRejections` |
| AC-RND-4 bet validation | Covered | Api: `validationRejectsPrePersistence` |
| AC-RND-5 JWT and JWKS | Covered | Api: `authFailuresAndBoundedUnknownKid`; Jwks: `jwksOutageFailsClosed503`; JwksCache: `unknownKidBoundedRefresh`; JwtVerifier: `rejectsInvalidClaims` |
| AC-RND-6 ownership, latest | Covered | Api: `ownershipScopedReads` |
| AC-RND-7 replay of committed round | Covered | Api: `settledReplayAndKeyMismatch`, `payoutPendingAndReconciliationReplay` |
| AC-RND-8 key mismatch | Covered | Api: `settledReplayAndKeyMismatch`; RoundService: `existingKeyPayloadMismatch` |
| AC-RND-9 in-flight replay | Covered | Api: `ambiguousWagerReplayAndConflicts`, `initiatedInFlightGuards`; Saga: `ambiguousWagerReturns202AndInFlightReplay409` |
| AC-RND-10 failed replay | Covered | Api: `failedRoundReplayMatrix` |
| AC-RND-11 one active round | Covered | Api: `concurrentDistinctKeys`; RoundService: `activeRoundConflict` |
| AC-RND-12 excluded, no funds | Covered | Api: `failedRoundReplayMatrix`; RoundService: `preCommitWagerRejections` |
| AC-RND-13 unknown wager | Covered | Saga: `ambiguousWagerReturns202AndInFlightReplay409`; Sweeper: `staleInitiatedLookupFoundSettlesOnceWithoutWagerRepost`, `wagerUnknownLookupFoundSettlesZeroWin`, `wagerUnknownLookupNotFoundFailsWithSyntheticReplay`; RoundSaga: `settleConfirmedWagerWinningFromWagerUnknown` |
| AC-RND-14 one RNG result | Covered | Api: `payoutPendingAndReconciliationReplay`; Sweeper: `payoutPendingRetrySameKeyBackoffThenSettle`; RoundService: `existingKeyReplays`. Composed from separate tests; no single retry-plus-sweeper scenario. |
| AC-RND-15 transient payout | Covered | Saga: `winningSpinTransientPayout`; Sweeper: `payoutPendingRetrySameKeyBackoffThenSettle` |
| AC-RND-16 exclusion, 48h window | Covered | Sweeper: `payoutPendingNonRetryableHaltsWithError`; casino `wallet/InternalPayoutIntegrationTest.java`: AC-WG-7, AC-WG-16. Each side tested separately. |
| AC-RND-17 leases, 1h, 20h | Covered | Sweeper: `concurrentSweepersClaimPayoutPendingOnce`, `concurrentSweepersReconcileWagerUnknownOnce`, `escalationBoundariesWarnThenHaltAndUnblock` |
| AC-RND-18 separate policies, 429 | Covered | Resilience: `namedInstancesAreSeparateAndConfigured`, `breakerIgnoresAndIsolatesInstances`; WalletClient: `operationSpecificReadTimeouts`, `wagerRateLimitRetriesWithClampedRetryAfter` |

## 3. Concurrency and fault scenarios: CONC-RND

| Scenario | Status | Tests and gaps |
| --- | --- | --- |
| CONC-RND-1 distinct keys | Covered | Api: `concurrentDistinctKeys` |
| CONC-RND-2 same key, same bet | Covered | Api: `concurrentSameKeyIdenticalBet` |
| CONC-RND-3 same key, different bet | Covered | Api: `concurrentSameKeyDifferentBet` |
| CONC-RND-4 two sweepers | Covered | Sweeper: `concurrentSweepersClaimPayoutPendingOnce`, `concurrentSweepersReconcileWagerUnknownOnce` |
| CONC-RND-5 lookup found or not | Covered | Sweeper: `wagerUnknownLookupFoundSettlesZeroWin`, `wagerUnknownLookupNotFoundFailsWithSyntheticReplay` |
| CONC-RND-6 double commit | Covered | Saga: `concurrentDuplicateSettleConfirmedWagerCommitsOnce`; Sweeper: `sameReplicaReclaimFencesStaleWorker` |
| CONC-RND-7 payout 503 then 200 | Partly | Sweeper: `payoutPendingRetrySameKeyBackoffThenSettle`. Gap: no `GET /rounds/{roundId}` before and after the sweep in one scenario. |
| CONC-RND-8 1h and 20h | Covered | Sweeper: `escalationBoundariesWarnThenHaltAndUnblock` |

## 4. Math: AC-MATH

| AC | Status | Tests and gaps |
| --- | --- | --- |
| AC-MATH-1 descriptor vs. `mathHash` | Covered | Validator: `descriptorEditDoesNotAffectMathHash`; Golden: `descriptorEditDoesNotChangeConcreteSpin` |
| AC-MATH-2 integer arithmetic | Covered | Golden: `bellTripleCoin20ExactIntegerExample`; Validator: `overflowFixturesReportField` |
| AC-MATH-3 unbiased RNG | Covered | Weighted: `sumsAndDraws`; Rng: `delegatesToSecureRandom`; Arch: `forbiddenRandomSourcesAreRejected` |
| AC-MATH-4 strict JSON | Covered | Loader: `rejectsBadPackSyntax`, `rejectsBadDescriptorSyntax`; Startup: `invalidArtifactAbortsStartup` |
| AC-MATH-5 structure | Covered | Validator: `allNegativeFixturesFailFast`, `packValidationNegatives` |
| AC-MATH-6 weights and caps | Covered | Validator: `packValidationNegatives`; Weighted: `rejectsInvalidTableOrDraw` |
| AC-MATH-7 wallet ceilings | Covered | Validator: `descriptorValidationNegatives`, `tighterEffectiveLimitsReject`, `effectiveLimitsBounds` |
| AC-MATH-8 provenance, hash | Covered | Validator: `packProvenanceAndHeaderNegatives`, `reportValidationNegatives`; VerifierMain: `editedPackWithoutSemverBumpFails` |
| AC-MATH-9 exact proof, 10M run | Covered | Verifier: `exactProofMatchesCertifiedNumbers`, `monteCarloIsDeterministic`, `committedReportParity`. The 10M run is `./gradlew verifySlotMath`, not a unit test. |
| AC-MATH-10 golden and smoke | Covered | Golden (all methods); Verifier: `fastSeededSmoke` |
| AC-MATH-11 five-reel reuse | Deferred | Five-reel is out of scope. WildScatter holds kernel fixtures only. |
| AC-MATH-12 ceremony | Partly | Manual. `math-ceremony-checklist.md` and `docs/math/classic-3reel-1.0.0.md` exist. Panel sign-off was not checked here. |

## 5. UI: AC-UI

| AC | Status | Tests and gaps |
| --- | --- | --- |
| AC-UI-1 lobby catalog | Covered | Casino `lobby/service/LobbyServiceTest.java`, `lobby/controller/LobbyControllerTest.java`, `lobby/LobbyIntegrationTest.java` |
| AC-UI-2 guest and launch | Covered | Lobby: "guest-vs-ACTIVE Play on classic-3reel..."; Page: "sends a guest to login with the return path, then back after sign-in" |
| AC-UI-3 unknown game | Covered | Page: "renders Game Not Found with focus and a way back, without server detail" |
| AC-UI-4 lazy chunk, shared auth | Partly | Page: "refreshes an expired token through the shared coordinator and replays", "loads config and balance for an active player, with no spin and no storage". Gap: no assertion that the slot chunk stays unloaded elsewhere. |
| AC-UI-5 spin, bet, paytable | Partly | Spin: "sends the bet only, then shows the server's grid, wins and balance"; Recovery: "draws a settled spin reel by reel...". Paytable is in unmerged PR #188. `steps[]` animation is Deferred (#117). |
| AC-UI-6 double click, in progress | Covered | Spin: "sends one request for repeated clicks and locks the bet in flight", "reads the round by id after %s, with no second POST" |
| AC-UI-7 pending payout | Covered | Spin: "never adds a pending win to the balance and settles on Refresh Status"; Polling: "backs off, stops inside the 60s budget and never posts again" |
| AC-UI-8 refresh recovery | Covered | Spin: "shows a recovered settled round against the wallet balance"; "recovers the active round after ACTIVE_ROUND_IN_PROGRESS"; Recovery: "draws a recovered %s round reel by reel, without a POST", "shows the latest round after a spin answered while away, with one POST"; Polling: "keeps one loop under StrictMode for a recovered pending round". A real browser reload is manual (J9). |
| AC-UI-9 insufficient funds | Covered | Spin: "offers the wallet on insufficient funds and leaves the balance alone" |
| AC-UI-10 canvas bridge, WebGL | Deferred | No canvas in the current spin screen (#117). |
| AC-UI-11 teardown | Covered | Page: "leaves the route for the responsible gambling page on 403 SELF_EXCLUDED", "clears the session when a sibling tab broadcasts %s"; Spin: "leaves for responsible gambling and sends no slot request after 403 SELF_EXCLUDED"; Polling: "sends nothing more after %s between reads". Canvas destroy is Deferred (#117). |
| AC-UI-12 strict CSP | Partly | `casino/scripts/uat/frontend-image.test.sh` asserts the CSP header on the built image (policy in `casino/frontend/nginx/security-headers.conf`). Gap: no browser check for violations on the slot route (J13). |
| AC-UI-13 accessibility | Partly | Spin: announcement tests such as "announces a new win as a win". Gap: no keyboard-only, contrast or axe test (J12). PR #195 is unmerged. |
| AC-UI-14 frontend gate | Covered | `npm run check` in `casino/frontend` (CI job `frontend`). |

## 6. Draft story criteria

These come from the #472, #473, #474 and #482 comments and are drafts until the Business Analyst
confirms them.

| AC | Status | Tests and gaps |
| --- | --- | --- |
| AC-STK-1 eight stakes, default, debit | Covered | RoundService: `getConfigStakeTiers` (total stakes and default), `getConfigContractFields` (coin values). "Debit equals shown" against a real wallet is manual (J4). |
| AC-STK-2 bad stake or key | Covered | Api: `validationRejectsPrePersistence` |
| AC-STK-3 no funds, then lower stake | Covered | Spin: "offers the wallet on insufficient funds and leaves the balance alone", "spins at a lower bet after insufficient funds, with a new key". Against a real wallet it is manual (J7). |
| AC-SPIN-1 20+ spins reconcile | Missing | J5. |
| AC-A11Y-1 keyboard and axe | Partly | See AC-UI-13. |
| AC-DUP-1 double click, two tabs | Partly | Spin: repeated-click test; Api: `concurrentDistinctKeys`. Gap: two real tabs (J8). |
| AC-DUP-2 same key, same round | Covered | Api: `settledReplayAndKeyMismatch`. Real ledger rows are not checked. |
| AC-FAIL-1 wallet down at payout | Partly | Saga: `winningSpinTransientPayout`; Sweeper: `payoutPendingRetrySameKeyBackoffThenSettle`. The time bound after restore is an open Business Analyst decision and is not tested. |
| AC-FAIL-2 manual-review rounds | Partly | Sweeper: `payoutPendingNonRetryableHaltsWithError`; Spin: "flags a round under manual review and allows a new spin". Gap: no operations runbook or resolution check. |
| AC-FAIL-3 balance equals ledger sum | Missing | Needs the real casino wallet (J11). |
| AC-REC-1 reload, close, leave | Partly | Recovery: "shows the latest round after a spin answered while away, with one POST", "locks Spin on a round still in flight, then shows it, with one POST". Reload and tab close are manual (J9). |
| AC-REC-2 result after sign-in | Missing | J10. |
| AC-REC-3 other player sees nothing | Covered | Spin: "shows none of player A's round or balance to player B"; Api: `ownershipScopedReads` |
| AC-RET-1 return and spin again | Partly | Recovery: first test above. Gap: balance change and a further spin after return (J9). |
| AC-PAY-1, AC-PAY-2 paytable | Missing on `main` | PR #188 adds `PaytableDialog.test.tsx` (J3). |

## 7. Manual and Product QA browser journey

Run on a local or preview stack with `casino`, `slot-engine` (wallet and sweeper enabled) and
`casino/frontend`, using synthetic players. A browser reload must keep the session (see PR #189 for
the local stack). Record the commit, date, browser and result of each step.

| Step | Action | Expected | AC |
| --- | --- | --- | --- |
| J1 | As a guest, press Play on Classic 3-Reel. | Sign-in is requested; no game is shown. | UI-2 |
| J2 | Register, deposit PLAY credits, open the game from the Lobby. | Title, play-money notice, balance equals the Wallet page, default total bet 1.00. | UI-1, UI-2, STK-1 |
| J3 | Open Paytable and Rules (needs PR #188). Close with Escape. | Payouts, five lines, RTP and version match config; focus returns. | PAY-1, PAY-2 |
| J4 | Step through every bet, spinning at the lowest, default and highest. | Exactly eight totals, 0.05 to 25.00; each debit equals the shown bet. | STK-1 |
| J5 | Spin 20 or more times, including a win and a loss. | One WAGER per spin, PAYOUT only on a win; screen, header and Wallet history agree. | SPIN-1, RND-1, RND-2 |
| J6 | Compare a winning grid and its lines with the history entry and paytable. | Symbols, lines and amounts agree. | UI-5 |
| J7 | With a balance below the bet, spin; lower the bet and spin again. | Message and Wallet link, nothing debited; the lower bet succeeds. | UI-9, STK-3 |
| J8 | Double-click Spin, then spin from two tabs at once. | One WAGER per intent; the other tab recovers the round. | UI-6, DUP-1 |
| J9 | Press Spin, then in separate runs reload, close the tab, and use Back to Lobby and reopen. Spin again. | The same round and balance appear, one WAGER for that round; the next spin works. | UI-8, REC-1, RET-1 |
| J10 | Sign out, or let the session expire, during a spin; sign in again. Then sign in as another player. | The first player sees the result, paid once; the other player sees nothing of it. | REC-2, REC-3 |
| J11 | Stop the casino wallet at payout time, then restore it. Compare balance with the ledger sum. | Pending notice without the win added, then exactly one PAYOUT. Record the elapsed time. | FAIL-1, FAIL-3 |
| J12 | Repeat J2 to J7 by keyboard with a screen reader; run axe. | Visible focus, each outcome announced once, no critical or serious finding. | UI-13, A11Y-1 |
| J13 | Serve the production build with the strict CSP and spin. | No CSP violation in the console. | UI-12 |
| J14 | Self-exclude in a second tab while the game is open. | Both tabs leave for the responsible gambling page. | UI-11 |

## 8. Gates

| Command | Where |
| --- | --- |
| `./gradlew check`, `./gradlew pitest`, `./gradlew verifySlotMath` | `casino-games/slot-engine/backend` (CI job `slot-engine`) |
| `npm run check` | `casino/frontend` (CI job `frontend`) |

No Playwright or axe suite for the slot journey exists yet, so the #118 journey criterion is open.
