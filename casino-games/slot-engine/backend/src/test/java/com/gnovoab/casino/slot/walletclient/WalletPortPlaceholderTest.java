package com.gnovoab.casino.slot.walletclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("WalletPort placeholder and command/outcome records")
class WalletPortPlaceholderTest {

  @Test
  @DisplayName("UnconfiguredWalletPort fails closed without fabricating debits or balances")
  void unconfiguredPortFailsClosed() {
    UnconfiguredWalletPort port = new UnconfiguredWalletPort();
    UUID roundId = UUID.randomUUID();
    UUID playerId = UUID.randomUUID();

    WagerOutcome wager =
        port.wager(
            new WagerCommand(roundId, playerId, "classic-3reel", 100L, "wager:" + roundId),
            () -> true);
    assertThat(wager)
        .isEqualTo(new WagerOutcome.PreCommitRejected(WagerOutcome.PreCommitFailure.OTHER));
    assertThat(
            port.wager(
                new WagerCommand(roundId, playerId, "classic-3reel", 100L, "wager:" + roundId),
                () -> false))
        .isEqualTo(WagerOutcome.LeaseLost.INSTANCE);
    PayoutOutcome payout =
        port.payout(
            new PayoutCommand(roundId, playerId, "classic-3reel", 500L, "payout:" + roundId));
    assertThat(payout).isEqualTo(PayoutOutcome.NonRetryable.INSTANCE);
    LookupOutcome lookup =
        port.lookupWager(new WagerLookupCommand(roundId, playerId, "classic-3reel", 100L));
    assertThat(lookup).isEqualTo(LookupOutcome.TransientFailure.INSTANCE);
  }

  @Test
  @DisplayName("Command and outcome records retain their components")
  void recordsRetainComponents() {
    UUID roundId = UUID.randomUUID();
    UUID playerId = UUID.randomUUID();
    WagerCommand wagerCommand =
        new WagerCommand(roundId, playerId, "classic-3reel", 100L, "wager:" + roundId);
    assertThat(wagerCommand.roundId()).isEqualTo(roundId);
    assertThat(wagerCommand.playerId()).isEqualTo(playerId);
    assertThat(wagerCommand.gameId()).isEqualTo("classic-3reel");
    assertThat(wagerCommand.amountMinorUnits()).isEqualTo(100L);
    assertThat(wagerCommand.idempotencyKey()).isEqualTo("wager:" + roundId);

    PayoutCommand payoutCommand =
        new PayoutCommand(roundId, playerId, "classic-3reel", 500L, "payout:" + roundId);
    assertThat(payoutCommand.roundId()).isEqualTo(roundId);
    assertThat(payoutCommand.playerId()).isEqualTo(playerId);
    assertThat(payoutCommand.gameId()).isEqualTo("classic-3reel");
    assertThat(payoutCommand.amountMinorUnits()).isEqualTo(500L);
    assertThat(payoutCommand.idempotencyKey()).isEqualTo("payout:" + roundId);

    assertThat(new WagerOutcome.Confirmed(9_900L).balanceAfterMinorUnits()).isEqualTo(9_900L);
    assertThat(WagerOutcome.Ambiguous.INSTANCE).isEqualTo(new WagerOutcome.Ambiguous());
    assertThat(WagerOutcome.LeaseLost.INSTANCE).isEqualTo(new WagerOutcome.LeaseLost());
    assertThat(new PayoutOutcome.Confirmed(10_400L).balanceAfterMinorUnits()).isEqualTo(10_400L);
    assertThat(PayoutOutcome.TransientFailure.INSTANCE)
        .isEqualTo(new PayoutOutcome.TransientFailure());
    assertThat(PayoutOutcome.NonRetryable.INSTANCE).isEqualTo(new PayoutOutcome.NonRetryable());
    assertThat(WagerOutcome.PreCommitFailure.values()).hasSize(3);

    WagerLookupCommand lookupCommand =
        new WagerLookupCommand(roundId, playerId, "classic-3reel", 100L);
    assertThat(lookupCommand.roundId()).isEqualTo(roundId);
    assertThat(lookupCommand.playerId()).isEqualTo(playerId);
    assertThat(lookupCommand.gameId()).isEqualTo("classic-3reel");
    assertThat(lookupCommand.expectedAmountMinorUnits()).isEqualTo(100L);
    assertThat(new LookupOutcome.Found(9_900L).balanceAfterMinorUnits()).isEqualTo(9_900L);
    assertThat(LookupOutcome.NotFound.INSTANCE).isEqualTo(new LookupOutcome.NotFound());
    assertThat(LookupOutcome.Mismatch.INSTANCE).isEqualTo(new LookupOutcome.Mismatch());
    assertThat(LookupOutcome.TransientFailure.INSTANCE)
        .isEqualTo(new LookupOutcome.TransientFailure());
    assertThat(LookupOutcome.Unavailable.INSTANCE).isEqualTo(new LookupOutcome.Unavailable());
  }
}
