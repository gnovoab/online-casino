package com.gnovoab.virtualsports.football.sportsbook.walletclient;

import java.math.BigDecimal;
import java.util.UUID;

/** Port for outgoing ADR-007 REFUND calls; never forwards a player JWT. */
public interface WalletRefundPort {

  WalletCreditOutcome refund(
      UUID playerId, UUID betId, BigDecimal amount, RefundReason reason, WalletCallContext context);
}
