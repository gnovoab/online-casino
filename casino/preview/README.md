# Core Platform local preview harness (board #199)

Deterministic, local-only, loopback-bound preview of the integrated Phase 1 Core Platform
(PostgreSQL 16 + Spring Boot backend + built React frontend). `PLAY` credits and synthetic
identities only; no cloud accounts, remote exposure, real-money activation, or production use.

## Quick start

Prerequisites: JDK 21+, Node 22+, Docker daemon (Colima: `colima start`), git, curl, openssl.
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
`state/preview.env` (generated local DB password and identity-hash pepper, mode 600, never logged),
`run/`, and `logs/` (`backend.log` ECS JSON, `frontend.log`, `launch.log`, `docker.log`, build
logs). Launch refuses a dirty tracked tree so metadata maps to an exact commit.

## Versioned metadata and immutable artefacts

`build`/`launch` builds the backend bootJar and frontend `dist` once into
`artifacts/<PREVIEW_VERSION>/` (default `0.1.0-preview.<sha12>`) with `manifest.json` recording
`version`, full `sourceCommitSha`, `builtAtUtc`, profile, runtime ports, and SHA-256 digests for
`backend.jar` and the frontend dist tree. Reuse verifies identity and digests; mismatches, a
missing manifest, or version/SHA collisions fail closed (exit 4) instead of rebuilding under the
same version. `status`, `launch.log`, and `$PREVIEW_METADATA_FILE` surface the manifest.

## Preview configuration and safety

`launch` sets `SPRING_PROFILES_ACTIVE=dev,preview` and `CASINO_PREVIEW_ENABLED=true` with
`application-preview.yml`: loopback-only `server.address`, structured ECS logs, hidden health
details, health-only actuator exposure, OpenAPI/Swagger disabled, explicit CORS origin, ephemeral
local JWT keys, required generated identity pepper, and
`casino.security.internal-services.enabled=false` (Core Platform only). Base `application.yml`
defaults `casino.preview.enabled=false`, `casino.preview.local-only=false`,
`casino.preview.build-version=unknown`, `casino.preview.dataset-version=unseeded`. Postgres uses
label `casino.preview=true`; stop/recover refuse unlabelled containers and only remove
preview-named container/volume. GAMSTOP fail-closed, self-exclusion, and auth controls unchanged.

## Launch-interface contract for board #200 (seed/demo/reset)

- **Hook:** executable `casino/scripts/preview-seed.sh` (test override `PREVIEW_SEED_HOOK`) called
  as `seed` or `reset`; `recover` runs `seed` after a clean launch when present.
- **Env:** `CASINO_PREVIEW_ENABLED=true`, `SPRING_PROFILES_ACTIVE=dev,preview`, `PREVIEW_DIR`,
  `PREVIEW_VERSION`, `PREVIEW_SOURCE_SHA`, `PREVIEW_METADATA_FILE`,
  `PREVIEW_DATASET_METADATA_FILE`, `PREVIEW_API_URL`, `PREVIEW_WEB_URL`, `DB_URL`, `DB_USER`,
  `DB_PASSWORD`, `IDENTITY_HASH_PEPPER`.
- **Guard:** #200 must refuse unless preview is enabled and local-only
  (`casino.preview.enabled=true`, `casino.preview.local-only=true`, active `preview` profile),
  never accept remote/production datasources, and never bypass compliance checks.
- **Dataset metadata:** hook writes `{"datasetVersion":"...","seededAtUtc":"..."}` to
  `$PREVIEW_DATASET_METADATA_FILE` (`casino/.preview/state/dataset.json`); `status` shows
  `dataset:`; startup gets `casino.preview.dataset-version` via `PREVIEW_DATASET_VERSION`.
- **Tests:** `bash casino/tests/preview-harness.test.sh [--no-build] [--integration]`.
