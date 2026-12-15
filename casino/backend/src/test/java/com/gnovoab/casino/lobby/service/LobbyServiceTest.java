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
  @DisplayName("AC-SITE-1: absent category returns all eight Phase 1 games, all COMING_SOON")
  void listGamesWithoutCategoryReturnsFullCatalog() {
    GameCatalogResponse response = service.listGames(null);

    assertThat(response.games()).hasSize(8);
    assertThat(response.games())
        .extracting(GameCatalogItem::gameId)
        .containsExactly(
            "hi-low",
            "slot-classic",
            "roulette",
            "blackjack",
            "virtual-football",
            "virtual-basketball",
            "virtual-tennis",
            "virtual-baseball");
    assertThat(response.games())
        .extracting(GameCatalogItem::status)
        .containsOnly(GameAvailabilityStatus.COMING_SOON);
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
    for (GameCatalogItem item : response.games()) {
      assertThat(item.name()).isNotBlank();
      assertThat(item.description()).isNotBlank();
    }
  }

  @Test
  @DisplayName("AC-SITE-1b: CASINO_GAME filter returns only the four casino games")
  void listGamesFiltersCasinoGames() {
    GameCatalogResponse response = service.listGames("CASINO_GAME");

    assertThat(response.games())
        .extracting(GameCatalogItem::gameId)
        .containsExactly("hi-low", "slot-classic", "roulette", "blackjack");
    assertThat(response.games())
        .extracting(GameCatalogItem::category)
        .containsOnly(GameCategory.CASINO_GAME);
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
