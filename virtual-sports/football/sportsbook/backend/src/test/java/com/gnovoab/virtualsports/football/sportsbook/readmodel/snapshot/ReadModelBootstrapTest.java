package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class ReadModelBootstrapTest {

  private final SnapshotRecoveryPort port = mock(SnapshotRecoveryPort.class);
  private final SnapshotApplyService applyService = mock(SnapshotApplyService.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final SnapshotRecoveryMetrics metrics = new SnapshotRecoveryMetrics(registry);
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final ReadModelBootstrap bootstrap =
      new ReadModelBootstrap(port, applyService, metrics, clock);

  private MatchSnapshot snapshot(String seriesId, long sequence) {
    return new MatchSnapshot(
        seriesId,
        "league",
        "League",
        "Home",
        "Away",
        clock.instant().plusSeconds(3600),
        sequence,
        List.of(
            new MatchSnapshot.MarketSnapshot(
                "1X2",
                "Match Result",
                com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus.OPEN,
                List.of(
                    new MatchSnapshot.SelectionSnapshot(
                        "HOME",
                        com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus
                            .OPEN,
                        new BigDecimal("2.10"),
                        1,
                        clock.instant().plusSeconds(300),
                        null)))));
  }

  @Test
  void bootstrapAppliesActiveSnapshotsMonotonically() {
    MatchSnapshot first = snapshot("vf-1", 2);
    MatchSnapshot second = snapshot("vf-2", 1);
    when(port.fetchActiveMatches()).thenReturn(List.of(first, second));
    when(applyService.applySnapshot(first, clock.instant()))
        .thenReturn(new SnapshotApplyResult(true, 2, false));
    when(applyService.applySnapshot(second, clock.instant()))
        .thenReturn(new SnapshotApplyResult(false, 5, false));
    assertThat(bootstrap.bootstrapOnce()).isEqualTo(1);
    assertThat(registry.get("vs.feed.snapshot.applied").counter().count()).isEqualTo(1.0);
  }

  @Test
  void startupFailureIsSurfacedAsBoundedMetricWithoutCrashing() {
    when(port.fetchActiveMatches())
        .thenThrow(
            new SnapshotRecoveryException(SnapshotRecoveryException.Kind.UNAUTHORIZED, 401, "x"));
    bootstrap.onApplicationReady();
    assertThat(
            registry
                .get("vs.feed.snapshot.failures")
                .tag("outcome", "UNAUTHORIZED")
                .counter()
                .count())
        .isEqualTo(1.0);
    doThrow(new IllegalStateException("db down")).when(port).fetchActiveMatches();
    bootstrap.onApplicationReady();
    assertThat(
            registry.get("vs.feed.snapshot.failures").tag("outcome", "DB_ERROR").counter().count())
        .isEqualTo(1.0);
  }

  @Test
  void onApplicationReadyAppliesHappyPath() {
    when(port.fetchActiveMatches()).thenReturn(List.of(snapshot("vf-1", 2)));
    bootstrap.onApplicationReady();
    verify(applyService).applySnapshot(any(MatchSnapshot.class), any(Instant.class));
  }
}
