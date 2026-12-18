package com.gnovoab.casino.slot.round.saga;

import com.gnovoab.casino.slot.walletclient.WalletPort;
import org.jspecify.annotations.Nullable;

/** Test-only fixture proving the round.saga isolation rule rejects wallet-client dependencies. */
public final class SagaWalletFixture {

  @Nullable private WalletPort wallet;

  public @Nullable WalletPort wallet() {
    return wallet;
  }
}
