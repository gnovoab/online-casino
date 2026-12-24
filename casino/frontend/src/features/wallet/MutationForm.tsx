import { useEffect, useRef, useState, type FormEvent } from "react";
import {
  ApiError,
  createIdempotencyKey,
  depositFunds,
  withdrawFunds,
  type WalletTransactionResponse,
} from "../../api/client";
import { getStoredSession, getTokenSubject } from "../../auth/sessionStore";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { Input } from "../../components/Input";
import { Modal } from "../../components/Modal";
import { useErrorFocus } from "../auth/useErrorFocus";
import {
  canRetry,
  loadUnresolved,
  saveUnresolved,
  settleUnresolved,
  type Unresolved,
} from "./unresolved";
import { AMOUNT_HINT, formatPlay, validateAmount } from "./wallet";

const SERVER_AMOUNT_ERROR =
  "Enter an amount between 1.00 and 10,000.00 PLAY with up to 2 decimal places.";

type Problem = "validation" | "conflict" | "insufficient" | "rateLimit" | "generic";

const INSUFFICIENT_FUNDS_ERROR = "Insufficient play-money balance for this withdrawal.";

type Operation = {
  id: string;
  title: string;
  submitLabel: string;
  noun: string;
  verb: string;
  send: (amount: number, idempotencyKey: string) => Promise<WalletTransactionResponse>;
};

const DEPOSIT: Operation = {
  id: "deposit",
  title: "Simulated Deposit",
  submitLabel: "Deposit Play-Money",
  noun: "Deposit",
  verb: "deposit",
  send: depositFunds,
};

const WITHDRAWAL: Operation = {
  id: "withdraw",
  title: "Simulated Withdrawal",
  submitLabel: "Withdraw Play-Money",
  noun: "Withdrawal",
  verb: "withdraw",
  send: withdrawFunds,
};

/** ui-spec §5.4: only these responses end the request and release its Idempotency-Key. */
const KEY_RESET_STATUSES = new Set([400, 409, 422]);

/** `null` for a lost or failed response: the unresolved warning covers it. */
function problemOf({ status, errorCode }: ApiError): Problem | null {
  if (status === 422 && errorCode === "INSUFFICIENT_FUNDS") return "insufficient";
  if (status === 400) return "validation";
  if (status === 409) return "conflict";
  if (status === 429) return "rateLimit";
  if (status === 0 || status >= 500) return null;
  return "generic";
}

function problemText(problem: Problem, cooldown: number): string {
  switch (problem) {
    case "validation":
      return "Please correct the highlighted fields and try again.";
    case "conflict":
      return "This request conflicted with an earlier transaction key. Please review your recent transactions before submitting a new request.";
    case "insufficient":
      return INSUFFICIENT_FUNDS_ERROR;
    case "rateLimit":
      return cooldown > 0
        ? `Too many requests. Please wait ${cooldown} ${cooldown === 1 ? "second" : "seconds"} before trying again.`
        : "Too many requests. Please wait a moment before trying again.";
    case "generic":
      return "Something went wrong. Please try again.";
  }
}

/** The request may or may not have reached the ledger: say so, never "failed". */
function unresolvedText(record: Unresolved, { noun, verb }: Operation): string {
  const name = noun.toLowerCase();
  const lead = `We couldn’t confirm your ${name} of ${formatPlay(record.amount)}`;
  return canRetry(record)
    ? `${lead}, so it may or may not have been applied. Retry is safe and will not ${verb} twice. Leaving or reloading this page keeps this Retry for up to 23 hours, and changing the amount does not cancel it: a different amount is a new ${name}, which you will be asked to confirm. Signing out, your session ending or closing this tab discards the Retry.`
    : `${lead}, and it is now too old to retry safely. It may or may not have been applied. Check your balance before submitting a new ${name}.`;
}

type FormProps = { onBalanceMayHaveChanged: () => void };

export function DepositForm(props: FormProps) {
  return <MutationForm operation={DEPOSIT} {...props} />;
}

export function WithdrawForm(props: FormProps) {
  return <MutationForm operation={WITHDRAWAL} {...props} />;
}

