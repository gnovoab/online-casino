package com.gnovoab.virtualsports.football.engine.snapshot;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** Current selection state in a consistent match snapshot; result is omitted while absent. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SnapshotSelection(
    String selectionCode,
    MarketStatus status,
    String odds,
    long oddsVersion,
    Instant validUntil,
    @Nullable SnapshotSelectionResult result) {}
