import { useRef } from "react";
import { Link } from "react-router-dom";
import { Button } from "../../components/Button";
import { Modal } from "../../components/Modal";
import { safeReturnTo } from "../auth/returnTo";
import type { GameCatalogItem } from "./useLobbyGames";

const DEFAULT_LOGIN_PATH = "/login?returnTo=%2F";
const REGISTER_PATH = "/register";

/**
 * Guest "Play" auth modal (ui-spec §2.1, AC-SITE-2): clicking an AVAILABLE
 * game's Play button as a guest explains that an ACTIVE 18+ account is
 * required and offers Log In (returning to the lobby) or Create Account.
 * The shared `Modal` primitive owns focus trap, Escape, and restore-focus
 * to the triggering Play button on close.
 */
export function GuestPlayModal({
  game,
  onClose,
}: {
  game: GameCatalogItem | null;
  onClose: () => void;
}) {
  // Initial focus goes to the primary safe control (Log In), per ui-spec §7.
  const loginRef = useRef<HTMLAnchorElement>(null);
  const launchTarget = game?.launchPath ? safeReturnTo(game.launchPath) : null;
  const loginPath =
    launchTarget && launchTarget !== "/"
      ? `/login?returnTo=${encodeURIComponent(launchTarget)}`
      : DEFAULT_LOGIN_PATH;
  return (
    <Modal
      open={game !== null}
      onClose={onClose}
      title={game ? `Sign in to play ${game.name}` : ""}
      initialFocusRef={loginRef}
    >
      {game && (
        <>
          <p>
            An ACTIVE 18+ play-money account is required to play {game.name}. Log in or create an
            account to continue — PLAY credits are for fun only and have no cash value.
          </p>
          <div className="modal-actions lobby-guest-modal-actions">
            <Link ref={loginRef} className="btn btn-primary" to={loginPath}>
              Log In
            </Link>
            <Link className="btn btn-secondary" to={REGISTER_PATH}>
              Create Account
            </Link>
            <Button type="button" variant="ghost" onClick={onClose}>
              Continue Browsing
            </Button>
          </div>
        </>
      )}
    </Modal>
  );
}
