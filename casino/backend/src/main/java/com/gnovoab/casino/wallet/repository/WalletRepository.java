package com.gnovoab.casino.wallet.repository;

import com.gnovoab.casino.wallet.domain.Wallet;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WalletRepository extends JpaRepository<Wallet, UUID> {

  Optional<Wallet> findByPlayerId(UUID playerId);

  /**
   * Loads the wallet under a row lock for mutations. Callers must already hold the {@code players}
   * row lock: global lock order is {@code advisory(identity_hash)} -&gt; {@code players} -&gt;
   * {@code wallets} (ADR-002), matching the Javadoc on {@code PlayerRepository}.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT w FROM Wallet w WHERE w.playerId = :playerId")
  Optional<Wallet> findByPlayerIdForUpdate(@Param("playerId") UUID playerId);
}
