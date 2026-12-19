package com.gnovoab.virtualsports.football.sportsbook.walletclient.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.config.WalletProperties;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer;
import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer.StubResponse;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import com.gnovoab.virtualsports.football.sportsbook.support.TestKeys;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.LookupEntry;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.LookupOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WagerOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCreditOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.Sleeper;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletOperation;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletPacerRegistry;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletResilienceRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("NullAway")
class HttpWalletClientTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final KeyPair pair = TestKeys.rsa();
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final UUID playerId = UUID.randomUUID();
  private final UUID betId = UUID.randomUUID();
  private final List<Duration> sleeps = new ArrayList<>();
  private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
  private WalletResilienceRegistry resilience;
  private HttpStubServer server;
  private HttpWalletClient client;
  private WalletProperties properties;

  @BeforeEach
  void setUp() throws Exception {
    server = new HttpStubServer();
    properties = properties(server.baseUrl(), 100);
    client = build(properties);
  }

  private WalletProperties properties(String baseUrl, int perMinute) {
    return new WalletProperties(
        URI.create(baseUrl),
        "virtual-football",
        List.of("virtual-football"),
        new WalletProperties.RateLimits(perMinute, perMinute, perMinute, perMinute),
        new WalletProperties.Timeouts(
            Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(6)),
        new WalletProperties.Retry(4, Duration.ofMillis(1), Duration.ofMillis(2)),
        Duration.ofSeconds(60),
        Duration.ofMinutes(10),
        new WalletProperties.ServiceJwt(
            "virtual-football",
            "virtual-football",
            "casino-wallet-internal",
            "kid-1",
            "",
            Duration.ofSeconds(60)));
  }

  private HttpWalletClient build(WalletProperties props) {
    return build(props, sleeps::add, meterRegistry);
  }

  private HttpWalletClient build(
      WalletProperties props, Sleeper sleeper, SimpleMeterRegistry registry) {
    ServiceJwtMinter minter =
        new ServiceJwtMinter(
            (java.security.interfaces.RSAPrivateKey) pair.getPrivate(),
            props.serviceJwt(),
            clock,
            JSON);
    WalletResilienceRegistry resilience =
        new WalletResilienceRegistry(props, sleeper, clock, registry);
    this.resilience = resilience;
    return new HttpWalletClient(
        props,
        minter,
        new WalletPacerRegistry(props, clock),
        resilience,
        JSON,
        org.springframework.web.client.RestClient.builder().build(),
        org.springframework.web.client.RestClient.builder().build(),
        org.springframework.web.client.RestClient.builder().build(),
        org.springframework.web.client.RestClient.builder().build());
  }

  private WalletProperties propertiesWithRetry(
      String baseUrl, Duration baseBackoff, Duration maxBackoff) {
    return new WalletProperties(
        URI.create(baseUrl),
        "virtual-football",
        List.of("virtual-football"),
        new WalletProperties.RateLimits(100, 100, 100, 100),
        new WalletProperties.Timeouts(
            Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(6)),
        new WalletProperties.Retry(4, baseBackoff, maxBackoff),
        Duration.ofSeconds(60),
        Duration.ofMinutes(10),
        new WalletProperties.ServiceJwt(
            "virtual-football",
            "virtual-football",
            "casino-wallet-internal",
            "kid-1",
            "",
            Duration.ofSeconds(60)),
        new WalletProperties.Concurrency(4));
  }

  private WalletProperties properties(
      String baseUrl, int perMinute, int maxConcurrentCalls, Duration maxBackoff) {
    return new WalletProperties(
        URI.create(baseUrl),
        "virtual-football",
        List.of("virtual-football"),
        new WalletProperties.RateLimits(perMinute, perMinute, perMinute, perMinute),
        new WalletProperties.Timeouts(
            Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(6)),
        new WalletProperties.Retry(4, Duration.ofMillis(1), maxBackoff),
        Duration.ofSeconds(60),
        Duration.ofMinutes(10),
        new WalletProperties.ServiceJwt(
            "virtual-football",
            "virtual-football",
            "casino-wallet-internal",
            "kid-1",
            "",
            Duration.ofSeconds(60)),
        new WalletProperties.Concurrency(maxConcurrentCalls));
  }

  @AfterEach
  void tearDown() {
    server.close();
  }

  private String receipt(String type, String amount, UUID bet, String gameId, UUID txId) {
    return "{\"transactionId\":\""
        + txId
        + "\",\"walletId\":\""
        + playerId
        + "\",\"type\":\""
        + type
        + "\",\"amount\":"
        + amount
        + ",\"balanceAfter\":97.50,\"gameId\":\""
        + gameId
        + "\",\"externalReferenceId\":\""
        + bet
        + "\",\"createdAt\":\"2026-12-17T12:00:00Z\"}";
  }

  private StubResponse ok(String type, String amount) {
    return StubResponse.of(
        200, receipt(type, amount, betId, "virtual-football", UUID.randomUUID()));
  }

  private void enqueueTransient(StubResponse response) {
    for (int i = 0; i < 4; i++) {
      server.enqueue(response);
    }
  }

  @Test
  void wagerSendsContractHeadersAndConfirms() {
    server.enqueue(ok("WAGER", "2.50"));
    WalletCallContext ctx =
        new WalletCallContext(
            "corr-1", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "gnovoab=x");
    WagerOutcome outcome = client.wager(playerId, betId, new BigDecimal("2.50"), ctx);
    assertThat(outcome).isInstanceOf(WagerOutcome.Confirmed.class);
    WagerOutcome.Confirmed confirmed = (WagerOutcome.Confirmed) outcome;
    assertThat(confirmed.balanceAfter()).isEqualByComparingTo("97.50");
    HttpStubServer.RecordedRequest request = server.requests().get(0);
    assertThat(request.method()).isEqualTo("POST");
    assertThat(request.path()).isEqualTo("/v1/internal/wallets/" + playerId + "/wagers");
    assertThat(request.header("authorization")).startsWith("Bearer ");
    assertThat(request.header("Idempotency-Key")).isEqualTo("wager:" + betId);
    assertThat(request.header("X-Correlation-Id")).isEqualTo("corr-1");
    assertThat(request.header("traceparent")).startsWith("00-4bf92f");
    assertThat(request.header("tracestate")).isEqualTo("gnovoab=x");
    assertThat(JSON.readTree(request.body()).get("gameId").asString())
        .isEqualTo("virtual-football");
    assertThat(JSON.readTree(request.body()).get("amount").decimalValue())
        .isEqualByComparingTo("2.50");
    assertThat(JSON.readTree(request.body()).get("externalReferenceId").asString())
        .isEqualTo(betId.toString());
  }

  @Test
  void wagerUsesValidCorrelationOrDefaultAndRetriesSameKey() {
    server.enqueue(StubResponse.of(200, "{}"));
    server.enqueue(ok("WAGER", "2.50"));
    WagerOutcome outcome =
        client.wager(playerId, betId, new BigDecimal("2.50"), WalletCallContext.empty());
    assertThat(outcome).isInstanceOf(WagerOutcome.Confirmed.class);
    assertThat(server.requests()).hasSize(2);
    assertThat(sleeps).hasSize(1);
    assertThat(server.requests().get(0).header("Idempotency-Key"))
        .isEqualTo(server.requests().get(1).header("Idempotency-Key"));
    assertThat(server.requests().get(0).header("X-Correlation-Id")).isNotBlank();
    WalletCallContext badCorrelation = new WalletCallContext("bad correlation!", null, null);
    server.enqueue(ok("WAGER", "2.50"));
    assertThat(client.wager(playerId, betId, new BigDecimal("2.50"), badCorrelation))
        .isInstanceOf(WagerOutcome.Confirmed.class);
  }

  @Test
  void wagerMapsTerminalRejections() {
    server.enqueue(StubResponse.of(403, "{\"errorCode\":\"SELF_EXCLUDED\"}"));
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(
            new WagerOutcome.Rejected(
                SportsbookErrorCode.SELF_EXCLUDED.name(), 403, SportsbookErrorCode.SELF_EXCLUDED));
    server.enqueue(StubResponse.of(422, "{\"errorCode\":\"INSUFFICIENT_FUNDS\"}"));
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(
            new WagerOutcome.Rejected(
                SportsbookErrorCode.INSUFFICIENT_FUNDS.name(),
                422,
                SportsbookErrorCode.INSUFFICIENT_FUNDS));
    server.enqueue(StubResponse.of(422, "{\"errorCode\":\"GAME_ACCESS_DENIED\"}"));
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(
            new WagerOutcome.Rejected(
                SportsbookErrorCode.WAGER_REJECTED.name(),
                422,
                SportsbookErrorCode.WAGER_REJECTED));
    server.enqueue(StubResponse.of(403, "{}"));
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(
            new WagerOutcome.Rejected(
                SportsbookErrorCode.WAGER_REJECTED.name(),
                422,
                SportsbookErrorCode.WAGER_REJECTED));
    server.enqueue(StubResponse.of(503, "{\"errorCode\":\"SERVICE_UNAVAILABLE\"}"));
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(
            new WagerOutcome.Rejected(
                SportsbookErrorCode.SERVICE_UNAVAILABLE.name(),
                503,
                SportsbookErrorCode.SERVICE_UNAVAILABLE));
  }

  @Test
  void createFactoryBuildsProductionClient() {
    WalletProperties props = properties(server.baseUrl(), 100);
    HttpWalletClient created =
        HttpWalletClient.create(
            props,
            new ServiceJwtMinter(
                (java.security.interfaces.RSAPrivateKey) pair.getPrivate(),
                props.serviceJwt(),
                clock,
                JSON),
            new WalletPacerRegistry(props, clock),
            new WalletResilienceRegistry(props, Sleeper.noOp(), clock, new SimpleMeterRegistry()),
            JSON);
    assertThat(created).isNotNull();
  }

  @Test
  void wagerRetriesTransientResponsesThenReturnsAmbiguous() {
    server
        .enqueue(StubResponse.of(429, ""))
        .enqueue(StubResponse.of(502, ""))
        .enqueue(StubResponse.of(503, "not-problem"))
        .enqueue(StubResponse.of(504, ""));
    WagerOutcome outcome = client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty());
    assertThat(outcome).isInstanceOf(WagerOutcome.Ambiguous.class);
    assertThat(server.requests()).hasSize(4);
    assertThat(sleeps).hasSize(3);
  }

  @Test
  void wagerTreats500And3xxAsAmbiguousRetries() {
    server.enqueue(StubResponse.of(400, ""));
    // A verified terminal rejection with no prior ambiguity maps to Rejected.
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Rejected.class);
    server
        .enqueue(StubResponse.of(500, ""))
        .enqueue(StubResponse.of(500, ""))
        .enqueue(StubResponse.of(500, ""))
        .enqueue(StubResponse.of(500, ""));
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Ambiguous.class);
  }

  @Test
  void wagerStickyAmbiguityNeverMapsLaterRejectionToFailed() {
    server
        .enqueue(StubResponse.of(502, ""))
        .enqueue(StubResponse.of(403, "{\"errorCode\":\"SELF_EXCLUDED\"}"));
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Ambiguous.class);
    server
        .enqueue(StubResponse.of(500, ""))
        .enqueue(StubResponse.of(399, ""))
        .enqueue(StubResponse.of(400, ""));
    // 399 is treated as unclassified ambiguous, so the later 400 must stay WAGER_UNKNOWN.
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Ambiguous.class);
  }

  @Test
  void wagerTransientThenSuccessConfirms() {
    server.enqueue(StubResponse.of(429, "")).enqueue(ok("WAGER", "1.00"));
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Confirmed.class);
  }

  @Test
  void wagerMismatchedReceiptStaysAmbiguous() {
    server.enqueue(
        StubResponse.of(
            200, receipt("WAGER", "9.99", betId, "virtual-football", UUID.randomUUID())));
    server.enqueue(
        StubResponse.of(200, receipt("WAGER", "1.00", betId, "other-game", UUID.randomUUID())));
    server.enqueue(
        StubResponse.of(
            200, receipt("PAYOUT", "1.00", betId, "virtual-football", UUID.randomUUID())));
    server.enqueue(
        StubResponse.of(
            200,
            receipt("WAGER", "1.00", UUID.randomUUID(), "virtual-football", UUID.randomUUID())));
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Ambiguous.class);
  }

  @Test
  void wagerNetworkFailureIsAmbiguousAndPacerRejectsWithoutHttp() {
    HttpStubServer dead = null;
    try {
      dead = new HttpStubServer();
      String base = dead.baseUrl();
      dead.close();
      WalletProperties props = properties(base, 100);
      HttpWalletClient broken =
          new HttpWalletClient(
              props,
              new ServiceJwtMinter(
                  (java.security.interfaces.RSAPrivateKey) pair.getPrivate(),
                  props.serviceJwt(),
                  clock,
                  JSON),
              new WalletPacerRegistry(props, clock),
              new WalletResilienceRegistry(props, Sleeper.noOp(), clock, new SimpleMeterRegistry()),
              JSON,
              org.springframework.web.client.RestClient.builder().build(),
              org.springframework.web.client.RestClient.builder().build(),
              org.springframework.web.client.RestClient.builder().build(),
              org.springframework.web.client.RestClient.builder().build());
      assertThat(broken.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
          .isInstanceOf(WagerOutcome.Ambiguous.class);
    } catch (Exception ex) {
      throw new RuntimeException(ex);
    }
    WalletProperties limited = properties(server.baseUrl(), 1);
    HttpWalletClient limitedClient = build(limited);
    server.enqueue(ok("WAGER", "1.00"));
    assertThat(limitedClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Confirmed.class);
    int beforeDenied = server.requests().size();
    assertThat(limitedClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Ambiguous.class);
    assertThat(server.requests()).hasSize(beforeDenied);
  }

  @Test
  void payoutHandlesSuccessRetryableRejectedAndPacer() {
    server.enqueue(ok("PAYOUT", "5.25"));
    WalletCreditOutcome success =
        client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty());
    assertThat(success).isInstanceOf(WalletCreditOutcome.Succeeded.class);
    assertThat(server.requests().get(0).path()).endsWith("/payouts");
    assertThat(server.requests().get(0).header("Idempotency-Key")).isEqualTo("payout:" + betId);
    assertThat(JSON.readTree(server.requests().get(0).body()).has("reason")).isFalse();

    server.enqueue(
        StubResponse.of(
            200, receipt("REFUND", "5.25", betId, "virtual-football", UUID.randomUUID())));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("INVALID_RESPONSE", null));

    server.enqueue(StubResponse.of(200, "not-json"));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("INVALID_RESPONSE", null));

    server.enqueue(
        new StubResponse(
            429, Map.of("Retry-After", "7"), "{\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}"));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("RATE_LIMIT_EXCEEDED", 7));

    server.enqueue(StubResponse.of(409, "{\"errorCode\":\"SETTLEMENT_CONFLICT\"}"));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Rejected(409, "SETTLEMENT_CONFLICT"));

    server.enqueue(StubResponse.of(400, ""));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Rejected(400, "WALLET_REJECTED"));

    enqueueTransient(StubResponse.of(399, ""));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null));

    enqueueTransient(StubResponse.of(500, ""));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null));

    enqueueTransient(StubResponse.of(503, ""));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null));

    enqueueTransient(
        new StubResponse(
            503, Map.of("Retry-After", "bad"), "{\"errorCode\":\"SERVICE_UNAVAILABLE\"}"));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("SERVICE_UNAVAILABLE", null));

    WalletProperties limited = properties(server.baseUrl(), 1);
    HttpWalletClient limitedClient = build(limited);
    server.enqueue(ok("PAYOUT", "5.25"));
    assertThat(
            limitedClient.payout(
                playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isInstanceOf(WalletCreditOutcome.Succeeded.class);
    assertThat(
            limitedClient.payout(
                playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("LOCAL_RATE_LIMIT", 1));
  }

  @Test
  void refundSendsReasonAndMapsOutcomes() {
    server.enqueue(ok("REFUND", "2.50"));
    WalletCreditOutcome outcome =
        client.refund(
            playerId,
            betId,
            new BigDecimal("2.50"),
            RefundReason.REJECTED_WAGER,
            new WalletCallContext("corr-2", null, null));
    assertThat(outcome).isInstanceOf(WalletCreditOutcome.Succeeded.class);
    HttpStubServer.RecordedRequest request = server.requests().get(0);
    assertThat(request.path()).endsWith("/refunds");
    assertThat(request.header("Idempotency-Key")).isEqualTo("refund:" + betId);
    assertThat(request.header("X-Correlation-Id")).isEqualTo("corr-2");
    assertThat(JSON.readTree(request.body()).get("reason").asString()).isEqualTo("REJECTED_WAGER");

    server.enqueue(StubResponse.of(422, "{\"errorCode\":\"REFUND_WINDOW_EXPIRED\"}"));
    assertThat(
            client.refund(
                playerId,
                betId,
                new BigDecimal("2.50"),
                RefundReason.VOID,
                WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Rejected(422, "REFUND_WINDOW_EXPIRED"));
  }

  @Test
  void refundNetworkFailureIsRetryable() {
    HttpStubServer dead;
    try {
      dead = new HttpStubServer();
      WalletProperties props = properties(dead.baseUrl(), 100);
      dead.close();
      HttpWalletClient broken =
          new HttpWalletClient(
              props,
              new ServiceJwtMinter(
                  (java.security.interfaces.RSAPrivateKey) pair.getPrivate(),
                  props.serviceJwt(),
                  clock,
                  JSON),
              new WalletPacerRegistry(props, clock),
              new WalletResilienceRegistry(props, Sleeper.noOp(), clock, new SimpleMeterRegistry()),
              JSON,
              org.springframework.web.client.RestClient.builder().build(),
              org.springframework.web.client.RestClient.builder().build(),
              org.springframework.web.client.RestClient.builder().build(),
              org.springframework.web.client.RestClient.builder().build());
      assertThat(
              broken.refund(
                  playerId, betId, BigDecimal.ONE, RefundReason.VOID, WalletCallContext.empty()))
          .isEqualTo(new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null));
    } catch (Exception ex) {
      throw new RuntimeException(ex);
    }
  }

  @Test
  void lookupFoundNotFoundRejectedRetryableAndNoIdempotencyKey() {
    server.enqueue(ok("WAGER", "2.50"));
    LookupOutcome found =
        client.lookupWager(
            playerId,
            betId,
            new WalletCallContext(
                "corr-3", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "gnovoab=x"));
    assertThat(found).isInstanceOf(LookupOutcome.Found.class);
    LookupEntry entry = ((LookupOutcome.Found) found).entry();
    assertThat(entry.type()).isEqualTo("WAGER");
    assertThat(entry.externalReferenceId()).isEqualTo(betId.toString());
    HttpStubServer.RecordedRequest request = server.requests().get(0);
    assertThat(request.method()).isEqualTo("GET");
    assertThat(request.path()).isEqualTo("/v1/internal/wallets/" + playerId + "/ledger-entries");
    assertThat(request.query())
        .contains("externalReferenceId=" + betId)
        .contains("type=WAGER")
        .contains("gameId=virtual-football");
    assertThat(request.header("Idempotency-Key")).isNull();
    assertThat(request.header("X-Correlation-Id")).isEqualTo("corr-3");
    assertThat(request.header("traceparent")).startsWith("00-4bf92f");
    assertThat(request.header("tracestate")).isEqualTo("gnovoab=x");

    server.enqueue(StubResponse.of(404, "{\"errorCode\":\"LEDGER_ENTRY_NOT_FOUND\"}"));
    assertThat(client.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isInstanceOf(LookupOutcome.NotFound.class);

    server.enqueue(StubResponse.of(404, "{\"errorCode\":\"PLAYER_NOT_FOUND\"}"));
    assertThat(client.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Rejected(404, "PLAYER_NOT_FOUND"));

    server.enqueue(StubResponse.of(200, "{}"));
    assertThat(client.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("INVALID_RESPONSE", null));

    server.enqueue(
        new StubResponse(
            429, Map.of("Retry-After", "3"), "{\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}"));
    assertThat(client.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("RATE_LIMIT_EXCEEDED", 3));

    server.enqueue(StubResponse.of(400, ""));
    assertThat(client.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Rejected(400, "WALLET_REJECTED"));

    enqueueTransient(StubResponse.of(399, ""));
    assertThat(client.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("WALLET_UNAVAILABLE", null));

    enqueueTransient(StubResponse.of(500, ""));
    assertThat(client.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("WALLET_UNAVAILABLE", null));

    server.enqueue(
        new StubResponse(
            429, Map.of("Retry-After", "0"), "{\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}"));
    assertThat(client.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("RATE_LIMIT_EXCEEDED", 0));

    server.enqueue(
        new StubResponse(
            429, Map.of("Retry-After", "-1"), "{\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}"));
    assertThat(client.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("RATE_LIMIT_EXCEEDED", null));

    enqueueTransient(StubResponse.of(503, ""));
    assertThat(client.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("WALLET_UNAVAILABLE", null));

    WalletProperties limited = properties(server.baseUrl(), 1);
    HttpWalletClient limitedClient = build(limited);
    server.enqueue(ok("WAGER", "2.50")).enqueue(ok("WAGER", "2.50"));
    assertThat(limitedClient.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isInstanceOf(LookupOutcome.Found.class);
    assertThat(limitedClient.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("LOCAL_RATE_LIMIT", 1));
  }

  @Test
  void lookupNetworkFailureIsRetryable() throws Exception {
    HttpStubServer dead = new HttpStubServer();
    WalletProperties props = properties(dead.baseUrl(), 100);
    dead.close();
    HttpWalletClient broken =
        new HttpWalletClient(
            props,
            new ServiceJwtMinter(
                (java.security.interfaces.RSAPrivateKey) pair.getPrivate(),
                props.serviceJwt(),
                clock,
                JSON),
            new WalletPacerRegistry(props, clock),
            new WalletResilienceRegistry(props, Sleeper.noOp(), clock, new SimpleMeterRegistry()),
            JSON,
            org.springframework.web.client.RestClient.builder().build(),
            org.springframework.web.client.RestClient.builder().build(),
            org.springframework.web.client.RestClient.builder().build(),
            org.springframework.web.client.RestClient.builder().build());
    assertThat(broken.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("WALLET_UNAVAILABLE", null));
  }

  @Test
  void wagerHonors429RetryAfterBeforeRetrying() {
    HttpWalletClient retryClient =
        build(properties(server.baseUrl(), 100, 4, Duration.ofSeconds(5)));
    server.enqueue(
        new StubResponse(
            429, Map.of("Retry-After", "1"), "{\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}"));
    server.enqueue(ok("WAGER", "1.00"));
    assertThat(retryClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Confirmed.class);
    assertThat(server.requests()).hasSize(2);
    assertThat(sleeps).containsExactly(Duration.ofSeconds(1));
  }

  @Test
  void wagerStopsRetryingWhenRetryAfterExceedsMaxBackoff() {
    HttpWalletClient retryClient =
        build(properties(server.baseUrl(), 100, 4, Duration.ofSeconds(2)));
    server.enqueue(
        new StubResponse(
            429, Map.of("Retry-After", "10"), "{\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}"));
    assertThat(retryClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Ambiguous.class);
    assertThat(server.requests()).hasSize(1);
    assertThat(sleeps).isEmpty();
  }

  @Test
  void wagerBackoffIsBoundedJitteredExponential() {
    HttpWalletClient retryClient =
        build(propertiesWithRetry(server.baseUrl(), Duration.ofMillis(200), Duration.ofSeconds(2)));
    enqueueTransient(StubResponse.of(502, ""));
    assertThat(retryClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Ambiguous.class);
    assertThat(sleeps).hasSize(3);
    assertThat(sleeps.get(0)).isBetween(Duration.ofMillis(150), Duration.ofMillis(200));
    assertThat(sleeps.get(1)).isBetween(Duration.ofMillis(300), Duration.ofMillis(400));
    assertThat(sleeps.get(2)).isBetween(Duration.ofMillis(600), Duration.ofMillis(800));
    assertThat(sleeps).allMatch(sleep -> sleep.compareTo(Duration.ofSeconds(2)) <= 0);
  }

  @Test
  void circuitBreakerIgnoresBusiness4xxAndOpensOnTransientFailures() {
    HttpWalletClient cbClient = build(properties(server.baseUrl(), 100, 4, Duration.ofSeconds(2)));
    String wagerPath = "/v1/internal/wallets/" + playerId + "/wagers";
    server.respondWith(wagerPath, req -> StubResponse.of(403, "{\"errorCode\":\"SELF_EXCLUDED\"}"));
    for (int i = 0; i < 20; i++) {
      assertThat(cbClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
          .isInstanceOf(WagerOutcome.Rejected.class);
    }
    assertThat(server.requests()).hasSize(20);
    assertThat(resilience.policies(WalletOperation.WAGER).circuitBreaker().getState())
        .isEqualTo(CircuitBreaker.State.CLOSED);

    String payoutPath = "/v1/internal/wallets/" + playerId + "/payouts";
    AtomicBoolean failing = new AtomicBoolean(true);
    server.respondWith(
        payoutPath,
        req ->
            failing.get()
                ? StubResponse.of(503, "{}")
                : StubResponse.of(
                    200, receipt("PAYOUT", "1.00", betId, "virtual-football", UUID.randomUUID())));
    for (int i = 0; i < 20; i++) {
      assertThat(cbClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
          .isInstanceOf(WalletCreditOutcome.Retryable.class);
    }
    CircuitBreaker payoutBreaker = resilience.policies(WalletOperation.PAYOUT).circuitBreaker();
    assertThat(payoutBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    int requestsBeforeOpenCall = server.requests().size();
    assertThat(cbClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("CIRCUIT_OPEN", null));
    assertThat(server.requests()).hasSize(requestsBeforeOpenCall);
    assertThat(
            meterRegistry
                .get("vs.wallet.resilience.circuit.rejected")
                .tag("operation", "wallet-payout")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            meterRegistry
                .get("vs.wallet.resilience.retries")
                .tag("operation", "wallet-payout")
                .counter()
                .count())
        .isGreaterThan(0.0);
    assertThat(
            meterRegistry
                .get("vs.wallet.resilience.circuit.transitions")
                .tag("operation", "wallet-payout")
                .tag("transition", "CLOSED_TO_OPEN")
                .counter()
                .count())
        .isEqualTo(1.0);

    clock.advance(Duration.ofSeconds(31));
    failing.set(false);
    for (int i = 0; i < 3; i++) {
      assertThat(cbClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
          .isInstanceOf(WalletCreditOutcome.Succeeded.class);
    }
    assertThat(payoutBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
  }

  @Test
  void bulkheadLimitsPerOperationWithoutStarvingOtherOperations() throws Exception {
    HttpWalletClient bulkheadClient =
        build(properties(server.baseUrl(), 100, 1, Duration.ofSeconds(2)));
    CountDownLatch payoutStarted = new CountDownLatch(1);
    CountDownLatch releasePayout = new CountDownLatch(1);
    String payoutPath = "/v1/internal/wallets/" + playerId + "/payouts";
    server.respondWith(
        payoutPath,
        req -> {
          payoutStarted.countDown();
          try {
            releasePayout.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
          }
          return StubResponse.of(
              200, receipt("PAYOUT", "1.00", betId, "virtual-football", UUID.randomUUID()));
        });
    String ledgerPath = "/v1/internal/wallets/" + playerId + "/ledger-entries";
    server.respondWith(
        ledgerPath,
        req ->
            StubResponse.of(
                200, receipt("WAGER", "1.00", betId, "virtual-football", UUID.randomUUID())));
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<WalletCreditOutcome> first =
          pool.submit(() ->
              bulkheadClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()));
      assertThat(payoutStarted.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(bulkheadClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
          .isEqualTo(new WalletCreditOutcome.Retryable("LOCAL_CONCURRENCY_LIMIT", 1));
      assertThat(bulkheadClient.lookupWager(playerId, betId, WalletCallContext.empty()))
          .isInstanceOf(LookupOutcome.Found.class);
      assertThat(
              meterRegistry
                  .get("vs.wallet.resilience.bulkhead.rejected")
                  .tag("operation", "wallet-payout")
                  .counter()
                  .count())
          .isEqualTo(1.0);
      releasePayout.countDown();
      assertThat(first.get(5, TimeUnit.SECONDS)).isInstanceOf(WalletCreditOutcome.Succeeded.class);
    } finally {
      releasePayout.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void retryAttemptsAreChargedToPerOperationPacerBudget() {
    HttpWalletClient wagerClient = build(properties(server.baseUrl(), 2));
    server.enqueue(StubResponse.of(502, "")).enqueue(ok("WAGER", "1.00"));
    assertThat(wagerClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Confirmed.class);
    assertThat(server.requests()).hasSize(2);
    assertThat(wagerClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Ambiguous.class);
    assertThat(server.requests()).hasSize(2);

    server.clearRequests();
    HttpWalletClient payoutClient = build(properties(server.baseUrl(), 2));
    server.enqueue(StubResponse.of(502, "")).enqueue(ok("PAYOUT", "1.00"));
    assertThat(payoutClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WalletCreditOutcome.Succeeded.class);
    assertThat(server.requests()).hasSize(2);
    assertThat(payoutClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("LOCAL_RATE_LIMIT", 1));
    assertThat(server.requests()).hasSize(2);

    server.clearRequests();
    HttpWalletClient refundClient = build(properties(server.baseUrl(), 2));
    server.enqueue(StubResponse.of(502, "")).enqueue(ok("REFUND", "1.00"));
    assertThat(
            refundClient.refund(
                playerId, betId, BigDecimal.ONE, RefundReason.VOID, WalletCallContext.empty()))
        .isInstanceOf(WalletCreditOutcome.Succeeded.class);
    assertThat(server.requests()).hasSize(2);
    assertThat(
            refundClient.refund(
                playerId, betId, BigDecimal.ONE, RefundReason.VOID, WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("LOCAL_RATE_LIMIT", 1));
    assertThat(server.requests()).hasSize(2);

    server.clearRequests();
    HttpWalletClient lookupClient = build(properties(server.baseUrl(), 2));
    server.enqueue(StubResponse.of(503, "")).enqueue(ok("WAGER", "1.00"));
    assertThat(lookupClient.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isInstanceOf(LookupOutcome.Found.class);
    assertThat(server.requests()).hasSize(2);
    assertThat(lookupClient.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("LOCAL_RATE_LIMIT", 1));
    assertThat(server.requests()).hasSize(2);
  }

  @Test
  void pacerDeniedRetryPreservesStickyWagerAmbiguity() {
    HttpWalletClient oneTokenClient = build(properties(server.baseUrl(), 1));
    server.enqueue(StubResponse.of(502, ""));
    WagerOutcome outcome =
        oneTokenClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty());
    assertThat(outcome).isInstanceOf(WagerOutcome.Ambiguous.class);
    assertThat(((WagerOutcome.Ambiguous) outcome).lastErrorCode()).isEqualTo("WAGER_AMBIGUOUS");
    assertThat(server.requests()).hasSize(1);
    assertThat(
            resilience
                .policies(WalletOperation.WAGER)
                .circuitBreaker()
                .getMetrics()
                .getNumberOfFailedCalls())
        .isEqualTo(1);
  }

  @Test
  void localPacerDenialsDoNotOpenWagerCircuitBreaker() {
    HttpWalletClient oneTokenClient = build(properties(server.baseUrl(), 1));
    server.enqueue(ok("WAGER", "1.00"));
    assertThat(oneTokenClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Confirmed.class);
    for (int i = 0; i < 25; i++) {
      WagerOutcome denied =
          oneTokenClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty());
      assertThat(denied).isInstanceOf(WagerOutcome.Ambiguous.class);
      assertThat(((WagerOutcome.Ambiguous) denied).lastErrorCode()).isEqualTo("LOCAL_RATE_LIMIT");
    }
    assertThat(server.requests()).hasSize(1);
    assertThat(resilience.policies(WalletOperation.WAGER).circuitBreaker().getState())
        .isEqualTo(CircuitBreaker.State.CLOSED);
    assertThat(
            resilience
                .policies(WalletOperation.WAGER)
                .circuitBreaker()
                .getMetrics()
                .getNumberOfFailedCalls())
        .isZero();
  }

  @Test
  void invalidOutboundTraceHeadersAreDroppedWhileValidHeadersAreForwarded() {
    String validTraceParent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    WalletCallContext valid = new WalletCallContext("corr-1", validTraceParent, "gnovoab=engine");
    HttpWalletClient client = build(properties(server.baseUrl(), 100));

    server.enqueue(ok("WAGER", "1.00"));
    assertThat(client.wager(playerId, betId, BigDecimal.ONE, valid))
        .isInstanceOf(WagerOutcome.Confirmed.class);
    assertForwardedTraceHeaders(server.requests().get(0), validTraceParent, "gnovoab=engine");

    server.clearRequests();
    server.enqueue(ok("PAYOUT", "1.00"));
    assertThat(client.payout(playerId, betId, BigDecimal.ONE, valid))
        .isInstanceOf(WalletCreditOutcome.Succeeded.class);
    assertForwardedTraceHeaders(server.requests().get(0), validTraceParent, "gnovoab=engine");

    server.clearRequests();
    server.enqueue(ok("REFUND", "1.00"));
    assertThat(client.refund(playerId, betId, BigDecimal.ONE, RefundReason.VOID, valid))
        .isInstanceOf(WalletCreditOutcome.Succeeded.class);
    assertForwardedTraceHeaders(server.requests().get(0), validTraceParent, "gnovoab=engine");

    server.clearRequests();
    server.enqueue(ok("WAGER", "1.00"));
    assertThat(client.lookupWager(playerId, betId, valid)).isInstanceOf(LookupOutcome.Found.class);
    assertForwardedTraceHeaders(server.requests().get(0), validTraceParent, "gnovoab=engine");

    WalletCallContext zeroTrace =
        new WalletCallContext(
            "corr-2", "00-00000000000000000000000000000000-00f067aa0ba902b7-01", "x".repeat(513));
    WalletCallContext ffTrace =
        new WalletCallContext(
            "corr-3", "ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "gnovoab=engine");
    WalletCallContext malformedState = new WalletCallContext("corr-4", validTraceParent, "Bad=x");

    server.clearRequests();
    server.enqueue(ok("WAGER", "1.00"));
    client.wager(playerId, betId, BigDecimal.ONE, zeroTrace);
    assertForwardedTraceHeaders(server.requests().get(0), null, null);
    server.clearRequests();
    server.enqueue(ok("PAYOUT", "1.00"));
    client.payout(playerId, betId, BigDecimal.ONE, ffTrace);
    assertForwardedTraceHeaders(server.requests().get(0), null, null);
    server.clearRequests();
    server.enqueue(ok("REFUND", "1.00"));
    client.refund(playerId, betId, BigDecimal.ONE, RefundReason.VOID, zeroTrace);
    assertForwardedTraceHeaders(server.requests().get(0), null, null);
    server.clearRequests();
    server.enqueue(ok("WAGER", "1.00"));
    client.lookupWager(playerId, betId, malformedState);
    assertForwardedTraceHeaders(server.requests().get(0), validTraceParent, null);
  }

  private static void assertForwardedTraceHeaders(
      HttpStubServer.RecordedRequest request, String traceParent, String traceState) {
    assertThat(request.header("traceparent")).isEqualTo(traceParent);
    assertThat(request.header("tracestate")).isEqualTo(traceState);
  }

  @Test
  void largeRetryAfterIsHandedBackAsOutboxRetryableInsteadOfSleepingInClient() {
    WalletProperties props = properties(server.baseUrl(), 100, 4, Duration.ofSeconds(2));
    HttpWalletClient payoutClient = build(props);
    server.enqueue(
        new StubResponse(
            503, Map.of("Retry-After", "600"), "{\"errorCode\":\"SERVICE_UNAVAILABLE\"}"));
    assertThat(payoutClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("SERVICE_UNAVAILABLE", 600));
    assertThat(server.requests()).hasSize(1);
    assertThat(sleeps).isEmpty();

    server.clearRequests();
    server.enqueue(
        new StubResponse(
            429, Map.of("Retry-After", "-5"), "{\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}"));
    assertThat(payoutClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("RATE_LIMIT_EXCEEDED", null));

    server.clearRequests();
    server.enqueue(
        new StubResponse(
            429, Map.of("Retry-After", "not-a-number"), "{\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}"));
    assertThat(payoutClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("RATE_LIMIT_EXCEEDED", null));
  }

  @Test
  void oversizedWalletResponseIsRejectedByBoundedReader() {
    HttpWalletClient payoutClient = build(properties(server.baseUrl(), 100));
    String overCap = "a".repeat(65537);
    for (int i = 0; i < 4; i++) {
      server.enqueue(StubResponse.of(200, overCap));
    }
    assertThat(payoutClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WalletCreditOutcome.Retryable.class);
    assertThat(server.requests()).hasSize(4);
  }

  @Test
  void duplicateAndDeeplyNestedWalletJsonIsRejectedByStrictMapper() {
    HttpWalletClient payoutClient = build(properties(server.baseUrl(), 100));
    String receipt = receipt("PAYOUT", "1.00", betId, "virtual-football", UUID.randomUUID());
    String duplicateKeys =
        receipt.replace("{\"transactionId\":", "{\"type\":\"PAYOUT\",\"transactionId\":");
    String deepNesting =
        "{\"transactionId\":{\"a\":{\"b\":{\"c\":{\"d\":{\"e\":{\"f\":{\"g\":{\"h\":{\"i\":1}}}}}}}}}}";
    server.enqueue(StubResponse.of(200, duplicateKeys));
    server.enqueue(StubResponse.of(200, deepNesting));
    assertThat(payoutClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("INVALID_RESPONSE", null));
    assertThat(payoutClient.payout(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("INVALID_RESPONSE", null));
  }

  @Test
  void productionCreateClientDoesNotFollowRedirects() {
    WalletProperties props = properties(server.baseUrl(), 100);
    ServiceJwtMinter minter =
        new ServiceJwtMinter(
            (java.security.interfaces.RSAPrivateKey) pair.getPrivate(),
            props.serviceJwt(),
            clock,
            JSON);
    HttpWalletClient production =
        HttpWalletClient.create(
            props,
            minter,
            new WalletPacerRegistry(props, clock),
            new WalletResilienceRegistry(props, Sleeper.noOp(), clock, new SimpleMeterRegistry()),
            JSON);
    String wagersPath = "/v1/internal/wallets/" + playerId + "/wagers";
    server.respondWith(
        wagersPath, request -> new StubResponse(302, Map.of("Location", "/redirected"), ""));
    server.respondWith("/redirected", request -> ok("WAGER", "1.00"));
    assertThat(production.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isInstanceOf(WagerOutcome.Ambiguous.class);
    assertThat(server.requests())
        .extracting(HttpStubServer.RecordedRequest::path)
        .doesNotContain("/redirected");
  }
}
