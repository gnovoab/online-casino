package com.gnovoab.casino.lobby.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.lobby.domain.GameAvailabilityStatus;
import com.gnovoab.casino.lobby.domain.GameCatalogItem;
import com.gnovoab.casino.lobby.domain.GameCatalogResponse;
import com.gnovoab.casino.lobby.domain.GameCategory;
import com.gnovoab.casino.shared.error.CasinoException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

@DisplayName("LobbyService Unit Tests")
class LobbyServiceTest {

  private final LobbyService service = new LobbyService();

  @Test
  @DisplayName(
      "AC-UI-1 / AC-SITE-1: absent category returns all eight games, classic-3reel AVAILABLE with"
          + " launchPath and the rest COMING_SOON with null launchPath")
  void listGamesWithoutCategoryReturnsFullCatalog() {
    GameCatalogResponse response = service.listGames(null);

    assertThat(response.games()).hasSize(8);
    assertThat(response.games())
        .extracting(GameCatalogItem::gameId)
        .containsExactly(
            "hi-low",
            "classic-3reel",
            "roulette",
            "blackjack",
            "virtual-football",
            "virtual-basketball",
            "virtual-tennis",
            "virtual-baseball");
    assertThat(response.games()).extracting(GameCatalogItem::gameId).doesNotContain("slot-classic");
    assertThat(response.games())
        .extracting(GameCatalogItem::status)
        .containsExactly(
            GameAvailabilityStatus.COMING_SOON,
            GameAvailabilityStatus.AVAILABLE,
            GameAvailabilityStatus.COMING_SOON,
            GameAvailabilityStatus.COMING_SOON,
            GameAvailabilityStatus.COMING_SOON,
            GameAvailabilityStatus.COMING_SOON,
            GameAvailabilityStatus.COMING_SOON,
            GameAvailabilityStatus.COMING_SOON);
    assertThat(response.games())
        .extracting(GameCatalogItem::category)
        .containsExactly(
            GameCategory.CASINO_GAME,
            GameCategory.CASINO_GAME,
            GameCategory.CASINO_GAME,
            GameCategory.CASINO_GAME,
            GameCategory.VIRTUAL_SPORT,
            GameCategory.VIRTUAL_SPORT,
            GameCategory.VIRTUAL_SPORT,
            GameCategory.VIRTUAL_SPORT);

    GameCatalogItem hiLow = response.games().getFirst();
    assertThat(hiLow.name()).isEqualTo("Hi-Lo Card Game");
    assertThat(hiLow.description())
        .isEqualTo("Guess whether the next card is higher or lower than the current card.");
    assertThat(hiLow.launchPath()).isNull();

    GameCatalogItem classic = response.games().get(1);
    assertThat(classic.gameId()).isEqualTo("classic-3reel");
    assertThat(classic.name()).isEqualTo("Classic 3-Reel");
    assertThat(classic.category()).isEqualTo(GameCategory.CASINO_GAME);
    assertThat(classic.status()).isEqualTo(GameAvailabilityStatus.AVAILABLE);
    assertThat(classic.description())
        .isEqualTo("Classic 3-reel fruit slot with 5 fixed paylines. For-fun PLAY credits only.");
    assertThat(classic.launchPath()).isEqualTo("/games/slots/classic-3reel");

    for (GameCatalogItem item : response.games()) {
      assertThat(item.name()).isNotBlank();
      assertThat(item.description()).isNotBlank();
      if (item.status() == GameAvailabilityStatus.COMING_SOON) {
        assertThat(item.launchPath()).as("COMING_SOON %s launchPath", item.gameId()).isNull();
      } else {
        assertThat(item.launchPath()).isEqualTo("/games/slots/classic-3reel");
      }
    }
  }

  @Test
  @DisplayName("AC-SITE-1b: CASINO_GAME filter returns only the four casino games")
  void listGamesFiltersCasinoGames() {
    GameCatalogResponse response = service.listGames("CASINO_GAME");

    assertThat(response.games())
        .extracting(GameCatalogItem::gameId)
        .containsExactly("hi-low", "classic-3reel", "roulette", "blackjack");
    assertThat(response.games())
        .extracting(GameCatalogItem::category)
        .containsOnly(GameCategory.CASINO_GAME);
    assertThat(response.games())
        .extracting(GameCatalogItem::launchPath)
        .containsExactly(null, "/games/slots/classic-3reel", null, null);
  }

  @Test
  @DisplayName("AC-SITE-1b: VIRTUAL_SPORT filter returns only the four virtual sports")
  void listGamesFiltersVirtualSports() {
    GameCatalogResponse response = service.listGames("VIRTUAL_SPORT");

    assertThat(response.games())
        .extracting(GameCatalogItem::gameId)
        .containsExactly(
            "virtual-football", "virtual-basketball", "virtual-tennis", "virtual-baseball");
    assertThat(response.games())
        .extracting(GameCatalogItem::category)
        .containsOnly(GameCategory.VIRTUAL_SPORT);
    assertThat(response.games())
        .extracting(GameCatalogItem::status)
        .containsOnly(GameAvailabilityStatus.COMING_SOON);
    assertThat(response.games()).extracting(GameCatalogItem::launchPath).containsOnlyNulls();
  }

  @Test
  @DisplayName("Invalid category fails with canonical 400 VALIDATION_ERROR without echoing input")
  void listGamesRejectsInvalidCategory() {
    assertThatThrownBy(() -> service.listGames("BOGUS"))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
          assertThat(ce.getTitle()).isEqualTo("Validation Failed");
          assertThat(ce.getMessage())
              .isEqualTo("Query parameter 'category' must be one of CASINO_GAME or VIRTUAL_SPORT.")
              .doesNotContain("BOGUS");
        });
  }

  @Test
  @DisplayName("Lowercase and empty category values are rejected (enum matching is exact)")
  void listGamesRejectsLowercaseAndEmptyCategory() {
    for (String invalid : List.of("casino_game", "Casino_Game", "", " CASINO_GAME")) {
      assertThatThrownBy(() -> service.listGames(invalid))
          .as("category=%s", invalid)
          .isInstanceOf(CasinoException.class)
          .satisfies(ex ->
              assertThat(((CasinoException) ex).getErrorCode()).isEqualTo("VALIDATION_ERROR"));
    }
  }
}
