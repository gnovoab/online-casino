package com.gnovoab.virtualsports.football.engine.odds;

import com.gnovoab.virtualsports.football.engine.match.MarketCatalog;
import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxEventType;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsContextInfo;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsEventPayload;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsMarket;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsSelection;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsSnapshotType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Builds deterministic pre-match odds snapshots and odds-version decisions. */
public final class OddsSnapshotFactory {

  public static final String CONTEXT_SNAPSHOT_CLASS = "pre-match";
  public static final String CONTEXT_PLAY_ROUND = "round-1";

  public OddsContextInfo info(String competitionId, String rngSeed) {
    return new OddsContextInfo(
        CONTEXT_SNAPSHOT_CLASS, competitionId, CONTEXT_PLAY_ROUND, "seed-" + rngSeed);
  }

  /**
   * Returns {@code currentVersion} when every selection's odds value is unchanged (exact decimal
   * comparison), otherwise increments the version exactly once.
   */
  public long nextVersion(
      long currentVersion, Map<String, BigDecimal> currentOddsBySelection, OddsQuote quote) {
    if (currentVersion < 1) {
      throw new IllegalArgumentException("currentVersion must be at least 1");
    }
    boolean changed = false;
    for (String code : MarketCatalog.SELECTION_CODES) {
      BigDecimal existing = currentOddsBySelection.get(code);
      changed = changed || existing == null || !OddsFormat.sameOdds(existing, quote.oddsFor(code));
    }
    return changed ? currentVersion + 1 : currentVersion;
  }

  public OddsEventPayload buildPayload(
      String seriesId,
      long sequenceNumber,
      String messageId,
      Instant occurredAt,
      Instant validUntil,
      long oddsVersion,
      OddsContextInfo info,
      List<OddsMarket> markets) {
    return new OddsEventPayload(
        1,
        messageId,
        seriesId,
        sequenceNumber,
        OutboxEventType.ODDS,
        occurredAt,
        OddsSnapshotType.PRE_MATCH,
        validUntil,
        oddsVersion,
        info,
        markets);
  }

  public List<OddsMarket> marketSnapshot(
      String marketCode, String name, MarketStatus marketStatus, List<SelectionOdds> selections) {
    List<OddsSelection> payloadSelections =
        selections.stream()
            .map(selection ->
                new OddsSelection(
                    selection.selectionCode(),
                    selection.status(),
                    OddsFormat.format(selection.odds())))
            .toList();
    return List.of(new OddsMarket(marketCode, name, marketStatus, payloadSelections));
  }

  public record SelectionOdds(String selectionCode, MarketStatus status, BigDecimal odds) {}
}
