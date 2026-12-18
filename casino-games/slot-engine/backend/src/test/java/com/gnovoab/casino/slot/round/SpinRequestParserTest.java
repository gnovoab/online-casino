package com.gnovoab.casino.slot.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.gnovoab.casino.slot.shared.ApiErrorCode;
import com.gnovoab.casino.slot.shared.ApiException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SpinRequestParser — closed strict JSON body parser")
class SpinRequestParserTest {

  @Test
  @DisplayName("Parses a valid object with coinValueMinorUnits")
  void parsesValidBody() {
    assertThat(SpinRequestParser.parseCoinValueMinorUnits("{\"coinValueMinorUnits\":20}"))
        .isEqualTo(20L);
    assertThat(SpinRequestParser.parseCoinValueMinorUnits(" { \"coinValueMinorUnits\" : 1 } "))
        .isEqualTo(1L);
  }

  @Test
  @DisplayName("Rejects missing, blank, oversized, non-object, and malformed bodies")
  void rejectsStructuralBodies() {
    assertValidation(() -> SpinRequestParser.parseCoinValueMinorUnits(null), "required");
    assertValidation(() -> SpinRequestParser.parseCoinValueMinorUnits("  "), "required");
    assertValidation(
        () ->
            SpinRequestParser.parseCoinValueMinorUnits(
                "{\"coinValueMinorUnits\":1}" + " ".repeat(4096)),
        "too large");
    assertValidation(() -> SpinRequestParser.parseCoinValueMinorUnits("[]"), "JSON object");
    assertValidation(() -> SpinRequestParser.parseCoinValueMinorUnits("null"), "JSON object");
    assertValidation(() -> SpinRequestParser.parseCoinValueMinorUnits("{"), "Malformed");
    assertValidation(
        () -> SpinRequestParser.parseCoinValueMinorUnits("{\"coinValueMinorUnits\":1} {}"),
        "Malformed");
    assertValidation(() -> SpinRequestParser.parseCoinValueMinorUnits("[1,]"), "JSON object");
    assertValidation(() -> SpinRequestParser.parseCoinValueMinorUnits("{\"a\":}"), "Malformed");
    assertValidation(() -> SpinRequestParser.parseCoinValueMinorUnits("{\"a\":"), "Malformed");
  }

  @Test
  @DisplayName("Rejects unknown, duplicate, missing, non-integer, and non-positive fields")
  void rejectsFieldErrors() {
    ApiException unknown =
        catchThrowableOfType(
            () -> SpinRequestParser.parseCoinValueMinorUnits("{\"other\":1}"), ApiException.class);
    assertThat(unknown.errorCode()).isEqualTo(ApiErrorCode.VALIDATION_ERROR);
    assertThat(unknown.fieldErrors()).isNotNull().hasSize(1);
    assertValidation(
        () ->
            SpinRequestParser.parseCoinValueMinorUnits(
                "{\"coinValueMinorUnits\":1,\"coinValueMinorUnits\":2}"),
        "Malformed");
    assertValidation(
        () -> SpinRequestParser.parseCoinValueMinorUnits("{\"coinValueMinorUnits\":\"20\"}"),
        "positive integer");
    assertValidation(
        () -> SpinRequestParser.parseCoinValueMinorUnits("{\"coinValueMinorUnits\":20.5}"),
        "positive integer");
    assertValidation(
        () -> SpinRequestParser.parseCoinValueMinorUnits("{\"coinValueMinorUnits\":true}"),
        "positive integer");
    assertValidation(
        () -> SpinRequestParser.parseCoinValueMinorUnits("{\"coinValueMinorUnits\":null}"),
        "positive integer");
    assertValidation(
        () -> SpinRequestParser.parseCoinValueMinorUnits("{\"coinValueMinorUnits\":0}"),
        "positive integer");
    assertValidation(
        () -> SpinRequestParser.parseCoinValueMinorUnits("{\"coinValueMinorUnits\":-5}"),
        "positive integer");
    assertValidation(
        () ->
            SpinRequestParser.parseCoinValueMinorUnits(
                "{\"coinValueMinorUnits\":999999999999999999999999999}"),
        "out of range");
    assertValidation(() -> SpinRequestParser.parseCoinValueMinorUnits("{}"), "required");
    assertValidation(
        () -> SpinRequestParser.parseCoinValueMinorUnits("{\"coinValueMinorUnits\":1,"),
        "Malformed");
  }

  @Test
  @DisplayName("Duplicate property is reported as validation error (strict duplicate detection)")
  void strictDuplicateDetection() {
    ApiException duplicate =
        catchThrowableOfType(
            () ->
                SpinRequestParser.parseCoinValueMinorUnits(
                    "{\"coinValueMinorUnits\":1,\"coinValueMinorUnits\":2}"),
            ApiException.class);
    assertThat(duplicate.errorCode()).isEqualTo(ApiErrorCode.VALIDATION_ERROR);
  }

  private static void assertValidation(Runnable action, String messagePart) {
    ApiException ex = catchThrowableOfType(action::run, ApiException.class);
    assertThat(ex).as("expected ApiException containing '%s'", messagePart).isNotNull();
    assertThat(ex.errorCode()).isEqualTo(ApiErrorCode.VALIDATION_ERROR);
    assertThat(ex.detail()).containsIgnoringCase(messagePart);
  }
}
