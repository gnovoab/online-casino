package com.gnovoab.casino.slot.math.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("StrictJson — token parsing, coercion rejection, canonicalization & hashing")
class StrictJsonTest {

  private static StrictJson.Value parse(String json) {
    return StrictJson.parse(json.getBytes(StandardCharsets.UTF_8), "test.json");
  }

  @Test
  @DisplayName("Parses every JSON scalar and container kind")
  void parsesAllValueKinds() {
    StrictJson.Value value =
        parse("{\"s\":\"x\",\"i\":-42,\"d\":1.5,\"t\":true,\"f\":false,\"n\":null,\"a\":[1,2]}");
    StrictJson.ObjectValue object = (StrictJson.ObjectValue) value;
    assertThat(object.fields()).containsOnlyKeys("s", "i", "d", "t", "f", "n", "a");
    assertThat(object.fields().get("s")).isEqualTo(new StrictJson.StringValue("x"));
    assertThat(object.fields().get("i")).isEqualTo(new StrictJson.LongValue(-42L));
    assertThat(object.fields().get("d")).isEqualTo(new StrictJson.DecimalValue("1.5"));
    assertThat(object.fields().get("t")).isEqualTo(new StrictJson.BooleanValue(true));
    assertThat(object.fields().get("f")).isEqualTo(new StrictJson.BooleanValue(false));
    assertThat(object.fields().get("n")).isEqualTo(new StrictJson.NullValue());
    assertThat(((StrictJson.ArrayValue) Objects.requireNonNull(object.fields().get("a"))).items())
        .containsExactly(new StrictJson.LongValue(1L), new StrictJson.LongValue(2L));
  }

  @Test
  @DisplayName("Canonical JSON sorts keys recursively, compacts separators, preserves arrays")
  void canonicalJsonSortsAndCompacts() {
    StrictJson.Value first =
        parse("{ \"b\": 1, \"a\": { \"d\": \"x\", \"c\": [true, null, 2.5] } }");
    StrictJson.Value second = parse("{\"a\":{\"c\":[true,null,2.5],\"d\":\"x\"},\"b\":1}");
    assertThat(StrictJson.canonicalJson(first))
        .isEqualTo("{\"a\":{\"c\":[true,null,2.5],\"d\":\"x\"},\"b\":1}");
    assertThat(StrictJson.canonicalJson(second)).isEqualTo(StrictJson.canonicalJson(first));
    assertThat(StrictJson.canonicalHash(first)).isEqualTo(StrictJson.canonicalHash(second));
    assertThat(StrictJson.canonicalHash(first)).matches("[0-9a-f]{64}");
  }

  @Test
  @DisplayName("String escaping covers quotes, backslashes, control chars and non-ASCII")
  void stringEscaping() {
    StringBuilder out = new StringBuilder();
    StrictJson.appendString(out, "a\"\\\b\f\n\r\t\u0001é");
    assertThat(out.toString()).isEqualTo("\"a\\\"\\\\\\b\\f\\n\\r\\t\\u0001é\"");
  }

  @Test
  @DisplayName("Canonical serialization of a non-object root preserves scalar values")
  void canonicalScalarRoots() {
    assertThat(StrictJson.canonicalJson(new StrictJson.LongValue(7L))).isEqualTo("7");
    assertThat(StrictJson.canonicalJson(new StrictJson.StringValue("x"))).isEqualTo("\"x\"");
    assertThat(StrictJson.canonicalJson(new StrictJson.NullValue())).isEqualTo("null");
  }

  @Test
  @DisplayName("Rejects empty, malformed, trailing-token, duplicate-key and lenient JSON")
  void rejectsMalformedJson() {
    for (String bad :
        List.of(
            "",
            "{\"a\":}",
            "{\"a\":1}{}",
            "{\"a\":1,\"a\":2}",
            "{'a':1}",
            "{\"a\":1,}",
            "{\"a\":01}",
            "{\"a\":+1}",
            "{\"a\":NaN}",
            "{\"a\":1} // comment",
            "{\"a\":\"\u0001\"}")) {
      assertThatThrownBy(() -> parse(bad))
          .as("input %s", bad)
          .isInstanceOf(MathValidationException.class)
          .hasMessageContaining("test.json");
    }
  }

