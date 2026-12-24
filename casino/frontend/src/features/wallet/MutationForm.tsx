import { useEffect, useRef, useState, type FormEvent } from "react";
import {
  ApiError,
  createIdempotencyKey,
  depositFunds,
  withdrawFunds,
  type WalletTransactionResponse,
} from "../../api/client";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { Input } from "../../components/Input";
import { useErrorFocus } from "../auth/useErrorFocus";
import { AMOUNT_HINT, formatPlay, validateAmount } from "./wallet";

const SERVER_AMOUNT_ERROR =
  "Enter an amount between 1.00 and 10,000.00 PLAY with up to 2 decimal places.";

type Problem = "validation" | "conflict" | "insufficient" | "rateLimit" | "unavailable" | "generic";

const INSUFFICIENT_FUNDS_ERROR = "Insufficient play-money balance for this withdrawal.";

type Operation = {
  id: string;
  title: string;
  submitLabel: string;
  noun: string;
  send: (amount: number, idempotencyKey: string) => Promise<WalletTransactionResponse>;
  unavailableText: string;
};

const DEPOSIT: Operation = {
  id: "deposit",
  title: "Simulated Deposit",
  submitLabel: "Deposit Play-Money",
  noun: "Deposit",
  send: depositFunds,
  unavailableText: "We couldn’t complete your deposit right now. Please try again shortly.",
};

const WITHDRAWAL: Operation = {
  id: "withdraw",
  title: "Simulated Withdrawal",
  submitLabel: "Withdraw Play-Money",
  noun: "Withdrawal",
  send: withdrawFunds,
  // The request may or may not have reached the ledger: say so, never "failed".
  unavailableText:
    "We couldn’t confirm your withdrawal, so it may or may not have been applied. Retry is safe and will not withdraw twice. Changing the amount or reloading the page first starts a new withdrawal.",
};

/** ui-spec §5.4: only these responses end the request and release its Idempotency-Key. */
const KEY_RESET_STATUSES = new Set([400, 409, 422]);

function problemOf({ status, errorCode }: ApiError): Problem {
  if (status === 422 && errorCode === "INSUFFICIENT_FUNDS") return "insufficient";
  if (status === 400) return "validation";
  if (status === 409) return "conflict";
  if (status === 429) return "rateLimit";
  if (status === 0 || status >= 500) return "unavailable";
  return "generic";
}

function problemText(problem: Problem, cooldown: number, operation: Operation): string {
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
    case "unavailable":
      return operation.unavailableText;
    case "generic":
      return "Something went wrong. Please try again.";
  }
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
  const keyRef = useRef<string | null>(null);
  const inFlightRef = useRef(false);
  const { focusErrors } = useErrorFocus();

  useEffect(() => {
    if (cooldown <= 0) return;
    const timer = setTimeout(() => setCooldown((seconds) => seconds - 1), 1000);
    return () => clearTimeout(timer);
  }, [cooldown]);

  async function submit() {
    if (inFlightRef.current || cooldown > 0) return;
    setProblem(null);
    setSuccess(null);
    const parsed = validateAmount(amount);
    setAmountError(parsed.error);
    if (parsed.value === null) {
      focusErrors([amountId]);
      return;
    }
    inFlightRef.current = true;
    setPending(true);
    keyRef.current ??= createIdempotencyKey();
    try {
      const result = await operation.send(parsed.value, keyRef.current);
      keyRef.current = null;
      setAmount("");
      setSuccess(
        `${operation.noun} of ${formatPlay(result.amount)} applied. Balance is now ${formatPlay(result.balanceAfter)}.`,
      );
      onBalanceMayHaveChanged();
    } catch (error) {
      const apiError = error instanceof ApiError ? error : new ApiError(0, "NETWORK_ERROR");
      if (KEY_RESET_STATUSES.has(apiError.status)) keyRef.current = null;
      setProblem(problemOf(apiError));
      setCooldown(apiError.status === 429 ? (apiError.retryAfterSeconds ?? 0) : 0);
      if (problemOf(apiError) === "insufficient") {
        setAmountError(INSUFFICIENT_FUNDS_ERROR);
        focusErrors([amountId]);
      } else if (apiError.fieldErrors.some((field) => field.field === "amount")) {
        setAmountError(SERVER_AMOUNT_ERROR);
        focusErrors([amountId]);
      }
      // Re-read the server balance when the ledger may differ from what is on screen.
      if ([0, 409, 422].includes(apiError.status) || apiError.status >= 500) {
        onBalanceMayHaveChanged();
      }
    } finally {
      inFlightRef.current = false;
      setPending(false);
    }
  }

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    void submit();
  }

  return (
    <section className="card" aria-labelledby={`${operation.id}-title`}>
      <h2 id={`${operation.id}-title`}>{operation.title}</h2>
      <form onSubmit={onSubmit} noValidate aria-busy={pending || undefined}>
        {problem && (
          <Banner
            tone={
              problem === "validation" || problem === "conflict" || problem === "insufficient"
                ? "danger"
                : "warning"
            }
            politeness="assertive"
          >
            <span>{problemText(problem, cooldown, operation)}</span>
            {problem === "unavailable" && (
              <>
                {" "}
                <Button type="button" variant="secondary" onClick={() => void submit()}>
                  Retry
                </Button>
              </>
            )}
          </Banner>
        )}
        {success && <Banner tone="success">{success}</Banner>}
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
    </section>
  );
}
