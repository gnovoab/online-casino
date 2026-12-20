package com.gnovoab.casino.shared.security;

import java.net.URI;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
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
  private static final String BASE_ISSUER = "https://casino.gnovoab.com";
  private static final String BASE_AUDIENCE = "casino-api";
  private static final String INTERNAL_AUDIENCE = "casino-wallet-internal";
  private static final String DATASOURCE_PREFIX = "jdbc:postgresql://";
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
    if (flag(env, "casino.security.internal-services.enabled", true)) {
      violations.add("casino.security.internal-services.enabled must be false in uat");
    }
    if (!violations.isEmpty()) {
      throw new IllegalStateException(
          "uat profile rejected (fail closed): " + String.join("; ", violations));
    }
  }

  private static void checkProfiles(Environment env, List<String> violations) {
    if (env.acceptsProfiles(Profiles.of("dev"))) {
      violations.add("uat cannot be combined with the dev profile");
    }
    if (env.acceptsProfiles(Profiles.of("preview")) || flag(env, "casino.preview.enabled", false)) {
      violations.add("uat cannot be combined with the preview profile or casino.preview.enabled");
    }
  }

  private static void checkJwt(Environment env, List<String> violations) {
    if (flag(env, "casino.security.jwt.allow-ephemeral-keys", false)) {
      violations.add("casino.security.jwt.allow-ephemeral-keys must be false in uat");
    }
    if (blank(env.getProperty("casino.security.jwt.private-key-pem"))
        || blank(env.getProperty("casino.security.jwt.public-key-pem"))) {
      violations.add("JWT private and public key PEM must both be supplied (no generated keys)");
    }
    String issuer = trimmed(env.getProperty("casino.security.jwt.issuer"));
    if (issuer.isEmpty() || BASE_ISSUER.equals(issuer)) {
      violations.add("casino.security.jwt.issuer must be a UAT-specific value, not the default");
    }
    String audience = trimmed(env.getProperty("casino.security.jwt.audience"));
    if (audience.isEmpty()
        || BASE_AUDIENCE.equals(audience)
        || INTERNAL_AUDIENCE.equals(audience)) {
      violations.add("casino.security.jwt.audience must be a UAT-specific value, not a default");
    }
  }

  private static void checkPepper(Environment env, List<String> violations) {
    if (flag(env, "casino.security.identity-hash.allow-dev-default", false)) {
      violations.add("casino.security.identity-hash.allow-dev-default must be false in uat");
    }
    String pepper = trimmed(env.getProperty("casino.security.identity-hash.pepper"));
    if (pepper.isEmpty()
        || DEV_DEFAULT_PEPPER.equals(pepper)
        || decodedLength(pepper) < MIN_PEPPER_BYTES) {
      violations.add(
          "casino.security.identity-hash.pepper must be base64 of at least "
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
    if (flag(env, "casino.security.cors.allow-dev-default", false)) {
      violations.add("casino.security.cors.allow-dev-default must be false in uat");
    }
    if (flag(env, "casino.security.cors.allow-loopback-http", false)) {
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
    String url = trimmed(env.getProperty("spring.datasource.url"));
    if (!url.startsWith(DATASOURCE_PREFIX)) {
      violations.add("spring.datasource.url must be a jdbc:postgresql:// URL");
      return;
    }
    String rest = url.substring(DATASOURCE_PREFIX.length());
    int query = rest.indexOf('?');
    String authorityAndPath = query < 0 ? rest : rest.substring(0, query);
    String params = query < 0 ? "" : rest.substring(query + 1);
    int slash = authorityAndPath.indexOf('/');
    String authority = slash < 0 ? authorityAndPath : authorityAndPath.substring(0, slash);
    if (authority.isEmpty() || authority.contains(",") || isLoopback(hostOf(authority))) {
      violations.add("spring.datasource.url must name one non-loopback host");
    }
    if (!List.of(params.split("&")).contains("sslmode=verify-full")) {
      violations.add("spring.datasource.url must set sslmode=verify-full");
    }
  }

  private static String hostOf(String authority) {
    int at = authority.lastIndexOf('@');
    String hostPort = at < 0 ? authority : authority.substring(at + 1);
    if (hostPort.startsWith("[")) {
      int close = hostPort.indexOf(']');
      return close < 0 ? hostPort : hostPort.substring(0, close + 1);
    }
    int colon = hostPort.indexOf(':');
    return colon < 0 ? hostPort : hostPort.substring(0, colon);
  }

  private static boolean isLoopback(String host) {
    String normalized = host.toLowerCase(Locale.ROOT);
    return LOOPBACK_HOSTS.contains(normalized) || normalized.startsWith("127.");
  }

  private static boolean flag(Environment env, String key, boolean missingValue) {
    return Boolean.parseBoolean(env.getProperty(key, Boolean.toString(missingValue)).trim());
  }

  private static boolean blank(@Nullable String value) {
    return value == null || value.isBlank();
  }

  private static String trimmed(@Nullable String value) {
    return value == null ? "" : value.trim();
  }
}
