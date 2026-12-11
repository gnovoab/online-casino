# Phase 1 Requirements & SDD/ODD Plan — `online-casino / casino`

**Role:** Business Analyst (`agents/business-analyst.md`)  
**Source:** [`../concept-brief.md`](../concept-brief.md)  
**Scope:** Phase 1 — Core Casino Platform (`Player`, `Wallet`, `Lobby`)  
**Date:** 2026-12-11  
**Status:** Ready for Architecture & API Design Review

---

## 1. Human-Readable Solution Overview

Phase 1 delivers the foundation of **`online-casino`**: a web-based, play-money casino site where a player can create an account, sign in, manage a virtual wallet, and browse the casino lobby.

- **Player:** Players register with an email, username, and password, sign in securely, and view their profile.
- **Wallet:** Every registered player automatically receives a play-money wallet (starting at `0.00` play credits). Players can perform simulated **deposits** (adding play-money) and simulated **withdrawals** (removing play-money up to their available balance), and review a complete history of their transactions.
- **Lobby:** After signing in, players land in the Casino Lobby, which displays their current balance, quick access to Wallet actions, and a catalog of upcoming games (shown as "Coming Soon" placeholders in Phase 1, ready to be activated in Phases 2–5).

No real money, bank accounts, or payment gateways are involved. Even so, the wallet follows strict ledger rules so balances are always accurate and ready for real-time game wagers in Phase 2.

---

## 2. Phase 1 Outcome (ODD)

> **Target Outcome:** A new user can register, log in, deposit and withdraw play-money with 100% ledger accuracy, view their transaction history, and navigate the Casino Lobby — establishing the authenticated player identity and wallet foundation required by all future game and virtual-sport services.

### Measurable Success Criteria
- Registration → Login → Deposit → Withdraw → Transaction History flow completes end-to-end with zero balance discrepancies.
- Concurrent or duplicate deposit/withdraw requests never produce negative balances or double-applied transactions.
- All functional requirements pass automated acceptance tests derived from the Given-When-Then scenarios below.

---

## 3. Personas & Actors

| Actor | Description |
| --- | --- |
| **Guest** | Unauthenticated visitor who can register a new account or log in. |
| **Player** | Authenticated user who can access the Lobby, view their profile, manage their play-money Wallet, and inspect transaction history. |

---

## 4. Functional Requirements & SDD Specifications (Single Source of Truth)

Detailed functional requirements, business rules, and Given-When-Then acceptance criteria live in dedicated per-capability specs under `specs/` (eliminating doc drift):

| Capability | Specification File | Key ACs |
| --- | --- | --- |
| Player Registration (18+, Self-Exclusion, GAMSTOP) | [`specs/player-registration.md`](specs/player-registration.md) | `AC-REG-1` – `AC-REG-9` |
| Player Login, Lockout, Refresh & Logout | [`specs/player-login.md`](specs/player-login.md) | `AC-LOG-1` – `AC-LOG-9` |
| Site, Public Lobby & 3-State Access Matrix | [`specs/site-and-lobby.md`](specs/site-and-lobby.md) | `AC-SITE-1` – `AC-SITE-5` |
| Self-Exclusion Management | [`specs/self-exclusion.md`](specs/self-exclusion.md) | `AC-SE-1` – `AC-SE-8` |
| Play-Money Wallet (Balance, Deposit, Withdraw, History) | [`specs/wallet.md`](specs/wallet.md) | `AC-WAL-1` – `AC-WAL-9` |
| Cross-Cutting NFRs (Rate Limiting) | [`specs/cross-cutting-nfr.md`](specs/cross-cutting-nfr.md) | `AC-NFR-1` |

---

## 5. Business Rules

1. **Currency & Precision:** Play-money amounts use fixed 2-decimal precision (never floating-point rounding drift).
2. **Deposit Limits:** Single deposit must be `>= 1.00` and `<= 10,000.00` (configurable).
3. **Withdrawal Limits:** Single withdrawal must be `>= 1.00` and `<= available balance`.
4. **Immutable Ledger:** Ledger entries are append-only; balances are always consistent with the sum of ledger entries.
5. **No Real Money:** UI and API copy must clearly indicate play-money / for-fun credits.

---

## 6. Non-Functional Requirements (NFRs)

- **Security:** Passwords must be securely hashed (never stored or logged in plaintext). Auth tokens must be signed and expire appropriately. No PII or credentials in logs.
- **Data Integrity:** Wallet mutations must be atomic and concurrency-safe.
- **API & Documentation:** All backend endpoints documented via OpenAPI 3.1 (Swagger under `dev` profile).
- **Observability:** Structured logs, health check endpoint, and basic metrics.
- **Quality Gates:** Backend passes `./gradlew check` (Spotless, Error Prone, NullAway, ArchUnit, unit + integration tests, JaCoCo) and `./gradlew pitest`.

---

## 7. Explicit Out of Scope (Phase 1)

- Playable casino games (`hi-low`, `slot-engine`, `roulette`, `blackjack`) — Phases 2–4.
- Virtual sports simulators (`football`, `basketball`, `tennis`, `baseball`) — Phase 5.
- Real-money payment gateways, KYC, responsible-gambling self-exclusion, or multi-currency FX.
- Password reset emails / social OAuth login (can be added later).

---

## 8. Incremental SDD Development Plan (Phase 1 Slices)

| Slice | Deliverable | Primary Roles | Definition of Done |
| --- | --- | --- | --- |
| **1.1 — Architecture & API Contract** | System design, ledger/auth ADRs, and OpenAPI 3.1 spec for Player & Wallet | Architect, API Designer, Security Reviewer | ADRs approved; OpenAPI 3.1 contract covers `FR-1` to `FR-5`. |
| **1.2 — Player Service (Auth & Profile)** | Registration, login, JWT/session auth, profile endpoint, wallet auto-provisioning | Backend Developer, QA Engineer | `AC-1.1`–`AC-2.3` passing; `./gradlew check` green. |
| **1.3 — Wallet Service (Deposit, Withdraw, History)** | Atomic ledger, idempotency keys, concurrency safety, paginated history | Backend Developer, QA Engineer, Security Reviewer | `AC-3.1`–`AC-5.2` passing (including concurrency test); `./gradlew check` + `pitest` green. |
| **1.4 — Casino Web UI (Auth, Wallet, Lobby)** | React/TypeScript UI for Register, Login, Lobby, Deposit/Withdraw, History | Frontend Developer, QA Engineer | `AC-6.1`–`AC-6.2` passing end-to-end against backend. |

---

## 9. Handoff Checklist

- **→ Architect (`agents/architect.md`):** Design the `projects/online-casino/casino/` backend architecture (service structure, PostgreSQL ledger schema & locking strategy, auth token strategy, and future Wallet ↔ Game contract).
- **→ API Designer (`agents/api-designer.md`):** Produce the contract-first OpenAPI 3.1 specification for Player and Wallet endpoints based on `FR-1`–`FR-5`.
- **→ QA Engineer (`agents/qa-engineer.md`):** Map `AC-1.1`–`AC-6.2` directly to automated unit, slice, integration, and concurrency tests.
