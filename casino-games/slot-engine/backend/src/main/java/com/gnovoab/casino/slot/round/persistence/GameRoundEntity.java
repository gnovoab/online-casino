package com.gnovoab.casino.slot.round.persistence;

import com.gnovoab.casino.slot.round.RoundStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * JPA mapping for the single owned {@code game_rounds} table (validated via {@code
 * ddl-auto=validate}).
 */
@Entity
@Table(name = "game_rounds")
public class GameRoundEntity {

  @Id
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Column(name = "player_id", nullable = false, updatable = false)
  private UUID playerId;

  @Column(name = "game_id", nullable = false, length = 64, updatable = false)
  private String gameId;

  @Column(name = "client_idempotency_key", nullable = false, length = 128, updatable = false)
  private String clientIdempotencyKey;

  @JdbcTypeCode(SqlTypes.CHAR)
  @Column(name = "request_hash", nullable = false, columnDefinition = "char(64)", updatable = false)
  private String requestHash;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 32)
  private RoundStatus status;

  @Column(name = "coin_value_minor", nullable = false, updatable = false)
  private long coinValueMinor;

  @Column(name = "total_bet_minor", nullable = false, updatable = false)
  private long totalBetMinor;

  @Column(name = "total_win_minor")
  @Nullable
  private Long totalWinMinor;

  @Column(name = "math_model_id", length = 64)
  @Nullable
  private String mathModelId;

  @Column(name = "math_version", length = 32)
  @Nullable
  private String mathVersion;

  @JdbcTypeCode(SqlTypes.CHAR)
  @Column(name = "math_hash", columnDefinition = "char(64)")
  @Nullable
  private String mathHash;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "steps", columnDefinition = "jsonb")
  @Nullable
  private String steps;

  @Column(name = "balance_after_wager_minor")
  @Nullable
  private Long balanceAfterWagerMinor;

  @Column(name = "balance_after_payout_minor")
  @Nullable
  private Long balanceAfterPayoutMinor;

  @Column(name = "failure_code", length = 64)
  @Nullable
  private String failureCode;

  @Column(name = "failure_http_status")
  @Nullable
  private Integer failureHttpStatus;

  @Column(name = "attempt_count", nullable = false)
  private int attemptCount;

  @Column(name = "next_retry_at")
  @Nullable
  private Instant nextRetryAt;

  @Column(name = "locked_until")
  @Nullable
  private Instant lockedUntil;

  @Column(name = "lease_owner", length = 128)
  @Nullable
  private String leaseOwner;

  @Column(name = "lease_token")
  @Nullable
  private UUID leaseToken;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "settled_at")
  @Nullable
  private Instant settledAt;

  @SuppressWarnings("NullAway.Init")
  protected GameRoundEntity() {}

  public static GameRoundEntity newInitiated(
      UUID id,
      UUID playerId,
      String gameId,
      String clientIdempotencyKey,
      String requestHash,
      long coinValueMinor,
      long totalBetMinor,
      Instant now,
      Instant lockedUntil,
      String leaseOwner,
      UUID leaseToken) {
    GameRoundEntity entity = new GameRoundEntity();
    entity.id = id;
    entity.playerId = playerId;
    entity.gameId = gameId;
    entity.clientIdempotencyKey = clientIdempotencyKey;
    entity.requestHash = requestHash;
    entity.status = RoundStatus.INITIATED;
    entity.coinValueMinor = coinValueMinor;
    entity.totalBetMinor = totalBetMinor;
    entity.attemptCount = 0;
    entity.lockedUntil = lockedUntil;
    entity.leaseOwner = leaseOwner;
    entity.leaseToken = leaseToken;
    entity.createdAt = now;
    entity.updatedAt = now;
    return entity;
  }

  public UUID getId() {
    return id;
  }

  public UUID getPlayerId() {
    return playerId;
  }

  public String getGameId() {
    return gameId;
  }

  public String getClientIdempotencyKey() {
    return clientIdempotencyKey;
  }

  public String getRequestHash() {
    return requestHash;
  }

  public RoundStatus getStatus() {
    return status;
  }

  public long getCoinValueMinor() {
    return coinValueMinor;
  }

  public long getTotalBetMinor() {
    return totalBetMinor;
  }

  public @Nullable Long getTotalWinMinor() {
    return totalWinMinor;
  }

  public @Nullable String getMathModelId() {
    return mathModelId;
  }

  public @Nullable String getMathVersion() {
    return mathVersion;
  }

  public @Nullable String getMathHash() {
    return mathHash;
  }

  public @Nullable String getSteps() {
    return steps;
  }

  public @Nullable Long getBalanceAfterWagerMinor() {
    return balanceAfterWagerMinor;
  }

  public @Nullable Long getBalanceAfterPayoutMinor() {
    return balanceAfterPayoutMinor;
  }

  public @Nullable String getFailureCode() {
    return failureCode;
  }

  public @Nullable Integer getFailureHttpStatus() {
    return failureHttpStatus;
  }

  public int getAttemptCount() {
    return attemptCount;
  }

  public @Nullable Instant getNextRetryAt() {
    return nextRetryAt;
  }

  public @Nullable Instant getLockedUntil() {
    return lockedUntil;
  }

  public @Nullable String getLeaseOwner() {
    return leaseOwner;
  }

  public @Nullable UUID getLeaseToken() {
    return leaseToken;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public @Nullable Instant getSettledAt() {
    return settledAt;
  }
}
