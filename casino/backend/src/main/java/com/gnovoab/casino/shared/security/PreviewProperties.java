package com.gnovoab.casino.shared.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Fail-closed local-only preview flags (board #199). Defaults come from application.yml. */
@ConfigurationProperties(prefix = "casino.preview")
public record PreviewProperties(boolean enabled, boolean localOnly) {}
