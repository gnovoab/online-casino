import { broadcastAuthEvent } from "../auth/authSessionChannel";
import {
  getAuthGeneration,
  getStoredSession,
  getTokenSubject,
  setStoredSession,
  wipeSession,
} from "../auth/sessionStore";
import type { components } from "./schema";

export type RegisterPlayerRequest = components["schemas"]["RegisterPlayerRequest"];
export type LoginRequest = components["schemas"]["LoginRequest"];
export type AuthTokenResponse = components["schemas"]["AuthTokenResponse"];
export type PlayerProfileResponse = components["schemas"]["PlayerProfileResponse"];
export type WalletResponse = components["schemas"]["WalletResponse"];
export type WalletMutationRequest = components["schemas"]["WalletMutationRequest"];
export type WalletTransactionResponse = components["schemas"]["WalletTransactionResponse"];
export type TransactionType = components["schemas"]["TransactionType"];
export type TransactionPageResponse = components["schemas"]["TransactionPageResponse"];
export type SelfExclusionDuration = components["schemas"]["SelfExclusionDuration"];
export type SelfExclusionRequest = components["schemas"]["SelfExclusionRequest"];
export type SelfExclusionResponse = components["schemas"]["SelfExclusionResponse"];
export type FieldError = NonNullable<components["schemas"]["ProblemDetail"]["fieldErrors"]>[number];

/** Typed RFC 9457 error. Only `errorCode`, `status` and field errors are exposed, never server detail. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly errorCode: string,
    readonly fieldErrors: FieldError[] = [],
    readonly retryAfterSeconds?: number,
    /** slot-engine `409 ROUND_IN_PROGRESS` only: the round to poll. */
    readonly roundId?: string,
  ) {
    super(`${status} ${errorCode}`);
  }
}

const CLIENT_HEADERS = { "X-Casino-Client": "web" } as const;
export const EXCLUDED_CODES = new Set(["SELF_EXCLUDED", "GAMSTOP_EXCLUDED"]);

export interface RequestOptions {
  body?: unknown;
  idempotencyKey?: string;
  headers?: Record<string, string>;
  auth?: boolean;
  /** Honoured for GET only: aborting a mutation would hide whether it was applied. */
  signal?: AbortSignal;
}

export function createIdempotencyKey(): string {
  return crypto.randomUUID();
}

async function send(method: string, path: string, options: RequestOptions): Promise<Response> {
  const headers: Record<string, string> = { Accept: "application/json", ...options.headers };
  if (options.body !== undefined) headers["Content-Type"] = "application/json";
  if (options.idempotencyKey) headers["Idempotency-Key"] = options.idempotencyKey;
  const token = options.auth === false ? null : getStoredSession()?.accessToken;
  if (token) headers.Authorization = `Bearer ${token}`;
  const signal = method === "GET" ? options.signal : undefined;
  try {
    return await fetch(path, {
      method,
      credentials: "include",
      headers,
      ...(options.body !== undefined ? { body: JSON.stringify(options.body) } : {}),
      ...(signal ? { signal } : {}),
    });
  } catch (error) {
    // A caller's own abort is not a network failure: surface it unchanged.
    if (signal?.aborted) throw error;
    throw new ApiError(0, "NETWORK_ERROR");
  }
}

/** `Retry-After` in whole seconds, capped at an hour; anything else is ignored. */
function retryAfterSecondsOf(res: Response): number | undefined {
  const seconds = Number(res.headers.get("Retry-After"));
  return Number.isInteger(seconds) && seconds > 0 ? Math.min(seconds, 3600) : undefined;
}

async function toApiError(res: Response): Promise<ApiError> {
  let problem: Partial<components["schemas"]["ProblemDetail"]> = {};
  try {
    problem = (await res.json()) as typeof problem;
  } catch {
    /* non-JSON error body: fall back to status-only mapping */
  }
  const { roundId } = problem as { roundId?: unknown };
  return new ApiError(
    res.status,
    typeof problem.errorCode === "string" ? problem.errorCode : "UNKNOWN",
    Array.isArray(problem.fieldErrors) ? problem.fieldErrors : [],
    retryAfterSecondsOf(res),
    typeof roundId === "string" ? roundId : undefined,
  );
}

