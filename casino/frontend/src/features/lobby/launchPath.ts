import { safeReturnTo } from "../auth/returnTo";

/**
 * Explicit slot launch allowlist (slot-engine ui-spec §2.1): only same-origin
 * `/games/slots/<gameId>` paths may launch from the Lobby. Missing, unsafe, or
 * non-slot paths (e.g. `/football`, `/wallet`, protocol-relative or absolute
 * URLs, backslashes, encoded separators/controls) are unavailable.
 */
const SLOT_LAUNCH_PATH = /^\/games\/slots\/[a-z0-9-]+$/;

export function safeSlotLaunchPath(raw: string | null | undefined): string | null {
  if (typeof raw !== "string") return null;
  // Defense in depth: reuses the same-origin `safeReturnTo` rules and rejects
  // malformed inputs that the strict allowlist would otherwise normalise.
  const safe = safeReturnTo(raw);
  return safe === raw && SLOT_LAUNCH_PATH.test(raw) ? safe : null;
}
