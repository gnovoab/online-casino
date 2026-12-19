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
logs). Directory modes 700 and secret file mode 600 are verified fail-closed. Launch refuses a
dirty tracked tree so metadata maps to an exact commit.

**Secret rotation:** stop the preview, delete `casino/.preview/state/preview.env`, and run
`./casino/scripts/preview.sh recover` (fresh preview container/volume initialized with the newly
generated local DB password and identity pepper). Secrets are never exported globally; they are
passed only to the preview container/process subshells that need them.

## Versioned metadata and immutable artefacts

`build`/`launch` builds the backend bootJar and frontend `dist` once into
`artifacts/<PREVIEW_VERSION>/` (default `0.1.0-preview.<sha12>`) with `manifest.json` recording
`version`, full `sourceCommitSha`, `builtAtUtc`, profile, runtime ports, the resolved local
Postgres image digest (`runtime.postgresImageDigest`, `sha256:...`; `unresolved` only when a
standalone `build` runs without the local image), and SHA-256 digests for `backend.jar` and the
frontend dist tree. Reuse verifies identity and digests; mismatches, a missing manifest, or
version/SHA collisions fail closed (exit 4) instead of rebuilding under the same version.
`status`, `launch.log`, and `$PREVIEW_METADATA_FILE` surface the manifest.

## Preview configuration and safety

`launch` sets `SPRING_PROFILES_ACTIVE=preview` (dedicated preview profile only, never `dev`) and
`CASINO_PREVIEW_ENABLED=true` with `application-preview.yml`. Preview does not inherit dev
permitAll/CORS/datasource fallbacks: `/v3/api-docs*`, `/swagger-ui*`, `/actuator/prometheus`, and
`/actuator/metrics` are denied/not exposed, `/v1/internal/**` is denied fail-closed, health details
are hidden, OpenAPI/Swagger is disabled, CORS accepts only the exact explicit loopback origin
(`allow-dev-default=false` plus explicit loopback-http allowance), JWT uses local ephemeral keys,
the generated identity pepper is required, structured ECS logs, and
`casino.security.internal-services.enabled=false` (Core Platform only). Even if `dev` is also
activated, preview overrides every dev-only setting and `SecurityConfig` treats preview as
non-dev. Startup fails closed unless the preview profile has `casino.preview.enabled=true`,
`casino.preview.local-only=true`, and a loopback `server.address` (`127.0.0.1`/`::1`/`localhost`).
Base `application.yml` defaults `casino.preview.enabled=false`, `casino.preview.local-only=false`,
`casino.preview.build-version=unknown`, `casino.preview.dataset-version=unseeded`.

Postgres container/volume names must match `^casino-preview-[a-z0-9][a-z0-9-]*$` (<=63 chars),
Docker commands separate names with `--`, and the named volume is created explicitly with label
`casino.preview=true`. `recover` verifies the container label and the volume label via
`docker inspect`/`docker volume inspect` and refuses unlabelled containers or volumes rather than
deleting them; `start` similarly refuses to reuse unlabelled resources.

**Local-only residual risk:** Postgres uses the convenient `postgres:16-alpine` tag (not
digest-pinned; the resolved local image digest is recorded in the manifest) and the default local
bootstrap superuser `casino` with a generated password stored in `state/preview.env`. This is
acceptable only for the loopback-only local preview and must never be reused in production,
shared, or externally exposed paths. GAMSTOP fail-closed, self-exclusion, and auth controls are
unchanged.

## Launch-interface contract for board #200 (seed/demo/reset)

- **Hook:** executable `casino/scripts/preview-seed.sh` (test override `PREVIEW_SEED_HOOK`) called
  as `seed` or `reset`; `recover` runs `seed` after a clean launch when present.
- **Env:** `CASINO_PREVIEW_ENABLED=true`, `SPRING_PROFILES_ACTIVE=preview`, `PREVIEW_DIR`,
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
