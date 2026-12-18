package com.gnovoab.casino.slot.round.sweeper;

import com.gnovoab.casino.slot.round.RoundStatus;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import java.time.Instant;
import java.util.UUID;

/** Test-only fixture proving direct guarded persistence mutation from the sweeper is rejected. */
public final class SweeperPersistenceFixture {

  void guardedMutation(RoundPersistence persistence) {
    persistence.markFailed(
        UUID.randomUUID(),
        RoundStatus.WAGER_UNKNOWN,
        UUID.randomUUID(),
        Instant.EPOCH,
        "WAGER_NOT_COMMITTED",
        503);
  }
}
