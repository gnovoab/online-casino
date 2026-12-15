package com.gnovoab.casino.wallet.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.PlayerAccessStatusPort;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.domain.WalletResponse;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

@DisplayName("WalletService Unit Tests")
class WalletServiceTest {

  private static final Instant UPDATED_AT = Instant.parse("2026-12-11T10:20:00Z");

  private WalletRepository walletRepository;
  private PlayerAccessStatusPort playerAccessStatusPort;
  private WalletService service;

  @BeforeEach
  void setUp() {
    walletRepository = mock(WalletRepository.class);
    playerAccessStatusPort = mock(PlayerAccessStatusPort.class);
    service = new WalletService(walletRepository, playerAccessStatusPort);
  }

  @Test
  @DisplayName("AC-3.1: ACTIVE player returns DTO mapped exactly from the wallet row")
  void getMyWalletReturnsExactContractDto() {
    UUID playerId = UUID.randomUUID();
    UUID walletId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(walletId, playerId, new BigDecimal("250.00"), Wallet.CURRENCY_PLAY, UPDATED_AT);
    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.ACTIVE);
    when(walletRepository.findByPlayerId(playerId)).thenReturn(Optional.of(wallet));

    WalletResponse actual = service.getMyWallet(playerId);

    assertThat(actual.walletId()).isEqualTo(walletId);
    assertThat(actual.playerId()).isEqualTo(playerId);
    assertThat(actual.balance()).isEqualByComparingTo(new BigDecimal("250.00"));
    assertThat(actual.balance().scale()).isEqualTo(2);
    assertThat(actual.currency()).isEqualTo("PLAY");
    assertThat(actual.updatedAt()).isEqualTo(UPDATED_AT);
    assertThat(actual).isEqualTo(WalletResponse.fromWallet(wallet));
  }

  @Test
  @DisplayName("Null player id (no principal) fails closed with 401 without any lookup")
  void getMyWalletNullPlayerIdThrows401() {
    assertThatThrownBy(() -> service.getMyWallet(null))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });

    verifyNoInteractions(playerAccessStatusPort, walletRepository);
  }

  @Test
  @DisplayName("AC-WAL-8: SELF_EXCLUDED player is rejected with 403 and wallet is never read")
  void getMyWalletSelfExcludedThrows403() {
    UUID playerId = UUID.randomUUID();
    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.SELF_EXCLUDED);

    assertThatThrownBy(() -> service.getMyWallet(playerId))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
          assertThat(ce.getTitle()).isEqualTo("Self-Excluded");
          assertThat(ce.getMessage()).isEqualTo("Account is blocked due to active self-exclusion.");
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });

    verify(walletRepository, never()).findByPlayerId(any());
  }

  @Test
  @DisplayName("Missing player fails closed with 401 UNAUTHORIZED")
  void getMyWalletMissingPlayerThrows401() {
    UUID playerId = UUID.randomUUID();
    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.NOT_FOUND);

    assertThatThrownBy(() -> service.getMyWallet(playerId))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });

    verify(walletRepository, never()).findByPlayerId(any());
  }

  @Test
  @DisplayName(
      "ACTIVE player without a wallet row fails closed with 404 NOT_FOUND (board #22 decision)")
  void getMyWalletMissingWalletThrows404() {
    UUID playerId = UUID.randomUUID();
    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.ACTIVE);
    when(walletRepository.findByPlayerId(playerId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.getMyWallet(playerId))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
          assertThat(ce.getErrorCode()).isEqualTo("NOT_FOUND");
          assertThat(ce.getTitle()).isEqualTo("Not Found");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });
  }
}
