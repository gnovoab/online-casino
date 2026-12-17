package com.gnovoab.virtualsports.football.sportsbook;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.config.KafkaTopicConfig;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.Config;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.config.ConfigResource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest
@Testcontainers
@DisplayName("Sportsbook Kafka Harness — Testcontainers Kafka + DLQ Topic Provisioning")
class KafkaTopicProvisioningIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Container
  static final KafkaContainer KAFKA =
      new KafkaContainer(DockerImageName.parse("apache/kafka-native:3.8.1"));

  @DynamicPropertySource
  static void kafkaAndFlywayProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    registry.add("spring.kafka.admin.auto-create", () -> "true");
    registry.add("football.kafka.topics.auto-create", () -> "true");
    registry.add("spring.flyway.user", () -> "test");
    registry.add("spring.flyway.password", () -> "test");
  }

  @Test
  @DisplayName("provisions consumer-owned DLQ topic (delete 7d, 6 partitions)")
  void provisionsExpectedSportsbookTopics() throws Exception {
    Map<String, Object> properties = new HashMap<>();
    properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
    properties.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, "15000");
    properties.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, "15000");

    try (AdminClient admin = AdminClient.create(properties)) {
      Map<String, TopicDescription> topics =
          admin
              .describeTopics(List.of(KafkaTopicConfig.DLQ_TOPIC))
              .allTopicNames()
              .get(15, TimeUnit.SECONDS);

      assertThat(topics).containsKey(KafkaTopicConfig.DLQ_TOPIC);
      TopicDescription dlqTopic = Objects.requireNonNull(topics.get(KafkaTopicConfig.DLQ_TOPIC));
      assertThat(dlqTopic.partitions()).hasSize(6);

      ConfigResource resource =
          new ConfigResource(ConfigResource.Type.TOPIC, KafkaTopicConfig.DLQ_TOPIC);
      Map<ConfigResource, Config> configs =
          admin.describeConfigs(List.of(resource)).all().get(15, TimeUnit.SECONDS);
      Map<String, String> values =
          Objects.requireNonNull(configs.get(resource)).entries().stream()
              .collect(Collectors.toMap(ConfigEntry::name, ConfigEntry::value));
      assertThat(values)
          .containsEntry("cleanup.policy", "delete")
          .containsEntry("retention.ms", "604800000");
    }
  }
}
