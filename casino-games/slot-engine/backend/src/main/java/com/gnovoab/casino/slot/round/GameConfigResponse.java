package com.gnovoab.casino.slot.round;

import java.util.List;

/** Contract {@code GameConfigResponse} (openapi.yaml) built from the validated catalogs. */
public record GameConfigResponse(
    String gameId,
    String displayName,
    String description,
    String mathModelId,
    String mathVersion,
    String mechanicType,
    int targetRtpBps,
    long costInCredits,
    GridDimensions gridDimensions,
    List<PaylineDefinition> paylines,
    List<SymbolDefinition> symbols,
    List<PaytableView> paytable,
    List<Long> coinValuesMinorUnits,
    long defaultCoinValueMinorUnits,
    long minTotalBetMinorUnits,
    long maxTotalBetMinorUnits,
    long maxWinMultiplier,
    PresentationView presentation) {

  public record GridDimensions(int reelCount, List<Integer> reelHeights) {}

  public record PaylineDefinition(String paylineId, List<Integer> rows) {}

  public record SymbolDefinition(String id, String label, String role) {}

  public record PaytableView(String symbolId, int matchCount, String scope, long payInCredits) {}

  public record PresentationView(String theme, int stripPreviewPadding) {}
}
