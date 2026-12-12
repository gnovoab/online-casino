# Casino Backend (`casino/backend`)

Java 21 / Spring Boot 4.2.0 / Gradle 9.9.3 modular monolith for Phase 1 of the play-money Online Casino platform (Player, Wallet, Lobby).

## API Documentation & OpenAPI Links

Available when running locally with the `dev` profile (`./gradlew bootRun`):

- [Swagger Documentation (UI)](http://localhost:8080/swagger-ui/index.html)
- [OpenAPI Definitions (JSON)](http://localhost:8080/v3/api-docs)
- [OpenAPI Definitions (YAML)](http://localhost:8080/v3/api-docs.yaml)
- [Contract-First OpenAPI 3.1 Spec (file)](../openapi-phase-1.yaml)

## Architecture & Package Layout

Base package: `com.gnovoab.casino`. Organized by feature package so modules can be split later without rewriting boundaries:

```text
src/main/java/com/gnovoab/casino/
├── CasinoApplication.java
├── shared/
│   ├── config/
│   │   ├── ClockConfig.java        # Injectable java.time.Clock (UTC)
│   │   └── OpenApiConfig.java      # OpenAPI 3.1 metadata + bearerAuth scheme
│   └── security/
│       └── SecurityConfig.java     # Stateless, deny-by-default filter chain
├── player/                         # Slice 1.2: Registration, Auth, Self-Exclusion, Compliance
├── wallet/                         # Slice 1.3: Atomic play-money ledger & 24h idempotency
└── lobby/                          # Public game lobby
```

Key architectural rules (enforced by `ArchitectureRulesTest` via ArchUnit):
- Controllers must not depend on repositories directly (`controller → service → repository`).
- `wallet` must not depend on `player.controller`.
- `@Transactional` classes must not call external compliance adapters (`..compliance..`).
- `player` and `wallet` must use the injected `java.time.Clock` bean — never `LocalDate.now()` or `Instant.now()`.
- Lock ordering for concurrent operations: `advisory(identity_hash)` → `players` → `wallets` / `refresh_tokens` (`SELECT ... FOR UPDATE`), never reversed.

### Component Overview

```mermaid
flowchart TB
    Client([HTTP Client])

    subgraph shared["shared (config, security, web, error)"]
        Filters["CorrelationIdFilter / RateLimitFilter / JwtAuthenticationFilter"]
        Security["SecurityConfig & JwtService"]
        Clock["ClockConfig (UTC Clock) & IdentityHashService"]
        Errors["GlobalExceptionHandler (RFC 7807)"]
    end

    subgraph lobby["lobby"]
        LobbyCtrl["lobby.controller"]
        LobbySvc["lobby.service"]
        LobbyCtrl --> LobbySvc
    end

    subgraph player["player"]
        PlayerCtrl["player.controller"]
        PlayerSvc["player.service (orchestrators, non-transactional)"]
        PlayerTx["player.service (*TransactionService, @Transactional)"]
        PlayerRepo["player.repository"]
        Compliance["player.compliance (GamstopPort)"]
        PlayerCtrl --> PlayerSvc
        PlayerSvc --> PlayerTx
        PlayerSvc --> Compliance
        PlayerTx --> PlayerRepo
    end

    subgraph wallet["wallet"]
        WalletCtrl["wallet.controller"]
        WalletSvc["wallet.service (WalletProvisioningPort, @Transactional)"]
        WalletRepo["wallet.repository"]
        WalletCtrl --> WalletSvc
        WalletSvc --> WalletRepo
    end

    DB[(PostgreSQL)]

    Client --> Filters
    Filters --> Security
    Security --> LobbyCtrl
    Security --> PlayerCtrl
    Security --> WalletCtrl

    PlayerTx --> WalletSvc
    PlayerSvc -. uses .-> Clock
    PlayerTx -. uses .-> Clock
    WalletSvc -. uses .-> Clock

    PlayerRepo --> DB
    WalletRepo --> DB
```

Full design docs live one level up in `../`:
- `../architecture-phase-1.md`
- `../openapi-phase-1.yaml`
- `../test-plan-phase-1.md`
- `../specs/`

Per-endpoint backend flow diagrams live in [`docs/`](docs/README.md) (`docs/flows/`).

## Prerequisites

- **JDK 21** (Gradle toolchain targets `--release 21`; in IntelliJ set **Gradle JVM** to JDK 21)
- **Docker** (required for Testcontainers PostgreSQL integration tests and local Postgres)
  - On macOS with Colima:
    ```bash
    colima start
    export DOCKER_HOST="unix://${HOME}/.colima/default/docker.sock"
    export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
    ```

## Running Locally

1. Start PostgreSQL from `casino/`:
   ```bash
   cd ..
   docker-compose up -d postgres
   ```
2. Start the backend from `casino/backend/`:
   ```bash
   ./gradlew bootRun
   ```
   `bootRun` activates the `dev` profile by default (colored logs + Swagger UI + OpenAPI docs).

   **Running from IntelliJ (`CasinoApplication.main`):**
   IntelliJ's Run button starts without a profile (production defaults: ECS JSON logs, Swagger UI returns `403`). To run locally in IntelliJ, either:
   - Run the Gradle task `bootRun` from the Gradle tool window, **or**
   - Edit the `CasinoApplication` Run Configuration and set **Active profiles** to `dev` (or add `SPRING_PROFILES_ACTIVE=dev` to Environment variables).

3. Optional dev RSA keys (for JWT signing in Slice 1.2):
   ```bash
   ../scripts/gen-dev-keys.sh
   ```

### Profiles & Endpoints

| Endpoint | `dev` profile | Default (prod) |
| --- | --- | --- |
| `GET /actuator/health` | `200 UP` (with details) | `200 UP` (no details) |
| `GET /actuator/health/liveness` | `200 UP` | `200 UP` |
| `GET /actuator/health/readiness` | `200 UP` | `200 UP` |
| `GET /v3/api-docs` | `200` OpenAPI 3.1 JSON | `403` (disabled) |
| `GET /v3/api-docs.yaml` | `200` OpenAPI 3.1 YAML | `403` (disabled) |
| `GET /swagger-ui/index.html` | `200` Swagger UI | `403` (disabled) |
| `GET /actuator/prometheus` | `200` Prometheus metrics | Disabled |

### Configuration & Database Migrations

- `src/main/resources/application.yml` — base config (`ddl-auto: validate`, `open-in-view: false`, ECS structured JSON logging, OpenTelemetry tracing, graceful shutdown).
- `src/main/resources/application-dev.yml` — enables Swagger UI, `/v3/api-docs`, Prometheus, and health details.
- `src/main/resources/db/migration/V1__init_schema.sql` — Flyway initial schema (`players`, `refresh_tokens`, `self_exclusions`, `compliance_audit_logs`, `wallets`, `ledger_entries`, `idempotency_records`).
- Database env vars: `DB_URL`, `DB_USER`, `DB_PASSWORD` (defaults match `../docker-compose.yml`).

## Quality Gates & Testing

Run the full verification suite:

```bash
./gradlew check
```

This runs:
1. **Spotless** (`googleJavaFormat`, unused imports, trailing whitespace) — auto-fix with `./gradlew spotlessApply`.
2. **Checkstyle** (`config/checkstyle/checkstyle.xml`, 0 warnings allowed).
3. **Error Prone + NullAway** (compile-time bug and null-safety checks on `com.gnovoab.casino`).
4. **Tests** (JUnit 5 + AssertJ + ArchUnit + Testcontainers PostgreSQL):
   - `ArchitectureRulesTest` — architectural fitness functions.
   - `ObservabilityAndOpenApiTest` — `dev` profile health, liveness/readiness probes, OpenAPI JSON/YAML, Swagger UI HTML.
   - `OpenApiDisabledInProdTest` — verifies docs/Swagger return `403` outside `dev`.
5. **JaCoCo** — 85% line / 80% branch coverage on `player.*`, `wallet.*`, and `player.compliance.*`.

Mutation testing:

```bash
./gradlew pitest
```

Targets `player.*` and `wallet.*` with an 80% mutation threshold.

## Dependency Management

- Versions are centralized in `gradle/libs.versions.toml` (no dynamic `+` versions).
- Dependency locking is enabled (`gradle.lockfile`, `settings-gradle.lockfile`). After adding or upgrading dependencies, regenerate locks with:
  ```bash
  ./gradlew dependencies --write-locks
  ```
- Gradle Build Cache, Configuration Cache, and parallel execution are enabled in `gradle.properties`.
