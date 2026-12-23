package com.gnovoab.virtualsports.football.sportsbook.config;

import com.gnovoab.virtualsports.football.sportsbook.walletclient.http.ServiceJwtMinter;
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
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/** Fail-closed startup guard for hosted uat (board #441 / #435 item 8); names properties only. */
public class FootballUatStartupValidator
    implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {
  private static final Pattern NEON =
      Pattern.compile(
          "ep-(?![a-z0-9-]*-pooler\\.)[a-z0-9-]+\\.(?:[a-z0-9-]+\\.){1,2}aws\\.neon\\.tech(?::[0-9]{1,5})?");
  private static final Pattern LOCK = Pattern.compile("SET lock_timeout = '[1-9][0-9]*ms'");
  private static final Set<String> SASL = Set.of("SCRAM-SHA-256,SCRAM-SHA-512".split(",", -1));
  private static final String[] LISTS =
      "football.errors.problem-type-base-uri,football.auth.jwks-uri,football.wallet.base-url,football.feed.snapshot-base-url;spring.datasource.username=football_sportsbook_app,spring.flyway.user=football_sportsbook_flyway,football.auth.issuer=casino-uat,football.auth.audience=casino-uat-api,football.wallet.game-id=virtual-football,football.feed.topic=vs.soccer.match-events.v1,football.feed.dlq-topic=vs.soccer.sportsbook.dlq.v1,spring.kafka.consumer.group-id=virtual-football-sportsbook-v1,spring.kafka.consumer.auto-offset-reset=earliest,management.endpoint.health.probes.enabled=true;spring.datasource.password,spring.flyway.password,football.wallet.service-jwt.kid;football.security.allow-insecure-http,springdoc.api-docs.enabled,springdoc.swagger-ui.enabled,spring.kafka.admin.auto-create,football.kafka.topics.auto-create,football.feed.snapshot-enabled,spring.kafka.consumer.enable-auto-commit;spring.datasource.hikari.jdbc-url,spring.flyway.url,spring.datasource.jndi-name,spring.datasource.type,spring.datasource.driver-class-name,spring.datasource.hikari.connection-test-query,spring.datasource.hikari.data-source-jndi,spring.datasource.hikari.username,spring.datasource.hikari.password,spring.datasource.hikari.driver-class-name,spring.datasource.hikari.data-source-class-name,spring.datasource.hikari.data-source-j-n-d-i"
          .split(";");

  @Override
  public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
    validate(event.getEnvironment());
  }

  public static void validate(Environment env) {
    if (!env.acceptsProfiles(Profiles.of("uat"))) {
      return;
    }
    List<String> v = new ArrayList<>();
    ok(v, "spring.profiles.active", !env.acceptsProfiles(Profiles.of("dev", "preview")));
    String exposure = "management.endpoints.web.exposure.include";
    one(env, v, exposure, "health");
    one(env, v, "football.wallet.allowed-game-ids", "virtual-football");
    String mapping = "management.endpoints.web.path-mapping";
    ok(v, mapping, trimmed(get(env, mapping)).isEmpty() && keys(env, mapping).isEmpty());
    ok(v, "spring.ssl.bundle", keys(env, "spring.ssl.bundle").isEmpty());
    String baseKey = "management.endpoints.web.base-path";
    ok(v, baseKey, trimmed(get(env, baseKey)).matches("(?i)(|/actuator)"));
    String accessKey = "management.endpoint.heapdump.access";
    ok(v, accessKey, trimmed(get(env, accessKey)).matches("(?i)(|none)"));
    String details = "management.endpoint.health.show-details";
    ok(v, details, "never".equalsIgnoreCase(trimmed(get(env, details))));
    List.of(LISTS[0].split(",", -1)).forEach(key -> ok(v, key, https(get(env, key))));
    String url = get(env, "spring.datasource.url");
    if (url == null || !present(url)) {
      v.add("spring.datasource.url must be set");
    } else {
      jdbc(url, v);
    }
    String dsProps = "spring.datasource.hikari.data-source-properties";
    var ds = Binder.get(env).bind(dsProps, Bindable.mapOf(String.class, String.class));
    ok(v, dsProps, ds.isBound() ? ds.get().isEmpty() : true);
    List.of(LISTS[4].split(",", -1)).forEach(key -> ok(v, key, trimmed(get(env, key)).isEmpty()));
    String initKey = "spring.datasource.hikari.connection-init-sql";
    ok(v, initKey, LOCK.matcher(trimmed(get(env, initKey))).matches());
    for (String pair : LISTS[1].split(",", -1)) {
      String[] kv = pair.split("=", 2);
      ok(v, kv[0], kv[1].equals(trimmed(get(env, kv[0]))));
    }
    List.of(LISTS[2].split(",", -1)).forEach(key -> ok(v, key, present(get(env, key))));
    String tokenKey = "football.feed.snapshot-bearer-token";
    ok(v, tokenKey, trimmed(get(env, tokenKey)).isEmpty());
    String jwtKey = "football.wallet.service-jwt.private-key";
    String jwt = trimmed(get(env, jwtKey));
    try {
      ok(v, jwtKey, !jwt.isEmpty() && ServiceJwtMinter.parsePrivateKey(jwt) != null);
    } catch (RuntimeException ex) {
      ok(v, jwtKey, false);
    }
    for (String key : LISTS[3].split(",", -1)) {
      ok(v, key + " must be false", Boolean.FALSE.equals(flag(env, key, v)));
    }
    if (Boolean.TRUE.equals(flag(env, "football.preview.enabled", v))) {
      v.add("football.preview.enabled must be false in uat");
    }
    kafka(env, v);
    long port = integer(env, "server.port", v);
    ok(v, "server.port", port >= 1 && port <= 65535);
    for (String operation : "wager,payout,refund,lookup".split(",", -1)) {
      String rateKey = "football.wallet.rate-limits." + operation + "-per-minute";
      long rate = integer(env, rateKey, v);
      ok(v, rateKey, rate >= 1 && rate <= 480);
    }
    if (!v.isEmpty()) {
      throw new IllegalStateException(
          "uat profile rejected (fail closed): " + String.join("; ", v));
    }
  }

  private static void jdbc(String url, List<String> v) {
    String urlKey = "spring.datasource.url";
    if (!url.startsWith("jdbc:postgresql://") || url.chars().anyMatch(Character::isWhitespace)) {
      v.add(urlKey + " is invalid in uat");
      return;
    }
    String rest = url.substring("jdbc:postgresql://".length());
    String[] parts = rest.split("\\?", 2);
    ok(v, urlKey, NEON.matcher(parts[0].split("/", 2)[0]).matches());
    Map<String, String> seen = new HashMap<>();
    boolean valid = true;
    if (parts.length > 1) {
      for (String pair : parts[1].split("&", -1)) {
        String[] kv = pair.split("=", 2);
        valid &=
            kv.length == 2
                && !kv[1].isEmpty()
                && kv[0].matches(
                    "sslmode|sslfactory|sslrootcert|connectTimeout|socketTimeout|tcpKeepAlive|ApplicationName|channelBinding")
                && seen.put(kv[0], kv[1]) == null;
      }
    }
    ok(v, urlKey, valid);
    boolean sslFactory =
        !seen.containsKey("sslfactory")
            || "org.postgresql.ssl.DefaultJavaSSLFactory".equals(seen.get("sslfactory"))
            || "org.postgresql.ssl.LibPQFactory".equals(seen.get("sslfactory"));
    ok(v, urlKey, sslFactory);
    ok(v, urlKey, "verify-full".equals(seen.get("sslmode")));
  }

  private static void kafka(Environment env, List<String> v) {
    var bootstraps =
        Binder.get(env)
            .bindOrCreate("spring.kafka.bootstrap-servers", Bindable.listOf(String.class));
    ok(
        v,
        "spring.kafka.bootstrap-servers",
        !bootstraps.isEmpty() && bootstraps.stream().allMatch(s -> broker(s.trim())));
    keys(env, "spring.kafka").stream()
        .filter(key -> kafkaBad(env, key))
        .forEach(key -> v.add(key.replace('-', '.') + " is invalid in uat"));
    try {
      var k = Binder.get(env).bindOrCreate("spring.kafka", KafkaProperties.class);
      boolean maps =
          kafkaMap(k, new HashMap<>(k.getProperties()))
              && kafkaMap(k, k.buildAdminProperties())
              && kafkaMap(k, k.buildProducerProperties())
              && kafkaMap(k, k.buildConsumerProperties())
              && kafkaMap(k, k.buildStreamsProperties());
      ok(v, "spring.kafka.effective", maps);
    } catch (RuntimeException ex) {
      ok(v, "spring.kafka.effective", false);
    }
    String protocolKey = "spring.kafka.properties.security.protocol";
    String protocol = trimmed(get(env, protocolKey));
    ok(v, protocolKey, "SASL_SSL".equals(protocol) || "SSL".equals(protocol));
    if (protocol.startsWith("SASL")) {
      String mechKey = "spring.kafka.properties.sasl.mechanism";
      ok(v, mechKey, SASL.contains(trimmed(get(env, mechKey))));
      String jaasKey = "spring.kafka.properties.sasl.jaas.config";
      ok(v, jaasKey, present(get(env, jaasKey)));
    }
  }

  private static void ok(List<String> v, String key, boolean condition) {
    v.addAll(condition ? List.of() : List.of(key + " is invalid in uat"));
  }

  private static boolean kafkaBad(Environment env, String key) {
    if (!key.matches("[a-z0-9.-]+")
        || key.contains("..")
        || !key.startsWith("spring.kafka.")
        || key.matches(".*(?:bootstrapservers|groupid|autooffsetreset|enableautocommit).*")
        || (key.contains("-")
            && !key.matches(
                "spring\\.kafka\\.(?:bootstrap-servers|admin\\.auto-create|producer\\.(?:key|value)-serializer|consumer\\.(?:(?:key|value)-deserializer|group-id|auto-offset-reset|enable-auto-commit))"))) {
      return true;
    }
    String rest = key.substring("spring.kafka.".length());
    String raw = rest.replaceFirst("^(admin|producer|consumer|streams)\\..*", "$1.");
    String client = raw.equals(rest) ? "" : raw;
    if (rest.matches("(?:admin\\.|producer\\.|consumer\\.|streams\\.)?(?:ssl|security|jaas)\\..*")
        || (!client.isEmpty() && rest.startsWith(client + "bootstrap"))) {
      return true;
    }
    String p = rest.replaceFirst("^(?:(?:admin|producer|consumer|streams)\\.)?properties\\.", "");
    return p.matches(
            "bootstrap\\.servers|(?:security|sasl|ssl)\\..*|enable\\.auto\\.commit|group\\.id|auto\\.offset\\.reset")
        && !(client.isEmpty()
            && (List.of("security.protocol", "sasl.mechanism", "sasl.jaas.config").contains(p)
                || (p.equals("ssl.endpoint.identification.algorithm")
                    && "https".equals(trimmed(get(env, key))))));
  }

  private static boolean kafkaMap(KafkaProperties kp, Map<String, Object> m) {
    Object p = m.get("security.protocol");
    return ("SSL".equals(p)
            || ("SASL_SSL".equals(p)
                && SASL.contains(m.get("sasl.mechanism"))
                && m.get("sasl.jaas.config") instanceof String jaas
                && !jaas.isBlank()))
        && (!m.containsKey("bootstrap.servers")
            || m.get("bootstrap.servers").equals(kp.getBootstrapServers()))
        && !m.containsKey("properties")
        && (!m.containsKey("group.id")
            || "virtual-football-sportsbook-v1".equals(m.get("group.id")))
        && "false".equalsIgnoreCase(String.valueOf(m.getOrDefault("enable.auto.commit", false)))
        && "earliest".equals(String.valueOf(m.getOrDefault("auto.offset.reset", "earliest")))
        && !present(kp.getSsl().getBundle())
        && !present(kp.getAdmin().getSsl().getBundle())
        && !present(kp.getProducer().getSsl().getBundle())
        && !present(kp.getConsumer().getSsl().getBundle())
        && !present(kp.getStreams().getSsl().getBundle())
        && !kp.getJaas().isEnabled()
        && m.keySet().stream()
            .filter(k -> k.matches("(?:security|sasl|ssl)\\..*"))
            .allMatch(k ->
                java.util.Objects.equals(m.get(k), kp.getProperties().get(k))
                    && (k.matches("security\\.protocol|sasl\\.(?:mechanism|jaas\\.config)")
                        || ("ssl.endpoint.identification.algorithm".equals(k)
                            && "https".equals(m.get(k)))));
  }

  private static List<String> keys(Environment env, String root) {
    List<String> keys = new ArrayList<>();
    var rootName = ConfigurationPropertyName.of(root);
    String dotted = root.replace('-', '.');
    String envRoot = root.replace("-", "").replace('.', '_').toUpperCase(Locale.ROOT);
    if (env instanceof ConfigurableEnvironment ce) {
      for (var source : ce.getPropertySources()) {
        if (source instanceof EnumerablePropertySource<?> enumerable) {
          boolean envSource = source instanceof SystemEnvironmentPropertySource;
          for (String name : enumerable.getPropertyNames()) {
            for (char sep : envSource ? new char[] {'_', '.'} : new char[] {'.'}) {
              var adapted = ConfigurationPropertyName.adapt(name, sep);
              String canon = adapted.toString();
              if (rootName.isAncestorOf(adapted)
                  || (!(envSource ? canon.equals(root) || name.equals(envRoot) : name.equals(root))
                      && (rootName.equals(adapted) || canon.startsWith(dotted)))) {
                keys.add(envSource ? canon : name);
              }
            }
          }
        }
      }
    }
    return keys;
  }

  private static void one(Environment env, List<String> v, String key, String expected) {
    try {
      var s = Binder.get(env).bind(key, Bindable.setOf(String.class)).orElseGet(Set::of);
      boolean valid = s.size() == 1 && expected.equalsIgnoreCase(trimmed(s.iterator().next()));
      ok(v, key, valid && keys(env, key).isEmpty());
    } catch (RuntimeException ex) {
      v.add(key + " is invalid in uat");
    }
  }

  private static boolean broker(String server) {
    int colon = server.lastIndexOf(':');
    String host = colon > 0 ? server.substring(0, colon).toLowerCase(Locale.ROOT) : "";
    String port = colon > 0 ? server.substring(colon + 1) : "";
    if (host.isEmpty() || host.contains("${") || port.isEmpty() || !port.matches("[0-9]{1,5}")) {
      return false;
    }
    int parsed = Integer.parseInt(port);
    return parsed >= 1 && parsed <= 65535 && host.matches(".*[.:].*") && !loopback(host);
  }

  private static boolean https(@Nullable String value) {
    if (value == null || value.isBlank() || value.contains("*") || !value.equals(value.trim())) {
      return false;
    }
    try {
      java.net.URI uri = java.net.URI.create(value);
      return "https".equalsIgnoreCase(uri.getScheme())
          && uri.getHost() != null
          && !loopback(uri.getHost())
          && uri.getUserInfo() == null;
    } catch (IllegalArgumentException ex) {
      return false;
    }
  }

  private static boolean loopback(String host) {
    String h = host.toLowerCase(Locale.ROOT).replaceAll("^\\[|\\]$", "").replaceAll("\\.+$", "");
    Long addr = h.contains(":") ? null : ipv4(h);
    return List.of("localhost", "localhost.localdomain").contains(h)
        || h.matches(".*\\.localhost(\\.localdomain)?")
        || (h.contains(":") && ipv6Loopback(h))
        || (addr != null && ((addr >>> 24) == 127 || addr == 0));
  }

  private static @Nullable Long ipv4(String h) {
    String[] p = h.split("\\.", -1);
    if (!h.matches("[0-9a-fx.]+") || p.length > 4) {
      return null;
    }
    long addr = 0;
    try {
      for (int i = 0; i < p.length; i++) {
        String s = p[i];
        if (s.matches("0[0-9].*")) {
          return 127L << 24;
        }
        int radix = s.startsWith("0x") ? 16 : s.length() > 1 && s.startsWith("0") ? 8 : 10;
        s = s.substring(radix == 16 ? 2 : radix == 8 ? 1 : 0);
        long value = Long.parseLong(s, radix);
        if (value > (i == p.length - 1 ? (1L << (8 * (5 - p.length))) - 1 : 255)) {
          return null;
        }
        addr |= i == p.length - 1 ? value : value << (8 * (3 - i));
      }
      return addr;
    } catch (NumberFormatException ex) {
      return null;
    }
  }

  private static boolean ipv6Loopback(String h) {
    if (!h.matches("[0-9a-f:.]+")
        || h.contains(":::")
        || h.matches("[0:]+")
        || h.matches("(?=[0-9a-f:]*:)(?:0{1,4}:){0,7}:{0,2}(?:0{1,4}:){0,6}0{0,3}1")) {
      return true;
    }
    int last = h.lastIndexOf(':');
    if (h.indexOf('.', last) > 0) {
      Long v4 = ipv4(h.substring(last + 1));
      String prefix = h.substring(0, last).replace(":", "").replace("0", "");
      return v4 == null
          || ((prefix.isEmpty() || prefix.equals("ffff"))
              && ((v4 >>> 24) == 127 || v4 == 0 || (prefix.isEmpty() && v4 == 1)));
    }
    return h.matches(
        "(?:0{1,4}:)*:{0,2}(?:0{1,4}:)*ffff:(?:7f[0-9a-f]{2}:[0-9a-f]{1,4}|0{1,4}:0{1,4})");
  }

  private static @Nullable Boolean flag(Environment env, String key, List<String> v) {
    try {
      String raw = get(env, key);
      if (raw != null && !present(raw)) {
        throw new IllegalArgumentException();
      }
      BindResult<Boolean> bound = Binder.get(env).bind(key, Boolean.class);
      return bound.isBound() ? bound.get() : null;
    } catch (BindException | IllegalArgumentException ex) {
      v.add(key + " must be a boolean value");
      return null;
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
      return Binder.get(env).bind(key, String.class).orElse(null);
    } catch (BindException | IllegalArgumentException ex) {
      return "${invalid}";
    }
  }

  private static boolean present(@Nullable String v) {
    return v != null && !v.isBlank() && !v.contains("${");
  }

  private static String trimmed(@Nullable String value) {
    return value == null ? "" : value.trim();
  }
}
