# Core Platform local preview harness (board #199)

Deterministic, local-only, loopback-bound preview of the Phase 1 Core Platform (PostgreSQL 16 +
Spring Boot backend + built React frontend). `PLAY` credits and synthetic identities only; no
cloud accounts, remote exposure, real-money activation, or production use.

## Quick start
Prerequisites: JDK 21+, Node 22+, Docker daemon (Colima: `colima start`), git, curl, openssl, lsof.
Fixed loopback ports: frontend `127.0.0.1:14173`, backend `127.0.0.1:18080`, Postgres `55432`;
container `casino-preview-postgres`, volume `casino-preview-pgdata`.
```bash
./casino/scripts/preview.sh launch    # build/reuse immutable artefacts, start healthy stack
./casino/scripts/preview.sh status    # version, SHA, manifest, dataset version, pids, health
./casino/scripts/preview.sh stop      # graceful, idempotent
./casino/scripts/preview.sh recover   # stop, reset preview-only DB volume, clean launch, seed hook
./casino/scripts/preview.sh seed      # delegate to casino/scripts/preview-seed.sh seed (#200)
./casino/scripts/preview.sh reset     # delegate to casino/scripts/preview-seed.sh reset (#200)
./casino/scripts/preview.sh manifest  # verify and print immutable manifest for HEAD
./casino/scripts/preview.sh logs backend
```
State lives under `casino/.preview/` (gitignored, mode 700): `artifacts/<version>/manifest.json`,
`state/preview.env` (generated local DB password/identity pepper, mode 600, never logged), `run/`,
and `logs/` (ECS JSON `backend.log`, `frontend.log`, `launch.log`, `docker.log`, build logs).
Directory mode 700 and secret mode 600 are verified fail-closed (loose modes rejected, not
silently repaired); new secrets are written atomically then published. Launch refuses tracked or
untracked non-ignored working tree changes so metadata maps to an exact commit.

Mutating commands (`build`, `launch`, `stop`, `recover`, `seed`, `reset`) hold an exclusive
`$PREVIEW_DIR/.lock`. Launch/recover preflight fixed loopback ports as free; launch refuses an
already-running older version/other manifest with explicit `stop`/`recover` guidance. After HTTP
readiness succeeds, the launched PID must still own its listening port (`lsof`). Recovery
preflights prerequisites, clean source, and container/volume ownership before any
stop/remove/delete, then re-verifies inspected labels/IDs immediately before destructive actions.

**Secret rotation:** stop the preview, delete `casino/.preview/state/preview.env`, then run
`./casino/scripts/preview.sh recover` (fresh preview container/volume gets new local DB password
and identity pepper). Deleting `preview.env` while preview container/volume state exists makes
`launch` refuse with a `recover` instruction. Secrets are never exported globally; they are passed
only to the preview container/process subshells that need them.

## Versioned metadata and immutable artefacts
`build`/`launch` builds backend bootJar and frontend `dist` once into
`artifacts/<PREVIEW_VERSION>/` (default `0.1.0-preview.<sha12>`; version starts alphanumeric and
cannot contain `.`/`..` segments) with `manifest.json` recording `version`, full
`sourceCommitSha`, `builtAtUtc`, profile, runtime ports, resolved local Postgres image digest
(`runtime.postgresImageDigest` `sha256:...`, or `unresolved` only when a standalone `build` runs
without the local image), and SHA-256 digests for `backend.jar` and the frontend dist tree. Reuse
verifies identity/digests; mismatches, missing manifest, or version/SHA collisions fail closed
(exit 4). `status`, `launch.log`, and hook env `$PREVIEW_METADATA_FILE` surface the manifest.

## Preview configuration and safety
`launch` sets `SPRING_PROFILES_ACTIVE=preview` (preview only, never `dev`) and
`CASINO_PREVIEW_ENABLED=true`/`CASINO_PREVIEW_LOCAL_ONLY=true` with `application-preview.yml`.
Combining `dev` and `preview` in either order fails closed at startup; preview never inherits dev
permitAll/CORS/datasource fallbacks. `/v3/api-docs*`, `/swagger-ui*`, `/actuator/prometheus`, and
`/actuator/metrics` are denied/not exposed, `/v1/internal/**` is denied fail-closed, health details
are hidden, OpenAPI/Swagger disabled, CORS accepts only explicit loopback origins
(`allow-dev-default=false`; loopback-http allowance preview-only), JWT uses local ephemeral keys
(ambient `JWT_PRIVATE_KEY_PEM`/`JWT_PUBLIC_KEY_PEM` unset and rejected), generated identity pepper
required, structured ECS logs, and `casino.security.internal-services.enabled=false`. Startup
fails closed unless preview has `casino.preview.enabled=true`, `casino.preview.local-only=true`,
loopback `server.address`, loopback PostgreSQL datasource URL, all effective CORS origins
loopback, and no ambient JWT PEM keys. Base `application.yml` defaults only
`casino.preview.enabled=false` and `casino.preview.local-only=false`.

Postgres names must match `^casino-preview-[a-z0-9][a-z0-9-]*$` (<=63 chars), Docker commands
separate names with `--`, and resources carry `casino.preview=true` plus
`casino.preview.instance=<hash of PREVIEW_DIR>` so another worktree/instance's `stop`/`recover`
refuses rather than removing them; `launch`/`recover` refuse unlabelled or foreign resources.

**Local-only residual risk:** Postgres uses `postgres:16-alpine` (tag not digest-pinned; resolved
image digest in manifest) and local bootstrap superuser `casino` with generated password in
`state/preview.env`. Acceptable only for loopback-local preview; never reuse in production,
shared, or externally exposed paths. GAMSTOP fail-closed, self-exclusion, and auth controls are
unchanged.

## Launch-interface contract for board #200 (seed/demo/reset)
- **Hook:** executable `casino/scripts/preview-seed.sh` (test override `PREVIEW_SEED_HOOK`) called
  as `seed` or `reset`; `recover` runs `seed` after a clean launch when present. `seed`/`reset`
  invoke the hook directly, so the hook must verify preview health and local DB reachability
  (fail closed) before mutating data.
- **Env (harness exports):** `CASINO_PREVIEW_ENABLED=true`, `CASINO_PREVIEW_LOCAL_ONLY=true`,
  `SPRING_PROFILES_ACTIVE=preview`, `PREVIEW_DIR`, `PREVIEW_VERSION`, `PREVIEW_SOURCE_SHA`,
  `PREVIEW_METADATA_FILE` (manifest path resolved by harness), `PREVIEW_DATASET_METADATA_FILE`,
  `PREVIEW_API_URL`, `PREVIEW_WEB_URL`, `DB_URL`, `DB_USER`, `DB_PASSWORD`,
  `IDENTITY_HASH_PEPPER`; ambient JWT PEM variables are unset.
- **Guard:** #200 must refuse unless preview is enabled and local-only
  (`casino.preview.enabled=true`, `casino.preview.local-only=true`, active `preview` profile),
  never accept remote/production datasources (startup validator enforces loopback PostgreSQL URL),
  and never bypass compliance checks.
- **Dataset metadata:** hook writes `{"datasetVersion":"...","seededAtUtc":"..."}` to
  `$PREVIEW_DATASET_METADATA_FILE` (`casino/.preview/state/dataset.json`); `status` shows
  `dataset:`.
- **Tests:** `bash casino/tests/preview-harness.test.sh [--no-build] [--integration]`.
