package com.gnovoab.casino.slot.walletclient.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("WalletJson — strict bounded wallet response parser")
class WalletJsonTest {

  private static final int MAX_BODY_BYTES = 65_536;
  private static final String VALID_RECEIPT =
      "{\"type\":\"WAGER\",\"amount\":100.50,\"balanceAfter\":9900.5,"
          + "\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-1\"}";

  private static byte[] bytes(String json) {
    return json.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] paddedTo(String json, int size) {
    int current = bytes(json).length;
    assertThat(size).isGreaterThanOrEqualTo(current);
    return bytes(json + " ".repeat(size - current));
  }

  @Test
  @DisplayName("Parses a valid scale-2 receipt and skips unknown nested fields")
  void parsesValidReceipt() {
    WalletJson.Receipt receipt = WalletJson.parseReceipt(bytes(VALID_RECEIPT));
    assertThat(receipt)
        .isEqualTo(new WalletJson.Receipt("WAGER", 10_050L, 990_050L, "classic-3reel", "round-1"));

    String withUnknown =
        "{\"extra\":{\"nested\":[1,2,{\"x\":null}]},\"type\":\"PAYOUT\",\"amount\":0,"
            + "\"balanceAfter\":0.00,\"other\":true,\"gameId\":\"g\","
            + "\"externalReferenceId\":\"r\"}";
    assertThat(WalletJson.parseReceipt(bytes(withUnknown)))
        .isEqualTo(new WalletJson.Receipt("PAYOUT", 0L, 0L, "g", "r"));

    String maxAmount =
        "{\"type\":\"WAGER\",\"amount\":92233720368547758.07,\"balanceAfter\":0,"
            + "\"gameId\":\"g\",\"externalReferenceId\":\"r\"}";
    assertThat(Objects.requireNonNull(WalletJson.parseReceipt(bytes(maxAmount))).amountMinorUnits())
        .isEqualTo(Long.MAX_VALUE);
  }

  @Test
  @DisplayName("Enforces the 64KiB hard bound at the exact boundary")
  void enforcesBodyBoundAtExactBoundary() {
    assertThat(WalletJson.parseReceipt(paddedTo(VALID_RECEIPT, MAX_BODY_BYTES))).isNotNull();
    assertThat(WalletJson.parseReceipt(paddedTo(VALID_RECEIPT, MAX_BODY_BYTES + 1))).isNull();
    assertThat(WalletJson.parseReceipt(new byte[0])).isNull();

    String error = "{\"errorCode\":\"SELF_EXCLUDED\"}";
    assertThat(WalletJson.parseErrorCode(paddedTo(error, MAX_BODY_BYTES)))
        .isEqualTo("SELF_EXCLUDED");
    assertThat(WalletJson.parseErrorCode(paddedTo(error, MAX_BODY_BYTES + 1))).isNull();
    assertThat(WalletJson.parseErrorCode(new byte[0])).isNull();
  }

