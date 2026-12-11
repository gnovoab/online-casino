# Feature Specification (SDD) — Site, Lobby & Access Matrix

**Role:** Business Analyst (`agents/business-analyst.md`)  
**Project:** `online-casino / casino`  
**Feature:** Public Site Browsing, Lobby Game Catalog, and State-Based Access Rules  
**Date:** 2026-12-11  
**Status:** Draft for Review

---

## 1. Overview & Business Goal

The `online-casino` web site must be **publicly accessible without logging in or registering**. Visitors can browse the Lobby, explore available and upcoming games (`Slots`, `Hi-Lo`, `Roulette`, `Blackjack`, `Virtual Sports`), and read the play-money & responsible-gambling notice.

Account-bound actions (Wallet, Profile, playing games) require an **authenticated, `ACTIVE` player**. Self-excluded players are blocked from logging in, registering, depositing, or playing, and any active session is immediately terminated if self-exclusion is triggered.

---

## 2. User States & Access Matrix

| Capability / Area | Guest (Logged Out / Unregistered) | Active Player (Logged In & `ACTIVE`) | Self-Excluded (`SELF_EXCLUDED`) |
| --- | --- | --- | --- |
| Visit Homepage & Public Lobby | ✅ Allowed | ✅ Allowed | ✅ Public site only (unauthenticated) |
| Browse Game Catalog & Game Info | ✅ Allowed | ✅ Allowed | ✅ Public site only (unauthenticated) |
| View Play-Money & Responsible Gambling Notice | ✅ Allowed | ✅ Allowed | ✅ Allowed |
| Click "Play" on a Game | ❌ Prompts **Log In / Register** | ✅ Launches game (or "Coming Soon" in Phase 1) | ❌ Cannot log in or play |
| Access Wallet (Balance, Deposit, Withdraw, History) | ❌ Redirects / prompts **Log In** | ✅ Allowed | ❌ Blocked (`403`) |
| Access Player Profile & `lastLoginAt` | ❌ Redirects / prompts **Log In** | ✅ Allowed | ❌ Blocked (`403`) |
| Register New Account | ✅ Allowed | N/A | ❌ Blocked (`403`) with RG support notice |
| Log In | ✅ Allowed | N/A | ❌ Blocked (`403`) with RG support notice |
| Log Out | N/A | ✅ Allowed (revokes refresh token) | N/A (sessions immediately revoked) |

---

## 3. Lobby Game Catalog (Public)

The Lobby fetches the game catalog from a public endpoint (`GET /v1/lobby/games`, no authentication required). Each catalog item contains:
- `gameId` (e.g., `hi-low`, `slot-classic`, `roulette`, `blackjack`, `virtual-football`, `virtual-basketball`, `virtual-tennis`, `virtual-baseball`)
- `name` (display name)
- `category` (`CASINO_GAME` or `VIRTUAL_SPORT`)
- `status` (`AVAILABLE` or `COMING_SOON` — all items are `COMING_SOON` in Phase 1)
- `description` (short human-readable summary)

---

## 4. Header & Navigation Behavior

- **Guest Header:** Brand logo, Lobby link, **Play-Money Notice**, **Log In** button, **Register** button.
- **Active Player Header:** Brand logo, Lobby link, live **Play-Money Balance** badge, **Wallet** link, **Profile** link (username), **Log Out** button.
- **Self-Excluded State:** When login or registration is blocked due to self-exclusion, or when a logged-in player triggers self-exclusion, the UI displays a clear, non-promotional Responsible Gambling notice (including GAMSTOP support info) and ensures no auth tokens remain stored client-side.

---

## 5. Acceptance Criteria (Given-When-Then)

### AC-SITE-1: Guest Browses Site & Lobby Without Login
- **Given** an unauthenticated Guest visits the site
- **When** the Lobby page loads
- **Then** the public game catalog (`GET /v1/lobby/games`) returns `200 OK`, all games and their statuses (`COMING_SOON` in Phase 1) are displayed, and the header shows **Log In** and **Register** (with no balance or Wallet actions).

### AC-SITE-2: Guest Clicking Play or Wallet Is Prompted to Authenticate
- **Given** an unauthenticated Guest is viewing the Lobby
- **When** they click a game's "Play" button or navigate directly to `/wallet` or `/profile`
- **Then** they are prompted/redirected to **Log In** or **Register**, and any direct backend call to `/v1/wallets/**` or `/v1/players/me` returns `401 Unauthorized`.

### AC-SITE-3: Active Player Sees Live Balance & Full Navigation
- **Given** an authenticated `ACTIVE` Player navigates to the Lobby
- **When** the page loads
- **Then** the header displays their username, live play-money balance, Wallet link, and Log Out button alongside the game catalog.

### AC-SITE-4: Self-Excluded Player Cannot Access Protected Actions
- **Given** a Player has status `SELF_EXCLUDED`
- **When** they attempt to log in, register, or call any protected Wallet/Profile endpoint
- **Then** the backend rejects the request with `403 Forbidden` (`SELF_EXCLUDED` or `GAMSTOP_EXCLUDED`), and the UI displays a Responsible Gambling support notice without promotional banners.

### AC-SITE-5: Immediate Kick-Out Upon In-Session Self-Exclusion
- **Given** a logged-in Player triggers self-exclusion during an active session
- **When** self-exclusion is confirmed
- **Then** their account status becomes `SELF_EXCLUDED`, all refresh tokens are revoked immediately, client tokens are cleared, and the user is returned to the public site with a Responsible Gambling confirmation notice.
