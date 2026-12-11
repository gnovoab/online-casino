# Phase 1 DevOps & CI/CD Design — `online-casino / casino`

**Role:** DevOps / CI-CD (`agents/devops-cicd.md`)  
**Source:** [`architecture-phase-1.md`](architecture-phase-1.md), [`test-plan-phase-1.md`](test-plan-phase-1.md)  
**Date:** 2026-12-11  
**Status:** Ready for Implementation

---

## 1. Local Development Environment

- **PostgreSQL 16 (`docker-compose.yml`):** Single local Postgres 16 container with a `pg_isready` healthcheck and named volume (gitignored).
- **Dev RS256 Keypair:** Provide a small helper script (`scripts/gen-dev-keys.sh`) that generates a local RSA 2048-bit keypair into a gitignored `.dev-keys/` folder (`private.pem`, `public.pem`). Never commit keys.
- **Environment Configuration (`.env.example`):** Document all required runtime variables with safe placeholder values:
  - `DB_URL`, `DB_USER`, `DB_PASSWORD`
  - `JWT_PRIVATE_KEY_PATH`, `JWT_PUBLIC_KEY_PATH`
  - `IDENTITY_HASH_PEPPER`
  - `CORS_ALLOWED_ORIGIN` (e.g., `http://localhost:5173`)
  - `SPRING_PROFILES_ACTIVE=dev` (enables Swagger UI & `/v3/api-docs` locally only)

---

## 2. Containerization (Backend)

- **Multi-stage `Dockerfile`:**
  - Stage 1: Gradle/Temurin 21 JDK build producing the layered Spring Boot JAR.
  - Stage 2: Minimal `eclipse-temurin:21-jre-alpine` image running as a **non-root user** (`appuser`), with no secrets baked in.
- **Runtime Hygiene:**
  - `server.shutdown=graceful`
  - Health probes exposed at `/actuator/health/liveness` and `/actuator/health/readiness` (minimal details outside `dev`).
  - Flyway migrations run automatically on startup (backward-compatible schema evolution).

---

## 3. CI/CD Pipeline (GitHub Actions)

Triggered on every PR targeting `main` and every push to `feature/*`, `fix/*`, or `chore/*`:

1. **Backend Quality Gate (`casino-backend`):**
   - Java 21 + Gradle Build Cache (`org.gradle.caching=true`) & Configuration Cache (`org.gradle.configuration-cache=true`).
   - Centralized Version Catalog (`gradle/libs.versions.toml`) and Gradle dependency lockfiles (`./gradlew dependencies --write-locks`; no dynamic `+` versions).
   - `./gradlew check` (Spotless, Error Prone, NullAway, ArchUnit, unit + Testcontainers integration tests, JaCoCo ≥ 85% line / 80% branch on `player`, `wallet`, `compliance`).
   - `./gradlew pitest` (≥ 80% mutation score).
2. **Frontend Quality Gate (`casino-web`):**
   - Node 22 + npm cache.
   - `npm ci` → `npm run api:check` (verify `openapi-typescript` generated types are in sync with `openapi-phase-1.yaml`) → `npm run lint` → `npm run typecheck` → `npm run test` (Vitest) → `npm run build` (with bundle-size budget check).
3. **Security & Supply Chain (Blocking PR Gates):**
   - **SAST:** CodeQL or Semgrep on Java & TypeScript.
   - **Secrets Scanning:** Gitleaks or TruffleHog on PR diffs.
   - **SCA / Dependencies:** OWASP Dependency-Check (Gradle) + `npm audit` (fail on Critical/High CVEs).
   - **Container & SBOM:** Trivy scan on the built Docker image + SBOM generation.
