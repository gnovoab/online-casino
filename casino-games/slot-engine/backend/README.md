# Slot Engine Backend (`casino-games/slot-engine/backend`)

Walking-skeleton backend for the server-authoritative play-money slot engine (`slot-engine`).
**Stack:** Java 21 / Spring Boot 4.2.0 / Gradle 9.9.3 / PostgreSQL 16 + Flyway

## Quick Start

### Prerequisites

- **JDK 21** (Gradle toolchain targets `--release 21`; in IntelliJ set **Gradle JVM** to JDK 21)
- **Docker** (Testcontainers PostgreSQL 16 integration tests and local Postgres)
  - On macOS with Colima set `DOCKER_HOST` for your shell (never commit machine-specific paths):
    ```bash
    export DOCKER_HOST="unix://${HOME}/.colima/default/docker.sock"
    export TESTCONTAINERS_RYUK_DISABLED=true
    ```

### Run Locally

1. Start the slot-engine PostgreSQL database from `casino-games/slot-engine/`:
   ```bash
   cd casino-games/slot-engine
   docker compose up -d postgres
   ```
   The compose stack provisions **only** the dedicated `slot_engine` database and its two roles
   via `docker/postgres/init/01-slot-engine-bootstrap.sql`; it exposes port `5433` by default
   (override with `SLOT_DB_PORT`) so it can coexist with `casino`'s PostgreSQL on `5432`.
2. Start the backend from `casino-games/slot-engine/backend/`:
   ```bash
   ./gradlew bootRun
   ```
   `bootRun` activates the `dev` profile by default (colored logs, Swagger UI, OpenAPI docs,
   Prometheus, health details). Flyway runs with the separate migration role before the app role
   starts serving requests.

