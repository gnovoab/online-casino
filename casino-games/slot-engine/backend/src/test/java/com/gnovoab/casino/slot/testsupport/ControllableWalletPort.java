package com.gnovoab.casino.slot.testsupport;

import com.gnovoab.casino.slot.walletclient.LookupOutcome;
import com.gnovoab.casino.slot.walletclient.PayoutCommand;
import com.gnovoab.casino.slot.walletclient.PayoutOutcome;
import com.gnovoab.casino.slot.walletclient.WagerAttemptGuard;
import com.gnovoab.casino.slot.walletclient.WagerCommand;
import com.gnovoab.casino.slot.walletclient.WagerLookupCommand;
import com.gnovoab.casino.slot.walletclient.WagerOutcome;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/** Controllable in-memory wallet fake for integration and concurrency tests. */
public final class ControllableWalletPort implements WalletPort {

  private final AtomicInteger wagerCalls = new AtomicInteger();
  private final AtomicInteger payoutCalls = new AtomicInteger();
  private final AtomicInteger lookupCalls = new AtomicInteger();
  private final List<WagerCommand> wagerCommands = new CopyOnWriteArrayList<>();
  private final List<PayoutCommand> payoutCommands = new CopyOnWriteArrayList<>();
  private final List<WagerLookupCommand> lookupCommands = new CopyOnWriteArrayList<>();
  private volatile WagerOutcome wagerOutcome = new WagerOutcome.Confirmed(9_900L);
  private volatile PayoutOutcome payoutOutcome = new PayoutOutcome.Confirmed(14_900L);
  private volatile LookupOutcome lookupOutcome = new LookupOutcome.Found(9_900L);
  private volatile @Nullable CountDownLatch wagerEntered;
  private volatile @Nullable CountDownLatch wagerRelease;
  private volatile @Nullable CountDownLatch wagerPreGuardEntered;
  private volatile @Nullable CountDownLatch wagerPreGuardRelease;
  private volatile @Nullable CountDownLatch payoutEntered;
  private volatile @Nullable CountDownLatch payoutRelease;
  private volatile @Nullable CountDownLatch lookupEntered;
  private volatile @Nullable CountDownLatch lookupRelease;

  public synchronized void reset() {
    wagerCalls.set(0);
    payoutCalls.set(0);
    lookupCalls.set(0);
    wagerCommands.clear();
    payoutCommands.clear();
    lookupCommands.clear();
    wagerOutcome = new WagerOutcome.Confirmed(9_900L);
    payoutOutcome = new PayoutOutcome.Confirmed(14_900L);
    lookupOutcome = new LookupOutcome.Found(9_900L);
    wagerEntered = null;
    wagerRelease = null;
    wagerPreGuardEntered = null;
    wagerPreGuardRelease = null;
    payoutEntered = null;
    payoutRelease = null;
    lookupEntered = null;
    lookupRelease = null;
  }

  public void nextWagerOutcome(WagerOutcome outcome) {
    this.wagerOutcome = outcome;
  }

  public void nextPayoutOutcome(PayoutOutcome outcome) {
    this.payoutOutcome = outcome;
  }

  public void nextLookupOutcome(LookupOutcome outcome) {
    this.lookupOutcome = outcome;
  }

  public void blockWagersUntilReleased() {
    wagerEntered = new CountDownLatch(1);
    wagerRelease = new CountDownLatch(1);
  }

