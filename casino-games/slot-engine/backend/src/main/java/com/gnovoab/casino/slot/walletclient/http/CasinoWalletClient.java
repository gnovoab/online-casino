package com.gnovoab.casino.slot.walletclient.http;

import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.shared.TracePropagation;
import com.gnovoab.casino.slot.walletclient.LookupOutcome;
import com.gnovoab.casino.slot.walletclient.PayoutCommand;
import com.gnovoab.casino.slot.walletclient.PayoutOutcome;
import com.gnovoab.casino.slot.walletclient.WagerAttemptGuard;
import com.gnovoab.casino.slot.walletclient.WagerCommand;
import com.gnovoab.casino.slot.walletclient.WagerLookupCommand;
import com.gnovoab.casino.slot.walletclient.WagerOutcome;
import com.gnovoab.casino.slot.walletclient.WagerOutcome.PreCommitFailure;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.core.functions.CheckedSupplier;
import io.github.resilience4j.retry.Retry;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow.Subscription;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

public final class CasinoWalletClient implements WalletPort {

  private static final Logger LOG = LoggerFactory.getLogger(CasinoWalletClient.class);
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final Pattern CORRELATION_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final Pattern TRACEPARENT_PATTERN =
      Pattern.compile("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
  private static final Pattern TRACESTATE_PATTERN = Pattern.compile("^[\\x20-\\x7E]{1,512}$");
  private static final Pattern GAME_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");
  private static final Pattern IDEMPOTENCY_KEY_PATTERN = Pattern.compile("^[\\x21-\\x7E]{8,128}$");
  private static final String CORRELATION_HEADER = "X-Correlation-Id";
  private static final String PROBLEM_MEDIA_TYPE = "application/problem+json";
  private static final int MAX_RESPONSE_BODY_BYTES = 65_536;
  private static final long MAX_WAGER_MINOR_UNITS = 1_000_000L;
  private static final long MAX_PAYOUT_MINOR_UNITS = 100_000_000L;
  private static final String PROBLEM_RATE_LIMIT = "RATE_LIMIT_EXCEEDED";
  private static final String PROBLEM_SERVICE_UNAVAILABLE = "SERVICE_UNAVAILABLE";
  private static final String PROBLEM_LEDGER_NOT_FOUND = "LEDGER_ENTRY_NOT_FOUND";
  private static final String PROBLEM_SELF_EXCLUDED = "SELF_EXCLUDED";
  private static final String PROBLEM_INSUFFICIENT_FUNDS = "INSUFFICIENT_FUNDS";
  private static final String PROBLEM_VALIDATION = "VALIDATION_ERROR";
  private static final String PROBLEM_UNAUTHORIZED = "UNAUTHORIZED";
  private static final String PROBLEM_FORBIDDEN = "FORBIDDEN";
  private static final String PROBLEM_GAME_ACCESS_DENIED = "GAME_ACCESS_DENIED";
  private static final String PROBLEM_PLAYER_NOT_FOUND = "PLAYER_NOT_FOUND";
  private static final String PROBLEM_IDEMPOTENCY_CONFLICT = "IDEMPOTENCY_KEY_CONFLICT";
  private static final String PROBLEM_EXTERNAL_REF_CONFLICT = "EXTERNAL_REFERENCE_CONFLICT";
  private static final String PROBLEM_GAME_MISMATCH = "GAME_MISMATCH";
  private static final String PROBLEM_SETTLEMENT_CONFLICT = "SETTLEMENT_CONFLICT";
  private static final String PROBLEM_PAYLOAD_TOO_LARGE = "PAYLOAD_TOO_LARGE";
  private static final String PROBLEM_WAGER_NOT_FOUND = "WAGER_NOT_FOUND";
  private static final String PROBLEM_PAYOUT_WINDOW_EXPIRED = "PAYOUT_WINDOW_EXPIRED";
  private static final String PROBLEM_REFUND_WINDOW_EXPIRED = "REFUND_WINDOW_EXPIRED";
  private static final String PROBLEM_REFUND_EXCEEDS_WAGER = "REFUND_EXCEEDS_WAGER";

  private static final Map<Integer, String[]> RECOGNIZED_PROBLEMS =
      Map.ofEntries(
          Map.entry(400, new String[] {PROBLEM_VALIDATION}),
          Map.entry(401, new String[] {PROBLEM_UNAUTHORIZED}),
          Map.entry(
              403,
              new String[] {PROBLEM_SELF_EXCLUDED, PROBLEM_GAME_ACCESS_DENIED, PROBLEM_FORBIDDEN}),
          Map.entry(404, new String[] {PROBLEM_PLAYER_NOT_FOUND, PROBLEM_LEDGER_NOT_FOUND}),
          Map.entry(
              409,
              new String[] {
                PROBLEM_IDEMPOTENCY_CONFLICT,
                PROBLEM_EXTERNAL_REF_CONFLICT,
                PROBLEM_GAME_MISMATCH,
                PROBLEM_SETTLEMENT_CONFLICT
              }),
          Map.entry(413, new String[] {PROBLEM_PAYLOAD_TOO_LARGE}),
          Map.entry(
              422,
              new String[] {
                PROBLEM_INSUFFICIENT_FUNDS,
                PROBLEM_WAGER_NOT_FOUND,
                PROBLEM_PAYOUT_WINDOW_EXPIRED,
                PROBLEM_REFUND_WINDOW_EXPIRED,
                PROBLEM_REFUND_EXCEEDS_WAGER
              }),
          Map.entry(429, new String[] {PROBLEM_RATE_LIMIT}),
          Map.entry(503, new String[] {PROBLEM_SERVICE_UNAVAILABLE}));

  private static final HttpResponse.BodyHandler<BoundedBody> BOUNDED_BODY_HANDLER =
      info -> new BoundedBodySubscriber(MAX_RESPONSE_BODY_BYTES);

  private final String baseUrl;
  private final ServiceJwtMinter jwtMinter;
  private final WalletResilience resilience;
  private final TracePropagation tracePropagation;
  private final SlotMetrics metrics;
  private final Duration wagerReadTimeout;
  private final Duration payoutReadTimeout;
  private final Duration lookupReadTimeout;
  private final HttpClient httpClient;

  public CasinoWalletClient(
      URI baseUrl,
      ServiceJwtMinter jwtMinter,
      WalletResilience resilience,
      TracePropagation tracePropagation,
      SlotMetrics metrics,
      Duration connectTimeout,
      Duration wagerReadTimeout,
      Duration payoutReadTimeout,
      Duration lookupReadTimeout) {
    this.baseUrl = normalizeBaseUrl(baseUrl);
    this.jwtMinter = Objects.requireNonNull(jwtMinter, "jwtMinter");
    this.resilience = Objects.requireNonNull(resilience, "resilience");
    this.tracePropagation = Objects.requireNonNull(tracePropagation, "tracePropagation");
    this.metrics = Objects.requireNonNull(metrics, "metrics");
    Duration validatedConnect = requirePositiveTimeout(connectTimeout, "connect");
    this.wagerReadTimeout = requirePositiveTimeout(wagerReadTimeout, "wager-read");
    this.payoutReadTimeout = requirePositiveTimeout(payoutReadTimeout, "payout-read");
    this.lookupReadTimeout = requirePositiveTimeout(lookupReadTimeout, "lookup-read");
    this.httpClient =
        HttpClient.newBuilder()
            .connectTimeout(validatedConnect)
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
  }

  @Override
  public WagerOutcome wager(WagerCommand command, WagerAttemptGuard beforeAttempt) {
    validateCommandFields(
        command.gameId(),
        command.amountMinorUnits(),
        command.idempotencyKey(),
        MAX_WAGER_MINOR_UNITS);
    Objects.requireNonNull(beforeAttempt, "beforeAttempt");
    AtomicBoolean possiblyCommitted = new AtomicBoolean(false);
    WagerAttempt result;
    try {
      result =
          decorate(
                  resilience.wager(),
                  () -> executeWagerAttempt(command, beforeAttempt, possiblyCommitted))
              .get();
    } catch (Throwable throwable) {
      if (throwable instanceof Error error) {
        throw error;
      }
      result = mapWagerExecutionFailure(throwable);
    }
    WagerOutcome outcome = mapWagerOutcome(result, possiblyCommitted.get());
    recordWalletOutcome(
        "wager", command.roundId(), command.gameId(), outcome, result.circuitOpen());
    return outcome;
  }

  @Override
  public PayoutOutcome payout(PayoutCommand command) {
    validateCommandFields(
        command.gameId(),
        command.amountMinorUnits(),
        command.idempotencyKey(),
        MAX_PAYOUT_MINOR_UNITS);
    PayoutAttempt result;
    try {
      result = decorate(resilience.payout(), () -> executePayoutAttempt(command)).get();
    } catch (Throwable throwable) {
      if (throwable instanceof Error error) {
        throw error;
      }
      result = mapPayoutExecutionFailure(throwable);
    }
    PayoutOutcome outcome = mapPayoutOutcome(result);
    recordWalletOutcome(
        "payout", command.roundId(), command.gameId(), outcome, result.circuitOpen());
    return outcome;
  }

  @Override
  public LookupOutcome lookupWager(WagerLookupCommand command) {
    validateGameId(command.gameId());
    validateAmount(command.expectedAmountMinorUnits(), MAX_WAGER_MINOR_UNITS);
    LookupAttempt result;
    try {
      result = decorate(resilience.lookup(), () -> executeLookupAttempt(command)).get();
    } catch (Throwable throwable) {
      if (throwable instanceof Error error) {
        throw error;
      }
      result = mapLookupExecutionFailure(throwable);
    }
    LookupOutcome outcome = mapLookupOutcome(result);
    recordWalletOutcome(
        "lookup", command.roundId(), command.gameId(), outcome, result.circuitOpen());
    return outcome;
  }

  private WagerAttempt executeWagerAttempt(
      WagerCommand command, WagerAttemptGuard beforeAttempt, AtomicBoolean possiblyCommitted) {
    if (!beforeAttempt.allowAttempt()) {
      throw WalletResilience.GuardDeniedException.wagerAttemptDenied();
    }
    HttpRequest request =
        buildMutationRequest(
            command.playerId(),
            "wagers",
            command.gameId(),
            command.roundId(),
            command.amountMinorUnits(),
            command.idempotencyKey(),
            wagerReadTimeout);
    WagerAttempt attempt = classifyWagerResponse(send(request, wagerReadTimeout), command);
    if (attempt.ambiguous()) {
      possiblyCommitted.set(true);
    }
    if (attempt.retryable()) {
      throw new WalletResilience.TransientAttemptException(attempt, attempt.retryAfterMillis());
    }
    return attempt;
  }

  private PayoutAttempt executePayoutAttempt(PayoutCommand command) {
    HttpRequest request =
        buildMutationRequest(
            command.playerId(),
            "payouts",
            command.gameId(),
            command.roundId(),
            command.amountMinorUnits(),
            command.idempotencyKey(),
            payoutReadTimeout);
    PayoutAttempt attempt = classifyPayoutResponse(send(request, payoutReadTimeout), command);
    if (attempt.retryable()) {
      throw new WalletResilience.TransientAttemptException(attempt, attempt.retryAfterMillis());
    }
    return attempt;
  }

  private LookupAttempt executeLookupAttempt(WagerLookupCommand command) {
    HttpRequest request = buildLookupRequest(command);
    LookupAttempt attempt = classifyLookupResponse(send(request, lookupReadTimeout), command);
    if (attempt.retryable()) {
      throw new WalletResilience.TransientAttemptException(attempt, attempt.retryAfterMillis());
    }
    return attempt;
  }

  private HttpRequest buildMutationRequest(
      UUID playerId,
      String resource,
      String gameId,
      UUID roundId,
      long amountMinorUnits,
      String idempotencyKey,
      Duration readTimeout) {
    URI uri = URI.create(baseUrl + "/v1/internal/wallets/" + playerId + "/" + resource);
    byte[] body = mutationBody(amountMinorUnits, gameId, roundId);
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(uri)
            .timeout(readTimeout)
            .header("Authorization", "Bearer " + jwtMinter.mint())
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("Idempotency-Key", idempotencyKey);
    applyPropagationHeaders(builder);
    return builder.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
  }

  private HttpRequest buildLookupRequest(WagerLookupCommand command) {
    String query =
        "?externalReferenceId="
            + encode(command.roundId().toString())
            + "&type=WAGER&gameId="
            + encode(command.gameId());
    URI uri =
        URI.create(
            baseUrl + "/v1/internal/wallets/" + command.playerId() + "/ledger-entries" + query);
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(uri)
            .timeout(lookupReadTimeout)
            .header("Authorization", "Bearer " + jwtMinter.mint())
            .header("Accept", "application/json");
    applyPropagationHeaders(builder);
    return builder.GET().build();
  }

  private void applyPropagationHeaders(HttpRequest.Builder builder) {
    Map<String, String> outbound = tracePropagation.currentHeaders();
    String correlationId = matchingHeader(outbound, CORRELATION_HEADER, CORRELATION_ID_PATTERN);
    if (correlationId == null) {
      correlationId = UUID.randomUUID().toString();
    }
    builder.header(CORRELATION_HEADER, correlationId);
    String traceparent = matchingHeader(outbound, "traceparent", TRACEPARENT_PATTERN);
    if (traceparent != null) {
      builder.header("traceparent", traceparent);
    }
    String tracestate = matchingHeader(outbound, "tracestate", TRACESTATE_PATTERN);
    if (tracestate != null) {
      builder.header("tracestate", tracestate);
    }
  }

  private static @Nullable String matchingHeader(
      Map<String, String> headers, String name, Pattern pattern) {
    for (Map.Entry<String, String> entry : headers.entrySet()) {
      if (name.equalsIgnoreCase(entry.getKey()) && pattern.matcher(entry.getValue()).matches()) {
        return entry.getValue();
      }
    }
    return null;
  }

  private static byte[] mutationBody(long amountMinorUnits, String gameId, UUID roundId) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("amount", BigDecimal.valueOf(amountMinorUnits, 2));
    body.put("gameId", gameId);
    body.put("externalReferenceId", roundId.toString());
    return MAPPER.writeValueAsBytes(body);
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private TransportResult send(HttpRequest request, Duration timeout) {
    CompletableFuture<HttpResponse<BoundedBody>> future =
        httpClient.sendAsync(request, BOUNDED_BODY_HANDLER);
    try {
      HttpResponse<BoundedBody> response = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
      BoundedBody body = response.body();
      byte[] bytes = body == null || body.oversized() ? new byte[0] : body.bytes();
      return new ResponseResult(response.statusCode(), response.headers(), bytes);
    } catch (TimeoutException ex) {
      future.cancel(true);
      return possiblySent();
    } catch (InterruptedException ex) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      return possiblySent();
    } catch (ExecutionException ex) {
      Throwable cause = ex.getCause();
      if (cause instanceof HttpConnectTimeoutException || cause instanceof ConnectException) {
        return neverSent();
      }
      return possiblySent();
    } catch (CancellationException ex) {
      return possiblySent();
    } catch (RuntimeException ex) {
      return possiblySent();
    }
  }

