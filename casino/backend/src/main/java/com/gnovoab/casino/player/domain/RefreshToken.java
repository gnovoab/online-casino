package com.gnovoab.casino.player.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {

  @Id
  @Column(name = "id", nullable = false)
  private UUID id;

  @Column(name = "player_id", nullable = false)
  private UUID playerId;

  @Column(name = "token_hash", nullable = false, unique = true, length = 64)
  private String tokenHash;

  @Column(name = "family_id", nullable = false)
  private UUID familyId;

  @Column(name = "expires_at", nullable = false)
  private Instant expiresAt;

  @Column(name = "revoked_at")
  private @Nullable Instant revokedAt;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  // JPA requires a no-arg constructor; fields are populated by Hibernate on hydration.
  @SuppressWarnings("NullAway.Init")
  protected RefreshToken() {}

  public RefreshToken(
      UUID id,
      UUID playerId,
      String tokenHash,
      UUID familyId,
      Instant expiresAt,
      Instant createdAt) {
    this.id = id;
    this.playerId = playerId;
    this.tokenHash = tokenHash;
    this.familyId = familyId;
    this.expiresAt = expiresAt;
    this.createdAt = createdAt;
  }

  public UUID getId() {
    return id;
  }

  public UUID getPlayerId() {
    return playerId;
  }

  public String getTokenHash() {
    return tokenHash;
  }

  public UUID getFamilyId() {
    return familyId;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public @Nullable Instant getRevokedAt() {
    return revokedAt;
  }

  public void setRevokedAt(@Nullable Instant revokedAt) {
    this.revokedAt = revokedAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public boolean isRevoked() {
    return revokedAt != null;
  }
}
