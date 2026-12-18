package com.gnovoab.virtualsports.football.sportsbook.quarantine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class QuarantineSlaMonitorTest {

  private final MatchReadModelService readModel = mock(MatchReadModelService.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final OpsAlert opsAlert = new OpsAlert(registry);
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T20:00:00Z"));
  private final QuarantineSlaMonitor monitor =
      new QuarantineSlaMonitor(readModel, opsAlert, clock, true);

  private MatchRow quarantined(String seriesId, Instant quarantinedAt) {
    return new MatchRow(
        seriesId,
        "league",
        "League",
        "Home",
        "Away",
        clock.instant().plusSeconds(3600),
        2,
        true,
        "INVALID_JSON",
        quarantinedAt,
        ReplayState.NONE,
        null,
        null,
        null,
        null,
        quarantinedAt,
        quarantinedAt);
  }

  @Test
  void emitsWarnAtOneHourAndEscalatesBeforeBreachingTwentyHours() {
    Instant now = clock.instant();
    when(readModel.findQuarantinedMatches())
        .thenReturn(
            List.of(
                quarantined("vf-59m", now.minus(Duration.ofMinutes(59))),
                quarantined("vf-1h", now.minus(Duration.ofHours(1))),
                quarantined("vf-18h", now.minus(Duration.ofHours(18))),
                quarantined("vf-20h", now.minus(Duration.ofHours(20))),
                new MatchRow(
                    "vf-null",
                    "league",
                    "League",
                    "Home",
                    "Away",
                    now,
                    0,
                    true,
                    "UNKNOWN_SERIES",
                    null,
                    ReplayState.NONE,
                    null,
                    null,
                    null,
                    null,
                    now,
                    now)));
    assertThat(monitor.checkOnce()).isEqualTo(3);
    assertThat(
            registry
                .get("vs.alerts.total")
                .tag("severity", "WARN")
                .tag("code", "QUARANTINE_SLA_1H")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            registry
                .get("vs.alerts.total")
                .tag("severity", "ERROR")
                .tag("code", "QUARANTINE_SLA_ESCALATION")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            registry
                .get("vs.alerts.total")
                .tag("severity", "ERROR")
                .tag("code", "QUARANTINE_SLA_BREACHED_20H")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            registry.get("vs.alerts.total").meters().stream()
                .flatMap(meter -> meter.getId().getTags().stream())
                .map(tag -> tag.getKey())
                .distinct()
                .toList())
        .containsExactlyInAnyOrder("severity", "code");
  }

  @Test
  void schedulingDisabledAndEmptyQuarantineAreInert() {
    QuarantineSlaMonitor disabled = new QuarantineSlaMonitor(readModel, opsAlert, clock, false);
    disabled.scheduledCheck();
    verify(readModel, never()).findQuarantinedMatches();
    when(readModel.findQuarantinedMatches()).thenReturn(List.of());
    assertThat(monitor.checkOnce()).isZero();
    monitor.scheduledCheck();
    verify(readModel, org.mockito.Mockito.times(2)).findQuarantinedMatches();
  }
}
