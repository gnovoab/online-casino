package com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience;

import com.gnovoab.virtualsports.football.sportsbook.config.WalletProperties;
import java.time.Clock;

/** Separate pacers per wallet operation so one operation cannot starve another. */
public class WalletPacerRegistry {

  private final WalletRatePacer wager;
  private final WalletRatePacer payout;
  private final WalletRatePacer refund;
  private final WalletRatePacer lookup;

  public WalletPacerRegistry(WalletProperties properties, Clock clock) {
    WalletProperties.RateLimits limits = properties.rateLimits();
    this.wager = new WalletRatePacer(limits.wagerPerMinute(), clock);
    this.payout = new WalletRatePacer(limits.payoutPerMinute(), clock);
    this.refund = new WalletRatePacer(limits.refundPerMinute(), clock);
    this.lookup = new WalletRatePacer(limits.lookupPerMinute(), clock);
  }

  public WalletRatePacer wager() {
    return wager;
  }

  public WalletRatePacer payout() {
    return payout;
  }

  public WalletRatePacer refund() {
    return refund;
  }

  public WalletRatePacer lookup() {
    return lookup;
  }
}
