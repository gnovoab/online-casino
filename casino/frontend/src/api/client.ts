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

async function post<T>(
  path: string,
  body?: unknown,
  extraHeaders?: Record<string, string>,
): Promise<T> {
  let res: Response;
  try {
    res = await fetch(path, {
      method: "POST",
      credentials: "include",
      headers: {
        ...(body !== undefined ? { "Content-Type": "application/json" } : {}),
        Accept: "application/json",
        ...extraHeaders,
      },
      ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
    });
  } catch {
    throw new ApiError(0, "NETWORK_ERROR");
  }
  if (res.status === 204) return undefined as T;
  if (res.ok) return (await res.json()) as T;
  let problem: Partial<components["schemas"]["ProblemDetail"]> = {};
  try {
    problem = (await res.json()) as typeof problem;
  } catch {
    /* non-JSON error body: fall back to status-only mapping */
  }
  const retryAfter = Number(res.headers.get("Retry-After"));
  const validRetryAfter = Number.isInteger(retryAfter) && retryAfter > 0;
  throw new ApiError(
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

export const registerPlayer = (req: RegisterPlayerRequest) =>
  post<PlayerProfileResponse>("/v1/auth/register", req);
export async function loginPlayer(req: LoginRequest): Promise<AuthTokenResponse> {
  await awaitInFlightRefresh();
  return post<AuthTokenResponse>("/v1/auth/login", req);
}
export function refreshSession(): Promise<AuthTokenResponse> {
  if (!inFlightRefresh) {
    inFlightRefresh = post<AuthTokenResponse>(
      "/v1/auth/refresh",
      undefined,
      CLIENT_HEADERS,
    ).finally(() => {
      inFlightRefresh = null;
    });
  }
  return inFlightRefresh;
}
export async function logoutPlayer(): Promise<void> {
  await awaitInFlightRefresh();
  return post<void>("/v1/auth/logout", undefined, CLIENT_HEADERS);
}
