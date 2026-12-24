# Football Backend API Flow Diagrams (`docs/`)

This folder holds one flow/sequence diagram per REST endpoint from the contract-first
OpenAPI specs, maintained by the Backend Developer alongside each implemented slice. All
endpoints are **Planned** in the WI-FB-004 scaffold; no Slice 1 business handler is
implemented yet.

Contract specs:
- Engine Snapshot API: [`../openapi-engine-snapshot.yaml`](../openapi-engine-snapshot.yaml)
- Sportsbook Player API: [`../openapi-sportsbook-player.yaml`](../openapi-sportsbook-player.yaml)
- Architecture: [`../architecture.md`](../architecture.md)
- Configuration reference: [`../configuration.md`](../configuration.md)
- Configuration binding matrix (property → default → invariant → test): [`config-matrix.md`](config-matrix.md)

## Slice 1 Endpoint Index

| Module | Endpoint | Flow Diagram | Status |
| --- | --- | --- | --- |
| `engine/snapshot` | `GET /v1/matches/active` | [`flows/matches-active.md`](flows/matches-active.md) | Implemented (Slice 1) |
| `engine/snapshot` | `GET /v1/matches/{seriesId}/snapshot` | [`flows/matches-snapshot.md`](flows/matches-snapshot.md) | Implemented (Slice 1) |
| `sportsbook/readmodel` | `GET /v1/matches` | [`flows/matches-list.md`](flows/matches-list.md) | Implemented (Slice 1) |
| `sportsbook/bet` | `POST /v1/bets` | [`flows/bets-place.md`](flows/bets-place.md) | Implemented (Slice 1) |
| `sportsbook/bet` | `GET /v1/bets` | [`flows/bets-list.md`](flows/bets-list.md) | Implemented (Slice 1) |
| `sportsbook/bet` | `GET /v1/bets/{betId}` | [`flows/bets-get.md`](flows/bets-get.md) | Implemented (Slice 1) |

No backoffice control, quarantine-replay, cashout, or external partner HTTP endpoint exists in
Slice 1 (`A4`; no controller for those routes).

## Conventions

- One Markdown file per endpoint under `docs/flows/`, named `<domain>-<action>.md` from the URL
  resource/action (for example `matches-active.md`, `bets-place.md`).
- Use **Mermaid** (`sequenceDiagram` or `flowchart`) so diagrams render natively in GitHub,
  IntelliJ, and VS Code.
- Every diagram must show:
  1. Entry point (`Controller` + validation + security/auth filter/verifier).
  2. Service & transaction boundary (`@Transactional`; read-only transactions for snapshots).
  3. External calls (wallet ADR-006/ADR-007 REST, Engine Snapshot REST, JWKS) — strictly
     outside `@Transactional` and outside Kafka `poll()`.
  4. DB lock order for Sportsbook mutations:
     `matches → market_selections → bets (FOR UPDATE ORDER BY id) → settlement_outbox`, with
     idempotency / lease fencing and `lock_timeout = 5000ms` (`55P03`/`40P01` → `503`).
  5. Happy path and key error paths (RFC 7807 `ProblemDetail`, `no-store`, validated
     `X-Correlation-Id`, W3C trace propagation, no PII/JWT in logs or errors).
- Snapshot endpoints only register `GET` mappings and never write; Sportsbook Player API
  endpoints are deny-by-default and ownership-scoped to the verified JWT `sub`.

## Template

````markdown
# <METHOD> <PATH>

- **Status:** Planned
- **OpenAPI:** `../../openapi-<spec>.yaml`
- **Architecture:** `../../architecture.md`
- **Auth:** <per-consumer reader Service JWT | casino player RS256 JWT>

## Flow

```mermaid
sequenceDiagram
    actor Client
    participant Security as Security / JWT verifier
    participant Controller
    participant Service
    participant DB as PostgreSQL

    Client->>Security: <METHOD> <PATH>
    Security->>Controller: verified principal
    Controller->>Service: handle(request)
    Service->>DB: query / update (lock order)
    DB-->>Service: result
    Service-->>Controller: response (DTO record)
    Controller-->>Client: 200 OK (Cache-Control: no-store)
```

## Notes
- **Transaction boundary:** ...
- **Lock order:** ...
- **Idempotency / external calls:** ...
- **Error paths:** ...
````
