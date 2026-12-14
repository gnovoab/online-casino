# Phase 1 UI Specification — `online-casino / casino`

**Role:** Product Designer (`agents/02-design/product-designer.md`)  
**Project:** `online-casino / casino` (Phase 1 SPA)  
**Design Tokens:** [`tokens.json`](tokens.json)  
**Source Specs:**
- [`../specs/site-and-lobby.md`](../specs/site-and-lobby.md) (`AC-SITE-1..5`)
- [`../specs/player-registration.md`](../specs/player-registration.md) (`AC-REG-1..9`)
- [`../specs/player-login.md`](../specs/player-login.md) (`AC-LOG-1..9`)
- [`../specs/wallet.md`](../specs/wallet.md) (`AC-WAL-1..9`)
- [`../specs/self-exclusion.md`](../specs/self-exclusion.md) (`BR-SE-1..4`, `AC-SE-1..8`)
- [`../specs/cross-cutting-nfr.md`](../specs/cross-cutting-nfr.md) (`AC-NFR-1`)
- [`../architecture-phase-1.md`](../architecture-phase-1.md) (`ADR-005`)
- [`../openapi-phase-1.yaml`](../openapi-phase-1.yaml)

**Date:** 2026-12-14  
**Status:** Pending Stage-2 Human Design Sign-Off (Gate before Slice 1.4 Frontend Implementation)

---

## 1. Global Application Shell & Navigation

All styling consumes CSS custom properties generated from [`tokens.json`](tokens.json) (prefix `--casino-*`). Raw hex colors, ad-hoc pixel values, and one-off inline styles are forbidden in feature modules.

### 1.1 Landmarks & Persistent Chrome
- **Skip Link:** First focusable element on every route: `Skip to main content` (visually hidden until `:focus-visible`, jumps focus to `<main id="main-content" tabIndex={-1}>`).
- **Header (`<header>`):** Sticky top bar (`zIndex.sticky`, `surface.primary`, bottom border `border.subtle`). All anchor/focusable scroll targets apply `scroll-margin-top` >= sticky header height (`4.5rem`) so focused elements are never obscured.
  - **Persistent Play-Money & 18+ Badge:** Visible in every user state (`status.neutralBg`, `status.neutralText`, `status.neutralBorder`): `PLAY-MONEY ONLY · 18+`.
  - **Navigation (`<nav aria-label="Primary">`):**
    - **Guest (Logged Out):** Brand link (`/`), `Lobby` (`/`), `Responsible Gambling` (`/responsible-gambling`), `Log In` button (`/login`), `Register` primary button (`/register`). No balance, Wallet, or Profile links (`AC-SITE-1`).
    - **Active Player (`ACTIVE`):** Brand link (`/`), `Lobby` (`/`), `Responsible Gambling` (`/responsible-gambling`), live **Balance Badge** (`tabular-nums`, e.g., `250.00 PLAY`, links to `/wallet`, updates inside `aria-live="polite"`), `Wallet` (`/wallet`), `Profile` (`/profile`, displays `username`), `Log Out` button (`AC-SITE-3`).
    - **Session Bootstrap (`loading` on initial reload, per `ADR-005`):** Brand link, persistent `PLAY-MONEY ONLY · 18+` badge, static links (`Lobby`, `Responsible Gambling`), and `Skeleton` placeholders (`aria-busy="true"`) in the right-hand auth slot to prevent Guest/Player header flicker and keep `CLS <= 0.1`.
    - **Self-Excluded (`SELF_EXCLUDED`):** Immediately reverts to Guest header; zero account/wallet controls and zero promotional chrome (`AC-SITE-4`, `AC-SITE-5`).
- **Main (`<main id="main-content">`):** Centered content container (max-width `breakpoints.xl` for Lobby/Wallet; narrow reading/form container `32rem`–`40rem` for Auth, Profile, Self-Exclusion, Responsible Gambling) on `surface.canvas`. Exactly one `<h1>` per route.
- **Footer (`<footer>`):** Persistent Play-Money & Responsible Gambling strip on `surface.primary`: *"For-fun play-money platform (`PLAY` credits have no monetary value). Strictly 18+."* + direct link to `/responsible-gambling`.

---

## 2. Route Map & Access Matrix