  public boolean awaitWagerEntered(long timeoutSeconds) {
    try {
      CountDownLatch entered = wagerEntered;
      return entered != null && entered.await(timeoutSeconds, TimeUnit.SECONDS);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  public void releaseWagers() {
    CountDownLatch release = wagerRelease;
    if (release != null) {
      release.countDown();
    }
  }

  /** Blocks the handler inside {@code wager()} before the pre-send {@code WagerAttemptGuard}. */
  public void blockWagersBeforeGuardUntilReleased() {
    wagerPreGuardEntered = new CountDownLatch(1);
    wagerPreGuardRelease = new CountDownLatch(1);
  }

  public boolean awaitWagerPreGuardEntered(long timeoutSeconds) {
    try {
      CountDownLatch entered = wagerPreGuardEntered;
      return entered != null && entered.await(timeoutSeconds, TimeUnit.SECONDS);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  public void releaseWagersBeforeGuard() {
    CountDownLatch release = wagerPreGuardRelease;
    if (release != null) {
      release.countDown();
    }
  }

  public void blockPayoutsUntilReleased() {
    payoutEntered = new CountDownLatch(1);
    payoutRelease = new CountDownLatch(1);
  }

  public boolean awaitPayoutEntered(long timeoutSeconds) {
    try {
      CountDownLatch entered = payoutEntered;
      return entered != null && entered.await(timeoutSeconds, TimeUnit.SECONDS);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  public void releasePayouts() {
    CountDownLatch release = payoutRelease;
    if (release != null) {
      release.countDown();
    }
  }

  public void blockLookupsUntilReleased() {
    lookupEntered = new CountDownLatch(1);
    lookupRelease = new CountDownLatch(1);
  }

  public boolean awaitLookupEntered(long timeoutSeconds) {
    try {
      CountDownLatch entered = lookupEntered;
      return entered != null && entered.await(timeoutSeconds, TimeUnit.SECONDS);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  public void releaseLookups() {
    CountDownLatch release = lookupRelease;
    if (release != null) {
      release.countDown();
    }
  }

  public int wagerCalls() {
    return wagerCalls.get();
  }

  public int payoutCalls() {
    return payoutCalls.get();
  }

  public int lookupCalls() {
    return lookupCalls.get();
  }

  public long wagerCalls(java.util.UUID playerId) {
    return wagerCommands.stream().filter(command -> command.playerId().equals(playerId)).count();
  }

  public long payoutCalls(java.util.UUID playerId) {
    return payoutCommands.stream().filter(command -> command.playerId().equals(playerId)).count();
  }

  public List<WagerCommand> wagerCommands() {
    return List.copyOf(wagerCommands);
  }

  public List<PayoutCommand> payoutCommands() {
    return List.copyOf(payoutCommands);
  }

  public List<WagerLookupCommand> lookupCommands() {
    return List.copyOf(lookupCommands);
  }

  @Override
  public WagerOutcome wager(WagerCommand command, WagerAttemptGuard beforeAttempt) {
    waitIfBlocked(wagerPreGuardRelease, wagerPreGuardEntered);
    if (!beforeAttempt.allowAttempt()) {
      return WagerOutcome.LeaseLost.INSTANCE;
    }
    wagerCalls.incrementAndGet();
    wagerCommands.add(command);
    CountDownLatch release = wagerRelease;
    CountDownLatch entered = wagerEntered;
    if (release != null && entered != null) {
      entered.countDown();
      try {
        if (!release.await(20, TimeUnit.SECONDS)) {
          throw new IllegalStateException("Timed out waiting to release blocked wager");
        }
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted while blocked in fake wager", ex);
      }
    }
    return wagerOutcome;
  }

  @Override
  public PayoutOutcome payout(PayoutCommand command) {
    payoutCalls.incrementAndGet();
    payoutCommands.add(command);
    waitIfBlocked(payoutRelease, payoutEntered);
    return payoutOutcome;
  }

  @Override
  public LookupOutcome lookupWager(WagerLookupCommand command) {
    lookupCalls.incrementAndGet();
    lookupCommands.add(command);
    waitIfBlocked(lookupRelease, lookupEntered);
    return lookupOutcome;
  }

  private static void waitIfBlocked(
      @Nullable CountDownLatch release, @Nullable CountDownLatch entered) {
    if (release == null || entered == null) {
      return;
    }
    entered.countDown();
    try {
      if (!release.await(20, TimeUnit.SECONDS)) {
        throw new IllegalStateException("Timed out waiting to release blocked wallet response");
      }
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while blocked in fake wallet response", ex);
    }
  }
}
