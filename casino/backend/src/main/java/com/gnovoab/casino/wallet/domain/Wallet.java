package com.gnovoab.casino.wallet.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Entity
@Table(name = "wallets")
public class Wallet {

  public static final String CURRENCY_PLAY = "PLAY";
  public static final BigDecimal ZERO_BALANCE =
      BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY);

  @Id
  @Column(name = "id", nullable = false)
  private UUID id;

  @Column(name = "player_id", nullable = false, unique = true)
  private UUID playerId;

  @Column(name = "balance", nullable = false, precision = 19, scale = 2)
  private BigDecimal balance;

  @Column(name = "currency", nullable = false, length = 16)
  private String currency;

  @Version
  @Column(name = "version", nullable = false)
  private @Nullable Long version;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  // JPA requires a no-arg constructor; fields are populated by Hibernate on hydration.
  @SuppressWarnings("NullAway.Init")
  protected Wallet() {}

  public Wallet(UUID id, UUID playerId, BigDecimal balance, String currency, Instant updatedAt) {
    this.id = id;
    this.playerId = playerId;
    this.balance = balance.setScale(2, RoundingMode.UNNECESSARY);
    this.currency = currency;
    this.updatedAt = updatedAt;
  }

  public static Wallet initialForPlayer(UUID playerId, Instant now) {
    return new Wallet(UUID.randomUUID(), playerId, ZERO_BALANCE, CURRENCY_PLAY, now);
  }

  /**
   * Credits {@code amount} and bumps {@code updatedAt} atomically: both field changes flush as a
   * single UPDATE inside the caller's transaction (board #23 guardrail, PR #35 Tier-2).
   */
  public void applyDeposit(BigDecimal amount, Instant now) {
    requirePositive(amount);
    this.balance = this.balance.add(amount).setScale(2, RoundingMode.UNNECESSARY);
    this.updatedAt = now;
  }

  /**
   * Debits {@code amount} and bumps {@code updatedAt} atomically. Defensively refuses amounts that
   * would drive the balance negative; callers also validate balance before calling.
   */
  public void applyDebit(BigDecimal amount, Instant now) {
    requirePositive(amount);
    if (this.balance.compareTo(amount) < 0) {
      throw new IllegalArgumentException("Insufficient balance for debit");
    }
    this.balance = this.balance.subtract(amount).setScale(2, RoundingMode.UNNECESSARY);
    this.updatedAt = now;
  }

  /**
   * Credits {@code amount} and bumps {@code updatedAt} atomically (alias for applyDeposit for
   * clarity).
   */
  public void applyCredit(BigDecimal amount, Instant now) {
    requirePositive(amount);
    this.balance = this.balance.add(amount).setScale(2, RoundingMode.UNNECESSARY);
    this.updatedAt = now;
  }

  private static void requirePositive(BigDecimal amount) {
    if (amount.signum() <= 0) {
      throw new IllegalArgumentException("Amount must be positive");
    }
  }

  public UUID getId() {
    return id;
  }

  public UUID getPlayerId() {
    return playerId;
  }

  public BigDecimal getBalance() {
    return balance;
  }

  public String getCurrency() {
    return currency;
  }

  public long getVersion() {
    return version != null ? version : 0L;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
