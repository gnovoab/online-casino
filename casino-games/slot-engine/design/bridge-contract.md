# Typed React ↔ PixiJS Bridge Contract — `classic-3reel`

**Role:** Product Designer / Frontend Developer author (`agents/02-design/product-designer.md`, `agents/03-build/frontend-developer.md`)
**Project:** `online-casino / casino-games/slot-engine`
**Scope:** Slice 1 `classic-3reel` PixiJS canvas module mounted by `casino/frontend` at `/games/slots/:gameId`
**Date:** 2026-12-17
**Status:** Ready for `frontend-developer` consumer review (WI-SE-011 / WI-SE-012)
**Related Documents:** [`ui-spec.md`](ui-spec.md), [`tokens.json`](tokens.json), [`../specs/classic-3reel-and-ui.md`](../specs/classic-3reel-and-ui.md) (`REQ-UI-001`, `REQ-UI-004`, `REQ-UI-005`, `AC-UI-5`, `AC-UI-10`, `AC-UI-12`), [`../specs/slot-round-lifecycle.md`](../specs/slot-round-lifecycle.md)

This document is the **normative** React ↔ PixiJS bridge contract. `ui-spec.md` references this document and does not duplicate the TypeScript definitions. If a field name differs from the future `casino-games/slot-engine/openapi.yaml` wire schema, React's adapter normalizes generated OpenAPI types into the bridge's internal canonical types below; the bridge never consumes raw HTTP payloads.

---

## 1. Architecture Boundary & State Ownership

```mermaid
flowchart LR
    React["React route controller\n(casino/frontend + slot-engine/frontend React adapter)"]
    Bridge["Typed bridge\nmount / sendCommand / onEvent / destroy"]
    Pixi["PixiJS classic-3reel canvas\n(stateless script player)"]
    API["casino slot-engine REST API\n(server-authoritative)"]
    Wallet["casino GET /v1/wallets/me"]
    React -->|"typed SlotCommand"| Bridge --> Pixi
    Pixi -->|"typed SlotEvent"| Bridge --> React
    React -->|"POST rounds / GET rounds / config"| API
    React -->|"authoritative balance only"| Wallet
```

| State / Responsibility | Owner | Rules |
| --- | --- | --- |
| Player auth session (in-memory RS256 JWT, refresh via `navigator.locks`, cross-tab `BroadcastChannel`) | React / shared `casino/frontend` `ADR-005` layer | Never stored in `localStorage`/`sessionStorage`; PixiJS has no auth access and never sends network requests. |
| Game config (`GET /v1/slots/{gameId}/config`), symbols, paylines, bet tiers, RTP, `mathVersion` | React | Immutable snapshot passed in `initialConfig`; paytable modal is DOM-rendered by React. |
| Round canonical state (`roundId`, status, `steps[]`, `totalWin`, `balanceAfterWager`, `balanceAfterPayout`, `createdAt`, error state) | React | Updated from HTTP responses and polls only. This is the single source of truth for recovery and WebGL context-loss restore. |
| Wallet balance shown in HUD and header | React | Derived from `GET /v1/wallets/me` and explicit `balanceAfterWager` / `balanceAfterPayout` fields per `ui-spec.md` §6. Never computed in PixiJS. |
| Bet selection (`coinValueMinorUnits`), total bet calculation, `Idempotency-Key`, retry/backoff timers, abort controllers | React | PixiJS is never told about idempotency keys or wallet internals; it only hears `PLAY_STEPS` after a round response arrives. |
| `prefers-reduced-motion`, per-mount `muted` state, paytable modal open state, focus management | React | React detects OS media query, renders DOM controls, and owns `muted` (initial `true` from `tokens.audio.defaultMuted`; in-memory only, resets per mount; `aria-pressed={muted}`). It pushes `SET_REDUCED_MOTION` / `SET_MUTED` to the bridge and passes the initial values in `initialConfig`. |
| Renderer, canvas, WebGL context, ticker, textures/buffers, symbol geometry, animation playback cursor, visual-only win overlays | PixiJS module | Ephemeral visual state only. Cancels and resets on `destroy()`. |
| Server-authoritative RNG, symbol stops, payline evaluation, payouts, `totalWin` | `slot-engine` backend | PixiJS **MUST NEVER** roll symbols, compute payouts/line wins, validate a paytable, infer a win, or mutate wallet/balance state. It only renders the server-supplied `grid`, `paylineId`, `symbolId`, `matchCount`, `lineWinMinorUnits`, and `totalWinMinorUnits` values. |

### 1.1 Strictly forbidden inside PixiJS or the bridge

- No `fetch`, `XMLHttpRequest`, WebSocket, or auth-token access.
- No payout calculation, paytable lookup for deciding wins, RNG, `Math.random`, balance arithmetic, or balance display.
- No local mutation of round status; PixiJS cannot transition `PAYOUT_PENDING` to `SETTLED`.
- No `eval`, `new Function`, inline scripts/styles (`style={{...}}` in JSX, `style` attributes, `<style>` injection), dynamic `javascript:` URLs, or third-party remote assets. See §9.
- No `localStorage`, `sessionStorage`, or cookies.

