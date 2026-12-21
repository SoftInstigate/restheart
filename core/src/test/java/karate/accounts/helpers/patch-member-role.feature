Feature: helper — PATCH /auth/member-role with a given body, answering the status

  # Arguments: ownerJwt, body. Returns status.

  @helper
  Scenario: patch the member role
    * url baseUrl

    Given path '/auth/member-role'
    And header Authorization = 'Bearer ' + ownerJwt
    And request body
    When method PATCH
    * def status = responseStatus
