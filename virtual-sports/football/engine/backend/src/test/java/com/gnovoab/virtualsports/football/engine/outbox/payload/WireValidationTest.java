package com.gnovoab.virtualsports.football.engine.outbox.payload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.engine.testsupport.NullValues;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("WireValidation — contract shape validation return values and boundaries")
class WireValidationTest {

  @Test
  @DisplayName("validators return the accepted input unchanged")
  void validatorsReturnAcceptedValues() {
    String id = "vf-20261217-001";
    String uuid = "3fa85f64-5717-4562-b3fc-2c963f66afa6";
    Instant now = Instant.parse("2026-12-17T12:00:00Z");

    assertThat(WireValidation.requireId(id, "id")).isEqualTo(id);
    assertThat(WireValidation.requireText("x".repeat(128), "text", 128)).hasSize(128);
    assertThat(WireValidation.requireUuid(uuid, "uuid")).isEqualTo(uuid);
    assertThat(WireValidation.requireDecimalOdds("2.10", "odds")).isEqualTo("2.10");
    assertThat(WireValidation.requireInstant(now, "instant")).isSameAs(now);
    assertThat(WireValidation.requireSchemaVersion(1)).isEqualTo(1);
  }

  @Test
  @DisplayName("validators reject out-of-bound identifiers, text, UUIDs, odds, and schema versions")
  void validatorsRejectInvalidValues() {
    assertThatThrownBy(() -> WireValidation.requireId("a".repeat(65), "id"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireId("bad id", "id"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireId("", "id"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireId(NullValues.nullString(), "id"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireText("x".repeat(129), "text", 128))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireText(" ", "text", 128))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireText(NullValues.nullString(), "text", 128))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireUuid("short-uuid", "uuid"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireUuid(NullValues.nullString(), "uuid"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireDecimalOdds("0", "odds"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireDecimalOdds("01.20", "odds"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireDecimalOdds(NullValues.nullString(), "odds"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            WireValidation.requireInstant(
                com.gnovoab.virtualsports.football.engine.testsupport.NullValues.nullInstant(),
                "instant"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireSchemaVersion(2))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
