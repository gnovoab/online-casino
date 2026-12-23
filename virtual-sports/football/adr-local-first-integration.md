# ADR: Virtual Football Local-First Delivery & Integration

- **Status:** Proposed — pending Code Owner sign-off. Records the owner decisions of 2026-12-23; creates no new decision, accepts no residual risk, and clears no hold.
- **Date:** 2026-12-23
- **Author Role:** Software Architect (`agents/02-design/architect.md`)
- **Work Item:** Football local-first runtime readiness (`#441`); shared coordination `#451`
- **Sources (pinned):** owner directive 2026-12-23 — `gnovoab/ai-task-board#435` comment `8010195367`; owner approval 2026-12-23 — `#435` comment `8010698923`; reassessment — `#435` comment `8010525322`; Claude CASINO reply — `#451` comment `8010611167`; holds — `#440` comment `8010528749`, `#441` comment `8010528136`.
- **Scope:** Virtual Football (`virtual-sports/football/**`) delivery model and Football-side local runtime expectations only. It does not specify the shared local topology and does not edit `casino/` decisions.

---

## 1. Context

On 2026-12-23 the code owner superseded hosted UAT as the default product-acceptance objective for Virtual Football: the objective is a fully playable, **locally integrated** Football product with verified shared-wallet integrity (`#435` comment `8010195367`). The owner approved a concise local-first integration ADR where necessary, reconciliation of ADR-007 against existing approved decisions and implementation evidence without inferring new acceptance of unresolved risks, and keeping existing PRs/requirements open until the owner agrees final disposition (`#435` comment `8010698923`).

Ownership is split: **Claude CASINO** owns the root integrated local compose/start-stop-reset, shared local environment architecture, shared integration, wallet enablement, lobby, casino-side wallet contracts, preview/seed/reset and overall Product QA acceptance criteria; **OpenCode** owns `virtual-sports/football/**`; changes crossing paths are agreed on `#451` first (`#451` comment `8010611167`).

## 2. Decision (recorded)

**D1 — Local-first default.** Local-first is the default engineering and product-acceptance model for Virtual Football. Externally hosted UAT is deferred and not required for Football acceptance. ADR-009 (hosted-UAT Football extension, open PR `online-casino#155`, not on `main`) does not govern Virtual Football. Already-merged reusable capabilities (e.g. `online-casino#166` per-client internal-wallet enforcement) remain valid as recorded in the reassessment.

**D2 — Ownership boundary.** This ADR decides nothing in Claude CASINO's paths. Football contributes only what is agreed on `#451` and keeps its own code, config and docs under `virtual-sports/football/**`.

**D3 — Football-side local runtime expectations** (follow existing code and ADR-FB decisions; no new topology is invented here):

- **Config:** existing env-overridable settings and local defaults stay the mechanism (`virtual-sports/football/configuration.md`, `docs/config-matrix.md`). No secrets are committed or shared across developers; local use of the `virtual-football` wallet client requires explicit config plus per-developer RS256 service keys.
- **Profile:** Football services use the existing local `dev` profile only. The hosted `uat` profile and `FootballUatStartupValidator` rules (held PRs `online-casino#159`/`online-casino#160`) are not reused locally.
- **Loopback-only invariant:** local Football-owned host publishing and bindings for HTTP, DB and Kafka must be loopback-only. Current `virtual-sports/football/docker-compose.yml` publishes `5433`/`9092` on all interfaces; closing that is a Football-owned change whose final ports/service names wait on `#451` (open item 2). Binding of the shared root compose is Claude CASINO-owned.
- **Fail-closed guards retained where locally applicable:** player JWT/JWKS fail-closed verification, per-service RS256 Service JWT auth with pre-DB `allowedGameIds`, plain-HTTP outbound URLs only inside `dev` (or explicit opt-in), `virtual-football` client disabled by default until locally enabled with explicit config (`casino/backend/src/main/resources/application.yml`), and no PII/JWT in logs or errors.

**D4 — Still open (do not assume answers).** All shared local environment items recorded as open on `#451` comment `8010611167` remain open pending Claude CASINO's local integration design: compose path/overlay model and Football's contribution; service names, ports, loopback binding; wallet client config and local RS256 key distribution; issuer/audience/JWKS values; DB topology and credentials; Kafka ownership, topics and settings; local UI proxy; player/credit provisioning and evidence location; match/odds parameters and fault/test endpoints; which wallet clients run in first local acceptance and any reuse of `online-casino#163`; finer per-file path split. Claude's reply releases no hold and approves no merge.

**D5 — Security holds and residual risk unchanged.** R1 (public exposure of internal wallet endpoints) is **not accepted** by the owner. The `online-casino#163` hold persists; `online-casino#159`/`online-casino#160` retain open High findings. Local-first does not clear R1 by itself: a locally scoped rework PR is needed for `virtual-football` local enablement, not merging `#163` as the local mechanism. No hold is cleared and no finding is waived by this ADR.

**Alternatives considered.** (a) Keep hosted UAT as the default — superseded by the owner directive. (b) Write a full local topology spec here — rejected: shared environment architecture is Claude CASINO's and the owner asked to avoid another planning programme. (c) Concise record of the delivery model, ownership and Football-side expectations with open items left on `#451` — chosen.

## 3. Consequences

- Football work that does not depend on a shared environment question proceeds in fresh isolated worktrees (`#435` comment `8010698923`, point 6); shared-wallet enablement and full local acceptance wait on `#451`.
- No new service, infrastructure, environment or governance process is introduced by this ADR. Existing PRs and requirements stay open until the owner agrees final disposition; `#325` stays blocked.
- Follow-up: ADR-008 status note and ADR-007 reconciliation are separate proposals routed through `#451`; nothing in `casino/**` is changed by this record.
