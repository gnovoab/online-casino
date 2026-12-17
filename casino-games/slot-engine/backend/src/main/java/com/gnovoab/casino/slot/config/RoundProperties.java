package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.round.RoundSettings;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Tunable saga lease/grace/retry timings for the round service. */
@ConfigurationProperties(prefix = "slot.rounds")
public class RoundProperties {

  private long syncWagerGraceSeconds = 120L;
  private long syncPayoutGraceSeconds = 60L;
  private long initialWagerBackoffSeconds = 30L;
  private int pollRetryAfterSeconds = 2;

  public long getSyncWagerGraceSeconds() {
    return syncWagerGraceSeconds;
  }

  public void setSyncWagerGraceSeconds(long syncWagerGraceSeconds) {
    this.syncWagerGraceSeconds = syncWagerGraceSeconds;
  }

  public long getSyncPayoutGraceSeconds() {
    return syncPayoutGraceSeconds;
  }

  public void setSyncPayoutGraceSeconds(long syncPayoutGraceSeconds) {
    this.syncPayoutGraceSeconds = syncPayoutGraceSeconds;
  }

  public long getInitialWagerBackoffSeconds() {
    return initialWagerBackoffSeconds;
  }

  public void setInitialWagerBackoffSeconds(long initialWagerBackoffSeconds) {
    this.initialWagerBackoffSeconds = initialWagerBackoffSeconds;
  }

  public int getPollRetryAfterSeconds() {
    return pollRetryAfterSeconds;
  }

  public void setPollRetryAfterSeconds(int pollRetryAfterSeconds) {
    this.pollRetryAfterSeconds = pollRetryAfterSeconds;
  }

  public RoundSettings toSettings() {
    if (syncWagerGraceSeconds <= 0
        || syncPayoutGraceSeconds <= 0
        || initialWagerBackoffSeconds <= 0
        || pollRetryAfterSeconds <= 0) {
      throw new IllegalStateException("slot.rounds timings must all be positive");
    }
    return new RoundSettings(
        Duration.ofSeconds(syncWagerGraceSeconds),
        Duration.ofSeconds(syncPayoutGraceSeconds),
        Duration.ofSeconds(initialWagerBackoffSeconds),
        pollRetryAfterSeconds);
  }
}
