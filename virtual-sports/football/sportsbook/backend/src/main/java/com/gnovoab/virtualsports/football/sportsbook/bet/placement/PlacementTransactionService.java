package com.gnovoab.virtualsports.football.sportsbook.bet.placement;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlaceBetRequest;
import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.config.WalletProperties;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.CompetitionControlPort;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.CompetitionControlState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketSelectionRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketStateEvaluator;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementQueuePort;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional phases of two-phase bet placement: Phase 1 pre-check/insert PENDING_WAGER and Phase
 * 3 finalize barrier (matches FOR SHARE -> market_selections FOR SHARE -> bets FOR UPDATE -> outbox
 * insert last). Never performs HTTP or holds a transaction across HTTP.
 */
@Service
public class PlacementTransactionService {

  private final MatchReadModelService readModel;
  private final CompetitionControlPort competitionControl;
  private final MarketStateEvaluator evaluator;
  private final BetStateMachine betStateMachine;
  private final SettlementQueuePort settlementQueue;
  private final WalletProperties walletProperties;
  private final SettlementProperties settlementProperties;
  private final OpsAlert opsAlert;
  private final Clock clock;

  public PlacementTransactionService(
      MatchReadModelService readModel,
      CompetitionControlPort competitionControl,
      MarketStateEvaluator evaluator,
      BetStateMachine betStateMachine,
      SettlementQueuePort settlementQueue,
      WalletProperties walletProperties,
      SettlementProperties settlementProperties,
      OpsAlert opsAlert,
      Clock clock) {
    this.readModel = readModel;
    this.competitionControl = competitionControl;
    this.evaluator = evaluator;
    this.betStateMachine = betStateMachine;
    this.settlementQueue = settlementQueue;
    this.walletProperties = walletProperties;
    this.settlementProperties = settlementProperties;
    this.opsAlert = opsAlert;
    this.clock = clock;
  }

  @Transactional
  public PreCheckResult preCheckAndInsert(
      UUID playerId, String clientKey, String requestHash, PlaceBetRequest request) {
    Instant now = clock.instant();
    Optional<BetRow> existing = betStateMachine.findByPlayerAndKey(playerId, clientKey);
    if (existing.isPresent()) {
      if (!existing.get().requestHash().equals(requestHash)) {
        throw new SportsbookApiException(SportsbookErrorCode.IDEMPOTENCY_KEY_CONFLICT);
      }
      return new PreCheckResult.Existing(existing.get());
    }
    MatchRow match =
        readModel
            .findMatch(request.seriesId())
            .orElseThrow(() -> new SportsbookApiException(SportsbookErrorCode.MATCH_NOT_FOUND));
    if (competitionControl.controlState(match.competitionId()) != CompetitionControlState.ACTIVE) {
      throw new SportsbookApiException(SportsbookErrorCode.ODDS_SUSPENDED);
    }
    Optional<MarketSelectionRow> selectionOpt =
        readModel.findSelection(request.seriesId(), request.marketId(), request.selectionCode());
    if (selectionOpt.isEmpty()) {
      if (readModel.marketExists(request.seriesId(), request.marketId())) {
        throw new SportsbookApiException(SportsbookErrorCode.SELECTION_NOT_FOUND);
      }
      throw new SportsbookApiException(SportsbookErrorCode.MARKET_NOT_FOUND);
    }
    MarketSelectionRow selection = selectionOpt.get();
    boolean resultExists = readModel.resultExists(selection.id());
    MarketState state =
        evaluator.evaluate(
            match.quarantined(),
            resultExists,
            selection.status(),
            selection.validUntil(),
            match.kickoffAt(),
            now);
    switch (state) {
      case QUARANTINED -> throw new SportsbookApiException(SportsbookErrorCode.MATCH_QUARANTINED);
      case RESULT_CLOSED -> throw new SportsbookApiException(SportsbookErrorCode.RESULT_CLOSED);
      case ODDS_SUSPENDED -> throw new SportsbookApiException(SportsbookErrorCode.ODDS_SUSPENDED);
      case TTL_EXPIRED -> throw new SportsbookApiException(SportsbookErrorCode.ODDS_EXPIRED);
      case OPEN -> {
        // continue to odds match
      }
      default -> throw new IllegalStateException("Unhandled market state");
    }
    if (selection.oddsVersion() != request.oddsVersion()
        || request.expectedOdds().compareTo(selection.oddsValue()) != 0) {
      throw new SportsbookApiException(SportsbookErrorCode.ODDS_MISMATCH);
    }
    UUID betId = UUID.randomUUID();
    UUID placementToken = UUID.randomUUID();
    BetRow bet =
        new BetRow(
            betId,
            playerId,
            request.seriesId(),
            selection.id(),
            request.marketId(),
            request.selectionCode(),
            request.stake(),
            selection.oddsValue(),
            selection.oddsVersion(),
            request.expectedOdds(),
            clientKey,
            requestHash,
            BetStatus.PENDING_WAGER,
            null,
            null,
            null,
            null,
            null,
            now.plus(walletProperties.finalizeWindow()),
            "placement-handler",
            placementToken,
            now.plus(walletProperties.inFlightGrace()),
            null,
            0,
            null,
            null,
            null,
            now,
            now);
    betStateMachine.insert(bet);
    return new PreCheckResult.Created(bet, placementToken);
  }

