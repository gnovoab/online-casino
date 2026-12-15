import { useEffect, useRef, useState, type FormEvent } from "react";
import { useNavigate } from "react-router-dom";
import { ApiError, selfExcludePlayer, type SelfExclusionDuration } from "../../api/client";
import { useAuth } from "../../auth/authContext";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { ErrorSummary } from "../../components/ErrorSummary";
import { Input } from "../../components/Input";
import { Modal } from "../../components/Modal";
import { Select } from "../../components/Select";
import { useErrorFocus } from "../auth/useErrorFocus";
import { type Errors } from "../auth/validation";

const DURATION_OPTIONS = [
  { value: "", label: "Select a duration" },
  { value: "SIX_MONTHS", label: "6 Months (cannot be lifted early)" },
  { value: "ONE_YEAR", label: "1 Year (cannot be lifted early)" },
  { value: "TWO_YEARS", label: "2 Years (cannot be lifted early)" },
  { value: "FIVE_YEARS", label: "5 Years (cannot be lifted early)" },
  { value: "PERMANENT", label: "Permanent (account can never be reactivated)" },
] as const;

const CONSEQUENCES: Record<string, string> = {
  "": "Choose a duration to see what it means.",
  SIX_MONTHS:
    "6 months from now. It expires automatically after the period ends, subject to a GAMSTOP check if you sign in again.",
  ONE_YEAR:
    "1 year from now. It expires automatically after the period ends, subject to a GAMSTOP check if you sign in again.",
  TWO_YEARS:
    "2 years from now. It expires automatically after the period ends, subject to a GAMSTOP check if you sign in again.",
  FIVE_YEARS:
    "5 years from now. It expires automatically after the period ends, subject to a GAMSTOP check if you sign in again.",
  PERMANENT: "Permanent. Your account can never be reactivated.",
};

const LABELS: Record<string, string> = {
  duration: "Duration",
  currentPassword: "Confirm Current Password",
  acknowledgement: "Acknowledgement",
};

function validate(duration: string, password: string, acknowledged: boolean): Errors {
  const errors: Errors = {};
  if (!duration) errors.duration = "Choose a duration.";
  if (password.length < 8 || password.length > 128)
    errors.currentPassword = "Password must be 8–128 characters.";
  if (!acknowledged)
    errors.acknowledgement =
      "Please confirm you understand self-exclusion is immediate and irreversible while active.";
  return errors;
}