  private WagerAttempt classifyWagerResponse(TransportResult transport, WagerCommand command) {
    if (transport instanceof TransportFailure failure) {
      return failure.possiblySent()
          ? WagerAttempt.ambiguous(true, 0)
          : WagerAttempt.preCommit(PreCommitFailure.OTHER, true, 0);
    }
    ResponseResult response = (ResponseResult) transport;
    int status = response.status();
    Long retryAfter = retryAfterMillis(response.headers());
    if (status == 200) {
      WalletJson.Receipt receipt = WalletJson.parseReceipt(response.body());
      if (receipt != null
          && matches(
              receipt, "WAGER", command.gameId(), command.roundId(), command.amountMinorUnits())) {
        return WagerAttempt.confirmed(receipt.balanceAfterMinorUnits());
      }
      return WagerAttempt.ambiguous(true, 0);
    }
    if (status >= 500 && status != 503) {
      return WagerAttempt.ambiguous(true, 0);
    }
    String errorCode = errorCode(response);
    if (status == 429) {
      long delay = retryAfter == null ? 0L : retryAfter;
      if (PROBLEM_RATE_LIMIT.equals(errorCode)) {
        return WagerAttempt.preCommit(PreCommitFailure.OTHER, true, delay);
      }
      return WagerAttempt.ambiguous(true, delay);
    }
    if (status == 503) {
      if (PROBLEM_SERVICE_UNAVAILABLE.equals(errorCode)) {
        return WagerAttempt.preCommit(PreCommitFailure.OTHER, true, 0);
      }
      return WagerAttempt.ambiguous(true, 0);
    }
    if (status >= 400 && status < 500 && isRecognized(status, errorCode)) {
      return WagerAttempt.preCommit(classifyPreCommitFailure(status, errorCode), false, 0);
    }
    return WagerAttempt.ambiguous(false, 0);
  }

