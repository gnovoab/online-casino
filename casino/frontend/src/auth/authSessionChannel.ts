export type AuthChannelEventType = "logged-out" | "self-excluded";

const AUTH_CHANNEL = "casino-auth";

/** Token-free sibling-tab signal: carries only the event type, never credentials. */
export function broadcastAuthEvent(type: AuthChannelEventType): void {
  try {
    new BroadcastChannel(AUTH_CHANNEL).postMessage({ type });
  } catch {
    /* BroadcastChannel unavailable: the local wipe has already been applied. */
  }
}

export function subscribeAuthEvents(onEvent: (type: AuthChannelEventType) => void): () => void {
  try {
    if (typeof BroadcastChannel === "undefined") return () => undefined;
    const channel = new BroadcastChannel(AUTH_CHANNEL);
    const listener = (event: MessageEvent) => {
      const type = (event.data as { type?: unknown } | null)?.type;
      if (type === "logged-out" || type === "self-excluded") onEvent(type);
    };
    channel.addEventListener("message", listener);
    return () => {
      channel.removeEventListener("message", listener);
      channel.close();
    };
  } catch {
    /* Construction/registration threw: no sibling sync, mirroring broadcastAuthEvent. */
    return () => undefined;
  }
}
