package com.gnovoab.casino.wallet.repository;

import com.gnovoab.casino.wallet.domain.Wallet;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WalletRepository extends JpaRepository<Wallet, UUID> {

  Optional<Wallet> findByPlayerId(UUID playerId);
}
