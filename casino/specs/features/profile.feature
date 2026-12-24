Feature: View profile
  As a signed-in player
  I want to see my account details
  So that I can check them

  @BDD-PROF-01 @AC-SITE-3 @e2e @journey
  Scenario: A player views their own profile
    Given a newly registered player who has signed in for the first time
    When they open their profile from the header
    Then they see their username, email, name, status ACTIVE and member-since date
    And "Previous Sign-In" reads "First sign-in"

  @BDD-PROF-02 @AC-SITE-2 @component
  Scenario: A guest cannot open a profile
    Given a guest
    When they go to "/profile"
    Then they are asked to sign in and no profile data is shown

  @BDD-PROF-03 @AC-SITE-2 @integration
  Scenario: The profile API requires authentication
    When "/v1/players/me" is requested without a token
    Then the response is 401

  @BDD-PROF-04 @AC-SITE-4 @integration
  Scenario: A self-excluded player cannot read a profile with an old token
    Given a player who self-excluded after receiving an access token
    When they request "/v1/players/me" with that token
    Then the response is 403 SELF_EXCLUDED
