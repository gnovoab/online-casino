package com.gnovoab.virtualsports.football.sportsbook.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class RetryAfterTest {

  @Test
  void parsesDeltaSecondsAndRejectsInvalidOrNegativeValues() {
    assertThat(RetryAfter.parseSeconds(null)).isNull();
    assertThat(RetryAfter.parseSeconds("")).isNull();
    assertThat(RetryAfter.parseSeconds("   ")).isNull();
    assertThat(RetryAfter.parseSeconds("abc")).isNull();
    assertThat(RetryAfter.parseSeconds("-1")).isNull();
    assertThat(RetryAfter.parseSeconds("0")).isZero();
    assertThat(RetryAfter.parseSeconds(" 7 ")).isEqualTo(7);
    assertThat(RetryAfter.parseSeconds("2147483648")).isEqualTo(Integer.MAX_VALUE);
    assertThat(RetryAfter.parseSeconds("99999999999999999999")).isNull();
  }

  @Test
  void clampsRequestsToConfiguredMaxBackoffAndIgnoresNonPositiveValues() {
    assertThat(RetryAfter.clamp(null, Duration.ofSeconds(5))).isNull();
    assertThat(RetryAfter.clamp(0, Duration.ofSeconds(5))).isNull();
    assertThat(RetryAfter.clamp(-3, Duration.ofSeconds(5))).isNull();
    assertThat(RetryAfter.clamp(2, Duration.ofSeconds(5))).isEqualTo(Duration.ofSeconds(2));
    assertThat(RetryAfter.clamp(999_999, Duration.ofSeconds(5))).isEqualTo(Duration.ofSeconds(5));
    assertThat(RetryAfter.clamp(Integer.MAX_VALUE, Duration.ofMillis(200)))
        .isEqualTo(Duration.ofMillis(200));
    assertThat(RetryAfter.clamp(1, Duration.ofMillis(2))).isEqualTo(Duration.ofMillis(2));
  }
}
