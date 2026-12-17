# UI Specification — `classic-3reel` (Classic 3-Reel Fruit Slot)

**Role:** Product Designer / Frontend Developer author (`agents/02-design/product-designer.md`, `agents/03-build/frontend-developer.md`)
**Project:** `online-casino / casino-games/slot-engine` (mounted in `casino/frontend` at `/games/slots/:gameId`)
**Capability IDs:** `REQ-UI-001` – `REQ-UI-005`
**Design Tokens:** [`tokens.json`](tokens.json)
**Bridge Contract:** [`bridge-contract.md`](bridge-contract.md) (normative React ↔ PixiJS contract)
**Source Specs:** [`../specs/classic-3reel-and-ui.md`](../specs/classic-3reel-and-ui.md) (`AC-UI-1`–`AC-UI-14`), [`../specs/slot-round-lifecycle.md`](../specs/slot-round-lifecycle.md), [`../specs/math-pack-and-verification.md`](../specs/math-pack-and-verification.md), [`../requirements-phase-1.md`](../requirements-phase-1.md), [`../concept-brief.md`](../concept-brief.md), [`../architecture.md`](../architecture.md), [`../../../casino/design/ui-spec.md`](../../../casino/design/ui-spec.md), [`../../../casino/design/tokens.json`](../../../casino/design/tokens.json), [`../../../casino/specs/site-and-lobby.md`](../../../casino/specs/site-and-lobby.md)
**Date:** 2026-12-17
**Status:** **Ready for `frontend-developer` consumer review** (WI-SE-011 / WI-SE-012). Implements `REQ-UI-001`–`REQ-UI-005` and satisfies every `AC-UI-1`–`AC-UI-14`. Wire field naming remains subject to the `openapi.yaml` published by `api-designer` (WI-SE-003); see §14.

---

## 1. Product Visual Direction & Token Consumption

### 1.1 Unique Classic 3-Reel Fruit Slot Direction — "Emerald Orchard Cabinet"

The game has its own identity inside the shared `casino` shell: an **emerald-orchard cabinet** (deep bottle-green surface ladder, warm ivory type, brass/amber highlights, fruit-market symbol tiles) rather than a copy of the navy/gold Lobby theme. No photography, external images, licensed assets, or trademarked visual motifs. The look is built from tokens, shapes, typography, and token-composed gradients only (strict CSP; §8).

| Element | Visual treatment | Non-color cue |
| --- | --- | --- |
| **Route shell** | Reuses `casino/frontend` `<Shell>` (sticky header, `PLAY-MONEY ONLY · 18+` badge, footer play-money disclaimer). Route content sits on `color.surface.canvas` with maximum width `game.layout.pageMaxWidth` (`72rem`) and responsive padding from shared spacing tokens. | Existing shell landmarks and skip link. |
| **Cabinet** | A single raised `color.surface.primary` panel with `color.border.strong` edge and `radius.xl`, containing the title row, HUD, reel board, and controls. A subtle `linear-gradient(135deg, color.surface.primary, color.brand.subtle)` band frames the title row; no text sits directly on the gradient outside verified pairings. | Heading — one `<h1>` per route. |
| **Reel board** | 3 reels × 3 visible rows (`3×3`), framed by `color.reel.frame`; cells use `color.reel.cell`, cell dividers `color.reel.gridLine` (`3.6:1` on cell), radius `radius.md`. Winning cells use `color.reel.cellWin` + `color.reel.winOutline` and carry a `WIN` label. | Cell boundary + symbol label; winning outline + `WIN` text. |
| **Symbols** | Original clean-room fruit-slot glyph language (fruit, bell, bar-motif, clover, seven-like motif as defined by the Math Pack `symbols[]`/`presentation`). Rendered as custom vector graphics in PixiJS using `color.symbolPalette`; **each symbol also draws a distinct shape AND its short label/initial** so no symbol or win is conveyed by color alone. | Distinct shape + label. |
| **Paylines** | Five fixed paylines. Each line has a distinct `color.payline.line1`–`line5` stroke **and** a numbered badge (`1`–`5`) plus distinct stroke style/vertex markers. Payline geometry is drawn only during highlights/win presentation; the paytable diagram shows all five numbered lines. | Line number + geometry + text breakdown. |
| **Typography** | Shared Inter stack for UI; `tabular-nums` for balance, bet, win, RTP and all amounts. Game title `scale.2xl`/`weight.semibold`, section headings `scale.xl`/`lg`; no heading falls back to browser default. | Semantic headings. |
| **Motion language** | Mechanical, calm cabinet feel: reel settle, outline reveal, brass win badge; no rapid flashing, no strobing, no screen shake, no celebratory particle bursts. Reduced motion switches to instant snaps/calm fades (§10). | Static win outlines/labels under reduced motion. |
| **Play-money notice** | Visible on the page and inside the Paytable/Rules modal: **"For-Fun Play-Money (`PLAY` Credits) Only — No Real Money"**. | Text, not color. |

### 1.2 Token consumption rules

- All slot styling consumes generated CSS custom properties from [`tokens.json`](tokens.json) (`--slot-3reel-*`) plus shared shell tokens from [`casino/design/tokens.json`](../../../casino/design/tokens.json) (`--casino-*`). Raw hex colors, ad-hoc pixel values, and inline styles are forbidden in `casino-games/slot-engine/frontend/` feature modules.
- `casino/design/tokens.json` is **not modified** by this work item; the slot theme is independent and derived.
- Typography, spacing, radii, elevation, z-index, breakpoints and motion durations align with the casino token schema; the token file's `game` section fixes grid constants, layout widths, touch-target sizes, animation timings and bounded polling constants (`pollBackoffMs`, `pollBudgetMs`).
- `color.contrastPairings` in `tokens.json` records every measured WCAG pairing, including the two explicit conventions: `disabled.text` on `disabled.bg` (inactive-component exemption) and `border.subtle` on `surface.canvas` (decorative divider, never a control boundary).
- Symbol-to-palette mapping: `classic-3reel` maps each `config.symbols[]` entry deterministically to a `color.symbolPalette` swatch by index/role, preserving a unique shape and label per `symbolId`/`symbol.label`. It must stay correct if the Math Pack symbol IDs change during WI-SE-005.

---

## 2. Lobby Activation, Routing & Access (`REQ-UI-002`, `AC-UI-1`–`AC-UI-4`)

### 2.1 Lobby catalog item & card (`AC-UI-1`)

`GET /v1/lobby/games` replaces the Phase 1 `slot-classic` `COMING_SOON` placeholder with:

| Field | Required value |
| --- | --- |
| `gameId` | `"classic-3reel"` |
| `name` | `"Classic 3-Reel"` |
| `category` | `"CASINO_GAME"` |
| `status` | `"AVAILABLE"` |
| `description` | Concise play-money description (e.g., *"Classic 3-reel fruit slot with 5 fixed paylines. For-fun PLAY credits only."*). Free of third-party trademarks. |
| `launchPath` | `"/games/slots/classic-3reel"` |

`launchPath` is additive and nullable (`string | null`) on `GameCatalogItem`. Every `COMING_SOON` item (`hi-low`, `roulette`, `blackjack`, `virtual-*`) MUST return `launchPath = null`. Existing Lobby clients that ignore `launchPath` remain backward-compatible.

Card behavior in `casino/frontend` Lobby (`GameCard` / `LobbyPage` conventions):

- Render `classic-3reel` with the existing card structure (`name` as `<h2>`, category eyebrow, `Available` badge in `status.successBg`/`status.successText`, description, CTA `Button`).
- **Guest** sees the `AVAILABLE` card and **Play Classic 3-Reel** CTA. Clicking opens the existing Guest Auth `Modal` ("Sign in to play Classic 3-Reel") and does **not** mount the game route or download the PixiJS module. The modal's **Log In** link MUST target `/login?returnTo=%2Fgames%2Fslots%2Fclassic-3reel` (validated relative `returnTo`); **Create Account** targets `/register` (or register with the same safely encoded `returnTo` if the existing Register flow supports it; otherwise `/register`). The current `GuestPlayModal` hardcodes `returnTo=%2F`; WI-SE-010/011 must pass `item.launchPath` for available games instead of the hardcoded lobby root.
- **Authenticated `ACTIVE` Player** clicking **Play Classic 3-Reel** navigates via SPA router to `item.launchPath` (`/games/slots/classic-3reel`).
- `COMING_SOON` items (and any item whose `launchPath` is `null` or not a safe internal route) remain non-launchable with the existing disabled **Coming Soon** button and helper text.
- Navigating to a `launchPath` that is missing/unsafe (protocol-relative, absolute URL, backslash, non-`/games/slots/` route) must never navigate off-origin; ignore the malformed path and treat the card as unavailable. Only same-origin paths beginning with `/games/slots/` are accepted.

### 2.2 Guest & direct URL access (`AC-UI-2`)

- **Unauthenticated Guest loading `/games/slots/classic-3reel` directly:** the route is wrapped in the existing `ProtectedRoute` guard. It renders the shared route `Skeleton` during `ADR-005` bootstrap and then navigates to `/login?returnTo=%2Fgames%2Fslots%2Fclassic-3reel` (validated `returnTo`). **No PixiJS bridge is constructed and no `<canvas>` is mounted** while unauthenticated. After successful login, the player lands on `/games/slots/classic-3reel`.
- **Authenticated `ACTIVE` Player loading `/games/slots/classic-3reel`:** route mounts, fetches `GET /v1/slots/classic-3reel/config`, fetches `GET /v1/wallets/me` directly from `casino`, fetches `GET /v1/slots/classic-3reel/rounds/latest` (after config loads), lazy-loads the `classic-3reel` game module, and connects the bridge (§2.4).
- **Self-excluded / expired session:** `ProtectedRoute` redirects; any active route teardown follows §7.
- `returnTo` validation reuses `casino/frontend`'s `safeReturnTo` rules from `casino/design/ui-spec.md` §2.1 (relative single-slash same-origin only; reject `//`, absolute URLs, `javascript:`, backslashes, auth routes).

### 2.3 Lazy route & shared `ADR-005` session (`AC-UI-4`)

- Add `/games/slots/:gameId` as a **lazy-loaded** protected route inside `casino/frontend`'s router (`ProtectedRoute` child). The route shell is imported with `React.lazy`/dynamic `import()`; the PixiJS game module under `casino-games/slot-engine/frontend/` (PixiJS runtime + classic-3reel skin) is a separate dynamic `import()` loaded only after `/config` returns `200`, so:
  - public Lobby, Login, Register, Wallet, Profile, Responsible Gambling, and Self-Exclusion routes never eagerly download the PixiJS/slot chunk;
  - an unknown `gameId` returning `404 GAME_NOT_FOUND` renders the Game Not Found state without loading PixiJS.
- While the lazy route chunk loads (after auth), render the shared `Skeleton` card with `aria-busy="true"`; no blank screen.
- The route reuses `casino/frontend`'s single `ADR-005` auth layer without duplication: in-memory RS256 Bearer JWT (`sessionStore`), zero `localStorage`/`sessionStorage` token persistence, shared `navigator.locks` (`casino-auth-refresh`) zero-grace refresh coordinator, and shared `casino-auth` `BroadcastChannel` events (`logged-out` / `self-excluded` mapped to the spec terms `LOGOUT` / `SELF_EXCLUDED`, see §7). All slot-engine calls go through the existing `apiRequest` client, inheriting transparent 401 refresh and the shared 403 `SELF_EXCLUDED`/`GAMSTOP_EXCLUDED` wipe + broadcast. The current `apiRequest` attaches `X-Casino-Client: web` only when the caller supplies `headers`; every slot-engine route call MUST explicitly pass `{ headers: { "X-Casino-Client": "web" } }` (or the shared client must be changed to send it by default in WI-SE-011).
- `slot-engine` calls use `/v1/slots/{gameId}/...` same-origin, so the existing Vite `/v1` proxy and production edge routing apply unchanged. Wallet balance calls use `/v1/wallets/me` directly through the same client; never proxy balance through `slot-engine`.
- Generated OpenAPI types for `slot-engine` are wired into the route adapter (WI-SE-011); `npm run check`'s drift check covers `casino/openapi-phase-1.yaml` (`GameCatalogItem.launchPath`) and the slot-engine OpenAPI schema (`AC-UI-14`).

### 2.4 Route mount sequence

On entering `/games/slots/:gameId` as an authenticated `ACTIVE` player:

1. **Parse `gameId`** from the route param. Set route phase `LOADING`.
2. **Start config + wallet requests concurrently:** `GET /v1/slots/{gameId}/config` and `GET /v1/wallets/me` (through the shared API client, with `AbortController`s registered for teardown).
   - Config `200` → store immutable config snapshot. Config `404 GAME_NOT_FOUND` → enter **GAME_NOT_FOUND** (§4.9), no bridge, no latest call, no PixiJS import.
   - Config `401` → shared refresh; if refresh fails → shared session-expired handling (banner + `/login?returnTo=...`). Config `403 SELF_EXCLUDED` → §7 teardown. Config network/`5xx` → degraded **Load Error** state with `Retry` and `Back to Lobby` (never blank/crash).
   - Wallet `200` → store authoritative `wallet.balance`/`currency` (display `PLAY`); wallet `401`/`403` handled by shared client/teardown; wallet network/`5xx` → non-blocking wallet warning with `Retry` (HUD balance shows `— PLAY` until available); gameplay may continue once config + latest succeed because round responses also carry explicit balance fields.
3. **After config `200`, call `GET /v1/slots/{gameId}/rounds/latest`** (in parallel with the dynamic import of the `classic-3reel` frontend module).
   - `204` → canonical state `NO_ROUND` (initial preview).
   - Any round → normalize and apply §4.6 recovery table.
   - `401`/`403` handled as above; network/`5xx`/`429` → degraded **Recovery Check Failed** state: show warning *"We couldn't check your previous spin. Retry status to continue."* with `Retry` (re-fetch latest) and `Back to Lobby`; keep **Spin disabled** until latest resolves successfully (fail-safe against colliding with an active round).
4. **Render route shell** (cabinet, HUD, accessible grid mirror) and initialize the bridge on the empty board container (§6, [`bridge-contract.md`](bridge-contract.md) §2): subscribe `onEvent` → `await bridge.mount(container, initialConfig)` with `gridDimensions`, `paylines`, `symbols`, `presentation`, `reducedMotion`, `muted` (initial `muted` = `audio.defaultMuted`, `true`). The bridge transitions to `ready` **before** dispatching `READY`, so commands issued inside the `READY` handler are accepted and processed FIFO; `mount()` resolves after `READY` dispatch. Register `ResizeObserver` and `matchMedia('(prefers-reduced-motion: reduce)')` listener.
5. **On `READY` (or after `await mount()`):** send `RESIZE` with measured container size, then `SNAP_GRID` with the canonical grid (commands issued synchronously in the `READY` handler are accepted FIFO, so `RESIZE` precedes `SNAP_GRID`):
   - `NO_ROUND` / `FAILED` / `RECONCILIATION_REQUIRED` → `IDLE_PREVIEW` grid (§4.1);
   - `SETTLED` / `PAYOUT_PENDING` → recovered final grid from `SPIN_LAND` with winning-payline highlights from `PAYLINE_WIN` steps;
   - `INITIATED` / `WAGER_UNKNOWN` → `IDLE_PREVIEW` grid (no steps exist yet) while showing `Completing previous spin…`.
6. **Start bounded polling** if the latest round is `PAYOUT_PENDING`, `INITIATED`, or `WAGER_UNKNOWN` (§4.4, §4.6).
7. **Announce** the ready/recovery state through the live regions (§9.2).
8. If config or latest is still loading, the route renders a `Skeleton`/`aria-busy="true"` loading state and does not mount the PixiJS bridge until config `200` (and the game module import succeeds). If the module fails to load, show a recoverable `Load Error` banner with `Retry` and `Back to Lobby`.

---

## 3. Screen Layout & Component Inventory

### 3.1 Page shell integration

The route renders inside `casino/frontend`'s `<Shell>` (`<header>`, `<main id="main-content">`, `<footer>`). It must preserve:

- the shared skip link (`Skip to main content`);
- the persistent header `PLAY-MONEY ONLY · 18+` badge, navigation, and live header balance badge (synchronized per §5.3);
- the footer play-money disclaimer;
- exactly one `<h1>` in `<main>`: **Classic 3-Reel**;
- zero promotional chrome if the user is redirecting to a compliance state (`SELF_EXCLUDED`/`LOGIN` navigation handled by shared routes).

