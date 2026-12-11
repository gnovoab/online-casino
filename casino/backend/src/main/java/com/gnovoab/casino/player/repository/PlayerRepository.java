package com.gnovoab.casino.player.repository;

import com.gnovoab.casino.player.domain.Player;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PlayerRepository extends JpaRepository<Player, UUID> {

  @Query(
      "SELECT p FROM Player p WHERE LOWER(p.email) = LOWER(:identifier) "
          + "OR LOWER(p.username) = LOWER(:identifier)")
  Optional<Player> findByEmailOrUsernameIgnoreCase(@Param("identifier") String identifier);

  /**
   * Loads the player under a row lock. Lock order across the auth flows is: players row first, then
   * refresh_tokens rows.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT p FROM Player p WHERE p.id = :id")
  Optional<Player> findByIdForUpdate(@Param("id") UUID id);
}
