Feature: Slot - recover an interrupted spin
  As a player
  I want to come back to my last spin after a reload or lost connection
  So that I see its result without paying again

  @BDD-REC-01 @AC-UI-8 @e2e @journey
  Scenario: A reload shows the last result without spinning again
    Given a player has a settled spin on screen
    When they reload the page
    Then the same symbols, win and balance are shown
    And no new spin is requested and Spin is ready

  @BDD-REC-02 @AC-UI-8 @component
  Scenario Outline: The screen matches the latest round after a reload
    Given the latest round is <status>
    When the player opens the slot
    Then the player sees <screen>
    And Spin is <spin>
    And no spin request is sent

    Examples:
      | status                  | screen                             | spin     |
      | PAYOUT_PENDING          | the result and "Payout settling"   | disabled |
      | INITIATED               | "Completing previous spin"         | disabled |
      | WAGER_UNKNOWN           | "Completing previous spin"         | disabled |
      | FAILED                  | a clean ready screen               | enabled  |
      | RECONCILIATION_REQUIRED | a ready screen with a review notice | enabled  |

  @BDD-REC-03 @AC-UI-8 @component
  Scenario: Spin stays disabled until the previous spin can be checked
    Given the latest-round request fails
    When the player opens the slot
    Then Spin is disabled and they are offered Retry

  @BDD-REC-04 @AC-UI-6 @AC-RND-7 @component
  Scenario: A lost response is retried as the same spin
    Given a spin request gets no response
    When the player chooses Retry
    Then the same Idempotency-Key and bet are sent

  @BDD-REC-05 @AC-RND-7 @AC-RND-9 @AC-RND-10 @integration
  Scenario Outline: Repeating a spin request never charges or draws again
    Given an earlier spin with a key is <status>
    When the same key and bet are sent again
    Then the response is <response>
    And there is no new wager and no new draw

    Examples:
      | status                        | response                                         |
      | SETTLED                       | 200 with the stored round                        |
      | PAYOUT_PENDING                | 200 with the stored round                        |
      | still in flight               | 409 ROUND_IN_PROGRESS with roundId and Retry-After |
      | FAILED for insufficient funds | 422 INSUFFICIENT_FUNDS, even after a deposit     |

  @BDD-REC-06 @AC-RND-8 @AC-RND-11 @integration
  Scenario Outline: A conflicting spin request is refused
    Given <existing>
    When the player sends <request>
    Then the response is 409 <code>
    And no new round or wager is created

    Examples:
      | existing             | request                              | code                     |
      | a used key           | that key with a different coin value | IDEMPOTENCY_KEY_CONFLICT |
      | an unfinished round  | a spin with a new key                | ACTIVE_ROUND_IN_PROGRESS |

  @BDD-REC-07 @AC-RND-6 @integration
  Scenario: Only the owner can recover a round
    Given player A has a settled round and player B has never played
    When player B requests A's round by ID
    Then the response is 404 ROUND_NOT_FOUND
    And player B's latest round answers 204
