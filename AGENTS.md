# AGENTS.md — `online-casino`

Project-level agent instructions for **`projects/online-casino/`**. Inherits all specialist roles (`agents/`), skills (`skills/`), workflows (`workflows/`), branching/PR policies, and backend quality gates from the repository root [`AGENTS.md`](../../AGENTS.md).

---

## 1. Project Context

**`online-casino`** is a **for-fun, play-money** multi-project online casino and virtual sports platform built to practice end-to-end agentic software development.

- **No real money:** Strictly `PLAY` credits. No payment rails, banks, or real-money regulatory licensing.
- **Sub-projects:**
  - `casino/` — Core Platform: Player (18+, GAMSTOP, Self-Exclusion, RS256 Auth), Play-Money Wallet (atomic ledger, 24h idempotency), and Public Lobby.
  - `casino-games/` — `hi-low/`, `slot-engine/` (Phaser/PixiJS UIs), `roulette/`, `blackjack/`.
  - `virtual-sports/` — `football/`, `basketball/`, `tennis/`, `baseball/` (connected to the shared Wallet).
- **Stack:**
  - **Backends:** Java 21 (`--release 21`), Spring Boot 4.2.0, Gradle 9.9.3 (`./gradlew`), PostgreSQL + Flyway, Testcontainers, base package `com.gnovoab.casino.*`.
  - **Frontends:** TypeScript + React (Casino Site/Lobby), Phaser or PixiJS (canvas game UIs).

---

## 2. Source-of-Truth Documentation (Phase 1 — `casino/`)

Before implementing or modifying `casino/`, read the relevant specs:

| Document | Path |
| --- | --- |
| Validated Concept Brief | `concept-brief.md` |
| Phase 1 Requirements & SDD Plan | `casino/requirements-phase-1.md` |
| Architecture & ADRs | `casino/architecture-phase-1.md` |
| OpenAPI 3.1 Contract | `casino/openapi-phase-1.yaml` |
| Phase 1 UI Specification | `casino/design/ui-spec.md` |
| Phase 1 Design Tokens | `casino/design/tokens.json` |
| Phase 1 Test Plan & Matrix | `casino/test-plan-phase-1.md` |
| Feature Specs (SDD) | `casino/specs/player-registration.md`, `player-login.md`, `site-and-lobby.md`, `self-exclusion.md`, `wallet.md`, `cross-cutting-nfr.md` |

---

## 3. Non-Negotiable Engineering Rules

- **Server-authoritative outcomes:** All RNG, card draws, spins, and match simulations execute on the backend.
- **Compliance is fail-closed:** GAMSTOP and internal self-exclusion checks must fail closed (`503` on unavailability, `403` on exclusion). Never log raw PII, passwords, or tokens.
- **Deadlock-free locking:** Always lock `players` (`FOR UPDATE`) **before** `wallets` (`FOR UPDATE`) on wallet mutations and self-exclusion (`ADR-002`).
- **Deterministic time:** Always inject `java.time.Clock` — never call `LocalDate.now()` or `Instant.now()` directly in business logic.
- **Quality gates:** Backend: `./gradlew check` (Spotless, Error Prone, NullAway, ArchUnit, JaCoCo ≥ 85% line / 80% branch on `player`, `wallet`, `compliance`) and `./gradlew pitest` (≥ 80% mutation score). Frontend: `npm run check` (OpenAPI schema drift check, Prettier, ESLint with `--max-warnings=0`, TypeScript `tsc --noEmit`, Vitest with ≥ 80% V8 coverage thresholds, and Vite production build).
