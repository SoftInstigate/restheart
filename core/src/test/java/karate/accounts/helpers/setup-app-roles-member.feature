Feature: helper — a fresh member of owner-test's team, without appRoles (#833)

  # Arguments: ownerJwt, memberEmail. Returns memberJwt.

  @helper
  Scenario: invite and activate a member
    * url baseUrl
    * configure followRedirects = false

    Given path '/auth/invite'
    And header Authorization = 'Bearer ' + ownerJwt
    And request { "email": "#(memberEmail)", "role": "member" }
    When method POST
    Then status 201

    * def tokenResult = karate.call('classpath:karate/accounts/helpers/get-invite-token.feature', { email: memberEmail })

    Given path '/auth/activate'
    And param delivery = 'body'
    And request { "email": "#(memberEmail)", "token": "#(tokenResult.result)", "password": "AppRoles1!" }
    When method PATCH
    Then status 200
    * def memberJwt = response.access_token
