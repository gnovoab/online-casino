import { getStoredSession, setStoredSession } from "../auth/sessionStore";
import type { components } from "./schema";

export type RegisterPlayerRequest = components["schemas"]["RegisterPlayerRequest"];
export type LoginRequest = components["schemas"]["LoginRequest"];
export type AuthTokenResponse = components["schemas"]["AuthTokenResponse"];
export type PlayerProfileResponse = components["schemas"]["PlayerProfileResponse"];
export type FieldError = NonNullable<components["schemas"]["ProblemDetail"]["fieldErrors"]>[number];

/** Typed RFC 9457 error. Only `errorCode`, `status` and field errors are exposed, never server detail. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly errorCode: string,
    readonly fieldErrors: FieldError[] = [],
    readonly retryAfterSeconds?: number,
  ) {
    super(`${status} ${errorCode}`);
  }
}

const CLIENT_HEADERS = { "X-Casino-Client": "web" } as const;
const EXCLUDED_CODES = new Set(["SELF_EXCLUDED", "GAMSTOP_EXCLUDED"]);

export interface RequestOptions {
  body?: unknown;
  /** Per-intent UUID v4 header, reused across retries of the same mutation. */
  idempotencyKey?: string;
  headers?: Record<string, string>;
  /** Defaults to true; cookie-auth endpoints opt out so bearer tokens are never sent to them. */
  auth?: boolean;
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
  try {
    return await fetch(path, {
      method,
      credentials: "include",
      headers,
      ...(options.body !== undefined ? { body: JSON.stringify(options.body) } : {}),
    });
  } catch {
    throw new ApiError(0, "NETWORK_ERROR");
  }
}

async function toApiError(res: Response): Promise<ApiError> {
  let problem: Partial<components["schemas"]["ProblemDetail"]> = {};
  try {
    problem = (await res.json()) as typeof problem;
  } catch {
    /* non-JSON error body: fall back to status-only mapping */
  }
  const retryAfter = Number(res.headers.get("Retry-After"));
  const validRetryAfter = Number.isInteger(retryAfter) && retryAfter > 0;
  return new ApiError(
    res.status,
    typeof problem.errorCode === "string" ? problem.errorCode : "UNKNOWN",
    Array.isArray(problem.fieldErrors) ? problem.fieldErrors : [],
    validRetryAfter ? Math.min(retryAfter, 3600) : undefined,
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
    inFlightRefresh = apiRequest<AuthTokenResponse>("POST", "/v1/auth/refresh", {
      headers: CLIENT_HEADERS,
      auth: false,
    }).finally(() => {
      inFlightRefresh = null;
    });
  }
  return inFlightRefresh;
}

let inFlightRetryRefresh: Promise<boolean> | null = null;

function refreshForRetry(): Promise<boolean> {
  if (!inFlightRetryRefresh) {
    inFlightRetryRefresh = refreshSession()
      .then((res) => {
        setStoredSession({
          accessToken: res.accessToken,
          expiresAt: Date.now() + res.expiresInSeconds * 1000,
          lastLoginAt: res.lastLoginAt ?? null,
        });
        return true;
      })
      .catch(() => {
        setStoredSession(null);
        return false;
      })
      .finally(() => {
        inFlightRetryRefresh = null;
      });
  }
  return inFlightRetryRefresh;
}

export async function apiRequest<TResponse>(
  method: "GET" | "POST" | "PUT" | "PATCH" | "DELETE",
  path: string,
  options: RequestOptions = {},
): Promise<TResponse> {
  const authenticated = options.auth !== false;
  let res = await send(method, path, options);
  if (res.status === 401 && authenticated) {
    const refreshed = await refreshForRetry();
    if (refreshed) res = await send(method, path, options);
    if (res.status === 401) setStoredSession(null);
  }
  if (res.status === 204) return undefined as TResponse;
  if (res.ok) return (await res.json()) as TResponse;
  const error = await toApiError(res);
  if (error.status === 403 && EXCLUDED_CODES.has(error.errorCode)) setStoredSession(null);
  throw error;
}

export const registerPlayer = (req: RegisterPlayerRequest) =>
  apiRequest<PlayerProfileResponse>("POST", "/v1/auth/register", { body: req, auth: false });

export async function loginPlayer(req: LoginRequest): Promise<AuthTokenResponse> {
  await awaitInFlightRefresh();
  return apiRequest<AuthTokenResponse>("POST", "/v1/auth/login", { body: req, auth: false });
}

export async function logoutPlayer(): Promise<void> {
  await awaitInFlightRefresh();
  return apiRequest<void>("POST", "/v1/auth/logout", { headers: CLIENT_HEADERS, auth: false });
}
