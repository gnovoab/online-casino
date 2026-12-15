package com.gnovoab.casino.player.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.player.domain.PlayerProfileResponse;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.service.PlayerProfileService;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@DisplayName("PlayerProfileController Unit Tests")
class PlayerProfileControllerTest {

  private PlayerProfileService playerProfileService;
  private PlayerProfileController controller;

  @BeforeEach
  void setUp() {
    playerProfileService = mock(PlayerProfileService.class);
    controller = new PlayerProfileController(playerProfileService);
  }

  @Test
  @DisplayName("AC-SITE-2: getCurrentPlayer returns 200 with the service profile for the principal")
  void getCurrentPlayerReturns200WithProfile() {
    UUID playerId = UUID.randomUUID();
    AuthenticatedPlayer principal = new AuthenticatedPlayer(playerId, "jane_doe");
    PlayerProfileResponse expected =
        new PlayerProfileResponse(
            playerId,
            "jane@example.com",
            "jane_doe",
            "Jane",
            "Doe",
            PlayerStatus.ACTIVE,
            Instant.parse("2026-12-11T10:15:00Z"));
    when(playerProfileService.getProfile(playerId)).thenReturn(expected);

    ResponseEntity<PlayerProfileResponse> response = controller.getCurrentPlayer(principal);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(expected);
    verify(playerProfileService).getProfile(playerId);
  }

  @Test
  @DisplayName("Null principal delegates a null player id so the service fails closed with 401")
  void getCurrentPlayerWithNullPrincipalDelegatesNullPlayerId() {
    when(playerProfileService.getProfile(null))
        .thenThrow(
            new CasinoException(
                HttpStatus.UNAUTHORIZED,
                "UNAUTHORIZED",
                "Unauthorized",
                "Missing, invalid, or expired authentication credentials."));

    assertThatThrownBy(() -> controller.getCurrentPlayer(null))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });

    verify(playerProfileService).getProfile(null);
  }
}
