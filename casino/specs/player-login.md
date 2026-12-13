# Feature Specification (SDD) — Player Login & Session

**Role:** Business Analyst (`agents/business-analyst.md`)  
**Project:** `online-casino / casino`  
**Feature:** Player Login, Lockout, Login-Time Self-Exclusion/GAMSTOP Check, Token Refresh & Logout  
**Date:** 2026-12-11  
**Revised:** 2026-12-13 (ADR-005 cookie transport & AC-LOG-8 cookie-only logout)  
**Status:** Draft for Review

---

## 1. Overview & Business Goal

Player Login & Session authenticates registered players using either their **email or username** and password, protects accounts against brute-force attacks, enforces **live self-exclusion and GAMSTOP compliance** at every sign-in, and issues short-lived RS256 JWT access tokens paired with rotating, revocable refresh tokens.

---

## 2. Login, Refresh & Logout Data Model

### Login Input
| Field | Required | Rules / Constraints |
| --- | --- | --- |
| `identifier` | Yes | Email or username (trimmed, 3–254 chars) |
| `password` | Yes | 8–128 chars, verified against BCrypt hash |

### Login / Refresh Output
- **JSON body** (omits `refreshToken`):
  - `accessToken`: Short-lived RS256 JWT (15 min TTL)
  - `tokenType`: `Bearer`
  - `expiresInSeconds`: `900`
  - `lastLoginAt`: Previous successful login timestamp (UTC, nullable on first login)
- **Refresh cookie (`Set-Cookie`):**
  - `__Secure-casino_rt`: Opaque random token (7-day TTL, rotated on every refresh, stored hashed server-side), delivered via host-only cookie with `HttpOnly`, `Secure`, `SameSite=Strict`, `Path=/v1/auth`

---

## 3. Execution Order (Login)

1. **Input Validation:** Verify `identifier` and `password` are present and within bounds.
2. **Account Lookup & Lockout Check:** Look up Player by normalized email or username.
   - If not found → return generic `401 Unauthorized` (`INVALID_CREDENTIALS`) using constant-time / dummy BCrypt comparison to prevent user enumeration.
   - If account is currently locked (`locked_until > now`) → return `423 Locked` (`ACCOUNT_LOCKED`) with retry/cooldown info.
3. **Password Verification:** Verify password against stored BCrypt hash.
   - If invalid → increment `failed_login_attempts`. On reaching **5 consecutive failures**, set `locked_until = now + 15 minutes`. Return generic `401 Unauthorized` (`INVALID_CREDENTIALS`).
   - If valid → reset `failed_login_attempts = 0` and clear `locked_until`.
4. **Account Status & Internal Self-Exclusion Check:**
   - If Player status is `SELF_EXCLUDED` or an active internal self-exclusion record matches → return `403 Forbidden` (`SELF_EXCLUDED`) and record an audit event.
5. **GAMSTOP Check (Fail-Closed):**
   - Call `GamstopPort` with the Player's stored `(firstName, lastName, dateOfBirth, postcode, email)`.
   - `NOT_EXCLUDED` or `PREVIOUSLY_EXCLUDED` → proceed (record audit event).
   - `EXCLUDED` → transition Player status to `SELF_EXCLUDED`, revoke any active refresh tokens for the Player, record audit event, and return `403 Forbidden` (`GAMSTOP_EXCLUDED`).
   - `UNAVAILABLE` / timeout / error → **fail-closed**; return `503 Service Unavailable` (`COMPLIANCE_CHECK_UNAVAILABLE`). Do **not** issue tokens.
6. **Session Issuance:**
   - Capture previous `last_login_at` for response, update `last_login_at = now`.
   - Issue RS256 JWT access token (15 min TTL) + new opaque refresh token (stored hashed in `refresh_tokens`).

---

## 4. Token Refresh & Logout Rules

- **Refresh (`POST /v1/auth/refresh`):**
  - Validates the submitted refresh token hash exists, is not expired, and is not revoked, and that the Player is still `ACTIVE`.
  - **Rotation:** Marks the old refresh token as `REVOKED` and issues a brand-new access token + refresh token pair.
  - **Reuse Detection:** If an already-revoked refresh token is presented again, **revoke all active refresh tokens for that Player** (possible token theft) and return `401 Unauthorized`.
- **Logout (`POST /v1/auth/logout`):**
  - Authenticated by the `__Secure-casino_rt` refresh cookie plus exact `Origin` allowlist and `X-Casino-Client: web` CSRF checks; `Authorization: Bearer` is not required so an expired access token cannot strand the `HttpOnly` cookie.
  - Revokes only the presented refresh token immediately and emits `ClearCookie`. Idempotent (`204 No Content` with `ClearCookie`) if the cookie is missing or already revoked after CSRF checks pass; duplicate `__Secure-casino_rt` cookies return `401 Unauthorized` with no `Set-Cookie`.

---

## 5. Acceptance Criteria (Given-When-Then)

