package com.gnovoab.casino.lobby.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.lobby.domain.GameAvailabilityStatus;
import com.gnovoab.casino.lobby.domain.GameCatalogItem;
import com.gnovoab.casino.lobby.domain.GameCatalogResponse;
import com.gnovoab.casino.lobby.domain.GameCategory;
import com.gnovoab.casino.lobby.service.LobbyService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@DisplayName("LobbyController Unit Tests")
class LobbyControllerTest {

  private LobbyService lobbyService;
  private LobbyController controller;

  @BeforeEach
  void setUp() {
    lobbyService = mock(LobbyService.class);
    controller = new LobbyController(lobbyService);
  }

  @Test
  @DisplayName("AC-SITE-1: listGames without category returns 200 with the full catalog")
  void listGamesReturns200WithCatalog() {
    GameCatalogResponse expected =
        new GameCatalogResponse(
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
                    "/games/slots/classic-3reel")));
    when(lobbyService.listGames(null)).thenReturn(expected);

    ResponseEntity<GameCatalogResponse> response = controller.listGames(null);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(expected);
    verify(lobbyService).listGames(null);
  }

  @Test
  @DisplayName("AC-SITE-1b: listGames forwards the category filter to the service")
  void listGamesForwardsCategoryFilter() {
    GameCatalogResponse expected = new GameCatalogResponse(List.of());
    when(lobbyService.listGames("VIRTUAL_SPORT")).thenReturn(expected);

    ResponseEntity<GameCatalogResponse> response = controller.listGames("VIRTUAL_SPORT");

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(expected);
    verify(lobbyService).listGames("VIRTUAL_SPORT");
  }
}
