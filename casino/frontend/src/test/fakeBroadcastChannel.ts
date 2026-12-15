import { vi } from "vitest";

type Listener = (event: MessageEvent) => void;

/**
 * Minimal BroadcastChannel fake: jsdom has no BroadcastChannel. Each instance
 * simulates one tab; postMessage delivers synchronously to every other instance
 * with the same channel name, never back to the sender.
 */
export class FakeBroadcastChannel {
  static instances = new Set<FakeBroadcastChannel>();

  readonly name: string;
  private readonly listeners = new Set<Listener>();

  constructor(name: string) {
    this.name = name;
    FakeBroadcastChannel.instances.add(this);
  }

  addEventListener(type: string, listener: Listener): void {
    if (type === "message") this.listeners.add(listener);
  }

  removeEventListener(type: string, listener: Listener): void {
    if (type === "message") this.listeners.delete(listener);
  }

  postMessage(data: unknown): void {
    const event = new MessageEvent("message", { data });
    FakeBroadcastChannel.instances.forEach((instance) => {
      if (instance !== this && instance.name === this.name)
        instance.listeners.forEach((listener) => listener(event));
    });
  }

  close(): void {
    FakeBroadcastChannel.instances.delete(this);
    this.listeners.clear();
  }

  static reset(): void {
    FakeBroadcastChannel.instances.clear();
  }
}

export function stubBroadcastChannel(): void {
  vi.stubGlobal("BroadcastChannel", FakeBroadcastChannel);
}
