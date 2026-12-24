package com.gnovoab.virtualsports.football.sportsbook.bet.reconciliation;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.CompetitionControlPort;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.CompetitionControlState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketSelectionRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketStateEvaluator;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementQueuePort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.LookupEntry;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Short guarded transactions for WAGER_UNKNOWN / stale PENDING_WAGER reconciliation. Resolution
 * lock order: matches FOR SHARE -> market_selections FOR SHARE -> bets FOR UPDATE -> outbox last.
 */
@Service
public class ReconcileTransactionService {

  private final BetStateMachine betStateMachine;
  private final MatchReadModelService readModel;
  private final MarketStateEvaluator evaluator;
  private final CompetitionControlPort competitionControl;
  private final SettlementQueuePort settlementQueue;
  private final SettlementProperties properties;

  public ReconcileTransactionService(
      BetStateMachine betStateMachine,
      MatchReadModelService readModel,
      MarketStateEvaluator evaluator,
      CompetitionControlPort competitionControl,
      SettlementQueuePort settlementQueue,
      SettlementProperties properties) {
    this.betStateMachine = betStateMachine;
    this.readModel = readModel;
    this.evaluator = evaluator;
    this.competitionControl = competitionControl;
    this.settlementQueue = settlementQueue;
    this.properties = properties;
  }

  @Transactional
  public List<BetRow> claim(Instant now, String owner) {
    return betStateMachine.claimReconcileCandidates(
        now,
        owner + ":" + UUID.randomUUID(),
        now.plus(properties.reconcileLeaseTtl()),
        properties.reconcileBatchSize());
  }

  @Transactional
  public boolean halt(BetRow claimed, Instant now) {
    UUID token = claimed.reconcileLeaseToken();
    if (token == null || betStateMachine.lockForUpdate(claimed.id()).isEmpty()) {
      return false;
    }
    return betStateMachine.markReconciliationRequiredFromReconcile(claimed.id(), token, now);
  }

  @Transactional
  public ResolutionStatus resolveConfirmed(
      BetRow claimed, LookupEntry entry, WalletCallContext context, Instant now) {
    UUID token = claimed.reconcileLeaseToken();
    if (token == null) {
      return ResolutionStatus.NOOP;
    }
    Optional<MatchRow> matchOpt = readModel.lockMatchForShare(claimed.seriesId());
    Optional<MarketSelectionRow> selectionOpt =
        readModel.lockSelectionForShare(claimed.selectionId());
    Optional<BetRow> betOpt = betStateMachine.lockForUpdate(claimed.id());
    if (betOpt.isEmpty()) {
      return ResolutionStatus.NOOP;
    }
    BetRow locked = betOpt.get();
    if ((locked.status() != BetStatus.PENDING_WAGER && locked.status() != BetStatus.WAGER_UNKNOWN)
        || locked.reconcileLeaseToken() == null
        || !locked.reconcileLeaseToken().equals(token)) {
      return ResolutionStatus.NOOP;
    }
    boolean withinDeadline = !now.isAfter(locked.finalizeDeadline());
    boolean valid =
        withinDeadline
            && matchOpt.isPresent()
            && selectionOpt.isPresent()
            && competitionControl.controlState(matchOpt.get().competitionId())
                == CompetitionControlState.ACTIVE
            && evaluator.evaluate(
                    matchOpt.get().quarantined(),
                    readModel.resultExists(locked.selectionId()),
                    selectionOpt.get().status(),
                    selectionOpt.get().validUntil(),
                    matchOpt.get().kickoffAt(),
                    now)
                == MarketState.OPEN;
    if (valid) {
      boolean opened =
          betStateMachine.markOpenFromReconcile(
              claimed.id(), token, entry.transactionId(), entry.balanceAfter(), now);
      return opened ? ResolutionStatus.OPEN : ResolutionStatus.NOOP;
    }
    boolean rejected =
        betStateMachine.markRejectedRefundPendingFromReconcile(claimed.id(), token, now);
    if (!rejected) {
      return ResolutionStatus.NOOP;
    }
    settlementQueue.enqueueRefund(
        claimed.id(), locked.playerId(), locked.stake(), RefundReason.REJECTED_WAGER, context, now);
    return ResolutionStatus.REJECTED_REFUND_PENDING;
  }

  @Transactional
  public ResolutionStatus resolveNotFound(BetRow claimed, Instant now) {
    UUID token = claimed.reconcileLeaseToken();
    if (token == null || betStateMachine.lockForUpdate(claimed.id()).isEmpty()) {
      return ResolutionStatus.NOOP;
    }
    boolean failed =
        betStateMachine.markFailedFromReconcile(claimed.id(), token, "WAGER_NOT_COMMITTED", now);
    return failed ? ResolutionStatus.FAILED : ResolutionStatus.NOOP;
  }

  @Transactional
  public ResolutionStatus reschedule(BetRow claimed, Instant now, String errorCode) {
    UUID token = claimed.reconcileLeaseToken();
    if (token == null || betStateMachine.lockForUpdate(claimed.id()).isEmpty()) {
      return ResolutionStatus.NOOP;
    }
    List<java.time.Duration> backoff = properties.reconcileBackoff();
    int index = Math.min(claimed.reconcileAttempts(), backoff.size() - 1);
    Instant nextAttemptAt = now.plus(backoff.get(index));
    boolean rescheduled =
        betStateMachine.rescheduleReconcile(
            claimed.id(), token, now, nextAttemptAt, claimed.reconcileAttempts() + 1);
    return rescheduled ? ResolutionStatus.RESCHEDULED : ResolutionStatus.NOOP;
  }
}
