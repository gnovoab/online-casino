package com.gnovoab.virtualsports.football.sportsbook.walletclient;

import java.math.BigDecimal;
import java.util.UUID;

/** Port for outgoing ADR-006 PAYOUT calls; never forwards a player JWT. */
public interface WalletPayoutPort {

  WalletCreditOutcome payout(
      UUID playerId, UUID betId, BigDecimal amount, WalletCallContext context);
}
