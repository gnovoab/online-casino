Feature: Slot - get paid correctly after a failure
  As a player
  I want a failure to leave my money right
  So that I am never charged twice or shown money I do not have

  @BDD-PAY-01 @AC-RND-15 @AC-RND-14 @integration
  Scenario: A failed payout is completed later with the same outcome
    Given a winning spin whose payout call fails transiently
    Then the response is PAYOUT_PENDING with the wager balance and no payout balance
    When casino recovers and the sweeper runs
    Then the win is credited once and the round is SETTLED
    And the outcome was drawn once and has not changed

  @BDD-PAY-02 @AC-UI-7 @component
  Scenario: A pending win is not added to the balance early
    Given a spin answers PAYOUT_PENDING with total win 10.00 and wager balance 99.00
    Then the balance shows 99.00 with "Payout settling" and Spin is disabled
    When a later status check answers SETTLED with payout balance 109.00
    Then the balance shows 109.00 and Spin is enabled

  @BDD-PAY-03 @AC-UI-7 @component
  Scenario: A slow payout offers a manual status refresh
    Given a round stays PAYOUT_PENDING beyond the polling budget
    Then automatic polling stops
    And the player is told the win is saved and can choose Refresh Status

  @BDD-PAY-04 @AC-RND-13 @integration
  Scenario Outline: An unknown wager outcome is checked, never re-sent
    Given the wager call timed out and the round is WAGER_UNKNOWN
    When the sweeper looks up the wager and it <lookup>
    Then <result>
    And no second wager is sent

    Examples:
      | lookup         | result                                                      |
      | exists         | the spin is resolved and any win paid                       |
      | does not exist | the round is FAILED with no charge and a new spin is allowed |

  @BDD-PAY-05 @AC-RND-16 @integration
  Scenario Outline: A win placed before self-exclusion is still handled
    Given a winning round is pending and its player has since self-excluded
    When the payout is attempted <when>
    Then <result>

    Examples:
      | when                          | result                                                      |
      | within 48 hours of the wager  | the win is credited and the round is SETTLED                |
      | after casino says too late    | retries stop, the round is RECONCILIATION_REQUIRED with an error alert |

  @BDD-PAY-06 @AC-RND-17 @integration
  Scenario: An unresolved round is escalated and does not lock the player out
    Given a round that casino cannot settle
    When more than 1 hour passes
    Then a warning is raised and retries continue
    When 20 hours pass
    Then the round is RECONCILIATION_REQUIRED with an error alert
    And the player can start a new spin
