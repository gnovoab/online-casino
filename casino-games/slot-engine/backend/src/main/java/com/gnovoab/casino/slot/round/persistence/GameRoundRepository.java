package com.gnovoab.casino.slot.round.persistence;

import com.gnovoab.casino.slot.round.RoundStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Spring Data JPA repository for {@code game_rounds} reads/inserts. */
public interface GameRoundRepository extends JpaRepository<GameRoundEntity, UUID> {

  Optional<GameRoundEntity> findByPlayerIdAndGameIdAndClientIdempotencyKey(
      UUID playerId, String gameId, String clientIdempotencyKey);

  Optional<GameRoundEntity> findByIdAndPlayerIdAndGameId(UUID id, UUID playerId, String gameId);

  Optional<GameRoundEntity> findFirstByPlayerIdAndGameIdOrderByCreatedAtDescIdDesc(
      UUID playerId, String gameId);

  List<GameRoundEntity> findByPlayerIdAndGameIdAndStatusIn(
      UUID playerId, String gameId, Collection<RoundStatus> statuses);
}
