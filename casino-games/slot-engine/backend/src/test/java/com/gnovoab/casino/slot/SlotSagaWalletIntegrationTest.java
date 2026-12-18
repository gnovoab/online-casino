package com.gnovoab.casino.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.config.MathPackCatalog;
import com.gnovoab.casino.slot.round.CanonicalRequestHash;
import com.gnovoab.casino.slot.round.RoundStatus;
import com.gnovoab.casino.slot.round.saga.GuardedTransition;
import com.gnovoab.casino.slot.round.saga.RngCommit;
import com.gnovoab.casino.slot.round.saga.RoundFence;
import com.gnovoab.casino.slot.round.saga.RoundSaga;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.shared.TracePropagation;
import com.gnovoab.casino.slot.testsupport.ControllableRng;
import com.gnovoab.casino.slot.testsupport.HttpStubServer;
import com.gnovoab.casino.slot.testsupport.HttpStubServer.RecordedRequest;
import com.gnovoab.casino.slot.testsupport.HttpStubServer.StubResponse;
import com.gnovoab.casino.slot.testsupport.IntegrationJwksServer;
import com.gnovoab.casino.slot.testsupport.MutableClock;
import com.gnovoab.casino.slot.testsupport.RsaTestSupport;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import com.gnovoab.casino.slot.walletclient.http.CasinoWalletClient;
import com.gnovoab.casino.slot.walletclient.http.ServiceJwtMinter;
import com.gnovoab.casino.slot.walletclient.http.WalletResilience;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Import(SlotSagaWalletIntegrationTest.WalletTestConfig.class)
@DisplayName("Slot saga integration — real CasinoWalletClient + HTTP stub + PostgreSQL")
class SlotSagaWalletIntegrationTest {

  private static final String GAME = "classic-3reel";
  private static final String COIN20 = "{\"coinValueMinorUnits\":20}";
  private static final HttpStubServer WALLET_STUB = createWalletStub();

