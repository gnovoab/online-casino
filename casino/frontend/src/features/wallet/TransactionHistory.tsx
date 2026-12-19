import { useEffect, useState, type FormEvent } from "react";
import { ApiError, listMyTransactions, type TransactionPageResponse } from "../../api/client";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { Input } from "../../components/Input";
import { Select } from "../../components/Select";
import { Skeleton } from "../../components/Skeleton";
import {
  PAGE_SIZE,
  TRANSACTION_BADGE,
  datetimeLocalToUtcIso,
  formatPlay,
  formatUtcTime,
  isTransactionPage,
} from "./wallet";

type FilterType = "" | "DEPOSIT" | "WITHDRAWAL";

interface DraftFilters {
  type: FilterType;
  from: string;
  to: string;
}

interface AppliedFilters {
  type: FilterType;
  from?: string;
  to?: string;
}

const TYPE_OPTIONS = [
  { value: "", label: "All" },
  { value: "DEPOSIT", label: "DEPOSIT" },
  { value: "WITHDRAWAL", label: "WITHDRAWAL" },
] as const;

function validateDraft(draft: DraftFilters): { from?: string; to?: string; error?: string } {
  let from: string | undefined;
  let to: string | undefined;
  if (draft.from) {
    const iso = datetimeLocalToUtcIso(draft.from);
    if (!iso) return { error: "Enter a valid From date and time." };
    from = iso;
  }
  if (draft.to) {
    const iso = datetimeLocalToUtcIso(draft.to);
    if (!iso) return { error: "Enter a valid To date and time." };
    to = iso;
  }
  if (from && to && from > to) return { error: "Start date must be on or before end date." };
  return { from, to };
}