export function SelfExclusionPage() {
  const { session } = useAuth();
  const navigate = useNavigate();
  const [duration, setDuration] = useState("");
  const [password, setPassword] = useState("");
  const [acknowledged, setAcknowledged] = useState(false);
  const [errors, setErrors] = useState<Errors>({});
  const [modalOpen, setModalOpen] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [cooldown, setCooldown] = useState(0);
  const [unavailable, setUnavailable] = useState(false);
  const inFlight = useRef(false);
  const cancelRef = useRef<HTMLButtonElement>(null);
  const { summaryRef, focusErrors } = useErrorFocus();

  useEffect(() => {
    if (cooldown <= 0) return;
    const timer = setTimeout(() => setCooldown((s) => s - 1), 1000);
    return () => clearTimeout(timer);
  }, [cooldown]);

  // Session cleared by the client wipe (201/403): the guard redirects to
  // responsible gambling; render nothing rather than a stale form.
  if (!session) return null;

  function handleReview(event: FormEvent) {
    event.preventDefault();
    const found = validate(duration, password, acknowledged);
    setErrors(found);
    if (Object.keys(found).length > 0) return focusErrors(Object.keys(found));
    setModalOpen(true);
  }

  async function confirmSelfExclusion() {
    if (inFlight.current) return;
    inFlight.current = true;
    setSubmitting(true);
    setUnavailable(false);
    try {
      // Client wipes the session as excluded and broadcasts on 201.
      await selfExcludePlayer({
        duration: duration as SelfExclusionDuration,
        currentPassword: password,
      });
      navigate("/responsible-gambling", { replace: true });
    } catch (err) {
      const apiError = err instanceof ApiError ? err : new ApiError(0, "NETWORK_ERROR");
      setModalOpen(false);
      if (apiError.status === 401 && apiError.errorCode === "INVALID_CREDENTIALS") {
        setErrors({
          currentPassword: "Current password is incorrect. Your account remains active.",
        });
        focusErrors(["currentPassword"]);
      } else if (apiError.status === 400 && apiError.fieldErrors.length > 0) {
        const server: Errors = Object.fromEntries(
          apiError.fieldErrors.map((f) => [f.field, f.message]),
        );
        setErrors(server);
        focusErrors(Object.keys(server));
      } else if (apiError.status === 401) {
        // Non-credential 401 (e.g. TOKEN_EXPIRED): not a wrong-password signal;
        // surface the generic unavailable path and leave the session to the client.
        setUnavailable(true);
      } else if (apiError.status === 400) {
        setUnavailable(true);
      } else if (apiError.status === 429) {
        setCooldown(apiError.retryAfterSeconds ?? 60);
      } else if (apiError.status !== 403) {
        setUnavailable(true);
      }
      // 403: client already wiped as excluded; the guard redirects.
    } finally {
      inFlight.current = false;
      setSubmitting(false);
    }
  }

  return (
    <section className="card card-se" aria-labelledby="self-exclusion-title">
      <h1 id="self-exclusion-title">Self-Exclusion</h1>
      <Banner tone="danger">
        Self-exclusion takes effect immediately and cannot be cancelled, shortened, or reversed
        while active. All active sessions will be signed out.
      </Banner>
      {cooldown > 0 && (
        <Banner tone="warning">
          Too many requests. Please wait {cooldown} seconds before trying again.
        </Banner>
      )}
      {unavailable && (
        <Banner tone="warning">
          We couldn’t activate self-exclusion right now. Please try again shortly.
        </Banner>
      )}
      {Object.keys(errors).length > 1 && (
        <ErrorSummary ref={summaryRef} errors={errors} labels={LABELS} />
      )}
      <form onSubmit={handleReview} noValidate aria-busy={submitting || undefined}>
        <Select
          id="duration"
          label="Duration"
          options={DURATION_OPTIONS}
          value={duration}
          onChange={(e) => setDuration(e.target.value)}
          error={errors.duration}
        />
        <p aria-live="polite">{CONSEQUENCES[duration]}</p>
        <Input
          id="currentPassword"
          label="Confirm Current Password"
          type="password"
          autoComplete="current-password"
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          error={errors.currentPassword}
        />
        <div className="field">
          <div className="checkbox-row">
            <input
              id="acknowledgement"
              type="checkbox"
              checked={acknowledged}
              onChange={(e) => setAcknowledged(e.target.checked)}
              aria-invalid={errors.acknowledgement ? true : undefined}
              aria-describedby={errors.acknowledgement ? "acknowledgement-error" : undefined}
            />
            <label htmlFor="acknowledgement">
              I understand that self-exclusion is immediate, irreversible while active, and cannot
              be cancelled or shortened.
            </label>
          </div>
          {errors.acknowledgement && (
            <p id="acknowledgement-error" className="field-error">
              {errors.acknowledgement}
            </p>
          )}
        </div>
        <Button type="submit" variant="danger" disabled={!acknowledged || cooldown > 0}>
          Review &amp; Confirm Self-Exclusion
        </Button>
      </form>
      <Modal
        open={modalOpen}
        onClose={() => setModalOpen(false)}
        title="Confirm Self-Exclusion"
        closeOnEscape={!submitting}
        initialFocusRef={cancelRef}
      >
        <p>{CONSEQUENCES[duration]}</p>
        <p>
          This takes effect immediately, cannot be cancelled, shortened, or reversed while active,
          and signs you out everywhere.
        </p>
        <div className="modal-actions">
          <Button
            type="button"
            variant="secondary"
            ref={cancelRef}
            disabled={submitting}
            onClick={() => setModalOpen(false)}
          >
            Cancel
          </Button>
          <Button
            type="button"
            variant="danger"
            loading={submitting}
            onClick={() => void confirmSelfExclusion()}
          >
            {submitting ? "Activating self-exclusion..." : "Confirm Self-Exclusion"}
          </Button>
        </div>
      </Modal>
    </section>
  );
}