| Route | Screen | Access Guard | Guest (Unauthenticated) | Active Player (`ACTIVE`) | Self-Excluded (`SELF_EXCLUDED`) |
| --- | --- | --- | --- | --- | --- |
| `/` | Casino Lobby | Public | Full catalog (`GET /v1/lobby/games`), category filter, Play-Money notice. Clicking **Play** opens Guest Auth `Modal` (`AC-SITE-1`, `AC-SITE-2`). | Full catalog, live header balance, **Play** shows Phase 1 `"Coming Soon"` state (`AC-SITE-3`). | Unauthenticated public view only; cannot log in or play (`AC-SITE-4`). |
| `/register` | Player Registration | Public (redirect `ACTIVE` → `/`) | Registration form (`POST /v1/auth/register`). On `201`, displays confirmation & routes to `/login` with success `Banner`. | Redirects immediately to `/`. | Blocked with `403` (`SELF_EXCLUDED` / `GAMSTOP_EXCLUDED`); shows non-promotional RG notice (`AC-REG-5`, `AC-REG-6`). |
| `/login` | Player Login | Public (redirect `ACTIVE` → validated `returnTo` or `/`) | Login form (`POST /v1/auth/login`). On `200`, redirects to validated `returnTo` or `/`. | Redirects immediately to validated `returnTo` or `/`. | Blocked with `403` (`SELF_EXCLUDED` / `GAMSTOP_EXCLUDED`); clears any session and shows non-promotional RG notice (`AC-LOG-4`, `AC-LOG-5`). |
| `/responsible-gambling` | Responsible Gambling & GAMSTOP Info | Public | Non-promotional support, play-money disclaimer, GAMSTOP links. Zero promotional chrome. | Same non-promotional view + direct link to `/self-exclusion`. | Same non-promotional view; displays assertive confirmation banner when redirected post-exclusion (`AC-SITE-4`, `AC-SITE-5`). |
| `/wallet` | Play-Money Wallet | Protected (`ACTIVE` only) | Redirects to `/login?returnTo=%2Fwallet` (`AC-SITE-2`). | Live balance (`GET /v1/wallets/me`), Deposit, Withdraw, filterable/paginated Transaction History (`AC-WAL-1..9`). | Backend returns `403 SELF_EXCLUDED`; session cleared immediately and redirected to `/responsible-gambling` (`AC-WAL-8`). |
| `/profile` | Player Profile | Protected (`ACTIVE` only) | Redirects to `/login?returnTo=%2Fprofile` (`AC-SITE-2`). | Displays `username`, `email`, `firstName`, `lastName`, `status`, `createdAt`, `lastLoginAt` + link to `/self-exclusion`. | Backend returns `403 SELF_EXCLUDED`; session cleared immediately and redirected to `/responsible-gambling` (`AC-SITE-4`). |
| `/self-exclusion` | Self-Exclusion Management | Protected (`ACTIVE` only) | Redirects to `/login?returnTo=%2Fself-exclusion` (`AC-SITE-2`). | Irreversible self-exclusion form (`duration`, `currentPassword`, confirmation). On `201`, clears session and redirects to `/responsible-gambling` (`AC-SE-1..3`, `AC-SITE-5`). | Cannot access; session cleared and redirected to `/responsible-gambling` (`AC-SE-7`). |

### 2.1 Guest "Play" CTA Modal & Validated `returnTo` Redirect
- **Guest "Play" CTA (`AC-SITE-2`):** Clicking any game card's primary action as a Guest opens a `Modal` (`"Sign in to play <Game Name>"`) explaining that an `ACTIVE` 18+ account is required for play-money games, with two actions:
  1. **Log In** (primary `Button`) → navigates to `/login?returnTo=%2F`.
  2. **Create Account** (secondary `Button`) → navigates to `/register`.
  3. **Continue Browsing** (tertiary/close `Button` or `Escape`) → closes modal and restores focus to the triggering game card button.
- **`returnTo` Validation Rule (Security & UX):** Before redirecting after login, validate `returnTo`:
  - Must be a relative same-origin path starting with a single `/` (e.g., `/wallet`, `/profile`, `/self-exclusion`).
  - Reject protocol-relative paths (`//...`), absolute URLs (`http://`, `https://`), `javascript:` schemes, backslashes, or auth routes (`/login`, `/register`).
  - Any invalid or missing `returnTo` falls back safely to `/`.

---

## 3. ADR-005 User-Visible Session & Cross-Tab States

Transport mechanics (`__Secure-casino_rt` cookie, `X-Casino-Client: web`, `navigator.locks`, `BroadcastChannel`) are defined in [`../architecture-phase-1.md`](../architecture-phase-1.md) (`ADR-005`). The UI must surface the following user-visible states consistently across all routes:

| Event / Condition | Visible UI Behavior | Politeness / Announcement |
| --- | --- | --- |
| **Initial page reload (silent refresh in flight)** | Public routes render content immediately with a header auth-slot `Skeleton`. Protected routes (`/wallet`, `/profile`, `/self-exclusion`) render a full-page content `Skeleton` (`aria-busy="true"`) until bootstrap resolves — never flash `/login` prematurely. | `aria-busy="true"` on skeleton region; no intrusive alert. |
| **Silent refresh fails (`401`) on protected route** | Redirect cleanly to `/login?returnTo=<validated-path>` and show informational `Banner`: *"Your session has expired. Please sign in again."* | `aria-live="polite"` |
| **Cross-tab `LOGOUT` event** | Open tabs on protected routes immediately clear sensitive DOM state and redirect to `/login` with informational `Banner`: *"You were signed out in another tab. Sign in again to continue."* Open tabs on public routes revert the header to Guest state without losing scroll position. | `aria-live="polite"` |
| **In-session or cross-tab `SELF_EXCLUDED` event** | All open tabs immediately clear visible player/wallet state and redirect to `/responsible-gambling` with an urgent confirmation `Banner`: *"Your self-exclusion is now active. All sessions have been signed out."* Zero promotional elements rendered. | `role="alert"` (`aria-live="assertive"`) |
| **Explicit Logout (`POST /v1/auth/logout`)** | `Log Out` button enters `disabled` + loading state while request is in flight (prevents double-submit). On `204`, clears UI session state and navigates to `/` with informational `Banner`: *"You have been signed out."* | `aria-live="polite"` |

---

## 4. Global RFC 9457 `ProblemDetail` API Error Mapping

All backend errors return `application/problem+json` (`type`, `title`, `status`, `detail`, `errorCode`, optional `fieldErrors[]`). Never render raw stack traces, internal IDs, or PII.

