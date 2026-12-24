import {
  useCallback,
  useEffect,
  useRef,
  useState,
  useSyncExternalStore,
  type RefObject,
} from "react";
import { Link, useParams } from "react-router-dom";
import { ApiError, apiRequest, type WalletResponse } from "../../api/client";
import { getSlotConfig } from "../../api/slots";
import { useAuth } from "../../auth/authContext";
import { getAuthGeneration, subscribeSession } from "../../auth/sessionStore";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { Skeleton } from "../../components/Skeleton";
import { formatPlay } from "./formatPlay";
import { SlotCabinet } from "./SlotCabinet";
import "./slots.css";
import { useSlotRequest } from "./useSlotRequest";

/** Authoritative balance, read from `casino` directly, never through slot-engine. */
async function getBalance(signal: AbortSignal): Promise<string> {
  const wallet = await apiRequest<WalletResponse>("GET", "/v1/wallets/me", { signal });
  if (!Number.isFinite(wallet.balance) || wallet.currency !== "PLAY")
    throw new Error("Malformed wallet response");
  return formatPlay(wallet.balance);
}

/** The `gameId` path pattern of `casino-games/slot-engine/openapi.yaml`. */
const GAME_ID = /^[a-z0-9][a-z0-9-]{0,63}$/;

const rateLimitText = (seconds: number) =>
  `Too many requests. Please wait ${seconds} ${seconds === 1 ? "second" : "seconds"} before trying again.`;

/** Announces the wait once; the ticking number stays outside the live region. */
function RateLimitNotice({ seconds }: { seconds: number }) {
  const [initial] = useState(seconds);
  return (
    <>
      <p className="sr-only" role="alert">
        {rateLimitText(initial)}
      </p>
      <div className="banner banner-warning">{rateLimitText(seconds)}</div>
    </>
  );
}

function BackToLobby({ variant = "secondary" }: { variant?: "primary" | "secondary" }) {
  return (
    <p>
      <Link className={`btn btn-${variant} slot-link`} to="/">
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

/** Retries, then moves focus to the game heading once the retry succeeds. */
function useRetryThenFocus(
  { data, loading, retry }: { data: unknown; loading: boolean; retry: () => void },
  target: RefObject<HTMLHeadingElement | null>,
) {
  const pending = useRef(false);
  useEffect(() => {
    if (!pending.current || loading) return;
    pending.current = false; // also when the retry failed
    if (data !== null) target.current?.focus();
  }, [data, loading, target]);
  return useCallback(() => {
    pending.current = true;
    retry();
  }, [retry]);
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
      {cooldown > 0 ? (
        <RateLimitNotice seconds={cooldown} />
      ) : (
        <Banner tone="warning" politeness="assertive">
          We couldn’t load Classic 3-Reel right now. Please try again.
        </Banner>
      )}
      <Button type="button" loading={loading} disabled={cooldown > 0} onClick={retry}>
        Retry
      </Button>
      <BackToLobby />
    </section>
  );
}

function SlotGame({ gameId }: { gameId: string }) {
  const config = useSlotRequest(
    useCallback((signal: AbortSignal) => getSlotConfig(gameId, signal), [gameId]),
    true,
  );
  const balance = useSlotRequest(getBalance);
  const titleRef = useRef<HTMLHeadingElement>(null);
  const retryConfig = useRetryThenFocus(config, titleRef);
  const retryBalance = useRetryThenFocus(balance, titleRef);
  /** Numbers the player's balance retries; 0 once the game reads the wallet itself. */
  const [walletRetry, setWalletRetry] = useState(0);
  const walletRetries = useRef(0);
  const { retry: rereadBalance } = balance;
  /** A read the game asks for is not announced: the outcome announcement covers it. */
  const refetchBalance = useCallback(() => {
    setWalletRetry(0);
    rereadBalance();
  }, [rereadBalance]);
  const [missing, setMissing] = useState(false);
  const onNotFound = useCallback(() => setMissing(true), []);

  if (missing || (config.error instanceof ApiError && config.error.errorCode === "GAME_NOT_FOUND"))
    return <GameNotFound />;
  if (config.error && !config.data) return <LoadError {...config} retry={retryConfig} />;
  if (!config.data)
    return (
      <>
        <Skeleton label="Loading Classic 3-Reel…" variant="card" />
        <BackToLobby />
      </>
    );

  return (
    <section className="card card-narrow" aria-labelledby="slot-title">
      <h1 id="slot-title" ref={titleRef} tabIndex={-1}>
        {config.data.displayName}
      </h1>
      <p>For-Fun Play-Money (PLAY Credits) Only — No Real Money</p>
      <SlotCabinet
        config={config.data}
        walletBalance={balance.data}
        walletLoading={balance.loading}
        walletRetry={walletRetry}
        refetchBalance={refetchBalance}
        refetchConfig={config.retry}
        onNotFound={onNotFound}
      />
      {Boolean(balance.error) && (
        <>
          {balance.cooldown > 0 ? (
            <RateLimitNotice seconds={balance.cooldown} />
          ) : (
            <Banner tone="warning">Balance couldn’t be loaded right now.</Banner>
          )}
          <Button
            type="button"
            variant="secondary"
            loading={balance.loading}
            disabled={balance.cooldown > 0}
            onClick={() => {
              setWalletRetry(++walletRetries.current);
              retryBalance();
            }}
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
  const { session } = useAuth();
  const authGeneration = useSyncExternalStore(subscribeSession, getAuthGeneration);
  if (!GAME_ID.test(gameId)) return <GameNotFound />;
  // Session cleared mid-flight (401 refresh failure / 403 exclusion): the guard redirects.
  if (!session) return null;
  // Keyed so that no state survives into another game or another sign-in.
  return <SlotGame key={`${gameId}:${authGeneration}`} gameId={gameId} />;
}
