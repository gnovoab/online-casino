import "@testing-library/jest-dom/vitest";

// React Router data routers build a Request with a jsdom AbortSignal, which Node's
// undici Request rejects. Drop the signal in tests so navigations work under jsdom.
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