let inFlightRefresh: Promise<AuthTokenResponse> | null = null;

async function awaitInFlightRefresh(): Promise<void> {
  while (inFlightRefresh) {
    await inFlightRefresh.catch(() => undefined);
  }
}

export function refreshSession(): Promise<AuthTokenResponse> {
  if (!inFlightRefresh) {
    const run = () =>
      apiRequest<AuthTokenResponse>("POST", "/v1/auth/refresh", {
        headers: CLIENT_HEADERS,
        auth: false,
      });
    // Cross-tab serialization (ADR-005): only one tab presents the rotating refresh
    // cookie at a time; a waiting tab runs afterwards with the fresh cookie instead
    // of replaying the revoked one and tripping reuse revocation.
    const locked =
      typeof navigator !== "undefined" && "locks" in navigator
        ? navigator.locks
            .request<Promise<AuthTokenResponse>>("casino-auth-refresh", run)
            .then((res) => res)
        : run();
    inFlightRefresh = locked.finally(() => {
      inFlightRefresh = null;
    });
  }
  return inFlightRefresh;
}

let inFlightRetryRefresh: Promise<boolean> | null = null;

/**
 * Shared by every request that 401s while it is in flight. `true` only says the
 * refreshed token was adopted: each caller must still check its own generation.
 */
function refreshForRetry(): Promise<boolean> {
  if (!inFlightRetryRefresh) {
    const generationAtRefresh = getAuthGeneration();
    inFlightRetryRefresh = refreshSession()
      .then((res) => {
        // A logout/login during the first flight bumped the generation: drop the
        // refreshed token instead of resurrecting a session the user just ended.
        if (getAuthGeneration() !== generationAtRefresh) return false;
        // The refresh cookie is shared across tabs: a different subject means
        // another player signed in, so end this tab's session and replay nothing.
        const held = getStoredSession()?.accessToken;
        if (getTokenSubject(res.accessToken) !== getTokenSubject(held)) {
          wipeSession(false);
          return false;
        }
        setStoredSession({
          accessToken: res.accessToken,
          expiresAt: Date.now() + res.expiresInSeconds * 1000,
          lastLoginAt: res.lastLoginAt ?? null,
        });
        return true;
      })
      .catch((error: unknown) => {
        // Wipe only on a definitive 401 (revoked/reused cookie); a network failure
        // (status 0) is not proof of revocation, and a stale generation must never
        // wipe a newer session installed after logout.
        if (
          getAuthGeneration() === generationAtRefresh &&
          error instanceof ApiError &&
          error.status === 401
        )
          wipeSession(false);
        return false;
      })
      .finally(() => {
        inFlightRetryRefresh = null;
      });
  }
  return inFlightRetryRefresh;
}

export interface ApiResult<TResponse> {
  status: number;
  data: TResponse;
  /** Set when a successful reply carries `Retry-After`, such as a `202`. */
  retryAfterSeconds?: number;
}

/** Like {@link apiRequest} but keeps the HTTP status so callers can branch on 200/201/202. */
export async function apiRequestDetailed<TResponse>(
  method: "GET" | "POST" | "PUT" | "PATCH" | "DELETE",
  path: string,
  options: RequestOptions = {},
): Promise<ApiResult<TResponse>> {
  const authenticated = options.auth !== false;
  // Captured before the first flight so a logout that lands while this request is
  // in flight (before its 401 arrives) still invalidates the refresh/replay below.
  const generationAtSend = getAuthGeneration();
  const sameSession = () => getAuthGeneration() === generationAtSend;
  // A request sent without a token belongs to no player and is never replayed.
  const sentWithToken = authenticated && Boolean(getStoredSession()?.accessToken);
  let res = await send(method, path, options);
  let parsedError: ApiError | null = null;
  if (res.status === 401 && sentWithToken && sameSession()) {
    // No `await` may separate the second check from the replay in `send`.
    if ((await refreshForRetry()) && sameSession()) {
      res = await send(method, path, options);
      if (res.status === 401) {
        parsedError = await toApiError(res);
        // INVALID_CREDENTIALS on the replay is an endpoint credential check
        // (e.g. wrong current password), not a dead session: the refresh just
        // succeeded, so keep the session and let the caller surface the error.
        if (parsedError.errorCode !== "INVALID_CREDENTIALS" && sameSession()) wipeSession(false);
      }
    }
  }
  if (res.status === 204) return { status: 204, data: undefined as TResponse };
  if (res.ok) {
    const data = (await res.json()) as TResponse;
    const retryAfterSeconds = retryAfterSecondsOf(res);
    return { status: res.status, data, ...(retryAfterSeconds ? { retryAfterSeconds } : {}) };
  }
  const error = parsedError ?? (await toApiError(res));
  if (error.status === 403 && EXCLUDED_CODES.has(error.errorCode) && sameSession()) {
    wipeSession(true);
    broadcastAuthEvent("self-excluded");
  }
  throw error;
}

