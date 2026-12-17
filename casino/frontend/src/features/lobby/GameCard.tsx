import { useId } from "react";
import { useNavigate } from "react-router-dom";
import { Button } from "../../components/Button";
import { safeReturnTo } from "../auth/returnTo";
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
 * A single lobby game card (ui-spec §5.1, §1A.7) with the auth-aware CTA:
 *
 * - `COMING_SOON` (all Phase 1 games): honest disabled `Coming Soon` button
 *   plus helper text, for guests and active players alike.
 * - `AVAILABLE` + guest: enabled `Play <name>` opens the Guest Auth modal
 *   (`onPlay`, ui-spec §2.1 / AC-SITE-2).
 * - `AVAILABLE` + active player: enabled primary `Play <name>` (ui-spec
 *   §5.1 Phase 2+ treatment; no launch target exists in Phase 1).
 */
export function GameCard({
  game,
  isGuest,
  onPlay,
}: {
  game: GameCatalogItem;
  isGuest: boolean;
  onPlay: (game: GameCatalogItem) => void;
}) {
  const hintId = `${useId().replace(/:/g, "")}-coming-soon-hint`;
  const navigate = useNavigate();
  const comingSoon = game.status === "COMING_SOON";
  const launchTarget = game.launchPath ? safeReturnTo(game.launchPath) : null;
  const canLaunch = !comingSoon && launchTarget !== null && launchTarget !== "/";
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
      ) : isGuest ? (
        <Button type="button" onClick={() => onPlay(game)}>
          Play {game.name}
        </Button>
      ) : (
        <Button
          type="button"
          onClick={() => {
            if (canLaunch) navigate(launchTarget);
          }}
        >
          Play {game.name}
        </Button>
      )}
    </article>
  );
}
