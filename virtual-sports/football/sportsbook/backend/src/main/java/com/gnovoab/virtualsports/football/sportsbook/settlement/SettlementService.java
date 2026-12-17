package com.gnovoab.virtualsports.football.sportsbook.settlement;

import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Implements enqueue within the caller's transition transaction (no HTTP, no Kafka). */
@Service
public class SettlementService implements SettlementQueuePort {

  private final SettlementOutboxRepository outbox;

  public SettlementService(SettlementOutboxRepository outbox) {
    this.outbox = outbox;
  }

  @Override
  public boolean enqueuePayout(
      UUID betId, UUID playerId, BigDecimal amount, WalletCallContext traceContext, Instant now) {
    return outbox.insertIfAbsent(
        new SettlementOutboxRow(
            UUID.randomUUID(),
            betId,
            playerId,
            OutboxOperation.PAYOUT,
            null,
            amount,
            "payout:" + betId,
            OutboxStatus.PENDING,
            0,
            now,
            null,
            null,
            null,
            null,
            traceContext.traceParent(),
            traceContext.traceState(),
            traceContext.correlationId(),
            now,
            null));
  }

  @Override
  public boolean enqueueRefund(
      UUID betId,
      UUID playerId,
      BigDecimal amount,
      RefundReason reason,
      WalletCallContext traceContext,
      Instant now) {
    return outbox.insertIfAbsent(
        new SettlementOutboxRow(
            UUID.randomUUID(),
            betId,
            playerId,
            OutboxOperation.REFUND,
            reason,
            amount,
            "refund:" + betId,
            OutboxStatus.PENDING,
            0,
            now,
            null,
            null,
            null,
            null,
            traceContext.traceParent(),
            traceContext.traceState(),
            traceContext.correlationId(),
            now,
            null));
  }
}
