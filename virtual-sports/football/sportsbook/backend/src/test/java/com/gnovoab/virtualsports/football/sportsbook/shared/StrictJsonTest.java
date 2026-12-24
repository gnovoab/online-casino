package com.gnovoab.virtualsports.football.sportsbook.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;

@SuppressWarnings("NullAway")
class StrictJsonTest {

  @Test
  void enforcesBoundaryLimitsAndRejectsDuplicateKeys() {
    var mapper = StrictJson.mapper(3, 8, 4, 32);
    assertThat(mapper.readTree("{\"a\":1}").get("a").asInt()).isEqualTo(1);
    assertThatThrownBy(() -> mapper.readTree("{\"a\":1,\"a\":2}"))
        .isInstanceOf(JacksonException.class);
    assertThatThrownBy(() -> mapper.readTree("{\"a\":{\"b\":{\"c\":{\"d\":1}}}}"))
        .isInstanceOf(JacksonException.class);
    assertThatThrownBy(() -> mapper.readTree("{\"a\":\"123456789\"}"))
        .isInstanceOf(JacksonException.class);
    assertThatThrownBy(() -> mapper.readTree("{\"abcde\":1}")).isInstanceOf(JacksonException.class);
    assertThatThrownBy(() -> mapper.readTree("{\"a\":\"" + "x".repeat(32) + "\"}"))
        .isInstanceOf(JacksonException.class);
  }
}
