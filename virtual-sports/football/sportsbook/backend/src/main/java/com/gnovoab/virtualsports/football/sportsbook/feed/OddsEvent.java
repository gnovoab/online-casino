package com.gnovoab.virtualsports.football.sportsbook.feed;

import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Validated pre-match ODDS full-market snapshot event. */
public record OddsEvent(
    int schemaVersion,
    UUID messageId,
    String seriesId,
    long sequenceNumber,
    Instant occurredAt,
    Instant validUntil,
    long oddsVersion,
    List<MarketSnapshot> markets)
    implements FeedEvent {

  public OddsEvent {
    markets = List.copyOf(markets);
  }

  @Override
  public FeedEventType eventType() {
    return FeedEventType.ODDS;
  }

  public record MarketSnapshot(
      String marketId, String name, SelectionStatus status, List<SelectionSnapshot> selections) {
    public MarketSnapshot {
      selections = List.copyOf(selections);
    }
  }

  public record SelectionSnapshot(String selectionCode, SelectionStatus status, BigDecimal odds) {}
}
