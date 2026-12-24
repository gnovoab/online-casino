package com.gnovoab.casino.slot.walletclient.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.testsupport.HttpStubServer;
import com.gnovoab.casino.slot.testsupport.HttpStubServer.RecordedRequest;
import com.gnovoab.casino.slot.testsupport.HttpStubServer.StubResponse;
import com.gnovoab.casino.slot.testsupport.RsaTestSupport;
import com.gnovoab.casino.slot.walletclient.LookupOutcome;
import com.gnovoab.casino.slot.walletclient.PayoutCommand;
import com.gnovoab.casino.slot.walletclient.PayoutOutcome;
import com.gnovoab.casino.slot.walletclient.WagerCommand;
import com.gnovoab.casino.slot.walletclient.WagerLookupCommand;
import com.gnovoab.casino.slot.walletclient.WagerOutcome;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("CasinoWalletClient — casino internal wallet HTTP adapter")
class CasinoWalletClientTest {

  private static final String GAME = "classic-3reel";
  private static final UUID PLAYER = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ROUND = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final long WAGER_AMOUNT = 250L;
  private static final long PAYOUT_AMOUNT = 1_250L;
  private static final String WAGER_KEY = "wager:" + ROUND;
  private static final String PAYOUT_KEY = "payout:" + ROUND;
  private static final String TRACEPARENT = "00-" + "a".repeat(32) + "-" + "b".repeat(16) + "-01";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC);
  private static final ServiceJwtMinter MINTER = minter();
  private static final Map<String, String> VALID_TRACE =
      Map.of(
          "X-Correlation-Id",
          "corr-123-abc",
          "traceparent",
          TRACEPARENT,
          "tracestate",
          "vendor=value");
  private static final Duration ONE_SECOND = Duration.ofSeconds(1);
  private static final Duration THREE_SECONDS = Duration.ofSeconds(3);
  private static final Duration SIX_SECONDS = Duration.ofSeconds(6);
  private static final Duration FOUR_HUNDRED_MILLIS = Duration.ofMillis(400);

  private HttpStubServer server;
  private SimpleMeterRegistry registry;
  private WalletResilience resilience;
  private CasinoWalletClient client;

  private static ServiceJwtMinter minter() {
    String pem = pem("PRIVATE KEY", RsaTestSupport.sharedKeyPair().getPrivate().getEncoded());
    return new ServiceJwtMinter(
        "slot-key-1",
        ServiceJwtMinter.SERVICE_ISSUER,
        ServiceJwtMinter.WALLET_AUDIENCE,
        60,
        pem,
        null,
        CLOCK);
  }

  private static String pem(String label, byte[] der) {
    String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
    return "-----" + "BEGIN " + label + "-----\n" + body + "\n-----" + "END " + label + "-----";
  }

  private static WalletResilience fastResilience(int maxAttempts, int concurrency) {
    return new WalletResilience(
        maxAttempts, Duration.ofMillis(1), Duration.ofMillis(2), concurrency, CLOCK);
  }

  private CasinoWalletClient newClient(
      URI baseUri,
      WalletResilience resilienceToUse,
      Map<String, String> traceHeaders,
      Duration connect,
      Duration wagerRead,
      Duration payoutRead,
      Duration lookupRead) {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("test");
    return new CasinoWalletClient(
        WalletEndpoint.of(baseUri.toString(), environment),
        MINTER,
        resilienceToUse,
        () -> traceHeaders,
        new SlotMetrics(registry),
        connect,
        wagerRead,
        payoutRead,
        lookupRead);
  }

  private CasinoWalletClient newClient(WalletResilience resilienceToUse) {
    return newClient(
        URI.create(server.baseUrl()),
        resilienceToUse,
        VALID_TRACE,
        ONE_SECOND,
        THREE_SECONDS,
        SIX_SECONDS,
        SIX_SECONDS);
  }

  @BeforeEach
  void setUp() throws IOException {
    server = new HttpStubServer();
    registry = new SimpleMeterRegistry();
    resilience = fastResilience(4, 4);
    client = newClient(resilience);
  }

  @AfterEach
  void tearDown() {
    server.close();
  }

  private static WagerCommand wagerCommand() {
    return new WagerCommand(ROUND, PLAYER, GAME, WAGER_AMOUNT, WAGER_KEY);
  }

  private static PayoutCommand payoutCommand() {
    return new PayoutCommand(ROUND, PLAYER, GAME, PAYOUT_AMOUNT, PAYOUT_KEY);
  }

  private static WagerLookupCommand lookupCommand() {
    return new WagerLookupCommand(ROUND, PLAYER, GAME, WAGER_AMOUNT);
  }

  private static String minor(long minorUnits) {
    return BigDecimal.valueOf(minorUnits, 2).toPlainString();
  }

  private static String receipt(
      String type, long amountMinor, long balanceAfterMinor, String gameId, UUID roundId) {
    return "{\"type\":\""
        + type
        + "\",\"amount\":"
        + minor(amountMinor)
        + ",\"balanceAfter\":"
        + minor(balanceAfterMinor)
        + ",\"gameId\":\""
        + gameId
        + "\",\"externalReferenceId\":\""
        + roundId
        + "\"}";
  }

  private static String problem(String errorCode) {
    return "{\"type\":\"about:blank\",\"title\":\"Error\",\"status\":400,"
        + "\"detail\":\"detail\",\"errorCode\":\""
        + errorCode
        + "\"}";
  }

  private double metric(String operation, String outcome) {
    Counter counter =
        registry
            .find(SlotMetrics.WALLET_OUTCOMES_COUNTER)
            .tags("operation", operation, "outcome", outcome)
            .counter();
    return counter == null ? 0.0 : counter.count();
  }

  private void assertNoWalletMetrics() {
    assertThat(registry.find(SlotMetrics.WALLET_OUTCOMES_COUNTER).counters()).isEmpty();
  }

  private static void sleepMillis(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
    }
  }

  @Test
  @DisplayName("POST wager sends signed deterministic request, confirms balance, and logs safely")
  void wagerPostsSignedRequestAndConfirmsBalance() {
    server.enqueue(StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    ch.qos.logback.classic.Logger logger =
        (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(CasinoWalletClient.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      WagerOutcome outcome = client.wager(wagerCommand(), () -> true);
      assertThat(outcome).isEqualTo(new WagerOutcome.Confirmed(9_750L));

      RecordedRequest request = server.requests().get(0);
      assertThat(request.method()).isEqualTo("POST");
      assertThat(request.path()).isEqualTo("/v1/internal/wallets/" + PLAYER + "/wagers");
      assertThat(request.header("Idempotency-Key")).isEqualTo(WAGER_KEY);
      String authorization = Objects.requireNonNull(request.header("Authorization"));
      assertThat(authorization).startsWith("Bearer ");
      String token = authorization.substring("Bearer ".length());
      assertThat(token.split("\\.")).hasSize(3);
      assertThat(request.header("Accept")).isEqualTo("application/json");
      assertThat(request.header("Content-Type")).isEqualTo("application/json");
      assertThat(request.header("X-Correlation-Id")).isEqualTo("corr-123-abc");
      assertThat(request.header("traceparent")).isEqualTo(TRACEPARENT);
      assertThat(request.header("tracestate")).isEqualTo("vendor=value");
      assertThat(request.body())
          .isEqualTo(
              "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\""
                  + ROUND
                  + "\"}");
      assertThat(metric("wager", "success")).isEqualTo(1.0);
      assertThat(appender.list)
          .extracting(ILoggingEvent::getFormattedMessage)
          .anySatisfy(message ->
              assertThat(message)
                  .contains("operation=wager")
                  .contains("gameId=classic-3reel")
                  .contains("roundId=" + ROUND)
                  .contains("outcome=success"));
      assertThat(appender.list)
          .allSatisfy(event ->
              assertThat(event.getFormattedMessage())
                  .doesNotContain(token)
                  .doesNotContain("Bearer")
                  .doesNotContain(PLAYER.toString())
                  .doesNotContain("PRIVATE KEY"));
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  @DisplayName("Outbound trace/correlation fallback generates UUID and drops invalid trace headers")
  void traceHeadersAreValidatedAndFallbackToUuid() {
    CasinoWalletClient fallbackClient =
        newClient(
            URI.create(server.baseUrl()),
            resilience,
            Map.of(
                "x-correlation-id", "bad id!",
                "traceparent", "not-a-traceparent",
                "tracestate", "bad\ntracestate"),
            ONE_SECOND,
            THREE_SECONDS,
            SIX_SECONDS,
            SIX_SECONDS);
    server.enqueue(StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    assertThat(fallbackClient.wager(wagerCommand(), () -> true))
        .isEqualTo(new WagerOutcome.Confirmed(9_750L));
    RecordedRequest request = server.requests().get(0);
    assertThat(request.header("X-Correlation-Id"))
        .matches("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    assertThat(request.header("traceparent")).isNull();
    assertThat(request.header("tracestate")).isNull();

    CasinoWalletClient lowercase =
        newClient(
            URI.create(server.baseUrl()),
            resilience,
            Map.of("x-correlation-id", "corr-lower-1", "TRACEPARENT", TRACEPARENT),
            ONE_SECOND,
            THREE_SECONDS,
            SIX_SECONDS,
            SIX_SECONDS);
    server.clearRequests();
    server.enqueue(StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    assertThat(lowercase.wager(wagerCommand(), () -> true))
        .isEqualTo(new WagerOutcome.Confirmed(9_750L));
    RecordedRequest lowerRequest = server.requests().get(0);
    assertThat(lowerRequest.header("X-Correlation-Id")).isEqualTo("corr-lower-1");
    assertThat(lowerRequest.header("traceparent")).isEqualTo(TRACEPARENT);
    assertThat(lowerRequest.header("tracestate")).isNull();
  }

  @Test
  @DisplayName("POST payout and GET lookup use deterministic keys, query encoding, and metrics")
  void payoutAndLookupHappyPaths() {
    server.enqueue(StubResponse.json(200, receipt("PAYOUT", PAYOUT_AMOUNT, 12_000L, GAME, ROUND)));
    PayoutOutcome payout = client.payout(payoutCommand());
    assertThat(payout).isEqualTo(new PayoutOutcome.Confirmed(12_000L));
    RecordedRequest payoutRequest = server.requests().get(0);
    assertThat(payoutRequest.method()).isEqualTo("POST");
    assertThat(payoutRequest.path()).isEqualTo("/v1/internal/wallets/" + PLAYER + "/payouts");
    assertThat(payoutRequest.header("Idempotency-Key")).isEqualTo(PAYOUT_KEY);
    assertThat(payoutRequest.body()).contains("\"amount\":12.50");
    assertThat(metric("payout", "success")).isEqualTo(1.0);

    server.clearRequests();
    server.enqueue(StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    LookupOutcome lookup = client.lookupWager(lookupCommand());
    assertThat(lookup).isEqualTo(new LookupOutcome.Found(9_750L));
    RecordedRequest lookupRequest = server.requests().get(0);
    assertThat(lookupRequest.method()).isEqualTo("GET");
    assertThat(lookupRequest.path())
        .isEqualTo("/v1/internal/wallets/" + PLAYER + "/ledger-entries");
    assertThat(lookupRequest.query())
        .isEqualTo("externalReferenceId=" + ROUND + "&type=WAGER&gameId=classic-3reel");
    assertThat(lookupRequest.header("Idempotency-Key")).isNull();
    assertThat(lookupRequest.header("Accept")).isEqualTo("application/json");
    assertThat(lookupRequest.header("X-Correlation-Id")).isEqualTo("corr-123-abc");
    assertThat(metric("lookup", "success")).isEqualTo(1.0);
  }

  @Test
  @DisplayName("Boundary validation rejects malformed commands before any HTTP or metric")
  void validatesCommandsAtBoundary() {
    List<WagerCommand> invalidWagers =
        List.of(
            new WagerCommand(ROUND, PLAYER, "BadGame", WAGER_AMOUNT, WAGER_KEY),
            new WagerCommand(ROUND, PLAYER, "", WAGER_AMOUNT, WAGER_KEY),
            new WagerCommand(ROUND, PLAYER, "a".repeat(65), WAGER_AMOUNT, WAGER_KEY),
            new WagerCommand(ROUND, PLAYER, GAME, 0L, WAGER_KEY),
            new WagerCommand(ROUND, PLAYER, GAME, -1L, WAGER_KEY),
            new WagerCommand(ROUND, PLAYER, GAME, 1_000_001L, WAGER_KEY),
            new WagerCommand(ROUND, PLAYER, GAME, WAGER_AMOUNT, "short"),
            new WagerCommand(ROUND, PLAYER, GAME, WAGER_AMOUNT, "bad key 123"),
            new WagerCommand(ROUND, PLAYER, GAME, WAGER_AMOUNT, "a".repeat(129)));
    for (WagerCommand command : invalidWagers) {
      assertThatThrownBy(() -> client.wager(command, () -> true))
          .isInstanceOf(IllegalArgumentException.class);
    }
    List<PayoutCommand> invalidPayouts =
        List.of(
            new PayoutCommand(ROUND, PLAYER, "BadGame", PAYOUT_AMOUNT, PAYOUT_KEY),
            new PayoutCommand(ROUND, PLAYER, GAME, 0L, PAYOUT_KEY),
            new PayoutCommand(ROUND, PLAYER, GAME, 100_000_001L, PAYOUT_KEY),
            new PayoutCommand(ROUND, PLAYER, GAME, PAYOUT_AMOUNT, "short"));
    for (PayoutCommand command : invalidPayouts) {
      assertThatThrownBy(() -> client.payout(command)).isInstanceOf(IllegalArgumentException.class);
    }
    List<WagerLookupCommand> invalidLookups =
        List.of(
            new WagerLookupCommand(ROUND, PLAYER, "BadGame", WAGER_AMOUNT),
            new WagerLookupCommand(ROUND, PLAYER, GAME, 0L),
            new WagerLookupCommand(ROUND, PLAYER, GAME, 1_000_001L));
    for (WagerLookupCommand command : invalidLookups) {
      assertThatThrownBy(() -> client.lookupWager(command))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThat(server.requests()).isEmpty();
    assertNoWalletMetrics();
  }

  @Test
  @DisplayName("Constructor rejects unsafe base URLs and non-positive timeouts")
  void validatesBaseUrlAndTimeouts() {
    List<String> invalidUrls =
        List.of(
            "ftp://casino:8080",
            "http://casino:8080",
            "https://user:pass@casino:8443",
            "https://casino:8443?x=1",
            "https://casino:8443#frag",
            "not-a-url");
    for (String url : invalidUrls) {
      assertThatThrownBy(() ->
              newClient(
                  URI.create(url),
                  resilience,
                  VALID_TRACE,
                  ONE_SECOND,
                  THREE_SECONDS,
                  SIX_SECONDS,
                  SIX_SECONDS))
          .isInstanceOf(IllegalStateException.class);
    }
    URI local = URI.create(server.baseUrl() + "/");
    assertThat(
            newClient(
                local,
                resilience,
                VALID_TRACE,
                ONE_SECOND,
                THREE_SECONDS,
                SIX_SECONDS,
                SIX_SECONDS))
        .isNotNull();
    List<Duration> timeouts = List.of(Duration.ZERO, Duration.ofMillis(-1), Duration.ofSeconds(1));
    for (int index = 0; index < 4; index++) {
      Duration connect = index == 0 ? timeouts.get(0) : ONE_SECOND;
      Duration wagerRead = index == 1 ? timeouts.get(1) : THREE_SECONDS;
      Duration payoutRead = index == 2 ? timeouts.get(0) : SIX_SECONDS;
      Duration lookupRead = index == 3 ? timeouts.get(1) : SIX_SECONDS;
      assertThatThrownBy(() ->
              newClient(local, resilience, VALID_TRACE, connect, wagerRead, payoutRead, lookupRead))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  @DisplayName("Verified casino pre-commit ProblemDetails map to typed pre-commit rejections")
  void recognizesVerifiedPreCommitRejections() {
    record Case(StubResponse response, WagerOutcome.PreCommitFailure expected) {}
    List<Case> cases =
        List.of(
            new Case(
                StubResponse.problem(403, problem("SELF_EXCLUDED")),
                WagerOutcome.PreCommitFailure.SELF_EXCLUDED),
            new Case(
                StubResponse.problem(422, problem("INSUFFICIENT_FUNDS")),
                WagerOutcome.PreCommitFailure.INSUFFICIENT_FUNDS),
            new Case(
                new StubResponse(
                    400,
                    Map.of("Content-Type", "Application/Problem+JSON ; charset=UTF-8"),
                    problem("VALIDATION_ERROR")),
                WagerOutcome.PreCommitFailure.OTHER),
            new Case(
                StubResponse.problem(401, problem("UNAUTHORIZED")),
                WagerOutcome.PreCommitFailure.OTHER),
            new Case(
                StubResponse.problem(403, problem("GAME_ACCESS_DENIED")),
                WagerOutcome.PreCommitFailure.OTHER),
            new Case(
                StubResponse.problem(404, problem("PLAYER_NOT_FOUND")),
                WagerOutcome.PreCommitFailure.OTHER),
            new Case(
                StubResponse.problem(409, problem("IDEMPOTENCY_KEY_CONFLICT")),
                WagerOutcome.PreCommitFailure.OTHER),
            new Case(
                StubResponse.problem(409, problem("EXTERNAL_REFERENCE_CONFLICT")),
                WagerOutcome.PreCommitFailure.OTHER),
            new Case(
                StubResponse.problem(413, problem("PAYLOAD_TOO_LARGE")),
                WagerOutcome.PreCommitFailure.OTHER));
    for (Case testCase : cases) {
      server.enqueue(testCase.response());
      assertThat(client.wager(wagerCommand(), () -> true))
          .as("status %s", testCase.response().status())
          .isEqualTo(new WagerOutcome.PreCommitRejected(testCase.expected()));
    }
    assertThat(server.requests()).hasSize(cases.size());
    assertThat(metric("wager", "nonretryable")).isEqualTo((double) cases.size());
  }

  @Test
  @DisplayName("Unverified or unrecognized 4xx responses stay ambiguous without retry")
  void unrecognized4xxIsAmbiguous() {
    List<StubResponse> responses =
        List.of(
            StubResponse.of(404, problem("PLAYER_NOT_FOUND")),
            StubResponse.json(403, problem("SELF_EXCLUDED")),
            StubResponse.problem(404, problem("UNKNOWN_CODE")),
            StubResponse.problem(418, problem("VALIDATION_ERROR")),
            StubResponse.of(400, ""));
    for (StubResponse response : responses) {
      server.enqueue(response);
      assertThat(client.wager(wagerCommand(), () -> true))
          .isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
    }
    assertThat(server.requests()).hasSize(responses.size());
    assertThat(metric("wager", "ambiguous")).isEqualTo((double) responses.size());
  }

  @Test
  @DisplayName("429 RATE_LIMIT_EXCEEDED honors clamped Retry-After and retries fresh JWTs")
  void wagerRateLimitRetriesWithClampedRetryAfter() {
    server.enqueue(StubResponse.withRetryAfter(429, problem("RATE_LIMIT_EXCEEDED"), "120"));
    server.enqueue(StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    long started = System.nanoTime();
    WagerOutcome outcome = client.wager(wagerCommand(), () -> true);
    long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();
    assertThat(outcome).isEqualTo(new WagerOutcome.Confirmed(9_750L));
    assertThat(server.requests()).hasSize(2);
    assertThat(elapsedMillis).isLessThan(1_500L);
    RecordedRequest first = server.requests().get(0);
    RecordedRequest second = server.requests().get(1);
    assertThat(second.header("Idempotency-Key")).isEqualTo(WAGER_KEY);
    assertThat(second.header("Authorization")).isNotEqualTo(first.header("Authorization"));
  }

  @Test
  @DisplayName("Retry-After parsing handles bounds and invalid values; exhausted 429 is pre-commit")
  void wagerRateLimitRetryAfterBoundsAndExhaustion() {
    resilience = fastResilience(5, 4);
    client = newClient(resilience);
    for (String retryAfter : List.of("   ", "120", "12345678901", "12x", "0")) {
      server.enqueue(StubResponse.withRetryAfter(429, problem("RATE_LIMIT_EXCEEDED"), retryAfter));
    }
    WagerOutcome outcome = client.wager(wagerCommand(), () -> true);
    assertThat(outcome)
        .isEqualTo(new WagerOutcome.PreCommitRejected(WagerOutcome.PreCommitFailure.OTHER));
    assertThat(server.requests()).hasSize(5);
    server.clearRequests();
    server.enqueue(StubResponse.withRetryAfter(429, problem("RATE_LIMIT_EXCEEDED"), "1"));
    server.enqueue(StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    assertThat(client.wager(wagerCommand(), () -> true))
        .isEqualTo(new WagerOutcome.Confirmed(9_750L));
  }

  @Test
  @DisplayName("Unverified 429 is retryable ambiguous but a later 200 still confirms")
  void unverifiedRateLimitRetriesAndCanConfirm() {
    resilience = fastResilience(2, 4);
    client = newClient(resilience);
    server.enqueue(StubResponse.of(429, "proxy rate limit"));
    server.enqueue(StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    assertThat(client.wager(wagerCommand(), () -> true))
        .isEqualTo(new WagerOutcome.Confirmed(9_750L));
    assertThat(server.requests()).hasSize(2);
  }

  @Test
  @DisplayName("Sticky ambiguity survives a later verified pre-commit rejection")
  void stickyAmbiguityForcesAmbiguousOutcome() {
    resilience = fastResilience(2, 4);
    client = newClient(resilience);
    server.enqueue(StubResponse.of(502, "bad gateway"));
    server.enqueue(StubResponse.problem(403, problem("SELF_EXCLUDED")));
    WagerOutcome outcome = client.wager(wagerCommand(), () -> true);
    assertThat(outcome).isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
    assertThat(server.requests()).hasSize(2);
    assertThat(metric("wager", "ambiguous")).isEqualTo(1.0);
  }

  @Test
  @DisplayName("Verified and unverified 503 follow pre-commit and ambiguous classifications")
  void serviceUnavailableClassification() {
    resilience = fastResilience(2, 4);
    client = newClient(resilience);
    server.enqueue(StubResponse.problem(503, problem("SERVICE_UNAVAILABLE")));
    server.enqueue(StubResponse.problem(503, problem("SERVICE_UNAVAILABLE")));
    assertThat(client.wager(wagerCommand(), () -> true))
        .isEqualTo(new WagerOutcome.PreCommitRejected(WagerOutcome.PreCommitFailure.OTHER));
    assertThat(server.requests()).hasSize(2);

    server.clearRequests();
    server.enqueue(StubResponse.of(503, "proxy unavailable"));
    server.enqueue(StubResponse.of(503, "proxy unavailable"));
    assertThat(client.wager(wagerCommand(), () -> true)).isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
    assertThat(server.requests()).hasSize(2);
  }

  @Test
  @DisplayName("5xx and malformed/mismatched receipts retry and map lawfully")
  void transientStatusesAndReceiptMismatches() {
    CasinoWalletClient oneAttempt = newClient(fastResilience(1, 4));
    for (int status : new int[] {500, 502, 504}) {
      server.enqueue(StubResponse.of(status, "error"));
      assertThat(oneAttempt.wager(wagerCommand(), () -> true))
          .isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
    }
    server.enqueue(StubResponse.json(200, "not-json"));
    assertThat(oneAttempt.wager(wagerCommand(), () -> true))
        .isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
    List<String> mismatches =
        List.of(
            receipt("PAYOUT", WAGER_AMOUNT, 9_750L, GAME, ROUND),
            receipt("WAGER", WAGER_AMOUNT, 9_750L, "other-game", ROUND),
            receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, UUID.randomUUID()),
            receipt("WAGER", WAGER_AMOUNT + 1, 9_750L, GAME, ROUND));
    for (String body : mismatches) {
      server.enqueue(StubResponse.json(200, body));
      assertThat(oneAttempt.wager(wagerCommand(), () -> true))
          .isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
    }
  }

  @Test
  @DisplayName("Pre-attempt guard is called before every attempt and denial stops without HTTP")
  void guardContractAndLeaseLost() {
    WagerOutcome denied = client.wager(wagerCommand(), () -> false);
    assertThat(denied).isEqualTo(WagerOutcome.LeaseLost.INSTANCE);
    assertThat(server.requests()).isEmpty();
    assertNoWalletMetrics();

    AtomicInteger guardChecks = new AtomicInteger();
    server.enqueue(StubResponse.problem(503, problem("SERVICE_UNAVAILABLE")));
    server.enqueue(StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    assertThat(
            client.wager(
                wagerCommand(),
                () -> {
                  guardChecks.incrementAndGet();
                  return true;
                }))
        .isEqualTo(new WagerOutcome.Confirmed(9_750L));
    assertThat(guardChecks.get()).isEqualTo(2);

    server.clearRequests();
    AtomicInteger attempts = new AtomicInteger();
    server.enqueue(StubResponse.problem(503, problem("SERVICE_UNAVAILABLE")));
    server.enqueue(StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    assertThat(client.wager(wagerCommand(), () -> attempts.incrementAndGet() == 1))
        .isEqualTo(WagerOutcome.LeaseLost.INSTANCE);
    assertThat(server.requests()).hasSize(1);
  }

  @Test
  @DisplayName("Errors thrown by the guard propagate; unexpected transient attempt maps ambiguous")
  void guardErrorAndTransientFallback() {
    assertThatThrownBy(() ->
            client.wager(
                wagerCommand(),
                () -> {
                  throw new AssertionError("boom");
                }))
        .isInstanceOf(AssertionError.class);
    assertThat(server.requests()).isEmpty();

    CasinoWalletClient oneAttempt = newClient(fastResilience(1, 4));
    WagerOutcome outcome =
        oneAttempt.wager(
            wagerCommand(),
            () -> {
              throw new WalletResilience.TransientAttemptException("not-an-attempt", 0);
            });
    assertThat(outcome).isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
    assertThat(server.requests()).isEmpty();
  }

  @Test
  @DisplayName("Circuit-open rejections map safely and emit bounded circuit_open labels")
  void circuitOpenAcrossOperations() {
    resilience.wager().circuitBreaker().transitionToOpenState();
    resilience.payout().circuitBreaker().transitionToOpenState();
    resilience.lookup().circuitBreaker().transitionToOpenState();
    assertThat(client.wager(wagerCommand(), () -> true))
        .isEqualTo(new WagerOutcome.PreCommitRejected(WagerOutcome.PreCommitFailure.OTHER));
    assertThat(client.payout(payoutCommand())).isEqualTo(PayoutOutcome.TransientFailure.INSTANCE);
    assertThat(client.lookupWager(lookupCommand()))
        .isEqualTo(LookupOutcome.TransientFailure.INSTANCE);
    assertThat(server.requests()).isEmpty();
    assertThat(metric("wager", "circuit_open")).isEqualTo(1.0);
    assertThat(metric("payout", "circuit_open")).isEqualTo(1.0);
    assertThat(metric("lookup", "circuit_open")).isEqualTo(1.0);
  }

  @Test
  @DisplayName("Bulkhead exhaustion fails closed per operation without HTTP")
  void bulkheadFullAcrossOperations() {
    resilience = fastResilience(4, 1);
    client = newClient(resilience);
    assertThat(resilience.wager().bulkhead().tryAcquirePermission()).isTrue();
    try {
      assertThat(client.wager(wagerCommand(), () -> true))
          .isEqualTo(new WagerOutcome.PreCommitRejected(WagerOutcome.PreCommitFailure.OTHER));
    } finally {
      resilience.wager().bulkhead().releasePermission();
    }
    assertThat(resilience.payout().bulkhead().tryAcquirePermission()).isTrue();
    try {
      assertThat(client.payout(payoutCommand())).isEqualTo(PayoutOutcome.TransientFailure.INSTANCE);
    } finally {
      resilience.payout().bulkhead().releasePermission();
    }
    assertThat(resilience.lookup().bulkhead().tryAcquirePermission()).isTrue();
    try {
      assertThat(client.lookupWager(lookupCommand()))
          .isEqualTo(LookupOutcome.TransientFailure.INSTANCE);
    } finally {
      resilience.lookup().bulkhead().releasePermission();
    }
    assertThat(server.requests()).isEmpty();
  }

  @Test
  @DisplayName("Responses are streamed with a 64KiB hard bound before parsing")
  void boundedResponseBodyBoundary() {
    CasinoWalletClient oneAttempt = newClient(fastResilience(1, 4));
    String valid = receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND);
    String exact = valid + " ".repeat(65_536 - valid.length());
    String oversized = valid + " ".repeat(65_537 - valid.length());
    server.enqueue(StubResponse.json(200, exact));
    assertThat(oneAttempt.wager(wagerCommand(), () -> true))
        .isEqualTo(new WagerOutcome.Confirmed(9_750L));
    server.enqueue(StubResponse.json(200, oversized));
    assertThat(oneAttempt.wager(wagerCommand(), () -> true))
        .isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
    server.enqueue(StubResponse.problem(403, problem("SELF_EXCLUDED") + " ".repeat(65_537)));
    assertThat(oneAttempt.wager(wagerCommand(), () -> true))
        .isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
  }

  @Test
  @DisplayName("Redirects are never followed")
  void redirectsAreNotFollowed() {
    CasinoWalletClient oneAttempt = newClient(fastResilience(1, 4));
    server.respondWith(
        "/v1/internal/wallets/" + PLAYER + "/wagers",
        request -> new StubResponse(302, Map.of("Location", "/redirected"), ""));
    server.respondWith(
        "/redirected",
        request -> StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    assertThat(oneAttempt.wager(wagerCommand(), () -> true))
        .isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
    assertThat(server.requests())
        .extracting(RecordedRequest::path)
        .containsExactly("/v1/internal/wallets/" + PLAYER + "/wagers");
  }

  @Test
  @DisplayName("Operation-specific read timeouts apply per call")
  void operationSpecificReadTimeouts() {
    server.respondWith(
        "/v1/internal/wallets/" + PLAYER + "/wagers",
        request -> {
          sleepMillis(120);
          return StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND));
        });
    server.respondWith(
        "/v1/internal/wallets/" + PLAYER + "/payouts",
        request -> {
          sleepMillis(120);
          return StubResponse.json(200, receipt("PAYOUT", PAYOUT_AMOUNT, 12_000L, GAME, ROUND));
        });
    server.respondWith(
        "/v1/internal/wallets/" + PLAYER + "/ledger-entries",
        request -> {
          sleepMillis(120);
          return StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND));
        });
    CasinoWalletClient slowWager =
        newClient(
            URI.create(server.baseUrl()),
            fastResilience(1, 4),
            VALID_TRACE,
            ONE_SECOND,
            Duration.ofMillis(30),
            ONE_SECOND,
            ONE_SECOND);
    assertThat(slowWager.wager(wagerCommand(), () -> true))
        .isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
    assertThat(slowWager.payout(payoutCommand())).isEqualTo(new PayoutOutcome.Confirmed(12_000L));
    assertThat(slowWager.lookupWager(lookupCommand())).isEqualTo(new LookupOutcome.Found(9_750L));
  }

  @Test
  @DisplayName("Connect refusal maps to pre-commit for wager and transient for payout/lookup")
  void connectRefusedIsNeverSent() throws IOException {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }
    URI closedUri = URI.create("http://127.0.0.1:" + closedPort);
    CasinoWalletClient dead =
        newClient(
            closedUri,
            fastResilience(2, 4),
            VALID_TRACE,
            FOUR_HUNDRED_MILLIS,
            THREE_SECONDS,
            SIX_SECONDS,
            SIX_SECONDS);
    assertThat(dead.wager(wagerCommand(), () -> true))
        .isEqualTo(new WagerOutcome.PreCommitRejected(WagerOutcome.PreCommitFailure.OTHER));
    assertThat(dead.payout(payoutCommand())).isEqualTo(PayoutOutcome.TransientFailure.INSTANCE);
    assertThat(dead.lookupWager(lookupCommand()))
        .isEqualTo(LookupOutcome.TransientFailure.INSTANCE);
  }

  @Test
  @DisplayName("Payout handles transient retries, receipt faults, and non-retryable 4xx")
  void payoutClassificationMatrix() {
    CasinoWalletClient retrying = newClient(fastResilience(2, 4));
    server.enqueue(StubResponse.withRetryAfter(429, problem("RATE_LIMIT_EXCEEDED"), "120"));
    server.enqueue(StubResponse.json(200, receipt("PAYOUT", PAYOUT_AMOUNT, 12_000L, GAME, ROUND)));
    assertThat(retrying.payout(payoutCommand())).isEqualTo(new PayoutOutcome.Confirmed(12_000L));
    assertThat(server.requests()).hasSize(2);

    server.clearRequests();
    server.enqueue(StubResponse.problem(503, problem("SERVICE_UNAVAILABLE")));
    server.enqueue(StubResponse.of(500, "error"));
    assertThat(retrying.payout(payoutCommand())).isEqualTo(PayoutOutcome.TransientFailure.INSTANCE);
    assertThat(server.requests()).hasSize(2);

    CasinoWalletClient oneAttempt = newClient(fastResilience(1, 4));
    server.enqueue(StubResponse.json(200, "not-json"));
    assertThat(oneAttempt.payout(payoutCommand()))
        .isEqualTo(PayoutOutcome.TransientFailure.INSTANCE);
    server.enqueue(StubResponse.json(200, receipt("WAGER", PAYOUT_AMOUNT, 12_000L, GAME, ROUND)));
    assertThat(oneAttempt.payout(payoutCommand())).isEqualTo(PayoutOutcome.NonRetryable.INSTANCE);
    server.enqueue(StubResponse.problem(422, problem("PAYOUT_WINDOW_EXPIRED")));
    assertThat(oneAttempt.payout(payoutCommand())).isEqualTo(PayoutOutcome.NonRetryable.INSTANCE);
    server.enqueue(StubResponse.problem(401, problem("UNAUTHORIZED")));
    assertThat(oneAttempt.payout(payoutCommand())).isEqualTo(PayoutOutcome.NonRetryable.INSTANCE);
    server.enqueue(StubResponse.of(204, ""));
    assertThat(oneAttempt.payout(payoutCommand()))
        .isEqualTo(PayoutOutcome.TransientFailure.INSTANCE);
  }

  @Test
  @DisplayName("Lookup classifies found, mismatch, not-found, unavailable, and transient outcomes")
  void lookupClassificationMatrix() {
    CasinoWalletClient oneAttempt = newClient(fastResilience(1, 4));
    server.enqueue(StubResponse.json(200, "not-json"));
    assertThat(oneAttempt.lookupWager(lookupCommand()))
        .isEqualTo(LookupOutcome.TransientFailure.INSTANCE);
    server.enqueue(StubResponse.json(200, receipt("PAYOUT", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    assertThat(oneAttempt.lookupWager(lookupCommand())).isEqualTo(LookupOutcome.Mismatch.INSTANCE);
    server.enqueue(StubResponse.problem(404, problem("LEDGER_ENTRY_NOT_FOUND")));
    assertThat(oneAttempt.lookupWager(lookupCommand())).isEqualTo(LookupOutcome.NotFound.INSTANCE);
    server.enqueue(StubResponse.problem(404, problem("PLAYER_NOT_FOUND")));
    assertThat(oneAttempt.lookupWager(lookupCommand()))
        .isEqualTo(LookupOutcome.Unavailable.INSTANCE);
    server.enqueue(StubResponse.of(404, problem("LEDGER_ENTRY_NOT_FOUND")));
    assertThat(oneAttempt.lookupWager(lookupCommand()))
        .isEqualTo(LookupOutcome.Unavailable.INSTANCE);
    server.enqueue(StubResponse.problem(403, problem("GAME_ACCESS_DENIED")));
    assertThat(oneAttempt.lookupWager(lookupCommand()))
        .isEqualTo(LookupOutcome.Unavailable.INSTANCE);
    server.enqueue(StubResponse.of(204, ""));
    assertThat(oneAttempt.lookupWager(lookupCommand()))
        .isEqualTo(LookupOutcome.TransientFailure.INSTANCE);

    CasinoWalletClient retrying = newClient(fastResilience(2, 4));
    server.enqueue(StubResponse.withRetryAfter(429, problem("RATE_LIMIT_EXCEEDED"), "120"));
    server.enqueue(StubResponse.json(200, receipt("WAGER", WAGER_AMOUNT, 9_750L, GAME, ROUND)));
    assertThat(retrying.lookupWager(lookupCommand())).isEqualTo(new LookupOutcome.Found(9_750L));
    server.enqueue(StubResponse.problem(500, problem("SERVICE_UNAVAILABLE")));
    server.enqueue(StubResponse.of(500, "error"));
    assertThat(retrying.lookupWager(lookupCommand()))
        .isEqualTo(LookupOutcome.TransientFailure.INSTANCE);
  }

  @Test
  @DisplayName("WAGER treats codes owned by other operations as ambiguous, never pre-commit")
  void wagerCrossOperationCodesStayAmbiguous() {
    Map<String, Integer> codes =
        Map.of(
            "FORBIDDEN", 403,
            "LEDGER_ENTRY_NOT_FOUND", 404,
            "GAME_MISMATCH", 409,
            "SETTLEMENT_CONFLICT", 409,
            "WAGER_NOT_FOUND", 422,
            "PAYOUT_WINDOW_EXPIRED", 422,
            "REFUND_WINDOW_EXPIRED", 422,
            "REFUND_EXCEEDS_WAGER", 422);
    codes.forEach((code, status) -> {
      server.enqueue(StubResponse.problem(status, problem(code)));
      assertThat(client.wager(wagerCommand(), () -> true))
          .as(code)
          .isEqualTo(WagerOutcome.Ambiguous.INSTANCE);
    });
    assertThat(server.requests()).hasSize(codes.size());
  }

  @Test
  @DisplayName("PAYOUT halts only on its own verified codes; anything else stays pending unretried")
  void payoutUnrecognized4xxStaysPending() {
    List<StubResponse> responses =
        List.of(
            StubResponse.problem(403, problem("SELF_EXCLUDED")),
            StubResponse.problem(404, problem("LEDGER_ENTRY_NOT_FOUND")),
            StubResponse.problem(422, problem("INSUFFICIENT_FUNDS")),
            StubResponse.problem(422, problem("REFUND_WINDOW_EXPIRED")),
            StubResponse.json(422, problem("PAYOUT_WINDOW_EXPIRED")),
            StubResponse.of(403, "denied by proxy"));
    for (StubResponse response : responses) {
      server.enqueue(response);
      assertThat(client.payout(payoutCommand()))
          .as("status %s", response.status())
          .isEqualTo(PayoutOutcome.TransientFailure.INSTANCE);
    }
    assertThat(server.requests()).hasSize(responses.size());
  }

  @Test
  @DisplayName("PAYOUT halts on the first 409 idempotency or settlement conflict")
  void payoutConflictHaltsOnFirstOccurrence() {
    CasinoWalletClient retrying = newClient(fastResilience(2, 4));
    List<String> codes = List.of("IDEMPOTENCY_KEY_CONFLICT", "SETTLEMENT_CONFLICT");
    for (String code : codes) {
      server.enqueue(StubResponse.problem(409, problem(code)));
      assertThat(retrying.payout(payoutCommand()))
          .as(code)
          .isEqualTo(PayoutOutcome.NonRetryable.INSTANCE);
    }
    assertThat(server.requests()).hasSize(codes.size());
  }

  @Test
  @DisplayName("LOOKUP reports not-found only for LEDGER_ENTRY_NOT_FOUND")
  void lookupCrossOperationCodesAreNeverNotFound() {
    for (String code : List.of("WAGER_NOT_FOUND", "PLAYER_NOT_FOUND", "SELF_EXCLUDED")) {
      server.enqueue(StubResponse.problem(404, problem(code)));
      assertThat(client.lookupWager(lookupCommand()))
          .as(code)
          .isEqualTo(LookupOutcome.Unavailable.INSTANCE);
    }
  }
}
