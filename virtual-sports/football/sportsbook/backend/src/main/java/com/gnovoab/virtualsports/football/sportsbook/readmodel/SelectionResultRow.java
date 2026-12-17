package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import java.time.Instant;
import java.util.UUID;

/** Insert-once append-only selection result row. */
public record SelectionResultRow(
    UUID selectionId,
    SelectionResultValue result,
    boolean partial,
    Instant recordedAt,
    long sequenceNumber,
    UUID messageId) {}
