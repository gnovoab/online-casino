# Feature Specification (SDD) — Self-Exclusion Management

**Role:** Business Analyst (`agents/business-analyst.md`)  
**Project:** `online-casino / casino`  
**Feature:** Player-Initiated Internal Self-Exclusion, Anti-Circumvention & Immediate Session Termination  
**Date:** 2026-12-11  
**Status:** Draft for Review

---

## 1. Overview & Business Goal

Any authenticated `ACTIVE` Player can self-exclude from `online-casino` at any time. Self-exclusion is **irreversible while active**, takes effect **immediately** (terminating all active sessions), prevents the player from circumventing the block by registering a new account, and automatically becomes eligible again only after a temporary exclusion period expires (subject to GAMSTOP verification at login).

---

## 2. Self-Exclusion Input & Durations

| Field | Required | Rules / Constraints |
| --- | --- | --- |
| `duration` | Yes | Enum: `SIX_MONTHS`, `ONE_YEAR`, `TWO_YEARS`, `FIVE_YEARS`, `PERMANENT` |
| `currentPassword` | Yes | Verified against the authenticated Player's BCrypt password hash to prevent accidental or unauthorized lockout |

### Duration Mapping (UTC)
- `SIX_MONTHS` → `expiresAt = startsAt + 6 months`
- `ONE_YEAR` → `expiresAt = startsAt + 1 year`
- `TWO_YEARS` → `expiresAt = startsAt + 2 years`
- `FIVE_YEARS` → `expiresAt = startsAt + 5 years`
- `PERMANENT` → `expiresAt = null` (never expires)

---

## 3. Execution Flow (Atomic)

1. **Authenticate & Validate:** Verify the caller has a valid RS256 JWT and status `ACTIVE`, and validate `duration` and `currentPassword`.
2. **Re-verify Password:** Compare `currentPassword` against the Player's stored BCrypt hash. If invalid → reject with `401 Unauthorized` (`INVALID_CREDENTIALS`).
3. **Create Self-Exclusion Record & Update Status (Single ACID Transaction):**
   - Insert into `self_exclusions` with `player_id`, `email_normalized`, salted `identity_hash` (`firstName|lastName|dateOfBirth|postcode`), `duration`, `starts_at = now`, `expires_at`, `active = true`.
   - Update `players.status = SELF_EXCLUDED`.
   - Revoke **all** active `refresh_tokens` for the Player (`revoked_at = now`).
   - Insert an immutable audit entry in `compliance_audit_logs` (`check_type = INTERNAL_SELF_EXCLUSION`, `outcome = SELF_EXCLUSION_ACTIVATED`).
4. **Immediate Enforcement:** Return `201 Created` with the exclusion summary (`selfExclusionId`, `duration`, `startsAt`, `expiresAt`). Any subsequent API call using the old access token is rejected with `403 Forbidden` because protected endpoints verify `ACTIVE` player status. Client clears stored tokens and displays the Responsible Gambling confirmation notice.

---

## 4. Business Rules

- **BR-SE-1 (Irreversible While Active):** There is no endpoint or UI action to cancel or shorten an active self-exclusion.
- **BR-SE-2 (Anti-Circumvention):** Registration checks `self_exclusions` against both normalized `email` and salted `identity_hash` so a self-excluded player cannot bypass the block by registering with a new email address.
- **BR-SE-3 (Automatic Eligibility After Expiry):** At login, if a Player's status is `SELF_EXCLUDED`, the system checks whether any active `self_exclusions` record still covers `now` (`expires_at IS NULL OR expires_at > now`).
  - If an active exclusion still applies → reject with `403 Forbidden` (`SELF_EXCLUDED`).
  - If all internal exclusions have expired (`expires_at <= now`) → mark expired records `active = false`, run the live **GAMSTOP** check (fail-closed), and if GAMSTOP returns `NOT_EXCLUDED` / `PREVIOUSLY_EXCLUDED`, transition Player status back to `ACTIVE` and allow login.
- **BR-SE-4 (Permanent Means Permanent):** A `PERMANENT` self-exclusion (`expires_at IS NULL`) never expires and can never be reactivated via login.

---

## 5. Acceptance Criteria (Given-When-Then)

### AC-SE-1: Successful Temporary Self-Exclusion & Immediate Kick-Out
- **Given** an authenticated `ACTIVE` Player submits `duration = SIX_MONTHS` and their valid `currentPassword`
- **When** `POST /v1/players/me/self-exclusions` is processed
- **Then** `201 Created` returns the exclusion with `expiresAt = startsAt + 6 months`, the Player's status becomes `SELF_EXCLUDED`, all refresh tokens are revoked, an audit log entry is written, and any subsequent call to `/v1/wallets/me` with the previous JWT returns `403 Forbidden`.

### AC-SE-2: Successful Permanent Self-Exclusion
- **Given** an authenticated `ACTIVE` Player submits `duration = PERMANENT` and their valid `currentPassword`
- **When** the request is processed
- **Then** `201 Created` returns `expiresAt = null`, the Player is permanently blocked from logging in or re-registering, and all active sessions are revoked.

### AC-SE-3: Wrong Password Rejected
- **Given** an authenticated `ACTIVE` Player submits an incorrect `currentPassword`
- **When** `POST /v1/players/me/self-exclusions` is processed
- **Then** `401 Unauthorized` (`INVALID_CREDENTIALS`) is returned, no self-exclusion record is created, and the Player remains `ACTIVE`.

### AC-SE-4: Anti-Circumvention on Re-Registration
- **Given** Player A is actively self-excluded
- **When** Player A attempts to register a brand-new account using a different email address but the same `(firstName, lastName, dateOfBirth, postcode)`
- **Then** registration is rejected with `403 Forbidden` (`SELF_EXCLUDED`) due to `identity_hash` match.

### AC-SE-5: Automatic Eligibility After Temporary Expiry (Subject to GAMSTOP)
- **Given** a Player had a `SIX_MONTHS` self-exclusion whose `expiresAt` is now in the past
- **And** GAMSTOP returns `NOT_EXCLUDED`
- **When** the Player logs in with valid credentials
- **Then** the expired exclusion is marked inactive, Player status transitions back to `ACTIVE`, and login succeeds (`200 OK`).

### AC-SE-6: Permanent Exclusion Cannot Be Reactivated
- **Given** a Player has a `PERMANENT` self-exclusion (`expiresAt = null`)
- **When** they attempt to log in at any future date
- **Then** login is rejected with `403 Forbidden` (`SELF_EXCLUDED`).

### AC-SE-7: Self-Exclusion Cannot Be Cancelled or Shortened
- **Given** a Player has an active self-exclusion (any duration)
- **When** any request attempts to cancel, shorten, edit, or delete it (`PATCH`, `PUT`, or `DELETE` on `/v1/players/me/self-exclusions`)
- **Then** the request is rejected (`404 Not Found` or `405 Method Not Allowed`) and the self-exclusion record is unchanged.

### AC-SE-8: Wallet Mutation After Self-Exclusion Is Rejected
- **Given** a Player submits a withdrawal while a self-exclusion request is being processed
- **When** the self-exclusion commits before the withdrawal acquires the wallet row lock
- **Then** the withdrawal is rejected with `403 Forbidden` (`SELF_EXCLUDED`) and the balance is unchanged.
- **Rule:** Wallet mutations must acquire the player's row lock (`SELECT ... FOR UPDATE` on `players` and `wallets`) **before** checking `players.status`. Self-exclusion takes the same lock when updating status.
