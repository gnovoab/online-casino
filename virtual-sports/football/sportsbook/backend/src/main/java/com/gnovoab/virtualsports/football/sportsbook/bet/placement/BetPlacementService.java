package com.gnovoab.virtualsports.football.sportsbook.bet.placement;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetQueryService;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlaceBetRequest;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlacementDisposition;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlacementResult;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelQueryService;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WagerOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletWagerPort;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * Non-transactional placement orchestrator: Phase 1 pre-check TX -> Phase 2 wallet WAGER outside
 * any DB transaction -> Phase 3 finalize barrier TX. Handles idempotent replay and concurrent
 * duplicate unique-race recovery without a second wallet call.
 */
@Service
public class BetPlacementService {

  private final PlacementTransactionService transactionService;
  private final BetStateMachine betStateMachine;
  private final WalletWagerPort walletWagerPort;
  private final BetQueryService betQueryService;
  private final Clock clock;

  public BetPlacementService(
      PlacementTransactionService transactionService,
      BetStateMachine betStateMachine,
      WalletWagerPort walletWagerPort,
      BetQueryService betQueryService,
      Clock clock) {
    this.transactionService = transactionService;
    this.betStateMachine = betStateMachine;
    this.walletWagerPort = walletWagerPort;
    this.betQueryService = betQueryService;
    this.clock = clock;
  }

  public PlacementResult place(
      UUID playerId, String clientKey, PlaceBetRequest request, WalletCallContext context) {
    String requestHash = requestHash(request);
    PreCheckResult preCheck;
    try {
      preCheck = transactionService.preCheckAndInsert(playerId, clientKey, requestHash, request);
    } catch (DuplicateKeyException duplicate) {
      Optional<BetRow> winner = betStateMachine.findByPlayerAndKey(playerId, clientKey);
      if (winner.isEmpty()) {
        throw duplicate;
      }
      preCheck = new PreCheckResult.Existing(winner.get());
    }
    if (preCheck instanceof PreCheckResult.Existing existing) {
      return replayExisting(playerId, existing.bet());
    }
    PreCheckResult.Created created = (PreCheckResult.Created) preCheck;
    BetRow bet = created.bet();
    WagerOutcome outcome = walletWagerPort.wager(playerId, bet.id(), bet.stake(), context);
    return switch (outcome) {
      case WagerOutcome.Confirmed confirmed -> {
        FinalizeStatus finalizeStatus =
            transactionService.finalizeConfirmedWager(
                bet.id(),
                created.placementToken(),
                confirmed.transactionId(),
                confirmed.balanceAfter(),
                context);
        PlacementDisposition disposition =
            finalizeStatus.status() == BetStatus.OPEN
                ? PlacementDisposition.CREATED
                : PlacementDisposition.PENDING;
        yield new PlacementResult(disposition, betQueryService.getBet(playerId, bet.id()));
      }
      case WagerOutcome.Rejected rejected ->
          handleRejected(playerId, bet, created.placementToken(), rejected);
      case WagerOutcome.Ambiguous ignored -> {
        boolean moved =
            transactionService.markWagerUnknownFromPending(bet.id(), created.placementToken());
        if (!moved) {
          BetRow current = betStateMachine.findById(bet.id()).orElse(bet);
          if (current.status() == BetStatus.FAILED) {
            throw persistedFailure(current);
          }
        }
        yield new PlacementResult(
            PlacementDisposition.PENDING, betQueryService.getBet(playerId, bet.id()));
      }
    };
  }

  private PlacementResult handleRejected(
      UUID playerId, BetRow bet, UUID placementToken, WagerOutcome.Rejected rejected) {
    boolean persisted =
        transactionService.markFailedFromPending(
            bet.id(), placementToken, rejected.failureCode(), rejected.httpStatus());
    if (persisted) {
      throw new SportsbookApiException(rejected.errorCode());
    }
    BetRow current = betStateMachine.findById(bet.id()).orElse(bet);
    if (current.status() == BetStatus.FAILED) {
      throw persistedFailure(current);
    }
    return new PlacementResult(
        PlacementDisposition.PENDING, betQueryService.getBet(playerId, bet.id()));
  }

  private PlacementResult replayExisting(UUID playerId, BetRow existing) {
    if (existing.status() == BetStatus.FAILED) {
      Integer failureHttpStatus = existing.failureHttpStatus();
      if (failureHttpStatus != null) {
        throw persistedFailure(existing);
      }
    }
    return new PlacementResult(
        PlacementDisposition.REPLAYED, betQueryService.getBet(playerId, existing.id()));
  }

  private static SportsbookApiException persistedFailure(BetRow row) {
    String code = row.failureCode();
    if (code != null) {
      for (SportsbookErrorCode candidate : SportsbookErrorCode.values()) {
        if (candidate.name().equals(code)
            && (candidate == SportsbookErrorCode.SELF_EXCLUDED
                || candidate == SportsbookErrorCode.INSUFFICIENT_FUNDS
                || candidate == SportsbookErrorCode.WAGER_REJECTED
                || candidate == SportsbookErrorCode.SERVICE_UNAVAILABLE)) {
          return new SportsbookApiException(candidate);
        }
      }
    }
    Integer status = row.failureHttpStatus();
    if (status != null) {
      if (status == 403) {
        return new SportsbookApiException(SportsbookErrorCode.SELF_EXCLUDED);
      }
      if (status == 503) {
        return new SportsbookApiException(SportsbookErrorCode.SERVICE_UNAVAILABLE);
      }
      return new SportsbookApiException(SportsbookErrorCode.WAGER_REJECTED);
    }
    return new SportsbookApiException(SportsbookErrorCode.WAGER_REJECTED);
  }

  /** Canonical SHA-256 request hash: same key + same canonical payload replays idempotently. */
  public static String requestHash(PlaceBetRequest request) {
    String canonical =
        request.seriesId()
            + "\n"
            + request.marketId()
            + "\n"
            + request.selectionCode()
            + "\n"
            + request.stake().setScale(2, RoundingMode.UNNECESSARY).toPlainString()
            + "\n"
            + MatchReadModelQueryService.formatOdds(request.expectedOdds())
            + "\n"
            + request.oddsVersion();
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 unavailable", ex);
    }
  }

  /** Test/diagnostic helper: current instant from the injected Clock. */
  Instant now() {
    return clock.instant();
  }
}
