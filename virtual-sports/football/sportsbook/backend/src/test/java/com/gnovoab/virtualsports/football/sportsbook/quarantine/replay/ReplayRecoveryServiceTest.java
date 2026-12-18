package com.gnovoab.virtualsports.football.sportsbook.quarantine.replay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRepository;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class ReplayRecoveryServiceTest {

  private final MatchReadModelService readModel = mock(MatchReadModelService.class);
  private final QuarantineBufferRepository buffer = mock(QuarantineBufferRepository.class);
  private final QuarantineService quarantine = mock(QuarantineService.class);
  private final ReplayRecoveryService service =
      new ReplayRecoveryService(readModel, buffer, quarantine);
  private final Instant now = Instant.parse("2026-12-17T12:00:00Z");
  private final UUID token = UUID.randomUUID();

  private MatchRow match(boolean quarantined, ReplayState state, UUID lease) {
    return new MatchRow(
        "vf-1",
        "league",
        "League",
        "Home",
        "Away",
        now,
        1,
        quarantined,
        quarantined ? "R" : null,
        quarantined ? now : null,
        state,
        state == ReplayState.IN_PROGRESS ? now : null,
        lease != null ? "owner" : null,
        lease,
        lease != null ? now.plusSeconds(60) : null,
        now,
        now);
  }

  @Test
  void markFailedRequiresValidLeaseAndResetsReplayKeepingQuarantine() {
    when(readModel.lockMatchForUpdate("vf-1")).thenReturn(Optional.empty());
    assertThat(service.markFailedAndReset(1, "vf-1", token, now)).isFalse();
    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(false, ReplayState.NONE, null)));
    assertThat(service.markFailedAndReset(1, "vf-1", token, now)).isFalse();
    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(true, ReplayState.IN_PROGRESS, null)));
    assertThat(service.markFailedAndReset(1, "vf-1", token, now)).isFalse();
    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(true, ReplayState.IN_PROGRESS, UUID.randomUUID())));
    assertThat(service.markFailedAndReset(1, "vf-1", token, now)).isFalse();
    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(true, ReplayState.IN_PROGRESS, token)));
    assertThat(service.markFailedAndReset(1, "vf-1", token, now)).isTrue();
    verify(quarantine).markRowReplayFailed(1, now);
    verify(readModel).resetReplayToNoneForLease("vf-1", token, now);
    verify(quarantine).clearDlqPublishedForTrigger(1);
  }

  @Test
  void tryClearRequiresLeaseAndZeroUnappliedRows() {
    when(readModel.lockMatchForUpdate("vf-1")).thenReturn(Optional.empty());
    assertThat(service.tryClearQuarantine("vf-1", token, now)).isEqualTo(ClearOutcome.LEASE_LOST);
    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(true, ReplayState.IN_PROGRESS, token)));
    when(buffer.countUnappliedForSeries("vf-1")).thenReturn(2L);
    assertThat(service.tryClearQuarantine("vf-1", token, now))
        .isEqualTo(ClearOutcome.PENDING_NEW_ROWS);
    when(buffer.countUnappliedForSeries("vf-1")).thenReturn(0L);
    when(readModel.clearQuarantineForLease("vf-1", token, now)).thenReturn(true);
    assertThat(service.tryClearQuarantine("vf-1", token, now)).isEqualTo(ClearOutcome.CLEARED);
    when(readModel.clearQuarantineForLease("vf-1", token, now)).thenReturn(false);
    assertThat(service.tryClearQuarantine("vf-1", token, now)).isEqualTo(ClearOutcome.LEASE_LOST);
    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(true, ReplayState.NONE, null)));
    assertThat(service.tryClearQuarantine("vf-1", token, now)).isEqualTo(ClearOutcome.LEASE_LOST);
  }

  @Test
  void pauseReplayForGapRequiresLeaseAndResetsToRequested() {
    when(readModel.lockMatchForUpdate("vf-1")).thenReturn(Optional.empty());
    assertThat(service.pauseReplayForGap("vf-1", token, now)).isFalse();
    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(true, ReplayState.IN_PROGRESS, token)));
    when(readModel.releaseReplayLeaseForGap("vf-1", token, now)).thenReturn(true);
    assertThat(service.pauseReplayForGap("vf-1", token, now)).isTrue();
  }
}
