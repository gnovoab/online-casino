package com.gnovoab.casino.slot.round;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Maps persisted domain rows to contract {@link RoundResponse} DTOs without fabricating money. */
public final class RoundResponseMapper {

  public static final String CURRENCY = "PLAY";

  private RoundResponseMapper() {}

  public static RoundResponse toResponse(GameRound round) {
    return new RoundResponse(
        round.id(),
        round.gameId(),
        round.status(),
        round.mathModelId(),
        round.mathVersion(),
        round.mathHash(),
        minorToDecimal(round.totalBetMinorUnits()),
        minorToNullableDecimal(round.totalWinMinorUnits()),
        minorToNullableDecimal(round.balanceAfterWagerMinorUnits()),
        minorToNullableDecimal(round.balanceAfterPayoutMinorUnits()),
        CURRENCY,
        parseSteps(round.stepsJson()),
        round.createdAt(),
        round.settledAt());
  }

  private static @Nullable BigDecimal minorToNullableDecimal(@Nullable Long minor) {
    return minor == null ? null : minorToDecimal(minor);
  }

  private static BigDecimal minorToDecimal(long minor) {
    return BigDecimal.valueOf(minor, 2);
  }

  private static @Nullable List<Map<String, Object>> parseSteps(@Nullable String stepsJson) {
    return stepsJson == null ? null : StepJsonCodec.fromJson(stepsJson);
  }
}
