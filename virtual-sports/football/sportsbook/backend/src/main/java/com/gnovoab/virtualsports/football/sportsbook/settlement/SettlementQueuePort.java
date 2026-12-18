package com.gnovoab.virtualsports.football.sportsbook.settlement;

import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Enqueues durable wallet settlement intents inside the caller's transition transaction. */
public interface SettlementQueuePort {

  boolean enqueuePayout(
      UUID betId, UUID playerId, BigDecimal amount, WalletCallContext traceContext, Instant now);

  boolean enqueueRefund(
      UUID betId,
      UUID playerId,
      BigDecimal amount,
      RefundReason reason,
      WalletCallContext traceContext,
      Instant now);
}
