package com.gnovoab.casino.player.compliance;

import java.time.LocalDate;

public record GamstopCheckRequest(
    String firstName, String lastName, LocalDate dateOfBirth, String postcode, String email) {}
