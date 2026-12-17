# Virtual Sports Football — Engine + Sportsbook (Slice 1 Walking Skeletons)

Play-money (`PLAY` credits) virtual soccer Feed Engine and `online-casino` Sportsbook
skeletons per [`architecture.md`](architecture.md) (`WI-FB-004`, `ai-task-board#128`).
**Stack:** Java 21 (`--release 21`) / Spring Boot 4.2.0 / Gradle 9.9.3 wrapper (`./gradlew`) /
PostgreSQL 16 + Flyway / Kafka + Testcontainers (PostgreSQL + Kafka).

This repository slice is **scaffold only**: no feed/simulation, settlement, or bet-placement
business logic is implemented yet. Startup `./gradlew check` and `./gradlew pitest` are green.

## Structure

```text
virtual-sports/football/
├── settings.gradle.kts / build.gradle.kts      # multi-project Gradle root (:engine, :sportsbook)
├── gradle/libs.versions.toml / gradle wrapper  # pinned versions + wrapper
├── config/checkstyle/                          # shared Checkstyle rules
├── docker-compose.yml                          # PostgreSQL 16 + Kafka (KRaft) + topic init
├── db/init/01-roles-and-databases.sql          # separate DBs + Flyway/runtime least-privilege roles
├── docs/README.md + docs/flows/                # endpoint index + per-endpoint Mermaid flows
├── configuration.md                            # OQ-FB-01 config reference
├── runbooks/quarantine-replay.md               # A4 ops replay procedure skeleton
├── engine/backend/                             # com.gnovoab.virtualsports.football.engine
│   └── src/main/resources/db/migration/V1__init_engine_schema.sql
└── sportsbook/backend/                         # com.gnovoab.virtualsports.football.sportsbook
    └── src/main/resources/db/migration/V1__init_sportsbook_schema.sql
```

Both services share one Gradle build root (project dirs `engine/backend`, `sportsbook/backend`),
so the wrapper runs from `virtual-sports/football`:

```bash
./gradlew :engine:check
./gradlew :sportsbook:check
./gradlew :engine:pitest :sportsbook:pitest
./gradlew :engine:bootJar :sportsbook:bootJar
```

## Quick Start (local)

Prerequisites: **JDK 21** (Gradle toolchain targets 21; set IntelliJ Gradle JVM to JDK 21) and
**Docker** (Testcontainers + Compose). On macOS with Colima export:

```bash
export DOCKER_HOST="unix://${HOME}/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
```

Start local infrastructure (PostgreSQL on host port `5433`, Kafka on `9092`, topics created by
`kafka-init`):

```bash
docker compose up -d postgres kafka kafka-init
```

Run a service from `virtual-sports/football`:

```bash
./gradlew :engine:bootRun      # http://localhost:8081 (dev profile active by default)
./gradlew :sportsbook:bootRun  # http://localhost:8082 (dev profile active by default)
```

`application-dev.yml` defaults match Compose (`football_engine`/`football_sportsbook`,
`football_*_app` DML-only runtime roles, `football_*_flyway` migration roles); `.env.example`
lists overrides. **Local URLs (`dev` profile):**

| Service | Health | Swagger UI / OpenAPI | Prometheus |
| --- | --- | --- | --- |
| Engine (`8081`) | `http://localhost:8081/actuator/health` | `http://localhost:8081/swagger-ui/index.html`, `/v3/api-docs`, `/v3/api-docs.yaml` | `/actuator/prometheus` |
| Sportsbook (`8082`) | `http://localhost:8082/actuator/health` | `http://localhost:8082/swagger-ui/index.html`, `/v3/api-docs`, `/v3/api-docs.yaml` | `/actuator/prometheus` |

**IntelliJ tip:** running `EngineApplication.main` / `SportsbookApplication.main` from IntelliJ
starts without a profile (production defaults: ECS JSON logs, Swagger/OpenAPI `403`, Prometheus
unexposed). Run the Gradle `bootRun` task or set **Active profiles** to `dev` in the Run
Configuration. `bootRun` activates `dev` by default.

## Profiles, Endpoints & Configuration

| Endpoint | `dev` profile | Default (prod) |
| --- | --- | --- |
| `GET /actuator/health` (plus `/liveness`, `/readiness`) | `200 UP` (with details) | `200 UP` (no details) |
| `GET /v3/api-docs`, `/v3/api-docs.yaml`, `/swagger-ui/index.html` | `200` OpenAPI 3.1 / HTML | `403` (denied) |
| `GET /actuator/prometheus` | `200` Prometheus metrics | `401` (unauthenticated, not exposed) |
| Other app/unknown routes | deny-by-default (`401` RFC 7807) | deny-by-default (`401` RFC 7807) |

- Base config (`application.yml`): `ddl-auto: validate`, `open-in-view: false`, ECS structured
  JSON logging, OpenTelemetry tracing, graceful shutdown, Kafka producer/consumer baseline,
  HikariCP `connection-init-sql: SET lock_timeout = '${FOOTBALL_LOCK_TIMEOUT_MS:5000}ms'`.
