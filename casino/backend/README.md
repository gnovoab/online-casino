# Casino Backend (`casino/backend`)

Modular monolith backend for Phase 1 of the play-money Online Casino platform (Player, Wallet, Lobby).  
**Stack:** Java 21 / Spring Boot 4.2.0 / Gradle 9.9.3

## Quick Start

### Prerequisites
- **JDK 21** (Gradle toolchain targets `--release 21`; in IntelliJ set **Gradle JVM** to JDK 21)
- **Docker** (required for Testcontainers PostgreSQL integration tests and local Postgres)
  - On macOS with Colima:
    ```bash
    colima start
    export DOCKER_HOST="unix://${HOME}/.colima/default/docker.sock"
    export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
    ```

### Run Locally
1. Start PostgreSQL from `casino/`:
   ```bash
   cd ..
   docker-compose up -d postgres
   ```
2. Optional dev RSA keys (for JWT signing):
   ```bash
   ../scripts/gen-dev-keys.sh
   ```
3. Start the backend from `casino/backend/`:
   ```bash
   ./gradlew bootRun
   ```
   `bootRun` activates the `dev` profile by default (colored logs + Swagger UI + OpenAPI docs).

**Local URLs (`dev` profile):**
- [Swagger UI](http://localhost:8080/swagger-ui/index.html)
- [OpenAPI JSON](http://localhost:8080/v3/api-docs) · [OpenAPI YAML](http://localhost:8080/v3/api-docs.yaml)
- [Health Endpoint](http://localhost:8080/actuator/health)

**IntelliJ tip (`CasinoApplication.main`):**  
IntelliJ's Run button starts without a profile (production defaults: ECS JSON logs, Swagger UI returns `403`). To run locally in IntelliJ, either run the Gradle task `bootRun` from the Gradle tool window, **or** edit the `CasinoApplication` Run Configuration and set **Active profiles** to `dev` (or `SPRING_PROFILES_ACTIVE=dev`).

## Architecture at a Glance

Base package: `com.gnovoab.casino`. Organized by feature module so boundaries can be split later without rewriting domain logic.

```mermaid
flowchart LR
    Client([HTTP Client / SPA])

    subgraph Backend["Casino Backend (Spring Boot Modular Monolith)"]
        direction TB
        Edge["HTTP Edge & Cross-Cutting (shared)<br/>Correlation ID · Rate Limit · JWT Auth · RFC 7807 Errors · UTC Clock"]

        subgraph Modules["Domain Modules (controller → service → repository)"]
            direction LR
            Lobby["Lobby<br/>Public game catalog"]
            Player["Player<br/>Auth · Registration · Self-Exclusion"]
            Wallet["Wallet<br/>Play-money ledger · 24h idempotency"]
        end

        Edge --> Lobby
        Edge --> Player
        Edge --> Wallet
        Player -- "WalletProvisioningPort<br/>(on register)" --> Wallet
    end

    Gamstop([GAMSTOP API<br/>External Compliance])
    DB[(PostgreSQL<br/>Flyway Schema)]

    Client -- "HTTPS / REST<br/>(JSON + JWT)" --> Edge
    Player -- "GamstopPort<br/>(outside @Transactional)" --> Gamstop
    Player -- "JPA / ACID" --> DB
    Wallet -- "JPA / ACID" --> DB
```

### Modules

| Module | Package | Responsibility | Status |
| --- | --- | --- | --- |
| `shared` | `com.gnovoab.casino.shared` | Security filter chain, JWT, correlation ID, rate limiting, RFC 7807 errors, UTC `Clock`, OpenAPI config | Implemented |
| `player` | `com.gnovoab.casino.player` | Registration, auth/refresh/logout, GAMSTOP compliance, profile & self-exclusion | Implemented (Auth) / Planned (Profile & Self-Exclusion) |
| `wallet` | `com.gnovoab.casino.wallet` | Wallet provisioning on register, atomic play-money ledger, 24h idempotency | Implemented (Provisioning) / Planned (Ledger API) |
| `lobby` | `com.gnovoab.casino.lobby` | Public game catalog | Planned |

### Architectural Invariants (Enforced by `ArchitectureRulesTest`)
1. **Strict layering:** Controllers never depend on repositories (`controller → service → repository`); `wallet` never depends on `player.controller`.
2. **No external calls inside `@Transactional`:** `@Transactional` classes must not call external compliance adapters (`..compliance..`).
3. **Injected UTC `Clock`:** `player` and `wallet` must use the injected `java.time.Clock` bean — never `LocalDate.now()` or `Instant.now()`.
4. **Global lock order:** Concurrent operations acquire locks in strict order `advisory(identity_hash) → players → wallets / refresh_tokens` (`SELECT ... FOR UPDATE`), never reversed.

## Documentation Map

| Document | Purpose |
| --- | --- |
| [`docs/README.md`](docs/README.md) | Per-endpoint backend flow diagrams (`docs/flows/`) |
| [`../openapi-phase-1.yaml`](../openapi-phase-1.yaml) | Contract-first OpenAPI 3.1 specification |
| [`../architecture-phase-1.md`](../architecture-phase-1.md) | Phase 1 system architecture and ADRs |
| [`../test-plan-phase-1.md`](../test-plan-phase-1.md) | Phase 1 test strategy and coverage plan |
| [`../specs/`](../specs/) | Feature specifications |

## Profiles, Endpoints & Configuration

| Endpoint | `dev` profile | Default (prod) |
| --- | --- | --- |
| `GET /actuator/health` | `200 UP` (with details) | `200 UP` (no details) |
| `GET /actuator/health/liveness` | `200 UP` | `200 UP` |
| `GET /actuator/health/readiness` | `200 UP` | `200 UP` |
| `GET /v3/api-docs` | `200` OpenAPI 3.1 JSON | `403` (disabled) |
| `GET /v3/api-docs.yaml` | `200` OpenAPI 3.1 YAML | `403` (disabled) |
| `GET /swagger-ui/index.html` | `200` Swagger UI | `403` (disabled) |
| `GET /actuator/prometheus` | `200` Prometheus metrics | Disabled |

- `src/main/resources/application.yml` — base config (`ddl-auto: validate`, `open-in-view: false`, ECS structured JSON logging, OpenTelemetry tracing, graceful shutdown).
- `src/main/resources/application-dev.yml` — enables Swagger UI, `/v3/api-docs`, Prometheus, and health details.
- `src/main/resources/db/migration/V1__init_schema.sql` — Flyway initial schema (`players`, `refresh_tokens`, `self_exclusions`, `compliance_audit_logs`, `wallets`, `ledger_entries`, `idempotency_records`).
- Database env vars: `DB_URL`, `DB_USER`, `DB_PASSWORD` (defaults match `../docker-compose.yml`).
- `CASINO_LOCK_TIMEOUT_MS` (default `5000`): PostgreSQL session `lock_timeout` applied to every pooled connection (Hikari `connection-init-sql`), bounding `SELECT … FOR UPDATE` and `pg_advisory_xact_lock` waits; expiry surfaces as retryable `503` (board #41).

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
