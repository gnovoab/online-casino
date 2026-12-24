Feature: Slot - spin and see the result
  As a player
  I want to spin and see what I won
  So that I know where my balance stands

  @BDD-SPIN-01 @AC-UI-2 @AC-UI-5 @e2e @journey @not-built
  Scenario: Open the slot from the lobby and spin
    Given a signed-in player with a funded PLAY wallet
    When they choose Play on the slot in the lobby
    And they spin
    Then the reels show a result and its total win
    And the balance is the previous balance minus the bet plus the total win
    And the header shows the same balance

  @BDD-SPIN-02 @AC-RND-1 @AC-RND-2 @integration
  Scenario Outline: A spin is settled exactly once
    Given a player with 100.00 PLAY
    When they spin for 1.00 and the outcome wins <win>
    Then the wallet is debited 1.00 once
    And the wallet receives <payouts> payout calls
    And the round is SETTLED with balance <balance>

    Examples:
      | win  | payouts | balance |
      | 5.00 | 1       | 104.00  |
      | 0.00 | 0       | 99.00   |

  @BDD-SPIN-03 @AC-RND-4 @integration
  Scenario Outline: An invalid spin request costs nothing
    When a spin is requested with <problem>
    Then the response is 400 VALIDATION_ERROR
    And no round is stored and the wallet is not called

    Examples:
      | problem                   |
      | a coin value not offered  |
      | no Idempotency-Key header |

  @BDD-SPIN-04 @AC-UI-6 @component
  Scenario: Repeated clicks send one spin
    Given the slot is ready
    When the player activates Spin several times while the request is in flight
    Then one spin request is sent
    And Spin and bet controls are disabled until the result is shown

  @BDD-SPIN-05 @AC-UI-9 @AC-RND-12 @component
  Scenario: Not enough credits
    Given a player with 0.50 PLAY
    When a 1.00 spin answers 422 INSUFFICIENT_FUNDS
    Then an accessible message explains it and links to the Wallet
    And the balance stays 0.50 and the bet can be changed

  @BDD-SPIN-06 @AC-RND-12 @integration
  Scenario Outline: A refused wager never spins
    When casino refuses the wager with <refusal>
    Then the round is FAILED with no outcome and no payout
    And the player receives <refusal>

    Examples:
      | refusal                |
      | 403 SELF_EXCLUDED      |
      | 422 INSUFFICIENT_FUNDS |

  @BDD-SPIN-07 @AC-UI-11 @component
  Scenario: Exclusion during play closes the game
    Given a player on the slot
    When a spin answers 403 SELF_EXCLUDED
    Then the game is removed and the Responsible Gambling notice is shown

  @BDD-SPIN-08 @AC-UI-5 @AC-UI-13 @component @not-built
  Scenario: The paytable is available by keyboard
    Given the slot is ready
    When the player opens Paytable and Rules using the keyboard
    Then they see payouts for the selected bet, 5 paylines, RTP, math version and the play-money notice
    When they press Escape
    Then it closes and focus returns to its button
