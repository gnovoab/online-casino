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

Scaffold includes: `Clock` bean, `RngPort` + deterministic `SeededRng` adapter, baseline Flyway
`V1` schema (`leagues`, `matches`, `markets`, `selections`, `selection_results`, `outbox_events`),
Kafka topic provisioning config for `vs.soccer.match-events.v1` / `vs.soccer.control.v1`,
deny-by-default stateless security baseline, health/metrics/OpenAPI logging/tracing baseline,
and ArchUnit outbox/`Clock`/`RngPort`/operator-agnostic rules. No feed business handlers yet.