  private PayoutAttempt classifyPayoutResponse(TransportResult transport, PayoutCommand command) {
    if (transport instanceof TransportFailure) {
      return PayoutAttempt.transientFailure(true, 0);
    }
    ResponseResult response = (ResponseResult) transport;
    int status = response.status();
    Long retryAfter = retryAfterMillis(response.headers());
    if (status == 200) {
      WalletJson.Receipt receipt = WalletJson.parseReceipt(response.body());
      if (receipt == null) {
        return PayoutAttempt.transientFailure(true, 0);
      }
      if (!matches(
          receipt, "PAYOUT", command.gameId(), command.roundId(), command.amountMinorUnits())) {
        return PayoutAttempt.nonRetryable();
      }
      return PayoutAttempt.confirmed(receipt.balanceAfterMinorUnits());
    }
    if (status == 429 || status >= 500) {
      return PayoutAttempt.transientFailure(true, retryAfter == null ? 0 : retryAfter);
    }
    if (status >= 400 && status < 500) {
      return PayoutAttempt.nonRetryable();
    }
    return PayoutAttempt.transientFailure(true, 0);
  }

  private LookupAttempt classifyLookupResponse(
      TransportResult transport, WagerLookupCommand command) {
    if (transport instanceof TransportFailure) {
      return LookupAttempt.transientFailure(true, 0);
    }
    ResponseResult response = (ResponseResult) transport;
    int status = response.status();
    Long retryAfter = retryAfterMillis(response.headers());
    if (status == 200) {
      WalletJson.Receipt receipt = WalletJson.parseReceipt(response.body());
      if (receipt == null) {
        return LookupAttempt.transientFailure(true, 0);
      }
      if (!matches(
          receipt,
          "WAGER",
          command.gameId(),
          command.roundId(),
          command.expectedAmountMinorUnits())) {
        return LookupAttempt.mismatch();
      }
      return LookupAttempt.found(receipt.balanceAfterMinorUnits());
    }
    if (status == 404) {
      String errorCode = errorCode(response);
      return PROBLEM_LEDGER_NOT_FOUND.equals(errorCode)
          ? LookupAttempt.notFound()
          : LookupAttempt.unavailable();
    }
    if (status == 429 || status >= 500) {
      return LookupAttempt.transientFailure(true, retryAfter == null ? 0 : retryAfter);
    }
    if (status >= 400 && status < 500) {
      return LookupAttempt.unavailable();
    }
    return LookupAttempt.transientFailure(true, 0);
  }

