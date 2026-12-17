package com.gnovoab.virtualsports.football.engine.snapshot;

import java.time.Instant;
import java.util.List;

/** Paginated read-only response for currently active matches. */
public record ActiveMatchesSnapshotResponse(
    Instant generatedAt,
    List<MatchSnapshot> items,
    int page,
    int pageSize,
    long totalItems,
    int totalPages) {

  public ActiveMatchesSnapshotResponse {
    items = List.copyOf(items);
  }
}