| HTTP Status | `errorCode` | User-Safe Copy & UI Treatment | Politeness |
| --- | --- | --- | --- |
| `400` | `VALIDATION_ERROR` | Top-of-form error summary `Banner` (`status.dangerBg`) + inline field errors mapped from `fieldErrors[].field` → `<Input>`/`<Select>` `aria-describedby`. Focus moves to error summary (multi-field) or first invalid field (single-field). | `role="alert"` |
| `400` | `INVALID_DATE_RANGE` | Inline validation error on Wallet Transaction History `from`/`to` filter bar: *"Start date must be on or before end date."* (`AC-WAL-7`). | `role="alert"` |
| `401` | `INVALID_CREDENTIALS` | On `/login`: generic non-enumerating `Banner` *"Invalid email/username or password."* (`AC-LOG-2`, `AC-LOG-9`). On `/self-exclusion`: inline error on `currentPassword` *"Current password is incorrect. Your account remains active."* (`AC-SE-3`). | `role="alert"` |
| `401` | *(expired / missing / reused session)* | Clear client session state; redirect protected routes to `/login?returnTo=<path>` with *"Your session has expired. Please sign in again."* | `aria-live="polite"` |
| `403` | `SELF_EXCLUDED` / `GAMSTOP_EXCLUDED` | Clear any client session state. Render non-promotional `Banner` (`status.dangerBg`): *"Access is blocked because an active self-exclusion or GAMSTOP exclusion applies to this account."* with direct link to `/responsible-gambling` and GAMSTOP support details. Zero promotional chrome (`AC-SITE-4`, `AC-REG-5..6`, `AC-LOG-4..5`, `AC-WAL-8`). | `role="alert"` |
| `409` | `PLAYER_ALREADY_EXISTS` | On `/register`: `Banner` (`status.dangerBg`) *"An account with this email or username already exists."* (`AC-REG-4`). | `role="alert"` |
| `409` | `IDEMPOTENCY_KEY_CONFLICT` | On `/wallet`: `Banner` (`status.dangerBg`) *"This request conflicted with an earlier transaction key. Please review your recent transactions before submitting a new request."* Reset pending idempotency key (`AC-WAL-2`). | `role="alert"` |
| `422` | `UNDERAGE_APPLICANT` | On `/register`: `Banner` + inline `dateOfBirth` error *"You must be at least 18 years old to register."* (`AC-REG-3`). | `role="alert"` |
| `422` | `INSUFFICIENT_FUNDS` | On `/wallet` Withdraw: `Banner` + inline `amount` error *"Insufficient play-money balance for this withdrawal."* (`AC-WAL-3`, `AC-WAL-4`). | `role="alert"` |
| `423` | `ACCOUNT_LOCKED` | On `/login`: `Banner` (`status.warningBg` or `status.dangerBg`) reading `Retry-After` header (seconds) to render live `MM:SS` countdown: *"Account temporarily locked after repeated failed attempts. Try again in MM:SS."* (fallback if header absent: *"Try again in up to 15 minutes."*). Disable submit while countdown > 0 (`AC-LOG-3`). | `role="alert"` |
| `429` | `RATE_LIMIT_EXCEEDED` | `Banner` (`status.warningBg`) honoring `Retry-After` header: *"Too many requests. Please wait `<N>` seconds before trying again."* Disable the triggering submit button for the `Retry-After` interval (`AC-NFR-1`). | `role="alert"` |
| `503` | `COMPLIANCE_CHECK_UNAVAILABLE` | Non-destructive degraded-service `Banner` (`status.warningBg`) on `/register` and `/login`: *"Compliance verification (GAMSTOP) is temporarily unavailable. For your protection, this request cannot be completed right now. Please try again shortly."* Keep form values intact (except password on retry if desired); never bypass (`AC-REG-8`, `AC-LOG-6`). | `role="alert"` |
| `503` / Network | *(service / network failure)* | Non-destructive degraded-service `Banner` (`status.warningBg`) with a **Retry** action. For Wallet deposit/withdrawal network timeouts, preserve the exact in-flight `Idempotency-Key` on Retry until a terminal response is received or the user edits the amount (`AC-WAL-2`, `AC-WAL-9`). | `role="alert"` |

---

## 5. Per-Screen Specifications & State Matrices

### 5.1 `/` — Casino Lobby (`AC-SITE-1`, `AC-SITE-2`, `AC-SITE-3`)
- **Layout:** Page heading (`<h1>Casino Lobby</h1>`) + Play-Money informational strip + Category filter bar (`All`, `Casino Games`, `Virtual Sports` mapped to `ALL`, `CASINO_GAME`, `VIRTUAL_SPORT`) + Responsive CSS grid of `Card` items (`1` col at `xs`, `2` cols at `sm`/`md`, `3`–`4` cols at `lg`/`xl`).
- **Card Content:** `name` (`<h2>`), category label, `Badge` (`COMING_SOON` → `status.warningBg` / `status.warningText`; `AVAILABLE` → `status.successBg` / `status.successText`), `description`, and CTA `Button`:
  - Guest: `Play` button → opens Guest Auth `Modal`.
  - Active Player (`status === COMING_SOON`): disabled `Button` labeled `Coming Soon` (with `aria-disabled="true"` and helper text).
  - Active Player (`status === AVAILABLE`, Phase 2+): primary `Button` labeled `Play <name>`.

| State | Behavior & Components |
| --- | --- |
| **`default`** | Displays game `Card` grid from `GET /v1/lobby/games` and active category filter (`aria-pressed="true"` on selected filter button). |
| **`loading` / skeleton** | Initial catalog fetch renders a responsive grid of 6 `Card` `Skeleton` placeholders (`aria-busy="true"`). Header auth slot shows `Skeleton` during `ADR-005` silent refresh bootstrap. |
| **`empty`** | When `games` is empty or a category filter returns 0 items, render `EmptyState` (*"No games match this category right now."*) with a single primary action: `Show All Games`. |
| **Inline `validation error`** | N/A (filter uses constrained category controls). |
| **`ProblemDetail` / API error** | On `5xx` or network failure from `GET /v1/lobby/games`, render non-destructive `Banner` (`status.warningBg`) *"We couldn't load the game catalog right now."* with a `Retry` button (`role="alert"`). |
| **`permission-denied` / unauthenticated** | Public route; Guests browse freely. Clicking `Play` opens the Guest Auth `Modal` (not a dead end). |
| **`disabled` / double-submit** | `COMING_SOON` buttons for authenticated players are non-interactive (`disabled`); `Retry` button disables while refetch is in flight. |

