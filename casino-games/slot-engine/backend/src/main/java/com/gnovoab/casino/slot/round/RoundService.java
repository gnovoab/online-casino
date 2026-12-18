package com.gnovoab.casino.slot.round;

import com.gnovoab.casino.slot.math.RngPort;
import com.gnovoab.casino.slot.math.config.GameCatalog;
import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.config.MathPackCatalog;
import com.gnovoab.casino.slot.math.kernel.BetContext;
import com.gnovoab.casino.slot.math.kernel.Evaluation;
import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import com.gnovoab.casino.slot.math.kernel.MathPack;
import com.gnovoab.casino.slot.math.kernel.SlotEvaluator;
import com.gnovoab.casino.slot.round.persistence.RoundCreationDecision;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.shared.ApiException;
import com.gnovoab.casino.slot.shared.FieldError;
import com.gnovoab.casino.slot.shared.RateLimitSnapshot;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.walletclient.PayoutCommand;
import com.gnovoab.casino.slot.walletclient.PayoutOutcome;
import com.gnovoab.casino.slot.walletclient.WagerCommand;
import com.gnovoab.casino.slot.walletclient.WagerOutcome;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Round create/replay/read orchestration (architecture §6/§8, ADR-SL-04). Executes the
 * lookup-before-conflict decision table, persists {@code INITIATED} before any wallet call, and
 * drives the minimal Slice 1 saga through the pluggable {@link WalletPort}.
 */
public final class RoundService {

  private static final Pattern GAME_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");
  private static final Pattern IDEMPOTENCY_KEY_PATTERN = Pattern.compile("^[!-~]{8,128}$");
  private static final Pattern UUID_PATTERN =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
  private static final String FAILURE_SELF_EXCLUDED = "SELF_EXCLUDED";
  private static final String FAILURE_INSUFFICIENT_FUNDS = "INSUFFICIENT_FUNDS";
  private static final String FAILURE_WAGER_NOT_COMMITTED = "WAGER_NOT_COMMITTED";

  private final GameCatalog gameCatalog;
  private final MathPackCatalog mathPackCatalog;
  private final SlotEvaluator evaluator;
  private final RngPort rngPort;
  private final WalletPort walletPort;
  private final RoundPersistence persistence;
  private final PlayerRateLimiter rateLimiter;
  private final Clock clock;
  private final SlotMetrics metrics;
  private final RoundSettings settings;

  public RoundService(
      GameCatalog gameCatalog,
      MathPackCatalog mathPackCatalog,
      SlotEvaluator evaluator,
      RngPort rngPort,
      WalletPort walletPort,
      RoundPersistence persistence,
      PlayerRateLimiter rateLimiter,
      Clock clock,
      SlotMetrics metrics,
      RoundSettings settings) {
    this.gameCatalog = gameCatalog;
    this.mathPackCatalog = mathPackCatalog;
    this.evaluator = evaluator;
    this.rngPort = rngPort;
    this.walletPort = walletPort;
    this.persistence = persistence;
    this.rateLimiter = rateLimiter;
    this.clock = clock;
    this.metrics = metrics;
    this.settings = settings;
  }