  private static boolean matches(
      WalletJson.Receipt receipt,
      String expectedType,
      String gameId,
      UUID roundId,
      long amountMinor) {
    return expectedType.equals(receipt.type())
        && gameId.equals(receipt.gameId())
        && roundId.toString().equals(receipt.externalReferenceId())
        && receipt.amountMinorUnits() == amountMinor;
  }

  private static @Nullable String errorCode(ResponseResult response) {
    if (!isProblemJson(response.headers())) {
      return null;
    }
    return WalletJson.parseErrorCode(response.body());
  }

  private static boolean isProblemJson(HttpHeaders headers) {
    String contentType = headers.firstValue("Content-Type").orElse(null);
    if (contentType == null) {
      return false;
    }
    String normalized = contentType.toLowerCase(Locale.ROOT);
    int separator = normalized.indexOf(';');
    if (separator >= 0) {
      normalized = normalized.substring(0, separator);
    }
    return PROBLEM_MEDIA_TYPE.equals(normalized.trim());
  }

  private static boolean isRecognized(int status, @Nullable String errorCode) {
    if (errorCode == null) {
      return false;
    }
    String[] codes = RECOGNIZED_PROBLEMS.get(status);
    if (codes == null) {
      return false;
    }
    for (String code : codes) {
      if (code.equals(errorCode)) {
        return true;
      }
    }
    return false;
  }

