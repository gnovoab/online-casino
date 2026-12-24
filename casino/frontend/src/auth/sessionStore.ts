import { clearAllUnresolved } from "../features/wallet/unresolved";
import type { Session } from "./authContext";

let current: Session | null = null;
let excluded = false;
let generation = 0;
const listeners = new Set<() => void>();

function notify(): void {
  listeners.forEach((listener) => listener());
}

export function getStoredSession(): Session | null {
  return current;
}

/**
 * Display-only username decoded from the access token's `username` claim
 * (issued by the backend on login/refresh). Never trusted for authorization,
 * never sent anywhere, never stored separately; malformed/opaque tokens yield null.
 */
export function getSessionUsername(): string | null {
  return tokenClaim(current?.accessToken, "username");
}

/**
 * The token's `sub` claim (the player id), used only to stop a request from being
 * replayed under another player's token. Never trusted for authorization.
 */
export function getTokenSubject(token: string | undefined): string | null {
  return tokenClaim(token, "sub");
}

function tokenClaim(token: string | undefined, name: "username" | "sub"): string | null {
  try {
    if (typeof token !== "string") return null;
    const payload = token.split(".")[1];
    if (!payload) return null;
    const padded = payload + "=".repeat((4 - (payload.length % 4)) % 4);
    const claims = JSON.parse(atob(padded.replace(/-/g, "+").replace(/_/g, "/"))) as Record<
      string,
      unknown
    >;
    const value = claims[name];
    return typeof value === "string" && value ? value : null;
  } catch {
    return null;
  }
}

/**
 * Monotonic counter bumped by user-intent session changes (login, logout, terminal
 * wipes). Refresh adoption does not bump it, so in-flight requests can tell a logout
 * during their first flight apart from a transparent token renewal.
 */
export function getAuthGeneration(): number {
  return generation;
}

export function getExcluded(): boolean {
  return excluded;
}

/** Adopt a refreshed/bootstrapped session. Does not bump the generation. */
export function setStoredSession(next: Session | null): void {
  if (next === current) return;
  current = next;
  if (next) excluded = false;
  notify();
}

/** Install a freshly authenticated session (login). Bumps the generation. */
export function replaceStoredSession(next: Session): void {
  if (next === current) return;
  current = next;
  excluded = false;
  generation += 1;
  notify();
}

/** Terminal clear (logout/revocation/exclusion). Always bumps the generation. */
export function wipeSession(nextExcluded: boolean): void {
  const changed = current !== null || excluded !== nextExcluded;
  current = null;
  excluded = nextExcluded;
  generation += 1;
  clearAllUnresolved();
  if (changed) notify();
}

export function subscribeSession(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}
