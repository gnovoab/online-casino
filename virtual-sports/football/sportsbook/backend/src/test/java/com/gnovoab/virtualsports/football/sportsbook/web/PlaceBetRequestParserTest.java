package com.gnovoab.virtualsports.football.sportsbook.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.bet.PlaceBetRequest;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class PlaceBetRequestParserTest {

  private final PlaceBetRequestParser parser = new PlaceBetRequestParser();

  private byte[] bytes(String json) {
    return json.getBytes(StandardCharsets.UTF_8);
  }

  private void assertInvalid(String json, String expectedField) {
    assertThatThrownBy(() -> parser.parse(bytes(json)))
        .isInstanceOf(SportsbookApiException.class)
        .satisfies(ex -> {
          SportsbookApiException api = (SportsbookApiException) ex;
          assertThat(api.errorCode()).isEqualTo(SportsbookErrorCode.VALIDATION_ERROR);
          assertThat(api.fieldErrors())
              .extracting(SportsbookApiException.FieldError::field)
              .contains(expectedField);
        });
  }

  @Test
  void parsesValidPayloadWithExactDecimalStake() {
    PlaceBetRequest request =
        parser.parse(
            bytes(
                "{\"seriesId\":\"vf-20261217-001\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.50,\"expectedOdds\":\"2.10\",\"oddsVersion\":1}"));
    assertThat(request.seriesId()).isEqualTo("vf-20261217-001");
    assertThat(request.marketId()).isEqualTo("1X2");
    assertThat(request.selectionCode()).isEqualTo("HOME");
    assertThat(request.stake()).isEqualTo("2.50");
    assertThat(request.expectedOdds()).isEqualTo("2.10");
    assertThat(request.oddsVersion()).isEqualTo(1);
    assertThat(
            parser
                .parse(
                    bytes(
                        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.5,\"expectedOdds\":\"2.1\",\"oddsVersion\":1}"))
                .stake())
        .isEqualByComparingTo("2.5");
    assertThat(
            parser
                .parse(
                    bytes(
                        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":3,\"expectedOdds\":\"2\",\"oddsVersion\":2}"))
                .stake())
        .isEqualByComparingTo("3");
    assertThat(
            parser
                .parse(
                    bytes(
                        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":10000.00,\"expectedOdds\":\"2\",\"oddsVersion\":1}"))
                .stake())
        .isEqualByComparingTo("10000");
    assertThat(
            parser
                .parse(
                    bytes(
                        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":0.01,\"expectedOdds\":\"1.0001\",\"oddsVersion\":1}"))
                .stake())
        .isEqualByComparingTo("0.01");
  }

  @Test
  void rejectsMalformedBodiesAndUnknownOrMultiSelectionFields() {
    assertThatThrownBy(() -> parser.parse(null)).isInstanceOf(SportsbookApiException.class);
    assertThatThrownBy(() -> parser.parse(new byte[0])).isInstanceOf(SportsbookApiException.class);
    assertInvalid("not-json", "body");
    assertInvalid("[]", "body");
    assertInvalid("null", "body");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.5,\"expectedOdds\":\"2.1\",\"oddsVersion\":1,\"selections\":[]}",
        "selections");
    assertInvalid("{\"seriesId\":\"vf-1\",\"seriesId\":\"vf-2\"}", "body");
  }

  @Test
  void rejectsEveryInvalidFieldWithLeakFreeErrors() {
    assertInvalid("{}", "seriesId");
    assertInvalid("{\"seriesId\":\"-bad\"}", "seriesId");
    assertInvalid("{\"seriesId\":1}", "seriesId");
    assertInvalid("{\"seriesId\":\"vf-1\",\"marketId\":\"bad key\"}", "marketId");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"" + "x".repeat(65) + "\"}",
        "selectionCode");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":5}", "selectionCode");

    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\"}", "stake");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":\"2.50\"}",
        "stake");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.501}",
        "stake");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":0.009}",
        "stake");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":0}",
        "stake");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":10000.01}",
        "stake");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":-1}",
        "stake");

    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.5}",
        "expectedOdds");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.5,\"expectedOdds\":2.10}",
        "expectedOdds");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.5,\"expectedOdds\":\"0\"}",
        "expectedOdds");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.5,\"expectedOdds\":\"2.12345\"}",
        "expectedOdds");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.5,\"expectedOdds\":\"\"}",
        "expectedOdds");

    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.5,\"expectedOdds\":\"2.0\"}",
        "oddsVersion");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.5,\"expectedOdds\":\"2.0\",\"oddsVersion\":0}",
        "oddsVersion");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.5,\"expectedOdds\":\"2.0\",\"oddsVersion\":1.5}",
        "oddsVersion");
    assertInvalid(
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.5,\"expectedOdds\":\"2.0\",\"oddsVersion\":\"1\"}",
        "oddsVersion");
  }
}