### AC-LOG-1: Successful Login with Email or Username
- **Given** an `ACTIVE` Player who is not self-excluded and passes GAMSTOP (`NOT_EXCLUDED`)
- **When** they submit valid credentials using either their `email` or `username`
- **Then** `200 OK` returns an RS256 `accessToken` (15 min TTL) and the previous `lastLoginAt` in the JSON body, sets the refresh token in the `__Secure-casino_rt` cookie (`HttpOnly`, `Secure`, `SameSite=Strict`, `Path=/v1/auth`), and resets failed login attempts to `0`.

### AC-LOG-2: Invalid Credentials (No User Enumeration)
- **Given** an unknown `identifier` or an incorrect `password`
- **When** a login request is submitted
- **Then** `401 Unauthorized` (`INVALID_CREDENTIALS`) is returned without revealing whether the account exists.

### AC-LOG-3: Brute-Force Account Lockout (5 Attempts / 15 Minutes)
- **Given** a registered Player has failed login 4 consecutive times
- **When** a 5th consecutive wrong password is submitted
- **Then** the account is locked for 15 minutes; subsequent login attempts during the lockout window return `423 Locked` (`ACCOUNT_LOCKED`) even if the correct password is provided.

### AC-LOG-4: Internally Self-Excluded Player Blocked at Login
- **Given** a Player has status `SELF_EXCLUDED` or an active internal self-exclusion record
- **When** they submit valid credentials
- **Then** login is rejected with `403 Forbidden` (`SELF_EXCLUDED`) and no tokens are issued.

### AC-LOG-5: GAMSTOP Excluded at Login Transitions Account & Revokes Sessions
- **Given** a previously `ACTIVE` Player submits valid credentials
- **And** GAMSTOP now returns `EXCLUDED`
- **When** the login request is processed
- **Then** the Player status transitions to `SELF_EXCLUDED`, all existing refresh tokens are revoked, an audit entry is logged, and `403 Forbidden` (`GAMSTOP_EXCLUDED`) is returned.

### AC-LOG-6: GAMSTOP Unavailable at Login (Fail-Closed)
- **Given** a Player submits valid credentials and GAMSTOP times out or errors
- **When** the login request is processed
- **Then** login fails closed with `503 Service Unavailable` (`COMPLIANCE_CHECK_UNAVAILABLE`) and no tokens are issued.

### AC-LOG-7: Refresh Token Rotation & Reuse Detection
- **Given** a Player holds an active refresh token in the `__Secure-casino_rt` cookie (`HttpOnly`, `Secure`, `SameSite=Strict`, `Path=/v1/auth`)
- **When** they call `POST /v1/auth/refresh` with a valid exact `Origin` allowlist header and `X-Casino-Client: web` (which are checked first) and a single active `__Secure-casino_rt` cookie
- **Then** the presented token is revoked immediately (one-time-use, zero grace window), a new `accessToken` is returned in the JSON body, and the rotated refresh token is delivered via `Set-Cookie` (`__Secure-casino_rt`; `HttpOnly`, `Secure`, `SameSite=Strict`, `Path=/v1/auth`).
- **When** an already-revoked `__Secure-casino_rt` cookie is presented again
- **Then** **all** active refresh tokens for that Player are revoked (zero grace window) and `401 Unauthorized` is returned.
- **When** duplicate `__Secure-casino_rt` cookies are presented
- **Then** `401 Unauthorized` is returned with no `Set-Cookie` header and without rotating or revoking any token.
- **Note:** Cross-tab serialization is done in the client with `navigator.locks`, so legitimate parallel refreshes do not trigger reuse detection.

### AC-LOG-8: Explicit Logout Revokes Session (Cookie-Only)
- **Given** a Player calls `POST /v1/auth/logout` with a valid exact `Origin` allowlist header and `X-Casino-Client: web` (with or without an `Authorization: Bearer` header, including when the access token is expired, because an expired access token must not strand the `HttpOnly` cookie)
- **When** the request presents a single active `__Secure-casino_rt` cookie (`HttpOnly`, `Secure`, `SameSite=Strict`, `Path=/v1/auth`)
- **Then** only that presented refresh token is revoked, `204 No Content` is returned with `ClearCookie`, and subsequent refresh attempts with it fail with `401 Unauthorized`.
- **When** the `__Secure-casino_rt` cookie is missing or already revoked (after `Origin` and `X-Casino-Client: web` CSRF checks pass)
- **Then** `204 No Content` is returned with `ClearCookie`.
- **When** duplicate `__Secure-casino_rt` cookies are presented
- **Then** `401 Unauthorized` is returned with no `Set-Cookie` header and without revoking any token.

### AC-LOG-9: Unknown-Identifier Login Has Timing Parity
- **Given** an unknown `identifier` and a known `identifier` with a wrong password
- **When** each login request is processed
- **Then** both paths execute a BCrypt comparison (the unknown path uses a dummy hash), so response time does not reveal whether the account exists. Both return the identical `401 INVALID_CREDENTIALS` body.