---

## 2. Lifecycle API

```ts
/** Factory exported by casino-games/slot-engine/frontend (classic-3reel module). */
export function createClassic3ReelBridge(): SlotBridge;

export interface SlotBridge {
  /**
   * Mounts the PixiJS renderer/canvas inside `container` using the loaded game config.
   * Subscribers registered via onEvent BEFORE mount receive exactly one READY event.
   * The bridge transitions to `ready` BEFORE dispatching READY; commands issued
   * synchronously inside the READY handler are accepted and processed FIFO.
   * Resolves after the canvas is in the DOM and READY has been dispatched.
   * Rejects (after emitting a fatal RENDER_ERROR event) if the renderer cannot initialize.
   * A bridge instance may be mounted at most once; use a fresh instance after destroy().
   */
  mount(container: HTMLElement, initialConfig: SlotInitialConfig): Promise<void>;

  /**
   * Dispatches a typed command from React to PixiJS.
   * No-op if the bridge is not in the `ready` state (idle, mounting, context-lost, or destroyed).
   * In `ready`, commands are queued and processed in strict FIFO order on the render tick;
   * commands issued inside a READY handler are accepted (bridge is already `ready`).
   * Returns synchronously.
   */
  sendCommand(command: SlotCommand): void;

  /**
   * Subscribes to typed events emitted by PixiJS.
   * Returns an unsubscribe function. Multiple subscribers are allowed.
   * Events are delivered synchronously on the renderer/animation callback or DOM event task.
   */
  onEvent(handler: (event: SlotEvent) => void): () => void;

  /**
   * Synchronously halts all animation tickers, detaches DOM/WebGL listeners,
   * destroys textures/buffers/renderer, and removes the canvas from the DOM.
   * Idempotent; may be called from unmount, LOGOUT, SELF_EXCLUDED, or 403 teardown.
   * After destroy(), all bridge methods are safe no-ops and events are no longer emitted.
   */
  destroy(): void;
}
```

### 2.1 Bridge lifecycle state machine

```text
idle ──mount()──► mounting ──first frame + state=ready──► ready ──dispatch READY──► resolve mount()
                                     │                           │
                                     │ init failure              ├─ webglcontextlost ─► context-lost
                                     ▼                           │                         │
                                  destroyed ◄──destroy()────────┴── webglcontextrestored ◄┘
```

The bridge sets internal state to `ready` **before** dispatching `READY`. Therefore a `READY` handler (or a command sent after `await mount()` resolves) is valid; commands issued synchronously inside the `READY` handler are queued in FIFO order (e.g., `RESIZE` then `SNAP_GRID`). `mount()` resolves only after `READY` has been dispatched.

| State | `mount` | `sendCommand` | `onEvent` | `destroy` |
| --- | --- | --- | --- | --- |
| `idle` | Starts mount; transitions to `mounting` | No-op | Registers handler | Marks `destroyed` (idempotent) |
| `mounting` | Rejects (already mounting/mounted) | No-op (not queued) | Registers handler | Cancels mount, removes partial DOM/canvas, rejects pending `mount` with `SlotBridgeError("DESTROYED")` |
| `ready` | Rejects (already mounted) | Accepted; queued and processed FIFO | Registers handler | Tears down synchronously, transitions to `destroyed` |
| `context-lost` | Rejects | No-op | Registers handler | Tears down synchronously, transitions to `destroyed` |
| `destroyed` | Rejects with `SlotBridgeError("DESTROYED")` | No-op | No-op (returns no-op unsubscribe) | No-op |

**Required React ordering:** create bridge instance → call `onEvent(handler)` → `await bridge.mount(container, initialConfig)` (or handle `READY`) → send `RESIZE` then `SNAP_GRID`/listen for events → on unmount/teardown call `destroy()`. Events emitted before a subscriber registers are not replayed, except that `READY` and `RENDER_ERROR` emitted during `mount()` are delivered to handlers registered before `mount()` was called. Commands sent synchronously from the `READY` handler are accepted and processed FIFO; commands sent while `mounting` are no-ops and are not queued.

---

## 3. Canonical Types

### 3.1 Shared primitives

```ts
/** Strict uppercase ASCII symbol id from config.symbols[].id / math pack. */
export type SymbolId = string;

/**
 * Visible symbol matrix indexed grid[reelIndex][rowIndex]:
 * - outer index = reel, left-to-right (0..reelCount-1)
 * - inner index = visible row, top-to-bottom (0..reelHeights[reel]-1)
 * For classic-3reel: grid.length === 3, and each grid[reel].length === 3.
 */
export type SymbolGrid = readonly (readonly SymbolId[])[];

/** All monetary values on the bridge are exact integer minor units: 1 PLAY = 100. */
export type MinorUnits = number;

export declare class SlotBridgeError extends Error {
  readonly name: "SlotBridgeError";
  readonly code: "DESTROYED" | "ALREADY_MOUNTED" | "MOUNT_FAILED";
}
```

### 3.2 `mount(container, initialConfig)` payload

