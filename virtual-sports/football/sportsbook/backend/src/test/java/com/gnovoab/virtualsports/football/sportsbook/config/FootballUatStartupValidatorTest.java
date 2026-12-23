package com.gnovoab.virtualsports.football.sportsbook.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.support.TestKeys;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.bootstrap.DefaultBootstrapContext;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.env.MockPropertySource;

@DisplayName("Sportsbook UAT startup guard (board #441 / #435)")
class FootballUatStartupValidatorTest {

  private static final String NEON = "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech";
  private static final String DB =
      NEON
          + "/football_sportsbook?sslmode=verify-full"
          + "&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory";
  private static final String ERRORS = "https://uat.example.test/errors";
  private static final String KEY =
      Base64.getEncoder().encodeToString(TestKeys.rsa().getPrivate().getEncoded());

  private static MockEnvironment valid() {
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles("uat");
    env.setProperty("server.port", "8082");
    env.setProperty("management.endpoints.web.exposure.include", "health");
    env.setProperty("management.endpoint.health.show-details", "never");
    env.setProperty("management.endpoint.health.probes.enabled", "true");
    env.setProperty("football.security.allow-insecure-http", "false");
    env.setProperty("springdoc.api-docs.enabled", "false");
    env.setProperty("springdoc.swagger-ui.enabled", "false");
    env.setProperty("spring.kafka.admin.auto-create", "false");
    env.setProperty("football.kafka.topics.auto-create", "false");
    env.setProperty("football.feed.snapshot-enabled", "false");
    env.setProperty("spring.datasource.url", DB);
    env.setProperty("spring.datasource.username", "football_sportsbook_app");
    env.setProperty("spring.datasource.password", "db-password");
    env.setProperty("spring.flyway.user", "football_sportsbook_flyway");
    env.setProperty("spring.flyway.password", "flyway-password");
    env.setProperty("spring.datasource.hikari.connection-init-sql", "SET lock_timeout = '5000ms'");
    env.setProperty("spring.kafka.bootstrap-servers", "seed-uat.redpanda.com:9092");
    env.setProperty("spring.kafka.consumer.group-id", "virtual-football-sportsbook-v1");
    env.setProperty("spring.kafka.consumer.auto-offset-reset", "earliest");
    env.setProperty("spring.kafka.consumer.enable-auto-commit", "false");
    env.setProperty("spring.kafka.properties.security.protocol", "SASL_SSL");
    env.setProperty("spring.kafka.properties.sasl.mechanism", "SCRAM-SHA-256");
    env.setProperty("spring.kafka.properties.sasl.jaas.config", "jaas-config");
    env.setProperty("football.errors.problem-type-base-uri", ERRORS);
    env.setProperty("football.auth.jwks-uri", "https://casino.example.test/.well-known/jwks.json");
    env.setProperty("football.auth.issuer", "casino-uat");
    env.setProperty("football.auth.audience", "casino-uat-api");
    env.setProperty("football.wallet.base-url", "https://casino.example.test");
    env.setProperty("football.wallet.game-id", "virtual-football");
    env.setProperty("football.wallet.allowed-game-ids", "virtual-football");
    for (String op : new String[] {"wager", "payout", "refund", "lookup"}) {
      env.setProperty("football.wallet.rate-limits." + op + "-per-minute", "480");
    }
    env.setProperty("football.wallet.service-jwt.kid", "virtual-football-2026-01");
    env.setProperty("football.wallet.service-jwt.private-key", KEY);
    env.setProperty("football.feed.topic", "vs.soccer.match-events.v1");
    env.setProperty("football.feed.dlq-topic", "vs.soccer.sportsbook.dlq.v1");
    env.setProperty("football.feed.snapshot-base-url", "https://engine.example.test");
    return env;
  }

