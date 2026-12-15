import { useId } from "react";
import { Button } from "../../components/Button";
import type { GameCatalogItem } from "./useLobbyGames";

const CATEGORY_LABELS = {
  CASINO_GAME: "Casino Game",
  VIRTUAL_SPORT: "Virtual Sport",
} as const;

const STATUS_LABELS = {
  COMING_SOON: "Coming Soon",
  AVAILABLE: "Available",
} as const;

/**
 * A single lobby game card (ui-spec §5.1, §1A.7).
 *
 * Phase 1 games are all `COMING_SOON`, so the call to action is an honest
 * disabled button with helper text. The guest "Play" modal (ui-spec §2.1)
 * and actual game launch land in a follow-up slice once the shared `Modal`
 * primitive exists; until then no card renders a dead or misleading action.
 */
export function GameCard({ game }: { game: GameCatalogItem }) {
  const hintId = `${useId().replace(/:/g, "")}-coming-soon-hint`;
  const comingSoon = game.status === "COMING_SOON";
  return (
    <article className="card lobby-card">
      <p className="lobby-card-eyebrow">{CATEGORY_LABELS[game.category]}</p>
      <h2>{game.name}</h2>
      <p className="lobby-card-status">
        <span
          className={`lobby-badge ${comingSoon ? "lobby-badge-warning" : "lobby-badge-success"}`}
        >
          {STATUS_LABELS[game.status]}
        </span>
      </p>
      <p className="lobby-card-description">{game.description}</p>
      {comingSoon ? (
        <>
          <Button type="button" variant="secondary" disabled aria-describedby={hintId}>
            Coming Soon
          </Button>
          <p id={hintId} className="hint">
            This game is not available yet.
          </p>
        </>
      ) : (
        <Button type="button">Play {game.name}</Button>
      )}
    </article>
  );
}