export async function apiRequest<TResponse>(
  method: "GET" | "POST" | "PUT" | "PATCH" | "DELETE",
  path: string,
  options: RequestOptions = {},
): Promise<TResponse> {
  return (await apiRequestDetailed<TResponse>(method, path, options)).data;
}

export const registerPlayer = (req: RegisterPlayerRequest) =>
  apiRequest<PlayerProfileResponse>("POST", "/v1/auth/register", { body: req, auth: false });

let inFlightLogout: Promise<void> | null = null;
let loginQueuedBehindLogout = false;

/** True while a re-login is queued/executing behind an explicit logout request. */
export function isLoginQueuedBehindLogout(): boolean {
  return loginQueuedBehindLogout;
}

export async function loginPlayer(req: LoginRequest): Promise<AuthTokenResponse> {
  const queuedBehindLogout = inFlightLogout !== null;
  if (queuedBehindLogout) {
    loginQueuedBehindLogout = true;
    await inFlightLogout?.catch(() => undefined);
  }
  await awaitInFlightRefresh();
  try {
    return await apiRequest<AuthTokenResponse>("POST", "/v1/auth/login", {
      body: req,
      auth: false,
    });
  } finally {
    if (queuedBehindLogout) loginQueuedBehindLogout = false;
  }
}

export function logoutPlayer(): Promise<void> {
  if (!inFlightLogout) {
    const run = (async () => {
      await awaitInFlightRefresh();
      await apiRequest<void>("POST", "/v1/auth/logout", { headers: CLIENT_HEADERS, auth: false });
    })();
    inFlightLogout = run.finally(() => {
      inFlightLogout = null;
    });
  }
  return inFlightLogout;
}

/**
 * Activates self-exclusion server-side (all sessions revoked, cookie cleared).
 * On 201 the local session is wiped as excluded immediately (same terminal
 * state as the 403 path) and sibling tabs are notified token-free.
 */
export async function selfExcludePlayer(req: SelfExclusionRequest): Promise<SelfExclusionResponse> {
  const res = await apiRequest<SelfExclusionResponse>("POST", "/v1/players/me/self-exclusions", {
    body: req,
  });
  wipeSession(true);
  broadcastAuthEvent("self-excluded");
  return res;
}

export function getMyWallet(): Promise<WalletResponse> {
  return apiRequest<WalletResponse>("GET", "/v1/wallets/me");
}

export function depositFunds(
  amount: number,
  idempotencyKey: string,
): Promise<WalletTransactionResponse> {
  return apiRequest<WalletTransactionResponse>("POST", "/v1/wallets/me/deposits", {
    body: { amount } satisfies WalletMutationRequest,
    idempotencyKey,
  });
}

export function withdrawFunds(
  amount: number,
  idempotencyKey: string,
): Promise<WalletTransactionResponse> {
  return apiRequest<WalletTransactionResponse>("POST", "/v1/wallets/me/withdrawals", {
    body: { amount } satisfies WalletMutationRequest,
    idempotencyKey,
  });
}

export interface TransactionQuery {
  type: TransactionType | "";
  from: string;
  to: string;
  page: number;
}

/** Newest-first ledger page; empty filters are omitted. */
export function listMyTransactions({ page, ...filters }: TransactionQuery) {
  const params = new URLSearchParams({ page: String(page), pageSize: "20" });
  for (const [name, value] of Object.entries(filters)) if (value) params.set(name, value);
  return apiRequest<TransactionPageResponse>("GET", `/v1/wallets/me/transactions?${params}`);
}
