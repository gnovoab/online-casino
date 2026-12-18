package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;

@SuppressWarnings("NullAway")
class KafkaFeedPartitionControllerTest {

  @Test
  void pausesAndResumesListenerContainerPartition() {
    ObjectProvider<KafkaListenerEndpointRegistry> provider = mock(ObjectProvider.class);
    KafkaListenerEndpointRegistry registry = mock(KafkaListenerEndpointRegistry.class);
    MessageListenerContainer container = mock(MessageListenerContainer.class);
    when(provider.getIfAvailable()).thenReturn(registry);
    when(registry.getListenerContainer("football-feed-consumer")).thenReturn(container);
    KafkaFeedPartitionController controller = new KafkaFeedPartitionController(provider);
    controller.pause("vs.soccer.match-events.v1", 2);
    controller.resume("vs.soccer.match-events.v1", 2);
    verify(container).pausePartition(new TopicPartition("vs.soccer.match-events.v1", 2));
    verify(container).resumePartition(new TopicPartition("vs.soccer.match-events.v1", 2));
  }

  @Test
  void missingRegistryOrContainerIsNoOp() {
    ObjectProvider<KafkaListenerEndpointRegistry> emptyProvider = mock(ObjectProvider.class);
    new KafkaFeedPartitionController(emptyProvider).pause("t", 0);
    ObjectProvider<KafkaListenerEndpointRegistry> provider = mock(ObjectProvider.class);
    KafkaListenerEndpointRegistry registry = mock(KafkaListenerEndpointRegistry.class);
    when(provider.getIfAvailable()).thenReturn(registry);
    assertThat(new KafkaFeedPartitionController(provider)).isNotNull();
    new KafkaFeedPartitionController(provider).resume("t", 0);
  }
}
