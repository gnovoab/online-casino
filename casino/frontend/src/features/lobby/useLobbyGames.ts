import { useCallback, useEffect, useRef, useState } from "react";
import { apiRequest } from "../../api/client";
import type { components } from "../../api/schema";

export type GameCatalogItem = components["schemas"]["GameCatalogItem"];
export type GameCatalogResponse = components["schemas"]["GameCatalogResponse"];
export type LobbyCategoryFilter = "ALL" | components["schemas"]["GameCategory"];

const ALL_GAMES_PATH = "/v1/lobby/games";

/**
 * Fetches the public lobby catalog (`GET /v1/lobby/games`).
 *
 * The catalog is public: the request is sent with `auth: false`, so no access
 * token is attached, a `401` never triggers a session refresh, and a `200`
 * is never treated as proof of session validity. Guests and authenticated
 * players receive exactly the same catalog.
 */
export function useLobbyGames() {
  const [category, setCategory] = useState<LobbyCategoryFilter>("ALL");
  const [games, setGames] = useState<GameCatalogItem[] | null>(null);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  const [reloadNonce, setReloadNonce] = useState(0);
  const requestIdRef = useRef(0);

  useEffect(() => {
    const requestId = ++requestIdRef.current;
    let cancelled = false;
    const path =
      category === "ALL"
        ? ALL_GAMES_PATH
        : `${ALL_GAMES_PATH}?category=${encodeURIComponent(category)}`;
    apiRequest<GameCatalogResponse>("GET", path, { auth: false })
      .then((res) => {
        if (cancelled || requestIdRef.current !== requestId) return;
        if (!Array.isArray(res?.games)) {
          setGames(null);
          setFailed(true);
          return;
        }
        setGames(res.games);
        setFailed(false);
      })
      .catch(() => {
        if (cancelled || requestIdRef.current !== requestId) return;
        setGames(null);
        setFailed(true);
      })
      .finally(() => {
        if (!cancelled && requestIdRef.current === requestId) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [category, reloadNonce]);

  const selectCategory = useCallback(
    (next: LobbyCategoryFilter) => {
      setLoading(true);
      setFailed(false);
      // CR-1: re-selecting the active category leaves the effect deps
      // [category, reloadNonce] unchanged, so without a nonce bump the
      // effect never re-runs and `loading` would wedge forever. A
      // same-category selection therefore acts as a refetch (same
      // pattern as `retry` below).
      if (next === category) {
        setReloadNonce((nonce) => nonce + 1);
      } else {
        setCategory(next);
      }
    },
    [category],
  );

  const retry = useCallback(() => {
    setLoading(true);
    setReloadNonce((nonce) => nonce + 1);
  }, []);

  return { category, games, loading, failed, selectCategory, retry };
}
