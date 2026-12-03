@ignore
Feature: helper — reads a team document as stored

# Args: { teamId }. Returns: response.

Scenario:
    * def adminAuth = 'Basic ' + java.util.Base64.getEncoder().encodeToString('admin:secret'.getBytes())
    Given url 'http://localhost:8080'
    And path '/teams/' + teamId
    And header Authorization = adminAuth
    When method GET
    Then status 200
