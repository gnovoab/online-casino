package com.gnovoab.casino.player.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerProfileResponse;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.error.CasinoException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

@DisplayName("PlayerProfileService Unit Tests")
class PlayerProfileServiceTest {

  private static final Instant CREATED_AT = Instant.parse("2026-12-11T10:15:00Z");

  private PlayerRepository playerRepository;
  private PlayerProfileService service;

  @BeforeEach
  void setUp() {
    playerRepository = mock(PlayerRepository.class);
    service = new PlayerProfileService(playerRepository);
  }

  @Test
  @DisplayName(
      "AC-SITE-2: ACTIVE player returns DTO with exactly the contract fields mapped from entity")
  void getProfileReturnsExactContractDtoForActivePlayer() {
    UUID playerId = UUID.randomUUID();
    Player player = player(playerId, PlayerStatus.ACTIVE);
    when(playerRepository.findById(playerId)).thenReturn(Optional.of(player));

    PlayerProfileResponse actual = service.getProfile(playerId);

    assertThat(actual.playerId()).isEqualTo(playerId);
    assertThat(actual.email()).isEqualTo("jane@example.com");
    assertThat(actual.username()).isEqualTo("jane_doe");
    assertThat(actual.firstName()).isEqualTo("Jane");
    assertThat(actual.lastName()).isEqualTo("Doe");
    assertThat(actual.status()).isEqualTo(PlayerStatus.ACTIVE);
    assertThat(actual.createdAt()).isEqualTo(CREATED_AT);
    assertThat(actual).isEqualTo(PlayerProfileResponse.fromPlayer(player));
    verify(playerRepository).findById(playerId);
  }

  @Test
  @DisplayName("AC-SITE-4: SELF_EXCLUDED player is rejected with 403 SELF_EXCLUDED and ClearCookie")
  void getProfileRejectsSelfExcludedPlayerWith403() {
    UUID playerId = UUID.randomUUID();
    when(playerRepository.findById(playerId))
        .thenReturn(Optional.of(player(playerId, PlayerStatus.SELF_EXCLUDED)));

    assertThatThrownBy(() -> service.getProfile(playerId))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
          assertThat(ce.getTitle()).isEqualTo("Self-Excluded");
          assertThat(ce.getMessage()).isEqualTo("Account is blocked due to active self-exclusion.");
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });
  }

  @Test
  @DisplayName("Missing player fails closed with 401 UNAUTHORIZED")
  void getProfileMissingPlayerThrows401() {
    UUID missingId = UUID.randomUUID();
    when(playerRepository.findById(missingId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.getProfile(missingId))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });
  }

  @Test
  @DisplayName("Null player id (no principal) fails closed with 401 without hitting the repository")
  void getProfileNullPlayerIdThrows401() {
    assertThatThrownBy(() -> service.getProfile(null))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });

    verify(playerRepository, never()).findById(org.mockito.ArgumentMatchers.any());
  }

  private static Player player(UUID id, PlayerStatus status) {
    return new Player(
        id,
        "Jane",
        "Doe",
        LocalDate.of(1992, 5, 14),
        "10 Downing Street",
        "London",
        "SW1A 2AA",
        "GB",
        "jane@example.com",
        "jane_doe",
        "$2a$10$hash",
        status,
        CREATED_AT);
  }
}
