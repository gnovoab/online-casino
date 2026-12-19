import { useId } from "react";
import { useNavigate } from "react-router-dom";
import { Button } from "../../components/Button";
import { safeSlotLaunchPath } from "./launchPath";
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
 * - `COMING_SOON` items (all Phase 1 games) and items whose `launchPath` is
 *   missing, unsafe, or outside the `/games/slots/<gameId>` allowlist
 *   (slot-engine ui-spec §2.1): honest disabled `Coming Soon` button plus
 *   helper text, for guests and active players alike.
 * - `AVAILABLE` + session bootstrap still loading: disabled `Play <name>`
 *   until the silent refresh resolves so a returning player is never treated
 *   as a guest (board #102).
 * - `AVAILABLE` + guest: enabled `Play <name>` opens the Guest Auth modal
 *   (`onPlay`, ui-spec §2.1 / AC-SITE-2).
 * - `AVAILABLE` + active player: enabled primary `Play <name>` navigates to
 *   the validated slot `launchPath`.
 */
export function GameCard({
  game,
  isGuest,
  sessionLoading = false,
  onPlay,
}: {
  game: GameCatalogItem;
  isGuest: boolean;
  sessionLoading?: boolean;
  onPlay: (game: GameCatalogItem) => void;
}) {
  const hintId = `${useId().replace(/:/g, "")}-coming-soon-hint`;
  const navigate = useNavigate();
  const launchTarget = safeSlotLaunchPath(game.launchPath);
  // `COMING_SOON` items and items without a safe allowed slot launch path are
  // unavailable (slot-engine ui-spec §2.1).
  const unavailable = game.status === "COMING_SOON" || launchTarget === null;
  return (
    <article className="card lobby-card">
      <p className="lobby-card-eyebrow">{CATEGORY_LABELS[game.category]}</p>
      <h2>{game.name}</h2>
      <p className="lobby-card-status">
        <span
          className={`lobby-badge ${unavailable ? "lobby-badge-warning" : "lobby-badge-success"}`}
        >
          {STATUS_LABELS[unavailable ? "COMING_SOON" : game.status]}
        </span>
      </p>
      <p className="lobby-card-description">{game.description}</p>
      {unavailable ? (
        <>
          <Button type="button" variant="secondary" disabled aria-describedby={hintId}>
            Coming Soon
          </Button>
          <p id={hintId} className="hint">
            This game is not available yet.
          </p>
        </>
      ) : sessionLoading ? (
        <Button type="button" disabled>
          Play {game.name}
        </Button>
      ) : isGuest ? (
        <Button type="button" onClick={() => onPlay(game)}>
          Play {game.name}
        </Button>
      ) : (
        <Button
          type="button"
          onClick={() => {
            navigate(launchTarget);
          }}
        >
          Play {game.name}
        </Button>
      )}
    </article>
  );
}
