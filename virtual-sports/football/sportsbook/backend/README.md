# Football Sportsbook Backend (`sportsbook/backend`)

`online-casino` virtual sports football Sportsbook walking skeleton
(`com.gnovoab.virtualsports.football.sportsbook`). Part of the multi-project Gradle build at
`virtual-sports/football`; see [`../../README.md`](../../README.md) for local setup and
[`../../architecture.md`](../../architecture.md) §3.2/§6 for the module blueprint.

## Commands (from `virtual-sports/football`)

```bash
./gradlew :sportsbook:check          # Spotless, Checkstyle, Error Prone/NullAway, ArchUnit, tests, JaCoCo
./gradlew :sportsbook:pitest         # mutation testing (threshold 80%)
./gradlew :sportsbook:bootRun        # dev profile active, port 8082 by default
./gradlew :sportsbook:bootJar        # single runnable jar in sportsbook/backend/build/libs
```

Local infra (from `virtual-sports/football`): `docker compose up -d postgres kafka kafka-init`.
`application-dev.yml` matches Compose (`football_sportsbook` database, runtime role
`football_sportsbook_app`, Flyway role `football_sportsbook_flyway`; PostgreSQL on
`localhost:5433`, Kafka on `localhost:9092`). Testcontainers PostgreSQL + Kafka are used by
integration tests; on macOS Colima export `DOCKER_HOST` and
`TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE`.

- Swagger UI / OpenAPI (`dev` only): `http://localhost:8082/swagger-ui/index.html` ·
  `http://localhost:8082/v3/api-docs` · `http://localhost:8082/v3/api-docs.yaml`
- Health: `http://localhost:8082/actuator/health` (liveness/readiness enabled)
- Prometheus (`dev` only): `http://localhost:8082/actuator/prometheus`

**IntelliJ:** Run `SportsbookApplication.main` without a profile starts with production defaults
(ECS JSON logs, Swagger/OpenAPI `403`). Use the Gradle `bootRun` task or set **Active profiles**
to `dev` in the Run Configuration.

Scaffold includes: `Clock` bean, baseline Flyway `V1` schema (`matches`, `market_selections`,
`selection_results`, `bets`, `settlement_outbox`, `processed_feed_messages`,
`quarantine_buffer`), Kafka consumer/DLQ producer baseline + DLQ topic provisioning config for
`vs.soccer.sportsbook.dlq.v1`, deny-by-default stateless security baseline, wallet/auth/rate-cap
configuration placeholders (ADR-006/ADR-007), health/metrics/OpenAPI logging/tracing baseline,
and ArchUnit zero-HTTP-in-TX/`Clock`/no-RNG/feed/wallet-boundary/filter rules. No placement,
settlement, or consumer business handlers yet.