  private static PreCommitFailure classifyPreCommitFailure(int status, @Nullable String errorCode) {
    if (status == 403 && PROBLEM_SELF_EXCLUDED.equals(errorCode)) {
      return PreCommitFailure.SELF_EXCLUDED;
    }
    if (status == 422 && PROBLEM_INSUFFICIENT_FUNDS.equals(errorCode)) {
      return PreCommitFailure.INSUFFICIENT_FUNDS;
    }
    return PreCommitFailure.OTHER;
  }

  private static @Nullable Long retryAfterMillis(HttpHeaders headers) {
    String value = headers.firstValue("Retry-After").orElse(null);
    if (value == null) {
      return null;
    }
    String trimmed = value.trim();
    if (trimmed.isEmpty() || trimmed.length() > 10) {
      return null;
    }
    for (int i = 0; i < trimmed.length(); i++) {
      char ch = trimmed.charAt(i);
      if (ch < '0' || ch > '9') {
        return null;
      }
    }
    long millis = Long.parseLong(trimmed) * 1_000L;
    return Math.min(millis, WalletResilience.MAX_RETRY_AFTER_MILLIS);
  }

  private WagerOutcome mapWagerOutcome(WagerAttempt attempt, boolean possiblyCommitted) {
    if (attempt.isLeaseLost()) {
      return WagerOutcome.LeaseLost.INSTANCE;
    }
    if (attempt.kind() == WagerAttemptKind.CONFIRMED) {
      return new WagerOutcome.Confirmed(attempt.balanceAfterMinorUnits());
    }
    if (attempt.kind() == WagerAttemptKind.AMBIGUOUS || possiblyCommitted) {
      return WagerOutcome.Ambiguous.INSTANCE;
    }
    PreCommitFailure failure =
        attempt.failure() == null ? PreCommitFailure.OTHER : attempt.failure();
    return new WagerOutcome.PreCommitRejected(failure);
  }

