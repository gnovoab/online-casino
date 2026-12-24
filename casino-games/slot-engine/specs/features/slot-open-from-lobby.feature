Feature: Slot - open from the lobby
  As a player
  I want to open the classic 3-reel slot from the lobby
  So that I can play it

  # The successful browser path is part of the BDD-SPIN-01 journey.

  @BDD-OPEN-01 @AC-UI-1 @integration @not-built
  Scenario: The lobby offers the slot
    When the public lobby catalogue is requested
    Then "classic-3reel" is AVAILABLE with launch path "/games/slots/classic-3reel"
    And every COMING_SOON game has a null launch path

  @BDD-OPEN-02 @AC-UI-2 @AC-SITE-2 @component
  Scenario Outline: A guest is asked to sign in instead of playing
    Given a guest
    When they <action>
    Then they are asked to log in or register
    And the slot game is not mounted

    Examples:
      | action                               |
      | choose Play on the slot in the lobby |
      | open "/games/slots/classic-3reel"    |

  @BDD-OPEN-03 @AC-UI-3 @component
  Scenario: An unknown slot is handled
    Given a signed-in player
    When they open "/games/slots/unknown-slot" and the config answers 404 GAME_NOT_FOUND
    Then they see "Game Not Found" with a way back to the lobby
