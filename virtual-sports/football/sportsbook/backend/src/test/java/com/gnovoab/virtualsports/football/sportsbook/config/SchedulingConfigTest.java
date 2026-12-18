package com.gnovoab.virtualsports.football.sportsbook.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@SuppressWarnings("NullAway")
class SchedulingConfigTest {

  @Test
  void dedicatedSchedulerPoolRunsOtherWorkersWhileOneBlocks() throws Exception {
    assertThat(SchedulingConfig.SCHEDULER_POOL_SIZE).isGreaterThanOrEqualTo(6);
    TaskScheduler scheduler = new SchedulingConfig().taskScheduler();
    try {
      CountDownLatch blocked = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      scheduler.schedule(
          () -> {
            blocked.countDown();
            try {
              release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
              Thread.currentThread().interrupt();
            }
          },
          Instant.now());
      assertThat(blocked.await(2, TimeUnit.SECONDS)).isTrue();
      CountDownLatch otherWorker = new CountDownLatch(1);
      scheduler.schedule(otherWorker::countDown, Instant.now());
      assertThat(otherWorker.await(2, TimeUnit.SECONDS)).isTrue();
      release.countDown();
    } finally {
      if (scheduler instanceof ThreadPoolTaskScheduler pool) {
        pool.shutdown();
      }
    }
  }
}
