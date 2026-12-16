package com.gnovoab.casino.wallet.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Idempotency marker keyed by {@code (wallet_id, idempotency_key)} (Flyway V1 primary key), storing
 * the request hash plus the original response for verbatim replay within 24h retention ({@code
 * specs/wallet.md} §5).
 */
@Entity
@Table(name = "idempotency_records")
public class IdempotencyRecord {

  @EmbeddedId private Id id;

  @Column(name = "request_hash", nullable = false, length = 64)
  private String requestHash;

  @Column(name = "response_status", nullable = false)
  private int responseStatus;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "response_body", nullable = false, columnDefinition = "jsonb")
  private String responseBody;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "expires_at", nullable = false)
  private Instant expiresAt;

  @SuppressWarnings("NullAway.Init")
  protected IdempotencyRecord() {}

  public IdempotencyRecord(
      UUID walletId,
      String idempotencyKey,
      String requestHash,
      int responseStatus,
      String responseBody,
      Instant createdAt,
      Instant expiresAt) {
    this.id = new Id(walletId, idempotencyKey);
    this.requestHash = requestHash;
    this.responseStatus = responseStatus;
    this.responseBody = responseBody;
    this.createdAt = createdAt;
    this.expiresAt = expiresAt;
  }

  /**
   * Replaces the stored payload of an expired marker being reused for a brand-new deposit (specs §5
   * retention elapsed). Mutating the managed entity avoids delete+reinsert of the same primary key
   * inside one persistence context.
   */
  public void renew(String requestHash, String responseBody, Instant createdAt, Instant expiresAt) {
    this.requestHash = requestHash;
    this.responseBody = responseBody;
    this.createdAt = createdAt;
    this.expiresAt = expiresAt;
  }

  public String getRequestHash() {
    return requestHash;
  }

  public String getResponseBody() {
    return responseBody;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  @Embeddable
  public static class Id implements Serializable {

    @Column(name = "wallet_id", nullable = false)
    private UUID walletId;

    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @SuppressWarnings("NullAway.Init")
    protected Id() {}

    public Id(UUID walletId, String idempotencyKey) {
      this.walletId = walletId;
      this.idempotencyKey = idempotencyKey;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof Id that)) {
        return false;
      }
      return Objects.equals(walletId, that.walletId)
          && Objects.equals(idempotencyKey, that.idempotencyKey);
    }

    @Override
    public int hashCode() {
      return Objects.hash(walletId, idempotencyKey);
    }
  }
}
