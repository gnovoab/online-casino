package com.gnovoab.virtualsports.football.sportsbook.walletclient.http;

import com.gnovoab.virtualsports.football.sportsbook.config.WalletProperties;
import com.gnovoab.virtualsports.football.sportsbook.shared.BoundedHttpBody;
import com.gnovoab.virtualsports.football.sportsbook.shared.OutboundHttpSecurity;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.shared.TraceHeaderValidator;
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
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.RetryableAttempt;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletOperation;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletOperationPolicies;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletPacerRegistry;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletRatePacer;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletResilienceRegistry;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * HTTP adapter for the four casino wallet operations (ADR-006/ADR-007). Builds all casino internal
 * wallet URLs, attaches the per-service Service JWT, trace/correlation headers and deterministic
 * idempotency keys, enforces timeouts/pacing and per-operation Resilience4j policies (separate
 * circuit breakers ignoring business 4xx, bounded retry with jittered backoff for idempotent
 * operations, and per-operation bulkheads), and classifies outcomes without ever forwarding a
 * player JWT.
 */
public class HttpWalletClient
    implements WalletWagerPort, WalletPayoutPort, WalletRefundPort, WalletLookupPort {

  private static final Pattern CORRELATION_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final int MAX_WALLET_RESPONSE_BYTES = 65536;

  private final WalletProperties properties;
  private final ServiceJwtMinter jwtMinter;
  private final WalletPacerRegistry pacers;
  private final WalletResilienceRegistry resilience;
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
      WalletResilienceRegistry resilience,
      JsonMapper jsonMapper,
      RestClient wagerClient,
      RestClient payoutClient,
      RestClient refundClient,
      RestClient lookupClient) {
    this.properties = properties;
    this.jwtMinter = jwtMinter;
    this.pacers = pacers;
    this.resilience = resilience;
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
      WalletResilienceRegistry resilience,
      JsonMapper jsonMapper) {
    WalletProperties.Timeouts timeouts = properties.timeouts();
    return new HttpWalletClient(
        properties,
        jwtMinter,
        pacers,
        resilience,
        jsonMapper,
        restClient(timeouts.connect(), timeouts.wagerRead()),
        restClient(timeouts.connect(), timeouts.asyncRead()),
        restClient(timeouts.connect(), timeouts.asyncRead()),
        restClient(timeouts.connect(), timeouts.asyncRead()));
  }

  private static RestClient restClient(Duration connect, Duration read) {
    return RestClient.builder()
        .requestFactory(OutboundHttpSecurity.noRedirectRequestFactory(connect, read))
        .build();
  }

  @Override
  public WagerOutcome wager(
      UUID playerId, UUID betId, BigDecimal amount, WalletCallContext context) {
    URI uri = walletUri(playerId, "wagers");
    Map<String, Object> body = baseBody(amount, betId);
    AtomicBoolean ambiguousSeen = new AtomicBoolean(false);
    WalletOperationPolicies policies = resilience.policies(WalletOperation.WAGER);
    return executeWithResilience(
        WalletOperation.WAGER,
        () -> {
          WagerAttempt last =
              policies
                  .retry()
                  .executeSupplier(
                      () -> wagerAttempt(uri, body, betId, amount, context, ambiguousSeen));
          return classifyWager(last, ambiguousSeen.get(), betId, amount);
        },
        localAdmissionDeferred(),
        localAdmissionDeferred(),
        outcome -> outcome instanceof WagerOutcome.Confirmed,
        outcome ->
            outcome instanceof WagerOutcome.Rejected || isLocalWagerAdmissionDeferred(outcome));
  }

  private WagerOutcome localAdmissionDeferred() {
    return new WagerOutcome.Ambiguous("LOCAL_RATE_LIMIT");
  }

  private static boolean isLocalWagerAdmissionDeferred(Object outcome) {
    return outcome instanceof WagerOutcome.Ambiguous ambiguous
        && "LOCAL_RATE_LIMIT".equals(ambiguous.lastErrorCode());
  }

  private WagerAttempt wagerAttempt(
      URI uri,
      Map<String, Object> body,
      UUID betId,
      BigDecimal amount,
      WalletCallContext context,
      AtomicBoolean ambiguousSeen) {
    if (!pacers.wager().tryAcquire()) {
      return new WagerAttempt(null, false, null);
    }
    HttpResult result;
    try {
      result = postJson(wagerClient, uri, body, "wager:" + betId, context);
    } catch (RuntimeException ex) {
      ambiguousSeen.set(true);
      return new WagerAttempt(null, true, null);
    }
    int status = result.status();
    if (status == 200) {
      TransactionReceipt receipt = parseReceipt(result.body());
      if (receipt != null && receipt.matches("WAGER", betId, amount, properties.gameId())) {
        return new WagerAttempt(result, false, null);
      }
      ambiguousSeen.set(true);
      return new WagerAttempt(result, true, null);
    }
    if (status == 503
        && SportsbookErrorCode.SERVICE_UNAVAILABLE.name().equals(errorCode(result.body()))) {
      // Verified terminal pre-commit rejection; never retried.
      return new WagerAttempt(result, false, null);
    }
    if (status == 429) {
      Integer retryAfter = retryAfterSeconds(result);
      ambiguousSeen.set(true);
      return new WagerAttempt(result, !retryAfterExceedsMaxBackoff(retryAfter), retryAfter);
    }
    if (status == 502 || status == 504) {
      // Unverified proxy/rate-limited response: retry bounded, but sticky ambiguity is kept.
      ambiguousSeen.set(true);
      return new WagerAttempt(result, true, null);
    }
    if (status >= 400 && status < 500) {
      // Sticky ambiguity: a prior ambiguous attempt can never be lost to a later rejection.
      return new WagerAttempt(result, false, null);
    }
    // Unclassified server/transient response stays ambiguous and retryable within bounds.
    ambiguousSeen.set(true);
    return new WagerAttempt(result, true, null);
  }

  private WagerOutcome classifyWager(
      WagerAttempt last, boolean ambiguousSeen, UUID betId, BigDecimal amount) {
    HttpResult result = last.response();
    if (result == null) {
      return ambiguousSeen
          ? new WagerOutcome.Ambiguous("WAGER_AMBIGUOUS")
          : localAdmissionDeferred();
    }
    if (result.status() == 200) {
      TransactionReceipt receipt = parseReceipt(result.body());
      if (receipt != null && receipt.matches("WAGER", betId, amount, properties.gameId())) {
        return new WagerOutcome.Confirmed(receipt.transactionId(), receipt.balanceAfter());
      }
      return new WagerOutcome.Ambiguous("WAGER_AMBIGUOUS");
    }
    if (result.status() == 503
        && SportsbookErrorCode.SERVICE_UNAVAILABLE.name().equals(errorCode(result.body()))) {
      return ambiguousSeen
          ? new WagerOutcome.Ambiguous("WAGER_AMBIGUOUS")
          : new WagerOutcome.Rejected(
              SportsbookErrorCode.SERVICE_UNAVAILABLE.name(),
              503,
              SportsbookErrorCode.SERVICE_UNAVAILABLE);
    }
    if (result.status() >= 400 && result.status() < 500 && result.status() != 429) {
      return ambiguousSeen
          ? new WagerOutcome.Ambiguous("WAGER_AMBIGUOUS")
          : mapWagerRejection(result);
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
    WalletOperationPolicies policies = resilience.policies(WalletOperation.PAYOUT);
    URI uri = walletUri(playerId, "payouts");
    return executeWithResilience(
        WalletOperation.PAYOUT,
        () -> {
          CreditAttempt last =
              policies
                  .retry()
                  .executeSupplier(() ->
                      creditAttempt(
                          payoutClient,
                          uri,
                          baseBody(amount, betId),
                          "payout:" + betId,
                          context,
                          pacers.payout()));
          return classifyCreditAttempt(last, "PAYOUT", betId, amount);
        },
        new WalletCreditOutcome.Retryable("CIRCUIT_OPEN", null),
        new WalletCreditOutcome.Retryable("LOCAL_CONCURRENCY_LIMIT", 1),
        outcome -> outcome instanceof WalletCreditOutcome.Succeeded,
        outcome ->
            outcome instanceof WalletCreditOutcome.Rejected || isLocalCreditRateLimit(outcome));
  }

  @Override
  public WalletCreditOutcome refund(
      UUID playerId,
      UUID betId,
      BigDecimal amount,
      RefundReason reason,
      WalletCallContext context) {
    WalletOperationPolicies policies = resilience.policies(WalletOperation.REFUND);
    Map<String, Object> body = baseBody(amount, betId);
    body.put("reason", reason.name());
    URI uri = walletUri(playerId, "refunds");
    return executeWithResilience(
        WalletOperation.REFUND,
        () -> {
          CreditAttempt last =
              policies
                  .retry()
                  .executeSupplier(() ->
                      creditAttempt(
                          refundClient, uri, body, "refund:" + betId, context, pacers.refund()));
          return classifyCreditAttempt(last, "REFUND", betId, amount);
        },
        new WalletCreditOutcome.Retryable("CIRCUIT_OPEN", null),
        new WalletCreditOutcome.Retryable("LOCAL_CONCURRENCY_LIMIT", 1),
        outcome -> outcome instanceof WalletCreditOutcome.Succeeded,
        outcome ->
            outcome instanceof WalletCreditOutcome.Rejected || isLocalCreditRateLimit(outcome));
  }

  private CreditAttempt creditAttempt(
      RestClient client,
      URI uri,
      Map<String, Object> body,
      String idempotencyKey,
      WalletCallContext context,
      WalletRatePacer pacer) {
    if (!pacer.tryAcquire()) {
      return new CreditAttempt(null, false, null, true);
    }
    HttpResult result;
    try {
      result = postJson(client, uri, body, idempotencyKey, context);
    } catch (RuntimeException ex) {
      return new CreditAttempt(null, true, null, false);
    }
    int status = result.status();
    if (status == 200) {
      return new CreditAttempt(result, false, null, false);
    }
    if (status == 429) {
      return new CreditAttempt(result, false, retryAfterSeconds(result), false);
    }
    if (status >= 400 && status < 500) {
      return new CreditAttempt(result, false, null, false);
    }
    Integer retryAfter = retryAfterSeconds(result);
    return new CreditAttempt(result, !retryAfterExceedsMaxBackoff(retryAfter), retryAfter, false);
  }

  private WalletCreditOutcome classifyCreditAttempt(
      CreditAttempt attempt, String expectedType, UUID betId, BigDecimal amount) {
    if (attempt.localRateLimit()) {
      return new WalletCreditOutcome.Retryable("LOCAL_RATE_LIMIT", 1);
    }
    HttpResult result = attempt.response();
    if (result == null) {
      return new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null);
    }
    return classifyCredit(result, expectedType, betId, amount);
  }

  private static boolean isLocalCreditRateLimit(Object outcome) {
    return outcome instanceof WalletCreditOutcome.Retryable retryable
        && "LOCAL_RATE_LIMIT".equals(retryable.errorCode());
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
    WalletOperationPolicies policies = resilience.policies(WalletOperation.LOOKUP);
    String query =
        "?externalReferenceId="
            + URLEncoder.encode(betId.toString(), StandardCharsets.UTF_8)
            + "&type=WAGER&gameId="
            + URLEncoder.encode(WalletGameIds.GAME_ID, StandardCharsets.UTF_8);
    URI uri = URI.create(baseUrl + "/v1/internal/wallets/" + playerId + "/ledger-entries" + query);
    return executeWithResilience(
        WalletOperation.LOOKUP,
        () -> {
          LookupAttempt last =
              policies.retry().executeSupplier(() -> lookupAttempt(uri, context, pacers.lookup()));
          return classifyLookupAttempt(last);
        },
        new LookupOutcome.Retryable("CIRCUIT_OPEN", null),
        new LookupOutcome.Retryable("LOCAL_CONCURRENCY_LIMIT", 1),
        outcome -> outcome instanceof LookupOutcome.Found,
        outcome ->
            outcome instanceof LookupOutcome.Rejected
                || outcome instanceof LookupOutcome.NotFound
                || isLocalLookupRateLimit(outcome));
  }

  private LookupAttempt lookupAttempt(URI uri, WalletCallContext context, WalletRatePacer pacer) {
    if (!pacer.tryAcquire()) {
      return new LookupAttempt(null, false, null, true);
    }
    HttpResult result;
    try {
      result = get(lookupClient, uri, context);
    } catch (RuntimeException ex) {
      return new LookupAttempt(null, true, null, false);
    }
    int status = result.status();
    if (status == 200 || status == 404) {
      return new LookupAttempt(result, false, null, false);
    }
    if (status == 429) {
      return new LookupAttempt(result, false, retryAfterSeconds(result), false);
    }
    if (status >= 400 && status < 500) {
      return new LookupAttempt(result, false, null, false);
    }
    Integer retryAfter = retryAfterSeconds(result);
    return new LookupAttempt(result, !retryAfterExceedsMaxBackoff(retryAfter), retryAfter, false);
  }

  private LookupOutcome classifyLookupAttempt(LookupAttempt attempt) {
    if (attempt.localRateLimit()) {
      return new LookupOutcome.Retryable("LOCAL_RATE_LIMIT", 1);
    }
    HttpResult result = attempt.response();
    if (result == null) {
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

  private <T> T executeWithResilience(
      WalletOperation operation,
      Supplier<T> call,
      T circuitOpenFallback,
      T bulkheadRejectedFallback,
      Predicate<T> success,
      Predicate<T> ignored) {
    WalletOperationPolicies policy = resilience.policies(operation);
    Bulkhead bulkhead = policy.bulkhead();
    if (!bulkhead.tryAcquirePermission()) {
      resilience.recordBulkheadRejected(operation);
      return bulkheadRejectedFallback;
    }
    try {
      CircuitBreaker circuitBreaker = policy.circuitBreaker();
      if (!circuitBreaker.tryAcquirePermission()) {
        resilience.recordCircuitRejected(operation);
        return circuitOpenFallback;
      }
      long startNanos = System.nanoTime();
      boolean recorded = false;
      try {
        T outcome = call.get();
        long elapsedNanos = System.nanoTime() - startNanos;
        if (ignored.test(outcome)) {
          circuitBreaker.releasePermission();
        } else if (success.test(outcome)) {
          circuitBreaker.onSuccess(elapsedNanos, TimeUnit.NANOSECONDS);
        } else {
          circuitBreaker.onError(
              elapsedNanos, TimeUnit.NANOSECONDS, new WalletDownstreamFailureException());
        }
        recorded = true;
        return outcome;
      } catch (RuntimeException ex) {
        circuitBreaker.onError(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS, ex);
        recorded = true;
        throw ex;
      } finally {
        if (!recorded) {
          circuitBreaker.releasePermission();
        }
      }
    } finally {
      bulkhead.onComplete();
    }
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
                BoundedHttpBody.readUtf8(response, MAX_WALLET_RESPONSE_BYTES)));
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
                BoundedHttpBody.readUtf8(response, MAX_WALLET_RESPONSE_BYTES)));
  }

  private boolean retryAfterExceedsMaxBackoff(@Nullable Integer retryAfter) {
    return retryAfter != null
        && retryAfter > 0
        && Duration.ofSeconds(retryAfter).compareTo(properties.retry().maxBackoff()) > 0;
  }

  private static boolean isLocalLookupRateLimit(Object outcome) {
    return outcome instanceof LookupOutcome.Retryable retryable
        && "LOCAL_RATE_LIMIT".equals(retryable.errorCode());
  }

  private static String resolveCorrelation(WalletCallContext context) {
    String correlation = context.correlationId();
    if (correlation != null && CORRELATION_PATTERN.matcher(correlation).matches()) {
      return correlation;
    }
    return UUID.randomUUID().toString();
  }

  private static void applyTraceHeaders(HttpHeaders headers, WalletCallContext context) {
    String traceParent = TraceHeaderValidator.validTraceParent(context.traceParent());
    if (traceParent == null) {
      return;
    }
    headers.set("traceparent", traceParent);
    String traceState = TraceHeaderValidator.validTraceState(context.traceState());
    if (traceState != null) {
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

  private record WagerAttempt(
      @Nullable HttpResult response, boolean retryable, @Nullable Integer retryAfterSeconds)
      implements RetryableAttempt {}

  private record CreditAttempt(
      @Nullable HttpResult response,
      boolean retryable,
      @Nullable Integer retryAfterSeconds,
      boolean localRateLimit)
      implements RetryableAttempt {}

  private record LookupAttempt(
      @Nullable HttpResult response,
      boolean retryable,
      @Nullable Integer retryAfterSeconds,
      boolean localRateLimit)
      implements RetryableAttempt {}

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

  private static final class WalletDownstreamFailureException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    WalletDownstreamFailureException() {
      super("wallet downstream transient failure");
    }
  }
}