The slot route content container uses `game.layout.pageMaxWidth` (`72rem`) instead of the casino narrow `40rem` reading cap so the 3×3 board and HUD fit side-by-side on desktop. At `< breakpoints.lg` (`1024px`) they stack vertically.

### 3.2 Layout wireframe (desktop ≥ `breakpoints.lg`)

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│ [Shell header: Lobby · Responsible Gambling · balance · Wallet · Profile]    │
├──────────────────────────────────────────────────────────────────────────────┤
│ ┌─ Cabinet ────────────────────────────────────────────────────────────────┐ │
│ │ [← Back to Lobby]                    [Paytable & Rules] [Mute audio]      │ │
│ │ Classic 3-Reel                            PLAY-MONEY ONLY · 18+           │ │
│ │ For-Fun Play-Money (PLAY Credits) Only — No Real Money                    │ │
│ │                                                                           │ │
│ │  Balance                                   ┌──────────────────────────┐   │ │
│ │  100.00 PLAY                               │      3 × 3 reel board    │   │ │
│ │                                            │      (PixiJS canvas)     │   │ │
│ │  Bet per spin                              │      Line 1 badge etc.   │   │ │
│ │  [−] 1.00 PLAY [+]                         └──────────────────────────┘   │ │
│ │  0.20 coin × 5 fixed lines                                                │ │
│ │                                                                           │ │
│ │  [        SPIN        ]                    Win summary / result text       │ │
│ │                                            Line 1: Cherry ×3  0.50 PLAY   │ │
│ │  [status banner / error banner / Refresh Status when present]             │ │
│ └───────────────────────────────────────────────────────────────────────────┘ │
├──────────────────────────────────────────────────────────────────────────────┤
│ [Shell footer: For-fun play-money platform ...]                             │
└──────────────────────────────────────────────────────────────────────────────┘
```

**Layout rules:**

- **Top row:** `Back to Lobby` link (secondary/ghost button style) left; `Paytable & Rules` and `Mute audio` buttons right. Wraps to two rows at `< breakpoints.sm`; all controls retain `game.layout.touchTargetPrimary` (`44px`) minimum height.
- **Title block:** `<h1>Classic 3-Reel</h1>` + eyebrow/name from config (display name is config-driven, fallback `Classic 3-Reel`), persistent play-money notice text. No promotional claims.
- **HUD/Board grid:** on `≥ breakpoints.lg`, two columns: HUD/controls column (`minmax(14rem, 1fr)`) and reel board (`game.layout.boardMaxWidth` `34rem`, `aspect-ratio: 1 / 1`, capped by container). On narrower viewports, board first then HUD, or HUD summary then board then controls; the DOM/focus order remains §9.3. The board canvas fills its container; the bridge receives `RESIZE` from `ResizeObserver`.
- **Controls:** `Decrease bet` and `Increase bet` icon+label buttons flank the bet readout; `Spin` is the primary brass button (`brand.primary`, `text.inverse` label) full-width on narrow viewports. `Paytable & Rules` and `Mute audio` are secondary/ghost buttons.
- **Result area:** visible last-result summary (win breakdown or *No win this spin.*) and pending/exhausted banners; on narrow screens it sits directly below the board/controls.
- **Accessible DOM mirror:** adjacent visually hidden (`sr-only`) semantic grid and result summary (§9.4) so screen readers can inspect the 3×3 grid and result independently of canvas rendering.

### 3.3 HUD controls & exact labels

| Control | Element / type | Visible label / accessible name | State & behavior |
| --- | --- | --- | --- |
| Back to Lobby | `<Link>` styled as secondary button, to `/` | `Back to Lobby` | Always enabled. Leaving mid-round is allowed; the server round remains recoverable via `/rounds/latest`. Teardown of bridge on unmount is synchronous (§7 / bridge contract §7). |
| Paytable & Rules | `<button type="button">`, `aria-haspopup="dialog"`, `aria-expanded` | Visible `Paytable & Rules`; triggers modal | Always enabled except when route fatal/load error (not rendered). Opens DOM `Modal`; focus trap/Escape/restore (§3.5, §9.3). |
| Mute audio | `<button type="button" aria-pressed={muted}>` | `Mute audio` (constant accessible name; `aria-pressed` true = muted) | Initial `muted` is `audio.defaultMuted` (`true`) on every route mount; state is in-memory per mount only (no persistence across reload/remount). Toggling updates state and sends `SET_MUTED { muted }`. Remains enabled in all gameplay states. |
| Balance | Non-focusable readout (`output`/`dl`), `tabular-nums`, inside polite announcement updates | Label `Balance`; value `{formatted} PLAY` (e.g., `100.00 PLAY`) | Updates per §5.3. While unavailable: `— PLAY`. Never shows `totalWin` added until `balanceAfterPayout`. |
| Bet decrease | `<button type="button">` | `Decrease bet` | Decrements one step in `coinValuesMinorUnits` (sorted ascending); disabled at lowest tier **and** while bet changes are locked (spin in flight, playback active, polling/recovery active, `PAYOUT_PENDING`, context lost, modal open/inert). |
| Bet readout | Non-focusable readout; announces changes politely | Label `Bet per spin`; value `{totalBet} PLAY`; helper `{coinValue} coin × {costInCredits} fixed lines` (e.g., `1.00 PLAY`, `0.20 coin × 5 fixed lines`) | `totalBetMinorUnits = coinValueMinorUnits * costInCredits`; formatted `PlayMoney` with 2 decimals + ` PLAY`. |
| Bet increase | `<button type="button">` | `Increase bet` | Increments one step; disabled at highest tier **and** under the same locks as Bet decrease. |
| Spin | `<button type="button">` primary | Visible `Spin`; accessible name `Spin, total bet {totalBet} PLAY`; while in flight `Spinning…` + `aria-busy="true"` + disabled | Enabled only when route ready, config/latest loaded, no active round/pending settlement, not playing, not context lost, not teardown. Native `disabled` while locked. |
| Refresh Status | `<button type="button">` secondary, rendered only in exhausted-poll banner | `Refresh Status` | Enabled when visible and no manual refresh request is in flight; `loading`/`aria-busy` while fetch runs; triggers one `GET /rounds/{roundId}` (§4.5). |
| Go to Wallet | `<Link>` in `INSUFFICIENT_FUNDS` banner | `Go to Wallet` | Navigates to `/wallet`. Always keyboard-focusable. |
| Modal Close | `<button type="button">` in modal header/footer | `Close` | Closes modal; Escape also closes; restores focus to `Paytable & Rules`. |

### 3.4 Reel board rendering & accessible mirror

- **Canvas host:** `<div className="slot-board" ref={containerRef} aria-hidden="true">`; PixiJS appends one `<canvas>` inside. The board has a `color.surface.primary`/`color.reel.frame` frame with a visible border (`color.border.strong`) and `radius.lg`. A decorative `aria-hidden` heading/label is not used; visible heading is the page `<h1>`.
- **Grid mirror (DOM, screen-reader accessible, visually hidden):** `<section class="sr-only" aria-labelledby="slot-grid-title">` with `<h2 id="slot-grid-title">Reel grid</h2>` and a `<table>` with a `<caption>` such as `Current 3 by 3 reel grid`; columns `Reel 1`, `Reel 2`, `Reel 3`; rows `Row 1`–`Row 3`; cells contain `symbol.label` (with symbol id visually hidden or in `title`/text for disambiguation). The table updates whenever React receives a grid (`SNAP_GRID`/round response) and is **not** a live region (avoid noisy table announcements); announcements use §9.2.
- **Visible result summary (DOM):**
  - After `PLAYBACK_COMPLETE` or recovery snap, render `<section aria-labelledby="slot-result-title">` with `<h2 id="slot-result-title">Spin result</h2>`:
    - Winning round: `<ul>` of winning lines: `Line {n}: {symbolLabel} ×{matchCount} — {lineWinFormatted} PLAY`; then `<p>Total win: {totalWinFormatted} PLAY</p>`.
    - Zero-win round: `<p>No win this spin.</p>`.
    - Pending round: `Payout settling…` banner (§4.4).
    - No round yet: `<p>Ready to spin.</p>`.
  - The canvas also draws numbered line badges, geometry, and win labels; the visible DOM summary is the textual win breakdown required by `AC-UI-13`.
- **Idle preview grid:** deterministic decorative 3×3 preview built from config without RNG: fill every cell with the first `config.symbols[0]` (or a config-derived `presentation.previewGrid` if present and valid), explicitly not a round outcome. Visible result area shows `Ready to spin.`; accessible grid caption says `Idle reel preview — no round played yet`. `SNAP_GRID` `presentation: "IDLE_PREVIEW"` draws this grid. It is never announced as a spin result.
- **Win highlight rules:** every `PAYLINE_WIN` step draws the payline in its `color.payline.lineN` (mapped by payline index/ID order from config, stable), a numbered badge `1`–`5`, an outline around winning cells, and a `WIN` text label on each winning cell. Winning cells that participate in multiple paylines show all applicable line numbers (e.g., `1·3`). This guarantees non-color-only indication even in grayscale/forced colors.

### 3.5 Paytable & Rules modal

Use the shared `Modal` primitive (focus trap, `role="dialog"`, `aria-modal="true"`, `aria-labelledby`, `Escape`, focus restore) styled with slot tokens (`surface.primary`, `border.strong` edge, `surface.overlay` scrim, `radius.lg`, `elevation.lg`, `zIndex.modal`). It is a DOM modal, never drawn in canvas. Title: **Paytable & Rules**.

Content order (exact sections):

1. **Current bet summary:** *"Current bet: {totalBet} PLAY ({coinValue} coin × {costInCredits} fixed paylines)"*. Payouts below are dynamically scaled to the **currently selected bet**: `scaledPay = payInCredits × selectedCoinValueMinorUnits` minor units, formatted 2 decimals + ` PLAY`. If the player changes bet, reopening the modal reflects the new bet; bet controls are inert while the modal is open.
2. **Symbols & Payouts:** one row/card per entry in `config.symbols` (in config order), showing the symbol tile/glyph/label and every matching `config.paytable` entry for that symbol (`matchCount`, e.g., `3 × Cherry — 12.50 PLAY`). Show only `PAYLINE`-scope entries for `classic-3reel`; if a symbol has no payline entry it is shown as a non-paying/decorative symbol. Include the scaling note: *"Payouts are shown for your selected coin value of {coinValue} PLAY. All 5 paylines are always active; line wins are multiplied by your coin value."*
3. **Paylines (5 fixed):** numbered list/table and 3×3 diagram for every entry in `config.paylines`:
   - show line number badge (`1`–`5` matching `paylineId` order), rows e.g. `Line 1 — rows [1, 1, 1] (middle row)`, `Line 2 — rows [0, 0, 0] (top row)`, `Line 3 — rows [2, 2, 2] (bottom row)`, `Line 4 — rows [0, 1, 2] (top-left to bottom-right)`, `Line 5 — rows [2, 1, 0] (bottom-left to top-right)`.
   - Draw a small 3×3 diagram per line with the path and line number **plus** the coordinate text; never color-only.
   - Text: *"All 5 fixed paylines are active on every spin."*
4. **Game information:**
   - *"Theoretical RTP: {targetRtpBps / 100 formatted to 2 decimals}%"* (e.g., `96.00%`),
   - *"Math version: {config.mathVersion}"* (e.g., `1.0.0`),
   - *"Mechanic: Fixed paylines (3×3 grid, 5 fixed paylines)"* (from config `mechanicType`/grid).
5. **Mandatory notice:** **"For-Fun Play-Money (`PLAY` Credits) Only — No Real Money"** and supporting line *"PLAY credits have no cash value."*
6. **Modal actions:** `Close` button; set `initialFocusRef` to `Close` (or otherwise ensure `Close` is the first focusable control) so initial focus lands on it. `Escape` closes (this modal performs no API mutation; always closes). On close, focus returns to the exact `Paytable & Rules` trigger button. On viewports `< breakpoints.sm`, modal is near-full-screen with internal vertical scrolling, `max-width: 100%`, and zero horizontal page overflow; paylines tables use a focusable scroll region (`tabIndex={0}`, `aria-label="Paylines table"`) or stack into cards.

### 3.6 Banner / notice placement

- A visual status area sits directly below the controls (and above the result summary on mobile) for `PAYOUT_PENDING`, exhausted-poll, `Completing previous spin…`, degraded/network errors, `RECONCILIATION_REQUIRED` info, wallet unavailable warning, and `RECONCILIATION_REQUIRED`/`FAILED` notices. Use shared `Banner` visual tokens (`status.*Bg`/`Border`/`Text`, `radius.md`) and text labels/icons; status is never color-only.
- Visible banners that duplicate text sent to the persistent live regions (§9.2) must **not** also carry `role="status"`/`role="alert"`/`aria-live` (avoid double announcements). Either render them as non-live `role="group"` with a heading/label, or use the shared `Banner` only where its `role` is the intended single announcement source and do not also write the same text to the persistent region. The required persistent live regions are always mounted in the route (§9.2).
- Overlays (WebGL context loss, fatal render error) are positioned over the board container inside the cabinet (`position: relative` host, overlay `position: absolute; inset: 0;` with solid `color.surface.primary`/`surface.overlay` and `border.strong`), contain a heading, status text, and **Reload Display** button; never block the rest of the page with a focus trap, and never cover the live regions.

### 3.7 Responsive layout & touch targets

| Viewport | Layout |
| --- | --- |
| `320px` (`breakpoints.xs`) | Single column; page padding `spacing.4`; board width 100% (`min(100%, 34rem)`), cells remain square; top row buttons wrap into two rows; HUD readouts wrap; Spin full-width; paytable modal single column with stacked payline cards; zero horizontal page scroll. |
| `640px` (`sm`) | Two-column HUD/board may begin if space allows; controls row wraps; modal max-width `min(100% - 2rem, 40rem)` with internal scroll. |
| `1024px` (`lg`) | Two-column cabinet: board `min(34rem, 55%)`, HUD/controls alongside; modal `max-width: 44rem`. |
| `1280px` (`xl`) | Page max-width `72rem`, centered; board max-width `34rem`; comfortable spacing, no oversized heroes. |

- Minimum touch target `24×24` CSS px (WCAG 2.2 AA 2.5.8); primary controls, modal buttons, bet steppers, Spin, Refresh Status, and links use `game.layout.touchTargetPrimary` (`44×44` CSS px / `spacing.11`) minimum.
- No horizontal overflow at `320px` or `400%` zoom; all content reflows without clipped controls; canvas scales with container.

---

## 4. State Matrix & Recovery (`REQ-UI-001`, `REQ-UI-003`, `AC-UI-3`, `AC-UI-5`–`AC-UI-9`)

### 4.1 Required states (layout, interaction, copy, announcements, disabled controls, transitions)

| State ID | Trigger | Layout & visible UI | Controls: enabled / disabled | Copy | Live region & politeness | Transition / exit |
| --- | --- | --- | --- | --- | --- | --- |
| **`ROUTE_LOADING`** | Route enters under `ProtectedRoute`; auth bootstrap or lazy chunk loading | Shared `Skeleton` card, `aria-busy="true"`; no canvas yet | All gameplay controls not rendered | — | No announcement beyond skeleton `aria-busy` | → `LOADING` once session active and route component runs |
| **`LOADING`** | Fetching `GET /config`, `GET /v1/wallets/me`, `GET /rounds/latest`, and lazy game module | Cabinet shell with `Skeleton` board placeholder (`aria-busy="true"`), balance `— PLAY` skeleton; board container mounted only after config `200` | Gameplay controls (`Spin`, bet steppers) are not rendered until route readiness; `Back to Lobby` link remains available | `Loading Classic 3-Reel…` (sr-only in busy region) | `aria-busy="true"`; no assertive alert | Config `404` → `GAME_NOT_FOUND`; latest failure → `RECOVERY_CHECK_FAILED`; success → `INITIAL` / recovery state per §4.6; config network fail → `LOAD_ERROR` |
| **`LOAD_ERROR`** | Config request network/`5xx`/`429` exhausted (not `404`) | Error card with heading `Couldn't load this game`, warning banner, `Retry` button, `Back to Lobby` link; no canvas | `Retry` enabled (loading while retrying); `Back to Lobby` enabled; no gameplay controls | `We couldn't load Classic 3-Reel right now. Please try again.` | Assertive (blocking load error) | Retry → `LOADING`; `Back to Lobby` → `/` |
| **`INITIAL`** | `204` latest or `FAILED`/`RECONCILIATION_REQUIRED` recovered; after mount `READY` | Board shows idle preview grid; result area shows `Ready to spin.`; balance and bet live; play-money notice visible; optional subtle info banner for `RECONCILIATION_REQUIRED` | `Spin` enabled; bet decrease/increase per tier bounds; `Paytable & Rules`, `Mute audio`, `Back to Lobby` enabled | `Ready to spin.`; if `RECONCILIATION_REQUIRED`: `Your previous spin needs a manual review. You can play a new spin.` | Polite on entry `Ready to spin.` (or info notice text) | Spin click → `SPIN_REQUEST` / `SPINNING` |
| **`SPIN_REQUEST`** | Player activates Spin; POST in flight | Spin becomes disabled with `Spinning…` + `aria-busy`; bet steppers disabled; board may show subtle loading ring without spinning the reels yet; idempotency key stored | `Spin`, bet controls disabled; `Paytable & Rules`, `Mute audio`, `Back to Lobby` enabled | Visible button `Spinning…`; polite announcement `Spin started. Total bet {totalBet} PLAY.` | Polite: `Spin started. Total bet {totalBet} PLAY.` | `200` validated/normalized → update canonical round + balance rules (§5.3), then if `SETTLED`/`PAYOUT_PENDING` play steps (`PLAYBACK_COMPLETE` → `WIN` / `ZERO_WIN` / `PAYOUT_PENDING`); `202`/`409 ROUND_IN_PROGRESS` → `ROUND_IN_PROGRESS`; `422` → `INSUFFICIENT_FUNDS`; `503 WAGER_NOT_COMMITTED` → `SPIN_NOT_COMMITTED`; `403` → §7 teardown; network/ambiguous `5xx`/`429` → `NETWORK_DEGRADED`/`SPIN_OUTCOME_UNKNOWN` |
| **`SPINNING`** | `PLAY_STEPS` accepted by bridge; playback in progress | Reels animate/settle to server grid; step-by-step payline highlights; running win display; result summary builds; reduced motion uses calm path (§10) | Spin + bet controls disabled; `Paytable & Rules`/`Mute audio`/`Back to Lobby` remain enabled | No banner; button `Spinning…` | `STEP_PLAYED` updates visual only; no live announcement per step beyond final summary; reduced-motion can announce outcome when `PLAYBACK_COMPLETE` arrives | `PLAYBACK_COMPLETE` → `WIN` (if `totalWin > 0` and `SETTLED`), `PAYOUT_PENDING`, or `ZERO_WIN`; `WEBGL_CONTEXT_LOST` → `WEBGL_LOST`; `RENDER_ERROR` fatal → `RENDER_ERROR` |
| **`WIN`** (settled winning round) | `200 SETTLED` with `totalWin > 0` (or pending later settles) and playback complete | Board final grid with winning line geometry/numbered badges and `WIN` labels; visible result summary lists each winning line and `Total win`; balance shows `balanceAfterPayout`; header synced | All controls enabled (Spin ready; bet controls enabled); unless `PAYOUT_PENDING` (see next row) | Result summary: `Line {n}: {symbolLabel} ×{count} — {lineWin} PLAY` per line; `Total win: {totalWin} PLAY`; balance `{balance} PLAY`. Polite announcement: `Win! {line summaries} Total win {totalWin} PLAY. Balance {balanceAfterPayout} PLAY.` | Polite (atomic, one combined announcement) | Next Spin → `SPIN_REQUEST`; bet change allowed and updates paytable scaling |
| **`ZERO_WIN`** (settled losing round) | `200 SETTLED` with `totalWin == 0`; playback complete | Final grid, no winning overlays; result summary `No win this spin.`; balance shows `balanceAfterPayout` (= `balanceAfterWager`); calm presentation | All controls enabled | `No win this spin.`; balance `{balanceAfterPayout} PLAY`. Polite: `No win this spin. Balance {balanceAfterPayout} PLAY.` | Polite | Next Spin or bet change |
| **`PAYOUT_PENDING`** | `200`/poll returns `status = PAYOUT_PENDING`, `balanceAfterPayout = null`; or latest recovery pending | Board final grid with win highlights; visible result summary; non-blocking banner `Payout settling…` + *"Your win is saved and will be added once settlement completes."*; balance displays `balanceAfterWager` ONLY (never `balanceAfterWager + totalWin`); header synced to post-wager balance; polling active | `Spin` **disabled**; bet decrease/increase **disabled**; `Paytable & Rules`, `Mute audio`, `Back to Lobby` enabled | Banner title: `Payout settling…`; detail: `Your win is saved and will be added once settlement completes.`; result `Total win: {totalWin} PLAY`; balance `{balanceAfterWager} PLAY`. Polite: `Total win {totalWin} PLAY. Payout settling. Balance {balanceAfterWager} PLAY.` | Polite on entry; subsequent pending polls do not re-announce unless state changes; settlement announcement below | Poll `SETTLED` → `WIN` (update balance `balanceAfterPayout`, clear banner, Spin re-enabled, announce `Payout settled. Total win {totalWin} PLAY. Balance {balanceAfterPayout} PLAY.`); budget exhausted → `POLL_EXHAUSTED`; `403` → §7; `401` → session handling |
| **`ROUND_IN_PROGRESS`** (`202`/`409 ROUND_IN_PROGRESS` in-flight) | POST retry/same-key returns `202` or `409` with `roundId` + `Retry-After`; or latest `INITIATED`/`WAGER_UNKNOWN` | Banner `Completing previous spin…`; board idle preview (no reels spinning until state resolves; `PAYOUT_PENDING`/`SETTLED` resolution snaps per §4.6); controls locked; poll using `roundId` | `Spin`, bet controls disabled; other controls enabled | `Completing previous spin…` | Polite on entry: `Completing previous spin. Spin is disabled until it finishes.` | Poll resolved `SETTLED`/`PAYOUT_PENDING` (in-session spin: play steps once; recovery: snap) → `WIN`/`ZERO_WIN`/`PAYOUT_PENDING`; `FAILED` → `INITIAL`; `RECONCILIATION_REQUIRED` → `INITIAL` with info notice; budget exhausted → `POLL_EXHAUSTED_ACTIVE`; `403` → §7 |
| **`POLL_EXHAUSTED`** (pending settlement budget 60s exhausted) | Bounded polling budget reached while still `PAYOUT_PENDING` | Board final grid + win highlights; visible result summary; warning banner with exact copy **"Settlement is taking longer than usual — your win is saved. Refresh status or check Wallet shortly."** + manual **Refresh Status** button; balance still `balanceAfterWager` | `Spin` **disabled**; bet controls **disabled** (active round remains unsettled); `Refresh Status` enabled (disabled/`aria-busy` during manual request); `Back to Lobby`, `Paytable & Rules`, `Mute audio` enabled | Exact banner: `Settlement is taking longer than usual — your win is saved. Refresh status or check Wallet shortly.`; button `Refresh Status` | Polite on entry (banner text) | Refresh Status → single `GET /rounds/{roundId}`: `SETTLED` → `WIN` (clear, update `balanceAfterPayout`, announce settlement, re-enable Spin); still `PAYOUT_PENDING` → stay `POLL_EXHAUSTED` with polite `Still settling. Your win is saved. You can refresh status again shortly.`; `RECONCILIATION_REQUIRED` → `INITIAL` with info notice; `403` → §7 |
| **`POLL_EXHAUSTED_ACTIVE`** | Budget exhausted while latest/`INITIATED`/`WAGER_UNKNOWN` still unresolved | Banner *"This spin is still confirming. Refresh status or check Wallet shortly."* + **Refresh Status**; board idle preview; controls locked | `Spin` disabled; bet controls disabled; `Refresh Status` enabled; other controls enabled | Banner: `This spin is still confirming. Refresh status or check Wallet shortly.`; button `Refresh Status` | Polite | Refresh Status fetch: terminal status handled per §4.6 and re-enables Spin if `SETTLED`/`FAILED`/`RECONCILIATION_REQUIRED`; still active → stay; `403` → §7 |
| **`INSUFFICIENT_FUNDS`** | `422 INSUFFICIENT_FUNDS` from `POST /rounds` | Non-blocking danger/warning banner with copy and direct `Go to Wallet` link to `/wallet`; balance **unchanged** (e.g., `0.50 PLAY`); bet selector and Spin re-enabled; board retains last grid/idle preview | Bet decrease/increase enabled; Spin enabled; `Go to Wallet` link; modal/mute/back enabled | Visible: `Not enough PLAY credits for this bet. Choose a lower bet or add play-money credits in your Wallet.` + link `Go to Wallet`. Assertive: `Insufficient play-money credits. Choose a lower bet or visit your Wallet to add play-money credits.` | Assertive (blocking error); focus moves to the error banner (`tabIndex={-1}`), link reachable via Tab | Player lowers bet / changes bet → banner clears on next spin or bet change; `Go to Wallet` → `/wallet`; next Spin mints a fresh `Idempotency-Key` |
| **`STALE_BET_OR_VALIDATION_ERROR`** | `400 VALIDATION_ERROR` from POST (bet no longer allowed/config changed) or `409 IDEMPOTENCY_KEY_CONFLICT` | Warning/danger banner with retry/refresh guidance; balance unchanged; re-enable bet controls/Spin after refreshing config if `400` | Bet controls enabled; Spin enabled after recovery; `Retry`/`Reload` enabled | `400`: `That bet isn't available right now. Refresh the game and try again.`; `409 IDEMPOTENCY_KEY_CONFLICT`: `We couldn't confirm that spin. Refresh the game and try again.` | Assertive | `400` → refetch config (or reload page action), reset selection to default if needed → `INITIAL`; `409` → call `/rounds/latest` and apply §4.6 |
| **`NETWORK_DEGRADED` / `SPIN_OUTCOME_UNKNOWN`** | POST network error / timeout / ambiguous `5xx` **without** the terminal `WAGER_NOT_COMMITTED` ProblemDetail marker (outcome not confirmed); `429 RATE_LIMIT_EXCEEDED`; poll transient errors | Non-blocking warning banner with `Retry` (same key for exact spin intent) or countdown for `429`; board unchanged; balance not fabricated | `Spin` disabled while spin outcome unresolved; bet controls disabled until exact intent resolved or retried (so the same key/bet is reused); `Retry` enabled / `429` disabled during `Retry-After` countdown; back/modal/mute enabled | Ambiguous `503`/network: `We couldn't confirm your spin. Retry is safe and will not spin twice.` + `Retry`; `429`: `Too many spins right now. Please wait {N} seconds before trying again.` + disabled Spin during countdown; poll transient: keep pending banner, no fabricated balance | Assertive for blocking error banner; polite when retried/cleared | `Retry` resends exact same `Idempotency-Key` + body (no new key); `200`/`202`/`409` handled normally; `429` wait then retry same key; on `401` shared refresh/expiry; `403` §7 |
| **`SPIN_NOT_COMMITTED`** (terminal persisted `FAILED` replay) | POST `/rounds` replay returns `503` RFC 7807 ProblemDetail with `errorCode = "WAGER_NOT_COMMITTED"` (persisted synthetic failure replay; round is `FAILED` and no debit occurred) | Recoverable warning banner with exact copy; board idle/last grid; balance from authoritative wallet fetch (unchanged by failed round); `Retry` is **not** a same-key retry; Spin/bet enabled for a new spin intent after `/rounds/latest` recovery (or immediately if recovery is pending) | `Spin` enabled (next click mints a fresh key); bet enabled; `Paytable & Rules`, `Mute audio`, `Back to Lobby` enabled | Visible banner: `Your previous spin could not be placed. No PLAY credits were charged. You can start a new spin.`; assertive announcement of the same message | Assertive on entry; focus moves to the banner | Stop same-key retry; clear in-flight intent; call `GET /rounds/latest` recovery (§4.6; expected `FAILED` -> ready state); never resend the same `Idempotency-Key`; next Spin mints a fresh key; never fabricate balance/outcome |
| **`WEBGL_LOST`** (`webglcontextlost`) | Bridge emits `WEBGL_CONTEXT_LOST` | Non-crashing overlay over board: **"Graphics context interrupted — restoring display…"** with `Reload Display` button; canonical round state preserved in React; board/controls otherwise remain in DOM | `Spin` disabled; bet controls disabled while context lost; `Reload Display` enabled; `Paytable & Rules` still works (DOM modal), `Mute audio`, `Back to Lobby` enabled | Exact overlay heading/body: `Graphics context interrupted — restoring display…`; button `Reload Display` | Assertive: `Graphics context interrupted — restoring display.` | `WEBGL_CONTEXT_RESTORED` → bridge ready, React sends `SNAP_GRID` canonical grid, clears overlay, polite `Display restored.`; if interrupted playback, clear playback busy after snap; poll continues; `Reload Display` → destroy + fresh bridge + `SNAP_GRID` same snapshot (never re-spin); fatal failure twice → `RENDER_ERROR` |
| **`RENDER_ERROR`** | Bridge emits `RENDER_ERROR` with `fatal: true` (or reload fails twice) | Overlay/recovery card over board: **"Graphics could not start. Reload display to continue."** with `Reload Display` and `Back to Lobby` link; no crash/stack trace; canonical state intact | `Spin` disabled; bet controls disabled; `Reload Display`/`Back to Lobby` enabled; DOM modal/mute/back work | `Graphics could not start. Reload display to continue.`; non-fatal render errors are logged safely with no user-facing blocking UI | Assertive for fatal error; polite for non-fatal recovery | Reload Display → re-mount bridge with canonical snapshot; Back to Lobby → `/`; for an already-active server round, keep canonical status polling independent of canvas while never submitting a new spin. |
| **`GAME_NOT_FOUND`** | Config returns `404 GAME_NOT_FOUND` for unknown/inactive `:gameId` | Accessible error card: `<h1>Game Not Found</h1>`, copy, primary `Back to Lobby` link to `/`; no canvas; no stack traces/PII | `Back to Lobby` only | `Game Not Found`; `We couldn't find that game. Check the Lobby for available games.`; `Back to Lobby` | Assertive (blocking route error); page focus moved to `<h1>` (`tabIndex={-1}`) on entry | `Back to Lobby` → `/`; browser back/forward follows normal router |
| **`SELF_EXCLUDED_TEARDOWN`** | `403 SELF_EXCLUDED` (POST/poll/wallet/refresh), or cross-tab `self-excluded`; or `LOGOUT`/`logged-out` / terminal `401` | Immediate teardown (§7): synchronous session-change listener cancels timers, aborts reads, and destroys bridge/removes canvas inside `wipeSession()`; shared API/session layer clears in-memory auth and owns local-403 broadcast; protected route redirects away; `/responsible-gambling` shows urgent non-promotional RG banner; `/login` shows shared signed-out/session-expired banner | All game controls unmounted immediately; no canvas | `SELF_EXCLUDED`: *"Your self-exclusion is now active. All sessions have been signed out."* (RG page `role="alert"`); `LOGOUT`: *"You were signed out in another tab. Sign in again to continue."*; expiry: *"Your session has expired. Please sign in again."* | Assertive on RG page; polite on login banner per casino ui-spec §3 | Route redirects with `replace: true`; Back cannot return to game route |
| **`MODAL_OPEN`** | `Paytable & Rules` activated | Focus-trapped `Modal` (§3.5); background inert; board still visually present but not interactive | All background controls inert/blocked; modal `Close` enabled | Modal content per §3.5 | Dialog semantics announce title; `Escape` closes | Close/Escape → focus restored to `Paytable & Rules`; state returns to prior gameplay state |

