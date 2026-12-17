package com.gnovoab.virtualsports.football.engine.infrastructure.outbox;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelay;
import com.gnovoab.virtualsports.football.engine.outbox.RelayResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("KafkaOutboxRelayRunner — poll invocation and failure containment")
class KafkaOutboxRelayRunnerTest {

  @Test
  @DisplayName("poll delegates and contains failed batch results and runtime exceptions")
  void pollDelegatesAndContainsFailures() {
    OutboxRelay relay = mock(OutboxRelay.class);
    when(relay.relayPending())
        .thenReturn(RelayResult.of(0, 1))
        .thenReturn(RelayResult.of(1, 0))
        .thenThrow(new IllegalStateException("boom"));
    KafkaOutboxRelayRunner runner = new KafkaOutboxRelayRunner(relay);

    runner.poll();
    runner.poll();
    runner.poll();

    verify(relay, times(3)).relayPending();
  }
}
