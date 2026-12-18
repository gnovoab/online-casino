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

Slice 1 implementation includes: additive Flyway `V2` read-model display names and replay lease
columns; player RS256 JWT verification via cached `casino` JWKS + Service JWT minting/HTTP wallet
clients (separate per-operation pacers/clients below casino budgets); idempotent ordered Kafka
consumer (`processed_feed_messages`, monotonic sequence fencing, zero HTTP in `poll()`); local read
model + fail-closed precedence lattice/TTL; per-`seriesId` deterministic poison quarantine,
`(partition, offset)` ordered buffer, durable DLQ alert relay (`quarantine.dlq` only) and fenced
`A4` ops replay worker; two-phase single-bet placement (`PENDING_WAGER` → ADR-006 `/wagers` →
`FOR SHARE` finalize barrier → `OPEN`/`REJECTED_REFUND_PENDING`), client idempotency, honest
`POST/GET /v1/bets` Player API; `WAGER_UNKNOWN`/stale-`PENDING_WAGER` sweeper reconciled only
through read-only `GET /ledger-entries`; and the rate-paced `settlement_outbox` dispatcher
(ADR-006 `/payouts`, ADR-007 `/refunds` with `VOID`/`REJECTED_WAGER`, zero calls for `LOST`,
1h WARN / <20h halt bounds). Live refund-dependent verification against the merged `casino`
ADR-007 `POST /refunds` endpoint runs via `./gradlew :sportsbook:liveAdr007Test` after building
`casino/backend` (`bootJar`, PR #74); override jar discovery with `CASINO_LIVE_JAR` or
`-Dcasino.live.jar` if the bootJar lives elsewhere. The task is tagged `live` and excluded from
`test`/`check`.
