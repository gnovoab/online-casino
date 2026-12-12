package com.gnovoab.casino.player.repository;

import com.gnovoab.casino.player.domain.SelfExclusion;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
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
}
