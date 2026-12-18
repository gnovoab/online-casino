package com.gnovoab.casino.slot.round.saga;

import com.gnovoab.casino.slot.round.GameRound;

/**
 * Outcome of a guarded transition: {@code applied} is false when the guarded update matched zero
 * rows (lease lost or already resolved), in which case {@code round} is the re-read persisted state
 * and must never be overwritten.
 */
public record GuardedTransition(boolean applied, GameRound round) {}
