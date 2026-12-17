package com.gnovoab.casino.wallet.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Immutable append-only ledger row; rows are never updated or deleted by the application. */
@Entity
@Table(name = "ledger_entries")
public class LedgerEntry {

  @Id
  @Column(name = "id", nullable = false)
  private UUID id;

  @Column(name = "wallet_id", nullable = false)
  private UUID walletId;

  @Enumerated(EnumType.STRING)
  @Column(name = "type", nullable = false, length = 24)
  private TransactionType type;

  @Column(name = "amount", nullable = false, precision = 19, scale = 2)
  private BigDecimal amount;

  @Column(name = "balance_after", nullable = false, precision = 19, scale = 2)
  private BigDecimal balanceAfter;

  @Column(name = "idempotency_key", nullable = false, length = 128)
  private String idempotencyKey;

  @Column(name = "external_reference_id", length = 128)
  @org.jspecify.annotations.Nullable
  private String externalReferenceId;

  @Column(name = "game_id", length = 64)
  @org.jspecify.annotations.Nullable
  private String gameId;

  @Column(name = "refund_reason", length = 24)
  @org.jspecify.annotations.Nullable
  private String refundReason;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @SuppressWarnings("NullAway.Init")
  protected LedgerEntry() {}

  public LedgerEntry(
      UUID id,
      UUID walletId,
      TransactionType type,
      BigDecimal amount,
      BigDecimal balanceAfter,
      String idempotencyKey,
      Instant createdAt) {
    this(id, walletId, type, amount, balanceAfter, idempotencyKey, null, null, createdAt);
  }

  public LedgerEntry(
      UUID id,
      UUID walletId,
      TransactionType type,
      BigDecimal amount,
      BigDecimal balanceAfter,
      String idempotencyKey,
      @org.jspecify.annotations.Nullable String externalReferenceId,
      @org.jspecify.annotations.Nullable String gameId,
      Instant createdAt) {
    this(
        id,
        walletId,
        type,
        amount,
        balanceAfter,
        idempotencyKey,
        externalReferenceId,
        gameId,
        null,
        createdAt);
  }

  public LedgerEntry(
      UUID id,
      UUID walletId,
      TransactionType type,
      BigDecimal amount,
      BigDecimal balanceAfter,
      String idempotencyKey,
      @org.jspecify.annotations.Nullable String externalReferenceId,
      @org.jspecify.annotations.Nullable String gameId,
      @org.jspecify.annotations.Nullable String refundReason,
      Instant createdAt) {
    this.id = id;
    this.walletId = walletId;
    this.type = type;
    this.amount = amount;
    this.balanceAfter = balanceAfter;
    this.idempotencyKey = idempotencyKey;
    this.externalReferenceId = externalReferenceId;
    this.gameId = gameId;
    this.refundReason = refundReason;
    this.createdAt = createdAt;
  }

  public UUID getId() {
    return id;
  }

  public UUID getWalletId() {
    return walletId;
  }

  public TransactionType getType() {
    return type;
  }

  public BigDecimal getAmount() {
    return amount;
  }

  public BigDecimal getBalanceAfter() {
    return balanceAfter;
  }

  public String getIdempotencyKey() {
    return idempotencyKey;
  }

  public @org.jspecify.annotations.Nullable String getExternalReferenceId() {
    return externalReferenceId;
  }

  public @org.jspecify.annotations.Nullable String getGameId() {
    return gameId;
  }

  public @org.jspecify.annotations.Nullable String getRefundReason() {
    return refundReason;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
