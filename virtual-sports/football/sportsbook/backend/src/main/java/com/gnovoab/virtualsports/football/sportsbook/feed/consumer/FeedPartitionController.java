package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

/** Pauses/resumes Kafka partitions without committing or skipping offsets. */
public interface FeedPartitionController {

  void pause(String topic, int partition);

  void resume(String topic, int partition);
}
