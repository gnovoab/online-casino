package com.gnovoab.casino.player.repository;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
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

  @Query(
      "SELECT COUNT(p) > 0 FROM Player p WHERE LOWER(p.email) = LOWER(:email) "
          + "OR LOWER(p.username) = LOWER(:username)")
  boolean existsByEmailOrUsernameIgnoreCase(
      @Param("email") String email, @Param("username") String username);

  /**
   * Loads the player under a row lock. Global lock order across flows is: {@code
   * advisory(identity_hash)} -&gt; {@code players} -&gt; {@code wallets} / {@code self_exclusions}
   * / {@code refresh_tokens} / {@code compliance_audit_logs}.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT p FROM Player p WHERE p.id = :id")
  Optional<Player> findByIdForUpdate(@Param("id") UUID id);

  @Query("SELECT p.status FROM Player p WHERE p.id = :id")
  Optional<PlayerStatus> findStatusById(@Param("id") UUID id);
}
