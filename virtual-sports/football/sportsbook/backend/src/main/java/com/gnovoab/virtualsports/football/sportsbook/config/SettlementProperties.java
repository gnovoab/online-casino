package com.gnovoab.virtualsports.football.sportsbook.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Settlement dispatcher, reconciliation sweeper and operational bound configuration. */
@ConfigurationProperties("football.settlement")
public record SettlementProperties(
    @DefaultValue("20") int batchSize,
    @DefaultValue("4") int workerConcurrency,
    @DefaultValue("60s") Duration leaseTtl,
    @DefaultValue("1000") long pollIntervalMs,
    @DefaultValue("5s") Duration retryBaseBackoff,
    @DefaultValue("900s") Duration retryMaxBackoff,
    @DefaultValue("1h") Duration warnAfter,
    @DefaultValue("20h") Duration haltBefore,
    @DefaultValue("30s,1m,2m,5m,15m") List<Duration> reconcileBackoff,
    @DefaultValue("60s") Duration reconcileLeaseTtl,
    @DefaultValue("20") int reconcileBatchSize) {

  public SettlementProperties {
    if (batchSize < 1 || batchSize > 1000) {
      throw new IllegalArgumentException("football.settlement.batch-size is out of range");
    }
    if (workerConcurrency < 1 || workerConcurrency > 64) {
      throw new IllegalArgumentException("football.settlement.worker-concurrency is out of range");
    }
    requirePositive(leaseTtl, "football.settlement.lease-ttl");
    if (pollIntervalMs < 1) {
      throw new IllegalArgumentException("football.settlement.poll-interval-ms must be positive");
    }
    requirePositive(retryBaseBackoff, "football.settlement.retry-base-backoff");
    requirePositive(retryMaxBackoff, "football.settlement.retry-max-backoff");
    if (retryMaxBackoff.compareTo(retryBaseBackoff) < 0) {
      throw new IllegalArgumentException(
          "football.settlement.retry-max-backoff must be >= retry-base-backoff");
    }
    requirePositive(warnAfter, "football.settlement.warn-after");
    requirePositive(haltBefore, "football.settlement.halt-before");
    if (haltBefore.compareTo(warnAfter) <= 0) {
      throw new IllegalArgumentException(
          "football.settlement.halt-before must be greater than warn-after");
    }
    if (reconcileBackoff == null || reconcileBackoff.isEmpty()) {
      throw new IllegalArgumentException("football.settlement.reconcile-backoff must not be empty");
    }
    reconcileBackoff = List.copyOf(reconcileBackoff);
    for (Duration delay : reconcileBackoff) {
      requirePositive(delay, "football.settlement.reconcile-backoff entry");
    }
    requirePositive(reconcileLeaseTtl, "football.settlement.reconcile-lease-ttl");
    if (reconcileBatchSize < 1 || reconcileBatchSize > 1000) {
      throw new IllegalArgumentException(
          "football.settlement.reconcile-batch-size is out of range");
    }
  }

  private static void requirePositive(Duration value, String name) {
    if (value == null || value.isZero() || value.isNegative()) {
      throw new IllegalArgumentException(name + " must be positive");
    }
  }
}
