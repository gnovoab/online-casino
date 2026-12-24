# Local stack (containers)

CASINO core (Postgres, backend, built frontend) and slot-engine running on the local Docker daemon until stopped.
`PLAY` credits and synthetic identities only. Agents operate it; the owner only opens the URL.

**URL: https://127.0.0.1:14280** (plain `http` redirects there). The certificate is self-signed, so
the browser warns once: choose Advanced, then proceed. Do **not** add the certificate to a system
or browser trust store. Register your own login on the site: there are no seeded accounts.

**After pulling changes under `casino/localstack/`, run `redeploy`, not `up` or `recover`:** those
two do not rebuild images, so an existing stack would mix old images with the new compose file.

```bash
./casino/scripts/localstack.sh up        # start (builds images only if missing)
./casino/scripts/localstack.sh redeploy  # rebuild from this checkout and recreate containers
./casino/scripts/localstack.sh recover   # remove and recreate containers (data kept)
./casino/scripts/localstack.sh stop      # stop; stays stopped until `up`
./casino/scripts/localstack.sh rotate-keys  # new game service keys and game DB passwords
./casino/scripts/localstack.sh status
./casino/scripts/localstack.sh logs backend
```

## Design

- Compose project `casino-local`. `net` owns the network namespace and the only published port
  (`127.0.0.1:14280`); the others join it and talk over loopback:

| Port | Service | Profile |
| --- | --- | --- |
| 8080 | `web` (published as 14280) | |
| 5432 | `db` (databases `casino`, `slot_engine`) | |
| 18080 | `backend` | `preview,local-wallet` |
| 18083 | `slot` | `test` |

- `preview` keeps its startup checks. `local-wallet` (backend code, not part of this directory) lets
  slot-engine call `/v1/internal/**`; **without that profile in the build, spins fail**. nginx
  never routes `/v1/internal/`.
- `secrets` (casino DB password, identity pepper) is never rotated. Service keys and slot DB
  passwords are in `slot_secrets` and `wallet_public`; `rotate-keys` replaces them.
- Play slots at https://127.0.0.1:14280/games/slots/classic-3reel.
- Volumes `casino-local_pgdata` and `casino-local_secrets` survive `stop`, `redeploy` and `recover`.
  Secrets are generated on first start and never leave the volume. To discard all data (destroys
  every account), stop the stack and remove both volumes together. If a secret is missing while
  the database exists, start fails rather than generating a new one.
- Postgres requires the password on every TCP connection. The socket inside `db` is trusted, so
  anyone who can `docker exec` there has full access.
- No bind mounts; build contexts are sent to the daemon.

## Known limits

- JWT keys are ephemeral (a `preview` rule): a backend restart invalidates access tokens.
- TLS is there for the refresh cookie (`Secure`, `__Secure-` prefix): Chromium and WebKit drop it
  over plain HTTP, so a reload signed the player out. The certificate lives in the `tls` volume.
  It lasts 397 days and is replaced by the next `redeploy` or `recover` in its last 30 days; the
  browser then warns again.
- The wallet page on `main` says "coming soon" (UI in online-casino#96 and follow-ups). Balance and
  deposit work through the API only.
- Self-exclusion matches on name, date of birth and postcode, so it covers every account with the
  same identity. That is intended.
- All requests reach the backend from 127.0.0.1, so per-IP rate limits are shared (5 registrations
  and 5 logins per minute).
- Football routes are not part of this stack and their pages will show errors. The lobby still
  lists the slot game as coming soon, so use the direct address above.
- The backend log shows a Spring-generated default password (existing app behaviour).
- Restart after a VM or Mac reboot is not verified; run `up` if the URL does not answer.

## Adding football, sportsbook and Kafka

New services join the same namespace (`network_mode: "service:net"`) on their own ports, with their
own database, roles and key volume, and nginx routes in `nginx.conf`.
