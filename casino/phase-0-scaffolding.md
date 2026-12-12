# Phase 0 — Scaffolding (Walking Skeleton)

**Owner:** Project Scaffolder (`agents/03-build/project-scaffolder.md`)
**Status:** In progress. Backend and frontend skeletons are pushed. PR not opened. Pre-review not run.
**Numbering:** Phase 0 sits before Phase 1 slices (`requirements-phase-1.md` §8) so that Phase 1 numbering stays unchanged.

---

## 1. Purpose

Stand up a runnable, quality-gated skeleton so that feature slices (1.2 onward) start with every gate active, the observability and API documentation baseline in place, and a verified local run path. Phase 0 adds no business features.

## 2. Entry Criteria

- [x] Phase 1 design complete: specs, architecture, OpenAPI contract, test plan, frontend and DevOps design, enterprise review.
- [x] Scaffolder profile and mandatory checklist defined (commit `ccd2c7f`).

## 3. Scope

**In scope:** Gradle build with quality gates, Spring Boot runtime baseline (actuator, OpenAPI, logging, security baseline), Flyway baseline schema, local Postgres, Dockerfile, CI workflow, frontend skeleton, README and docs.

**Out of scope:** Player, Wallet, and Lobby business logic and endpoints (Slices 1.2 to 1.4). Real JWT issuance. Dev keys in use.

## 4. Deliverables and Status

| # | Deliverable | Location | Status | Evidence |
| --- | --- | --- | --- | --- |
| D1 | Gradle 9.9.3 wrapper | `casino/backend/gradlew`, `gradle/wrapper/` | Done | `./gradlew help` and `check` run from wrapper |
| D2 | Version catalog, lockfiles | `gradle/libs.versions.toml`, `gradle.lockfile`, `settings-gradle.lockfile` | Done | `./gradlew dependencies --write-locks` |
| D3 | Spotless (`googleJavaFormat`) | `build.gradle.kts` | Done | `spotlessCheck` in `check` |
| D4 | Checkstyle (0 warnings) | `config/checkstyle/checkstyle.xml` | Done | `checkstyleMain`, `checkstyleTest` pass |
| D5 | Error Prone + NullAway (main sources) | `build.gradle.kts` | Done | `compileJava` succeeds |
| D6 | Error Prone on test sources | `build.gradle.kts` | Done | Enabled on `compileTestJava`; passes `./gradlew check` |
| D7 | ArchUnit fitness functions (4 rules) | `ArchitectureRulesTest.java` | Done, **vacuous** until `player`/`wallet` exist | Passes with `allowEmptyShould` |
| D8 | JaCoCo gates (85% line / 80% branch on `player.*`, `wallet.*`, `player.compliance.*`) | `build.gradle.kts` | Configured, **vacuous** until code exists | `jacocoTestCoverageVerification` passes |
| D9 | Pitest (80% threshold) | `build.gradle.kts` | Runs. **Open:** `failWhenNoMutations=false` until targets exist | `./gradlew pitest` passes |
| D10 | Spring Boot 4.2 runtime, `bootRun` against local Postgres | `CasinoApplication`, `application*.yml` | Done | Flyway applied, `ddl-auto=validate` passes, `/actuator/health` `UP` |
| D11 | Swagger UI, OpenAPI JSON and YAML (`dev` only) | `OpenApiConfig`, `application-dev.yml` | Done | `ObservabilityAndOpenApiTest` |
| D12 | Production hygiene: docs and Swagger blocked outside `dev` | `OpenApiDisabledInProdTest.java` | Done | Returns `403` in default profile |
| D13 | Actuator health, liveness, readiness | `application.yml` | Done | `ObservabilityAndOpenApiTest` |
| D14 | Security baseline (stateless, deny-by-default) | `SecurityConfig.java` | Done, **partial test coverage** | No test enumerates all routes yet (`AC-SITE-2`) |
| D15 | Flyway baseline schema (V1) | `db/migration/V1__init_schema.sql` | Done | Applied on `bootRun` |
| D16 | Colored dev logs, ECS JSON in default profile | `application*.yml` | Done | Verified in console output |
| D17 | `java -jar` runs in both profiles | `build.gradle.kts` (plain jar disabled) | Done | Both profiles return `200` |
| D18 | Local Postgres | `casino/docker-compose.yml` | Done | `docker-compose up -d postgres` healthy |
| D19 | Backend Dockerfile (non-root, lockfiles and `config/` copied) | `casino/backend/Dockerfile` | Done | `docker build -t casino-backend:local .` succeeded (exit 0) |
| D20 | CI workflow (backend, frontend, security) | `.github/workflows/casino-ci.yml` | Committed, **open:** not run | Check the Actions tab on `gnovoab/online-casino` |
| D21 | Frontend skeleton (Vite, React 19, generated API types) | `casino/frontend/` | Verified earlier, **open:** re-run after backend changes | `npm run typecheck`, `test`, `build` |
| D22 | Dev RSA key script | `casino/scripts/gen-dev-keys.sh` | Written, not run | Needed for Slice 1.2 JWT |
| D23 | Backend and casino READMEs, `docs/` flow folder | `casino/README.md`, `casino/backend/README.md`, `casino/backend/docs/` | Done | Reviewed |
| D24 | Repository and branch | `projects/online-casino` (`gnovoab/online-casino`) | Pushed to `chore/phase-1-walking-skeleton` at `d59dbae` | Remote ref verified |

