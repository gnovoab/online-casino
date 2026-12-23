package com.gnovoab.casino.wallet.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.AuthenticatedService;
import com.gnovoab.casino.wallet.config.WalletProperties;
import com.gnovoab.casino.wallet.domain.InternalRefundRequest;
import com.gnovoab.casino.wallet.domain.InternalWalletMutationRequest;
import com.gnovoab.casino.wallet.domain.RefundReason;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.service.WalletService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

@DisplayName("InternalWalletController Pre-DB Guard Unit Tests (AC-WG-14, TM-H2)")
class InternalWalletControllerTest {

  private WalletService walletService;
  private InternalWalletController controller;

  @BeforeEach
  void setUp() {
    walletService = mock(WalletService.class);
    controller =
        new InternalWalletController(
            walletService,
            new WalletProperties(
                new BigDecimal("10000.00"),
                new BigDecimal("1000000.00"),
                48L,
                new BigDecimal("1000")));
  }

  @Test
  @DisplayName(
      "Unauthorized gameId on WAGER fails 403 GAME_ACCESS_DENIED before any service/DB call")
  void unauthorizedGameIdWagerRejectedBeforeService() {
    var auth = authentication(Set.of("classic-3reel"));
    InternalWalletMutationRequest request =
        new InternalWalletMutationRequest(new BigDecimal("2.50"), "blackjack", "round-001");

    assertThatThrownBy(() ->
            controller.debitGameWager(UUID.randomUUID(), "wager:round-001", null, request, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("GAME_ACCESS_DENIED");
          assertThat(ce.getTitle()).isEqualTo("Game Access Denied");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("Unauthorized gameId on PAYOUT fails 403 GAME_ACCESS_DENIED before service call")
  void unauthorizedGameIdPayoutRejectedBeforeService() {
    var auth = authentication(Set.of("classic-3reel"));
    InternalWalletMutationRequest request =
        new InternalWalletMutationRequest(new BigDecimal("12.50"), "blackjack", "round-001");

    assertThatThrownBy(() ->
            controller.creditGamePayout(UUID.randomUUID(), "payout:round-001", null, request, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("GAME_ACCESS_DENIED");
        });
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("Unauthorized gameId on lookup fails 403 GAME_ACCESS_DENIED before service call")
  void unauthorizedGameIdLookupRejectedBeforeService() {
    var auth = authentication(Set.of("classic-3reel"));

    assertThatThrownBy(() ->
            controller.getLedgerEntry(
                UUID.randomUUID(), "round-001", TransactionType.WAGER, "blackjack", null, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("GAME_ACCESS_DENIED");
        });
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("Lookup regex/type validation fails 400 VALIDATION_ERROR before service call")
  void lookupValidationPrecedesService() {
    var auth = authentication(Set.of("classic-3reel"));

    assertThatThrownBy(() ->
            controller.getLedgerEntry(
                UUID.randomUUID(), "round 001", TransactionType.WAGER, "classic-3reel", null, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
        });

    assertThatThrownBy(() ->
            controller.getLedgerEntry(
                UUID.randomUUID(), "round-001", TransactionType.WAGER, "Classic-3Reel", null, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
        });

    assertThatThrownBy(() ->
            controller.getLedgerEntry(
                UUID.randomUUID(),
                "round-001",
                TransactionType.DEPOSIT,
                "classic-3reel",
                null,
                auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
        });
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("Authorized WAGER delegates to WalletService with authenticated serviceId")
  void authorizedWagerDelegates() {
    UUID playerId = UUID.randomUUID();
    var auth = authentication(Set.of("classic-3reel"));
    InternalWalletMutationRequest request =
        new InternalWalletMutationRequest(new BigDecimal("2.50"), "classic-3reel", "round-001");
    WalletTransactionResponse response =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            "classic-3reel",
            "round-001",
            Instant.parse("2026-12-16T10:00:00Z"));
    when(walletService.debitGameWager(
            playerId,
            "wager:round-001",
            new BigDecimal("2.50"),
            "round-001",
            "classic-3reel",
            "slot-engine"))
        .thenReturn(response);

    var result = controller.debitGameWager(playerId, "wager:round-001", null, request, auth);

    assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(result.getBody()).isEqualTo(response);
    verify(walletService)
        .debitGameWager(
            playerId,
            "wager:round-001",
            new BigDecimal("2.50"),
            "round-001",
            "classic-3reel",
            "slot-engine");
  }

  @Test
  @DisplayName("Missing authentication fails closed with 401 UNAUTHORIZED before service call")
  void missingAuthenticationFailsClosed() {
    InternalWalletMutationRequest request =
        new InternalWalletMutationRequest(new BigDecimal("2.50"), "classic-3reel", "round-001");
    Authentication noPrincipalAuth = mock(Authentication.class);
    assertThatThrownBy(() ->
            controller.debitGameWager(
                UUID.randomUUID(), "wager:round-001", null, request, noPrincipalAuth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("Per-service caps and per-operation amount bounds reject 400 before service")
  void perServiceCapAndAmountValidation() {
    var auth = authentication(Set.of("classic-3reel"));
    for (InternalWalletMutationRequest request :
        new InternalWalletMutationRequest[] {
          new InternalWalletMutationRequest(
              new BigDecimal("1000.01"), "classic-3reel", "round-001"),
          new InternalWalletMutationRequest(new BigDecimal("1.999"), "classic-3reel", "round-001"),
          new InternalWalletMutationRequest(new BigDecimal("0.00"), "classic-3reel", "round-001"),
          new InternalWalletMutationRequest(
              new BigDecimal("10000.01"), "classic-3reel", "round-001"),
          new InternalWalletMutationRequest(new BigDecimal("2.50"), "classic-3reel", "bad space")
        }) {
      assertThatThrownBy(() ->
              controller.debitGameWager(UUID.randomUUID(), "wager:round-001", null, request, auth))
          .isInstanceOf(CasinoException.class)
          .satisfies(ex -> {
            CasinoException ce = (CasinoException) ex;
            assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
          });
    }

    assertThatThrownBy(() ->
            controller.debitGameWager(
                UUID.randomUUID(),
                null,
                null,
                new InternalWalletMutationRequest(
                    new BigDecimal("2.50"), "classic-3reel", "round-001"),
                auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(
            ex -> assertThat(((CasinoException) ex).getErrorCode()).isEqualTo("VALIDATION_ERROR"));
    assertThatThrownBy(() ->
            controller.debitGameWager(
                UUID.randomUUID(),
                "short",
                null,
                new InternalWalletMutationRequest(
                    new BigDecimal("2.50"), "classic-3reel", "round-001"),
                auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(
            ex -> assertThat(((CasinoException) ex).getErrorCode()).isEqualTo("VALIDATION_ERROR"));
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("Authorized PAYOUT delegates and enforces per-service payout cap")
  void authorizedPayoutDelegates() {
    UUID playerId = UUID.randomUUID();
    var auth = authentication(Set.of("classic-3reel"));
    InternalWalletMutationRequest request =
        new InternalWalletMutationRequest(new BigDecimal("12.50"), "classic-3reel", "round-001");
    WalletTransactionResponse response =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.PAYOUT,
            new BigDecimal("12.50"),
            new BigDecimal("112.50"),
            "classic-3reel",
            "round-001",
            Instant.parse("2026-12-16T10:00:00Z"));
    when(walletService.creditGamePayout(
            playerId,
            "payout:round-001",
            new BigDecimal("12.50"),
            "round-001",
            "classic-3reel",
            "slot-engine"))
        .thenReturn(response);

    var result = controller.creditGamePayout(playerId, "payout:round-001", null, request, auth);
    assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(result.getBody()).isEqualTo(response);

    InternalWalletMutationRequest tooLarge =
        new InternalWalletMutationRequest(
            new BigDecimal("250000.01"), "classic-3reel", "round-002");
    assertThatThrownBy(
            () -> controller.creditGamePayout(playerId, "payout:round-002", null, tooLarge, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(
            ex -> assertThat(((CasinoException) ex).getErrorCode()).isEqualTo("VALIDATION_ERROR"));
  }

  @Test
  @DisplayName("Authorized lookup delegates and returns service response")
  void authorizedLookupDelegates() {
    UUID playerId = UUID.randomUUID();
    var auth = authentication(Set.of("classic-3reel"));
    WalletTransactionResponse response =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            "classic-3reel",
            "round-001",
            Instant.parse("2026-12-16T10:00:00Z"));
    when(walletService.getLedgerEntry(
            playerId, "round-001", TransactionType.WAGER, "classic-3reel", Set.of("classic-3reel")))
        .thenReturn(response);

    var result =
        controller.getLedgerEntry(
            playerId, "round-001", TransactionType.WAGER, "classic-3reel", null, auth);
    assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(result.getBody()).isEqualTo(response);
  }

  @Test
  @DisplayName("Unauthorized gameId on REFUND fails 403 GAME_ACCESS_DENIED before service call")
  void unauthorizedGameIdRefundRejectedBeforeService() {
    var auth = authentication(Set.of("classic-3reel"));
    InternalRefundRequest request =
        new InternalRefundRequest(
            new BigDecimal("2.50"), "blackjack", "round-001", RefundReason.VOID);

    assertThatThrownBy(() ->
            controller.refundGameWager(UUID.randomUUID(), "refund:round-001", null, request, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("GAME_ACCESS_DENIED");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("Missing authentication on REFUND fails 401 UNAUTHORIZED before service call")
  void missingAuthenticationRefundFailsClosed() {
    InternalRefundRequest request =
        new InternalRefundRequest(
            new BigDecimal("2.50"), "classic-3reel", "round-001", RefundReason.VOID);
    Authentication noPrincipalAuth = mock(Authentication.class);

    assertThatThrownBy(() ->
            controller.refundGameWager(
                UUID.randomUUID(), "refund:round-001", null, request, noPrincipalAuth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("REFUND validation rejects malformed inputs 400 before service call")
  void refundValidationPrecedesService() {
    var auth = authentication(Set.of("classic-3reel"));
    UUID playerId = UUID.randomUUID();
    assertThatThrownBy(
            () -> controller.refundGameWager(playerId, null, null, validRefundRequest(), auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(
            ex -> assertThat(((CasinoException) ex).getErrorCode()).isEqualTo("VALIDATION_ERROR"));
    assertThatThrownBy(
            () -> controller.refundGameWager(playerId, "short", null, validRefundRequest(), auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(
            ex -> assertThat(((CasinoException) ex).getErrorCode()).isEqualTo("VALIDATION_ERROR"));
    for (InternalRefundRequest invalid :
        new InternalRefundRequest[] {
          new InternalRefundRequest(
              new BigDecimal("0.00"), "classic-3reel", "round-001", RefundReason.VOID),
          new InternalRefundRequest(
              new BigDecimal("1.999"), "classic-3reel", "round-001", RefundReason.VOID),
          new InternalRefundRequest(
              new BigDecimal("100000000000000000.00"),
              "classic-3reel",
              "round-001",
              RefundReason.VOID),
          new InternalRefundRequest(
              new BigDecimal("2.50"), "Classic-3Reel", "round-001", RefundReason.VOID),
          new InternalRefundRequest(
              new BigDecimal("2.50"), "classic-3reel", "bad space", RefundReason.VOID)
        }) {
      assertThatThrownBy(
              () -> controller.refundGameWager(playerId, "refund:round-001", null, invalid, auth))
          .isInstanceOf(CasinoException.class)
          .satisfies(ex -> {
            CasinoException ce = (CasinoException) ex;
            assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
          });
    }
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("REFUND validation rejects null request fields 400 before service call")
  void refundValidationRejectsNullFields() {
    var auth = authentication(Set.of("classic-3reel"));
    UUID playerId = UUID.randomUUID();
    List<InternalRefundRequest> nullFieldRequests =
        List.of(
            refundRequestWith(null, "classic-3reel", "round-001", RefundReason.VOID),
            refundRequestWith(new BigDecimal("2.50"), "classic-3reel", null, RefundReason.VOID),
            refundRequestWith(new BigDecimal("2.50"), null, "round-001", RefundReason.VOID),
            refundRequestWith(new BigDecimal("2.50"), "classic-3reel", "round-001", null));
    for (InternalRefundRequest request : nullFieldRequests) {
      assertThatThrownBy(
              () -> controller.refundGameWager(playerId, "refund:round-001", null, request, auth))
          .isInstanceOf(CasinoException.class)
          .satisfies(ex -> {
            CasinoException ce = (CasinoException) ex;
            assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
          });
    }
    verifyNoInteractions(walletService);
  }

  private static InternalRefundRequest refundRequestWith(
      @org.jspecify.annotations.Nullable BigDecimal amount,
      @org.jspecify.annotations.Nullable String gameId,
      @org.jspecify.annotations.Nullable String externalReferenceId,
      @org.jspecify.annotations.Nullable RefundReason reason) {
    InternalRefundRequest request = mock(InternalRefundRequest.class);
    when(request.amount()).thenReturn(amount);
    when(request.gameId()).thenReturn(gameId);
    when(request.externalReferenceId()).thenReturn(externalReferenceId);
    when(request.reason()).thenReturn(reason);
    return request;
  }

  @Test
  @DisplayName("Authorized REFUND delegates without re-applying per-service WAGER/PAYOUT caps")
  void authorizedRefundDelegates() {
    UUID playerId = UUID.randomUUID();
    var auth = authentication(Set.of("classic-3reel"));
    InternalRefundRequest request =
        new InternalRefundRequest(
            new BigDecimal("300000.00"), "classic-3reel", "round-001", RefundReason.REJECTED_WAGER);
    WalletTransactionResponse response =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.REFUND,
            new BigDecimal("300000.00"),
            new BigDecimal("300000.00"),
            "classic-3reel",
            "round-001",
            Instant.parse("2026-12-16T10:00:00Z"));
    when(walletService.refundGameWager(
            playerId,
            "refund:round-001",
            new BigDecimal("300000.00"),
            "round-001",
            "classic-3reel",
            RefundReason.REJECTED_WAGER,
            "slot-engine"))
        .thenReturn(response);

    var result = controller.refundGameWager(playerId, "refund:round-001", null, request, auth);

    assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(result.getBody()).isEqualTo(response);
    assertThat(result.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
    verify(walletService)
        .refundGameWager(
            playerId,
            "refund:round-001",
            new BigDecimal("300000.00"),
            "round-001",
            "classic-3reel",
            RefundReason.REJECTED_WAGER,
            "slot-engine");
  }

  private static InternalRefundRequest validRefundRequest() {
    return new InternalRefundRequest(
        new BigDecimal("2.50"), "classic-3reel", "round-001", RefundReason.VOID);
  }

  private static UsernamePasswordAuthenticationToken authentication(Set<String> allowedGameIds) {
    AuthenticatedService principal =
        new AuthenticatedService(
            "slot-engine",
            UUID.randomUUID().toString(),
            allowedGameIds,
            new BigDecimal("1000.00"),
            new BigDecimal("250000.00"),
            null);
    return new UsernamePasswordAuthenticationToken(principal, null, List.of());
  }
}
