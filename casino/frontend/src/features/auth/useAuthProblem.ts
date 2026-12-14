import { useCallback, useEffect, useState } from "react";
import { ApiError } from "../../api/client";

export interface ProblemView {
  tone: "danger" | "warning";
  text: string;
  /** Show the non-promotional responsible-gambling link. */
  support?: boolean;
}

export const mmss = (s: number) =>
  `${String(Math.floor(s / 60)).padStart(2, "0")}:${String(s % 60).padStart(2, "0")}`;

function describe(err: ApiError, remaining: number, context: "login" | "register"): ProblemView {
  switch (err.status) {
    case 400:
      return { tone: "danger", text: "Please correct the highlighted fields and try again." };
    case 401:
      return { tone: "danger", text: "Invalid email/username or password." };
    case 403:
      if (err.errorCode === "SELF_EXCLUDED" || err.errorCode === "GAMSTOP_EXCLUDED")
        return {
          tone: "danger",
          support: true,
          text: "Access is blocked because an active self-exclusion or GAMSTOP exclusion applies to this account.",
        };
      break;
    case 409:
      return { tone: "danger", text: "An account with this email or username already exists." };
    case 422:
      if (err.errorCode === "UNDERAGE_APPLICANT")
        return { tone: "danger", text: "You must be at least 18 years old to register." };
      break;
    case 423:
      return {
        tone: "warning",
        text: remaining
          ? `Account temporarily locked after repeated failed attempts. Try again in ${mmss(remaining)}.`
          : "Account temporarily locked after repeated failed attempts. Try again in up to 15 minutes.",
      };
    case 429:
      return {
        tone: "warning",
        text: remaining
          ? `Too many requests. Please wait ${remaining} seconds before trying again.`
          : "Too many requests. Please wait a moment before trying again.",
      };
    case 503:
      if (err.errorCode === "COMPLIANCE_CHECK_UNAVAILABLE")
        return {
          tone: "warning",
          text: "Compliance verification (GAMSTOP) is temporarily unavailable. For your protection, this request cannot be completed right now. Please try again shortly.",
        };
      break;
  }
  return {
    tone: "warning",
    text:
      err.status === 0 || err.status >= 500
        ? `We couldn't ${context === "login" ? "sign you in" : "create your account"} right now. Please try again shortly.`
        : "Something went wrong. Please try again.",
  };
}

/** Maps an {@link ApiError} to user-safe copy and drives the Retry-After countdown (423/429). */
export function useAuthProblem(context: "login" | "register") {
  const [error, setError] = useState<ApiError | null>(null);
  const [remaining, setRemaining] = useState(0);

  useEffect(() => {
    if (remaining <= 0) return;
    const t = setTimeout(() => setRemaining((r) => r - 1), 1000);
    return () => clearTimeout(t);
  }, [remaining]);

  const fail = useCallback((e: ApiError) => {
    setError(e);
    setRemaining(e.status === 423 || e.status === 429 ? (e.retryAfterSeconds ?? 0) : 0);
  }, []);
  const clear = useCallback(() => {
    setError(null);
    setRemaining(0);
  }, []);

  return {
    view: error ? describe(error, remaining, context) : null,
    error,
    cooling: remaining > 0,
    fail,
    clear,
  };
}
