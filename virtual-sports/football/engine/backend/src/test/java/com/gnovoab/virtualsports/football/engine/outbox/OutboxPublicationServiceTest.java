package com.gnovoab.virtualsports.football.engine.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.outbox.persistence.OutboxEventRepository;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("OutboxPublicationService — relay bookkeeping outcomes and support records")
class OutboxPublicationServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");

  @Test
  @DisplayName("markPublished returns the repository outcome and recordFailure delegates")
  void delegatesPublicationBookkeeping() {
    OutboxEventRepository repository = mock(OutboxEventRepository.class);
    OutboxPublicationService service = new OutboxPublicationService(repository);
    when(repository.markPublished(7L, NOW)).thenReturn(true, false);

    assertThat(service.markPublished(7L, NOW)).isTrue();
    assertThat(service.markPublished(7L, NOW)).isFalse();
    service.recordFailure(9L);
    verify(repository).recordFailure(9L);
  }

  @Test
  @DisplayName("RelayResult factories expose published/failed/leader state")
  void relayResultFactories() {
    assertThat(RelayResult.notLeader()).isEqualTo(new RelayResult(0, 0, false));
    assertThat(RelayResult.of(3, 1)).isEqualTo(new RelayResult(3, 1, true));
  }

  @Test
  @DisplayName("MessageIds.forSelectionResult is deterministic, unique, and validates inputs")
  void selectionResultMessageIds() {
    UUID eventId = UUID.randomUUID();
    UUID home = MessageIds.forSelectionResult(eventId, "HOME");
    UUID homeAgain = MessageIds.forSelectionResult(eventId, "HOME");
    UUID draw = MessageIds.forSelectionResult(eventId, "DRAW");

    assertThat(home).isEqualTo(homeAgain);
    assertThat(home).isNotEqualTo(draw);
    assertThat(MessageIds.forSelectionResult(UUID.randomUUID(), "HOME")).isNotEqualTo(home);
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            MessageIds.forSelectionResult(
                com.gnovoab.virtualsports.football.engine.testsupport.NullValues.nullUuid(),
                "HOME"))
        .isInstanceOf(IllegalArgumentException.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            MessageIds.forSelectionResult(
                eventId,
                com.gnovoab.virtualsports.football.engine.testsupport.NullValues.nullString()))
        .isInstanceOf(IllegalArgumentException.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> MessageIds.forSelectionResult(eventId, " "))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
