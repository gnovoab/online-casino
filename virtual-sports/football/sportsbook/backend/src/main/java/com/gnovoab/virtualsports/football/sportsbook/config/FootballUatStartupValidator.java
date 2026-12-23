package com.gnovoab.virtualsports.football.sportsbook.config;

import com.gnovoab.virtualsports.football.sportsbook.walletclient.http.ServiceJwtMinter;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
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
    for (String key :
        List.of(
            "football.errors.problem-type-base-uri",
            "football.auth.jwks-uri",
            "football.wallet.base-url",
            "football.feed.snapshot-base-url")) {
      if (!https(get(env, key))) {
        v.add(key + " must be an https URL in uat");
      }
    }
    String url = get(env, "spring.datasource.url");
    if (url == null || url.isBlank()) {
      v.add("spring.datasource.url must be set");
    } else {
      jdbc(url, v);
    }
    BindResult<Map<String, String>> ds =
        Binder.get(env)
            .bind(
                "spring.datasource.hikari.data-source-properties",
                Bindable.mapOf(String.class, String.class));
    if (ds.isBound() && !ds.get().isEmpty()) {
      v.add("spring.datasource.hikari.data-source-properties must not be set in uat");
    }
    for (String key : List.of("spring.datasource.hikari.jdbc-url", "spring.flyway.url")) {
      if (!blank(get(env, key))) {
        v.add(key + " must not be set in uat (spring.datasource.url is the only source)");
      }
    }
    if (!LOCK.matcher(trimmed(get(env, "spring.datasource.hikari.connection-init-sql")))
        .matches()) {
      v.add(
          "spring.datasource.hikari.connection-init-sql must keep a positive lock_timeout in uat");
    }
    for (Map.Entry<String, String> e :
        Map.of(
                "spring.datasource.username", "football_sportsbook_app",
                "spring.flyway.user", "football_sportsbook_flyway",
                "football.auth.issuer", "casino-uat",
                "football.auth.audience", "casino-uat-api",
                "football.wallet.game-id", "virtual-football",
                "football.wallet.allowed-game-ids", "virtual-football",
                "football.feed.topic", "vs.soccer.match-events.v1",
                "football.feed.dlq-topic", "vs.soccer.sportsbook.dlq.v1")
            .entrySet()) {
      if (!e.getValue().equals(trimmed(get(env, e.getKey())))) {
        v.add(e.getKey() + " must be set to the UAT value in uat");
      }
    }
    for (String key :
        List.of(
            "spring.datasource.password",
            "spring.flyway.password",
            "football.wallet.service-jwt.kid")) {
      if (blank(get(env, key))) {
        v.add(key + " must be set in uat");
      }
    }
    if (!blank(get(env, "football.feed.snapshot-bearer-token"))) {
      v.add("football.feed.snapshot-bearer-token must be empty in uat");
    }
    String key = trimmed(get(env, "football.wallet.service-jwt.private-key"));
    if (key.isEmpty()) {
      v.add("football.wallet.service-jwt.private-key must be configured in uat");
    } else {
      try {
        ServiceJwtMinter.parsePrivateKey(key);
      } catch (RuntimeException ex) {
        v.add(
            "football.wallet.service-jwt.private-key must be a valid >=2048-bit RSA PKCS#8 key in uat");
      }
    }
    for (String key2 :
        List.of(
            "football.security.allow-insecure-http",
            "springdoc.api-docs.enabled",
            "springdoc.swagger-ui.enabled",
            "football.preview.enabled",
            "spring.kafka.admin.auto-create",
            "football.kafka.topics.auto-create",
            "football.feed.snapshot-enabled")) {
      if (flag(env, key2, v)) {
        v.add(key2 + " must be false in uat");
      }
    }
    if (!flag(env, "management.endpoint.health.probes.enabled", v)) {
      v.add("management.endpoint.health.probes.enabled must be true in uat");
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
    for (String operation : List.of("wager", "payout", "refund", "lookup")) {
      String rateKey = "football.wallet.rate-limits." + operation + "-per-minute";
      long rate = integer(env, rateKey, v);
      if (rate < 1 || rate > 480) {
        v.add(rateKey + " must be within 1..480 in uat");
      }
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
    for (String type : List.of("admin", "producer", "consumer")) {
      for (String prop : List.of("security.protocol", "sasl.mechanism", "sasl.jaas.config")) {
        String key = "spring.kafka." + type + ".properties." + prop;
        if (!blank(get(env, key))) {
          v.add(key + " must not override shared Kafka security in uat");
        }
      }
    }
    if (!"virtual-football-sportsbook-v1"
        .equals(trimmed(get(env, "spring.kafka.consumer.group-id")))) {
      v.add("spring.kafka.consumer.group-id must be virtual-football-sportsbook-v1 in uat");
    }
    if (!"earliest".equals(trimmed(get(env, "spring.kafka.consumer.auto-offset-reset")))) {
      v.add("spring.kafka.consumer.auto-offset-reset must be earliest in uat");
    }
    if (flag(env, "spring.kafka.consumer.enable-auto-commit", v)) {
      v.add("spring.kafka.consumer.enable-auto-commit must be false in uat");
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
    String h = host.toLowerCase(Locale.ROOT).replaceAll("^\\[|\\]$", "");
    h = h.endsWith(".") ? h.substring(0, h.length() - 1) : h;
    if (h.equals("localhost") || h.startsWith("127.") || h.equals("0.0.0.0")) {
      return true;
    }
    if (!h.contains(":") && !h.matches("[0-9.]+")) {
      return false;
    }
    try {
      InetAddress address = InetAddress.getByName(h);
      return address.isLoopbackAddress() || address.isAnyLocalAddress();
    } catch (UnknownHostException ex) {
      return true;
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
