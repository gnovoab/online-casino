package com.gnovoab.casino.slot.config;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Fail-closed startup guard for the hosted {@code uat} profile (ADR-008 section 12,
 * ai-task-board#451). Registered in {@code spring.factories}, so it runs before any bean exists.
 * Violation messages name properties only, never values.
 */
public class SlotUatStartupValidator
    implements ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {

  private static final String BACKEND_URL = "https://casino-uat-backend.onrender.com";
  private static final String DB_ROLE = "slot_engine_app";
  private static final String DB_PREFIX = "jdbc:postgresql://";

  /** Direct (non-pooler) Neon endpoint and the Slots database; the same shape casino accepts. */
  private static final Pattern DB_TARGET =
      Pattern.compile(
          "ep-(?![a-z0-9-]*-pooler\\.)[a-z0-9-]+\\.(?:[a-z0-9-]+\\.){1,2}aws\\.neon\\.tech"
              + "(?::[0-9]{1,5})?/slot_engine");

  private static final Set<String> JDBC_PARAMS =
      Set.of(
          "sslmode",
          "sslfactory",
          "connectTimeout",
          "socketTimeout",
          "tcpKeepAlive",
          "ApplicationName",
          "channelBinding");

  /**
   * Settings that must be absent or blank. The PEMs stay refused while the wallet is locked off.
   */
  private static final Set<String> FORBIDDEN_KEYS =
      Set.of(
          "spring.datasource.jndi-name",
          "spring.datasource.hikari.jdbc-url",
          "spring.datasource.hikari.username",
          "spring.datasource.hikari.password",
          "spring.datasource.hikari.data-source-class-name",
          "slot.wallet.signing-private-key-pem",
          "slot.wallet.signing-public-key-pem");

  /** Nothing at or below these may be set. */
  private static final List<String> FORBIDDEN_MAPS =
      List.of(
          "spring.datasource.hikari.data-source-properties", "management.endpoint.health.group");

  /** Optional settings: when set, only this value is allowed. */
  private static final Map<String, String> ALLOWED_IF_SET =
      Map.ofEntries(
          Map.entry("management.endpoint.health.show-components", "never"),
          Map.entry("spring.main.lazy-initialization", "false"),
          Map.entry("spring.datasource.type", "com.zaxxer.hikari.HikariDataSource"));

  /** The profile's own init SQL, with a positive lock timeout. */
  private static final Pattern INIT_SQL = Pattern.compile("SET lock_timeout = '[1-9][0-9]{0,8}ms'");

  /** Effective settings that must have exactly this value. */
  private static final Map<String, String> PINNED =
      Map.ofEntries(
          Map.entry("slot.auth.issuer", "casino-uat"),
          Map.entry("slot.auth.audience", "casino-uat-api"),
          Map.entry("slot.auth.jwks-url", BACKEND_URL + "/.well-known/jwks.json"),
          // Owner condition: wallet and sweeper stay off until the controls are built and reviewed.
          Map.entry("slot.wallet.enabled", "false"),
          Map.entry("slot.sweeper.enabled", "false"),
          Map.entry("slot.wallet.base-url", BACKEND_URL),
          Map.entry("slot.wallet.issuer", "slot-engine"),
          Map.entry("slot.wallet.audience", "casino-wallet-internal"),
          Map.entry("slot.wallet.signing-key-id", "slot-engine-2026-01"),
          Map.entry("slot.wallet.jwt-ttl-seconds", "60"),
          Map.entry("spring.datasource.username", DB_ROLE),
          Map.entry("spring.flyway.user", DB_ROLE),
          Map.entry("spring.datasource.hikari.maximum-pool-size", "5"),
          Map.entry("spring.jpa.hibernate.ddl-auto", "validate"),
          Map.entry("spring.flyway.enabled", "true"),
          Map.entry("management.endpoint.health.show-details", "never"),
          Map.entry("springdoc.api-docs.enabled", "false"),
          Map.entry("springdoc.swagger-ui.enabled", "false"));

  @Override
  public int getOrder() {
    return Ordered.LOWEST_PRECEDENCE;
  }

  @Override
  public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
    validate(event.getEnvironment());
  }

  /** Throws {@link IllegalStateException} listing every violated rule when uat is active. */
  static void validate(Environment env) {
    if (!env.acceptsProfiles(Profiles.of("uat"))) {
      return;
    }
    List<String> violations = new ArrayList<>();
    if (env.acceptsProfiles(Profiles.of("dev | test"))) {
      violations.add("uat cannot be combined with the dev or test profile");
    }
    for (Map.Entry<String, String> pin : PINNED.entrySet()) {
      if (!pin.getValue().equals(get(env, pin.getKey()))) {
        violations.add(pin.getKey() + " is missing or is not the required uat value");
      }
    }
    checkSettings(env, violations);
    checkDatabase(env, violations);
    if (!violations.isEmpty()) {
      throw new IllegalStateException(
          "uat profile rejected (fail closed): "
              + String.join("; ", violations.stream().sorted().toList()));
    }
  }

  private static void checkSettings(Environment env, List<String> violations) {
    for (String key : FORBIDDEN_KEYS) {
      if (!blank(get(env, key))) {
        violations.add(key + " must not be set in uat");
      }
    }
    for (String key : FORBIDDEN_MAPS) {
      if (isSet(env, key)) {
        violations.add(key + ".* must not be set in uat");
      }
    }
    for (Map.Entry<String, String> only : ALLOWED_IF_SET.entrySet()) {
      String value = get(env, only.getKey());
      if (value != null && !only.getValue().equals(value)) {
        violations.add(only.getKey() + " is not an allowed uat value");
      }
    }
    if (!exposesOnlyHealth(env)) {
      violations.add("management.endpoints.web.exposure.include must be exactly health");
    }
    if (generatesSchema(env)) {
      violations.add("spring.jpa.properties must not set hbm2ddl or schema generation in uat");
    }
    String initSql = get(env, "spring.datasource.hikari.connection-init-sql");
    if (initSql == null || !INIT_SQL.matcher(initSql).matches()) {
      violations.add(
          "spring.datasource.hikari.connection-init-sql must be the profile's lock_timeout"
              + " statement with a positive SLOT_LOCK_TIMEOUT_MS");
    }
  }

  /** Bound as a list, like the application binds it, so indexed overrides are seen. */
  private static boolean exposesOnlyHealth(Environment env) {
    try {
      List<String> include =
          Binder.get(env)
              .bind("management.endpoints.web.exposure.include", Bindable.listOf(String.class))
              .orElseGet(List::of);
      return include.equals(List.of("health"));
    } catch (BindException ex) {
      return false;
    }
  }

  private static boolean generatesSchema(Environment env) {
    try {
      return Binder.get(env)
          .bind("spring.jpa.properties", Bindable.mapOf(String.class, String.class))
          .orElseGet(Map::of)
          .keySet()
          .stream()
          .anyMatch(
              key ->
                  key.startsWith("hibernate.hbm2ddl.")
                      || key.startsWith("jakarta.persistence.schema-generation."));
    } catch (BindException ex) {
      return true;
    }
  }

  /** True when anything is set at or below the key, or it cannot be read. */
  private static boolean isSet(Environment env, String key) {
    try {
      return Binder.get(env).bind(key, Bindable.mapOf(String.class, Object.class)).isBound();
    } catch (BindException ex) {
      return true;
    }
  }

  private static void checkDatabase(Environment env, List<String> violations) {
    String password = get(env, "spring.datasource.password");
    if (password == null
        || password.isBlank()
        || password.endsWith("_dev")
        || !password.equals(get(env, "spring.flyway.password"))) {
      violations.add(
          "spring.datasource.password and spring.flyway.password must be the same non-default"
              + " secret (one database role)");
    }
    String url = get(env, "spring.datasource.url");
    if (url == null
        || !url.startsWith(DB_PREFIX)
        || url.chars().anyMatch(Character::isWhitespace)) {
      violations.add("spring.datasource.url must be a jdbc:postgresql:// URL without whitespace");
      return;
    }
    int query = url.indexOf('?');
    String target = url.substring(DB_PREFIX.length(), query < 0 ? url.length() : query);
    if (!DB_TARGET.matcher(target).matches()) {
      violations.add(
          "spring.datasource.url must name one direct ep-*.aws.neon.tech host, without userinfo,"
              + " and the slot_engine database");
    }
    checkJdbcParams(query < 0 ? "" : url.substring(query + 1), violations);
  }

  private static void checkJdbcParams(String params, List<String> violations) {
    Map<String, String> seen = new HashMap<>();
    boolean valid = true;
    for (String pair : params.split("&", -1)) {
      int eq = pair.indexOf('=');
      String key = eq < 0 ? pair : pair.substring(0, eq);
      String value = eq < 0 ? "" : pair.substring(eq + 1);
      valid &= JDBC_PARAMS.contains(key) && !value.isEmpty() && seen.put(key, value) == null;
    }
    if (!valid) {
      violations.add("spring.datasource.url has a missing, repeated or unsupported parameter");
    }
    if (!"verify-full".equals(seen.get("sslmode"))
        || !"org.postgresql.ssl.DefaultJavaSSLFactory".equals(seen.get("sslfactory"))) {
      violations.add(
          "spring.datasource.url must set sslmode=verify-full and"
              + " sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory");
    }
  }

  /**
   * Binds like the application does, so environment overrides are seen. A missing, unbindable or
   * unresolved-placeholder value reads as absent.
   */
  private static @Nullable String get(Environment env, String key) {
    try {
      String value = Binder.get(env).bind(key, String.class).orElse(null);
      return value == null || value.contains("${") ? null : value;
    } catch (BindException | IllegalArgumentException ex) {
      return null;
    }
  }

  private static boolean blank(@Nullable String value) {
    return value == null || value.isBlank();
  }
}
