Feature: helper — a registered, verified user with their own team

  @helper
  Scenario: register and verify
    * url baseUrl
    * configure followRedirects = false

    Given path '/auth/register'
    And request { "firstName": "Auto", "lastName": "License", "teamName": "#(__arg.teamName)", "email": "#(__arg.email)", "password": "AutoLicense1!" }
    When method POST
    Then status 201

    Given path '/users/' + __arg.email
    And header Authorization = adminAuth
    When method GET
    Then status 200
    * def teamId = response.team._id
    * def verifyToken = response.emailVerificationToken

    Given path '/auth/verify'
    And param email = __arg.email
    And param token = verifyToken
    When method GET
    * match [200, 302] contains responseStatus
    * def cookie = responseHeaders['Set-Cookie'][0]
    * def jwt = cookie.split('Bearer_')[1].split(';')[0]
