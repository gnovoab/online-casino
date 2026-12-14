import { vi } from "vitest";

export function mockFetch(status: number, body: unknown, headers: Record<string, string> = {}) {
  const fn = vi.fn().mockImplementation(() =>
    Promise.resolve(
      new Response(JSON.stringify(body), {
        status,
        headers: { "Content-Type": "application/json", ...headers },
      }),
    ),
  );
  vi.stubGlobal("fetch", (input: string | URL | Request, init?: RequestInit) => {
    const url =
      typeof input === "string" ? input : input instanceof URL ? input.pathname : input.url;
    if (url === "/v1/auth/refresh") {
      return Promise.resolve(
        new Response(JSON.stringify({ errorCode: "INVALID_REFRESH_TOKEN" }), {
          status: 401,
          headers: { "Content-Type": "application/json" },
        }),
      );
    }
    return fn(input, init);
  });
  return fn;
}
