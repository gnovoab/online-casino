package com.gnovoab.virtualsports.football.engine.league;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Single-league scheduler and lease tuning (`engine.scheduler.*`), disabled unless enabled. */
@ConfigurationProperties("engine.scheduler")
public record SchedulerProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("engine-local") String replicaId,
    @DefaultValue("90") long matchDurationMinutes,
    @DefaultValue("90") long fixtureLeadMinutes,
    @DefaultValue("30") long leaseTtlSeconds,
    @DefaultValue("30") long oddsRefreshSeconds,
    @DefaultValue("60") long oddsValiditySeconds,
    @DefaultValue("10") int claimBatchSize,
    @DefaultValue("1000") long pollIntervalMs) {

  public SchedulerProperties {
    if (replicaId == null || replicaId.isBlank() || replicaId.length() > 128) {
      throw new IllegalArgumentException("engine.scheduler.replica-id must be 1..128 chars");
    }
    if (matchDurationMinutes <= 0) {
      throw new IllegalArgumentException(
          "engine.scheduler.match-duration-minutes must be positive");
    }
    if (fixtureLeadMinutes <= 0 || fixtureLeadMinutes > matchDurationMinutes) {
      throw new IllegalArgumentException("fixture-lead-minutes must be 1..match-duration-minutes");
    }
    if (leaseTtlSeconds <= 0) {
      throw new IllegalArgumentException("engine.scheduler.lease-ttl-seconds must be positive");
    }
    if (oddsRefreshSeconds <= 0) {
      throw new IllegalArgumentException("engine.scheduler.odds-refresh-seconds must be positive");
    }
    if (oddsValiditySeconds <= 0) {
      throw new IllegalArgumentException("engine.scheduler.odds-validity-seconds must be positive");
    }
    if (claimBatchSize < 1 || claimBatchSize > 100) {
      throw new IllegalArgumentException("engine.scheduler.claim-batch-size must be 1..100");
    }
    if (pollIntervalMs < 1 || pollIntervalMs > 10_000) {
      throw new IllegalArgumentException("poll-interval-ms must be between 1 and 10000");
    }
  }
}
