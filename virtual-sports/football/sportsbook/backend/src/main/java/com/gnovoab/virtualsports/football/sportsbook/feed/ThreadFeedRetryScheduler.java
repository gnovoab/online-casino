package com.gnovoab.virtualsports.football.sportsbook.feed;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/** Daemon single-thread scheduler that resumes paused consumer partitions after backoff. */
@Component
public class ThreadFeedRetryScheduler implements FeedRetryScheduler, DisposableBean {

  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "feed-retry-resumer");
        thread.setDaemon(true);
        return thread;
      });

  @Override
  public void schedule(Duration delay, Runnable task) {
    long millis = Math.max(0L, delay.toMillis());
    executor.schedule(task, millis, TimeUnit.MILLISECONDS);
  }

  @Override
  public void destroy() {
    executor.shutdownNow();
  }
}