---

### 5.2 `/register` — Player Registration (`AC-REG-1..9`, `AC-NFR-1`)
- **Layout:** Centered `Card` (`max-width: 40rem`) with `<h1>Create Play-Money Account</h1>`, brief 18+ & play-money subtitle, and grouped form sections (`<fieldset>` + `<legend>`):
  1. **Personal Details:** `firstName`, `lastName`, `dateOfBirth` (`type="date"`, hint: *"You must be 18 or older"*).
  2. **Address:** `addressLine1`, `city`, `postcode` (normalized uppercase on submit), `country` (`Select` or 2-letter ISO code input defaulting to `GB`).
  3. **Account Credentials:** `email` (`type="email"`, `autoComplete="email"`), `username` (`autoComplete="username"`, hint: *"3–32 characters: letters, numbers, underscores"*), `password` (`type="password"`, `autoComplete="new-password"`, hint: *"At least 8 characters"* + accessible show/hide toggle button).
- **Primary Action:** `Create Account` (`Button`, primary) + secondary link `Already have an account? Log In` (`/login`).

| State | Behavior & Components |
| --- | --- |
| **`default`** | Clean form with visible `<label>`s, inline constraints via `aria-describedby`, and enabled `Create Account` button. |
| **`loading` / skeleton** | During `ADR-005` bootstrap: auth form renders `Skeleton` briefly before deciding Guest vs. redirect-to-`/`. During `POST /v1/auth/register`: submit button shows spinner + `"Creating account..."` and is `disabled` (`aria-busy="true"`). |
| **`empty`** | Initial blank inputs (except optional `country = GB` default); submitting empty form triggers inline validation errors. |
| **Inline `validation error`** | Client-side validation mirrors OpenAPI bounds (`firstName` 1–64, `lastName` 1–64, `dateOfBirth` valid date & >= 18y, `addressLine1` 1–128, `city` 1–64, `postcode` 2–16, `country` `^[A-Z]{2}$`, `email` valid <= 254, `username` `^[a-zA-Z0-9_]{3,32}$`, `password` 8–128). Renders top-of-form error summary + per-field `aria-invalid="true"` & `aria-describedby`. |
| **`ProblemDetail` / API error** | `400 VALIDATION_ERROR` (maps `fieldErrors[]`), `409 PLAYER_ALREADY_EXISTS`, `422 UNDERAGE_APPLICANT` (highlights `dateOfBirth`), `403 SELF_EXCLUDED` / `GAMSTOP_EXCLUDED` (non-promotional RG `Banner` + `/responsible-gambling` link, zero upsells), `429 RATE_LIMIT_EXCEEDED` (`Retry-After` cooldown), `503 COMPLIANCE_CHECK_UNAVAILABLE` (fail-closed degraded `Banner`). |
| **`permission-denied` / unauthenticated** | Authenticated `ACTIVE` players visiting `/register` are redirected to `/`. |
| **`disabled` / double-submit** | `Create Account` button is `disabled` while request is in flight and during any `429 Retry-After` countdown. |

---

### 5.3 `/login` — Player Login (`AC-LOG-1..9`, `AC-NFR-1`, `ADR-005`)
- **Layout:** Centered `Card` (`max-width: 30rem`) with `<h1>Sign In</h1>`, optional contextual `Banner` (registration success, session expired, or cross-tab logout), form fields:
  - `identifier` (`<Input>`, label `"Email or Username"`, `autoComplete="username"`).
  - `password` (`<Input>`, `type="password"`, label `"Password"`, `autoComplete="current-password"`, accessible show/hide toggle).
- **Primary Action:** `Sign In` (`Button`, primary) + secondary link `New here? Create an account` (`/register`).

| State | Behavior & Components |
| --- | --- |
| **`default`** | Clean form with `identifier` and `password` inputs; optional contextual banner if redirected from `/register`, protected route, or cross-tab logout. |
| **`loading` / skeleton** | During `ADR-005` bootstrap: compact `Skeleton` card (`aria-busy="true"`). During `POST /v1/auth/login`: `Sign In` button enters `"Signing in..."` disabled state. |
| **`empty`** | Blank fields on initial load; submitting empty triggers inline validation errors. |
| **Inline `validation error`** | Required `identifier` (3–254 chars) and `password` (8–128 chars). Sets `aria-invalid="true"`, links messages via `aria-describedby`, moves focus to error summary / first invalid input. |
| **`ProblemDetail` / API error** | `401 INVALID_CREDENTIALS` (generic non-enumerating copy), `423 ACCOUNT_LOCKED` (live `Retry-After` countdown banner + disabled submit), `403 SELF_EXCLUDED` / `GAMSTOP_EXCLUDED` (non-promotional RG `Banner` + link to `/responsible-gambling`, zero promotional chrome), `429 RATE_LIMIT_EXCEEDED` (`Retry-After` countdown), `503 COMPLIANCE_CHECK_UNAVAILABLE` (fail-closed GAMSTOP degraded `Banner`). |
| **`permission-denied` / unauthenticated** | Authenticated `ACTIVE` players visiting `/login` are redirected to validated `returnTo` or `/`. |
| **`disabled` / double-submit** | `Sign In` button is `disabled` while login request is in flight, during `423` lockout countdown, and during `429 Retry-After` cooldown. |

