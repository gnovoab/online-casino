package com.gnovoab.virtualsports.football.sportsbook.feed;

import java.time.Duration;

/** Scheduler abstraction used to resume paused partitions after bounded backoff. */
public interface FeedRetryScheduler {

  void schedule(Duration delay, Runnable task);
}
