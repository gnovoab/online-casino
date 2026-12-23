package com.gnovoab.casino.shared.security;

import java.math.BigDecimal;
import java.util.Set;
import org.jspecify.annotations.Nullable;

public record AuthenticatedService(
    String serviceId,
    String jti,
    Set<String> allowedGameIds,
    BigDecimal maxWagerAmount,
    BigDecimal maxPayoutAmount,
    @Nullable Set<String> allowedOperations) {

  /**
   * Checks if the given gameId is allowed for this authenticated service.
   *
   * @param gameId the game identifier to check
   * @return true if the gameId is in the allowed set, false otherwise
   */
  public boolean isGameAllowed(String gameId) {
    return allowedGameIds != null && allowedGameIds.contains(gameId);
  }
}
