# Cross-Cutting Non-Functional Requirements — `online-casino / casino` (Phase 1)

**Role:** Business Analyst (`agents/business-analyst.md`)  
**Date:** 2026-12-11  
**Status:** Approved via QA gap review (G-5)

---

## AC-NFR-1: Rate Limiting Returns 429 with Standard Headers

- **Given** a client has exceeded a configured rate limit for an endpoint:
  - `POST /v1/auth/login`: 5 requests per minute per IP and per account
  - `POST /v1/auth/register`: 5 requests per minute per IP
  - `POST /v1/wallets/me/deposits` and `POST /v1/wallets/me/withdrawals`: 30 requests per minute per player
  - `POST /v1/players/me/self-exclusions`: 5 requests per minute per player
- **When** the next request arrives within the window
- **Then** the response is `429 Too Many Requests` with a `Retry-After` header (seconds) and a `ProblemDetail` body with `errorCode = RATE_LIMIT_EXCEEDED`.
- **And** every response from these endpoints includes `RateLimit-Limit`, `RateLimit-Remaining`, and `RateLimit-Reset` headers.
