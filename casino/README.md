# Casino — Phase 1 Core Platform

Play-money only. No real money, payments, or bank accounts. Phase 1 covers the public Lobby, Player registration and login, self-exclusion, and the play-money Wallet.

Specs: [`requirements-phase-1.md`](requirements-phase-1.md), [`architecture-phase-1.md`](architecture-phase-1.md), [`openapi-phase-1.yaml`](openapi-phase-1.yaml), [`test-plan-phase-1.md`](test-plan-phase-1.md).

## Layout

```text
casino/
├── backend/        Spring Boot 4.2 / Java 21 / Gradle 9.9.3 (wrapper)
├── frontend/       React 19 / TypeScript / Vite
├── docker-compose.yml   Local PostgreSQL 16
├── .env.example    Local config template (copy to .env; never commit .env)
└── scripts/        gen-dev-keys.sh (local RS256 dev keys, gitignored)
```

## Prerequisites

- JDK 21 (Gradle toolchain; IntelliJ: set the Gradle JVM to 21)
- Docker (Testcontainers and local Postgres). On macOS with Colima:
  ```bash
  colima start
  export DOCKER_HOST="unix://${HOME}/.colima/default/docker.sock"
  export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
  ```
- Node 22 (frontend)

## Backend

All commands run from `casino/backend/`.

```bash
./gradlew check     # Spotless, Checkstyle, Error Prone + NullAway, ArchUnit, tests, JaCoCo
./gradlew pitest    # Mutation testing (80% threshold once player/wallet code exists)
```

Run locally against Postgres:

```bash
cd casino
docker-compose up -d postgres      # postgres:16-alpine on localhost:5432 (casino/casino)
cd backend
./gradlew bootRun                  # activates the dev profile
```

`bootRun` uses the `dev` profile, which exposes:

| Endpoint | Purpose |
| --- | --- |
| `GET /actuator/health` | Health (`UP` when DB is reachable) |
| `GET /actuator/health/liveness` | Liveness probe |
| `GET /actuator/health/readiness` | Readiness probe |
| `GET /v3/api-docs` | OpenAPI 3.1 JSON |
| `GET /v3/api-docs.yaml` | OpenAPI 3.1 YAML |
| `GET /swagger-ui/index.html` | Swagger UI |
| `GET /actuator/prometheus` | Prometheus metrics |

Outside `dev`, the API docs and Swagger UI return 403.

Configuration lives in `src/main/resources/application.yml` and `application-dev.yml`. Database settings come from `DB_URL`, `DB_USER`, and `DB_PASSWORD`, with local defaults that match `docker-compose.yml`.

Dependency versions are pinned in `gradle/libs.versions.toml`. Lockfiles (`gradle.lockfile`, `settings-gradle.lockfile`) live in the backend directory and must be regenerated with `./gradlew dependencies --write-locks` after dependency changes.

## Hosted UAT profile (`uat`)

