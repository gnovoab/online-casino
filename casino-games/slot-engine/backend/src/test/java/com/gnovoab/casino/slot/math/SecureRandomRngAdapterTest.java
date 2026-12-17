package com.gnovoab.casino.slot.math;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.security.SecureRandom;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("SecureRandomRngAdapter Unit Tests")
class SecureRandomRngAdapterTest {

  @Test
  @DisplayName("Delegates bounded draws to SecureRandom.nextInt(bound)")
  void delegatesToSecureRandom() {
    SecureRandom secureRandom = mock(SecureRandom.class);
    when(secureRandom.nextInt(10)).thenReturn(7);
    SecureRandomRngAdapter adapter = new SecureRandomRngAdapter(secureRandom);

    assertThat(adapter.nextInt(10)).isEqualTo(7);
    verify(secureRandom).nextInt(10);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
  @DisplayName("Rejects non-positive bounds before drawing")
  void rejectsNonPositiveBound(int bound) {
    SecureRandom secureRandom = mock(SecureRandom.class);
    SecureRandomRngAdapter adapter = new SecureRandomRngAdapter(secureRandom);

    assertThatThrownBy(() -> adapter.nextInt(bound))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("bound");
    verifyNoInteractions(secureRandom);
  }

  @Test
  @DisplayName("Rejects a null SecureRandom dependency")
  void rejectsNullSecureRandom() throws Exception {
    Constructor<SecureRandomRngAdapter> constructor =
        SecureRandomRngAdapter.class.getDeclaredConstructor(SecureRandom.class);
    constructor.setAccessible(true);

    assertThatThrownBy(() -> constructor.newInstance(new Object[] {null}))
        .isInstanceOf(InvocationTargetException.class)
        .hasCauseInstanceOf(NullPointerException.class);
  }

  @Test
  @DisplayName("Default production adapter returns draws within [0, bound)")
  void defaultAdapterDrawsWithinBound() {
    RngPort rng = new SecureRandomRngAdapter();

    assertThat(rng.nextInt(1)).isZero();
    for (int i = 0; i < 200; i++) {
      assertThat(rng.nextInt(32)).isBetween(0, 31);
    }
  }
}
