package com.gnovoab.virtualsports.football.engine.league;

import java.time.Clock;
import java.time.Instant;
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
  private static final long MAX_RETRY_DELAY_MS = 30_000L;

  private final LeagueScheduler scheduler;
  private final SchedulerProperties properties;
  private final Clock clock;
  private int consecutiveFailures;
  private Instant nextAttemptAt = Instant.MIN;

  public LeagueSchedulerRunner(
      LeagueScheduler scheduler, SchedulerProperties properties, Clock clock) {
    this.scheduler = scheduler;
    this.properties = properties;
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "${engine.scheduler.poll-interval-ms:1000}")
  public void poll() {
    Instant now = clock.instant();
    if (now.isBefore(nextAttemptAt)) {
      return;
    }
    try {
      scheduler.tick();
      consecutiveFailures = 0;
      nextAttemptAt = Instant.MIN;
    } catch (RuntimeException ex) {
      consecutiveFailures++;
      long delayMs = retryDelayMs();
      nextAttemptAt = now.plusMillis(delayMs);
      LOG.warn(
          "Scheduler tick skipped after failure cause={} attempts={} nextRetryInMs={}",
          ex.getClass().getSimpleName(),
          consecutiveFailures,
          delayMs);
    }
  }

  private long retryDelayMs() {
    long delayMs = Math.min(MAX_RETRY_DELAY_MS, properties.pollIntervalMs());
    for (int attempt = 1;
        attempt < consecutiveFailures && delayMs < MAX_RETRY_DELAY_MS;
        attempt++) {
      delayMs = Math.min(MAX_RETRY_DELAY_MS, delayMs * 2);
    }
    return delayMs;
  }
}