```ts
export interface SlotInitialConfig {
  readonly gameId: string;
  readonly displayName: string;
  readonly gridDimensions: {
    readonly reelCount: number;            // 3 for classic-3reel
    readonly reelHeights: readonly number[]; // [3, 3, 3] for classic-3reel
  };
  readonly paylines: readonly PaylineDefinition[];
  readonly symbols: readonly SymbolDefinition[];
  /** UI-only hints from GET /config presentation; never affects evaluation. */
  readonly presentation: Readonly<Record<string, unknown>>;
  /** Initial OS/media-query value; live changes via SET_REDUCED_MOTION. */
  readonly reducedMotion: boolean;
  /** Initial audio-muted state; Slice 1 sets this per mount from tokens.audio.defaultMuted (true), in-memory only. */
  readonly muted: boolean;
}

export interface PaylineDefinition {
  readonly paylineId: string;   // e.g. "line-1"
  readonly rows: readonly number[]; // one row index per reel, left-to-right
}

export interface SymbolDefinition {
  readonly id: SymbolId;        // e.g. "CHERRY"
  readonly label: string;       // display label from config, e.g. "Cherry"
  readonly role: "REGULAR" | "WILD" | "SCATTER";
}
```

- `container` must be an attached, non-zero-sized `HTMLElement`; the bridge owns everything inside it and appends exactly one `<canvas>`.
- `initialConfig` is immutable for the bridge instance. Config changes (not expected within a session) require `destroy()` + a fresh bridge instance.
- `initialConfig.presentation.theme` for `classic-3reel` selects the "emerald-orchard cabinet" skin defined in `ui-spec.md` §1; unknown/missing themes fall back to the same default classic-3reel skin.

### 3.3 `sendCommand(command)` — discriminated union

```ts
export type SlotCommand =
  | SnapGridCommand
  | PlayStepsCommand
  | SkipAnimationCommand
  | SetReducedMotionCommand
  | SetMutedCommand
  | ResizeCommand;

export interface SnapGridCommand {
  readonly type: "SNAP_GRID";
  readonly grid: SymbolGrid;
  /** Optional server-provided winning payline highlights for recovered/snap states. */
  readonly winningPaylines?: readonly WinningPaylineHighlight[];
  /** Visual context only; never changes payouts or logic. Default "IDLE_PREVIEW". */
  readonly presentation?:
    | "IDLE_PREVIEW"
    | "RECOVERED_SETTLED"
    | "RECOVERED_PENDING"
    | "CONTEXT_RESTORE";
}

export interface WinningPaylineHighlight {
  readonly paylineId: string;
  readonly symbolId: SymbolId;
  readonly matchCount: number;
}

export interface PlayStepsCommand {
  readonly type: "PLAY_STEPS";
  readonly roundId: string;
  /** Ordered server-authoritative script from the round response. */
  readonly steps: readonly PlayableStep[];
}

export interface SkipAnimationCommand {
  readonly type: "SKIP_ANIMATION";
  /** Skips only the active playback if it belongs to this roundId. */
  readonly roundId: string;
}

export interface SetReducedMotionCommand {
  readonly type: "SET_REDUCED_MOTION";
  readonly reduced: boolean;
}

export interface SetMutedCommand {
  readonly type: "SET_MUTED";
  readonly muted: boolean;
}

export interface ResizeCommand {
  readonly type: "RESIZE";
  /** Container content-box dimensions in CSS pixels (from ResizeObserver). */
  readonly width: number;
  readonly height: number;
  /** Optional device pixel ratio; bridge clamps to a safe maximum (recommended 2). */
  readonly dpr?: number;
}
```

### 3.4 `PLAY_STEPS` payload — playable script steps

The bridge's canonical playable step union for `classic-3reel` is:

```ts
export type PlayableStep = SpinLandStep | PaylineWinStep | RoundCompleteStep;

export interface SpinLandStep {
  readonly type: "SPIN_LAND";
  /** Final 3x3 matrix from the backend; authoritative reel stops. */
  readonly grid: SymbolGrid;
}

export interface PaylineWinStep {
  readonly type: "PAYLINE_WIN";
  readonly paylineId: string;        // must exist in initialConfig.paylines
  readonly symbolId: SymbolId;       // winning (post-substitution) symbol id
  readonly matchCount: number;       // consecutive matching symbols
  readonly lineWinMinorUnits: MinorUnits; // exact positive integer, server-supplied
}

export interface RoundCompleteStep {
  readonly type: "ROUND_COMPLETE";
  readonly totalWinMinorUnits: MinorUnits; // exact integer, 0 for a zero-win round
}
```

**Runtime extension rule (forward compatibility):** React's API adapter MUST ignore additive unknown fields on known step types and MUST drop/skip unknown future step `type` values before constructing `PlayStepsCommand` (it must not hard-fail the whole round if an additive future step appears). For `classic-3reel` Slice 1, `steps[]` always contains `SPIN_LAND` first, zero or more `PAYLINE_WIN` steps in payline order, and exactly one terminal `ROUND_COMPLETE`. `classic-3reel` never emits `SCATTER_WIN`. A `PLAY_STEPS` command whose script does not satisfy this shape is rejected by the bridge with a non-fatal `RENDER_ERROR` (`code: "INVALID_COMMAND"`) and no animation starts.