  private PayoutOutcome mapPayoutOutcome(PayoutAttempt attempt) {
    return switch (attempt.kind()) {
      case CONFIRMED -> new PayoutOutcome.Confirmed(attempt.balanceAfterMinorUnits());
      case TRANSIENT -> PayoutOutcome.TransientFailure.INSTANCE;
      case NON_RETRYABLE -> PayoutOutcome.NonRetryable.INSTANCE;
    };
  }

  private LookupOutcome mapLookupOutcome(LookupAttempt attempt) {
    return switch (attempt.kind()) {
      case FOUND -> new LookupOutcome.Found(attempt.balanceAfterMinorUnits());
      case NOT_FOUND -> LookupOutcome.NotFound.INSTANCE;
      case MISMATCH -> LookupOutcome.Mismatch.INSTANCE;
      case TRANSIENT -> LookupOutcome.TransientFailure.INSTANCE;
      case UNAVAILABLE -> LookupOutcome.Unavailable.INSTANCE;
    };
  }

  private WagerAttempt mapWagerExecutionFailure(Throwable throwable) {
    if (throwable instanceof WalletResilience.GuardDeniedException) {
      return WagerAttempt.leaseLost();
    }
    if (throwable instanceof CallNotPermittedException) {
      return WagerAttempt.preCommit(PreCommitFailure.OTHER, false, 0, true);
    }
    if (throwable instanceof BulkheadFullException) {
      return WagerAttempt.preCommit(PreCommitFailure.OTHER, false, 0);
    }
    if (throwable instanceof WalletResilience.TransientAttemptException transientFailure) {
      if (transientFailure.attemptResult() instanceof WagerAttempt attempt) {
        return attempt;
      }
      return WagerAttempt.ambiguous(true, 0);
    }
    return WagerAttempt.ambiguous(false, 0);
  }

  private PayoutAttempt mapPayoutExecutionFailure(Throwable throwable) {
    if (throwable instanceof CallNotPermittedException) {
      return PayoutAttempt.transientFailure(false, 0, true);
    }
    if (throwable instanceof BulkheadFullException) {
      return PayoutAttempt.transientFailure(false, 0);
    }
    if (throwable instanceof WalletResilience.TransientAttemptException transientFailure) {
      if (transientFailure.attemptResult() instanceof PayoutAttempt attempt) {
        return attempt;
      }
    }
    return PayoutAttempt.transientFailure(false, 0);
  }

  private LookupAttempt mapLookupExecutionFailure(Throwable throwable) {
    if (throwable instanceof CallNotPermittedException) {
      return LookupAttempt.transientFailure(false, 0, true);
    }
    if (throwable instanceof BulkheadFullException) {
      return LookupAttempt.transientFailure(false, 0);
    }
    if (throwable instanceof WalletResilience.TransientAttemptException transientFailure) {
      if (transientFailure.attemptResult() instanceof LookupAttempt attempt) {
        return attempt;
      }
    }
    return LookupAttempt.transientFailure(false, 0);
  }

  private static <T> CheckedSupplier<T> decorate(
      WalletResilience.Instance instance, CheckedSupplier<T> attempt) {
    CheckedSupplier<T> bulkheaded = Bulkhead.decorateCheckedSupplier(instance.bulkhead(), attempt);
    CheckedSupplier<T> retried = Retry.decorateCheckedSupplier(instance.retry(), bulkheaded);
    return CircuitBreaker.decorateCheckedSupplier(instance.circuitBreaker(), retried);
  }

  private void recordWalletOutcome(
      String operation, UUID roundId, String gameId, WagerOutcome outcome, boolean circuitOpen) {
    String label;
    if (outcome instanceof WagerOutcome.Confirmed) {
      label = "success";
    } else if (outcome instanceof WagerOutcome.PreCommitRejected) {
      label = circuitOpen ? "circuit_open" : "nonretryable";
    } else if (outcome instanceof WagerOutcome.Ambiguous) {
      label = "ambiguous";
    } else {
      return;
    }
    recordWallet(operation, roundId, gameId, label);
  }

  private void recordWalletOutcome(
      String operation, UUID roundId, String gameId, PayoutOutcome outcome, boolean circuitOpen) {
    String label =
        switch (outcome) {
          case PayoutOutcome.Confirmed ignored -> "success";
          case PayoutOutcome.TransientFailure ignored -> circuitOpen ? "circuit_open" : "transient";
          case PayoutOutcome.NonRetryable ignored -> "nonretryable";
        };
    recordWallet(operation, roundId, gameId, label);
  }

