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
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletPacerRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
    ServiceJwtMinter minter =
        new ServiceJwtMinter(
            (java.security.interfaces.RSAPrivateKey) pair.getPrivate(),
            props.serviceJwt(),
            clock,
            JSON);
    return new HttpWalletClient(
        props,
        minter,
        new WalletPacerRegistry(props, clock),
        sleeps::add,
        JSON,
        org.springframework.web.client.RestClient.builder().build(),
        org.springframework.web.client.RestClient.builder().build(),
        org.springframework.web.client.RestClient.builder().build(),
        org.springframework.web.client.RestClient.builder().build());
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
    HttpWalletClient created =
        HttpWalletClient.create(
            properties(server.baseUrl(), 100),
            new ServiceJwtMinter(
                (java.security.interfaces.RSAPrivateKey) pair.getPrivate(),
                properties(server.baseUrl(), 100).serviceJwt(),
                clock,
                JSON),
            new WalletPacerRegistry(properties(server.baseUrl(), 100), clock),
            Sleeper.noOp(),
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
              Sleeper.noOp(),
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
    assertThat(limitedClient.wager(playerId, betId, BigDecimal.ONE, WalletCallContext.empty()))
        .isEqualTo(
            new WagerOutcome.Rejected(
                SportsbookErrorCode.SERVICE_UNAVAILABLE.name(),
                503,
                SportsbookErrorCode.SERVICE_UNAVAILABLE));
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

    server.enqueue(StubResponse.of(399, ""));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null));

    server.enqueue(StubResponse.of(500, ""));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null));

    server.enqueue(StubResponse.of(503, ""));
    assertThat(client.payout(playerId, betId, new BigDecimal("5.25"), WalletCallContext.empty()))
        .isEqualTo(new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null));

    server.enqueue(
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
              Sleeper.noOp(),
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

    server.enqueue(StubResponse.of(399, ""));
    assertThat(client.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("WALLET_UNAVAILABLE", null));

    server.enqueue(StubResponse.of(500, ""));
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

    server.enqueue(StubResponse.of(503, ""));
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
            Sleeper.noOp(),
            JSON,
            org.springframework.web.client.RestClient.builder().build(),
            org.springframework.web.client.RestClient.builder().build(),
            org.springframework.web.client.RestClient.builder().build(),
            org.springframework.web.client.RestClient.builder().build());
    assertThat(broken.lookupWager(playerId, betId, WalletCallContext.empty()))
        .isEqualTo(new LookupOutcome.Retryable("WALLET_UNAVAILABLE", null));
  }
}
