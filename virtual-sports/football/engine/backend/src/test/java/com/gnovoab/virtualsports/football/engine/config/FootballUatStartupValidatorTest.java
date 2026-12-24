package com.gnovoab.virtualsports.football.engine.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

@DisplayName("Engine UAT startup guard (board #441 / #435)")
class FootballUatStartupValidatorTest {

  private static final String NEON = "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech";
  private static final String DB =
      NEON
          + "/football_engine?sslmode=verify-full"
          + "&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory";
  private static final String ERRORS = "https://uat.example.test/errors";

  private static MockEnvironment valid() {
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles("uat");
    env.setProperty("server.port", "8081");
    env.setProperty("management.endpoints.web.exposure.include", "health");
    env.setProperty("management.endpoint.health.show-details", "never");
    env.setProperty("management.endpoint.health.probes.enabled", "true");
    env.setProperty("spring.datasource.url", DB);
    env.setProperty("spring.datasource.username", "football_engine_app");
    env.setProperty("spring.datasource.password", "db-password");
    env.setProperty("spring.flyway.user", "football_engine_flyway");
    env.setProperty("spring.flyway.password", "flyway-password");
    env.setProperty("spring.datasource.hikari.connection-init-sql", "SET lock_timeout = '5000ms'");
    env.setProperty("spring.kafka.bootstrap-servers", "seed-uat.redpanda.com:9092");
    env.setProperty("spring.kafka.properties.security.protocol", "SASL_SSL");
    env.setProperty("spring.kafka.properties.sasl.mechanism", "SCRAM-SHA-256");
    env.setProperty("spring.kafka.properties.sasl.jaas.config", "jaas-config");
    env.setProperty("football.errors.problem-type-base-uri", ERRORS);
    env.setProperty("engine.scheduler.enabled", "true");
    env.setProperty("engine.relay.enabled", "true");
    env.setProperty("engine.scheduler.replica-id", "engine-uat-1");
    env.setProperty("engine.scheduler.match-duration-minutes", "5");
    env.setProperty("engine.scheduler.fixture-lead-minutes", "5");
    env.setProperty("engine.scheduler.lease-ttl-seconds", "30");
    env.setProperty("engine.scheduler.odds-refresh-seconds", "10");
    env.setProperty("engine.scheduler.odds-validity-seconds", "30");
    env.setProperty("engine.scheduler.claim-batch-size", "5");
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
    env.setProperty("spring.datasource.url", "jdbc:postgresql://localhost/engine");
    assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("listener validates the prepared environment")
  void listenerValidatesEnvironment() {
    MockEnvironment bad = valid();
    bad.setProperty("spring.datasource.url", "jdbc:postgresql://localhost/engine");
    ApplicationEnvironmentPreparedEvent event =
        new ApplicationEnvironmentPreparedEvent(
            new DefaultBootstrapContext(), new SpringApplication(), new String[0], bad);
    assertThatThrownBy(() -> new FootballUatStartupValidator().onApplicationEvent(event))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("spring.datasource.url");
  }

  @Test
  @DisplayName("every violation is reported together and values never appear")
  void reportsAllViolationsWithoutValues() {
    MockEnvironment env = valid();
    env.setProperty("spring.datasource.password", "super-secret-password");
    env.setProperty("spring.kafka.properties.sasl.jaas.config", "super-secret-jaas");
    env.setProperty("spring.datasource.url", NEON + "/engine?sslmode=disable");
    env.setProperty("football.errors.problem-type-base-uri", "http://localhost/errors");
    assertThatThrownBy(() -> FootballUatStartupValidator.validate(env))
        .hasMessageContaining("spring.datasource.url")
        .hasMessageContaining("football.errors.problem-type-base-uri")
        .hasMessageNotContaining("super-secret")
        .hasMessageNotContaining("localhost")
        .hasMessageNotContaining("sslmode=disable")
        .hasMessageNotContaining("ep-uat-1");
  }

  @ParameterizedTest
  @ValueSource(strings = {"spring.kafka.properties.sasl.jaas.config"})
  @DisplayName("Kafka jaas secret value is never echoed")
  void jaasValueNotEchoed(String key) {
    MockEnvironment env = valid();
    env.setProperty(key, "   ");
    assertThatThrownBy(() -> FootballUatStartupValidator.validate(env))
        .hasMessageContaining(key)
        .hasMessageNotContaining("   ");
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
    rejected("management.endpoint.health.show-components", "always", "show-components");
    rejected("management.endpoint.health.show-components", "", "show-components");
    rejected(
        "management.endpoint.health.group.liveness.show-details",
        "always",
        "management.endpoint.health.group.liveness.show-details");
    rejected(
        "management.endpoint.health.group.readiness.show-components", "always", "show-components");
    rejected("management.endpoint.health.group.liveness.show_details", "always", "liveness");
    rejected("management.endpoint.health.group.liveness.show_components", "always", "liveness");
    rejected("management.endpoint.health.group.liveness.sh_ow-details", "always", "liveness");
    rejected("management.endpoint.health.group", "not-a-map", "must be a property map");
    rejected("management.endpoint.health.probes.enabled", "false", "probes.enabled");
    rejected(e -> e.setProperty("management.endpoint.health.probes.enabled", ""), "probes.enabled");
    MockEnvironment conflict = valid();
    conflict.setProperty("management.endpoint.health.group.liveness.show-details", "never");
    conflict.setProperty("management.endpoint.health.group.liveness.show_details", "always");
    assertThatThrownBy(() -> FootballUatStartupValidator.validate(conflict))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("management.endpoint.health.group")
        .hasMessageNotContaining("always");
    MockEnvironment env = valid();
    env.setProperty("management.endpoints.web.exposure.include", " HEALTH ");
    env.setProperty("management.endpoint.health.show-details", "NEVER");
    env.setProperty("management.endpoint.health.show-components", "NEVER");
    env.setProperty("management.endpoint.health.group.liveness.show-details", "never");
    env.setProperty("management.endpoint.health.group.readiness.show-components", "never");
    assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("springdoc and insecure-http switches are rejected when truthy")
  void unsafeSwitchesRejected() {
    for (String key :
        new String[] {
          "football.security.allow-insecure-http",
          "springdoc.api-docs.enabled",
          "springdoc.swagger-ui.enabled",
          "spring.kafka.admin.auto-create",
          "football.kafka.topics.auto-create",
          "engine.snapshot.enabled"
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
        "mysql://ep-uat-1.eu-west-2.aws.neon.tech/football_engine?sslmode=verify-full",
        "jdbc:postgresql://localhost:5432/football_engine?sslmode=verify-full",
        "jdbc:postgresql://127.0.0.1/football_engine?sslmode=verify-full",
        "jdbc:postgresql://ep-uat-1-pooler.eu-west-2.aws.neon.tech/football_engine?sslmode=verify-full",
        "jdbc:postgresql://user@ep-uat-1.eu-west-2.aws.neon.tech/football_engine?sslmode=verify-full",
        "jdbc:postgresql://user:pw@ep-uat-1.eu-west-2.aws.neon.tech/football_engine?sslmode=verify-full",
        "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech.evil.test/football_engine?sslmode=verify-full",
        "jdbc:postgresql:///football_engine?sslmode=verify-full",
        "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech/football_engine?sslmode=verify-full ",
        " jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech/football_engine?sslmode=verify-full"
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
        "?sslmode=verify-full-not",
        "?sslmode=verify-full&sslmode=verify-full",
        "?sslmode=verify-full&sslmode=disable",
        "?sslmode=verify-full&foo=bar",
        "?sslmode=verify-full&connectTimeout=",
        "?sslmode=verify-full&connectTimeout",
        "?sslmode=verify-full&",
        "?sslmode=verify-full&&connectTimeout=10",
        "?sslmode=verify-full&sslfactory=com.evil.Factory",
        "?sslmode=verify-full&sslfactory=org.postgresql.ssl.NonValidatingFactory",
        "?sslmode=verify-full&sslfactory=",
        "?foo=sslmode=verify-full",
        "?SSLMODE=verify-full"
      })
  @DisplayName("datasource URL parameters must be unique, allowlisted and verify-full")
  void datasourceParamsRejected(String query) {
    rejected("spring.datasource.url", NEON + "/football_engine" + query, "spring.datasource.url");
  }

  @Test
  @DisplayName("direct Neon URLs with allowlisted parameters are accepted")
  void datasourceUrlAcceptedVariants() {
    for (String url :
        new String[] {
          NEON + "/football_engine?sslmode=verify-full",
          NEON + "/football_engine?sslmode=verify-full&sslfactory=org.postgresql.ssl.LibPQFactory",
          NEON + ":5432/football_engine?sslmode=verify-full&connectTimeout=10&socketTimeout=30",
          "jdbc:postgresql://ep-uat-1.c-2.us-east-2.aws.neon.tech/football_engine?sslmode=verify-full"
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
    rejected(key, "jdbc:postgresql://evil.example/football_engine", key);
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
    rejected(
        "spring.datasource.hikari.data-source-properties",
        "not-a-map",
        "spring.datasource.hikari.data-source-properties must be a property map");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "spring.datasource.hikari.username",
        "spring.datasource.hikari.password",
        "spring.datasource.hikari.driver-class-name",
        "spring.datasource.hikari.data-source-class-name",
        "spring.datasource.hikari.data-source-j-n-d-i"
      })
  @DisplayName("Hikari credential and binding overrides are rejected in uat")
  void hikariOverridesRejected(String key) {
    rejected(key, "override", key);
  }

  @Test
  @DisplayName("JNDI datasource override is rejected")
  void jndiNameRejected() {
    rejected(
        "spring.datasource.jndi-name",
        "java:comp/env/jdbc/football_engine",
        "spring.datasource.jndi-name");
  }

  @Test
  @DisplayName("relaxed environment aliases for Hikari overrides are rejected")
  void hikariRelaxedEnvironmentOverridesRejected() {
    MockEnvironment env = valid();
    env.getPropertySources()
        .addFirst(
            new SystemEnvironmentPropertySource(
                "testSystemEnvironment",
                Map.<String, Object>of(
                    "SPRING_DATASOURCE_HIKARI_USERNAME", "evil-user",
                    "SPRING_DATASOURCE_HIKARI_PASSWORD", "evil-password",
                    "SPRING_DATASOURCE_HIKARI_DRIVER_CLASS_NAME", "evil.Driver",
                    "SPRING_DATASOURCE_HIKARI_DATA_SOURCE_CLASS_NAME", "evil.Source",
                    "SPRING_DATASOURCE_HIKARI_DATA_SOURCE_J_N_D_I", "java:evil")));
    assertThatThrownBy(() -> FootballUatStartupValidator.validate(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("spring.datasource.hikari.username")
        .hasMessageContaining("spring.datasource.hikari.password")
        .hasMessageContaining("spring.datasource.hikari.driver-class-name")
        .hasMessageContaining("spring.datasource.hikari.data-source-class-name")
        .hasMessageContaining("spring.datasource.hikari.data-source-j-n-d-i")
        .hasMessageNotContaining("evil");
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
    rejected("spring.datasource.username", "other_user", "spring.datasource.username");
    rejected("spring.flyway.user", "other_user", "spring.flyway.user");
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
        "localhost.localdomain:9092",
        "0x7f.0.0.1:9092",
        "0177.0.0.1:9092",
        "0127.0.0.1:9092",
        "00127.0.0.1:9092",
        "0127.1:9092",
        "127.1:9092",
        "127.0.0.1:9092",
        "[::ffff:127.0.0.1]:9092",
        "[::ffff:0127.0.0.1]:9092",
        "[::ffff:0.0.0.0]:9092",
        "[::0.0.0.1]:9092",
        "[0:0:0:0:0:0:0.0.0.1]:9092",
        "0.0.0.0:9092",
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
  @DisplayName("present per-client Kafka security or TLS overrides are rejected even when blank")
  void kafkaPerClientPresentOverridesRejected() {
    for (String type : new String[] {"admin", "producer", "consumer"}) {
      String prefix = "spring.kafka." + type + ".properties";
      String message = "spring.kafka." + type + ".properties";
      for (String prop :
          new String[] {
            "security.protocol",
            "sasl.mechanism",
            "sasl.jaas.config",
            "ssl.endpoint.identification.algorithm",
            "ssl.truststore.location",
            "bootstrap.servers"
          }) {
        rejected(prefix + "." + prop, "", message);
        rejected(prefix + "." + prop, "   ", message);
      }
    }
  }

  @Test
  @DisplayName("per-client Kafka security overrides are rejected in uat")
  void kafkaPerClientOverridesRejected() {
    for (String type : new String[] {"admin", "producer", "consumer"}) {
      for (String prop : new String[] {"security.protocol", "sasl.mechanism", "sasl.jaas.config"}) {
        String key = "spring.kafka." + type + ".properties." + prop;
        rejected(key, "override", "spring.kafka." + type + ".properties");
      }
    }
  }

  @Test
  @DisplayName(
      "dedicated Kafka trees and per-client bootstrap overrides via relaxed env names are rejected")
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
                    Map.entry("SPRING_KAFKA_ADMIN_PROPERTIES_BOOTSTRAP_SERVERS", "localhost:9092"),
                    Map.entry(
                        "SPRING_KAFKA_PRODUCER_PROPERTIES_BOOTSTRAP_SERVERS", "localhost:9092"),
                    Map.entry(
                        "SPRING_KAFKA_CONSUMER_PROPERTIES_BOOTSTRAP_SERVERS", "localhost:9092"))));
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
        .hasMessageContaining("spring.kafka.admin.properties.bootstrap.servers")
        .hasMessageContaining("spring.kafka.producer.properties.bootstrap.servers")
        .hasMessageContaining("spring.kafka.consumer.properties.bootstrap.servers")
        .hasMessageNotContaining("PLAINTEXT")
        .hasMessageNotContaining("localhost")
        .hasMessageNotContaining("/tmp/");
  }

  @Test
  @DisplayName("present blank dedicated Kafka overrides are rejected")
  void kafkaDedicatedBlankOverridesRejected() {
    for (String key :
        new String[] {
          "spring.kafka.producer.security.protocol",
          "spring.kafka.consumer.ssl.trust-store-location",
          "spring.kafka.admin.jaas.enabled",
          "spring.kafka.properties.bootstrap.servers",
          "spring.kafka.admin.properties.bootstrap.servers"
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
  @DisplayName("error base URI must be a non-loopback https URL")
  void errorBaseUriValidated() {
    for (String bad :
        new String[] {
          "",
          "   ",
          "http://uat.example.test/errors",
          "https://localhost/errors",
          "https://localhost./errors",
          "https://localhost../errors",
          "https://uat.localhost/errors",
          "https://localhost.localdomain/errors",
          "https://foo.localhost.localdomain/errors",
          "https://127.0.0.1/errors",
          "https://127.0.0.1./errors",
          "https://[::1]/errors",
          "https://[0:0:0:0:0:0:0:1]/errors",
          "https://[::ffff:127.0.0.1]/errors",
          "https://[::ffff:7f00:1]/errors",
          "https://[::ffff:0.0.0.0]/errors",
          "https://[::0.0.0.1]/errors",
          "https://[0:0:0:0:0:0:0.0.0.1]/errors",
          "https://2130706433/errors",
          "https://0x7f000001/errors",
          "https://0x7f.0.0.1/errors",
          "https://0177.0.0.1/errors",
          "https://0127.0.0.1/errors",
          "https://00127.0.0.1/errors",
          "https://0127.1/errors",
          "https://127.1/errors",
          "https://[::ffff:0127.0.0.1]/errors",
          "https://[0:0:0:0:0:ffff:127.0.0.1]/errors",
          "https://*.example.test/errors",
          "https://user:pw@uat.example.test/errors",
          " https://uat.example.test/errors",
          "https://uat.example.test/errors ",
          "https://",
          "not a uri"
        }) {
      rejected("football.errors.problem-type-base-uri", bad, "problem-type-base-uri");
    }
    assertThatThrownBy(() ->
            FootballUatStartupValidator.validate(without("football.errors.problem-type-base-uri")))
        .hasMessageContaining("problem-type-base-uri");
    MockEnvironment env = valid();
    env.setProperty("football.errors.problem-type-base-uri", "HTTPS://UAT.EXAMPLE.TEST/errors");
    assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("scheduler and relay switches must be true")
  void engineRunSwitchesRequired() {
    rejected("engine.scheduler.enabled", "false", "engine.scheduler.enabled");
    rejected("engine.relay.enabled", "no", "engine.relay.enabled");
    rejected("engine.scheduler.enabled", "maybe", "must be a boolean value");
    assertThatThrownBy(() -> FootballUatStartupValidator.validate(without("engine.relay.enabled")))
        .hasMessageContaining("engine.relay.enabled");
  }

  @Test
  @DisplayName("replica id must be non-blank and not engine-local")
  void replicaIdValidated() {
    rejected("engine.scheduler.replica-id", "", "replica-id");
    rejected("engine.scheduler.replica-id", "   ", "replica-id");
    rejected("engine.scheduler.replica-id", "engine-local", "replica-id");
    MockEnvironment env = valid();
    env.setProperty("engine.scheduler.replica-id", "engine-uat-2");
    assertThatCode(() -> FootballUatStartupValidator.validate(env)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("match duration and fixture lead must be practical and ordered")
  void schedulerDurationsValidated() {
    rejected("engine.scheduler.match-duration-minutes", "0", "match-duration-minutes");
    rejected("engine.scheduler.match-duration-minutes", "16", "match-duration-minutes");
    rejected("engine.scheduler.fixture-lead-minutes", "0", "fixture-lead-minutes");
    rejected(
        e -> {
          e.setProperty("engine.scheduler.match-duration-minutes", "4");
          e.setProperty("engine.scheduler.fixture-lead-minutes", "5");
        },
        "fixture-lead-minutes");
    rejected("engine.scheduler.match-duration-minutes", "abc", "must be an integer value");
    rejected("engine.scheduler.claim-batch-size", "abc", "must be an integer value");
    assertThatThrownBy(() ->
            FootballUatStartupValidator.validate(
                without("engine.scheduler.match-duration-minutes")))
        .hasMessageContaining("match-duration-minutes");
    MockEnvironment bounds = valid();
    bounds.setProperty("engine.scheduler.match-duration-minutes", "1");
    bounds.setProperty("engine.scheduler.fixture-lead-minutes", "1");
    assertThatCode(() -> FootballUatStartupValidator.validate(bounds)).doesNotThrowAnyException();
    MockEnvironment upper = valid();
    upper.setProperty("engine.scheduler.match-duration-minutes", "15");
    upper.setProperty("engine.scheduler.fixture-lead-minutes", "15");
    assertThatCode(() -> FootballUatStartupValidator.validate(upper)).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "engine.scheduler.lease-ttl-seconds",
        "engine.scheduler.odds-refresh-seconds",
        "engine.scheduler.odds-validity-seconds",
        "engine.scheduler.claim-batch-size"
      })
  @DisplayName("engine scheduler positive integer bounds are enforced")
  void schedulerPositiveIntegersEnforced(String key) {
    rejected(key, "0", key);
    rejected(key, "-1", key);
    rejected(key, "junk", "must be an integer value");
  }

  @Test
  @DisplayName("engine topic constants match ADR-FB-04")
  void topicConstantsMatchAdrFb04() {
    assertThat(KafkaTopicConfig.MATCH_EVENTS_TOPIC).isEqualTo("vs.soccer.match-events.v1");
    assertThat(KafkaTopicConfig.CONTROL_TOPIC).isEqualTo("vs.soccer.control.v1");
  }
}
