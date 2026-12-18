package com.gnovoab.virtualsports.football.sportsbook.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Sportsbook to casino internal-wallet client configuration and safety bounds. */
@ConfigurationProperties("football.wallet")
public record WalletProperties(
    @DefaultValue("http://localhost:8080") URI baseUrl,
    @DefaultValue("virtual-football") String gameId,
    @DefaultValue("virtual-football") List<String> allowedGameIds,
    RateLimits rateLimits,
    Timeouts timeouts,
    Retry retry,
    @DefaultValue("60s") Duration inFlightGrace,
    @DefaultValue("10m") Duration finalizeWindow,
    ServiceJwt serviceJwt,
    Concurrency concurrency) {

  public static final Duration CASINO_LOCK_TIMEOUT = Duration.ofSeconds(5);

  @ConstructorBinding
  public WalletProperties {
    if (baseUrl == null || !baseUrl.isAbsolute()) {
      throw new IllegalArgumentException("football.wallet.base-url must be an absolute URI");
    }
    if (gameId == null || !gameId.equals("virtual-football")) {
      throw new IllegalArgumentException("football.wallet.game-id must be virtual-football");
    }
    if (allowedGameIds == null || !allowedGameIds.contains(gameId)) {
      throw new IllegalArgumentException(
          "football.wallet.allowed-game-ids must contain virtual-football");
    }
    allowedGameIds = List.copyOf(allowedGameIds);
    rateLimits = rateLimits == null ? new RateLimits(480, 480, 480, 480) : rateLimits;
    timeouts =
        timeouts == null
            ? new Timeouts(Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(6))
            : timeouts;
    retry = retry == null ? new Retry(4, Duration.ofMillis(200), Duration.ofSeconds(2)) : retry;
    concurrency = concurrency == null ? new Concurrency(4) : concurrency;
    serviceJwt =
        serviceJwt == null
            ? new ServiceJwt(
                "virtual-football",
                "virtual-football",
                "casino-wallet-internal",
                "virtual-football-2026-01",
                "",
                Duration.ofSeconds(60))
            : serviceJwt;
    if (inFlightGrace == null || inFlightGrace.isZero() || inFlightGrace.isNegative()) {
      throw new IllegalArgumentException("football.wallet.in-flight-grace must be positive");
    }
    if (finalizeWindow == null || finalizeWindow.isZero() || finalizeWindow.isNegative()) {
      throw new IllegalArgumentException("football.wallet.finalize-window must be positive");
    }
    Duration worstCaseWagerEnvelope = worstCaseWagerEnvelope(timeouts, retry);
    Duration minimumGrace = worstCaseWagerEnvelope.plus(CASINO_LOCK_TIMEOUT);
    if (!inFlightGrace.minus(minimumGrace).isPositive()) {
      throw new IllegalArgumentException(
          "football.wallet.in-flight-grace must be strictly greater than worst-case WAGER"
              + " retry envelope plus casino lock_timeout");
    }
  }

  /** Backwards-compatible constructor with default per-operation bulkhead concurrency. */
  public WalletProperties(
      URI baseUrl,
      String gameId,
      List<String> allowedGameIds,
      RateLimits rateLimits,
      Timeouts timeouts,
      Retry retry,
      Duration inFlightGrace,
      Duration finalizeWindow,
      ServiceJwt serviceJwt) {
    this(
        baseUrl,
        gameId,
        allowedGameIds,
        rateLimits,
        timeouts,
        retry,
        inFlightGrace,
        finalizeWindow,
        serviceJwt,
        new Concurrency(4));
  }

  /**
   * Worst-case synchronous WAGER envelope: attempts x (connect + read) plus bounded per-gap backoff
   * (max-backoff also bounds honored Retry-After and downward jitter).
   */
  public static Duration worstCaseWagerEnvelope(Timeouts timeouts, Retry retry) {
    Duration attemptTimeout = timeouts.connect().plus(timeouts.wagerRead());
    Duration total = attemptTimeout.multipliedBy(retry.maxAttempts());
    for (int attempt = 1; attempt < retry.maxAttempts(); attempt++) {
      total = total.plus(retry.maxBackoff());
    }
    return total;
  }

  /** Separate per-operation rate limits in requests per minute (< casino 600/min budget). */
  public record RateLimits(
      @DefaultValue("480") int wagerPerMinute,
      @DefaultValue("480") int payoutPerMinute,
      @DefaultValue("480") int refundPerMinute,
      @DefaultValue("480") int lookupPerMinute) {
    public RateLimits {
      validate(wagerPerMinute, "wager-per-minute");
      validate(payoutPerMinute, "payout-per-minute");
      validate(refundPerMinute, "refund-per-minute");
      validate(lookupPerMinute, "lookup-per-minute");
    }

    private static void validate(int value, String name) {
      if (value < 1 || value > 600) {
        throw new IllegalArgumentException(
            "football.wallet.rate-limits." + name + " must be within 1..600");
      }
    }
  }

  /** Outbound HTTP timeouts. */
  public record Timeouts(
      @DefaultValue("1s") Duration connect,
      @DefaultValue("3s") Duration wagerRead,
      @DefaultValue("6s") Duration asyncRead) {
    public Timeouts {
      requirePositive(connect, "connect");
      requirePositive(wagerRead, "wager-read");
      requirePositive(asyncRead, "async-read");
    }
  }

  /** Bounded synchronous WAGER retry policy. */
  public record Retry(
      @DefaultValue("4") int maxAttempts,
      @DefaultValue("200ms") Duration baseBackoff,
      @DefaultValue("2s") Duration maxBackoff) {
    public Retry {
      if (maxAttempts < 1 || maxAttempts > 6) {
        throw new IllegalArgumentException(
            "football.wallet.retry.max-attempts must be within 1..6");
      }
      requirePositive(baseBackoff, "base-backoff");
      requirePositive(maxBackoff, "max-backoff");
      if (maxBackoff.compareTo(baseBackoff) < 0) {
        throw new IllegalArgumentException("max-backoff must be >= base-backoff");
      }
    }

    public Duration delayForAttempt(int zeroBasedAttempt) {
      long multiplier = 1L << Math.min(zeroBasedAttempt, 20);
      Duration delay = baseBackoff.multipliedBy(multiplier);
      return delay.compareTo(maxBackoff) > 0 ? maxBackoff : delay;
    }
  }

  /** Per-operation Resilience4j bulkhead concurrency cap (separate instance per operation). */
  public record Concurrency(@DefaultValue("4") int maxConcurrentCalls) {
    public Concurrency {
      if (maxConcurrentCalls < 1 || maxConcurrentCalls > 64) {
        throw new IllegalArgumentException(
            "football.wallet.concurrency.max-concurrent-calls must be within 1..64");
      }
    }
  }

  /** Per-service RS256 Service JWT signing config (private key blank fails startup outside dev). */
  public record ServiceJwt(
      @DefaultValue("virtual-football") String issuer,
      @DefaultValue("virtual-football") String subject,
      @DefaultValue("casino-wallet-internal") String audience,
      @DefaultValue("virtual-football-2026-01") String kid,
      @DefaultValue("") String privateKey,
      @DefaultValue("60s") Duration ttl) {
    public ServiceJwt {
      if (issuer == null || !issuer.equals("virtual-football")) {
        throw new IllegalArgumentException(
            "football.wallet.service-jwt.issuer must be virtual-football");
      }
      if (subject == null || !subject.equals("virtual-football")) {
        throw new IllegalArgumentException(
            "football.wallet.service-jwt.subject must be virtual-football");
      }
      if (audience == null || !audience.equals("casino-wallet-internal")) {
        throw new IllegalArgumentException(
            "football.wallet.service-jwt.audience must be casino-wallet-internal");
      }
      if (kid == null || kid.isBlank()) {
        throw new IllegalArgumentException("football.wallet.service-jwt.kid must not be blank");
      }
      privateKey = privateKey == null ? "" : privateKey;
      if (ttl == null
          || ttl.isZero()
          || ttl.isNegative()
          || ttl.compareTo(Duration.ofSeconds(300)) > 0) {
        throw new IllegalArgumentException(
            "football.wallet.service-jwt.ttl must be within 1..300s");
      }
    }
  }

  private static void requirePositive(Duration value, String name) {
    if (value == null || value.isZero() || value.isNegative()) {
      throw new IllegalArgumentException(name + " must be positive");
    }
  }
}