  public GameConfigResponse getConfig(String gameId) {
    validateGameIdFormat(gameId);
    GameDescriptor descriptor = requireDescriptor(gameId);
    MathPack pack = requireActivePack(descriptor).pack();
    long costInCredits = pack.evaluation().costInCredits();
    List<Long> coins = descriptor.betting().coinValuesMinorUnits();
    long minCoin = coins.stream().mapToLong(Long::longValue).min().orElseThrow();
    long maxCoin = coins.stream().mapToLong(Long::longValue).max().orElseThrow();
    List<GameConfigResponse.PaylineDefinition> paylines =
        pack.evaluation().paylines().stream()
            .map(payline -> new GameConfigResponse.PaylineDefinition(payline.id(), payline.rows()))
            .toList();
    List<GameConfigResponse.SymbolDefinition> symbols =
        pack.symbols().stream()
            .map(symbol ->
                new GameConfigResponse.SymbolDefinition(
                    symbol.id(), symbol.label(), symbol.role().name()))
            .toList();
    List<GameConfigResponse.PaytableView> paytable =
        pack.paytable().stream()
            .map(entry ->
                new GameConfigResponse.PaytableView(
                    entry.symbolId(),
                    entry.matchCount(),
                    entry.scope().name(),
                    entry.payInCredits()))
            .toList();
    return new GameConfigResponse(
        descriptor.gameId(),
        descriptor.displayName(),
        descriptor.description(),
        descriptor.mathModelRef().mathModelId(),
        descriptor.mathModelRef().activeVersion(),
        pack.mechanicType(),
        pack.targetRtpBps(),
        costInCredits,
        new GameConfigResponse.GridDimensions(
            pack.board().defaultReelHeights().size(), pack.board().defaultReelHeights()),
        paylines,
        symbols,
        paytable,
        coins,
        descriptor.betting().defaultCoinValueMinorUnits(),
        Math.multiplyExact(minCoin, costInCredits),
        Math.multiplyExact(maxCoin, costInCredits),
        descriptor.betting().maxWinMultiplier(),
        new GameConfigResponse.PresentationView(
            descriptor.presentation().themeKey(), descriptor.presentation().stripPreviewPadding()));
  }

  public RoundResponse getRound(UUID playerId, String gameId, String roundIdRaw) {
    validateGameIdFormat(gameId);
    UUID roundId = parseRoundId(roundIdRaw);
    GameRound round =
        persistence
            .findByIdAndPlayer(roundId, playerId, gameId)
            .orElseThrow(ApiException::roundNotFound);
    return RoundResponseMapper.toResponse(round);
  }

  public Optional<RoundResponse> getLatest(UUID playerId, String gameId) {
    validateGameIdFormat(gameId);
    requireDescriptor(gameId);
    return persistence.findLatest(playerId, gameId).map(RoundResponseMapper::toResponse);
  }

  public CreateRoundOutcome createRound(
      UUID playerId,
      String gameId,
      @Nullable String idempotencyKeyHeader,
      @Nullable String rawBody) {
    String metricGameId = "invalid";
    try {
      validateGameIdFormat(gameId);
      GameDescriptor descriptor = requireDescriptor(gameId);
      metricGameId = gameId;
      LoadedMathPack loadedPack = requireActivePack(descriptor);
      String idempotencyKey = validateIdempotencyKey(idempotencyKeyHeader);
      long coinValueMinorUnits = SpinRequestParser.parseCoinValueMinorUnits(rawBody);
      long totalBetMinorUnits = validateBet(descriptor, loadedPack.pack(), coinValueMinorUnits);
      String requestHash =
          CanonicalRequestHash.compute(gameId, coinValueMinorUnits, totalBetMinorUnits);
      PlayerRateLimiter.Decision rateDecision = rateLimiter.tryAcquire(playerId);
      if (!rateDecision.allowed()) {
        metrics.recordRateLimitRejected();
        throw ApiException.rateLimitExceeded(rateDecision.snapshot());
      }
      CreateRoundOutcome outcome =
          createOrExecute(
              playerId,
              gameId,
              idempotencyKey,
              requestHash,
              coinValueMinorUnits,
              totalBetMinorUnits,
              loadedPack,
              rateDecision.snapshot());
      metrics.recordRoundOutcome(metricGameId, outcome.round().status().name());
      return outcome;
    } catch (ApiException ex) {
      metrics.recordRoundOutcome(metricGameId, ex.errorCode().code());
      throw ex;
    }
  }

