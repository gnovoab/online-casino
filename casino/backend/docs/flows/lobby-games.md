# GET /v1/lobby/games

- **Status:** Planned (flow derived from spec & OpenAPI; not yet implemented)
- **Spec:** `../../specs/site-and-lobby.md`
- **OpenAPI:** `../../openapi-phase-1.yaml`

## Flow

```mermaid
sequenceDiagram
    actor Client
    participant Security as SecurityFilterChain
    participant Controller as LobbyController
    participant Service as LobbyService

    Client->>Security: GET /v1/lobby/games?category=...
    Security->>Controller: permitAll() -> listLobbyGames(category)
    alt Invalid category query param
        Controller-->>Client: 400 Bad Request (VALIDATION_ERROR)
    end

    Controller->>Service: listGames(Optional<GameCategory>)
    Service->>Service: Load Phase 1 static catalog & filter by category (if provided)
    Service-->>Controller: GameCatalogResponse (all items COMING_SOON in Phase 1)
    Controller-->>Client: 200 OK
```

## Notes
- **Transaction boundary:** None required in Phase 1 (read-only static game catalog; no database or external calls).
- **Lock order:** Not applicable.
- **Idempotency:** Safe, read-only `GET` endpoint.
