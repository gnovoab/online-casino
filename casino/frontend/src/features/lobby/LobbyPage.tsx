import { useState } from "react";
import { useLocation } from "react-router-dom";
import { useAuth } from "../../auth/authContext";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { Skeleton } from "../../components/Skeleton";
import { CategoryFilter } from "./CategoryFilter";
import { GameCard } from "./GameCard";
import { GuestPlayModal } from "./GuestPlayModal";
import "./lobby.css";
import { useLobbyGames, type GameCatalogItem } from "./useLobbyGames";

const SKELETON_CARD_COUNT = 6;

export function LobbyPage() {
  const location = useLocation();
  const { session, loading: sessionLoading } = useAuth();
  // The session gates only the card CTA (guest Play -> auth modal, §2.1);
  // the public catalog fetch itself never reads the session (auth: false).
  // While the bootstrap refresh is pending the session is unknown, so the
  // card CTA must not be classified as guest yet (board #102).
  const isGuest = !session;
  const [playGame, setPlayGame] = useState<GameCatalogItem | null>(null);
  const signedOut = (location.state as { signedOut?: boolean } | null)?.signedOut;
  const { category, games, loading, failed, selectCategory, retry } = useLobbyGames();
  const countText =
    !failed && games !== null ? `${games.length} ${games.length === 1 ? "game" : "games"}` : "";

  return (
    <>
      <div className="lobby-hero">
        <h1 className="display-heading">Casino Lobby</h1>
        <p role="note" className="lobby-notice">
          For entertainment only — no real money. PLAY credits have no cash value.
        </p>
      </div>
      {signedOut && <Banner tone="info">You have been signed out.</Banner>}
      <CategoryFilter value={category} onChange={selectCategory} />
      <p aria-live="polite" className="lobby-count">
        {countText}
      </p>
      {failed ? (
        <Banner tone="warning" politeness="assertive">
          <span>We couldn’t load the game catalog right now. </span>
          <Button type="button" variant="secondary" loading={loading} onClick={retry}>
            Retry
          </Button>
        </Banner>
      ) : loading && games === null ? (
        <section aria-label="Loading games" aria-busy="true">
          <span className="sr-only">Loading games…</span>
          <div className="lobby-grid">
            {Array.from({ length: SKELETON_CARD_COUNT }, (_, index) => (
              <Skeleton key={index} decorative variant="card" />
            ))}
          </div>
        </section>
      ) : games === null ? null : games.length === 0 ? (
        <section className="card lobby-empty" aria-labelledby="lobby-empty-title">
          <h2 id="lobby-empty-title">No games match this category right now.</h2>
          <Button type="button" onClick={() => selectCategory("ALL")}>
            Show All Games
          </Button>
        </section>
      ) : (
        <section aria-label="Games" aria-busy={loading || undefined}>
          <ul className="lobby-grid">
            {games.map((game) => (
              <li key={game.gameId}>
                <GameCard
                  game={game}
                  isGuest={isGuest}
                  sessionLoading={sessionLoading && !session}
                  onPlay={setPlayGame}
                />
              </li>
            ))}
          </ul>
        </section>
      )}
      <GuestPlayModal game={playGame} onClose={() => setPlayGame(null)} />
    </>
  );
}
