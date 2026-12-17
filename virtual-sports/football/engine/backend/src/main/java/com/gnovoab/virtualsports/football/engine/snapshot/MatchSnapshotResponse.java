package com.gnovoab.virtualsports.football.engine.snapshot;

import java.time.Instant;

/** Single-match snapshot response wrapper with read-time metadata. */
public record MatchSnapshotResponse(Instant generatedAt, MatchSnapshot snapshot) {}
