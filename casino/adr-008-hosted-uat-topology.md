# ADR-008: Hosted UAT Topology, Trust Boundaries, Client-IP Contract, Expand/Contract Rule, Expiry and Teardown

- **Status:** Proposed (pending Code Owner sign-off). The decisions recorded here were made by the Code Owner on 2026-12-21 (sources in §9); this ADR records them, it does not make new ones. Three items are **OPEN** and undecided; they are listed in §11 for the Code Owner. Items marked "design revision 2 input" come from the DevOps / CI-CD design revision 2 on #240 and its approvals (§9), not from a separate owner decision.
- **Date:** 2026-12-21
- **Author Role:** Software Architect (`agents/02-design/architect.md`), with the DevOps / CI-CD design revision 2 (`agents/03-build/devops-cicd.md`) as input
- **Work Item:** [ai-task-board#279](https://github.com/gnovoab/ai-task-board/issues/279) (design: [#240](https://github.com/gnovoab/ai-task-board/issues/240))
- **Supersedes / Extends:** Extends `ADR-005` in [`architecture-phase-1.md`](architecture-phase-1.md) (same-site cookie constraint, Slice 1.4 edge controls). Supersedes nothing.
- **Scope:** Hosted UAT only (free-tier Render + Neon, synthetic data, play money, single instance, owner-invited testers). Not a production architecture.

Evidence labels follow `docs/metrics.md` in the framework repository: **Verified** (checked in this repository or by a test), **Proxy** (indirect evidence, or design not yet built), **Unavailable** (cannot be known until Render/Neon exist or a hosted probe runs). Statements about Render or Neon behaviour are Proxy or Unavailable until the first hosted deploy.

---

## 1. Context and Problem

UAT needs the casino frontend and backend on public free-tier hosting for a short, owner-controlled window, built from the same artefacts that passed CI. Four forces shape the topology:

1. **Same-site cookies (ADR-005).** The refresh cookie `__Secure-casino_rt` is host-only and `SameSite=Strict`. Frontend and API must be same-origin or share one registrable domain. `onrender.com` is on the Public Suffix List, so two `*.onrender.com` services are different sites; a cross-service setup breaks refresh and logout. (Proxy: taken from the public list at <https://publicsuffix.org/list/public_suffix_list.dat>, not checked in this repository.)
2. **Same artefact.** The promoted frontend must be the tested artefact, by digest (not waivable, #240). The UAT marker (`casino-environment=uat`) and the security headers must therefore be added at run time, not by a rebuild.
3. **Edge controls (ADR-005 Slice 1.4).** CSP without `unsafe-inline`/`unsafe-eval`, HSTS, COOP and the other headers in #269 must be set at the edge, once.
4. **Client IP.** `RateLimitFilter` keys per-IP limits on `request.getRemoteAddr()` after Tomcat RemoteIp resolution. Any proxy between the browser and the backend changes what the backend sees.

## 2. Decision

**Topology (a):** two Render web services, each running one container image from GHCR, deployed by digest.

- **Frontend service:** an nginx container (base image pinned by digest, owner decision; the node build stage is digest-pinned too, design revision 2 input) serves the built SPA and proxies `/v1/` only, same-origin, to the backend's public HTTPS URL. nginx sets every security header from one shared snippet, and rewrites `index.html` once at container start to inject the marker (allowlist `{uat, empty}`, fail closed on any other value or marker count). nginx verifies the backend TLS certificate and host (#269).
- **Backend service:** the Spring Boot image running the `uat` profile (`SPRING_PROFILES_ACTIVE=uat`, `UatStartupValidator`).
- **Database:** one Neon project (direct endpoint, not the pooler).
- **Region:** Frankfurt for Render and Neon if the free tier offers it; otherwise reported to the owner. (Unavailable until the accounts exist.)
- **Backend direct URL:** the backend's own `*.onrender.com` URL stays publicly reachable. This is an owner-accepted risk (#244), compensated by auth, rate limits, CORS pinned to the frontend origin and synthetic data only.

```mermaid
flowchart LR
  B[Browser] -->|HTTPS| RE1[Render edge]
  RE1 --> N[nginx frontend container]
  N -->|"/v1/ only, TLS verified"| RE2[Render edge]
  RE2 --> J[Spring Boot backend, uat profile]
  T[Direct caller: smoke, Product QA, anyone] -->|HTTPS| RE2
  J --> DB[(Neon, direct endpoint)]
```

## 3. Alternatives Considered

| Option | Why rejected |
| --- | --- |
| **(b) Render static site** with a rewrite of `/v1/*` to the backend | Built from source by Render, so the served artefact is not the tested digest; the marker needs a rebuild. Rewrite to an external URL with cookie pass-through, and header control, were unverified on Render. No fail-closed start check is possible. |
| **(c) Backend serves the SPA, or a backend edge filter sets headers and marker** | Couples the two release units: every frontend change rebuilds the backend image, and edge concerns move into application code on UAT-owned paths. The owner chose no backend change for UAT edge work. |
| **(d) One Render service running nginx and the JVM** | Two processes in one container need a supervisor and share one free-tier instance; one failure domain; one digest for two artefacts, so a frontend-only rollback is impossible; health checks cover only one process. |

(a) is the smallest option that keeps same-origin cookies, same-digest promotion and one place for edge controls.

## 4. Trust Boundaries and the Client-IP Contract

This section records owner decision **B** (2026-12-21) and is **superseded by the edge hop (A) when [#277](https://github.com/gnovoab/ai-task-board/issues/277) lands**.

### 4.1 The two paths

- **Direct path:** client → Render edge → backend.
- **Frontend path:** client → Render edge → nginx → backend public URL → Render edge → backend.

### 4.2 What the backend trusts (Verified in `application.yml`)

- `server.forward-headers-strategy: native`, so Tomcat `RemoteIpValve` resolves the client address.
- `server.tomcat.remoteip.internal-proxies` is the RFC 1918 ranges only (`10/8`, `172.16/12`, `192.168/16`). Forwarding headers are trusted only when the immediate peer matches. `RateLimitFilter` never reads `X-Forwarded-For` itself.
- **Rule:** this regex is not widened without a Security Reviewer sign-off and an owner decision.

### 4.3 What each path resolves to

| Path | Client IP seen by the backend | Label |
| --- | --- | --- |
| Direct | The real caller IP, if the Render edge peer is inside `internal-proxies` | Proxy until probe P1/P2 |
| Frontend | nginx's Render egress IP, for every browser user | Proxy until probe P3/P4 |

- nginx sends **no** client `X-Forwarded-For` and no `X-Real-IP`: it clears both and creates neither. The Render edge in front of the backend therefore sees only nginx egress.
- Render egress IPs may be shared beyond our nginx (other Render tenants). Traffic from them shares the same bucket. (Unavailable.)
- **Consequence:** on the frontend path the per-IP limits are in effect **global per route** for all testers. Account and player limits are identity-keyed and identical on both paths.

### 4.4 Pinned UAT limit values

| Route / key | UAT limit (per 60 s window) | Keyed by |
| --- | --- | --- |
| `POST /v1/auth/login` | 5 | IP |
| `POST /v1/auth/login` | 5 | account |
| `POST /v1/auth/register` | 5 | IP |
| `POST /v1/auth/refresh` | **60** (default 20, `application.yml`) | IP |
| `POST /v1/auth/logout` | **60** (default 20, `application.yml`) | IP |
| Wallet deposits/withdrawals | 30 | player |
| `POST /v1/players/me/self-exclusions` | 5 | player |

Only refresh and logout are raised, in `application-uat.yml` (owner decision 2026-12-21, §9); login, register and the per-account limit are unchanged. `AC-NFR-1` lists no refresh or logout limit, so 20 is the `application.yml` default, not a spec value. The config change is the separate PR tracked by [#282](https://github.com/gnovoab/ai-task-board/issues/282); at this ADR's base commit (`21c424f`) `application-uat.yml` still inherits 20 from `application.yml`. The per-IP JWKS limit (`GET /.well-known/jwks.json`, 120 per minute, `RateLimitFilter.JWKS_LIMIT_PER_MINUTE`) is unchanged and is not on the nginx `/v1/` path, so it is reached on the direct path only. The smoke job asserts that `RateLimit-Limit` on each limited route equals this table. Until #281 lands, per-IP values are never raised through environment settings (a process rule, not enforced today). `casino.rate-limit.enabled` must be true (validator enforcement is #281).

### 4.5 Client-IP probe: pass conditions written before the first hosted deploy

Run at the first hosted deploy, from two networks (owner home connection and owner phone), using `POST /v1/auth/refresh` with **no cookie** (the per-IP limit is check step 1 of ADR-005, so no session is touched) and reading `RateLimit-Remaining`. Keep the frontend-path calls few, since they draw on the shared bucket.

| Probe | Pass condition | On failure |
| --- | --- | --- |
| **P1** direct URL, two networks | Separate buckets (each `Remaining` falls independently) | One shared bucket means the premise of B is false: **STOP**, back to the owner |
| **P2** direct URL, forged `X-Forwarded-For` | No new bucket per forged value | **High** limiter bypass: UAT must not open (source: Security Reviewer B verdict, probe C2, §9) |
| **P3** frontend path, two networks | One shared bucket, as modelled | **OPEN** (§11, item 1): separate buckets are not decided here; report to the owner |
| **P4** frontend path, forged `X-Forwarded-For` | No new bucket per forged value | **High** limiter bypass: UAT must not open (source: Security Reviewer B verdict, probe C2, §9) |

The P2/P4 stop rule is the Security Reviewer's severity and recommendation in the B verdict ([comment 7922149608](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922149608)); it is not presented as an owner pin.

### 4.6 What (A) will add (#277, mandatory before any public exposure)

nginx sets `X-Casino-Client-Ip` and a shared-secret `X-Casino-Edge`; a uat-only backend filter ordered **before** `RateLimitFilter` trusts the client IP only when the secret matches. Mandatory triggers: the URL is published or listed, or the banner/noindex/robots is removed; real personal data or a real-money flow; any non-UAT environment; more than one instance; testers outside the owner-invited group (public exposure = any user who is not a named UAT tester, or any non-synthetic data). No client-IP backend change is made under B.

## 5. Edge Controls (ADR-005 Slice 1.4)

nginx is the edge for the frontend path. One headers snippet is included on every location with `always`; backend duplicates are hidden with `proxy_hide_header`, except `Cache-Control` on `/v1/`, which passes through. Header set and acceptance criteria are in #269 (CSP with `connect-src 'self'`, `object-src 'none'`, `base-uri 'none'`, `frame-ancestors 'none'`, `form-action 'self'`; HSTS; `Cross-Origin-Opener-Policy: same-origin`; nosniff; Referrer-Policy; Permissions-Policy; `X-Robots-Tag: noindex`). The backend's own headers cover the direct path. The served `index.html` is the one controlled difference from the attested image (Proxy).

## 6. Promotion, Attestation, Ledger and Rollback

- **Build once, promote by digest:** `uat-release` (main only) builds both images, pushes to public GHCR by digest, scans the digest and publishes a build-provenance attestation (public attestation record accepted by the owner). Deploy and rollback verify the attestation before use (#240 Sec-H3).
- **Deploy ledger:** a manifest published as a prerelease asset plus GitHub Deployment records are the durable audit trail. The rollback target is the last deploy whose smoke passed; rollback runs in the reverse of the deploy order.
- **Backend digest proof:** the owner reads the digest on the Render dashboard after each deploy. No backend change. (Proxy.)
- **Failed smoke:** rollback runs **only after owner approval**; nothing rolls back automatically.
- **Expand/contract rule (Flyway):** while release N-1 is the rollback target, migrations are additive only: new columns nullable or with a default; drops, renames and new `NOT NULL` constraints wait for a later release. `ignoreMigrationPatterns("*:future")` is pinned explicitly (#278) so N-1 can start on a schema that has newer migrations.
- **Rollback limit (PROVISIONAL, §11 item 3):** a rollback never reverts the schema. If N-1 cannot run against the current schema, rollback is not available and the owner decides. This wording is derived from the expand/contract rule, not an explicit owner decision; the owner confirms it at sign-off.

## 7. Environments, Approvals, Expiry and Teardown

### 7.1 Guarded jobs and who approves

Five `workflow_dispatch` jobs: `uat-release`, `uat-deploy`, `uat-smoke`, `uat-rollback`, `uat-seed-reset`. Hosted operations run only through these jobs (agents hold no Render or Neon key).

- Protected GitHub environments `uat` (deploy, rollback) and `uat-data` (seed/reset): the owner is the required reviewer, admin bypass off, `main` only, and prevent-self-review on once the separate agent dispatch identity exists (#276). Smoke runs outside the protected environments. Whether `uat-release` runs inside a protected environment is **not stated by any decision** and is **OPEN** (§11, item 2); this ADR does not imply that it runs unapproved.
- One shared concurrency group across deploy, rollback and seed/reset, with cancel-in-progress off (design revision 2 input).
- **Agents may dispatch; agents never approve.** The agent identity (#276) gets only Actions read/write and Contents read: it cannot change variables, secrets or environment protection (permissions: design revision 2 input; identity: owner decision, #276).

### 7.2 Expiry and kill switch

- `UAT_EXPIRES_ON` gate: guarded jobs fail closed after the expiry date. The window is 14 days, renewable by the owner in writing, with a backstop of 2027-01-31 (owner decisions: #249 [comment 7895867908](https://github.com/gnovoab/ai-task-board/issues/249#issuecomment-7895867908) and #244; carried into design revision 2).
- `UAT_ENABLED` kill switch: `false` stops every guarded job. Incident response (suspend the services) stays with the owner (#244).

### 7.3 Teardown (owner)

Delete the two Render services and the Neon project; delete the `uat` and `uat-data` environments and their secrets; set `UAT_ENABLED=false`; keep or delete the GHCR packages. The `uat` profile and `UatStartupValidator` stay in the code and are inert unless the profile is activated. The evidenced checklist is #244.

## 8. Consequences

**Positive:** same-origin cookies work as in ADR-005; the deployed bytes are the attested, scanned digests; edge controls live in one file; every deploy, rollback and seed/reset needs the owner's approval (the exceptions are `uat-smoke`, which runs outside the protected environments, and `uat-release`, whose environment is OPEN, §11 item 2); expiry and teardown are explicit.

**Negative, recorded debts:**

- No per-client limiting on the frontend path: one client can exhaust the login, register, refresh or logout bucket for every tester (owner-accepted R-UAT-RL1, #244; fixed by #277).
- `AC-NFR-1` per-IP limits are **not met** for browser traffic. (Evidence: Unavailable by design. Cite the accepted risk; it is not a pass.)
- UAT refresh and logout limits (60) differ from the default 20 in `application.yml` (`AC-NFR-1` sets no refresh or logout limit).
- Client IP in backend logs is nginx's egress IP on the frontend path.
- `UatStartupValidator` does not yet require rate limiting to be enabled or cap per-IP values (#281).
- The backend public URL is reachable without nginx (owner-accepted risk, #244); the direct path relies on the backend's own headers, CORS and auth.
- Free-tier cold starts and overage suspension make UAT best-effort (#244).

**Evidence status:**

| Claim | Label |
| --- | --- |
| Per-account and per-player limits are identity-keyed on both paths | Verified (code and tests) |
| `internal-proxies` is RFC 1918 only; `forward-headers-strategy: native` | Verified (`application.yml`) |
| Per-IP limits per client on the frontend path | Unavailable by design |
| Client IP the backend sees on each path | Unavailable until probes P1-P4 run |
| Render egress sharing, Render edge peer range, Frankfurt free tier, Neon direct-host format | Unavailable until the accounts exist |
| Served `index.html` differs from the attested image only in the marker | Proxy (container tests) |

**Reversibility:** high. Removing the hosted services and setting `UAT_ENABLED=false` returns the system to the pre-UAT state; the only code left is the inert `uat` profile.

## 9. Links (sources, not decisions)

- Design and decisions: [#240](https://github.com/gnovoab/ai-task-board/issues/240): topology decision [comment 7921733513](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7921733513), decision B [comment 7922063083](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922063083), B verdicts [7922149608](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922149608) and [7922151754](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922151754), design rev 2 reviews [Architect 7922176731](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922176731) and [Security 7922184200](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922184200) (source of the design revision 2 inputs: digest-pinned node stage, shared concurrency group, agent identity permissions), refresh and logout to 60 [comment 7922723411](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922723411)
- Expiry window and backstop: [#249 comment 7895867908](https://github.com/gnovoab/ai-task-board/issues/249#issuecomment-7895867908), [#244](https://github.com/gnovoab/ai-task-board/issues/244)
- UAT refresh/logout config PR: [#282](https://github.com/gnovoab/ai-task-board/issues/282)
- Exposure record and accepted risks: [#244](https://github.com/gnovoab/ai-task-board/issues/244)
- Frontend image (headers, marker): [#269](https://github.com/gnovoab/ai-task-board/issues/269), [#270](https://github.com/gnovoab/ai-task-board/issues/270)
- Agent dispatch identity: [#276](https://github.com/gnovoab/ai-task-board/issues/276); edge hop (A): [#277](https://github.com/gnovoab/ai-task-board/issues/277); Flyway pin: [#278](https://github.com/gnovoab/ai-task-board/issues/278); this ADR: [#279](https://github.com/gnovoab/ai-task-board/issues/279); Low/Info follow-ups: [#280](https://github.com/gnovoab/ai-task-board/issues/280); validator gap: [#281](https://github.com/gnovoab/ai-task-board/issues/281)
- Related ADRs: `ADR-005` in [`architecture-phase-1.md`](architecture-phase-1.md); `AC-NFR-1` in [`specs/cross-cutting-nfr.md`](specs/cross-cutting-nfr.md)

## 10. Supersession

- Supersedes: none.
- Superseded by: none. §4 is superseded by the edge hop design when #277 lands. **#277 must amend this ADR's status or add a successor ADR**; it is not complete until one of the two is merged.

## 11. Open Items for the Code Owner

These items are **OPEN** and undecided. This ADR does not decide them; the Code Owner does, at or before sign-off.

1. **OPEN: probe P3 outcome.** If the frontend path shows separate buckets instead of one shared bucket (§4.5), no rule exists. The owner needs to choose one.
2. **OPEN: `uat-release` environment.** The ADR attaches `uat` to deploy and rollback, `uat-data` to seed/reset, and runs smoke outside both (§7.1). Whether `uat-release` runs inside a protected GitHub environment is unstated by any decision. The owner decides; until then it is not implied that release runs unapproved.
3. **OPEN: rollback-limit wording.** "A rollback never reverts the schema; if N-1 cannot run on the current schema no rollback is possible and the owner decides" (§6) is derived from the expand/contract rule, not an explicit owner decision. It is PROVISIONAL until the owner confirms it at sign-off.
