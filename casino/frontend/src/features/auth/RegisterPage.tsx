import { useRef, useState, type ComponentProps, type FormEvent } from "react";
import { Link, Navigate, useNavigate } from "react-router-dom";
import { ApiError, registerPlayer, type RegisterPlayerRequest as Values } from "../../api/client";
import { useAuth } from "../../auth/authContext";
import { Button } from "../../components/Button";
import { ErrorSummary } from "../../components/ErrorSummary";
import { Input } from "../../components/Input";
import { ProblemBanner } from "./ProblemBanner";
import { useAuthProblem } from "./useAuthProblem";
import { useErrorFocus } from "./useErrorFocus";
import { validateRegister, type Errors } from "./validation";

const LABELS: Record<keyof Values, string> = {
  firstName: "First name",
  lastName: "Last name",
  dateOfBirth: "Date of birth",
  addressLine1: "Address line 1",
  city: "City",
  postcode: "Postcode",
  country: "Country code",
  email: "Email",
  username: "Username",
  password: "Password",
};

export function RegisterPage() {
  const { session, clearSession } = useAuth();
  const navigate = useNavigate();
  const [values, setValues] = useState<Values>({
    firstName: "",
    lastName: "",
    dateOfBirth: "",
    addressLine1: "",
    city: "",
    postcode: "",
    country: "GB",
    email: "",
    username: "",
    password: "",
  });
  const [errors, setErrors] = useState<Errors>({});
  const [pending, setPending] = useState(false);
  const inFlight = useRef(false);
  const problem = useAuthProblem("register");
  const { summaryRef, focusErrors } = useErrorFocus();

  if (session) return <Navigate to="/" replace />;

  async function onSubmit(e: FormEvent) {
    e.preventDefault();
    if (inFlight.current || problem.cooling) return;
    problem.clear();
    const payload = { ...values, postcode: values.postcode.trim().toUpperCase() };
    const found = validateRegister(payload);
    setErrors(found);
    if (Object.keys(found).length > 0) return focusErrors(Object.keys(found));
    inFlight.current = true;
    setPending(true);
    try {
      await registerPlayer(payload);
      navigate("/login", { state: { registered: true }, replace: true });
    } catch (err) {
      const apiError = err instanceof ApiError ? err : new ApiError(0, "NETWORK_ERROR");
      if (apiError.status === 403) clearSession();
      const server: Errors = Object.fromEntries(
        apiError.fieldErrors.map((f) => [f.field, f.message]),
      );
      if (apiError.status === 422 && apiError.errorCode === "UNDERAGE_APPLICANT")
        server.dateOfBirth = "You must be at least 18 years old to register.";
      setErrors(server);
      focusErrors(Object.keys(server));
      problem.fail(apiError);
      setValues((v) => ({ ...v, password: "" }));
    } finally {
      inFlight.current = false;
      setPending(false);
    }
  }

  const f = (name: keyof Values, extra: Partial<ComponentProps<typeof Input>> = {}) => (
    <Input
      id={name}
      name={name}
      label={LABELS[name]}
      value={values[name]}
      onChange={(e) => setValues((v) => ({ ...v, [name]: e.target.value }))}
      error={errors[name]}
      {...extra}
    />
  );

  return (
    <section className="card" aria-labelledby="register-title">
      <h1 id="register-title">Create Play-Money Account</h1>
      <p>Play-money only (PLAY credits have no cash value). You must be 18 or older.</p>
      {problem.view && <ProblemBanner view={problem.view} />}
      {Object.keys(errors).length > 1 && (
        <ErrorSummary ref={summaryRef} errors={errors} labels={LABELS} />
      )}
      <form onSubmit={onSubmit} noValidate aria-busy={pending || undefined}>
        <fieldset>
          <legend>Personal details</legend>
          {f("firstName", { autoComplete: "given-name" })}
          {f("lastName", { autoComplete: "family-name" })}
          {f("dateOfBirth", {
            type: "date",
            hint: "You must be 18 or older",
            autoComplete: "bday",
          })}
        </fieldset>
        <fieldset>
          <legend>Address</legend>
          {f("addressLine1", { autoComplete: "address-line1" })}
          {f("city", { autoComplete: "address-level2" })}
          {f("postcode", { autoComplete: "postal-code" })}
          {f("country", {
            maxLength: 2,
            hint: "2-letter ISO code, e.g. GB",
            autoComplete: "country",
          })}
        </fieldset>
        <fieldset>
          <legend>Account credentials</legend>
          {f("email", { type: "email", autoComplete: "email" })}
          {f("username", {
            autoComplete: "username",
            hint: "3–32 characters: letters, numbers, underscores",
          })}
          {f("password", {
            type: "password",
            autoComplete: "new-password",
            hint: "At least 8 characters",
          })}
        </fieldset>
        <Button type="submit" loading={pending} disabled={problem.cooling}>
          {pending ? "Creating account..." : "Create Account"}
        </Button>
      </form>
      <p>
        Already have an account? <Link to="/login">Log In</Link>
      </p>
    </section>
  );
}
