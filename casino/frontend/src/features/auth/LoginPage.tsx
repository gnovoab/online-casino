import { useRef, useState, type FormEvent } from "react";
import { Link, Navigate, useLocation, useSearchParams } from "react-router-dom";
import { ApiError, loginPlayer, type LoginRequest } from "../../api/client";
import { useAuth } from "../../auth/authContext";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { ErrorSummary } from "../../components/ErrorSummary";
import { Input } from "../../components/Input";
import { ProblemBanner } from "./ProblemBanner";
import { safeReturnTo } from "./returnTo";
import { useAuthProblem } from "./useAuthProblem";
import { useErrorFocus } from "./useErrorFocus";
import { validateLogin, type Errors } from "./validation";

const LABELS = { identifier: "Email or username", password: "Password" };

export function LoginPage() {
  const { session, notice, setSession, clearSession, clearNotice } = useAuth();
  const [params] = useSearchParams();
  const location = useLocation();
  const [values, setValues] = useState<LoginRequest>({ identifier: "", password: "" });
  const [errors, setErrors] = useState<Errors>({});
  const [pending, setPending] = useState(false);
  const [sessionExpired, setSessionExpired] = useState(
    () => (location.state as { sessionExpired?: boolean } | null)?.sessionExpired ?? false,
  );
  const [registered, setRegistered] = useState(
    () => (location.state as { registered?: boolean } | null)?.registered ?? false,
  );
  const inFlight = useRef(false);
  const problem = useAuthProblem("login");
  const { summaryRef, focusErrors } = useErrorFocus();

  if (session) return <Navigate to={safeReturnTo(params.get("returnTo"))} replace />;

  async function onSubmit(e: FormEvent) {
    e.preventDefault();
    if (inFlight.current || problem.cooling) return;
    problem.clear();
    clearNotice();
    setSessionExpired(false);
    setRegistered(false);
    const found = validateLogin(values);
    setErrors(found);
    if (Object.keys(found).length > 0) return focusErrors(Object.keys(found));
    inFlight.current = true;
    setPending(true);
    try {
      const t = await loginPlayer(values);
      setSession({
        accessToken: t.accessToken,
        expiresAt: Date.now() + t.expiresInSeconds * 1000,
        lastLoginAt: t.lastLoginAt ?? null,
      });
    } catch (err) {
      const apiError = err instanceof ApiError ? err : new ApiError(0, "NETWORK_ERROR");
      if (apiError.status === 403) clearSession();
      problem.fail(apiError);
      setValues((v) => ({ ...v, password: "" }));
    } finally {
      inFlight.current = false;
      setPending(false);
    }
  }

  const set = (name: keyof LoginRequest) => (e: { target: { value: string } }) =>
    setValues((v) => ({ ...v, [name]: e.target.value }));
  const showSessionBanner = !problem.view && (notice !== null || sessionExpired);

  return (
    <section className="card card-narrow" aria-labelledby="login-title">
      <h1 id="login-title">Sign In</h1>
      {registered && !showSessionBanner && !problem.view && (
        <Banner tone="success">Account created. Sign in to start playing with play-money.</Banner>
      )}
      {showSessionBanner &&
        (notice === "signed-out-other-tab" ? (
          <Banner tone="info">
            You were signed out in another tab. Sign in again to continue.
          </Banner>
        ) : (
          <Banner tone="info">Your session has expired. Please sign in again.</Banner>
        ))}
      {problem.view && <ProblemBanner view={problem.view} />}
      {Object.keys(errors).length > 1 && (
        <ErrorSummary ref={summaryRef} errors={errors} labels={LABELS} />
      )}
      <form onSubmit={onSubmit} noValidate aria-busy={pending || undefined}>
        <Input
          id="identifier"
          label="Email or username"
          autoComplete="username"
          value={values.identifier}
          onChange={set("identifier")}
          error={errors.identifier}
        />
        <Input
          id="password"
          label="Password"
          type="password"
          autoComplete="current-password"
          value={values.password}
          onChange={set("password")}
          error={errors.password}
        />
        <Button type="submit" loading={pending} disabled={problem.cooling}>
          {pending ? "Signing in..." : "Sign In"}
        </Button>
      </form>
      <p>
        New here? <Link to="/register">Create an account</Link>
      </p>
    </section>
  );
}
