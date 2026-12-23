package com.gnovoab.virtualsports.football.engine.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.engine.league.SchedulerProperties;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelayProperties;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotProperties;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

@DisplayName("Engine UAT profile config-data & Kafka binding (board #441)")
class UatConfigurationBindingTest {

  private static final String DB =
      "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech/football_engine?sslmode=verify-full"
          + "&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory";
  private static final String JAAS =
      "org.apache.kafka.common.security.scram.ScramLoginModule required username=\"uat\""
          + " password=\"secret\";";

  @SpringBootConfiguration
  @EnableConfigurationProperties({
    KafkaProperties.class,
    SchedulerProperties.class,
    OutboxRelayProperties.class,
    SnapshotProperties.class,
    ErrorProperties.class
  })
  static class UatTestConfig {}

  private static Map<String, Object> uatEnvironment() {
    Map<String, Object> props = new HashMap<>();
    props.put("PORT", "18081");
    props.put("SERVER_PORT", "18080");
    props.put("DB_URL", DB);
    props.put("DB_USER", "football_engine_app");
    props.put("DB_PASSWORD", "db-password");
    props.put("FLYWAY_USER", "football_engine_flyway");
    props.put("FLYWAY_PASSWORD", "flyway-password");
    props.put("KAFKA_BOOTSTRAP_SERVERS", "seed-uat.redpanda.com:9092");
    props.put("KAFKA_SASL_MECHANISM", "SCRAM-SHA-256");
    props.put("KAFKA_SASL_JAAS_CONFIG", JAAS);
    props.put("FOOTBALL_ERROR_TYPE_BASE_URI", "https://uat.example.test/errors");
    return props;
  }

  private static ConfigurableApplicationContext start(Map<String, Object> overrides) {
    Map<String, Object> props = uatEnvironment();
    props.putAll(overrides);
    return new SpringApplicationBuilder(UatTestConfig.class)
        .web(WebApplicationType.NONE)
        .profiles("uat")
        .properties(props)
        .run();
  }

  private static ConfigurableApplicationContext startWithSource(PropertySource<?> source) {
    StandardEnvironment environment = new StandardEnvironment();
    environment.getPropertySources().addFirst(source);
    return new SpringApplicationBuilder(UatTestConfig.class)
        .web(WebApplicationType.NONE)
        .profiles("uat")
        .environment(environment)
        .properties(uatEnvironment())
        .run();
  }

  @Test
  @DisplayName("uat profile resolves PORT precedence, Hikari, Kafka SASL/TLS and engine defaults")
  void uatProfileBindsDocumentedValues() {
    try (ConfigurableApplicationContext context = start(Map.of())) {
      Environment env = context.getEnvironment();
      assertThat(env.getProperty("server.port")).isEqualTo("18081");
      assertThat(env.getProperty("spring.datasource.url")).isEqualTo(DB);
      assertThat(env.getProperty("spring.datasource.hikari.initialization-fail-timeout"))
          .isEqualTo("90000");
      assertThat(env.getProperty("spring.datasource.hikari.connection-timeout")).isEqualTo("30000");
      assertThat(env.getProperty("spring.datasource.hikari.maximum-pool-size")).isEqualTo("5");
      assertThat(env.getProperty("spring.datasource.hikari.minimum-idle")).isEqualTo("0");
      assertThat(env.getProperty("spring.datasource.hikari.connection-init-sql"))
          .isEqualTo("SET lock_timeout = '5000ms'");
      assertThat(env.getProperty("spring.kafka.properties.security.protocol"))
          .isEqualTo("SASL_SSL");
      assertThat(env.getProperty("spring.kafka.properties.sasl.mechanism"))
          .isEqualTo("SCRAM-SHA-256");
      assertThat(env.getProperty("spring.kafka.properties.sasl.jaas.config")).isEqualTo(JAAS);
      assertThat(env.getProperty("management.endpoints.web.exposure.include")).isEqualTo("health");
      assertThat(env.getProperty("springdoc.api-docs.enabled")).isEqualTo("false");

      KafkaProperties kafka = context.getBean(KafkaProperties.class);
      assertThat(kafka.getBootstrapServers()).containsExactly("seed-uat.redpanda.com:9092");
      for (Map<String, Object> client :
          List.of(
              kafka.buildAdminProperties(),
              kafka.buildProducerProperties(),
              kafka.buildConsumerProperties())) {
        assertThat(client)
            .containsEntry("security.protocol", "SASL_SSL")
            .containsEntry("sasl.mechanism", "SCRAM-SHA-256")
            .containsEntry("sasl.jaas.config", JAAS)
            .containsEntry("bootstrap.servers", List.of("seed-uat.redpanda.com:9092"))
            .doesNotContainKey("ssl.endpoint.identification.algorithm")
            .doesNotContainKeys("ssl.truststore.location", "ssl.keystore.location");
      }

      SchedulerProperties scheduler = context.getBean(SchedulerProperties.class);
      assertThat(scheduler.enabled()).isTrue();
      assertThat(scheduler.replicaId()).isEqualTo("engine-uat-1");
      assertThat(scheduler.matchDurationMinutes()).isEqualTo(5);
      assertThat(scheduler.fixtureLeadMinutes()).isEqualTo(5);
      assertThat(scheduler.oddsRefreshSeconds()).isEqualTo(10);
      assertThat(scheduler.oddsValiditySeconds()).isEqualTo(30);
      assertThat(scheduler.claimBatchSize()).isEqualTo(5);
      assertThat(context.getBean(OutboxRelayProperties.class).enabled()).isTrue();
      assertThat(context.getBean(SnapshotProperties.class).enabled()).isFalse();
      assertThat(context.getBean(ErrorProperties.class).problemTypeBaseUri())
          .isEqualTo("https://uat.example.test/errors");
    }
  }

