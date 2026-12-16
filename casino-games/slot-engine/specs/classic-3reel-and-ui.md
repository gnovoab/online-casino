# Feature Specification (SDD) — `classic-3reel` Gameplay, Lobby Activation & PixiJS Frontend Integration

**Role:** Business Analyst (`agents/01-discovery/business-analyst.md`)  
**Project:** `online-casino / casino-games/slot-engine` (with Lobby catalog activation in `casino`)  
**Capability IDs:** `REQ-UI-001` – `REQ-UI-005`  
**Scope:** Slice 1 (`classic-3reel` Game UI, `casino` Lobby `launchPath` Activation & React ↔ PixiJS Integration)  
**Date:** 2026-12-16  
**Status:** Ready for Product Design, API Design & QA Review  
**Related Documents:** [`../requirements-phase-1.md`](../requirements-phase-1.md), [`../concept-brief.md`](../concept-brief.md), [`slot-round-lifecycle.md`](slot-round-lifecycle.md), [`math-pack-and-verification.md`](math-pack-and-verification.md), [`../../../casino/specs/site-and-lobby.md`](../../../casino/specs/site-and-lobby.md), [`../../../casino/design/ui-spec.md`](../../../casino/design/ui-spec.md)

---

## 1. Overview & Business Goal

### 1.1 Business Goal
Deliver the first playable game in **`online-casino`**: **`classic-3reel`** (Classic 3-Reel Fruit Slot), launched seamlessly by an authenticated `ACTIVE` player from the `casino` Lobby into a lazy-loaded `/games/slots/:gameId` route inside `casino/frontend`. The UI must render a crisp, unique PixiJS canvas experience driven strictly by `slot-engine`'s server-authoritative `steps[]` script, while preserving `ADR-005` session security, strict CSP compliance (`no unsafe-eval`, `no unsafe-inline`), WebGL resilience, and WCAG 2.2 AA accessibility.

---

## 2. `classic-3reel` Gameplay Rules & Script Playback — `REQ-UI-001`

### 2.1 Core Gameplay Rules (`classic-3reel` v1.0.0)
- **Grid:** 3 reels × 3 visible rows (`defaultReelHeights = [3, 3, 3]`).
- **Fixed Paylines (5 Lines):** All 5 paylines are always active on every spin (`costInCredits = 5`):
  1. Line 1 — Middle horizontal row (`[1, 1, 1]`)
  2. Line 2 — Top horizontal row (`[0, 0, 0]`)
  3. Line 3 — Bottom horizontal row (`[2, 2, 2]`)
  4. Line 4 — Top-left to bottom-right diagonal (`[0, 1, 2]`)
  5. Line 5 — Bottom-left to top-right diagonal (`[2, 1, 0]`)
- **Winning Evaluation:** Server evaluates each of the 5 fixed paylines left-to-right according to the certified `classic-3reel` v1.0.0 Math Pack paytable (exact symbol set, 3-of-a-kind / any-BAR / cherry rules, and exact target RTP finalized during Slice 1 Math Discovery & Ceremony). Multiple winning paylines on the same spin sum into `totalWin` (capped at `maxWinCapInCredits`).
- **Bet Tiers:** Player selects from the game's configured `coinValuesMinorUnits` (defaulting to `defaultCoinValueMinorUnits`); UI clearly displays both the selected total bet (`coinValue × 5`, formatted to 2 decimal places in `PLAY` credits) and the live wallet balance.
- **Paytable & Info Drawer/Modal:** Accessible at any time from the game HUD; displays:
  - All symbols and their payouts scaled dynamically to the player's currently selected bet,
  - Visual diagram/table of the 5 fixed paylines,
  - Theoretical RTP and active `mathVersion` returned by `GET /v1/slots/classic-3reel/config`,
  - Clear **"For-Fun Play-Money (`PLAY` Credits) Only — No Real Money"** notice.

### 2.2 Server-Authoritative `steps[]` Script Playback
- PixiJS is strictly a **stateless event-script player** for the ordered `steps[]` array returned by `slot-engine`:
  1. `SPIN_LAND`: Animates reel spin and settles each reel sequentially onto the exact 3×3 symbol matrix returned by the backend.
  2. `PAYLINE_WIN` (zero or more): Highlights winning payline geometry, animates winning symbols, and displays line win amount and running round win total.
  3. `ROUND_COMPLETE` (or terminal step): Finalizes win presentation and signals React via bridge event that playback has completed.
