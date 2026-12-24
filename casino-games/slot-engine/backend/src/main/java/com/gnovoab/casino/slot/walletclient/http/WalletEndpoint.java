package com.gnovoab.casino.slot.walletclient.http;

import com.gnovoab.casino.slot.shared.OutboundUrlPolicy;
import java.net.URI;
import org.springframework.core.env.Environment;

/** Casino wallet base URL validated by {@link OutboundUrlPolicy}. */
public final class WalletEndpoint {

  private final String baseUrl;

  private WalletEndpoint(String baseUrl) {
    this.baseUrl = baseUrl;
  }

  /** Validates {@code value} against the policy for the environment's active profiles. */
  public static WalletEndpoint of(String value, Environment environment) {
    URI uri = OutboundUrlPolicy.require("slot.wallet.base-url", value, environment);
    String normalized = uri.toString();
    while (normalized.endsWith("/")) {
      normalized = normalized.substring(0, normalized.length() - 1);
    }
    return new WalletEndpoint(normalized);
  }

  String baseUrl() {
    return baseUrl;
  }
}
