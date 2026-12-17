package com.gnovoab.virtualsports.football.sportsbook.feed;

import org.springframework.web.client.RestClient;

/** Test-only fixture proving the feed package cannot reach outbound HTTP clients. */
public final class ForbiddenFeedHttpFixture {

  RestClient.Builder client() {
    return RestClient.builder();
  }
}