export function TransactionHistory({ reloadKey }: { reloadKey: number }) {
  const [draft, setDraft] = useState<DraftFilters>({ type: "", from: "", to: "" });
  const [applied, setApplied] = useState<AppliedFilters>({ type: "" });
  const [page, setPage] = useState(0);
  const [applyNonce, setApplyNonce] = useState(0);
  const [attempt, setAttempt] = useState(0);
  const [filterError, setFilterError] = useState<string | null>(null);
  const [focusRequest, setFocusRequest] = useState(0);
  const [state, setState] = useState<{
    key: string;
    data: TransactionPageResponse | null;
    failed: boolean;
  }>({ key: "", data: null, failed: false });

  const requestKey = `${reloadKey}:${applyNonce}:${attempt}:${page}:${applied.type}:${applied.from ?? ""}:${applied.to ?? ""}`;
  const loading = state.key !== requestKey;
  const data = state.data;
  const failed = state.failed;

  useEffect(() => {
    if (focusRequest > 0) document.getElementById("wallet-filter-error")?.focus();
  }, [focusRequest]);

  useEffect(() => {
    let cancelled = false;
    listMyTransactions({
      ...(applied.type ? { type: applied.type } : {}),
      ...(applied.from ? { from: applied.from } : {}),
      ...(applied.to ? { to: applied.to } : {}),
      page,
      pageSize: PAGE_SIZE,
    })
      .then((res) => {
        if (cancelled) return;
        if (!isTransactionPage(res)) throw new Error("Malformed transaction page");
        setState({ key: requestKey, data: res, failed: false });
      })
      .catch((error) => {
        if (cancelled) return;
        const apiError = error instanceof ApiError ? error : new ApiError(0, "NETWORK_ERROR");
        if (apiError.status === 403) return;
        if (apiError.status === 400 && apiError.errorCode === "INVALID_DATE_RANGE") {
          setFilterError("Start date must be on or before end date.");
          setFocusRequest((n) => n + 1);
          setState({ key: requestKey, data: null, failed: false });
          return;
        }
        setState((previous) => ({ key: requestKey, data: previous.data, failed: true }));
      });
    return () => {
      cancelled = true;
    };
  }, [requestKey, applied, page, attempt, reloadKey]);

  function applyFilters(event: FormEvent) {
    event.preventDefault();
    const result = validateDraft(draft);
    if (result.error) {
      setFilterError(result.error);
      setFocusRequest((n) => n + 1);
      return;
    }
    setFilterError(null);
    setState((previous) => ({ ...previous, failed: false }));
    setApplyNonce((n) => n + 1);
    setPage(0);
    setApplied({ type: draft.type, from: result.from, to: result.to });
  }

  function clearFilters() {
    setDraft({ type: "", from: "", to: "" });
    setApplied({ type: "" });
    setFilterError(null);
    setState((previous) => ({ ...previous, failed: false }));
    setApplyNonce((n) => n + 1);
    setPage(0);
  }

  const hasActiveFilter = Boolean(applied.type || applied.from || applied.to);

  return (
    <section
      className="card"
      aria-labelledby="wallet-history-title"
      aria-busy={loading || undefined}
    >
      <h2 id="wallet-history-title">Transaction History</h2>
      <form
        className="wallet-filters"
        onSubmit={applyFilters}
        noValidate
        aria-label="Transaction history filters"
      >
        <Select
          id="transaction-type"
          label="Type"
          options={TYPE_OPTIONS}
          value={draft.type}
          onChange={(event) => {
            setDraft((current) => ({ ...current, type: event.target.value as FilterType }));
            setFilterError(null);
          }}
        />
        <Input
          id="transaction-from"
          label="From (UTC)"
          type="datetime-local"
          value={draft.from}
          aria-invalid={filterError ? true : undefined}
          aria-describedby={filterError ? "wallet-filter-error" : undefined}
          onChange={(event) => {
            setDraft((current) => ({ ...current, from: event.target.value }));
            setFilterError(null);
          }}
        />
        <Input
          id="transaction-to"
          label="To (UTC)"
          type="datetime-local"
          value={draft.to}
          aria-invalid={filterError ? true : undefined}
          aria-describedby={filterError ? "wallet-filter-error" : undefined}
          onChange={(event) => {
            setDraft((current) => ({ ...current, to: event.target.value }));
            setFilterError(null);
          }}
        />
        <div className="wallet-filter-actions">
          <Button type="submit">Apply Filters</Button>
          <Button type="button" variant="secondary" onClick={clearFilters}>
            Clear Filters
          </Button>
        </div>
      </form>
      {filterError && (
        <p id="wallet-filter-error" role="alert" className="field-error" tabIndex={-1}>
          {filterError}
        </p>
      )}
      {failed ? (
        <Banner tone="warning" politeness="assertive">
          <span>We couldn’t load your transaction history right now. </span>
          <Button
            type="button"
            variant="secondary"
            loading={loading}
            onClick={() => setAttempt((n) => n + 1)}
          >
            Retry
          </Button>
        </Banner>
      ) : loading ? (
        <section
          className="wallet-history-loading"
          aria-label="Loading transaction history"
          aria-busy="true"
        >
          <span className="sr-only">Loading transaction history…</span>
          <Skeleton decorative variant="card" />
        </section>
      ) : data ? (
        data.items.length === 0 ? (
          <section className="wallet-empty" aria-labelledby="wallet-empty-title">
            {hasActiveFilter ? (
              <>
                <h3 id="wallet-empty-title">No transactions match your filters.</h3>
                <Button type="button" onClick={clearFilters}>
                  Clear Filters
                </Button>
              </>
            ) : (
              <>
                <h3 id="wallet-empty-title">
                  No transactions yet. Make a simulated play-money deposit to get started.
                </h3>
                <Button
                  type="button"
                  onClick={() => document.getElementById("deposit-amount")?.focus()}
                >
                  Make a Deposit
                </Button>
              </>
            )}
          </section>
        ) : (
          <>
            <div className="wallet-table-region">
              <table className="wallet-table">
                <caption className="sr-only">Transaction history</caption>
                <thead>
                  <tr>
                    <th scope="col">Date (UTC)</th>
                    <th scope="col">Type</th>
                    <th scope="col" className="wallet-numeric">
                      Amount
                    </th>
                    <th scope="col" className="wallet-numeric">
                      Balance After
                    </th>
                  </tr>
                </thead>
                <tbody>
                  {data.items.map((transaction) => (
                    <tr key={transaction.transactionId}>
                      <td>
                        <span className="wallet-cell-label">Date (UTC)</span>
                        <time dateTime={transaction.createdAt}>
                          {formatUtcTime(transaction.createdAt)}
                        </time>
                      </td>
                      <td>
                        <span className="wallet-cell-label">Type</span>
                        <span className={TRANSACTION_BADGE[transaction.type]}>
                          {transaction.type}
                        </span>
                      </td>
                      <td className="wallet-numeric">
                        <span className="wallet-cell-label">Amount</span>
                        {formatPlay(transaction.amount)}
                      </td>
                      <td className="wallet-numeric">
                        <span className="wallet-cell-label">Balance After</span>
                        {formatPlay(transaction.balanceAfter)}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <nav className="wallet-pagination" aria-label="Transaction history pagination">
              <Button
                type="button"
                variant="secondary"
                disabled={data.page <= 0}
                onClick={() => setPage(Math.max(data.page - 1, 0))}
              >
                Previous
              </Button>
              <p aria-live="polite">
                Page {data.page + 1} of {Math.max(data.totalPages, 1)} ({data.totalItems} total)
              </p>
              <Button
                type="button"
                variant="secondary"
                disabled={data.page >= data.totalPages - 1}
                onClick={() => setPage(data.page + 1)}
              >
                Next
              </Button>
            </nav>
          </>
        )
      ) : null}
    </section>
  );
}
