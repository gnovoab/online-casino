package com.gnovoab.casino.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.gnovoab.casino.slot.round.CanonicalRequestHash;
import com.gnovoab.casino.slot.round.RoundService;
import com.gnovoab.casino.slot.round.RoundStatus;
import com.gnovoab.casino.slot.round.persistence.GameRoundEntity;
import com.gnovoab.casino.slot.round.persistence.GameRoundRepository;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.testsupport.ControllableRng;
import com.gnovoab.casino.slot.testsupport.ControllableWalletPort;
import com.gnovoab.casino.slot.testsupport.IntegrationJwksServer;
import com.gnovoab.casino.slot.testsupport.MutableClock;
import com.gnovoab.casino.slot.testsupport.RsaTestSupport;
import com.gnovoab.casino.slot.testsupport.SlotApiTestConfig;
import com.gnovoab.casino.slot.walletclient.PayoutOutcome;
import com.gnovoab.casino.slot.walletclient.WagerOutcome;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Import(SlotApiTestConfig.class)
@DisplayName("Slot API integration — AC-RND-3..11, auth, rate limit, observability & CONC-RND-1..3")
class SlotApiIntegrationTest {

  private static final String GAME = "classic-3reel";
  private static final String COIN20 = "{\"coinValueMinorUnits\":20}";

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    SlotEnginePostgres.register(registry);
    registry.add("slot.auth.jwks-url", () -> IntegrationJwksServer.get().url());
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private MutableClock clock;
  @Autowired private ControllableRng rng;
  @Autowired private ControllableWalletPort wallet;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private RoundPersistence persistence;
  @Autowired private GameRoundRepository repository;
  @Autowired private MeterRegistry meterRegistry;

  private final List<ExecutorService> executors = new ArrayList<>();

  @BeforeEach
  void setUp() {
    jdbc.update("DELETE FROM game_rounds");
    wallet.reset();
    rng.resetLosing();
    IntegrationJwksServer.get().setStatusOverride(200);
    IntegrationJwksServer.get().setConditional304(true);
    IntegrationJwksServer.get().resetCounters();
  }

  @AfterEach
  void tearDown() {
    for (ExecutorService executor : executors) {
      executor.shutdownNow();
    }
    executors.clear();
  }

  private String validToken(UUID player) {
    return IntegrationJwksServer.get().signValidToken(player, clock.instant().getEpochSecond());
  }

  private String bearer(UUID player) {
    return "Bearer " + validToken(player);
  }