  private CreateRoundOutcome createOrExecute(
      UUID playerId,
      String gameId,
      String idempotencyKey,
      String requestHash,
      long coinValueMinorUnits,
      long totalBetMinorUnits,
      LoadedMathPack loadedPack,
      RateLimitSnapshot rateLimit) {
    String handlerId = "request-" + UUID.randomUUID();
    UUID syncToken = UUID.randomUUID();
    Instant now = clock.instant();
    Instant lockedUntil = now.plus(settings.syncWagerGrace());
    RoundCreationDecision decision;
    try {
      decision =
          persistence.createOrLookup(
              playerId,
              gameId,
              idempotencyKey,
              requestHash,
              coinValueMinorUnits,
              totalBetMinorUnits,
              now,
              lockedUntil,
              handlerId,
              syncToken);
    } catch (IllegalStateException ex) {
      throw ApiException.serviceUnavailable();
    }
    if (decision instanceof RoundCreationDecision.ActiveConflict) {
      throw ApiException.activeRoundInProgress();
    }
    if (decision instanceof RoundCreationDecision.Existing existing) {
      return replayExisting(existing.round(), requestHash, rateLimit);
    }
    if (decision instanceof RoundCreationDecision.Created created) {
      return runSaga(
          created.round(),
          playerId,
          gameId,
          coinValueMinorUnits,
          totalBetMinorUnits,
          loadedPack,
          syncToken,
          handlerId,
          rateLimit);
    }
    throw new IllegalStateException("Unhandled creation decision");
  }

  private CreateRoundOutcome replayExisting(
      GameRound round, String incomingRequestHash, RateLimitSnapshot rateLimit) {
    if (!round.requestHash().equals(incomingRequestHash)) {
      throw ApiException.idempotencyKeyConflict();
    }
    if (round.status() == RoundStatus.SETTLED
        || round.status() == RoundStatus.PAYOUT_PENDING
        || round.status() == RoundStatus.RECONCILIATION_REQUIRED) {
      return new CreateRoundOutcome(RoundResponseMapper.toResponse(round), 200, null, rateLimit);
    }
    if (round.status() == RoundStatus.INITIATED || round.status() == RoundStatus.WAGER_UNKNOWN) {
      throw ApiException.roundInProgress(
          round.id(), round.status(), settings.pollRetryAfterSeconds());
    }
    throw persistedFailure(round.failureCode());
  }

  private CreateRoundOutcome runSaga(
      GameRound round,
      UUID playerId,
      String gameId,
      long coinValueMinorUnits,
      long totalBetMinorUnits,
      LoadedMathPack loadedPack,
      UUID syncToken,
      String handlerId,
      RateLimitSnapshot rateLimit) {
    if (!persistence.isLeaseHeld(round.id(), syncToken, clock.instant())) {
      return mapPersistedAfterSaga(reload(round.id()), rateLimit);
    }
    WagerOutcome wagerOutcome =
        walletPort.wager(
            new WagerCommand(
                round.id(), playerId, gameId, totalBetMinorUnits, "wager:" + round.id()),
            () -> persistence.isLeaseHeld(round.id(), syncToken, clock.instant()));
    Instant now = clock.instant();
    if (wagerOutcome instanceof WagerOutcome.LeaseLost) {
      return mapPersistedAfterSaga(reload(round.id()), rateLimit);
    }
    if (wagerOutcome instanceof WagerOutcome.Confirmed confirmed) {
      return handleWagerConfirmed(
          round,
          playerId,
          gameId,
          coinValueMinorUnits,
          loadedPack,
          syncToken,
          handlerId,
          rateLimit,
          confirmed,
          now);
    }
    if (wagerOutcome instanceof WagerOutcome.PreCommitRejected rejected) {
      return handleWagerRejected(round, syncToken, rateLimit, rejected, now);
    }
    if (wagerOutcome instanceof WagerOutcome.Ambiguous) {
      int updated =
          persistence.markWagerUnknown(
              round.id(), syncToken, now, now.plus(settings.initialWagerBackoff()));
      if (updated == 0) {
        return mapPersistedAfterSaga(reload(round.id()), rateLimit);
      }
      return new CreateRoundOutcome(
          RoundResponseMapper.toResponse(reload(round.id())),
          202,
          settings.pollRetryAfterSeconds(),
          rateLimit);
    }
    throw new IllegalStateException("Unhandled wager outcome");
  }

