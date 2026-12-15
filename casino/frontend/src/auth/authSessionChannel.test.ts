import { cleanup, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { renderRouter } from "../test/renderRouter";
import { broadcastAuthEvent, subscribeAuthEvents } from "./authSessionChannel";

class ThrowingBroadcastChannel {
  constructor() {
    throw new Error("BroadcastChannel unavailable");
  }
}

describe("auth session channel guards", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("returns a no-op unsubscribe when the BroadcastChannel constructor throws", () => {
    vi.stubGlobal("BroadcastChannel", ThrowingBroadcastChannel);

    const unsubscribe = subscribeAuthEvents(() => undefined);

    expect(() => unsubscribe()).not.toThrow();
    expect(() => broadcastAuthEvent("logged-out")).not.toThrow();
  });

  it("lets AuthProvider mount and boot when BroadcastChannel construction throws", async () => {
    vi.stubGlobal("BroadcastChannel", ThrowingBroadcastChannel);
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ errorCode: "INVALID_REFRESH_TOKEN" }), {
          status: 401,
          headers: { "Content-Type": "application/json" },
        }),
      ),
    );

    renderRouter("/");

    expect(await screen.findByRole("link", { name: "Log In" })).toBeInTheDocument();
  });
});