  private static void rejected(Consumer<MockEnvironment> mutation, String fragment) {
    MockEnvironment env = valid();
    mutation.accept(env);
    assertThatThrownBy(() -> FootballUatStartupValidator.validate(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed): ")
        .hasMessageContaining(fragment);
  }

  private static void rejected(String key, String value, String fragment) {
    rejected(e -> e.setProperty(key, value), fragment);
  }

  private static MockEnvironment without(String key) {
    MockEnvironment env = valid();
    MockPropertySource source =
        (MockPropertySource)
            Objects.requireNonNull(
                env.getPropertySources()
                    .get(MockPropertySource.MOCK_PROPERTIES_PROPERTY_SOURCE_NAME));
    source.getSource().remove(key);
    return env;
  }

  @Test
  @DisplayName("a fully valid uat configuration starts")
  void validConfigurationAccepted() {
    assertThatCode(() -> FootballUatStartupValidator.validate(valid())).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("non-uat environments are ignored")
  void nonUatIgnored() {
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles("dev");
    env.setProperty("football.wallet.base-url", "http://localhost:8080");
    assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("listener validates the prepared environment")
  void listenerValidatesEnvironment() {
    MockEnvironment bad = valid();
    bad.setProperty("football.auth.audience", "casino-api");
    ApplicationEnvironmentPreparedEvent event =
        new ApplicationEnvironmentPreparedEvent(
            new DefaultBootstrapContext(), new SpringApplication(), new String[0], bad);
    assertThatThrownBy(() -> new FootballUatStartupValidator().onApplicationEvent(event))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("football.auth.audience");
  }

  @Test
  @DisplayName("every violation is reported together and secrets/values never appear")
  void reportsAllViolationsWithoutValues() {
    MockEnvironment env = valid();
    env.setProperty("football.wallet.service-jwt.private-key", "not-a-valid-key-secret");
    env.setProperty("spring.datasource.password", "super-secret-password");
    env.setProperty("football.auth.audience", "casino-api");
    assertThatThrownBy(() -> FootballUatStartupValidator.validate(env))
        .hasMessageContaining("football.wallet.service-jwt.private-key")
        .hasMessageContaining("football.auth.audience")
        .hasMessageNotContaining("not-a-valid-key-secret")
        .hasMessageNotContaining("super-secret-password")
        .hasMessageNotContaining("casino-api");
  }

  @Test
  @DisplayName("uat combined with dev or preview is rejected")
  void profilesRejected() {
    rejected(e -> e.setActiveProfiles("uat", "dev"), "spring.profiles.active");
    rejected(e -> e.setActiveProfiles("uat", "preview"), "spring.profiles.active");
    rejected("football.preview.enabled", "true", "football.preview.enabled");
  }

  @Test
  @DisplayName("management exposure must be health only and health details never")
  void managementPostureEnforced() {
    rejected("management.endpoints.web.exposure.include", "health,prometheus", "exposure.include");
    rejected("management.endpoints.web.exposure.include", "*", "exposure.include");
    rejected("management.endpoints.web.exposure.include", "", "exposure.include");
    rejected("management.endpoint.health.show-details", "always", "show-details");
    rejected("management.endpoint.health.show-details", "", "show-details");
    rejected("management.endpoint.health.probes.enabled", "false", "probes.enabled");
    rejected(e -> e.setProperty("management.endpoint.health.probes.enabled", ""), "probes.enabled");
    MockEnvironment env = valid();
    env.setProperty("management.endpoints.web.exposure.include", " HEALTH ");
    env.setProperty("management.endpoint.health.show-details", "NEVER");
    assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("unsafe switches are rejected when truthy and boolean binding is strict")
  void unsafeSwitchesRejected() {
    for (String key :
        new String[] {
          "football.security.allow-insecure-http",
          "springdoc.api-docs.enabled",
          "springdoc.swagger-ui.enabled",
          "spring.kafka.admin.auto-create",
          "football.kafka.topics.auto-create",
          "football.feed.snapshot-enabled"
        }) {
      rejected(key, "true", key);
    }
    for (String truthy : new String[] {"true", "TRUE", "1", "yes", "on"}) {
      rejected("football.security.allow-insecure-http", truthy, "allow-insecure-http");
    }
    for (String falsy : new String[] {"false", "0", "no", "off"}) {
      MockEnvironment env = valid();
      env.setProperty("football.security.allow-insecure-http", falsy);
      assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
    }
    rejected("springdoc.api-docs.enabled", "maybe", "must be a boolean value");
  }

  @Test
  @DisplayName("server.port must be a valid TCP port and missing server.port is rejected")
  void serverPortValidated() {
    rejected("server.port", "0", "server.port");
    rejected("server.port", "65536", "server.port");
    rejected("server.port", "abc", "server.port");
    rejected("server.port", " ", "server.port");
    assertThatThrownBy(() -> FootballUatStartupValidator.validate(without("server.port")))
        .hasMessageContaining("server.port");
  }

  @Test
  @DisplayName("missing, blank or unresolved datasource URL is reported as must be set")
  void datasourceUrlMissing() {
    assertThatThrownBy(() -> FootballUatStartupValidator.validate(without("spring.datasource.url")))
        .hasMessageContaining("spring.datasource.url must be set");
    rejected("spring.datasource.url", "   ", "spring.datasource.url must be set");
    rejected("spring.datasource.url", "${DB_URL}", "spring.datasource.url must be set");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "mysql://ep-uat-1.eu-west-2.aws.neon.tech/football_sportsbook?sslmode=verify-full",
        "jdbc:postgresql://localhost:5432/football_sportsbook?sslmode=verify-full",
        "jdbc:postgresql://ep-uat-1-pooler.eu-west-2.aws.neon.tech/football_sportsbook?sslmode=verify-full",
        "jdbc:postgresql://user:pw@ep-uat-1.eu-west-2.aws.neon.tech/football_sportsbook?sslmode=verify-full",
        "jdbc:postgresql:///football_sportsbook?sslmode=verify-full",
        "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech/football_sportsbook?sslmode=verify-full "
      })
  @DisplayName("bad datasource URL hosts, schemes or whitespace are rejected")
  void datasourceUrlRejected(String url) {
    rejected("spring.datasource.url", url, "spring.datasource.url");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "?sslmode=disable",
        "?sslmode=verify-full&sslmode=verify-full",
        "?sslmode=verify-full&foo=bar",
        "?sslmode=verify-full&connectTimeout=",
        "?sslmode=verify-full&connectTimeout",
        "?sslmode=verify-full&",
        "?sslmode=verify-full&&connectTimeout=10",
        "?sslmode=verify-full&sslfactory=com.evil.Factory",
        "?sslmode=verify-full&sslfactory=",
        "?SSLMODE=verify-full"
      })
  @DisplayName("datasource URL parameters must be unique, allowlisted and verify-full")
  void datasourceParamsRejected(String query) {
    rejected(
        "spring.datasource.url", NEON + "/football_sportsbook" + query, "spring.datasource.url");
  }

  @Test
  @DisplayName("direct Neon URLs with allowlisted parameters are accepted")
  void datasourceUrlAcceptedVariants() {
    for (String url :
        new String[] {
          NEON + "/football_sportsbook?sslmode=verify-full",
          NEON
              + "/football_sportsbook?sslmode=verify-full&sslfactory=org.postgresql.ssl.LibPQFactory",
          NEON + ":5432/football_sportsbook?sslmode=verify-full&connectTimeout=10"
        }) {
      MockEnvironment env = valid();
      env.setProperty("spring.datasource.url", url);
      assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"spring.datasource.hikari.jdbc-url", "spring.flyway.url"})
  @DisplayName("alternate datasource URL overrides are rejected")
  void datasourceOverridesRejected(String key) {
    rejected(key, "jdbc:postgresql://evil.example/football_sportsbook", key);
    MockEnvironment env = valid();
    env.setProperty(key, "");
    assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("Hikari data-source-properties map is rejected when non-empty")
  void dataSourcePropertiesRejected() {
    rejected(
        "spring.datasource.hikari.data-source-properties.sslmode",
        "disable",
        "data-source-properties");
  }

  @Test
  @DisplayName("connection-init-sql must keep a positive lock_timeout")
  void connectionInitSqlValidated() {
    rejected(
        "spring.datasource.hikari.connection-init-sql",
        "SET lock_timeout = '0ms'",
        "connection-init-sql");
    rejected("spring.datasource.hikari.connection-init-sql", "SELECT 1", "connection-init-sql");
    rejected("spring.datasource.hikari.connection-init-sql", "", "connection-init-sql");
  }

  @Test
  @DisplayName("runtime and Flyway roles and passwords are validated")
  void databaseRolesAndPasswordsValidated() {
    rejected("spring.datasource.username", "football_engine_app", "spring.datasource.username");
    rejected("spring.flyway.user", "football_engine_flyway", "spring.flyway.user");
    rejected("spring.datasource.password", " ", "spring.datasource.password");
    rejected("spring.flyway.password", "", "spring.flyway.password");
    assertThatThrownBy(
            () -> FootballUatStartupValidator.validate(without("spring.datasource.password")))
        .hasMessageContaining("spring.datasource.password");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "localhost:9092",
        "localhost.:9092",
        "localhost..:9092",
        "uat.localhost:9092",
        "127.0.0.1:9092",
        "[::ffff:127.0.0.1]:9092",
        "[::ffff:0.0.0.0]:9092",
        "[::0.0.0.1]:9092",
        "[0:0:0:0:0:0:0.0.0.1]:9092",
        "foo.localhost:9092",
        "localhost.localdomain:9092",
        "0x7f.0.0.1:9092",
        "0177.0.0.1:9092",
        "0127.0.0.1:9092",
        "00127.0.0.1:9092",
        "0127.1:9092",
        "127.1:9092",
        "0.0.0.0:9092",
        "[::ffff:0127.0.0.1]:9092",
        "broker:9092",
        "broker.example:",
        "broker.example:0",
        "broker.example:65536",
        "broker.example:abc",
        "broker.example:123456",
        ":9092",
        "broker.example:9092,"
      })
  @DisplayName("Kafka bootstrap servers must be non-local host:port entries")
  void kafkaBootstrapRejected(String bootstrap) {
    rejected("spring.kafka.bootstrap-servers", bootstrap, "bootstrap-servers");
  }

  @Test
  @DisplayName("Kafka bootstrap accepts one or more external brokers")
  void kafkaBootstrapAccepted() {
    MockEnvironment env = valid();
    env.setProperty(
        "spring.kafka.bootstrap-servers",
        "seed-1.uat.redpanda.com:9092,seed-2.uat.redpanda.com:9093");
    assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("external IPv4 and IPv6 bootstrap and error URI are accepted")
  void externalIpv4Ipv6Accepted() {
    for (String host :
        new String[] {
          "198.51.100.10", "203.0.113.7", "[2001:db8::10]", "[2001:db8:0:0:0:0:0:10]"
        }) {
      MockEnvironment env = valid();
      env.setProperty("spring.kafka.bootstrap-servers", host + ":9092");
      env.setProperty("football.errors.problem-type-base-uri", "https://" + host + "/errors");
      env.setProperty("football.feed.snapshot-base-url", "https://" + host + "/snapshot");
      assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
    }
  }

  @Test
  @DisplayName("Kafka protocol must be SASL_SSL or SSL and SCRAM mechanism with jaas")
  void kafkaSecurityValidated() {
    rejected("spring.kafka.properties.security.protocol", "PLAINTEXT", "security.protocol");
    rejected("spring.kafka.properties.security.protocol", "", "security.protocol");
    rejected("spring.kafka.properties.sasl.mechanism", "PLAIN", "sasl.mechanism");
    rejected("spring.kafka.properties.sasl.mechanism", "SCRAM-SHA-1", "sasl.mechanism");
    rejected("spring.kafka.properties.sasl.mechanism", "", "sasl.mechanism");
    rejected("spring.kafka.properties.sasl.jaas.config", "   ", "sasl.jaas.config");
    MockEnvironment validScram512 = valid();
    validScram512.setProperty("spring.kafka.properties.sasl.mechanism", "SCRAM-SHA-512");
    assertThatCode(() -> FootballUatStartupValidator.validate(validScram512))
        .doesNotThrowAnyException();
    MockEnvironment ssl = valid();
    ssl.setProperty("spring.kafka.properties.security.protocol", "SSL");
    ssl.setProperty("spring.kafka.properties.sasl.mechanism", "");
    ssl.setProperty("spring.kafka.properties.sasl.jaas.config", "");
    assertThatCode(() -> FootballUatStartupValidator.validate(ssl)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("Kafka consumer group, offset reset and auto-commit posture are enforced")
  void kafkaConsumerPostureValidated() {
    rejected("spring.kafka.consumer.group-id", "other-group", "spring.kafka.consumer.group-id");
    rejected("spring.kafka.consumer.group-id", "", "spring.kafka.consumer.group-id");
    rejected(
        "spring.kafka.consumer.auto-offset-reset",
        "latest",
        "spring.kafka.consumer.auto-offset-reset");
    rejected(
        "spring.kafka.consumer.auto-offset-reset", "", "spring.kafka.consumer.auto-offset-reset");
    rejected(
        "spring.kafka.consumer.enable-auto-commit", "true", "enable-auto-commit must be false");
    rejected("spring.kafka.consumer.enable-auto-commit", "1", "enable-auto-commit must be false");
    rejected("spring.kafka.consumer.enable-auto-commit", "maybe", "must be a boolean value");
    assertThatThrownBy(
            () -> FootballUatStartupValidator.validate(without("spring.kafka.consumer.group-id")))
        .hasMessageContaining("spring.kafka.consumer.group-id");
    MockEnvironment explicit = valid();
    explicit.setProperty("spring.kafka.consumer.enable-auto-commit", "false");
    explicit.setProperty("spring.kafka.consumer.group-id", "virtual-football-sportsbook-v1");
    explicit.setProperty("spring.kafka.consumer.auto-offset-reset", "earliest");
    assertThatCode(() -> FootballUatStartupValidator.validate(explicit)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("per-client Kafka security overrides are rejected in uat")
  void kafkaPerClientOverridesRejected() {
    for (String type : new String[] {"admin", "producer", "consumer"}) {
      for (String prop : new String[] {"security.protocol", "sasl.mechanism", "sasl.jaas.config"}) {
        String key = "spring.kafka." + type + ".properties." + prop;
        rejected(key, "override", key);
      }
    }
  }

  @Test
  @DisplayName("dedicated Kafka trees and relaxed env overrides are rejected")
  void kafkaDedicatedTreesAndRelaxedEnvRejected() {
    MockEnvironment env = valid();
    env.getPropertySources()
        .addFirst(
            new SystemEnvironmentPropertySource(
                "testSystemEnvironment",
                Map.<String, Object>ofEntries(
                    Map.entry("SPRING_KAFKA_SECURITY_PROTOCOL", "PLAINTEXT"),
                    Map.entry("SPRING_KAFKA_SSL_TRUST_STORE_LOCATION", "/tmp/truststore.jks"),
                    Map.entry("SPRING_KAFKA_JAAS_ENABLED", "true"),
                    Map.entry("SPRING_KAFKA_PRODUCER_SECURITY_PROTOCOL", "PLAINTEXT"),
                    Map.entry("SPRING_KAFKA_PRODUCER_SSL_TRUST_STORE_LOCATION", "/tmp/foreign.jks"),
                    Map.entry("SPRING_KAFKA_CONSUMER_SSL_TRUST_STORE_LOCATION", "/tmp/foreign.jks"),
                    Map.entry("SPRING_KAFKA_ADMIN_BOOTSTRAP_SERVERS", "localhost:9092"),
                    Map.entry("SPRING_KAFKA_PROPERTIES_BOOTSTRAP_SERVERS", "localhost:9092"),
                    Map.entry(
                        "SPRING_KAFKA_PRODUCER_PROPERTIES_BOOTSTRAP_SERVERS", "localhost:9092"))));
    assertThatThrownBy(() -> FootballUatStartupValidator.validate(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("spring.kafka.security")
        .hasMessageContaining("spring.kafka.ssl")
        .hasMessageContaining("spring.kafka.jaas")
        .hasMessageContaining("spring.kafka.producer.security")
        .hasMessageContaining("spring.kafka.producer.ssl")
        .hasMessageContaining("spring.kafka.consumer.ssl")
        .hasMessageContaining("spring.kafka.admin.bootstrap")
        .hasMessageContaining("spring.kafka.properties.bootstrap.servers")
        .hasMessageContaining("spring.kafka.producer.properties.bootstrap.servers")
        .hasMessageNotContaining("PLAINTEXT")
        .hasMessageNotContaining("localhost")
        .hasMessageNotContaining("/tmp/");
  }

  @Test
  @DisplayName("bracket-indexed Kafka map keys and indexed bootstrap overrides are rejected")
  void kafkaBracketAndIndexedOverridesRejected() {
    for (String key :
        new String[] {
          "spring.kafka.properties.[security.protocol]",
          "spring.kafka.properties[bootstrap.servers]",
          "spring.kafka[properties][security.protocol]",
          "spring[kafka].properties.security.protocol",
          "spring.\"kafka\".properties.security.protocol",
          "\"spring\".kafka.properties.security.protocol",
          "[spring].kafka.properties.security.protocol",
          "spring.kafka[consumer][properties][enable.auto.commit]",
          "spring.kafka.\"consumer\".properties.enable.auto.commit",
          "spring.kafka.consumer[\"properties\"][\"enable.auto.commit\"]",
          "spring.kafka.consumer.properties[security.protocol]",
          "spring.kafka.consumer.properties.[ssl.endpoint.identification.algorithm]",
          "spring.kafka.producer.properties.[bootstrap.servers]",
          "spring.kafka.producer.properties[ssl.truststore.location]",
          "spring.kafka.streams.properties.[security.protocol]",
          "spring.kafka.admin.bootstrap-servers[0]",
          "spring.kafka.consumer.bootstrap-servers[0]",
          "spring.kafka.producer.bootstrap-servers[0]",
          "spring.kafka.bootstrap-servers[0]"
        }) {
      rejected(key, "value", key.replace('-', '.'));
    }
    MockEnvironment env = valid();
    env.getPropertySources()
        .addFirst(
            new MockPropertySource("spring.application.json")
                .withProperty("spring.kafka.properties.[security.protocol]", "PLAINTEXT"));
    assertThatThrownBy(() -> FootballUatStartupValidator.validate(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("spring.kafka.properties.[security.protocol]")
        .hasMessageNotContaining("PLAINTEXT");
  }

  @Test
  @DisplayName("dash-omitted env bootstrap overrides are rejected")
  void kafkaDashOmittedEnvBootstrapRejected() {
    for (String envKey :
        new String[] {
          "SPRING_KAFKA_PRODUCER_BOOTSTRAPSERVERS",
          "SPRING_KAFKA_ADMIN_BOOTSTRAPSERVERS",
          "SPRING_KAFKA_CONSUMER_BOOTSTRAPSERVERS",
          "SPRING_KAFKA_STREAMS_BOOTSTRAPSERVERS"
        }) {
      MockEnvironment env = valid();
      env.getPropertySources()
          .addFirst(
              new SystemEnvironmentPropertySource(
                  "testSystemEnvironment", Map.<String, Object>of(envKey, "localhost:9092")));
      assertThatThrownBy(() -> FootballUatStartupValidator.validate(env))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageNotContaining("localhost");
    }
  }

  @Test
  @DisplayName("consumer properties map cannot override guarded consumer invariants")
  void consumerPropertiesMapOverridesRejected() {
    for (String prop : new String[] {"enable.auto.commit", "group.id", "auto.offset.reset"}) {
      rejected(
          "spring.kafka.consumer.properties." + prop,
          "override",
          "spring.kafka.consumer.properties." + prop);
      rejected("spring.kafka.properties." + prop, "override", "spring.kafka.properties." + prop);
    }
  }

  @Test
  @DisplayName("env-relaxed consumer map overrides are rejected")
  void envRelaxedConsumerMapOverridesRejected() {
    for (String prop : new String[] {"enable.auto.commit", "group.id", "auto.offset.reset"}) {
      String envKey =
          "SPRING_KAFKA_CONSUMER_PROPERTIES_"
              .concat(prop.replace('.', '_').toUpperCase(Locale.ROOT));
      MockEnvironment env = valid();
      env.getPropertySources()
          .addFirst(
              new SystemEnvironmentPropertySource(
                  "testSystemEnvironment", Map.<String, Object>of(envKey, "override")));
      assertThatThrownBy(() -> FootballUatStartupValidator.validate(env))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("spring.kafka.consumer.properties." + prop)
          .hasMessageNotContaining("override");
    }
  }

  @Test
  @DisplayName(
      "effective bound Kafka maps reject unsafe protocol, bootstrap, SSL and consumer values")
  void effectiveKafkaMapsValidated() {
    rejected("spring.kafka.consumer.group-id", "other-group", "spring.kafka.effective");
    rejected("spring.kafka.consumer.auto-offset-reset", "latest", "spring.kafka.effective");
    rejected("spring.kafka.consumer.enable-auto-commit", "true", "spring.kafka.effective");
    rejected("spring.kafka.properties.security.protocol", "PLAINTEXT", "spring.kafka.effective");
    rejected(
        "spring.kafka.properties.ssl.truststore.location",
        "/tmp/foreign.jks",
        "spring.kafka.effective");
    rejected(
        "spring.kafka.admin.properties.bootstrap.servers",
        "localhost:9092",
        "spring.kafka.effective");
  }

  @Test
  @DisplayName("Kafka shared TLS weakening settings are rejected and https accepted")
  void kafkaSharedTlsSettingsValidated() {
    for (String bad : new String[] {"", "   ", "none", "None", "HTTPS"}) {
      rejected(
          "spring.kafka.properties.ssl.endpoint.identification.algorithm",
          bad,
          "spring.kafka.properties.ssl.endpoint.identification.algorithm");
    }
    for (String weak :
        new String[] {
          "spring.kafka.properties.ssl.truststore.location",
          "spring.kafka.properties.ssl.truststore.password",
          "spring.kafka.properties.ssl.keystore.location",
          "spring.kafka.properties.ssl.keystore.password",
          "spring.kafka.properties.ssl.key.password"
        }) {
      rejected(weak, "/tmp/override", weak);
    }
    MockEnvironment https = valid();
    https.setProperty("spring.kafka.properties.ssl.endpoint.identification.algorithm", "https");
    assertThatCode(() -> FootballUatStartupValidator.validate(https)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("present blank dedicated and property-map Kafka overrides are rejected")
  void kafkaDedicatedBlankOverridesRejected() {
    for (String key :
        new String[] {
          "spring.kafka.producer.security.protocol",
          "spring.kafka.consumer.ssl.trust-store-location",
          "spring.kafka.properties.bootstrap.servers",
          "spring.kafka.admin.properties.bootstrap.servers",
          "spring.kafka.consumer.properties.ssl.endpoint.identification.algorithm"
        }) {
      String normalized = key.replace('-', '.');
      rejected(key, "", normalized.substring(0, normalized.lastIndexOf('.')));
    }
    for (String type : new String[] {"admin", "producer", "consumer"}) {
      String key = "spring.kafka." + type + ".bootstrap-servers";
      rejected(key, "", key.replace('-', '.'));
      rejected(key, "   ", key.replace('-', '.'));
    }
  }

  @Test
  @DisplayName("must-be-false flags require explicitly bound false and reject unbound/empty")
  void strictMustBeFalseFlags() {
    for (String key :
        new String[] {
          "spring.kafka.consumer.enable-auto-commit",
          "spring.kafka.admin.auto-create",
          "football.kafka.topics.auto-create",
          "football.feed.snapshot-enabled",
          "football.security.allow-insecure-http"
        }) {
      rejected(e -> remove(e, key), key);
      rejected(key, "", key);
      rejected(key, "   ", key);
      rejected(key, "true", key);
      rejected(key, "maybe", "must be a boolean value");
      MockEnvironment explicit = valid();
      explicit.setProperty(key, "false");
      assertThatCode(() -> FootballUatStartupValidator.validate(explicit))
          .doesNotThrowAnyException();
    }
  }

  private static void remove(MockEnvironment env, String key) {
    ((MockPropertySource)
            Objects.requireNonNull(
                env.getPropertySources()
                    .get(MockPropertySource.MOCK_PROPERTIES_PROPERTY_SOURCE_NAME)))
        .getSource()
        .remove(key);
  }

  @Test
  @DisplayName("auth issuer, audience and https URLs are validated")
  void authAndUrlsValidated() {
    rejected("football.auth.issuer", "https://casino.gnovoab.com", "football.auth.issuer");
    rejected("football.auth.issuer", "", "football.auth.issuer");
    rejected("football.auth.audience", "casino-api", "football.auth.audience");
    rejected("football.auth.audience", "casino-wallet-internal", "football.auth.audience");
    rejected("football.auth.audience", "", "football.auth.audience");
    for (String key :
        new String[] {
          "football.errors.problem-type-base-uri",
          "football.auth.jwks-uri",
          "football.wallet.base-url",
          "football.feed.snapshot-base-url"
        }) {
      for (String bad :
          new String[] {
            "",
            "   ",
            "http://uat.example.test/path",
            "https://localhost/path",
            "https://localhost./path",
            "https://localhost../path",
            "https://foo.localhost/path",
            "https://uat.localhost/path",
            "https://localhost.localdomain/path",
            "https://foo.localhost.localdomain/path",
            "https://127.0.0.1/path",
            "https://127.0.0.1./path",
            "https://[::1]/path",
            "https://[0:0:0:0:0:0:0:1]/path",
            "https://[::ffff:127.0.0.1]/path",
            "https://[::ffff:7f00:1]/path",
            "https://[::ffff:0.0.0.0]/path",
            "https://[::0.0.0.1]/path",
            "https://[0:0:0:0:0:0:0.0.0.1]/path",
            "https://2130706433/path",
            "https://0x7f000001/path",
            "https://0x7f.0.0.1/path",
            "https://0177.0.0.1/path",
            "https://0127.0.0.1/path",
            "https://00127.0.0.1/path",
            "https://0127.1/path",
            "https://127.1/path",
            "https://[::ffff:0127.0.0.1]/path",
            "https://[0:0:0:0:0:ffff:127.0.0.1]/path",
            "https://*.example.test/path",
            "https://user:pw@uat.example.test/path",
            " https://uat.example.test/path",
            "https://uat.example.test/path ",
            "https://",
            "not a uri"
          }) {
        rejected(key, bad, key);
      }
    }
    assertThatThrownBy(
            () -> FootballUatStartupValidator.validate(without("football.auth.jwks-uri")))
        .hasMessageContaining("football.auth.jwks-uri");
  }

  @Test
  @DisplayName("snapshot stays off and static reader tokens are rejected")
  void snapshotPostureValidated() {
    rejected("football.feed.snapshot-enabled", "true", "snapshot-enabled");
    rejected("football.feed.snapshot-bearer-token", "static-reader-token", "snapshot-bearer-token");
    rejected("football.feed.snapshot-base-url", "http://engine.example.test", "snapshot-base-url");
  }

  @Test
  @DisplayName("Service JWT key and kid are required and the key must be valid RSA PKCS#8")
  void serviceJwtValidated() {
    rejected(
        "football.wallet.service-jwt.private-key", "", "football.wallet.service-jwt.private-key");
    rejected(
        "football.wallet.service-jwt.private-key",
        "   ",
        "football.wallet.service-jwt.private-key");
    rejected(
        "football.wallet.service-jwt.private-key",
        "not-base64!!!",
        "football.wallet.service-jwt.private-key");
    KeyPair small = weakKey();
    rejected(
        "football.wallet.service-jwt.private-key",
        Base64.getEncoder().encodeToString(small.getPrivate().getEncoded()),
        "football.wallet.service-jwt.private-key");
    rejected("football.wallet.service-jwt.kid", " ", "football.wallet.service-jwt.kid");
    assertThatThrownBy(
            () -> FootballUatStartupValidator.validate(without("football.wallet.service-jwt.kid")))
        .hasMessageContaining("football.wallet.service-jwt.kid");
    MockEnvironment pem = valid();
    pem.setProperty(
        "football.wallet.service-jwt.private-key",
        "-----BEGIN PRIVATE KEY-----\n" + KEY + "\n-----END PRIVATE KEY-----");
    assertThatCode(() -> FootballUatStartupValidator.validate(pem)).doesNotThrowAnyException();
  }

  private static KeyPair weakKey() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(1024);
      return generator.generateKeyPair();
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  @Test
  @DisplayName("wallet game id and allowed game ids must be virtual-football only")
  void walletGameIdsValidated() {
    rejected("football.wallet.game-id", "other-game", "football.wallet.game-id");
    rejected("football.wallet.game-id", "", "football.wallet.game-id");
    rejected("football.wallet.allowed-game-ids", "other-game", "allowed-game-ids");
    rejected("football.wallet.allowed-game-ids", "virtual-football,other-game", "allowed-game-ids");
    rejected("football.wallet.allowed-game-ids", "", "allowed-game-ids");
  }

  @ParameterizedTest
  @ValueSource(strings = {"wager", "payout", "refund", "lookup"})
  @DisplayName("wallet rate budgets must stay within 1..480 per minute")
  void walletRateLimitsValidated(String operation) {
    String key = "football.wallet.rate-limits." + operation + "-per-minute";
    rejected(key, "0", key);
    rejected(key, "481", key);
    rejected(key, "600", key);
    rejected(key, "junk", "must be an integer value");
    MockEnvironment env = valid();
    env.setProperty(key, "480");
    assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("feed and DLQ topic names must match ADR-FB-04 exactly")
  void topicNamesValidated() {
    rejected("football.feed.topic", "vs.soccer.other.v1", "football.feed.topic");
    rejected("football.feed.topic", "", "football.feed.topic");
    rejected("football.feed.dlq-topic", "vs.soccer.other.dlq.v1", "football.feed.dlq-topic");
    rejected("football.feed.dlq-topic", "", "football.feed.dlq-topic");
  }
}
