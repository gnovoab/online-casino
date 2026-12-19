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
import { AMOUNT_HINT, formatPlay, validateAmount } from "./walletForm";

type MutationKind = "deposit" | "withdraw";
type FormProblem =
  | { kind: "validation" }
  | { kind: "conflict" }
  | { kind: "insufficient" }
  | { kind: "rateLimit" }
  | { kind: "unavailable" }
  | { kind: "generic" };

const COPY = {
  deposit: { title: "Simulated Deposit", submitLabel: "Deposit Play-Money", noun: "deposit" },
  withdraw: {
    title: "Simulated Withdrawal",
    submitLabel: "Withdraw Play-Money",
    noun: "withdrawal",
  },
} as const;

interface MappedError {
  problem: FormProblem;
  amountError?: string;
  cooldown?: number;
  keepKey: boolean;
}

function mapError(err: ApiError): MappedError {
  if (err.status === 400) {
    const amountField = err.fieldErrors.some((field) => field.field === "amount");
    return {
      problem: { kind: "validation" },
      ...(amountField
        ? {
            amountError:
              "Enter an amount between 1.00 and 10,000.00 PLAY with up to 2 decimal places.",
          }
        : {}),
      keepKey: false,
    };
  }
  if (err.status === 409) return { problem: { kind: "conflict" }, keepKey: false };
  if (err.status === 422) {
    if (err.errorCode === "INSUFFICIENT_FUNDS")
      return {
        problem: { kind: "insufficient" },
        amountError: "Insufficient play-money balance for this withdrawal.",
        keepKey: false,
      };
    return { problem: { kind: "generic" }, keepKey: false };
  }
  if (err.status === 429)
    return {
      problem: { kind: "rateLimit" },
      cooldown: err.retryAfterSeconds ?? 0,
      keepKey: true,
    };
  if (err.status === 0 || err.status >= 500)
    return { problem: { kind: "unavailable" }, keepKey: true };
  return { problem: { kind: "generic" }, keepKey: false };
}

function describeProblem(
  problem: FormProblem,
  cooldown: number,
  noun: string,
): { tone: "danger" | "warning"; text: string; retryable: boolean } {
  switch (problem.kind) {
    case "validation":
      return {
        tone: "danger",
        text: "Please correct the highlighted fields and try again.",
        retryable: false,
      };
    case "conflict":
      return {
        tone: "danger",
        text: "This request conflicted with an earlier transaction key. Please review your recent transactions before submitting a new request.",
        retryable: false,
      };
    case "insufficient":
      return {
        tone: "danger",
        text: "Insufficient play-money balance for this withdrawal.",
        retryable: false,
      };
    case "rateLimit":
      return {
        tone: "warning",
        text:
          cooldown > 0
            ? `Too many requests. Please wait ${cooldown} ${cooldown === 1 ? "second" : "seconds"} before trying again.`
            : "Too many requests. Please wait a moment before trying again.",
        retryable: false,
      };
    case "unavailable":
      return {
        tone: "warning",
        text: `We couldn’t complete your ${noun} right now. Please try again shortly.`,
        retryable: true,
      };
    case "generic":
      return { tone: "warning", text: "Something went wrong. Please try again.", retryable: false };
  }
}

export function WalletMutationForm({
  kind,
  onApplied,
}: {
  kind: MutationKind;
  onApplied: (result: WalletTransactionResponse) => void;
}) {
  const copy = COPY[kind];
  const amountId = `${kind}-amount`;
  const [amount, setAmount] = useState("");
  const [amountError, setAmountError] = useState<string | null>(null);
  const [problem, setProblem] = useState<FormProblem | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const [cooldown, setCooldown] = useState(0);
  const pendingKeyRef = useRef<string | null>(null);
  const inFlightRef = useRef(false);
  const { focusErrors } = useErrorFocus();

  useEffect(() => {
    if (cooldown <= 0) return;
    const timer = setTimeout(() => setCooldown((seconds) => seconds - 1), 1000);
    return () => clearTimeout(timer);
  }, [cooldown]);

  async function submit() {
    if (inFlightRef.current || pending || cooldown > 0) return;
    const parsed = validateAmount(amount);
    if (parsed.error !== null || parsed.value === null) {
      setAmountError(parsed.error);
      setProblem(null);
      setSuccess(null);
      focusErrors([amountId]);
      return;
    }
    setAmountError(null);
    setProblem(null);
    setSuccess(null);
    inFlightRef.current = true;
    setPending(true);
    const idempotencyKey = pendingKeyRef.current ?? createIdempotencyKey();
    pendingKeyRef.current = idempotencyKey;
    try {
      const result =
        kind === "deposit"
          ? await depositFunds(parsed.value, idempotencyKey)
          : await withdrawFunds(parsed.value, idempotencyKey);
      pendingKeyRef.current = null;
      setAmount("");
      setSuccess(
        `${kind === "deposit" ? "Deposit" : "Withdrawal"} of ${formatPlay(result.amount)} applied. Balance is now ${formatPlay(result.balanceAfter)}.`,
      );
      onApplied(result);
    } catch (error) {
      const apiError = error instanceof ApiError ? error : new ApiError(0, "NETWORK_ERROR");
      if (apiError.status === 403) return;
      const mapped = mapError(apiError);
      if (!mapped.keepKey) pendingKeyRef.current = null;
      setProblem(mapped.problem);
      if (mapped.amountError) {
        setAmountError(mapped.amountError);
        focusErrors([amountId]);
      }
      if (mapped.cooldown) setCooldown(mapped.cooldown);
    } finally {
      inFlightRef.current = false;
      setPending(false);
    }
  }

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    void submit();
  }

  const view = problem ? describeProblem(problem, cooldown, copy.noun) : null;

  return (
    <section className="card wallet-form-card" aria-labelledby={`${kind}-title`}>
      <h2 id={`${kind}-title`}>{copy.title}</h2>
      <form className="wallet-form" onSubmit={onSubmit} noValidate aria-busy={pending || undefined}>
        {view && (
          <Banner tone={view.tone} politeness="assertive">
            <span>{view.text}</span>
            {view.retryable && (
              <>
                {" "}
                <Button
                  type="button"
                  variant="secondary"
                  loading={pending}
                  onClick={() => void submit()}
                >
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
            pendingKeyRef.current = null;
          }}
          hint={AMOUNT_HINT}
          error={amountError ?? undefined}
        />
        <Button type="submit" loading={pending} disabled={cooldown > 0}>
          {pending ? "Processing..." : copy.submitLabel}
        </Button>
      </form>
    </section>
  );
}