---

### 5.4 `/wallet` — Play-Money Wallet (`AC-WAL-1..9`, `AC-NFR-1`, `ADR-005`)
- **Layout:** `<h1>Play-Money Wallet</h1>` + Play-Money reminder (`"PLAY credits are for fun only and have no cash value."`) + three structured sections:
  1. **Balance Summary `Card`:** Large `tabular-nums` balance (`250.00 PLAY`), `updatedAt` timestamp (localized + UTC tooltip), `Refresh Balance` button. Balance updates announce via `aria-live="polite"`.
  2. **Simulated Deposit & Withdrawal Panel:** Two clearly labeled `Card` forms (or accessible tablist `Deposit` / `Withdraw` with `role="tablist"`):
     - `amount` (`<Input type="text" inputMode="decimal">`, label `"Amount (PLAY)"`, hint `"1.00 to 10,000.00 PLAY, up to 2 decimal places"`).
     - Submit `Button` (`Deposit Play-Money` / `Withdraw Play-Money`).
     - **Idempotency UX:** Generates a UUID v4 `Idempotency-Key` on submit; reuses that key if retrying after a network timeout; resets key on terminal response (`200`, `400`, `409`, `422`) or when `amount` changes.
  3. **Transaction History Section:**
     - **Filter Bar:** `Type` (`Select`: `All`, `DEPOSIT`, `WITHDRAWAL`), `From` (date-time input), `To` (date-time input), `Apply Filters` and `Clear Filters` buttons.
     - **`Table`:** Columns `Date (UTC)`, `Type` (`Badge`), `Amount` (`tabular-nums`), `Balance After` (`tabular-nums`). Newest-first (`createdAt DESC`). On narrow viewports (`< 640px`), either wraps in an accessible horizontally scrollable region (`tabIndex={0}`, `aria-label="Transaction history table"`) or stacks into labeled key-value cards with zero page-level horizontal overflow.
     - **Pagination Controls:** `Previous`, `"Page X of Y (Z total)"`, `Next` (`aria-live="polite"` on page change).

| State | Behavior & Components |
| --- | --- |
| **`default`** | Displays live balance (`GET /v1/wallets/me`), Deposit/Withdraw forms, and newest-first paginated transaction `Table` (`GET /v1/wallets/me/transactions`). Successful deposit/withdrawal updates balance + prepends/refetches history and shows a `status.successBg` `Banner` (`aria-live="polite"`). |
| **`loading` / skeleton** | `ADR-005` bootstrap renders full-page `Skeleton` (`aria-busy="true"`). Balance card and transaction table render independent `Skeleton` states during initial load/refetch. Deposit/Withdraw submit disables button and shows `"Processing..."`. |
| **`empty`** | When `totalItems === 0` (new account with `0.00 PLAY` or filter yields 0 results): render `EmptyState` inside Transaction History. For a brand-new account: *"No transactions yet. Make a simulated play-money deposit to get started."* (action focuses the Deposit amount input). For an active filter: *"No transactions match your filters."* with primary action `Clear Filters`. |
| **Inline `validation error`** | Rejects missing amount, non-numeric input, `<= 0`, `< 1.00`, `> 10,000.00`, or `> 2` decimal places (`AC-WAL-5`). Filter bar validates `from <= to` before querying (`AC-WAL-7`). |
| **`ProblemDetail` / API error** | `400 VALIDATION_ERROR`, `400 INVALID_DATE_RANGE`, `409 IDEMPOTENCY_KEY_CONFLICT` (resets key + advises checking history), `422 INSUFFICIENT_FUNDS` (highlights Withdraw amount), `429 RATE_LIMIT_EXCEEDED` (`Retry-After` disable), `403 SELF_EXCLUDED` (immediate session clear + redirect to `/responsible-gambling`), `503`/network error (degraded `Banner` with `Retry` preserving in-flight `Idempotency-Key`). |
| **`permission-denied` / unauthenticated** | Unauthenticated visitor redirects to `/login?returnTo=%2Fwallet`. `403 SELF_EXCLUDED` clears session and redirects to `/responsible-gambling`. |
| **`disabled` / double-submit** | Deposit/Withdraw submit buttons are `disabled` while a mutation is in flight (preventing duplicate clicks) and during `429 Retry-After` cooldown. Pagination `Previous`/`Next` disabled on first/last page. |

---

### 5.5 `/profile` — Player Profile (`AC-SITE-2`, `AC-SITE-3`, `AC-SITE-4`)
- **Layout:** Centered `Card` (`max-width: 40rem`) with `<h1>Player Profile</h1>` and a semantic description list (`<dl>`) displaying:
  - `Username` (`username`)
  - `Email` (`email`)
  - `Name` (`firstName` + `lastName`)
  - `Account Status` (`Badge`: `ACTIVE` in `status.successBg`)
  - `Member Since` (`createdAt`)
  - `Previous Sign-In` (`lastLoginAt` from hydrated auth session; displays `"First sign-in"` when `null` — see §9 Contract Alignment)
- **Responsible Gambling Section (`Card`):** Clear, non-promotional card linking directly to `/self-exclusion` (*"Manage Self-Exclusion"*) and `/responsible-gambling`.