  private static HttpStubServer createWalletStub() {
    try {
      return new HttpStubServer();
    } catch (IOException ex) {
      throw new IllegalStateException("Unable to start wallet HTTP stub", ex);
    }
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    SlotEnginePostgres.register(registry);
    registry.add("slot.auth.jwks-url", () -> IntegrationJwksServer.get().url());
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class WalletTestConfig {

    @Bean
    @Primary
    public MutableClock mutableClock() {
      return new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
    }

    @Bean
    @Primary
    public ControllableRng controllableRng() {
      return new ControllableRng();
    }

    @Bean
    @Primary
    public WalletPort realCasinoWalletClient(
        MutableClock clock, SlotMetrics slotMetrics, TracePropagation tracePropagation) {
      String pem = privatePem();
      ServiceJwtMinter minter =
          new ServiceJwtMinter(
              "slot-key-1",
              ServiceJwtMinter.SERVICE_ISSUER,
              ServiceJwtMinter.WALLET_AUDIENCE,
              60,
              pem,
              null,
              clock);
      WalletResilience resilience =
          new WalletResilience(2, Duration.ofMillis(1), Duration.ofMillis(2), 4, clock);
      return new CasinoWalletClient(
          URI.create(WALLET_STUB.baseUrl()),
          minter,
          resilience,
          tracePropagation,
          slotMetrics,
          Duration.ofSeconds(1),
          Duration.ofSeconds(3),
          Duration.ofSeconds(3),
          Duration.ofSeconds(3));
    }

    private static String privatePem() {
      byte[] der = RsaTestSupport.sharedKeyPair().getPrivate().getEncoded();
      String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
      return "-----"
          + "BEGIN "
          + "PRIVATE KEY"
          + "-----\n"
          + body
          + "\n-----"
          + "END "
          + "PRIVATE KEY"
          + "-----";
    }
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private MutableClock clock;
  @Autowired private ControllableRng rng;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private RoundSaga saga;
  @Autowired private MathPackCatalog mathPackCatalog;
  @Autowired private WalletPort walletPort;

  @BeforeEach
  void setUp() {
    jdbc.update("DELETE FROM game_rounds");
    WALLET_STUB.reset();
    rng.resetLosing();
  }

  private String bearer(UUID player) {
    return "Bearer "
        + IntegrationJwksServer.get().signValidToken(player, clock.instant().getEpochSecond());
  }

  private MockHttpServletRequestBuilder postRound(UUID player, String key) {
    return post("/v1/slots/" + GAME + "/rounds")
        .header(HttpHeaders.AUTHORIZATION, bearer(player))
        .header("Idempotency-Key", key)
        .contentType(MediaType.APPLICATION_JSON)
        .content(COIN20);
  }

  private static String walletPath(UUID player, String resource) {
    return "/v1/internal/wallets/" + player + "/" + resource;
  }

  private static String receipt(
      String type, String amount, String balanceAfter, String externalReferenceId) {
    return "{\"type\":\""
        + type
        + "\",\"amount\":"
        + amount
        + ",\"balanceAfter\":"
        + balanceAfter
        + ",\"gameId\":\""
        + GAME
        + "\",\"externalReferenceId\":\""
        + externalReferenceId
        + "\"}";
  }

  private static String problem(String errorCode) {
    return "{\"type\":\"about:blank\",\"title\":\"Error\",\"status\":400,"
        + "\"detail\":\"detail\",\"errorCode\":\""
        + errorCode
        + "\"}";
  }

  private static String roundIdFromWager(RecordedRequest request) {
    return JsonPath.read(request.body(), "$.externalReferenceId");
  }

  private void respondConfirmedWager(UUID player) {
    WALLET_STUB.respondWith(
        walletPath(player, "wagers"),
        request ->
            StubResponse.json(200, receipt("WAGER", "1.00", "99.00", roundIdFromWager(request))));
  }

  private List<RecordedRequest> wagerRequests(UUID player) {
    String path = walletPath(player, "wagers");
    return WALLET_STUB.requests().stream().filter(request -> request.path().equals(path)).toList();
  }

  private List<RecordedRequest> payoutRequests(UUID player) {
    String path = walletPath(player, "payouts");
    return WALLET_STUB.requests().stream().filter(request -> request.path().equals(path)).toList();
  }

  @Test
  @DisplayName("Bean wiring uses the real CasinoWalletClient and confirmed losing spin settles")
  void confirmedLosingSpinUsesRealClient() throws Exception {
    assertThat(walletPort).isInstanceOf(CasinoWalletClient.class);
    UUID player = UUID.randomUUID();
    respondConfirmedWager(player);

    MvcResult result =
        mockMvc
            .perform(postRound(player, "saga-losing-01").header("X-Correlation-Id", "corr-saga-1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SETTLED"))
            .andExpect(content().string(containsString("\"totalWin\":0.00")))
            .andExpect(content().string(containsString("\"balanceAfterWager\":99.00")))
            .andExpect(content().string(containsString("\"balanceAfterPayout\":99.00")))
            .andReturn();

    String roundId = JsonPath.read(result.getResponse().getContentAsString(), "$.roundId");
    List<RecordedRequest> wagers = wagerRequests(player);
    assertThat(wagers).hasSize(1);
    RecordedRequest wager = wagers.get(0);
    assertThat(wager.header("Idempotency-Key")).isEqualTo("wager:" + roundId);
    assertThat(wager.header("Authorization")).startsWith("Bearer ");
    assertThat(wager.header("Authorization")).isNotEqualTo(bearer(player));
    assertThat(wager.header("X-Correlation-Id")).isEqualTo("corr-saga-1");
    assertThat(payoutRequests(player)).isEmpty();
    assertThat(rng.invocations()).isEqualTo(3);
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM game_rounds WHERE id = ?::uuid", String.class, roundId))
        .isEqualTo("SETTLED");
  }

  @Test
  @DisplayName(
      "Fresh ambiguous wager returns 202 WAGER_UNKNOWN and same-key replay returns 409 ROUND_IN_PROGRESS (T-1)")
  void ambiguousWagerReturns202AndInFlightReplay409() throws Exception {
    UUID player = UUID.randomUUID();
    WALLET_STUB.respondWith(
        walletPath(player, "wagers"), request -> StubResponse.of(502, "bad gateway"));

    MvcResult first =
        mockMvc
            .perform(postRound(player, "saga-unknown-01"))
            .andExpect(status().isAccepted())
            .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
            .andExpect(jsonPath("$.status").value("WAGER_UNKNOWN"))
            .andExpect(content().string(containsString("\"totalWin\":null")))
            .andReturn();
    String roundId = JsonPath.read(first.getResponse().getContentAsString(), "$.roundId");
    assertThat(wagerRequests(player)).hasSize(2);
    assertThat(payoutRequests(player)).isEmpty();
    assertThat(rng.invocations()).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT status || '|' || (next_retry_at = ?)::text || '|'"
                    + " || (lease_token IS NULL)::text FROM game_rounds WHERE id = ?::uuid",
                String.class,
                Timestamp.from(clock.instant().plusSeconds(30)),
                roundId))
        .isEqualTo("WAGER_UNKNOWN|true|true");

    mockMvc
        .perform(postRound(player, "saga-unknown-01"))
        .andExpect(status().isConflict())
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
        .andExpect(jsonPath("$.errorCode").value("ROUND_IN_PROGRESS"))
        .andExpect(jsonPath("$.roundId").value(roundId))
        .andExpect(jsonPath("$.roundStatus").value("WAGER_UNKNOWN"));
    assertThat(wagerRequests(player)).hasSize(2);
    assertThat(payoutRequests(player)).isEmpty();
    assertThat(rng.invocations()).isZero();
  }

