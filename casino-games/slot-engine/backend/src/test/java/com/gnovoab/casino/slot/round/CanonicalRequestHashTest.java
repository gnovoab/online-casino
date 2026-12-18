package com.gnovoab.casino.slot.round;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("CanonicalRequestHash — locked canonical SHA-256 hash")
class CanonicalRequestHashTest {

  @Test
  @DisplayName("Matches the exact locked canonical vector and is lowercase 64-hex")
  void canonicalVector() {
    String hash = CanonicalRequestHash.compute("classic-3reel", 20L, 100L);
    assertThat(hash).isEqualTo("86aa5b1305cbdf3ea4afcd7dc4b438b7790fe44379850a898334c7e3592b516d");
    assertThat(hash).matches("^[0-9a-f]{64}$");
  }

  @Test
  @DisplayName("Binds gameId, coin value, and total bet into distinct hashes")
  void bindsAllCanonicalFields() {
    String base = CanonicalRequestHash.compute("classic-3reel", 20L, 100L);
    assertThat(CanonicalRequestHash.compute("classic-3reel", 50L, 250L)).isNotEqualTo(base);
    assertThat(CanonicalRequestHash.compute("other-game", 20L, 100L)).isNotEqualTo(base);
    assertThat(CanonicalRequestHash.compute("classic-3reel", 20L, 101L)).isNotEqualTo(base);
    assertThat(CanonicalRequestHash.compute("classic-3reel", 20L, 100L)).isEqualTo(base);
  }
}
