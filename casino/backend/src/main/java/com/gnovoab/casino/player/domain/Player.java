package com.gnovoab.casino.player.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

@Entity
@Table(name = "players")
public class Player {

  @Id
  @Column(name = "id", nullable = false)
  private UUID id;

  @Column(name = "first_name", nullable = false, length = 64)
  private String firstName;

  @Column(name = "last_name", nullable = false, length = 64)
  private String lastName;

  @Column(name = "date_of_birth", nullable = false)
  private LocalDate dateOfBirth;

  @Column(name = "address_line1", nullable = false, length = 128)
  private String addressLine1;

  @Column(name = "city", nullable = false, length = 64)
  private String city;

  @Column(name = "postcode", nullable = false, length = 16)
  private String postcode;

  @JdbcTypeCode(SqlTypes.CHAR)
  @Column(name = "country", nullable = false, length = 2)
  private String country;

  @Column(name = "email", nullable = false, unique = true, length = 254)
  private String email;

  @Column(name = "username", nullable = false, unique = true, length = 32)
  private String username;

  @Column(name = "password_hash", nullable = false, length = 100)
  private String passwordHash;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 24)
  private PlayerStatus status;

  @Column(name = "failed_login_attempts", nullable = false)
  private int failedLoginAttempts;

  @Column(name = "locked_until")
  private @Nullable Instant lockedUntil;

  @Column(name = "last_login_at")
  private @Nullable Instant lastLoginAt;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  // JPA requires a no-arg constructor; fields are populated by Hibernate on hydration.
  @SuppressWarnings("NullAway.Init")
  protected Player() {}

  public Player(
      UUID id,
      String firstName,
      String lastName,
      LocalDate dateOfBirth,
      String addressLine1,
      String city,
      String postcode,
      String country,
      String email,
      String username,
      String passwordHash,
      PlayerStatus status,
      Instant createdAt) {
    this.id = id;
    this.firstName = firstName;
    this.lastName = lastName;
    this.dateOfBirth = dateOfBirth;
    this.addressLine1 = addressLine1;
    this.city = city;
    this.postcode = postcode;
    this.country = country;
    this.email = email;
    this.username = username;
    this.passwordHash = passwordHash;
    this.status = status;
    this.failedLoginAttempts = 0;
    this.createdAt = createdAt;
  }

  public UUID getId() {
    return id;
  }

  public String getFirstName() {
    return firstName;
  }

  public String getLastName() {
    return lastName;
  }

  public LocalDate getDateOfBirth() {
    return dateOfBirth;
  }

  public String getAddressLine1() {
    return addressLine1;
  }

  public String getCity() {
    return city;
  }

  public String getPostcode() {
    return postcode;
  }

  public String getCountry() {
    return country;
  }

  public String getEmail() {
    return email;
  }

  public String getUsername() {
    return username;
  }

  public String getPasswordHash() {
    return passwordHash;
  }

  public PlayerStatus getStatus() {
    return status;
  }

  public void setStatus(PlayerStatus status) {
    this.status = status;
  }

  public int getFailedLoginAttempts() {
    return failedLoginAttempts;
  }

  public void setFailedLoginAttempts(int failedLoginAttempts) {
    this.failedLoginAttempts = failedLoginAttempts;
  }

  public @Nullable Instant getLockedUntil() {
    return lockedUntil;
  }

  public void setLockedUntil(@Nullable Instant lockedUntil) {
    this.lockedUntil = lockedUntil;
  }

  public @Nullable Instant getLastLoginAt() {
    return lastLoginAt;
  }

  public void setLastLoginAt(@Nullable Instant lastLoginAt) {
    this.lastLoginAt = lastLoginAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
