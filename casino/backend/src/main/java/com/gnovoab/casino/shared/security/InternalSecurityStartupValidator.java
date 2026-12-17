package com.gnovoab.casino.shared.security;

import com.gnovoab.casino.wallet.config.WalletProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

/**
 * Fail-fast startup validator for internal service authentication configuration (ADR-006 D1). Runs
 * after properties, player JWT keys, and wallet bounds are bound.
 */
@Component
public class InternalSecurityStartupValidator {

  private final InternalSecurityProperties properties;
  private final JwtService jwtService;
  private final WalletProperties walletProperties;

  public InternalSecurityStartupValidator(
      InternalSecurityProperties properties,
      JwtService jwtService,
      WalletProperties walletProperties) {
    this.properties = properties;
    this.jwtService = jwtService;
    this.walletProperties = walletProperties;
  }

  @PostConstruct
  public void validate() {
    properties.validate(
        jwtService.getPublicKeyModulus(),
        walletProperties.maxWagerAmount(),
        walletProperties.maxPayoutAmount());
  }
}
