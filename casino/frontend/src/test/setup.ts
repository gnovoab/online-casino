import "@testing-library/jest-dom/vitest";
import { beforeEach } from "vitest";
import { wipeSession } from "../auth/sessionStore";

// Every test starts from a clean in-memory session (no token, not excluded).
beforeEach(() => {
  wipeSession(false);
});

// React Router data routers build a Request with a jsdom AbortSignal, which Node's
// undici Request rejects. Drop the signal in tests so navigations work under jsdom.
// TODO(test-harness): remove once jsdom's Request is undici-compatible; revisit on
// the next vitest/jsdom major upgrade. Bound to the QA-owned live-browser suite.
class JsdomSafeRequest extends Request {
  constructor(...args: ConstructorParameters<typeof Request>) {
    const [input, init] = args;
    if (init) {
      const rest = { ...init };
      delete rest.signal;
      super(input, rest);
    } else {
      super(input);
    }
  }
}
globalThis.Request = JsdomSafeRequest;
