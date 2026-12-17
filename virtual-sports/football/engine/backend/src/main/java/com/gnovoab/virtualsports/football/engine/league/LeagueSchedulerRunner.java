package com.gnovoab.virtualsports.football.engine.league;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Scheduled driver for the single-league scheduler (disabled unless enabled explicitly). */
@Component
@ConditionalOnProperty(prefix = "engine.scheduler", name = "enabled", havingValue = "true")
public final class LeagueSchedulerRunner {

  private static final Logger LOG = LoggerFactory.getLogger(LeagueSchedulerRunner.class);

  private final LeagueScheduler scheduler;

  public LeagueSchedulerRunner(LeagueScheduler scheduler) {
    this.scheduler = scheduler;
  }

  @Scheduled(fixedDelayString = "${engine.scheduler.poll-interval-ms:1000}")
  public void poll() {
    try {
      scheduler.tick();
    } catch (RuntimeException ex) {
      LOG.warn("Scheduler tick skipped after failure: {}", ex.getClass().getSimpleName());
    }
  }
}
