package com.gnovoab.casino.slot.walletclient;

/**
 * Outbound casino wallet port consumed by the round saga (architecture §3). WI-SE-009 (#114)
 * replaces the Slice 1 placeholder bean with the real per-service RS256 Service JWT HTTP client,
 * Resilience4j {@code wallet-wager}/{@code wallet-payout}/{@code wallet-lookup} policies, sticky
 * {@code possiblyCommitted} retry classification, and read-only reconciliation lookup.
 */
public interface WalletPort {

  WagerOutcome wager(WagerCommand command);

  PayoutOutcome payout(PayoutCommand command);
}
