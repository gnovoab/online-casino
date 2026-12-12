# Backend API Flow Diagrams (`docs/`)

This folder holds one flow/sequence diagram per REST API endpoint, maintained by the Backend Developer alongside each implemented slice.

## Conventions

- One Markdown file per endpoint under `docs/flows/`, named `<domain>-<action>.md` (for example, `auth-register.md`, `wallet-deposit.md`).
- Use **Mermaid** (`sequenceDiagram` or `flowchart`) so diagrams render natively in GitHub, IntelliJ, and VS Code.
- Every diagram must show:
  1. Entry point (`Controller` + validation + security filter)
  2. Service & transaction boundary (`@Transactional`)
  3. External calls (e.g., GAMSTOP compliance adapter — must be outside `@Transactional`)
  4. DB lock order (`players` → `wallets` via `SELECT ... FOR UPDATE`) and idempotency checks where applicable
  5. Happy path and key error paths (`400`, `401`, `403`, `409`, `423`, `429`, `503`)

## Template

```markdown
# <METHOD> <PATH>

- **Spec:** `../../specs/<spec>.md`
- **OpenAPI:** `../../openapi-phase-1.yaml`

## Flow

```mermaid
sequenceDiagram
    actor Client
    participant Controller
    participant Service
    participant DB

    Client->>Controller: <METHOD> <PATH>
    Controller->>Service: handle(request)
    Service->>DB: query / update
    DB-->>Service: result
    Service-->>Controller: response
    Controller-->>Client: 200 OK
```

## Notes
- **Transaction boundary:** ...
- **Lock order:** ...
- **Idempotency:** ...
```

## Phase 1 Endpoint Index

Status verified against `origin/feature/identity-hash-lock-login-check` (Auth endpoints implemented in `AuthController`, `RegistrationService`, `AuthService`) and `origin/main` (`21a40d8`, walking skeleton).

| Endpoint | Flow Diagram | Status |
| --- | --- | --- |
| `GET /v1/lobby/games` | [`flows/lobby-games.md`](flows/lobby-games.md) | Planned |
| `POST /v1/auth/register` | [`flows/auth-register.md`](flows/auth-register.md) | Implemented |
| `POST /v1/auth/login` | [`flows/auth-login.md`](flows/auth-login.md) | Implemented |
| `POST /v1/auth/refresh` | [`flows/auth-refresh.md`](flows/auth-refresh.md) | Implemented |
| `POST /v1/auth/logout` | [`flows/auth-logout.md`](flows/auth-logout.md) | Implemented |
| `GET /v1/players/me` | [`flows/players-me.md`](flows/players-me.md) | Planned |
| `POST /v1/players/me/self-exclusions` | [`flows/players-self-exclusion.md`](flows/players-self-exclusion.md) | Planned |
| `GET /v1/wallets/me` | [`flows/wallets-me.md`](flows/wallets-me.md) | Planned |
| `POST /v1/wallets/me/deposits` | [`flows/wallets-deposit.md`](flows/wallets-deposit.md) | Planned |
| `POST /v1/wallets/me/withdrawals` | [`flows/wallets-withdrawal.md`](flows/wallets-withdrawal.md) | Planned |
| `GET /v1/wallets/me/transactions` | [`flows/wallets-transactions.md`](flows/wallets-transactions.md) | Planned |
