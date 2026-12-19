package com.gnovoab.virtualsports.football.sportsbook.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.util.pattern.PathPatternParser;

@SuppressWarnings("NullAway")
class RequestPathsTest {

  @Test
  void parsesValidAndRejectsMalformedPathsWithoutThrowing() {
    MockHttpServletRequest valid = new MockHttpServletRequest("GET", "/v1/bets");
    assertThat(RequestPaths.pathValue(valid)).isEqualTo("/v1/bets");
    assertThat(RequestPaths.pathWithinApplication(valid)).isNotNull();

    MockHttpServletRequest malformed =
        new MockHttpServletRequest("GET", "/v1/bets") {
          @Override
          public String getRequestURI() {
            throw new IllegalArgumentException("malformed encoded path");
          }
        };
    assertThat(RequestPaths.pathValue(malformed)).isNull();
    assertThat(RequestPaths.pathWithinApplication(malformed)).isNull();
  }

  @Test
  void matchesAnyUsesDecodedPathContainmentAndRejectsMalformedPaths() {
    List<org.springframework.web.util.pattern.PathPattern> patterns =
        List.of(
            PathPatternParser.defaultInstance.parse("/v3/api-docs"),
            PathPatternParser.defaultInstance.parse("/v3/api-docs/**"));
    assertThat(RequestPaths.matchesAny(new MockHttpServletRequest("GET", "/v3/api-docs"), patterns))
        .isTrue();
    assertThat(
            RequestPaths.matchesAny(
                new MockHttpServletRequest("GET", "/v3/api-docs/v1.yaml"), patterns))
        .isTrue();
    assertThat(RequestPaths.matchesAny(new MockHttpServletRequest("GET", "/v1/bets"), patterns))
        .isFalse();
    MockHttpServletRequest malformed =
        new MockHttpServletRequest("GET", "/v3/api-docs") {
          @Override
          public String getRequestURI() {
            throw new IllegalArgumentException("malformed encoded path");
          }
        };
    assertThat(RequestPaths.matchesAny(malformed, patterns)).isFalse();
  }
}
