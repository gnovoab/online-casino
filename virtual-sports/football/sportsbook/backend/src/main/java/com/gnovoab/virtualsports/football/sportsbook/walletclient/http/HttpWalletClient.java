package com.gnovoab.virtualsports.football.sportsbook.walletclient.http;

import com.gnovoab.virtualsports.football.sportsbook.config.WalletProperties;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.LookupEntry;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.LookupOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WagerOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCreditOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletGameIds;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletLookupPort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletPayoutPort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletRefundPort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletWagerPort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.Sleeper;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletPacerRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * HTTP adapter for the four casino wallet operations (ADR-006/ADR-007). Builds all casino internal
 * wallet URLs, attaches the per-service Service JWT, trace/correlation headers and deterministic
 * idempotency keys, enforces timeouts/pacing, and classifies outcomes without ever forwarding a
 * player JWT.
 */
public class HttpWalletClient
    implements WalletWagerPort, WalletPayoutPort, WalletRefundPort, WalletLookupPort {

  private static final Pattern CORRELATION_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

  private final WalletProperties properties;
  private final ServiceJwtMinter jwtMinter;
  private final WalletPacerRegistry pacers;
  private final Sleeper sleeper;
  private final JsonMapper jsonMapper;
  private final RestClient wagerClient;
  private final RestClient payoutClient;
  private final RestClient refundClient;
  private final RestClient lookupClient;
  private final String baseUrl;

  public HttpWalletClient(
      WalletProperties properties,
      ServiceJwtMinter jwtMinter,
      WalletPacerRegistry pacers,
      Sleeper sleeper,
      JsonMapper jsonMapper,
      RestClient wagerClient,
      RestClient payoutClient,
      RestClient refundClient,
      RestClient lookupClient) {
    this.properties = properties;
    this.jwtMinter = jwtMinter;
    this.pacers = pacers;
    this.sleeper = sleeper;
    this.jsonMapper = jsonMapper;
    this.wagerClient = wagerClient;
    this.payoutClient = payoutClient;
    this.refundClient = refundClient;
    this.lookupClient = lookupClient;
    String base = properties.baseUrl().toString();
    this.baseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
  }

  /** Builds the production client with separate RestClient instances/timeouts per operation. */
  public static HttpWalletClient create(
      WalletProperties properties,
      ServiceJwtMinter jwtMinter,
      WalletPacerRegistry pacers,
      Sleeper sleeper,
      JsonMapper jsonMapper) {
    WalletProperties.Timeouts timeouts = properties.timeouts();
    return new HttpWalletClient(
        properties,
        jwtMinter,
        pacers,
        sleeper,
        jsonMapper,
        restClient(timeouts.connect(), timeouts.wagerRead()),
        restClient(timeouts.connect(), timeouts.asyncRead()),
        restClient(timeouts.connect(), timeouts.asyncRead()),
        restClient(timeouts.connect(), timeouts.asyncRead()));
  }

  private static RestClient restClient(java.time.Duration connect, java.time.Duration read) {
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(connect);
    factory.setReadTimeout(read);
    return RestClient.builder().requestFactory(factory).build();
  }

  @Override
  public WagerOutcome wager(
      UUID playerId, UUID betId, BigDecimal amount, WalletCallContext context) {
    if (!pacers.wager().tryAcquire()) {
      return new WagerOutcome.Rejected(
          SportsbookErrorCode.SERVICE_UNAVAILABLE.name(),
          503,
          SportsbookErrorCode.SERVICE_UNAVAILABLE);
    }
    URI uri = walletUri(playerId, "wagers");
    Map<String, Object> body = baseBody(amount, betId);
    int maxAttempts = properties.retry().maxAttempts();
    boolean ambiguousSeen = false;
    for (int attempt = 0; attempt < maxAttempts; attempt++) {
      if (attempt > 0) {
        sleeper.sleep(properties.retry().delayForAttempt(attempt - 1));
      }
      HttpResult result;
      try {
        result = postJson(wagerClient, uri, body, "wager:" + betId, context);
      } catch (RuntimeException ex) {
        ambiguousSeen = true;
        continue;
      }
      if (result.status() == 200) {
        TransactionReceipt receipt = parseReceipt(result.body());
        if (receipt != null && receipt.matches("WAGER", betId, amount, properties.gameId())) {
          return new WagerOutcome.Confirmed(receipt.transactionId(), receipt.balanceAfter());
        }
        ambiguousSeen = true;
        continue;
      }
      if (result.status() == 503
          && SportsbookErrorCode.SERVICE_UNAVAILABLE.name().equals(errorCode(result.body()))) {
        if (ambiguousSeen) {
          return new WagerOutcome.Ambiguous("WAGER_AMBIGUOUS");
        }
        return new WagerOutcome.Rejected(
            SportsbookErrorCode.SERVICE_UNAVAILABLE.name(),
            503,
            SportsbookErrorCode.SERVICE_UNAVAILABLE);
      }
      if (result.status() == 429 || result.status() == 502 || result.status() == 504) {
        // Unverified proxy/rate-limited response: retry bounded, but sticky ambiguity is kept.
        ambiguousSeen = true;
        continue;
      }
      if (result.status() >= 400 && result.status() < 500) {
        // Sticky ambiguity: a prior ambiguous attempt can never be lost to a later rejection.
        return ambiguousSeen
            ? new WagerOutcome.Ambiguous("WAGER_AMBIGUOUS")
            : mapWagerRejection(result);
      }
      // Unclassified server/transient response stays ambiguous and retryable within bounds.
      ambiguousSeen = true;
    }
    return new WagerOutcome.Ambiguous("WAGER_AMBIGUOUS");
  }

  private WagerOutcome mapWagerRejection(HttpResult result) {
    String code = errorCode(result.body());
    if (result.status() == 403 && SportsbookErrorCode.SELF_EXCLUDED.name().equals(code)) {
      return new WagerOutcome.Rejected(
          SportsbookErrorCode.SELF_EXCLUDED.name(), 403, SportsbookErrorCode.SELF_EXCLUDED);
    }
    if (result.status() == 422 && SportsbookErrorCode.INSUFFICIENT_FUNDS.name().equals(code)) {
      return new WagerOutcome.Rejected(
          SportsbookErrorCode.INSUFFICIENT_FUNDS.name(),
          422,
          SportsbookErrorCode.INSUFFICIENT_FUNDS);
    }
    return new WagerOutcome.Rejected(
        SportsbookErrorCode.WAGER_REJECTED.name(), 422, SportsbookErrorCode.WAGER_REJECTED);
  }

  @Override
  public WalletCreditOutcome payout(
      UUID playerId, UUID betId, BigDecimal amount, WalletCallContext context) {
    if (!pacers.payout().tryAcquire()) {
      return new WalletCreditOutcome.Retryable("LOCAL_RATE_LIMIT", 1);
    }
    HttpResult result;
    try {
      result =
          postJson(
              payoutClient,
              walletUri(playerId, "payouts"),
              baseBody(amount, betId),
              "payout:" + betId,
              context);
    } catch (RuntimeException ex) {
      return new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null);
    }
    return classifyCredit(result, "PAYOUT", betId, amount);
  }

  @Override
  public WalletCreditOutcome refund(
      UUID playerId,
      UUID betId,
      BigDecimal amount,
      RefundReason reason,
      WalletCallContext context) {
    if (!pacers.refund().tryAcquire()) {
      return new WalletCreditOutcome.Retryable("LOCAL_RATE_LIMIT", 1);
    }
    Map<String, Object> body = baseBody(amount, betId);
    body.put("reason", reason.name());
    HttpResult result;
    try {
      result =
          postJson(refundClient, walletUri(playerId, "refunds"), body, "refund:" + betId, context);
    } catch (RuntimeException ex) {
      return new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null);
    }
    return classifyCredit(result, "REFUND", betId, amount);
  }

  private WalletCreditOutcome classifyCredit(
      HttpResult result, String expectedType, UUID betId, BigDecimal amount) {
    int status = result.status();
    if (status == 200) {
      TransactionReceipt receipt = parseReceipt(result.body());
      if (receipt != null && receipt.matches(expectedType, betId, amount, properties.gameId())) {
        return new WalletCreditOutcome.Succeeded(receipt.transactionId(), receipt.balanceAfter());
      }
      return new WalletCreditOutcome.Retryable("INVALID_RESPONSE", null);
    }
    if (status == 429) {
      return new WalletCreditOutcome.Retryable(
          SportsbookErrorCode.RATE_LIMIT_EXCEEDED.name(), retryAfterSeconds(result));
    }
    if (status >= 400 && status < 500) {
      String code = errorCode(result.body());
      return new WalletCreditOutcome.Rejected(status, code == null ? "WALLET_REJECTED" : code);
    }
    String code = errorCode(result.body());
    return new WalletCreditOutcome.Retryable(
        code == null ? "WALLET_UNAVAILABLE" : code, retryAfterSeconds(result));
  }

  @Override
  public LookupOutcome lookupWager(UUID playerId, UUID betId, WalletCallContext context) {
    if (!pacers.lookup().tryAcquire()) {
      return new LookupOutcome.Retryable("LOCAL_RATE_LIMIT", 1);
    }
    String query =
        "?externalReferenceId="
            + URLEncoder.encode(betId.toString(), StandardCharsets.UTF_8)
            + "&type=WAGER&gameId="
            + URLEncoder.encode(WalletGameIds.GAME_ID, StandardCharsets.UTF_8);
    URI uri = URI.create(baseUrl + "/v1/internal/wallets/" + playerId + "/ledger-entries" + query);
    HttpResult result;
    try {
      result = get(lookupClient, uri, context);
    } catch (RuntimeException ex) {
      return new LookupOutcome.Retryable("WALLET_UNAVAILABLE", null);
    }
    int status = result.status();
    if (status == 200) {
      LookupEntry entry = parseEntry(result.body());
      if (entry == null) {
        return new LookupOutcome.Retryable("INVALID_RESPONSE", null);
      }
      return new LookupOutcome.Found(entry);
    }
    String code = errorCode(result.body());
    if (status == 404 && "LEDGER_ENTRY_NOT_FOUND".equals(code)) {
      return new LookupOutcome.NotFound();
    }
    if (status == 429) {
      return new LookupOutcome.Retryable(
          SportsbookErrorCode.RATE_LIMIT_EXCEEDED.name(), retryAfterSeconds(result));
    }
    if (status >= 400 && status < 500) {
      return new LookupOutcome.Rejected(status, code == null ? "WALLET_REJECTED" : code);
    }
    return new LookupOutcome.Retryable(
        code == null ? "WALLET_UNAVAILABLE" : code, retryAfterSeconds(result));
  }

  private Map<String, Object> baseBody(BigDecimal amount, UUID betId) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("amount", amount);
    body.put("gameId", properties.gameId());
    body.put("externalReferenceId", betId.toString());
    return body;
  }

  private URI walletUri(UUID playerId, String operation) {
    return URI.create(baseUrl + "/v1/internal/wallets/" + playerId + "/" + operation);
  }

  private HttpResult postJson(
      RestClient client,
      URI uri,
      Map<String, Object> body,
      String idempotencyKey,
      WalletCallContext context) {
    String token = jwtMinter.mint();
    String correlation = resolveCorrelation(context);
    String payload = jsonMapper.writeValueAsString(body);
    return client
        .post()
        .uri(uri)
        .contentType(MediaType.APPLICATION_JSON)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .header("Idempotency-Key", idempotencyKey)
        .header("X-Correlation-Id", correlation)
        .headers(headers -> applyTraceHeaders(headers, context))
        .body(payload)
        .exchange((request, response) ->
            new HttpResult(
                response.getStatusCode().value(),
                response.getHeaders(),
                new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)));
  }

  private HttpResult get(RestClient client, URI uri, WalletCallContext context) {
    String token = jwtMinter.mint();
    String correlation = resolveCorrelation(context);
    return client
        .get()
        .uri(uri)
        .accept(MediaType.APPLICATION_JSON)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .header("X-Correlation-Id", correlation)
        .headers(headers -> applyTraceHeaders(headers, context))
        .exchange((request, response) ->
            new HttpResult(
                response.getStatusCode().value(),
                response.getHeaders(),
                new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)));
  }

  private static String resolveCorrelation(WalletCallContext context) {
    String correlation = context.correlationId();
    if (correlation != null && CORRELATION_PATTERN.matcher(correlation).matches()) {
      return correlation;
    }
    return UUID.randomUUID().toString();
  }

  private static void applyTraceHeaders(HttpHeaders headers, WalletCallContext context) {
    String traceParent = context.traceParent();
    if (traceParent != null && !traceParent.isBlank()) {
      headers.set("traceparent", traceParent);
    }
    String traceState = context.traceState();
    if (traceState != null && !traceState.isBlank()) {
      headers.set("tracestate", traceState);
    }
  }

  @Nullable
  private TransactionReceipt parseReceipt(String body) {
    JsonNode root = readObject(body);
    if (root == null) {
      return null;
    }
    JsonNode transactionId = root.get("transactionId");
    JsonNode type = root.get("type");
    JsonNode amount = root.get("amount");
    JsonNode balanceAfter = root.get("balanceAfter");
    JsonNode gameId = root.get("gameId");
    JsonNode externalReferenceId = root.get("externalReferenceId");
    if (transactionId == null
        || !transactionId.isString()
        || type == null
        || !type.isString()
        || amount == null
        || !amount.isNumber()
        || balanceAfter == null
        || !balanceAfter.isNumber()
        || gameId == null
        || !gameId.isString()
        || externalReferenceId == null
        || !externalReferenceId.isString()) {
      return null;
    }
    try {
      return new TransactionReceipt(
          UUID.fromString(transactionId.asString()),
          type.asString(),
          amount.decimalValue(),
          balanceAfter.decimalValue(),
          gameId.asString(),
          externalReferenceId.asString());
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }

  @Nullable
  private LookupEntry parseEntry(String body) {
    TransactionReceipt receipt = parseReceipt(body);
    if (receipt == null) {
      return null;
    }
    return new LookupEntry(
        receipt.transactionId(),
        receipt.type(),
        receipt.amount(),
        receipt.balanceAfter(),
        receipt.gameId(),
        receipt.externalReferenceId());
  }

  @Nullable
  private JsonNode readObject(String body) {
    if (body == null || body.isBlank()) {
      return null;
    }
    try {
      JsonNode node = jsonMapper.readTree(body);
      return node != null && node.isObject() ? node : null;
    } catch (JacksonException ex) {
      return null;
    }
  }

  @Nullable
  private String errorCode(String body) {
    JsonNode root = readObject(body);
    if (root == null) {
      return null;
    }
    JsonNode code = root.get("errorCode");
    return code != null && code.isString() ? code.asString() : null;
  }

  @Nullable
  private Integer retryAfterSeconds(HttpResult result) {
    String header = result.headers().getFirst("Retry-After");
    if (header == null) {
      return null;
    }
    try {
      int seconds = Integer.parseInt(header.trim());
      return seconds >= 0 ? seconds : null;
    } catch (NumberFormatException ex) {
      return null;
    }
  }

  private record TransactionReceipt(
      UUID transactionId,
      String type,
      BigDecimal amount,
      BigDecimal balanceAfter,
      String gameId,
      String externalReferenceId) {

    boolean matches(
        String expectedType, UUID betId, BigDecimal expectedAmount, String gameIdValue) {
      return expectedType.equals(type)
          && betId.toString().equals(externalReferenceId)
          && gameIdValue.equals(gameId)
          && expectedAmount.compareTo(amount) == 0;
    }
  }

  private record HttpResult(int status, HttpHeaders headers, String body) {}
}
