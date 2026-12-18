package com.gnovoab.virtualsports.football.engine.shared;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

@DisplayName("SnapshotPaths — decoded Snapshot route boundary classifier")
class SnapshotPathsTest {

  private static MockHttpServletRequest request(String path) {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
    request.setRequestURI(path);
    return request;
  }

  @Test
  @DisplayName("matches Snapshot routes and rejects unrelated or partial paths")
  void classifiesSnapshotRoutes() {
    assertThat(SnapshotPaths.matches(request("/v1/matches/active"))).isTrue();
    assertThat(SnapshotPaths.matches(request("/v1/matches/vf-20261217-001/snapshot"))).isTrue();
    assertThat(SnapshotPaths.matches(request("/v1/matches"))).isTrue();
    assertThat(SnapshotPaths.matches(request("/v1/matchesx/active"))).isFalse();
    assertThat(SnapshotPaths.matches(request("/unmapped-route"))).isFalse();
  }
}