**Local URLs (`dev` profile):**
- [Swagger UI](http://localhost:8080/swagger-ui/index.html)
- [OpenAPI JSON](http://localhost:8080/v3/api-docs) · [OpenAPI YAML](http://localhost:8080/v3/api-docs.yaml)
- [Health Endpoint](http://localhost:8080/actuator/health)
- `GET /v1/slots/info` — temporary `dev`-only scaffold probe (not part of the §6 public route contract)

## Database Isolation & Least-Privilege Roles

`slot-engine` owns a dedicated `slot_engine` PostgreSQL database, an independent Flyway history,
and separate least-privilege roles (ADR-SL-01):

| Role | Created by | Privileges |
| --- | --- | --- |
| `slot_engine_flyway` | Compose init / environment provisioning | Owns `slot_engine` and the `public` schema; runs Flyway DDL migrations |
| `slot_engine_app` | Compose init / environment provisioning | Runtime login role; `CONNECT` on `slot_engine`, `USAGE` on `public`, and `SELECT/INSERT/UPDATE/DELETE` on `game_rounds` only. No DDL, no `flyway_schema_history` access, no explicit grants on any other database |

- The runtime datasource (`spring.datasource.*`, env `DB_URL`, `DB_USER`, `DB_PASSWORD`) connects
  only as `slot_engine_app` to `slot_engine`.
- Flyway (`spring.flyway.user`/`password`, env `FLYWAY_DB_USER`, `FLYWAY_DB_PASSWORD`) uses a
  separate ephemeral connection as `slot_engine_flyway`; the runtime Hikari pool never holds DDL
  credentials.
- `V1__create_game_rounds.sql` creates the single owned table `game_rounds` and grants DML on that
  table only to `slot_engine_app`. Deployed environments must provision the equivalent roles before
  the first migration.
- The local compose stack runs a dedicated PostgreSQL instance/port and never creates or references
  a `casino` database, tables, or credentials, so there is no casino database to reach from it.
- **Shared-server precondition:** PostgreSQL grants `PUBLIC` `CONNECT`/`TEMP` on newly created
  databases by default. The bootstrap revokes `PUBLIC` on `slot_engine` and the bootstrap `postgres`
  database and grants nothing on any other database. If slot-engine shares a PostgreSQL server with
  other databases (for example `casino`), database owners/operators must also revoke `PUBLIC`
  `CONNECT`/`TEMP`/`CREATE` on non-slot databases and must never grant privileges there to
  `slot_engine_app`; only then is cluster-wide zero-connect guaranteed.
- Local-only default development credentials live in `docker-compose.yml`, the bootstrap SQL, and
  `application-dev.yml`; deployments inject secrets via environment variables.

### Verify Isolation Locally

```bash
cd casino-games/slot-engine
docker compose up -d postgres

# Runtime role and database identity (works before migrations)
docker compose exec postgres psql -U slot_engine_app -d slot_engine \
  -c "SELECT current_database(), current_user"

# Apply Flyway V1 once before table-specific checks. Run this in another terminal and
# Ctrl-C after startup (or keep bootRun running):
#   cd backend && ./gradlew bootRun

# Runtime role can DML the owned table after Flyway V1 has run
docker compose exec postgres psql -U slot_engine_app -d slot_engine \
  -c "SELECT count(*) FROM game_rounds"

# Runtime role has no DDL or Flyway history access (both must fail)
docker compose exec postgres psql -U slot_engine_app -d slot_engine \
  -c "CREATE TABLE should_fail (id integer)"
docker compose exec postgres psql -U slot_engine_app -d slot_engine \
  -c "SELECT * FROM flyway_schema_history"

# No casino database exists in the slot-engine stack (connection must fail)
docker compose exec postgres psql -U slot_engine_app -d casino -c "SELECT 1"
```

`DatabaseIsolationIntegrationTest` repeats these guarantees against Testcontainers PostgreSQL 16,
including creating a decoy `casino` database/table in the same instance. It intentionally does not
revoke `PUBLIC` itself: it asserts `slot_engine_app` has no explicit database/table grants and cannot
`SELECT`, `DELETE`, or `CREATE` there (see the shared-server precondition above).
`FlywayMigrationIntegrationTest` verifies the migration role, `game_rounds`
columns/constraints/indexes, check-constraint rejection paths, and bootstrap idempotency.

### Configuration Variables

| Variable | Purpose | Local dev default (`application-dev.yml`) |
| --- | --- | --- |
| `DB_URL` | Runtime JDBC URL | `jdbc:postgresql://localhost:5433/slot_engine` |
| `DB_USER` | Runtime DB role | `slot_engine_app` |
| `DB_PASSWORD` | Runtime DB password | `slot_engine_app_dev` |
| `FLYWAY_DB_USER` | Migration DB role | `slot_engine_flyway` |
| `FLYWAY_DB_PASSWORD` | Migration DB password | `slot_engine_flyway_dev` |
| `SLOT_LOCK_TIMEOUT_MS` | PostgreSQL session `lock_timeout` | `5000` |
| `SLOT_MATH_MAX_WAGER_MINOR_UNITS` | Effective per-service max wager ceiling (minor units, `<= 1,000,000` global; keep in sync with casino, TENSION T-6) | `1000000` |
| `SLOT_MATH_MAX_PAYOUT_MINOR_UNITS` | Effective per-service max payout ceiling (minor units, `<= 100,000,000` global; keep in sync with casino, TENSION T-6) | `100000000` |

## Architecture at a Glance

Base package: `com.gnovoab.casino.slot` (architecture blueprint §3).

| Package | Scaffold contents |
| --- | --- |
| `math` | `RngPort`, production `SecureRandomRngAdapter`; `math.kernel` pure exact-integer evaluator & immutable records; `math.config` strict loaders, canonical `mathHash`, fail-fast validator gates 1–8, catalogs and verification report I/O |
| `config` | `Clock` bean (UTC), security baseline, OpenAPI 3.1 config, Flyway runner, math/observability beans |
| `shared` | `CorrelationIdFilter` (strict `X-Correlation-Id`, silent UUID fallback, MDC + echo), `SensitiveHeaderObservationFilter` |
| `web` | Dev-only `/v1/slots/info` temporary scaffold probe; actuator health/metrics |
| `round`, `walletclient`, `auth` | Skeleton package-info modules for WI-SE-008/WI-SE-009 (no dead production code) |

### Architectural Invariants (Enforced by `ArchitectureRulesTest`)

1. **Injected UTC `Clock`:** production code must not call `Instant.now()`, `LocalDate.now()`, or
   `LocalDateTime.now()`.
2. **Centralized unbiased randomness:** production code must not call `Math.random()`,
   `new Random()`, `ThreadLocalRandom`, or `SplittableRandom`; `SecureRandom` is only permitted
   behind `RngPort` in `SecureRandomRngAdapter`.
3. **Math kernel purity:** `math.kernel` must not depend on Spring, JPA, servlet, or Jackson types; `math.config` may use Jackson but not Spring/JPA/servlet.
4. **Filter hygiene:** servlet filters are constructed in `SecurityConfig`, never annotated
   `@Component`/`@Service`, and never call raw `getRequestURI()`.
5. **Web layering:** `web` must not depend on repositories, persistence, or sweepers.
6. **Non-vacuous rules:** every rule scope is asserted non-empty and each Clock/randomness/filter
   rule has a negative fixture proving it fails on a real violation.

## Profiles, Endpoints & Configuration

| Endpoint | `dev` profile | Default (prod) |
| --- | --- | --- |
| `GET /actuator/health` | `200 UP` (with details) | `200 UP` (no details) |
| `GET /actuator/health/liveness` | `200 UP` | `200 UP` |
| `GET /actuator/health/readiness` | `200 UP` | `200 UP` |
| `GET /v1/slots/info` | `200` service identity (temporary scaffold probe) | `401` (probe not loaded; outside §6 contract) |
| `GET /v3/api-docs` | `200` OpenAPI 3.1 JSON | `403` (disabled) |
| `GET /v3/api-docs.yaml` | `200` OpenAPI 3.1 YAML | `403` (disabled) |
| `GET /swagger-ui/index.html` | `200` Swagger UI | `403` (disabled) |
| `GET /actuator/prometheus` | `200` Prometheus metrics | Not exposed (`401` unauthenticated) |

- `src/main/resources/application.yml` — base config (`ddl-auto: validate`, `open-in-view: false`,
  ECS structured JSON logging, OpenTelemetry tracing, graceful shutdown, health-only actuator).
- `src/main/resources/application-dev.yml` — enables Swagger UI, `/v3/api-docs` (OpenAPI 3.1),
  Prometheus, health details, console trace/span logging, and local DB role credentials.
- `src/main/resources/db/migration/V1__create_game_rounds.sql` — Flyway baseline for `game_rounds`
  (architecture §5: columns, status/next_retry_at/lease/in-flight-marker checks, idempotency +
  positive-allowlist active-round unique indexes, sweeper due-scan, stale-INITIATED and ownership
  indexes, runtime DML grant).
- `../docker-compose.yml` — local PostgreSQL 16 for `slot_engine` only.
- `../docker/postgres/init/01-slot-engine-bootstrap.sql` — creates dedicated migration/runtime roles,
  `slot_engine` database, schema ownership, and connection isolation.

## Quality Gates & Testing

Run the full verification suite (Docker required; set `DOCKER_HOST` per the prerequisites if using
Colima):

```bash
./gradlew spotlessApply check --no-build-cache
```

This runs:

1. **Spotless** (`googleJavaFormat`, unused imports, trailing whitespace) — auto-fix with `./gradlew spotlessApply`.
2. **Checkstyle** (`config/checkstyle/checkstyle.xml`, 0 warnings allowed).
3. **Error Prone + NullAway** (compile-time bug and null-safety checks on `com.gnovoab.casino`).
4. **Tests** (JUnit 5 + AssertJ + ArchUnit + Testcontainers PostgreSQL 16):
   - `ObservabilityAndOpenApiTest` — dev health/probes, service info, correlation ID echo/fallback,
     OpenAPI 3.1 JSON/YAML, Swagger UI, Prometheus, Clock/RngPort wiring, no default in-memory user,
     and live sensitive-header observation filter wiring.
   - `OpenApiDisabledInProdTest` — docs return `403`, metrics unexposed, health minimal,
     unauthenticated `/v1/slots/**` returns `401` with echoed correlation ID, ECS logging and
     springdoc-disabled defaults outside `dev`.
   - `LogTraceCorrelationTest` — `traceId`/`spanId` MDC propagation and dev console pattern.
   - `FlywayMigrationIntegrationTest` — V1 applied by `slot_engine_flyway`; columns, indexes,
     constraints, unique/partial-index behavior, and check-constraint rejection.
   - `DatabaseIsolationIntegrationTest` — current database/user, DML-only grants, no DDL/Flyway
     history access, and no access to a decoy `casino` database/table.
   - `ArchitectureRulesTest` — Clock, RngPort/randomness, math purity, filter, and controller rules
     with non-vacuous scope assertions and negative fixtures.
   - Unit tests for `CorrelationIdFilter`, `SensitiveHeaderObservationFilter`,
     `SecureRandomRngAdapter`, and `ServiceInfoController`.
5. **JaCoCo** — 85% line / 80% branch on gated feature/logic packages (`slot.math*`,
   `slot.shared*`, `slot.web*`) with `verifyJacocoScope` failing if any include matches no measured
   lines. Spring config wiring classes (`config`: `SecurityConfig`, `FlywayConfig`, etc.) are
   exercised by integration tests but intentionally excluded from coverage/mutation gating,
   mirroring the `casino/backend` domain-package gate convention.

Mutation testing:

```bash
./gradlew pitest --no-build-cache
```

Targets the same gated production feature/logic classes (`slot.math.*`, `slot.shared.*`,
`slot.web.*`) with an 80% mutation threshold.

### Math Certification (`./gradlew verifySlotMath`)

`./gradlew verifySlotMath` is a cacheable task that loads every Game Descriptor + referenced Math
Pack, validates gates 1–7, runs the production `PaylineSlotEvaluator` through:
1. an exact 100% combinatorial enumeration when the stop space is <= 10,000,000 combinations
   (`classic-3reel`: 32^3 = 32,768 boards; exact RTP `9597.47314453125` bps),
2. deterministic sharded 10,000,000-spin Monte Carlo (fixed default seed `2026121701`, 8 shards,
   ordered reduction, byte-identical metrics for the same seed/shard count), and
3. gate-8 report parity: candidate reports are written to `build/verification/` and compared
   byte-for-byte with the committed classpath reports under `src/main/resources/slots/verification/`.

The committed `classic-3reel` v1.0.0 report is
`src/main/resources/slots/verification/classic-3reel/1.0.0.json` (`status = PASSED`,
`mathHash = 16db0ba7ef4e7666d27c2a448b9c403060bff86400f23c112220d2e876931d58`, report SHA-256
`ad677c9ca3682e75acfd56cc3d77c501bcbdef63a6fe1a4cee1db320f24d5029`). The task never overwrites
committed reports: an edited immutable pack whose canonical `mathHash` no longer matches the
committed report fails fast and requires a SemVer bump + re-certification. For a brand-new SemVer
whose committed report does not exist yet, explicitly opt in with
`./gradlew verifySlotMath -Pslot.math.verify.allowNewReport=true` to generate a candidate under
`build/verification/`, then copy/commit it and rerun without the flag.
The 10M-spin run stays out of `./gradlew check`; `check` runs strict artifact validation, golden
spins, WILD/SCATTER kernel fixtures, a fast seeded smoke simulation, and report-parity tests.

## Dependency Management

- Versions are centralized in `gradle/libs.versions.toml` (no dynamic `+` versions).
- Dependency locking is enabled (`gradle.lockfile`, `settings-gradle.lockfile`). After adding or
  upgrading dependencies, regenerate locks with:
  ```bash
  ./gradlew dependencies --write-locks
  ```
- Gradle Build Cache, Configuration Cache, and parallel execution are enabled in `gradle.properties`.
