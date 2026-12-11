package com.gnovoab.casino.player.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Entity
@Table(name = "self_exclusions")
public class SelfExclusion {

  @Id
  @Column(name = "id", nullable = false)
  private UUID id;

  @Column(name = "player_id", nullable = false)
  private UUID playerId;

  @Column(name = "email_normalized", nullable = false, length = 254)
  private String emailNormalized;

  @Column(name = "identity_hash", nullable = false, length = 64)
  private String identityHash;

  @Column(name = "duration", nullable = false, length = 24)
  private String duration;

  @Column(name = "starts_at", nullable = false)
  private Instant startsAt;

  @Column(name = "expires_at")
  private @Nullable Instant expiresAt;

  @Column(name = "active", nullable = false)
  private boolean active;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  // JPA requires a no-arg constructor; fields are populated by Hibernate on hydration.
  @SuppressWarnings("NullAway.Init")
  protected SelfExclusion() {}

  public SelfExclusion(
      UUID id,
      UUID playerId,
      String emailNormalized,
      String identityHash,
      String duration,
      Instant startsAt,
      @Nullable Instant expiresAt,
      boolean active,
      Instant createdAt) {
    this.id = id;
    this.playerId = playerId;
    this.emailNormalized = emailNormalized;
    this.identityHash = identityHash;
    this.duration = duration;
    this.startsAt = startsAt;
    this.expiresAt = expiresAt;
    this.active = active;
    this.createdAt = createdAt;
  }

  public UUID getId() {
    return id;
  }

  public UUID getPlayerId() {
    return playerId;
  }

  public String getEmailNormalized() {
    return emailNormalized;
  }

  public String getIdentityHash() {
    return identityHash;
  }

  public String getDuration() {
    return duration;
  }

  public Instant getStartsAt() {
    return startsAt;
  }

  public @Nullable Instant getExpiresAt() {
    return expiresAt;
  }

  public boolean isActive() {
    return active;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
