package com.gnovoab.virtualsports.football.sportsbook.feed;

import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Validated RESULT event carrying typed WON/LOST/VOID selection outcomes. */
public record ResultEvent(
    int schemaVersion,
    UUID messageId,
    String seriesId,
    long sequenceNumber,
    Instant occurredAt,
    List<SelectionOutcome> results)
    implements FeedEvent {

  public ResultEvent {
    results = List.copyOf(results);
  }

  @Override
  public FeedEventType eventType() {
    return FeedEventType.RESULT;
  }

  public record SelectionOutcome(
      String marketId, String selectionCode, SelectionResultValue result, boolean partial) {}
}
