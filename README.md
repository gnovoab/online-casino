# Online Casino (`projects/online-casino`)

A **for-fun, play-money** multi-project online casino and virtual sports platform designed to practice end-to-end **agentic software development** (Idea Validation → Business Analysis → Architecture → API Design → Security Review → QA → Implementation).

> **Play-Money Only:** All balances use `PLAY` credits with no real money, bank accounts, or payment gateways.

---

## Project Structure

```text
projects/online-casino/
├── AGENTS.md                 # Project-level agent instructions
├── README.md                 # This file
├── concept-brief.md          # Validated product concept & ODD phase roadmap
├── casino/                   # Phase 1: Core Platform (Player, Wallet, Lobby)
│   ├── requirements-phase-1.md
│   ├── architecture-phase-1.md
│   ├── openapi-phase-1.yaml
│   ├── test-plan-phase-1.md
│   └── specs/
│       ├── player-registration.md
│       ├── player-login.md
│       ├── site-and-lobby.md
│       ├── self-exclusion.md
│       ├── wallet.md
│       └── cross-cutting-nfr.md
├── casino-games/             # Phases 2–4: hi-low, slot-engine, roulette, blackjack
└── virtual-sports/           # Phase 5: football, basketball, tennis, baseball
```

---

## Tech Stack

- **Backend:** Java 21, Spring Boot 4.2.0, Gradle 9.9.3 (`./gradlew`), PostgreSQL + Flyway, OpenAPI 3.1, Testcontainers, WireMock, ArchUnit, JaCoCo, Pitest.
- **Frontend:** TypeScript + React (Site/Lobby/Wallet), Phaser or PixiJS (canvas game UIs).

---

## Phased Roadmap (ODD)

1. **Phase 1 — Core Platform (`casino`):** Public Lobby, Player Registration (18+, internal self-exclusion, simulated fail-closed GAMSTOP), Login & Session (RS256 JWT + rotating refresh tokens + 5-attempt lockout), Self-Exclusion Management, and Play-Money Wallet (atomic ledger, 24h idempotency, filterable history).
2. **Phase 2 — First Game Vertical Slice (`casino-games/hi-low`):** Proves the Wallet ↔ Game Engine contract end-to-end.
3. **Phase 3 — Slot Engine (`casino-games/slot-engine`):** Configurable multi-variant slot engine + Phaser/PixiJS UI.
4. **Phase 4 — Table Games (`casino-games/roulette`, `casino-games/blackjack`):** Classic table games reusing the Wallet ↔ Game contract.
5. **Phase 5 — Virtual Sports (`virtual-sports/*`):** Football, Basketball, Tennis, and Baseball simulators connected to the shared Wallet.

---

## Development Workflow

Follow the repository root [`AGENTS.md`](../../AGENTS.md):
- Never push directly to `main`; use `feature/<name>`, `fix/<name>`, or `chore/<name>` branches and PRs.
- Run `./gradlew check` and `./gradlew pitest` on backend services before opening a PR.