### 4.2 Double-click & in-flight `ROUND_IN_PROGRESS` guard (`AC-UI-6`)

- **Synchronous guard:** `Spin` uses a `useRef` guard (`spinGuardRef.current`) checked and set **before** any `await` and before React state updates. It also checks the current route phase (`ready`, no active round/pending, no context loss, not modal-open). Two rapid clicks/Enter/Space activations send **exactly one** `POST /v1/slots/{gameId}/rounds` per spin intent. Native `disabled` + `aria-busy` update immediately after the ref guard.
- **One key per spin intent:** mint `crypto.randomUUID()` once when the spin intent is created. The key and exact request body (`{ coinValueMinorUnits }`) are stored as the current spin intent. Reuse that exact key only for retries of the **same** intent after ambiguous transient failure (`NETWORK_DEGRADED`, `429`, generic `503 SERVICE_UNAVAILABLE`/network/timeout without the terminal marker), and never mint a new key for `202`/`409 ROUND_IN_PROGRESS`. Mint a new key only after a terminal outcome (`SETTLED`, `PAYOUT_PENDING`, `FAILED`, `INSUFFICIENT_FUNDS`, `400`, `403`, or a new intent after the prior round is resolved and bet/round state is ready). **Terminal persisted failure replay `503` with ProblemDetail `errorCode = WAGER_NOT_COMMITTED`** is not a transient failure: stop same-key retry, treat the intent as terminal failed (`SPIN_NOT_COMMITTED`), and mint a fresh key only for the next spin intent.
- **`202 Accepted` or `409 Conflict` with `errorCode = ROUND_IN_PROGRESS` and `roundId` + `Retry-After`:**
  - do **not** mint a new key; do **not** resend POST;
  - enter `ROUND_IN_PROGRESS`, lock Spin/bet, poll `GET /v1/slots/{gameId}/rounds/{roundId}` using the bounded polling schedule (§4.4), respecting `Retry-After` (use `max(backoff, Retry-After)`);
  - when the poll returns a resolved round with `steps[]` and this round has not yet been presented in this mount, present it via `PLAY_STEPS` once (or snap if reduced-motion/refresh-recovery per §4.6); apply balance rules §5.3.
