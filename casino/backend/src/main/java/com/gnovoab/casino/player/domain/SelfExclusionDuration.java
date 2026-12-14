package com.gnovoab.casino.player.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.ZoneOffset;
import org.jspecify.annotations.Nullable;

@Schema(description = "Self-exclusion duration")
public enum SelfExclusionDuration {
  SIX_MONTHS,
  ONE_YEAR,
  TWO_YEARS,
  FIVE_YEARS,
  PERMANENT;

  public @Nullable Instant computeExpiresAt(Instant startsAt) {
    return switch (this) {
      case SIX_MONTHS -> startsAt.atOffset(ZoneOffset.UTC).plusMonths(6).toInstant();
      case ONE_YEAR -> startsAt.atOffset(ZoneOffset.UTC).plusYears(1).toInstant();
      case TWO_YEARS -> startsAt.atOffset(ZoneOffset.UTC).plusYears(2).toInstant();
      case FIVE_YEARS -> startsAt.atOffset(ZoneOffset.UTC).plusYears(5).toInstant();
      case PERMANENT -> null;
    };
  }
}
