# Domain checkpoint: `classic-3reel` v1.0.0

For the code owner. State of `main` at `797458b`, 2026-12-22. Nothing here is a sign-off.

Labels: **Verified** = checked directly for this page or read from a CI log. **Proxy** = indirect evidence. **Unavailable** = not done.

## (a) How it pays

3 reels, 3 rows, 5 fixed lines. There are no bonus rounds, wilds, scatters or free spins.

| Fact | Value | Label |
| --- | --- | --- |
| Return to player (RTP) | 95.97% (target 96.00%) | Verified |
| Spins that pay anything | 29.0% | Verified |
| Spins that only return the stake | 13.8% | Verified |
| Spins that pay more than the stake | 15.2% | Verified |
| Spins that pay nothing | 71.0% | Verified |
| Top win | 100x total bet (6 of 32,768 boards) | Verified |
| Total bet | 0.05 to 25.00 PLAY, default 1.00 | Verified |

So just under half of the "winning" spins (13.8 of 29.0 points) give the player no gain.

These values are a recount of all 32,768 boards from the math pack and game descriptor with a separate throwaway script. It checks the arithmetic, not the engine. Detail: [PAR sheet](math/classic-3reel-1.0.0.md).

## (b) RTP proof and simulation

**A fresh local run is Unavailable.** `./gradlew verifySlotMath` did not start: the agent sandbox could not write the Gradle wrapper lock file.

CI on current `main` shows the step as passed, but it **did not execute there**: the log says `Task :verifySlotMath FROM-CACHE` ([run 51044577331](https://github.com/gnovoab/online-casino/actions/runs/51044577331)). A real execution is at `91bfd2c`, 2026-12-18 ([run 50393980996](https://github.com/gnovoab/online-casino/actions/runs/50393980996)); no file under `casino-games/slot-engine` differs between that commit and `797458b` (**Verified** from the log and `git diff`):

```text
verifySlotMath: classic-3reel v1.0.0 hash=16db0ba7ef4e7666d27c2a448b9c403060bff86400f23c112220d2e876931d58
exactRtpBps=9597.47314453125 combinations=32768 observedRtp=0.9583775
ci95=[0.9555519624590637, 0.9612030375409363] maxObservedWinCredits=500 (matches committed)
```

| Compared with the committed report | Result | Label |
| --- | --- | --- |
| `mathHash` recomputed from the pack | Same: `16db0ba7...931d58` | Verified |
| Report file SHA-256 | Same as the PAR sheet: `ad677c9c...4d5029` | Verified |
| Report in the `main` CI artifact (restored from cache) | Byte-identical | Verified |
| Simulated RTP over 10,000,000 spins | 95.84%, range 95.56% to 96.12%, contains 95.97% | Verified (2026-12-18 run) |

## (c) Model loading: is a changed pay table refused?

| Check | Result | Label |
| --- | --- | --- |
| Edit one `payInCredits` in a throwaway copy of the real pack, then run verify | Not run (Gradle blocked) | Unavailable |
| Start the service with that edited pack | Not run | Unavailable |
| Repository test `editedPackWithoutSemverBumpFails`: changes 400 to 401 in a temporary copy and expects a `mathHash` error and an untouched report | Present and passing; executed in CI on 2026-12-18 | Proxy |

The code compares the loaded pack's hash with the report's hash at startup, in `check` and in `verifySlotMath` (**Proxy**: read from code, startup not exercised).

## (d) How the screen connects to the engine

```text
Browser                               slot-engine                      casino (wallet)
route /games/slots/:gameId
  game name  --/v1/slots/...--X--->   config and rounds API (built)
             NOT ROUTED (#299)          |
  balance    ---------------------------|--------------------------->   /v1/wallets/me
                                        +---- bet and payout ------->   wallet calls
                                              built, OFF by default
```

| Item | State | Label |
| --- | --- | --- |
| Screen route (online-casino PR #109) | Built: name, balance, error states. No spin button, no reels | Verified (code) |
| `/v1/slots` routing to slot-engine | Missing: in local dev and preview, `/v1/slots` calls go to casino ([ai-task-board#299](https://github.com/gnovoab/ai-task-board/issues/299)) | Verified (Vite config) |
| Lobby | Shows "Slot Classic" as Coming Soon; nothing links to the route | Verified (code) |
| Wallet switch | `slot.wallet.enabled` defaults to `false`; while off, every bet is rejected | Verified (code) |
| Guard on that switch | It only requires `slot.wallet.enabled` and `slot.sweeper.enabled` to be set together. It no longer refuses `true` | Verified (code) |
| Wallet hardening before enabling | Open: [ai-task-board#163](https://github.com/gnovoab/ai-task-board/issues/163). Its text still says the guard refuses `true`, which is out of date | Verified |
| End to end against a running slot-engine | Never run | Unavailable |

## Your choice

- [ ] **Accept the math** of `classic-3reel` v1.0.0.
- [ ] **Request a change**: needs a new math version and a new proof.
- [ ] **Hold**, for example until the fresh run and tamper test are done.
