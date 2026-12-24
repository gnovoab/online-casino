# Local stack (containers)

CASINO core (Postgres, backend, built frontend) running on the local Docker daemon until stopped.
`PLAY` credits and synthetic identities only. Agents operate it; the owner only opens the URL.

**URL: http://127.0.0.1:14280** (`localhost:14280` redirects there). Register your own login on the
site: there are no seeded accounts.

```bash
./casino/scripts/localstack.sh up        # start (builds images only if missing)
./casino/scripts/localstack.sh redeploy  # rebuild from this checkout and recreate containers
./casino/scripts/localstack.sh recover   # remove and recreate containers (data kept)
./casino/scripts/localstack.sh stop      # stop; stays stopped until `up`
./casino/scripts/localstack.sh status
./casino/scripts/localstack.sh logs backend
```

## Design

- Compose project `casino-local`. `net` owns the network namespace and the only published port
  (`127.0.0.1:14280`); `db`, `backend` and `web` join it and talk over loopback.
- The backend runs the unchanged `preview` profile, so all of its startup checks apply.
- Volumes `casino-local_pgdata` and `casino-local_secrets` survive `stop`, `redeploy` and `recover`.
  Secrets are generated on first start and never leave the volume. To discard all data (destroys
  every account), stop the stack and remove both volumes together. If a secret is missing while
  the database exists, start fails rather than generating a new one.
- Postgres requires the password on every TCP connection. The socket inside `db` is trusted, so
  anyone who can `docker exec` there has full access.
- No bind mounts; build contexts are sent to the daemon.

## Known limits

- JWT keys are ephemeral (a `preview` rule): a backend restart invalidates access tokens.
- **A page reload signs you out in Chrome and Safari** (tested with Chromium and WebKit engines);
  Firefox keeps the session. The refresh cookie is `Secure` with a `__Secure-` prefix and this stack
  is plain HTTP on loopback. Navigating inside the app keeps you signed in (access token in memory,
  15 minutes). Cookie rules are deliberately unchanged; fixing this needs TLS on loopback.
- The wallet page on `main` says "coming soon" (UI in online-casino#96 and follow-ups). Balance and
  deposit work through the API only.
- Self-exclusion matches on name, date of birth and postcode, so it covers every account with the
  same identity. That is intended.
- All requests reach the backend from 127.0.0.1, so per-IP rate limits are shared (5 registrations
  and 5 logins per minute).
- Slot and football routes are not part of this stack and their pages will show errors.
- The backend log shows a Spring-generated default password (existing app behaviour).
- Restart after a VM or Mac reboot is not verified; run `up` if the URL does not answer.

## Adding slot engine, football, sportsbook and Kafka

New services join the same namespace (`network_mode: "service:net"`) on their own ports, with nginx
routes added to `nginx.conf`. **Open decision first:** `preview` disables `/v1/internal/**`, so no
game service can call the wallet under this profile. That needs a reviewed backend change (a local
profile that enables internal services with locally generated service keys), not a config override.
