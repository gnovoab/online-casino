package com.gnovoab.casino.player.repository;

import com.gnovoab.casino.player.domain.SelfExclusion;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SelfExclusionRepository extends JpaRepository<SelfExclusion, UUID> {

  @Query(
      "SELECT COUNT(se) > 0 FROM SelfExclusion se "
          + "WHERE se.active = TRUE "
          + "AND (se.expiresAt IS NULL OR se.expiresAt > :now) "
          + "AND (se.playerId = :playerId OR se.emailNormalized = :emailNormalized "
          + "OR se.identityHash = :identityHash)")
  boolean existsActiveForPlayer(
      @Param("playerId") UUID playerId,
      @Param("emailNormalized") String emailNormalized,
      @Param("identityHash") String identityHash,
      @Param("now") Instant now);

  @Query(
      "SELECT COUNT(se) > 0 FROM SelfExclusion se "
          + "WHERE se.active = TRUE "
          + "AND (se.expiresAt IS NULL OR se.expiresAt > :now) "
          + "AND (se.emailNormalized = :emailNormalized OR se.identityHash = :identityHash)")
  boolean existsActiveByEmailOrIdentityHash(
      @Param("emailNormalized") String emailNormalized,
      @Param("identityHash") String identityHash,
      @Param("now") Instant now);

  /**
   * BR-SE-3 expiry sweep for one player: marks the player's own expired records ({@code expires_at
   * <= now}) inactive. Permanent records ({@code expires_at IS NULL}) never match, and records
   * belonging to other players that merely share an email/identity_hash alias are left untouched.
   * Callers must already hold the player row lock, per the global lock order.
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "UPDATE SelfExclusion se SET se.active = FALSE "
          + "WHERE se.playerId = :playerId AND se.active = TRUE "
          + "AND se.expiresAt IS NOT NULL AND se.expiresAt <= :now")
  int expireActiveByPlayerId(@Param("playerId") UUID playerId, @Param("now") Instant now);
}