  @Transactional
  public FinalizeStatus finalizeConfirmedWager(
      UUID betId,
      UUID placementToken,
      @Nullable UUID wagerTransactionId,
      @Nullable BigDecimal wagerBalanceAfter,
      WalletCallContext traceContext) {
    Instant now = clock.instant();
    BetRow snapshot =
        betStateMachine
            .findById(betId)
            .orElseThrow(() -> new IllegalStateException("Bet row missing for finalize"));
    // Global lock order: matches FOR SHARE -> market_selections FOR SHARE -> bets FOR UPDATE.
    Optional<MatchRow> matchOpt = readModel.lockMatchForShare(snapshot.seriesId());
    Optional<MarketSelectionRow> selectionOpt =
        readModel.lockSelectionForShare(snapshot.selectionId());
    BetRow locked =
        betStateMachine
            .lockForUpdate(betId)
            .orElseThrow(() -> new IllegalStateException("Bet row missing for finalize"));
    switch (locked.status()) {
      case PENDING_WAGER -> {
        if (locked.placementLeaseToken() == null
            || !locked.placementLeaseToken().equals(placementToken)) {
          return reconciliationRequired(betId, now);
        }
        boolean valid =
            matchOpt.isPresent()
                && selectionOpt.isPresent()
                && evaluator.evaluate(
                        matchOpt.get().quarantined(),
                        readModel.resultExists(locked.selectionId()),
                        selectionOpt.get().status(),
                        selectionOpt.get().validUntil(),
                        matchOpt.get().kickoffAt(),
                        now)
                    == MarketState.OPEN
                && competitionControl.controlState(matchOpt.get().competitionId())
                    == CompetitionControlState.ACTIVE;
        if (valid) {
          boolean opened =
              betStateMachine.markOpenFromPending(
                  betId, placementToken, wagerTransactionId, wagerBalanceAfter, now);
          if (!opened) {
            return reconciliationRequired(betId, now);
          }
          return new FinalizeStatus(BetStatus.OPEN);
        }
        boolean rejected =
            betStateMachine.markRejectedRefundPendingFromPending(betId, placementToken, now);
        if (!rejected) {
          return reconciliationRequired(betId, now);
        }
        settlementQueue.enqueueRefund(
            betId,
            locked.playerId(),
            locked.stake(),
            RefundReason.REJECTED_WAGER,
            traceContext,
            now);
        return new FinalizeStatus(BetStatus.REJECTED_REFUND_PENDING);
      }
      case FAILED -> {
        boolean moved = betStateMachine.markRejectedRefundPendingFromFailed(betId, now);
        if (moved) {
          settlementQueue.enqueueRefund(
              betId,
              locked.playerId(),
              locked.stake(),
              RefundReason.REJECTED_WAGER,
              traceContext,
              now);
          return new FinalizeStatus(BetStatus.REJECTED_REFUND_PENDING);
        }
        BetRow reread = betStateMachine.findById(betId).orElse(locked);
        return new FinalizeStatus(reread.status());
      }
      case REJECTED_REFUND_PENDING, REJECTED_REFUNDED -> {
        return new FinalizeStatus(locked.status());
      }
      case OPEN,
          SETTLED_WIN_PAYOUT_PENDING,
          SETTLED_WON,
          SETTLED_LOST,
          SETTLED_VOID_REFUND_PENDING,
          SETTLED_VOID -> {
        return new FinalizeStatus(locked.status());
      }
      case RECONCILIATION_REQUIRED, WAGER_UNKNOWN -> {
        return reconciliationRequired(betId, now);
      }
      default -> {
        return reconciliationRequired(betId, now);
      }
    }
  }

  private FinalizeStatus reconciliationRequired(UUID betId, Instant now) {
    betStateMachine.markReconciliationRequired(betId, now);
    opsAlert.error("PLACEMENT_CONFIRMED_AFTER_STATUS_CHANGE", betId.toString());
    return new FinalizeStatus(BetStatus.RECONCILIATION_REQUIRED);
  }

  @Transactional
  public boolean markFailedFromPending(
      UUID betId, UUID placementToken, String failureCode, int failureHttpStatus) {
    Instant now = clock.instant();
    betStateMachine.lockForUpdate(betId);
    return betStateMachine.markFailedFromPending(
        betId, placementToken, failureCode, failureHttpStatus, now);
  }

  @Transactional
  public boolean markWagerUnknownFromPending(UUID betId, UUID placementToken) {
    Instant now = clock.instant();
    betStateMachine.lockForUpdate(betId);
    Instant nextReconcile = now.plus(settlementProperties.reconcileBackoff().get(0));
    return betStateMachine.markWagerUnknownFromPending(betId, placementToken, now, nextReconcile);
  }
}
