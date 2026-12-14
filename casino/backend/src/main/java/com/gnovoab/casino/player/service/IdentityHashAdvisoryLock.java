package com.gnovoab.casino.player.service;

import jakarta.persistence.EntityManager;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Acquires a transaction-scoped PostgreSQL advisory lock ({@code pg_advisory_xact_lock}) keyed on a
 * player's {@code identity_hash}. Automatically released when the enclosing database transaction
 * commits or rolls back.
 *
 * <p>Global lock order across all flows: {@code advisory(identity_hash)} -&gt; {@code players}
 * -&gt; {@code wallets} / {@code self_exclusions} / {@code refresh_tokens} / {@code
 * compliance_audit_logs}. Both registration commit and self-exclusion activation acquire this lock
 * first inside their write transaction before locking {@code players} or inserting rows.
 */
@Component
public class IdentityHashAdvisoryLock {

  private static final String KEY_DOMAIN_PREFIX = "casino:identity_hash:";

  private final EntityManager entityManager;

  public IdentityHashAdvisoryLock(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /**
   * Derives a deterministic 64-bit advisory lock key from {@code identityHash} using the first 8
   * bytes (big-endian) of {@code SHA-256("casino:identity_hash:" + identityHash)}.
   */
  public static long deriveLockKey(String identityHash) {
    if (identityHash == null || identityHash.isBlank()) {
      throw new IllegalArgumentException("identityHash must not be blank");
    }
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash =
          digest.digest((KEY_DOMAIN_PREFIX + identityHash).getBytes(StandardCharsets.UTF_8));
      return ByteBuffer.wrap(hash, 0, Long.BYTES).getLong();
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 algorithm not available", ex);
    }
  }

  /**
   * Acquires the transaction-scoped PostgreSQL advisory lock for {@code identityHash}. Requires an
   * active database transaction ({@link Propagation#MANDATORY}) so the lock is always released on
   * commit or rollback.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void acquireForTransaction(String identityHash) {
    long lockKey = deriveLockKey(identityHash);
    entityManager
        .createNativeQuery("SELECT pg_advisory_xact_lock(:lockKey)")
        .setParameter("lockKey", lockKey)
        .getSingleResult();
  }
}