function MutationForm({
  operation,
  onBalanceMayHaveChanged,
}: FormProps & { operation: Operation }) {
  const amountId = `${operation.id}-amount`;
  const [amount, setAmount] = useState("");
  const [amountError, setAmountError] = useState<string | null>(null);
  const [problem, setProblem] = useState<Problem | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const [cooldown, setCooldown] = useState(0);
  const [playerId] = useState(() => getTokenSubject(getStoredSession()?.accessToken));
  const [unresolved, setUnresolved] = useState(() => loadUnresolved(playerId, operation.id));
  const [confirming, setConfirming] = useState<number | null>(null);
  /** A key kept after a rejection that does not end the request (ui-spec §5.4). */
  const keyRef = useRef<string | null>(null);
  const inFlightRef = useRef(false);
  const { focusErrors } = useErrorFocus();
  const statusId = `${operation.id}-status`;

  useEffect(() => {
    if (cooldown <= 0) return;
    const timer = setTimeout(() => setCooldown((seconds) => seconds - 1), 1000);
    return () => clearTimeout(timer);
  }, [cooldown]);

  async function send(value: number, moveFocus: boolean) {
    if (inFlightRef.current || cooldown > 0) return;
    inFlightRef.current = true;
    setPending(true);
    setProblem(null);
    setSuccess(null);
    const previous = unresolved;
    const replay = previous?.amount === value && canRetry(previous) ? previous : null;
    const record = replay ?? {
      key: keyRef.current ?? createIdempotencyKey(),
      amount: value,
      sentAt: Date.now(),
    };
    // Stored before sending: a reload while the request is in flight must not lose the key.
    saveUnresolved(playerId, operation.id, record);
    let focusId = moveFocus ? statusId : null;
    try {
      const result = await operation.send(record.amount, record.key);
      settleUnresolved(playerId, operation.id, record.key, null);
      setUnresolved(null);
      keyRef.current = null;
      setAmount("");
      setSuccess(
        `${operation.noun} of ${formatPlay(result.amount)} applied. Balance is now ${formatPlay(result.balanceAfter)}.`,
      );
      onBalanceMayHaveChanged();
    } catch (error) {
      const apiError = error instanceof ApiError ? error : new ApiError(0, "NETWORK_ERROR");
      const terminal = KEY_RESET_STATUSES.has(apiError.status);
      const lost = apiError.status === 0 || apiError.status >= 500;
      if (!replay && !lost) {
        // This new request was rejected; an earlier unresolved one stays unresolved.
        settleUnresolved(playerId, operation.id, record.key, previous);
        keyRef.current = terminal ? null : record.key;
      } else {
        if (terminal) settleUnresolved(playerId, operation.id, record.key, null);
        setUnresolved(terminal ? null : record);
        keyRef.current = null;
      }
      setProblem(problemOf(apiError));
      setCooldown(apiError.status === 429 ? (apiError.retryAfterSeconds ?? 0) : 0);
      const insufficient = problemOf(apiError) === "insufficient";
      if (insufficient || apiError.fieldErrors.some((field) => field.field === "amount")) {
        setAmountError(insufficient ? INSUFFICIENT_FUNDS_ERROR : SERVER_AMOUNT_ERROR);
        focusId = amountId;
      }
      // Re-read the server balance when the ledger may differ from what is on screen.
      if (lost || [409, 422].includes(apiError.status)) onBalanceMayHaveChanged();
    } finally {
      inFlightRef.current = false;
      setPending(false);
      if (focusId) focusErrors([focusId]);
    }
  }

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    if (inFlightRef.current || cooldown > 0) return;
    const parsed = validateAmount(amount);
    setAmountError(parsed.error);
    if (parsed.value === null) {
      setProblem(null);
      setSuccess(null);
      focusErrors([amountId]);
      return;
    }
    // Anything but a same-key replay could apply on top of the unresolved request.
    if (unresolved && (unresolved.amount !== parsed.value || !canRetry(unresolved))) {
      setConfirming(parsed.value);
      return;
    }
    void send(parsed.value, false);
  }

  function retry(record: Unresolved) {
    // The window may have closed since this was rendered: re-render without Retry.
    if (!canRetry(record)) setUnresolved({ ...record });
    else void send(record.amount, true);
  }

  return (
    <section className="card" aria-labelledby={`${operation.id}-title`}>
      <h2 id={`${operation.id}-title`}>{operation.title}</h2>
      <form onSubmit={onSubmit} noValidate aria-busy={pending || undefined}>
        <div id={statusId} tabIndex={-1}>
          {(problem || unresolved) && (
            <Banner
              tone={
                problem === "validation" || problem === "conflict" || problem === "insufficient"
                  ? "danger"
                  : "warning"
              }
              politeness="assertive"
            >
              {problem && <span>{problemText(problem, cooldown)} </span>}
              {unresolved && <span>{unresolvedText(unresolved, operation)} </span>}
              {unresolved && canRetry(unresolved) && (
                <Button
                  type="button"
                  variant="secondary"
                  disabled={pending || cooldown > 0}
                  onClick={() => retry(unresolved)}
                >
                  Retry
                </Button>
              )}
            </Banner>
          )}
          {success && <Banner tone="success">{success}</Banner>}
        </div>
        <Input
          id={amountId}
          label="Amount (PLAY)"
          inputMode="decimal"
          autoComplete="off"
          value={amount}
          disabled={pending}
          onChange={(event) => {
            setAmount(event.target.value);
            setAmountError(null);
            setProblem(null);
            setSuccess(null);
            keyRef.current = null;
          }}
          hint={AMOUNT_HINT}
          error={amountError ?? undefined}
        />
        <Button type="submit" loading={pending} disabled={cooldown > 0}>
          {pending ? "Processing..." : operation.submitLabel}
        </Button>
      </form>
      <Modal
        open={confirming !== null && unresolved !== null}
        onClose={() => setConfirming(null)}
        title={`Submit a new ${operation.noun.toLowerCase()}?`}
      >
        {confirming !== null && unresolved && (
          <p>
            Your earlier {operation.noun.toLowerCase()} of {formatPlay(unresolved.amount)} is still
            unconfirmed and may already have been applied. A new one of {formatPlay(confirming)} is
            separate, so both could apply. If the new one is applied or is also unconfirmed, you can
            no longer retry the earlier one.
          </p>
        )}
        <Button type="button" variant="secondary" onClick={() => setConfirming(null)}>
          Cancel
        </Button>{" "}
        <Button
          type="button"
          onClick={() => {
            setConfirming(null);
            if (confirming !== null) void send(confirming, true);
          }}
        >
          Submit new {operation.noun.toLowerCase()}
        </Button>
      </Modal>
    </section>
  );
}
