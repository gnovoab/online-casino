Feature: Register
  As a guest aged 18 or over
  I want to create an account
  So that I can play with play-money

  @BDD-REG-01 @AC-REG-1 @e2e @journey
  Scenario: A new player registers
    Given a guest on the registration page
    When they submit valid details for a unique adult who is not excluded
    Then they are taken to the sign-in page
    And they see "Account created. Sign in to start playing with play-money."

  @BDD-REG-02 @AC-REG-1 @AC-REG-7 @integration
  Scenario Outline: An eligible applicant gets an active account with an empty wallet
    Given GAMSTOP answers <outcome>
    When a valid unique adult registers
    Then the response is 201 without the password
    And the player is ACTIVE with a wallet balance of 0.00
    And the GAMSTOP outcome <outcome> is in the compliance audit log

    Examples:
      | outcome             |
      | NOT_EXCLUDED        |
      | PREVIOUSLY_EXCLUDED |

  @BDD-REG-03 @AC-REG-2 @AC-REG-3 @integration
  Scenario Outline: The 18th birthday is the boundary
    Given an applicant whose 18th birthday is <birthday>
    When they register with otherwise valid details
    Then the result is <result>

    Examples:
      | birthday | result                                                       |
      | today    | 201 with an ACTIVE account                                   |
      | tomorrow | 422 UNDERAGE_APPLICANT, no GAMSTOP call, no account or wallet |

  @BDD-REG-04 @AC-REG-4 @integration
  Scenario Outline: A taken email or username is refused
    Given an account already exists
    When someone registers with the same <field>
    Then the response is 409 PLAYER_ALREADY_EXISTS
    And no further account or wallet is created

    Examples:
      | field    |
      | email    |
      | username |

  @BDD-REG-05 @AC-REG-6 @AC-SITE-4 @integration
  Scenario: A GAMSTOP-excluded applicant is blocked
    Given GAMSTOP answers EXCLUDED
    When a valid unique adult registers
    Then the response is 403 GAMSTOP_EXCLUDED and an audit event is recorded
    And no account or wallet is created

  @BDD-REG-06 @AC-REG-8 @integration
  Scenario: Registration fails closed while GAMSTOP is unavailable
    Given GAMSTOP times out, errors or has an open circuit
    When a valid unique adult registers
    Then the response is 503 COMPLIANCE_CHECK_UNAVAILABLE
    And no account or wallet is created

  @BDD-REG-07 @AC-REG-9 @component
  Scenario: Invalid fields are pointed out
    Given a guest on the registration page
    When the API answers 400 VALIDATION_ERROR naming invalid fields
    Then each named field shows its error
    And the guest stays on the registration page
