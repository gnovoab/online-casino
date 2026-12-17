package com.gnovoab.virtualsports.football.engine.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.engine.league.LeagueProperties;
import com.gnovoab.virtualsports.football.engine.league.SchedulerProperties;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelayProperties;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotProperties;
import com.gnovoab.virtualsports.football.engine.testsupport.NullValues;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

@DisplayName("Engine configuration records and RFC 7807 helpers")
class PropertiesAndHelpersTest {

  @Test
  @DisplayName("ErrorProperties normalizes null/blank/default and trailing slash")
  void errorPropertiesNormalizesBaseUri() {
    assertThat(new ErrorProperties(NullValues.nullString()).problemTypeBaseUri())
        .isEqualTo("https://engine.gnovoab.com/errors");
    assertThat(new ErrorProperties("  ").problemTypeBaseUri())
        .isEqualTo("https://engine.gnovoab.com/errors");
    assertThat(new ErrorProperties("https://example.test/errors/").problemTypeBaseUri())
        .isEqualTo("https://example.test/errors");
    assertThat(new ErrorProperties("https://example.test/errors").problemTypeBaseUri())
        .isEqualTo("https://example.test/errors");
  }

  @Test
  @DisplayName("ApiProblems builds stable errorCode, title, detail, and slugged type URI")
  void apiProblemsBuildsProblemDetail() {
    ProblemDetail problem =
        ApiProblems.create(
            "https://engine.gnovoab.com/errors/",
            HttpStatus.NOT_FOUND,
            "MATCH_NOT_FOUND",
            "Match Not Found",
            "No snapshot exists for the requested match.");

    assertThat(problem.getStatus()).isEqualTo(404);
    assertThat(Objects.requireNonNull(problem.getType()).toString())
        .isEqualTo("https://engine.gnovoab.com/errors/match-not-found");
    assertThat(problem.getTitle()).isEqualTo("Match Not Found");
    assertThat(problem.getDetail()).isEqualTo("No snapshot exists for the requested match.");
    assertThat(Objects.requireNonNull(problem.getProperties()))
        .containsEntry("errorCode", "MATCH_NOT_FOUND");
    assertThat(
            Objects.requireNonNull(
                    ApiProblems.create(
                            NullValues.nullString(),
                            HttpStatus.BAD_REQUEST,
                            "VALIDATION_ERROR",
                            "T",
                            "D")
                        .getType())
                .toString())
        .isEqualTo("https://engine.gnovoab.com/errors/validation-error");
  }

  @Test
  @DisplayName(
      "LeagueProperties/SchedulerProperties/RelayProperties expose safe defaults and validate")
  void recordPropertiesDefaultsAndValidation() {
    LeagueProperties league =
        new LeagueProperties("virtual-league-s1", "Virtual Soccer League — Slice 1", "2026");
    assertThat(league.code()).isEqualTo("virtual-league-s1");
    assertThatThrownBy(() -> new LeagueProperties("bad code", "Name", "2026"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new LeagueProperties("ok", " ", "2026"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new LeagueProperties("ok", "Name", ""))
        .isInstanceOf(IllegalArgumentException.class);

    SchedulerProperties scheduler =
        new SchedulerProperties(false, "engine-local", 90, 90, 30, 30, 60, 10, 1000);
    assertThat(scheduler.matchDurationMinutes()).isEqualTo(90);
    assertThatThrownBy(() -> new SchedulerProperties(false, " ", 90, 90, 30, 30, 60, 10, 1000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SchedulerProperties(false, "r", 0, 90, 30, 30, 60, 10, 1000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SchedulerProperties(false, "r", 90, 0, 30, 30, 60, 10, 1000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SchedulerProperties(false, "r", 90, 90, 0, 30, 60, 10, 1000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SchedulerProperties(false, "r", 90, 90, 30, 0, 60, 10, 1000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SchedulerProperties(false, "r", 90, 90, 30, 30, 0, 10, 1000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SchedulerProperties(false, "r", 90, 90, 30, 30, 60, 0, 1000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SchedulerProperties(false, "r", 90, 90, 30, 30, 60, 101, 1000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SchedulerProperties(false, "r", 60, 90, 30, 30, 60, 10, 1000))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("fixture-lead-minutes");
    assertThat(
            new SchedulerProperties(false, "r", 60, 60, 30, 30, 60, 10, 1000).fixtureLeadMinutes())
        .isEqualTo(60);
    assertThatThrownBy(() -> new SchedulerProperties(false, "r", 90, 90, 30, 30, 60, 10, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SchedulerProperties(false, "r", 90, 90, 30, 30, 60, 10, 10001))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(new SchedulerProperties(false, "r", 90, 90, 30, 30, 60, 10, 10000).pollIntervalMs())
        .isEqualTo(10_000);

    OutboxRelayProperties relay = new OutboxRelayProperties(false, 100, 10000, 1000, 30000);
    assertThat(relay.batchSize()).isEqualTo(100);
    assertThat(relay.retryInitialDelayMs()).isEqualTo(1000);
    assertThatThrownBy(() -> new OutboxRelayProperties(false, 0, 1000, 1000, 30000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OutboxRelayProperties(false, 1001, 1000, 1000, 30000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OutboxRelayProperties(false, 10, 0, 1000, 30000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OutboxRelayProperties(false, 10, 1000, 0, 30000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OutboxRelayProperties(false, 10, 1000, 2000, 1000))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OutboxRelayProperties(false, 10, 1000, 1000, 300001))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("SnapshotProperties defaults, validation, and nested reader normalization")
  void snapshotPropertiesValidation() {
    SnapshotProperties defaults =
        new SnapshotProperties(
            false,
            "virtual-football-engine-snapshot",
            60,
            120,
            0,
            Map.of(
                "virtual-football-sportsbook",
                new SnapshotProperties.Reader(true, NullValues.nullString())));
    assertThat(defaults.enabled()).isFalse();
    assertThat(
            Objects.requireNonNull(defaults.readers().get("virtual-football-sportsbook"))
                .publicKeys())
        .isEmpty();

    SnapshotProperties nullReaders =
        new SnapshotProperties(true, "aud", 300, 1, 0, NullValues.nullReaders());
    assertThat(nullReaders.readers()).isEmpty();

    assertThatThrownBy(() -> new SnapshotProperties(false, " ", 60, 120, 0, Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SnapshotProperties(false, "aud", 0, 120, 0, Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SnapshotProperties(false, "aud", 301, 120, 0, Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SnapshotProperties(false, "aud", 60, 0, 0, Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SnapshotProperties(false, "aud", 60, 120, -1, Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SnapshotProperties(false, "aud", 60, 120, 31, Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(new SnapshotProperties(false, "aud", 60, 120, 30, Map.of()).clockSkewSeconds())
        .isEqualTo(30);
  }
}
