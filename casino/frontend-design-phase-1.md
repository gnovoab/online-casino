# Phase 1 Frontend Engineering Notes — `online-casino / casino`

> **Superseded for UI & Design Specification:** Canonical Phase 1 UI specifications, route/state matrices, accessibility standards, and design tokens now live in:
> - **UI Specification:** [`design/ui-spec.md`](design/ui-spec.md)
> - **Design Tokens:** [`design/tokens.json`](design/tokens.json)
> - **Auth, Cookie & Cross-Tab Session Architecture (`ADR-005`):** [`architecture-phase-1.md`](architecture-phase-1.md)
> - **Test Plan & QA Gates:** [`test-plan-phase-1.md`](test-plan-phase-1.md)
>
> This document retains only non-duplicated frontend engineering notes for Slice 1.4.

**Role:** Frontend Developer (`agents/03-build/frontend-developer.md`)  
**Date:** 2026-12-11 (narrowed 2026-12-14)  
**Status:** Engineering Notes (Slice 1.4)

---

## 1. Stack & Tooling

- **Framework:** React 19 + TypeScript + Vite (fast local dev, zero unnecessary SSR complexity for Phase 1).
- **Routing:** React Router (`createBrowserRouter`) with explicit `PublicRoute` and `ProtectedRoute` guards implementing the route map in [`design/ui-spec.md`](design/ui-spec.md).
- **API Client:** Strict end-to-end type safety via **`openapi-typescript`** codegen directly from [`openapi-phase-1.yaml`](openapi-phase-1.yaml) (verified for drift in `npm run check`), wrapped in a thin fetch client implementing `ADR-005` (`Authorization: Bearer <token>`, `credentials: 'include'`, `X-Casino-Client: web`, single-flight `navigator.locks` refresh, `BroadcastChannel` sync), `Idempotency-Key`, and RFC 9457 `ProblemDetail` parsing.
- **Token & Primitive Pipeline:** Generate CSS custom properties from [`design/tokens.json`](design/tokens.json) and compose only shared primitives in `src/components/` per [`design/ui-spec.md`](design/ui-spec.md) §8.
- **Performance Budget:** Enforce a Vite production bundle-size budget and Core Web Vitals targets (`LCP <= 2.5s`, `INP <= 200ms`, `CLS <= 0.1`) in CI.
- **Testing & Local Gate:** `npm run check` (OpenAPI drift check, Prettier, ESLint `--max-warnings=0`, `tsc --noEmit`, Vitest with >= 80% V8 coverage, Vite production build). Playwright + axe E2E runs are owned by `qa-engineer` using accessible `getByRole`/`getByLabel` locators only (no CSS/XPath selectors or `waitForTimeout`).

---

## 2. Client-Side Idempotency-Key Lifecycle

- Generate a fresh UUID v4 (`crypto.randomUUID()`) when a Deposit or Withdrawal form is submitted.
- Reuse that exact key if the user retries after a network timeout or `503` degraded-service response.
- Reset the key only when a terminal response (`200`, `400`, `409`, `422`) is received or when the user modifies the `amount` field.
