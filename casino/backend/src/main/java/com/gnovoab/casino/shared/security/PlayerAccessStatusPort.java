package com.gnovoab.casino.shared.security;

import java.util.UUID;

/**
 * Narrow port allowing {@link JwtAuthenticationFilter} to verify that an authenticated player is
 * still active without coupling {@code shared.security} to {@code player} repositories.
 */
public interface PlayerAccessStatusPort {

  AccessStatus lookupStatus(UUID playerId);

  enum AccessStatus {
    ACTIVE,
    SELF_EXCLUDED,
    NOT_FOUND
  }
}