  private CreateRoundOutcome handleWagerRejected(
      GameRound round,
      UUID syncToken,
      RateLimitSnapshot rateLimit,
      WagerOutcome.PreCommitRejected rejected,
      Instant now) {
    String failureCode;
    int failureHttpStatus;
    if (rejected.failure() == WagerOutcome.PreCommitFailure.SELF_EXCLUDED) {
      failureCode = FAILURE_SELF_EXCLUDED;
      failureHttpStatus = 403;
    } else if (rejected.failure() == WagerOutcome.PreCommitFailure.INSUFFICIENT_FUNDS) {
      failureCode = FAILURE_INSUFFICIENT_FUNDS;
      failureHttpStatus = 422;
    } else {
      failureCode = FAILURE_WAGER_NOT_COMMITTED;
      failureHttpStatus = 503;
    }
    int updated =
        persistence.markFailed(round.id(), syncToken, now, failureCode, failureHttpStatus);
    if (updated == 0) {
      return mapPersistedAfterSaga(reload(round.id()), rateLimit);
    }
    throw persistedFailure(failureCode);
  }

  private CreateRoundOutcome handleWagerConfirmed(
      GameRound round,
      UUID playerId,
      String gameId,
      long coinValueMinorUnits,
      LoadedMathPack loadedPack,
      UUID syncToken,
      String handlerId,
      RateLimitSnapshot rateLimit,
      WagerOutcome.Confirmed confirmed,
      Instant now) {
    Evaluation evaluation =
        evaluator.evaluate(loadedPack.pack(), new BetContext(coinValueMinorUnits), rngPort);
    long totalWinMinorUnits = evaluation.totalWinMinorUnits();
    String stepsJson = StepJsonCodec.toJson(evaluation.steps());
    String mathModelId = loadedPack.pack().mathModelId();
    String mathVersion = loadedPack.pack().version();
    String mathHash = loadedPack.mathHash();
    if (totalWinMinorUnits == 0L) {
      int updated =
          persistence.commitWagerConfirmedSettled(
              round.id(),
              syncToken,
              now,
              confirmed.balanceAfterMinorUnits(),
              0L,
              stepsJson,
              mathModelId,
              mathVersion,
              mathHash);
      if (updated == 0) {
        return mapPersistedAfterSaga(reload(round.id()), rateLimit);
      }
      return new CreateRoundOutcome(
          RoundResponseMapper.toResponse(reload(round.id())), 200, null, rateLimit);
    }
    Instant graceUntil = now.plus(settings.syncPayoutGrace());
    int updated =
        persistence.commitWagerConfirmedPayoutPending(
            round.id(),
            syncToken,
            now,
            confirmed.balanceAfterMinorUnits(),
            totalWinMinorUnits,
            stepsJson,
            mathModelId,
            mathVersion,
            mathHash,
            handlerId,
            graceUntil,
            graceUntil);
    if (updated == 0) {
      return mapPersistedAfterSaga(reload(round.id()), rateLimit);
    }
    PayoutOutcome payoutOutcome =
        walletPort.payout(
            new PayoutCommand(
                round.id(), playerId, gameId, totalWinMinorUnits, "payout:" + round.id()));
    Instant payoutNow = clock.instant();
    if (payoutOutcome instanceof PayoutOutcome.Confirmed payoutConfirmed) {
      persistence.settlePayout(
          round.id(), syncToken, payoutNow, payoutConfirmed.balanceAfterMinorUnits());
    } else if (payoutOutcome instanceof PayoutOutcome.TransientFailure) {
      persistence.releasePayoutTransient(
          round.id(), syncToken, payoutNow, payoutNow.plus(settings.initialWagerBackoff()));
    } else if (payoutOutcome instanceof PayoutOutcome.NonRetryable) {
      persistence.markReconciliationRequired(round.id(), syncToken, payoutNow);
    } else {
      throw new IllegalStateException("Unhandled payout outcome");
    }
    return new CreateRoundOutcome(
        RoundResponseMapper.toResponse(reload(round.id())), 200, null, rateLimit);
  }