  @Test
  @DisplayName("Rejects integer literals outside signed 64-bit range and extreme nesting")
  void rejectsOutOfRangeIntegersAndDeepNesting() {
    assertThatThrownBy(() -> parse("{\"a\":9223372036854775808}"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("64-bit");
    String nested = "[".repeat(80) + "1" + "]".repeat(80);
    assertThatThrownBy(() -> parse(nested)).isInstanceOf(MathValidationException.class);
  }

  @Test
  @DisplayName("Schema accessors validate types and integer/decimal separation")
  void schemaAccessors() {
    String source = "test.json";
    StrictJson.Value obj = parse("{\"x\":1}");
    assertThat(StrictSchema.childPath("$", "x")).isEqualTo("$.x");
    assertThat(StrictSchema.childPath("$.a", "x")).isEqualTo("$.a.x");
    assertThat(StrictSchema.indexPath("$.a", 2)).isEqualTo("$.a[2]");

    assertThat(StrictSchema.object(obj, source, "$", "root"))
        .isInstanceOf(StrictJson.ObjectValue.class);
    assertThat(StrictSchema.array(parse("[1]"), source, "$", "root").items()).hasSize(1);
    assertThat(StrictSchema.string(parse("\"x\""), source, "$", "v")).isEqualTo("x");
    assertThat(StrictSchema.longValue(parse("7"), source, "$", "v")).isEqualTo(7L);
    assertThat(StrictSchema.intValue(parse("7"), source, "$", "v")).isEqualTo(7);
    assertThat(StrictSchema.booleanValue(parse("true"), source, "$", "v")).isTrue();
    assertThat(StrictSchema.decimalValue(parse("1.5"), source, "$", "v")).isEqualTo(1.5);
    assertThat(StrictSchema.decimalValue(parse("2"), source, "$", "v")).isEqualTo(2.0);

    assertThatThrownBy(() -> StrictSchema.object(parse("[]"), source, "$", "root"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("must be a JSON object")
        .hasMessageContaining("array");
    assertThatThrownBy(() -> StrictSchema.array(obj, source, "$", "root"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("array");
    assertThatThrownBy(() -> StrictSchema.string(parse("1"), source, "$", "v"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("string");
    assertThatThrownBy(() -> StrictSchema.longValue(parse("1.5"), source, "$", "v"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("floating-point");
    assertThatThrownBy(() -> StrictSchema.longValue(parse("\"1\""), source, "$", "v"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("integer");
    assertThatThrownBy(() -> StrictSchema.intValue(parse("2147483648"), source, "$", "v"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("32-bit");
    assertThatThrownBy(() -> StrictSchema.booleanValue(parse("1"), source, "$", "v"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("boolean");
    assertThatThrownBy(() -> StrictSchema.decimalValue(parse("true"), source, "$", "v"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("number");
    assertThatThrownBy(() -> StrictSchema.decimalValue(parse("1e999"), source, "$", "v"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("finite");
  }

  @Test
  @DisplayName("Unknown property check reports field path and rejects duplicates by structure")
  void unknownPropertyAndRequiredField() {
    StrictJson.ObjectValue obj = (StrictJson.ObjectValue) parse("{\"known\":1}");
    StrictSchema.rejectUnknown(obj, "test.json", "$", java.util.Set.of("known"), "node");
    assertThatThrownBy(() ->
            StrictSchema.rejectUnknown(obj, "test.json", "$", java.util.Set.of("other"), "node"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("$.known")
        .hasMessageContaining("unknown property");
    assertThat(StrictSchema.requireField(obj, obj.fields(), "test.json", "$", "known"))
        .isEqualTo(new StrictJson.LongValue(1L));
    assertThatThrownBy(
            () -> StrictSchema.requireField(obj, obj.fields(), "test.json", "$", "missing"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("$.missing")
        .hasMessageContaining("missing required property");
  }

  @Test
  @DisplayName("Type-name helper covers all JSON value kinds")
  void typeNameCoversAllKinds() {
    Map<String, StrictJson.Value> values =
        Map.of(
            "object", new StrictJson.ObjectValue(Map.of()),
            "array", new StrictJson.ArrayValue(List.of()),
            "string", new StrictJson.StringValue("x"),
            "number", new StrictJson.LongValue(1L),
            "decimal", new StrictJson.DecimalValue("1.5"),
            "boolean", new StrictJson.BooleanValue(true),
            "null", new StrictJson.NullValue());
    for (Map.Entry<String, String> entry :
        Map.of(
                "object", "object",
                "array", "array",
                "string", "string",
                "number", "number",
                "decimal", "number",
                "boolean", "boolean",
                "null", "null")
            .entrySet()) {
      assertThat(StrictSchema.typeName(Objects.requireNonNull(values.get(entry.getKey()))))
          .isEqualTo(entry.getValue());
    }
  }
}
