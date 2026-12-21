@apikey
Feature: An API key cannot act on the account and the teams of its owner

  # The services under /auth/ check the user, or the role of the user in the team, never the roles of
  # the key. The key here belongs to owner-test@example.com, who is `user` and owns a team, and it
  # names only `keynarrow`: before the fix it could switch team and receive a token with the roles of
  # the user, and invite or remove members.

  Background:
    * url baseUrl
    * configure followRedirects = false
    * def setupResult = karate.call('classpath:karate/accounts/helpers/setup-owner.feature')
    * def ownerJwt = setupResult.ownerJwt
    * def keyAuth = 'Bearer rhak_accounts'

    Given path 'test-apikeys'
    And header Authorization = adminAuth
    When method PUT
    Then assert responseStatus == 201 || responseStatus == 200

    Given path 'test-apikeys/keys'
    And header Authorization = adminAuth
    When method PUT
    Then assert responseStatus == 201 || responseStatus == 200

    #   printf 'rhak_accounts' | shasum -a 256
    Given path 'test-apikeys/keys/accounts'
    And header Authorization = adminAuth
    And param wm = 'upsert'
    And request { "hash": "549a466d907a05aab8d8e4221d8c3df4e83d861ce2e065081fffa8f3711f459a", "user": "owner-test@example.com", "roles": ["keynarrow"] }
    When method PUT
    Then assert responseStatus == 201 || responseStatus == 200

  # ---------------------------------------------------------------------------
  Scenario: the key reads the teams of its owner, and cannot switch to one
  # ---------------------------------------------------------------------------
    Given path '/auth/teams'
    And header Authorization = keyAuth
    When method GET
    Then status 200
    And match response == '#[1]'
    * def teamId = response[0].id

    Given path '/auth/switch-team'
    And param delivery = 'body'
    And header Authorization = keyAuth
    And request { "teamId": "#(teamId)" }
    When method POST
    Then status 403
    * def cookies = responseHeaders['Set-Cookie']
    * assert !cookies || cookies.length == 0

    # the control: the same request from the owner
    Given path '/auth/switch-team'
    And param delivery = 'body'
    And header Authorization = 'Bearer ' + ownerJwt
    And request { "teamId": "#(teamId)" }
    When method POST
    Then status 200
    And match response.access_token == '#present'

  # ---------------------------------------------------------------------------
  Scenario: the token issued to the key is refused as the key is
  # ---------------------------------------------------------------------------
    Given path '/token'
    And header Authorization = keyAuth
    When method GET
    Then status 200
    * def keyJwt = response.access_token

    Given path '/auth/teams'
    And header Authorization = 'Bearer ' + keyJwt
    When method GET
    Then status 200
    * def teamId = response[0].id

    Given path '/auth/switch-team'
    And param delivery = 'body'
    And header Authorization = 'Bearer ' + keyJwt
    And request { "teamId": "#(teamId)" }
    When method POST
    Then status 403

  # ---------------------------------------------------------------------------
  Scenario: the key cannot create a team
  # ---------------------------------------------------------------------------
    Given path '/auth/teams'
    And param delivery = 'body'
    And header Authorization = keyAuth
    And request { "teamName": "Team of a key" }
    When method POST
    Then status 403

    Given path '/auth/teams'
    And header Authorization = 'Bearer ' + ownerJwt
    When method GET
    Then status 200
    And match response == '#[1]'

  # ---------------------------------------------------------------------------
  Scenario Outline: the key cannot <method> <path>
  # ---------------------------------------------------------------------------
    Given path '<path>'
    And header Authorization = keyAuth
    And request <body>
    When method <method>
    Then status 403

    Examples:
      | method | path                  | body                                                                        |
      | POST   | /auth/invite          | { "email": "invited-by-key@example.com", "role": "member" }                 |
      | POST   | /auth/resend-invite   | { "email": "invited-by-key@example.com" }                                   |
      | POST   | /auth/accept-invite   | { "token": "x" }                                                            |
      | DELETE | /auth/remove-member   | { "email": "someone@example.com" }                                          |
      | PATCH  | /auth/member-role     | { "email": "someone@example.com", "role": "member" }                        |
      | PATCH  | /auth/team            | { "name": "Renamed by a key" }                                              |
      | PATCH  | /auth/profile         | { "firstName": "Key" }                                                      |
      | PATCH  | /auth/change-password | { "currentPassword": "OwnerPass123!", "newPassword": "SetByAKey123!" }      |

  # ---------------------------------------------------------------------------
  Scenario: an owner without a password, as after a Google or GitHub sign-in, sets one; their key cannot
  # ---------------------------------------------------------------------------
    Given path '/users/owner-test@example.com'
    And header Authorization = adminAuth
    And request { "$unset": { "password": null } }
    When method PATCH
    Then status 200

    # there is no current password to check, so any value is accepted: from the key it must not be
    Given path '/auth/change-password'
    And header Authorization = keyAuth
    And request { "currentPassword": "none", "newPassword": "SetByAKey123!" }
    When method PATCH
    Then status 403

    Given path '/auth/change-password'
    And header Authorization = 'Bearer ' + ownerJwt
    And request { "currentPassword": "none", "newPassword": "SetByTheOwner123!" }
    When method PATCH
    Then status 200
