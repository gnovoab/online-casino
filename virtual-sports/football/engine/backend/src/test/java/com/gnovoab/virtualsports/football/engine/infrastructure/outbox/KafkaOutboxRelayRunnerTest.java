package com.gnovoab.virtualsports.football.engine.infrastructure.outbox;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelay;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelayProperties;
import com.gnovoab.virtualsports.football.engine.outbox.RelayResult;
import com.gnovoab.virtualsports.football.engine.testsupport.MutableClock;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("KafkaOutboxRelayRunner — capped backoff and failure containment")
class KafkaOutboxRelayRunnerTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");

  @Test
  @DisplayName("backs off exponentially, caps the delay, skips suppressed ticks, and resets")
  void backsOffWithCappedDelayAndResetsOnSuccess() {
    OutboxRelay relay = mock(OutboxRelay.class);
    when(relay.relayPending())
        .thenReturn(
            RelayResult.of(0, 1),
            RelayResult.of(0, 1),
            RelayResult.of(0, 1),
            RelayResult.of(0, 1),
            RelayResult.of(0, 1),
            RelayResult.of(1, 0),
            RelayResult.of(1, 0));
    MutableClock clock = new MutableClock(T0);
    KafkaOutboxRelayRunner runner =
        new KafkaOutboxRelayRunner(
            relay, new OutboxRelayProperties(true, 100, 10000, 100, 1000), clock);
    long[] delays = {100, 200, 400, 800, 1000};
    int expectedCalls = 0;

    for (long delay : delays) {
      runner.poll();
      expectedCalls++;
      verify(relay, times(expectedCalls)).relayPending();
      clock.setInstant(clock.instant().plusMillis(delay - 1));
      runner.poll();
      verify(relay, times(expectedCalls)).relayPending();
      clock.setInstant(clock.instant().plusMillis(1));
    }
    runner.poll();
    expectedCalls++;
    verify(relay, times(expectedCalls)).relayPending();
    runner.poll();
    expectedCalls++;
    verify(relay, times(expectedCalls)).relayPending();
  }

  @Test
  @DisplayName("contains runtime exceptions and backs off before the next attempt")
  void containsRuntimeExceptionAndBacksOff() {
    OutboxRelay relay = mock(OutboxRelay.class);
    when(relay.relayPending())
        .thenThrow(new IllegalStateException("boom"))
        .thenReturn(RelayResult.of(0, 0));
    MutableClock clock = new MutableClock(T0);
    KafkaOutboxRelayRunner runner =
        new KafkaOutboxRelayRunner(
            relay, new OutboxRelayProperties(true, 100, 10000, 100, 300), clock);

    runner.poll();
    verify(relay, times(1)).relayPending();
    clock.setInstant(T0.plusMillis(99));
    runner.poll();
    verify(relay, times(1)).relayPending();
    clock.setInstant(T0.plusMillis(100));
    runner.poll();
    verify(relay, times(2)).relayPending();
  }
}
