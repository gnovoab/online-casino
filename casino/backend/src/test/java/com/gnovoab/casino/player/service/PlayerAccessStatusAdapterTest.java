package com.gnovoab.casino.player.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.security.PlayerAccessStatusPort;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("PlayerAccessStatusAdapter Unit Tests")
class PlayerAccessStatusAdapterTest {

  @Test
  @DisplayName("Maps PlayerStatus and missing players to AccessStatus accurately")
  void lookupStatusMapsAllOutcomes() {
    PlayerRepository repo = mock(PlayerRepository.class);
    PlayerAccessStatusAdapter adapter = new PlayerAccessStatusAdapter(repo);

    UUID activeId = UUID.randomUUID();
    UUID excludedId = UUID.randomUUID();
    UUID missingId = UUID.randomUUID();

    when(repo.findStatusById(activeId)).thenReturn(Optional.of(PlayerStatus.ACTIVE));
    when(repo.findStatusById(excludedId)).thenReturn(Optional.of(PlayerStatus.SELF_EXCLUDED));
    when(repo.findStatusById(missingId)).thenReturn(Optional.empty());

    assertThat(adapter.lookupStatus(activeId))
        .isEqualTo(PlayerAccessStatusPort.AccessStatus.ACTIVE);
    assertThat(adapter.lookupStatus(excludedId))
        .isEqualTo(PlayerAccessStatusPort.AccessStatus.SELF_EXCLUDED);
    assertThat(adapter.lookupStatus(missingId))
        .isEqualTo(PlayerAccessStatusPort.AccessStatus.NOT_FOUND);
  }
}
