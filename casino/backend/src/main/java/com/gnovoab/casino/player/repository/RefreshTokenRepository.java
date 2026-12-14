package com.gnovoab.casino.player.repository;

import com.gnovoab.casino.player.domain.RefreshToken;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

  Optional<RefreshToken> findByTokenHash(String tokenHash);

  /**
   * Scalar projection used to find the owning player before taking the player lock. Selecting only
   * the player id keeps the RefreshToken entity out of the persistence context until after the
   * lock, so its revoked state is never stale.
   */
  @Query("SELECT rt.playerId FROM RefreshToken rt WHERE rt.tokenHash = :tokenHash")
  Optional<UUID> findPlayerIdByTokenHash(@Param("tokenHash") String tokenHash);

  List<RefreshToken> findAllByPlayerId(UUID playerId);

  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "UPDATE RefreshToken rt SET rt.revokedAt = :revokedAt "
          + "WHERE rt.playerId = :playerId AND rt.revokedAt IS NULL")
  int revokeAllActiveByPlayerId(
      @Param("playerId") UUID playerId, @Param("revokedAt") Instant revokedAt);
}
