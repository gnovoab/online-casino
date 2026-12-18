package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class ReadModelBootstrapTest {

  private final SnapshotRecoveryPort port = mock(SnapshotRecoveryPort.class);
  private final SnapshotApplyService applyService = mock(SnapshotApplyService.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final SnapshotRecoveryMetrics metrics = new SnapshotRecoveryMetrics(registry);
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final List<Duration> sleeps = new ArrayList<>();
  private final ReadModelBootstrap bootstrap =
      new ReadModelBootstrap(port, applyService, metrics, clock, sleeps::add);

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
  void startAppliesHappyPathInEarlyLifecyclePhaseWithoutSleeping() {
    MatchSnapshot match = snapshot("vf-1", 2);
    when(port.fetchActiveMatches()).thenReturn(List.of(match));
    when(applyService.applySnapshot(match, clock.instant()))
        .thenReturn(new SnapshotApplyResult(true, 2, false));
    assertThat(bootstrap).isInstanceOf(org.springframework.context.SmartLifecycle.class);
    assertThat(bootstrap.getPhase()).isLessThan(0);
    assertThat(bootstrap.isAutoStartup()).isTrue();
    assertThat(bootstrap.isRunning()).isFalse();
    bootstrap.start();
    assertThat(bootstrap.isRunning()).isTrue();
    bootstrap.stop();
    assertThat(bootstrap.isRunning()).isFalse();
    verify(applyService).applySnapshot(match, clock.instant());
    assertThat(sleeps).isEmpty();
    assertThat(registry.get("vs.feed.snapshot.applied").counter().count()).isEqualTo(1.0);
  }

  @Test
  void retriesWithBoundedBackoffUntilSuccess() {
    MatchSnapshot match = snapshot("vf-1", 2);
    when(port.fetchActiveMatches())
        .thenThrow(
            new SnapshotRecoveryException(SnapshotRecoveryException.Kind.UNAVAILABLE, 503, "x"))
        .thenThrow(new IllegalStateException("db down"))
        .thenReturn(List.of(match));
    when(applyService.applySnapshot(match, clock.instant()))
        .thenReturn(new SnapshotApplyResult(true, 2, false));
    assertThat(bootstrap.bootstrapWithRetry()).isEqualTo(1);
    assertThat(sleeps).containsExactly(Duration.ofMillis(200), Duration.ofMillis(400));
    assertThat(
            registry
                .get("vs.feed.snapshot.failures")
                .tag("outcome", "UNAVAILABLE")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            registry.get("vs.feed.snapshot.failures").tag("outcome", "DB_ERROR").counter().count())
        .isEqualTo(1.0);
    assertThat(registry.get("vs.feed.snapshot.applied").counter().count()).isEqualTo(1.0);
  }

  @Test
  void boundedFailureStopsAfterMaxAttemptsAndBackoffIsCapped() {
    when(port.fetchActiveMatches())
        .thenThrow(
            new SnapshotRecoveryException(SnapshotRecoveryException.Kind.UNAUTHORIZED, 401, "x"));
    assertThat(bootstrap.bootstrapWithRetry()).isZero();
    assertThat(sleeps)
        .containsExactly(
            Duration.ofMillis(200),
            Duration.ofMillis(400),
            Duration.ofMillis(800),
            Duration.ofMillis(1600));
    assertThat(
            registry
                .get("vs.feed.snapshot.failures")
                .tag("outcome", "UNAUTHORIZED")
                .counter()
                .count())
        .isEqualTo(5.0);
    assertThat(ReadModelBootstrap.backoffForAttempt(1)).isEqualTo(Duration.ofMillis(200));
    assertThat(ReadModelBootstrap.backoffForAttempt(5)).isEqualTo(Duration.ofSeconds(2));
    assertThat(ReadModelBootstrap.backoffForAttempt(20)).isEqualTo(Duration.ofSeconds(2));
  }

  @Test
  void boundedRuntimeFailureStopsAndRecordsDbError() {
    when(port.fetchActiveMatches()).thenThrow(new IllegalStateException("db down"));
    bootstrap.start();
    assertThat(sleeps).hasSize(4).allMatch(delay -> delay.compareTo(Duration.ofSeconds(2)) <= 0);
    assertThat(
            registry.get("vs.feed.snapshot.failures").tag("outcome", "DB_ERROR").counter().count())
        .isEqualTo(5.0);
  }
}
