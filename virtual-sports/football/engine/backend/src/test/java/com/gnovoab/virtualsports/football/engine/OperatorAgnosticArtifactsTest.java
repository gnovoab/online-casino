package com.gnovoab.virtualsports.football.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

@DisplayName("REQ-FB-004 operator-agnostic Engine artifacts")
class OperatorAgnosticArtifactsTest {

  private static final Pattern FORBIDDEN =
      Pattern.compile(
          "(?i)\\b(player|players|bet|bets|wallet|wallets|self[-_]?exclusion|casino|currency|jwt)\\b");

  @Test
  @DisplayName(
      "application configuration references no player/bet/wallet/self-exclusion/casino concepts")
  void applicationConfigIsOperatorAgnostic() throws IOException {
    String config = read("application.yml");
    String withoutComments =
        config
            .lines()
            .filter(line -> !line.trim().startsWith("#"))
            .reduce("", (a, b) -> a + "\n" + b);
    assertThat(FORBIDDEN.matcher(withoutComments).find()).isFalse();
  }

  @Test
  @DisplayName("Engine SQL migrations reference no player/bet/wallet/casino schema concepts")
  void engineMigrationsAreOperatorAgnostic() throws IOException {
    for (String migration :
        new String[] {"V1__init_engine_schema.sql", "V2__engine_feed_columns.sql"}) {
      String sql = read("db/migration/" + migration);
      String withoutComments =
          sql.lines()
              .filter(line -> !line.trim().startsWith("--"))
              .reduce("", (a, b) -> a + "\n" + b);
      assertThat(FORBIDDEN.matcher(withoutComments).find())
          .as("migration %s must stay operator-agnostic", migration)
          .isFalse();
    }
  }

  private static String read(String path) throws IOException {
    return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
  }
}