**Minor-unit rule:** `lineWinMinorUnits` and `totalWinMinorUnits` are exact integer minor units supplied by the server (or normalized losslessly by React from the OpenAPI wire contract). The bridge may display these values and a running total of supplied line wins for presentation only; it must never recompute them from the paytable.

### 3.5 `onEvent(handler)` — discriminated union

```ts
export type SlotEvent =
  | ReadyEvent
  | StepPlayedEvent
  | PlaybackCompleteEvent
  | WebglContextLostEvent
  | WebglContextRestoredEvent
  | RenderErrorEvent;

export interface ReadyEvent {
  readonly type: "READY";
  readonly viewport: {
    readonly width: number; // CSS px
    readonly height: number; // CSS px
    readonly dpr: number;
  };
  readonly webglVersion: 1 | 2;
}

export interface StepPlayedEvent {
  readonly type: "STEP_PLAYED";
  readonly roundId: string;
  /** Zero-based index in the original PLAY_STEPS.steps array. */
  readonly stepIndex: number;
  readonly step: PlayableStep;
}

export interface PlaybackCompleteEvent {
  readonly type: "PLAYBACK_COMPLETE";
  readonly roundId: string;
  readonly totalWinMinorUnits: MinorUnits;
  /** Number of steps in the original script (for diagnostics/reduced-motion handling). */
  readonly stepCount: number;
  /** True when SKIP_ANIMATION or reduced-motion instant path completed the playback. */
  readonly skipped: boolean;
}

export interface WebglContextLostEvent {
  readonly type: "WEBGL_CONTEXT_LOST";
  readonly activeRoundId: string | null;
}

export interface WebglContextRestoredEvent {
  readonly type: "WEBGL_CONTEXT_RESTORED";
  readonly requiresSnapshot: true;
}

export type RenderErrorCode =
  | "WEBGL_UNAVAILABLE"
  | "RENDERER_INIT_FAILED"
  | "INVALID_COMMAND"
  | "ASSET_DECODE_FAILED"
  | "UNKNOWN_RENDER_FAILURE";

export interface RenderErrorEvent {
  readonly type: "RENDER_ERROR";
  readonly code: RenderErrorCode;
  readonly message: string; // user-safe technical summary; never PII/tokens
  readonly fatal: boolean;  // true when no usable canvas remains
  readonly activeRoundId: string | null;
}
```

---

## 4. Command Semantics

| Command | Required behavior | Events emitted | Notes |
| --- | --- | --- | --- |
| `SNAP_GRID` | Cancels any in-flight playback without `PLAYBACK_COMPLETE`; validates grid dimensions against `initialConfig.gridDimensions`; renders the grid immediately with no reel spin; draws static win outlines/numbered badges for `winningPaylines`. Unknown symbol id renders a neutral fallback tile labeled with the id (never crash). | None | Used for idle preview, `/rounds/latest` recovery snap, and `WEBGL_CONTEXT_RESTORED` re-mount snapshot. It is the only way React restores canonical state into a fresh/restored canvas. `presentation` only changes static caption treatment; no payout logic. |
| `PLAY_STEPS` | Validates `steps` shape and grid dimensions; cancels any previous playback; plays in exact order: `SPIN_LAND` reel settle animation → each `PAYLINE_WIN` highlight/numbered badge/running win display → `ROUND_COMPLETE` final win presentation. Never computes payouts. | `STEP_PLAYED` for each step when its presentation starts; one `PLAYBACK_COMPLETE` after the terminal step settles. | If `reducedMotion` is active, use the calm path in `ui-spec.md` §9.6 and §10 (short fade/instant snap, no blur/flash/particles). `activeRoundId` becomes `roundId` until complete/cancel. |
| `SKIP_ANIMATION` | If `roundId` matches the active playback, immediately renders the final grid and all win highlights/running total from the already-received steps, then ends playback. If it does not match, no-op. | One `PLAYBACK_COMPLETE` with `skipped: true`; no `STEP_PLAYED` events for skipped steps. | Used by the reduced-motion instant path (or an optional future skip control; Slice 1 does not require a separate Skip button). |
| `SET_REDUCED_MOTION` | Stores the flag for future playback. If playback is active, the current non-terminal animation adapts immediately to calm timings without restarting the round or altering results. | None | React also calls this on live OS `matchMedia` changes. |
| `SET_MUTED` | Sets the audio gate. All synthesized reel/win audio is silent while `muted === true`; no external audio assets. Audio context is created lazily on the first user gesture. | None | React owns per-mount in-memory muted state (initial `true` from `tokens.audio.defaultMuted`, reset on remount) and renders the Mute audio button (`aria-pressed={muted}`; true = muted). |
| `RESIZE` | Resizes renderer/canvas backing store to `width × height` (CSS px) with DPR, recomputes cell geometry, redraws the current grid/overlays. Does not cancel playback. If `width`/`height` are non-positive, ignore. | None | React observes the container with `ResizeObserver` and sends debounced (at most one per animation frame) `RESIZE` after `READY` and on changes. |

