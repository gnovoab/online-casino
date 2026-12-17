package com.gnovoab.virtualsports.football.sportsbook.feed;

import java.time.Instant;
import java.util.UUID;

/** Validated FIXTURE event (sequenceNumber = 1). */
public record FixtureEvent(
    int schemaVersion,
    UUID messageId,
    String seriesId,
    long sequenceNumber,
    Instant occurredAt,
    String competitionId,
    String competitionName,
    String homeTeam,
    String awayTeam,
    Instant kickoffAt)
    implements FeedEvent {

  @Override
  public FeedEventType eventType() {
    return FeedEventType.FIXTURE;
  }
}
