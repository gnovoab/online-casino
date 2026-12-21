import { useCallback, useEffect, useRef } from "react";
import { Link, useParams } from "react-router-dom";
import { ApiError, apiRequest, type WalletResponse } from "../../api/client";
import { getSlotConfig } from "../../api/slots";
import { useAuth } from "../../auth/authContext";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { Skeleton } from "../../components/Skeleton";
import { useSlotRequest } from "./useSlotRequest";

const BALANCE_FORMATTER = new Intl.NumberFormat("en-GB", {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});

/** Authoritative balance, read from `casino` directly, never through slot-engine. */
async function getBalance(): Promise<string> {
  const wallet = await apiRequest<WalletResponse>("GET", "/v1/wallets/me");
  if (!Number.isFinite(wallet.balance) || wallet.currency !== "PLAY")
    throw new Error("Malformed wallet response");
  return `${BALANCE_FORMATTER.format(wallet.balance)} ${wallet.currency}`;
}

const rateLimitText = (seconds: number) =>
  `Too many requests. Please wait ${seconds} seconds before trying again.`;

function BackToLobby({ variant = "secondary" }: { variant?: "primary" | "secondary" }) {
  return (
    <p>
      <Link className={`btn btn-${variant}`} to="/">
        Back to Lobby
      </Link>
    </p>
  );
}

/** Moves focus to a blocking state's heading when it appears. */
function useFocusOnMount() {
  const ref = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    ref.current?.focus();
  }, []);
  return ref;
}

function GameNotFound() {
  const headingRef = useFocusOnMount();
  return (
    <section className="card card-narrow" aria-labelledby="slot-title">
      <h1 id="slot-title" ref={headingRef} tabIndex={-1}>
        Game Not Found
      </h1>
      <p>We couldn’t find that game. Check the Lobby for available games.</p>
      <p className="sr-only" role="alert">
        Game not found. Return to the Lobby to choose an available game.
      </p>
      <BackToLobby variant="primary" />
    </section>
  );
}

type RetryProps = { loading: boolean; cooldown: number; retry: () => void };

function LoadError({ loading, cooldown, retry }: RetryProps) {
  const headingRef = useFocusOnMount();
  return (
    <section className="card card-narrow" aria-labelledby="slot-title" aria-busy={loading}>
      <h1 id="slot-title" ref={headingRef} tabIndex={-1}>
        Couldn’t load this game
      </h1>
      <Banner tone="warning" politeness="assertive">
        {cooldown > 0
          ? rateLimitText(cooldown)
          : "We couldn’t load Classic 3-Reel right now. Please try again."}
      </Banner>
      <Button type="button" loading={loading} disabled={cooldown > 0} onClick={retry}>
        Retry
      </Button>
      <BackToLobby />
    </section>
  );
}

function SlotGame({ gameId }: { gameId: string }) {
  const { session } = useAuth();
  const config = useSlotRequest(useCallback(() => getSlotConfig(gameId), [gameId]));
  const balance = useSlotRequest(getBalance);

  // Session cleared mid-flight (401 refresh failure / 403 exclusion): the guard redirects.
  if (!session) return null;

  if (config.error instanceof ApiError && config.error.errorCode === "GAME_NOT_FOUND")
    return <GameNotFound />;
  if (config.error) return <LoadError {...config} />;
  if (!config.data)
    return (
      <>
        <Skeleton label="Loading Classic 3-Reel…" variant="card" />
        <BackToLobby />
      </>
    );

  return (
    <section className="card card-narrow" aria-labelledby="slot-title">
      <h1 id="slot-title">{config.data.displayName}</h1>
      <p>For-Fun Play-Money (PLAY Credits) Only — No Real Money</p>
      <dl className="profile-details">
        <dt>Balance</dt>
        <dd aria-live="polite">{balance.data ?? "— PLAY"}</dd>
      </dl>
      {Boolean(balance.error) && (
        <>
          <Banner tone="warning">
            {balance.cooldown > 0
              ? rateLimitText(balance.cooldown)
              : "Balance couldn’t be loaded right now."}
          </Banner>
          <Button
            type="button"
            variant="secondary"
            loading={balance.loading}
            disabled={balance.cooldown > 0}
            onClick={balance.retry}
          >
            Retry
          </Button>
        </>
      )}
      <BackToLobby />
    </section>
  );
}

export function SlotGamePage() {
  const { gameId = "" } = useParams();
  // Keyed so that no state from one game survives into another.
  return <SlotGame key={gameId} gameId={gameId} />;
}