  private CreateRoundOutcome mapPersistedAfterSaga(GameRound round, RateLimitSnapshot rateLimit) {
    if (round.status() == RoundStatus.SETTLED
        || round.status() == RoundStatus.PAYOUT_PENDING
        || round.status() == RoundStatus.RECONCILIATION_REQUIRED) {
      return new CreateRoundOutcome(RoundResponseMapper.toResponse(round), 200, null, rateLimit);
    }
    if (round.status() == RoundStatus.WAGER_UNKNOWN) {
      return new CreateRoundOutcome(
          RoundResponseMapper.toResponse(round), 202, settings.pollRetryAfterSeconds(), rateLimit);
    }
    if (round.status() == RoundStatus.INITIATED) {
      throw ApiException.roundInProgress(
          round.id(), round.status(), settings.pollRetryAfterSeconds());
    }
    throw persistedFailure(round.failureCode());
  }

  private GameRound reload(UUID roundId) {
    return persistence
        .findById(roundId)
        .orElseThrow(() -> new IllegalStateException("Persisted round not found"));
  }

  private static ApiException persistedFailure(@Nullable String failureCode) {
    if (FAILURE_SELF_EXCLUDED.equals(failureCode)) {
      return ApiException.selfExcluded();
    }
    if (FAILURE_INSUFFICIENT_FUNDS.equals(failureCode)) {
      return ApiException.insufficientFunds();
    }
    return ApiException.wagerNotCommitted();
  }

  private static void validateGameIdFormat(String gameId) {
    if (!GAME_ID_PATTERN.matcher(gameId).matches()) {
      throw ApiException.validation(
          "gameId must match ^[a-z0-9][a-z0-9-]{0,63}$.",
          List.of(new FieldError("gameId", "Invalid game identifier.")));
    }
  }

  private GameDescriptor requireDescriptor(String gameId) {
    return gameCatalog.find(gameId).orElseThrow(ApiException::gameNotFound);
  }

  private LoadedMathPack requireActivePack(GameDescriptor descriptor) {
    String mathModelId = descriptor.mathModelRef().mathModelId();
    String version = descriptor.mathModelRef().activeVersion();
    return mathPackCatalog
        .find(mathModelId, version)
        .orElseThrow(() ->
            new IllegalStateException(
                "Active math pack missing from validated catalog: " + mathModelId + "@" + version));
  }

  private static String validateIdempotencyKey(@Nullable String idempotencyKey) {
    if (idempotencyKey == null || !IDEMPOTENCY_KEY_PATTERN.matcher(idempotencyKey).matches()) {
      throw ApiException.validation(
          "Idempotency-Key header must be 8-128 printable non-whitespace ASCII characters.",
          List.of(new FieldError("Idempotency-Key", "Required; must match ^[!-~]{8,128}$.")));
    }
    return idempotencyKey;
  }

  private static long validateBet(
      GameDescriptor descriptor, MathPack pack, long coinValueMinorUnits) {
    List<Long> allowed = descriptor.betting().coinValuesMinorUnits();
    if (!allowed.contains(coinValueMinorUnits)) {
      throw ApiException.validation(
          "coinValueMinorUnits must be one of the game's allowed coin values.",
          List.of(new FieldError("coinValueMinorUnits", "Must be one of " + allowed + ".")));
    }
    return Math.multiplyExact(coinValueMinorUnits, pack.evaluation().costInCredits());
  }

  private static UUID parseRoundId(String roundIdRaw) {
    if (!UUID_PATTERN.matcher(roundIdRaw).matches()) {
      throw ApiException.validation(
          "roundId must be a valid UUID.",
          List.of(new FieldError("roundId", "Must be a valid UUID.")));
    }
    return UUID.fromString(roundIdRaw);
  }
}
