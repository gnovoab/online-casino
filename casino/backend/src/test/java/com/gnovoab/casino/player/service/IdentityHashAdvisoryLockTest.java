package com.gnovoab.casino.player.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("IdentityHashAdvisoryLock Unit Tests")
class IdentityHashAdvisoryLockTest {

  @Test
  @DisplayName("deriveLockKey is deterministic and distinct for different identity hashes")
  void deriveLockKeyDeterministicAndDistinct() {
    long keyA1 = IdentityHashAdvisoryLock.deriveLockKey("hash-alpha");
    long keyA2 = IdentityHashAdvisoryLock.deriveLockKey("hash-alpha");
    long keyB = IdentityHashAdvisoryLock.deriveLockKey("hash-beta");

    assertThat(keyA1).isEqualTo(keyA2);
    assertThat(keyA1).isNotEqualTo(keyB);
  }

  @Test
  @DisplayName("deriveLockKey rejects blank identity hashes")
  void deriveLockKeyRejectsBlank() {
    assertThatThrownBy(() -> IdentityHashAdvisoryLock.deriveLockKey("   "))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("identityHash must not be blank");
  }

  @Test
  @DisplayName("acquireForTransaction executes pg_advisory_xact_lock with derived 64-bit key")
  void acquireForTransactionExecutesNativeAdvisoryLock() {
    EntityManager entityManager = mock(EntityManager.class);
    Query query = mock(Query.class);
    String identityHash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    long expectedKey = IdentityHashAdvisoryLock.deriveLockKey(identityHash);

    when(entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(:lockKey)"))
        .thenReturn(query);
    when(query.setParameter("lockKey", expectedKey)).thenReturn(query);

    IdentityHashAdvisoryLock lock = new IdentityHashAdvisoryLock(entityManager);
    lock.acquireForTransaction(identityHash);

    verify(entityManager).createNativeQuery("SELECT pg_advisory_xact_lock(:lockKey)");
    verify(query).setParameter("lockKey", expectedKey);
    verify(query).getSingleResult();
  }
}
