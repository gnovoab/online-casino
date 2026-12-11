# Application Concept Brief — `online-casino`

**Status:** Validated (Discovery Complete)  
**Author Role:** Idea Validator (`agents/idea-validator.md`)  
**Date:** 2026-12-11  
**Next Handoff:** Business Analyst (`agents/business-analyst.md`) for ODD phase plan & Phase 1 SDD requirements

---

## 1. Problem & Goal

Build **`online-casino`**, a **for-fun, play-money** multi-project online casino and virtual sports platform.

- **Primary learning goal:** Practice and master end-to-end **agentic software development** across multiple cooperating services (discovery → BA/ODD/SDD → architecture → API design → backend/frontend implementation → QA → security review).
- **Product goal:** Provide a realistic, modular iGaming platform where players register, manage a simulated play-money wallet (deposits and withdrawals with no real bank/payment integration), play casino games (slots, table/card games), and place play-money bets on simulated virtual sports.

---

## 2. Target User & Context

- **Users:** Players using a web browser for entertainment (play-money only).
- **Scale & Environment:** Portfolio / learning multi-project platform designed with production-grade engineering practices (clean boundaries, ledger integrity, OpenAPI 3.1, automated tests, quality gates) without real-money regulatory overhead.

---

## 3. Umbrella Project & Folder Structure

All sub-projects live under `projects/online-casino/`:

```text
projects/online-casino/
├── concept-brief.md              # This validated concept brief
├── casino/                       # Core platform: Player, Wallet, Lobby (backend + web UI)
├── casino-games/
│   ├── slot-engine/              # Multi-variant slot backend engine + Phaser/PixiJS UIs
│   ├── hi-low/                   # Higher/Lower next-card game
│   ├── roulette/                 # Roulette game
│   └── blackjack/                # Blackjack game
└── virtual-sports/
    ├── football/                 # Virtual football match simulator + betting
    ├── basketball/               # Virtual basketball match simulator + betting
    ├── tennis/                   # Virtual tennis match simulator + betting
    └── baseball/                 # Virtual baseball match simulator + betting
```

---

## 4. End-to-End User Journeys

1. **Onboarding & Access (`casino`):** Player registers an account, logs in, and lands in the Casino Lobby.
2. **Wallet Management (`casino`):** Player views their play-money balance and transaction history, performs simulated **deposits** (topping up play-money) and simulated **withdrawals** (deducting play-money). No real payment rails or bank attachments.
3. **Playing Casino Games (`casino-games/*`):** Player selects a game from the Lobby (e.g., Hi-Lo, a Slot variant, Roulette, Blackjack). The game debits the wager from the Wallet, resolves the round on the backend, and credits any winnings back to the Wallet.
4. **Virtual Sports Betting (`virtual-sports/*`):** Player opens a virtual sport (Football, Basketball, Tennis, Baseball), views upcoming/live simulated matches and odds, places play-money bets via the Wallet, watches the simulation, and receives automated payouts on settlement.

---

## 5. Feasibility, Constraints & Non-Negotiables

- **No real money:** Strictly play-money. No payment processors, no bank accounts, no KYC/gambling license scope.
- **Ledger integrity (even for play-money):** Wallet balances must never go negative on withdrawals or wagers; every balance change must be recorded as an immutable transaction/ledger entry with idempotency support so game engines cannot double-debit or double-credit.
- **Server-authoritative game outcomes:** All RNG, card draws, reel spins, and match simulations execute on the **backend** — never trusted from the browser UI.
- **Workspace Backend Standards:** Backend services use **Java 21 (`--release 21`), Spring Boot 4.2.0, Gradle 9.9.3 (`./gradlew`)**, base package `com.gnovoab.casino.*`, OpenAPI 3.1, and full `./gradlew check` + Pitest quality gates per root [`AGENTS.md`](../../AGENTS.md).
- **Frontend Stack:** **TypeScript + React** for the Casino Site/Lobby, with **Phaser or PixiJS** for rich canvas-based game UIs (slots, roulette, card tables, match visualizers).

---

## 6. Key Decisions & Trade-Offs

| Decision | Choice | Rationale |
| --- | --- | --- |
| Project layout | Single umbrella `projects/online-casino/` with `casino/`, `casino-games/`, `virtual-sports/` | Keeps all sub-projects organized together while preserving clear service boundaries. |
| Backend stack | Java 21 / Spring Boot 4.2.0 / Gradle | Aligns 100% with workspace `AGENTS.md` quality gates, resilience, and observability skills. |
| Frontend stack | TypeScript / React + Phaser or PixiJS | React for lobby/account/wallet UI; Phaser/PixiJS for animated game canvases. |
| Virtual sports wallet | Connected to the shared play-money Wallet | Creates a unified player experience and exercises cross-service betting/settlement flows. |
| Phase 1 scope | Core Platform only (`casino`: Player + Wallet + Lobby) | Establishes auth, player identity, wallet ledger, and the web shell cleanly before adding games. |

---

## 7. High-Level ODD Phase Roadmap

Each phase delivers a measurable, verifiable outcome:

- **Phase 1 — Core Platform (`casino`):** A player can register, log in, view their Lobby, deposit/withdraw play-money, and inspect their transaction history with accurate ledger balances.
- **Phase 2 — First Game Vertical Slice (`casino-games/hi-low`):** A player can launch Hi-Lo from the Lobby, place a play-money wager, guess higher/lower, and see real-time Wallet debit/credit settlement. *(Proves the Wallet ↔ Game Engine contract.)*
- **Phase 3 — Slot Engine & First Slot UI (`casino-games/slot-engine`):** A reusable backend slot engine supporting configurable slot variants (paylines, symbols, RTP/paytables) connected to a Phaser/PixiJS slot client.
- **Phase 4 — Table Games (`casino-games/roulette`, `casino-games/blackjack`):** Classic Roulette and Blackjack services + UIs reusing the established Wallet ↔ Game contract.
- **Phase 5 — Virtual Sports (`virtual-sports/*`):** Independent simulator services for Football, Basketball, Tennis, and Baseball with odds generation, play-money bet placement, match simulation, and settlement.

---

## 8. Risks, Edge Cases & Open Questions

- **Concurrency & double-spend:** Rapid clicks on withdraw/bet must be protected by optimistic/pessimistic locking and idempotency keys on Wallet operations.
- **Game ↔ Wallet integration pattern:** Needs an architectural decision in Phase 1/2 — synchronous REST calls (with resilience patterns) vs. event-driven settlement.
- **Authentication across sub-projects:** JWT / session token strategy so `casino-games/*` and `virtual-sports/*` can verify the logged-in player cleanly.
- **Phaser vs. PixiJS:** Pick one as the standard before Phase 3 so game UIs share conventions.
- **Persistence:** Decide database choice for Phase 1 (e.g., PostgreSQL via Docker Compose locally + Testcontainers for integration tests).

---

## 9. Handoff Notes

- **→ Business Analyst (`agents/business-analyst.md`):** Use this brief to write the formal **Phase 1 Requirements Document (PRD)** and **SDD specifications** (Given-When-Then acceptance criteria) for `projects/online-casino/casino/` (Player, Wallet, Lobby).
- **→ Architect (`agents/architect.md`):** Define the Phase 1 system architecture, database/ledger model, auth mechanism, and the future Wallet ↔ Game integration contract.
- **→ API Designer (`agents/api-designer.md`):** Design the contract-first OpenAPI 3.1 spec for Player and Wallet endpoints once Phase 1 requirements are signed off.
