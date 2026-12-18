package com.gnovoab.virtualsports.football.engine.league;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.FixtureCreationRequest;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.FixtureCreationResult;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.LeaseClaim;
import com.gnovoab.virtualsports.football.engine.outbox.LeaseLostException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;

@DisplayName("LeagueScheduler — fixture creation and fenced claim progression")
class LeagueSchedulerTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final Instant KICKOFF = Instant.parse("2026-12-17T13:30:00Z");
  private static final League LEAGUE =
      new League(
          UUID.randomUUID(),
          "virtual-league-s1",
          "Virtual Soccer League — Slice 1",
          "2026",
          "ACTIVE",
          NOW);

  private LeagueService leagueService;
  private MatchSchedulingPort port;
  private LeagueScheduler scheduler;

  @BeforeEach
  void setUp() {
    leagueService = mock(LeagueService.class);
    port = mock(MatchSchedulingPort.class);
    when(leagueService.ensureActiveLeague(NOW)).thenReturn(LEAGUE);
    scheduler =
        new LeagueScheduler(
            new com.gnovoab.virtualsports.football.engine.testsupport.MutableClock(NOW),
            leagueService,
            port,
            new FixtureSchedule(90, 90));
  }

  @Test
  @DisplayName("creates the due fixture and progresses it under the creator lease")
  void createsAndProgressesFixture() {
    UUID token = UUID.randomUUID();
    when(port.createFixtureIfAbsent(any()))
        .thenReturn(new FixtureCreationResult(true, "vf-20261217-010", token));
    when(port.claimDueMatches(NOW)).thenReturn(List.of());

    scheduler.tick();

    ArgumentCaptor<FixtureCreationRequest> request =
        ArgumentCaptor.forClass(FixtureCreationRequest.class);
    verify(port).createFixtureIfAbsent(request.capture());
    org.assertj.core.api.Assertions.assertThat(request.getValue().leagueId())
        .isEqualTo(LEAGUE.id());
    org.assertj.core.api.Assertions.assertThat(request.getValue().competitionId())
        .isEqualTo("virtual-league-s1");
    org.assertj.core.api.Assertions.assertThat(request.getValue().competitionName())
        .isEqualTo("Virtual Soccer League — Slice 1");
    org.assertj.core.api.Assertions.assertThat(request.getValue().kickoff()).isEqualTo(KICKOFF);
    org.assertj.core.api.Assertions.assertThat(request.getValue().now()).isEqualTo(NOW);
    verify(port).renewLease("vf-20261217-010", token, NOW);
    verify(port).progress("vf-20261217-010", token, NOW);
    verify(port).releaseLease("vf-20261217-010", token);
  }

  @Test
  @DisplayName("skips progression for not-created, missing-series, or missing-token results")
  void skipsIncompleteCreationResults() {
    when(port.claimDueMatches(NOW)).thenReturn(List.of());
    for (FixtureCreationResult result :
        List.of(
            new FixtureCreationResult(false, "vf-1", UUID.randomUUID()),
            new FixtureCreationResult(true, null, UUID.randomUUID()),
            new FixtureCreationResult(true, "vf-1", null))) {
      org.mockito.Mockito.reset(port);
      when(port.createFixtureIfAbsent(any())).thenReturn(result);
      when(port.claimDueMatches(NOW)).thenReturn(List.of());

      scheduler.tick();

      verify(port, never()).progress(anyString(), any(), any());
      verify(port, never()).releaseLease(anyString(), any());
    }
  }

  @Test
  @DisplayName("claims due matches and progresses/releases each under its fresh lease token")
  void progressesClaimedMatches() {
    UUID token = UUID.randomUUID();
    when(port.createFixtureIfAbsent(any()))
        .thenReturn(new FixtureCreationResult(false, null, null));
    when(port.claimDueMatches(NOW)).thenReturn(List.of(new LeaseClaim("vf-claimed", token)));

    scheduler.tick();

    verify(port).renewLease("vf-claimed", token, NOW);
    verify(port).progress("vf-claimed", token, NOW);
    verify(port).releaseLease("vf-claimed", token);
  }

  @Test
  @DisplayName(
      "swallows lease-loss on progress and still releases; release DB failure is contained")
  void handlesLeaseLossAndReleaseFailure() {
    UUID token = UUID.randomUUID();
    when(port.createFixtureIfAbsent(any()))
        .thenReturn(new FixtureCreationResult(false, null, null));
    when(port.claimDueMatches(NOW)).thenReturn(List.of(new LeaseClaim("vf-claimed", token)));
    when(port.progress("vf-claimed", token, NOW)).thenThrow(new LeaseLostException("stale"));

    scheduler.tick();
    verify(port).releaseLease("vf-claimed", token);

    org.mockito.Mockito.reset(port);
    when(port.createFixtureIfAbsent(any()))
        .thenReturn(new FixtureCreationResult(false, null, null));
    when(port.claimDueMatches(NOW)).thenReturn(List.of(new LeaseClaim("vf-claimed", token)));
    org.mockito.Mockito.doReturn(true).when(port).progress("vf-claimed", token, NOW);
    doThrow(new DataAccessResourceFailureException("db down"))
        .when(port)
        .releaseLease("vf-claimed", token);

    scheduler.tick();
  }

  @Test
  @DisplayName("isolates a failing claim and still progresses/releases remaining claims")
  void isolatesFailingClaimAndProcessesOtherClaims() {
    UUID failToken = UUID.randomUUID();
    UUID okToken = UUID.randomUUID();
    when(port.createFixtureIfAbsent(any()))
        .thenReturn(new FixtureCreationResult(false, null, null));
    when(port.claimDueMatches(NOW))
        .thenReturn(
            List.of(new LeaseClaim("vf-fail", failToken), new LeaseClaim("vf-ok", okToken)));
    when(port.progress("vf-fail", failToken, NOW))
        .thenThrow(new DataAccessResourceFailureException("lock timeout"));

    scheduler.tick();

    verify(port).progress("vf-fail", failToken, NOW);
    verify(port).releaseLease("vf-fail", failToken);
    verify(port).renewLease("vf-ok", okToken, NOW);
    verify(port).progress("vf-ok", okToken, NOW);
    verify(port).releaseLease("vf-ok", okToken);
  }

  @Test
  @DisplayName("cold start near kickoff skips the imminent slot and creates the next due slot")
  void skipsImminentSlotOnColdStart() {
    Instant coldStart = Instant.parse("2026-12-17T13:29:30Z");
    Instant nextDue = Instant.parse("2026-12-17T13:30:00Z");
    com.gnovoab.virtualsports.football.engine.testsupport.MutableClock clock =
        new com.gnovoab.virtualsports.football.engine.testsupport.MutableClock(coldStart);
    LeagueService coldLeagueService = mock(LeagueService.class);
    MatchSchedulingPort coldPort = mock(MatchSchedulingPort.class);
    when(coldLeagueService.ensureActiveLeague(coldStart)).thenReturn(LEAGUE);
    when(coldLeagueService.ensureActiveLeague(nextDue)).thenReturn(LEAGUE);
    when(coldPort.claimDueMatches(coldStart)).thenReturn(List.of());
    when(coldPort.claimDueMatches(nextDue)).thenReturn(List.of());
    when(coldPort.createFixtureIfAbsent(any()))
        .thenReturn(new FixtureCreationResult(false, null, null));
    LeagueScheduler coldScheduler =
        new LeagueScheduler(clock, coldLeagueService, coldPort, new FixtureSchedule(90, 90));

    coldScheduler.tick();
    verify(coldPort, never()).createFixtureIfAbsent(any());

    clock.setInstant(nextDue);
    coldScheduler.tick();
    ArgumentCaptor<FixtureCreationRequest> request =
        ArgumentCaptor.forClass(FixtureCreationRequest.class);
    verify(coldPort).createFixtureIfAbsent(request.capture());
    org.assertj.core.api.Assertions.assertThat(request.getValue().kickoff())
        .isEqualTo(Instant.parse("2026-12-17T15:00:00Z"));
  }

  @Test
  @DisplayName("handles each fixture slot once and does not warn for an already-handled slot")
  void suppressesRepeatedFixtureCreationAndFalseWarning() {
    com.gnovoab.virtualsports.football.engine.testsupport.MutableClock clock =
        new com.gnovoab.virtualsports.football.engine.testsupport.MutableClock(NOW);
    LeagueService localLeagueService = mock(LeagueService.class);
    MatchSchedulingPort localPort = mock(MatchSchedulingPort.class);
    when(localLeagueService.ensureActiveLeague(any())).thenReturn(LEAGUE);
    when(localPort.createFixtureIfAbsent(any()))
        .thenReturn(new FixtureCreationResult(true, "vf-20261217-010", UUID.randomUUID()));
    when(localPort.claimDueMatches(any())).thenReturn(List.of());
    Logger logger = (Logger) LoggerFactory.getLogger(LeagueScheduler.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      LeagueScheduler localScheduler =
          new LeagueScheduler(clock, localLeagueService, localPort, new FixtureSchedule(90, 90));
      localScheduler.tick();
      clock.setInstant(NOW.plusSeconds(30));
      localScheduler.tick();
      clock.setInstant(NOW.plusSeconds(120));
      localScheduler.tick();
    } finally {
      logger.detachAppender(appender);
    }

    verify(localPort, times(1)).createFixtureIfAbsent(any());
    org.assertj.core.api.Assertions.assertThat(appender.list)
        .noneMatch(event -> event.getFormattedMessage().contains("Skipping imminent"));
  }

  @Test
  @DisplayName("propagates scheduler DB failures so the scheduled runner backs off")
  void propagatesTickFailures() {
    when(leagueService.ensureActiveLeague(NOW))
        .thenThrow(new DataAccessResourceFailureException("db down"));

    assertThatThrownBy(() -> scheduler.tick())
        .isInstanceOf(DataAccessResourceFailureException.class);
  }
}
