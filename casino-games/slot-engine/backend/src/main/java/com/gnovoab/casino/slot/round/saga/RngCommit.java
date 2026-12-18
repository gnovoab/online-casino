package com.gnovoab.casino.slot.round.saga;

import com.gnovoab.casino.slot.round.GameRound;

/** Single-commit RNG result carrying the evaluated win used to drive a synchronous payout. */
public record RngCommit(boolean applied, GameRound round, long totalWinMinorUnits) {}
