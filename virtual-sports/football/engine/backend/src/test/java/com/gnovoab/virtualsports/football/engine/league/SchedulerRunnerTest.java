package com.gnovoab.virtualsports.football.engine.league;

import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.gnovoab.virtualsports.football.engine.testsupport.MutableClock;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName(
    "LeagueSchedulerRunner — scheduled tick invocation, failure containment, capped backoff")
class SchedulerRunnerTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");

  private static SchedulerProperties properties(long pollIntervalMs) {
    return new SchedulerProperties(false, "engine-local", 90, 90, 30, 30, 60, 10, pollIntervalMs);
  }

  @Test
  @DisplayName("poll invokes tick and contains runtime failures with capped exponential backoff")
  void pollInvokesTickAndBacksOffAfterFailures() {
    MutableClock clock = new MutableClock(T0);
    LeagueScheduler scheduler = mock(LeagueScheduler.class);
    doThrow(new IllegalStateException("boom")).when(scheduler).tick();
    LeagueSchedulerRunner runner = new LeagueSchedulerRunner(scheduler, properties(10_000), clock);

    runner.poll();
    verify(scheduler, times(1)).tick();
    clock.setInstant(T0.plusMillis(9_999));
    runner.poll();
    verify(scheduler, times(1)).tick();

    clock.setInstant(T0.plusMillis(10_000));
    runner.poll();
    verify(scheduler, times(2)).tick();
    clock.setInstant(T0.plusMillis(30_000));
    runner.poll();
    verify(scheduler, times(3)).tick();
    clock.setInstant(T0.plusMillis(60_000));
    runner.poll();
    verify(scheduler, times(4)).tick();
    clock.setInstant(T0.plusMillis(90_000));
    runner.poll();
    verify(scheduler, times(5)).tick();

    doNothing().when(scheduler).tick();
    clock.setInstant(T0.plusMillis(120_000));
    runner.poll();
    verify(scheduler, times(6)).tick();
    runner.poll();
    verify(scheduler, times(7)).tick();
  }

  @Test
  @DisplayName("poll propagates success without backoff")
  void pollInvokesTickOnSuccess() {
    LeagueScheduler scheduler = mock(LeagueScheduler.class);
    LeagueSchedulerRunner runner =
        new LeagueSchedulerRunner(scheduler, properties(1_000), new MutableClock(T0));

    runner.poll();
    runner.poll();

    verify(scheduler, times(2)).tick();
  }
}