- PixiJS MUST NEVER compute payouts, roll symbols locally, or mutate wallet balance state.

---

## 3. `casino` Lobby Activation & `launchPath` Contract — `REQ-UI-002`

- **Catalog Activation (`GET /v1/lobby/games`):**
  - Replace the Phase 1 `slot-classic` (`COMING_SOON`) placeholder item in `casino`'s Lobby catalog with **`classic-3reel`**:
    - `gameId`: `"classic-3reel"`
    - `name`: `"Classic 3-Reel"` (or final Product Designer title, free of trademarks)
    - `category`: `CASINO_GAME`
    - `status`: `AVAILABLE`
    - `description`: Concise human-readable description of the 3-reel, 5-payline play-money slot.
    - `launchPath`: `"/games/slots/classic-3reel"`
  - Add an **additive, nullable `launchPath`** property (`string | null`) to `GameCatalogItem` in `casino`'s Lobby response and OpenAPI schema:
    - Populated with an internal SPA route path (e.g., `"/games/slots/classic-3reel"`) when `status == AVAILABLE`.
    - `null` for all `COMING_SOON` games (`hi-low`, `roulette`, `blackjack`, `virtual-*`).
- **Lobby & Route Access Rules (Aligning With `casino/specs/site-and-lobby.md`):**
  - **Guest in Lobby:** Sees `classic-3reel` listed as `AVAILABLE`; clicking **Play** prompts **Log In / Register** (`AC-SITE-2`) and does not mount the PixiJS game route.
  - **Active Player in Lobby:** Clicking **Play** on `classic-3reel` navigates to `item.launchPath` (`/games/slots/classic-3reel`). `COMING_SOON` items remain non-launchable.
  - **Direct URL Navigation (`/games/slots/:gameId`):**
    - Unauthenticated Guest → redirected/prompted to Log In (preserving return path).
    - Authenticated `ACTIVE` Player with unknown `:gameId` → clean "Game Not Found" state with a **Back to Lobby** button (no crash, no blank canvas).

---

## 4. Lazy Route, Shared Auth, Authoritative Balance & Recovery — `REQ-UI-003`

### 4.1 Lazy-Loaded Route & Shared `ADR-005` Session
- The `/games/slots/:gameId` route is mounted inside `casino/frontend` using **code-splitting / lazy loading**, importing isolated game modules from `casino-games/slot-engine/frontend/` so visitors on the public Lobby, Login, Register, and Wallet pages never download PixiJS bundles.
- The route reuses `casino/frontend`'s single `ADR-005` authentication layer:
  - Single in-memory RS256 Bearer JWT (never persisted to `localStorage` or `sessionStorage`),
  - Shared `navigator.locks` zero-grace token refresh coordinator,
  - Shared `BroadcastChannel` cross-tab session synchronization.

### 4.2 Authoritative Wallet Balance & No Fabricated Credits
- **Direct Balance Fetch:** On route mount and after settlement/manual refresh, React fetches the authoritative wallet balance directly from `casino`'s `GET /v1/wallets/me` (never proxied through `slot-engine`).
- **During Spin & Settlement:**
  - Once `POST /v1/slots/{gameId}/rounds` confirms `WAGER`, React updates displayed balance to `balanceAfterWager`.
  - Once `status == SETTLED` (`balanceAfterPayout != null`), React updates displayed balance to `balanceAfterPayout` (and keeps the shared `casino/frontend` header balance synchronized).
  - While `status == PAYOUT_PENDING` (`balanceAfterPayout == null`), React MUST display `balanceAfterWager` alongside a clear pending-win indicator — it MUST NEVER add `totalWin` into the displayed wallet balance before `casino` confirms settlement.

