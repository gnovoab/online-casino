package com.gnovoab.casino.slot.math.config;

import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import java.util.Map;
import java.util.Optional;

/** Validated Game Descriptors indexed by public {@code gameId}. */
public final class GameCatalog {

  private final Map<String, GameDescriptor> byGameId;

  public GameCatalog(Map<String, GameDescriptor> byGameId) {
    this.byGameId = Map.copyOf(byGameId);
  }

  public Optional<GameDescriptor> find(String gameId) {
    return Optional.ofNullable(byGameId.get(gameId));
  }

  public Map<String, GameDescriptor> all() {
    return byGameId;
  }
}
