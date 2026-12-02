Feature: helper — an owner invites a user, who accepts

  @helper
  Scenario: invite and accept
    * url baseUrl
    * configure followRedirects = false

    Given path '/auth/invite'
    And header Authorization = 'Bearer ' + __arg.ownerJwt
    And request { "email": "#(__arg.email)", "role": "member" }
    When method POST
    Then status 201

    Given path '/auth_invitations'
    And header Authorization = adminAuth
    And param filter = '{"email":"' + __arg.email + '"}'
    And param rep = 's'
    When method GET
    Then status 200
    * def token = response[0].token

    Given path '/auth/accept-invite'
    And header Authorization = 'Bearer ' + __arg.inviteeJwt
    And request { "token": "#(token)" }
    When method POST
    Then status 200
