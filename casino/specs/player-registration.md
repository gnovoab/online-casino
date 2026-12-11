# Feature Specification (SDD) — Player Registration

**Role:** Business Analyst (`agents/business-analyst.md`)  
**Project:** `online-casino / casino`  
**Feature:** Player Registration (Identity, 18+ Age Check, Internal Self-Exclusion & Simulated GAMSTOP)  
**Date:** 2026-12-11  
**Status:** Draft for Review

---

## 1. Overview & Business Goal

Player Registration is the regulated-style entry gate for `online-casino`. Before any player account is activated or a play-money wallet is provisioned, the system must verify that the applicant:

1. Provides valid, unique account credentials and core identity details.
2. Is **at least 18 years old** on the date of registration.
3. Is **not self-excluded** internally on `online-casino`.
4. Is **not currently excluded on GAMSTOP** (via a simulated GAMSTOP check that follows real-world fail-closed rules).

No wallet is provisioned and no login is permitted if any eligibility check fails.

---

## 2. Registration Data Model (Inputs)

| Field | Required | Rules / Constraints |
| --- | --- | --- |
| `firstName` | Yes | 1–64 chars, trimmed, non-blank |
| `lastName` | Yes | 1–64 chars, trimmed, non-blank |
| `dateOfBirth` | Yes | ISO-8601 date (`YYYY-MM-DD`), must be in the past and >= 18 years ago |
| `addressLine1` | Yes | 1–128 chars, non-blank |
| `city` | Yes | 1–64 chars, non-blank |
| `postcode` | Yes | 2–16 chars, normalized (trimmed, uppercased) for GAMSTOP matching |
| `country` | Yes | ISO 3166-1 alpha-2 (e.g., `GB`) |
| `email` | Yes | Valid email format, max 254 chars, normalized lowercase, unique |
| `username` | Yes | 3–32 chars, alphanumeric + `_`, unique |
| `password` | Yes | 8–128 chars, securely hashed (BCrypt), never stored or logged in plaintext |

---

## 3. Registration Flow & Execution Order

Checks execute in the following deterministic order to fail fast and avoid unnecessary external calls:

1. **Input Validation:** Validate format, lengths, and required fields.
2. **Age Check (18+):** Verify `dateOfBirth` is on or before `today - 18 years` (UTC date). Reject immediately if under 18.
3. **Uniqueness Check:** Verify `email` and `username` are not already registered.
4. **Internal Self-Exclusion Check:** Check whether the applicant matches an active internal self-exclusion record (by normalized `email`, or by normalized `firstName` + `lastName` + `dateOfBirth` + `postcode`).
5. **GAMSTOP Check (Simulated External Adapter):** Send `(firstName, lastName, dateOfBirth, postcode, email)` to the GAMSTOP adapter.
   - `NOT_EXCLUDED` → proceed.
   - `PREVIOUSLY_EXCLUDED` → proceed and record `PREVIOUSLY_EXCLUDED` in the compliance audit log.
   - `EXCLUDED` → reject registration; record audit event; do **not** create an active account or wallet.
   - `UNAVAILABLE` / timeout / error → **fail-closed**; reject registration temporarily; do **not** create an account or wallet.
6. **Account & Wallet Provisioning (Atomic):** Persist the `Player` with status `ACTIVE`, record the compliance check audit result, and provision a play-money `Wallet` with balance `0.00` in the same transaction.

---

## 4. Business Rules

- **BR-1 (Strict 18+):** A player whose 18th birthday is *tomorrow* is underage and must be rejected. A player whose 18th birthday is *today* is eligible.
- **BR-2 (Fail-Closed Compliance):** If the GAMSTOP check fails, times out, or returns an unrecognized response, registration **must be blocked** (`503 Service Unavailable`). Never default to allowing registration.
- **BR-3 (No Wallet on Rejection):** A Wallet is only provisioned when all checks pass and the Player reaches `ACTIVE` status.
- **BR-4 (Simulated GAMSTOP Testability):** Because `online-casino` is a for-fun learning platform, GAMSTOP is implemented behind a clean port/adapter interface with deterministic test profiles (e.g., specific test emails/postcodes triggering `NOT_EXCLUDED`, `EXCLUDED`, `PREVIOUSLY_EXCLUDED`, and `UNAVAILABLE`) so all branches and resilience policies (timeout, retries, circuit breaker) can be verified automatically.
- **BR-5 (Auditability Without PII Leaks):** Record an immutable compliance audit entry (`checkType`, `outcome`, `timestamp`, `correlationId`) for every registration compliance check; never log passwords or raw PII in application logs.

