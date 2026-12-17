package com.gnovoab.virtualsports.football.engine.config;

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
  public static final String CONTROL_TOPIC = "vs.soccer.control.v1";

  @Bean
  public NewTopic matchEventsTopic(
      @Value("${football.kafka.match-events.partitions:6}") int partitions,
      @Value("${football.kafka.match-events.retention-ms:604800000}") long retentionMs) {
    return TopicBuilder.name(MATCH_EVENTS_TOPIC)
        .partitions(partitions)
        .config("cleanup.policy", "delete")
        .config("retention.ms", Long.toString(retentionMs))
        .build();
  }

  @Bean
  public NewTopic controlTopic(@Value("${football.kafka.control.partitions:3}") int partitions) {
    return TopicBuilder.name(CONTROL_TOPIC)
        .partitions(partitions)
        .config("cleanup.policy", "compact")
        .build();
  }
}
