package com.gnovoab.virtualsports.football.engine.snapshot;

import com.gnovoab.virtualsports.football.engine.match.SelectionResultValue;
import java.time.Instant;

/** Recorded selection result (insert-once, append-only, irreversible). */
public record SnapshotSelectionResult(
    SelectionResultValue result, boolean partial, Instant recordedAt, long sequenceNumber) {}
