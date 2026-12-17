package com.gnovoab.virtualsports.football.sportsbook.bet;

import com.gnovoab.virtualsports.football.sportsbook.bet.persistence.BetsRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementQueuePort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Guarded bet state transitions and the single payout-amount calculation (stake x acceptedOdds
 * HALF_UP scale 2). Every mutation predicate checks the expected status and fencing lease token.
 */
@Component
public class BetStateMachine {

  private final BetsRepository bets;
  private final SettlementQueuePort settlementQueue;

  public BetStateMachine(BetsRepository bets, SettlementQueuePort settlementQueue) {
    this.bets = bets;
    this.settlementQueue = settlementQueue;
  }

  public BigDecimal computePayout(BigDecimal stake, BigDecimal acceptedOdds) {
    return stake.multiply(acceptedOdds).setScale(2, RoundingMode.HALF_UP);
  }

  public void insert(BetRow row) {
    bets.insert(row);
  }

  public Optional<BetRow> findByPlayerAndKey(UUID playerId, String clientKey) {
    return bets.findByPlayerIdAndClientKey(playerId, clientKey);
  }

  public Optional<BetRow> findById(UUID id) {
    return bets.findById(id);
  }

  public Optional<BetRow> findByIdAndPlayer(UUID id, UUID playerId) {
    return bets.findByIdAndPlayerId(id, playerId);
  }

  public Optional<BetRow> lockForUpdate(UUID id) {
    return bets.lockForUpdate(id);
  }

  public List<BetRow> lockOpenForSelectionOrdered(UUID selectionId) {
    return bets.lockOpenForSelectionOrdered(selectionId);
  }

  public List<BetRow> claimReconcileCandidates(
      Instant now, String leaseOwner, Instant lockedUntil, int batchSize) {
    return bets.claimReconcileCandidates(now, leaseOwner, lockedUntil, batchSize);
  }

  public boolean markOpenFromPending(
      UUID id,
      UUID placementToken,
      @Nullable UUID wagerTransactionId,
      @Nullable BigDecimal wagerBalanceAfter,
      Instant now) {
    return bets.markOpenFromPending(id, placementToken, wagerTransactionId, wagerBalanceAfter, now);
  }

  public boolean markRejectedRefundPendingFromPending(UUID id, UUID placementToken, Instant now) {
    return bets.markRejectedRefundPendingFromPending(id, placementToken, now);
  }

  public boolean markRejectedRefundPendingFromFailed(UUID id, Instant now) {
    return bets.markRejectedRefundPendingFromFailed(id, now);
  }

  public boolean markFailedFromPending(
      UUID id,
      UUID placementToken,
      String failureCode,
      @Nullable Integer failureHttpStatus,
      Instant now) {
    return bets.markFailedFromPending(id, placementToken, failureCode, failureHttpStatus, now);
  }

  public boolean markFailedFromReconcile(
      UUID id, UUID reconcileToken, String failureCode, Instant now) {
    return bets.markFailedFromReconcile(id, reconcileToken, failureCode, now);
  }

  public boolean markWagerUnknownFromPending(
      UUID id, UUID placementToken, Instant now, Instant reconcileNextAt) {
    return bets.markWagerUnknownFromPending(id, placementToken, now, reconcileNextAt);
  }

  public boolean markOpenFromReconcile(
      UUID id,
      UUID reconcileToken,
      @Nullable UUID wagerTransactionId,
      @Nullable BigDecimal wagerBalanceAfter,
      Instant now) {
    return bets.markOpenFromReconcile(
        id, reconcileToken, wagerTransactionId, wagerBalanceAfter, now);
  }

  public boolean markRejectedRefundPendingFromReconcile(UUID id, UUID reconcileToken, Instant now) {
    return bets.markRejectedRefundPendingFromReconcile(id, reconcileToken, now);
  }

  public boolean rescheduleReconcile(
      UUID id, UUID reconcileToken, Instant now, Instant nextAttemptAt, int attempts) {
    return bets.rescheduleReconcile(id, reconcileToken, now, nextAttemptAt, attempts);
  }

  public boolean markReconciliationRequiredFromReconcile(
      UUID id, UUID reconcileToken, Instant now) {
    return bets.markReconciliationRequiredFromReconcile(id, reconcileToken, now);
  }

  public boolean markReconciliationRequired(UUID id, Instant now) {
    return bets.markReconciliationRequired(id, now);
  }

  public boolean markSettledWon(UUID id, Instant now) {
    return bets.markSettledWon(id, now);
  }

  public boolean markSettledVoid(UUID id, Instant now) {
    return bets.markSettledVoid(id, now);
  }

  public boolean markRejectedRefunded(UUID id, Instant now) {
    return bets.markRejectedRefunded(id, now);
  }

  /**
   * Applies a RESULT outcome to matching OPEN bets (already locked FOR UPDATE ORDER BY id): WON
   * enqueues one PAYOUT, VOID enqueues one VOID REFUND, LOST enqueues nothing and makes zero wallet
   * calls.
   */
  public void settleOpenBetsForSelection(
      UUID selectionId, SelectionResultValue result, Instant now, WalletCallContext traceContext) {
    List<BetRow> openBets = bets.lockOpenForSelectionOrdered(selectionId);
    for (BetRow bet : openBets) {
      switch (result) {
        case WON -> {
          BigDecimal payout = computePayout(bet.stake(), bet.acceptedOdds());
          if (bets.markSettledFromOpen(
              bet.id(), BetStatus.SETTLED_WIN_PAYOUT_PENDING, payout, now)) {
            settlementQueue.enqueuePayout(bet.id(), bet.playerId(), payout, traceContext, now);
          }
        }
        case LOST -> bets.markSettledFromOpen(bet.id(), BetStatus.SETTLED_LOST, null, now);
        case VOID -> {
          if (bets.markSettledFromOpen(
              bet.id(), BetStatus.SETTLED_VOID_REFUND_PENDING, null, now)) {
            settlementQueue.enqueueRefund(
                bet.id(), bet.playerId(), bet.stake(), RefundReason.VOID, traceContext, now);
          }
        }
        default -> throw new IllegalStateException("Unsupported selection result");
      }
    }
  }
}
