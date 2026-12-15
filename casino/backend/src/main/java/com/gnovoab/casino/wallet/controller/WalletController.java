package com.gnovoab.casino.wallet.controller;

import com.gnovoab.casino.shared.config.OpenApiConfig;
import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import com.gnovoab.casino.wallet.domain.WalletResponse;
import com.gnovoab.casino.wallet.service.WalletService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/wallets/me")
@Tag(name = "Wallets", description = "Authenticated player's play-money wallet")
public class WalletController {

  private final WalletService walletService;

  public WalletController(WalletService walletService) {
    this.walletService = walletService;
  }

  @GetMapping
  @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "getMyWallet",
      summary = "Get authenticated player's play-money wallet",
      description =
          "Returns the authenticated ACTIVE player's wallet balance exactly as defined by"
              + " WalletResponse. playerId is derived strictly from the verified JWT subject"
              + " (BR-WAL-4); unauthenticated callers receive 401 and self-excluded callers 403"
              + " (AC-WAL-8).")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Current wallet balance"),
    @ApiResponse(responseCode = "401", description = "Missing, invalid, or expired credentials"),
    @ApiResponse(responseCode = "403", description = "Account is blocked due to self-exclusion"),
    @ApiResponse(
        responseCode = "404",
        description = "No wallet exists for the authenticated player (invariant violation)")
  })
  public ResponseEntity<WalletResponse> getMyWallet(
      @AuthenticationPrincipal @Nullable AuthenticatedPlayer principal) {
    return ResponseEntity.ok(
        walletService.getMyWallet(principal != null ? principal.playerId() : null));
  }
}
