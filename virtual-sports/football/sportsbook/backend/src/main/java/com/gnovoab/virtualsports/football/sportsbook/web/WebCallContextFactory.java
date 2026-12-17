package com.gnovoab.virtualsports.football.sportsbook.web;

import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import jakarta.servlet.http.HttpServletRequest;

/** Builds the outbound WalletCallContext from validated filter request attributes. */
public final class WebCallContextFactory {

  private WebCallContextFactory() {}

  public static WalletCallContext from(HttpServletRequest request) {
    String correlation = (String) request.getAttribute(CorrelationIdFilter.CORRELATION_ATTRIBUTE);
    String traceParent = (String) request.getAttribute(CorrelationIdFilter.TRACEPARENT_ATTRIBUTE);
    String traceState = (String) request.getAttribute(CorrelationIdFilter.TRACESTATE_ATTRIBUTE);
    return new WalletCallContext(correlation, traceParent, traceState);
  }
}
