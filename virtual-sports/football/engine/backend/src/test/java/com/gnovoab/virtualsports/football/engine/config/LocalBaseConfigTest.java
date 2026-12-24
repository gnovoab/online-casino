package com.gnovoab.virtualsports.football.engine.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Proves the base {@code application.yml} Kafka protocol plumbing binds locally-safe defaults and
 * stays env-overridable (REQ-FB-004, REQ-FB-032; board #441 local-first runtime).
 */
@DisplayName("Engine base config Kafka security protocol plumbing")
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
}
