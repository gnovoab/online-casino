package com.gnovoab.virtualsports.football.engine.config;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.BindResult;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/** Fail-closed startup guard for hosted uat (board #441 / #435 item 8); names properties only. */
public class FootballUatStartupValidator
    implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

  private static final Pattern NEON =
      Pattern.compile(
          "ep-(?![a-z0-9-]*-pooler\\.)[a-z0-9-]+\\.(?:[a-z0-9-]+\\.){1,2}aws\\.neon\\.tech(?::[0-9]{1,5})?");
  private static final Pattern LOCK = Pattern.compile("SET lock_timeout = '[1-9][0-9]*ms'");
  private static final Pattern CSV = Pattern.compile(",");
  private static final Set<String> JDBC =
      Set.of(
          "sslmode,sslfactory,sslrootcert,connectTimeout,socketTimeout,tcpKeepAlive,ApplicationName,channelBinding"
              .split(","));
  private static final Set<String> SSL =
      Set.of("org.postgresql.ssl.DefaultJavaSSLFactory,org.postgresql.ssl.LibPQFactory".split(","));
  private static final Set<String> LOCAL =
      Set.of("localhost,127.0.0.1,::1,[::1],0.0.0.0,[::]".split(","));
  private static final Set<String> SASL = Set.of("SCRAM-SHA-256,SCRAM-SHA-512".split(","));

  @Override
  public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
    validate(event.getEnvironment());
  }

  public static void validate(Environment env) {
    if (!env.acceptsProfiles(Profiles.of("uat"))) {
      return;
    }
    List<String> v = new ArrayList<>();
    if (env.acceptsProfiles(Profiles.of("dev"))) {
      v.add("uat cannot be combined with the dev profile");
    }
    if (env.acceptsProfiles(Profiles.of("preview"))) {
      v.add("uat cannot be combined with the preview profile");
    }
    if (!"health"
        .equalsIgnoreCase(trimmed(get(env, "management.endpoints.web.exposure.include")))) {
      v.add("management.endpoints.web.exposure.include must be health only in uat");
    }
    if (!"never".equalsIgnoreCase(trimmed(get(env, "management.endpoint.health.show-details")))) {
      v.add("management.endpoint.health.show-details must be never in uat");
    }
    String components = get(env, "management.endpoint.health.show-components");
    if (components != null && !"never".equalsIgnoreCase(trimmed(components))) {
      v.add("management.endpoint.health.show-components must be never in uat");
    }
    for (Map.Entry<String, String> e :
        Binder.get(env)
            .bind("management.endpoint.health.group", Bindable.mapOf(String.class, String.class))
            .orElseGet(Map::of)
            .entrySet()) {
      if ((e.getKey().endsWith(".show-details") || e.getKey().endsWith(".show-components"))
          && !"never".equalsIgnoreCase(trimmed(e.getValue()))) {
        v.add("management.endpoint.health.group." + e.getKey() + " must be never in uat");
      }
    }
    if (!https(get(env, "football.errors.problem-type-base-uri"))) {
      v.add("football.errors.problem-type-base-uri must be an https URL in uat");
    }
    String url = get(env, "spring.datasource.url");
    if (url == null || url.isBlank()) {
      v.add("spring.datasource.url must be set");
    } else {
      jdbc(url, v);
    }
    if (!map(env, "spring.datasource.hikari.data-source-properties", v).isEmpty()) {
      v.add("spring.datasource.hikari.data-source-properties must not be set in uat");
    }
    for (String key :
        List.of(
            "spring.datasource.hikari.jdbc-url",
            "spring.flyway.url",
            "spring.datasource.hikari.username",
            "spring.datasource.hikari.password",
            "spring.datasource.hikari.driver-class-name",
            "spring.datasource.hikari.data-source-class-name",
            "spring.datasource.hikari.data-source-j-n-d-i")) {
      if (!blank(get(env, key))) {
        v.add(key + " must not be set in uat (spring.datasource.url is the only source)");
      }
    }
    if (!LOCK.matcher(trimmed(get(env, "spring.datasource.hikari.connection-init-sql")))
        .matches()) {
      v.add(
          "spring.datasource.hikari.connection-init-sql must keep a positive lock_timeout in uat");
    }
    if (!"football_engine_app".equals(trimmed(get(env, "spring.datasource.username")))) {
      v.add("spring.datasource.username must be the Engine UAT runtime role");
    }
    if (!"football_engine_flyway".equals(trimmed(get(env, "spring.flyway.user")))) {
      v.add("spring.flyway.user must be the Engine UAT Flyway role");
    }
    for (String key : List.of("spring.datasource.password", "spring.flyway.password")) {
      if (blank(get(env, key))) {
        v.add(key + " must be set in uat");
      }
    }
    for (String key :
        List.of(
            "football.security.allow-insecure-http",
            "springdoc.api-docs.enabled",
            "springdoc.swagger-ui.enabled",
            "football.preview.enabled",
            "spring.kafka.admin.auto-create",
            "football.kafka.topics.auto-create",
            "engine.snapshot.enabled")) {
      if (flag(env, key, v)) {
        v.add(key + " must be false in uat");
      }
    }
    for (String key :
        List.of(
            "management.endpoint.health.probes.enabled",
            "engine.scheduler.enabled",
            "engine.relay.enabled")) {
      if (!flag(env, key, v)) {
        v.add(key + " must be true in uat");
      }
    }
    kafka(env, v);
    try {
      int port = Integer.parseInt(trimmed(get(env, "server.port")));
      if (port < 1 || port > 65535) {
        v.add("server.port must be a valid TCP port in uat");
      }
    } catch (NumberFormatException ex) {
      v.add("server.port must be a valid TCP port in uat");
    }
    String replica = trimmed(get(env, "engine.scheduler.replica-id"));
    if (replica.isEmpty() || "engine-local".equals(replica)) {
      v.add("engine.scheduler.replica-id must be a non-local UAT value");
    }
    long duration = integer(env, "engine.scheduler.match-duration-minutes", v);
    if (duration < 1 || duration > 15) {
      v.add("engine.scheduler.match-duration-minutes must be within 1..15 in uat");
    }
    long lead = integer(env, "engine.scheduler.fixture-lead-minutes", v);
    if (lead < 1 || lead > duration) {
      v.add(
          "engine.scheduler.fixture-lead-minutes must be within 1..match-duration-minutes in uat");
    }
    for (String key :
        List.of(
            "engine.scheduler.lease-ttl-seconds",
            "engine.scheduler.odds-refresh-seconds",
            "engine.scheduler.odds-validity-seconds",
            "engine.scheduler.claim-batch-size")) {
      if (integer(env, key, v) < 1) {
        v.add(key + " must be positive in uat");
      }
    }
    if (!"vs.soccer.match-events.v1".equals(KafkaTopicConfig.MATCH_EVENTS_TOPIC)
        || !"vs.soccer.control.v1".equals(KafkaTopicConfig.CONTROL_TOPIC)) {
      v.add("engine Kafka topic names must match ADR-FB-04 in uat");
    }
    if (!v.isEmpty()) {
      throw new IllegalStateException(
          "uat profile rejected (fail closed): " + String.join("; ", v));
    }
  }

  private static void jdbc(String url, List<String> v) {
    if (!url.startsWith("jdbc:postgresql://") || url.chars().anyMatch(Character::isWhitespace)) {
      v.add("spring.datasource.url must be a jdbc:postgresql:// URL without whitespace");
      return;
    }
    String rest = url.substring("jdbc:postgresql://".length());
    int q = rest.indexOf('?');
    String target = q < 0 ? rest : rest.substring(0, q);
    if (!NEON.matcher(target.split("/", 2)[0]).matches()) {
      v.add(
          "spring.datasource.url must name one direct (non-pooler) ep-*.aws.neon.tech host without userinfo");
    }
    Map<String, String> seen = new HashMap<>();
    boolean ok = true;
    if (q >= 0) {
      for (String pair : rest.substring(q + 1).split("&", -1)) {
        String[] kv = pair.split("=", 2);
        ok &=
            kv.length == 2
                && !kv[1].isEmpty()
                && JDBC.contains(kv[0])
                && seen.put(kv[0], kv[1]) == null;
      }
    }
    if (!ok) {
      v.add("spring.datasource.url parameters must be unique, non-empty and allowlisted");
    }
    if (seen.containsKey("sslfactory") && !SSL.contains(seen.get("sslfactory"))) {
      v.add("spring.datasource.url sslfactory must be the default JDK or LibPQ factory");
    }
    if (!"verify-full".equals(seen.get("sslmode"))) {
      v.add("spring.datasource.url must set sslmode=verify-full exactly once");
    }
  }

  private static void kafka(Environment env, List<String> v) {
    String bootstrap = trimmed(get(env, "spring.kafka.bootstrap-servers"));
    if (bootstrap.isEmpty()) {
      v.add("spring.kafka.bootstrap-servers must be set in uat");
    } else {
      for (String server : CSV.split(bootstrap, -1)) {
        if (!broker(server.trim())) {
          v.add("spring.kafka.bootstrap-servers must list non-local host:port brokers in uat");
          break;
        }
      }
    }
    for (Map.Entry<String, String> e : map(env, "spring.kafka.properties", v).entrySet()) {
      if (e.getKey().startsWith("ssl.")
          && !(e.getKey().equals("ssl.endpoint.identification.algorithm")
              && "https".equals(trimmed(e.getValue())))) {
        v.add("spring.kafka.properties must only allow https TLS endpoint identification in uat");
      }
    }
    for (String type : List.of("admin", "producer", "consumer")) {
      String prefix = "spring.kafka." + type + ".properties";
      for (String key : map(env, prefix, v).keySet()) {
        if (key.startsWith("security.") || key.startsWith("sasl.") || key.startsWith("ssl.")) {
          v.add(prefix + " must not override shared Kafka security or TLS in uat");
        }
      }
    }
    String protocol = trimmed(get(env, "spring.kafka.properties.security.protocol"));
    if (!"SASL_SSL".equals(protocol) && !"SSL".equals(protocol)) {
      v.add("spring.kafka.properties.security.protocol must be SASL_SSL or SSL in uat");
    }
    if (protocol.startsWith("SASL")) {
      if (!SASL.contains(trimmed(get(env, "spring.kafka.properties.sasl.mechanism")))) {
        v.add(
            "spring.kafka.properties.sasl.mechanism must be SCRAM-SHA-256 or SCRAM-SHA-512 in uat");
      }
      if (blank(get(env, "spring.kafka.properties.sasl.jaas.config"))) {
        v.add("spring.kafka.properties.sasl.jaas.config must be set in uat");
      }
    }
  }

  private static boolean broker(String server) {
    int colon = server.lastIndexOf(':');
    if (colon <= 0 || colon == server.length() - 1) {
      return false;
    }
    String host = server.substring(0, colon).toLowerCase(Locale.ROOT);
    String port = server.substring(colon + 1);
    if (!port.matches("[0-9]{1,5}")) {
      return false;
    }
    int parsed = Integer.parseInt(port);
    return parsed >= 1 && parsed <= 65535 && host.contains(".") && !loopback(host);
  }

  private static boolean https(@Nullable String value) {
    if (value == null || value.isBlank() || value.contains("*") || !value.equals(value.trim())) {
      return false;
    }
    try {
      URI uri = URI.create(value);
      return "https".equalsIgnoreCase(uri.getScheme())
          && uri.getHost() != null
          && !loopback(uri.getHost())
          && uri.getUserInfo() == null;
    } catch (IllegalArgumentException ex) {
      return false;
    }
  }

  private static boolean loopback(String host) {
    String normalized = host.toLowerCase(Locale.ROOT);
    return LOCAL.contains(normalized) || normalized.startsWith("127.");
  }

  private static Map<String, String> map(Environment env, String key, List<String> v) {
    try {
      return Binder.get(env)
          .bind(key, Bindable.mapOf(String.class, String.class))
          .orElseGet(Map::of);
    } catch (RuntimeException ex) {
      v.add(key + " must be a property map");
      return Map.of();
    }
  }

  private static boolean flag(Environment env, String key, List<String> v) {
    try {
      BindResult<Boolean> bound = Binder.get(env).bind(key, Boolean.class);
      return bound.isBound() && bound.get();
    } catch (BindException | IllegalArgumentException ex) {
      v.add(key + " must be a boolean value");
      return false;
    }
  }

  private static long integer(Environment env, String key, List<String> v) {
    try {
      BindResult<Long> bound = Binder.get(env).bind(key, Long.class);
      return bound.isBound() ? bound.get() : 0;
    } catch (BindException | IllegalArgumentException ex) {
      v.add(key + " must be an integer value");
      return 0;
    }
  }

  private static @Nullable String get(Environment env, String key) {
    try {
      return env.getProperty(key);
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
