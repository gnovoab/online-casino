package com.gnovoab.casino.player.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Entity
@Table(name = "compliance_audit_logs")
public class ComplianceAuditLog {

  @Id
  @Column(name = "id", nullable = false)
  private UUID id;

  @Column(name = "correlation_id", nullable = false, length = 128)
  private String correlationId;

  @Enumerated(EnumType.STRING)
  @Column(name = "check_type", nullable = false, length = 32)
  private ComplianceCheckType checkType;

  @Enumerated(EnumType.STRING)
  @Column(name = "outcome", nullable = false, length = 32)
  private ComplianceOutcome outcome;

  @Column(name = "player_id")
  private @Nullable UUID playerId;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  // JPA requires a no-arg constructor; fields are populated by Hibernate on hydration.
  @SuppressWarnings("NullAway.Init")
  protected ComplianceAuditLog() {}

  public ComplianceAuditLog(
      UUID id,
      String correlationId,
      ComplianceCheckType checkType,
      ComplianceOutcome outcome,
      @Nullable UUID playerId,
      Instant createdAt) {
    this.id = id;
    this.correlationId = correlationId;
    this.checkType = checkType;
    this.outcome = outcome;
    this.playerId = playerId;
    this.createdAt = createdAt;
  }

  public UUID getId() {
    return id;
  }

  public String getCorrelationId() {
    return correlationId;
  }

  public ComplianceCheckType getCheckType() {
    return checkType;
  }

  public ComplianceOutcome getOutcome() {
    return outcome;
  }

  public @Nullable UUID getPlayerId() {
    return playerId;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