  private void recordWalletOutcome(
      String operation, UUID roundId, String gameId, LookupOutcome outcome, boolean circuitOpen) {
    String label =
        switch (outcome) {
          case LookupOutcome.Found ignored -> "success";
          case LookupOutcome.NotFound ignored -> "nonretryable";
          case LookupOutcome.Mismatch ignored -> "nonretryable";
          case LookupOutcome.TransientFailure ignored -> circuitOpen ? "circuit_open" : "transient";
          case LookupOutcome.Unavailable ignored -> "nonretryable";
        };
    recordWallet(operation, roundId, gameId, label);
  }

  private void recordWallet(String operation, UUID roundId, String gameId, String outcome) {
    metrics.recordWalletOutcome(operation, outcome);
    LOG.info(
        "wallet request operation={} gameId={} roundId={} outcome={}",
        operation,
        gameId,
        roundId,
        outcome);
  }

  private static void validateCommandFields(
      String gameId, long amountMinorUnits, String idempotencyKey, long maxMinorUnits) {
    validateGameId(gameId);
    validateAmount(amountMinorUnits, maxMinorUnits);
    if (!IDEMPOTENCY_KEY_PATTERN.matcher(idempotencyKey).matches()) {
      throw new IllegalArgumentException(
          "slot.wallet Idempotency-Key must match ^[\\x21-\\x7E]{8,128}$");
    }
  }

  private static void validateGameId(String gameId) {
    if (!GAME_ID_PATTERN.matcher(gameId).matches()) {
      throw new IllegalArgumentException("slot.wallet gameId must match ^[a-z0-9][a-z0-9-]{0,63}$");
    }
  }

  private static void validateAmount(long amountMinorUnits, long maxMinorUnits) {
    if (amountMinorUnits < 1L || amountMinorUnits > maxMinorUnits) {
      throw new IllegalArgumentException(
          "slot.wallet amountMinorUnits is outside supported bounds");
    }
  }

  private static String normalizeBaseUrl(URI baseUrl) {
    Objects.requireNonNull(baseUrl, "baseUrl");
    String scheme = baseUrl.getScheme();
    String host = baseUrl.getHost();
    if (scheme == null
        || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
        || host == null) {
      throw new IllegalArgumentException("slot.wallet.base-url must be an absolute http(s) URL");
    }
    if (baseUrl.getRawUserInfo() != null
        || baseUrl.getRawQuery() != null
        || baseUrl.getRawFragment() != null) {
      throw new IllegalArgumentException(
          "slot.wallet.base-url must not contain userinfo, query, or fragment");
    }
    if ("http".equalsIgnoreCase(scheme) && !isLoopbackHost(host)) {
      throw new IllegalArgumentException(
          "slot.wallet.base-url must use https unless the host is loopback");
    }
    String value = baseUrl.toString();
    while (value.endsWith("/")) {
      value = value.substring(0, value.length() - 1);
    }
    return value;
  }

  private static boolean isLoopbackHost(String host) {
    String normalized = host.toLowerCase(Locale.ROOT);
    return "localhost".equals(normalized)
        || "127.0.0.1".equals(normalized)
        || "::1".equals(normalized)
        || "[::1]".equals(normalized);
  }

  private static Duration requirePositiveTimeout(Duration timeout, String name) {
    if (timeout == null || timeout.isZero() || timeout.isNegative()) {
      throw new IllegalArgumentException("slot.wallet " + name + " timeout must be positive");
    }
    return timeout;
  }

  private static TransportResult neverSent() {
    return new TransportFailure(false);
  }

  private static TransportResult possiblySent() {
    return new TransportFailure(true);
  }

  private sealed interface TransportResult permits ResponseResult, TransportFailure {}

  private record ResponseResult(int status, HttpHeaders headers, byte[] body)
      implements TransportResult {}

  private record TransportFailure(boolean possiblySent) implements TransportResult {}

  private record BoundedBody(byte[] bytes, boolean oversized) {
    private static final BoundedBody OVERSIZED = new BoundedBody(new byte[0], true);
  }

  private static final class BoundedBodySubscriber
      implements HttpResponse.BodySubscriber<BoundedBody> {
    private final CompletableFuture<BoundedBody> future = new CompletableFuture<>();
    private final int maxBytes;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private @Nullable Subscription subscription;
    private int total;
    private boolean finished;

    private BoundedBodySubscriber(int maxBytes) {
      this.maxBytes = maxBytes;
    }

    @Override
    public CompletionStage<BoundedBody> getBody() {
      return future;
    }

    @Override
    public void onSubscribe(Subscription subscription) {
      this.subscription = subscription;
      subscription.request(1);
    }

    @Override
    public void onNext(List<ByteBuffer> items) {
      if (finished) {
        return;
      }
      Subscription active = Objects.requireNonNull(subscription, "subscription");
      for (ByteBuffer item : items) {
        int remaining = item.remaining();
        if (total + remaining > maxBytes) {
          finished = true;
          active.cancel();
          future.complete(BoundedBody.OVERSIZED);
          return;
        }
        if (remaining > 0) {
          byte[] chunk = new byte[remaining];
          item.get(chunk);
          buffer.write(chunk, 0, remaining);
          total += remaining;
        }
      }
      active.request(1);
    }

    @Override
    public void onError(Throwable throwable) {
      if (finished) {
        return;
      }
      finished = true;
      future.completeExceptionally(throwable);
    }

    @Override
    public void onComplete() {
      if (finished) {
        return;
      }
      finished = true;
      future.complete(new BoundedBody(buffer.toByteArray(), false));
    }
  }