Hosted UAT runs the backend with `SPRING_PROFILES_ACTIVE=uat` only (board #241). The overlay is `backend/src/main/resources/application-uat.yml`. `UatStartupValidator` aborts startup, before any bean is created, if any of these hold: `dev` or `preview` is also active; JWT keys are missing or ephemeral; the identity-hash pepper is the dev default, has any leading, trailing or inner whitespace, or decodes to fewer than 32 bytes; CORS origins are empty, wildcard, loopback or not `https://`; the database URL is unset, does not name exactly one direct (non-pooler) Neon host (`ep-*.aws.neon.tech`, no userinfo), carries a parameter outside the allowlist (`sslmode`, `sslfactory`, `sslrootcert`, `connectTimeout`, `socketTimeout`, `tcpKeepAlive`, `ApplicationName`, `channelBinding`), repeats a parameter, lacks exactly one `sslmode=verify-full`, or uses an `sslfactory` other than `org.postgresql.ssl.DefaultJavaSSLFactory` or `org.postgresql.ssl.LibPQFactory`; `spring.datasource.hikari.jdbc-url`, `spring.datasource.hikari.data-source-properties.*` and `spring.flyway.url`/`user`/`password` are set; the JWT issuer or audience is blank or a shared default; internal services are enabled; or an on/off switch holds a value that does not bind to a boolean (switches accept `true`, `1`, `yes`, `on` and their opposites, as the application does). Messages name properties, never values.

Environment variable contract (names only; set them in the host's secret store, never in the repository):

| Variable | Purpose |
| --- | --- |
| `SPRING_PROFILES_ACTIVE` | Must be exactly `uat`. |
| `DB_URL` | `jdbc:postgresql://<direct-neon-host>/<db>?sslmode=verify-full`; one direct Neon host, no userinfo; credentials only via `DB_USER` and `DB_PASSWORD`. The host pattern is an assumption about Neon's direct-endpoint format, kept as one constant in `UatStartupValidator`. |
| `DB_USER`, `DB_PASSWORD` | Database credentials. |
| `JWT_PRIVATE_KEY_PEM`, `JWT_PUBLIC_KEY_PEM` | UAT-only RS256 key pair (PKCS8 private, X.509 public). |
| `CASINO_UAT_JWT_ISSUER`, `CASINO_UAT_JWT_AUDIENCE` | UAT-only values; must differ from every other environment. |
| `IDENTITY_HASH_PEPPER` | Base64 of at least 32 random bytes, for example `openssl rand -base64 48`. The string is used verbatim as the HMAC key (no trimming), so whitespace is rejected at startup; changing the pepper invalidates every existing identity hash. |
| `CASINO_ALLOWED_ORIGIN` | The public `https://` UAT origin (exact, no path). |
| `PORT` | Listen port (default 8080). |

Pool bounds for the free-tier Neon cold start: `initialization-fail-timeout` 90 s, `connection-timeout` 30 s, maximum pool 5, minimum idle 0. The trusted-proxy regex stays at the base default; making it a property is left to S2. Seed and reset code never ships in the artifact (`UatSurfaceGuardTest`); `UatSurfaceGuardTest` is a name-based guard (class and resource names), not a behavioural check. The route inventory test (`UatRouteInventoryIntegrationTest`) fails on any route outside `openapi-phase-1.yaml`, the JWKS endpoint and `/error`; the health, API-docs and metrics endpoints are checked separately in the same class.

## Local internal wallet (`preview,local-wallet`)

`preview` denies `/v1/internal/**`. To let locally running games call the wallet, opt in with `SPRING_PROFILES_ACTIVE=preview,local-wallet`, in that order. It is local only: the loopback rules of `preview` still apply (bind address, database URL, CORS origins), and `LocalWalletStartupValidator` aborts startup for any other profile set or for limits looser than the committed ones.

1. Generate keys: `casino/scripts/local-wallet-keys.sh [directory]` (default `casino/.preview/local-wallet-keys`). It creates `casino/` (public keys) plus `slot-engine/` and `virtual-football/` (one private key each), and keeps existing private keys.
2. Start casino with the usual `preview` variables and:

| Variable | Purpose |
| --- | --- |
| `CASINO_LOCAL_WALLET_PUBLIC_KEY_DIR` | Path of the generated `casino/` directory. Required. |
| `CASINO_LOCAL_WALLET_SLOT_ENGINE_ENABLED` | `true` to enable `slot-engine` (default `false`). |
| `CASINO_LOCAL_WALLET_VIRTUAL_FOOTBALL_ENABLED` | `true` to enable `virtual-football` (default `false`). |

At least one client must be enabled. `slot-engine` may call wagers, payouts and ledger-entries for `classic-3reel`; `virtual-football` may also call refunds, for `virtual-football`. Caps and rate limits are those of `application.yml`; tokens live at most 60 s.

A game reads its private key by importing its own directory only, for example `SPRING_CONFIG_IMPORT=configtree:<directory>/slot-engine/`. This profile covers the casino side; each game's own settings for calling `http://127.0.0.1` are not part of it.

## Frontend

All commands run from `casino/frontend/`.

```bash
npm ci
npm run api:gen     # Regenerates src/api/schema.d.ts from ../openapi-phase-1.yaml
npm run typecheck
npm run test
npm run build
npm run dev
```

## Status

Walking skeleton. The backend has no player or wallet code yet; that begins with Slice 1.2 (Player Registration & Auth). Until then, the ArchUnit, JaCoCo, and Pitest gates have nothing to measure.

Not yet verified: the backend `Dockerfile` build, and CI (`.github/workflows/casino-ci.yml`), which lives outside the git root.