- **`409 ACTIVE_ROUND_IN_PROGRESS`** (distinct key collision, e.g., another tab has an active round): treat as a blocking state, stop retries, fetch `GET /v1/slots/{gameId}/rounds/latest`, apply §4.6 recovery (likely `PAYOUT_PENDING`/`INITIATED`/`WAGER_UNKNOWN`), keep Spin disabled per recovered state, announce assertive: `An active spin is already in progress. Completing previous spin.` Do not mint another key until resolved.
- **`409 IDEMPOTENCY_KEY_CONFLICT`**: stop retry, show error copy, fetch `/rounds/latest` to recover actual state; mint a new key only for a new intent once ready.

### 4.3 API error mapping (`ProblemDetail` -> UI state)

Use the shared `apiRequest`/`ApiError` RFC 7807 handling (`errorCode`, `status`, `fieldErrors`, `retryAfterSeconds`). Never render raw stack traces, internal IDs, or PII.

| HTTP / errorCode | Applies to | UI state & action |
| --- | --- | --- |
| `404 GAME_NOT_FOUND` | config, POST, latest | `GAME_NOT_FOUND`; no canvas; `Back to Lobby`. If encountered mid-session after ready, run teardown of bridge/timers and show Game Not Found card. |
| `404 ROUND_NOT_FOUND` | poll/round fetch | Stop polling; show warning banner `We couldn't find that spin. Refreshing the game may show your latest status.` with `Retry` (re-fetch latest) and `Back to Lobby`; do not fabricate balance/win. |
| `401 UNAUTHORIZED` | any call | Shared `apiRequest` transparent refresh via `navigator.locks`; if refresh fails, shared client calls `wipeSession(false)` before throwing. The route's synchronous session-change listener cancels timers/aborts reads/destroys the bridge inside `wipeSession()` (§7) before React unmounts; `ProtectedRoute` redirects to `/login?returnTo=<encoded game path>` with the shared session-expired banner. No `SELF_EXCLUDED` broadcast. |
| `403 SELF_EXCLUDED` / `GAMSTOP_EXCLUDED` | POST/poll/wallet/refresh | Shared `apiRequest` synchronously calls `wipeSession(true)` then `broadcastAuthEvent("self-excluded")` before throwing (single local-broadcast owner). The route's synchronous session-change listener has already cancelled timers/aborted reads/destroyed the bridge inside `wipeSession()`; shared layer/AuthContext redirects to `/responsible-gambling` with assertive RG notice; route does not re-broadcast. |
| `422 INSUFFICIENT_FUNDS` | POST | `INSUFFICIENT_FUNDS` state; balance unchanged; link `/wallet`; re-enable bet & Spin; assertive announcement. |
| `400 VALIDATION_ERROR` | POST | `STALE_BET_OR_VALIDATION_ERROR`; show copy, refresh config/reload; no balance change. |
| `400` invalid `coinValueMinorUnits` (same code) | POST | Same as `400 VALIDATION_ERROR`; reset/clamp selected coin value to nearest allowed tier (or default) after config refresh. |
| `409 ROUND_IN_PROGRESS` (with `roundId`) | POST | `ROUND_IN_PROGRESS` polling; do not mint new key. |
| `409 ACTIVE_ROUND_IN_PROGRESS` | POST | Fetch `/rounds/latest`, apply §4.6; assertive announcement. |
| `409 IDEMPOTENCY_KEY_CONFLICT` | POST | Stop retry; warning/error; fetch latest; new key only for a new intent. |
| `429 RATE_LIMIT_EXCEEDED` | POST/poll/config/latest/wallet | Respect `Retry-After`; on POST keep same key and show countdown + disabled Spin; on poll continue bounded schedule within budget; on config/latest/wallet show retry warning. |
| `503 WAGER_NOT_COMMITTED` (terminal persisted `FAILED` replay; ProblemDetail `errorCode = "WAGER_NOT_COMMITTED"`, status `503`) | POST `/rounds` replay of the same key | Terminal failure replay: stop same-key retry, clear in-flight intent, show `SPIN_NOT_COMMITTED` recoverable banner, call `GET /rounds/latest` recovery (§4.6), allow fresh key only on the next spin intent, never fabricate balance/outcome. |
| `503 SERVICE_UNAVAILABLE` / network (ambiguous/transient; **no** `WAGER_NOT_COMMITTED` marker) | any | POST: preserve same key, `Retry` action safe (`SPIN_OUTCOME_UNKNOWN`), no fabricated balance; config: `LOAD_ERROR`; latest: `RECOVERY_CHECK_FAILED`; poll: keep pending state and retry within budget; wallet: non-blocking warning with `Retry`. Any `503` without the exact `WAGER_NOT_COMMITTED` ProblemDetail marker is treated as ambiguous/transient. |
| `403 GAME_ACCESS_DENIED` / `404 PLAYER_NOT_FOUND` (unexpected) | any | Non-destructive error banner with Back to Lobby; never bypass compliance/auth; stop timers; no balance fabrication. |

### 4.4 `PAYOUT_PENDING` balance rule & bounded polling (`AC-UI-7`)

**Balance rule (absolute):**

- When `POST /rounds` or a poll returns `status = PAYOUT_PENDING` with `totalWin > 0`, `balanceAfterWager != null`, `balanceAfterPayout == null`:
  - displayed HUD balance = **`balanceAfterWager`** (e.g., `99.00 PLAY` when `100.00 - 1.00`);
  - **NEVER** display `balanceAfterWager + totalWin` (not `109.00`), not even transiently;
  - show `Total win: {totalWin} PLAY` as a separate result/pending label and the `Payout settling…` banner;
  - sync header via `casino:balance-changed` after the wager-confirmed update (header refetches `/v1/wallets/me`, which reflects the debited balance while the payout is pending; it must not show a fabricated credited total).
- On poll returning `status = SETTLED` with `balanceAfterPayout != null`:
  - update displayed HUD balance to **`balanceAfterPayout`** (e.g., `109.00 PLAY`);
  - clear `Payout settling…` banner, update result summary, announce settlement politely, re-enable Spin/bet controls, dispatch `casino:balance-changed` so the shared header refreshes to the settlement balance.
- On poll returning `SETTLED` losing round, `balanceAfterPayout == balanceAfterWager`; use `balanceAfterPayout` and clear pending.

**Bounded polling algorithm (apply to `PAYOUT_PENDING`, `INITIATED`, `WAGER_UNKNOWN`, and `ROUND_IN_PROGRESS` polls):**

- Constants from `tokens.json` `game.timings`: `POLL_DELAYS_MS = [1000, 2000, 4000, 5000]` (then repeat the last `5000`), `POLL_BUDGET_MS = 60000` measured from the moment polling starts for that round (`startedAt = Date.now()`).
- On round becomes polling-eligible:
  1. If a poll loop for the same `roundId` is already active, do not start a second loop (single-flight guard).
  2. `attempt = 0`; `elapsed = now - startedAt`.
  3. Compute `baseDelay = POLL_DELAYS_MS[Math.min(attempt, POLL_DELAYS_MS.length - 1)]`.
  4. If the response/error supplied `Retry-After` (seconds, via `error.retryAfterSeconds` or response header), compute `retryDelay = retryAfterSeconds * 1000`; `delay = Math.max(baseDelay, retryDelay)`.
  5. If `elapsed + delay > POLL_BUDGET_MS`, **do not schedule another automatic poll**; enter `POLL_EXHAUSTED` (for `PAYOUT_PENDING`) or `POLL_EXHAUSTED_ACTIVE` (for active/unresolved) immediately and show the manual **Refresh Status** action.
  6. Otherwise schedule `setTimeout` for `delay` (registered in a `pollTimersRef` and cleared by teardown); on fire increment `attempt`, call `GET /v1/slots/{gameId}/rounds/{roundId}` with abort signal and teardown guard, and handle:
     - `SETTLED`: stop polling; update canonical round, balance `balanceAfterPayout`, result summary, clear banners, announce, re-enable controls.
     - `PAYOUT_PENDING` (from `PAYOUT_PENDING` loop): update canonical round if fields changed; keep banner; schedule next per steps 2–6.
     - `INITIATED`/`WAGER_UNKNOWN` (from active loop): keep `Completing previous spin…`; schedule next.
     - `FAILED` (from active loop): stop polling; enter `INITIAL` ready state (clean ready, no fabrication; optional subtle notice); allow new Spin with fresh key.
     - `PAYOUT_PENDING`/`SETTLED` appearing from active loop: stop active loop; update from response; snap/play per §4.6; if `PAYOUT_PENDING` continue bounded polling while retaining the original polling episode `startedAt` (no fresh budget). Automatic polling never exceeds 60s total across state transitions of the same episode; manual Refresh Status is a single user-triggered fetch and does not restart automatic polling.
     - `RECONCILIATION_REQUIRED`: stop polling; show subtle non-blocking info notice and ready state (`INITIAL` variant); allow new spin (active guard excludes `RECONCILIATION_REQUIRED`).
     - `401`/`403`: follow shared auth / §7 teardown; stop polling.
     - network/`5xx`/`429`: keep current pending/active state; schedule next within budget (honor `Retry-After`); if budget exhausted use exhausted state. Never treat a failed poll as `SETTLED` or as zero-win.
- **Visibility/pause:** if the tab becomes hidden, timer callbacks may be throttled by the browser; on `visibilitychange` back to visible, if still polling and budget not exhausted, continue from elapsed check (do not bypass the 60s cap). Do not start a second loop.
- **Teardown:** any `LOGOUT`/`SELF_EXCLUDED`/`403`/unmount/401 expiry clears all poll timers and aborts in-flight non-mutating requests immediately (§7).

### 4.5 Exhausted polling banner & manual **Refresh Status** (`AC-UI-7`)

- When the 60s budget is exhausted while still `PAYOUT_PENDING`:
  - stop all automatic polling cleanly; remove any scheduled timer;
  - show the exact banner: **"Settlement is taking longer than usual — your win is saved. Refresh status or check Wallet shortly."** with a visible **Refresh Status** button;
  - keep Spin and bet controls disabled (active round still `PAYOUT_PENDING`), keep balance `balanceAfterWager`;
  - announce the banner politely.
- **Refresh Status** behavior:
  - guarded by an `inFlightRef` and `aria-busy`/loading button state;
  - performs exactly one `GET /v1/slots/{gameId}/rounds/{roundId}` (respecting teardown/abort), not a POST;
  - on `SETTLED`: update balance to `balanceAfterPayout`, result summary, clear banner, announce `Payout settled. Total win {totalWin} PLAY. Balance {balanceAfterPayout} PLAY.`, re-enable Spin/bet, dispatch `casino:balance-changed`;
  - on still `PAYOUT_PENDING`: remain in exhausted state, re-enable button, polite announcement `Still settling. Your win is saved. You can refresh status again shortly.`;
  - on `RECONCILIATION_REQUIRED`: exit pending, show ready state with subtle info notice, allow new spin; refetch `/v1/wallets/me` and show the authoritative wallet balance with the info notice; `balanceAfterPayout` is null and `totalWin` is never added;
  - on `403`/`401`: §7 teardown / shared session handling;
  - on network/`5xx`/`429`: keep banner and re-enable button after `Retry-After`/backoff (single manual action; show warning).
- For `POLL_EXHAUSTED_ACTIVE` (unresolved `INITIATED`/`WAGER_UNKNOWN`), same manual **Refresh Status** performs one `GET /rounds/{roundId}` and applies the §4.6 terminal table.

### 4.6 Refresh / re-entry recovery via `GET /v1/slots/{gameId}/rounds/latest` (`AC-UI-8`)

Called on route mount after config loads (and on manual recovery retry). `204 No Content` means no round for this player/game. For a returned round, **no spin request is ever submitted** during recovery; `SNAP_GRID` is used for recovered grids (no spin animation).

| `/rounds/latest` result | PixiJS & screen state | Balance display | Controls | Announcement & polling |
| --- | --- | --- | --- | --- |
| **`204 No Content`** | `SNAP_GRID` idle preview (`IDLE_PREVIEW`); result `Ready to spin.`; Spin ready | From `GET /v1/wallets/me` (when loaded); otherwise `— PLAY` with wallet warning | Spin enabled; bet enabled; modal/mute/back enabled | Polite on ready `Ready to spin.`; no polling |
| **`SETTLED`** | `SNAP_GRID` final grid from `SPIN_LAND` **without re-animating** spin; `winningPaylines` from `PAYLINE_WIN` steps; visible last-win summary (`Line ...` / `Total win` or `No win this spin.`); static win outlines/labels | If `balanceAfterPayout != null`, use `balanceAfterPayout`; otherwise authoritative wallet fetch (never fabricate) | Spin enabled; bet enabled; modal/mute/back enabled | Polite `Previous spin complete. {win summary or No win this spin.} Balance {balance} PLAY.`; no polling |
| **`PAYOUT_PENDING`** | `SNAP_GRID` final grid (no re-animation) + win highlights from steps; result summary with `Total win`; visible `Payout settling…` banner ("Your win is saved and will be added once settlement completes.") | **`balanceAfterWager`** only (never add `totalWin`); if `balanceAfterWager == null` use authoritative wallet fetch but never fabricate `+totalWin` | Spin **disabled**; bet **disabled**; poll enabled internally; modal/mute/back enabled | Polite `Total win {totalWin} PLAY. Payout settling. Balance {balanceAfterWager} PLAY.`; resume bounded polling on `GET /rounds/{roundId}` (§4.4) with 60s budget |
| **`INITIATED` or `WAGER_UNKNOWN`** | `SNAP_GRID` idle preview (steps are not resolved/available); show `Completing previous spin…` banner; Spin disabled | `balanceAfterWager`/`balanceAfterPayout` are null in these states; display the authoritative wallet fetch value only (or `— PLAY`); never fabricate | Spin **disabled**; bet **disabled**; modal/mute/back enabled | Polite `Completing previous spin. Spin is disabled until it finishes.`; bounded polling on `GET /rounds/{roundId}` (§4.4) |
| **`FAILED`** | Clean ready state: `SNAP_GRID` idle preview; result `Ready to spin.`; no error banner | Authoritative wallet fetch (no fabricated balance/win) | Spin enabled (fresh key for new intent); bet enabled; modal/mute/back enabled | Polite `Ready to spin.`; no polling |
| **`RECONCILIATION_REQUIRED`** | Clean ready state: `SNAP_GRID` idle preview; result `Ready to spin.`; subtle non-blocking info notice *"Your previous spin needs a manual review. You can play a new spin."* | Authoritative wallet fetch; never add uncredited `totalWin`; `balanceAfterPayout` remains null | Spin enabled (active-round guard excludes `RECONCILIATION_REQUIRED`); bet enabled; modal/mute/back enabled | Polite info notice; no polling; no automatic retry |

