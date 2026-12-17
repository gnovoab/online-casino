package com.gnovoab.virtualsports.football.engine.league;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("LeagueSchedulerRunner — scheduled tick invocation and failure containment")
class SchedulerRunnerTest {

  @Test
  @DisplayName("poll invokes tick and contains runtime failures")
  void pollInvokesTickAndContainsFailures() {
    LeagueScheduler scheduler = mock(LeagueScheduler.class);
    LeagueSchedulerRunner runner = new LeagueSchedulerRunner(scheduler);

    runner.poll();
    verify(scheduler).tick();

    doThrow(new IllegalStateException("boom")).when(scheduler).tick();
    runner.poll();
    verify(scheduler, org.mockito.Mockito.times(2)).tick();
  }
}
