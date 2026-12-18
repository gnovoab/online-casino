package com.gnovoab.casino.slot.round.sweeper;

import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import java.time.Duration;

/**
 * Validated sweeper timings and bounds (architecture §10). When wallet and sweeper are both
 * enabled, composition additionally enforces that {@code leaseDuration} covers the configured
 * wallet lookup/payout worst-case retry budget (see {@code SweeperConfig}).
 */
public record SweeperSettings(
    Duration leaseDuration, Duration wagerConfirmationWindow, int batchSize, int concurrency) {

  public static final int DEFAULT_BATCH_SIZE = 20;
  public static final int MAX_BATCH_SIZE = RoundPersistence.MAX_CLAIM_BATCH_SIZE;
  public static final int DEFAULT_CONCURRENCY = 4;
  public static final int MAX_CONCURRENCY = 16;

  public SweeperSettings {
    if (leaseDuration.isZero() || leaseDuration.isNegative()) {
      throw new IllegalStateException("slot.sweeper.lease-duration must be positive");
    }
    if (wagerConfirmationWindow.isZero() || wagerConfirmationWindow.isNegative()) {
      throw new IllegalStateException("slot.sweeper.wager-confirmation-window must be positive");
    }
    if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) {
      throw new IllegalStateException(
          "slot.sweeper.batch-size must be between 1 and " + MAX_BATCH_SIZE);
    }
    if (concurrency < 1 || concurrency > MAX_CONCURRENCY) {
      throw new IllegalStateException(
          "slot.sweeper.concurrency must be between 1 and " + MAX_CONCURRENCY);
    }
  }

  public static SweeperSettings defaults() {
    return new SweeperSettings(
        Duration.ofMinutes(5), Duration.ofSeconds(60), DEFAULT_BATCH_SIZE, DEFAULT_CONCURRENCY);
  }
}
