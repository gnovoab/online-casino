package com.gnovoab.casino.slot.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.slot.math.config.GameCatalog;
import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.config.MathCatalog;
import com.gnovoab.casino.slot.math.config.MathPackCatalog;
import com.gnovoab.casino.slot.math.kernel.BettingConfig;
import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import com.gnovoab.casino.slot.math.kernel.MathModelRef;
import com.gnovoab.casino.slot.math.kernel.PaylineSlotEvaluator;
import com.gnovoab.casino.slot.math.kernel.PresentationConfig;
import com.gnovoab.casino.slot.math.kernel.SlotEvaluator;
import com.gnovoab.casino.slot.round.persistence.RoundCreationDecision;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.round.saga.RoundSaga;
import com.gnovoab.casino.slot.shared.ApiErrorCode;
import com.gnovoab.casino.slot.shared.ApiException;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.testsupport.ControllableRng;
import com.gnovoab.casino.slot.testsupport.MutableClock;
import com.gnovoab.casino.slot.testsupport.TestMathCatalog;
import com.gnovoab.casino.slot.walletclient.PayoutCommand;
import com.gnovoab.casino.slot.walletclient.PayoutOutcome;
import com.gnovoab.casino.slot.walletclient.WagerAttemptGuard;
import com.gnovoab.casino.slot.walletclient.WagerCommand;
import com.gnovoab.casino.slot.walletclient.WagerOutcome;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("RoundService — config, validation, idempotency decision table & saga orchestration")
class RoundServiceTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");
  private static final String GAME_ID = "classic-3reel";
  private static final String KEY = "idem-key-0001";
  private static final String BODY = "{\"coinValueMinorUnits\":20}";
  private static final String HASH = CanonicalRequestHash.compute(GAME_ID, 20L, 100L);

  private final MathCatalog catalog = TestMathCatalog.catalog();
  private final GameCatalog gameCatalog = catalog.games();
  private final MathPackCatalog mathPackCatalog = catalog.packs();
  private final SlotEvaluator evaluator = new PaylineSlotEvaluator();
  private final LoadedMathPack loadedPack =
      mathPackCatalog.find("classic-3reel", "1.0.0").orElseThrow();

  private MutableClock clock;
  private ControllableRng rng;
  private WalletPort walletPort;
  private RoundPersistence persistence;
  private SimpleMeterRegistry meterRegistry;
  private SlotMetrics metrics;

  @BeforeEach
  void setUp() {
    clock = new MutableClock(T0);
    rng = new ControllableRng();
    rng.resetLosing();
    walletPort = mock(WalletPort.class);
    persistence = mock(RoundPersistence.class);
    meterRegistry = new SimpleMeterRegistry();
    metrics = new SlotMetrics(meterRegistry);
  }

  private RoundService service() {
    return service(new PlayerRateLimiter(clock, 120));
  }

  private RoundSaga saga() {
    return new RoundSaga(persistence, evaluator, rng, clock);
  }

  private RoundService service(PlayerRateLimiter limiter) {
    return new RoundService(
        gameCatalog,
        mathPackCatalog,
        walletPort,
        persistence,
        saga(),
        limiter,
        clock,
        metrics,
        new RoundSettings(
            Duration.ofSeconds(120), Duration.ofSeconds(60), Duration.ofSeconds(30), 2));
  }

  private static GameRound round(
      UUID id,
      UUID playerId,
      String key,
      String hash,
      RoundStatus status,
      @Nullable String failureCode,
      @Nullable Integer failureHttpStatus) {
    return new GameRound(
        id,
        playerId,
        GAME_ID,
        key,
        hash,
        status,
        20L,
        100L,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        failureCode,
        failureHttpStatus,
        0,
        null,
        null,
        null,
        null,
        T0,
        T0,
        null);
  }

  private static GameRound resolvedRound(
      UUID id,
      UUID playerId,
      String key,
      RoundStatus status,
      long totalWin,
      @Nullable Long balanceWager,
      @Nullable Long balancePayout) {
    return new GameRound(
        id,
        playerId,
        GAME_ID,
        key,
        HASH,
        status,
        20L,
        100L,
        totalWin,
        "classic-3reel",
        "1.0.0",
        "mathhash",
        "[{\"type\":\"ROUND_COMPLETE\",\"totalWinMinorUnits\":" + totalWin + "}]",
        balanceWager,
        balancePayout,
        null,
        null,
        0,
        null,
        null,
        null,
        null,
        T0,
        T0,
        status == RoundStatus.SETTLED ? T0 : null);
  }

  private void stubCreated(GameRound initialRound, GameRound persistedRound) {
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(Instant.class),
            any(Instant.class),
            anyString(),
            any()))
        .thenReturn(new RoundCreationDecision.Created(initialRound));
    when(persistence.isLeaseHeld(eq(initialRound.id()), any(), any())).thenReturn(true);
    when(persistence.findById(initialRound.id())).thenReturn(Optional.of(persistedRound));
  }

  private void assertApi(Runnable action, ApiErrorCode code) {
    ApiException ex =
        org.assertj.core.api.Assertions.catchThrowableOfType(action::run, ApiException.class);
    assertThat(ex).as("expected ApiException %s", code).isNotNull();
    assertThat(ex.errorCode()).isEqualTo(code);
  }

  @Test
  @DisplayName("getConfig returns the full contract projection for the active game")
  void getConfigContractFields() {
    GameConfigResponse config = service().getConfig(GAME_ID);

    assertThat(config.gameId()).isEqualTo("classic-3reel");
    assertThat(config.displayName()).isEqualTo("Classic 3-Reel");
    assertThat(config.description()).contains("Play-money");
    assertThat(config.mathModelId()).isEqualTo("classic-3reel");
    assertThat(config.mathVersion()).isEqualTo("1.0.0");
    assertThat(config.mechanicType()).isEqualTo("FIXED_PAYLINES");
    assertThat(config.targetRtpBps()).isEqualTo(9600);
    assertThat(config.costInCredits()).isEqualTo(5L);
    assertThat(config.gridDimensions().reelCount()).isEqualTo(3);
    assertThat(config.gridDimensions().reelHeights()).containsExactly(3, 3, 3);
    assertThat(config.paylines())
        .hasSize(5)
        .first()
        .satisfies(payline -> {
          assertThat(payline.paylineId()).isEqualTo("LINE_1");
          assertThat(payline.rows()).containsExactly(1, 1, 1);
        });
    assertThat(config.symbols()).hasSize(7);
    assertThat(config.paytable()).hasSize(8);
    assertThat(config.coinValuesMinorUnits())
        .containsExactly(1L, 5L, 10L, 20L, 50L, 100L, 200L, 500L);
    assertThat(config.defaultCoinValueMinorUnits()).isEqualTo(20L);
    assertThat(config.minTotalBetMinorUnits()).isEqualTo(5L);
    assertThat(config.maxTotalBetMinorUnits()).isEqualTo(2500L);
    assertThat(config.maxWinMultiplier()).isEqualTo(100L);
    assertThat(config.presentation().theme()).isEqualTo("classic-3reel-fruit");
    assertThat(config.presentation().stripPreviewPadding()).isEqualTo(1);
  }

  @Test
  @DisplayName("AC-STK-1: exactly eight total stakes, 0.05 to 25.00 PLAY, default 1.00")
  void getConfigStakeTiers() {
    GameConfigResponse config = service().getConfig(GAME_ID);
    long cost = config.costInCredits();

    List<String> stakes =
        config.coinValuesMinorUnits().stream()
            .map(coin -> BigDecimal.valueOf(coin * cost, 2).toPlainString())
            .toList();

    assertThat(stakes)
        .containsExactly("0.05", "0.25", "0.50", "1.00", "2.50", "5.00", "10.00", "25.00");
    assertThat(BigDecimal.valueOf(config.defaultCoinValueMinorUnits() * cost, 2).toPlainString())
        .isEqualTo("1.00");
  }

  @Test
  @DisplayName("getConfig maps invalid game id to 400 and unknown game to 404")
  void getConfigRejections() {
    RoundService service = service();
    assertApi(() -> service.getConfig("Invalid_Game"), ApiErrorCode.VALIDATION_ERROR);
    assertApi(() -> service.getConfig("missing-game"), ApiErrorCode.GAME_NOT_FOUND);
  }

  @Test
  @DisplayName("Missing active math pack fails fast as a configuration invariant")
  void missingActivePackFailsFast() {
    GameDescriptor broken =
        new GameDescriptor(
            "broken-game",
            "Broken",
            "Missing pack",
            new MathModelRef("missing-model", "1.0.0"),
            new BettingConfig(List.of(20L), 20L, 100L),
            new PresentationConfig("theme", 0));
    RoundService brokenService =
        new RoundService(
            new GameCatalog(Map.of("broken-game", broken)),
            new MathPackCatalog(Map.of()),
            walletPort,
            persistence,
            saga(),
            new PlayerRateLimiter(clock, 120),
            clock,
            metrics,
            new RoundSettings(
                Duration.ofSeconds(120), Duration.ofSeconds(60), Duration.ofSeconds(30), 2));

    assertThatThrownBy(() -> brokenService.getConfig("broken-game"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Active math pack missing");
    assertThatThrownBy(() -> brokenService.createRound(UUID.randomUUID(), "broken-game", KEY, BODY))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Active math pack missing");
  }

  @Test
  @DisplayName("getRound enforces UUID format and ownership-scoped lookup")
  void getRoundPaths() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    assertApi(() -> service.getRound(player, GAME_ID, "not-a-uuid"), ApiErrorCode.VALIDATION_ERROR);
    assertApi(
        () -> service.getRound(player, "Bad_Game", UUID.randomUUID().toString()),
        ApiErrorCode.VALIDATION_ERROR);

    UUID roundId = UUID.randomUUID();
    when(persistence.findByIdAndPlayer(roundId, player, GAME_ID)).thenReturn(Optional.empty());
    assertApi(
        () -> service.getRound(player, GAME_ID, roundId.toString()), ApiErrorCode.ROUND_NOT_FOUND);

    GameRound persisted =
        resolvedRound(roundId, player, KEY, RoundStatus.SETTLED, 0L, 9_900L, 9_900L);
    when(persistence.findByIdAndPlayer(roundId, player, GAME_ID))
        .thenReturn(Optional.of(persisted));
    RoundResponse response = service.getRound(player, GAME_ID, roundId.toString());
    assertThat(response.roundId()).isEqualTo(roundId);
    assertThat(response.status()).isEqualTo(RoundStatus.SETTLED);
  }

  @Test
  @DisplayName("getLatest validates game and distinguishes empty recovery from unknown game")
  void getLatestPaths() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    assertApi(() -> service.getLatest(player, "Bad_Game"), ApiErrorCode.VALIDATION_ERROR);
    assertApi(() -> service.getLatest(player, "missing-game"), ApiErrorCode.GAME_NOT_FOUND);

    when(persistence.findLatest(player, GAME_ID)).thenReturn(Optional.empty());
    assertThat(service.getLatest(player, GAME_ID)).isEmpty();

    UUID id = UUID.randomUUID();
    when(persistence.findLatest(player, GAME_ID))
        .thenReturn(
            Optional.of(resolvedRound(id, player, KEY, RoundStatus.SETTLED, 0L, 9_900L, 9_900L)));
    Optional<RoundResponse> latest = service.getLatest(player, GAME_ID);
    assertThat(latest).isPresent();
    assertThat(latest.orElseThrow().roundId()).isEqualTo(id);
  }

  @Test
  @DisplayName(
      "createRound rejects unknown game, invalid key, bad body, and disallowed coin pre-persistence")
  void createRoundValidationPrePersistence() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    assertApi(
        () -> service.createRound(player, "Bad_Game", KEY, BODY), ApiErrorCode.VALIDATION_ERROR);
    assertApi(
        () -> service.createRound(player, "missing-game", null, null), ApiErrorCode.GAME_NOT_FOUND);
    assertApi(
        () -> service.createRound(player, GAME_ID, null, BODY), ApiErrorCode.VALIDATION_ERROR);
    assertApi(
        () -> service.createRound(player, GAME_ID, "short", BODY), ApiErrorCode.VALIDATION_ERROR);
    assertApi(
        () -> service.createRound(player, GAME_ID, "bad key!!", BODY),
        ApiErrorCode.VALIDATION_ERROR);
    assertApi(() -> service.createRound(player, GAME_ID, KEY, "{"), ApiErrorCode.VALIDATION_ERROR);
    assertApi(
        () -> service.createRound(player, GAME_ID, KEY, "{\"coinValueMinorUnits\":3}"),
        ApiErrorCode.VALIDATION_ERROR);
    verifyNoInteractions(persistence, walletPort);
    assertThat(rng.invocations()).isZero();
  }

  @Test
  @DisplayName("createRound enforces per-player rate limit before persistence")
  void rateLimitPrePersistence() {
    PlayerRateLimiter limiter = new PlayerRateLimiter(clock, 1);
    RoundService service = service(limiter);
    UUID player = UUID.randomUUID();
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenReturn(RoundCreationDecision.ActiveConflict.INSTANCE);

    assertApi(
        () -> service.createRound(player, GAME_ID, KEY, BODY),
        ApiErrorCode.ACTIVE_ROUND_IN_PROGRESS);
    ApiException limited =
        org.assertj.core.api.Assertions.catchThrowableOfType(
            () -> service.createRound(player, GAME_ID, KEY, BODY), ApiException.class);
    assertThat(limited).isNotNull();
    assertThat(limited.errorCode()).isEqualTo(ApiErrorCode.RATE_LIMIT_EXCEEDED);
    assertThat(limited.rateLimit()).isNotNull();
    assertThat(limited.retryAfterSeconds()).isEqualTo(60);
    verify(persistence, times(1))
        .createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any());
    assertThat(meterRegistry.get("slot.rate_limit.rejected").counter().count()).isEqualTo(1.0);
    assertThat(
            meterRegistry
                .get("slot.rounds.outcomes")
                .tag("status", "RATE_LIMIT_EXCEEDED")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("Existing key mismatch returns IDEMPOTENCY_KEY_CONFLICT regardless of status")
  void existingKeyPayloadMismatch() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();
    GameRound existing =
        round(roundId, player, KEY, "different-hash", RoundStatus.INITIATED, null, null);
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenReturn(new RoundCreationDecision.Existing(existing));

    assertApi(
        () -> service.createRound(player, GAME_ID, KEY, BODY),
        ApiErrorCode.IDEMPOTENCY_KEY_CONFLICT);
    verifyNoInteractions(walletPort);
    assertThat(rng.invocations()).isZero();
  }

  @Test
  @DisplayName("Existing key replays terminal, in-flight, and FAILED outcomes per decision table")
  void existingKeyReplays() {
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();

    for (RoundStatus status :
        List.of(
            RoundStatus.SETTLED, RoundStatus.PAYOUT_PENDING, RoundStatus.RECONCILIATION_REQUIRED)) {
      RoundService service = service();
      GameRound existing = round(roundId, player, KEY, HASH, status, null, null);
      when(persistence.createOrLookup(
              any(),
              anyString(),
              anyString(),
              anyString(),
              anyLong(),
              anyLong(),
              any(),
              any(),
              anyString(),
              any()))
          .thenReturn(new RoundCreationDecision.Existing(existing));
      CreateRoundOutcome outcome = service.createRound(player, GAME_ID, KEY, BODY);
      assertThat(outcome.httpStatus()).isEqualTo(200);
      assertThat(outcome.round().status()).isEqualTo(status);
      verifyNoInteractions(walletPort);
    }

    for (RoundStatus status : List.of(RoundStatus.INITIATED, RoundStatus.WAGER_UNKNOWN)) {
      RoundService service = service();
      GameRound existing = round(roundId, player, KEY, HASH, status, null, null);
      when(persistence.createOrLookup(
              any(),
              anyString(),
              anyString(),
              anyString(),
              anyLong(),
              anyLong(),
              any(),
              any(),
              anyString(),
              any()))
          .thenReturn(new RoundCreationDecision.Existing(existing));
      ApiException ex =
          org.assertj.core.api.Assertions.catchThrowableOfType(
              () -> service.createRound(player, GAME_ID, KEY, BODY), ApiException.class);
      assertThat(ex).isNotNull();
      assertThat(ex.errorCode()).isEqualTo(ApiErrorCode.ROUND_IN_PROGRESS);
      assertThat(ex.roundId()).isEqualTo(roundId);
      assertThat(ex.roundStatus()).isEqualTo(status);
      assertThat(ex.retryAfterSeconds()).isEqualTo(2);
      verifyNoInteractions(walletPort);
    }

    Map<String, ApiErrorCode> failureMap =
        Map.of(
            "SELF_EXCLUDED", ApiErrorCode.SELF_EXCLUDED,
            "INSUFFICIENT_FUNDS", ApiErrorCode.INSUFFICIENT_FUNDS,
            "WAGER_NOT_COMMITTED", ApiErrorCode.WAGER_NOT_COMMITTED,
            "OTHER_UPSTREAM", ApiErrorCode.WAGER_NOT_COMMITTED);
    for (Map.Entry<String, ApiErrorCode> entry : failureMap.entrySet()) {
      RoundService service = service();
      int status =
          entry.getValue() == ApiErrorCode.SELF_EXCLUDED
              ? 403
              : entry.getValue() == ApiErrorCode.INSUFFICIENT_FUNDS ? 422 : 503;
      GameRound existing =
          round(roundId, player, KEY, HASH, RoundStatus.FAILED, entry.getKey(), status);
      when(persistence.createOrLookup(
              any(),
              anyString(),
              anyString(),
              anyString(),
              anyLong(),
              anyLong(),
              any(),
              any(),
              anyString(),
              any()))
          .thenReturn(new RoundCreationDecision.Existing(existing));
      assertApi(() -> service.createRound(player, GAME_ID, KEY, BODY), entry.getValue());
      verifyNoInteractions(walletPort);
    }

    RoundService nullFailureService = service();
    GameRound nullFailure = round(roundId, player, KEY, HASH, RoundStatus.FAILED, null, null);
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenReturn(new RoundCreationDecision.Existing(nullFailure));
    assertApi(
        () -> nullFailureService.createRound(player, GAME_ID, KEY, BODY),
        ApiErrorCode.WAGER_NOT_COMMITTED);
  }

  @Test
  @DisplayName("Active conflict maps to 409 ACTIVE_ROUND_IN_PROGRESS")
  void activeRoundConflict() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenReturn(RoundCreationDecision.ActiveConflict.INSTANCE);
    assertApi(
        () -> service.createRound(player, GAME_ID, KEY, BODY),
        ApiErrorCode.ACTIVE_ROUND_IN_PROGRESS);
    verifyNoInteractions(walletPort);
  }

  @Test
  @DisplayName("Lost INITIATED lease aborts without wallet calls and maps persisted state")
  void lostLeaseMapsPersistedState() {
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();
    GameRound initial = round(roundId, player, KEY, HASH, RoundStatus.INITIATED, null, null);

    for (RoundStatus persistedStatus :
        List.of(
            RoundStatus.SETTLED, RoundStatus.PAYOUT_PENDING, RoundStatus.RECONCILIATION_REQUIRED)) {
      RoundService service = service();
      GameRound persisted = round(roundId, player, KEY, HASH, persistedStatus, null, null);
      when(persistence.createOrLookup(
              any(),
              anyString(),
              anyString(),
              anyString(),
              anyLong(),
              anyLong(),
              any(),
              any(),
              anyString(),
              any()))
          .thenReturn(new RoundCreationDecision.Created(initial));
      when(persistence.isLeaseHeld(eq(roundId), any(), any())).thenReturn(false);
      when(persistence.findById(roundId)).thenReturn(Optional.of(persisted));
      CreateRoundOutcome outcome = service.createRound(player, GAME_ID, KEY, BODY);
      assertThat(outcome.httpStatus()).isEqualTo(200);
      assertThat(outcome.round().status()).isEqualTo(persistedStatus);
      verifyNoInteractions(walletPort);
    }

    RoundService unknownService = service();
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenReturn(new RoundCreationDecision.Created(initial));
    when(persistence.isLeaseHeld(eq(roundId), any(), any())).thenReturn(false);
    when(persistence.findById(roundId))
        .thenReturn(
            Optional.of(round(roundId, player, KEY, HASH, RoundStatus.WAGER_UNKNOWN, null, null)));
    CreateRoundOutcome unknownOutcome = unknownService.createRound(player, GAME_ID, KEY, BODY);
    assertThat(unknownOutcome.httpStatus()).isEqualTo(202);
    assertThat(unknownOutcome.retryAfterSeconds()).isEqualTo(2);

    RoundService initiatedService = service();
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenReturn(new RoundCreationDecision.Created(initial));
    when(persistence.isLeaseHeld(eq(roundId), any(), any())).thenReturn(false);
    when(persistence.findById(roundId)).thenReturn(Optional.of(initial));
    ApiException inProgress =
        org.assertj.core.api.Assertions.catchThrowableOfType(
            () -> initiatedService.createRound(player, GAME_ID, KEY, BODY), ApiException.class);
    assertThat(inProgress).isNotNull();
    assertThat(inProgress.errorCode()).isEqualTo(ApiErrorCode.ROUND_IN_PROGRESS);
    assertThat(inProgress.roundId()).isEqualTo(roundId);

    RoundService failedService = service();
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenReturn(new RoundCreationDecision.Created(initial));
    when(persistence.isLeaseHeld(eq(roundId), any(), any())).thenReturn(false);
    when(persistence.findById(roundId))
        .thenReturn(
            Optional.of(
                round(roundId, player, KEY, HASH, RoundStatus.FAILED, "INSUFFICIENT_FUNDS", 422)));
    assertApi(
        () -> failedService.createRound(player, GAME_ID, KEY, BODY),
        ApiErrorCode.INSUFFICIENT_FUNDS);
  }

  @Test
  @DisplayName("Ambiguous WAGER persists WAGER_UNKNOWN and returns 202 with Retry-After")
  void ambiguousWager() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();
    GameRound initial = round(roundId, player, KEY, HASH, RoundStatus.INITIATED, null, null);
    GameRound unknown = round(roundId, player, KEY, HASH, RoundStatus.WAGER_UNKNOWN, null, null);
    stubCreated(initial, unknown);
    when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
        .thenReturn(WagerOutcome.Ambiguous.INSTANCE);
    when(persistence.markWagerUnknown(eq(roundId), eq(RoundStatus.INITIATED), any(), any(), any()))
        .thenReturn(1);

    CreateRoundOutcome outcome = service.createRound(player, GAME_ID, KEY, BODY);

    assertThat(outcome.httpStatus()).isEqualTo(202);
    assertThat(outcome.round().status()).isEqualTo(RoundStatus.WAGER_UNKNOWN);
    assertThat(outcome.retryAfterSeconds()).isEqualTo(2);
    verify(persistence)
        .markWagerUnknown(
            eq(roundId), eq(RoundStatus.INITIATED), any(), eq(T0), eq(T0.plusSeconds(30)));
    verify(walletPort)
        .wager(
            eq(new WagerCommand(roundId, player, GAME_ID, 100L, "wager:" + roundId)),
            any(WagerAttemptGuard.class));
    verify(walletPort, never()).payout(any());
    assertThat(rng.invocations()).isZero();
  }

  @Test
  @DisplayName("Ambiguous WAGER race with 0 updated rows returns persisted state without overwrite")
  void ambiguousWagerLostRace() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();
    GameRound initial = round(roundId, player, KEY, HASH, RoundStatus.INITIATED, null, null);
    GameRound settled =
        resolvedRound(roundId, player, KEY, RoundStatus.SETTLED, 0L, 9_900L, 9_900L);
    stubCreated(initial, settled);
    when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
        .thenReturn(WagerOutcome.Ambiguous.INSTANCE);
    when(persistence.markWagerUnknown(eq(roundId), eq(RoundStatus.INITIATED), any(), any(), any()))
        .thenReturn(0);

    CreateRoundOutcome outcome = service.createRound(player, GAME_ID, KEY, BODY);
    assertThat(outcome.httpStatus()).isEqualTo(200);
    assertThat(outcome.round().status()).isEqualTo(RoundStatus.SETTLED);
  }

  @Test
  @DisplayName("Confirmed zero-win WAGER commits SETTLED without PAYOUT and skips RNG re-roll")
  void confirmedLosingSpin() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();
    GameRound initial = round(roundId, player, KEY, HASH, RoundStatus.INITIATED, null, null);
    GameRound settled =
        resolvedRound(roundId, player, KEY, RoundStatus.SETTLED, 0L, 9_900L, 9_900L);
    stubCreated(initial, settled);
    when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
        .thenReturn(new WagerOutcome.Confirmed(9_900L));
    when(persistence.commitWagerConfirmedSettled(
            eq(roundId),
            eq(RoundStatus.INITIATED),
            any(),
            any(),
            anyLong(),
            anyLong(),
            anyString(),
            anyString(),
            anyString(),
            anyString()))
        .thenReturn(1);

    CreateRoundOutcome outcome = service.createRound(player, GAME_ID, KEY, BODY);

    assertThat(outcome.httpStatus()).isEqualTo(200);
    assertThat(outcome.round().status()).isEqualTo(RoundStatus.SETTLED);
    verify(persistence)
        .commitWagerConfirmedSettled(
            eq(roundId),
            eq(RoundStatus.INITIATED),
            any(),
            eq(T0),
            eq(9_900L),
            eq(0L),
            anyString(),
            eq("classic-3reel"),
            eq("1.0.0"),
            eq(loadedPack.mathHash()));
    verify(walletPort, never()).payout(any());
    assertThat(rng.invocations()).isEqualTo(3);
  }

  @Test
  @DisplayName(
      "Confirmed winning WAGER atomically enters PAYOUT_PENDING then settles on PAYOUT 200")
  void confirmedWinningSpinPayoutConfirmed() {
    RoundService service = service();
    rng.resetWinningBellTripleCoin20();
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();
    GameRound initial = round(roundId, player, KEY, HASH, RoundStatus.INITIATED, null, null);
    GameRound settled =
        resolvedRound(roundId, player, KEY, RoundStatus.SETTLED, 5_000L, 9_900L, 14_900L);
    stubCreated(initial, settled);
    when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
        .thenReturn(new WagerOutcome.Confirmed(9_900L));
    when(persistence.commitWagerConfirmedPayoutPending(
            eq(roundId),
            eq(RoundStatus.INITIATED),
            any(),
            any(),
            anyLong(),
            anyLong(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            any(),
            any()))
        .thenReturn(1);
    when(walletPort.payout(any(PayoutCommand.class)))
        .thenReturn(new PayoutOutcome.Confirmed(14_900L));
    when(persistence.settlePayout(
            eq(roundId), eq(RoundStatus.PAYOUT_PENDING), any(), eq(T0), eq(14_900L)))
        .thenReturn(1);

    CreateRoundOutcome outcome = service.createRound(player, GAME_ID, KEY, BODY);

    assertThat(outcome.httpStatus()).isEqualTo(200);
    assertThat(outcome.round().status()).isEqualTo(RoundStatus.SETTLED);
    verify(persistence)
        .commitWagerConfirmedPayoutPending(
            eq(roundId),
            eq(RoundStatus.INITIATED),
            any(),
            eq(T0),
            eq(9_900L),
            eq(5_000L),
            anyString(),
            eq("classic-3reel"),
            eq("1.0.0"),
            eq(loadedPack.mathHash()),
            anyString(),
            eq(T0.plusSeconds(60)),
            eq(T0.plusSeconds(60)));
    verify(walletPort)
        .payout(new PayoutCommand(roundId, player, GAME_ID, 5_000L, "payout:" + roundId));
    verify(persistence)
        .settlePayout(eq(roundId), eq(RoundStatus.PAYOUT_PENDING), any(), eq(T0), eq(14_900L));
    assertThat(rng.invocations()).isEqualTo(3);
  }

  @Test
  @DisplayName(
      "Transient PAYOUT keeps PAYOUT_PENDING; non-retryable escalates to RECONCILIATION_REQUIRED")
  void winningPayoutFailures() {
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();
    GameRound initial = round(roundId, player, KEY, HASH, RoundStatus.INITIATED, null, null);

    RoundService transientService = service();
    rng.resetWinningBellTripleCoin20();
    GameRound pending =
        resolvedRound(roundId, player, KEY, RoundStatus.PAYOUT_PENDING, 5_000L, 9_900L, null);
    stubCreated(initial, pending);
    when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
        .thenReturn(new WagerOutcome.Confirmed(9_900L));
    when(persistence.commitWagerConfirmedPayoutPending(
            eq(roundId),
            eq(RoundStatus.INITIATED),
            any(),
            any(),
            anyLong(),
            anyLong(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            any(),
            any()))
        .thenReturn(1);
    when(walletPort.payout(any(PayoutCommand.class)))
        .thenReturn(PayoutOutcome.TransientFailure.INSTANCE);

    CreateRoundOutcome transientOutcome = transientService.createRound(player, GAME_ID, KEY, BODY);
    assertThat(transientOutcome.httpStatus()).isEqualTo(200);
    assertThat(transientOutcome.round().status()).isEqualTo(RoundStatus.PAYOUT_PENDING);
    verify(persistence)
        .releasePayoutTransient(
            eq(roundId), eq(RoundStatus.PAYOUT_PENDING), any(), eq(T0), eq(T0.plusSeconds(30)));

    RoundService nonRetryableService = service();
    rng.resetWinningBellTripleCoin20();
    RoundService finalService = nonRetryableService;
    GameRound initial2 =
        round(UUID.randomUUID(), player, "idem-key-0002", HASH, RoundStatus.INITIATED, null, null);
    UUID round2 = initial2.id();
    GameRound reconciliation =
        resolvedRound(
            round2,
            player,
            "idem-key-0002",
            RoundStatus.RECONCILIATION_REQUIRED,
            5_000L,
            9_900L,
            null);
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenReturn(new RoundCreationDecision.Created(initial2));
    when(persistence.isLeaseHeld(eq(round2), any(), any())).thenReturn(true);
    when(persistence.findById(round2)).thenReturn(Optional.of(reconciliation));
    when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
        .thenReturn(new WagerOutcome.Confirmed(9_900L));
    when(persistence.commitWagerConfirmedPayoutPending(
            eq(round2),
            eq(RoundStatus.INITIATED),
            any(),
            any(),
            anyLong(),
            anyLong(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            any(),
            any()))
        .thenReturn(1);
    when(walletPort.payout(any(PayoutCommand.class)))
        .thenReturn(PayoutOutcome.NonRetryable.INSTANCE);

    CreateRoundOutcome reconciliationOutcome =
        finalService.createRound(player, GAME_ID, "idem-key-0002", BODY);
    assertThat(reconciliationOutcome.httpStatus()).isEqualTo(200);
    assertThat(reconciliationOutcome.round().status())
        .isEqualTo(RoundStatus.RECONCILIATION_REQUIRED);
    verify(persistence)
        .markReconciliationRequired(eq(round2), eq(RoundStatus.PAYOUT_PENDING), any(), eq(T0));
  }

  @Test
  @DisplayName(
      "Pre-commit WAGER rejections persist FAILED and map to SELF_EXCLUDED/INSUFFICIENT_FUNDS/WAGER_NOT_COMMITTED")
  void preCommitWagerRejections() {
    Map<WagerOutcome.PreCommitFailure, ApiErrorCode> expectations =
        Map.of(
            WagerOutcome.PreCommitFailure.SELF_EXCLUDED, ApiErrorCode.SELF_EXCLUDED,
            WagerOutcome.PreCommitFailure.INSUFFICIENT_FUNDS, ApiErrorCode.INSUFFICIENT_FUNDS,
            WagerOutcome.PreCommitFailure.OTHER, ApiErrorCode.WAGER_NOT_COMMITTED);

    for (Map.Entry<WagerOutcome.PreCommitFailure, ApiErrorCode> entry : expectations.entrySet()) {
      RoundService service = service();
      UUID player = UUID.randomUUID();
      UUID roundId = UUID.randomUUID();
      GameRound initial = round(roundId, player, KEY, HASH, RoundStatus.INITIATED, null, null);
      GameRound failed = round(roundId, player, KEY, HASH, RoundStatus.FAILED, null, null);
      stubCreated(initial, failed);
      when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
          .thenReturn(new WagerOutcome.PreCommitRejected(entry.getKey()));
      when(persistence.markFailed(
              eq(roundId),
              eq(RoundStatus.INITIATED),
              any(),
              any(),
              anyString(),
              any(Integer.class)))
          .thenReturn(1);

      ApiException ex =
          org.assertj.core.api.Assertions.catchThrowableOfType(
              () -> service.createRound(player, GAME_ID, KEY, BODY), ApiException.class);
      assertThat(ex).isNotNull();
      assertThat(ex.errorCode()).isEqualTo(entry.getValue());
      String expectedCode =
          entry.getKey() == WagerOutcome.PreCommitFailure.SELF_EXCLUDED
              ? "SELF_EXCLUDED"
              : entry.getKey() == WagerOutcome.PreCommitFailure.INSUFFICIENT_FUNDS
                  ? "INSUFFICIENT_FUNDS"
                  : "WAGER_NOT_COMMITTED";
      int expectedStatus =
          entry.getKey() == WagerOutcome.PreCommitFailure.SELF_EXCLUDED
              ? 403
              : entry.getKey() == WagerOutcome.PreCommitFailure.INSUFFICIENT_FUNDS ? 422 : 503;
      verify(persistence)
          .markFailed(
              eq(roundId),
              eq(RoundStatus.INITIATED),
              any(),
              eq(T0),
              eq(expectedCode),
              eq(expectedStatus));
      verify(walletPort, never()).payout(any());
      assertThat(rng.invocations()).isZero();
    }
  }

  @Test
  @DisplayName("Lost race on FAILED update re-reads persisted failure without overwriting")
  void failedUpdateLostRace() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();
    GameRound initial = round(roundId, player, KEY, HASH, RoundStatus.INITIATED, null, null);
    GameRound failed = round(roundId, player, KEY, HASH, RoundStatus.FAILED, "SELF_EXCLUDED", 403);
    stubCreated(initial, failed);
    when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
        .thenReturn(
            new WagerOutcome.PreCommitRejected(WagerOutcome.PreCommitFailure.SELF_EXCLUDED));
    when(persistence.markFailed(
            eq(roundId), eq(RoundStatus.INITIATED), any(), any(), anyString(), any(Integer.class)))
        .thenReturn(0);

    assertApi(() -> service.createRound(player, GAME_ID, KEY, BODY), ApiErrorCode.SELF_EXCLUDED);
  }

  @Test
  @DisplayName("Zero-win and payout-pending commits that lose the race return persisted state")
  void confirmedWagerLostRace() {
    UUID player = UUID.randomUUID();

    RoundService losingService = service();
    UUID loseId = UUID.randomUUID();
    GameRound loseInitial = round(loseId, player, KEY, HASH, RoundStatus.INITIATED, null, null);
    GameRound loseSettled =
        resolvedRound(loseId, player, KEY, RoundStatus.SETTLED, 0L, 9_900L, 9_900L);
    stubCreated(loseInitial, loseSettled);
    when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
        .thenReturn(new WagerOutcome.Confirmed(9_900L));
    when(persistence.commitWagerConfirmedSettled(
            eq(loseId),
            eq(RoundStatus.INITIATED),
            any(),
            any(),
            anyLong(),
            anyLong(),
            anyString(),
            anyString(),
            anyString(),
            anyString()))
        .thenReturn(0);
    CreateRoundOutcome loseOutcome = losingService.createRound(player, GAME_ID, KEY, BODY);
    assertThat(loseOutcome.round().status()).isEqualTo(RoundStatus.SETTLED);

    RoundService winService = service();
    rng.resetWinningBellTripleCoin20();
    UUID winId = UUID.randomUUID();
    GameRound winInitial =
        round(winId, player, "idem-key-0002", HASH, RoundStatus.INITIATED, null, null);
    GameRound winPending =
        resolvedRound(
            winId, player, "idem-key-0002", RoundStatus.PAYOUT_PENDING, 5_000L, 9_900L, null);
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenReturn(new RoundCreationDecision.Created(winInitial));
    when(persistence.isLeaseHeld(eq(winId), any(), any())).thenReturn(true);
    when(persistence.findById(winId)).thenReturn(Optional.of(winPending));
    when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
        .thenReturn(new WagerOutcome.Confirmed(9_900L));
    when(persistence.commitWagerConfirmedPayoutPending(
            eq(winId),
            eq(RoundStatus.INITIATED),
            any(),
            any(),
            anyLong(),
            anyLong(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            any(),
            any()))
        .thenReturn(0);
    CreateRoundOutcome winOutcome = winService.createRound(player, GAME_ID, "idem-key-0002", BODY);
    assertThat(winOutcome.round().status()).isEqualTo(RoundStatus.PAYOUT_PENDING);
    verify(walletPort, never()).payout(any());
  }

  @Test
  @DisplayName("Reload failure after a committed update surfaces as an internal invariant error")
  void reloadMissingRoundFails() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();
    GameRound initial = round(roundId, player, KEY, HASH, RoundStatus.INITIATED, null, null);
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenReturn(new RoundCreationDecision.Created(initial));
    when(persistence.isLeaseHeld(eq(roundId), any(), any())).thenReturn(true);
    when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
        .thenReturn(WagerOutcome.Ambiguous.INSTANCE);
    when(persistence.markWagerUnknown(eq(roundId), eq(RoundStatus.INITIATED), any(), any(), any()))
        .thenReturn(1);
    when(persistence.findById(roundId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.createRound(player, GAME_ID, KEY, BODY))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Persisted round not found");
  }

  @Test
  @DisplayName("Pre-attempt lease fence stops a retry before the second WAGER send")
  void preAttemptLeaseFenceStopsRetry() {
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();
    GameRound initial = round(roundId, player, KEY, HASH, RoundStatus.INITIATED, null, null);
    GameRound unknown = round(roundId, player, KEY, HASH, RoundStatus.WAGER_UNKNOWN, null, null);
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenReturn(new RoundCreationDecision.Created(initial));
    // First call is RoundService's pre-saga check, second is attempt 1 guard, third (retry) denies.
    when(persistence.isLeaseHeld(eq(roundId), any(), any())).thenReturn(true, true, false);
    when(persistence.findById(roundId)).thenReturn(Optional.of(unknown));
    java.util.concurrent.atomic.AtomicInteger sends =
        new java.util.concurrent.atomic.AtomicInteger();
    java.util.concurrent.atomic.AtomicInteger guardChecks =
        new java.util.concurrent.atomic.AtomicInteger();
    WalletPort fencingWallet =
        new WalletPort() {
          @Override
          public WagerOutcome wager(WagerCommand command, WagerAttemptGuard beforeAttempt) {
            guardChecks.incrementAndGet();
            if (!beforeAttempt.allowAttempt()) {
              return WagerOutcome.LeaseLost.INSTANCE;
            }
            sends.incrementAndGet();
            guardChecks.incrementAndGet();
            if (!beforeAttempt.allowAttempt()) {
              return WagerOutcome.LeaseLost.INSTANCE;
            }
            sends.incrementAndGet();
            return new WagerOutcome.Confirmed(9_900L);
          }

          @Override
          public PayoutOutcome payout(PayoutCommand command) {
            throw new AssertionError("unexpected payout");
          }

          @Override
          public com.gnovoab.casino.slot.walletclient.LookupOutcome lookupWager(
              com.gnovoab.casino.slot.walletclient.WagerLookupCommand command) {
            throw new AssertionError("unexpected lookup");
          }
        };
    RoundService service =
        new RoundService(
            gameCatalog,
            mathPackCatalog,
            fencingWallet,
            persistence,
            saga(),
            new PlayerRateLimiter(clock, 120),
            clock,
            metrics,
            new RoundSettings(
                Duration.ofSeconds(120), Duration.ofSeconds(60), Duration.ofSeconds(30), 2));

    CreateRoundOutcome outcome = service.createRound(player, GAME_ID, KEY, BODY);

    assertThat(outcome.httpStatus()).isEqualTo(202);
    assertThat(outcome.round().status()).isEqualTo(RoundStatus.WAGER_UNKNOWN);
    assertThat(sends.get()).isEqualTo(1);
    assertThat(guardChecks.get()).isEqualTo(2);
    verify(persistence, never())
        .markFailed(any(), any(), any(), any(), anyString(), any(Integer.class));
    verify(persistence, never()).markWagerUnknown(any(), any(), any(), any(), any());
    verify(walletPort, never()).wager(any(), any());
  }

  @Test
  @DisplayName("Creation race exhaustion maps to non-leaking 503 SERVICE_UNAVAILABLE")
  void creationRaceExhaustionMapsTo503() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    when(persistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenThrow(
            new IllegalStateException("Unable to resolve round creation race after retries"));
    ApiException ex =
        org.assertj.core.api.Assertions.catchThrowableOfType(
            () -> service.createRound(player, GAME_ID, KEY, BODY), ApiException.class);
    assertThat(ex).isNotNull();
    assertThat(ex.errorCode()).isEqualTo(ApiErrorCode.SERVICE_UNAVAILABLE);
    assertThat(ex.retryAfterSeconds()).isEqualTo(2);
    verify(walletPort, never()).wager(any(), any());
  }

  @Test
  @DisplayName("Successful and failed requests emit bounded outcome metrics")
  void emitsBoundedMetrics() {
    RoundService service = service();
    UUID player = UUID.randomUUID();
    UUID roundId = UUID.randomUUID();
    GameRound initial = round(roundId, player, KEY, HASH, RoundStatus.INITIATED, null, null);
    GameRound settled =
        resolvedRound(roundId, player, KEY, RoundStatus.SETTLED, 0L, 9_900L, 9_900L);
    stubCreated(initial, settled);
    when(walletPort.wager(any(WagerCommand.class), any(WagerAttemptGuard.class)))
        .thenReturn(new WagerOutcome.Confirmed(9_900L));
    when(persistence.commitWagerConfirmedSettled(
            eq(roundId),
            eq(RoundStatus.INITIATED),
            any(),
            any(),
            anyLong(),
            anyLong(),
            anyString(),
            anyString(),
            anyString(),
            anyString()))
        .thenReturn(1);

    service.createRound(player, GAME_ID, KEY, BODY);
    assertThat(
            meterRegistry
                .get("slot.rounds.outcomes")
                .tag("game_id", GAME_ID)
                .tag("status", "SETTLED")
                .counter()
                .count())
        .isEqualTo(1.0);

    Consumer<UUID> unknownGame =
        playerId -> {
          ApiException ex =
              org.assertj.core.api.Assertions.catchThrowableOfType(
                  () -> service.createRound(playerId, "missing-game", KEY, BODY),
                  ApiException.class);
          assertThat(ex).isNotNull();
        };
    unknownGame.accept(UUID.randomUUID());
    assertThat(
            meterRegistry
                .get("slot.rounds.outcomes")
                .tag("game_id", "invalid")
                .tag("status", "GAME_NOT_FOUND")
                .counter()
                .count())
        .isEqualTo(1.0);
  }
}