## 5. Verification Gate (Exit)

Phase 0 exits only when all of these pass on a clean checkout (from the Scaffolder profile):

1. `./gradlew check` green.
2. `./gradlew pitest` runs without an unexplained failure.
3. `./gradlew bootJar` produces one runnable jar.
4. `java -jar` answers `200` on `/actuator/health` with no profile and with `dev`.
5. `docker-compose up -d postgres` and `./gradlew bootRun` reach `UP`.
6. `docker build` of the backend Dockerfile succeeds. **(D19, done)**
7. IntelliJ Run on the main class, with the `dev` profile set, shows the same results as the README. **(not yet confirmed by user)**
8. Frontend `typecheck`, `test`, and `build` pass. **(D21, re-run pending)**

Current state: steps 1 to 6 pass. Steps 7 and 8 are open.

## 6. Decisions Recorded

| Decision | Reason | Reversal condition |
| --- | --- | --- |
| Pitest `1.19.0` (not `1.15.0`) | `1.15.0` fails on Gradle 9 | Upstream fix |
| Error Prone Gradle plugin `5.2.0` | `4.x` emits `setVisible` deprecations on Gradle 9 | Never; keep current |
| `failWhenNoMutations=false` | No `player`/`wallet` code yet | First slice that adds code to the targeted packages |
| Error Prone + NullAway kept enabled on tests (`compileTestJava`) | Code owner decision on `[P0-D6]` (`gnovoab/ai-task-board#3`); matches `build.gradle.kts` (`tasks.withType<JavaCompile>`) | Code owner decision |
| Dev profile only for Swagger and docs | Prod hygiene requirement | Never |
| Separate repo for `projects/online-casino` | Workspace ignores `projects/*` | Revisit if the workspace owns the casino repo |
| Push to `chore/*` only, not `main` | Workspace policy | Once `main` exists and branch protection is on |

## 7. Known Risks

- **Vacuous gates:** D7 and D8 pass without testing anything. The handoff must say so.
- **No `main` branch on the casino remote:** no PR base, so the merge gate has no target.
- **Required checks not configured:** branch protection must require `backend`, `frontend`, and `security`.
- **Default DB credentials in `application.yml`** (`casino`/`casino`). Acceptable for local use. Non-local profiles should require `DB_PASSWORD`.
- **IDE run profile:** IntelliJ Run without `dev` gives production defaults (Swagger `403`). Documented in the backend README.
- **Root cause of the IDE `NoClassDefFoundError` is unknown.** The user reports it resolved.

## 8. Open Decisions for the User

1. Create `main` on `gnovoab/online-casino`, and turn on branch protection for `backend`, `frontend`, and `security`?
2. ~~Enable Error Prone on test sources (D6), or keep it disabled with a written justification?~~ **Decided:** keep Error Prone and NullAway enabled on `compileTestJava` (see §6).
3. Open the PR from `chore/phase-1-walking-skeleton` once `main` exists?

## 9. Agents Involved

| Role | Work in Phase 0 |
| --- | --- |
| Project Scaffolder | Skeleton, gates, verification, README, docs |
| Backend Developer | Not yet engaged (handoff at Slice 1.2) |
| Frontend Developer | Skeleton only |
| DevOps / CI-CD | CI workflow and Dockerfile (D19, D20) to be verified |
| Code Reviewer, QA Engineer | Pre-review of the walking skeleton not yet run |

## 10. Handoff to Slice 1.2

On exit, Phase 0 hands off to Backend Developer and QA Engineer for `AC-1.1` to `AC-2.3` (`requirements-phase-1.md` §8). The handoff must list D6, D7, D8, D9, and D14 as open, and must include the verification gate results.

## 11. References

- Scaffolder profile and checklist: `agents/03-build/project-scaffolder.md` (commits `ccd2c7f`, `c95893e`)
- Gradle skill: `skills/backend/gradle-static-analysis.md`
- Journal: `journal/online-casino/build-log.md` (rows 13 to 15), `journal/online-casino/retrospective.md` (§5)
- Casino repo commit: `d59dbae` on `chore/phase-1-walking-skeleton`