**Command ordering rule:** `SNAP_GRID` and `PLAY_STEPS` both replace the current visual scene; the last one processed wins. React never dispatches `PLAY_STEPS` before a round response is received and never dispatches `PLAY_STEPS` for an unresolved (`INITIATED` / `WAGER_UNKNOWN`) round.

---

## 5. Event Semantics & Ordering

### 5.1 Event contract

| Event | Emitted exactly when | Ordering / duplicate rules |
| --- | --- | --- |
| `READY` | Once after `mount()` initializes the renderer, appends the canvas, renders the first frame, and transitions internal state to `ready` (before the `mount()` promise resolves). Commands issued synchronously in the `READY` handler are accepted and processed FIFO. On context restoration, readiness is signalled by `WEBGL_CONTEXT_RESTORED` instead; `READY` is not re-emitted. | Exactly once per bridge instance. |
| `STEP_PLAYED` | When each script step's visual presentation begins (including `ROUND_COMPLETE`). | Strictly increasing `stepIndex`; no duplicates for the same `roundId`; none after `PLAYBACK_COMPLETE`/`SNAP_GRID` cancellation. |
| `PLAYBACK_COMPLETE` | Once after the terminal step’s final frame settles, or after `SKIP_ANIMATION`/instant reduced-motion completion. | Exactly once per accepted `PLAY_STEPS`; never after a cancelled playback (cancelled by a newer `SNAP_GRID`/`PLAY_STEPS` or `destroy()`). |
| `WEBGL_CONTEXT_LOST` | Synchronously after the canvas receives `webglcontextlost` and the bridge calls `event.preventDefault()` (required so the browser may restore). | May occur multiple times over the bridge lifetime; cancels active playback and emits no `PLAYBACK_COMPLETE` for the interrupted playback. |
| `WEBGL_CONTEXT_RESTORED` | After browser `webglcontextrestored` and the bridge has re-initialized the renderer and canvas for receiving a snapshot (`requiresSnapshot: true`). | Exactly once per successful restore; bridge waits in ready state for React's `SNAP_GRID` and emits no automatic playback. |
| `RENDER_ERROR` | On fatal renderer/WebGL initialization failure, invalid command payload, or unrecoverable render error. Before rejecting `mount()`, a fatal error is emitted. | `fatal: true` means React must destroy the bridge instance and show the recovery/fallback overlay; `fatal: false` means the bridge remains ready. `message` is safe to log/display and contains no PII or tokens. |

### 5.2 `PLAY_STEPS` phase timing (normal motion)

| Phase | Approximate duration (token) | Visual result |
| --- | --- | --- |
| `SPIN_LAND` spin-up/blur | `game.timings.reelSpin` = 900 ms, reels staggered `reelStagger` = 180 ms | Each reel spins down and settles left-to-right onto `grid[reel]` positions. Decorative blur cycles deterministically through `initialConfig.symbols` with no RNG, then settles onto the exact server grid cells. |
| Reel settle lock | `reelSettle` = 650 ms | Each reel locks with the exact server symbol and emits `STEP_PLAYED`. |
| Each `PAYLINE_WIN` | `paylineWinHold` = 900 ms, `paylineStagger` = 120 ms | Payline geometry stroke + numbered badge (`Line N`), winning cells get outline + win label, running win total updates from supplied `lineWinMinorUnits`. |
| `ROUND_COMPLETE` | `roundComplete` = 400 ms | Final win/no-win presentation; emits `STEP_PLAYED` then `PLAYBACK_COMPLETE`. |

Under `prefers-reduced-motion: reduce`, `SPIN_LAND` is an instant grid snap (0–120 ms opacity fade), each `PAYLINE_WIN` uses a 120 ms static outline reveal with no motion/particles/flashing, and `ROUND_COMPLETE` uses a 120 ms calm fade; the bridge still emits `STEP_PLAYED` / `PLAYBACK_COMPLETE` in order. React may also send `SKIP_ANIMATION` when the user requests an immediate result.

---

## 6. WebGL Context Loss & Restore

1. PixiJS installs DOM listeners on the canvas for `webglcontextlost` and `webglcontextrestored` before `READY`.
2. On `webglcontextlost`: call `event.preventDefault()`, stop tickers/playback immediately, mark renderer unavailable (`context-lost`), emit `WEBGL_CONTEXT_LOST` with `activeRoundId`. Do not emit `PLAYBACK_COMPLETE` for interrupted playback.
3. React handles `WEBGL_CONTEXT_LOST` per `ui-spec.md` §4.8: preserves canonical round state in memory, sets `contextLost = true`, pauses new spin initiation, and displays the non-crashing overlay **"Graphics context interrupted — restoring display…"** with a **Reload Display** action.
4. On `webglcontextrestored`: re-create renderer resources/textures against the same canvas/container, enter `ready`, emit `WEBGL_CONTEXT_RESTORED` with `requiresSnapshot: true`. The bridge does **not** auto-replay old steps and does **not** auto-submit a spin.
5. React responds to `WEBGL_CONTEXT_RESTORED` by sending `SNAP_GRID` with the canonical grid (from the latest processed round response or `/rounds/latest`, or the idle preview grid), plus winning highlights if the canonical round is `SETTLED`/`PAYOUT_PENDING` and was won. If a `PLAY_STEPS` playback was interrupted, React clears its playback-busy flag after dispatching `SNAP_GRID`; round status/balance/polling remain exactly as React last recorded them.
6. If restoration does not occur (or the user chooses **Reload Display**), React:
   - increments a bridge-mount generation,
   - calls `destroy()` on the old bridge (idempotent),
   - creates a fresh bridge, subscribes, calls `mount(container, initialConfig)` (with current reduced-motion/muted values),
   - waits for `READY`, then sends `SNAP_GRID` with the same canonical snapshot.
   - **Never** re-submits `POST /rounds` and never mints a new `Idempotency-Key` as part of display recovery. `PAYOUT_PENDING` polling continues unchanged.
