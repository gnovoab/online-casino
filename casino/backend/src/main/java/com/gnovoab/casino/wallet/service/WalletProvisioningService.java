package com.gnovoab.casino.wallet.service;

import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WalletProvisioningService implements WalletProvisioningPort {

  private final WalletRepository walletRepository;
  private final Clock clock;

  public WalletProvisioningService(WalletRepository walletRepository, Clock clock) {
    this.walletRepository = walletRepository;
    this.clock = clock;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public UUID provisionWallet(UUID playerId) {
    Wallet wallet = Wallet.initialForPlayer(playerId, clock.instant());
    walletRepository.save(wallet);
    return wallet.getId();
  }
}