| State | Behavior & Components |
| --- | --- |
| **`default`** | Displays profile details from `GET /v1/players/me` plus `lastLoginAt` from auth session and link to `/self-exclusion`. |
| **`loading` / skeleton** | `ADR-005` bootstrap and `GET /v1/players/me` fetch render a `Skeleton` list (`aria-busy="true"`). |
| **`empty`** | If `lastLoginAt` is `null` (first login), displays `"First sign-in"` rather than blank text. |
| **Inline `validation error`** | N/A (read-only profile view in Phase 1). |
| **`ProblemDetail` / API error** | `401` redirects to `/login?returnTo=%2Fprofile`. `403 SELF_EXCLUDED` clears session and redirects to `/responsible-gambling`. `5xx`/network error renders non-destructive `Banner` (`status.warningBg`) with `Retry`. |
| **`permission-denied` / unauthenticated** | Unauthenticated visitor redirects to `/login?returnTo=%2Fprofile`. |
| **`disabled` / double-submit** | `Retry` button disables while refetch is in flight. |

---

### 5.6 `/self-exclusion` — Self-Exclusion Management (`BR-SE-1..4`, `AC-SE-1..8`, `AC-SITE-5`, `AC-NFR-1`)
- **Layout:** Centered `Card` (`max-width: 38rem`) with **zero promotional chrome, zero game links, and zero retention dark patterns**.
  - `<h1>Self-Exclusion</h1>`
  - **Irreversibility Warning `Banner`** (`status.dangerBg`, `status.dangerBorder`, `status.dangerText`): *"Self-exclusion takes effect immediately and cannot be cancelled, shortened, or reversed while active. All active sessions will be signed out."*
  - **Form Controls:**
    1. `duration` (`Select` or radio group):
       - `SIX_MONTHS` — `"6 Months (cannot be lifted early)"`
       - `ONE_YEAR` — `"1 Year (cannot be lifted early)"`
       - `TWO_YEARS` — `"2 Years (cannot be lifted early)"`
       - `FIVE_YEARS` — `"5 Years (cannot be lifted early)"`
       - `PERMANENT` — `"Permanent (account can never be reactivated)"`
    2. **Dynamic Consequence Summary:** Plain-language readout showing the selected duration and whether it expires automatically after the period (subject to GAMSTOP check) or is permanent (`BR-SE-3`, `BR-SE-4`).
    3. `currentPassword` (`<Input type="password">`, label `"Confirm Current Password"`, `autoComplete="current-password"`).
    4. **Explicit Acknowledgment Checkbox (unchecked by default):** *"I understand that self-exclusion is immediate, irreversible while active, and cannot be cancelled or shortened."*
    5. **Primary Action (`Button`, `danger` variant):** `Review & Confirm Self-Exclusion` → opens a final **Confirmation `Modal`** reiterating the chosen duration and irreversibility, with `Confirm Self-Exclusion` (`danger` button) and `Cancel` (secondary button).
  - **Explicitly Absent Affordances (`BR-SE-1`, `AC-SE-7`):** There are NO cancel, shorten, pause, edit, or undo buttons anywhere on this screen or elsewhere in the application.

| State | Behavior & Components |
| --- | --- |
| **`default`** | Displays irreversibility warning, duration selector, `currentPassword` field, unchecked acknowledgment checkbox, and primary action button. |
| **`loading` / skeleton** | `ADR-005` bootstrap renders `Skeleton` (`aria-busy="true"`). While `POST /v1/players/me/self-exclusions` is in flight, modal `Confirm Self-Exclusion` button shows `"Activating self-exclusion..."` and both modal buttons are `disabled`; `Escape` is suppressed while request is in flight. |
| **`empty`** | Initial form has no pre-checked acknowledgment and empty `currentPassword`. |
| **Inline `validation error`** | Requires valid `duration`, `currentPassword` (8–128 chars), and checked acknowledgment box before opening the confirmation modal. Links field errors via `aria-invalid` + `aria-describedby`. |
| **`ProblemDetail` / API error** | `401 INVALID_CREDENTIALS` closes modal, focuses `currentPassword`, and shows inline error *"Current password is incorrect. Your account remains active."* (`AC-SE-3`). `400 VALIDATION_ERROR` maps `fieldErrors[]`. `403 SELF_EXCLUDED` clears session and redirects to `/responsible-gambling`. `429 RATE_LIMIT_EXCEEDED` shows `Retry-After` banner and disables submit (`AC-NFR-1`). `5xx`/network error closes modal and shows non-destructive retry banner. |
| **`permission-denied` / unauthenticated** | Unauthenticated visitor redirects to `/login?returnTo=%2Fself-exclusion`. |
| **`disabled` / double-submit** | Submit is `disabled` until acknowledgment is checked and during in-flight submission or `429` cooldown. On `201 Created`, immediately clears client session, broadcasts `SELF_EXCLUDED` (`ADR-005`), and redirects to `/responsible-gambling` with assertive confirmation banner (`AC-SE-1`, `AC-SE-2`, `AC-SITE-5`). |

---

### 5.7 `/responsible-gambling` — Responsible Gambling & GAMSTOP Support (`AC-SITE-4`, `AC-SITE-5`)
- **Layout:** Calm, high-legibility reading layout (`max-width: 44rem`) using neutral surfaces (`surface.primary`, `status.neutralBg`). **Zero promotional banners, zero game cards, zero deposit CTAs, zero retention prompts.**
  - `<h1>Responsible Gambling & Support</h1>`
  - **Conditional Post-Exclusion / Blocked `Banner`:** Rendered when navigated via self-exclusion confirmation (`201`), cross-tab `SELF_EXCLUDED`, or `403 SELF_EXCLUDED`/`GAMSTOP_EXCLUDED` (`role="alert"`). Displays exclusion duration/expiry summary if just activated (`startsAt`, `expiresAt` or `"Permanent"`).
  - **Play-Money & 18+ Statement:** Clarifies that `online-casino` uses `PLAY` credits with no real-money value and enforces 18+ eligibility.
  - **GAMSTOP & Independent Support Resources:** Clear external links (with `rel="noopener noreferrer"` and accessible text) to GAMSTOP (`https://www.gamstop.co.uk/`), BeGambleAware (`https://www.begambleaware.org/`), and GamCare (`https://www.gamcare.org.uk/`).
  - **Conditional Self-Exclusion Link:** Shown *only* when the viewer is an authenticated `ACTIVE` player (*"Need a break? Set up self-exclusion"* → `/self-exclusion`). Never shown to self-excluded users.

