package com.gnovoab.virtualsports.football.engine.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** RFC 7807 problem type base URI configuration (`football.errors.*`). */
@ConfigurationProperties("football.errors")
public record ErrorProperties(
    @DefaultValue("https://engine.gnovoab.com/errors") String problemTypeBaseUri) {

  public ErrorProperties {
    if (problemTypeBaseUri == null || problemTypeBaseUri.isBlank()) {
      problemTypeBaseUri = "https://engine.gnovoab.com/errors";
    }
    if (problemTypeBaseUri.endsWith("/")) {
      problemTypeBaseUri = problemTypeBaseUri.substring(0, problemTypeBaseUri.length() - 1);
    }
  }
}
