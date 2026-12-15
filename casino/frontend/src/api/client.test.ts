import { afterEach, describe, expect, it, vi } from "vitest";
import { FakeBroadcastChannel, stubBroadcastChannel } from "../test/fakeBroadcastChannel";
import {
  getExcluded,
  getStoredSession,
  replaceStoredSession,
  setStoredSession,
  wipeSession,
} from "../auth/sessionStore";
import {
  ApiError,
  apiRequest,
  createIdempotencyKey,
  loginPlayer,
  logoutPlayer,
  refreshSession,
} from "./client";

const session = (accessToken = "jwt-1") => ({
  accessToken,
  expiresAt: Date.now() + 900_000,
  lastLoginAt: null,
});

const json = (body: unknown, status = 200, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", ...headers },
  });

const tokenResponse = (accessToken: string) =>
  json({
    accessToken,
    tokenType: "Bearer",
    expiresInSeconds: 900,
    lastLoginAt: "2026-12-14T16:00:00Z",
  });

describe("typed API client", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    FakeBroadcastChannel.reset();
    setStoredSession(null);
  });

  it("attaches the in-memory bearer token, JSON body and Idempotency-Key", async () => {
    setStoredSession(session("jwt-1"));
    const fetchMock = vi.fn().mockResolvedValue(json({ balance: "250.00" }));
    vi.stubGlobal("fetch", fetchMock);

    const result = await apiRequest<{ balance: string }>("POST", "/v1/wallets/me/deposits", {
      body: { amount: "10.00" },
      idempotencyKey: "key-1",
    });

    expect(result).toEqual({ balance: "250.00" });
    expect(fetchMock).toHaveBeenCalledWith("/v1/wallets/me/deposits", {
      method: "POST",
      credentials: "include",
      headers: {
        Accept: "application/json",
        Authorization: "Bearer jwt-1",
        "Content-Type": "application/json",
        "Idempotency-Key": "key-1",
      },
      body: JSON.stringify({ amount: "10.00" }),
    });
  });

  it("omits optional headers and Authorization for anonymous requests and handles 204", async () => {
    setStoredSession(session("jwt-secret"));
    const fetchMock = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetchMock);

    const result = await apiRequest<void>("POST", "/v1/auth/logout", {
      auth: false,
      headers: { "X-Casino-Client": "web" },
    });

    expect(result).toBeUndefined();
    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(init.headers).toEqual({ Accept: "application/json", "X-Casino-Client": "web" });
    expect(init).not.toHaveProperty("body");
  });

  it("generates UUID v4 idempotency keys", () => {
    expect(createIdempotencyKey()).toMatch(
      /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i,
    );
  });

  it("parses RFC 9457 ProblemDetail fields and caps Retry-After", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        json(
          {
            type: "https://casino.gnovoab.com/errors/rate-limit",
            title: "Too Many Requests",
            status: 429,
            detail: "internal detail must not leak",
            errorCode: "RATE_LIMIT_EXCEEDED",
            fieldErrors: [{ field: "amount", message: "Too many attempts" }],
          },
          429,
          { "Retry-After": "999999" },
        ),
      ),
    );

    const error = await apiRequest("POST", "/v1/wallets/me/deposits").catch((e) => e);

    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({
      status: 429,
      errorCode: "RATE_LIMIT_EXCEEDED",
      fieldErrors: [{ field: "amount", message: "Too many attempts" }],
      retryAfterSeconds: 3600,
    });
  });

  it("falls back to status-only mapping for non-JSON errors and network failures", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(new Response("<html>down</html>", { status: 503 })),
    );
    await expect(apiRequest("GET", "/v1/x")).rejects.toMatchObject({
      status: 503,
      errorCode: "UNKNOWN",
      fieldErrors: [],
      retryAfterSeconds: undefined,
    });

    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("offline")));
    await expect(apiRequest("GET", "/v1/x")).rejects.toMatchObject({
      status: 0,
      errorCode: "NETWORK_ERROR",
    });
  });

  it("coalesces concurrent 401s into one refresh, adopts the new token and replays once", async () => {
    setStoredSession(session("old-token"));
    let refreshCalls = 0;
    let legacyCalls = 0;
    let resolveRefresh: (res: Response) => void = () => {};
    const refreshResponse = new Promise<Response>((resolve) => {
      resolveRefresh = resolve;
    });
    const fetchMock = vi.fn((path: string, init: RequestInit) => {
      const auth = (init.headers as Record<string, string>)["Authorization"];
      if (path === "/v1/auth/refresh") {
        refreshCalls += 1;
        return refreshResponse;
      }
      if (auth === "Bearer old-token") {
        legacyCalls += 1;
        return Promise.resolve(json({ errorCode: "TOKEN_EXPIRED" }, 401));
      }
      return Promise.resolve(json({ ok: true }));
    });
    vi.stubGlobal("fetch", fetchMock);

    const first = apiRequest<{ ok: boolean }>("GET", "/v1/wallets/me");
    const second = apiRequest<{ ok: boolean }>("GET", "/v1/wallets/me");
    await vi.waitFor(() => {
      expect(legacyCalls).toBe(2);
      expect(refreshCalls).toBe(1);
    });
    resolveRefresh(tokenResponse("new-token"));

    await expect(Promise.all([first, second])).resolves.toEqual([{ ok: true }, { ok: true }]);
    expect(refreshCalls).toBe(1);
    expect(getStoredSession()?.accessToken).toBe("new-token");
  });

  it("clears the session and does not loop when refresh fails or the replay is still 401", async () => {
    setStoredSession(session("old-token"));
    const refreshFails = vi.fn((path: string) =>
      Promise.resolve(
        path === "/v1/auth/refresh"
          ? json({ errorCode: "INVALID_REFRESH_TOKEN" }, 401)
          : json({ errorCode: "TOKEN_EXPIRED" }, 401),
      ),
    );
    vi.stubGlobal("fetch", refreshFails);

    await expect(apiRequest("GET", "/v1/players/me")).rejects.toMatchObject({
      status: 401,
      errorCode: "TOKEN_EXPIRED",
    });
    expect(getStoredSession()).toBeNull();
    expect(refreshFails).toHaveBeenCalledTimes(2);

    setStoredSession(session("old-token"));
    const replayFails = vi.fn((path: string, init: RequestInit) => {
      if (path === "/v1/auth/refresh") return Promise.resolve(tokenResponse("new-token"));
      const auth = (init.headers as Record<string, string>).Authorization;
      return Promise.resolve(
        json({ errorCode: auth === "Bearer old-token" ? "TOKEN_EXPIRED" : "SESSION_REVOKED" }, 401),
      );
    });
    vi.stubGlobal("fetch", replayFails);

    await expect(apiRequest("GET", "/v1/players/me")).rejects.toMatchObject({
      status: 401,
      errorCode: "SESSION_REVOKED",
    });
    expect(getStoredSession()).toBeNull();
    expect(replayFails).toHaveBeenCalledTimes(3);
  });

  it("keeps the refreshed session when the replay fails with INVALID_CREDENTIALS", async () => {
    setStoredSession(session("old-token"));
    const fetchMock = vi.fn((path: string) => {
      if (path === "/v1/auth/refresh") return Promise.resolve(tokenResponse("new-token"));
      return Promise.resolve(json({ errorCode: "INVALID_CREDENTIALS" }, 401));
    });
    vi.stubGlobal("fetch", fetchMock);

    await expect(apiRequest("POST", "/v1/players/me/self-exclusions")).rejects.toMatchObject({
      status: 401,
      errorCode: "INVALID_CREDENTIALS",
    });
    expect(getStoredSession()?.accessToken).toBe("new-token");
    expect(fetchMock).toHaveBeenCalledTimes(3);
  });

  it("drops the refresh write and skips replay when logout lands during the first flight", async () => {
    setStoredSession(session("old-token"));
    let resolveFirst: (res: Response) => void = () => undefined;
    const firstResponse = new Promise<Response>((resolve) => {
      resolveFirst = resolve;
    });
    const fetchMock = vi.fn((path: string) =>
      path === "/v1/auth/refresh"
        ? Promise.resolve(tokenResponse("resurrected-token"))
        : firstResponse,
    );
    vi.stubGlobal("fetch", fetchMock);

    const pending = apiRequest("GET", "/v1/wallets/me");
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    wipeSession(false);
    resolveFirst(json({ errorCode: "TOKEN_EXPIRED" }, 401));

    await expect(pending).rejects.toMatchObject({ status: 401 });
    expect(getStoredSession()).toBeNull();
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("does not wipe a session installed after logout when the stale refresh fails", async () => {
    setStoredSession(session("old-token"));
    let resolveFirst: (res: Response) => void = () => undefined;
    const firstResponse = new Promise<Response>((resolve) => {
      resolveFirst = resolve;
    });
    let resolveRefresh: (res: Response) => void = () => undefined;
    const refreshResponse = new Promise<Response>((resolve) => {
      resolveRefresh = resolve;
    });
    const fetchMock = vi.fn((path: string) =>
      path === "/v1/auth/refresh" ? refreshResponse : firstResponse,
    );
    vi.stubGlobal("fetch", fetchMock);

    const pending = apiRequest("GET", "/v1/wallets/me");
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    resolveFirst(json({ errorCode: "TOKEN_EXPIRED" }, 401));
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
    wipeSession(false);
    replaceStoredSession(session("new-login-token"));
    resolveRefresh(json({ errorCode: "INVALID_REFRESH_TOKEN" }, 401));

    await expect(pending).rejects.toMatchObject({ status: 401 });
    expect(getStoredSession()?.accessToken).toBe("new-login-token");
  });

  it("does not wipe a newer session when a stale in-flight request returns 403 SELF_EXCLUDED", async () => {
    stubBroadcastChannel();
    const sibling = new FakeBroadcastChannel("casino-auth");
    const received: unknown[] = [];
    sibling.addEventListener("message", (event) => received.push(event.data));
    setStoredSession(session("old-token"));
    let resolveFirst: (res: Response) => void = () => undefined;
    const firstResponse = new Promise<Response>((resolve) => {
      resolveFirst = resolve;
    });
    const fetchMock = vi.fn(() => firstResponse);
    vi.stubGlobal("fetch", fetchMock);

    const pending = apiRequest("GET", "/v1/wallets/me");
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    wipeSession(false);
    replaceStoredSession(session("new-login-token"));
    resolveFirst(json({ errorCode: "SELF_EXCLUDED" }, 403));

    await expect(pending).rejects.toMatchObject({ status: 403, errorCode: "SELF_EXCLUDED" });
    expect(getStoredSession()?.accessToken).toBe("new-login-token");
    expect(getExcluded()).toBe(false);
    expect(received).toEqual([]);
  });

  it("keeps the session when refresh fails with a network error instead of 401", async () => {
    setStoredSession(session("old-token"));
    const fetchMock = vi.fn((path: string) =>
      path === "/v1/auth/refresh"
        ? Promise.reject(new TypeError("offline"))
        : Promise.resolve(json({ errorCode: "TOKEN_EXPIRED" }, 401)),
    );
    vi.stubGlobal("fetch", fetchMock);

    await expect(apiRequest("GET", "/v1/players/me")).rejects.toMatchObject({
      status: 401,
      errorCode: "TOKEN_EXPIRED",
    });
    expect(getStoredSession()?.accessToken).toBe("old-token");
  });

  it.each(["SELF_EXCLUDED", "GAMSTOP_EXCLUDED"])(
    "immediately clears the in-memory token on 403 %s",
    async (errorCode) => {
      setStoredSession(session("jwt-1"));
      vi.stubGlobal("fetch", vi.fn().mockResolvedValue(json({ errorCode }, 403)));

      await expect(apiRequest("GET", "/v1/wallets/me")).rejects.toMatchObject({
        status: 403,
        errorCode,
      });
      expect(getStoredSession()).toBeNull();
      expect(window.localStorage.length).toBe(0);
      expect(window.sessionStorage.length).toBe(0);
    },
  );

  it("keeps the session for unrelated 403 errors", async () => {
    setStoredSession(session("jwt-1"));
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(json({ errorCode: "FORBIDDEN" }, 403)));

    await expect(apiRequest("GET", "/v1/wallets/me")).rejects.toMatchObject({ status: 403 });
    expect(getStoredSession()?.accessToken).toBe("jwt-1");
  });

  it("single-flights refreshSession and keeps auth endpoints cookie-only", async () => {
    setStoredSession(session("jwt-secret"));
    const fetchMock = vi.fn().mockResolvedValue(tokenResponse("fresh-token"));
    vi.stubGlobal("fetch", fetchMock);

    const [a, b] = await Promise.all([refreshSession(), refreshSession()]);
    expect(a.accessToken).toBe("fresh-token");
    expect(b.accessToken).toBe("fresh-token");
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(init.headers).toEqual({ Accept: "application/json", "X-Casino-Client": "web" });

    fetchMock.mockResolvedValue(new Response(null, { status: 204 }));
    await logoutPlayer();
    const [logoutPath, logoutInit] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(logoutPath).toBe("/v1/auth/logout");
    expect((logoutInit.headers as Record<string, string>).Authorization).toBeUndefined();
  });

  it("presents the refresh cookie only after navigator.locks grants the lock", async () => {
    const requestedNames: string[] = [];
    let releaseLock: (() => void) | undefined;
    const locksRequest = vi.fn(
      (name: string, callback: () => Promise<unknown>) =>
        new Promise<unknown>((resolve, reject) => {
          requestedNames.push(name);
          releaseLock = () => {
            callback().then(resolve, reject);
          };
        }),
    );
    vi.stubGlobal("navigator", { locks: { request: locksRequest } });
    const fetchMock = vi.fn(() => Promise.resolve(tokenResponse("locked-token")));
    vi.stubGlobal("fetch", fetchMock);

    const pending = refreshSession();
    expect(refreshSession()).toBe(pending);
    expect(requestedNames).toEqual(["casino-auth-refresh"]);
    expect(fetchMock).not.toHaveBeenCalled();

    releaseLock?.();
    await expect(pending).resolves.toMatchObject({ accessToken: "locked-token" });
    expect(fetchMock).toHaveBeenCalledTimes(1);

    const second = refreshSession();
    expect(requestedNames).toEqual(["casino-auth-refresh", "casino-auth-refresh"]);
    releaseLock?.();
    await expect(second).resolves.toMatchObject({ accessToken: "locked-token" });
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("broadcasts a token-free self-excluded event to sibling tabs on 403 exclusion", async () => {
    stubBroadcastChannel();
    const sibling = new FakeBroadcastChannel("casino-auth");
    const received: unknown[] = [];
    sibling.addEventListener("message", (event) => received.push(event.data));

    setStoredSession(session("jwt-1"));
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(json({ errorCode: "SELF_EXCLUDED" }, 403)));

    await expect(apiRequest("GET", "/v1/wallets/me")).rejects.toMatchObject({
      status: 403,
      errorCode: "SELF_EXCLUDED",
    });
    expect(received).toEqual([{ type: "self-excluded" }]);
    expect(getStoredSession()).toBeNull();
    expect(getExcluded()).toBe(true);
  });

  // Drain queued microtasks; a broken ordering gate would dispatch within them.
  const flushMicrotasks = () => new Promise<void>((resolve) => setTimeout(resolve, 0));

  it("dispatches login only after an in-flight refresh settles", async () => {
    let resolveRefresh: (res: Response) => void = () => undefined;
    const refreshResponse = new Promise<Response>((resolve) => {
      resolveRefresh = resolve;
    });
    const fetchMock = vi.fn((path: string) => {
      if (path === "/v1/auth/refresh") return refreshResponse;
      if (path === "/v1/auth/login") return Promise.resolve(tokenResponse("login-token"));
      return Promise.resolve(new Response(null, { status: 204 }));
    });
    vi.stubGlobal("fetch", fetchMock);

    const refresh = refreshSession();
    const login = loginPlayer({ identifier: "lucky_player", password: "StrongPass123!" });
    await flushMicrotasks();
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual(["/v1/auth/refresh"]);

    resolveRefresh(tokenResponse("fresh-token"));
    await expect(refresh).resolves.toMatchObject({ accessToken: "fresh-token" });
    await expect(login).resolves.toMatchObject({ accessToken: "login-token" });
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([
      "/v1/auth/refresh",
      "/v1/auth/login",
    ]);
  });

  it("still dispatches logout after an in-flight refresh fails", async () => {
    let resolveRefresh: (res: Response) => void = () => undefined;
    const refreshResponse = new Promise<Response>((resolve) => {
      resolveRefresh = resolve;
    });
    const fetchMock = vi.fn((path: string) =>
      path === "/v1/auth/refresh"
        ? refreshResponse
        : Promise.resolve(new Response(null, { status: 204 })),
    );
    vi.stubGlobal("fetch", fetchMock);

    const refresh = refreshSession().catch((e: unknown) => e);
    const logout = logoutPlayer();
    await flushMicrotasks();
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual(["/v1/auth/refresh"]);

    resolveRefresh(json({ errorCode: "INVALID_REFRESH_TOKEN" }, 401));
    expect(await refresh).toBeInstanceOf(ApiError);
    await expect(logout).resolves.toBeUndefined();
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([
      "/v1/auth/refresh",
      "/v1/auth/logout",
    ]);
  });

  it("sends login credentials without a bearer token", async () => {
    setStoredSession(session("jwt-secret"));
    const fetchMock = vi.fn().mockResolvedValue(tokenResponse("login-token"));
    vi.stubGlobal("fetch", fetchMock);

    const result = await loginPlayer({ identifier: "lucky_player", password: "StrongPass123!" });

    expect(result.accessToken).toBe("login-token");
    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect((init.headers as Record<string, string>).Authorization).toBeUndefined();
    expect(init.body).toBe(
      JSON.stringify({ identifier: "lucky_player", password: "StrongPass123!" }),
    );
  });
});