### 4.3 Spin Lifecycle, Bounded `PAYOUT_PENDING` Polling & `/rounds/latest` Recovery
- **Idempotency & Double-Click Guard:**
  - React generates one fresh client `Idempotency-Key` per user spin intent, disables Spin and bet-change controls while the spin request or animation is active, and reuses the same `Idempotency-Key` only if retrying the exact same spin intent after a transient network failure.
  - On `202 Accepted` / `409 ROUND_IN_PROGRESS` (returning `roundId` and `Retry-After`), React does **not** mint a new `Idempotency-Key`; it polls `GET /v1/slots/{gameId}/rounds/{roundId}` respecting `Retry-After`.
  - On `422 INSUFFICIENT_FUNDS`, React displays a clear non-blocking message with a link to the **Wallet** (to deposit play-money credits) and re-enables bet selection / Spin.
- **Bounded `PAYOUT_PENDING` Polling:**
  - When a round is in `PAYOUT_PENDING`, React animates the winning outcome (or snaps on refresh recovery), displays a non-blocking **"Payout settling…"** indicator, keeps Spin disabled while the active round settles, and polls `GET /v1/slots/{gameId}/rounds/{roundId}` on a bounded backoff schedule (e.g., `1s → 2s → 4s → 5s`, capped at a finite maximum duration such as `60s`).
  - When polling observes `SETTLED`, React updates balance to `balanceAfterPayout`, clears the pending banner, announces settlement to screen readers, and re-enables Spin.
  - If the bounded polling budget is exhausted while still `PAYOUT_PENDING`, React stops automatic polling, displays a reassuring **"Settlement is taking longer than usual — your win is saved. Refresh status or check Wallet shortly."** notice with a manual **Refresh Status** action.
- **Clean Refresh / Re-Entry Recovery (`GET /v1/slots/{gameId}/rounds/latest`):**
  - On route mount (after config loads), React calls `GET /v1/slots/{gameId}/rounds/latest`:
    - `204 No Content`: Display default initial reel preview grid; Spin ready.
    - `SETTLED`: Snap PixiJS immediately to the round's final 3×3 symbol grid and display last-win summary **without re-animating** the already-completed spin; Spin ready.
    - `PAYOUT_PENDING`: Snap PixiJS immediately to the round's final 3×3 symbol grid, show the winning summary and **"Payout settling…"** banner, keep Spin disabled, and resume bounded polling on `GET /v1/slots/{gameId}/rounds/{roundId}`.
    - `INITIATED` or `WAGER_UNKNOWN`: Display **"Completing previous spin…"** state, keep Spin disabled, and perform bounded polling on `GET /v1/slots/{gameId}/rounds/{roundId}`.
    - `FAILED` or `RECONCILIATION_REQUIRED`: Display clean ready state (with subtle non-blocking info notice if `RECONCILIATION_REQUIRED`) and allow the player to place a new spin.

---

## 5. Typed React ↔ PixiJS Bridge, WebGL Recovery & Session Teardown — `REQ-UI-004`

### 5.1 Typed Bridge Contract
React and PixiJS communicate strictly through a minimal, strongly typed lifecycle bridge:
- `mount(container, initialConfig)`: Initializes the PixiJS renderer/canvas inside `container` using the loaded game config and `prefers-reduced-motion` flag.
- `sendCommand(command)`: Dispatches typed commands from React to PixiJS (e.g., `SNAP_GRID`, `PLAY_STEPS`, `SKIP_ANIMATION`, `SET_REDUCED_MOTION`, `SET_MUTED`, `RESIZE`).
- `onEvent(handler)`: Subscribes React to typed events emitted by PixiJS (e.g., `READY`, `STEP_PLAYED`, `PLAYBACK_COMPLETE`, `WEBGL_CONTEXT_LOST`, `WEBGL_CONTEXT_RESTORED`, `RENDER_ERROR`).
- `destroy()`: Synchronously halts all animation tickers, detaches DOM/WebGL listeners, destroys textures/buffers/renderer, and removes the canvas.

### 5.2 `webglcontextlost` Recovery
- The PixiJS layer MUST listen for WebGL `webglcontextlost` (calling `preventDefault()` so restoration is permitted) and `webglcontextrestored` events and emit corresponding typed bridge events to React.
- On context loss: React pauses spin initiation and shows a clean, non-crashing **"Graphics context interrupted — restoring display…"** overlay while preserving canonical round state in React memory.
- On context restoration (or user-triggered canvas re-mount): PixiJS re-initializes and receives `SNAP_GRID` with the canonical React grid state—never re-submitting a spin or losing a pending round.

