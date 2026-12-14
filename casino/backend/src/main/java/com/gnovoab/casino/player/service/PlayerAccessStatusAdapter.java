package com.gnovoab.casino.player.service;

import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.security.PlayerAccessStatusPort;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PlayerAccessStatusAdapter implements PlayerAccessStatusPort {

  private final PlayerRepository playerRepository;

  public PlayerAccessStatusAdapter(PlayerRepository playerRepository) {
    this.playerRepository = playerRepository;
  }

  @Override
  @Transactional(readOnly = true)
  public AccessStatus lookupStatus(UUID playerId) {
    return playerRepository
        .findStatusById(playerId)
        .map(status ->
            status == PlayerStatus.ACTIVE ? AccessStatus.ACTIVE : AccessStatus.SELF_EXCLUDED)
        .orElse(AccessStatus.NOT_FOUND);
  }
}