  private MockHttpServletRequestBuilder postRound(UUID player, @Nullable String key, String body) {
    MockHttpServletRequestBuilder builder =
        post("/v1/slots/" + GAME + "/rounds")
            .header(HttpHeaders.AUTHORIZATION, bearer(player))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body);
    if (key != null) {
      builder.header("Idempotency-Key", key);
    }
    return builder;
  }

  private ResultActions postRoundAndExpect(
      UUID player, @Nullable String key, String body, int status) throws Exception {
    return mockMvc.perform(postRound(player, key, body)).andExpect(status().is(status));
  }

  private int rowCount(UUID player) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM game_rounds WHERE player_id = ?", Integer.class, player);
    return count == null ? 0 : count;
  }

  private int totalRowCount() {
    Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM game_rounds", Integer.class);
    return count == null ? 0 : count;
  }

  private int rngInvocations() {
    return rng.invocations();
  }

  @Test
  @DisplayName(
      "AC-RND-3: config returns contract metadata and unknown games return 404 with no side effects")
  void configContractAndUnknownGame() throws Exception {
    UUID player = UUID.randomUUID();
    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/config")
                .header(HttpHeaders.AUTHORIZATION, bearer(player))
                .header("X-Correlation-Id", "corr-config-1"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Correlation-Id", "corr-config-1"))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, max-age=60"))
        .andExpect(content().contentType(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.gameId").value("classic-3reel"))
        .andExpect(jsonPath("$.displayName").value("Classic 3-Reel"))
        .andExpect(jsonPath("$.mathModelId").value("classic-3reel"))
        .andExpect(jsonPath("$.mathVersion").value("1.0.0"))
        .andExpect(jsonPath("$.mechanicType").value("FIXED_PAYLINES"))
        .andExpect(jsonPath("$.targetRtpBps").value(9600))
        .andExpect(jsonPath("$.costInCredits").value(5))
        .andExpect(jsonPath("$.gridDimensions.reelCount").value(3))
        .andExpect(jsonPath("$.gridDimensions.reelHeights[0]").value(3))
        .andExpect(jsonPath("$.paylines.length()").value(5))
        .andExpect(jsonPath("$.symbols.length()").value(7))
        .andExpect(jsonPath("$.paytable.length()").value(8))
        .andExpect(jsonPath("$.coinValuesMinorUnits[0]").value(1))
        .andExpect(jsonPath("$.coinValuesMinorUnits[7]").value(500))
        .andExpect(jsonPath("$.defaultCoinValueMinorUnits").value(20))
        .andExpect(jsonPath("$.minTotalBetMinorUnits").value(5))
        .andExpect(jsonPath("$.maxTotalBetMinorUnits").value(2500))
        .andExpect(jsonPath("$.maxWinMultiplier").value(100))
        .andExpect(jsonPath("$.presentation.theme").value("classic-3reel-fruit"))
        .andExpect(jsonPath("$.presentation.stripPreviewPadding").value(1));

    mockMvc
        .perform(
            get("/v1/slots/missing-game/config").header(HttpHeaders.AUTHORIZATION, bearer(player)))
        .andExpect(status().isNotFound())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.errorCode").value("GAME_NOT_FOUND"))
        .andExpect(jsonPath("$.status").value(404));
    mockMvc
        .perform(get("/v1/slots/Bad_Game/config").header(HttpHeaders.AUTHORIZATION, bearer(player)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    mockMvc
        .perform(
            post("/v1/slots/missing-game/rounds")
                .header(HttpHeaders.AUTHORIZATION, bearer(player))
                .header("Idempotency-Key", "spin-missing-02")
                .contentType(MediaType.APPLICATION_JSON)
                .content(COIN20))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("GAME_NOT_FOUND"));

    assertThat(totalRowCount()).isZero();
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(wallet.payoutCalls()).isZero();
  }

  @Test
  @DisplayName(
      "AC-RND-4: validation rejects invalid keys/body/coin before persistence or wallet calls")
  void validationRejectsPrePersistence() throws Exception {
    UUID player = UUID.randomUUID();
    postRoundAndExpect(player, null, COIN20, 400)
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.fieldErrors[0].field").value("Idempotency-Key"));
    postRoundAndExpect(player, "short", COIN20, 400)
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    postRoundAndExpect(player, "bad key!!", COIN20, 400)
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    postRoundAndExpect(player, "k".repeat(129), COIN20, 400)
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    postRoundAndExpect(player, "spin-bad-0001", "{\"coinValueMinorUnits\":3}", 400)
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.fieldErrors[0].field").value("coinValueMinorUnits"));
    postRoundAndExpect(player, "spin-bad-0002", "{", 400)
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    postRoundAndExpect(player, "spin-bad-0003", "{\"coinValueMinorUnits\":20,\"extra\":1}", 400)
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    postRoundAndExpect(player, "spin-bad-0004", "{\"coinValueMinorUnits\":20.5}", 400)
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    postRoundAndExpect(player, "spin-bad-0005", "{\"coinValueMinorUnits\":-5}", 400)
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    postRoundAndExpect(player, "spin-bad-0006", "{}", 400)
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    mockMvc
        .perform(
            post("/v1/slots/Bad_Game/rounds")
                .header(HttpHeaders.AUTHORIZATION, bearer(player))
                .header("Idempotency-Key", "spin-bad-0007")
                .contentType(MediaType.APPLICATION_JSON)
                .content(COIN20))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/rounds/not-a-uuid")
                .header(HttpHeaders.AUTHORIZATION, bearer(player)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));

    assertThat(totalRowCount()).isZero();
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(rngInvocations()).isZero();

    UUID eightCharPlayer = UUID.randomUUID();
    postRoundAndExpect(eightCharPlayer, "12345678", COIN20, 200);
    UUID longKeyPlayer = UUID.randomUUID();
    postRoundAndExpect(longKeyPlayer, "k".repeat(128), COIN20, 200);
    assertThat(totalRowCount()).isEqualTo(2);
  }

  @Test
  @DisplayName(
      "AC-RND-5: missing/malformed/expired/wrong-signature/unknown-kid tokens return 401 and unknown-kid refreshes stay bounded")
  void authFailuresAndBoundedUnknownKid() throws Exception {
    UUID player = UUID.randomUUID();
    String token = validToken(player);

    mockMvc
        .perform(get("/v1/slots/" + GAME + "/config"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/config")
                .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt")
                .header("X-Correlation-Id", "corr-auth-1"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("X-Correlation-Id", "corr-auth-1"))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/config")
                .header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"))
        .andExpect(content().string(org.hamcrest.Matchers.not(containsString("dXNlcjpwYXNz"))));

    long now = clock.instant().getEpochSecond();
    List<String> rejectedTokens =
        List.of(
            IntegrationJwksServer.get()
                .signToken(
                    RsaTestSupport.DEFAULT_KID,
                    RsaTestSupport.DEFAULT_ISSUER,
                    "other-audience",
                    player.toString(),
                    now + 900,
                    null),
            IntegrationJwksServer.get()
                .signToken(
                    RsaTestSupport.DEFAULT_KID,
                    "https://other-issuer",
                    RsaTestSupport.DEFAULT_AUDIENCE,
                    player.toString(),
                    now + 900,
                    null),
            IntegrationJwksServer.get()
                .signToken(
                    RsaTestSupport.DEFAULT_KID,
                    RsaTestSupport.DEFAULT_ISSUER,
                    RsaTestSupport.DEFAULT_AUDIENCE,
                    player.toString(),
                    now - 1,
                    null),
            RsaTestSupport.token(
                RsaTestSupport.generateKeyPair(2048).getPrivate(),
                RsaTestSupport.DEFAULT_KID,
                RsaTestSupport.DEFAULT_ISSUER,
                RsaTestSupport.DEFAULT_AUDIENCE,
                player.toString(),
                now + 900,
                null),
            IntegrationJwksServer.get()
                .signToken(
                    "unknown-kid",
                    RsaTestSupport.DEFAULT_ISSUER,
                    RsaTestSupport.DEFAULT_AUDIENCE,
                    player.toString(),
                    now + 900,
                    null));
    for (String badToken : rejectedTokens) {
      mockMvc
          .perform(
              get("/v1/slots/" + GAME + "/config")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + badToken))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"))
          .andExpect(content().string(org.hamcrest.Matchers.not(containsString(badToken))));
    }
    // Cache was warmed at startup within the 30s unknown-kid cooldown: no additional JWKS fetch.
    assertThat(IntegrationJwksServer.get().requestCount()).isZero();
    // Valid token still verifies from the cached key.
    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/config")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isOk());
    assertThat(totalRowCount()).isZero();
    assertThat(wallet.wagerCalls()).isZero();
  }

  @Test
  @DisplayName(
      "Happy paths: losing spin settles with zero payout calls; winning spin uses casino balances")
  void losingAndWinningHappyPaths() throws Exception {
    UUID losingPlayer = UUID.randomUUID();
    rng.resetLosing();
    MvcResult losingResult =
        mockMvc
            .perform(
                postRound(losingPlayer, "spin-losing-01", COIN20)
                    .header("X-Correlation-Id", "corr-spin-1"))
            .andExpect(status().isOk())
            .andExpect(header().string("X-Correlation-Id", "corr-spin-1"))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().string("RateLimit-Limit", "120"))
            .andExpect(header().string("RateLimit-Remaining", "119"))
            .andExpect(header().string("RateLimit-Reset", "60"))
            .andReturn();
    String losingBody = losingResult.getResponse().getContentAsString();
    assertThat(losingBody)
        .contains("\"gameId\":\"classic-3reel\"")
        .contains("\"status\":\"SETTLED\"")
        .contains("\"mathModelId\":\"classic-3reel\"")
        .contains("\"mathVersion\":\"1.0.0\"")
        .contains("\"totalBet\":1.00")
        .contains("\"totalWin\":0.00")
        .contains("\"balanceAfterWager\":99.00")
        .contains("\"balanceAfterPayout\":99.00")
        .contains("\"currency\":\"PLAY\"")
        .contains("\"type\":\"SPIN_LAND\"")
        .contains("\"type\":\"ROUND_COMPLETE\"");
    String losingRoundId = JsonPath.read(losingBody, "$.roundId");
    assertThat(JsonPath.<String>read(losingBody, "$.mathHash")).hasSize(64);
    assertThat(wallet.wagerCalls(losingPlayer)).isEqualTo(1);
    assertThat(wallet.payoutCalls(losingPlayer)).isZero();
    assertThat(wallet.wagerCommands().get(0).idempotencyKey()).isEqualTo("wager:" + losingRoundId);
    assertThat(wallet.wagerCommands().get(0).amountMinorUnits()).isEqualTo(100L);
    assertThat(rngInvocations()).isEqualTo(3);
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM game_rounds WHERE id = ?::uuid", String.class, losingRoundId))
        .isEqualTo("SETTLED");

    UUID winningPlayer = UUID.randomUUID();
    rng.resetWinningBellTripleCoin20();
    wallet.nextWagerOutcome(new WagerOutcome.Confirmed(9_900L));
    wallet.nextPayoutOutcome(new PayoutOutcome.Confirmed(12_345L));
    MvcResult winningResult =
        mockMvc
            .perform(postRound(winningPlayer, "spin-winning-01", COIN20))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SETTLED"))
            .andReturn();
    String winningBody = winningResult.getResponse().getContentAsString();
    String winningRoundId = JsonPath.read(winningBody, "$.roundId");
    assertThat(winningBody)
        .contains("\"totalBet\":1.00")
        .contains("\"totalWin\":50.00")
        .contains("\"balanceAfterWager\":99.00")
        .contains("\"balanceAfterPayout\":123.45")
        .contains("\"type\":\"PAYLINE_WIN\"")
        .contains("\"lineWinMinorUnits\":5000")
        .contains("\"totalWinMinorUnits\":5000");
    assertThat(wallet.wagerCalls(winningPlayer)).isEqualTo(1);
    assertThat(wallet.payoutCalls(winningPlayer)).isEqualTo(1);
    assertThat(wallet.payoutCommands().get(0).idempotencyKey())
        .isEqualTo("payout:" + winningRoundId);
    assertThat(wallet.payoutCommands().get(0).amountMinorUnits()).isEqualTo(5_000L);
    assertThat(rngInvocations()).isEqualTo(3);
  }

  @Test
  @DisplayName(
      "AC-RND-7/11/15: PAYOUT_PENDING and RECONCILIATION_REQUIRED replay verbatim and follow active allowlist")
  void payoutPendingAndReconciliationReplay() throws Exception {
    UUID pendingPlayer = UUID.randomUUID();
    rng.resetWinningBellTripleCoin20();
    wallet.nextWagerOutcome(new WagerOutcome.Confirmed(9_900L));
    wallet.nextPayoutOutcome(PayoutOutcome.TransientFailure.INSTANCE);
    MvcResult pendingResult =
        mockMvc
            .perform(postRound(pendingPlayer, "spin-pending-01", COIN20))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PAYOUT_PENDING"))
            .andReturn();
    String pendingBody = pendingResult.getResponse().getContentAsString();
    String pendingRoundId = JsonPath.read(pendingBody, "$.roundId");
    assertThat(pendingBody)
        .contains("\"balanceAfterWager\":99.00")
        .contains("\"balanceAfterPayout\":null")
        .contains("\"totalWin\":50.00")
        .contains("\"settledAt\":null")
        .contains("\"type\":\"ROUND_COMPLETE\"");
    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/rounds/" + pendingRoundId)
                .header(HttpHeaders.AUTHORIZATION, bearer(pendingPlayer)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("PAYOUT_PENDING"))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));

    int invocations = rngInvocations();
    postRoundAndExpect(pendingPlayer, "spin-pending-01", COIN20, 200)
        .andExpect(jsonPath("$.roundId").value(pendingRoundId))
        .andExpect(jsonPath("$.status").value("PAYOUT_PENDING"))
        .andExpect(content().string(containsString("\"balanceAfterPayout\":null")));
    assertThat(wallet.wagerCalls(pendingPlayer)).isEqualTo(1);
    assertThat(wallet.payoutCalls(pendingPlayer)).isEqualTo(1);
    assertThat(rngInvocations()).isEqualTo(invocations);

    postRoundAndExpect(pendingPlayer, "spin-pending-02", COIN20, 409)
        .andExpect(jsonPath("$.errorCode").value("ACTIVE_ROUND_IN_PROGRESS"));
    assertThat(wallet.wagerCalls(pendingPlayer)).isEqualTo(1);
    assertThat(rowCount(pendingPlayer)).isEqualTo(1);

    UUID reconcilePlayer = UUID.randomUUID();
    rng.resetWinningBellTripleCoin20();
    wallet.nextWagerOutcome(new WagerOutcome.Confirmed(9_900L));
    wallet.nextPayoutOutcome(PayoutOutcome.NonRetryable.INSTANCE);
    ch.qos.logback.classic.Logger serviceLogger =
        (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(RoundService.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    serviceLogger.addAppender(appender);
    MvcResult reconcileResult;
    try {
      reconcileResult =
          mockMvc
              .perform(postRound(reconcilePlayer, "spin-reconcile-01", COIN20))
              .andExpect(status().isOk())
              .andExpect(jsonPath("$.status").value("RECONCILIATION_REQUIRED"))
              .andReturn();
    } finally {
      serviceLogger.detachAppender(appender);
      appender.stop();
    }
    String reconcileBody = reconcileResult.getResponse().getContentAsString();
    String reconcileRoundId = JsonPath.read(reconcileBody, "$.roundId");
    assertThat(reconcileBody)
        .contains("\"balanceAfterPayout\":null")
        .contains("\"totalWin\":50.00")
        .contains("\"type\":\"ROUND_COMPLETE\"");
    assertThat(appender.list)
        .filteredOn(event -> event.getLevel() == Level.ERROR)
        .singleElement()
        .extracting(ILoggingEvent::getFormattedMessage)
        .asString()
        .contains("roundId=" + reconcileRoundId, "gameId=" + GAME, "reason=payout_nonretryable")
        .doesNotContain(reconcilePlayer.toString());
    postRoundAndExpect(reconcilePlayer, "spin-reconcile-01", COIN20, 200)
        .andExpect(jsonPath("$.roundId").value(reconcileRoundId))
        .andExpect(jsonPath("$.status").value("RECONCILIATION_REQUIRED"));

    // RECONCILIATION_REQUIRED is excluded from the positive-allowlist active guard.
    rng.resetLosing();
    wallet.nextWagerOutcome(new WagerOutcome.Confirmed(8_900L));
    postRoundAndExpect(reconcilePlayer, "spin-reconcile-02", COIN20, 200)
        .andExpect(jsonPath("$.status").value("SETTLED"));
    assertThat(rowCount(reconcilePlayer)).isEqualTo(2);
    assertThat(wallet.wagerCalls(reconcilePlayer)).isEqualTo(2);
  }

  @Test
  @DisplayName(
      "AC-RND-10/12: pre-commit WAGER failures map to 403/422/503, persist FAILED, and replay verbatim")
  void failedRoundReplayMatrix() throws Exception {
    record FailureCase(
        WagerOutcome.PreCommitFailure failure,
        int httpStatus,
        String errorCode,
        String storedCode) {}
    List<FailureCase> cases =
        List.of(
            new FailureCase(
                WagerOutcome.PreCommitFailure.SELF_EXCLUDED, 403, "SELF_EXCLUDED", "SELF_EXCLUDED"),
            new FailureCase(
                WagerOutcome.PreCommitFailure.INSUFFICIENT_FUNDS,
                422,
                "INSUFFICIENT_FUNDS",
                "INSUFFICIENT_FUNDS"),
            new FailureCase(
                WagerOutcome.PreCommitFailure.OTHER,
                503,
                "WAGER_NOT_COMMITTED",
                "WAGER_NOT_COMMITTED"));
    for (FailureCase failureCase : cases) {
      UUID player = UUID.randomUUID();
      rng.resetLosing();
      wallet.nextWagerOutcome(new WagerOutcome.PreCommitRejected(failureCase.failure()));

      postRoundAndExpect(player, "spin-fail-0001", COIN20, failureCase.httpStatus())
          .andExpect(jsonPath("$.errorCode").value(failureCase.errorCode()))
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
      assertThat(rngInvocations()).isZero();
      assertThat(wallet.wagerCalls(player)).isEqualTo(1);
      assertThat(wallet.payoutCalls(player)).isZero();
      assertThat(
              jdbc.queryForMap(
                  "SELECT status, failure_code, failure_http_status FROM game_rounds WHERE player_id = ?",
                  player))
          .containsEntry("status", "FAILED")
          .containsEntry("failure_code", failureCase.storedCode())
          .containsEntry("failure_http_status", failureCase.httpStatus());

      // Replay repeats the persisted failure without re-wager, re-RNG, or re-debit.
      wallet.nextWagerOutcome(new WagerOutcome.Confirmed(9_900L));
      postRoundAndExpect(player, "spin-fail-0001", COIN20, failureCase.httpStatus())
          .andExpect(jsonPath("$.errorCode").value(failureCase.errorCode()));
      assertThat(wallet.wagerCalls(player)).isEqualTo(1);
      assertThat(rngInvocations()).isZero();
      assertThat(rowCount(player)).isEqualTo(1);

      // A fresh key is allowed after terminal FAILED.
      postRoundAndExpect(player, "spin-fail-next1", COIN20, 200)
          .andExpect(jsonPath("$.status").value("SETTLED"));
      assertThat(rowCount(player)).isEqualTo(2);
      assertThat(wallet.wagerCalls(player)).isEqualTo(2);
    }
  }

  @Test
  @DisplayName(
      "Synthetic persisted WAGER_NOT_COMMITTED/503 and unknown failure codes replay as non-leaking 503")
  void syntheticFailedReplay() throws Exception {
    Instant now = clock.instant();
    String hash = CanonicalRequestHash.compute(GAME, 20L, 100L);
    List<String> failureCodes = List.of("WAGER_NOT_COMMITTED", "UPSTREAM_CONTRACT_FAULT", "");
    for (String failureCode : failureCodes) {
      UUID player = UUID.randomUUID();
      String key = "synth-key-0001";
      jdbc.update(
          """
          INSERT INTO game_rounds (id, player_id, game_id, client_idempotency_key, request_hash,
              status, coin_value_minor, total_bet_minor, failure_code, failure_http_status,
              created_at, updated_at)
          VALUES (?, ?, ?, ?, ?, 'FAILED', 20, 100, ?, 400, ?, ?)
          """,
          UUID.randomUUID(),
          player,
          GAME,
          key,
          hash,
          failureCode.isEmpty() ? null : failureCode,
          Timestamp.from(now),
          Timestamp.from(now));
      postRoundAndExpect(player, key, COIN20, 503)
          .andExpect(jsonPath("$.errorCode").value("WAGER_NOT_COMMITTED"))
          .andExpect(jsonPath("$.detail").value(containsString("no balance was debited")))
          .andExpect(
              content()
                  .string(org.hamcrest.Matchers.not(containsString("UPSTREAM_CONTRACT_FAULT"))));
      assertThat(wallet.wagerCalls(player)).isZero();
      assertThat(wallet.payoutCalls(player)).isZero();
      assertThat(rngInvocations()).isZero();
      assertThat(rowCount(player)).isEqualTo(1);
    }
  }

  @Test
  @DisplayName(
      "AC-RND-7/8/9: settled replay is verbatim, payload mismatch is 409, and keys are player-scoped")
  void settledReplayAndKeyMismatch() throws Exception {
    UUID player = UUID.randomUUID();
    MvcResult first =
        mockMvc
            .perform(postRound(player, "spin-dup-0001", COIN20))
            .andExpect(status().isOk())
            .andReturn();
    String body = first.getResponse().getContentAsString();
    String roundId = JsonPath.read(body, "$.roundId");
    String createdAt = JsonPath.read(body, "$.createdAt");
    int invocations = rngInvocations();

    MvcResult replay =
        mockMvc
            .perform(postRound(player, "spin-dup-0001", COIN20))
            .andExpect(status().isOk())
            .andReturn();
    String replayBody = replay.getResponse().getContentAsString();
    assertThat(JsonPath.<String>read(replayBody, "$.roundId")).isEqualTo(roundId);
    assertThat(JsonPath.<String>read(replayBody, "$.createdAt")).isEqualTo(createdAt);
    assertThat(replayBody).isEqualTo(body);
    assertThat(wallet.wagerCalls(player)).isEqualTo(1);
    assertThat(wallet.payoutCalls(player)).isZero();
    assertThat(rngInvocations()).isEqualTo(invocations);
    assertThat(rowCount(player)).isEqualTo(1);

    postRoundAndExpect(player, "spin-dup-0001", "{\"coinValueMinorUnits\":50}", 409)
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));
    assertThat(wallet.wagerCalls(player)).isEqualTo(1);
    assertThat(rngInvocations()).isEqualTo(invocations);
    assertThat(rowCount(player)).isEqualTo(1);

    // Same idempotency key is scoped per player: another player can reuse it independently.
    UUID otherPlayer = UUID.randomUUID();
    MvcResult other =
        mockMvc
            .perform(postRound(otherPlayer, "spin-dup-0001", COIN20))
            .andExpect(status().isOk())
            .andReturn();
    assertThat(JsonPath.<String>read(other.getResponse().getContentAsString(), "$.roundId"))
        .isNotEqualTo(roundId);
    assertThat(rowCount(otherPlayer)).isEqualTo(1);
    assertThat(wallet.wagerCalls(otherPlayer)).isEqualTo(1);
  }

  @Test
  @DisplayName(
      "AC-RND-9/11/13: ambiguous WAGER returns 202 WAGER_UNKNOWN and replay/conflict matrix")
  void ambiguousWagerReplayAndConflicts() throws Exception {
    UUID player = UUID.randomUUID();
    wallet.nextWagerOutcome(WagerOutcome.Ambiguous.INSTANCE);
    rng.resetLosing();
    MvcResult result =
        mockMvc
            .perform(postRound(player, "spin-unknown-01", COIN20))
            .andExpect(status().isAccepted())
            .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
            .andExpect(header().string("RateLimit-Limit", "120"))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.status").value("WAGER_UNKNOWN"))
            .andReturn();
    String body = result.getResponse().getContentAsString();
    String roundId = JsonPath.read(body, "$.roundId");
    assertThat(body)
        .contains("\"mathModelId\":null")
        .contains("\"mathVersion\":null")
        .contains("\"mathHash\":null")
        .contains("\"totalWin\":null")
        .contains("\"balanceAfterWager\":null")
        .contains("\"balanceAfterPayout\":null")
        .contains("\"steps\":null");
    assertThat(rngInvocations()).isZero();
    assertThat(wallet.wagerCalls(player)).isEqualTo(1);
    assertThat(wallet.payoutCalls(player)).isZero();

    postRoundAndExpect(player, "spin-unknown-01", COIN20, 409)
        .andExpect(jsonPath("$.errorCode").value("ROUND_IN_PROGRESS"))
        .andExpect(jsonPath("$.roundId").value(roundId))
        .andExpect(jsonPath("$.roundStatus").value("WAGER_UNKNOWN"))
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"));
    assertThat(wallet.wagerCalls(player)).isEqualTo(1);

    postRoundAndExpect(player, "spin-unknown-01", "{\"coinValueMinorUnits\":50}", 409)
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));

    postRoundAndExpect(player, "spin-unknown-02", COIN20, 409)
        .andExpect(jsonPath("$.errorCode").value("ACTIVE_ROUND_IN_PROGRESS"));
    assertThat(wallet.wagerCalls(player)).isEqualTo(1);
    assertThat(rowCount(player)).isEqualTo(1);

    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/rounds/" + roundId)
                .header(HttpHeaders.AUTHORIZATION, bearer(player)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("WAGER_UNKNOWN"));
  }

  @Test
  @DisplayName("AC-RND-9/11: INITIATED in-flight round alive while handler waits on WAGER")
  void initiatedInFlightGuards() throws Exception {
    UUID player = UUID.randomUUID();
    wallet.blockWagersUntilReleased();
    ExecutorService executor = Executors.newSingleThreadExecutor();
    executors.add(executor);
    Future<MvcResult> pending = null;
    try {
      pending =
          executor.submit(
              () -> mockMvc.perform(postRound(player, "spin-blocked-001", COIN20)).andReturn());
      assertThat(wallet.awaitWagerEntered(5)).isTrue();
      String rowId =
          jdbc.queryForObject(
              "SELECT id::text FROM game_rounds WHERE player_id = ?", String.class, player);
      assertThat(
              jdbc.queryForObject(
                  "SELECT status FROM game_rounds WHERE player_id = ?", String.class, player))
          .isEqualTo("INITIATED");

      postRoundAndExpect(player, "spin-blocked-001", COIN20, 409)
          .andExpect(jsonPath("$.errorCode").value("ROUND_IN_PROGRESS"))
          .andExpect(jsonPath("$.roundId").value(rowId))
          .andExpect(jsonPath("$.roundStatus").value("INITIATED"))
          .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"));
      postRoundAndExpect(player, "spin-blocked-001", "{\"coinValueMinorUnits\":50}", 409)
          .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));
      postRoundAndExpect(player, "spin-blocked-002", COIN20, 409)
          .andExpect(jsonPath("$.errorCode").value("ACTIVE_ROUND_IN_PROGRESS"));
      assertThat(wallet.wagerCalls(player)).isEqualTo(1);
      assertThat(rowCount(player)).isEqualTo(1);

      mockMvc
          .perform(
              get("/v1/slots/" + GAME + "/rounds/" + rowId)
                  .header(HttpHeaders.AUTHORIZATION, bearer(player)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.status").value("INITIATED"))
          .andExpect(content().string(containsString("\"balanceAfterWager\":null")));

      wallet.releaseWagers();
      MvcResult created = pending.get(10, TimeUnit.SECONDS);
      assertThat(created.getResponse().getStatus()).isEqualTo(200);
      assertThat(JsonPath.<String>read(created.getResponse().getContentAsString(), "$.roundId"))
          .isEqualTo(rowId);
      postRoundAndExpect(player, "spin-blocked-001", COIN20, 200)
          .andExpect(jsonPath("$.roundId").value(rowId))
          .andExpect(jsonPath("$.status").value("SETTLED"));
      assertThat(wallet.wagerCalls(player)).isEqualTo(1);
      assertThat(rngInvocations()).isEqualTo(3);
    } finally {
      wallet.releaseWagers();
      if (pending != null) {
        try {
          pending.get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {
          pending.cancel(true);
        }
      }
    }
  }

  @Test
  @DisplayName("AC-RND-6: ownership-scoped round reads return 404/204 without cross-player oracles")
  void ownershipScopedReads() throws Exception {
    UUID playerA = UUID.randomUUID();
    UUID playerB = UUID.randomUUID();
    MvcResult created =
        mockMvc
            .perform(postRound(playerA, "spin-owner-0001", COIN20))
            .andExpect(status().isOk())
            .andReturn();
    String body = created.getResponse().getContentAsString();
    String roundId = JsonPath.read(body, "$.roundId");

    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/rounds/" + roundId)
                .header(HttpHeaders.AUTHORIZATION, bearer(playerA)))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(content().string(body));
    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/rounds/latest")
                .header(HttpHeaders.AUTHORIZATION, bearer(playerA)))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(content().string(body));

    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/rounds/" + roundId)
                .header(HttpHeaders.AUTHORIZATION, bearer(playerB)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("ROUND_NOT_FOUND"));
    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/rounds/latest")
                .header(HttpHeaders.AUTHORIZATION, bearer(playerB)))
        .andExpect(status().isNoContent())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(content().string(""));
    mockMvc
        .perform(
            get("/v1/slots/missing-game/rounds/" + roundId)
                .header(HttpHeaders.AUTHORIZATION, bearer(playerB)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("ROUND_NOT_FOUND"));
    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/rounds/" + roundId)
                .header(HttpHeaders.AUTHORIZATION, bearer(playerA)))
        .andExpect(status().isOk());
    mockMvc
        .perform(
            get("/v1/slots/" + GAME + "/rounds/" + UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, bearer(playerA)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("ROUND_NOT_FOUND"));
    mockMvc
        .perform(
            get("/v1/slots/missing-game/rounds/latest")
                .header(HttpHeaders.AUTHORIZATION, bearer(playerA)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("GAME_NOT_FOUND"));

    assertThat(wallet.wagerCalls(playerA)).isEqualTo(1);
    assertThat(wallet.payoutCalls(playerA)).isZero();
    assertThat(wallet.wagerCalls(playerB)).isZero();
  }

  @Test
  @DisplayName(
      "POST rate limit: 120/min per verified player, 429 with Retry-After/RateLimit headers, no persistence")
  void rateLimitIntegration() throws Exception {
    UUID player = UUID.randomUUID();
    postRoundAndExpect(player, "ratelimit-key-0001", COIN20, 200);
    for (int i = 1; i < 120; i++) {
      postRoundAndExpect(player, "ratelimit-key-0001", COIN20, 200);
    }
    assertThat(rowCount(player)).isEqualTo(1);
    assertThat(wallet.wagerCalls(player)).isEqualTo(1);
    assertThat(rngInvocations()).isEqualTo(3);

    MvcResult limitedResult =
        mockMvc
            .perform(postRound(player, "ratelimit-key-0002", COIN20))
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"))
            .andExpect(header().string("RateLimit-Limit", "120"))
            .andExpect(header().string("RateLimit-Remaining", "0"))
            .andExpect(header().string("RateLimit-Reset", matchesPattern("\\d+")))
            .andExpect(header().string(HttpHeaders.RETRY_AFTER, matchesPattern("\\d+")))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andReturn();
    assertThat(limitedResult.getResponse().getContentAsString())
        .contains("\"errorCode\":\"RATE_LIMIT_EXCEEDED\"");
    assertThat(rowCount(player)).isEqualTo(1);
    assertThat(wallet.wagerCalls(player)).isEqualTo(1);

    // Another verified player has an independent window.
    UUID otherPlayer = UUID.randomUUID();
    postRoundAndExpect(otherPlayer, "ratelimit-key-0001", COIN20, 200);
    assertThat(rowCount(otherPlayer)).isEqualTo(1);
    assertThat(meterRegistry.get("slot.rate_limit.rejected").counter().count())
        .isGreaterThanOrEqualTo(1.0);
    assertThat(
            meterRegistry
                .get("slot.rounds.outcomes")
                .tag("game_id", GAME)
                .tag("status", "RATE_LIMIT_EXCEEDED")
                .counter()
                .count())
        .isGreaterThanOrEqualTo(1.0);
  }

  @Test
  @DisplayName("Responses/logs contain no tokens or PII and slot metrics are bounded and exposed")
  void noPiiLogsAndBoundedMetrics() throws Exception {
    ch.qos.logback.classic.Logger logger =
        (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("com.gnovoab.casino.slot");
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.setContext(logger.getLoggerContext());
    appender.start();
    logger.addAppender(appender);
    try {
      UUID player = UUID.randomUUID();
      String token = validToken(player);
      MvcResult result =
          mockMvc
              .perform(
                  post("/v1/slots/" + GAME + "/rounds")
                      .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                      .header("Idempotency-Key", "spin-pii-0001")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(COIN20))
              .andExpect(status().isOk())
              .andReturn();
      assertThat(result.getResponse().getContentAsString())
          .doesNotContain(token)
          .doesNotContain(player.toString())
          .doesNotContain("Authorization");
      mockMvc
          .perform(
              get("/v1/slots/" + GAME + "/config")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token + "tampered"))
          .andExpect(status().isUnauthorized());
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
    String logs =
        appender.list.stream()
            .map(ILoggingEvent::getFormattedMessage)
            .collect(Collectors.joining("\n"));
    assertThat(logs)
        .doesNotContain("Bearer")
        .doesNotContain("Authorization")
        .doesNotContain("spin-pii-0001");

    for (Meter meter : meterRegistry.getMeters()) {
      if (!meter.getId().getName().startsWith("slot.")) {
        continue;
      }
      List<String> keys = meter.getId().getTags().stream().map(Tag::getKey).toList();
      assertThat(keys)
          .as("meter %s tag keys", meter.getId().getName())
          .doesNotContain("playerId", "roundId", "authorization", "cookie");
    }
    UUID uniquePlayer = UUID.randomUUID();
    postRoundAndExpect(uniquePlayer, "spin-metrics-01", COIN20, 200);
    for (Meter meter : meterRegistry.getMeters()) {
      if (meter.getId().getName().startsWith("slot.")) {
        for (Tag tag : meter.getId().getTags()) {
          assertThat(tag.getValue()).doesNotContain(uniquePlayer.toString());
        }
      }
    }
    mockMvc
        .perform(get("/actuator/prometheus"))
        .andExpect(status().isOk())
        .andExpect(content().string(containsString("slot_rounds_outcomes_total")));
  }

  @Test
  @DisplayName("Persistence guards, entity mapping, and schema validation round-trip")
  void persistenceGuardsAndEntityMapping() throws Exception {
    UUID player = UUID.randomUUID();
    MvcResult created =
        mockMvc
            .perform(postRound(player, "spin-persist-01", COIN20))
            .andExpect(status().isOk())
            .andReturn();
    String roundId = JsonPath.read(created.getResponse().getContentAsString(), "$.roundId");
    UUID id = UUID.fromString(roundId);
    GameRoundEntity entity = repository.findById(id).orElseThrow();
    assertThat(entity.getPlayerId()).isEqualTo(player);
    assertThat(entity.getGameId()).isEqualTo(GAME);
    assertThat(entity.getClientIdempotencyKey()).isEqualTo("spin-persist-01");
    assertThat(entity.getRequestHash()).hasSize(64);
    assertThat(entity.getStatus()).isEqualTo(RoundStatus.SETTLED);
    assertThat(entity.getCoinValueMinor()).isEqualTo(20L);
    assertThat(entity.getTotalBetMinor()).isEqualTo(100L);
    assertThat(entity.getTotalWinMinor()).isZero();
    assertThat(entity.getMathModelId()).isEqualTo("classic-3reel");
    assertThat(entity.getMathVersion()).isEqualTo("1.0.0");
    assertThat(entity.getMathHash()).hasSize(64);
    assertThat(entity.getSteps()).contains("SPIN_LAND");
    assertThat(entity.getBalanceAfterWagerMinor()).isEqualTo(9_900L);
    assertThat(entity.getBalanceAfterPayoutMinor()).isEqualTo(9_900L);
    assertThat(entity.getAttemptCount()).isZero();
    assertThat(entity.getNextRetryAt()).isNull();
    assertThat(entity.getLockedUntil()).isNull();
    assertThat(entity.getLeaseOwner()).isNull();
    assertThat(entity.getLeaseToken()).isNull();
    assertThat(entity.getCreatedAt()).isNotNull();
    assertThat(entity.getUpdatedAt()).isNotNull();
    assertThat(entity.getSettledAt()).isNotNull();
    assertThat(entity.getFailureCode()).isNull();
    assertThat(entity.getFailureHttpStatus()).isNull();

    assertThat(
            repository.findByPlayerIdAndGameIdAndClientIdempotencyKey(
                player, GAME, "spin-persist-01"))
        .isPresent();
    assertThat(repository.findByIdAndPlayerIdAndGameId(id, player, GAME)).isPresent();
    assertThat(repository.findFirstByPlayerIdAndGameIdOrderByCreatedAtDescIdDesc(player, GAME))
        .isPresent();
    assertThat(
            repository.findByPlayerIdAndGameIdAndStatusIn(player, GAME, RoundStatus.ACTIVE_STATES))
        .isEmpty();

    Instant now = clock.instant();
    UUID missing = UUID.randomUUID();
    UUID token = UUID.randomUUID();
    assertThat(persistence.findById(missing)).isEmpty();
    assertThat(persistence.findByIdAndPlayer(missing, player, GAME)).isEmpty();
    assertThat(persistence.findLatest(UUID.randomUUID(), GAME)).isEmpty();
    assertThat(persistence.isLeaseHeld(missing, token, now)).isFalse();
    assertThat(persistence.isLeaseHeld(id, token, now)).isFalse();
    assertThat(
            persistence.commitWagerConfirmedSettled(
                missing, RoundStatus.INITIATED, token, now, 1, 0, "[]", "m", "v", "h"))
        .isZero();
    assertThat(
            persistence.commitWagerConfirmedPayoutPending(
                missing,
                RoundStatus.INITIATED,
                token,
                now,
                1,
                2,
                "[]",
                "m",
                "v",
                "h",
                "owner",
                now,
                now))
        .isZero();
    assertThat(persistence.markWagerUnknown(missing, RoundStatus.INITIATED, token, now, now))
        .isZero();
    assertThat(
            persistence.markFailed(
                missing, RoundStatus.INITIATED, token, now, "SELF_EXCLUDED", 403))
        .isZero();
    assertThat(persistence.settlePayout(missing, RoundStatus.PAYOUT_PENDING, token, now, 1))
        .isZero();
    assertThat(
            persistence.releasePayoutTransient(
                missing, RoundStatus.PAYOUT_PENDING, token, now, now))
        .isZero();
    assertThat(
            persistence.markReconciliationRequired(missing, RoundStatus.PAYOUT_PENDING, token, now))
        .isZero();
  }

  @Test
  @DisplayName(
      "CONC-RND-1: concurrent distinct keys allow exactly one round, one WAGER, one RNG evaluation")
  void concurrentDistinctKeys() throws Exception {
    UUID player = UUID.randomUUID();
    wallet.blockWagersUntilReleased();
    rng.resetLosing();
    ExecutorService pool = Executors.newFixedThreadPool(2);
    executors.add(pool);
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    Callable<MvcResult> task1 = concurrentTask(player, "conc-distinct-001", COIN20, ready, start);
    Callable<MvcResult> task2 = concurrentTask(player, "conc-distinct-002", COIN20, ready, start);
    Future<MvcResult> future1 = pool.submit(task1);
    Future<MvcResult> future2 = pool.submit(task2);
    try {
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      assertThat(wallet.awaitWagerEntered(5)).isTrue();
      Future<MvcResult> done = awaitOneDone(future1, future2, 5);
      MvcResult conflict = done.get(5, TimeUnit.SECONDS);
      assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
      assertThat(conflict.getResponse().getContentAsString())
          .contains("\"errorCode\":\"ACTIVE_ROUND_IN_PROGRESS\"");
      wallet.releaseWagers();
      MvcResult result1 = future1.get(10, TimeUnit.SECONDS);
      MvcResult result2 = future2.get(10, TimeUnit.SECONDS);
      MvcResult success = result1.getResponse().getStatus() == 200 ? result1 : result2;
      assertThat(success.getResponse().getStatus()).isEqualTo(200);
      assertThat(JsonPath.<String>read(success.getResponse().getContentAsString(), "$.status"))
          .isEqualTo("SETTLED");
    } finally {
      wallet.releaseWagers();
      pool.shutdownNow();
    }
    assertThat(rowCount(player)).isEqualTo(1);
    assertThat(wallet.wagerCalls(player)).isEqualTo(1);
    assertThat(rngInvocations()).isEqualTo(3);
  }

  @Test
  @DisplayName(
      "CONC-RND-2: concurrent same key/bet yields zero ACTIVE conflicts, one WAGER, one RNG evaluation")
  void concurrentSameKeyIdenticalBet() throws Exception {
    UUID player = UUID.randomUUID();
    wallet.blockWagersUntilReleased();
    rng.resetLosing();
    ExecutorService pool = Executors.newFixedThreadPool(2);
    executors.add(pool);
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    Future<MvcResult> future1 =
        pool.submit(concurrentTask(player, "conc-same-key-001", COIN20, ready, start));
    Future<MvcResult> future2 =
        pool.submit(concurrentTask(player, "conc-same-key-001", COIN20, ready, start));
    try {
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      assertThat(wallet.awaitWagerEntered(5)).isTrue();
      Future<MvcResult> done = awaitOneDone(future1, future2, 5);
      MvcResult second = done.get(5, TimeUnit.SECONDS);
      assertThat(second.getResponse().getStatus()).isEqualTo(409);
      String secondBody = second.getResponse().getContentAsString();
      assertThat(secondBody)
          .contains("\"errorCode\":\"ROUND_IN_PROGRESS\"")
          .doesNotContain("ACTIVE_ROUND_IN_PROGRESS")
          .contains("\"roundStatus\":\"INITIATED\"");
      String secondRoundId = JsonPath.read(secondBody, "$.roundId");
      wallet.releaseWagers();
      MvcResult result1 = future1.get(10, TimeUnit.SECONDS);
      MvcResult result2 = future2.get(10, TimeUnit.SECONDS);
      MvcResult success = result1.getResponse().getStatus() == 200 ? result1 : result2;
      assertThat(success.getResponse().getStatus()).isEqualTo(200);
      assertThat(JsonPath.<String>read(success.getResponse().getContentAsString(), "$.roundId"))
          .isEqualTo(secondRoundId);
    } finally {
      wallet.releaseWagers();
      pool.shutdownNow();
    }
    assertThat(rowCount(player)).isEqualTo(1);
    assertThat(wallet.wagerCalls(player)).isEqualTo(1);
    assertThat(rngInvocations()).isEqualTo(3);
  }

  @Test
  @DisplayName(
      "CONC-RND-3: concurrent same key with different coin values rejects mismatch with IDEMPOTENCY_KEY_CONFLICT")
  void concurrentSameKeyDifferentBet() throws Exception {
    UUID player = UUID.randomUUID();
    wallet.blockWagersUntilReleased();
    rng.resetLosing();
    ExecutorService pool = Executors.newFixedThreadPool(2);
    executors.add(pool);
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    Future<MvcResult> future1 =
        pool.submit(concurrentTask(player, "conc-mismatch-001", COIN20, ready, start));
    Future<MvcResult> future2 =
        pool.submit(
            concurrentTask(
                player, "conc-mismatch-001", "{\"coinValueMinorUnits\":50}", ready, start));
    try {
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      assertThat(wallet.awaitWagerEntered(5)).isTrue();
      Future<MvcResult> done = awaitOneDone(future1, future2, 5);
      MvcResult conflict = done.get(5, TimeUnit.SECONDS);
      assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
      assertThat(conflict.getResponse().getContentAsString())
          .contains("\"errorCode\":\"IDEMPOTENCY_KEY_CONFLICT\"");
      wallet.releaseWagers();
      MvcResult result1 = future1.get(10, TimeUnit.SECONDS);
      MvcResult result2 = future2.get(10, TimeUnit.SECONDS);
      MvcResult success = result1.getResponse().getStatus() == 200 ? result1 : result2;
      assertThat(success.getResponse().getStatus()).isEqualTo(200);
      String successBody = success.getResponse().getContentAsString();
      boolean coin20 = successBody.contains("\"totalBet\":1.00");
      assertThat(coin20 || successBody.contains("\"totalBet\":2.50")).isTrue();
      var row =
          jdbc.queryForMap(
              "SELECT coin_value_minor, total_bet_minor FROM game_rounds WHERE player_id = ?",
              player);
      assertThat(row.get("coin_value_minor")).isEqualTo(coin20 ? 20L : 50L);
      assertThat(row.get("total_bet_minor")).isEqualTo(coin20 ? 100L : 250L);
    } finally {
      wallet.releaseWagers();
      pool.shutdownNow();
    }
    assertThat(rowCount(player)).isEqualTo(1);
    assertThat(wallet.wagerCalls(player)).isEqualTo(1);
    assertThat(rngInvocations()).isEqualTo(3);
  }

  private Callable<MvcResult> concurrentTask(
      UUID player, String key, String body, CountDownLatch ready, CountDownLatch start) {
    return () -> {
      ready.countDown();
      if (!start.await(5, TimeUnit.SECONDS)) {
        throw new IllegalStateException("barrier timeout");
      }
      return mockMvc.perform(postRound(player, key, body)).andReturn();
    };
  }

  private static Future<MvcResult> awaitOneDone(
      Future<MvcResult> first, Future<MvcResult> second, int timeoutSeconds)
      throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
    while (!first.isDone() && !second.isDone()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("Timed out waiting for one concurrent request to complete");
      }
      Thread.sleep(10);
    }
    return first.isDone() ? first : second;
  }
}
