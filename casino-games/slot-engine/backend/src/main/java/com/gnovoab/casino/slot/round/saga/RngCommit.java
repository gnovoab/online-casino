package com.gnovoab.casino.slot.round.saga;

import com.gnovoab.casino.slot.round.GameRound;

/**
 * Single-commit RNG result. {@code totalWinMinorUnits} carries the evaluated win only when {@code
 * applied} is true (drives a synchronous payout); a zero-row guarded update returns {@code 0L} so a
 * discarded unpersisted evaluation is never exposed.
 */
public record RngCommit(boolean applied, GameRound round, long totalWinMinorUnits) {}