### 5.3 Immediate Teardown on `LOGOUT` / `SELF_EXCLUDED`
- Triggered by **either**:
  1. `BroadcastChannel` emitting `LOGOUT` or `SELF_EXCLUDED` from another browser tab, OR
  2. `slot-engine` returning `403 SELF_EXCLUDED` (proxied from `casino` `WAGER`), OR
  3. `casino`'s `GET /v1/wallets/me` or token refresh returning `403 SELF_EXCLUDED` / `401` session expiration.
- **Required Immediate Actions:**
  1. Cancel all in-flight polling timers and abort pending non-mutating requests.
  2. Call `bridge.destroy()` immediately to tear down the PixiJS canvas, tickers, and WebGL resources.
  3. Clear in-memory auth state and (when `403 SELF_EXCLUDED` originated in this tab) broadcast `SELF_EXCLUDED` on `BroadcastChannel` so all other open tabs tear down simultaneously.
  4. Navigate away from `/games/slots/:gameId` to the public Lobby / Responsible Gambling notice (showing non-promotional Responsible Gambling support information on `SELF_EXCLUDED`).

---

## 6. Strict CSP & WCAG 2.2 AA Accessibility — `REQ-UI-005`

### 6.1 Strict Content Security Policy (CSP)
- The PixiJS bundle and runtime shader compilation MUST execute cleanly under a strict Content-Security-Policy with:
  - **No `'unsafe-eval'`** in `script-src`,
  - **No `'unsafe-inline'`** in `script-src`.
- Mandatory Slice 1 verification: the production Vite build serving `/games/slots/classic-3reel` MUST render and complete spins with zero CSP console violations under strict CSP headers.

### 6.2 WCAG 2.2 AA Accessibility
- **Screen-Reader Live Regions (`aria-live`):**
  - `aria-live="polite"` region announces spin initiation, reel outcome summary (winning paylines or no win), win amount, pending-settlement resolution, and updated play-money balance.
  - `aria-live="assertive"` region announces blocking errors (`INSUFFICIENT_FUNDS`, `ACTIVE_ROUND_IN_PROGRESS`, `SELF_EXCLUDED`, graphics context loss).
- **Full Keyboard Operability:**
  - Every interactive control (Bet decrease/increase, **Spin**, Paytable/Rules modal, Mute/Audio toggle, Back to Lobby, Manual Refresh when visible) is reachable via `Tab` with visible focus indicators (`>= 3:1` contrast) and operable via `Enter` / `Space`.
  - Paytable/Rules modal traps focus while open, closes on `Escape`, and restores focus to its trigger button.
- **`prefers-reduced-motion` Support:**
  - Automatically detects `prefers-reduced-motion: reduce` (and respects live OS setting changes); replaces fast spinning reel blur, rapid flashing, and celebratory particle bursts with short, calm transitions or instant grid snaps plus clear static win highlights.
- **Visual Contrast & Non-Color-Only Indicators:**
  - Text contrast `>= 4.5:1`; interactive controls and focus outlines `>= 3:1`.
  - Winning paylines are indicated by line numbers, geometry outlines, and a textual win breakdown—never by color alone.

---

## 7. Acceptance Criteria (Given-When-Then)

### AC-UI-1: `casino` Lobby Exposes `classic-3reel` as `AVAILABLE` With `launchPath`
- **Given** a visitor or player loads the public Lobby (`GET /v1/lobby/games`)
- **When** the catalog response is returned
- **Then** `slot-classic` is replaced by `classic-3reel` with `status = AVAILABLE`, `category = CASINO_GAME`, and `launchPath = "/games/slots/classic-3reel"`
- **And** all remaining `COMING_SOON` games return `launchPath = null` without breaking existing Lobby clients.