- Separate Flyway role: `spring.flyway.user`/`password` use `FLYWAY_USER`/`FLYWAY_PASSWORD` when
  set; otherwise the datasource credentials are used (tests).
- Kafka topic auto-create is off by default; Compose `kafka-init` owns local topics and
  `KafkaTopicConfig` (`football.kafka.topics.auto-create=true`) is used in Testcontainers tests.
- Full values, limits, Snapshot/Wallet/auth settings: [`configuration.md`](configuration.md).
- Databases are isolated: Engine owns `football_engine`, Sportsbook owns `football_sportsbook`;
  neither reads the other's tables, and `casino` has zero Kafka dependency.

## Quality Gates & Testing

`./gradlew :engine:check` / `:sportsbook:check` runs:
1. **Spotless** (`googleJavaFormat`, unused imports, trailing whitespace) — fix with
   `./gradlew spotlessApply`.
2. **Checkstyle** (`config/checkstyle/checkstyle.xml`, 0 warnings allowed).
3. **Error Prone + NullAway** on main and test sources (`com.gnovoab.virtualsports.football`).
4. **Tests** (JUnit 5 + AssertJ + Testcontainers PostgreSQL/Kafka + ArchUnit):
   - `ArchitectureRulesTest` — Engine outbox-only Kafka boundary (`REQ-FB-006`), zero
     HTTP/Kafka-in-`@Transactional` (class- and method-level) rule, injected
     `Clock` (Instant/LocalDate/LocalDateTime/OffsetDateTime/ZonedDateTime) and broadened
     `RngPort` rules outside `simulation` (`REQ-FB-028`), operator-agnostic boundary,
     layering/read-only Snapshot rules; Sportsbook zero-HTTP/Kafka-in-`@Transactional`
     (class- and method-level), deterministic `Clock`/no-RNG, feed HTTP boundary, filter
     hygiene and controller layering. Violation fixtures prove enforcement.
   - `ObservabilityAndOpenApiTest` (dev) — health/liveness/readiness, OpenAPI JSON/YAML, Swagger
     UI, Prometheus metrics, and `/actuator/metrics` still `401` (only `health` + `prometheus`
     exposed in dev).
   - `OpenApiDisabledInProdTest` — docs `403`, metrics `401`/leak-free, minimal health,
     deny-by-default `401` outside dev, RFC 7807 problem `type`/serialized body.
   - `SmokeIntegrationTest` — full context + Flyway `V1` schema + `lock_timeout=5s` proven on
     every pooled Hikari connection.
   - `FlywaySeparateRolesIntegrationTest` — Flyway DDL role owns migration tables; DML-only
     runtime role cannot `CREATE TABLE`.
   - `KafkaTopicProvisioningIntegrationTest` — Testcontainers Kafka + expected topic
     partitions/cleanup/retention.
5. **JaCoCo** — 85% line / 80% branch with non-vacuous `verifyJacocoScope`; Engine gates every
   production package and subpackage (`engine` root plus `engine.*`, including `config`,
   `infrastructure.outbox`, `league`, `match`, `odds`, `outbox`, `shared`, `simulation`,
   `snapshot`) and `verifyJacocoScope` rejects ungated production packages or zero-line packages;
   Sportsbook gates `sportsbook.config.*`. Feature slices widen the gated package list.

Mutation testing: `./gradlew :engine:pitest :sportsbook:pitest` (threshold 80%, reports under
`build/reports/pitest/`). **Skeleton note:** Engine `simulation.*` is non-vacuous and keeps
`failWhenNoMutations=true`; Sportsbook business target packages are intentionally empty until
`#129`, so only Sportsbook keeps `failWhenNoMutations=false` and must flip it in the first
feature slice that adds code to those packages. ArchUnit rules whose target packages do not
exist yet (controllers, snapshot, feed, quarantine, transactional classes) use
`allowEmptyShould(true)` with a `#129` note and violation-fixture proof and must drop that once
real classes exist.

AsyncAPI schema compatibility (`BACKWARD_TRANSITIVE`) runs in
`football-ci.yml` via `scripts/check-asyncapi-compat.sh`, which validates `asyncapi.yaml` and
diffs the PR against its base ref.

## Handoff / Deliberate Out-of-Scope

- No Slice 1 business logic (simulation, odds pricing, outbox relay, Kafka consumer, placement,
  settlement dispatcher, quarantine replay worker) — owned by `#129`.
- No frontend workspace in this scaffold unless its slice work item lands it.
- No backoffice/replay/control HTTP endpoints (`A4`); ops replay is the runbook procedure.
- Refund endpoint/wallet implementation dependencies remain `casino` ADR-006/ADR-007 work.
- Contracts are read-only inputs: [`api-contracts.md`](api-contracts.md),
  [`asyncapi.yaml`](asyncapi.yaml), [`openapi-engine-snapshot.yaml`](openapi-engine-snapshot.yaml),
  [`openapi-sportsbook-player.yaml`](openapi-sportsbook-player.yaml), plus
  [`docs/README.md`](docs/README.md) endpoint flow index.