7. Fatal `RENDER_ERROR` follows the same React overlay/recovery path as context loss with user-safe copy **"Graphics could not start. Reload display to continue."**; if reload fails twice, show a non-promotional link **Back to Lobby** and leave server round state untouched. No spin is submitted while rendering is unavailable (except recovery polling/status reads already in flight).

---

## 7. Teardown Ordering — `LOGOUT` / `SELF_EXCLUDED` / `403 SELF_EXCLUDED`

Teardown is triggered by **any** of:
1. `BroadcastChannel` message `{ type: "logged-out" }` or `{ type: "self-excluded" }` on channel `casino-auth` from another tab (the existing `casino/frontend` naming that implements the spec's `LOGOUT` / `SELF_EXCLUDED` terms);
2. `slot-engine` returning `403 SELF_EXCLUDED` (proxied from `casino` `WAGER`, including `POST /rounds` or polling);
3. `casino`'s `GET /v1/wallets/me` returning `403 SELF_EXCLUDED` / `GAMSTOP_EXCLUDED`, or token refresh returning `403 SELF_EXCLUDED` / terminal `401` session expiry.

### 7.1 Shared-layer behavior (must be integrated, not bypassed)

The existing `casino/frontend` shared layer owns auth wipe and broadcast:

- `apiRequest` on mapped `403 SELF_EXCLUDED`/`GAMSTOP_EXCLUDED` synchronously calls `wipeSession(true)` then `broadcastAuthEvent("self-excluded")` **before** throwing `ApiError`.
- `apiRequest` on terminal `401` refresh failure synchronously calls `wipeSession(false)` before throwing.
- `AuthProvider` handles cross-tab `logged-out`/`self-excluded` by calling `wipeSession(...)`.
- `wipeSession` synchronously bumps the auth generation and notifies `subscribeSession` listeners; `ProtectedRoute` then redirects/unmounts the route.
- The shared client attaches `X-Casino-Client: web` only when callers pass `headers`; slot-engine callers pass it explicitly on every call.

### 7.2 Required synchronous route teardown (normative)

The route MUST NOT rely on a promise `catch` or React `useEffect` cleanup for bridge destruction: shared wipe/redirect can run before either. Register a direct `subscribeSession` listener at route mount; when it observes a session loss/generation change (`getStoredSession() === null` or `excluded` change), synchronously run the latched `teardownForSessionLoss()` **inside the `wipeSession()` notification** (before `apiRequest` throws/broadcasts and before React rerenders/navigates):

1. **Latch teardown guard.** Set a synchronous `teardownRequested` ref/generation first. Every async continuation, retry, poll timer callback, command dispatcher, and state setter checks this ref and returns immediately. No new `POST`, poll, or bridge command may begin after this step.
2. **Cancel timers and abort non-mutating requests.** Clear all polling/backoff/retry timers (`clearTimeout`), cancel queued `requestAnimationFrame` callbacks, and call `AbortController.abort()` on pending non-mutating requests (`GET /config`, `GET /rounds/latest`, `GET /rounds/{roundId}`, `GET /v1/wallets/me`). Do **not** abort or retry an in-flight mutating `POST /rounds`; detach its response handler (late responses are ignored via the teardown guard) because the server outcome remains authoritative and must not be re-spun.
3. **Destroy the PixiJS bridge immediately.** Call `bridge.destroy()` synchronously; halt ticker/animations, remove `webglcontextlost`/`webglcontextrestored`/DOM listeners, dispose textures/buffers/renderer, and remove the `<canvas>` from the container. Detach the `ResizeObserver`, `matchMedia` change listener, and custom-event listeners.
4. **Do not wipe auth or broadcast from the route listener.** The shared layer owns these:
   - local `403 SELF_EXCLUDED`/`GAMSTOP_EXCLUDED`: `apiRequest` `wipeSession(true)` (triggers step 1–3 synchronously) → `broadcastAuthEvent("self-excluded")` once → throws `ApiError`. The route does **not** re-broadcast or wipe again.
   - cross-tab `logged-out`/`self-excluded`: `AuthProvider` `wipeSession(...)` (triggers route listener) and does not re-broadcast. The route does not broadcast a received event.
   - terminal `401`: shared refresh failure `wipeSession(false)` (triggers route listener) before throw. No `SELF_EXCLUDED` broadcast.
   - Never touch `localStorage`, `sessionStorage`, or tokens in DOM.
5. **Navigation** is performed by the shared routing layer from wiped auth state (`ProtectedRoute` / router):
   - `SELF_EXCLUDED` → `/responsible-gambling` with the urgent non-promotional Responsible Gambling notice (*"Your self-exclusion is now active. All sessions have been signed out."*, `role="alert"`; zero promotional chrome);
   - `LOGOUT` (cross-tab) → `/login?returnTo=<encoded current game path>` with *"You were signed out in another tab. Sign in again to continue."*;
   - terminal `401` → `/login?returnTo=<encoded current game path>` with *"Your session has expired. Please sign in again."*
   - Any route-level `navigate` uses `{ replace: true }`; the route catch must not issue a second navigation/redirect after the latched teardown.
6. **Unmount cleanup** repeats `bridge.destroy()` (idempotent), clears listeners/timers, drops local state; no PixiJS canvas or slot chunk work remains mounted.

### 7.3 Runtime order summary

| Trigger | Synchronous sequence before navigation |
| --- | --- |
| Local `403 SELF_EXCLUDED` | `apiRequest` `wipeSession(true)` → route `subscribeSession` listener latches, clears timers/aborts reads, `bridge.destroy()` → `apiRequest` `broadcastAuthEvent("self-excluded")` → throw; route catch no-ops; `ProtectedRoute` redirects `/responsible-gambling`. |
| Cross-tab `LOGOUT` / `SELF_EXCLUDED` | `AuthProvider` `wipeSession(...)` → same route listener teardown → `ProtectedRoute` redirects `/login?...` or `/responsible-gambling`. |
| Terminal `401` | shared refresh failure `wipeSession(false)` → same route listener teardown → `ProtectedRoute` redirects `/login?...` with session-expired banner. |

**Ordering invariants:** route teardown (latch, timer cancellation, read aborts, `bridge.destroy()`) is synchronous within `wipeSession()` notification and completes before throw/broadcast/navigation/unmount; shared `apiRequest`/session layer is the single owner of `wipeSession` and local-403 broadcast; no duplicate broadcast; navigation last; no retries/timers/WebGL survive; teardown is idempotent if triggered twice.

**`destroy()` internal checklist** (all synchronous): stop ticker/`app.ticker`; remove `webglcontextlost`/`webglcontextrestored` and DOM listeners; dispose all textures, sprites, graphics, render targets, shader programs; call `renderer.destroy(true)` / `app.destroy(true, { children: true, texture: true, ... })` compatible with the pinned PixiJS version; remove the canvas element; clear event handlers; mark state `destroyed`.

---

## 8. React Sequence for a Spin (Normative Flow)

```text
mount: subscribe onEvent → bridge.mount(container, initialConfig)
       bridge transitions to ready BEFORE emitting READY; mount resolves after READY dispatch
       → commands sent synchronously inside READY handler are accepted FIFO:
         RESIZE(width,height) then SNAP_GRID(canonical preview/recovered grid)
       → receive config/wallet/latest → build canonical state → start bounded polling if needed

spin click (guarded):
  guard: not spinning && not playbackBusy && not polling && not contextLost && not modalOpen && not torn down
  disable Spin + bet controls synchronously (ref guard + disabled state)
  mint one Idempotency-Key (crypto.randomUUID) for this exact bet intent
  POST /v1/slots/{gameId}/rounds { coinValueMinorUnits } with Idempotency-Key and X-Casino-Client: web
  on 200:
     FIRST validate/normalize full round (status, fields, steps[] adapter) — if malformed for
       SETTLED/PAYOUT_PENDING, handle fatal safe error WITHOUT applying balance/canonical state
     set canonical round; update displayed balance per ui-spec §5.3 (dispatch casino:balance-changed)
     if SETTLED/PAYOUT_PENDING: sendCommand({ type: "PLAY_STEPS", roundId, steps: normalizedSteps })
     if PAYOUT_PENDING: start bounded polling immediately (first poll 1s) while playback runs
     await PLAYBACK_COMPLETE (or context-loss restore) before re-enabling per round status
  on 202/409 ROUND_IN_PROGRESS:
     do NOT mint a new key; poll GET /rounds/{roundId} honoring Retry-After/backoff
  on 503 ProblemDetail errorCode = WAGER_NOT_COMMITTED (terminal persisted FAILED replay):
     stop same-key retry; clear intent; SPIN_NOT_COMMITTED; GET /rounds/latest recovery;
     next Spin mints a fresh key; never fabricate balance/outcome
  on network/timeout/ambiguous 503 (no WAGER_NOT_COMMITTED marker):
     preserve exact key/body; safe Retry of same intent (no new key); no fabricated balance
  on 422 INSUFFICIENT_FUNDS / 403 SELF_EXCLUDED / 404 / 400 / 409 other:
     map per ui-spec §4; shared apiRequest performs 403 wipe+broadcast; route session listener tears down §7
```

`RENDER_ERROR`, `WEBGL_CONTEXT_LOST`, `WEBGL_CONTEXT_RESTORED`, and teardown never trigger a new `POST /rounds`.

---

## 9. Strict CSP Constraints Applying to the Bridge & PixiJS Module

- Production policy MUST omit `'unsafe-eval'` and `'unsafe-inline'` from `script-src` (AC-UI-12). The bridge must not use `eval`, `new Function`, `setTimeout(string)`, string-to-code shader helpers, or inline `<script>`/`<style>` injection.
- Only bundled ES modules loaded from the same origin may execute. WebGL shader source strings passed to `gl.shaderSource` are compiled by WebGL, not JavaScript `eval`, and are CSP-safe. Do not add a PixiJS plugin or dependency that evaluates code or injects inline styles/scripts at runtime.
- Styling uses static CSS classes and generated `--slot-3reel-*` / `--casino-*` custom properties only. Do not set inline `style` attributes; use `RESIZE` + canvas attributes for sizing. CSS custom properties from a static stylesheet are allowed; injecting `<style>` tags or `style={{...}}` from JS is forbidden.
- Canvas text/labels rendered by PixiJS use bundled/system fonts and in-memory geometry/textures; no remote images, fonts, or scripts. `connect-src` is needed only for same-origin API calls (`'self'`).
- Vite production build: avoid legacy/eval-using plugins, avoid `build.sourcemap: "inline"`/eval source maps, keep dynamic `import()` for the `/games/slots/:gameId` route so the PixiJS chunk is code-split, and verify the production output (not the Vite dev server) under the strict CSP header. CI/QA must assert zero `securitypolicyviolation`/console CSP errors while mounting, compiling shaders, and completing a spin (see `ui-spec.md` §9 and WI-SE-013).

---

## 10. Open Contract Questions (Non-Blocking; owner `api-designer` WI-SE-003)

These are wire-contract naming/shape questions only; the bridge's canonical types above are fixed for WI-SE-011/012, with a small adapter mapping the published OpenAPI schema into them:

1. **Step win amount fields:** this contract expects exact integer minor-unit fields (`lineWinMinorUnits`, `totalWinMinorUnits`) in the bridge payload. Confirm whether `openapi.yaml` also exposes integer minor units in `steps[]` (recommended; avoids float conversion) or uses decimal `lineWin`/`totalWin` strings/numbers that React must map losslessly.
2. **Round payload nullability:** confirm `steps`, `totalWin`, `mathModelId`, `mathVersion`, `mathHash` are `null` on unresolved statuses (`INITIATED`, `WAGER_UNKNOWN`, pre-resolution `FAILED`/`RECONCILIATION_REQUIRED`) as assumed in `ui-spec.md` §4.6 and §5.2; the adapter must handle both absent and null defensively.
3. **`202` vs `409 ROUND_IN_PROGRESS`:** confirm exact status and body shape (`roundId`, `status`, `Retry-After` header) for in-flight same-key replay; the UI supports both and prefers `Retry-After`, falling back to the bounded backoff schedule.
4. **Config field names:** confirm `displayName`, `gridDimensions.reelHeights`, `paylines[].paylineId`/`rows`, `symbols[].id`/`label`/`role`, `paytable[].symbolId`/`matchCount`/`scope`/`payInCredits`, `coinValuesMinorUnits`, `defaultCoinValueMinorUnits`, `costInCredits`, `targetRtpBps`, `mathVersion`, `presentation` from `GET /config`.
5. **Idempotency & error codes:** confirm `Idempotency-Key` format/header and RFC 7807 `errorCode` values used by UI state mapping (`GAME_NOT_FOUND`, `ROUND_NOT_FOUND`, `ROUND_IN_PROGRESS`, `ACTIVE_ROUND_IN_PROGRESS`, `INSUFFICIENT_FUNDS`, `IDEMPOTENCY_KEY_CONFLICT`, `RATE_LIMIT_EXCEEDED`, `SELF_EXCLUDED`, `VALIDATION_ERROR`, `SERVICE_UNAVAILABLE`).
6. **Lobby `GameCatalogItem.launchPath`:** confirm additive nullable `launchPath: string | null` and `classic-3reel` catalog fields (`gameId`, `name`, `category`, `status`, `description`).
7. **Terminal persisted `FAILED` replay marker (required for safe 503 mapping):** the architecture persists synthetic `failure_code='WAGER_NOT_COMMITTED'` / `failure_http_status=503` and replays it as RFC 7807 `503`. `openapi.yaml` MUST make this replay distinguishable from an ambiguous/transient `503`: recommended `errorCode: "WAGER_NOT_COMMITTED"` on HTTP `503` (with identifying `type`/`title`), while ambiguous/transient `503` uses `errorCode: "SERVICE_UNAVAILABLE"` (or network error). The UI treats only the exact `WAGER_NOT_COMMITTED` marker as terminal persisted failure (stops same-key retry, `SPIN_NOT_COMMITTED`, `/rounds/latest` recovery, fresh key on next intent); every other `503`/network error is ambiguous/transient and may safely retry the exact same `Idempotency-Key`. The existing WI-SE-003 draft's blanket `SERVICE_UNAVAILABLE` mapping for all other `FAILED` replays does not satisfy this distinction.
