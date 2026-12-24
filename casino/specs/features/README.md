# BDD scenarios (Given / When / Then)

Executable-ready acceptance scenarios per user story. The specs (`casino/specs`, slot-engine `specs/`
and UI specs) remain the source of truth; a scenario never adds behaviour. Nothing here runs yet:
there are no step definitions and no new dependencies.

| Story | File |
| --- | --- |
| Register | [`registration.feature`](registration.feature) |
| Sign in and stay signed in | [`sign-in.feature`](sign-in.feature) |
| View profile | [`profile.feature`](profile.feature) |
| Self-exclude | [`self-exclusion.feature`](self-exclusion.feature) |
| Slot: open from lobby | [`slot-open-from-lobby.feature`](../../../casino-games/slot-engine/specs/features/slot-open-from-lobby.feature) |
| Slot: spin and see the result | [`slot-spin-result.feature`](../../../casino-games/slot-engine/specs/features/slot-spin-result.feature) |
| Slot: get paid correctly after a failure | [`slot-paid-after-failure.feature`](../../../casino-games/slot-engine/specs/features/slot-paid-after-failure.feature) |
| Slot: recover an interrupted spin | [`slot-recover-spin.feature`](../../../casino-games/slot-engine/specs/features/slot-recover-spin.feature) |

## Tags

- `@BDD-<AREA>-NN` stable scenario ID. Never renumber or reuse; the automated test carries it.
- `@AC-...` existing acceptance criteria the scenario proves (possibly only in part).
- Exactly one layer, the cheapest that proves it:
  - `@integration` backend with real wiring and database.
  - `@component` frontend component or route test with a stubbed API.
  - `@e2e` real browser against a running stack. Every `@e2e` scenario is also `@journey`.
- `@not-built` specified, but not on `main` when written. Remove the tag when it lands.

## Test data

GAMSTOP is simulated by email prefix (`SimulatedGamstopAdapter`): `gamstop-excluded`,
`gamstop-previous`, `gamstop-unavailable`; any other address is not excluded. An account that is
excluded or unavailable only at sign-in cannot be created this way, so those cases are `@integration`
with a substituted GAMSTOP port. Synthetic identities and `PLAY` credits only.
