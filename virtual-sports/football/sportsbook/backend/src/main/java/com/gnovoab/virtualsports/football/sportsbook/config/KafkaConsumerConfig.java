package com.gnovoab.virtualsports.football.sportsbook.config;

import com.gnovoab.virtualsports.football.sportsbook.feed.FeedMetrics;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRetryScheduler;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedErrorHandler;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedPartitionController;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Feed consumer container config: manual acknowledgment strictly after the DB commit and a
 * bounded-backoff partition pause/resume error handler that never skips offsets on transient
 * failures.
 */
@Configuration
@EnableScheduling
public class KafkaConsumerConfig {

  @Bean
  public ConsumerFactory<String, String> feedConsumerFactory(KafkaProperties kafkaProperties) {
    return new DefaultKafkaConsumerFactory<>(kafkaProperties.buildConsumerProperties());
  }

  @Bean
  public FeedErrorHandler feedErrorHandler(
      FeedPartitionController partitionController,
      FeedMetrics feedMetrics,
      FeedRetryScheduler retryScheduler) {
    return new FeedErrorHandler(partitionController, feedMetrics, retryScheduler);
  }

  @Bean
  public ConcurrentKafkaListenerContainerFactory<String, String> feedKafkaListenerContainerFactory(
      ConsumerFactory<String, String> feedConsumerFactory, FeedErrorHandler feedErrorHandler) {
    ConcurrentKafkaListenerContainerFactory<String, String> factory =
        new ConcurrentKafkaListenerContainerFactory<>();
    factory.setConsumerFactory(feedConsumerFactory);
    factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
    factory.getContainerProperties().setPauseImmediate(true);
    factory.setCommonErrorHandler(feedErrorHandler);
    return factory;
  }
}
