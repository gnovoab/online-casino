import { safeReturnTo } from "../auth/returnTo";

/**
 * Explicit launch allowlist: only same-origin `/games/slots/<gameId>` paths
 * (slot-engine ui-spec §2.1) and exactly `/football` (board #461) may launch
 * from the Lobby. Everything else (e.g. `/wallet`, protocol-relative or absolute
 * URLs, backslashes, encoded separators/controls) is unavailable.
 */
const SLOT_LAUNCH_PATH = /^\/games\/slots\/[a-z0-9-]+$/;
const FOOTBALL_LAUNCH_PATH = "/football";

export function safeLaunchPath(raw: string | null | undefined): string | null {
  if (typeof raw !== "string") return null;
  // Defense in depth: reuses the same-origin `safeReturnTo` rules and rejects
  // malformed inputs that the strict allowlist would otherwise normalise.
  const safe = safeReturnTo(raw);
  const allowed = raw === FOOTBALL_LAUNCH_PATH || SLOT_LAUNCH_PATH.test(raw);
  return safe === raw && allowed ? safe : null;
}
