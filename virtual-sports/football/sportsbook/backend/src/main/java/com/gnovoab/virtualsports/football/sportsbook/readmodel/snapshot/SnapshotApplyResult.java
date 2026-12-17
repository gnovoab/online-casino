package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

/** Result of a monotonic snapshot apply transaction. */
public record SnapshotApplyResult(boolean applied, long lastAppliedSequence, boolean quarantined) {}
