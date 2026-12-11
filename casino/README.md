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
