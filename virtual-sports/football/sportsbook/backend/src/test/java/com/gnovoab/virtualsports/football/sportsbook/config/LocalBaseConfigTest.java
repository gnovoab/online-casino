package com.gnovoab.virtualsports.football.sportsbook.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Proves the base {@code application.yml} Kafka protocol and player-auth audience plumbing bind
 * locally-safe defaults and stay env-overridable (REQ-FB-004, REQ-FB-016, REQ-FB-032; board #441
 * local-first runtime).
 */
@DisplayName("Sportsbook base config Kafka protocol and audience plumbing")
class LocalBaseConfigTest {

  private static ApplicationContextRunner runner() {
    return new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer());
  }

  @Test
  @DisplayName("KAFKA_SECURITY_PROTOCOL defaults to PLAINTEXT for admin/producer/consumer")
  void kafkaProtocolDefaultsToPlaintext() {
    runner()
        .run(context -> {
          assertThat(context).hasNotFailed();
          KafkaProperties kafka =
              Binder.get(context.getEnvironment())
                  .bindOrCreate("spring.kafka", KafkaProperties.class);
          assertThat(kafka.getProperties()).containsEntry("security.protocol", "PLAINTEXT");
          assertThat(kafka.buildAdminProperties()).containsEntry("security.protocol", "PLAINTEXT");
          assertThat(kafka.buildProducerProperties())
              .containsEntry("security.protocol", "PLAINTEXT");
          assertThat(kafka.buildConsumerProperties())
              .containsEntry("security.protocol", "PLAINTEXT");
        });
  }

  @Test
  @DisplayName("KAFKA_SECURITY_PROTOCOL overrides the default for all clients")
  void kafkaProtocolEnvOverridesBaseConfig() {
    runner()
        .withPropertyValues("KAFKA_SECURITY_PROTOCOL=SASL_SSL")
        .run(context -> {
          assertThat(context).hasNotFailed();
          KafkaProperties kafka =
              Binder.get(context.getEnvironment())
                  .bindOrCreate("spring.kafka", KafkaProperties.class);
          assertThat(kafka.getProperties()).containsEntry("security.protocol", "SASL_SSL");
          assertThat(kafka.buildAdminProperties()).containsEntry("security.protocol", "SASL_SSL");
          assertThat(kafka.buildProducerProperties())
              .containsEntry("security.protocol", "SASL_SSL");
          assertThat(kafka.buildConsumerProperties())
              .containsEntry("security.protocol", "SASL_SSL");
        });
  }

  @Test
  @DisplayName("football.auth.audience defaults to casino-api")
  void audienceDefaultsToCasinoApi() {
    runner()
        .run(context -> {
          assertThat(context).hasNotFailed();
          AuthProperties auth =
              Binder.get(context.getEnvironment())
                  .bindOrCreate("football.auth", AuthProperties.class);
          assertThat(auth.audience()).isEqualTo("casino-api");
        });
  }

  @Test
  @DisplayName("CASINO_JWT_AUDIENCE overrides football.auth.audience")
  void audienceEnvOverridesBaseConfig() {
    runner()
        .withPropertyValues("CASINO_JWT_AUDIENCE=local-audience")
        .run(context -> {
          assertThat(context).hasNotFailed();
          AuthProperties auth =
              Binder.get(context.getEnvironment())
                  .bindOrCreate("football.auth", AuthProperties.class);
          assertThat(auth.audience()).isEqualTo("local-audience");
        });
  }
}
