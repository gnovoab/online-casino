# Phase 1 Frontend Design — `online-casino / casino`

**Role:** Frontend Developer (`agents/frontend-developer.md`)  
**Source:** [`specs/site-and-lobby.md`](specs/site-and-lobby.md), [`openapi-phase-1.yaml`](openapi-phase-1.yaml)  
**Date:** 2026-12-11  
**Status:** Ready for Implementation (Slice 1.4)

---

## 1. Stack & Tooling

- **Framework:** React 19 + TypeScript + Vite (fast local dev, zero unnecessary SSR complexity for Phase 1).
- **Routing:** React Router (`createBrowserRouter`) with explicit `PublicRoute` and `ProtectedRoute` guards.
- **API Client:** Strict end-to-end type safety via **`openapi-typescript`** codegen directly from `openapi-phase-1.yaml` (verified in CI), wrapped in a thin fetch client handling `Authorization: Bearer <token>`, `Idempotency-Key`, and RFC 9457/7807 `ProblemDetail` parsing.
- **Design System Discipline:** Use a single shared UI primitive library (e.g., Radix UI / shadcn or Mantine) with centralized design tokens; disallow one-off inline styles and duplicated form/button primitives.
- **Performance Budget:** Enforce a Vite production bundle-size budget and Core Web Vitals checks in CI.
- **Testing:** Vitest + React Testing Library (component & state tests) + Playwright (E2E flows for `AC-SITE-*` using accessible `getByRole`/`getByLabel` locators only; no CSS/XPath selectors or `waitForTimeout`).

---

## 2. Route Map & Access Guards

| Route | Guard | Purpose |
| --- | --- | --- |
| `/` | Public | Casino Lobby: game catalog (`GET /v1/lobby/games`), category filter (`ALL`, `CASINO_GAME`, `VIRTUAL_SPORT`), Play-Money notice. |
| `/login` | Public (redirect to `/` if logged in) | Login form (`identifier`, `password`), handles `401`, `423 Locked` (with countdown), `403` (RG notice), `503`. |
| `/register` | Public (redirect to `/` if logged in) | Registration form (identity fields, DOB, address/postcode, email, username, password), handles `400` field errors, `409`, `422` (18+), `403` (self-excluded/GAMSTOP), `503`. |
| `/responsible-gambling` | Public | Non-promotional Responsible Gambling & GAMSTOP support information page. |
| `/wallet` | Protected (`ACTIVE` only) | Live balance, Deposit form, Withdraw form, and filterable/paginated Transaction History (`type`, `from`, `to`). |
| `/profile` | Protected (`ACTIVE` only) | Player profile (`username`, `email`, `firstName`, `lastName`, `lastLoginAt`) + link to Self-Exclusion. |
| `/self-exclusion` | Protected (`ACTIVE` only) | Irreversible self-exclusion form (`duration` + `currentPassword` confirmation). On `201`, clears tokens immediately and redirects to `/responsible-gambling`. |

---

## 3. Auth, Token Handling & Error UX

- **Token storage:** Store the short-lived `accessToken` (15m) **in memory only** (React AuthContext — never in `localStorage`). Handle silent refresh via `POST /v1/auth/refresh` on `401` before failing a request; clear all auth state immediately on logout or any `403 SELF_EXCLUDED` / `GAMSTOP_EXCLUDED` response.
- **Idempotency keys:** Generate a fresh UUID v4 (`crypto.randomUUID()`) when a Deposit or Withdrawal form is submitted, and reuse that exact key if the user retries after a network timeout (resetting the key only when a terminal response is received or the amount changes).
- **Guest "Play" CTA:** Clicking any game card as a Guest opens a clean modal or navigates to `/login` with a return-URL hint.
- **Accessibility:** Semantic HTML landmarks (`<header>`, `<main>`, `<nav>`), explicit `<label>` bindings, `aria-live="polite"` for balance updates and form errors, and full keyboard navigation.