| State | Behavior & Components |
| --- | --- |
| **`default`** | Static non-promotional support content + GAMSTOP resources (and conditional `/self-exclusion` link for `ACTIVE` players). |
| **`loading` / skeleton** | Content renders immediately without blocking on auth; only the header auth slot shows `Skeleton` during `ADR-005` bootstrap. |
| **`empty`** | N/A (static informational page; always has content). |
| **Inline `validation error`** | N/A (no form inputs). |
| **`ProblemDetail` / API error** | N/A (no required API call on load; renders reliably even if backend is degraded). |
| **`permission-denied` / unauthenticated** | Public route accessible to Guests, `ACTIVE` players, and `SELF_EXCLUDED` users alike. |
| **`disabled` / double-submit** | N/A (navigation links only). |

---

## 6. Responsible Gambling & Self-Exclusion UI Guardrails

| Guardrail | Requirement & Enforcement |
| --- | --- |
| **Persistent Play-Money & 18+ Notice** | Always visible in `<header>` badge (`PLAY-MONEY ONLY · 18+`) and `<footer>` disclaimer across all 7 routes (`AC-SITE-1`). |
| **Zero Promotional Chrome** | `/responsible-gambling`, `/self-exclusion`, and all `403 SELF_EXCLUDED` / `GAMSTOP_EXCLUDED` views must contain **zero** game cards, promotional banners, deposit CTAs, or retention prompts (`AC-SITE-4`). |
| **Irreversibility & Confirmation Friction** | `/self-exclusion` requires: (1) prominent danger warning banner, (2) explicit duration choice (`SIX_MONTHS`..`PERMANENT`), (3) `currentPassword` verification, (4) unchecked irreversibility checkbox, and (5) final confirmation `Modal` (`AC-SE-1..3`). |
| **No Cancel / Shorten Affordance** | Zero UI controls or links to cancel, shorten, pause, or delete an active self-exclusion (`BR-SE-1`, `AC-SE-7`). |
| **Immediate Session-Clear Feedback** | On `201 Created` (or `403 SELF_EXCLUDED` / cross-tab broadcast), immediately remove in-memory auth state and sensitive UI data, redirect to `/responsible-gambling`, and announce via `role="alert"` (`AC-SITE-5`, `ADR-005`). |

---

## 7. WCAG 2.2 AA Accessibility Specification

- **Color Contrast:** All text pairings >= `4.5:1`; large text (`>= 18pt` / `14pt` bold), input borders (`border.default`), and `:focus-visible` indicators (`focus.ring`) >= `3.0:1`. Verified mathematically in [`tokens.json`](tokens.json) (`color.contrastPairings`). Never rely on color alone to convey status (pair status colors with explicit text labels/icons).
- **Touch & Pointer Targets:** Minimum `24x24` CSS px for all interactive controls (WCAG 2.2 AA 2.5.8); `44x44` CSS px minimum (`spacing.11`) for primary buttons, form inputs, navigation links, and mobile controls.
- **Keyboard Navigation & Focus Visibility:**
  - Logical DOM tab order matching visual reading order (Skip link → Header nav → Main content → Footer).
  - Every interactive element renders a visible `:focus-visible` outline: `2px solid var(--casino-focus-ring)` with `2px` offset (`--casino-focus-ring-offset`). Never set `outline: none` without an equivalent high-contrast replacement.
  - Non-obscured focus: sticky header height matched with `scroll-margin-top: 4.5rem`.
- **Modals (`Modal` primitive):**
  - `role="dialog"`, `aria-modal="true"`, `aria-labelledby` pointing to modal title, optional `aria-describedby`.
  - Trap `Tab` / `Shift+Tab` inside the modal while open; set initial focus to the modal title or primary safe control.
  - Close on `Escape` (suppressed only while an irreversible API request is in flight).
  - Restore focus to the exact element that opened the modal upon close.
- **Forms & Error Association:**
  - Every `<input>` and `<select>` has an explicit `<label htmlFor="...">` (never placeholder-only labels).
  - Invalid controls set `aria-invalid="true"` and reference helper + error element IDs via `aria-describedby`.
  - Multi-field errors render a top-of-form error summary (`tabIndex={-1}`, `role="alert"`) with anchor links to each invalid field; on failed submit, move focus to the error summary (multi-field) or first invalid input (single-field).
- **Heading Hierarchy & Landmarks:** One `<h1>` per route; sequential `<h2>`/`<h3>` with no skipped levels; `<header>`, `<nav>`, `<main>`, `<footer>`.
- **`aria-live` Politeness Split:**
  - **`aria-live="polite"`:** Wallet balance updates, lobby category filter result count, transaction table pagination updates, routine success banners (deposit/withdraw applied, logged out), session-expired / cross-tab logout notices.
  - **`aria-live="assertive"` / `role="alert"`:** Urgent blocking errors (`403 SELF_EXCLUDED` / `GAMSTOP_EXCLUDED`, `423 ACCOUNT_LOCKED`, `429 RATE_LIMIT_EXCEEDED`, `503` fail-closed GAMSTOP), form submission errors, and self-exclusion activation confirmation.