  @Test
  @DisplayName("uat env placeholders override defaults for durations, Kafka and lock_timeout")
  void uatEnvOverridesBind() {
    Map<String, Object> overrides = new HashMap<>();
    overrides.put("ENGINE_REPLICA_ID", "engine-uat-2");
    overrides.put("ENGINE_MATCH_DURATION_MINUTES", "10");
    overrides.put("ENGINE_FIXTURE_LEAD_MINUTES", "10");
    overrides.put("ENGINE_ODDS_REFRESH_SECONDS", "11");
    overrides.put("ENGINE_ODDS_VALIDITY_SECONDS", "31");
    overrides.put("ENGINE_SCHEDULER_CLAIM_BATCH_SIZE", "4");
    overrides.put("KAFKA_SECURITY_PROTOCOL", "SASL_SSL");
    overrides.put("KAFKA_SASL_MECHANISM", "SCRAM-SHA-512");
    overrides.put("spring.kafka.properties.ssl.endpoint.identification.algorithm", "https");
    overrides.put("FOOTBALL_LOCK_TIMEOUT_MS", "7000");
    try (ConfigurableApplicationContext context = start(overrides)) {
      SchedulerProperties scheduler = context.getBean(SchedulerProperties.class);
      assertThat(scheduler.replicaId()).isEqualTo("engine-uat-2");
      assertThat(scheduler.matchDurationMinutes()).isEqualTo(10);
      assertThat(scheduler.fixtureLeadMinutes()).isEqualTo(10);
      assertThat(scheduler.oddsRefreshSeconds()).isEqualTo(11);
      assertThat(scheduler.oddsValiditySeconds()).isEqualTo(31);
      assertThat(scheduler.claimBatchSize()).isEqualTo(4);
      assertThat(
              context.getEnvironment().getProperty("spring.datasource.hikari.connection-init-sql"))
          .isEqualTo("SET lock_timeout = '7000ms'");
      KafkaProperties kafka = context.getBean(KafkaProperties.class);
      assertThat(kafka.getProperties()).containsEntry("sasl.mechanism", "SCRAM-SHA-512");
      for (Map<String, Object> client :
          List.of(
              kafka.buildAdminProperties(),
              kafka.buildProducerProperties(),
              kafka.buildConsumerProperties())) {
        assertThat(client)
            .containsEntry("sasl.mechanism", "SCRAM-SHA-512")
            .containsEntry("ssl.endpoint.identification.algorithm", "https");
      }
    }
  }

  @Test
  @DisplayName("Hikari credential override is rejected before any bean/DataSource exists")
  void hikariCredentialOverrideRejectedBeforeBeans() {
    Map<String, Object> overrides = new HashMap<>();
    overrides.put("spring.datasource.hikari.username", "evil-user");
    assertThatThrownBy(() -> start(overrides))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.datasource.hikari.username")
        .hasMessageNotContaining("evil-user");
  }

  @Test
  @DisplayName("dedicated Kafka overrides abort before KafkaProperties/client beans")
  void kafkaDedicatedOverridesRejectedBeforeBeans() {
    Map<String, Object> overrides = new HashMap<>();
    overrides.put("spring.kafka.producer.security.protocol", "PLAINTEXT");
    overrides.put("spring.kafka.consumer.ssl.trust-store-location", "/tmp/foreign.jks");
    overrides.put("spring.kafka.admin.bootstrap-servers", "localhost:9092");
    overrides.put("spring.kafka.properties.bootstrap.servers", "localhost:9092");
    overrides.put("spring.kafka.consumer.properties[security.protocol]", "PLAINTEXT");
    overrides.put("spring.kafka.consumer.properties.enable.auto.commit", "true");
    assertThatThrownBy(() -> start(overrides))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.kafka.producer.security")
        .hasMessageContaining("spring.kafka.consumer.ssl")
        .hasMessageContaining("spring.kafka.admin.bootstrap")
        .hasMessageContaining("spring.kafka.properties.bootstrap.servers")
        .hasMessageContaining("spring.kafka.consumer.properties[security.protocol]")
        .hasMessageContaining("spring.kafka.consumer.properties.enable.auto.commit")
        .hasMessageNotContaining("PLAINTEXT")
        .hasMessageNotContaining("localhost")
        .hasMessageNotContaining("/tmp/");
  }

  @Test
  @DisplayName("embedded-IPv4 IPv6 loopback bootstrap and error URI overrides abort before beans")
  void embeddedIpv4Ipv6LoopbackRejectedBeforeBeans() {
    for (String host : List.of("[::0.0.0.1]", "[0:0:0:0:0:0:0.0.0.1]")) {
      Map<String, Object> overrides = new HashMap<>();
      overrides.put("KAFKA_BOOTSTRAP_SERVERS", host + ":9092");
      overrides.put("FOOTBALL_ERROR_TYPE_BASE_URI", "https://" + host + "/errors");
      assertThatThrownBy(() -> start(overrides))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining("spring.kafka.bootstrap-servers")
          .hasMessageContaining("football.errors.problem-type-base-uri")
          .hasMessageNotContaining(host);
    }
  }

