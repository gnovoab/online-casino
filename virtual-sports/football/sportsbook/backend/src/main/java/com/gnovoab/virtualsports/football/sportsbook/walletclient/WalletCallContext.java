package com.gnovoab.virtualsports.football.sportsbook.walletclient;

import org.jspecify.annotations.Nullable;

/** Validated causal trace/correlation context propagated on outbound wallet calls. */
public record WalletCallContext(
    @Nullable String correlationId, @Nullable String traceParent, @Nullable String traceState) {

  public static WalletCallContext empty() {
    return new WalletCallContext(null, null, null);
  }
}