- **Motion (`prefers-reduced-motion`):** Under `@media (prefers-reduced-motion: reduce)`, map transition durations to `motion.duration.reduced` (`0ms`) and disable skeleton shimmer animations.
- **Responsive Reflow (`320px` / `400%` Zoom):** Single-column stacked layouts at `breakpoints.xs` (`320px`) with zero horizontal page scroll for reading content. Transaction History `Table` uses either a focusable horizontal scroll container or stacked cards below `breakpoints.sm` (`640px`).
- **Performance Budgets:** Target `LCP <= 2.5s`, `INP <= 200ms`, `CLS <= 0.1`, and enforce CI Vite production bundle-size budget.

---

## 8. Shared Primitive Inventory (Reuse-First)

All feature screens must compose these 10 shared primitives (implemented in `src/components/` by `frontend-developer`). Do not re-implement form controls, alerts, or dialogs inside feature modules.

| Primitive | Variants / Props | Token Mapping | Accessibility Contract |
| --- | --- | --- | --- |
| `Button` | `primary`, `secondary`, `danger`, `ghost`; `loading`, `disabled` | `brand.primary`, `status.dangerSolid`, `disabled.*`, `radius.md`, min height `spacing.11` (`44px`) | Native `<button>`, `aria-busy` when loading, `disabled` prevents double-submit, `:focus-visible` ring. |
| `Input` | `text`, `email`, `password` (with show/hide toggle), `date`, `decimal`; `label`, `hint`, `error` | `surface.primary`, `border.default`, `status.dangerBorder`, `radius.md`, min height `spacing.11` | Explicit `<label htmlFor>`, `aria-invalid`, `aria-describedby` linking hint & error. |
| `Select` | `label`, `options`, `hint`, `error`, `disabled` | Same as `Input` | Native `<select>` with `<label htmlFor>`, `aria-invalid`, `aria-describedby`. |
| `Modal` | `open`, `onClose`, `title`, `closeOnEscape`, `initialFocusRef` | `surface.primary`, `surface.overlay`, `radius.lg`, `elevation.lg`, `zIndex.modal` | `role="dialog"`, `aria-modal="true"`, `aria-labelledby`, focus trap, `Escape` handling, focus restore. |
| `Banner` | `info`, `success`, `warning`, `danger`; `politeness` (`polite` \| `assertive`) | `status.*Bg`, `status.*Border`, `status.*Text`, `radius.md` | Maps `polite` → `role="status"` (`aria-live="polite"`), `assertive` → `role="alert"`. |
| `Badge` | `neutral`, `info`, `success`, `warning`, `danger` | `status.*Bg`, `status.*Text`, `radius.full`, `typography.scale.xs` | Always contains readable text (never color-only dot). |
| `Card` | `elevated`, `outlined`, `subtle` | `surface.primary`, `border.subtle`, `radius.lg`, `elevation.sm`, `spacing.6` | Semantic `<section>` or `<article>` with heading where appropriate. |
| `Table` | `columns`, `rows`, `caption`, `loading`, `empty` | `surface.primary`, `surface.secondary` header, `border.subtle`, `tabular-nums` for amounts | Semantic `<table>`, `<caption>` (visible or sr-only), `<th scope="col">`, responsive overflow/card wrapper. |
| `Skeleton` | `text`, `rect`, `card`, `tableRow` | `surface.secondary`, `surface.tertiary`, `motion.duration.reduced` | Container sets `aria-busy="true"`; decorative shapes use `aria-hidden="true"`. |
| `EmptyState` | `title`, `description`, `primaryAction` | `surface.primary`, `text.primary`, `text.secondary`, `spacing.8` | Semantic heading + single clear next action button when applicable. |

---

## 9. Contract Alignment & Stage-2 Sign-Off Gate

### 9.1 API Designer Contract Notes (No Phase 1 Blocker)
1. **`lastLoginAt` source on `/profile`:** In `casino/openapi-phase-1.yaml`, `lastLoginAt` is returned on `AuthTokenResponse` (`POST /v1/auth/login` and `POST /v1/auth/refresh`), while `PlayerProfileResponse` (`GET /v1/players/me`) omits `lastLoginAt`. For Phase 1, `/profile` reads `lastLoginAt` from the hydrated in-memory auth session (rendering `"First sign-in"` when `null`). Flagged for `api-designer` to consider adding `lastLoginAt` to `PlayerProfileResponse` in a future minor version if standalone profile fetches need it.
2. **`GET /v1/lobby/games` error responses:** `openapi-phase-1.yaml` documents only `200`. The UI spec still defines a retryable `5xx`/network fallback state so the Lobby degrades gracefully.

### 9.2 Stage-2 Human Design Sign-Off Checklist
Before `frontend-developer` starts Slice 1.4 implementation, the Code Owner verifies and approves:
- [ ] All 7 Phase 1 routes, access guards, and `AC-SITE-*`, `AC-REG-*`, `AC-LOG-*`, `AC-WAL-*`, `AC-SE-*`, `AC-NFR-1` journeys are covered in `casino/design/ui-spec.md`.
- [ ] All 7 required UI states (`default`, `loading`/skeleton including `ADR-005` bootstrap, `empty`, inline `validation error`, `ProblemDetail` API errors, `permission-denied`, `disabled`) are specified per screen.
- [ ] Responsible Gambling and Self-Exclusion guardrails (persistent `PLAY`/18+ notice, zero promotional chrome, irreversibility confirmation friction, no cancel/shorten affordance, immediate session-clear redirect) are approved.
- [ ] `casino/design/tokens.json` semantic palette, typography, spacing, motion, and WCAG 2.2 AA contrast pairings are approved.
