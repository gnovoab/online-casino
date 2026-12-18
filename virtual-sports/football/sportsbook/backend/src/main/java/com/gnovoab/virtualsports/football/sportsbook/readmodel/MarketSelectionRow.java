package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Persisted local selection/odds/TTL row. */
public record MarketSelectionRow(
    UUID id,
    String seriesId,
    String marketId,
    String marketName,
    String selectionCode,
    SelectionStatus status,
    BigDecimal oddsValue,
    long oddsVersion,
    Instant validUntil,
    long lastFeedSequence,
    Instant createdAt,
    Instant updatedAt) {}
