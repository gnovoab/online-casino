import { useEffect, useState, type FormEvent } from "react";
import {
  ApiError,
  EXCLUDED_CODES,
  listMyTransactions,
  type TransactionPageResponse,
  type TransactionQuery,
  type TransactionType,
} from "../../api/client";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { Input } from "../../components/Input";
import { Select } from "../../components/Select";
import { Skeleton } from "../../components/Skeleton";
import { formatPlay, formatUtcTime } from "./wallet";
import "./walletHistory.css";

// The API returns magnitudes; the ledger direction follows from the type.
const SIGN: Record<TransactionType, "+" | "−"> = {
  DEPOSIT: "+",
  WITHDRAWAL: "−",
  WAGER: "−",
  PAYOUT: "+",
  REFUND: "+",
};
const TYPE_OPTIONS = [
  { value: "", label: "All" },
  ...Object.keys(SIGN).map((type) => ({ value: type, label: type })),
];
const NO_FILTERS: TransactionQuery = { type: "", from: "", to: "", page: 0 };
const RANGE_ERROR = "Start date must be on or before end date.";

interface Result {
  query: TransactionQuery | null;
  data: TransactionPageResponse | null;
  error: "load" | "range" | null;
}

export function TransactionHistory() {
  const [draft, setDraft] = useState(NO_FILTERS);
  // Every request is a new object, so re-applying the same filters or retrying refetches.
  const [query, setQuery] = useState(NO_FILTERS);
  const [result, setResult] = useState<Result>({ query: null, data: null, error: null });
  const [invalidRange, setInvalidRange] = useState(false);
  const loading = result.query !== query;
  const data = result.data;
  const failed = !loading && result.error === "load";
  const rangeError = invalidRange || (!loading && result.error === "range");
  const filtered = Boolean(query.type || query.from || query.to);

  useEffect(() => {
    let cancelled = false;
    listMyTransactions(query)
      .then((res) => {
        if (cancelled) return;
        if (!Array.isArray(res?.items)) throw new Error("Malformed transaction page");
        setResult({ query, data: res, error: null });
      })
      .catch((error) => {
        if (cancelled) return;
        const code = error instanceof ApiError ? error.errorCode : "";
        // Exclusion ends the session in the api client.
        if (EXCLUDED_CODES.has(code)) return;
        const kind = code === "INVALID_DATE_RANGE" ? "range" : "load";
        setResult({ query, data: null, error: kind });
      });
    return () => {
      cancelled = true;
    };
  }, [query]);

  useEffect(() => {
    // A new movement is newest, so go back to the first page to show it.
    const refetch = () => setQuery((current) => ({ ...current, page: 0 }));
    window.addEventListener("casino:balance-changed", refetch);
    return () => window.removeEventListener("casino:balance-changed", refetch);
  }, []);

  function edit(patch: Partial<TransactionQuery>) {
    setDraft((current) => ({ ...current, ...patch }));
    setInvalidRange(false);
  }

  function apply(event: FormEvent) {
    event.preventDefault();
    const { type, from, to } = draft;
    if (from && to && from > to) {
      setInvalidRange(true);
      return;
    }
    // Inputs are labelled UTC and have minute precision; both ends are inclusive.
    setQuery({ type, from: from && `${from}:00Z`, to: to && `${to}:59.999Z`, page: 0 });
  }

  function clear() {
    setDraft(NO_FILTERS);
    setInvalidRange(false);
    setQuery({ ...NO_FILTERS });
  }

  const rangeProps = {
    type: "datetime-local",
    "aria-invalid": rangeError || undefined,
    "aria-describedby": rangeError ? "wallet-filter-error" : undefined,
  };

  return (
    <section className="card" aria-labelledby="wallet-history-title">
      <h2 id="wallet-history-title">Transaction History</h2>
      <form aria-label="Transaction history filters" onSubmit={apply} noValidate>
        <Select
          id="transaction-type"
          label="Type"
          options={TYPE_OPTIONS}
          value={draft.type}
          onChange={(event) => edit({ type: event.target.value as TransactionQuery["type"] })}
        />
        <Input
          id="transaction-from"
          label="From (UTC)"
          value={draft.from}
          onChange={(event) => edit({ from: event.target.value })}
          {...rangeProps}
        />
        <Input
          id="transaction-to"
          label="To (UTC)"
          value={draft.to}
          onChange={(event) => edit({ to: event.target.value })}
          {...rangeProps}
        />
        {rangeError && (
          <p id="wallet-filter-error" className="field-error" role="alert">
            {RANGE_ERROR}
          </p>
        )}
        <div className="wallet-history-actions">
          <Button type="submit">Apply Filters</Button>
          <Button type="button" variant="secondary" onClick={clear}>
            Clear Filters
          </Button>
        </div>
      </form>
      {loading && (
        <section aria-label="Loading transaction history" aria-busy="true">
          <span className="sr-only">Loading transaction history…</span>
          <Skeleton decorative variant="card" />
        </section>
      )}
      {failed && (
        <Banner tone="warning" politeness="assertive">
          <span>We couldn’t load your transaction history right now. </span>
          <Button type="button" variant="secondary" onClick={() => setQuery({ ...query })}>
            Retry
          </Button>
        </Banner>
      )}
      {!loading && data?.totalItems === 0 && (
        <>
          <p>
            {filtered
              ? "No transactions match your filters."
              : "No transactions yet. Make a simulated play-money deposit to get started."}
          </p>
          <Button
            type="button"
            onClick={filtered ? clear : () => document.getElementById("deposit-amount")?.focus()}
          >
            {filtered ? "Clear Filters" : "Make a Deposit"}
          </Button>
        </>
      )}
      {!loading && data && data.items.length > 0 && (
        <table className="wallet-history-table">
          <caption className="sr-only">Transaction history</caption>
          <thead>
            <tr>
              <th scope="col">Date (UTC)</th>
              <th scope="col">Type</th>
              <th scope="col">Amount</th>
              <th scope="col">Balance After</th>
            </tr>
          </thead>
          <tbody>
            {data.items.map((entry) => (
              <tr key={entry.transactionId}>
                <td data-label="Date (UTC)">
                  <time dateTime={entry.createdAt}>{formatUtcTime(entry.createdAt)}</time>
                </td>
                <td data-label="Type">
                  <span className="badge">{entry.type}</span>
                </td>
                <td data-label="Amount">
                  {SIGN[entry.type]}
                  {formatPlay(entry.amount)}
                </td>
                <td data-label="Balance After">{formatPlay(entry.balanceAfter)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {data && data.totalItems > 0 && (
        <nav className="wallet-history-actions" aria-label="Transaction history pagination">
          <Button
            type="button"
            variant="secondary"
            disabled={data.page <= 0}
            onClick={() => setQuery({ ...query, page: data.page - 1 })}
          >
            Previous
          </Button>
          <p className="hint" aria-live="polite">
            Page {data.page + 1} of {data.totalPages} ({data.totalItems} total)
          </p>
          <Button
            type="button"
            variant="secondary"
            disabled={data.page >= data.totalPages - 1}
            onClick={() => setQuery({ ...query, page: data.page + 1 })}
          >
            Next
          </Button>
        </nav>
      )}
    </section>
  );
}
