package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("IdentityHashService Unit Tests")
class IdentityHashServiceTest {

  private static final LocalDate DOB = LocalDate.of(1992, 5, 14);

  @Test
  @DisplayName("refuses to start without configured pepper unless dev default is allowed")
  void missingPepperRejectedOutsideDev() {
    IdentityHashProperties props = new IdentityHashProperties("", false);

    assertThatThrownBy(() -> new IdentityHashService(props))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("IDENTITY_HASH_PEPPER is required outside the dev profile");
  }

  @Test
  @DisplayName("produces deterministic 64-char hex HMAC-SHA256 hash independent of case/whitespace")
  void normalizesFieldsDeterministically() {
    IdentityHashService service =
        new IdentityHashService(new IdentityHashProperties("pepper-secret-1", false));

    String hashA = service.computeHash("Jane", "Doe", DOB, "SW1A 2AA");
    String hashB = service.computeHash("  jane ", " DOE ", DOB, " sw1a2aa ");

    assertThat(hashA).hasSize(64).matches("^[0-9a-f]{64}$");
    assertThat(hashA).isEqualTo(hashB);
  }

  @Test
  @DisplayName("different server peppers produce different identity hashes")
  void differentPeppersProduceDifferentHashes() {
    IdentityHashService serviceA =
        new IdentityHashService(new IdentityHashProperties("pepper-A", false));
    IdentityHashService serviceB =
        new IdentityHashService(new IdentityHashProperties("pepper-B", false));

    String hashA = serviceA.computeHash("Jane", "Doe", DOB, "SW1A 2AA");
    String hashB = serviceB.computeHash("Jane", "Doe", DOB, "SW1A 2AA");

    assertThat(hashA).isNotEqualTo(hashB);
  }

  @Test
  @DisplayName("uses dev default pepper when allowDevDefault is true and pepper is null")
  void devDefaultWorksWhenAllowed() {
    IdentityHashService service = new IdentityHashService(new IdentityHashProperties(null, true));

    String hash = service.computeHash("Jane", "Doe", DOB, "SW1A 2AA");

    assertThat(hash).hasSize(64);
  }
}
