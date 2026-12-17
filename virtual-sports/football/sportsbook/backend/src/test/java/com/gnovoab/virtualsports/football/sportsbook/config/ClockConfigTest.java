package com.gnovoab.virtualsports.football.sportsbook.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Sportsbook ClockConfig")
class ClockConfigTest {

  @Test
  @DisplayName("provides a UTC system Clock")
  void providesUtcSystemClock() {
    Clock clock = new ClockConfig().clock();

    assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);
    assertThat(clock.instant())
        .isBetween(Instant.now().minusSeconds(5), Instant.now().plusSeconds(5));
  }
}
