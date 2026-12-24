# Casino frontend nginx edge (UAT)

Runtime config for the promoted frontend image (`casino/frontend/Dockerfile`). Traceability:
ai-task-board#439, #435, #451; ADR-008 §2 (same-origin topology) and §5 (edge controls); REQ-FB-030
(Football UI entry). One image digest is promoted; all environment-specific values are runtime
variables, and the fail-closed checks run before nginx starts.

## Runtime variables

| Variable                | Required                      | Shape / effect                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| ----------------------- | ----------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `BACKEND_HOST`          | always                        | One `*.onrender.com` host; `/v1/` proxies to it.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| `FOOTBALL_BACKEND_HOST` | optional in every environment | Must be empty or exactly `football-uat-sportsbook.onrender.com` (the pinned Football Sportsbook Render host). Empty is allowed in every environment: the Football locations return `502` with edge security headers and no upstream request, while `/v1/`, `/healthz` and the SPA keep working. Any other non-empty value (other onrender hosts or suffixes, malformed host) fails closed at container start in `05-casino-guard.sh` without logging the value; `25-casino-verify.sh` requires exactly one rendered line and allows only the pinned host or empty. |
| `CASINO_ALLOWED_ORIGIN` | always                        | Exact `https://` origin for the edge Origin map.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| `CASINO_ENVIRONMENT`    | always (empty or `uat`)       | `uat` rewrites the marker.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |

`NGINX_ENVSUBST_FILTER` is pinned in the Dockerfile and checked by the guard; it must list exactly
`BACKEND_HOST`, `FOOTBALL_BACKEND_HOST`, `CASINO_ALLOWED_ORIGIN`, `NGINX_LOCAL_RESOLVERS`.

Before deploying a new frontend digest for Football UAT, set `FOOTBALL_BACKEND_HOST` on
`casino-uat-frontend` to the exact pinned host `football-uat-sportsbook.onrender.com`. A
missing/empty value lets the image start but Football routes return `502`; any other non-empty
value fails closed at container start and the service will not report healthy.

## Routes

| Path                                                                         | Target                                           | Notes                                                                                                                                                                                                                                                                                                                                                                                                                      |
| ---------------------------------------------------------------------------- | ------------------------------------------------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| any path whose normalized URI contains `;` (or percent-encoded/nested `%3B`) | edge `404`                                       | Rejected at server level before location selection so path parameters and `..;` segments cannot reach any upstream.                                                                                                                                                                                                                                                                                                        |
| `= /v1/matches`                                                              | `FOOTBALL_BACKEND_HOST` (pinned Sportsbook host) | Exact match only. Empty/non-pinned host returns `502` for this route only with no upstream. Origin gate, TLS verification, Host = pinned Sportsbook host, `Cookie` cleared, upstream `Set-Cookie` hidden, enumerated forwarding headers cleared (below), 16k body cap, 120s read timeout, backend security headers hidden, `Cache-Control` passes through, no caching. `Authorization` and `Idempotency-Key` pass through. |
| `= /v1/bets`                                                                 | `FOOTBALL_BACKEND_HOST` (pinned Sportsbook host) | Same controls as above (POST/GET singles).                                                                                                                                                                                                                                                                                                                                                                                 |
| `^~ /v1/bets/`                                                               | `FOOTBALL_BACKEND_HOST` (pinned Sportsbook host) | Same controls; covers `GET /v1/bets/{betId}`.                                                                                                                                                                                                                                                                                                                                                                              |
| `= /v1/internal`, `^~ /v1/internal/`                                         | edge `404`                                       | Explicit deny on the normalized path, independent of `/v1/`.                                                                                                                                                                                                                                                                                                                                                               |
| `/v1/` (everything else)                                                     | `BACKEND_HOST` (CASINO backend)                  | Unchanged. Cookies and upstream `Set-Cookie` stay for casino auth refresh; `Authorization`/`Idempotency-Key` pass through. `/v1/matches/active` and `/v1/matches/{seriesId}/snapshot` (Engine API) are deliberately not Sportsbook routes and fall through here.                                                                                                                                                           |
| static assets / SPA                                                          | local                                            | Unchanged.                                                                                                                                                                                                                                                                                                                                                                                                                 |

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

### Empty/missing `FOOTBALL_BACKEND_HOST` (every environment)

`FOOTBALL_BACKEND_HOST` may be empty in any environment (including `uat`), so the shared image
starts. The three Football locations then return `502` (the server upstream-unavailable response)
with edge security headers and contact no upstream; `/v1/`, `/healthz` and the SPA are unaffected.
A non-empty value must be exactly `football-uat-sportsbook.onrender.com`; any other hostname is
rejected fail-closed by the startup guard (and by the rendered-config verifier). The edge also
rejects a non-pinned or empty value at request time with `502` for the Football routes only.

No CORS headers are added and the CSP is unchanged (`connect-src 'self'` already covers these
same-origin calls).

The `/v1/internal` edge deny covers the frontend path only. The backend's public `*.onrender.com`
URL remains directly reachable without going through nginx and is not blocked by nginx (ADR-008
§2). In UAT, internal services are initially disabled/deny-all
(`casino.security.internal-services.enabled=false` in `application-uat.yml`). Enabling them is a
separate owner-risk-accepted change with the backend's own service-JWT controls; do not rely on
this edge deny for the direct path.