---

## 5. Acceptance Criteria (Given-When-Then)

### AC-REG-1: Successful Registration (18+, Not Excluded)
- **Given** a Guest submits valid identity details (`dateOfBirth` >= 18 years ago), unique `email` and `username`, and a valid `password`
- **And** the applicant is not internally self-excluded
- **And** GAMSTOP returns `NOT_EXCLUDED`
- **When** the registration request is submitted
- **Then** the Player account is created with status `ACTIVE`, a play-money Wallet is created with balance `0.00`, a compliance audit entry is recorded, and `201 Created` returns the Player profile without the password.

### AC-REG-2: Exact 18th Birthday Boundary
- **Given** a Guest's `dateOfBirth` is exactly 18 years before today
- **When** they submit a valid registration request and pass self-exclusion checks
- **Then** registration succeeds (`201 Created`).

### AC-REG-3: Underage Applicant Rejected
- **Given** a Guest's `dateOfBirth` makes them younger than 18 years old (including 17 years and 364 days)
- **When** they submit a registration request
- **Then** registration is rejected with `422 Unprocessable Entity` (`UNDERAGE_APPLICANT`), GAMSTOP is **not** called, and no Player account or Wallet is created.

### AC-REG-4: Duplicate Email or Username
- **Given** an account already exists with the submitted `email` or `username`
- **When** a Guest submits a registration request
- **Then** registration is rejected with `409 Conflict` (`PLAYER_ALREADY_EXISTS`) and no duplicate account or Wallet is created.

### AC-REG-5: Internally Self-Excluded Applicant Blocked
- **Given** an active internal self-exclusion record matches the applicant's `email` or `(firstName, lastName, dateOfBirth, postcode)`
- **When** they submit a registration request
- **Then** registration is rejected with `403 Forbidden` (`SELF_EXCLUDED`), an audit event is recorded, and no active account or Wallet is created.

### AC-REG-6: GAMSTOP Excluded Applicant Blocked
- **Given** the applicant passes validation, 18+ age check, uniqueness, and internal self-exclusion
- **And** the GAMSTOP check returns `EXCLUDED`
- **When** they submit a registration request
- **Then** registration is rejected with `403 Forbidden` (`GAMSTOP_EXCLUDED`), an audit event is recorded, and no active account or Wallet is created.

### AC-REG-7: GAMSTOP Previously Excluded Allowed
- **Given** the applicant passes prior checks and GAMSTOP returns `PREVIOUSLY_EXCLUDED`
- **When** they submit a registration request
- **Then** registration succeeds (`201 Created`), the account is `ACTIVE`, a Wallet is provisioned with `0.00`, and `PREVIOUSLY_EXCLUDED` is recorded in the compliance audit log.

### AC-REG-8: GAMSTOP Unavailable (Fail-Closed)
- **Given** the GAMSTOP service times out, errors, or its circuit breaker is open
- **When** a Guest submits a registration request
- **Then** registration fails closed with `503 Service Unavailable` (`COMPLIANCE_CHECK_UNAVAILABLE`), and no Player account or Wallet is created.

### AC-REG-9: Invalid Input Validation
- **Given** a Guest submits missing required fields, malformed email, blank postcode, or a password shorter than 8 characters
- **When** they submit a registration request
- **Then** registration is rejected with `400 Bad Request` (`VALIDATION_ERROR`) listing the invalid fields.

---

## 6. Out of Scope for This Spec (Future Discussion)
- Simulated third-party KYC / document verification
- Mandatory Terms & Conditions / marketing consent tracking
- Deposit limit setting during registration
- Email verification link flow
- Player-initiated self-exclusion management (post-registration)
