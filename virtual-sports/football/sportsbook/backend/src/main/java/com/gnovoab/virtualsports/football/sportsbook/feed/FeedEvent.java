package com.gnovoab.virtualsports.football.sportsbook.feed;

import java.time.Instant;
import java.util.UUID;

/** Common validated feed event envelope. */
public sealed interface FeedEvent permits FixtureEvent, OddsEvent, ResultEvent {

  int schemaVersion();

  UUID messageId();

  String seriesId();

  long sequenceNumber();

  FeedEventType eventType();

  Instant occurredAt();
}
