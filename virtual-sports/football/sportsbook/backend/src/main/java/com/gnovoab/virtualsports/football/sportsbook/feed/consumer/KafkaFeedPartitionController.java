package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import org.apache.kafka.common.TopicPartition;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.stereotype.Component;

/**
 * Production partition pause/resume bridge to the Kafka listener container (ConsumerPausedEvent).
 */
@Component
public class KafkaFeedPartitionController implements FeedPartitionController {

  static final String LISTENER_ID = "football-feed-consumer";

  private final ObjectProvider<KafkaListenerEndpointRegistry> registryProvider;

  public KafkaFeedPartitionController(
      ObjectProvider<KafkaListenerEndpointRegistry> registryProvider) {
    this.registryProvider = registryProvider;
  }

  @Override
  public void pause(String topic, int partition) {
    MessageListenerContainer container = container();
    if (container != null) {
      container.pausePartition(new TopicPartition(topic, partition));
    }
  }

  @Override
  public void resume(String topic, int partition) {
    MessageListenerContainer container = container();
    if (container != null) {
      container.resumePartition(new TopicPartition(topic, partition));
    }
  }

  private @Nullable MessageListenerContainer container() {
    KafkaListenerEndpointRegistry registry = registryProvider.getIfAvailable();
    return registry == null ? null : registry.getListenerContainer(LISTENER_ID);
  }
}
