package com.gnovoab.casino.lobby.service;

import com.gnovoab.casino.lobby.domain.GameAvailabilityStatus;
import com.gnovoab.casino.lobby.domain.GameCatalogItem;
import com.gnovoab.casino.lobby.domain.GameCatalogResponse;
import com.gnovoab.casino.lobby.domain.GameCategory;
import com.gnovoab.casino.shared.error.CasinoException;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Phase 1 public lobby catalog.
 *
 * <p>The catalog is static domain data (per {@code architecture-phase-1.md}: "Phase 1 static/config
 * catalog"): there is no games table in the Phase 1 schema. {@code classic-3reel} is launchable
 * with an internal SPA {@code launchPath}; every other item remains {@code COMING_SOON} with a
 * {@code null} {@code launchPath}. Item identifiers and categories are based on {@code
 * specs/site-and-lobby.md} §3; the {@code hi-low} name/description are the examples from {@code
 * openapi-phase-1.yaml}.
 */
@Service
public class LobbyService {

  private static final List<GameCatalogItem> CATALOG =
      List.of(
          new GameCatalogItem(
              "hi-low",
              "Hi-Lo Card Game",
              GameCategory.CASINO_GAME,
              GameAvailabilityStatus.COMING_SOON,
              "Guess whether the next card is higher or lower than the current card.",
              null),
          new GameCatalogItem(
              "classic-3reel",
              "Classic 3-Reel",
              GameCategory.CASINO_GAME,
              GameAvailabilityStatus.AVAILABLE,
              "Classic 3-reel fruit slot with 5 fixed paylines. For-fun PLAY credits only.",
              "/games/slots/classic-3reel"),
          new GameCatalogItem(
              "roulette",
              "Roulette",
              GameCategory.CASINO_GAME,
              GameAvailabilityStatus.COMING_SOON,
              "Bet on where the ball lands on the spinning wheel.",
              null),
          new GameCatalogItem(
              "blackjack",
              "Blackjack",
              GameCategory.CASINO_GAME,
              GameAvailabilityStatus.COMING_SOON,
              "Beat the dealer by getting closest to twenty-one without going over.",
              null),
          new GameCatalogItem(
              "virtual-football",
              "Virtual Football",
              GameCategory.VIRTUAL_SPORT,
              GameAvailabilityStatus.COMING_SOON,
              "Watch simulated football matches and bet on the outcome.",
              null),
          new GameCatalogItem(
              "virtual-basketball",
              "Virtual Basketball",
              GameCategory.VIRTUAL_SPORT,
              GameAvailabilityStatus.COMING_SOON,
              "Watch simulated basketball games and bet on the outcome.",
              null),
          new GameCatalogItem(
              "virtual-tennis",
              "Virtual Tennis",
              GameCategory.VIRTUAL_SPORT,
              GameAvailabilityStatus.COMING_SOON,
              "Watch simulated tennis matches and bet on the outcome.",
              null),
          new GameCatalogItem(
              "virtual-baseball",
              "Virtual Baseball",
              GameCategory.VIRTUAL_SPORT,
              GameAvailabilityStatus.COMING_SOON,
              "Watch simulated baseball games and bet on the outcome.",
              null));

  /**
   * Returns the catalog, optionally filtered by category.
   *
   * @param category raw {@code category} query value, or {@code null} when absent (all games). The
   *     value is validated here rather than bound as an enum so an invalid value fails with the
   *     canonical RFC 7807 400 {@code ProblemDetail} instead of a binding 500, and so the raw
   *     caller-supplied value is never echoed into the error detail.
   */
  public GameCatalogResponse listGames(@Nullable String category) {
    if (category == null) {
      return new GameCatalogResponse(CATALOG);
    }
    GameCategory parsed = parseCategory(category);
    return new GameCatalogResponse(
        CATALOG.stream().filter(item -> item.category() == parsed).toList());
  }

  private static GameCategory parseCategory(String category) {
    try {
      return GameCategory.valueOf(category);
    } catch (IllegalArgumentException ex) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Validation Failed",
          "Query parameter 'category' must be one of CASINO_GAME or VIRTUAL_SPORT.");
    }
  }
}
