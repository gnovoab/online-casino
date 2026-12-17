package com.gnovoab.virtualsports.football.sportsbook.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
@ConditionalOnProperty(name = "football.kafka.topics.auto-create", havingValue = "true")
public class KafkaTopicConfig {

  public static final String MATCH_EVENTS_TOPIC = "vs.soccer.match-events.v1";
  public static final String DLQ_TOPIC = "vs.soccer.sportsbook.dlq.v1";

  @Bean
  public NewTopic dlqTopic(
      @Value("${football.kafka.dlq.partitions:6}") int partitions,
      @Value("${football.kafka.dlq.retention-ms:604800000}") long retentionMs) {
    return TopicBuilder.name(DLQ_TOPIC)
        .partitions(partitions)
        .config("cleanup.policy", "delete")
        .config("retention.ms", Long.toString(retentionMs))
        .build();
  }
}
