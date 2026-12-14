package com.gnovoab.casino.player.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SelfExclusionDuration Unit Tests")
class SelfExclusionDurationTest {

  private static final Instant STARTS_AT = Instant.parse("2026-12-11T10:35:00Z");

  @Test
  @DisplayName("Temporary durations add calendar months/years in UTC")
  void computeExpiresAtTemporaryDurations() {
    assertThat(SelfExclusionDuration.SIX_MONTHS.computeExpiresAt(STARTS_AT))
        .isEqualTo(Instant.parse("2027-06-11T10:35:00Z"));
    assertThat(SelfExclusionDuration.ONE_YEAR.computeExpiresAt(STARTS_AT))
        .isEqualTo(Instant.parse("2027-12-11T10:35:00Z"));
    assertThat(SelfExclusionDuration.TWO_YEARS.computeExpiresAt(STARTS_AT))
        .isEqualTo(Instant.parse("2028-12-11T10:35:00Z"));
    assertThat(SelfExclusionDuration.FIVE_YEARS.computeExpiresAt(STARTS_AT))
        .isEqualTo(Instant.parse("2031-12-11T10:35:00Z"));
  }

  @Test
  @DisplayName("PERMANENT duration maps expiresAt to null")
  void computeExpiresAtPermanentReturnsNull() {
    assertThat(SelfExclusionDuration.PERMANENT.computeExpiresAt(STARTS_AT)).isNull();
  }
}
