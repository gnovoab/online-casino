package com.gnovoab.casino.wallet.controller;

import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.RestController;

/** Test-only fixture proving internal controllers must not depend on AuthenticatedPlayer. */
@RestController
@Profile("archunit-fixture")
public class InternalControllerPlayerFixture {

  public String principal(@SuppressWarnings("unused") AuthenticatedPlayer player) {
    return player.playerId().toString();
  }
}