### AC-UI-2: Guest Access Protection & Authenticated Launch From Lobby
- **Given** an unauthenticated Guest views the Lobby or navigates directly to `/games/slots/classic-3reel`
- **When** they click **Play** on `classic-3reel` or load the route directly
- **Then** they are prompted/redirected to **Log In / Register** and no PixiJS game canvas is mounted
- **And given** an authenticated `ACTIVE` Player clicks **Play** on `classic-3reel` in the Lobby
- **Then** the SPA navigates to `/games/slots/classic-3reel`, lazy-loads the PixiJS slot route, fetches config (`GET /v1/slots/classic-3reel/config`), fetches balance directly from `casino` (`GET /v1/wallets/me`), and fetches latest round (`GET /v1/slots/classic-3reel/rounds/latest`).

### AC-UI-3: Unknown Game Route Handled Gracefully
- **Given** an authenticated `ACTIVE` Player navigates to `/games/slots/unknown-slot`
- **When** `GET /v1/slots/unknown-slot/config` returns `404 GAME_NOT_FOUND`
- **Then** the UI renders an accessible "Game Not Found" state with a **Back to Lobby** link and does not crash or leak stack traces.

### AC-UI-4: Lazy Bundle Isolation & Shared `ADR-005` Auth
- **Given** the production Vite bundle of `casino/frontend`
- **When** a user visits the public Lobby, Login, Register, or Wallet routes
- **Then** the PixiJS slot engine chunk is NOT eagerly downloaded
- **And when** an authenticated player plays `/games/slots/classic-3reel` across an access-token expiry boundary
- **Then** the route reuses `casino/frontend`'s in-memory JWT and `navigator.locks` refresh coordinator seamlessly without storing any token in `localStorage` or `sessionStorage`.

### AC-UI-5: End-to-End Spin, Bet Selection, Paytable & `steps[]` Playback
- **Given** an authenticated `ACTIVE` Player on `/games/slots/classic-3reel` with balance `100.00`
- **When** the Player selects an allowed coin value, opens the Paytable/Rules modal (seeing payouts scaled to that bet, the 5 paylines, theoretical RTP, `mathVersion`, and the for-fun play-money notice), closes the modal, and activates **Spin**
- **Then** Spin and bet controls lock while in-flight, React sends `POST /v1/slots/classic-3reel/rounds` with a fresh `Idempotency-Key`, PixiJS plays the backend-returned `steps[]` script (`SPIN_LAND` → `PAYLINE_WIN` if winning → `ROUND_COMPLETE`), the header and HUD balance update to `balanceAfterPayout`, and controls re-enable upon playback completion.

### AC-UI-6: Double-Click & In-Flight `ROUND_IN_PROGRESS` Guard
- **Given** a Player activates **Spin** on `/games/slots/classic-3reel`
- **When** the user clicks **Spin** rapidly multiple times while the request is in flight
- **Then** only one `POST /v1/slots/classic-3reel/rounds` request is sent per spin intent
- **And if** a network retry returns `202` / `409 ROUND_IN_PROGRESS` with `roundId` and `Retry-After`
- **Then** React polls `GET /v1/slots/classic-3reel/rounds/{roundId}` rather than minting a new `Idempotency-Key`.

### AC-UI-7: `PAYOUT_PENDING` Never Fabricates Balance & Polls Within Bounded Budget
- **Given** `POST /v1/slots/classic-3reel/rounds` returns `status = PAYOUT_PENDING`, `totalWin = 10.00`, `balanceAfterWager = 99.00`, `balanceAfterPayout = null`
- **When** the UI processes the response
- **Then** the displayed wallet balance shows `99.00` (never `109.00`), a non-blocking **"Payout settling…"** indicator is displayed, Spin remains disabled, and React polls `GET /v1/slots/classic-3reel/rounds/{roundId}` with bounded backoff
- **And when** a subsequent poll returns `status = SETTLED` with `balanceAfterPayout = 109.00`
- **Then** the displayed balance updates to `109.00`, the pending indicator clears, and Spin re-enables
- **And when** the bounded polling budget is exhausted while still `PAYOUT_PENDING`
- **Then** automatic polling stops cleanly and displays a reassuring status banner with a manual **Refresh Status** button.