  @Test
  @DisplayName("Rejects missing, wrong-typed, blank, negative, and scale-invalid receipt fields")
  void rejectsInvalidReceipts() {
    String[] invalidReceipts = {
      "[]",
      "\"text\"",
      "null",
      "{}",
      "{\"type\":\"WAGER\"}",
      "{\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":2,\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\"}",
      "{\"type\":null,\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":1,\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"\",\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":\"1\",\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":true,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":null,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":-1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":-0.01,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1.234,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":2.001,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1e2,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1E2,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1.,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":+1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":01,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":NaN,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":92233720368547758.08,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":2,\"gameId\":12,\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"  \"}",
      "{\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":null}",
      VALID_RECEIPT + "{}",
      VALID_RECEIPT + " 1",
      "{\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\",}",
      "{\"type\":\"WAGER\",\"amount\":1,\"amount\":2,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{/*comment*/\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{'type':'WAGER','amount':1,'balanceAfter':2,'gameId':'g','externalReferenceId':'r'}",
      "{type:\"WAGER\",\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\"",
      "{\"type\":\"WAGER\"",
      "{\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":2,\"gameId\":\"g\",\"externalReferenceId\":\"r\",\"deep\":[[[[[[[[[[[[1]]]]]]]]]]]]}",
      "{\"type\":\"WAGER\",\"amount\":1,\"balanceAfter\":2,\"gameId\":\""
          + "a".repeat(2_049)
          + "\",\"externalReferenceId\":\"r\"}",
      "{\"type\":\"WAGER\",\"amount\":1," + "a".repeat(257) + "\":2}"
    };
    for (String json : invalidReceipts) {
      assertThat(WalletJson.parseReceipt(bytes(json))).as("receipt %s", json).isNull();
    }
  }

  @Test
  @DisplayName("Parses RFC 7807 ProblemDetail errorCode strictly at top level")
  void parsesProblemDetailErrorCodeStrictly() {
    String problem =
        "{\"type\":\"about:blank\",\"title\":\"Forbidden\",\"status\":403,"
            + "\"detail\":\"self excluded\",\"errorCode\":\"SELF_EXCLUDED\"}";
    assertThat(WalletJson.parseErrorCode(bytes(problem))).isEqualTo("SELF_EXCLUDED");
    String unknown =
        "{\"extra\":{\"nested\":[1,2]},\"errorCode\":\"INSUFFICIENT_FUNDS\",\"status\":422}";
    assertThat(WalletJson.parseErrorCode(bytes(unknown))).isEqualTo("INSUFFICIENT_FUNDS");
    assertThat(
            WalletJson.parseErrorCode(
                bytes("{\"errorCode\":\"WAGER_NOT_COMMITTED\",\"title\":\"x\"}")))
        .isEqualTo("WAGER_NOT_COMMITTED");

    String[] invalidProblems = {
      "[]",
      "\"SELF_EXCLUDED\"",
      "{}",
      "{\"status\":403}",
      "{\"errorCode\":1}",
      "{\"errorCode\":true}",
      "{\"errorCode\":null}",
      "{\"errorCode\":{}}",
      "{\"errorCode\":[]}",
      "{\"errorCode\":\"\"}",
      "{\"errorCode\":\"   \"}",
      "{\"error\":{\"errorCode\":\"SELF_EXCLUDED\"}}",
      "{\"errorCode\":\"SELF_EXCLUDED\",\"errorCode\":\"SELF_EXCLUDED\"}",
      "{\"errorCode\":\"SELF_EXCLUDED\"}{}",
      "{\"errorCode\":\"SELF_EXCLUDED\"",
      "{\"errorCode\":\"SELF_EXCLUDED\",}",
      "{/*x*/\"errorCode\":\"SELF_EXCLUDED\"}",
      "{'errorCode':'SELF_EXCLUDED'}",
      "{\"errorCode\":\"" + "a".repeat(2_049) + "\"}"
    };
    for (String json : invalidProblems) {
      assertThat(WalletJson.parseErrorCode(bytes(json))).as("problem %s", json).isNull();
    }
  }

  @Test
  @DisplayName("Converts scale-2 decimal amounts to minor units without rounding or overflow")
  void convertsDecimalToMinorUnits() {
    assertThat(WalletJson.toMinorUnits(new BigDecimal("0"))).isZero();
    assertThat(WalletJson.toMinorUnits(new BigDecimal("0.00"))).isZero();
    assertThat(WalletJson.toMinorUnits(new BigDecimal("0.01"))).isEqualTo(1L);
    assertThat(WalletJson.toMinorUnits(new BigDecimal("1.2"))).isEqualTo(120L);
    assertThat(WalletJson.toMinorUnits(new BigDecimal("12.34"))).isEqualTo(1_234L);
    assertThat(WalletJson.toMinorUnits(new BigDecimal("100.50"))).isEqualTo(10_050L);
    assertThat(WalletJson.toMinorUnits(new BigDecimal("92233720368547758.07")))
        .isEqualTo(Long.MAX_VALUE);

    assertThat(WalletJson.toMinorUnits(new BigDecimal("-0.01"))).isNull();
    assertThat(WalletJson.toMinorUnits(new BigDecimal("-1"))).isNull();
    assertThat(WalletJson.toMinorUnits(new BigDecimal("1.234"))).isNull();
    assertThat(WalletJson.toMinorUnits(new BigDecimal("1.000"))).isNull();
    assertThat(WalletJson.toMinorUnits(new BigDecimal("1E+2"))).isNull();
    assertThat(WalletJson.toMinorUnits(new BigDecimal("0E+2"))).isNull();
    assertThat(WalletJson.toMinorUnits(new BigDecimal("92233720368547758.08"))).isNull();
  }
}
