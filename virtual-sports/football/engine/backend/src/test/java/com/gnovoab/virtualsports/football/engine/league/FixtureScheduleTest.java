package com.gnovoab.virtualsports.football.engine.league;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Engine FixtureSchedule (90-minute real-time cadence)")
class FixtureScheduleTest {

  private final FixtureSchedule schedule = new FixtureSchedule(90, 90);

  @Test
  @DisplayName("next kickoff is the next 90-minute boundary strictly after now")
  void nextKickoffIsNextBoundary() {
    Instant beforeBoundary = Instant.parse("2026-12-17T12:00:01Z");
    Instant atBoundary = Instant.parse("2026-12-17T12:00:00Z");
    Instant late = Instant.parse("2026-12-17T13:29:59Z");

    assertThat(schedule.nextKickoff(beforeBoundary))
        .isEqualTo(Instant.parse("2026-12-17T13:30:00Z"));
    assertThat(schedule.nextKickoff(atBoundary)).isEqualTo(Instant.parse("2026-12-17T13:30:00Z"));
    assertThat(schedule.nextKickoff(late)).isEqualTo(Instant.parse("2026-12-17T13:30:00Z"));
    assertThat(schedule.nextKickoff(Instant.parse("2026-12-17T13:30:00Z")))
        .isEqualTo(Instant.parse("2026-12-17T15:00:00Z"));
  }

  @Test
  @DisplayName("creationDueAt is 90 minutes before kickoff")
  void creationDueAtIsLeadBeforeKickoff() {
    Instant kickoff = Instant.parse("2026-12-17T13:30:00Z");

    assertThat(schedule.creationDueAt(kickoff)).isEqualTo(Instant.parse("2026-12-17T12:00:00Z"));
  }

  @Test
  @DisplayName("dueKickoff admits only the bounded creation window and skips imminent slots")
  void dueKickoffUsesBoundedCreationWindow() {
    assertThat(schedule.dueKickoff(Instant.parse("2026-12-17T12:00:00Z")))
        .contains(Instant.parse("2026-12-17T13:30:00Z"));
    assertThat(schedule.dueKickoff(Instant.parse("2026-12-17T12:00:59Z")))
        .contains(Instant.parse("2026-12-17T13:30:00Z"));
    assertThat(schedule.dueKickoff(Instant.parse("2026-12-17T12:01:01Z"))).isEmpty();
    assertThat(schedule.dueKickoff(Instant.parse("2026-12-17T13:29:30Z"))).isEmpty();
    assertThat(schedule.dueKickoff(Instant.parse("2026-12-17T13:30:00Z")))
        .contains(Instant.parse("2026-12-17T15:00:00Z"));

    FixtureSchedule shortLead = new FixtureSchedule(90, 30);
    assertThat(shortLead.dueKickoff(Instant.parse("2026-12-17T12:59:59Z"))).isEmpty();
    assertThat(shortLead.dueKickoff(Instant.parse("2026-12-17T13:00:00Z")))
        .contains(Instant.parse("2026-12-17T13:30:00Z"));
    assertThat(shortLead.dueKickoff(Instant.parse("2026-12-17T13:29:30Z"))).isEmpty();
  }

  @Test
  @DisplayName("derives deterministic URL-safe seriesId from kickoff date and slot")
  void derivesSeriesId() {
    assertThat(schedule.seriesIdFor(Instant.parse("2026-12-17T13:30:00Z")))
        .isEqualTo("vf-20261217-010");
    assertThat(schedule.seriesIdFor(Instant.parse("2026-12-17T00:00:00Z")))
        .isEqualTo("vf-20261217-001");
    assertThat(schedule.seriesIdFor(Instant.parse("2026-12-18T00:00:00Z")))
        .isEqualTo("vf-20261218-001");
  }

  @Test
  @DisplayName("rejects non-positive schedule durations")
  void rejectsInvalidDurations() {
    assertThatThrownBy(() -> new FixtureSchedule(0, 90))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new FixtureSchedule(90, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
