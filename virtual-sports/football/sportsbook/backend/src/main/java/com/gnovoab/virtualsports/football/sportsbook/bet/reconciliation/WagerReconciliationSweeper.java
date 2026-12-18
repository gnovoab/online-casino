package com.gnovoab.virtualsports.football.sportsbook.bet.reconciliation;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.LookupEntry;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.LookupOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletGameIds;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletLookupPort;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * WAGER_UNKNOWN / stale PENDING_WAGER sweeper. Claims due rows only after the placement lease
 * expired/absent and reconciles exclusively via the read-only ledger-entries lookup (never re-POSTs
 * /wagers). Bounds: 1h WARN, halt to RECONCILIATION_REQUIRED at 20h.
 */
@Component
@ConditionalOnProperty(
    name = "football.workers.enabled",
    havingValue = "true",
    matchIfMissing = true)
public class WagerReconciliationSweeper {

  private static final Logger LOG = LoggerFactory.getLogger(WagerReconciliationSweeper.class);

  private final ReconcileTransactionService transactionService;
  private final WalletLookupPort lookupPort;
  private final SettlementProperties properties;
  private final OpsAlert opsAlert;
  private final Clock clock;
  private final String owner = "reconcile-" + UUID.randomUUID();

  private final boolean schedulingEnabled;

  public WagerReconciliationSweeper(
      ReconcileTransactionService transactionService,
      WalletLookupPort lookupPort,
      SettlementProperties properties,
      OpsAlert opsAlert,
      Clock clock,
      @Value("${football.workers.scheduling-enabled:true}") boolean schedulingEnabled) {
    this.schedulingEnabled = schedulingEnabled;
    this.transactionService = transactionService;
    this.lookupPort = lookupPort;
    this.properties = properties;
    this.opsAlert = opsAlert;
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "${football.settlement.poll-interval-ms:1000}")
  public void scheduledSweep() {
    if (!schedulingEnabled) {
      return;
    }
    sweepOnce();
  }

  /** Claims and resolves one batch; returns number of claimed rows handled. */
  public int sweepOnce() {
    Instant now = clock.instant();
    List<BetRow> claimed = transactionService.claim(now, owner);
    int handled = 0;
    for (BetRow row : claimed) {
      try {
        process(row, now);
        handled++;
      } catch (RuntimeException ex) {
        LOG.warn("wager_reconcile_deferred error={}", ex.getClass().getSimpleName());
      }
    }
    return handled;
  }

  private void process(BetRow row, Instant now) {
    Duration age = Duration.between(row.createdAt(), now);
    if (age.compareTo(properties.haltBefore()) >= 0) {
      haltRow(row, now);
      return;
    }
    if (age.compareTo(properties.warnAfter()) >= 0) {
      opsAlert.warn("WAGER_RECONCILIATION_AGE_WARN", row.id().toString());
    }
    LookupOutcome outcome;
    try {
      outcome = lookupPort.lookupWager(row.playerId(), row.id(), WalletCallContext.empty());
    } catch (RuntimeException ex) {
      outcome = new LookupOutcome.Retryable("WALLET_UNAVAILABLE", null);
    }
    Instant resolutionNow = clock.instant();
    if (Duration.between(row.createdAt(), resolutionNow).compareTo(properties.haltBefore()) >= 0
        && !(outcome instanceof LookupOutcome.Found)
        && !(outcome instanceof LookupOutcome.NotFound)) {
      haltRow(row, resolutionNow);
      return;
    }
    switch (outcome) {
      case LookupOutcome.Found found -> handleFound(row, found.entry(), resolutionNow);
      case LookupOutcome.NotFound ignored -> transactionService.resolveNotFound(row, resolutionNow);
      case LookupOutcome.Retryable retryable -> {
        String code = retryable.errorCode() == null ? "WALLET_UNAVAILABLE" : retryable.errorCode();
        transactionService.reschedule(row, resolutionNow, code);
      }
      case LookupOutcome.Rejected rejected -> {
        opsAlert.warn("WAGER_LOOKUP_REJECTED", row.id().toString());
        transactionService.reschedule(row, resolutionNow, rejected.errorCode());
      }
    }
  }

  private void handleFound(BetRow row, LookupEntry entry, Instant now) {
    boolean verified =
        "WAGER".equals(entry.type())
            && entry.amount().compareTo(row.stake()) == 0
            && row.id().toString().equals(entry.externalReferenceId())
            && WalletGameIds.GAME_ID.equals(entry.gameId());
    if (!verified) {
      opsAlert.warn("WAGER_LOOKUP_MISMATCH", row.id().toString());
      transactionService.reschedule(row, now, "LOOKUP_MISMATCH");
      return;
    }
    transactionService.resolveConfirmed(row, entry, WalletCallContext.empty(), now);
  }

  private void haltRow(BetRow row, Instant now) {
    if (transactionService.halt(row, now)) {
      opsAlert.error("WAGER_RECONCILIATION_HALT_20H", row.id().toString());
    }
  }
}
