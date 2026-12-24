/**
 * Wallet mutations whose outcome is unknown, kept in sessionStorage so Retry can replay the same
 * Idempotency-Key after navigation or reload. Holds key, amount and time only: never a token.
 */
export type Unresolved = {
  key: string;
  amount: number;
  sentAt: number;
  /** The unresolved request this confirmed one was sent on top of: restored if this is rejected. */
  previous?: Unresolved;
};

export type Problem = "validation" | "conflict" | "insufficient" | "rateLimit" | "generic";

type Notice = { success?: string; problem?: Problem | null; cooldown?: number };
type Update = Notice & ({ pending: true } | { pending: false; record: Unresolved | null });

const PREFIX = "casino.wallet.unresolved:";

/** The server keeps keys for 24 hours, after which a replay would apply again: stop one hour early. */
const RETRY_WINDOW_MS = 23 * 60 * 60 * 1000;

export const canRetry = ({ sentAt }: Unresolved) => Date.now() - sentAt < RETRY_WINDOW_MS;

const slot = (playerId: string | null, operationId: string) =>
  `${PREFIX}${playerId}:${operationId}`;

/* Module state outlives the form, so a remounted one sees a request that is still in flight. */
const pending = new Set<string>();
const listeners = new Set<{ name: string; listener: (update: Update) => void }>();
let wipes = 0;

export const isPending = (playerId: string | null, operationId: string) =>
  pending.has(slot(playerId, operationId));

export function subscribeUnresolved(
  playerId: string | null,
  operationId: string,
  listener: (update: Update) => void,
) {
  const entry = { name: slot(playerId, operationId), listener };
  listeners.add(entry);
  return () => {
    listeners.delete(entry);
  };
}

function publish(name: string, update: Update) {
  listeners.forEach((entry) => {
    if (entry.name === name) entry.listener(update);
  });
}

function parse(value: Partial<Unresolved> | null | undefined): Unresolved | null {
  if (
    typeof value?.key !== "string" ||
    typeof value.amount !== "number" ||
    typeof value.sentAt !== "number"
  )
    return null;
  const { key, amount, sentAt } = value;
  const previous = parse(value.previous);
  return previous ? { key, amount, sentAt, previous } : { key, amount, sentAt };
}

export function loadUnresolved(playerId: string | null, operationId: string): Unresolved | null {
  if (!playerId) return null;
  try {
    const raw = window.sessionStorage.getItem(slot(playerId, operationId));
    return parse(JSON.parse(raw ?? "null") as Partial<Unresolved> | null);
  } catch {
    return null;
  }
}

function write(playerId: string | null, operationId: string, record: Unresolved | null) {
  if (!playerId) return;
  const name = slot(playerId, operationId);
  try {
    if (record) window.sessionStorage.setItem(name, JSON.stringify(record));
    else window.sessionStorage.removeItem(name);
  } catch {
    /* storage unavailable: the form still holds the record while it is mounted */
  }
}

/**
 * Stores `record` before it is sent, so a reload in flight loses neither it nor `record.previous`.
 * Call the returned function once, with what is still unresolved after the response.
 */
export function startRequest(playerId: string | null, operationId: string, record: Unresolved) {
  const name = slot(playerId, operationId);
  const wipesAtStart = wipes;
  pending.add(name);
  write(playerId, operationId, record);
  publish(name, { pending: true });
  return (next: Unresolved | null, notice: Notice = {}) => {
    pending.delete(name);
    // A session wipe during the request discards the record: do not write it back.
    const remaining = wipes === wipesAtStart ? next : null;
    write(playerId, operationId, remaining);
    publish(name, { ...notice, pending: false, record: remaining });
  };
}

export function clearAllUnresolved() {
  wipes += 1;
  try {
    Object.keys(window.sessionStorage)
      .filter((name) => name.startsWith(PREFIX))
      .forEach((name) => window.sessionStorage.removeItem(name));
  } catch {
    /* storage unavailable: nothing was stored */
  }
}