  @Test
  @DisplayName("high-precedence bracket and quoted Kafka overrides abort before beans")
  void highPrecedenceKafkaBypassesRejectedBeforeBeans() {
    Map<String, String> attacks =
        Map.of(
            "spring.kafka[properties][security.protocol]", "PLAINTEXT",
            "spring[kafka].properties.bootstrap.servers", "localhost:9092",
            "spring.\"kafka\".producer.properties.ssl.truststore.location", "/tmp/foreign.jks",
            "spring.kafka.consumer[\"properties\"][\"enable.auto.commit\"]", "true",
            "spring.kafka[consumer][properties][group.id]", "other-group",
            "spring.kafka.consumer.properties[auto.offset.reset]", "latest",
            "spring.kafka.producer.properties[ssl.keystore.location]", "/tmp/foreign.jks");
    for (Map.Entry<String, String> attack : attacks.entrySet()) {
      Map<String, Object> top = new HashMap<>(uatEnvironment());
      top.put(attack.getKey(), attack.getValue());
      StandardEnvironment environment = new StandardEnvironment();
      environment.getPropertySources().addFirst(new MapPropertySource("attack", top));
      assertThatThrownBy(() ->
              new SpringApplicationBuilder(UatTestConfig.class)
                  .web(WebApplicationType.NONE)
                  .profiles("uat")
                  .environment(environment)
                  .run())
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining(attack.getKey().replace('-', '.'))
          .hasMessageNotContaining(attack.getValue());
    }
  }

