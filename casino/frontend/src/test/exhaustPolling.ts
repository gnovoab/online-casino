import { act } from "@testing-library/react";
import { vi } from "vitest";

/**
 * Spends the polling budget: status reads hang meanwhile, so the queued replies are left for
 * **Refresh Status**. Needs fake timers.
 */
export async function exhaustPolling(statusPath: string) {
  const serve = globalThis.fetch;
  vi.stubGlobal("fetch", (url: string, init?: RequestInit) =>
    url === statusPath ? new Promise<Response>(() => {}) : serve(url, init),
  );
  await act(() => vi.advanceTimersByTimeAsync(60_000));
  vi.stubGlobal("fetch", serve);
}
