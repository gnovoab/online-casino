package com.gnovoab.casino.slot.walletclient;

/**
 * Outbound casino wallet port consumed by the round saga (architecture §3). Outside default {@code
 * slot.wallet.enabled=false}, {@link #wager} must call {@code beforeAttempt.allowAttempt()}
 * immediately before every WAGER send/retry; denial sends nothing and returns {@link
 * WagerOutcome.LeaseLost}.
 */
public interface WalletPort {

  WagerOutcome wager(WagerCommand command, WagerAttemptGuard beforeAttempt);

  PayoutOutcome payout(PayoutCommand command);

  LookupOutcome lookupWager(WagerLookupCommand command);
}