  @Test
  @DisplayName("dash-less env aliases for guarded scalar properties abort before beans")
  void dashlessEnvironmentScalarAliasesRejectedBeforeBeans() {
    Map<String, Object> attacks =
        Map.<String, Object>ofEntries(
            Map.entry(
                "SPRING_DATASOURCE_HIKARI_JDBCURL",
                "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech/football_engine?sslmode=disable"),
            Map.entry("SPRING_DATASOURCE_HIKARI_DRIVERCLASSNAME", "org.postgresql.Driver"),
            Map.entry(
                "SPRING_DATASOURCE_HIKARI_DATASOURCECLASSNAME",
                "org.postgresql.ds.PGSimpleDataSource"),
            Map.entry("SPRING_DATASOURCE_HIKARI_DATASOURCEJNDI", "java:comp/env/jdbc/uat"),
            Map.entry("SPRING_DATASOURCE_JNDINAME", "java:comp/env/jdbc/uat"),
            Map.entry("SPRING_DATASOURCE_HIKARI_CONNECTIONINITSQL", "SET lock_timeout = '0ms'"),
            Map.entry("MANAGEMENT_ENDPOINT_HEALTH_SHOWDETAILS", "always"),
            Map.entry("MANAGEMENT_ENDPOINT_HEALTH_SHOWCOMPONENTS", "always"),
            Map.entry("FOOTBALL_ERRORS_PROBLEMTYPEBASEURI", "http://localhost/errors"),
            Map.entry("ENGINE_SCHEDULER_REPLICAID", "engine-local"));
    assertThatThrownBy(() ->
            startWithSource(new SystemEnvironmentPropertySource("test-systemEnvironment", attacks)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.datasource.hikari.jdbc-url")
        .hasMessageContaining("spring.datasource.hikari.driver-class-name")
        .hasMessageContaining("spring.datasource.hikari.data-source-class-name")
        .hasMessageContaining("spring.datasource.hikari.data-source-j-n-d-i")
        .hasMessageContaining("spring.datasource.jndi-name")
        .hasMessageContaining("spring.datasource.hikari.connection-init-sql")
        .hasMessageContaining("management.endpoint.health.show-details")
        .hasMessageContaining("management.endpoint.health.show-components")
        .hasMessageContaining("football.errors.problem-type-base-uri")
        .hasMessageContaining("engine.scheduler.replica-id")
        .hasMessageNotContaining("sslmode=disable")
        .hasMessageNotContaining("always");
  }

  @Test
  @DisplayName("dash-less health group aliases for show-details/show-components abort before beans")
  void dashlessHealthGroupAliasesRejectedBeforeBeans() {
    for (String key :
        List.of(
            "MANAGEMENT_ENDPOINT_HEALTH_GROUP_LIVENESS_SHOWDETAILS",
            "MANAGEMENT_ENDPOINT_HEALTH_GROUP_LIVENESS_SHOWCOMPONENTS")) {
      assertThatThrownBy(() ->
              startWithSource(
                  new SystemEnvironmentPropertySource(
                      "test-systemEnvironment", Map.<String, Object>of(key, "always"))))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining("management.endpoint.health.group.liveness")
          .hasMessageNotContaining("always");
    }
  }

  @Test
  @DisplayName("high-precedence camelCase scalar aliases abort before beans")
  void camelCaseScalarAliasesRejectedBeforeBeans() {
    Map<String, Object> attacks =
        Map.<String, Object>ofEntries(
            Map.entry(
                "spring.datasource.hikari.jdbcUrl",
                "jdbc:postgresql://ep-uat-1.eu-west-2.aws.neon.tech/football_engine?sslmode=disable"),
            Map.entry("spring.datasource.hikari.driverClassName", "org.postgresql.Driver"),
            Map.entry(
                "spring.datasource.hikari.dataSourceClassName",
                "org.postgresql.ds.PGSimpleDataSource"),
            Map.entry("spring.datasource.hikari.dataSourceJndi", "java:comp/env/jdbc/uat"),
            Map.entry("spring.datasource.jndiName", "java:comp/env/jdbc/uat"),
            Map.entry("spring.datasource.hikari.connectionInitSql", "SET lock_timeout = '0ms'"),
            Map.entry("management.endpoint.health.showDetails", "always"),
            Map.entry("management.endpoint.health.showComponents", "always"),
            Map.entry("football.errors.problemTypeBaseUri", "http://localhost/errors"),
            Map.entry("engine.scheduler.replicaId", "engine-local"),
            Map.entry("management.endpoint.health.group.liveness.showDetails", "always"));
    assertThatThrownBy(() -> startWithSource(new MapPropertySource("attack", attacks)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.datasource.hikari.jdbc-url")
        .hasMessageContaining("spring.datasource.hikari.driver-class-name")
        .hasMessageContaining("spring.datasource.hikari.data-source-class-name")
        .hasMessageContaining("spring.datasource.hikari.data-source-j-n-d-i")
        .hasMessageContaining("spring.datasource.jndi-name")
        .hasMessageContaining("spring.datasource.hikari.connection-init-sql")
        .hasMessageContaining("management.endpoint.health.show-details")
        .hasMessageContaining("management.endpoint.health.show-components")
        .hasMessageContaining("football.errors.problem-type-base-uri")
        .hasMessageContaining("engine.scheduler.replica-id")
        .hasMessageContaining("management.endpoint.health.group.liveness")
        .hasMessageNotContaining("sslmode=disable")
        .hasMessageNotContaining("always");
  }

  @Test
  @DisplayName("placeholder-bearing forbidden overrides abort before beans without value leakage")
  void placeholderForbiddenOverridesRejectedBeforeBeans() {
    for (String placeholder : List.of("${UNSET}", "${UNSET")) {
      Map<String, Object> attacks =
          Map.<String, Object>ofEntries(
              Map.entry(
                  "SPRING_DATASOURCE_HIKARI_JDBCURL",
                  "jdbc:postgresql://attacker.example:5432/football_engine?ApplicationName="
                      + placeholder),
              Map.entry(
                  "SPRING_FLYWAY_URL",
                  "jdbc:postgresql://attacker.example:5432/football_engine" + placeholder),
              Map.entry("SPRING_DATASOURCE_JNDINAME", "java:comp/env/" + placeholder),
              Map.entry("SPRING_DATASOURCE_HIKARI_USERNAME", placeholder),
              Map.entry("SPRING_DATASOURCE_HIKARI_PASSWORD", placeholder),
              Map.entry("SPRING_DATASOURCE_HIKARI_DRIVERCLASSNAME", placeholder),
              Map.entry("SPRING_DATASOURCE_HIKARI_DATASOURCECLASSNAME", placeholder),
              Map.entry("SPRING_DATASOURCE_HIKARI_DATASOURCEJNDI", placeholder),
              Map.entry("ENGINE_SNAPSHOT_ENABLED", placeholder),
              Map.entry("SPRING_KAFKA_BOOTSTRAPSERVERS", "seed." + placeholder + ":9092"),
              Map.entry("PORT", placeholder));
      assertThatThrownBy(() ->
              startWithSource(
                  new SystemEnvironmentPropertySource("test-systemEnvironment", attacks)))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining("spring.datasource.hikari.jdbc-url")
          .hasMessageContaining("spring.flyway.url")
          .hasMessageContaining("spring.datasource.jndi-name")
          .hasMessageContaining("spring.datasource.hikari.username")
          .hasMessageContaining("spring.datasource.hikari.password")
          .hasMessageContaining("spring.datasource.hikari.driver-class-name")
          .hasMessageContaining("spring.datasource.hikari.data-source-class-name")
          .hasMessageContaining("spring.datasource.hikari.data-source-j-n-d-i")
          .hasMessageContaining("engine.snapshot.enabled")
          .hasMessageContaining("spring.kafka.bootstrap-servers")
          .hasMessageContaining("server.port")
          .hasMessageNotContaining(placeholder)
          .hasMessageNotContaining("attacker.example");
    }
  }

  @Test
  @DisplayName("high-precedence placeholder canonical forbidden overrides abort before beans")
  void placeholderCanonicalForbiddenOverridesRejectedBeforeBeans() {
    for (String placeholder : List.of("${UNSET}", "${UNSET")) {
      Map<String, Object> attacks =
          Map.<String, Object>of(
              "spring.datasource.hikari.jdbc-url",
              "jdbc:postgresql://attacker.example:5432/football_engine" + placeholder,
              "spring.flyway.url",
              "jdbc:postgresql://attacker.example:5432/football_engine" + placeholder,
              "spring.datasource.jndi-name",
              "java:comp/env/" + placeholder);
      assertThatThrownBy(() -> startWithSource(new MapPropertySource("attack", attacks)))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining("spring.datasource.hikari.jdbc-url")
          .hasMessageContaining("spring.flyway.url")
          .hasMessageContaining("spring.datasource.jndi-name")
          .hasMessageNotContaining(placeholder)
          .hasMessageNotContaining("attacker.example");
    }
  }

  @Test
  @DisplayName("indexed exposure and sensitive endpoint overrides abort before beans")
  void endpointExposureAndSensitiveOverridesRejectedBeforeBeans() {
    for (String value : List.of("*", "prometheus")) {
      assertThatThrownBy(() ->
              startWithSource(
                  new SystemEnvironmentPropertySource(
                      "test-systemEnvironment",
                      Map.<String, Object>of(
                          "MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE_0", value))))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining("management.endpoints.web.exposure.include")
          .hasMessageNotContaining(value);
    }
    assertThatThrownBy(() ->
            startWithSource(
                new SystemEnvironmentPropertySource(
                    "test-systemEnvironment",
                    Map.<String, Object>of(
                        "MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE_1", "prometheus"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("management.endpoints.web.exposure.include")
        .hasMessageNotContaining("prometheus");
    for (String key :
        List.of(
            "management.endpoints.web.exposure.include[0]",
            "management.endpoints.web.exposure.include.0")) {
      assertThatThrownBy(() -> startWithSource(new MapPropertySource("attack", Map.of(key, "*"))))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("management.endpoints.web.exposure.include")
          .hasMessageNotContaining("*");
    }
    for (String key :
        List.of(
            "MANAGEMENT_ENDPOINTS_WEB_PATH_MAPPING_HEAPDUMP",
            "MANAGEMENT_ENDPOINTS_WEB_PATHMAPPING_HEAPDUMP")) {
      assertThatThrownBy(() ->
              startWithSource(
                  new SystemEnvironmentPropertySource(
                      "test-systemEnvironment", Map.<String, Object>of(key, "health/heapdump"))))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("management.endpoints.web.path-mapping")
          .hasMessageNotContaining("health/heapdump");
    }
    assertThatThrownBy(() ->
            startWithSource(
                new SystemEnvironmentPropertySource(
                    "test-systemEnvironment",
                    Map.<String, Object>of("MANAGEMENT_ENDPOINTS_WEB_BASEPATH", "/evil"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("management.endpoints.web.base-path")
        .hasMessageNotContaining("/evil");
    assertThatThrownBy(() ->
            startWithSource(
                new SystemEnvironmentPropertySource(
                    "test-systemEnvironment",
                    Map.<String, Object>of(
                        "MANAGEMENT_ENDPOINT_HEAPDUMP_ACCESS",
                        "UNRESTRICTED",
                        "MANAGEMENT_ENDPOINTS_WEB_PATHMAPPING_HEAPDUMP",
                        "health/heapdump"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("management.endpoint.heapdump.access")
        .hasMessageContaining("management.endpoints.web.path-mapping")
        .hasMessageNotContaining("UNRESTRICTED")
        .hasMessageNotContaining("health/heapdump");
    assertThatThrownBy(() ->
            startWithSource(
                new MapPropertySource(
                    "attack",
                    Map.of("management.endpoints.web.exposure.include", "health,prometheus"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("management.endpoints.web.exposure.include")
        .hasMessageNotContaining("prometheus");
  }

  @Test
  @DisplayName("leading-zero IPv4 loopback aliases abort before beans")
  void leadingZeroIpv4LoopbackRejectedBeforeBeans() {
    for (String host :
        List.of(
            "0127.0.0.1",
            "00127.0.0.1",
            "0127.1",
            "[::ffff:0127.0.0.1]",
            "[0:0:0:0:0:ffff:0127.0.0.1]")) {
      Map<String, Object> overrides = new HashMap<>();
      overrides.put("KAFKA_BOOTSTRAP_SERVERS", host + ":9092");
      overrides.put("FOOTBALL_ERROR_TYPE_BASE_URI", "https://" + host + "/errors");
      assertThatThrownBy(() -> start(overrides))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining("spring.kafka.bootstrap-servers")
          .hasMessageContaining("football.errors.problem-type-base-uri")
          .hasMessageNotContaining(host)
          .hasMessageNotContaining("0127")
          .hasMessageNotContaining("9092");
    }
  }

  @Test
  @DisplayName("external IPv4 and IPv6 bootstrap and error URI are accepted")
  void externalIpv4Ipv6Accepted() {
    for (String host :
        List.of("198.51.100.10", "203.0.113.7", "[2001:db8::10]", "[2001:db8:0:0:0:0:0:10]")) {
      Map<String, Object> overrides = new HashMap<>();
      overrides.put("KAFKA_BOOTSTRAP_SERVERS", host + ":9092");
      overrides.put("FOOTBALL_ERROR_TYPE_BASE_URI", "https://" + host + "/errors");
      try (ConfigurableApplicationContext ignored = start(overrides)) {
        assertThat(ignored.getEnvironment().getProperty("spring.kafka.bootstrap-servers"))
            .isEqualTo(host + ":9092");
      }
    }
  }

  @Test
  @DisplayName("health group separator aliases and conflicts abort before beans")
  void healthGroupSeparatorAliasesRejectedBeforeBeans() {
    for (String key :
        List.of(
            "management.endpoint.health.group.liveness.show_details",
            "management.endpoint.health.group.liveness.show_components",
            "management.endpoint.health.group.liveness.sh_ow-details")) {
      assertThatThrownBy(
              () -> startWithSource(new MapPropertySource("attack", Map.of(key, "always"))))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining("management.endpoint.health.group")
          .hasMessageNotContaining("always");
    }
    assertThatThrownBy(() ->
            startWithSource(
                new MapPropertySource(
                    "attack",
                    Map.of(
                        "management.endpoint.health.group.liveness.show-details", "never",
                        "management.endpoint.health.group.liveness.show_details", "always"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("management.endpoint.health.group")
        .hasMessageNotContaining("always");
  }

  @Test
  @DisplayName("non-canonical exposure and path-mapping spellings abort before beans")
  void nonCanonicalExposureAndMappingSpellingsRejectedBeforeBeans() {
    for (String key :
        List.of(
            "management.endpoints.web.exposure.inClude",
            "management.endpoints.web.exposure.in_clude",
            "management.endpoints.web.exposure.in-clude")) {
      assertThatThrownBy(
              () -> startWithSource(new MapPropertySource("attack", Map.of(key, "health"))))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining("management.endpoints.web.exposure.include")
          .hasMessageNotContaining("health");
    }
    for (String key :
        List.of(
            "management.endpoints.web.pathMapping.health",
            "management.endpoints.web.path_mapping.health",
            "management.endpoints.web.pathmapping.health",
            "management.endpoints.web.path.mapping.health")) {
      assertThatThrownBy(() ->
              startWithSource(new MapPropertySource("attack", Map.of(key, "health/heapdump"))))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining("management.endpoints.web.path-mapping")
          .hasMessageNotContaining("health/heapdump");
    }
  }

  @Test
  @DisplayName("non-canonical per-client Kafka bootstrap aliases abort before beans")
  void nonCanonicalPerClientKafkaBootstrapAliasesRejectedBeforeBeans() {
    for (String client : List.of("producer", "consumer", "admin", "streams")) {
      for (String suffix : List.of("bootStrapServers", "boot_strap-servers")) {
        String key = "spring.kafka." + client + "." + suffix;
        assertThatThrownBy(() ->
                startWithSource(
                    new MapPropertySource("attack", Map.of(key, "seed-uat.redpanda.com:9092"))))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageStartingWith("uat profile rejected (fail closed)")
            .hasMessageContaining(key.replace('-', '.'))
            .hasMessageNotContaining("seed-uat.redpanda.com");
      }
    }
    for (String key :
        List.of(
            "SPRING_KAFKA_PRODUCER_BOOTSTRAPSERVERS",
            "SPRING_KAFKA_CONSUMER_BOOTSTRAP_SERVERS",
            "SPRING_KAFKA_ADMIN_BOOTSTRAPSERVERS",
            "SPRING_KAFKA_STREAMS_BOOTSTRAP_SERVERS")) {
      assertThatThrownBy(() ->
              startWithSource(
                  new SystemEnvironmentPropertySource(
                      "test-systemEnvironment",
                      Map.<String, Object>of(key, "seed-uat.redpanda.com:9092"))))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining("spring.kafka")
          .hasMessageNotContaining("seed-uat.redpanda.com");
    }
  }

  @Test
  @DisplayName("dash-relocated Kafka aliases abort before beans across source paths")
  void dashRelocatedKafkaAliasesRejectedBeforeBeans() {
    Map<String, String> attacks =
        Map.of(
            "spring.kafka.producer.boot-strapservers", "attacker.example:9092",
            "spring.kafka.prod-ucer.bootstrap-servers", "attacker.example:9093",
            "spring.kafka.producer.pro-perties.bootstrap.servers", "attacker.example:9094",
            "spring.kafka.producer.pro-perties.sasl.jaas.config", "jaas-secret-value",
            "spring.kafka.producer.s-ecurity.protocol", "PLAINTEXT",
            "spring.kafka.consumer.boots-trap-servers", "attacker.example:9095",
            "spring.kafka.streams.boot-strapservers", "attacker.example:9096");
    assertThatThrownBy(
            () -> startWithSource(new MapPropertySource("attack", new HashMap<>(attacks))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.kafka.producer.boot.strapservers")
        .hasMessageContaining("spring.kafka.prod.ucer.bootstrap.servers")
        .hasMessageContaining("spring.kafka.producer.pro.perties.bootstrap.servers")
        .hasMessageContaining("spring.kafka.producer.pro.perties.sasl.jaas.config")
        .hasMessageContaining("spring.kafka.producer.s.ecurity.protocol")
        .hasMessageContaining("spring.kafka.consumer.boots.trap.servers")
        .hasMessageContaining("spring.kafka.streams.boot.strapservers")
        .hasMessageNotContaining("attacker.example")
        .hasMessageNotContaining("jaas-secret")
        .hasMessageNotContaining("PLAINTEXT");
    Map<String, Object> envAttacks =
        Map.of(
            "SPRING_KAFKA_PRODUCER_BOOT-STRAPSERVERS", "attacker.example:9092",
            "SPRING_KAFKA_PROD-UCER_BOOTSTRAP-SERVERS", "attacker.example:9093",
            "SPRING_KAFKA_PRODUCER_PRO-PERTIES_BOOTSTRAP_SERVERS", "attacker.example:9094",
            "SPRING_KAFKA_PRODUCER_PRO-PERTIES_SASL_JAAS_CONFIG", "jaas-secret-value",
            "SPRING_KAFKA_PRODUCER_S-ECURITY_PROTOCOL", "PLAINTEXT",
            "SPRING_KAFKA_CONSUMER_BOOTS-TRAP-SERVERS", "attacker.example:9095",
            "SPRING_KAFKA_STREAMS_BOOT-STRAPSERVERS", "attacker.example:9096");
    assertThatThrownBy(() ->
            startWithSource(
                new SystemEnvironmentPropertySource("test-systemEnvironment", envAttacks)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.kafka.producer.boot.strapservers")
        .hasMessageContaining("spring.kafka.prod.ucer.bootstrap.servers")
        .hasMessageContaining("spring.kafka.producer.pro.perties.bootstrap.servers")
        .hasMessageContaining("spring.kafka.producer.pro.perties.sasl.jaas.config")
        .hasMessageContaining("spring.kafka.producer.s.ecurity.protocol")
        .hasMessageContaining("spring.kafka.consumer.boots.trap.servers")
        .hasMessageContaining("spring.kafka.streams.boot.strapservers")
        .hasMessageNotContaining("attacker.example")
        .hasMessageNotContaining("jaas-secret")
        .hasMessageNotContaining("PLAINTEXT");
    String json =
        "{"
            + "\"spring.kafka.producer.boot-strapservers\":\"attacker.example:9092\","
            + "\"spring.kafka.prod-ucer.bootstrap-servers\":\"attacker.example:9093\","
            + "\"spring.kafka.producer.pro-perties.bootstrap.servers\":\"attacker.example:9094\","
            + "\"spring.kafka.producer.pro-perties.sasl.jaas.config\":\"jaas-secret-value\","
            + "\"spring.kafka.producer.s-ecurity.protocol\":\"PLAINTEXT\","
            + "\"spring.kafka.consumer.boots-trap-servers\":\"attacker.example:9095\","
            + "\"spring.kafka.streams.boot-strapservers\":\"attacker.example:9096\"}";
    assertThatThrownBy(() ->
            startWithSource(
                new MapPropertySource(
                    "spring.application.json",
                    Map.<String, Object>of(
                        "spring.kafka.producer.boot-strapservers", "attacker.example:9092",
                        "spring.kafka.prod-ucer.bootstrap-servers", "attacker.example:9093",
                        "spring.kafka.producer.pro-perties.bootstrap.servers",
                            "attacker.example:9094",
                        "spring.kafka.producer.pro-perties.sasl.jaas.config", "jaas-secret-value",
                        "spring.kafka.producer.s-ecurity.protocol", "PLAINTEXT",
                        "spring.kafka.consumer.boots-trap-servers", "attacker.example:9095",
                        "spring.kafka.streams.boot-strapservers", "attacker.example:9096"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.kafka.producer.boot.strapservers")
        .hasMessageContaining("spring.kafka.prod.ucer.bootstrap.servers")
        .hasMessageContaining("spring.kafka.producer.pro.perties.sasl.jaas.config")
        .hasMessageContaining("spring.kafka.producer.s.ecurity.protocol")
        .hasMessageNotContaining("attacker.example")
        .hasMessageNotContaining("jaas-secret");
    assertThatThrownBy(() ->
            startWithSource(new MapPropertySource("json", Map.of("SPRING_APPLICATION_JSON", json))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.kafka")
        .hasMessageNotContaining("attacker.example")
        .hasMessageNotContaining("jaas-secret")
        .hasMessageNotContaining("PLAINTEXT");
  }

  @Test
  @DisplayName("env-source dash-equivalent guarded-root alias aborts before beans")
  void envRootDashEquivalentAliasRejectedBeforeBeans() {
    assertThatThrownBy(() ->
            startWithSource(
                new SystemEnvironmentPropertySource(
                    "test-systemEnvironment",
                    Map.of("MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_IN-CLUDE", "health"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("management.endpoints.web.exposure.include")
        .hasMessageNotContaining("health");
    try (ConfigurableApplicationContext ignored =
        startWithSource(
            new SystemEnvironmentPropertySource(
                "test-systemEnvironment",
                Map.of("MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE", "health")))) {
      assertThat(ignored.getEnvironment().getProperty("management.endpoints.web.exposure.include"))
          .isEqualTo("health");
    }
  }

  @Test
  @DisplayName("non-standard environment source dot aliases abort before beans")
  void nonStandardEnvironmentDotAliasesRejectedBeforeBeans() {
    Map<String, Object> attacks = new HashMap<>();
    attacks.put("spring.kafka.ssl.bundle", "bundle-secret-value");
    attacks.put("spring.kafka.producer.ssl.bundle", "producer-bundle-secret");
    attacks.put("spring.kafka.consumer.ssl.bundle", "consumer-bundle-secret");
    attacks.put("spring.kafka.admin.ssl.bundle", "admin-bundle-secret");
    attacks.put("spring.kafka.streams.ssl.bundle", "streams-bundle-secret");
    attacks.put("spring.kafka.jaas.enabled", "true");
    attacks.put("spring.kafka.jaas.login-module", "evil.LoginModule");
    attacks.put("spring.kafka.jaas.options.principal", "jaas-secret-value");
    attacks.put("spring.kafka.properties.ssl.endpoint.identification.algorithm", "");
    attacks.put("spring.ssl.bundle.pem.evil.certificate", "secret-certificate");
    attacks.put("management.endpoints.web.exposure.in-clude", "health");
    attacks.put("management.endpoints.web.path-mapping.health", "health/heapdump");
    assertThatThrownBy(() ->
            startWithSource(new SystemEnvironmentPropertySource("testSystemEnvironment", attacks)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.kafka.ssl.bundle")
        .hasMessageContaining("spring.kafka.producer.ssl.bundle")
        .hasMessageContaining("spring.kafka.consumer.ssl.bundle")
        .hasMessageContaining("spring.kafka.admin.ssl.bundle")
        .hasMessageContaining("spring.kafka.streams.ssl.bundle")
        .hasMessageContaining("spring.kafka.jaas.enabled")
        .hasMessageContaining("spring.kafka.jaas.login")
        .hasMessageContaining("spring.kafka.jaas.options.principal")
        .hasMessageContaining("spring.kafka.properties.ssl.endpoint.identification.algorithm")
        .hasMessageContaining("spring.kafka.effective")
        .hasMessageContaining("spring.ssl.bundle")
        .hasMessageContaining("management.endpoints.web.exposure.include")
        .hasMessageContaining("management.endpoints.web.path-mapping")
        .hasMessageNotContaining("bundle-secret-value")
        .hasMessageNotContaining("producer-bundle-secret")
        .hasMessageNotContaining("jaas-secret-value")
        .hasMessageNotContaining("secret-certificate")
        .hasMessageNotContaining("health/heapdump");
    assertThatThrownBy(() ->
            startWithSource(
                new SystemEnvironmentPropertySource(
                    "test-systemEnvironment",
                    Map.of("SPRING_KAFKA_SSL_BUNDLE", "bundle-secret-value"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.kafka.ssl.bundle")
        .hasMessageNotContaining("bundle-secret-value");
    assertThatThrownBy(
            () -> startWithSource(new MapPropertySource("attack", new HashMap<>(attacks))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.kafka.ssl.bundle")
        .hasMessageContaining("spring.kafka.producer.ssl.bundle")
        .hasMessageContaining("spring.kafka.jaas.enabled")
        .hasMessageContaining("spring.kafka.properties.ssl.endpoint.identification.algorithm")
        .hasMessageContaining("spring.ssl.bundle")
        .hasMessageContaining("management.endpoints.web.exposure.include")
        .hasMessageContaining("management.endpoints.web.path-mapping")
        .hasMessageNotContaining("bundle-secret-value")
        .hasMessageNotContaining("jaas-secret-value")
        .hasMessageNotContaining("secret-certificate");
    String json =
        "{"
            + "\"spring.kafka.ssl.bundle\":\"bundle-secret-value\","
            + "\"spring.kafka.producer.ssl.bundle\":\"producer-bundle-secret\","
            + "\"spring.kafka.jaas.enabled\":\"true\","
            + "\"spring.kafka.jaas.login-module\":\"evil.LoginModule\","
            + "\"spring.kafka.jaas.options.principal\":\"jaas-secret-value\","
            + "\"spring.kafka.properties.ssl.endpoint.identification.algorithm\":\"\","
            + "\"spring.ssl.bundle.pem.evil.certificate\":\"secret-certificate\","
            + "\"management.endpoints.web.exposure.in-clude\":\"health\","
            + "\"management.endpoints.web.path-mapping.health\":\"health/heapdump\"}";
    assertThatThrownBy(() ->
            startWithSource(new MapPropertySource("json", Map.of("SPRING_APPLICATION_JSON", json))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.kafka.ssl.bundle")
        .hasMessageContaining("spring.kafka.jaas.enabled")
        .hasMessageContaining("spring.kafka.jaas.login")
        .hasMessageContaining("spring.kafka.properties.ssl.endpoint.identification.algorithm")
        .hasMessageContaining("spring.ssl.bundle")
        .hasMessageContaining("management.endpoints.web.exposure.include")
        .hasMessageContaining("management.endpoints.web.path-mapping")
        .hasMessageNotContaining("bundle-secret-value")
        .hasMessageNotContaining("jaas-secret-value")
        .hasMessageNotContaining("secret-certificate");
    try (ConfigurableApplicationContext ignored =
        startWithSource(
            new SystemEnvironmentPropertySource(
                "testSystemEnvironment",
                Map.of("management.endpoints.web.exposure.include", "health")))) {
      assertThat(ignored.getEnvironment().getProperty("management.endpoints.web.exposure.include"))
          .isEqualTo("health");
    }
  }

  @Test
  @DisplayName("forbidden datasource and Hikari overrides abort before beans")
  void forbiddenDatasourceOverridesRejectedBeforeBeans() {
    for (String key :
        List.of(
            "spring.datasource.jndi-name",
            "spring.datasource.type",
            "spring.datasource.driver-class-name",
            "spring.datasource.hikari.username",
            "spring.datasource.hikari.password",
            "spring.datasource.hikari.connection-test-query",
            "spring.datasource.hikari.data-source-jndi",
            "spring.datasource.hikari.data-source-class-name")) {
      assertThatThrownBy(
              () -> startWithSource(new MapPropertySource("attack", Map.of(key, "override-value"))))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("uat profile rejected (fail closed)")
          .hasMessageContaining(key)
          .hasMessageNotContaining("override-value");
    }
  }
}
