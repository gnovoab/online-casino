package com.gnovoab.casino.player.compliance;

public interface GamstopPort {

  GamstopOutcome check(GamstopCheckRequest request);
}