**Poll resolution after recovery (`INITIATED`/`WAGER_UNKNOWN` → later state):** apply the same table; for a poll that resolves to `SETTLED` or `PAYOUT_PENDING` during refresh recovery, use `SNAP_GRID` (not `PLAY_STEPS`) to avoid re-animating a round the player may already have seen; update result summary, balance, and slot controls accordingly. Only a round resolved from an **in-session** spin request (`SPIN_REQUEST` → `202`/`409 ROUND_IN_PROGRESS` poll) uses `PLAY_STEPS` once when its steps first arrive.

### 4.7 `ROUND_IN_PROGRESS` & double-submit summary

- Only one spin request per intent; key minted once; retry reuses exact key/body.
- `202`/`409 ROUND_IN_PROGRESS` never mints a new key; polls `GET /rounds/{roundId}` with `roundId` and `Retry-After`, bounded by §4.4.
- `Spin` and bet controls are disabled from the click until (a) terminal settled round playback completes, or (b) recovered state ready (`INITIAL`/`FAILED`/`RECONCILIATION_REQUIRED`), or (c) exhausted state (where Spin stays disabled for pending/active). `Paytable & Rules`, `Mute audio`, `Back to Lobby` remain enabled throughout.
- If the player navigates away mid-spin/playback, the route unmounts and calls `bridge.destroy()` and cancels timers (no POST retry after unmount). Re-entry uses `/rounds/latest` recovery (§4.6).

### 4.8 WebGL context loss/restored UI behavior (`AC-UI-10`)

- Bridge emits `WEBGL_CONTEXT_LOST` (`preventDefault()` already called by bridge) / `WEBGL_CONTEXT_RESTORED`; contract details in [`bridge-contract.md`](bridge-contract.md) §6.
- **On `WEBGL_CONTEXT_LOST`:**
  - set `contextLost = true`; pause new spin initiation (`Spin` disabled; bet controls disabled while lost); preserve canonical round state in React memory (never clear round/balance/poll state);
  - show overlay over the board with exact copy **"Graphics context interrupted — restoring display…"** and a **`Reload Display`** button;
  - announce assertively `Graphics context interrupted — restoring display.`;
  - if playback was active, stop expecting `PLAYBACK_COMPLETE`; mark playback interrupted so restoration can reconcile;
  - if polling was active for `PAYOUT_PENDING`/unresolved round, keep polling (React state is independent of canvas); balance rules continue.
- **On `WEBGL_CONTEXT_RESTORED`:**
  - bridge is ready; React sends `SNAP_GRID` with the canonical grid (from the latest processed round response/latest recovery/idle preview) and winning highlights if applicable; if playback was interrupted, clear playback-busy after the snap;
  - remove overlay; re-enable controls according to canonical round state (`SETTLED`/`204` ready → Spin enabled; `PAYOUT_PENDING`/active → Spin still disabled and pending banner remains);
  - polite announcement `Display restored.`;
  - **never** submit a new spin, mint a key, or replay animation steps during restore.
- **On user-triggered `Reload Display`:** same recovery sequence via fresh bridge instance (`destroy()` → subscribe → `mount(container, initialConfig)` → `READY` → `SNAP_GRID` same canonical snapshot). Never re-submit a spin or lose a pending round. If reload fails fatally twice → `RENDER_ERROR` state with Back to Lobby.
- **`RENDER_ERROR`:** non-fatal errors (`INVALID_COMMAND`, `ASSET_DECODE_FAILED` if recoverable) are logged via safe structured frontend logging, shown as a transient warning if they affect visuals, and do not clear canonical state; fatal errors show `Graphics could not start. Reload display to continue.` overlay with `Reload Display` and `Back to Lobby` and disable Spin/bet until restored.

### 4.9 `GAME_NOT_FOUND` (`AC-UI-3`)

- Triggered when `GET /v1/slots/{gameId}/config` (or a round call that reports it) returns `404` with `errorCode = GAME_NOT_FOUND`.
- Render a clean accessible card inside the shared shell:
  - `<h1>Game Not Found</h1>` (if route has no h1 yet; one h1 per route), `tabIndex={-1}` focused on entry;
  - copy: *"We couldn't find that game. Check the Lobby for available games."*;
  - primary **`Back to Lobby`** link/button to `/`;
  - no canvas, no PixiJS bridge, no console errors/stack traces, no PII.
- Announce assertively (`role`/live region) and move focus to the heading. Do not render the game cabinet or play-money HUD controls for an unknown game.
- Unknown `:gameId` never tries to call `/rounds` or `/wallets/me` mutation; no lazy Pixi chunk import required.

### 4.10 Non-blocking degraded and wallet states

- **Wallet balance unavailable** (`GET /v1/wallets/me` network/`5xx`): show HUD balance `— PLAY`; warning banner *"Balance couldn't be loaded right now."* with `Retry`; gameplay remains possible only after config + latest; successful round responses update displayed balance from explicit round fields; never fabricate.
- **Latest recovery check failed:** disable Spin, show warning *"We couldn't check your previous spin. Retry status to continue."* with `Retry` (re-run latest) and `Back to Lobby`; do not start polling without `roundId`; if user retries and gets `204`/terminal, proceed per §4.6.
- **`RECONCILIATION_REQUIRED` info:** subtle info notice *"Your previous spin needs a manual review. You can play a new spin."* in ready state; no promotional tone.
- **Rate-limit `429`:** warning banner with `Retry-After` countdown (`MM:SS` or seconds); disable the triggering action (`Spin` or `Retry`) while countdown > 0; announce assertively on first occurrence; for POST keep exact `Idempotency-Key` for retry after countdown.

---

## 5. Spin Lifecycle, Bet Selection & Balance

### 5.1 Bet selection

- Read `coinValuesMinorUnits` (strictly ascending integer minor units) and `defaultCoinValueMinorUnits` from config; select `defaultCoinValueMinorUnits` initially (index lookup, not assume array position). `costInCredits` is `5` for `classic-3reel`; total bet minor units = `coinValueMinorUnits * costInCredits`.
- Display formatted with 2 decimals + ` PLAY` using `Intl.NumberFormat("en-GB", { minimumFractionDigits: 2, maximumFractionDigits: 2 })` (matches shared header formatter) and `tabular-nums`; helper shows `{coinValue} coin × {costInCredits} fixed lines`. Use `currency` from config/round (`"PLAY"`), fallback `PLAY`.
- `Decrease bet` / `Increase bet` move by one adjacent allowed tier; disabled at min/max tier and while controls are locked (spin in flight, playback/SPINNING, pending/polling/recovery active, context lost, fatal render error). When changed, update the `Bet per spin` readout and announce politely `Total bet {totalBet} PLAY.`; clear `INSUFFICIENT_FUNDS`/validation banners on bet change. The bet readout is not a free-text input (no invalid custom bet values); server validation still applies.
- Changing bet is forbidden while a spin intent is unresolved/retrying so the exact same `Idempotency-Key` + body remain valid for safe retry. After terminal outcome or ready recovery, bet controls re-enable.

### 5.2 Spin flow (client controller)

1. Guard: route ready, config + latest loaded, not context lost, no active round/pending settlement, not spinning/playing, modal closed, teardown not requested. Synchronously set in-flight ref/state (`Spin` disabled, `aria-busy`).
2. Mint fresh `Idempotency-Key = crypto.randomUUID()` and freeze body `{ coinValueMinorUnits: selectedCoinValueMinorUnits }`; store as current intent. Reset any prior `INSUFFICIENT_FUNDS`/validation error.
3. Announce polite `Spin started. Total bet {totalBet} PLAY.`; button label `Spinning…`; bet controls disabled.
4. `POST /v1/slots/{gameId}/rounds` with `Content-Type: application/json`, `Idempotency-Key`, Bearer token, and `X-Casino-Client: web` through shared client.
5. On `200`:
   - **First validate and normalize the full round response in the React adapter**, including `steps[]` ([`bridge-contract.md`](bridge-contract.md) §3.4) and required fields/status; do this before applying any balance or canonical state. If `SETTLED`/`PAYOUT_PENDING` has missing/empty/malformed `steps[]` (contract violation), do not apply balance and do not mark settled: treat as a fatal safe error, show warning *"We couldn't display that spin. Refresh the game to see your result."* with `Retry`/`/rounds/latest` recovery, never fabricate outcome/balance.
   - Then set canonical round; apply balance rules §5.3: if `balanceAfterWager != null`, update displayed balance to `balanceAfterWager` and dispatch `casino:balance-changed`; if `status = SETTLED` and `balanceAfterPayout != null`, update displayed balance to `balanceAfterPayout` and dispatch `casino:balance-changed`.
   - If `SETTLED` or `PAYOUT_PENDING`, send `PLAY_STEPS { roundId, steps: normalizedSteps }`; keep controls locked until `PLAYBACK_COMPLETE` (if `PAYOUT_PENDING`, keep Spin/bet locked and polling active; if `SETTLED`, re-enable controls and show win/zero-win state after playback completes).
   - If `PAYOUT_PENDING`, start the bounded poll timer immediately on response receipt (first poll after 1s while playback plays). If a poll returns `SETTLED` during playback, update canonical state/balance/banner immediately and let `PLAYBACK_COMPLETE` finish the presentation; controls re-enable only after playback complete AND the round is terminal.
6. On `202`/`409 ROUND_IN_PROGRESS`: §4.2/§4.4; no new key.
7. On `202`/`200` with `status = INITIATED`/`WAGER_UNKNOWN` and a `roundId`: enter `ROUND_IN_PROGRESS` and poll that `roundId` (no new key). On network error/timeout/ambiguous `5xx` **without** the terminal `WAGER_NOT_COMMITTED` ProblemDetail marker: enter `NETWORK_DEGRADED`/`SPIN_OUTCOME_UNKNOWN`, preserve the exact key/body for safe same-key `Retry`, never fabricate balance. On `503` with ProblemDetail `errorCode = "WAGER_NOT_COMMITTED"`: terminal persisted `FAILED` replay -> `SPIN_NOT_COMMITTED`, stop same-key retry, clear in-flight, call `/rounds/latest` recovery, and allow a fresh key only for the next spin intent; never fabricate balance/outcome.
8. On `422 INSUFFICIENT_FUNDS`: `INSUFFICIENT_FUNDS` state; keep balance unchanged; clear in-flight; re-enable bet and Spin; mint new key on next spin.
9. On `403 SELF_EXCLUDED`: §7 teardown path; shared `apiRequest` synchronously wipes session and broadcasts `self-excluded`, the route's synchronous session-change listener cancels timers/aborts reads/destroys the bridge inside `wipeSession()`, and shared routing redirects to `/responsible-gambling` with the RG notice. Route catch observes the latched teardown and does not re-destroy or re-broadcast.
10. On `401`: `apiRequest` handles transparent refresh and replays the exact same intent/key/body; if refresh fails, shared client calls `wipeSession(false)`, the route's synchronous session-change listener tears down timers/bridge inside `wipeSession()`, and the route redirects to `/login?returnTo=<encoded game path>` with the shared session-expired banner. Never mint a new idempotency key on auth replay.
11. On `404 GAME_NOT_FOUND`: teardown route to GAME_NOT_FOUND; on `400`/`409` others per §4.3.
12. On playback `PLAYBACK_COMPLETE`: update final result area; if round terminal and not pending → re-enable Spin/bet; if pending → stay locked + pending banner; announce outcome per §9.2. `SKIP_ANIMATION` is used only for the reduced-motion instant path; no separate Skip button is required.

### 5.3 Authoritative balance display precedence & header synchronization

