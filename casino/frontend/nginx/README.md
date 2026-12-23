# Casino frontend nginx edge (UAT)

Runtime config for the promoted frontend image (`casino/frontend/Dockerfile`). Traceability:
ai-task-board#439, #435; ADR-008 §2 (same-origin topology) and §5 (edge controls); REQ-FB-030
(Football UI entry). One image digest is promoted; all environment-specific values are runtime
variables, and the fail-closed checks run before nginx starts.

## Runtime variables

| Variable                | Required                      | Shape / effect                                                                                                                                                                                                                                                                                                                                                  |
| ----------------------- | ----------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `BACKEND_HOST`          | always                        | One `*.onrender.com` host; `/v1/` proxies to it.                                                                                                                                                                                                                                                                                                                |
| `FOOTBALL_BACKEND_HOST` | `CASINO_ENVIRONMENT=uat` only | One `*.onrender.com` host (Sportsbook). Rendered into `set $football_backend_host`; validated like `BACKEND_HOST`. The image defaults it to empty so a non-UAT/local start still works; in `uat` an empty or malformed value fails closed in `05-casino-guard.sh`. `25-casino-verify.sh` requires exactly one line and rejects empty/malformed values in `uat`. |
| `CASINO_ALLOWED_ORIGIN` | always                        | Exact `https://` origin for the edge Origin map.                                                                                                                                                                                                                                                                                                                |
| `CASINO_ENVIRONMENT`    | always (empty or `uat`)       | `uat` rewrites the marker and requires `FOOTBALL_BACKEND_HOST`.                                                                                                                                                                                                                                                                                                 |

`NGINX_ENVSUBST_FILTER` is pinned in the Dockerfile and checked by the guard; it must list exactly
`BACKEND_HOST`, `FOOTBALL_BACKEND_HOST`, `CASINO_ALLOWED_ORIGIN`, `NGINX_LOCAL_RESOLVERS`.

Before deploying a new frontend digest in UAT, set `FOOTBALL_BACKEND_HOST` on
`casino-uat-frontend` (the Sportsbook Render host). A missing value fails closed at container start
and the service will not report healthy.

## Routes

| Path                                 | Target                               | Notes                                                                                                                                                                                                                                                           |
| ------------------------------------ | ------------------------------------ | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `= /v1/matches`                      | `FOOTBALL_BACKEND_HOST` (Sportsbook) | Exact match only. Origin gate, TLS verification, Host = football host, `Cookie` cleared, all `X-Forwarded-*` / `X-Real-IP` / `Forwarded` cleared, 16k body cap, 120s read timeout, backend security headers hidden, `Cache-Control` passes through, no caching. |
| `= /v1/bets`                         | `FOOTBALL_BACKEND_HOST` (Sportsbook) | Same controls as above (POST/GET singles).                                                                                                                                                                                                                      |
| `^~ /v1/bets/`                       | `FOOTBALL_BACKEND_HOST` (Sportsbook) | Same controls; covers `GET /v1/bets/{betId}`.                                                                                                                                                                                                                   |
| `= /v1/internal`, `^~ /v1/internal/` | edge `404`                           | Explicit deny on the normalized path, independent of `/v1/`.                                                                                                                                                                                                    |
| `/v1/` (everything else)             | `BACKEND_HOST` (CASINO backend)      | Unchanged. `/v1/matches/active` and `/v1/matches/{seriesId}/snapshot` (Engine API) are deliberately not Sportsbook routes and fall through here.                                                                                                                |
| static assets / SPA                  | local                                | Unchanged.                                                                                                                                                                                                                                                      |

No CORS headers are added and the CSP is unchanged (`connect-src 'self'` already covers these
same-origin calls).

The `/v1/internal` edge deny protects the frontend path only. The backend's public
`*.onrender.com` URL remains directly reachable and is not blocked by nginx (ADR-008 §2); the
backend's own service-JWT authentication protects internal endpoints on the direct path.
