import type { Session } from "./authContext";

/** In-memory session shared by the auth provider and the API client (never Web Storage). */
let current: Session | null = null;
const listeners = new Set<() => void>();

export function getStoredSession(): Session | null {
  return current;
}

export function setStoredSession(next: Session | null): void {
  if (next === current) return;
  current = next;
  listeners.forEach((listener) => listener());
}

export function subscribeSession(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}
