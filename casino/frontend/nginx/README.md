# Casino frontend nginx edge (UAT)

Runtime config for the promoted frontend image (`casino/frontend/Dockerfile`). Traceability:
ai-task-board#439, #435; ADR-008 §2 (same-origin topology) and §5 (edge controls); REQ-FB-030
(Football UI entry). One image digest is promoted; all environment-specific values are runtime
variables, and the fail-closed checks run before nginx starts.

## Runtime variables

| Variable                | Required                      | Shape / effect                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| ----------------------- | ----------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `BACKEND_HOST`          | always                        | One `*.onrender.com` host; `/v1/` proxies to it.                                                                                                                                                                                                                                                                                                                                                                                                                        |
| `FOOTBALL_BACKEND_HOST` | `CASINO_ENVIRONMENT=uat` only | One `*.onrender.com` host (Sportsbook). Rendered into `set $football_backend_host`; validated like `BACKEND_HOST`. The image defaults it to empty so a non-UAT/local start still works; in `uat` an empty or malformed value fails closed in `05-casino-guard.sh`. `25-casino-verify.sh` requires exactly one line and rejects empty/malformed values in `uat`. Outside `uat`, an empty value makes the Football routes fail closed with `502` and no upstream request. |
| `CASINO_ALLOWED_ORIGIN` | always                        | Exact `https://` origin for the edge Origin map.                                                                                                                                                                                                                                                                                                                                                                                                                        |
| `CASINO_ENVIRONMENT`    | always (empty or `uat`)       | `uat` rewrites the marker and requires `FOOTBALL_BACKEND_HOST`.                                                                                                                                                                                                                                                                                                                                                                                                         |

`NGINX_ENVSUBST_FILTER` is pinned in the Dockerfile and checked by the guard; it must list exactly
`BACKEND_HOST`, `FOOTBALL_BACKEND_HOST`, `CASINO_ALLOWED_ORIGIN`, `NGINX_LOCAL_RESOLVERS`.

Before deploying a new frontend digest in UAT, set `FOOTBALL_BACKEND_HOST` on
`casino-uat-frontend` (the Sportsbook Render host). A missing value fails closed at container start
and the service will not report healthy.

## Routes

| Path                                                                         | Target                               | Notes                                                                                                                                                                                                                                                                                                                                   |
| ---------------------------------------------------------------------------- | ------------------------------------ | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| any path whose normalized URI contains `;` (or percent-encoded/nested `%3B`) | edge `404`                           | Rejected at server level before location selection so path parameters and `..;` segments cannot reach any upstream.                                                                                                                                                                                                                     |
| `= /v1/matches`                                                              | `FOOTBALL_BACKEND_HOST` (Sportsbook) | Exact match only. Origin gate, TLS verification, Host = football host, `Cookie` cleared, upstream `Set-Cookie` hidden, enumerated forwarding headers cleared (below), 16k body cap, 120s read timeout, backend security headers hidden, `Cache-Control` passes through, no caching. `Authorization` and `Idempotency-Key` pass through. |
| `= /v1/bets`                                                                 | `FOOTBALL_BACKEND_HOST` (Sportsbook) | Same controls as above (POST/GET singles).                                                                                                                                                                                                                                                                                              |
| `^~ /v1/bets/`                                                               | `FOOTBALL_BACKEND_HOST` (Sportsbook) | Same controls; covers `GET /v1/bets/{betId}`.                                                                                                                                                                                                                                                                                           |
| `= /v1/internal`, `^~ /v1/internal/`                                         | edge `404`                           | Explicit deny on the normalized path, independent of `/v1/`.                                                                                                                                                                                                                                                                            |
| `/v1/` (everything else)                                                     | `BACKEND_HOST` (CASINO backend)      | Unchanged. Cookies and upstream `Set-Cookie` stay for casino auth refresh; `Authorization`/`Idempotency-Key` pass through. `/v1/matches/active` and `/v1/matches/{seriesId}/snapshot` (Engine API) are deliberately not Sportsbook routes and fall through here.                                                                        |
| static assets / SPA                                                          | local                                | Unchanged.                                                                                                                                                                                                                                                                                                                              |

### Path parameters

Any request whose normalized `$uri` contains a literal `;`, a percent-encoded semicolon (`%3B`,
`%3b`) or nested percent-encoding of one (`%253B`, ...) is rejected with `404` at server level before
location selection, including `..;` segments. Query strings are not inspected. This closes variants
such as `/v1/internal;foo/...` and `/v1/bets/..;/...` that would otherwise reach `/v1/` or the
Sportsbook prefix; `/v1/internal%2F...` and dot-segment forms normalize to `/v1/internal...` and hit
the internal deny.

### Cleared client headers

Both proxy paths clear: `X-Forwarded-For`, `X-Forwarded-Host`, `X-Forwarded-Proto`,
`X-Forwarded-Port`, `X-Forwarded-Prefix`, `X-Forwarded-Ssl`, `X-Forwarded-Server`,
`X-Forwarded-By`, `X-Forwarded-User`, `X-Real-IP`, `Forwarded`, `By`, `X-Original-URL`,
`X-Original-URI`, `X-Original-Host`, `X-Original-Proto`, `X-Original-For`,
`X-Original-Remote-Addr`. Football routes additionally clear `Cookie` and hide upstream
`Set-Cookie`; the casino `/v1/` path keeps cookies and `Set-Cookie` for auth refresh.
`Authorization`, `Idempotency-Key` and `X-Casino-Client` are not cleared.

### Non-UAT/local behaviour

Outside `uat`, `FOOTBALL_BACKEND_HOST` may be empty so the shared image starts. The Football
locations then return `502` (the server upstream-unavailable response) without contacting any
upstream; `/v1/` continues to proxy to `BACKEND_HOST`. In `uat` the guard rejects a missing or
malformed `FOOTBALL_BACKEND_HOST` at container start.

No CORS headers are added and the CSP is unchanged (`connect-src 'self'` already covers these
same-origin calls).

The `/v1/internal` edge deny covers the frontend path only. The backend's public `*.onrender.com`
URL remains directly reachable without going through nginx and is not blocked by nginx (ADR-008
§2). In UAT, internal services are initially disabled/deny-all
(`casino.security.internal-services.enabled=false` in `application-uat.yml`). Enabling them is a
separate owner-risk-accepted change with the backend's own service-JWT controls; do not rely on
this edge deny for the direct path.
