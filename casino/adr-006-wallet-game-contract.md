# ADR-006: Wallet ↔ Game Service Integration Contract & Settlement Hardening

- **Status:** Accepted (Code Owner confirmed 2026-12-16: `rs256_service_jwt`, `tiered_bounds`, `split_internal_spec`, `add_readonly_lookup`; Security Reviewer Threat Model `TM-H1..H5`, `TM-M1..M5`, `TM-L1..L4` incorporated)
- **Date:** 2026-12-16
- **Author Role:** Software Architect (`agents/02-design/architect.md`)
- **Work Item:** Slice 0 — [#103](https://github.com/gnovoab/ai-task-board/issues/103)
- **Supersedes / Extends:** Extends `ADR-002`, `ADR-003`, `ADR-004`, and `ADR-005` in [`architecture-phase-1.md`](architecture-phase-1.md)
- **Source Context:** [`casino-games/slot-engine/concept-brief.md`](../casino-games/slot-engine/concept-brief.md), [`specs/wallet.md`](specs/wallet.md), [`specs/self-exclusion.md`](specs/self-exclusion.md)

---

## 1. Context & Problem Statement

`casino` currently provides player registration, RS256 authentication (`ADR-003`, `ADR-005`), internal self-exclusion + GAMSTOP compliance, and a play-money wallet supporting player-initiated `DEPOSIT` and `WITHDRAWAL` operations (`ADR-002`).

`casino-games/slot-engine` is the first external game service integrating with `casino`'s shared `PLAY` wallet (ahead of future `hi-low`, `blackjack`, `roulette`, and `virtual-sports/*` services). Before any game service can transact against `casino`, five architectural gaps must be resolved cleanly:

1. **Service-to-service trust boundary:** Player-facing routes (`/v1/wallets/me/**`) authenticate `ROLE_PLAYER` RS256 JWTs. Game wagers and payouts must be callable **only** by trusted game backend services—a browser holding a valid player JWT must **never** be able to invoke `WAGER` or `PAYOUT`. Meanwhile, game services need a standard, secret-free way to verify player RS256 JWTs (`ADR-003`).
2. **Primitive shape:** Should `casino` expose two uniform primitives (`WAGER` + `PAYOUT`) or also a combined net `WAGER_AND_SETTLE` endpoint?
3. **24-hour idempotency purge trap:** `V2__wallets_currency_play_check.sql` intentionally dropped `UNIQUE (wallet_id, idempotency_key)` on `ledger_entries` so expired (>24h) `DEPOSIT`/`WITHDRAWAL` keys behave as new requests (`specs/wallet.md §5`). For game settlement, however, a delayed retry after 24 hours against a purged `idempotency_records` row would **double-debit or double-credit** a round unless permanent ledger-level deduplication exists.
4. **Mid-round self-exclusion (`AC-SE-8`):** A player who self-excludes mid-round must be blocked from placing any **new** `WAGER` (fail-closed `403`), yet a game service must still be able to settle a `PAYOUT` for an already-accepted `WAGER` within a bounded window—without creating lock-order deadlocks or allowing unbacked `PAYOUT` credits.
5. **Operational & architectural fit:** New routes, schema, filters, and client resilience policies must preserve `ADR-002` lock ordering, PostgreSQL `lock_timeout` (`55P03`/`40P01` → `503`), `ArchitectureRulesTest` (including `SEC-1`), OpenTelemetry/redaction rules, and JaCoCo/Pitest quality gates.

### Non-Functional Requirements (NFRs)

| Dimension | Target / Constraint |
| --- | --- |
| **Consistency** | Strictly linearizable per-player and per-wallet balance mutations; `balance >= 0` enforced in domain + PostgreSQL `CHECK`; zero double-debit or double-credit even after `idempotency_records` >24h purge. |
| **Deadlock freedom** | Strict global lock order `advisory(identity_hash)` → `players` → `wallets` → child tables across all write paths. |
| **Latency** | `p99` internal `WAGER`/`PAYOUT` DB transaction latency < 150 ms; bounded by HikariCP session `lock_timeout = 5000ms` and internal semaphore bulkhead (`60%` of HikariCP `maximum-pool-size`). |
| **Security** | Asymmetric per-service RS256 JWT authentication with multi-key (`kid`) rotation and exact mutually-exclusive `allowedGameIds`; structural dual-chain Spring Security isolation; mandatory edge/ingress block on `/v1/internal/**`; fail-fast startup validation; zero PII/token leakage in logs, errors, or spans. |
| **Availability & Resilience** | Fail closed on auth/compliance/DB unavailability (`401`/`403`/`503`); post-auth per-service separate `WAGER`/`PAYOUT`/lookup rate budgets (`600 req/min` each); game-service client retries only transient `5xx`/network errors with deterministic keys; reconciliation sweeper resolves `WAGER_UNKNOWN` via read-only lookup and halts auto-retry at 20h (< 24h) with alerting at 1h. |
| **Backward compatibility** | Zero breaking changes to Phase 1 player endpoints (`/v1/wallets/me/**`), `V1`/`V2` data, `DEPOSIT`/`WITHDRAWAL` 24h expired-key semantics, `openapi-phase-1.yaml` client generation, or existing unit/integration tests. |

---

## 2. Decision Summary

| # | Area | Accepted Decision |
| --- | --- | --- |
| **D1** | Service-to-Service Auth (`rs256_service_jwt`, `TM-H1`, `TM-H2`, `TM-H3`) | **Per-Service RS256 Service JWTs** (`Authorization: Bearer <service-jwt>`, `aud=casino-wallet-internal`, `typ ∈ {"JWT","service+jwt"}`, required `kid`, 60s recommended TTL / 300s hard cap) verified in an always-registered **`@Order(1)` `SecurityFilterChain`** scoped to `/v1/internal/**` (`ROLE_GAME_SERVICE`, CORS disabled, anonymous disabled), with per-service multi-key map (`keys: Map<kid, pem>`) and exact mutually-exclusive `allowedGameIds` checked **before any DB query or lock**. Player JWTs are **never** forwarded to `/v1/internal/**`. |
| **D2** | Player Key Discovery (`TM-M2`, `TM-L1`) | Expose public read-only **`GET /.well-known/jwks.json`** returning a precomputed, startup-cached immutable `RsaJwk` DTO + `ETag` (`"<kid>"`, supporting `If-None-Match` → `304 Not Modified`) and `Cache-Control: public, max-age=300, stale-while-revalidate=60` (rate-limited at `120 req/min` per IP; unauthenticated non-GET fails closed with `401`, authenticated non-GET returns `405`). Emit deterministic RFC 7638 `kid` thumbprint in `JwtService` access-token headers. |
| **D3** | Wallet Primitives (`add_readonly_lookup`) | Expose **two uniform write primitives** (`POST /v1/internal/wallets/{playerId}/wagers`, `POST /v1/internal/wallets/{playerId}/payouts`; combined `WAGER_AND_SETTLE` remains rejected) **plus one read-only reconciliation lookup** (`GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId=...&type=WAGER\|PAYOUT&gameId=...`) enforcing pre-DB `allowedGameIds`, zero `FOR UPDATE` locks (`@Transactional(readOnly = true)`), and leak-free `404 LEDGER_ENTRY_NOT_FOUND` on cross-game mismatch. |
| **D4** | Permanent Deduplication & `V3` Schema (`TM-M4`) | Flyway `V3__wallet_game_contract.sql` adds nullable `external_reference_id VARCHAR(128)` and `game_id VARCHAR(64)` to `ledger_entries`, enforces `CHECK` constraints on `type` and required game fields, and creates a **permanent partial unique index** `UNIQUE (wallet_id, external_reference_id, type) WHERE external_reference_id IS NOT NULL`. Two-tier replay checks `idempotency_records` first, then permanent `ledger_entries`. Strict regexes (no silent `.trim()`) on `Idempotency-Key`, `externalReferenceId`, and `gameId`. |
| **D5** | Mid-Round Settlement, Tiered Bounds & `AC-SE-8` (`tiered_bounds`, `TM-H4`) | Preserve `players FOR UPDATE` → `wallets FOR UPDATE` on both `WAGER` and `PAYOUT`. Enforce tiered bounds (`0.01` min, global ceilings `10,000.00` wager / `1,000,000.00` payout, with optional lower per-service caps). New `WAGER` fails closed (`403 SELF_EXCLUDED`) if `player.status != ACTIVE` (already-committed `WAGER` replays return `200 OK`). `PAYOUT` requires a persisted prior `WAGER` matching `(wallet_id, external_reference_id, game_id)` and permits `SELF_EXCLUDED` settlement only within a configurable window (`48h` default from `wager.createdAt` → `422 PAYOUT_WINDOW_EXPIRED`). |
| **D6** | Edge/Abuse Controls, OpenAPI Split, Observability & Resilience (`split_internal_spec`, `TM-H5`, `TM-M1`, `TM-M3`, `TM-M5`, `TM-L2..L4`) | Mandatory ingress block on `/v1/internal/**`; post-auth per-`serviceId` rate limit (`600 req/min` separate `WAGER`/`PAYOUT`/lookup budgets → `429`), Resilience4j semaphore bulkhead (`60%` of HikariCP pool → `503`), `<= 8 KB` body cap, `Cache-Control: no-store` on all `/v1/internal/**` responses; dedicated `casino/openapi-internal-wallet.yaml` + `springdoc` `GroupedOpenApi` excluding `/v1/internal/**` from public docs; bounded Micrometer tags & audit allowlist; JaCoCo/Pitest extended to `shared.security.*`; separate `wallet-wager` / `wallet-payout` / `wallet-lookup` Resilience4j clients in `slot-engine` with 1h alert / 20h auto-retry halt. |

---

## 3. Detailed Architectural Decisions & Trade-Offs

### 3.1 Decision D1 & D2 — Service-to-Service Auth, Dual-Chain Isolation & JWKS Exposure

#### Decision

1. **Always-Registered Dual-Chain Spring Security Architecture (`TM-H3`, `TM-M5`):**
   - **No Spring Boot Servlet auto-registration for security filters:** Remove `@Component` from `JwtAuthenticationFilter`. Instantiate **both** `JwtAuthenticationFilter` (Chain 2) and `InternalServiceJwtAuthenticationFilter` (Chain 1) directly inside `SecurityConfig` (matching `CookieAuthCsrfFilter`). Enforced by an ArchUnit rule forbidding `@Component`/`@Service` on any `Filter` in `..shared.security..`.
   - **Preserve default `StrictHttpFirewall`** (never weaken or customize to allow encoded slashes/semicolons/path traversal).
   - **Chain 1 (`@Order(1)`, `securityMatcher("/v1/internal/**")` — always registered):**
     - Explicit `.cors(AbstractHttpConfigurer::disable)` (server-to-server internal API; browsers never receive CORS headers on `/v1/internal/**`).
     - `.csrf(AbstractHttpConfigurer::disable)`, `.sessionManagement(STATELESS)`, `.anonymous(AbstractHttpConfigurer::disable)`.
     - No `CookieAuthCsrfFilter`, no `JwtAuthenticationFilter`.
     - Registers **`InternalServiceJwtAuthenticationFilter`** (all exceptions contained inline, returning leak-free `401 UNAUTHORIZED` or `503 SERVICE_UNAVAILABLE` RFC 7807 JSON directly with `Cache-Control: no-store`).
     - Registers a response-header guard ensuring **`Cache-Control: no-store`** on **every** `/v1/internal/**` response (`200`, `4xx`, and `5xx`) before commit.
     - **Toggle behavior (`casino.security.internal-services.enabled`):**
       - When `enabled=false`: configure `auth.anyRequest().denyAll()` (never falls through to Chain 2!).
       - When `enabled=true`: configure `auth.anyRequest().hasRole("GAME_SERVICE")`.
     - Explicit `authenticationEntryPoint` (`401 UNAUTHORIZED`) and `accessDeniedHandler` (`403 FORBIDDEN`) writing RFC 7807 `ProblemDetail` JSON + `Cache-Control: no-store`.
   - **Chain 2 (`@Order(2)`, all remaining routes):**
     - Preserves existing Phase 1 player/public behavior and adds `auth.requestMatchers(HttpMethod.GET, "/.well-known/jwks.json").permitAll()`.
     - **Explicit belt-and-suspenders defense:** Add `auth.requestMatchers("/v1/internal/**").denyAll()` before the catch-all rule, and tighten the catch-all from `.anyRequest().authenticated()` to **`.anyRequest().hasRole("PLAYER")`**.
     - Explicit `authenticationEntryPoint` (`401 UNAUTHORIZED`) and `accessDeniedHandler` (`403 FORBIDDEN`) on Chain 2.
     - **Secure `DispatcherType.ERROR` cleanly:** Permit `DispatcherType.ERROR` only for internal container error dispatches (never `permitAll()` on direct external `REQUEST` calls to `/error`), so an external caller hitting `/error` directly cannot bypass auth.
     - `JwtAuthenticationFilter.shouldNotFilter()` explicitly skips `GET /.well-known/jwks.json` (using `ServletRequestPathUtils.parseAndCache(request).pathWithinApplication()` + Spring `PathPattern`, per `SEC-1`).

```mermaid
flowchart LR
    Browser["Player Browser (React / PixiJS)"]
    Ingress["Edge / Ingress Reverse Proxy\nBLOCKS /v1/internal/** (TM-M1)"]
    GameSvc["Game Service (slot-engine)\n(Internal Network Only)"]

    subgraph Casino["casino Backend (Spring Boot · StrictHttpFirewall)"]
        direction TB
        C1["SecurityFilterChain @Order(1)\n/v1/internal/** (Always Registered)\nCORS Disabled · Anonymous Disabled · no-store\nInternalServiceJwtAuthenticationFilter\nRequires: ROLE_GAME_SERVICE (or denyAll if disabled)"]
        C2["SecurityFilterChain @Order(2)\n/v1/** & /.well-known/jwks.json\n/v1/internal/** → denyAll\nCookieAuthCsrfFilter + JwtAuthenticationFilter\nRequires: ROLE_PLAYER (or permitAll)"]
        IW["InternalWalletController\nPer-Service Rate Limit (600/min)\nBulkhead (60% DB Pool) · <=8KB Body\nExact allowedGameIds Check BEFORE DB"]
        PW["WalletController & Auth/Lobby & JwksController\nDEPOSIT / WITHDRAWAL / Cached JWKS (120/min IP)"]
        WS["WalletService → WalletTransactionService"]
        DB[("PostgreSQL\nplayers → wallets → ledger_entries")]
    end

    Browser --> Ingress
    Ingress -- "RS256 Player JWT (aud=casino-api)" --> C2 --> PW --> WS --> DB
    Ingress -. "Blocked at Edge (403/404)" .-> C1
    Browser -. "Even if bypassed: Player JWT rejected 401\n(wrong key/kid/aud, no CORS)" .-> C1
    GameSvc -- "GET /.well-known/jwks.json\n(verify Player JWT locally)" --> C2
    GameSvc -- "RS256 Service JWT\n(aud=casino-wallet-internal, iss=slot-engine, kid)" --> C1 --> IW --> WS --> DB
```

2. **Per-Service RS256 Service JWT & Key Hygiene (`TM-H1`, `TM-H2`):**
   - **Pre-parse guardrails (before Base64 decode):**
     - Reject any raw `Authorization` Bearer token whose byte length exceeds **`4096` bytes** or contains **whitespace or ASCII control characters** (`< 0x21` or `>= 0x7F`) with `401 UNAUTHORIZED`.
     - Parse JWT header and payload JSON using a **dedicated `ObjectMapper`** configured with `JsonParser.Feature.STRICT_DUPLICATE_DETECTION` and tight `StreamReadConstraints` (`maxNestingDepth <= 10`, `maxStringLength <= 2048`).
   - **Algorithm & header hardening:**
     - Hardcode **`SHA256withRSA`** verification with **`RSAPublicKey` only** (zero dynamic algorithm dispatch; pure JDK `java.security` — no new runtime dependencies).
     - Require header `alg == "RS256"`, `typ ∈ {"JWT", "service+jwt"}`, non-blank `kid` matching a configured key under `clients.<iss>.keys`, and **reject any token containing a `crit` header parameter**.
   - **Full claim validation (using injected `Clock`):**
     - `iss`: Exact String match in configured `casino.security.internal-services.clients` map. Unknown `iss` → `401`.
     - `sub`: Exact String equal to `iss` (`sub.equals(iss)`).
     - `aud`: Exact single String equal to `casino.security.internal-services.audience` (default `"casino-wallet-internal"`, strictly distinct from player `"casino-api"`). **Reject JSON arrays** or multi-value `aud`.
     - `iat`, `exp`, optional `nbf`: Strictly **integer JSON numbers** (`Integer` or `Long` — reject floats/strings/booleans) representing epoch seconds:
       - `iat <= now + clockSkewSeconds`
       - `exp > now - clockSkewSeconds`
       - `exp > iat`
       - `exp - iat <= maxTokenTtlSeconds` (default `300`, hard ceiling `300`; game services sign with recommended `60s` TTL)
       - If `nbf` is present: `nbf <= now + clockSkewSeconds`
     - `jti`: Valid UUID string (`UUID.fromString(jti)` succeeds), propagated into structured audit logs (never logged with raw JWT; never used as a metric tag).
   - **Multi-key rotation & exact mutually-exclusive `allowedGameIds` (`TM-H1`, `TM-H2`):**
     - Configuration schema:
       ```yaml
       casino:
         security:
           internal-services:
             enabled: true                        # false -> Chain 1 denies all /v1/internal/**
             audience: casino-wallet-internal
             max-token-ttl-seconds: 300           # hard cap 300s enforced at startup
             clock-skew-seconds: 30
             require-configured-clients: true     # false only in application-dev.yml / test when no game service runs
             wager-rate-limit-per-minute: 600     # per serviceId
             payout-rate-limit-per-minute: 600    # per serviceId
             lookup-rate-limit-per-minute: 600    # per serviceId (separate read-only reconciliation budget)
             max-body-bytes: 8192
             bulkhead-max-pool-ratio: 0.60        # caps concurrent internal DB txns <= 60% of HikariCP max pool
             clients:
               slot-engine:
                 keys:                            # Map<kid, publicKeyPem> for zero-downtime key rollover/revocation
                   slot-engine-2026-01: ${SLOT_ENGINE_PUBLIC_KEY_PEM:}
                 allowed-game-ids:                # Exact match only (no prefixes), mutually exclusive across services
                   - classic-3reel
                 max-wager-amount: 1000.00        # Optional; defaults to & must be <= global casino.wallet.max-wager-amount
                 max-payout-amount: 250000.00     # Optional; defaults to & must be <= global casino.wallet.max-payout-amount
       ```
     - **Fail-fast startup validation (all profiles):**
       1. `maxTokenTtlSeconds` must be in `[1, 300]` and `clockSkewSeconds` in `[0, 60]`.
       2. When `enabled=true` and `require-configured-clients=true`, `clients` must be non-empty.
       3. Every configured client must have a **non-empty `keys` map** (`kid -> pem`) and a **non-empty `allowedGameIds` set** where every `gameId` matches `^[a-z0-9][a-z0-9-]{0,63}$`.
       4. Every `gameId` must be **mutually exclusive across all services** — fail fast with `IllegalStateException` if any `gameId` is assigned to more than one `serviceId`.
       5. Every PEM in `keys` must parse as an **`RSAPublicKey`** with **`modulus.bitLength() >= 2048`** and **`publicExponent >= 65537`** (`0x10001`), and must be **distinct from `casino`'s player `JwtService` public key** (modulus comparison).
       6. `JwtService` itself verifies at startup that its configured player `RSAPrivateKey` and `RSAPublicKey` **share the exact same RSA modulus** (and `>= 2048`-bit modulus, `e >= 65537`), failing fast on mismatched keypairs.
       7. Optional per-service `maxWagerAmount` / `maxPayoutAmount` must be `>= 0.01`, scale `<= 2`, and `<=` the respective global cap (`casino.wallet.max-wager-amount` / `casino.wallet.max-payout-amount`).
   - **Pre-DB Authorization Guard (`TM-H2`):**
     - `InternalServiceJwtAuthenticationFilter` sets principal `AuthenticatedService(String serviceId, String jti, Set<String> allowedGameIds, BigDecimal maxWagerAmount, BigDecimal maxPayoutAmount)` with `ROLE_GAME_SERVICE`.
     - `InternalWalletController` / `WalletService` enforces `principal.isGameAllowed(request.gameId())` **at entry, strictly before any database query or row lock**, returning `403 GAME_ACCESS_DENIED` (eliminating player-ID or round-reference existence oracles across services).
   - **Why `slot-engine` MUST NOT forward Player JWTs to `casino`:**
     - **Sweeper compatibility:** Background `PAYOUT` reconciliation can run after the player's 15-minute access token has expired—no player JWT exists during async retries.
     - **Mid-round self-exclusion compatibility:** After self-exclusion, player JWTs are immediately rejected (`403`) at the edge, yet bounded `PAYOUT` settlement for an already-accepted wager must still succeed.
     - **Clean separation:** `slot-engine` verifies the player JWT locally at its own edge using `casino`'s JWKS, extracts `playerId` (`sub`), and authenticates to `casino` solely as `slot-engine`.

3. **Player Public Key Discovery (`GET /.well-known/jwks.json`, `TM-M2`, `TM-L1`):**
   - Construct an explicit immutable Java record **`RsaJwk(String kty, String use, String alg, String kid, String n, String e)`** solely from `RSAPublicKey` (making private parameters `d`, `p`, `q`, `dp`, `dq`, `qi` structurally unrepresentable), wrapped in `JwksResponse(List<RsaJwk> keys)`.
   - **Precomputed startup cache:** Precompute and cache the immutable `JwksResponse` DTO and **`ETag: "<kid>"`** once at startup in `JwtService` (zero per-request cryptographic/Base64 work; supports `If-None-Match` → `304 Not Modified`).
   - **RFC 7518 §6.3.1 encoding:** Strip any leading `0x00` sign byte from `RSAPublicKey.getModulus().toByteArray()` / `getPublicExponent().toByteArray()` before Base64URL-without-padding encoding.
   - **Deterministic `kid`:** Computed once at `JwtService` construction as the RFC 7638 JWK Thumbprint (`Base64URL(SHA-256('{"e":"...","kty":"RSA","n":"..."}'))`) unless overridden by optional `casino.security.jwt.key-id`. `JwtService.issueAccessToken` adds `"kid"` to the JWS header (`{"alg":"RS256","typ":"JWT","kid":"..."}`). Backward-compatible with existing `JwtService.verifyAccessToken`.
   - **Headers, method & rate limits (`TM-M2`):**
     - Explicitly set **`Cache-Control: public, max-age=300, stale-while-revalidate=60`** and **`ETag: "<kid>"`** before response commit (outside `AuthCacheControlFilter`'s `/v1/auth/**` scope).
     - Enforce **`120 req/min` per-IP** limit in `RateLimitFilter` on `GET /.well-known/jwks.json` (returning `429 RATE_LIMIT_EXCEEDED` with `Retry-After` and `RateLimit-*` headers).
     - Because Chain 2 permits only `HttpMethod.GET` on `/.well-known/jwks.json`, unauthenticated non-GET methods (`POST`, `PUT`, `DELETE`, `PATCH`) fail closed at Spring Security with `401 UNAUTHORIZED`, while authenticated non-GET requests return `405 METHOD_NOT_ALLOWED` from Spring MVC.
     - Support conditional GET (`If-None-Match: "<kid>"` → `304 Not Modified` with `ETag` and `Cache-Control` headers).
   - **`slot-engine` caching strategy:** Cache JWKS in memory (respecting `max-age=300` and `ETag`), trigger an immediate bounded refresh (rate-limited to at most once per 30s) on unknown `kid` to support future zero-downtime key rotation, and fail closed (`503`) if no valid key is cached on startup/refresh failure.

#### Alternatives Considered & Rejected

| Alternative | Pros | Cons / Why Rejected |
| --- | --- | --- |
| **Static Per-Service API Key (`X-Service-Key` + constant-time `MessageDigest.isEqual`)** | Simplest local config; zero signing code on client. | Symmetric secret stored on both `casino` and every game service (wider blast radius if `casino` config leaks); static credential has no expiry; requires adding a custom header; no built-in replay window bound. Rejected by Architect and Code Owner (`rs256_service_jwt`). |
| **HMAC-SHA256 Signed Request Header** | Per-request integrity without RSA keys. | Still symmetric (shared secret in `casino`); brittle body/path canonicalization across proxies and JSON serializers; adds bespoke signing protocol unlike `ADR-003`. |
| **Mutual TLS (mTLS) as sole auth** | Transport-layer cryptographic identity, standard in K8s service meshes. | Heavy local Docker Compose / Testcontainers / Gradle CA and truststore overhead; does not carry per-request claims (`jti`, `aud`). *Can be layered underneath RS256 service JWTs in K8s later without changing the application contract.* |
| **`allowedGameIdPrefixes` (prefix matching)** | Slightly less config when adding similarly named games. | Over-broad authorization surface; risk of unintended prefix overlap between services. Replaced by exact mutually-exclusive `allowedGameIds` (`TM-H2`). |

---

### 3.2 Decision D3 — Two-Call (`WAGER` + `PAYOUT`) vs. Combined `WAGER_AND_SETTLE` + Read-Only Reconciliation Lookup (`add_readonly_lookup`)

#### Decision
Expose **two uniform write primitives** plus **one read-only reconciliation lookup** in Slice 0:
- `POST /v1/internal/wallets/{playerId}/wagers` (write: atomic debit)
- `POST /v1/internal/wallets/{playerId}/payouts` (write: atomic credit)
- `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type={WAGER|PAYOUT}&gameId={gameId}` (read-only reconciliation lookup)

Do **not** add a combined `WAGER_AND_SETTLE` net endpoint.

#### Rationale
1. **Uniformity across the entire platform:** Identical wallet contract for Option A atomic slots (`slot-engine` Slice 1), Option B interactive slots (`AWAITING_ACTION` Pick-a-Bonus / i-Slots), Blackjack, Hi-Low, Roulette, and Virtual Sports.
2. **Compliance ordering (`AC-SE-8`):** Placing `WAGER` *before* RNG evaluation guarantees that a `SELF_EXCLUDED` or insufficient-funds player is rejected before any game outcome is rolled. A combined `WAGER_AND_SETTLE` endpoint would require evaluating RNG before verifying compliance/balance—leaking or generating unplayable outcomes.
3. **Ledger clarity & existing constraints:** Every wager is an immutable `WAGER` debit (`amount > 0`) and every winning outcome is an immutable `PAYOUT` credit (`amount > 0`), preserving `ledger_entries.amount > 0 CHECK` and clean player transaction history. Losing spins (`totalWin == 0.00`) skip `PAYOUT` completely (1 HTTP call).
4. **No surprise late debits on `WAGER_UNKNOWN` reconciliation (`add_readonly_lookup`):** If a synchronous `WAGER` suffers a read timeout / mid-response socket reset, blindly re-POSTing `POST /wagers` from a background sweeper minutes later could **debit the player's wallet after they already walked away** if the original request never reached `casino`. Exposing a read-only `GET /v1/internal/wallets/{playerId}/ledger-entries` lookup lets the sweeper deterministically distinguish "committed (`200 OK` → complete RNG + settle)" from "never committed (`404 LEDGER_ENTRY_NOT_FOUND` → transition round to `FAILED` without debiting)".
5. **Lock-free read & `TM-H2` anti-oracle isolation:** The lookup runs under `@Transactional(readOnly = true)` with **zero `FOR UPDATE` row locks** (using `wallets(player_id)` + `uq_ledger_entries_wallet_ext_ref_type`). Requiring `gameId` as a mandatory query parameter lets `casino` enforce `principal.isGameAllowed(gameId)` **strictly before any DB query** (`403 GAME_ACCESS_DENIED`), eliminating cross-service player-ID or round-reference existence oracles. If a ledger entry exists for `(wallet_id, external_reference_id, type)` under a **different** `gameId` (whether owned by another service or by the same service), `casino` returns **`404 LEDGER_ENTRY_NOT_FOUND`** (never leaking cross-game or cross-service metadata).

#### Alternatives Considered & Rejected
- **Expose both (`WAGER`/`PAYOUT` + combined `WAGER_AND_SETTLE`):** Rejected. Duplicates locking, idempotency, and ledger persistence paths in `casino`, creates awkward net-zero (`wager == payout`) ledger semantics, and inverts compliance-before-RNG ordering. Reversible: if future load tests ever show 2 internal REST calls is a latency bottleneck for single-step games, an additive batch endpoint can be introduced later without breaking existing contracts.
- **Reconcile `WAGER_UNKNOWN` solely by re-POSTing `POST /wagers`:** Rejected. Safe against double-debit, but creates surprise late debits when the original timed-out request never reached `casino` (e.g., player saw an error, then gets debited minutes later by the sweeper). Read-only `GET` lookup eliminates late debits with minimal surface area.

---

### 3.3 Decision D4 — Permanent Ledger Deduplication & Flyway `V3` Schema

#### Schema Design (`V3__wallet_game_contract.sql`)

```sql
-- V3__wallet_game_contract.sql
-- ADR-006: Game wallet contract (WAGER/PAYOUT) + permanent ledger-level deduplication.
-- Preserves V2 behavior for DEPOSIT/WITHDRAWAL (expired >24h keys may reuse idempotency_key).

ALTER TABLE ledger_entries
    ADD COLUMN external_reference_id VARCHAR(128),
    ADD COLUMN game_id VARCHAR(64);

ALTER TABLE ledger_entries
    ADD CONSTRAINT ledger_entries_type_check
        CHECK (type IN ('DEPOSIT', 'WITHDRAWAL', 'WAGER', 'PAYOUT'));

ALTER TABLE ledger_entries
    ADD CONSTRAINT ledger_entries_game_fields_check
        CHECK (
            (type IN ('DEPOSIT', 'WITHDRAWAL')
                AND external_reference_id IS NULL
                AND game_id IS NULL)
            OR
            (type IN ('WAGER', 'PAYOUT')
                AND external_reference_id IS NOT NULL
                AND LENGTH(TRIM(external_reference_id)) >= 1
                AND game_id IS NOT NULL
                AND LENGTH(TRIM(game_id)) >= 1)
        );

-- Permanent deduplication for game ledger rows (immune to 24h idempotency_records purge)
-- AND fast O(log N) lookup for PAYOUT prior-WAGER verification.
CREATE UNIQUE INDEX uq_ledger_entries_wallet_ext_ref_type
    ON ledger_entries (wallet_id, external_reference_id, type)
    WHERE external_reference_id IS NOT NULL;
```

**Backward Compatibility, Rollout & DB Privilege Notes (`TM-L4`):**
- All existing Phase 1 rows have `type IN ('DEPOSIT', 'WITHDRAWAL')` and `NULL` for both new columns, satisfying both `CHECK` constraints immediately with zero data backfill.
- Because the unique index is partial (`WHERE external_reference_id IS NOT NULL`), `DEPOSIT` and `WITHDRAWAL` rows are excluded—preserving `V2`'s 24-hour expired-key reuse behavior (`specs/wallet.md §5`) 100% intact.
- **Production rollout note:** For zero-downtime deployment on a high-volume existing database, `CREATE UNIQUE INDEX CONCURRENTLY` should be placed in a non-transactional Flyway migration (`skills/backend/concurrency-and-security-hardening.md`). For current empty/pre-launch databases, running inside `V3` is atomic and fast.
- **Runtime DB least privilege (`TM-L4`):** In deployed environments, run the `casino` application under a dedicated least-privilege PostgreSQL runtime role distinct from the Flyway migration role (granting only `SELECT, INSERT, UPDATE` on runtime tables — no `ALTER`/`DROP`/`CREATE`, and no `UPDATE`/`DELETE` on append-only `ledger_entries` or `compliance_audit_logs`).

#### Request Hash Extension
- `DEPOSIT` / `WITHDRAWAL` (unchanged): `SHA-256(type + "|" + amount.scale2)`
- `WAGER` / `PAYOUT`: `SHA-256(type + "|" + amount.scale2 + "|" + gameId + "|" + externalReferenceId)`

#### Two-Tier Lookup, Replay & Conflict Detection Algorithm (Under `players` → `wallets` Locks)

Executed inside `@Transactional` **only after** `principal.isGameAllowed(gameId)`, input validation, per-service rate limit, bulkhead acquisition, and `players FOR UPDATE` → `wallets FOR UPDATE` (zero pre-lock JPA entity loads):

1. **Tier 1 — Non-Expired `idempotency_records` Lookup (`<= 24h`):**
   - Look up `idempotencyRecordRepository.findById(new Id(wallet.id, idempotencyKey))`.
   - If present **and** `expires_at > now`:
     - If `!record.requestHash.equals(computedRequestHash)` → throw **`409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`)**.
     - Else → return `deserializeResponse(record.responseBody)` (`200 OK`, verbatim original receipt, zero DB writes).
2. **Tier 2 — Permanent `ledger_entries` Lookup (covers `> 24h` purged/expired keys AND alternate `Idempotency-Key` for same round):**
   - Look up `ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(wallet.id, externalReferenceId, type)`.
   - If present (`existingEntry`):
     - Verify `existingEntry.amount.compareTo(normalizedAmount) == 0` **and** `existingEntry.gameId.equals(gameId)`.
     - If mismatch → throw **`409 Conflict` (`EXTERNAL_REFERENCE_CONFLICT`)**.
     - If exact match → reconstruct and return `WalletTransactionResponse.fromLedgerEntry(existingEntry)` (`200 OK`, exact original `transactionId`, `balanceAfter`, `createdAt`, zero DB writes; emit metric `outcome=replayed_permanent` for ops visibility).
3. **New Mutation Path (neither Tier 1 nor Tier 2 matched):**
   - Enforce domain preconditions (`ACTIVE` + `balance >= amount` for `WAGER`; allowed status + prior `WAGER` + matching `gameId` + bounded `SELF_EXCLUDED` settlement window for `PAYOUT`).
   - Mutate `wallet.balance` & `wallet.updatedAt`, insert `LedgerEntry`, and insert or renew-in-place `IdempotencyRecord` (`expires_at = now + 24h`) atomically in the same transaction.
   - PostgreSQL `uq_ledger_entries_wallet_ext_ref_type` and `CHECK (balance >= 0)` remain the database-level final safety nets.

#### Alternatives Considered & Rejected
- **Infinite `idempotency_records` retention (disable 24h purge):** Rejected. Violates `specs/wallet.md §5` for `DEPOSIT`/`WITHDRAWAL` and causes unbounded growth of JSONB response blobs alongside `ledger_entries`.
- **Separate `game_idempotency_records` table:** Rejected. Duplicates immutable columns already stored in `ledger_entries` (`id`, `wallet_id`, `type`, `amount`, `balance_after`, `external_reference_id`, `game_id`, `created_at`) and requires extra joins/writes on every spin.

---

### 3.4 Decision D5 — Mid-Round Self-Exclusion Settlement, Tiered Bounds & Prior-`WAGER` Invariant (`AC-SE-8`, `TM-H4`)

#### Lock Ordering & Concurrency Invariants
Global lock order across `casino` (must be synced in Javadocs of `WalletTransactionService`, `SelfExclusionTransactionService`, `PlayerRepository`, and `WalletRepository` in the same commit):

```text
advisory(identity_hash)  →  players (FOR UPDATE)  →  wallets (FOR UPDATE)  →  child tables (ledger_entries, idempotency_records, self_exclusions, refresh_tokens, compliance_audit_logs)
```

1. **Both `WAGER` and `PAYOUT` lock `players FOR UPDATE` FIRST, then `wallets FOR UPDATE` SECOND.**
   - Even though `PAYOUT` allows `SELF_EXCLUDED` players within the settlement window, locking `players` first guarantees zero lock-order inversions with `SelfExclusionTransactionService`, `DEPOSIT`, `WITHDRAWAL`, and `WAGER`.
2. **Tiered Amount Bounds (`tiered_bounds`, `TM-H4`):**
   - Global defaults (distinct from player `DEPOSIT`/`WITHDRAWAL` `1.00–10,000.00` bounds):
     - Minimum: **`0.01`** (scale `<= 2`, supports penny slots). Zero-win rounds MUST NOT call `/payouts`.
     - Global ceilings: `casino.wallet.max-wager-amount` (default **`10,000.00`**), `casino.wallet.max-payout-amount` (default **`1,000,000.00`**).
   - **Per-service caps:** Each configured client in `casino.security.internal-services.clients.<serviceId>` may specify tighter `maxWagerAmount` / `maxPayoutAmount` (defaulting to and strictly `<=` global ceilings, validated fail-fast at startup). Enforced before any DB access (`400 VALIDATION_ERROR`).
3. **`WAGER` replay-before-status ordering (closing the timeout-plus-exclusion loss race):**
   - If a `WAGER` already committed while the player was `ACTIVE`, the HTTP response was lost, the player then self-excluded, and `slot-engine` retries the exact same `WAGER`:
     - Tier 1 / Tier 2 replay matches the already-persisted `WAGER` and returns its original `200 OK` receipt without mutating the balance.
     - `slot-engine` then safely completes and settles the already-paid-for round instead of falsely marking it `FAILED` and stranding the debited stake.
   - Any **new** `WAGER` (no existing `WAGER` row) checks `player.status == PlayerStatus.ACTIVE` under the `players` lock and fails closed with **`403 Forbidden` (`SELF_EXCLUDED`)** (`clearRefreshCookie = false`).
4. **`PAYOUT` Prior-`WAGER` Invariant, Bounded `SELF_EXCLUDED` Window & Residual Trust Boundary (`TM-H4`):**
   - Implement status branching with an **exhaustive Java 21 `switch (player.getStatus())`** over `{ACTIVE, SELF_EXCLUDED}` (no unreachable `default` branch): JaCoCo branch coverage and Pitest mutation score remain 100% reachable today, while the compiler fails closed at build time if any new `PlayerStatus` constant (e.g., `CLOSED`, `SUSPENDED`) is introduced later.
   - Query `ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(wallet.id, externalReferenceId, TransactionType.WAGER)`:
     - If absent → reject with **`422 Unprocessable Entity` (`WAGER_NOT_FOUND`)**.
     - If present but `!wagerEntry.gameId.equals(gameId)` → reject with **`409 Conflict` (`GAME_MISMATCH`)**.
   - **Bounded `SELF_EXCLUDED` settlement window (`TM-H4`):**
     - When `player.status == PlayerStatus.SELF_EXCLUDED`, measure elapsed time from `wagerEntry.createdAt` using injected `Clock` against `casino.wallet.self-excluded-payout-window-hours` (default **`48` hours**).
     - If `now.isAfter(wagerEntry.createdAt.plus(Duration.ofHours(windowHours)))` → reject with **`422 Unprocessable Entity` (`PAYOUT_WINDOW_EXPIRED`)** and increment `casino.wallet.payout_anomaly.total{reason="window_expired", ...}` (preventing a compromised game service from crediting stale pre-exclusion wagers weeks/months later; legitimate delayed settlements within 48h—well beyond `slot-engine`'s 20h auto-retry halt—succeed).
   - Emit anomaly metric **`casino.wallet.payout_anomaly.total`** (tagged by bounded `{reason, caller_service, game_id}`) on: `window_expired`, `wager_not_found`, `game_mismatch`, `self_excluded_settlement`, and `high_multiplier` (e.g., `payoutAmount / wagerAmount > configurable threshold`, default `1000x`, informational alerting only — does not block valid wins within `maxPayoutAmount`).
   - At most **one** `PAYOUT` per `(wallet_id, external_reference_id)` is permitted by `uq_ledger_entries_wallet_ext_ref_type`.
   - **Explicit Residual Trust Boundary (`TM-H4`):** `casino` is the authoritative ledger, compliance, and balance guard, **not** the game-outcome oracle. Game RNG and win calculation are authoritative inside each authenticated game service (`slot-engine`, etc.). If a game service's private signing key or runtime is fully compromised, `casino` bounds blast radius via: (a) mutually-exclusive `allowedGameIds`, (b) mandatory persisted prior `WAGER` per payout, (c) at most one `PAYOUT` per wager reference, (d) per-service & global `maxPayoutAmount` ceilings, (e) 48h `SELF_EXCLUDED` settlement window, (f) per-service rate limits, and (g) `payout_anomaly` alerting + immediate `kid` key revocation.

#### Sequence Diagrams

##### `WAGER` Execution Flow

```mermaid
sequenceDiagram
    participant G as Game Service (slot-engine)
    participant F as InternalServiceJwtAuthFilter
    participant C as InternalWalletController / WalletService
    participant WS as WalletTransactionService
    participant DB as PostgreSQL

    G->>F: POST /v1/internal/wallets/{playerId}/wagers<br/>Authorization: Bearer <service-jwt><br/>Idempotency-Key: wager:{roundId}
    F->>F: Pre-parse guard (<=4096B), strict JSON, RS256+kid, aud, iss=sub, exp/iat/nbf, jti
    alt Invalid service JWT
        F-->>G: 401 UNAUTHORIZED (Cache-Control: no-store)
    else Authenticated ROLE_GAME_SERVICE
        F->>C: Verify allowedGameIds, input regexes, per-service caps, rate limit (600/m), bulkhead
        alt Disallowed gameId / Rate limited / Bulkhead full
            C-->>G: 403 GAME_ACCESS_DENIED / 429 RATE_LIMIT_EXCEEDED / 503 SERVICE_UNAVAILABLE
        else Permitted (pre-DB checks passed)
            C->>WS: wager(playerId, idempotencyKey, amount, extRef, gameId)
            WS->>DB: BEGIN TX (lock_timeout=5000ms)
            WS->>DB: SELECT * FROM players WHERE id = ? FOR UPDATE
            alt Player not found
                WS->>DB: ROLLBACK
                WS-->>G: 404 PLAYER_NOT_FOUND
            else Player locked
                WS->>DB: SELECT * FROM wallets WHERE player_id = ? FOR UPDATE
                WS->>DB: Tier 1 (idempotency_records, expires_at > now) & Tier 2 (ledger_entries)
                alt Replay hit (hash or amount+gameId matches)
                    WS->>DB: COMMIT
                    WS-->>G: 200 OK (original receipt, zero mutation)
                else Conflict (hash or amount/gameId differs)
                    WS->>DB: ROLLBACK
                    WS-->>G: 409 IDEMPOTENCY_KEY_CONFLICT / EXTERNAL_REFERENCE_CONFLICT
                else New WAGER
                    alt player.status != ACTIVE
                        WS->>DB: ROLLBACK
                        WS-->>G: 403 SELF_EXCLUDED
                    else wallet.balance < amount
                        WS->>DB: ROLLBACK
                        WS-->>G: 422 INSUFFICIENT_FUNDS
                    else Eligible
                        WS->>DB: UPDATE wallets SET balance = balance - amount
                        WS->>DB: INSERT ledger_entries (type=WAGER, extRef, gameId)
                        WS->>DB: UPSERT/RENEW idempotency_records (24h)
                        WS->>DB: COMMIT
                        WS-->>G: 200 OK (WalletTransactionResponse, no-store)
                    end
                end
            end
        end
    end
```

##### `PAYOUT` Execution Flow (Including Mid-Round Self-Exclusion Window & >24h Replay)

```mermaid
sequenceDiagram
    participant G as Game Service (slot-engine)
    participant C as InternalWalletController / WalletService
    participant WS as WalletTransactionService
    participant DB as PostgreSQL

    G->>C: POST /v1/internal/wallets/{playerId}/payouts<br/>Idempotency-Key: payout:{roundId}<br/>{amount, externalReferenceId, gameId}
    C->>C: Verify allowedGameIds, input regexes, per-service caps, rate limit (600/m), bulkhead
    C->>WS: payout(playerId, idempotencyKey, amount, extRef, gameId)
    WS->>DB: BEGIN TX (lock_timeout=5000ms)
    WS->>DB: SELECT * FROM players WHERE id = ? FOR UPDATE
    WS->>DB: SELECT * FROM wallets WHERE player_id = ? FOR UPDATE
    WS->>DB: Tier 1: SELECT idempotency_records WHERE expires_at > now
    alt Tier 1 hit & hash matches
        WS->>DB: COMMIT
        WS-->>G: 200 OK (cached original receipt)
    else Tier 1 miss/expired → Tier 2 permanent dedup
        WS->>DB: SELECT ledger_entries WHERE (wallet_id, extRef, type='PAYOUT')
        alt Tier 2 hit & amount+gameId match (>24h safe replay!)
            WS->>DB: COMMIT
            WS-->>G: 200 OK (reconstructed from LedgerEntry)
        else Tier 2 hit & amount/gameId mismatch
            WS->>DB: ROLLBACK
            WS-->>G: 409 EXTERNAL_REFERENCE_CONFLICT
        else New PAYOUT
            WS->>DB: Verify player.status IN (ACTIVE, SELF_EXCLUDED)
            WS->>DB: SELECT ledger_entries WHERE (wallet_id, extRef, type='WAGER')
            alt No prior WAGER
                WS->>DB: ROLLBACK
                WS-->>G: 422 WAGER_NOT_FOUND
            else Prior WAGER has different gameId
                WS->>DB: ROLLBACK
                WS-->>G: 409 GAME_MISMATCH
            else player.status == SELF_EXCLUDED and now > wager.createdAt + 48h
                WS->>DB: ROLLBACK
                WS-->>G: 422 PAYOUT_WINDOW_EXPIRED (+ payout_anomaly metric)
            else Prior WAGER verified within settlement rules
                WS->>DB: UPDATE wallets SET balance = balance + amount
                WS->>DB: INSERT ledger_entries (type=PAYOUT, extRef, gameId)
                WS->>DB: UPSERT/RENEW idempotency_records (24h)
                WS->>DB: COMMIT
                WS-->>G: 200 OK (WalletTransactionResponse, no-store)
            end
        end
    end
```

---

### 3.5 Contract Summary (Handoff to API Designer & Business Analyst)

#### OpenAPI Spec Split (`split_internal_spec`, `TM-M5`)
- **Dedicated internal spec:** Document `GET /.well-known/jwks.json`, `POST /v1/internal/wallets/{playerId}/wagers`, `POST /v1/internal/wallets/{playerId}/payouts`, and `GET /v1/internal/wallets/{playerId}/ledger-entries` in **`casino/openapi-internal-wallet.yaml`**.
- **Public player spec unchanged in surface:** `casino/openapi-phase-1.yaml` stays focused on player-facing routes (only extending `TransactionType` enum with `WAGER`, `PAYOUT` and optional nullable `externalReferenceId`/`gameId` on `WalletTransactionResponse` for transaction history), so `casino/frontend`'s TypeScript generator never emits unused internal service endpoints.
- **Springdoc decoupling (`TM-M5`):** Configure `springdoc` with `GroupedOpenApi` (e.g., public group with `pathsToExclude("/v1/internal/**")`, optional dev-only internal group with `pathsToMatch("/v1/internal/**", "/.well-known/jwks.json")`) so `/v3/api-docs` stays decoupled from `openapi-phase-1.yaml`.

#### Endpoints

| Method & Path | Auth | Caching & Rate Limit | Purpose |
| --- | --- | --- | --- |
| `GET /.well-known/jwks.json` | Public (`permitAll`) | `public, max-age=300, stale-while-revalidate=60`, `ETag: "<kid>"` (`If-None-Match` → `304`), `120 req/min` per IP (`RateLimitFilter`), unauth non-GET → `401` / auth non-GET → `405` | Precomputed player RS256 public key JWK Set (`RsaJwk`). |
| `POST /v1/internal/wallets/{playerId}/wagers` | `ROLE_GAME_SERVICE` RS256 JWT | `Cache-Control: no-store`, `600 req/min` per `serviceId`, bulkhead `60%` DB pool, `<= 8 KB` body | Debit play-money wager (`ACTIVE` required for new wagers). |
| `POST /v1/internal/wallets/{playerId}/payouts` | `ROLE_GAME_SERVICE` RS256 JWT | `Cache-Control: no-store`, `600 req/min` per `serviceId`, bulkhead `60%` DB pool, `<= 8 KB` body | Credit play-money payout (prior `WAGER` required; `SELF_EXCLUDED` allowed within `48h` window). |
| `GET /v1/internal/wallets/{playerId}/ledger-entries` | `ROLE_GAME_SERVICE` RS256 JWT | `Cache-Control: no-store`, `600 req/min` per `serviceId` (separate lookup budget), bulkhead `60%` DB pool, `@Transactional(readOnly = true)` (zero `FOR UPDATE` locks) | Read-only reconciliation lookup of a single settled `WAGER` or `PAYOUT` entry by `(playerId, externalReferenceId, type, gameId)`. |

#### Strict Input Validation Rules (`TM-M4` — No Silent `.trim()`)
- **Required Header `Idempotency-Key` (`POST /wagers`, `POST /payouts` only):** Must match **`^[\x21-\x7E]{8,128}$`** (8–128 printable non-whitespace ASCII characters; leading/trailing spaces rejected with `400 VALIDATION_ERROR`). `slot-engine` uses `wager:{roundId}` and `payout:{roundId}`. **Not required** on read-only `GET /ledger-entries`.
- **Optional Header `X-Correlation-Id` (`TM-L3`):** Validated against **`^[A-Za-z0-9._-]{1,128}$`**; if missing or non-matching, replace with a freshly generated UUID rather than reflecting untrusted values into logs or response headers.
- **Request Body (`POST /wagers`, `POST /payouts` — `InternalWalletMutationRequest` record, `<= 8192` bytes):**
  - `amount`: `BigDecimal`, `@NotNull`, `@Digits(integer = 17, fraction = 2)`, `>= 0.01`, `<= effectiveMaxWagerAmount` (default `10,000.00`) or `<= effectiveMaxPayoutAmount` (default `1,000,000.00`).
  - `externalReferenceId`: `String`, `@NotNull`, must match **`^[A-Za-z0-9._:/-]{1,128}$`** (no silent `.trim()`).
  - `gameId`: `String`, `@NotNull`, must match **`^[a-z0-9][a-z0-9-]{0,63}$`** (no silent `.trim()`) and must exist in `principal.allowedGameIds()`.
- **Required Query Parameters (`GET /v1/internal/wallets/{playerId}/ledger-entries`):**
  - `externalReferenceId`: required `String`, must match **`^[A-Za-z0-9._:/-]{1,128}$`** (no silent `.trim()`).
  - `type`: required enum **`WAGER | PAYOUT`** (explicitly rejecting `DEPOSIT`, `WITHDRAWAL`, or any other value with `400 VALIDATION_ERROR`).
  - `gameId`: required `String`, must match **`^[a-z0-9][a-z0-9-]{0,63}$`** (no silent `.trim()`). Checked against `principal.allowedGameIds()` **strictly before any DB query** (`403 GAME_ACCESS_DENIED`, `TM-H2`).
  - **Lookup semantics:** Read-only (`@Transactional(readOnly = true)`, zero `FOR UPDATE` locks). Resolve player/wallet by `{playerId}` (`404 PLAYER_NOT_FOUND` if player does not exist), then query `ledger_entries` via `uq_ledger_entries_wallet_ext_ref_type` for `(wallet_id, external_reference_id, type)`. If no row exists **or** `!entry.gameId.equals(gameId)` (whether owned by another service or by the same service under another game), return **`404 LEDGER_ENTRY_NOT_FOUND`** (leak-free — never discloses that an entry exists under another `gameId`). On match, return **`200 OK`** with `WalletTransactionResponse` (`Cache-Control: no-store`).
- **Response Body (`200 OK`, `WalletTransactionResponse` record — shared by `WAGER`, `PAYOUT`, and `GET /ledger-entries`):**
  - Existing fields preserved: `transactionId`, `walletId`, `type` (`DEPOSIT | WITHDRAWAL | WAGER | PAYOUT`), `amount`, `balanceAfter`, `createdAt`.
  - Additive nullable fields: `externalReferenceId` (`null` for `DEPOSIT`/`WITHDRAWAL`), `gameId` (`null` for `DEPOSIT`/`WITHDRAWAL`).

#### Standardized RFC 7807 Error Code Matrix (`TM-H5`)

| HTTP Status | `errorCode` | Trigger | Client Retryable? |
| --- | --- | --- | --- |
| `400` | `VALIDATION_ERROR` | Invalid amount/scale/bounds, malformed `{playerId}` UUID (`MethodArgumentTypeMismatchException`), missing required header (`MissingRequestHeaderException`) or query param (`MissingServletRequestParameterException`), invalid `Idempotency-Key`/`externalReferenceId`/`gameId` regex, unsupported lookup `type` (`DEPOSIT`/`WITHDRAWAL`), or unreadable JSON. Static, leak-free detail. | No |
| `401` | `UNAUTHORIZED` | Missing, oversized (`>4096B`), malformed, expired, wrong-`aud`, unknown-`iss`/`kid`, `crit`-bearing, or invalid-signature service JWT (including any player JWT). | No (refresh service JWT if expired) |
| `403` | `FORBIDDEN` | Spring Security role denial or `/v1/internal/**` disabled (`enabled=false` → `denyAll()`). | No |
| `403` | `GAME_ACCESS_DENIED` | Authenticated service's exact `allowedGameIds` does not include `gameId` (from body on `WAGER`/`PAYOUT` or query param on `GET /ledger-entries`, checked before any DB query/lock). | No |
| `403` | `SELF_EXCLUDED` | New `WAGER` for a `SELF_EXCLUDED` player (`clearRefreshCookie = false`). | No |
| `404` | `PLAYER_NOT_FOUND` | `{playerId}` does not exist in `players`. | No |
| `404` | `LEDGER_ENTRY_NOT_FOUND` | Read-only `GET /ledger-entries` found no settled entry matching `(wallet_id, externalReferenceId, type, gameId)` (also returned when an entry exists under a different `gameId`, ensuring zero cross-game/cross-service leakage). | No |
| `405` | `METHOD_NOT_ALLOWED` | Unsupported HTTP method on an authenticated or matched route (e.g., authenticated non-GET on `/.well-known/jwks.json`; unauthenticated non-GET fails closed with `401`). | No |
| `409` | `IDEMPOTENCY_KEY_CONFLICT` | Non-expired `Idempotency-Key` reused with different `(type, amount, gameId, externalReferenceId)`. | No |
| `409` | `EXTERNAL_REFERENCE_CONFLICT` | `(wallet_id, external_reference_id, type)` already persisted with different `amount` or `gameId`. | No |
| `409` | `GAME_MISMATCH` | `PAYOUT` `gameId` does not match the prior `WAGER`'s `gameId`. | No |
| `413` | `PAYLOAD_TOO_LARGE` | Request body on `/v1/internal/wallets/**` exceeds `8 KB` (`8192` bytes). | No |
| `422` | `INSUFFICIENT_FUNDS` | `WAGER` amount exceeds current `wallet.balance`. | No |
| `422` | `WAGER_NOT_FOUND` | `PAYOUT` has no persisted prior `WAGER` for `(wallet_id, external_reference_id)`. | No |
| `422` | `PAYOUT_WINDOW_EXPIRED` | `PAYOUT` for a `SELF_EXCLUDED` player exceeds `casino.wallet.self-excluded-payout-window-hours` (`48h` default from `wager.createdAt`). | No |
| `429` | `RATE_LIMIT_EXCEEDED` | Post-auth per-`serviceId` `WAGER`/`PAYOUT`/lookup budget (`600 req/min` each) or `GET /.well-known/jwks.json` per-IP limit (`120 req/min`) exceeded (`Retry-After` emitted). | **Yes** (after `Retry-After`) |
| `503` | `SERVICE_UNAVAILABLE` | PostgreSQL `lock_timeout` (`55P03`), deadlock (`40P01`), internal semaphore bulkhead full (`60%` DB pool cap), or DB/infrastructure unavailability. | **Yes** (same `Idempotency-Key` on writes; safe direct retry on `GET`) |

---

## 4. Module Blueprint, Codebase Impact & Quality Gates

### Module Ownership & Dependency Boundaries

| Module | Public API | Internal Packages | Tables Owned (Exclusive R/W) | Cross-Module Interactions |
| --- | --- | --- | --- | --- |
| `player` | `PlayerAccessStatusPort`, `PlayerRepository` (`findByIdForUpdate` shared read-lock contract under `ADR-002`) | `player.controller`, `player.service`, `player.compliance` | `players`, `refresh_tokens`, `self_exclusions`, `compliance_audit_logs` | Calls `WalletProvisioningPort` synchronously on registration. |
| `wallet` | `WalletProvisioningPort`, REST `/v1/wallets/me/**`, Internal REST `/v1/internal/wallets/**` | `wallet.controller`, `wallet.service`, `wallet.domain`, `wallet.repository` | `wallets`, `ledger_entries`, `idempotency_records` | Locks `players` row (`PlayerRepository.findByIdForUpdate`) purely to enforce `ADR-002` lock order and verify status; never mutates `players`; never depends on `player.controller` or `player.service`. |
| `shared.security` | `SecurityConfig`, `JwtService`, `JwksController` (`GET /.well-known/jwks.json`), `RsaJwk`, `InternalServiceJwtService`, `AuthenticatedService` | Non-`@Component` filters (`JwtAuthenticationFilter`, `InternalServiceJwtAuthenticationFilter`, `CookieAuthCsrfFilter`) | None | Invokes `PlayerAccessStatusPort` on Chain 2 only. |

### Exact Impact on Existing `casino` Classes

1. **`WalletTransactionService` (`wallet.service`):**
   - Add `@Transactional` methods `wager(...)` and `payout(...)` using shared `players` → `wallets` lock acquisition, two-tier dedup helper, prior-`WAGER` invariant, and bounded `SELF_EXCLUDED` settlement window (`48h` default via injected `Clock`).
   - Add `@Transactional(readOnly = true)` method `findGameLedgerEntry(UUID playerId, String externalReferenceId, TransactionType type, String gameId)` acquiring **zero `FOR UPDATE` locks**: resolves wallet by `playerId` (`404 PLAYER_NOT_FOUND` if absent), queries `ledgerEntryRepository.findByWalletIdAndExternalReferenceIdAndType(...)` (via `uq_ledger_entries_wallet_ext_ref_type`), and verifies `entry.gameId.equals(gameId)` — returning `404 LEDGER_ENTRY_NOT_FOUND` on absence or `gameId` mismatch (leak-free).
   - Wrap internal DB transaction entry (`wager`, `payout`, and `findGameLedgerEntry`) with a Resilience4j semaphore **`Bulkhead`** capping concurrent internal DB transactions at **`60%` of HikariCP `maximum-pool-size`** (rejecting excess with retryable `503 SERVICE_UNAVAILABLE` so internal bursts cannot starve player auth/login/self-exclusion pool connections, `TM-M1`).
   - Sync lock-order Javadocs across `WalletTransactionService`, `SelfExclusionTransactionService`, `PlayerRepository`, and `WalletRepository`.
2. **`Wallet`, `LedgerEntry`, `TransactionType` (`wallet.domain`):**
   - Add `WAGER`, `PAYOUT` to `TransactionType`.
   - Add `applyDebit(BigDecimal, Instant)` (shared by `WITHDRAWAL` and `WAGER` with defensive `balance >= amount` check) and `applyCredit(BigDecimal, Instant)` (or keep `applyDeposit` + add `applyPayout`).
   - Add `@Nullable String externalReferenceId` and `@Nullable String gameId` to `LedgerEntry` and `WalletTransactionResponse`.
3. **`LedgerEntryRepository` (`wallet.repository`):**
   - Add `Optional<LedgerEntry> findByWalletIdAndExternalReferenceIdAndType(UUID walletId, String externalReferenceId, TransactionType type)`.
4. **`RateLimitFilter` & Post-Auth Internal Rate Limiting (`shared.web` / `wallet`, `TM-M1`, `TM-M2`):**
   - **Edge/Ingress block (mandatory deployment guardrail, `TM-M1`):** Public ingress / reverse proxy MUST block `/v1/internal/**` completely so internal wallet endpoints are reachable only over the private service network.
   - **`RateLimitFilter` (per-IP):** Add `GET /.well-known/jwks.json` at **`120 req/min` per IP** (`TM-M2`). Do **not** apply per-IP rate limiting to `/v1/internal/wallets/**` (game services share internal container/pod IPs).
   - **Post-auth per-`serviceId` rate limit (`TM-M1`):** Apply separate fixed-window counters per verified `serviceId` for `WAGER` (`600 req/min` default), `PAYOUT` (`600 req/min` default), and `LOOKUP` (`600 req/min` default), emitting `RateLimit-Limit`, `RateLimit-Remaining`, `RateLimit-Reset` and returning `429 RATE_LIMIT_EXCEEDED` with `Retry-After` when exceeded—so a burst of `WAGER` or reconciliation `LOOKUP` calls can never exhaust `PAYOUT` settlement capacity.
   - **Request body cap (`TM-M1`):** Enforce **`<= 8 KB` (`8192` bytes)** maximum request payload size on `/v1/internal/wallets/**` before JSON deserialization (`413 PAYLOAD_TOO_LARGE`).
5. **`GlobalExceptionHandler` (`shared.error`, `TM-H5`):**
   - Existing `55P03`/`40P01` → `503 Service Unavailable` handlers remain unchanged and protect `WAGER`/`PAYOUT` automatically.
   - **Add `@ExceptionHandler(MethodArgumentTypeMismatchException.class)`**, **`@ExceptionHandler(MissingRequestHeaderException.class)`**, and **`@ExceptionHandler(MissingServletRequestParameterException.class)`** returning **`400 VALIDATION_ERROR`** with static, leak-free detail (never echoing rejected parameter values or Java type names).
   - Ensure `CasinoException` for `SELF_EXCLUDED` on internal `WAGER` sets `clearRefreshCookie = false`.
6. **`CorrelationIdFilter` (`shared.web`, `TM-L3`):**
   - Validate incoming `X-Correlation-Id` against `^[A-Za-z0-9._-]{1,128}$`; generate a fresh UUID if missing or invalid.
7. **`SensitiveHeaderObservationFilter` (`shared.web`, `TM-M3`):**
   - Extend sensitive key-substring redaction beyond `cookie` and `authorization` to also strip any key containing **`token`**, **`secret`**, **`jwt`**, or **`password`**.
8. **`SecurityConfig` & `JwtAuthenticationFilter` (`shared.security`, `TM-H3`, `TM-M5`):**
   - Remove `@Component` from `JwtAuthenticationFilter`; construct both `JwtAuthenticationFilter` and `InternalServiceJwtAuthenticationFilter` inside `SecurityConfig`.
   - Register always-on Chain 1 (`/v1/internal/**`, CORS disabled, `no-store`, `anonymous` disabled, `enabled=false` → `denyAll()`) and Chain 2 (`requestMatchers("/v1/internal/**").denyAll()`, `anyRequest().hasRole("PLAYER")`, `GET /.well-known/jwks.json` `permitAll()`, explicit `authenticationEntryPoint` & `accessDeniedHandler` on both chains, safe `DispatcherType.ERROR`).
9. **`ArchitectureRulesTest`, JaCoCo & Pitest (`TM-H3`, `TM-L2`):**
   - All existing ArchUnit rules remain green (including `SEC-1`: no raw `request.getRequestURI()` in security/filter classes).
   - **Add three new ArchUnit fitness rules in Slice 0 (`TM-L2`):**
     1. No `Filter` class in `..shared.security..` may be annotated with `@Component` or `@Service` (`TM-H3`).
     2. Classes in `..security..` must use injected `Clock` (never `Instant.now()` / `LocalDate.now()`).
     3. `InternalWalletController` (any controller under `/v1/internal/**`) must **not** depend on `AuthenticatedPlayer`.
   - **Coverage gate expansion (`TM-L2`):** Add **`com.gnovoab.casino.shared.security.*`** to `gatedPackageIncludes` in `build.gradle.kts` (JaCoCo ≥ 85% line / 80% branch, verified non-vacuous by `verifyJacocoScope`) and to Pitest `targetClasses` (≥ 80% mutation score), alongside `player.*` and `wallet.*`.

---

## 5. Observability & `slot-engine` Client Resilience Policy

### Observability (`casino`, `TM-M3`)
- **Tracing:** Propagate W3C Trace Context (`traceparent`/`tracestate`) and validated `X-Correlation-Id` end-to-end from `slot-engine` → `casino`. Attach low-cardinality span attributes: `wallet.operation` (`WAGER`/`PAYOUT`/`LOOKUP`), `wallet.game_id` (allowlisted or sentinel), `wallet.caller_service` (verified or sentinel), `wallet.idempotent_replay` (`true`/`false`), `wallet.replay_source` (`idempotency_record`/`permanent_ledger`), `wallet.settled_while_self_excluded` (`true`/`false`).
- **Bounded-Cardinality Metrics (`TM-M3`):**
  - Counter `casino.wallet.game_transactions.total` & Timer `casino.wallet.game_transactions.duration` tagged strictly by `{operation, outcome, game_id, caller_service}`.
  - Counter `casino.wallet.payout_anomaly.total` tagged strictly by `{reason, caller_service, game_id}` (`reason ∈ {window_expired, wager_not_found, game_mismatch, self_excluded_settlement, high_multiplier}`).
  - **Tag hygiene:** Populate `caller_service` and `game_id` **only** from verified, startup-configured allowlist values; on rejected requests use fixed sentinels (`"unauthenticated"`, `"unauthorized"`, `"invalid"`). **Never** attach `playerId`, `externalReferenceId`, or `jti` as metric tags.
  - Alert if `outcome=replayed_permanent` > 0 (signals a retry occurred past the 24h window).
- **Structured Audit Log Allowlist (`TM-M3`):**
  - Every internal wallet operation (`WAGER`, `PAYOUT`, `LOOKUP`) emits one structured ECS JSON audit record containing **only** fields from this allowlist:
    `serviceId`, `jti`, `gameId`, `externalReferenceId`, `transactionId`, `transactionType`, `outcome`, `replaySource`, `settledWhileSelfExcluded`, `correlationId`, `traceId`, `spanId`.
  - Never log raw JWTs, `Authorization` headers, player PII, or raw SQL. Log expected `4xx` rejections at `INFO`, `503` lock timeouts / bulkhead rejections at `WARN` (exception class name only).

### `slot-engine` Outbound Wallet Client Policy (`skills/backend/resilience-patterns.md`)
- **Separate Resilience4j instances:** `wallet-wager`, `wallet-payout`, and `wallet-lookup` (prevents `WAGER` shedding or reconciliation lookups from starving `PAYOUT` settlement).
- **Decorator order:** `CircuitBreaker` (outer) → `Retry` (inner) → `Bulkhead` (`@ConcurrencyLimit` per replica, bounded below HikariCP capacity) → timed `RestClient` call. Configure `ignoreExceptions: [CallNotPermittedException]` on `Retry` as defense-in-depth.
- **Timeouts:**
  - Connect timeout: `1s`.
  - Read timeout: `3s` for synchronous player-facing `WAGER`; `6s` (> `casino`'s `5s` `lock_timeout`) for asynchronous sweeper `PAYOUT` and `GET /ledger-entries` reconciliation calls so `casino` deterministically surfaces `503` before the client times out.
- **Retries:** Up to **3 retries (4 total attempts)** with exponential backoff (`200ms`, multiplier `2`, jitter `0.5`, max `2s`) **strictly** on transient failures: `502`, `503`, `504`, `429` (honoring `Retry-After`), connect errors, and read timeouts. **Never retry** `400`, `401`, `403`, `404`, `409`, `413`, `422`.
  - Every write retry sends the exact deterministic `Idempotency-Key` (`wager:{roundId}` / `payout:{roundId}`) and `externalReferenceId` (`{roundId}`).
- **Circuit Breaker:** `slidingWindowSize: 20`, `minimumNumberOfCalls: 20`, `failureRateThreshold: 50%`, `waitDurationInOpenState: 30s`, `permittedNumberOfCallsInHalfOpenState: 3`. Ignore `4xx` business responses (`400`, `403`, `404`, `409`, `413`, `422`) so insufficient funds, self-excluded players, or `404 LEDGER_ENTRY_NOT_FOUND` lookups never trip the breaker.
- **Ambiguous Outcome Rule on `WAGER` (`skills/backend/resilience-patterns.md`, `add_readonly_lookup`):**
  - Explicit `403`/`422`/`400`/`503` (after retries) or connection refused → guaranteed **not** debited → transition `game_rounds` to `FAILED`.
  - Read timeout / mid-response socket reset after synchronous retries exhaust → outcome is **unknown** → transition `game_rounds` to `WAGER_UNKNOWN` (keeping the player's active-round guard intact) and let the reconciliation sweeper call **`GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={roundId}&type=WAGER&gameId={gameId}`** first (instead of blindly re-POSTing `WAGER`):
    - **`200 OK`:** `WAGER` committed → proceed to single-commit RNG resolution and `PAYOUT` settlement (if `totalWin > 0`).
    - **`404 LEDGER_ENTRY_NOT_FOUND`:** `WAGER` definitely did **not** commit → transition `game_rounds` to `FAILED` without debiting (eliminating surprise late debits).
    - **`503` / `429` / network error:** Keep `WAGER_UNKNOWN` and retry on sweeper backoff (alert at 1h, halt at 20h → `RECONCILIATION_REQUIRED`).
- **Reconciliation Sweeper Thresholds (Strictly `< 24h`):**
  - Poll interval: `30s` with per-round exponential backoff (`30s` → `1m` → `2m` → `5m` → `15m` cap).
  - **Alert threshold (`WARN`):** Stuck in `PAYOUT_PENDING` or `WAGER_UNKNOWN` for **> 1 hour**.
  - **Auto-retry halt (`ERROR` / manual ops escalation):** Halt automatic retries at **20 hours** (`status = RECONCILIATION_REQUIRED`), giving a 4-hour buffer before `casino`'s 24h `idempotency_records` purge and 28 hours before `casino`'s 48h `SELF_EXCLUDED` payout window expires—while `casino`'s permanent `uq_ledger_entries_wallet_ext_ref_type` index guarantees safe manual replay even past 24 hours.

### External Dependency Degradation Matrix

| Dependency | Failure Mode (Slow / Down / Stale) | Degradation / Handling |
| --- | --- | --- |
| `casino` PostgreSQL (`casino` internal) | Lock timeout (`55P03`), deadlock (`40P01`), bulkhead full, or DB down | Fail fast with `503 SERVICE_UNAVAILABLE` (transaction rolled back, zero tombstone); client retries with same `Idempotency-Key` (or retries `GET` lookup). |
| `casino` `POST /v1/internal/wallets/{playerId}/wagers` (`slot-engine` client) | `503`/`429`/down/circuit open → fail fast (`503` to player, mark `FAILED`); read timeout → mark `WAGER_UNKNOWN` for sweeper reconciliation | Fail closed (never spin without confirmed `WAGER`); ambiguous timeouts reconciled read-only via `GET /ledger-entries` (`200` → resolve/settle, `404` → `FAILED`). |
| `casino` `GET /v1/internal/wallets/{playerId}/ledger-entries` (`slot-engine` sweeper) | `503`/`429`/down/circuit open | Keep round in `WAGER_UNKNOWN` and retry on exponential backoff (alert at 1h, halt at 20h → `RECONCILIATION_REQUIRED`). |
| `casino` `POST /v1/internal/wallets/{playerId}/payouts` (`slot-engine` client) | Slow/down/circuit open/`429` | Degraded async settlement: persist `PAYOUT_PENDING`, return round outcome to UI with pending-settlement indicator, reconcile via sweeper (alert at 1h, halt at 20h). |
| `casino` `GET /.well-known/jwks.json` (`slot-engine` client) | Slow/down while valid key cached → serve from in-memory cache; down with no cached key or unknown `kid` → fail closed (`503`) | Stale-cache tolerance within key lifetime; fail closed when signature cannot be cryptographically verified. |

---

## 6. Incremental Implementation Plan (Slice 0 Breakdown)

1. **`S0-A` — Schema, Domain & JWKS (`casino`):**
   - Add `V3__wallet_game_contract.sql`, extend `TransactionType`, `LedgerEntry`, `Wallet`, `WalletTransactionResponse`, and `LedgerEntryRepository` (all existing Phase 1 tests remain green).
   - Add `RsaJwk` DTO, `JwtService` startup modulus parity check, deterministic `kid` thumbprint, precomputed JWKS + `ETag` (`If-None-Match` → `304 Not Modified`), and `GET /.well-known/jwks.json` (`Cache-Control: public, max-age=300, stale-while-revalidate=60`, `120 req/min` IP rate limit, unauthenticated non-GET → `401` / authenticated non-GET → `405`).
2. **`S0-B` — Hardened Internal Service Auth & Dual-Chain Security (`casino`):**
   - Implement `InternalServiceJwtProperties` (`keys: Map<kid, pem>`, mutually-exclusive `allowedGameIds`, optional per-service amount caps, fail-fast startup checks), `InternalServiceJwtService` (4096B guard, strict `ObjectMapper`, `RS256`/`kid`/no-`crit`, single-String `aud`, integer `iat`/`exp`/`nbf`, UUID `jti`), and `InternalServiceJwtAuthenticationFilter`.
   - Remove `@Component` from `JwtAuthenticationFilter`; wire always-registered Chain 1 (`@Order(1)`, CORS disabled, `no-store`, `anonymous` disabled, `enabled=false` → `denyAll()`) and Chain 2 (`@Order(2)`, `/v1/internal/**` `denyAll()`, `anyRequest().hasRole("PLAYER")`, both entry points + access-denied handlers, safe `DispatcherType.ERROR`).
   - Expand `SensitiveHeaderObservationFilter`, `CorrelationIdFilter` validation, `GlobalExceptionHandler` (`MethodArgumentTypeMismatchException`, `MissingRequestHeaderException`, `MissingServletRequestParameterException`), 3 new ArchUnit rules, and JaCoCo/Pitest `shared.security.*` coverage gates.
3. **`S0-C` — Transactional `WAGER` / `PAYOUT`, Read-Only Lookup, Abuse Controls, Internal Controller & OpenAPI Wiring (`casino`):**
   - Implement `WalletService` / `WalletTransactionService` `wager`, `payout`, and `@Transactional(readOnly = true)` `findGameLedgerEntry` (`GET /v1/internal/wallets/{playerId}/ledger-entries`) with pre-DB `allowedGameIds` & strict regex validation (no `.trim()`), per-service caps, post-auth per-`serviceId` separate `WAGER`/`PAYOUT`/`LOOKUP` rate limits (`600 req/min` each), Resilience4j semaphore bulkhead (`60%` HikariCP pool), `<= 8 KB` body cap, two-tier dedup, prior-`WAGER` invariant, exhaustive Java 21 `switch (player.getStatus())`, 48h `SELF_EXCLUDED` payout window (`422 PAYOUT_WINDOW_EXPIRED`), leak-free `404 LEDGER_ENTRY_NOT_FOUND` on absent or cross-`gameId` lookups, bounded Micrometer tags, `payout_anomaly` metric, and structured audit log allowlist.
   - Wire `springdoc` `GroupedOpenApi` exclusion for `/v1/internal/**` aligned with `casino/openapi-internal-wallet.yaml` and `casino/openapi-phase-1.yaml`.
   - Verify with Testcontainers concurrency tests (simultaneous `WAGER` + `SelfExclusion`, concurrent duplicate `WAGER`/`PAYOUT`, >24h expired-record replay, `48h` expired `SELF_EXCLUDED` payout, `55P03` lock timeout, read-only lookup hit/miss/cross-`gameId` `404`/unauthorized `gameId` pre-DB `403`/`DEPOSIT` `400`, and dual-chain security negative tests).

---

## 7. Confirmed Decisions & Operational Assumptions

- **Confirmed by Code Owner (2026-12-16):**
  1. `rs256_service_jwt`: Per-service RS256 service JWTs with multi-key (`kid`) rotation and exact mutually-exclusive `allowedGameIds` (over static API keys).
  2. `tiered_bounds`: Game wallet bounds of `0.01` min, `10,000.00` global max wager, `1,000,000.00` global max payout, with optional lower per-service caps (distinct from player `DEPOSIT`/`WITHDRAWAL` `1.00–10,000.00`).
  3. `split_internal_spec`: Dedicated `casino/openapi-internal-wallet.yaml` for internal endpoints and JWKS, keeping `casino/openapi-phase-1.yaml` focused on player-facing APIs (plus `WAGER`/`PAYOUT` enum values for transaction history).
  4. `add_readonly_lookup`: Add read-only `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId=...&type=WAGER|PAYOUT&gameId=...` (zero `FOR UPDATE` locks, pre-DB `allowedGameIds`, leak-free `404 LEDGER_ENTRY_NOT_FOUND`, separate per-`serviceId` lookup rate budget) so game-service sweepers can reconcile `WAGER_UNKNOWN` timeouts without risking surprise late debits.
- **Operational Assumptions:**
  - Each game round produces at most one `WAGER` and zero-or-one `PAYOUT` per `(wallet_id, external_reference_id)`. Future multi-hand/split games will either aggregate settlement per round or assign per-leg `externalReferenceId` values (each backed by its own `WAGER` leg).
  - `casino` and `slot-engine` clocks stay within 30 seconds of UTC (NTP/Docker host clock).
  - Public edge / ingress reverse proxies explicitly block `/v1/internal/**` in all non-local environments (`TM-M1`).
