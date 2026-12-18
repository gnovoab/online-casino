package com.gnovoab.casino.slot.round.sweeper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SweeperProperties/SweeperSettings — §10 defaults and bounded validation")
class SweeperPropertiesTest {

  @Test
  @DisplayName(
      "Defaults are disabled with poll 30s, lease 5m, window 60s, bounded batch/concurrency")
  void defaultsMatchArchitectureSection10() {
    SweeperProperties properties = new SweeperProperties();
    assertThat(properties.isEnabled()).isFalse();
    properties.setEnabled(true);
    assertThat(properties.isEnabled()).isTrue();
    assertThat(properties.getPollInterval()).isEqualTo(Duration.ofSeconds(30));
    assertThat(properties.getLeaseDuration()).isEqualTo(Duration.ofMinutes(5));
    assertThat(properties.getWagerConfirmationWindow()).isEqualTo(Duration.ofSeconds(60));
    assertThat(properties.getBatchSize()).isEqualTo(20);
    assertThat(properties.getConcurrency()).isEqualTo(4);
    SweeperSettings settings = properties.toSettings();
    assertThat(settings.leaseDuration()).isEqualTo(Duration.ofMinutes(5));
    assertThat(settings.wagerConfirmationWindow()).isEqualTo(Duration.ofSeconds(60));
    assertThat(settings.batchSize()).isEqualTo(20);
    assertThat(settings.concurrency()).isEqualTo(4);
  }

  @Test
  @DisplayName("Minimum valid boundaries (batch 1, concurrency 1) are accepted")
  void minimumValidBoundsAccepted() {
    SweeperProperties properties = new SweeperProperties();
    properties.setBatchSize(1);
    properties.setConcurrency(1);
    properties.setPollInterval(Duration.ofSeconds(1));
    properties.setLeaseDuration(Duration.ofSeconds(1));
    properties.setWagerConfirmationWindow(Duration.ofSeconds(1));
    SweeperSettings settings = properties.toSettings();
    assertThat(settings.batchSize()).isEqualTo(1);
    assertThat(settings.concurrency()).isEqualTo(1);
    assertThat(new SweeperSettings(Duration.ofSeconds(1), Duration.ofSeconds(1), 1, 1))
        .isEqualTo(settings);
  }

  @Test
  @DisplayName("Invalid timings and out-of-range batch/concurrency fail fast")
  void invalidConfigurationFailsFast() {
    SweeperProperties poll = new SweeperProperties();
    poll.setPollInterval(Duration.ZERO);
    assertThatThrownBy(poll::toSettings).hasMessageContaining("poll-interval");

    SweeperProperties pollNegative = new SweeperProperties();
    pollNegative.setPollInterval(Duration.ofSeconds(-1));
    assertThatThrownBy(pollNegative::toSettings).hasMessageContaining("poll-interval");

    SweeperProperties lease = new SweeperProperties();
    lease.setLeaseDuration(Duration.ZERO);
    assertThatThrownBy(lease::toSettings).hasMessageContaining("lease-duration");
    lease.setLeaseDuration(Duration.ofSeconds(-1));
    assertThatThrownBy(lease::toSettings).hasMessageContaining("lease-duration");

    SweeperProperties window = new SweeperProperties();
    window.setWagerConfirmationWindow(Duration.ZERO);
    assertThatThrownBy(window::toSettings).hasMessageContaining("wager-confirmation-window");
    window.setWagerConfirmationWindow(Duration.ofSeconds(-1));
    assertThatThrownBy(window::toSettings).hasMessageContaining("wager-confirmation-window");

    SweeperProperties batch = new SweeperProperties();
    batch.setBatchSize(0);
    assertThatThrownBy(batch::toSettings).hasMessageContaining("batch-size");
    batch.setBatchSize(SweeperSettings.MAX_BATCH_SIZE + 1);
    assertThatThrownBy(batch::toSettings).hasMessageContaining("batch-size");

    SweeperProperties concurrency = new SweeperProperties();
    concurrency.setConcurrency(0);
    assertThatThrownBy(concurrency::toSettings).hasMessageContaining("concurrency");
    concurrency.setConcurrency(SweeperSettings.MAX_CONCURRENCY + 1);
    assertThatThrownBy(concurrency::toSettings).hasMessageContaining("concurrency");
  }

  @Test
  @DisplayName("SweeperSettings record validates direct construction bounds")
  void settingsRecordValidatesBounds() {
    assertThatThrownBy(() -> new SweeperSettings(Duration.ZERO, Duration.ofSeconds(60), 20, 4))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("lease-duration");
    assertThatThrownBy(
            () -> new SweeperSettings(Duration.ofSeconds(-1), Duration.ofSeconds(60), 20, 4))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("lease-duration");
    assertThatThrownBy(() -> new SweeperSettings(Duration.ofMinutes(5), Duration.ZERO, 20, 4))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("wager-confirmation-window");
    assertThatThrownBy(
            () -> new SweeperSettings(Duration.ofMinutes(5), Duration.ofSeconds(-1), 20, 4))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("wager-confirmation-window");
    assertThatThrownBy(
            () -> new SweeperSettings(Duration.ofMinutes(5), Duration.ofSeconds(60), 0, 4))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("batch-size");
    assertThatThrownBy(
            () -> new SweeperSettings(Duration.ofMinutes(5), Duration.ofSeconds(60), 101, 4))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("batch-size");
    assertThatThrownBy(
            () -> new SweeperSettings(Duration.ofMinutes(5), Duration.ofSeconds(60), 20, 0))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("concurrency");
    assertThatThrownBy(
            () -> new SweeperSettings(Duration.ofMinutes(5), Duration.ofSeconds(60), 20, 99))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("concurrency");
    assertThat(SweeperSettings.defaults().concurrency())
        .isEqualTo(SweeperSettings.DEFAULT_CONCURRENCY);
  }
}