### AC-UI-8: Clean Refresh Recovery via `GET /rounds/latest`
- **Given** a Player refreshes the browser on `/games/slots/classic-3reel`
- **When** `GET /v1/slots/classic-3reel/rounds/latest` returns a previously `SETTLED` round
- **Then** PixiJS snaps directly to that round's final 3×3 symbol grid without re-animating the spin, and Spin is immediately ready
- **And when** `/rounds/latest` returns a `PAYOUT_PENDING` round
- **Then** PixiJS snaps to that round's final grid, shows the winning summary + **"Payout settling…"** indicator, keeps Spin disabled, and resumes bounded polling on `GET /v1/slots/classic-3reel/rounds/{roundId}`.

### AC-UI-9: `422 INSUFFICIENT_FUNDS` Prompts Wallet Action Cleanly
- **Given** a Player with balance `0.50` attempts a `1.00` spin on `classic-3reel`
- **When** `slot-engine` returns `422 INSUFFICIENT_FUNDS`
- **Then** an accessible error message informs the player of insufficient play-money credits, provides a direct link to `/wallet`, leaves balance unchanged at `0.50`, and re-enables bet selection so the player can lower their bet or deposit play-money credits.

### AC-UI-10: Typed Bridge Lifecycle & `webglcontextlost` Recovery
- **Given** the PixiJS canvas is mounted via the typed bridge (`mount`, `sendCommand`, `onEvent`, `destroy`)
- **When** the browser fires a `webglcontextlost` event on the canvas
- **Then** the bridge emits `WEBGL_CONTEXT_LOST`, React pauses new spins and displays a non-crashing recovery overlay while preserving canonical round state
- **And when** `webglcontextrestored` fires (or the canvas re-mounts)
- **Then** PixiJS restores cleanly and snaps to the canonical React symbol grid via `SNAP_GRID` without re-submitting any spin.

### AC-UI-11: Immediate Teardown on Proxied `403 SELF_EXCLUDED` & Cross-Tab `BroadcastChannel` Events
- **Given** a Player is actively viewing `/games/slots/classic-3reel` with a mounted PixiJS canvas (and optionally active polling)
- **When** either `POST /v1/slots/classic-3reel/rounds` returns `403 SELF_EXCLUDED`, OR another tab broadcasts `LOGOUT` or `SELF_EXCLUDED` via `BroadcastChannel`
- **Then** React immediately cancels all polling timers, invokes `bridge.destroy()` to release the PixiJS/WebGL canvas, clears in-memory auth state, broadcasts `SELF_EXCLUDED` across tabs (if triggered locally by `403`), and redirects away from the game route to the public site (displaying the non-promotional Responsible Gambling support notice on `SELF_EXCLUDED`).

### AC-UI-12: Strict CSP Compliance (`no unsafe-eval`, `no unsafe-inline`)
- **Given** `/games/slots/classic-3reel` is served with a strict Content-Security-Policy omitting `'unsafe-eval'` and `'unsafe-inline'` in `script-src`
- **When** the route mounts, compiles PixiJS shaders, and executes a complete spin animation
- **Then** the game renders and animates with zero CSP errors or blocked script/eval violations.

### AC-UI-13: WCAG 2.2 AA Accessibility (`aria-live`, Keyboard Controls, `prefers-reduced-motion`)
- **Given** an authenticated Player operates `/games/slots/classic-3reel` using only a keyboard and/or screen reader, or with `prefers-reduced-motion: reduce` enabled
- **When** the Player changes bet size, opens/closes the Paytable modal, and triggers a spin
- **Then** all controls are keyboard-reachable with visible focus rings, `Escape` closes the modal and restores focus, `aria-live` regions announce spin outcome, winning lines, and updated balance, color is never the sole indicator of wins, and `prefers-reduced-motion: reduce` replaces intense reel motion/flashing with calm transitions or instant snaps.

### AC-UI-14: Frontend Quality Gates Pass (`npm run check`)
- **Given** the `casino/frontend` route integration and `casino-games/slot-engine/frontend/` PixiJS UI modules are implemented
- **When** `npm run check` runs
- **Then** OpenAPI schema drift check (including `GameCatalogItem.launchPath` and `slot-engine` types), Prettier, ESLint (`--max-warnings=0`), TypeScript `tsc --noEmit`, Vitest (≥ 80% V8 coverage), and Vite production build all pass with zero warnings or errors.
