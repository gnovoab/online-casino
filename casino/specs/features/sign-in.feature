Feature: Sign in and stay signed in
  As a registered player
  I want to sign in once and stay signed in
  So that I do not have to repeat my password

  @BDD-AUTH-01 @AC-LOG-1 @AC-LOG-7 @AC-LOG-8 @AC-SITE-3 @e2e @journey
  Scenario: Sign in, stay signed in after a reload, then sign out
    Given a registered ACTIVE player
    When they sign in
    Then the header shows their username, balance, Wallet link and Log Out
    When they reload the page
    Then they are still signed in
    When they log out and reload the page
    Then the header shows Log In and Register

  @BDD-AUTH-02 @AC-LOG-1 @integration
  Scenario Outline: Either identifier signs in
    Given an ACTIVE player who is not excluded
    When they sign in with their <identifier> and correct password
    Then the response is 200 with a 15 minute access token and the previous lastLoginAt
    And the refresh token is only in the HttpOnly, Secure, SameSite=Strict cookie

    Examples:
      | identifier |
      | email      |
      | username   |

  @BDD-AUTH-03 @AC-LOG-2 @AC-LOG-9 @integration
  Scenario: A failed sign-in does not reveal whether the account exists
    When someone signs in with an unknown identifier
    And someone signs in to a known account with a wrong password
    Then both get the identical 401 INVALID_CREDENTIALS response
    And both perform a password hash comparison

  @BDD-AUTH-04 @AC-LOG-3 @integration
  Scenario: Five wrong passwords lock the account for 15 minutes
    Given a player with 4 consecutive failed sign-ins
    When they submit a 5th wrong password
    And then the correct password within 15 minutes
    Then the last response is 423 ACCOUNT_LOCKED
    When 15 minutes have passed and they submit the correct password
    Then they are signed in

  @BDD-AUTH-05 @AC-LOG-3 @component
  Scenario: A locked player sees how long to wait
    Given the sign-in page
    When the API answers 423 ACCOUNT_LOCKED with a Retry-After
    Then a countdown is shown
    And the Sign In button stays disabled until it ends

  @BDD-AUTH-06 @AC-LOG-6 @integration
  Scenario: Sign-in fails closed while GAMSTOP is unavailable
    Given GAMSTOP times out or errors
    When a player submits correct credentials
    Then the response is 503 COMPLIANCE_CHECK_UNAVAILABLE and no token is issued

  @BDD-AUTH-07 @AC-LOG-5 @integration
  Scenario: A new GAMSTOP exclusion ends every session
    Given an ACTIVE player with a live session
    And GAMSTOP now answers EXCLUDED
    When they sign in
    Then the response is 403 GAMSTOP_EXCLUDED
    And the player is SELF_EXCLUDED with all refresh tokens revoked

  @BDD-AUTH-08 @AC-LOG-7 @integration
  Scenario: Reusing an old refresh token revokes all sessions
    Given a player whose refresh token has been rotated
    When the old token is presented again
    Then the response is 401
    And the newer refresh token no longer works

  @BDD-AUTH-09 @AC-LOG-7 @AC-SITE-2 @component
  Scenario: An ended session asks the player to sign in again and returns them
    Given a player on the profile page
    When the session refresh answers 401
    Then they are sent to sign in and see "Your session has expired. Please sign in again."
    When they sign in again
    Then they are back on the profile page