  @Test
  @DisplayName(
      "Sticky ambiguity survives a later verified pre-commit rejection and persists WAGER_UNKNOWN")
  void stickyAmbiguityPersistsWagerUnknown() throws Exception {
    UUID player = UUID.randomUUID();
    AtomicInteger attempts = new AtomicInteger();
    WALLET_STUB.respondWith(
        walletPath(player, "wagers"),
        request -> {
          if (attempts.incrementAndGet() == 1) {
            return StubResponse.of(502, "bad gateway");
          }
          return StubResponse.problem(403, problem("SELF_EXCLUDED"));
        });

    MvcResult result =
        mockMvc
            .perform(postRound(player, "saga-sticky-01"))
            .andExpect(status().isAccepted())
            .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
            .andExpect(jsonPath("$.status").value("WAGER_UNKNOWN"))
            .andReturn();
    String roundId = JsonPath.read(result.getResponse().getContentAsString(), "$.roundId");
    List<RecordedRequest> wagers = wagerRequests(player);
    assertThat(wagers).hasSize(2);
    assertThat(wagers.get(1).header("Idempotency-Key")).isEqualTo("wager:" + roundId);
    assertThat(wagers.get(1).header("Authorization"))
        .isNotEqualTo(wagers.get(0).header("Authorization"));
    assertThat(payoutRequests(player)).isEmpty();
    assertThat(rng.invocations()).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT status || '|' || (failure_code IS NULL)::text FROM game_rounds"
                    + " WHERE id = ?::uuid",
                String.class,
                roundId))
        .isEqualTo("WAGER_UNKNOWN|true");
  }

  @Test
  @DisplayName(
      "Winning wager + transient payout stays PAYOUT_PENDING with steps[] and no payout balance")
  void winningSpinTransientPayout() throws Exception {
    UUID player = UUID.randomUUID();
    rng.resetWinningBellTripleCoin20();
    respondConfirmedWager(player);
    WALLET_STUB.respondWith(
        walletPath(player, "payouts"),
        request -> StubResponse.problem(503, problem("SERVICE_UNAVAILABLE")));

    MvcResult result =
        mockMvc
            .perform(postRound(player, "saga-payout-transient-01"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PAYOUT_PENDING"))
            .andExpect(content().string(containsString("\"totalWin\":50.00")))
            .andExpect(content().string(containsString("\"balanceAfterWager\":99.00")))
            .andExpect(content().string(containsString("\"balanceAfterPayout\":null")))
            .andExpect(content().string(containsString("\"type\":\"ROUND_COMPLETE\"")))
            .andReturn();
    String roundId = JsonPath.read(result.getResponse().getContentAsString(), "$.roundId");
    List<RecordedRequest> payouts = payoutRequests(player);
    assertThat(payouts).hasSize(2);
    assertThat(payouts)
        .allSatisfy(request ->
            assertThat(request.header("Idempotency-Key")).isEqualTo("payout:" + roundId));
    assertThat(
            jdbc.queryForObject(
                "SELECT status || '|' || (total_win_minor = 5000)::text || '|'"
                    + " || (balance_after_payout_minor IS NULL)::text || '|'"
                    + " || (next_retry_at = ?)::text || '|'"
                    + " || (lease_token IS NULL)::text FROM game_rounds WHERE id = ?::uuid",
                String.class,
                Timestamp.from(clock.instant().plusSeconds(30)),
                roundId))
        .isEqualTo("PAYOUT_PENDING|true|true|true|true");
  }

  @Test
  @DisplayName(
      "Non-retryable payout returns 200 RECONCILIATION_REQUIRED with persisted win evidence and replays (T-8)")
  void nonRetryablePayoutReturnsCommittedOutcome() throws Exception {
    UUID player = UUID.randomUUID();
    rng.resetWinningBellTripleCoin20();
    respondConfirmedWager(player);
    WALLET_STUB.respondWith(
        walletPath(player, "payouts"),
        request -> StubResponse.problem(422, problem("PAYOUT_WINDOW_EXPIRED")));

    MvcResult first =
        mockMvc
            .perform(postRound(player, "saga-payout-reconcile-01"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("RECONCILIATION_REQUIRED"))
            .andExpect(jsonPath("$.mathModelId").value("classic-3reel"))
            .andExpect(jsonPath("$.mathVersion").value("1.0.0"))
            .andExpect(jsonPath("$.steps[1].type").value("PAYLINE_WIN"))
            .andExpect(jsonPath("$.steps[2].totalWinMinorUnits").value(5000))
            .andExpect(content().string(containsString("\"totalWin\":50.00")))
            .andExpect(content().string(containsString("\"balanceAfterWager\":99.00")))
            .andExpect(content().string(containsString("\"balanceAfterPayout\":null")))
            .andReturn();
    String body = first.getResponse().getContentAsString();
    String roundId = JsonPath.read(body, "$.roundId");
    assertThat(payoutRequests(player)).hasSize(1);
    assertThat(payoutRequests(player).get(0).header("Idempotency-Key"))
        .isEqualTo("payout:" + roundId);
    assertThat(
            jdbc.queryForObject(
                "SELECT status || '|' || (total_win_minor = 5000)::text || '|'"
                    + " || (steps IS NOT NULL)::text || '|'"
                    + " || (balance_after_payout_minor IS NULL)::text FROM game_rounds"
                    + " WHERE id = ?::uuid",
                String.class,
                roundId))
        .isEqualTo("RECONCILIATION_REQUIRED|true|true|true");

    rng.resetLosing();
    mockMvc
        .perform(postRound(player, "saga-payout-reconcile-01"))
        .andExpect(status().isOk())
        .andExpect(content().string(body));
    assertThat(wagerRequests(player)).hasSize(1);
    assertThat(payoutRequests(player)).hasSize(1);
    assertThat(rng.invocations()).isZero();
  }

  @Test
  @DisplayName(
      "Guarded writes fence on expected status + lease token, re-read on 0 rows, and settle WAGER_UNKNOWN")
  void guardedWritesFenceAndResolveWagerUnknown() {
    UUID player = UUID.randomUUID();
    UUID tokenA = UUID.randomUUID();
    UUID tokenB = UUID.randomUUID();
    Instant now = clock.instant();
    UUID roundId = insertInitiated(player, "saga-guard-race-01", tokenA, now);

    GuardedTransition lostLease =
        saga.markWagerUnknown(
            new RoundFence(roundId, RoundStatus.INITIATED, tokenB), now.plusSeconds(30));
    assertThat(lostLease.applied()).isFalse();
    assertThat(lostLease.round().status()).isEqualTo(RoundStatus.INITIATED);
    assertThat(lostLease.round().leaseToken()).isEqualTo(tokenA);
    assertThat(rowStatus(roundId)).isEqualTo("INITIATED");

    GuardedTransition wonLease =
        saga.markWagerUnknown(
            new RoundFence(roundId, RoundStatus.INITIATED, tokenA), now.plusSeconds(30));
    assertThat(wonLease.applied()).isTrue();
    assertThat(wonLease.round().status()).isEqualTo(RoundStatus.WAGER_UNKNOWN);
    assertThat(rowStatus(roundId)).isEqualTo("WAGER_UNKNOWN");

    UUID claimToken = UUID.randomUUID();
    jdbc.update(
        """
        UPDATE game_rounds
        SET status = 'WAGER_UNKNOWN', next_retry_at = ?, locked_until = ?, lease_owner = ?,
            lease_token = ?, updated_at = ?
        WHERE id = ?
        """,
        Timestamp.from(now.plusSeconds(30)),
        Timestamp.from(now.plusSeconds(300)),
        "replica-1",
        claimToken,
        Timestamp.from(now),
        roundId);

    LoadedMathPack pack = mathPackCatalog.find("classic-3reel", "1.0.0").orElseThrow();
    rng.resetWinningBellTripleCoin20();
    RngCommit wrongStatus =
        saga.settleConfirmedWager(
            new RoundFence(roundId, RoundStatus.INITIATED, claimToken),
            pack,
            20L,
            9_900L,
            "replica-1",
            now.plusSeconds(300),
            now.plusSeconds(300));
    assertThat(wrongStatus.applied()).isFalse();
    assertThat(wrongStatus.round().status()).isEqualTo(RoundStatus.WAGER_UNKNOWN);

    RngCommit wrongToken =
        saga.settleConfirmedWager(
            new RoundFence(roundId, RoundStatus.WAGER_UNKNOWN, UUID.randomUUID()),
            pack,
            20L,
            9_900L,
            "replica-1",
            now.plusSeconds(300),
            now.plusSeconds(300));
    assertThat(wrongToken.applied()).isFalse();

    RngCommit resolved =
        saga.settleConfirmedWager(
            new RoundFence(roundId, RoundStatus.WAGER_UNKNOWN, claimToken),
            pack,
            20L,
            9_900L,
            "replica-1",
            now.plusSeconds(300),
            now.plusSeconds(300));
    assertThat(resolved.applied()).isTrue();
    assertThat(resolved.totalWinMinorUnits()).isEqualTo(5_000L);
    assertThat(resolved.round().status()).isEqualTo(RoundStatus.PAYOUT_PENDING);
    assertThat(resolved.round().leaseToken()).isEqualTo(claimToken);
    assertThat(rowStatus(roundId)).isEqualTo("PAYOUT_PENDING");
    String stepsAfterResolve = persistedSteps(roundId);
    assertThat(stepsAfterResolve).contains("PAYLINE_WIN");

    RngCommit noOverwrite =
        saga.settleConfirmedWager(
            new RoundFence(roundId, RoundStatus.WAGER_UNKNOWN, claimToken),
            pack,
            20L,
            9_900L,
            "replica-1",
            now.plusSeconds(300),
            now.plusSeconds(300));
    assertThat(noOverwrite.applied()).isFalse();
    assertThat(noOverwrite.round().status()).isEqualTo(RoundStatus.PAYOUT_PENDING);
    assertThat(persistedSteps(roundId)).isEqualTo(stepsAfterResolve);
  }

  private UUID insertInitiated(UUID player, String key, UUID leaseToken, Instant now) {
    UUID roundId = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO game_rounds (id, player_id, game_id, client_idempotency_key, request_hash,
            status, coin_value_minor, total_bet_minor, locked_until, lease_owner, lease_token,
            created_at, updated_at)
        VALUES (?, ?, ?, ?, ?, 'INITIATED', 20, 100, ?, ?, ?, ?, ?)
        """,
        roundId,
        player,
        GAME,
        key,
        CanonicalRequestHash.compute(GAME, 20L, 100L),
        Timestamp.from(now.plusSeconds(120)),
        "handler-a",
        leaseToken,
        Timestamp.from(now),
        Timestamp.from(now));
    return roundId;
  }

  private String rowStatus(UUID roundId) {
    return Objects.requireNonNull(
        jdbc.queryForObject("SELECT status FROM game_rounds WHERE id = ?", String.class, roundId));
  }

  private String persistedSteps(UUID roundId) {
    return Objects.requireNonNull(
        jdbc.queryForObject(
            "SELECT steps::text FROM game_rounds WHERE id = ?", String.class, roundId));
  }
}
