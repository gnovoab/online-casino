Feature: Self-exclude
  As a player
  I want to block myself from playing
  So that the block takes effect at once and cannot be worked around

  @BDD-SX-01 @AC-SE-1 @AC-SITE-5 @AC-SITE-4 @AC-LOG-4 @e2e @journey
  Scenario: A player self-excludes and is kept out
    Given a signed-in player
    When they choose 6 months, enter their password, acknowledge and confirm
    Then they are signed out to the Responsible Gambling page with a confirmation
    When they try to sign in again
    Then they are refused with a Responsible Gambling support notice

  @BDD-SX-02 @AC-SE-3 @integration
  Scenario: A wrong password does not exclude
    Given a signed-in ACTIVE player
    When they request self-exclusion with a wrong password
    Then the response is 401 INVALID_CREDENTIALS
    And no exclusion is recorded and the player stays ACTIVE

  @BDD-SX-03 @AC-SE-2 @AC-SE-6 @integration
  Scenario: A permanent exclusion never ends
    Given a player who self-excluded PERMANENT
    When they sign in many years later
    Then the response is 403 SELF_EXCLUDED

  @BDD-SX-04 @AC-SE-4 @AC-REG-5 @integration
  Scenario: A new email does not get round an exclusion
    Given an actively self-excluded player
    When they register with a new email but the same name, date of birth and postcode
    Then the response is 403 SELF_EXCLUDED and an audit event is recorded
    And no account or wallet is created

  @BDD-SX-05 @AC-SE-5 @integration
  Scenario Outline: An expired temporary exclusion is lifted only if GAMSTOP allows it
    Given a player whose 6 month exclusion has expired
    And GAMSTOP answers <gamstop>
    When they sign in with correct credentials
    Then the result is <result>

    Examples:
      | gamstop      | result                               |
      | NOT_EXCLUDED | 200 and the player is ACTIVE again   |
      | UNAVAILABLE  | 503 and no token is issued           |

  @BDD-SX-06 @AC-SE-7 @integration
  Scenario: An active exclusion cannot be cancelled or changed
    Given an actively self-excluded player
    When PATCH, PUT or DELETE is sent to "/v1/players/me/self-exclusions"
    Then each is rejected with 404 or 405
    And the exclusion record is unchanged

  @BDD-SX-07 @AC-SE-8 @integration
  Scenario: An exclusion that commits first stops a withdrawal
    Given a withdrawal and a self-exclusion for the same player run concurrently
    When the exclusion commits before the withdrawal locks the wallet
    Then the withdrawal is refused with 403 SELF_EXCLUDED
    And the balance is unchanged

  @BDD-SX-08 @AC-SITE-5 @component
  Scenario: Other open tabs are cleared too
    Given the player is signed in on two tabs
    When they self-exclude in one tab
    Then the other tab drops player data and shows the Responsible Gambling page
