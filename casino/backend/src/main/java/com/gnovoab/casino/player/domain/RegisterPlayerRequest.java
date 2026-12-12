package com.gnovoab.casino.player.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

@Schema(description = "Player registration request payload")
public record RegisterPlayerRequest(
    @Schema(description = "Applicant first name", example = "Jane", minLength = 1, maxLength = 64)
        @NotBlank
        @Size(min = 1, max = 64)
        String firstName,
    @Schema(description = "Applicant last name", example = "Doe", minLength = 1, maxLength = 64)
        @NotBlank
        @Size(min = 1, max = 64)
        String lastName,
    @Schema(
            description = "ISO-8601 date of birth; applicant must be at least 18 years old.",
            example = "1992-05-14",
            format = "date")
        @NotNull
        LocalDate dateOfBirth,
    @Schema(
            description = "Street address line 1",
            example = "10 Downing Street",
            minLength = 1,
            maxLength = 128)
        @NotBlank
        @Size(min = 1, max = 128)
        String addressLine1,
    @Schema(description = "City", example = "London", minLength = 1, maxLength = 64)
        @NotBlank
        @Size(min = 1, max = 64)
        String city,
    @Schema(description = "Postal code", example = "SW1A 2AA", minLength = 2, maxLength = 16)
        @NotBlank
        @Size(min = 2, max = 16)
        @Pattern(
            regexp = "^\\s*\\S.*\\S\\s*$",
            message = "must contain at least 2 non-whitespace characters")
        String postcode,
    @Schema(
            description = "ISO 3166-1 alpha-2 country code",
            example = "GB",
            minLength = 2,
            maxLength = 2,
            pattern = "^[A-Z]{2}$")
        @NotBlank
        @Pattern(regexp = "^[A-Z]{2}$")
        String country,
    @Schema(
            description = "Unique email address",
            example = "player1@example.com",
            format = "email",
            maxLength = 254)
        @NotBlank
        @Email
        @Size(max = 254)
        String email,
    @Schema(
            description = "Unique username (alphanumeric and underscore)",
            example = "lucky_player",
            minLength = 3,
            maxLength = 32,
            pattern = "^[a-zA-Z0-9_]+$")
        @NotBlank
        @Size(min = 3, max = 32)
        @Pattern(regexp = "^[a-zA-Z0-9_]+$")
        String username,
    @Schema(
            description = "Account password",
            example = "StrongPass123!",
            format = "password",
            minLength = 8,
            maxLength = 128)
        @NotBlank
        @Size(min = 8, max = 128)
        String password) {}
