package com.gnovoab.casino.slot.walletclient;

/**
 * Outbound casino wallet port consumed by the round saga (architecture §3). WI-SE-009 (#114)
 * replaces the Slice 1 placeholder bean with the real per-service RS256 Service JWT HTTP client,
 * Resilience4j {@code wallet-wager}/{@code wallet-payout}/{@code wallet-lookup} policies, sticky
 * {@code possiblyCommitted} retry classification, and read-only reconciliation lookup.
 *
 * <p>Contract for {@link #wager}: the implementation MUST call {@code beforeAttempt.allowAttempt()}
 * immediately before every WAGER HTTP send and before each retry attempt. If the guard returns
 * {@code false}, it MUST send nothing further and return {@link WagerOutcome.LeaseLost}; the round
 * service then re-reads persisted state without writing. The placeholder implementation has no
 * retry loop yet but preserves the same contract; WI-SE-009 implements the real retry loop against
 * this seam.
 */
public interface WalletPort {

  WagerOutcome wager(WagerCommand command, WagerAttemptGuard beforeAttempt);

  PayoutOutcome payout(PayoutCommand command);
}
