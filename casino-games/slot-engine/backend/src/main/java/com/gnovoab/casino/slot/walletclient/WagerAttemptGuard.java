package com.gnovoab.casino.slot.walletclient;

/**
 * Pre-attempt WAGER lease fence (ADR-SL-02/§8.3). Implementations MUST invoke {@link
 * #allowAttempt()} immediately before every WAGER HTTP send and every retry attempt; when it
 * returns {@code false}, nothing may be sent and the attempt must terminate with {@link
 * WagerOutcome.LeaseLost}.
 */
@FunctionalInterface
public interface WagerAttemptGuard {

  boolean allowAttempt();
}