  private enum WagerAttemptKind {
    CONFIRMED,
    PRE_COMMIT,
    AMBIGUOUS,
    LEASE_LOST
  }

  private record WagerAttempt(
      WagerAttemptKind kind,
      @Nullable PreCommitFailure failure,
      long balanceAfterMinorUnits,
      boolean retryable,
      boolean ambiguous,
      long retryAfterMillis,
      boolean circuitOpen) {

    static WagerAttempt confirmed(long balanceAfter) {
      return new WagerAttempt(
          WagerAttemptKind.CONFIRMED, null, balanceAfter, false, false, 0, false);
    }

    static WagerAttempt preCommit(PreCommitFailure failure, boolean retryable, long retryAfter) {
      return preCommit(failure, retryable, retryAfter, false);
    }

    static WagerAttempt preCommit(
        PreCommitFailure failure, boolean retryable, long retryAfter, boolean circuitOpen) {
      return new WagerAttempt(
          WagerAttemptKind.PRE_COMMIT, failure, 0, retryable, false, retryAfter, circuitOpen);
    }

    static WagerAttempt ambiguous(boolean retryable, long retryAfter) {
      return new WagerAttempt(
          WagerAttemptKind.AMBIGUOUS, null, 0, retryable, true, retryAfter, false);
    }

    static WagerAttempt leaseLost() {
      return new WagerAttempt(WagerAttemptKind.LEASE_LOST, null, 0, false, false, 0, false);
    }

    boolean isLeaseLost() {
      return kind == WagerAttemptKind.LEASE_LOST;
    }
  }

  private enum PayoutAttemptKind {
    CONFIRMED,
    TRANSIENT,
    NON_RETRYABLE
  }

  private record PayoutAttempt(
      PayoutAttemptKind kind,
      long balanceAfterMinorUnits,
      boolean retryable,
      long retryAfterMillis,
      boolean circuitOpen) {

    static PayoutAttempt confirmed(long balanceAfter) {
      return new PayoutAttempt(PayoutAttemptKind.CONFIRMED, balanceAfter, false, 0, false);
    }

    static PayoutAttempt transientFailure(boolean retryable, long retryAfter) {
      return transientFailure(retryable, retryAfter, false);
    }

    static PayoutAttempt transientFailure(boolean retryable, long retryAfter, boolean circuitOpen) {
      return new PayoutAttempt(PayoutAttemptKind.TRANSIENT, 0, retryable, retryAfter, circuitOpen);
    }

    static PayoutAttempt nonRetryable() {
      return new PayoutAttempt(PayoutAttemptKind.NON_RETRYABLE, 0, false, 0, false);
    }
  }

  private enum LookupAttemptKind {
    FOUND,
    NOT_FOUND,
    MISMATCH,
    TRANSIENT,
    UNAVAILABLE
  }

  private record LookupAttempt(
      LookupAttemptKind kind,
      long balanceAfterMinorUnits,
      boolean retryable,
      long retryAfterMillis,
      boolean circuitOpen) {

    static LookupAttempt found(long balanceAfter) {
      return new LookupAttempt(LookupAttemptKind.FOUND, balanceAfter, false, 0, false);
    }

    static LookupAttempt notFound() {
      return new LookupAttempt(LookupAttemptKind.NOT_FOUND, 0, false, 0, false);
    }

    static LookupAttempt mismatch() {
      return new LookupAttempt(LookupAttemptKind.MISMATCH, 0, false, 0, false);
    }

    static LookupAttempt unavailable() {
      return new LookupAttempt(LookupAttemptKind.UNAVAILABLE, 0, false, 0, false);
    }

    static LookupAttempt transientFailure(boolean retryable, long retryAfter) {
      return transientFailure(retryable, retryAfter, false);
    }

    static LookupAttempt transientFailure(boolean retryable, long retryAfter, boolean circuitOpen) {
      return new LookupAttempt(LookupAttemptKind.TRANSIENT, 0, retryable, retryAfter, circuitOpen);
    }
  }
}
