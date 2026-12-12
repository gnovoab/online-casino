package com.gnovoab.casino.wallet.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@DisplayName("WalletProvisioningService Unit Tests")
class WalletProvisioningServiceTest {

  private static final Instant FIXED_NOW = Instant.parse("2026-12-11T12:00:00Z");

  @Test
  @DisplayName("provisions a 0.00 PLAY wallet for the registered player using injected Clock")
  void provisionWalletCreatesZeroPlayWallet() {
    WalletRepository walletRepository = mock(WalletRepository.class);
    WalletProvisioningService service =
        new WalletProvisioningService(walletRepository, Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
    UUID playerId = UUID.randomUUID();

    UUID walletId = service.provisionWallet(playerId);

    ArgumentCaptor<Wallet> captor = ArgumentCaptor.forClass(Wallet.class);
    verify(walletRepository).save(captor.capture());
    Wallet saved = captor.getValue();
    assertThat(saved.getId()).isEqualTo(walletId);
    assertThat(saved.getPlayerId()).isEqualTo(playerId);
    assertThat(saved.getBalance()).isEqualByComparingTo(new BigDecimal("0.00"));
    assertThat(saved.getBalance().scale()).isEqualTo(2);
    assertThat(saved.getCurrency()).isEqualTo(Wallet.CURRENCY_PLAY);
    assertThat(saved.getVersion()).isZero();
    assertThat(saved.getUpdatedAt()).isEqualTo(FIXED_NOW);
  }
}
