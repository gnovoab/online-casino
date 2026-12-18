package com.gnovoab.casino.slot.round.sweeper;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Multi-replica leased reconciliation sweeper configuration ({@code slot.sweeper.*}, architecture
 * §10). Disabled by default; activation is symmetric with {@code slot.wallet.enabled} (see {@code
 * WalletConfig}). When both features are enabled, startup also fails fast if {@code lease-duration}
 * is shorter than the configured wallet lookup/payout worst-case retry budget (see {@code
 * WalletProperties#sweeperLeaseFloor()}).
 */
@ConfigurationProperties(prefix = "slot.sweeper")
public class SweeperProperties {

  private boolean enabled;
  private Duration pollInterval = Duration.ofSeconds(30);
  private Duration leaseDuration = Duration.ofMinutes(5);
  private Duration wagerConfirmationWindow = Duration.ofSeconds(60);
  private int batchSize = SweeperSettings.DEFAULT_BATCH_SIZE;
  private int concurrency = SweeperSettings.DEFAULT_CONCURRENCY;

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public Duration getPollInterval() {
    return pollInterval;
  }

  public void setPollInterval(Duration pollInterval) {
    this.pollInterval = pollInterval;
  }

  public Duration getLeaseDuration() {
    return leaseDuration;
  }

  public void setLeaseDuration(Duration leaseDuration) {
    this.leaseDuration = leaseDuration;
  }

  public Duration getWagerConfirmationWindow() {
    return wagerConfirmationWindow;
  }

  public void setWagerConfirmationWindow(Duration wagerConfirmationWindow) {
    this.wagerConfirmationWindow = wagerConfirmationWindow;
  }

  public int getBatchSize() {
    return batchSize;
  }

  public void setBatchSize(int batchSize) {
    this.batchSize = batchSize;
  }

  public int getConcurrency() {
    return concurrency;
  }

  public void setConcurrency(int concurrency) {
    this.concurrency = concurrency;
  }

  public SweeperSettings toSettings() {
    if (pollInterval.isZero() || pollInterval.isNegative()) {
      throw new IllegalStateException("slot.sweeper.poll-interval must be positive");
    }
    if (leaseDuration.isZero() || leaseDuration.isNegative()) {
      throw new IllegalStateException("slot.sweeper.lease-duration must be positive");
    }
    if (wagerConfirmationWindow.isZero() || wagerConfirmationWindow.isNegative()) {
      throw new IllegalStateException("slot.sweeper.wager-confirmation-window must be positive");
    }
    if (batchSize < 1 || batchSize > SweeperSettings.MAX_BATCH_SIZE) {
      throw new IllegalStateException(
          "slot.sweeper.batch-size must be between 1 and " + SweeperSettings.MAX_BATCH_SIZE);
    }
    if (concurrency < 1 || concurrency > SweeperSettings.MAX_CONCURRENCY) {
      throw new IllegalStateException(
          "slot.sweeper.concurrency must be between 1 and " + SweeperSettings.MAX_CONCURRENCY);
    }
    return new SweeperSettings(leaseDuration, wagerConfirmationWindow, batchSize, concurrency);
  }
}
