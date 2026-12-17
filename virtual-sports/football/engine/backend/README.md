# Football Engine Backend (`engine/backend`)

Operator- and currency-agnostic virtual sports football Feed Engine walking skeleton
(`com.gnovoab.virtualsports.football.engine`). Part of the multi-project Gradle build at
`virtual-sports/football`; see [`../../README.md`](../../README.md) for local setup and
[`../../architecture.md`](../../architecture.md) §3.1/§5 for the module blueprint.

## Commands (from `virtual-sports/football`)

```bash
./gradlew :engine:check          # Spotless, Checkstyle, Error Prone/NullAway, ArchUnit, tests, JaCoCo
./gradlew :engine:pitest         # mutation testing (threshold 80%)
./gradlew :engine:bootRun        # dev profile active, port 8081 by default
./gradlew :engine:bootJar        # single runnable jar in engine/backend/build/libs
```

Local infra (from `virtual-sports/football`): `docker compose up -d postgres kafka kafka-init`.
`application-dev.yml` matches Compose (`football_engine` database, runtime role
`football_engine_app`, Flyway role `football_engine_flyway`; PostgreSQL on `localhost:5433`,
Kafka on `localhost:9092`). Testcontainers PostgreSQL + Kafka are used by integration tests;
on macOS Colima export `DOCKER_HOST` and `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE`.

- Swagger UI / OpenAPI (`dev` only): `http://localhost:8081/swagger-ui/index.html` ·
  `http://localhost:8081/v3/api-docs` · `http://localhost:8081/v3/api-docs.yaml`
- Health: `http://localhost:8081/actuator/health` (liveness/readiness enabled)
- Prometheus (`dev` only): `http://localhost:8081/actuator/prometheus`

**IntelliJ:** Run `EngineApplication.main` without a profile starts with production defaults
(ECS JSON logs, Swagger/OpenAPI `403`). Use the Gradle `bootRun` task or set **Active profiles**
to `dev` in the Run Configuration.

Slice 1 implementation includes: single active league + 90-minute scheduler with per-match
single-writer lease/fencing (`engine.scheduler.enabled`, default off for bare contexts);
deterministic simulation and pre-match 1X2 odds via injected `Clock` and `RngPort` seeded from the
persisted `rng_seed`; PostgreSQL Transactional Outbox (`outbox_events`, `Propagation.MANDATORY`)
plus single-threaded ordered Kafka relay (`..infrastructure.outbox..` only, `engine.relay.enabled`
default off); `FIXTURE` / pre-match `ODDS` / irreversible `RESULT` payloads matching AsyncAPI
(including W3C trace/correlation headers); Flyway `V2` additive feed columns; and the read-only
Snapshot REST API (`GET /v1/matches/active`, `GET /v1/matches/{seriesId}/snapshot`) with strict
RS256 reader Service JWT verification, fail-closed toggle, per-reader rate limiting, RFC 7807
errors, and no mutation routes. ArchUnit rules enforce the outbox-only Kafka boundary, injected
`Clock`/`RngPort`, read-only snapshot, no HTTP/Kafka in `@Transactional`, and operator-agnostic
boundaries.
