package com.gnovoab.casino.wallet.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import com.gnovoab.casino.wallet.domain.WalletResponse;
import com.gnovoab.casino.wallet.service.WalletService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@DisplayName("WalletController Unit Tests")
class WalletControllerTest {

  private WalletService walletService;
  private WalletController controller;

  @BeforeEach
  void setUp() {
    walletService = mock(WalletService.class);
    controller = new WalletController(walletService);
  }

  @Test
  @DisplayName("AC-3.1: getMyWallet returns 200 with the service wallet for the JWT principal")
  void getMyWalletReturns200WithWallet() {
    UUID playerId = UUID.randomUUID();
    AuthenticatedPlayer principal = new AuthenticatedPlayer(playerId, "jane_doe");
    WalletResponse expected =
        new WalletResponse(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("250.00"),
            "PLAY",
            Instant.parse("2026-12-11T10:20:00Z"));
    when(walletService.getMyWallet(playerId)).thenReturn(expected);

    ResponseEntity<WalletResponse> response = controller.getMyWallet(principal);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(expected);
    verify(walletService).getMyWallet(playerId);
  }

  @Test
  @DisplayName("Null principal delegates a null player id so the service fails closed with 401")
  void getMyWalletWithNullPrincipalDelegatesNullPlayerId() {
    when(walletService.getMyWallet(null))
        .thenThrow(
            new CasinoException(
                HttpStatus.UNAUTHORIZED,
                "UNAUTHORIZED",
                "Unauthorized",
                "Missing, invalid, or expired authentication credentials."));

    assertThatThrownBy(() -> controller.getMyWallet(null))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });

    verify(walletService).getMyWallet(null);
  }
}
