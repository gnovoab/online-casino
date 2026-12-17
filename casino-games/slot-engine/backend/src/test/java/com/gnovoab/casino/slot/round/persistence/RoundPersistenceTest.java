package com.gnovoab.casino.slot.round.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.slot.round.RoundStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

@DisplayName("RoundPersistence — creation retry/same-key race branches and lease guard")
class RoundPersistenceTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");
  private static final UUID PLAYER = UUID.randomUUID();
  private static final String GAME = "classic-3reel";
  private static final String HASH = "a".repeat(64);

  private GameRoundRepository repository;
  private JdbcTemplate jdbcTemplate;
  private RoundPersistence persistence;

  @BeforeEach
  void setUp() {
    repository = mock(GameRoundRepository.class);
    jdbcTemplate = mock(JdbcTemplate.class);
    persistence = new RoundPersistence(repository, new NoopTransactionManager(), jdbcTemplate);
  }

  private static GameRoundEntity initiated(String key) {
    return GameRoundEntity.newInitiated(
        UUID.randomUUID(),
        PLAYER,
        GAME,
        key,
        HASH,
        20L,
        100L,
        T0,
        T0.plusSeconds(120),
        "handler-1",
        UUID.randomUUID());
  }

  private RoundCreationDecision create(String key) {
    return persistence.createOrLookup(
        PLAYER,
        GAME,
        key,
        HASH,
        20L,
        100L,
        T0,
        T0.plusSeconds(120),
        "handler-1",
        UUID.randomUUID());
  }

  @Test
  @DisplayName("Returns Existing from the transaction decision when the idempotency key exists")
  void returnsExistingDecision() {
    GameRoundEntity existing = initiated("idem-key-0001");
    when(repository.findByPlayerIdAndGameIdAndClientIdempotencyKey(PLAYER, GAME, "idem-key-0001"))
        .thenReturn(Optional.of(existing));

    RoundCreationDecision decision = create("idem-key-0001");

    assertThat(decision).isInstanceOf(RoundCreationDecision.Existing.class);
    assertThat(((RoundCreationDecision.Existing) decision).round().id())
        .isEqualTo(existing.getId());
    verify(repository, never()).saveAndFlush(any());
  }

  @Test
  @DisplayName(
      "Re-queries same key inside the active-list branch and returns Existing when present")
  void rechecksSameKeyInsideActiveBranch() {
    GameRoundEntity active = initiated("other-key-0001");
    GameRoundEntity sameKey = initiated("idem-key-0002");
    when(repository.findByPlayerIdAndGameIdAndClientIdempotencyKey(PLAYER, GAME, "idem-key-0002"))
        .thenReturn(Optional.empty(), Optional.of(sameKey));
    when(repository.findByPlayerIdAndGameIdAndStatusIn(PLAYER, GAME, RoundStatus.ACTIVE_STATES))
        .thenReturn(List.of(active));

    RoundCreationDecision decision = create("idem-key-0002");

    assertThat(decision).isInstanceOf(RoundCreationDecision.Existing.class);
    assertThat(((RoundCreationDecision.Existing) decision).round().id()).isEqualTo(sameKey.getId());
    verify(repository, times(2))
        .findByPlayerIdAndGameIdAndClientIdempotencyKey(PLAYER, GAME, "idem-key-0002");
    verify(repository, never()).saveAndFlush(any());
  }

  @Test
  @DisplayName("Returns ActiveConflict when the active-list branch has no same-key match")
  void returnsActiveConflict() {
    when(repository.findByPlayerIdAndGameIdAndClientIdempotencyKey(PLAYER, GAME, "idem-key-0003"))
        .thenReturn(Optional.empty());
    when(repository.findByPlayerIdAndGameIdAndStatusIn(PLAYER, GAME, RoundStatus.ACTIVE_STATES))
        .thenReturn(List.of(initiated("other-key-0002")));

    RoundCreationDecision decision = create("idem-key-0003");

    assertThat(decision).isInstanceOf(RoundCreationDecision.ActiveConflict.class);
    verify(repository, never()).saveAndFlush(any());
  }

  @Test
  @DisplayName(
      "Catches a concurrent unique-index violation, retries, and returns the next decision")
  void retriesAfterDataIntegrityViolation() {
    GameRoundEntity saved = initiated("idem-key-0004");
    when(repository.findByPlayerIdAndGameIdAndClientIdempotencyKey(PLAYER, GAME, "idem-key-0004"))
        .thenReturn(Optional.empty());
    when(repository.findByPlayerIdAndGameIdAndStatusIn(PLAYER, GAME, RoundStatus.ACTIVE_STATES))
        .thenReturn(List.of());
    when(repository.saveAndFlush(any()))
        .thenThrow(new DataIntegrityViolationException("unique race"))
        .thenReturn(saved);

    RoundCreationDecision decision = create("idem-key-0004");

    assertThat(decision).isInstanceOf(RoundCreationDecision.Created.class);
    assertThat(((RoundCreationDecision.Created) decision).round().id()).isEqualTo(saved.getId());
    verify(repository, times(2)).saveAndFlush(any());
  }

  @Test
  @DisplayName("Exhausts MAX_CREATION_ATTEMPTS on persistent integrity races")
  void exhaustsCreationAttempts() {
    when(repository.findByPlayerIdAndGameIdAndClientIdempotencyKey(PLAYER, GAME, "idem-key-0005"))
        .thenReturn(Optional.empty());
    when(repository.findByPlayerIdAndGameIdAndStatusIn(PLAYER, GAME, RoundStatus.ACTIVE_STATES))
        .thenReturn(List.of());
    when(repository.saveAndFlush(any()))
        .thenThrow(new DataIntegrityViolationException("persistent race"));

    assertThatThrownBy(() -> create("idem-key-0005"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Unable to resolve round creation race");
    verify(repository, times(5)).saveAndFlush(any());
  }

  @Test
  @DisplayName("Lease guard returns false when query result is null and maps positive counts")
  void leaseGuardBranches() {
    UUID roundId = UUID.randomUUID();
    UUID token = UUID.randomUUID();
    when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), any(), any(), any()))
        .thenReturn(null)
        .thenReturn(0)
        .thenReturn(2);

    assertThat(persistence.isLeaseHeld(roundId, token, T0)).isFalse();
    assertThat(persistence.isLeaseHeld(roundId, token, T0)).isFalse();
    assertThat(persistence.isLeaseHeld(roundId, token, T0)).isTrue();
    verify(jdbcTemplate, times(3))
        .queryForObject(anyString(), eq(Integer.class), any(), any(), any());
  }

  private static final class NoopTransactionManager implements PlatformTransactionManager {

    @Override
    public TransactionStatus getTransaction(@Nullable TransactionDefinition definition) {
      return new SimpleTransactionStatus();
    }

    @Override
    public void commit(TransactionStatus status) {}

    @Override
    public void rollback(TransactionStatus status) {}
  }
}
