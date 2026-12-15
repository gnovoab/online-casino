package com.gnovoab.casino.player.service;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerProfileResponse;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.error.CasinoException;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Loads the authenticated player's profile for {@code GET /v1/players/me}.
 *
 * <p>{@link com.gnovoab.casino.shared.security.JwtAuthenticationFilter} already rejects
 * unauthenticated (401) and {@code SELF_EXCLUDED} (403) callers before the controller. The checks
 * here are defence in depth: they close the race where the player's status flips to {@code
 * SELF_EXCLUDED} between the filter's status lookup and this load, and they fail closed with the
 * same canonical {@code ProblemDetail} shapes used by {@link SelfExclusionService}.
 */
@Service
public class PlayerProfileService {

  private final PlayerRepository playerRepository;

  public PlayerProfileService(PlayerRepository playerRepository) {
    this.playerRepository = playerRepository;
  }

  @Transactional(readOnly = true)
  public PlayerProfileResponse getProfile(@Nullable UUID playerId) {
    if (playerId == null) {
      throw unauthorized();
    }
    Player player =
        playerRepository.findById(playerId).orElseThrow(PlayerProfileService::unauthorized);
    if (player.getStatus() != PlayerStatus.ACTIVE) {
      throw selfExcluded();
    }
    return PlayerProfileResponse.fromPlayer(player);
  }

  private static CasinoException unauthorized() {
    return new CasinoException(
        HttpStatus.UNAUTHORIZED,
        "UNAUTHORIZED",
        "Unauthorized",
        "Missing, invalid, or expired authentication credentials.");
  }

  private static CasinoException selfExcluded() {
    return new CasinoException(
        HttpStatus.FORBIDDEN,
        "SELF_EXCLUDED",
        "Self-Excluded",
        "Account is blocked due to active self-exclusion.",
        null,
        true);
  }
}
