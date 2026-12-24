/**
 * Wallet mutations whose outcome is unknown, kept in sessionStorage so Retry can replay the same
 * Idempotency-Key after navigation or reload. Holds key, amount and time only: never a token.
 */
export type Unresolved = { key: string; amount: number; sentAt: number };

const PREFIX = "casino.wallet.unresolved:";

/** The server keeps keys for 24 hours, after which a replay would apply again: stop one hour early. */
const RETRY_WINDOW_MS = 23 * 60 * 60 * 1000;

export const canRetry = ({ sentAt }: Unresolved) => Date.now() - sentAt < RETRY_WINDOW_MS;

const slot = (playerId: string, operationId: string) => `${PREFIX}${playerId}:${operationId}`;

export function loadUnresolved(playerId: string | null, operationId: string): Unresolved | null {
  if (!playerId) return null;
  try {
    const raw = window.sessionStorage.getItem(slot(playerId, operationId));
    const value = JSON.parse(raw ?? "null") as Partial<Unresolved> | null;
    return typeof value?.key === "string" &&
      typeof value.amount === "number" &&
      typeof value.sentAt === "number"
      ? { key: value.key, amount: value.amount, sentAt: value.sentAt }
      : null;
  } catch {
    return null;
  }
}

export function saveUnresolved(playerId: string | null, operationId: string, record: Unresolved) {
  if (!playerId) return;
  try {
    window.sessionStorage.setItem(slot(playerId, operationId), JSON.stringify(record));
  } catch {
    /* storage unavailable: the form still holds the record while it is mounted */
  }
}

/**
 * Ends the request sent with `key`, putting back any `previous` unresolved one. Does nothing if the
 * slot no longer holds that key (session wiped, or a later request replaced it).
 */
export function settleUnresolved(
  playerId: string | null,
  operationId: string,
  key: string,
  previous: Unresolved | null,
) {
  if (!playerId || loadUnresolved(playerId, operationId)?.key !== key) return;
  if (previous) saveUnresolved(playerId, operationId, previous);
  else window.sessionStorage.removeItem(slot(playerId, operationId));
}

export function clearAllUnresolved() {
  try {
    Object.keys(window.sessionStorage)
      .filter((name) => name.startsWith(PREFIX))
      .forEach((name) => window.sessionStorage.removeItem(name));
  } catch {
    /* storage unavailable: nothing was stored */
  }
}