- **Sources:** (a) `GET /v1/wallets/me` (`balance`, `currency`) on route mount and on manual/explicit refresh/background reconciliation; (b) round response fields `balanceAfterWager` and `balanceAfterPayout` from `slot-engine` (which are `casino`'s exact wallet balances at wager/payout time).
- **Precedence rule:**
  1. Never display `balanceAfterWager + totalWin`. Only use explicit fields.
  2. When a round response/poll supplies `balanceAfterWager != null`, apply it immediately for the HUD (debit confirmed).
  3. When `status = SETTLED` and `balanceAfterPayout != null`, update HUD to `balanceAfterPayout` immediately (overrides `balanceAfterWager`).
  4. While `status = PAYOUT_PENDING`, keep `balanceAfterWager`; ignore any wallet response for the same round that arrives earlier than a newer round transition; never add pending `totalWin`.
  5. For `INITIATED`/`WAGER_UNKNOWN` or `FAILED`/`RECONCILIATION_REQUIRED` where round fields are null, display the latest authoritative `GET /v1/wallets/me` value (or `— PLAY` until loaded); never fabricate. A `/v1/wallets/me` fetch started after a round transition may replace the HUD value only if no newer round transition occurred in the meantime (track a monotonic `balanceEpoch`/request generation and ignore stale responses).
  6. On `SETTLED`/terminal transitions and on manual Refresh Status, after applying round-derived balance, dispatch `window.dispatchEvent(new Event("casino:balance-changed"))` so the shared `casino/frontend` `Shell` header refetches `/v1/wallets/me` and stays synchronized (`Shell.tsx` listens to `casino:balance-changed`). On `PAYOUT_PENDING` after wager confirmation, also dispatch the event so header reflects the post-wager balance; it must never show an uncredited win.
  7. After polling observes `SETTLED`, the HUD displays `balanceAfterPayout`, and the header refresh updates to the same server balance.
- **Balance announcements:** when balance changes outside an outcome announcement (e.g., manual wallet retry/refresh), announce politely `Balance updated. {formatted} PLAY.`; outcome announcements include the final displayed balance (§9.2). Do not announce every background fetch that does not change displayed value.

---

## 6. React ↔ PixiJS Bridge Integration Summary

The **normative** bridge definitions, lifecycle state machine, types, event ordering, WebGL restore flow, and teardown contract are in [`bridge-contract.md`](bridge-contract.md). This UI spec depends on it and summarizes the integration points for `frontend-developer`:

- **Lifecycle methods:** `mount(container, initialConfig)`, `sendCommand(command)`, `onEvent(handler)`, `destroy()`. Commands: `SNAP_GRID`, `PLAY_STEPS`, `SKIP_ANIMATION`, `SET_REDUCED_MOTION`, `SET_MUTED`, `RESIZE`. Events: `READY`, `STEP_PLAYED`, `PLAYBACK_COMPLETE`, `WEBGL_CONTEXT_LOST`, `WEBGL_CONTEXT_RESTORED`, `RENDER_ERROR`.
- **State ownership:** React owns auth/round/wallet canonical state, config, bet, idempotency key, polling timers, modal, accessibility live regions/controls, reduced-motion state, and per-mount muted state (initial `true` from `audio.defaultMuted`). PixiJS is a stateless `steps[]` script player (`SPIN_LAND`, `PAYLINE_WIN`, `ROUND_COMPLETE`) — server-authoritative; never computes payouts, rolls symbols, or mutates balance. The bridge boundary does no wallet arithmetic.
- **Mount sequence:** subscribe before mount; `await mount` with config-derived `initialConfig` and `prefers-reduced-motion`/`muted` flags (`muted` initial = `audio.defaultMuted`, `true`). The bridge is in `ready` state before dispatching `READY`, so commands issued synchronously in the `READY` handler are accepted FIFO (`RESIZE` then `SNAP_GRID`); `mount()` resolves after `READY` dispatch. Register `ResizeObserver`, send `SNAP_GRID` canonical state (preview or recovered round), and start recovery polling if needed.
- **React adapter:** normalizes/validates generated OpenAPI round `steps[]` into bridge `PlayableStep[]`, ignores unknown additive fields/step types safely, and never sends raw HTTP payloads to the bridge. If wire fields differ from the canonical TypeScript names, the adapter performs the lossless mapping; see open questions §14.
- **Commands from controls:** `SET_REDUCED_MOTION` on media-query changes, `SET_MUTED` on Mute toggle, `RESIZE` on layout changes, `SNAP_GRID` on recovery/restore, `PLAY_STEPS` after a validated resolved round response, and `SKIP_ANIMATION` for the reduced-motion instant path (no separate Skip button in Slice 1).
- **Saves & guards:** bridge commands are no-ops when not `ready` or after `destroy`; teardown latching in React (§7) prevents late commands; `destroy()` is idempotent and synchronous.

---

## 7. Session Teardown (`LOGOUT` / `SELF_EXCLUDED` / `403`) — `REQ-UI-004`, `AC-UI-11`

**Triggers (all):**

1. Cross-tab `BroadcastChannel` `casino-auth` event `{ type: "logged-out" }` (`LOGOUT`) or `{ type: "self-excluded" }` (`SELF_EXCLUDED`); existing `casino/frontend` names are `logged-out` and `self-excluded` (see [`authSessionChannel.ts`](../../../casino/frontend/src/auth/authSessionChannel.ts)). The UI maps spec terms `LOGOUT` → `logged-out` and `SELF_EXCLUDED` → `self-excluded`.
2. `slot-engine` `POST /rounds` or poll returning `403 SELF_EXCLUDED`.
3. `casino` `GET /v1/wallets/me` or shared token refresh returning `403 SELF_EXCLUDED` / `GAMSTOP_EXCLUDED`, or terminal `401` session expiry after failed refresh.

### 7.1 Existing shared-layer behavior (source of truth)

The existing `casino/frontend` shared layer (`api/client.ts`, `auth/AuthProvider.tsx`, `auth/sessionStore.ts`) already owns auth wipe and broadcast:

- On a mapped `403 SELF_EXCLUDED` / `GAMSTOP_EXCLUDED`, `apiRequest` synchronously calls `wipeSession(true)` and then `broadcastAuthEvent("self-excluded")` **before** throwing `ApiError`.
- On terminal `401` refresh failure, `apiRequest` synchronously calls `wipeSession(false)` before throwing.
- On cross-tab `logged-out` / `self-excluded`, `AuthProvider` calls `wipeSession(...)`.
- `wipeSession` synchronously bumps `getAuthGeneration()` and notifies all `subscribeSession` listeners before React re-renders; `ProtectedRoute` then redirects/unmounts the game route.
- The shared client attaches `X-Casino-Client: web` only when callers pass `headers`; slot-engine callers pass it explicitly on every call (§2.3).

### 7.2 Required route integration (normative; mirrors [`bridge-contract.md`](bridge-contract.md) §7)

Do **not** rely on a promise `catch` or React `useEffect` cleanup to destroy the bridge: the shared wipe/redirect can run before either. The slot route MUST:

1. **Register a direct `subscribeSession` listener at route mount** (in addition to normal React cleanup). When the listener observes a session loss/generation change (`getStoredSession() === null` or `excluded` change), it synchronously invokes the route's latched `teardownForSessionLoss()`.
2. **`teardownForSessionLoss()` runs synchronously inside `wipeSession()` notification** — before `apiRequest` throws/broadcasts and before React rerenders or `ProtectedRoute` navigates/unmounts:
   - **Latch teardown guard** synchronously (ref/generation). All pending async continuations, retry/poll callbacks, commands, and state updates check it and return immediately. No new POST, poll, or bridge command may start.
   - **Cancel pollers/timers and abort non-mutating requests:** `clearTimeout` for every poll/backoff/retry timer, cancel queued `requestAnimationFrame` callbacks, and `AbortController.abort()` on pending `GET /config`, `GET /rounds/latest`, `GET /rounds/{roundId}`, and `GET /v1/wallets/me`. Do **not** abort or retry an in-flight mutating `POST /rounds`; detach/ignore its late response via the teardown guard (the server outcome remains authoritative and is never re-spun).
   - **Call `bridge.destroy()` synchronously** to halt tickers/animations, remove `webglcontextlost`/`webglcontextrestored` and DOM listeners, destroy textures/buffers/renderer, and remove the canvas. Detach `ResizeObserver`, `matchMedia` listener, and custom listeners.
   - **Do not call `wipeSession`, `broadcastAuthEvent`, or `navigate` from this listener**; those are owned by the shared layer below.
3. **Shared layer owns auth wipe and broadcast (deduplication owner = `casino/frontend` `apiRequest`/session layer):**
   - Local `403 SELF_EXCLUDED`/`GAMSTOP_EXCLUDED`: `apiRequest` calls `wipeSession(true)` (synchronously notifying the route listener above) → then `broadcastAuthEvent("self-excluded")` once → then throws `ApiError`. The slot route MUST NOT call `broadcastAuthEvent("self-excluded")` or `wipeSession` again (no duplicate broadcast).
   - Cross-tab `logged-out`/`self-excluded`: `AuthProvider` receives the event, calls `wipeSession(...)` (synchronously notifying the route listener), and does not re-broadcast. The slot route MUST NOT re-broadcast an event received from another tab.
   - Terminal `401`: shared client's failed refresh calls `wipeSession(false)` (synchronously notifying the route listener) before throwing. `401` is not a `SELF_EXCLUDED` broadcast.
   - Never write tokens to `localStorage` or `sessionStorage`.
4. **Navigation away from `/games/slots/:gameId`** is performed by the shared routing layer after the synchronous teardown:
   - `SELF_EXCLUDED` (local `403` or cross-tab `self-excluded`) → `/responsible-gambling` showing the non-promotional Responsible Gambling notice (*"Your self-exclusion is now active. All sessions have been signed out."*, `role="alert"`, zero promotional chrome);
   - `LOGOUT` (cross-tab `logged-out`) → `/login?returnTo=<encoded current game path>` with informational banner *"You were signed out in another tab. Sign in again to continue."*;
   - terminal `401` session expiry → `/login?returnTo=<encoded current game path>` with *"Your session has expired. Please sign in again."*
   - Existing `ProtectedRoute` performs this redirect from the wiped auth state; the route catch must not trigger a second navigation/redirect. Any route-level navigation uses `replace: true` so browser Back cannot re-mount the game.
5. **Unmount cleanup** repeats `bridge.destroy()` (idempotent), clears listeners/timers, drops local state; the destination is public/RG, so no PixiJS canvas or slot chunk work remains mounted.

### 7.3 Runtime sequence summary

| Trigger | Sequence (synchronous unless noted) |
| --- | --- |
| Local `403 SELF_EXCLUDED` from `POST /rounds`/poll/wallet/refresh | `apiRequest` `wipeSession(true)` → synchronous `subscribeSession` listener latches route teardown, clears timers/aborts reads, calls `bridge.destroy()` → `apiRequest` `broadcastAuthEvent("self-excluded")` → `apiRequest` throws; route catch sees latched teardown and no-ops → `ProtectedRoute` redirects to `/responsible-gambling` with RG banner. |
| Cross-tab `LOGOUT` / `SELF_EXCLUDED` | `casino-auth` message → `AuthProvider` `wipeSession(...)` → synchronous route listener teardown → `ProtectedRoute` redirects to `/login?returnTo=...` with signed-out banner (LOGOUT) or `/responsible-gambling` with RG notice (SELF_EXCLUDED). |
| Terminal `401` session expiry | failed refresh `wipeSession(false)` → synchronous route listener teardown → `ProtectedRoute` redirects to `/login?returnTo=...` with session-expired banner. |

**Ordering invariants:** the route teardown (latch, timer cancellation, read aborts, `bridge.destroy()`) is synchronous inside the `wipeSession()` notification and therefore completes before `apiRequest` returns/throws, broadcasts, or React redirects/unmounts; shared layer is the single owner of `wipeSession` + local-403 broadcast; no duplicate broadcast; no retries or polling timers survive; no canvas/WebGL leaks. Teardown is idempotent if triggered twice (e.g., 403 + cross-tab event).

---

## 8. Strict CSP & Build Security (`REQ-UI-005`, `AC-UI-12`)

### 8.1 Baseline policy for the frontend edge (serving `casino/frontend` production build)

Exact final header is owned by DevOps/edge configuration, but it MUST satisfy `AC-UI-12`: **no `'unsafe-eval'` and no `'unsafe-inline'` in `script-src`**. Baseline to verify against:

```text
Content-Security-Policy:
  default-src 'self';
  script-src 'self';
  style-src 'self';
  img-src 'self' data:;
  font-src 'self';
  connect-src 'self';
  worker-src 'self';
  object-src 'none';
  base-uri 'none';
  frame-ancestors 'none';
  form-action 'self'
```

- `script-src` must remain exactly `'self'` for the slot route (no nonce relaxation with unsafe, no `'unsafe-eval'`, no `'unsafe-inline'`). `style-src` should be `'self'` with no `'unsafe-inline'`; if a future shared primitive requires a nonce, the exception must be reviewed and must not relax `script-src`.
- If the final policy uses `img-src`/`font-src`/`worker-src` additions, add only same-origin or explicitly vetted sources; do not add broad wildcards or `blob:` workers unless PixiJS requires it and QA verifies zero violations. Prefer no external fonts/images: fonts are self-hosted by the casino frontend (`@fontsource-variable/inter`), symbols are drawn with PixiJS geometry.

### 8.2 Runtime constraints

- **No `eval`, `new Function`, `setTimeout(string)`, dynamic code generation, inline `<script>`, inline event handlers (`onclick="..."` in HTML), or `javascript:` URLs.**
- **No inline styles:** no JSX `style={{ ... }}`, no `style` attributes in static HTML, no `<style>` element injection by the slot module. Use static CSS files/classes and generated custom properties (`--slot-3reel-*`, `--casino-*`). Canvas sizing uses the `RESIZE` bridge command and canvas attributes, not `style` attributes; container sizing is CSS classes.
- **No remote assets/CDNs** in the slot module; bundle fonts (shared with host), symbol vector art, and any audio synthesis code. No CSS-in-JS runtime injecting style tags unless reviewed/nonced; default to static CSS modules/imported stylesheets.
- **WebGL shader compilation:** PixiJS compiles shader source strings through WebGL APIs (`gl.shaderSource`/`compileShader`), not JavaScript `eval`; verify the chosen PixiJS version and any plugins do not use `eval`/`new Function`/inline style injection. Avoid `@vitejs/plugin-legacy` or eval-based source maps in production unless proven CSP-clean. Dynamic `import()` is allowed under `script-src 'self'`.
- **No token/PII in DOM markers or inline analytics:** Auth token is in memory only; no inline `window.__CONFIG__` JSON scripts; runtime config comes from the same-origin API.
- **Vite build considerations:**
  - keep `/games/slots/:gameId` and `casino-games/slot-engine/frontend` as code-split dynamic imports so the PixiJS chunk is not in the initial entry/Lobby/Login/Register/Wallet graph (`AC-UI-4`);
  - use ES module output with static CSS extraction (`script-src 'self'`; no inline runtime);
  - verify against the **production build** (`npm run build` + preview/static server with the strict CSP header), not the Vite dev server (dev HMR/websocket/eval tooling is not representative and must not be used to weaken production CSP);
  - avoid inline source maps in production artifacts served publicly; if source maps are generated, serve them privately and never via inline/eval.
- **Verification requirement (`AC-UI-12` / WI-SE-013):** automated Playwright (or equivalent) test loads the production build at `/games/slots/classic-3reel` under the strict CSP header, listens for `securitypolicyviolation` and console errors, mounts the bridge, compiles shaders, completes at least one winning and one losing spin, opens/closes the paytable modal, and asserts zero CSP errors/violations and zero console errors. A CI static check may also assert the built entry does not reference `eval(`/`new Function(` and that the CSP fixture omits `unsafe-eval`/`unsafe-inline`. If the shared `casino/frontend` `Modal` or CSS uses inline style writes and the browser reports CSP violations, replace those with class toggles in the frontend implementation (slot module must not introduce any).

---

## 9. WCAG 2.2 AA Accessibility Specification (`REQ-UI-005`, `AC-UI-13`)

### 9.1 Non-color-only & contrast

- All text pairings meet `>= 4.5:1` (large text `>= 3:1`); interactive control boundaries, payline/symbol graphics, focus outlines `>= 3:1` against adjacent surfaces. Measured pairings are recorded in [`tokens.json`](tokens.json) `color.contrastPairings` (tightest normal text: `text.muted` on `surface.secondary` `5.23:1`; `border.default` on `surface.primary` `4.4:1`; focus ring `9.05:1`–`13.47:1`; reel grid line `3.6:1`; all symbol/payline palette entries `>= 5.55:1` on reel cell). The two documented exemptions (`disabled.text` on `disabled.bg` and decorative `border.subtle`) mirror the casino token convention and are never the sole indicator of status/control boundary.
- **Color is never the sole indicator** of win/loss/payline/status:
  - winning paylines display numbered badges (`Line 1`–`Line 5`), geometry outlines with distinct stroke/vertex markers, and a textual result breakdown (`Line N: Symbol ×count — amount PLAY`);
  - winning cells carry a `WIN` label and outline;
  - buttons/badges/banners carry text labels and/or icons in addition to `status.*` color;
  - active/locked states are communicated by text (`Spinning…`, `Payout settling…`) and `disabled` state, not hue alone.
- Canvas drawing uses text labels/letter glyphs on every symbol so identity is readable without color; the accessible DOM mirror (§9.4) provides text for screen readers.

### 9.2 Persistent `aria-live` regions & announcement matrix

Mount two persistent, visually hidden live regions in the route from first render (before loading completes); never conditionally mount/unmount them:

```html
<div id="slot-announcer-polite" className="sr-only" aria-live="polite" aria-atomic="true"></div>
<div id="slot-announcer-assertive" className="sr-only" aria-live="assertive" aria-atomic="true"></div>
```

Set their text content on events; to re-announce an identical string, clear to `""` and set on the next animation frame/microtask. Do not also attach a second live role to a visible banner containing the same text (avoid duplicate announcements; see §3.6). Errors with action links render the visible banner non-live (`role="group"`, `tabIndex={-1}`) while the assertive region announces the message; focus moves to the banner on blocking errors (`INSUFFICIENT_FUNDS`, `LOAD_ERROR`, `GAME_NOT_FOUND`, fatal render error/context loss as specified).

| Event / condition | Region | Announcement text (English) |
| --- | --- | --- |
| Spin initiated | polite | `Spin started. Total bet {totalBet} PLAY.` |
| Bet changed | polite | `Total bet {totalBet} PLAY.` |
| Win result (settled) | polite | `Win! {line summaries joined by space} Total win {totalWin} PLAY. Balance {balanceAfterPayout} PLAY.` where each line summary is `Line {n}: {symbolLabel} ×{count} won {lineWin} PLAY.` |
| Zero-win result | polite | `No win this spin. Balance {balanceAfterPayout} PLAY.` |
| Pending settlement entry / recovery | polite | `Total win {totalWin} PLAY. Payout settling. Balance {balanceAfterWager} PLAY.` |
| Pending resolved to `SETTLED` | polite | `Payout settled. Total win {totalWin} PLAY. Balance {balanceAfterPayout} PLAY.` |
| Pending poll still settling (manual refresh) | polite | `Still settling. Your win is saved. You can refresh status again shortly.` |
| Poll budget exhausted | polite | `Settlement is taking longer than usual — your win is saved. Refresh status or check Wallet shortly.` |
| Recovery `SETTLED` | polite | `Previous spin complete. {win summaries or No win this spin.} Balance {balanceAfterPayout} PLAY.` |
| Recovery `PAYOUT_PENDING` | polite | `Total win {totalWin} PLAY. Payout settling. Balance {balanceAfterWager} PLAY.` |
| Recovery `INITIATED` / `WAGER_UNKNOWN` | polite | `Completing previous spin. Spin is disabled until it finishes.` |
| Recovery `FAILED` / `204` | polite | `Ready to spin.` |
| Recovery `RECONCILIATION_REQUIRED` | polite | `Your previous spin needs a manual review. You can play a new spin.` |
| Balance changed without outcome | polite | `Balance updated. {balance} PLAY.` |
| `INSUFFICIENT_FUNDS` | assertive | `Insufficient play-money credits. Choose a lower bet or visit your Wallet to add play-money credits.` |
| `ACTIVE_ROUND_IN_PROGRESS` / `ROUND_IN_PROGRESS` blocking | assertive | `An active spin is already in progress. Completing previous spin.` (for initial `202`/`409` same-key case use polite `Completing previous spin. Spin is disabled until it finishes.`) |
| `403 SELF_EXCLUDED` teardown | assertive | `Your self-exclusion is now active. All sessions have been signed out.` (also rendered as role alert on `/responsible-gambling`) |
| Graphics context lost | assertive | `Graphics context interrupted — restoring display.` |
| Graphics context restored | polite | `Display restored.` |
| Fatal `RENDER_ERROR` / reload failed | assertive | `Graphics could not start. Reload display to continue.` |
| `GAME_NOT_FOUND` | assertive | `Game not found. Return to the Lobby to choose an available game.` |
| `503 WAGER_NOT_COMMITTED` (terminal persisted `FAILED` replay) | assertive | `Your previous spin could not be placed. No PLAY credits were charged. You can start a new spin.` |
| `LOAD_ERROR` / recovery check failed / ambiguous `503` / network / `400` / `409` conflict | assertive | Banner copy per §4.1/§4.3 (e.g., `We couldn't confirm your spin. Retry is safe and will not spin twice.`) |
| `429 RATE_LIMIT_EXCEEDED` | assertive | `Too many spins right now. Please wait {N} seconds before trying again.` |
| Paytable modal open/close | dialog semantics (no live region) | `Modal` title `Paytable & Rules` announced by dialog; focus restore on close. |
| `LOGOUT` cross-tab / session expired navigation banners | polite (shared login banner) | Existing casino copy per `casino/design/ui-spec.md` §3. |

### 9.3 Keyboard map, focus order, focus visibility & modal contract

| Context | Key | Action |
| --- | --- | --- |
| Global | `Tab` | Move focus to next focusable control in DOM order (skip link → shell header nav → slot main controls → banners/overlays/links → shell footer). |
| Global | `Shift+Tab` | Move to previous focusable control. |
| Global | `Enter` or `Space` | Activate focused native button/link (`Spin`, `Paytable & Rules`, `Mute audio`, `Decrease bet`, `Increase bet`, `Refresh Status`, `Reload Display`, `Close`). |
| Controls | `Escape` | If Paytable/Rules modal is open: close it and restore focus to `Paytable & Rules`. Otherwise no-op (do not dismiss errors/overlays silently; overlays recover via button). |
| `Paytable & Rules` modal open | `Tab` / `Shift+Tab` | Cycle focus inside the modal (wrap first↔last); background is inert (`inert`/shared `Modal` behavior). |
| `Paytable & Rules` modal open | `Enter`/`Space` on `Close` | Close modal; restore focus. |
| Any focusable control | — | Visible `:focus-visible` outline: `2px solid` `color.focus.ring` (`#7DF5D4`) with `2px` outline offset against every adjacent surface (`>= 9.05:1`); never `outline: none` without replacement. |

**Focus order inside the slot route (DOM order = visual reading order):**

1. Shared skip link → shell header nav (existing) → `<main id="main-content" tabIndex={-1}>`.
2. `Back to Lobby` link.
3. `Paytable & Rules` button.
4. `Mute audio` button.
5. `Decrease bet` button → bet readout (not focusable; `output`) → `Increase bet` button.
6. `Spin` button.
7. Status/error banners/overlays in DOM: when present, `Refresh Status` / `Reload Display` / `Go to Wallet` / `Retry` links/buttons appear next, in the order they render below the controls/over the board. Ensure DOM position matches visual position (place banner region before result summary/after controls as per layout).
8. Shell footer links.

- **Modal focus trap:** reuse `casino/frontend` `Modal` primitive (`role="dialog"`, `aria-modal="true"`, `aria-labelledby`, focus trap, `Escape`, restore focus to trigger). Initial focus goes to the modal title/`Close` button (safe control); move focus into modal on open; restore to exact `Paytable & Rules` trigger on close. On context-loss/fatal-render overlay, do not trap focus; `Reload Display` is in normal tab order and live announcement is assertive.
- **Heading hierarchy & landmarks:** shared `<header>`, `<nav>`, `<main>`, `<footer>`; one `<h1>Classic 3-Reel</h1>`; `<h2>` for `Spin result`, paytable section headings (`Symbols & Payouts`, `Paylines (5 fixed)`, `Game information`); no skipped levels. Visible `Paytable & Rules` modal title is `<h2>` in dialog.
- **Focus management on errors/loading:** `Spin` uses the shared `Button` native `disabled`/`aria-busy` state during a spin and does not steal focus when it disables; if a browser moves focus to `document.body`, the polite live region announces spin start and `Tab`/`Shift+Tab` resumes in DOM order. When controls re-enable, focus stays where the user left it. On modal close focus returns to `Paytable & Rules`. On `GAME_NOT_FOUND` or blocking error banners, move focus to the heading/banner (`tabIndex={-1}`) so keyboard users land on the message and its action link. Never use `aria-disabled` on `Spin` without suppressing activation.
- **Links vs buttons:** all controls are native `<button>` or `<Link>`/`<a>`; no clickable `<div>`/`<span>`, no `role="button"` on canvas. `Go to Wallet` and `Back to Lobby` are links with visible labels; inline links are underlined in prose (not color-only). No `aria-pressed` misuse except `Mute audio`; `Paytable & Rules` uses `aria-haspopup="dialog"`/`aria-expanded` if expanded state is represented.

### 9.4 Accessible DOM mirror & screen reader equivalence

- The PixiJS canvas is `aria-hidden="true"`; all semantics, controls, result summaries, grid cells, and live announcements live in DOM.
- The `.sr-only` semantic grid `<table>` (§3.4) exposes the current 3×3 symbol labels at all times (including recovered grids and after each spin).
- The visible `Spin result` section exposes the same win/no-win/pending text as the announcements; the modal exposes full paytable/paylines/RTP/version/play-money notice in semantic headings/tables/lists.
- The board must never be the only place a payline number, win amount, or symbol label exists; every canvas visual cue has a DOM text equivalent.

### 9.5 Touch, pointer & responsive accessibility

- All controls meet WCAG 2.2 AA target size (`>= 24×24px` minimum, `44×44px` for primary/mobile controls). Spacing between adjacent targets (`Decrease bet`/readout/`Increase bet`) avoids accidental activation.
- Reflow at `320px` and `400%` zoom without horizontal scrolling; modal content scrolls vertically; tables stack or use focusable scroll container with `aria-label`; controls wrap, never clip.
- No keyboard trap outside intentional modal trap; no auto-focus stealing on live announcements; no time limit on player decisions (polling is automatic and bounded only for status checks; player may still manually refresh/leave).

### 9.6 `prefers-reduced-motion: reduce` (initial & live changes)

- React detects via `window.matchMedia("(prefers-reduced-motion: reduce)")`, reads `.matches` into initial state (passed to `initialConfig.reducedMotion`), subscribes to `change` events, updates state, and sends `SET_REDUCED_MOTION { reduced }` to the bridge. Changes take effect immediately for current/future playback.
- Under reduced motion:
  - reel spin animation is replaced by an instant 3×3 grid snap (or at most a 120 ms opacity fade) — no reel blur, no rapid symbol cycling;
  - no celebratory particle bursts, flashing/strobing, screen shake, or bouncing; win highlight is a static outline + numbered badge + `WIN` label; payline reveals use at most a 120 ms static fade;
  - pending-indicator pulse is disabled or replaced by static text/icon;
  - CSS transitions/animations respect `@media (prefers-reduced-motion: reduce)` using `motion.duration.reduced` (`0ms`) / `game.timings.calmFade` (`120ms`) for DOM banners/skeletons (disable shimmer under reduced motion);
  - the accessible outcome summary and live announcements are identical to normal motion; `PLAYBACK_COMPLETE` still fires so controls re-enable.

---

## 10. Motion & Animation Specification

- **Normal motion timings** are tokens in `tokens.json` `game.timings` and reflected in [`bridge-contract.md`](bridge-contract.md) §5.2: `reelSpin` 900 ms (stagger 180 ms left→right), `reelSettle` 650 ms, `paylineWinHold` 900 ms (stagger 120 ms per line), `roundComplete` 400 ms, `calmFade` 120 ms, `pendingPulse` disabled/reduced under reduced motion.
- **Symbol/reel spin behavior:** reels show deterministic visual blur cycling `initialConfig.symbols` while settling and land exactly on the server `SPIN_LAND.grid` cells; there is no randomized outcome presentation. Blur does not imply results before settlement; under reduced motion there is no cycling.
- **Win presentation:** each `PAYLINE_WIN` step highlights its numbered line geometry and winning cells, updates the running win total using the supplied `lineWinMinorUnits` only, and holds for `paylineWinHold` (900 ms) with `paylineStagger` (120 ms) between lines. No rapid flashing (`< 3` flashes/sec avoided entirely), no full-screen flashing; the visible result summary persists after playback so no outcome content is time-limited.
- **Zero-win presentation:** calm, short (`roundComplete` 400 ms) neutral settle; no celebratory effects; no negative/penalizing copy beyond `No win this spin.`.
- **Pending/banners:** `Payout settling…` uses a static non-flashing icon/text; under reduced motion no animation. CSS animations (skeleton pulse, spinner) are disabled under reduced motion and use no more than 3 flashes/sec otherwise.
- **DOM transitions:** use `motion.duration.fast/normal/slow` tokens; no motion longer than 300 ms for UI state changes; respect reduced-motion media query.

---

## 11. Copy Deck (Exact Strings)

| ID | Context | Exact copy |
| --- | --- | --- |
| `COPY-01` | Page play-money notice | `For-Fun Play-Money (PLAY Credits) Only — No Real Money` |
| `COPY-02` | Page subtitle/support line | `PLAY credits have no cash value.` |
| `COPY-03` | Idle result | `Ready to spin.` |
| `COPY-04` | Idle grid caption (sr-only) | `Idle reel preview — no round played yet` |
| `COPY-05` | Balance label | `Balance` |
| `COPY-06` | Bet label / helper | `Bet per spin` / `{coinValue} coin × {costInCredits} fixed lines` |
| `COPY-07` | Spin button / busy | `Spin` / `Spinning…` |
| `COPY-08` | Spin start announcement | `Spin started. Total bet {totalBet} PLAY.` |
| `COPY-09` | Win line | `Line {n}: {symbolLabel} ×{count} — {lineWin} PLAY` |
| `COPY-10` | Total win | `Total win: {totalWin} PLAY` |
| `COPY-11` | Win announcement | `Win! {line summaries} Total win {totalWin} PLAY. Balance {balanceAfterPayout} PLAY.` |
| `COPY-12` | Zero-win result/announcement | `No win this spin.` / `No win this spin. Balance {balanceAfterPayout} PLAY.` |
| `COPY-13` | Pending banner title/detail | `Payout settling…` / `Your win is saved and will be added once settlement completes.` |
| `COPY-14` | Pending announcement entry | `Total win {totalWin} PLAY. Payout settling. Balance {balanceAfterWager} PLAY.` |
| `COPY-15` | Settlement announcement | `Payout settled. Total win {totalWin} PLAY. Balance {balanceAfterPayout} PLAY.` |
| `COPY-16` | Poll exhausted banner | `Settlement is taking longer than usual — your win is saved. Refresh status or check Wallet shortly.` |
| `COPY-17` | Active poll exhausted banner | `This spin is still confirming. Refresh status or check Wallet shortly.` |
| `COPY-18` | Manual refresh button | `Refresh Status` |
| `COPY-19` | Manual refresh still pending | `Still settling. Your win is saved. You can refresh status again shortly.` |
| `COPY-20` | Recovery in progress | `Completing previous spin…` / announcement `Completing previous spin. Spin is disabled until it finishes.` |
| `COPY-21` | Reconciliation notice | `Your previous spin needs a manual review. You can play a new spin.` |
| `COPY-22` | Insufficient funds banner | `Not enough PLAY credits for this bet. Choose a lower bet or add play-money credits in your Wallet.` |
| `COPY-23` | Insufficient funds link/announcement | `Go to Wallet` / `Insufficient play-money credits. Choose a lower bet or visit your Wallet to add play-money credits.` |
| `COPY-24` | Game not found | Heading `Game Not Found`; body `We couldn't find that game. Check the Lobby for available games.`; action `Back to Lobby` |
| `COPY-25` | Graphics context lost | `Graphics context interrupted — restoring display…` / announcement `Graphics context interrupted — restoring display.`; action `Reload Display` |
| `COPY-26` | Graphics restored | `Display restored.` |
| `COPY-27` | Fatal render error | `Graphics could not start. Reload display to continue.` |
| `COPY-28` | Network / ambiguous transient 503 POST | `We couldn't confirm your spin. Retry is safe and will not spin twice.` |
| `COPY-29` | Retry button | `Retry` |
| `COPY-30` | Rate limit | `Too many spins right now. Please wait {N} seconds before trying again.` |
| `COPY-31` | Load error | `We couldn't load Classic 3-Reel right now. Please try again.` |
| `COPY-32` | Recovery check failed | `We couldn't check your previous spin. Retry status to continue.` |
| `COPY-33` | Balance unavailable | `Balance couldn't be loaded right now.` |
| `COPY-34` | Active round announcement | `An active spin is already in progress. Completing previous spin.` |
| `COPY-35` | Self-exclusion teardown notice | `Your self-exclusion is now active. All sessions have been signed out.` |
| `COPY-36` | Modal title | `Paytable & Rules` |
| `COPY-37` | Modal paytable note | `Payouts are shown for your selected coin value of {coinValue} PLAY. All 5 paylines are always active; line wins are multiplied by your coin value.` |
| `COPY-38` | Modal paylines note | `All 5 fixed paylines are active on every spin.` |
| `COPY-39` | Modal game info labels | `Theoretical RTP: {rtp}%` / `Math version: {mathVersion}` / `Mechanic: Fixed paylines (3×3 grid, 5 fixed paylines)` |
| `COPY-40` | Mute control | `Mute audio` (constant accessible name; `aria-pressed` reflects muted) |
| `COPY-41` | Wallet link in insufficient funds | `Go to Wallet` |
| `COPY-42` | Spin accessible name | `Spin, total bet {totalBet} PLAY` |
| `COPY-43` | Recovery loading | `Loading Classic 3-Reel…` |
| `COPY-44` | Terminal persisted `FAILED` replay (`503 WAGER_NOT_COMMITTED`) | `Your previous spin could not be placed. No PLAY credits were charged. You can start a new spin.` |

---

## 12. Traceability Matrix (`REQ-UI-001`–`REQ-UI-005`, `AC-UI-1`–`AC-UI-14`)

| ID | Requirement / Acceptance Criterion | Where satisfied |
| --- | --- | --- |
| **`REQ-UI-001`** | 3×3 grid, 5 fixed paylines, bet tiers/total bet/balance display, paytable modal scaled to bet with symbols/paylines/RTP/`mathVersion`/play-money notice, stateless `steps[]` playback (`SPIN_LAND` → `PAYLINE_WIN` → `ROUND_COMPLETE`) | §1, §3.3, §3.4, §3.5, §4.1, §5.1–5.2, §6, §10, [`bridge-contract.md`](bridge-contract.md) §1, §3.3–3.4, §5.2, [`tokens.json`](tokens.json) `game.grid` |
| **`REQ-UI-002`** | Lobby `classic-3reel` activation, `launchPath`, guest auth protection, `COMING_SOON` null `launchPath`, unknown game handling | §2.1, §2.2, §2.3, §4.9 |
| **`REQ-UI-003`** | Lazy `/games/slots/:gameId` route & shared `ADR-005` auth, direct balance fetch, balance rules, idempotency, bounded `PAYOUT_PENDING` polling, `/rounds/latest` recovery | §2.3, §2.4, §4.2–4.7, §5.2–5.3, §8.2, §9.3 |
| **`REQ-UI-004`** | Typed bridge lifecycle (`mount`, `sendCommand`, `onEvent`, `destroy`), WebGL context loss/restore, immediate teardown on `LOGOUT`/`SELF_EXCLUDED`/403 | §6, §7, §4.8, [`bridge-contract.md`](bridge-contract.md) §1–§8 |
| **`REQ-UI-005`** | Strict CSP (no `unsafe-eval`/`unsafe-inline`), WCAG 2.2 AA (`aria-live`, keyboard, focus, modal trap, reduced motion, contrast, non-color-only) | §8, §9, §10, [`tokens.json`](tokens.json) `color.contrastPairings`, [`bridge-contract.md`](bridge-contract.md) §9 |
| **`AC-UI-1`** | Lobby exposes `classic-3reel` `AVAILABLE` with `launchPath`; other items null | §2.1 |
| **`AC-UI-2`** | Guest Play/direct URL prompts login, no canvas; active player launches `launchPath`, lazy loads, fetches config, balance, latest | §2.2, §2.3, §2.4 |
| **`AC-UI-3`** | Unknown game `/games/slots/unknown-slot` `404 GAME_NOT_FOUND` renders accessible Game Not Found + Back to Lobby, no crash/leak | §4.9, §4.3 |
| **`AC-UI-4`** | Lazy bundle isolation; shared in-memory JWT, `navigator.locks`, `BroadcastChannel`; no local/sessionStorage tokens | §2.3, §8.2, §7, §13 |
| **`AC-UI-5`** | End-to-end bet selection, paytable modal, Spin with fresh key, locked controls, steps playback, header/HUD balance `balanceAfterPayout`, re-enable on playback complete | §3.3, §3.5, §4.1, §5.1–5.3, §6, §13 |
| **`AC-UI-6`** | Rapid double-click sends one POST per intent; `202`/`409 ROUND_IN_PROGRESS` polls `roundId`, no new key | §4.2, §4.3, §4.7, §5.2 |
| **`AC-UI-7`** | `PAYOUT_PENDING` shows `balanceAfterWager` (never `109.00`), pending indicator, Spin disabled, bounded backoff `1s→2s→4s→5s` max 60s; SETTLED updates to `balanceAfterPayout`, clears pending, re-enables; exhausted banner + Refresh Status | §4.4, §4.5, §5.3, §9.2, §11 (`COPY-13`–`19`) |
| **`AC-UI-8`** | Browser refresh recovery via `/rounds/latest` for all statuses; `SETTLED` snaps without re-animating, Spin ready; `PAYOUT_PENDING` snaps, shows pending, Spin disabled, resumes polling | §4.6, §4.4 |
| **`AC-UI-9`** | `422 INSUFFICIENT_FUNDS` accessible error with link to `/wallet`, balance unchanged, bet/Spin re-enabled | §4.1 (`INSUFFICIENT_FUNDS`), §4.3, §5.2 |
| **`AC-UI-10`** | Typed bridge lifecycle; `webglcontextlost` → `WEBGL_CONTEXT_LOST`, overlay, preserve state, pause spins; restored/re-mount → `SNAP_GRID` canonical grid, no re-submit | §4.8, §6, [`bridge-contract.md`](bridge-contract.md) §2–§6 |
| **`AC-UI-11`** | Teardown on proxied `403 SELF_EXCLUDED` or cross-tab `LOGOUT`/`SELF_EXCLUDED`: synchronous session-change listener cancels timers and destroys bridge during `wipeSession()`; shared API/session layer owns auth wipe + local-403 broadcast; redirect to public/RG notice | §7, [`bridge-contract.md`](bridge-contract.md) §7 |
| **`AC-UI-12`** | Strict CSP no `unsafe-eval`/`unsafe-inline` in `script-src`; production build mounts, compiles shaders, completes spin with zero CSP errors | §8, [`bridge-contract.md`](bridge-contract.md) §9 |
| **`AC-UI-13`** | WCAG 2.2 AA: `aria-live` matrix, keyboard map, visible focus, modal focus trap/Escape/restore, contrast `>=4.5:1`/`>=3:1`, non-color-only wins, `prefers-reduced-motion` (initial + live) | §9, §10, §1.1, [`tokens.json`](tokens.json) `color.contrastPairings`, [`bridge-contract.md`](bridge-contract.md) §5–6 |
| **`AC-UI-14`** | Frontend quality gates pass: OpenAPI drift, Prettier, ESLint `--max-warnings=0`, `tsc --noEmit`, Vitest `>=80%` V8, Vite production build | §13 |

---

## 13. Quality Gates & Verification (`AC-UI-14`)

`frontend-developer` ensures `casino/frontend` (and any `casino-games/slot-engine/frontend` package with its own `npm run check`) passes with **zero warnings/errors**:

- **OpenAPI drift check** (`npm run api:check` / `api:gen`): `casino/openapi-phase-1.yaml` schema includes nullable `GameCatalogItem.launchPath`; generated types match; slot-engine OpenAPI types wired into the React adapter and drift-checked.
- **Prettier** format check, **ESLint** `--max-warnings=0` (including `jsx-a11y` rules for the DOM HUD/modal/live regions), **TypeScript** `tsc --noEmit`.
- **Vitest + RTL (`>= 80%` V8 coverage across lines/statements/functions/branches)** covering at least:
  - route guards: guest redirect `/login?returnTo=...`, `ProtectedRoute`, lazy chunk isolation/mocks;
  - config `404 GAME_NOT_FOUND` state, no canvas mount, Back to Lobby;
  - initial state, loading skeletons, error/retry states;
  - bet tiers, total bet formatting, disabled bounds, paytable modal content/payouts scaled to bet, RTP/mathVersion/play-money notice, relative links, focus trap/Escape/restore;
  - double-click guard sends one POST; `Idempotency-Key` minted once and reused on retry; `202`/`409 ROUND_IN_PROGRESS` polls specific `roundId` without new key; terminal `503 WAGER_NOT_COMMITTED` stops same-key retry (`SPIN_NOT_COMMITTED`), runs `/rounds/latest` recovery, and mints a fresh key only on the next intent; ambiguous `503 SERVICE_UNAVAILABLE` preserves the same key for Retry; validate/normalize response + `steps[]` before applying balance or canonical state;
  - bounded polling fake-timer test asserting sequence `1s → 2s → 4s → 5s` repeat, respected `Retry-After`, 60s max budget, no polling after teardown; exhausted banner and `Refresh Status` behavior;
  - balance rules: `balanceAfterWager` during `PAYOUT_PENDING`, never adds `totalWin`; `balanceAfterPayout` on `SETTLED`; header `casino:balance-changed` event dispatch; stale response generation ignored;
  - `/rounds/latest` recovery all statuses `204`/`SETTLED`/`PAYOUT_PENDING`/`INITIATED`/`WAGER_UNKNOWN`/`FAILED`/`RECONCILIATION_REQUIRED` and SNAP vs PLAY behavior (no re-animation on recovery);
  - `422 INSUFFICIENT_FUNDS` banner/link `/wallet`, balance unchanged, re-enabled controls;
  - teardown integration on local `403 SELF_EXCLUDED`, cross-tab `self-excluded`/`logged-out`, terminal `401`: direct `subscribeSession` listener runs synchronously inside `wipeSession()` and clears timers/aborts reads/calls `bridge.destroy()` before React unmount/redirect; shared `apiRequest`/session layer is the sole local-403 `broadcastAuthEvent("self-excluded")` owner and route does not duplicate; redirect targets via shared `ProtectedRoute`/replace; initial `muted = true` per mount resets on remount and drives `aria-pressed`;
  - bridge mock tests: mount/READY/`SNAP_GRID`/`PLAY_STEPS`/`SKIP_ANIMATION`/`SET_REDUCED_MOTION`/`SET_MUTED`/`RESIZE`; commands issued synchronously inside the `READY` handler are accepted and processed FIFO (`RESIZE` before `SNAP_GRID`); `WEBGL_CONTEXT_LOST`/`RESTORED` re-mount snapshot via `SNAP_GRID` without POST; `RENDER_ERROR` fatal overlay;
  - `matchMedia` reduced-motion initial/live change sends `SET_REDUCED_MOTION`; calm state assertions; keyboard-only journey; live region announcements matrix; `aria-hidden` canvas + accessible grid mirror; no inline styles.
- **Vite production build** passes (`tsc -b && vite build`), PixiJS chunk is distinct and absent from Lobby/Login/Register/Wallet initial bundle graph (CI chunk inspection).
- **Strict CSP & E2E verification** (coordinated with QA WI-SE-013): production build served with strict CSP (`script-src 'self'`, no `unsafe-eval`/`unsafe-inline`), Playwright/axe audit: zero CSP/console violations, spin win/loss, refresh recovery, WebGL context loss, focus/keyboard, reduced motion, no axe Critical/Serious violations. Document results in `test-plan-phase-1.md` (QA owner).
- **Unit/component boundary note:** PixiJS WebGL runtime is mocked in jsdom Vitest tests (canvas/context stubs); the bridge contract types and event flows are unit-tested, while real WebGL rendering/animation is verified in the browser E2E/strict-CSP run above.

---

## 14. Open Questions, Assumptions & Handoff

### 14.1 Open questions for `api-designer` (WI-SE-003, non-blocking for UI implementation)

Wire naming is not yet merged in `main`; the UI/bridge uses the canonical internal types in [`bridge-contract.md`](bridge-contract.md) §3 and a thin React adapter from the published OpenAPI schema. Confirm before WI-SE-011 integration:

1. **Step win amounts on the wire:** bridge expects exact integer minor units (`lineWinMinorUnits`, `totalWinMinorUnits`); confirm `openapi.yaml` `steps[]` uses integer minor units (recommended to avoid float conversion) or specify decimal fields for adapter mapping.
2. **Unresolved round payload:** confirm `steps`, `totalWin`, `mathModelId`, `mathVersion`, `mathHash` are `null` (or absent; adapter tolerates both) for `INITIATED`/`WAGER_UNKNOWN` and pre-resolution `FAILED`/`RECONCILIATION_REQUIRED`; `balanceAfterPayout` is always `null` when unsettled.
3. **In-flight replay status:** confirm exact choice between `202 Accepted` and `409 Conflict` (`ROUND_IN_PROGRESS`) and response body/header shape (`roundId`, `status`, `Retry-After`). UI handles both.
4. **Config field names/shape:** confirm `displayName`, `description`, `mathModelId`, `mathVersion`, `mechanicType`, `targetRtpBps`, `costInCredits`, `gridDimensions.reelCount/reelHeights`, `paylines[].paylineId/rows`, `symbols[].id/label/role`, `paytable[].symbolId/matchCount/scope/payInCredits`, `coinValuesMinorUnits`, `defaultCoinValueMinorUnits`, `minTotalBetMinorUnits`, `maxTotalBetMinorUnits`, `maxWinMultiplier`, `presentation`.
5. **Error/ProblemDetail codes & headers:** confirm `Idempotency-Key` (8–128 printable non-whitespace ASCII) request header, `Retry-After` seconds, and RFC 7807 `errorCode`s listed in §4.3 (`GAME_NOT_FOUND`, `ROUND_NOT_FOUND`, `ROUND_IN_PROGRESS`, `ACTIVE_ROUND_IN_PROGRESS`, `INSUFFICIENT_FUNDS`, `IDEMPOTENCY_KEY_CONFLICT`, `RATE_LIMIT_EXCEEDED`, `SELF_EXCLUDED`, `VALIDATION_ERROR`, `SERVICE_UNAVAILABLE`). **Required ProblemDetail rule for terminal failure replay:** persisted `FAILED` replay for synthetic `WAGER_NOT_COMMITTED` MUST return HTTP `503` with a machine-readable ProblemDetail marker `errorCode: "WAGER_NOT_COMMITTED"` (and `type`/`title` identifying the persisted failure); ambiguous/transient `503` responses use `errorCode: "SERVICE_UNAVAILABLE"` (or network error) without that marker. The UI treats only the exact `WAGER_NOT_COMMITTED` marker as terminal (stops same-key retry); any other `503` is ambiguous/transient (safe same-key retry). `api-designer` must lock this marker in `openapi.yaml`; the existing WI-SE-003 draft's blanket `SERVICE_UNAVAILABLE` mapping for all other `FAILED` replays is insufficient to distinguish terminal replay from ambiguous `503`.
6. **Lobby `GameCatalogItem.launchPath`:** confirm additive nullable `launchPath: string | null`, `classic-3reel` fields (`gameId`, `name`, `category`, `status`, `description`), and `launchPath = null` on all other `COMING_SOON` items.

### 14.2 Assumptions & implementation decisions (decided here; revise only with owner/API review)

- **Guest return path:** Guest clicking **Play Classic 3-Reel** opens the existing auth modal with **Log In** targeting `/login?returnTo=%2Fgames%2Fslots%2Fclassic-3reel` (the valid `launchPath`), so login returns the player to the game. `GuestPlayModal` currently hardcodes `%2F`; WI-SE-010/011 must make `returnTo` per-game for launchable items and keep `/register` behavior safe. This is a small cross-file dependency for the Lobby-card slice.
- **BroadcastChannel event names:** existing `casino/frontend` uses `casino-auth` channel with `logged-out` and `self-excluded`; the spec terms `LOGOUT`/`SELF_EXCLUDED` map to those existing events. Do not introduce a second channel.
- **Header balance synchronization:** reuse the existing `casino:balance-changed` window event that `Shell.tsx` already listens to; dispatch it after wager/settlement balance updates, and let the header refetch `/v1/wallets/me`. On `PAYOUT_PENDING`, only the post-wager balance is dispatched/displayed.
- **Balance vs wallet fetch race:** round-derived balances take precedence during round transitions; use request generation/epoch guards so an earlier wallet fetch cannot overwrite a newer round balance. Never compute `balanceAfterWager + totalWin`.
- **Recovery presentation:** `/rounds/latest` recovered `SETTLED`/`PAYOUT_PENDING` rounds always `SNAP_GRID` (never re-animate). A round resolved from an in-session `POST`/`ROUND_IN_PROGRESS` poll uses `PLAY_STEPS` once when steps first arrive. Poll budget excludes resetting on state transitions within the same episode; manual `Refresh Status` does not automatically restart automatic polling.
- **Muted default:** `Mute audio` controls synthesized WebAudio effects (no external files). Initial `muted` is `audio.defaultMuted` (`true`) on every route mount and is in-memory per mount only (`audio.persistPreference = false`); toggling updates `aria-pressed={muted}` and sends `SET_MUTED { muted }`; the audio context is created lazily after a user gesture and `SET_MUTED` gates all sound.
- **`X-Casino-Client` header:** slot-engine callers explicitly pass `headers: { "X-Casino-Client": "web" }` to `apiRequest` on every call because the current shared client only attaches it when supplied; alternatively shared `apiRequest` may be updated to send it by default in WI-SE-011.
- **Teardown integration:** local `403`/terminal-`401` wipes and the local `SELF_EXCLUDED` broadcast remain owned by the existing shared `apiRequest`/session layer; the slot route registers a direct `subscribeSession` listener that synchronously cancels timers/aborts reads/destroys the bridge during `wipeSession()` before navigation/unmount (§7). The route neither duplicates the broadcast nor relies on catch/useEffect cleanup for bridge destruction.
- **Terminal `503 WAGER_NOT_COMMITTED`:** the UI only treats `503` with ProblemDetail `errorCode = "WAGER_NOT_COMMITTED"` as terminal persisted `FAILED` replay (`SPIN_NOT_COMMITTED`; no same-key retry; `/rounds/latest` recovery; fresh key on next intent). Every other `503`/network failure is treated as ambiguous/transient and may retry with the exact same `Idempotency-Key`.
- **PixiJS version & strict CSP:** the exact PixiJS version is not yet pinned in this docs-only work item; WI-SE-012 must verify the chosen version/plugins render, compile shaders, and complete spins under the strict production CSP with zero violations. Avoid eval-based or inline-style plugins.
- **Unmerged API draft awareness:** the local `docs/slot-openapi-108` branch (WI-SE-003 draft) was reviewed read-only for alignment only; none of its speculative field names are treated as authoritative. This spec follows `specs/classic-3reel-and-ui.md` and [`bridge-contract.md`](bridge-contract.md) canonical types, with the adapter mapping from whatever `openapi.yaml` lands.
- **Shared `Modal` inline style writes:** the existing casino `Modal` primitive uses DOM style property writes for scroll lock; if strict `style-src 'self'` CSP verification flags it in production, replace with class-based scroll lock in frontend scope. The slot module itself must not add inline styles or scripts.

### 14.3 Handoff

- **`frontend-developer` (WI-SE-010/011/012):** implement Lobby card `launchPath` navigation + guest returnTo, lazy `/games/slots/:gameId` route with shared `ADR-005`, React controller/state machine above, typed bridge module under `casino-games/slot-engine/frontend/` per [`bridge-contract.md`](bridge-contract.md), tokens CSS generation from [`tokens.json`](tokens.json), strict CSP and WCAG 2.2 AA checks in §8–§9, and `npm run check` green.
- **`api-designer` (WI-SE-003):** resolve §14.1 questions in `openapi.yaml`; keep §4.3 error mapping aligned.
- **`qa-engineer` (WI-SE-013):** map `AC-UI-1`–`AC-UI-14`, strict CSP, axe accessibility, refresh recovery, pending polling, and teardown ordering into the Slice 1 test plan.
- **Status:** this design is **Ready for `frontend-developer` consumer review**; no blocking open questions remain for implementation, and all `AC-UI-1`–`AC-UI-14` have a documented UI/behavioural contract above.
