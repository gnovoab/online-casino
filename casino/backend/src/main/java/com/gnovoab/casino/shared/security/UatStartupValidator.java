package com.gnovoab.casino.shared.security;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.BindResult;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Fail-closed startup guard for the hosted {@code uat} profile (board #241, SF-REQ-06.05/06.06).
 * Runs on {@link ApplicationEnvironmentPreparedEvent} (registered in {@code spring.factories}),
 * after config data is loaded and before any bean exists, so an unsafe configuration can never
 * start. Violation messages name properties only, never values.
 */
public class UatStartupValidator
    implements ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {

  static final String DEV_DEFAULT_PEPPER = "casino-dev-identity-hash-pepper-not-for-prod";
  static final int MIN_PEPPER_BYTES = 32;
  private static final String INTERNAL_AUDIENCE = "casino-wallet-internal";
  private static final String DATASOURCE_PREFIX = "jdbc:postgresql://";
  private static final String INTERNAL_PREFIX = "casino.security.internal-services.";
  private static final String VIRTUAL_FOOTBALL = "virtual-football";
  private static final String SLOT_ENGINE = "slot-engine";
  private static final BigDecimal MIN_CAP = new BigDecimal("0.01");

  private record ClientPolicy(
      String kid,
      String gameId,
      Set<String> allowedOperations,
      BigDecimal maxWager,
      BigDecimal maxPayout,
      int maxRatePerMinute) {}

  private static final Map<String, ClientPolicy> CLIENT_POLICIES =
      Map.of(
          SLOT_ENGINE,
          new ClientPolicy(
              "slot-engine-2026-01",
              "classic-3reel",
              Set.of("wagers", "payouts", "ledger-entries"),
              new BigDecimal("1000.00"),
              new BigDecimal("250000.00"),
              60),
          VIRTUAL_FOOTBALL,
          new ClientPolicy(
              "virtual-football-2026-01",
              "virtual-football",
              InternalSecurityProperties.OPERATIONS,
              new BigDecimal("10000.00"),
              new BigDecimal("1000000.00"),
              120));

  /**
   * Direct (non-pooler) Neon endpoint host, optional cluster label, optional port. ASSUMPTION: Neon
   * direct hosts look like {@code ep-<name>-<id>.<region>.aws.neon.tech} (newer ones add a {@code
   * c-N} label); the pooled form {@code ep-<name>-<id>-pooler...} is rejected. Adjust this one
   * constant if the real host differs; it is deliberately not a property.
   */
  private static final Pattern NEON_DIRECT_HOST =
      Pattern.compile(
          "ep-(?![a-z0-9-]*-pooler\\.)[a-z0-9-]+\\.(?:[a-z0-9-]+\\.){1,2}aws\\.neon\\.tech(?::[0-9]{1,5})?");

  private static final Set<String> JDBC_PARAMS =
      Set.of(
          "sslmode",
          "sslfactory",
          "sslrootcert",
          "connectTimeout",
          "socketTimeout",
          "tcpKeepAlive",
          "ApplicationName",
          "channelBinding");
  private static final Set<String> SSL_FACTORIES =
      Set.of("org.postgresql.ssl.DefaultJavaSSLFactory", "org.postgresql.ssl.LibPQFactory");
  private static final List<String> UNSUPPORTED_DB_KEYS =
      List.of(
          "spring.datasource.hikari.jdbc-url",
          "spring.flyway.url",
          "spring.flyway.user",
          "spring.flyway.password");
  private static final Set<String> LOOPBACK_HOSTS =
      Set.of("localhost", "127.0.0.1", "::1", "[::1]", "0.0.0.0", "[::]");

  @Override
  public int getOrder() {
    return Ordered.LOWEST_PRECEDENCE;
  }

  @Override
  public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
    validate(event.getEnvironment());
  }

  /** Throws {@link IllegalStateException} listing every violated rule when uat is active. */
  public static void validate(Environment env) {
    if (!env.acceptsProfiles(Profiles.of("uat"))) {
      return;
    }
    List<String> violations = new ArrayList<>();
    checkProfiles(env, violations);
    checkJwt(env, violations);
    checkPepper(env, violations);
    checkCors(env, violations);
    checkDatabase(env, violations);
    if (flag(env, INTERNAL_PREFIX + "enabled", true, violations)) {
      checkInternalServices(env, violations);
    }
    if (!violations.isEmpty()) {
      throw new IllegalStateException(
          "uat profile rejected (fail closed): " + String.join("; ", violations));
    }
  }

  /**
   * Conditional two-client allow-list for internal services in uat (boards #440, #451): only {@code
   * slot-engine} and {@code virtual-football} with explicit per-client flags; neither, either, or
   * both may be enabled. Enabled clients require exact gameIds, allowed-operations, caps, rate
   * budgets and a UAT-only key distinct from the player key and other clients; missing or blank
   * keys are non-fatal (runtime marks the client UNAVAILABLE), while malformed, weak, or shared
   * keys fail closed. Messages name properties only and never echo values or key material.
   */
  private static void checkInternalServices(Environment env, List<String> violations) {
    if (!INTERNAL_AUDIENCE.equals(get(env, INTERNAL_PREFIX + "audience"))) {
      violations.add(INTERNAL_PREFIX + "audience must be " + INTERNAL_AUDIENCE + " in uat");
    }
    if (Boolean.FALSE.equals(
        requireBoolean(env, INTERNAL_PREFIX + "require-configured-clients", violations))) {
      violations.add(
          INTERNAL_PREFIX
              + "require-configured-clients must be true in uat when internal services are enabled");
    }
    requireIntInRange(env, INTERNAL_PREFIX + "max-token-ttl-seconds", 1, 60, violations);
    requireIntInRange(env, INTERNAL_PREFIX + "clock-skew-seconds", 0, 30, violations);
    for (String budget :
        new String[] {
          "wager-rate-limit-per-minute",
          "payout-rate-limit-per-minute",
          "lookup-rate-limit-per-minute",
          "refund-rate-limit-per-minute"
        }) {
      requireIntInRange(env, INTERNAL_PREFIX + budget, 1, 600, violations);
    }
    Integer maxBodyBytes = bindInteger(env, INTERNAL_PREFIX + "max-body-bytes", violations);
    if (maxBodyBytes != null && (maxBodyBytes < 1 || maxBodyBytes > 8192)) {
      violations.add(INTERNAL_PREFIX + "max-body-bytes must be in [1, 8192] in uat");
    }
    Double bulkhead = bindDouble(env, INTERNAL_PREFIX + "bulkhead-max-pool-ratio", violations);
    if (bulkhead != null && (bulkhead <= 0.0 || bulkhead > 0.60)) {
      violations.add(INTERNAL_PREFIX + "bulkhead-max-pool-ratio must be in (0, 0.60] in uat");
    }

    Map<String, InternalSecurityProperties.ClientConfig> clients = boundClients(env, violations);
    if (clients == null) {
      return;
    }
    for (String serviceId : clients.keySet()) {
      if (!CLIENT_POLICIES.containsKey(serviceId)) {
        violations.add(
            INTERNAL_PREFIX
                + "clients contains an unknown client; only slot-engine and virtual-football are"
                + " allowed in uat");
      }
    }
    BigDecimal globalWager = bindBigDecimal(env, "casino.wallet.max-wager-amount", violations);
    BigDecimal globalPayout = bindBigDecimal(env, "casino.wallet.max-payout-amount", violations);
    BigInteger playerModulus = playerPublicKeyModulus(env, violations);
    Map<BigInteger, String> enabledKeyOwners = new HashMap<>();
    for (Map.Entry<String, ClientPolicy> policyEntry : CLIENT_POLICIES.entrySet()) {
      String serviceId = policyEntry.getKey();
      String prefix = INTERNAL_PREFIX + "clients." + serviceId + ".";
      InternalSecurityProperties.ClientConfig client = clients.get(serviceId);
      if (client == null) {
        violations.add(INTERNAL_PREFIX + "clients." + serviceId + " must be configured in uat");
        continue;
      }
      Boolean enabled = requireBoolean(env, prefix + "enabled", violations);
      if (Boolean.TRUE.equals(enabled)) {
        checkEnabledClient(
            serviceId,
            prefix,
            client,
            policyEntry.getValue(),
            globalWager,
            globalPayout,
            playerModulus,
            enabledKeyOwners,
            violations);
      }
    }
  }

  private static @Nullable Map<String, InternalSecurityProperties.ClientConfig> boundClients(
      Environment env, List<String> violations) {
    try {
      BindResult<Map<String, InternalSecurityProperties.ClientConfig>> bound =
          Binder.get(env)
              .bind(
                  INTERNAL_PREFIX + "clients",
                  Bindable.mapOf(String.class, InternalSecurityProperties.ClientConfig.class));
      if (!bound.isBound() || bound.get().isEmpty()) {
        violations.add(
            INTERNAL_PREFIX + "clients must configure slot-engine and virtual-football in uat");
        return null;
      }
      return bound.get();
    } catch (BindException | IllegalArgumentException ex) {
      violations.add(INTERNAL_PREFIX + "clients is invalid in uat");
      return null;
    }
  }

  private static void checkEnabledClient(
      String serviceId,
      String prefix,
      InternalSecurityProperties.ClientConfig client,
      ClientPolicy policy,
      @Nullable BigDecimal globalWager,
      @Nullable BigDecimal globalPayout,
      @Nullable BigInteger playerModulus,
      Map<BigInteger, String> enabledKeyOwners,
      List<String> violations) {
    if (!Set.of(policy.gameId()).equals(client.allowedGameIds())) {
      violations.add(prefix + "allowed-game-ids must be exactly [" + policy.gameId() + "] in uat");
    }
    if (!policy.allowedOperations().equals(client.allowedOperations())) {
      violations.add(prefix + "allowed-operations must be exactly the UAT allow-list in uat");
    }
    checkCap(
        client.configuredMaxWagerAmount(),
        prefix + "max-wager-amount",
        policy.maxWager(),
        globalWager,
        violations);
    checkCap(
        client.configuredMaxPayoutAmount(),
        prefix + "max-payout-amount",
        policy.maxPayout(),
        globalPayout,
        violations);
    requireClientRate(
        client.wagerRateLimitPerMinute(),
        prefix + "wager-rate-limit-per-minute",
        policy.maxRatePerMinute(),
        violations);
    requireClientRate(
        client.payoutRateLimitPerMinute(),
        prefix + "payout-rate-limit-per-minute",
        policy.maxRatePerMinute(),
        violations);
    requireClientRate(
        client.lookupRateLimitPerMinute(),
        prefix + "lookup-rate-limit-per-minute",
        policy.maxRatePerMinute(),
        violations);
    requireClientRate(
        client.refundRateLimitPerMinute(),
        prefix + "refund-rate-limit-per-minute",
        policy.maxRatePerMinute(),
        violations);
    checkClientKeys(serviceId, prefix, client, policy, playerModulus, enabledKeyOwners, violations);
  }

  private static void requireClientRate(
      @Nullable Integer value, String property, int max, List<String> violations) {
    if (value == null) {
      violations.add(property + " must be explicitly set in uat");
    } else if (value < 1 || value > max) {
      violations.add(property + " must be in [1, " + max + "] in uat");
    }
  }

  private static void checkClientKeys(
      String serviceId,
      String prefix,
      InternalSecurityProperties.ClientConfig client,
      ClientPolicy policy,
      @Nullable BigInteger playerModulus,
      Map<BigInteger, String> enabledKeyOwners,
      List<String> violations) {
    String keyProperty = prefix + "keys." + policy.kid();
    Map<String, String> keys = client.keys();
    for (String kid : keys.keySet()) {
      if (!policy.kid().equals(kid)) {
        violations.add(prefix + "keys must contain only the single UAT kid in uat");
      }
    }
    String pem = keys.get(policy.kid());
    if (pem == null || pem.isBlank()) {
      return;
    }
    try {
      RSAPublicKey publicKey = RsaPemParser.parseServicePublicKey(policy.kid(), pem);
      if (playerModulus != null && publicKey.getModulus().equals(playerModulus)) {
        violations.add(
            keyProperty + " must be distinct from casino.security.jwt.public-key-pem in uat");
      }
      String previousOwner = enabledKeyOwners.putIfAbsent(publicKey.getModulus(), serviceId);
      if (previousOwner != null) {
        violations.add(keyProperty + " must be distinct from other enabled client keys in uat");
      }
    } catch (IllegalStateException ex) {
      violations.add(keyProperty + " must be a valid RSA public key of at least 2048 bits in uat");
    }
  }

  private static @Nullable BigInteger playerPublicKeyModulus(
      Environment env, List<String> violations) {
    String playerPem = get(env, "casino.security.jwt.public-key-pem");
    if (playerPem == null || playerPem.isBlank()) {
      return null;
    }
    try {
      return RsaPemParser.parseServicePublicKey("player-jwt", playerPem).getModulus();
    } catch (IllegalStateException ex) {
      violations.add("casino.security.jwt.public-key-pem must be a valid RSA public key in uat");
      return null;
    }
  }

  private static void checkCap(
      @Nullable BigDecimal configured,
      String property,
      BigDecimal ceiling,
      @Nullable BigDecimal global,
      List<String> violations) {
    if (configured == null) {
      violations.add(property + " must be explicitly set in uat");
      return;
    }
    if (configured.compareTo(MIN_CAP) < 0) {
      violations.add(property + " must be >= 0.01 in uat");
    }
    if (configured.scale() > 2) {
      violations.add(property + " must have scale <= 2 in uat");
    }
    if (configured.compareTo(ceiling) > 0) {
      violations.add(property + " must be <= the UAT client ceiling in uat");
    }
    if (global != null && configured.compareTo(global) > 0) {
      violations.add(property + " must be <= the global casino.wallet ceiling in uat");
    }
  }

  private static @Nullable Boolean requireBoolean(
      Environment env, String key, List<String> violations) {
    try {
      BindResult<Boolean> bound = Binder.get(env).bind(key, Boolean.class);
      if (!bound.isBound()) {
        violations.add(key + " must be set in uat when internal services are enabled");
        return null;
      }
      return bound.get();
    } catch (BindException | IllegalArgumentException ex) {
      violations.add(key + " must be a boolean value");
      return null;
    }
  }

  private static void requireIntInRange(
      Environment env, String key, int min, int max, List<String> violations) {
    Integer value = bindInteger(env, key, violations);
    if (value != null && (value < min || value > max)) {
      violations.add(key + " must be in [" + min + ", " + max + "] in uat");
    }
  }

  private static @Nullable Integer bindInteger(
      Environment env, String key, List<String> violations) {
    try {
      BindResult<Integer> bound = Binder.get(env).bind(key, Integer.class);
      if (!bound.isBound()) {
        violations.add(key + " must be set in uat when internal services are enabled");
        return null;
      }
      return bound.get();
    } catch (BindException | IllegalArgumentException ex) {
      violations.add(key + " must be an integer value");
      return null;
    }
  }

  private static @Nullable Double bindDouble(Environment env, String key, List<String> violations) {
    try {
      BindResult<Double> bound = Binder.get(env).bind(key, Double.class);
      if (!bound.isBound()) {
        violations.add(key + " must be set in uat when internal services are enabled");
        return null;
      }
      return bound.get();
    } catch (BindException | IllegalArgumentException ex) {
      violations.add(key + " must be a decimal value");
      return null;
    }
  }

  private static @Nullable BigDecimal bindBigDecimal(
      Environment env, String key, List<String> violations) {
    try {
      BindResult<BigDecimal> bound = Binder.get(env).bind(key, BigDecimal.class);
      if (!bound.isBound()) {
        violations.add(key + " must be set in uat when internal services are enabled");
        return null;
      }
      return bound.get();
    } catch (BindException | IllegalArgumentException ex) {
      violations.add(key + " must be a decimal value");
      return null;
    }
  }

  private static void checkProfiles(Environment env, List<String> violations) {
    if (env.acceptsProfiles(Profiles.of("dev"))) {
      violations.add("uat cannot be combined with the dev profile");
    }
    if (env.acceptsProfiles(Profiles.of("preview"))
        || flag(env, "casino.preview.enabled", false, violations)) {
      violations.add("uat cannot be combined with the preview profile or casino.preview.enabled");
    }
  }

  private static void checkJwt(Environment env, List<String> violations) {
    if (flag(env, "casino.security.jwt.allow-ephemeral-keys", false, violations)) {
      violations.add("casino.security.jwt.allow-ephemeral-keys must be false in uat");
    }
    if (blank(get(env, "casino.security.jwt.private-key-pem"))
        || blank(get(env, "casino.security.jwt.public-key-pem"))) {
      violations.add("JWT private and public key PEM must both be supplied (no generated keys)");
    }
    String issuer = trimmed(get(env, "casino.security.jwt.issuer"));
    if (issuer.isEmpty() || JwtProperties.DEFAULT_ISSUER.equals(issuer)) {
      violations.add("casino.security.jwt.issuer must be a UAT-specific value, not the default");
    }
    String audience = trimmed(get(env, "casino.security.jwt.audience"));
    String internalAudience =
        trimmed(get(env, "casino.security.internal-services.audience", INTERNAL_AUDIENCE));
    if (audience.isEmpty()
        || JwtProperties.DEFAULT_AUDIENCE.equals(audience)
        || INTERNAL_AUDIENCE.equals(audience)
        || internalAudience.equals(audience)) {
      violations.add("casino.security.jwt.audience must be a UAT-specific value, not a default");
    }
  }

  private static void checkPepper(Environment env, List<String> violations) {
    if (flag(env, "casino.security.identity-hash.allow-dev-default", false, violations)) {
      violations.add("casino.security.identity-hash.allow-dev-default must be false in uat");
    }
    // Raw value, never trimmed: IdentityHashService uses the string verbatim as the HMAC key, so
    // a padded value would silently differ from the operator's intended secret.
    String pepper = get(env, "casino.security.identity-hash.pepper");
    if (pepper == null
        || pepper.isEmpty()
        || !pepper.equals(pepper.trim())
        || pepper.chars().anyMatch(Character::isWhitespace)
        || DEV_DEFAULT_PEPPER.equals(pepper)
        || decodedLength(pepper) < MIN_PEPPER_BYTES) {
      violations.add(
          "casino.security.identity-hash.pepper must be base64 without whitespace of at least "
              + MIN_PEPPER_BYTES
              + " random bytes and not the dev default");
    }
  }

  private static int decodedLength(String base64) {
    try {
      return Base64.getDecoder().decode(base64).length;
    } catch (IllegalArgumentException ex) {
      return 0;
    }
  }

  private static void checkCors(Environment env, List<String> violations) {
    if (flag(env, "casino.security.cors.allow-dev-default", false, violations)) {
      violations.add("casino.security.cors.allow-dev-default must be false in uat");
    }
    if (flag(env, "casino.security.cors.allow-loopback-http", false, violations)) {
      violations.add("casino.security.cors.allow-loopback-http must be false in uat");
    }
    List<String> origins =
        Binder.get(env)
            .bind("casino.security.cors.allowed-origins", Bindable.listOf(String.class))
            .orElseGet(List::of)
            .stream()
            .map(UatStartupValidator::trimmed)
            .filter(origin -> !origin.isEmpty())
            .toList();
    if (origins.isEmpty()) {
      violations.add("casino.security.cors.allowed-origins must list the UAT https origin");
    }
    for (String origin : origins) {
      if (!isSafeHttpsOrigin(origin)) {
        violations.add(
            "casino.security.cors.allowed-origins must be non-wildcard, non-loopback https only");
        break;
      }
    }
  }

  private static boolean isSafeHttpsOrigin(String origin) {
    if (origin.contains("*") || !origin.toLowerCase(Locale.ROOT).startsWith("https://")) {
      return false;
    }
    try {
      String host = URI.create(origin).getHost();
      return host != null && !isLoopback(host);
    } catch (IllegalArgumentException ex) {
      return false;
    }
  }

  private static void checkDatabase(Environment env, List<String> violations) {
    for (String key : UNSUPPORTED_DB_KEYS) {
      if (!blank(get(env, key))) {
        violations.add(key + " must not be set in uat (spring.datasource.url is the only source)");
      }
    }
    BindResult<Map<String, String>> dataSourceProps =
        Binder.get(env)
            .bind(
                "spring.datasource.hikari.data-source-properties",
                Bindable.mapOf(String.class, String.class));
    if (dataSourceProps.isBound() && !dataSourceProps.get().isEmpty()) {
      violations.add("spring.datasource.hikari.data-source-properties.* must not be set in uat");
    }
    String url = get(env, "spring.datasource.url");
    if (url == null || url.isBlank()) {
      violations.add("spring.datasource.url must be set");
      return;
    }
    if (!url.startsWith(DATASOURCE_PREFIX) || url.chars().anyMatch(Character::isWhitespace)) {
      violations.add("spring.datasource.url must be a jdbc:postgresql:// URL without whitespace");
      return;
    }
    String rest = url.substring(DATASOURCE_PREFIX.length());
    int query = rest.indexOf('?');
    String authorityAndPath = query < 0 ? rest : rest.substring(0, query);
    int slash = authorityAndPath.indexOf('/');
    String authority = slash < 0 ? authorityAndPath : authorityAndPath.substring(0, slash);
    if (!NEON_DIRECT_HOST.matcher(authority).matches()) {
      violations.add(
          "spring.datasource.url must name exactly one direct (non-pooler) ep-*.aws.neon.tech host,"
              + " without userinfo");
    }
    checkJdbcParams(query < 0 ? "" : rest.substring(query + 1), violations);
  }

  private static void checkJdbcParams(String params, List<String> violations) {
    Map<String, String> seen = new HashMap<>();
    boolean valid = true;
    if (!params.isEmpty()) {
      for (String pair : params.split("&", -1)) {
        int eq = pair.indexOf('=');
        String key = eq < 0 ? pair : pair.substring(0, eq);
        String value = eq < 0 ? "" : pair.substring(eq + 1);
        valid &= JDBC_PARAMS.contains(key) && !value.isEmpty() && seen.put(key, value) == null;
      }
    }
    if (!valid) {
      violations.add(
          "spring.datasource.url parameters must be unique, non-empty and limited to "
              + new TreeSet<>(JDBC_PARAMS));
    }
    if (seen.containsKey("sslfactory") && !SSL_FACTORIES.contains(seen.get("sslfactory"))) {
      violations.add("spring.datasource.url sslfactory must be the default JDK or LibPQ factory");
    }
    if (!"verify-full".equals(seen.get("sslmode"))) {
      violations.add("spring.datasource.url must set sslmode=verify-full exactly once");
    }
  }

  private static boolean isLoopback(String host) {
    String normalized = host.toLowerCase(Locale.ROOT);
    return LOOPBACK_HOSTS.contains(normalized) || normalized.startsWith("127.");
  }

  /** Binds like the application does (true/on/yes/1); an unbindable value is a violation. */
  private static boolean flag(
      Environment env, String key, boolean missingValue, List<String> violations) {
    try {
      BindResult<Boolean> bound = Binder.get(env).bind(key, Boolean.class);
      return bound.isBound() ? bound.get() : missingValue;
    } catch (BindException | IllegalArgumentException ex) {
      violations.add(key + " must be a boolean value");
      return missingValue;
    }
  }

  /** Reads a property; an unresolved placeholder (for example an unset DB_URL) reads as absent. */
  private static @Nullable String get(Environment env, String key) {
    return get(env, key, null);
  }

  private static @Nullable String get(Environment env, String key, @Nullable String fallback) {
    try {
      return fallback == null ? env.getProperty(key) : env.getProperty(key, fallback);
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }

  private static boolean blank(@Nullable String value) {
    return value == null || value.isBlank();
  }

  private static String trimmed(@Nullable String value) {
    return value == null ? "" : value.trim();
  }
}
